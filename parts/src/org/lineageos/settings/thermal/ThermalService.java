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

import android.app.ActivityManager;
import android.app.ActivityTaskManager;
import android.app.ActivityTaskManager.RootTaskInfo;
import android.app.IActivityTaskManager;
import android.app.Service;
import android.app.TaskStackListener;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.RemoteException;
import android.os.UserHandle;
import android.util.Log;

public class ThermalService extends Service {

    private static final String TAG = "ThermalService";
    private static final boolean DEBUG = false;
    // Delays before retrying rejected sysfs or HAL writes
    private static final long[] RETRY_DELAYS_MS = {1000, 3000, 10000};

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private boolean mScreenOn;
    private String mCurrentApp;
    private int mRetryCount;
    private int mStopAfterRestore;
    private ThermalUtils mThermalUtils;

    private IActivityTaskManager mActivityTaskManager;

    private final BroadcastReceiver mIntentReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (mStopAfterRestore != 0) return;
            switch (intent.getAction()) {
                case Intent.ACTION_SCREEN_ON -> setScreenOn(true);
                case Intent.ACTION_SCREEN_OFF -> setScreenOn(false);
                default -> updateForegroundApp(true); // User switch
            }
        }
    };

    private final Runnable mRetry = new Runnable() {
        @Override
        public void run() {
            if (mCurrentApp != null && ActivityManager.getCurrentUser() != UserHandle.USER_SYSTEM) {
                suspend();
                return;
            }
            mThermalUtils.applyPending();
            if (mThermalUtils.hasPending()) {
                if (++mRetryCount < RETRY_DELAYS_MS.length) {
                    mHandler.postDelayed(this, RETRY_DELAYS_MS[mRetryCount]);
                    return;
                }
                Log.w(TAG, "Could not apply the whole thermal profile");
            }
            if (mStopAfterRestore != 0) stopSelf(mStopAfterRestore);
        }
    };

    @Override
    public void onCreate() {
        if (DEBUG) Log.d(TAG, "Creating service");
        mThermalUtils = new ThermalUtils(this);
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
        if (!mThermalUtils.hasProfiles()) {
            mStopAfterRestore = startId;
            setScreenOn(false);
            if (!mThermalUtils.hasPending()) stopSelf(startId);
            return START_NOT_STICKY;
        }
        mStopAfterRestore = 0;
        setScreenOn(getSystemService(PowerManager.class).isInteractive());
        return START_STICKY;
    }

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
        if (mScreenOn) setScreenOn(false);
        mHandler.removeCallbacks(mRetry);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (mScreenOn && mCurrentApp != null) {
            if (ActivityManager.getCurrentUser() != UserHandle.USER_SYSTEM) {
                suspend();
                return;
            }
            mThermalUtils.updateTouchRotation();
            retryIfPending();
        }
    }

    private void registerReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_BACKGROUND);
        filter.addAction(Intent.ACTION_USER_FOREGROUND);
        this.registerReceiver(mIntentReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
    }

    private void setScreenOn(boolean screenOn) {
        mScreenOn = screenOn;
        if (screenOn) {
            updateForegroundApp(true);
        } else {
            suspend();
        }
    }

    private void suspend() {
        mCurrentApp = null;
        mThermalUtils.restoreDefaults();
        retryIfPending();
    }

    // A new request replaces the retries of the previous one
    private void retryIfPending() {
        mHandler.removeCallbacks(mRetry);
        if (mThermalUtils.hasPending()) {
            mRetryCount = 0;
            mHandler.postDelayed(mRetry, RETRY_DELAYS_MS[0]);
        }
    }

    private void updateForegroundApp(boolean force) {
        if (!mScreenOn) {
            return;
        }
        // The profiles belong to the system user, its work profiles keep it current
        if (ActivityManager.getCurrentUser() != UserHandle.USER_SYSTEM) {
            if (force || mCurrentApp != null) {
                suspend();
            }
            return;
        }
        if (mActivityTaskManager == null) {
            return;
        }

        try {
            final RootTaskInfo info = mActivityTaskManager.getFocusedRootTaskInfo();
            if (info == null || info.topActivity == null) {
                return;
            }

            String foregroundApp = info.topActivity.getPackageName();
            if (force || !foregroundApp.equals(mCurrentApp)) {
                mCurrentApp = foregroundApp;
                mThermalUtils.setThermalProfile(foregroundApp);
                retryIfPending();
            } else if (mThermalUtils.hasPending()) {
                mThermalUtils.applyPending();
            }
        } catch (RemoteException e) {
            Log.e(TAG, "Failed to update thermal profile", e);
        }
    }

    private final TaskStackListener mTaskListener = new TaskStackListener() {
        @Override
        public void onTaskStackChanged() {
            // Serialize with screen and configuration events on the main thread
            getMainExecutor().execute(() -> updateForegroundApp(false));
        }
    };
}
