package com.atakmap.plugins.sattracker.atak;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Typeface;
import android.util.Log;

import com.atakmap.coremap.maps.assets.Icon;

import java.io.File;
import java.io.FileOutputStream;

import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Marker;
import com.atakmap.android.maps.Polyline;
import com.atakmap.android.maps.Shape;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.atakmap.plugins.sattracker.core.GeoCircle;
import com.atakmap.plugins.sattracker.core.SatEntry;
import com.atakmap.plugins.sattracker.core.SatLab;
import com.atakmap.plugins.sattracker.core.SatPalette;
import com.atakmap.plugins.sattracker.core.SatState;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 地图图层：星下点标记 + 整圈轨迹 + 双层覆盖圈。
 *
 * 轨迹用 Polyline：已过段实线、未来段虚线；覆盖圈用闭合 Polyline 加填充。
 * 跨 180° 经线的断段在 SatLab 里完成，这里只负责画。
 */
public class SatMapLayer {

    private SatPalette palette = SatPalette.DARK;

    private final MapView mapView;
    private final SatLab lab = SatLab.get();

    private final Map<Integer, Marker> markers = new HashMap<>();
    private final Map<String, DotIcon> iconCache = new HashMap<>();
    private final List<Shape> trackGraphics = new ArrayList<>();
    private final List<Shape> footprintGraphics = new ArrayList<>();

    private long lastGeometryMs = 0;
    /** 当前焦点卫星（画整圈的那颗）；面板关闭后后台刷新沿用这个选择 */
    private int focusCatnum = -1;

    public SatMapLayer(MapView mapView) {
        this.mapView = mapView;
    }

    /** 后台线程调用，切回 UI 线程更新标记。 */
    public void updateMarkersOnUi(final List<SatEntry> list, final long nowMs) {
        mapView.post(() -> updateMarkers(list, nowMs));
    }

    /** 后台线程调用：标记 + 覆盖圈（可选连同轨迹）一起刷新。 */
    public void updateAllOnUi(final List<SatEntry> list, final long nowMs, final boolean withTracks) {
        mapView.post(() -> {
            updateMarkers(list, nowMs);
            updateFootprints(list, nowMs);
            if (withTracks) updateTracks(list, null, nowMs);
        });
    }

    /** 更新标记位置，关键量写入 Marker 元数据，便于其它插件或网关读取。 */
    public void updateMarkers(List<SatEntry> list, long nowMs) {
        for (SatEntry e : new ArrayList<>(list)) {
            SatState s = e.state;
            if (s == null) continue;

            Marker m = markers.get(e.catnum);
            if (m == null) {
                m = createMarker(e, s);
                markers.put(e.catnum, m);
                mapView.getRootGroup().addItem(m);
            }
            m.setPoint(new GeoPoint(s.lat, s.lon, s.altKm * 1000.0));
            m.setVisible(e.tracked && e.showOnMap);
            m.setMetaString("callsign", e.name);
            m.setMetaString("__sat_az", fmt(s.az));
            m.setMetaString("__sat_el", fmt(s.el));
            m.setMetaString("__sat_range", fmt(s.rangeKm));
            m.setMetaString("__sat_sunlit", s.sunlit ? "1" : "0");
            m.setMetaString("__sat_tleage", String.format(Locale.US, "%.1f", e.tleAgeDays(nowMs)));
            // 高度/速度原先只在 createMarker 写一次，之后一直停在首帧数值；
            // 与 az/el/range 一样每次刷新都写，外部插件或网关读到的才是当前值。
            m.setMetaString("__sat_alt", fmt(s.altKm));
            m.setMetaString("__sat_vel", fmt(s.speedKmS));
        }
    }

    private Marker createMarker(SatEntry e, SatState s) {
        Marker m = new Marker(new GeoPoint(s.lat, s.lon, s.altKm * 1000.0), "a-u-G");
        m.setMetaString("uid", "SAT-" + e.catnum);
        m.setMetaString("callsign", e.name);
        m.setTitle(e.name);
        m.setMetaBoolean("nevercot", true);
        m.setMetaString("how", "h-e");
        m.setMetaString("__sat_name", e.name);
        m.setMetaString("__sat_catnr", String.valueOf(e.catnum));
        m.setMetaString("__sat_alt", fmt(s.altKm));
        m.setMetaString("__sat_vel", fmt(s.speedKmS));
        applyMarkerIcon(m, e.name);
        return m;
    }

    /**
     * 星下点标记：实心圆点 + 上方卫星名，合成一张图当图标。
     *
     * ATAK 的图标只认文件 URI，所以整张图（名称 + 圆点）画好后落成 PNG 缓存复用；
     * 锚点放在圆点中心，保证卫星位置对准圆心、名称压在圆点上方。
     */
    private void applyMarkerIcon(Marker m, String name) {
        try {
            DotIcon ic = icon(name, palette.marker,
                    mapView.getResources().getDisplayMetrics().density);
            if (ic == null) return;
            Icon icon = new Icon.Builder()
                    .setImageUri(Icon.STATE_DEFAULT, "file://" + ic.file.getAbsolutePath())
                    .setSize(ic.w, ic.h)
                    .setAnchor(ic.ax, ic.ay)
                    .build();
            m.setIcon(icon);
            m.setIconVisibility(Marker.ICON_VISIBLE);
        } catch (Throwable t) {
            Log.w("SatTracker", "sat icon failed", t);
        }
    }

    /**
     * 画卫星图标：assets/sat_icon.png（已抠掉白底，单色 + alpha）。
     * 用 SRC_IN 着色，深底亮青 / 浅底深青，和轨迹、名称同色。
     */
    private boolean drawSatIcon(Canvas c, int w, int h, int size, int color) {
        Bitmap src = satIcon();
        if (src == null) return false;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        p.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
        float half = size / 2f;
        android.graphics.RectF dst = new android.graphics.RectF(
                w / 2f - half, h - size, w / 2f + half, h);
        c.drawBitmap(src, null, dst, p);
        return true;
    }

    private Bitmap satIcon;

    private Bitmap satIcon() {
        if (satIcon != null) return satIcon;
        try {
            android.content.Context pc = SatTrackerLifecycle.context(mapView.getContext());
            java.io.InputStream in = pc.getAssets().open("sat_icon.png");
            try {
                satIcon = android.graphics.BitmapFactory.decodeStream(in);
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            Log.w("SatTracker", "sat_icon.png 读取失败", t);
        }
        return satIcon;
    }

    private static final class DotIcon {
        final File file;
        final int w, h, ax, ay;

        DotIcon(File file, int w, int h, int ax, int ay) {
            this.file = file;
            this.w = w;
            this.h = h;
            this.ax = ax;
            this.ay = ay;
        }
    }

    private DotIcon icon(String name, int color, float density) {
        String label = name == null ? "" : name.trim();
        if (label.length() > 14) label = label.substring(0, 14);
        final String key = color + "|" + label + "|" + Math.round(density * 100);
        DotIcon cached = iconCache.get(key);
        if (cached != null) return cached;

        try {
            File dir = new File(mapView.getContext().getFilesDir(), "sattracker/icons");
            if (!dir.exists() && !dir.mkdirs()) return null;

            final int dot = Math.round(20 * density);

            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setTextSize(11 * density);
            tp.setTextAlign(Paint.Align.CENTER);
            tp.setTypeface(Typeface.DEFAULT_BOLD);
            Paint.FontMetrics fm = tp.getFontMetrics();
            int textH = Math.round(fm.descent - fm.ascent);
            int textW = Math.round(tp.measureText(label));
            int gap = Math.round(3 * density);

            int w = Math.max(dot + 4, textW + 6);
            int h = textH + gap + dot + 2;
            int ax = w / 2;
            int ay = h - dot / 2;            // 图标中心

            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);

            float baseline = -fm.ascent;
            Paint halo = new Paint(tp);
            halo.setStyle(Paint.Style.STROKE);
            halo.setStrokeWidth(Math.max(2f, 2.2f * density));
            halo.setColor(palette == SatPalette.LIGHT ? 0xE6FFFFFF : 0xCC000000);
            c.drawText(label, w / 2f, baseline, halo);

            Paint fill = new Paint(tp);
            fill.setColor(color);
            c.drawText(label, w / 2f, baseline, fill);

            if (!drawSatIcon(c, w, h, dot, color)) {
                // 图标资源没取到就退回实心圆点
                Paint dp = new Paint(Paint.ANTI_ALIAS_FLAG);
                dp.setStyle(Paint.Style.FILL);
                dp.setColor(color);
                c.drawCircle(w / 2f, ay, dot / 2f - Math.max(1f, dot / 16f), dp);
            }

            File out = new File(dir, "ic_" + Integer.toHexString(key.hashCode()) + ".png");
            FileOutputStream fo = new FileOutputStream(out);
            try {
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fo);
            } finally {
                fo.close();
            }
            bmp.recycle();

            DotIcon ic = new DotIcon(out, w, h, ax, ay);
            iconCache.put(key, ic);
            return ic;
        } catch (Throwable t) {
            return null;
        }
    }
    /**
     * 重算轨迹与覆盖圈。开销较大，调用方按秒级节流。
     *
     * @param focus 焦点卫星画整圈，其余只画前后 15 分钟
     */
    public void updateGeometry(List<SatEntry> list, SatEntry focus, boolean deviceUp, long nowMs) {
        updateTracks(list, focus, nowMs);
        updateFootprints(list, nowMs);
    }

    /** 时间线前后比例：已过 20% / 未来 80% */
    private static final double PAST_FRAC = 0.20;
    private static final double FUTURE_FRAC = 0.80;

    /** 只重画整圈轨迹。变化慢，可以十几秒一次。 */
    public void updateTracks(List<SatEntry> list, SatEntry focus, long nowMs) {
        if (focus != null) focusCatnum = focus.catnum;
        clearList(trackGraphics);
        for (SatEntry e : list) {
            if (!e.tracked || !e.showOnMap || e.state == null || !e.showTrack) continue;
            boolean isFocus = focusCatnum > 0 && focusCatnum == e.catnum;
            double span = isFocus ? Math.min(e.periodMinutes(), 200) : 30.0;
            double past = span * PAST_FRAC;
            double future = span * FUTURE_FRAC;
            int step = isFocus ? 30 : 60;
            drawTrackHalf(e, nowMs, -past, 0, step, false);
            drawTrackHalf(e, nowMs, 0, future, step, true);
        }
        lastGeometryMs = nowMs;
    }

    /** 只重画覆盖圈。星下点每秒都在动，这一层必须跟得紧。 */
    public void updateFootprints(List<SatEntry> list, long nowMs) {
        clearList(footprintGraphics);
        for (SatEntry e : list) {
            if (!e.tracked || !e.showOnMap || e.state == null || !e.showFootprint) continue;
            drawFootprint(e);
        }
        lastGeometryMs = nowMs;
    }

    /** 半段轨迹：fromMin→toMin（分钟，相对现在）。 */
    private void drawTrackHalf(SatEntry e, long nowMs, double fromMin, double toMin,
                               int stepSec, boolean future) {
        double before = fromMin < 0 ? -fromMin : 0;
        double after = toMin > 0 ? toMin : 0;
        List<List<double[]>> segs = lab.groundTrackSegments(e, nowMs, before, after, stepSec);
        int idx = 0;
        for (List<double[]> seg : segs) {
            if (seg.size() < 2) continue;
            Polyline line = new Polyline("SAT-TRK-" + e.catnum + "-" + (future ? "F" : "P") + "-" + (idx++));
            line.setPoints(toGeoPoints(seg));
            line.setStrokeColor(future ? palette.trackFuture : palette.trackPast);
            line.setStrokeWeight(future ? 2.5 : 3.0);
            line.setStyle(Shape.STYLE_STROKE_MASK);
            if (future) {
                line.setBasicLineStyle(Shape.BASIC_LINE_STYLE_DASHED);
            } else {
                line.setBasicLineStyle(Shape.BASIC_LINE_STYLE_SOLID);
            }
            mapView.getRootGroup().addItem(line);
            trackGraphics.add(line);
        }
    }

    private void drawFootprint(SatEntry e) {
        drawCirclePolygon(e, 0.0, palette.footOuter, palette.footFill, "SAT-FP0-");
        drawCirclePolygon(e, 10.0, palette.footInner, 0, "SAT-FP10-");
    }

    private void drawCirclePolygon(SatEntry e, double minEl, int stroke, int fill, String prefix) {
        List<double[]> pts = lab.footprintPolygon(e, minEl, 96);
        if (pts.size() < 4) return;

        // 覆盖圈骑在 180° 经线上时不能当成一个闭合多边形画，否则会横拉出整个地球宽度的一大片
        List<List<double[]>> segs = splitAtDateline(pts);
        boolean wrapped = segs.size() > 1;
        for (int i = 0; i < segs.size(); i++) {
            List<double[]> seg = segs.get(i);
            if (seg.size() < 3) continue;

            Polyline poly = new Polyline(prefix + e.catnum + "-" + i);
            poly.setPoints(toGeoPoints(seg));
            poly.setStrokeColor(stroke);
            poly.setStrokeWeight(2.0);
            int style = Shape.STYLE_STROKE_MASK;
            if (!wrapped) {
                if (fill != 0) {
                    poly.setFillColor(fill);
                    style |= Shape.STYLE_FILLED_MASK;
                }
                style |= Polyline.STYLE_CLOSED_MASK;
            }
            poly.setStyle(style);
            mapView.getRootGroup().addItem(poly);
            footprintGraphics.add(poly);
        }
    }

    /** 按 180° 经线把闭合圆切成多段，跨线处补上边界点。 */
    private static List<List<double[]>> splitAtDateline(List<double[]> pts) {
        List<List<double[]>> out = new ArrayList<>();
        List<double[]> cur = new ArrayList<>();
        cur.add(pts.get(0));
        for (int i = 1; i < pts.size(); i++) {
            double[] q = pts.get(i - 1);
            double[] p = pts.get(i);
            double d = p[1] - q[1];
            if (Math.abs(d) > 180) {
                double real = d - 360.0 * Math.round(d / 360.0);
                double bu = real > 0 ? 180.0 : -180.0;
                double t = Math.abs(real) < 1e-9 ? 0 : (bu - q[1]) / real;
                if (t < 0) t = 0;
                if (t > 1) t = 1;
                double latB = q[0] + (p[0] - q[0]) * t;
                cur.add(new double[]{latB, bu});
                if (cur.size() > 1) out.add(cur);
                cur = new ArrayList<>();
                cur.add(new double[]{latB, -bu});
            }
            cur.add(p);
        }
        if (cur.size() > 1) out.add(cur);
        return out;
    }

    private static GeoPoint[] toGeoPoints(List<double[]> pts) {
        GeoPoint[] out = new GeoPoint[pts.size()];
        for (int i = 0; i < pts.size(); i++) {
            double[] p = pts.get(i);
            out[i] = new GeoPoint(p[0], GeoCircle.normalizeLon(p[1]));
        }
        return out;
    }

    private void clearGraphics() {
        clearList(trackGraphics);
        clearList(footprintGraphics);
    }

    private void clearList(List<Shape> list) {
        for (Shape s : list) {
            try {
                mapView.getRootGroup().removeItem(s);
            } catch (Exception ignored) {
            }
        }
        list.clear();
    }

    /** 切换配色；返回 true 表示确实变了，调用方需要重画。 */
    public boolean setPalette(SatPalette p) {
        if (p == null || p == palette) return false;
        palette = p;
        for (Marker m : markers.values()) applyMarkerIcon(m, m.getMetaString("__sat_name", ""));
        return true;
    }

    public long lastGeometryMs() {
        return lastGeometryMs;
    }

    public void clear() {
        clearGraphics();
        for (Marker m : markers.values()) {
            try {
                mapView.getRootGroup().removeItem(m);
            } catch (Exception ignored) {
            }
        }
        markers.clear();
    }

    private static String fmt(double v) {
        // 无观测点时 az/el/range 是 NaN，写空串而不是 "NaN"，避免外部插件解析出错
        return Double.isFinite(v) ? String.format(Locale.US, "%.1f", v) : "";
    }
}





