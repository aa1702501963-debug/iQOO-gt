package com.iqoogt.app;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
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
import com.iqoogt.app.ui.LiquidBar;
import com.iqoogt.app.ui.NoticeDialog;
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
    private LiquidBar liquidBar;
    private GlassBg glassBg;
    private final int[] tabIcons = {R.drawable.ic_tab_home, R.drawable.ic_tab_power,
            R.drawable.ic_tab_params, R.drawable.ic_tab_manage, R.drawable.ic_tab_settings};
    private final String[] tabNames = {"首页", "功率", "参数", "管理", "设置"};
    private int statusInset = 0, navInset = 0;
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
        applyImmersive();

        setContentView(buildGate());
    }

    /**
     * 沉浸状态栏：内容铺到状态栏和手势条下面，图标保持深色（浅色界面）。
     * 页面自己在顶部和底部留出安全距离，不会被系统条盖住。
     */
    private void applyImmersive() {
        try {
            getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
            getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            getWindow().getDecorView().setSystemUiVisibility(flags);
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                getWindow().setNavigationBarContrastEnforced(false);
                getWindow().setStatusBarContrastEnforced(false);
            }
        } catch (Throwable ignored) { }
        statusInset = sysInset("status_bar_height");
        navInset = sysInset("navigation_bar_height");
    }

    private int sysInset(String name) {
        try {
            int id = getResources().getIdentifier(name, "dimen", "android");
            return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
        } catch (Throwable ignored) { return 0; }
    }

    @Override protected void onStart() {
        super.onStart();
        /* 从后台回前台也算一次「开屏」，同样走 20 秒节流 */
        if (gatePassed) { maybeShowNotice(); }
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
        applyInsetsToPages();
        select(0);
        h.removeCallbacks(tick);
        h.postDelayed(tick, 120);
        ensureAssets();
        maybeShowNotice();
        maybeCheckAppUpdate();
    }

    /**
     * v4.7.0：开屏提示整个模块是干什么的（v4.9.0 从档位说明改成模块说明）。
     * 用户明确要求不允许永久关闭、每次开屏都弹一次，所以这里没有由开关，
     * 也不存任何偏好；只有 20 秒节流，避免从微信切回来也弹一次烦人。
     */
    private static long lastNoticeAt = 0;

    private void maybeShowNotice() {
        if (!gatePassed) { return; }
        long now = System.currentTimeMillis();
        if (now - lastNoticeAt < 20000L) { return; }
        lastNoticeAt = now;
        h.postDelayed(new Runnable() {
            @Override public void run() {
                try { NoticeDialog.show(MainActivity.this); } catch (Throwable ignored) { }
            }
        }, 420);
    }

    /**
     * v4.10.0：App 自查更新。
     *
     * 只认 update.json 的 apkVersionCode —— 模块的 version 字段不看，
     * 所以模块升了 App 没升时这里不会误报；反过来模块 WebUI 也不再放 App 下载入口。
     *
     * 每次冷启动查一次；同一个新版本 12 小时内只自动弹一次，免得一天开十次 app 弹十次。
     * 手动进「检查更新」随时能查到。
     */
    private static long lastUpdAt = 0;
    private static String lastUpdVer = "";
    private boolean updDialogShown = false;

    private void maybeCheckAppUpdate() {
        if (!gatePassed || updDialogShown) { return; }
        new Thread(new Runnable() {
            @Override public void run() {
                UpdateChecker.check(new UpdateChecker.Cb() {
                    @Override public void onResult(final UpdateChecker.Info it) {
                        if (it == null || !it.hasUpdate() || updDialogShown) { return; }
                        String ver = it.latest.length() > 0 ? it.latest : String.valueOf(it.latestCode);
                        if (ver.equals(lastUpdVer) && System.currentTimeMillis() - lastUpdAt < 12L * 3600 * 1000) {
                            return;
                        }
                        lastUpdVer = ver;
                        lastUpdAt = System.currentTimeMillis();
                        updDialogShown = true;
                        waitNoticeThenShow(it, 0);
                    }
                });
            }
        }, "upd-auto").start();
    }

    /** 开屏的模块说明还挂着就先等它，别两个窗叠一起（最多等 10 秒） */
    private void waitNoticeThenShow(final UpdateChecker.Info it, final int tries) {
        if (isFinishing()) { return; }
        if (NoticeDialog.isShowing() && tries < 12) {
            h.postDelayed(new Runnable() {
                @Override public void run() { waitNoticeThenShow(it, tries + 1); }
            }, 800);
            return;
        }
        try { Panels.openUpdate(MainActivity.this, it); } catch (Throwable ignored) { }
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
        glassBg = new GlassBg(this);
        shell.addView(glassBg, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout root = Ui.vbox(this);
        shell.addView(root, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        /* 顶部 */
        LinearLayout head = Ui.hbox(this);
        head.setPadding(Theme.dp(this, Theme.PAD_PAGE),
                statusInset + Theme.dp(this, 12),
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

        /* 内容区：页面 + 悬浮底栏叠在一起；左右滑动切换页面 */
        SwipeFrame content = new SwipeFrame(this);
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

        /* 悬浮底部导航：可拖动的液态玻璃 */
        liquidBar = new LiquidBar(this);
        liquidBar.setHost(new LiquidBar.Host() {
            @Override public void drawBackdrop(Canvas c) {
                if (liquidBar == null) return;
                /* 画布原点 = 底栏左上角。各自按「自己在窗口里的位置 - 底栏位置」平移，
                 * 否则 View.draw() 用的是相对自身左上角的坐标，采样会整体错位。 */
                int[] bp = new int[2];
                liquidBar.getLocationInWindow(bp);
                if (glassBg != null) {
                    int[] gp = new int[2];
                    glassBg.getLocationInWindow(gp);
                    c.save();
                    c.translate(gp[0] - bp[0], gp[1] - bp[1]);
                    try { glassBg.draw(c); } catch (Throwable ignored) { }
                    c.restore();
                }
                if (host != null) {
                    int[] hp = new int[2];
                    host.getLocationInWindow(hp);
                    c.save();
                    c.translate(hp[0] - bp[0], hp[1] - bp[1]);
                    try { host.draw(c); } catch (Throwable ignored) { }
                    c.restore();
                }
            }
            @Override public int tabCount() { return 5; }
            @Override public String label(int i) { return tabNames[i]; }
            @Override public android.graphics.drawable.Drawable icon(int i) {
                return getResources().getDrawable(tabIcons[i]);
            }
            @Override public int current() { return cur; }
            @Override public void onSelect(int i) { select(i); }
        });

        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(this, 64));
        tlp.gravity = Gravity.BOTTOM;
        tlp.leftMargin = Theme.dp(this, 12);
        tlp.rightMargin = Theme.dp(this, 12);
        tlp.bottomMargin = Theme.dp(this, 12) + navInset;
        content.addView(liquidBar, tlp);

        /* 页面滚动时告诉底栏：背后的内容变了，折射要重算 */
        for (int i = 0; i < pages.length; i++) {
            final View pg = pages[i];
            if (pg instanceof android.widget.ScrollView) {
                ((android.widget.ScrollView) pg).setOnScrollChangeListener(
                        new View.OnScrollChangeListener() {
                            @Override public void onScrollChange(View v, int x, int y, int ox, int oy) {
                                if (liquidBar != null) liquidBar.markBackdropChanged();
                            }
                        });
            }
        }

        /* 内容区左右滑动切换页面 */
        attachSwipe(content);

        paintTabs();
        return shell;
    }

    /* ============ 左右滑动切页 ============ */

    private void attachSwipe(View v) { /* 逻辑在 SwipeFrame 里，onSwipe 回调到这里 */ }

    private void onSwipe(int dir) {
        int to = cur + dir;
        if (to < 0 || to > 4) return;
        select(to);
    }

    /** 内容区：只在"横向位移明显大于纵向"时拦截，子页的上下滚动不受影响 */
    private final class SwipeFrame extends FrameLayout {
        private float downX, downY;
        private boolean dragging;

        SwipeFrame(android.content.Context c) { super(c); }

        @Override
        public boolean onInterceptTouchEvent(android.view.MotionEvent e) {
            int act = e.getActionMasked();
            if (act == android.view.MotionEvent.ACTION_DOWN) {
                downX = e.getX();
                downY = e.getY();
                dragging = false;
            } else if (act == android.view.MotionEvent.ACTION_MOVE) {
                /* 手指在底栏上：那是底栏自己的拖动手势，别抢 */
                if (liquidBar != null && e.getY() >= liquidBar.getTop()) return false;
                if (!dragging) {
                    float dx = e.getX() - downX, dy = e.getY() - downY;
                    int slop = android.view.ViewConfiguration.get(this.getContext())
                            .getScaledTouchSlop();
                    if (Math.abs(dx) > slop * 2 && Math.abs(dx) > Math.abs(dy) * 1.6f) {
                        dragging = true;
                        return true;
                    }
                }
            }
            return super.onInterceptTouchEvent(e);
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent e) {
            int act = e.getActionMasked();
            if (act == android.view.MotionEvent.ACTION_UP) {
                if (dragging) {
                    dragging = false;
                    float dx = e.getX() - downX;
                    int slop = android.view.ViewConfiguration.get(this.getContext())
                            .getScaledTouchSlop();
                    if (Math.abs(dx) > Theme.dp(this.getContext(), 56)) {
                        onSwipe(dx < 0 ? 1 : -1);
                    }
                    return true;
                }
            } else if (act == android.view.MotionEvent.ACTION_CANCEL) {
                dragging = false;
            }
            return super.onTouchEvent(e);
        }
    }

    /** 沉浸后页面底部要让出手势条那一条 */
    private void applyInsetsToPages() {
        for (int i = 0; i < pages.length; i++) {
            View pg = pages[i];
            if (pg == null) continue;
            View target = pg;
            if (pg instanceof android.widget.ScrollView && ((android.widget.ScrollView) pg).getChildCount() > 0) {
                target = ((android.widget.ScrollView) pg).getChildAt(0);
            }
            /* 底部留出底栏高度 + 间距，最后一个控件不会被底栏压住 */
            target.setPadding(target.getPaddingLeft(), target.getPaddingTop(),
                    target.getPaddingRight(), Theme.dp(this, 92) + navInset);
        }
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
        if (liquidBar != null) liquidBar.setCurrent(cur, true);
        for (int i = 0; i < 5; i++) {
            if (tabs[i] == null) continue;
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
            if (liquidBar != null) liquidBar.pokeLens();   // 背景光团在动，折射要跟上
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
                JSONObject merged = mergeSnap(last, o);
                last = merged;
                Panels.keep(merged);
                bindAll(merged);
                sidePoll();
            }
        });
    }

    /**
     * 快照合并（与 WebUI mergeSnap 同一口径）：snap 只带读数字段，
     * 直接替换缓存会把 cusPwr / maxFcc / fcccCfg 等配置字段抹掉，
     * 二级面板于是回退默认值（表现为“保存后数值变成别的”）。
     * 快照对象（snap:1）在旧基底上覆盖读数；全量 status 直接作为新基底。
     */
    private static JSONObject mergeSnap(JSONObject base, JSONObject snap) {
        if (snap == null) return base;
        if (base == null || snap.optInt("snap", 0) != 1) return snap;
        try {
            JSONObject out = new JSONObject();
            java.util.Iterator<String> bit = base.keys();
            while (bit.hasNext()) {
                String bk = bit.next();
                out.put(bk, base.get(bk));
            }
            java.util.Iterator<String> it = snap.keys();
            while (it.hasNext()) {
                String k = it.next();
                out.put(k, snap.get(k));
            }
            return out;
        } catch (Throwable t) {
            return snap;
        }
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
