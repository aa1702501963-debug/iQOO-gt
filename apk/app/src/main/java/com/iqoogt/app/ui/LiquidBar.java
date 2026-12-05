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
 * 三层结构：
 *   1. 外条 64dp / 内胶囊 56dp / 4dp 内边距，Capsule 全圆角，表面 #FAFAFA @40%；
 *   2. 外条背景采样页背：vibrancy（饱和 ×1.5）→ blur 8dp → 镜头折射；
 *   3. 选中胶囊单独一层（同样 blur + 提饱和，所以不会「透过玻璃直接看到清晰内容」），
 *      内部是同一套镜头折射，再叠 #FAFAFA @40% 雾面 + 黑 10% 表面色 + 内阴影 + 高光；
 *      按压缩放 78/56，速度快时横向拉 / 纵向压。
 *
 * 镜头折射（替换原先的「三段平移」，这次是真正的放大镜）：
 *   把形状切成「镜面（内缩一圈）」与「镜环（外圈到内缩边）」两块：
 *     · 镜面按 face 缩放（<1 = 放大），所以玻璃里看到的是被放大的内容；
 *     · 镜环按 rim 缩放（>1 = 强压缩），把形状外围的内容压进这一圈，
 *       形成放大镜外圈的环状折射带；
 *   两块都以形状中心为基点，边缘直接采到形状之外的内容，
 *   所以外圈折射线不会在底栏边界处被硬切，整圈都是闭合的。
 *
 * 工程是纯 Java View（无 Compose / AGSL 依赖）：
 *   折射用两次裁切 + 两次缩放采样在 GPU 上完成，不拍位图、不在 CPU 逐像素算；
 *   模糊与提饱和走 API 31+ RenderEffect，老机型自动退化为仅画布折射。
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
    private static final int CONTAINER = 0xFFFAFAFA;
    private static final float CONTAINER_A = 0.40f;
    private static final int ACCENT = 0xFF0088FF;
    private static final float PRESSED_SCALE = 78f / 56f;

    /* 外条镜头：边缘环带宽 / 镜面放大 / 镜环压缩（静止 → 按压） */
    private static final float LENS_EDGE_DP = 14f;
    private static final float LENS_FACE_REST = 0.950f, LENS_FACE_PRESS = 0.920f;
    private static final float LENS_RIM_REST = 1.30f, LENS_RIM_PRESS = 1.52f;

    /* 胶囊镜头：边缘环带宽 / 镜面放大 / 镜环压缩（静止 → 按压） */
    private static final float CAP_EDGE_DP = 8f;
    private static final float CAP_FACE_REST = 0.80f, CAP_FACE_PRESS = 0.72f;
    private static final float CAP_RIM_REST = 1.55f, CAP_RIM_PRESS = 1.85f;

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
    private final Handler h = new Handler(Looper.getMainLooper());

    private Backdrop backdrop;
    private PillGlass pillGlass;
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
                syncLayers();
                if (isShown()) h.postDelayed(this, 16);
            } else {
                /* 静止：只跟着 GlassBg 的光团（约 11fps）刷新玻璃，省电 */
                syncLayers();
                if (isShown()) h.postDelayed(this, 110);
            }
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
        pillGlass = new PillGlass(c);
        overlay = new Overlay(c);
        addView(backdrop, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(pillGlass, new LayoutParams(1, 1));
        addView(overlay, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        final float radius = Theme.dp(c, OUTER_H) / 2f;
        backdrop.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        backdrop.setClipToOutline(true);

        pillGlass.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(),
                        Math.min(v.getWidth(), v.getHeight()) / 2f);
            }
        });
        pillGlass.setClipToOutline(true);

        if (Build.VERSION.SDK_INT >= 31) {
            try {
                /* 外条：提饱和 → 模糊 */
                float r = Theme.dp(c, BLUR_DP);
                RenderEffect blur = RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP);
                backdrop.setRenderEffect(RenderEffect.createColorFilterEffect(
                        new ColorMatrixColorFilter(vibrancyMatrix(1.5f)), blur));

                /* 胶囊：同一套雾面，另建一层，避免「透过玻璃看到清晰页面」 */
                pillGlass.setRenderEffect(RenderEffect.createColorFilterEffect(
                        new ColorMatrixColorFilter(vibrancyMatrix(1.6f)), blur));
                gpuBlur = true;
            } catch (Throwable ignored) { gpuBlur = false; }
        }
        tier = gpuBlur ? "GPU 实时模糊 8dp + 提饱和 + 镜面折射" : "GPU 镜面折射（系统不支持实时模糊）";
    }

    /** vibrancy：饱和度 (v-1)×100%（与参考 ColorFilter.vibrancy 同一套 ColorMatrix） */
    private static ColorMatrix vibrancyMatrix(float s) {
        float inv = 1f - s;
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

    @Override protected void onSizeChanged(int w, int hh, int ow, int oh) {
        super.onSizeChanged(w, hh, ow, oh);
        layoutPill();
        syncLayers();
    }

    /** 胶囊层尺寸 = 单格宽 - 2×4dp 内边距，高 56dp */
    private void layoutPill() {
        if (getWidth() <= 0 || pillGlass == null) return;
        int n = host == null ? 5 : Math.max(1, host.tabCount());
        int pw = Math.round(getWidth() / (float) n - Theme.dp(getContext(), PAD) * 2f);
        int ph = Theme.dp(getContext(), INNER_H);
        if (pw < 1) pw = 1;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) pillGlass.getLayoutParams();
        if (lp.width != pw || lp.height != ph) {
            lp.width = pw;
            lp.height = ph;
            lp.gravity = android.view.Gravity.TOP | android.view.Gravity.LEFT;
            pillGlass.setLayoutParams(lp);
        }
    }

    public void setHost(Host hst) {
        host = hst;
        icons = null;
        value = target = hst == null ? 0 : clampIdx(hst.current());
        vel = velS = velSV = 0;
        layoutPill();
        syncLayers();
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
            syncLayers();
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
        /* 静止时 ticker 跑在 110ms 档，动起来要立刻切回 60fps */
        h.removeCallbacks(ticker);
        lastT = 0;
        h.post(ticker);
        syncLayers();
    }

    private float clampIdx(float v) {
        int n = host == null ? 1 : host.tabCount();
        return v < 0 ? 0 : (v > n - 1 ? n - 1 : v);
    }

    /* 速度挤压：参考 layerBlock，velocity/10，两轴各 ±0.2 裁剪 */
    private float effScaleX() {
        float vv = velS / 10f;
        return scaleX / (1f - clamp(vv * 0.75f, -0.2f, 0.2f));
    }

    private float effScaleY() {
        float vv = velS / 10f;
        return scaleY * (1f - clamp(vv * 0.25f, -0.2f, 0.2f));
    }

    /** 把动画状态同步到各层：整条跟手位移、胶囊位置与缩放 */
    private void syncLayers() {
        if (backdrop == null) return;
        float ps = panelShift();
        /* 参考 panelOffset：整条 Row 一起平移，玻璃和它采样的内容同步移动 */
        setTranslationX(ps);

        if (pillGlass != null && getWidth() > 0 && host != null) {
            int n = Math.max(1, host.tabCount());
            float tabW = getWidth() / (float) n;
            pillGlass.setTranslationX(value * tabW + Theme.dp(getContext(), PAD));
            pillGlass.setTranslationY(Theme.dp(getContext(), (OUTER_H - INNER_H) * 0.5f));
            pillGlass.setScaleX(effScaleX());
            pillGlass.setScaleY(effScaleY());
            pillGlass.invalidate();
        }
        backdrop.invalidate();
        overlay.invalidate();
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

    /* ---------- 镜头折射：镜面 + 镜环 ---------- */

    private final Path pOuter = new Path(), pInner = new Path(), pRing = new Path();
    private final RectF tmp = new RectF();

    private static void scaleAbout(Canvas cv, float cx, float cy, float s) {
        cv.translate(cx, cy);
        cv.scale(s, s);
        cv.translate(-cx, -cy);
    }

    /**
     * 放大镜折射。
     * 镜面（内缩 edge 的形状）按 face 缩放 —— face&lt;1 即放大，玻璃里看到的内容被放大；
     * 镜环（形状外圈）按 rim 缩放 —— rim&gt;1 即强压缩，把形状外围内容压进这一圈，
     * 形成放大镜边缘的环状折射带；两段都以形状中心为基点，边缘直接采到形状之外。
     */
    private void drawLens(Canvas cv, float l, float t, float r, float b,
                          float edge, float face, float rim) {
        float hh = b - t;
        if (hh <= 2f) return;
        float rad = hh * 0.5f;
        float maxEdge = hh * 0.5f - 1f;
        if (edge > maxEdge) edge = maxEdge;
        if (edge < 0.5f) edge = 0.5f;
        float cx = (l + r) * 0.5f, cy = (t + b) * 0.5f;

        tmp.set(l + edge, t + edge, r - edge, b - edge);
        if (tmp.width() < 3f || tmp.height() < 3f) {
            cv.save();
            scaleAbout(cv, cx, cy, face);
            drawBackdropSafe(cv);
            cv.restore();
            return;
        }

        float ri = Math.max(0f, rad - edge);
        pInner.reset();
        pInner.addRoundRect(tmp, ri, ri, Path.Direction.CW);
        pOuter.reset();
        pOuter.addRoundRect(new RectF(l, t, r, b), rad, rad, Path.Direction.CW);

        /* 镜面：放大 */
        cv.save();
        cv.clipPath(pInner);
        scaleAbout(cv, cx, cy, face);
        drawBackdropSafe(cv);
        cv.restore();

        /* 镜环：把外围内容压进边缘一圈 */
        pRing.reset();
        pRing.set(pOuter);
        boolean ok = pRing.op(pInner, Path.Op.DIFFERENCE);
        if (ok) {
            cv.save();
            cv.clipPath(pRing);
            scaleAbout(cv, cx, cy, rim);
            drawBackdropSafe(cv);
            cv.restore();
        }
    }

    private void drawBackdropSafe(Canvas c) {
        try { host.drawBackdrop(c); } catch (Throwable ignored) { }
    }

    /** 玻璃雾面：让玻璃不那么通透 */
    private void veil(Canvas cv, float l, float t, float r, float b, float a) {
        p.reset();
        p.setAntiAlias(true);
        p.setColor(Theme.alpha(CONTAINER, a));
        cv.drawRect(l, t, r, b, p);
    }

    /* ---------- 背景层：外条玻璃 ---------- */

    private final class Backdrop extends View {
        Backdrop(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), hgt = getHeight();
            if (w <= 0 || hgt <= 0 || host == null) return;

            clipPath.reset();
            clipPath.addRoundRect(new RectF(0, 0, w, hgt), hgt / 2f, hgt / 2f, Path.Direction.CW);
            cv.save();
            cv.clipPath(clipPath);

            /* 参考 layerBlock：按压时外条整体轻微放大 lerp(1, 1+16dp/width, progress) */
            float grow = 1f + (Theme.dp(getContext(), 16f) / Math.max(1f, w)) * press;
            cv.save();
            cv.translate(w * 0.5f, hgt * 0.5f);
            cv.scale(grow, grow);
            cv.translate(-w * 0.5f, -hgt * 0.5f);
            drawLens(cv, 0, 0, w, hgt, Theme.dp(getContext(), LENS_EDGE_DP),
                    lerp(LENS_FACE_REST, LENS_FACE_PRESS, press),
                    lerp(LENS_RIM_REST, LENS_RIM_PRESS, press));
            cv.restore();

            /* 表面色：#FAFAFA @40% */
            veil(cv, 0, 0, w, hgt, CONTAINER_A);

            /* 上亮下暗的体积高光 */
            p.reset();
            p.setAntiAlias(true);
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

    /* ---------- 胶囊层：同样带模糊，内部是同一套镜头 ---------- */

    private final class PillGlass extends View {
        PillGlass(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), hgt = getHeight();
            if (w <= 0 || hgt <= 0 || host == null) return;

            /* 换到「底栏坐标」：镜头要采样胶囊正下方的页面内容 */
            float ox = getLeft() + getTranslationX();
            float oy = getTop() + getTranslationY();
            cv.save();
            cv.translate(-ox, -oy);

            drawLens(cv, ox, oy, ox + w, oy + hgt, Theme.dp(getContext(), CAP_EDGE_DP),
                    lerp(CAP_FACE_REST, CAP_FACE_PRESS, press),
                    lerp(CAP_RIM_REST, CAP_RIM_PRESS, press));

            /* 雾面：胶囊里不再是清晰的原始页面。老系统没有实时模糊，就把雾面加厚顶上 */
            veil(cv, ox, oy, ox + w, oy + hgt, gpuBlur ? CONTAINER_A : 0.72f);
            cv.restore();
        }
    }

    /* ---------- 上层：选中胶囊表面 + 图标文字 ---------- */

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

            float effSX = effScaleX(), effSY = effScaleY();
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
                sh.offset(0, Theme.dp(getContext(), 24f) / 6f);
                cv.drawRoundRect(sh, r, r, fill);
                fill.setMaskFilter(null);
            }

            clipPath.reset();
            clipPath.addRoundRect(pill, r, r, Path.Direction.CW);

            /* 胶囊外：普通色标签内容（胶囊区域随后会被不透明重绘覆盖，无重影） */
            drawTabs(cv, n, tabW, hgt, false, 1f);

            /* 胶囊内：强调色标签内容（被玻璃放大）→ 表面 → 内阴影 → 高光 */
            cv.save();
            cv.clipPath(clipPath);

            cv.save();
            scaleAbout(cv, cx, cy, 1f + 0.05f * press);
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

            /* 镜环高光：沿胶囊内缘一圈细亮线，是「放大镜边缘」最直接的观感线索 */
            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(Theme.dp(getContext(), 1.6f));
            fill.setShader(new LinearGradient(0, pill.top, 0, pill.bottom,
                    new int[]{Theme.alpha(0xFFFFFF, 0.62f), Theme.alpha(0xFFFFFF, 0.12f),
                            Theme.alpha(0xFFFFFF, 0.42f)},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            RectF ring = new RectF(pill);
            ring.inset(Theme.dp(getContext(), 1.2f), Theme.dp(getContext(), 1.2f));
            cv.drawRoundRect(ring, r - Theme.dp(getContext(), 1.2f),
                    r - Theme.dp(getContext(), 1.2f), fill);
            fill.setShader(null);
            fill.setStyle(Paint.Style.FILL);
            cv.restore();

            /* 胶囊描边：细白菲涅尔 */
            p.reset();
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, Theme.dp(getContext(), 1f)));
            p.setColor(Theme.alpha(0xFFFFFF, 0.55f));
            cv.drawRoundRect(pill, r, r, p);
            p.setStyle(Paint.Style.FILL);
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

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * clamp(t, 0f, 1f);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
