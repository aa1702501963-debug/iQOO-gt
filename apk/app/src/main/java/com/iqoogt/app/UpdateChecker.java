package com.iqoogt.app;

import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * App 自查更新。
 *
 * 只认 update.json 里的 apkVersion / apkVersionCode，模块的 version 字段一概不看——
 * 模块升到 4.10 而 App 没动时，这里必须报「已是最新」，不能串台。
 * 反过来，模块 WebUI 那边也不再展示 App 的下载入口。
 *
 * 不依赖模块脚本：APK 自己用 HttpURLConnection 拉 update.json，
 * 所以没装模块 / 模块脚本没释放 也能查。
 */
public final class UpdateChecker {

    /** 四个源轮流试，取 apkVersionCode 最大的那份（刚发版时 raw 可能还是旧缓存） */
    private static final String[] SOURCES = {
            "https://raw.githubusercontent.com/aa1702501963-debug/iQOO-gt/main/update.json",
            "https://cdn.jsdelivr.net/gh/aa1702501963-debug/iQOO-gt@main/update.json",
            "https://ghfast.top/https://raw.githubusercontent.com/aa1702501963-debug/iQOO-gt/main/update.json",
            "https://gh-proxy.com/https://raw.githubusercontent.com/aa1702501963-debug/iQOO-gt/main/update.json"
    };

    public static final String REPO = "https://github.com/aa1702501963-debug/iQOO-gt";
    public static final String RELEASES = REPO + "/releases";

    public static final class Info {
        public boolean ok;
        public int latestCode;
        public String latest = "";
        public String changelog = "";
        public String apkUrl = "";
        public String err = "";

        public boolean hasUpdate() {
            return ok && apkUrl.length() > 0 && latestCode > BuildConfigLike.VERSION_CODE;
        }
    }

    public interface Cb {
        void onResult(Info info);
    }

    private UpdateChecker() { }

    public static void check(final Cb cb) {
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override public void run() {
                final Info r = fetch();
                h.post(new Runnable() {
                    @Override public void run() {
                        try { cb.onResult(r); } catch (Throwable ignore) { }
                    }
                });
            }
        }, "upd-check").start();
    }

    private static Info fetch() {
        Info best = null;
        for (String u : SOURCES) {
            String body = get(u);
            if (body == null) { continue; }
            try {
                JSONObject o = new JSONObject(body);
                Info it = new Info();
                it.ok = true;
                it.latest = o.optString("apkVersion", "");
                it.latestCode = o.optInt("apkVersionCode", 0);
                it.changelog = o.optString("changelog", "");
                it.apkUrl = o.optString("apkUrl", "");
                if (it.apkUrl.length() == 0) { continue; }
                if (best == null || it.latestCode > best.latestCode) { best = it; }
            } catch (Throwable ignore) { }
        }
        if (best == null) {
            Info e = new Info();
            e.err = "连不上仓库，检查网络后重试";
            return e;
        }
        return best;
    }

    private static String get(String u) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "iQOO-GT-App/" + BuildConfigLike.VERSION_NAME);
            if (c.getResponseCode() != 200) { return null; }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > 256 * 1024) { break; }
            }
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) { c.disconnect(); }
        }
    }

    /**
     * 下载源：GitHub 原始 + 两个常用加速。
     * 返回 {{名称, 链接}, ...}，前端按顺序摆按钮。
     * 用 two-dim 数组是为了不额外造类，调用方就两列。
     */
    public static String[][] mirrors(String apkUrl) {
        if (apkUrl == null || apkUrl.length() == 0) {
            return new String[0][];
        }
        return new String[][] {
                { "GitHub 官方", apkUrl },
                { "ghfast 加速", "https://ghfast.top/" + apkUrl },
                { "gh-proxy 加速", "https://gh-proxy.com/" + apkUrl }
        };
    }
}
