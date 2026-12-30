package com.zhensjoke.talker;

import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;

import java.io.ByteArrayOutputStream;

final class Recorder {
    private final Context appCtx;
    private AudioRecord ar;
    private ByteArrayOutputStream buf;
    private Thread thread;
    private volatile boolean running;
    private int rate = 48000;
    private int readSize = 4096;
    volatile float level;
    private float noiseFloor = -1.0f;

    Recorder(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
    }

    boolean start() {
        synchronized (this) {
            int[] rates = {48000, 44100, 16000};
            for (int r : rates) {
                int min = AudioRecord.getMinBufferSize(r, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (min <= 0) continue;
                AudioRecord rec = new AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        r,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        Math.max(min * 2, r / 5));
                if (rec.getState() == AudioRecord.STATE_INITIALIZED) {
                    ar = rec;
                    rate = r;
                    readSize = Math.max(min, 4096);
                    break;
                }
                rec.release();
            }
            if (ar == null) return false;
            buf = new ByteArrayOutputStream();
            running = true;
            noiseFloor = -1.0f;
            level = 0.0f;
            try {
                ar.startRecording();
            } catch (Exception e) {
                ar.release();
                ar = null;
                return false;
            }
            thread = new Thread(this::loop, "talk-rec");
            thread.start();
            return true;
        }
    }

    byte[] stop(int talkVol) {
        synchronized (this) {
            byte[] pcm = stopInternal();
            if (pcm == null) return null;
            if (rate != 48000) pcm = resample(pcm, rate);
            int nr = Prefs.noiseLevel(Prefs.of(appCtx));
            if (nr > 0 && NoiseProfile.exists(appCtx)) {
                pcm = NoiseProfile.reduce(appCtx, pcm, nr);
            }
            if (talkVol > 0) pcm = Wav.loud(pcm, talkVol);
            else if (talkVol < 0) pcm = Wav.scale(pcm, (talkVol + 100.0) / 100.0);
            pcm = Wav.voiceBright(pcm);
            byte[] wav = Wav.pcmToWav(pcm, 48000, 1, 16);
            Log.i("TalkRec", "录音完成 " + Wav.describe(wav) + " 音量=" + Prefs.talkVolLabel(talkVol));
            return wav;
        }
    }

    byte[] stopRaw() {
        synchronized (this) {
            byte[] pcm = stopInternal();
            if (pcm == null) return null;
            if (rate != 48000) pcm = resample(pcm, rate);
            return Wav.pcmToWav(pcm, 48000, 1, 16);
        }
    }

    private byte[] stopInternal() {
        if (ar == null) return null;
        running = false;
        try { ar.stop(); } catch (Exception ignored) {}
        try { thread.join(300L); } catch (InterruptedException ignored) {}
        ar.release();
        ar = null;
        byte[] pcm;
        synchronized (buf) {
            pcm = buf.toByteArray();
        }
        return pcm.length < 2 ? null : pcm;
    }

    private void loop() {
        byte[] tmp = new byte[readSize];
        while (running) {
            int n = ar.read(tmp, 0, tmp.length);
            if (n <= 0) continue;
            synchronized (buf) {
                buf.write(tmp, 0, n);
            }
            long sum = 0;
            int samples = n / 2;
            for (int i = 0; i < samples; i++) {
                long s = (short) ((tmp[i * 2] & 0xFF) | ((tmp[i * 2 + 1] & 0xFF) << 8));
                sum += s * s;
            }
            double rms = samples <= 0 ? 0.0 : Math.sqrt(sum / (double) samples);
            if (noiseFloor < 0) noiseFloor = (float) rms;
            else noiseFloor += ((float) rms - noiseFloor) * ((float) rms < noiseFloor ? 0.3f : 0.01f);
            float speech = Math.max(0.0f, (float) rms - noiseFloor * 3.0f);
            level = Math.max(0.0f, Math.min(1.0f, speech / 184.0f));
        }
    }

    private static byte[] resample(byte[] pcm, int srcRate) {
        int in = pcm.length / 2;
        int outN = Math.max(1, (int) ((long) in * 48000L / srcRate));
        byte[] out = new byte[outN * 2];
        for (int i = 0; i < outN; i++) {
            double src = i * (double) srcRate / 48000.0;
            int a = Math.min(in - 1, (int) src);
            int b = Math.min(in - 1, a + 1);
            int sa = (short) ((pcm[a * 2] & 0xFF) | ((pcm[a * 2 + 1] & 0xFF) << 8));
            int sb = (short) ((pcm[b * 2] & 0xFF) | ((pcm[b * 2 + 1] & 0xFF) << 8));
            int v = (int) (sa + (sb - sa) * (src - a));
            if (v > 32767) v = 32767;
            if (v < -32768) v = -32768;
            out[i * 2] = (byte) (v & 0xFF);
            out[i * 2 + 1] = (byte) ((v >> 8) & 0xFF);
        }
        return out;
    }
}
