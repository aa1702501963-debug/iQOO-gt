package com.iqoogt.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

/**
 * 液态玻璃底栏（移植自 Kyant Backdrop LiquidBottomTabs 的视觉规格）。
 *
 * 三层结构（与参考组件一致）：
 *   1. 外条 64dp / 内条 56dp / 4dp 内边距，Capsule 全圆角；
 *   2. 外条背景采样页背内容：vibrancy（饱和 ×1.5）→ blur 8dp → lens 折射；
 *      表面色 #FAFAFA @40%；
 *   3. 选中胶囊：lens(10×14, 色散) + 高光 + 投影 + 内阴影；
 *      表面 黑 10%×(1-p) + 黑 3%×p；胶囊内看到的是「强调色标签内容」被玻璃放大，
 *      胶囊外是普通色标签内容；按压缩放 78/56，速度快时横向拉/纵向压。
 *
 * 工程是纯 Java View（无 Compose / AGSL 依赖）：
 *   折射用画布三段映射在 GPU 上完成（中央放大 + 左右边缘压扁折叠，接缝连续、
 *   中心严格对位、不引入整体平移）；模糊与提饱和走 API 31+ RenderEffect。
 *
 * 动画由自带的 16ms ticker 推进（不依赖 onDraw 触发，否则没人 invalidate 就永远不动）。
 */
public class LiquidBar extends FrameLayout {

    public interface Host {
        void drawBackdrop(Canvas c);
        int tabCount();
        String label(int i);
        Drawable icon(int i);
        int current();
        void onSelect(int i);
    }

    /* ---- 参考规格常量（dp） ---- */
    private static final int OUTER_H = 64;
    private static final int INNER_H = 56;
    private static final int PAD = 4;
    private static final float BLUR_DP = 8f;
    /** 外条折射：边缘折叠带宽 / 中央放大量 */
    private static final float LENS_EDGE_DP = 20f;
    private static final float LENS_SCALE = 1.06f;
    /** 胶囊折射：边缘带 / 放大量（都乘 pressProgress） */
    private static final float CAP_EDGE_DP = 10f;
    private static final float CAP_SCALE = 0.05f;
    private static final int CONTAINER = 0xFFFAFAFA;
    private static final float CONTAINER_A = 0.40f;
    private static final int ACCENT = 0xFF0088FF;
    private static final float PRESSED_SCALE = 78f / 56f;

    /* ---- 弹簧：阻尼比 ζ + 刚度 k，与参考 spring(dampingRatio, stiffness) 一致 ---- */
    private static final float K_VALUE = 1000f, Z_VALUE = 1f;
    private static final float K_PRESS = 1000f, Z_PRESS = 1f;
    private static final float K_SX = 250f, Z_SX = 0.6f;
    private static final float K_SY = 250f, Z_SY = 0.7f;
    private static final float K_VEL = 300f, Z_VEL = 0.5f;
    private static final float K_PANEL = 300f, Z_PANEL = 0.5f;
    /** 积分子步上限：显式欧拉在 k=1000 时步长必须远小于 2/ω≈0.063s */
    private static final float MAX_SUB = 0.004f;

    /** 当前渲染档位（给设置页显示用） */
    private static String tier = "—";

    public static String tier() { return tier; }

    private Host host;
    private final int slop;

    /* 动画状态（index 为单位，0..n-1） */
    private float value = 0f, vel = 0f, target = 0f;
    private float press = 0f, pressVel = 0f, pressTarget = 0f;
    private float scaleX = 1f, scaleVX = 0f, scaleY = 1f, scaleVY = 0f;
    private float velS = 0f, velSV = 0f;          // 平滑后的展示速度（速度挤压用）
    private float dragTotal = 0f, panelVel = 0f;  // 拖动累计位移（整条跟手用）
    private boolean pendingRelease = false;       // 程序切页：到位后再回落
    private boolean dragging = false;
    private float downX, downY, lastX;
    private boolean animating = false;
    private long lastT = 0;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final RectF pill = new RectF();
    private final RectF box = new RectF();
    private final Handler h = new Handler(Looper.getMainLooper());

    private Backdrop backdrop;
    private Overlay overlay;
    private boolean gpuBlur = false;

    private Drawable[] icons;
    private PorterDuffColorFilter cfFg3, cfAccent;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            long now = System.nanoTime();
            float dt = lastT == 0 ? 0.016f : Math.min(0.05f, (now - lastT) / 1e9f);
            lastT = now;
            if (animating) {
                stepAnim(dt);
                overlay.invalidate();
            }
            if (backdrop != null) backdrop.invalidate();
            if (isShown()) h.postDelayed(this, 16);
        }
    };

    public LiquidBar(Context c) {
        super(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        setClickable(true);
        setWillNotDraw(false);
        /* 胶囊按压时放大到 78dp，会鼓出 64dp 的外条，不能被父容器裁掉 */
        setClipChildren(false);
        setClipToPadding(false);

        backdrop = new Backdrop(c);
        overlay = new Overlay(c);
        addView(backdrop, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(overlay, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        final float radius = Theme.dp(c, OUTER_H) / 2f;
        backdrop.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        backdrop.setClipToOutline(true);

        if (Build.VERSION.SDK_INT >= 31) {
            try {
                float r = Theme.dp(c, BLUR_DP);
                RenderEffect blur = RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP);
                RenderEffect vibrancy = RenderEffect.createColorFilterEffect(
                        new ColorMatrixColorFilter(vibrancyMatrix()), blur);
                backdrop.setRenderEffect(vibrancy);
                gpuBlur = true;
            } catch (Throwable ignored) { gpuBlur = false; }
        }
        tier = gpuBlur ? "GPU 实时模糊 8dp + 提饱和 + 折射" : "GPU 折射（系统不支持实时模糊）";
    }

    /** vibrancy：饱和度 ×1.5（与参考 ColorFilter.vibrancy 同一套 ColorMatrix） */
    private static ColorMatrix vibrancyMatrix() {
        float s = 1.5f, inv = 1f - s;
        float r = 0.213f * inv, g = 0.715f * inv, b = 0.072f * inv;
        ColorMatrix m = new ColorMatrix();
        m.set(new float[]{
                r + s, g,     b,     0, 0,
                r,     g + s, b,     0, 0,
                r,     g,     b + s, 0, 0,
                0,     0,     0,     1, 0
        });
        return m;
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        lastT = 0;
        h.post(ticker);
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        h.removeCallbacks(ticker);
        lastT = 0;
    }

    public void setHost(Host hst) {
        host = hst;
        icons = null;
        value = target = hst == null ? 0 : clampIdx(hst.current());
        vel = velS = velSV = 0;
        invalidate();
    }

    /**
     * 切页：animate=false 直接到位；animate=true 走参考的 animateToValue ——
     * 先 press()（胶囊鼓到 78/56），value 弹簧追目标，接近目标后再 release() 回落。
     */
    public void setCurrent(int i, boolean animate) {
        if (host == null) return;
        target = clampIdx(i);
        if (!animate) {
            value = target;
            vel = velS = velSV = 0f;
            press = pressTarget = 0f;
            pressVel = 0f;
            scaleX = scaleY = 1f;
            scaleVX = scaleVY = 0f;
            dragTotal = panelVel = 0f;
            pendingRelease = false;
            animating = false;
            overlay.invalidate();
            if (backdrop != null) backdrop.invalidate();
            return;
        }
        pressTarget = 1f;
        pendingRelease = true;
        kick();
    }

    /** 兼容旧调用：ticker 一直在按帧重绘，不需要额外通知 */
    public void markBackdropChanged() { }
    public void pokeLens() { }

    private void kick() {
        animating = true;
        if (overlay != null) overlay.invalidate();
        if (backdrop != null) backdrop.invalidate();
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
        float tabW = Math.max(1f, getWidth() / (float) n);
        switch (act) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX();
                downY = e.getY();
                dragging = false;
                panelVel = 0f;
                pressTarget = 1f;
                pendingRelease = false;
                kick();
                Haptics.touch(this, Fx.Haptic.TICK);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (!dragging) {
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                        dragging = true;
                        lastX = e.getX();
                    } else {
                        return true;
                    }
                }
                /* 参考 onDrag：target 连续跟随手指（不吸附），value 弹簧追 target */
                float d = e.getX() - lastX;
                lastX = e.getX();
                target = clampIdx(target + d / tabW);
                dragTotal += d;
                kick();
                return true;
            }
            case MotionEvent.ACTION_UP: {
                int idx;
                if (dragging) {
                    dragging = false;
                    idx = Math.round(clampIdx(target));
                } else {
                    idx = (int) Math.max(0, Math.min(n - 1, e.getX() / tabW));
                }
                target = idx;
                pressTarget = 0f;
                pendingRelease = false;
                kick();
                Haptics.touch(this, idx != host.current() ? Fx.Haptic.CLICK : Fx.Haptic.TICK);
                if (idx != host.current()) host.onSelect(idx);
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                pressTarget = 0f;
                pendingRelease = false;
                dragging = false;
                kick();
                return true;
        }
        return super.onTouchEvent(e);
    }

    /* ---------- 动画推进 ---------- */

    private void stepAnim(float dt) {
        int steps = Math.max(1, (int) Math.ceil(dt / MAX_SUB));
        float hs = dt / steps;
        for (int i = 0; i < steps; i++) integrate(hs);

        float st = pressTarget > 0.5f ? PRESSED_SCALE : 1f;
        boolean moving = Math.abs(target - value) > 0.001f || Math.abs(vel) > 0.02f
                || Math.abs(pressTarget - press) > 0.002f || Math.abs(pressVel) > 0.02f
                || Math.abs(st - scaleX) > 0.002f || Math.abs(scaleVX) > 0.02f
                || Math.abs(st - scaleY) > 0.002f || Math.abs(scaleVY) > 0.02f
                || Math.abs(vel - velS) > 0.01f || Math.abs(velSV) > 0.05f
                || Math.abs(dragTotal) > 0.5f || Math.abs(panelVel) > 0.5f;
        animating = moving;
    }

    private static float damp(float z, float k) { return 2f * z * (float) Math.sqrt(k); }

    private void integrate(float hs) {
        /* 位置：ζ=1 k=1000 */
        float c = damp(Z_VALUE, K_VALUE);
        vel += ((target - value) * K_VALUE - vel * c) * hs;
        value = clampIdx(value + vel * hs);

        /* 按压进度：ζ=1 k=1000 */
        c = damp(Z_PRESS, K_PRESS);
        pressVel += ((pressTarget - press) * K_PRESS - pressVel * c) * hs;
        press += pressVel * hs;
        if (press < 0f) { press = 0f; if (pressVel < 0f) pressVel = 0f; }
        if (press > 1f) { press = 1f; if (pressVel > 0f) pressVel = 0f; }

        /* 双轴缩放：ζ=0.6 / 0.7，k=250 */
        float st = pressTarget > 0.5f ? PRESSED_SCALE : 1f;
        c = damp(Z_SX, K_SX);
        scaleVX += ((st - scaleX) * K_SX - scaleVX * c) * hs;
        scaleX += scaleVX * hs;
        c = damp(Z_SY, K_SY);
        scaleVY += ((st - scaleY) * K_SY - scaleVY * c) * hs;
        scaleY += scaleVY * hs;

        /* 展示速度：ζ=0.5 k=300，跟随 value 的真实速度 */
        c = damp(Z_VEL, K_VEL);
        velSV += ((vel - velS) * K_VEL - velSV * c) * hs;
        velS += velSV * hs;

        /* 整条跟手位移：松手后 spring(0.5, 300) 回 0 */
        if (!dragging) {
            c = damp(Z_PANEL, K_PANEL);
            panelVel += ((0f - dragTotal) * K_PANEL - panelVel * c) * hs;
            dragTotal += panelVel * hs;
        }

        /* 程序切页：value 接近目标（阈值 2.5% 量程）后开始回落 */
        if (pendingRelease) {
            int n = host == null ? 1 : host.tabCount();
            float thr = 0.025f * Math.max(1f, n - 1);
            if (Math.abs(target - value) < thr && Math.abs(vel) < 0.5f) {
                pressTarget = 0f;
                pendingRelease = false;
            }
        }
    }

    /** 参考 panelOffset：4dp × sign × EaseOut(|drag|/width)，拖动时整条轻微跟手 */
    private float panelShift() {
        float w = Math.max(1f, getWidth());
        float f = clamp(dragTotal / w, -1f, 1f);
        float a = Math.abs(f);
        float e = 1f - (1f - a) * (1f - a) * (1f - a);
        return Theme.dp(getContext(), 4f) * (f < 0 ? -e : e);
    }

    /* ---------- 折射采样 ---------- */

    /**
     * 折射采样（画布原点须为底栏左上角，box 为底栏坐标系下的形状矩形）：
     *   中央段以中心为基点放大 s；左右各 e 宽的边缘带把内容压扁折叠进玻璃。
     *   三段在接缝处的源坐标连续、中心严格对位，不引入任何整体平移。
     */
    private void sampleRefracted(Canvas cv, RectF box, float e, float s) {
        float w = box.width(), hgt = box.height();
        float L = box.left, R = box.right, T = box.top, B = box.bottom;
        float cx = box.centerX(), cy = box.centerY();
        if (e < 0.5f || w <= e * 2f + 1f) {
            cv.save();
            cv.clipRect(L, T, R, B);
            cv.translate(cx, cy); cv.scale(s, s); cv.translate(-cx, -cy);
            drawBackdropSafe(cv);
            cv.restore();
            return;
        }
        float half = w * 0.5f;
        float xL = L + half + (e - half) * s;      // 中央段左接缝处的源 x
        float xR = cx + (half - e) * s;            // 中央段右接缝处的源 x
        float kL = (xL - L) / e;                   // 左带水平压缩比
        float kR = (R - xR) / e;                   // 右带水平压缩比

        cv.save();
        cv.clipRect(L, T, L + e, B);
        cv.translate(L, cy); cv.scale(kL, s); cv.translate(-L, -cy);
        drawBackdropSafe(cv);
        cv.restore();

        cv.save();
        cv.clipRect(L + e, T, R - e, B);
        cv.translate(cx, cy); cv.scale(s, s); cv.translate(-cx, -cy);
        drawBackdropSafe(cv);
        cv.restore();

        cv.save();
        cv.clipRect(R - e, T, R, B);
        cv.translate(xR - kR * (R - e), cy); cv.scale(kR, s); cv.translate(0, -cy);
        drawBackdropSafe(cv);
        cv.restore();
    }

    private void drawBackdropSafe(Canvas c) {
        try { host.drawBackdrop(c); } catch (Throwable ignored) { }
    }

    /* ---------- 背景层：采样页背 + 提饱和 + 模糊 + 折射 ---------- */

    private final class Backdrop extends View {
        Backdrop(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), hgt = getHeight();
            if (w <= 0 || hgt <= 0 || host == null) return;
            cv.save();
            cv.translate(panelShift(), 0);

            clipPath.reset();
            clipPath.addRoundRect(new RectF(0, 0, w, hgt), hgt / 2f, hgt / 2f, Path.Direction.CW);
            cv.clipPath(clipPath);

            /* 参考 layerBlock：按压时外条整体轻微放大 lerp(1, 1+16dp/width, progress) */
            float grow = 1f + (Theme.dp(getContext(), 16f) / Math.max(1f, w)) * press;
            cv.save();
            cv.translate(w * 0.5f, hgt * 0.5f);
            cv.scale(grow, grow);
            cv.translate(-w * 0.5f, -hgt * 0.5f);
            box.set(0, 0, w, hgt);
            sampleRefracted(cv, box, Theme.dp(getContext(), LENS_EDGE_DP), LENS_SCALE);
            cv.restore();

            /* 表面色：#FAFAFA @40% */
            p.reset();
            p.setAntiAlias(true);
            p.setColor(Theme.alpha(CONTAINER, CONTAINER_A));
            cv.drawRect(0, 0, w, hgt, p);

            /* 上亮下暗的体积高光 */
            p.setShader(new LinearGradient(0, 0, 0, hgt,
                    new int[]{Theme.alpha(0xFFFFFF, 0.14f), Theme.alpha(0xFFFFFF, 0f),
                            Theme.alpha(0x2B3F7A, 0.06f)},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, hgt, p);
            p.setShader(null);

            /* 随倾角滑动的流光 */
            if (FxSettings.light) {
                float tx = GlassEnv.get().tiltX();
                float bandX = w * (0.3f + tx * 0.5f);
                float bandW = w * 0.12f;
                p.setShader(new LinearGradient(bandX - bandW, 0, bandX + bandW, hgt * 0.4f,
                        new int[]{Theme.alpha(0xFFFFFF, 0f), Theme.alpha(0xFFFFFF, 0.12f),
                                Theme.alpha(0xFFFFFF, 0f)},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                cv.drawRect(0, 0, w, hgt, p);
                p.setShader(null);
            }
            cv.restore();
        }
    }

    /* ---------- 上层：选中胶囊 + 图标文字 ---------- */

    private final class Overlay extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        Overlay(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), hgt = getHeight();
            if (w <= 0 || hgt <= 0 || host == null) return;

            int n = host.tabCount();
            float tabW = w / (float) n;
            int pad = Theme.dp(getContext(), PAD);
            float innerH = Theme.dp(getContext(), INNER_H);
            ensureIcons(n);

            cv.save();
            cv.translate(panelShift(), 0);

            /* 速度挤压（参考：velocity/10，横向 ±0.2、纵向 ±0.2 裁剪） */
            float vv = velS / 10f;
            float effSX = scaleX / (1f - clamp(vv * 0.75f, -0.2f, 0.2f));
            float effSY = scaleY * (1f - clamp(vv * 0.25f, -0.2f, 0.2f));

            /* 胶囊几何：56dp 高、1/n 宽，形状本身随 scaleX/scaleY 缩放（参考 layerBlock） */
            float pw = (tabW - pad * 2f) * effSX;
            float ph = innerH * effSY;
            float cx = value * tabW + tabW * 0.5f;
            float cy = hgt * 0.5f;
            pill.set(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f);
            float r = Math.min(pw, ph) * 0.5f;

            /* 胶囊投影：黑 10%，半径 24dp，下移 radius/6（alpha=press） */
            if (press > 0.01f) {
                fill.reset();
                fill.setAntiAlias(true);
                fill.setColor(Theme.alpha(0xFF000000, 0.10f * press));
                fill.setMaskFilter(new android.graphics.BlurMaskFilter(
                        Theme.dp(getContext(), 24f), android.graphics.BlurMaskFilter.Blur.NORMAL));
                RectF sh = new RectF(pill);
                sh.offset(0, Theme.dp(getContext(), 4f));
                cv.drawRoundRect(sh, r, r, fill);
                fill.setMaskFilter(null);
            }

            clipPath.reset();
            clipPath.addRoundRect(pill, r, r, Path.Direction.CW);

            /* 胶囊外：普通色标签内容（胶囊区域随后会被不透明重绘覆盖，无重影） */
            drawTabs(cv, n, tabW, hgt, false, 1f);

            /* 胶囊内：折射采样页背 → 强调色标签内容（被玻璃放大）→ 表面 → 内阴影 → 高光 */
            cv.save();
            cv.clipPath(clipPath);

            cv.save();
            sampleRefracted(cv, pill, Theme.dp(getContext(), CAP_EDGE_DP) * press,
                    1f + CAP_SCALE * press);
            cv.restore();

            cv.save();
            cv.translate(cx, cy);
            cv.scale(1f + CAP_SCALE * press, 1f + CAP_SCALE * press);
            cv.translate(-cx, -cy);
            drawTabs(cv, n, tabW, hgt, true, 1f + 0.2f * press);
            cv.restore();

            /* 表面：黑 10%×(1-press) + 黑 3%×press（浅色主题） */
            fill.reset();
            fill.setAntiAlias(true);
            fill.setColor(Theme.alpha(0xFF000000, 0.10f * (1f - press) + 0.03f * press));
            cv.drawRoundRect(pill, r, r, fill);

            /* 内阴影：半径 8dp×press，alpha=press */
            if (press > 0.02f) {
                fill.setShader(new LinearGradient(0, pill.top, 0, pill.bottom,
                        new int[]{Theme.alpha(0xFFFFFF, 0.18f * press), Theme.alpha(0xFFFFFF, 0f),
                                Theme.alpha(0xFF000000, 0.15f * press)},
                        new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
                cv.drawRoundRect(pill, r, r, fill);
                fill.setShader(null);

                /* 高光（Highlight.Default，alpha=press） */
                fill.setColor(Theme.alpha(0xFFFFFF, 0.16f * press));
                cv.drawRoundRect(pill, r, r, fill);
            }
            cv.restore();

            /* 胶囊描边：细白菲涅尔 */
            p.reset();
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, Theme.dp(getContext(), 1f)));
            p.setColor(Theme.alpha(0xFFFFFF, 0.55f));
            cv.drawRoundRect(pill, r, r, p);
            p.setStyle(Paint.Style.FILL);

            cv.restore();
        }
    }

    /** 标签内容：accent=true 是胶囊里那层（参考 tabsBackdrop，全强调色）；false 是外层普通色 */
    private void drawTabs(Canvas cv, int n, float tabW, float hgt, boolean accent, float contentScale) {
        Context ctx = getContext();
        float iconSize = Theme.dp(ctx, 22f) * contentScale;
        float textSize = Theme.sp(ctx, 10f) * contentScale;
        float gap = Theme.dp(ctx, 2f);
        float blockH = iconSize + gap + textSize;
        float top = hgt * 0.5f - blockH * 0.5f;
        int color = accent ? ACCENT : Theme.FG3;
        for (int i = 0; i < n; i++) {
            float tx = i * tabW + tabW * 0.5f;
            Drawable d = icons != null && i < icons.length ? icons[i] : null;
            if (d != null) {
                d.setBounds(Math.round(tx - iconSize * 0.5f), Math.round(top),
                        Math.round(tx + iconSize * 0.5f), Math.round(top + iconSize));
                d.setColorFilter(accent ? cfAccent : cfFg3);
                d.draw(cv);
            }
            p.reset();
            p.setAntiAlias(true);
            p.setColor(color);
            p.setTextSize(textSize);
            p.setTypeface(accent ? Theme.bold() : Theme.medium());
            String s = host.label(i);
            if (s == null) continue;
            float tw = p.measureText(s);
            cv.drawText(s, tx - tw * 0.5f, top + iconSize + gap + textSize * 0.88f, p);
        }
    }

    private void ensureIcons(int n) {
        if (icons != null && icons.length == n) return;
        icons = new Drawable[n];
        for (int i = 0; i < n; i++) {
            try {
                Drawable d = host.icon(i);
                if (d != null) { d = d.mutate(); d.clearColorFilter(); }
                icons[i] = d;
            } catch (Throwable ignored) { icons[i] = null; }
        }
        cfFg3 = new PorterDuffColorFilter(Theme.FG3, PorterDuff.Mode.SRC_IN);
        cfAccent = new PorterDuffColorFilter(ACCENT, PorterDuff.Mode.SRC_IN);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
