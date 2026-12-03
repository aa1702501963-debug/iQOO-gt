package com.iqoogt.app;

import android.app.Activity;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import java.lang.ref.WeakReference;

/**
 * WebView ↔ root 桥。
 * 前端 app.js 里的 ksu 探测会识别出这里注入的 window.ksu：
 * 它提供与 KernelSU WebUI 一致的 exec(cmd, args, ref) 回调签名，
 * 所以现有界面脚本一行不用改就能跑在独立 App 里。
 *
 * 执行通道走 {@link ShellSession} 的常驻 su 会话，
 * 不再为每一拍轮询都重新 fork 一个 su 进程 —— 这是 App 版界面卡顿的主因。
 *
 * 除 exec 外额外提供：
 *   checkRoot()   —— 同步检测 su / uid=0（界面上已无入口，保留给内部与兼容用）
 *   cleanup()     —— 清理旧版残留（停旧守护 + 清脚本目录 + 清过期标记，保留配置）
 *   crashInfo()   —— 读取上次崩溃记录
 */
public class RootBridge {

    private final WeakReference<Activity> act;
    private final WeakReference<WebView> web;

    public RootBridge(Activity act, WebView web) {
        this.act = new WeakReference<>(act);
        this.web = new WeakReference<>(web);
    }

    /** 与 KSU exec 对齐：命令执行完通过 window['ksu_<ref>'](rc, stdout, stderr) 回调。 */
    @JavascriptInterface
    public void exec(String cmd, String args, final String ref) {
        final Shell.Result r = ShellSession.exec(cmd, 15000);
        final String cbRef = Json.esc(ref);
        post(new Runnable() {
            @Override public void run() {
                WebView wv = web.get();
                if (wv == null) return;
                String js = "(function(){var f=window['ksu_" + cbRef + "']||window[" + Json.q(ref) + "];" +
                        "if(f){f(" + r.rc + "," + Json.q(r.out) + "," + Json.q(r.err) + ");}})();";
                try {
                    wv.evaluateJavascript(js, null);
                } catch (Throwable ignored) { }
            }
        });
    }

    /** 同步返回 root 状态 JSON（界面已无入口，保留内部判断与外部调用）。 */
    @JavascriptInterface
    public String checkRoot() {
        try {
            if (!Shell.hasSu()) {
                return "{\"ok\":0,\"root\":0,\"msg\":\"未检测到 su（KernelSU / APatch / Magisk），请先获取 root\"}";
            }
            Shell.Result r = Shell.run("id", 8000);
            String id = r.out.trim();
            if (r.rc == 0 && id.contains("uid=0")) {
                return "{\"ok\":1,\"root\":1,\"id\":" + Json.q(id) + "}";
            }
            return "{\"ok\":0,\"root\":0,\"msg\":\"su 存在但未拿到 uid=0（授权被拒绝或超时）\"}";
        } catch (Throwable t) {
            return "{\"ok\":0,\"root\":0,\"msg\":" + Json.q("检测异常：" + t) + "}";
        }
    }

    /** 清理旧版残留。保留用户配置，清脚本目录与过期标记。 */
    @JavascriptInterface
    public String cleanup() {
        try {
            return Cleanup.run(true);
        } catch (Throwable t) {
            return "{\"ok\":0,\"err\":" + Json.q(String.valueOf(t)) + "}";
        }
    }

    /** 读取上次崩溃记录；没有则返回空串。 */
    @JavascriptInterface
    public String crashInfo() {
        try {
            Activity a = act.get();
            if (a == null) return "";
            String s = CrashHandler.readLast(a);
            return s == null ? "" : s;
        } catch (Throwable t) {
            return "";
        }
    }

    private void post(Runnable r) {
        Activity a = act.get();
        if (a != null) a.runOnUiThread(r);
        else r.run();
    }
}
