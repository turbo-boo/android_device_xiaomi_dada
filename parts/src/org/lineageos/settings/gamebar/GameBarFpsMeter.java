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

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.WindowManager;
import android.window.TaskFpsCallback;

import androidx.preference.PreferenceManager;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;

public class GameBarFpsMeter {

    private static final String TAG = "GameBarFpsMeter";
    // Time allowed beyond one overlay update for the next report.
    private static final long STALENESS_MARGIN_MS = 2000;
    private static final long TASK_CHECK_INTERVAL_MS = 1000;
    private static final String LEGACY_FPS_PATH = "/sys/class/drm/card0-sde-crtc-0/measured_fps";

    private static GameBarFpsMeter sInstance;
    private final Context mContext;
    private final WindowManager mWindowManager;
    private final SharedPreferences mPrefs;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    // Negative until the current registration reports.
    private float mCurrentFps = -1f;
    // Non-null while registered. Reports from any other instance are outdated.
    private TaskFpsCallback mTaskFpsCallback;
    private boolean mStarted = false;
    private int mCurrentTaskId = -1;
    private long mLastFpsUpdateTime;

    public static synchronized GameBarFpsMeter getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new GameBarFpsMeter(context.getApplicationContext());
        }
        return sInstance;
    }

    private GameBarFpsMeter(Context context) {
        mContext = context;
        mWindowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        mPrefs = PreferenceManager.getDefaultSharedPreferences(mContext);
    }

    /** Must be called on the main thread, like {@link #stop()}. */
    public void start() {
        if (!"new".equals(mPrefs.getString("game_bar_fps_method", "new"))) {
            stop();
            return;
        }
        if (mStarted) return;

        mStarted = true;
        mTaskCheckRunnable.run();
    }

    public void stop() {
        mStarted = false;
        mHandler.removeCallbacks(mTaskCheckRunnable);
        unregisterCallback();
    }

    /** Measures {@code taskId} from now on, dropping what was reported for another task. */
    void follow(int taskId) {
        if (!mStarted || taskId <= 0 || taskId == mCurrentTaskId) return;
        unregisterCallback();
        registerCallback(taskId);
    }

    private void registerCallback(int taskId) {
        TaskFpsCallback callback = new TaskFpsCallback() {
            @Override
            public void onFpsReported(float fps) {
                // 0 is a real reading: nothing was presented.
                if (this != mTaskFpsCallback || !(fps >= 0f) || Float.isInfinite(fps)) return;
                mCurrentFps = fps;
                mLastFpsUpdateTime = SystemClock.uptimeMillis();
            }
        };
        try {
            mWindowManager.registerTaskFpsCallback(taskId, mContext.getMainExecutor(), callback);
        } catch (RuntimeException e) {
            // The task may be gone already; the next check tries again.
            Log.w(TAG, "Failed to register FPS callback for task " + taskId, e);
            return;
        }
        mTaskFpsCallback = callback;
        mCurrentTaskId = taskId;
        mLastFpsUpdateTime = SystemClock.uptimeMillis();
    }

    private void unregisterCallback() {
        mCurrentFps = -1f;
        mCurrentTaskId = -1;
        if (mTaskFpsCallback == null) return;

        TaskFpsCallback callback = mTaskFpsCallback;
        mTaskFpsCallback = null;
        try {
            mWindowManager.unregisterTaskFpsCallback(callback);
        } catch (RuntimeException e) {
            Log.w(TAG, "Failed to unregister FPS callback", e);
        }
    }

    public float getFps() {
        String method = mPrefs.getString("game_bar_fps_method", "new");
        if ("legacy".equals(method)) {
            return readLegacyFps();
        } else {
            return mCurrentFps;
        }
    }

    private float readLegacyFps() {
        try (BufferedReader br = new BufferedReader(new FileReader(LEGACY_FPS_PATH))) {
            String line = br.readLine();
            if (line != null && line.startsWith("fps:")) {
                String[] parts = line.split("\\s+");
                if (parts.length >= 2) {
                    return Float.parseFloat(parts[1].trim());
                }
            }
        } catch (IOException | NumberFormatException e) {
        }
        return -1f;
    }

    private final Runnable mTaskCheckRunnable = new Runnable() {
        @Override
        public void run() {
            if (!mStarted) return;

            // The leaf task, as a split screen root task would include both apps.
            ActivityManager.RunningTaskInfo task =
                    ForegroundAppDetector.getForegroundTask(mContext);
            int taskId = task != null ? task.taskId : -1;
            boolean stale = SystemClock.uptimeMillis() - mLastFpsUpdateTime
                    > GameBar.getUpdateIntervalMs(mPrefs) + STALENESS_MARGIN_MS;
            if (stale || (taskId > 0 && taskId != mCurrentTaskId)) {
                unregisterCallback();
                if (taskId > 0) registerCallback(taskId);
            }
            mHandler.postDelayed(this, TASK_CHECK_INTERVAL_MS);
        }
    };
}
