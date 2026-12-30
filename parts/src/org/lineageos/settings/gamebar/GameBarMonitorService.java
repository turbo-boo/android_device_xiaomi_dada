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

import android.app.ActivityTaskManager;
import android.app.Service;
import android.app.TaskStackListener;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.IBinder;
import android.os.RemoteException;
import androidx.preference.PreferenceManager;
import java.util.Collections;
import java.util.Set;

public class GameBarMonitorService extends Service {

    private SharedPreferences mPrefs;
    private boolean mWatchingTasks;

    private final TaskStackListener mTaskListener = new TaskStackListener() {
        @Override
        public void onTaskFocusChanged(int taskId, boolean focused) {
            if (focused) onTaskStackChanged();
        }

        @Override
        public void onTaskStackChanged() {
            getMainExecutor().execute(() -> {
                if (mWatchingTasks) monitorForegroundApp();
            });
        }
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener mPrefsListener =
            new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override
                public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
                    if ("game_bar_enable".equals(key) || "game_bar_auto_enable".equals(key)
                            || GameBarAppSelectorFragment.PREF_AUTO_APPS.equals(key)) {
                        monitorForegroundApp();
                    }
                }
            };

    @Override
    public void onCreate() {
        super.onCreate();
        mPrefs = PreferenceManager.getDefaultSharedPreferences(this);
        mPrefs.registerOnSharedPreferenceChangeListener(mPrefsListener);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Sticky, so the overlay returns after the process is restarted.
        monitorForegroundApp();
        return START_STICKY;
    }

    private void watchTasks(boolean watch) {
        if (watch == mWatchingTasks) return;
        try {
            if (watch) {
                ActivityTaskManager.getService().registerTaskStackListener(mTaskListener);
            } else {
                ActivityTaskManager.getService().unregisterTaskStackListener(mTaskListener);
            }
            mWatchingTasks = watch;
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    private void monitorForegroundApp() {
        boolean manual = mPrefs.getBoolean("game_bar_enable", false);
        boolean auto = mPrefs.getBoolean("game_bar_auto_enable", false);
        Set<String> apps = mPrefs.getStringSet(
                GameBarAppSelectorFragment.PREF_AUTO_APPS, Collections.emptySet());
        watchTasks(auto && !manual && !apps.isEmpty());

        GameBar gameBar = GameBar.getInstance(this);
        if (manual || (mWatchingTasks && apps.contains(
                ForegroundAppDetector.getForegroundPackageName(this)))) {
            gameBar.show();
        } else {
            gameBar.hide();
        }
        if (!manual && !auto) stopSelf();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        watchTasks(false);
        mPrefs.unregisterOnSharedPreferenceChangeListener(mPrefsListener);
    }
}
