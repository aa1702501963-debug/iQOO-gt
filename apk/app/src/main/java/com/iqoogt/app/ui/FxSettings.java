package com.iqoogt.app.ui;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 界面效果开关（设置页可关）。
 *
 *   haptic  触感反馈：关掉后所有点击都不震
 *   light   光效：镜面高光随倾角滑动、按钮流光、功率环呼吸
 *   motion  动态背景：背景光团漂移
 *
 * 关光效不会让界面变丑，只是退回普通半透明卡片。
 * 全部存在本地 SharedPreferences，不写任何 root 目录。
 */
public final class FxSettings {

    private static final String PREF = "iqoo_gt_ui";
    private static boolean loaded = false;

    public static boolean haptic = true;
    public static boolean light = true;
    public static boolean motion = true;

    private FxSettings() {}

    public static synchronized void load(Context c) {
        if (loaded || c == null) return;
        loaded = true;
        try {
            SharedPreferences sp = c.getApplicationContext()
                    .getSharedPreferences(PREF, Context.MODE_PRIVATE);
            haptic = sp.getBoolean("haptic", true);
            light = sp.getBoolean("light", true);
            motion = sp.getBoolean("motion", true);
        } catch (Throwable ignored) { }
        apply();
    }

    public static void set(Context c, String key, boolean on) {
        if ("haptic".equals(key)) haptic = on;
        else if ("light".equals(key)) light = on;
        else if ("motion".equals(key)) motion = on;
        apply();
        if ("motion".equals(key) && on) GlassBg.kick();
        try {
            c.getApplicationContext().getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putBoolean(key, on).apply();
        } catch (Throwable ignored) { }
    }

    private static void apply() {
        Haptics.setEnabled(haptic);
        GlassEnv.get().setEnabled(light);
    }
}
