package com.iqoogt.app;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 常驻 su 会话 —— 解决 APK 版「界面卡」的核心。
 *
 * 问题：每次 Shell.run 都要 new ProcessBuilder("su", "-c", cmd)。
 *   起一个 su 进程本身 100~300ms（要过一遍授权管理器的策略检查），
 *   而界面一拍刷新要调 2~3 个 act（snap / status / tp / log），
 *   等于每秒都在反复 fork su，CPU 一直有活干，滑动就是会发涩。
 *
 * 方案：进一个交互式 su shell（`su` 不带 -c），之后所有命令都往这个
 *   已授权的标准输入里写，用一行唯一标记判断命令结束。
 *   一次会话建好之后，单条命令的额外开销从「几百毫秒」降到「几毫秒」。
 *
 * 可靠性：
 *   - 命令串行执行（LOCK），不允许多条命令的输入输出交叉；
 *   - 每条命令带随机标记，读到标记才算这一条结束；
 *   - 超时、进程退出、IO 异常都会 destroy() 会话，下一次调用自动重建；
 *   - 建立失败（没 root / 用户拒绝授权）进入 30 秒冷却，期间直接退回
 *     单次 Shell.run，不反复弹授权框。
 */
public final class ShellSession {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String DONE_PREFIX = "__IQOO_DONE__=";
    private static final String RC_PREFIX = "__IQOO_RC__=";
    private static final String RC_SUFFIX = "__IQOO_RC__";
    private static final long BOOT_TIMEOUT_MS = 15000L;
    private static final long COOLDOWN_MS = 30000L;
    private static final int ERR_CAP = 65536;

    /** 串行锁：一条命令从写入到读到结束标记，全程独占。 */
    private static final Object LOCK = new Object();
    /** 单次请求的状态锁。 */
    private static final Object REQ = new Object();

    private static Process proc;
    private static OutputStream stdin;
    private static BufferedReader stdout;
    private static BufferedReader stderr;
    private static volatile boolean alive = false;
    private static volatile long downUntil = 0L;

    private static StringBuilder reqOut;
    private static CountDownLatch reqLatch;
    private static volatile int reqRc = 1;
    private static String reqMarker;
    private static final StringBuilder errBuf = new StringBuilder();

    private ShellSession() {}

    /** 会话当前是否可用（不触发建立）。 */
    public static boolean isAlive() {
        return alive && proc != null;
    }

    /**
     * 通过常驻会话执行命令；会话不可用或执行异常时自动退回单次 Shell.run。
     * 调用方必须在后台线程。
     */
    public static Shell.Result exec(String cmd, long timeoutMs) {
        if (cmd == null || cmd.trim().length() == 0) {
            return new Shell.Result(0, "", "", isAlive());
        }
        if (System.currentTimeMillis() < downUntil) {
            return Shell.run(cmd, timeoutMs);
        }
        synchronized (LOCK) {
            if (!ensure()) {
                return Shell.run(cmd, timeoutMs);
            }
            try {
                return runInSession(cmd, timeoutMs);
            } catch (Throwable t) {
                destroy();
                downUntil = System.currentTimeMillis() + COOLDOWN_MS;
                return Shell.run(cmd, timeoutMs);
            }
        }
    }

    /** 建立会话（调用方已持有 LOCK）。 */
    private static boolean ensure() {
        if (alive && proc != null) {
            return true;
        }
        destroy();
        if (System.currentTimeMillis() < downUntil) {
            return false;
        }
        try {
            ProcessBuilder pb = new ProcessBuilder("su");
            pb.redirectErrorStream(false);
            proc = pb.start();
            stdin = proc.getOutputStream();
            stdout = new BufferedReader(new InputStreamReader(proc.getInputStream(), UTF8));
            stderr = new BufferedReader(new InputStreamReader(proc.getErrorStream(), UTF8));
            errBuf.setLength(0);
            alive = true;
            startReaders();

            /* 握手：确认拿到的确实是能执行命令的 root shell。
               顺便把常见 root 实现的 bin 目录补进 PATH，避免 daemon.sh 里
               直接调 busybox / toybox 小工具时找不到。 */
            Shell.Result r = runInSession(
                    "export PATH=/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:/system/bin:/system/xbin:$PATH;"
                            + " echo __IQOO_READY__", BOOT_TIMEOUT_MS);
            if (r.rc != 0 || r.out.indexOf("__IQOO_READY__") < 0) {
                destroy();
                downUntil = System.currentTimeMillis() + COOLDOWN_MS;
                return false;
            }
            return true;
        } catch (Throwable t) {
            destroy();
            downUntil = System.currentTimeMillis() + COOLDOWN_MS;
            return false;
        }
    }

    private static Shell.Result runInSession(String cmd, long timeoutMs) throws Exception {
        String marker = "m" + Long.toHexString(System.nanoTime())
                + Integer.toHexString((int) (Math.random() * 0x7fffffff));
        final StringBuilder out = new StringBuilder();
        final CountDownLatch latch = new CountDownLatch(1);
        synchronized (REQ) {
            reqMarker = marker;
            reqOut = out;
            reqLatch = latch;
            reqRc = 1;
            errBuf.setLength(0);
        }

        /* ★ 命令必须包在子 shell 里执行：
           ① 命令里如果带 exit，不会把整个常驻会话干掉（只用退出子 shell）；
           ② 命令里的 cd / export 不会污染下一条命令的环境。
           $? 要立刻存到变量里，否则中间的 echo 会把上一条命令的返回值冲掉。 */
        String script = "(\n" + cmd + "\n)\n"
                + "__iqoo_rc=$?\n"
                + "echo \"" + RC_PREFIX + "${__iqoo_rc}" + RC_SUFFIX + "\"\n"
                + "echo \"" + DONE_PREFIX + marker + "\"\n";
        stdin.write(script.getBytes(UTF8));
        stdin.flush();

        boolean ok;
        try {
            ok = latch.await(Math.max(1000L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            ok = false;
        }
        if (!ok) {
            destroy();
            String partial;
            synchronized (REQ) { partial = out.toString(); }
            return new Shell.Result(124, partial, "执行超时（会话已重建）", true);
        }

        String err;
        synchronized (REQ) { err = errBuf.toString(); }
        return new Shell.Result(reqRc, out.toString(), err, true);
    }

    private static void startReaders() {
        Thread tOut = new Thread(new Runnable() {
            @Override public void run() { readLoop(); }
        });
        tOut.setDaemon(true);
        tOut.setName("iqoo-su-out");
        tOut.start();

        Thread tErr = new Thread(new Runnable() {
            @Override public void run() { errLoop(); }
        });
        tErr.setDaemon(true);
        tErr.setName("iqoo-su-err");
        tErr.start();
    }

    private static void readLoop() {
        try {
            String line;
            while ((line = stdout.readLine()) != null) {
                synchronized (REQ) {
                    if (reqLatch == null) {
                        continue;   /* 空闲期输出（上一次命令的尾巴），丢弃 */
                    }
                    if (line.startsWith(DONE_PREFIX)) {
                        if (line.substring(DONE_PREFIX.length()).equals(reqMarker)) {
                            CountDownLatch l = reqLatch;
                            reqLatch = null;
                            l.countDown();
                        }
                        continue;
                    }
                    if (line.startsWith(RC_PREFIX)) {
                        String s = line.substring(RC_PREFIX.length());
                        int cut = s.indexOf(RC_SUFFIX);
                        if (cut > 0) {
                            try { reqRc = Integer.parseInt(s.substring(0, cut).trim()); }
                            catch (Throwable ignored) { reqRc = 1; }
                        }
                        continue;
                    }
                    if (reqOut != null) {
                        reqOut.append(line).append('\n');
                    }
                }
            }
        } catch (Throwable ignored) {
            /* 进程被杀 / IO 断掉，走下面的收尾 */
        }
        onDead();
    }

    private static void errLoop() {
        try {
            char[] buf = new char[2048];
            int n;
            while ((n = stderr.read(buf)) > 0) {
                synchronized (REQ) {
                    if (errBuf.length() < ERR_CAP) {
                        errBuf.append(buf, 0, n);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void onDead() {
        alive = false;
        synchronized (REQ) {
            if (reqLatch != null) {
                CountDownLatch l = reqLatch;
                reqLatch = null;
                l.countDown();
            }
        }
    }

    /** 销毁会话。下次 exec 会自动重建。 */
    public static void destroy() {
        alive = false;
        try { if (stdin != null) { stdin.close(); } } catch (Throwable ignored) { }
        try { if (proc != null) { proc.destroyForcibly(); } } catch (Throwable ignored) { }
        proc = null;
        stdin = null;
        stdout = null;
        stderr = null;
        synchronized (REQ) {
            if (reqLatch != null) {
                CountDownLatch l = reqLatch;
                reqLatch = null;
                l.countDown();
            }
            reqOut = null;
        }
    }
}
