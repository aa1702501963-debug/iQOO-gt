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
