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

import android.app.AlertDialog;
import android.os.Bundle;

import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import com.android.settingslib.widget.SettingsBasePreferenceFragment;

import org.lineageos.settings.PartsApplication;
import org.lineageos.settings.R;

public class ChargeSettingsFragment extends SettingsBasePreferenceFragment
        implements ChargeUtils.Listener {
    private ChargeUtils mCharging;
    private ChargeUtils.Vote mVote;
    private SwitchPreferenceCompat mSwitch;
    private Preference mRelease;
    private AlertDialog mConfirmation;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        setPreferencesFromResource(R.xml.charge_settings, rootKey);
        mCharging = PartsApplication.charging(requireContext());
        mSwitch = findPreference(ChargeUtils.PREF_BYPASS_CHARGE);
        mRelease = findPreference("clear_bypass_charge");
        mSwitch.setEnabled(false);
        mRelease.setVisible(false);
        if (mCharging == null) {
            mSwitch.setSummary(R.string.charge_owner_only);
            return;
        }
        mRelease.setOnPreferenceClickListener(preference -> {
            mCharging.release(true);
            return true;
        });
        mSwitch.setOnPreferenceChangeListener((preference, value) -> {
            if ((Boolean) value) {
                confirmEnable(mVote);
            } else {
                mCharging.release(true);
            }
            return false;
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        if (mCharging != null) mCharging.listen(this);
    }

    @Override
    public void onPause() {
        if (mCharging != null) mCharging.stopListening(this);
        mSwitch.setEnabled(false);
        if (mConfirmation != null) mConfirmation.dismiss();
        super.onPause();
    }

    private void confirmEnable(ChargeUtils.Vote vote) {
        if (mConfirmation != null) return;
        mConfirmation = new AlertDialog.Builder(requireContext())
                .setTitle(R.string.charge_bypass_title)
                .setMessage(R.string.charge_bypass_warning)
                .setPositiveButton(android.R.string.ok, (dialog, which) ->
                        mCharging.request(vote, false))
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(dialog -> {
                    mConfirmation = null;
                    mCharging.refresh();
                })
                .show();
    }

    @Override
    public void onVoteChanged(ChargeUtils.Vote vote) {
        if (mConfirmation != null && (vote.connection != mVote.connection || vote.enabled)) {
            mConfirmation.dismiss();
        }
        mVote = vote;
        mRelease.setVisible(vote == ChargeUtils.Vote.UNKNOWN);
        mSwitch.setVisible(vote != ChargeUtils.Vote.UNKNOWN);
        mSwitch.setEnabled(vote.connection >= 0);
        mSwitch.setChecked(vote.enabled);
        mSwitch.setSummary(vote == ChargeUtils.Vote.UNSUPPORTED
                ? R.string.charge_bypass_unavailable : R.string.charge_bypass_summary);
    }
}
