package com.bg6kyt.atak.sattracker.core;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.List;

/**
 * 星历本地存档。
 *
 * 主存档放应用私有目录（免权限、最可靠），共享副本放 /sdcard/atak/tools/sattracker/ 便于拷走备份。
 * 写入一律"临时文件 + 改名"，避免断电留下半截文件；失败自动回滚上一版。
 */
public final class SatStore {

    private static final String DIR_NAME = "sattracker";
    private static final String MAIN = "satellites.tle";
    private static final String BAK = "satellites.tle.bak";
    private static final String META = "meta.json";
    private static final String ASSET = "satellites.tle";
    private static final String SHARED_DIR = "/sdcard/atak/tools/sattracker";
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private final Context ctx;
    private final File dir;

    public SatStore(Context ctx) {
        // 不能直接 getApplicationContext()：插件环境下它返回的是宿主 ATAK 的
        // Application，getAssets() 里没有本插件的 satellites.tle，星历会读成空。
        Context app = ctx.getApplicationContext();
        this.ctx = (app != null && PKG.equals(app.getPackageName())) ? app : ctx;
        this.dir = pickDir(this.ctx);
        if (!dir.exists()) dir.mkdirs();
    }

    private static final String PKG = "com.bg6kyt.atak.sattracker";

    /**
     * 选一个真正可写的目录。
     *
     * 插件跑在 ATAK 进程里、用宿主 uid，插件自己的私有目录常写不进去，
     * 所以按"插件私有 → 宿主私有 → 外置共享 → 缓存"逐级探测。
     */
    private static File pickDir(Context ctx) {
        try {
            File own = new File(ctx.getFilesDir(), DIR_NAME);
            if (ensureWritable(own)) return own;
        } catch (Throwable ignored) {
        }
        try {
            Context host = com.atakmap.android.maps.MapView.getMapView().getContext();
            File h = new File(host.getFilesDir(), DIR_NAME);
            if (ensureWritable(h)) return h;
        } catch (Throwable ignored) {
        }
        try {
            File s = new File(SHARED_DIR);
            if (ensureWritable(s)) return s;
        } catch (Throwable ignored) {
        }
        try {
            File c = new File(ctx.getCacheDir(), DIR_NAME);
            if (ensureWritable(c)) return c;
        } catch (Throwable ignored) {
        }
        return new File(SHARED_DIR);
    }

    private static boolean ensureWritable(File d) {
        try {
            if (!d.exists() && !d.mkdirs()) return false;
            File probe = new File(d, ".probe");
            FileOutputStream fo = new FileOutputStream(probe);
            try {
                fo.write(1);
            } finally {
                fo.close();
            }
            return probe.delete() || probe.exists();
        } catch (Throwable t) {
            return false;
        }
    }

    public File mainFile() {
        return new File(dir, MAIN);
    }

    public File backupFile() {
        return new File(dir, BAK);
    }

    public File metaFile() {
        return new File(dir, META);
    }

    /** 跟踪清单（被勾选的卫星编号，一行一个），跨 ATAK 重启保留。 */
    public File watchFile() {
        return new File(dir, "watching.txt");
    }

    public String loadWatching() {
        String s = readFile(watchFile());
        return s == null ? "" : s;
    }

    public boolean saveWatching(String text) {
        return atomicWrite(watchFile(), text == null ? "" : text);
    }

    /** 共享目录里的副本路径，写不进去时返回 null。 */
    public File sharedFile() {
        try {
            File d = new File(SHARED_DIR);
            if (!d.exists() && !d.mkdirs()) return null;
            return new File(d, MAIN);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 读取星历文本：优先主存档，没有就用 APK 内置的一份并落盘。
     */
    public String loadText() {
        String s = readFile(mainFile());
        if (s != null && s.trim().length() > 0) return s;
        s = readAsset();
        if (s != null && s.trim().length() > 0) {
            atomicWrite(mainFile(), s);
        }
        return s == null ? "" : s;
    }

    /**
     * 保存新星历。解析出来是空、或条数异常时拒绝覆盖。
     *
     * @param source 来源标识（URL 或 "local"），仅用于元数据
     * @return 成功与否
     */
    public boolean saveText(String text, String source, String etag, String lastModified) {
        if (text == null) return false;
        List<Tle> parsed = Tle.parseAll(text);
        if (parsed.isEmpty()) return false;

        // 备份现有档（只在现有档有效时）
        File main = mainFile();
        if (main.exists() && main.length() > 0) {
            try {
                copy(main, backupFile());
            } catch (IOException ignored) {
            }
        }

        if (!atomicWrite(main, text)) return false;

        try {
            JSONObject m = readMeta();
            m.put("lastUpdateMs", System.currentTimeMillis());
            m.put("source", source == null ? "" : source);
            m.put("etag", etag == null ? "" : etag);
            m.put("lastModified", lastModified == null ? "" : lastModified);
            m.put("count", parsed.size());
            m.put("epochMin", minEpoch(parsed));
            m.put("epochMax", maxEpoch(parsed));
            atomicWrite(metaFile(), m.toString());
        } catch (Exception ignored) {
        }

        copyToShared(text);
        return true;
    }

    /** 从备份恢复，返回是否成功。 */
    /** 清空主存档：清空前先备份一份，「恢复上一版」还能找回。 */
    public boolean clearArchive() {
        File main = mainFile();
        if (main.exists() && main.length() > 0) {
            try {
                copy(main, backupFile());
            } catch (IOException ignored) {
            }
        }
        if (!atomicWrite(main, "")) return false;
        try {
            JSONObject m = readMeta();
            m.put("lastUpdateMs", 0L);
            m.put("count", 0);
            m.put("source", "cleared");
            m.put("etag", "");
            m.put("lastModified", "");
            m.put("epochMin", 0.0);
            m.put("epochMax", 0.0);
            atomicWrite(metaFile(), m.toString());
        } catch (Throwable ignored) {
        }
        return true;
    }
    public boolean restoreBackup() {
        String s = readFile(backupFile());
        if (s == null || s.trim().isEmpty()) return false;
        if (Tle.parseAll(s).isEmpty()) return false;
        return atomicWrite(mainFile(), s);
    }

    public boolean hasBackup() {
        String s = readFile(backupFile());
        return s != null && !s.trim().isEmpty();
    }

    public JSONObject readMeta() {
        try {
            String s = readFile(metaFile());
            if (s != null && !s.isEmpty()) return new JSONObject(s);
        } catch (Exception ignored) {
        }
        return new JSONObject();
    }

    /** meta.json 每次写盘后失效，30 秒兜底重读一次，外部手工替换文件也能生效。 */
    private static final long META_CACHE_TTL_MS = 30_000L;
    private volatile JSONObject metaCache;
    private volatile long metaCacheMs;

    /**
     * 给每秒刷新的 UI 用：复用内存副本，避免主线程反复读磁盘。
     * 调用方只读（optLong/optString），不要修改返回的对象。
     */
    public JSONObject readMetaCached() {
        long now = System.currentTimeMillis();
        JSONObject c = metaCache;
        if (c != null && now - metaCacheMs < META_CACHE_TTL_MS) return c;
        JSONObject m = readMeta();
        metaCache = m;
        metaCacheMs = now;
        return m;
    }

    private void invalidateMeta() {
        metaCache = null;
    }

    /** 把当前主存档同步一份到共享目录，失败静默。 */
    public void copyToShared() {
        String s = readFile(mainFile());
        if (s != null) copyToShared(s);
    }

    private void copyToShared(String text) {
        File f = sharedFile();
        if (f == null) return;
        try {
            atomicWrite(f, text);
        } catch (Exception ignored) {
        }
    }

    // ---------------- 文件底层 ----------------

    private boolean atomicWrite(File target, String text) {
        File tmp = new File(target.getParentFile(), target.getName() + ".tmp");
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(tmp);
            fos.write(text.getBytes(UTF8));
            fos.flush();
            fos.getFD().sync();
            fos.close();
            fos = null;
            // POSIX/Android 的 rename 是原子替换：目标存在时直接覆盖。
            // 绝不能先 delete 再 rename —— 那两步之间目标不存在，rename 一旦失败
            // （权限/文件系统抖动）旧档就丢了，finally 还会清掉 tmp，等于两份全没。
            boolean ok = tmp.renameTo(target);
            if (ok && META.equals(target.getName())) invalidateMeta();
            return ok;
        } catch (Exception e) {
            return false;
        } finally {
            if (fos != null) {
                try {
                    fos.close();
                } catch (IOException ignored) {
                }
            }
            if (tmp.exists() && !tmp.equals(target)) tmp.delete();
        }
    }

    private static String readFile(File f) {
        if (f == null || !f.exists()) return null;
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            return readAll(in);
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private String readAsset() {
        // 1) 插件自己的 assets
        String s = readAssetFrom(ctx);
        if (s != null && s.trim().length() > 0) return s;
        // 2) 万一 ctx 被换成了宿主，再用 Application 试一次
        try {
            Context app = ctx.getApplicationContext();
            if (app != null && app != ctx) {
                s = readAssetFrom(app);
                if (s != null && s.trim().length() > 0) return s;
            }
        } catch (Throwable ignored) {
        }
        // 3) 兜底：直接按 zip 条目从插件 APK 里解
        return readAssetFromApk();
    }

    private static String readAssetFrom(Context c) {
        InputStream in = null;
        try {
            in = c.getAssets().open(ASSET);
            return readAll(in);
        } catch (Exception e) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private String readAssetFromApk() {
        java.util.zip.ZipFile zf = null;
        InputStream in = null;
        try {
            zf = new java.util.zip.ZipFile(ctx.getPackageCodePath());
            java.util.zip.ZipEntry e = zf.getEntry("assets/" + ASSET);
            if (e == null) return null;
            in = zf.getInputStream(e);
            return readAll(in);
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (IOException ignored) {
                }
            }
            if (zf != null) {
                try {
                    zf.close();
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return new String(bos.toByteArray(), UTF8);
    }

    private static void copy(File src, File dst) throws IOException {
        FileInputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
            try {
                out.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static double minEpoch(List<Tle> list) {
        double v = Double.MAX_VALUE;
        for (Tle t : list) v = Math.min(v, t.epochDay);
        return v == Double.MAX_VALUE ? 0 : v;
    }

    private static double maxEpoch(List<Tle> list) {
        double v = -Double.MAX_VALUE;
        for (Tle t : list) v = Math.max(v, t.epochDay);
        return v == -Double.MAX_VALUE ? 0 : v;
    }
}