package com.iqoogt.app.ui;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.SeekBar;

/**
 * 光效与触感的一站式挂载。
 *
 * bindTree(root) 会递归整棵视图树，给所有可点的控件补上
 * 「按下轻微内缩 + 触感」：不需要逐个页面改 setOnClickListener。
 * 已经处理过的控件用 tag 标记，重复调用不会叠加。
 *
 * 拖动类控件（SeekBar / 滚动容器 / 输入框）不参与，避免干扰手势。
 */
public final class Fx {

    private static final int TAG_KEY = 0x7A5F0001;

    private Fx() {}

    public static void bindTree(View root) {
        if (root == null) return;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) bindTree(g.getChildAt(i));
        }
        if (!root.isClickable()) return;
        if (root instanceof SeekBar || root instanceof EditText
                || root instanceof ScrollView) return;
        if (root.getTag(TAG_KEY) != null) return;
        root.setTag(TAG_KEY, Boolean.TRUE);
        touch(root, levelOf(root));
    }

    private static int levelOf(View v) {
        return v instanceof FxButton ? Haptic.CLICK : Haptic.TICK;
    }

    /** 给单个控件挂「按下内缩 + 触感」。level 见 Haptics 的常量 */
    public static void touch(final View v, final int level) {
        if (v == null) return;
        // 光效按钮自己已经在 onDraw 里做了按下内缩，这里只补触感，避免缩两次
        final boolean selfScale = v instanceof FxButton;
        final float scale = level >= Haptic.HEAVY ? 0.955f : 0.972f;
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View view, MotionEvent e) {
                int act = e.getActionMasked();
                if (act == MotionEvent.ACTION_DOWN) {
                    Haptics.touch(view, level);
                    if (selfScale) return false;
                    view.animate().cancel();
                    view.animate().scaleX(scale).scaleY(scale)
                            .setDuration(110).start();
                } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                    if (selfScale) return false;
                    view.animate().cancel();
                    view.animate().scaleX(1f).scaleY(1f)
                            .setDuration(190).start();
                }
                return false;   // 不消费：点击、长按照旧交给原逻辑
            }
        });
    }

    /** 触感等级常量，语义与 Haptics 对应 */
    public static final class Haptic {
        public static final int TICK  = 0;
        public static final int CLICK = 1;
        public static final int HEAVY = 2;
        private Haptic() {}
    }

    /** 一次性点亮：按钮点击后闪一下光，表示「生效了」 */
    public static void flash(final View v) {
        if (v == null) return;
        try {
            v.setAlpha(0.55f);
            v.animate().alpha(1f).setDuration(260).start();
        } catch (Throwable ignored) { }
    }
}
