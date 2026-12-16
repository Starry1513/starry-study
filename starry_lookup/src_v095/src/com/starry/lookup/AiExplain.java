package com.starry.lookup;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.media.browse.MediaBrowser;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 点词时的 AI 语境意：
 * 1. 先问欧路（LSPosed 模块 com.starry.eudicai 在欧路进程里调用欧路自己的 AI，用你已登录的会员），结果边生成边回来；
 * 2. 欧路几秒内没反应 / 报错 → 改用 DeepSeek（你自己的 key）；
 * 3. 生成完存本地缓存：同一句里的同一个词不再重复请求。
 * 每次点词最多一个请求，不预取。
 */
public class AiExplain {
  static final String T = "StarryLookupAI";
  static final String EUDIC = "com.eusoft.eudic";
  static final String A_EXPLAIN = "com.starry.eudicai.EXPLAIN", A_CANCEL = "com.starry.eudicai.CANCEL", A_PING = "com.starry.eudicai.PING";
  static final String A_REPLY = "com.starry.lookup.EXPLAIN_CHUNK";
  static final int CACHE_MAX = 600;

  public interface Listener { void on(String text, String src, boolean done, String err); }

  final Context c;
  final Handler h = new Handler(Looper.getMainLooper());
  final SharedPreferences sp;
  final LinkedHashMap<String, String[]> cache = new LinkedHashMap<String, String[]>(64, 0.75f, true);
  boolean cacheLoaded;

  volatile String curId; Listener cur; String word, sent, key;
  boolean eudicPhase, gotEudic;
  volatile HttpURLConnection dsConn;
  int seq;

  AiExplain(Context ctx) {
    c = ctx; sp = ctx.getSharedPreferences("look", Context.MODE_PRIVATE);
    c.registerReceiver(rcv, new IntentFilter(A_REPLY));
    new Thread(new Runnable() { public void run() { loadCache(); } }).start();
  }

  void destroy() { cancel(); try { c.unregisterReceiver(rcv); } catch (Exception ignored) {} }

  static String cacheKey(String w, String s) { return w.toLowerCase() + "\u0001" + (s == null ? "" : s.trim()); }

  // ───────── 请求 ─────────
  void request(String w, String s, Listener l) {
    cancel();
    word = w; sent = s == null ? "" : s; key = cacheKey(w, sent); cur = l;
    String[] hit;
    synchronized (cache) { hit = cache.get(key); }
    if (hit != null) { l.on(hit[1], hit[0] + " · 已缓存", true, null); cur = null; return; }
    final String id = (++seq) + "_" + SystemClock.uptimeMillis();
    curId = id; gotEudic = false;
    if (!sp.getBoolean("ai_eudic", true)) { deepseek(id, null); return; }
    eudicPhase = true;
    final String w0 = w;
    final boolean cold = SystemClock.uptimeMillis() - lastPong > 45000;
    l.on("", cold ? "欧路 AI · 叫醒欧路…" : "欧路 AI", false, null);
    // 欧路 1.5 秒内叫不醒（玩游戏时 ColorOS 会把它冻住、连网也断）：别干等，直接 DeepSeek；后台继续叫它，下一个词再用它
    ensureEudic(new Runnable() { public void run() {
      if (!id.equals(curId) || !eudicPhase) return;
      if (SystemClock.uptimeMillis() - lastPong > 45000) { eudicPhase = false; deepseek(id, "欧路被系统冻住了"); return; }
      if (cur != null && cold) cur.on("", "欧路 AI", false, null);
      try {
        c.sendBroadcast(new Intent(A_EXPLAIN).setPackage(EUDIC).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra("id", id).putExtra("word", w0).putExtra("sent", sent).putExtra("lang", "en").putExtra("reply_pkg", c.getPackageName()));
      } catch (Exception e) { Log.w(T, "send", e); deepseek(id, "发不出请求：" + e.getMessage()); return; }
      final int sec = sp.getInt("ai_wait", 6);
      h.postDelayed(new Runnable() { public void run() {
        if (id.equals(curId) && eudicPhase && !gotEudic) { cancelEudic(id); deepseek(id, "欧路 " + sec + " 秒没反应"); }
      } }, sec * 1000L);
    } });
  }

  // ───────── 叫醒欧路 ─────────
  // 欧路被系统清掉（进程没了）或被 ColorOS 冻住时，发给它的广播没人接，只能干等超时。
  // 办法：45 秒内没听到它回应，就先静默 PING 一下；0.7 秒没回就绑定一下欧路公开的媒体浏览服务
  // （和蓝牙/车机连播放器同一个接口，不弹界面、不播放），系统会把欧路进程拉起来 / 解冻，模块随之注册好，再接着 PING，最多等 5 秒。
  long lastPong; boolean silentPing; Runnable afterPong; MediaBrowser mb;
  void ensureEudic(final Runnable then) {
    if (SystemClock.uptimeMillis() - lastPong < 45000) { if (then != null) then.run(); return; }
    final long start = SystemClock.uptimeMillis();
    final Runnable go = new Runnable() { boolean ran; public void run() { if (ran) return; ran = true; if (then != null) then.run(); } };
    afterPong = go; silentPing = true; sendPing();
    h.postDelayed(new Runnable() { int n; public void run() {
      if (afterPong != go) return;                    // 已经回应了
      if (n == 0) { rootWake(false); wake(); hubWake(); }
      if (SystemClock.uptimeMillis() - start > (then == null ? 5500 : 1500)) { afterPong = null; silentPing = false; Log.w(T, "欧路叫不醒"); go.run(); return; }
      n++; silentPing = true; sendPing(); h.postDelayed(this, 600);
    } }, 700);
  }
  void sendPing() { try { c.sendBroadcast(new Intent(A_PING).setPackage(EUDIC).addFlags(Intent.FLAG_RECEIVER_FOREGROUND).putExtra("reply_pkg", c.getPackageName())); } catch (Exception ignored) {} }
  void wake() {
    try {
      if (mb != null) try { mb.disconnect(); } catch (Exception ignored) {}
      final MediaBrowser b = mb = new MediaBrowser(c, new ComponentName(EUDIC, "com.eusoft.dict.service.WordCardPlayService"),
          new MediaBrowser.ConnectionCallback() {
            @Override public void onConnected() { Log.i(T, "欧路媒体服务已连上（进程已拉起）"); }
            @Override public void onConnectionFailed() { Log.w(T, "欧路媒体服务连不上"); }
            @Override public void onConnectionSuspended() { Log.w(T, "欧路被系统清掉了"); lastPong = 0; if (holdEudic) h.postDelayed(new Runnable() { public void run() { if (holdEudic) { rootWake(false); wake(); hubWake(); } } }, 1500); }
          }, null);
      b.connect();
      // 连上了就一直连着（取词开着的时候）：欧路被我们绑定着，系统就不会把它当「空的后台进程」随手清掉
      h.postDelayed(new Runnable() { public void run() { if (!b.isConnected() || !holdEudic) { try { b.disconnect(); } catch (Exception ignored) {} if (mb == b) mb = null; } } }, 8000);
      Log.i(T, "叫醒欧路");
    } catch (Exception e) { Log.w(T, "wake", e); }
  }
  /** 打开取词那一刻：立刻用本机 Root 解冻并静默唤醒后台欧路，同时绑定媒体服务保活（关掉取词就松开，让系统正常冻结省电） */
  boolean holdEudic;
  long lastRootWake;
  static final String ROOT_UNFREEZE =
      "P=com.eusoft.eudic; "
      + "pm enable $P >/dev/null 2>&1; pm unsuspend $P >/dev/null 2>&1; "
      + "U=$(stat -c %u /data/data/$P 2>/dev/null); "
      + "if [ -n \"$U\" ]; then for f in /sys/fs/cgroup/apps/uid_$U/cgroup.freeze /sys/fs/cgroup/uid_$U/cgroup.freeze /sys/fs/cgroup/apps/uid_$U/pid_*/cgroup.freeze; do [ -w \"$f\" ] && echo 0 > \"$f\" 2>/dev/null; done; fi; "
      + "PID=$(pidof $P); [ -n \"$PID\" ] && kill -CONT $PID 2>/dev/null; "
      + "cmd deviceidle tempwhitelist -d 300000 $P >/dev/null 2>&1; "
      + "am startservice -n $P/com.eusoft.dict.service.WordCardPlayService >/dev/null 2>&1; "
      + "pidof $P >/dev/null || am broadcast -n $P/androidx.profileinstaller.ProfileInstallReceiver -a androidx.profileinstaller.action.BENCHMARK_OPERATION >/dev/null 2>&1";

  void rootWake(final boolean thenPing) {
    if (SystemClock.uptimeMillis() - lastRootWake < 2000) return;
    lastRootWake = SystemClock.uptimeMillis();
    new Thread(new Runnable() { public void run() {
      try {
        Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", ROOT_UNFREEZE});
        int code = p.waitFor();
        Log.i(T, "本机 Root 解冻欧路 exit=" + code);
        if (code == 0) {
          h.post(new Runnable() { public void run() {
            if (holdEudic && (mb == null || !mb.isConnected())) wake();
            if (thenPing) { silentPing = true; sendPing(); }
          } });
        }
      } catch (Throwable e) {
        Log.w(T, "本机 Root 解冻失败（未授 Root 或无 su）：" + e.getMessage());
      }
    } }).start();
  }

  void prewarm() {
    holdEudic = true;
    rootWake(true);
    ensureEudic(new Runnable() { public void run() { if (mb == null || !mb.isConnected()) wake(); } });
  }
  void release() { holdEudic = false; if (mb != null) try { mb.disconnect(); } catch (Exception ignored) {} mb = null; }
  // 欧路进程没了，而 ColorOS 不让我们把别的 App 拉起来（关联启动被拦）：请电脑上的群星中台用 root 拉一下
  long lastHubWake;
  void hubWake() {
    if (SystemClock.uptimeMillis() - lastHubWake < 4000) return;
    lastHubWake = SystemClock.uptimeMillis();
    new Thread(new Runnable() { public void run() {
      try { JSONObject o = new JSONObject(); o.put("pkg", EUDIC); o.put("device", NbHub.device()); NbHub.post(c, "/api/notebook/wake", o); Log.i(T, "请中台拉起欧路"); }
      catch (Exception e) { Log.w(T, "中台拉不了：" + e.getMessage()); }
    } }).start();
  }

  void cancel() {
    if (curId != null && eudicPhase) cancelEudic(curId);
    curId = null; cur = null; eudicPhase = false;
    HttpURLConnection k = dsConn; dsConn = null;
    if (k != null) new Thread(new Runnable() { public void run() { try { k.disconnect(); } catch (Exception ignored) {} } }).start();
  }

  void cancelEudic(String id) {
    eudicPhase = false;
    try { c.sendBroadcast(new Intent(A_CANCEL).setPackage(EUDIC).putExtra("id", id)); } catch (Exception ignored) {}
  }

  boolean pinged;
  void ping() {
    wake();
    try { c.sendBroadcast(new Intent(A_PING).setPackage(EUDIC).putExtra("reply_pkg", c.getPackageName())); }
    catch (Exception e) { Toast.makeText(c, "发不出去：" + e.getMessage(), Toast.LENGTH_LONG).show(); return; }
    h.postDelayed(new Runnable() { public void run() {
      if (!pinged) Toast.makeText(c, "欧路没回应：确认欧路在运行、LSPosed 里「群星·欧路 AI」已启用并作用于欧路", Toast.LENGTH_LONG).show();
      pinged = false;
    } }, 4000);
  }

  final BroadcastReceiver rcv = new BroadcastReceiver() {
    @Override public void onReceive(Context x, Intent i) {
      String id = i.getStringExtra("id");
      String text = i.getStringExtra("text"); if (text == null) text = "";
      String err = i.getStringExtra("error");
      boolean done = i.getBooleanExtra("done", false);
      if ("ping".equals(id)) {
        lastPong = SystemClock.uptimeMillis();
        if (silentPing) { silentPing = false; Runnable r = afterPong; afterPong = null; if (r != null) h.post(r); return; }
        pinged = true;
        Toast.makeText(c, err == null ? "欧路 AI 模块就绪 ✓" : err, Toast.LENGTH_LONG).show();
        return;
      }
      if (id == null || !id.equals(curId) || !eudicPhase || cur == null) return;
      if (err != null && text.isEmpty()) { eudicPhase = false; deepseek(id, "欧路：" + err); return; }
      gotEudic = true;
      cur.on(text, "欧路 AI", done, err);
      if (done) {
        eudicPhase = false;
        if (err == null && !text.trim().isEmpty()) put(key, "欧路 AI", text);
        curId = null; cur = null;
      }
    }
  };

  // ───────── DeepSeek 备用 ─────────
  static final String PROMPT = "你是英语词汇老师。用户给出一个英文单词和它所在的句子。请用简体中文说明这个词在这句话里的具体意思（语境意）："
      + "第一句直接给出词性和语境意；然后用一两句话说明为什么是这个意思；有固定搭配或习语就一并指出。不要寒暄，不要翻译整句，不超过 120 字。";

  void deepseek(final String id, final String why) {
    final Listener l = cur;
    if (l == null) return;
    final String k = sp.getString("ds_key", "").trim();
    if (k.isEmpty()) {
      l.on("", "", true, (why == null ? "" : why + "；") + "没有设置 DeepSeek key（在群星「API 设置」里填）");
      curId = null; cur = null; return;
    }
    final String model = sp.getString("ds_model", "deepseek-chat");
    final String w = word, s = sent, ky = key;
    final String src = "DeepSeek" + (why == null ? "" : "（" + why + "）");
    l.on("", src, false, null);
    new Thread(new Runnable() { public void run() {
      StringBuilder acc = new StringBuilder();
      String err = null;
      long last = 0;
      try {
        JSONObject body = new JSONObject();
        body.put("model", model); body.put("stream", true); body.put("temperature", 0.3); body.put("max_tokens", 400);
        JSONArray msgs = new JSONArray();
        msgs.put(new JSONObject().put("role", "system").put("content", PROMPT));
        msgs.put(new JSONObject().put("role", "user").put("content", "单词：" + w + "\n句子：" + (s.isEmpty() ? "（没有句子）" : s)));
        body.put("messages", msgs);
        HttpURLConnection conn = (HttpURLConnection) new URL("https://api.deepseek.com/chat/completions").openConnection();
        dsConn = conn;
        conn.setConnectTimeout(8000); conn.setReadTimeout(30000); conn.setDoOutput(true); conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "application/json");
        conn.setRequestProperty("Authorization", "Bearer " + k);
        try (OutputStream o = conn.getOutputStream()) { o.write(body.toString().getBytes("UTF-8")); }
        int code = conn.getResponseCode();
        if (code != 200) {
          String m = "";
          try (BufferedReader r = new BufferedReader(new InputStreamReader(conn.getErrorStream(), "UTF-8"))) { String ln; while ((ln = r.readLine()) != null) m += ln; } catch (Exception ignored) {}
          try { m = new JSONObject(m).getJSONObject("error").getString("message"); } catch (Exception ignored) {}
          throw new Exception("DeepSeek 返回 " + code + (m.isEmpty() ? "" : "：" + m));
        }
        try (BufferedReader r = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
          String ln;
          while ((ln = r.readLine()) != null) {
            if (!id.equals(curId)) return;
            if (!ln.startsWith("data:")) continue;
            String d = ln.substring(5).trim();
            if (d.equals("[DONE]")) break;
            try {
              JSONObject delta = new JSONObject(d).getJSONArray("choices").getJSONObject(0).optJSONObject("delta");
              String piece = delta == null ? null : delta.optString("content", null);
              if (piece != null && !piece.equals("null")) acc.append(piece);
            } catch (Exception ignored) {}
            long now = SystemClock.uptimeMillis();
            if (now - last > 100) { last = now; post(id, l, acc.toString(), src, false, null); }
          }
        }
      } catch (Exception e) { err = e.getMessage() == null ? e.toString() : e.getMessage(); }
      finally { dsConn = null; }
      if (!id.equals(curId)) return;
      final String txt = acc.toString(), fe = err;
      if (fe == null && !txt.trim().isEmpty()) put(ky, "DeepSeek", txt);
      post(id, l, txt, src, true, fe);
    } }).start();
  }

  void post(final String id, final Listener l, final String text, final String src, final boolean done, final String err) {
    h.post(new Runnable() { public void run() {
      if (!id.equals(curId)) return;
      l.on(text, src, done, err);
      if (done) { curId = null; cur = null; }
    } });
  }

  // ───────── 本地缓存 ─────────
  File cacheFile() { return new File(c.getFilesDir(), "ai_cache.json"); }

  void loadCache() {
    try (FileInputStream in = new FileInputStream(cacheFile())) {
      byte[] b = new byte[(int) cacheFile().length()]; int n = 0; while (n < b.length) { int k = in.read(b, n, b.length - n); if (k < 0) break; n += k; }
      JSONArray a = new JSONArray(new String(b, 0, n, "UTF-8"));
      synchronized (cache) { for (int i = 0; i < a.length(); i++) { JSONArray e = a.getJSONArray(i); cache.put(e.getString(0), new String[]{e.getString(1), e.getString(2)}); } }
    } catch (Exception ignored) {}
    cacheLoaded = true;
  }

  void put(String k, String src, String text) {
    synchronized (cache) {
      cache.put(k, new String[]{src, text});
      Iterator<Map.Entry<String, String[]>> it = cache.entrySet().iterator();
      while (cache.size() > CACHE_MAX && it.hasNext()) { it.next(); it.remove(); }
    }
    new Thread(new Runnable() { public void run() { saveCache(); } }).start();
  }

  void saveCache() {
    try {
      JSONArray a = new JSONArray();
      synchronized (cache) { for (Map.Entry<String, String[]> e : cache.entrySet()) a.put(new JSONArray().put(e.getKey()).put(e.getValue()[0]).put(e.getValue()[1])); }
      File tmp = new File(c.getFilesDir(), "ai_cache.json.tmp");
      try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(a.toString().getBytes("UTF-8")); }
      tmp.renameTo(cacheFile());
    } catch (Exception e) { Log.w(T, "save cache", e); }
  }

  int cacheSize() { synchronized (cache) { return cache.size(); } }
  void clearCache() { synchronized (cache) { cache.clear(); } cacheFile().delete(); }
}
