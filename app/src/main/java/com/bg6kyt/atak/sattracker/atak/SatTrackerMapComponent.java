package com.bg6kyt.atak.sattracker.atak;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.atakmap.android.dropdown.DropDownMapComponent;
import com.atakmap.android.ipc.AtakBroadcast;
import com.atakmap.android.maps.MapView;
import com.bg6kyt.atak.sattracker.core.SatLab;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 插件入口：初始化星历、注册面板广播、起一个低频后台刷新。
 *
 * 面板没打开时也保持星下点标记移动，节奏放慢到 30 秒，省电。
 */
public final class SatTrackerMapComponent extends DropDownMapComponent {

    private static final String TAG = "SatTracker";

    private SatPaneReceiver pane;
    private SatMapLayer layer;
    private ScheduledExecutorService background;
    private long lastTrackMs = 0;

    @Override
    public void onCreate(Context context, Intent intent, MapView view) {
        final Context atakCtx = view != null ? view.getContext() : context;

        SatLab lab = SatLab.get();
        // 必须用插件 Context：内置 assets/satellites.tle 和插件资源都在插件包里，
        // 拿 ATAK 的 Context 会读不到资产（返回空星历）。
        lab.init(SatTrackerLifecycle.context(atakCtx));
        int n = lab.load(lab.store().loadText());
        Log.i(TAG, "TLE loaded: " + n);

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
                if (!SatLab.get().hasObserver()) return;
                // 面板开着时前台每秒刷新，这里让位，避免重复算
                if (pane != null && pane.isRunning()) return;
                long now = System.currentTimeMillis();
                SatLab.get().compute(now);
                if (layer != null) {
                    // 覆盖圈必须跟着星下点走；轨迹变化慢，一分钟重画一次就够
                    boolean withTracks = now - lastTrackMs > 60000;
                    if (withTracks) lastTrackMs = now;
                    layer.updateAllOnUi(SatLab.get().snapshot(), now, withTracks);
                }
            } catch (Exception e) {
                Log.w(TAG, "background update failed", e);
            }
        }, 5, 5, TimeUnit.SECONDS);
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