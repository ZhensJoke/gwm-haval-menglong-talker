package com.zhensjoke.talker;

import android.content.Context;

import java.io.InputStream;
import java.util.Arrays;

/**
 * 按猛龙锁车音的方式生成音频模块锁车音槽位：
 * 保留原厂 WAV 的附加块，只替换 data 区，文件固定 416152 字节。
 */
final class LockSlot {
    static final String TARGET = "/etc/nobo_audio/sound/chargeShut/Shut_mono.wav";
    static final String BACKUP = "/usr/nfs_share/common/b26bak/chargeShut_Shut_mono.wav.bak";
    static final int SLOT_BYTES = 416152;
    static final int SLOT_SAMPLES = 192000;

    static byte[] build(Context ctx, byte[] wav) throws Exception {
        byte[] template = loadTemplate(ctx);
        if (template.length != SLOT_BYTES) throw new Exception("锁车音模板大小异常：" + template.length);
        byte[] pcm = fitPcm(wav);
        int off = Wav.dataOffset(template);
        if (off < 8) throw new Exception("锁车音模板里找不到 data 块");
        int dataLen = Wav.dataPcm(template) == null ? 0 : Wav.dataPcm(template).length;
        if (dataLen < 2) throw new Exception("锁车音模板 data 区无效");
        byte[] out = Arrays.copyOf(template, template.length);
        Arrays.fill(out, off, off + dataLen, (byte) 0);
        int n = Math.min(pcm.length, dataLen);
        System.arraycopy(pcm, 0, out, off, n);
        return out;
    }

    static byte[] loadTemplate(Context ctx) throws Exception {
        InputStream in = ctx.getAssets().open("sounds/shut_template.wav");
        return SoundCatalog.readAll(in);
    }

    static byte[] fitPcm(byte[] wav) throws Exception {
        byte[] mono = Wav.normalize(wav);
        if (mono == null || !Wav.isWav(mono)) throw new Exception("锁车音需要有效 WAV");
        byte[] pcm = Wav.dataPcm(mono);
        if (pcm == null || pcm.length < 4) throw new Exception("锁车音没有 PCM 数据");
        int max = SLOT_SAMPLES * 2;
        if (pcm.length > max) pcm = Arrays.copyOf(pcm, max);
        fade(pcm, 384);
        return pcm;
    }

    static long posixCksum(byte[] data) {
        int[] table = cksumTable();
        int crc = 0;
        for (int i = 0; i < data.length; i++) {
            crc = crc << 8 ^ table[(crc >>> 24 ^ data[i] & 0xFF) & 0xFF];
        }
        for (long len = data.length; len != 0L; len >>>= 8) {
            crc = crc << 8 ^ table[(crc >>> 24 ^ (int) (0xFFL & len)) & 0xFF];
        }
        return ((long) (~crc)) & 0xFFFFFFFFL;
    }

    static Long parseCksum(String output) {
        if (output == null) return null;
        Long fallback = null;
        for (String line : output.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String[] p = t.split("\\s+");
            if (p.length < 2 || !p[0].matches("\\d+") || !p[1].matches("\\d+")) continue;
            try {
                long crc = Long.parseLong(p[0]);
                long size = Long.parseLong(p[1]);
                if (t.contains("Shut_mono") || size == SLOT_BYTES) return crc;
                if (fallback == null) fallback = crc;
            } catch (Exception ignored) {
            }
        }
        return fallback;
    }

    private static void fade(byte[] pcm, int samples) {
        int n = pcm.length / 2;
        int fade = Math.min(samples, n / 4);
        if (fade < 2) return;
        for (int i = 0; i < fade; i++) {
            double g = i / (double) fade;
            scaleSample(pcm, i, g);
            scaleSample(pcm, n - 1 - i, g);
        }
    }

    private static void scaleSample(byte[] pcm, int i, double g) {
        int s = (short) ((pcm[i * 2] & 0xFF) | ((pcm[i * 2 + 1] & 0xFF) << 8));
        int v = (int) Math.round(s * g);
        pcm[i * 2] = (byte) (v & 0xFF);
        pcm[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
    }

    private static int[] cksumTable() {
        int[] table = new int[256];
        for (int v = 0; v < 256; v++) {
            int c = v << 24;
            for (int i = 0; i < 8; i++) {
                c = (0x80000000 & c) == 0 ? c << 1 : c << 1 ^ 0x4C11DB7;
            }
            table[v] = c;
        }
        return table;
    }
}
