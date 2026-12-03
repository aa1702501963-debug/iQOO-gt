package com.iqoogt.app;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * 最小 shell 执行封装：优先 su（root），没有 su 退回普通 sh。
 * 所有命令都在调用方线程同步执行；JS 桥调用本身就在 binder 线程，可直接阻塞。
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

    private Shell() {}

    /** 设备上是否存在可用 su。 */
    public static boolean hasSu() {
        Result r = run("command -v su || ls /system/bin/su /su/bin/su /data/adb/ksu/bin/su /data/adb/ap/bin/su 2>/dev/null", 4000);
        return r.rc == 0 && r.out.trim().length() > 0;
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

            InputStream in = p.getInputStream();
            InputStream er = p.getErrorStream();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            ByteArrayOutputStream e = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];

            // 先读完 stdout/stderr，避免子进程写满管道阻塞
            Thread tOut = drain(in, o);
            Thread tErr = drain(er, e);
            tOut.start();
            tErr.start();

            boolean finished = p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!finished) {
                p.destroyForcibly();
                tOut.join(500);
                tErr.join(500);
                return new Result(124, o.toString("UTF-8"), "执行超时", root);
            }
            tOut.join(500);
            tErr.join(500);
            return new Result(p.exitValue(), o.toString("UTF-8"), e.toString("UTF-8"), root);
        } catch (Exception ex) {
            if (p != null) p.destroyForcibly();
            return new Result(1, "", ex.getMessage() == null ? "执行异常" : ex.getMessage(), root);
        }
    }

    private static Thread drain(final InputStream in, final ByteArrayOutputStream dst) {
        return new Thread(new Runnable() {
            @Override public void run() {
                byte[] buf = new byte[4096];
                int n;
                try {
                    while ((n = in.read(buf)) > 0) dst.write(buf, 0, n);
                } catch (Exception ignored) { }
            }
        });
    }
}
