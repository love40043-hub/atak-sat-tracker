package com.atakmap.plugins.sattracker.atak;

import android.content.Intent;
import android.util.Log;

import com.atakmap.android.ipc.AtakBroadcast;
import com.atakmap.plugins.sattracker.core.PassPredictor;
import com.atakmap.plugins.sattracker.core.SatEntry;
import com.atakmap.plugins.sattracker.core.SatFreqCatalog;
import com.atakmap.plugins.sattracker.core.SatFreqProfile;
import com.atakmap.plugins.sattracker.core.SatLab;
import com.atakmap.plugins.sattracker.core.SatState;

import java.util.List;
import java.util.Locale;

/**
 * 卫星 → APRS 的进程内广播。本模块只发事件，不碰电台/蓝牙/发射机。
 *
 * <p>前台面板 ticker 与 MapComponent 后台 ticker 都调用 {@link #onTick}，
 * 多普勒公式与守候维护只有这一份实现；事件通过 AtakBroadcast 发送
 * （普通 Context.sendBroadcast 收不到 AtakBroadcast 接收器）。</p>
 *
 * <p><b>激活方式：手动。</b>覆盖上穿地平线不再自动进入卫星模式。
 * 用户在主页面先点选目标卫星（焦点星），再点「激活卫星模式」按钮，
 * 才对这颗星发 ENTER 并锁定守候（激活不要求已过境/已进覆盖区）；
 * 守候中每秒发 SAT_DOPPLER；
 * 本次守候真正进过覆盖区（el≥0°）后，仰角下穿 -1.5° 并稳定 3 秒，
 * 或目标丢失 / 手动点「退出卫星模式」时发 EXIT。
 * 这样启动插件或前后两颗星连续入境时，电台不会被意外切进卫星模式，
 * 手动提前激活也能一直等到卫星 AOS。</p>
 */
public final class SatGuardBroadcaster {

    private static final String TAG = "SatTracker.Guard";

    public static final String ACTION_ENTER = "com.atakmap.plugins.sattracker.ENTER_SAT_GUARD_PREP";
    public static final String ACTION_DOPPLER = "com.atakmap.plugins.sattracker.SAT_DOPPLER";
    public static final String ACTION_EXIT = "com.atakmap.plugins.sattracker.EXIT_SAT_GUARD";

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
    /** 以下为电台卫星屏（命令77）所需字段，随 DOPPLER 每秒下发。 */
    public static final String EXTRA_AZ_DEG = "azDeg";
    public static final String EXTRA_RANGE_KM = "rangeKm";
    public static final String EXTRA_SAT_ALT_KM = "satAltKm";
    public static final String EXTRA_NEXT_AOS_SEC = "nextAosSec";

    /** 进入覆盖区：本次守候曾上穿地平线后才武装覆盖退出判定，允许提前激活等待 AOS。 */
    private static final double COVERAGE_ENTER_EL_DEG = 0.0;
    /** 守候退出：下穿地平线后再留 1.5° 滞回，避免在 0° 附近反复进出。 */
    private static final double COVERAGE_EXIT_EL_DEG = -1.5;
    private static final long EXIT_CONFIRM_MS = 3000L;
    private static final double C_KM_S = 299792.458;

    private static final SatGuardBroadcaster INSTANCE = new SatGuardBroadcaster();

    public static SatGuardBroadcaster get() {
        return INSTANCE;
    }

    /**
     * 卫星侧总开关。默认关闭，必须由用户在 UI 里显式打开「APRS连通」。
     * 关闭时不发新事件；若正在守候则立即发 EXIT(reason=disabled)。
     */
    private volatile boolean enabled = false;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean on) {
        if (this.enabled == on) return;
        this.enabled = on;
        Log.i(TAG, "sat guard broadcast " + (on ? "enabled" : "disabled"));
        if (!on && guardActive) exit("disabled");
    }

    /** UI 状态行：开关、守候目标、Doppler 帧号。 */
    public synchronized String statusLine() {
        if (!enabled) return "APRS连通：关";
        if (guardActive) {
            return String.format(Locale.US, "APRS连通：开 · 守候 %s · 第 %d 帧",
                    guardName == null ? String.valueOf(guardCatnum) : guardName, seq);
        }
        return "APRS连通：开 · 等待手动激活";
    }

    /** 主页面「激活 / 退出卫星模式」按钮：仅守候中显示「退出」。 */
    public synchronized boolean isGuardActive() {
        return guardActive;
    }

    public synchronized String guardName() {
        return guardName;
    }

    /**
     * 手动激活前的校验（无副作用），供按钮弹窗提示用。
     * 返回 null 表示可以激活，否则返回给用户看的中文原因。
     */
    public synchronized String activationError(List<SatEntry> all, int preferredCatnum) {
        if (!enabled) return "请先在「星历与数据」打开 APRS连通";
        if (guardActive) return "已在守候 " + guardName;
        SatEntry target = find(all, preferredCatnum);
        if (target == null) return "请先在监控列表点选要跟踪的卫星";
        // 激活不设过境/覆盖门槛：只要选中了有频率档的卫星即可手动进入，
        // 退出判定（仰角下穿 -1.5° 稳定 3 秒等）完全保持原样。
        SatFreqProfile fp = SatFreqCatalog.get().active(target.catnum);
        if (fp == null || !(fp.hasUplink() || fp.hasDownlink())) {
            return target.name + " 没有可用频率档";
        }
        return null;
    }

    /**
     * 手动激活卫星模式：只针对当前焦点星，绝不自动替用户选星。
     * 返回 null 表示成功，否则返回给用户看的中文原因。
     */
    public synchronized String activate(List<SatEntry> all, int preferredCatnum, long now) {
        String err = activationError(all, preferredCatnum);
        if (err != null) return err;
        enter(find(all, preferredCatnum), now);
        return null;
    }

    /**
     * 手动退出本次过境：发 EXIT(reason=manual)，由 APRS 插件发全零命令35
     * 退出卫星频率模式、恢复现场、解 TxGuard、停定时信标。
     * 退出后不会自动重进；想再次进入需由用户重新点「激活卫星模式」。
     */
    public synchronized void forceExit() {
        if (!guardActive) return;
        exit("manual");
    }

    private boolean guardActive;
    private int guardCatnum = -1;
    private String guardName = "";
    private String requestId = "";
    private long aosMs = 0;
    private long seq = 0;
    private long lastDopplerBucket = -1;
    private long exitSinceMs = 0;
    /** 本次守候是否已真正进过覆盖区（el≥0°）；未进过时不启用覆盖退出，支持提前激活。 */
    private boolean coverageReached;
    /** 下次 AOS 的绝对时间（ms）；0=未知。仅在地平线下时用于电台屏倒计时。 */
    private long nextAosAtMs = 0;
    /** 上次扫描下次过境的时间（ms），限制扫描频率。 */
    private long nextAosScanAtMs = 0;

    private SatGuardBroadcaster() {}

    /**
     * 每次解算完成后调用一次。只在守候中维护 Doppler 与退出判定，
     * 未激活时不做任何覆盖触发，避免启动插件或连续过境时电台被自动切走。
     */
    public synchronized void onTick(List<SatEntry> all, int preferredCatnum, long now) {
        if (!enabled || !guardActive) return;
        if (all == null || all.isEmpty()) {
            exit("target_lost");
            return;
        }

        SatEntry target = find(all, guardCatnum);
        SatState st = target == null ? null : target.state;
        if (target == null || st == null || !Double.isFinite(st.el)) {
            exit("target_lost");
            return;
        }
        if (st.el >= COVERAGE_ENTER_EL_DEG) coverageReached = true;
        // 覆盖退出阈值（-1.5° / 3 秒）保持原样，但仅在本次守候真正进过覆盖区后生效；
        // 否则在地平线下手动激活会 3 秒就被 coverage_lost 踢出。
        if (coverageReached && st.el < COVERAGE_EXIT_EL_DEG) {
            if (exitSinceMs <= 0) exitSinceMs = now;
            if (now - exitSinceMs >= EXIT_CONFIRM_MS) exit("coverage_lost");
            return;
        }
        exitSinceMs = 0;
        sendDoppler(target, st, now);
    }

    private void enter(SatEntry target, long now) {
        SatFreqProfile fp = SatFreqCatalog.get().active(target.catnum);
        guardActive = true;
        guardCatnum = target.catnum;
        guardName = target.name == null ? "" : target.name;
        requestId = "satguard-" + target.catnum + "-" + now;
        aosMs = now;
        seq = 0;
        lastDopplerBucket = -1;
        exitSinceMs = 0;
        coverageReached = false;
        nextAosAtMs = 0;
        nextAosScanAtMs = 0;

        Intent enter = new Intent(ACTION_ENTER);
        enter.putExtra(EXTRA_REQUEST_ID, requestId);
        enter.putExtra(EXTRA_CATNUM, target.catnum);
        enter.putExtra(EXTRA_SAT_NAME, guardName);
        enter.putExtra(EXTRA_AOS_MS, aosMs);
        enter.putExtra(EXTRA_EL_DEG, target.state.el);
        enter.putExtra(EXTRA_PROFILE_JSON, fp.toJson().toString());
        send(enter);
        Log.i(TAG, String.format(Locale.US,
                "ENTER req=%s catnum=%d name=%s aosMs=%d el=%.1f profile=%s reason=manual",
                requestId, target.catnum, guardName, aosMs, target.state.el, fp.profileId));

        sendDoppler(target, target.state, now);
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
        // 电台卫星屏（命令77）数据：卫星方位/仰角/斜距/轨道高度/下次 AOS 倒计时
        dop.putExtra(EXTRA_EL_DEG, st.el);
        dop.putExtra(EXTRA_AZ_DEG, st.az);
        dop.putExtra(EXTRA_RANGE_KM, st.rangeKm);
        dop.putExtra(EXTRA_SAT_ALT_KM, st.altKm);
        int nextAosSec = nextAosSeconds(target, st, now);
        dop.putExtra(EXTRA_NEXT_AOS_SEC, nextAosSec);
        send(dop);
        Log.i(TAG, String.format(Locale.US,
                "DOPPLER req=%s catnum=%d seq=%d timeMs=%d rx=%.6f tx=%.6f vr=%+.4f az=%.1f el=%.1f range=%.0f alt=%.0f aosSec=%d",
                requestId, guardCatnum, seq, now, rx, tx, vr,
                st.az, st.el, st.rangeKm, st.altKm, nextAosSec));
    }

    /**
     * 电台屏「下次 AOS」倒计时秒数：当前在覆盖区内返回 0；地平线下用 PassPredictor
     * 找下一次升起时刻（最多 12 小时内），扫描结果缓存，最多每 60 秒重扫一次。
     */
    private int nextAosSeconds(SatEntry target, SatState st, long now) {
        if (Double.isFinite(st.el) && st.el > 0) return 0;
        if (nextAosAtMs > now) {
            return (int) Math.min(65535L, (nextAosAtMs - now + 999L) / 1000L);
        }
        if (now - nextAosScanAtMs >= 60000L) {
            nextAosScanAtMs = now;
            nextAosAtMs = 0;
            try {
                List<PassPredictor.Pass> passes = SatLab.get().passes(target, now, 12, 1);
                if (passes != null && !passes.isEmpty() && passes.get(0).aosMs > now) {
                    nextAosAtMs = passes.get(0).aosMs;
                }
            } catch (Throwable t) {
                Log.w(TAG, "next AOS predict failed", t);
            }
        }
        return nextAosAtMs > now
                ? (int) Math.min(65535L, (nextAosAtMs - now + 999L) / 1000L) : 0;
    }

    private void exit(String reason) {
        if (!guardActive && guardCatnum < 0) return;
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
        coverageReached = false;
        nextAosAtMs = 0;
        nextAosScanAtMs = 0;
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
}
