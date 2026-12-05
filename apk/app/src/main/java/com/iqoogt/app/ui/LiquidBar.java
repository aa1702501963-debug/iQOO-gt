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
    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG);   // 内部重采样：双线性
    private final Paint bmpSat = new Paint(Paint.FILTER_BITMAP_FLAG); // 最终上屏：提饱和，玻璃更鲜活
    private static final float S = 2f;                               // 1/2 分辨率：内容要看得清才"通透"
    private int snapY0 = 0;                             // 采样贴图里"底栏顶边"对应的行
    /* 上下各多采一截：边缘折射带真正去读底栏上/下方的内容并镜像折叠进来 */
    private static final int EXTRA_DP = 44;
    private final RectF rect = new RectF();
    private final RectF pill = new RectF();
    private final Rect src = new Rect();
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
        android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
        cm.setSaturation(1.25f);
        bmpSat.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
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
        int ex = Theme.dp(getContext(), EXTRA_DP);
        int sw = Math.max(1, (int) (w / S)), sh = Math.max(1, (int) ((hgt + ex * 2) / S));
        snapY0 = (int) (ex / S);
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
        c.scale(1f / S, 1f / S);
        c.translate(0, ex);
        try {
            host.drawBackdrop(c);
        } catch (Throwable ignored) { }
        c.restore();

        boxBlur(snap, 2);   // 轻磨砂：半分辨率上 2px ≈ 屏幕上 4px，内容仍认得出

        Canvas lc = new Canvas(lens);
        lc.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        float edge = Theme.dp(getContext(), 17f);
        float step = 2f;
        Rect src = new Rect();
        RectF dst = new RectF();
        /* 整体微凸：采样范围向中心收 5%，整条玻璃都是一枚浅透镜 */
        float zoom = 1.05f;
        float barRows = hgt / S;
        float vPad = barRows * (1f - 1f / zoom) * 0.5f;
        int srcTop = (int) (snapY0 + vPad);
        int srcBot = (int) Math.max(srcTop + 1, snapY0 + barRows - vPad);
        for (float x = 0; x < w; x += step) {
            float mid = x + step * 0.5f;
            float dEdge = Math.min(mid, w - mid);
            float k = 0f;
            if (dEdge < edge) {
                float t = 1f - dEdge / edge;
                k = t * t;
            }
            float base = w * 0.5f + (mid - w * 0.5f) / zoom;      // 微凸
            float sampleX = base + (w * 0.5f - base) * k * 0.55f; // 边缘再向内折叠
            float sx = sampleX / S;
            src.set((int) sx, srcTop, (int) Math.max(sx + 1, sx + step / S + 0.6f), srcBot);
            dst.set(x, 0, x + step + 0.4f, hgt);
            lc.drawBitmap(snap, src, dst, bmp);
        }
        /* 上缘：把底栏上方的内容镜像折叠进来（真正读到 EXTRA 区域） */
        float band = Theme.dp(getContext(), 12f);
        for (float y = 0; y < band; y += 2f) {
            float t = 1f - y / band;
            float sy = snapY0 - (band * t * 1.2f) / S;
            int sy0 = (int) Math.max(0, sy);
            src.set(0, sy0, sw, (int) Math.min(sh, Math.max(sy0 + 1, sy + 1.2f)));
            dst.set(0, y, w, y + 2.4f);
            lc.drawBitmap(snap, src, dst, bmp);
            /* 下缘：把底栏下方的内容镜像折叠进来 */
            float y2 = hgt - y - 2f;
            float sy2 = snapY0 + barRows + (band * t * 1.2f) / S;
            int sy2i = (int) Math.min(sh - 1, Math.max(0, sy2));
            src.set(0, Math.max(0, sy2i - 1), sw, Math.min(sh, sy2i + 1));
            dst.set(0, y2, w, y2 + 2.4f);
            lc.drawBitmap(snap, src, dst, bmp);
        }
        lensDirty = false;
    }

    /** 滑动窗口盒式模糊（横竖各一遍），只在小贴图上做，开销很低 */
    private static void boxBlur(Bitmap b, int r) {
        int w = b.getWidth(), h = b.getHeight();
        if (w < 3 || h < 3 || r < 1) return;
        int[] px = new int[w * h];
        int[] tmp = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        int win = r * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int sa = 0, sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int c = px[row + Math.max(0, Math.min(w - 1, i))];
                sa += (c >>> 24); sr += (c >> 16 & 255); sg += (c >> 8 & 255); sb += (c & 255);
            }
            for (int x = 0; x < w; x++) {
                tmp[row + x] = (sa / win << 24) | (sr / win << 16) | (sg / win << 8) | (sb / win);
                int add = px[row + Math.min(w - 1, x + r + 1)];
                int del = px[row + Math.max(0, x - r)];
                sa += (add >>> 24) - (del >>> 24);
                sr += (add >> 16 & 255) - (del >> 16 & 255);
                sg += (add >> 8 & 255) - (del >> 8 & 255);
                sb += (add & 255) - (del & 255);
            }
        }
        for (int x = 0; x < w; x++) {
            int sa = 0, sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int c = tmp[Math.max(0, Math.min(h - 1, i)) * w + x];
                sa += (c >>> 24); sr += (c >> 16 & 255); sg += (c >> 8 & 255); sb += (c & 255);
            }
            for (int y = 0; y < h; y++) {
                px[y * w + x] = (sa / win << 24) | (sr / win << 16) | (sg / win << 8) | (sb / win);
                int add = tmp[Math.min(h - 1, y + r + 1) * w + x];
                int del = tmp[Math.max(0, y - r) * w + x];
                sa += (add >>> 24) - (del >>> 24);
                sr += (add >> 16 & 255) - (del >> 16 & 255);
                sg += (add >> 8 & 255) - (del >> 8 & 255);
                sb += (add & 255) - (del & 255);
            }
        }
        b.setPixels(px, 0, w, 0, 0, w, h);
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
        if (lens != null) cv.drawBitmap(lens, 0, 0, bmpSat);

        /* 3. tint：极薄的一层白，背后的颜色必须透出来 */
        p.reset();
        p.setAntiAlias(true);
        p.setColor(Theme.alpha(0xFFFFFF, 0.10f));
        cv.drawRect(rect, p);

        /* 3d. 玻璃自带的体积：上亮下暗的整片渐变 + 两团缓慢流动的柔光。
               这些不依赖背后有没有内容，任何时候都看得出是一块活的玻璃。 */
        p.reset();
        p.setAntiAlias(true);
        p.setShader(new LinearGradient(0, 0, 0, hgt,
                new int[]{
                        Theme.alpha(0xFFFFFF, 0.16f),
                        Theme.alpha(0xFFFFFF, 0.02f),
                        Theme.alpha(0x2B3F7A, 0.10f)},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        cv.drawRect(rect, p);

        long ms = System.currentTimeMillis();
        float ph = (ms % 9000L) / 9000f * 6.2832f;
        p.reset();
        p.setAntiAlias(true);
        p.setShader(new RadialGradient(
                w * (0.24f + 0.16f * (float) Math.sin(ph)),
                hgt * (0.30f + 0.10f * (float) Math.cos(ph)),
                Math.max(w, hgt) * 0.42f,
                new int[]{Theme.alpha(0xFFFFFF, 0.12f), Theme.alpha(0xFFFFFF, 0f)},
                null, Shader.TileMode.CLAMP));
        cv.drawRect(rect, p);
        p.reset();
        p.setAntiAlias(true);
        p.setShader(new RadialGradient(
                w * (0.74f + 0.16f * (float) Math.cos(ph * 0.8f)),
                hgt * (0.72f + 0.10f * (float) Math.sin(ph * 0.8f)),
                Math.max(w, hgt) * 0.40f,
                new int[]{Theme.alpha(0x35D6FF, 0.10f), Theme.alpha(0x35D6FF, 0f)},
                null, Shader.TileMode.CLAMP));
        cv.drawRect(rect, p);

        /* 4. 镜面高光 + 对角光带（随倾角滑） */
        if (fx) {
            float tx = GlassEnv.get().tiltX();
            float ty = GlassEnv.get().tiltY();
            p.reset();
            p.setAntiAlias(true);
            float bandX = w * (0.28f + tx * 0.55f);
            float bandW = w * 0.24f;
            p.reset();
            p.setAntiAlias(true);
            p.setShader(new LinearGradient(bandX - bandW, 0, bandX + bandW, hgt * 0.5f,
                    new int[]{
                            Theme.alpha(0xFFFFFF, 0f),
                            Theme.alpha(0xFFFFFF, 0.16f),
                            Theme.alpha(0xFFFFFF, 0f)},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            cv.drawRect(rect, p);
        }

        /* 5. 边缘色散：青/品红两条极细的线，假装色差 */
        p.reset();
        p.setAntiAlias(true);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Theme.dp(getContext(), 1.2f));
        p.setColor(Theme.alpha(0x5B8DFF, 0.26f));
        rect.inset(Theme.dp(getContext(), 2f), Theme.dp(getContext(), 2f));
        cv.drawRoundRect(rect, radius, radius, p);
        rect.set(0, 0, w, hgt);
        p.setStyle(Paint.Style.FILL);

        /* 6. 选中胶囊：一块更厚的主色玻璃，位置跟手 */
        float pad = Theme.dp(getContext(), 5f);
        float pw = tabW - pad * 2f;
        float cx = selPos * tabW + tabW * 0.5f;
        float grow = stretch * Theme.dp(getContext(), 10f);
        pill.set(cx - pw * 0.5f - grow, pad, cx + pw * 0.5f + grow, hgt - pad);
        /* 凸透镜：把胶囊背后那块内容放大 1.4 倍画进去，背后的字和卡片会被明显撑大 */
        if (snap != null) {
            cv.save();
            path.reset();
            path.addRoundRect(pill, pillRadius, pillRadius, Path.Direction.CW);
            cv.clipPath(path);
            float zoom = 1.5f + 0.3f * stretch;
            float scx = pill.centerX() / S, scy = snapY0 + pill.centerY() / S;
            float halfW = pill.width() / S / zoom * 0.5f, halfH = pill.height() / S / zoom * 0.5f;
            src.set(Math.max(0, (int) (scx - halfW)), Math.max(0, (int) (scy - halfH)),
                    Math.min(snap.getWidth(), (int) (scx + halfW) + 1),
                    Math.min(snap.getHeight(), (int) (scy + halfH) + 1));
            cv.drawBitmap(snap, src, pill, bmpSat);
            p.reset();
            p.setAntiAlias(true);
            p.setColor(Theme.alpha(0xFFFFFF, 0.10f));
            cv.drawRect(pill, p);
            cv.restore();
        }
        p.reset();
        p.setAntiAlias(true);
        p.setColor(Theme.alpha(Theme.PRIMARY, 0.10f));
        cv.drawRoundRect(pill, pillRadius, pillRadius, p);
        p.reset();
        p.setAntiAlias(true);
        p.setShader(new LinearGradient(0, pill.top, 0, pill.bottom,
                new int[]{
                        Theme.alpha(0xFFFFFF, 0.32f),
                        Theme.alpha(0xFFFFFF, 0.04f)},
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

        /* 光在慢慢流：只要窗口可见且光效开着，就继续下一帧 */
        if (FxSettings.light && getWindowVisibility() == View.VISIBLE) {
            postInvalidateDelayed(60);
        }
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
