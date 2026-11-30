package com.xuehua.iqoocharge;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/** 设置页与各类原生弹窗。 */
final class SettingsPage extends ScrollView {
    private final MainActivity host;
    private final TextView rootSub;
    private final TextView deviceSub;
    private JSONObject status;

    SettingsPage(MainActivity host) {
        super(host);
        this.host = host;
        setFillViewport(true);
        setBackgroundColor(Ui.BG);
        setClipToPadding(false);
        setPadding(Ui.dp(host, 16), Ui.dp(host, 6), Ui.dp(host, 16), Ui.dp(host, 24));
        LinearLayout content = Ui.col(host);
        addView(content, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        content.addView(Ui.tv(host, "设置", 23, Ui.TEXT, true));
        content.addView(Ui.tv(host, "软件 " + BuildConfig.VERSION_NAME + " · 原生界面", 10.5f, Ui.MUTED, false));

        LinearLayout group1 = group("充电与保护");
        rootSub = addRow(group1, "R", "Root 权限", "检测中…", false,
                () -> host.checkRoot());
        addRow(group1, "T", "温度伪装", "让系统读到更低的电池温度", false,
                this::showTempDialog);
        addRow(group1, "P", "高级参数", "硬停温度、自控温度线、最大电流", false,
                () -> host.showAdvancedDialog());
        addRow(group1, "F", "电流策略 FCCC", "按温度分档自动降电流", false,
                () -> host.showFcccDialog());
        addRow(group1, "X", "高级工具", "保护进程、风扇、日志清理", false,
                this::showToolsDialog);
        Ui.add(content, group1, 0, 14, 0, 12);

        LinearLayout group2 = group("软件");
        deviceSub = addRow(group2, "D", "设备信息", "读取中…", false,
                this::showDeviceDialog);
        addRow(group2, "L", "运行日志", "查看最近的保护与充电记录", false,
                () -> host.showLogDialog());
        addRow(group2, "U", "检查软件更新", "打开 GitHub Releases", false,
                this::openReleases);
        addRow(group2, "A", "关于软件", "版本、作者与赞赏码", false,
                this::showAboutDialog);
        Ui.add(content, group2, 0, 0, 0, 12);

        LinearLayout group3 = group("危险操作");
        addRow(group3, "!", "一键交还官方", "停止保护进程并还原软件改动", true,
                this::confirmRelease);
        Ui.add(content, group3, 0, 0, 0, 8);
        Ui.add(content, Ui.tv(host, "这个软件免费开源。没有 Root 时只能查看，不能改充电参数。",
                9.5f, Ui.DIM, false), 0, 4, 0, 0);
    }

    private LinearLayout group(String title) {
        LinearLayout wrap = Ui.col(host);
        Ui.add(wrap, Ui.tv(host, title, 11, Ui.MUTED, true), 0, 0, 0, 6);
        LinearLayout card = Ui.card(host);
        card.setPadding(Ui.dp(host, 4), Ui.dp(host, 4), Ui.dp(host, 4), Ui.dp(host, 4));
        wrap.addView(card, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        wrap.setTag(card);
        // 返回 card，由调用方添加行；标题已在 wrap 中
        return new GroupLayout(wrap, card);
    }

    /** 兼容 group() 的返回：真正装行的是内部 card。 */
    private final class GroupLayout extends LinearLayout {
        final LinearLayout card;
        GroupLayout(LinearLayout wrap, LinearLayout card) {
            super(host);
            this.card = card;
            setOrientation(VERTICAL);
            addView(wrap, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        @Override
        public void addView(View child) {
            card.addView(child);
        }
    }

    private TextView addRow(LinearLayout group, String icon, String title, String sub,
                            boolean danger, Runnable click) {
        LinearLayout row = Ui.row(host);
        row.setPadding(Ui.dp(host, 12), Ui.dp(host, 11), Ui.dp(host, 12), Ui.dp(host, 11));
        row.setClickable(true);
        row.setFocusable(true);
        TextView ic = Ui.tv(host, icon, 12, danger ? Ui.RED : Ui.GREEN, true);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(Ui.bg(danger ? Ui.RED_DARK : Ui.GREEN_DARK, 10, host));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(Ui.dp(host, 30), Ui.dp(host, 30));
        row.addView(ic, ilp);
        LinearLayout col = Ui.col(host);
        TextView t = Ui.tv(host, title, 13.5f, danger ? Ui.RED : Ui.TEXT, true);
        TextView s = Ui.tv(host, sub, 9.5f, Ui.DIM, false);
        col.addView(t);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(host, 2);
        col.addView(s, slp);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        clp.leftMargin = Ui.dp(host, 10);
        row.addView(col, clp);
        row.addView(Ui.tv(host, "›", 20, Ui.DIM, false));
        row.setOnClickListener(v -> click.run());
        row.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        GroupLayout g = (GroupLayout) group;
        g.addView(row);
        return s;
    }

    void onStatus(JSONObject o) {
        status = o;
        if (o == null) return;
        String brand = Ui.clean(Ui.str(o, "brand", ""));
        String model = Ui.clean(Ui.str(o, "model", ""));
        String plat = Ui.clean(Ui.str(o, "platName", ""));
        String sub = (brand + " " + model).trim();
        if (sub.length() == 0) sub = "未识别";
        if (plat.length() > 0) sub += " · " + plat;
        deviceSub.setText(sub);
    }

    void setRootState(int state, String message) {
        if (state == 1) {
            rootSub.setText("已授权 · " + Ui.clean(message));
            rootSub.setTextColor(Ui.GREEN);
        } else if (state == -1) {
            rootSub.setText("未授权 · 点击重新检测");
            rootSub.setTextColor(Ui.RED);
        } else {
            rootSub.setText("检测中…");
            rootSub.setTextColor(Ui.GOLD);
        }
    }

    private void openReleases() {
        host.openUrl("https://github.com/aa1702501963-debug/iQOO-gt/releases");
    }

    private void confirmRelease() {
        new AlertDialog.Builder(host)
                .setTitle("一键交还官方")
                .setMessage("会停止保护进程、还原温度伪装和电流改动，把充电完全交回系统。确定吗？")
                .setPositiveButton("确定交还", (d, w) -> host.action("act=release", "已交还官方"))
                .setNegativeButton("取消", null)
                .show();
    }

    private void showDeviceDialog() {
        JSONObject o = status == null ? new JSONObject() : status;
        String msg = "软件版本：" + BuildConfig.VERSION_NAME + "\n"
                + "界面：原生\n"
                + "作者：雪花\n\n"
                + "品牌：" + Ui.clean(Ui.str(o, "brand", "—")) + "\n"
                + "机型：" + Ui.clean(Ui.str(o, "model", "—")) + "\n"
                + "设备代号：" + Ui.clean(Ui.str(o, "device", "—")) + "\n"
                + "平台：" + Ui.clean(Ui.str(o, "platName", "—")) + "\n"
                + "SoC：" + Ui.clean(Ui.str(o, "socModel", "—")) + "\n"
                + "当前档位：" + Ui.clean(Ui.str(o, "modeName", "—")) + "\n"
                + "保护进程：" + (Ui.integer(o, "daemon", 0) == 1 ? "运行中" : "未运行") + "\n"
                + "Root：" + (host.isRootGranted() ? "已授权" : "未授权");
        new AlertDialog.Builder(host).setTitle("设备信息").setMessage(msg)
                .setPositiveButton("关闭", null).show();
    }

    private void showAboutDialog() {
        String msg = "iQOO充电管理 · 原生软件版\n\n"
                + "软件版本：" + BuildConfig.VERSION_NAME + "\n"
                + "作者：雪花\n\n"
                + "按温度限制功率、到线停充、充电定时、可选温度伪装。\n"
                + "所有充电操作都通过 Root 执行。\n\n"
                + "这个软件从第一版到现在一直免费开源。\n"
                + "如果它帮到了你，可以请作者喝杯咖啡。\n\n"
                + "github.com/aa1702501963-debug/iQOO-gt";
        new AlertDialog.Builder(host)
                .setTitle("关于软件")
                .setMessage(msg)
                .setPositiveButton("关闭", null)
                .setNeutralButton("赞赏码", (d, w) -> host.showRewardDialog(true))
                .show();
    }

    private void showToolsDialog() {
        final String[] items = {"启动保护进程", "停止保护进程", "重新扫描充电节点",
                "风扇：开启", "风扇：关闭", "清空运行日志"};
        new AlertDialog.Builder(host)
                .setTitle("高级工具")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            host.action("act=daemon&v=start", "保护进程已启动");
                            break;
                        case 1:
                            host.action("act=daemon&v=stop", "保护进程已停止");
                            break;
                        case 2:
                            host.action("act=pwrscan", "节点已重新扫描");
                            break;
                        case 3:
                            host.action("act=fan&v=on", "风扇控制已开启");
                            break;
                        case 4:
                            host.action("act=fan&v=off", "风扇控制已关闭");
                            break;
                        default:
                            host.action("act=logclear", "日志已清空");
                            break;
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showTempDialog() {
        Api.call(host, "act=tpget", o -> {
            JSONObject zone = null;
            JSONArray zones = o == null ? null : o.optJSONArray("zones");
            if (zones != null) {
                for (int i = 0; i < zones.length(); i++) {
                    JSONObject z = zones.optJSONObject(i);
                    if (z != null && "batt".equals(z.optString("k"))) {
                        zone = z;
                        break;
                    }
                }
            }
            final int[] target = {zone == null ? 38 : zone.optInt("t", 38)};
            boolean on = zone != null && zone.optInt("on", 0) == 1;

            LinearLayout box = formBox();
            box.addView(Ui.tv(host, "只伪装电池这一路。真实温度仍用于保护，不会真的把手机烧了。",
                    10, Ui.MUTED, false));
            LinearLayout swRow = Ui.row(host);
            swRow.setPadding(0, Ui.dp(host, 12), 0, Ui.dp(host, 8));
            swRow.addView(Ui.tv(host, "伪装电池温度", 13, Ui.TEXT, true),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            Switch sw = new Switch(host);
            sw.setChecked(on);
            swRow.addView(sw);
            box.addView(swRow, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            TextView value = Ui.tv(host, target[0] + "℃", 26, Ui.GREEN, true);
            box.addView(value);
            SeekBar seek = new SeekBar(host);
            seek.setMax(40);
            seek.setProgress(target[0] - 25);
            seek.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.GREEN));
            seek.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.GREEN));
            box.addView(seek, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            TextView note = Ui.tv(host, "建议比真实温度低 3~5℃；低 10℃ 以上系统可能放得太开。",
                    9.5f, Ui.DIM, false);
            box.addView(note);
            if (zone != null) {
                String st = zone.optString("st", "none");
                String m = zone.optString("m", "none");
                box.addView(Ui.tv(host, "状态：" + tempState(st) + " · 方式 " + m
                        + " · 生效 " + zone.optInt("ok", 0) + "/" + zone.optInt("total", 0),
                        9.5f, Ui.DIM, false));
            }
            seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                    target[0] = 25 + progress;
                    value.setText(target[0] + "℃");
                }
                @Override public void onStartTrackingTouch(SeekBar bar) {}
                @Override public void onStopTrackingTouch(SeekBar bar) {}
            });

            AlertDialog d = new AlertDialog.Builder(host)
                    .setTitle("温度伪装")
                    .setView(box)
                    .setPositiveButton("保存", null)
                    .setNeutralButton("全部关闭", (dd, w) ->
                            host.action("act=tpalloff", "温度伪装已全部关闭"))
                    .setNegativeButton("取消", null)
                    .create();
            d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_POSITIVE)
                    .setOnClickListener(v -> {
                        String q = "act=tpset&z=batt&on=" + (sw.isChecked() ? 1 : 0)
                                + "&t=" + target[0];
                        host.action(q, sw.isChecked() ? "伪装已开启" : "伪装已关闭", null);
                        d.dismiss();
                    }));
            d.show();
            Window win = d.getWindow();
            if (win != null) win.setLayout(
                    (int) (host.getResources().getDisplayMetrics().widthPixels * 0.90),
                    WindowManager.LayoutParams.WRAP_CONTENT);
        });
    }

    private String tempState(String st) {
        if ("ok".equals(st)) return "已生效";
        if ("part".equals(st)) return "部分生效";
        if ("ro".equals(st)) return "节点只读";
        return "未生效";
    }

    private LinearLayout formBox() {
        LinearLayout box = Ui.col(host);
        box.setPadding(Ui.dp(host, 20), Ui.dp(host, 8), Ui.dp(host, 20), Ui.dp(host, 4));
        return box;
    }

    private EditText field(LinearLayout box, String label, String value, String unit) {
        LinearLayout row = Ui.row(host);
        row.setPadding(0, Ui.dp(host, 7), 0, Ui.dp(host, 7));
        row.addView(Ui.tv(host, label, 12, Ui.MUTED, false),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        EditText e = new EditText(host);
        e.setText(value);
        e.setTextColor(Ui.TEXT);
        e.setTextSize(13);
        e.setSingleLine(true);
        e.setGravity(Gravity.END);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setBackground(Ui.stroke(Ui.CARD_2, 9, 0x1FFFFFFF, 1, host));
        e.setPadding(Ui.dp(host, 8), Ui.dp(host, 5), Ui.dp(host, 8), Ui.dp(host, 5));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(Ui.dp(host, 84),
                LinearLayout.LayoutParams.WRAP_CONTENT);
        row.addView(e, elp);
        if (unit.length() > 0) {
            TextView u = Ui.tv(host, unit, 10, Ui.DIM, false);
            LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            ulp.leftMargin = Ui.dp(host, 5);
            row.addView(u, ulp);
        }
        box.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return e;
    }

    void showAdvancedDialog() {
        JSONObject o = status == null ? new JSONObject() : status;
        LinearLayout box = formBox();
        box.addView(Ui.tv(host, "温度单位 ℃；最大电流单位 mA。保存后档位保持不变。",
                9.5f, Ui.MUTED, false));
        EditText hard = field(box, "硬停温度", Ui.one(Ui.num(o, "hardT", 450) / 10.0), "℃");
        EditText up = field(box, "自控停充温度", Ui.one(Ui.num(o, "cusTUp", 400) / 10.0), "℃");
        EditText down = field(box, "自控恢复温度", Ui.one(Ui.num(o, "cusTDown", 380) / 10.0), "℃");
        EditText power = field(box, "自控功率上限",
                String.valueOf((int) Ui.num(o, "cusPwr", 45)), "W");
        EditText max = field(box, "最大充电电流",
                String.valueOf(Ui.integer(o, "maxFcc", 17600)), "mA");
        ScrollView scroll = new ScrollView(host);
        scroll.addView(box, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        AlertDialog d = new AlertDialog.Builder(host)
                .setTitle("高级参数")
                .setView(scroll)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    Double h = parse(hard), u = parse(up), dn = parse(down);
                    Double p = parse(power), m = parse(max);
                    if (h == null || u == null || dn == null || p == null || m == null) {
                        host.toast("请填写数字");
                        return;
                    }
                    String q = "act=setall"
                            + "&HARD_T=" + Math.round(h * 10)
                            + "&CUS_T_UP=" + Math.round(u * 10)
                            + "&CUS_T_DOWN=" + Math.round(dn * 10)
                            + "&CUS_PWR_W=" + Math.round(p)
                            + "&MAX_FCC=" + Math.round(m);
                    host.action(q, "参数已保存", null);
                    d.dismiss();
                }));
        d.show();
        Window win = d.getWindow();
        if (win != null) win.setLayout(
                (int) (host.getResources().getDisplayMetrics().widthPixels * 0.92),
                WindowManager.LayoutParams.WRAP_CONTENT);
    }

    void showFcccDialog() {
        JSONObject o = status == null ? new JSONObject() : status;
        LinearLayout box = formBox();
        box.addView(Ui.tv(host, "只在「极速」「自己调」两个档位执行；低温档和原厂档不参与。",
                9.5f, Ui.MUTED, false));
        LinearLayout swRow = Ui.row(host);
        swRow.setPadding(0, Ui.dp(host, 10), 0, Ui.dp(host, 4));
        swRow.addView(Ui.tv(host, "按温度自动调电流", 13, Ui.TEXT, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = new Switch(host);
        sw.setChecked(Ui.integer(o, "fcccCfg", 0) == 1);
        swRow.addView(sw);
        box.addView(swRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        EditText target = field(box, "目标电流",
                String.valueOf(Ui.integer(o, "fcccTarget", 12000)), "mA");
        EditText up = field(box, "降档温度",
                Ui.one(Ui.num(o, "fcccTempUp", 430) / 10.0), "℃");
        EditText down = field(box, "恢复温度",
                Ui.one(Ui.num(o, "fcccTempDown", 400) / 10.0), "℃");
        EditText dz = field(box, "死区",
                String.valueOf(Ui.integer(o, "fcccDeadzone", 200)), "mA");
        EditText clamp = field(box, "本层封顶（0=不限）",
                String.valueOf(Ui.integer(o, "fcccClamp", 0)), "mA");
        box.addView(Ui.tv(host, "降档温度要高于恢复温度；只会把电流压小，不会超过最大电流。",
                9.5f, Ui.DIM, false));
        ScrollView scroll = new ScrollView(host);
        scroll.addView(box, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        AlertDialog d = new AlertDialog.Builder(host)
                .setTitle("电流策略 FCCC")
                .setView(scroll)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .create();
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    Double t = parse(target), u = parse(up), dn = parse(down);
                    Double z = parse(dz), c = parse(clamp);
                    if (t == null || u == null || dn == null || z == null || c == null) {
                        host.toast("请填写数字");
                        return;
                    }
                    String q = "act=setall"
                            + "&FCCC_ENABLE=" + (sw.isChecked() ? 1 : 0)
                            + "&FCCC_TARGET_MA=" + Math.round(t)
                            + "&FCCC_TEMP_UP=" + Math.round(u * 10)
                            + "&FCCC_TEMP_DOWN=" + Math.round(dn * 10)
                            + "&FCCC_DEADZONE=" + Math.round(z)
                            + "&FCCC_MAX_CLAMP=" + Math.round(c)
                            + "&FCCC_MODE=" + Ui.integer(o, "fcccMode", 3);
                    host.action(q, sw.isChecked() ? "电流策略已开启" : "电流策略已关闭", null);
                    d.dismiss();
                }));
        d.show();
        Window win = d.getWindow();
        if (win != null) win.setLayout(
                (int) (host.getResources().getDisplayMetrics().widthPixels * 0.92),
                WindowManager.LayoutParams.WRAP_CONTENT);
    }

    private Double parse(EditText e) {
        try {
            return Double.parseDouble(e.getText().toString().trim());
        } catch (Exception ex) {
            return null;
        }
    }
}
