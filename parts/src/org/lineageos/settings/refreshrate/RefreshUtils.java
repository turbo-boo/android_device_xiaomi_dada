/*
 * Copyright (C) 2020 The LineageOS Project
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

package org.lineageos.settings.refreshrate;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.database.Cursor;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;

import androidx.preference.PreferenceManager;

import org.lineageos.settings.utils.AppProfiles;

import java.util.Set;

public final class RefreshUtils {

    private static final String REFRESH_CONTROL = "refresh_control";
    private static final String REFRESH_OVERRIDE_ACTIVE = "refresh_override_active";
    private static final String REFRESH_DEFAULT_MAX = "refresh_default_max";
    private static final String REFRESH_DEFAULT_MIN = "refresh_default_min";
    private static final String REFRESH_APPLIED_MAX = "refresh_applied_max";
    private static final String REFRESH_APPLIED_MIN = "refresh_applied_min";
    private static final String REFRESH_MAX_ID = "refresh_applied_max_id";
    private static final String REFRESH_MIN_ID = "refresh_applied_min_id";
    private static final String[] RATE_COLUMNS = {Settings.System._ID, Settings.System.VALUE};

    private static final String KEY_PEAK_REFRESH_RATE = "peak_refresh_rate";
    private static final String KEY_MIN_REFRESH_RATE = "min_refresh_rate";

    protected static final int STATE_DEFAULT = 0;
    protected static final int STATE_STANDARD = 1;
    protected static final int STATE_EXTREME = 2;
    protected static final int STATE_LAND = 3;

    private static final float REFRESH_STATE_DEFAULT = 120f;
    private static final float REFRESH_STATE_STANDARD = 60f;
    private static final float REFRESH_STATE_EXTREME = 120f;
    private static final float REFRESH_STATE_LAND = 60f;

    private final Context mContext;
    private final SharedPreferences mSharedPrefs;
    private final AppProfiles mProfiles;
    private boolean mFollowOrientation;
    private boolean mIsLandscape;

    protected RefreshUtils(Context context) {
        mContext = context;
        mSharedPrefs = PreferenceManager.getDefaultSharedPreferences(context);
        mProfiles = profiles(mSharedPrefs);
        migrateOverride();
    }

    // Older versions saved the replaced rates but not the applied ones.
    private void migrateOverride() {
        if (!mSharedPrefs.getBoolean(REFRESH_OVERRIDE_ACTIVE, false)
                || mSharedPrefs.contains(REFRESH_APPLIED_MAX)) {
            return;
        }
        Rates current = readRates();
        if (current == null) return;
        float max = current.max.value;
        // Those versions wrote both rows, so an unset one was reset since.
        if (current.max.id >= 0 && current.min.id >= 0 && isProfileRate(max)
                && current.min.value
                        == Math.min(mSharedPrefs.getFloat(REFRESH_DEFAULT_MIN, 0f), max)) {
            putApplied(mSharedPrefs.edit(), current).apply();
        } else {
            endOverride();
        }
    }

    private boolean isProfileRate(float max) {
        for (String packageName : mProfiles.getPackages()) {
            boolean matches = switch (mProfiles.getState(packageName)) {
                case STATE_STANDARD -> max == REFRESH_STATE_STANDARD;
                case STATE_EXTREME -> max == REFRESH_STATE_EXTREME;
                default -> max == REFRESH_STATE_LAND || max == REFRESH_STATE_EXTREME;
            };
            if (matches) return true;
        }
        return false;
    }

    private static SharedPreferences.Editor putApplied(SharedPreferences.Editor editor,
            Rates applied) {
        return editor.putFloat(REFRESH_APPLIED_MAX, applied.max.value)
                .putFloat(REFRESH_APPLIED_MIN, applied.min.value)
                .putLong(REFRESH_MAX_ID, applied.max.id)
                .putLong(REFRESH_MIN_ID, applied.min.id);
    }

    private static AppProfiles profiles(SharedPreferences prefs) {
        return new AppProfiles(prefs, REFRESH_CONTROL,
                "refresh.standard=", "refresh.extreme=", "refresh.land=");
    }

    public static void startService(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        if (prefs.getBoolean(REFRESH_OVERRIDE_ACTIVE, false)
                || (!context.getSystemService(UserManager.class).isProfile()
                        && profiles(prefs).hasProfiles())) {
            context.startService(new Intent(context, RefreshService.class));
        }
    }

    public static Set<String> getConfiguredPackages(Context context) {
        return profiles(PreferenceManager.getDefaultSharedPreferences(context)).getPackages();
    }

    public static void removePackage(Context context, String packageName) {
        RefreshUtils utils = new RefreshUtils(context);
        if (utils.getStateForPackage(packageName) != STATE_DEFAULT) {
            utils.writePackage(packageName, STATE_DEFAULT);
        }
    }

    boolean shouldMonitor() {
        if (!mContext.getSystemService(UserManager.class).isProfile() && mProfiles.hasProfiles()) {
            return true;
        }
        release();
        return false;
    }

    /** Restores the rates the per-app override replaced. */
    void release() {
        mFollowOrientation = false;
        applyRates(STATE_DEFAULT);
    }

    void registerRateObserver(ContentObserver observer) {
        var resolver = mContext.getContentResolver();
        resolver.registerContentObserver(
                Settings.System.getUriFor(KEY_PEAK_REFRESH_RATE), false, observer);
        resolver.registerContentObserver(
                Settings.System.getUriFor(KEY_MIN_REFRESH_RATE), false, observer);
    }

    void onRatesChanged() {
        if (!mSharedPrefs.getBoolean(REFRESH_OVERRIDE_ACTIVE, false)) return;
        Rates current = readRates();
        if (current != null && !holdsAppliedRates(current)) endOverride();
    }

    void onConfigurationChanged(Configuration config) {
        boolean landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE;
        if (mFollowOrientation && landscape != mIsLandscape) {
            mIsLandscape = landscape;
            applyRates(STATE_LAND);
        }
    }

    private void applyRates(int state) {
        boolean active = mSharedPrefs.getBoolean(REFRESH_OVERRIDE_ACTIVE, false);
        if (!active && state == STATE_DEFAULT) return;

        Rates current = readRates();
        if (current == null) return;
        boolean ours = active && holdsAppliedRates(current);
        if (active && !ours) endOverride();
        if (!ours && state == STATE_DEFAULT) return;

        float min = ours ? mSharedPrefs.getFloat(REFRESH_DEFAULT_MIN, 0f) : current.min.value;
        float max = switch (state) {
            case STATE_DEFAULT -> mSharedPrefs.getFloat(REFRESH_DEFAULT_MAX, REFRESH_STATE_DEFAULT);
            case STATE_STANDARD -> REFRESH_STATE_STANDARD;
            case STATE_LAND -> mIsLandscape ? REFRESH_STATE_LAND : REFRESH_STATE_EXTREME;
            default -> REFRESH_STATE_EXTREME;
        };
        min = Math.min(min, max);
        Rates applied = writeRates(current, max, min);
        if (applied == null) return;
        if (state == STATE_DEFAULT && applied.max.value == max && applied.min.value == min) {
            endOverride();
            return;
        }
        if (applied.equals(current)) return;

        // Keep ownership of a partial write only if the other row was unchanged.
        SharedPreferences.Editor editor = mSharedPrefs.edit();
        if (!ours) {
            editor.putFloat(REFRESH_DEFAULT_MAX, current.max.value)
                    .putFloat(REFRESH_DEFAULT_MIN, current.min.value);
        }
        putApplied(editor.putBoolean(REFRESH_OVERRIDE_ACTIVE, true), applied).apply();
    }

    private record Rate(long id, float value) {}
    private record Rates(Rate max, Rate min) {}

    private Rates writeRates(Rates current, float max, float min) {
        boolean peakFirst = max > current.max.value;
        if (max != current.max.value && min != current.min.value) {
            current = writeRate(current, peakFirst, peakFirst ? max : min);
            if (current == null || (peakFirst ? current.max.value != max
                    : current.min.value != min)) return current;
        }
        if (max != current.max.value) return writeRate(current, true, max);
        if (min != current.min.value) return writeRate(current, false, min);
        return current;
    }

    private Rates writeRate(Rates before, boolean peak, float value) {
        String key = peak ? KEY_PEAK_REFRESH_RATE : KEY_MIN_REFRESH_RATE;
        boolean written = Settings.System.putFloat(mContext.getContentResolver(), key, value);
        Rates after = readRates();
        if (after == null || after.equals(before)) return after;
        if (!written || (peak ? after.max : after.min).value != value
                || !(peak ? after.min.equals(before.min) : after.max.equals(before.max))) {
            endOverride();
            return null;
        }
        return after;
    }

    private Rates readRates() {
        Rate max = readRate(KEY_PEAK_REFRESH_RATE, REFRESH_STATE_DEFAULT);
        Rate min = readRate(KEY_MIN_REFRESH_RATE, 0f);
        return max != null && min != null ? new Rates(max, min) : null;
    }

    // SettingsState assigns a fresh row id even when a manual change returns to our value.
    private Rate readRate(String key, float defaultRate) {
        try (Cursor cursor = mContext.getContentResolver().query(
                Settings.System.getUriFor(key), RATE_COLUMNS, null, null, null)) {
            if (cursor == null) return null;
            if (!cursor.moveToFirst()) return new Rate(-1, defaultRate);
            return new Rate(cursor.getLong(0), cursor.isNull(1)
                    ? defaultRate : Float.parseFloat(cursor.getString(1)));
        } catch (NumberFormatException e) {
            Log.w("RefreshUtils", "Invalid refresh rate: " + key, e);
            return null;
        }
    }

    private boolean holdsAppliedRates(Rates current) {
        return current.max.value == mSharedPrefs.getFloat(REFRESH_APPLIED_MAX, Float.NaN)
                && current.min.value == mSharedPrefs.getFloat(REFRESH_APPLIED_MIN, Float.NaN)
                && current.max.id == mSharedPrefs.getLong(REFRESH_MAX_ID, current.max.id)
                && current.min.id == mSharedPrefs.getLong(REFRESH_MIN_ID, current.min.id);
    }

    private void endOverride() {
        mSharedPrefs.edit().putBoolean(REFRESH_OVERRIDE_ACTIVE, false)
                .remove(REFRESH_APPLIED_MAX).remove(REFRESH_APPLIED_MIN)
                .remove(REFRESH_MAX_ID).remove(REFRESH_MIN_ID).apply();
    }

    protected void writePackage(String packageName, int mode) {
        mProfiles.setState(packageName, mode);
        mContext.startService(new Intent(mContext, RefreshService.class));
    }

    protected int getStateForPackage(String packageName) {
        return mProfiles.getState(packageName);
    }

    protected void setRefreshRate(String packageName) {
        int state = getStateForPackage(packageName);
        mFollowOrientation = state == STATE_LAND;
        if (mFollowOrientation) {
            mIsLandscape = mContext.getResources().getConfiguration().orientation
                    == Configuration.ORIENTATION_LANDSCAPE;
        }
        applyRates(state);
    }
}
