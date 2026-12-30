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

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;

public class GameBarGpuInfo {

    private static final String GPU_USAGE_PATH = "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage";
    private static final String GPU_CLOCK_PATH = "/sys/class/kgsl/kgsl-3d0/gpuclk";
    private static final String GPU_TEMP_PATH  = "/sys/class/kgsl/kgsl-3d0/temp";

    /** Busy percentage, or -1. */
    public static int getGpuUsage() {
        String line = readLine(GPU_USAGE_PATH);
        if (line == null) {
            return -1;
        }
        try {
            return Integer.parseInt(line.replace("%", "").trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Frequency in MHz, or -1. */
    public static int getGpuClock() {
        String line = readLine(GPU_CLOCK_PATH);
        if (line == null) {
            return -1;
        }
        try {
            return (int) (Long.parseLong(line.trim()) / 1_000_000);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Temperature in degrees Celsius, or NaN. */
    public static float getGpuTemp() {
        String line = readLine(GPU_TEMP_PATH);
        if (line == null) {
            return Float.NaN;
        }
        try {
            return Float.parseFloat(line.trim()) / 1000f;
        } catch (NumberFormatException e) {
            return Float.NaN;
        }
    }

    private static String readLine(String path) {
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            return br.readLine();
        } catch (IOException e) {
            return null;
        }
    }
}
