package com.atakmap.plugins.sattracker.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 过境预报：按 30 秒步长扫描，找到 AOS / 最高仰角 / LOS，再用二分细化到秒级。
 */
public final class PassPredictor {

    public static final class Pass {
        public long aosMs;
        public long losMs;
        public long tcaMs;      // 最高仰角时刻
        public double maxEl;
        public double azAos;
        public double azLos;
        public double azTca;

        public long durationMs() {
            return losMs - aosMs;
        }
    }

    private PassPredictor() {}

    /**
     * @param hours  向前扫描多少小时
     * @param maxOut 最多返回几个过境
     */
    public static List<Pass> next(SatEntry e, double obsLat, double obsLon, double obsAltKm,
                                  long fromMs, int hours, int maxOut) {
        List<Pass> out = new ArrayList<>();
        if (!e.valid()) return out;

        long stepMs = 30_000L;
        long endMs = fromMs + hours * 3600_000L;

        double prevEl = elAt(e, obsLat, obsLon, obsAltKm, fromMs);
        long prevT = fromMs;
        Pass cur = null;

        for (long t = fromMs + stepMs; t <= endMs; t += stepMs) {
            double el = elAt(e, obsLat, obsLon, obsAltKm, t);

            if (prevEl <= 0 && el > 0) {
                cur = new Pass();
                cur.aosMs = bisect(e, obsLat, obsLon, obsAltKm, prevT, t);
                cur.azAos = azAt(e, obsLat, obsLon, obsAltKm, cur.aosMs);
                cur.maxEl = el;
                cur.azTca = azAt(e, obsLat, obsLon, obsAltKm, t);
                cur.tcaMs = t;
            } else if (cur != null && el > cur.maxEl) {
                cur.maxEl = el;
                cur.tcaMs = t;
                cur.azTca = azAt(e, obsLat, obsLon, obsAltKm, t);
            }

            if (prevEl > 0 && el <= 0 && cur != null) {
                cur.losMs = bisect(e, obsLat, obsLon, obsAltKm, prevT, t);
                cur.azLos = azAt(e, obsLat, obsLon, obsAltKm, cur.losMs);
                refinePeak(cur, e, obsLat, obsLon, obsAltKm, stepMs);
                out.add(cur);
                cur = null;
                if (out.size() >= maxOut) return out;
            }

            prevEl = el;
            prevT = t;
        }

        // 扫描结束时仍在天上，收尾成一个未完成过境
        if (cur != null && cur.aosMs > 0) {
            cur.losMs = endMs;
            cur.azLos = azAt(e, obsLat, obsLon, obsAltKm, endMs);
            refinePeak(cur, e, obsLat, obsLon, obsAltKm, stepMs);
            out.add(cur);
        }
        return out;
    }

    /**
     * 峰值细化：30 秒采样只能把 TCA 定到 ±15 秒，最大仰角也偏低。
     * 取峰值点前后各一个采样点做抛物线插值，把顶点解到秒级。
     * 只多算 3 次 SGP4；仅在开口向下、顶点落在三点区间内时才采用，
     * 否则（峰值被 AOS/LOS 截断）保留原采样值。
     */
    private static void refinePeak(Pass p, SatEntry e, double lat, double lon, double alt,
                                   long stepMs) {
        if (p == null || p.tcaMs <= 0) return;
        long h = stepMs;
        long t = p.tcaMs;
        double y0 = elAt(e, lat, lon, alt, t - h);
        double y1 = elAt(e, lat, lon, alt, t);
        double y2 = elAt(e, lat, lon, alt, t + h);
        if (y0 < -89 || y1 < -89 || y2 < -89) return;   // propagate 失败
        double denom = y0 - 2 * y1 + y2;                 // = 2a
        if (denom >= -1e-9) return;                       // 不是开口向下的峰
        double x = (y0 - y2) / (2.0 * denom);             // 归一化顶点，应在 [-1,1]
        if (x < -1 || x > 1) return;
        double a = denom / 2.0;
        double b = (y2 - y0) / 2.0;
        double peak = a * x * x + b * x + y1;
        if (peak < y1) return;
        long nt = t + Math.round(x * h);
        p.tcaMs = nt;
        p.maxEl = peak;
        p.azTca = azAt(e, lat, lon, alt, nt);
    }

    /** 在 [t0,t1] 内二分找仰角过零点。 */
    private static long bisect(SatEntry e, double lat, double lon, double alt,
                               long t0, long t1) {
        long a = t0, b = t1;
        boolean aUp = elAt(e, lat, lon, alt, a) > 0;
        for (int i = 0; i < 20 && b - a > 1000; i++) {
            long m = (a + b) / 2;
            boolean mUp = elAt(e, lat, lon, alt, m) > 0;
            if (mUp == aUp) a = m;
            else b = m;
        }
        return (a + b) / 2;
    }

    private static double elAt(SatEntry e, double lat, double lon, double alt, long ms) {
        double[] azel = azElAt(e, lat, lon, alt, ms);
        return azel == null ? -90 : azel[1];
    }

    private static double azAt(SatEntry e, double lat, double lon, double alt, long ms) {
        double[] azel = azElAt(e, lat, lon, alt, ms);
        return azel == null ? 0 : azel[0];
    }

    /** 单点求解，过境扫描与外部调用共用。 */
    public static double[] azElAt(SatEntry e, double lat, double lon, double alt, long ms) {
        double jd = Astro.jdFromUnixMs(ms);
        double tsince = (jd - e.epochJd) * 1440.0;
        double[] pv = e.sgp4.propagate(tsince);
        if (pv == null) return null;
        Vec3 teme = new Vec3(pv[0], pv[1], pv[2]);
        Vec3 ecef = Astro.temeToEcef(teme, Astro.gmstRad(jd));
        return Astro.topocentric(lat, lon, alt, ecef);
    }
}