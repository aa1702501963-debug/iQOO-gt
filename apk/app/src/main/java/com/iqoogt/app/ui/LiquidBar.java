package com.iqoogt.app.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;

/**
 * 液态玻璃底栏：实时模糊 + 实时折射，可左右拖动切换页签。
 *
 * 渲染分三档，全部走 GPU（HWUI 底层即 Vulkan/Skia），不再靠 CPU 拍位图：
 *   Android 13+（API 33）：RenderEffect + AGSL RuntimeShader。
 *       背景内容每帧录进 RenderNode，着色器在 GPU 上做
 *       圆角距离场边缘折叠折射 + 整体微凸 + 选中胶囊放大 + 9  tap 实时模糊
 *       + 提饱和 + 边缘高光 + 随倾角滑动的流光。滚动/动画全程实时。
 *   Android 12（API 31/32）：RenderEffect.createBlurEffect 实时高斯模糊，
 *       折射/高光由上层矢量绘制补足。
 *   更老：CPU 位移贴图降级（节流重算，不连续重绘）。
 *
 * 结构：父布局画投影并接手手势；Backdrop 子_view 只画"背后的内容"并被施加
 * RenderEffect；Overlay 子_view 画胶囊/描边/图标文字（不被折射影响）。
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

    /* AGSL：实时折射 + 模糊。content 由 createRuntimeShaderEffect 自动绑定为本_view 渲染结果 */
    private static final String AGSL =
            "uniform shader content;" +
            "uniform float2 size;" +
            "uniform float radius;" +
            "uniform float edge;" +
            "uniform float strength;" +
            "uniform float zoom;" +
            "uniform float blur;" +
            "uniform float2 light;" +
            "uniform float4 pill;" +
            "uniform float pillR;" +
            "uniform float pillZoom;" +
            "half4 main(float2 coord) {" +
            "  float2 c = size * 0.5;" +
            "  float2 b = c - float2(radius, radius);" +
            "  float2 q = abs(coord - c) - b;" +
            "  float sd = length(max(q, float2(0.0, 0.0))) + min(max(q.x, q.y), 0.0) - radius;" +
            "  if (sd > 0.0) { return half4(0.0); }" +
            "  float edgeDist = -sd;" +
            "  float t = clamp(1.0 - edgeDist / edge, 0.0, 1.0);" +
            "  float k = t * t;" +
            "  float2 base = c + (coord - c) / zoom;" +
            "  float2 sc = base + (c - base) * (k * strength);" +
            "  float2 pc = (pill.xy + pill.zw) * 0.5;" +
            "  float2 pb = (pill.zw - pill.xy) * 0.5 - float2(pillR, pillR);" +
            "  float2 pq = abs(coord - pc) - pb;" +
            "  float psd = length(max(pq, float2(0.0, 0.0))) + min(max(pq.x, pq.y), 0.0) - pillR;" +
            "  if (psd < 0.0) { sc = pc + (sc - pc) / pillZoom; }" +
            "  half4 sum = content.eval(sc) * 0.2;" +
            "  sum += content.eval(sc + float2(blur, 0.0)) * 0.1;" +
            "  sum += content.eval(sc + float2(-blur, 0.0)) * 0.1;" +
            "  sum += content.eval(sc + float2(0.0, blur)) * 0.1;" +
            "  sum += content.eval(sc + float2(0.0, -blur)) * 0.1;" +
            "  sum += content.eval(sc + float2(blur, blur) * 0.7) * 0.1;" +
            "  sum += content.eval(sc + float2(-blur, blur) * 0.7) * 0.1;" +
            "  sum += content.eval(sc + float2(blur, -blur) * 0.7) * 0.1;" +
            "  sum += content.eval(sc + float2(-blur, -blur) * 0.7) * 0.1;" +
            "  half lum = dot(sum.rgb, half3(0.299, 0.587, 0.114));" +
            "  half3 rgb = mix(half3(lum), sum.rgb, half(1.25));" +
            "  rgb = mix(rgb, half3(1.0, 1.0, 1.0), half(0.10));" +
            "  float vy = coord.y / size.y;" +
            "  rgb += half3(1.0, 1.0, 1.0) * half(0.10 * (1.0 - vy));" +
            "  rgb -= half3(0.04, 0.05, 0.09) * half(vy * vy);" +
            "  float rim = 1.0 - smoothstep(0.0, 2.5, edgeDist);" +
            "  rgb = mix(rgb, half3(1.0, 1.0, 1.0), half(rim * 0.5));" +
            "  float bandPos = size.x * (0.3 + light.x * 0.5);" +
            "  float bx = (coord.x - bandPos) / (size.x * 0.12);" +
            "  rgb += half3(1.0, 1.0, 1.0) * half(exp(-bx * bx) * 0.10);" +
            "  float alpha = clamp(-sd, 0.0, 1.0);" +
            "  return half4(rgb * half(alpha), half(alpha));" +
            "}";

    private Host host;
    private float selPos = 0f, selTarget = 0f;
    private boolean dragging = false;
    private float downX, downY, lastX;
    private final int slop;
    private float radius, pillRadius;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF pill = new RectF();
    private final Path path = new Path();
    private final Handler h = new Handler(Looper.getMainLooper());
    private ValueAnimator settle;
    private float stretch = 0f;

    private Backdrop backdrop;
    private Overlay overlay;
    private RuntimeShader shader;
    private boolean agsl = false;     // API33+ 实时折射
    private boolean gpuBlur = false;  // API31+ 实时模糊

    /* CPU 降级用 */
    private Bitmap lens, snap;
    private Canvas snapCanvas;
    private boolean lensDirty = true;
    private long lastBuild = 0;
    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint bmpSat = new Paint(Paint.FILTER_BITMAP_FLAG);
    private static final float S = 3f;
    private int snapY0 = 0;
    private static final int EXTRA_DP = 44;
    private final Runnable refreshLens = new Runnable() {
        @Override public void run() { lensDirty = true; if (backdrop != null) backdrop.invalidate(); }
    };

    public LiquidBar(Context c) {
        super(c);
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        radius = Theme.dp(c, 26);
        pillRadius = Theme.dp(c, 18);
        setClickable(true);
        setWillNotDraw(false);
        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(1.25f);
        bmpSat.setColorFilter(new ColorMatrixColorFilter(cm));

        backdrop = new Backdrop(c);
        overlay = new Overlay(c);
        addView(backdrop, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(overlay, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        backdrop.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        backdrop.setClipToOutline(true);
        initEffects();
    }

    private void initEffects() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                shader = new RuntimeShader(AGSL);
                backdrop.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"));
                agsl = true;
            } catch (Throwable t) { shader = null; agsl = false; }
        }
        if (!agsl && Build.VERSION.SDK_INT >= 31) {
            try {
                float r = Theme.dp(getContext(), 9f);
                backdrop.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP));
                gpuBlur = true;
            } catch (Throwable ignored) { gpuBlur = false; }
        }
    }

    public void setHost(Host hst) {
        host = hst;
        selPos = selTarget = hst == null ? 0 : Math.max(0, hst.current());
        lensDirty = true;
        invalidate();
    }

    public void setCurrent(int i, boolean animate) {
        if (host == null) return;
        selTarget = clampIdx(i);
        if (animate) animateTo(selTarget);
        else { selPos = selTarget; overlay.invalidate(); }
    }

    public void markBackdropChanged() {
        if (agsl || gpuBlur) return;   // GPU 档每帧实时，无需通知
        h.removeCallbacks(refreshLens);
        h.postDelayed(refreshLens, 110);
    }

    public void pokeLens() {
        if (agsl || gpuBlur) return;
        lensDirty = true;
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
        float tabW = getWidth() / (float) n;
        switch (act) {
            case MotionEvent.ACTION_DOWN:
                downX = lastX = e.getX();
                downY = e.getY();
                dragging = false;
                if (settle != null) { settle.cancel(); settle = null; }
                Haptics.touch(this, Fx.Haptic.TICK);
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (!dragging) {
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                        dragging = true;
                        if (settle != null) { settle.cancel(); settle = null; }
                    } else return true;
                }
                float v = e.getX() - lastX;
                lastX = e.getX();
                selPos = clampIdx(selPos + v / tabW);
                stretch = Math.min(1f, Math.abs(v) / (tabW * 0.5f));
                overlay.invalidate();
                if (!agsl && !gpuBlur) backdrop.invalidate();
                return true;
            }
            case MotionEvent.ACTION_UP: {
                if (dragging) {
                    dragging = false;
                    int target = Math.round(selPos);
                    selTarget = clampIdx(target);
                    Haptics.touch(this, target != host.current() ? Fx.Haptic.HEAVY : Fx.Haptic.CLICK);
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
        final float from = selPos, fromStretch = stretch;
        settle = ValueAnimator.ofFloat(0f, 1f);
        settle.setDuration(260);
        settle.setInterpolator(new OvershootInterpolator(1.1f));
        settle.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            selPos = from + (target - from) * t;
            stretch = fromStretch * (1f - t);
            overlay.invalidate();
        });
        settle.start();
        markBackdropChanged();
    }

    /* ---------- 父布局：投影 ---------- */

    @Override
    protected void onDraw(Canvas cv) {
        int w = getWidth(), hgt = getHeight();
        if (w <= 0 || hgt <= 0) return;
        p.reset();
        p.setAntiAlias(true);
        p.setColor(Theme.alpha(0x1B3A8C, 0.22f));
        p.setMaskFilter(new android.graphics.BlurMaskFilter(
                Theme.dp(getContext(), 12f), android.graphics.BlurMaskFilter.Blur.NORMAL));
        cv.drawRoundRect(new RectF(Theme.dp(getContext(), 3f), Theme.dp(getContext(), 9f),
                w - Theme.dp(getContext(), 3f), hgt), radius, radius, p);
        p.setMaskFilter(null);
    }

    @Override
    protected void onSizeChanged(int w, int hgt, int ow, int oh) {
        super.onSizeChanged(w, hgt, ow, oh);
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

    private void pillRect(float tabW, int hgt) {
        float pad = Theme.dp(getContext(), 5f);
        float pw = tabW - pad * 2f;
        float cx = selPos * tabW + tabW * 0.5f;
        float grow = stretch * Theme.dp(getContext(), 10f);
        pill.set(cx - pw * 0.5f - grow, pad, cx + pw * 0.5f + grow, hgt - pad);
    }

    /* ---------- 背景层：被 RenderEffect 施加实时折射/模糊 ---------- */

    private final class Backdrop extends View {
        private boolean flip = false;
        Backdrop(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), hgt = getHeight();
            if (w <= 0 || hgt <= 0 || host == null) return;
            if (agsl && shader != null) {
                float tabW = w / (float) host.tabCount();
                pillRect(tabW, hgt);
                shader.setFloatUniform("size", w, hgt);
                shader.setFloatUniform("radius", radius);
                shader.setFloatUniform("edge", Theme.dp(getContext(), 16f));
                shader.setFloatUniform("strength", 0.5f);
                shader.setFloatUniform("zoom", 1.06f);
                shader.setFloatUniform("blur", Theme.dp(getContext(), 2.2f));
                shader.setFloatUniform("light", GlassEnv.get().tiltX(), GlassEnv.get().tiltY());
                shader.setFloatUniform("pill", pill.left, pill.top, pill.right, pill.bottom);
                shader.setFloatUniform("pillR", pillRadius);
                shader.setFloatUniform("pillZoom", 1.5f + 0.3f * stretch);
            }
            if (agsl || gpuBlur) {
                /* 把底栏上方的内容拉进玻璃里：整条玻璃都有东西可折射，不再只有顶边一点 */
                cv.save();
                cv.translate(0, hgt * 0.55f);
                try { host.drawBackdrop(cv); } catch (Throwable ignored) { }
                cv.restore();
                /* 实时：隔帧重录（约 30fps），GPU 承担模糊与折射 */
                flip = !flip;
                if (flip && getWindowVisibility() == VISIBLE) postInvalidateOnAnimation();
                return;
            }
            /* CPU 降级 */
            if (lensDirty && System.currentTimeMillis() - lastBuild > 150) buildSnap();
            if (lens != null) cv.drawBitmap(lens, 0, 0, bmpSat);
        }
    }

    /* ---------- 上层：胶囊 / 描边 / 图标文字 ---------- */

    private final class Overlay extends View {
        Overlay(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), hgt = getHeight();
            if (w <= 0 || hgt <= 0 || host == null) return;
            int n = host.tabCount();
            float tabW = w / (float) n;
            rect.set(0, 0, w, hgt);
            pillRect(tabW, hgt);

            if (!agsl) {
                /* 非 AGSL 档：tint / 体积 / 高光用矢量补 */
                p.reset(); p.setAntiAlias(true);
                p.setColor(Theme.alpha(0xFFFFFF, 0.10f));
                cv.drawRect(rect, p);
                p.reset(); p.setAntiAlias(true);
                p.setShader(new LinearGradient(0, 0, 0, hgt,
                        new int[]{Theme.alpha(0xFFFFFF, 0.16f), Theme.alpha(0xFFFFFF, 0.02f),
                                Theme.alpha(0x2B3F7A, 0.10f)},
                        new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
                cv.drawRect(rect, p);
                if (gpuBlur && snap != null) { /* blur 档无位图，跳过 */ }
            }

            /* 胶囊 */
            if (!agsl && !gpuBlur && snap != null) {
                cv.save();
                path.reset();
                path.addRoundRect(pill, pillRadius, pillRadius, Path.Direction.CW);
                cv.clipPath(path);
                float zoom = 1.5f + 0.3f * stretch;
                float scx = pill.centerX() / S, scy = snapY0 + pill.centerY() / S;
                float hw = pill.width() / S / zoom * 0.5f, hh = pill.height() / S / zoom * 0.5f;
                Rect sr = new Rect(Math.max(0, (int) (scx - hw)), Math.max(0, (int) (scy - hh)),
                        Math.min(snap.getWidth(), (int) (scx + hw) + 1),
                        Math.min(snap.getHeight(), (int) (scy + hh) + 1));
                cv.drawBitmap(snap, sr, pill, bmpSat);
                p.reset(); p.setAntiAlias(true);
                p.setColor(Theme.alpha(0xFFFFFF, 0.10f));
                cv.drawRect(pill, p);
                cv.restore();
            }
            p.reset(); p.setAntiAlias(true);
            p.setColor(Theme.alpha(Theme.PRIMARY, 0.10f));
            cv.drawRoundRect(pill, pillRadius, pillRadius, p);
            p.reset(); p.setAntiAlias(true);
            p.setShader(new LinearGradient(0, pill.top, 0, pill.bottom,
                    new int[]{Theme.alpha(0xFFFFFF, 0.32f), Theme.alpha(0xFFFFFF, 0.04f)},
                    null, Shader.TileMode.CLAMP));
            cv.drawRoundRect(pill, pillRadius, pillRadius, p);
            p.reset(); p.setAntiAlias(true);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1f, Theme.dp(getContext(), 1f)));
            p.setShader(new LinearGradient(0, pill.top, 0, pill.bottom,
                    new int[]{Theme.alpha(0xFFFFFF, 0.95f), Theme.alpha(Theme.PRIMARY, 0.25f)},
                    null, Shader.TileMode.CLAMP));
            cv.drawRoundRect(pill, pillRadius, pillRadius, p);
            p.setShader(null); p.setStyle(Paint.Style.FILL);

            /* 色散细线 + 菲涅尔描边 */
            p.reset(); p.setAntiAlias(true);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Theme.dp(getContext(), 1.2f));
            p.setColor(Theme.alpha(0x5B8DFF, 0.26f));
            rect.inset(Theme.dp(getContext(), 2f), Theme.dp(getContext(), 2f));
            cv.drawRoundRect(rect, radius, radius, p);
            float sw = Math.max(1f, Theme.dp(getContext(), 1f));
            rect.set(sw * 0.5f, sw * 0.5f, w - sw * 0.5f, hgt - sw * 0.5f);
            p.setStrokeWidth(sw);
            p.setShader(new LinearGradient(0, 0, w * 0.35f, hgt,
                    new int[]{Theme.alpha(0xFFFFFF, 0.98f), Theme.alpha(0xFFFFFF, 0.34f),
                            Theme.alpha(0x9FB4E8, 0.26f)},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            cv.drawRoundRect(rect, radius - sw * 0.5f, radius - sw * 0.5f, p);
            p.setShader(null); p.setStyle(Paint.Style.FILL);

            /* 图标与文字：整块垂直居中 */
            for (int i = 0; i < n; i++) {
                float tx = i * tabW + tabW * 0.5f;
                float near = 1f - Math.min(1f, Math.abs(selPos - i));
                int color = Theme.mix(Theme.FG3, Theme.PRIMARY, near);
                float iconSize = Theme.dp(getContext(), 22f) * (1f + 0.06f * near);
                float textSize = Theme.sp(getContext(), 10f) * (1f + 0.04f * near);
                float gap = Theme.dp(getContext(), 3f);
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
                p.reset(); p.setAntiAlias(true);
                p.setColor(color);
                p.setTextSize(textSize);
                p.setTypeface(near > 0.5f ? Theme.bold() : Theme.medium());
                String s = host.label(i);
                float tw = p.measureText(s);
                cv.drawText(s, tx - tw * 0.5f, top + iconSize + gap + textSize * 0.88f, p);
            }
        }
    }

    /* ---------- CPU 降级：位移贴图（节流） ---------- */

    private void buildSnap() {
        int w = getWidth(), hgt = getHeight();
        if (w <= 0 || hgt <= 0 || host == null) return;
        lastBuild = System.currentTimeMillis();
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
        try { host.drawBackdrop(c); } catch (Throwable ignored) { }
        c.restore();
        boxBlur(snap, 2);

        Canvas lc = new Canvas(lens);
        lc.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);
        float edge = Theme.dp(getContext(), 17f);
        float step = 2f;
        Rect src = new Rect();
        RectF dst = new RectF();
        float barRows = hgt / S;
        /* 采样窗上移：整条玻璃主要折射底栏上方的内容 */
        int srcTop = (int) Math.max(0, snapY0 - barRows * 0.55f);
        int srcBot = (int) Math.min(sh, srcTop + barRows);
        for (float x = 0; x < w; x += step) {
            float mid = x + step * 0.5f;
            float dEdge = Math.min(mid, w - mid);
            float k = 0f;
            if (dEdge < edge) { float t = 1f - dEdge / edge; k = t * t; }
            float base = w * 0.5f + (mid - w * 0.5f) / 1.05f;
            float sampleX = base + (w * 0.5f - base) * k * 0.55f;
            float sx = sampleX / S;
            src.set((int) sx, srcTop, (int) Math.max(sx + 1, sx + step / S + 0.6f), srcBot);
            dst.set(x, 0, x + step + 0.4f, hgt);
            lc.drawBitmap(snap, src, dst, bmp);
        }
        float band = Theme.dp(getContext(), 12f);
        for (float y = 0; y < band; y += 2f) {
            float t = 1f - y / band;
            float sy = snapY0 - (band * t * 1.2f) / S;
            int sy0 = (int) Math.max(0, sy);
            src.set(0, sy0, sw, (int) Math.min(sh, Math.max(sy0 + 1, sy + 1.2f)));
            dst.set(0, y, w, y + 2.4f);
            lc.drawBitmap(snap, src, dst, bmp);
            float y2 = hgt - y - 2f;
            float sy2 = snapY0 + barRows + (band * t * 1.2f) / S;
            int sy2i = (int) Math.min(sh - 1, Math.max(0, sy2));
            src.set(0, Math.max(0, sy2i - 1), sw, Math.min(sh, sy2i + 1));
            dst.set(0, y2, w, y2 + 2.4f);
            lc.drawBitmap(snap, src, dst, bmp);
        }
        lensDirty = false;
    }

    private static void boxBlur(Bitmap b, int r) {
        int w = b.getWidth(), h = b.getHeight();
        if (w < 3 || h < 3 || r < 1) return;
        int[] px = new int[w * h], tmp = new int[w * h];
        b.getPixels(px, 0, w, 0, 0, w, h);
        int win = r * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w, sa = 0, sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int c = px[row + Math.max(0, Math.min(w - 1, i))];
                sa += (c >>> 24); sr += (c >> 16 & 255); sg += (c >> 8 & 255); sb += (c & 255);
            }
            for (int x = 0; x < w; x++) {
                tmp[row + x] = (sa / win << 24) | (sr / win << 16) | (sg / win << 8) | (sb / win);
                int add = px[row + Math.min(w - 1, x + r + 1)], del = px[row + Math.max(0, x - r)];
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
                int add = tmp[Math.min(h - 1, y + r + 1) * w + x], del = tmp[Math.max(0, y - r) * w + x];
                sa += (add >>> 24) - (del >>> 24);
                sr += (add >> 16 & 255) - (del >> 16 & 255);
                sg += (add >> 8 & 255) - (del >> 8 & 255);
                sb += (add & 255) - (del & 255);
            }
        }
        b.setPixels(px, 0, w, 0, 0, w, h);
    }
}