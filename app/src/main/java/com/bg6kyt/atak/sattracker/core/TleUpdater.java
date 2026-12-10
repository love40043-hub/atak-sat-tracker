package com.bg6kyt.atak.sattracker.core;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.zip.GZIPInputStream;

/**
 * 星历下载。URL 完全由调用方给定，默认值只是预置的一条。
 * 支持 HTTP/HTTPS、gzip、以及 ETag / If-Modified-Since 条件请求。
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

            InputStream in = conn.getInputStream();
            String enc = conn.getContentEncoding();
            if (enc != null && enc.toLowerCase().contains("gzip")) {
                in = new GZIPInputStream(in);
            }
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();

            String body = sb.toString();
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
            fetchOmm(url, cb);
        } else {
            fetch(url, null, null, cb);
        }
    }

    /**
     * OMM 型源（如 omm.cloudsat.cn）：先取 manifest.json，按里面 files.ephemeris.url
     * 再取真正的星历文件，把 OMM JSON 里自带的 TLE_LINE1/TLE_LINE2 拼回 TLE 文本。
     * 这样下游解析、存档、导入全都不用改。
     */
    public static void fetchOmm(final String url, final Callback cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                cb.onResult(doFetchOmm(url));
            }
        }, "sat-omm-fetch").start();
    }

    public static boolean looksLikeOmm(String url) {
        String u = url == null ? "" : url.trim().toLowerCase();
        return u.endsWith("manifest.json") || u.contains("omm.cloudsat.cn");
    }

    public static Result doFetchOmm(String manifestUrl) {
        Result r = new Result();
        try {
            String manifest = httpGet(manifestUrl.trim());
            org.json.JSONObject mj = new org.json.JSONObject(manifest);
            String generation = mj.optString("generationId", "");
            org.json.JSONObject files = mj.optJSONObject("files");
            String rel = "";
            if (files != null) {
                org.json.JSONObject ep = files.optJSONObject("ephemeris");
                if (ep != null) rel = ep.optString("url", ep.optString("path", ""));
            }
            if (rel == null || rel.isEmpty()) {
                r.message = "清单里没有 ephemeris 条目";
                return r;
            }
            String epUrl = rel.startsWith("http") ? rel : originOf(manifestUrl.trim()) + (rel.startsWith("/") ? rel : "/" + rel);

            String body = httpGet(epUrl);
            org.json.JSONArray arr = new org.json.JSONArray(body);
            StringBuilder sb = new StringBuilder(arr.length() * 150);
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String l1 = o.optString("TLE_LINE1", "").trim();
                String l2 = o.optString("TLE_LINE2", "").trim();
                if (!l1.startsWith("1 ") || !l2.startsWith("2 ")) continue;
                String name = o.optString("OBJECT_NAME", "").trim();
                if (name.isEmpty()) name = "SAT-" + o.optString("NORAD_CAT_ID", "?");
                sb.append(name).append('\n').append(l1).append('\n').append(l2).append('\n');
            }

            String tle = sb.toString();
            List<Tle> parsed = Tle.parseAll(tle);
            if (parsed.isEmpty()) {
                r.message = "星历里没有可用的 TLE 行";
                return r;
            }
            r.ok = true;
            r.body = tle;
            r.count = parsed.size();
            r.etag = generation;
            r.message = "OMM " + parsed.size() + " 颗 · " + generation;
            return r;
        } catch (Exception e) {
            r.message = e.getClass().getSimpleName() + ": " + e.getMessage();
            return r;
        }
    }

    /** 取 manifest 的协议+主机，用于把相对路径补成完整地址。 */
    private static String originOf(String url) {
        try {
            URL u = new URL(url);
            return u.getProtocol() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        } catch (Exception e) {
            return "";
        }
    }

    private static String httpGet(String url) throws IOException {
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
            InputStream in = conn.getInputStream();
            String enc = conn.getContentEncoding();
            if (enc != null && enc.toLowerCase().contains("gzip")) in = new GZIPInputStream(in);
            StringBuilder sb = new StringBuilder();
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            br.close();
            return sb.toString();
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}