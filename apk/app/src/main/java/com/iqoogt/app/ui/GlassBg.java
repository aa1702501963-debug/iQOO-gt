package com.iqoogt.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.View;

/**
 * 液态玻璃的背景光。
 *
 * 真正的毛玻璃需要把背后的内容模糊掉，代价很高；这里反过来做：
 * 先在页面最底层铺几团缓慢漂移的柔光，玻璃卡片半透明叠在上面，
 * 背景的光自然就「透」上卡片，看起来就是玻璃后面有深度。
 *
 * 光团用大径向渐变画，本来就没有硬边，不需要模糊；
 * Android 12 以上额外挂一层 RenderEffect 模糊，融合得更干净。
 *
 * 省电：约 11fps 重绘（变化极慢，肉眼看不出跳帧），
 * 不可见或离屏时立刻停止。
 */
public class GlassBg extends View {

    private static final long FRAME_MS = 110L;

    private static java.lang.ref.WeakReference<GlassBg> sLast;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler h = new Handler(Looper.getMainLooper());
    private float t = 0f;
    private boolean running = false;

    /* 颜色：主色系 + 冷暖对比，浅底上只给很低的透明度 */
    private static final int[] COLORS = {
            0xFF3F7CFF,   // 主蓝
            0xFF5CC8F0,   // 青
            0xFF8A7BFF,   // 紫
            0xFFFFB36B,   // 暖橙
            0xFF5FD8A8,   // 薄荷绿
    };
    private static final float[] ALPHA = {0.30f, 0.24f, 0.22f, 0.20f, 0.20f};
    private static final float[] SIZE  = {1.05f, 0.85f, 0.95f, 0.75f, 0.80f};

    private final Runnable loop = new Runnable() {
        @Override public void run() {
            if (!running) return;
            if (!FxSettings.motion) {      // 关了动态背景：只画一帧静帧，不循环
                running = false;
                return;
            }
            t += FRAME_MS / 1000f;
            invalidate();
            h.postDelayed(this, FRAME_MS);
        }
    };

    /** 动态背景开关被重新打开时，由 FxSettings 调用 */
    public static void kick() {
        GlassBg g = sLast == null ? null : sLast.get();
        if (g != null) g.restart();
    }

    private void restart() {
        running = true;
        h.removeCallbacks(loop);
        h.post(loop);
        invalidate();
    }

    public GlassBg(Context c) {
        super(c);
        sLast = new java.lang.ref.WeakReference<>(this);
        setBackgroundColor(Theme.BG);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                setRenderEffect(android.graphics.RenderEffect.createBlurEffect(
                        Theme.dp(c, 26f), Theme.dp(c, 26f), android.graphics.Shader.TileMode.CLAMP));
            } catch (Throwable ignored) { }
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        running = true;
        h.removeCallbacks(loop);
        h.post(loop);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        running = false;
        h.removeCallbacks(loop);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) {
            if (!running) {
                running = true;
                h.removeCallbacks(loop);
                h.post(loop);
            }
        } else {
            running = false;
            h.removeCallbacks(loop);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), hgt = getHeight();
        if (w <= 0 || hgt <= 0) return;
        float base = Math.max(w, hgt);

        for (int i = 0; i < COLORS.length; i++) {
            // 每个光团走自己的椭圆轨迹，相位错开，避免同步成"呼吸灯"
            float ph = i * 1.7f;
            float cx = w * (0.5f + 0.42f * (float) Math.sin(t * 0.11f + ph));
            float cy = hgt * (0.42f + 0.36f * (float) Math.cos(t * 0.09f + ph * 1.3f));
            float r = base * SIZE[i] * (0.92f + 0.08f * (float) Math.sin(t * 0.17f + ph));
            p.reset();
            p.setAntiAlias(true);
            p.setShader(new RadialGradient(cx, cy, r,
                    new int[]{
                            Theme.alpha(COLORS[i], ALPHA[i]),
                            Theme.alpha(COLORS[i], ALPHA[i] * 0.35f),
                            Theme.alpha(COLORS[i], 0f)},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, hgt, p);
        }
        p.reset();
        p.setShader(null);

        /* 顶部一层极淡的白，让上半屏更亮，符合「光源在上」的直觉 */
        p.setShader(new android.graphics.LinearGradient(0, 0, 0, hgt * 0.55f,
                new int[]{Theme.alpha(0xFFFFFF, 0.55f), Theme.alpha(0xFFFFFF, 0f)},
                null, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, w, hgt, p);
        p.setShader(null);
    }
}
