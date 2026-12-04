package com.iqoogt.app.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

/**
 * 首页的充电功率环。
 *
 * 对应 WebUI 里那个 120×120、r=52、stroke=9 的 SVG 环：
 * 底环是极淡的描边，前景环带渐变、圆头、从 12 点方向顺时针长出来。
 * 满量程 0–100W（和网页版一致，ratio = pw / 100）。
 */
public class RingView extends View {

    private static final float MAX_W = 100f;
    private static final float SW_RATIO = 9f / 120f;   // 描边相对边长

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tipPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();

    /** 充电中才呼吸：没在充就静止，不白烧电 */
    private boolean breathing = false;
    private float breath = 0f;
    private ValueAnimator breathAnim;

    private float progress = 0f;      // 0..1 实际绘制值
    private float target = 0f;
    private ValueAnimator anim;
    private Shader shader;
    private int shaderSize = -1;

    public RingView(Context c) {
        super(c);
        bgPaint.setStyle(Paint.Style.STROKE);
        bgPaint.setStrokeCap(Paint.Cap.BUTT);
        bgPaint.setColor(Theme.LINE);
        fgPaint.setStyle(Paint.Style.STROKE);
        fgPaint.setStrokeCap(Paint.Cap.ROUND);
        glowPaint.setStyle(Paint.Style.STROKE);
        glowPaint.setStrokeCap(Paint.Cap.ROUND);
        tipPaint.setAntiAlias(true);
    }

    /** 有电流时开呼吸光效，停了关掉 */
    public void setBreathing(boolean on) {
        if (!FxSettings.light) on = false;
        if (on == breathing) return;
        breathing = on;
        if (on) {
            breathAnim = ValueAnimator.ofFloat(0f, 1f);
            breathAnim.setDuration(2200);
            breathAnim.setRepeatCount(ValueAnimator.INFINITE);
            breathAnim.setRepeatMode(ValueAnimator.REVERSE);
            breathAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override public void onAnimationUpdate(ValueAnimator a) {
                    breath = (float) a.getAnimatedValue();
                    invalidate();
                }
            });
            breathAnim.start();
        } else {
            if (breathAnim != null) { breathAnim.cancel(); breathAnim = null; }
            breath = 0f;
            invalidate();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (breathAnim != null) { breathAnim.cancel(); breathAnim = null; }
        if (anim != null) { anim.cancel(); anim = null; }
    }

    /** 设置功率（瓦）。值没变就什么都不做，避免无意义重绘。 */
    public void setPower(double w) {
        float t = (float) Math.max(0, Math.min(1, w / MAX_W));
        if (Math.abs(t - target) < 0.002f) return;
        target = t;
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(progress, t);
        anim.setDuration(280);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                progress = (Float) a.getAnimatedValue();
                invalidate();
            }
        });
        anim.start();
    }

    public void snapTo(double w) {
        float t = (float) Math.max(0, Math.min(1, w / MAX_W));
        target = t;
        progress = t;
        if (anim != null) { anim.cancel(); anim = null; }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas cv) {
        int w = getWidth();
        int h = getHeight();
        int size = Math.min(w, h);
        if (size <= 0) return;

        float stroke = size * SW_RATIO;
        float inset = stroke / 2f + size * 0.075f;   // 给外圈柔光留位置，避免被 View 边界裁成方边
        arcRect.set((w - size) / 2f + inset, (h - size) / 2f + inset,
                (w + size) / 2f - inset, (h + size) / 2f - inset);

        bgPaint.setStrokeWidth(stroke);
        bgPaint.setColor(Theme.alpha(Theme.LINE, 0.85f));
        cv.drawArc(arcRect, 0, 360, false, bgPaint);

        if (progress <= 0.001f) return;

        if (shader == null || shaderSize != size) {
            shaderSize = size;
            shader = new LinearGradient(arcRect.left, arcRect.top, arcRect.right, arcRect.bottom,
                    new int[]{0xFF5B8DFF, 0xFF2F6BFF, 0xFF1FA9C9},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP);
        }
        /* 光晕：三层由宽到窄的柔边弧，透明度随呼吸起伏。
           外扩量被限制在 inset 以内，不会被 View 边界切出方形硬边。 */
        float k = FxSettings.light ? (0.75f + 0.55f * breath) : 0.45f;
        glowPaint.setShader(shader);
        glowPaint.setMaskFilter(new android.graphics.BlurMaskFilter(
                stroke * 0.26f, android.graphics.BlurMaskFilter.Blur.NORMAL));
        float[] gw = {1.85f, 1.5f, 1.2f};
        float[] ga = {0.07f, 0.11f, 0.16f};
        for (int i = 0; i < 3; i++) {
            glowPaint.setStrokeWidth(stroke * gw[i]);
            glowPaint.setAlpha(Math.round(255 * ga[i] * k));
            cv.drawArc(arcRect, -90f, 360f * progress, false, glowPaint);
        }
        glowPaint.setMaskFilter(null);

        fgPaint.setStrokeWidth(stroke);
        fgPaint.setShader(shader);
        cv.drawArc(arcRect, -90f, 360f * progress, false, fgPaint);

        /* 弧头的高光点：像玻璃环上的一粒反光 */
        double ang = Math.toRadians(-90f + 360f * progress);
        float cx = arcRect.centerX() + (float) Math.cos(ang) * arcRect.width() / 2f;
        float cy = arcRect.centerY() + (float) Math.sin(ang) * arcRect.height() / 2f;
        tipPaint.reset();
        tipPaint.setAntiAlias(true);
        tipPaint.setShader(new android.graphics.RadialGradient(cx, cy, stroke * 0.95f,
                new int[]{Theme.alpha(0xFFFFFF, 0.95f), Theme.alpha(0xFFFFFF, 0f)},
                null, Shader.TileMode.CLAMP));
        cv.drawCircle(cx, cy, stroke * 0.95f, tipPaint);
    }
}
