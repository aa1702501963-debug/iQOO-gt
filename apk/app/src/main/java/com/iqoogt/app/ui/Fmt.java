package com.iqoogt.app.ui;

import org.json.JSONObject;

/** 数值格式化：口径与 WebUI 的 f1 / tempC / chgPower 完全一致，避免两版读数不一样 */
public final class Fmt {

    private Fmt() {}

    /** 一位小数，异常给 — */
    public static String f1(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return "—";
        return String.format(java.util.Locale.US, "%.1f", v);
    }

    /** 温度：模块里存的是 0.1℃，0 表示读不到 */
    public static String temp(int deci) {
        if (deci == 0) return "—";
        return String.format(java.util.Locale.US, "%.1f", deci / 10.0);
    }

    public static String tempOrDash(JSONObject o, String k) {
        int v = Api.i(o, k, 0);
        return v == 0 ? "—" : temp(v);
    }

    /**
     * 充电功率：和 chgPower 一致
     *   · 放电/未充电 → 0
     *   · 有充电口功率就用充电口
     *   · 没有就退回电池侧
     */
    public static double chgPower(JSONObject o) {
        if (o == null) return 0;
        double pin = Api.d(o, "pwin", -1);
        double pw = Api.d(o, "pw", 0);
        String st = Api.s(o, "status", "");
        if ("Discharging".equals(st) || "Not charging".equals(st)) return 0;
        if (pin > 0.2) return pin;
        if (pin == 0 && pw > 0.2) return pw;
        return pw > 0.2 ? pw : 0;
    }

    /** 功率是不是「电池侧估算」（界面要打 ≈） */
    public static boolean powerApprox(JSONObject o) {
        if (o == null) return false;
        String st = Api.s(o, "status", "");
        if ("Discharging".equals(st) || "Not charging".equals(st)) return false;
        double pin = Api.d(o, "pwin", -1);
        if (pin > 0.2) return false;
        return true;
    }

    public static String mmss(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        long h = s / 3600;
        long m = (s % 3600) / 60;
        long ss = s % 60;
        if (h > 0) return String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, ss);
        return String.format(java.util.Locale.US, "%02d:%02d", m, ss);
    }

    public static String hhmmss(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        return String.format(java.util.Locale.US, "%02d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60);
    }

    /** 时长口语化：1小时23分 */
    public static String dur(long ms) {
        if (ms < 0) ms = 0;
        long m = ms / 60000;
        if (m < 1) return "不到 1 分钟";
        if (m < 60) return m + " 分钟";
        long h = m / 60;
        long mm = m % 60;
        return mm == 0 ? (h + " 小时") : (h + " 小时 " + mm + " 分");
    }
}
