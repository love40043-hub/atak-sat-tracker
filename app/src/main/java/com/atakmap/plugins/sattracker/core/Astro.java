package com.atakmap.plugins.sattracker.core;

/**
 * 时间与坐标换算：UTC/TLE 历元、GMST、TEME→ECEF、地心大地坐标、站心方位仰角、日照判断。
 *
 * 全部使用 WGS84，不涉及 GCJ-02。卫星位置是绝对地理坐标，
 * 若地图底图是高德/腾讯瓦片，星下点相对底图会整体偏移，属于底图问题。
 */
public final class Astro {

    public static final double A_WGS84 = 6378.137;
    public static final double F_WGS84 = 1.0 / 298.257223563;
    public static final double E2_WGS84 = F_WGS84 * (2.0 - F_WGS84);

    private Astro() {}

    public static long jdToUnixMs(double jd) {
        return (long) ((jd - 2440587.5) * 86400000.0);
    }

    public static double jdFromUnixMs(long ms) {
        return ms / 86400000.0 + 2440587.5;
    }

    /** 儒略日 → 格林尼治平恒星时（rad），IAU-82 近似。 */
    public static double gmstRad(double jd) {
        double tut1 = (jd - 2451545.0) / 36525.0;
        double sec = -6.2e-6 * tut1 * tut1 * tut1
                + 0.093104 * tut1 * tut1
                + (876600.0 * 3600.0 + 8640184.812866) * tut1
                + 67310.54841;
        double rad = (sec * (Math.PI / 180.0) / 240.0) % (2 * Math.PI);
        return rad < 0 ? rad + 2 * Math.PI : rad;
    }

    /** 公历日期 0h UT 的儒略日。 */
    public static double jdFromYmd(int y, int m, int d) {
        if (m <= 2) {
            y -= 1;
            m += 12;
        }
        int a = y / 100;
        int b = 2 - a + a / 4;
        return Math.floor(365.25 * (y + 4716)) + Math.floor(30.6001 * (m + 1)) + d + b - 1524.5;
    }

    /** TLE 历元对应的儒略日（UTC）。 */
    public static double tleEpochJd(Tle t) {
        double jdJan1 = jdFromYmd(t.epochYear, 1, 1);
        return jdJan1 + (t.epochDay - 1.0);
    }

    /** TEME → ECEF，绕 Z 轴旋转 GMST。 */
    public static Vec3 temeToEcef(Vec3 r, double gmst) {
        double c = Math.cos(gmst);
        double s = Math.sin(gmst);
        return new Vec3(c * r.x + s * r.y, -s * r.x + c * r.y, r.z);
    }

    /** 地球自转角速度 rad/s（WGS84）。 */
    public static final double OMEGA_EARTH = 7.2921150e-5;

    /**
     * TEME 速度 → ECEF 速度（km/s）。
     * 旋转矩阵与 temeToEcef 一致，另外减去地球自转带来的 ω×r 项。
     */
    public static Vec3 temeVelToEcef(Vec3 vTeme, Vec3 rEcef, double gmst) {
        double c = Math.cos(gmst);
        double s = Math.sin(gmst);
        double vx = c * vTeme.x + s * vTeme.y + OMEGA_EARTH * rEcef.y;
        double vy = -s * vTeme.x + c * vTeme.y - OMEGA_EARTH * rEcef.x;
        double vz = vTeme.z;
        return new Vec3(vx, vy, vz);
    }

    /** 地心大地坐标 → ECEF（km）。 */
    public static Vec3 geodeticToEcef(double latDeg, double lonDeg, double altKm) {
        double lat = Math.toRadians(latDeg);
        double lon = Math.toRadians(lonDeg);
        double sin = Math.sin(lat);
        double cos = Math.cos(lat);
        double n = A_WGS84 / Math.sqrt(1.0 - E2_WGS84 * sin * sin);
        return new Vec3((n + altKm) * cos * Math.cos(lon),
                (n + altKm) * cos * Math.sin(lon),
                (n * (1.0 - E2_WGS84) + altKm) * sin);
    }

    /**
     * ECEF → 大地坐标。
     *
     * @return {latDeg, lonDeg, altKm}
     */
    public static double[] ecefToGeodetic(Vec3 r) {
        double lon = Math.atan2(r.y, r.x);
        double p = Math.hypot(r.x, r.y);
        double lat = Math.atan2(r.z, p * (1.0 - E2_WGS84));
        double alt = 0;
        for (int i = 0; i < 8; i++) {
            double sin = Math.sin(lat);
            double n = A_WGS84 / Math.sqrt(1.0 - E2_WGS84 * sin * sin);
            double cos = Math.cos(lat);
            alt = Math.abs(cos) > 1e-9 ? p / cos - n : Math.abs(r.z) - n * (1.0 - E2_WGS84);
            lat = Math.atan2(r.z, p * (1.0 - E2_WGS84 * n / (n + alt)));
        }
        return new double[]{Math.toDegrees(lat), Math.toDegrees(lon), alt};
    }

    /**
     * 站心坐标：方位角、仰角、斜距。
     *
     * @return {azDeg 0-360, elDeg -90~90, rangeKm}
     */
    public static double[] topocentric(double obsLatDeg, double obsLonDeg, double obsAltKm, Vec3 satEcef) {
        Vec3 o = geodeticToEcef(obsLatDeg, obsLonDeg, obsAltKm);
        double dx = satEcef.x - o.x;
        double dy = satEcef.y - o.y;
        double dz = satEcef.z - o.z;

        double lat = Math.toRadians(obsLatDeg);
        double lon = Math.toRadians(obsLonDeg);
        double sinLat = Math.sin(lat);
        double cosLat = Math.cos(lat);
        double sinLon = Math.sin(lon);
        double cosLon = Math.cos(lon);

        double east = -sinLon * dx + cosLon * dy;
        double north = -sinLat * cosLon * dx - sinLat * sinLon * dy + cosLat * dz;
        double up = cosLat * cosLon * dx + cosLat * sinLon * dy + sinLat * dz;

        double range = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double az = Math.toDegrees(Math.atan2(east, north));
        if (az < 0) az += 360.0;
        double el = Math.toDegrees(Math.atan2(up, Math.hypot(east, north)));
        return new double[]{az, el, range};
    }

    /** 简易判断卫星是否在地影之外（低精度太阳位置足够）。 */
    public static boolean isSunlit(Vec3 satEcef, long ms) {
        double jd = jdFromUnixMs(ms);
        double n = jd - 2451545.0;
        double l = Math.toRadians((280.460 + 0.9856474 * n) % 360.0);
        double g = Math.toRadians((357.528 + 0.9856003 * n) % 360.0);
        double lambda = l + Math.toRadians(1.915) * Math.sin(g) + Math.toRadians(0.020) * Math.sin(2 * g);
        double eps = Math.toRadians(23.439 - 0.0000004 * n);

        double sx = Math.cos(lambda);
        double sy = Math.cos(eps) * Math.sin(lambda);
        double sz = Math.sin(eps) * Math.sin(lambda);

        double gst = gmstRad(jd);
        double c = Math.cos(gst);
        double s = Math.sin(gst);
        double ex = c * sx + s * sy;
        double ey = -s * sx + c * sy;
        double ez = sz;

        double proj = satEcef.x * ex + satEcef.y * ey + satEcef.z * ez;
        if (proj > 0) return true;
        double rr = satEcef.x * satEcef.x + satEcef.y * satEcef.y + satEcef.z * satEcef.z;
        double perp = Math.sqrt(Math.max(0.0, rr - proj * proj));
        return perp > A_WGS84;
    }
}