package com.zhensjoke.talker;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    static final String NAME = "talker";

    static SharedPreferences of(Context ctx) {
        return ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    static String qnxIp(SharedPreferences sp) {
        String v = sp.getString("qnx_ip", "193.18.1.200");
        return v == null || v.trim().isEmpty() ? "193.18.1.200" : v.trim();
    }

    static int qnxPort(SharedPreferences sp) {
        int v = sp.getInt("qnx_port", 23);
        return v <= 0 || v > 65535 ? 23 : v;
    }

    static String qnxPwd(SharedPreferences sp) {
        String v = sp.getString("qnx_pwd", "");
        return v == null ? "" : v;
    }

    static String lockKey(SharedPreferences sp) {
        String v = sp.getString("lock_key", "");
        return v == null ? "" : v;
    }

    static String lockName(SharedPreferences sp) {
        String v = sp.getString("lock_name", "");
        return v == null ? "" : v;
    }

    static void setLock(SharedPreferences sp, String key, String name) {
        sp.edit()
                .putString("lock_key", key == null ? "" : key)
                .putString("lock_name", name == null ? "" : name)
                .apply();
    }

    static int talkVol(SharedPreferences sp) {
        int v = sp.getInt("talk_vol", 0);
        if (v < -100) return -100;
        if (v > 100) return 100;
        return v;
    }

    static int noiseLevel(SharedPreferences sp) {
        int v = sp.getInt("noise_level", 0);
        if (v < 0) return 0;
        if (v > 3) return 3;
        return v;
    }

    static int recLimitSec(SharedPreferences sp) {
        int v = sp.getInt("rec_limit", 20);
        if (v < 5) return 5;
        if (v > 60) return 60;
        return v;
    }

    static String talkVolLabel(int v) {
        if (v > 0) return "增强 +" + v;
        if (v < 0) return "降低 " + (-v) + "%";
        return "原车音量";
    }

    static String noiseLabel(int v) {
        switch (v) {
            case 1: return "弱";
            case 2: return "中";
            case 3: return "强";
            default: return "关";
        }
    }
}
