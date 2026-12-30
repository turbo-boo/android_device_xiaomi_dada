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
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.preference.PreferenceManager;

import org.lineageos.settings.R;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

public class GameBar {

    private static GameBar sInstance;
    public static synchronized GameBar getInstance(Context context) {
        if (sInstance == null) {
            sInstance = new GameBar(context.getApplicationContext());
        }
        return sInstance;
    }

    private static final String BATTERY_TEMP_PATH = "/sys/class/power_supply/battery/temp";

    private static final String PREF_KEY_X = "game_bar_x";
    private static final String PREF_KEY_Y = "game_bar_y";

    private static final String NA = "N/A";
    private static final int MIN_TEXT_SP = 12;
    private static final int MAX_TEXT_SP = 32;
    private static final float TOUCH_SLOP = 20f;

    private static final class Stat {
        final TextView view;
        final Supplier<String> value;

        Stat(TextView view, Supplier<String> value) {
            this.view = view;
            this.value = value;
        }
    }

    private final Context mContext;
    private final WindowManager mWindowManager;
    private final SharedPreferences mPrefs;
    private final GameDataExport mExport;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final GradientDrawable mBgDrawable = new GradientDrawable();
    private final GestureDetector mGestureDetector;

    // Non-null while shown.
    private GameBarLayout mLayout;
    private WindowManager.LayoutParams mLayoutParams;
    // Tracked only while the overlay is shown.
    private boolean mScreenOn;
    // Set when the views no longer match the items and style.
    private boolean mDirty;
    private List<Object> mStyle;
    private final Point mArea = new Point();
    private final List<Stat> mStats = new ArrayList<>();

    private int mTextSizeSp = 16;
    private int mPaddingDp = 12;
    private int mItemSpacingDp = 8;
    private String mTitleColorHex = "#FFFFFF";
    private String mValueColorHex = "#4CAF50";
    private String mOverlayFormat = "full";
    private String mPosition = "top_left";
    private String mSplitMode = "stacked";
    private int mUpdateIntervalMs = 1000;

    private boolean mShowFps;
    private boolean mShowBatteryTemp;
    private boolean mShowCpuUsage;
    private boolean mShowCpuClock;
    private boolean mShowCpuTemp;
    private boolean mShowRam;
    private boolean mShowGpuUsage;
    private boolean mShowGpuClock;
    private boolean mShowGpuTemp;

    private boolean mDoubleTapCaptureEnabled;
    private boolean mSingleTapToggleEnabled;
    private boolean mLongPressEnabled;
    private long mLongPressThresholdMs = 1000;

    // The current gesture.
    private float mDownX, mDownY;
    private int mStartX, mStartY;
    private boolean mMoved;

    // The latest readings; negative, NaN or null when not measured.
    private long mLastSampleTime;
    private float mFps = -1;
    private float mBatteryTemp = Float.NaN;
    private int mCpuUsage = -1;
    private List<GameBarCpuInfo.CoreFreq> mCpuFreqs;
    private float mCpuTemp = Float.NaN;
    private String mRam = NA;
    private int mGpuUsage = -1;
    private int mGpuClock = -1;
    private float mGpuTemp = Float.NaN;

    private final Runnable mLongPressRunnable = this::openOverlaySettings;

    private final Runnable mUpdateRunnable = new Runnable() {
        @Override
        public void run() {
            sample();
            render();
            // FPS reports arrive only while frames are composed.
            if (mShowFps || mExport.isCapturing()) mLayout.invalidate();
            mHandler.postDelayed(this, mUpdateIntervalMs);
        }
    };

    private final BroadcastReceiver mScreenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            mScreenOn = Intent.ACTION_SCREEN_ON.equals(intent.getAction());
            if (!mScreenOn) mHandler.removeCallbacks(mLongPressRunnable);
            refresh();
        }
    };

    private final SharedPreferences.OnSharedPreferenceChangeListener mPrefsListener =
            (prefs, key) -> onPreferenceChanged(key);

    private final Runnable mCaptureListener = () -> {
        // Without items, the text depends on the capture state.
        if (!hasItems()) mDirty = true;
        refresh();
    };

    private GameBar(Context context) {
        mContext = context;
        mWindowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        mPrefs = PreferenceManager.getDefaultSharedPreferences(context);
        mExport = GameDataExport.getInstance(context);

        mGestureDetector = new GestureDetector(mContext, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (!mDoubleTapCaptureEnabled) return false;
                toggleCapture();
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (isHintShown()) {
                    openOverlaySettings();
                } else if (mSingleTapToggleEnabled) {
                    toggleFormat();
                } else {
                    return false;
                }
                return true;
            }
        });

        mPrefs.registerOnSharedPreferenceChangeListener(mPrefsListener);
        mExport.addStateListener(mCaptureListener);
    }

    private void onPreferenceChanged(String key) {
        if (key == null || !key.startsWith("game_bar")) return;
        // Turning both display modes off ends the capture; its rows are kept for export.
        if (!mPrefs.getBoolean("game_bar_enable", false)
                && !mPrefs.getBoolean("game_bar_auto_enable", false)) {
            mExport.stopCapture();
        }
        if (isShowing()) {
            loadPreferences();
            updatePosition();
            refresh();
        }
    }

    private void loadPreferences() {
        mShowFps         = mPrefs.getBoolean("game_bar_fps_enable", false);
        mShowBatteryTemp = mPrefs.getBoolean("game_bar_temp_enable", false);
        mShowCpuUsage    = mPrefs.getBoolean("game_bar_cpu_usage_enable", false);
        mShowCpuClock    = mPrefs.getBoolean("game_bar_cpu_clock_enable", false);
        mShowCpuTemp     = mPrefs.getBoolean("game_bar_cpu_temp_enable", false);
        mShowRam         = mPrefs.getBoolean("game_bar_ram_enable", false);
        mShowGpuUsage    = mPrefs.getBoolean("game_bar_gpu_usage_enable", false);
        mShowGpuClock    = mPrefs.getBoolean("game_bar_gpu_clock_enable", false);
        mShowGpuTemp     = mPrefs.getBoolean("game_bar_gpu_temp_enable", false);
        if (!mShowCpuUsage) GameBarCpuInfo.resetCpuUsage();

        mDoubleTapCaptureEnabled = mPrefs.getBoolean("game_bar_doubletap_capture", false);
        mSingleTapToggleEnabled  = mPrefs.getBoolean("game_bar_single_tap_toggle", false);
        mLongPressEnabled        = mPrefs.getBoolean("game_bar_longpress_enable", false);
        if (!mLongPressEnabled) mHandler.removeCallbacks(mLongPressRunnable);
        try {
            mLongPressThresholdMs = Long.parseLong(
                    mPrefs.getString("game_bar_longpress_timeout", "1000"));
        } catch (NumberFormatException ignored) {}

        mSplitMode = mPrefs.getString("game_bar_split_mode", "stacked");
        mTextSizeSp = Math.max(MIN_TEXT_SP,
                Math.min(MAX_TEXT_SP, mPrefs.getInt("game_bar_text_size", 16)));
        mPaddingDp = mPrefs.getInt("game_bar_padding", 12);
        mItemSpacingDp = mPrefs.getInt("game_bar_item_spacing", 8);
        mTitleColorHex = mPrefs.getString("game_bar_title_color", "#FFFFFF");
        mValueColorHex = mPrefs.getString("game_bar_value_color", "#4CAF50");
        mOverlayFormat = mPrefs.getString("game_bar_format", "full");
        mPosition = mPrefs.getString("game_bar_position", "top_left");

        mBgDrawable.setColor(
                Color.argb(mPrefs.getInt("game_bar_background_alpha", 128), 0, 0, 0));
        mBgDrawable.setCornerRadius(mPrefs.getInt("game_bar_corner_radius", 16));

        int intervalMs = getUpdateIntervalMs(mPrefs);
        if (intervalMs != mUpdateIntervalMs) {
            mUpdateIntervalMs = intervalMs;
            mHandler.removeCallbacks(mUpdateRunnable);
        }

        List<Object> style = List.of(mShowFps, mShowBatteryTemp, mShowCpuUsage, mShowCpuClock,
                mShowCpuTemp, mShowRam, mShowGpuUsage, mShowGpuClock, mShowGpuTemp,
                mOverlayFormat, mSplitMode, mTextSizeSp, mPaddingDp, mItemSpacingDp,
                mTitleColorHex, mValueColorHex);
        if (!style.equals(mStyle)) {
            mStyle = style;
            mDirty = true;
        }
    }

    static int getUpdateIntervalMs(SharedPreferences prefs) {
        try {
            return Integer.parseInt(prefs.getString("game_bar_update_interval", "1000"));
        } catch (NumberFormatException e) {
            return 1000;
        }
    }

    public void show() {
        if (isShowing()) return;

        loadPreferences();

        mLayoutParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
        );
        applyPosition(mLayoutParams);
        applyTouchability(mLayoutParams);

        mLayout = new GameBarLayout(mContext, () -> {
            mDirty = true;
            render();
        });
        mLayout.setBackground(mBgDrawable);
        mLayout.setOnTouchListener((view, event) -> onOverlayTouch(event));
        mDirty = true;
        render();
        mWindowManager.addView(mLayout, mLayoutParams);

        IntentFilter screenFilter = new IntentFilter(Intent.ACTION_SCREEN_ON);
        screenFilter.addAction(Intent.ACTION_SCREEN_OFF);
        mContext.registerReceiver(mScreenReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED);
        mScreenOn = mContext.getSystemService(PowerManager.class).isInteractive();
        refresh();
    }

    public void hide() {
        if (!isShowing()) return;
        mContext.unregisterReceiver(mScreenReceiver);
        mHandler.removeCallbacks(mLongPressRunnable);
        mWindowManager.removeView(mLayout);
        mLayout = null;
        mLayoutParams = null;
        mStats.clear();
        updateSampling();
        GameBarFpsMeter.getInstance(mContext).stop();
    }

    public boolean isShowing() {
        return mLayout != null;
    }

    private boolean hasItems() {
        return mShowFps || mShowBatteryTemp || mShowCpuUsage || mShowCpuClock || mShowCpuTemp
                || mShowRam || mShowGpuUsage || mShowGpuClock || mShowGpuTemp;
    }

    private boolean isHintShown() {
        return !hasItems() && !mExport.isCapturing();
    }

    /** Matches measurement, drawing and touch handling to the screen, items and capture. */
    private void refresh() {
        if (!isShowing()) return;
        updateFpsMeter();
        updateSampling();
        render();
        updateTouchability();
    }

    private void updateFpsMeter() {
        GameBarFpsMeter meter = GameBarFpsMeter.getInstance(mContext);
        if (mScreenOn && (mShowFps || mExport.isCapturing())) {
            meter.start();
        } else {
            meter.stop();
        }
    }

    private void updateSampling() {
        if (isShowing() && mScreenOn && (hasItems() || mExport.isCapturing())) {
            if (!mHandler.hasCallbacks(mUpdateRunnable)) {
                long delay = mLastSampleTime == 0 ? 0
                        : mLastSampleTime + mUpdateIntervalMs - SystemClock.uptimeMillis();
                mHandler.postDelayed(mUpdateRunnable, Math.max(0, delay));
            }
        } else {
            mHandler.removeCallbacks(mUpdateRunnable);
            clearSample();
        }
    }

    private void clearSample() {
        mLastSampleTime = 0;
        mFps = -1;
        mBatteryTemp = Float.NaN;
        mCpuUsage = -1;
        mCpuFreqs = null;
        mCpuTemp = Float.NaN;
        mRam = NA;
        mGpuUsage = -1;
        mGpuClock = -1;
        mGpuTemp = Float.NaN;
        GameBarCpuInfo.resetCpuUsage();
    }

    private void sample() {
        mLastSampleTime = SystemClock.uptimeMillis();
        boolean capturing = mExport.isCapturing();
        ActivityManager.RunningTaskInfo task = null;
        if (capturing) {
            // Measure the task that the row names.
            task = ForegroundAppDetector.getForegroundTask(mContext);
            if (task != null) GameBarFpsMeter.getInstance(mContext).follow(task.taskId);
        }

        mFps = mShowFps || capturing ? GameBarFpsMeter.getInstance(mContext).getFps() : -1;
        mBatteryTemp = mShowBatteryTemp ? readBatteryTemp() : Float.NaN;
        mCpuUsage = mShowCpuUsage ? GameBarCpuInfo.getCpuUsage() : -1;
        mCpuFreqs = mShowCpuClock ? GameBarCpuInfo.getCpuFrequencies() : null;
        mCpuTemp = mShowCpuTemp ? GameBarCpuInfo.getCpuTemp() : Float.NaN;
        mRam = mShowRam ? GameBarMemInfo.getRamUsage() : NA;
        mGpuUsage = mShowGpuUsage ? GameBarGpuInfo.getGpuUsage() : -1;
        mGpuClock = mShowGpuClock ? GameBarGpuInfo.getGpuClock() : -1;
        mGpuTemp = mShowGpuTemp ? GameBarGpuInfo.getGpuTemp() : Float.NaN;

        if (capturing) {
            mExport.addOverlayData(
                    new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date()),
                    ForegroundAppDetector.getPackageName(task),
                    formatFps(Locale.ROOT, mFps),
                    formatTemp(Locale.ROOT, mBatteryTemp),
                    formatCount(mCpuUsage),
                    formatTemp(Locale.ROOT, mCpuTemp),
                    formatCount(mGpuUsage),
                    formatCount(mGpuClock),
                    formatTemp(Locale.ROOT, mGpuTemp));
        }
    }

    /** Shows the latest readings, without taking new ones. */
    private void render() {
        if (mLayout == null) return;
        if (mDirty) rebuild();
        for (Stat stat : mStats) {
            String value = stat.value.get();
            if (!value.contentEquals(stat.view.getText())) stat.view.setText(value);
        }
        mLayout.fit(mArea.x, mArea.y);
    }

    private void rebuild() {
        mDirty = false;
        updateArea();
        mStats.clear();
        mLayout.reset("side_by_side".equals(mSplitMode), dpToPx(mPaddingDp),
                dpToPx(mItemSpacingDp), mTextSizeSp);

        if (!hasItems()) {
            mLayout.addItem(createText(mContext.getString(mExport.isCapturing()
                    ? R.string.game_bar_recording : R.string.game_bar_no_items), mValueColorHex));
            return;
        }
        if (mShowFps) {
            addStat("FPS", () -> formatFps(Locale.getDefault(), mFps));
        }
        if (mShowBatteryTemp) {
            addStat(mContext.getString(R.string.game_bar_label_battery_temp),
                    () -> withUnit(formatTemp(Locale.getDefault(), mBatteryTemp), "°C"));
        }
        if (mShowCpuUsage) {
            addStat("CPU", () -> withUnit(formatCount(mCpuUsage), "%"));
        }
        if (mShowCpuClock) {
            addStat(mContext.getString(R.string.game_bar_label_cpu_freq), this::formatCpuFreqs);
        }
        if (mShowCpuTemp) {
            addStat(mContext.getString(R.string.game_bar_label_cpu_temp),
                    () -> withUnit(formatTemp(Locale.getDefault(), mCpuTemp), "°C"));
        }
        if (mShowRam) {
            addStat("RAM", () -> withUnit(mRam, " MB"));
        }
        if (mShowGpuUsage) {
            addStat("GPU", () -> withUnit(formatCount(mGpuUsage), "%"));
        }
        if (mShowGpuClock) {
            addStat(mContext.getString(R.string.game_bar_label_gpu_freq),
                    () -> withUnit(formatCount(mGpuClock), "MHz"));
        }
        if (mShowGpuTemp) {
            addStat(mContext.getString(R.string.game_bar_label_gpu_temp),
                    () -> withUnit(formatTemp(Locale.getDefault(), mGpuTemp), "°C"));
        }
    }

    private void addStat(String title, Supplier<String> value) {
        boolean minimal = "minimal".equals(mOverlayFormat);
        LinearLayout line = new LinearLayout(mContext);
        if (!minimal) line.addView(createText(title + " ", mTitleColorHex));
        TextView valueView = createText(NA, mValueColorHex);
        line.addView(valueView);
        if (minimal && "side_by_side".equals(mSplitMode) && !mStats.isEmpty()) {
            mLayout.addSeparator(createText(" . ", mValueColorHex));
        }
        mLayout.addItem(line);
        mStats.add(new Stat(valueView, value));
    }

    private TextView createText(String text, String colorHex) {
        TextView view = new TextView(mContext);
        try {
            view.setTextColor(Color.parseColor(colorHex));
        } catch (IllegalArgumentException e) {
            view.setTextColor(Color.WHITE);
        }
        view.setText(text);
        return view;
    }

    private String formatCpuFreqs() {
        if (mCpuFreqs == null || mCpuFreqs.isEmpty()) return NA;
        StringBuilder sb = new StringBuilder();
        for (GameBarCpuInfo.CoreFreq freq : mCpuFreqs) {
            if (sb.length() > 0) sb.append('\n');
            sb.append("cpu").append(freq.cores).append(": ");
            if (!freq.online) {
                sb.append(mContext.getString(R.string.game_bar_cpu_offline));
            } else if (freq.mhz < 0) {
                sb.append(NA);
            } else {
                sb.append(freq.mhz).append(" MHz");
            }
        }
        return sb.toString();
    }

    private static String formatFps(Locale locale, float fps) {
        return fps >= 0 ? String.format(locale, "%.0f", fps) : NA;
    }

    private static String formatTemp(Locale locale, float celsius) {
        return Float.isNaN(celsius) ? NA : String.format(locale, "%.1f", celsius);
    }

    private static String formatCount(int value) {
        return value >= 0 ? Integer.toString(value) : NA;
    }

    private static String withUnit(String value, String unit) {
        return NA.equals(value) ? NA : value + unit;
    }

    private static float readBatteryTemp() {
        try (BufferedReader br = new BufferedReader(new FileReader(BATTERY_TEMP_PATH))) {
            String line = br.readLine();
            return line != null ? Integer.parseInt(line.trim()) / 10f : Float.NaN;
        } catch (IOException | NumberFormatException e) {
            return Float.NaN;
        }
    }

    /** The largest size the overlay window can take. */
    private void updateArea() {
        WindowMetrics metrics = mWindowManager.getCurrentWindowMetrics();
        Insets insets = metrics.getWindowInsets().getInsets(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        Rect bounds = metrics.getBounds();
        mArea.set(bounds.width() - insets.left - insets.right,
                bounds.height() - insets.top - insets.bottom);
    }

    private void applyPosition(WindowManager.LayoutParams lp) {
        lp.x = 0;
        lp.y = 100;
        switch (mPosition) {
            case "draggable":
                lp.gravity = Gravity.TOP | Gravity.START;
                if (mPrefs.contains(PREF_KEY_X) && mPrefs.contains(PREF_KEY_Y)) {
                    lp.x = mPrefs.getInt(PREF_KEY_X, 0);
                    lp.y = mPrefs.getInt(PREF_KEY_Y, 0);
                }
                break;
            case "top_center":
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                break;
            case "top_right":
                lp.gravity = Gravity.TOP | Gravity.END;
                break;
            case "bottom_left":
                lp.gravity = Gravity.BOTTOM | Gravity.START;
                break;
            case "bottom_center":
                lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                break;
            case "bottom_right":
                lp.gravity = Gravity.BOTTOM | Gravity.END;
                break;
            default:
                lp.gravity = Gravity.TOP | Gravity.START;
                break;
        }
    }

    private void updatePosition() {
        WindowManager.LayoutParams lp = mLayoutParams;
        int gravity = lp.gravity;
        int x = lp.x;
        int y = lp.y;
        applyPosition(lp);
        if (lp.gravity != gravity || lp.x != x || lp.y != y) {
            mWindowManager.updateViewLayout(mLayout, lp);
        }
    }

    /** Lets touches through to the app below when the overlay has no use for them. */
    private void applyTouchability(WindowManager.LayoutParams lp) {
        if (isHintShown() || "draggable".equals(mPosition) || mLongPressEnabled
                || mSingleTapToggleEnabled || mDoubleTapCaptureEnabled) {
            lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            lp.alpha = 1f;
        } else {
            lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            // Touches pass through an untrusted window only up to this opacity.
            lp.alpha = mContext.getSystemService(InputManager.class)
                    .getMaximumObscuringOpacityForTouch();
        }
    }

    private void updateTouchability() {
        int flags = mLayoutParams.flags;
        float alpha = mLayoutParams.alpha;
        applyTouchability(mLayoutParams);
        if (mLayoutParams.flags != flags || mLayoutParams.alpha != alpha) {
            mHandler.removeCallbacks(mLongPressRunnable);
            mWindowManager.updateViewLayout(mLayout, mLayoutParams);
        }
    }

    private boolean onOverlayTouch(MotionEvent event) {
        if (!isShowing()) return true;
        mGestureDetector.onTouchEvent(event);
        boolean draggable = "draggable".equals(mPosition);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                mDownX = event.getRawX();
                mDownY = event.getRawY();
                mMoved = false;
                if (draggable) {
                    // Start where the window is shown, which differs from a saved position
                    // that is off screen, e.g. after rotating.
                    updateArea();
                    mStartX = clamp(mLayoutParams.x, mArea.x - mLayout.getWidth());
                    mStartY = clamp(mLayoutParams.y, mArea.y - mLayout.getHeight());
                }
                if (mLongPressEnabled) {
                    mHandler.postDelayed(mLongPressRunnable, mLongPressThresholdMs);
                }
                break;
            case MotionEvent.ACTION_MOVE:
                float dx = event.getRawX() - mDownX;
                float dy = event.getRawY() - mDownY;
                if (!mMoved && (Math.abs(dx) > TOUCH_SLOP || Math.abs(dy) > TOUCH_SLOP)) {
                    mMoved = true;
                    mHandler.removeCallbacks(mLongPressRunnable);
                }
                if (mMoved && draggable) {
                    mLayoutParams.x = clamp(mStartX + (int) dx, mArea.x - mLayout.getWidth());
                    mLayoutParams.y = clamp(mStartY + (int) dy, mArea.y - mLayout.getHeight());
                    mWindowManager.updateViewLayout(mLayout, mLayoutParams);
                }
                break;
            case MotionEvent.ACTION_UP:
                mHandler.removeCallbacks(mLongPressRunnable);
                if (mMoved && draggable) {
                    mPrefs.edit()
                            .putInt(PREF_KEY_X, mLayoutParams.x)
                            .putInt(PREF_KEY_Y, mLayoutParams.y)
                            .apply();
                }
                break;
            case MotionEvent.ACTION_CANCEL:
                mHandler.removeCallbacks(mLongPressRunnable);
                // Back to the saved position.
                if (mMoved && draggable) updatePosition();
                break;
        }
        return true;
    }

    private static int clamp(int value, int max) {
        return Math.max(0, Math.min(value, max));
    }

    private void toggleCapture() {
        if (mExport.isCapturing()) {
            mExport.stopCapture();
            showToast(R.string.game_bar_capture_stopped);
        } else if (mExport.hasUnexportedData()) {
            showToast(R.string.game_bar_capture_unexported_hint);
        } else if (mExport.startCapture()) {
            showToast(R.string.game_bar_capture_started);
        }
    }

    private void toggleFormat() {
        boolean minimal = "full".equals(mOverlayFormat);
        mPrefs.edit().putString("game_bar_format", minimal ? "minimal" : "full").apply();
        Toast.makeText(mContext, mContext.getString(R.string.game_bar_format_changed,
                mContext.getString(minimal
                        ? R.string.game_bar_format_minimal : R.string.game_bar_format_full)),
                Toast.LENGTH_SHORT).show();
    }

    private void showToast(int resId) {
        Toast.makeText(mContext, resId, Toast.LENGTH_SHORT).show();
    }

    private void openOverlaySettings() {
        try {
            Intent intent = new Intent(mContext, GameBarSettingsActivity.class);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            mContext.startActivity(intent);
        } catch (Exception e) {
            // Exception ignored
        }
    }

    private int dpToPx(int dp) {
        return Math.round(dp * mContext.getResources().getDisplayMetrics().density);
    }
}
