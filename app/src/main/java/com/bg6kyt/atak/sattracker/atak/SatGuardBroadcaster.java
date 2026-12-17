package com.bg6kyt.atak.sattracker.atak;

import android.content.Intent;
import android.util.Log;

import com.atakmap.android.ipc.AtakBroadcast;
import com.bg6kyt.atak.sattracker.core.PassPredictor;
import com.bg6kyt.atak.sattracker.core.SatEntry;
import com.bg6kyt.atak.sattracker.core.SatFreqCatalog;
import com.bg6kyt.atak.sattracker.core.SatFreqProfile;
import com.bg6kyt.atak.sattracker.core.SatLab;
import com.bg6kyt.atak.sattracker.core.SatState;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 卫星 → APRS 的进程内广播。本阶段只发事件，不碰电台/蓝牙/发射机。
 *
 * <p>前台面板 ticker 与 MapComponent 后台 ticker 都调用 {@link #onTick}，
 * 判定、迟滞、去重、目标锁定、多普勒公式只有这一份实现。事件通过
 * AtakBroadcast 发送（普通 Context.sendBroadcast 收不到 AtakBroadcast 接收器）。</p>
 *
 * <p>触发口径：卫星覆盖观测点（仰角上穿地平线）并连续稳定 3 秒 → ENTER；
 * 守候中锁定同一颗卫星，持续发 SAT_DOPPLER；仰角落到地平线下并连续稳定
 * 3 秒 → EXIT。ENTER 用 catnum + 真实 AOS 做本次过境唯一键，同一过境只发一次。</p>
 */
public final class SatGuardBroadcaster {

    private static final String TAG = "SatTracker.Guard";

    public static final String ACTION_ENTER = "com.bg6kyt.sattracker.ENTER_SAT_GUARD_PREP";
    public static final String ACTION_DOPPLER = "com.bg6kyt.sattracker.SAT_DOPPLER";
    public static final String ACTION_EXIT = "com.bg6kyt.sattracker.EXIT_SAT_GUARD";

    public static final String EXTRA_REQUEST_ID = "requestId";
    public static final String EXTRA_CATNUM = "catnum";
    public static final String EXTRA_SAT_NAME = "satName";
    public static final String EXTRA_AOS_MS = "aosMs";
    public static final String EXTRA_EL_DEG = "elDeg";
    public static final String EXTRA_PROFILE_JSON = "profileJson";
    public static final String EXTRA_SEQ = "seq";
    public static final String EXTRA_TIME_MS = "timeMs";
    public static final String EXTRA_RX_MHZ = "rxMHz";
    public static final String EXTRA_TX_MHZ = "txMHz";
    public static final String EXTRA_RANGE_RATE = "rangeRateKmS";
    public static final String EXTRA_REASON = "reason";

    /** 覆盖进入：上穿地平线。保留 0° 口径，由确认时间过滤 AOS 附近的抖动。 */
    private static final double COVERAGE_ENTER_EL_DEG = 0.0;
    /** 覆盖离开：下穿地平线后再留 1.5° 滞回，避免在 0° 附近反复进出。 */
    private static final double COVERAGE_EXIT_EL_DEG = -1.5;
    private static final long ENTER_CONFIRM_MS = 3000L;
    private static final long EXIT_CONFIRM_MS = 3000L;
    private static final double C_KM_S = 299792.458;

    private static final SatGuardBroadcaster INSTANCE = new SatGuardBroadcaster();

    public static SatGuardBroadcaster get() {
        return INSTANCE;
    }

    /**
     * 卫星侧总开关。默认关闭，必须由用户在 UI 里显式打开「APRS连通」。
     * 关闭时不广播新事件；若正在守候则立即发 EXIT(reason=disabled)。
     */
    private volatile boolean enabled = false;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean on) {
        if (this.enabled == on) return;
        this.enabled = on;
        Log.i(TAG, "sat guard broadcast " + (on ? "enabled" : "disabled"));
        if (!on) {
            if (guardActive) exit("disabled");
            resetCandidate();
        }
    }

    /** UI 状态行：开关、守候目标、Doppler 帧号。 */
    public synchronized String statusLine() {
        if (!enabled) return "APRS连通：关";
        if (guardActive) {
            return String.format(Locale.US, "APRS连通：开 · 守候 %s · 第 %d 帧",
                    guardName == null ? String.valueOf(guardCatnum) : guardName, seq);
        }
        return "APRS连通：开 · 等待覆盖";
    }

    private boolean guardActive;
    private int guardCatnum = -1;
    private String guardName = "";
    private String requestId = "";
    private long aosMs = 0;
    private long seq = 0;
    private long lastDopplerBucket = -1;
    private long exitSinceMs = 0;

    /** 未确认的覆盖候选：选中的那一刻锁住 catnum/AOS，确认期间不因焦点变化改目标。 */
    private int candidateCatnum = -1;
    private long candidateSinceMs = 0;
    private long candidateAosMs = 0;

    /** 已发过 ENTER 的过境唯一键：catnum@aosMs，防止同一过境重复进入。 */
    private final Set<String> enteredPassKeys = new LinkedHashSet<>();

    private SatGuardBroadcaster() {}

    /**
     * 每次解算完成后调用一次。preferredCatnum 是面板焦点星；面板关闭时传持久化
     * 监控列表第一颗（或 -1，由本方法自行回退）。
     */
    public synchronized void onTick(List<SatEntry> all, int preferredCatnum, long now) {
        if (!enabled) return;
        if (all == null || all.isEmpty()) {
            if (guardActive) exit("target_lost");
            else resetCandidate();
            return;
        }

        // 守候中：目标已经锁定，不再理 preferredCatnum / 其它卫星，避免 target_changed。
        if (guardActive) {
            SatEntry target = find(all, guardCatnum);
            SatState st = target == null ? null : target.state;
            if (target == null || st == null || !Double.isFinite(st.el)) {
                exit("target_lost");
                return;
            }
            if (st.el < COVERAGE_EXIT_EL_DEG) {
                if (exitSinceMs <= 0) exitSinceMs = now;
                if (now - exitSinceMs >= EXIT_CONFIRM_MS) exit("coverage_lost");
                return;
            }
            exitSinceMs = 0;
            sendDoppler(target, st, now);
            return;
        }

        SatEntry candidate = resolveCandidate(all, preferredCatnum, now);
        if (candidate == null) {
            resetCandidate();
            return;
        }

        String passKey = candidate.catnum + "@" + candidateAosMs;
        if (enteredPassKeys.contains(passKey)) {
            // 这次过境已经进过一次，即使短时丢目标也不再重复 ENTER。
            return;
        }
        if (now - candidateSinceMs < ENTER_CONFIRM_MS) return;

        enter(candidate, passKey, now);
    }

    /** 选覆盖候选：焦点星优先，其次已跟踪卫星里仰角最高的；候选一旦选中就锁住。 */
    private SatEntry resolveCandidate(List<SatEntry> all, int preferredCatnum, long now) {
        SatEntry locked = find(all, candidateCatnum);
        if (locked != null && isCovered(locked)) return locked;

        // 旧候选失效，清掉重新选；锁定期间不会因为焦点变化而走到这里。
        candidateCatnum = -1;
        candidateSinceMs = 0;
        candidateAosMs = 0;

        SatEntry pick = null;
        SatEntry preferred = find(all, preferredCatnum);
        if (isCovered(preferred)) {
            pick = preferred;
        } else {
            for (SatEntry e : all) {
                if (e == null || !e.tracked || !isCovered(e)) continue;
                if (pick == null || e.state.el > pick.state.el) pick = e;
            }
        }
        if (pick == null) return null;

        candidateCatnum = pick.catnum;
        candidateSinceMs = now;
        candidateAosMs = currentPassAos(pick, now);
        Log.i(TAG, String.format(Locale.US,
                "COVERAGE candidate catnum=%d name=%s el=%.1f aosMs=%d confirmMs=%d",
                pick.catnum, pick.name, pick.state.el, candidateAosMs, ENTER_CONFIRM_MS));
        return pick;
    }

    /** 覆盖 = 仰角上穿地平线 + 有可用频率档；位置有效性由 SatLab/self marker 保证。 */
    private static boolean isCovered(SatEntry e) {
        if (e == null || e.state == null || !Double.isFinite(e.state.el)) return false;
        if (e.state.el < COVERAGE_ENTER_EL_DEG) return false;
        SatFreqProfile fp = SatFreqCatalog.get().active(e.catnum);
        return fp != null && (fp.hasUplink() || fp.hasDownlink());
    }

    private void enter(SatEntry target, String passKey, long now) {
        SatFreqProfile fp = SatFreqCatalog.get().active(target.catnum);
        if (fp == null || !(fp.hasUplink() || fp.hasDownlink())) {
            Log.i(TAG, String.format(Locale.US,
                    "ENTER suppressed (no active freq profile) catnum=%d name=%s el=%.1f",
                    target.catnum, target.name, target.state.el));
            resetCandidate();
            return;
        }
        if (!enteredPassKeys.add(passKey)) {
            Log.i(TAG, "ENTER duplicate skipped key=" + passKey);
            resetCandidate();
            return;
        }
        while (enteredPassKeys.size() > 32) {
            enteredPassKeys.remove(enteredPassKeys.iterator().next());
        }

        guardActive = true;
        guardCatnum = target.catnum;
        guardName = target.name == null ? "" : target.name;
        requestId = "satguard-" + target.catnum + "-" + candidateAosMs;
        aosMs = candidateAosMs;
        seq = 0;
        lastDopplerBucket = -1;
        exitSinceMs = 0;

        Intent enter = new Intent(ACTION_ENTER);
        enter.putExtra(EXTRA_REQUEST_ID, requestId);
        enter.putExtra(EXTRA_CATNUM, target.catnum);
        enter.putExtra(EXTRA_SAT_NAME, guardName);
        enter.putExtra(EXTRA_AOS_MS, aosMs);
        enter.putExtra(EXTRA_EL_DEG, target.state.el);
        enter.putExtra(EXTRA_PROFILE_JSON, fp.toJson().toString());
        send(enter);
        Log.i(TAG, String.format(Locale.US,
                "ENTER req=%s catnum=%d name=%s aosMs=%d el=%.1f profile=%s key=%s",
                requestId, target.catnum, guardName, aosMs, target.state.el,
                fp.profileId, passKey));

        sendDoppler(target, target.state, now);
        resetCandidate();
    }

    /** 守候中每秒一帧；同一秒去重，避免面板/后台切换时重复发。 */
    private void sendDoppler(SatEntry target, SatState st, long now) {
        long bucket = now / 1000L;
        if (bucket == lastDopplerBucket) return;
        lastDopplerBucket = bucket;

        SatFreqProfile fp = SatFreqCatalog.get().active(guardCatnum);
        if (fp == null || !(fp.hasUplink() || fp.hasDownlink())) {
            exit("profile_lost");
            return;
        }
        double vr = Double.isFinite(st.rangeRateKmS) ? st.rangeRateKmS : 0.0;
        // vr 正=远离：地面接收频率降低，地面发射频率需升高（符号相反）
        double rx = fp.hasDownlink() ? fp.downlinkMHz * (1.0 - vr / C_KM_S) : 0.0;
        double tx = fp.hasUplink() ? fp.uplinkMHz * (1.0 + vr / C_KM_S) : 0.0;

        Intent dop = new Intent(ACTION_DOPPLER);
        dop.putExtra(EXTRA_REQUEST_ID, requestId);
        dop.putExtra(EXTRA_CATNUM, guardCatnum);
        dop.putExtra(EXTRA_SEQ, ++seq);
        dop.putExtra(EXTRA_TIME_MS, now);
        dop.putExtra(EXTRA_RX_MHZ, rx);
        dop.putExtra(EXTRA_TX_MHZ, tx);
        dop.putExtra(EXTRA_RANGE_RATE, vr);
        send(dop);
        Log.i(TAG, String.format(Locale.US,
                "DOPPLER req=%s catnum=%d seq=%d timeMs=%d rx=%.6f tx=%.6f vr=%+.4f",
                requestId, guardCatnum, seq, now, rx, tx, vr));
    }

    private void exit(String reason) {
        if (!guardActive && guardCatnum < 0) {
            resetCandidate();
            return;
        }
        String oldRequestId = requestId;
        int oldCatnum = guardCatnum;
        Intent exitIntent = new Intent(ACTION_EXIT);
        exitIntent.putExtra(EXTRA_REQUEST_ID, oldRequestId);
        exitIntent.putExtra(EXTRA_CATNUM, oldCatnum);
        exitIntent.putExtra(EXTRA_REASON, reason);
        send(exitIntent);
        Log.i(TAG, String.format(Locale.US, "EXIT req=%s catnum=%d reason=%s",
                oldRequestId, oldCatnum, reason));

        guardActive = false;
        guardCatnum = -1;
        guardName = "";
        requestId = "";
        aosMs = 0;
        seq = 0;
        lastDopplerBucket = -1;
        exitSinceMs = 0;
        resetCandidate();
    }

    private void resetCandidate() {
        candidateCatnum = -1;
        candidateSinceMs = 0;
        candidateAosMs = 0;
    }

    private static void send(Intent intent) {
        try {
            boolean ok = AtakBroadcast.getInstance().sendBroadcast(intent);
            if (!ok) Log.w(TAG, "broadcast not delivered: " + intent.getAction());
        } catch (Throwable t) {
            Log.w(TAG, "broadcast failed: " + intent.getAction(), t);
        }
    }

    private static SatEntry find(List<SatEntry> all, int catnum) {
        if (all == null || catnum <= 0) return null;
        for (SatEntry e : all) {
            if (e != null && e.catnum == catnum) return e;
        }
        return null;
    }

    /**
     * 找包含 now 的那次过境的真实 AOS，作为同一过境的唯一键与 ENTER 的 aosMs。
     * 候选首次出现时算一次并锁住；预报拿不到时回退到候选首次出现时间，仍能保证
     * 同一次覆盖内 key 稳定。
     */
    private static long currentPassAos(SatEntry e, long now) {
        try {
            SatLab lab = SatLab.get();
            if (!lab.hasObserver()) return now;
            double[] obs = lab.observer();
            List<PassPredictor.Pass> ps = PassPredictor.next(
                    e, obs[0], obs[1], obs[2], now - 3 * 3600_000L, 6, 3);
            for (PassPredictor.Pass p : ps) {
                if (now >= p.aosMs && now <= p.losMs) return p.aosMs;
            }
        } catch (Throwable t) {
            Log.w(TAG, "pass lookup failed, fallback to now", t);
        }
        return now;
    }
}
