package com.atakmap.plugins.sattracker.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 球面几何小工具：按大圆距离生成圆、按方位距离求目标点、日界线断段。
 *
 * 覆盖圈必须按球面生成，不能用平面椭圆图元，否则高纬度和跨大洲尺度会明显变形。
 */
public final class GeoCircle {

    private static final double R_EARTH = 6371.0088;

    private GeoCircle() {}

    /**
     * 覆盖圈的地心角与地面半径。
     *
     * @param elDeg 最小可用仰角，0 表示理论地平线
     * @param altKm 卫星高度
     * @return {rhoDeg, groundRadiusKm}
     */
    public static double[] footprint(double elDeg, double altKm) {
        double re = 6371.0088;
        double h = altKm < 1.0 ? 1.0 : altKm;
        double eps = Math.toRadians(Math.max(0.0, Math.min(89.0, elDeg)));
        double rho = Math.acos(re * Math.cos(eps) / (re + h)) - eps;
        if (rho < 0) rho = 0;
        return new double[]{Math.toDegrees(rho), rho * re};
    }

    /** 以 (lat,lon) 为心、radiusKm 为地面半径，生成 n 点闭合圆（首点重复）。 */
    public static List<double[]> circle(double lat, double lon, double radiusKm, int n) {
        List<double[]> pts = new ArrayList<>(n + 1);
        double d = radiusKm / R_EARTH;
        for (int i = 0; i <= n; i++) {
            double brg = 2.0 * Math.PI * i / n;
            pts.add(destination(lat, lon, brg, d));
        }
        return pts;
    }

    /** 从 (lat,lon) 沿方位角 brg（rad）走角距 d（rad）后的点。 */
    public static double[] destination(double lat, double lon, double brg, double d) {
        double phi1 = Math.toRadians(lat);
        double lam1 = Math.toRadians(lon);
        double phi2 = Math.asin(Math.sin(phi1) * Math.cos(d) + Math.cos(phi1) * Math.sin(d) * Math.cos(brg));
        double lam2 = lam1 + Math.atan2(Math.sin(brg) * Math.sin(d) * Math.cos(phi1),
                Math.cos(d) - Math.sin(phi1) * Math.sin(phi2));
        return new double[]{Math.toDegrees(phi2), normalizeLon(Math.toDegrees(lam2))};
    }

    public static double normalizeLon(double lon) {
        double l = lon;
        while (l > 180) l -= 360;
        while (l < -180) l += 360;
        return l;
    }

    /**
     * 把一串经纬点按 180° 经线切成多段，避免地图上横拉一条贯穿全屏的直线。
     */
    public static List<List<double[]>> splitAntimeridian(List<double[]> pts) {
        List<List<double[]>> out = new ArrayList<>();
        List<double[]> cur = new ArrayList<>();
        for (int i = 0; i < pts.size(); i++) {
            double[] p = pts.get(i);
            if (i > 0) {
                double prevLon = pts.get(i - 1)[1];
                if (Math.abs(p[1] - prevLon) > 180.0) {
                    if (cur.size() > 1) out.add(cur);
                    cur = new ArrayList<>();
                }
            }
            cur.add(p);
        }
        if (cur.size() > 1) out.add(cur);
        return out;
    }

    /** 两点球面角距（度）。 */
    public static double angularDistance(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dl = Math.toRadians(lon2 - lon1);
        double c = Math.sin(p1) * Math.sin(p2) + Math.cos(p1) * Math.cos(p2) * Math.cos(dl);
        return Math.toDegrees(Math.acos(Math.max(-1.0, Math.min(1.0, c))));
    }
}