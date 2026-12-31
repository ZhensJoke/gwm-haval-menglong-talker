package com.zhensjoke.talker;

import android.os.Environment;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 本地歌曲库。导入的 MP3 / WAV 放在 /sdcard/talker/music，
 * 解码后的 WAV 缓存在 music_cache，播放切片写到 music_play。
 */
final class MusicStore {
    static final int MAX_IMPORT_BYTES = 30 * 1024 * 1024;
    static final long MAX_PLAY_WAV_BYTES = 96L * 1024 * 1024;
    static final long CACHE_LIMIT_BYTES = 600L * 1024 * 1024;

    static final class Track {
        final File file;
        final String name;
        final long bytes;
        final long durationMs;

        Track(File file, String name, long bytes, long durationMs) {
            this.file = file;
            this.name = name;
            this.bytes = bytes;
            this.durationMs = durationMs;
        }

        String path() {
            return file.getAbsolutePath();
        }
    }

    private final File musicDir;
    private final File cacheDir;
    private final File playDir;

    MusicStore() {
        File sd = Environment.getExternalStorageDirectory();
        if (sd == null) sd = new File("/storage/emulated/0");
        File talker = new File(sd, "talker");
        musicDir = new File(talker, "music");
        cacheDir = new File(talker, "music_cache");
        playDir = new File(talker, "music_play");
        ensureDirs();
    }

    boolean ensureDirs() {
        boolean ok = true;
        if (!musicDir.exists() && !musicDir.mkdirs()) ok = false;
        if (!cacheDir.exists() && !cacheDir.mkdirs()) ok = false;
        if (!playDir.exists() && !playDir.mkdirs()) ok = false;
        return ok;
    }

    File musicDir() {
        return musicDir;
    }

    File playFile() {
        return new File(playDir, "now.wav");
    }

    synchronized List<Track> list() {
        ensureDirs();
        List<Track> out = new ArrayList<>();
        File[] files = musicDir.listFiles();
        if (files == null) return out;
        Arrays.sort(files, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });
        for (File f : files) {
            if (!f.isFile() || f.length() < 1024) continue;
            String n = f.getName().toLowerCase(Locale.US);
            if (!n.endsWith(".mp3") && !n.endsWith(".wav")) continue;
            String name = f.getName().replaceFirst("(?i)\\.(mp3|wav)$", "");
            out.add(new Track(f, name, f.length(), durationOf(f)));
        }
        return out;
    }

    Track find(String path) {
        if (path == null || path.isEmpty()) return null;
        File f = new File(path);
        if (!f.isFile()) return null;
        try {
            if (!f.getCanonicalPath().startsWith(musicDir.getCanonicalPath())) return null;
        } catch (Exception e) {
            return null;
        }
        String name = f.getName().replaceFirst("(?i)\\.(mp3|wav)$", "");
        return new Track(f, name, f.length(), durationOf(f));
    }

    int indexOf(String path) {
        List<Track> tracks = list();
        for (int i = 0; i < tracks.size(); i++) {
            if (tracks.get(i).path().equals(path)) return i;
        }
        return -1;
    }

    File importBytes(byte[] data, String displayName) throws Exception {
        if (data == null || data.length < 16) throw new Exception("文件为空");
        if (data.length > MAX_IMPORT_BYTES) throw new Exception("单个文件最大 30MB");
        return importStream(new ByteArrayInputStream(data), displayName);
    }

    long probeDuration(File f) {
        return durationOf(f);
    }

    File importStream(InputStream in, String displayName) throws Exception {
        ensureDirs();
        if (in == null) throw new Exception("读不到文件");
        String raw = displayName == null || displayName.trim().isEmpty() ? "song" : displayName.trim();
        String safe = raw.replaceAll("[\\\\/:*?\"<>|]", "_");
        File dest = uniqueFile(safe.matches("(?i).*\\.(mp3|wav)$") ? safe : safe + ".bin");
        FileOutputStream fos = new FileOutputStream(dest);
        byte[] buf = new byte[65536];
        long total = 0;
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_IMPORT_BYTES) throw new Exception("单个文件最大 30MB");
                fos.write(buf, 0, n);
            }
        } finally {
            try { fos.close(); } catch (Exception ignored) {}
            try { in.close(); } catch (Exception ignored) {}
        }
        if (dest.length() < 1024) {
            dest.delete();
            throw new Exception("文件太小");
        }
        return normalizeImported(dest, safe);
    }

    private File normalizeImported(File dest, String safe) throws Exception {
        byte[] head = new byte[16];
        FileInputStream in = new FileInputStream(dest);
        int n;
        try {
            n = in.read(head);
        } finally {
            in.close();
        }
        boolean wav = n >= 12 && head[0] == 'R' && head[1] == 'I' && head[2] == 'F' && head[3] == 'F'
                && head[8] == 'W' && head[9] == 'A' && head[10] == 'V' && head[11] == 'E';
        boolean mp3 = Mp3.looksLikeMp3(safe, head);
        if (!wav && !mp3) {
            dest.delete();
            throw new Exception("请选择 MP3 或 WAV");
        }
        String lower = dest.getName().toLowerCase(Locale.US);
        if (wav && !lower.endsWith(".wav")) {
            File renamed = uniqueFile(safe.replaceFirst("(?i)\\.[^.]+$", "") + ".wav");
            if (!dest.renameTo(renamed)) throw new Exception("无法保存 WAV");
            return renamed;
        }
        if (mp3 && !lower.endsWith(".mp3")) {
            File renamed = uniqueFile(safe.replaceFirst("(?i)\\.[^.]+$", "") + ".mp3");
            if (!dest.renameTo(renamed)) throw new Exception("无法保存 MP3");
            return renamed;
        }
        return dest;
    }

    synchronized File prepareWav(Track track) throws Exception {
        if (track == null || track.file == null || !track.file.isFile()) throw new Exception("歌曲不存在");
        String lower = track.file.getName().toLowerCase(Locale.US);
        if (lower.endsWith(".wav")) {
            try {
                Wav.Info info = Wav.readInfo(track.file);
                if (info.playablePcm()) {
                    checkPlaySize(track.file.length(), info.durationMs());
                    return track.file;
                }
            } catch (Exception ignored) {
            }
        }
        File cached = cacheFile(track.file);
        if (cached.isFile() && cached.length() > 1024 && cached.lastModified() >= track.file.lastModified()) {
            try {
                Wav.Info info = Wav.readInfo(cached);
                checkPlaySize(cached.length(), info.durationMs());
                return cached;
            } catch (Exception e) {
                cached.delete();
            }
        }
        Mp3.decodeToFile(track.file, cached);
        Wav.Info info = Wav.readInfo(cached);
        checkPlaySize(cached.length(), info.durationMs());
        trimCache(cached);
        return cached;
    }

    synchronized boolean delete(Track track) {
        if (track == null || track.file == null) return false;
        File cached = cacheFile(track.file);
        boolean ok = track.file.delete();
        if (cached.exists()) cached.delete();
        return ok;
    }

    private void checkPlaySize(long wavBytes, long durationMs) throws Exception {
        if (wavBytes > MAX_PLAY_WAV_BYTES) {
            throw new Exception("解码后超过 96MB，这首歌太长，请换更短的文件");
        }
        if (durationMs > 12L * 60L * 1000L) {
            throw new Exception("歌曲超过 12 分钟，请换更短的文件");
        }
    }

    private File cacheFile(File src) {
        String key = src.getName() + "_" + src.length() + "_" + src.lastModified();
        String safe = key.replaceAll("[^A-Za-z0-9._-]", "_");
        if (safe.length() > 80) safe = "m_" + Integer.toHexString(key.hashCode());
        return new File(cacheDir, safe + ".wav");
    }

    private File uniqueFile(String name) {
        File dest = new File(musicDir, name);
        if (!dest.exists()) return dest;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 2; i < 1000; i++) {
            dest = new File(musicDir, base + "_" + i + ext);
            if (!dest.exists()) return dest;
        }
        return new File(musicDir, base + "_" + System.currentTimeMillis() + ext);
    }

    private long durationOf(File f) {
        String n = f.getName().toLowerCase(Locale.US);
        if (n.endsWith(".wav")) {
            long d = Wav.durationMs(f);
            if (d > 0) return d;
        }
        long probed = Mp3.probeDurationMs(f);
        if (probed > 0) return probed;
        if (n.endsWith(".mp3")) return Math.round(f.length() * 8.0 / 128.0);
        return 0L;
    }

    private void trimCache(File keep) {
        File[] files = cacheDir.listFiles();
        if (files == null) return;
        long total = 0;
        for (File f : files) if (f.isFile()) total += f.length();
        if (total <= CACHE_LIMIT_BYTES) return;
        Arrays.sort(files, new Comparator<File>() {
            @Override public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });
        for (File f : files) {
            if (total <= CACHE_LIMIT_BYTES) break;
            if (keep != null && f.getAbsolutePath().equals(keep.getAbsolutePath())) continue;
            if (!f.getName().endsWith(".wav")) continue;
            long len = f.length();
            if (f.delete()) total -= len;
        }
    }

    static void copyFile(File src, File dest) throws Exception {
        FileInputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dest);
        byte[] buf = new byte[65536];
        try {
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            try { in.close(); } catch (Exception ignored) {}
            try { out.close(); } catch (Exception ignored) {}
        }
    }
}
