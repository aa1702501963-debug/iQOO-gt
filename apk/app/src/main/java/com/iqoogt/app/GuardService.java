package com.iqoogt.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 常驻前台服务：通知栏常驻提高存活率，并通过 root 拉起模块守护进程 daemon.sh。
 *
 * ★ 1.1.0 关键修复：所有 shell 调用移出主线程。
 *   旧版在 onStartCommand 里同步跑 su，su 授权框一弹，主线程卡到 8 秒超时 ——
 *   系统直接判 ANR 杀进程，用户看到的就是「打开闪退」。
 *   现在起一个 HandlerThread 串行执行，主线程只负责 startForeground。
 *
 * ★ startForeground 本身也兜底：Android 12+ 对后台启动前台服务有限制，
 *   抛出异常时退化为普通后台服务，不能让它把整个进程带走。
 */
public class GuardService extends Service {

    private static final String CH_ID = "iqoo_gt_guard";
    private static final int NOT_ID = 1001;

    private HandlerThread worker;
    private Handler bg;
    private final AtomicBoolean started = new AtomicBoolean(false);

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        worker = new HandlerThread("guard-worker");
        worker.start();
        bg = new Handler(worker.getLooper());
        goForeground();
    }

    private void goForeground() {
        try {
            createChannel();
            startForeground(NOT_ID, buildNotification());
            started.set(true);
        } catch (Throwable t) {
            // 前台化失败（后台启动限制 / 通知被禁）：退化成后台服务，不影响功能
            started.set(false);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 后台串行：释放脚本 + 拉起守护，都是重活，绝不放主线程
        if (bg != null) {
            bg.post(new Runnable() {
                @Override public void run() {
                    try {
                        if (AssetInstaller.installIfNeeded(GuardService.this)) {
                            Shell.run("sh " + App.APP_DIR + "/ctl.sh start 2>/dev/null", 15000);
                        }
                    } catch (Throwable ignored) { }
                }
            });
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        // 系统重建（START_STICKY）时不要动 daemon：它是 setsid 独立进程
        try {
            if (worker != null) worker.quitSafely();
        } catch (Throwable ignored) { }
        super.onDestroy();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationChannel ch = new NotificationChannel(CH_ID,
                getString(R.string.guard_channel), NotificationManager.IMPORTANCE_LOW);
        ch.setDescription(getString(R.string.guard_notice));
        ch.setShowBadge(false);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.createNotificationChannel(ch);
            // 顺手写一次小图标兜底，避免个别 ROM 通知构建异常
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            b = new Notification.Builder(this, CH_ID);
        } else {
            b = new Notification.Builder(this);
        }
        return b.setContentTitle(getString(R.string.app_name))
                .setContentText(getString(R.string.guard_notice))
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
