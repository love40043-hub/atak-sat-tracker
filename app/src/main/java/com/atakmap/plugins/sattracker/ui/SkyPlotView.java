package com.atakmap.plugins.sattracker.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

import com.atakmap.plugins.sattracker.core.SatEntry;
import com.atakmap.plugins.sattracker.core.SatState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 极坐标天空图。
 *
 * 约定：圆心 = 设备正上方（天顶 90°），最外圈 = 地平线 0°，
 * 换算 r = (90 - el) / 90 * R。方位角决定角度，仰角决定半径。
 *
 * 两种朝向：北向上（N 固定在上）与设备朝上（整图随设备航向旋转）。
 */
public class SkyPlotView extends View {

    public static final int COLOR_CYAN = 0xFF25D9D9;
    public static final int COLOR_GREEN = 0xFF3DDC84;
    public static final int COLOR_GRAY = 0xFF7A8288;
    public static final int COLOR_DIM = 0xFF3A4247;

    private static final int TRAIL_MAX = 30;

    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringDim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tick = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint satPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trailPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cross = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tolPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint belowLabel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sideText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sideBg = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** 侧边信息：星历年龄 + 跟踪数 + 焦点星的激活频率档 */
    private String sideAge = "";
    private String sideCount = "";
    private String sideFreq = "";
    private boolean sideWarn = false;

    private List<SatEntry> sats = new ArrayList<>();
    private final Map<Integer, ArrayDeque<double[]>> trails = new HashMap<>();

    private boolean deviceUp = false;
    private double headingDeg = 0;
    private double pointAz = 0;
    private double pointEl = 90;
    private boolean hasPointing = false;
    private double toleranceDeg = 5.0;

    private double lastOffAxis = Double.NaN;
    private boolean lastAligned = false;

    private final float dp;

    public SkyPlotView(Context c) {
        this(c, null);
    }

    public SkyPlotView(Context c, AttributeSet a) {
        super(c, a);
        dp = c.getResources().getDisplayMetrics().density;

        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(1.6f * dp);
        ring.setColor(COLOR_CYAN);

        ringDim.setStyle(Paint.Style.STROKE);
        ringDim.setStrokeWidth(1.0f * dp);
        ringDim.setColor(0x5525D9D9);

        tick.setStyle(Paint.Style.STROKE);
        tick.setStrokeWidth(1.0f * dp);
        tick.setColor(0x8825D9D9);

        label.setColor(0xFFB8C2C6);
        label.setTextSize(10f * dp);
        label.setTextAlign(Paint.Align.CENTER);
        label.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL));

        trailPaint.setStyle(Paint.Style.STROKE);
        trailPaint.setStrokeWidth(1.2f * dp);
        trailPaint.setColor(0x6625D9D9);

        cross.setStyle(Paint.Style.STROKE);
        cross.setStrokeWidth(1.4f * dp);
        cross.setColor(COLOR_CYAN);

        tolPaint.setStyle(Paint.Style.STROKE);
        tolPaint.setStrokeWidth(1.2f * dp);
        tolPaint.setColor(0xAA7A8288);

        fill.setStyle(Paint.Style.FILL);

        belowLabel.setColor(0xFF9AA3A8);   // 灰色提示，不抢眼
        belowLabel.setTextSize(10f * dp);
        belowLabel.setTextAlign(Paint.Align.CENTER);

        // 侧边信息：沿用原来的 10dp 常规字体，只加半透明底垫防遮挡
        sideText.setTextSize(10f * dp);
        sideText.setTextAlign(Paint.Align.LEFT);

        sideBg.setStyle(Paint.Style.FILL);
        sideBg.setColor(0x990E1417);   // 半透明深底，压住底下的圆环/刻度

        // 不用硬件层，避免 ATAK 的 Pane 里出现采样错位
        setLayerType(LAYER_TYPE_SOFTWARE, null);
    }

    public void setSats(List<SatEntry> list) {
        this.sats = list == null ? new ArrayList<>() : list;
    }

    public void setMode(boolean deviceUp) {
        this.deviceUp = deviceUp;
    }

    public boolean isDeviceUp() {
        return deviceUp;
    }

    public void setPointing(double azDeg, double elDeg, boolean valid) {
        this.pointAz = azDeg;
        this.pointEl = elDeg;
        this.hasPointing = valid;
    }

    public void setHeading(double headingDeg) {
        this.headingDeg = headingDeg;
    }

    public void setTolerance(double deg) {
        this.toleranceDeg = deg;
    }

    /** 侧边信息（星历年龄、跟踪数），在圆环两侧空白处绘制。warn=true 用琥珀色。 */
    public void setSideInfo(String age, String count, boolean warn) {
        setSideInfo(age, count, "", warn);
    }

    /** 三行版：多出的一行显示焦点星当前激活的频率档（没有档案时传空串）。 */
    public void setSideInfo(String age, String count, String freq, boolean warn) {
        this.sideAge = age == null ? "" : age;
        this.sideCount = count == null ? "" : count;
        this.sideFreq = freq == null ? "" : freq;
        this.sideWarn = warn;
    }

    public double lastOffAxisDeg() {
        return lastOffAxis;
    }

    public boolean lastAligned() {
        return lastAligned;
    }

    /** 清空尾迹，切卫星或切模式时调用 */
    public void clearTrails() {
        trails.clear();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);

        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;

        float cx = w / 2f;
        float cy = h / 2f;
        // 留出方位字母的空间：N/S 画在 rMax+9dp，若占满高度会被裁掉
        float rMax = Math.min(w, h) * 0.40f - 4 * dp;

        // 圆环：0 / 30 / 60 仰角
        canvas.drawCircle(cx, cy, rMax, ring);
        canvas.drawCircle(cx, cy, rMax * (60f / 90f), ringDim);
        canvas.drawCircle(cx, cy, rMax * (30f / 90f), ringDim);

        // 方位刻度
        double rot = deviceUp ? headingDeg : 0;
        for (int a = 0; a < 360; a += 30) {
            double screenDeg = a - rot;
            double rad = Math.toRadians(screenDeg);
            float x1 = (float) (cx + Math.sin(rad) * rMax);
            float y1 = (float) (cy - Math.cos(rad) * rMax);
            float x2 = (float) (cx + Math.sin(rad) * (rMax - 6 * dp));
            float y2 = (float) (cy - Math.cos(rad) * (rMax - 6 * dp));
            canvas.drawLine(x1, y1, x2, y2, tick);

            if (a % 90 == 0) {
                String t = a == 0 ? "N" : a == 90 ? "E" : a == 180 ? "S" : "W";
                float lx = (float) (cx + Math.sin(rad) * (rMax + 9 * dp));
                float ly = (float) (cy - Math.cos(rad) * (rMax + 9 * dp));
                canvas.drawText(t, lx, ly + 4 * dp, label);
            }
        }

        // 圆心：设备
        fill.setColor(COLOR_CYAN);
        canvas.drawRect(cx - 3 * dp, cy - 3 * dp, cx + 3 * dp, cy + 3 * dp, fill);

        // 设备指向：十字 + 容差圈
        if (hasPointing) {
            double rp = rMax * clamp((90 - pointEl) / 90.0);
            double rad = Math.toRadians(pointAz - rot);
            float px = (float) (cx + Math.sin(rad) * rp);
            float py = (float) (cy - Math.cos(rad) * rp);

            int c = lastAligned ? COLOR_GREEN : COLOR_CYAN;
            cross.setColor(c);
            float s = 7 * dp;
            canvas.drawLine(px - s, py, px + s, py, cross);
            canvas.drawLine(px, py - s, px, py + s, cross);

            tolPaint.setColor(lastAligned ? 0xAA3DDC84 : 0x667A8288);
            canvas.drawCircle(px, py, (float) (rMax * toleranceDeg / 90.0), tolPaint);
        }

        // 卫星点与尾迹
        float bestOffAxis = Float.MAX_VALUE;
        boolean anyAligned = false;
        boolean anyBelowHorizon = false;

        boolean stationDataUnavailable = false;
        for (SatEntry e : sats) {
            SatState s = e.state;
            if (s == null) continue;
            // 无观测点：站心量是 NaN，天空图是站心视图，没有 az/el 就无从画，
            // 跳过并提示，避免 NaN 坐标画出错位/尾迹。
            if (!Double.isFinite(s.el) || !Double.isFinite(s.az)) {
                stationDataUnavailable = true;
                continue;
            }
            if (s.el <= 0) anyBelowHorizon = true;

            double el = Math.max(-5.0, Math.min(90.0, s.el));
            double r = rMax * clamp((90 - el) / 90.0);
            double rad = Math.toRadians(s.az - rot);
            float x = (float) (cx + Math.sin(rad) * r);
            float y = (float) (cy - Math.cos(rad) * r);

            // 尾迹
            ArrayDeque<double[]> q = trails.get(e.catnum);
            if (q == null) {
                q = new ArrayDeque<>();
                trails.put(e.catnum, q);
            }
            double[] last = q.peekLast();
            if (last == null || Math.abs(last[0] - s.az) > 0.05 || Math.abs(last[1] - s.el) > 0.05) {
                q.addLast(new double[]{s.az, s.el});
                while (q.size() > TRAIL_MAX) q.removeFirst();
            }
            if (q.size() > 1) {
                Path path = new Path();
                boolean first = true;
                for (double[] p : q) {
                    double rr = rMax * clamp((90 - Math.max(-5, Math.min(90, p[1]))) / 90.0);
                    double aa = Math.toRadians(p[0] - rot);
                    float xx = (float) (cx + Math.sin(aa) * rr);
                    float yy = (float) (cy - Math.cos(aa) * rr);
                    if (first) {
                        path.moveTo(xx, yy);
                        first = false;
                    } else {
                        path.lineTo(xx, yy);
                    }
                }
                canvas.drawPath(path, trailPaint);
            }

            // 对准判定
            boolean aligned = false;
            double off = Double.NaN;
            if (hasPointing) {
                off = Geo.angle(pointAz, pointEl, s.az, s.el);
                aligned = off <= toleranceDeg;
            }

            int color;
            if (s.el <= 0) color = COLOR_DIM;
            else if (aligned) color = COLOR_GREEN;
            else color = COLOR_CYAN;

            satPaint.setColor(color);
            canvas.drawCircle(x, y, (aligned ? 4.5f : 3.2f) * dp, satPaint);

            if (aligned) {
                satPaint.setStyle(Paint.Style.STROKE);
                satPaint.setStrokeWidth(1.5f * dp);
                canvas.drawCircle(x, y, 7.5f * dp, satPaint);
                satPaint.setStyle(Paint.Style.FILL);
            }

            if (off < bestOffAxis && e.tracked) {
                bestOffAxis = (float) off;
                lastOffAxis = off;
                lastAligned = aligned;
                anyAligned |= aligned;
            }
        }

        if (!hasPointing) {
            lastOffAxis = Double.NaN;
            lastAligned = false;
        } else if (bestOffAxis == Float.MAX_VALUE) {
            lastAligned = false;
        }
        lastAligned = anyAligned;

        // 焦点星在地平线下时在圆心下方给一行醒目的提示
        // （此时卫星点被钉在圆环边缘且压暗，光看点容易以为插件没数据）
        if (stationDataUnavailable) {
            canvas.drawText("未定位 · 无方位/仰角", cx, cy - 26 * dp, belowLabel);
        } else if (anyBelowHorizon) {
            canvas.drawText("在地平线下", cx, cy + 22 * dp, belowLabel);
        }

        // 侧边信息：星历年龄 + 跟踪数 + 当前频率档，统一放天空图左上角。
        // 字号 12dp 加粗 + 半透明圆角底垫，确保与方位刻度/卫星尾迹重叠时也清晰可读。
        List<String> lines = new ArrayList<>();
        if (!sideAge.isEmpty()) lines.add(sideAge);
        if (!sideCount.isEmpty()) lines.add(sideCount);
        if (!sideFreq.isEmpty()) lines.add(sideFreq);
        String[] info = lines.toArray(new String[0]);
        float lineH = 15f * dp;
        sideText.setColor(sideWarn ? 0xFFFFB74D : 0xFF8A9299);
        sideText.setTextAlign(Paint.Align.LEFT);
        float x = 6f * dp;
        float firstBaseline = 21f * dp;

        float maxW = 0f;
        for (String ln : info) {
            if (!ln.isEmpty()) maxW = Math.max(maxW, sideText.measureText(ln));
        }
        if (maxW > 0f) {
            float pad = 5f * dp;
            canvas.drawRoundRect(
                    x - pad, firstBaseline - 13f * dp,
                    x + maxW + pad, firstBaseline + lineH * (info.length - 1) + 1f * dp,
                    5f * dp, 5f * dp, sideBg);
        }
        float y = firstBaseline;
        for (String ln : info) {
            if (!ln.isEmpty()) canvas.drawText(ln, x, y, sideText);
            y += lineH;
        }
    }

    private static double clamp(double v) {
        return v < 0 ? 0 : (v > 1 ? 1 : v);
    }

    /** 角度差工具，避免为一个小函数单开文件。 */
    static final class Geo {
        static double angle(double az1, double el1, double az2, double el2) {
            double a1 = Math.toRadians(az1);
            double e1 = Math.toRadians(el1);
            double a2 = Math.toRadians(az2);
            double e2 = Math.toRadians(el2);
            double cos = Math.sin(e1) * Math.sin(e2)
                    + Math.cos(e1) * Math.cos(e2) * Math.cos(a1 - a2);
            return Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0, cos))));
        }
    }

    public String describe() {
        if (!hasPointing) return "未举起";
        return String.format(Locale.US, "%.1f°", lastOffAxis);
    }

    /** 供布局预览时给个占位，避免空 View 没有尺寸 */
    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        int w = getMeasuredWidth();
        int h = getMeasuredHeight();
        int size = Math.min(w, h);
        if (size <= 0) size = (int) (200 * dp);
        RectF ignored = new RectF(0, 0, w, h);
        if (ignored.isEmpty()) setMeasuredDimension(size, size);
    }
}