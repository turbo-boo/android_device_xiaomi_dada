// SPDX-License-Identifier: Apache-2.0

package org.lineageos.settings;

import android.app.Application;
import android.content.Context;
import android.os.UserHandle;

import org.lineageos.settings.charge.ChargeUtils;

public final class PartsApplication extends Application {
    private ChargeUtils mCharging;

    @Override
    public void onCreate() {
        super.onCreate();
        if (UserHandle.myUserId() == UserHandle.USER_SYSTEM) {
            mCharging = new ChargeUtils(this);
        }
    }

    public static ChargeUtils charging(Context context) {
        return ((PartsApplication) context.getApplicationContext()).mCharging;
    }
}
