package com.iqoogt.app.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 控件工厂。整个原生界面只靠这里出控件，保证卡片圆角、内边距、
 * 字号、颜色只有一处定义 —— 和 WebUI 里 theme.css 的角色一样。
 */
public final class Ui {

    private Ui() {}

    /* ================= 基础容器 ================= */

    public static LinearLayout vbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout hbox(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lpw(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    public static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    /* ================= 文字 ================= */

    public static TextView tv(Context c, String text, float sizeSp, int color) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        t.setLineSpacing(Theme.dp(c, 2), 1f);
        t.setIncludeFontPadding(false);
        return t;
    }

    public static TextView tvb(Context c, String text, float sizeSp, int color) {
        TextView t = tv(c, text, sizeSp, color);
        t.setTypeface(Theme.bold());
        return t;
    }

    public static TextView num(Context c, String text, float sizeSp, int color) {
        TextView t = tv(c, text, sizeSp, color);
        t.setTypeface(Theme.num());
        return t;
    }

    /** 卡片标题行：左标题 + 右小字（右小字可空） */
    public static LinearLayout cardHead(Context c, String title, TextView subOut) {
        LinearLayout row = hbox(c);
        TextView t = tvb(c, title, Theme.FS_CARD_TITLE, Theme.FG);
        row.addView(t, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (subOut != null) {
            subOut.setTextSize(Theme.FS_TINY);
            subOut.setTextColor(Theme.FG3);
            subOut.setGravity(Gravity.END);
            subOut.setSingleLine(true);
            subOut.setEllipsize(TextUtils.TruncateAt.END);
            row.addView(subOut, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return row;
    }

    public static TextView sectionTitle(Context c, String s) {
        TextView t = tvb(c, s, Theme.FS_SMALL, Theme.FG2);
        t.setPadding(0, Theme.dp(c, 4), 0, Theme.dp(c, 8));
        return t;
    }

    public static TextView note(Context c, String s) {
        TextView t = tv(c, s, Theme.FS_TINY, Theme.FG3);
        t.setLineSpacing(Theme.dp(c, 3), 1f);
        return t;
    }

    /* ================= 卡片 ================= */

    /** 白卡：圆角 + 1px 描边（不用投影，滚动更轻） */
    public static LinearLayout card(Context c) {
        LinearLayout l = vbox(c);
        l.setBackground(roundRect(Theme.CARD, Theme.R_CARD, Theme.LINE));
        l.setPadding(Theme.dp(c, Theme.PAD_CARD), Theme.dp(c, 14),
                Theme.dp(c, Theme.PAD_CARD), Theme.dp(c, 14));
        return l;
    }

    /** 带标题的卡：返回卡容器，sub 文本通过 out 拿引用后续更新 */
    public static LinearLayout cardTitled(Context c, String title, TextView[] out) {
        LinearLayout card = card(c);
        TextView sub = tv(c, "", Theme.FS_TINY, Theme.FG3);
        card.addView(cardHead(c, title, sub));
        if (out != null && out.length > 0) out[0] = sub;
        return card;
    }

    /** 卡片之间的间距 */
    public static View gap(Context c, float dp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, Theme.dp(c, dp)));
        return v;
    }

    public static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(Theme.LINE_SOFT);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Theme.dp(c, 0.7f)));
        p.topMargin = Theme.dp(c, 10);
        p.bottomMargin = Theme.dp(c, 10);
        v.setLayoutParams(p);
        return v;
    }

    /* ================= 药丸标签 ================= */

    public static TextView pill(Context c, String text, int fg, int bg) {
        TextView t = tvb(c, text, Theme.FS_TINY, fg);
        t.setBackground(roundRect(bg, Theme.R_PILL, 0));
        t.setPadding(Theme.dp(c, 9), Theme.dp(c, 4), Theme.dp(c, 9), Theme.dp(c, 4));
        return t;
    }

    public static void pillStyle(TextView t, int fg, int bg) {
        t.setTextColor(fg);
        t.setBackground(roundRect(bg, Theme.R_PILL, 0));
    }

    /* ================= 按钮 ================= */

    /** 主按钮：蓝底白字 */
    public static TextView btnPrimary(Context c, String text) {
        TextView t = tvb(c, text, Theme.FS_SMALL, Theme.ON_PRIMARY);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Theme.dp(c, 14), Theme.dp(c, 11), Theme.dp(c, 14), Theme.dp(c, 11));
        t.setBackground(ripple(Theme.PRIMARY, Theme.R_SMALL));
        return t;
    }

    /** 次按钮：浅底描边 */
    public static TextView btnGhost(Context c, String text) {
        TextView t = tvb(c, text, Theme.FS_SMALL, Theme.FG2);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Theme.dp(c, 14), Theme.dp(c, 11), Theme.dp(c, 14), Theme.dp(c, 11));
        t.setBackground(ripple(Theme.CARD_SUB, Theme.R_SMALL));
        return t;
    }

    /** 小号次按钮（卡片内动作） */
    public static TextView btnSmall(Context c, String text) {
        TextView t = btnGhost(c, text);
        t.setTextSize(Theme.FS_TINY);
        t.setPadding(Theme.dp(c, 11), Theme.dp(c, 7), Theme.dp(c, 11), Theme.dp(c, 7));
        return t;
    }

    /** 危险按钮（结束记录 / 取消） */
    public static TextView btnDanger(Context c, String text) {
        TextView t = tvb(c, text, Theme.FS_SMALL, Theme.ERR);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Theme.dp(c, 14), Theme.dp(c, 11), Theme.dp(c, 14), Theme.dp(c, 11));
        t.setBackground(ripple(Theme.ERR_S, Theme.R_SMALL));
        return t;
    }

    /* ================= setrow（可点的整行） ================= */

    public static LinearLayout setrow(Context c, String title, String sub, View.OnClickListener click) {
        LinearLayout row = hbox(c);
        row.setPadding(0, Theme.dp(c, 12), 0, Theme.dp(c, 12));
        row.setBackground(rippleTransparent());

        TextView t = tv(c, title, Theme.FS_BODY, Theme.FG);
        row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView s = tv(c, sub, Theme.FS_TINY, Theme.FG3);
        s.setGravity(Gravity.END);
        row.addView(s, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (click != null) row.setOnClickListener(click);
        return row;
    }

    /** setrow 的右侧文字引用，便于后续更新 */
    public static TextView rowSub(LinearLayout row) {
        if (row.getChildCount() < 2) return null;
        View v = row.getChildAt(1);
        return v instanceof TextView ? (TextView) v : null;
    }

    /* ================= drawable ================= */

    public static GradientDrawable roundRect(int fill, float radiusDp, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fill);
        d.setCornerRadius(dpFloat(radiusDp));
        if (strokeColor != 0) {
            d.setStroke(1, strokeColor);
        }
        return d;
    }

    public static GradientDrawable roundRect(int fill, float radiusDp) {
        return roundRect(fill, radiusDp, 0);
    }

    /** drawable 的圆角单位是像素，用系统 density 换算，避免各机型圆角不一致 */
    private static float dpFloat(float dp) {
        return dp * android.content.res.Resources.getSystem().getDisplayMetrics().density;
    }

    /** 水波纹点击反馈（API21+ 都有） */
    public static RippleDrawable ripple(int fill, float radiusDp) {
        RippleDrawable r = new RippleDrawable(
                android.content.res.ColorStateList.valueOf(Theme.alpha(0x000000, 0.06f)),
                roundRect(fill, radiusDp),
                null);
        return r;
    }

    public static RippleDrawable rippleTransparent() {
        return new RippleDrawable(
                android.content.res.ColorStateList.valueOf(Theme.alpha(0x000000, 0.05f)),
                null, null);
    }

    /** 按下变深的通用背景 */
    public static StateListDrawable pressed(int normal, int pressed, float radiusDp) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, roundRect(pressed, radiusDp));
        s.addState(new int[]{}, roundRect(normal, radiusDp));
        return s;
    }

    /* ================= 小工具 ================= */

    public static void marginBottom(View v, Context c, float dp) {
        ViewGroup.LayoutParams p = v.getLayoutParams();
        if (p instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) p).bottomMargin = Theme.dp(c, dp);
        }
    }

    public static void marginTop(View v, Context c, float dp) {
        ViewGroup.LayoutParams p = v.getLayoutParams();
        if (p instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) p).topMargin = Theme.dp(c, dp);
        }
    }

    public static void pad(View v, Context c, float l, float t, float r, float b) {
        v.setPadding(Theme.dp(c, l), Theme.dp(c, t), Theme.dp(c, r), Theme.dp(c, b));
    }

    /** 让文字控件在等宽数字下不抖动 */
    public static void tabular(TextView t) {
        t.setTypeface(Theme.num());
    }

    public static int dp(Context c, float v) {
        return Theme.dp(c, v);
    }
}
