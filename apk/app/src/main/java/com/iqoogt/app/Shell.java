package com.iqoogt.app;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;

/**
 * 最小 shell 执行封装：优先 su（root），没有 su 退回普通 sh。
 *
 * ★ su 可用性做短时缓存：checkRoot / exec 每次都要判断一次，
 *   每次都 fork 一个 su 进程既慢又可能重复弹授权框。缓存 5 秒。
 *
 * 所有命令同步执行，调用方必须在后台线程（GuardService 用 HandlerThread，
 * MainActivity 用 Thread，JS 桥本身在 binder 线程）。
 */
public final class Shell {

    public static class Result {
        public final int rc;
        public final String out;
        public final String err;
        public final boolean root;

        Result(int rc, String out, String err, boolean root) {
            this.rc = rc;
            this.out = out == null ? "" : out;
            this.err = err == null ? "" : err;
            this.root = root;
        }
    }

    private static volatile boolean suCached = false;
    private static volatile long suCheckedAt = 0L;
    private static final long SU_TTL_MS = 5000L;

    private Shell() {}

    /** 设备上是否存在可用 su（结果缓存 5 秒）。 */
    public static boolean hasSu() {
        long now = System.currentTimeMillis();
        if (suCheckedAt != 0 && (now - suCheckedAt) < SU_TTL_MS) return suCached;
        boolean ok;
        try {
            Process p = new ProcessBuilder("sh", "-c",
                    "command -v su || ls /system/bin/su /su/bin/su /data/adb/ksu/bin/su /data/adb/ap/bin/su 2>/dev/null")
                    .redirectErrorStream(true).start();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            pump(p.getInputStream(), o);
            boolean fin = p.waitFor(4000, TimeUnit.MILLISECONDS);
            if (!fin) p.destroyForcibly();
            ok = fin && p.exitValue() == 0 && o.toString("UTF-8").trim().length() > 0;
        } catch (Throwable t) {
            ok = false;
        }
        suCached = ok;
        suCheckedAt = now;
        return ok;
    }

    public static void invalidateSuCache() {
        suCheckedAt = 0L;
    }

    /** 以 root（或普通 sh）执行命令，读到 EOF 返回。 */
    public static Result run(String cmd, long timeoutMs) {
        boolean root = hasSu();
        Process p = null;
        try {
            ProcessBuilder pb = root
                    ? new ProcessBuilder("su", "-c", cmd)
                    : new ProcessBuilder("sh", "-c", cmd);
            pb.redirectErrorStream(false);
            p = pb.start();

            ByteArrayOutputStream o = new ByteArrayOutputStream();
            ByteArrayOutputStream e = new ByteArrayOutputStream();
            Thread tOut = pumpAsync(p.getInputStream(), o);
            Thread tErr = pumpAsync(p.getErrorStream(), e);

            boolean finished = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                p.destroyForcibly();
                join(tOut); join(tErr);
                return new Result(124, o.toString("UTF-8"), "执行超时", root);
            }
            join(tOut); join(tErr);
            return new Result(p.exitValue(), o.toString("UTF-8"), e.toString("UTF-8"), root);
        } catch (Throwable ex) {
            if (p != null) p.destroyForcibly();
            return new Result(1, "", ex.getMessage() == null ? "执行异常" : ex.getMessage(), root);
        }
    }

    private static void pump(InputStream in, ByteArrayOutputStream dst) {
        byte[] buf = new byte[4096];
        int n;
        try {
            while ((n = in.read(buf)) > 0) dst.write(buf, 0, n);
        } catch (Throwable ignored) { }
    }

    private static Thread pumpAsync(final InputStream in, final ByteArrayOutputStream dst) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() { pump(in, dst); }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static void join(Thread t) {
        try { t.join(600); } catch (Throwable ignored) { }
    }
}
