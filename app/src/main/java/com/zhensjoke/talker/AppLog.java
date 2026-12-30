package com.zhensjoke.talker;

import android.content.Context;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

final class AppLog {
    private static final Object LOCK = new Object();
    private static final StringBuilder BUF = new StringBuilder();

    static void init(Context ctx) {
        File dir = ctx.getExternalFilesDir(null);
        if (dir == null) dir = ctx.getFilesDir();
        deleteQuiet(new File(dir, "talker.log"));
        deleteQuiet(new File(dir, "talker.log.1"));
    }

    static void write(String line) {
        if (line == null) return;
        synchronized (LOCK) {
            String ts = new SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(new Date());
            BUF.append(ts).append("  ").append(line).append('\n');
            if (BUF.length() > 24000) BUF.delete(0, BUF.length() - 18000);
        }
    }

    static String readAll() {
        synchronized (LOCK) {
            return BUF.toString();
        }
    }

    static void clear() {
        synchronized (LOCK) {
            BUF.setLength(0);
        }
    }

    private static void deleteQuiet(File file) {
        try {
            if (file != null && file.exists()) file.delete();
        } catch (Exception ignored) {
        }
    }
}
