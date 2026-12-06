package com.iqoogt.app.ui;

import com.iqoogt.app.MainActivity;
import android.app.Activity;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 第 1 页：首页。
 * 结构照搬 WebUI：功率主卡 → 温度卡 → 曲线卡 → 日志卡。
 */
public class HomePage {

    private final Activity act;
    private LinearLayout root;

    /* 主卡 */
    private TextView pill, ringPw, ringApprox;
    private RingView ring;
    private TextView sSoc, sTemp, sIbat, sVbat;
    private TextView effLine;
    private TextView chipLimit, chipUpper, chipDaemon;
    private TextView warnBox, updBar;

    /* 温度卡 */
    private TextView tpHead, tBatt, tReal, tUp, tDown, tHard, tFake, tRealHint, tpMount;

    /* 曲线卡 */
    private ChartView chart;
    private TextView chartState, recBtn, recNote, recViewBtn, recZoomBtn;
    private LinearLayout recWinRow;
    private android.widget.SeekBar recWinBar;
    private long recZoomSpan = 0;      // 0 = 看整段记录；>0 = 只看这么多毫秒的窗口
    private float recWinPos = 0f;       // 窗口在整段里的位置 0..1
    private TextView mPin, mMax, mAvg, mSoc0, mSoc1;

    /* 日志卡 */
    private TextView logBox;

    /* 数据 */
    private final List<ChartView.Sample> live = new ArrayList<>();
    private final List<ChartView.Sample> rec = new ArrayList<>();
    private boolean recActive = false;
    private boolean recView = false;
    private long recStart = 0, recEnd = 0, lastChargeAt = 0;
    private JSONObject lastO;

    public HomePage(Activity a) { this.act = a; }

    public View build() {
        ScrollView sv = new ScrollView(act);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);
        sv.setClipToPadding(false);

        root = Ui.vbox(act);
        int pad = Theme.dp(act, Theme.PAD_PAGE);
        root.setPadding(pad, Theme.dp(act, 4), pad, Theme.dp(act, 92));
        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        buildUpdateBar();
        buildHero();
        buildTempCard();
        buildChartCard();
        buildLogCard();
        return sv;
    }

    /* ================= 更新条 ================= */

    private void buildUpdateBar() {
        updBar = Ui.tv(act, "", Theme.FS_TINY, Theme.FG2);
        updBar.setBackground(Ui.roundRect(Theme.PRIMARY_S, Theme.R_SMALL));
        Ui.pad(updBar, act, 12, 10, 12, 10);
        updBar.setVisibility(View.GONE);
        updBar.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { Panels.openUpdate(act); }
        });
        LinearLayout.LayoutParams lp = Ui.matchWrap();
        lp.bottomMargin = Theme.dp(act, 10);
        root.addView(updBar, lp);
    }

    public void setUpdates(String latest, String note) {
        if (updBar == null) return;
        if (latest == null || latest.length() == 0) {
            updBar.setVisibility(View.GONE);
            return;
        }
        updBar.setText("发现新版本 " + latest + (note == null ? "" : " · " + note) + "　查看 ›");
        updBar.setVisibility(View.VISIBLE);
    }

    /* ================= 主卡 ================= */

    private void buildHero() {
        LinearLayout card = Ui.card(act);
        LinearLayout.LayoutParams clp = Ui.matchWrap();
        clp.bottomMargin = Theme.dp(act, 12);
        root.addView(card, clp);

        /* 顶行：状态 pill + 刷新说明 */
        LinearLayout top = Ui.hbox(act);
        pill = Ui.pill(act, "读取中…", Theme.IDLE, Theme.IDLE_S);
        top.addView(pill);
        TextView hint = Ui.tv(act, "每 3 秒刷新", Theme.FS_TINY, Theme.FG3);
        hint.setGravity(Gravity.END);
        top.addView(hint, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(top);

        /* 环形 + 中心 */
        FrameLayout ringBox = new FrameLayout(act);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(act, 196));
        rlp.topMargin = Theme.dp(act, 4);
        card.addView(ringBox, rlp);

        ring = new RingView(act);
        FrameLayout.LayoutParams ringLp = new FrameLayout.LayoutParams(
                Theme.dp(act, 190), Theme.dp(act, 190));
        ringLp.gravity = Gravity.CENTER;
        ringBox.addView(ring, ringLp);

        LinearLayout center = Ui.vbox(act);
        center.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams cLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        ringBox.addView(center, cLp);

        LinearLayout pwRow = Ui.hbox(act);
        pwRow.setGravity(Gravity.CENTER);
        ringPw = Ui.num(act, "—", 40f, Theme.FG);
        pwRow.addView(ringPw);
        TextView unit = Ui.tv(act, "W", 15f, Theme.FG3);
        unit.setTypeface(Theme.bold());
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ulp.leftMargin = Theme.dp(act, 3);
        ulp.bottomMargin = Theme.dp(act, 7);
        pwRow.addView(unit, ulp);
        ringApprox = Ui.tv(act, "≈", 13f, Theme.WARN);
        ringApprox.setTypeface(Theme.bold());
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.leftMargin = Theme.dp(act, 2);
        alp.bottomMargin = Theme.dp(act, 9);
        ringApprox.setVisibility(View.GONE);
        pwRow.addView(ringApprox, alp);
        center.addView(pwRow);

        TextView lbl = Ui.tv(act, "充电功率", Theme.FS_TINY, Theme.FG3);
        lbl.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = Theme.dp(act, 3);
        center.addView(lbl, llp);

        /* 4 格统计 */
        LinearLayout grid = Ui.hbox(act);
        LinearLayout.LayoutParams glp = Ui.matchWrap();
        glp.topMargin = Theme.dp(act, 6);
        card.addView(grid, glp);
        sSoc = addStat(grid, "剩余电量", "%", 0);
        sTemp = addStat(grid, "电池温度", "℃", 1);
        sIbat = addStat(grid, "电池电流", "mA", 2);
        sVbat = addStat(grid, "电池电压", "V", 3);

        /* 策略行 */
        effLine = Ui.tv(act, "正在读取当前策略…", Theme.FS_TINY, Theme.FG2);
        effLine.setBackground(Ui.glassRect(Theme.CARD_SUB, Theme.R_SMALL));
        Ui.pad(effLine, act, 11, 9, 11, 9);
        LinearLayout.LayoutParams elp = Ui.matchWrap();
        elp.topMargin = Theme.dp(act, 10);
        card.addView(effLine, elp);

        /* 3 个 chip */
        LinearLayout chips = Ui.hbox(act);
        LinearLayout.LayoutParams chlp = Ui.matchWrap();
        chlp.topMargin = Theme.dp(act, 9);
        card.addView(chips, chlp);
        chipLimit = addChip(chips, "本次上限", 0);
        chipUpper = addChip(chips, "原厂上限", 1);
        chipDaemon = addChip(chips, "保护进程", 2);

        /* 警告框 */
        warnBox = Ui.tv(act, "", Theme.FS_TINY, Theme.WARN);
        warnBox.setBackground(Ui.roundRect(Theme.WARN_S, Theme.R_SMALL));
        Ui.pad(warnBox, act, 11, 9, 11, 9);
        warnBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams wlp = Ui.matchWrap();
        wlp.topMargin = Theme.dp(act, 9);
        card.addView(warnBox, wlp);
    }

    private TextView addStat(LinearLayout parent, String label, String unit, int idx) {
        LinearLayout box = Ui.vbox(act);
        box.setGravity(Gravity.CENTER);
        box.setBackground(Ui.glassRect(Theme.CARD_SUB, Theme.R_SMALL));
        Ui.pad(box, act, 2, 9, 2, 8);

        TextView v = Ui.num(act, "—", 18f, Theme.FG);
        v.setGravity(Gravity.CENTER);
        box.addView(v);

        TextView l = Ui.tv(act, label + " " + unit, 10f, Theme.FG3);
        l.setGravity(Gravity.CENTER);
        l.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Theme.dp(act, 2);
        box.addView(l, lp);

        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (idx > 0) blp.leftMargin = Theme.dp(act, 7);
        parent.addView(box, blp);
        return v;
    }

    private TextView addChip(LinearLayout parent, String label, int idx) {
        LinearLayout box = Ui.hbox(act);
        box.setBackground(Ui.glassRect(Theme.CARD_SUB, Theme.R_SMALL));
        Ui.pad(box, act, 9, 7, 9, 7);
        TextView l = Ui.tv(act, label, 10.5f, Theme.FG3);
        box.addView(l);
        TextView v = Ui.tvb(act, "—", 12f, Theme.FG);
        v.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Theme.dp(act, 5);
        box.addView(v, lp);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (idx > 0) blp.leftMargin = Theme.dp(act, 7);
        parent.addView(box, blp);
        return v;
    }

    /* ================= 温度卡 ================= */

    private void buildTempCard() {
        TextView[] sub = new TextView[1];
        LinearLayout card = Ui.cardTitled(act, "温度", sub);
        tpHead = sub[0];
        tpHead.setText("读取中…");

        LinearLayout row1 = Ui.hbox(act);
        LinearLayout row2 = Ui.hbox(act);
        LinearLayout.LayoutParams r1lp = Ui.matchWrap();
        r1lp.topMargin = Theme.dp(act, 8);
        card.addView(row1, r1lp);
        LinearLayout.LayoutParams r2lp = Ui.matchWrap();
        r2lp.topMargin = Theme.dp(act, 7);
        card.addView(row2, r2lp);

        tBatt = addTempCell(row1, "电池温度", 0);
        tReal = addTempCell(row1, "真实温度", 1);
        tUp = addTempCell(row1, "停充线", 2);
        tDown = addTempCell(row2, "恢复线", 0);
        tHard = addTempCell(row2, "硬停线", 1);
        tFake = addTempCell(row2, "伪装目标", 2);

        tRealHint = Ui.note(act, "未开温度伪装时，真实温度直接取电池读数。");
        LinearLayout.LayoutParams hlp = Ui.matchWrap();
        hlp.topMargin = Theme.dp(act, 8);
        card.addView(tRealHint, hlp);

        TextView safe = Ui.btnSmall(act, "强制还原温度");
        safe.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Api.call("tpsafe", new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        MainActivity.toast(err != null ? err : "已尝试还原温度挂载");
                    }
                });
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Theme.dp(act, 9);
        card.addView(safe, slp);

        tpMount = Ui.note(act, "");
        tpMount.setVisibility(View.GONE);
        LinearLayout.LayoutParams mlp = Ui.matchWrap();
        mlp.topMargin = Theme.dp(act, 7);
        card.addView(tpMount, mlp);

        LinearLayout.LayoutParams clp = Ui.matchWrap();
        clp.bottomMargin = Theme.dp(act, 12);
        root.addView(card, clp);
    }

    private TextView addTempCell(LinearLayout parent, String label, int idx) {
        LinearLayout box = Ui.vbox(act);
        box.setGravity(Gravity.CENTER);
        TextView l = Ui.tv(act, label, 10.5f, Theme.FG3);
        l.setGravity(Gravity.CENTER);
        box.addView(l);
        TextView v = Ui.num(act, "—", 15.5f, Theme.FG);
        v.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Theme.dp(act, 2);
        box.addView(v, lp);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (idx > 0) blp.leftMargin = Theme.dp(act, 6);
        parent.addView(box, blp);
        return v;
    }

    /* ================= 曲线卡 ================= */

    private void buildChartCard() {
        TextView[] sub = new TextView[1];
        LinearLayout card = Ui.cardTitled(act, "充电功率曲线", sub);
        chartState = sub[0];
        chartState.setText("最近 2 分钟");

        LinearLayout.LayoutParams clp = Ui.matchWrap();
        clp.topMargin = Theme.dp(act, 6);
        chart = new ChartView(act);
        chart.setMinimumHeight(Theme.dp(act, 170));
        card.addView(chart, clp);

        /* 图例 */
        LinearLayout legend = Ui.hbox(act);
        LinearLayout.LayoutParams llp = Ui.matchWrap();
        llp.topMargin = Theme.dp(act, 4);
        card.addView(legend, llp);
        addLegend(legend, Theme.CYAN, "充电功率", 0);
        addLegend(legend, Theme.ORANGE, "电池温度", 1);
        addLegend(legend, Theme.GREEN, "剩余电量", 2);

        /* 记录条 */
        LinearLayout recRow = Ui.hbox(act);
        LinearLayout.LayoutParams rlp = Ui.matchWrap();
        rlp.topMargin = Theme.dp(act, 8);
        card.addView(recRow, rlp);
        recBtn = Ui.btnSmall(act, "开始记录");
        recBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleRec(); }
        });
        recRow.addView(recBtn);

        recViewBtn = Ui.btnSmall(act, "回到实时");
        recViewBtn.setVisibility(View.GONE);
        recViewBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (rec.isEmpty()) return;
                recView = !recView;
                refreshRecUi();
                redrawChart();
            }
        });
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = Theme.dp(act, 8);
        recRow.addView(recViewBtn, vlp);

        recNote = Ui.tv(act, "点「开始记录」，手动结束，不限时长", Theme.FS_TINY, Theme.FG3);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nlp.leftMargin = Theme.dp(act, 9);
        recRow.addView(recNote, nlp);

        /* 记录窗口：整段太长时，可以只看局部并左右平移 */
        recWinRow = Ui.hbox(act);
        recWinRow.setVisibility(View.GONE);
        LinearLayout.LayoutParams wlp = Ui.matchWrap();
        wlp.topMargin = Theme.dp(act, 6);
        card.addView(recWinRow, wlp);
        recZoomBtn = Ui.btnSmall(act, "看局部");
        recZoomBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                recZoomSpan = recZoomSpan > 0 ? 0 : 180_000L;
                refreshRecUi();
                redrawChart();
            }
        });
        recWinRow.addView(recZoomBtn);
        recWinBar = new android.widget.SeekBar(act);
        recWinBar.setMax(1000);
        recWinBar.setProgress(1000);
        try {
            recWinBar.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme.PRIMARY));
            recWinBar.setThumbTintList(android.content.res.ColorStateList.valueOf(Theme.PRIMARY));
        } catch (Throwable ignored) { }
        recWinBar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar sb, int p, boolean u) {
                if (!u) return;
                recWinPos = p / 1000f;
                redrawChart();
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar sb) { }
            @Override public void onStopTrackingTouch(android.widget.SeekBar sb) { }
        });
        LinearLayout.LayoutParams wblp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wblp.leftMargin = Theme.dp(act, 8);
        recWinRow.addView(recWinBar, wblp);

        /* 5 个指标 */
        LinearLayout meta = Ui.hbox(act);
        LinearLayout.LayoutParams mlp = Ui.matchWrap();
        mlp.topMargin = Theme.dp(act, 9);
        card.addView(meta, mlp);
        mPin = addMetric(meta, "当前", 0);
        mMax = addMetric(meta, "峰值", 1);
        mAvg = addMetric(meta, "平均", 2);
        mSoc0 = addMetric(meta, "开始电量", 3);
        mSoc1 = addMetric(meta, "结束电量", 4);

        LinearLayout.LayoutParams chartLp = Ui.matchWrap();
        chartLp.bottomMargin = Theme.dp(act, 12);
        root.addView(card, chartLp);
    }

    private void addLegend(LinearLayout parent, int color, String text, int idx) {
        LinearLayout box = Ui.hbox(act);
        View dot = new View(act);
        dot.setBackground(Ui.roundRect(color, Theme.R_PILL));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                Theme.dp(act, 8), Theme.dp(act, 8));
        dlp.rightMargin = Theme.dp(act, 5);
        box.addView(dot, dlp);
        box.addView(Ui.tv(act, text, 10.5f, Theme.FG3));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (idx > 0) blp.leftMargin = Theme.dp(act, 6);
        parent.addView(box, blp);
    }

    private TextView addMetric(LinearLayout parent, String label, int idx) {
        LinearLayout box = Ui.vbox(act);
        TextView l = Ui.tv(act, label, 10f, Theme.FG3);
        box.addView(l);
        TextView v = Ui.tvb(act, "—", 12f, Theme.FG);
        v.setSingleLine(true);
        box.addView(v);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (idx > 0) blp.leftMargin = Theme.dp(act, 4);
        parent.addView(box, blp);
        return v;
    }

    /* ================= 日志卡 ================= */

    private void buildLogCard() {
        TextView[] sub = new TextView[1];
        LinearLayout card = Ui.cardTitled(act, "运行日志", sub);
        sub[0].setText("每 10 秒刷新");

        ScrollView sc = new ScrollView(act);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(act, 132));
        slp.topMargin = Theme.dp(act, 8);
        sc.setBackground(Ui.glassRect(Theme.CARD_SUB, Theme.R_SMALL));
        Ui.pad(sc, act, 10, 8, 10, 8);
        logBox = Ui.tv(act, "读取中…", 10.5f, Theme.FG2);
        logBox.setTypeface(Typeface.MONOSPACE);
        logBox.setLineSpacing(Theme.dp(act, 2), 1f);
        sc.addView(logBox);
        card.addView(sc, slp);

        TextView clear = Ui.btnSmall(act, "清空日志");
        clear.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Api.call("logclear", new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) MainActivity.toast(err);
                        else { setTextIf(logBox, "（已清空）"); MainActivity.toast("日志已清空"); }
                    }
                });
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Theme.dp(act, 8);
        card.addView(clear, clp);

        LinearLayout.LayoutParams blp = Ui.matchWrap();
        blp.bottomMargin = Theme.dp(act, 8);
        root.addView(card, blp);
    }

    /* ================= 记录逻辑 ================= */

    private void toggleRec() {
        if (recActive) {
            recActive = false;
            recView = true;
            recEnd = System.currentTimeMillis();
            setTextIf(recBtn, "开始记录");
            recBtn.setTextColor(Theme.FG2);
            setTextIf(recNote, "记录结束：" + Fmt.dur(recEnd - recStart) + "，可查看整段曲线");
            redrawChart();
            return;
        }
        if (live.isEmpty()) {
            MainActivity.toast("插上充电器、有充电功率后再开始记录");
            return;
        }
        rec.clear();
        rec.addAll(live);
        /* 记录里预填了最近 2 分钟的旧样本：起点必须取最老样本的时间，
           否则这些点全落在图表左边界外，结束记录时只看得到一小段 */
        recStart = rec.isEmpty() ? System.currentTimeMillis() : rec.get(0).t;
        recEnd = 0;
        recActive = true;
        recView = true;
        setTextIf(recBtn, "结束记录");
        recBtn.setTextColor(Theme.ERR);
        MainActivity.toast("开始记录，点「结束记录」停止");
        redrawChart();
    }

    private void redrawChart() {
        boolean showRec = (recActive || recView) && !rec.isEmpty();
        if (showRec) {
            long t0 = recStart;
            long t1 = recActive ? System.currentTimeMillis() : recEnd;
            /* 双保险：窗口永远罩住全部样本 */
            t0 = Math.min(t0, rec.get(0).t);
            t1 = Math.max(t1, rec.get(rec.size() - 1).t);
            if (t1 <= t0) t1 = t0 + 1000;
            long span = t1 - t0;
            if (recZoomSpan > 0 && span > recZoomSpan) {
                long start = t0 + (long) ((span - recZoomSpan) * recWinPos);
                t0 = start;
                t1 = start + recZoomSpan;
            }
            chart.setRecord(rec, t0, t1);
            String base = recActive ? "记录中 · 不限时长" : "本次记录 · " + Fmt.dur(recEnd - recStart);
            setTextIf(chartState, recZoomSpan > 0 ? base + " · 局部" : base + " · 全部");
            updateMetrics(rec);
        } else {
            chart.setLive(live);
            setTextIf(chartState, "最近 2 分钟");
            updateMetrics(live);
        }
        refreshRecUi();
    }

    /** 「查看记录 / 回到实时」与窗口控件的可见性和文案 */
    private void refreshRecUi() {
        if (recViewBtn != null) {
            boolean has = !rec.isEmpty();
            recViewBtn.setVisibility(has ? View.VISIBLE : View.GONE);
            setTextIf(recViewBtn, recView ? "回到实时" : "查看记录");
        }
        if (recWinRow != null) {
            boolean show = recView && rec.size() > 40;
            recWinRow.setVisibility(show ? View.VISIBLE : View.GONE);
            if (recZoomBtn != null) setTextIf(recZoomBtn, recZoomSpan > 0 ? "看全部" : "看局部");
            if (recWinBar != null) {
                int want = Math.round(recWinPos * 1000f);
                if (recWinBar.getProgress() != want) recWinBar.setProgress(want);
            }
        }
    }

    private void updateMetrics(List<ChartView.Sample> d) {
        double max = 0, sum = 0, tSum = 0;
        int n = 0, tn = 0;
        double soc0 = Double.NaN, soc1 = Double.NaN;
        for (int i = 0; i < d.size(); i++) {
            ChartView.Sample s = d.get(i);
            if (!Double.isNaN(s.pw)) { if (s.pw > max) max = s.pw; sum += s.pw; n++; }
            if (!Double.isNaN(s.temp)) { tSum += s.temp; tn++; }
            if (!Double.isNaN(s.soc)) { if (Double.isNaN(soc0)) soc0 = s.soc; soc1 = s.soc; }
        }
        ChartView.Sample last = d.isEmpty() ? null : d.get(d.size() - 1);
        String pin = last == null ? "—" : (Fmt.f1(last.pw) + "W");
        if (last != null && Fmt.powerApprox(lastO)) pin += " ≈";
        setTextIf(mPin, pin);
        setTextIf(mMax, max > 0 ? Fmt.f1(max) + "W" : "—");
        setTextIf(mAvg, n > 0 ? Fmt.f1(sum / n) + "W" : "—");
        setTextIf(mSoc0, Double.isNaN(soc0) ? "—" : (Math.round(soc0) + "%"));
        setTextIf(mSoc1, Double.isNaN(soc1) ? "—" : (Math.round(soc1) + "%"));
    }

    /* ================= 绑定状态 ================= */

    public void bind(JSONObject o) {
        if (o == null) return;
        lastO = o;

        double pw = Fmt.chgPower(o);
        setTextIf(ringPw, pw > 0.05 ? Fmt.f1(pw) : "0.0");
        ring.setPower(pw);
        ring.setBreathing(pw > 0.2);   // 有功率才呼吸，没在充就停掉动画
        ringApprox.setVisibility(Fmt.powerApprox(o) && pw > 0.2 ? View.VISIBLE : View.GONE);

        setTextIf(sSoc, Api.i(o, "soc", -1) >= 0 ? String.valueOf(Api.i(o, "soc", 0)) : "—");
        setTextIf(sTemp, Fmt.temp(Api.i(o, "temp", 0)));
        int ibat = Api.i(o, "ibat", 0);
        setTextIf(sIbat, String.valueOf(Math.abs(ibat)));
        int vbat = Api.i(o, "vbat", 0);
        setTextIf(sVbat, vbat > 0 ? String.format(java.util.Locale.US, "%.2f", vbat / 1000.0) : "—");

        /* 状态牌 */
        String st = Api.s(o, "status", "");
        String txt; int fg, bg;
        if ("Charging".equals(st)) { txt = "正在充电"; fg = Theme.OK; bg = Theme.OK_S; }
        else if ("Full".equals(st)) { txt = "已充满"; fg = Theme.PRIMARY; bg = Theme.PRIMARY_S; }
        else if ("Discharging".equals(st)) { txt = "正在放电"; fg = Theme.WARN; bg = Theme.WARN_S; }
        else { txt = st.length() == 0 ? "待机" : st; fg = Theme.IDLE; bg = Theme.IDLE_S; }
        if (!txt.contentEquals(pill.getText())) pill.setText(txt);
        pillStyleIf(pill, fg, bg);

        /* 上限 / 原厂 / 守护 */
        int lim = Api.i(o, "socLimit", 0);
        if (lim != 0 && (lim < 50 || lim > 100)) lim = 0;
        boolean hold = Api.i(o, "socHold", 0) == 1;
        setTextIf(chipLimit, lim > 0 ? (hold ? "已到 " + lim + "%" : lim + "%") : "未开启");
        int up = Api.i(o, "upper", 0);
        int orig = Api.i(o, "origUpper", 0);
        setTextIf(chipUpper, up > 0 ? (up + "%" + (orig > 0 && up != orig ? " / " + orig + "%" : "")) : "—");
        setTextIf(chipDaemon, Api.i(o, "daemon", 0) == 1 ? "运行中" : "已停止");

        /* 生效策略 */
        int m = Api.i(o, "mode", 4);
        int effT = Api.i(o, "effTUp", 0);
        int effP = Api.i(o, "effPwrCap", 0);
        if (m == 4) {
            setTextIf(effLine, "正在生效：原厂策略（模块不介入，电流与停充全由手机决定）");
        } else if (m == 6) {
            int p200 = Api.i(o, "p200w", 200);
            int cal = Api.i(o, "p200cal", 0);
            if (cal < 85 || cal > 100) { cal = 93; }
            int batt = (int) Math.round(p200 * cal / 100.0);
            int vm = Api.i(o, "vbat", 0);
            int ma = vm > 0 ? (int) Math.round(batt * 1000000.0 / vm) : 0;
            if (ma > 56000) { ma = 56000; }
            setTextIf(effLine, "正在生效：200W专用 口侧 " + p200 + "W / 电池侧 " + batt + "W"
                    + (ma > 0 ? " · 约 " + ma + "mA" : "")
                    + " · " + (effT > 0 ? Fmt.temp(effT) + "℃" : "不限") + " 停充");
        } else {
            String s = "正在生效：" + (effT > 0 ? Fmt.temp(effT) + "℃" : "不限") + " 停充 · "
                    + (effP > 0 ? effP + "W" : "不限") + " 功率上限";
            int forceW = Api.i(o, "cusForceW", 0);
            if (m == 3 && forceW > 0 && Api.i(o, "cusForceMax", 0) != 1) s += " · 强制功率 " + forceW + "W";
            int boostW = Api.i(o, "boostW", 0);
            if (boostW == 0) boostW = Api.i(o, "cusBoostW", 0);
            if (m == 3 && Api.i(o, "boostActive", 0) == 1 && boostW > 0) s += " · 温度冲刺 " + boostW + "W";
            setTextIf(effLine, s);
        }

        /* 温度卡 */
        setTextIf(tBatt, Fmt.temp(Api.i(o, "temp", 0)));
        int rt = Api.i(o, "realTemp", -1);
        setTextIf(tReal, rt >= 0 ? Fmt.temp(rt) : "—");
        setTextIf(tUp, Fmt.tempOrDash(o, "effTUp"));
        setTextIf(tDown, Fmt.tempOrDash(o, "effTDown"));
        setTextIf(tHard, Fmt.tempOrDash(o, "hardT"));
        if (Api.i(o, "tempFake", 0) > 0) {
            setTextIf(tFake, Fmt.temp(Api.i(o, "tempFake", 0)));
        }
        setTextIf(tRealHint, Api.i(o, "tpoffActive", 0) == 1
                ? "温度伪装已开，真实温度取未伪装的热区传感器。"
                : "未开温度伪装时，真实温度直接取电池读数。");

        /* 挂载残留说明 */
        int tm = Api.i(o, "tempMount", 0);
        boolean pass = Api.i(o, "tempPass", 0) == 1;
        if (Api.i(o, "tpoffActive", 0) == 1) {
            tpMount.setVisibility(View.GONE);
        } else if (tm > 0 && pass) {
            tpMount.setText("温度节点：兼容模式（挂载没卸掉，读数已跟随真实温度）");
            tpMount.setVisibility(View.VISIBLE);
        } else if (tm > 0) {
            tpMount.setText("温度节点：检测到 " + tm + " 处残留挂载，温度可能还是假值");
            tpMount.setVisibility(View.VISIBLE);
        } else {
            tpMount.setText("温度节点：干净（没有残留挂载）");
            tpMount.setVisibility(View.VISIBLE);
        }

        /* 警告 */
        StringBuilder w = new StringBuilder();
        if (Api.i(o, "tpoffActive", 0) == 1 && rt >= 0) {
            append(w, "温度伪装开着：界面读数已伪装，控温仍按真实温度 " + Fmt.temp(rt) + "℃ 判断。");
        }
        if (hold && lim > 0) {
            append(w, "已达到本次充电上限，模块已暂停充电；关闭上限或重新插拔充电器后恢复。");
            if (Api.i(o, "direct", 0) == 1 && Api.i(o, "hardT", 0) > 0 && rt >= Api.i(o, "hardT", 0)) {
                append(w, "同时温度已到硬停线（" + Fmt.temp(Api.i(o, "hardT", 0)) + "℃），关掉上限也不会立刻恢复充电。");
            }
        } else if (Api.i(o, "direct", 0) == 1) {
            append(w, "温度到线，模块已暂停充电降温；温度降下来会自动恢复。");
        }
        if (m != 4 && Api.i(o, "daemon", 1) != 1) {
            append(w, "保护进程没在运行，温度保护不会生效；去「参数 → 高级工具」启动。");
        }
        if (tm > 0 && Api.i(o, "tpoffActive", 0) != 1 && !pass) {
            append(w, "检测到 " + tm + " 处温度伪装挂载残留（开关显示未开启），当前温度可能不是实际值。点温度卡里的「强制还原温度」。");
        }
        if (w.length() > 0) {
            warnBox.setText(w.toString());
            warnBox.setVisibility(View.VISIBLE);
        } else {
            warnBox.setVisibility(View.GONE);
        }

        /* 曲线采样 */
        pushSample(o, pw);
    }

    private void pushSample(JSONObject o, double pw) {
        String st = Api.s(o, "status", "");
        boolean charging = ("Charging".equals(st) || "Full".equals(st)) && pw > 0.2
                && Api.i(o, "socHold", 0) != 1;
        if (!charging) {
            if (recActive && lastChargeAt > 0 && System.currentTimeMillis() - lastChargeAt > 5000) {
                recActive = false;
                recView = true;
                recEnd = lastChargeAt;
                setTextIf(recBtn, "开始记录");
                recBtn.setTextColor(Theme.FG2);
                setTextIf(recNote, "充电结束，记录已自动停止：" + Fmt.dur(recEnd - recStart));
                redrawChart();
            }
            return;
        }
        lastChargeAt = System.currentTimeMillis();
        int rt = Api.i(o, "realTemp", -1);
        ChartView.Sample s = new ChartView.Sample(
                lastChargeAt, pw,
                rt >= 0 ? rt / 10.0 : Double.NaN,
                Api.i(o, "soc", -1) >= 0 ? Api.i(o, "soc", 0) : Double.NaN);
        live.add(s);
        while (live.size() > 40) live.remove(0);   // 3 秒一个点 → 2 分钟
        if (recActive) {
            rec.add(s);
            setTextIf(recNote, "记录中 " + Fmt.dur(System.currentTimeMillis() - recStart)
                    + " · 拔线/停充 5 秒后自动结束");
        }
        redrawChart();
    }

    public void bindTp(JSONObject tp) {
        if (tp == null) return;
        int on = 0;
        org.json.JSONArray zs = tp.optJSONArray("zones");
        if (zs != null) {
            for (int i = 0; i < zs.length(); i++) {
                JSONObject z = zs.optJSONObject(i);
                if (z != null && z.optInt("on", 0) == 1) on++;
            }
        }
        setTextIf(tpHead, on > 0 ? "已开启" : "未开启");

        /* 伪装目标：从 zones 里的 batt 取 */
        String fake = "—";
        if (zs != null) {
            for (int i = 0; i < zs.length(); i++) {
                JSONObject z = zs.optJSONObject(i);
                if (z == null) continue;
                String zn = Api.s(z, "z", Api.s(z, "zone", ""));
                if ("batt".equals(zn) && Api.i(z, "on", 0) == 1) {
                    int t = Api.i(z, "t", 0);
                    if (t > 0) fake = Fmt.temp(t);
                }
            }
        }
        setTextIf(tFake, fake);
    }

    public void bindLog(String text) {
        if (logBox == null) return;
        String t = (text == null || text.length() == 0) ? "（还没有日志）" : text;
        if (!t.contentEquals(logBox.getText())) logBox.setText(t);
    }

    public void onShow() { redrawChart(); }

    /* ================= 小工具 ================= */

    private void append(StringBuilder sb, String s) {
        if (sb.length() > 0) sb.append('\n');
        sb.append(s);
    }

    static void setTextIf(TextView t, String s) {
        if (t == null || s == null) return;
        if (!s.contentEquals(t.getText())) t.setText(s);
    }

    private void pillStyleIf(TextView t, int fg, int bg) {
        if (t.getTag() instanceof Integer && ((Integer) t.getTag()) == bg) return;
        t.setTag(bg);
        Ui.pillStyle(t, fg, bg);
    }
}
