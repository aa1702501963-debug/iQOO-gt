package com.iqoogt.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.iqoogt.app.ui.Api;
import com.iqoogt.app.ui.Fmt;
import com.iqoogt.app.ui.HomePage;
import com.iqoogt.app.ui.Panels;
import com.iqoogt.app.ui.ParamPage;
import com.iqoogt.app.ui.PowerPage;
import com.iqoogt.app.ui.SettingsPage;
import com.iqoogt.app.ui.Sheet;
import com.iqoogt.app.ui.Theme;
import com.iqoogt.app.ui.ManagePage;
import com.iqoogt.app.ui.GlassBg;
import com.iqoogt.app.ui.GlassCard;
import com.iqoogt.app.ui.GlassEnv;
import com.iqoogt.app.ui.Fx;
import com.iqoogt.app.ui.Ui;

import org.json.JSONObject;

import java.lang.ref.WeakReference;

import com.iqoogt.app.R;

/**
 * 原生主界面：顶部标题栏 + 五页容器 + 底部五 tab。
 * 完全不用 WebView —— 页面都是原生 View，滚动/切换走系统的硬件绘制。
 *
 * 刷新策略（卡顿和闪烁的根治点）：
 *  · 平时只拉 snap（轻量），45 秒才补一次完整 status；
 *  · 只在前台可见时轮询，退到后台立刻停；
 *  · 所有控件都是「值变了才改」，避免每 3 秒整体重建导致闪。
 */
public class MainActivity extends Activity {

    private static WeakReference<MainActivity> sRef;

    /** 模块版本（meta 拉一次就缓存，标题栏和设置页都用它） */
    public static String moduleVer = "";

    private static final String[] MODE_NAME = {"", "低温慢充", "极速快充", "自己调", "交给手机", "均衡"};

    private FrameLayout host;
    private LinearLayout tabbar;
    private final LinearLayout[] tabs = new LinearLayout[5];
    private final ImageView[] icons = new ImageView[5];
    private final TextView[] labels = new TextView[5];
    private TextView headPill, headSub;

    private HomePage home;
    private PowerPage power;
    private ParamPage param;
    private ManagePage manage;
    private SettingsPage settings;
    private final View[] pages = new View[5];

    private final Handler h = new Handler(Looper.getMainLooper());
    private int cur = 0;
    private boolean resumed = false;
    private boolean busy = false;
    private int tickCount = 0;
    private JSONObject last;
    private long lastFullAt = 0;
    private long lastTpAt = 0;
    private long lastLogAt = 0;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        sRef = new WeakReference<MainActivity>(this);
        com.iqoogt.app.ui.FxSettings.load(this);
        try {
            getWindow().setStatusBarColor(Theme.BG);
            getWindow().setNavigationBarColor(Theme.CARD);
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        } catch (Throwable ignored) { }

        setContentView(buildGate());
    }

    @Override protected void onResume() {
        super.onResume();
        GlassEnv.get().start(this);
        if (!gatePassed) {
            checkRoot();
            return;
        }
        resumed = true;
        h.removeCallbacks(tick);
        h.postDelayed(tick, 120);
    }

    @Override protected void onPause() {
        super.onPause();
        GlassEnv.get().stop();
        resumed = false;
        h.removeCallbacks(tick);
    }

    @Override public void onBackPressed() {
        if (Sheet.closeTop()) return;
        if (cur != 0) { select(0); return; }
        super.onBackPressed();
    }

    /* ============ root 门 ============ */

    private TextView gateStatus;
    private boolean gatePassed = false;
    private final java.util.concurrent.atomic.AtomicBoolean checking =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /** 首屏：没有 root 不让进。第一版就是这个逻辑，原生版做回来。 */
    private View buildGate() {
        FrameLayout wrap = new FrameLayout(this);
        wrap.addView(new GlassBg(this), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout root = Ui.vbox(this);
        root.setGravity(Gravity.CENTER);
        root.setPadding(Theme.dp(this, 26), 0, Theme.dp(this, 26), 0);
        wrap.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout card = Ui.card(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(Theme.dp(this, 20), Theme.dp(this, 24),
                Theme.dp(this, 20), Theme.dp(this, 22));

        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher_round);
        card.addView(icon, new LinearLayout.LayoutParams(
                Theme.dp(this, 76), Theme.dp(this, 76)));

        TextView title = Ui.tvb(this, "需要 root 权限", 18f, Theme.FG);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = Ui.matchWrap();
        tlp.topMargin = Theme.dp(this, 14);
        card.addView(title, tlp);

        TextView desc = Ui.tv(this,
                "这个应用要通过 root 读写充电节点、启动保护进程。\n请在 KernelSU / Magisk 里给本应用授权后再进来。",
                Theme.FS_SMALL, Theme.FG3);
        desc.setGravity(Gravity.CENTER);
        desc.setLineSpacing(Theme.dp(this, 4), 1f);
        LinearLayout.LayoutParams dlp = Ui.matchWrap();
        dlp.topMargin = Theme.dp(this, 8);
        card.addView(desc, dlp);

        gateStatus = Ui.tv(this, "正在检测 root 权限…", Theme.FS_TINY, Theme.FG3);
        gateStatus.setGravity(Gravity.CENTER);
        gateStatus.setLineSpacing(Theme.dp(this, 3), 1f);
        LinearLayout.LayoutParams slp = Ui.matchWrap();
        slp.topMargin = Theme.dp(this, 14);
        card.addView(gateStatus, slp);

        TextView retry = Ui.btnPrimary(this, "重新检测");
        retry.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { checkRoot(); }
        });
        LinearLayout.LayoutParams rlp = Ui.matchWrap();
        rlp.topMargin = Theme.dp(this, 16);
        card.addView(retry, rlp);

        root.addView(card);
        return wrap;
    }

    private void checkRoot() {
        if (gatePassed) return;
        if (!checking.compareAndSet(false, true)) return;
        if (gateStatus != null) gateStatus.setText("正在检测 root 权限…\n如果弹出授权框，请点允许");
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                String detail = "";
                try {
                    Shell.Result r = ShellSession.exec("id -u", 9000);
                    String out = r.out == null ? "" : r.out.trim();
                    ok = r.root && "0".equals(out);
                    if (!ok) detail = r.root ? ("当前 uid=" + out) : "su 不可用";
                } catch (Throwable t) {
                    detail = String.valueOf(t);
                }
                final boolean fok = ok;
                final String fd = detail;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        checking.set(false);
                        if (fok) {
                            enterMain();
                        } else if (gateStatus != null) {
                            gateStatus.setText("没有拿到 root 权限"
                                    + (fd.length() > 0 ? "（" + fd + "）" : "")
                                    + "\n在管理器里授权后点「重新检测」");
                        }
                    }
                });
            }
        }, "root-check").start();
    }

    private void enterMain() {
        if (gatePassed) return;
        gatePassed = true;
        resumed = true;
        View main = buildRoot();
        setContentView(main);
        Fx.bindTree(main);
        select(0);
        h.removeCallbacks(tick);
        h.postDelayed(tick, 120);
        ensureAssets();
    }

    /**
     * 进主界面前先确认 /data/adb/iqoo_gt_app 里释放的脚本是当前 APK 版本。
     * 之前只在常驻服务里释放：su 授权晚一步就会失败，之后一直跑旧脚本，
     * 表现是「装了新版但功能没变、版本号还是旧的」。这里补一次校验。
     */
    private void ensureAssets() {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    if (BuildConfigLike.ASSET_TAG.equals(AssetInstaller.currentTag())) return;
                    if (!AssetInstaller.forceInstall(MainActivity.this)) return;
                    Api.invalidateModdir();
                    // 正在跑的旧定时进程还是老逻辑（按墙钟走），换成新脚本后要重启它
                    ShellSession.exec("p=$(sed -n 's/^TIMER_PID=//p' /data/adb/iqoo_gt.state 2>/dev/null | head -n1);"
                            + " case \"$p\" in ''|*[!0-9]*) ;; *) kill \"$p\" 2>/dev/null ;; esac;"
                            + " sh " + App.APP_DIR + "/ext/timer.sh resume 2>/dev/null", 8000);
                    h.post(new Runnable() {
                        @Override public void run() {
                            toast("内置脚本已更新到 " + BuildConfigLike.VERSION_NAME);
                            requestRefresh(true);
                        }
                    });
                } catch (Throwable ignored) { }
            }
        }, "asset-check").start();
    }

    /* ============ 界面骨架 ============ */

    private View buildRoot() {
        FrameLayout shell = new FrameLayout(this);
        shell.addView(new GlassBg(this), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout root = Ui.vbox(this);
        shell.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        /* 顶部 */
        LinearLayout head = Ui.hbox(this);
        head.setPadding(Theme.dp(this, Theme.PAD_PAGE), Theme.dp(this, 12),
                Theme.dp(this, Theme.PAD_PAGE), Theme.dp(this, 8));

        LinearLayout titleBox = Ui.vbox(this);
        titleBox.addView(Ui.tvb(this, "充电管理", 20f, Theme.FG));
        headSub = Ui.tv(this, "iQOO · v" + BuildConfigLike.VERSION_NAME, 10.5f, Theme.FG3);
        headSub.setPadding(0, Theme.dp(this, 2), 0, 0);
        titleBox.addView(headSub);
        head.addView(titleBox, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        headPill = Ui.pill(this, "—", Theme.IDLE, Theme.IDLE_S);
        head.addView(headPill);
        root.addView(head);

        /* 内容区：页面 + 悬浮底栏叠在一起 */
        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        host = new FrameLayout(this);
        content.addView(host, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        home = new HomePage(this);
        power = new PowerPage(this);
        param = new ParamPage(this);
        manage = new ManagePage(this);
        settings = new SettingsPage(this);

        pages[0] = home.build();
        pages[1] = power.build();
        pages[2] = param.build();
        pages[3] = manage.build();
        pages[4] = settings.build();

        for (int i = 0; i < pages.length; i++) {
            host.addView(pages[i], new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            pages[i].setVisibility(i == 0 ? View.VISIBLE : View.GONE);
        }

        /* 悬浮底部导航：圆角胶囊，浮在内容上方 */
        GlassCard nb = new GlassCard(this, LinearLayout.HORIZONTAL);
        nb.body(Theme.alpha(0xFFFFFF, 0.58f)).specular(1.15f).shadow(1.3f).radiusDp(26);
        try {
            nb.setElevation(Theme.dp(this, 6));
        } catch (Throwable ignored) { }
        nb.setPadding(Theme.dp(this, 5), Theme.dp(this, 6),
                Theme.dp(this, 5), Theme.dp(this, 6));
        tabbar = nb;

        String[] names = {"首页", "功率", "参数", "管理", "设置"};
        int[] ic = {R.drawable.ic_tab_home, R.drawable.ic_tab_power, R.drawable.ic_tab_params,
                R.drawable.ic_tab_manage, R.drawable.ic_tab_settings};
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            LinearLayout tab = Ui.vbox(this);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(0, 0, 0, 0);
            tabs[i] = tab;

            ImageView iv = new ImageView(this);
            iv.setImageResource(ic[i]);
            tab.addView(iv, new LinearLayout.LayoutParams(
                    Theme.dp(this, 22), Theme.dp(this, 22)));
            icons[i] = iv;

            TextView tv = Ui.tv(this, names[i], 10f, Theme.FG3);
            tv.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams tlp2 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tlp2.topMargin = Theme.dp(this, 2);
            tab.addView(tv, tlp2);
            labels[i] = tv;

            tab.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { select(idx); }
            });
            /* 高度撑满底栏：选中背景才会和底栏等高、内容永远垂直居中 */
            tabbar.addView(tab, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }

        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, 64));
        tlp.gravity = Gravity.BOTTOM;
        tlp.leftMargin = Theme.dp(this, 12);
        tlp.rightMargin = Theme.dp(this, 12);
        tlp.bottomMargin = Theme.dp(this, 12);
        content.addView(tabbar, tlp);

        paintTabs();
        return shell;
    }

    private void select(int idx) {
        if (idx < 0 || idx > 4) return;
        cur = idx;
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
        }
        paintTabs();
        if (idx == 1) power.loadMeta();
        if (idx == 0) home.onShow();
        if (idx == 3) manage.tick();
        if (last != null) bindAll(last);
        h.removeCallbacks(tick);
        if (resumed) h.postDelayed(tick, 60);
    }

    private void paintTabs() {
        for (int i = 0; i < 5; i++) {
            boolean on = i == cur;
            int c = on ? Theme.PRIMARY : Theme.FG3;
            try {
                icons[i].setColorFilter(c);
            } catch (Throwable ignored) { }
            labels[i].setTextColor(c);
            if (tabs[i] != null) {
                tabs[i].setBackground(on ? Ui.glassPill(Theme.alpha(Theme.PRIMARY, 0.14f)) : null);
            }
        }
    }

    /* ============ 轮询 ============ */

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            poll();
            h.postDelayed(this, 3000);
        }
    };

    private void poll() {
        if (busy) return;
        busy = true;
        tickCount++;

        final boolean full = last == null
                || System.currentTimeMillis() - lastFullAt > 45000;
        Api.call(full ? "status" : "snap", new Api.Cb() {
            @Override public void onResult(JSONObject o, String err) {
                busy = false;
                if (err != null) {
                    if (headPill != null) {
                        Ui.pillStyle(headPill, Theme.WARN, Theme.WARN_S);
                        setText(headPill, "未连接");
                    }
                    return;
                }
                if (full) lastFullAt = System.currentTimeMillis();
                last = o;
                Panels.keep(o);
                bindAll(o);
                sidePoll();
            }
        });
    }

    /** 温度 / 日志 / 定时：分频拉，别跟主状态抢线程 */
    private void sidePoll() {
        long now = System.currentTimeMillis();
        if (now - lastTpAt > 12000) {
            lastTpAt = now;
            Api.call("tpget", new Api.Cb() {
                @Override public void onResult(JSONObject o, String err) {
                    if (err == null && cur == 0) home.bindTp(o);
                }
            });
        }
        if (cur == 0 && now - lastLogAt > 10000) {
            lastLogAt = now;
            Api.call("log", "n=40", new Api.Cb() {
                @Override public void onResult(JSONObject o, String err) {
                    if (err != null) return;
                    home.bindLog(Api.s(o, "data", ""));
                }
            });
        }
        if (cur == 3) {
            Api.call("timer", new Api.Cb() {
                @Override public void onResult(JSONObject o, String err) {
                    if (err == null) manage.bind(o);
                }
            });
        }
    }

    private void bindAll(JSONObject o) {
        int mode = Api.i(o, "mode", 4);
        if (headPill != null) {
            String name = MODE_NAME[Math.max(1, Math.min(5, mode))];
            setText(headPill, name);
            boolean orig = mode == 4;
            Ui.pillStyle(headPill, orig ? Theme.IDLE : Theme.PRIMARY,
                    orig ? Theme.IDLE_S : Theme.PRIMARY_S);
        }
        if (moduleVer.length() == 0) loadMeta();
        if (headSub != null && moduleVer.length() > 0) {
            String t = "iQOO · v" + moduleVer.replaceFirst("^v", "");
            if (!t.contentEquals(headSub.getText())) headSub.setText(t);
        }
        home.bind(o);
        power.bind(o);
        param.bind(o);
        settings.bind(o);
        manage.bindMain(o);
    }

    private void loadMeta() {
        Api.call("meta", new Api.Cb() {
            @Override public void onResult(JSONObject o, String err) {
                if (err != null) return;
                String v = Api.s(o, "version", "");
                if (v.length() > 0) {
                    moduleVer = v;
                    bindModuleVer();
                }
            }
        });
    }

    private void bindModuleVer() {
        String t = "iQOO · v" + moduleVer.replaceFirst("^v", "");
        setText(headSub, t);
        if (settings != null) settings.bindVer(moduleVer);
        if (power != null) { /* 功率页不显示版本 */ }
    }

    /** 给设置页/面板用 */
    public static String ver() {
        return moduleVer.length() == 0 ? BuildConfigLike.VERSION_NAME : moduleVer;
    }

    /* ============ 后台任务回调入口 ============ */

    /** 交还手机的进度轮询 */
    public static void pollRelease() {
        final MainActivity a = sRef == null ? null : sRef.get();
        if (a == null) return;
        final int[] tries = {0};
        final Runnable[] self = new Runnable[1];
        Runnable r = new Runnable() {
            @Override public void run() {
                MainActivity act = sRef == null ? null : sRef.get();
                if (act == null) return;
                Api.call("releasestatus", new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) {
                            if (tries[0]++ < 6) act.h.postDelayed(self[0], 1500);
                            return;
                        }
                        String st = Api.s(o, "state", "");
                        if ("running".equals(st)) {
                            if (tries[0]++ < 40) act.h.postDelayed(self[0], 1500);
                            return;
                        }
                        if ("done".equals(st)) {
                            String rc = Api.s(o, "rc", "0");
                            toast("0".equals(rc) ? "已交还手机，策略回到原厂"
                                    : "交还完成，但有一步没成功（rc=" + rc + "）");
                        } else {
                            toast("交还没有开始，请重试");
                        }
                        a.requestRefresh(true);
                    }
                });
            }
        };
        self[0] = r;
        a.h.postDelayed(r, 800);
    }

    public static void requestRefresh(final boolean full) {
        final MainActivity a = sRef == null ? null : sRef.get();
        if (a == null) return;
        a.h.post(new Runnable() {
            @Override public void run() {
                a.lastFullAt = full ? 0 : a.lastFullAt;
                a.busy = false;
                a.poll();
            }
        });
    }

    public static void toast(final String msg) {
        if (msg == null || msg.length() == 0) return;
        final Context c = AppCtx.get();
        if (c == null) return;
        Handler m = new Handler(Looper.getMainLooper());
        m.post(new Runnable() {
            @Override public void run() {
                try {
                    Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) { }
            }
        });
    }

    private static void setText(TextView t, String s) {
        if (t != null && s != null && !s.contentEquals(t.getText())) t.setText(s);
    }
}
