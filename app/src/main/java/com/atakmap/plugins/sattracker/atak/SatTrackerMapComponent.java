package com.atakmap.plugins.sattracker.atak;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.atakmap.android.dropdown.DropDownMapComponent;
import com.atakmap.android.ipc.AtakBroadcast;
import com.atakmap.android.maps.MapView;
import com.atakmap.plugins.sattracker.core.CloudSatData;
import com.atakmap.plugins.sattracker.core.SatFreqCatalog;
import com.atakmap.plugins.sattracker.core.SatLab;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 插件入口：初始化星历、注册面板广播、起一个后台刷新。
 *
 * 面板没打开时也保持星下点标记移动，与云端卫星网站一致按 1 秒重算；
 * 面板打开时前台接管，这里让位避免重复算。整圈轨迹 60 秒一次。
 */
public final class SatTrackerMapComponent extends DropDownMapComponent {

    private static final String TAG = "SatTracker";

    private SatPaneReceiver pane;
    private SatMapLayer layer;
    private MapView mapView;
    private ScheduledExecutorService background;
    private long lastTrackMs = 0;
    private long lastDiagMs = 0;

    @Override
    public void onCreate(Context context, Intent intent, MapView view) {
        final Context atakCtx = view != null ? view.getContext() : context;
        this.mapView = view != null ? view : MapView.getMapView();

        SatLab lab = SatLab.get();
        // 必须用插件 Context：内置 assets/satellites.tle 和插件资源都在插件包里，
        // 拿 ATAK 的 Context 会读不到资产（返回空星历）。
        final Context pctx = SatTrackerLifecycle.context(atakCtx);
        lab.init(pctx);
        // 频率档案与 TLE 同源插件包：内置种子 + 云端在线层 + 用户覆盖档，面板打开前就准备好
        SatFreqCatalog.get().init(pctx);
        // 云端快照附加数据（别名 / 分类 / 频率档）也在面板打开前载入缓存
        CloudSatData.get().init(pctx);
        // 卫星侧「APRS连通」开关：默认关，只有用户显式打开后才向 APRS 插件广播
        // 开关读写必须统一用 ATAK 宿主 Context：插件代码跑在 ATAK 主进程，
        // 插件包自己的 dataDir 属于另一个 uid，无权写 SharedPreferences。
        boolean aprsLink = SatGuardPrefs.isEnabled(atakCtx);
        SatGuardBroadcaster.get().setEnabled(aprsLink);
        Log.i(TAG, "APRS link switch=" + aprsLink);
        int n = lab.load(lab.store().loadText());
        Log.i(TAG, "TLE loaded: " + n + ", freq profiles: " + SatFreqCatalog.get().profileCount());

        layer = new SatMapLayer(view == null ? MapView.getMapView() : view);
        pane = new SatPaneReceiver(view == null ? MapView.getMapView() : view, layer);

        AtakBroadcast.DocumentedIntentFilter filter = new AtakBroadcast.DocumentedIntentFilter();
        filter.addAction(SatPaneReceiver.SHOW_PANE);
        registerDropDownReceiver(pane, filter);

        background = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "sat-background");
            t.setDaemon(true);
            return t;
        });
        background.scheduleWithFixedDelay(() -> {
            try {
                // 面板开着时前台每秒刷新，这里让位，避免重复算与重复发广播
                if (pane != null && pane.isRunning()) return;
                // 面板关闭/未打开时由后台读蓝箭头更新观测点。
                // 取值与校验和面板共用 SelfMarkerUtil：拒绝 NaN / 0,0 占位 / 无效 GeoPoint。
                // 无定位时清空观测点（站心量变 NaN），但不再整段返回：
                // 星下点/轨迹/覆盖圈只依赖 TLE，仍要照常算、照常画到地图上。
                SelfMarkerUtil.Fix fix = SelfMarkerUtil.read(mapView);
                SatLab bgLab = SatLab.get();
                if (fix == null) bgLab.clearObserver();
                else bgLab.setObserver(fix.lat, fix.lon, fix.altM);
                long now = System.currentTimeMillis();
                bgLab.compute(now);
                // 诊断（每 15 秒一行）：观测点是否有效、有多少颗星有可用星下点/站心数据。
                // 无定位时应看到 observer=N 但 subpoint>0，证明地图卫星解算未被位置门控卡住。
                if (now - lastDiagMs >= 15000) {
                    lastDiagMs = now;
                    int subpoint = 0, station = 0, tracked = 0;
                    for (com.atakmap.plugins.sattracker.core.SatEntry e : bgLab.snapshot()) {
                        if (!e.tracked) continue;
                        tracked++;
                        if (e.state != null && Double.isFinite(e.state.lat)) subpoint++;
                        if (e.state != null && Double.isFinite(e.state.el)) station++;
                    }
                    Log.i(TAG, "diag observer=" + (bgLab.hasObserver() ? "Y" : "N")
                            + " tracked=" + tracked + " subpoint=" + subpoint + " station=" + station);
                }
                // 面板关闭时目标 = 持久化监控列表里第一颗 tracked 星（快照按名称排序）
                int targetCatnum = -1;
                for (com.atakmap.plugins.sattracker.core.SatEntry e : bgLab.snapshot()) {
                    if (e.tracked) { targetCatnum = e.catnum; break; }
                }
                // 与面板前台 ticker 走同一套判定/发送逻辑
                SatGuardBroadcaster.get().onTick(bgLab.snapshot(), targetCatnum, now);
                if (layer != null) {
                    // 覆盖圈必须跟着星下点走；轨迹变化慢，一分钟重画一次就够
                    boolean withTracks = now - lastTrackMs > 60000;
                    if (withTracks) lastTrackMs = now;
                    layer.updateAllOnUi(SatLab.get().snapshot(), now, withTracks);
                }
            } catch (Exception e) {
                Log.w(TAG, "background update failed", e);
            }
        }, 1, 1, TimeUnit.SECONDS);
    }

    @Override
    protected void onDestroyImpl(Context context, MapView view) {
        if (background != null) {
            background.shutdownNow();
            background = null;
        }
        if (pane != null) {
            pane.stopTicker();
            pane.dispose();
            pane = null;
        }
        if (layer != null) {
            layer.clear();
            layer = null;
        }
    }
}