package com.atakmap.plugins.sattracker.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.View;

/**
 * 竖向仰角尺：量程 -20°（底）~ +90°（顶），0° 地平线在偏下约 1/5 处。
 * 顶部黑底青边方框显示实时仰角读数（保留真实值，即使低于 -20° 指针贴底）。
 * 数据来自 SensorHeading.lastEl()，与顶部方位读数框对称。
 */
public class ElevationRulerView extends View {

    private static final double EL_MAX = 90.0;
    private static final double EL_MIN = -20.0;

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint lineDim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint horizon = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pointer = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Rect boxRect = new Rect();
    private final float dp;

    private double elevation = 0;

    public ElevationRulerView(Context c) {
        this(c, null);
    }

    public ElevationRulerView(Context c, AttributeSet a) {
        super(c, a);
        dp = c.getResources().getDisplayMetrics().density;

        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1f * dp);
        line.setColor(0xCC25D9D9);

        lineDim.setStyle(Paint.Style.STROKE);
        lineDim.setStrokeWidth(0.8f * dp);
        lineDim.setColor(0x7725D9D9);

        horizon.setStyle(Paint.Style.STROKE);
        horizon.setStrokeWidth(1.5f * dp);
        horizon.setColor(0xFFFFB74D);

        text.setColor(0xFFB8C2C6);
        text.setTextSize(9f * dp);
        text.setTextAlign(Paint.Align.RIGHT);

        pointer.setStyle(Paint.Style.FILL);
        pointer.setColor(0xFF25D9D9);

        boxBg.setStyle(Paint.Style.FILL);
        boxBg.setColor(0xFF000000);
        boxBorder.setStyle(Paint.Style.STROKE);
        boxBorder.setStrokeWidth(1f * dp);
        boxBorder.setColor(0xFF25D9D9);

        setLayerType(LAYER_TYPE_SOFTWARE, null);
    }

    public void setElevation(double el) {
        this.elevation = el;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float boxH = 22f * dp;
        float topY = boxH + 6f * dp;         // 尺子顶端（留出读数框）
        float bottomY = h - 4f * dp;          // 尺子底端
        float axisX = w * 0.58f;              // 竖轴 X，右侧留给标签
        float scaleH = bottomY - topY;

        // 顶部读数框（黑底青边，样式同方位框）
        boxRect.set((int) (w * 0.06f), 0, (int) (w * 0.94f), (int) boxH);
        canvas.drawRect(boxRect, boxBg);
        canvas.drawRect(boxRect, boxBorder);
        int shown = (int) Math.round(elevation);
        String label = shown + "°";
        Paint num = new Paint(text);
        num.setTextAlign(Paint.Align.CENTER);
        num.setColor(0xFF25D9D9);
        num.setTextSize(11f * dp);
        Paint.FontMetrics fm = num.getFontMetrics();
        float baseline = boxRect.centerY() - (fm.ascent + fm.descent) / 2f;
        canvas.drawText(label, boxRect.centerX(), baseline, num);

        // 地平线下底色区（-20 ~ 0），淡灰提示
        float zeroY = toY(0, topY, scaleH);
        Paint below = new Paint();
        below.setStyle(Paint.Style.FILL);
        below.setColor(0x14FFFFFF);
        canvas.drawRect(axisX - 6f * dp, zeroY, axisX + 6f * dp, bottomY, below);

        // 竖轴
        canvas.drawLine(axisX, topY, axisX, bottomY, line);

        // 刻度：每 10° 一小格，每 30° 一大格，附加 0 与 -20
        for (int a = -20; a <= 90; a += 10) {
            float y = toY(a, topY, scaleH);
            boolean major = (a % 30 == 0) || a == -20;
            float tickLen = major ? 8f * dp : 4f * dp;
            canvas.drawLine(axisX, y, axisX + tickLen, y, major ? line : lineDim);
        }

        // 0° 地平线（琥珀色强调）
        canvas.drawLine(axisX - 3f * dp, zeroY, axisX + 10f * dp, zeroY, horizon);

        // 刻度标签
        int[] marks = {90, 60, 30, 0, -20};
        for (int a : marks) {
            float y = toY(a, topY, scaleH);
            text.setColor(a == 0 ? 0xFFFFB74D : 0xFFB8C2C6);
            canvas.drawText(String.valueOf(a), axisX - 5f * dp, y + 3f * dp, text);
        }

        // 指针：三角贴竖轴，尖端指向当前仰角；超出量程则夹在端点
        double el = elevation;
        if (el > EL_MAX) el = EL_MAX;
        if (el < EL_MIN) el = EL_MIN;
        float py = toY(el, topY, scaleH);
        Path p = new Path();
        p.moveTo(axisX + 2f * dp, py);
        p.lineTo(axisX + 12f * dp, py - 5f * dp);
        p.lineTo(axisX + 12f * dp, py + 5f * dp);
        p.close();
        canvas.drawPath(p, pointer);
    }

    /** 仰角 -> 画布 Y：仰角越大越靠上 */
    private float toY(double el, float topY, float scaleH) {
        double t = (EL_MAX - el) / (EL_MAX - EL_MIN);
        if (t < 0) t = 0;
        if (t > 1) t = 1;
        return topY + (float) t * scaleH;
    }
}
