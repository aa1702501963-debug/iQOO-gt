package com.iqoogt.app.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;

/**
 * 液态玻璃容器。
 *
 * 结构（自下而上）：
 *   1. 柔和投影          —— 让玻璃「浮」在背景光团上
 *   2. 半透明玻璃体      —— 背景的光会透上来
 *   3. 顶部镜面高光      —— 随手机倾斜移动的线性高光
 *   4. 对角光带          —— 一条窄亮带，倾斜时横向滑动
 *   5. 菲涅尔描边        —— 上/左亮、下/右暗的渐变描边
 *   6. 触摸光斑          —— 手指按到哪里，哪里亮一块，松手淡出
 *
 * 用法与原来的 LinearLayout 完全一致（Ui.card() 直接返回它），
 * 调用方不需要改一行代码；外部若调用了 setBackground，则按普通容器处理，不再叠加玻璃。
 */
public class GlassCard extends LinearLayout {

    /* 材质参数（由 Ui.card() 设置） */
    private float radius = 18f;
    private int bodyColor = 0x99FFFFFF;
    private float specular = 1f;      // 高光强度
    private float shadowStrength = 1f;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF inner = new RectF();
    private final Path path = new Path();
    private final Runnable onTilt = new Runnable() {
        @Override public void run() {
            if (getVisibility() == VISIBLE && isShown()) invalidate();
        }
    };

    /* 触摸光斑 */
    private float spotX, spotY, spotA;
    private float spotTarget;
    private ValueAnimator spotAnim;
    private boolean pressable = false;

    public GlassCard(Context c) { this(c, VERTICAL); }

    public GlassCard(Context c, int orientation) {
        super(c);
        setOrientation(orientation);
        setWillNotDraw(false);
        setClipToPadding(false);
        radius = Theme.dp(c, Theme.R_CARD);
        GlassEnv.get().addListener(onTilt);
    }

    /* ---------- 材质设置 ---------- */

    public GlassCard radiusDp(float dp) {
        radius = Theme.dp(getContext(), dp);
        invalidate();
        return this;
    }

    public GlassCard body(int color) {
        bodyColor = color;
        invalidate();
        return this;
    }

    public GlassCard specular(float v) {
        specular = v;
        invalidate();
        return this;
    }

    public GlassCard shadow(float v) {
        shadowStrength = v;
        invalidate();
        return this;
    }

    /** 整块可点：启用触摸光斑 + 按下时的轻微内缩 */
    public GlassCard pressable() {
        pressable = true;
        setClickable(true);
        return this;
    }

    /* ---------- 触摸光斑 ---------- */

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (pressable || isClickable()) {
            int act = e.getActionMasked();
            if (act == MotionEvent.ACTION_DOWN) {
                spotX = e.getX();
                spotY = e.getY();
                spotTarget = 1f;
                startSpot(true);
            } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                spotTarget = 0f;
                startSpot(false);
            } else if (act == MotionEvent.ACTION_MOVE) {
                spotX = e.getX();
                spotY = e.getY();
                if (spotA > 0.05f) invalidate();
            }
        }
        return super.onTouchEvent(e);
    }

    private void startSpot(final boolean up) {
        if (spotAnim != null) spotAnim.cancel();
        final float from = spotA;
        spotAnim = ValueAnimator.ofFloat(from, up ? 1f : 0f);
        spotAnim.setDuration(up ? 180 : 420);
        spotAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                spotA = (float) a.getAnimatedValue();
                invalidate();
            }
        });
        spotAnim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) { spotAnim = null; }
        });
        spotAnim.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (spotAnim != null) { spotAnim.cancel(); spotAnim = null; }
    }

    /* ---------- 绘制 ---------- */

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (getBackground() != null) return;   // 外部指定了背景，尊重外部

        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        rect.set(0, 0, w, h);

        /* 1. 投影 */
        if (shadowStrength > 0f) {
            p.reset();
            p.setAntiAlias(true);
            p.setColor(Theme.alpha(0x1B3A8C, 0.10f * shadowStrength));
            float sigma = Theme.dp(getContext(), 7f);
            p.setMaskFilter(new BlurMaskFilter(sigma, BlurMaskFilter.Blur.NORMAL));
            canvas.drawRoundRect(new RectF(Theme.dp(getContext(), 1f),
                    Theme.dp(getContext(), 5f), w - Theme.dp(getContext(), 1f), h), radius, radius, p);
            p.setMaskFilter(null);
        }

        /* 2. 玻璃体 */
        p.reset();
        p.setAntiAlias(true);
        p.setColor(bodyColor);
        canvas.drawRoundRect(rect, radius, radius, p);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (getBackground() != null) return;

        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        rect.set(0, 0, w, h);

        boolean fx = FxSettings.light;
        float spec = fx ? specular : 0f;
        float tx = fx ? GlassEnv.get().tiltX() : 0f;
        float ty = fx ? GlassEnv.get().tiltY() : -0.35f;

        canvas.save();
        path.reset();
        path.addRoundRect(rect, radius, radius, Path.Direction.CW);
        canvas.clipPath(path);

        /* 3. 顶部镜面高光：光源在左上方时高光偏左，倾斜手机时横向滑 */
        float cx = w * (0.5f + tx * 0.38f);
        float cy = h * (0.42f + ty * 0.30f);
        p.reset();
        p.setAntiAlias(true);
        p.setShader(new RadialGradient(cx, cy, Math.max(w, h) * 0.95f,
                new int[]{
                        Theme.alpha(0xFFFFFF, 0.50f * spec),
                        Theme.alpha(0xFFFFFF, 0.16f * spec),
                        Theme.alpha(0xFFFFFF, 0f)},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(rect, p);

        /* 4. 对角光带：一条 22° 的窄亮带，位置随倾角滑 */
        float bandX = w * (0.30f + tx * 0.55f);
        float bandW = w * 0.26f;
        p.reset();
        p.setAntiAlias(true);
        p.setShader(new LinearGradient(bandX - bandW, 0, bandX + bandW, h * 0.42f,
                new int[]{
                        Theme.alpha(0xFFFFFF, 0f),
                        Theme.alpha(0xFFFFFF, 0.20f * spec),
                        Theme.alpha(0xFFFFFF, 0f)},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(rect, p);

        /* 5. 底部反光：玻璃下缘会映出一点背景 */
        p.reset();
        p.setAntiAlias(true);
        p.setShader(new LinearGradient(0, h * 0.62f, 0, h,
                new int[]{
                        Theme.alpha(0xFFFFFF, 0f),
                        Theme.alpha(0xFFFFFF, 0.10f * spec)},
                null, Shader.TileMode.CLAMP));
        canvas.drawRect(rect, p);

        /* 6. 触摸光斑 */
        if (spotA > 0.01f) {
            float r = Math.max(w, h) * (0.35f + 0.25f * spotA);
            float spot = fx ? spotA : spotA * 0.45f;
            p.reset();
            p.setAntiAlias(true);
            p.setShader(new RadialGradient(spotX, spotY, r,
                    new int[]{
                            Theme.alpha(0xFFFFFF, 0.42f * spot),
                            Theme.alpha(0xFFFFFF, 0.14f * spot),
                            Theme.alpha(0xFFFFFF, 0f)},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(rect, p);
        }
        canvas.restore();

        /* 7. 菲涅尔描边：上亮下暗 */
        float sw = Math.max(1f, Theme.dp(getContext(), 1f));
        inner.set(sw * 0.5f, sw * 0.5f, w - sw * 0.5f, h - sw * 0.5f);
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(sw);
        p.setShader(new LinearGradient(0, 0, w * 0.35f, h,
                new int[]{
                        Theme.alpha(0xFFFFFF, 0.95f),
                        Theme.alpha(0xFFFFFF, 0.30f),
                        Theme.alpha(0x9FB4E8, 0.22f)},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRoundRect(inner, radius - sw * 0.5f, radius - sw * 0.5f, p);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
    }

    /** 给不透明卡片（原来靠白底）叠加一层玻璃观感时用：把体色压到半透明 */
    public static int glassy(int color, float keep) {
        return Theme.alpha(color, keep);
    }

    static boolean hasApi31() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
    }

    @SuppressWarnings("unused")
    private static void unusedView(View v) { }
}
