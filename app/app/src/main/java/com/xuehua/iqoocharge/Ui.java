package com.xuehua.iqoocharge;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/** 原生界面的尺寸、颜色和常用控件。 */
final class Ui {
    static final int BG = Color.rgb(5, 10, 26);
    static final int CARD = Color.rgb(12, 22, 48);
    static final int CARD_2 = Color.rgb(16, 29, 58);
    static final int TEXT = Color.rgb(234, 240, 255);
    static final int MUTED = Color.rgb(138, 154, 184);
    static final int DIM = Color.rgb(92, 108, 138);
    static final int GREEN = Color.rgb(127, 191, 154);
    static final int GREEN_DARK = Color.rgb(27, 58, 48);
    static final int GOLD = Color.rgb(216, 180, 106);
    static final int RED = Color.rgb(207, 127, 140);
    static final int RED_DARK = Color.rgb(59, 30, 39);
    static final int BLUE = Color.rgb(126, 170, 240);
    static final int LINE = 0x1FFFFFFF;

    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }

    static int sp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                c.getResources().getDisplayMetrics()));
    }

    static TextView tv(Context c, CharSequence text, float sizeSp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setLineSpacing(0, 1.16f);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    static TextView mono(Context c, CharSequence text, float sizeSp, int color) {
        TextView t = tv(c, text, sizeSp, color, false);
        t.setTypeface(Typeface.MONOSPACE);
        t.setLineSpacing(0, 1.28f);
        return t;
    }

    static GradientDrawable bg(int color, float radiusDp, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(c, radiusDp));
        return d;
    }

    static GradientDrawable stroke(int color, float radiusDp, int strokeColor, float strokeDp, Context c) {
        GradientDrawable d = bg(color, radiusDp, c);
        d.setStroke(Math.max(1, dp(c, strokeDp)), strokeColor);
        return d;
    }

    static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout card(Context c) {
        LinearLayout l = col(c);
        l.setPadding(dp(c, 16), dp(c, 15), dp(c, 16), dp(c, 15));
        l.setBackground(stroke(CARD, 18, LINE, 1, c));
        return l;
    }

    static TextView button(Context c, String text, boolean primary) {
        TextView b = tv(c, text, 14, primary ? Color.rgb(7, 18, 14) : TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(c, 44));
        b.setPadding(dp(c, 14), dp(c, 10), dp(c, 14), dp(c, 10));
        b.setBackground(primary ? bg(GREEN, 13, c) : stroke(CARD_2, 13, LINE, 1, c));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    static TextView chip(Context c, String text, boolean on) {
        TextView b = tv(c, text, 12.5f, on ? GREEN : MUTED, on);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(c, 11), dp(c, 7), dp(c, 11), dp(c, 7));
        b.setBackground(on ? stroke(GREEN_DARK, 11, 0x557FBF9A, 1, c)
                : stroke(CARD_2, 11, LINE, 1, c));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    static void add(LinearLayout parent, View child, float l, float t, float r, float b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(dp(parent.getContext(), l), dp(parent.getContext(), t),
                dp(parent.getContext(), r), dp(parent.getContext(), b));
        parent.addView(child, p);
    }

    static void addWeight(LinearLayout parent, View child, float weight, float l, float t, float r, float b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        p.setMargins(dp(parent.getContext(), l), dp(parent.getContext(), t),
                dp(parent.getContext(), r), dp(parent.getContext(), b));
        parent.addView(child, p);
    }

    static void margin(View v, float l, float t, float r, float b) {
        ViewGroup.LayoutParams raw = v.getLayoutParams();
        if (!(raw instanceof ViewGroup.MarginLayoutParams)) return;
        ViewGroup.MarginLayoutParams p = (ViewGroup.MarginLayoutParams) raw;
        Context c = v.getContext();
        p.setMargins(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        v.setLayoutParams(p);
    }

    static String str(JSONObject o, String key, String def) {
        if (o == null) return def;
        String v = o.optString(key, def);
        return v == null || v.length() == 0 ? def : v;
    }

    static double num(JSONObject o, String key, double def) {
        if (o == null) return def;
        double v = o.optDouble(key, def);
        return Double.isNaN(v) || Double.isInfinite(v) ? def : v;
    }

    static int integer(JSONObject o, String key, int def) {
        return o == null ? def : o.optInt(key, def);
    }

    static String one(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "—";
        return String.format(java.util.Locale.US, "%.1f", v);
    }

    static String clean(String s) {
        return s == null ? "" : s.replace("模块", "软件");
    }

    static String chargingState(String s) {
        if (s == null) return "未知";
        if ("Charging".equalsIgnoreCase(s)) return "正在充电";
        if ("Full".equalsIgnoreCase(s)) return "已充满";
        if ("Discharging".equalsIgnoreCase(s)) return "未充电";
        if ("Not charging".equalsIgnoreCase(s)) return "未充电";
        if ("Unknown".equalsIgnoreCase(s)) return "未知";
        return clean(s);
    }
}
