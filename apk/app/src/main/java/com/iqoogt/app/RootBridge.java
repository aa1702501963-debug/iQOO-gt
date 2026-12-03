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
        final Shell.Result r = Shell.run(cmd, 15000);
        post(new Runnable() {
            @Override public void run() {
                WebView wv = web.get();
                if (wv == null) return;
                String js = "(function(){var f=window['ksu_" + js(ref) + "']||window[" + js(ref) + "];" +
                        "if(f){f(" + r.rc + "," + js(r.out) + "," + js(r.err) + ");}})();";
                wv.evaluateJavascript(js, null);
            }
        });
    }

    /** 右上角 root 检测：同步返回 JSON 给前端。 */
    @JavascriptInterface
    public String checkRoot() {
        if (!Shell.hasSu()) {
            return "{\"ok\":0,\"root\":0,\"msg\":\"未检测到 su（KernelSU / APatch / Magisk），请先获取 root\"}";
        }
        Shell.Result r = Shell.run("id", 6000);
        String id = r.out.trim();
        if (r.rc == 0 && id.contains("uid=0")) {
            return "{\"ok\":1,\"root\":1,\"id\":" + js(id) + "}";
        }
        return "{\"ok\":0,\"root\":0,\"msg\":\"su 存在但授权被拒绝或未拿到 uid=0\"}";
    }

    private void post(Runnable r) {
        Activity a = act.get();
        if (a != null) a.runOnUiThread(r);
        else r.run();
    }

    /** 转成 JS 字符串字面量（含双引号）。 */
    static String js(String s) {
        if (s == null) s = "";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append("\"");
        return sb.toString();
    }
}
