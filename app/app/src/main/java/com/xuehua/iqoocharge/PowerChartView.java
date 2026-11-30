package com.xuehua.iqoocharge;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.view.View;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 最近两分钟的功率曲线，纯 Canvas 绘制。 */
final class PowerChartView extends View {
    private static final int MAX_POINTS = 100;
    private final List<Float> values = new ArrayList<>();
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Path fillPath = new Path();

    PowerChartView(Context c) {
        super(c);
        grid.setColor(0x18FFFFFF);
        grid.setStrokeWidth(Ui.dp(c, 1));
        line.setColor(Ui.GREEN);
        line.setStrokeWidth(Ui.dp(c, 2.2f));
        line.setStrokeCap(Paint.Cap.ROUND);
        line.setStrokeJoin(Paint.Join.ROUND);
        text.setColor(Ui.DIM);
        text.setTextSize(Ui.sp(c, 9.5f));
        dot.setColor(Ui.GREEN);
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

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        float left = Ui.dp(getContext(), 2);
        float right = w - Ui.dp(getContext(), 2);
        float top = Ui.dp(getContext(), 8);
        float bottom = h - Ui.dp(getContext(), 18);

        for (int i = 0; i < 3; i++) {
            float y = top + (bottom - top) * i / 2f;
            canvas.drawLine(left, y, right, y, grid);
        }
        canvas.drawText("−2min", left, h - Ui.dp(getContext(), 3), text);
        String now = "现在";
        canvas.drawText(now, right - text.measureText(now), h - Ui.dp(getContext(), 3), text);

        if (values.size() < 2) {
            String empty = "等待充电数据…";
            text.setColor(Ui.DIM);
            canvas.drawText(empty, (w - text.measureText(empty)) / 2f,
                    (top + bottom) / 2f, text);
            return;
        }

        float max = 20f;
        for (Float v : values) max = Math.max(max, v);
        max = (float) (Math.ceil(max / 10.0) * 10.0);
        if (max < 60f) max = 60f;

        path.reset();
        fillPath.reset();
        float step = (right - left) / Math.max(1, values.size() - 1);
        for (int i = 0; i < values.size(); i++) {
            float x = left + step * i;
            float y = bottom - (bottom - top) * Math.min(1f, values.get(i) / max);
            if (i == 0) {
                path.moveTo(x, y);
                fillPath.moveTo(x, bottom);
                fillPath.lineTo(x, y);
            } else {
                path.lineTo(x, y);
                fillPath.lineTo(x, y);
            }
        }
        float lastX = left + step * (values.size() - 1);
        fillPath.lineTo(lastX, bottom);
        fillPath.close();

        fill.setShader(new LinearGradient(0, top, 0, bottom,
                0x557FBF9A, 0x007FBF9A, Shader.TileMode.CLAMP));
        canvas.drawPath(fillPath, fill);
        canvas.drawPath(path, line);
        canvas.drawCircle(lastX, bottom - (bottom - top) * Math.min(1f,
                values.get(values.size() - 1) / max), Ui.dp(getContext(), 3.2f), dot);
    }
}
