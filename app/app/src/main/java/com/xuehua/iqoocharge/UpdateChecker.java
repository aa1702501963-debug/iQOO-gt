package com.xuehua.iqoocharge;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 检查 APK 更新：只读仓库 update.json，不再检查旧版脚本包。 */
final class UpdateChecker {
    private static final String UPDATE_URL =
            "https://raw.githubusercontent.com/aa1702501963-debug/iQOO-gt/main/update.json";
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    interface Cb {
        void on(JSONObject o);
    }

    private UpdateChecker() {}

    static void check(Context context, Cb cb) {
        final Context app = context.getApplicationContext();
        EXEC.execute(() -> {
            JSONObject out = fetch();
            MAIN.post(() -> cb.on(out));
        });
    }

    private static JSONObject fetch() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(UPDATE_URL).openConnection();
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3000);
            conn.setRequestProperty("User-Agent", "iqoo-charge-app");
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] tmp = new byte[8192];
            int n;
            while (in != null && (n = in.read(tmp)) >= 0) buf.write(tmp, 0, n);
            String body = buf.toString("UTF-8").trim();
            JSONObject remote = new JSONObject(body);
            int latestCode = remote.optInt("versionCode", 0);
            String latest = remote.optString("version", "");
            String apk = remote.optString("apkUrl", remote.optString("zipUrl",
                    remote.optString("url", "")));
            String changelog = remote.optString("changelog", "");
            int currentCode = BuildConfig.VERSION_CODE;
            JSONObject out = new JSONObject();
            out.put("ok", 1);
            out.put("current", BuildConfig.VERSION_NAME);
            out.put("currentCode", currentCode);
            out.put("latest", latest);
            out.put("latestCode", latestCode);
            out.put("hasUpdate", latestCode > currentCode ? 1 : 0);
            out.put("url", apk);
            out.put("changelog", changelog);
            return out;
        } catch (Exception e) {
            JSONObject out = new JSONObject();
            try {
                out.put("ok", 0);
                out.put("msg", "连接仓库失败：" + e.getMessage());
            } catch (Exception ignored) {}
            return out;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
