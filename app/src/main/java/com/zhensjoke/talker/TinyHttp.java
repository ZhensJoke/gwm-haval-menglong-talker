package com.zhensjoke.talker;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * 本机 HTTP：给 QNX 用 ftp -o 拉取当前 WAV。
 * 喊话走内存字节，歌曲走文件，避免把整首歌复制进内存。
 */
final class TinyHttp {
    interface Source {
        byte[] currentWav();
        File currentWavFile();
    }

    private final int port;
    private final Source source;
    private volatile boolean running;
    private ServerSocket server;

    TinyHttp(int port, Source source) {
        this.port = port;
        this.source = source;
    }

    int port() {
        return port;
    }

    void start() throws Exception {
        server = new ServerSocket(port);
        running = true;
        Thread t = new Thread(this::loop, "talk-http");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) {}
    }

    private void loop() {
        while (running) {
            try {
                Socket c = server.accept();
                c.setSoTimeout(120000);
                new Thread(() -> handle(c), "talk-http-c").start();
            } catch (Exception e) {
                if (!running) return;
            }
        }
    }

    private void handle(Socket c) {
        try {
            BufferedInputStream in = new BufferedInputStream(c.getInputStream());
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int match = 0;
            while (true) {
                int b = in.read();
                if (b < 0) break;
                head.write(b);
                if (b == '\r' && (match == 0 || match == 2)) match++;
                else if (b == '\n' && (match == 1 || match == 3)) match++;
                else match = 0;
                if (match == 4) break;
                if (head.size() > 8192) break;
            }
            String first = head.toString("US-ASCII").split("\r\n")[0];
            OutputStream out = c.getOutputStream();
            if (first.startsWith("GET /talk.wav")) {
                File file = source.currentWavFile();
                if (file != null && file.isFile() && file.length() > 44) {
                    respondFile(out, file);
                } else {
                    byte[] wav = source.currentWav();
                    if (wav == null) respond(out, 404, "text/plain", "no wav".getBytes("US-ASCII"));
                    else respond(out, 200, "audio/wav", wav);
                }
            } else if (first.startsWith("GET /status")) {
                File file = source.currentWavFile();
                String s;
                if (file != null && file.isFile()) s = Wav.describe(file);
                else {
                    byte[] wav = source.currentWav();
                    s = wav == null ? "EMPTY" : Wav.describe(wav);
                }
                respond(out, 200, "text/plain; charset=utf-8", s.getBytes("UTF-8"));
            } else {
                respond(out, 200, "text/plain; charset=utf-8", "喊话器".getBytes("UTF-8"));
            }
        } catch (Exception ignored) {
        } finally {
            try { c.close(); } catch (Exception ignored) {}
        }
    }

    private static void respond(OutputStream out, int code, String type, byte[] body) throws Exception {
        String hdr = "HTTP/1.0 " + code + " OK\r\nContent-Type: " + type
                + "\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
        out.write(hdr.getBytes("US-ASCII"));
        out.write(body);
        out.flush();
    }

    private static void respondFile(OutputStream out, File file) throws Exception {
        String hdr = "HTTP/1.0 200 OK\r\nContent-Type: audio/wav"
                + "\r\nContent-Length: " + file.length() + "\r\nConnection: close\r\n\r\n";
        out.write(hdr.getBytes("US-ASCII"));
        FileInputStream in = new FileInputStream(file);
        byte[] buf = new byte[65536];
        try {
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        } finally {
            try { in.close(); } catch (Exception ignored) {}
        }
    }
}
