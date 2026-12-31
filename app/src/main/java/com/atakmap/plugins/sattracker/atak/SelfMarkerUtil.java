package com.atakmap.plugins.sattracker.atak;

import com.atakmap.android.maps.MapView;
import com.atakmap.coremap.maps.coords.GeoPoint;

/**
 * 从 ATAK 蓝箭头（self marker）读取观测点坐标的公共工具。
 *
 * <p>面板前台刷新和 MapComponent 后台刷新共用这一份取值与校验逻辑，
 * 避免两条路径读到不同来源或把未定位的 (0,0) 占位当成有效观测点。
 * 校验口径与 APRS 插件 AprsIsManager.phoneFix() 保持一致。</p>
 */
public final class SelfMarkerUtil {

    private SelfMarkerUtil() {}

    /** 一次有效定位结果，altM 单位为米。 */
    public static final class Fix {
        public final double lat;
        public final double lon;
        public final double altM;

        Fix(double lat, double lon, double altM) {
            this.lat = lat;
            this.lon = lon;
            this.altM = altM;
        }
    }

    /**
     * 读当前自身位置；未定位、无效 GeoPoint、0/0 占位、非有限值均返回 null。
     * 调用方可在工作线程或 UI 线程调用，内部只做只读访问并吞掉异常。
     */
    public static Fix read(MapView mv) {
        try {
            if (mv == null) mv = MapView.getMapView();
            if (mv == null) return null;
            com.atakmap.android.maps.Marker self = mv.getSelfMarker();
            if (self == null) return null;
            GeoPoint p = self.getPoint();
            if (p == null || !p.isValid()) return null;
            double lat = p.getLatitude();
            double lon = p.getLongitude();
            if (!Double.isFinite(lat) || !Double.isFinite(lon)) return null;
            // 与 APRS 侧 phoneFix() 相同的占位过滤：未定位时蓝箭头常给出 0/0
            if (Math.abs(lat) < 0.01 || Math.abs(lon) < 0.01) return null;
            if (lat > 90.0 || lat < -90.0 || lon > 180.0 || lon < -180.0) return null;
            double alt = 0.0;
            try {
                double raw = p.getAltitude();
                if (Double.isFinite(raw)) alt = raw;
            } catch (Throwable ignored) {
            }
            return new Fix(lat, lon, alt);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
