package com.atakmap.plugins.sattracker.atak;

import android.content.Context;
import android.graphics.drawable.Drawable;

import com.atak.plugins.impl.AbstractPluginTool;

/**
 * 工具栏按钮：点开卫星追踪面板。
 */
public class SatTrackerTool extends AbstractPluginTool {

    public SatTrackerTool(Context context) {
        super(context,
                context.getString(context.getResources().getIdentifier(
                        "app_name", "string", context.getPackageName())),
                context.getString(context.getResources().getIdentifier(
                        "plugin_description", "string", context.getPackageName())),
                toolbarIcon(context),
                SatPaneReceiver.SHOW_PANE);
    }

    private static Drawable toolbarIcon(Context context) {
        try {
            Drawable d = context.getResources().getDrawable(
                    context.getResources().getIdentifier(
                            "ic_sattracker_toolbar", "drawable", context.getPackageName()),
                    context.getTheme());
            if (d != null) {
                d = d.mutate();
                d.clearColorFilter();
            }
            return d;
        } catch (Exception e) {
            return null;
        }
    }
}