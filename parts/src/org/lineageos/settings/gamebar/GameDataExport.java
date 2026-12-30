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

import android.content.Context;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;
import android.os.UserManager;
import android.util.Log;
import android.widget.Toast;

import org.lineageos.settings.R;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The GameBar performance log. All methods must be called on the main thread.
 *
 * Capture needs the user to be unlocked: the recording is kept in credential-encrypted
 * storage until it is exported and then replaced, or discarded.
 */
public class GameDataExport {

    private static final String TAG = "GameDataExport";

    private static GameDataExport sInstance;

    public static synchronized GameDataExport getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new GameDataExport(context.getApplicationContext());
        }
        return sInstance;
    }

    private final Context mContext;
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final List<Runnable> mStateListeners = new CopyOnWriteArrayList<>();
    private CaptureRecorder mRecorder;

    private final CaptureRecorder.Listener mRecorderListener = new CaptureRecorder.Listener() {
        @Override
        public void onStateChanged() {
            mMainHandler.post(() -> mStateListeners.forEach(Runnable::run));
        }

        @Override
        public void onStorageFailure() {
            showToast(mContext.getString(R.string.game_bar_capture_storage_stopped));
        }

        @Override
        public void onError(String message, IOException e) {
            Log.w(TAG, message, e);
        }
    };

    private GameDataExport(Context context) {
        mContext = context;
    }

    /** Null until the user has unlocked. */
    private CaptureRecorder recorder() {
        if (mRecorder == null && mContext.getSystemService(UserManager.class).isUserUnlocked()) {
            HandlerThread thread =
                    new HandlerThread("GameBarCapture", Process.THREAD_PRIORITY_BACKGROUND);
            thread.start();
            File dir = new File(
                    mContext.createCredentialProtectedStorageContext().getFilesDir(),
                    "gamebar_capture");
            mRecorder = new CaptureRecorder(
                    dir, new Handler(thread.getLooper())::post, mRecorderListener);
        }
        return mRecorder;
    }

    public boolean isCapturing() {
        return mRecorder != null && mRecorder.isCapturing();
    }

    /** Whether there is anything to export, including an already exported recording. */
    public boolean hasData() {
        CaptureRecorder recorder = recorder();
        return recorder != null && recorder.hasData();
    }

    /** Whether starting would require {@link #discard()} or an export first. */
    public boolean hasUnexportedData() {
        CaptureRecorder recorder = recorder();
        return recorder != null && recorder.hasUnexportedData();
    }

    /**
     * Starts a new recording, replacing an exported one. Returns false if already capturing, if
     * there is unexported data, or after telling the user why capture can't start.
     */
    public boolean startCapture() {
        CaptureRecorder recorder = recorder();
        if (recorder == null) {
            showToast(mContext.getString(R.string.game_bar_capture_locked));
            return false;
        }
        try {
            return recorder.start();
        } catch (IOException e) {
            Log.w(TAG, "Cannot start capture", e);
            showToast(mContext.getString(R.string.game_bar_capture_start_failed));
            return false;
        }
    }

    public void stopCapture() {
        if (mRecorder != null) mRecorder.stop();
    }

    /** Deletes a stopped recording, after the user has confirmed it. */
    public void discard() {
        CaptureRecorder recorder = recorder();
        if (recorder != null) recorder.discard();
    }

    /**
     * Records one sample. Values are saved as given, so numbers must be formatted with
     * {@link java.util.Locale#ROOT}; "N/A" marks a missing value.
     */
    public void addOverlayData(String dateTime,
                               String packageName,
                               String fps,
                               String batteryTemp,
                               String cpuUsage,
                               String cpuTemp,
                               String gpuUsage,
                               String gpuClock,
                               String gpuTemp) {
        if (mRecorder == null) return;

        mRecorder.add(dateTime, packageName, fps, batteryTemp, cpuUsage, cpuTemp, gpuUsage,
                gpuClock, gpuTemp);
    }

    /** Exports in the background to shared storage and reports the outcome to the user. */
    public void export() {
        CaptureRecorder recorder = recorder();
        if (recorder == null) {
            showToast(mContext.getString(R.string.game_bar_capture_export_failed));
            return;
        }
        recorder.export(Environment.getExternalStorageDirectory(), (status, file) -> {
            switch (status) {
                case SUCCESS:
                    showToast(mContext.getString(
                            R.string.game_bar_capture_exported, file.getPath()));
                    break;
                case EMPTY:
                    showToast(mContext.getString(R.string.game_bar_capture_export_empty));
                    break;
                case FAILED:
                    showToast(mContext.getString(R.string.game_bar_capture_export_failed));
                    break;
            }
        });
    }

    /** {@code listener} runs on the main thread when capture or the recording changes. */
    public void addStateListener(Runnable listener) {
        mStateListeners.add(listener);
    }

    public void removeStateListener(Runnable listener) {
        mStateListeners.remove(listener);
    }

    private void showToast(String message) {
        mMainHandler.post(() -> Toast.makeText(mContext, message, Toast.LENGTH_LONG).show());
    }
}
