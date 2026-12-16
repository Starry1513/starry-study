package com.starry.lookup;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** 和群星中台说话：交一条笔记、交平台图标；连不上就先存本机，下次补传 */
public class NbHub {
  static SharedPreferences sp(Context c) { return c.getSharedPreferences("hub", 0); }   // 「收进」的队列和地址单独放
  static String[] hubs(Context c) { return sp(c).getString("hubs", "192.168.0.229:8787,100.79.92.113:8787").split(","); }
  static String token(Context c) { return sp(c).getString("token", "xIAAHxjR85iVR2w2"); }

  static String device() {
    String m = Build.MODEL == null ? "" : Build.MODEL;
    if (m.startsWith("OPD")) return "平板";
    if (m.startsWith("PMA")) return "X9";
    if (m.startsWith("RMX")) return "Neo8";
    return m;
  }

  /** POST 到第一个连得上的中台；成功返回响应文本，全失败抛异常 */
  static String post(Context c, String path, JSONObject body) throws Exception {
    byte[] b = body.toString().getBytes("UTF-8");
    Exception last = null;
    for (String h : hubs(c)) {
      h = h.trim(); if (h.isEmpty()) continue;
      try {
        HttpURLConnection k = (HttpURLConnection) new URL("http://" + h + path).openConnection();
        k.setConnectTimeout(2500); k.setReadTimeout(8000); k.setDoOutput(true); k.setRequestMethod("POST");
        k.setRequestProperty("Content-Type", "application/json");
        k.setRequestProperty("X-Starry-Token", token(c));
        try (OutputStream o = k.getOutputStream()) { o.write(b); }
        int code = k.getResponseCode();
        InputStream in = code < 400 ? k.getInputStream() : k.getErrorStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream(); byte[] buf = new byte[4096]; int n;
        while (in != null && (n = in.read(buf)) > 0) bo.write(buf, 0, n);
        String r = bo.toString("UTF-8");
        if (code == 200) return r;
        last = new Exception("群星返回 " + code + "：" + r);
      } catch (Exception e) { last = e; }
    }
    throw last == null ? new Exception("没配置群星地址") : last;
  }

  /** 交一条；失败就进本机队列 */
  static boolean send(Context c, JSONObject item) {
    try { post(c, "/api/notebook/add", item); return true; }
    catch (Exception e) { queue(c, item); return false; }
  }
  static synchronized void queue(Context c, JSONObject item) {
    try { JSONArray q = new JSONArray(sp(c).getString("queue", "[]")); q.put(item); sp(c).edit().putString("queue", q.toString()).apply(); } catch (Exception ignored) {}
  }
  static int pending(Context c) { try { return new JSONArray(sp(c).getString("queue", "[]")).length(); } catch (Exception e) { return 0; } }
  /** 补传队列，返回还剩几条 */
  static synchronized int flush(Context c) {
    try {
      JSONArray q = new JSONArray(sp(c).getString("queue", "[]")), left = new JSONArray();
      for (int i = 0; i < q.length(); i++) { try { post(c, "/api/notebook/add", q.getJSONObject(i)); } catch (Exception e) { left.put(q.get(i)); } }
      sp(c).edit().putString("queue", left.toString()).apply();
      return left.length();
    } catch (Exception e) { return pending(c); }
  }

  /** 把来源 App 的图标交给中台（每个包只交一次），笔记本里用它当平台图标 */
  static void icon(Context c, String pkg) {
    if (pkg == null || sp(c).getBoolean("icon_" + pkg, false)) return;
    try {
      Drawable d = c.getPackageManager().getApplicationIcon(pkg);
      Bitmap bm = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888);
      Canvas cv = new Canvas(bm); d.setBounds(0, 0, 128, 128); d.draw(cv);
      ByteArrayOutputStream bo = new ByteArrayOutputStream(); bm.compress(Bitmap.CompressFormat.PNG, 100, bo);
      JSONObject o = new JSONObject(); o.put("pkg", pkg); o.put("png", Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP));
      post(c, "/api/notebook/icon", o);
      sp(c).edit().putBoolean("icon_" + pkg, true).apply();
    } catch (PackageManager.NameNotFoundException ignored) {
    } catch (Exception ignored) {}   // 不是认识的平台会被中台拒绝，没关系
  }
}
