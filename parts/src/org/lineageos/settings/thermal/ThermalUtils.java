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

package org.lineageos.settings.thermal;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.UserManager;
import android.util.Log;
import android.view.Display;
import android.view.WindowManager;

import androidx.preference.PreferenceManager;

import org.lineageos.settings.edgefilter.EdgeFilterUtils;
import org.lineageos.settings.utils.AppProfiles;
import org.lineageos.settings.utils.FileUtils;
import org.lineageos.settings.utils.TouchFeatureUtils;

import java.util.Set;
import java.util.regex.Pattern;

public final class ThermalUtils {

    protected static final int STATE_DEFAULT = 0;
    protected static final int STATE_BENCHMARK = 1;
    protected static final int STATE_BROWSER = 2;
    protected static final int STATE_CAMERA = 3;
    protected static final int STATE_DIALER = 4;
    protected static final int STATE_GAMING = 5;
    protected static final int STATE_STREAMING = 6;
    private static final String THERMAL_CONTROL = "thermal_control";
    // Scenario IDs from the stock OS3 setting.xml used by dada-class devices.
    private static final String THERMAL_STATE_DEFAULT = "0";
    private static final String THERMAL_STATE_BENCHMARK = "6";
    private static final String THERMAL_STATE_BROWSER = "7";
    private static final String THERMAL_STATE_CAMERA = "15";
    private static final String THERMAL_STATE_DIALER = "5";
    private static final String THERMAL_STATE_GAMING = "18";
    private static final String THERMAL_STATE_STREAMING = "11";

    private static final String THERMAL_BENCHMARK = "thermal.benchmark=";
    private static final String THERMAL_BROWSER = "thermal.browser=";
    private static final String THERMAL_CAMERA = "thermal.camera=";
    private static final String THERMAL_DIALER = "thermal.dialer=";
    private static final String THERMAL_GAMING = "thermal.gaming=";
    private static final String THERMAL_STREAMING = "thermal.streaming=";

    // Indexed by STATE_*
    private static final String[] THERMAL_STATES = {
            THERMAL_STATE_DEFAULT, THERMAL_STATE_BENCHMARK, THERMAL_STATE_BROWSER,
            THERMAL_STATE_CAMERA, THERMAL_STATE_DIALER, THERMAL_STATE_GAMING,
            THERMAL_STATE_STREAMING
    };

    private static final String THERMAL_SCONFIG = "/sys/class/thermal/thermal_message/sconfig";
    // Persisted so a restarted service still restores the touch modes
    private static final String TOUCH_MODE_CHANGED = "thermal_touch_mode_changed";
    private static final String TOUCH_RESTORE_MASK = "thermal_touch_restore_mask";
    // Per-app touch settings are stored under the package name
    private static final Pattern TOUCH_SETTING = Pattern.compile("\\d+(,\\d+){3}");

    // In write order: resetting the game mode also resets the modes after it
    private static final int[] TOUCH_MODES = {
            Constants.MODE_TOUCH_GAME_MODE, Constants.MODE_TOUCH_ACTIVE_MODE,
            Constants.MODE_TOUCH_UP_THRESHOLD, Constants.MODE_TOUCH_TOLERANCE,
            Constants.MODE_TOUCH_EDGE_FILTER, Constants.MODE_TOUCH_ROTATION
    };
    private static final int GAME_MODE_INDEX = 0;
    private static final int EDGE_FILTER_INDEX = 4;
    private static final int ROTATION_INDEX = 5;

    private static final int ALL_TOUCH_MODES = (1 << TOUCH_MODES.length) - 1;
    private int mRestoreTouch;
    // Values of the touch profile in effect, by TOUCH_MODES index; null for the normal settings
    private int[] mTouchValues;
    // Bit per TOUCH_MODES index that the driver has not accepted yet
    private int mPendingTouch;
    private String mPendingThermal;

    private Context mContext;
    private Display mDisplay;
    private SharedPreferences mSharedPrefs;
    private final AppProfiles mProfiles;

    protected ThermalUtils(Context context) {
        mContext = context;
        mSharedPrefs = PreferenceManager.getDefaultSharedPreferences(context);
        mProfiles = createProfiles(mSharedPrefs);
        mRestoreTouch = mSharedPrefs.getInt(TOUCH_RESTORE_MASK,
                mSharedPrefs.getBoolean(TOUCH_MODE_CHANGED, false) ? ALL_TOUCH_MODES : 0);

        WindowManager mWindowManager = context.getSystemService(WindowManager.class);
        mDisplay = mWindowManager.getDefaultDisplay();
    }

    private static AppProfiles createProfiles(SharedPreferences prefs) {
        return new AppProfiles(prefs, THERMAL_CONTROL, THERMAL_BENCHMARK, THERMAL_BROWSER,
                THERMAL_CAMERA, THERMAL_DIALER, THERMAL_GAMING, THERMAL_STREAMING);
    }

    public static void startService(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        if (createProfiles(prefs).hasProfiles() || prefs.getBoolean(TOUCH_MODE_CHANGED, false)
                || prefs.getInt(TOUCH_RESTORE_MASK, 0) != 0) {
            launchService(context);
        }
    }

    private static void launchService(Context context) {
        if (FileUtils.fileExists(THERMAL_SCONFIG)
                && context.getSystemService(UserManager.class).isSystemUser()) {
            context.startService(new Intent(context, ThermalService.class));
        }
    }

    /** Packages with a thermal profile or saved touch settings. */
    public static Set<String> getConfiguredPackages(Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        Set<String> packages = createProfiles(prefs).getPackages();
        prefs.getAll().forEach((key, value) -> {
            if (isTouchSetting(key, value)) packages.add(key);
        });
        return packages;
    }

    public static void removePackage(Context context, String packageName) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        if (isTouchSetting(packageName, prefs.getAll().get(packageName))) {
            prefs.edit().remove(packageName).apply();
        }
        AppProfiles profiles = createProfiles(prefs);
        if (profiles.getState(packageName) != STATE_DEFAULT) {
            profiles.setState(packageName, STATE_DEFAULT);
            launchService(context);
        }
    }

    private static boolean isTouchSetting(String key, Object value) {
        return key.indexOf('.') > 0 && value instanceof String values
                && TOUCH_SETTING.matcher(values).matches();
    }

    boolean hasProfiles() {
        return mProfiles.hasProfiles();
    }

    protected void writePackage(String packageName, int mode) {
        mProfiles.setState(packageName, mode);
        // The service applies the change, or stops itself if no profile is left
        launchService(mContext);
    }

    protected int getStateForPackage(String packageName) {
        return mProfiles.getState(packageName);
    }

    private boolean applyThermalState(String state) {
        if (state.equals(FileUtils.readOneLine(THERMAL_SCONFIG))) {
            return true;
        }
        return FileUtils.writeLine(THERMAL_SCONFIG, state)
                && state.equals(FileUtils.readOneLine(THERMAL_SCONFIG));
    }

    protected void setThermalProfile(String packageName) {
        int state = getStateForPackage(packageName);
        boolean touchProfile = state == STATE_BENCHMARK || state == STATE_GAMING;
        request(THERMAL_STATES[state], touchProfile ? readTouchValues(packageName) : null);
    }

    protected void restoreDefaults() {
        request(THERMAL_STATE_DEFAULT, null);
    }

    private void request(String thermalState, int[] touchValues) {
        mPendingThermal = thermalState;
        mTouchValues = touchValues;
        mPendingTouch = touchValues == null ? mRestoreTouch : ALL_TOUCH_MODES;
        applyPending();
    }

    protected boolean hasPending() {
        return mPendingThermal != null || mPendingTouch != 0;
    }

    /** Writes only what is still pending, so a retry never resets accepted touch modes. */
    protected void applyPending() {
        if (mPendingThermal != null) {
            if (applyThermalState(mPendingThermal)) {
                mPendingThermal = null;
            } else if (FileUtils.fileExists(THERMAL_SCONFIG)
                    && !FileUtils.isFileWritable(THERMAL_SCONFIG)) {
                Log.e("ThermalUtils", "Thermal profile write denied: " + mPendingThermal);
                mPendingThermal = null;
            }
        }
        int previous = mRestoreTouch;
        for (int i = 0; i < TOUCH_MODES.length; i++) {
            int bit = 1 << i;
            if ((mPendingTouch & bit) == 0 || !writeTouchMode(i)) continue;
            mPendingTouch &= ~bit;
            if (mTouchValues != null) {
                mRestoreTouch |= bit;
            } else {
                mRestoreTouch &= ~bit;
                if (i == GAME_MODE_INDEX) {
                    mRestoreTouch |= 1 << EDGE_FILTER_INDEX;
                    mPendingTouch |= 1 << EDGE_FILTER_INDEX;
                }
            }
        }
        if (previous != mRestoreTouch) {
            mSharedPrefs.edit().remove(TOUCH_MODE_CHANGED)
                    .putInt(TOUCH_RESTORE_MASK, mRestoreTouch).apply();
        }
    }

    private boolean writeTouchMode(int index) {
        int mode = TOUCH_MODES[index];
        if (mTouchValues != null) {
            // Surface.ROTATION_* match the driver's values; read it at the time of writing
            return TouchFeatureUtils.setModeValue(mode,
                    index == ROTATION_INDEX ? mDisplay.getRotation() : mTouchValues[index]);
        }
        return index == EDGE_FILTER_INDEX
                ? EdgeFilterUtils.apply(mContext) : TouchFeatureUtils.resetMode(mode);
    }

    /** Returns null unless the app's touch settings are enabled. */
    private int[] readTouchValues(String packageName) {
        String values = mSharedPrefs.getString(packageName, null);

        if (values == null || values.isEmpty()) {
            return null;
        }

        String[] value = values.split(",");
        if (value.length <= Constants.TOUCH_RESISTANT) {
            return null;
        }

        final int gameMode;
        final int touchResponse;
        final int touchSensitivity;
        final int touchResistant;
        try {
            gameMode = Integer.parseInt(value[Constants.TOUCH_GAME_MODE]);
            touchResponse = Integer.parseInt(value[Constants.TOUCH_RESPONSE]);
            touchSensitivity = Integer.parseInt(value[Constants.TOUCH_SENSITIVITY]);
            touchResistant = Integer.parseInt(value[Constants.TOUCH_RESISTANT]);
        } catch (NumberFormatException e) {
            return null;
        }
        if (gameMode != 1) {
            return null;
        }
        int touchActiveMode = (touchResponse != 0 && touchSensitivity != 0 && touchResistant != 0)
                ? 1 : 0;

        // Same order as TOUCH_MODES, the rotation is filled in when writing
        return new int[] {
                gameMode, touchActiveMode, touchResponse, touchSensitivity, touchResistant, 0
        };
    }

    protected void updateTouchRotation() {
        if (mTouchValues != null) {
            mPendingTouch |= 1 << ROTATION_INDEX;
            applyPending();
        }
    }
}
