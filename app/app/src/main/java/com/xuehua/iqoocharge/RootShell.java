package com.xuehua.iqoocharge;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 所有 WebUI 请求统一经 su -c 执行，不在应用进程里直接碰充电节点。 */
final class RootShell {
    interface RootCallback {
        void onStatus(int state, String message);
    }

    static final int STATE_CHECKING = 0;
    static final int STATE_GRANTED = 1;
    static final int STATE_DENIED = -1;
    private static final int TIMEOUT = Integer.MIN_VALUE;

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    private static final Object API_LOCK = new Object();
    private static volatile String suPath;
    private static volatile int rootState = STATE_CHECKING;
    private static volatile String rootMessage = "正在检测 Root 权限";

    private RootShell() {}

    static void recheckRoot(Context context, RootCallback callback) {
        rootState = STATE_CHECKING;
        rootMessage = "正在检测 Root 权限";
        callback.onStatus(rootState, rootMessage);
        Context app = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            Result result = runSu("id", 25);
            boolean granted = result.exitCode == 0 && result.stdout.contains("uid=0");
            rootState = granted ? STATE_GRANTED : STATE_DENIED;
            if (granted) {
                rootMessage = "已获取 Root 权限";
            } else if (result.timedOut) {
                rootMessage = "Root 授权超时，请在管理器中允许";
            } else {
                rootMessage = "未获取 Root 权限，点这里重试";
            }
            callback.onStatus(rootState, rootMessage);
        });
    }

    static String api(Context context, String query) {
        if (query == null) query = "";
        try {
            synchronized (API_LOCK) {
                AssetInstaller.sync(context.getApplicationContext());
            }
        } catch (IOException e) {
            return error("后端释放失败：" + safeMessage(e));
        }
        if (rootState != STATE_GRANTED) {
            Result check = runSu("id", 25);
            boolean granted = check.exitCode == 0 && check.stdout.contains("uid=0");
            rootState = granted ? STATE_GRANTED : STATE_DENIED;
            rootMessage = granted ? "已获取 Root 权限" : "未获取 Root 权限，点这里重试";
            if (!granted) return error(rootMessage);
        }
        String api = AssetInstaller.backendDir(context).getAbsolutePath() + "/webroot/api.sh";
        String command = "export PATH=/data/adb/modules/iqoo_gt/bin:/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:/system/bin:/system/xbin:/vendor/bin:/product/bin:/sbin:$PATH; "
                + "sh " + quote(api) + " " + quote(query);
        Result result = runSu(command, 35);
        String out = result.stdout.trim();
        if (out.contains("{") && out.lastIndexOf('}') > out.indexOf('{')) return out;
        String detail = !result.stderr.trim().isEmpty() ? result.stderr.trim() : out;
        if (detail.length() > 240) detail = detail.substring(0, 240);
        if (result.timedOut) return error("Root 后端执行超时");
        return error("Root 后端执行失败" + (detail.isEmpty() ? "" : "：" + detail));
    }

    static void startAfterBoot(Context context) {
        Context app = context.getApplicationContext();
        EXECUTOR.execute(() -> {
            try {
                synchronized (API_LOCK) {
                    AssetInstaller.sync(app);
                }
            } catch (IOException e) {
                return;
            }
            Result check = runSu("id", 12);
            if (check.exitCode != 0 || !check.stdout.contains("uid=0")) return;
            String service = AssetInstaller.backendDir(app).getAbsolutePath() + "/service.sh";
            runSu("export PATH=/data/adb/modules/iqoo_gt/bin:/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:/system/bin:/system/xbin:/vendor/bin:/product/bin:/sbin:$PATH; sh "
                    + quote(service), 25);
        });
    }

    /** Magisk / KernelSU / APatch 的 su 不一定都在 PATH 里，按常见位置逐个找。 */
    private static String findSu() {
        String cached = suPath;
        if (cached != null) return cached;
        String[] candidates = {
                "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
                "/debug_ramdisk/su", "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su",
                "/data/adb/magisk/su"
        };
        for (String path : candidates) {
            if (new File(path).canExecute()) {
                suPath = path;
                return path;
            }
        }
        suPath = "su";
        return "su";
    }

    private static Result runSu(String command, int timeoutSeconds) {
        Result result = new Result();
        Process process = null;
        try {
            process = new ProcessBuilder(findSu(), "-c", command).start();
            final Process running = process;
            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            Thread outThread = pump(running.getInputStream(), stdout);
            Thread errThread = pump(running.getErrorStream(), stderr);
            int code = waitForCompat(running, timeoutSeconds);
            if (code == TIMEOUT) {
                result.timedOut = true;
                running.destroy();
                try { Thread.sleep(120); } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                // destroy() 在多数 ROM 上足够；不调用 API 26 才有的 destroyForcibly()
                running.destroy();
                result.exitCode = 124;
            } else {
                result.exitCode = code;
            }
            outThread.join(1500);
            errThread.join(1500);
            result.stdout = stdout.toString("UTF-8");
            result.stderr = stderr.toString("UTF-8");
        } catch (Exception e) {
            result.exitCode = 127;
            result.stderr = safeMessage(e);
        } finally {
            if (process != null) process.destroy();
        }
        return result;
    }

    /** Process.waitFor(timeout, unit) 是 API 26 才有的；这里用轮询兼容 Android 7.0。 */
    private static int waitForCompat(Process process, int timeoutSeconds) {
        long deadline = System.currentTimeMillis() + timeoutSeconds * 1000L;
        while (System.currentTimeMillis() < deadline) {
            try {
                return process.exitValue();
            } catch (IllegalThreadStateException stillRunning) {
                try {
                    Thread.sleep(60);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return TIMEOUT;
                }
            }
        }
        return TIMEOUT;
    }

    private static Thread pump(InputStream in, ByteArrayOutputStream out) {
        Thread thread = new Thread(() -> {
            byte[] buf = new byte[8192];
            try {
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (n > 0) out.write(buf, 0, n);
                }
            } catch (IOException ignored) {
            } finally {
                try { in.close(); } catch (IOException ignored) {}
            }
        }, "iqoo-su-stream");
        thread.setDaemon(true);
        thread.start();
        return thread;
    }

    private static String quote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static String error(String message) {
        try {
            return new JSONObject().put("ok", 0).put("msg", message).toString();
        } catch (JSONException e) {
            return "{\"ok\":0,\"msg\":\"Root 执行失败\"}";
        }
    }

    private static String safeMessage(Exception e) {
        String msg = e.getMessage();
        return msg == null || msg.trim().isEmpty() ? e.getClass().getSimpleName() : msg;
    }

    private static final class Result {
        int exitCode = 1;
        boolean timedOut;
        String stdout = "";
        String stderr = "";
    }
}
