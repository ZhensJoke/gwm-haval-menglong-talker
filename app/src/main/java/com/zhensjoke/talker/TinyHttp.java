package com.zhensjoke.talker;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * 本机 HTTP：给 QNX 用 ftp -o 拉取当前 WAV。
 */
final class TinyHttp {
    interface Source {
        byte[] currentWav();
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
                c.setSoTimeout(20000);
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
            int prev = 0, match = 0;
            while (true) {
                int b = in.read();
                if (b < 0) break;
                head.write(b);
                if (b == '\r' && (match == 0 || match == 2)) match++;
                else if (b == '\n' && (match == 1 || match == 3)) match++;
                else match = 0;
                if (match == 4) break;
                prev = b;
                if (head.size() > 8192) break;
            }
            String first = head.toString("US-ASCII").split("\r\n")[0];
            OutputStream out = c.getOutputStream();
            if (first.startsWith("GET /talk.wav")) {
                byte[] wav = source.currentWav();
                if (wav == null) respond(out, 404, "text/plain", "no wav".getBytes("US-ASCII"));
                else respond(out, 200, "audio/wav", wav);
            } else if (first.startsWith("GET /status")) {
                byte[] wav = source.currentWav();
                String s = wav == null ? "EMPTY" : Wav.describe(wav);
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
}
