package com.iqoogt.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * 充电功率曲线。
 *
 * 对应 WebUI 里 canvas 画的那张图，三条线一致：
 *   · 功率（青色，带面积）
 *   · 电池温度（橙色，右轴）
 *   · 剩余电量（绿色，0–100% 全高映射）
 *
 * 比网页版省：数据不换就不重画；抽稀固定 720 点；
 * 渐变色只在高度变化时重建；所有刻度值都是局部变量，不会出现线和面积对不上。
 */
public class ChartView extends View {

    public static class Sample {
        public long t;
        public double pw;
        public double temp = Double.NaN;
        public double soc = Double.NaN;

        public Sample(long t, double pw, double temp, double soc) {
            this.t = t; this.pw = pw; this.temp = temp; this.soc = soc;
        }
    }

    private final List<Sample> data = new ArrayList<>();
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pwLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tpLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint socLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF plot = new RectF();

    private long winStart = 0, winEnd = 0;
    private boolean recMode = false;
    private String hint = "插上充电器，曲线就会长出来";

    private Shader pwShader, socShader;
    private int shaderH = -1;

    public ChartView(Context c) {
        super(c);
        grid.setStyle(Paint.Style.STROKE);
        grid.setStrokeWidth(dp(1));
        grid.setColor(Theme.LINE);
        grid.setPathEffect(new DashPathEffect(new float[]{dp(3), dp(4)}, 0));

        text.setColor(Theme.FG3);
        text.setTextSize(sp(9.5f));

        pwLine.setStyle(Paint.Style.STROKE);
        pwLine.setStrokeWidth(dp(2.2f));
        pwLine.setStrokeCap(Paint.Cap.ROUND);
        pwLine.setStrokeJoin(Paint.Join.ROUND);
        pwLine.setColor(Theme.CYAN);

        tpLine.setStyle(Paint.Style.STROKE);
        tpLine.setStrokeWidth(dp(1.6f));
        tpLine.setStrokeCap(Paint.Cap.ROUND);
        tpLine.setColor(Theme.ORANGE);

        socLine.setStyle(Paint.Style.STROKE);
        socLine.setStrokeWidth(dp(1.7f));
        socLine.setStrokeCap(Paint.Cap.ROUND);
        socLine.setColor(Theme.GREEN);

        fillPaint.setStyle(Paint.Style.FILL);
        dot.setStyle(Paint.Style.FILL);
        glow.setStyle(Paint.Style.STROKE);
        glow.setStrokeWidth(dp(5f));
        glow.setStrokeCap(Paint.Cap.ROUND);
        glow.setStrokeJoin(Paint.Join.ROUND);
        setMinimumHeight((int) dp(140));
    }

    private float dp(float v) { return Theme.dp(getContext(), v); }
    private float sp(float v) { return Theme.sp(getContext(), v); }

    public void setLive(List<Sample> list) {
        recMode = false;
        replace(list);
    }

    public void setRecord(List<Sample> list, long start, long end) {
        recMode = true;
        winStart = start;
        winEnd = end;
        replace(list);
    }

    public void setHint(String h) { hint = h; }

    private void replace(List<Sample> list) {
        data.clear();
        if (list != null) data.addAll(list);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas cv) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        float padL = dp(34), padR = dp(34), padT = dp(18), padB = dp(17);
        plot.set(padL, padT, w - padR, h - padB);
        float iw = plot.width(), ih = plot.height();
        if (iw < 10 || ih < 10) return;

        long now = System.currentTimeMillis();
        long t0, t1;
        if (recMode) {
            t0 = winStart > 0 ? winStart : (data.isEmpty() ? now : data.get(0).t);
            t1 = winEnd > 0 ? winEnd : now;
        } else {
            t0 = now - 120_000L;
            t1 = now;
        }
        if (t1 <= t0) t1 = t0 + 1000;

        /* ---------- 统计 ---------- */
        double maxPw = 0, tMin = 0, tMax = 0;
        boolean hasTemp = false, hasSoc = false;
        double rawMin = Double.MAX_VALUE, rawMax = -Double.MAX_VALUE;
        for (int i = 0; i < data.size(); i++) {
            Sample s = data.get(i);
            if (s.pw > maxPw) maxPw = s.pw;
            if (!Double.isNaN(s.temp)) {
                hasTemp = true;
                if (s.temp < rawMin) rawMin = s.temp;
                if (s.temp > rawMax) rawMax = s.temp;
            }
            if (!Double.isNaN(s.soc)) hasSoc = true;
        }
        float maxV = (float) Math.max(60, Math.ceil(maxPw / 20) * 20);
        if (maxV < 40) maxV = 40;
        if (hasTemp) {
            float mid = (float) ((rawMin + rawMax) / 2);
            tMin = rawMin - 1.5;
            tMax = rawMax + 1.5;
            if (tMax - tMin < 6) { tMin = mid - 3; tMax = mid + 3; }
        } else {
            tMin = 0; tMax = 1;
        }
        final float fMaxV = maxV, fTMin = (float) tMin, fTMax = (float) tMax;

        /* ---------- 网格 + 刻度 ---------- */
        for (int g = 0; g <= 4; g++) {
            float gy = plot.top + ih * g / 4f;
            cv.drawLine(plot.left, gy, plot.right, gy, grid);
            text.setTextAlign(Paint.Align.RIGHT);
            cv.drawText(String.valueOf(Math.round(maxV * (1 - g / 4f))),
                    plot.left - dp(6), gy + dp(3.5f), text);
            if (hasTemp) {
                text.setTextAlign(Paint.Align.LEFT);
                cv.drawText(String.valueOf(Math.round(fTMin + (fTMax - fTMin) * (1 - g / 4f))),
                        plot.right + dp(6), gy + dp(3.5f), text);
            }
        }
        text.setTextAlign(Paint.Align.RIGHT);
        cv.drawText("W", plot.left - dp(6), plot.top - dp(7), text);
        if (hasTemp) {
            text.setTextAlign(Paint.Align.LEFT);
            cv.drawText("℃", plot.right + dp(6), plot.top - dp(7), text);
        }

        if (data.isEmpty()) {
            text.setTextAlign(Paint.Align.CENTER);
            text.setTextSize(sp(12f));
            cv.drawText(hint, plot.centerX(), plot.centerY(), text);
            text.setTextSize(sp(9.5f));
            return;
        }

        /* ---------- 抽稀 ---------- */
        List<Sample> d = data;
        if (d.size() > 720) {
            int step = (int) Math.ceil(d.size() / 720.0);
            List<Sample> th = new ArrayList<>(722);
            for (int i = 0; i < d.size(); i += step) th.add(d.get(i));
            if (th.get(th.size() - 1) != d.get(d.size() - 1)) th.add(d.get(d.size() - 1));
            d = th;
        }

        float span = t1 - t0;
        float[] xs = new float[d.size()];
        for (int i = 0; i < d.size(); i++) {
            xs[i] = plot.left + iw * (d.get(i).t - t0) / span;
        }

        if (pwShader == null || shaderH != h) {
            shaderH = h;
            pwShader = new LinearGradient(0, plot.top, 0, plot.bottom,
                    new int[]{Theme.alpha(Theme.CYAN, 0.34f), Theme.alpha(Theme.CYAN, 0.02f)},
                    new float[]{0f, 1f}, Shader.TileMode.CLAMP);
            socShader = new LinearGradient(0, plot.top, 0, plot.bottom,
                    new int[]{Theme.alpha(Theme.GREEN, 0.15f), Theme.alpha(Theme.GREEN, 0.015f)},
                    new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        }

        cv.save();
        cv.clipRect(plot);   // 窗口外的点不许画到刻度区

        /* ---------- 电量（垫底） ---------- */
        if (hasSoc) {
            fillPaint.setShader(socShader);
            buildArea(d, xs, true, fMaxV, fTMin, fTMax);
            cv.drawPath(path, fillPaint);
            buildLine(d, xs, true, fMaxV, fTMin, fTMax);
            cv.drawPath(path, socLine);
        }

        /* ---------- 温度 ---------- */
        if (hasTemp) {
            buildLine(d, xs, false, fMaxV, fTMin, fTMax);
            cv.drawPath(path, tpLine);
        }

        /* ---------- 功率（最上层） ---------- */
        fillPaint.setShader(pwShader);
        buildArea(d, xs, false, fMaxV, fTMin, fTMax);
        cv.drawPath(path, fillPaint);
        buildLine(d, xs, false, fMaxV, fTMin, fTMax);
        // 先画一层加宽模糊的光晕，功率线像在玻璃上发亮
        glow.setColor(Theme.alpha(Theme.CYAN, 0.30f));
        glow.setMaskFilter(new android.graphics.BlurMaskFilter(
                dp(3.2f), android.graphics.BlurMaskFilter.Blur.NORMAL));
        cv.drawPath(path, glow);
        glow.setMaskFilter(null);
        cv.drawPath(path, pwLine);

        /* ---------- 当前点 ---------- */
        Sample lastS = d.get(d.size() - 1);
        float px = xs[xs.length - 1];
        float py = yPw((float) lastS.pw, fMaxV);
        dot.setStyle(Paint.Style.FILL);
        dot.setColor(Theme.alpha(Theme.CYAN, 0.26f));
        dot.setMaskFilter(new android.graphics.BlurMaskFilter(
                dp(4f), android.graphics.BlurMaskFilter.Blur.NORMAL));
        cv.drawCircle(px, py, dp(8), dot);
        dot.setMaskFilter(null);
        cv.drawCircle(px, py, dp(7), dot);
        dot.setColor(0xFFFFFFFF);
        cv.drawCircle(px, py, dp(3), dot);
        dot.setStyle(Paint.Style.STROKE);
        dot.setStrokeWidth(dp(1.8f));
        dot.setColor(Theme.CYAN);
        cv.drawCircle(px, py, dp(3), dot);
        dot.setStyle(Paint.Style.FILL);
        cv.restore();

        /* ---------- 横轴 ---------- */
        text.setTextSize(sp(9.5f));
        text.setColor(Theme.FG3);
        text.setTextAlign(Paint.Align.LEFT);
        cv.drawText(recMode ? "开始" : "−2min", plot.left, h - dp(4), text);
        text.setTextAlign(Paint.Align.RIGHT);
        cv.drawText(recMode ? "结束" : "现在", plot.right, h - dp(4), text);
    }

    private float yPw(float v, float maxV) {
        float r = Math.max(0, Math.min(1, v / maxV));
        return plot.top + plot.height() * (1 - r);
    }

    private float yTemp(float v, float tMin, float tMax) {
        float r = (v - tMin) / Math.max(0.001f, tMax - tMin);
        return plot.top + plot.height() * (1 - Math.max(0, Math.min(1, r)));
    }

    private float ySoc(float v) {
        float r = Math.max(0, Math.min(100, v)) / 100f;
        return plot.top + plot.height() * (1 - r);
    }

    /** kind: 0=功率 1=温度 2=电量 */
    private float yOf(Sample s, int kind, float maxV, float tMin, float tMax) {
        if (kind == 1) return yTemp((float) s.temp, tMin, tMax);
        if (kind == 2) return ySoc((float) s.soc);
        return yPw((float) s.pw, maxV);
    }

    private boolean hasOf(Sample s, int kind) {
        if (kind == 1) return !Double.isNaN(s.temp);
        if (kind == 2) return !Double.isNaN(s.soc);
        return true;
    }

    private void buildLine(List<Sample> d, float[] xs, boolean soc, float maxV, float tMin, float tMax) {
        int kind = soc ? 2 : 1;
        path.reset();
        boolean started = false;
        float prevX = 0, prevY = 0;
        for (int i = 0; i < d.size(); i++) {
            Sample s = d.get(i);
            if (!hasOf(s, kind)) { started = false; continue; }
            float y = yOf(s, kind, maxV, tMin, tMax);
            float x = xs[i];
            if (!started) {
                path.moveTo(x, y);
                started = true;
            } else {
                path.quadTo(prevX, prevY, (prevX + x) / 2f, (prevY + y) / 2f);
            }
            prevX = x;
            prevY = y;
        }
        if (started) path.lineTo(prevX, prevY);
    }

    private void buildArea(List<Sample> d, float[] xs, boolean soc, float maxV, float tMin, float tMax) {
        int kind = soc ? 2 : 0;
        path.reset();
        boolean started = false;
        float prevX = 0, prevY = 0;
        for (int i = 0; i < d.size(); i++) {
            Sample s = d.get(i);
            if (!hasOf(s, kind)) continue;
            float y = yOf(s, kind, maxV, tMin, tMax);
            float x = xs[i];
            if (!started) {
                path.moveTo(x, plot.bottom);
                path.lineTo(x, y);
                started = true;
            } else {
                path.quadTo(prevX, prevY, (prevX + x) / 2f, (prevY + y) / 2f);
            }
            prevX = x;
            prevY = y;
        }
        if (!started) return;
        path.lineTo(prevX, plot.bottom);
        path.close();
    }
}
