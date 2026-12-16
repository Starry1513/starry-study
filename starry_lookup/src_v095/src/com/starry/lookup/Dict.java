package com.starry.lookup;

import android.content.Context;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.HashMap;
import java.util.Locale;
import java.util.zip.GZIPInputStream;

/** 本地词典：ECDICT 精简版（约 6 万词），整个放内存，查一次不到 1 毫秒 */
public class Dict {
  static final HashMap<String, String[]> E = new HashMap<>(90000);   // 词头 -> {音标, 释义}
  static final HashMap<String, String> FORM = new HashMap<>(90000);  // 变形 -> 原形
  static volatile boolean ready;
  static long loadMs;

  public static class R { public String head, phon, def; }

  /** aapt 打包时会把 .gz 解压、去掉后缀，两种都试 */
  static java.io.InputStream open(Context c) throws java.io.IOException {
    try { return c.getAssets().open("dict.tsv"); }
    catch (java.io.IOException e) { return new GZIPInputStream(c.getAssets().open("dict.tsv.gz"), 1 << 16); }
  }

  static synchronized void load(Context c) {
    if (ready) return;
    long t0 = System.currentTimeMillis();
    try (BufferedReader r = new BufferedReader(new InputStreamReader(open(c), "UTF-8"), 1 << 16)) {
      String line;
      while ((line = r.readLine()) != null) {
        int a = line.indexOf('\t'); if (a <= 0) continue;
        int b = line.indexOf('\t', a + 1); if (b < 0) continue;
        int d = line.indexOf('\t', b + 1);
        String w = line.substring(0, a);
        String def = d < 0 ? line.substring(b + 1) : line.substring(b + 1, d);
        if (!E.containsKey(w)) E.put(w, new String[]{line.substring(a + 1, b), def});
        if (d >= 0 && d + 1 < line.length()) {
          for (String p : line.substring(d + 1).split("/")) {
            int k = p.indexOf(':'); if (k != 1) continue;
            char t = p.charAt(0); if (t == '0' || t == '1') continue;
            String f = p.substring(2).toLowerCase(Locale.ROOT);
            if (!f.equals(w) && !FORM.containsKey(f)) FORM.put(f, w);
          }
        }
      }
    } catch (Exception e) { android.util.Log.e(LookupService.T, "dict", e); }
    loadMs = System.currentTimeMillis() - t0;
    ready = true;
  }

  static String[] get(String w) {
    String[] e = E.get(w);
    if (e == null) e = E.get(w.toLowerCase(Locale.ROOT));
    return e;
  }

  static R res(String head, String[] e) { R r = new R(); r.head = head; r.phon = e[0]; r.def = e[1]; return r; }

  private static final String[] SUF = {"ies","y", "ied","y", "ier","y", "iest","y", "ily","y", "es","", "s","", "ed","", "ed","e", "ing","", "ing","e", "er","", "er","e", "est","", "est","e", "ly","", "d",""};

  /** 先查原词，再查词形表，最后按常见后缀猜原形 */
  static R lookup(String raw) {
    if (!ready || raw == null) return null;
    String w = raw.replace('’', '\'');
    if (w.endsWith("'s")) w = w.substring(0, w.length() - 2);
    w = w.replaceAll("^[-']+|[-']+$", "");
    if (w.isEmpty()) return null;
    String low = w.toLowerCase(Locale.ROOT);
    String[] e = get(w);
    // 全小写词优先用小写词头（避免 "us" 查到 "US"）
    if (e != null && !w.equals(low) && E.containsKey(low)) return res(low, E.get(low));
    if (e != null) return res(E.containsKey(w) ? w : low, e);
    String f = FORM.get(low);
    if (f != null && (e = get(f)) != null) return res(f, e);
    for (int i = 0; i < SUF.length; i += 2) {
      String s = SUF[i];
      if (low.length() > s.length() + 2 && low.endsWith(s)) {
        String base = low.substring(0, low.length() - s.length()) + SUF[i + 1];
        if ((e = E.get(base)) != null) return res(base, e);
        int n = base.length();   // stopped -> stop
        if (SUF[i + 1].isEmpty() && n > 3 && base.charAt(n - 1) == base.charAt(n - 2) && (e = E.get(base.substring(0, n - 1))) != null)
          return res(base.substring(0, n - 1), e);
      }
    }
    if (low.contains("-")) {   // well-known -> 拆开查最后一段
      String last = low.substring(low.lastIndexOf('-') + 1);
      if (last.length() > 2) return lookup(last);
    }
    return null;
  }
}
