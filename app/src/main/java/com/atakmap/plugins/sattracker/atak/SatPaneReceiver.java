package com.atakmap.plugins.sattracker.atak;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.hardware.GeomagneticField;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import com.atakmap.android.dropdown.DropDown;
import com.atakmap.android.dropdown.DropDownReceiver;
import com.atakmap.android.maps.MapView;
import com.atakmap.plugins.sattracker.R;
import com.atakmap.plugins.sattracker.core.Astro;
import com.atakmap.plugins.sattracker.core.CloudSatData;
import com.atakmap.plugins.sattracker.core.PassPredictor;
import com.atakmap.plugins.sattracker.core.SatFreqCatalog;
import com.atakmap.plugins.sattracker.core.SatFreqProfile;
import com.atakmap.plugins.sattracker.core.SatEntry;
import com.atakmap.plugins.sattracker.core.SatLab;
import com.atakmap.plugins.sattracker.core.SatState;
import com.atakmap.plugins.sattracker.core.SatPalette;
import com.atakmap.plugins.sattracker.core.SatStore;
import com.atakmap.plugins.sattracker.core.Tle;
import com.atakmap.plugins.sattracker.core.TleUpdater;
import com.atakmap.plugins.sattracker.ui.CompassRulerView;
import com.atakmap.plugins.sattracker.ui.ElevationRulerView;
import com.atakmap.plugins.sattracker.ui.SatListAdapter;
import com.atakmap.plugins.sattracker.ui.SkyPlotView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 右侧滑出面板：天空图 + 时间轴 + 卫星列表 + 操作按钮。
 */
public class SatPaneReceiver extends DropDownReceiver implements DropDown.OnStateListener,
        SensorHeading.Listener {

    public static final String SHOW_PANE = "com.atakmap.plugins.sattracker.SHOW_PANE";

    private static final String PREFS = "sattracker";
    private static final String KEY_URL = "source_url";
    private static final String KEY_URL2 = "source_url2";   // 补充源，只补主源里没有的卫星
    private static final String KEY_MODE = "device_up";
    private static final String KEY_TOL = "tolerance";
    private static final String KEY_PALETTE = "palette_mode";   // 0 自动 / 1 深底 / 2 浅底
    private static final String KEY_SRC_MODE = "source_mode";  // online / local
    private static final String KEY_LOCAL_PATH = "local_path";

    private static final String DEFAULT_URL = "https://bh3hni.cn/tle.txt";
    private static final String DEFAULT_LOCAL = "/sdcard/atak/tools/sattracker/satellites.tle";

    private final SatLab lab = SatLab.get();
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final AtomicBoolean computing = new AtomicBoolean(false);

    private final SensorHeading sensor;
    private final SatMapLayer mapLayer;

    private View root;
    private View pane;
    private View allPage;
    private View ephemPage;
    private SkyPlotView sky;
    /** 监控页列表：只显示正在跟踪的卫星 */
    private ListView lvSats;
    /** 全部卫星页列表：勾选框在每行最右 */
    private ListView lvAll;
    private TextView tvInfo;
    private TextView tvSkyInfo;
    private TextView tvStatus;
    private TextView btnSatMode;
    private TextView btnMode;
    private CompassRulerView compassRuler;
    private ElevationRulerView elevationRuler;
    private TextView tvHeading;
    private TextView tvWatched;
    private TextView tvEmpty;
    private TextView tvAllCount;
    private TextView tvAllPage;
    private TextView btnFilterAll;
    private TextView btnCategory;
    private TextView tvCloudInfo;
    private TextView btnPrevAll;
    private TextView btnNextAll;
    private SatListAdapter watchAdapter;
    private SatListAdapter allAdapter;
    private TextView tvEphemCount;
    private TextView tvEphemEpoch;
    private TextView tvEphemAge;
    private TextView tvEphemWhen;
    private TextView tvEphemSource;
    private TextView tvEphemArchive;
    private TextView tvFreqSummary;
    private TextView tvAprsLinkSummary;

    /** 每页行数：上百颗卫星时靠翻页代替滚动，保证每一行都点得到 */
    private static final int PAGE_SIZE = 50;
    /** 同时跟踪的上限：地图上标记、覆盖圈、轨迹都按这个数控制，超过就不给勾 */
    private static final int MAX_TRACKED = 5;
    private int page = 0;
    private int pages = 1;
    private String filter = "";
    /** 云端卫星分类组 id，空串 = 全部分类 */
    private String categoryId = "";
    private boolean onlyTracked = false;
    /** 当前焦点卫星（天空图/过境预报/轨迹都跟着它），-1 = 没选 */
    private volatile int focusCatnum = -1;
    /** 监控页当前绑定的条目（adapter 的 position 对应这里） */
    private final List<SatEntry> watchItems = new ArrayList<>();
    /** 全部页当前页真正绑给列表的条目 */
    private final List<SatEntry> viewItems = new ArrayList<>();

    private SharedPreferences prefs;
    private MapTone tone;
    private int paletteMode = 0;
    private boolean deviceUp = false;
    private double tolerance = 5.0;
    private long lastMarkerMs = 0;
    private long lastGeomMs = 0;
    private long lastFootMs = 0;
    private boolean running = false;

    /**
     * 与云端卫星网站一致：星下点标记与覆盖圈每 1 秒重算重画（网站是
     * setInterval(..., 1e3) + Date.now() 现算 SGP4 后直接 setLatLng）。
     * 整圈轨迹采样点上百个、变化慢，仍保持 15 秒一次，避免每拍重建多边形。
     */
    private static final long MARKER_INTERVAL_MS = 1000;
    private static final long FOOTPRINT_INTERVAL_MS = 1000;
    private static final long TRACK_INTERVAL_MS = 15000;

    /** 面板是否正在前台刷新；前台时后台任务让位，避免重复计算。 */
    public boolean isRunning() {
        return running;
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            refreshOnce();
            ui.postDelayed(this, 1000);
        }
    };

    public SatPaneReceiver(MapView mapView, SatMapLayer layer) {
        super(mapView);
        this.mapLayer = layer;
        this.sensor = new SensorHeading(mapView.getContext());
        this.sensor.setListener(this);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (!SHOW_PANE.equals(intent.getAction())) return;
        // 这里的 context 是 ATAK 的，插件资源（R.layout/R.string）必须用插件 Context 加载，
        // 否则会抛 Resources$NotFoundException: Resource ID 0x7f...
        final Context pctx = SatTrackerLifecycle.context(
                getMapView() != null ? getMapView().getContext() : context);
        if (root == null) {
            // 一个外层容器装三页：监控页 + 全部卫星页 + 星历与数据页，切换只改可见性，
            // 这样各页的滚动位置、筛选项、输入状态都留得住。
            android.widget.FrameLayout holder = new android.widget.FrameLayout(pctx);
            pane = LayoutInflater.from(pctx).inflate(R.layout.sat_pane, holder, false);
            allPage = LayoutInflater.from(pctx).inflate(R.layout.sat_all, holder, false);
            ephemPage = LayoutInflater.from(pctx).inflate(R.layout.sat_ephem, holder, false);
            holder.addView(pane, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));
            holder.addView(allPage, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));
            holder.addView(ephemPage, new android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT));
            allPage.setVisibility(View.GONE);
            ephemPage.setVisibility(View.GONE);
            root = holder;
            bind(pane);
            bindAllPage(allPage);
            bindEphemPage(ephemPage);
        }
        // showDropDown 四个比例参数顺序 = 横屏宽, 横屏高, 竖屏宽, 竖屏高
        // （已反编译 ATAK SDK 核对：pw/ph 对应第3、4个参数，lw/lh 对应第1、2个；
        //   并对照 ATAK 自带插件写法 HALF_WIDTH,FULL_HEIGHT,FULL_WIDTH,HALF_HEIGHT 验证）
        // 宽度：手机竖屏窄屏占满宽度（塞不下天空图+列表），平板按 40% 宽
        final double w = paneWidth();
        // 第2个参数是横屏高 → 保持全高；第4个参数是竖屏高 → 限半屏，上半屏让给地图
        showDropDown(root, w, FULL_HEIGHT, w, HALF_HEIGHT, this);
        autoRefreshIfStale();
    }

    /** 星历停放超过这么多小时，打开面板时自动拉一次（静默，失败不打扰） */
    private static final long AUTO_REFRESH_MS = 6L * 3600 * 1000L;
    private long lastAutoMs = 0;

    private void autoRefreshIfStale() {
        try {
            if (isLocalSource()) return;
            long now = System.currentTimeMillis();
            if (now - lastAutoMs < 30L * 60 * 1000L) return;
            long ts = lab.store().readMetaCached().optLong("lastUpdateMs", 0);
            if (ts > 0 && now - ts < AUTO_REFRESH_MS) return;
            lastAutoMs = now;
            doUpdateNow(true);
        } catch (Throwable ignored) {
        }
    }

    /** 平板上面板宽度（占屏幕宽度的比例），比半屏再瘦一点，地图能多露一些。 */
    private static final double PAD_WIDTH = 0.40;

    /** 屏幕可用宽度 < 600dp 视为手机，面板占满；否则按平板 40% 宽。 */
    private double paneWidth() {
        try {
            android.util.DisplayMetrics dm = getMapView().getResources().getDisplayMetrics();
            double dp = dm.widthPixels * 160.0 / dm.densityDpi;
            return dp < 600 ? FULL_WIDTH : PAD_WIDTH;
        } catch (Throwable t) {
            return PAD_WIDTH;
        }
    }

    /** 插件版本号：构建常量优先，取不到再查包管理器，最后给个占位。 */
    private static String pluginVersion(Context ctx) {
        try {
            String v = com.atakmap.plugins.sattracker.BuildConfig.PLUGIN_VERSION;
            if (v != null && !v.trim().isEmpty()) return v.trim();
        } catch (Throwable ignored) {
        }
        try {
            String v = ctx.getPackageManager()
                    .getPackageInfo("com.atakmap.plugins.sattracker", 0).versionName;
            if (v != null && !v.trim().isEmpty()) {
                int sp = v.indexOf(' ');
                return sp > 0 ? v.substring(0, sp) : v;
            }
        } catch (Throwable ignored) {
        }
        return "?";
    }

    private void bind(View v) {
        prefs = v.getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        deviceUp = prefs.getBoolean(KEY_MODE, false);
        tolerance = prefs.getFloat(KEY_TOL, 5f);
        paletteMode = prefs.getInt(KEY_PALETTE, 0);
        tone = new MapTone(getMapView());
        applyPalette(false);

        sky = v.findViewById(R.id.skyPlot);
        lvSats = v.findViewById(R.id.lvSats);
        tvEmpty = v.findViewById(R.id.tvEmpty);
        tvInfo = v.findViewById(R.id.tvInfo);
        tvSkyInfo = v.findViewById(R.id.tvSkyInfo);
        tvStatus = v.findViewById(R.id.tvStatus);
        btnSatMode = v.findViewById(R.id.btnSatMode);
        btnMode = v.findViewById(R.id.btnMode);
        compassRuler = v.findViewById(R.id.compassRuler);
        elevationRuler = v.findViewById(R.id.elevationRuler);
        tvHeading = v.findViewById(R.id.tvHeading);
        tvWatched = v.findViewById(R.id.tvWatched);

        // 底部版本号：优先用构建时的 PLUGIN_VERSION，取不到再问包管理器
        View tvVer = v.findViewById(R.id.tvVersion);
        if (tvVer instanceof TextView) {
            String ver = pluginVersion(v.getContext());
            ((TextView) tvVer).setText("卫星追踪 v" + ver);
        }

        sky.setMode(deviceUp);
        sky.setTolerance(tolerance);
        btnMode.setText(deviceUp ? "设备朝上" : "北向上");

        // 监控页列表：只放勾选跟踪的那几颗，最多 5 行，不需要翻页
        watchAdapter = new SatListAdapter(v.getContext(), SatListAdapter.MODE_WATCH);
        watchAdapter.setData(watchItems);
        lvSats.setAdapter(watchAdapter);
        lvSats.setOnItemClickListener((parent, view, position, id) -> focusAt(position, watchItems));
        // 监控行长按 3 秒选频率由 adapter 在行上自己计时（见 onRowLongPress 回调）。

        watchAdapter.setOnRowAction(new SatListAdapter.OnRowAction() {
            @Override
            public void onToggleTrack(int position) {
                try {
                    toggleTrack(watchItems, watchAdapter, position);
                } catch (Throwable t) {
                    Log.w("SatTracker", "toggle track failed", t);
                }
            }

            @Override
            public void onToggleTrackLine(int position) {
                try {
                    toggleTrackLine(watchItems, position);
                } catch (Throwable t) {
                    Log.w("SatTracker", "toggle line failed", t);
                }
            }

            @Override
            public void onRowClick(int position) {
                try {
                    focusAt(position, watchItems);
                } catch (Throwable t) {
                    Log.w("SatTracker", "row click failed", t);
                }
            }

            @Override
            public void onToggleShowMap(int position) {
                try {
                    toggleShowMap(watchItems, watchAdapter, position);
                } catch (Throwable t) {
                    Log.w("SatTracker", "toggle show map failed", t);
                }
            }

            @Override
            public void onRowLongPress(int position) {
                if (position < 0 || position >= watchItems.size()) return;
                int catnum = watchItems.get(position).catnum;
                // 长按的这颗设为焦点，天空图侧边与过境预报同步指向它
                focusCatnum = catnum;
                rebuildPage();
                refreshOnce();
                showFreqProfileDialog(catnum);
            }
        });

        v.findViewById(R.id.btnMode).setOnClickListener(x -> {
            deviceUp = !deviceUp;
            sky.setMode(deviceUp);
            btnMode.setText(deviceUp ? "设备朝上" : "北向上");
            prefs.edit().putBoolean(KEY_MODE, deviceUp).apply();
            sky.clearTrails();
        });

        v.findViewById(R.id.btnPass).setOnClickListener(x -> showPassDialog());
        btnSatMode.setOnClickListener(x -> showSatModeDialog());
        // 更新TLE / 导入TLE / 星历源 都挪到「星历与数据」页了，这里只留入口
        // 长按 ⚙ 切配色（信息行已收进天空图侧边，配色入口跟着挪到这里）
        View btnEphem = v.findViewById(R.id.btnEphem);
        btnEphem.setOnClickListener(x -> showPage(ephemPage));
        btnEphem.setOnLongClickListener(x -> {
            showPaletteDialog();
            return true;
        });

        // 长按天空图调容差
        sky.setOnLongClickListener(x -> {
            showToleranceDialog();
            return true;
        });
    }

    /** 全部卫星页：筛选 + 勾选（勾选框在每行最右）+ 翻页。 */
    private void bindAllPage(View v) {
        lvAll = v.findViewById(R.id.lvAll);
        tvAllCount = v.findViewById(R.id.tvAllCount);
        tvAllPage = v.findViewById(R.id.tvAllPage);
        btnFilterAll = v.findViewById(R.id.btnFilterAll);
        btnCategory = v.findViewById(R.id.btnCategory);
        btnPrevAll = v.findViewById(R.id.btnPrevAll);
        btnNextAll = v.findViewById(R.id.btnNextAll);

        v.findViewById(R.id.btnBack).setOnClickListener(x -> showPage(ephemPage));
        btnFilterAll.setOnClickListener(x -> showFilterDialog());
        btnCategory.setOnClickListener(x -> showCategoryDialog());
        btnPrevAll.setOnClickListener(x -> {
            if (page > 0) {
                page--;
                rebuildPage();
                refreshOnce();
            }
        });
        btnNextAll.setOnClickListener(x -> {
            page++;
            rebuildPage();
            refreshOnce();
        });

        allAdapter = new SatListAdapter(v.getContext(), SatListAdapter.MODE_ALL);
        allAdapter.setData(viewItems);
        lvAll.setAdapter(allAdapter);
        // 这一页点行就是勾选/取消，勾选框本身也走同一条路
        lvAll.setOnItemClickListener((parent, view, position, id) -> {
            try {
                toggleTrack(viewItems, allAdapter, position);
            } catch (Throwable t) {
                Log.w("SatTracker", "all row click failed", t);
            }
        });
        // 长按 = 开/关这颗的轨迹与覆盖圈
        lvAll.setOnItemLongClickListener((parent, view, position, id) -> {
            try {
                toggleTrackLine(viewItems, position);
            } catch (Throwable t) {
                Log.w("SatTracker", "long press failed", t);
            }
            return true;
        });

        allAdapter.setOnRowAction(new SatListAdapter.OnRowAction() {
            @Override
            public void onToggleTrack(int position) {
                try {
                    toggleTrack(viewItems, allAdapter, position);
                } catch (Throwable t) {
                    Log.w("SatTracker", "toggle track failed", t);
                }
            }

            @Override
            public void onToggleTrackLine(int position) {
                try {
                    toggleTrackLine(viewItems, position);
                } catch (Throwable t) {
                    Log.w("SatTracker", "toggle line failed", t);
                }
            }

            @Override
            public void onRowClick(int position) {
                try {
                    toggleTrack(viewItems, allAdapter, position);
                } catch (Throwable t) {
                    Log.w("SatTracker", "row click failed", t);
                }
            }

            @Override
            public void onToggleShowMap(int position) {
                try {
                    toggleShowMap(viewItems, allAdapter, position);
                } catch (Throwable t) {
                    Log.w("SatTracker", "toggle show map failed", t);
                }
            }

            @Override
            public void onRowLongPress(int position) {
                // 全部卫星页用系统长按切换轨迹，3 秒频率入口只在监控页有效
            }
        });
    }

    /** 三页共用一个入口：显示哪页就把另外两页藏起来，滚动位置不动。 */
    private void showPage(View target) {
        if (pane == null || allPage == null || ephemPage == null || target == null) return;
        rebuildPage();
        pane.setVisibility(target == pane ? View.VISIBLE : View.GONE);
        allPage.setVisibility(target == allPage ? View.VISIBLE : View.GONE);
        ephemPage.setVisibility(target == ephemPage ? View.VISIBLE : View.GONE);
        if (target == ephemPage) updateEphemInfo();
        refreshOnce();
    }

    /** 星历与数据页：更新 / 导入 / 星历源 + 存档导出恢复。 */
    private void bindEphemPage(View v) {
        tvEphemCount = v.findViewById(R.id.tvEphemCount);
        tvEphemEpoch = v.findViewById(R.id.tvEphemEpoch);
        tvEphemAge = v.findViewById(R.id.tvEphemAge);
        tvEphemWhen = v.findViewById(R.id.tvEphemWhen);
        tvEphemSource = v.findViewById(R.id.tvEphemSource);
        tvEphemArchive = v.findViewById(R.id.tvEphemArchive);
        tvFreqSummary = v.findViewById(R.id.tvFreqSummary);
        tvAprsLinkSummary = v.findViewById(R.id.tvAprsLinkSummary);
        tvCloudInfo = v.findViewById(R.id.tvCloudInfo);

        View rowAprsLink = v.findViewById(R.id.rowAprsLink);
        if (rowAprsLink != null) {
            rowAprsLink.setOnClickListener(x -> {
                boolean on = !SatGuardBroadcaster.get().isEnabled();
                // 必须用 ATAK 主 MapView 的 Context：面板 v.getContext() 带的是插件资源 Context，
                // 写进去的偏好会让主进程读不到；插件私有 dataDir 又属于另一个 uid，也写不了。
                Context storeCtx = MapView.getMapView() != null
                        ? MapView.getMapView().getContext() : v.getContext();
                Log.i("SatTracker", "toggle ctx=" + storeCtx.getPackageName() + " on=" + on);
                SatGuardPrefs.setEnabled(storeCtx, on);
                SatGuardBroadcaster.get().setEnabled(on);
                updateAprsLinkUi();
                updateSatModeButton();
                Toast.makeText(root.getContext(),
                        on ? "APRS连通已开启：点主页面「激活卫星模式」选择目标星"
                           : "APRS连通已关闭：不再向 APRS 插件广播",
                        Toast.LENGTH_SHORT).show();
            });
        }
        updateAprsLinkUi();

        View tvVer = v.findViewById(R.id.tvVersionEphem);
        if (tvVer instanceof TextView) {
            ((TextView) tvVer).setText("卫星追踪 v" + pluginVersion(v.getContext()));
        }

        v.findViewById(R.id.btnEphemBack).setOnClickListener(x -> showPage(pane));
        v.findViewById(R.id.rowEphemAll).setOnClickListener(x -> showPage(allPage));
        v.findViewById(R.id.rowEphemFreq).setOnClickListener(x -> showFreqSatDialog());
        v.findViewById(R.id.rowEphemUpdate).setOnClickListener(x -> showUpdateDialog());
        v.findViewById(R.id.rowEphemImport).setOnClickListener(x -> showImportDialog());
        v.findViewById(R.id.rowEphemBundle).setOnClickListener(x -> showBundleDialog());
        v.findViewById(R.id.rowEphemSource).setOnClickListener(x -> showSourceDialog());
        v.findViewById(R.id.btnEphemExport).setOnClickListener(x -> exportArchive());
        v.findViewById(R.id.btnEphemRestore).setOnClickListener(x -> restoreArchive());
        updateEphemInfo();
    }

    /** 「APRS连通」开关状态行：开关 + 当前守候状态。 */
    private void updateAprsLinkUi() {
        if (tvAprsLinkSummary == null) return;
        boolean on = SatGuardBroadcaster.get().isEnabled();
        String text = "与 APRS-IS-feed 插件联动 · 当前：关闭";
        if (on) {
            text = "与 APRS-IS-feed 插件联动 · 当前：开启（过境不自动激活，需点主页面「激活卫星模式」）\n"
                    + SatGuardBroadcaster.get().statusLine();
        }
        tvAprsLinkSummary.setText(text);
        tvAprsLinkSummary.setTextColor(on ? 0xFF25D9D9 : 0xFF8A9299);
    }

    /** 频率档案状态卡：内置档数 / 有档案的卫星数 / 焦点星当前激活档。 */
    private void updateFreqSummary() {
        if (tvFreqSummary == null) return;
        SatFreqCatalog cat = SatFreqCatalog.get();
        StringBuilder sb = new StringBuilder();
        sb.append(cat.satellites().size()).append(" 颗星 · ")
                .append(cat.profileCount()).append(" 个频率档");
        SatEntry focus = focusEntry(lab.snapshot());
        if (focus == null) {
            sb.append("\n焦点星：未选择");
        } else {
            SatFreqProfile p = cat.active(focus.catnum);
            sb.append("\n焦点 ").append(focus.name).append("：");
            if (p == null) {
                sb.append("暂无频率档案");
            } else {
                sb.append(p.label).append(" · ")
                        .append(String.format(Locale.US, "%.3f/%.3f MHz",
                                p.uplinkMHz, p.downlinkMHz));
            }
        }
        sb.append("\n点这里选卫星和频率档");
        tvFreqSummary.setText(sb.toString());
    }

    /** 刷星历页的状态卡与存档信息（每秒的界面刷新也会顺手调一次）。 */
    private void updateEphemInfo() {
        if (tvEphemCount == null) return;
        updateFreqSummary();
        updateAprsLinkUi();
        List<SatEntry> all = lab.snapshot();
        JSONObject m = lab.store().readMetaCached();
        long ts = m.optLong("lastUpdateMs", 0);

        tvEphemCount.setText(all.size() + " 颗");

        // 历元范围取最早/最晚两条
        double minJd = Double.MAX_VALUE, maxJd = -Double.MAX_VALUE;
        for (SatEntry e : all) {
            if (e.epochJd < minJd) minJd = e.epochJd;
            if (e.epochJd > maxJd) maxJd = e.epochJd;
        }
        SimpleDateFormat df = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
        if (maxJd > 0) {
            tvEphemEpoch.setText("历元 " + df.format(new Date(jdToMs(minJd)))
                    + " → " + df.format(new Date(jdToMs(maxJd))));
        } else {
            tvEphemEpoch.setText("历元 —");
        }

        boolean local = isLocalSource();
        long ageDays = ts == 0 ? -1 : (System.currentTimeMillis() - ts) / 86400000L;
        String age;
        if (ts == 0) {
            age = "内置样例星历，位置不可信，先更新一次";
        } else if (ageDays > 7) {
            age = "TLE 已 " + ageDays + " 天，过期了，建议更新";
        } else if (ageDays >= 1) {
            age = "TLE " + ageDays + " 天前";
        } else {
            age = "TLE " + Math.max(1, (System.currentTimeMillis() - ts) / 3600000L) + " 小时前";
        }
        tvEphemAge.setText(age + " · 来源 " + (local ? "本地文件" : hostOf(sourcePair()[0])));
        tvEphemAge.setTextColor(ts == 0 || ageDays > 7 ? 0xFFFFB74D : 0xFF8A9299);

        tvEphemWhen.setText(ts == 0
                ? "从未更新"
                : "上次更新 " + new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(ts)));

        if (tvCloudInfo != null) {
            tvCloudInfo.setText(CloudSatData.get().summary());
            tvCloudInfo.setTextColor(CloudSatData.get().available() ? 0xFF25D9D9 : 0xFF8A9299);
        }

        int srcMode = currentMode();
        String srcTxt = "当前星历源：" + MODE_NAMES[srcMode];
        if (srcMode >= 3) {
            String[] pr = sourcePair();
            srcTxt += "\n" + hostOf(pr[0]);
            if (!pr[1].isEmpty()) srcTxt += "\n补充：" + hostOf(pr[1]);
        }
        tvEphemSource.setText(local ? "当前本地文件：" + localPath() : srcTxt);

        boolean hasBackup = lab.store().hasBackup();
        tvEphemArchive.setText("主存档 " + all.size() + " 条 · "
                + (hasBackup ? "副本可用" : "暂无副本")
                + "\n存于插件私有目录，换星历不影响");
        View rb = ephemPage == null ? null : ephemPage.findViewById(R.id.btnEphemRestore);
        if (rb != null) rb.setAlpha(hasBackup ? 1f : 0.4f);
    }

    /** JD → 毫秒（Julian Date 2440587.5 = 1970-01-01）。 */
    private static long jdToMs(double jd) {
        return (long) ((jd - 2440587.5) * 86400000.0);
    }

    /** 只取地址里的主机名，状态卡一行放得下。 */
    private static String hostOf(String url) {
        try {
            java.net.URI u = new java.net.URI(url);
            String h = u.getHost();
            return h == null ? url : h;
        } catch (Throwable t) {
            return url;
        }
    }

    private void exportArchive() {
        try {
            lab.store().copyToShared();
            Toast.makeText(root.getContext(), "已导出到 " + lab.store().sharedFile().getAbsolutePath(),
                    Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(root.getContext(), "导出失败：" + t.getClass().getSimpleName(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void restoreArchive() {
        if (!lab.store().hasBackup()) {
            Toast.makeText(root.getContext(), "没有可用备份", Toast.LENGTH_SHORT).show();
            return;
        }
        showSafe(dlg()
                .setTitle("从备份恢复")
                .setMessage("用上一版存档覆盖当前星历表，勾选的卫星按编号尽量保留。")
                .setPositiveButton("恢复", (d, w) -> {
                    if (lab.store().restoreBackup()) {
                        int n = lab.load(lab.store().loadText());
                        lab.persistTracked();
                        rebuildPage();
                        updateAllLabel();
                        updateEphemInfo();
                        lastGeomMs = 0;
                        lastFootMs = 0;
                        Toast.makeText(root.getContext(), "已恢复 " + n + " 颗", Toast.LENGTH_SHORT).show();
                    } else {
                        Toast.makeText(root.getContext(), "没有可用备份", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null));
    }

    /** 点行 = 把这颗设成焦点：天空图、过境预报、地图轨迹都跟着它。 */
    private void focusAt(int position, List<SatEntry> src) {
        if (position < 0 || position >= src.size()) return;
        focusCatnum = src.get(position).catnum;
        sky.clearTrails();
        lastGeomMs = 0;
        lastFootMs = 0;
        rebuildPage();
        refreshOnce();
    }

    private void toggleTrack(List<SatEntry> src, SatListAdapter ad, int position) {
        if (position < 0 || position >= src.size()) return;
        SatEntry e = src.get(position);
        if (!e.tracked && countTracked() >= MAX_TRACKED) {
            Toast.makeText(root.getContext(),
                    "最多同时跟踪 " + MAX_TRACKED + " 颗，先取消一颗再勾",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        e.tracked = !e.tracked;
        if (e.tracked) {
            focusCatnum = e.catnum;
            // 新勾进监控列表的一律默认在地图上显示（右侧勾选框默认勾上）
            e.showOnMap = true;
        }
        lab.persistTracked();
        try {
            if (ad != null) ad.notifyDataSetChanged();
        } catch (Throwable ignored) {
        }
        lastGeomMs = 0;
        lastFootMs = 0;
        rebuildPage();
        refreshOnce();
    }

    /**
     * 监控页最右勾选框：只开关这颗星在地图上的显示（标记/轨迹/覆盖圈），
     * 依旧留在监控列表里、天空图照旧画，方便临时收拾地图不被一颗星挡住。
     */
    private void toggleShowMap(List<SatEntry> src, SatListAdapter ad, int position) {
        if (position < 0 || position >= src.size()) return;
        SatEntry e = src.get(position);
        e.showOnMap = !e.showOnMap;
        Toast.makeText(root.getContext(),
                e.showOnMap ? (e.name + " 已显示在地图") : (e.name + " 已从地图隐藏"),
                Toast.LENGTH_SHORT).show();
        // 三个刷新节流全部清零，勾完立刻生效，不用等下一个周期
        lastMarkerMs = 0;
        lastGeomMs = 0;
        lastFootMs = 0;
        try {
            if (ad != null) ad.notifyDataSetChanged();
        } catch (Throwable ignored) {
        }
        refreshOnce();
    }

    private void toggleTrackLine(List<SatEntry> src, int position) {
        if (position < 0 || position >= src.size()) return;
        SatEntry e = src.get(position);
        e.showTrack = !e.showTrack;
        e.showFootprint = !e.showFootprint;
        Toast.makeText(root.getContext(),
                e.showTrack ? "已开轨迹/覆盖" : "已关轨迹/覆盖",
                Toast.LENGTH_SHORT).show();
        lastGeomMs = 0;
        lastFootMs = 0;
    }

    // ---------------- 配色 ----------------

    private void applyPalette(boolean lightMap) {
        SatPalette p;
        if (paletteMode == 1) p = SatPalette.DARK;
        else if (paletteMode == 2) p = SatPalette.LIGHT;
        else p = SatPalette.of(lightMap);
        if (mapLayer.setPalette(p)) {
            lastGeomMs = 0;
            lastFootMs = 0;
        }
    }

    private void showPaletteDialog() {
        final String[] items = {"自动（按底图明暗）", "深色底图 · 亮青", "浅色底图 · 深青"};
        showSafe(dlg()
                .setTitle("轨迹/覆盖圈配色")
                .setSingleChoiceItems(items, paletteMode, (d, which) -> {
                    paletteMode = which;
                    prefs.edit().putInt(KEY_PALETTE, which).apply();
                    if (which == 0) {
                        Boolean last = tone == null ? null : tone.lastKnown();
                        applyPalette(last != null && last);
                    } else {
                        applyPalette(false);
                    }
                    d.dismiss();
                })
                .setNegativeButton("取消", null));
    }

    // ---------------- 刷新 ----------------

    private void refreshOnce() {
        if (computing.getAndSet(true)) return;
        final boolean devUp = deviceUp;

        exec.execute(() -> {
            // 时间取样放进计算任务里：真正开算那一刻才取 now，而不是提交任务前取。
            // 否则单线程 exec 排队会把星历算在几秒前的时间点上，地图位置就比网站慢一拍。
            // applyUi 复用同一个 now，保证状态数值与时间标签严格对应。
            final long now = System.currentTimeMillis();
            try {
                updateObserver();
                lab.compute(now);
                // 跨插件通路验证：面板前台与 MapComponent 后台共用同一个判定/发送器。
                SatGuardBroadcaster.get().onTick(lab.snapshot(), focusCatnum, now);
            } catch (Exception e) {
                Log.w("SatTracker", "guard tick failed", e);
            }
            ui.post(() -> {
                computing.set(false);
                try {
                    applyUi(now, devUp);
                } catch (Throwable t) {
                    Log.w("SatTracker", "applyUi failed", t);
                }
            });
        });
    }

    private void updateObserver() {
        syncObserverFromSelf();
    }

    /**
     * 观测点只有一个来源：ATAK 地图上的蓝箭头（自身位置标记 self marker）。
     * 每次调用都重新读，不做缓存；还没定位（蓝箭头是灰的/无坐标）返回 false。
     */
    private boolean syncObserverFromSelf() {
        // 与后台共用同一份蓝箭头取值/校验（NaN、0/0 占位、无效 GeoPoint 一律拒绝）
        SelfMarkerUtil.Fix fix = SelfMarkerUtil.read(getMapView());
        if (fix == null) {
            // 失去定位：清掉旧观测点，让站心量（az/el/多普勒）变 NaN 停止显示与联动；
            // 星下点/轨迹仍照常算，地图照常画。
            lab.clearObserver();
            return false;
        }
        lab.setObserver(fix.lat, fix.lon, fix.altM);
        try {
            GeomagneticField f = new GeomagneticField((float) fix.lat, (float) fix.lon,
                    (float) fix.altM, System.currentTimeMillis());
            sensor.setDeclination(f.getDeclination());
        } catch (Throwable ignored) {
        }
        return true;
    }

    private void applyUi(long now, boolean devUp) {
        if (paletteMode == 0 && tone != null) {
            tone.sample(now, this::applyPalette);   // 自动档：每 30 秒采一次底图亮度
        }
        List<SatEntry> all = lab.snapshot();
        rebuildPage();
        updateSatModeButton();

        if (now - lastMarkerMs >= MARKER_INTERVAL_MS) {
            mapLayer.updateMarkers(all, now);
            lastMarkerMs = now;
        }

        SatEntry focus = focusEntry(all);
        if (now - lastFootMs >= FOOTPRINT_INTERVAL_MS || lastFootMs == 0) {
            mapLayer.updateFootprints(all, now);
            lastFootMs = now;
        }
        if (now - lastGeomMs >= TRACK_INTERVAL_MS || lastGeomMs == 0) {
            mapLayer.updateTracks(all, focus, now);
            lastGeomMs = now;
        }

        // 天空图只画焦点星：这样离轴角/对准读数只属于这一颗，不会出现
        // 「五颗里任意一颗对准就显示对准」的张冠李戴。焦点缺失时回退到第一颗监控星。
        List<SatEntry> skySats = new ArrayList<>();
        SatEntry skyFocus = focus;
        if (skyFocus == null || !skyFocus.tracked) {
            for (SatEntry e : all) if (e.tracked) { skyFocus = e; break; }
        }
        if (skyFocus != null) skySats.add(skyFocus);
        sky.setSats(skySats);
        sky.setHeading(sensor.lastAz());
        sky.invalidate();
        showHeading(sensor.lastAz());
        if (elevationRuler != null) elevationRuler.setElevation(sensor.lastEl());

        long tleMs = 0;
        try {
            JSONObject m = lab.store().readMetaCached();
            tleMs = m.optLong("lastUpdateMs", 0);
        } catch (Exception ignored) {
        }
        long ageDays = tleMs == 0 ? -1 : (now - tleMs) / 86400000L;
        String age;
        if (ageDays < 0) {
            age = "内置样例星历 · 位置不可信，去「星历与数据」更新";
        } else if (ageDays > 7) {
            age = "TLE " + ageDays + " 天前 · 已过期，建议更新";
        } else {
            age = "TLE " + ageDays + " 天前";
        }
        int tracked = 0;
        for (SatEntry e : all) if (e.tracked) tracked++;
        // 信息挪到面板最左侧的叠加层（tvSkyInfo），天空图本身不再画侧边文字。
        // 频率档放宽显示：只有下行也可显示（JAMX01 等纯信标档没有上行）；
        // 上行/下行/模式/亚音各占一行，缺项自动省略，避免挤在一行被裁切。
        if (tvSkyInfo != null) {
            StringBuilder side = new StringBuilder(age).append('\n')
                    .append(tracked).append('/').append(all.size()).append(" 在跟踪");
            if (focus != null) {
                SatFreqProfile fp = SatFreqCatalog.get().active(focus.catnum);
                if (fp != null && (fp.hasUplink() || fp.hasDownlink())) {
                    // 档位用途：从 title 里提出 APRS / SSTV / Voice Repeater 等关键词，
                    // 因为 mode 字段只是 AFSK/FM 这类调制方式，看不出是 APRS 还是 SSTV。
                    String title = fp.displayTitle();
                    if (!title.isEmpty()) side.append('\n').append("档位 ").append(title);
                    side.append('\n').append("上行 ")
                            .append(fp.hasUplink()
                                    ? String.format(Locale.US, "%.3f", fp.uplinkMHz) : "—");
                    side.append('\n').append("下行 ")
                            .append(fp.hasDownlink()
                                    ? String.format(Locale.US, "%.3f", fp.downlinkMHz) : "—");
                    String mode = !fp.uplinkMode.isEmpty() ? fp.uplinkMode : fp.downlinkMode;
                    if (!mode.isEmpty()) side.append('\n').append("模式 ").append(mode);
                    int tone = fp.upToneHz > 0 ? fp.upToneHz : fp.downToneHz;
                    if (tone > 0) side.append('\n').append("亚音 ").append(tone);
                    // 实时多普勒：v_r 正=远离。
                    // 下行=地面接收频偏 Δf = -f_down·v_r/c（远离时降低）；
                    // 上行=让卫星收到标称频率所需的发射修正 Δf = +f_up·v_r/c（符号相反）。
                    // 无观测点时 rangeRateKmS=NaN，跳过；未定位提示由 tvStatus 统一给出。
                    if (focus.state != null && Double.isFinite(focus.state.rangeRateKmS)) {
                        final double c = 299792.458; // km/s
                        double vr = focus.state.rangeRateKmS;
                        double downKhz = fp.hasDownlink()
                                ? -fp.downlinkMHz * 1000.0 * vr / c : Double.NaN;
                        double upKhz = fp.hasUplink()
                                ? fp.uplinkMHz * 1000.0 * vr / c : Double.NaN;
                        String trend = vr < -0.05 ? "靠近" : vr > 0.05 ? "远离" : "静止";
                        side.append('\n').append("多普勒 ").append(trend);
                        if (!Double.isNaN(downKhz)) {
                            side.append('\n').append("下行 ")
                                    .append(String.format(Locale.US, "%+.2f", downKhz)).append(" kHz");
                        }
                        if (!Double.isNaN(upKhz)) {
                            side.append('\n').append("上行 ")
                                    .append(String.format(Locale.US, "%+.2f", upKhz)).append(" kHz");
                        }
                    }
                } else {
                    side.append('\n').append("频率档 未设置");
                }
            }
            tvSkyInfo.setText(side.toString());
            tvSkyInfo.setTextColor(ageDays < 0 || ageDays > 7 ? 0xFFFFB74D : 0xFF8A9299);
            tvSkyInfo.setVisibility(android.view.View.VISIBLE);
        }
        // 天空图内部侧边文字留空，避免与叠加层重复
        sky.setSideInfo("", "", "", false);
        sky.invalidate();
        if (tvInfo != null) tvInfo.setVisibility(android.view.View.GONE);
        updateAllLabel();
        updateEphemInfo();

        if (all.isEmpty()) {
            tvStatus.setText("星历为空 · 进「星历与数据」更新或导入");
            tvStatus.setTextColor(0xFFFFB74D);
            return;
        }
        updateStatus(focus);
    }

    private SatEntry focusEntry(List<SatEntry> all) {
        if (focusCatnum < 0) return null;
        for (SatEntry e : all) if (e.catnum == focusCatnum) return e;
        return null;
    }

    private static int indexOfCatnum(List<SatEntry> list, int catnum) {
        for (int i = 0; i < list.size(); i++) if (list.get(i).catnum == catnum) return i;
        return -1;
    }

    /** 云端卫星的分组：气象/业余无线电/可见/空间站/常用业余无线电，可与文字筛选叠加。 */
    private void showCategoryDialog() {
        List<CloudSatData.Category> cs = CloudSatData.get().categories();
        if (cs.isEmpty()) {
            Toast.makeText(root.getContext(), "还没有云端分类数据，先更新一次 TLE", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<String> labels = new ArrayList<>();
        final List<String> ids = new ArrayList<>();
        labels.add("全部分类");
        ids.add("");
        for (CloudSatData.Category c : cs) {
            labels.add(c.label() + " (" + c.size() + ")");
            ids.add(c.id);
        }
        int cur = Math.max(0, ids.indexOf(categoryId));
        showSafe(dlg()
                .setTitle("卫星分类")
                .setSingleChoiceItems(labels.toArray(new String[0]), cur, (d, which) -> {
                    categoryId = ids.get(which);
                    page = 0;
                    d.dismiss();
                    rebuildPage();
                    refreshOnce();
                })
                .setNegativeButton("取消", null));
    }

    private void showFilterDialog() {
        final String[] items = {
                "输入筛选词…（名称/编号/别名）",
                onlyTracked ? "显示全部卫星" : "只看在跟踪的 " + countTracked() + " 颗",
                "清空筛选"
        };
        showSafe(dlg()
                .setTitle("筛选卫星")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        showFilterTextDialog();
                    } else if (which == 1) {
                        onlyTracked = !onlyTracked;
                        page = 0;
                        rebuildPage();
                        refreshOnce();
                    } else {
                        onlyTracked = false;
                        filter = "";
                        page = 0;
                        rebuildPage();
                        refreshOnce();
                    }
                })
                .setNegativeButton("关闭", null));
    }

    private void showFilterTextDialog() {
        final EditText et = new EditText(dialogContext());
        et.setText(filter);
        et.setHint("输入名称/别名片段或编号，留空=全部");
        et.setSingleLine(true);
        et.setTextSize(12);
        showSafe(dlg()
                .setTitle("筛选卫星")
                .setView(et)
                .setPositiveButton("应用", (d, w) -> {
                    filter = et.getText().toString().trim();
                    page = 0;
                    rebuildPage();
                    refreshOnce();
                })
                .setNegativeButton("取消", null)
                .setNeutralButton("清空", (d, w) -> {
                    filter = "";
                    onlyTracked = false;
                    page = 0;
                    rebuildPage();
                    refreshOnce();
                }));
    }

    /** 同时刷新两页的列表：监控页只放跟踪中的，全部页按筛选词分页。 */
    private void rebuildPage() {
        List<SatEntry> all = lab.snapshot();

        // 监控页：正在跟踪的（最多 5 颗），按名称排序，行位置稳定不乱跳
        watchItems.clear();
        for (SatEntry e : all) if (e.tracked) watchItems.add(e);
        try {
            java.util.Collections.sort(watchItems,
                    (a, b) -> a.name.compareToIgnoreCase(b.name));
        } catch (Throwable ignored) {
        }
        // 焦点星 = 天空图显示的星 = 列表高亮的星。刚启动或焦点被移出监控时，
        // 自动落到第一颗，保证天空图不空、列表高亮和天空图始终指向同一颗。
        if (watchItems.isEmpty()) {
            focusCatnum = -1;
        } else if (indexOfCatnum(watchItems, focusCatnum) < 0) {
            focusCatnum = watchItems.get(0).catnum;
        }
        if (watchAdapter != null) {
            watchAdapter.setData(watchItems);
            int idx = indexOfCatnum(watchItems, focusCatnum);
            if (watchAdapter.selected() != idx) watchAdapter.setSelected(idx);
            // setData 在数据没变时不通知（保住滚动位置），这里单独刷新可见行数值
            watchAdapter.refreshVisibleRows(lvSats);
        }
        if (tvEmpty != null) {
            tvEmpty.setVisibility(watchItems.isEmpty() ? View.VISIBLE : View.GONE);
        }

        // 全部页：筛选 + 分页
        String f = filter == null ? "" : filter.trim().toLowerCase(Locale.US);
        List<SatEntry> hits = new ArrayList<>();
        for (SatEntry e : all) {
            if (onlyTracked && !e.tracked) continue;
            if (!categoryId.isEmpty() && !CloudSatData.get().inCategory(categoryId, e.catnum)) continue;
            if (f.isEmpty()
                    || e.name.toLowerCase(Locale.US).contains(f)
                    || String.valueOf(e.catnum).contains(f)
                    || CloudSatData.get().matches(e.catnum, f)) {
                hits.add(e);
            }
        }
        pages = Math.max(1, (hits.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        if (page > pages - 1) page = pages - 1;
        if (page < 0) page = 0;

        int from = Math.min(page * PAGE_SIZE, hits.size());
        int to = Math.min(from + PAGE_SIZE, hits.size());
        viewItems.clear();
        viewItems.addAll(hits.subList(from, to));

        if (allAdapter != null) {
            allAdapter.setData(viewItems);
            int idx = indexOfCatnum(viewItems, focusCatnum);
            if (allAdapter.selected() != idx) allAdapter.setSelected(idx);
            allAdapter.refreshVisibleRows(lvAll);
        }

        if (btnFilterAll != null) {
            btnFilterAll.setText(onlyTracked ? "在跟踪 " + countTracked() + " 颗"
                    : (f.isEmpty() ? "筛选" : "筛选:" + filter.trim()));
            btnFilterAll.setTextColor((onlyTracked || !f.isEmpty()) ? 0xFF25D9D9 : 0xFF9FB0B6);
        }
        if (btnCategory != null) {
            btnCategory.setText(categoryId.isEmpty() ? "分类" : CloudSatData.get().categoryName(categoryId));
            btnCategory.setTextColor(categoryId.isEmpty() ? 0xFF9FB0B6 : 0xFF25D9D9);
        }
        if (btnPrevAll != null) btnPrevAll.setAlpha(page > 0 ? 1f : 0.35f);
        if (btnNextAll != null) btnNextAll.setAlpha(page < pages - 1 ? 1f : 0.35f);
        updateAllLabel();
    }

    private int countTracked() {
        int n = 0;
        for (SatEntry e : lab.snapshot()) if (e.tracked) n++;
        return n;
    }

    /** 两页各自的计数：监控 3/5，全部页显示「已选 n/5 · 第 x/y 页」。 */
    private void updateAllLabel() {
        List<SatEntry> all = lab.snapshot();
        int n = 0;
        for (SatEntry e : all) if (e.tracked) n++;
        if (tvWatched != null) {
            tvWatched.setText("监控 " + n + "/" + MAX_TRACKED);
            tvWatched.setTextColor(n > 0 ? 0xFF25D9D9 : 0xFF8A9299);
        }
        if (tvAllCount != null) {
            tvAllCount.setText("已选 " + n + "/" + MAX_TRACKED + " · 第 " + (page + 1) + "/" + pages + " 页");
        }
        if (tvAllPage != null) {
            tvAllPage.setText((page + 1) + "/" + pages + " · 共 " + all.size() + " 颗");
        }
    }

    private void updateStatus(SatEntry focus) {
        // 无观测点：站心量全无效，但星下点/轨迹仍显示。给一句明确提示，
        // 说明为什么地图有卫星却没方位/仰角/多普勒/过境。
        if (!lab.hasObserver()) {
            List<SatEntry> all = lab.snapshot();
            int n = 0;
            for (SatEntry e : all) if (e.tracked) n++;
            String obs = "未定位 · 仅显示星下点；方位/仰角/过境待蓝箭头定位";
            if (!all.isEmpty() && n == 0) obs += " · 勾选卫星，最多 " + MAX_TRACKED + " 颗";
            tvStatus.setText(obs);
            tvStatus.setTextColor(0xFFFFB74D);
            return;
        }
        if (focus == null || focus.state == null || !Double.isFinite(focus.state.el)) {
            List<SatEntry> all = lab.snapshot();
            int n = 0;
            for (SatEntry e : all) if (e.tracked) n++;
            double[] o = lab.observer();
            String obs = String.format(Locale.US, "观测点 %.4f,%.4f（蓝箭头）", o[0], o[1]);
            if (!all.isEmpty() && n == 0) {
                tvStatus.setText(obs + " · 勾选卫星，最多 " + MAX_TRACKED + " 颗");
                tvStatus.setTextColor(0xFFFFB74D);
            } else {
                tvStatus.setText(obs);
                tvStatus.setTextColor(0xFF9FB0B6);
            }
            return;
        }
        SatState s = focus.state;
        if (!sensor.available()) {
            tvStatus.setText(focus.name + "  AZ " + Math.round(s.az) + "°  EL "
                    + Math.round(s.el) + "°  · 无姿态传感器");
            tvStatus.setTextColor(0xFF9FB0B6);
            return;
        }
        double dAz = normalizeDiff(sensor.lastAz(), s.az);
        double dEl = s.el - sensor.lastEl();
        double off = sky.lastOffAxisDeg();
        boolean aligned = sky.lastAligned();
        String head = aligned ? "对准" : "未对准";
        tvStatus.setText(String.format(Locale.US, "%s  %.1f°   方位 %+.1f°  仰角 %+.1f°",
                head, Double.isNaN(off) ? 0 : off, dAz, dEl));
        tvStatus.setTextColor(aligned ? SkyPlotView.COLOR_GREEN : 0xFF9FB0B6);
    }

    private static double normalizeDiff(double a, double b) {
        double d = b - a;
        while (d > 180) d -= 360;
        while (d < -180) d += 360;
        return d;
    }

    @Override
    public void onPointing(double azDeg, double elDeg, boolean valid) {
        sky.setPointing(azDeg, elDeg, valid);
        sky.setHeading(azDeg);
        sky.invalidate();
        showHeading(azDeg);
        if (elevationRuler != null) elevationRuler.setElevation(elDeg);
        ui.post(this::refreshStatusOnly);
    }

    /** 同步刷新方位尺指针与顶部实时方位数值（0=北，顺时针） */
    private void showHeading(double az) {
        if (compassRuler != null) compassRuler.setHeading(az);
        if (tvHeading != null) {
            int a = ((int) Math.round(az)) % 360;
            if (a < 0) a += 360;
            tvHeading.setText(a + "°");
        }
    }

    private void refreshStatusOnly() {
        SatEntry f = focusEntry(lab.snapshot());
        updateStatus(f);
    }

    // ---------------- 对话框 ----------------

    /**
     * 弹窗必须挂在带窗口令牌的 Activity 上。
     *
     * 用插件自己的包 Context（createPackageContext 出来的）去 new AlertDialog.Builder 再 show()，
     * WindowManager 拿不到 token，直接抛 BadTokenException 把 ATAK 整个进程带崩 ——
     * 之前「更新TLE / 导入TLE / 过境预报 / 星历源」四个按钮点了就闪退正是这个原因。
     */
    private Context dialogContext() {
        Context base = null;
        try {
            base = getMapView() != null ? getMapView().getContext() : null;
        } catch (Throwable ignored) {
        }
        if (base == null) base = root.getContext();

        Context act = base;
        while (act instanceof ContextWrapper) {
            if (act instanceof Activity) break;
            Context next = ((ContextWrapper) act).getBaseContext();
            if (next == null || next == act) break;
            act = next;
        }
        try {
            return new ContextThemeWrapper(act, com.atakmap.app.R.style.AppTheme);
        } catch (Throwable t) {
            return act;
        }
    }

    private AlertDialog.Builder dlg() {
        return new AlertDialog.Builder(dialogContext());
    }

    /** 弹窗失败不连累宿主，改成一条提示。 */
    private void showSafe(AlertDialog.Builder b) {
        try {
            b.show();
        } catch (Throwable t) {
            Log.w("SatTracker", "dialog failed", t);
            Toast.makeText(root.getContext(), "对话框打不开：" + t.getClass().getSimpleName(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private int lastSatModeBtnKey = -1;

    /** 主页面「激活 / 退出卫星模式」按钮：守候中显示退出（琥珀），否则显示激活（青）。 */
    private void updateSatModeButton() {
        if (btnSatMode == null) return;
        SatGuardBroadcaster guard = SatGuardBroadcaster.get();
        boolean active = guard.isGuardActive();
        int key = (active ? 2 : 0) | (guard.isEnabled() ? 1 : 0);
        if (key == lastSatModeBtnKey) return;
        lastSatModeBtnKey = key;
        if (active) {
            btnSatMode.setText("退出卫星模式");
            btnSatMode.setBackgroundResource(0);
            btnSatMode.setBackgroundColor(0x1AFFB74D);
            btnSatMode.setTextColor(0xFFC9A96A);
            btnSatMode.setAlpha(1f);
        } else {
            btnSatMode.setText("激活卫星模式");
            btnSatMode.setBackgroundResource(0);
            btnSatMode.setBackgroundColor(0x1F25D9D9);
            btnSatMode.setTextColor(0xFF25D9D9);
            // 联动总开关关着时淡化，提示先去「星历与数据」打开 APRS连通
            btnSatMode.setAlpha(guard.isEnabled() ? 1f : 0.55f);
        }
    }

    private void showSatModeDialog() {
        SatGuardBroadcaster guard = SatGuardBroadcaster.get();
        if (guard.isGuardActive()) {
            showSafe(dlg()
                    .setTitle("退出卫星模式")
                    .setMessage("退出 " + guard.guardName() + " 的本次守候，电台恢复普通模式；"
                            + "联动开关保持开启，下次需要时再点「激活卫星模式」。")
                    .setPositiveButton("退出", (d, w) -> {
                        guard.forceExit();
                        updateSatModeButton();
                        refreshOnce();
                    })
                    .setNegativeButton("取消", null));
            return;
        }

        List<SatEntry> all = lab.snapshot();
        String err = guard.activationError(all, focusCatnum);
        if (err != null) {
            Toast.makeText(root.getContext(), err, Toast.LENGTH_LONG).show();
            return;
        }
        SatEntry focus = focusEntry(all);
        SatFreqProfile fp = SatFreqCatalog.get().active(focus.catnum);
        String elTxt = (focus.state == null || !Double.isFinite(focus.state.el))
                ? "仰角 --"
                : String.format(Locale.US, "仰角 %.0f°", focus.state.el);
        String msg = "目标：" + focus.name + "（" + elTxt + "）\n";
        if (fp != null) {
            msg += String.format(Locale.US, "%s · 上行 %.3f / 下行 %.3f MHz\n",
                    fp.label, fp.uplinkMHz, fp.downlinkMHz);
        }
        msg += "只对当前选中的这颗星生效，进入后持续 Doppler 写频并封锁普通 APRS 发射，"
                + "直到仰角落下或手动点「退出卫星模式」。";
        showSafe(dlg()
                .setTitle("激活卫星模式")
                .setMessage(msg)
                .setPositiveButton("激活", (d, w) -> {
                    String e = guard.activate(lab.snapshot(), focusCatnum, System.currentTimeMillis());
                    updateSatModeButton();
                    Toast.makeText(root.getContext(),
                            e == null ? "已进入 " + guard.guardName() + " 卫星模式" : e,
                            Toast.LENGTH_SHORT).show();
                    refreshOnce();
                })
                .setNegativeButton("取消", null));
    }

    private void showUpdateDialog() {
        // 源是本地文件时，更新就是“读这个文件”，同样走合并/替换选择
        if (isLocalSource()) {
            showSafe(dlg()
                    .setTitle("更新星历")
                    .setMessage("当前源：本地文件\n" + localPath()
                            + "\n\n读取后可以选择「合并」或「替换」。")
                    .setPositiveButton("读取当前文件", (d, w) -> loadLocalFile(localPath()))
                    .setNeutralButton("选别的文件…", (d, w) -> showLocalFileDialog())
                    .setNegativeButton("用在线地址…", (d, w) -> showUrlDialog()));
            return;
        }
        showUrlDialog();
    }

    /** 星历源只有一个入口：下面这个下拉决定「拉哪些地址」，内部再合并。 */
    private static final String KEY_SRC_COMBO = "source_combo";
    private static final String OMM_URL = "https://omm.cloudsat.cn/manifest.json";

    private static final String[] MODE_NAMES = {
            "云端卫星 + 社区 TLE 源（推荐，两源合并）",
            "仅云端卫星 OMM（Space-Track，1 小时级）",
            "仅社区 TLE 源（第三方）",
            "自定义单一地址",
            "自定义 + 补充地址",
    };

    private int currentMode() {
        return prefs.contains(KEY_SRC_COMBO) ? prefs.getInt(KEY_SRC_COMBO, 0) : legacyMode();
    }

    /** 老存档没有 source_mode，按原两个地址反推一次，避免升级后源被改掉 */
    private int legacyMode() {
        String u1 = prefs.getString(KEY_URL, DEFAULT_URL).trim();
        String u2 = prefs.getString(KEY_URL2, "").trim();
        if (!u2.isEmpty()) return 4;
        if (OMM_URL.equalsIgnoreCase(u1)) return 1;
        if (DEFAULT_URL.equalsIgnoreCase(u1)) return 2;
        return 3;
    }

    /** 当前方案解析成 {主源, 补充源}；补充源为空串表示单源 */
    private String[] sourcePair() {
        int mode = currentMode();
        String u1 = prefs.getString(KEY_URL, "").trim();
        String u2 = prefs.getString(KEY_URL2, "").trim();
        switch (mode) {
            case 1:
                return new String[]{OMM_URL, ""};
            case 2:
                return new String[]{DEFAULT_URL, ""};
            case 3:
                return new String[]{u1.isEmpty() ? DEFAULT_URL : u1, ""};
            case 4:
                return new String[]{u1.isEmpty() ? DEFAULT_URL : u1, u2};
            default:
                return new String[]{OMM_URL, DEFAULT_URL};
        }
    }

    private void showUrlDialog() {
        final Context dc = dialogContext();
        float dp = dc.getResources().getDisplayMetrics().density;
        final int mode0 = currentMode();
        final String[] p0 = sourcePair();

        LinearLayout box = new LinearLayout(dc);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (16 * dp), (int) (8 * dp), (int) (16 * dp), 0);

        final android.widget.Spinner sp = new android.widget.Spinner(dc);
        android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<>(dc,
                android.R.layout.simple_spinner_item, MODE_NAMES);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        sp.setSelection(mode0, false);

        final EditText et1 = new EditText(dc);
        et1.setSingleLine(false);
        et1.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        et1.setTextSize(12);
        et1.setText(p0[0]);

        final EditText et2 = new EditText(dc);
        et2.setSingleLine(false);
        et2.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        et2.setTextSize(12);
        et2.setText(p0[1]);

        TextView tips = new TextView(dc);
        tips.setText("同一颗卫星只把数据换成较新的历元；主源里没有的卫星从补充源补进来；主源已有的卫星不会被删。");
        tips.setTextSize(10);
        tips.setTextColor(0xFF889199);
        tips.setPadding(0, (int) (6 * dp), 0, (int) (2 * dp));

        // 只有「自定义」两项才需要手填地址，其余选项地址是内置的
        final Runnable refresh = () -> {
            int pos = sp.getSelectedItemPosition();
            et1.setVisibility(pos >= 3 ? View.VISIBLE : View.GONE);
            et2.setVisibility(pos == 4 ? View.VISIBLE : View.GONE);
        };
        sp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int pos, long id) {
                refresh.run();
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
            }
        });

        box.addView(sp, new LinearLayout.LayoutParams(-1, -2));
        box.addView(et1, new LinearLayout.LayoutParams(-1, -2));
        box.addView(et2, new LinearLayout.LayoutParams(-1, -2));
        box.addView(tips, new LinearLayout.LayoutParams(-1, -2));
        refresh.run();

        showSafe(dlg()
                .setTitle("星历源")
                .setView(box)
                .setPositiveButton("更新", (d, w) -> {
                    int mode = sp.getSelectedItemPosition();
                    String u1 = et1.getText().toString().trim();
                    if (mode >= 3 && u1.isEmpty()) {
                        Toast.makeText(root.getContext(), "地址为空", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    android.content.SharedPreferences.Editor e = prefs.edit().putInt(KEY_SRC_COMBO, mode);
                    if (mode >= 3) e.putString(KEY_URL, u1);
                    if (mode == 4) e.putString(KEY_URL2, et2.getText().toString().trim());
                    e.apply();
                    doUpdateNow(false);
                })
                .setNegativeButton("取消", null));
    }


    private void doUpdateNow(final boolean quiet) {
        final String[] pair = sourcePair();
        final String url = pair[0];
        final String url2 = pair[1].equalsIgnoreCase(pair[0]) ? "" : pair[1];
        final List<Integer> keep = new ArrayList<>();
        for (SatEntry e : lab.snapshot()) if (e.tracked) keep.add(e.catnum);

        // 读 meta、网络请求、TLE 解析、备份拷贝、写盘 + fsync 全放后台；
        // 主线程只留 Toast 和界面刷新，避免一次更新卡住一帧以上。
        new Thread(() -> {
            JSONObject meta = lab.store().readMeta();
            final String etag = meta.optString("etag", "");
            final String lm = meta.optString("lastModified", "");
            // meta.etag 存的是上次云端快照的 generationId；只有本地确实有 cloud.json 才用它跳过
            final String knownGen = lab.store().loadCloudText().isEmpty() ? null : etag;

            // 主源 + 补充源（补充源只补主源里没有的 NORAD），两个源都能是 TLE 或 OMM
            TleUpdater.Result r1 = TleUpdater.looksLikeOmm(url)
                    ? TleUpdater.doFetchOmm(url, knownGen) : TleUpdater.doFetch(url, etag, lm);
            if (!r1.ok) {
                final String m = r1.message;
                ui.post(() -> {
                    if (!quiet) {
                        Toast.makeText(root.getContext(), "更新失败：" + m, Toast.LENGTH_LONG).show();
                    }
                });
                return;
            }
            if (r1.notModified) {
                ui.post(() -> {
                    if (!quiet) Toast.makeText(root.getContext(), "已是最新", Toast.LENGTH_SHORT).show();
                });
                return;
            }

            String body = r1.body;
            int mainCount = Tle.parseAll(body).size();
            int added = 0;
            if (!url2.isEmpty() && !url2.equalsIgnoreCase(url)) {
                TleUpdater.Result r2 = TleUpdater.looksLikeOmm(url2)
                        ? TleUpdater.doFetchOmm(url2) : TleUpdater.doFetch(url2, null, null);
                if (r2.ok && r2.body != null) {
                    String merged = mergeTle(body, r2.body);
                    added = Tle.parseAll(merged).size() - mainCount;
                    body = merged;
                }
            }
            final String fb = body;
            final int fAdded = added;
            final String etag1 = r1.etag;
            final String lm1 = r1.lastModified;
            final String cloudJson = r1.cloudJson;

            final boolean saved = lab.store().saveText(fb, url, etag1, lm1);
            final int n;
            if (saved) {
                // 云端 manifest 快照的附加数据（别名/分类/频率档）与主存档同一批落盘
                if (cloudJson != null && !cloudJson.isEmpty() && lab.store().saveCloudText(cloudJson)) {
                    CloudSatData.get().reload();
                    SatFreqCatalog.get().reload();
                }
                n = lab.load(lab.store().loadText());
                int back = 0;
                for (SatEntry e : lab.snapshot()) {
                    if (back >= MAX_TRACKED) break;
                    if (keep.contains(e.catnum)) {
                        e.tracked = true;
                        back++;
                    }
                }
                lab.persistTracked();
            } else {
                n = 0;
            }

            ui.post(() -> {
                if (saved) {
                    page = 0;
                    rebuildPage();
                    updateAllLabel();
                    lastGeomMs = 0;
                    lastFootMs = 0;
                    String extraTxt = fAdded > 0 ? "（补充源 +" + fAdded + "）" : "";
                    String cloudTxt = (cloudJson != null && !cloudJson.isEmpty()) ? "\n" + r1.message : "";
                    Toast.makeText(root.getContext(),
                            (quiet ? "星历已自动更新 " : "已更新 ") + n + " 颗" + extraTxt + cloudTxt,
                            Toast.LENGTH_SHORT).show();
                } else {
                    if (!quiet) Toast.makeText(root.getContext(), "内容无效，已保留旧版", Toast.LENGTH_LONG).show();
                }
            });
        }, "sat-update").start();
    }

    /** 主源优先；补充源里主源没有的卫星才追加进去。
     *  判重按国际编号（2026-195F），因为同一颗星在不同库里编号会变
     *  （JAMX01 在社区源是 98248，在 Space-Track 新版是 100470）。
     */
    private static String mergeTle(String base, String extra) {
        java.util.LinkedHashMap<String, Tle> m = new java.util.LinkedHashMap<>();
        List<Tle> all = new ArrayList<>(Tle.parseAll(base));
        all.addAll(Tle.parseAll(extra));
        for (Tle t : all) {
            String key = t.objectId();
            if (key.isEmpty()) key = "#" + t.satnum;
            Tle old = m.get(key);
            if (old == null) {
                m.put(key, t);
                continue;
            }
            Tle newer = Astro.tleEpochJd(t) >= Astro.tleEpochJd(old) ? t : old;
            Tle older = newer == t ? old : t;
            // 星历用新的，名字优先留“正经名字”，别让 OBJECT F 顶掉 JAMX01
            if (isPlaceholderName(newer.name) && !isPlaceholderName(older.name)) {
                newer.name = older.name;
            }
            m.put(key, newer);
        }
        StringBuilder sb = new StringBuilder(m.size() * 150);
        for (Tle t : m.values()) sb.append(t.toText());
        return sb.toString();
    }

    private static boolean isPlaceholderName(String n) {
        if (n == null) return true;
        String s = n.trim().toUpperCase(Locale.US);
        return s.isEmpty() || s.startsWith("OBJECT ") || s.startsWith("TBA -");
    }

    /** 「导入TLE」：默认走本地文件，粘贴文本只是备用入口。 */
    private void showImportDialog() {
        showSafe(dlg()
                .setTitle("导入星历")
                .setMessage("从本地文件读取 TLE（.tle / .txt，2 行或 3 行格式，可一次多颗）"
                        + "\n默认目录：/sdcard/atak/tools/sattracker/"
                        + "\n当前文件：" + localPath())
                .setPositiveButton("选择文件…", (d, w) -> showLocalFileDialog())
                .setNeutralButton("粘贴文本", (d, w) -> showPasteDialog())
                .setNegativeButton("取消", null));
    }

    /** 备用：手动粘贴一段 TLE 文本。 */
    private void showPasteDialog() {
        final EditText et = new EditText(dialogContext());
        et.setHint("粘贴 2 行或 3 行 TLE，可一次多颗");
        et.setSingleLine(false);
        et.setMinLines(6);
        et.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        et.setTextSize(11);
        et.setTypeface(android.graphics.Typeface.MONOSPACE);

        showSafe(dlg()
                .setTitle("粘贴星历")
                .setView(et)
                .setPositiveButton("导入", (d, w) -> applyImported(et.getText().toString(), "local"))
                .setNegativeButton("取消", null));
    }

    /**
     * 导入一段 TLE 前先问：合并（编号相同更新，其余保留）还是整体替换。
     * 之前的实现是直接整体替换，贴一颗就把整张表盖掉了。
     */
    private void applyImported(final String text, final String source) {
        final int n = com.atakmap.plugins.sattracker.core.Tle.parseAll(text).size();
        if (n == 0) {
            Toast.makeText(root.getContext(), "没解析出有效 TLE", Toast.LENGTH_LONG).show();
            return;
        }
        final int have = lab.snapshot().size();
        showSafe(dlg()
                .setTitle("导入 " + n + " 颗星历")
                .setMessage("当前表里有 " + have + " 颗。\n\n"
                        + "合并：编号相同的用新数据替换，其余保留\n"
                        + "替换：清空现有表，只留这 " + n + " 颗")
                .setPositiveButton("合并", (d, w) -> doImport(text, source, true))
                .setNegativeButton("替换", (d, w) -> doImport(text, source, false))
                .setNeutralButton("取消", null));
    }

    private void doImport(final String text, final String source, final boolean merge) {
        final List<Integer> keep = new ArrayList<>();
        for (SatEntry e : lab.snapshot()) if (e.tracked) keep.add(e.catnum);

        exec.execute(() -> {
            if (merge) lab.merge(text);
            final String body = merge ? lab.archiveText() : text;
            final boolean ok = lab.store().saveText(body, source, null, null);
            final int total = lab.load(lab.store().loadText());
            // 重新载入会把勾选状态清掉，这里按编号恢复（最多 5 个的限制照样生效）
            int back = 0;
            for (SatEntry e : lab.snapshot()) {
                if (back >= MAX_TRACKED) break;
                if (keep.contains(e.catnum)) {
                    e.tracked = true;
                    back++;
                }
            }
            lab.persistTracked();
            ui.post(() -> {
                page = 0;
                rebuildPage();
                updateAllLabel();
                lastGeomMs = 0;
                lastFootMs = 0;
                if (!ok) {
                    Toast.makeText(root.getContext(), "没解析出有效 TLE", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(root.getContext(),
                            merge ? ("已合并 · 共 " + total + " 颗") : ("已替换 · 共 " + total + " 颗"),
                            Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    // ============ 一键导入包：一个 JSON 同时带星历 TLE + 频率档 ============

    /** 入口：选文件或粘贴 JSON。格式 {\"format\":\"sattracker-bundle\",\"tle\":\"...\",\"profiles\":[...]} */
    private void showBundleDialog() {
        showSafe(dlg()
                .setTitle("一键导入包（星历 + 频率）")
                .setMessage("一个 JSON 文件同时导入卫星星历和频率档。\n"
                        + "字段：tle（TLE 文本）+ profiles（频率档数组）\n"
                        + "星历会先问「合并 / 替换」，频率档按编号覆盖。")
                .setPositiveButton("选择文件…", (d, w) -> showBundleFileDialog())
                .setNeutralButton("粘贴 JSON", (d, w) -> showBundlePasteDialog())
                .setNegativeButton("取消", null));
    }

    private void showBundlePasteDialog() {
        final EditText et = new EditText(dialogContext());
        et.setHint("粘贴 {\"format\":\"sattracker-bundle\",\"tle\":\"...\",\"profiles\":[...]}");
        et.setSingleLine(false);
        et.setMinLines(8);
        et.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        et.setTextSize(11);
        et.setTypeface(android.graphics.Typeface.MONOSPACE);
        showSafe(dlg()
                .setTitle("粘贴导入包 JSON")
                .setView(et)
                .setPositiveButton("导入", (d, w) -> applyBundle(et.getText().toString(), "local"))
                .setNegativeButton("取消", null));
    }

    /** 选包文件：列出 .json，或手填路径。 */
    private void showBundleFileDialog() {
        java.io.File dir = new java.io.File(localPath());
        while (dir != null && !dir.isDirectory()) dir = dir.getParentFile();
        if (dir == null || !dir.isDirectory()) dir = new java.io.File("/sdcard/atak/tools/sattracker");
        if (!dir.isDirectory()) dir = new java.io.File("/sdcard");
        showBundleBrowserAt(dir);
    }

    private void showBundleBrowserAt(final java.io.File dir) {
        final List<java.io.File> dirs = new ArrayList<>();
        final List<java.io.File> files = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        java.io.File[] fs = null;
        try { fs = dir.listFiles(); } catch (Throwable ignored) {}
        if (fs != null) {
            java.util.Arrays.sort(fs, (a, b) -> {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            });
            for (java.io.File f : fs) {
                String n = f.getName();
                if (n.startsWith(".")) continue;
                if (f.isDirectory()) { dirs.add(f); labels.add("📁 " + n); }
                else if (n.toLowerCase(Locale.US).endsWith(".json")) {
                    files.add(f); labels.add("📄 " + n + "  " + Math.max(1, f.length() / 1024) + " KB");
                }
            }
        }
        if (labels.isEmpty()) labels.add("（没有 JSON 文件，可进子目录或手填路径）");
        showSafe(dlg()
                .setTitle("选择导入包\n" + dir.getAbsolutePath())
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which < dirs.size()) showBundleBrowserAt(dirs.get(which));
                    else if (which < dirs.size() + files.size()) {
                        readBundleFile(files.get(which - dirs.size()).getAbsolutePath());
                    }
                })
                .setNeutralButton("手填路径", (d, w) -> {
                    final EditText et = new EditText(dialogContext());
                    et.setText("/sdcard/atak/tools/sattracker/sample-bundle.json");
                    et.setSingleLine(true);
                    showSafe(dlg().setTitle("导入包路径").setView(et)
                            .setPositiveButton("读取", (dd, ww) -> readBundleFile(et.getText().toString().trim()))
                            .setNegativeButton("取消", null));
                })
                .setNegativeButton("取消", null));
    }

    private void readBundleFile(final String path) {
        if (path == null || path.isEmpty()) return;
        exec.execute(() -> {
            String text = null;
            try {
                java.io.File f = new java.io.File(path);
                if (f.isFile() && f.length() <= 8L * 1024 * 1024) {
                    byte[] buf = new byte[(int) f.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    try {
                        int off = 0;
                        while (off < buf.length) {
                            int r = in.read(buf, off, buf.length - off);
                            if (r <= 0) break;
                            off += r;
                        }
                    } finally { in.close(); }
                    text = new String(buf, "UTF-8");
                }
            } catch (Throwable ignored) {}
            final String body = text;
            ui.post(() -> {
                if (body == null) Toast.makeText(root.getContext(), "读不到 " + path, Toast.LENGTH_LONG).show();
                else applyBundle(body, "file:" + path);
            });
        });
    }

    /** 解析包：拆出 TLE 文本 + 频率档 JSON，分别交给两条现有通道。 */
    private void applyBundle(final String body, final String source) {
        final String tleText;
        final String freqJson;
        try {
            JSONObject root = new JSONObject(body);
            String tle = root.optString("tle", "");
            if (tle.isEmpty()) tle = root.optString("tleText", "");
            if (tle.isEmpty()) {
                JSONArray sa = root.optJSONArray("satellites");
                if (sa != null) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < sa.length(); i++) {
                        Object o = sa.opt(i);
                        if (o instanceof String) sb.append((String) o).append('\n');
                        else if (o instanceof JSONObject) {
                            JSONObject j = (JSONObject) o;
                            String nm = j.optString("name", "");
                            String l1 = j.optString("line1", j.optString("tle1", ""));
                            String l2 = j.optString("line2", j.optString("tle2", ""));
                            if (!nm.isEmpty()) sb.append(nm).append('\n');
                            if (!l1.isEmpty()) sb.append(l1).append('\n');
                            if (!l2.isEmpty()) sb.append(l2).append('\n');
                        }
                    }
                    tle = sb.toString();
                }
            }
            tleText = tle.trim();
            JSONArray pf = root.optJSONArray("profiles");
            JSONObject fj = new JSONObject();
            fj.put("version", 1);
            if (pf != null) fj.put("profiles", pf);
            freqJson = fj.toString();
        } catch (Throwable t) {
            Toast.makeText(root.getContext(), "JSON 格式错误：" + t.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        final int nTle = com.atakmap.plugins.sattracker.core.Tle.parseAll(tleText).size();
        int freqCount = 0;
        try {
            org.json.JSONObject probe = new org.json.JSONObject(freqJson);
            freqCount = probe.optJSONArray("profiles") == null ? 0 : probe.optJSONArray("profiles").length();
        } catch (Throwable t) { freqCount = 0; }
        final int nFreq = freqCount;

        if (nTle == 0 && nFreq == 0) {
            Toast.makeText(root.getContext(), "包里没解析出星历或频率档", Toast.LENGTH_LONG).show();
            return;
        }
        if (nTle == 0) {
            // 只有频率档：直接导入，不用问合并/替换
            int n = SatFreqCatalog.get().importJson(freqJson, SatFreqProfile.SOURCE_IMPORT);
            updateFreqSummary();
            Toast.makeText(root.getContext(), "已导入 " + n + " 个频率档", Toast.LENGTH_LONG).show();
            return;
        }
        final String fq = freqJson;
        final int have = lab.snapshot().size();
        showSafe(dlg()
                .setTitle("导入包 · " + nTle + " 颗星历 + " + nFreq + " 个频率档")
                .setMessage("当前表里有 " + have + " 颗。\n\n"
                        + "合并：编号相同的星历更新，其余保留\n"
                        + "替换：清空现有表，只留包里的 " + nTle + " 颗\n"
                        + "频率档在两种情况下都按编号覆盖。")
                .setPositiveButton("合并", (d, w) -> doBundleImport(tleText, fq, source, true, nFreq))
                .setNegativeButton("替换", (d, w) -> doBundleImport(tleText, fq, source, false, nFreq))
                .setNeutralButton("取消", null));
    }

    /** 星历走现有的合并/替换存档流程，频率档在同一后台任务里写入，最后统一刷新。 */
    private void doBundleImport(final String tle, final String freqJson, final String source,
                                final boolean merge, final int nFreq) {
        final List<Integer> keep = new ArrayList<>();
        for (SatEntry e : lab.snapshot()) if (e.tracked) keep.add(e.catnum);
        exec.execute(() -> {
            if (merge) lab.merge(tle);
            final String body = merge ? lab.archiveText() : tle;
            final boolean ok = lab.store().saveText(body, source, null, null);
            final int total = lab.load(lab.store().loadText());
            int back = 0;
            for (SatEntry e : lab.snapshot()) {
                if (back >= MAX_TRACKED) break;
                if (keep.contains(e.catnum)) { e.tracked = true; back++; }
            }
            lab.persistTracked();
            final int nImportedFreq;
            if (nFreq > 0) {
                nImportedFreq = SatFreqCatalog.get().importJson(freqJson, SatFreqProfile.SOURCE_IMPORT);
            } else nImportedFreq = 0;
            ui.post(() -> {
                page = 0;
                rebuildPage();
                updateAllLabel();
                updateFreqSummary();
                lastGeomMs = 0;
                lastFootMs = 0;
                if (!ok) {
                    Toast.makeText(root.getContext(), "星历存档失败", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(root.getContext(),
                            (merge ? "已合并 " : "已替换 ") + total + " 颗星历 · " + nImportedFreq + " 个频率档",
                            Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    /** 「星历源管理」：一个对话框把 在线/本地切换、源方案选择、地址、存档操作放一起。 */
    private void showSourceDialog() {
        final Context dc = dialogContext();
        float dp = dc.getResources().getDisplayMetrics().density;
        JSONObject m = lab.store().readMetaCached();
        long ts = m.optLong("lastUpdateMs", 0);
        String when = ts == 0 ? "从未更新"
                : new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(ts));
        final boolean local0 = isLocalSource();

        LinearLayout box = new LinearLayout(dc);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding((int) (16 * dp), (int) (8 * dp), (int) (16 * dp), 0);

        TextView tvInfo = new TextView(dc);
        tvInfo.setTextSize(10);
        tvInfo.setTextColor(0xFF8A9299);
        tvInfo.setText("上次更新：" + when + " · 存档 " + m.optInt("count", 0) + " 颗"
                + "\n主存档 files/sattracker/satellites.tle · 副本 /sdcard/atak/tools/sattracker/");
        box.addView(tvInfo, new LinearLayout.LayoutParams(-1, -2));

        final android.widget.RadioGroup rg = new android.widget.RadioGroup(dc);
        rg.setOrientation(android.widget.RadioGroup.HORIZONTAL);
        android.widget.RadioButton rbOn = new android.widget.RadioButton(dc);
        rbOn.setId(R.id.radio_online);
        rbOn.setText("在线星历源");
        rbOn.setTextSize(12);
        android.widget.RadioButton rbLo = new android.widget.RadioButton(dc);
        rbLo.setId(R.id.radio_local);
        rbLo.setText("本地文件");
        rbLo.setTextSize(12);
        rg.addView(rbOn);
        rg.addView(rbLo);
        rg.check(local0 ? R.id.radio_local : R.id.radio_online);
        box.addView(rg, new LinearLayout.LayoutParams(-1, -2));

        // ---- 在线方案 ----
        final LinearLayout onlineBox = new LinearLayout(dc);
        onlineBox.setOrientation(LinearLayout.VERTICAL);
        onlineBox.setPadding(0, 0, 0, (int) (2 * dp));

        final android.widget.Spinner sp = new android.widget.Spinner(dc);
        android.widget.ArrayAdapter<String> ad = new android.widget.ArrayAdapter<>(dc,
                android.R.layout.simple_spinner_item, MODE_NAMES);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        sp.setSelection(currentMode(), false);

        final String[] p0 = sourcePair();
        final EditText et1 = new EditText(dc);
        et1.setSingleLine(false);
        et1.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        et1.setTextSize(11);
        et1.setText(p0[0]);

        final EditText et2 = new EditText(dc);
        et2.setSingleLine(false);
        et2.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        et2.setTextSize(11);
        et2.setText(p0[1]);

        final TextView tips = new TextView(dc);
        tips.setText("同一颗卫星只换成较新的历元；主源缺的从补充源补进来；主源已有的不删除。");
        tips.setTextSize(9);
        tips.setTextColor(0xFF889199);

        final Runnable refresh = () -> {
            int pos = sp.getSelectedItemPosition();
            et1.setVisibility(pos >= 3 ? View.VISIBLE : View.GONE);
            et2.setVisibility(pos == 4 ? View.VISIBLE : View.GONE);
        };
        sp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, View view, int pos, long id) {
                refresh.run();
            }

            @Override
            public void onNothingSelected(android.widget.AdapterView<?> parent) {
            }
        });

        onlineBox.addView(sp, new LinearLayout.LayoutParams(-1, -2));
        onlineBox.addView(et1, new LinearLayout.LayoutParams(-1, -2));
        onlineBox.addView(et2, new LinearLayout.LayoutParams(-1, -2));
        onlineBox.addView(tips, new LinearLayout.LayoutParams(-1, -2));
        box.addView(onlineBox, new LinearLayout.LayoutParams(-1, -2));

        // ---- 本地文件 ----
        final LinearLayout localBox = new LinearLayout(dc);
        localBox.setOrientation(LinearLayout.VERTICAL);
        TextView tvLocal = new TextView(dc);
        tvLocal.setTextSize(10);
        tvLocal.setTextColor(0xFF8A9299);
        tvLocal.setText("当前文件：" + localPath());
        final android.widget.Button btnPick = new android.widget.Button(dc);
        btnPick.setText("选择本地文件…");
        btnPick.setTextSize(11);
        btnPick.setOnClickListener(x -> showLocalFileDialog());
        localBox.addView(tvLocal, new LinearLayout.LayoutParams(-1, -2));
        localBox.addView(btnPick, new LinearLayout.LayoutParams(-1, -2));
        box.addView(localBox, new LinearLayout.LayoutParams(-1, -2));

        final Runnable sync = () -> {
            boolean local = rg.getCheckedRadioButtonId() == R.id.radio_local;
            onlineBox.setVisibility(local ? View.GONE : View.VISIBLE);
            localBox.setVisibility(local ? View.VISIBLE : View.GONE);
            refresh.run();
        };
        rg.setOnCheckedChangeListener((g, id) -> sync.run());
        sync.run();

        // ---- 存档操作 ----
        LinearLayout row = new LinearLayout(dc);
        row.setOrientation(LinearLayout.HORIZONTAL);
        android.widget.Button bExp = new android.widget.Button(dc);
        bExp.setText("导出存档");
        bExp.setTextSize(10);
        bExp.setOnClickListener(x -> {
            lab.store().copyToShared();
            Toast.makeText(root.getContext(), "已导出到共享目录", Toast.LENGTH_SHORT).show();
        });
        android.widget.Button bRes = new android.widget.Button(dc);
        bRes.setText("恢复上一版");
        bRes.setTextSize(10);
        bRes.setOnClickListener(x -> {
            if (lab.store().restoreBackup()) {
                int n = lab.load(lab.store().loadText());
                lab.persistTracked();
                rebuildPage();
                updateAllLabel();
                lastGeomMs = 0;
                lastFootMs = 0;
                Toast.makeText(root.getContext(), "已恢复 " + n + " 颗", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(root.getContext(), "没有可用备份", Toast.LENGTH_SHORT).show();
            }
        });
        row.addView(bExp, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(bRes, new LinearLayout.LayoutParams(0, -2, 1));
        android.widget.Button bClr = new android.widget.Button(dc);
        bClr.setText("清空");
        bClr.setTextSize(10);
        bClr.setOnClickListener(x -> confirmClear());
        row.addView(bClr, new LinearLayout.LayoutParams(0, -2, 1));
        box.addView(row, new LinearLayout.LayoutParams(-1, -2));

        showSafe(dlg()
                .setTitle("星历源管理")
                .setView(box)
                .setPositiveButton("保存并更新", (d, w) -> {
                    boolean local = rg.getCheckedRadioButtonId() == R.id.radio_local;
                    android.content.SharedPreferences.Editor e = prefs.edit();
                    if (local) {
                        e.putString(KEY_SRC_MODE, "local").apply();
                        updateEphemInfo();
                        loadLocalFile(localPath());
                        return;
                    }
                    int mode = sp.getSelectedItemPosition();
                    String u1 = et1.getText().toString().trim();
                    if (mode >= 3 && u1.isEmpty()) {
                        Toast.makeText(root.getContext(), "地址为空", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    e.putString(KEY_SRC_MODE, "online").putInt(KEY_SRC_COMBO, mode);
                    if (mode >= 3) e.putString(KEY_URL, u1);
                    if (mode == 4) e.putString(KEY_URL2, et2.getText().toString().trim());
                    e.apply();
                    updateEphemInfo();
                    doUpdateNow(false);
                })
                .setNegativeButton("关闭", null));
    }
    /** 清空卫星列表：清空前会先备份，误点可用「恢复上一版」找回。 */
    private void confirmClear() {
        showSafe(dlg()
                .setTitle("清空卫星")
                .setMessage("会删掉当前 " + lab.snapshot().size() + " 颗卫星的星历，列表变空。\n"
                        + "清空前自动备份一份，可用「恢复上一版」找回；清空后点「保存并更新」即可重新拉取。")
                .setPositiveButton("清空", (d, w) -> {
                    boolean ok = lab.store().clearArchive();
                    lab.clear();
                    page = 0;
                    rebuildPage();
                    updateAllLabel();
                    lastGeomMs = 0;
                    lastFootMs = 0;
                    updateEphemInfo();
                    Toast.makeText(root.getContext(),
                            ok ? "已清空，可点「保存并更新」重新拉取" : "清空失败",
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null));
    }

    // ---------------- 本地源文件 ----------------

    private boolean isLocalSource() {
        return "local".equals(prefs.getString(KEY_SRC_MODE, "online"));
    }

    private String localPath() {
        return prefs.getString(KEY_LOCAL_PATH, DEFAULT_LOCAL);
    }

    /**
     * 本地文件选择：插件自己实现的目录浏览（ATAK 的 ImportFileBrowser 在部分版本里
     * 打不开，会退化成手填路径，体验很差）。这里直接列目录，点进去点文件就行。
     */
    private void showLocalFileDialog() {
        java.io.File dir = new java.io.File(localPath());
        while (dir != null && !dir.isDirectory()) dir = dir.getParentFile();
        if (dir == null || !dir.isDirectory()) dir = new java.io.File("/sdcard/atak");
        if (!dir.isDirectory()) dir = new java.io.File("/sdcard");
        if (!dir.isDirectory()) dir = new java.io.File("/");
        showFileBrowserAt(dir);
    }

    /** 列目录：子目录在前、TLE 类文件在后，点目录进去，点文件直接读。 */
    private void showFileBrowserAt(final java.io.File dir) {
        final List<java.io.File> subDirs = new ArrayList<>();
        final List<java.io.File> subFiles = new ArrayList<>();
        final List<String> labels = new ArrayList<>();

        java.io.File[] fs = null;
        try {
            fs = dir.listFiles();
        } catch (Throwable ignored) {
        }
        if (fs != null) {
            java.util.Arrays.sort(fs, (a, b) -> {
                if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                return a.getName().compareToIgnoreCase(b.getName());
            });
            for (java.io.File f : fs) {
                String n = f.getName();
                if (n.startsWith(".")) continue;
                if (f.isDirectory()) {
                    subDirs.add(f);
                    labels.add("📁 " + n);
                } else if (looksLikeTle(n)) {
                    subFiles.add(f);
                    long kb = Math.max(1, f.length() / 1024);
                    labels.add("📄 " + n + "    " + kb + " KB");
                }
            }
        }
        if (labels.isEmpty()) labels.add("（这个目录里没有 TLE 文件，可进子目录或点「上级目录」）");
        final String[] arr = labels.toArray(new String[0]);

        showSafe(dlg()
                .setTitle("选择星历文件\n" + dir.getAbsolutePath())
                .setItems(arr, (d, which) -> {
                    if (which < subDirs.size()) {
                        showFileBrowserAt(subDirs.get(which));
                    } else if (which < subDirs.size() + subFiles.size()) {
                        java.io.File f = subFiles.get(which - subDirs.size());
                        loadLocalFile(f.getAbsolutePath());
                    }
                })
                .setNeutralButton("上级目录", (d, w) -> {
                    java.io.File p = dir.getParentFile();
                    showFileBrowserAt(p == null ? dir : p);
                })
                .setNegativeButton("手填路径", (d, w) -> showLocalPathDialog(dir.getAbsolutePath()))
                .setPositiveButton("取消", null));
    }

    private static boolean looksLikeTle(String name) {
        String n = name.toLowerCase(Locale.US);
        if (n.endsWith(".tle") || n.endsWith(".txt") || n.endsWith(".tce")
                || n.endsWith(".log") || n.endsWith(".dat")) return true;
        // 没有扩展名也列出来，免得自定义文件名看不到
        return n.indexOf('.') < 0;
    }

    private void showLocalPathDialog(String start) {
        final EditText et = new EditText(dialogContext());
        et.setText(start == null ? DEFAULT_LOCAL : start);
        et.setSingleLine(true);
        et.setTextSize(12);
        showSafe(dlg()
                .setTitle("本地星历文件路径")
                .setView(et)
                .setPositiveButton("读取", (d, w) -> loadLocalFile(et.getText().toString().trim()))
                .setNegativeButton("取消", null));
    }

    /** 读本地文件 → 解析 → 存档 → 重载。全程在后台线程，失败只报错不崩。 */
    private void loadLocalFile(final String path) {
        if (path == null || path.isEmpty()) {
            Toast.makeText(root.getContext(), "路径为空", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(root.getContext(), "读取 " + path, Toast.LENGTH_SHORT).show();
        exec.execute(() -> {
            String text = null;
            String err = null;
            try {
                java.io.File f = new java.io.File(path);
                if (!f.isFile()) {
                    err = "文件不存在";
                } else if (f.length() > 8L * 1024 * 1024) {
                    err = "文件过大";
                } else {
                    byte[] buf = new byte[(int) f.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    try {
                        int off = 0;
                        while (off < buf.length) {
                            int r = in.read(buf, off, buf.length - off);
                            if (r <= 0) break;
                            off += r;
                        }
                    } finally {
                        in.close();
                    }
                    text = new String(buf, "UTF-8");
                }
            } catch (Throwable t) {
                err = t.getClass().getSimpleName() + ": " + t.getMessage();
            }

            final String body = text;
            final String error = err;
            ui.post(() -> {
                if (body == null) {
                    Toast.makeText(root.getContext(), "读取失败：" + error, Toast.LENGTH_LONG).show();
                    return;
                }
                prefs.edit().putString(KEY_LOCAL_PATH, path)
                        .putString(KEY_SRC_MODE, "local").apply();
                // 选完文件先问合并还是替换，避免一颗把整表盖掉
                applyImported(body, "file:" + path);
            });
        });
    }

    private void showToleranceDialog() {
        final String[] items = {"±3°", "±5°", "±10°"};
        int cur = tolerance <= 3.5 ? 0 : (tolerance <= 6.5 ? 1 : 2);
        showSafe(dlg()
                .setTitle("对准容差")
                .setSingleChoiceItems(items, cur, (d, which) -> {
                    tolerance = which == 0 ? 3 : (which == 1 ? 5 : 10);
                    prefs.edit().putFloat(KEY_TOL, (float) tolerance).apply();
                    sky.setTolerance(tolerance);
                    sky.invalidate();
                    d.dismiss();
                }));
    }

    private void showPassDialog() {
        SatEntry focus = focusEntry(lab.snapshot());
        if (focus == null) {
            Toast.makeText(root.getContext(), "先在列表里选一颗卫星", Toast.LENGTH_SHORT).show();
            return;
        }
        // 过境预报的观测点 = ATAK 地图上的蓝箭头（自身位置标记 self marker），
        // 每次打开都重新读一遍，不吃之前缓存的位置。
        if (!syncObserverFromSelf()) {
            Toast.makeText(root.getContext(),
                    "还没拿到自身位置（地图上的蓝箭头），等 GPS/网络定位后再试",
                    Toast.LENGTH_LONG).show();
            return;
        }
        final double[] obs = lab.observer();
        final String obsText = String.format(Locale.US, "%.5f, %.5f", obs[0], obs[1]);
        exec.execute(() -> {
            List<PassPredictor.Pass> passes = lab.passes(focus, System.currentTimeMillis(), 24, 6);
            StringBuilder sb = new StringBuilder();
            SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
            sb.append("观测点（蓝箭头）：").append(obsText).append("\n\n");
            if (passes.isEmpty()) {
                sb.append("未来 24 小时没有过境");
            } else {
                for (PassPredictor.Pass p : passes) {
                    sb.append(f.format(new Date(p.aosMs)))
                            .append("  ").append(Math.round(p.maxEl)).append("°")
                            .append("  ").append(Math.round(p.azAos)).append("→")
                            .append(Math.round(p.azLos)).append("°")
                            .append("  ").append(p.durationMs() / 60000).append(" 分\n");
                }
            }
            ui.post(() -> showSafe(dlg()
                    .setTitle("过境预报 · " + focus.name)
                    .setMessage(sb.toString())
                    .setPositiveButton("关闭", (DialogInterface d, int w) -> d.dismiss())));
        });
    }

    // ---------------- 卫星频率档 ----------------

    private String satName(int catnum) {
        for (SatEntry e : lab.snapshot()) if (e.catnum == catnum) return e.name;
        return "NORAD " + catnum;
    }

    /** 第一步：挑一颗有频率档案的卫星。焦点星和正在跟踪的排前面。 */
    /** 新增一颗卫星：填名称 + 两行 TLE，合并进星历（只增不删），随后可顺手加一个频率档。 */
    private void showAddSatelliteDialog() {
        final Context dc = dialogContext();
        float dp = dc.getResources().getDisplayMetrics().density;
        final EditText etName = new EditText(dc);
        etName.setHint("卫星名称，如 JAMX01 (JINGAN DREAM STAR)");
        final EditText etL1 = new EditText(dc);
        etL1.setHint("TLE 第 1 行：1 25544U 98067A   ...");
        final EditText etL2 = new EditText(dc);
        etL2.setHint("TLE 第 2 行：2 25544  51.6312 ...");
        etL1.setSingleLine(false);
        etL2.setSingleLine(false);
        etL1.setTypeface(android.graphics.Typeface.MONOSPACE);
        etL2.setTypeface(android.graphics.Typeface.MONOSPACE);
        for (EditText e : new EditText[]{etName, etL1, etL2}) e.setTextSize(11);

        LinearLayout box = new LinearLayout(dc);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (14 * dp);
        box.setPadding(pad, (int) (6 * dp), pad, 0);
        box.addView(fieldLabel(dc, "名称"));
        box.addView(etName);
        box.addView(fieldLabel(dc, "两行 TLE（从 CelesTrak / 云端卫星复制）"));
        box.addView(etL1);
        box.addView(etL2);

        showSafe(dlg()
                .setTitle("新增卫星")
                .setMessage("按 NORAD 编号合并：编号已存在则更新星历，不存在则新增。不会删除任何现有卫星。")
                .setView(box)
                .setPositiveButton("添加", (d, w) -> {
                    String name = etName.getText().toString().trim();
                    String l1 = etL1.getText().toString().trim();
                    String l2 = etL2.getText().toString().trim();
                    if (l1.isEmpty() || l2.isEmpty()) {
                        Toast.makeText(root.getContext(), "两行 TLE 都要填", Toast.LENGTH_LONG).show();
                        return;
                    }
                    int catnum = parseSatnumFromTle(l1);
                    if (catnum <= 0) {
                        Toast.makeText(root.getContext(), "TLE 第 1 行格式不对，读不出编号", Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (name.isEmpty()) name = "SAT " + catnum;
                    final String finalName = name;
                    final String tleText = name + "\n" + l1 + "\n" + l2 + "\n";
                    final int added = catnum;
                    exec.execute(() -> {
                        lab.merge(tleText);
                        final String body = lab.archiveText();
                        lab.store().saveText(body, "manual", null, null);
                        ui.post(() -> {
                            rebuildPage();
                            updateAllLabel();
                            lastGeomMs = 0;
                            lastFootMs = 0;
                            updateEphemInfo();
                            Toast.makeText(root.getContext(), "已添加：" + finalName + " [" + added + "]",
                                    Toast.LENGTH_SHORT).show();
                            // 顺手问是否给这颗星加频率档
                            showSafe(dlg()
                                    .setTitle("给 " + finalName + " 加频率档？")
                                    .setMessage("刚添加的卫星还没有频率信息，现在填一个？")
                                    .setPositiveButton("添加频率档", (dd, ww) -> showFreqEditor(added, null))
                                    .setNegativeButton("以后再说", null));
                        });
                    });
                })
                .setNegativeButton("取消", null));
    }

    /** 从第 1 行 TLE 读 NORAD 编号，兼容 A0470 这类 Alpha-5 编码（A=100000）。 */
    private static int parseSatnumFromTle(String line1) {
        try {
            String s = line1.substring(2, 7).trim();
            if (s.isEmpty()) return 0;
            char c0 = s.charAt(0);
            if (Character.isLetter(c0)) {
                int base = (Character.toUpperCase(c0) - 'A' + 1) * 100000;
                return base + Integer.parseInt(s.substring(1));
            }
            return Integer.parseInt(s);
        } catch (Throwable t) { return 0; }
    }

    private void showFreqSatDialog() {
        SatFreqCatalog cat = SatFreqCatalog.get();
        final List<Integer> ids = new ArrayList<>(cat.satellites());
        // 星历里有、但还没有频率档的卫星也列出来，便于选中后添加频率档
        for (SatEntry e : lab.snapshot()) {
            if (!ids.contains(e.catnum)) ids.add(e.catnum);
        }
        if (ids.isEmpty()) {
            showSafe(dlg().setTitle("卫星频率")
                    .setMessage("星历里还没有卫星。可先「新增卫星」或更新 TLE。")
                    .setPositiveButton("+ 新增卫星", (d, w) -> showAddSatelliteDialog())
                    .setNegativeButton("关闭", null));
            return;
        }
        SatEntry focus = focusEntry(lab.snapshot());
        if (focus != null) {
            int i = ids.indexOf(focus.catnum);
            if (i > 0) {
                ids.remove(i);
                ids.add(0, focus.catnum);
            }
        }
        int insert = 1;
        for (SatEntry e : lab.snapshot()) {
            if (!e.tracked || !ids.contains(e.catnum)) continue;
            int i = ids.indexOf(e.catnum);
            if (i > insert) {
                ids.remove(i);
                ids.add(insert++, e.catnum);
            }
        }
        String[] labels = new String[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            int c = ids.get(i);
            SatFreqProfile p = cat.active(c);
            labels[i] = satName(c) + "  [" + c + "]\n"
                    + cat.profiles(c).size() + " 档 · " + (p == null ? "无频率" : p.label);
        }
        showSafe(dlg()
                .setTitle("卫星频率 · 选卫星")
                .setItems(labels, (d, w) -> showFreqProfileDialog(ids.get(w)))
                .setPositiveButton("+ 新增卫星", (d, w) -> showAddSatelliteDialog())
                .setNeutralButton("导入 / 导出", (d, w) -> showFreqDataDialog())
                .setNegativeButton("关闭", null));
    }

    /** 第二步：一颗星的全部频率档，点一下就设为激活档。 */
    private void showFreqProfileDialog(final int catnum) {
        SatFreqCatalog cat = SatFreqCatalog.get();
        final List<SatFreqProfile> ps = cat.profiles(catnum);
        if (ps.isEmpty()) {
            showSafe(dlg()
                    .setTitle("频率档 · " + satName(catnum) + " [" + catnum + "]")
                    .setMessage("这颗星还没有频率信息。")
                    .setPositiveButton("添加第一个档", (d, w) -> showFreqEditor(catnum, null))
                    .setNeutralButton("换一颗星", (d, w) -> showFreqSatDialog())
                    .setNegativeButton("关闭", null));
            return;
        }
        SatFreqProfile active = cat.active(catnum);
        int checked = -1;
        for (int i = 0; i < ps.size(); i++) {
            if (active != null && active.profileId.equals(ps.get(i).profileId)) {
                checked = i;
                break;
            }
        }
        CharSequence[] items = new CharSequence[ps.size()];
        for (int i = 0; i < ps.size(); i++) {
            SatFreqProfile p = ps.get(i);
            items[i] = (p.recommended ? "★ 推荐 · " : "") + p.summary();
        }
        showSafe(dlg()
                .setTitle("频率档 · " + satName(catnum) + " [" + catnum + "]")
                .setSingleChoiceItems(items, checked, (d, w) -> {
                    SatFreqProfile p = ps.get(w);
                    if (cat.setActive(catnum, p.profileId)) {
                        Toast.makeText(root.getContext(), "已设为激活档：" + p.label,
                                Toast.LENGTH_SHORT).show();
                        updateFreqSummary();
                        refreshOnce();
                    }
                    d.dismiss();
                })
                .setPositiveButton("添加档", (d, w) -> showFreqEditor(catnum, null))
                .setNeutralButton("管理档", (d, w) -> showFreqManageDialog(catnum))
                .setNegativeButton("换一颗星", (d, w) -> showFreqSatDialog()));
    }

    /** 管理某颗星的频率档：点一项编辑该档，长按删除该档。 */
    private void showFreqManageDialog(final int catnum) {
        SatFreqCatalog cat = SatFreqCatalog.get();
        final List<SatFreqProfile> ps = cat.profiles(catnum);
        if (ps.isEmpty()) {
            Toast.makeText(root.getContext(), "这颗星没有频率档案", Toast.LENGTH_SHORT).show();
            return;
        }
        CharSequence[] items = new CharSequence[ps.size()];
        for (int i = 0; i < ps.size(); i++) {
            SatFreqProfile p = ps.get(i);
            String src = p.source == SatFreqProfile.SOURCE_CLOUD ? "云端"
                    : p.source == SatFreqProfile.SOURCE_IMPORT ? "导入"
                    : p.source == SatFreqProfile.SOURCE_USER ? "自建" : "内置";
            items[i] = p.label + "  [" + src + "]";
        }
        showSafe(dlg()
                .setTitle("管理频率档 · " + satName(catnum) + "\n点一项编辑，编辑页里可删除")
                .setItems(items, (d, w) -> showFreqEditor(catnum, ps.get(w)))
                .setPositiveButton("添加新档", (d, w) -> showFreqEditor(catnum, null))
                .setNegativeButton("返回", (d, w) -> showFreqProfileDialog(catnum)));
    }

    /** 编辑/新增一个频率档。existing 为 null 表示新档。 */
    private void showFreqEditor(final int catnum, final SatFreqProfile existing) {
        final Context dc = dialogContext();
        float dp = dc.getResources().getDisplayMetrics().density;
        final boolean isNew = existing == null;

        final EditText etLabel = new EditText(dc);
        etLabel.setHint("档名 / 用途，如 Mode U APRS test、FM 中继");
        final EditText etUp = new EditText(dc);
        etUp.setHint("上行 MHz（纯下行星留空或 0）");
        final EditText etDown = new EditText(dc);
        etDown.setHint("下行 MHz（必填其一）");
        final EditText etUpMode = new EditText(dc);
        etUp.setHint("上行模式，如 FM / AFSK / USB");
        final EditText etDownMode = new EditText(dc);
        etDown.setHint("下行模式，如 FM / CW / SSTV / BPSK");
        final EditText etToneUp = new EditText(dc);
        etToneUp.setHint("上行亚音 Hz，无则留空");
        final EditText etToneDown = new EditText(dc);
        etToneDown.setHint("下行亚音 Hz，无则留空");
        etUp.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        etDown.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        etToneUp.setInputType(InputType.TYPE_CLASS_NUMBER);
        etToneDown.setInputType(InputType.TYPE_CLASS_NUMBER);
        for (EditText e : new EditText[]{etLabel, etUp, etDown, etUpMode, etDownMode, etToneUp, etToneDown}) {
            e.setTextSize(13);
        }
        if (!isNew) {
            etLabel.setText(existing.label);
            if (existing.hasUplink()) etUp.setText(String.format(Locale.US, "%.3f", existing.uplinkMHz));
            if (existing.hasDownlink()) etDown.setText(String.format(Locale.US, "%.3f", existing.downlinkMHz));
            etUpMode.setText(existing.uplinkMode);
            etDownMode.setText(existing.downlinkMode);
            if (existing.upToneHz > 0) etToneUp.setText(String.valueOf(existing.upToneHz));
            if (existing.downToneHz > 0) etToneDown.setText(String.valueOf(existing.downToneHz));
        }

        LinearLayout box = new LinearLayout(dc);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (14 * dp);
        box.setPadding(pad, (int) (6 * dp), pad, 0);
        box.addView(fieldLabel(dc, "档名 / 用途"));
        box.addView(etLabel);
        box.addView(fieldLabel(dc, "频率（MHz）"));
        box.addView(etUp);
        box.addView(etDown);
        box.addView(fieldLabel(dc, "模式"));
        box.addView(etUpMode);
        box.addView(etDownMode);
        box.addView(fieldLabel(dc, "亚音（Hz，可留空）"));
        box.addView(etToneUp);
        box.addView(etToneDown);

        AlertDialog.Builder editBuilder = dlg()
                .setTitle((isNew ? "添加" : "编辑") + "频率档 · " + satName(catnum) + " [" + catnum + "]")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String label = etLabel.getText().toString().trim();
                    double up = parseDoubleSafe(etUp.getText().toString());
                    double down = parseDoubleSafe(etDown.getText().toString());
                    int toneUp = parseToneSafe(etToneUp.getText().toString());
                    int toneDown = parseToneSafe(etToneDown.getText().toString());
                    if (label.isEmpty()) label = "自定义档";
                    if (up <= 0 && down <= 0) {
                        Toast.makeText(root.getContext(), "上行、下行至少填一个频率", Toast.LENGTH_LONG).show();
                        return;
                    }
                    SatFreqProfile p = isNew
                            ? new SatFreqProfile(catnum, "user-" + System.currentTimeMillis())
                            : existing;
                    p.label = label;
                    p.uplinkMHz = up;
                    p.downlinkMHz = down;
                    p.uplinkMode = etUpMode.getText().toString().trim();
                    p.downlinkMode = etDownMode.getText().toString().trim();
                    p.upToneHz = toneUp;
                    p.downToneHz = toneDown;
                    p.source = SatFreqProfile.SOURCE_USER;
                    p.updatedMs = System.currentTimeMillis();
                    p.deleted = false;
                    // 复用导入通道：同 profileId 覆盖，其余保留；只写这一档
                    String json = "{\"version\":1,\"profiles\":[" + p.toJson().toString() + "]}";
                    int n = SatFreqCatalog.get().importJson(json, SatFreqProfile.SOURCE_USER);
                    updateFreqSummary();
                    refreshOnce();
                    Toast.makeText(root.getContext(),
                            n > 0 ? ("已保存：" + label) : "保存失败",
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null);
        if (!isNew) {
            final SatFreqProfile toDelete = existing;
            editBuilder.setNeutralButton("删除此档", (d, w) -> confirmDeleteFreq(catnum, toDelete));
        }
        showSafe(editBuilder);
    }

    private static TextView fieldLabel(Context dc, String text) {
        TextView t = new TextView(dc);
        t.setText(text);
        t.setTextSize(10);
        t.setTextColor(0xFF8A9299);
        return t;
    }

    private static double parseDoubleSafe(String s) {
        try {
            double v = Double.parseDouble(s.trim());
            return v > 0 && v < 1500 ? v : 0;
        } catch (Throwable t) { return 0; }
    }

    private static int parseToneSafe(String s) {
        try {
            double v = Double.parseDouble(s.trim());
            return v == 0 || (v >= 67 && v <= 254.1) ? (int) Math.round(v) : 0;
        } catch (Throwable t) { return 0; }
    }

    /** 删除单个频率档：写一条 deleted 覆盖，重启也不会再冒出来。 */
    private void confirmDeleteFreq(final int catnum, final SatFreqProfile p) {
        showSafe(dlg()
                .setTitle("删除频率档")
                .setMessage("确定删除「" + p.label + "」？\n内置/云端的档只是隐藏，不会被真正抹掉；可点「恢复内置种子」还原。")
                .setPositiveButton("删除", (d, w) -> {
                    boolean ok = SatFreqCatalog.get().remove(catnum, p.profileId);
                    updateFreqSummary();
                    refreshOnce();
                    Toast.makeText(root.getContext(), ok ? "已删除：" + p.label : "删除失败",
                            Toast.LENGTH_SHORT).show();
                    showFreqProfileDialog(catnum);
                })
                .setNegativeButton("取消", (d, w) -> showFreqManageDialog(catnum)));
    }

    private static final String FREQ_SHARED = "/sdcard/atak/tools/sattracker/freqs.json";

    private void showFreqDataDialog() {
        String[] items = {
                "从共享目录导入 freqs.json",
                "粘贴 JSON 导入",
                "导出全部档到共享目录",
                "恢复内置种子（清掉自定义）"
        };
        showSafe(dlg()
                .setTitle("频率档数据")
                .setMessage("内置档来自 SatNOGS DB（CC BY-SA 4.0）。自定义档只存覆盖项，升级不会被冲掉。")
                .setItems(items, (d, w) -> {
                    if (w == 0) importFreqFrom(FREQ_SHARED);
                    else if (w == 1) showFreqPasteDialog();
                    else if (w == 2) exportFreqs();
                    else confirmRestoreFreqs();
                })
                .setNegativeButton("关闭", null));
    }

    private void importFreqFrom(final String path) {
        exec.execute(() -> {
            String text = "";
            try {
                java.io.File f = new java.io.File(path);
                if (f.isFile() && f.length() <= 4L * 1024 * 1024) {
                    byte[] buf = new byte[(int) f.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    try {
                        int off = 0;
                        while (off < buf.length) {
                            int r = in.read(buf, off, buf.length - off);
                            if (r <= 0) break;
                            off += r;
                        }
                    } finally {
                        in.close();
                    }
                    text = new String(buf, "UTF-8");
                }
            } catch (Throwable ignored) {
            }
            final String body = text;
            ui.post(() -> {
                if (body.trim().isEmpty()) {
                    Toast.makeText(root.getContext(), "读不到 " + path, Toast.LENGTH_LONG).show();
                } else {
                    int n = SatFreqCatalog.get().importJson(body, SatFreqProfile.SOURCE_IMPORT);
                    updateFreqSummary();
                    Toast.makeText(root.getContext(),
                            n > 0 ? ("已导入 " + n + " 个频率档") : "JSON 里没有可用频率档",
                            Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void showFreqPasteDialog() {
        final EditText et = new EditText(dialogContext());
        et.setHint("粘贴 {\"version\":1,\"profiles\":[...]}");
        et.setSingleLine(false);
        et.setMinLines(6);
        et.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        et.setTextSize(11);
        et.setTypeface(android.graphics.Typeface.MONOSPACE);
        showSafe(dlg()
                .setTitle("导入频率档 JSON")
                .setView(et)
                .setPositiveButton("导入", (d, w) -> {
                    int n = SatFreqCatalog.get().importJson(
                            et.getText().toString(), SatFreqProfile.SOURCE_IMPORT);
                    updateFreqSummary();
                    Toast.makeText(root.getContext(),
                            n > 0 ? ("已导入 " + n + " 个频率档") : "没有可用频率档",
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null));
    }

    private void exportFreqs() {
        String json = SatFreqCatalog.get().exportJson();
        lab.store().copyFreqToShared(json);
        java.io.File f = lab.store().freqSharedFile();
        Toast.makeText(root.getContext(),
                f == null ? "导出失败" : "已导出到 " + f.getAbsolutePath(),
                Toast.LENGTH_LONG).show();
    }

    private void confirmRestoreFreqs() {
        showSafe(dlg()
                .setTitle("恢复内置频率档")
                .setMessage("清掉所有自定义/导入的覆盖档，回到 APK 内置的 SatNOGS 种子表。")
                .setPositiveButton("恢复", (d, w) -> {
                    boolean ok = SatFreqCatalog.get().restoreSeed();
                    updateFreqSummary();
                    refreshOnce();
                    Toast.makeText(root.getContext(), ok ? "已恢复内置档" : "恢复失败",
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null));
    }

    // ---------------- 生命周期 ----------------

    @Override
    public void onDropDownVisible(boolean v) {
        if (v) {
            running = true;
            sensor.start();
            ui.post(ticker);
        }
    }

    @Override
    public void onDropDownSelectionRemoved() {
        stopTicker();
    }

    @Override
    public void onDropDownSizeChanged(double width, double height) {
    }

    @Override
    public void onDropDownClose() {
        stopTicker();
    }

    public void stopTicker() {
        running = false;
        ui.removeCallbacks(ticker);
        sensor.stop();
    }

    @Override
    protected void disposeImpl() {
        stopTicker();
        exec.shutdownNow();
    }
}

