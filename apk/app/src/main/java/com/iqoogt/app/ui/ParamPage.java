package com.iqoogt.app.ui;

import com.iqoogt.app.MainActivity;
import android.app.Activity;
import android.view.ViewGroup;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

/** 第 3 页：温度 —— 与 WebUI 的 page-params 一致，两个入口都开二级面板 */
public class ParamPage {

    private final Activity act;
    private TextView tpSub, toolsSub;

    public ParamPage(Activity a) { this.act = a; }

    public View build() {
        ScrollView sv = new ScrollView(act);
        sv.setFillViewport(true);
        sv.setVerticalScrollBarEnabled(false);

        LinearLayout root = Ui.vbox(act);
        int pad = Theme.dp(act, Theme.PAD_PAGE);
        root.setPadding(pad, Theme.dp(act, 4), pad, Theme.dp(act, 92));
        sv.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(Ui.tvb(act, "温度", Theme.FS_PAGE_TITLE, Theme.FG));
        TextView sub = Ui.tv(act, "停充线、起充线和温度伪装都在这一页", Theme.FS_SMALL, Theme.FG3);
        sub.setPadding(0, Theme.dp(act, 3), 0, Theme.dp(act, 12));
        root.addView(sub);

        /* 温度保护 */
        TextView[] s1 = new TextView[1];
        LinearLayout c1 = Ui.cardTitled(act, "温度保护", s1);
        s1[0].setText("停充 · 起充 · 伪装");
        LinearLayout.LayoutParams l1 = Ui.matchWrap();
        l1.bottomMargin = Theme.dp(act, 12);
        root.addView(c1, l1);

        LinearLayout r1 = Ui.setrow(act, "温度保护线", "硬停 · 停充 · 起充 ›", new View.OnClickListener() {
            @Override public void onClick(View v) { Panels.openParams(act); }
        });
        c1.addView(r1);

        LinearLayout r2 = Ui.setrow(act, "温度伪装", "未开启 ›", new View.OnClickListener() {
            @Override public void onClick(View v) { Panels.openTempSpoof(act); }
        });
        tpSub = Ui.rowSub(r2);
        c1.addView(r2);

        /* 工具 */
        TextView[] s2 = new TextView[1];
        LinearLayout c2 = Ui.cardTitled(act, "工具", s2);
        s2[0].setText("守护 · 风扇 · 设备");
        root.addView(c2);

        LinearLayout r3 = Ui.setrow(act, "高级工具", "保护进程 · 风扇增强 · 设备信息 ›", new View.OnClickListener() {
            @Override public void onClick(View v) { Panels.openTools(act); }
        });
        toolsSub = Ui.rowSub(r3);
        c2.addView(r3);

        return sv;
    }

    public void bind(JSONObject o) {
        if (o == null) return;
        if (tpSub != null) {
            boolean on = Api.i(o, "tpoffActive", 0) == 1;
            String t = on ? "已开启 ›" : "未开启 ›";
            if (!t.contentEquals(tpSub.getText())) tpSub.setText(t);
        }
        if (toolsSub != null) {
            String t = Api.i(o, "daemon", 0) == 1 ? "守护中 ›" : "守护未运行 ›";
            if (!t.contentEquals(toolsSub.getText())) toolsSub.setText(t);
        }
    }
}
