package com.xuehua.iqoocharge;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/** 最近两分钟的单线功率曲线，样式对齐旧模块 WebUI。 */
final class PowerChartView extends View {
    private static final int MAX_POINTS = 120;
    private final List<Float> values = new ArrayList<>();
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint halo = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    PowerChartView(Context c) {
        super(c);
        grid.setColor(0x18FFFFFF);
        grid.setStrokeWidth(Ui.dp(c, 1));
        line.setColor(0xFF7FD4E8);
        line.setStrokeWidth(Ui.dp(c, 2.4f));
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        text.setColor(Ui.DIM);
        text.setTextSize(Ui.sp(c, 9.5f));
        dot.setColor(0xFFF7F0DA);
        halo.setColor(0x1A7FD4E8);
    }

    void add(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v) || v < 0) v = 0;
        values.add(v);
        while (values.size() > MAX_POINTS) values.remove(0);
        invalidate();
    }

    void reset() {
        values.clear();
        invalidate();
    }

    float latest() {
        return values.isEmpty() ? 0f : values.get(values.size() - 1);
    }

    float max() {
        float max = 0;
        for (Float v : values) max = Math.max(max, v);
        return max;
    }

    float avg() {
        if (values.isEmpty()) return 0;
        float sum = 0;
        for (Float v : values) sum += v;
        return sum / values.size();
    }

    private float xAt(int i, float pn, float padL, float iw) {
        return padL + iw * (MAX_POINTS - pn + i) / (MAX_POINTS - 1f);
    }

    private float yAt(float v, float maxV, float padT, float ih) {
        return padT + ih * (1 - Math.max(0, Math.min(maxV, v)) / maxV);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float padL = Ui.dp(getContext(), 30);
        float padR = Ui.dp(getContext(), 10);
        float padT = Ui.dp(getContext(), 12);
        float padB = Ui.dp(getContext(), 22);
        float iw = Math.max(10, w - padL - padR);
        float ih = Math.max(10, h - padT - padB);

        float maxV = 40f;
        for (Float v : values) maxV = Math.max(maxV, v);
        maxV = (float) (Math.ceil(maxV / 20.0) * 20.0);
        if (maxV < 40f) maxV = 40f;

        text.setTextAlign(Paint.Align.RIGHT);
        for (int g = 0; g <= 4; g++) {
            float y = padT + ih * g / 4f;
            canvas.drawLine(padL, y, padL + iw, y, grid);
            canvas.drawText(String.valueOf(Math.round(maxV * (1 - g / 4f))),
                    padL - Ui.dp(getContext(), 6), y, text);
        }

        if (values.isEmpty()) {
            text.setTextAlign(Paint.Align.CENTER);
            text.setColor(Ui.DIM);
            String empty = "插上充电器，曲线就会长出来";
            canvas.drawText(empty, padL + iw / 2f, padT + ih / 2f, text);
            return;
        }

        float pn = values.size();

        path.reset();
        for (int i = 0; i < values.size(); i++) {
            float x = xAt(i, pn, padL, iw);
            float y = yAt(values.get(i), maxV, padT, ih);
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        canvas.drawPath(path, line);

        int lastIdx = values.size() - 1;
        float lastX = xAt(lastIdx, pn, padL, iw);
        float lastY = yAt(values.get(lastIdx), maxV, padT, ih);
        canvas.drawCircle(lastX, lastY, Ui.dp(getContext(), 6.5f), halo);
        canvas.drawCircle(lastX, lastY, Ui.dp(getContext(), 3), dot);
        line.setStyle(Paint.Style.STROKE);
        canvas.drawCircle(lastX, lastY, Ui.dp(getContext(), 3), line);

        text.setTextAlign(Paint.Align.LEFT);
        canvas.drawText("−2min", padL, h - Ui.dp(getContext(), 6), text);
        text.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText("现在", padL + iw, h - Ui.dp(getContext(), 6), text);
    }
}
