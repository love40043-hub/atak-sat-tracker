package com.atakmap.plugins.sattracker.core;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 云端卫星 manifest 快照的附加数据（cloud.json）：别名、分类、频率档。
 *
 * 网站把星历、分类、频率拆成 manifest.json 里几个带 sha256/count 的文件；
 * 插件拉下来后落到本地一份 cloud.json，UI 按 NORAD 号查别名、按组筛分类。
 * 不参与 SGP4 计算，纯展示/筛选层，离线时仍能用上一次缓存。
 */
public final class CloudSatData {

    private static final CloudSatData INSTANCE = new CloudSatData();

    public static CloudSatData get() {
        return INSTANCE;
    }

    /** 一个分类组，对应 categories.json 里的 categories[] */
    public static final class Category {
        public final String id;
        public final String zhName;
        public final String enName;
        public final String sourceGroup;
        public final Set<Integer> noradIds;

        Category(String id, String zhName, String enName, String sourceGroup, Set<Integer> ids) {
            this.id = id;
            this.zhName = zhName;
            this.enName = enName;
            this.sourceGroup = sourceGroup;
            this.noradIds = ids;
        }

        public String label() {
            return zhName == null || zhName.isEmpty() ? (enName == null || enName.isEmpty() ? id : enName) : zhName;
        }

        public int size() {
            return noradIds.size();
        }
    }

    private SatStore store;
    private volatile String generation = "";
    private volatile String generatedAt = "";
    private volatile int ephemerisCount;
    private volatile int categoryCount;
    private volatile int freqCount;
    private volatile Map<Integer, String> aliases = new LinkedHashMap<>();
    private volatile List<Category> categories = new ArrayList<>();

    private CloudSatData() {}

    public synchronized void init(Context ctx) {
        SatStore s = SatLab.get().store();
        this.store = (s != null) ? s : new SatStore(ctx);
        reload();
    }

    public synchronized void reload() {
        generation = "";
        generatedAt = "";
        ephemerisCount = 0;
        categoryCount = 0;
        freqCount = 0;
        aliases = new LinkedHashMap<>();
        categories = new ArrayList<>();
        if (store == null) return;

        String text = store.loadCloudText();
        if (text == null || text.trim().isEmpty()) return;
        try {
            JSONObject root = new JSONObject(text);
            generation = root.optString("generation", "");
            generatedAt = root.optString("generatedAt", "");
            ephemerisCount = root.optInt("ephemerisCount", 0);
            categoryCount = root.optInt("categoryCount", 0);
            freqCount = root.optInt("freqCount", 0);

            JSONObject am = root.optJSONObject("aliases");
            if (am != null) {
                java.util.Iterator<String> it = am.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String v = am.optString(k, "");
                    if (!v.isEmpty()) {
                        try {
                            aliases.put(Integer.parseInt(k), v);
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }

            JSONArray cs = root.optJSONArray("categories");
            if (cs != null) {
                List<Category> out = new ArrayList<>();
                for (int i = 0; i < cs.length(); i++) {
                    JSONObject o = cs.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("id", "");
                    if (id.isEmpty()) continue;
                    JSONObject nm = o.optJSONObject("name");
                    String zh = nm == null ? "" : nm.optString("zh-Hans", "");
                    String en = nm == null ? o.optString("name", "") : nm.optString("en", "");
                    Set<Integer> ids = new LinkedHashSet<>();
                    JSONArray arr = o.optJSONArray("noradIds");
                    if (arr != null) {
                        for (int j = 0; j < arr.length(); j++) {
                            try {
                                ids.add(Integer.parseInt(String.valueOf(arr.opt(j)).trim()));
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    }
                    out.add(new Category(id, zh, en, o.optString("sourceGroup", ""), ids));
                }
                categories = out;
            }
        } catch (Throwable ignored) {
        }
    }

    public String generation() {
        return generation;
    }

    public String generatedAt() {
        return generatedAt;
    }

    public int ephemerisCount() {
        return ephemerisCount;
    }

    public int categoryCount() {
        return categoryCount;
    }

    public int freqCount() {
        return freqCount;
    }

    /** 是否有可用的云端快照（哪怕只拉到一次）。 */
    public boolean available() {
        return !generation.isEmpty();
    }

    /** 完整别名串，逗号分隔；无别名返回空串。 */
    public String alias(int catnum) {
        String s = aliases.get(catnum);
        return s == null ? "" : s;
    }

    /**
     * 列表首行要显示的别名：网站 alias 是「正式名, 英文名, OBJECT X」这类逗号串，
     * 取第一个不是占位名、也不是主名的项。没有合适的就返回空串。
     */
    public String primaryAlias(int catnum, String mainName) {
        String s = alias(catnum);
        if (s.isEmpty()) return "";
        for (String part : s.split(",")) {
            String p = part.trim();
            if (p.isEmpty() || isPlaceholder(p)) continue;
            if (mainName != null && p.equalsIgnoreCase(mainName.trim())) continue;
            return p;
        }
        return "";
    }

    /** 搜索用：把 name 与整条 alias 一起当可匹配文本。 */
    public boolean matches(int catnum, String lowerQuery) {
        if (lowerQuery == null || lowerQuery.isEmpty()) return true;
        String a = alias(catnum);
        return !a.isEmpty() && a.toLowerCase(Locale.US).contains(lowerQuery);
    }

    private static boolean isPlaceholder(String n) {
        String s = n.trim().toUpperCase(Locale.US);
        return s.isEmpty() || s.startsWith("OBJECT ") || s.startsWith("TBA -");
    }

    public List<Category> categories() {
        return Collections.unmodifiableList(categories);
    }

    public Category category(String id) {
        if (id == null || id.isEmpty()) return null;
        for (Category c : categories) if (id.equals(c.id)) return c;
        return null;
    }

    public String categoryName(String id) {
        Category c = category(id);
        return c == null ? "" : c.label();
    }

    public boolean inCategory(String id, int catnum) {
        Category c = category(id);
        return c != null && c.noradIds.contains(catnum);
    }

    /** 设置页用的一行快照摘要。 */
    public String summary() {
        if (!available()) return "云端快照 —（未拉取）";
        return String.format(Locale.US, "快照 %s · 星历 %d · 分类 %d · 频率 %d",
                generation, ephemerisCount, categoryCount, freqCount);
    }
}
