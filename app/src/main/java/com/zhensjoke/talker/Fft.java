package com.zhensjoke.talker;

final class Fft {
    static void conjugate(double[] im) {
        for (int i = 0; i < im.length; i++) im[i] = -im[i];
    }

    static void transform(double[] re, double[] im) {
        int n = re.length;
        int j = 0;
        for (int i = 1; i < n; i++) {
            int bit = n >> 1;
            while ((j & bit) != 0) {
                j ^= bit;
                bit >>= 1;
            }
            j ^= bit;
            if (i < j) {
                double tr = re[i];
                re[i] = re[j];
                re[j] = tr;
                double ti = im[i];
                im[i] = im[j];
                im[j] = ti;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double angRe = Math.cos(-2.0 * Math.PI / len);
            double angIm = Math.sin(-2.0 * Math.PI / len);
            for (int i = 0; i < n; i += len) {
                double wr = 1.0;
                double wi = 0.0;
                for (int k = 0; k < len / 2; k++) {
                    int a = i + k;
                    int b = a + len / 2;
                    double tr = re[b] * wr - im[b] * wi;
                    double ti = re[b] * wi + im[b] * wr;
                    re[b] = re[a] - tr;
                    im[b] = im[a] - ti;
                    re[a] = re[a] + tr;
                    im[a] = im[a] + ti;
                    double nwr = wr * angRe - wi * angIm;
                    wi = wr * angIm + wi * angRe;
                    wr = nwr;
                }
            }
        }
    }
}
