package com.zhensjoke.talker;

import java.io.ByteArrayOutputStream;
import java.util.Locale;

final class FactoryCodec {
    static byte[] decode(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        byte[] uu = decodeUu(raw);
        if (Wav.isWav(uu)) return uu;
        byte[] b64 = decodeBase64(raw);
        if (Wav.isWav(b64)) return b64;
        byte[] hex = decodeHex(raw);
        if (Wav.isWav(hex)) return hex;
        if (uu != null && uu.length > 44) return uu;
        if (b64 != null && b64.length > 44) return b64;
        return hex;
    }

    static byte[] decodeUu(String raw) {
        String[] lines = raw.split("\\r?\\n");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        boolean in = false;
        try {
            for (String line : lines) {
                String t = line.replace("\r", "");
                if (!in) {
                    if (t.startsWith("begin ")) in = true;
                    continue;
                }
                if (t.startsWith("end")) break;
                if (t.isEmpty() || t.equals("`") || t.equals(" ")) continue;
                int len = t.charAt(0) - 32;
                if (len <= 0) continue;
                int i = 1;
                int wrote = 0;
                while (wrote < len && i + 3 < t.length() + 1 && i < t.length()) {
                    int c1 = val(t, i++);
                    int c2 = i < t.length() ? val(t, i++) : 0;
                    int c3 = i < t.length() ? val(t, i++) : 0;
                    int c4 = i < t.length() ? val(t, i++) : 0;
                    int b1 = (c1 << 2) | (c2 >> 4);
                    int b2 = ((c2 & 15) << 4) | (c3 >> 2);
                    int b3 = ((c3 & 3) << 6) | c4;
                    if (wrote++ < len) out.write(b1);
                    if (wrote++ < len) out.write(b2);
                    if (wrote++ < len) out.write(b3);
                }
            }
        } catch (Exception e) {
            return null;
        }
        return out.size() == 0 ? null : out.toByteArray();
    }

    static byte[] decodeBase64(String raw) {
        StringBuilder sb = new StringBuilder();
        boolean in = false;
        for (String line : raw.split("\\r?\\n")) {
            String t = line.trim();
            if (t.equals("B64_BEGIN") || t.equals("PULL_BEGIN")) {
                in = true;
                continue;
            }
            if (t.equals("B64_END") || t.equals("PULL_END") || t.startsWith("__")) continue;
            if (!in && !t.matches("[A-Za-z0-9+/=]+")) continue;
            if (t.matches("[A-Za-z0-9+/=]+")) sb.append(t);
        }
        if (sb.length() < 16) return null;
        try {
            return android.util.Base64.decode(sb.toString(), android.util.Base64.DEFAULT);
        } catch (Exception e) {
            return null;
        }
    }

    static byte[] decodeHex(String raw) {
        StringBuilder sb = new StringBuilder();
        boolean in = false;
        for (String line : raw.split("\\r?\\n")) {
            String t = line.trim();
            if (t.equals("HEX_BEGIN")) {
                in = true;
                continue;
            }
            if (t.equals("HEX_END")) break;
            if (!in) continue;
            sb.append(t.replace(" ", ""));
        }
        String hex = sb.toString().replaceAll("[^0-9A-Fa-f]", "");
        if (hex.length() < 88 || (hex.length() & 1) == 1) return null;
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static int val(String t, int i) {
        if (i >= t.length()) return 0;
        return (t.charAt(i) - 32) & 63;
    }

    static String safeName(String path) {
        String s = path == null ? "factory" : path;
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf('\\'));
        if (slash >= 0) s = s.substring(slash + 1);
        s = s.replaceAll("[^A-Za-z0-9._-]", "_");
        if (!s.toLowerCase(Locale.US).endsWith(".wav")) s = s + ".wav";
        return s;
    }
}
