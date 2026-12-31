package com.atakmap.plugins.sattracker.core;

import android.content.Context;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 计算中枢：持有卫星表、观测点，负责单点解算、整圈轨迹、覆盖圈、过境预报。
 *
 * 不做定时器，刷新节奏由 UI 层决定；但所有方法都要求在工作线程调用
 * （纯数学，单次全量解算几毫秒，仍然不要放主线程里连着跑）。
 */
public final class SatLab {

    private static final SatLab INSTANCE = new SatLab();

    public static SatLab get() {
        return INSTANCE;
    }

    private final List<SatEntry> entries = new ArrayList<>();
    private SatStore store;

    private double obsLat = Double.NaN;
    private double obsLon = Double.NaN;
    private double obsAltKm = 0;

    private SatLab() {}

    public void init(Context ctx) {
        if (store == null) store = new SatStore(ctx);
    }

    public SatStore store() {
        return store;
    }

    public synchronized List<SatEntry> entries() {
        return entries;
    }

    public synchronized List<SatEntry> snapshot() {
        return new ArrayList<>(entries);
    }

    /**
     * 用一段 TLE 文本整体替换卫星表。
     *
     * @return 解析成功的颗数
     */
    /** 清空内存卫星列表（追踪勾选记录保留，下次出现同名星还会勾上） */
    public synchronized void clear() {
        entries.clear();
    }
    public synchronized int load(String text) {
        List<Tle> list = Tle.parseAll(text);
        if (list.isEmpty()) return 0;
        List<SatEntry> next = new ArrayList<>(list.size());
        for (Tle t : list) {
            SatEntry e = new SatEntry(t);
            if (e.valid()) next.add(e);
        }
        entries.clear();
        entries.addAll(next);
        Collections.sort(entries, (a, b) -> a.name.compareToIgnoreCase(b.name));
        restoreTracked();
        return entries.size();
    }

    /**
     * 合并一段 TLE：判重规则与在线更新的 mergeTle 保持一致。
     * 同一颗星跨星历库可能换过 NORAD 编号（JAMX01 在 bh3hni 是 98248、
     * Space-Track 新版是 100470），所以优先按国际编号 objectId 匹配，
     * 该字段没填时才回退 catnum。冲突时保留历元较新的一条，
     * 且不让 "OBJECT X" 之类的占位名顶掉正经名字。
     *
     * @return {新增颗数, 更新颗数}
     */
    public synchronized int[] merge(String text) {
        List<Tle> list = Tle.parseAll(text);
        int added = 0, updated = 0;
        for (Tle t : list) {
            int idx = findIndex(t);
            if (idx >= 0) {
                SatEntry old = entries.get(idx);
                if (Astro.tleEpochJd(t) + 1e-9 < old.epochJd) continue;  // 旧星历不覆盖新
                if (isPlaceholder(t.name) && !isPlaceholder(old.tle.name)) t.name = old.tle.name;
            }
            SatEntry e = new SatEntry(t);
            if (!e.valid()) continue;
            if (idx >= 0) {
                entries.set(idx, e);
                updated++;
            } else {
                entries.add(e);
                added++;
            }
        }
        Collections.sort(entries, (a, b) -> a.name.compareToIgnoreCase(b.name));
        restoreTracked();
        return new int[]{added, updated};
    }

    /** 与在线合并一致的判重：国际编号优先，缺失时回退 NORAD 编号。 */
    private int findIndex(Tle t) {
        String oid = t.objectId();
        if (!oid.isEmpty()) {
            for (int i = 0; i < entries.size(); i++) {
                if (oid.equals(entries.get(i).tle.objectId())) return i;
            }
        }
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).catnum == t.satnum) return i;
        }
        return -1;
    }

    private static boolean isPlaceholder(String n) {
        if (n == null) return true;
        String s = n.trim().toUpperCase(Locale.US);
        return s.isEmpty() || s.startsWith("OBJECT ") || s.startsWith("TBA -");
    }

    // ---------------- 跟踪清单（跨重启保留） ----------------

    /** 同时跟踪上限。 */
    public static final int MAX_TRACKED = 5;

    /** 把当前勾选状态写进 watching.txt，ATAK 重启后自动恢复。 */
    public synchronized void persistTracked() {
        if (store == null) return;
        StringBuilder sb = new StringBuilder();
        for (SatEntry e : entries) {
            if (e.tracked) sb.append(e.catnum).append(' ').append(e.name).append('\n');
        }
        try {
            store.saveWatching(sb.toString());
        } catch (Throwable ignored) {
        }
    }

    /** 按 watching.txt 恢复勾选，编号对不上的（换过星历）自动跳过。 */
    public synchronized int restoreTracked() {
        if (store == null) return 0;
        String text;
        try {
            text = store.loadWatching();
        } catch (Throwable t) {
            return 0;
        }
        if (text == null || text.trim().isEmpty()) return 0;

        List<Integer> want = new ArrayList<>();
        for (String line : text.split("\n")) {
            String s = line.trim();
            if (s.isEmpty()) continue;
            int sp = s.indexOf(' ');
            String num = sp > 0 ? s.substring(0, sp) : s;
            try {
                want.add(Integer.parseInt(num.trim()));
            } catch (Exception ignored) {
            }
        }
        int n = 0;
        for (SatEntry e : entries) {
            if (n >= MAX_TRACKED) break;
            if (want.contains(e.catnum)) {
                e.tracked = true;
                n++;
            }
        }
        return n;
    }

    /** 把当前整表还原成 TLE 文本，用于写回存档（保证合并结果不丢）。 */
    public synchronized String archiveText() {
        StringBuilder sb = new StringBuilder(entries.size() * 150);
        for (SatEntry e : entries) {
            String t = e.tle.toText();
            if (!t.isEmpty()) sb.append(t);
        }
        return sb.toString();
    }

    public synchronized void setObserver(double lat, double lon, double altM) {
        obsLat = lat;
        obsLon = lon;
        obsAltKm = altM / 1000.0;
    }

    public boolean hasObserver() {
        return !Double.isNaN(obsLat) && !Double.isNaN(obsLon);
    }

    /** 清除观测点（蓝箭头失效）：站心相关量随下一次 compute 变为 NaN，地图显示不受影响。 */
    public synchronized void clearObserver() {
        obsLat = Double.NaN;
        obsLon = Double.NaN;
        obsAltKm = 0.0;
    }

    public double[] observer() {
        return new double[]{obsLat, obsLon, obsAltKm};
    }

    /**
     * 解算所有卫星的当前状态。
     *
     * 分两层：
     *  - 星下点/高度/速度/日照/ECEF 只依赖 TLE，与观测点无关，任何时候都算，
     *    保证无定位时地图仍能画卫星位置与整圈轨迹；
     *  - 方位角/仰角/斜距/径向速度依赖观测点，仅在 hasObserver() 时算，
     *    否则置 NaN（UI 显示 "—"，联动侧 isCovered 用 isFinite 自动跳过）。
     */
    public void compute(long nowMs) {
        double jd = Astro.jdFromUnixMs(nowMs);
        double gmst = Astro.gmstRad(jd);
        boolean haveObs = hasObserver();
        List<SatEntry> list = snapshot();
        for (SatEntry e : list) {
            if (!e.tracked) continue;
            double tsince = (jd - e.epochJd) * 1440.0;
            double[] pv = e.sgp4.propagate(tsince);
            if (pv == null) continue;

            Vec3 ecef = Astro.temeToEcef(new Vec3(pv[0], pv[1], pv[2]), gmst);
            double[] geo = Astro.ecefToGeodetic(ecef);

            SatState s = new SatState();
            s.lat = geo[0];
            s.lon = geo[1];
            s.altKm = geo[2];
            s.speedKmS = Math.sqrt(pv[3] * pv[3] + pv[4] * pv[4] + pv[5] * pv[5]);
            s.ecef = ecef;
            s.timeMs = nowMs;
            s.sunlit = Astro.isSunlit(ecef, nowMs);

            if (haveObs) {
                double[] topo = Astro.topocentric(obsLat, obsLon, obsAltKm, ecef);
                s.az = topo[0];
                s.el = topo[1];
                s.rangeKm = topo[2];
                // 径向速度 = 卫星 ECEF 速度在「观测者→卫星」视线方向的投影。
                // 正=远离（接收频率降低），负=靠近（接收频率升高）。
                Vec3 vEcef = Astro.temeVelToEcef(new Vec3(pv[3], pv[4], pv[5]), ecef, gmst);
                Vec3 obsEcef = Astro.geodeticToEcef(obsLat, obsLon, obsAltKm);
                Vec3 los = ecef.sub(obsEcef);
                double r = los.norm();
                s.rangeRateKmS = r > 1e-6 ? vEcef.dot(los.scale(1.0 / r)) : 0.0;
            } else {
                // 无观测点：站心量一律 NaN，绝不能用 0 充当，否则会被误判成"仰角 0°在地平线"
                s.az = Double.NaN;
                s.el = Double.NaN;
                s.rangeKm = Double.NaN;
                s.rangeRateKmS = Double.NaN;
            }
            e.state = s;
        }
    }

    /**
     * 整圈星下点轨迹，按 180° 经线切好段，直接给地图层画。
     *
     * @param beforeMin 向前多少分钟
     * @param afterMin  向后多少分钟
     * @param stepSec   采样步长
     */
    public List<List<double[]>> groundTrackSegments(SatEntry e, long nowMs,
                                                    double beforeMin, double afterMin,
                                                    int stepSec) {
        List<double[]> pts = new ArrayList<>();
        if (!e.valid()) return new ArrayList<>();

        double jdNow = Astro.jdFromUnixMs(nowMs);
        double t0 = -beforeMin;
        double t1 = afterMin;
        for (double m = t0; m <= t1; m += stepSec / 60.0) {
            double jd = jdNow + m / 1440.0;
            double tsince = (jd - e.epochJd) * 1440.0;
            double[] pv = e.sgp4.propagate(tsince);
            if (pv == null) continue;
            Vec3 ecef = Astro.temeToEcef(new Vec3(pv[0], pv[1], pv[2]), Astro.gmstRad(jd));
            double[] geo = Astro.ecefToGeodetic(ecef);
            pts.add(new double[]{geo[0], GeoCircle.normalizeLon(geo[1])});
        }
        return GeoCircle.splitAntimeridian(pts);
    }

    /** 覆盖圈多边形（首点闭合）。 */
    public List<double[]> footprintPolygon(SatEntry e, double minElDeg, int n) {
        SatState s = e.state;
        if (s == null) return new ArrayList<>();
        double[] fp = GeoCircle.footprint(minElDeg, s.altKm);
        return GeoCircle.circle(s.lat, s.lon, fp[1], n);
    }

    /** 覆盖半径 {地心角, 地面 km}。 */
    public double[] footprintRadius(SatEntry e, double minElDeg) {
        SatState s = e.state;
        double alt = s == null ? 400 : s.altKm;
        return GeoCircle.footprint(minElDeg, alt);
    }

    public List<PassPredictor.Pass> passes(SatEntry e, long nowMs, int hours, int max) {
        if (!hasObserver()) return new ArrayList<>();
        return PassPredictor.next(e, obsLat, obsLon, obsAltKm, nowMs, hours, max);
    }
}