package com.bg6kyt.atak.sattracker.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.List;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/**
 * 星历下载。URL 完全由调用方给定，默认值只是预置的一条。
 * 支持 HTTP/HTTPS、gzip、以及 ETag / If-Modified-Since 条件请求。
 *
 * 云端卫星型源（omm.cloudsat.cn/manifest.json）走 manifest 驱动的整包快照：
 * 按 files 里的 url/path 分别拉 ephemeris / categories / frequenciesV2，
 * 逐份校验 sha256 与 count，再拼成 TLE 文本 + 一份 cloud.json 附加数据。
 *
 * 所有网络动作都在独立线程执行，调用方不能在主线程里调。
 */
public final class TleUpdater {

    public interface Callback {
        /** @param notModified 服务器返回 304 时为 true */
        void onResult(Result r);
    }

    public static final class Result {
        public boolean ok;
        public boolean notModified;
        public int count;
        public String body;
        public String etag;
        public String lastModified;
        public String message;
        /** manifest 快照附加数据（别名/分类/频率档），非 OMM 源为 null */
        public String cloudJson;
    }

    private TleUpdater() {}

    public static void fetch(final String url, final String etag, final String lastModified,
                             final Callback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                cb.onResult(doFetch(url, etag, lastModified));
            }
        }, "sat-tle-fetch").start();
    }

    public static Result doFetch(String url, String etag, String lastModified) {
        Result r = new Result();
        HttpURLConnection conn = null;
        try {
            String u = url == null ? "" : url.trim();
            if (u.isEmpty()) {
                r.message = "地址为空";
                return r;
            }
            // Celestrak 新版地址在部分网络下走 https 更稳；用户填 http 也照发
            conn = (HttpURLConnection) new URL(u).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "ATAK-SatTracker/1.0 (BG6KYT)");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            if (etag != null && !etag.isEmpty()) conn.setRequestProperty("If-None-Match", etag);
            if (lastModified != null && !lastModified.isEmpty()) {
                conn.setRequestProperty("If-Modified-Since", lastModified);
            }

            int code = conn.getResponseCode();
            r.etag = conn.getHeaderField("ETag");
            r.lastModified = conn.getHeaderField("Last-Modified");

            if (code == 304) {
                r.ok = true;
                r.notModified = true;
                r.message = "本地已是最新";
                return r;
            }
            if (code != 200) {
                r.message = "HTTP " + code;
                return r;
            }

            byte[] raw = readBody(conn);
            String body = new String(raw, "UTF-8");
            List<Tle> parsed = Tle.parseAll(body);
            if (parsed.isEmpty()) {
                r.message = "内容不是 TLE，或服务器返回了错误页";
                return r;
            }
            r.ok = true;
            r.body = body;
            r.count = parsed.size();
            r.message = "获取 " + parsed.size() + " 颗";
            return r;
        } catch (Exception e) {
            r.message = e.getClass().getSimpleName() + ": " + e.getMessage();
            return r;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** 只做连通性与格式测试，不落盘。 */
    public static void test(String url, final Callback cb) {
        if (looksLikeOmm(url)) {
            fetchOmm(url, null, cb);
        } else {
            fetch(url, null, null, cb);
        }
    }

    /**
     * OMM 型源（云端卫星）：先取 manifest.json，再按 files 拉整包快照。
     * 下游仍只认 TLE 文本，附加数据单独放在 Result.cloudJson 里落盘。
     */
    public static void fetchOmm(final String url, final Callback cb) {
        fetchOmm(url, null, cb);
    }

    /** @param knownGeneration 本地已保存的 generationId，用于跳过未变化的快照 */
    public static void fetchOmm(final String url, final String knownGeneration, final Callback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                cb.onResult(doFetchOmm(url, knownGeneration));
            }
        }, "sat-omm-fetch").start();
    }

    public static boolean looksLikeOmm(String url) {
        String u = url == null ? "" : url.trim().toLowerCase(Locale.US);
        return u.endsWith("manifest.json") || u.contains("omm.cloudsat.cn");
    }

    public static Result doFetchOmm(String manifestUrl) {
        return doFetchOmm(manifestUrl, null);
    }

    public static Result doFetchOmm(String manifestUrl, String knownGeneration) {
        Result r = new Result();
        try {
            String base = manifestUrl == null ? "" : manifestUrl.trim();
            String manifest = httpGet(base);
            org.json.JSONObject mj = new org.json.JSONObject(manifest);
            String generation = mj.optString("generationId", "");
            String generatedAt = mj.optString("generatedAt", "");
            org.json.JSONObject files = mj.optJSONObject("files");
            if (files == null) {
                r.message = "清单里没有 files";
                return r;
            }
            r.etag = generation;

            // 与网站一致：generationId 未变就是同一包数据，不必重复下载三个文件
            if (knownGeneration != null && !knownGeneration.isEmpty()
                    && knownGeneration.equals(generation)) {
                r.ok = true;
                r.notModified = true;
                r.message = "本地已是最新 · " + generation;
                return r;
            }

            // ---- 1. 星历 ----
            org.json.JSONObject epEntry = files.optJSONObject("ephemeris");
            String epRel = fileUrl(files, "ephemeris");
            if (epRel.isEmpty()) {
                r.message = "清单里没有 ephemeris 条目";
                return r;
            }
            byte[] epRaw = httpGetBytes(resolve(base, epRel));
            verify(epRaw, epEntry);
            org.json.JSONArray arr = new org.json.JSONArray(new String(epRaw, "UTF-8"));
            checkCount(arr.length(), epEntry, "ephemeris");

            StringBuilder sb = new StringBuilder(arr.length() * 150);
            org.json.JSONObject aliases = new org.json.JSONObject();
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String l1 = o.optString("TLE_LINE1", "").trim();
                String l2 = o.optString("TLE_LINE2", "").trim();
                if (!l1.startsWith("1 ") || !l2.startsWith("2 ")) continue;
                String norad = o.optString("NORAD_CAT_ID", "").trim();
                String official = o.optString("OBJECT_NAME", "").trim();
                // 网站显示名优先用自定义 name 覆盖官方 OBJECT_NAME
                String name = o.optString("name", "").trim();
                if (name.isEmpty()) name = official;
                if (name.isEmpty()) name = "SAT-" + (norad.isEmpty() ? "?" : norad);
                String alias = o.optString("alias", "").trim();
                if (alias.isEmpty() && !official.isEmpty() && !official.equals(name)) {
                    alias = official;
                }
                if (!alias.isEmpty() && !norad.isEmpty()) aliases.put(norad, alias);
                sb.append(name).append('\n').append(l1).append('\n').append(l2).append('\n');
            }

            String tle = sb.toString();
            List<Tle> parsed = Tle.parseAll(tle);
            if (parsed.isEmpty()) {
                r.message = "星历里没有可用的 TLE 行";
                return r;
            }

            // ---- 2. 分类 ----
            org.json.JSONArray cats = new org.json.JSONArray();
            String catRel = fileUrl(files, "categories");
            if (!catRel.isEmpty()) {
                byte[] catRaw = httpGetBytes(resolve(base, catRel));
                org.json.JSONObject catEntry = files.optJSONObject("categories");
                verify(catRaw, catEntry);
                org.json.JSONObject cj = new org.json.JSONObject(new String(catRaw, "UTF-8"));
                org.json.JSONArray ca = cj.optJSONArray("categories");
                if (ca != null) {
                    checkCount(ca.length(), catEntry, "categories");
                    cats = ca;
                }
            }

            // ---- 3. 频率档（优先精简版 frequenciesV2，字段与 SatFreqProfile 对齐）----
            org.json.JSONArray profiles = new org.json.JSONArray();
            String fvKey = files.has("frequenciesV2") ? "frequenciesV2" : "frequencies";
            String fvRel = fileUrl(files, fvKey);
            if (!fvRel.isEmpty()) {
                byte[] fvRaw = httpGetBytes(resolve(base, fvRel));
                org.json.JSONObject fvEntry = files.optJSONObject(fvKey);
                verify(fvRaw, fvEntry);
                org.json.JSONArray fv = new org.json.JSONArray(new String(fvRaw, "UTF-8"));
                checkCount(fv.length(), fvEntry, fvKey);
                for (int i = 0; i < fv.length(); i++) {
                    org.json.JSONObject p = fv.optJSONObject(i);
                    if (p == null) continue;
                    // V2 用 _id 当唯一键，转成插件的 profileId；其余字段 fromJson 原生支持
                    String id = p.optString("profileId", "");
                    if (id.isEmpty()) id = p.optString("_id", p.optString("uuid", ""));
                    if (id.isEmpty()) continue;
                    p.put("profileId", id);
                    profiles.put(p);
                }
            }

            org.json.JSONObject cloud = new org.json.JSONObject();
            cloud.put("generation", generation);
            cloud.put("generatedAt", generatedAt);
            cloud.put("ephemerisCount", arr.length());
            cloud.put("categoryCount", cats.length());
            cloud.put("freqCount", profiles.length());
            cloud.put("aliases", aliases);
            cloud.put("categories", cats);
            cloud.put("profiles", profiles);

            r.ok = true;
            r.body = tle;
            r.count = parsed.size();
            r.cloudJson = cloud.toString();
            r.message = String.format(Locale.US, "云端快照 %d 颗 · %d 组 · %d 档 · %s",
                    parsed.size(), cats.length(), profiles.length(), generation);
            return r;
        } catch (Exception e) {
            r.message = e.getClass().getSimpleName() + ": " + e.getMessage();
            return r;
        }
    }

    private static String fileUrl(org.json.JSONObject files, String key) {
        org.json.JSONObject o = files.optJSONObject(key);
        if (o == null) return "";
        String rel = o.optString("url", "");
        if (rel.isEmpty()) rel = o.optString("path", "");
        return rel;
    }

    /** 取 manifest 的协议+主机，把相对路径补成完整地址。 */
    private static String resolve(String manifestUrl, String rel) {
        if (rel == null || rel.isEmpty()) return "";
        if (rel.startsWith("http")) return rel;
        return originOf(manifestUrl) + (rel.startsWith("/") ? rel : "/" + rel);
    }

    private static String originOf(String url) {
        try {
            URL u = new URL(url);
            return u.getProtocol() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        } catch (Exception e) {
            return "";
        }
    }

    /** 按 manifest 里的 sha256 校验原始字节（gzip 解压后）。 */
    private static void verify(byte[] data, org.json.JSONObject entry) throws IOException {
        if (entry == null) return;
        String expect = entry.optString("sha256", "").toLowerCase(Locale.US);
        if (expect.isEmpty()) return;
        if (!expect.equals(sha256Hex(data).toLowerCase(Locale.US))) {
            throw new IOException("快照 sha256 校验失败");
        }
    }

    private static void checkCount(int actual, org.json.JSONObject entry, String name) throws IOException {
        if (entry == null) return;
        int expect = entry.optInt("count", -1);
        if (expect >= 0 && expect != actual) {
            throw new IOException(name + " 条数不符：" + actual + "/" + expect);
        }
    }

    private static String sha256Hex(byte[] data) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] h = md.digest(data);
            StringBuilder sb = new StringBuilder(h.length * 2);
            for (byte b : h) sb.append(String.format(Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            throw new IOException("sha256 不可用", e);
        }
    }

    private static String httpGet(String url) throws IOException {
        return new String(httpGetBytes(url), "UTF-8");
    }

    private static byte[] httpGetBytes(String url) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "ATAK-SatTracker/1.0 (BG6KYT)");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code + " @" + url);
            return readBody(conn);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] readBody(HttpURLConnection conn) throws IOException {
        InputStream in = conn.getInputStream();
        String enc = conn.getContentEncoding();
        if (enc != null && enc.toLowerCase(Locale.US).contains("gzip")) in = new GZIPInputStream(in);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toByteArray();
    }
}
