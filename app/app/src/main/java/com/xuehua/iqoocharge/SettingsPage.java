package com.xuehua.iqoocharge;

import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/** 设置页与各类原生弹层，外观和操作对齐旧版脚本。 */
final class SettingsPage extends ScrollView {
    private final MainActivity host;
    private final TextView rootSub;
    private final TextView deviceSub;
    private JSONObject status;

    SettingsPage(MainActivity host) {
        super(host);
        this.host = host;
        setFillViewport(true);
        setBackgroundColor(android.R.color.transparent);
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
        addRow(group2, "U", "检查软件更新", "下载最新 APK 安装包", false,
                this::openUpdateDialog);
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
        return new GroupLayout(wrap, card);
    }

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
        TextView ic = Ui.tv(host, icon, 12, danger ? Ui.RED : Ui.GOLD, true);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(Ui.bg(danger ? Ui.RED_DARK : 0x1AD8B46A, 10, host));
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
        ((GroupLayout) group).addView(row);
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

    private void confirmRelease() {
        SheetDialog d = SheetDialog.create(host, "一键交还官方", "停止保护进程并还原软件改动");
        d.addNote("会停止保护进程、还原温度伪装和电流改动，把充电完全交回系统。确定吗？");
        d.dangerButton("确定交还", () -> host.action("act=release", "已交还官方"));
        d.ghostButton("取消", null);
        d.show();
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
        TextView body = Ui.mono(host, msg, 11, Ui.TEXT);
        body.setLineSpacing(0, 1.6f);
        SheetDialog d = SheetDialog.create(host, "设备信息", "型号 · 平台 · 温控档");
        d.addBody(body);
        d.primaryButton("关闭", null);
        d.show();
    }

    private void showAboutDialog() {
        SheetDialog d = SheetDialog.create(host, "关于软件", BuildConfig.VERSION_NAME + " · 作者 雪花");
        d.addNote("按温度限制功率、到线停充、充电定时、可选温度伪装。所有充电操作都通过 Root 执行。");
        d.addNote("这个软件从第一版到现在一直免费开源。如果它帮到了你，可以请作者喝杯咖啡。");
        d.addNote("github.com/aa1702501963-debug/iQOO-gt");
        d.primaryButton("赞赏码", () -> host.showRewardDialog(true));
        d.ghostButton("关闭", null);
        d.show();
    }

    private void showToolsDialog() {
        SheetDialog d = SheetDialog.create(host, "高级工具", "守护 · 风扇 · 日志");
        String[][] items = {
                {"启动保护进程", "act=daemon&v=start", "保护进程已启动"},
                {"停止保护进程", "act=daemon&v=stop", "保护进程已停止"},
                {"重新扫描充电节点", "act=pwrscan", "节点已重新扫描"},
                {"风扇：开启", "act=fan&v=on", "风扇控制已开启"},
                {"风扇：关闭", "act=fan&v=off", "风扇控制已关闭"},
                {"清空运行日志", "act=logclear", "日志已清空"}
        };
        for (String[] item : items) {
            TextView b = Ui.button(host, item[0], false);
            Ui.add(d.body(), b, 0, 0, 0, 8);
            b.setOnClickListener(v -> host.action(item[1], item[2]));
        }
        d.primaryButton("完成", null);
        d.show();
    }

    private void openUpdateDialog() {
        SheetDialog d = SheetDialog.create(host, "检查软件更新", "只检查 APK 安装包");
        TextView current = Ui.tv(host, "当前版本：" + BuildConfig.VERSION_NAME, 16, Ui.TEXT, true);
        current.setGravity(Gravity.CENTER);
        Ui.add(d.body(), current, 0, 4, 0, 10);
        TextView status = Ui.note(host, "正在连接仓库…");
        d.addBody(status);
        TextView download = Ui.button(host, "下载最新 APK", true);
        download.setVisibility(View.GONE);
        Ui.add(d.body(), download, 0, 10, 0, 0);
        d.ghostButton("完成", null);
        d.show();

        UpdateChecker.check(host, o -> host.runOnUiThread(() -> {
            if (o == null || o.optInt("ok", 0) != 1) {
                status.setText(Ui.clean(o == null ? "检查失败" : o.optString("msg", "检查失败")));
                return;
            }
            int has = o.optInt("hasUpdate", 0);
            String latest = Ui.str(o, "latest", "");
            String changelog = Ui.clean(o.optString("changelog", ""));
            if (has == 1) {
                status.setText("发现新版本 " + latest + "\n当前 " + o.optString("current", "")
                        + (changelog.length() > 0 ? "\n\n" + changelog : ""));
                download.setVisibility(View.VISIBLE);
                String url = o.optString("url", "");
                download.setOnClickListener(v -> host.openUrl(url));
            } else {
                status.setText("已经是最新版本\n当前 " + o.optString("current", "")
                        + (changelog.length() > 0 ? "\n\n" + changelog : ""));
                download.setVisibility(View.GONE);
            }
        }));
    }

    private JSONObject findZone(JSONArray zones, String key) {
        if (zones == null) return null;
        for (int i = 0; i < zones.length(); i++) {
            JSONObject z = zones.optJSONObject(i);
            if (z != null && key.equals(z.optString("k", ""))) return z;
        }
        return null;
    }

    private String fmtTemp(double v) {
        if (v <= 0) return "—";
        if (v < 700) v = v / 10.0;
        return Ui.one(v) + "℃";
    }

    private String mLabel(String m) {
        if ("bind".equals(m)) return "读取层伪装";
        if ("write".equals(m)) return "直接写节点";
        if ("ro".equals(m)) return "只读，未生效";
        return "未接管";
    }

    private String tempState(String st, JSONObject z) {
        if (z == null || z.optInt("on", 0) != 1) return "未开启";
        int ok = z.optInt("ok", 0);
        int total = z.optInt("total", 0);
        if ("ok".equals(st)) return "已生效 · " + mLabel(z.optString("m", "")) + " · " + ok + "/" + total + " 节点";
        if ("part".equals(st)) return "部分生效 · " + ok + "/" + total + " 节点";
        if ("ro".equals(st)) return "本机只读，未生效";
        return "已开启，但没接管到节点";
    }

    private void showTempDialog() {
        Api.call(host, "act=tpget", o -> {
            JSONObject foundZone = findZone(o == null ? null : o.optJSONArray("zones"), "batt");
            final JSONObject zone = foundZone == null ? new JSONObject() : foundZone;
            SheetDialog d = SheetDialog.create(host, "温度伪装", "让系统只读到你想给的温度");

            LinearLayout head = Ui.row(host);
            TextView title = Ui.tv(host, "电池温度", 15, Ui.TEXT, true);
            LinearLayout titleCol = Ui.col(host);
            titleCol.addView(title);
            titleCol.addView(Ui.tv(host, "系统判断能不能快充就看这一路", 10, Ui.MUTED, false));
            head.addView(titleCol, new LinearLayout.LayoutParams(0,
                    LinearLayout.LayoutParams.WRAP_CONTENT, 1));
            Switch sw = new Switch(host);
            sw.setChecked(zone.optInt("on", 0) == 1);
            head.addView(sw);
            d.addBody(head);

            TextView big = Ui.tv(host, fmtTemp(zone.optDouble("cur", 0)), 34, Ui.TEXT, true);
            big.setGravity(Gravity.CENTER);
            Ui.add(d.body(), big, 0, 12, 0, 0);
            TextView target = Ui.tv(host, "目标 " + zone.optInt("t", 38) + "℃ · "
                    + tempState(zone.optString("st", "none"), zone), 11, Ui.MUTED, false);
            target.setGravity(Gravity.CENTER);
            Ui.add(d.body(), target, 0, 4, 0, 10);
            d.addNote("开关打开后，软件会让系统读到你设定的温度；真实温度仍用于保护，不会把手机烧了。点这一行可单独调目标值。");

            View.OnClickListener openDetail = v -> openZoneDetail(zone);
            head.setOnClickListener(openDetail);
            target.setOnClickListener(openDetail);

            sw.setOnCheckedChangeListener((button, checked) -> host.action(
                    "act=tpset&z=batt&on=" + (checked ? 1 : 0) + "&t=" + zone.optInt("t", 38),
                    checked ? "伪装已开启" : "伪装已关闭"));

            d.dangerButton("全部关闭并还原", () -> host.action("act=tpalloff", "温度伪装已全部关闭"));
            d.ghostButton("强制还原", () -> host.action("act=tpsafe", "已强制还原"));
            d.primaryButton("完成", null);
            d.show();
        });
    }

    private void openZoneDetail(JSONObject z) {
        if (z == null) z = new JSONObject();
        final int[] target = {z.optInt("t", 38)};
        boolean on = z.optInt("on", 0) == 1;
        SheetDialog d = SheetDialog.create(host, "电池温度", "系统判断能不能快充就看这一路");

        TextView current = Ui.tv(host, fmtTemp(z.optDouble("cur", 0)), 42, Ui.TEXT, true);
        current.setGravity(Gravity.CENTER);
        Ui.add(d.body(), current, 0, 6, 0, 0);
        TextView sub = Ui.tv(host, "系统现在读到的温度\n开启前真实温度：" + fmtTemp(z.optDouble("before", 0)),
                11, Ui.MUTED, false);
        sub.setGravity(Gravity.CENTER);
        Ui.add(d.body(), sub, 0, 4, 0, 12);

        LinearLayout sliderRow = Ui.row(host);
        SeekBar seek = new SeekBar(host);
        seek.setMax(40);
        seek.setProgress(target[0] - 25);
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(Ui.GOLD));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(Ui.GOLD));
        TextView value = Ui.tv(host, target[0] + "℃", 17, Ui.GOLD_SOFT, true);
        sliderRow.addView(seek, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                Ui.dp(host, 64), LinearLayout.LayoutParams.WRAP_CONTENT);
        vlp.leftMargin = Ui.dp(host, 10);
        sliderRow.addView(value, vlp);
        d.addBody(sliderRow);
        d.addNote("拖到目标值，松手就生效。设得太低会让系统以为很凉、可能放开充电；设得太高会提前限速。");

        LinearLayout grid = detailGrid(z, target[0]);
        d.addBody(grid);

        String method = z.optString("m", "none");
        if ("ro".equals(method)) d.addNote("这一路在当前内核上完全只读，软件没法接管。可以换内核，或只开其他能生效的路。");
        else if ("write".equals(method)) d.addNote("内核不允许挂载替身，软件退回到直接写可写节点。只写进去的那部分会生效，只读节点还是真实值。");
        else if ("bind".equals(method)) d.addNote("读取层伪装已接管：系统、游戏、温控 HAL 打开这些节点，读到的都是目标值。");

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                target[0] = 25 + progress;
                value.setText(target[0] + "℃");
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {
                host.action("act=tpset&z=batt&on=1&t=" + target[0], "已设为 " + target[0] + "℃");
            }
        });

        if (on) {
            d.dangerButton("关闭这一路", () -> host.action("act=tpset&z=batt&on=0", "伪装已关闭"));
        } else {
            d.primaryButton("开启这一路", () -> host.action(
                    "act=tpset&z=batt&on=1&t=" + target[0], "已开启并设为 " + target[0] + "℃"));
        }
        d.ghostButton("返回", null);
        d.show();
    }

    private LinearLayout detailGrid(JSONObject z, int targetTemp) {
        LinearLayout grid = Ui.col(host);
        String[][] items = {
                {"生效方式", mLabel(z.optString("m", "none"))},
                {"已接管节点", z.optInt("ok", 0) + " / " + z.optInt("total", 0)},
                {"目标温度", targetTemp + "℃"},
                {"当前状态", tempState(z.optString("st", "none"), z)}
        };
        for (int r = 0; r < 2; r++) {
            LinearLayout row = Ui.row(host);
            for (int c = 0; c < 2; c++) {
                int idx = r * 2 + c;
                LinearLayout cell = Ui.col(host);
                cell.setPadding(Ui.dp(host, 11), Ui.dp(host, 10), Ui.dp(host, 11), Ui.dp(host, 10));
                cell.setBackground(Ui.stroke(0x99101A3A, 12, Ui.LINE, 1, host));
                cell.addView(Ui.tv(host, items[idx][0], 10, Ui.MUTED, false));
                TextView v = Ui.tv(host, items[idx][1], 12.5f, Ui.TEXT, true);
                Ui.add(cell, v, 0, 3, 0, 0);
                row.addView(cell, new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                if (c == 0) {
                    LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) row.getChildAt(0).getLayoutParams();
                    clp.rightMargin = Ui.dp(host, 8);
                }
            }
            grid.addView(row, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            if (r == 0) {
                LinearLayout.LayoutParams glp = (LinearLayout.LayoutParams) grid.getChildAt(0).getLayoutParams();
                glp.topMargin = Ui.dp(host, 8);
            }
        }
        return grid;
    }

    private EditText field(LinearLayout box, String label, String value, String unit) {
        LinearLayout row = Ui.row(host);
        row.setPadding(0, Ui.dp(host, 10), 0, Ui.dp(host, 10));
        row.addView(Ui.tv(host, label, 12.5f, Ui.MUTED, false),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        EditText e = new EditText(host);
        e.setText(value);
        e.setTextColor(Ui.TEXT);
        e.setTextSize(13);
        e.setSingleLine(true);
        e.setGravity(Gravity.END);
        e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        e.setBackground(Ui.stroke(0xCC0C142C, 9, 0x17FFF6DC, 1, host));
        e.setPadding(Ui.dp(host, 8), Ui.dp(host, 5), Ui.dp(host, 8), Ui.dp(host, 5));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(Ui.dp(host, 96),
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
        SheetDialog d = SheetDialog.create(host, "高级参数", "停充温度 · 功率 · 电流");
        d.addNote("温度单位 ℃；最大电流单位 mA。保存后档位保持不变。");
        EditText hard = field(d.body(), "硬停温度", Ui.one(Ui.num(o, "hardT", 450) / 10.0), "℃");
        EditText up = field(d.body(), "自控停充温度", Ui.one(Ui.num(o, "cusTUp", 400) / 10.0), "℃");
        EditText down = field(d.body(), "自控恢复温度", Ui.one(Ui.num(o, "cusTDown", 380) / 10.0), "℃");
        EditText power = field(d.body(), "自控功率上限",
                String.valueOf((int) Ui.num(o, "cusPwr", 45)), "W");
        EditText max = field(d.body(), "最大充电电流",
                String.valueOf(Ui.integer(o, "maxFcc", 17600)), "mA");

        d.primaryButton("保存", () -> {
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
        });
        d.ghostButton("取消", null);
        d.show();
    }

    void showFcccDialog() {
        JSONObject o = status == null ? new JSONObject() : status;
        SheetDialog d = SheetDialog.create(host, "电流策略 FCCC", "按温度分档降流");
        d.addNote("只在「极速」「自己调」两个档位执行；低温档和原厂档不参与。");
        LinearLayout swRow = Ui.row(host);
        swRow.setPadding(0, Ui.dp(host, 10), 0, Ui.dp(host, 4));
        swRow.addView(Ui.tv(host, "按温度自动调电流", 13, Ui.TEXT, true),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        Switch sw = new Switch(host);
        sw.setChecked(Ui.integer(o, "fcccCfg", 0) == 1);
        swRow.addView(sw);
        d.addBody(swRow);

        EditText target = field(d.body(), "目标电流",
                String.valueOf(Ui.integer(o, "fcccTarget", 12000)), "mA");
        EditText up = field(d.body(), "降档温度",
                Ui.one(Ui.num(o, "fcccTempUp", 430) / 10.0), "℃");
        EditText down = field(d.body(), "恢复温度",
                Ui.one(Ui.num(o, "fcccTempDown", 400) / 10.0), "℃");
        EditText dz = field(d.body(), "死区",
                String.valueOf(Ui.integer(o, "fcccDeadzone", 200)), "mA");
        EditText clamp = field(d.body(), "本层封顶（0=不限）",
                String.valueOf(Ui.integer(o, "fcccClamp", 0)), "mA");
        d.addNote("降档温度要高于恢复温度；只会把电流压小，不会超过最大电流。");

        d.primaryButton("保存", () -> {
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
        });
        d.ghostButton("取消", null);
        d.show();
    }

    private Double parse(EditText e) {
        try {
            return Double.parseDouble(e.getText().toString().trim());
        } catch (Exception ex) {
            return null;
        }
    }
}
