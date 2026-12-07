package com.iqoogt.app.ui;

import android.content.Context;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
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
 * 液态玻璃底栏 —— 选中块是一颗真正的水珠。
 *
 * 三层结构：
 *   1. 底栏玻璃：采样页面 → 提饱和 → 模糊 6dp → 边缘轻微折射 → 16% 雾面；
 *   2. 水珠（选中块）：**不模糊**，直接对页面做凸透镜折射 —— 中间放大 1.6 倍、
 *      边缘把外围内容压进一圈环带，再叠色散 / 菲涅尔压边 / 底部焦散 / 左上高光 / 投影；
 *   3. 文字层：胶囊外普通色，胶囊内强调色。
 *
 * 折射是 AGSL（RuntimeShader，Android 13+）在 GPU 上逐像素算的，
 * 镜头映射是「胶囊形透镜」：以中轴线段为基点，缩放系数随到中轴的距离变化，
 * 中心 s=0.62（放大）、边缘 s=1.85（压缩），所以边缘一圈是闭合的折射带。
 *
 * 不支持 AGSL 的机型自动退回「镜面 + 镜环」两次缩放采样（少一圈过渡，但形状和明暗一致）。
 *
 * 每帧只画 2 次页面（原来 4 次）：底栏一次、水珠一次。
 */
public class LiquidBar extends FrameLayout {

    public interface Host {
        /**
         * @param from 正在被画的那一层（画布原点 = 它的左上角）
         */
        void drawBackdrop(Canvas c, View from);
        int tabCount();
        String label(int i);
        Drawable icon(int i);
        int current();
        void onSelect(int i);
    }

    /* ---- 规格常量（dp） ---- */
    private static final int OUTER_H = 64;
    private static final int INNER_H = 56;
    private static final int PAD = 4;
    /** 水珠镜头要采到栏外的内容：上下各留一点 */
    private static final int LENS_PAD_TOP = 30, LENS_PAD_BOTTOM = 10;
    private static final float BLUR_DP = 6f;
    private static final int ACCENT = 0xFF0088FF;
    private static final float PRESSED_SCALE = 78f / 56f;

    /* 水珠镜头：中心放大 / 边缘压缩（静止 → 按压） */
    private static final float DROP_FACE_REST = 0.62f, DROP_FACE_PRESS = 0.54f;
    private static final float DROP_RIM_REST = 1.85f, DROP_RIM_PRESS = 2.15f;
    private static final float DROP_POW = 2.4f;
    private static final float DROP_VEIL = 0.07f;
    private static final float DROP_EDGE_DARK = 0.22f;
    private static final float DROP_CAUSTIC = 0.26f;
    private static final float DROP_HI = 0.42f;
    private static final float DROP_CA = 0.012f;
    private static final float DROP_SHADOW = 0.36f;
    private static final float DROP_SHADOW_OFF_DP = 6f;
    private static final float DROP_SHADOW_R = 0.40f;
    private static final float DROP_TOPLINE = 0.30f;

    /* 底栏玻璃镜头：很轻，只在边缘有折射 */
    private static final float BAR_FACE = 0.97f, BAR_RIM = 1.16f, BAR_POW = 4f;
    private static final float BAR_VEIL = 0.16f;
    private static final float BAR_EDGE_DARK = 0.16f;
    private static final float BAR_HI = 0.10f;
    private static final float BAR_TOPLINE = 0.20f;

    /* ---- 弹簧：阻尼比 ζ + 刚度 k ---- */
    private static final float K_VALUE = 1000f, Z_VALUE = 1f;
    private static final float K_PRESS = 1000f, Z_PRESS = 1f;
    private static final float K_SX = 250f, Z_SX = 0.6f;
    private static final float K_SY = 250f, Z_SY = 0.7f;
    private static final float K_VEL = 300f, Z_VEL = 0.5f;
    private static final float K_PANEL = 300f, Z_PANEL = 0.5f;
    private static final float MAX_SUB = 0.004f;

    /** 当前渲染档位（给设置页显示用） */
    private static String tier = "—";
    public static String tier() { return tier; }

    /* ------------------------------------------------------------------
       AGSL：胶囊形凸透镜 + 水珠明暗
       形状 = 「到中轴线段的距离 ≤ R」的集合，中轴 = 胶囊两端圆心连线。
       形状外只画投影，形状内做镜头折射（预乘输出）。
       ------------------------------------------------------------------ */
    private static final String LENS_SKSL =
        "uniform shader image;\n"
      + "uniform float iL;\n"
      + "uniform float iT;\n"
      + "uniform float iR;\n"
      + "uniform float iB;\n"
      + "uniform float iFace;\n"
      + "uniform float iRim;\n"
      + "uniform float iPow;\n"
      + "uniform float iVeil;\n"
      + "uniform float iEdgeDark;\n"
      + "uniform float iCaustic;\n"
      + "uniform float iHi;\n"
      + "uniform float iCA;\n"
      + "uniform float iShadow;\n"
      + "uniform float iShadowOff;\n"
      + "uniform float iShadowR;\n"
      + "uniform float iTopLine;\n"
      + "uniform float iSweepX;\n"
      + "uniform float iSweepA;\n"
      + "\n"
      + "half4 main(float2 coord) {\n"
      + "    float R = max(1.0, (iB - iT) * 0.5);\n"
      + "    float cy = (iT + iB) * 0.5;\n"
      + "    float axL = iL + R;\n"
      + "    float axR = max(axL, iR - R);\n"
      + "    float2 q = float2(clamp(coord.x, axL, axR), cy);\n"
      + "    float2 d = coord - q;\n"
      + "    float dist = length(d);\n"
      + "    float t = dist / R;\n"
      + "\n"
      + "    if (t >= 1.0) {\n"
      + "        float2 ds = d - float2(0.0, iShadowOff);\n"
      + "        float ts = length(ds) / R;\n"
      + "        float k = clamp((ts - 1.0) / max(0.001, iShadowR), 0.0, 1.0);\n"
      + "        float a = iShadow * (1.0 - k * k * (3.0 - 2.0 * k));\n"
      + "        return half4(0.0, 0.0, 0.0, a);\n"
      + "    }\n"
      + "\n"
      + "    float kk = pow(t, iPow);\n"
      + "    float s = iFace + (iRim - iFace) * kk;\n"
      + "    float ca = iCA * t * t;\n"
      + "    half4 cR = image.eval(q + d * (s * (1.0 - ca)));\n"
      + "    half4 cG = image.eval(q + d * s);\n"
      + "    half4 cB = image.eval(q + d * (s * (1.0 + ca)));\n"
      + "    float3 col = float3(cR.r, cG.g, cB.b);\n"
      + "\n"
      + "    float edge = clamp((t - 0.80) / 0.20, 0.0, 1.0);\n"
      + "    edge = edge * edge * (3.0 - 2.0 * edge);\n"
      + "    col = col * (1.0 - iEdgeDark * edge);\n"
      + "\n"
      + "    float down = clamp(d.y / R, -1.0, 1.0);\n"
      + "    float cau = clamp((t - 0.40) / 0.55, 0.0, 1.0) * clamp((1.0 - t) / 0.06, 0.0, 1.0);\n"
      + "    col = col + float3(1.0, 1.0, 1.0) * (iCaustic * cau * max(0.0, down));\n"
      + "\n"
      + "    float hx = (coord.x - (iL + (iR - iL) * 0.32)) / (R * 1.05);\n"
      + "    float hy = (coord.y - (cy - R * 0.55)) / (R * 0.58);\n"
      + "    float spec = exp(-(hx * hx + hy * hy) * 2.4);\n"
      + "    float gx = (coord.x - (iL + (iR - iL) * 0.36)) / (R * 0.30);\n"
      + "    float gy = (coord.y - (cy - R * 0.62)) / (R * 0.18);\n"
      + "    spec = spec + 1.4 * exp(-(gx * gx + gy * gy) * 2.0);\n"
      + "    col = col + float3(1.0, 1.0, 1.0) * (iHi * spec);\n"
      + "\n"
      + "    float tl = clamp((t - 0.84) / 0.16, 0.0, 1.0) * max(0.0, -down);\n"
      + "    col = col + float3(1.0, 1.0, 1.0) * (iTopLine * tl);\n"
      + "\n"
      + "    float bot = clamp((t - 0.86) / 0.14, 0.0, 1.0) * max(0.0, down);\n"
      + "    col = col * (1.0 - 0.12 * bot);\n"
      + "\n"
      + "    float sx = (coord.x - iSweepX) / (R * 0.95);\n"
      + "    col = col + float3(1.0, 1.0, 1.0) * (iSweepA * exp(-sx * sx * 2.0));\n"
      + "\n"
      + "    col = col + (float3(1.0, 1.0, 1.0) - col) * iVeil;\n"
      + "\n"
      + "    float aa = 1.0 - clamp((t - 0.98) / 0.02, 0.0, 1.0);\n"
      + "    return half4(col.r * aa, col.g * aa, col.b * aa, aa);\n"
      + "}\n";

    /** API 33+ 的 AGSL 单独封一层，老机型不会因为类加载失败 */
    private static final class Agsl {
        static Object make(String src) { return new android.graphics.RuntimeShader(src); }
        static RenderEffect effect(Object sh) {
            return RenderEffect.createRuntimeShaderEffect(
                    (android.graphics.RuntimeShader) sh, "image");
        }
        static void f1(Object sh, String n, float a) {
            ((android.graphics.RuntimeShader) sh).setFloatUniform(n, a);
        }
        static void rect(Object sh, float l, float t, float r, float b) {
            android.graphics.RuntimeShader s = (android.graphics.RuntimeShader) sh;
            s.setFloatUniform("iL", l);
            s.setFloatUniform("iT", t);
            s.setFloatUniform("iR", r);
            s.setFloatUniform("iB", b);
        }
    }

    private Host host;
    private final int slop;

    /* 动画状态（index 为单位，0..n-1） */
    private float value = 0f, vel = 0f, target = 0f;
    private float press = 0f, pressVel = 0f, pressTarget = 0f;
    private float scaleX = 1f, scaleVX = 0f, scaleY = 1f, scaleVY = 0f;
    private float velS = 0f, velSV = 0f;
    private float dragTotal = 0f, panelVel = 0f;
    private boolean pendingRelease = false;
    private boolean dragging = false;
    private float downX, downY, lastX;
    private boolean animating = false;
    private long lastT = 0;

    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final RectF pill = new RectF();
    private final Handler h = new Handler(Looper.getMainLooper());

    private BarGlass barGlass;
    private PillLens pillLens;
    private Overlay overlay;

    private Object barShader, dropShader;
    private boolean agsl = false;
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
        setClipChildren(false);
        setClipToPadding(false);

        barGlass = new BarGlass(c);
        pillLens = new PillLens(c);
        overlay = new Overlay(c);
        addView(barGlass, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(pillLens, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(overlay, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        setupEffects(c);

        final float radius = Theme.dp(c, OUTER_H) / 2f;
        barGlass.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        /* AGSL 路径下形状由 shader 收口：这里不能裁，否则镜头采不到栏外的内容，
           边缘那一圈折射会变成空的。退化路径才用 outline 裁。 */
        barGlass.setClipToOutline(!agsl);
    }

    /** 模糊 / 提饱和 / AGSL 镜头；老机型逐级降级 */
    private void setupEffects(Context c) {
        RenderEffect blur = null;
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                float r = Theme.dp(c, BLUR_DP);
                blur = RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP);
                gpuBlur = true;
            } catch (Throwable ignored) { blur = null; gpuBlur = false; }
        }

        if (Build.VERSION.SDK_INT >= 33) {
            try {
                barShader = Agsl.make(LENS_SKSL);
                dropShader = Agsl.make(LENS_SKSL);
                RenderEffect barLens = Agsl.effect(barShader);
                RenderEffect barFx = gpuBlur
                        ? RenderEffect.createChainEffect(barLens,
                              RenderEffect.createColorFilterEffect(
                                  new ColorMatrixColorFilter(vibrancyMatrix(1.4f)), blur))
                        : barLens;
                barGlass.setRenderEffect(barFx);
                pillLens.setRenderEffect(Agsl.effect(dropShader));
                agsl = true;
            } catch (Throwable t) {
                agsl = false;
                barShader = dropShader = null;
            }
        }

        if (!agsl && gpuBlur) {
            /* 没有 AGSL：底栏至少还有实时模糊 + 提饱和 */
            try {
                barGlass.setRenderEffect(RenderEffect.createColorFilterEffect(
                        new ColorMatrixColorFilter(vibrancyMatrix(1.4f)), blur));
            } catch (Throwable ignored) { }
        }

        if (agsl) {
            tier = "AGSL 水珠镜头（放大 1.6× + 色散 + 焦散）+ 实时模糊 " + (int) BLUR_DP + "dp";
        } else if (gpuBlur) {
            tier = "实时模糊 " + (int) BLUR_DP + "dp + 镜面/镜环折射（系统不支持 AGSL）";
        } else {
            tier = "镜面/镜环折射（系统不支持实时模糊）";
        }
    }

    /** vibrancy：饱和度 (v-1)×100% */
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
        layoutLayers();
        syncLayers();
    }

    /** 水珠层要覆盖栏外一圈（镜头采样的内容在里面），所以比底栏高 */
    private void layoutLayers() {
        if (getWidth() <= 0 || pillLens == null) return;
        int top = Theme.dp(getContext(), LENS_PAD_TOP);
        int bottom = Theme.dp(getContext(), LENS_PAD_BOTTOM);
        LayoutParams lp = (LayoutParams) pillLens.getLayoutParams();
        int wantH = getHeight() + top + bottom;
        if (lp.topMargin != -top || lp.height != wantH) {
            lp.topMargin = -top;
            lp.bottomMargin = -bottom;
            lp.height = wantH;
            lp.width = LayoutParams.MATCH_PARENT;
            pillLens.setLayoutParams(lp);
        }
    }

    public void setHost(Host hst) {
        host = hst;
        icons = null;
        value = target = hst == null ? 0 : clampIdx(hst.current());
        vel = velS = velSV = 0;
        layoutLayers();
        syncLayers();
    }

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

    public void markBackdropChanged() { }
    public void pokeLens() { }

    private void kick() {
        animating = true;
        h.removeCallbacks(ticker);
        lastT = 0;
        h.post(ticker);
        syncLayers();
    }

    private float clampIdx(float v) {
        int n = host == null ? 1 : host.tabCount();
        return v < 0 ? 0 : (v > n - 1 ? n - 1 : v);
    }

    /* 速度挤压：两轴各 ±0.2 裁剪 */
    private float effScaleX() {
        float vv = velS / 10f;
        return scaleX / (1f - clamp(vv * 0.75f, -0.2f, 0.2f));
    }

    private float effScaleY() {
        float vv = velS / 10f;
        return scaleY * (1f - clamp(vv * 0.25f, -0.2f, 0.2f));
    }

    /** 流光中心：随倾角在整条上滑动 */
    private float sweepX() {
        return getWidth() * (0.3f + GlassEnv.get().tiltX() * 0.5f);
    }

    /** 水珠外接矩形（底栏坐标，已含按压缩放） */
    private RectF pillRect() {
        int n = Math.max(1, host.tabCount());
        float tabW = getWidth() / (float) n;
        int pad = Theme.dp(getContext(), PAD);
        float innerH = Theme.dp(getContext(), INNER_H);
        float pw = (tabW - pad * 2f) * effScaleX();
        float ph = innerH * effScaleY();
        float cx = value * tabW + tabW * 0.5f;
        float cy = getHeight() * 0.5f;
        pill.set(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f);
        return pill;
    }

    /** 把动画状态同步到各层：整条跟手位移 + 镜头参数 */
    private void syncLayers() {
        if (barGlass == null) return;
        setTranslationX(panelShift());

        if (agsl && barShader != null && dropShader != null && getWidth() > 0) {
            /* 底栏：整条 */
            Agsl.rect(barShader, 0f, 0f, getWidth(), getHeight());
            Agsl.f1(barShader, "iFace", BAR_FACE);
            Agsl.f1(barShader, "iRim", BAR_RIM);
            Agsl.f1(barShader, "iPow", BAR_POW);
            Agsl.f1(barShader, "iVeil", BAR_VEIL);
            Agsl.f1(barShader, "iEdgeDark", BAR_EDGE_DARK);
            Agsl.f1(barShader, "iCaustic", 0f);
            Agsl.f1(barShader, "iHi", BAR_HI);
            Agsl.f1(barShader, "iCA", 0f);
            Agsl.f1(barShader, "iShadow", 0f);
            Agsl.f1(barShader, "iShadowOff", 0f);
            Agsl.f1(barShader, "iShadowR", 0.4f);
            Agsl.f1(barShader, "iTopLine", BAR_TOPLINE);
            Agsl.f1(barShader, "iSweepX", sweepX());
            Agsl.f1(barShader, "iSweepA", FxSettings.light ? 0.10f : 0f);

            /* 水珠：坐标要换到水珠层自己的原点（它比底栏高一圈） */
            RectF r = pillRect();
            float oy = Theme.dp(getContext(), LENS_PAD_TOP);
            Agsl.rect(dropShader, r.left, r.top + oy, r.right, r.bottom + oy);
            Agsl.f1(dropShader, "iFace", lerp(DROP_FACE_REST, DROP_FACE_PRESS, press));
            Agsl.f1(dropShader, "iRim", lerp(DROP_RIM_REST, DROP_RIM_PRESS, press));
            Agsl.f1(dropShader, "iPow", DROP_POW);
            Agsl.f1(dropShader, "iVeil", DROP_VEIL);
            Agsl.f1(dropShader, "iEdgeDark", DROP_EDGE_DARK);
            Agsl.f1(dropShader, "iCaustic", DROP_CAUSTIC);
            Agsl.f1(dropShader, "iHi", DROP_HI);
            Agsl.f1(dropShader, "iCA", DROP_CA);
            Agsl.f1(dropShader, "iShadow", DROP_SHADOW);
            Agsl.f1(dropShader, "iShadowOff", Theme.dp(getContext(), DROP_SHADOW_OFF_DP));
            Agsl.f1(dropShader, "iShadowR", DROP_SHADOW_R);
            Agsl.f1(dropShader, "iTopLine", DROP_TOPLINE);
            Agsl.f1(dropShader, "iSweepX", sweepX());
            Agsl.f1(dropShader, "iSweepA", FxSettings.light ? 0.16f : 0f);
        }

        barGlass.invalidate();
        pillLens.invalidate();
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
        float c = damp(Z_VALUE, K_VALUE);
        vel += ((target - value) * K_VALUE - vel * c) * hs;
        value = clampIdx(value + vel * hs);

        c = damp(Z_PRESS, K_PRESS);
        pressVel += ((pressTarget - press) * K_PRESS - pressVel * c) * hs;
        press += pressVel * hs;
        if (press < 0f) { press = 0f; if (pressVel < 0f) pressVel = 0f; }
        if (press > 1f) { press = 1f; if (pressVel > 0f) pressVel = 0f; }

        float st = pressTarget > 0.5f ? PRESSED_SCALE : 1f;
        c = damp(Z_SX, K_SX);
        scaleVX += ((st - scaleX) * K_SX - scaleVX * c) * hs;
        scaleX += scaleVX * hs;
        c = damp(Z_SY, K_SY);
        scaleVY += ((st - scaleY) * K_SY - scaleVY * c) * hs;
        scaleY += scaleVY * hs;

        c = damp(Z_VEL, K_VEL);
        velSV += ((vel - velS) * K_VEL - velSV * c) * hs;
        velS += velSV * hs;

        if (!dragging) {
            c = damp(Z_PANEL, K_PANEL);
            panelVel += ((0f - dragTotal) * K_PANEL - panelVel * c) * hs;
            dragTotal += panelVel * hs;
        }

        if (pendingRelease) {
            int n = host == null ? 1 : host.tabCount();
            float thr = 0.025f * Math.max(1f, n - 1);
            if (Math.abs(target - value) < thr && Math.abs(vel) < 0.5f) {
                pressTarget = 0f;
                pendingRelease = false;
            }
        }
    }

    /** 整条跟手：4dp × sign × EaseOut(|drag|/width) */
    private float panelShift() {
        float w = Math.max(1f, getWidth());
        float f = clamp(dragTotal / w, -1f, 1f);
        float a = Math.abs(f);
        float e = 1f - (1f - a) * (1f - a) * (1f - a);
        return Theme.dp(getContext(), 4f) * (f < 0 ? -e : e);
    }

    /* ---------- 退化路径：镜面 + 镜环两次缩放采样 ---------- */

    private final Path pOuter = new Path(), pInner = new Path(), pRing = new Path();
    private final Path pFull = new Path(), pPill = new Path(), pDiff = new Path();
    private final RectF tmp = new RectF();

    private static void scaleAbout(Canvas cv, float cx, float cy, float s) {
        cv.translate(cx, cy);
        cv.scale(s, s);
        cv.translate(-cx, -cy);
    }

    private void drawLens(Canvas cv, View from, float l, float t, float r, float b,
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
            drawBackdropSafe(cv, from);
            cv.restore();
            return;
        }

        float ri = Math.max(0f, rad - edge);
        pInner.reset();
        pInner.addRoundRect(tmp, ri, ri, Path.Direction.CW);
        pOuter.reset();
        pOuter.addRoundRect(new RectF(l, t, r, b), rad, rad, Path.Direction.CW);

        cv.save();
        cv.clipPath(pInner);
        scaleAbout(cv, cx, cy, face);
        drawBackdropSafe(cv, from);
        cv.restore();

        pRing.reset();
        pRing.set(pOuter);
        if (pRing.op(pInner, Path.Op.DIFFERENCE)) {
            cv.save();
            cv.clipPath(pRing);
            scaleAbout(cv, cx, cy, rim);
            drawBackdropSafe(cv, from);
            cv.restore();
        }
    }

    private void drawBackdropSafe(Canvas c, View from) {
        try { host.drawBackdrop(c, from); } catch (Throwable ignored) { }
    }

    private void veil(Canvas cv, float l, float t, float r, float b, float a) {
        p.reset();
        p.setAntiAlias(true);
        p.setColor(Theme.alpha(0xFFFFFF, a));
        cv.drawRect(l, t, r, b, p);
    }

    /** 退化路径的水珠明暗：投影 + 压边 + 左上高光 + 底部焦散（用画布渐变近似 AGSL） */
    private void drawShading(Canvas cv, RectF r) {
        float rad = Math.min(r.width(), r.height()) * 0.5f;
        float cx = r.centerX(), cy = r.centerY();

        /* 投影 */
        p.reset();
        p.setAntiAlias(true);
        p.setColor(Theme.alpha(0x000000, DROP_SHADOW));
        p.setMaskFilter(new BlurMaskFilter(Theme.dp(getContext(), 10f), BlurMaskFilter.Blur.NORMAL));
        RectF sh = new RectF(r);
        sh.offset(0, Theme.dp(getContext(), DROP_SHADOW_OFF_DP));
        cv.drawRoundRect(sh, rad, rad, p);
        p.setMaskFilter(null);

        cv.save();
        clipPath.reset();
        clipPath.addRoundRect(r, rad, rad, Path.Direction.CW);
        cv.clipPath(clipPath);

        /* 压边：外圈一圈暗 */
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Theme.dp(getContext(), 9f));
        p.setColor(Theme.alpha(0x000000, DROP_EDGE_DARK));
        p.setMaskFilter(new BlurMaskFilter(Theme.dp(getContext(), 5f), BlurMaskFilter.Blur.NORMAL));
        cv.drawRoundRect(r, rad, rad, p);
        p.setMaskFilter(null);
        p.setStyle(Paint.Style.FILL);

        /* 左上高光 */
        float hx = r.left + r.width() * 0.32f, hy = cy - rad * 0.55f;
        p.setShader(new RadialGradient(hx, hy, rad * 0.85f,
                new int[]{Theme.alpha(0xFFFFFF, DROP_HI), Theme.alpha(0xFFFFFF, 0f)},
                null, Shader.TileMode.CLAMP));
        cv.drawRect(r, p);
        p.setShader(null);

        /* 底部焦散 */
        p.setShader(new LinearGradient(0, r.top, 0, r.bottom,
                new int[]{Theme.alpha(0xFFFFFF, 0f), Theme.alpha(0xFFFFFF, 0f),
                        Theme.alpha(0xFFFFFF, DROP_CAUSTIC)},
                new float[]{0f, 0.62f, 1f}, Shader.TileMode.CLAMP));
        cv.drawRect(r, p);
        p.setShader(null);

        veil(cv, r.left, r.top, r.right, r.bottom, DROP_VEIL);
        cv.restore();
    }

    /* ---------- 底栏玻璃 ---------- */

    private final class BarGlass extends View {
        BarGlass(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), hgt = getHeight();
            if (w <= 0 || hgt <= 0 || host == null) return;

            if (agsl) {
                /* AGSL：这里只画原始页面，模糊 / 折射 / 明暗全在 shader 里 */
                drawBackdropSafe(cv, this);
                return;
            }

            clipPath.reset();
            clipPath.addRoundRect(new RectF(0, 0, w, hgt), hgt / 2f, hgt / 2f, Path.Direction.CW);
            cv.save();
            cv.clipPath(clipPath);

            float grow = 1f + (Theme.dp(getContext(), 16f) / Math.max(1f, w)) * press;
            cv.save();
            cv.translate(w * 0.5f, hgt * 0.5f);
            cv.scale(grow, grow);
            cv.translate(-w * 0.5f, -hgt * 0.5f);
            drawLens(cv, this, 0, 0, w, hgt, Theme.dp(getContext(), 14f),
                    lerp(0.95f, 0.92f, press), lerp(1.30f, 1.52f, press));
            cv.restore();

            veil(cv, 0, 0, w, hgt, BAR_VEIL);

            p.reset();
            p.setAntiAlias(true);
            p.setShader(new LinearGradient(0, 0, 0, hgt,
                    new int[]{Theme.alpha(0xFFFFFF, 0.14f), Theme.alpha(0xFFFFFF, 0f),
                            Theme.alpha(0x2B3F7A, 0.06f)},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, hgt, p);
            p.setShader(null);
            cv.restore();
        }
    }

    /* ---------- 水珠（选中块） ---------- */

    private final class PillLens extends View {
        PillLens(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), hgt = getHeight();
            if (w <= 0 || hgt <= 0 || host == null) return;

            if (agsl) {
                /* AGSL：这里只画原始页面，镜头 / 色散 / 明暗 / 投影全在 shader 里 */
                drawBackdropSafe(cv, this);
                return;
            }

            /* 退化：镜面放大 + 镜环压缩，再叠画布明暗 */
            RectF r = new RectF(pillRect());
            r.offset(0, Theme.dp(getContext(), LENS_PAD_TOP));
            float rad = Math.min(r.width(), r.height()) * 0.5f;
            cv.save();
            clipPath.reset();
            clipPath.addRoundRect(r, rad, rad, Path.Direction.CW);
            cv.clipPath(clipPath);
            drawLens(cv, this, r.left, r.top, r.right, r.bottom,
                    Theme.dp(getContext(), 8f),
                    lerp(0.80f, 0.72f, press), lerp(1.55f, 1.85f, press));
            cv.restore();
            drawShading(cv, r);
        }
    }

    /* ---------- 文字层 ---------- */

    private final class Overlay extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        Overlay(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), hgt = getHeight();
            if (w <= 0 || hgt <= 0 || host == null) return;

            int n = host.tabCount();
            float tabW = w / (float) n;
            ensureIcons(n);

            RectF r = pillRect();
            float rad = Math.min(r.width(), r.height()) * 0.5f;

            /* 水珠外：普通色标签。水珠区域要挖掉，否则水珠是通透的，
               底下的普通色文字会和上面的强调色文字叠成重影。 */
            pFull.reset();
            pFull.addRect(new RectF(0, 0, w, hgt), Path.Direction.CW);
            pPill.reset();
            pPill.addRoundRect(r, rad, rad, Path.Direction.CW);
            pDiff.reset();
            pDiff.set(pFull);
            if (pDiff.op(pPill, Path.Op.DIFFERENCE)) {
                cv.save();
                cv.clipPath(pDiff);
                drawTabs(cv, n, tabW, hgt, false, 1f);
                cv.restore();
            } else {
                drawTabs(cv, n, tabW, hgt, false, 1f);
            }

            /* 胶囊内：强调色标签（略微放大，和水珠一起鼓起来） */
            cv.save();
            cv.clipPath(pPill);
            scaleAbout(cv, r.centerX(), r.centerY(), 1f + 0.05f * press);
            drawTabs(cv, n, tabW, hgt, true, 1f + 0.2f * press);
            cv.restore();

            /* 底栏描边：很淡的一圈，玻璃才有收口 */
            fill.reset();
            fill.setAntiAlias(true);
            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(Math.max(1f, Theme.dp(getContext(), 1f)));
            fill.setColor(Theme.alpha(0xFFFFFF, 0.22f));
            RectF bar = new RectF(0, 0, w, hgt);
            bar.inset(Theme.dp(getContext(), 0.5f), Theme.dp(getContext(), 0.5f));
            cv.drawRoundRect(bar, hgt / 2f, hgt / 2f, fill);
            fill.setStyle(Paint.Style.FILL);

            /* 水珠描边：细白菲涅尔线，形状全靠它收口 */
            fill.reset();
            fill.setAntiAlias(true);
            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(Math.max(1f, Theme.dp(getContext(), 1f)));
            fill.setShader(new LinearGradient(0, r.top, 0, r.bottom,
                    new int[]{Theme.alpha(0xFFFFFF, 0.62f), Theme.alpha(0xFFFFFF, 0.10f),
                            Theme.alpha(0xFFFFFF, 0.34f)},
                    new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
            RectF ring = new RectF(r);
            ring.inset(Theme.dp(getContext(), 0.6f), Theme.dp(getContext(), 0.6f));
            cv.drawRoundRect(ring, rad, rad, fill);
            fill.setShader(null);
            fill.setStyle(Paint.Style.FILL);
        }
    }

    /** 标签内容：accent=true 是水珠里那层（全强调色）；false 是外层普通色 */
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
