package com.starry.lookup;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * 悬浮「扒字幕」：在小红书 / B 站的视频页，点一下侧边的「扒」——
 *   1. 读屏幕上的博主名、标题；
 *   2. 替你点「分享 → 复制链接」，拿到这个视频的链接（读不到剪贴板时，中台从同步过去的剪贴板里拿）；
 *   3. 中台扒整段字幕（小红书自带字幕 / B 站字幕 / 本机识别）并用 DeepSeek 总结；
 *   4. 结果显示在悬浮面板里，看过觉得好再点「放进笔记本」（没点就是草稿，不进笔记本、不同步 Koofr）。
 */
public class FloatGrab {
  static final String T = "StarryGrab";
  static final String[] PKGS = {"com.xingin.xhs", "tv.danmaku.bili", "com.bilibili.app.in", "tv.danmaku.bilibilihd", "com.google.android.youtube", "app.revanced.android.youtube",
      "com.instagram.android", "com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.ss.android.ugc.aweme"};
  static final String[] SHARE = {"分享", "Share", "发送", "Send", "转发"};
  static final String[] COPY = {"复制链接", "Copy link", "Copy Link", "复制", "Copy"};

  final LookupService s;
  final WindowManager wm;
  final Handler h = new Handler(Looper.getMainLooper());
  final float dp;
  TextView pill; WindowManager.LayoutParams pillLp;
  LinearLayout panel; WindowManager.LayoutParams panelLp;
  TextView stTv, bodyTv; EditText noteEt; LinearLayout btnRow;
  String itemId; boolean busy; int pollN;

  FloatGrab(LookupService s) { this.s = s; this.wm = s.wm; this.dp = s.dp; }

  static boolean supported(String pkg) { for (String p : PKGS) if (p.equals(pkg)) return true; return false; }

  // ───────── 侧边「扒」按钮：只在小红书 / B 站出现 ─────────
  void onForeground(String pkg) {
    if (pkg == null || pkg.equals(s.getPackageName()) || pkg.startsWith("com.android.systemui")) return;
    if (supported(pkg) && s.getSharedPreferences("look", Context.MODE_PRIVATE).getBoolean("grab_on", true)) showPill(); else hidePill();
  }

  void showPill() {
    if (pill != null) { placePill(); return; }
    pill = new TextView(s);
    pill.setText("扒"); pill.setTextSize(11); pill.setGravity(Gravity.CENTER); pill.setTextColor(Color.WHITE);
    GradientDrawable g = new GradientDrawable(); g.setShape(GradientDrawable.OVAL); g.setColor(0xE0FF6B8B); g.setStroke((int) dp, 0xFFFFD0DA);
    pill.setBackground(g);
    int sz = (int) (28 * dp);
    pillLp = new WindowManager.LayoutParams(sz, sz, LookupService.TYPE_A11Y_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
    pillLp.gravity = Gravity.TOP | Gravity.LEFT; pillLp.setTitle("StarryGrabPill");
    placePill();
    pill.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { start(); } });
    try { wm.addView(pill, pillLp); } catch (Exception e) { pill = null; }
  }
  void placePill() {
    if (pillLp == null) return;
    WindowManager.LayoutParams d = s.dotLp;
    pillLp.x = (d != null ? d.x : (int) (s.getResources().getDisplayMetrics().widthPixels - 44 * dp)) + (int) (6 * dp);
    pillLp.y = (d != null ? d.y : 600) + (int) (46 * dp);
    if (pill != null) try { wm.updateViewLayout(pill, pillLp); } catch (Exception ignored) {}
  }
  void hidePill() { if (pill != null) { try { wm.removeView(pill); } catch (Exception ignored) {} pill = null; } }

  // ───────── 扒 ─────────
  void start() {
    if (busy) { showPanel(); return; }
    busy = true; itemId = null; pollN = 0; tr = null; curItem = null; curIdx = -1; mode = "sub";
    AccessibilityNodeInfo root = s.getRootInActiveWindow();
    final String pkg = root != null && root.getPackageName() != null ? root.getPackageName().toString() : "";
    final String[] meta = readMeta(root);
    showPanel();
    status("拿视频链接…" + (meta[0].isEmpty() ? "" : " · " + meta[0]));
    AccessibilityNodeInfo share = null;
    for (String lb : SHARE) { share = find(root, lb, true); if (share != null) break; }
    if (share == null) for (String lb : SHARE) { share = find(root, lb, false); if (share != null) break; }
    if (share == null) share = findStarts(root, new String[]{"分享", "Share"});
    if (share == null) { fail("这一页找不到「分享」按钮：要在视频播放页里点"); return; }
    final ClipboardManager cm = (ClipboardManager) s.getSystemService(Context.CLIPBOARD_SERVICE);
    final String before = readClip(cm);
    click(share);
    h.postDelayed(new Runnable() { public void run() {
      AccessibilityNodeInfo copy = null;
      for (String lb : COPY) { copy = findAny(lb); if (copy != null) break; }
      if (copy == null) { s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); fail("分享面板里没找到「复制链接」"); return; }
      focusPanel(true);   // 安卓只让有焦点的窗口读剪贴板：先让面板拿到焦点，等系统切过去再读
      click(copy);
      h.postDelayed(new Runnable() { public void run() {
        String clip = readClip(cm);
        focusPanel(false);
        // 有的 App（Instagram）点了复制链接分享面板还开着：收掉它
        AccessibilityNodeInfo still = null; for (String lb : COPY) { still = findAny(lb); if (still != null) break; }
        if (still != null) s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        String url = clip != null && !clip.equals(before) && clip.contains("http") ? clip : "";
        status((url.isEmpty() ? "链接交给电脑去剪贴板里拿…" : "拿到链接") + " · 扒字幕中…");
        send(url, meta, pkg);
      } }, 700);
    } }, 900);
  }

  /** 屏幕上的博主名、标题（小红书：「作者xxx」、「标题 ... 展开」；B 站读不到就留空，中台会从视频信息里取） */
  String[] readMeta(AccessibilityNodeInfo root) {
    String author = "", title = "";
    List<AccessibilityNodeInfo> all = new ArrayList<>(); collect(root, all, 0);
    for (AccessibilityNodeInfo n : all) {
      CharSequence d = n.getContentDescription(), t = n.getText();
      String ds = d == null ? "" : d.toString(), ts = t == null ? "" : t.toString();
      if (author.isEmpty() && ds.startsWith("作者") && ds.length() > 2) author = ds.substring(2).trim();
      if (title.isEmpty() && (ts.endsWith("展开") || ds.endsWith("展开"))) title = (ts.isEmpty() ? ds : ts).replaceAll("\\s*\\.\\.\\.\\s*展开$", "").replaceAll("展开$", "").trim();
    }
    return new String[]{author, title};
  }
  void collect(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int d) {
    if (n == null || d > 40 || out.size() > 800) return;
    out.add(n);
    for (int i = 0; i < n.getChildCount(); i++) { try { collect(n.getChild(i), out, d + 1); } catch (Exception ignored) {} }
  }
  AccessibilityNodeInfo find(AccessibilityNodeInfo root, String label, boolean exactDesc) {
    List<AccessibilityNodeInfo> all = new ArrayList<>(); collect(root, all, 0);
    for (AccessibilityNodeInfo n : all) {
      CharSequence d = n.getContentDescription(), t = n.getText();
      if (exactDesc ? (d != null && d.toString().equals(label)) : ((t != null && t.toString().equals(label)) || (d != null && d.toString().equals(label)))) return n;
    }
    return null;
  }
  /** 有的 App 分享按钮的描述是「分享，1234」这种带数字的 */
  AccessibilityNodeInfo findStarts(AccessibilityNodeInfo root, String[] pre) {
    List<AccessibilityNodeInfo> all = new ArrayList<>(); collect(root, all, 0);
    for (AccessibilityNodeInfo n : all) { CharSequence d = n.getContentDescription(); if (d == null) continue; String ds = d.toString(); for (String p : pre) if (ds.startsWith(p) && ds.length() < p.length() + 12) return n; }
    return null;
  }
  AccessibilityNodeInfo findAny(String label) {
    try {
      for (AccessibilityWindowInfo w : s.getWindows()) { AccessibilityNodeInfo r = w.getRoot(); AccessibilityNodeInfo n = find(r, label, false); if (n != null) return n; }
    } catch (Exception ignored) {}
    return find(s.getRootInActiveWindow(), label, false);
  }
  /** 先找能点的父节点 performAction，不行就在它中心模拟点一下 */
  void click(AccessibilityNodeInfo n) {
    AccessibilityNodeInfo c = n;
    for (int i = 0; i < 4 && c != null; i++) { if (c.isClickable() && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return; c = c.getParent(); }
    Rect r = new Rect(); n.getBoundsInScreen(r);
    Path p = new Path(); p.moveTo(r.exactCenterX(), r.exactCenterY());
    try { s.dispatchGesture(new GestureDescription.Builder().addStroke(new GestureDescription.StrokeDescription(p, 0, 50)).build(), null, null); } catch (Exception ignored) {}
  }
  /** 安卓只让"有焦点的窗口"读剪贴板：面板临时拿一下焦点再读 */
  void focusPanel(boolean f) {
    if (panel == null) return;
    if (f) panelLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE; else panelLp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
    try { wm.updateViewLayout(panel, panelLp); if (f) panel.requestFocus(); } catch (Exception ignored) {}
  }
  String readClip(ClipboardManager cm) {
    try {
      ClipData c = cm.getPrimaryClip();
      if (c == null || c.getItemCount() == 0) return null;
      CharSequence t = c.getItemAt(0).coerceToText(s);
      return t == null ? null : t.toString();
    } catch (Exception e) { return null; }
  }

  void send(final String url, final String[] meta, final String pkg) {
    new Thread(new Runnable() { public void run() {
      try {
        JSONObject o = new JSONObject();
        o.put("text", url); o.put("author", meta[0]); o.put("title", meta[1]); o.put("pkg", pkg); o.put("device", device());
        JSONObject r = http("POST", "/api/notebook/grab", o);
        itemId = r.getString("id");
        h.post(new Runnable() { public void run() { poll(); } });
      } catch (final Exception e) { h.post(new Runnable() { public void run() { fail("交给电脑失败：" + e.getMessage()); } }); }
    } }).start();
  }

  // ───────── 拿结果：先出字幕，总结在后台慢慢做 ─────────
  JSONArray tr; JSONObject curItem; long syncAt; double syncT = -1; int curIdx = -1, manual = 0;
  String mode = "sub";   // sub 跟着视频的字幕 / list 全部字幕 / sum 总结
  void poll() {
    if (itemId == null || panel == null) return;
    pollN++;
    new Thread(new Runnable() { public void run() {
      try {
        final JSONObject it = http("GET", "/api/notebook/item?id=" + itemId, null).getJSONObject("item");
        h.post(new Runnable() { public void run() { onItem(it); } });
      } catch (final Exception e) { h.post(new Runnable() { public void run() { if (pollN < 80) h.postDelayed(new Runnable() { public void run() { poll(); } }, 2000); else fail(e.getMessage()); } }); }
    } }).start();
  }
  void onItem(JSONObject it) {
    curItem = it;
    String st = it.optString("status"), msg = it.optString("statusMsg"), ai = it.optString("aiStatus");
    JSONArray t = it.optJSONArray("transcript");
    boolean first = (tr == null || tr.length() == 0) && t != null && t.length() > 0;
    if (t != null && t.length() > 0) tr = t;
    boolean aiDone = it.optJSONObject("ai") != null || ai.startsWith("AI 出错");
    boolean subDone = "ok".equals(st) || "nosub".equals(st) || "err".equals(st);
    String head = it.optString("title", "");
    if (head.length() > 18) head = head.substring(0, 18) + "…";
    status(("err".equals(st) ? "出错：" + msg : tr == null ? msg : head + " · " + tr.length() + " 句") + (aiDone ? " · 总结好了" : !ai.isEmpty() ? " · 总结中" : ""));
    if (first) { mode = "sub"; startSync(); }
    if ("sum".equals(mode)) drawSum(); else if ("list".equals(mode)) drawList(); else drawSub();
    if (!(subDone && aiDone) && pollN < 80) h.postDelayed(new Runnable() { public void run() { poll(); } }, 1500);
    else busy = false;
  }

  // ───────── 跟着视频走：读播放进度（小红书「已播放到1分29秒」、各家的 1:29 / 2:53），读不到就按时间往前走 ─────────
  final java.util.regex.Pattern P1 = java.util.regex.Pattern.compile("已播放到(?:(\\d+)小时)?(\\d+)分(\\d+)秒");
  final java.util.regex.Pattern P2 = java.util.regex.Pattern.compile("^(\\d{1,2}):(\\d{2})(?::(\\d{2}))?\\s*/\\s*\\d");
  final Runnable syncR = new Runnable() { public void run() {
    if (panel == null || tr == null) return;
    double p = readProgress();
    long now = android.os.SystemClock.uptimeMillis();
    if (p >= 0) { syncT = p; syncAt = now; }
    else if (syncT >= 0) { syncT += (now - syncAt) / 1000.0; syncAt = now; }
    if ("sub".equals(mode)) drawSub();
    h.postDelayed(this, 700);
  } };
  void startSync() { h.removeCallbacks(syncR); syncT = 0; syncAt = android.os.SystemClock.uptimeMillis(); manual = 0; h.post(syncR); }
  double readProgress() {
    try {
      AccessibilityNodeInfo r = s.getRootInActiveWindow();
      if (r == null || r.getPackageName() == null || r.getPackageName().toString().equals(s.getPackageName())) return -1;
      List<AccessibilityNodeInfo> all = new ArrayList<>(); collect(r, all, 0);
      for (AccessibilityNodeInfo n : all) {
        for (CharSequence cs : new CharSequence[]{n.getContentDescription(), n.getText()}) {
          if (cs == null) continue; String x = cs.toString();
          java.util.regex.Matcher m = P1.matcher(x);
          if (m.find()) return (m.group(1) == null ? 0 : Integer.parseInt(m.group(1)) * 3600) + Integer.parseInt(m.group(2)) * 60 + Integer.parseInt(m.group(3));
          m = P2.matcher(x.trim());
          if (m.find()) return m.group(3) == null ? Integer.parseInt(m.group(1)) * 60 + Integer.parseInt(m.group(2)) : Integer.parseInt(m.group(1)) * 3600 + Integer.parseInt(m.group(2)) * 60 + Integer.parseInt(m.group(3));
        }
      }
    } catch (Exception ignored) {}
    return -1;
  }
  int idxAt(double t) { int k = 0; for (int i = 0; i < tr.length(); i++) { if (tr.optJSONObject(i).optDouble("t") <= t + 0.3) k = i; else break; } return k; }

  void drawSub() {
    if (bodyTv == null) return;
    if (tr == null || tr.length() == 0) { bodyTv.setText(curItem == null ? "拿链接、扒字幕中…" : curItem.optString("statusMsg")); return; }
    curIdx = Math.max(0, Math.min(tr.length() - 1, idxAt(syncT) + manual));
    SpannableStringBuilder b = new SpannableStringBuilder();
    if (curIdx > 0) { dim(b, tr.optJSONObject(curIdx - 1).optString("text"), 0xFF7C849C, 0.85f); b.append("\n"); }
    JSONObject c = tr.optJSONObject(curIdx);
    boolean starred = isStar(c.optDouble("t"));
    bold(b, (starred ? "★ " : "") + c.optString("text"), 0xFFFFFFFF); b.append("\n");
    if (!c.optString("zh").isEmpty()) { dim(b, c.optString("zh"), 0xFF9AA4B2, 0.85f); b.append("\n"); }
    if (curIdx + 1 < tr.length()) dim(b, tr.optJSONObject(curIdx + 1).optString("text"), 0xFF7C849C, 0.85f);
    bodyTv.setText(b);
  }
  void drawList() {
    if (listBox == null) return;
    listBox.removeAllViews();
    if (tr == null) return;
    for (int i = 0; i < tr.length(); i++) {
      final JSONObject c = tr.optJSONObject(i);
      TextView l = new TextView(s); l.setTextSize(13); l.setPadding(0, (int) (3 * dp), 0, (int) (3 * dp));
      boolean st = isStar(c.optDouble("t"));
      l.setTextColor(i == curIdx ? 0xFFFFFFFF : st ? 0xFFFFD98A : 0xFFC9CFDD);
      l.setText((st ? "★ " : "") + c.optString("text") + (c.optString("zh").isEmpty() ? "" : "\n   " + c.optString("zh")));
      l.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { ask(c); } });
      listBox.addView(l);
    }
  }
  void drawSum() {
    if (bodyTv == null || curItem == null) return;
    JSONObject a = curItem.optJSONObject("ai"); JSONArray ex = curItem.optJSONArray("expressions");
    SpannableStringBuilder b = new SpannableStringBuilder();
    if (a == null) { b.append(curItem.optString("aiStatus").isEmpty() ? "总结还没开始（要有字幕才会做）" : curItem.optString("aiStatus")); aiTv.setText(b); return; }
    // 新版：情景 → 怎么说（每个情景 4 行，短）
    JSONArray sc = curItem.optJSONArray("scenes");
    if (sc != null && sc.length() > 0) {
      for (int i = 0; i < sc.length(); i++) {
        JSONObject x = sc.optJSONObject(i); if (x == null) continue;
        if (i > 0) b.append("\n");
        bold(b, "▸ " + x.optString("scene"), 0xFFFFD98A); b.append("\n");
        bold(b, x.optString("say"), 0xFFFFFFFF); if (!x.optString("zh").isEmpty()) b.append("  ").append(x.optString("zh")); b.append("\n");
        String v = x.optString("vibe") + (x.optString("why").isEmpty() ? "" : "：" + x.optString("why"));
        if (!v.isEmpty()) { int st0 = b.length(); b.append(v).append("\n"); b.setSpan(new android.text.style.ForegroundColorSpan(0xFF8AD1FF), st0, b.length(), 0); }
        if (!x.optString("mine").isEmpty()) { int st0 = b.length(); b.append("我来用 → ").append(x.optString("mine")).append("\n"); b.setSpan(new android.text.style.ForegroundColorSpan(0xFF7EE8B0), st0, b.length(), 0); }
      }
      aiTv.setText(b); return;
    }
    if (!a.optString("summary").isEmpty()) { bold(b, "在说什么", 0xFFFFD98A); b.append("\n").append(a.optString("summary")).append("\n"); }
    if (!a.optString("vibe").isEmpty()) { bold(b, "说话人的语气", 0xFFFFD98A); b.append("\n").append(a.optString("vibe")).append("\n"); }
    if (ex != null) for (int i = 0; i < ex.length(); i++) {
      JSONObject e = ex.optJSONObject(i); if (e == null) continue;
      b.append("\n"); bold(b, "• " + e.optString("expr"), 0xFF7FB0FF); if (!e.optString("zh").isEmpty()) b.append("  ").append(e.optString("zh")); b.append("\n");
      for (String[] k : new String[][]{{"tone", "语气"}, {"who", "对谁说"}, {"spectrum", "光谱"}, {"why", "第一性"}, {"mine", "我来用"}})
        if (!e.optString(k[0]).isEmpty()) b.append("  ").append(k[1]).append("：").append(e.optString(k[0])).append("\n");
    }
    aiTv.setText(b);
  }
  boolean isStar(double t) {
    JSONArray st = curItem == null ? null : curItem.optJSONArray("stars");
    if (st != null) for (int i = 0; i < st.length(); i++) if (Math.abs(st.optDouble(i) - t) < 0.05) return true;
    return false;
  }

  // ───────── 问这一句：几秒出结果，同时加 ★（总结时会优先讲加了 ★ 的） ─────────
  void ask(final JSONObject line) {
    if (itemId == null || line == null) return;
    aiBox.setVisibility(View.VISIBLE);
    aiTv.setText("问 AI：" + line.optString("text") + "\n…");
    try { JSONArray st = curItem.optJSONArray("stars"); if (st == null) { st = new JSONArray(); curItem.put("stars", st); } st.put(line.optDouble("t")); } catch (Exception ignored) {}
    new Thread(new Runnable() { public void run() {
      String r;
      try { JSONObject o = new JSONObject(); o.put("id", itemId); o.put("t", line.optDouble("t")); o.put("text", line.optString("text")); r = http("POST", "/api/notebook/line", o).optString("text"); }
      catch (Exception e) { r = "问不了：" + e.getMessage(); }
      final SpannableStringBuilder b = new SpannableStringBuilder();
      bold(b, line.optString("text"), 0xFF7FB0FF); b.append("\n").append(r);
      h.post(new Runnable() { public void run() { aiTv.setText(b); if ("list".equals(mode)) drawList(); else drawSub(); } });
    } }).start();
  }

  void bold(SpannableStringBuilder b, String t, int color) {
    int st = b.length(); b.append(t);
    b.setSpan(new StyleSpan(Typeface.BOLD), st, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    b.setSpan(new ForegroundColorSpan(color), st, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
  }
  void dim(SpannableStringBuilder b, String t, int color, float size) {
    int st = b.length(); b.append(t);
    b.setSpan(new ForegroundColorSpan(color), st, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    b.setSpan(new android.text.style.RelativeSizeSpan(size), st, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
  }

  // ───────── 面板：小、可拖动。默认只显示「上一句 / 当前句(+中文) / 下一句」 ─────────
  LinearLayout listBox, aiBox; ScrollView listSv; TextView aiTv;
  TextView mk(String t, int color) { TextView b = s.button(t); b.setTextColor(color); b.setTextSize(13); b.setPadding((int) (7 * dp), (int) (3 * dp), (int) (7 * dp), (int) (3 * dp)); return b; }
  void showPanel() {
    if (panel != null) return;
    // 手指按住面板左 / 右 / 下边缘拖：调大小（宽度、字幕和总结区的高度），记住下次用
    panel = new LinearLayout(s) {
      int edge, cand; float sx, sy; int ow, ox, oh;
      int edgeAt(MotionEvent e) {
        float z = 18 * dp; int w = getWidth(), hh = getHeight(), r = 0;
        if (e.getX() < z) r |= 1; else if (e.getX() > w - z) r |= 2;
        if (e.getY() > hh - z) r |= 4;
        return r;
      }
      @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        // 按在边缘先不抢：手指真的拖动了才算调大小，点按钮不受影响
        int act = e.getActionMasked();
        if (act == MotionEvent.ACTION_DOWN) { edge = 0; cand = edgeAt(e); sx = e.getRawX(); sy = e.getRawY(); ow = getWidth(); ox = panelLp.x; oh = extraH; return false; }
        if (act == MotionEvent.ACTION_MOVE && cand != 0 && Math.hypot(e.getRawX() - sx, e.getRawY() - sy) > 8 * dp) { edge = cand; return true; }
        return false;
      }
      @Override public boolean onTouchEvent(MotionEvent e) {
        if (edge == 0 && cand != 0 && e.getActionMasked() == MotionEvent.ACTION_MOVE && Math.hypot(e.getRawX() - sx, e.getRawY() - sy) > 8 * dp) edge = cand;
        if (edge == 0) { if (cand != 0 && e.getActionMasked() == MotionEvent.ACTION_DOWN) return true; return super.onTouchEvent(e); }
        int act = e.getActionMasked(); float dx = e.getRawX() - sx, dy = e.getRawY() - sy;
        int sw = getResources().getDisplayMetrics().widthPixels, minW = (int) (180 * dp);
        if (act == MotionEvent.ACTION_MOVE) {
          if ((edge & 2) != 0) panelLp.width = Math.max(minW, Math.min(sw, (int) (ow + dx)));
          if ((edge & 1) != 0) { int w = Math.max(minW, Math.min(sw, (int) (ow - dx))); panelLp.x = ox + (ow - w); panelLp.width = w; }
          if ((edge & 4) != 0) setExtraH(oh + (int) dy);
          try { wm.updateViewLayout(this, panelLp); } catch (Exception ignored) {}
        } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
          s.sp.edit().putInt("gw", panelLp.width).putInt("gx", panelLp.x).putInt("gh", extraH).apply(); edge = 0;
        }
        return true;
      }
    };
    panel.setOrientation(LinearLayout.VERTICAL);
    int p = (int) (10 * dp); panel.setPadding(p, (int) (6 * dp), p, (int) (6 * dp));
    GradientDrawable bg = new GradientDrawable(); bg.setColor(0xE61C2030); bg.setCornerRadius(14 * dp); bg.setStroke((int) dp, 0x55FF6B8B);
    panel.setBackground(bg); panel.setElevation(10 * dp);
    // 顶栏 = 拖动把手
    LinearLayout top = new LinearLayout(s); top.setGravity(Gravity.CENTER_VERTICAL);
    stTv = new TextView(s); stTv.setTextColor(0xFFFF9BB0); stTv.setTextSize(11); stTv.setSingleLine(true); stTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
    top.addView(stTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
    final TextView bList = mk("全部", 0xFFC9CFDD), bSum = mk("总结", 0xFFFFD98A), bX = mk("✕", 0xFF8F97B8);
    top.addView(bList); top.addView(bSum); top.addView(bX);
    panel.addView(top);
    top.setOnTouchListener(new View.OnTouchListener() { float sx, sy; int ox, oy;
      public boolean onTouch(View v, MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) { sx = e.getRawX(); sy = e.getRawY(); ox = panelLp.x; oy = panelLp.y; return true; }
        if (e.getActionMasked() == MotionEvent.ACTION_MOVE) { panelLp.x = ox + (int) (e.getRawX() - sx); panelLp.y = oy + (int) (e.getRawY() - sy); try { wm.updateViewLayout(panel, panelLp); } catch (Exception ignored) {} return true; }
        if (e.getActionMasked() == MotionEvent.ACTION_UP) s.sp.edit().putInt("gx", panelLp.x).putInt("gy", panelLp.y).apply();
        return true; } });
    // 字幕（三行）
    bodyTv = new TextView(s); bodyTv.setTextColor(0xFFE8EAF0); bodyTv.setTextSize(14); bodyTv.setLineSpacing(1 * dp, 1f); bodyTv.setPadding(0, (int) (4 * dp), 0, (int) (2 * dp));
    bodyTv.setText("拿链接中…");
    panel.addView(bodyTv);
    // 全部字幕（点一句就问）
    listSv = new ScrollView(s); listBox = new LinearLayout(s); listBox.setOrientation(LinearLayout.VERTICAL); listSv.addView(listBox);
    int sh = s.getResources().getDisplayMetrics().heightPixels;
    baseListH = (int) (sh * 0.22); baseAiH = (int) (sh * 0.18);
    panel.addView(listSv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, baseListH));
    listSv.setVisibility(View.GONE);
    // 控制行
    btnRow = new LinearLayout(s); btnRow.setGravity(Gravity.CENTER_VERTICAL);
    TextView prev = mk("◀", 0xFFC9CFDD), next = mk("▶", 0xFFC9CFDD), askB = mk("★ 问这句", 0xFF7FB0FF), save = mk("✓ 收", 0xFFFFD98A), drop = mk("丢", 0xFF8F97B8);
    btnRow.addView(prev); btnRow.addView(askB); btnRow.addView(next);
    View sp = new View(s); btnRow.addView(sp, new LinearLayout.LayoutParams(0, 1, 1));
    btnRow.addView(drop); btnRow.addView(save);
    panel.addView(btnRow);
    // AI 回答 / 总结
    aiBox = new LinearLayout(s); aiBox.setOrientation(LinearLayout.VERTICAL);
    asv = new ScrollView(s); aiTv = new TextView(s); aiTv.setTextColor(0xFFE8EAF0); aiTv.setTextSize(13); aiTv.setLineSpacing(1 * dp, 1f); asv.addView(aiTv);
    aiBox.addView(asv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, baseAiH));
    noteEt = new EditText(s); noteEt.setHint("我的想法（收的时候一起存）"); noteEt.setTextColor(Color.WHITE); noteEt.setHintTextColor(0xFF5D6488); noteEt.setTextSize(13); noteEt.setMaxLines(2);
    noteEt.setOnTouchListener(new View.OnTouchListener() { public boolean onTouch(View v, MotionEvent e) { focusPanel(true); return false; } });
    aiBox.addView(noteEt);
    aiBox.setVisibility(View.GONE);
    panel.addView(aiBox);

    prev.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { manual--; mode = "sub"; drawSub(); } });
    next.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { manual++; mode = "sub"; drawSub(); } });
    askB.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (tr != null && curIdx >= 0) ask(tr.optJSONObject(curIdx)); } });
    bodyTv.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (tr != null && curIdx >= 0) ask(tr.optJSONObject(curIdx)); } });
    bList.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      boolean on = listSv.getVisibility() != View.VISIBLE; listSv.setVisibility(on ? View.VISIBLE : View.GONE); mode = on ? "list" : "sub"; if (on) drawList(); } });
    bSum.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      boolean on = !"sum".equals(mode) || aiBox.getVisibility() != View.VISIBLE; mode = on ? "sum" : "sub"; aiBox.setVisibility(on ? View.VISIBLE : View.GONE); if (on) drawSum(); } });
    bX.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { hidePanel(); } });
    save.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { act("/api/notebook/confirm", "已放进笔记本 ✦"); } });
    drop.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { act("/api/notebook/discard", "已丢弃"); } });

    int sw = s.getResources().getDisplayMetrics().widthPixels;
    panelLp = new WindowManager.LayoutParams(s.sp.getInt("gw", Math.min((int) (sw * 0.62), (int) (400 * dp))), ViewGroup.LayoutParams.WRAP_CONTENT, LookupService.TYPE_A11Y_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT);
    panelLp.gravity = Gravity.TOP | Gravity.LEFT;
    panelLp.x = s.sp.getInt("gx", (int) (12 * dp)); panelLp.y = s.sp.getInt("gy", (int) (sh * 0.12));
    panelLp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN;
    panelLp.setTitle("StarryGrabPanel");
    try { wm.addView(panel, panelLp); setExtraH(s.sp.getInt("gh", 0)); } catch (Exception e) { panel = null; }
  }
  ScrollView asv; int baseListH, baseAiH, extraH;
  // 往下拉面板下边缘：「全部字幕」和「总结」两块一起变高（最少原来的一半）
  void setExtraH(int v) {
    int sh = s.getResources().getDisplayMetrics().heightPixels;
    extraH = Math.max(-baseAiH / 2, Math.min((int) (sh * 0.5), v));
    if (listSv != null) { ViewGroup.LayoutParams lp = listSv.getLayoutParams(); lp.height = baseListH + extraH; listSv.setLayoutParams(lp); }
    if (asv != null) { ViewGroup.LayoutParams lp = asv.getLayoutParams(); lp.height = baseAiH + extraH; asv.setLayoutParams(lp); }
  }
  void hidePanel() { h.removeCallbacks(syncR); if (panel != null) { try { wm.removeView(panel); } catch (Exception ignored) {} panel = null; } busy = false; }
  void status(String m) { if (stTv != null) stTv.setText(m); }
  void fail(String m) { busy = false; showPanel(); status(m); if (bodyTv != null && (tr == null)) bodyTv.setText(m); Log.w(T, m); }

  void act(final String path, final String okMsg) {
    if (itemId == null) { hidePanel(); return; }
    final String note = noteEt == null ? "" : noteEt.getText().toString();
    new Thread(new Runnable() { public void run() {
      String m;
      try { JSONObject o = new JSONObject(); o.put("id", itemId); if (!note.isEmpty()) o.put("note", note); http("POST", path, o); m = okMsg; }
      catch (Exception e) { m = "失败：" + e.getMessage(); }
      final String fm = m;
      h.post(new Runnable() { public void run() { status(fm); focusPanel(false); if (fm.equals(okMsg)) { itemId = null; h.postDelayed(new Runnable() { public void run() { hidePanel(); } }, 900); } } });
    } }).start();
  }

  // ───────── 和中台说话 ─────────
  static String device() { String m = Build.MODEL == null ? "" : Build.MODEL; return m.startsWith("OPD") ? "平板" : m.startsWith("PMA") ? "X9" : m.startsWith("RMX") ? "Neo8" : m; }
  JSONObject http(String method, String path, JSONObject body) throws Exception {
    Exception last = null;
    for (String hub : LookupService.HUBS) {
      try {
        HttpURLConnection c = (HttpURLConnection) new URL(hub + path).openConnection();
        c.setConnectTimeout(2500); c.setReadTimeout(30000); c.setRequestMethod(method);
        c.setRequestProperty("X-Starry-Token", s.sp.getString("token", "xIAAHxjR85iVR2w2"));
        if (body != null) { c.setDoOutput(true); c.setRequestProperty("Content-Type", "application/json"); try (OutputStream o = c.getOutputStream()) { o.write(body.toString().getBytes("UTF-8")); } }
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream(); byte[] buf = new byte[8192]; int n;
        while (in != null && (n = in.read(buf)) > 0) bo.write(buf, 0, n);
        JSONObject j = new JSONObject(bo.toString("UTF-8"));
        if (!j.optBoolean("ok")) throw new Exception(j.optString("error", "HTTP " + code));
        return j;
      } catch (Exception e) { last = e; if (e.getMessage() != null && !e.getMessage().startsWith("failed to connect") && !(e instanceof java.net.ConnectException) && !(e instanceof java.net.SocketTimeoutException)) throw e; }
    }
    throw last == null ? new Exception("没配置群星地址") : last;
  }
}
