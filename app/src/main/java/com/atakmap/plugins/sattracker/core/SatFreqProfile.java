package com.atakmap.plugins.sattracker.core;

import org.json.JSONObject;

import java.util.Locale;

/**
 * 一颗卫星的一组频率档位。唯一键 = (catnum, profileId)。
 *
 * 一颗星可以同时有多档（话音中继 / 数传 / SSTV / 线性转发…），每档有独立的上行、
 * 下行与亚音，用户自己挑一档作为这颗星的激活档。字段对齐 SatNOGS DB / 云端卫星
 * 的 frequencies 快照，方便以后导入。
 */
public final class SatFreqProfile {

    /** 内置种子（打包在 assets/sat_freqs.json） */
    public static final int SOURCE_SEED = 0;
    /** 用户在插件里手工编辑 */
    public static final int SOURCE_USER = 1;
    /** 从外部 JSON 文件导入 */
    public static final int SOURCE_IMPORT = 2;
    /** 云端卫星 manifest 快照的 frequenciesV2 在线层 */
    public static final int SOURCE_CLOUD = 3;

    public final int catnum;
    public final String profileId;

    public String label = "";
    public String uplinkMode = "";
    public String downlinkMode = "";
    public double uplinkMHz;
    public double downlinkMHz;
    /** CTCSS，Hz；0 = 无亚音 */
    public int upToneHz;
    public int downToneHz;
    /** 线性转发器（不是 FM 中继），影响多普勒处理方式 */
    public boolean linearTransponder;
    /** 内置种子建议的默认档（不是强制，用户可以改） */
    public boolean recommended;
    public int source = SOURCE_SEED;
    public long updatedMs;
    /** 导入时标记某档不再显示；不写进导出文件以外的地方 */
    public boolean deleted;

    public SatFreqProfile(int catnum, String profileId) {
        this.catnum = catnum;
        this.profileId = profileId == null ? "" : profileId.trim();
    }

    public static SatFreqProfile fromJson(JSONObject o) {
        if (o == null) return null;
        int cat = o.optInt("catnum", 0);
        if (cat <= 0) cat = o.optInt("noradId", 0);
        if (cat <= 0) cat = o.optInt("norad_cat_id", 0);
        String id = o.optString("profileId", "");
        if (id.isEmpty()) id = "p" + cat;
        SatFreqProfile p = new SatFreqProfile(cat, id);
        p.label = o.optString("label", o.optString("title", ""));
        p.uplinkMode = o.optString("uplinkMode", o.optString("mode", ""));
        p.downlinkMode = o.optString("downlinkMode", o.optString("downMode", ""));
        p.uplinkMHz = validFreq(o, "uplinkMHz", "upLink");
        p.downlinkMHz = validFreq(o, "downlinkMHz", "downLink");
        p.upToneHz = validTone(o, "upToneHz", "upCtcss");
        p.downToneHz = validTone(o, "downToneHz", "downCtcss");
        p.linearTransponder = o.optBoolean("linearTransponder", o.optBoolean("linerMode", false));
        p.recommended = o.optBoolean("recommended", false);
        p.source = o.optInt("source", SOURCE_SEED);
        p.updatedMs = o.optLong("updatedMs", 0L);
        p.deleted = o.optBoolean("deleted", false);
        if (p.label.isEmpty()) p.label = "Profile " + id;
        return p.catnum > 0 ? p : null;
    }

    private static double validFreq(JSONObject o, String... keys) {
        for (String k : keys) {
            try {
                String raw = o.optString(k, "");
                if (raw == null || raw.trim().isEmpty()) continue;
                double f = Double.parseDouble(raw.trim());
                if (f > 0 && f < 1500) return f;
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    private static int validTone(JSONObject o, String... keys) {
        for (String k : keys) {
            try {
                String raw = o.optString(k, "");
                if (raw == null || raw.trim().isEmpty()) continue;
                double t = Double.parseDouble(raw.trim());
                if (t == 0 || (t >= 67 && t <= 254.1)) return (int) Math.round(t);
            } catch (Throwable ignored) {
            }
        }
        return 0;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("catnum", catnum);
            o.put("profileId", profileId);
            o.put("label", label);
            o.put("uplinkMode", uplinkMode);
            o.put("downlinkMode", downlinkMode);
            o.put("uplinkMHz", uplinkMHz);
            o.put("downlinkMHz", downlinkMHz);
            o.put("upToneHz", upToneHz);
            o.put("downToneHz", downToneHz);
            o.put("linearTransponder", linearTransponder);
            o.put("recommended", recommended);
            o.put("source", source);
            o.put("updatedMs", updatedMs);
            if (deleted) o.put("deleted", true);
        } catch (Throwable ignored) {
        }
        return o;
    }

    public boolean hasUplink() {
        return uplinkMHz > 0;
    }

    public boolean hasDownlink() {
        return downlinkMHz > 0;
    }

    /** 能否用于 N76 这类 FM 电台的卫星模式（上下行都有频点） */
    public boolean usable() {
        return !deleted && hasUplink() && hasDownlink();
    }

    public boolean isFm() {
        String m = (uplinkMode + " " + downlinkMode).toUpperCase(Locale.US);
        return m.contains("FM");
    }

    /** 对话框里的一行摘要：档名 + 上下行 + 亚音 */
    public String summary() {
        StringBuilder sb = new StringBuilder();
        sb.append(label);
        sb.append("\n上行 ");
        sb.append(hasUplink() ? String.format(Locale.US, "%.3f", uplinkMHz) : "—");
        sb.append(" / 下行 ");
        sb.append(hasDownlink() ? String.format(Locale.US, "%.3f", downlinkMHz) : "—");
        sb.append(" MHz");
        if (upToneHz > 0 || downToneHz > 0) {
            sb.append(" · 亚音 ").append(upToneHz > 0 ? upToneHz : "—")
                    .append("/").append(downToneHz > 0 ? downToneHz : "—");
        }
        if (!uplinkMode.isEmpty() || !downlinkMode.isEmpty()) {
            sb.append(" · ").append(uplinkMode);
            if (!downlinkMode.isEmpty() && !downlinkMode.equalsIgnoreCase(uplinkMode)) {
                sb.append("/").append(downlinkMode);
            }
        }
        return sb.toString();
    }

    /** 给天空图侧边信息用的一行短摘要 */
    public String shortLabel() {
        return String.format(Locale.US, "%.3f/%.3f", uplinkMHz, downlinkMHz);
    }

    /**
     * 侧边信息「档位」行：从云端 title 里提出 APRS / SSTV / Voice Repeater 等用途关键词。
     * 去掉 "Mode V/U " 前缀（频段信息用户不关心）和结尾的 CTCSS（亚音已单独一行），
     * 避免和独立的「模式」「亚音」两行重复。
     */
    public String displayTitle() {
        String s = label == null ? "" : label.trim();
        if (s.isEmpty()) return "";
        s = s.replaceFirst("(?i)^Mode\\s+[A-Za-z0-9/\\-]+\\s*-\\s*", "");
        s = s.replaceFirst("(?i)^Mode\\s+[A-Za-z0-9/\\-]+\\s+", "");
        s = s.replaceFirst("(?i)\\s*CTCSS\\s+[0-9.]+\\s*Hz\\s*$", "");
        s = s.replace(" - ", " · ").trim();
        return s;
    }
}
