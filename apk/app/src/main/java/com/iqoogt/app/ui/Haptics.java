package com.iqoogt.app.ui;

import android.content.Context;
import android.os.Build;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.HapticFeedbackConstants;
import android.view.View;

/**
 * 触感反馈分级。
 *
 * 系统的「触感反馈」开关是全局的，performHapticFeedback 会遵守它，
 * 所以日常点击一律走 View 的接口；只有「成功 / 失败」这类需要明确力度的
 * 场景才用震动器（Android 13 以上走 VibratorManager）。
 *
 *   tick    轻  —— 滑动、切页签、拖滑块的一格
 *   click   中  —— 普通按钮、开关
 *   heavy   重  —— 切档位、开始定时、确认保存
 *   success 成功 —— 一重一轻
 *   reject  拒绝 —— 两下短促
 */
public final class Haptics {

    private static boolean enabled = true;
    private static Vibrator cached;

    private Haptics() {}

    /** 用户在设置页关掉触感时调用 */
    public static void setEnabled(boolean on) { enabled = on; }
    public static boolean enabled() { return enabled; }

    public static void tick(View v) {
        feedback(v, HapticFeedbackConstants.CLOCK_TICK, 0);
    }

    public static void click(View v) {
        feedback(v, HapticFeedbackConstants.CONTEXT_CLICK, 1);
    }

    public static void heavy(View v) {
        feedback(v, HapticFeedbackConstants.VIRTUAL_KEY, 2);
    }

    public static void success(View v) {
        if (!enabled) return;
        vibrate(v, 2);
    }

    public static void reject(View v) {
        if (!enabled) return;
        vibrate(v, 3);
    }

    /** 按等级触发：0 轻 / 1 中 / 2 重 / 3 拒绝 */
    public static void touch(View v, int level) {
        if (!enabled) return;
        switch (level) {
            case 0:  tick(v); break;
            case 1:  click(v); break;
            case 2:  heavy(v); break;
            default: reject(v); break;
        }
    }

    private static void feedback(View v, int constant, int level) {
        if (!enabled) return;
        try {
            if (v != null) {
                v.setHapticFeedbackEnabled(true);
                if (v.performHapticFeedback(constant)) return;
                // 部分机型没有实现 CONTEXT_CLICK，回退到最通用的
                if (v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)) return;
            }
        } catch (Throwable ignored) { }
        vibrate(v, level);
    }

    /** level: 0 轻 / 1 中 / 2 重 / 3 拒绝 */
    private static void vibrate(View v, int level) {
        if (!enabled) return;
        try {
            Vibrator vib = vibrator(v);
            if (vib == null || !vib.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                int eff;
                switch (level) {
                    case 0:  eff = VibrationEffect.EFFECT_TICK; break;
                    case 1:  eff = VibrationEffect.EFFECT_CLICK; break;
                    case 2:  eff = VibrationEffect.EFFECT_HEAVY_CLICK; break;
                    default: eff = VibrationEffect.EFFECT_DOUBLE_CLICK; break;
                }
                vib.vibrate(VibrationEffect.createPredefined(eff));
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (level == 3) {
                    vib.vibrate(VibrationEffect.createWaveform(new long[]{0, 28, 60, 28}, -1));
                } else {
                    long ms = level == 0 ? 12 : (level == 1 ? 22 : 38);
                    vib.vibrate(VibrationEffect.createOneShot(ms,
                            level == 0 ? VibrationEffect.DEFAULT_AMPLITUDE : 120));
                }
                return;
            }
            vib.vibrate(level == 0 ? 12 : (level == 1 ? 22 : 38));
        } catch (Throwable ignored) { }
    }

    private static Vibrator vibrator(View v) {
        if (cached != null) return cached;
        Context c = v != null ? v.getContext() : null;
        if (c == null) return null;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                VibratorManager vm = (VibratorManager) c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
                cached = vm == null ? null : vm.getDefaultVibrator();
            } else {
                cached = (Vibrator) c.getSystemService(Context.VIBRATOR_SERVICE);
            }
        } catch (Throwable ignored) { cached = null; }
        return cached;
    }
}
