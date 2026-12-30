// SPDX-License-Identifier: Apache-2.0

package org.lineageos.settings.utils;

import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Per-app modes stored as prefix=package,package,:prefix=package, with state 0 unassigned. */
public final class AppProfiles {
    private final SharedPreferences mPrefs;
    private final String mKey;
    private final String[] mPrefixes;
    private final List<Set<String>> mGroups = new ArrayList<>();
    private String mLoaded;

    public AppProfiles(SharedPreferences prefs, String key, String... prefixes) {
        mPrefs = prefs;
        mKey = key;
        mPrefixes = prefixes;
    }

    private void load() {
        String value = mPrefs.getString(mKey, "");
        if (value.equals(mLoaded)) return;

        mGroups.clear();
        String[] groups = value.split(":");
        for (int i = 0; i < mPrefixes.length; i++) {
            Set<String> packages = new LinkedHashSet<>();
            if (i < groups.length && groups[i].startsWith(mPrefixes[i])) {
                String names = groups[i].substring(mPrefixes[i].length());
                for (String name : names.split(",")) {
                    if (!name.isEmpty()) packages.add(name);
                }
            }
            mGroups.add(packages);
        }
        mLoaded = value;
    }

    public boolean hasProfiles() {
        load();
        for (Set<String> group : mGroups) {
            if (!group.isEmpty()) return true;
        }
        return false;
    }

    public Set<String> getPackages() {
        load();
        Set<String> packages = new LinkedHashSet<>();
        for (Set<String> group : mGroups) {
            packages.addAll(group);
        }
        return packages;
    }

    public int getState(String packageName) {
        load();
        for (int i = 0; i < mGroups.size(); i++) {
            if (mGroups.get(i).contains(packageName)) return i + 1;
        }
        return 0;
    }

    public void setState(String packageName, int state) {
        load();
        StringBuilder value = new StringBuilder();
        for (int i = 0; i < mGroups.size(); i++) {
            Set<String> group = mGroups.get(i);
            if (i + 1 == state) {
                group.add(packageName);
            } else {
                group.remove(packageName);
            }
            if (i > 0) value.append(':');
            value.append(mPrefixes[i]);
            for (String name : group) value.append(name).append(',');
        }
        mLoaded = value.toString();
        mPrefs.edit().putString(mKey, mLoaded).apply();
    }
}
