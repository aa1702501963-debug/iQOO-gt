package com.iqoogt.app.ui;

import com.iqoogt.app.BuildConfigLike;
import com.iqoogt.app.MainActivity;
import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.view.ViewGroup;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

/** 第 5 页：设置 —— 与 WebUI 的 page-settings 一致 */
public class SettingsPage {

    private final Activity act;
    private TextView verTV;

    public SettingsPage(Activity a) { this.act = a; }

    public View build() {
        ScrollView sv = new ScrollView(act);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);

        LinearLayout root = Ui.vbox(act);
        int pad = Theme.dp(act, Theme.PAD_PAGE);
        root.setPadding(pad, Theme.dp(act, 4), pad, Theme.dp(act, 92));
        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(Ui.tvb(act, "设置", Theme.FS_PAGE_TITLE, Theme.FG));
        TextView sub = Ui.tv(act, "更新、残留清理和关于", Theme.FS_SMALL, Theme.FG3);
        sub.setPadding(0, Theme.dp(act, 3), 0, Theme.dp(act, 12));
        root.addView(sub);

        /* 界面：光效与触感 */
        TextView[] is = new TextView[1];
        LinearLayout c0 = Ui.cardTitled(act, "界面", is);
        is[0].setText("光效与触感");
        LinearLayout.LayoutParams l0 = Ui.matchWrap();
        l0.bottomMargin = Theme.dp(act, 12);
        root.addView(c0, l0);
        c0.addView(switchRow("触感反馈", "点击、切页时的震动",
                FxSettings.haptic, "haptic"));
        c0.addView(switchRow("光效", "镜面高光随手机倾斜滑动、按钮流光、功率环呼吸",
                FxSettings.light, "light"));
        c0.addView(switchRow("动态背景", "背景光团缓慢漂移",
                FxSettings.motion, "motion"));
        TextView tierNote = Ui.note(act, "底栏渲染：" + LiquidBar.tier()
                + " · Android " + android.os.Build.VERSION.RELEASE);
        LinearLayout.LayoutParams tnl = Ui.matchWrap();
        tnl.topMargin = Theme.dp(act, 2);
        c0.addView(tierNote, tnl);

        /* 模块 */
        TextView[] ms = new TextView[1];
        LinearLayout c1 = Ui.cardTitled(act, "模块", ms);
        verTV = ms[0];
        verTV.setText("v—");
        LinearLayout.LayoutParams l1 = Ui.matchWrap();
        l1.bottomMargin = Theme.dp(act, 12);
        root.addView(c1, l1);

        c1.addView(Ui.setrow(act, "检查更新", "看看有没有新版本 ›", new View.OnClickListener() {
            @Override public void onClick(View v) { Panels.openUpdate(act); }
        }));
        c1.addView(Ui.setrow(act, "清理旧版残留", "换过版本后建议清一次 ›", new View.OnClickListener() {
            @Override public void onClick(View v) { Panels.openCleanup(act); }
        }));
        c1.addView(Ui.setrow(act, "关于", "作者和说明 ›", new View.OnClickListener() {
            @Override public void onClick(View v) { Panels.openAbout(act); }
        }));
        c1.addView(Ui.setrow(act, "赞赏支持", "请作者喝瓶水 ›", new View.OnClickListener() {
            @Override public void onClick(View v) { Panels.openReward(act); }
        }));

        /* AI 助手 */
        TextView[] as = new TextView[1];
        LinearLayout c2 = Ui.cardTitled(act, "AI 助手", as);
        as[0].setText("可选");
        LinearLayout.LayoutParams l2 = Ui.matchWrap();
        l2.bottomMargin = Theme.dp(act, 12);
        root.addView(c2, l2);
        c2.addView(Ui.setrow(act, "AI 充电分析", "按当前机型给出参数建议 ›", new View.OnClickListener() {
            @Override public void onClick(View v) { Panels.openAi(act); }
        }));

        /* 一键交还 */
        LinearLayout rel = Ui.hbox(act);
        rel.setGravity(Gravity.CENTER);
        rel.setPadding(Theme.dp(act, 14), Theme.dp(act, 13),
                Theme.dp(act, 14), Theme.dp(act, 13));
        GradientDrawable rg = new GradientDrawable();
        rg.setCornerRadius(Theme.dp(act, Theme.R_CARD));
        rg.setColor(0xFFFFF1F0);
        rg.setStroke(Theme.dp(act, 1), 0xFFFBCFD0);
        rel.setBackground(rg);
        TextView relIcon = Ui.tv(act, "↩", 15f, Theme.ERR);
        rel.addView(relIcon);
        TextView relTx = Ui.tvb(act, "一键交还手机", 14f, Theme.ERR);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.leftMargin = Theme.dp(act, 8);
        rel.addView(relTx, rlp);
        TextView relSub = Ui.tv(act, "停守护 · 还原温度与电流", 11f, 0xFFB4645F);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = Theme.dp(act, 8);
        rel.addView(relSub, slp);
        rel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { Panels.confirmRelease(act); }
        });
        root.addView(rel);

        TextView foot = Ui.tv(act, "雪花 · 免费分享，请勿倒卖\n模块对充电策略严格保持原厂兜底", 10.5f, Theme.FG3);
        foot.setGravity(Gravity.CENTER);
        foot.setLineSpacing(Theme.dp(act, 3), 1f);
        LinearLayout.LayoutParams flp = Ui.matchWrap();
        flp.topMargin = Theme.dp(act, 18);
        root.addView(foot, flp);

        return sv;
    }

    /** 一行开关：左标题 + 说明，右原生 Switch */
    private LinearLayout switchRow(String title, String desc, boolean on, final String key) {
        LinearLayout row = Ui.hbox(act);
        row.setPadding(0, Theme.dp(act, 10), 0, Theme.dp(act, 10));

        LinearLayout txt = Ui.vbox(act);
        txt.addView(Ui.tv(act, title, Theme.FS_BODY, Theme.FG));
        TextView d = Ui.tv(act, desc, Theme.FS_TINY, Theme.FG3);
        d.setPadding(0, Theme.dp(act, 2), 0, 0);
        txt.addView(d);
        row.addView(txt, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final android.widget.Switch sw = new android.widget.Switch(act);
        sw.setChecked(on);
        sw.setShowText(false);
        try {
            sw.setThumbTintList(android.content.res.ColorStateList.valueOf(Theme.PRIMARY));
            sw.setTrackTintList(android.content.res.ColorStateList.valueOf(Theme.PRIMARY_S));
        } catch (Throwable ignored) { }
        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                FxSettings.set(act, key, v);
                Haptics.click(b);
                MainActivity.toast(v ? "已开启" : "已关闭");
            }
        });
        row.addView(sw);
        return row;
    }

    public void bind(JSONObject o) {
        if (o == null) return;
        bindVer(MainActivity.moduleVer);
    }

    /** 模块版本（由主活动从 meta 拉到后回填） */
    public void bindVer(String v) {
        if (verTV == null) return;
        if (v == null || v.length() == 0) {
            String t = "v" + BuildConfigLike.VERSION_NAME;
            if (!t.contentEquals(verTV.getText())) verTV.setText(t);
            return;
        }
        String t = "v" + v.replaceFirst("^v", "");
        if (!t.contentEquals(verTV.getText())) verTV.setText(t);
    }
}
