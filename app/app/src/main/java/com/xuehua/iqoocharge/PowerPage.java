package com.xuehua.iqoocharge;

import android.app.AlertDialog;
import android.view.View;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 功率页：档位、电流上限、机型建议。 */
final class PowerPage extends ScrollView {
    private static final int MIN_MA = 500;
    private static final int MAX_MA = 30000;
    private static final int STEP_MA = 100;

    private final MainActivity host;
    private final ModeCard[] modes = new ModeCard[4];
    private final TextView currentValue;
    private final TextView currentHint;
    private final SeekBar seek;
    private final TextView modelName;
    private final TextView modelMeta;
    private final TextView nodeInfo;
    private final TextView sugText;
    private int sugMa;
    private boolean suppress;
    private boolean applying;
    private int lastMode = -1;
    private int lastMa = -1;

    PowerPage(MainActivity host) {
        super(host);
        this.host = host;
        setFillViewport(true);
        setBackgroundColor(android.R.color.transparent);
        setClipToPadding(false);
        setPadding(Ui.dp(host, 16), Ui.dp(host, 6), Ui.dp(host, 16), Ui.dp(host, 108));
        LinearLayout content = Ui.col(host);
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        content.addView(Ui.tv(host, "充电功率", 23, Ui.TEXT, true));
        content.addView(Ui.tv(host, "档位决定策略，电流上限决定这一档最多吃多少", 10.5f, Ui.MUTED, false));

        // 档位
        LinearLayout modeCard = Ui.card(host);
        Ui.add(modeCard, Ui.tv(host, "充电档位", 15, Ui.TEXT, true), 0, 0, 0, 3);
        Ui.add(modeCard, Ui.tv(host, "切档后立即生效", 10, Ui.DIM, false), 0, 0, 0, 10);
        String[][] defs = {
                {"1", "低温慢充", "压功率，温度最低"},
                {"2", "极速快充", "不锁功率，到线才停"},
                {"3", "自己调", "按下面的电流和参数来"},
                {"4", "原厂策略", "全部交回手机"}
        };
        for (int r = 0; r < 2; r++) {
            LinearLayout row = Ui.row(host);
            for (int c = 0; c < 2; c++) {
                int idx = r * 2 + c;
                ModeCard mc = new ModeCard(defs[idx][0], defs[idx][1], defs[idx][2]);
                modes[idx] = mc;
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1);
                lp.setMargins(c == 0 ? 0 : Ui.dp(host, 5), Ui.dp(host, 4),
                        c == 0 ? Ui.dp(host, 5) : 0, Ui.dp(host, 4));
                row.addView(mc, lp);
            }
            modeCard.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        Ui.add(modeCard, Ui.tv(host, "低温档会主动限功率；原厂档会还原软件改动", 9.5f, Ui.DIM, false),
                0, 8, 0, 0);
        Ui.add(content, modeCard, 0, 14, 0, 12);

        // 电流
        LinearLayout curCard = Ui.card(host);
        LinearLayout curHead = Ui.row(host);
        LinearLayout curTitle = Ui.col(host);
        curTitle.addView(Ui.tv(host, "电流上限", 15, Ui.TEXT, true));
        curTitle.addView(Ui.tv(host, "调大充得快、更热；调小更凉", 10, Ui.DIM, false));
        curHead.addView(curTitle, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        currentValue = Ui.tv(host, "—", 22, Ui.GREEN, true);
        curHead.addView(currentValue);
        Ui.add(curCard, curHead, 0, 0, 0, 6);

        seek = new SeekBar(host);
        seek.setMax((MAX_MA - MIN_MA) / STEP_MA);
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.GREEN));
        seek.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x22FFFFFF));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.GREEN));
        Ui.add(curCard, seek, 0, 4, 0, 0);
        currentHint = Ui.tv(host, "拖动后自动写入；建议先从机型值开始试", 9.5f, Ui.DIM, false);
        Ui.add(curCard, currentHint, 0, 0, 0, 10);

        LinearLayout curButtons = Ui.row(host);
        TextView useSug = Ui.button(host, "用建议值", false);
        TextView reset = Ui.button(host, "还原原厂", false);
        curButtons.addView(useSug, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        gap.leftMargin = Ui.dp(host, 8);
        curButtons.addView(reset, gap);
        Ui.add(curCard, curButtons, 0, 0, 0, 0);
        Ui.add(content, curCard, 0, 0, 0, 12);

        // 机型
        LinearLayout modelCard = Ui.card(host);
        LinearLayout modelHead = Ui.row(host);
        modelHead.addView(Ui.tv(host, "机型建议", 15, Ui.TEXT, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView pick = Ui.tv(host, "手动指定 ›", 10.5f, Ui.GREEN, false);
        modelHead.addView(pick);
        Ui.add(modelCard, modelHead, 0, 0, 0, 8);
        modelName = Ui.tv(host, "识别中…", 15, Ui.TEXT, true);
        modelMeta = Ui.tv(host, "—", 10.5f, Ui.MUTED, false);
        Ui.add(modelCard, modelName, 0, 0, 0, 2);
        Ui.add(modelCard, modelMeta, 0, 0, 0, 6);
        sugText = Ui.tv(host, "建议值 —", 11, Ui.GOLD, true);
        Ui.add(modelCard, sugText, 0, 0, 0, 8);
        nodeInfo = Ui.tv(host, "正在探测可写节点…", 9.5f, Ui.DIM, false);
        Ui.add(modelCard, nodeInfo, 0, 0, 0, 8);
        TextView applySug = Ui.button(host, "应用机型建议值", true);
        Ui.add(modelCard, applySug, 0, 0, 0, 0);
        Ui.add(content, modelCard, 0, 0, 0, 12);

        // 高级入口
        LinearLayout adv = Ui.card(host);
        LinearLayout advRow = rowLink(R.drawable.ic_slider, "高级参数", "硬停温度、自控温度线、最大电流");
        advRow.setOnClickListener(v -> host.showAdvancedDialog());
        adv.addView(advRow);
        adv.addView(divider());
        LinearLayout fccc = rowLink(R.drawable.ic_cpu, "电流策略 FCCC", "按温度分档自动降电流");
        fccc.setOnClickListener(v -> host.showFcccDialog());
        adv.addView(fccc);
        adv.addView(divider());
        LinearLayout release = rowLink(R.drawable.ic_power, "一键交还官方",
                "停止保护进程并还原软件改动", true);
        release.setOnClickListener(v -> confirmRelease());
        adv.addView(release);
        Ui.add(content, adv, 0, 0, 0, 0);

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                int ma = MIN_MA + progress * STEP_MA;
                currentValue.setText(String.valueOf(ma));
                if (fromUser) currentHint.setText("松开后写入 " + ma + "mA");
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                applyCurrent(MIN_MA + bar.getProgress() * STEP_MA);
            }
        });
        useSug.setOnClickListener(v -> {
            if (sugMa <= 0) {
                host.toast("还没读到机型建议值");
                return;
            }
            setSeek(sugMa);
            applyCurrent(sugMa);
        });
        reset.setOnClickListener(v -> host.action("act=pwrrelease", "已还原原厂"));
        applySug.setOnClickListener(v -> {
            if (sugMa <= 0) {
                host.toast("还没读到机型建议值");
                return;
            }
            setSeek(sugMa);
            applyCurrent(sugMa);
        });
        pick.setOnClickListener(v -> showModelPicker());
        for (ModeCard m : modes) {
            m.setOnClickListener(v -> {
                host.action("act=mode&v=" + m.value, "档位：" + m.title.getText());
            });
        }
    }

    private LinearLayout rowLink(int iconRes, String title, String sub) {
        return rowLink(iconRes, title, sub, false);
    }

    private LinearLayout rowLink(int iconRes, String title, String sub, boolean danger) {
        LinearLayout row = Ui.row(host);
        row.setPadding(0, Ui.dp(host, 4), 0, Ui.dp(host, 4));
        LinearLayout iconBox = Ui.row(host);
        iconBox.setGravity(android.view.Gravity.CENTER);
        iconBox.setBackground(Ui.bg(danger ? Ui.RED_DARK : 0x1AD8B46A, 10, host));
        iconBox.addView(Ui.icon(host, iconRes, 22, danger ? Ui.RED : Ui.GOLD));
        row.addView(iconBox, new LinearLayout.LayoutParams(Ui.dp(host, 34), Ui.dp(host, 34)));
        LinearLayout col = Ui.col(host);
        col.addView(Ui.tv(host, title, 13.5f, danger ? Ui.RED : Ui.TEXT, true));
        col.addView(Ui.tv(host, sub, 9.5f, Ui.DIM, false));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        clp.leftMargin = Ui.dp(host, 10);
        row.addView(col, clp);
        row.addView(Ui.tv(host, "›", 20, Ui.DIM, false));
        row.setClickable(true);
        row.setFocusable(true);
        return row;
    }

    private View divider() {
        View v = new View(host);
        v.setBackgroundColor(Ui.LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(host, 1));
        lp.topMargin = Ui.dp(host, 5);
        lp.bottomMargin = Ui.dp(host, 5);
        v.setLayoutParams(lp);
        return v;
    }

    void onShown() {
        loadModel();
        scanNode();
        host.refreshNow();
    }

    void onHidden() {
    }

    void onStatus(JSONObject o) {
        if (o == null) return;
        int mode = Ui.integer(o, "mode", 0);
        if (mode != lastMode) {
            lastMode = mode;
            for (ModeCard m : modes) m.paintSelected(m.value == mode);
        }
        int ma = Ui.integer(o, "maxFcc", 0);
        if (ma < MIN_MA || ma > MAX_MA) ma = MIN_MA;
        if (!seek.isPressed() && !applying && ma != lastMa) {
            lastMa = ma;
            suppress = true;
            setSeek(ma);
            suppress = false;
        }
    }

    private void setSeek(int ma) {
        ma = Math.max(MIN_MA, Math.min(MAX_MA, ma));
        seek.setProgress((ma - MIN_MA) / STEP_MA);
        currentValue.setText(String.valueOf(ma));
    }

    private void applyCurrent(int ma) {
        if (applying) return;
        applying = true;
        currentHint.setText("正在写入 " + ma + "mA…");
        seek.postDelayed(() -> applying = false, 1600);
        host.action("act=pwrlimit&v=" + ma, ma + "mA 已写入", () -> {
            applying = false;
            currentHint.setText("已写入；如果数值被系统改回，说明节点被驱动锁住");
        });
    }

    private void confirmRelease() {
        SheetDialog d = SheetDialog.create(host, "一键交还官方", "停止保护进程并还原软件改动");
        d.addNote("会停止保护进程、还原温度伪装和电流改动，把充电完全交回系统。确定吗？");
        d.dangerButton("确定交还", () -> host.action("act=release", "已交还官方"));
        d.ghostButton("取消", null);
        d.show();
    }

    private void loadModel() {
        Api.call(host, "act=modelgear", o -> {
            if (o == null || o.optInt("ok", 0) != 1) return;
            String name = Ui.str(o, "name", "未适配机型");
            String code = Ui.str(o, "code", "GEN");
            String type = Ui.str(o, "type", "通用");
            int manual = Ui.integer(o, "manual", 0);
            int ma = Ui.integer(o, "ma", 0);
            int pw = Ui.integer(o, "pw", 0);
            sugMa = ma;
            modelName.setText(name);
            modelMeta.setText(code + " · " + type + (manual == 1 ? " · 手动指定" : ""));
            sugText.setText(ma > 0 ? "建议 " + pw + "W / " + ma + "mA" : "暂无建议值");
            if (ma > 0 && !seek.isPressed()) setSeek(ma);
        });
    }

    private void scanNode() {
        Api.call(host, "act=pwrscan", o -> {
            if (o == null || o.optInt("ok", 0) != 1) return;
            String node = Ui.str(o, "node", "");
            String unit = Ui.str(o, "unit", "");
            int cur = Ui.integer(o, "cur", 0);
            if (node.length() > 0) {
                nodeInfo.setText("节点：" + node + "（" + unit + "，当前 " + cur + "mA）");
                if (cur > 0 && !seek.isPressed()) setSeek(cur);
            } else {
                nodeInfo.setText("没有找到可写电流节点；温度伪装和档位仍然可用");
            }
        });
    }

    private void showModelPicker() {
        Api.call(host, "act=modelgearlist", o -> {
            if (o == null || o.optInt("ok", 0) != 1) {
                host.toast("机型表读取失败");
                return;
            }
            JSONArray arr = o.optJSONArray("models");
            if (arr == null) {
                host.toast("机型表为空");
                return;
            }
            final List<String> codes = new ArrayList<>();
            final List<String> labels = new ArrayList<>();
            codes.add("auto");
            labels.add("自动识别（推荐）");
            for (int i = 0; i < arr.length(); i++) {
                JSONObject m = arr.optJSONObject(i);
                if (m == null) continue;
                String code = m.optString("code", "");
                if (code.length() == 0) continue;
                codes.add(code);
                labels.add(code + " · " + m.optString("name", "") + " · "
                        + m.optInt("ma", 0) + "mA"
                        + ("自造标识".equals(m.optString("type", "")) ? " · 未验证" : ""));
            }
            String[] items = labels.toArray(new String[0]);
            new AlertDialog.Builder(host)
                    .setTitle("手动指定机型")
                    .setItems(items, (d, which) -> {
                        String code = codes.get(which);
                        host.action("act=modelgearset&v=" + code, "机型已更新", this::loadModel);
                    })
                    .setNegativeButton("取消", null)
                    .show();
        });
    }

    private final class ModeCard extends LinearLayout {
        final int value;
        final TextView title;
        private final TextView desc;

        ModeCard(String value, String titleText, String descText) {
            super(host);
            this.value = Integer.parseInt(value);
            setOrientation(VERTICAL);
            setPadding(Ui.dp(host, 12), Ui.dp(host, 11), Ui.dp(host, 10), Ui.dp(host, 11));
            title = Ui.tv(host, titleText, 13.5f, Ui.TEXT, true);
            desc = Ui.tv(host, descText, 9.5f, Ui.DIM, false);
            addView(title);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Ui.dp(host, 3);
            addView(desc, lp);
            paintSelected(false);
        }

        void paintSelected(boolean on) {
            setBackground(on ? Ui.stroke(0x24D8B46A, 13, 0x7AD8B46A, 1, host)
                    : Ui.stroke(Ui.CARD_2, 13, Ui.LINE, 1, host));
            title.setTextColor(on ? Ui.GOLD_SOFT : Ui.TEXT);
            desc.setTextColor(on ? 0xF3E4BD : Ui.DIM);
        }
    }
}
