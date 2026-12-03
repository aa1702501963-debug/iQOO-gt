package com.iqoogt.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.TextView;

/**
 * 独立 App 壳：内嵌现有 WebUI，root 命令经 RootBridge 走 su 执行。
 *
 * ★ 1.1.0 起把「启动不崩」当成硬指标：
 *   · onCreate 整体兜底，WebView 起不来就退化成原生文字页，绝不白屏退出
 *   · 前台服务启动失败不再让进程挂掉（Android 12+ 有启动限制）
 *   · 脚本释放全程在后台线程，UI 线程只做视图更新，且判断页面是否已销毁
 */
public class MainActivity extends Activity {

    private WebView web;
    private View bootMask;
    private TextView bootMsg;
    private TextView bootVer;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean destroyed = false;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        try {
            setContentView(R.layout.activity_main);
            bootMask = findViewById(R.id.bootMask);
            bootMsg = findViewById(R.id.bootMsg);
            bootVer = findViewById(R.id.bootVer);
            /* 启动页即「版本界面」：把当前版本直接印出来，省得用户去设置里翻 */
            if (bootVer != null) {
                bootVer.setText("v" + BuildConfigLike.VERSION_NAME + " · " + BuildConfigLike.VERSION_CODE);
            }
        } catch (Throwable t) {
            // 布局都挂不上时，至少给个能看的页面，而不是直接退出
            fallback("界面初始化失败：" + brief(t));
            return;
        }

        try {
            web = findViewById(R.id.web);
            WebSettings s = web.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setAllowFileAccess(true);
            s.setAllowContentAccess(true);
            s.setDatabaseEnabled(true);
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            s.setLoadWithOverviewMode(true);
            s.setUseWideViewPort(true);
            s.setJavaScriptCanOpenWindowsAutomatically(false);

            web.setWebViewClient(new WebViewClient() {
                @Override
                public boolean shouldOverrideUrlLoading(WebView view, String url) {
                    if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                        try {
                            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                            return true;
                        } catch (Throwable ignored) { }
                    }
                    return false;
                }
            });
            // 注入与 KSU 同名的桥，前端探测到 window.ksu.exec 即可直接用
            web.addJavascriptInterface(new RootBridge(this, web), "ksu");
        } catch (Throwable t) {
            // 部分 ROM 裁了 WebView：明确告诉用户，而不是闪退
            fallback("系统 WebView 不可用，无法加载界面。\n\n请安装或更新「Android System WebView」后重试。\n\n" + brief(t));
            return;
        }

        // 脚本释放与界面加载都放后台，避免主线程卡在 su 授权上被判 ANR
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok;
                try {
                    ok = AssetInstaller.installIfNeeded(MainActivity.this);
                } catch (Throwable t) {
                    ok = false;
                }
                final boolean ready = ok;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (destroyed) return;
                        if (ready) {
                            loadUi();
                        } else {
                            showBoot("未拿到 root 或脚本释放失败。\n\n请确认已授予 root 权限（KernelSU / APatch / Magisk），\n授权后重新打开本应用。");
                        }
                    }
                });
            }
        }).start();

        startGuardSafely();
        requestBatteryWhitelist();

        // 上次崩溃记录：只在有记录时提示，清掉后不再打扰
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (destroyed || bootMsg == null) return;
                String crash = CrashHandler.readLast(MainActivity.this);
                if (crash == null) return;
                CrashHandler.clear(MainActivity.this);
                bootMsg.setText("上次启动异常，已记录：\n\n" + firstLines(crash, 6)
                        + "\n\n（完整记录见应用目录 crash_last.txt）");
            }
        }, 2200);
    }

    private void loadUi() {
        try {
            web.loadUrl(App.HOME_URL);
        } catch (Throwable t) {
            fallback("界面加载失败：" + brief(t));
            return;
        }
        // 给 WebView 一点时间出首帧，再撤掉原生遮罩，避免闪一下黑屏
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (!destroyed && bootMask != null) bootMask.setVisibility(View.GONE);
            }
        }, 350);
    }

    private void showBoot(final String msg) {
        if (destroyed || bootMsg == null) return;
        bootMsg.setText(msg);
    }

    /** 前台服务启动失败绝不能让进程崩：Android 12+ 有后台启动限制。 */
    private void startGuardSafely() {
        try {
            Intent svc = new Intent(this, GuardService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc);
            else startService(svc);
        } catch (Throwable t) {
            try {
                startService(new Intent(this, GuardService.class));
            } catch (Throwable ignored) {
                // 服务起不来也不影响界面控制；守护可由用户操作时再拉起
            }
        }
    }

    /** 引导加入电池优化白名单，降低被系统后台杀掉的概率；已在白名单则不打扰。 */
    private void requestBatteryWhitelist() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) return;
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) { }
    }

    /** 原生兜底页：不依赖 WebView，保证用户能看到原因。 */
    private void fallback(String msg) {
        try {
            TextView tv = new TextView(this);
            tv.setText(msg);
            tv.setTextColor(0xFF243052);      /* 浅色底上的深字 */
            tv.setTextSize(13f);
            tv.setPadding(48, 96, 48, 48);
            tv.setBackgroundColor(0xFFF5F7FB);
            tv.setLineSpacing(6f, 1f);
            setContentView(tv);
        } catch (Throwable ignored) { }
    }

    private static String brief(Throwable t) {
        if (t == null) return "未知错误";
        String m = t.getMessage();
        return t.getClass().getSimpleName() + (m == null ? "" : "：" + m);
    }

    private static String firstLines(String s, int n) {
        String[] ls = s.split("\n");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ls.length && i < n; i++) {
            if (i > 0) sb.append('\n');
            sb.append(ls[i]);
        }
        return sb.toString();
    }

    @Override
    public void onBackPressed() {
        try {
            if (web != null && web.canGoBack()) {
                web.goBack();
                return;
            }
        } catch (Throwable ignored) { }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        try {
            if (web != null) {
                web.removeJavascriptInterface("ksu");
                web.destroy();
                web = null;
            }
        } catch (Throwable ignored) { }
        super.onDestroy();
    }
}
