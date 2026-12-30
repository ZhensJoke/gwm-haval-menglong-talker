package com.zhensjoke.talker;

import android.content.Context;
import android.os.Environment;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

final class EventSounds {
    static final int TOTAL = 15;
    static final int IN = 0;
    static final int OUT = 1;
    static final String[] NAMES = {
            "D 档", "N 档", "P 档", "R 档",
            "主驾车门开", "副驾车门开", "左后车门开", "右后车门开",
            "左转向", "右转向", "双闪", "尾门开", "拔电", "解锁", "锁车同步"
    };

    private final File file;
    private final File defaultFile;
    private final File backupFile;
    private final String[][] bind = new String[TOTAL][2];
    private final boolean[][] loop = new boolean[TOTAL][2];

    EventSounds(Context ctx) {
        File dir = ctx.getExternalFilesDir(null);
        if (dir == null) dir = ctx.getFilesDir();
        File sd = Environment.getExternalStorageDirectory();
        if (sd == null) sd = new File("/storage/emulated/0");
        File backupDir = new File(new File(sd, "talker"), "backup");
        if (!backupDir.exists()) backupDir.mkdirs();
        file = new File(dir, "eventsounds.json");
        defaultFile = new File(backupDir, "eventsounds.default.json");
        backupFile = new File(backupDir, "eventsounds.backup.json");
        migrateOldBackup(new File(dir, "eventsounds.default.json"), defaultFile);
        migrateOldBackup(new File(dir, "eventsounds.backup.json"), backupFile);
        clear();
        load();
        captureCurrentDefaults();
    }

    File backupFile() {
        return backupFile;
    }

    File defaultFile() {
        return defaultFile;
    }

    private static void migrateOldBackup(File oldFile, File newFile) {
        if (newFile.exists() || oldFile == null || !oldFile.exists()) return;
        copyFile(oldFile, newFile);
    }

    synchronized String get(int ev, int ch) {
        if (ev < 0 || ev >= TOTAL) return "";
        return bind[ev][ch] == null ? "" : bind[ev][ch];
    }

    synchronized boolean getLoop(int ev, int ch) {
        return loopable(ev) && ev >= 0 && ev < TOTAL && loop[ev][ch];
    }

    synchronized void set(int ev, int ch, String key) {
        if (ev < 0 || ev >= TOTAL) return;
        backupNow();
        bind[ev][ch] = key == null ? "" : key;
        save();
    }

    synchronized void setLoop(int ev, int ch, boolean on) {
        if (!loopable(ev) || ev < 0 || ev >= TOTAL) return;
        backupNow();
        loop[ev][ch] = on;
        save();
    }

    synchronized void replaceKey(String oldKey, String newKey) {
        if (oldKey == null || oldKey.isEmpty()) return;
        String next = newKey == null ? "" : newKey;
        boolean changed = false;
        for (int i = 0; i < TOTAL; i++) {
            for (int ch = 0; ch < 2; ch++) {
                if (oldKey.equals(bind[i][ch])) {
                    bind[i][ch] = next;
                    changed = true;
                }
            }
        }
        if (changed) save();
        rewriteKeys(backupFile, oldKey, next);
        rewriteKeys(defaultFile, oldKey, next);
    }

    private void rewriteKeys(File src, String oldKey, String newKey) {
        try {
            if (src == null || !src.exists()) return;
            JSONObject root = new JSONObject(new String(SoundCatalog.readFile(src), "UTF-8"));
            boolean changed = false;
            for (int i = 0; i < TOTAL; i++) {
                JSONObject o = root.optJSONObject(String.valueOf(i));
                if (o == null) continue;
                if (oldKey.equals(o.optString("in", ""))) {
                    if (newKey.isEmpty()) o.remove("in");
                    else o.put("in", newKey);
                    changed = true;
                }
                if (oldKey.equals(o.optString("out", ""))) {
                    if (newKey.isEmpty()) o.remove("out");
                    else o.put("out", newKey);
                    changed = true;
                }
            }
            if (!changed) return;
            FileOutputStream fos = new FileOutputStream(src);
            fos.write(root.toString().getBytes("UTF-8"));
            fos.close();
        } catch (Exception ignored) {
        }
    }

    synchronized int boundCount() {
        int n = 0;
        for (int i = 0; i < TOTAL; i++) {
            if (!get(i, IN).isEmpty() || !get(i, OUT).isEmpty()) n++;
        }
        return n;
    }

    synchronized boolean hasBackup() {
        return backupFile.exists() && backupFile.length() > 0;
    }

    synchronized boolean hasDefault() {
        return defaultFile.exists() && defaultFile.length() >= 0;
    }

    synchronized String backupNow() {
        save();
        return copyFile(file.exists() ? file : defaultFile, backupFile)
                ? "已备份当前事件音效设置"
                : "备份失败";
    }

    synchronized String restoreDefault() {
        captureCurrentDefaults();
        if (!defaultFile.exists()) return "还没有初始默认备份";
        backupNow();
        if (!copyFile(defaultFile, file)) return "还原初始设置失败";
        clear();
        load();
        return "已还原到初始默认设置";
    }

    synchronized String restoreBackup() {
        if (!hasBackup()) return "还没有可还原的备份";
        if (!copyFile(backupFile, file)) return "还原备份失败";
        clear();
        load();
        return "已还原到上次备份";
    }

    synchronized String defaultSummary() {
        captureCurrentDefaults();
        EventSounds snap = snapshotFrom(defaultFile);
        if (snap == null) return "初始默认：全部未绑定";
        int n = snap.boundCount();
        return n == 0 ? "初始默认：全部未绑定（保持原车提示，不额外播音效）"
                : "初始默认：已绑定 " + n + " 项";
    }

    /**
     * 首次运行时读取当前事件音效，保存为初始默认。
     * 本程序出厂默认与原版相同：15 项全部未绑定。
     * 若升级时已经有绑定，会把当前文件同时存成可还原备份。
     */
    private void captureCurrentDefaults() {
        if (defaultFile.exists()) return;
        if (file.exists() && file.length() > 0) {
            copyFile(file, defaultFile);
            if (!hasBackup()) copyFile(file, backupFile);
            return;
        }
        writeEmpty(defaultFile);
        if (!file.exists()) writeEmpty(file);
    }

    private EventSounds snapshotFrom(File src) {
        try {
            EventSounds tmp = new EventSounds(file, defaultFile, backupFile);
            tmp.clear();
            tmp.loadFrom(src);
            return tmp;
        } catch (Exception e) {
            return null;
        }
    }

    private EventSounds(File file, File defaultFile, File backupFile) {
        this.file = file;
        this.defaultFile = defaultFile;
        this.backupFile = backupFile;
    }

    private void loadFrom(File src) {
        try {
            if (src == null || !src.exists()) return;
            JSONObject root = new JSONObject(new String(SoundCatalog.readFile(src), "UTF-8"));
            for (int i = 0; i < TOTAL; i++) {
                JSONObject o = root.optJSONObject(String.valueOf(i));
                if (o == null) continue;
                bind[i][0] = o.optString("in", "");
                bind[i][1] = o.optString("out", "");
                loop[i][0] = o.optBoolean("lin", false);
                loop[i][1] = o.optBoolean("lout", false);
            }
        } catch (Exception ignored) {
        }
    }

    private static boolean copyFile(File from, File to) {
        try {
            if (from == null || !from.exists()) {
                writeEmpty(to);
                return to.exists();
            }
            byte[] data = SoundCatalog.readFile(from);
            FileOutputStream fos = new FileOutputStream(to);
            fos.write(data);
            fos.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void writeEmpty(File to) {
        try {
            FileOutputStream fos = new FileOutputStream(to);
            fos.write("{}".getBytes("UTF-8"));
            fos.close();
        } catch (Exception ignored) {
        }
    }

    static boolean loopable(int ev) {
        return ev == 3 || ev == 8 || ev == 9 || ev == 10;
    }

    static String displayName(String key) {
        if (key == null || key.isEmpty()) return "未绑定";
        String s = key;
        if (s.startsWith("file:")) s = s.substring(5);
        if (s.startsWith("lib:")) s = s.substring(4);
        if (s.startsWith("factory:")) s = "原厂" + s.substring(8);
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1);
        return s.replaceFirst("(?i)\\.wav$", "");
    }

    private void clear() {
        for (int i = 0; i < TOTAL; i++) {
            bind[i][0] = "";
            bind[i][1] = "";
            loop[i][0] = false;
            loop[i][1] = false;
        }
    }

    private void load() {
        try {
            loadFrom(file);
        } catch (Exception ignored) {
        }
    }

    private void save() {
        try {
            JSONObject root = new JSONObject();
            for (int i = 0; i < TOTAL; i++) {
                JSONObject o = new JSONObject();
                if (!bind[i][0].isEmpty()) o.put("in", bind[i][0]);
                if (!bind[i][1].isEmpty()) o.put("out", bind[i][1]);
                if (loopable(i) && loop[i][0]) o.put("lin", true);
                if (loopable(i) && loop[i][1]) o.put("lout", true);
                if (o.length() > 0) root.put(String.valueOf(i), o);
            }
            FileOutputStream fos = new FileOutputStream(file);
            fos.write(root.toString().getBytes("UTF-8"));
            fos.close();
        } catch (Exception ignored) {
        }
    }
}
