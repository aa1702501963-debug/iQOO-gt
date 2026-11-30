package com.xuehua.iqoocharge;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/** 原生界面的尺寸、颜色、图标与常用控件，支持浅色/深色玻璃质感。 */
final class Ui {
    static boolean dark = true;

    static int BG;
    static int CARD;
    static int CARD_2;
    static int TEXT;
    static int MUTED;
    static int DIM;
    static int GREEN;
    static int GREEN_DARK;
    static int GOLD;
    static int GOLD_SOFT;
    static int RED;
    static int RED_DARK;
    static int BLUE;
    static int LINE;

    private Ui() {}

    static void applyTheme(boolean isDark) {
        dark = isDark;
        if (isDark) {
            BG = Color.rgb(5, 10, 26);
            CARD = Color.rgb(18, 26, 54);
            CARD_2 = Color.rgb(24, 34, 68);
            TEXT = Color.rgb(240, 232, 212);
            MUTED = Color.rgb(130, 144, 173);
            DIM = Color.rgb(125, 140, 176);
            GREEN = Color.rgb(127, 191, 154);
            GREEN_DARK = Color.rgb(27, 58, 48);
            GOLD = Color.rgb(216, 180, 106);
            GOLD_SOFT = Color.rgb(240, 223, 184);
            RED = Color.rgb(207, 127, 140);
            RED_DARK = Color.rgb(59, 30, 39);
            BLUE = Color.rgb(143, 184, 196);
            LINE = 0x12FFF6DC;
        } else {
            BG = Color.rgb(238, 242, 250);
            CARD = Color.rgb(255, 255, 255);
            CARD_2 = Color.rgb(232, 237, 247);
            TEXT = Color.rgb(23, 32, 51);
            MUTED = Color.rgb(93, 104, 128);
            DIM = Color.rgb(123, 134, 157);
            GREEN = Color.rgb(47, 138, 91);
            GREEN_DARK = Color.rgb(214, 236, 224);
            GOLD = Color.rgb(168, 116, 31);
            GOLD_SOFT = Color.rgb(122, 83, 18);
            RED = Color.rgb(180, 72, 90);
            RED_DARK = Color.rgb(247, 223, 227);
            BLUE = Color.rgb(62, 113, 136);
            LINE = 0x1A172033;
        }
    }

    static int cardColor() {
        return dark ? 0xD9141C3A : 0xC7FFFFFF;
    }

    static int cardStroke() {
        return dark ? LINE : 0x22172033;
    }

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

    static void setTextIfChanged(TextView t, CharSequence text) {
        if (t == null) return;
        CharSequence old = t.getText();
        if (old == null ? text == null : old.toString().contentEquals(text)) return;
        t.setText(text);
    }

    static ImageView icon(Context c, int resId, int sizeDp, int tint) {
        ImageView v = new ImageView(c);
        v.setImageResource(resId);
        v.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        v.setColorFilter(tint);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        return v;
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
        l.setBackground(stroke(cardColor(), 18, cardStroke(), 1, c));
        return l;
    }

    static TextView button(Context c, String text, boolean primary) {
        TextView b = tv(c, text, 13, primary ? GOLD_SOFT : TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(c, 44));
        b.setPadding(dp(c, 14), dp(c, 10), dp(c, 14), dp(c, 10));
        b.setBackground(primary ? stroke(0x29D8B46A, 12, 0x6BD8B46A, 1, c)
                : stroke(0x09FFF6DC, 12, 0x17FFF6DC, 1, c));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    static TextView dangerButton(Context c, String text) {
        TextView b = tv(c, text, 13, dark ? Color.rgb(226, 164, 173) : RED, true);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(c, 44));
        b.setPadding(dp(c, 14), dp(c, 10), dp(c, 14), dp(c, 10));
        b.setBackground(stroke(0x1ACF7F8C, 12, 0x4DCF7F8C, 1, c));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    static TextView chip(Context c, String text, boolean on) {
        TextView b = tv(c, text, 12, on ? GOLD_SOFT : MUTED, on);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setMinHeight(dp(c, 38));
        b.setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8));
        b.setBackground(on ? stroke(0x24D8B46A, 10, 0x7AD8B46A, 1, c)
                : stroke(dark ? 0x0D0A1128 : 0xCCEDF2FA, 10, LINE, 1, c));
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    static TextView note(Context c, String text) {
        TextView t = tv(c, text, 11.5f, MUTED, false);
        t.setLineSpacing(0, 1.6f);
        t.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        t.setBackground(stroke(dark ? 0x8C101A3A : 0xD8EDF2FA, 13, LINE, 1, c));
        return t;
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
