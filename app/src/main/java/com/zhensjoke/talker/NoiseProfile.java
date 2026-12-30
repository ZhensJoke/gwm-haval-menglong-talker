package com.zhensjoke.talker;

import android.content.Context;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

final class NoiseProfile {
    private static final int N = 1024;
    private static final int HOP = 512;
    private static final int BINS = 513;
    private static final double BIN_HZ = 46.875;
    private static final double[] ALPHA = {0.0, 1.0, 1.5, 2.2};
    private static final int MAGIC = 0x42323631;

    static File file(Context ctx) {
        return new File(ctx.getExternalFilesDir(null), "wind_noise.dat");
    }

    static boolean exists(Context ctx) {
        File f = file(ctx);
        return f.exists() && f.length() > 32;
    }

    static boolean capture(Context ctx, byte[] wav) {
        float[] pcm = pcmFromWav(wav);
        if (pcm == null || pcm.length < 3072) return false;
        double[] spec = new double[BINS];
        double[] hann = hann();
        double[] re = new double[N];
        double[] im = new double[N];
        int frames = 0;
        for (int off = 0; off + N <= pcm.length; off += HOP) {
            for (int i = 0; i < N; i++) {
                re[i] = pcm[off + i] * hann[i];
                im[i] = 0.0;
            }
            Fft.transform(re, im);
            for (int k = 0; k < BINS; k++) {
                spec[k] += Math.sqrt(re[k] * re[k] + im[k] * im[k]);
            }
            frames++;
        }
        if (frames < 3) return false;
        float[] avg = new float[BINS];
        for (int k = 0; k < BINS; k++) avg[k] = (float) (spec[k] / frames);
        return save(ctx, avg);
    }

    static byte[] reduce(Context ctx, byte[] pcm, int level) {
        if (level <= 0 || pcm == null || pcm.length < 64) return pcm;
        float[] profile = load(ctx);
        if (profile == null || profile.length != BINS) return pcm;
        float[] in = new float[pcm.length / 2];
        for (int i = 0; i < in.length; i++) {
            in[i] = (short) ((pcm[i * 2] & 0xFF) | ((pcm[i * 2 + 1] & 0xFF) << 8));
        }
        double[] hann = hann();
        double[] acc = new double[in.length + N];
        double[] re = new double[N];
        double[] im = new double[N];
        double alpha = ALPHA[Math.min(level, 3)];
        for (int off = 0; off + N <= in.length; off += HOP) {
            for (int i = 0; i < N; i++) {
                re[i] = in[off + i] * hann[i];
                im[i] = 0.0;
            }
            Fft.transform(re, im);
            for (int k = 0; k < N; k++) {
                int bin = k < BINS ? k : N - k;
                double mag = Math.sqrt(re[k] * re[k] + im[k] * im[k]);
                if (mag < 1e-6) continue;
                double hz = bin * BIN_HZ;
                double hp = hz <= 180.0 ? 0.0 : (hz < 260.0 ? (hz - 180.0) / 80.0 : 1.0);
                double g = Math.max(mag - profile[bin] * alpha, mag * 0.12) * hp / mag;
                re[k] *= g;
                im[k] *= g;
            }
            Fft.conjugate(im);
            Fft.transform(re, im);
            Fft.conjugate(im);
            for (int i = 0; i < N; i++) acc[off + i] += re[i] / N * hann[i];
        }
        byte[] out = new byte[in.length * 2];
        for (int i = 0; i < in.length; i++) {
            int v = (int) Math.round(acc[i]);
            if (v > 32767) v = 32767;
            if (v < -32768) v = -32768;
            out[i * 2] = (byte) (v & 0xFF);
            out[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return out;
    }

    private static float[] pcmFromWav(byte[] wav) {
        if (!Wav.isWav(wav) || wav.length < 46) return null;
        int n = (wav.length - 44) / 2;
        float[] pcm = new float[n];
        for (int i = 0; i < n; i++) {
            pcm[i] = (short) ((wav[44 + i * 2] & 0xFF) | ((wav[45 + i * 2] & 0xFF) << 8));
        }
        return pcm;
    }

    private static double[] hann() {
        double[] w = new double[N];
        for (int i = 0; i < N; i++) w[i] = 0.5 * (1.0 - Math.cos(2.0 * Math.PI * i / (N - 1)));
        return w;
    }

    private static boolean save(Context ctx, float[] spec) {
        File f = file(ctx);
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        try {
            DataOutputStream o = new DataOutputStream(new FileOutputStream(f));
            o.writeInt(MAGIC);
            o.writeInt(BINS);
            for (float v : spec) o.writeFloat(v);
            o.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static float[] load(Context ctx) {
        File f = file(ctx);
        if (!f.exists()) return null;
        try {
            DataInputStream in = new DataInputStream(new FileInputStream(f));
            if (in.readInt() != MAGIC || in.readInt() != BINS) {
                in.close();
                return null;
            }
            float[] spec = new float[BINS];
            for (int i = 0; i < BINS; i++) spec[i] = in.readFloat();
            in.close();
            return spec;
        } catch (Exception e) {
            return null;
        }
    }
}
