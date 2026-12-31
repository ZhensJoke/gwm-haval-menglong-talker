package com.zhensjoke.talker;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

public class TalkService extends Service implements TinyHttp.Source, SwcClient.Listener {
    interface UiListener {
        void onTalkState(String state, String hint);
        void onLog(String line);
        void onLibraryChanged();
        void onConnect(boolean ok);
        void onMusicChanged();
    }

    static volatile TalkService inst;
    static volatile boolean running;
    private static UiListener uiListener;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final AtomicLong talkSeq = new AtomicLong();

    private SharedPreferences sp;
    private QnxPlayer qnx;
    private TinyHttp http;
    private UploadHttp uploadHttp;
    private int httpPort = 18100;
    private int uploadPort = -1;
    private String uploadStartNote = "";
    private SoundCatalog catalog;
    private EventSounds events;
    private MusicStore music;
    private volatile File currentWavFile;
    private final AtomicLong musicSeq = new AtomicLong();
    private volatile boolean musicPlaying;
    private volatile boolean musicPaused;
    private volatile boolean musicLoading;
    private volatile boolean musicCabin;
    private volatile String musicPath = "";
    private volatile String musicName = "";
    private volatile String musicHint = "";
    private volatile int musicDurationMs;
    private volatile int musicOffsetMs;
    private volatile int musicPauseMs;
    private volatile long musicStartWall;
    private Runnable musicTick;
    private volatile String factoryStatus = "尚未读取原厂音效";
    private volatile java.util.List<FactorySounds.Item> factoryItems = FactorySounds.empty();
    private final java.util.concurrent.atomic.AtomicBoolean factoryBusy = new java.util.concurrent.atomic.AtomicBoolean();
    private volatile boolean factoryLoaded;
    private SwcClient swc;
    private Recorder recorder;
    private volatile byte[] currentWav;
    private volatile boolean recording;
    private volatile boolean playing;
    private PowerManager.WakeLock wakeLock;
    private Runnable recLimitTask;

    private WindowManager wm;
    private BallView ball;
    private WindowManager.LayoutParams ballLp;
    private boolean ballAdded;
    private float downX, downY;
    private int startX, startY;
    private boolean dragging;
    private Boolean lastConnectOk;
    private boolean startupConnectTold;

    private MediaPlayer inPlayer;
    private int lastGear = -1;
    private int lastLock = -1;
    private final int[] lastDoor = new int[]{-1, -1, -1, -1, -1, -1};
    private int lastLeftTurn = -1;
    private int lastRightTurn = -1;
    private int slowGun = -1;
    private int fastGun = -1;
    private boolean vrDown;

    static void setUiListener(UiListener l) {
        uiListener = l;
        TalkService s = inst;
        if (l != null && s != null && s.lastConnectOk != null && !s.startupConnectTold) {
            s.startupConnectTold = true;
            boolean ok = s.lastConnectOk;
            s.ui.post(() -> l.onConnect(ok));
        }
    }

    static boolean startPtt() {
        TalkService s = inst;
        return s != null && s.beginRecord();
    }

    static void stopPtt() {
        TalkService s = inst;
        if (s != null) s.finishRecord(true);
    }

    static void cancelPtt() {
        TalkService s = inst;
        if (s != null) s.finishRecord(false);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        running = true;
        AppLog.init(this);
        sp = Prefs.of(this);
        qnx = new QnxPlayer(sp);
        catalog = new SoundCatalog(this);
        events = new EventSounds(this);
        music = new MusicStore();
        applyMigratedKeys(catalog.takeMigratedKeys());
        startForegroundNotification();
        startHttp();
        if (sp.getBoolean("lan_upload", false)) startUploadHttp();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "talker:ptt");
            wakeLock.setReferenceCounted(false);
        }
        catalog.ensurePublicDirs();
        if (sp.getBoolean("show_ball", false)) showBall();
        swc = new SwcClient(this, this);
        swc.start();
        log("后台服务已启动");
        io.execute(() -> {
            try {
                qnx.ensure();
                ui.post(() -> {
                    log("QNX 已连接 " + Prefs.qnxIp(sp));
                    reportConnect(true, false);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    log("QNX 暂未连上：" + e.getMessage());
                    reportConnect(false, false);
                });
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String act = intent.getAction();
            if ("SHOW_BALL".equals(act)) showBall();
            else if ("HIDE_BALL".equals(act)) hideBall();
            else if ("REFRESH_BALL".equals(act)) applyBallLook();
            else if ("RELOAD".equals(act)) {
                catalog.reload();
                events = new EventSounds(this);
            } else if ("RESTART_UPLOAD".equals(act) || "START_UPLOAD".equals(act)) {
                if (sp.getBoolean("lan_upload", false)) startUploadHttp();
                else stopUploadHttp();
            } else if ("STOP_UPLOAD".equals(act)) {
                stopUploadHttp();
            } else if ("PREVIEW".equals(act)) {
                preview(intent.getStringExtra("key"), intent.getBooleanExtra("cabin", true),
                        intent.getStringExtra("label"));
            } else if ("STOP_PREVIEW".equals(act)) {
                stopPreview("停止试听");
            } else if ("BACKUP_LIBRARY".equals(act)) {
                backupLibrary();
            } else if ("SCAN_FACTORY".equals(act)) {
                scanFactory(intent.getBooleanExtra("force", false));
            } else if ("PREVIEW_FACTORY".equals(act)) {
                previewFactory(intent.getStringExtra("id"), intent.getBooleanExtra("cabin", false));
            } else if ("PLAY_QUICK".equals(act)) {
                playQuick(intent.getStringExtra("key"), intent.getIntExtra("count", 1),
                        intent.getStringExtra("label"));
            } else if ("SET_LOCK".equals(act)) {
                setLockSound(intent.getStringExtra("key"), intent.getStringExtra("label"));
            } else if ("RESTORE_LOCK".equals(act)) {
                restoreLockSound();
            } else if ("MUSIC_PLAY".equals(act)) {
                playMusic(intent.getStringExtra("path"), intent.getIntExtra("offset", 0),
                        intent.getBooleanExtra("cabin", false));
            } else if ("MUSIC_TOGGLE".equals(act)) {
                toggleMusic();
            } else if ("MUSIC_STOP".equals(act)) {
                stopMusic("手动停止歌曲");
            } else if ("MUSIC_NEXT".equals(act)) {
                skipMusic(1);
            } else if ("MUSIC_PREV".equals(act)) {
                skipMusic(-1);
            } else if ("MUSIC_SEEK".equals(act)) {
                seekMusic(intent.getIntExtra("offset", 0));
            } else if ("MUSIC_RELOAD".equals(act)) {
                notifyMusic();
            }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        inst = null;
        haltMusic("服务停止", false);
        hideBall();
        AppLog.clear();
        if (http != null) http.stop();
        if (uploadHttp != null) uploadHttp.stop();
        if (swc != null) swc.stop();
        qnx.close();
        io.shutdownNow();
        stopInPlayer();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public byte[] currentWav() {
        return currentWavFile != null ? null : currentWav;
    }

    @Override
    public File currentWavFile() {
        return currentWavFile;
    }

    boolean beginRecord() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(this::beginRecord);
            return true;
        }
        if (musicBusy()) haltMusic("开始喊话", true);
        if (playing) stopPlay("播放中重新开录");
        if (recorder != null) return true;
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != 0) {
            setHint("无录音权限");
            emit("failed", "无录音权限");
            return false;
        }
        recorder = new Recorder(this);
        if (!recorder.start()) {
            recorder = null;
            setHint("麦克风被占用");
            emit("failed", "麦克风被占用");
            return false;
        }
        recording = true;
        if (wakeLock != null) wakeLock.acquire(60000L);
        setHint("正在录音");
        emit("recording", "正在录音，松手播放");
        int limit = Prefs.recLimitSec(sp);
        recLimitTask = () -> {
            if (recording) {
                log("录音达到 " + limit + " 秒，自动发送");
                finishRecord(true);
            }
        };
        ui.postDelayed(recLimitTask, limit * 1000L);
        return true;
    }

    void finishRecord(boolean play) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            ui.post(() -> finishRecord(play));
            return;
        }
        if (!recording) return;
        if (recLimitTask != null) {
            ui.removeCallbacks(recLimitTask);
            recLimitTask = null;
        }
        recording = false;
        Recorder rec = recorder;
        recorder = null;
        byte[] wav = rec == null ? null : rec.stop(Prefs.talkVol(sp));
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (wav == null || wav.length < 100) {
            setHint("按住说话");
            emit("failed", "录音太短");
            ui.postDelayed(() -> emit("idle", "按住说话"), 1200);
            return;
        }
        currentWav = wav;
        log("录音完成 " + Wav.describe(wav));
        if (play) playOut(wav);
        else {
            setHint("按住说话");
            emit("idle", "按住说话");
        }
    }

    void playOut(byte[] wav) {
        if (musicBusy()) haltMusic("开始车外播放", true);
        currentWavFile = null;
        currentWav = wav;
        long seq = talkSeq.incrementAndGet();
        playing = true;
        setHint("发送中");
        emit("sending", "正在发往车外");
        long timeoutMs = Math.min(45000L, Math.max(20000L, Wav.durationMs(wav) + 10000L));
        ui.postDelayed(() -> {
            if (seq == talkSeq.get() && playing) stopPlay("发送超时");
        }, timeoutMs);
        io.execute(() -> {
            boolean ok = qnx.play(wav, httpPort, seq, s -> s == talkSeq.get() && playing);
            ui.post(() -> {
                if (seq != talkSeq.get()) return;
                playing = false;
                setHint(ok ? "已播出" : "播放失败");
                emit(ok ? "done" : "failed", ok ? "车外已播出" : "播放失败，检查 QNX 连接");
                ui.postDelayed(() -> {
                    if (!recording) {
                        setHint("按住说话");
                        emit("idle", "按住说话");
                    }
                }, 1500);
            });
        });
    }

    void stopPlay(String reason) {
        if (musicBusy()) haltMusic(reason == null ? "停止播放" : reason, true);
        talkSeq.incrementAndGet();
        playing = false;
        log("停止播放：" + reason);
        io.execute(qnx::stopWave);
        setHint("按住说话");
        emit("idle", "按住说话");
    }

    void captureNoise() {
        io.execute(() -> {
            Recorder rec = new Recorder(this);
            if (!rec.start()) {
                ui.post(() -> log("采集风噪失败：麦克风不可用"));
                return;
            }
            ui.post(() -> log("正在采集风噪，请保持安静约 3 秒…"));
            try { Thread.sleep(3200); } catch (InterruptedException ignored) {}
            byte[] wav = rec.stopRaw();
            boolean ok = wav != null && NoiseProfile.capture(this, wav);
            ui.post(() -> log(ok ? "风噪样本已保存" : "风噪采集失败，请再试一次"));
        });
    }

    void testQnx() {
        io.execute(() -> {
            try {
                String r = qnx.probe();
                ui.post(() -> {
                    log("QNX 测试成功：" + QnxPlayer.oneLine(r, 180));
                    reportConnect(true, true);
                });
            } catch (Exception e) {
                ui.post(() -> {
                    log("QNX 测试失败：" + e.getMessage());
                    reportConnect(false, true);
                });
            }
        });
    }

    @Override
    public void onSignal(String id, int value, String raw, boolean snapshot) {
        ui.post(() -> handleSignal(id, value, raw, snapshot));
    }

    private void handleSignal(String id, int value, String raw, boolean snapshot) {
        if ("sys.other.keyevent_notify".equals(id) && sp.getBoolean("sw_vr", false)) {
            int[] kv = SwcClient.parseKeyEvent(raw);
            if (kv == null) return;
            int key = kv[0];
            int act = kv[1];
            if (key != 1005) return;
            if (act == 0 || act == 2) {
                if (!vrDown) {
                    vrDown = true;
                    beginRecord();
                }
            } else if (act == 1 || act == 3) {
                if (vrDown) {
                    vrDown = false;
                    finishRecord(true);
                }
            }
            return;
        }
        if ("car.basic.gear_status".equals(id)) {
            if (snapshot) {
                lastGear = value;
                return;
            }
            int ev = gearEvent(value);
            int prev = lastGear;
            lastGear = value;
            if (prev == 4 && value != 4) stopLoopOut();
            if (ev >= 0 && value != prev) fireEvent(ev);
            return;
        }
        if ("car.basic.door_status".equals(id)) {
            int[] doors = SwcClient.parseDoorStatus(raw);
            if (doors == null) return;
            if (snapshot) {
                for (int i = 0; i < lastDoor.length && i < doors.length; i++) lastDoor[i] = doors[i];
                return;
            }
            for (int i = 0; i < 4 && i < doors.length; i++) {
                if (doors[i] == 1 && lastDoor[i] == 0) fireEvent(i + 4);
            }
            for (int i = 4; i < 6 && i < doors.length; i++) {
                if (doors[i] == 1 && lastDoor[i] == 0) {
                    fireEvent(11);
                    break;
                }
            }
            for (int i = 0; i < lastDoor.length && i < doors.length; i++) lastDoor[i] = doors[i];
            return;
        }
        if ("car.basic.left_turn_light_status".equals(id)) {
            onTurn(true, value, snapshot);
            return;
        }
        if ("car.basic.right_turn_light_status".equals(id)) {
            onTurn(false, value, snapshot);
            return;
        }
        if ("car.basic.door_lock_status".equals(id)) {
            if (snapshot) {
                lastLock = value;
                return;
            }
            if (value == 1 && lastLock != 1) fireEvent(14);
            else if (value == 3 && lastLock != 3) fireEvent(13);
            lastLock = value;
            return;
        }
        if ("car.ev_info.charging_gun_conn_state".equals(id) || "car.ev_info.fast_charging_gun_conn_state".equals(id)) {
            boolean slow = id.contains("charging_gun") && !id.contains("fast");
            int prev = slow ? slowGun : fastGun;
            if (slow) slowGun = value;
            else fastGun = value;
            if (!snapshot && prev == 1 && value == 0) fireEvent(12);
        }
    }

    private void onTurn(boolean left, int value, boolean snapshot) {
        int prev = left ? lastLeftTurn : lastRightTurn;
        if (left) lastLeftTurn = value;
        else lastRightTurn = value;
        if (snapshot) return;
        int ev = left ? 8 : 9;
        if (value == 1 && prev != 1) fireEvent(ev);
        if (value != 1 && prev == 1) stopLoopOut();
        if (lastLeftTurn == 1 && lastRightTurn == 1 && value == 1) fireEvent(10);
    }

    private void fireEvent(int ev) {
        events = new EventSounds(this);
        String in = events.get(ev, EventSounds.IN);
        String out = events.get(ev, EventSounds.OUT);
        log("事件「" + EventSounds.NAMES[ev] + "」车内=" + EventSounds.displayName(in)
                + " / 车外=" + EventSounds.displayName(out));
        if (!in.isEmpty()) playIn(in);
        if (!out.isEmpty()) {
            try {
                byte[] wav = readPlayable(out);
                wav = withVol(wav);
                if (wav != null) playOut(wav);
            } catch (Exception e) {
                log("车外音效读取失败：" + e.getMessage());
            }
        }
    }

    void preview(String key, boolean cabin, String label) {
        if (key == null || key.isEmpty()) {
            log("试听失败：当前未绑定音效");
            return;
        }
        if (key.startsWith("factory:")) {
            previewFactory(key.substring(8), cabin);
            return;
        }
        catalog.reload();
        String name = label == null || label.isEmpty() ? EventSounds.displayName(key) : label;
        try {
            byte[] wav = readPlayable(key);
            wav = withVol(wav);
            if (wav == null || !Wav.isWav(wav)) {
                log("试听失败：读不到有效 WAV");
                return;
            }
            if (cabin) {
                if (musicBusy()) haltMusic("开始车内试听", true);
                stopInPlayer();
                if (playing) stopPlay("开始车内试听");
                playInBytes(wav);
                log("正在车内试听：" + name);
            } else {
                if (musicBusy()) haltMusic("开始车外试听", true);
                stopInPlayer();
                playOut(wav);
                log("正在车外试听：" + name + "（会从车外喇叭播出）");
            }
        } catch (Exception e) {
            log("试听失败：" + e.getMessage());
        }
    }

    void stopPreview(String reason) {
        stopInPlayer();
        if (musicBusy() && musicCabin) haltMusic(reason == null ? "停止试听" : reason, true);
        if (playing) stopPlay(reason == null ? "停止试听" : reason);
    }

    void playQuick(String key, int count, String label) {
        if (key == null || key.isEmpty()) {
            log("常用声音未设置");
            return;
        }
        final int times = count < 1 ? 1 : Math.min(10, count);
        final String name = label == null || label.isEmpty() ? "常用声音" : label;
        final String playKey = key;
        catalog.reload();
        if (musicBusy()) haltMusic("播放常用声音", true);
        stopInPlayer();
        io.execute(() -> {
            try {
                byte[] wav = readPlayable(playKey);
                wav = withVol(wav);
                if (wav == null || !Wav.isWav(wav)) {
                    ui.post(() -> log("常用声音读不到有效 WAV：" + name));
                    return;
                }
                byte[] play = wav;
                ui.post(() -> log("常用声音音量：" + Prefs.talkVolLabel(Prefs.talkVol(sp))));
                ui.post(() -> playOutTimes(play, times, name));
            } catch (Exception e) {
                ui.post(() -> log("常用声音播放失败：" + e.getMessage()));
            }
        });
    }

    private byte[] readPlayable(String key) throws Exception {
        if (key.startsWith("factory:")) {
            return factoryWavBytes(key.substring(8));
        }
        return catalog.read(key);
    }

    private byte[] withVol(byte[] wav) {
        return Wav.applyTalkVol(wav, Prefs.talkVol(sp));
    }

    void setLockSound(String key, String label) {
        if (key == null || key.isEmpty()) {
            log("请先选择锁车音");
            return;
        }
        final String playKey = key;
        final String name = label == null || label.isEmpty() ? "锁车音" : label;
        catalog.reload();
        io.execute(() -> {
            try {
                byte[] src = readPlayable(playKey);
                byte[] slot = LockSlot.build(TalkService.this, src);
                currentWav = slot;
                qnx.writeLockSlot(slot, httpPort);
                Prefs.setLock(sp, playKey, name);
                ui.post(() -> {
                    log("锁车音已写入音频模块：" + name + "。熄火并关好车门后锁车，会由车外喇叭播放。若仍是旧声音，请整车下电再上电。");
                    scanFactory(true);
                });
            } catch (Exception e) {
                ui.post(() -> log("设置锁车音失败：" + e.getMessage()));
            }
        });
    }

    void restoreLockSound() {
        io.execute(() -> {
            try {
                qnx.restoreLockSlot();
                Prefs.setLock(sp, "", "");
                ui.post(() -> {
                    log("锁车音已还原为原厂。若仍是替换后的声音，请整车下电再上电。");
                    scanFactory(true);
                });
            } catch (Exception e) {
                ui.post(() -> log("还原锁车音失败：" + e.getMessage()));
            }
        });
    }

    private void playOutTimes(byte[] wav, int times, String name) {
        currentWavFile = null;
        currentWav = wav;
        long seq = talkSeq.incrementAndGet();
        playing = true;
        setHint("发送中");
        emit("sending", times > 1 ? "正在连播 " + name : "正在播出 " + name);
        long one = Math.min(45000L, Math.max(8000L, Wav.durationMs(wav) + 8000L));
        long timeoutMs = Math.min(180000L, one * times + 5000L);
        ui.postDelayed(() -> {
            if (seq == talkSeq.get() && playing) stopPlay("发送超时");
        }, timeoutMs);
        io.execute(() -> {
            boolean ok = true;
            for (int i = 0; i < times; i++) {
                if (seq != talkSeq.get() || !playing) {
                    ok = false;
                    break;
                }
                final int n = i + 1;
                ui.post(() -> log("常用声音「" + name + "」第 " + n + "/" + times + " 次"));
                ok = qnx.play(wav, httpPort, seq, s -> s == talkSeq.get() && playing);
                if (!ok) break;
            }
            final boolean done = ok;
            ui.post(() -> {
                if (seq != talkSeq.get()) return;
                playing = false;
                setHint(done ? "已播出" : "播放失败");
                emit(done ? "done" : "failed", done ? "车外已播出" : "播放失败，检查 QNX 连接");
                ui.postDelayed(() -> {
                    if (!recording) {
                        setHint("按住说话");
                        emit("idle", "按住说话");
                    }
                }, 1500);
            });
        });
    }

    private void playIn(String key) {
        try {
            byte[] wav = readPlayable(key);
            if (wav == null) return;
            wav = withVol(wav);
            playInBytes(wav);
        } catch (Exception e) {
            log("车内音效播放失败：" + e.getMessage());
        }
    }

    private void playInBytes(byte[] wav) {
        try {
            if (wav == null) return;
            File tmp = new File(getCacheDir(), "event_in.wav");
            FileOutputStream fos = new FileOutputStream(tmp);
            fos.write(wav);
            fos.close();
            stopInPlayer();
            inPlayer = new MediaPlayer();
            inPlayer.setDataSource(tmp.getAbsolutePath());
            inPlayer.setOnCompletionListener(mp -> stopInPlayer());
            inPlayer.prepare();
            inPlayer.start();
        } catch (Exception e) {
            log("车内音效播放失败：" + e.getMessage());
        }
    }

    private void stopInPlayer() {
        if (inPlayer != null) {
            try { inPlayer.stop(); } catch (Exception ignored) {}
            try { inPlayer.release(); } catch (Exception ignored) {}
            inPlayer = null;
        }
    }

    private void stopLoopOut() {
        if (playing) stopPlay("循环事件结束");
    }

    private static int gearEvent(int v) {
        if (v == 0) return 1;
        if (v == 2) return 0;
        if (v == 3) return 2;
        if (v == 4) return 3;
        return -1;
    }

    void showBall() {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            log("没有悬浮窗权限，无法显示悬浮球");
            return;
        }
        if (ball != null) {
            applyBallLook();
            if (!ballAdded) {
                try {
                    wm.addView(ball, ballLp);
                    ballAdded = true;
                } catch (Exception e) {
                    log("显示悬浮球失败：" + e.getMessage());
                }
            }
            return;
        }
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        ball = new BallView(this);
        ball.applyLook(sp);
        ball.setState(BallView.IDLE);
        int type = Build.VERSION.SDK_INT >= 26
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
        ballLp = new WindowManager.LayoutParams(
                dp(108), dp(108), type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        BallLook.applySize(this, ballLp, sp);
        ballLp.gravity = Gravity.TOP | Gravity.START;
        ballLp.x = sp.getInt("ball_x", 40);
        ballLp.y = sp.getInt("ball_y", 180);
        ball.setOnTouchListener(this::onBallTouch);
        try {
            wm.addView(ball, ballLp);
            ballAdded = true;
        } catch (Exception e) {
            log("添加悬浮球失败：" + e.getMessage());
        }
    }

    void applyBallLook() {
        if (ball == null || ballLp == null) return;
        ball.applyLook(sp);
        BallLook.applySize(this, ballLp, sp);
        if (ballAdded && wm != null) {
            try { wm.updateViewLayout(ball, ballLp); } catch (Exception ignored) {}
        }
    }

    void hideBall() {
        if (ball != null) ball.stopAnim();
        if (ballAdded && wm != null && ball != null) {
            try { wm.removeView(ball); } catch (Exception ignored) {}
        }
        ballAdded = false;
    }

    private boolean onBallTouch(View v, MotionEvent e) {
        switch (e.getAction()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getRawX();
                downY = e.getRawY();
                startX = ballLp.x;
                startY = ballLp.y;
                dragging = false;
                beginRecord();
                return true;
            case MotionEvent.ACTION_MOVE:
                if (sp.getBoolean("ball_drag", true)) {
                    int dx = (int) (e.getRawX() - downX);
                    int dy = (int) (e.getRawY() - downY);
                    if (Math.abs(dx) + Math.abs(dy) > dp(12)) {
                        dragging = true;
                        if (recording) finishRecord(false);
                        ballLp.x = startX + dx;
                        ballLp.y = startY + dy;
                        try { wm.updateViewLayout(ball, ballLp); } catch (Exception ignored) {}
                    }
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    sp.edit().putInt("ball_x", ballLp.x).putInt("ball_y", ballLp.y).apply();
                    setHint("按住说话");
                } else {
                    finishRecord(true);
                }
                return true;
        }
        return false;
    }

    private void setHint(String text) {
        final String state;
        if ("正在录音".equals(text)) state = BallView.HOLD;
        else if ("发送中".equals(text)) state = BallView.SEND;
        else if ("已播出".equals(text)) state = BallView.DONE;
        else if ("播放失败".equals(text)) state = BallView.FAIL;
        else state = BallView.IDLE;
        ui.post(() -> {
            if (ball != null) ball.setState(state);
        });
    }

    boolean musicBusy() {
        return musicPlaying || musicLoading || musicPaused;
    }

    String musicPath() { return musicPath == null ? "" : musicPath; }
    String musicName() { return musicName == null ? "" : musicName; }
    String musicHint() { return musicHint == null ? "" : musicHint; }
    boolean musicPlaying() { return musicPlaying; }
    boolean musicPaused() { return musicPaused; }
    boolean musicLoading() { return musicLoading; }
    boolean musicCabin() { return musicCabin; }
    int musicDurationMs() { return musicDurationMs; }

    int musicPositionMs() {
        if (musicCabin && inPlayer != null && musicPlaying) {
            try { return inPlayer.getCurrentPosition(); } catch (Exception ignored) {}
        }
        if (!musicPlaying) return musicPauseMs;
        long pos = musicOffsetMs + (System.currentTimeMillis() - musicStartWall);
        if (musicDurationMs > 0 && pos > musicDurationMs) pos = musicDurationMs;
        return (int) Math.max(0L, pos);
    }

    void playMusic(String path, int offsetMs, boolean cabin) {
        if (music == null) music = new MusicStore();
        MusicStore.Track track = music.find(path);
        if (track == null) {
            log("歌曲不存在");
            musicHint = "歌曲不存在";
            notifyMusic();
            return;
        }
        if (playing) stopPlay("开始播放歌曲");
        stopInPlayer();
        if (recording) finishRecord(false);
        boolean stopOldWave = musicPlaying && !musicCabin;
        stopMusicTick();
        final long seq = musicSeq.incrementAndGet();
        if (stopOldWave) io.execute(qnx::stopWave);
        musicPath = track.path();
        musicName = track.name;
        musicCabin = cabin;
        musicPaused = false;
        musicPlaying = false;
        musicLoading = true;
        musicOffsetMs = Math.max(0, offsetMs);
        musicPauseMs = musicOffsetMs;
        musicDurationMs = (int) Math.max(0L, track.durationMs);
        musicHint = cabin ? "准备车内试听…" : "准备车外播放…";
        notifyMusic();
        holdMusicLock();
        io.execute(() -> prepareAndStartMusic(seq, track, musicOffsetMs, cabin));
    }

    void toggleMusic() {
        if (musicLoading) {
            stopMusic("取消准备");
            return;
        }
        if (musicPlaying) {
            pauseMusic();
            return;
        }
        if (musicPaused && musicPath != null && !musicPath.isEmpty()) {
            playMusic(musicPath, musicPauseMs, musicCabin);
            return;
        }
        java.util.List<MusicStore.Track> tracks = music.list();
        if (tracks.isEmpty()) {
            log("还没有导入歌曲");
            return;
        }
        playMusic(tracks.get(0).path(), 0, false);
    }

    void pauseMusic() {
        if (!musicPlaying && !musicLoading) return;
        int pos = musicPositionMs();
        boolean cabin = musicCabin;
        musicSeq.incrementAndGet();
        stopMusicTick();
        musicPlaying = false;
        musicLoading = false;
        musicPaused = true;
        musicPauseMs = pos;
        musicHint = "已暂停";
        currentWavFile = null;
        if (cabin) stopInPlayer();
        else io.execute(qnx::stopWave);
        releaseMusicLockIfIdle();
        log("歌曲已暂停：" + musicName + " " + Wav.clock(pos));
        notifyMusic();
    }

    void stopMusic(String reason) {
        haltMusic(reason, true);
    }

    void seekMusic(int offsetMs) {
        if (musicPath == null || musicPath.isEmpty()) return;
        int dur = musicDurationMs;
        int pos = Math.max(0, offsetMs);
        if (dur > 400) pos = Math.min(pos, dur - 200);
        if (musicPaused && !musicPlaying && !musicLoading) {
            musicPauseMs = pos;
            musicOffsetMs = pos;
            musicHint = "已暂停";
            notifyMusic();
            return;
        }
        playMusic(musicPath, pos, musicCabin);
    }

    void skipMusic(int dir) {
        java.util.List<MusicStore.Track> tracks = music.list();
        if (tracks.isEmpty()) return;
        if (dir < 0 && musicPositionMs() > 3000) {
            playMusic(musicPath, 0, musicCabin);
            return;
        }
        int ix = music.indexOf(musicPath);
        if (ix < 0) ix = 0;
        else {
            ix += dir;
            if (ix < 0) ix = tracks.size() - 1;
            if (ix >= tracks.size()) ix = 0;
        }
        playMusic(tracks.get(ix).path(), 0, musicCabin);
    }

    private void prepareAndStartMusic(long seq, MusicStore.Track track, int offsetMs, boolean cabin) {
        try {
            if (seq != musicSeq.get()) return;
            ui.post(() -> {
                if (seq != musicSeq.get()) return;
                musicHint = "正在解码…";
                notifyMusic();
            });
            File wav = music.prepareWav(track);
            if (seq != musicSeq.get()) return;
            long dur = Wav.durationMs(wav);
            if (dur <= 0) dur = track.durationMs;
            musicDurationMs = (int) Math.max(0L, dur);
            int start = offsetMs;
            if (musicDurationMs > 400) start = Math.min(start, musicDurationMs - 200);
            File play = music.playFile();
            Wav.writePlayFile(wav, play, start, Prefs.talkVol(sp));
            if (seq != musicSeq.get()) return;
            final int startedAt = start;
            if (cabin) {
                ui.post(() -> startCabinMusic(seq, play, startedAt));
                return;
            }
            currentWavFile = play;
            currentWav = null;
            ui.post(() -> {
                if (seq != musicSeq.get()) return;
                musicHint = "正在传到车外…";
                notifyMusic();
            });
            boolean ok = qnx.playMusic(play, httpPort, 100, seq, s -> s == musicSeq.get());
            ui.post(() -> {
                if (seq != musicSeq.get()) return;
                musicLoading = false;
                if (!ok) {
                    musicPlaying = false;
                    musicPaused = false;
                    currentWavFile = null;
                    musicHint = "车外播放失败";
                    releaseMusicLockIfIdle();
                    log("歌曲车外播放失败：" + track.name);
                    notifyMusic();
                    return;
                }
                musicPlaying = true;
                musicPaused = false;
                musicOffsetMs = startedAt;
                musicPauseMs = startedAt;
                musicStartWall = System.currentTimeMillis();
                musicHint = "正在车外播放";
                log("歌曲已从车外播出：" + track.name + " 从 " + Wav.clock(startedAt));
                startMusicTick();
                notifyMusic();
            });
        } catch (Exception e) {
            ui.post(() -> {
                if (seq != musicSeq.get()) return;
                musicLoading = false;
                musicPlaying = false;
                musicPaused = false;
                currentWavFile = null;
                musicHint = e.getMessage() == null ? "播放失败" : e.getMessage();
                releaseMusicLockIfIdle();
                log("歌曲播放失败：" + musicHint);
                notifyMusic();
            });
        }
    }

    private void startCabinMusic(long seq, File play, int startedAt) {
        if (seq != musicSeq.get()) return;
        try {
            stopInPlayer();
            inPlayer = new MediaPlayer();
            inPlayer.setDataSource(play.getAbsolutePath());
            inPlayer.setOnCompletionListener(mp -> {
                if (seq == musicSeq.get()) onMusicEnded();
            });
            inPlayer.prepare();
            if (startedAt > 0) inPlayer.seekTo(startedAt);
            inPlayer.start();
            musicLoading = false;
            musicPlaying = true;
            musicPaused = false;
            musicOffsetMs = startedAt;
            musicPauseMs = startedAt;
            musicStartWall = System.currentTimeMillis();
            musicHint = "正在车内试听";
            log("正在车内试听歌曲：" + musicName);
            startMusicTick();
            notifyMusic();
        } catch (Exception e) {
            musicLoading = false;
            musicPlaying = false;
            musicHint = "车内试听失败";
            releaseMusicLockIfIdle();
            log("歌曲车内试听失败：" + e.getMessage());
            notifyMusic();
        }
    }

    private void startMusicTick() {
        stopMusicTick();
        musicTick = new Runnable() {
            @Override public void run() {
                if (!musicPlaying) return;
                notifyMusic();
                int pos = musicPositionMs();
                int dur = musicDurationMs;
                if (!musicCabin && dur > 0 && pos >= dur - 150) {
                    onMusicEnded();
                    return;
                }
                ui.postDelayed(this, 300);
            }
        };
        ui.postDelayed(musicTick, 300);
    }

    private void stopMusicTick() {
        if (musicTick != null) {
            ui.removeCallbacks(musicTick);
            musicTick = null;
        }
    }

    private void onMusicEnded() {
        java.util.List<MusicStore.Track> tracks = music.list();
        int ix = music.indexOf(musicPath);
        boolean cabin = musicCabin;
        if (ix >= 0 && ix + 1 < tracks.size()) {
            playMusic(tracks.get(ix + 1).path(), 0, cabin);
            return;
        }
        haltMusic("歌曲播放结束", true);
        musicHint = "播放结束";
        notifyMusic();
    }

    private void haltMusic(String reason, boolean stopWave) {
        boolean wasOut = musicPlaying && !musicCabin;
        boolean wasBusy = musicBusy();
        musicSeq.incrementAndGet();
        stopMusicTick();
        musicPlaying = false;
        musicLoading = false;
        musicPaused = false;
        musicPauseMs = 0;
        musicOffsetMs = 0;
        currentWavFile = null;
        if (musicCabin) stopInPlayer();
        musicCabin = false;
        if (wasBusy) {
            musicHint = reason == null ? "" : reason;
            log("停止歌曲：" + (reason == null ? "" : reason));
        }
        if (stopWave && wasOut) io.execute(qnx::stopWave);
        releaseMusicLockIfIdle();
        notifyMusic();
    }

    private void holdMusicLock() {
        if (wakeLock != null && !wakeLock.isHeld()) {
            long hold = Math.max(120000L, musicDurationMs + 120000L);
            wakeLock.acquire(hold);
        }
    }

    private void releaseMusicLockIfIdle() {
        if (recording) return;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
    }

    private void notifyMusic() {
        UiListener l = uiListener;
        if (l != null) ui.post(l::onMusicChanged);
    }

    private void startHttp() {
        for (int p = 18100; p < 18120; p++) {
            try {
                TinyHttp h = new TinyHttp(p, this);
                h.start();
                http = h;
                httpPort = p;
                return;
            } catch (Exception ignored) {
            }
        }
        log("本机 HTTP 启动失败，车外播放会不可用");
    }

    private void stopUploadHttp() {
        if (uploadHttp != null) {
            uploadHttp.stop();
            uploadHttp = null;
        }
        uploadPort = -1;
        log("局域网文件传输已关闭");
    }

    private void startUploadHttp() {
        if (uploadHttp != null) {
            uploadHttp.stop();
            uploadHttp = null;
            uploadPort = -1;
        }
        UploadHttp server = new UploadHttp(new UploadHttp.Host() {
            @Override public SoundCatalog catalog() { return catalog; }
            @Override public MusicStore music() {
                if (music == null) music = new MusicStore();
                return music;
            }
            @Override public File uploadDir() { return catalog.uploadDir(); }
            @Override public File cacheDir() { return catalog.cacheDir(); }
            @Override public String freeSpaceText() { return catalog.freeSpaceText(); }
            @Override public String factoryJson() { return TalkService.this.factoryJson(); }
            @Override public void onImported(String message) {
                catalog.reload();
                ui.post(() -> {
                    log(message);
                    UiListener l = uiListener;
                    if (l != null) {
                        l.onLibraryChanged();
                        l.onMusicChanged();
                    }
                    if (musicPath != null && !musicPath.isEmpty() && !new File(musicPath).isFile()) {
                        haltMusic("歌曲已移动或删除", true);
                    }
                });
            }
            @Override public String debugDump() { return TalkService.this.debugDump(); }
            @Override public String logText() { return AppLog.readAll(); }
            @Override public String factoryIndex() { return TalkService.this.factoryIndex(); }
            @Override public byte[] factoryWav(String id) { return TalkService.this.factoryWavBytes(id); }
        });
        if (server.start()) {
            uploadHttp = server;
            uploadPort = server.port();
            uploadStartNote = portCheckText(uploadPort);
            log("上传服务已开启：" + uploadUrlsText() + "；" + uploadStartNote);
        } else {
            uploadStartNote = "端口检查：80、8080、8888、58888、18080、28080 都被占用，上传服务没有启动";
            log(uploadStartNote);
        }
    }

    private String portCheckText(int used) {
        StringBuilder sb = new StringBuilder("端口检查：");
        for (int p : UploadHttp.PORTS) {
            if (p == used) {
                sb.append(p).append(" 可用并已使用");
                break;
            }
            sb.append(p).append(" 被占用，");
        }
        return sb.toString();
    }

    int uploadPort() {
        return uploadPort;
    }

    String uploadStartNote() {
        if (uploadPort <= 0) {
            return uploadStartNote == null || uploadStartNote.isEmpty()
                    ? "上传服务未启动" : uploadStartNote;
        }
        return uploadStartNote == null || uploadStartNote.isEmpty()
                ? ("当前端口 " + uploadPort) : uploadStartNote;
    }

    String factoryStatus() {
        return factoryStatus;
    }

    java.util.List<FactorySounds.Item> factoryItems() {
        return factoryItems;
    }

    File factoryDir() {
        File dir = getExternalFilesDir(null);
        if (dir == null) dir = getFilesDir();
        File out = new File(dir, "factory");
        if (!out.exists()) out.mkdirs();
        return out;
    }

    void backupLibrary() {
        io.execute(() -> {
            try {
                if (factoryItems == null || factoryItems.isEmpty()) pullAllFactory();
                catalog.ensurePublicDirs();
                File bak = new File(catalog.backupDir(), "factory");
                if (!bak.exists()) bak.mkdirs();
                int n = 0;
                java.util.List<FactorySounds.Item> items = factoryItems;
                if (items != null) {
                    for (FactorySounds.Item item : items) {
                        File src = factoryWav(item.id);
                        if (src == null || !src.exists()) {
                            try {
                                if (item.exists) {
                                    saveFactoryWav(item, qnx.pullFactory(item.path));
                                    src = factoryWav(item.id);
                                }
                            } catch (Exception ignored) {
                            }
                        }
                        if (src == null || !src.exists()) continue;
                        File dest = new File(bak, item.id + ".wav");
                        copyPlain(src, dest);
                        n++;
                    }
                }
                events.backupNow();
                String msg = "已备份原厂音效 " + n + " 个，事件音效配置也已保存到 "
                        + catalog.backupDir().getAbsolutePath();
                log(msg);
                ui.post(() -> {
                    UiListener l = uiListener;
                    if (l != null) l.onLog(msg);
                });
            } catch (Exception e) {
                log("备份失败：" + e.getMessage());
            }
        });
    }

    private static void copyPlain(File from, File to) throws Exception {
        java.io.FileInputStream in = new java.io.FileInputStream(from);
        FileOutputStream out = new FileOutputStream(to);
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        out.close();
    }

    File factoryWav(String id) {
        FactorySounds.Item item = FactorySounds.find(factoryItems, id);
        if (item == null) return null;
        File f = FactorySounds.localFile(factoryDir(), item);
        return f.exists() ? f : null;
    }

    void scanFactory() {
        scanFactory(false);
    }

    void scanFactory(boolean force) {
        if (!force && factoryLoaded) return;
        if (!factoryBusy.compareAndSet(false, true)) return;
        if (force) factoryLoaded = false;
        if (factoryStatus == null || !factoryStatus.contains("成功拉取")) {
            factoryStatus = "正在从音频模块读取并拉取原厂音频…";
        }
        ui.post(() -> {
            UiListener l = uiListener;
            if (l != null) l.onLibraryChanged();
        });
        io.execute(() -> {
            try {
                pullAllFactory();
                factoryLoaded = true;
            } catch (Exception e) {
                factoryLoaded = false;
                factoryItems = FactorySounds.empty();
                factoryStatus = "读取原厂音效失败：" + e.getMessage();
                log(factoryStatus);
            } finally {
                factoryBusy.set(false);
            }
            ui.post(() -> {
                UiListener l = uiListener;
                if (l != null) l.onLibraryChanged();
            });
        });
    }

    synchronized void pullAllFactory() throws Exception {
        String raw = qnx.scanFactory();
        factoryItems = FactorySounds.parse(raw);
        int found = 0;
        int pulled = 0;
        File dir = factoryDir();
        for (FactorySounds.Item item : factoryItems) {
            if (!item.exists) continue;
            found++;
            File local = FactorySounds.localFile(dir, item);
            boolean primary = "lock".equals(item.id) || "charge".equals(item.id) || "boot".equals(item.id);
            if (!primary) {
                item.pulled = local.exists();
                item.localPath = local.exists() ? local.getAbsolutePath() : "";
                item.detail = local.exists()
                        ? "已拉取到车机 · " + local.length() + " 字节"
                        : "已发现，下载时再拉取 · " + item.path;
                if (local.exists()) pulled++;
                continue;
            }
            if (local.exists() && local.length() > 44) {
                item.pulled = true;
                item.localPath = local.getAbsolutePath();
                item.size = (int) local.length();
                item.detail = "已拉取到车机 · " + local.length() + " 字节";
                pulled++;
                continue;
            }
            try {
                saveFactoryWav(item, qnx.pullFactory(item.path));
                pulled++;
                log("已拉取原厂音频：" + item.name);
            } catch (Exception e) {
                item.pulled = local.exists();
                item.localPath = local.exists() ? local.getAbsolutePath() : "";
                item.detail = "文件存在，但拉取音频失败：" + e.getMessage();
                log("拉取原厂音频失败 " + item.name + "：" + e.getMessage());
            }
        }
        factoryStatus = found == 0
                ? "音频模块已连通，但没有读到原厂音效文件"
                : "读到 " + found + " 个原厂文件，成功拉取 " + pulled + " 个音频。可先试听，再决定是否替换。";
        log(factoryStatus);
    }

    private void saveFactoryWav(FactorySounds.Item item, byte[] wav) throws Exception {
        wav = Wav.normalize(wav);
        if (!Wav.isWav(wav)) throw new Exception("不是有效 WAV");
        File local = FactorySounds.localFile(factoryDir(), item);
        FileOutputStream fos = new FileOutputStream(local);
        fos.write(wav);
        fos.close();
        item.pulled = true;
        item.localPath = local.getAbsolutePath();
        item.size = wav.length;
        item.detail = "已拉取到车机 · " + Wav.describe(wav) + " · " + wav.length + " 字节";
    }

    void previewFactory(String id, boolean cabin) {
        FactorySounds.Item item = FactorySounds.find(factoryItems, id);
        if (item == null || !item.exists) {
            log("试听失败：还没有读到这个原厂音效");
            return;
        }
        io.execute(() -> {
            try {
                File local = FactorySounds.localFile(factoryDir(), item);
                byte[] wav = local.exists() ? SoundCatalog.readFile(local) : qnx.pullFactory(item.path);
                wav = Wav.normalize(wav);
                if (!Wav.isWav(wav)) throw new Exception("原厂音频无效");
                if (!local.exists()) {
                    FileOutputStream fos = new FileOutputStream(local);
                    fos.write(wav);
                    fos.close();
                }
                byte[] play = withVol(wav);
                ui.post(() -> {
                    if (cabin) {
                        if (musicBusy()) haltMusic("开始原厂车内试听", true);
                        stopInPlayer();
                        if (playing) stopPlay("开始原厂车内试听");
                        playInBytes(play);
                        log("正在车内试听原厂" + item.name);
                    } else {
                        stopInPlayer();
                        playOut(play);
                        log("正在车外试听原厂" + item.name + "（会从车外喇叭播出）");
                    }
                });
            } catch (Exception e) {
                log("原厂试听失败，改走模块直接播放：" + e.getMessage());
                if (!cabin) {
                    if (musicBusy()) haltMusic("原厂车外试听", true);
                    boolean ok = qnx.playFactory(item.path);
                    log(ok ? "原厂" + item.name + "试听结束" : "原厂" + item.name + "试听失败");
                }
            }
        });
    }

    String factoryIndex() {
        scanFactory();
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html><head><meta charset='utf-8'>");
        sb.append("<meta http-equiv='refresh' content='4'>");
        sb.append("<title>原车音频</title></head><body>");
        sb.append("<h2>原车音频</h2><p>").append(escHtml(factoryStatus)).append("</p>");
        sb.append("<p>本页会自动刷新。拉取在后台进行，不会一直卡住。</p><ul>");
        java.util.List<FactorySounds.Item> items = factoryItems;
        if (items != null) {
            for (FactorySounds.Item item : items) {
                sb.append("<li>").append(escHtml(item.name)).append(" · ").append(escHtml(item.detail));
                if (item.exists) {
                    sb.append(" · <a href='/factory/").append(item.id).append(".wav'>下载 ")
                            .append(item.id).append(".wav</a>");
                }
                sb.append("</li>");
            }
        }
        sb.append("</ul><p><a href='/debug'>诊断信息</a></p></body></html>");
        return sb.toString();
    }

    String factoryJson() {
        scanFactory();
        StringBuilder sb = new StringBuilder();
        sb.append("{\"status\":\"").append(escJson(factoryStatus)).append("\",\"items\":[");
        java.util.List<FactorySounds.Item> items = factoryItems;
        boolean first = true;
        if (items != null) {
            for (FactorySounds.Item item : items) {
                if (!first) sb.append(',');
                first = false;
                sb.append("{\"id\":\"").append(escJson(item.id)).append("\",\"name\":\"")
                        .append(escJson(item.name)).append("\",\"detail\":\"").append(escJson(item.detail))
                        .append("\",\"exists\":").append(item.exists)
                        .append(",\"pulled\":").append(item.pulled).append('}');
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    private static String escJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "");
    }

    byte[] factoryWavBytes(String id) {
        try {
            File f = factoryWav(id);
            if (f != null) return SoundCatalog.readFile(f);
            FactorySounds.Item item = FactorySounds.find(factoryItems, id);
            if (item == null || !item.exists) return null;
            saveFactoryWav(item, qnx.pullFactory(item.path));
            f = factoryWav(id);
            return f == null ? null : SoundCatalog.readFile(f);
        } catch (Exception e) {
            log("下载原厂音频失败：" + e.getMessage());
            return null;
        }
    }

    private static String escHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    boolean uploadRunning() {
        return uploadPort > 0;
    }

    String uploadUrl(String iface) {
        if (uploadPort <= 0) return null;
        return UploadHttp.urlForIface(iface, uploadPort);
    }

    String uploadUrlsText() {
        if (!sp.getBoolean("lan_upload", false)) return "局域网文件传输已关闭";
        if (uploadPort <= 0) return "上传服务未启动";
        StringBuilder sb = new StringBuilder();
        for (String url : UploadHttp.localUrls(uploadPort)) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(url);
        }
        return sb.toString();
    }

    private void startForegroundNotification() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel("talker") == null) {
                nm.createNotificationChannel(new NotificationChannel("talker", "喊话器", NotificationManager.IMPORTANCE_LOW));
            }
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), 0);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "talker")
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("喊话器正在运行")
                .setContentText("按住说话，松手从车外播出")
                .setContentIntent(pi)
                .setOngoing(true);
        try {
            startForeground(1001, b.build());
        } catch (Exception e) {
            Log.i("TalkSvc", "前台通知失败: " + e);
        }
    }

    private void emit(String state, String hint) {
        UiListener l = uiListener;
        if (l != null) l.onTalkState(state, hint);
    }

    private void reportConnect(boolean ok, boolean manual) {
        lastConnectOk = ok;
        if (!manual && startupConnectTold) return;
        if (!manual) startupConnectTold = true;
        UiListener l = uiListener;
        if (l != null) l.onConnect(ok);
    }

    private void log(String line) {
        Log.i("TalkSvc", line);
        AppLog.write(line);
        UiListener l = uiListener;
        if (l != null) ui.post(() -> l.onLog(line));
    }

    String debugDump() {
        StringBuilder sb = new StringBuilder();
        sb.append("喊话器诊断\n");
        sb.append("时间：").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.CHINA).format(new java.util.Date())).append('\n');
        try {
            sb.append("版本：").append(getPackageManager().getPackageInfo(getPackageName(), 0).versionName).append('\n');
        } catch (Exception ignored) {
        }
        sb.append("包名：").append(getPackageName()).append('\n');
        sb.append("QNX：").append(Prefs.qnxIp(sp)).append(':').append(Prefs.qnxPort(sp)).append('\n');
        sb.append('\n').append("【上传地址】\n").append(uploadUrlsText()).append('\n');
        sb.append('\n').append("【全部网卡】\n").append(allIfaces()).append('\n');

        events = new EventSounds(this);
        sb.append("【本软件事件音效绑定】\n");
        sb.append("说明：这里的未绑定只表示喊话器没有额外叠加声音，不代表原车没有提示音。\n");
        sb.append("已绑定 ").append(events.boundCount()).append(" 项\n");
        for (int i = 0; i < EventSounds.TOTAL; i++) {
            sb.append(EventSounds.NAMES[i])
                    .append("  车内=").append(EventSounds.displayName(events.get(i, EventSounds.IN)))
                    .append("  车外=").append(EventSounds.displayName(events.get(i, EventSounds.OUT)))
                    .append('\n');
        }

        sb.append('\n').append("【旧版猛虫喊话器配置】\n");
        sb.append(readOldEvents()).append('\n');

        sb.append('\n').append("【原厂音效状态】\n");
        sb.append(factoryStatus).append('\n');
        scanFactory();
        java.util.List<FactorySounds.Item> items = factoryItems;
        if (items != null) {
            for (FactorySounds.Item item : items) {
                sb.append(item.name).append("  ").append(item.exists ? "读到" : "未读到")
                        .append("  ").append(item.pulled ? "已拉取" : "未拉取")
                        .append("  ").append(item.path)
                        .append("  ").append(item.detail).append('\n');
                if (item.exists) {
                    sb.append("  下载：/factory/").append(item.id).append(".wav\n");
                }
            }
        }
        sb.append("原厂拉取在后台进行。若这里还是“正在读取”，请等几秒后刷新本页。\n");
        sb.append("下载原车 WAV 请打开 /factory ，连同本页文字一起发给开发者。\n");

        sb.append('\n').append("【本地音效】\n");
        catalog.reload();
        if (catalog.isEmpty()) sb.append("没有本地导入音效\n");
        for (SoundCatalog.Sound s : catalog.all()) {
            sb.append(s.group).append(" · ").append(s.name).append('\n');
        }

        sb.append('\n').append("【运行日志】\n").append(AppLog.readAll());
        AppLog.write("已生成诊断信息");
        return sb.toString();
    }

    private void applyMigratedKeys(java.util.List<String[]> pairs) {
        if (pairs == null || pairs.isEmpty()) return;
        for (String[] pair : pairs) {
            if (pair == null || pair.length < 2) continue;
            events.replaceKey(pair[0], pair[1]);
            String name = pair[1];
            int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
            if (slash >= 0) name = name.substring(slash + 1);
            name = name.replaceFirst("(?i)\\.wav$", "");
            QuickSounds.replaceKey(sp, pair[0], pair[1], name);
            if (pair[0].equals(Prefs.lockKey(sp))) Prefs.setLock(sp, pair[1], name);
        }
        events = new EventSounds(this);
    }

    private String readOldEvents() {
        File[] candidates = new File[]{
                new File("/sdcard/Android/data/com.b26.outward.talk/files/eventsounds.json"),
                new File("/storage/emulated/0/Android/data/com.b26.outward.talk/files/eventsounds.json")
        };
        for (File f : candidates) {
            try {
                if (!f.exists()) continue;
                String json = new String(SoundCatalog.readFile(f), "UTF-8");
                return "读到旧版文件：" + f.getAbsolutePath() + "\n" + json;
            } catch (Exception e) {
                return "发现旧版文件但读取失败：" + f.getAbsolutePath() + "  " + e.getMessage();
            }
        }
        return "没有读到旧版 eventsounds.json。可能没装过旧版，或系统不允许读取其他应用目录。";
    }

    private static String allIfaces() {
        StringBuilder sb = new StringBuilder();
        try {
            java.util.Enumeration<java.net.NetworkInterface> ifs = java.net.NetworkInterface.getNetworkInterfaces();
            while (ifs.hasMoreElements()) {
                java.net.NetworkInterface nif = ifs.nextElement();
                sb.append(nif.getName()).append(nif.isUp() ? " up" : " down");
                java.util.Enumeration<java.net.InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    java.net.InetAddress a = addrs.nextElement();
                    if (a instanceof java.net.Inet4Address) sb.append("  ").append(a.getHostAddress());
                }
                sb.append('\n');
            }
        } catch (Exception e) {
            sb.append("列举网卡失败：").append(e.getMessage()).append('\n');
        }
        return sb.toString();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
