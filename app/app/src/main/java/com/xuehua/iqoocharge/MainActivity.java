package com.xuehua.iqoocharge;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/** 原生主界面：四页底部导航、Root 入口、背景、主题与启动赞赏码。 */
public final class MainActivity extends Activity {
    static final int PAGE_HOME = 0;
    static final int PAGE_POWER = 1;
    static final int PAGE_TIMER = 2;
    static final int PAGE_SETTINGS = 3;

    private static final String PREF = "iqoo_app";
    private static final String PREF_REWARD_NEVER = "reward_never";
    private static final String PREF_THEME = "theme";
    private static final int REQ_BG = 1001;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final View[] pages = new View[4];
    private final LinearLayout[] navItems = new LinearLayout[4];
    private final TextView[] navLabels = new TextView[4];

    private HomePage homePage;
    private PowerPage powerPage;
    private TimerPage timerPage;
    private SettingsPage settingsPage;
    private LinearLayout rootBadge;
    private TextView rootBadgeText;
    private View rootBadgeDot;
    private TextView bgmButton;
    private FrameLayout pageHost;
    private ImageView backgroundView;
    private BgmManager bgm;

    private int currentPage = -1;
    private boolean rootGranted;
    private int rootState;
    private boolean pollBusy;
    private boolean hasFull;
    private JSONObject lastStatus = new JSONObject();
    private final Runnable pollTick = new Runnable() {
        @Override
        public void run() {
            refreshNow();
            handler.postDelayed(this, 1500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SharedPreferences sp = getSharedPreferences(PREF, MODE_PRIVATE);
        boolean dark = !"light".equals(sp.getString(PREF_THEME, "dark"));
        Ui.applyTheme(dark);
        bgm = new BgmManager(this);
        buildUi();
        switchPage(PAGE_HOME);
        checkRoot();
        bgm.start();
        applyInsets();
        handler.postDelayed(() -> {
            if (!isFinishing()) RewardDialog.show(this, false);
        }, 1600);
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);

        backgroundView = new ImageView(this);
        backgroundView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        loadBackground();
        root.addView(backgroundView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        View shade = new View(this);
        GradientDrawable shadeBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Ui.dark ? 0x99050A1A : 0xCCEEF2FA, Ui.dark ? 0x85050A1A : 0xBEEFF3FB,
                        Ui.dark ? 0xBD040814 : 0xE8EEF8});
        shade.setBackground(shadeBg);
        root.addView(shade, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout content = Ui.col(this);
        root.addView(content, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        LinearLayout header = Ui.row(this);
        int statusTop = statusBarHeight() + Ui.dp(this, 10);
        header.setPadding(Ui.dp(this, 16), statusTop, Ui.dp(this, 14), Ui.dp(this, 8));
        LinearLayout brand = Ui.row(this);
        ImageView logo = Ui.icon(this, R.drawable.ic_bolt, 30, Ui.GOLD);
        brand.addView(logo, new LinearLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34)));
        LinearLayout brandText = Ui.col(this);
        brandText.setPadding(Ui.dp(this, 11), 0, 0, 0);
        brandText.addView(Ui.tv(this, "viq充电控制", 16.5f, Ui.TEXT, true));
        brand.addView(brandText);
        header.addView(brand, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));

        bgmButton = Ui.tv(this, "♪", 18, bgm.isOn() ? Ui.GOLD : Ui.DIM, true);
        bgmButton.setGravity(Gravity.CENTER);
        bgmButton.setClickable(true);
        bgmButton.setFocusable(true);
        bgmButton.setBackground(Ui.stroke(0x14141F42, 12, 0x21FFF6DC, 1, this));
        LinearLayout.LayoutParams bgmLp = new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36));
        bgmLp.rightMargin = Ui.dp(this, 7);
        bgmButton.setOnClickListener(v -> {
            bgm.toggle();
            bgmButton.setTextColor(bgm.isOn() ? Ui.GOLD : Ui.DIM);
        });
        header.addView(bgmButton, bgmLp);

        rootBadge = Ui.row(this);
        rootBadge.setPadding(Ui.dp(this, 9), Ui.dp(this, 5), Ui.dp(this, 9), Ui.dp(this, 5));
        rootBadge.setClickable(true);
        rootBadge.setFocusable(true);
        rootBadgeDot = new View(this);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(Ui.dp(this, 7), Ui.dp(this, 7));
        rootBadge.addView(rootBadgeDot, dlp);
        rootBadgeText = Ui.tv(this, "Root 检测中", 10.5f, Ui.GOLD, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = Ui.dp(this, 5);
        rootBadge.addView(rootBadgeText, tlp);
        rootBadge.setOnClickListener(v -> {
            toast("点击重新检测 Root 权限");
            checkRoot();
        });
        header.addView(rootBadge);
        content.addView(header);

        pageHost = new FrameLayout(this);
        homePage = new HomePage(this);
        powerPage = new PowerPage(this);
        timerPage = new TimerPage(this);
        settingsPage = new SettingsPage(this);
        pages[PAGE_HOME] = homePage;
        pages[PAGE_POWER] = powerPage;
        pages[PAGE_TIMER] = timerPage;
        pages[PAGE_SETTINGS] = settingsPage;
        for (View p : pages) {
            p.setVisibility(View.GONE);
            pageHost.addView(p, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }
        content.addView(pageHost, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout nav = Ui.row(this);
        nav.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        nav.setBackground(Ui.stroke(Ui.dark ? 0xD90A1026 : 0xE6FFFFFF, 24, Ui.cardStroke(), 1, this));
        FrameLayout.LayoutParams navLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        navLp.gravity = Gravity.BOTTOM;
        navLp.setMargins(Ui.dp(this, 12), 0, Ui.dp(this, 12), navBarHeight() + Ui.dp(this, 12));
        String[] labels = {"首页", "功率", "定时", "设置"};
        int[] icons = {R.drawable.ic_home, R.drawable.ic_bolt, R.drawable.ic_timer, R.drawable.ic_gear};
        for (int i = 0; i < 4; i++) {
            final int index = i;
            LinearLayout item = Ui.col(this);
            item.setGravity(Gravity.CENTER);
            item.setPadding(0, Ui.dp(this, 7), 0, Ui.dp(this, 7));
            item.setClickable(true);
            item.setFocusable(true);
            ImageView ic = Ui.icon(this, icons[i], 20, Ui.DIM);
            TextView lb = Ui.tv(this, labels[i], 12, Ui.DIM, false);
            lb.setGravity(Gravity.CENTER);
            item.addView(ic);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            ilp.topMargin = Ui.dp(this, 3);
            item.addView(lb, ilp);
            item.setOnClickListener(v -> switchPage(index));
            navItems[i] = item;
            navLabels[i] = lb;
            nav.addView(item, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        }
        root.addView(nav, navLp);
        setContentView(root);
    }

    private int statusBarHeight() {
        int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
        if (resId > 0) return getResources().getDimensionPixelSize(resId);
        return Ui.dp(this, 24);
    }

    private int navBarHeight() {
        int resId = getResources().getIdentifier("navigation_bar_height", "dimen", "android");
        if (resId > 0) return getResources().getDimensionPixelSize(resId);
        return 0;
    }

    private void applyInsets() {
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        View decor = getWindow().getDecorView();
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        if (!Ui.dark) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        decor.setSystemUiVisibility(flags);
    }

    private void loadBackground() {
        File custom = new File(getFilesDir(), "custom_bg.webp");
        if (custom.exists() && custom.length() > 0) {
            Bitmap bmp = BitmapFactory.decodeFile(custom.getAbsolutePath());
            if (bmp != null) {
                backgroundView.setImageBitmap(bmp);
                return;
            }
        }
        backgroundView.setImageResource(R.drawable.iqoo_wallpaper);
    }

    void pickBackground() {
        Intent intent = new Intent(Intent.ACTION_PICK,
                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI);
        try {
            startActivityForResult(intent, REQ_BG);
        } catch (Exception e) {
            toast("无法打开相册");
        }
    }

    void resetBackground() {
        File custom = new File(getFilesDir(), "custom_bg.webp");
        if (custom.exists()) custom.delete();
        loadBackground();
        toast("已恢复默认背景");
    }

    boolean isDark() {
        return Ui.dark;
    }

    void setDark(boolean dark) {
        getSharedPreferences(PREF, MODE_PRIVATE).edit()
                .putString(PREF_THEME, dark ? "dark" : "light").apply();
        recreate();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_BG || resultCode != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try (InputStream in = getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(new File(getFilesDir(), "custom_bg.webp"))) {
            if (in == null) throw new Exception("无法读取图片");
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
            loadBackground();
            toast("自定义背景已设置");
        } catch (Exception e) {
            toast("背景设置失败：" + e.getMessage());
        }
    }

    void switchPage(int page) {
        if (page < 0 || page > 3 || page == currentPage) return;
        if (currentPage >= 0) {
            View old = pages[currentPage];
            old.setVisibility(View.GONE);
            if (old == homePage) homePage.onHidden();
            else if (old == powerPage) powerPage.onHidden();
            else if (old == timerPage) timerPage.onHidden();
        }
        currentPage = page;
        pages[page].setVisibility(View.VISIBLE);
        if (page == PAGE_HOME) homePage.onShown();
        else if (page == PAGE_POWER) powerPage.onShown();
        else if (page == PAGE_TIMER) timerPage.onShown();
        if (lastStatus != null && lastStatus.length() > 0) applyStatus(lastStatus);
        for (int i = 0; i < 4; i++) {
            boolean on = i == page;
            navLabels[i].setTextColor(on ? Ui.GOLD : Ui.DIM);
            navItems[i].setBackground(on ? Ui.bg(0x14FFFFFF, 12, this) : null);
        }
    }

    void checkRoot() {
        rootState = 0;
        paintRoot();
        RootShell.recheckRoot(this, (state, message) -> runOnUiThread(() -> {
            rootState = state;
            rootGranted = state == RootShell.STATE_GRANTED;
            paintRoot();
            settingsPage.setRootState(state, message);
            if (rootGranted) refreshNow();
        }));
    }

    private void paintRoot() {
        if (rootBadge == null) return;
        if (rootState == RootShell.STATE_GRANTED) {
            rootBadgeText.setText("Root 已授权");
            rootBadgeText.setTextColor(Ui.GREEN);
            rootBadgeDot.setBackground(Ui.bg(Ui.GREEN, 3, this));
            rootBadge.setBackground(Ui.stroke(0x221B3A30, 12, 0x557FBF9A, 1, this));
        } else if (rootState == RootShell.STATE_DENIED) {
            rootBadgeText.setText("Root 未授权");
            rootBadgeText.setTextColor(Ui.RED);
            rootBadgeDot.setBackground(Ui.bg(Ui.RED, 3, this));
            rootBadge.setBackground(Ui.stroke(0x223B1E27, 12, 0x55CF7F8C, 1, this));
        } else {
            rootBadgeText.setText("Root 检测中");
            rootBadgeText.setTextColor(Ui.GOLD);
            rootBadgeDot.setBackground(Ui.bg(Ui.GOLD, 3, this));
            rootBadge.setBackground(Ui.stroke(0x22D8B46A, 12, 0x44D8B46A, 1, this));
        }
    }

    boolean isRootGranted() {
        return rootGranted;
    }

    JSONObject getStatus() {
        return lastStatus == null ? new JSONObject() : lastStatus;
    }

    void refreshNow() {
        if (pollBusy || !rootGranted) return;
        pollBusy = true;
        final String act = hasFull ? "snap" : "status";
        Api.call(this, "act=" + act, o -> {
            pollBusy = false;
            if (o == null || o.optInt("ok", 0) != 1) {
                hasFull = false;
                String msg = Ui.clean(o == null ? "" : o.optString("msg", ""));
                if (msg.contains("Root") || msg.contains("root")) {
                    rootGranted = false;
                    rootState = RootShell.STATE_DENIED;
                    paintRoot();
                }
                return;
            }
            JSONObject st;
            if ("snap".equals(act) && o.optInt("snap", 0) == 1) {
                st = Api.merge(lastStatus, o);
            } else {
                st = Api.status(o);
            }
            if (st == null || st.optInt("ok", 0) != 1) return;
            lastStatus = st;
            hasFull = true;
            applyStatus(st);
        });
    }

    private void applyStatus(JSONObject o) {
        if (isFinishing() || o == null) return;
        switch (currentPage) {
            case PAGE_HOME:
                homePage.onStatus(o);
                break;
            case PAGE_POWER:
                powerPage.onStatus(o);
                break;
            case PAGE_SETTINGS:
                settingsPage.onStatus(o);
                break;
            default:
                break;
        }
    }

    void action(String query, String okMessage) {
        action(query, okMessage, null);
    }

    void action(String query, String okMessage, Runnable after) {
        Api.call(this, query, o -> {
            boolean ok = o != null && o.optInt("ok", 0) == 1;
            String msg = Ui.clean(o == null ? "" : o.optString("msg", ""));
            if (ok) {
                toast(msg.length() > 0 ? msg : okMessage);
                JSONObject data = o == null ? null : o.optJSONObject("data");
                if (data != null) {
                    lastStatus = Api.merge(lastStatus, data);
                    hasFull = true;
                    applyStatus(lastStatus);
                } else {
                    refreshNow();
                }
                if (after != null) after.run();
            } else {
                toast(msg.length() > 0 ? msg : "操作失败");
            }
        });
    }

    void toast(String message) {
        String m = Ui.clean(message);
        if (TextUtils.isEmpty(m)) return;
        Toast.makeText(this, m, Toast.LENGTH_SHORT).show();
    }

    void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            toast("没有可用的浏览器");
        }
    }

    void showLogDialog() {
        Api.call(this, "act=log&n=200", o -> {
            String body = o == null ? "" : Ui.clean(o.optString("data", ""));
            if (body.trim().length() == 0) body = "暂无日志";
            TextView tv = Ui.mono(this, body, 10.5f, Ui.MUTED);
            tv.setTextIsSelectable(true);
            tv.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 12));
            ScrollView sc = new ScrollView(this);
            sc.addView(tv, new ScrollView.LayoutParams(
                    ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
            SheetDialog d = SheetDialog.create(this, "运行日志", "最近 200 行");
            d.addBody(sc);
            d.ghostButton("清空", () -> action("act=logclear", "日志已清空"));
            d.primaryButton("关闭", null);
            d.show();
        });
    }

    void showTempDialog() {
        settingsPage.showTempDialog();
    }

    void showRewardDialog(boolean force) {
        RewardDialog.show(this, force);
    }

    void showAdvancedDialog() {
        settingsPage.showAdvancedDialog();
    }

    void showFcccDialog() {
        settingsPage.showFcccDialog();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (bgm != null) bgm.resume();
        handler.removeCallbacks(pollTick);
        handler.postDelayed(pollTick, 300);
    }

    @Override
    protected void onPause() {
        if (bgm != null) bgm.pause();
        handler.removeCallbacks(pollTick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (bgm != null) bgm.release();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (currentPage != PAGE_HOME) {
            switchPage(PAGE_HOME);
            return;
        }
        super.onBackPressed();
    }
}
