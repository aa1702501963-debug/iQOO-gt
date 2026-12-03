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
                "℃", 300, 600, 5, n("hardT", 470) > 0 ? n("hardT", 470) : 450, true);
        final Param up = new Param(a, body, "停充温度", "「自己调」档用到的停充线",
                "℃", 200, 1000, 5, n("cusTUp", 400) > 0 ? n("cusTUp", 400) : 400, true);
        final Param down = new Param(a, body, "起充温度", "降回这条线以下才恢复充电",
                "℃", 200, 1000, 5, n("cusTDown", 370) > 0 ? n("cusTDown", 370) : 370, true);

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
                "℃", 250, 650, 5, 380, true);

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

    public static void openCustom(final Activity a, final boolean switchAfter) {
        final LinearLayout body = Ui.vbox(a);
        ScrollView sv = scrollWrap(a, body);

        final Param pwr = new Param(a, body, "自定义功率上限", "填 0 表示不锁功率",
                "W", 0, 300, 1, n("cusPwr", 45) > 0 ? n("cusPwr", 45) : 45, false);
        final Param fcc = new Param(a, body, "最大充电电流", "直接限流，优先级高于功率上限",
                "mA", 0, 30000, 100, n("maxFcc", 5000), false);
        final Param boost = new Param(a, body, "冲刺功率", "0 表示不冲刺",
                "W", 0, 300, 1, n("cusBoostW", 0), false);
        final Param boostSoc = new Param(a, body, "冲刺截止电量", "到这个电量停止冲刺",
                "%", 0, 100, 1, n("cusBoostSoc", 80) > 0 ? n("cusBoostSoc", 80) : 80, false);
        final Param ramp = new Param(a, body, "电流爬升步进", "每次上调多少 mA，0 表示不限",
                "mA", 0, 3000, 50, n("rampStepMa", 300), false);
        final Param offDelay = new Param(a, body, "停充延迟", "到点后再等几秒才真的停",
                "s", 0, 3600, 10, n("schedOffDelay", 0), false);

        body.addView(Ui.note(a, "保存后会切到「自己调」档，模块按你填的功率和电流执行；温度到停充线会先降流，到硬停线立即停充。"));

        Sheet.Opt opt = new Sheet.Opt();
        opt.title = "自己调";
        opt.sub = switchAfter ? "调完保存后切到自控档" : "功率与温度都按你的设置";
        opt.footLeft = "取消";
        opt.footRight = switchAfter ? "保存并切换" : "保存";
        opt.onFootLeft = new View.OnClickListener() {
            @Override public void onClick(View v) { Sheet.closeTop(); }
        };
        opt.onFootRight = new View.OnClickListener() {
            @Override public void onClick(View v) {
                String q = "CUS_PWR_W=" + pwr.value()
                        + "&MAX_FCC=" + fcc.value()
                        + "&CUS_BOOST_W=" + boost.value()
                        + "&CUS_BOOST_SOC=" + boostSoc.value()
                        + "&RAMP_STEP_MA=" + ramp.value()
                        + "&SCHED_OFF_DELAY=" + offDelay.value();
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

    static class Param {
        private final SeekBar bar;
        private final TextView val;
        private final int min, step;
        private final boolean deci;

        Param(Activity a, LinearLayout parent, String title, String desc, String unit,
              int min, int max, int step, int value, boolean deci) {
            this.min = min;
            this.step = step;
            this.deci = deci;

            LinearLayout box = Ui.vbox(a);
            box.setBackground(Ui.roundRect(Theme.CARD_SUB, Theme.R_SMALL));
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
                }
                @Override public void onStartTrackingTouch(SeekBar sb) { }
                @Override public void onStopTrackingTouch(SeekBar sb) { }
            });

            LinearLayout.LayoutParams lp = Ui.matchWrap();
            lp.bottomMargin = Theme.dp(a, 9);
            parent.addView(box, lp);
        }

        int value() { return min + bar.getProgress() * step; }
    }
}
