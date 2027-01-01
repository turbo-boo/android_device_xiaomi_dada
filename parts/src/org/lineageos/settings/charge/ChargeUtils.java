/*
 * Copyright (C) 2025 The LineageOS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.lineageos.settings.charge;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.ArraySet;
import android.util.Log;
import android.widget.Toast;

import androidx.preference.PreferenceManager;

import org.lineageos.settings.R;
import org.lineageos.settings.utils.FileUtils;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public final class ChargeUtils {
    private static final String TAG = "ChargeUtils";
    private static final String INTERFACE = "/sys/class/xm_power/charger/charge_interface/";
    private static final String CONTROL = INTERFACE + "charge_enable";
    private static final String VOTE = INTERFACE + "parts_bypass";
    private static final String BATTERY_TEMP_NODE = "/sys/class/power_supply/battery/temp";
    private static final String BATTERY_CAPACITY_NODE = "/sys/class/power_supply/battery/capacity";
    private static final int MAX_BATTERY_TEMP = 450;
    private static final int MIN_BATTERY_CAPACITY = 20;
    static final String PREF_BYPASS_CHARGE = "bypass_charge";

    static final class Vote {
        static final Vote UNKNOWN = new Vote(false, -1);
        static final Vote UNSUPPORTED = new Vote(false, -1);
        final boolean enabled;
        final long connection;

        Vote(boolean enabled, long connection) {
            this.enabled = enabled;
            this.connection = connection;
        }
    }

    interface Listener {
        void onVoteChanged(Vote vote);
    }

    private final Context mContext;
    private final Executor mWorker = Executors.newSingleThreadExecutor();
    private final ArraySet<Listener> mListeners = new ArraySet<>();
    // Advanced on the main thread before a release is queued, not when it finally runs.
    private volatile int mReleaseId;

    public ChargeUtils(Context context) {
        mContext = context;
        IntentFilter filter = new IntentFilter(Intent.ACTION_POWER_DISCONNECTED);
        filter.addAction(Intent.ACTION_POWER_CONNECTED);
        filter.addAction(Intent.ACTION_LOCKED_BOOT_COMPLETED);
        context.registerReceiver(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (Intent.ACTION_POWER_DISCONNECTED.equals(intent.getAction())) {
                    release(false);
                } else {
                    reconcile();
                }
            }
        }, filter, Context.RECEIVER_NOT_EXPORTED);
        context.getContentResolver().registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED), false,
                new ContentObserver(new Handler(Looper.getMainLooper())) {
                    @Override
                    public void onChange(boolean selfChange) {
                        reconcile();
                    }
                });
        reconcile();
    }

    static boolean developerOptionsEnabled(Context context) {
        return Settings.Global.getInt(context.getContentResolver(),
                Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1;
    }

    private Intent batteryStatus() {
        return mContext.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    }

    private static boolean connected(Intent status) {
        return status != null && status.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) > 0;
    }

    private void reconcile() {
        if (!developerOptionsEnabled(mContext) || !connected(batteryStatus())) {
            release(false);
        } else {
            refresh();
        }
    }

    CompletableFuture<Vote> listen(Listener listener) {
        mListeners.add(listener);
        return refresh();
    }

    void stopListening(Listener listener) {
        mListeners.remove(listener);
    }

    CompletableFuture<Vote> refresh() {
        int releaseId = mReleaseId;
        return CompletableFuture.supplyAsync(() -> {
            Vote vote = readVote();
            publish(vote, releaseId, null);
            return vote;
        }, mWorker);
    }

    private void publish(Vote vote, int releaseId, String error) {
        mContext.getMainExecutor().execute(() -> {
            if (releaseId != mReleaseId) return;
            for (int i = mListeners.size() - 1; i >= 0; i--) {
                mListeners.valueAt(i).onVoteChanged(vote);
            }
            if (error != null) Toast.makeText(mContext, error, Toast.LENGTH_LONG).show();
        });
    }

    private Vote readVote() {
        if (!FileUtils.isFileWritable(CONTROL)) return Vote.UNSUPPORTED;
        try (BufferedReader reader = new BufferedReader(new FileReader(VOTE), 64)) {
            String value = reader.readLine();
            long connection = Long.parseLong(reader.readLine());
            if (connection >= 0 && ("0".equals(value) || "1".equals(value) || "-1".equals(value))) {
                return new Vote("0".equals(value), connection);
            }
        } catch (IOException | NumberFormatException e) {
            Log.w(TAG, "Cannot read bypass charging request", e);
        }
        return Vote.UNKNOWN;
    }

    void release(boolean explicit) {
        int releaseId = ++mReleaseId;
        mWorker.execute(() -> {
            Vote current = readVote();
            if (!explicit && (current == Vote.UNSUPPORTED || (current != Vote.UNKNOWN
                    && !current.enabled))) {
                publish(current, releaseId, null);
                return;
            }
            apply(false, current, releaseId, explicit || current.enabled);
        });
    }

    void request(Vote observed, boolean toggle) {
        request(CompletableFuture.completedFuture(observed), toggle);
    }

    // A pending read must have been queued on the worker before this request.
    void request(CompletableFuture<Vote> observed, boolean toggle) {
        int releaseId = mReleaseId;
        mWorker.execute(() -> {
            Vote seen = observed.join();
            if (releaseId != mReleaseId || seen.connection < 0) return;
            Vote current = readVote();
            if (current.connection != seen.connection) {
                publish(current, releaseId, mContext.getString(R.string.charge_bypass_changed));
                return;
            }
            apply(!toggle || !current.enabled, current, releaseId, true);
        });
    }

    private void apply(boolean enable, Vote current, int releaseId, boolean notifyFailure) {
        String failure = enable ? safetyFailure() : null;
        if (enable && releaseId != mReleaseId) return;
        if (failure == null) {
            String request = enable ? "parts_bypass buck 0 " + current.connection
                    : "parts_bypass buck 1";
            boolean written = FileUtils.writeLine(CONTROL, request);
            Vote actual = readVote();
            if (!written) {
                failure = mContext.getString(R.string.charge_bypass_write_failed);
            } else if (actual.connection < 0 || actual.enabled != enable
                    || (enable && current.connection != actual.connection)) {
                failure = mContext.getString(R.string.charge_bypass_unconfirmed);
            } else {
                PreferenceManager.getDefaultSharedPreferences(mContext).edit()
                        .putBoolean(PREF_BYPASS_CHARGE, actual.enabled).apply();
            }
            current = actual;
        }
        String error = null;
        if (failure != null) {
            error = mContext.getString(enable ? R.string.charge_bypass_safety_failed
                    : R.string.charge_bypass_disable_failed, failure);
            Log.w(TAG, error);
        }
        publish(current, releaseId, notifyFailure ? error : null);
    }

    private static int batteryValue(String node, Intent status, String extra) {
        String raw = FileUtils.readOneLine(node);
        if (raw != null) {
            try {
                return Integer.parseInt(raw.trim());
            } catch (NumberFormatException e) {
                Log.w(TAG, "Invalid battery reading at " + node);
            }
        }
        int value = status.getIntExtra(extra, Integer.MIN_VALUE);
        if (!BatteryManager.EXTRA_LEVEL.equals(extra)) return value;
        int scale = status.getIntExtra(BatteryManager.EXTRA_SCALE, 0);
        return value < 0 || scale <= 0 || value > scale ? -1 : (int) (value * 100L / scale);
    }

    private String safetyFailure() {
        Intent status = batteryStatus();
        if (!connected(status)) return mContext.getString(R.string.charge_safety_no_charger);
        int temp = batteryValue(BATTERY_TEMP_NODE, status, BatteryManager.EXTRA_TEMPERATURE);
        int level = batteryValue(BATTERY_CAPACITY_NODE, status, BatteryManager.EXTRA_LEVEL);
        if (temp == Integer.MIN_VALUE || level < 0 || level > 100) {
            return mContext.getString(R.string.charge_battery_unknown);
        }
        if (temp >= MAX_BATTERY_TEMP) {
            return mContext.getString(R.string.charge_safety_temp_high, temp / 10.0f);
        }
        if (level < MIN_BATTERY_CAPACITY) {
            return mContext.getString(R.string.charge_safety_low_level, level);
        }
        if (ActivityManager.getCurrentUser() != UserHandle.USER_SYSTEM) {
            return mContext.getString(R.string.charge_owner_only);
        }
        if (!developerOptionsEnabled(mContext)) {
            return mContext.getString(R.string.charge_dev_options_required);
        }
        return null;
    }
}
