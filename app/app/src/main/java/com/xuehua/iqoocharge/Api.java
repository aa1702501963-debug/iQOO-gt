package com.xuehua.iqoocharge;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 串行执行 Root 请求，结果回主线程。 */
final class Api {
    interface Cb {
        void on(JSONObject o);
    }

    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private Api() {}

    static String q(String... pairs) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (b.length() > 0) b.append('&');
            b.append(pairs[i]).append('=').append(encode(pairs[i + 1]));
        }
        return b.toString();
    }

    static void call(Context context, String query, Cb cb) {
        if (context instanceof MainActivity && !((MainActivity) context).isRootGranted()) {
            JSONObject err = new JSONObject();
            try {
                err.put("ok", 0);
                err.put("msg", "请先在右上角授权 Root");
            } catch (Exception ignored) {
            }
            MAIN.post(() -> cb.on(err));
            return;
        }
        final Context app = context.getApplicationContext();
        EXEC.execute(() -> {
            String raw = RootShell.api(app, query);
            JSONObject out;
            try {
                out = new JSONObject(raw);
            } catch (Exception e) {
                out = new JSONObject();
                try {
                    out.put("ok", 0);
                    out.put("msg", "返回内容无法解析");
                } catch (Exception ignored) {
                }
            }
            final JSONObject result = out;
            MAIN.post(() -> cb.on(result));
        });
    }

    static JSONObject merge(JSONObject base, JSONObject overlay) {
        if (base == null) return overlay;
        if (overlay == null) return base;
        try {
            JSONObject out = new JSONObject(base.toString());
            Iterator<String> keys = overlay.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                out.put(k, overlay.get(k));
            }
            return out;
        } catch (Exception e) {
            return overlay;
        }
    }

    static JSONObject status(JSONObject o) {
        if (o == null) return null;
        JSONObject d = o.optJSONObject("data");
        return d != null ? d : o;
    }

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
