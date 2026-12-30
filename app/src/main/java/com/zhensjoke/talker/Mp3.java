package com.zhensjoke.talker;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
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
}
