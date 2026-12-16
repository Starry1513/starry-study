package com.starry.eudicai;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;

/**
 * 在欧路进程里：收到 com.starry.eudicai.EXPLAIN（id, word, sent）后，
 * 用欧路自己的 AiWriterBuilder 构造 /writer/explain_with_context 请求，交给欧路自己的发送方法（它用当前登录态），
 * 把流式结果用广播 com.starry.lookup.EXPLAIN_CHUNK 发回去。
 * 不读取、不导出任何凭证；每次点词只发一个请求。
 */
public class Bridge {
  static final String T = "StarryEudicAI";
  static final String A_EXPLAIN = "com.starry.eudicai.EXPLAIN", A_CANCEL = "com.starry.eudicai.CANCEL", A_PING = "com.starry.eudicai.PING";
  static final String A_REPLY = "com.starry.lookup.EXPLAIN_CHUNK";
  static final String PERM = "com.starry.eudicai.USE";
  static final long TIMEOUT_MS = 60000, THROTTLE_MS = 120;

  static Context ctx; static ClassLoader cl;
  static final Handler h = new Handler(Looper.getMainLooper());
  static boolean resolved; static String resolveErr = "";
  static Method mInst, mSend, mCancel, mBuild;
  static Class<?> cbIface;

  // 当前请求（只在主线程改）
  static String curId, replyPkg; static boolean dbg; static StringBuilder full; static long lastAt, lastSent; static boolean dirty;

  static void start(Context c, ClassLoader loader) {
    if (ctx != null) return;
    ctx = c.getApplicationContext() != null ? c.getApplicationContext() : c; cl = loader;
    IntentFilter f = new IntentFilter();
    f.addAction(A_EXPLAIN); f.addAction(A_CANCEL); f.addAction(A_PING);
    if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(rcv, f, PERM, h, 2 /* RECEIVER_EXPORTED */);
    else ctx.registerReceiver(rcv, f, PERM, h);
    log("receiver registered");
  }

  static void log(String s) { Log.i(T, s); try { de.robv.android.xposed.XposedBridge.log(T + ": " + s); } catch (Throwable ignored) {} }

  // ───────── 按签名找欧路的方法（类名和方法名都是混淆过的，升级后可能变） ─────────
  static final String[] SENDER_CANDS = {
    "catch", "break", "try", "case", "do", "for", "if", "new", "else", "void",
    "char", "byte", "long", "int", "short", "float", "double", "goto", "this",
    "super", "while", "switch", "return", "throw", "throws", "final", "finally",
    "class", "const", "enum", "native", "public", "static", "import", "default",
    "extends", "package", "private", "boolean", "continue", "abstract", "volatile",
    "protected", "interface", "transient", "implements", "instanceof", "synchronized", "strictfp"
  };

  static boolean resolve() {
    if (resolved) return true;
    mInst = null; mSend = null; mCancel = null; mBuild = null; cbIface = null;
    try {
      Class<?> builder = Class.forName("com.eusoft.dict.AiWriterBuilder", false, cl);
      Class<?> req = Class.forName("com.eusoft.dict.AiWriterBuilder$AiWriterRequest", false, cl);
      Class<?> brk = null;
      for (String cand : SENDER_CANDS) {
        Class<?> c;
        try { c = Class.forName("com.eusoft.dict." + cand, false, cl); } catch (Throwable ignored) { continue; }
        Method inst = null, send = null, cancel = null; Class<?> cb = null; boolean dup = false;
        for (Method m : c.getDeclaredMethods()) {
          Class<?>[] p = m.getParameterTypes();
          if (Modifier.isStatic(m.getModifiers()) && p.length == 0 && m.getReturnType() == c) inst = m;
          if (!Modifier.isStatic(m.getModifiers()) && p.length == 3 && p[0] == req && p[1].isInterface() && p[2] == boolean.class && m.getReturnType() == void.class) {
            if (send != null) { dup = true; break; }
            send = m; cb = p[1];
          }
          if (m.getName().equals("ၰ") && p.length == 0 && !Modifier.isStatic(m.getModifiers())) cancel = m;
        }
        if (!dup && inst != null && send != null) { brk = c; mInst = inst; mSend = send; mCancel = cancel; cbIface = cb; break; }
      }
      for (Method m : builder.getDeclaredMethods()) {
        Class<?>[] p = m.getParameterTypes();
        if (Modifier.isStatic(m.getModifiers()) && m.getReturnType() == req && p.length == 5 && p[0] == String.class && p[1] == String.class
            && p[2] == String.class && p[3] == String.class && p[4] == boolean.class) {
          if (mBuild != null) throw new IllegalStateException("构造方法不唯一");
          mBuild = m;
        }
      }
      if (mInst == null || mSend == null || mBuild == null)
        throw new IllegalStateException("没找到：" + (mInst == null ? "单例 " : "") + (mSend == null ? "发送 " : "") + (mBuild == null ? "构造" : ""));
      mInst.setAccessible(true); mSend.setAccessible(true); mBuild.setAccessible(true);
      if (mCancel != null) mCancel.setAccessible(true);
      resolved = true; resolveErr = "";
      log("resolved cls=" + brk.getName() + " send=" + mSend.getName() + " build=" + mBuild.getName() + " cancel=" + (mCancel != null));
      return true;
    } catch (Throwable t) { resolveErr = String.valueOf(t); log("resolve failed: " + t); return false; }
  }

  static final BroadcastReceiver rcv = new BroadcastReceiver() {
    @Override public void onReceive(Context c, Intent i) {
      String a = i.getAction();
      String pkg = i.getStringExtra("reply_pkg"); if (pkg == null) pkg = "com.starry.lookup";
      if (A_PING.equals(a)) {
        boolean ok = resolve();
        reply(pkg, "ping", ok ? "ready" : "", true, ok ? null : "欧路接口不可用：" + resolveErr, 0);
      } else if (A_CANCEL.equals(a)) {
        String id = i.getStringExtra("id");
        if (curId != null && (id == null || id.equals(curId))) { cancelCur(); }
      } else if (A_EXPLAIN.equals(a)) {
        dbg = i.getBooleanExtra("debug", false);
        explain(pkg, i.getStringExtra("id"), i.getStringExtra("word"), i.getStringExtra("sent"), i.getStringExtra("lang"));
      }
    }
  };

  static void cancelCur() {
    if (curId == null) return;
    try { if (mCancel != null) mCancel.invoke(mInst.invoke(null)); } catch (Throwable t) { log("cancel: " + t); }
    curId = null;
  }

  static void explain(String pkg, String id, String word, String sent, String lang) {
    if (id == null || word == null || word.trim().isEmpty()) return;
    if (!resolve()) { reply(pkg, id, "", true, "欧路接口不可用：" + resolveErr, 0); return; }
    if (curId != null) cancelCur();   // 新点了一个词：前一个不要了
    curId = id; replyPkg = pkg; full = new StringBuilder(); lastAt = SystemClock.uptimeMillis(); lastSent = 0; dirty = false;
    final String myId = id;
    try {
      Object req = mBuild.invoke(null, word.trim(), sent == null ? "" : sent.trim(), lang == null ? "en" : lang, "", true);
      if (req == null) throw new IllegalStateException("构造请求失败");
      Object cb = Proxy.newProxyInstance(cl, new Class[]{cbIface}, new InvocationHandler() {
        @Override public Object invoke(Object p, Method m, Object[] a) {
          if (m.getDeclaringClass() == Object.class) {
            if (m.getName().equals("equals")) return p == a[0];
            if (m.getName().equals("hashCode")) return System.identityHashCode(p);
            return "StarryEudicAICallback";
          }
          if (a != null && a.length == 1) { final Object r = a[0]; h.post(new Runnable() { public void run() { onResult(myId, r); } }); }
          else if (a != null && a.length == 2) {
            final int code = a[0] instanceof Integer ? (Integer) a[0] : -1; final Object e = a[1];
            h.post(new Runnable() { public void run() { onFail(myId, code, e); } });
          }
          return null;
        }
      });
      log("explain id=" + id + " word=" + word);
      mSend.invoke(mInst.invoke(null), req, cb, true);
      h.postDelayed(new Runnable() { public void run() { watchdog(myId); } }, 5000);
    } catch (Throwable t) {
      Throwable c = t.getCause() != null ? t.getCause() : t;
      log("explain failed: " + c);
      curId = null; reply(pkg, id, "", true, "调用欧路失败：" + c, 0);
    }
  }

  static void watchdog(String id) {
    if (!id.equals(curId)) return;
    if (SystemClock.uptimeMillis() - lastAt > TIMEOUT_MS) { String p = replyPkg; String txt = full.toString(); cancelCur(); reply(p, id, txt, true, "欧路超时没有返回", 0); return; }
    h.postDelayed(new Runnable() { public void run() { watchdog(id); } }, 5000);
  }

  static Object f(Object o, String n) { try { Field x = o.getClass().getField(n); x.setAccessible(true); return x.get(o); } catch (Throwable t) { return null; } }
  static boolean b(Object o, String n) { try { Method m = o.getClass().getMethod(n); return Boolean.TRUE.equals(m.invoke(o)); } catch (Throwable t) { return false; } }
  static String s(Object o, String n) { try { Object v = o.getClass().getMethod(n).invoke(o); return v == null ? "" : v.toString(); } catch (Throwable t) { return ""; } }

  static void onResult(String id, Object r) {
    if (!id.equals(curId) || r == null) return;
    lastAt = SystemClock.uptimeMillis();
    Object codeO = f(r, "code"); int code = codeO instanceof Integer ? (Integer) codeO : 0;
    if (b(r, "needLogin") || b(r, "needPurchase") || b(r, "needVip")) {
      String msg = s(r, "getMessage"); if (msg.isEmpty()) msg = b(r, "needLogin") ? "欧路没有登录" : "欧路提示需要会员或额度";
      finish(id, msg, code); return;
    }
    Object res = f(r, "result");
    if (res == null) {
      if (full.length() == 0 && !Boolean.TRUE.equals(f(r, "success"))) { String msg = s(r, "getMessage"); finish(id, msg.isEmpty() ? "欧路没有返回内容" : msg, code); }
      else finish(id, null, code);
      return;
    }
    if (dbg) log("chunk code=" + code + " len=" + String.valueOf(res).length());
    if (code == 206) full.append(res);
    else if (code == 205) { Object sp = f(r, "resultSpan"); full.setLength(0); full.append(sp != null ? sp.toString() : res.toString()); }
    else { full.setLength(0); full.append(res); finish(id, null, code); return; }
    dirty = true;
    long now = SystemClock.uptimeMillis();
    if (now - lastSent >= THROTTLE_MS) flush(id);
    else h.postDelayed(new Runnable() { public void run() { if (id.equals(curId) && dirty) flush(id); } }, THROTTLE_MS);
  }

  static void flush(String id) { dirty = false; lastSent = SystemClock.uptimeMillis(); reply(replyPkg, id, full.toString(), false, null, 206); }

  static void onFail(String id, int code, Object e) {
    if (!id.equals(curId)) return;
    String msg = e instanceof Throwable && ((Throwable) e).getMessage() != null ? ((Throwable) e).getMessage() : "欧路请求失败";
    finish(id, msg + " (" + code + ")", code);
  }

  static void finish(String id, String err, int code) {
    String p = replyPkg, txt = full == null ? "" : full.toString();
    curId = null;
    log("done id=" + id + " len=" + txt.length() + (err != null ? " err=" + err : "") + (dbg ? " text=" + txt.replace("\n", "⏎") : ""));
    reply(p, id, txt, true, err, code);
  }

  static void reply(String pkg, String id, String text, boolean done, String err, int code) {
    try {
      Intent o = new Intent(A_REPLY).setPackage(pkg).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
          .putExtra("id", id).putExtra("text", text).putExtra("done", done).putExtra("code", code).putExtra("src", "eudic");
      if (err != null) o.putExtra("error", err);
      ctx.sendBroadcast(o);
    } catch (Throwable t) { log("reply: " + t); }
  }
}
