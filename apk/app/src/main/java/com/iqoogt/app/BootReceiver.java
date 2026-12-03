package com.iqoogt.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * 开机自启常驻服务，避免重启后守护进程没人拉起。
 * 开机广播里任何异常都不能往外抛 —— 那会变成开机崩溃循环，用户连图标都点不开。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (ctx == null || intent == null) return;
        String a = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(a) &&
                !"android.intent.action.LOCKED_BOOT_COMPLETED".equals(a)) return;

        try {
            Intent svc = new Intent(ctx, GuardService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(svc);
            } else {
                ctx.startService(svc);
            }
        } catch (Throwable t) {
            try {
                ctx.startService(new Intent(ctx, GuardService.class));
            } catch (Throwable ignored) { }
        }
    }
}
