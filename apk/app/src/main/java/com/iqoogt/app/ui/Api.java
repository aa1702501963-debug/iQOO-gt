package com.iqoogt.app.ui;

import android.os.Handler;
import android.os.Looper;

import com.iqoogt.app.Shell;
import com.iqoogt.app.ShellSession;

import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 数据层：直接调模块的 api.sh，不再经过 WebView。
 *
 * 与 WebUI 用的是同一套接口和同一份返回 JSON，所以字段含义、档位语义、
 * 各种「停充/守护/温度」的判断口径和网页版完全一致。
 *
 * 线程模型：
 *   · 请求丢给一个单线程池顺序执行（api.sh 本身要读配置、读 sysfs，
 *     并发跑只会互相抢锁，串行反而更快，也不会打乱状态）；
 *   · 回调统一 post 到主线程，界面层不用自己切线程。
 */
public final class Api {

    public interface Cb {
        /** o 非空表示成功；err 非空表示失败 */
        void onResult(JSONObject o, String err);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService POOL = Executors.newSingleThreadExecutor();

    private static volatile String moddir = null;

    private Api() {}

    /* ================= 便捷取值 ================= */

    public static int i(JSONObject o, String k, int def) {
        if (o == null) return def;
        return o.optInt(k, def);
    }

    public static double d(JSONObject o, String k, double def) {
        if (o == null) return def;
        return o.optDouble(k, def);
    }

    public static String s(JSONObject o, String k, String def) {
        if (o == null) return def;
        String v = o.optString(k, def);
        return v == null ? def : v;
    }

    public static boolean has(JSONObject o, String k) {
        return o != null && o.has(k) && !o.isNull(k);
    }

    /* ================= 调用 ================= */

    public static void call(String act, Cb cb) {
        call(act, null, 12000, cb);
    }

    public static void call(String act, String extra, Cb cb) {
        call(act, extra, 12000, cb);
    }

    /**
     * @param act   接口动作（status / snap / mode / set ...）
     * @param extra 追加参数，形如 "m=2&soc=80"，可为 null
     */
    public static void call(final String act, final String extra, final int timeoutMs, final Cb cb) {
        POOL.execute(new Runnable() {
            @Override public void run() {
                final String dir = moddir();
                if (dir == null) {
                    done(cb, null, "找不到模块脚本目录，请先在 KernelSU / Magisk 里安装模块，或在设置里点一次「清理旧版残留」重新释放");
                    return;
                }
                String q = "act=" + act;
                if (extra != null && extra.length() > 0) q += "&" + extra;
                String cmd = "sh '" + dir + "/webroot/api.sh' '" + q + "'";
                Shell.Result r;
                try {
                    r = ShellSession.exec(cmd, timeoutMs);
                } catch (Throwable t) {
                    done(cb, null, "执行异常：" + t);
                    return;
                }
                String out = r.out == null ? "" : r.out;
                int b = out.indexOf('{');
                int e = out.lastIndexOf('}');
                if (b < 0 || e <= b) {
                    String detail = (r.err != null && r.err.trim().length() > 0)
                            ? r.err.trim() : out.trim();
                    if (detail.length() == 0) detail = "脚本没有返回内容（rc=" + r.rc + "）";
                    done(cb, null, detail);
                    return;
                }
                String js = out.substring(b, e + 1);
                JSONObject o;
                try {
                    o = new JSONObject(js);
                } catch (Throwable t) {
                    done(cb, null, "返回内容不是有效 JSON");
                    return;
                }
                if (o.optInt("ok", 0) != 1) {
                    String msg = o.optString("msg", "");
                    if (msg == null || msg.length() == 0) msg = o.optString("err", "操作失败");
                    done(cb, o, msg);
                    return;
                }
                done(cb, o, null);
            }
        });
    }

    private static void done(final Cb cb, final JSONObject o, final String err) {
        if (cb == null) return;
        MAIN.post(new Runnable() {
            @Override public void run() { cb.onResult(o, err); }
        });
    }

    /** 模块脚本目录：APK 自己释放的优先，其次模块安装目录 */
    public static String moddir() {
        String d = moddir;
        if (d != null) return d.length() == 0 ? null : d;
        try {
            Shell.Result r = ShellSession.exec(
                    "for d in /data/adb/iqoo_gt_app /data/adb/modules/iqoo_gt /data/adb/modules_update/iqoo_gt;"
                            + " do if [ -f \"$d/webroot/api.sh\" ]; then echo \"$d\"; break; fi; done", 8000);
            String out = r.out == null ? "" : r.out.trim();
            int nl = out.indexOf("\n");
            if (nl > 0) out = out.substring(0, nl).trim();
            moddir = out;
        } catch (Throwable t) {
            moddir = "";
        }
        return moddir.length() == 0 ? null : moddir;
    }

    public static void invalidateModdir() {
        moddir = null;
    }
}
