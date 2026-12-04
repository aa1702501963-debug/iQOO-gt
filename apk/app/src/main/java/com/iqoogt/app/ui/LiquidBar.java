package com.iqoogt.app.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.OvershootInterpolator;

/**
 * 液态玻璃底栏：可左右拖动切换页签。
 *
 * 折射是这么做的（参考 iOS 26 液态玻璃与开源实现里"位移贴图"的思路，
 * 但用 CPU 就能跑，不依赖 AGSL，老机型也有折射）：
 *
 *   1. 把底栏背后那一小块内容（背景光团 + 当前页）画到一张 1/3 分辨率的位图里，
 *      缩小再放大天然就是"磨砂"，不需要额外做高斯模糊；
 *   2. 按距离场逐条重采样：越靠近边缘，采样点越往中心收，
 *      边缘看到的就是被压缩、向内折叠的内容 —— 这就是凸透镜的折射感；
 *   3. 上下两条边单独再压一层上下镜像带，让四条边都有折射；
 *   4. 边缘再叠一圈青/品红色散细线（色差），真实玻璃的边缘就是这个味道；
 *   5. 最后盖 tint、随倾角滑动的镜面高光、对角光带、菲涅尔描边和柔和投影。
 *
 * 性能：折射贴图只在"底栏动了 / 页面滚动了 / 光团漂移了"时重算，
 * 页面滚动过程中沿用上一张贴图（滞后一帧，肉眼看不出），滚动停止后补算一次。
 *
 * 手势：在底栏上左右拖动，选中胶囊跟手移动；松手后吸到最近的一格并切换页面。
 */
public class LiquidBar extends View {

    public interface Host {
        /** 把底栏背后的内容画到给定画布（不含底栏自己） */
        void drawBackdrop(Canvas c);
        /** 页签数 */
        int tabCount();
        String label(int i);
        Drawable icon(int i);
        /** 当前页签（-1 表示还没选） */
        int current();
        /** 选中页签 */
        void onSelect(int i);
    }

    private Host host;
    private float selPos = 0f;          // 胶囊中心所在页签位置（可为小数，拖动时连续）
    private float selTarget = 0f;
    private boolean dragging = false;
    private float downX, downY, lastX;
    private boolean moved = false;
    private final int slop;

    private float radius, pillRadius;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF pill = new RectF();
    private final Path path = new Path();
    private final Handler h = new Handler(Looper.getMainLooper());

    /* 折射贴图 */
    private Bitmap lens;
    private Bitmap snap;
    private Canvas snapCanvas;
    private boolean lensDirty = true;
    private final Runnable refreshLens = new Runnable() {
        @Override public void run() { lensDirty = true; invalidate(); }
    };

    private ValueAnimator settle;
    private float stretch = 0f;         // 拖动时胶囊被拉长的量

    public LiquidBar(Context c) {
        super(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        radius = Theme.dp(c, 26);
        pillRadius = Theme.dp(c, 18);
        setClickable(true);
    }

    public void setHost(Host hst) {
        host = hst;
        selPos = selTarget = hst == null ? 0 : Math.max(0, hst.current());
        lensDirty = true;
        invalidate();
    }

    /** 外部切页后同步胶囊位置 */
    public void setCurrent(int i, boolean animate) {
        if (host == null) return;
        selTarget = clampIdx(i);
        if (animate) animateTo(selTarget);
        else {
            selPos = selTarget;
            invalidate();
        }
    }

    /** 背后的内容变了（页面滚动、切页）：过一会儿重算折射 */
    public void markBackdropChanged() {
        h.removeCallbacks(refreshLens);
        h.postDelayed(refreshLens, 110);
    }

    /** 光团漂移这类持续变化：低频重算 */
    public void pokeLens() {
        lensDirty = true;
    }

    private float clampIdx(float v) {
        int n = host == null ? 1 : host.tabCount();
        return v < 0 ? 0 : (v > n - 1 ? n - 1 : v);
    }

    /* ---------- 手势 ---------- */

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (host == null) return super.onTouchEvent(e);
        int act = e.getActionMasked();
        int n = host.tabCount();
        float tabW = getWidth() / (float) n;

        switch (act) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX();
                downY = e.getY();
                moved = false;
                dragging = false;
                if (settle != null) { settle.cancel(); settle = null; }
                Haptics.touch(this, Fx.Haptic.TICK);
                return true;

            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX;
                float dy = e.getY() - downY;
                if (!dragging) {
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                        dragging = true;
                        moved = true;
                        if (settle != null) { settle.cancel(); settle = null; }
                    } else if (Math.abs(dy) > slop) {
                        return true;   // 竖着划：不是我们的手势
                    } else {
                        return true;
                    }
                }
                float v = e.getX() - lastX;
                lastX = e.getX();
                selPos = clampIdx(selPos + v / tabW);
                // 往两边拖时胶囊被拉长一点，像一滴被拉开的液体
                stretch = Math.min(1f, Math.abs(v) / (tabW * 0.5f));
                invalidate();
                return true;
            }

            case MotionEvent.ACTION_UP: {
                if (dragging) {
                    dragging = false;
                    int target = Math.round(selPos);
                    selTarget = clampIdx(target);
                    Haptics.touch(this, target != host.current()
                            ? Fx.Haptic.HEAVY : Fx.Haptic.CLICK);
                    animateTo(selTarget);
                    if (target != host.current()) host.onSelect(target);
                    return true;
                }
                int idx = (int) Math.max(0, Math.min(n - 1, e.getX() / tabW));
                selTarget = idx;
                Haptics.touch(this, idx != host.current() ? Fx.Haptic.CLICK : Fx.Haptic.TICK);
                animateTo(selTarget);
                if (idx != host.current()) host.onSelect(idx);
                return true;
            }

            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                animateTo(selTarget);
                return true;
        }
        return super.onTouchEvent(e);
    }

    private void animateTo(final float target) {
        if (settle != null) settle.cancel();
        final float from = selPos;
        final float fromStretch = stretch;
        settle = ValueAnimator.ofFloat(0f, 1f);
        settle.setDuration(260);
        settle.setInterpolator(new OvershootInterpolator(1.1f));
        settle.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator a) {
                float t = (float) a.getAnimatedValue();
                selPos = from + (target - from) * t;
                stretch = fromStretch * (1f - t);
                invalidate();
            }
        });
        settle.start();
        markBackdropChanged();
    }

    /* ---------- 折射贴图 ---------- */

    /** 底栏背后那块内容，画到 1/3 分辨率的位图 */
    private void buildSnap() {
        int w = getWidth(), hgt = getHeight();
        if (w <= 0 || hgt <= 0 || host == null) return;
        int sw = Math.max(1, w / 3), sh = Math.max(1, hgt / 3);
        if (snap == null || snap.getWidth() != sw || snap.getHeight() != sh) {
            if (snap != null) snap.recycle();
            snap = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
            snapCanvas = new Canvas(snap);
        }
        snap.eraseColor(Theme.BG);
        if (lens == null || lens.getWidth() != w || lens.getHeight() != hgt) {
            if (lens != null) lens.recycle();
            lens = Bitmap.createBitmap(w, hgt, Bitmap.Config.ARGB_8888);
        }
        Canvas c = snapCanvas;
        c.save();
        c.scale(1f / 3f, 1f / 3f);
        try {
            host.drawBackdrop(c);
        } catch (Throwable ignored) { }
        c.restore();

        /* 逐条重采样：边缘采样点往中心收，形成凸透镜的折叠感 */
        Canvas lc = new Canvas(lens);
        lc.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        float edge = Theme.dp(getContext(), 17f);
        float step = 2f;
        Rect src = new Rect();
        RectF dst = new RectF();
        for (float x = 0; x < w; x += step) {
            float dEdge = Math.min(x + step * 0.5f, w - (x + step * 0.5f));
            float k = 0f;
            if (dEdge < edge) {
                float t = 1f - dEdge / edge;
                k = t * t;
            }
            // 采样点向中心靠拢，边缘内容被压缩折叠
            float sampleX = x + (w * 0.5f - (x + step * 0.5f)) * k * 0.62f;
            float sx = sampleX / 3f;
            src.set((int) sx, 0, (int) Math.max(sx + 1, sx + step / 3f + 0.6f), sh);
            dst.set(x, 0, x + step + 0.4f, hgt);
            lc.drawBitmap(snap, src, dst, null);
        }
        /* 上下两条边：再压一层上下镜像带，让上下缘也有折射 */
        float band = Theme.dp(getContext(), 12f);
        for (float y = 0; y < band; y += 2f) {
            float t = 1f - y / band;
            float sy = (y + band * t * 0.8f) / 3f;
            src.set(0, (int) sy, sw, (int) Math.max(sy + 1, sy + 1.2f));
            dst.set(0, y, w, y + 2.4f);
            lc.drawBitmap(snap, src, dst, null);
            float y2 = hgt - y - 2f;
            float sy2 = (hgt - (y + band * t * 0.8f)) / 3f;
            src.set(0, (int) Math.max(0, sy2 - 1), sw, (int) Math.max(sy2, 1));
            dst.set(0, y2, w, y2 + 2.4f);
            lc.drawBitmap(snap, src, dst, null);
        }
        lensDirty = false;
    }

    /* ---------- 绘制 ---------- */

    @Override
    protected void onDraw(Canvas cv) {
        int w = getWidth(), hgt = getHeight();
        if (w <= 0 || hgt <= 0 || host == null) return;
        int n = host.tabCount();
        float tabW = w / (float) n;
        rect.set(0, 0, w, hgt);

        boolean fx = FxSettings.light;

        /* 1. 投影 */
        p.reset();
        p.setAntiAlias(true);
        p.setColor(Theme.alpha(0x1B3A8C, 0.22f));
        p.setMaskFilter(new android.graphics.BlurMaskFilter(
                Theme.dp(getContext(), 12f), android.graphics.BlurMaskFilter.Blur.NORMAL));
        cv.drawRoundRect(new RectF(Theme.dp(getContext(), 3f), Theme.dp(getContext(), 9f),
                w - Theme.dp(getContext(), 2f), hgt), radius, radius, p);
        p.setMaskFilter(null);

        /* 2. 折射层 */
        if (lensDirty || lens == null) buildSnap();
        cv.save();
        path.reset();
        path.addRoundRect(rect, radius, radius, Path.Direction.CW);
        cv.clipPath(path);
        if (lens != null) cv.drawBitmap(lens, 0, 0, null);

        /* 3. tint：只带一点点白，背后的颜色要透出来才像玻璃 */
        p.reset();
        p.setAntiAlias(true);
        p.setColor(Theme.alpha(0xFFFFFF, 0.20f));
        cv.drawRect(rect, p);

        /* 3b. 玻璃厚度：靠边一圈内阴影（下/右更深），中间留空 —— 凸透镜的体积感 */
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        float thick = Theme.dp(getContext(), 13f);
        p.setStrokeWidth(thick);
        rect.set(thick * 0.5f, thick * 0.5f, w - thick * 0.5f, hgt - thick * 0.5f);
        p.setShader(new LinearGradient(0, 0, w * 0.25f, hgt,
                new int[]{
                        Theme.alpha(0xFFFFFF, 0.30f),
                        Theme.alpha(0x6E86C8, 0.06f),
                        Theme.alpha(0x2B3F7A, 0.20f)},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        cv.drawRoundRect(rect, radius - thick * 0.5f, radius - thick * 0.5f, p);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        rect.set(0, 0, w, hgt);

        /* 3c. 顶部内缘一条亮线 + 底部内缘一条暗线：玻璃的棱 */
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, Theme.dp(getContext(), 1.4f)));
        rect.set(Theme.dp(getContext(), 3f), Theme.dp(getContext(), 3f),
                w - Theme.dp(getContext(), 3f), hgt - Theme.dp(getContext(), 3f));
        p.setShader(new LinearGradient(0, 0, 0, hgt,
                new int[]{
                        Theme.alpha(0xFFFFFF, 0.85f),
                        Theme.alpha(0xFFFFFF, 0.10f),
                        Theme.alpha(0x2B3F7A, 0.22f)},
                new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
        cv.drawRoundRect(rect, radius - Theme.dp(getContext(), 3f),
                radius - Theme.dp(getContext(), 3f), p);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        rect.set(0, 0, w, hgt);

        /* 4. 镜面高光 + 对角光带（随倾角滑） */
        if (fx) {
            float tx = GlassEnv.get().tiltX();
            float ty = GlassEnv.get().tiltY();
            p.reset();
            p.setAntiAlias(true);
            p.setShader(new RadialGradient(w * (0.5f + tx * 0.38f),
                    hgt * (0.35f + ty * 0.30f), Math.max(w, hgt) * 0.9f,
                    new int[]{
                            Theme.alpha(0xFFFFFF, 0.55f),
                            Theme.alpha(0xFFFFFF, 0.18f),
                            Theme.alpha(0xFFFFFF, 0f)},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            cv.drawRect(rect, p);

            float bandX = w * (0.28f + tx * 0.55f);
            float bandW = w * 0.24f;
            p.reset();
            p.setAntiAlias(true);
            p.setShader(new LinearGradient(bandX - bandW, 0, bandX + bandW, hgt * 0.5f,
                    new int[]{
                            Theme.alpha(0xFFFFFF, 0f),
                            Theme.alpha(0xFFFFFF, 0.24f),
                            Theme.alpha(0xFFFFFF, 0f)},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            cv.drawRect(rect, p);
        }

        /* 5. 边缘色散：青/品红两条极细的线，假装色差 */
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Theme.dp(getContext(), 1.2f));
        p.setColor(Theme.alpha(0x35D6FF, 0.46f));
        rect.inset(Theme.dp(getContext(), 1.6f), Theme.dp(getContext(), 1.6f));
        cv.drawRoundRect(rect, radius, radius, p);
        p.setColor(Theme.alpha(0xFF4FD8, 0.34f));
        rect.inset(Theme.dp(getContext(), 1.4f), Theme.dp(getContext(), 1.4f));
        cv.drawRoundRect(rect, radius, radius, p);
        rect.set(0, 0, w, hgt);
        p.setStyle(Paint.Style.FILL);

        /* 6. 选中胶囊：一块更厚的主色玻璃，位置跟手 */
        float pad = Theme.dp(getContext(), 5f);
        float pw = tabW - pad * 2f;
        float cx = selPos * tabW + tabW * 0.5f;
        float grow = stretch * Theme.dp(getContext(), 10f);
        pill.set(cx - pw * 0.5f - grow, pad, cx + pw * 0.5f + grow, hgt - pad);
        p.reset();
        p.setAntiAlias(true);
        p.setColor(Theme.alpha(Theme.PRIMARY, 0.16f));
        cv.drawRoundRect(pill, pillRadius, pillRadius, p);
        p.reset();
        p.setAntiAlias(true);
        p.setShader(new LinearGradient(0, pill.top, 0, pill.bottom,
                new int[]{
                        Theme.alpha(0xFFFFFF, 0.70f),
                        Theme.alpha(0xFFFFFF, 0.10f)},
                null, Shader.TileMode.CLAMP));
        cv.drawRoundRect(pill, pillRadius, pillRadius, p);
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1f, Theme.dp(getContext(), 1f)));
        p.setShader(new LinearGradient(0, pill.top, 0, pill.bottom,
                new int[]{
                        Theme.alpha(0xFFFFFF, 0.95f),
                        Theme.alpha(Theme.PRIMARY, 0.25f)},
                null, Shader.TileMode.CLAMP));
        cv.drawRoundRect(pill, pillRadius, pillRadius, p);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);
        cv.restore();

        /* 7. 菲涅尔描边 */
        float sw = Math.max(1f, Theme.dp(getContext(), 1f));
        rect.set(sw * 0.5f, sw * 0.5f, w - sw * 0.5f, hgt - sw * 0.5f);
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(sw);
        p.setShader(new LinearGradient(0, 0, w * 0.35f, hgt,
                new int[]{
                        Theme.alpha(0xFFFFFF, 0.98f),
                        Theme.alpha(0xFFFFFF, 0.34f),
                        Theme.alpha(0x9FB4E8, 0.26f)},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        cv.drawRoundRect(rect, radius - sw * 0.5f, radius - sw * 0.5f, p);
        p.setShader(null);
        p.setStyle(Paint.Style.FILL);

        /* 8. 图标与文字 */
        int cur = host.current();
        for (int i = 0; i < n; i++) {
            float tx = i * tabW + tabW * 0.5f;
            float near = 1f - Math.min(1f, Math.abs(selPos - i));   // 胶囊离这格多近
            int color = Theme.mix(Theme.FG3, Theme.PRIMARY, near);
            float iconSize = Theme.dp(getContext(), 22f) * (1f + 0.06f * near);
            float textSize = Theme.sp(getContext(), 10f) * (1f + 0.04f * near);
            float gap = Theme.dp(getContext(), 3f);
            /* 图标 + 间距 + 文字视觉高度，整块在底栏里垂直居中 */
            float blockH = iconSize + gap + textSize;
            float top = hgt * 0.5f - blockH * 0.5f;
            Drawable d = host.icon(i);
            if (d != null) {
                d.setBounds((int) (tx - iconSize * 0.5f), (int) top,
                        (int) (tx + iconSize * 0.5f), (int) (top + iconSize));
                d.mutate();
                d.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
                d.draw(cv);
            }
            p.reset();
            p.setAntiAlias(true);
            p.setColor(color);
            p.setTextSize(textSize);
            p.setTypeface(near > 0.5f ? Theme.bold() : Theme.medium());
            String s = host.label(i);
            float tw = p.measureText(s);
            float ty = top + iconSize + gap + textSize * 0.88f;   // 中文基线
            cv.drawText(s, tx - tw * 0.5f, ty, p);
        }

        /* 拖动时把当前格高亮交给胶囊 */
        if (cur < 0) return;
    }

    @Override
    protected void onSizeChanged(int w, int hgt, int oldw, int oldh) {
        super.onSizeChanged(w, hgt, oldw, oldh);
        lensDirty = true;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        h.removeCallbacks(refreshLens);
        if (settle != null) { settle.cancel(); settle = null; }
        if (snap != null) { snap.recycle(); snap = null; }
        if (lens != null) { lens.recycle(); lens = null; }
    }
}
