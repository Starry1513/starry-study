package com.starry.lookup;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Region;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.graphics.Bitmap;
import android.hardware.HardwareBuffer;
import java.util.concurrent.Executor;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Parcelable;
import android.os.SystemClock;
import android.service.quicksettings.TileService;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 群星取词：打开后先在后台把屏幕上每个英文单词的位置记下来（读界面文字，不截图、不 OCR），
 * 屏幕一滚动或内容一变就自动重扫；点单词时只剩查表，立刻弹出释义。
 */
public class LookupService extends AccessibilityService {
  static final String T = "StarryLookup";
  static final String KEY_LOC = "android.view.accessibility.extra.DATA_TEXT_CHARACTER_LOCATION_KEY";
  static final String ARG_START = "android.view.accessibility.extra.DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX";
  static final String ARG_LEN = "android.view.accessibility.extra.DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH";
  static final int TYPE_A11Y_OVERLAY = 2032;
  static final Pattern WORD = Pattern.compile("[A-Za-z]+(?:['’\\-][A-Za-z]+)*");
  static final String[] HUBS = {"http://192.168.0.229:8787", "http://100.79.92.113:8787"};

  static LookupService I;

  static class Word {
    String w, text, pkg; int s, e; Rect r;
    AccessibilityNodeInfo node;   // 文字很短（比如网页里的链接）时留着，点的时候往上拼出整句
  }

  final Handler h = new Handler(Looper.getMainLooper());
  Handler bg;
  WindowManager wm;
  SharedPreferences sp;
  boolean on;
  float dp;

  TextView dot; WindowManager.LayoutParams dotLp;
  Layer layer; WindowManager.LayoutParams layerLp;
  View popup; String popupPkg;
  volatile List<Word> words = Collections.emptyList();
  final Region region = new Region();
  boolean insetsOk;
  int gen;                       // 扫描代数：滚动时作废旧结果
  boolean pending;
  long lastScanMs, lastScanAt; int lastCount; String lastMode = "";
  long popMs = -1;
  int locNodes, approxNodes;
  AiExplain ai;

  // ───────────── 生命周期 ─────────────
  @Override protected void onServiceConnected() {
    I = this;
    wm = (WindowManager) getSystemService(WINDOW_SERVICE);
    sp = getSharedPreferences("s", 0);
    dp = getResources().getDisplayMetrics().density;
    HandlerThread t = new HandlerThread("scan"); t.start(); bg = new Handler(t.getLooper());
    bg.post(new Runnable() { public void run() { Dict.load(LookupService.this); Log.i(T, "dict " + Dict.E.size() + " in " + Dict.loadMs + "ms"); } });
    showDot();
    grab = new FloatGrab(this);
    IntentFilter f = new IntentFilter();
    for (String a : new String[]{"ON", "OFF", "TOGGLE", "DUMP", "SCAN"}) f.addAction("com.starry.lookup." + a);
    registerReceiver(rcv, f);
    ai = new AiExplain(this);
    if (sp.getBoolean("on", false)) setOn(true);
    tile();
  }

  final BroadcastReceiver rcv = new BroadcastReceiver() {
    @Override public void onReceive(Context c, Intent i) {
      String a = i.getAction(); a = a.substring(a.lastIndexOf('.') + 1);
      if (a.equals("ON")) setOn(true);
      else if (a.equals("OFF")) setOn(false);
      else if (a.equals("TOGGLE")) setOn(!on);
      else if (a.equals("SCAN")) schedule(0, true);
      else if (a.equals("DUMP")) dump();
    }
  };

  @Override public void onInterrupt() {}

  @Override public void onDestroy() {
    try { unregisterReceiver(rcv); } catch (Exception ignored) {}
    if (ai != null) ai.destroy();
    setOn(false);
    if (dot != null) try { wm.removeView(dot); } catch (Exception ignored) {}
    I = null; tile();
    super.onDestroy();
  }

  void tile() {
    try { TileService.requestListeningState(this, new ComponentName(this, LookupTile.class)); } catch (Throwable ignored) {}
  }

  // ───────────── 开关 ─────────────
  void setOn(boolean v) {
    if (v == on) return;
    on = v;
    sp.edit().putBoolean("on", v).apply();
    if (v) { addLayer(); schedule(0, true); if (ai != null) ai.prewarm(); }
    else { if (ai != null) ai.release(); hidePopup(); removeLayer(); words = Collections.emptyList(); gen++; ocrMode = false; h.removeCallbacks(watchR); watchOn = false; }
    paintDot(); tile();
  }

  // ───────────── 事件 → 自动重扫 ─────────────
  FloatGrab grab;
  @Override public void onAccessibilityEvent(AccessibilityEvent e) {
    if (e != null && e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && grab != null && e.getPackageName() != null)
      grab.onForeground(e.getPackageName().toString());   // 小红书 / B 站里显示「扒」
    if (!on || e == null) return;
    CharSequence p = e.getPackageName();
    if (p != null && p.toString().equals(getPackageName())) return;
    int t = e.getEventType();
    if (t == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
      // 一滚动，旧位置全作废，先清空（这样滑动不会被拦），停下 0.3 秒再扫
      if (!words.isEmpty()) { words = Collections.emptyList(); updateRegion(); }
      hidePopup();
      gen++;
      schedule(300, true);
    } else if (t == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || t == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
      // 弹窗自己加窗口也会触发 WINDOWS_CHANGED：不能因此关弹窗。只有切到别的 app 才关
      if (t == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && p != null && popupPkg != null && !p.toString().equals(popupPkg)
          && !p.toString().startsWith("com.android.systemui")) hidePopup();
      schedule(250, true);
    } else {
      schedule(450, false);   // 内容变化：节流，不往后推（视频进度条一直在变也不会饿死）
    }
  }

  final Runnable scanR = new Runnable() { public void run() {
    pending = false;
    final int g = gen;
    bg.removeCallbacksAndMessages(null);
    bg.post(new Runnable() { public void run() { doScan(g); } });
  } };

  void schedule(long delay, boolean reset) {
    if (pending && !reset) return;
    h.removeCallbacks(scanR);
    pending = true;
    h.postDelayed(scanR, delay);
  }

  // ───────────── 扫描（后台线程） ─────────────
  void doScan(int g) {
    long t0 = SystemClock.uptimeMillis();
    ArrayList<Word> out = new ArrayList<>();
    HashSet<String> seen = new HashSet<>();
    locNodes = 0; approxNodes = 0;
    List<AccessibilityWindowInfo> ws = null;
    try { ws = getWindows(); } catch (Exception ignored) {}
    String mode = "";
    AccessibilityWindowInfo appWin = null; String appPkg = null;
    if (ws != null && !ws.isEmpty()) {
      for (AccessibilityWindowInfo w : ws) {
        if (w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
        AccessibilityNodeInfo root = w.getRoot();
        if (root == null) continue;
        CharSequence pk = root.getPackageName();
        if (pk != null && pk.toString().equals(getPackageName())) continue;
        if (appWin == null || w.isActive()) { appWin = w; appPkg = pk == null ? "" : pk.toString(); }
        mode += (pk == null ? "?" : pk) + " ";
        walk(root, out, seen, 0, g);
        if (g != gen) return;
      }
    } else {
      AccessibilityNodeInfo root = getRootInActiveWindow();
      if (root != null) { mode = String.valueOf(root.getPackageName()); walk(root, out, seen, 0, g); }
    }
    if (g != gen) return;
    // App 不给无障碍文字（Notion 正文、PDF、图片……）：改用截图 + 本机 OCR
    if (out.size() < 8 && appWin != null && Build.VERSION.SDK_INT >= 34 && getSharedPreferences("look", MODE_PRIVATE).getBoolean("ocr_on", true)) {
      ocrScan(g, appWin, appPkg, t0);
      return;
    }
    ocrSig = null; ocrMode = false;
    final List<Word> res = out;
    lastScanMs = SystemClock.uptimeMillis() - t0; lastScanAt = System.currentTimeMillis(); lastCount = out.size();
    lastMode = mode.trim() + " (精确 " + locNodes + " 段, 估算 " + approxNodes + " 段)";
    Log.i(T, "scan " + lastScanMs + "ms words=" + out.size() + " " + lastMode);
    final int gg = g;
    h.post(new Runnable() { public void run() { if (gg == gen && on) { words = res; updateRegion(); } } });
  }

  // ───────── OCR 扫描 ─────────
  int[] ocrSig; List<Word> ocrWords = Collections.emptyList(); boolean ocrBusy, ocrAgain; long lastOcrAt;
  final Executor bgExec = new Executor() { public void execute(Runnable r) { bg.post(r); } };

  // OCR 模式：游戏 / 视觉小说是自己画的画面，换字的时候系统不会发"内容变了"的事件，只能自己定时看一眼。
  // 每 0.8 秒截一张小图比指纹（截图很快，几毫秒），变了才重新识别。画面没变就什么都不做。
  boolean ocrMode, watchOn; long watchSeen;
  final Runnable watchR = new Runnable() { public void run() {
    watchOn = false;
    if (!on || !ocrMode) return;
    android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
    if (pm != null && !pm.isInteractive()) { startWatch(5000); return; }
    fromWatch = true;
    schedule(0, false);
    startWatch(800);
  } };
  boolean fromWatch;
  void startWatch(long ms) { if (watchOn) return; watchOn = true; h.postDelayed(watchR, ms); }

  void ocrScan(final int g, final AccessibilityWindowInfo win, final String pkg, final long t0) {
    if (ocrBusy) { ocrAgain = true; return; }
    if (!ocrMode) { ocrMode = true; h.post(new Runnable() { public void run() { startWatch(800); } }); }
    long since = SystemClock.uptimeMillis() - lastOcrAt;
    long minGap = fromWatch || tapX >= 0 ? 600 : words.isEmpty() ? 400 : 1500;   // 刚滚动过就快点扫；定时检查 / 点词前核对用 0.6 秒（系统截图有频率限制）
    fromWatch = false;
    if (since < minGap) { final int gg = g; h.postDelayed(new Runnable() { public void run() { if (gg == gen) schedule(0, false); } }, minGap + 20 - since); return; }   // 系统也限制截图频率
    ocrBusy = true; lastOcrAt = SystemClock.uptimeMillis();
    final Rect wb = new Rect(); win.getBoundsInScreen(wb);
    try {
      takeScreenshotOfWindow(win.getId(), bgExec, new TakeScreenshotCallback() {
        @Override public void onSuccess(ScreenshotResult r) {
          Bitmap bmp = null;
          try {
            HardwareBuffer hb = r.getHardwareBuffer();
            Bitmap hw = Bitmap.wrapHardwareBuffer(hb, r.getColorSpace());
            bmp = hw.copy(Bitmap.Config.ARGB_8888, false);
            hw.recycle(); hb.close();
            ocrProcess(g, bmp, wb, pkg, t0);
          } catch (Throwable t) { Log.w(T, "ocr", t); lastMode = "OCR 出错：" + t; }
          finally { if (bmp != null) bmp.recycle(); ocrDone(); }
        }
        @Override public void onFailure(int code) { lastMode = "OCR 截图失败 code=" + code + "（可能是禁止截屏的页面）"; Log.w(T, lastMode); ocrDone(); }
      });
    } catch (Throwable t) { Log.w(T, "screenshot", t); lastMode = "OCR 截图出错：" + t; ocrDone(); }
  }

  void ocrDone() {
    ocrBusy = false;
    if (ocrAgain) { ocrAgain = false; h.post(new Runnable() { public void run() { schedule(0, false); } }); }
  }

  /** 缩成 48×64 的灰度图当指纹（横屏时宽高对调也没关系，只和同一窗口的上一次比） */
  static final int SW = 48, SH = 64;
  static int[] sig(Bitmap b) {
    Bitmap s = Bitmap.createScaledBitmap(b, SW, SH, true);
    int[] px = new int[SW * SH]; s.getPixels(px, 0, SW, 0, 0, SW, SH); s.recycle();
    for (int i = 0; i < px.length; i++) { int p = px[i]; px[i] = (((p >> 16) & 255) + ((p >> 8) & 255) + (p & 255)) / 3; }
    return px;
  }
  /** 按 8×8 的小块比：任何一块平均变化超过 5 就算画面变了（视觉小说对话框换一句字、游戏翻页都能看出来；
   *  光标闪烁、轻微动画只影响一两个像素，不会触发） */
  static boolean sameSig(int[] a, int[] b) {
    if (a == null || b == null || a.length != b.length) return false;
    for (int by = 0; by < SH; by += 8) for (int bx = 0; bx < SW; bx += 8) {
      int d = 0;
      for (int y = by; y < by + 8; y++) for (int x = bx; x < bx + 8; x++) d += Math.abs(a[y * SW + x] - b[y * SW + x]);
      if (d > 64 * 5) return false;
    }
    return true;
  }

  void ocrProcess(int g, Bitmap bmp, Rect wb, String pkg, long t0) throws Exception {
    if (g != gen) return;
    int[] sg = sig(bmp);
    List<Word> res;
    if (sameSig(sg, ocrSig) && !ocrWords.isEmpty()) {
      res = ocrWords;
      lastMode = pkg + " · OCR（画面没变，沿用）";
    } else {
      Ocr o = Ocr.get(this);
      if (o == null) { lastMode = "OCR 引擎没加载：" + Ocr.loadErr; return; }
      if (!Dict.ready) Dict.load(this);
      final int gp = g; final String pk = pkg;
      List<Ocr.Line> lines = o.run(bmp, wb.left, wb.top, 1280, new Ocr.Progress() { public void partial(List<Ocr.Line> soFar) {
        if (gp != gen) return;
        final List<Word> part = buildOcrWords(soFar, pk);
        h.post(new Runnable() { public void run() { if (gp == gen && on) { words = part; updateRegion(); } } });
      } });
      if (g != gen) return;
      res = buildOcrWords(lines, pkg);
      ocrSig = sg; ocrWords = res;
      lastMode = pkg + " · OCR 检测 " + o.lastDetMs + "ms（" + o.lastBoxes + " 框）识别 " + o.lastRecMs + "ms（" + lines.size() + " 行）";
    }
    lastScanMs = SystemClock.uptimeMillis() - t0; lastScanAt = System.currentTimeMillis(); lastCount = res.size();
    Log.i(T, "ocr scan " + lastScanMs + "ms words=" + res.size() + " " + lastMode);
    final List<Word> fr = res; final int gg = g;
    h.post(new Runnable() { public void run() { if (gg == gen && on) { words = fr; updateRegion(); afterTapCheck(); } } });
  }

  /** OCR 的行 → 段落（同一列、上下挨着的行拼在一起，句子才完整）→ 单词位置。认不出的词用词典纠错（n↔u、rn↔m…） */
  List<Word> buildOcrWords(List<Ocr.Line> lines, String pkg) {
    ArrayList<Word> out = new ArrayList<>();
    ArrayList<ArrayList<Ocr.Line>> paras = new ArrayList<>();
    for (Ocr.Line ln : lines) {
      float lh = ln.box.height();
      ArrayList<Ocr.Line> best = null;
      for (ArrayList<Ocr.Line> p : paras) {
        Ocr.Line last = p.get(p.size() - 1), first = p.get(0);
        float h0 = last.box.height();
        if (lh > h0 * 1.6f || lh < h0 / 1.6f) continue;
        boolean sameRow = Math.abs(ln.box.centerY() - last.box.centerY()) < h0 * 0.5f && ln.box.left >= last.box.right - h0 * 0.3f && ln.box.left - last.box.right < h0 * 3;
        boolean nextRow = ln.box.top > last.box.top + h0 * 0.5f && ln.box.top - last.box.bottom < h0 * 0.9f && Math.abs(ln.box.left - first.box.left) < h0 * 3;
        if (sameRow || nextRow) { best = p; break; }
      }
      if (best == null) { best = new ArrayList<>(); paras.add(best); }
      best.add(ln);
    }
    for (ArrayList<Ocr.Line> p : paras) {
      StringBuilder text = new StringBuilder();
      ArrayList<Word> pw = new ArrayList<>();
      Ocr.Line prev = null;
      for (Ocr.Line ln : p) {
        if (text.length() > 0) {
          boolean sameRow = prev != null && Math.abs(ln.box.centerY() - prev.box.centerY()) < prev.box.height() * 0.5f;
          if (!sameRow && text.charAt(text.length() - 1) == '-') text.setLength(text.length() - 1);   // 行尾连字符
          else text.append(' ');
        }
        String t = ln.text;
        Matcher m = WORD.matcher(t);
        int pos = 0;
        float inset = ln.box.height() * 0.18f;
        while (m.find()) {
          text.append(t, pos, m.start());
          String tok = m.group(), fx = Ocr.fix(tok);
          String put = fx != null ? fx : tok;
          int s = text.length();
          text.append(put);
          if (fx != null && m.start() < ln.cx.length && m.end() - 1 < ln.cx.length) {
            float half = Math.max(ln.charW * 0.5f, 2);
            Word x = new Word(); x.w = put; x.s = s; x.e = s + put.length(); x.pkg = pkg;
            x.r = new Rect((int) (ln.cx[m.start()] - half), (int) (ln.box.top + inset), (int) Math.ceil(ln.cx[m.end() - 1] + half), (int) Math.ceil(ln.box.bottom - inset));
            if (x.r.width() > 0 && x.r.height() > 0) pw.add(x);
          }
          pos = m.end();
        }
        text.append(t.substring(pos));
        prev = ln;
      }
      String all = text.toString();
      for (Word x : pw) x.text = all;
      out.addAll(pw);
    }
    return out;
  }

  void walk(AccessibilityNodeInfo n, List<Word> out, HashSet<String> seen, int depth, int g) {
    if (n == null || depth > 60 || g != gen) return;
    if (!n.isVisibleToUser()) return;
    CharSequence tx = n.getText();
    if (tx != null && tx.length() > 0 && tx.length() < 20000) addWords(n, tx.toString(), out, seen);
    for (int i = 0, c = n.getChildCount(); i < c; i++) {
      AccessibilityNodeInfo ch = null;
      try { ch = n.getChild(i); } catch (Exception ignored) {}
      if (ch != null) walk(ch, out, seen, depth + 1, g);
    }
  }

  static Method refreshExtra, availExtra;

  RectF[] charLocs(AccessibilityNodeInfo n, int len) {
    try {
      if (availExtra == null) availExtra = AccessibilityNodeInfo.class.getMethod("getAvailableExtraData");
      List<?> av = (List<?>) availExtra.invoke(n);
      if (av == null || !av.contains(KEY_LOC)) return null;
      if (refreshExtra == null) refreshExtra = AccessibilityNodeInfo.class.getMethod("refreshWithExtraData", String.class, Bundle.class);
      Bundle a = new Bundle(); a.putInt(ARG_START, 0); a.putInt(ARG_LEN, len);
      Object ok = refreshExtra.invoke(n, KEY_LOC, a);
      if (Boolean.FALSE.equals(ok)) return null;
      Parcelable[] p = n.getExtras().getParcelableArray(KEY_LOC);
      if (p == null) return null;
      RectF[] r = new RectF[p.length];
      for (int i = 0; i < p.length; i++) r[i] = (RectF) p[i];
      return r;
    } catch (Throwable t) { return null; }
  }

  final Paint mp = new Paint();
  AccessibilityNodeInfo curNode;

  /** 单词所在的文字太短（链接、加粗之类被拆开的小段）：往上找一两层，把兄弟节点的文字拼起来，再从里面切出整句 */
  String fullSentence(Word w, String fallback) {
    if (w.node == null || fallback.length() > w.w.length() + 15) return fallback;
    try {
      AccessibilityNodeInfo p = w.node.getParent();
      for (int up = 0; up < 3 && p != null; up++) {
        StringBuilder b = new StringBuilder(); int[] off = {-1};
        collect(p, w.node, b, off, 0);
        if (off[0] >= 0) {
          String sn = sentence(b.toString(), off[0] + w.s, off[0] + w.e);
          if (sn.length() > w.w.length() + 15) return sn.replaceAll("\\s+", " ");
        }
        p = p.getParent();
      }
    } catch (Exception ignored) {}
    return fallback;
  }

  void collect(AccessibilityNodeInfo n, AccessibilityNodeInfo target, StringBuilder b, int[] off, int depth) {
    if (n == null || depth > 5 || b.length() > 3000) return;
    CharSequence t = n.getText();
    if (n.equals(target)) off[0] = b.length();
    if (t != null && t.length() > 0) { b.append(t); return; }
    for (int i = 0, c = n.getChildCount(); i < c; i++) {
      AccessibilityNodeInfo ch = null;
      try { ch = n.getChild(i); } catch (Exception ignored) {}
      if (ch != null) collect(ch, target, b, off, depth + 1);
    }
  }

  void addWords(AccessibilityNodeInfo n, String text, List<Word> out, HashSet<String> seen) {
    Matcher m = WORD.matcher(text);
    if (!m.find()) return;
    Rect nb = new Rect(); n.getBoundsInScreen(nb);
    if (nb.isEmpty()) return;
    CharSequence pk = n.getPackageName();
    String pkg = pk == null ? "" : pk.toString();
    curNode = text.length() < 80 ? n : null;
    RectF[] loc = charLocs(n, text.length());
    if (loc != null) {
      locNodes++;
      do {
        int s = m.start(), e = m.end();
        RectF u = null;
        for (int i = s; i < e && i < loc.length; i++) {
          RectF c = loc[i];
          if (c == null || c.isEmpty()) continue;
          if (u == null) u = new RectF(c);
          else if (Math.abs(c.top - u.top) < u.height() / 2) u.union(c);   // 跨行的单词只取第一行
        }
        if (u != null) add(out, seen, m.group(), text, s, e, new Rect((int) u.left, (int) u.top, (int) Math.ceil(u.right), (int) Math.ceil(u.bottom)), pkg);
      } while (m.find());
      return;
    }
    // 拿不到逐字位置：只对单行的短文字按字宽比例估算
    if (text.indexOf('\n') >= 0 || nb.height() > 64 * dp || text.length() > 200) return;
    approxNodes++;
    mp.setTextSize(nb.height() * 0.6f);
    float full = mp.measureText(text);
    if (full <= 0) return;
    float k = nb.width() / full;
    if (k > 1.6f) k = Math.min(k, 1.0f);   // 文字靠左、控件比字宽：别把字拉开
    do {
      int s = m.start(), e = m.end();
      float x0 = nb.left + mp.measureText(text, 0, s) * k, x1 = nb.left + mp.measureText(text, 0, e) * k;
      add(out, seen, m.group(), text, s, e, new Rect((int) x0, nb.top, (int) Math.ceil(x1), nb.bottom), pkg);
    } while (m.find());
  }

  void add(List<Word> out, HashSet<String> seen, String w, String text, int s, int e, Rect r, String pkg) {
    if (r.width() <= 0 || r.height() <= 0) return;
    if (!seen.add(w + r.left + "," + r.top)) return;
    Word x = new Word(); x.w = w; x.text = text; x.s = s; x.e = e; x.r = r; x.pkg = pkg; x.node = curNode;
    out.add(x);
  }

  // ───────────── 覆盖层：只接管单词所在的小块区域 ─────────────
  class Layer extends View {
    final Paint up = new Paint();
    final int[] loc = new int[2];
    float dx, dy; long downAt; boolean drag; Path path; final int slop;
    Layer(Context c) {
      super(c);
      up.setColor(acc(0x55)); up.setStrokeWidth(2 * dp);
      slop = ViewConfiguration.get(c).getScaledTouchSlop();
    }
    @Override protected void onDraw(Canvas c) {
      if (!sp.getBoolean("underline", true)) return;
      getLocationOnScreen(loc);
      for (Word w : words) {
        float y = w.r.bottom - loc[1] + 1 * dp;
        c.drawLine(w.r.left - loc[0], y, w.r.right - loc[0], y, up);
      }
    }
    @Override public boolean onTouchEvent(MotionEvent e) {
      float x = e.getRawX(), y = e.getRawY();
      switch (e.getActionMasked()) {
        case MotionEvent.ACTION_DOWN:
          dx = x; dy = y; downAt = SystemClock.uptimeMillis(); drag = false;
          path = new Path(); path.moveTo(x, y); return true;
        case MotionEvent.ACTION_MOVE:
          if (!drag && Math.hypot(x - dx, y - dy) > slop) drag = true;
          if (path != null) path.lineTo(x, y);
          return true;
        case MotionEvent.ACTION_UP:
          long dur = SystemClock.uptimeMillis() - downAt;
          if (drag) forward(path, dur);
          else {
            long t0 = SystemClock.uptimeMillis();
            if (popup != null && hit(x, y) == null) { hidePopup(); path = null; return true; }   // 点空白处：先关弹窗
            if (ocrMode && SystemClock.uptimeMillis() - lastOcrAt > 500 && !ocrBusy) {
              // 画面可能已经换了（游戏里点过别处）：先核对再弹
              tapX = x; tapY = y; tapAt = t0; fromWatch = false; schedule(0, true);
              h.postDelayed(new Runnable() { public void run() { if (tapX >= 0) afterTapCheck(); } }, 2500);
              path = null; return true;
            }
            Word w = hit(x, y);
            if (w != null) { showPopup(w); popMs = SystemClock.uptimeMillis() - t0; Log.i(T, "popup " + popMs + "ms " + w.w); }
            else if (popup != null) hidePopup();
            else if (!insetsOk) { Path p = new Path(); p.moveTo(x, y); forward(p, Math.max(dur, 40)); }
          }
          path = null; return true;
        case MotionEvent.ACTION_CANCEL:
          path = null; return true;
      }
      return true;
    }
  }

  float tapX = -1, tapY = -1; long tapAt;
  /** 核对完画面后，用最新的单词位置处理刚才那一下点击 */
  void afterTapCheck() {
    if (tapX < 0) return;
    float x = tapX, y = tapY; tapX = -1;
    Word w = hit(x, y);
    if (w != null) { showPopup(w); popMs = SystemClock.uptimeMillis() - tapAt; Log.i(T, "popup(核对后) " + popMs + "ms " + w.w); }
    else if (popup != null) hidePopup();
  }

  Word hit(float x, float y) {
    Word best = null; double bd = 1e9; int pad = (int) (6 * dp);
    for (Word w : words) {
      Rect r = w.r;
      if (x >= r.left - pad && x <= r.right + pad && y >= r.top - pad && y <= r.bottom + pad) {
        double d = Math.hypot(x - r.exactCenterX(), y - r.exactCenterY());
        if (d < bd) { bd = d; best = w; }
      }
    }
    return best;
  }

  /** 从单词上开始的滑动 / 非单词处的点击：原样还给下面的 app */
  void forward(Path p, long dur) {
    if (layer == null) return;
    hidePopup();
    layerLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
    try { wm.updateViewLayout(layer, layerLp); } catch (Exception ignored) {}
    final Runnable restore = new Runnable() { public void run() {
      if (layer == null) return;
      layerLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
      try { wm.updateViewLayout(layer, layerLp); } catch (Exception ignored) {}
    } };
    try {
      GestureDescription gd = new GestureDescription.Builder()
          .addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(1, Math.min(dur, 5000)))).build();
      boolean ok = dispatchGesture(gd, new GestureResultCallback() {
        @Override public void onCompleted(GestureDescription g) { h.postDelayed(restore, 30); }
        @Override public void onCancelled(GestureDescription g) { h.postDelayed(restore, 30); }
      }, h);
      if (!ok) h.post(restore);
    } catch (Throwable t) { Log.w(T, "gesture", t); h.post(restore); }
    h.postDelayed(restore, Math.min(dur, 5000) + 600);   // 兜底
  }

  void addLayer() {
    if (layer != null) return;
    layer = new Layer(this);
    layerLp = new WindowManager.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        TYPE_A11Y_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT);
    layerLp.gravity = Gravity.TOP | Gravity.LEFT;
    layerLp.setTitle("StarryLookupLayer");
    insetsOk = hookInsets(layer);
    if (!insetsOk) layerLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;   // 先不拦，等扫到单词再说
    wm.addView(layer, layerLp);
    if (dot != null) { try { wm.removeView(dot); wm.addView(dot, dotLp); } catch (Exception ignored) {} }   // 小圆点放最上面
    Log.i(T, "layer insetsOk=" + insetsOk);
  }

  void removeLayer() {
    if (layer == null) return;
    try { wm.removeView(layer); } catch (Exception ignored) {}
    layer = null;
  }

  /** 用系统内部的“可触摸区域”接口：只有单词那几块拦截点击，其它地方直接穿透到下面的 app */
  boolean hookInsets(View v) {
    try {
      final Class<?> lis = Class.forName("android.view.ViewTreeObserver$OnComputeInternalInsetsListener");
      Object proxy = Proxy.newProxyInstance(lis.getClassLoader(), new Class[]{lis}, new InvocationHandler() {
        Method set; Field tr;
        @Override public Object invoke(Object p, Method m, Object[] a) throws Throwable {
          if (m.getName().equals("onComputeInternalInsets")) {
            Object info = a[0];
            if (set == null) { set = info.getClass().getMethod("setTouchableInsets", int.class); tr = info.getClass().getField("touchableRegion"); }
            set.invoke(info, 3);   // TOUCHABLE_INSETS_REGION
            synchronized (region) {
              if (popup != null) ((Region) tr.get(info)).set(0, 0, 100000, 100000);   // 弹窗开着：整屏接管，点别处就关
              else ((Region) tr.get(info)).set(region);
            }
            return null;
          }
          if (m.getName().equals("equals")) return p == a[0];
          if (m.getName().equals("hashCode")) return System.identityHashCode(p);
          return null;
        }
      });
      ViewTreeObserver.class.getMethod("addOnComputeInternalInsetsListener", lis).invoke(v.getViewTreeObserver(), proxy);
      return true;
    } catch (Throwable t) { Log.w(T, "insets hook failed: " + t); return false; }
  }

  void updateRegion() {
    if (layer == null) return;
    int[] loc = new int[2]; layer.getLocationOnScreen(loc);
    int pad = (int) (3 * dp);
    synchronized (region) {
      region.setEmpty();
      for (Word w : words) region.op(w.r.left - loc[0] - pad, w.r.top - loc[1] - pad, w.r.right - loc[0] + pad, w.r.bottom - loc[1] + pad, Region.Op.UNION);
    }
    if (!insetsOk) {   // 退路：有词就整屏拦截（滑动再转发回去），没词就整屏穿透
      boolean nt = words.isEmpty();
      int f = nt ? (layerLp.flags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) : (layerLp.flags & ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
      if (f != layerLp.flags) { layerLp.flags = f; try { wm.updateViewLayout(layer, layerLp); } catch (Exception ignored) {} }
    }
    layer.requestLayout();
    layer.invalidate();
  }

  // ───────────── 释义弹窗 ─────────────
  void hidePopup() {
    if (ai != null) ai.cancel();
    if (popup == null) return;
    try { wm.removeView(popup); } catch (Exception ignored) {}
    popup = null; popupPkg = null;
    if (layer != null) layer.requestLayout();
  }

  static String sentence(String t, int s, int e) {
    int a = s, b = e;
    while (a > 0 && ".!?\n。！？".indexOf(t.charAt(a - 1)) < 0 && s - a < 300) a--;
    while (b < t.length() && ".!?\n。！？".indexOf(t.charAt(b)) < 0 && b - e < 300) b++;
    if (b < t.length() && t.charAt(b) != '\n') b++;
    return t.substring(a, b).trim();
  }

  /** 主题强调色（在「群星取词」设置页里选，和群星同一套 6 个主题） */
  int acc(int alpha) { int c = StarField.accent(getSharedPreferences("look", MODE_PRIVATE).getInt("theme", 0)); return (c & 0x00FFFFFF) | (alpha << 24); }

  TextView tv(String s, float sp, int color) {
    TextView t = new TextView(this);
    t.setText(s); t.setTextSize(sp); t.setTextColor(color);
    return t;
  }

  void showPopup(final Word w) {
    hidePopup();
    final Dict.R r = Dict.lookup(w.w);
    final String sent = fullSentence(w, sentence(w.text, w.s, w.e));
    LinearLayout box = new LinearLayout(this);
    box.setOrientation(LinearLayout.VERTICAL);
    int p = (int) (14 * dp);
    box.setPadding(p, (int) (10 * dp), p, (int) (8 * dp));
    GradientDrawable bgd = new GradientDrawable();
    bgd.setOrientation(GradientDrawable.Orientation.TL_BR); bgd.setColors(new int[]{0xF2141630, 0xF407081A}); bgd.setCornerRadius(16 * dp); bgd.setStroke((int) dp, acc(0x66));
    box.setBackground(bgd);
    box.setElevation(10 * dp);

    String head = r == null ? w.w : r.head;
    SpannableString title = new SpannableString(head + (r != null && r.phon.length() > 0 ? "  /" + r.phon + "/" : "")
        + (r != null && !r.head.equalsIgnoreCase(w.w) ? "  ← " + w.w : ""));
    title.setSpan(new StyleSpan(Typeface.BOLD), 0, head.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    title.setSpan(new ForegroundColorSpan(0xFF8FA0B8), head.length(), title.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    TextView tt = tv("", 20, Color.WHITE); tt.setText(title);
    box.addView(tt);

    String def = r == null ? "本地词典里没有这个词，点「欧路」查" : r.def.replace("；", "\n").replace("\\n", "\n");
    TextView dv = tv(def, 15, 0xFFE8EAF0);
    dv.setLineSpacing(2 * dp, 1f);
    dv.setPadding(0, (int) (6 * dp), 0, (int) (6 * dp));
    box.addView(dv);

    if (sent.length() > w.w.length() + 2) {
      SpannableString ss = new SpannableString(sent);
      int i = sent.indexOf(w.w);
      if (i >= 0) {
        ss.setSpan(new ForegroundColorSpan(acc(0xFF)), i, i + w.w.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ss.setSpan(new StyleSpan(Typeface.BOLD), i, i + w.w.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
      }
      TextView sv = tv("", 13, 0xFF9AA4B2); sv.setText(ss);
      sv.setMaxLines(4);
      box.addView(sv);
    }

    // ── AI 语境意（欧路 AI，备用 DeepSeek）：点词时只请求这一个词 ──
    final boolean aiOn = getSharedPreferences("look", MODE_PRIVATE).getBoolean("ai_on", true);
    final TextView aiHead = tv("欧路 AI · 语境意", 12, acc(0xDD));
    final TextView aiv = tv("生成中…", 14, 0xFFDCE3F0);
    if (aiOn) {
      View sep = new View(this); sep.setBackgroundColor(0x22FFFFFF);
      LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, Math.max(1, (int) (dp / 2))); sl.topMargin = (int) (8 * dp); sl.bottomMargin = (int) (6 * dp);
      box.addView(sep, sl);
      aiHead.setLetterSpacing(0.06f);
      box.addView(aiHead);
      aiv.setLineSpacing(2 * dp, 1f); aiv.setPadding(0, (int) (4 * dp), 0, 0);
      aiv.setTextIsSelectable(false);
      final int maxH = (int) (220 * dp);
      ScrollView aiScroll = new ScrollView(this) {
        @Override protected void onMeasure(int wm, int hm) { super.onMeasure(wm, View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST)); }
      };
      aiScroll.addView(aiv);
      box.addView(aiScroll);
    }

    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.RIGHT);
    row.setPadding(0, (int) (6 * dp), 0, 0);
    TextView save = button("＋ 记下");
    TextView eu = button("欧路");
    TextView close = button("关闭");
    row.addView(save); row.addView(eu); row.addView(close);
    box.addView(row);

    save.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      ((TextView) v).setText("记下中…");
      saveMark(r == null ? w.w : r.head, r == null ? "" : r.def, sent, w.pkg, (TextView) v);
    } });
    eu.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { hidePopup(); openEudic(w.w); } });
    close.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { hidePopup(); } });
    box.setOnTouchListener(new View.OnTouchListener() { public boolean onTouch(View v, MotionEvent e) {
      if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) { hidePopup(); return true; }
      return false;
    } });

    int sw = getResources().getDisplayMetrics().widthPixels, sh = getResources().getDisplayMetrics().heightPixels;
    int maxW = Math.min((int) (420 * dp), sw - (int) (24 * dp));
    box.measure(View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
    int pw = Math.max(box.getMeasuredWidth(), (int) (220 * dp)), ph = box.getMeasuredHeight();
    int x = Math.max((int) (12 * dp), Math.min(w.r.left - (int) (12 * dp), sw - pw - (int) (12 * dp)));
    int y = w.r.bottom + (int) (8 * dp);
    int grow = aiOn ? (int) (150 * dp) : 0;   // AI 文字会一点点长出来，预留空间
    boolean above = y + ph + grow > sh - 24 * dp && w.r.top > sh / 2;

    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(pw, WindowManager.LayoutParams.WRAP_CONTENT, TYPE_A11Y_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT);
    if (above) {   // 放在单词上方：贴底对齐，文字变长时往上长，不会盖住单词
      android.util.DisplayMetrics rm = new android.util.DisplayMetrics(); wm.getDefaultDisplay().getRealMetrics(rm);
      lp.gravity = Gravity.BOTTOM | Gravity.LEFT; lp.x = x; lp.y = rm.heightPixels - w.r.top + (int) (8 * dp);
    } else { lp.gravity = Gravity.TOP | Gravity.LEFT; lp.x = x; lp.y = y; }
    lp.setTitle("StarryLookupPopup");
    popup = box; popupPkg = w.pkg;
    wm.addView(box, lp);
    if (layer != null) layer.requestLayout();
    if (aiOn && ai != null) {
      final View me = box;
      ai.request(w.w, sent, new AiExplain.Listener() {
        public void on(String text, String src, boolean done, String err) {
          if (popup != me) return;
          aiHead.setText((src == null || src.isEmpty() ? "AI" : src) + " · 语境意" + (done ? "" : " · 生成中…"));
          if (text != null && !text.trim().isEmpty()) aiv.setText(text.trim() + (done && err != null ? "\n（" + err + "）" : ""));
          else if (err != null) { aiv.setText(err); aiv.setTextColor(0xFFE8A0A0); }
          else if (!done) aiv.setText("生成中…");
          else aiv.setText("没有返回内容");
        }
      });
    }
  }

  TextView button(String s) {
    TextView b = tv(s, 14, acc(0xFF));
    int p = (int) (10 * dp);
    b.setPadding(p, (int) (6 * dp), p, (int) (6 * dp));
    return b;
  }

  void openEudic(String w) {
    try {
      Intent i = new Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").putExtra(Intent.EXTRA_PROCESS_TEXT, w)
          .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true).setPackage("com.eusoft.eudic").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      startActivity(i);
    } catch (Exception e) {
      try {
        startActivity(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, w)
            .setPackage("com.eusoft.eudic").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      } catch (Exception e2) { Toast.makeText(this, "打不开欧路", Toast.LENGTH_SHORT).show(); }
    }
  }

  /** 记到群星的标记收件箱（和 YouTube 的“查”标记放一起，周末一起复习） */
  void saveMark(final String word, final String def, final String sent, final String pkg, final TextView btn) {
    new Thread(new Runnable() { public void run() {
      String msg = "没连上群星";
      try {
        JSONObject m = new JSONObject();
        m.put("kind", "L"); m.put("src", "lookup"); m.put("device", "pad"); m.put("at", System.currentTimeMillis());
        m.put("text", word); m.put("note", def); m.put("title", pkg);
        JSONArray ctx = new JSONArray(); ctx.put(new JSONObject().put("t", 0).put("text", sent).put("hit", true));
        m.put("ctx", ctx);
        byte[] body = m.toString().getBytes("UTF-8");
        for (String hub : HUBS) {
          try {
            HttpURLConnection c = (HttpURLConnection) new URL(hub + "/api/marks").openConnection();
            c.setConnectTimeout(1500); c.setReadTimeout(3000); c.setDoOutput(true); c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("X-Starry-Token", sp.getString("token", "xIAAHxjR85iVR2w2"));
            try (OutputStream o = c.getOutputStream()) { o.write(body); }
            if (c.getResponseCode() == 200) { msg = "已记下"; break; }
            msg = "群星返回 " + c.getResponseCode();
          } catch (Exception ignored) {}
        }
      } catch (Exception ignored) {}
      final String fm = msg;
      h.post(new Runnable() { public void run() { btn.setText(fm); } });
    } }).start();
  }

  // ───────────── 侧边小圆点 ─────────────
  void showDot() {
    dot = new TextView(this);
    dot.setText("词"); dot.setTextSize(15); dot.setGravity(Gravity.CENTER); dot.setTextColor(Color.WHITE);
    int s = (int) (40 * dp);
    dotLp = new WindowManager.LayoutParams(s, s, TYPE_A11Y_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
    dotLp.gravity = Gravity.TOP | Gravity.LEFT;
    int sw = getResources().getDisplayMetrics().widthPixels;
    dotLp.x = sp.getInt("dx", sw - s - (int) (4 * dp));
    dotLp.y = sp.getInt("dy", getResources().getDisplayMetrics().heightPixels / 3);
    dotLp.setTitle("StarryLookupDot");
    paintDot();
    dot.setOnTouchListener(new View.OnTouchListener() {
      float sx, sy; int ox, oy; boolean mv; long at;
      final Runnable lng = new Runnable() { public void run() { if (!mv) { mv = true; sp.edit().putBoolean("underline", !sp.getBoolean("underline", true)).apply(); if (layer != null) layer.invalidate();
        Toast.makeText(LookupService.this, sp.getBoolean("underline", true) ? "显示单词下划线" : "隐藏单词下划线", Toast.LENGTH_SHORT).show(); } } };
      public boolean onTouch(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
          case MotionEvent.ACTION_DOWN: sx = e.getRawX(); sy = e.getRawY(); ox = dotLp.x; oy = dotLp.y; mv = false; at = SystemClock.uptimeMillis(); h.postDelayed(lng, 600); return true;
          case MotionEvent.ACTION_MOVE:
            if (!mv && Math.hypot(e.getRawX() - sx, e.getRawY() - sy) > 12 * dp) { mv = true; h.removeCallbacks(lng); }
            if (mv) {
              dotLp.x = ox + (int) (e.getRawX() - sx); dotLp.y = oy + (int) (e.getRawY() - sy);
              try { wm.updateViewLayout(dot, dotLp); } catch (Exception ignored) {}
            }
            return true;
          case MotionEvent.ACTION_UP:
            h.removeCallbacks(lng);
            if (!mv) setOn(!on);
            else { sp.edit().putInt("dx", dotLp.x).putInt("dy", dotLp.y).apply(); if (grab != null) grab.placePill(); }
            return true;
        }
        return true;
      }
    });
    wm.addView(dot, dotLp);
  }

  void paintDot() {
    if (dot == null) return;
    GradientDrawable g = new GradientDrawable();
    g.setShape(GradientDrawable.OVAL);
    g.setColor(on ? acc(0xE0) : 0x88202436);
    g.setStroke((int) dp, on ? 0xCCFFFFFF : 0x55FFFFFF);
    dot.setBackground(g);
    dot.setAlpha(on ? 1f : 0.7f);
  }

  // ───────────── 调试：把当前识别结果写到文件 ─────────────
  void dump() {
    try {
      File f = new File(getExternalFilesDir(null), "status.txt");
      StringBuilder b = new StringBuilder();
      b.append("on=").append(on).append(" insets=").append(insetsOk).append(" dict=").append(Dict.E.size()).append(" dictMs=").append(Dict.loadMs)
          .append("\nscanMs=").append(lastScanMs).append(" words=").append(lastCount).append(" popupMs=").append(popMs)
          .append("\nmode=").append(lastMode).append("\n");
      int i = 0;
      for (Word w : words) { if (i++ > 400) break; b.append(w.w).append('\t').append(w.r.toShortString()).append('\n'); }
      try (FileOutputStream o = new FileOutputStream(f)) { o.write(b.toString().getBytes("UTF-8")); }
    } catch (Exception e) { Log.w(T, "dump", e); }
  }
}
