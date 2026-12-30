package com.zhensjoke.talker;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;

/**
 * QNX 音频模块 Telnet 会话。
 * 登录只使用设置里填写的密码，以及空密码 / root 这两个模块常见默认值。
 */
public final class Telnet implements Closeable {
    private static final int IAC = 0xFF;
    private static final int WILL = 0xFB;
    private static final int WONT = 0xFC;
    private static final int DO = 0xFD;
    private static final int DONT = 0xFE;
    private static final int SB = 0xFA;
    private static final int SE = 0xF0;

    private final Socket sock;
    private final InputStream in;
    private final OutputStream out;
    private final ByteArrayOutputStream text = new ByteArrayOutputStream();
    private int state;
    private int cmd;
    private int seq;
    private int markFrom;
    private volatile boolean dead;

    public Telnet(String host, int port, int connectTimeoutMs) throws IOException {
        sock = new Socket();
        sock.connect(new InetSocketAddress(host, port), connectTimeoutMs);
        sock.setSoTimeout(120);
        in = sock.getInputStream();
        out = sock.getOutputStream();
    }

    public boolean isUsable() {
        return !dead && sock.isConnected() && !sock.isClosed();
    }

    public void login(String user, String savedPassword) throws IOException {
        pumpUntilAny(new String[]{"login:", "#"}, 4000L);
        if (snapshot().contains("#")) return;

        String[] candidates;
        if (savedPassword != null && savedPassword.length() > 0) {
            candidates = new String[]{savedPassword, "", "root"};
        } else {
            candidates = new String[]{"", "root"};
        }

        for (String pwd : candidates) {
            int fromUser = text.size();
            write(user + "\r\n");
            pumpUntilAnyFrom(fromUser, new String[]{"#", "Password"}, 4000L);
            String afterUser = sliceFrom(fromUser);
            if (afterUser.contains("#")) return;
            if (!afterUser.contains("Password")) continue;
            int fromPwd = text.size();
            write(pwd + "\r\n");
            pumpUntilAnyFrom(fromPwd, new String[]{"#", "Login incorrect"}, 4000L);
            if (sliceFrom(fromPwd).contains("#")) return;
        }
        throw new IOException("QNX 登录未通过。请在设置里填写这台车的 root 密码后重试。");
    }

    public String run(String command, int timeoutMs) throws IOException {
        return await(send(command), timeoutMs);
    }

    public String send(String command) throws IOException {
        int id = ++seq;
        markFrom = text.size();
        // 回显是 __END""N__，执行后才变成 __ENDN__，避免把命令回显当成结束。
        write("echo __S__; " + command + "; echo __END\"\"" + id + "__\r\n");
        return "__END" + id + "__";
    }

    public String await(String marker, int timeoutMs) throws IOException {
        pumpUntilFrom(markFrom, marker, timeoutMs);
        String chunk = sliceFrom(markFrom);
        int start = chunk.lastIndexOf("__S__");
        int end = chunk.lastIndexOf(marker);
        String result;
        if (start >= 0 && end > start) {
            result = chunk.substring(start + 5, end).trim();
        } else {
            result = chunk.trim();
        }
        compact();
        return result;
    }

    private void compact() {
        if (text.size() <= 8192) return;
        byte[] all = text.toByteArray();
        int keep = Math.min(2048, all.length);
        text.reset();
        text.write(all, all.length - keep, keep);
        markFrom = 0;
    }

    public String probe(int timeoutMs) throws IOException {
        long until = System.currentTimeMillis() + timeoutMs;
        byte[] buf = new byte[1024];
        while (System.currentTimeMillis() < until) {
            try {
                int n = in.read(buf);
                if (n < 0) {
                    dead = true;
                    break;
                }
                for (int i = 0; i < n; i++) feed(buf[i] & 0xFF);
                String s = snapshot();
                if (s.contains("login:") || s.contains("Password") || s.contains("#")) {
                    return tail(s.trim(), 80);
                }
            } catch (SocketTimeoutException ignored) {
            }
        }
        String s = snapshot().trim();
        return s.isEmpty() ? null : tail(s, 100);
    }

    @Override
    public void close() {
        dead = true;
        try { write("exit\r\n"); } catch (Exception ignored) {}
        try { in.close(); } catch (Exception ignored) {}
        try { out.close(); } catch (Exception ignored) {}
        try { sock.close(); } catch (Exception ignored) {}
    }

    private void feed(int b) throws IOException {
        switch (state) {
            case 0:
                if (b == IAC) state = 1;
                else text.write(b);
                return;
            case 1:
                cmd = b;
                if (b == SB) state = 3;
                else if (b == WILL || b == WONT || b == DO || b == DONT) state = 2;
                else state = 0;
                return;
            case 2:
                if (cmd == WILL) reply(DONT, b);
                else if (cmd == DO) reply(WONT, b);
                state = 0;
                return;
            case 3:
                if (b == IAC) state = 4;
                return;
            case 4:
                state = (b == SE) ? 0 : 3;
                return;
            default:
                state = 0;
        }
    }

    private void reply(int verb, int opt) throws IOException {
        out.write(new byte[]{(byte) IAC, (byte) verb, (byte) opt});
        out.flush();
    }

    private boolean pumpUntilAny(String[] keys, long timeoutMs) throws IOException {
        return pumpUntilAnyFrom(0, keys, timeoutMs);
    }

    private boolean pumpUntilAnyFrom(int from, String[] keys, long timeoutMs) throws IOException {
        long until = System.currentTimeMillis() + timeoutMs;
        byte[] buf = new byte[1024];
        while (true) {
            String s = sliceFrom(from);
            for (String key : keys) {
                if (s.contains(key)) return true;
            }
            if (System.currentTimeMillis() >= until) return false;
            try {
                int n = in.read(buf);
                if (n < 0) {
                    dead = true;
                    return false;
                }
                for (int i = 0; i < n; i++) feed(buf[i] & 0xFF);
            } catch (SocketTimeoutException ignored) {
            }
        }
    }

    private boolean pumpUntilFrom(int from, String key, long timeoutMs) throws IOException {
        long until = System.currentTimeMillis() + timeoutMs;
        byte[] buf = new byte[1024];
        while (true) {
            if (sliceFrom(from).contains(key)) return true;
            if (System.currentTimeMillis() >= until) return false;
            try {
                int n = in.read(buf);
                if (n < 0) {
                    dead = true;
                    return false;
                }
                for (int i = 0; i < n; i++) feed(buf[i] & 0xFF);
            } catch (SocketTimeoutException ignored) {
            }
        }
    }

    private String snapshot() {
        return new String(text.toByteArray(), Charset.forName("ISO-8859-1"));
    }

    private String sliceFrom(int from) {
        int n = Math.max(0, text.size() - from);
        if (n == 0) return "";
        return new String(text.toByteArray(), from, n, Charset.forName("ISO-8859-1"));
    }

    private void write(String s) throws IOException {
        out.write(s.getBytes("US-ASCII"));
        out.flush();
    }

    private static String tail(String s, int n) {
        return s.length() <= n ? s : s.substring(s.length() - n);
    }
}
