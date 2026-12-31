package com.atakmap.plugins.sattracker.atak;

import android.content.Context;
import android.content.SharedPreferences;

/** 卫星插件侧「APRS连通」开关的持久化设置。默认关闭，必须由用户显式打开。 */
public final class SatGuardPrefs {

    private static final String PREFS = "sattracker";
    private static final String KEY_APRS_LINK = "aprs_link_enabled";

    private SatGuardPrefs() {}

    public static boolean isEnabled(Context context) {
        if (context == null) return false;
        try {
            return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_APRS_LINK, false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void setEnabled(Context context, boolean on) {
        if (context == null) return;
        try {
            SharedPreferences.Editor e = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
            e.putBoolean(KEY_APRS_LINK, on);
            e.commit();
        } catch (Throwable ignored) {
        }
    }
}
