package com.iqoogt.app.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.TypedValue;

/**
 * 浅色主题规格。
 *
 * 对照 WebUI 的「星月夜」深色皮肤做浅色化：结构、层级、字号、间距全部沿用，
 * 只把底/卡/字/强调色换成浅色一套，保证和网页版是同一个界面的两种皮肤。
 */
public final class Theme {

    /* ---------- 底色 ---------- */
    public static final int BG        = 0xFFF4F6FA;   // 页面底
    public static final int CARD      = 0xFFFFFFFF;   // 卡片
    public static final int CARD_SUB  = 0xFFF8FAFD;   // 卡内浅底（滑轨槽、说明块）
    public static final int LINE      = 0xFFE9EEF6;   // 分隔线 / 描边
    public static final int LINE_SOFT = 0xFFF1F4FA;

    /* ---------- 文字 ---------- */
    public static final int FG        = 0xFF111A2E;   // 主文字
    public static final int FG2       = 0xFF5A6580;   // 次要
    public static final int FG3       = 0xFF8E99B3;   // 弱化 / 单位
    public static final int ON_PRIMARY= 0xFFFFFFFF;

    /* ---------- 强调 ---------- */
    public static final int PRIMARY   = 0xFF2F6BFF;   // 主按钮 / 选中
    public static final int PRIMARY_S = 0xFFEAF0FF;   // 主色浅底
    public static final int GOLD      = 0xFFB8893C;   // 品牌金（功率/曲线）
    public static final int CYAN      = 0xFF2C8FD8;   // 功率曲线
    public static final int CYAN_S    = 0xFFE7F3FC;
    public static final int ORANGE    = 0xFFDD8236;   // 温度
    public static final int GREEN      = 0xFF2E9E6B;  // 电量
    public static final int GREEN_S   = 0xFFE6F6EE;

    /* ---------- 语义 ---------- */
    public static final int OK        = 0xFF2E9E6B;
    public static final int OK_S      = 0xFFE6F6EE;
    public static final int WARN      = 0xFFC07A24;
    public static final int WARN_S    = 0xFFFDF2E2;
    public static final int ERR       = 0xFFC24A5F;
    public static final int ERR_S     = 0xFFFDECEF;
    public static final int IDLE      = 0xFF6B7691;
    public static final int IDLE_S    = 0xFFEEF1F7;

    /* ---------- 尺寸 ---------- */
    public static final int R_CARD    = 18;   // 卡片圆角 dp
    public static final int R_SMALL   = 12;
    public static final int R_PILL    = 999;
    public static final int PAD_PAGE  = 14;   // 页面左右留白
    public static final int PAD_CARD  = 16;

    /* ---------- 字号 ---------- */
    public static final float FS_PAGE_TITLE = 21f;
    public static final float FS_CARD_TITLE = 15.5f;
    public static final float FS_BODY       = 14f;
    public static final float FS_SMALL      = 12.5f;
    public static final float FS_TINY       = 11.5f;
    public static final float FS_BIG_NUM    = 30f;

    private Theme() {}

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                c.getResources().getDisplayMetrics()));
    }

    public static float sp(Context c, float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                c.getResources().getDisplayMetrics());
    }

    public static Typeface bold() {
        return Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
    }

    public static Typeface medium() {
        return Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
    }

    public static Typeface num() {
        /* 数字用等宽感更强的无衬线，读秒/功率不跳字 */
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    /** 带透明度的颜色 */
    public static int alpha(int color, float a) {
        int al = Math.max(0, Math.min(255, Math.round(255 * a)));
        return (color & 0x00FFFFFF) | (al << 24);
    }

    public static int mix(int a, int b, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int ar = Color.red(a), ag = Color.green(a), ab = Color.blue(a);
        int br = Color.red(b), bg = Color.green(b), bb = Color.blue(b);
        return Color.rgb(
                Math.round(ar + (br - ar) * t),
                Math.round(ag + (bg - ag) * t),
                Math.round(ab + (bb - ab) * t));
    }
}
