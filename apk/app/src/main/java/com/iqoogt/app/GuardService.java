package com.iqoogt.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/**
 * 常驻前台服务：一方面以通知栏常驻提高存活率（摆脱系统后台清理），
 * 另一方面通过 root 拉起模块守护进程 daemon.sh（ctl.sh start）。
 * 守护本身是 setsid 独立进程，即使本服务被系统重建，也不会重复拉起。
 */
public class GuardService extends Service {

    private static final String CH_ID = "iqoo_gt_guard";
    private static final int NOT_ID = 1001;

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        startForeground(NOT_ID, buildNotification());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // 确保脚本已释放，再拉起守护（幂等：daemon 已在跑时 ctl start 不会重复）
        AssetInstaller.installIfNeeded(this);
        Shell.run("sh " + App.APP_DIR + "/ctl.sh start", 8000);
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        // START_STICKY 下系统会重建本服务；这里不主动杀守护，daemon 是独立进程。
        super.onDestroy();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationChannel ch = new NotificationChannel(CH_ID,
                getString(R.string.guard_channel), NotificationManager.IMPORTANCE_LOW);
        ch.setDescription(getString(R.string.guard_notice));
        ch.setShowBadge(false);
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.createNotificationChannel(ch);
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
                .setSmallIcon(android.R.drawable.ic_menu_gallery)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }
}
