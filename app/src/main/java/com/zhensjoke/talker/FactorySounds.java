package com.zhensjoke.talker;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 原厂提示音在 QNX 音频模块里，不在安卓音效库目录。
 * 锁车 / 插枪：/etc/nobo_audio/sound/chargeShut/
 * 开机：/usr/animation/voice/Boot.wav
 */
final class FactorySounds {
    static final class Item {
        final String id;
        String name;
        final String path;
        final String bakPath;
        boolean exists;
        boolean replaced;
        boolean pulled;
        int size;
        String localPath = "";
        String detail = "尚未读取";

        Item(String id, String name, String path, String bakPath) {
            this.id = id;
            this.name = name;
            this.path = path;
            this.bakPath = bakPath;
        }
    }

    static final Item[] DEFS = {
            new Item("lock", "锁车音效",
                    "/etc/nobo_audio/sound/chargeShut/Shut_mono.wav",
                    "/usr/nfs_share/common/b26bak/chargeShut_Shut_mono.wav.bak"),
            new Item("charge", "插枪音效",
                    "/etc/nobo_audio/sound/chargeShut/Charge_mono.wav",
                    "/usr/nfs_share/common/b26bak/chargeShut_Charge_mono.wav.bak"),
            new Item("boot", "开机音效",
                    "/usr/animation/voice/Boot.wav",
                    "/usr/nfs_share/common/b26bak/Boot.wav.orig")
    };

    static List<Item> empty() {
        List<Item> list = new ArrayList<>();
        for (Item d : DEFS) {
            Item i = new Item(d.id, d.name, d.path, d.bakPath);
            i.detail = "尚未读取";
            list.add(i);
        }
        return list;
    }

    static String scanCommand() {
        StringBuilder sb = new StringBuilder();
        sb.append("echo LIST_SOUND; ls -lR /etc/nobo_audio/sound 2>/dev/null; ");
        sb.append("echo LIST_BOOT; ls -l /usr/animation/voice 2>/dev/null; ");
        for (Item d : DEFS) {
            sb.append("echo FAC_").append(d.id).append("_NOW; ");
            sb.append("ls -l ").append(d.path).append(" 2>/dev/null; ");
            sb.append("cksum ").append(d.path).append(" 2>/dev/null; ");
            sb.append("echo FAC_").append(d.id).append("_BAK; ");
            sb.append("cksum ").append(d.bakPath).append(" 2>/dev/null; ");
        }
        sb.append("echo FAC_DONE");
        return sb.toString();
    }

    static List<Item> parse(String raw) {
        Map<String, Item> map = new LinkedHashMap<>();
        for (Item d : empty()) map.put(d.path, d);
        if (raw != null) {
            String dir = "";
            String[] lines = raw.split("\\r?\\n");
            String mark = "";
            for (String line : lines) {
                String t = line.trim();
                if (t.startsWith("FAC_") || t.startsWith("LIST_")) {
                    mark = t;
                    if ("LIST_BOOT".equals(t)) dir = "/usr/animation/voice";
                    if ("LIST_SOUND".equals(t)) dir = "/etc/nobo_audio/sound";
                    continue;
                }
                if (t.endsWith(":") && t.startsWith("/")) {
                    dir = t.substring(0, t.length() - 1);
                    continue;
                }
                if (mark.startsWith("LIST_") || (!dir.isEmpty() && t.toLowerCase(Locale.US).contains(".wav"))) {
                    String wavPath = wavPathFromLs(dir, t);
                    if (wavPath != null && allowed(wavPath) && !map.containsKey(wavPath)) {
                        String id = "f" + map.size();
                        Item extra = new Item(id, displayOf(wavPath), wavPath, "");
                        extra.exists = true;
                        extra.detail = "目录中发现";
                        extra.size = sizeFromLs(t);
                        map.put(wavPath, extra);
                    } else if (wavPath != null && map.containsKey(wavPath)) {
                        Item known = map.get(wavPath);
                        known.exists = true;
                        if (known.size <= 0) known.size = sizeFromLs(t);
                    }
                }
                for (Item item : map.values()) {
                    if (mark.equals("FAC_" + item.id + "_NOW")) {
                        if (t.contains(item.path) || t.toLowerCase(Locale.US).endsWith(".wav")) {
                            item.exists = true;
                            item.detail = "已读到当前文件";
                            int sz = sizeFromLs(t);
                            if (sz > 0) item.size = sz;
                        }
                        String sum = cksumOf(t);
                        if (sum != null) {
                            item.exists = true;
                            item.detail = "校验 " + sum;
                        }
                    } else if (mark.equals("FAC_" + item.id + "_BAK")) {
                        String bak = cksumOf(t);
                        if (bak != null && item.detail.startsWith("校验 ")) {
                            String now = item.detail.substring(3).trim();
                            item.replaced = !bak.equals(now);
                        }
                    }
                }
            }
        }
        List<Item> list = new ArrayList<>(map.values());
        for (Item item : list) {
            if (!item.exists) item.detail = "模块里没有这个文件";
            else if (item.replaced) item.detail = "当前文件与出厂备份不一致，可能已被替换 · " + item.detail;
            else if ("已读到当前文件".equals(item.detail) || item.detail.startsWith("校验 ") || "目录中发现".equals(item.detail)) {
                item.detail = "原厂当前文件 · " + item.detail + (item.size > 0 ? " · " + item.size + " 字节" : "");
            }
        }
        return list;
    }

    static Item find(List<Item> items, String id) {
        if (items == null) return null;
        for (Item i : items) if (i.id.equals(id)) return i;
        return null;
    }

    static boolean allowed(String path) {
        return path != null && (path.startsWith("/etc/nobo_audio/sound/")
                || path.startsWith("/usr/animation/voice/"));
    }

    static File localFile(File dir, Item item) {
        return new File(dir, FactoryCodec.safeName(item.path));
    }

    private static String wavPathFromLs(String dir, String line) {
        String t = line.trim();
        if (!t.toLowerCase(Locale.US).contains(".wav")) return null;
        String[] p = t.split("\\s+");
        String name = p[p.length - 1];
        if (!name.toLowerCase(Locale.US).endsWith(".wav")) return null;
        if (name.startsWith("/")) return name;
        if (dir == null || dir.isEmpty()) return null;
        return dir.endsWith("/") ? dir + name : dir + "/" + name;
    }

    private static int sizeFromLs(String line) {
        String[] p = line.trim().split("\\s+");
        for (int i = 0; i < p.length; i++) {
            if (p[i].matches("\\d+") && i > 0 && i + 1 < p.length) {
                try {
                    int n = Integer.parseInt(p[i]);
                    if (n > 44 && n < 20 * 1024 * 1024) return n;
                } catch (Exception ignored) {
                }
            }
        }
        return 0;
    }

    private static String displayOf(String path) {
        if (path.endsWith("Shut_mono.wav")) return "锁车音效";
        if (path.endsWith("Charge_mono.wav")) return "插枪音效";
        if (path.endsWith("Boot.wav")) return "开机音效";
        return FactoryCodec.safeName(path).replaceFirst("(?i)\\.wav$", "");
    }

    private static String cksumOf(String line) {
        String[] p = line.trim().split("\\s+");
        if (p.length >= 2 && p[0].matches("\\d+") && p[1].matches("\\d+")) return p[0];
        return null;
    }
}
