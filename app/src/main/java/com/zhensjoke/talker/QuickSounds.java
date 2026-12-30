package com.zhensjoke.talker;

import android.content.SharedPreferences;

final class QuickSounds {
    static final int SLOTS = 10;

    static String key(SharedPreferences sp, int slot) {
        if (slot < 0 || slot >= SLOTS) return "";
        String v = sp.getString("quick_key_" + slot, "");
        return v == null ? "" : v;
    }

    static String name(SharedPreferences sp, int slot) {
        if (slot < 0 || slot >= SLOTS) return "";
        String v = sp.getString("quick_name_" + slot, "");
        return v == null ? "" : v;
    }

    static int count(SharedPreferences sp, int slot) {
        int v = sp.getInt("quick_count_" + slot, 1);
        if (v < 1) return 1;
        if (v > 10) return 10;
        return v;
    }

    static boolean isSet(SharedPreferences sp, int slot) {
        return !key(sp, slot).isEmpty();
    }

    static void set(SharedPreferences sp, int slot, String key, String name, int count) {
        if (slot < 0 || slot >= SLOTS) return;
        if (count < 1) count = 1;
        if (count > 10) count = 10;
        sp.edit()
                .putString("quick_key_" + slot, key == null ? "" : key)
                .putString("quick_name_" + slot, name == null ? "" : name)
                .putInt("quick_count_" + slot, count)
                .apply();
    }

    static void replaceKey(SharedPreferences sp, String oldKey, String newKey, String newName) {
        if (oldKey == null || oldKey.isEmpty()) return;
        for (int i = 0; i < SLOTS; i++) {
            if (!oldKey.equals(key(sp, i))) continue;
            if (newKey == null || newKey.isEmpty()) clear(sp, i);
            else set(sp, i, newKey, newName, count(sp, i));
        }
    }

    static void clear(SharedPreferences sp, int slot) {
        if (slot < 0 || slot >= SLOTS) return;
        sp.edit()
                .remove("quick_key_" + slot)
                .remove("quick_name_" + slot)
                .remove("quick_count_" + slot)
                .apply();
    }
}
