package com.iqoogt.app.ui;

import com.iqoogt.app.MainActivity;
import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * 第 2 页：功率档位 / 电流上限 / 充电上限。
 * 与 WebUI 的 page-power 一一对应。
 */
public class PowerPage {

    private static final String[] MODE_NAME = {"", "低温慢充", "极速快充", "自己调", "交给手机", "均衡"};
    private static final String[] MODE_DESC = {
            "", "15W 以内，温度低、充得稳", "不锁功率，温度到线才停",
            "功率、停充温度都按你的来", "完全不干预，原厂策略", "45W 封顶，速度和温度兼顾"};
    private static final String[] MODE_TAG = {"", "稳", "快", "自定义", "原厂", "均衡"};
    private static final String[] MODE_ICO = {"", "❄", "⚡", "⚙", "↩", "⚖"};
    private static final int[] ORDER = {1, 5, 2, 3, 4};

    private final Activity act;
    private LinearLayout root;

    private TextView modeNow;
    private final LinearLayout[] cards = new LinearLayout[6];
    private final TextView[] tags = new TextView[6];

    private TextView curNow, curVal, sugNote, nodeNote;
    private SeekBar curBar;
    private boolean curDragging = false;

    private TextView limitNow, limitVal;
    private SeekBar limitBar;
    private boolean limitDragging = false;

    private int sugMa = 0;
    private boolean metaLoaded = false;

    public PowerPage(Activity a) { this.act = a; }

    public View build() {
        ScrollView sv = new ScrollView(act);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);

        root = Ui.vbox(act);
        int pad = Theme.dp(act, Theme.PAD_PAGE);
        root.setPadding(pad, Theme.dp(act, 4), pad, Theme.dp(act, 92));
        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(pageHead("功率档位", "选充电档位，再决定电流和充电上限"));

        buildModes();
        buildCurrent();
        buildLimit();
        return sv;
    }

    private LinearLayout pageHead(String title, String sub) {
        LinearLayout h = Ui.vbox(act);
        h.addView(Ui.tvb(act, title, Theme.FS_PAGE_TITLE, Theme.FG));
        TextView s = Ui.tv(act, sub, Theme.FS_SMALL, Theme.FG3);
        s.setPadding(0, Theme.dp(act, 3), 0, Theme.dp(act, 12));
        h.addView(s);
        return h;
    }

    /* ---------- 档位 ---------- */

    private void buildModes() {
        TextView[] sub = new TextView[1];
        LinearLayout card = Ui.cardTitled(act, "充电档位", sub);
        modeNow = sub[0];
        modeNow.setText("—");
        LinearLayout.LayoutParams clp = Ui.matchWrap();
        clp.bottomMargin = Theme.dp(act, 12);
        root.addView(card, clp);

        for (int i = 0; i < ORDER.length; i++) {
            final int m = ORDER[i];
            LinearLayout row = Ui.hbox(act);
            row.setPadding(Theme.dp(act, 11), Theme.dp(act, 11),
                    Theme.dp(act, 11), Theme.dp(act, 11));
            row.setBackground(modeBg(false));

            TextView ico = Ui.tv(act, MODE_ICO[m], 20f, Theme.FG2);
            ico.setGravity(Gravity.CENTER);
            row.addView(ico, new LinearLayout.LayoutParams(
                    Theme.dp(act, 34), Theme.dp(act, 34)));

            LinearLayout txt = Ui.vbox(act);
            TextView name = Ui.tvb(act, MODE_NAME[m], 14.5f, Theme.FG);
            txt.addView(name);
            TextView desc = Ui.tv(act, MODE_DESC[m], 11.5f, Theme.FG3);
            desc.setPadding(0, Theme.dp(act, 2), 0, 0);
            txt.addView(desc);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = Theme.dp(act, 10);
            row.addView(txt, tlp);

            TextView tag = Ui.tv(act, MODE_TAG[m], 10.5f, Theme.FG3);
            tag.setBackground(Ui.roundRect(Theme.CARD_SUB, Theme.R_PILL));
            tag.setPadding(Theme.dp(act, 8), Theme.dp(act, 3),
                    Theme.dp(act, 8), Theme.dp(act, 3));
            row.addView(tag);

            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { pickMode(m); }
            });

            LinearLayout.LayoutParams rlp = Ui.matchWrap();
            if (i > 0) rlp.topMargin = Theme.dp(act, 8);
            card.addView(row, rlp);
            cards[m] = row;
            tags[m] = tag;
        }
    }

    private GradientDrawable modeBg(boolean on) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(Theme.dp(act, Theme.R_SMALL));
        d.setColor(on ? Theme.PRIMARY_S : Theme.CARD_SUB);
        if (on) d.setStroke(Theme.dp(act, 1.2f), Theme.PRIMARY);
        return d;
    }

    private void pickMode(final int m) {
        if (m == 3) {
            /* 「自己调」和网页版一致：先打开功率参数面板，调完保存才真正切过去 */
            Panels.openCustom(act, true);
            return;
        }
        Api.call("mode", "v=" + m, new Api.Cb() {
            @Override public void onResult(JSONObject o, String err) {
                if (err != null) { MainActivity.toast(err); return; }
                MainActivity.toast("已切到「" + MODE_NAME[m] + "」");
                MainActivity.requestRefresh(true);
            }
        });
    }

    /* ---------- 电流 ---------- */

    private void buildCurrent() {
        TextView[] sub = new TextView[1];
        LinearLayout card = Ui.cardTitled(act, "电流上限", sub);
        curNow = sub[0];
        curNow.setText("—");
        LinearLayout.LayoutParams clp = Ui.matchWrap();
        clp.bottomMargin = Theme.dp(act, 12);
        root.addView(card, clp);

        LinearLayout row = Ui.hbox(act);
        curBar = new SeekBar(act);
        curBar.setMax(295);
        curBar.setProgress(45);
        tintSeek(curBar);
        row.addView(curBar, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout valBox = Ui.hbox(act);
        valBox.setGravity(Gravity.END);
        curVal = Ui.num(act, "5000", 15f, Theme.FG);
        valBox.addView(curVal);
        TextView unit = Ui.tv(act, "mA", 10f, Theme.FG3);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ulp.leftMargin = Theme.dp(act, 3);
        valBox.addView(unit, ulp);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                Theme.dp(act, 78), ViewGroup.LayoutParams.WRAP_CONTENT);
        row.addView(valBox, vlp);
        card.addView(row);

        curBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (!fromUser) return;
                curVal.setText(String.valueOf(500 + p * 100));
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { curDragging = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                curDragging = false;
                applyCurrent(500 + sb.getProgress() * 100);
            }
        });

        LinearLayout actions = Ui.hbox(act);
        LinearLayout.LayoutParams alp = Ui.matchWrap();
        alp.topMargin = Theme.dp(act, 9);
        card.addView(actions, alp);
        TextView sug = Ui.btnSmall(act, "用机型建议值");
        sug.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (sugMa <= 0) { MainActivity.toast("还没读到机型建议值"); return; }
                curBar.setProgress((sugMa - 500) / 100);
                curVal.setText(String.valueOf(sugMa));
                applyCurrent(sugMa);
            }
        });
        actions.addView(sug);
        TextView reset = Ui.btnSmall(act, "还原");
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.leftMargin = Theme.dp(act, 8);
        actions.addView(reset, rlp);
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Api.call("pwrrelease", new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) { MainActivity.toast(err); return; }
                        MainActivity.toast(Api.s(o, "msg", "已还原充电电流"));
                        MainActivity.requestRefresh(true);
                    }
                });
            }
        });

        sugNote = Ui.note(act, "建议值读取中…");
        LinearLayout.LayoutParams slp = Ui.matchWrap();
        slp.topMargin = Theme.dp(act, 9);
        card.addView(sugNote, slp);

        nodeNote = Ui.note(act, "正在探测可写节点…");
        LinearLayout.LayoutParams nlp = Ui.matchWrap();
        nlp.topMargin = Theme.dp(act, 5);
        card.addView(nodeNote, nlp);
    }

    private void applyCurrent(int ma) {
        Api.call("pwrlimit", "v=" + ma, new Api.Cb() {
            @Override public void onResult(JSONObject o, String err) {
                if (err != null) { MainActivity.toast(err); return; }
                MainActivity.toast(Api.s(o, "msg", "已设置电流上限"));
                MainActivity.requestRefresh(true);
            }
        });
    }

    /* ---------- 充电上限 ---------- */

    private void buildLimit() {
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
            @Override public void onStopTrackingTouch(SeekBar sb) { limitDragging = false; }
        });

        LinearLayout actions = Ui.hbox(act);
        LinearLayout.LayoutParams alp = Ui.matchWrap();
        alp.topMargin = Theme.dp(act, 9);
        card.addView(actions, alp);

        TextView on = Ui.btnPrimary(act, "开启到点停充");
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        actions.addView(on, olp);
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

        LinearLayout.LayoutParams clp = Ui.matchWrap();
        clp.topMargin = Theme.dp(act, 12);
        root.addView(card, clp);
    }

    private void tintSeek(SeekBar sb) {
        try {
            sb.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme.PRIMARY));
            sb.setThumbTintList(android.content.res.ColorStateList.valueOf(Theme.PRIMARY));
            sb.setProgressBackgroundTintList(
                    android.content.res.ColorStateList.valueOf(Theme.LINE));
            sb.setSplitTrack(false);
        } catch (Throwable ignored) { }
    }

    /* ---------- 绑定 ---------- */

    public void bind(JSONObject o) {
        if (o == null) return;

        int m = Api.i(o, "mode", 4);
        setTextIf(modeNow, MODE_NAME[Math.max(1, Math.min(5, m))]);
        for (int i = 0; i < ORDER.length; i++) {
            int mm = ORDER[i];
            boolean on = mm == m;
            LinearLayout row = cards[mm];
            if (row != null) {
                row.setBackground(modeBg(on));
                TextView tag = tags[mm];
                if (tag != null) {
                    String t = on ? "当前" : MODE_TAG[mm];
                    setTextIf(tag, t);
                    tag.setTextColor(on ? Theme.PRIMARY : Theme.FG3);
                    tag.setBackground(Ui.roundRect(on ? 0xFFFFFFFF : Theme.CARD_SUB, Theme.R_PILL));
                }
            }
        }

        int fcc = Api.i(o, "maxFcc", 0);
        if (!curDragging) {
            if (fcc > 0) {
                int p = Math.max(0, Math.min(295, (fcc - 500) / 100));
                if (curBar.getProgress() != p) curBar.setProgress(p);
                setTextIf(curVal, String.valueOf(500 + p * 100));
            }
        }
        setTextIf(curNow, fcc > 0 ? (fcc + " mA") : "未单独限制");

        int lim = Api.i(o, "socLimit", 0);
        if (lim != 0 && (lim < 50 || lim > 100)) lim = 0;
        if (!limitDragging) {
            int want = lim > 0 ? lim : 80;
            int p = want - 50;
            if (limitBar.getProgress() != p) limitBar.setProgress(p);
            setTextIf(limitVal, String.valueOf(want));
        }
        if (lim > 0) {
            if (Api.i(o, "socHold", 0) == 1) setTextIf(limitNow, "已到 " + lim + "%，已停充");
            else if (Api.i(o, "mode", 4) == 4) setTextIf(limitNow, "原厂档不生效");
            else if (Api.i(o, "daemon", 0) != 1) setTextIf(limitNow, "守护未运行，暂不生效");
            else setTextIf(limitNow, "到 " + lim + "% 停充");
        } else {
            setTextIf(limitNow, Api.i(o, "socHold", 0) == 1 ? "已关闭，正在恢复充电…" : "未开启");
        }
    }

    /** 首次显示时拉一次机型建议值和可写节点 */
    public void loadMeta() {
        if (metaLoaded) return;
        metaLoaded = true;
        Api.call("modelgear", new Api.Cb() {
            @Override public void onResult(JSONObject o, String err) {
                if (err != null) { setTextIf(sugNote, "机型建议值读取失败"); return; }
                sugMa = Api.i(o, "ma", 0);
                setTextIf(sugNote, "机型：" + Api.s(o, "name", "未适配")
                        + " · 建议 " + Api.i(o, "pw", 0) + "W / " + sugMa + "mA");
            }
        });
        Api.call("pwrscan", new Api.Cb() {
            @Override public void onResult(JSONObject o, String err) {
                if (err != null) { setTextIf(nodeNote, "节点探测失败（可能没有 root 权限）"); return; }
                String node = Api.s(o, "node", "");
                if (node.length() > 0) {
                    setTextIf(nodeNote, "使用的节点：" + node + "（单位 " + Api.s(o, "unit", "?")
                            + "，当前 " + Api.i(o, "cur", 0) + "mA）");
                } else {
                    setTextIf(nodeNote, "没有找到可写的电流节点。这台手机的充电电流可能由驱动独占，改不了；档位和温度保护仍可用。");
                }
            }
        });
    }

    static void setTextIf(TextView t, String s) {
        if (t == null || s == null) return;
        if (!s.contentEquals(t.getText())) t.setText(s);
    }
}
