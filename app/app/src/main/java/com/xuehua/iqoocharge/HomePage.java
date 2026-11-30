package com.xuehua.iqoocharge;

import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

/** 首页：功率、温度、保护状态、日志。 */
final class HomePage extends ScrollView {
    private final MainActivity host;
    private final TextView power;
    private final TextView powerUnit;
    private LinearLayout powerRow;
    private LinearLayout chartCard;
    private final TextView state;
    private final TextView current;
    private final TextView voltage;
    private final TextView soc;
    private final TextView socBarText;
    private final TextView tempSys;
    private final TextView tempReal;
    private final TextView tempNote;
    private final TextView daemon;
    private final TextView daemonDot;
    private final TextView mode;
    private final TextView limit;
    private final TextView cap;
    private final TextView log;
    private final ProgressBar socProgress;
    private final PowerChartView chart;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean shown;
    private boolean logBusy;
    private final Runnable logTick = new Runnable() {
        @Override
        public void run() {
            if (!shown) return;
            loadLog();
            handler.postDelayed(this, 3500);
        }
    };

    HomePage(MainActivity host) {
        super(host);
        this.host = host;
        setFillViewport(true);
        setBackgroundColor(android.R.color.transparent);
        setClipToPadding(false);
        setPadding(Ui.dp(host, 16), Ui.dp(host, 6), Ui.dp(host, 16), Ui.dp(host, 24));

        LinearLayout content = Ui.col(host);
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 功率主卡
        LinearLayout hero = Ui.card(host);
        hero.setBackground(Ui.stroke(0xFF0B1B32, 20, 0x337FBF9A, 1, host));
        Ui.add(hero, Ui.tv(host, "当前充电功率", 11.5f, Ui.MUTED, false), 0, 0, 0, 3);
        powerRow = Ui.row(host);
        power = Ui.tv(host, "0.0", 46, Ui.TEXT, true);
        powerUnit = Ui.tv(host, "W", 15, Ui.MUTED, false);
        powerRow.addView(power, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams unitLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        unitLp.leftMargin = Ui.dp(host, 6);
        unitLp.bottomMargin = Ui.dp(host, 7);
        powerRow.addView(powerUnit, unitLp);
        Ui.add(hero, powerRow, 0, 0, 0, 0);

        state = Ui.tv(host, "等待状态", 11, Ui.GOLD, true);
        state.setGravity(Gravity.CENTER);
        state.setPadding(Ui.dp(host, 9), Ui.dp(host, 4), Ui.dp(host, 9), Ui.dp(host, 4));
        state.setBackground(Ui.bg(0x22D8B46A, 8, host));
        LinearLayout.LayoutParams stateLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        stateLp.topMargin = Ui.dp(host, 2);
        hero.addView(state, stateLp);

        LinearLayout metrics = Ui.row(host);
        metrics.setPadding(0, Ui.dp(host, 14), 0, 0);
        current = addMetric(metrics, "电流", "—", Ui.BLUE);
        voltage = addMetric(metrics, "电压", "—", Ui.TEXT);
        soc = addMetric(metrics, "电量", "—", Ui.GOLD);
        Ui.add(hero, metrics, 0, 0, 0, 0);
        socProgress = new ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
        socProgress.setMax(100);
        socProgress.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.GREEN));
        socProgress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x22FFFFFF));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(host, 3));
        spLp.topMargin = Ui.dp(host, 10);
        hero.addView(socProgress, spLp);
        socBarText = Ui.tv(host, "电池电量", 9.5f, Ui.DIM, false);
        Ui.add(hero, socBarText, 0, 5, 0, 0);
        Ui.add(content, hero, 0, 0, 0, 12);

        // 功率曲线
        chartCard = Ui.card(host);
        LinearLayout chartHead = Ui.row(host);
        LinearLayout chartTitle = Ui.col(host);
        chartTitle.addView(Ui.tv(host, "功率曲线", 15, Ui.TEXT, true));
        chartTitle.addView(Ui.tv(host, "最近 2 分钟", 10, Ui.MUTED, false));
        chartHead.addView(chartTitle, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView chartHint = Ui.tv(host, "实时", 10, Ui.GREEN, true);
        chartHead.addView(chartHint);
        Ui.add(chartCard, chartHead, 0, 0, 0, 6);
        chart = new PowerChartView(host);
        LinearLayout.LayoutParams chartLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(host, 150));
        chartCard.addView(chart, chartLp);
        Ui.add(content, chartCard, 0, 0, 0, 12);

        // 温度
        LinearLayout tempCard = Ui.card(host);
        LinearLayout tempHead = Ui.row(host);
        tempHead.addView(Ui.tv(host, "温度", 15, Ui.TEXT, true), new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        tempNote = Ui.tv(host, "", 10, Ui.DIM, false);
        tempHead.addView(tempNote);
        Ui.add(tempCard, tempHead, 0, 0, 0, 10);
        LinearLayout tempRow = Ui.row(host);
        LinearLayout sysCol = Ui.col(host);
        sysCol.addView(Ui.tv(host, "系统读到", 10.5f, Ui.MUTED, false));
        tempSys = Ui.tv(host, "—", 24, Ui.TEXT, true);
        Ui.add(sysCol, tempSys, 0, 3, 0, 0);
        sysCol.addView(Ui.tv(host, "可能被伪装值影响", 9.5f, Ui.DIM, false));
        LinearLayout realCol = Ui.col(host);
        realCol.addView(Ui.tv(host, "真实电池", 10.5f, Ui.MUTED, false));
        tempReal = Ui.tv(host, "—", 24, Ui.GREEN, true);
        Ui.add(realCol, tempReal, 0, 3, 0, 0);
        realCol.addView(Ui.tv(host, "保护进程使用这个值", 9.5f, Ui.DIM, false));
        tempRow.addView(sysCol, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        tempRow.addView(realCol, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Ui.add(tempCard, tempRow, 0, 0, 0, 0);
        Ui.add(content, tempCard, 0, 0, 0, 12);

        // 保护进程
        LinearLayout protect = Ui.card(host);
        LinearLayout protectHead = Ui.row(host);
        protectHead.addView(Ui.tv(host, "保护进程", 15, Ui.TEXT, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        daemonDot = Ui.tv(host, "●", 11, Ui.RED, false);
        daemon = Ui.tv(host, "未运行", 11, Ui.RED, true);
        protectHead.addView(daemonDot);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.leftMargin = Ui.dp(host, 4);
        protectHead.addView(daemon, dlp);
        Ui.add(protect, protectHead, 0, 0, 0, 10);
        LinearLayout lines = Ui.col(host);
        mode = addLine(lines, "当前档位", "—");
        limit = addLine(lines, "停充线", "—");
        cap = addLine(lines, "功率上限", "—");
        Ui.add(protect, lines, 0, 0, 0, 10);
        TextView goPower = Ui.button(host, "去调功率", false);
        goPower.setOnClickListener(v -> host.switchPage(MainActivity.PAGE_POWER));
        Ui.add(protect, goPower, 0, 0, 0, 0);
        Ui.add(content, protect, 0, 0, 0, 12);

        // 日志
        LinearLayout logCard = Ui.card(host);
        LinearLayout logHead = Ui.row(host);
        logHead.addView(Ui.tv(host, "运行日志", 15, Ui.TEXT, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView all = Ui.tv(host, "查看全部 ›", 10.5f, Ui.GREEN, false);
        all.setOnClickListener(v -> host.showLogDialog());
        logHead.addView(all);
        Ui.add(logCard, logHead, 0, 0, 0, 8);
        log = Ui.mono(host, "读取中…", 9.5f, Ui.MUTED);
        log.setMaxLines(8);
        log.setEllipsize(android.text.TextUtils.TruncateAt.END);
        Ui.add(logCard, log, 0, 0, 0, 0);
        Ui.add(content, logCard, 0, 0, 0, 0);
    }

    private TextView addMetric(LinearLayout row, String label, String value, int color) {
        LinearLayout col = Ui.col(host);
        TextView v = Ui.tv(host, value, 15, color, true);
        col.addView(v);
        col.addView(Ui.tv(host, label, 9.5f, Ui.DIM, false));
        row.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return v;
    }

    private TextView addLine(LinearLayout col, String label, String value) {
        LinearLayout row = Ui.row(host);
        row.setPadding(0, Ui.dp(host, 3), 0, Ui.dp(host, 3));
        row.addView(Ui.tv(host, label, 11, Ui.MUTED, false),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView v = Ui.tv(host, value, 11.5f, Ui.TEXT, true);
        row.addView(v);
        col.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return v;
    }

    void onShown() {
        shown = true;
        handler.removeCallbacks(logTick);
        handler.post(logTick);
        host.refreshNow();
    }

    void onHidden() {
        shown = false;
        handler.removeCallbacks(logTick);
    }

    void onStatus(JSONObject o) {
        if (o == null) return;
        double pw = Ui.num(o, "pw", 0);
        power.setText(Ui.one(pw));
        String st = Ui.chargingState(Ui.str(o, "status", "Unknown"));
        boolean charging = "正在充电".equals(st) || "已充满".equals(st) || pw > 0.4;
        powerRow.setVisibility(charging ? View.VISIBLE : View.GONE);
        chartCard.setVisibility(charging ? View.VISIBLE : View.GONE);
        state.setText(st);
        state.setTextColor(charging ? Ui.GREEN : Ui.GOLD);
        state.setBackground(Ui.bg(charging ? 0x227FBF9A : 0x22D8B46A, 8, host));

        double ibat = Math.abs(Ui.num(o, "ibat", 0));
        current.setText(ibat > 0 ? String.format(java.util.Locale.US, "%.0f mA", ibat) : "—");
        double vbat = Ui.num(o, "vbat", 0) / 1000.0;
        voltage.setText(vbat > 0.1 ? Ui.one(vbat) + " V" : "—");

        int socVal = Ui.integer(o, "soc", 0);
        soc.setText(socVal > 0 ? socVal + "%" : "—");
        socProgress.setProgress(Math.max(0, Math.min(100, socVal)));
        socBarText.setText(socVal > 0 ? "电池电量 " + socVal + "%" : "电池电量 —");

        String tc = Ui.str(o, "tempC", "");
        tempSys.setText(tc.length() > 0 && !"0.0".equals(tc) ? tc + "℃" : "—");
        double rt = Ui.num(o, "realTemp", -1);
        if (rt > 0 && rt < 700) rt = rt / 10.0;
        tempReal.setText(rt > 0 ? Ui.one(rt) + "℃" : "—");
        int tpoff = Ui.integer(o, "tpoffActive", 0);
        tempNote.setText(tpoff == 1 ? "伪装中" : "未伪装");
        tempNote.setTextColor(tpoff == 1 ? Ui.GOLD : Ui.DIM);

        boolean on = Ui.integer(o, "daemon", 0) == 1;
        daemon.setText(on ? "运行中" : "未运行");
        daemon.setTextColor(on ? Ui.GREEN : Ui.RED);
        daemonDot.setTextColor(on ? Ui.GREEN : Ui.RED);

        mode.setText(Ui.clean(Ui.str(o, "modeName", "—")));
        double up = Ui.num(o, "effTUp", 0);
        limit.setText(up > 0 ? Ui.one(up / 10.0) + "℃" : "—");
        double cw = Ui.num(o, "effPwrCap", 0);
        cap.setText(cw > 0 ? Ui.one(cw) + " W" : "不限");

        if (charging) chart.add((float) Math.max(0, pw));
    }

    private void loadLog() {
        if (logBusy) return;
        logBusy = true;
        Api.call(host, "act=log&n=6", o -> {
            logBusy = false;
            if (o == null || o.optInt("ok", 0) != 1) return;
            String body = Ui.clean(o.optString("data", o.optString("log", ""))).trim();
            log.setText(body.length() == 0 ? "暂无日志" : body);
        });
    }
}
