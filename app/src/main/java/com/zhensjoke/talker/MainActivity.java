package com.zhensjoke.talker;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.provider.OpenableColumns;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements TalkService.UiListener {
    private static final int REQ_PERM = 11;
    private static final int REQ_OVERLAY = 12;
    private static final int REQ_IMPORT = 13;
    private static final int REQ_MUSIC = 14;

    private SharedPreferences sp;
    private SoundCatalog catalog;
    private EventSounds events;
    private MusicStore musicStore;

    private LinearLayout root;
    private LinearLayout pageTalk;
    private LinearLayout pageEvents;
    private LinearLayout pageLibrary;
    private LinearLayout pageMusic;
    private LinearLayout pageSettings;
    private LinearLayout musicList;
    private TextView musicNow;
    private TextView musicTime;
    private TextView musicHintView;
    private SeekBar musicSeek;
    private Button musicToggleBtn;
    private boolean musicSeeking;
    private String lastMusicPath = "";
    private Button talkBtn;
    private LinearLayout quickBox;
    private Button[] quickBtns;
    private TextView statusView;
    private TextView logDialogView;
    private TextView volLabel;
    private LinearLayout volBar;
    private boolean pttDown;
    private View currentPage;
    private int libraryTab;
    private Runnable pickerFill;
    private static final String[] SOUND_TABS = {"原车音效", "软件自带", "用户导入"};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AppLog.init(this);
        AppLog.write("主界面打开");
        sp = Prefs.of(this);
        catalog = new SoundCatalog(this);
        events = new EventSounds(this);
        musicStore = new MusicStore();
        catalog.ensurePublicDirs();
        applyMigratedKeys(catalog.takeMigratedKeys());
        buildUi();
        requestNeededPermissions();
        startTalkService();
    }

    @Override
    protected void onResume() {
        super.onResume();
        TalkService.setUiListener(this);
        catalog.reload();
        events = new EventSounds(this);
        refreshEvents();
        refreshLibrary();
        refreshQuick();
        refreshMusicPage();
        scanFactoryIfNeeded();
    }

    @Override
    protected void onPause() {
        stopPreviewQuiet();
        TalkService.setUiListener(null);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) AppLog.clear();
        super.onDestroy();
    }

    @Override
    public void onTalkState(String state, String hint) {
        if (statusView != null) statusView.setText(hint);
        if (talkBtn == null) return;
        if ("recording".equals(state)) talkBtn.setText("正在录音\n松手播放");
        else if ("sending".equals(state)) talkBtn.setText("发送中…");
        else if ("done".equals(state)) talkBtn.setText("已播出");
        else if ("failed".equals(state)) talkBtn.setText("失败\n再试一次");
        else talkBtn.setText("按住说话");
    }

    @Override
    public void onLibraryChanged() {
        try {
            catalog.reload();
            refreshLibrary();
            refreshQuick();
            refreshMusicPage();
            if (pickerFill != null) pickerFill.run();
        } catch (Exception e) {
            AppLog.write("刷新音效库失败：" + e.getMessage());
        }
    }

    @Override
    public void onLog(String line) {
        if (logDialogView != null) logDialogView.setText(AppLog.readAll());
    }

    @Override
    public void onConnect(boolean ok) {
        if (ok) toast("喇叭连接正常");
        else Toast.makeText(this, "喇叭连接异常", Toast.LENGTH_LONG).show();
    }

    @Override
    public void onMusicChanged() {
        String path = TalkService.inst == null ? "" : TalkService.inst.musicPath();
        if (path == null) path = "";
        if (!path.equals(lastMusicPath)) {
            lastMusicPath = path;
            refreshMusicPage();
            return;
        }
        updateMusicControls();
    }

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0B1118"));
        root.setPadding(dp(18), dp(12), dp(18), dp(12));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("喊话器", 32, Color.WHITE, true);
        top.addView(title);
        top.addView(text("   车机版", 20, Color.parseColor("#7F93A8"), false));
        top.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        statusView = text("按住说话", 22, Color.parseColor("#A8D5A2"), true);
        top.addView(statusView);
        root.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setPadding(0, dp(10), 0, dp(10));
        nav.addView(navBtn("喊话", v -> showPage(pageTalk)), navLp());
        nav.addView(navBtn("事件音效", v -> openEventsPage()), navLp());
        nav.addView(navBtn("音效库", v -> showPage(pageLibrary)), navLp());
        nav.addView(navBtn("音乐", v -> showPage(pageMusic)), navLp());
        nav.addView(navBtn("设置", v -> showPage(pageSettings)), navLp());
        root.addView(nav);

        pageTalk = buildTalkPage();
        pageEvents = new LinearLayout(this);
        pageLibrary = new LinearLayout(this);
        pageMusic = buildMusicPage();
        pageSettings = new LinearLayout(this);
        pageEvents.setOrientation(LinearLayout.VERTICAL);
        pageLibrary.setOrientation(LinearLayout.VERTICAL);
        pageSettings.setOrientation(LinearLayout.VERTICAL);

        root.addView(pageTalk, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(pageEvents, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(pageLibrary, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(pageMusic, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(pageSettings, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(buildVolBar());
        setContentView(root);
        currentPage = pageTalk;
        showPage(pageTalk);
        refreshEvents();
        refreshLibrary();
        refreshSettings();
    }

    private LinearLayout buildTalkPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackground(cardBg());
        left.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.92f);
        leftLp.rightMargin = dp(14);
        page.addView(left, leftLp);

        talkBtn = new Button(this);
        talkBtn.setText("按住说话");
        talkBtn.setAllCaps(false);
        talkBtn.setTextColor(Color.WHITE);
        talkBtn.setTextSize(28);
        talkBtn.setTypeface(Typeface.DEFAULT_BOLD);
        talkBtn.setStateListAnimator(null);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Color.parseColor("#1E8E3E"));
        talkBtn.setBackground(circle);
        talkBtn.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN) {
                pttDown = true;
                talkBtn.setText("正在录音\n松手播放");
                talkBtn.getBackground().setAlpha(180);
                if (!TalkService.startPtt()) {
                    startTalkService();
                    TalkService.startPtt();
                }
                return true;
            }
            if (e.getAction() == MotionEvent.ACTION_UP || e.getAction() == MotionEvent.ACTION_CANCEL) {
                if (pttDown) {
                    pttDown = false;
                    talkBtn.getBackground().setAlpha(255);
                    TalkService.stopPtt();
                }
                return true;
            }
            return true;
        });
        LinearLayout talkWrap = new LinearLayout(this);
        talkWrap.setGravity(Gravity.CENTER);
        left.addView(bigBtn("停止车外播放", "#8A4B2A", v -> {
            if (TalkService.inst != null) TalkService.inst.stopPlay("手动停止");
        }));
        talkWrap.addView(talkBtn, new LinearLayout.LayoutParams(dp(250), dp(250)));
        left.addView(talkWrap, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setBackground(cardBg());
        right.setPadding(dp(14), dp(12), dp(14), dp(12));
        right.addView(text("常用声音", 24, Color.WHITE, true));
        right.addView(text("未设置时点击即可选择声音和次数。设置后点击播放，长按修改。", 16, Color.parseColor("#A8B8C8"), false));
        quickBox = new LinearLayout(this);
        quickBox.setOrientation(LinearLayout.VERTICAL);
        quickBtns = new Button[QuickSounds.SLOTS];
        for (int r = 0; r < 2; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 5; c++) {
                final int slot = r * 5 + c;
                Button b = new Button(this);
                b.setAllCaps(false);
                b.setTextColor(Color.WHITE);
                b.setTextSize(22);
                b.setTypeface(Typeface.DEFAULT_BOLD);
                b.setPadding(dp(6), dp(8), dp(6), dp(8));
                b.setMinHeight(0);
                b.setMinimumHeight(0);
                b.setOnClickListener(v -> onQuickClick(slot));
                b.setOnLongClickListener(v -> {
                    editQuick(slot);
                    return true;
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                lp.setMargins(dp(5), dp(5), dp(5), dp(5));
                row.addView(b, lp);
                quickBtns[slot] = b;
            }
            quickBox.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        right.addView(quickBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        page.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.15f));
        refreshQuick();
        return page;
    }

    private void onQuickClick(int slot) {
        if (!QuickSounds.isSet(sp, slot)) {
            pickQuickSound(slot);
            return;
        }
        String key = QuickSounds.key(sp, slot);
        String name = quickDisplayName(slot);
        if (!quickStillExists(key)) {
            toast("这个声音已经不在了，请长按重新设置");
            return;
        }
        startTalkService();
        Intent i = new Intent(this, TalkService.class);
        i.setAction("PLAY_QUICK");
        i.putExtra("key", key);
        i.putExtra("count", QuickSounds.count(sp, slot));
        i.putExtra("label", name);
        startService(i);
        toast("正在车外播放：" + name);
    }

    private void editQuick(int slot) {
        catalog.reload();
        String current = QuickSounds.isSet(sp, slot) ? quickDisplayName(slot) : "尚未设置";
        String[] items = QuickSounds.isSet(sp, slot)
                ? new String[]{"更换音效", "播放次数：" + QuickSounds.count(sp, slot) + " 次", "试听一次", "清除设置"}
                : new String[]{"选择音效", "播放次数：" + QuickSounds.count(sp, slot) + " 次"};
        new AlertDialog.Builder(this)
                .setTitle("常用声音 " + (slot + 1) + "  ·  " + current)
                .setItems(items, (d, which) -> {
                    if (!QuickSounds.isSet(sp, slot)) {
                        if (which == 0) pickQuickSound(slot);
                        else pickQuickCount(slot);
                        return;
                    }
                    if (which == 0) pickQuickSound(slot);
                    else if (which == 1) pickQuickCount(slot);
                    else if (which == 2) previewQuick(slot);
                    else {
                        QuickSounds.clear(sp, slot);
                        refreshQuick();
                        toast("已清除常用声音 " + (slot + 1));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pickQuickSound(int slot) {
        catalog.reload();
        showCategoryPicker(
                "选择常用声音 " + (slot + 1),
                "先点顶部切换分类。每条都可以先试听车内或车外，确认后再点「选用」。",
                (key, name) -> {
                    QuickSounds.set(sp, slot, key, name, QuickSounds.count(sp, slot));
                    refreshQuick();
                    pickQuickCount(slot);
                });
    }

    private void pickQuickCount(int slot) {
        String[] items = new String[10];
        for (int i = 0; i < 10; i++) items[i] = (i + 1) + " 次";
        new AlertDialog.Builder(this)
                .setTitle("播放次数 · 常用声音 " + (slot + 1))
                .setItems(items, (d, which) -> {
                    if (!QuickSounds.isSet(sp, slot)) {
                        toast("请先选择音效");
                        pickQuickSound(slot);
                        return;
                    }
                    QuickSounds.set(sp, slot, QuickSounds.key(sp, slot), QuickSounds.name(sp, slot), which + 1);
                    refreshQuick();
                    toast("已设置：" + quickDisplayName(slot) + "，播放 " + (which + 1) + " 次");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void previewQuick(int slot) {
        if (!QuickSounds.isSet(sp, slot)) {
            toast("请先设置音效");
            return;
        }
        startTalkService();
        Intent i = new Intent(this, TalkService.class);
        i.setAction("PLAY_QUICK");
        i.putExtra("key", QuickSounds.key(sp, slot));
        i.putExtra("count", 1);
        i.putExtra("label", quickDisplayName(slot));
        startService(i);
        toast("正在车外试听一次");
    }

    private void refreshQuick() {
        if (quickBtns == null) return;
        for (int i = 0; i < quickBtns.length; i++) {
            Button b = quickBtns[i];
            if (b == null) continue;
            if (!QuickSounds.isSet(sp, i)) {
                b.setText("常用 " + (i + 1) + "\n点击设置");
                b.setBackground(round("#2A3848"));
            } else {
                b.setText(quickDisplayName(i) + "\n×" + QuickSounds.count(sp, i));
                b.setBackground(round("#2A6FB0"));
            }
        }
    }

    private String quickDisplayName(int slot) {
        String key = QuickSounds.key(sp, slot);
        if (key.startsWith("factory:")) {
            String id = key.substring(8);
            if (TalkService.inst != null) {
                FactorySounds.Item item = FactorySounds.find(TalkService.inst.factoryItems(), id);
                if (item != null) return item.name;
            }
        } else {
            for (SoundCatalog.Sound s : catalog.all()) {
                if (key.equals(s.bindKey())) return s.name;
            }
        }
        String saved = QuickSounds.name(sp, slot);
        return saved.isEmpty() ? "常用 " + (slot + 1) : saved.replace("原厂  ·  ", "").replace("本地导入  ·  ", "");
    }

    private boolean quickStillExists(String key) {
        if (key == null || key.isEmpty()) return false;
        if (key.startsWith("factory:")) {
            if (TalkService.inst == null) return true;
            FactorySounds.Item item = FactorySounds.find(TalkService.inst.factoryItems(), key.substring(8));
            return item != null && item.exists;
        }
        catalog.reload();
        for (SoundCatalog.Sound s : catalog.all()) {
            if (key.equals(s.bindKey())) return true;
        }
        try {
            return catalog.read(key) != null;
        } catch (Exception e) {
            return false;
        }
    }

    private void thickenSeek(SeekBar bar) {
        bar.setMinimumHeight(dp(64));
        bar.setPadding(dp(20), dp(22), dp(20), dp(22));
        GradientDrawable track = new GradientDrawable();
        track.setColor(Color.parseColor("#2A3848"));
        track.setCornerRadius(dp(12));
        GradientDrawable fill = new GradientDrawable();
        fill.setColor(Color.parseColor("#3D9A5F"));
        fill.setCornerRadius(dp(12));
        ClipDrawable clip = new ClipDrawable(fill, Gravity.LEFT, ClipDrawable.HORIZONTAL);
        LayerDrawable layers = new LayerDrawable(new Drawable[]{track, clip});
        layers.setId(0, android.R.id.background);
        layers.setId(1, android.R.id.progress);
        layers.setLayerHeight(0, dp(20));
        layers.setLayerHeight(1, dp(20));
        layers.setLayerGravity(0, Gravity.CENTER_VERTICAL);
        layers.setLayerGravity(1, Gravity.CENTER_VERTICAL);
        bar.setProgressDrawable(layers);
        GradientDrawable thumb = new GradientDrawable();
        thumb.setShape(GradientDrawable.OVAL);
        thumb.setColor(Color.WHITE);
        thumb.setStroke(dp(3), Color.parseColor("#1E8E3E"));
        thumb.setSize(dp(42), dp(42));
        bar.setThumb(thumb);
        bar.setThumbOffset(dp(4));
    }

    private void openEventsPage() {
        String msg = "打开事件音效前请确认：\n\n"
                + "1. 本功能仅供合法的车辆提示和个人娱乐使用。严禁导入或外放消防车、救护车、警车等特种车辆警报声号，以及其他违法、扰民声音。\n"
                + "2. 绑定后，档位、车门、转向等事件可能通过车内或车外原厂喇叭播放你选择的声音。请先确认音量与周围环境合适。\n"
                + "3. 因使用本功能导致的喇叭故障、扰民或其他后果，由使用者自行承担。\n"
                + "4. 修改前会自动备份；若改乱了，可用「还原初始默认」或「还原上次备份」。\n\n"
                + events.defaultSummary();
        new AlertDialog.Builder(this)
                .setTitle("事件音效 · 免责声明")
                .setMessage(msg)
                .setPositiveButton("我已知晓，继续", (d, w) -> showLockEffectHint())
                .setNegativeButton("取消", null)
                .show();
    }

    private void showLockEffectHint() {
        String msg = "锁车音更换后，请按这个方法确认是否生效：\n\n"
                + "1. 先熄火断电，关好车门后锁车，听车外是否已经换成新声音。\n"
                + "2. 如果还是旧声音，请断电锁车后等待几分钟，再锁车试一次。\n"
                + "3. 少数情况下，模块要等车辆完全断电一会儿后才会读到新文件。";
        new AlertDialog.Builder(this)
                .setTitle("锁车音生效提醒")
                .setMessage(msg)
                .setPositiveButton("知道了", (d, w) -> showPage(pageEvents))
                .setCancelable(false)
                .show();
    }

    private void refreshEvents() {
        pageEvents.removeAllViews();
        pageEvents.addView(text("下面的事件绑定是叠加播放。锁车音单独一项：它会写入音频模块里的原厂锁车音文件，只在车辆熄火并关好车门后锁车时，由车外喇叭播放。", 18, Color.parseColor("#A8B8C8"), false));
        pageEvents.addView(text(events.defaultSummary() + "  ·  当前已绑定 " + events.boundCount() + " 项", 18, Color.parseColor("#A8D5A2"), false));
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.addView(bindBtn("备份当前设置", v -> {
            toast(events.backupNow());
            refreshEvents();
        }), bindLp());
        actions.addView(bindBtn("还原初始默认", v -> confirmRestore(true)), bindLp());
        actions.addView(bindBtn("还原上次备份", v -> confirmRestore(false)), bindLp());
        actions.addView(previewBtn("停止试听", v -> stopPreview()), bindLp());
        pageEvents.addView(actions);
        pageEvents.addView(text("先点「试听车内 / 试听车外」听当前配置。车外试听会从车外喇叭播出。听完再决定是否更换。常用声音和试听音量跟随主界面底部的播放音量。", 16, Color.parseColor("#8FA3B8"), false));
        ScrollView sc = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.addView(lockSoundRow());
        for (int i = 0; i < EventSounds.TOTAL; i++) {
            final int ev = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(8), 0, dp(8));
            TextView name = text(EventSounds.NAMES[i], 20, Color.WHITE, true);
            row.addView(name, new LinearLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.addView(bindBtn("车内：" + soundLabel(events.get(ev, EventSounds.IN)),
                    v -> pickSound(ev, EventSounds.IN)), bindLp());
            row.addView(previewBtn("试听车内", v -> previewBound(ev, EventSounds.IN)), previewLp());
            row.addView(bindBtn("车外：" + soundLabel(events.get(ev, EventSounds.OUT)),
                    v -> pickSound(ev, EventSounds.OUT)), bindLp());
            row.addView(previewBtn("试听车外", v -> previewBound(ev, EventSounds.OUT)), previewLp());
            list.addView(row);
        }
        sc.addView(list);
        pageEvents.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void refreshLibrary() {
        pageLibrary.removeAllViews();
        boolean lanOn = sp.getBoolean("lan_upload", false);
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, dp(4), 0, dp(8));
        actions.addView(libBtn(lanOn ? "关闭局域网\n文件传输" : "开启局域网\n文件传输",
                lanOn ? "#8A4B2A" : "#1E8E3E", v -> toggleLanUpload()), libColLp());
        actions.addView(libBtn("查看传输\n地址", "#2A6FB0", v -> {
            if (!sp.getBoolean("lan_upload", false)) toast("请先开启局域网文件传输");
            else showLanDialog();
        }), libColLp());
        actions.addView(libBtn("本地导入\nWAV / MP3", "#2A6FB0", v -> importWav()), libColLp());
        actions.addView(libBtn("重新读取\n原厂音效", "#3A6070", v -> scanFactoryNow(true)), libColLp());
        actions.addView(libBtn("在线下载\n尚未接入", "#3A4654", v -> toast(catalog.onlineHint())), libColLp());
        pageLibrary.addView(actions);

        LinearLayout tabLine = new LinearLayout(this);
        tabLine.setOrientation(LinearLayout.HORIZONTAL);
        tabLine.setGravity(Gravity.CENTER_VERTICAL);
        tabLine.addView(soundTabBar(libraryTab, which -> {
            libraryTab = which;
            refreshLibrary();
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams stopLp = new LinearLayout.LayoutParams(dp(140), dp(58));
        stopLp.leftMargin = dp(10);
        stopLp.bottomMargin = dp(4);
        tabLine.addView(soundActionBtn("停止试听", "#8A4B2A", v -> stopPreview()), stopLp);
        pageLibrary.addView(tabLine);
        pageLibrary.addView(text("可先试听车内或车外。车外试听会从车外喇叭播出。试听音量跟随首页底部的播放音量。",
                16, Color.parseColor("#8FA3B8"), false));

        ScrollView sc = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(8), 0, dp(8));
        if (libraryTab == 0) fillFactoryLibrary(box);
        else if (libraryTab == 1) fillBundledLibrary(box);
        else fillImportedLibrary(box);
        sc.addView(box);
        pageLibrary.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    private void fillFactoryLibrary(LinearLayout box) {
        String factoryStatus = TalkService.inst == null ? "请先等待后台服务启动" : TalkService.inst.factoryStatus();
        box.addView(text(factoryStatus, 18, Color.parseColor("#A8D5A2"), false));
        box.addView(bigBtn("备份原厂音效和事件配置", "#1E8E3E", v -> startLibraryBackup()));
        box.addView(text("备份目录：\n" + catalog.backupDir().getAbsolutePath(), 16, Color.parseColor("#8FA3B8"), false));
        java.util.List<FactorySounds.Item> factory = TalkService.inst == null
                ? FactorySounds.empty() : TalkService.inst.factoryItems();
        for (FactorySounds.Item item : factory) {
            final String id = item.id;
            box.addView(libraryListRow(
                    item.name,
                    factoryDurationLabel(id, item.exists),
                    item.exists,
                    v -> previewFactory(id, true),
                    v -> previewFactory(id, false),
                    null,
                    null));
        }
    }

    private void fillBundledLibrary(LinearLayout box) {
        List<SoundCatalog.Sound> bundled = catalog.bundled();
        if (bundled.isEmpty()) {
            box.addView(text("当前没有软件自带音效。", 20, Color.parseColor("#F0C674"), false));
            return;
        }
        for (SoundCatalog.Sound s : bundled) {
            box.addView(librarySoundCard(s, false));
        }
    }

    private void fillImportedLibrary(LinearLayout box) {
        List<SoundCatalog.Sound> imported = catalog.imported();
        if (imported.isEmpty()) {
            box.addView(text("还没有用户导入的音效。上传或本地导入后会出现在这里。", 20, Color.parseColor("#F0C674"), false));
            return;
        }
        for (SoundCatalog.Sound s : imported) {
            box.addView(librarySoundCard(s, true));
        }
    }

    private LinearLayout librarySoundCard(SoundCatalog.Sound s, boolean manage) {
        final SoundCatalog.Sound sound = s;
        boolean canManage = manage && catalog.canManage(sound);
        return libraryListRow(
                sound.name,
                catalogDurationLabel(sound.bindKey()),
                true,
                v -> previewLibrarySound(sound, true),
                v -> previewLibrarySound(sound, false),
                canManage ? v -> renameSound(sound) : null,
                canManage ? v -> confirmDeleteSound(sound) : null);
    }

    private LinearLayout libraryListRow(String name, String duration, boolean ready,
                                        View.OnClickListener cabin, View.OnClickListener outside,
                                        View.OnClickListener rename, View.OnClickListener delete) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(round("#1A2430"));
        row.setPadding(dp(14), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams rowLp = lpMatchWrap();
        rowLp.bottomMargin = dp(8);
        row.setLayoutParams(rowLp);

        TextView title = text(name, 22, Color.WHITE, true);
        title.setSingleLine(true);
        row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView dur = text(duration == null || duration.isEmpty() ? "--" : duration, 18, Color.parseColor("#A8D5A2"), true);
        dur.setGravity(Gravity.CENTER);
        row.addView(dur, new LinearLayout.LayoutParams(dp(78), ViewGroup.LayoutParams.WRAP_CONTENT));

        if (ready) {
            row.addView(soundActionBtn("试听车内", "#3A6070", cabin), rowBtnLp(true));
            row.addView(soundActionBtn("试听车外", "#2A6FB0", outside), rowBtnLp(rename != null || delete != null));
        } else {
            row.addView(soundActionBtn("未读到", "#3A4654", v -> toast("还没有读到这个原厂音效")), rowBtnLp(false));
        }
        if (rename != null) row.addView(soundActionBtn("重命名", "#3A4654", rename), rowBtnLp(true));
        if (delete != null) row.addView(soundActionBtn("删除", "#8A4B2A", delete), rowBtnLp(false));
        return row;
    }

    private LinearLayout.LayoutParams rowBtnLp(boolean gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(108), dp(52));
        lp.leftMargin = dp(8);
        if (!gap) lp.rightMargin = 0;
        return lp;
    }

    private String catalogDurationLabel(String key) {
        try {
            return formatDuration(catalog.read(key));
        } catch (Exception e) {
            return "--";
        }
    }

    private String factoryDurationLabel(String id, boolean exists) {
        if (!exists) return "未读到";
        if (TalkService.inst == null) return "--";
        try {
            File f = TalkService.inst.factoryWav(id);
            if (f == null || !f.exists()) return "未拉取";
            return formatDuration(SoundCatalog.readFile(f));
        } catch (Exception e) {
            return "--";
        }
    }

    private String formatDuration(byte[] wav) {
        long ms = Wav.durationMs(wav);
        if (ms <= 0) return "--";
        return String.format(Locale.CHINA, "%.1f 秒", ms / 1000.0);
    }

    private void previewLibrarySound(SoundCatalog.Sound sound, boolean cabin) {
        previewKey(sound.bindKey(), cabin, sound.name);
        toast(cabin ? "正在车内试听：" + sound.name : "正在车外试听：" + sound.name + "，会从车外喇叭播出");
    }

    private void toggleLanUpload() {
        boolean on = !sp.getBoolean("lan_upload", false);
        sp.edit().putBoolean("lan_upload", on).apply();
        startTalkService();
        Intent i = new Intent(this, TalkService.class);
        i.setAction(on ? "START_UPLOAD" : "STOP_UPLOAD");
        startService(i);
        toast(on ? "正在开启局域网文件传输" : "已关闭局域网文件传输");
        pageLibrary.postDelayed(() -> {
            refreshLibrary();
            if (on) showLanDialog();
        }, 700);
    }

    private void showLanDialog() {
        startTalkService();
        Dialog dialog = new Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#141C26"));
        root.setPadding(dp(18), dp(12), dp(18), dp(12));
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(text("局域网文件传输", 24, Color.WHITE, true));
        root.addView(text("先看手机现在连的是哪一个网，再扫对应的二维码。", 20, Color.parseColor("#D6E2EE"), false));

        LinearLayout cols = new LinearLayout(this);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        cols.setPadding(0, dp(10), 0, dp(8));
        String hotUrl = TalkService.inst == null ? null : TalkService.inst.uploadUrl("wifi_br0");
        String lanUrl = TalkService.inst == null ? null : TalkService.inst.uploadUrl("wlan0");
        cols.addView(lanCard(
                "方式一：手机连接了车机的热点",
                hotUrl,
                "车机热点未打开，这一栏先不要用。"), lanColLp(true));
        cols.addView(lanCard(
                "方式二：手机和车机连了同一个WiFi",
                lanUrl,
                "车机还没连上无线网，这一栏先不要用。"), lanColLp(false));
        root.addView(cols, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        String portNote = TalkService.inst == null ? "请先等待后台服务启动" : TalkService.inst.uploadStartNote();
        root.addView(text("音效保存：\n" + catalog.uploadDir().getAbsolutePath()
                        + "\n音乐保存：\n" + musicStore.musicDir().getAbsolutePath()
                        + "\n" + portNote,
                16, Color.parseColor("#8FA3B8"), false));
        root.addView(bigBtn("关闭窗口", "#3A4654", v -> dialog.dismiss()));

        dialog.setContentView(root);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
    }

    private LinearLayout soundTabBar(int selected, IntPick pick) {
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(0, dp(4), 0, dp(8));
        for (int i = 0; i < SOUND_TABS.length; i++) {
            final int which = i;
            Button b = new Button(this);
            b.setText(SOUND_TABS[i]);
            b.setAllCaps(false);
            b.setTextSize(20);
            b.setTypeface(Typeface.DEFAULT_BOLD);
            b.setTextColor(Color.WHITE);
            b.setBackground(round(i == selected ? "#1E8E3E" : "#243140"));
            b.setOnClickListener(v -> pick.onPick(which));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(58), 1f);
            if (i < SOUND_TABS.length - 1) lp.rightMargin = dp(10);
            tabs.addView(b, lp);
        }
        return tabs;
    }

    private LinearLayout soundCard(String title, String subtitle, LinearLayout actions) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round("#1A2430"));
        card.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = lpMatchWrap();
        lp.bottomMargin = dp(10);
        card.setLayoutParams(lp);
        card.addView(text(title, 22, Color.WHITE, true));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = text(subtitle, 15, Color.parseColor("#8FA3B8"), false);
            sub.setPadding(0, dp(4), 0, dp(8));
            card.addView(sub);
        }
        if (actions != null) card.addView(actions);
        return card;
    }

    private Button soundActionBtn(String label, String color, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(18);
        b.setTextColor(Color.WHITE);
        b.setBackground(round(color));
        b.setOnClickListener(click);
        return b;
    }

    private LinearLayout.LayoutParams soundActionLp(boolean gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(54), 1f);
        if (gap) lp.rightMargin = dp(8);
        return lp;
    }

    private interface IntPick {
        void onPick(int which);
    }

    private interface SoundChosen {
        void onChosen(String key, String name);
    }

    private void showCategoryPicker(String title, String hint, SoundChosen chosen) {
        startTalkService();
        catalog.reload();
        Dialog dialog = new Dialog(this);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(cardBg());
        root.setPadding(dp(16), dp(14), dp(16), dp(12));
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(text(title, 24, Color.WHITE, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(soundActionBtn("停止试听", "#8A4B2A", v -> stopPreview()),
                new LinearLayout.LayoutParams(dp(128), dp(50)));
        root.addView(head);

        final int[] tab = {1};
        LinearLayout tabHost = new LinearLayout(this);
        tabHost.setOrientation(LinearLayout.VERTICAL);
        root.addView(tabHost);
        ScrollView sc = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sc.addView(list);
        root.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(bigBtn("关闭", "#3A4654", v -> dialog.dismiss()));

        final Runnable[] fill = new Runnable[1];
        fill[0] = () -> {
            tabHost.removeAllViews();
            tabHost.addView(soundTabBar(tab[0], which -> {
                tab[0] = which;
                fill[0].run();
            }));
            fillPickerList(list, tab[0], dialog, chosen);
        };
        pickerFill = fill[0];
        fill[0].run();
        scanFactoryNow();
        dialog.setOnDismissListener(d -> {
            pickerFill = null;
            stopPreviewQuiet();
        });
        showInsetDialog(dialog, root);
    }

    private void fillPickerList(LinearLayout list, int tab, Dialog dialog, SoundChosen chosen) {
        list.removeAllViews();
        if (tab == 0) {
            if (TalkService.inst == null) {
                list.addView(text("请先等待后台服务启动，再读取原车音效。", 20, Color.parseColor("#F0C674"), false));
                return;
            }
            java.util.List<FactorySounds.Item> factory = TalkService.inst.factoryItems();
            int shown = 0;
            for (FactorySounds.Item item : factory) {
                if (item == null) continue;
                shown++;
                final String key = "factory:" + item.id;
                final String name = item.name;
                list.addView(pickerRow(name, item.exists, key, name, dialog, chosen));
            }
            if (shown == 0) {
                list.addView(text("还没有原车音效。可到音效库重新读取。", 20, Color.parseColor("#F0C674"), false));
            }
            return;
        }
        List<SoundCatalog.Sound> sounds = tab == 1 ? catalog.bundled() : catalog.imported();
        if (sounds.isEmpty()) {
            list.addView(text(tab == 1 ? "当前没有软件自带音效。" : "还没有用户导入的音效。可到音效库导入。",
                    20, Color.parseColor("#F0C674"), false));
            return;
        }
        for (SoundCatalog.Sound s : sounds) {
            list.addView(pickerRow(s.name, true, s.bindKey(), s.name, dialog, chosen));
        }
    }

    private LinearLayout pickerRow(String name, boolean ready, String key, String pickName,
                                   Dialog dialog, SoundChosen chosen) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(round("#1A2430"));
        row.setPadding(dp(14), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams rowLp = lpMatchWrap();
        rowLp.bottomMargin = dp(8);
        row.setLayoutParams(rowLp);

        TextView title = text(name, 22, Color.WHITE, true);
        title.setSingleLine(true);
        row.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (ready) {
            row.addView(soundActionBtn("试听车内", "#3A6070", v -> {
                previewKey(key, true, name);
                toast("正在车内试听：" + name);
            }), rowBtnLp(true));
            row.addView(soundActionBtn("试听车外", "#2A6FB0", v -> {
                previewKey(key, false, name);
                toast("正在车外试听：" + name + "，会从车外喇叭播出");
            }), rowBtnLp(true));
            row.addView(soundActionBtn("选用", "#1E8E3E", v -> {
                dialog.dismiss();
                chosen.onChosen(key, pickName);
            }), rowBtnLp(false));
        } else {
            row.addView(soundActionBtn("暂不可用", "#3A4654", v -> toast("还没有读到这个原厂音效")), rowBtnLp(false));
        }
        return row;
    }

    private void showInsetDialog(Dialog dialog, LinearLayout root) {
        dialog.setContentView(root);
        dialog.setCanceledOnTouchOutside(true);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            int w = Math.max(dp(640), dm.widthPixels - dp(96));
            int h = Math.max(dp(420), dm.heightPixels - dp(36));
            if (w > dm.widthPixels - dp(48)) w = dm.widthPixels - dp(48);
            if (h > dm.heightPixels - dp(24)) h = dm.heightPixels - dp(24);
            dialog.getWindow().setLayout(w, h);
            dialog.getWindow().setGravity(Gravity.CENTER);
            WindowManager.LayoutParams lp = dialog.getWindow().getAttributes();
            lp.dimAmount = 0.62f;
            dialog.getWindow().setAttributes(lp);
            dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        dialog.show();
        if (dialog.getWindow() != null) {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            int w = Math.max(dp(640), dm.widthPixels - dp(96));
            int h = Math.max(dp(420), dm.heightPixels - dp(36));
            if (w > dm.widthPixels - dp(48)) w = dm.widthPixels - dp(48);
            if (h > dm.heightPixels - dp(24)) h = dm.heightPixels - dp(24);
            dialog.getWindow().setLayout(w, h);
        }
    }

    private void renameSound(SoundCatalog.Sound sound) {
        EditText input = field(sound.name, "只改名字，不用写 .wav");
        new AlertDialog.Builder(this)
                .setTitle("重命名音效")
                .setMessage("只修改名称，文件仍保存为 WAV。")
                .setView(input)
                .setPositiveButton("保存", (d, w) -> {
                    try {
                        String oldKey = sound.bindKey();
                        File dest = catalog.renameLocal(sound, input.getText().toString());
                        String newKey = "file:" + dest.getAbsolutePath();
                        String newName = dest.getName().replaceFirst("(?i)\\.wav$", "");
                        applySoundKeyChange(oldKey, newKey, newName);
                        toast("已改名为 " + newName);
                    } catch (Exception e) {
                        toast(e.getMessage() == null ? "改名失败" : e.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDeleteSound(SoundCatalog.Sound sound) {
        new AlertDialog.Builder(this)
                .setTitle("删除音效")
                .setMessage("确定删除「" + sound.name + "」？删除后不能恢复。如果事件音效或常用声音正在使用它，对应设置会清空。")
                .setPositiveButton("删除", (d, w) -> {
                    try {
                        String oldKey = sound.bindKey();
                        catalog.deleteLocal(sound);
                        applySoundKeyChange(oldKey, "", "");
                        toast("已删除 " + sound.name);
                    } catch (Exception e) {
                        toast(e.getMessage() == null ? "删除失败" : e.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void applySoundKeyChange(String oldKey, String newKey, String newName) {
        events.replaceKey(oldKey, newKey);
        QuickSounds.replaceKey(sp, oldKey, newKey, newName);
        if (oldKey.equals(Prefs.lockKey(sp))) {
            Prefs.setLock(sp, newKey, newName);
        }
        catalog.reload();
        events = new EventSounds(this);
        reloadService();
        refreshLibrary();
        refreshQuick();
        refreshEvents();
    }

    private Button libBtn(String label, String color, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(Color.WHITE);
        b.setBackground(round(color));
        b.setOnClickListener(click);
        b.setPadding(dp(4), dp(8), dp(4), dp(8));
        return b;
    }

    private LinearLayout.LayoutParams libColLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(78), 1f);
        lp.rightMargin = dp(8);
        return lp;
    }

    private LinearLayout.LayoutParams lanColLp(boolean left) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        if (left) lp.rightMargin = dp(10);
        return lp;
    }

    private LinearLayout lanCard(String title, String url, String emptyHint) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setBackground(round("#1A2430"));
        card.setPadding(dp(16), dp(20), dp(16), dp(20));
        TextView titleView = text(title, 22, Color.WHITE, true);
        titleView.setGravity(Gravity.CENTER_HORIZONTAL);
        card.addView(titleView);
        if (url != null && !url.isEmpty()) {
            Bitmap qr = Qr.bitmap(url, dp(240));
            if (qr != null) {
                ImageView iv = new ImageView(this);
                iv.setImageBitmap(qr);
                iv.setAdjustViewBounds(true);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(240), dp(240));
                ip.gravity = Gravity.CENTER_HORIZONTAL;
                ip.topMargin = dp(28);
                ip.bottomMargin = dp(24);
                card.addView(iv, ip);
            }
            TextView urlView = text(url, 28, Color.parseColor("#A8D5A2"), true);
            urlView.setGravity(Gravity.CENTER_HORIZONTAL);
            card.addView(urlView);
        } else {
            TextView miss = text("当前没有可用地址", 20, Color.parseColor("#F0C674"), true);
            miss.setGravity(Gravity.CENTER_HORIZONTAL);
            miss.setPadding(0, dp(28), 0, dp(12));
            card.addView(miss);
            TextView hint = text(emptyHint, 15, Color.parseColor("#A8B8C8"), false);
            hint.setGravity(Gravity.CENTER_HORIZONTAL);
            card.addView(hint);
        }
        return card;
    }

    private void maybeAskLibraryBackup() {
        if (sp.getBoolean("library_backup_asked", false)) return;
        new AlertDialog.Builder(this)
                .setTitle("建议先备份原厂数据")
                .setMessage("第一次进入音效库时，建议先备份原车音效和事件音效配置。备份会保存到：\n"
                        + catalog.backupDir().getAbsolutePath())
                .setCancelable(false)
                .setPositiveButton("现在备份", (d, w) -> {
                    sp.edit().putBoolean("library_backup_asked", true).apply();
                    startLibraryBackup();
                })
                .setNegativeButton("稍后再说", (d, w) ->
                        sp.edit().putBoolean("library_backup_asked", true).apply())
                .show();
    }

    private void startLibraryBackup() {
        catalog.ensurePublicDirs();
        startTalkService();
        Intent i = new Intent(this, TalkService.class);
        i.setAction("BACKUP_LIBRARY");
        startService(i);
        toast("正在备份到 " + catalog.backupDir().getAbsolutePath());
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

    private void scanFactoryIfNeeded() {
        if (currentPage == pageLibrary) scanFactoryNow();
    }

    private void scanFactoryNow() {
        scanFactoryNow(false);
    }

    private void scanFactoryNow(boolean force) {
        startTalkService();
        Intent i = new Intent(this, TalkService.class);
        i.setAction("SCAN_FACTORY");
        i.putExtra("force", force);
        startService(i);
    }

    private void previewFactory(String id, boolean cabin) {
        startTalkService();
        Intent i = new Intent(this, TalkService.class);
        i.setAction("PREVIEW_FACTORY");
        i.putExtra("id", id);
        i.putExtra("cabin", cabin);
        startService(i);
        toast(cabin ? "正在车内试听原厂音效" : "正在车外试听原厂音效，会从车外喇叭播出");
    }

    private void refreshSettings() {
        pageSettings.removeAllViews();
        ScrollView sc = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        box.addView(text("喊话", 24, Color.WHITE, true));
        box.addView(check("显示悬浮球（按住球说话）", "show_ball", false, (btn, on) -> {
            if (on) {
                enableOverlayTalk();
            } else if (TalkService.inst != null) {
                TalkService.inst.hideBall();
            }
        }));
        box.addView(check("开机自动启动后台", "boot_start", true, null));
        box.addView(check("方向盘语音键长按喊话", "sw_vr", false, null));
        box.addView(check("悬浮球可拖动", "ball_drag", true, null));
        LinearLayout settingRow = new LinearLayout(this);
        settingRow.setOrientation(LinearLayout.HORIZONTAL);
        settingRow.setPadding(0, dp(10), 0, 0);
        settingRow.addView(rowBtn("悬浮球样式", "#2A6FB0", v -> showBallStyleDialog()), rowLp(true));
        settingRow.addView(rowBtn("高级设置", "#2A6FB0", v -> showAdvancedSettings()), rowLp(true));
        settingRow.addView(rowBtn("运行日志", "#3A6070", v -> showLogDialog()), rowLp(false));
        box.addView(settingRow);

        box.addView(text("当前版本：" + appVersion(), 20, Color.parseColor("#D6E2EE"), true));
        box.addView(text("ZhensJoke制作", 18, Color.parseColor("#A8B8C8"), false));
        TextView blog = text("https://fyun.org", 18, Color.parseColor("#8FB4D9"), false);
        blog.setPadding(0, dp(4), 0, dp(8));
        blog.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://fyun.org")));
            } catch (Exception e) {
                toast("无法打开博客地址");
            }
        });
        box.addView(blog);
        sc.addView(box);
        pageSettings.addView(sc);
    }

    private void showAdvancedSettings() {
        Dialog dialog = new Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#141C26"));
        root.setPadding(dp(18), dp(12), dp(18), dp(12));
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(text("高级设置", 24, Color.WHITE, true));

        ScrollView sc = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        box.addView(text("车辆连接", 24, Color.WHITE, true));
        box.addView(text("默认地址就是猛龙车内音频模块。只有喊话连不上时才需要改。", 17, Color.parseColor("#A8B8C8"), false));
        EditText ip = field(Prefs.qnxIp(sp), "QNX 地址");
        EditText port = field(String.valueOf(Prefs.qnxPort(sp)), "端口");
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        EditText pwd = field(Prefs.qnxPwd(sp), "QNX root 密码（可留空）");
        pwd.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(ip);
        box.addView(port);
        box.addView(pwd);
        LinearLayout connectRow = new LinearLayout(this);
        connectRow.setOrientation(LinearLayout.HORIZONTAL);
        connectRow.setPadding(0, dp(10), 0, 0);
        connectRow.addView(rowBtn("保存连接设置", "#2A6FB0", v -> {
            saveQnxFields(ip, port, pwd);
            toast("已保存");
            startTalkService();
            if (TalkService.inst != null) TalkService.inst.testQnx();
        }), rowLp(true));
        connectRow.addView(rowBtn("测试QNX连接", "#3A6070", v -> {
            saveQnxFields(ip, port, pwd);
            startTalkService();
            if (TalkService.inst != null) TalkService.inst.testQnx();
            else toast("请稍候，后台服务正在启动");
        }), rowLp(false));
        box.addView(connectRow);

        TextView noiseLabel = text("风噪抑制：" + Prefs.noiseLabel(Prefs.noiseLevel(sp)), 20, Color.parseColor("#D6E2EE"), true);
        LinearLayout.LayoutParams noiseLp = lpMatchWrap();
        noiseLp.topMargin = dp(28);
        noiseLabel.setLayoutParams(noiseLp);
        box.addView(noiseLabel);
        SeekBar nr = new SeekBar(this);
        nr.setMax(3);
        nr.setProgress(Prefs.noiseLevel(sp));
        thickenSeek(nr);
        nr.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser) {
                    sp.edit().putInt("noise_level", progress).apply();
                    noiseLabel.setText("风噪抑制：" + Prefs.noiseLabel(progress));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        box.addView(nr);
        box.addView(bigBtn("采集当前风噪样本", "#3A6070", v -> {
            startTalkService();
            if (TalkService.inst != null) TalkService.inst.captureNoise();
        }));
        box.addView(text("本软件按 24 款哈弗猛龙 / B26 的车外喇叭通道重做：录音后经车内网把 WAV 交给音频模块，再用 wave 从车外播出。其他车型需自测。", 16, Color.parseColor("#8FA3B8"), false));
        sc.addView(box);
        root.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(bigBtn("关闭窗口", "#3A4654", v -> dialog.dismiss()));

        dialog.setContentView(root);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
    }

    private LinearLayout buildVolBar() {
        volBar = new LinearLayout(this);
        volBar.setOrientation(LinearLayout.VERTICAL);
        volBar.setBackground(cardBg());
        volBar.setPadding(dp(16), dp(10), dp(16), dp(12));
        LinearLayout.LayoutParams lp = lpMatchWrap();
        lp.topMargin = dp(10);
        volBar.setLayoutParams(lp);

        volLabel = text("播放音量：" + Prefs.talkVolLabel(Prefs.talkVol(sp)), 22, Color.parseColor("#D6E2EE"), true);
        volBar.addView(volLabel);
        SeekBar vol = new SeekBar(this);
        vol.setMax(200);
        vol.setProgress(Prefs.talkVol(sp) + 100);
        thickenSeek(vol);
        final boolean[] snapping = {false};
        vol.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (snapping[0]) return;
                if (fromUser && Math.abs(progress - 100) <= 8 && progress != 100) {
                    snapping[0] = true;
                    seekBar.setProgress(100);
                    snapping[0] = false;
                    progress = 100;
                }
                int v = progress - 100;
                volLabel.setText("播放音量：" + Prefs.talkVolLabel(v));
                if (fromUser) sp.edit().putInt("talk_vol", v).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                if (Math.abs(seekBar.getProgress() - 100) <= 8) seekBar.setProgress(100);
            }
        });
        FrameLayout wrap = new FrameLayout(this);
        wrap.addView(vol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View tick = new View(this);
        tick.setBackgroundColor(Color.parseColor("#F0C674"));
        FrameLayout.LayoutParams tickLp = new FrameLayout.LayoutParams(dp(4), dp(26), Gravity.CENTER);
        wrap.addView(tick, tickLp);
        volBar.addView(wrap, lpMatchWrap());
        return volBar;
    }

    private void showLogDialog() {
        Dialog dialog = new Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#141C26"));
        root.setPadding(dp(18), dp(12), dp(18), dp(12));

        root.addView(text("运行日志", 24, Color.WHITE, true));
        root.addView(text("只保留本次打开期间的记录。退出软件后清空，不保存到本地。", 18, Color.parseColor("#D6E2EE"), false));

        ScrollView sc = new ScrollView(this);
        String logs = AppLog.readAll();
        logDialogView = text(logs.isEmpty() ? "还没有日志" : logs, 18, Color.parseColor("#C5D4E2"), false);
        logDialogView.setPadding(0, dp(10), 0, dp(10));
        sc.addView(logDialogView);
        root.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(bigBtn("关闭窗口", "#3A4654", v -> dialog.dismiss()));
        dialog.setOnDismissListener(d -> logDialogView = null);
        showFullDialog(dialog, root);
    }

    private void showBallStyleDialog() {
        Dialog dialog = new Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#141C26"));
        root.setPadding(dp(18), dp(12), dp(18), dp(12));
        root.addView(text("悬浮球样式", 24, Color.WHITE, true));
        root.addView(text("左边是预览。改完后，正在显示的悬浮球也会马上跟着变。", 18, Color.parseColor("#D6E2EE"), false));

        LinearLayout cols = new LinearLayout(this);
        cols.setOrientation(LinearLayout.HORIZONTAL);
        cols.setPadding(0, dp(10), 0, dp(8));

        FrameLayout previewBox = new FrameLayout(this);
        previewBox.setBackground(round("#0F1720"));
        BallView preview = new BallView(this);
        previewBox.addView(preview, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        LinearLayout.LayoutParams previewLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.9f);
        previewLp.rightMargin = dp(14);
        cols.addView(previewBox, previewLp);

        ScrollView sc = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView sizeLabel = text("", 20, Color.parseColor("#D6E2EE"), true);
        TextView alphaLabel = text("", 20, Color.parseColor("#D6E2EE"), true);
        TextView textSizeLabel = text("", 20, Color.parseColor("#D6E2EE"), true);
        SeekBar sizeBar = new SeekBar(this);
        SeekBar alphaBar = new SeekBar(this);
        SeekBar textSizeBar = new SeekBar(this);
        Button[] modeBtns = new Button[BallLook.MODES.length];
        Button[] stateBtns = new Button[4];
        Button[] styleBtns = new Button[BallLook.STYLES.length];
        Button[] colorBtns = new Button[BallLook.COLOR_NAMES.length];
        final String[] previewState = {BallView.IDLE};
        final String[] previewStates = {BallView.IDLE, BallView.HOLD, BallView.SEND, BallView.DONE};

        Runnable refresh = () -> {
            preview.applyLook(sp);
            preview.setState(previewState[0]);
            FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                    BallLook.previewWidth(this, sp), BallLook.previewHeight(this, sp), Gravity.CENTER);
            preview.setLayoutParams(plp);
            sizeLabel.setText("大小：" + BallLook.size(sp));
            alphaLabel.setText("透明度：" + BallLook.alpha(sp) + "%");
            textSizeLabel.setText("文字大小：" + BallLook.textSize(sp));
            textSizeLabel.setVisibility(BallLook.iconMode(sp) ? View.GONE : View.VISIBLE);
            textSizeBar.setVisibility(BallLook.iconMode(sp) ? View.GONE : View.VISIBLE);
            for (int i = 0; i < modeBtns.length; i++) {
                boolean on = BallLook.iconMode(sp) ? i == BallLook.MODE_ICON : i == BallLook.MODE_TEXT;
                modeBtns[i].setBackground(round(on ? "#2A6FB0" : "#243140"));
            }
            for (int i = 0; i < stateBtns.length; i++) {
                stateBtns[i].setBackground(round(previewStates[i].equals(previewState[0]) ? "#2A6FB0" : "#243140"));
            }
            for (int i = 0; i < styleBtns.length; i++) {
                styleBtns[i].setBackground(round(i == BallLook.style(sp) ? "#2A6FB0" : "#243140"));
            }
            for (int i = 0; i < colorBtns.length; i++) {
                colorBtns[i].setBackground(round(i == BallLook.color(sp) ? "#2A6FB0" : "#243140"));
            }
            applyBallLookNow();
        };

        box.addView(text("显示方式", 20, Color.WHITE, true));
        box.addView(choiceRow(BallLook.MODES, modeBtns, which -> {
            sp.edit().putInt("ball_mode", which).apply();
            refresh.run();
        }));
        box.addView(text("预览状态", 20, Color.WHITE, true));
        box.addView(choiceRow(new String[]{"默认", "按住中", "发送中", "已播出"}, stateBtns, which -> {
            previewState[0] = previewStates[which];
            refresh.run();
        }));
        box.addView(text("样式", 20, Color.WHITE, true));
        box.addView(choiceRow(BallLook.STYLES, styleBtns, which -> {
            sp.edit().putInt("ball_style", which).apply();
            refresh.run();
        }));
        box.addView(text("颜色", 20, Color.WHITE, true));
        box.addView(choiceRow(BallLook.COLOR_NAMES, colorBtns, which -> {
            sp.edit().putInt("ball_color", which).apply();
            refresh.run();
        }));

        box.addView(textSizeLabel);
        textSizeBar.setMax(36 - 16);
        textSizeBar.setProgress(BallLook.textSize(sp) - 16);
        thickenSeek(textSizeBar);
        textSizeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                sp.edit().putInt("ball_text", progress + 16).apply();
                refresh.run();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        box.addView(textSizeBar);

        box.addView(sizeLabel);
        sizeBar.setMax(168 - 72);
        sizeBar.setProgress(BallLook.size(sp) - 72);
        thickenSeek(sizeBar);
        sizeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                sp.edit().putInt("ball_size", progress + 72).apply();
                refresh.run();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        box.addView(sizeBar);

        box.addView(alphaLabel);
        alphaBar.setMax(70);
        alphaBar.setProgress(BallLook.alpha(sp) - 30);
        thickenSeek(alphaBar);
        alphaBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                sp.edit().putInt("ball_alpha", progress + 30).apply();
                refresh.run();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        box.addView(alphaBar);
        box.addView(bigBtn("恢复默认", "#8A4B2A", v -> {
            BallLook.reset(sp);
            previewState[0] = BallView.IDLE;
            sizeBar.setProgress(BallLook.DEF_SIZE - 72);
            alphaBar.setProgress(BallLook.DEF_ALPHA - 30);
            textSizeBar.setProgress(BallLook.DEF_TEXT - 16);
            refresh.run();
            toast("悬浮球已恢复默认");
        }));
        sc.addView(box);
        cols.addView(sc, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.2f));
        root.addView(cols, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(bigBtn("关闭窗口", "#3A4654", v -> dialog.dismiss()));
        dialog.setOnDismissListener(d -> preview.stopAnim());
        refresh.run();
        showFullDialog(dialog, root);
    }

    private interface ChoicePick {
        void onPick(int which);
    }

    private LinearLayout choiceRow(String[] labels, Button[] buttons, ChoicePick pick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(6), 0, dp(10));
        for (int i = 0; i < labels.length; i++) {
            final int which = i;
            Button b = new Button(this);
            b.setText(labels[i]);
            b.setAllCaps(false);
            b.setTextSize(16);
            b.setTextColor(Color.WHITE);
            b.setOnClickListener(v -> pick.onPick(which));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(56), 1f);
            lp.rightMargin = dp(6);
            row.addView(b, lp);
            buttons[i] = b;
        }
        return row;
    }

    private void applyBallLookNow() {
        startTalkService();
        if (TalkService.inst != null) TalkService.inst.applyBallLook();
        else {
            Intent i = new Intent(this, TalkService.class);
            i.setAction("REFRESH_BALL");
            startService(i);
        }
    }

    private void showFullDialog(Dialog dialog, LinearLayout root) {
        dialog.setContentView(root);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
    }

    private String appVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private LinearLayout lockSoundRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(12));
        TextView name = text("锁车音", 20, Color.parseColor("#F0C674"), true);
        row.addView(name, new LinearLayout.LayoutParams(dp(150), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(bindBtn("设置：" + lockSoundLabel(), v -> pickLockSound()), bindLp());
        row.addView(previewBtn("试听车外", v -> previewLockSound()), previewLp());
        row.addView(previewBtn("还原原厂", v -> confirmRestoreLock()), previewLp());
        return row;
    }

    private String lockSoundLabel() {
        String key = Prefs.lockKey(sp);
        if (key.isEmpty()) return "原厂";
        String name = Prefs.lockName(sp);
        return name.isEmpty() ? soundLabel(key) : name;
    }

    private void pickLockSound() {
        catalog.reload();
        showCategoryPicker(
                "选择锁车音",
                "先切换分类并试听。确认后点「选用」。锁车音会写入音频模块，熄火并关好车门后锁车，由车外喇叭播放。超过 4 秒会截成前 4 秒。",
                (key, name) -> confirmSetLock(key, name));
    }

    private void confirmSetLock(String key, String name) {
        new AlertDialog.Builder(this)
                .setTitle("设置锁车音")
                .setMessage("准备把锁车音换成：\n" + name
                        + "\n\n这会替换音频模块里的原厂锁车音文件。首次替换前会备份原厂文件。熄火关车门后锁车才会播放。")
                .setPositiveButton("替换", (d, w) -> {
                    startTalkService();
                    Intent i = new Intent(this, TalkService.class);
                    i.setAction("SET_LOCK");
                    i.putExtra("key", key);
                    i.putExtra("label", name);
                    startService(i);
                    toast("正在写入锁车音");
                    pageEvents.postDelayed(this::refreshEvents, 1200);
                })
                .setNeutralButton("先试听", (d, w) -> {
                    previewKey(key, false, name);
                    confirmSetLock(key, name);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void previewLockSound() {
        String key = Prefs.lockKey(sp);
        if (key.isEmpty()) {
            previewFactory("lock", false);
            return;
        }
        previewKey(key, false, lockSoundLabel());
        toast("车外试听会从车外喇叭播出");
    }

    private void confirmRestoreLock() {
        new AlertDialog.Builder(this)
                .setTitle("还原原厂锁车音")
                .setMessage("将音频模块里的锁车音恢复为首次替换前备份的原厂文件。")
                .setPositiveButton("确认还原", (d, w) -> {
                    startTalkService();
                    Intent i = new Intent(this, TalkService.class);
                    i.setAction("RESTORE_LOCK");
                    startService(i);
                    toast("正在还原原厂锁车音");
                    pageEvents.postDelayed(this::refreshEvents, 1200);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String soundLabel(String key) {
        if (key == null || key.isEmpty()) return "未绑定";
        if (key.startsWith("factory:")) {
            String id = key.substring(8);
            if (TalkService.inst != null) {
                FactorySounds.Item item = FactorySounds.find(TalkService.inst.factoryItems(), id);
                if (item != null) return item.name;
            }
            return EventSounds.displayName(key);
        }
        if (key.startsWith("lib:") || key.startsWith("file:")) {
            for (SoundCatalog.Sound s : catalog.all()) {
                if (key.equals(s.bindKey())) return s.name;
            }
        }
        return EventSounds.displayName(key);
    }

    private void confirmRestore(boolean toDefault) {
        String title = toDefault ? "还原初始默认" : "还原上次备份";
        String msg = toDefault
                ? "将事件音效恢复到首次读取并保存的初始默认设置。当前修改会先再备份一次。"
                : "将事件音效恢复到最近一次备份。";
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setPositiveButton("确认还原", (d, w) -> {
                    String result = toDefault ? events.restoreDefault() : events.restoreBackup();
                    toast(result);
                    refreshEvents();
                    reloadService();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pickSound(int ev, int ch) {
        String title = EventSounds.NAMES[ev] + (ch == EventSounds.IN ? " · 车内" : " · 车外");
        String current = EventSounds.displayName(events.get(ev, ch));
        String[] items = new String[]{
                "试听当前配置：" + current,
                "更换音效",
                "清除绑定"
        };
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(items, (d, which) -> {
                    if (which == 0) previewBound(ev, ch);
                    else if (which == 1) chooseReplacement(ev, ch);
                    else {
                        events.set(ev, ch, "");
                        refreshEvents();
                        reloadService();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void chooseReplacement(int ev, int ch) {
        catalog.reload();
        String side = ch == EventSounds.IN ? "车内" : "车外";
        showCategoryPicker(
                "选择新音效 · " + EventSounds.NAMES[ev] + " · " + side,
                "先切换分类并试听车内或车外。确认后再点「选用」。",
                (key, name) -> confirmReplace(ev, ch, key, name));
    }

    private void confirmReplace(int ev, int ch, String key, String name) {
        String title = EventSounds.NAMES[ev] + (ch == EventSounds.IN ? " · 车内" : " · 车外");
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage("准备替换为：" + name
                        + "\n当前配置：" + soundLabel(events.get(ev, ch))
                        + "\n\n可以先试听新音效，确认后再替换。")
                .setPositiveButton("替换", (d, w) -> {
                    events.set(ev, ch, key);
                    refreshEvents();
                    reloadService();
                    toast("已替换");
                })
                .setNeutralButton("试听新音效", (d, w) -> {
                    previewKey(key, ch == EventSounds.IN, name);
                    confirmReplace(ev, ch, key, name);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void previewBound(int ev, int ch) {
        String key = events.get(ev, ch);
        if (key == null || key.isEmpty()) {
            toast("当前未绑定，没有可试听的音效");
            return;
        }
        String side = ch == EventSounds.IN ? "车内" : "车外";
        previewKey(key, ch == EventSounds.IN, EventSounds.NAMES[ev] + " · " + side);
        if (ch == EventSounds.OUT) toast("车外试听会从车外喇叭播出");
        else toast("正在车内试听当前配置");
    }

    private void previewKey(String key, boolean cabin, String label) {
        if (key != null && key.startsWith("factory:")) {
            previewFactory(key.substring(8), cabin);
            return;
        }
        startTalkService();
        Intent i = new Intent(this, TalkService.class);
        i.setAction("PREVIEW");
        i.putExtra("key", key);
        i.putExtra("cabin", cabin);
        i.putExtra("label", label);
        startService(i);
    }

    private void stopPreview() {
        Intent i = new Intent(this, TalkService.class);
        i.setAction("STOP_PREVIEW");
        startService(i);
        toast("已停止试听");
    }

    private void importWav() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("audio/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(Intent.createChooser(i, "选择 WAV 或 MP3"), REQ_IMPORT);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_IMPORT && resultCode == RESULT_OK && data != null && data.getData() != null) {
            try {
                Uri uri = data.getData();
                InputStream in = getContentResolver().openInputStream(uri);
                byte[] raw = SoundCatalog.readAll(in);
                String name = "import_" + System.currentTimeMillis();
                catalog.ensurePublicDirs();
                catalog.importAudio(catalog.uploadDir(), raw, name, getCacheDir());
                toast("已导入并转换为 WAV");
                libraryTab = 2;
                refreshLibrary();
            } catch (Exception e) {
                toast("导入失败：" + e.getMessage());
            }
        }
        if (requestCode == REQ_MUSIC && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importMusicUri(data.getData());
        }
        if (requestCode == REQ_OVERLAY) {
            boolean granted = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this);
            if (TalkService.inst != null && sp.getBoolean("show_ball", false) && granted) {
                TalkService.inst.showBall();
                toast("悬浮窗喊话已打开");
            } else {
                sp.edit().putBoolean("show_ball", false).apply();
                if (TalkService.inst != null) TalkService.inst.hideBall();
                toast("还没有获得悬浮窗权限，可到设置里再次打开");
            }
            refreshSettings();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_PERM) return;
        catalog.ensurePublicDirs();
        catalog.migrateLegacyImports();
        applyMigratedKeys(catalog.takeMigratedKeys());
        catalog.reload();
        refreshLibrary();
        maybeAskOverlay();
    }

    private void requestNeededPermissions() {
        boolean need = false;
        if (Build.VERSION.SDK_INT >= 23) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                need = true;
                requestPermissions(new String[]{
                        Manifest.permission.RECORD_AUDIO,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE,
                        Manifest.permission.READ_EXTERNAL_STORAGE
                }, REQ_PERM);
            }
        }
        if (!need) maybeAskOverlay();
    }

    private void maybeAskOverlay() {
        if (sp.getBoolean("overlay_asked", false)) return;
        if (sp.contains("show_ball")) {
            sp.edit().putBoolean("overlay_asked", true).apply();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("是否使用悬浮窗喊话")
                .setMessage("打开后，屏幕上会出现可拖动的悬浮球，按住即可说话。不需要也可以直接进入喊话器，以后仍可在设置里打开。")
                .setCancelable(false)
                .setPositiveButton("需要", (d, w) -> {
                    sp.edit().putBoolean("overlay_asked", true).putBoolean("show_ball", true).apply();
                    enableOverlayTalk();
                })
                .setNegativeButton("不需要", (d, w) -> {
                    sp.edit().putBoolean("overlay_asked", true).putBoolean("show_ball", false).apply();
                    startTalkService();
                    Intent i = new Intent(this, TalkService.class);
                    i.setAction("HIDE_BALL");
                    startService(i);
                    toast("已进入喊话器。需要悬浮窗时，可到设置里打开。");
                })
                .show();
    }

    private void enableOverlayTalk() {
        sp.edit().putBoolean("overlay_asked", true).putBoolean("show_ball", true).apply();
        startTalkService();
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            toast("请允许悬浮窗权限");
            ensureOverlay();
            return;
        }
        Intent i = new Intent(this, TalkService.class);
        i.setAction("SHOW_BALL");
        startService(i);
        toast("悬浮窗喊话已打开");
        refreshSettings();
    }

    private void ensureOverlay() {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()));
                startActivityForResult(i, REQ_OVERLAY);
            } catch (Exception ignored) {
            }
        }
    }

    private LinearLayout buildMusicPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setBackground(cardBg());
        left.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.92f);
        leftLp.rightMargin = dp(14);
        page.addView(left, leftLp);

        left.addView(text("正在播放", 24, Color.WHITE, true));
        musicNow = text("还没有选择歌曲", 22, Color.parseColor("#D6E2EE"), true);
        musicNow.setPadding(0, dp(10), 0, dp(6));
        left.addView(musicNow);
        musicHintView = text("导入 MP3 或 WAV 后，可车内试听或从车外喇叭播放。", 16, Color.parseColor("#A8B8C8"), false);
        left.addView(musicHintView);
        musicTime = text("0:00 / 0:00", 20, Color.parseColor("#F0C674"), true);
        musicTime.setPadding(0, dp(12), 0, dp(4));
        left.addView(musicTime);

        musicSeek = new SeekBar(this);
        musicSeek.setMax(1000);
        thickenSeek(musicSeek);
        musicSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int dur = musicDurationNow();
                int pos = dur <= 0 ? 0 : (int) ((long) progress * dur / 1000L);
                if (musicTime != null) musicTime.setText(Wav.clock(pos) + " / " + Wav.clock(dur));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {
                musicSeeking = true;
            }
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                musicSeeking = false;
                int dur = musicDurationNow();
                int pos = dur <= 0 ? 0 : (int) ((long) seekBar.getProgress() * dur / 1000L);
                sendMusic("MUSIC_SEEK", null, pos, false);
            }
        });
        left.addView(musicSeek, lpMatchWrap());

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setPadding(0, dp(8), 0, 0);
        row1.addView(musicCtrlBtn("上一首", "#3A6070", v -> sendMusic("MUSIC_PREV", null, 0, false)), musicCtrlLp(true));
        musicToggleBtn = musicCtrlBtn("播放", "#1E8E3E", v -> sendMusic("MUSIC_TOGGLE", null, 0, false));
        row1.addView(musicToggleBtn, musicCtrlLp(true));
        row1.addView(musicCtrlBtn("下一首", "#3A6070", v -> sendMusic("MUSIC_NEXT", null, 0, false)), musicCtrlLp(false));
        left.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(8), 0, 0);
        row2.addView(musicCtrlBtn("停止", "#8A4B2A", v -> sendMusic("MUSIC_STOP", null, 0, false)), musicCtrlLp(true));
        row2.addView(musicCtrlBtn("导入歌曲", "#2A6FB0", v -> importMusic()), musicCtrlLp(false));
        left.addView(row2);
        left.addView(text("车外播放会整首传到音频模块，进度从真正出声后开始计时。暂停后可从原位置继续。音量跟下方滑条走。", 16, Color.parseColor("#A8B8C8"), false));

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setBackground(cardBg());
        right.setPadding(dp(14), dp(12), dp(14), dp(12));
        right.addView(text("歌曲列表", 24, Color.WHITE, true));
        right.addView(text("点歌名从车外播放。单首最大 30MB，解码后不超过 96MB、约 12 分钟。", 16, Color.parseColor("#A8B8C8"), false));
        ScrollView sc = new ScrollView(this);
        musicList = new LinearLayout(this);
        musicList.setOrientation(LinearLayout.VERTICAL);
        musicList.setPadding(0, dp(8), 0, 0);
        sc.addView(musicList);
        right.addView(sc, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        page.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.15f));
        page.setVisibility(View.GONE);
        return page;
    }

    private Button musicCtrlBtn(String label, String color, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(20);
        b.setTextColor(Color.WHITE);
        b.setBackground(round(color));
        b.setOnClickListener(click);
        return b;
    }

    private LinearLayout.LayoutParams musicCtrlLp(boolean gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(64), 1f);
        if (gap) lp.rightMargin = dp(10);
        return lp;
    }

    private void refreshMusicPage() {
        if (musicList == null) return;
        if (musicStore == null) musicStore = new MusicStore();
        musicStore.ensureDirs();
        musicList.removeAllViews();
        java.util.List<MusicStore.Track> tracks = musicStore.list();
        if (tracks.isEmpty()) {
            musicList.addView(text("还没有歌曲。点左侧「导入歌曲」选择 MP3 或 WAV。", 18, Color.parseColor("#A8B8C8"), false));
        } else {
            String current = TalkService.inst == null ? "" : TalkService.inst.musicPath();
            for (MusicStore.Track track : tracks) {
                musicList.addView(musicRow(track, track.path().equals(current)));
            }
        }
        updateMusicControls();
    }

    private LinearLayout musicRow(MusicStore.Track track, boolean current) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(round(current ? "#243848" : "#1A2430"));
        row.setPadding(dp(12), dp(8), dp(8), dp(8));
        LinearLayout.LayoutParams rowLp = lpMatchWrap();
        rowLp.bottomMargin = dp(8);
        row.setLayoutParams(rowLp);

        LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(track.name, 20, Color.WHITE, true);
        title.setSingleLine(true);
        names.addView(title);
        String meta = (track.durationMs > 0 ? Wav.clock(track.durationMs) : "时长未知")
                + "  ·  " + Math.max(1, track.bytes / 1024) + " KB";
        names.addView(text(meta, 15, Color.parseColor("#A8B8C8"), false));
        names.setOnClickListener(v -> sendMusic("MUSIC_PLAY", track.path(), 0, false));
        row.addView(names, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(soundActionBtn("车内", "#3A6070", v -> {
            sendMusic("MUSIC_PLAY", track.path(), 0, true);
            toast("正在车内试听：" + track.name);
        }), rowBtnLp(true));
        row.addView(soundActionBtn("车外", "#2A6FB0", v -> {
            sendMusic("MUSIC_PLAY", track.path(), 0, false);
            toast("正在车外播放：" + track.name);
        }), rowBtnLp(true));
        row.addView(soundActionBtn("删除", "#8A4B2A", v -> confirmDeleteMusic(track)), rowBtnLp(false));
        return row;
    }

    private void confirmDeleteMusic(MusicStore.Track track) {
        new AlertDialog.Builder(this)
                .setTitle("删除歌曲")
                .setMessage("确定删除「" + track.name + "」？")
                .setPositiveButton("删除", (d, w) -> {
                    if (TalkService.inst != null && track.path().equals(TalkService.inst.musicPath())) {
                        sendMusic("MUSIC_STOP", null, 0, false);
                    }
                    if (musicStore.delete(track)) toast("已删除 " + track.name);
                    else toast("删除失败");
                    refreshMusicPage();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void updateMusicControls() {
        if (musicNow == null) return;
        TalkService s = TalkService.inst;
        String name = s == null ? "" : s.musicName();
        String hint = s == null ? "" : s.musicHint();
        boolean playing = s != null && s.musicPlaying();
        boolean paused = s != null && s.musicPaused();
        boolean loading = s != null && s.musicLoading();
        int pos = s == null ? 0 : s.musicPositionMs();
        int dur = s == null ? 0 : s.musicDurationMs();
        if (name == null || name.isEmpty()) musicNow.setText("还没有选择歌曲");
        else musicNow.setText(name + (s != null && s.musicCabin() ? "  · 车内" : (playing || paused || loading ? "  · 车外" : "")));
        if (musicHintView != null) {
            musicHintView.setText(hint == null || hint.isEmpty()
                    ? "导入 MP3 或 WAV 后，可车内试听或从车外喇叭播放。"
                    : hint);
        }
        if (!musicSeeking) {
            if (musicTime != null) musicTime.setText(Wav.clock(pos) + " / " + Wav.clock(dur));
            if (musicSeek != null) musicSeek.setProgress(dur <= 0 ? 0 : (int) Math.min(1000L, (long) pos * 1000L / dur));
        }
        if (musicToggleBtn != null) {
            if (loading) musicToggleBtn.setText("取消");
            else if (playing) musicToggleBtn.setText("暂停");
            else musicToggleBtn.setText("播放");
        }
    }

    private int musicDurationNow() {
        TalkService s = TalkService.inst;
        return s == null ? 0 : s.musicDurationMs();
    }

    private void sendMusic(String action, String path, int offset, boolean cabin) {
        startTalkService();
        Intent i = new Intent(this, TalkService.class);
        i.setAction(action);
        if (path != null) i.putExtra("path", path);
        i.putExtra("offset", offset);
        i.putExtra("cabin", cabin);
        startService(i);
    }

    private void importMusic() {
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("audio/*");
        i.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(Intent.createChooser(i, "选择 MP3 或 WAV"), REQ_MUSIC);
    }

    private void importMusicUri(Uri uri) {
        toast("正在导入歌曲…");
        new Thread(() -> {
            try {
                String name = queryDisplayName(uri);
                InputStream in = getContentResolver().openInputStream(uri);
                if (musicStore == null) musicStore = new MusicStore();
                musicStore.importStream(in, name);
                runOnUiThread(() -> {
                    toast("已导入 " + (name == null ? "歌曲" : name.replaceFirst("(?i)\\.(mp3|wav)$", "")));
                    refreshMusicPage();
                });
            } catch (Exception e) {
                String msg = e.getMessage() == null ? "导入失败" : e.getMessage();
                runOnUiThread(() -> toast("导入失败：" + msg));
            }
        }, "music-import").start();
    }

    private String queryDisplayName(Uri uri) {
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                String name = c.getString(0);
                if (name != null && !name.trim().isEmpty()) return name.trim();
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        String last = uri.getLastPathSegment();
        return last == null ? "song.mp3" : last;
    }

    private void startTalkService() {
        Intent i = new Intent(this, TalkService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    private void reloadService() {
        Intent i = new Intent(this, TalkService.class);
        i.setAction("RELOAD");
        startService(i);
    }

    private void showPage(View page) {
        if ((currentPage == pageEvents || currentPage == pageLibrary) && page != currentPage) stopPreviewQuiet();
        currentPage = page;
        pageTalk.setVisibility(page == pageTalk ? View.VISIBLE : View.GONE);
        if (volBar != null) volBar.setVisibility(page == pageTalk || page == pageMusic ? View.VISIBLE : View.GONE);
        pageEvents.setVisibility(page == pageEvents ? View.VISIBLE : View.GONE);
        pageLibrary.setVisibility(page == pageLibrary ? View.VISIBLE : View.GONE);
        if (pageMusic != null) pageMusic.setVisibility(page == pageMusic ? View.VISIBLE : View.GONE);
        pageSettings.setVisibility(page == pageSettings ? View.VISIBLE : View.GONE);
        if (page == pageTalk) refreshQuick();
        if (page == pageEvents) refreshEvents();
        if (page == pageLibrary) {
            catalog.reload();
            refreshLibrary();
            scanFactoryNow();
            maybeAskLibraryBackup();
        }
        if (page == pageMusic) refreshMusicPage();
        if (page == pageSettings) refreshSettings();
    }

    private Button navBtn(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(22);
        b.setTextColor(Color.WHITE);
        b.setBackground(round("#243140"));
        b.setOnClickListener(click);
        return b;
    }

    private void saveQnxFields(EditText ip, EditText port, EditText pwd) {
        int p = 23;
        try { p = Integer.parseInt(port.getText().toString().trim()); } catch (Exception ignored) {}
        sp.edit()
                .putString("qnx_ip", ip.getText().toString().trim())
                .putInt("qnx_port", p)
                .putString("qnx_pwd", pwd.getText().toString())
                .apply();
    }

    private Button rowBtn(String label, String color, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(20);
        b.setTextColor(Color.WHITE);
        b.setBackground(round(color));
        b.setOnClickListener(click);
        return b;
    }

    private LinearLayout.LayoutParams rowLp(boolean gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(64), 1f);
        if (gap) lp.rightMargin = dp(10);
        return lp;
    }

    private Button bigBtn(String label, String color, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(22);
        b.setTextColor(Color.WHITE);
        b.setBackground(round(color));
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = lpMatchWrap();
        lp.topMargin = dp(10);
        lp.height = dp(64);
        b.setLayoutParams(lp);
        return b;
    }

    private void stopPreviewQuiet() {
        if (TalkService.inst == null) return;
        Intent i = new Intent(this, TalkService.class);
        i.setAction("STOP_PREVIEW");
        startService(i);
    }

    private Button previewBtn(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setTextColor(Color.WHITE);
        b.setBackground(round("#3A6070"));
        b.setOnClickListener(click);
        return b;
    }

    private LinearLayout.LayoutParams previewLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(118), dp(58));
        lp.leftMargin = dp(8);
        return lp;
    }

    private Button bindBtn(String label, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(18);
        b.setTextColor(Color.WHITE);
        b.setBackground(round("#2A6FB0"));
        b.setOnClickListener(click);
        return b;
    }

    private CheckBox check(String label, String key, boolean def, android.widget.CompoundButton.OnCheckedChangeListener extra) {
        CheckBox c = new CheckBox(this);
        c.setText(label);
        c.setTextColor(Color.WHITE);
        c.setTextSize(20);
        c.setChecked(sp.getBoolean(key, def));
        c.setOnCheckedChangeListener((btn, on) -> {
            sp.edit().putBoolean(key, on).apply();
            if (extra != null) extra.onCheckedChanged(btn, on);
        });
        c.setPadding(0, dp(10), 0, dp(10));
        return c;
    }

    private EditText field(String value, String hint) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setHint(hint);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(Color.parseColor("#6E8296"));
        e.setTextSize(22);
        e.setBackground(round("#1A2430"));
        e.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout.LayoutParams lp = lpMatchWrap();
        lp.topMargin = dp(8);
        e.setLayoutParams(lp);
        return e;
    }

    private TextView text(String s, int spSize, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(spSize);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private GradientDrawable cardBg() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor("#141C26"));
        d.setCornerRadius(dp(16));
        return d;
    }

    private GradientDrawable round(String color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(Color.parseColor(color));
        d.setCornerRadius(dp(12));
        return d;
    }

    private LinearLayout.LayoutParams navLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(64), 1f);
        lp.rightMargin = dp(10);
        return lp;
    }

    private LinearLayout.LayoutParams bindLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(58), 1f);
        lp.leftMargin = dp(8);
        return lp;
    }

    private LinearLayout.LayoutParams lpMatchWrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
