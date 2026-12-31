package com.zhensjoke.talker;

import android.util.Log;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * 给手机/电脑访问的上传服务。默认先试 80，被占用再换其他端口。
 */
final class UploadHttp {
    interface Host {
        SoundCatalog catalog();
        MusicStore music();
        File uploadDir();
        File cacheDir();
        String freeSpaceText();
        void onImported(String message);
        String debugDump();
        String logText();
        String factoryIndex();
        String factoryJson();
        byte[] factoryWav(String id);
    }

    static final int[] PORTS = {80, 8080, 8888, 58888, 18080, 28080};
    private static final int MAX_SOUND = 20 * 1024 * 1024;
    private static final int MAX_MUSIC = MusicStore.MAX_IMPORT_BYTES;
    private static final long SOUND_ASK_MS = 60000L;
    private static final long SOUND_MAX_MS = 120000L;

    private final Host host;
    private volatile boolean running;
    private ServerSocket server;
    private int port = -1;

    UploadHttp(Host host) {
        this.host = host;
    }

    int port() {
        return port;
    }

    boolean start() {
        for (int p : PORTS) {
            ServerSocket ss = null;
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new java.net.InetSocketAddress(p));
                server = ss;
                port = p;
                running = true;
                Thread t = new Thread(this::loop, "talk-upload");
                t.setDaemon(true);
                t.start();
                Log.i("TalkUpload", "上传服务已启动，端口 " + p);
                return true;
            } catch (Exception e) {
                Log.i("TalkUpload", "端口 " + p + " 被占用或不可用: " + e.getMessage());
                try { if (ss != null) ss.close(); } catch (Exception ignored) {}
            }
        }
        return false;
    }

    void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        port = -1;
    }

    static boolean portFree(int p) {
        ServerSocket ss = null;
        try {
            ss = new ServerSocket();
            ss.setReuseAddress(true);
            ss.bind(new java.net.InetSocketAddress(p));
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            try { if (ss != null) ss.close(); } catch (Exception ignored) {}
        }
    }

    static String urlForIface(String iface, int port) {
        try {
            NetworkInterface nif = NetworkInterface.getByName(iface);
            if (nif == null || !nif.isUp() || port <= 0) return null;
            Enumeration<InetAddress> addrs = nif.getInetAddresses();
            while (addrs.hasMoreElements()) {
                InetAddress a = addrs.nextElement();
                if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                String ip = a.getHostAddress();
                if (ip == null || ip.startsWith("127.") || ip.startsWith("169.254.") || ip.startsWith("193.18.")) {
                    continue;
                }
                return port == 80 ? "http://" + ip : "http://" + ip + ":" + port;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    static List<String> localUrls(int port) {
        List<String> urls = new ArrayList<>();
        addIfaceUrl(urls, "wlan0", "无线网，手机可访问", port);
        addIfaceUrl(urls, "wifi_br0", "车机热点，连上车机热点后可访问", port);
        if (urls.isEmpty()) {
            urls.add("wlan0 / wifi_br0 当前没有可用地址。请确认车机已连 WiFi，或已打开车机热点。");
        }
        return urls;
    }

    private static void addIfaceUrl(List<String> urls, String iface, String label, int port) {
        try {
            NetworkInterface nif = NetworkInterface.getByName(iface);
            if (nif == null || !nif.isUp()) return;
            Enumeration<InetAddress> addrs = nif.getInetAddresses();
            while (addrs.hasMoreElements()) {
                InetAddress a = addrs.nextElement();
                if (!(a instanceof Inet4Address) || a.isLoopbackAddress()) continue;
                String ip = a.getHostAddress();
                if (ip == null || ip.startsWith("127.") || ip.startsWith("169.254.") || ip.startsWith("193.18.")) {
                    continue;
                }
                String url = (port == 80 ? "http://" + ip : "http://" + ip + ":" + port)
                        + "    （" + iface + " · " + label + "）";
                if (!urls.contains(url)) urls.add(url);
            }
        } catch (Exception ignored) {
        }
    }

    private void loop() {
        while (running) {
            try {
                Socket c = server.accept();
                c.setSoTimeout(300000);
                new Thread(() -> handle(c), "talk-upload-c").start();
            } catch (Exception e) {
                if (!running) return;
            }
        }
    }

    private void handle(Socket c) {
        try {
            BufferedInputStream in = new BufferedInputStream(c.getInputStream());
            ByteArrayOutputStream headBuf = new ByteArrayOutputStream();
            int match = 0;
            while (true) {
                int b = in.read();
                if (b < 0) break;
                headBuf.write(b);
                if (b == '\r' && (match == 0 || match == 2)) match++;
                else if (b == '\n' && (match == 1 || match == 3)) match++;
                else match = 0;
                if (match == 4) break;
                if (headBuf.size() > 16384) break;
            }
            String headerText = headBuf.toString("ISO-8859-1");
            String[] lines = headerText.split("\r\n");
            String first = lines.length > 0 ? lines[0] : "";
            int contentLength = 0;
            String contentType = "";
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i];
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String key = line.substring(0, colon).trim().toLowerCase(Locale.US);
                String val = line.substring(colon + 1).trim();
                if ("content-length".equals(key)) {
                    try { contentLength = Integer.parseInt(val); } catch (Exception ignored) {}
                } else if ("content-type".equals(key)) {
                    contentType = val;
                }
            }

            OutputStream out = c.getOutputStream();
            if (isGet(first, "/") || isGet(first, "/index") || isGet(first, "/index.html")) {
                respond(out, 200, "text/html; charset=utf-8", pageHtml().getBytes("UTF-8"));
                return;
            }
            if (isGet(first, "/list")) {
                respond(out, 200, "application/json; charset=utf-8", listJson().getBytes("UTF-8"));
                return;
            }
            if (isGet(first, "/space")) {
                String json = "{\"free\":\"" + escJson(host.freeSpaceText()) + "\",\"dir\":\""
                        + escJson(host.uploadDir().getAbsolutePath()) + "\"}";
                respond(out, 200, "application/json; charset=utf-8", json.getBytes("UTF-8"));
                return;
            }
            if (isGet(first, "/logs")) {
                String logs = host.logText();
                respond(out, 200, "text/plain; charset=utf-8", (logs == null ? "" : logs).getBytes("UTF-8"));
                return;
            }
            if (isGet(first, "/debug.txt")) {
                String dump = host.debugDump();
                respond(out, 200, "text/plain; charset=utf-8", (dump == null ? "" : dump).getBytes("UTF-8"));
                return;
            }
            if (isGet(first, "/debug")) {
                respond(out, 200, "text/html; charset=utf-8", debugHtml().getBytes("UTF-8"));
                return;
            }
            if (first.startsWith("GET /factory/") && first.contains(".wav")) {
                String id = first.substring("GET /factory/".length());
                int sp = id.indexOf(' ');
                if (sp > 0) id = id.substring(0, sp);
                if (id.endsWith(".wav")) id = id.substring(0, id.length() - 4);
                byte[] wav = host.factoryWav(id);
                if (wav == null) respond(out, 404, "text/plain; charset=utf-8", "还没有拉到这个原厂音频".getBytes("UTF-8"));
                else respond(out, 200, "audio/wav", wav);
                return;
            }
            if (isGet(first, "/factory.json")) {
                String json = host.factoryJson();
                respond(out, 200, "application/json; charset=utf-8", (json == null ? "{}" : json).getBytes("UTF-8"));
                return;
            }
            if (isGet(first, "/factory")) {
                String idx = host.factoryIndex();
                respond(out, 200, "text/html; charset=utf-8", (idx == null ? "" : idx).getBytes("UTF-8"));
                return;
            }
            if (first.startsWith("POST /upload")) {
                handleUpload(first, contentLength, contentType, in, out);
                return;
            }
            if (first.startsWith("POST /move")) {
                handleMove(first, out);
                return;
            }
            respond(out, 404, "text/plain; charset=utf-8", "未找到".getBytes("UTF-8"));
        } catch (Throwable e) {
            Log.i("TalkUpload", "处理请求失败: " + e);
            try {
                String msg = "失败：" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                respond(c.getOutputStream(), 500, "text/plain; charset=utf-8", msg.getBytes("UTF-8"));
            } catch (Exception ignored) {
            }
        } finally {
            try { c.close(); } catch (Exception ignored) {}
        }
    }

    private void handleUpload(String first, int contentLength, String contentType,
                              BufferedInputStream in, OutputStream out) throws Exception {
        if (contentLength <= 0 || contentLength > MAX_MUSIC) {
            respond(out, 400, "text/plain; charset=utf-8", "文件为空或超过 30MB".getBytes("UTF-8"));
            return;
        }
        byte[] body = readExactly(in, contentLength);
        if (body == null) {
            respond(out, 400, "text/plain; charset=utf-8", "上传中断".getBytes("UTF-8"));
            return;
        }
        String name = queryParam(first, "name");
        byte[] fileBytes = body;
        if (contentType.toLowerCase(Locale.US).contains("multipart/form-data")) {
            Multipart part = parseMultipart(contentType, body);
            if (part == null) {
                respond(out, 400, "text/plain; charset=utf-8", "没有找到上传文件".getBytes("UTF-8"));
                return;
            }
            fileBytes = part.data;
            if (name == null || name.isEmpty()) name = part.filename;
        }
        if (fileBytes == null || fileBytes.length < 16) {
            respond(out, 400, "text/plain; charset=utf-8", "文件为空".getBytes("UTF-8"));
            return;
        }
        String kind = queryParam(first, "kind");
        if (!"music".equals(kind)) kind = "sound";
        boolean confirmed = "1".equals(queryParam(first, "confirm"));
        long durationMs = probeUpload(fileBytes, name);
        String reason = "";
        if ("sound".equals(kind) && fileBytes.length > MAX_SOUND) {
            if (durationMs > 0 && durationMs <= SOUND_ASK_MS) {
                respond(out, 400, "text/plain; charset=utf-8", "音效最大 20MB。若是歌曲，请先选音乐再上传".getBytes("UTF-8"));
                return;
            }
            kind = "music";
            reason = "文件超过 20MB，已存到音乐库";
        }
        if ("sound".equals(kind) && durationMs > SOUND_MAX_MS) {
            kind = "music";
            reason = "超过 2 分钟，音效库留不住整段，已存到音乐库";
        } else if ("sound".equals(kind) && durationMs > SOUND_ASK_MS && !confirmed) {
            String json = "{\"ok\":false,\"needConfirm\":true,\"durationMs\":" + durationMs
                    + ",\"message\":\"这段超过 1 分钟，要放到音乐库吗？\"}";
            respond(out, 409, "application/json; charset=utf-8", json.getBytes("UTF-8"));
            return;
        }
        File saved;
        if ("music".equals(kind)) {
            if (fileBytes.length > MAX_MUSIC) {
                respond(out, 400, "text/plain; charset=utf-8", "音乐最大 30MB".getBytes("UTF-8"));
                return;
            }
            host.music().ensureDirs();
            saved = host.music().importBytes(fileBytes, name);
        } else {
            if (fileBytes.length > MAX_SOUND) {
                respond(out, 400, "text/plain; charset=utf-8", "音效最大 20MB".getBytes("UTF-8"));
                return;
            }
            File dir = host.uploadDir();
            host.catalog().ensurePublicDirs();
            if (dir == null || (!dir.exists() && !dir.mkdirs())) {
                respond(out, 400, "text/plain; charset=utf-8", "无法写入 SD 卡 talker/upload 目录".getBytes("UTF-8"));
                return;
            }
            saved = host.catalog().importAudio(dir, fileBytes, name, host.cacheDir());
        }
        String lib = "music".equals(kind) ? "音乐库" : "音效库";
        String msg = "已保存到" + lib + "：" + saved.getName();
        if (!reason.isEmpty()) msg = msg + "。" + reason;
        host.onImported(msg);
        String json = "{\"ok\":true,\"kind\":\"" + kind + "\",\"name\":\"" + escJson(saved.getName())
                + "\",\"durationMs\":" + durationMs + ",\"message\":\"" + escJson(msg) + "\"}";
        respond(out, 200, "application/json; charset=utf-8", json.getBytes("UTF-8"));
    }

    private void handleMove(String first, OutputStream out) throws Exception {
        String from = queryParam(first, "from");
        String file = safeFileName(queryParam(first, "file"));
        if (file.isEmpty()) {
            respond(out, 400, "text/plain; charset=utf-8", "缺少文件名".getBytes("UTF-8"));
            return;
        }
        if ("sound".equals(from)) {
            File src = new File(host.uploadDir(), file);
            if (!src.isFile()) {
                respond(out, 404, "text/plain; charset=utf-8", "音效不存在".getBytes("UTF-8"));
                return;
            }
            byte[] data = SoundCatalog.readFile(src);
            host.music().ensureDirs();
            File dest = host.music().importBytes(data, src.getName());
            if (!src.delete()) {
                dest.delete();
                throw new Exception("音效已复制到音乐库，但原文件删除失败");
            }
            host.catalog().reload();
            String msg = "已从音效库改到音乐库：" + dest.getName();
            host.onImported(msg);
            respond(out, 200, "application/json; charset=utf-8",
                    ("{\"ok\":true,\"kind\":\"music\",\"name\":\"" + escJson(dest.getName())
                            + "\",\"message\":\"" + escJson(msg) + "\"}").getBytes("UTF-8"));
            return;
        }
        if ("music".equals(from)) {
            MusicStore.Track track = null;
            for (MusicStore.Track t : host.music().list()) {
                if (t.file.getName().equals(file)) {
                    track = t;
                    break;
                }
            }
            if (track == null) {
                respond(out, 404, "text/plain; charset=utf-8", "歌曲不存在".getBytes("UTF-8"));
                return;
            }
            byte[] data = SoundCatalog.readFile(track.file);
            File dir = host.uploadDir();
            host.catalog().ensurePublicDirs();
            File dest = host.catalog().importAudio(dir, data, track.file.getName(), host.cacheDir());
            host.music().delete(track);
            String msg = "已从音乐库改到音效库：" + dest.getName();
            if (track.durationMs > SOUND_MAX_MS) msg = msg + "。音效最长保留 120 秒，超出部分已截掉";
            host.onImported(msg);
            respond(out, 200, "application/json; charset=utf-8",
                    ("{\"ok\":true,\"kind\":\"sound\",\"name\":\"" + escJson(dest.getName())
                            + "\",\"message\":\"" + escJson(msg) + "\"}").getBytes("UTF-8"));
            return;
        }
        respond(out, 400, "text/plain; charset=utf-8", "无法识别原来的分类".getBytes("UTF-8"));
    }

    private long probeUpload(byte[] data, String name) {
        File cache = host.cacheDir();
        if (cache != null && !cache.exists()) cache.mkdirs();
        String ext = ".bin";
        if (name != null) {
            String n = name.toLowerCase(Locale.US);
            if (n.endsWith(".wav")) ext = ".wav";
            else if (n.endsWith(".mp3")) ext = ".mp3";
        } else if (Wav.isWav(data)) {
            ext = ".wav";
        } else if (Mp3.looksLikeMp3(name, data)) {
            ext = ".mp3";
        }
        File tmp = null;
        try {
            tmp = File.createTempFile("upload", ext, cache);
            FileOutputStream fos = new FileOutputStream(tmp);
            fos.write(data);
            fos.close();
            return host.music().probeDuration(tmp);
        } catch (Exception e) {
            return 0L;
        } finally {
            if (tmp != null) tmp.delete();
        }
    }

    private static String safeFileName(String name) {
        if (name == null) return "";
        String n = name.trim().replace("\\", "/");
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        if (n.contains("..") || n.isEmpty()) return "";
        return n;
    }

    private static boolean isGet(String first, String path) {
        if (first == null) return false;
        if (first.equals("GET " + path + " HTTP/1.1") || first.equals("GET " + path + " HTTP/1.0")) return true;
        return first.startsWith("GET " + path + " ") || first.startsWith("GET " + path + "?");
    }

    private String pageHtml() {
        String free = esc(host.freeSpaceText());
        return "<!doctype html><html><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>喊话器 · 上传音效和音乐</title>"
                + commonCss()
                + "</head><body>"
                + headerHtml("喊话器 文件传输")
                + "<div class='wrap'>"
                + "<div class='space'>设备可用空间: <span id='free'>" + free + "</span></div>"
                + "<div class='kinds'>"
                + "<button type='button' id='kindSound' class='on'>上传到音效库</button>"
                + "<button type='button' id='kindMusic'>上传到音乐库</button>"
                + "</div>"
                + "<div class='card' id='drop'>"
                + "<input type='file' id='file' accept='.wav,.mp3,audio/*' multiple hidden>"
                + "<button type='button' id='pick'>上传文件</button>"
                + "<p class='hint'>点击上传，或者拖拽文件到这里</p>"
                + "<p class='sub' id='kindHint'>默认保存到音效库。音效最大 20MB，最长保留 120 秒。超过 2 分钟会自动改存音乐库；1 到 2 分钟会先问你。</p>"
                + "<pre id='msg'>就绪</pre>"
                + "</div>"
                + "<div class='listbox'><h3>刚上传</h3><ul id='recent'><li>还没有新上传</li></ul></div>"
                + "<div class='listbox'><h3>当前音效</h3><ul id='sounds'><li>正在读取…</li></ul></div>"
                + "<div class='listbox'><h3>当前音乐</h3><ul id='music'><li>正在读取…</li></ul></div>"
                + "<p class='debug'><a href='/debug'>调试</a></p>"
                + "</div>"
                + footerHtml()
                + "<script>"
                + "var drop=document.getElementById('drop');"
                + "var file=document.getElementById('file');"
                + "var msg=document.getElementById('msg');"
                + "var kind='sound';"
                + "var recent=[];"
                + "function setMsg(t){msg.textContent=t;}"
                + "function setKind(k){kind=k;"
                + "document.getElementById('kindSound').className=k==='sound'?'on':'';"
                + "document.getElementById('kindMusic').className=k==='music'?'on':'';"
                + "document.getElementById('kindHint').textContent=k==='music'"
                + "?'将保存到音乐库，保留整首。音乐最大 30MB。'"
                + ":'默认保存到音效库。音效最大 20MB，最长保留 120 秒。超过 2 分钟会自动改存音乐库；1 到 2 分钟会先问你。';}"
                + "function refreshSpace(){fetch('/space').then(function(r){return r.json();}).then(function(j){"
                + "if(j&&j.free)document.getElementById('free').textContent=j.free;}).catch(function(){});}"
                + "function addMove(li,from,file){var b=document.createElement('button');b.type='button';b.className='move';"
                + "b.textContent=from==='sound'?'改到音乐库':'改到音效库';"
                + "b.onclick=function(){moveItem(from,file);};li.appendChild(b);}"
                + "function fillList(id,arr,empty,from){var ul=document.getElementById(id);ul.innerHTML='';"
                + "if(!arr||!arr.length){ul.innerHTML='<li>'+empty+'</li>';return;}"
                + "for(var i=0;i<arr.length;i++){var it=arr[i];var li=document.createElement('li');"
                + "li.appendChild(document.createTextNode((it.group?it.group+' · ':'')+(it.name||'')+(it.duration?(' · '+it.duration):'')));"
                + "if(it.movable&&it.file)addMove(li,from,it.file);ul.appendChild(li);}}"
                + "function refreshList(){fetch('/list').then(function(r){return r.json();}).then(function(j){"
                + "fillList('sounds',j&&j.sounds,'当前还没有音效','sound');"
                + "fillList('music',j&&j.music,'当前还没有音乐','music');"
                + "}).catch(function(){});}"
                + "function renderRecent(){var ul=document.getElementById('recent');ul.innerHTML='';"
                + "if(!recent.length){ul.innerHTML='<li>还没有新上传</li>';return;}"
                + "for(var i=0;i<recent.length;i++){var it=recent[i];var li=document.createElement('li');"
                + "li.appendChild(document.createTextNode((it.kind==='music'?'音乐库':'音效库')+' · '+(it.name||'')+' · '+(it.message||'')));"
                + "if(it.name)addMove(li,it.kind,it.name);ul.appendChild(li);}}"
                + "function moveItem(from,file){setMsg('正在改到另一边…');"
                + "fetch('/move?from='+encodeURIComponent(from)+'&file='+encodeURIComponent(file),{method:'POST'})"
                + ".then(function(r){return r.json().then(function(j){if(!r.ok||!j||!j.ok)throw new Error((j&&j.message)||('HTTP '+r.status));return j;});})"
                + ".then(function(j){setMsg(j.message||'已改分类');"
                + "for(var i=0;i<recent.length;i++){if(recent[i].name===file){recent[i].kind=j.kind;recent[i].name=j.name;recent[i].message=j.message;}}"
                + "renderRecent();refreshList();refreshSpace();})"
                + ".catch(function(e){setMsg('失败：'+(e&&e.message?e.message:e));});}"
                + "function probeDuration(f){return new Promise(function(resolve){"
                + "var url=URL.createObjectURL(f);var a=new Audio();a.preload='metadata';"
                + "var done=false;function finish(v){if(done)return;done=true;try{URL.revokeObjectURL(url);}catch(e){}resolve(v||0);}"
                + "a.onloadedmetadata=function(){finish(isFinite(a.duration)?Math.round(a.duration*1000):0);};"
                + "a.onerror=function(){finish(0);};setTimeout(function(){finish(0);},4000);a.src=url;});}"
                + "function uploadOne(f,useKind,confirm){return fetch('/upload?name='+encodeURIComponent(f.name)"
                + "+'&kind='+encodeURIComponent(useKind)+(confirm?'&confirm=1':''),{method:'POST',"
                + "headers:{'Content-Type':'application/octet-stream'},body:f}).then(function(r){"
                + "return r.text().then(function(t){var j=null;try{j=JSON.parse(t);}catch(e){}"
                + "if(r.status===409&&j&&j.needConfirm){var err=new Error(j.message||'需要确认');err.needConfirm=true;throw err;}"
                + "if(!r.ok)throw new Error((j&&j.message)||t||('HTTP '+r.status));return j||{ok:true,message:t,kind:useKind,name:f.name};});});}"
                + "function uploadFiles(files){if(!files||!files.length){setMsg('请先选择文件');return;}"
                + "var i=0;function next(){if(i>=files.length){setMsg('全部上传完成');refreshSpace();refreshList();renderRecent();return;}"
                + "var f=files[i++];setMsg('正在检查 '+f.name+' （'+i+'/'+files.length+'）');"
                + "probeDuration(f).then(function(dur){var useKind=kind;var confirm=false;"
                + "if(useKind==='sound'&&dur>120000){useKind='music';}"
                + "else if(useKind==='sound'&&dur>60000){"
                + "if(window.confirm(f.name+' 超过 1 分钟，要放到音乐库吗？'))useKind='music';else confirm=true;}"
                + "setMsg('正在上传 '+f.name+' （'+i+'/'+files.length+'）');"
                + "return uploadOne(f,useKind,confirm).catch(function(e){"
                + "if(e&&e.needConfirm){if(window.confirm(f.name+' 超过 1 分钟，要放到音乐库吗？'))return uploadOne(f,'music',true);"
                + "return uploadOne(f,'sound',true);}throw e;});})"
                + ".then(function(j){recent.unshift({kind:j.kind||kind,name:j.name||f.name,message:j.message||'已上传'});renderRecent();next();})"
                + ".catch(function(e){setMsg('失败：'+(e&&e.message?e.message:e));});}next();}"
                + "document.getElementById('kindSound').onclick=function(){setKind('sound');};"
                + "document.getElementById('kindMusic').onclick=function(){setKind('music');};"
                + "document.getElementById('pick').onclick=function(){file.click();};"
                + "file.onchange=function(){uploadFiles(file.files);file.value='';};"
                + "drop.ondragover=function(e){e.preventDefault();drop.classList.add('over');};"
                + "drop.ondragleave=function(){drop.classList.remove('over');};"
                + "drop.ondrop=function(e){e.preventDefault();drop.classList.remove('over');uploadFiles(e.dataTransfer.files);};"
                + "refreshList();"
                + "</script></body></html>";
    }

    private String debugHtml() {
        return "<!doctype html><html><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>喊话器 · 调试</title>"
                + commonCss()
                + "<style>pre{white-space:pre-wrap;word-break:break-all;background:#f7f7f7;border:1px solid #e5e5e5;"
                + "border-radius:8px;padding:12px;min-height:80px} .tools a{margin-right:14px}</style>"
                + "</head><body>"
                + headerHtml("喊话器 调试信息")
                + "<div class='wrap'>"
                + "<p class='tools'><a href='/'>返回上传</a><a href='/debug.txt'>下载诊断文字</a>"
                + "<a href='/logs'>下载运行日志</a><a href='/factory'>原厂音频页</a></p>"
                + "<div class='listbox'><h3>原厂音频</h3><p id='factoryStatus'>正在读取…</p><ul id='factoryList'></ul></div>"
                + "<div class='listbox'><h3>诊断信息</h3><pre id='debugBox'>正在读取…</pre></div>"
                + "<div class='listbox'><h3>运行日志</h3><pre id='logBox'>正在读取…</pre></div>"
                + "</div>"
                + footerHtml()
                + "<script>"
                + "function loadFactory(){fetch('/factory.json').then(function(r){return r.json();}).then(function(j){"
                + "document.getElementById('factoryStatus').textContent=(j&&j.status)||'';"
                + "var ul=document.getElementById('factoryList');ul.innerHTML='';"
                + "var arr=(j&&j.items)||[];if(!arr.length){ul.innerHTML='<li>还没有原厂音频信息</li>';return;}"
                + "for(var i=0;i<arr.length;i++){var it=arr[i];var li=document.createElement('li');"
                + "li.textContent=(it.name||'')+' · '+(it.detail||'');"
                + "if(it.exists){var a=document.createElement('a');a.href='/factory/'+encodeURIComponent(it.id)+'.wav';"
                + "a.textContent='  下载 '+it.id+'.wav';a.style.marginLeft='8px';li.appendChild(a);}ul.appendChild(li);}"
                + "}).catch(function(e){document.getElementById('factoryStatus').textContent='读取失败：'+e;});}"
                + "function loadText(url,id){fetch(url).then(function(r){return r.text();}).then(function(t){"
                + "document.getElementById(id).textContent=t||'（空）';}).catch(function(e){"
                + "document.getElementById(id).textContent='读取失败：'+e;});}"
                + "function refresh(){loadFactory();loadText('/debug.txt','debugBox');loadText('/logs','logBox');}"
                + "refresh();setInterval(refresh,4000);"
                + "</script></body></html>";
    }

    private static String headerHtml(String title) {
        return "<div class='top'><div class='brand'><span class='logo'>◉</span>" + esc(title) + "</div></div>";
    }

    private static String footerHtml() {
        return "<div class='foot'><a href='https://blog.fyun.org'>喊话器</a> · 版权所有 · "
                + "<a href='https://blog.fyun.org'>https://blog.fyun.org</a></div>";
    }

    private static String commonCss() {
        return "<style>"
                + "*{box-sizing:border-box}body{margin:0;font-family:'Microsoft YaHei',sans-serif;background:#f2f2f2;color:#333;}"
                + ".top{background:#2f6fdb;color:#fff;height:64px;display:flex;align-items:center;justify-content:center;}"
                + ".brand{font-size:24px;letter-spacing:1px}.logo{margin-right:10px;font-size:22px}"
                + ".wrap{max-width:920px;margin:0 auto;padding:28px 20px 80px}"
                + ".space{text-align:right;color:#9a9a9a;margin-bottom:12px}"
                + ".card{background:#f7f7f7;border:1px solid #ececec;border-radius:10px;min-height:280px;"
                + "display:flex;flex-direction:column;align-items:center;justify-content:center;"
                + "box-shadow:0 8px 24px rgba(0,0,0,.08);padding:36px 20px}"
                + ".card.over{outline:2px dashed #2f6fdb;background:#f3f8ff}"
                + "#pick{background:#22c55e;color:#fff;border:0;border-radius:6px;font-size:28px;padding:14px 56px;cursor:pointer}"
                + ".hint{color:#b0b0b0;font-size:20px;margin:16px 0 6px}.sub{color:#9a9a9a;margin:0 0 12px;text-align:center}"
                + "pre{margin:8px 0 0;color:#666;background:transparent;min-height:24px;white-space:pre-wrap}"
                + ".kinds{display:flex;gap:12px;margin:0 0 14px}"
                + ".kinds button{flex:1;border:0;border-radius:8px;padding:14px 10px;font-size:20px;cursor:pointer;background:#d9e2ef;color:#234}"
                + ".kinds button.on{background:#2f6fdb;color:#fff}"
                + ".listbox{margin-top:22px;background:#fff;border-radius:10px;padding:16px 18px;box-shadow:0 2px 10px rgba(0,0,0,.04)}"
                + ".listbox h3{margin:0 0 8px}.listbox ul{margin:0;padding-left:20px;line-height:1.8}"
                + ".move{margin-left:10px;border:0;border-radius:6px;background:#2f6fdb;color:#fff;padding:4px 10px;cursor:pointer}"
                + ".debug,.tools{text-align:center;margin-top:22px}.debug a,.tools a,.foot a{color:#2f6fdb;text-decoration:none}"
                + ".foot{position:fixed;left:0;right:0;bottom:0;text-align:center;padding:14px;color:#2f6fdb;background:#f2f2f2}"
                + "</style>";
    }

    private String listJson() {
        host.catalog().reload();
        StringBuilder sb = new StringBuilder("{\"sounds\":[");
        boolean first = true;
        for (SoundCatalog.Sound s : host.catalog().all()) {
            if (!first) sb.append(',');
            first = false;
            String file = "";
            if (s.local && s.id != null) {
                file = new File(s.id).getName();
            }
            sb.append("{\"name\":\"").append(escJson(s.name)).append("\",\"group\":\"")
                    .append(escJson(s.group)).append("\",\"file\":\"").append(escJson(file))
                    .append("\",\"movable\":").append(s.local).append('}');
        }
        sb.append("],\"music\":[");
        first = true;
        for (MusicStore.Track t : host.music().list()) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"name\":\"").append(escJson(t.name)).append("\",\"file\":\"")
                    .append(escJson(t.file.getName())).append("\",\"duration\":\"")
                    .append(escJson(t.durationMs > 0 ? Wav.clock(t.durationMs) : ""))
                    .append("\",\"movable\":true}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private static Multipart parseMultipart(String contentType, byte[] body) throws Exception {
        String boundKey = "boundary=";
        int ix = contentType.toLowerCase(Locale.US).indexOf(boundKey);
        if (ix < 0) return null;
        String boundary = contentType.substring(ix + boundKey.length()).trim();
        if (boundary.startsWith("\"") && boundary.endsWith("\"") && boundary.length() >= 2) {
            boundary = boundary.substring(1, boundary.length() - 1);
        }
        byte[] mark = ("--" + boundary).getBytes("ISO-8859-1");
        int pos = indexOf(body, mark, 0);
        Multipart filePart = null;
        while (pos >= 0) {
            int next = indexOf(body, mark, pos + mark.length);
            if (next < 0) break;
            int partStart = pos + mark.length;
            if (partStart + 1 < body.length && body[partStart] == '-' && body[partStart + 1] == '-') break;
            if (partStart + 1 < body.length && body[partStart] == '\r' && body[partStart + 1] == '\n') partStart += 2;
            int headerEnd = indexOf(body, new byte[]{'\r', '\n', '\r', '\n'}, partStart);
            if (headerEnd < 0 || headerEnd > next) {
                pos = next;
                continue;
            }
            String headers = new String(body, partStart, headerEnd - partStart, "ISO-8859-1");
            int dataStart = headerEnd + 4;
            int dataEnd = next;
            if (dataEnd >= 2 && body[dataEnd - 2] == '\r' && body[dataEnd - 1] == '\n') dataEnd -= 2;
            byte[] data = new byte[Math.max(0, dataEnd - dataStart)];
            System.arraycopy(body, dataStart, data, 0, data.length);
            String disp = headerValue(headers, "content-disposition");
            String filename = dispAttr(disp, "filename");
            if (filename != null && filename.length() > 0) {
                filePart = new Multipart();
                filePart.filename = filename;
                filePart.data = data;
            }
            pos = next;
        }
        return filePart;
    }

    private static String headerValue(String headers, String key) {
        String[] lines = headers.split("\r\n");
        for (String line : lines) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase(key)) {
                return line.substring(c + 1).trim();
            }
        }
        return "";
    }

    private static String dispAttr(String disp, String key) {
        if (disp == null) return "";
        String[] parts = disp.split(";");
        for (String p : parts) {
            String t = p.trim();
            if (t.toLowerCase(Locale.US).startsWith(key + "=")) {
                String v = t.substring(key.length() + 1).trim();
                if (v.startsWith("\"") && v.endsWith("\"") && v.length() >= 2) v = v.substring(1, v.length() - 1);
                return v;
            }
        }
        return "";
    }

    private static int indexOf(byte[] data, byte[] pat, int from) {
        outer:
        for (int i = from; i <= data.length - pat.length; i++) {
            for (int j = 0; j < pat.length; j++) {
                if (data[i + j] != pat[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static byte[] readExactly(BufferedInputStream in, int n) throws Exception {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) return null;
            off += r;
        }
        return buf;
    }

    private static String queryParam(String first, String key) {
        int q = first.indexOf('?');
        if (q < 0) return "";
        int sp = first.indexOf(' ', q);
        String query = sp > q ? first.substring(q + 1, sp) : first.substring(q + 1);
        String[] parts = query.split("&");
        for (String p : parts) {
            int eq = p.indexOf('=');
            if (eq <= 0) continue;
            if (key.equals(p.substring(0, eq))) {
                try { return URLDecoder.decode(p.substring(eq + 1), "UTF-8"); }
                catch (Exception e) { return p.substring(eq + 1); }
            }
        }
        return "";
    }

    private static void respond(OutputStream out, int code, String type, byte[] body) throws Exception {
        String reason = code == 200 ? "OK" : (code == 404 ? "Not Found" : (code == 409 ? "Conflict" : "Bad Request"));
        String hdr = "HTTP/1.0 " + code + " " + reason + "\r\nContent-Type: " + type
                + "\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n";
        out.write(hdr.getBytes("US-ASCII"));
        out.write(body);
        out.flush();
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String escJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static final class Multipart {
        String filename;
        byte[] data;
    }
}
