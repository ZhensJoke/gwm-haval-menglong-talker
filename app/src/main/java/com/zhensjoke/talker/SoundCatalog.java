package com.zhensjoke.talker;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Environment;
import android.os.StatFs;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 音效库。当前清单为空，等你提供列表后再写入 assets/sounds/catalog.json。
 * 本地导入的 WAV 会放在「本地导入」分组，不依赖云端下载。
 */
final class SoundCatalog {
    static final class Sound {
        final String id;
        final String name;
        final String group;
        final String url;
        final boolean local;

        Sound(String id, String name, String group, String url, boolean local) {
            this.id = id;
            this.name = name;
            this.group = group;
            this.url = url;
            this.local = local;
        }

        String bindKey() {
            return local ? "file:" + id : "lib:" + id;
        }
    }

    private final Context ctx;
    private final File localDir;
    private final File talkerDir;
    private final File uploadDir;
    private final File backupDir;
    private final List<Sound> sounds = new ArrayList<>();
    private final List<String[]> migratedKeys = new ArrayList<>();

    SoundCatalog(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        File base = ctx.getExternalFilesDir(null);
        if (base == null) base = ctx.getFilesDir();
        this.localDir = new File(base, "sounds");
        if (!localDir.exists()) localDir.mkdirs();
        File sd = Environment.getExternalStorageDirectory();
        if (sd == null) sd = new File("/storage/emulated/0");
        this.talkerDir = new File(sd, "talker");
        this.uploadDir = new File(talkerDir, "upload");
        this.backupDir = new File(talkerDir, "backup");
        ensurePublicDirs();
        migrateLegacyImports();
        reload();
    }

    boolean ensurePublicDirs() {
        boolean ok = true;
        if (!talkerDir.exists() && !talkerDir.mkdirs()) ok = false;
        if (!uploadDir.exists() && !uploadDir.mkdirs()) ok = false;
        if (!backupDir.exists() && !backupDir.mkdirs()) ok = false;
        File factoryBak = new File(backupDir, "factory");
        if (!factoryBak.exists()) factoryBak.mkdirs();
        return ok && uploadDir.isDirectory();
    }

    File backupDir() {
        return backupDir;
    }

    synchronized List<String[]> takeMigratedKeys() {
        List<String[]> out = new ArrayList<>(migratedKeys);
        migratedKeys.clear();
        return out;
    }

    synchronized void migrateLegacyImports() {
        File[] files = localDir.listFiles();
        if (files == null) return;
        for (File src : files) {
            if (!src.isFile()) continue;
            String name = src.getName();
            if (!name.toLowerCase(Locale.US).endsWith(".wav")) continue;
            if (isBundledCacheName(name)) continue;
            File dest = uniqueUploadFile(name);
            if (!src.renameTo(dest)) {
                try {
                    copyFile(src, dest);
                    src.delete();
                } catch (Exception ignored) {
                    continue;
                }
            }
            migratedKeys.add(new String[]{
                    "file:" + src.getAbsolutePath(),
                    "file:" + dest.getAbsolutePath()
            });
        }
    }

    private boolean isBundledCacheName(String name) {
        String base = name.replaceFirst("(?i)\\.wav$", "");
        for (Sound s : sounds) {
            if (!s.local && base.equals(s.id)) return true;
        }
        return base.matches("(?i)b\\d{2}") || "u01".equalsIgnoreCase(base) || "shut_template".equalsIgnoreCase(base);
    }

    private File uniqueUploadFile(String name) {
        File dest = new File(uploadDir, name);
        if (!dest.exists()) return dest;
        String base = name.replaceFirst("(?i)\\.wav$", "");
        int i = 2;
        while (true) {
            File cand = new File(uploadDir, base + "_" + i + ".wav");
            if (!cand.exists()) return cand;
            i++;
        }
    }

    private static void copyFile(File from, File to) throws Exception {
        FileInputStream in = new FileInputStream(from);
        FileOutputStream out = new FileOutputStream(to);
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        out.close();
    }

    synchronized void reload() {
        sounds.clear();
        loadBundled();
        loadLocal();
    }

    synchronized List<Sound> all() {
        return new ArrayList<>(sounds);
    }

    synchronized boolean isEmpty() {
        return sounds.isEmpty();
    }

    File localDir() {
        return localDir;
    }

    File uploadDir() {
        return uploadDir;
    }

    File cacheDir() {
        return ctx.getCacheDir();
    }

    String freeSpaceText() {
        try {
            File probe = uploadDir.exists() ? uploadDir : talkerDir;
            StatFs stat = new StatFs(probe.getAbsolutePath());
            long bytes = stat.getAvailableBytes();
            if (bytes >= 1024L * 1024L * 1024L) {
                return String.format(Locale.CHINA, "%.1fGB", bytes / (1024.0 * 1024.0 * 1024.0));
            }
            if (bytes >= 1024L * 1024L) {
                return String.format(Locale.CHINA, "%.0fMB", bytes / (1024.0 * 1024.0));
            }
            return Math.max(0, bytes / 1024) + "KB";
        } catch (Exception e) {
            return "未知";
        }
    }

    byte[] read(String bindKey) throws Exception {
        if (bindKey == null || bindKey.isEmpty()) return null;
        if (bindKey.startsWith("file:")) {
            File f = new File(bindKey.substring(5));
            if (!f.isAbsolute()) f = new File(localDir, bindKey.substring(5));
            return readFile(f);
        }
        if (bindKey.startsWith("lib:")) {
            String id = bindKey.substring(4);
            File cached = new File(localDir, id + ".wav");
            if (cached.exists()) return readFile(cached);
            try {
                InputStream in = ctx.getAssets().open("sounds/" + id + ".wav");
                return readAll(in);
            } catch (Exception ignored) {
            }
            throw new Exception("音效尚未下载：" + id);
        }
        File f = new File(bindKey);
        if (f.exists()) return readFile(f);
        return null;
    }

    File importWav(byte[] wav, String name) throws Exception {
        ensurePublicDirs();
        return importAudio(uploadDir, wav, name, ctx.getCacheDir());
    }

    File importAudio(File destDir, byte[] data, String name, File cacheDir) throws Exception {
        if (destDir == null) throw new Exception("保存目录无效");
        if (!destDir.exists() && !destDir.mkdirs()) throw new Exception("无法创建目录：" + destDir.getAbsolutePath());
        if (data == null || data.length < 16) throw new Exception("文件为空");

        String rawName = name == null || name.trim().isEmpty() ? "import" : name.trim();
        String safe = rawName.replaceAll("[\\\\/:*?\"<>|]", "_");
        boolean mp3 = Mp3.looksLikeMp3(safe, data);
        byte[] wav;
        if (Wav.isWav(data)) {
            wav = Wav.normalize(data);
            if (wav == null || !Wav.isWav(wav)) throw new Exception("WAV 无法识别");
        } else if (mp3) {
            wav = Mp3.decodeToWav(data, cacheDir);
            wav = Wav.normalize(wav);
            if (wav == null || !Wav.isWav(wav)) throw new Exception("MP3 转 WAV 失败");
        } else {
            throw new Exception("只支持 WAV 或 MP3");
        }

        String base = safe.replaceFirst("(?i)\\.(wav|mp3|mpeg|mp2|mpp3)$", "");
        if (base.isEmpty()) base = "import";
        File out = new File(destDir, base + ".wav");
        FileOutputStream fos = new FileOutputStream(out);
        fos.write(wav);
        fos.close();

        File leftover = new File(destDir, base + ".mp3");
        if (leftover.exists()) leftover.delete();
        File leftover2 = new File(destDir, safe);
        if (leftover2.exists() && leftover2.getName().toLowerCase(Locale.US).endsWith(".mp3")) leftover2.delete();

        reload();
        return out;
    }

    boolean canManage(Sound s) {
        return s != null && s.local && s.id != null && !s.id.isEmpty();
    }

    File renameLocal(Sound s, String newName) throws Exception {
        if (!canManage(s)) throw new Exception("这个音效不能改名");
        File src = new File(s.id);
        if (!src.exists()) throw new Exception("音效文件不存在");
        String base = cleanBaseName(newName);
        File dest = new File(src.getParentFile(), base + ".wav");
        if (src.getAbsolutePath().equals(dest.getAbsolutePath())) return src;
        if (dest.exists()) throw new Exception("已经有同名音效");
        if (!src.renameTo(dest)) throw new Exception("改名失败");
        reload();
        return dest;
    }

    void deleteLocal(Sound s) throws Exception {
        if (!canManage(s)) throw new Exception("这个音效不能删除");
        File src = new File(s.id);
        if (src.exists() && !src.delete()) throw new Exception("删除失败");
        reload();
    }

    static String cleanBaseName(String name) throws Exception {
        String raw = name == null ? "" : name.trim();
        raw = raw.replaceFirst("(?i)\\.wav$", "").trim();
        raw = raw.replaceAll("[\\\\/:*?\"<>|]", "_");
        if (raw.isEmpty()) throw new Exception("名称不能为空");
        return raw;
    }

    File customDir() {
        return null;
    }

    void setCustomDir(String path) {
    }

    boolean onlineDownloadEnabled() {
        return false;
    }

    String onlineHint() {
        return "在线下载尚未接入。提供音效列表后即可启用。";
    }

    private void loadBundled() {
        try {
            AssetManager am = ctx.getAssets();
            InputStream in = am.open("sounds/catalog.json");
            String json = new String(readAll(in), "UTF-8");
            JSONObject root = new JSONObject(json);
            JSONArray arr = root.optJSONArray("sounds");
            if (arr == null) return;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String id = o.optString("id", "").trim();
                if (id.isEmpty()) continue;
                sounds.add(new Sound(
                        id,
                        o.optString("name", id),
                        o.optString("group", "默认"),
                        o.optString("url", ""),
                        false));
            }
        } catch (Exception ignored) {
        }
    }

    private void loadLocal() {
        loadDir(uploadDir, "用户导入");
    }

    synchronized List<Sound> bundled() {
        List<Sound> out = new ArrayList<>();
        for (Sound s : sounds) if (!s.local) out.add(s);
        return out;
    }

    synchronized List<Sound> imported() {
        List<Sound> out = new ArrayList<>();
        for (Sound s : sounds) if (s.local) out.add(s);
        return out;
    }

    private void loadDir(File dir, String group) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (!f.getName().toLowerCase(Locale.US).endsWith(".wav")) continue;
            String id = f.getAbsolutePath();
            String name = f.getName().replaceFirst("(?i)\\.wav$", "");
            sounds.add(new Sound(id, name, group, "", true));
        }
    }

    static byte[] readFile(File f) throws Exception {
        return readAll(new FileInputStream(f));
    }

    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        in.close();
        return o.toByteArray();
    }
}
