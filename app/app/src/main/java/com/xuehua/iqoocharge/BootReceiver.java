package com.xuehua.iqoocharge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机后沿用模块同样的启动入口；未授权 Root 时静默跳过。 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        RootShell.startAfterBoot(context);
    }
}
