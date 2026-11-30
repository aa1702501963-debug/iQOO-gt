package com.xuehua.iqoocharge;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 启动赞赏码：永久关闭只关自动弹出，关闭一次下次启动还会出现。 */
final class RewardDialog {
    private static final String PREF = "iqoo_app";
    private static final String KEY = "reward_never";

    private RewardDialog() {}

    static void show(Activity activity, boolean force) {
        SharedPreferences sp = activity.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        if (!force && sp.getBoolean(KEY, false)) return;

        SheetDialog d = SheetDialog.create(activity, "赞赏码", "这个软件一直免费开源");
        ImageView img = new ImageView(activity);
        img.setImageResource(R.drawable.reward);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        img.setAdjustViewBounds(true);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(activity, 280));
        d.addBody(img);

        TextView thanks = Ui.tv(activity,
                "如果它帮到了你，可以请作者喝杯咖啡。\n不赞赏也完全不影响使用。",
                10.5f, Ui.MUTED, false);
        thanks.setGravity(android.view.Gravity.CENTER);
        Ui.add(d.body(), thanks, 0, 10, 0, 0);

        d.ghostButton("永久关闭", () -> sp.edit().putBoolean(KEY, true).apply());
        d.primaryButton("关闭一次", null);
        d.show();
    }
}
