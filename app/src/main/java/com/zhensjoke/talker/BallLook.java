package com.zhensjoke.talker;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.WindowManager;

final class BallLook {
    static final int DEF_STYLE = 0;
    static final int DEF_SIZE = 108;
    static final int DEF_COLOR = 0;
    static final int DEF_ALPHA = 100;
    static final int DEF_TEXT = 26;
    static final int MODE_TEXT = 0;
    static final int MODE_ICON = 1;
    static final String[] STYLES = {"圆形", "圆角方块", "圆环", "胶囊"};
    static final String[] MODES = {"文字", "图标"};
    static final String[] COLOR_NAMES = {"绿色", "蓝色", "橙色", "紫色", "深灰", "白色"};
    static final String[] COLORS = {"#1E8E3E", "#2A6FB0", "#C56A2D", "#6D4BC3", "#3A4654", "#F4F7FA"};

    static int style(SharedPreferences sp) {
        return clamp(sp.getInt("ball_style", DEF_STYLE), 0, STYLES.length - 1);
    }

    static int size(SharedPreferences sp) {
        return clamp(sp.getInt("ball_size", DEF_SIZE), 72, 168);
    }

    static int color(SharedPreferences sp) {
        return clamp(sp.getInt("ball_color", DEF_COLOR), 0, COLORS.length - 1);
    }

    static int alpha(SharedPreferences sp) {
        return clamp(sp.getInt("ball_alpha", DEF_ALPHA), 30, 100);
    }

    static int textSize(SharedPreferences sp) {
        return clamp(sp.getInt("ball_text", DEF_TEXT), 16, 36);
    }

    static boolean iconMode(SharedPreferences sp) {
        return sp.getInt("ball_mode", MODE_TEXT) == MODE_ICON;
    }

    static void reset(SharedPreferences sp) {
        sp.edit()
                .putInt("ball_style", DEF_STYLE)
                .putInt("ball_size", DEF_SIZE)
                .putInt("ball_color", DEF_COLOR)
                .putInt("ball_alpha", DEF_ALPHA)
                .putInt("ball_text", DEF_TEXT)
                .putInt("ball_mode", MODE_TEXT)
                .apply();
    }

    static void applySize(Context ctx, WindowManager.LayoutParams lp, SharedPreferences sp) {
        int size = dp(ctx, size(sp));
        if (style(sp) == 3) {
            lp.width = Math.round(size * 1.7f);
            lp.height = Math.round(size * 0.72f);
        } else {
            lp.width = size;
            lp.height = size;
        }
    }

    static int previewWidth(Context ctx, SharedPreferences sp) {
        int size = dp(ctx, size(sp));
        return style(sp) == 3 ? Math.round(size * 1.7f) : size;
    }

    static int previewHeight(Context ctx, SharedPreferences sp) {
        int size = dp(ctx, size(sp));
        return style(sp) == 3 ? Math.round(size * 0.72f) : size;
    }

    private static int clamp(int v, int min, int max) {
        if (v < min) return min;
        if (v > max) return max;
        return v;
    }

    private static int dp(Context ctx, int v) {
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
