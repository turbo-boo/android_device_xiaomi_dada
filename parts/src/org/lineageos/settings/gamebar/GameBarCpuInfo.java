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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class GameBarCpuInfo {

    private static final String CPUFREQ_DIR = "/sys/devices/system/cpu/cpufreq";

    private static long sPrevIdle = -1;
    private static long sPrevTotal = -1;

    private static String sCpuTempPath;
    private static List<CpuPolicy> sPolicies;

    private static final class CpuPolicy {
        final String path;
        final List<Integer> cpus;

        CpuPolicy(String path, List<Integer> cpus) {
            this.path = path;
            this.cpus = cpus;
        }
    }

    /** Cores sharing a frequency; {@code mhz} is -1 if unknown. */
    public static final class CoreFreq {
        final String cores;
        final boolean online;
        final int mhz;

        CoreFreq(String cores, boolean online, int mhz) {
            this.cores = cores;
            this.online = online;
            this.mhz = mhz;
        }
    }

    /** Busy percentage since the previous call, or -1 without a previous call to compare with. */
    public static int getCpuUsage() {
        String line = readLine("/proc/stat");
        if (line == null || !line.startsWith("cpu ")) return -1;
        String[] parts = line.split("\\s+");
        if (parts.length < 8) return -1;

        try {
            long user    = Long.parseLong(parts[1]);
            long nice    = Long.parseLong(parts[2]);
            long system  = Long.parseLong(parts[3]);
            long idle    = Long.parseLong(parts[4]);
            long iowait  = Long.parseLong(parts[5]);
            long irq     = Long.parseLong(parts[6]);
            long softirq = Long.parseLong(parts[7]);
            long steal   = parts.length > 8 ? Long.parseLong(parts[8]) : 0;

            long total = user + nice + system + idle + iowait + irq + softirq + steal;

            if (sPrevTotal != -1 && total != sPrevTotal) {
                long diffTotal = total - sPrevTotal;
                long diffIdle  = idle - sPrevIdle;
                long usage = 100 * (diffTotal - diffIdle) / diffTotal;
                sPrevTotal = total;
                sPrevIdle  = idle;
                return (int) usage;
            } else {

                sPrevTotal = total;
                sPrevIdle  = idle;
                return -1;
            }
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static void resetCpuUsage() {
        sPrevTotal = -1;
        sPrevIdle = -1;
    }

    /** One entry per cpufreq policy, plus one for any of its cores that are offline. */
    public static List<CoreFreq> getCpuFrequencies() {
        List<CoreFreq> result = new ArrayList<>();
        for (CpuPolicy policy : getPolicies()) {
            List<Integer> online = readCpuList(policy.path + "/affected_cpus");
            List<Integer> offline = new ArrayList<>(policy.cpus);
            offline.removeAll(online);
            if (!online.isEmpty()) {
                result.add(new CoreFreq(formatCpuList(online), true,
                        readMhz(policy.path + "/scaling_cur_freq")));
            }
            if (!offline.isEmpty()) {
                result.add(new CoreFreq(formatCpuList(offline), false, -1));
            }
        }
        return result;
    }

    private static List<CpuPolicy> getPolicies() {
        if (sPolicies != null) return sPolicies;

        List<CpuPolicy> policies = new ArrayList<>();
        java.io.File[] dirs = new java.io.File(CPUFREQ_DIR)
                .listFiles((dir, name) -> name.matches("policy\\d+"));
        if (dirs != null) {
            for (java.io.File dir : dirs) {
                List<Integer> cpus = readCpuList(dir.getPath() + "/related_cpus");
                if (!cpus.isEmpty()) policies.add(new CpuPolicy(dir.getPath(), cpus));
            }
        }
        policies.sort(Comparator.comparingInt(policy -> policy.cpus.get(0)));
        if (!policies.isEmpty()) sPolicies = policies;
        return policies;
    }

    private static List<Integer> readCpuList(String path) {
        List<Integer> cpus = new ArrayList<>();
        String line = readLine(path);
        if (line == null) return cpus;
        for (String cpu : line.trim().split("\\s+")) {
            try {
                cpus.add(Integer.parseInt(cpu));
            } catch (NumberFormatException ignored) {}
        }
        return cpus;
    }

    /** Ranges of ascending core numbers, such as "0-3,5". */
    static String formatCpuList(List<Integer> cpus) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cpus.size(); i++) {
            int first = cpus.get(i);
            int last = first;
            while (i + 1 < cpus.size() && cpus.get(i + 1) == last + 1) {
                last = cpus.get(++i);
            }
            if (sb.length() > 0) sb.append(',');
            sb.append(first);
            if (last != first) sb.append('-').append(last);
        }
        return sb.toString();
    }

    private static int readMhz(String path) {
        String line = readLine(path);
        if (line == null) return -1;
        try {
            return Integer.parseInt(line.trim()) / 1000;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** CPU temperature in degrees Celsius, or NaN. */
    public static float getCpuTemp() {
        if (sCpuTempPath == null) {
            sCpuTempPath = findCpuTempPath();
        }
        String line = sCpuTempPath != null ? readLine(sCpuTempPath) : null;
        if (line == null) return Float.NaN;
        try {
            return Float.parseFloat(line.trim()) / 1000f;
        } catch (NumberFormatException e) {
            return Float.NaN;
        }
    }

    private static String findCpuTempPath() {
        java.io.File thermalDir = new java.io.File("/sys/class/thermal");
        java.io.File[] zones = thermalDir.listFiles(
                (dir, name) -> name.matches("thermal_zone\\d+"));
        if (zones == null) {
            return null;
        }

        String fallback = null;
        for (java.io.File zone : zones) {
            String type = readLine(zone.getAbsolutePath() + "/type");
            if (type == null) {
                continue;
            }
            type = type.trim();
            String tempPath = zone.getAbsolutePath() + "/temp";
            if ("cpu_therm".equals(type)) {
                return tempPath;
            }
            if (fallback == null && type.toLowerCase().contains("cpu")) {
                fallback = tempPath;
            }
        }
        return fallback;
    }

    private static String readLine(String path) {
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            return br.readLine();
        } catch (IOException e) {
            return null;
        }
    }
}
