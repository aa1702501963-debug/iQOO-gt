package com.xuehua.iqoocharge;

import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.Locale;

/** 定时页：到点自动停充。 */
final class TimerPage extends ScrollView {
    private final MainActivity host;
    private final TextView state;
    private final TextView countdown;
    private final TextView detail;
    private final LinearLayout modeRow;
    private final TextView[] modeChips = new TextView[5];
    private final TextView[] durationChips = new TextView[5];
    private EditText custom;
    private final TextView startBtn;
    private final TextView cancelBtn;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean shown;
    private boolean busy;
    private boolean running;
    private boolean done;
    private boolean fail;
    private int remain;
    private int selectedDuration = 60;
    private int selectedMode = 0;
    private int tick;

    TimerPage(MainActivity host) {
        super(host);
        this.host = host;
        setFillViewport(true);
        setBackgroundColor(android.R.color.transparent);
        setClipToPadding(false);
        setPadding(Ui.dp(host, 16), Ui.dp(host, 6), Ui.dp(host, 16), Ui.dp(host, 108));
        LinearLayout content = Ui.col(host);
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        content.addView(Ui.tv(host, "充电定时", 23, Ui.TEXT, true));
        content.addView(Ui.tv(host, "到点自动停充，不影响温度保护", 10.5f, Ui.MUTED, false));

        LinearLayout statusCard = Ui.card(host);
        state = Ui.tv(host, "未设置", 12, Ui.GOLD, true);
        state.setGravity(Gravity.CENTER);
        state.setPadding(Ui.dp(host, 9), Ui.dp(host, 4), Ui.dp(host, 9), Ui.dp(host, 4));
        state.setBackground(Ui.bg(0x22D8B46A, 8, host));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        statusCard.addView(state, slp);
        countdown = Ui.tv(host, "--:--:--", 40, Ui.TEXT, true);
        Ui.add(statusCard, countdown, 0, 8, 0, 0);
        detail = Ui.tv(host, "选一个时长，点开始", 10.5f, Ui.MUTED, false);
        Ui.add(statusCard, detail, 0, 2, 0, 0);
        Ui.add(content, statusCard, 0, 14, 0, 12);

        // 时长
        LinearLayout durCard = Ui.card(host);
        Ui.add(durCard, Ui.tv(host, "充多久", 15, Ui.TEXT, true), 0, 0, 0, 8);
        LinearLayout durRow = Ui.row(host);
        int[] mins = {30, 60, 90, 120, 180};
        String[] minuteLabels = {"30分", "1时", "1.5时", "2时", "3时"};
        for (int i = 0; i < mins.length; i++) {
            final int m = mins[i];
            TextView chip = Ui.chip(host, minuteLabels[i], m == selectedDuration);
            durationChips[i] = chip;
            chip.setOnClickListener(v -> {
                selectedDuration = m;
                custom.setText("");
                paintDurations();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    Ui.dp(host, 42), 1);
            lp.rightMargin = i == mins.length - 1 ? 0 : Ui.dp(host, 6);
            durRow.addView(chip, lp);
        }
        Ui.add(durCard, durRow, 0, 0, 0, 10);
        LinearLayout customRow = Ui.row(host);
        custom = new EditText(host);
        custom.setHint("自定义分钟");
        custom.setHintTextColor(Ui.DIM);
        custom.setTextColor(Ui.TEXT);
        custom.setTextSize(12.5f);
        custom.setSingleLine(true);
        custom.setInputType(InputType.TYPE_CLASS_NUMBER);
        custom.setBackground(Ui.stroke(Ui.CARD_2, 10, Ui.LINE, 1, host));
        custom.setPadding(Ui.dp(host, 10), Ui.dp(host, 7), Ui.dp(host, 10), Ui.dp(host, 7));
        customRow.addView(custom, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView unit = Ui.tv(host, "分钟", 11, Ui.MUTED, false);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ulp.leftMargin = Ui.dp(host, 8);
        customRow.addView(unit, ulp);
        Ui.add(durCard, customRow, 0, 0, 0, 0);
        Ui.add(content, durCard, 0, 0, 0, 12);

        // 档位
        LinearLayout modeCard = Ui.card(host);
        Ui.add(modeCard, Ui.tv(host, "本次档位", 15, Ui.TEXT, true), 0, 0, 0, 2);
        Ui.add(modeCard, Ui.tv(host, "定时期间自动切到这个档位，结束后保持", 9.5f, Ui.DIM, false),
                0, 0, 0, 8);
        modeRow = Ui.row(host);
        String[] labels = {"当前", "低温", "极速", "自控", "原厂"};
        for (int i = 0; i < labels.length; i++) {
            final int m = i;
            TextView chip = Ui.chip(host, labels[i], i == selectedMode);
            modeChips[i] = chip;
            chip.setOnClickListener(v -> {
                selectedMode = m;
                paintModes();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    Ui.dp(host, 42), 1);
            lp.rightMargin = i == labels.length - 1 ? 0 : Ui.dp(host, 6);
            modeRow.addView(chip, lp);
        }
        modeCard.addView(modeRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        Ui.add(content, modeCard, 0, 0, 0, 12);

        startBtn = Ui.button(host, "开始定时", true);
        startBtn.setOnClickListener(v -> startTimer());
        cancelBtn = Ui.button(host, "取消定时", false);
        cancelBtn.setOnClickListener(v -> cancelTimer());
        Ui.add(content, startBtn, 0, 0, 0, 8);
        Ui.add(content, cancelBtn, 0, 0, 0, 8);
        Ui.add(content, Ui.tv(host, "定时只负责到点停充；充电功率和温度保护仍按当前档位执行。",
                9.5f, Ui.DIM, false), 0, 2, 0, 0);
    }

    private void paintDurations() {
        int[] mins = {30, 60, 90, 120, 180};
        for (int i = 0; i < durationChips.length; i++) {
            boolean on = mins[i] == selectedDuration;
            durationChips[i].setTextColor(on ? Ui.GOLD_SOFT : Ui.MUTED);
            durationChips[i].setBackground(on ? Ui.stroke(0x24D8B46A, 10, 0x7AD8B46A, 1, host)
                    : Ui.stroke(Ui.dark ? 0x0D0A1128 : 0xCCEDF2FA, 10, Ui.LINE, 1, host));
        }
    }

    private void paintModes() {
        for (int i = 0; i < modeChips.length; i++) {
            boolean on = i == selectedMode;
            modeChips[i].setTextColor(on ? Ui.GOLD_SOFT : Ui.MUTED);
            modeChips[i].setBackground(on ? Ui.stroke(0x24D8B46A, 10, 0x7AD8B46A, 1, host)
                    : Ui.stroke(Ui.dark ? 0x0D0A1128 : 0xCCEDF2FA, 10, Ui.LINE, 1, host));
        }
    }

    void onShown() {
        shown = true;
        tick = 0;
        load();
        handler.removeCallbacks(ticker);
        handler.post(ticker);
        host.refreshNow();
    }

    void onHidden() {
        shown = false;
        handler.removeCallbacks(ticker);
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!shown) return;
            tick++;
            if (running && remain > 0) {
                remain--;
                renderCountdown();
            }
            if (tick % 3 == 0) load();
            handler.postDelayed(this, 1000);
        }
    };

    private void load() {
        if (busy) return;
        busy = true;
        Api.call(host, "act=timer", o -> {
            busy = false;
            if (o == null || o.optInt("ok", 0) != 1) return;
            running = o.optInt("on", 0) == 1;
            done = o.optInt("done", 0) == 1;
            fail = o.optInt("fail", 0) == 1;
            remain = Math.max(0, o.optInt("remain", 0));
            selectedMode = o.optInt("mode", selectedMode);
            if (selectedMode < 0 || selectedMode > 4) selectedMode = 0;
            paintModes();
            render();
        });
    }

    private void render() {
        if (running) {
            state.setText("定时中");
            state.setTextColor(Ui.GREEN);
            state.setBackground(Ui.bg(0x227FBF9A, 8, host));
            detail.setText("到点自动停充；可以提前取消");
        } else if (fail) {
            state.setText("停充失败");
            state.setTextColor(Ui.RED);
            state.setBackground(Ui.bg(0x22CF7F8C, 8, host));
            detail.setText("到点了但停充没有成功，请检查 Root 和保护进程");
            countdown.setText("00:00:00");
        } else if (done) {
            state.setText("已完成");
            state.setTextColor(Ui.GREEN);
            state.setBackground(Ui.bg(0x227FBF9A, 8, host));
            detail.setText("已到点停充");
            countdown.setText("00:00:00");
        } else {
            state.setText("未设置");
            state.setTextColor(Ui.GOLD);
            state.setBackground(Ui.bg(0x22D8B46A, 8, host));
            detail.setText("选一个时长，点开始");
            countdown.setText("--:--:--");
        }
        startBtn.setEnabled(!running);
        startBtn.setAlpha(running ? 0.5f : 1f);
        cancelBtn.setEnabled(running);
        cancelBtn.setAlpha(running ? 1f : 0.55f);
        renderCountdown();
    }

    private void renderCountdown() {
        if (!running) return;
        int s = Math.max(0, remain);
        countdown.setText(String.format(Locale.US, "%02d:%02d:%02d",
                s / 3600, (s % 3600) / 60, s % 60));
    }

    private int chosenMinutes() {
        String t = custom.getText().toString().trim();
        if (t.length() > 0) {
            try {
                int v = Integer.parseInt(t);
                if (v >= 1 && v <= 1440) return v;
            } catch (Exception ignored) {
            }
            host.toast("自定义时长需在 1~1440 分钟");
            return -1;
        }
        return selectedDuration;
    }

    private void startTimer() {
        if (running) return;
        int min = chosenMinutes();
        if (min < 0) return;
        host.action("act=timerstart&minutes=" + min + "&mode=" + selectedMode,
                "已开始 " + min + " 分钟定时", this::load);
    }

    private void cancelTimer() {
        if (!running) return;
        host.action("act=timercancel", "定时已取消", this::load);
    }
}
