package com.zhensjoke.talker;

import android.content.SharedPreferences;
import android.util.Log;

import java.io.File;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;

/**
 * 把 WAV 送到车外喇叭：
 * 1. 本机 HTTP 提供 /talk.wav
 * 2. Telnet 登录 QNX
 * 3. QNX 用 ftp -o 拉取 WAV
 * 4. wave -a0:4 播放到车外声道
 */
final class QnxPlayer {
    static final String QNX_WAV = "/usr/nfs_share/common/talk.wav";

    private final SharedPreferences sp;
    private Telnet session;

    QnxPlayer(SharedPreferences sp) {
        this.sp = sp;
    }

    synchronized Telnet ensure() throws Exception {
        if (session != null && session.isUsable()) return session;
        close();
        String ip = Prefs.qnxIp(sp);
        Telnet t = new Telnet(ip, Prefs.qnxPort(sp), 3000);
        try {
            t.login("root", Prefs.qnxPwd(sp));
        } catch (Exception e) {
            t.close();
            throw e;
        }
        session = t;
        Log.i("TalkQnx", "QNX 已登录 " + ip);
        return session;
    }

    synchronized void close() {
        if (session != null) {
            session.close();
            session = null;
        }
    }

    String probe() throws Exception {
        Telnet t = new Telnet(Prefs.qnxIp(sp), Prefs.qnxPort(sp), 2500);
        try {
            String banner = t.probe(1500);
            t.login("root", Prefs.qnxPwd(sp));
            String uname = t.run("uname -a 2>/dev/null; echo QNX_OK", 2500);
            return (banner == null ? "" : banner) + " | " + uname;
        } finally {
            t.close();
        }
    }

    boolean play(byte[] wav, int httpPort, long seq, SeqGuard guard) {
        if (wav == null || wav.length < 44) return false;
        String ip = Prefs.qnxIp(sp);
        String url = "http://" + localIpFor(ip) + ":" + httpPort + "/talk.wav";
        int tries = 0;
        while (guard.alive(seq)) {
            try {
                Telnet t = ensure();
                String list = t.run("rm -f " + QNX_WAV + "; ftp -o " + QNX_WAV + " " + url
                        + " 2>&1; ls -l " + QNX_WAV, 9000);
                Log.i("TalkQnx", "WAV 已下载: " + oneLine(list, 160));
                if (!guard.alive(seq)) return false;
                int wait = (int) Math.min(40000, Math.max(6000, Wav.durationMs(wav) + 4000));
                String marker = t.send("slay wave 2>/dev/null; killall wave 2>/dev/null; wave -a0:4 -p100 "
                        + QNX_WAV + " </dev/null 2>&1; echo WAVE_RC=$?; rm -f " + QNX_WAV);
                String result = t.await(marker, wait);
                Log.i("TalkQnx", "播放结束: " + oneLine(result, 200));
                return result.contains("WAVE_RC=0");
            } catch (Exception e) {
                close();
                tries++;
                Log.i("TalkQnx", "第 " + tries + " 次播放失败: " + e);
                if (tries >= 3) return false;
            }
        }
        return false;
    }

    boolean playMusic(File wav, int httpPort, int qnxVol, long seq, SeqGuard guard) {
        if (wav == null || !wav.isFile() || wav.length() < 44) return false;
        String ip = Prefs.qnxIp(sp);
        String url = "http://" + localIpFor(ip) + ":" + httpPort + "/talk.wav";
        int ftpWait = (int) Math.min(120000L, Math.max(15000L, wav.length() / 40L + 12000L));
        int vol = qnxVol < 0 ? 0 : Math.min(100, qnxVol);
        int tries = 0;
        while (guard.alive(seq)) {
            try {
                Telnet t = ensure();
                t.run("slay wave 2>/dev/null; killall wave 2>/dev/null", 3000);
                if (!guard.alive(seq)) return false;
                String list = t.run("rm -f " + QNX_WAV + "; ftp -o " + QNX_WAV + " " + url
                        + " 2>&1; ls -l " + QNX_WAV, ftpWait);
                Log.i("TalkQnx", "音乐 WAV 已下载: " + oneLine(list, 180));
                if (!guard.alive(seq)) return false;
                if (!list.contains(String.valueOf(wav.length()))) {
                    throw new Exception("音频模块没有拉到完整歌曲");
                }
                String started = t.run("wave -a0:4 -p" + vol + " " + QNX_WAV
                        + " </dev/null >/dev/null 2>&1 & echo MUSIC_BG=$?", 5000);
                Log.i("TalkQnx", "音乐后台启动: " + oneLine(started, 160));
                return started.contains("MUSIC_BG=");
            } catch (Exception e) {
                close();
                tries++;
                Log.i("TalkQnx", "第 " + tries + " 次音乐播放失败: " + e);
                if (tries >= 3) return false;
            }
        }
        return false;
    }

    synchronized String scanFactory() throws Exception {
        Telnet t = ensure();
        return t.run(FactorySounds.scanCommand(), 8000);
    }

    synchronized String writeLockSlot(byte[] slot, int httpPort) throws Exception {
        if (slot == null || slot.length != LockSlot.SLOT_BYTES) throw new Exception("锁车音槽位无效");
        long want = LockSlot.posixCksum(slot);
        Telnet t = ensure();
        String url = "http://" + localIpFor(Prefs.qnxIp(sp)) + ":" + httpPort + "/talk.wav";
        String cmd = "mount -uw /; "
                + "mkdir -p /usr/nfs_share/common/b26bak; "
                + "if [ ! -s " + LockSlot.BACKUP + " ] && [ -s " + LockSlot.TARGET + " ]; then cp "
                + LockSlot.TARGET + " " + LockSlot.BACKUP + "; fi; "
                + "rm -f " + QNX_WAV + "; "
                + "ftp -o " + QNX_WAV + " " + url + " 2>&1; "
                + "if [ -s " + QNX_WAV + " ]; then cp " + QNX_WAV + " " + LockSlot.TARGET
                + "; echo CP=$?; chmod 540 " + LockSlot.TARGET + "; cksum " + LockSlot.TARGET + " "
                + LockSlot.BACKUP + "; else echo DL_FAIL; fi; "
                + "rm -f " + QNX_WAV + "; mount -ur /";
        String raw = t.run(cmd, 18000);
        if (raw != null && raw.contains("DL_FAIL")) throw new Exception("音频模块没有拉到新的锁车音");
        Long got = LockSlot.parseCksum(raw);
        if (got == null || got.longValue() != want) {
            throw new Exception("锁车音写入后校验不符，建议立即还原原厂");
        }
        return raw;
    }

    synchronized String restoreLockSlot() throws Exception {
        Telnet t = ensure();
        String raw = t.run("mount -uw /; "
                + "if [ -s " + LockSlot.BACKUP + " ]; then cp " + LockSlot.BACKUP + " " + LockSlot.TARGET
                + "; echo CP=$?; chmod 540 " + LockSlot.TARGET + "; cksum " + LockSlot.TARGET
                + "; else echo NO_BAK; fi; mount -ur /", 10000);
        if (raw != null && raw.contains("NO_BAK")) throw new Exception("音频模块上没有原厂锁车音备份");
        return raw;
    }

    synchronized byte[] pullFactory(String path) throws Exception {
        if (!FactorySounds.allowed(path)) throw new Exception("不允许读取该路径");
        Telnet t = ensure();
        String raw = t.run("echo PULL_BEGIN; uuencode \"" + path + "\" factory.wav; echo PULL_END", 20000);
        byte[] wav = FactoryCodec.decode(raw);
        if (Wav.isWav(wav)) return wav;
        raw = t.run("echo B64_BEGIN; (openssl base64 -in \"" + path + "\" 2>/dev/null || base64 \"" + path + "\"); echo B64_END", 20000);
        wav = FactoryCodec.decode(raw);
        if (Wav.isWav(wav)) return wav;
        throw new Exception("未能从音频模块取回 WAV");
    }

    boolean playFactory(String path) {
        if (path == null || path.isEmpty()) return false;
        try {
            Telnet t = ensure();
            String marker = t.send("slay wave 2>/dev/null; killall wave 2>/dev/null; wave -a0:4 -p100 "
                    + path + " </dev/null 2>&1; echo WAVE_RC=$?");
            String result = t.await(marker, 15000);
            Log.i("TalkQnx", "原厂试听结束: " + oneLine(result, 200));
            return result.contains("WAVE_RC=0");
        } catch (Exception e) {
            close();
            Log.i("TalkQnx", "原厂试听失败: " + e);
            return false;
        }
    }

    void stopWave() {
        try {
            Telnet t = new Telnet(Prefs.qnxIp(sp), Prefs.qnxPort(sp), 2500);
            try {
                t.login("root", Prefs.qnxPwd(sp));
                t.run("slay wave 2>/dev/null; killall wave 2>/dev/null; echo STOP_OK", 3000);
            } finally {
                t.close();
            }
        } catch (Exception e) {
            Log.i("TalkQnx", "停止播放失败: " + e);
        }
        close();
    }

    static String localIpFor(String qnxIp) {
        String fallback = "193.18.1.201";
        String prefix = qnxIp.contains(".") ? qnxIp.substring(0, qnxIp.lastIndexOf('.') + 1) : "";
        String any = null;
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            while (ifs.hasMoreElements()) {
                Enumeration<InetAddress> addrs = ifs.nextElement().getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                    String ip = a.getHostAddress();
                    if (any == null) any = ip;
                    if (!prefix.isEmpty() && ip.startsWith(prefix)) return ip;
                }
            }
        } catch (Exception ignored) {
        }
        return any != null ? any : fallback;
    }

    static String oneLine(String s, int max) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() <= max ? t : t.substring(0, max);
    }

    interface SeqGuard {
        boolean alive(long seq);
    }
}
