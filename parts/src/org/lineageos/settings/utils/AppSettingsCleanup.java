// SPDX-License-Identifier: Apache-2.0

package org.lineageos.settings.utils;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.UserHandle;
import android.os.UserManager;
import android.util.Log;

import androidx.preference.PreferenceManager;

import org.lineageos.settings.gamebar.GameBarAppSelectorFragment;
import org.lineageos.settings.refreshrate.RefreshUtils;
import org.lineageos.settings.thermal.ThermalUtils;

import java.util.HashSet;
import java.util.Set;

/** Drops the per-app settings of packages that no profile of this user has anymore. */
public final class AppSettingsCleanup {

    private static final String TAG = "AppSettingsCleanup";
    private static final PackageManager.ApplicationInfoFlags FLAGS =
            PackageManager.ApplicationInfoFlags.of(PackageManager.MATCH_UNINSTALLED_PACKAGES
                    | PackageManager.MATCH_ARCHIVED_PACKAGES | PackageManager.MATCH_DIRECT_BOOT_AWARE
                    | PackageManager.MATCH_DIRECT_BOOT_UNAWARE);

    public static void removeOrphans(Context context) {
        Set<String> packages = ThermalUtils.getConfiguredPackages(context);
        packages.addAll(RefreshUtils.getConfiguredPackages(context));
        packages.addAll(getAutoApps(PreferenceManager.getDefaultSharedPreferences(context)));
        if (!packages.isEmpty()) removeIfGone(context, packages);
    }

    public static void removeIfGone(Context context, String packageName) {
        removeIfGone(context, Set.of(packageName));
    }

    private static void removeIfGone(Context context, Set<String> packages) {
        UserManager users = context.getSystemService(UserManager.class);
        try {
            if (!users.isUserUnlocked()) return;
            int[] profiles = users.getProfileIdsWithDisabled(UserHandle.myUserId());
            if (profiles.length == 0) return;
            for (String name : packages) {
                if (!isPresent(context.getPackageManager(), profiles, name)) {
                    remove(context, name);
                }
            }
        } catch (SecurityException | IllegalStateException e) {
            Log.w(TAG, "Could not check installed profiles or remove app settings", e);
        }
    }

    private static boolean isPresent(PackageManager pm, int[] profiles, String packageName) {
        for (int userId : profiles) {
            try {
                pm.getApplicationInfoAsUser(packageName, FLAGS, userId);
                return true;
            } catch (PackageManager.NameNotFoundException e) {
                // Not in this profile
            }
        }
        return false;
    }

    private static void remove(Context context, String packageName) {
        ThermalUtils.removePackage(context, packageName);
        RefreshUtils.removePackage(context, packageName);

        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        Set<String> autoApps = getAutoApps(prefs);
        if (autoApps.contains(packageName)) {
            Set<String> remaining = new HashSet<>(autoApps);
            remaining.remove(packageName);
            prefs.edit().putStringSet(GameBarAppSelectorFragment.PREF_AUTO_APPS, remaining)
                    .apply();
        }
    }

    private static Set<String> getAutoApps(SharedPreferences prefs) {
        return prefs.getStringSet(GameBarAppSelectorFragment.PREF_AUTO_APPS, Set.of());
    }
}
