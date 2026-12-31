package com.atakmap.plugins.sattracker.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

/**
 * 天空图上方的整行活动方位尺：刻度条随设备方位滚动，中央指针固定指向当前方位。
 * 数据来自 SensorHeading.lastAz()，方位单位度、0=北、顺时针增大。
 */
public class CompassRulerView extends View {

    /** 可见角度范围（度），整行更宽，放大范围以保持与原标题栏相近的刻度密度 */
    private static final double SPAN = 240.0;

    private final Paint tickMajor = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickMinor = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pointer = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;

    private double heading = 0;

    public CompassRulerView(Context c) {
        this(c, null);
    }

    public CompassRulerView(Context c, AttributeSet a) {
        super(c, a);
        dp = c.getResources().getDisplayMetrics().density;

        bg.setStyle(Paint.Style.FILL);
        bg.setColor(0x22000000);

        tickMajor.setStyle(Paint.Style.STROKE);
        tickMajor.setStrokeWidth(1.2f * dp);
        tickMajor.setColor(0xCC25D9D9);

        tickMinor.setStyle(Paint.Style.STROKE);
        tickMinor.setStrokeWidth(0.8f * dp);
        tickMinor.setColor(0x7725D9D9);

        text.setColor(0xFFB8C2C6);
        text.setTextSize(9f * dp);
        text.setTextAlign(Paint.Align.CENTER);

        pointer.setStyle(Paint.Style.FILL);
        pointer.setColor(0xFF25D9D9);

        setLayerType(LAYER_TYPE_SOFTWARE, null);
    }

    public void setHeading(double az) {
        this.heading = az;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        canvas.drawRoundRect(0, 0, w, h, 3f * dp, 3f * dp, bg);

        float cx = w / 2f;
        float baseY = h - 2f * dp;
        float pxPerDeg = (float) (w / SPAN);

        double start = heading - SPAN / 2;
        double end = heading + SPAN / 2;
        int first = (int) (Math.floor(start / 5.0) * 5);
        for (int a = first; a <= end + 5; a += 5) {
            int norm = ((a % 360) + 360) % 360;
            boolean major = norm % 30 == 0;
            float x = cx + (float) ((a - heading) * pxPerDeg);
            if (x < 2f || x > w - 2f) continue;

            float len = major ? h * 0.32f : h * 0.15f;
            canvas.drawLine(x, baseY, x, baseY - len, major ? tickMajor : tickMinor);

            if (major) {
                String t;
                if (norm == 0) t = "N";
                else if (norm == 90) t = "E";
                else if (norm == 180) t = "S";
                else if (norm == 270) t = "W";
                else t = String.valueOf(norm);
                canvas.drawText(t, x, h * 0.42f, text);
            }
        }

        // 中央固定指针（倒三角，尖端落在刻度基线；尺寸随条高缩放）
        float ptrHalfW = Math.min(5f * dp, h * 0.22f);
        float ptrH = h * 0.5f;
        Path p = new Path();
        p.moveTo(cx, baseY + 1f * dp);
        p.lineTo(cx - ptrHalfW, baseY - ptrH);
        p.lineTo(cx + ptrHalfW, baseY - ptrH);
        p.close();
        canvas.drawPath(p, pointer);
    }
}
