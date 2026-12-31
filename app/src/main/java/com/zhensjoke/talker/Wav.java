package com.zhensjoke.talker;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.util.Locale;

public final class Wav {
    public static final int RATE = 48000;

    public static boolean isWav(byte[] b) {
        return b != null && b.length >= 44
                && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'A' && b[10] == 'V' && b[11] == 'E';
    }

    public static byte[] header(int pcmBytes, int rate, int ch, int bits) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(44);
        ascii(o, "RIFF");
        le32(o, pcmBytes + 36);
        ascii(o, "WAVE");
        ascii(o, "fmt ");
        le32(o, 16);
        le16(o, 1);
        le16(o, ch);
        le32(o, rate);
        le32(o, rate * ch * bits / 8);
        le16(o, ch * bits / 8);
        le16(o, bits);
        ascii(o, "data");
        le32(o, pcmBytes);
        return o.toByteArray();
    }

    public static byte[] pcmToWav(byte[] pcm, int rate, int ch, int bits) {
        ByteArrayOutputStream o = new ByteArrayOutputStream(pcm.length + 44);
        ascii(o, "RIFF");
        le32(o, pcm.length + 36);
        ascii(o, "WAVE");
        ascii(o, "fmt ");
        le32(o, 16);
        le16(o, 1);
        le16(o, ch);
        le32(o, rate);
        le32(o, rate * ch * bits / 8);
        le16(o, ch * bits / 8);
        le16(o, bits);
        ascii(o, "data");
        le32(o, pcm.length);
        o.write(pcm, 0, pcm.length);
        return o.toByteArray();
    }

    public static String describe(byte[] wav) {
        if (!isWav(wav)) return "非 WAV";
        int rate = le(wav, 24);
        int ch = le16v(wav, 22);
        int bits = le16v(wav, 34);
        double sec = (wav.length - 44) / (double) Math.max(1, rate * ch * bits / 8);
        return String.format(Locale.US, "%dHz / %dch / %dbit / %.1fs / %dB", rate, ch, bits, sec, wav.length);
    }

    public static final class Info {
        public int dataOff;
        public int dataLen;
        public int rate;
        public int ch;
        public int bits;

        public long durationMs() {
            if (rate < 1 || ch < 1 || bits < 1 || dataLen < 2) return 0L;
            return Math.round(dataLen / (double) (rate * ch * bits / 8) * 1000.0);
        }

        public boolean playablePcm() {
            return bits == 16 && ch >= 1 && ch <= 2 && rate >= 8000 && rate <= 192000 && dataLen >= 1024;
        }
    }

    public static Info readInfo(File file) throws Exception {
        if (file == null || !file.isFile() || file.length() < 44) throw new Exception("不是有效 WAV");
        RandomAccessFile raf = new RandomAccessFile(file, "r");
        try {
            byte[] riff = new byte[12];
            raf.readFully(riff);
            if (riff[0] != 'R' || riff[1] != 'I' || riff[2] != 'F' || riff[3] != 'F'
                    || riff[8] != 'W' || riff[9] != 'A' || riff[10] != 'V' || riff[11] != 'E') {
                throw new Exception("不是有效 WAV");
            }
            Info info = new Info();
            long pos = 12;
            long len = raf.length();
            while (pos + 8 <= len) {
                raf.seek(pos);
                byte[] chunk = new byte[8];
                raf.readFully(chunk);
                String id = new String(chunk, 0, 4, Charset.forName("US-ASCII"));
                int size = le(chunk, 4);
                if (size < 0) break;
                if ("fmt ".equals(id) && size >= 16) {
                    byte[] fmt = new byte[16];
                    raf.readFully(fmt);
                    int format = le16v(fmt, 0);
                    info.ch = le16v(fmt, 2);
                    info.rate = le(fmt, 4);
                    info.bits = le16v(fmt, 14);
                    if (format != 1) throw new Exception("只支持 PCM WAV");
                } else if ("data".equals(id)) {
                    info.dataOff = (int) (pos + 8);
                    info.dataLen = (int) Math.min(size, len - (pos + 8));
                    break;
                }
                pos += 8L + size + (size & 1);
            }
            if (!info.playablePcm() || info.dataOff < 44) throw new Exception("WAV 格式无法直接播放");
            return info;
        } finally {
            raf.close();
        }
    }

    public static long durationMs(File file) {
        try {
            return readInfo(file).durationMs();
        } catch (Exception e) {
            return 0L;
        }
    }

    public static String describe(File file) {
        try {
            Info info = readInfo(file);
            return String.format(Locale.US, "%dHz / %dch / %dbit / %.1fs / %dB",
                    info.rate, info.ch, info.bits, info.durationMs() / 1000.0, file.length());
        } catch (Exception e) {
            return "非 WAV";
        }
    }

    public static String clock(long ms) {
        if (ms < 0) ms = 0;
        long sec = ms / 1000L;
        return String.format(Locale.CHINA, "%d:%02d", sec / 60L, sec % 60L);
    }

    /**
     * 从 offsetMs 截到文件末尾，前 20ms 淡入。talkVol &lt;= 0 时缩放音量；&gt; 0 时按喊话增强。
     */
    public static void writePlayFile(File src, File dest, int offsetMs, int talkVol) throws Exception {
        Info info = readInfo(src);
        int frameBytes = info.ch * 2;
        long start = 0L;
        if (offsetMs > 0) {
            start = ((long) offsetMs) * info.rate / 1000L * frameBytes;
            start -= start % frameBytes;
        }
        if (start >= info.dataLen - frameBytes) throw new Exception("续播位置超出末尾");
        int outLen = (int) (info.dataLen - start);
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(dest.getAbsolutePath() + ".part");
        FileInputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            skipFully(in, info.dataOff + start);
            byte[] pcm = new byte[outLen];
            int got = 0;
            while (got < outLen) {
                int n = in.read(pcm, got, outLen - got);
                if (n < 0) break;
                got += n;
            }
            if (got < frameBytes) throw new Exception("截取后的音频过短");
            if (got < outLen) {
                byte[] slim = new byte[got - (got % frameBytes)];
                System.arraycopy(pcm, 0, slim, 0, slim.length);
                pcm = slim;
                outLen = pcm.length;
            }
            fadeIn(pcm, info.rate, info.ch, 20);
            if (talkVol > 0) pcm = loud(pcm, talkVol);
            else if (talkVol < 0) pcm = scale(pcm, (talkVol + 100.0) / 100.0);
            out.write(header(pcm.length, info.rate, info.ch, 16));
            out.write(pcm);
        } finally {
            try { in.close(); } catch (Exception ignored) {}
            try { out.close(); } catch (Exception ignored) {}
        }
        if (dest.exists() && !dest.delete()) {
            tmp.delete();
            throw new Exception("无法写入播放文件");
        }
        if (!tmp.renameTo(dest)) {
            tmp.delete();
            throw new Exception("无法保存播放文件");
        }
    }

    public static long durationMs(byte[] wav) {
        if (!isWav(wav)) return 0L;
        int data = findDataSize(wav);
        int rate = le(wav, 24);
        int ch = le16v(wav, 22);
        int bits = le16v(wav, 34);
        if (rate < 1 || ch < 1 || bits < 1 || data < 2) return 0L;
        return Math.round(data / (double) (rate * ch * bits / 8) * 1000.0);
    }

    public static byte[] scale(byte[] pcm, double gain) {
        if (pcm == null || pcm.length < 2 || gain >= 1.0) return pcm;
        if (gain <= 0.0) return new byte[pcm.length];
        byte[] out = new byte[pcm.length];
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            int s = (short) ((pcm[i] & 0xFF) | ((pcm[i + 1] & 0xFF) << 8));
            int v = (int) Math.round(s * gain);
            if (v > 32767) v = 32767;
            if (v < -32768) v = -32768;
            out[i] = (byte) (v & 0xFF);
            out[i + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return out;
    }

    public static byte[] loud(byte[] pcm, int level) {
        if (level <= 0 || pcm == null || pcm.length < 4) return pcm;
        int samples = pcm.length / 2;
        int frames = (samples + 479) / 480;
        double targetBoost = Math.pow(10.67, level / 100.0);
        double[] gain = new double[frames];
        for (int f = 0; f < frames; f++) {
            int from = f * 480;
            int to = Math.min(samples, from + 480);
            long sum = 0;
            for (int i = from; i < to; i++) {
                long s = (short) ((pcm[i * 2] & 0xFF) | ((pcm[i * 2 + 1] & 0xFF) << 8));
                sum += s * s;
            }
            double rms = Math.sqrt(sum / (double) Math.max(1, to - from));
            gain[f] = rms < 60.0 ? 1.0 : Math.min(80.0, Math.max(1.0, targetBoost * 1500.0 / rms));
        }
        double[] smooth = new double[frames];
        double cur = gain[0];
        for (int f = 0; f < frames; f++) {
            cur += (gain[f] - cur) * (gain[f] > cur ? 0.35 : 0.06);
            smooth[f] = cur;
        }
        byte[] out = new byte[pcm.length];
        for (int f = 0; f < frames; f++) {
            int from = f * 480;
            int to = Math.min(samples, from + 480);
            double g0 = smooth[f];
            double g1 = smooth[Math.min(frames - 1, f + 1)];
            for (int i = from; i < to; i++) {
                double g = g0 + (g1 - g0) * ((i - from) / 480.0);
                double s = ((short) ((pcm[i * 2] & 0xFF) | ((pcm[i * 2 + 1] & 0xFF) << 8))) * g;
                double a = Math.abs(s);
                if (a > 20000.0) {
                    double limited = (1.0 - Math.exp(-(a - 20000.0) / 12767.0)) * 12767.0 + 20000.0;
                    s = s >= 0 ? limited : -limited;
                }
                int v = (int) Math.max(-32767.0, Math.min(32767.0, s));
                out[i * 2] = (byte) (v & 0xFF);
                out[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
            }
        }
        return out;
    }

    public static byte[] voiceBright(byte[] pcm) {
        if (pcm == null || pcm.length < 4) return pcm;
        Biquad peak = biquadPeak(48000, 2500.0, 5.0, 1.0);
        Biquad shelf = biquadShelf(48000, 5000.0, 3.0, 0.71, false);
        byte[] out = new byte[pcm.length];
        int n = pcm.length / 2;
        for (int i = 0; i < n; i++) {
            double x = ((short) ((pcm[i * 2] & 0xFF) | ((pcm[i * 2 + 1] & 0xFF) << 8))) / 32768.0;
            double y = shelf.process(peak.process(x));
            double a = Math.abs(y) * 32768.0;
            if (a > 20000.0) {
                double limited = (1.0 - Math.exp(-(a - 20000.0) / 12767.0)) * 12767.0 + 20000.0;
                y = y >= 0 ? limited / 32768.0 : -limited / 32768.0;
            }
            int v = (int) Math.max(-32767.0, Math.min(32767.0, y * 32768.0));
            out[i * 2] = (byte) (v & 0xFF);
            out[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return out;
    }

    public static byte[] to48kMono(byte[] wav, int maxSeconds) {
        if (!isWav(wav) || wav.length < 46) return null;
        int fmt = -1;
        int dataOff = -1;
        int dataLen = 0;
        for (int p = 12; p + 8 <= wav.length; ) {
            String id = new String(wav, p, 4, Charset.forName("US-ASCII"));
            int size = le(wav, p + 4);
            if ("fmt ".equals(id)) fmt = p + 8;
            else if ("data".equals(id)) {
                dataOff = p + 8;
                dataLen = Math.min(size, wav.length - dataOff);
                break;
            }
            p += size + 8 + (size & 1);
        }
        if (fmt < 0 || dataOff < 0 || fmt + 16 > wav.length) return null;
        int ch = le16v(wav, fmt + 2);
        int rate = le(wav, fmt + 4);
        int bits = le16v(wav, fmt + 14);
        if (bits != 16 || ch < 1 || ch > 2 || rate < 8000 || rate > 192000) return null;
        int frames = dataLen / (ch * 2);
        if (frames < 1) return null;
        int outFrames = (int) Math.min((long) maxSeconds * 48000L, (long) frames * 48000L / rate);
        if (outFrames < 1) outFrames = 1;
        byte[] pcm = new byte[outFrames * 2];
        for (int i = 0; i < outFrames; i++) {
            double src = i * (double) rate / 48000.0;
            int a = Math.min(frames - 1, (int) src);
            int b = Math.min(frames - 1, a + 1);
            int sa = sample(wav, dataOff, a, ch);
            int sb = sample(wav, dataOff, b, ch);
            int v = (int) Math.round(sa + (sb - sa) * (src - a));
            if (v > 32767) v = 32767;
            if (v < -32768) v = -32768;
            pcm[i * 2] = (byte) (v & 0xFF);
            pcm[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return pcmToWav(pcm, 48000, 1, 16);
    }

    public static byte[] normalize(byte[] wav) {
        byte[] mono = to48kMono(wav, 120);
        return mono == null ? wav : mono;
    }

    public static byte[] applyTalkVol(byte[] wav, int talkVol) {
        byte[] mono = normalize(wav);
        if (mono == null || !isWav(mono) || talkVol == 0) return mono == null ? wav : mono;
        int off = dataOffset(mono);
        int len = findDataSize(mono);
        if (off < 0 || len < 2 || off + len > mono.length) return mono;
        byte[] pcm = new byte[len];
        System.arraycopy(mono, off, pcm, 0, len);
        if (talkVol > 0) pcm = loud(pcm, talkVol);
        else pcm = scale(pcm, (talkVol + 100.0) / 100.0);
        return pcmToWav(pcm, 48000, 1, 16);
    }

    private static void skipFully(FileInputStream in, long n) throws Exception {
        long left = n;
        while (left > 0) {
            long skipped = in.skip(left);
            if (skipped <= 0) {
                if (in.read() < 0) throw new Exception("WAV 数据不完整");
                skipped = 1;
            }
            left -= skipped;
        }
    }

    private static void fadeIn(byte[] pcm, int rate, int ch, int fadeMs) {
        if (pcm == null || pcm.length < 4 || rate < 1 || ch < 1) return;
        int fadeBytes = (rate * fadeMs / 1000) * ch * 2;
        if (fadeBytes > pcm.length / 2) fadeBytes = pcm.length / 2;
        fadeBytes -= fadeBytes % 2;
        if (fadeBytes < 2) return;
        for (int i = 0; i < fadeBytes; i += 2) {
            int s = (short) ((pcm[i] & 0xFF) | ((pcm[i + 1] & 0xFF) << 8));
            int v = (int) ((long) s * i / fadeBytes);
            pcm[i] = (byte) (v & 0xFF);
            pcm[i + 1] = (byte) ((v >> 8) & 0xFF);
        }
    }

    public static int dataOffset(byte[] wav) {
        if (wav == null) return -1;
        for (int p = 12; p + 8 <= wav.length; ) {
            String id = new String(wav, p, 4, Charset.forName("US-ASCII"));
            int size = le(wav, p + 4);
            if ("data".equals(id)) return p + 8;
            if (size < 0) return -1;
            p += size + 8 + (size & 1);
        }
        return -1;
    }

    public static byte[] dataPcm(byte[] wav) {
        int off = dataOffset(wav);
        int len = findDataSize(wav);
        if (off < 0 || len < 2 || off + len > wav.length) return null;
        byte[] pcm = new byte[len];
        System.arraycopy(wav, off, pcm, 0, len);
        return pcm;
    }

    private static int sample(byte[] wav, int dataOff, int frame, int ch) {
        int off = dataOff + frame * ch * 2;
        int l = (short) ((wav[off] & 0xFF) | ((wav[off + 1] & 0xFF) << 8));
        if (ch == 1) return l;
        int r = (short) ((wav[off + 2] & 0xFF) | ((wav[off + 3] & 0xFF) << 8));
        return (l + r) / 2;
    }

    private static int findDataSize(byte[] wav) {
        for (int p = 12; p + 8 <= wav.length; ) {
            String id = new String(wav, p, 4, Charset.forName("US-ASCII"));
            int size = le(wav, p + 4);
            if ("data".equals(id)) return Math.min(size, wav.length - (p + 8));
            p += size + 8 + (size & 1);
        }
        return Math.max(0, wav.length - 44);
    }

    private static void ascii(ByteArrayOutputStream o, String s) {
        byte[] b = s.getBytes(Charset.forName("US-ASCII"));
        o.write(b, 0, b.length);
    }

    private static void le16(ByteArrayOutputStream o, int v) {
        o.write(v & 0xFF);
        o.write((v >> 8) & 0xFF);
    }

    private static void le32(ByteArrayOutputStream o, int v) {
        o.write(v & 0xFF);
        o.write((v >> 8) & 0xFF);
        o.write((v >> 16) & 0xFF);
        o.write((v >> 24) & 0xFF);
    }

    private static int le(byte[] b, int i) {
        return (b[i] & 0xFF) | ((b[i + 1] & 0xFF) << 8) | ((b[i + 2] & 0xFF) << 16) | ((b[i + 3] & 0xFF) << 24);
    }

    private static int le16v(byte[] b, int i) {
        return (b[i] & 0xFF) | ((b[i + 1] & 0xFF) << 8);
    }

    private static final class Biquad {
        double b0, b1, b2, a1, a2, x1, x2, y1, y2;

        double process(double x) {
            double y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1;
            x1 = x;
            y2 = y1;
            y1 = y;
            return y;
        }
    }

    private static Biquad biquadPeak(int rate, double freq, double gainDb, double q) {
        Biquad f = new Biquad();
        double A = Math.pow(10.0, gainDb / 40.0);
        double w = 2.0 * Math.PI * freq / rate;
        double cos = Math.cos(w);
        double alpha = Math.sin(w) / (2.0 * q);
        f.b0 = 1.0 + alpha * A;
        f.b1 = -2.0 * cos;
        f.b2 = 1.0 - alpha * A;
        double a0 = 1.0 + alpha / A;
        f.b0 /= a0;
        f.b1 /= a0;
        f.b2 /= a0;
        f.a1 = (-2.0 * cos) / a0;
        f.a2 = (1.0 - alpha / A) / a0;
        return f;
    }

    private static Biquad biquadShelf(int rate, double freq, double gainDb, double q, boolean low) {
        Biquad f = new Biquad();
        double A = Math.pow(10.0, gainDb / 40.0);
        double w = 2.0 * Math.PI * freq / rate;
        double cos = Math.cos(w);
        double alpha = Math.sin(w) / (2.0 * q);
        double twoSqrtAAlpha = 2.0 * Math.sqrt(A) * alpha;
        if (low) {
            f.b0 = A * ((A + 1) - (A - 1) * cos + twoSqrtAAlpha);
            f.b1 = 2 * A * ((A - 1) - (A + 1) * cos);
            f.b2 = A * ((A + 1) - (A - 1) * cos - twoSqrtAAlpha);
            double a0 = (A + 1) + (A - 1) * cos + twoSqrtAAlpha;
            f.a1 = -2 * ((A - 1) + (A + 1) * cos);
            f.a2 = (A + 1) + (A - 1) * cos - twoSqrtAAlpha;
            f.b0 /= a0; f.b1 /= a0; f.b2 /= a0; f.a1 /= a0; f.a2 /= a0;
        } else {
            f.b0 = A * ((A + 1) + (A - 1) * cos + twoSqrtAAlpha);
            f.b1 = -2 * A * ((A - 1) + (A + 1) * cos);
            f.b2 = A * ((A + 1) + (A - 1) * cos - twoSqrtAAlpha);
            double a0 = (A + 1) - (A - 1) * cos + twoSqrtAAlpha;
            f.a1 = 2 * ((A - 1) - (A + 1) * cos);
            f.a2 = (A + 1) - (A - 1) * cos - twoSqrtAAlpha;
            f.b0 /= a0; f.b1 /= a0; f.b2 /= a0; f.a1 /= a0; f.a2 /= a0;
        }
        return f;
    }
}
