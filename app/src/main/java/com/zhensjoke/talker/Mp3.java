package com.zhensjoke.talker;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.Buffer;
import java.nio.ByteBuffer;

final class Mp3 {
    static boolean looksLikeMp3(String name, byte[] data) {
        if (name != null) {
            String n = name.toLowerCase();
            if (n.endsWith(".mp3") || n.endsWith(".mpeg") || n.endsWith(".mp2")) return true;
        }
        if (data == null || data.length < 3) return false;
        if (data[0] == 'I' && data[1] == 'D' && data[2] == '3') return true;
        return (data[0] & 0xFF) == 0xFF && (data[1] & 0xE0) == 0xE0;
    }

    static byte[] decodeToWav(byte[] mp3, File cacheDir) throws Exception {
        if (mp3 == null || mp3.length < 64) throw new Exception("MP3 数据为空或过小");
        if (cacheDir != null && !cacheDir.exists()) cacheDir.mkdirs();
        File tmp = File.createTempFile("talkdec", ".mp3", cacheDir);
        MediaExtractor extractor = null;
        MediaCodec codec = null;
        try {
            FileOutputStream fos = new FileOutputStream(tmp);
            fos.write(mp3);
            fos.close();

            extractor = new MediaExtractor();
            extractor.setDataSource(tmp.getAbsolutePath());
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    extractor.selectTrack(i);
                    format = f;
                    break;
                }
            }
            if (format == null) throw new Exception("文件里没有音频轨");

            int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format, null, null, 0);
            codec.start();

            ByteArrayOutputStream pcm = new ByteArrayOutputStream(Math.max(65536, mp3.length * 4));
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long deadline = System.currentTimeMillis() + 120000L;
            boolean inputDone = false;
            boolean outputDone = false;
            while (!outputDone) {
                if (System.currentTimeMillis() > deadline) throw new Exception("MP3 解码超时");
                if (!inputDone) {
                    int inIx = codec.dequeueInputBuffer(10000);
                    if (inIx >= 0) {
                        ByteBuffer buf = codec.getInputBuffer(inIx);
                        // 车机是旧系统：ByteBuffer.clear/position 必须按 Buffer 调用，
                        // 否则会去找新版返回 ByteBuffer 的方法并直接崩溃。
                        ((Buffer) buf).clear();
                        int n = extractor.readSampleData(buf, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(inIx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIx, 0, n, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }
                int outIx = codec.dequeueOutputBuffer(info, 10000);
                if (outIx >= 0) {
                    if (info.size > 0) {
                        ByteBuffer out = codec.getOutputBuffer(outIx);
                        byte[] chunk = new byte[info.size];
                        ((Buffer) out).position(info.offset);
                        out.get(chunk);
                        pcm.write(chunk);
                    }
                    codec.releaseOutputBuffer(outIx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                } else if (outIx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFmt = codec.getOutputFormat();
                    rate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                }
            }
            byte[] raw = pcm.toByteArray();
            if (raw.length < 1024) throw new Exception("解码后的音频过短");
            return Wav.pcmToWav(raw, rate, Math.max(1, channels), 16);
        } finally {
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) {}
                try { codec.release(); } catch (Exception ignored) {}
            }
            if (extractor != null) {
                try { extractor.release(); } catch (Exception ignored) {}
            }
            tmp.delete();
        }
    }

    static long probeDurationMs(File src) {
        if (src == null || !src.isFile()) return 0L;
        MediaExtractor extractor = null;
        try {
            extractor = new MediaExtractor();
            extractor.setDataSource(src.getAbsolutePath());
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/") && f.containsKey(MediaFormat.KEY_DURATION)) {
                    long us = f.getLong(MediaFormat.KEY_DURATION);
                    if (us > 0L) return us / 1000L;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (extractor != null) {
                try { extractor.release(); } catch (Exception ignored) {}
            }
        }
        return 0L;
    }

    /** 把音频解码成 16bit PCM WAV，写到文件，不整首留在内存。 */
    static void decodeToFile(File src, File dest) throws Exception {
        if (src == null || !src.isFile() || src.length() < 64) throw new Exception("音频文件无效");
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(dest.getAbsolutePath() + ".part");
        MediaExtractor extractor = null;
        MediaCodec codec = null;
        RandomAccessFile out = null;
        try {
            extractor = new MediaExtractor();
            extractor.setDataSource(src.getAbsolutePath());
            MediaFormat format = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat f = extractor.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    extractor.selectTrack(i);
                    format = f;
                    break;
                }
            }
            if (format == null) throw new Exception("文件里没有音频轨");

            int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format, null, null, 0);
            codec.start();

            out = new RandomAccessFile(tmp, "rw");
            out.setLength(0);
            out.write(Wav.header(0, rate, Math.max(1, channels), 16));

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            long probed = probeDurationMs(src);
            long deadline = System.currentTimeMillis() + Math.max(180000L, probed + 60000L);
            boolean inputDone = false;
            boolean outputDone = false;
            long pcmBytes = 0;
            while (!outputDone) {
                if (System.currentTimeMillis() > deadline) throw new Exception("音频解码超时");
                if (!inputDone) {
                    int inIx = codec.dequeueInputBuffer(10000);
                    if (inIx >= 0) {
                        ByteBuffer buf = codec.getInputBuffer(inIx);
                        ((Buffer) buf).clear();
                        int n = extractor.readSampleData(buf, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(inIx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inIx, 0, n, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }
                int outIx = codec.dequeueOutputBuffer(info, 10000);
                if (outIx >= 0) {
                    if (info.size > 0) {
                        ByteBuffer chunkBuf = codec.getOutputBuffer(outIx);
                        byte[] chunk = new byte[info.size];
                        ((Buffer) chunkBuf).position(info.offset);
                        chunkBuf.get(chunk);
                        out.write(chunk);
                        pcmBytes += chunk.length;
                    }
                    codec.releaseOutputBuffer(outIx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true;
                } else if (outIx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outFmt = codec.getOutputFormat();
                    rate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    if (android.os.Build.VERSION.SDK_INT >= 24
                            && outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)
                            && outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) != android.media.AudioFormat.ENCODING_PCM_16BIT) {
                        throw new Exception("解码结果不是 16bit PCM");
                    }
                }
            }
            if (pcmBytes < 1024) throw new Exception("解码后的音频过短");
            out.seek(0);
            out.write(Wav.header((int) Math.min(Integer.MAX_VALUE - 44L, pcmBytes), rate, Math.max(1, channels), 16));
            out.close();
            out = null;
            if (dest.exists() && !dest.delete()) throw new Exception("无法覆盖旧的解码缓存");
            if (!tmp.renameTo(dest)) throw new Exception("无法保存解码结果");
        } finally {
            if (out != null) {
                try { out.close(); } catch (Exception ignored) {}
            }
            if (codec != null) {
                try { codec.stop(); } catch (Exception ignored) {}
                try { codec.release(); } catch (Exception ignored) {}
            }
            if (extractor != null) {
                try { extractor.release(); } catch (Exception ignored) {}
            }
            if (tmp.exists()) tmp.delete();
        }
    }
}
