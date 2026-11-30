package com.xuehua.iqoocharge;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 启动赞赏码：永久关闭只关自动弹出，关闭一次下次启动还会出现。 */
final class RewardDialog {
    private static final String PREF = "iqoo_app";
    private static final String KEY = "reward_never";

    private RewardDialog() {}

    static void show(Activity activity, boolean force) {
        SharedPreferences sp = activity.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        if (!force && sp.getBoolean(KEY, false)) return;

        Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout box = Ui.col(activity);
        box.setPadding(Ui.dp(activity, 20), Ui.dp(activity, 18),
                Ui.dp(activity, 20), Ui.dp(activity, 16));
        box.setBackground(Ui.stroke(0xFF0A1730, 22, 0x44D8B46A, 1, activity));

        TextView title = Ui.tv(activity, "赞赏码", 21, Ui.GOLD, true);
        title.setGravity(Gravity.CENTER);
        box.addView(title);
        TextView sub = Ui.tv(activity, "这个软件一直免费开源", 10.5f, Ui.MUTED, false);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(activity, 3);
        box.addView(sub, slp);

        ImageView img = new ImageView(activity);
        img.setImageResource(R.drawable.reward);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        img.setAdjustViewBounds(true);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(activity, 300));
        ilp.topMargin = Ui.dp(activity, 12);
        box.addView(img, ilp);

        TextView thanks = Ui.tv(activity,
                "如果它帮到了你，可以请作者喝杯咖啡。\n不赞赏也完全不影响使用。",
                10, Ui.MUTED, false);
        thanks.setGravity(Gravity.CENTER);
        Ui.add(box, thanks, 0, 8, 0, 12);

        LinearLayout buttons = Ui.row(activity);
        TextView never = Ui.button(activity, "永久关闭", false);
        TextView once = Ui.button(activity, "关闭一次", true);
        buttons.addView(never, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        gap.leftMargin = Ui.dp(activity, 10);
        buttons.addView(once, gap);
        box.addView(buttons, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        never.setOnClickListener(v -> {
            sp.edit().putBoolean(KEY, true).apply();
            dialog.dismiss();
        });
        once.setOnClickListener(v -> dialog.dismiss());

        ScrollView scroll = new ScrollView(activity);
        scroll.setFillViewport(true);
        scroll.addView(box, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        dialog.setContentView(scroll);
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.dimAmount = 0.62f;
            lp.width = (int) (activity.getResources().getDisplayMetrics().widthPixels * 0.88);
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            win.setAttributes(lp);
        }
    }
}
