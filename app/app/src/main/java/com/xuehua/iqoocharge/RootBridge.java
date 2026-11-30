package com.xuehua.iqoocharge;

import android.app.Activity;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

/** 暴露给 WebUI 的 Root 桥：IqooRoot.exec / recheckRoot。 */
public final class RootBridge {
    private final Activity activity;
    private final WebView webView;

    RootBridge(Activity activity, WebView webView) {
        this.activity = activity;
        this.webView = webView;
    }

    @JavascriptInterface
    public String exec(String query) {
        return RootShell.api(activity.getApplicationContext(), query);
    }

    @JavascriptInterface
    public void recheckRoot() {
        RootShell.recheckRoot(activity.getApplicationContext(), this::postStatus);
    }

    private void postStatus(int state, String message) {
        activity.runOnUiThread(() -> {
            try {
                JSONObject obj = new JSONObject();
                obj.put("state", state);
                obj.put("root", state == RootShell.STATE_GRANTED ? 1 : 0);
                obj.put("msg", message);
                String js = "if(window.IqooRootStatus){window.IqooRootStatus(" + obj + ");}";
                webView.evaluateJavascript(js, null);
            } catch (Exception ignored) {
            }
        });
    }
}
