package com.bg6kyt.atak.sattracker.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.bg6kyt.atak.sattracker.core.Astro;
import com.bg6kyt.atak.sattracker.core.SatEntry;
import com.bg6kyt.atak.sattracker.core.SatState;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 卫星列表行，两种形态（都是两行制、行高 38dp）：
 *
 * MODE_WATCH（监控页）：竖条 + 图标 + 名称/编号·周期 + 最右侧「仰角 · 方位」数据列。
 * MODE_ALL（全部卫星页）：竖条 + 图标 + 名称/编号·仰角方位 + **最右侧**勾选框。
 *
 * 行布局用代码拼，避免为一个列表行多带一个 xml。
 */
public class SatListAdapter extends BaseAdapter {

    public static final int MODE_WATCH = 0;
    public static final int MODE_ALL = 1;

    public interface OnRowAction {
        void onToggleTrack(int position);

        void onToggleTrackLine(int position);

        void onRowClick(int position);

        /** 监控页最右的勾选框：只控制地图上显不显示，不影响监控列表。 */
        void onToggleShowMap(int position);
    }

    private final Context ctx;
    private final float density;
    private final int mode;
    private final List<SatEntry> data = new ArrayList<>();
    private int selected = -1;
    private OnRowAction action;

    /** assets/sat_icon.png 只解一次，后面所有行共用，按需着色 */
    private static Bitmap iconBitmap;

    public SatListAdapter(Context c, int mode) {
        this.ctx = c;
        this.mode = mode;
        this.density = c.getResources().getDisplayMetrics().density;
        if (iconBitmap == null) iconBitmap = loadIcon(c);
    }

    private static Bitmap loadIcon(Context c) {
        try (InputStream in = c.getAssets().open("sat_icon.png")) {
            return BitmapFactory.decodeStream(in);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 数据身份指纹：只在「哪几颗、显隐状态」变化时才变，仰角/方位等数值不计入。 */
    private long dataSig = -1;

    private static long signature(List<SatEntry> list) {
        if (list == null) return 0;
        long s = 0;
        for (SatEntry e : list) {
            s = s * 31 + e.catnum;
            s = s * 31 + (e.showOnMap ? 1 : 0);
        }
        return s;
    }

    public void setData(List<SatEntry> list) {
        long sig = signature(list);
        boolean same = (sig == dataSig);
        dataSig = sig;
        // SatEntry 是同一批对象，替换引用即可拿到最新数值；内容没变时不 notify，
        // 否则每秒的 notifyDataSetChanged 会打断 ListView 的滚动/惯性滑动。
        data.clear();
        if (list != null) data.addAll(list);
        if (!same) notifyDataSetChanged();
    }

    public void setSelected(int index) {
        selected = index;
        notifyDataSetChanged();
    }

    public int selected() {
        return selected;
    }

    /**
     * 只刷新屏幕上可见的几行数值，不 notifyDataSetChanged()，因此不会打断滚动。
     * 每秒的仰角/方位刷新走这里；数据集本身没变时 setData 不通知，靠这个方法更新显示。
     */
    public void refreshVisibleRows(android.widget.ListView lv) {
        if (lv == null) return;
        int first = lv.getFirstVisiblePosition();
        int last = lv.getLastVisiblePosition();
        for (int pos = first; pos <= last && pos < data.size(); pos++) {
            View child = lv.getChildAt(pos - first);
            if (child == null) continue;
            ViewHolder h = (ViewHolder) child.getTag();
            if (h == null) continue;
            SatEntry e = data.get(pos);
            h.pos = pos;
            h.name.setText(e.name);
            boolean isFocus = pos == selected;
            h.bar.setBackgroundColor(isFocus ? SkyPlotView.COLOR_CYAN : 0x00000000);
            child.setBackgroundColor(isFocus ? 0x2425D9D9 : 0x00000000);
            if (mode == MODE_WATCH) {
                bindWatch(h, e, e.state, pos);
            } else {
                bindAll(h, e, e.state, pos);
            }
        }
    }

    public void setOnRowAction(OnRowAction a) {
        this.action = a;
    }

    @Override
    public int getCount() {
        return data.size();
    }

    @Override
    public SatEntry getItem(int i) {
        return data.get(i);
    }

    @Override
    public long getItemId(int i) {
        return i;
    }

    @Override
    public View getView(final int position, View convert, ViewGroup parent) {
        ViewHolder h;
        if (convert == null) {
            convert = mode == MODE_WATCH ? buildWatchRow() : buildAllRow();
            h = (ViewHolder) convert.getTag();
        } else {
            h = (ViewHolder) convert.getTag();
        }

        SatEntry e = data.get(position);
        SatState s = e.state;
        h.pos = position;

        h.name.setText(e.name);
        // 焦点星（= 天空图正在画的那颗）整行高亮，和天空图一一对应
        boolean isFocus = position == selected;
        h.bar.setBackgroundColor(isFocus ? SkyPlotView.COLOR_CYAN : 0x00000000);
        convert.setBackgroundColor(isFocus ? 0x2425D9D9 : 0x00000000);

        if (mode == MODE_WATCH) {
            bindWatch(h, e, s, position);
        } else {
            bindAll(h, e, s, position);
        }
        return convert;
    }

    // ---------------- 监控页行：两行文字 + 右侧数据列 ----------------

    private View buildWatchRow() {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int padH = (int) (6 * density);
        row.setPadding(padH, (int) (2 * density), padH, (int) (2 * density));
        row.setMinimumHeight((int) (33 * density));

        TextView bar = new TextView(ctx);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams((int) (3 * density), -2);
        barLp.rightMargin = (int) (6 * density);
        bar.setLayoutParams(barLp);
        bar.setMinHeight((int) (24 * density));

        ImageView icon = new ImageView(ctx);
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams((int) (16 * density), (int) (16 * density));
        icon.setLayoutParams(icLp);
        icon.setImageDrawable(tintedIcon(SkyPlotView.COLOR_CYAN));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, -2, 1f);
        colLp.leftMargin = (int) (6 * density);
        col.setLayoutParams(colLp);

        TextView name = new TextView(ctx);
        name.setTextSize(11.5f);
        name.setSingleLine(true);
        name.setTextColor(0xFFE6EDF0);

        TextView sub = new TextView(ctx);
        sub.setTextSize(8f);
        sub.setSingleLine(true);
        sub.setTextColor(0xFF889199);

        col.addView(name);
        col.addView(sub);

        // 右侧数据列：小字标题 + 仰角/方位，靠右对齐
        LinearLayout dataCol = new LinearLayout(ctx);
        dataCol.setOrientation(LinearLayout.VERTICAL);
        dataCol.setGravity(Gravity.END);
        LinearLayout.LayoutParams dataLp = new LinearLayout.LayoutParams(-2, -2);
        dataLp.leftMargin = (int) (6 * density);
        dataCol.setLayoutParams(dataLp);

        TextView hdr = new TextView(ctx);
        hdr.setTextSize(7.5f);
        hdr.setSingleLine(true);
        hdr.setText("仰角 / 方位");
        hdr.setTextColor(0xFF667076);
        hdr.setGravity(Gravity.END);

        TextView value = new TextView(ctx);
        value.setTextSize(12f);
        value.setSingleLine(true);
        value.setTextColor(0xFF9FB0B6);
        value.setGravity(Gravity.END);

        dataCol.addView(hdr);
        dataCol.addView(value);

        // 最右勾选框：地图显示开关（取消只隐藏地图元素，不从监控列表移除）
        TextView flag = new TextView(ctx);
        flag.setTextSize(15);
        flag.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams flagLp = new LinearLayout.LayoutParams((int) (24 * density), -2);
        flagLp.leftMargin = (int) (2 * density);
        flag.setLayoutParams(flagLp);
        flag.setMinHeight((int) (24 * density));
        flag.setMinWidth((int) (24 * density));

        row.addView(bar);
        row.addView(icon);
        row.addView(col);
        row.addView(dataCol);
        row.addView(flag);

        ViewHolder h = new ViewHolder(bar, flag, icon, name, sub, value);
        row.setTag(h);
        name.setTag(h);
        sub.setTag(h);
        value.setTag(h);
        icon.setTag(h);
        flag.setTag(h);
        row.setOnClickListener(v -> tap(0, v));
        flag.setOnClickListener(v -> tap(3, v));
        return row;
    }

    private void bindWatch(ViewHolder h, SatEntry e, SatState s, int position) {
        double ageH = (System.currentTimeMillis() - Astro.jdToUnixMs(e.epochJd)) / 3600000.0;
        String ageTxt;
        int ageColor;
        if (ageH < 24) {
            ageTxt = String.format(Locale.US, "历元 %.0f h", ageH);
            ageColor = 0xFF889199;
        } else {
            ageTxt = String.format(Locale.US, "历元 %.0f 天", ageH / 24.0);
            ageColor = ageH > 168 ? 0xFFFFB74D : 0xFF889199;
        }
        h.sub.setText(String.format(Locale.US, "%d · 周期 %.0f min · %s", e.catnum, e.periodMinutes(), ageTxt));
        h.sub.setTextColor(ageColor);

        boolean above = s != null && s.el >= 0;
        if (s == null) {
            h.value.setText("—");
        } else {
            h.value.setText(String.format(Locale.US, "%d° · %d°",
                    Math.round(s.el), Math.round(s.az)));
        }
        h.value.setTextColor(position == selected
                ? SkyPlotView.COLOR_CYAN
                : (above && e.showOnMap ? SkyPlotView.COLOR_CYAN : 0xFF666E73));

        if (h.flag != null) {
            h.flag.setText(e.showOnMap ? "☑" : "☐");
            h.flag.setTextColor(e.showOnMap ? SkyPlotView.COLOR_CYAN : 0xFF666E73);
        }

        if (position == selected) {
            // 焦点星：名称用青色加亮，和天空图/状态栏呼应
            h.name.setTextColor(SkyPlotView.COLOR_CYAN);
        } else {
            // 地图上已隐藏的，整行文字压暗，一眼能分出来
            h.name.setTextColor(e.showOnMap ? 0xFFE6EDF0 : 0xFF7A8288);
        }
    }

    // ---------------- 全部卫星页行 ----------------

    private View buildAllRow() {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int padH = (int) (6 * density);
        row.setPadding(padH, (int) (2 * density), padH, (int) (2 * density));
        row.setMinimumHeight((int) (33 * density));

        TextView bar = new TextView(ctx);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams((int) (3 * density), -2);
        barLp.rightMargin = (int) (6 * density);
        bar.setLayoutParams(barLp);
        bar.setMinHeight((int) (24 * density));

        ImageView icon = new ImageView(ctx);
        LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams((int) (17 * density), (int) (17 * density));
        icon.setLayoutParams(icLp);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, -2, 1f);
        colLp.leftMargin = (int) (6 * density);
        col.setLayoutParams(colLp);

        TextView name = new TextView(ctx);
        name.setTextSize(11.5f);
        name.setSingleLine(true);
        name.setTextColor(0xFFE6EDF0);

        TextView sub = new TextView(ctx);
        sub.setTextSize(8f);
        sub.setSingleLine(true);
        sub.setTextColor(0xFF7A8288);

        col.addView(name);
        col.addView(sub);

        // 勾选框放在整行最右侧，紧贴面板右边距
        TextView flag = new TextView(ctx);
        flag.setTextSize(16);
        flag.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams flagLp = new LinearLayout.LayoutParams((int) (28 * density), -2);
        flag.setLayoutParams(flagLp);
        flag.setMinHeight((int) (26 * density));
        flag.setMinWidth((int) (28 * density));

        row.addView(bar);
        row.addView(icon);
        row.addView(col);
        row.addView(flag);

        ViewHolder h = new ViewHolder(bar, flag, icon, name, sub, null);
        row.setTag(h);
        name.setTag(h);
        sub.setTag(h);
        icon.setTag(h);
        flag.setTag(h);
        row.setOnClickListener(v -> tap(0, v));
        flag.setOnClickListener(v -> tap(1, v));
        return row;
    }

    private void bindAll(ViewHolder h, SatEntry e, SatState s, int position) {
        String tail;
        if (s == null) {
            tail = "—";
        } else if (s.el < 0) {
            tail = "地平线下";
        } else {
            tail = String.format(Locale.US, "仰角 %d° · 方位 %d°", Math.round(s.el), Math.round(s.az));
        }
        h.sub.setText(String.format(Locale.US, "%d · %s", e.catnum, tail));

        if (h.flag != null) {
            h.flag.setText(e.tracked ? "☑" : "☐");
            h.flag.setTextColor(e.tracked ? SkyPlotView.COLOR_CYAN : 0xFF666E73);
        }
        h.name.setTextColor(e.tracked
                ? (position == selected ? SkyPlotView.COLOR_CYAN : 0xFFE6EDF0)
                : 0xFF8A9299);
        if (h.icon != null) {
            h.icon.setImageDrawable(tintedIcon(e.tracked ? SkyPlotView.COLOR_CYAN : 0xFF5A6266));
        }
    }

    private Drawable tintedIcon(int color) {
        if (iconBitmap == null) return null;
        BitmapDrawable d = new BitmapDrawable(ctx.getResources(), iconBitmap);
        d.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
        return d;
    }

    /** 点击节流：250ms 内的重复点击直接丢掉，避免连点把地图层刷爆。 */
    private long lastTapMs = 0;

    private void tap(int what, View v) {
        long now = System.currentTimeMillis();
        if (now - lastTapMs < 250) return;
        lastTapMs = now;
        Object tag = v.getTag();
        if (!(tag instanceof ViewHolder)) return;
        int pos = ((ViewHolder) tag).pos;
        if (pos < 0 || pos >= data.size()) return;
        try {
            if (action == null) return;
            if (what == 1) action.onToggleTrack(pos);
            else if (what == 3) action.onToggleShowMap(pos);
            else if (what == 2) action.onToggleTrackLine(pos);
            else action.onRowClick(pos);
        } catch (Throwable t) {
            android.util.Log.w("SatTracker", "row tap failed", t);
        }
    }

    private static final class ViewHolder {
        final TextView bar;
        final TextView flag;
        final ImageView icon;
        final TextView name;
        final TextView sub;
        final TextView value;
        int pos;

        ViewHolder(TextView bar, TextView flag, ImageView icon, TextView name, TextView sub,
                   TextView value) {
            this.bar = bar;
            this.flag = flag;
            this.icon = icon;
            this.name = name;
            this.sub = sub;
            this.value = value;
        }
    }
}
