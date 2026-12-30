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
import android.content.pm.PackageManager;
import android.util.Log;

import java.util.List;

public class ForegroundAppDetector {

    private static final String TAG = "ForegroundAppDetector";

    public static String getForegroundPackageName(Context context) {
        return getPackageName(getForegroundTask(context));
    }

    static String getPackageName(ActivityManager.RunningTaskInfo task) {
        if (task != null && task.topActivity != null) {
            return task.topActivity.getPackageName();
        }
        return "Unknown";
    }

    /** The focused visible leaf task, or null. In split screen this is the focused side. */
    public static ActivityManager.RunningTaskInfo getForegroundTask(Context context) {
        try {
            if (context.checkSelfPermission("android.permission.GET_TASKS")
                == PackageManager.PERMISSION_GRANTED) {

                ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
                List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
                if (tasks != null && !tasks.isEmpty()) {
                    return tasks.get(0);
                }
            } else {
                Log.w(TAG, "GET_TASKS permission not granted to this system app?");
            }
        } catch (Exception e) {
            Log.e(TAG, "getForegroundTask error: ", e);
        }
        return null;
    }
}
