package com.iqoogt.app;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 全局崩溃捕获：把堆栈写到应用私有目录与外部目录，下次启动可读出来展示。
 * 目的很实际 —— 真机闪退时用户拿不到 logcat，只能靠这个文件定位。
 */
public final class CrashHandler implements Thread.UncaughtExceptionHandler {

    private static final String FILE = "crash_last.txt";
    private static CrashHandler instance;
    private final Context ctx;
    private final Thread.UncaughtExceptionHandler prev;

    private CrashHandler(Context c, Thread.UncaughtExceptionHandler p) {
        this.ctx = c.getApplicationContext();
        this.prev = p;
    }

    public static void install(Context ctx) {
        if (instance != null) return;
        Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        instance = new CrashHandler(ctx, prev);
        Thread.setDefaultUncaughtExceptionHandler(instance);
    }

    @Override
    public void uncaughtException(Thread t, Throwable e) {
        try { write(t, e); } catch (Throwable ignored) { }
        if (prev != null) prev.uncaughtException(t, e);
    }

    private void write(Thread t, Throwable e) {
        StringWriter sw = new StringWriter();
        e.printStackTrace(new PrintWriter(sw));
        String head = "时间: " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())
                + "\n线程: " + (t == null ? "?" : t.getName())
                + "\n机型: " + Build.MANUFACTURER + " " + Build.MODEL
                + "\n系统: Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"
                + "\nApp: " + BuildConfigLike.VERSION_NAME + " (" + BuildConfigLike.VERSION_CODE + ")"
                + "\n\n";
        String body = head + sw.toString();

        writeTo(new File(ctx.getFilesDir(), FILE), body);
        File ext = ctx.getExternalFilesDir(null);
        if (ext != null) writeTo(new File(ext, FILE), body);
    }

    private void writeTo(File f, String body) {
        try {
            FileWriter w = new FileWriter(f, false);
            w.write(body);
            w.close();
        } catch (Throwable ignored) { }
    }

    /** 读取上次崩溃记录；没有则返回 null。 */
    public static String readLast(Context ctx) {
        File f = new File(ctx.getFilesDir(), FILE);
        if (!f.exists()) {
            File ext = ctx.getExternalFilesDir(null);
            if (ext != null) f = new File(ext, FILE);
        }
        if (!f.exists()) return null;
        try {
            byte[] b = new byte[(int) Math.min(f.length(), 20000)];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(b);
            in.close();
            return n > 0 ? new String(b, 0, n, "UTF-8") : null;
        } catch (Throwable e) {
            return null;
        }
    }

    public static void clear(Context ctx) {
        new File(ctx.getFilesDir(), FILE).delete();
        File ext = ctx.getExternalFilesDir(null);
        if (ext != null) new File(ext, FILE).delete();
    }
}
