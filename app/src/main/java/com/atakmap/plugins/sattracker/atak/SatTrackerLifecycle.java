package com.atakmap.plugins.sattracker.atak;

import android.content.Context;

import com.atak.plugins.impl.AbstractPlugin;
import com.atak.plugins.impl.PluginContextProvider;

import gov.tak.api.plugin.IServiceController;

/**
 * 插件生命周期，由 assets/plugin.xml 注册。
 *
 * 这里顺手把插件自己的 Context 存下来：面板布局、字符资源、SharedPreferences 都必须走它，
 * 否则资源 ID 会被拿到 ATAK 的 Resources 里找，直接 Resources$NotFoundException。
 */
public class SatTrackerLifecycle extends AbstractPlugin {

    public static final String PKG = "com.atakmap.plugins.sattracker";

    private static Context pluginContext;

    public SatTrackerLifecycle(IServiceController serviceController) {
        super(serviceController,
                new SatTrackerTool(resolve(serviceController)),
                new SatTrackerMapComponent());
    }

    private static Context resolve(IServiceController sc) {
        try {
            Context c = sc.getService(PluginContextProvider.class).getPluginContext();
            if (c != null) {
                pluginContext = c;
                return c;
            }
        } catch (Throwable ignored) {
        }
        return pluginContext;
    }

    public static Context pluginContext() {
        return pluginContext;
    }

    /** 取插件 Context；生命周期里没拿到时按包名现造一个，最后才退回宿主 Context。 */
    public static Context context(Context fallback) {
        if (pluginContext != null) return pluginContext;
        try {
            pluginContext = fallback.createPackageContext(PKG,
                    Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
            return pluginContext;
        } catch (Throwable t) {
            return fallback;
        }
    }
}