/*
 * Copyright (C) 2025 The LineageOS Project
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

package org.lineageos.settings.charge;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import org.lineageos.settings.PartsApplication;
import org.lineageos.settings.R;

import java.util.concurrent.CompletableFuture;

public class BypassChargeTileService extends TileService implements ChargeUtils.Listener {
    private ChargeUtils mCharging;
    private CompletableFuture<ChargeUtils.Vote> mFirstVote;
    private ChargeUtils.Vote mVote;

    @Override
    public void onStartListening() {
        super.onStartListening();
        mCharging = PartsApplication.charging(this);
        if (mCharging != null) {
            mFirstVote = mCharging.listen(this);
        } else {
            onVoteChanged(ChargeUtils.Vote.UNSUPPORTED);
        }
    }

    @Override
    public void onStopListening() {
        if (mCharging != null) mCharging.stopListening(this);
        mVote = null;
        super.onStopListening();
    }

    @Override
    public void onClick() {
        super.onClick();
        if (mCharging == null) return;
        // Submit at once: listening may end before the first vote is shown.
        if (mVote == null) {
            mCharging.request(mFirstVote, true);
        } else if (mVote.connection >= 0) {
            mCharging.request(mVote, true);
        }
    }

    @Override
    public void onVoteChanged(ChargeUtils.Vote vote) {
        mVote = vote;
        Tile tile = getQsTile();
        if (tile == null) return;
        if (vote.connection < 0) {
            tile.setState(Tile.STATE_UNAVAILABLE);
            tile.setSubtitle(getString(mCharging == null ? R.string.charge_owner_only
                    : vote == ChargeUtils.Vote.UNKNOWN ? R.string.charge_bypass_unconfirmed
                    : R.string.charge_bypass_unavailable));
        } else {
            tile.setState(vote.enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
            tile.setSubtitle(null);
        }
        tile.updateTile();
    }
}
