package com.iqoogt.app.ui;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 开屏提示：「自己调」档的功率-电量关系。
 *
 * 只在每次冷启动（MainActivity 第一次进主界面）弹一次，没有「不再提示」，
 * 也不写任何开关到 SharedPreferences —— 用户明确要求每次开屏都要看到。
 */
public final class NoticeDialog {

    private NoticeDialog() { }

    public static void show(final Activity a) {
        if (a == null || a.isFinishing()) { return; }
        final FrameLayout mask = new FrameLayout(a);
        mask.setBackgroundColor(0x99000000);
        mask.setClickable(true);
        /* 点空白处不关：必须看到「知道了」，避免手滑点掉 */
        mask.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { }
        });

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(a, 22), dp(a, 20), dp(a, 22), dp(a, 18));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Theme.CARD);
        bg.setCornerRadius(dp(a, 20));
        card.setBackground(bg);
        card.setElevation(dp(a, 18));

        TextView title = Ui.tvb(a, "自己调 · 功率说明", 17.5f, Theme.FG);
        card.addView(title, Ui.matchWrap());

        TextView sub = Ui.tv(a, "拖到多少瓦，不代表从 1% 到 100% 都能一直吃这么多", Theme.FS_SMALL, Theme.FG3);
        sub.setLineSpacing(dp(a, 3), 1f);
        LinearLayout.LayoutParams slp = Ui.matchWrap();
        slp.topMargin = dp(a, 6);
        card.addView(sub, slp);

        LinearLayout list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams llp = Ui.matchWrap();
        llp.topMargin = dp(a, 14);
        card.addView(list, llp);

        list.addView(row(a, "20% ~ 60%", "几乎贴着你手机能撑住的最大功率跑，这个区间最接近你拖的瓦数",
                Theme.GREEN, Theme.GREEN_S));
        list.addView(row(a, "60% 以上", "电压上来了，功率会逐步往下收，属正常",
                Theme.ORANGE, Theme.WARN_S));
        list.addView(row(a, "80% 以上", "掉得尤其明显，最后一段是保护电池，不是没对齐",
                Theme.ERR, Theme.ERR_S));

        TextView foot = Ui.tv(a,
                "这是电池自己的充电曲线，模块改不了。模块负责的是在你拖的那个数附近把电流顶住，"
                        + "剩下交给电池。",
                Theme.FS_TINY, Theme.FG3);
        foot.setLineSpacing(dp(a, 3), 1f);
        LinearLayout.LayoutParams flp = Ui.matchWrap();
        flp.topMargin = dp(a, 14);
        card.addView(foot, flp);

        TextView ok = Ui.btnPrimary(a, "知道了");
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                mask.animate().alpha(0f).setDuration(160).withEndAction(new Runnable() {
                    @Override public void run() {
                        ViewGroup parent = (ViewGroup) mask.getParent();
                        if (parent != null) { parent.removeView(mask); }
                    }
                }).start();
            }
        });
        LinearLayout.LayoutParams okLp = Ui.matchWrap();
        okLp.topMargin = dp(a, 16);
        card.addView(ok, okLp);

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        clp.leftMargin = dp(a, 22);
        clp.rightMargin = dp(a, 22);
        mask.addView(card, clp);

        ViewGroup root = (ViewGroup) a.findViewById(android.R.id.content);
        root.addView(mask, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        mask.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        mask.animate().alpha(1f).setDuration(200).start();
        card.animate().scaleX(1f).scaleY(1f).setDuration(220).start();
    }

    /** 一行：左侧色点 + 区间标题 + 说明 */
    private static View row(Context c, String range, String desc, int color, int softBg) {
        LinearLayout wrap = new LinearLayout(c);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setPadding(0, dp(c, 7), 0, dp(c, 7));

        View dot = new View(c);
        GradientDrawable dg = new GradientDrawable();
        dg.setShape(GradientDrawable.OVAL);
        dg.setColor(color);
        dot.setBackground(dg);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(c, 8), dp(c, 8));
        dlp.topMargin = dp(c, 6);
        dlp.rightMargin = dp(c, 10);
        wrap.addView(dot, dlp);

        LinearLayout text = new LinearLayout(c);
        text.setOrientation(LinearLayout.VERTICAL);

        TextView r = Ui.tvb(c, range, 14f, color);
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
