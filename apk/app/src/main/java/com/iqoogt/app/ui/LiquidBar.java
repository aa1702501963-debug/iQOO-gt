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
 *      表面 黑 10%（按压再叠黑 3%）；按压缩放 78/56，速度快时横向拉/纵向压。
 *
 * 工程是纯 Java View（无 Compose / AGSL 依赖）：
 *   折射用画布微凸 + 边缘折叠在 GPU 上完成，不拍位图、不在 CPU 逐像素算；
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
    private static final float LENS_OUT = 24f;      // 外条折射高度/量
    private static final float LENS_CAP_H = 10f;   // 胶囊折射高度 ×progress
    private static final float LENS_CAP_A = 14f;    // 胶囊折射量 ×progress
    private static final int CONTAINER = 0xFFFAFAFA;
    private static final float CONTAINER_A = 0.40f;
    private static final int ACCENT = 0xFF0088FF;
    private static final float PRESSED_SCALE = 78f / 56f;

    /** 当前渲染档位（给设置页显示用） */
    private static String tier = "—";

    public static String tier() { return tier; }

    private Host host;
    private final int slop;

    /* 动画状态（index 为单位，0..n-1） */
    private float value = 0f, vel = 0f, target = 0f;
    private float press = 0f, pressTarget = 0f, pressVel = 0f;
    private float scaleX = 1f, scaleY = 1f, scaleVX = 0f, scaleVY = 0f;
    private boolean dragging = false;
    private float downX, downY, lastX;
    private long lastT = 0;
    private boolean animating = false;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF pill = new RectF();
    private final Path clipPath = new Path();
    private final Handler h = new Handler(Looper.getMainLooper());

    private Backdrop backdrop;
    private Overlay overlay;
    private boolean gpuBlur = false;

    private final Runnable keepAlive = new Runnable() {
        @Override public void run() {
            if (backdrop != null) backdrop.invalidate();
            if (isShown()) h.postDelayed(this, 16);
        }
    };

    public LiquidBar(Context c) {
        super(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        setClickable(true);
        setWillNotDraw(false);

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
        h.post(keepAlive);
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        h.removeCallbacks(keepAlive);
    }

    public void setHost(Host hst) {
        host = hst;
        value = target = hst == null ? 0 : Math.max(0, hst.current());
        vel = 0;
        invalidate();
    }

    public void setCurrent(int i, boolean animate) {
        if (host == null) return;
        target = clampIdx(i);
        if (!animate) { value = target; vel = 0; overlay.invalidate(); }
    }

    /** 兼容旧调用：GPU 实时档不需要通知 */
    public void markBackdropChanged() { }
    public void pokeLens() { }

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
                dragging = false;
                pressTarget = 1f;
                Haptics.touch(this, Fx.Haptic.TICK);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (!dragging) {
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.2f) dragging = true;
                    else return true;
                }
                lastX = e.getX();
                target = clampIdx(e.getX() / tabW);
                return true;
            }
            case MotionEvent.ACTION_UP: {
                pressTarget = 0f;
                if (dragging) {
                    dragging = false;
                    int idx = Math.round(target);
                    target = clampIdx(idx);
                    Haptics.touch(this, idx != host.current() ? Fx.Haptic.HEAVY : Fx.Haptic.CLICK);
                    if (idx != host.current()) host.onSelect(idx);
                } else {
                    int idx = (int) Math.max(0, Math.min(n - 1, e.getX() / tabW));
                    target = idx;
                    Haptics.touch(this, idx != host.current() ? Fx.Haptic.CLICK : Fx.Haptic.TICK);
                    if (idx != host.current()) host.onSelect(idx);
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                pressTarget = 0f;
                dragging = false;
                return true;
        }
        return super.onTouchEvent(e);
    }

    /** 弹簧积分：位置 / 按压进度 / 双轴缩放 */
    private void stepAnim(float dt) {
        // 位置弹簧（参考 value spring：刚度 1000，轻阻尼，允许轻微过冲）
        float k = 1000f, c = 1.4f;
        float ax = (target - value) * k - vel * c;
        vel += ax * dt;
        value += vel * dt;

        // 按压进度弹簧
        float pk = 1000f, pc = 1.2f;
        float pax = (pressTarget - press) * pk - pressVel * pc;
        pressVel += pax * dt;
        press += pressVel * dt;
        if (press < 0f) press = 0f;
        if (press > 1f) press = 1f;

        // 缩放弹簧：scaleX 刚度 250/阻尼 0.6，scaleY 刚度 250/阻尼 0.7
        float sxTarget = pressTarget > 0.5f ? PRESSED_SCALE : 1f;
        float sax = (sxTarget - scaleX) * 250f - scaleVX * 22f;
        scaleVX += sax * dt;
        scaleX += scaleVX * dt;
        float say = (sxTarget - scaleY) * 250f - scaleVY * 26f;
        scaleVY += say * dt;
        scaleY += scaleVY * dt;

        boolean moving = Math.abs(target - value) > 0.002f || Math.abs(vel) > 0.01f
                || Math.abs(pressTarget - press) > 0.002f || Math.abs(scaleX - sxTarget) > 0.002f;
        animating = moving;
    }

    /* ---------- 背景层：采样页背 + 提饱和 + 模糊 + 折射 ---------- */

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

            /* 采样页背内容：整体微凸（lens 24dp 的画布近似） */
            cv.save();
            cv.translate(w * 0.5f, hgt * 0.5f);
            cv.scale(1.05f, 1.05f);
            cv.translate(-w * 0.5f, -hgt * 0.5f);
            cv.translate(0, hgt * 0.55f);
            drawBackdropSafe(cv);
            cv.restore();

            /* 左右边缘：内容被压扁折叠进玻璃 */
            float edge = Theme.dp(getContext(), 16f);
            cv.save();
            cv.clipRect(0, 0, edge, hgt);
            cv.scale(0.55f, 1f);
            cv.translate(0, hgt * 0.55f);
            drawBackdropSafe(cv);
            cv.restore();
            cv.save();
            cv.clipRect(w - edge, 0, w, hgt);
            cv.translate(w, 0);
            cv.scale(0.55f, 1f);
            cv.translate(-w, hgt * 0.55f);
            drawBackdropSafe(cv);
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

    private void drawBackdropSafe(Canvas c) {
        try { host.drawBackdrop(c); } catch (Throwable ignored) { }
    }

    /* ---------- 上层：选中胶囊 + 图标文字 ---------- */

    private final class Overlay extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        Overlay(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), hgt = getHeight();
            if (w <= 0 || hgt <= 0 || host == null) return;

            long now = System.nanoTime();
            if (lastT == 0) lastT = now;
            float dt = Math.min(0.033f, (now - lastT) / 1e9f);
            lastT = now;
            stepAnim(dt);

            int n = host.tabCount();
            float tabW = w / (float) n;
            int pad = Theme.dp(getContext(), PAD);
            int innerH = Theme.dp(getContext(), INNER_H);

            /* 胶囊几何：56dp 高，1/n 宽，垂直居中 */
            float pw = tabW - pad * 2f;
            float cx = value * tabW + tabW * 0.5f;
            float cy = hgt * 0.5f;
            float ph = innerH;

            /* 速度挤压（参考：vel/10，横向 ±0.2、纵向 ±0.2 裁剪） */
            float vv = vel / 10f;
            float cxSquash = clamp(vv * 0.75f, -0.2f, 0.2f);
            float cySquash = clamp(vv * 0.25f, -0.2f, 0.2f);
            float effSX = scaleX / (1f - cxSquash);
            float effSY = scaleY * (1f - cySquash);

            pill.set(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f);
            float r = ph * 0.5f;

            /* 胶囊投影：黑 10%，半径 24dp，下移 4dp（按压时更明显） */
            fill.reset();
            fill.setAntiAlias(true);
            float shadowA = 0.06f + 0.10f * press;
            fill.setColor(Theme.alpha(0xFF000000, shadowA));
            fill.setMaskFilter(new android.graphics.BlurMaskFilter(
                    Theme.dp(getContext(), 24f), android.graphics.BlurMaskFilter.Blur.NORMAL));
            RectF sh = new RectF(pill);
            sh.offset(0, Theme.dp(getContext(), 4f));
            cv.drawRoundRect(sh, r, r, fill);
            fill.setMaskFilter(null);

            /* 胶囊折射层：采样页背，微凸 lens(10×14)，裁进胶囊 */
            cv.save();
            clipPath.reset();
            clipPath.addRoundRect(pill, r, r, Path.Direction.CW);
            cv.clipPath(clipPath);
            cv.translate(cx, cy);
            cv.scale(effSX, effSY);
            cv.translate(-cx, -cy);
            cv.save();
            cv.translate(cx, cy);
            cv.scale(1.045f, 1.045f);
            cv.translate(-cx, -cy);
            cv.translate(0, hgt * 0.55f);
            drawBackdropSafe(cv);
            cv.restore();

            /* 胶囊表面：黑 10%×(1-press) + 黑 3%×press（浅色主题） */
            fill.setColor(Theme.alpha(0xFF000000, 0.10f * (1f - press) + 0.03f * press));
            cv.drawRoundRect(pill, r, r, fill);

            /* 内阴影：顶部内高光 + 底部内压暗，半径 8dp×press */
            float innerA = 0.15f * press;
            fill.setShader(new LinearGradient(0, pill.top, 0, pill.bottom,
                    new int[]{Theme.alpha(0xFFFFFF, 0.18f * press), Theme.alpha(0xFFFFFF, 0f),
                            Theme.alpha(0xFF000000, innerA)},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            cv.drawRoundRect(pill, r, r, fill);
            fill.setShader(null);

            /* 高光（Highlight，alpha=press） */
            if (press > 0.02f) {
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

            /* 图标与文字：选中项主色 + 随按压放大到 1.2 */
            int sel = Math.round(value);
            for (int i = 0; i < n; i++) {
                float tx = i * tabW + tabW * 0.5f;
                float near = i == sel ? 1f : 0f;
                int color = Theme.mix(Theme.FG3, ACCENT, near);
                float contentScale = 1f + 0.2f * press * near;
                float iconSize = Theme.dp(getContext(), 22f) * contentScale;
                float textSize = Theme.sp(getContext(), 10f) * contentScale;
                float gap = Theme.dp(getContext(), 2f);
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
                cv.drawText(s, tx - tw * 0.5f, top + iconSize + gap + textSize * 0.88f, p);
            }

            if (animating) postInvalidateOnAnimation();
        }
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
