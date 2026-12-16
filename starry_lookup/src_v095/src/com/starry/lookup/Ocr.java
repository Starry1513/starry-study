package com.starry.lookup;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * 本机 OCR：PP-OCRv5 mobile（文字检测 + 英文识别），用 ONNX Runtime 跑，不联网。
 * 只在 App 不给无障碍文字（比如 Notion 的网页正文）时用。
 */
public class Ocr {
  static final String T = "StarryOcr";

  public static class Line {
    public RectF box;            // 屏幕坐标（已加窗口偏移）
    public String text = "";
    public float[] cx;           // 每个字符中心的 x（和 text 一一对应）
    public float charW;          // 平均字宽
  }

  static Ocr I;
  static String loadErr;

  final OrtEnvironment env;
  final OrtSession det, rec;
  final String[] chars;          // 下标 k-1 → 字符（k=0 是 CTC 空白）

  static synchronized Ocr get(Context c) {
    if (I != null || loadErr != null) return I;
    try { I = new Ocr(c); }
    catch (Throwable t) { loadErr = String.valueOf(t); Log.e(T, "load", t); }
    return I;
  }

  static byte[] asset(Context c, String name) throws Exception {
    try (InputStream in = c.getAssets().open(name)) {
      ByteArrayOutputStream o = new ByteArrayOutputStream(1 << 20);
      byte[] b = new byte[1 << 16]; int n;
      while ((n = in.read(b)) > 0) o.write(b, 0, n);
      return o.toByteArray();
    }
  }

  Ocr(Context c) throws Exception {
    long t0 = System.currentTimeMillis();
    env = OrtEnvironment.getEnvironment();
    OrtSession.SessionOptions o = new OrtSession.SessionOptions();
    o.setIntraOpNumThreads(4);
    o.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
    det = env.createSession(asset(c, "ocr/det.onnx"), o);
    OrtSession.SessionOptions o2 = new OrtSession.SessionOptions();
    o2.setIntraOpNumThreads(2);   // 识别：3 个线程同时跑不同的行，每个 2 线程
    o2.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
    rec = env.createSession(asset(c, "ocr/rec.onnx"), o2);
    String[] cs = new String(asset(c, "ocr/chars.txt"), "UTF-8").split("\n", -1);
    ArrayList<String> l = new ArrayList<>();
    for (String s : cs) if (!s.isEmpty()) l.add(s);
    l.add(" ");
    chars = l.toArray(new String[0]);
    Log.i(T, "loaded in " + (System.currentTimeMillis() - t0) + "ms chars=" + chars.length);
  }

  long lastDetMs, lastRecMs; int lastBoxes;

  public interface Progress { void partial(List<Line> soFar); }
  final java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(3);

  /** 整张图：检测所有文字行，再 3 个线程并行逐行识别；每识别完约 1/4 就回调一次，先出来的行先能点。ox/oy 是图在屏幕上的偏移 */
  List<Line> run(final Bitmap bmp, final int ox, final int oy, int maxSide, Progress pg) throws Exception {
    long t0 = System.currentTimeMillis();
    List<RectF> all = detect(bmp, maxSide);
    long t1 = System.currentTimeMillis();
    final ArrayList<RectF> boxes = new ArrayList<>();
    for (RectF b : all) if (b.width() >= b.height() * 0.9f) boxes.add(b);   // 单个符号、图标：不可能是要查的单词
    final Line[] res = new Line[boxes.size()];
    ArrayList<java.util.concurrent.Future<?>> fs = new ArrayList<>();
    for (int k = 0; k < boxes.size(); k++) {
      final int i = k;
      fs.add(pool.submit(new Runnable() { public void run() {
        try {
          Line ln = recognize(bmp, boxes.get(i));
          if (ln == null || ln.text.trim().isEmpty()) return;
          ln.box.offset(ox, oy);
          for (int j = 0; j < ln.cx.length; j++) ln.cx[j] += ox;
          res[i] = ln;
        } catch (Throwable t) { Log.w(T, "rec", t); }
      } }));
    }
    int step = Math.max(8, fs.size() / 4);
    for (int k = 0; k < fs.size(); k++) {
      fs.get(k).get();
      if (pg != null && (k + 1) % step == 0 && k + 1 < fs.size()) pg.partial(collect(res, k + 1));
    }
    lastDetMs = t1 - t0; lastRecMs = System.currentTimeMillis() - t1; lastBoxes = all.size();
    return collect(res, res.length);
  }

  static List<Line> collect(Line[] res, int upto) {
    ArrayList<Line> out = new ArrayList<>();
    for (int i = 0; i < upto; i++) if (res[i] != null) out.add(res[i]);
    return out;
  }

  // ───────── 文字检测（DB） ─────────
  List<RectF> detect(Bitmap bmp, int maxSide) throws Exception {
    int W = bmp.getWidth(), H = bmp.getHeight();
    float s = Math.min(1f, maxSide / (float) Math.max(W, H));
    int w = Math.max(32, Math.round(W * s / 32f) * 32), h = Math.max(32, Math.round(H * s / 32f) * 32);
    Bitmap sb = Bitmap.createScaledBitmap(bmp, w, h, true);
    int[] px = new int[w * h]; sb.getPixels(px, 0, w, 0, 0, w, h);
    if (sb != bmp) sb.recycle();
    int n = w * h;
    float[] in = new float[3 * n];
    // BGR，ImageNet 均值方差
    for (int i = 0; i < n; i++) {
      int p = px[i];
      in[i] = (((p) & 255) / 255f - 0.485f) / 0.229f;
      in[n + i] = (((p >> 8) & 255) / 255f - 0.456f) / 0.224f;
      in[2 * n + i] = (((p >> 16) & 255) / 255f - 0.406f) / 0.225f;
    }
    float[] prob = new float[n];
    try (OnnxTensor x = OnnxTensor.createTensor(env, FloatBuffer.wrap(in), new long[]{1, 3, h, w});
         OrtSession.Result r = det.run(Collections.singletonMap("x", x))) {
      FloatBuffer fb = ((OnnxTensor) r.get(0)).getFloatBuffer();
      fb.get(prob, 0, Math.min(n, fb.remaining()));
    }
    boolean[] seen = new boolean[n];
    int[] q = new int[n];
    ArrayList<RectF> boxes = new ArrayList<>();
    for (int i0 = 0; i0 < n; i0++) {
      if (seen[i0] || prob[i0] <= 0.3f) continue;
      int qh = 0, qt = 0; q[qt++] = i0; seen[i0] = true;
      int minx = w, maxx = 0, miny = h, maxy = 0, cnt = 0; float sc = 0;
      while (qh < qt) {
        int i = q[qh++]; int y = i / w, x = i - y * w;
        cnt++; sc += prob[i];
        if (x < minx) minx = x; if (x > maxx) maxx = x; if (y < miny) miny = y; if (y > maxy) maxy = y;
        if (x > 0 && !seen[i - 1] && prob[i - 1] > 0.3f) { seen[i - 1] = true; q[qt++] = i - 1; }
        if (x < w - 1 && !seen[i + 1] && prob[i + 1] > 0.3f) { seen[i + 1] = true; q[qt++] = i + 1; }
        if (y > 0 && !seen[i - w] && prob[i - w] > 0.3f) { seen[i - w] = true; q[qt++] = i - w; }
        if (y < h - 1 && !seen[i + w] && prob[i + w] > 0.3f) { seen[i + w] = true; q[qt++] = i + w; }
      }
      int bw = maxx - minx + 1, bh = maxy - miny + 1;
      if (Math.min(bw, bh) < 3 || sc / cnt < 0.6f) continue;
      float d = bw * bh * 1.5f / (2f * (bw + bh));   // unclip
      float sx = W / (float) w, sy = H / (float) h;
      RectF b = new RectF(Math.max(0, (minx - d) * sx), Math.max(0, (miny - d) * sy), Math.min(W, (maxx + 1 + d) * sx), Math.min(H, (maxy + 1 + d) * sy));
      if (b.width() >= 4 && b.height() >= 4) boxes.add(b);
    }
    Collections.sort(boxes, new Comparator<RectF>() { public int compare(RectF a, RectF b) {
      int c = Float.compare(a.top, b.top); return c != 0 ? c : Float.compare(a.left, b.left); } });
    return boxes;
  }

  // ───────── 单行识别（CTC） ─────────
  Line recognize(Bitmap bmp, RectF b) throws Exception {
    int x0 = (int) b.left, y0 = (int) b.top, bw = (int) Math.ceil(b.right) - x0, bh = (int) Math.ceil(b.bottom) - y0;
    bw = Math.min(bw, bmp.getWidth() - x0); bh = Math.min(bh, bmp.getHeight() - y0);
    if (bw < 4 || bh < 4) return null;
    int cw = Math.max(8, Math.min(3200, Math.round(48f * bw / bh)));
    Bitmap crop = Bitmap.createBitmap(bmp, x0, y0, bw, bh);
    Bitmap sb = Bitmap.createScaledBitmap(crop, cw, 48, true);
    if (crop != bmp && crop != sb) crop.recycle();
    int n = cw * 48;
    int[] px = new int[n]; sb.getPixels(px, 0, cw, 0, 0, cw, 48);
    sb.recycle();
    float[] in = new float[3 * n];
    for (int i = 0; i < n; i++) {
      int p = px[i];
      in[i] = ((p) & 255) / 127.5f - 1f;
      in[n + i] = ((p >> 8) & 255) / 127.5f - 1f;
      in[2 * n + i] = ((p >> 16) & 255) / 127.5f - 1f;
    }
    float[] out; int steps, cls;
    try (OnnxTensor x = OnnxTensor.createTensor(env, FloatBuffer.wrap(in), new long[]{1, 3, 48, cw});
         OrtSession.Result r = rec.run(Collections.singletonMap("x", x))) {
      OnnxTensor o = (OnnxTensor) r.get(0);
      long[] sh = o.getInfo().getShape();
      steps = (int) sh[1]; cls = (int) sh[2];
      FloatBuffer fb = o.getFloatBuffer();
      out = new float[steps * cls]; fb.get(out);
    }
    StringBuilder sbu = new StringBuilder(); float[] cx = new float[steps]; int nc = 0, prev = 0;
    for (int t = 0; t < steps; t++) {
      int best = 0; float bv = -1e9f; int base = t * cls;
      for (int k = 0; k < cls; k++) { float v = out[base + k]; if (v > bv) { bv = v; best = k; } }
      if (best != 0 && best != prev && best - 1 < chars.length) {
        String ch = chars[best - 1];
        for (int j = 0; j < ch.length(); j++) { sbu.append(ch.charAt(j)); cx[nc++] = b.left + (t + 0.5f) / steps * b.width(); }
      }
      prev = best;
    }
    Line ln = new Line();
    ln.box = new RectF(b); ln.text = sbu.toString();
    ln.cx = new float[nc]; System.arraycopy(cx, 0, ln.cx, 0, nc);
    ln.charW = nc > 0 ? b.width() / Math.max(1, nc) : 0;
    return ln;
  }

  // ───────── 词典纠错：手写风格字体里 u 像 n、rn 像 m 之类 ─────────
  static final String[][] PAIRS = {{"n", "u"}, {"u", "n"}, {"rn", "m"}, {"m", "rn"}, {"l", "i"}, {"i", "l"}, {"I", "l"}, {"l", "I"},
      {"0", "o"}, {"1", "l"}, {"c", "e"}, {"e", "c"}, {"a", "o"}, {"o", "a"}, {"h", "b"}, {"v", "y"}, {"t", "f"}, {"f", "t"}};
  static final HashMap<String, String> fixCache = new HashMap<>();

  static boolean known(String w) { return Dict.lookup(w) != null; }

  /** 返回纠正后的词；实在找不到就返回 null（说明多半不是英文单词，比如中文被认成的乱码） */
  static String fix(String w) {
    if (w.length() < 2 && !w.equals("a") && !w.equals("I")) return null;
    synchronized (fixCache) { if (fixCache.containsKey(w)) return fixCache.get(w); }
    String res = null;
    if (known(w)) res = w;
    else {
      HashSet<String> seen = new HashSet<>(); seen.add(w);
      ArrayDeque<String> q = new ArrayDeque<>(); ArrayDeque<Integer> dq = new ArrayDeque<>();
      q.add(w); dq.add(0);
      search:
      while (!q.isEmpty() && seen.size() < 600) {
        String s = q.poll(); int d = dq.poll();
        if (d >= 4) continue;
        for (String[] p : PAIRS) {
          int i = s.indexOf(p[0]);
          while (i >= 0) {
            String t = s.substring(0, i) + p[1] + s.substring(i + p[0].length());
            if (seen.add(t)) {
              if (known(t)) { res = t; break search; }
              q.add(t); dq.add(d + 1);
            }
            i = s.indexOf(p[0], i + 1);
          }
        }
      }
    }
    synchronized (fixCache) { if (fixCache.size() > 5000) fixCache.clear(); fixCache.put(w, res); }
    return res;
  }
}
