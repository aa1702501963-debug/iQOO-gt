package com.iqoogt.app.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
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
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;

/**
 * 液态玻璃底栏：实时通透 + 边缘折射折叠 + 水滴动效，可左右拖动切换页签。
 *
 * 渲染完全走 GPU，不再拍位图、不在 CPU 上逐像素算：
 *   背景层每帧把"底栏上方的内容"直接画进来（整体微凸 1.06×），
 *   四条边缘各自再画一遍被压缩的内容（画布变换实现折叠），
 *   API 31+ 再叠 RenderEffect 实时高斯模糊；全程实时、滚动不断。
 *   不依赖 AGSL，任何机型都不会因为着色器编译失败变成一片空白。
 *
 * 水滴动效：胶囊不是直接贴着手指走，而是一个弹簧跟着手指——
 *   拖动时落后、松手时冲过头再荡回来；速度快时胶囊背后会拉出一条
 *   液滴尾巴（两圆之间用贝塞尔"粘性颈部"相连），停下来后尾巴缩回。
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

    /** 当前渲染档位（给设置页显示用） */
    private static String tier = "—";

    public static String tier() { return tier; }

    private Host host;
    private float selPos = 0f, selTarget = 0f;     // 手指 / 目标位置
    private boolean dragging = false;
    private float downX, downY, lastX;
    private final int slop;
    private float radius, pillRadius;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final RectF pill = new RectF();
    private final RectF oval = new RectF();
    private final Path path = new Path();
    private final Path clipPath = new Path();
    private final Handler h = new Handler(Looper.getMainLooper());
    private ValueAnimator settle;

    /* 水滴弹簧 */
    private float blobPos = 0f;      // 胶囊真实位置（弹簧跟随 selPos）
    private float blobVel = 0f;      // 弹簧速度（页签/秒）
    private long lastT = 0;
    private boolean springing = false;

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
        radius = Theme.dp(c, 26);
        pillRadius = Theme.dp(c, 18);
        setClickable(true);
        setWillNotDraw(false);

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
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                float r = Theme.dp(c, 5f);
                backdrop.setRenderEffect(RenderEffect.createBlurEffect(r, r, Shader.TileMode.CLAMP));
                gpuBlur = true;
            } catch (Throwable ignored) { gpuBlur = false; }
        }
        tier = gpuBlur ? "GPU 实时模糊 + 折射折叠" : "GPU 实时折射折叠（系统不支持模糊）";
    }

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        h.post(keepAlive);
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        h.removeCallbacks(keepAlive);
        if (settle != null) { settle.cancel(); settle = null; }
    }

    public void setHost(Host hst) {
        host = hst;
        selPos = selTarget = blobPos = hst == null ? 0 : Math.max(0, hst.current());
        invalidate();
    }

    public void setCurrent(int i, boolean animate) {
        if (host == null) return;
        selTarget = clampIdx(i);
        if (animate) animateTo(selTarget);
        else { selPos = selTarget; overlay.invalidate(); wakeSpring(); }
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
                lastX = e.getX();
                selPos = clampIdx(e.getX() / tabW);          // 手指落在哪格附近就到哪
                wakeSpring();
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
        final float from = selPos;
        settle = ValueAnimator.ofFloat(0f, 1f);
        settle.setDuration(220);
        settle.setInterpolator(new OvershootInterpolator(1.0f));
        settle.addUpdateListener(a -> {
            selPos = from + (target - from) * (float) a.getAnimatedValue();
            wakeSpring();
        });
        settle.start();
    }

    private void wakeSpring() {
        springing = true;
        overlay.invalidate();
    }

    /** 弹簧积分：胶囊落后于手指、松手后冲过头再荡回 */
    private void stepSpring() {
        long now = System.nanoTime();
        if (lastT == 0) lastT = now;
        float dt = Math.min(0.033f, (now - lastT) / 1e9f);
        lastT = now;
        float stiffness = 260f, damping = 17f;
        float ax = (selPos - blobPos) * stiffness - blobVel * damping;
        blobVel += ax * dt;
        blobPos += blobVel * dt;
        if (Math.abs(selPos - blobPos) < 0.002f && Math.abs(blobVel) < 0.02f) {
            blobPos = selPos;
            blobVel = 0;
            springing = false;
            lastT = 0;
        }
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

    /* ---------- 背景层：实时内容 + 边缘折叠（GPU 画布变换） ---------- */

    private final class Backdrop extends View {
        Backdrop(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), hgt = getHeight();
            if (w <= 0 || hgt <= 0 || host == null) return;
            clipPath.reset();
            clipPath.addRoundRect(new RectF(0, 0, w, hgt), radius, radius, Path.Direction.CW);
            cv.save();
            cv.clipPath(clipPath);
            cv.drawColor(Theme.BG);

            /* 1. 整条玻璃：底栏上方的内容，微凸 1.06× */
            cv.save();
            cv.translate(w * 0.5f, hgt * 0.5f);
            cv.scale(1.06f, 1.06f);
            cv.translate(-w * 0.5f, -hgt * 0.5f);
            cv.translate(0, hgt * 0.6f);
            drawBackdropSafe(cv);
            cv.restore();

            /* 2. 四条边缘：内容被压扁折叠进玻璃（画布缩放，GPU 实时） */
            float edge = Theme.dp(getContext(), 16f);
            /* 左缘：x∈[0,edge] 显示原 x∈[0,edge/0.55] */
            cv.save();
            cv.clipRect(0, 0, edge, hgt);
            cv.scale(0.55f, 1f);
            cv.translate(0, hgt * 0.6f);
            drawBackdropSafe(cv);
            cv.restore();
            /* 右缘 */
            cv.save();
            cv.clipRect(w - edge, 0, w, hgt);
            cv.translate(w, 0);
            cv.scale(0.55f, 1f);
            cv.translate(-w, hgt * 0.6f);
            drawBackdropSafe(cv);
            cv.restore();
            /* 上缘：底栏上方的内容被压扁贴到顶部 */
            cv.save();
            cv.clipRect(0, 0, w, edge);
            cv.scale(1f, 0.45f);
            cv.translate(0, hgt * 0.6f);
            drawBackdropSafe(cv);
            cv.restore();
            /* 下缘：底栏下方的内容镜像压到底部 */
            cv.save();
            cv.clipRect(0, hgt - edge, w, hgt);
            cv.translate(0, hgt);
            cv.scale(1f, -0.45f);
            cv.translate(0, hgt * 0.05f);
            drawBackdropSafe(cv);
            cv.restore();

            /* 3. 极薄白 tint + 上亮下暗的体积 */
            p.reset();
            p.setAntiAlias(true);
            p.setColor(Theme.alpha(0xFFFFFF, 0.08f));
            cv.drawRect(0, 0, w, hgt, p);
            p.setShader(new LinearGradient(0, 0, 0, hgt,
                    new int[]{Theme.alpha(0xFFFFFF, 0.14f), Theme.alpha(0xFFFFFF, 0f),
                            Theme.alpha(0x2B3F7A, 0.08f)},
                    new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
            cv.drawRect(0, 0, w, hgt, p);
            p.setShader(null);

            /* 4. 随倾角滑动的流光 */
            if (FxSettings.light) {
                float tx = GlassEnv.get().tiltX();
                float bandX = w * (0.3f + tx * 0.5f);
                float bandW = w * 0.12f;
                p.setShader(new LinearGradient(bandX - bandW, 0, bandX + bandW, hgt * 0.4f,
                        new int[]{Theme.alpha(0xFFFFFF, 0f), Theme.alpha(0xFFFFFF, 0.14f),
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

    /* ---------- 上层：水滴胶囊 / 描边 / 图标文字 ---------- */

    private final class Overlay extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        Overlay(Context c) { super(c); }

        @Override
        protected void onDraw(Canvas cv) {
            int w = getWidth(), hgt = getHeight();
            if (w <= 0 || hgt <= 0 || host == null) return;
            if (springing) stepSpring();

            int n = host.tabCount();
            float tabW = w / (float) n;
            rect.set(0, 0, w, hgt);

            /* ---- 水滴胶囊 ---- */
            float pad = Theme.dp(getContext(), 5f);
            float pw = tabW - pad * 2f;
            float cx = blobPos * tabW + tabW * 0.5f;
            float lagPx = blobVel * tabW * 0.028f;                 // 尾巴拉开距离
            float maxLag = tabW * 0.42f;
            if (lagPx > maxLag) lagPx = maxLag;
            if (lagPx < -maxLag) lagPx = -maxLag;
            float squash = Math.min(1f, Math.abs(lagPx) / maxLag);
            float ph = (hgt - pad * 2f) * (1f - 0.10f * squash);   // 拉长时变瘦，体积守恒感
            float cy = hgt * 0.5f;
            pill.set(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f);
            float r = ph * 0.5f;

            fill.reset();
            fill.setAntiAlias(true);
            fill.setColor(Theme.alpha(Theme.PRIMARY, 0.12f));

            /* 尾巴：一个落后的小液滴，用粘性颈部和胶囊相连 */
            if (squash > 0.04f) {
                int dir = lagPx > 0 ? 1 : -1;                    // 运动方向
                float headCx = dir > 0 ? pill.left + r : pill.right - r;
                float tailCx = headCx - dir * (r * 0.6f + Math.abs(lagPx));
                float rt = r * (0.72f - 0.30f * squash);
                if (dir < 0) gooey(cv, tailCx, rt, headCx, r, cy, fill);
                else gooey(cv, headCx, r, tailCx, rt, cy, fill);
                cv.drawCircle(tailCx, cy, rt, fill);
            }
            cv.drawRoundRect(pill, r, r, fill);

            /* 胶囊高光：上半亮、白描边 */
            fill.setShader(new LinearGradient(0, pill.top, 0, pill.bottom,
                    new int[]{Theme.alpha(0xFFFFFF, 0.34f), Theme.alpha(0xFFFFFF, 0.04f)},
                    null, Shader.TileMode.CLAMP));
            cv.drawRoundRect(pill, r, r, fill);
            fill.setShader(null);
            fill.setStyle(Paint.Style.STROKE);
            fill.setStrokeWidth(Math.max(1f, Theme.dp(getContext(), 1f)));
            fill.setShader(new LinearGradient(0, pill.top, 0, pill.bottom,
                    new int[]{Theme.alpha(0xFFFFFF, 0.95f), Theme.alpha(Theme.PRIMARY, 0.25f)},
                    null, Shader.TileMode.CLAMP));
            cv.drawRoundRect(pill, r, r, fill);
            fill.setShader(null);
            fill.setStyle(Paint.Style.FILL);

            /* ---- 描边：色散细线 + 菲涅尔 ---- */
            p.reset();
            p.setAntiAlias(true);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Theme.dp(getContext(), 1.2f));
            p.setColor(Theme.alpha(0x5B8DFF, 0.26f));
            RectF r2 = new RectF(rect);
            r2.inset(Theme.dp(getContext(), 2f), Theme.dp(getContext(), 2f));
            cv.drawRoundRect(r2, radius, radius, p);
            float sw = Math.max(1f, Theme.dp(getContext(), 1f));
            r2.set(sw * 0.5f, sw * 0.5f, w - sw * 0.5f, hgt - sw * 0.5f);
            p.setStrokeWidth(sw);
            p.setShader(new LinearGradient(0, 0, w * 0.35f, hgt,
                    new int[]{Theme.alpha(0xFFFFFF, 0.98f), Theme.alpha(0xFFFFFF, 0.34f),
                            Theme.alpha(0x9FB4E8, 0.26f)},
                    new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            cv.drawRoundRect(r2, radius - sw * 0.5f, radius - sw * 0.5f, p);
            p.setShader(null);
            p.setStyle(Paint.Style.FILL);

            /* ---- 图标与文字：整块垂直居中，靠近胶囊的放大变主色 ---- */
            for (int i = 0; i < n; i++) {
                float tx = i * tabW + tabW * 0.5f;
                float near = 1f - Math.min(1f, Math.abs(blobPos - i));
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
                p.reset();
                p.setAntiAlias(true);
                p.setColor(color);
                p.setTextSize(textSize);
                p.setTypeface(near > 0.5f ? Theme.bold() : Theme.medium());
                String s = host.label(i);
                float tw = p.measureText(s);
                cv.drawText(s, tx - tw * 0.5f, top + iconSize + gap + textSize * 0.88f, p);
            }

            if (springing) postInvalidateOnAnimation();
        }

        /** 两个圆之间的粘性颈部（gooey），ax < bx */
        private void gooey(Canvas cv, float ax, float ra, float bx, float rb, float cy, Paint pt) {
            float d = bx - ax;
            if (d <= 0.5f || d > ra + rb + Theme.dp(getContext(), 2f)) return;
            float cosT = (ra - rb) / d;
            if (cosT > 0.99f) cosT = 0.99f;
            if (cosT < -0.99f) cosT = -0.99f;
            float th = (float) Math.acos(cosT);
            float sn = (float) Math.sin(th), cs = (float) Math.cos(th);
            float t1x = ax + ra * cs, t1y = cy - ra * sn;     // A 上切点
            float t2x = bx + rb * cs, t2y = cy - rb * sn;     // B 上切点
            float b1x = ax + ra * cs, b1y = cy + ra * sn;     // A 下切点
            float b2x = bx + rb * cs, b2y = cy + rb * sn;     // B 下切点
            float pull = Math.min(ra, rb) * (1f - d / (ra + rb)) * 0.9f;
            path.reset();
            path.moveTo(t1x, t1y);
            path.cubicTo(t1x + (t2x - t1x) * 0.5f, t1y - pull,
                    t2x - (t2x - t1x) * 0.5f, t2y - pull, t2x, t2y);
            oval.set(bx - rb, cy - rb, bx + rb, cy + rb);
            path.arcTo(oval, (float) Math.toDegrees(-th), (float) Math.toDegrees(2 * th), false);
            path.cubicTo(t2x - (t2x - t1x) * 0.5f, b2y + pull,
                    t1x + (t2x - t1x) * 0.5f, b1y + pull, b1x, b1y);
            oval.set(ax - ra, cy - ra, ax + ra, cy + ra);
            path.arcTo(oval, (float) Math.toDegrees(th), (float) Math.toDegrees(2 * Math.PI - 2 * th), false);
            path.close();
            cv.drawPath(path, pt);
        }
    }
}