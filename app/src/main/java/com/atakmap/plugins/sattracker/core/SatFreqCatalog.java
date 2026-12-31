package com.atakmap.plugins.sattracker.core;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 卫星频率档案：把 APK 里的种子档和用户的覆盖档合并成一张表。
 *
 * 一颗星有多档，唯一键 (catnum, profileId)。本地 freqs.json 只放“覆盖/新增/删除”，
 * 所以 APP 升级时新的种子档能自动生效，用户的修改也不会被冲掉。
 */
public final class SatFreqCatalog {

    private static final SatFreqCatalog INSTANCE = new SatFreqCatalog();

    public static SatFreqCatalog get() {
        return INSTANCE;
    }

    private SatStore store;
    /** 全部有效档（种子 + 覆盖），key = catnum + "#" + profileId */
    private final LinkedHashMap<String, SatFreqProfile> all = new LinkedHashMap<>();
    /** 仅用户覆盖/新增的档，写回 freqs.json */
    private final LinkedHashMap<String, SatFreqProfile> overrides = new LinkedHashMap<>();

    private SatFreqCatalog() {}

    private static String key(int catnum, String profileId) {
        return catnum + "#" + (profileId == null ? "" : profileId.trim());
    }

    public void init(Context ctx) {
        SatStore s = SatLab.get().store();
        this.store = (s != null) ? s : new SatStore(ctx);
        reload();
    }

    public synchronized void reload() {
        all.clear();
        overrides.clear();
        if (store == null) return;

        // 三层优先级：APK 内置种子 < 云端 manifest 快照在线层 < 用户覆盖。
        // 种子永远从资产读；云端层来自 cloud.json（离线时用上次缓存）；
        // 本地 freqs.json 只存用户的覆盖/新增/删除，升级与在线更新都冲不掉。
        parseInto(store.loadSeedFreqText(), all);

        LinkedHashMap<String, SatFreqProfile> cloud = new LinkedHashMap<>();
        parseInto(store.loadCloudFreqText(), cloud);
        for (Map.Entry<String, SatFreqProfile> e : cloud.entrySet()) {
            e.getValue().source = SatFreqProfile.SOURCE_CLOUD;
            all.put(e.getKey(), e.getValue());
        }

        parseInto(store.loadFreqText(), overrides);
        for (Map.Entry<String, SatFreqProfile> e : overrides.entrySet()) {
            all.put(e.getKey(), e.getValue());
        }
    }

    private static void parseInto(String text, Map<String, SatFreqProfile> out) {
        if (text == null || text.trim().isEmpty()) return;
        try {
            JSONObject root = new JSONObject(text);
            JSONArray arr = root.optJSONArray("profiles");
            if (arr == null) return;
            for (int i = 0; i < arr.length(); i++) {
                SatFreqProfile p = SatFreqProfile.fromJson(arr.optJSONObject(i));
                if (p != null && !p.profileId.isEmpty()) {
                    out.put(key(p.catnum, p.profileId), p);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 某颗星的全部档；推荐档排前面，其次是能用（上下行都全）的，其余按档名排。 */
    public synchronized List<SatFreqProfile> profiles(int catnum) {
        List<SatFreqProfile> out = new ArrayList<>();
        String prefix = catnum + "#";
        for (Map.Entry<String, SatFreqProfile> e : all.entrySet()) {
            if (!e.getKey().startsWith(prefix)) continue;
            SatFreqProfile p = e.getValue();
            if (!p.deleted) out.add(p);
        }
        Collections.sort(out, (a, b) -> {
            int sa = rank(a), sb = rank(b);
            if (sa != sb) return Integer.compare(sa, sb);
            return a.label.compareToIgnoreCase(b.label);
        });
        return out;
    }

    private static int rank(SatFreqProfile p) {
        if (p.recommended && p.usable()) return 0;
        if (p.usable() && p.isFm()) return 1;
        if (p.usable()) return 2;
        return 3;
    }

    /** 有频率档案的卫星编号，升序。 */
    public synchronized List<Integer> satellites() {
        List<Integer> out = new ArrayList<>();
        for (SatFreqProfile p : all.values()) {
            if (p.deleted) continue;
            if (!out.contains(p.catnum)) out.add(p.catnum);
        }
        Collections.sort(out);
        return out;
    }

    public synchronized int profileCount() {
        int n = 0;
        for (SatFreqProfile p : all.values()) if (!p.deleted) n++;
        return n;
    }

    /** 当前激活档：用户选的 > 种子推荐 > 第一档可用的 > 第一档。 */
    public synchronized SatFreqProfile active(int catnum) {
        List<SatFreqProfile> ps = profiles(catnum);
        if (ps.isEmpty()) return null;
        String id = store == null ? "" : store.activeFreqProfile(catnum);
        if (!id.isEmpty()) {
            for (SatFreqProfile p : ps) {
                if (id.equals(p.profileId)) return p;
            }
        }
        for (SatFreqProfile p : ps) if (p.recommended && p.usable()) return p;
        for (SatFreqProfile p : ps) if (p.usable()) return p;
        return ps.get(0);
    }

    public synchronized boolean setActive(int catnum, String profileId) {
        if (store == null) return false;
        for (SatFreqProfile p : profiles(catnum)) {
            if (p.profileId.equals(profileId)) {
                store.setActiveFreqProfile(catnum, profileId);
                return true;
            }
        }
        return false;
    }

    /** 找到档位对象，UI 展示详情时用。 */
    public synchronized SatFreqProfile find(int catnum, String profileId) {
        return all.get(key(catnum, profileId));
    }

    /** 导入一批档位：同键覆盖，其余追加。返回本次写入的档数。 */
    public synchronized int importJson(String json, int source) {
        if (store == null || json == null || json.trim().isEmpty()) return 0;
        LinkedHashMap<String, SatFreqProfile> incoming = new LinkedHashMap<>();
        parseInto(json, incoming);
        if (incoming.isEmpty()) return 0;
        for (Map.Entry<String, SatFreqProfile> e : incoming.entrySet()) {
            SatFreqProfile p = e.getValue();
            if (source >= 0) p.source = source;
            if (p.updatedMs == 0) p.updatedMs = System.currentTimeMillis();
            overrides.put(e.getKey(), p);
            all.put(e.getKey(), p);
        }
        persist();
        return incoming.size();
    }

    /** 删除某档：对种子档写一条 deleted 覆盖，重启也不会再冒出来。 */
    public synchronized boolean remove(int catnum, String profileId) {
        String k = key(catnum, profileId);
        SatFreqProfile p = all.get(k);
        if (p == null) return false;
        SatFreqProfile del = new SatFreqProfile(catnum, profileId);
        del.label = p.label;
        del.deleted = true;
        del.source = SatFreqProfile.SOURCE_USER;
        overrides.put(k, del);
        all.put(k, del);
        persist();
        return true;
    }

    /** 清掉所有覆盖档，回到 APK 内置种子。 */
    public synchronized boolean restoreSeed() {
        if (store == null) return false;
        boolean ok = store.saveFreqText("{\"version\":1,\"profiles\":[]}");
        if (ok) reload();
        return ok;
    }

    /** 导出全部当前有效档（含来源标记），便于备份或迁移。 */
    public synchronized String exportJson() {
        JSONArray arr = new JSONArray();
        for (SatFreqProfile p : all.values()) {
            if (p.deleted) continue;
            arr.put(p.toJson());
        }
        JSONObject root = new JSONObject();
        try {
            root.put("version", 1);
            root.put("attribution", "SatNOGS DB / CC BY-SA 4.0");
            root.put("exportedMs", System.currentTimeMillis());
            root.put("profiles", arr);
        } catch (Throwable ignored) {
        }
        return root.toString();
    }

    /** 导出用户覆盖档，供下次导入时只带改动。 */
    public synchronized String exportOverridesJson() {
        JSONArray arr = new JSONArray();
        for (SatFreqProfile p : overrides.values()) arr.put(p.toJson());
        JSONObject root = new JSONObject();
        try {
            root.put("version", 1);
            root.put("profiles", arr);
        } catch (Throwable ignored) {
        }
        return root.toString();
    }

    private void persist() {
        if (store == null) return;
        store.saveFreqText(exportOverridesJson());
    }

    /** 对话框用：把档位按“档名 + 上下行”排成一行短文本。 */
    public synchronized String displayName(int catnum) {
        SatFreqProfile p = active(catnum);
        if (p == null) return "";
        return String.format(Locale.US, "%s  %.3f/%.3f", p.label, p.uplinkMHz, p.downlinkMHz);
    }
}
