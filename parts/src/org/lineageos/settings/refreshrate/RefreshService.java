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

import android.app.ActivityManager;
import android.app.ActivityTaskManager;
import android.app.ActivityTaskManager.RootTaskInfo;
import android.app.IActivityTaskManager;
import android.app.TaskStackListener;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.UserHandle;
import android.util.Log;

public class RefreshService extends Service {

    private static final String TAG = "RefreshService";
    private static final boolean DEBUG = true;

    private boolean mScreenOn;
    private String mPreviousApp;
    private RefreshUtils mRefreshUtils;
    private IActivityTaskManager mActivityTaskManager;

    private final BroadcastReceiver mIntentReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            switch (intent.getAction()) {
                case Intent.ACTION_SCREEN_ON -> mScreenOn = true;
                case Intent.ACTION_SCREEN_OFF -> {
                    mScreenOn = false;
                    mPreviousApp = null;
                }
            }
            // Also re-evaluates after a user switch
            updateForegroundApp(true);
        }
    };

    private final ContentObserver mRateObserver =
            new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override
        public void onChange(boolean selfChange) {
            mRefreshUtils.onRatesChanged();
        }
    };

    @Override
    public void onCreate() {
        if (DEBUG) Log.d(TAG, "Creating service");
        mRefreshUtils = new RefreshUtils(this);
        mRefreshUtils.registerRateObserver(mRateObserver);
        try {
            mActivityTaskManager = ActivityTaskManager.getService();
            mActivityTaskManager.registerTaskStackListener(mTaskListener);
        } catch (RemoteException e) {
            // Do nothing
        }
        registerReceiver();
        super.onCreate();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (DEBUG) Log.d(TAG, "Starting service");
        if (!mRefreshUtils.shouldMonitor()) {
            mScreenOn = false;
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        mScreenOn = getSystemService(PowerManager.class).isInteractive();
        updateForegroundApp(true);
        return START_STICKY;
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        if (!isForegroundUser()) {
            release();
        } else if (mScreenOn) {
            mRefreshUtils.onConfigurationChanged(config);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void registerReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_BACKGROUND);
        filter.addAction(Intent.ACTION_USER_FOREGROUND);
        this.registerReceiver(mIntentReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
    }

    // Work profiles keep their parent current, so the parent's settings apply to them
    private boolean isForegroundUser() {
        return ActivityManager.getCurrentUser() == UserHandle.myUserId();
    }

    private void release() {
        mPreviousApp = null;
        mRefreshUtils.release();
    }

    private void updateForegroundApp(boolean force) {
        if (!isForegroundUser()) {
            release();
            return;
        }
        if (!mScreenOn || mActivityTaskManager == null) {
            return;
        }

        try {
            final RootTaskInfo info = mActivityTaskManager.getFocusedRootTaskInfo();
            if (info == null || info.topActivity == null) {
                return;
            }

            String foregroundApp = info.topActivity.getPackageName();
            if (force || !foregroundApp.equals(mPreviousApp)) {
                mRefreshUtils.setRefreshRate(foregroundApp);
                mPreviousApp = foregroundApp;
            }
        } catch (RemoteException | SecurityException e) {
            Log.e(TAG, "Failed to update refresh rate", e);
        }
    }

    private final TaskStackListener mTaskListener = new TaskStackListener() {
        @Override
        public void onTaskStackChanged() {
            getMainExecutor().execute(() -> updateForegroundApp(false));
        }
    };

    @Override
    public void onDestroy() {
        if (mActivityTaskManager != null) {
            try {
                mActivityTaskManager.unregisterTaskStackListener(mTaskListener);
            } catch (RemoteException e) {
                // Do nothing
            }
        }
        unregisterReceiver(mIntentReceiver);
        getContentResolver().unregisterContentObserver(mRateObserver);
        mScreenOn = false;
        super.onDestroy();
    }
}
