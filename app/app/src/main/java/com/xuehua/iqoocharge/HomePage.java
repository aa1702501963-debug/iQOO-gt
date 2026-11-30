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
import android.widget.SeekBar;
import android.widget.Switch;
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
    private Switch daemonSwitch;
    private boolean suppressDaemon;
    private final TextView mode;
    private final TextView limit;
    private final TextView cap;
    private final TextView log;
    private final ProgressBar socProgress;
    private final PowerChartView chart;
    private TextView currentMeta;
    private TextView maxMeta;
    private TextView avgMeta;
    private LinearLayout limitCard;
    private SeekBar limitSeek;
    private TextView limitValue;
    private TextView limitState;
    private Switch limitSwitch;
    private boolean limitSuppress;
    private boolean limitApplying;
    private int limitLast = -1;
    private boolean wasCharging;
    private static final int LIMIT_MIN = 50;
    private static final int LIMIT_MAX = 100;
    private static final int LIMIT_STEP = 5;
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
        setPadding(Ui.dp(host, 16), Ui.dp(host, 6), Ui.dp(host, 16), Ui.dp(host, 108));

        LinearLayout content = Ui.col(host);
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // 功率主卡
        LinearLayout hero = Ui.card(host);
        hero.setBackground(Ui.stroke(Ui.dark ? 0xFF0B1B32 : 0xCCFFFFFF, 20, 0x337FBF9A, 1, host));
        LinearLayout heroHead = Ui.row(host);
        LinearLayout heroTitle = Ui.col(host);
        heroTitle.addView(Ui.tv(host, "功率监测", 15, Ui.TEXT, true));
        heroTitle.addView(Ui.tv(host, "当前充电功率", 10.5f, Ui.MUTED, false));
        heroHead.addView(heroTitle, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView daemonLabel = Ui.tv(host, "保护进程", 10.5f, Ui.MUTED, true);
        daemonSwitch = new Switch(host);
        daemonSwitch.setChecked(false);
        daemonSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (suppressDaemon) return;
            host.action(checked ? "act=daemon&v=start" : "act=daemon&v=stop",
                    checked ? "保护进程已启动" : "保护进程已停止", host::refreshNow);
        });
        heroHead.addView(daemonLabel);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dLp.leftMargin = Ui.dp(host, 4);
        heroHead.addView(daemonSwitch, dLp);
        Ui.add(hero, heroHead, 0, 0, 0, 6);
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
        Ui.add(chartCard, chartHead, 0, 0, 0, 6);
        chart = new PowerChartView(host);
        LinearLayout.LayoutParams chartLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(host, 150));
        chartCard.addView(chart, chartLp);

        LinearLayout metaRow = Ui.row(host);
        currentMeta = chartMeta(metaRow, "实时", Ui.GREEN);
        maxMeta = chartMeta(metaRow, "最高", Ui.GOLD);
        avgMeta = chartMeta(metaRow, "平均", Ui.BLUE);
        Ui.add(chartCard, metaRow, 0, 8, 0, 0);
        Ui.add(content, chartCard, 0, 0, 0, 12);

        // 充电上限
        limitCard = Ui.card(host);
        LinearLayout limitHead = Ui.row(host);
        LinearLayout limitTitle = Ui.col(host);
        limitTitle.addView(Ui.tv(host, "充电上限", 15, Ui.TEXT, true));
        limitTitle.addView(Ui.tv(host, "充到设定电量自动停充", 10, Ui.MUTED, false));
        limitHead.addView(limitTitle, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        limitSwitch = new Switch(host);
        limitHead.addView(limitSwitch);
        Ui.add(limitCard, limitHead, 0, 0, 0, 4);

        LinearLayout limitBody = Ui.row(host);
        limitValue = Ui.tv(host, "—", 34, Ui.GREEN, true);
        limitBody.addView(limitValue);
        limitState = Ui.tv(host, "", 10.5f, Ui.MUTED, false);
        LinearLayout.LayoutParams lslp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        lslp.leftMargin = Ui.dp(host, 12);
        limitBody.addView(limitState, lslp);
        Ui.add(limitCard, limitBody, 0, 2, 0, 4);

        limitSeek = new SeekBar(host);
        limitSeek.setMax((LIMIT_MAX - LIMIT_MIN) / LIMIT_STEP);
        limitSeek.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.GREEN));
        limitSeek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x22FFFFFF));
        limitSeek.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.GREEN));
        Ui.add(limitCard, limitSeek, 0, 0, 0, 0);
        Ui.add(limitCard, Ui.tv(host, "拔掉充电器再插上会重新判断，低于上限就继续充",
                9.5f, Ui.DIM, false), 0, 2, 0, 0);
        Ui.add(content, limitCard, 0, 0, 0, 12);

        limitSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                int v = LIMIT_MIN + progress * LIMIT_STEP;
                if (fromUser) {
                    limitValue.setText(v + "%");
                    limitState.setText("松手后生效");
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                applyLimit(LIMIT_MIN + bar.getProgress() * LIMIT_STEP);
            }
        });
        limitSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (limitSuppress) return;
            if (checked) {
                int v = limitLast >= LIMIT_MIN ? limitLast : 80;
                applyLimit(v);
            } else {
                applyLimit(0);
            }
        });

        // 温度
        LinearLayout tempCard = Ui.card(host);
        LinearLayout tempHead = Ui.row(host);
        LinearLayout tempTitle = Ui.col(host);
        tempTitle.addView(Ui.tv(host, "温度", 15, Ui.TEXT, true));
        tempNote = Ui.tv(host, "", 10, Ui.DIM, false);
        tempTitle.addView(tempNote);
        tempHead.addView(tempTitle, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        android.widget.ImageView tempEntry = Ui.icon(host, R.drawable.ic_thermo, 24, Ui.GOLD);
        tempEntry.setPadding(Ui.dp(host, 4), Ui.dp(host, 4), Ui.dp(host, 4), Ui.dp(host, 4));
        tempEntry.setClickable(true);
        tempEntry.setFocusable(true);
        tempEntry.setOnClickListener(v -> host.showTempDialog());
        tempHead.addView(tempEntry);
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
        protectHead.addView(Ui.icon(host, R.drawable.ic_shield, 22, Ui.GOLD));
        TextView protectTitle = Ui.tv(host, "保护策略", 15, Ui.TEXT, true);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        pLp.leftMargin = Ui.dp(host, 10);
        protectHead.addView(protectTitle, pLp);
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

    private TextView chartMeta(LinearLayout row, String label, int color) {
        LinearLayout col = Ui.col(host);
        col.setGravity(Gravity.CENTER);
        TextView value = Ui.tv(host, "—", 14, color, true);
        value.setGravity(Gravity.CENTER);
        col.addView(value);
        col.addView(Ui.tv(host, label, 9.5f, Ui.DIM, false));
        row.addView(col, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return value;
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
        String st = Ui.chargingState(Ui.str(o, "status", "Unknown"));
        // 未充电时不显示功率和曲线（只认充电状态，不看电流读数）
        boolean charging = "正在充电".equals(st);
        int powerVisibility = charging ? View.VISIBLE : View.GONE;
        if (powerRow.getVisibility() != powerVisibility) powerRow.setVisibility(powerVisibility);
        if (chartCard.getVisibility() != powerVisibility) chartCard.setVisibility(powerVisibility);
        if (charging && !wasCharging) chart.reset();
        wasCharging = charging;
        Ui.setTextIfChanged(power, Ui.one(pw));
        Ui.setTextIfChanged(state, st);
        state.setTextColor(charging ? Ui.GREEN : Ui.GOLD);
        state.setBackground(Ui.bg(charging ? 0x227FBF9A : 0x22D8B46A, 8, host));

        double ibat = Math.abs(Ui.num(o, "ibat", 0));
        Ui.setTextIfChanged(current, ibat > 0
                ? String.format(java.util.Locale.US, "%.0f mA", ibat) : "—");
        double vbat = Ui.num(o, "vbat", 0) / 1000.0;
        Ui.setTextIfChanged(voltage, vbat > 0.1 ? Ui.one(vbat) + " V" : "—");

        int socVal = Ui.integer(o, "soc", 0);
        Ui.setTextIfChanged(soc, socVal > 0 ? socVal + "%" : "—");
        socProgress.setProgress(Math.max(0, Math.min(100, socVal)));
        Ui.setTextIfChanged(socBarText, socVal > 0 ? "电池电量 " + socVal + "%" : "电池电量 —");

        String tc = Ui.str(o, "tempC", "");
        Ui.setTextIfChanged(tempSys, tc.length() > 0 && !"0.0".equals(tc) ? tc + "℃" : "—");
        double rt = Ui.num(o, "realTemp", -1);
        if (rt > 0 && rt < 700) rt = rt / 10.0;
        Ui.setTextIfChanged(tempReal, rt > 0 ? Ui.one(rt) + "℃" : "—");
        int tpoff = Ui.integer(o, "tpoffActive", 0);
        Ui.setTextIfChanged(tempNote, tpoff == 1 ? "伪装中" : "未伪装");
        tempNote.setTextColor(tpoff == 1 ? Ui.GOLD : Ui.DIM);

        boolean on = Ui.integer(o, "daemon", 0) == 1;
        suppressDaemon = true;
        daemonSwitch.setChecked(on);
        suppressDaemon = false;

        Ui.setTextIfChanged(mode, Ui.clean(Ui.str(o, "modeName", "—")));
        double up = Ui.num(o, "effTUp", 0);
        Ui.setTextIfChanged(limit, up > 0 ? Ui.one(up / 10.0) + "℃" : "—");
        double cw = Ui.num(o, "effPwrCap", 0);
        Ui.setTextIfChanged(cap, cw > 0 ? Ui.one(cw) + " W" : "不限");

        if (charging && pw > 0.2) chart.add((float) pw);
        updateChartMeta();
        applyLimitStatus(o);
    }

    private void applyLimitStatus(JSONObject o) {
        int lim = Ui.integer(o, "socLimit", 0);
        if (lim < 0 || lim > 100) lim = 0;
        if (lim != limitLast && !limitApplying && !limitSeek.isPressed()) {
            limitLast = lim;
            limitSuppress = true;
            limitSwitch.setChecked(lim > 0);
            limitSuppress = false;
            limitSeek.setEnabled(lim > 0);
            if (lim > 0) {
                int prog = (lim - LIMIT_MIN) / LIMIT_STEP;
                limitSeek.setProgress(Math.max(0, Math.min(limitSeek.getMax(), prog)));
                limitValue.setText(lim + "%");
            } else {
                limitValue.setText("不限");
            }
        }
        if (lim > 0) {
            int socNow = Ui.integer(o, "soc", 0);
            boolean hold = Ui.integer(o, "socHold", 0) == 1;
            if (hold || socNow >= lim) {
                limitState.setText("已达 " + socNow + "%，已停充");
                limitState.setTextColor(Ui.GOLD);
            } else {
                limitState.setText("到 " + lim + "% 停止充电");
                limitState.setTextColor(Ui.MUTED);
            }
        } else {
            limitState.setText("未开启，一直充到满");
            limitState.setTextColor(Ui.MUTED);
        }
    }

    private void applyLimit(int v) {
        if (limitApplying) return;
        limitApplying = true;
        limitLast = v;
        limitSuppress = true;
        limitSwitch.setChecked(v > 0);
        limitSuppress = false;
        limitSeek.setEnabled(v > 0);
        if (v > 0) {
            limitSeek.setProgress((v - LIMIT_MIN) / LIMIT_STEP);
            limitValue.setText(v + "%");
            limitState.setText("正在写入…");
        } else {
            limitValue.setText("不限");
            limitState.setText("正在关闭…");
        }
        limitSeek.postDelayed(() -> limitApplying = false, 2500);
        host.action("act=soclimit&v=" + v,
                v > 0 ? ("充电到 " + v + "% 自动停") : "已关闭充电上限",
                () -> {
                    limitApplying = false;
                    host.refreshNow();
                });
    }

    private void updateChartMeta() {
        boolean empty = chart.latest() <= 0f && chart.max() <= 0f;
        Ui.setTextIfChanged(currentMeta, empty ? "—" : Ui.one(chart.latest()) + " W");
        Ui.setTextIfChanged(maxMeta, empty ? "—" : Ui.one(chart.max()) + " W");
        Ui.setTextIfChanged(avgMeta, empty ? "—" : Ui.one(chart.avg()) + " W");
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
