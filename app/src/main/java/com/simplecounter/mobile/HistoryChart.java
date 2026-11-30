package com.simplecounter.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;

final class HistoryChart extends View {
    private static final int AXIS = 0xFF625E77;
    private static final int GRID = 0xFFE7E4F1;
    private static final int[] COLORS = {
            0xFF5639AD, 0xFF167779, 0xFFC15922, 0xFF236DB8,
            0xFFB13365, 0xFF498024, 0xFF9B6D12, 0xFF714D90,
            0xFFC43B3D, 0xFF1F648F, 0xFF94782E, 0xFF458067,
            0xFF874933, 0xFF657A1C, 0xFF4E58BA, 0xFF99613E
    };

    private final HistoryData.Trend trend;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final float density;
    private final float labelSize;
    private final double step;
    private final int intervals;

    HistoryChart(Context context, HistoryData.Trend trend) {
        super(context);
        this.trend = trend;
        density = getResources().getDisplayMetrics().density;
        labelSize = 11 * getResources().getDisplayMetrics().scaledDensity;
        long peak = 0;
        for (HistoryData.Series line : trend.series) {
            for (long value : line.points) {
                peak = Math.max(peak, value);
            }
        }
        double target = Math.max(1, peak / 4.0);
        double magnitude = Math.pow(10.0, Math.floor(Math.log10(target)));
        double factor = target / magnitude;
        step = magnitude * (factor <= 1 ? 1 : factor <= 2 ? 2 : factor <= 5 ? 5 : 10);
        intervals = Math.max(1, (int) Math.ceil(peak / step));
        setContentDescription(trend.title + "折线图");
    }

    static int seriesColor(int index) {
        if (index < COLORS.length) {
            return COLORS[index];
        }
        return Color.HSVToColor(new float[] {(index * 137.508f) % 360f, 0.68f, 0.58f});
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        paint.setTextSize(labelSize);
        paint.setStyle(Paint.Style.FILL);
        float left = Math.max(30 * density, paint.measureText(yLabel(intervals)) + 10 * density);
        float right = getWidth() - 12 * density;
        float top = 12 * density;
        float bottom = getHeight() - labelSize - 12 * density;
        if (left >= right || top >= bottom) {
            return;
        }
        float plotWidth = right - left;
        float plotHeight = bottom - top;
        drawAxes(canvas, left, right, top, bottom);

        int slots = trend.labels.size();
        double maximum = step * intervals;
        paint.setStrokeWidth(2 * density);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        for (HistoryData.Series line : trend.series) {
            if (line.points.length == 0) {
                continue;
            }
            path.rewind();
            float firstY = bottom - (float) (line.points[0] / maximum) * plotHeight;
            path.moveTo(xAt(0, slots, left, plotWidth), firstY);
            for (int i = 1; i < line.points.length; i++) {
                float y = bottom - (float) (line.points[i] / maximum) * plotHeight;
                path.lineTo(xAt(i, slots, left, plotWidth), y);
            }
            paint.setColor(seriesColor(line.colorIndex));
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawPath(path, paint);
            paint.setStyle(Paint.Style.FILL);
            if (line.points.length <= 32) {
                for (int i = 0; i < line.points.length; i++) {
                    float y = bottom - (float) (line.points[i] / maximum) * plotHeight;
                    canvas.drawCircle(xAt(i, slots, left, plotWidth), y, 2.5f * density, paint);
                }
            }
        }
    }

    private void drawAxes(Canvas canvas, float left, float right, float top, float bottom) {
        paint.setStrokeWidth(density);
        paint.setTextAlign(Paint.Align.RIGHT);
        for (int tick = 0; tick <= intervals; tick++) {
            float y = bottom - (bottom - top) * tick / intervals;
            paint.setColor(GRID);
            canvas.drawLine(left, y, right, y, paint);
            paint.setColor(AXIS);
            canvas.drawText(yLabel(tick), left - 7 * density, y + labelSize * 0.34f, paint);
        }

        float width = right - left;
        float labelWidth = 0;
        for (String label : trend.labels) {
            labelWidth = Math.max(labelWidth, paint.measureText(label));
        }
        int slots = trend.labels.size();
        int shown = Math.min(slots, Math.max(2, (int) (width / (labelWidth + 12 * density))));
        paint.setColor(AXIS);
        paint.setTextAlign(Paint.Align.CENTER);
        for (int tick = 0; tick < shown; tick++) {
            int point = shown == 1 ? 0 : Math.round((float) tick * (slots - 1) / (shown - 1));
            String label = trend.labels.get(point);
            float half = paint.measureText(label) / 2;
            float x = Math.min(getWidth() - half, Math.max(half, xAt(point, slots, left, width)));
            canvas.drawText(label, x, bottom + labelSize + 6 * density, paint);
        }
    }

    private String yLabel(int tick) {
        return Long.toString(Math.round(tick * step));
    }

    private float xAt(int point, int slots, float left, float width) {
        return slots == 1 ? left + width / 2 : left + width * point / (slots - 1);
    }
}
