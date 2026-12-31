package com.atakmap.plugins.sattracker.atak;

import android.graphics.Bitmap;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;

import com.atakmap.android.maps.MapView;

/**
 * 采样地图实际渲染像素，判断底图偏深还是偏浅。
 *
 * ATAK 的地图画在 GLSurfaceView 上，普通 View.draw 拿不到内容，所以用 PixelCopy
 * 从渲染表面抓一小块（24×24）算平均亮度。抓失败就沿用上次结论，不影响画图。
 */
public final class MapTone {

    public interface Listener {
        void onTone(boolean lightMap);
    }

    private static final long INTERVAL_MS = 30000;
    private static final int THRESHOLD = 150;   // 平均亮度高于此值算浅底图

    private final MapView mapView;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private long lastMs = 0;
    private boolean busy = false;
    private Boolean cached;

    public MapTone(MapView mapView) {
        this.mapView = mapView;
    }

    public Boolean lastKnown() {
        return cached;
    }

    public void sample(long nowMs, Listener l) {
        if (Build.VERSION.SDK_INT < 24) return;
        if (busy || nowMs - lastMs < INTERVAL_MS) {
            if (cached != null) l.onTone(cached);
            return;
        }
        final SurfaceView sv = findSurface(mapView);
        if (sv == null) return;

        lastMs = nowMs;
        busy = true;
        try {
            final Bitmap bmp = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888);
            PixelCopy.request(sv, bmp, result -> {
                busy = false;
                if (result != PixelCopy.SUCCESS) {
                    bmp.recycle();
                    if (cached != null) l.onTone(cached);
                    return;
                }
                boolean light = isLight(bmp);
                bmp.recycle();
                if (cached == null || cached != light) {
                    cached = light;
                    l.onTone(light);
                }
            }, ui);
        } catch (Throwable t) {
            busy = false;
        }
    }

    private static boolean isLight(Bitmap bmp) {
        long sum = 0;
        int n = 0;
        for (int y = 0; y < bmp.getHeight(); y++) {
            for (int x = 0; x < bmp.getWidth(); x++) {
                int c = bmp.getPixel(x, y);
                int a = (c >>> 24) & 0xFF;
                if (a < 200) continue;          // 半透明像素不算数
                int r = (c >> 16) & 0xFF;
                int g = (c >> 8) & 0xFF;
                int b = c & 0xFF;
                sum += (299L * r + 587L * g + 114L * b) / 1000L;
                n++;
            }
        }
        if (n < 24) return false;               // 采样不足，按深底处理
        return (sum / n) > THRESHOLD;
    }

    private static SurfaceView findSurface(View v) {
        if (v instanceof SurfaceView) return (SurfaceView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                SurfaceView s = findSurface(g.getChildAt(i));
                if (s != null && s.getWidth() > 0) return s;
            }
        }
        return null;
    }
}