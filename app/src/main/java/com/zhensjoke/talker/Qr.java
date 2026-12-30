package com.zhensjoke.talker;

import android.graphics.Bitmap;
import android.graphics.Color;

/**
 * 精简二维码生成，只用于把上传网址画成可扫描的码。
 */
final class Qr {
    private static final int[][] ECC_M = {
            {16, 10, 1},
            {28, 16, 1},
            {44, 26, 1},
            {64, 18, 2},
            {86, 24, 2},
            {108, 16, 4}
    };
    private static final int[][] ALIGN = {
            {},
            {6, 18},
            {6, 22},
            {6, 26},
            {6, 30},
            {6, 34}
    };

    private Qr() {}

    static Bitmap bitmap(String text, int sizePx) {
        boolean[][] m = matrix(text);
        if (m == null) return null;
        int n = m.length;
        int quiet = 2;
        int scale = Math.max(1, sizePx / (n + quiet * 2));
        int dim = (n + quiet * 2) * scale;
        Bitmap bmp = Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(Color.WHITE);
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                if (!m[y][x]) continue;
                int left = (x + quiet) * scale;
                int top = (y + quiet) * scale;
                for (int dy = 0; dy < scale; dy++) {
                    for (int dx = 0; dx < scale; dx++) {
                        bmp.setPixel(left + dx, top + dy, Color.BLACK);
                    }
                }
            }
        }
        return bmp;
    }

    static boolean[][] matrix(String text) {
        if (text == null) text = "";
        byte[] data;
        try {
            data = text.getBytes("UTF-8");
        } catch (Exception e) {
            return null;
        }
        int version = 0;
        for (int v = 1; v <= 6; v++) {
            int cap = ECC_M[v - 1][0] - 2;
            if (data.length <= cap) {
                version = v;
                break;
            }
        }
        if (version == 0) return null;

        int dataCw = ECC_M[version - 1][0];
        int eccPer = ECC_M[version - 1][1];
        int blocks = ECC_M[version - 1][2];
        int[] bits = encodeData(data, dataCw);
        int eccBlocksData = dataCw / blocks;
        int[][] dataBlocks = new int[blocks][eccBlocksData];
        int[][] eccBlocks = new int[blocks][eccPer];
        for (int b = 0; b < blocks; b++) {
            System.arraycopy(bits, b * eccBlocksData, dataBlocks[b], 0, eccBlocksData);
            eccBlocks[b] = rs(dataBlocks[b], eccPer);
        }
        int[] finalCw = new int[dataCw + eccPer * blocks];
        int p = 0;
        for (int i = 0; i < eccBlocksData; i++) {
            for (int b = 0; b < blocks; b++) finalCw[p++] = dataBlocks[b][i];
        }
        for (int i = 0; i < eccPer; i++) {
            for (int b = 0; b < blocks; b++) finalCw[p++] = eccBlocks[b][i];
        }

        int size = 17 + 4 * version;
        boolean[][] modules = new boolean[size][size];
        boolean[][] reserved = new boolean[size][size];
        drawFinders(modules, reserved);
        drawAlign(modules, reserved, version);
        drawTiming(modules, reserved);
        reserveFormat(reserved);
        placeData(modules, reserved, finalCw);
        int bestMask = 0;
        int bestScore = Integer.MAX_VALUE;
        boolean[][] best = null;
        for (int mask = 0; mask < 8; mask++) {
            boolean[][] cand = copy(modules);
            applyMask(cand, reserved, mask);
            drawFormat(cand, mask);
            int score = penalty(cand);
            if (score < bestScore) {
                bestScore = score;
                bestMask = mask;
                best = cand;
            }
        }
        return best == null ? modules : best;
    }

    private static int[] encodeData(byte[] data, int dataCw) {
        int capacityBits = dataCw * 8;
        boolean[] bits = new boolean[capacityBits];
        int pos = 0;
        pos = put(bits, pos, 0x4, 4);
        pos = put(bits, pos, data.length, 8);
        for (byte value : data) pos = put(bits, pos, value & 0xFF, 8);
        int remain = capacityBits - pos;
        pos = put(bits, pos, 0, Math.min(4, remain));
        while (pos % 8 != 0) bits[pos++] = false;
        int[] cw = new int[dataCw];
        for (int i = 0; i < pos / 8; i++) {
            int v = 0;
            for (int b = 0; b < 8; b++) v = (v << 1) | (bits[i * 8 + b] ? 1 : 0);
            cw[i] = v;
        }
        int pad = 0xEC;
        for (int i = pos / 8; i < dataCw; i++) {
            cw[i] = pad;
            pad ^= 0xEC ^ 0x11;
        }
        return cw;
    }

    private static int put(boolean[] bits, int pos, int value, int len) {
        for (int i = len - 1; i >= 0; i--) {
            if (pos < bits.length) bits[pos] = ((value >> i) & 1) != 0;
            pos++;
        }
        return pos;
    }

    private static int[] rs(int[] data, int eccLen) {
        int[] gen = {1};
        for (int i = 0; i < eccLen; i++) gen = polyMul(gen, new int[]{1, exp(i)});
        int[] res = new int[data.length + eccLen];
        System.arraycopy(data, 0, res, 0, data.length);
        for (int i = 0; i < data.length; i++) {
            int factor = res[i];
            if (factor == 0) continue;
            for (int j = 0; j < gen.length; j++) res[i + j] ^= mul(gen[j], factor);
        }
        int[] ecc = new int[eccLen];
        System.arraycopy(res, data.length, ecc, 0, eccLen);
        return ecc;
    }

    private static int[] polyMul(int[] a, int[] b) {
        int[] r = new int[a.length + b.length - 1];
        for (int i = 0; i < a.length; i++) {
            for (int j = 0; j < b.length; j++) r[i + j] ^= mul(a[i], b[j]);
        }
        return r;
    }

    private static final int[] EXP = new int[512];
    private static final int[] LOG = new int[256];

    static {
        int x = 1;
        for (int i = 0; i < 255; i++) {
            EXP[i] = x;
            LOG[x] = i;
            x <<= 1;
            if (x >= 256) x ^= 0x11D;
        }
        for (int i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
    }

    private static int exp(int n) {
        return EXP[n];
    }

    private static int mul(int a, int b) {
        if (a == 0 || b == 0) return 0;
        return EXP[LOG[a] + LOG[b]];
    }

    private static void drawFinders(boolean[][] m, boolean[][] r) {
        finder(m, r, 0, 0);
        finder(m, r, m.length - 7, 0);
        finder(m, r, 0, m.length - 7);
        for (int i = 0; i < 8; i++) {
            set(r, 7, i, true);
            set(r, i, 7, true);
            set(r, m.length - 8, i, true);
            set(r, m.length - 1 - i, 7, true);
            set(r, 7, m.length - 1 - i, true);
            set(r, i, m.length - 8, true);
        }
    }

    private static void finder(boolean[][] m, boolean[][] r, int x, int y) {
        for (int dy = -1; dy <= 7; dy++) {
            for (int dx = -1; dx <= 7; dx++) {
                int xx = x + dx, yy = y + dy;
                if (xx < 0 || yy < 0 || xx >= m.length || yy >= m.length) continue;
                boolean on = dx >= 0 && dx <= 6 && dy >= 0 && dy <= 6
                        && (dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx >= 2 && dx <= 4 && dy >= 2 && dy <= 4));
                m[yy][xx] = on;
                r[yy][xx] = true;
            }
        }
    }

    private static void drawAlign(boolean[][] m, boolean[][] r, int version) {
        int[] pos = ALIGN[version - 1];
        for (int i = 0; i < pos.length; i++) {
            for (int j = 0; j < pos.length; j++) {
                int x = pos[i], y = pos[j];
                if (r[y][x]) continue;
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dx = -2; dx <= 2; dx++) {
                        boolean on = Math.max(Math.abs(dx), Math.abs(dy)) != 1;
                        m[y + dy][x + dx] = on;
                        r[y + dy][x + dx] = true;
                    }
                }
            }
        }
    }

    private static void drawTiming(boolean[][] m, boolean[][] r) {
        for (int i = 8; i < m.length - 8; i++) {
            boolean on = i % 2 == 0;
            if (!r[6][i]) {
                m[6][i] = on;
                r[6][i] = true;
            }
            if (!r[i][6]) {
                m[i][6] = on;
                r[i][6] = true;
            }
        }
        m[m.length - 8][8] = true;
        r[m.length - 8][8] = true;
    }

    private static void reserveFormat(boolean[][] r) {
        int n = r.length;
        for (int i = 0; i < 9; i++) {
            r[8][i] = true;
            r[i][8] = true;
        }
        for (int i = 0; i < 8; i++) {
            r[8][n - 1 - i] = true;
            r[n - 1 - i][8] = true;
        }
    }

    private static void placeData(boolean[][] m, boolean[][] r, int[] cw) {
        int n = m.length;
        int bit = 0;
        int total = cw.length * 8;
        int dir = -1;
        int y = n - 1;
        for (int x = n - 1; x > 0; x -= 2) {
            if (x == 6) x--;
            while (true) {
                for (int dx = 0; dx < 2; dx++) {
                    int xx = x - dx;
                    if (r[y][xx]) continue;
                    boolean on = false;
                    if (bit < total) {
                        on = ((cw[bit / 8] >> (7 - (bit % 8))) & 1) != 0;
                        bit++;
                    }
                    m[y][xx] = on;
                }
                y += dir;
                if (y < 0 || y >= n) {
                    y -= dir;
                    dir = -dir;
                    break;
                }
            }
        }
    }

    private static void applyMask(boolean[][] m, boolean[][] r, int mask) {
        for (int y = 0; y < m.length; y++) {
            for (int x = 0; x < m.length; x++) {
                if (r[y][x]) continue;
                if (maskBit(mask, x, y)) m[y][x] = !m[y][x];
            }
        }
    }

    private static boolean maskBit(int mask, int x, int y) {
        switch (mask) {
            case 0: return (x + y) % 2 == 0;
            case 1: return y % 2 == 0;
            case 2: return x % 3 == 0;
            case 3: return (x + y) % 3 == 0;
            case 4: return (y / 2 + x / 3) % 2 == 0;
            case 5: return (x * y) % 2 + (x * y) % 3 == 0;
            case 6: return ((x * y) % 2 + (x * y) % 3) % 2 == 0;
            default: return ((x + y) % 2 + (x * y) % 3) % 2 == 0;
        }
    }

    private static void drawFormat(boolean[][] m, int mask) {
        int data = (0 << 3) | mask; // ECC M = 00
        int rem = data << 10;
        for (int i = 14; i >= 10; i--) {
            if (((rem >> i) & 1) != 0) rem ^= 0x537 << (i - 10);
        }
        int bits = ((data << 10) | rem) ^ 0x5412;
        int n = m.length;
        int[] xs1 = {8, 8, 8, 8, 8, 8, 8, 8, 7, 5, 4, 3, 2, 1, 0};
        int[] ys1 = {0, 1, 2, 3, 4, 5, 7, 8, 8, 8, 8, 8, 8, 8, 8};
        for (int i = 0; i < 15; i++) {
            m[ys1[i]][xs1[i]] = ((bits >> i) & 1) != 0;
        }
        for (int i = 0; i < 8; i++) m[8][n - 1 - i] = ((bits >> i) & 1) != 0;
        for (int i = 8; i < 15; i++) m[n - 15 + i][8] = ((bits >> i) & 1) != 0;
        m[n - 8][8] = true;
    }

    private static int penalty(boolean[][] m) {
        int n = m.length;
        int score = 0;
        for (int y = 0; y < n; y++) {
            int run = 1;
            for (int x = 1; x < n; x++) {
                if (m[y][x] == m[y][x - 1]) run++;
                else {
                    if (run >= 5) score += run - 2;
                    run = 1;
                }
            }
            if (run >= 5) score += run - 2;
        }
        for (int x = 0; x < n; x++) {
            int run = 1;
            for (int y = 1; y < n; y++) {
                if (m[y][x] == m[y - 1][x]) run++;
                else {
                    if (run >= 5) score += run - 2;
                    run = 1;
                }
            }
            if (run >= 5) score += run - 2;
        }
        for (int y = 0; y < n - 1; y++) {
            for (int x = 0; x < n - 1; x++) {
                boolean v = m[y][x];
                if (v == m[y][x + 1] && v == m[y + 1][x] && v == m[y + 1][x + 1]) score += 3;
            }
        }
        int dark = 0;
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) if (m[y][x]) dark++;
        int percent = dark * 100 / (n * n);
        score += Math.abs(percent - 50) / 5 * 10;
        return score;
    }

    private static boolean[][] copy(boolean[][] src) {
        boolean[][] out = new boolean[src.length][src.length];
        for (int i = 0; i < src.length; i++) System.arraycopy(src[i], 0, out[i], 0, src.length);
        return out;
    }

    private static void set(boolean[][] a, int y, int x, boolean v) {
        if (y >= 0 && x >= 0 && y < a.length && x < a.length) a[y][x] = v;
    }
}
