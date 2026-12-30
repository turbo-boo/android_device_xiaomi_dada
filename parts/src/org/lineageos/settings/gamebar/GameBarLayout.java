/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.settings.gamebar;

import android.content.Context;
import android.content.res.Configuration;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/**
 * Lays out the overlay items in rows, or in columns when stacked, starting a new one when the
 * next item does not fit. Separators are left out at the breaks.
 */
class GameBarLayout extends ViewGroup {

    private static final float MIN_TEXT_SP = 8f;

    private static final class Params extends LayoutParams {
        final boolean separator;
        int x;
        int y;
        boolean hidden;

        Params(boolean separator) {
            super(WRAP_CONTENT, WRAP_CONTENT);
            this.separator = separator;
        }
    }

    private boolean mSideBySide;
    private int mPadding;
    private int mSpacing;
    private float mTextSp;
    // Set by onMeasure when the content is larger than the given size.
    private boolean mOverflows;
    private final Runnable mOnConfigurationChanged;

    GameBarLayout(Context context, Runnable onConfigurationChanged) {
        super(context);
        mOnConfigurationChanged = onConfigurationChanged;
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        // Language, density and orientation all affect the items.
        mOnConfigurationChanged.run();
    }

    /** Removes all items. Padding, spacing and text size start from these values again. */
    void reset(boolean sideBySide, int padding, int spacing, float textSp) {
        removeAllViews();
        mSideBySide = sideBySide;
        mPadding = padding;
        mSpacing = spacing;
        mTextSp = textSp;
    }

    void addItem(View view) {
        setTextSize(view, mTextSp);
        addView(view, new Params(false));
    }

    void addSeparator(View view) {
        setTextSize(view, mTextSp);
        addView(view, new Params(true));
    }

    /** After a change, reduces spacing and padding, then the text size, until it all fits. */
    void fit(int maxWidth, int maxHeight) {
        if (!isLayoutRequested()) return;
        int widthSpec = MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST);
        int heightSpec = MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST);
        while (true) {
            measure(widthSpec, heightSpec);
            if (!mOverflows) return;
            if (mPadding > 0 || mSpacing > 0) {
                mPadding /= 2;
                mSpacing /= 2;
                requestLayout();
            } else if (mTextSp > MIN_TEXT_SP) {
                mTextSp = Math.max(MIN_TEXT_SP, mTextSp - 2);
                setTextSize(this, mTextSp);
            } else {
                return;
            }
        }
    }

    private static void setTextSize(View view, float sp) {
        if (view instanceof TextView) {
            ((TextView) view).setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        } else if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                setTextSize(group.getChildAt(i), sp);
            }
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int maxWidth = limit(widthMeasureSpec);
        int maxHeight = limit(heightMeasureSpec);
        int maxMain = (mSideBySide ? maxWidth : maxHeight) - 2 * mPadding;
        int maxItemWidth = Math.max(0, maxWidth - 2 * mPadding - 2 * mSpacing);
        int unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);

        boolean narrowed = false;
        int main = 0;
        int cross = 0;
        int lineCross = 0;
        int longestLine = 0;
        int unwrappedWidth = 0;
        View separator = null;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            Params params = (Params) child.getLayoutParams();
            child.measure(unspecified, unspecified);
            if (params.separator) {
                params.hidden = true;
                separator = child;
                continue;
            }
            if (child.getMeasuredWidth() > maxItemWidth) {
                child.measure(MeasureSpec.makeMeasureSpec(maxItemWidth, MeasureSpec.AT_MOST),
                        unspecified);
                narrowed = true;
            }

            int width = child.getMeasuredWidth() + 2 * mSpacing;
            int height = child.getMeasuredHeight() + mSpacing;
            int size = mSideBySide ? width : height;
            int separatorSize = separator == null ? 0 : separator.getMeasuredWidth();
            unwrappedWidth += separatorSize + width;
            if (main > 0 && main + separatorSize + size > maxMain) {
                cross += lineCross;
                main = 0;
                lineCross = 0;
            } else if (main > 0 && separator != null) {
                place(separator, main, cross);
                main += separatorSize;
            }
            place(child, main, cross);
            main += size;
            lineCross = Math.max(lineCross, mSideBySide ? height : width);
            longestLine = Math.max(longestLine, main);
            separator = null;
        }
        cross += lineCross;

        int width = (mSideBySide ? longestLine : cross) + 2 * mPadding;
        int height = (mSideBySide ? cross : longestLine) + 2 * mPadding;
        mOverflows = width > maxWidth || height > maxHeight;
        // A window is first measured narrower than the screen; ask for more width if it helps.
        boolean wantsWidth = narrowed || (mSideBySide
                ? unwrappedWidth + 2 * mPadding > maxWidth : width > maxWidth);
        setMeasuredDimension(
                resolveSize(width, widthMeasureSpec) | (wantsWidth ? MEASURED_STATE_TOO_SMALL : 0),
                resolveSize(height, heightMeasureSpec));
    }

    private static int limit(int measureSpec) {
        return MeasureSpec.getMode(measureSpec) == MeasureSpec.UNSPECIFIED
                ? Integer.MAX_VALUE : MeasureSpec.getSize(measureSpec);
    }

    private void place(View view, int main, int cross) {
        Params params = (Params) view.getLayoutParams();
        params.x = mPadding + (mSideBySide ? main : cross) + (params.separator ? 0 : mSpacing);
        params.y = mPadding + (mSideBySide ? cross : main) + mSpacing / 2;
        params.hidden = false;
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            Params params = (Params) child.getLayoutParams();
            if (params.hidden) {
                child.layout(0, 0, 0, 0);
                continue;
            }
            int x = rtl ? right - left - params.x - child.getMeasuredWidth() : params.x;
            child.layout(x, params.y,
                    x + child.getMeasuredWidth(), params.y + child.getMeasuredHeight());
        }
    }
}
