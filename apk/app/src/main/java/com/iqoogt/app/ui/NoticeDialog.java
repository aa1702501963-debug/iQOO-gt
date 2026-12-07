package com.iqoogt.app.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * 开屏提示：整个模块是干什么的。
 *
 * 只在每次冷启动（MainActivity 第一次进主界面）弹一次，没有「不再提示」，
 * 也不写任何开关到 SharedPreferences —— 用户明确要求每次开屏都要看到。
 */
public final class NoticeDialog {

    private NoticeDialog() { }

    /** 当前是否有开屏提示挂着（App 更新弹窗要等它关掉，免得两窗叠一起） */
    private static java.lang.ref.WeakReference<View> cur =
            new java.lang.ref.WeakReference<View>(null);

    public static boolean isShowing() {
        View v = cur.get();
        return v != null && v.getParent() != null;
    }

    public static void show(final Activity a) {
        if (a == null || a.isFinishing()) { return; }

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(a, 22), dp(a, 20), dp(a, 22), dp(a, 18));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Theme.CARD);
        bg.setCornerRadius(dp(a, 20));
        card.setBackground(bg);
        card.setElevation(dp(a, 18));

        TextView title = Ui.tvb(a, "Vivo iQOO 充电管理", 17.5f, Theme.FG);
        card.addView(title, Ui.matchWrap());

        TextView sub = Ui.tv(a, "插着充电器时，让手机少受温度限制、充得更快一点，同时不伤电池",
                Theme.FS_SMALL, Theme.FG3);
        sub.setLineSpacing(dp(a, 3), 1f);
        LinearLayout.LayoutParams slp = Ui.matchWrap();
        slp.topMargin = dp(a, 6);
        card.addView(sub, slp);

        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams llp = Ui.matchWrap();
        llp.topMargin = dp(a, 12);
        card.addView(list, llp);

        list.addView(row(a, "充电档位",
                "低温慢充、均衡、极速快充、自己调、交给手机五个档；默认「交给手机」，模块什么都不改", Theme.PRIMARY));
        list.addView(row(a, "温度保护",
                "读电池真实温度，到你设的线就停充，降下来自动接着充", Theme.GREEN));
        list.addView(row(a, "充电上限",
                "可设 50~100%，充到就停；拔掉再插会重新判断", Theme.GOLD));
        list.addView(row(a, "温度伪装",
                "让系统以为电池更凉，它就更敢给功率（默认关，要自己开）", Theme.CYAN));
        list.addView(row(a, "电流策略 FCCC",
                "按温度分档自动降流，只有到硬停线才真正停充（实验，默认关）", Theme.ORANGE));

        TextView foot = Ui.tv(a,
                "完全免费，作者雪花。如果你花钱买了这个模块，说明你被骗了。",
                Theme.FS_TINY, Theme.FG3);
        foot.setLineSpacing(dp(a, 3), 1f);
        LinearLayout.LayoutParams flp = Ui.matchWrap();
        flp.topMargin = dp(a, 12);
        card.addView(foot, flp);

        final TextView ok = Ui.btnPrimary(a, "知道了");
        LinearLayout.LayoutParams okLp = Ui.matchWrap();
        okLp.topMargin = dp(a, 16);
        card.addView(ok, okLp);

        /* 用 ScrollView 兜底：小屏手机内容超出一屏时整张卡能滚，
           不会出现标题被顶出屏幕、按钮点不到的情况 */
        final ScrollView scroll = new ScrollView(a);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackgroundColor(0x99000000);
        scroll.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { }
        });
        FrameLayout inner = new FrameLayout(a);
        inner.setPadding(dp(a, 22), dp(a, 28), dp(a, 22), dp(a, 28));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        inner.addView(card, clp);
        scroll.addView(inner, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ViewGroup root = (ViewGroup) a.findViewById(android.R.id.content);
        root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        cur = new java.lang.ref.WeakReference<View>(scroll);
        scroll.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        scroll.animate().alpha(1f).setDuration(200).start();
        card.animate().scaleX(1f).scaleY(1f).setDuration(220).start();

        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                final ViewGroup parent = (ViewGroup) scroll.getParent();
                scroll.animate().alpha(0f).setDuration(160).withEndAction(new Runnable() {
                    @Override public void run() {
                        if (parent != null) { parent.removeView(scroll); }
                        cur = new java.lang.ref.WeakReference<View>(null);
                    }
                }).start();
            }
        });
    }

    /** 一行：左侧色点 + 名称 + 说明 */
    private static View row(Context c, String name, String desc, int color) {
        LinearLayout wrap = new LinearLayout(c);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setPadding(0, dp(c, 6), 0, dp(c, 6));

        View dot = new View(c);
        GradientDrawable dg = new GradientDrawable();
        dg.setShape(GradientDrawable.OVAL);
        dg.setColor(color);
        dot.setBackground(dg);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(c, 8), dp(c, 8));
        dlp.topMargin = dp(c, 5);
        dlp.rightMargin = dp(c, 10);
        wrap.addView(dot, dlp);

        LinearLayout text = new LinearLayout(c);
        text.setOrientation(LinearLayout.VERTICAL);

        TextView r = Ui.tvb(c, name, 13.5f, Theme.FG);
        text.addView(r, Ui.matchWrap());

        TextView t = Ui.tv(c, desc, Theme.FS_SMALL, Theme.FG2);
        t.setLineSpacing(dp(c, 3), 1f);
        LinearLayout.LayoutParams tlp = Ui.matchWrap();
        tlp.topMargin = dp(c, 2);
        text.addView(t, tlp);

        wrap.addView(text, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return wrap;
    }

    private static int dp(Context c, int v) { return Theme.dp(c, v); }
}
