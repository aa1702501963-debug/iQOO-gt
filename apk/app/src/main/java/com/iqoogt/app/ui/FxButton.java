package com.iqoogt.app.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.Gravity;
import android.widget.TextView;

/**
 * 带光效的按钮。
 *
 * 主按钮（primary）：竖向渐变底 + 顶部镜面高光 + 底部内反光 + 一条每 3.4 秒
 * 扫过一次的流光；按下时整体提亮并轻微内缩，手感是「按下去陷了一点」。
 *
 * 次按钮（ghost）：玻璃质感，半透明白 + 上亮下暗描边。
 * 危险按钮（danger）：淡红玻璃 + 红字。
 *
 * 用法与普通 TextView 相同（Ui.btnPrimary 等返回它）。
 */
public class FxButton extends TextView {

    public static final int PRIMARY = 0;
    public static final int GHOST   = 1;
    public static final int DANGER  = 2;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private int kind = PRIMARY;
    private float radius;
    private boolean shiny = true;
    private ValueAnimator shim;
    private float phase = -1f;   // 0..1 流光位置；-1 不画
    private int baseTop, baseBottom;

    public FxButton(Context c, int kind) {
        super(c);
        this.kind = kind;
        this.radius = Theme.dp(c, Theme.R_SMALL);
        setGravity(Gravity.CENTER);
        setWillNotDraw(false);
        setBackground(null);
        style();
    }

    private void style() {
        switch (kind) {
            case PRIMARY:
                baseTop = 0xFF4A84FF;
                baseBottom = Theme.PRIMARY;
                setTextColor(Theme.ON_PRIMARY);
                break;
            case DANGER:
                baseTop = 0xFFFFFFFF;
                baseBottom = 0xFFFCE4E8;
                setTextColor(Theme.ERR);
                break;
            default:
                baseTop = 0xE6FFFFFF;
                baseBottom = 0xB3FFFFFF;
                setTextColor(Theme.FG2);
                break;
        }
    }

    /** 关掉周期性流光（列表里大量按钮时用） */
    public FxButton noShine() {
        shiny = false;
        stopShine();
        return this;
    }

    public FxButton radiusDp(float dp) {
        radius = Theme.dp(getContext(), dp);
        invalidate();
        return this;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (shiny && kind == PRIMARY) startShine();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        stopShine();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (kind != PRIMARY || !shiny) return;
        if (visibility == VISIBLE) startShine(); else stopShine();
    }

    private void startShine() {
        if (shim != null || !FxSettings.light) return;
        shim = ValueAnimator.ofFloat(0f, 1f);
        shim.setDuration(3400);
        shim.setRepeatCount(ValueAnimator.INFINITE);
        shim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                float v = (float) a.getAnimatedValue();
                // 只用前 30% 的时间扫过，其余静止，观感像偶尔反一下光
                phase = v < 0.30f ? (v / 0.30f) : -1f;
                invalidate();
            }
        });
        shim.start();
    }

    private void stopShine() {
        if (shim != null) {
            shim.cancel();
            shim = null;
        }
        phase = -1f;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!FxSettings.light && shim != null) stopShine();
        int w = getWidth(), h = getHeight();
        if (w > 0 && h > 0) {
            boolean down = isPressed();
            canvas.save();
            if (down) canvas.scale(0.972f, 0.972f, w * 0.5f, h * 0.5f);
            rect.set(0, 0, w, h);

            /* 底：竖向渐变 */
            p.reset();
            p.setAntiAlias(true);
            int c1 = down ? Theme.mix(baseTop, 0xFFFFFFFF, 0.16f) : baseTop;
            int c2 = down ? Theme.mix(baseBottom, 0xFFFFFFFF, 0.16f) : baseBottom;
            p.setShader(new LinearGradient(0, 0, 0, h,
                    new int[]{c1, c2}, null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, radius, radius, p);

            /* 顶部镜面高光 */
            p.reset();
            p.setAntiAlias(true);
            float top = kind == PRIMARY ? 0.34f : 0.85f;
            p.setShader(new LinearGradient(0, 0, 0, h * 0.55f,
                    new int[]{Theme.alpha(0xFFFFFF, top), Theme.alpha(0xFFFFFF, 0f)},
                    null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(rect, radius, radius, p);

            /* 底部内反光：按钮下缘映出一点光 */
            if (kind == PRIMARY) {
                p.reset();
                p.setAntiAlias(true);
                p.setShader(new LinearGradient(0, h * 0.55f, 0, h,
                        new int[]{Theme.alpha(0xFFFFFF, 0f), Theme.alpha(0xFFFFFF, 0.12f)},
                        null, Shader.TileMode.CLAMP));
                canvas.drawRoundRect(rect, radius, radius, p);
            }

            /* 流光 */
            if (phase >= 0f && kind == PRIMARY) {
                float bw = w * 0.34f;
                float x = -bw + (w + bw * 2f) * phase;
                p.reset();
                p.setAntiAlias(true);
                p.setShader(new LinearGradient(x - bw, 0, x + bw, h * 0.6f,
                        new int[]{
                                Theme.alpha(0xFFFFFF, 0f),
                                Theme.alpha(0xFFFFFF, 0.42f),
                                Theme.alpha(0xFFFFFF, 0f)},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawRoundRect(rect, radius, radius, p);
            }

            /* 描边：主按钮上亮下暗；次按钮整体淡 */
            float sw = Math.max(1f, Theme.dp(getContext(), 1f));
            rect.set(sw * 0.5f, sw * 0.5f, w - sw * 0.5f, h - sw * 0.5f);
            p.reset();
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(sw);
            if (kind == PRIMARY) {
                p.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{Theme.alpha(0xFFFFFF, 0.55f), Theme.alpha(0xFFFFFF, 0.05f)},
                        null, Shader.TileMode.CLAMP));
            } else {
                p.setShader(new LinearGradient(0, 0, 0, h,
                        new int[]{Theme.alpha(0xFFFFFF, 0.95f), Theme.alpha(0xB9C7E6, 0.45f)},
                        null, Shader.TileMode.CLAMP));
            }
            canvas.drawRoundRect(rect, radius - sw * 0.5f, radius - sw * 0.5f, p);
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);
            canvas.restore();
        }
        super.onDraw(canvas);
    }
}
