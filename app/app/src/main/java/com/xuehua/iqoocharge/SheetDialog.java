package com.xuehua.iqoocharge;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 对齐旧版脚本底部弹层：深色玻璃质感、统一头部/内容/底部按钮。 */
final class SheetDialog {
    private final Activity activity;
    private final Dialog dialog;
    private final LinearLayout bodyBox;
    private final LinearLayout footer;
    private final ScrollView bodyScroll;

    private SheetDialog(Activity activity, String title, String subtitle) {
        this.activity = activity;
        dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);

        LinearLayout sheet = Ui.col(activity);
        sheet.setBackground(sheetBackground());
        sheet.setClipToOutline(true);

        LinearLayout header = Ui.col(activity);
        header.setPadding(Ui.dp(activity, 16), Ui.dp(activity, 16), Ui.dp(activity, 16), Ui.dp(activity, 12));
        header.setBackgroundColor(Ui.dark ? 0xDA111B3A : 0xF2FFFFFF);
        TextView titleView = Ui.tv(activity, title, 19, Ui.TEXT, true);
        header.addView(titleView);
        if (subtitle != null && subtitle.length() > 0) {
            TextView subView = Ui.tv(activity, subtitle, 11.5f, Ui.MUTED, false);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            slp.topMargin = Ui.dp(activity, 3);
            header.addView(subView, slp);
        }
        sheet.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        bodyScroll = new ScrollView(activity);
        bodyScroll.setFillViewport(true);
        bodyBox = Ui.col(activity);
        bodyBox.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 14), Ui.dp(activity, 14), Ui.dp(activity, 10));
        bodyScroll.addView(bodyBox, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(activity, 320));
        bodyLp.topMargin = Ui.dp(activity, 1);
        sheet.addView(bodyScroll, bodyLp);

        footer = Ui.row(activity);
        footer.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 10), Ui.dp(activity, 14), Ui.dp(activity, 12));
        footer.setBackgroundColor(Ui.dark ? 0xEA0E1732 : 0xF0F3FA);
        sheet.addView(footer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        sheet.setGravity(Gravity.BOTTOM);
        dialog.setContentView(sheet);
        dialog.setCancelable(true);

        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = win.getAttributes();
            lp.dimAmount = 0.58f;
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.BOTTOM;
            win.setAttributes(lp);
        }
    }

    static SheetDialog create(Activity activity, String title, String subtitle) {
        return new SheetDialog(activity, title, subtitle);
    }

    LinearLayout body() {
        return bodyBox;
    }

    ScrollView bodyScroll() {
        return bodyScroll;
    }

    void addBody(View view) {
        bodyBox.addView(view);
    }

    void addNote(String text) {
        Ui.add(bodyBox, Ui.note(activity, text), 0, 0, 0, 10);
    }

    TextView primaryButton(String text, Runnable click) {
        TextView b = Ui.button(activity, text, true);
        addFooter(b, click, true);
        return b;
    }

    TextView ghostButton(String text, Runnable click) {
        TextView b = Ui.button(activity, text, false);
        addFooter(b, click, footer.getChildCount() == 0);
        return b;
    }

    TextView dangerButton(String text, Runnable click) {
        TextView b = Ui.dangerButton(activity, text);
        addFooter(b, click, footer.getChildCount() == 0);
        return b;
    }

    private void addFooter(TextView b, Runnable click, boolean first) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        if (!first) lp.leftMargin = Ui.dp(activity, 9);
        b.setOnClickListener(v -> {
            if (click != null) click.run();
            dismiss();
        });
        footer.addView(b, lp);
    }

    void show() {
        dialog.show();
    }

    void dismiss() {
        dialog.dismiss();
    }

    private GradientDrawableRef sheetBackground() {
        return new GradientDrawableRef();
    }

    private static final class GradientDrawableRef extends android.graphics.drawable.GradientDrawable {
        GradientDrawableRef() {
            setOrientation(Orientation.TOP_BOTTOM);
            setColors(Ui.dark ? new int[]{0xFF141F42, 0xFF0A112A}
                    : new int[]{0xFFFFFFFF, 0xFFEEF2FA});
            setCornerRadii(new float[]{26, 26, 26, 26, 0, 0, 0, 0});
        }
    }
}
