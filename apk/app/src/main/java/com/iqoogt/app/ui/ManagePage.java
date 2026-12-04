package com.iqoogt.app.ui;

import com.iqoogt.app.MainActivity;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * 第 4 页：管理 —— 充电上限 + 充电定时。
 * 定时只在真正充电时计时：拔掉充电器会暂停，剩余时间停在原地。
 */
public class ManagePage {

    private static final String[] MODE_NAME = {"保持当前档位", "低温慢充", "极速快充", "自己调", "原厂（不干预）"};

    private final Activity act;

    private TextView statePill, count, hint;
    private final TextView[] presets = new TextView[4];
    private final int[] presetMin = {30, 60, 90, 120};
    private EditText customMin;
    private LinearLayout modeRow;
    private TextView startBtn, cancelBtn;

    private int chosenMin = 60;
    private int chosenMode = 0;
    private long endAt = 0;
    private boolean timerOn = false, timerDone = false;
    private boolean ticking = false;

    /* 充电时计时：leftSec 是累计剩余秒，leftAt 是拿到这个值的时刻 */
    private int leftSec = 0;
    private long leftAt = 0;
    private boolean running = false;

    /* 充电上限 */
    private TextView limitNow, limitVal;
    private SeekBar limitBar;
    private boolean limitDragging = false;
    private int lastLim = -1;                 // 上次从服务端读到的上限
    private long limitTouchedAt = 0;          // 用户最后一次动滑块的时间

    public ManagePage(Activity a) { this.act = a; }

    public View build() {
        ScrollView sv = new ScrollView(act);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);

        LinearLayout root = Ui.vbox(act);
        int pad = Theme.dp(act, Theme.PAD_PAGE);
        root.setPadding(pad, Theme.dp(act, 4), pad, Theme.dp(act, 92));
        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(Ui.tvb(act, "管理", Theme.FS_PAGE_TITLE, Theme.FG));
        TextView sub = Ui.tv(act, "充电上限与充电定时", Theme.FS_SMALL, Theme.FG3);
        sub.setPadding(0, Theme.dp(act, 3), 0, Theme.dp(act, 12));
        root.addView(sub);

        root.addView(buildLimit(), Ui.matchWrap());

        LinearLayout card = Ui.card(act);
        LinearLayout.LayoutParams mt = Ui.matchWrap();
        mt.topMargin = Theme.dp(act, 12);
        root.addView(card, mt);

        /* 状态区 */
        LinearLayout st = Ui.vbox(act);
        st.setGravity(Gravity.CENTER);
        statePill = Ui.pill(act, "未设置", Theme.IDLE, Theme.IDLE_S);
        st.addView(statePill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        count = Ui.num(act, "--:--:--", 34f, Theme.FG);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Theme.dp(act, 6);
        st.addView(count, clp);
        hint = Ui.tv(act, "设置一个时长，到点模块会停止充电", Theme.FS_TINY, Theme.FG3);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = Theme.dp(act, 4);
        st.addView(hint, hlp);
        card.addView(st);

        /* 充多久 */
        card.addView(Ui.sectionTitle(act, "充多久"));
        LinearLayout pre = Ui.hbox(act);
        card.addView(pre);
        for (int i = 0; i < presetMin.length; i++) {
            final int idx = i;
            TextView b = Ui.tv(act, (presetMin[i] % 60 == 0 && presetMin[i] >= 60
                            ? (presetMin[i] / 60) + " 小时" : presetMin[i] + " 分钟"),
                    12f, Theme.FG2);
            b.setGravity(Gravity.CENTER);
            b.setPadding(0, Theme.dp(act, 9), 0, Theme.dp(act, 9));
            b.setBackground(Ui.glassRect(Theme.CARD_SUB, Theme.R_SMALL));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    chosenMin = presetMin[idx];
                    customMin.setText(String.valueOf(chosenMin));
                    refreshPresetStyle();
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = Theme.dp(act, 7);
            pre.addView(b, lp);
            presets[i] = b;
        }

        LinearLayout custom = Ui.hbox(act);
        LinearLayout.LayoutParams cmlp = Ui.matchWrap();
        cmlp.topMargin = Theme.dp(act, 9);
        card.addView(custom, cmlp);
        custom.addView(Ui.tv(act, "自定义", 12f, Theme.FG3));
        customMin = new EditText(act);
        customMin.setText("60");
        customMin.setTextSize(14f);
        customMin.setTextColor(Theme.FG);
        customMin.setInputType(InputType.TYPE_CLASS_NUMBER);
        customMin.setGravity(Gravity.CENTER);
        customMin.setBackground(Ui.glassRect(Theme.CARD_SUB, Theme.R_SMALL));
        customMin.setPadding(0, Theme.dp(act, 7), 0, Theme.dp(act, 7));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                Theme.dp(act, 74), ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.leftMargin = Theme.dp(act, 9);
        elp.rightMargin = Theme.dp(act, 9);
        custom.addView(customMin, elp);
        custom.addView(Ui.tv(act, "分钟", 12f, Theme.FG3));

        /* 档位 */
        card.addView(Ui.sectionTitle(act, "本次充电档位"));
        modeRow = Ui.setrow(act, MODE_NAME[0], "›", new View.OnClickListener() {
            @Override public void onClick(View v) { pickMode(); }
        });
        modeRow.setBackground(Ui.glassRect(Theme.CARD_SUB, Theme.R_SMALL));
        modeRow.setPadding(Theme.dp(act, 12), Theme.dp(act, 11),
                Theme.dp(act, 12), Theme.dp(act, 11));
        card.addView(modeRow);

        /* 按钮 */
        LinearLayout btns = Ui.hbox(act);
        LinearLayout.LayoutParams blp = Ui.matchWrap();
        blp.topMargin = Theme.dp(act, 14);
        card.addView(btns, blp);

        startBtn = Ui.btnPrimary(act, "开始定时");
        startBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startTimer(); }
        });
        btns.addView(startBtn, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        cancelBtn = Ui.btnGhost(act, "取消并恢复充电");
        cancelBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { cancelTimer(); }
        });
        LinearLayout.LayoutParams xlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        xlp.leftMargin = Theme.dp(act, 9);
        cancelBtn.setVisibility(View.GONE);
        btns.addView(cancelBtn, xlp);

        TextView note = Ui.note(act, "定时按「真正在充电的时间」累计：拔掉充电器或已到充电上限停充时会自动暂停，剩余时间停在原地；到点后停止充电并保持停止，点「取消并恢复充电」恢复当前档位。");
        LinearLayout.LayoutParams nlp = Ui.matchWrap();
        nlp.topMargin = Theme.dp(act, 10);
        card.addView(note, nlp);

        refreshPresetStyle();
        return sv;
    }

    /* ---------- 充电上限 ---------- */

    private LinearLayout buildLimit() {
        TextView[] sub = new TextView[1];
        LinearLayout card = Ui.cardTitled(act, "充电上限", sub);
        limitNow = sub[0];
        limitNow.setText("未开启");

        LinearLayout row = Ui.hbox(act);
        LinearLayout.LayoutParams rlp = Ui.matchWrap();
        rlp.topMargin = Theme.dp(act, 8);
        card.addView(row, rlp);

        limitBar = new SeekBar(act);
        limitBar.setMax(50);
        limitBar.setProgress(30);
        tintSeek(limitBar);
        row.addView(limitBar, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout valBox = Ui.hbox(act);
        valBox.setGravity(Gravity.END);
        limitVal = Ui.num(act, "80", 15f, Theme.FG);
        valBox.addView(limitVal);
        TextView unit = Ui.tv(act, "%", 10f, Theme.FG3);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ulp.leftMargin = Theme.dp(act, 3);
        valBox.addView(unit, ulp);
        row.addView(valBox, new LinearLayout.LayoutParams(
                Theme.dp(act, 60), ViewGroup.LayoutParams.WRAP_CONTENT));

        limitBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean u) {
                if (!u) return;
                limitVal.setText(String.valueOf(50 + p));
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { limitDragging = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                limitDragging = false;
                limitTouchedAt = System.currentTimeMillis();
            }
        });

        LinearLayout actions = Ui.hbox(act);
        LinearLayout.LayoutParams alp = Ui.matchWrap();
        alp.topMargin = Theme.dp(act, 9);
        card.addView(actions, alp);

        TextView on = Ui.btnPrimary(act, "开启到点停充");
        actions.addView(on, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        on.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int soc = 50 + limitBar.getProgress();
                Api.call("soclimit", "v=" + soc, new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) { MainActivity.toast(err); return; }
                        MainActivity.toast(Api.s(o, "msg", "已开启到点停充"));
                        MainActivity.requestRefresh(true);
                    }
                });
            }
        });

        TextView off = Ui.btnGhost(act, "关闭");
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0.7f);
        flp.leftMargin = Theme.dp(act, 9);
        actions.addView(off, flp);
        off.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Api.call("soclimit", "v=0", new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) { MainActivity.toast(err); return; }
                        MainActivity.toast("已关闭充电上限");
                        MainActivity.requestRefresh(true);
                    }
                });
            }
        });

        TextView note = Ui.note(act, "充到设定电量自动停充。拔掉充电器再插上会重新判断：低于上限就继续充。");
        LinearLayout.LayoutParams nlp = Ui.matchWrap();
        nlp.topMargin = Theme.dp(act, 9);
        card.addView(note, nlp);
        return card;
    }

    private void tintSeek(SeekBar sb) {
        try {
            sb.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme.PRIMARY));
            sb.setThumbTintList(android.content.res.ColorStateList.valueOf(Theme.PRIMARY));
            sb.setProgressBackgroundTintList(
                    android.content.res.ColorStateList.valueOf(Theme.IDLE_S));
            sb.setSplitTrack(false);
        } catch (Throwable ignored) { }
    }

    /** 主状态里带充电上限，跟着 3 秒轮询更新 */
    public void bindMain(JSONObject o) {
        if (o == null || limitBar == null) return;
        int lim = Api.i(o, "socLimit", 0);
        if (lim != 0 && (lim < 50 || lim > 100)) lim = 0;
        /* 只有服务端真的变了、或者用户已经很久没碰滑块，才把滑块同步过去；
           否则刚拖完就被旧值弹回去（回闪） */
        boolean changed = lim != lastLim;
        boolean idle = System.currentTimeMillis() - limitTouchedAt > 10000;
        if (!limitDragging && (changed || idle)) {
            int want = lim > 0 ? lim : 80;
            int p = want - 50;
            if (limitBar.getProgress() != p) limitBar.setProgress(p);
            HomePage.setTextIf(limitVal, String.valueOf(want));
        }
        lastLim = lim;
        if (lim > 0) {
            if (Api.i(o, "socHold", 0) == 1) HomePage.setTextIf(limitNow, "已到 " + lim + "%，已停充");
            else if (Api.i(o, "mode", 4) == 4) HomePage.setTextIf(limitNow, "原厂档不生效");
            else if (Api.i(o, "daemon", 0) != 1) HomePage.setTextIf(limitNow, "守护未运行，暂不生效");
            else HomePage.setTextIf(limitNow, "到 " + lim + "% 停充");
        } else {
            HomePage.setTextIf(limitNow,
                    Api.i(o, "socHold", 0) == 1 ? "已关闭，正在恢复充电…" : "未开启");
        }
    }

    private void refreshPresetStyle() {
        for (int i = 0; i < presets.length; i++) {
            boolean on = presetMin[i] == chosenMin;
            presets[i].setTextColor(on ? Theme.PRIMARY : Theme.FG2);
            presets[i].setBackground(Ui.roundRect(on ? Theme.PRIMARY_S : Theme.CARD_SUB, Theme.R_SMALL));
        }
    }

    private void pickMode() {
        AlertDialog.Builder b = new AlertDialog.Builder(act);
        b.setTitle("本次充电档位");
        b.setSingleChoiceItems(MODE_NAME, chosenMode, new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int which) {
                chosenMode = which;
                d.dismiss();
                TextView title = (TextView) modeRow.getChildAt(0);
                if (title != null) title.setText(MODE_NAME[chosenMode]);
            }
        });
        b.show();
    }

    private void startTimer() {
        int min;
        try {
            String s = customMin.getText().toString().trim();
            min = s.length() == 0 ? chosenMin : Integer.parseInt(s);
        } catch (Throwable t) {
            min = chosenMin;
        }
        if (min < 1 || min > 1440) { MainActivity.toast("定时需在 1~1440 分钟"); return; }
        final int fm = min;
        Api.call("timerstart", "minutes=" + min + "&mode=" + chosenMode, new Api.Cb() {
            @Override public void onResult(JSONObject o, String err) {
                if (err != null) { MainActivity.toast(err); return; }
                MainActivity.toast(Api.s(o, "msg", "定时已开始"));
                endAt = (long) Api.d(o, "end", 0) * 1000L;
                timerOn = true;
                timerDone = false;
                applyTimerUi();
                MainActivity.requestRefresh(false);
            }
        });
    }

    private void cancelTimer() {
        Api.call("timercancel", new Api.Cb() {
            @Override public void onResult(JSONObject o, String err) {
                if (err != null) { MainActivity.toast(err); return; }
                MainActivity.toast(Api.s(o, "msg", "已取消定时"));
                timerOn = false;
                timerDone = false;
                endAt = 0;
                applyTimerUi();
                MainActivity.requestRefresh(true);
            }
        });
    }

    public void bind(JSONObject o) {
        if (o == null) return;
        timerOn = Api.i(o, "on", 0) == 1;
        timerDone = Api.i(o, "done", 0) == 1;
        endAt = (long) Api.d(o, "end", 0) * 1000L;
        int left = Api.i(o, "left", 0);
        if (left <= 0) left = (int) Api.d(o, "remain", 0);
        leftSec = Math.max(0, left);
        leftAt = System.currentTimeMillis();
        running = Api.i(o, "run", 0) == 1;
        applyTimerUi();
    }

    private void applyTimerUi() {
        long now = System.currentTimeMillis();
        long remain = leftSec * 1000L;
        if (running) remain -= (now - leftAt);
        if (remain < 0) remain = 0;

        if (timerOn) {
            if (running) {
                Ui.pillStyle(statePill, Theme.OK, Theme.OK_S);
                HomePage.setTextIf(statePill, "计时中");
                HomePage.setTextIf(hint, "只算充电时间，到点自动停止充电");
            } else {
                Ui.pillStyle(statePill, Theme.IDLE, Theme.IDLE_S);
                HomePage.setTextIf(statePill, "已暂停");
                HomePage.setTextIf(hint, "没在充电，计时暂停；插上充电器继续走");
            }
            HomePage.setTextIf(count, Fmt.hhmmss(remain));
            startBtn.setVisibility(View.GONE);
            cancelBtn.setVisibility(View.VISIBLE);
        } else if (timerDone) {
            Ui.pillStyle(statePill, Theme.PRIMARY, Theme.PRIMARY_S);
            HomePage.setTextIf(statePill, "已停止充电");
            HomePage.setTextIf(count, "00:00:00");
            HomePage.setTextIf(hint, "定时已到点，充电已停止；点「取消并恢复充电」继续充");
            startBtn.setVisibility(View.GONE);
            cancelBtn.setVisibility(View.VISIBLE);
        } else {
            Ui.pillStyle(statePill, Theme.IDLE, Theme.IDLE_S);
            HomePage.setTextIf(statePill, "未设置");
            HomePage.setTextIf(count, "--:--:--");
            HomePage.setTextIf(hint, "只累计充电时间，拔掉充电器自动暂停");
            startBtn.setVisibility(View.VISIBLE);
            cancelBtn.setVisibility(View.GONE);
        }
    }

    /** 每秒刷倒计时；页面不可见时停 */
    public void tick() {
        if (timerOn || timerDone) applyTimerUi();
    }
}
