// SPDX-License-Identifier: Apache-2.0

package org.lineageos.settings.utils;

import android.os.Bundle;
import android.view.View;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.android.settingslib.applications.ApplicationsState;

import java.util.List;

/** Returns an app list to its first visible app once the list is completely loaded again. */
public final class AppListAnchor {

    private static final String KEY_PACKAGE = "anchor_package";
    private static final String KEY_POSITION = "anchor_position";
    private static final String KEY_OFFSET = "anchor_offset";

    private String mPackageName;
    private int mPosition;
    private int mOffset;

    public AppListAnchor(Bundle savedState) {
        if (savedState != null) {
            mPackageName = savedState.getString(KEY_PACKAGE);
            mPosition = savedState.getInt(KEY_POSITION);
            mOffset = savedState.getInt(KEY_OFFSET);
        }
    }

    /** Keeps an anchor that still waits to be restored. */
    public void capture(RecyclerView list, List<ApplicationsState.AppEntry> entries) {
        if (mPackageName != null) return;
        LinearLayoutManager layout = (LinearLayoutManager) list.getLayoutManager();
        int position = layout.findFirstVisibleItemPosition();
        if (position < 0 || position >= entries.size()) return;
        View view = layout.findViewByPosition(position);
        if (view == null) return;
        mPackageName = entries.get(position).info.packageName;
        mPosition = position;
        mOffset = layout.getDecoratedTop(view) - list.getPaddingTop();
    }

    public void save(Bundle outState) {
        if (mPackageName == null) return;
        outState.putString(KEY_PACKAGE, mPackageName);
        outState.putInt(KEY_POSITION, mPosition);
        outState.putInt(KEY_OFFSET, mOffset);
    }

    /** Falls back to the nearby row if the app is gone. */
    public void restore(RecyclerView list, List<ApplicationsState.AppEntry> entries) {
        if (mPackageName == null || entries.isEmpty()) return;
        int position = Math.min(mPosition, entries.size() - 1);
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).info.packageName.equals(mPackageName)) {
                position = i;
                break;
            }
        }
        ((LinearLayoutManager) list.getLayoutManager())
                .scrollToPositionWithOffset(position, mOffset);
        mPackageName = null;
    }

    public boolean isPending() {
        return mPackageName != null;
    }

    /** The user scrolled, so the saved position is stale. */
    public void discard() {
        mPackageName = null;
    }
}
