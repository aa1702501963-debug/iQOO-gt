package com.iqoogt.app.ui;

import com.iqoogt.app.MainActivity;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import com.iqoogt.app.BuildConfigLike;
import com.iqoogt.app.Cleanup;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;

/** 所有二级面板（网页版里点开的抽屉） */
public final class Panels {

    private Panels() { }

    private static JSONObject last = new JSONObject();

    public static void keep(JSONObject o) {
        if (o != null) last = o;
    }

    private static int n(String k, int def) { return Api.i(last, k, def); }
    private static String s(String k, String def) { return Api.s(last, k, def); }

    private static ScrollView scrollWrap(Activity a, LinearLayout body) {
        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return sv;
    }

    /* =========================================================
       温度保护线
       ========================================================= */

    public static void openParams(final Activity a) {
        final LinearLayout body = Ui.vbox(a);
        ScrollView sv = scrollWrap(a, body);

        final Param hard = new Param(a, body, "硬停温度", "电池到这温度一定停充，最优先",
                "℃", 300, 450, 5, n("hardT", 470) > 0 ? n("hardT", 470) : 450, true);
        final Param up = new Param(a, body, "停充温度", "「自己调」档用到的停充线",
                "℃", 300, 450, 5, n("cusTUp", 400) > 0 ? n("cusTUp", 400) : 400, true);
        final Param down = new Param(a, body, "起充温度", "降回这条线以下才恢复充电",
                "℃", 300, 450, 5, n("cusTDown", 370) > 0 ? n("cusTDown", 370) : 370, true);

        body.addView(Ui.note(a, "温度线是全局兜底参数；停充 / 起充只对「自己调」档生效，其它档位用各自的固定温度。改完点保存，几秒内生效，不会切换当前档位。温度伪装在「温度伪装」入口单独设置。"));

        Sheet.Opt opt = new Sheet.Opt();
        opt.title = "温度";
        opt.sub = "停充线 · 起充线";
        opt.footLeft = "恢复当前值";
        opt.footRight = "保存温度";
        opt.onFootLeft = new View.OnClickListener() {
            @Override public void onClick(View v) {
                Sheet.closeTop();
                openParams(a);
            }
        };
        opt.onFootRight = new View.OnClickListener() {
            @Override public void onClick(View v) {
                String q = "HARD_T=" + hard.value() + "&CUS_T_UP=" + up.value()
                        + "&CUS_T_DOWN=" + down.value();
                Api.call("setall", q, new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) { MainActivity.toast(err); return; }
                        Sheet.closeTop();
                        MainActivity.toast(Api.s(o, "msg", "温度参数已保存"));
                        MainActivity.requestRefresh(true);
                    }
                });
            }
        };
        Sheet.show(a, opt, sv);
    }

    /* =========================================================
       温度伪装
       ========================================================= */

    public static void openTempSpoof(final Activity a) {
        final LinearLayout body = Ui.vbox(a);
        ScrollView sv = scrollWrap(a, body);

        final boolean on = n("tpoffActive", 0) == 1;
        body.addView(Ui.note(a, on
                ? "当前：已开启，电池温度读数被固定在目标值。"
                : "当前：未开启，模块读的是真实温度。"));

        final Param target = new Param(a, body, "目标温度", "伪装后模块看到的电池温度",
                "℃", 300, 450, 5, 380, true);

        LinearLayout row = Ui.hbox(a);
        LinearLayout.LayoutParams rlp = Ui.matchWrap();
        rlp.topMargin = Theme.dp(a, 10);
        body.addView(row, rlp);

        TextView turnOn = Ui.btnPrimary(a, on ? "重新写入伪装" : "开启伪装");
        row.addView(turnOn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        turnOn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String q = "z=batt&on=1&t=" + (target.value() / 10);
                Api.call("tpset", q, new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) { MainActivity.toast(err); return; }
                        Sheet.closeTop();
                        MainActivity.toast(Api.s(o, "msg", "已写入温度伪装"));
                        MainActivity.requestRefresh(true);
                    }
                });
            }
        });

        TextView off = Ui.btnGhost(a, "全部关闭");
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f);
        olp.leftMargin = Theme.dp(a, 9);
        row.addView(off, olp);
        off.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Api.call("tpalloff", new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) { MainActivity.toast(err); return; }
                        Sheet.closeTop();
                        MainActivity.toast(Api.s(o, "msg", "已全部关闭并还原"));
                        MainActivity.requestRefresh(true);
                    }
                });
            }
        });

        LinearLayout r2 = Ui.hbox(a);
        LinearLayout.LayoutParams r2lp = Ui.matchWrap();
        r2lp.topMargin = Theme.dp(a, 8);
        body.addView(r2, r2lp);
        TextView safe = Ui.btnSmall(a, "强制还原（温度卡住时抢救）");
        r2.addView(safe);
        safe.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Api.call("tpsafe", new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) { MainActivity.toast(err); return; }
                        Sheet.closeTop();
                        MainActivity.toast(Api.s(o, "msg", "已强制还原温度"));
                        MainActivity.requestRefresh(true);
                    }
                });
            }
        });

        body.addView(Ui.note(a, "伪装只改模块读到的电池温度，不改系统真实温度。系统层面（游戏、温控）看到的仍是真实值。关掉后会自动还原，如果卡住就用「强制还原」。"));

        Sheet.Opt opt = new Sheet.Opt();
        opt.title = "温度伪装";
        opt.sub = "把电池读数固定在目标温度";
        opt.footRight = "完成";
        Sheet.show(a, opt, sv);
    }

    /* =========================================================
       自己调（功率参数）
       ========================================================= */

    /* =========================================================
       200W 专用（MODE=6）
       ========================================================= */

    /* 折算系数：口侧→电池侧的转换效率（%，85~100）。首页读的是充电口功率，
       模块写的是电池侧电流，口侧天生高 5~8%，按这个系数折算后两边对得上。 */
    private static int p200CalDef() {
        int c = n("p200cal", 0);
        if (c < 85 || c > 100) { c = 93; }
        return c;
    }

    private static int p200BattW(int w, int cal) {
        return (int) Math.round(w * cal / 100.0);
    }

    /* 瓦数 → 电流：电池侧目标(W)×1000000 ÷ 电池电压(mV)，与 daemon 换算一致 */
    private static int p200Ma(int w, int cal) {
        int vm = n("vbat", 0);
        if (vm <= 0) { vm = 4300; }
        return (int) Math.round(p200BattW(w, cal) * 1000000.0 / vm);
    }

    private static String p200CalcText(int w, int cal) {
        int vm = n("vbat", 0);
        if (vm <= 0) { vm = 4300; }
        int batt = p200BattW(w, cal);
        int ma = p200Ma(w, cal);
        boolean cap = ma > 56000;
        if (cap) { ma = 56000; }
        int real = (int) Math.round(ma * vm / 1000000.0);
        String h = "充电口 " + w + "W · 按 " + cal + "% 折算后电池侧 " + batt + "W → 电压 "
                + Fmt.f1(vm / 1000.0) + "V 换算成 " + ma + "mA";
        if (cap) { h += "（已夹到模块 56A 上限，实际约 " + real + "W）"; }
        return h;
    }

    public static void openP200(final Activity a, final boolean switchAfter) {
        final LinearLayout body = Ui.vbox(a);
        ScrollView sv = scrollWrap(a, body);

        body.addView(Ui.sectionTitle(a, "200W 专用 · 功率"));
        body.addView(Ui.note(a, "只拖瓦数，电流每 3 秒按电池电压自动换算，功率跟着你的设定走。"
                + "越过原厂电流封顶；模块硬上限已提到 56A，单电芯 3.6V 也够 200W。温度保护照旧。"));

        int cur = n("p200w", 0);
        if (cur < 45 || cur > 200) { cur = 200; }
        final Param pw = new Param(a, body, "充电口目标功率", "45–200W，电流自动跟随",
                "W", 45, 200, 1, cur, false);
        final int cal0 = p200CalDef();
        final Param cal = new Param(a, body, "功率折算（口侧 → 电池侧）",
                "口侧天生比电池侧高 5~8%；100% = 不折算", "%", 85, 100, 1, cal0, false);
        final TextView calc = Ui.tv(a, "", Theme.FS_SMALL, Theme.FG2);
        calc.setPadding(Theme.dp(a, 2), Theme.dp(a, 6), Theme.dp(a, 2), Theme.dp(a, 2));
        body.addView(calc);
        final TextView cardMa = Ui.tv(a, "", Theme.FS_SMALL, Theme.FG2);
        final Runnable repaint = new Runnable() {
            @Override public void run() {
                int w = pw.value(), c = cal.value();
                calc.setText(p200CalcText(w, c));
                int ma = p200Ma(w, c);
                boolean cap = ma > 56000;
                if (cap) { ma = 56000; }
                cardMa.setText("电池侧 " + p200BattW(w, c) + "W · 电流 " + ma + "mA"
                        + (cap ? "（已夹上限）" : ""));
            }
        };
        pw.setOnVal(new OnVal() { @Override public void onVal(int v) { repaint.run(); } });
        cal.setOnVal(new OnVal() { @Override public void onVal(int v) { repaint.run(); } });
        repaint.run();

        body.addView(Ui.sectionTitle(a, "这一档会做什么"));
        TextView t1 = Ui.tv(a, "· 充电口目标 45–200W 无级可调\n"
                + "· 熄屏 45.0℃ 停充 / 42.0℃ 起充\n"
                + "· 亮屏 42.0℃ 停充 / 40.0℃ 起充\n"
                + "· 硬停 " + Fmt.tempOrDash(last, "hardT") + "，到点直接断充",
                Theme.FS_SMALL, Theme.FG2);
        t1.setLineSpacing(Theme.dp(a, 3), 1f);
        body.addView(t1);
        body.addView(cardMa);

        body.addView(Ui.note(a, "能不能真跑到 200W，取决于充电器给不给高电压档、线材和电池能不能吃下这个电流。"
                + "模块只负责把电流推到硬件允许的上限，推不上去在首页的充电功率里能直接看到。"));
        body.addView(Ui.note(a, switchAfter
                ? "先拖功率，点底部按钮保存成功后才切到「200W专用」；不保存就不会切档。"
                : "这些参数只在「200W专用」档生效；保存后档位不变。不确定就点「恢复当前值」。"));

        Sheet.Opt opt = new Sheet.Opt();
        opt.title = switchAfter ? "200W专用 · 功率" : "200W 功率";
        opt.sub = switchAfter ? "先调功率，保存后切档" : "只在「200W专用」档生效";
        opt.footLeft = "恢复当前值";
        opt.footRight = switchAfter ? "保存并切到「200W专用」" : "保存功率";
        opt.onFootLeft = new View.OnClickListener() {
            @Override public void onClick(View v) {
                Sheet.closeTop();
                openP200(a, switchAfter);
            }
        };
        opt.onFootRight = new View.OnClickListener() {
            @Override public void onClick(View v) {
                final int w = pw.value();
                final int c = cal.value();
                if (w < 45 || w > 200) { MainActivity.toast("功率请选 45–200W"); return; }
                Api.call("setall", "P200_PWR_W=" + w + "&P200_CAL=" + c, new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) { MainActivity.toast(err); return; }
                        if (!switchAfter) {
                            Sheet.closeTop();
                            MainActivity.toast("功率已设为 " + w + "W");
                            MainActivity.requestRefresh(true);
                            return;
                        }
                        Api.call("mode", "v=6", new Api.Cb() {
                            @Override public void onResult(JSONObject o2, String err2) {
                                Sheet.closeTop();
                                MainActivity.toast(err2 != null ? "功率已保存，但切档失败：" + err2
                                        : "已设为 " + w + "W 并切到「200W专用」");
                                MainActivity.requestRefresh(true);
                            }
                        });
                    }
                });
            }
        };
        Sheet.show(a, opt, sv);
    }

    public static void openCustom(final Activity a, final boolean switchAfter) {
        final LinearLayout body = Ui.vbox(a);
        ScrollView sv = scrollWrap(a, body);

        body.addView(Ui.sectionTitle(a, "功率与电流（自己调档）"));

        final Param pwr = new Param(a, body, "自定义功率上限", "填 0 表示不锁功率",
                "W", 0, 300, 1, n("cusPwr", 45) > 0 ? n("cusPwr", 45) : 45, false);
        final SwitchRow forceMax = new SwitchRow(a, body, "强制最大电流",
                "打开后忽略上面的功率上限，直接按「最大充电电流」跑", n("cusForceMax", 0) == 1);
        final Param fcc = new Param(a, body, "最大充电电流", "0 表示不改；太小会充得很慢",
                "mA", 0, 56000, 100, n("maxFcc", 0), false);
        final Param ramp = new Param(a, body, "电流爬升步长", "每次调整的幅度，越小越稳",
                "mA", 0, 3000, 50, n("rampStep", 300), false);
        final Param sched = new Param(a, body, "熄屏后延迟", "熄屏多久开始接管",
                "秒", 0, 3600, 10, n("schedOffDelay", 60), false);

        body.addView(Ui.sectionTitle(a, "实验：强制功率 / 温度冲刺"));
        body.addView(Ui.note(a, "平时建议关闭；只有想一直满电流充时才打开。温度保护仍然有效。"));

        final Param forceW = new Param(a, body, "强制功率（实验）", "按瓦数直接设电流；0 = 关闭",
                "W", 0, 300, 1, n("cusForceW", 0), false);
        final Param boostW = new Param(a, body, "温度余量冲刺（实验）",
                "电量低于截止值、温度还凉时临时提高功率；0 = 关闭",
                "W", 0, 300, 1, n("cusBoostW", 0), false);
        final Param boostSoc = new Param(a, body, "冲刺截止电量", "电量超过这个值就不再冲刺",
                "%", 1, 100, 1, n("cusBoostSoc", 80) > 0 ? n("cusBoostSoc", 80) : 80, false);
        final Param boostMargin = new Param(a, body, "冲刺温度余量", "离停充线还剩多少度就不冲刺了",
                "℃", 0, 50, 5, n("cusBoostMargin", 0), true);
        final SwitchRow boostNodes = new SwitchRow(a, body, "同步额外快充节点",
                "主电流节点被限制时再开；只写本机存在的额外节点", n("cusBoostNodes", 0) == 1);

        body.addView(Ui.sectionTitle(a, "其它电流工具"));
        body.addView(Ui.setrow(a, "电流策略 FCCC", "按温度分档自动降电流 ›",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { openFccc(a); }
                }));

        body.addView(Ui.note(a, switchAfter
                ? "先在这里调参数，点底部按钮保存成功后才切换到「自己调」档；不保存就不会切档。"
                : "这些参数只在「自己调」档生效；保存后档位不变。不确定就点「恢复当前值」。"));

        Sheet.Opt opt = new Sheet.Opt();
        opt.title = switchAfter ? "自己调 · 参数" : "功率参数";
        opt.sub = switchAfter ? "先调参数，保存后切档" : "只在「自己调」档生效";
        opt.footLeft = "恢复当前值";
        opt.footRight = switchAfter ? "保存并切到「自己调」" : "保存功率";
        opt.onFootLeft = new View.OnClickListener() {
            @Override public void onClick(View v) {
                Sheet.closeTop();
                openCustom(a, switchAfter);
            }
        };
        opt.onFootRight = new View.OnClickListener() {
            @Override public void onClick(View v) {
                boolean fm = forceMax.isChecked();
                String q = "CUS_PWR_W=" + pwr.value()
                        + "&CUS_FORCE_MAX=" + (fm ? 1 : 0)
                        + "&MAX_FCC=" + fcc.value()
                        + "&RAMP_STEP_MA=" + ramp.value()
                        + "&SCHED_OFF_DELAY=" + sched.value()
                        + "&CUS_FORCE_W=" + (fm ? 0 : forceW.value())
                        + "&CUS_BOOST_W=" + boostW.value()
                        + "&CUS_BOOST_SOC=" + boostSoc.value()
                        + "&CUS_BOOST_MARGIN=" + boostMargin.value()
                        + "&CUS_BOOST_NODES=" + (boostNodes.isChecked() ? 1 : 0);
                Api.call("setall", q, new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) { MainActivity.toast(err); return; }
                        if (!switchAfter) {
                            Sheet.closeTop();
                            MainActivity.toast(Api.s(o, "msg", "参数已保存"));
                            MainActivity.requestRefresh(true);
                            return;
                        }
                        Api.call("mode", "v=3", new Api.Cb() {
                            @Override public void onResult(JSONObject o2, String err2) {
                                Sheet.closeTop();
                                MainActivity.toast(err2 != null ? "参数已保存，但切档失败：" + err2
                                        : "已保存并切到「自己调」");
                                MainActivity.requestRefresh(true);
                            }
                        });
                    }
                });
            }
        };
        Sheet.show(a, opt, sv);
    }

    /* =========================================================
       电流策略 FCCC
       ========================================================= */

    private static final String[][] FCCC_MODES = {
            {"1", "恒流优先", "不因温度降档：只要不超封顶就一直按目标电流走，手机不烫时最省心。"},
            {"2", "温度优先", "越线就往下让一档（100%→70%→45%→30%），跌回恢复线再一档一档加回来，降温最快。"},
            {"3", "均衡阶梯", "越线按 85%/65%/45% 三段让，跌回恢复线才回满，电流和温度兼顾（默认推荐）。"},
    };

    public static void openFccc(final Activity a) {
        final LinearLayout body = Ui.vbox(a);
        ScrollView sv = scrollWrap(a, body);

        body.addView(Ui.sectionTitle(a, "策略开关"));
        final SwitchRow enable = new SwitchRow(a, body, "按温度自动调充电电流",
                "关掉就完全回到旧行为（只有最大电流上限）", n("fcccCfg", n("fcccOn", 0)) == 1);

        body.addView(Ui.sectionTitle(a, "目标与温度线"));
        final Param target = new Param(a, body, "目标电流", "想要的电池侧充电电流",
                "mA", 0, 56000, 100, n("fcccTarget", 12000), false);
        final Param up = new Param(a, body, "降档温度", "到这条线开始往下让电流",
                "℃", 300, 450, 5, n("fcccTempUp", 430) > 0 ? n("fcccTempUp", 430) : 430, true);
        final Param dn = new Param(a, body, "恢复温度", "跌回这条线以下才加回来（要低于降档温度）",
                "℃", 300, 450, 5, n("fcccTempDown", 400) > 0 ? n("fcccTempDown", 400) : 400, true);
        final Param dz = new Param(a, body, "死区", "变化小于它就保持不动，防止来回抖",
                "mA", 0, 3000, 50, n("fcccDeadzone", 200), false);
        final Param clamp = new Param(a, body, "本层封顶", "0 = 用最大充电电流；只会更小，不会更大",
                "mA", 0, 56000, 100, n("fcccClamp", 0), false);

        body.addView(Ui.sectionTitle(a, "策略模式"));
        final int[] mode = {n("fcccMode", 3)};
        if (mode[0] < 1 || mode[0] > 3) mode[0] = 3;

        final LinearLayout chips = Ui.hbox(a);
        final TextView[] chipViews = new TextView[3];
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView chip = Ui.tv(a, FCCC_MODES[i][1], 12f, Theme.FG2);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(0, Theme.dp(a, 9), 0, Theme.dp(a, 9));
            chip.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    mode[0] = Integer.parseInt(FCCC_MODES[idx][0]);
                    paintChips(mode[0], chipViews, Theme.CARD);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.leftMargin = Theme.dp(a, 7);
            chips.addView(chip, lp);
            chipViews[i] = chip;
        }
        body.addView(chips);
        paintChips(mode[0], chipViews, Theme.CARD);

        final TextView modeNote = Ui.note(a, fcccNote(mode[0]));
        LinearLayout.LayoutParams mlp = Ui.matchWrap();
        mlp.topMargin = Theme.dp(a, 8);
        body.addView(modeNote, mlp);

        body.addView(Ui.note(a, "只在「极速快充」「均衡」「自己调」档位生效；低温档（刻意压功率）和原厂档不参与，免得互相打架。\n开启后，本档原来的「到线停充」会改由这里的「降档温度」接管——先降电流，只有硬停温度才会真的停充。"));

        Sheet.Opt opt = new Sheet.Opt();
        opt.title = "电流策略（FCCC）";
        opt.sub = "目标电流 + 温度分档 · 纯脚本实现";
        opt.footLeft = "关闭策略";
        opt.footRight = "保存并生效";
        opt.onFootLeft = new View.OnClickListener() {
            @Override public void onClick(View v) {
                Api.call("set", "k=FCCC_ENABLE&v=0", new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) { MainActivity.toast(err); return; }
                        Sheet.closeTop();
                        MainActivity.toast("电流策略已关闭");
                        MainActivity.requestRefresh(true);
                    }
                });
            }
        };
        opt.onFootRight = new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (dn.value() >= up.value()) {
                    MainActivity.toast("恢复温度要低于降档温度");
                    return;
                }
                String q = "FCCC_ENABLE=" + (enable.isChecked() ? 1 : 0)
                        + "&FCCC_MODE=" + mode[0]
                        + "&FCCC_TARGET_MA=" + target.value()
                        + "&FCCC_TEMP_UP=" + up.value()
                        + "&FCCC_TEMP_DOWN=" + dn.value()
                        + "&FCCC_DEADZONE=" + dz.value()
                        + "&FCCC_MAX_CLAMP=" + clamp.value();
                Api.call("setall", q, new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) { MainActivity.toast(err); return; }
                        Sheet.closeTop();
                        MainActivity.toast(Api.s(o, "msg", "电流策略已保存"));
                        MainActivity.requestRefresh(true);
                    }
                });
            }
        };
        Sheet.show(a, opt, sv);
    }

    private static void paintChips(int mode, TextView[] chips, int normalBg) {
        for (int i = 0; i < chips.length; i++) {
            boolean on = Integer.parseInt(FCCC_MODES[i][0]) == mode;
            chips[i].setTextColor(on ? Theme.PRIMARY : Theme.FG2);
            chips[i].setBackground(Ui.roundRect(on ? Theme.PRIMARY_S : normalBg, Theme.R_SMALL));
        }
    }

    private static String fcccNote(int mode) {
        for (String[] m : FCCC_MODES) {
            if (Integer.parseInt(m[0]) == mode) return m[2];
        }
        return "";
    }

    /* =========================================================
       高级工具
       ========================================================= */

    public static void openTools(final Activity a) {
        final LinearLayout body = Ui.vbox(a);
        ScrollView sv = scrollWrap(a, body);

        final LinearLayout dRow = Ui.setrow(a, "保护进程",
                n("daemon", 0) == 1 ? "运行中，点一下停止 ›" : "未运行，点一下启动 ›",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        boolean on = n("daemon", 0) == 1;
                        Api.call("daemon", "v=" + (on ? "stop" : "start"), new Api.Cb() {
                            @Override public void onResult(JSONObject o, String err) {
                                if (err != null) { MainActivity.toast(err); return; }
                                MainActivity.toast(Api.s(o, "msg", on ? "已停止守护" : "已启动守护"));
                                MainActivity.requestRefresh(true);
                            }
                        });
                    }
                });
        body.addView(dRow);

        body.addView(Ui.setrow(a, "风扇增强", "外置风扇 / 半导体制冷，点一下切换 ›",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        final String[] names = {"自动", "开启", "关闭"};
                        new AlertDialog.Builder(a).setTitle("风扇增强")
                                .setItems(names, new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface d, int which) {
                                        String v = which == 0 ? "auto" : (which == 1 ? "on" : "off");
                                        Api.call("fan", "v=" + v, new Api.Cb() {
                                            @Override public void onResult(JSONObject o, String err) {
                                                if (err != null) { MainActivity.toast(err); return; }
                                                MainActivity.toast(Api.s(o, "msg", "已设置风扇"));
                                                MainActivity.requestRefresh(true);
                                            }
                                        });
                                    }
                                }).show();
                    }
                }));

        body.addView(Ui.setrow(a, "温度伪装总开关",
                n("tpoffActive", 0) == 1 ? "已开启，点一下关掉 ›" : "未开启 ›",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        boolean on = n("tpoffActive", 0) == 1;
                        Api.call("tpoff", "v=" + (on ? "off" : "on"), new Api.Cb() {
                            @Override public void onResult(JSONObject o, String err) {
                                if (err != null) { MainActivity.toast(err); return; }
                                MainActivity.toast(Api.s(o, "msg", on ? "已关闭温度伪装" : "已开启温度伪装"));
                                MainActivity.requestRefresh(true);
                            }
                        });
                    }
                }));

        body.addView(Ui.sectionTitle(a, "设备"));
        body.addView(Ui.note(a, "机型：" + s("deviceName", s("model", "—"))
                + "\n充电节点：" + s("chgNode", s("node", "—"))
                + "\n电流节点：" + s("pwrNode", "—")
                + "\n电池温度：" + Fmt.tempOrDash(last, "temp") + "℃"
                + "\n守护进程：" + (n("daemon", 0) == 1 ? "运行中" : "未运行")
                + "\n温度伪装：" + (n("tpoffActive", 0) == 1 ? "开启" : "关闭")
                + "\n挂载残留：" + (n("tempMount", 0) == 1 ? "有，建议强制还原" : "无")));

        body.addView(Ui.note(a, "保护进程负责按档位写功率 / 电流、到温度线降流停充。停掉后所有策略都不生效，只剩原厂。"));

        Sheet.Opt opt = new Sheet.Opt();
        opt.title = "高级工具";
        opt.sub = "保护进程 · 风扇 · 设备";
        opt.footRight = "完成";
        Sheet.show(a, opt, sv);
    }

    /* =========================================================
       检查更新
       ========================================================= */

    public static void openUpdate(final Activity a) {
        final LinearLayout body = Ui.vbox(a);
        ScrollView sv = scrollWrap(a, body);

        final TextView info = Ui.note(a, "正在检查…");
        body.addView(info);
        final TextView notes = Ui.tv(a, "", Theme.FS_TINY, Theme.FG2);
        notes.setLineSpacing(Theme.dp(a, 4), 1f);
        LinearLayout.LayoutParams nlp = Ui.matchWrap();
        nlp.topMargin = Theme.dp(a, 10);
        body.addView(notes, nlp);
        body.addView(Ui.note(a, "APK 版本：v" + BuildConfigLike.VERSION_NAME
                + "（" + BuildConfigLike.VERSION_CODE + "）\n模块版本：v" + MainActivity.ver()));

        Sheet.Opt opt = new Sheet.Opt();
        opt.title = "检查更新";
        opt.sub = "APK v" + BuildConfigLike.VERSION_NAME + " · 模块 v" + MainActivity.ver();
        opt.footLeft = "去下载页";
        opt.footRight = "完成";
        opt.onFootLeft = new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    a.startActivity(new Intent(Intent.ACTION_VIEW,
                            Uri.parse("https://github.com/aa1702501963-debug/iQOO-gt/releases")));
                } catch (Throwable t) {
                    MainActivity.toast("没有可用的浏览器");
                }
            }
        };
        Sheet.show(a, opt, sv);

        Api.call("update", new Api.Cb() {
            @Override public void onResult(JSONObject o, String err) {
                if (err != null) { info.setText("检查失败：" + err); return; }
                String nv = Api.s(o, "ver", Api.s(o, "latest", ""));
                boolean has = Api.i(o, "has", 0) == 1;
                if (nv.length() == 0) {
                    info.setText("当前已是最新（APK v" + BuildConfigLike.VERSION_NAME + "）");
                } else if (has) {
                    info.setText("发现新版本 v" + nv + "，点左下角去下载页");
                } else {
                    info.setText("远端最新 v" + nv + "，与你当前一致");
                }
                String nt = Api.s(o, "notes", Api.s(o, "changelog", ""));
                if (nt.length() > 0) notes.setText(nt);
            }
        });
    }

    /* =========================================================
       关于
       ========================================================= */

    public static void openAbout(final Activity a) {
        LinearLayout body = Ui.vbox(a);
        ScrollView sv = scrollWrap(a, body);

        body.addView(Ui.note(a, "APK 版本：v" + BuildConfigLike.VERSION_NAME
                + "（" + BuildConfigLike.VERSION_CODE + "）"
                + "\n模块版本：v" + MainActivity.ver()
                + "\n档位：低温慢充 / 均衡 / 极速快充 / 自己调 / 原厂"));
        body.addView(Ui.note(a, "这个模块只做三件事：按档位限制充电功率和电流、到设定温度降流或停充、按电量停充。不修改系统充电协议，不改电池管理，卸载后所有设置自动还原。"));
        body.addView(Ui.note(a, "免费分享，请勿倒卖。作者：雪花。"));

        Sheet.Opt opt = new Sheet.Opt();
        opt.title = "关于";
        opt.sub = "雪花 · iQOO 充电管理";
        opt.footRight = "完成";
        Sheet.show(a, opt, sv);
    }

    /* =========================================================
       清理旧版残留
       ========================================================= */

    public static void openCleanup(final Activity a) {
        LinearLayout body = Ui.vbox(a);
        ScrollView sv = scrollWrap(a, body);

        body.addView(Ui.note(a, "会清掉旧版本留下的配置、日志、临时脚本和脚本目录，然后重新释放一份最新的。你的档位选择会重置成「交给手机」，需要重新选一次。"));
        body.addView(Ui.note(a, "清理过程中界面可能会卡一下，属于正常现象。"));

        Sheet.Opt opt = new Sheet.Opt();
        opt.title = "清理旧版残留";
        opt.sub = "换过版本后建议清一次";
        opt.footLeft = "先不清";
        opt.footRight = "开始清理";
        opt.onFootRight = new View.OnClickListener() {
            @Override public void onClick(View v) {
                Sheet.closeTop();
                new Thread(new Runnable() {
                    @Override public void run() {
                        String msg;
                        try {
                            msg = Cleanup.run(true);
                        } catch (Throwable t) {
                            msg = "清理失败：" + t;
                        }
                        MainActivity.toast(msg == null ? "已清理" : msg);
                        MainActivity.requestRefresh(true);
                    }
                }, "cleanup").start();
            }
        };
        Sheet.show(a, opt, sv);
    }

    /* =========================================================
       赞赏
       ========================================================= */

    public static void openReward(final Activity a) {
        LinearLayout body = Ui.vbox(a);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        ScrollView sv = scrollWrap(a, body);

        body.addView(Ui.tv(a, "模块一直免费，觉得有用可以请作者喝瓶水。", Theme.FS_SMALL, Theme.FG3));

        ImageView iv = new ImageView(a);
        try {
            InputStream in = a.getAssets().open("webroot/reward.webp");
            Bitmap bm = BitmapFactory.decodeStream(in);
            in.close();
            if (bm != null) iv.setImageBitmap(bm);
        } catch (Throwable ignored) { }
        iv.setAdjustViewBounds(true);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                Theme.dp(a, 200), ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = Theme.dp(a, 12);
        body.addView(iv, ilp);

        Sheet.Opt opt = new Sheet.Opt();
        opt.title = "赞赏支持";
        opt.sub = "请作者喝瓶水";
        opt.footRight = "完成";
        Sheet.show(a, opt, sv);
    }

    /* =========================================================
       AI 助手
       ========================================================= */

    public static void openAi(final Activity a) {
        LinearLayout body = Ui.vbox(a);
        ScrollView sv = scrollWrap(a, body);

        body.addView(Ui.note(a, "AI 分析需要先在模块 WebUI 里填好接口地址和密钥（只存在本机）。填好之后这里会采集节点快照，交给模型给出适合你这台手机的功率和温度参数。"));

        final TextView out = Ui.tv(a, "", Theme.FS_TINY, Theme.FG2);
        out.setLineSpacing(Theme.dp(a, 4), 1f);
        LinearLayout.LayoutParams olp = Ui.matchWrap();
        olp.topMargin = Theme.dp(a, 10);
        body.addView(out, olp);

        TextView snap = Ui.btnPrimary(a, "采集本机节点快照");
        LinearLayout.LayoutParams slp = Ui.matchWrap();
        slp.topMargin = Theme.dp(a, 10);
        body.addView(snap, slp);
        snap.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                out.setText("采集中…");
                Api.call("aisnap", new Api.Cb() {
                    @Override public void onResult(JSONObject o, String err) {
                        if (err != null) { out.setText("采集失败：" + err); return; }
                        JSONArray nodes = o.optJSONArray("nodes");
                        int cnt = nodes == null ? Api.i(o, "count", 0) : nodes.length();
                        StringBuilder sb = new StringBuilder("采集到 " + cnt + " 个节点：\n");
                        if (nodes != null) {
                            for (int i = 0; i < nodes.length() && i < 20; i++) {
                                JSONObject nd = nodes.optJSONObject(i);
                                if (nd == null) continue;
                                sb.append("· ").append(Api.s(nd, "name", "?")).append("  ")
                                        .append(Api.s(nd, "value", "")).append("\n");
                            }
                        }
                        out.setText(sb.toString().trim());
                    }
                });
            }
        });

        Sheet.Opt opt = new Sheet.Opt();
        opt.title = "AI 充电分析";
        opt.sub = "按机型给参数建议";
        opt.footRight = "完成";
        Sheet.show(a, opt, sv);
    }

    /* =========================================================
       一键交还
       ========================================================= */

    public static void confirmRelease(final Activity a) {
        new AlertDialog.Builder(a)
                .setTitle("交还手机")
                .setMessage("会停止保护进程，并把温度伪装、电流限制、充电上限全部还原成原厂状态。充电策略回到手机自己管。")
                .setNegativeButton("取消", null)
                .setPositiveButton("确定交还", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        Api.call("release", new Api.Cb() {
                            @Override public void onResult(JSONObject o, String err) {
                                if (err != null) { MainActivity.toast(err); return; }
                                MainActivity.toast("正在交还…");
                                MainActivity.pollRelease();
                            }
                        });
                    }
                })
                .show();
    }

    /* =========================================================
       参数滑块
       ========================================================= */

    /** 一行开关：左边标题+说明，右边原生 Switch */
    static class SwitchRow {
        private final android.widget.Switch sw;

        SwitchRow(Activity a, LinearLayout parent, String title, String desc, boolean checked) {
            LinearLayout row = Ui.hbox(a);
            row.setBackground(Ui.glassRect(Theme.CARD_SUB, Theme.R_SMALL));
            row.setPadding(Theme.dp(a, 12), Theme.dp(a, 10),
                    Theme.dp(a, 10), Theme.dp(a, 10));

            LinearLayout txt = Ui.vbox(a);
            txt.addView(Ui.tv(a, title, Theme.FS_BODY, Theme.FG));
            TextView d = Ui.tv(a, desc, Theme.FS_TINY, Theme.FG3);
            d.setPadding(0, Theme.dp(a, 2), 0, 0);
            d.setLineSpacing(Theme.dp(a, 2), 1f);
            txt.addView(d);
            row.addView(txt, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            sw = new android.widget.Switch(a);
            sw.setChecked(checked);
            sw.setShowText(false);
            sw.setText("");
            try {
                sw.setThumbTintList(android.content.res.ColorStateList.valueOf(Theme.PRIMARY));
                sw.setTrackTintList(android.content.res.ColorStateList.valueOf(Theme.PRIMARY_S));
            } catch (Throwable ignored) { }
            row.addView(sw);

            LinearLayout.LayoutParams lp = Ui.matchWrap();
            lp.bottomMargin = Theme.dp(a, 9);
            parent.addView(row, lp);
        }

        boolean isChecked() { return sw.isChecked(); }
    }

    interface OnVal { void onVal(int v); }

    static class Param {
        private final SeekBar bar;
        private final TextView val;
        private final int min, step;
        private final boolean deci;
        private OnVal onVal;

        Param(Activity a, LinearLayout parent, String title, String desc, String unit,
              int min, int max, int step, int value, boolean deci) {
            this.min = min;
            this.step = step;
            this.deci = deci;

            LinearLayout box = Ui.vbox(a);
            box.setBackground(Ui.glassRect(Theme.CARD_SUB, Theme.R_SMALL));
            box.setPadding(Theme.dp(a, 12), Theme.dp(a, 10),
                    Theme.dp(a, 12), Theme.dp(a, 8));

            LinearLayout head = Ui.hbox(a);
            LinearLayout txt = Ui.vbox(a);
            txt.addView(Ui.tv(a, title, Theme.FS_BODY, Theme.FG));
            TextView d = Ui.tv(a, desc, Theme.FS_TINY, Theme.FG3);
            d.setPadding(0, Theme.dp(a, 1), 0, 0);
            txt.addView(d);
            head.addView(txt, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            val = Ui.num(a, deci ? Fmt.f1(value / 10.0) : String.valueOf(value), 17f, Theme.PRIMARY);
            head.addView(val);
            TextView u = Ui.tv(a, unit, 10.5f, Theme.FG3);
            LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ulp.leftMargin = Theme.dp(a, 2);
            head.addView(u, ulp);
            box.addView(head);

            bar = new SeekBar(a);
            int steps = (max - min) / step;
            bar.setMax(steps);
            int p = Math.max(0, Math.min(steps, (value - min) / step));
            bar.setProgress(p);
            try {
                bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Theme.PRIMARY));
                bar.setThumbTintList(android.content.res.ColorStateList.valueOf(Theme.PRIMARY));
                bar.setProgressBackgroundTintList(
                        android.content.res.ColorStateList.valueOf(Theme.LINE));
                bar.setSplitTrack(false);
            } catch (Throwable ignored) { }
            LinearLayout.LayoutParams blp = Ui.matchWrap();
            blp.topMargin = Theme.dp(a, 4);
            box.addView(bar, blp);

            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar sb, int pr, boolean fromUser) {
                    int v = value();
                    val.setText(deci ? Fmt.f1(v / 10.0) : String.valueOf(v));
                    if (onVal != null) { onVal.onVal(v); }
                }
                @Override public void onStartTrackingTouch(SeekBar sb) { }
                @Override public void onStopTrackingTouch(SeekBar sb) { }
            });

            LinearLayout.LayoutParams lp = Ui.matchWrap();
            lp.bottomMargin = Theme.dp(a, 9);
            parent.addView(box, lp);
        }

        int value() { return min + bar.getProgress() * step; }

        void setOnVal(OnVal l) { onVal = l; }
    }
}
