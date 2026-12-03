package com.iqoogt.app.ui;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * 底部弹出面板，对应 WebUI 的 sheet：半透明遮罩 + 白底圆角面板 + 标题行 + 内容 + 底部按钮。
 * 简单栈式管理，返回键优先关面板。
 */
public final class Sheet {

    private static final List<Sheet> STACK = new ArrayList<>();

    private final Activity act;
    private final FrameLayout root;
    private final LinearLayout panel;
    private final ScrollView scroll;

    private Sheet(Activity a, FrameLayout root, LinearLayout panel, ScrollView scroll) {
        this.act = a;
        this.root = root;
        this.panel = panel;
        this.scroll = scroll;
    }

    public static boolean closeTop() {
        if (STACK.isEmpty()) return false;
        Sheet s = STACK.remove(STACK.size() - 1);
        s.dismiss();
        return true;
    }

    public static boolean anyOpen() {
        return !STACK.isEmpty();
    }

    public static void closeAll() {
        while (!STACK.isEmpty()) {
            STACK.remove(STACK.size() - 1).dismiss();
        }
    }

    /** 当前面板里的内容容器（往里加控件） */
    public LinearLayout content() {
        LinearLayout box = Ui.vbox(act);
        int pad = Theme.dp(act, Theme.PAD_CARD);
        box.setPadding(pad, 0, pad, Theme.dp(act, 8));
        scroll.addView(box, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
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
     * @param fill 可选：直接塞一个已经建好的内容 View（例如曲线面板）
     */
    public static Sheet show(Activity a, final Opt opt, View fill) {
        ViewGroup host = a.findViewById(android.R.id.content);
        if (host == null) return null;

        final FrameLayout root = new FrameLayout(a);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.setBackgroundColor(0x660B1226);
        root.setClickable(true);
        root.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeTop(); }
        });

        LinearLayout panel = Ui.vbox(a);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Theme.CARD);
        float r = Theme.dp(a, 22);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        panel.setBackground(bg);
        panel.setClickable(true);

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.gravity = Gravity.BOTTOM;
        panel.setLayoutParams(plp);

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
        TextView t = Ui.tvb(a, opt.title, 17f, Theme.FG);
        titleBox.addView(t);
        if (opt.sub != null && opt.sub.length() > 0) {
            TextView s = Ui.tv(a, opt.sub, Theme.FS_TINY, Theme.FG3);
            s.setPadding(0, Theme.dp(a, 3), 0, 0);
            titleBox.addView(s);
        }
        head.addView(titleBox, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = Ui.tv(a, "×", 20f, Theme.FG3);
        close.setGravity(Gravity.CENTER);
        close.setPadding(Theme.dp(a, 10), Theme.dp(a, 2), Theme.dp(a, 4), Theme.dp(a, 6));
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { closeTop(); }
        });
        head.addView(close);
        panel.addView(head);

        ScrollView scroll = new ScrollView(a);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        panel.addView(scroll, slp);

        final Sheet sh = new Sheet(a, root, panel, scroll);

        if (fill != null) {
            LinearLayout wrap = Ui.vbox(a);
            int pad = Theme.dp(a, Theme.PAD_CARD);
            wrap.setPadding(pad, 0, pad, 0);
            wrap.addView(fill, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            scroll.addView(wrap, new ScrollView.LayoutParams(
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
                final TextView rr = Ui.btnPrimary(a, opt.footRight);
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

        host.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        /* 面板最大高度 88%，内容多了内部滚动 */
        int maxH = (int) (a.getResources().getDisplayMetrics().heightPixels * 0.88f);
        panel.measure(View.MeasureSpec.makeMeasureSpec(
                        a.getResources().getDisplayMetrics().widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST));

        panel.setTranslationY(panel.getMeasuredHeight() + Theme.dp(a, 20));
        panel.animate().translationY(0).setDuration(220)
                .setInterpolator(new DecelerateInterpolator()).start();
        root.setAlpha(0f);
        root.animate().alpha(1f).setDuration(180).start();

        STACK.add(sh);
        if (opt.onMount != null) opt.onMount.run();
        return sh;
    }

    private void dismiss() {
        final View rootV = root;
        final LinearLayout panelV = panel;
        panelV.animate().translationY(panelV.getHeight() + Theme.dp(act, 20)).setDuration(180)
                .setInterpolator(new DecelerateInterpolator()).start();
        rootV.animate().alpha(0f).setDuration(170).withEndAction(new Runnable() {
            @Override public void run() {
                ViewGroup host = act.findViewById(android.R.id.content);
                if (host != null) host.removeView(rootV);
            }
        }).start();
    }

    public Activity activity() { return act; }
}
