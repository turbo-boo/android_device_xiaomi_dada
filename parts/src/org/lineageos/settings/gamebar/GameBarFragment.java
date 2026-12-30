/*
 * Copyright (C) 2025 kenway214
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

package org.lineageos.settings.gamebar;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceManager;
import androidx.preference.SwitchPreferenceCompat;

import com.android.settingslib.widget.MainSwitchPreference;

import org.lineageos.settings.R;

public class GameBarFragment extends PreferenceFragmentCompat {

    // Enabled while either display mode is on.
    private static final String[] OVERLAY_CATEGORIES = {
            "game_bar_overlay_features",
            "game_bar_customization",
            "game_bar_split_config",
            "game_bar_gesture_controls",
    };

    private GameDataExport mExport;
    private SharedPreferences mPrefs;
    private MainSwitchPreference mMasterSwitch;
    private SwitchPreferenceCompat mAutoEnableSwitch;
    private ListPreference mOverlayFormatPref;
    private Preference mCaptureStartPref;
    private Preference mCaptureStopPref;
    private Preference mCaptureExportPref;

    // The tile and the overlay change preferences while this is shown.
    private final SharedPreferences.OnSharedPreferenceChangeListener mPrefsListener =
            (prefs, key) -> onGameBarPreferenceChanged(key);
    private final Runnable mCaptureListener = this::updateCapturePreferences;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.game_bar_preferences, rootKey);

        Context context = requireContext();
        // GameBar applies preference changes and ends captures, so it must exist.
        GameBar.getInstance(context);
        mExport = GameDataExport.getInstance(context);
        mPrefs = PreferenceManager.getDefaultSharedPreferences(context);

        mMasterSwitch       = findPreference("game_bar_enable");
        mAutoEnableSwitch   = findPreference("game_bar_auto_enable");
        mOverlayFormatPref  = findPreference("game_bar_format");
        mCaptureStartPref   = findPreference("game_bar_capture_start");
        mCaptureStopPref    = findPreference("game_bar_capture_stop");
        mCaptureExportPref  = findPreference("game_bar_capture_export");

        findPreference("game_bar_app_selector").setOnPreferenceClickListener(pref -> {
            startActivity(new Intent(getContext(), GameBarAppSelectorActivity.class));
            return true;
        });
        findPreference("game_bar_app_remover").setOnPreferenceClickListener(pref -> {
            startActivity(new Intent(getContext(), GameBarAppRemoverActivity.class));
            return true;
        });

        mMasterSwitch.setOnPreferenceChangeListener((pref, newValue) -> {
            if ((boolean) newValue && !Settings.canDrawOverlays(getContext())) {
                Toast.makeText(getContext(), R.string.overlay_permission_required,
                        Toast.LENGTH_SHORT).show();
                return false;
            }
            return true;
        });

        mCaptureStartPref.setOnPreferenceClickListener(pref -> {
            if (mExport.hasUnexportedData()) {
                confirmDiscard();
            } else {
                startCapture();
            }
            return true;
        });
        mCaptureStopPref.setOnPreferenceClickListener(pref -> {
            mExport.stopCapture();
            Toast.makeText(getContext(), R.string.game_bar_capture_stopped,
                    Toast.LENGTH_SHORT).show();
            return true;
        });
        mCaptureExportPref.setOnPreferenceClickListener(pref -> {
            mExport.export();
            return true;
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        Context context = requireContext();
        if (!hasUsageStatsPermission(context)) {
            requestUsageStatsPermission();
        }
        mPrefs.registerOnSharedPreferenceChangeListener(mPrefsListener);
        mExport.addStateListener(mCaptureListener);
        mOverlayFormatPref.setValue(mPrefs.getString("game_bar_format", "full"));
        syncDisplayModes();

        Intent monitor = new Intent(context, GameBarMonitorService.class);
        if (isDisplayEnabled()) {
            context.startService(monitor);
        } else {
            context.stopService(monitor);
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        mPrefs.unregisterOnSharedPreferenceChangeListener(mPrefsListener);
        mExport.removeStateListener(mCaptureListener);
    }

    private void onGameBarPreferenceChanged(String key) {
        if ("game_bar_enable".equals(key) || "game_bar_auto_enable".equals(key)) {
            syncDisplayModes();
            // The service shows or hides the overlay, and stops itself when both are off.
            requireContext().startService(
                    new Intent(requireContext(), GameBarMonitorService.class));
        } else if ("game_bar_format".equals(key)) {
            mOverlayFormatPref.setValue(mPrefs.getString(key, "full"));
        }
    }

    private boolean isDisplayEnabled() {
        return mPrefs.getBoolean("game_bar_enable", false)
                || mPrefs.getBoolean("game_bar_auto_enable", false);
    }

    /** Shows the stored display modes and enables what depends on them. */
    private void syncDisplayModes() {
        mMasterSwitch.setChecked(mPrefs.getBoolean("game_bar_enable", false));
        mAutoEnableSwitch.setChecked(mPrefs.getBoolean("game_bar_auto_enable", false));
        boolean enabled = isDisplayEnabled();
        for (String key : OVERLAY_CATEGORIES) {
            findPreference(key).setEnabled(enabled);
        }
        updateCapturePreferences();
    }

    private void updateCapturePreferences() {
        boolean capturing = mExport.isCapturing();
        mCaptureStartPref.setEnabled(!capturing && isDisplayEnabled());
        mCaptureStopPref.setEnabled(capturing);
        mCaptureExportPref.setEnabled(mExport.hasData());
    }

    private void confirmDiscard() {
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.game_bar_capture_discard_title)
                .setMessage(R.string.game_bar_capture_discard_message)
                .setPositiveButton(R.string.game_bar_capture_discard_confirm, (dialog, which) -> {
                    // The tile may have turned the overlay off meanwhile.
                    if (!isDisplayEnabled()) return;
                    mExport.discard();
                    startCapture();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void startCapture() {
        if (!mExport.startCapture()) return;
        // Rows are only recorded while the overlay is shown.
        Toast.makeText(getContext(), mPrefs.getBoolean("game_bar_enable", false)
                ? R.string.game_bar_capture_started
                : R.string.game_bar_capture_started_auto, Toast.LENGTH_LONG).show();
    }

    private boolean hasUsageStatsPermission(Context context) {
        android.app.AppOpsManager appOps = (android.app.AppOpsManager)
                context.getSystemService(Context.APP_OPS_SERVICE);
        if (appOps == null) return false;
        int mode = appOps.checkOpNoThrow(
                android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
                android.os.Process.myUid(),
                context.getPackageName()
        );
        return (mode == android.app.AppOpsManager.MODE_ALLOWED);
    }

    private void requestUsageStatsPermission() {
        Intent intent = new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS);
        startActivity(intent);
    }
}
