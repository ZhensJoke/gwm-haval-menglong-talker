package com.zhensjoke.talker;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.util.Log;

import java.util.Arrays;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * 长城车机 GwmAdapterService：方向盘按键、档位、车门、转向灯、锁车、充电枪。
 */
final class SwcClient {
    interface Listener {
        void onSignal(String id, int value, String raw, boolean snapshot);
    }

    static final String[] IDS = {
            "sys.other.keyevent_notify",
            "car.basic.gear_status",
            "car.basic.door_status",
            "car.basic.left_turn_light_status",
            "car.basic.right_turn_light_status",
            "car.basic.door_lock_status",
            "car.basic.vehicle_speed",
            "car.basic.power_mode",
            "car.ev_info.charging_gun_conn_state",
            "car.ev_info.fast_charging_gun_conn_state"
    };
    private static final String[] POLL_IDS = {
            "car.basic.power_mode",
            "car.basic.vehicle_speed",
            "car.ev_info.charging_gun_conn_state",
            "car.ev_info.fast_charging_gun_conn_state"
    };
    private static final String DESC_SVC = "com.gwm.android.adapter.IGwmAdapterService";
    private static final String DESC_LSN = "com.gwm.android.adapter.IDataChangedListener";

    private final Context ctx;
    private final Listener listener;
    private final ScheduledExecutorService pollExec = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> pollFuture;
    private IBinder svc;
    private IBinder lsnBinder;
    private boolean registered;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            svc = binder;
            Log.i("TalkSwc", "已连接 GwmAdapterService");
            register();
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            svc = null;
            registered = false;
        }
    };

    SwcClient(Context ctx, Listener listener) {
        this.ctx = ctx;
        this.listener = listener;
    }

    boolean start() {
        if (ctx.checkSelfPermission("com.gwm.android.adapter.permission.GET_DATA") != 0) {
            Log.i("TalkSwc", "缺少 GET_DATA，方控/车辆信号不可用");
            return false;
        }
        Intent i = new Intent().setClassName(
                "com.gwm.android.adapter.server",
                "com.gwm.android.adapter.server.GwmAdapterService");
        try {
            return ctx.bindService(i, conn, Context.BIND_AUTO_CREATE);
        } catch (Exception e) {
            Log.i("TalkSwc", "绑定失败: " + e);
            return false;
        }
    }

    void stop() {
        if (pollFuture != null) {
            pollFuture.cancel(false);
            pollFuture = null;
        }
        pollExec.shutdownNow();
        if (registered && svc != null && lsnBinder != null) {
            try {
                Parcel data = Parcel.obtain();
                data.writeInterfaceToken(DESC_SVC);
                data.writeString(ctx.getPackageName());
                data.writeStrongBinder(lsnBinder);
                Parcel reply = Parcel.obtain();
                svc.transact(4, data, reply, 0);
                reply.readException();
                data.recycle();
                reply.recycle();
            } catch (Exception ignored) {
            }
        }
        try {
            registered = false;
            ctx.unbindService(conn);
        } catch (Exception ignored) {
        }
        svc = null;
    }

    static int[] parseDoorStatus(String raw) {
        if (raw == null) return null;
        String s = raw.replace(" ", "");
        if (!s.startsWith("[") || !s.endsWith("]")) return null;
        String[] parts = s.substring(1, s.length() - 1).split(",");
        if (parts.length < 4) return null;
        int[] out = new int[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) out[i] = Integer.parseInt(parts[i]);
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    static int[] parseKeyEvent(String raw) {
        if (raw == null) return null;
        String s = raw.replace(" ", "");
        if (!s.startsWith("[") || !s.endsWith("]")) return null;
        String[] parts = s.substring(1, s.length() - 1).split(",");
        if (parts.length < 2) return null;
        try {
            return new int[]{Integer.parseInt(parts[0]), Integer.parseInt(parts[1])};
        } catch (Exception e) {
            return null;
        }
    }

    private void register() {
        try {
            lsnBinder = new Binder() {
                @Override
                protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                    if (code != 1) {
                        try { return super.onTransact(code, data, reply, flags); }
                        catch (Exception e) { return false; }
                    }
                    data.enforceInterface(DESC_LSN);
                    String id = data.readString();
                    String value = data.readString();
                    Bundle bundle = null;
                    try {
                        if (data.readInt() != 0) bundle = data.readBundle(getClass().getClassLoader());
                    } catch (Throwable ignored) {
                    }
                    String raw = usable(value);
                    if (raw == null) raw = bundleValue(bundle, id);
                    if (id != null && raw != null) {
                        listener.onSignal(id, parseInt(raw), raw, false);
                    }
                    return true;
                }
            };
            Parcel data = Parcel.obtain();
            data.writeInterfaceToken(DESC_SVC);
            data.writeString(ctx.getPackageName());
            data.writeStringArray(IDS);
            data.writeStrongBinder(lsnBinder);
            Parcel reply = Parcel.obtain();
            svc.transact(3, data, reply, 0);
            reply.readException();
            registered = reply.readInt() != 0;
            data.recycle();
            reply.recycle();
            Log.i("TalkSwc", "注册车辆信号: " + registered);
            pollFuture = pollExec.scheduleWithFixedDelay(() -> readSnapshot(POLL_IDS), 0, 1, TimeUnit.SECONDS);
        } catch (Exception e) {
            Log.i("TalkSwc", "注册失败: " + e);
        }
    }

    private void readSnapshot(String[] ids) {
        IBinder binder = svc;
        if (binder == null) return;
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESC_SVC);
            data.writeInt(1);
            data.writeString(ctx.getPackageName());
            data.writeStringArray(ids);
            data.writeStringArray(new String[0]);
            data.writeInt(1);
            data.writeBundle(null);
            if (binder.transact(1, data, reply, 0)) {
                reply.readException();
                String[] vals = reply.createStringArray();
                if (vals == null) return;
                for (int i = 0; i < vals.length && i < ids.length; i++) {
                    String raw = usable(vals[i]);
                    if (raw != null) listener.onSignal(ids[i], parseInt(raw), raw, true);
                }
            }
        } catch (Throwable t) {
            Log.i("TalkSwc", "快照失败: " + t);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private static String bundleValue(Bundle bundle, String id) {
        if (bundle == null) return null;
        String[] keys = {"value", "data", "result", id};
        for (String k : keys) {
            if (k == null) continue;
            try {
                Object o = bundle.get(k);
                String s = null;
                if (o instanceof float[]) s = Arrays.toString((float[]) o);
                else if (o instanceof Number || o instanceof String || o instanceof Boolean) s = o.toString();
                s = usable(s);
                if (s != null) return s;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String usable(String s) {
        if (s == null) return null;
        String t = s.trim();
        if (t.isEmpty() || t.length() > 8192) return null;
        String low = t.toLowerCase();
        if ("null".equals(low) || "unavailable".equals(low) || "n/a".equals(low) || "--".equals(low)) return null;
        return t;
    }

    private static int parseInt(String s) {
        try { return Integer.parseInt(s); }
        catch (Exception e) {
            try { return (int) Float.parseFloat(s); }
            catch (Exception e2) { return -1; }
        }
    }
}
