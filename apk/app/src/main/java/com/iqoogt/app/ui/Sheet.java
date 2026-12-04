package com.iqoogt.app.ui;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;

/**
 * 底部抽屉面板。
 *
 * ★ 1.3.0 重构：改用 PopupWindow 承载。
 *   旧实现把遮罩 addView 到 android.R.id.content 再手写 measure + translationY 动画，
 *   在部分机型上动画不执行（窗口不可见时 ViewPropertyAnimator 会被丢弃），
 *   结果就是「点了没反应」——面板其实在，但整体 alpha=0 看不见。
 *   现在：PopupWindow 直接挂到 DecorView 上，入场动画只做 24dp 的轻微位移，
 *   即使动画完全不跑，面板也照样在屏幕底部可见、可点。
 */
public final class Sheet {

    private static final ArrayList<Sheet> STACK = new ArrayList<Sheet>();

    private final Activity act;
    private final PopupWindow pw;
    private final LinearLayout panel;
    private final LinearLayout box;

    private Sheet(Activity a, PopupWindow w, LinearLayout panel, LinearLayout box) {
        this.act = a;
        this.pw = w;
        this.panel = panel;
        this.box = box;
    }

    /** 面板里可继续追加内容的容器 */
    public LinearLayout content() { return box; }

    public Activity activity() { return act; }

    public static boolean closeTop() {
        if (STACK.isEmpty()) return false;
        Sheet s = STACK.remove(STACK.size() - 1);
        s.close();
        return true;
    }

    public static boolean anyOpen() { return !STACK.isEmpty(); }

    public static void closeAll() {
        while (!STACK.isEmpty()) {
            Sheet s = STACK.remove(STACK.size() - 1);
            s.close();
        }
    }

    private void close() {
        try {
            if (pw != null && pw.isShowing()) pw.dismiss();
        } catch (Throwable ignored) { }
    }

    public static class Opt {
        public String title = "";
        public String sub = null;
        public String footLeft = null;
        public String footRight = "完成";
        public View.OnClickListener onFootLeft;
        public View.OnClickListener onFootRight;
        public boolean dismissOnFootRight = true;
        public Runnable onMount;
    }

    public static Sheet show(Activity a, Opt opt) {
        return show(a, opt, null);
    }

    /**
     * @param fill 可选：已经建好的内容 View，直接塞进面板的滚动区
     */
    public static Sheet show(Activity a, final Opt opt, View fill) {
        if (a == null || a.isFinishing()) return null;

        final LinearLayout box = Ui.vbox(a);

        /* ---------- 面板容器 ---------- */
        /* 面板本体也是一块玻璃：更厚一点（body 更实），顶部镜面高光随倾角滑 */
        final GlassCard panel = new GlassCard(a, LinearLayout.VERTICAL);
        panel.body(Theme.alpha(0xFFFFFF, 0.80f)).specular(1.2f).shadow(1.4f).radiusDp(22);
        panel.setClickable(true);

        /* 抓手 */
        View grip = new View(a);
        GradientDrawable gb = new GradientDrawable();
        gb.setColor(Theme.LINE);
        gb.setCornerRadius(Theme.dp(a, 2));
        grip.setBackground(gb);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                Theme.dp(a, 38), Theme.dp(a, 4));
        glp.gravity = Gravity.CENTER_HORIZONTAL;
        glp.topMargin = Theme.dp(a, 9);
        panel.addView(grip, glp);

        /* 标题行 */
        LinearLayout head = Ui.hbox(a);
        int hp = Theme.dp(a, Theme.PAD_CARD);
        head.setPadding(hp, Theme.dp(a, 10), hp, Theme.dp(a, 6));
        LinearLayout titleBox = Ui.vbox(a);
        titleBox.addView(Ui.tvb(a, opt.title, 17f, Theme.FG));
        if (opt.sub != null && opt.sub.length() > 0) {
            TextView s = Ui.tv(a, opt.sub, Theme.FS_TINY, Theme.FG3);
            s.setPadding(0, Theme.dp(a, 3), 0, 0);
            titleBox.addView(s);
        }
        head.addView(titleBox, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = Ui.tv(a, "×", 20f, Theme.FG3);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setPadding(Theme.dp(a, 12), Theme.dp(a, 2), Theme.dp(a, 4), Theme.dp(a, 6));
        closeBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeTop(); }
        });
        head.addView(closeBtn);
        panel.addView(head);

        /* 滚动区 */
        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(false);
        /* 高度先按内容撑开；超过屏幕 86% 时再由 preDraw 压回并让内部滚动 */
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        panel.addView(scroll, slp);

        LinearLayout wrap = Ui.vbox(a);
        int pad = Theme.dp(a, Theme.PAD_CARD);
        wrap.setPadding(pad, 0, pad, pad);
        scroll.addView(wrap, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        wrap.addView(box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (fill != null) {
            /* 兼容调用方传进来的 ScrollView：面板本身已经能滚动，
               再套一层 ScrollView 会让内容高度测量成 0（就是「面板空白、打不开」的原因） */
            View real = fill;
            if (fill instanceof ScrollView && ((ScrollView) fill).getChildCount() == 1) {
                View inner = ((ScrollView) fill).getChildAt(0);
                ((ScrollView) fill).removeAllViews();
                real = inner;
            }
            box.addView(real, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        /* 底部按钮 */
        if (opt.footLeft != null || opt.footRight != null) {
            LinearLayout foot = Ui.hbox(a);
            foot.setPadding(hp, Theme.dp(a, 10), hp, Theme.dp(a, 14));
            if (opt.footLeft != null) {
                TextView l = Ui.btnGhost(a, opt.footLeft);
                l.setOnClickListener(opt.onFootLeft != null ? opt.onFootLeft
                        : new View.OnClickListener() {
                    @Override public void onClick(View v) { closeTop(); }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp.rightMargin = Theme.dp(a, 10);
                foot.addView(l, lp);
            }
            if (opt.footRight != null) {
                TextView rr = Ui.btnPrimary(a, opt.footRight);
                rr.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (opt.onFootRight != null) opt.onFootRight.onClick(v);
                        if (opt.dismissOnFootRight) closeTop();
                    }
                });
                foot.addView(rr, new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, opt.footLeft != null ? 1f : 2f));
            }
            panel.addView(foot);
        }

        /* ---------- 遮罩 + PopupWindow ---------- */
        final FrameLayout mask = new FrameLayout(a);
        mask.setBackgroundColor(0x660B1226);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.gravity = Gravity.BOTTOM;
        mask.addView(panel, plp);
        mask.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeTop(); }
        });

        final PopupWindow pw = new PopupWindow(mask,
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, true);
        pw.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        pw.setOutsideTouchable(false);
        pw.setFocusable(true);

        final Sheet sh = new Sheet(a, pw, panel, box);
        pw.setOnDismissListener(new PopupWindow.OnDismissListener() {
            @Override public void onDismiss() { STACK.remove(sh); }
        });

        try {
            pw.showAtLocation(a.getWindow().getDecorView(), Gravity.BOTTOM, 0, 0);
        } catch (Throwable t) {
            try {
                android.widget.Toast.makeText(a, "面板打开失败：" + t,
                        android.widget.Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) { }
            return null;
        }

        /* 面板最高 86%，内容多了内部滚动 */
        panel.getViewTreeObserver().addOnPreDrawListener(
                new ViewTreeObserver.OnPreDrawListener() {
                    @Override public boolean onPreDraw() {
                        try {
                            panel.getViewTreeObserver().removeOnPreDrawListener(this);
                        } catch (Throwable ignored) { }
                        int maxH = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.86f);
                        if (panel.getHeight() > maxH) {
                            int others = panel.getHeight() - scroll.getHeight();
                            int h = maxH - others;
                            if (h < Theme.dp(a, 120)) h = Theme.dp(a, 120);
                            scroll.getLayoutParams().height = h;
                            scroll.requestLayout();
                        }
                        return true;
                    }
                });

        /* 入场：只做 22dp 的位移，动画不跑也看得见 */
        panel.setTranslationY(Theme.dp(a, 22));
        panel.setAlpha(0.9f);
        panel.animate().translationY(0f).alpha(1f).setDuration(150).start();

        /* 面板内容是后建的，这里补挂一次触感与按压动效 */
        try { Fx.bindTree(panel); } catch (Throwable ignored) { }

        STACK.add(sh);
        try { Haptics.tick(panel); } catch (Throwable ignored) { }
        if (opt.onMount != null) {
            try { opt.onMount.run(); } catch (Throwable ignored) { }
        }
        return sh;
    }
}
