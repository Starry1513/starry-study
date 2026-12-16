package com.starry.lookup;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

/** 任意 App「分享 → 收进群星」：带上分享文字（里面有链接和标题）、来源 App、我的想法，交给群星笔记本 */
public class ShareActivity extends Activity {
  String text = "", pkg = null;
  final Handler h = new Handler(Looper.getMainLooper());

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    Intent i = getIntent();
    if (Intent.ACTION_PROCESS_TEXT.equals(i.getAction())) { CharSequence cs = i.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT); text = cs == null ? "" : cs.toString(); }
    else {
      String t = i.getStringExtra(Intent.EXTRA_TEXT), s = i.getStringExtra(Intent.EXTRA_SUBJECT);
      text = (s != null && t != null && !t.contains(s) ? s + "\n" : "") + (t == null ? "" : t);
    }
    Uri ref = getReferrer();
    if (ref != null && "android-app".equals(ref.getScheme())) pkg = ref.getHost();
    if (getPackageName().equals(pkg)) pkg = null;

    float dp = getResources().getDisplayMetrics().density;
    LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
    int p = (int) (18 * dp); box.setPadding(p, p, p, (int) (10 * dp));
    GradientDrawable bg = new GradientDrawable(); bg.setColor(0xFF11142A); bg.setCornerRadius(18 * dp); box.setBackground(bg);

    LinearLayout top = new LinearLayout(this); top.setGravity(Gravity.CENTER_VERTICAL);
    ImageView iv = new ImageView(this); String label = "收进群星学习笔记本";
    try {
      PackageManager pm = getPackageManager(); ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
      iv.setImageDrawable(pm.getApplicationIcon(ai)); label = "来自「" + pm.getApplicationLabel(ai) + "」";
    } catch (Exception e) { iv.setImageResource(android.R.drawable.ic_menu_agenda); }
    top.addView(iv, new LinearLayout.LayoutParams((int) (34 * dp), (int) (34 * dp)));
    TextView tl = new TextView(this); tl.setText("  ✦ " + label); tl.setTextColor(0xFFFFD98A); tl.setTextSize(16); tl.setTypeface(Typeface.DEFAULT_BOLD);
    top.addView(tl);
    box.addView(top);

    TextView pv = new TextView(this); pv.setText(text.trim()); pv.setTextColor(0xFF8F97B8); pv.setTextSize(13); pv.setMaxLines(3);
    pv.setPadding(0, (int) (10 * dp), 0, (int) (8 * dp));
    box.addView(pv);

    final EditText note = new EditText(this); note.setHint("我的想法（可不写）：比如这个表达好在哪、我想在什么场景用");
    note.setTextColor(Color.WHITE); note.setHintTextColor(0xFF5D6488); note.setTextSize(15); note.setMinLines(3); note.setGravity(Gravity.TOP);
    GradientDrawable nb = new GradientDrawable(); nb.setColor(0xFF0F1226); nb.setCornerRadius(10 * dp); nb.setStroke((int) dp, 0xFF2A3050); note.setBackground(nb);
    note.setPadding((int) (10 * dp), (int) (8 * dp), (int) (10 * dp), (int) (8 * dp));
    box.addView(note, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

    TextView hint = new TextView(this); hint.setTextColor(0xFF8F97B8); hint.setTextSize(12);
    hint.setText("群星会自己取标题、博主和整段字幕（B 站、小红书视频）。" + (NbHub.pending(this) > 0 ? "\n还有 " + NbHub.pending(this) + " 条没传上去，这次一起补传。" : ""));
    hint.setPadding(0, (int) (6 * dp), 0, 0);
    box.addView(hint);

    LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.END); row.setPadding(0, (int) (8 * dp), 0, 0);
    Button cancel = new Button(this, null, android.R.attr.borderlessButtonStyle); cancel.setText("取消"); cancel.setTextColor(0xFF8F97B8);
    final Button ok = new Button(this, null, android.R.attr.borderlessButtonStyle); ok.setText("收进群星"); ok.setTextColor(0xFFFFD98A);
    row.addView(cancel); row.addView(ok); box.addView(row);
    setContentView(box, new ViewGroup.LayoutParams((int) (Math.min(getResources().getDisplayMetrics().widthPixels * 0.92, 520 * dp)), ViewGroup.LayoutParams.WRAP_CONTENT));

    cancel.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { finish(); } });
    ok.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      ok.setEnabled(false); ok.setText("发送中…");
      final JSONObject o = new JSONObject();
      try {
        o.put("id", Long.toString(System.currentTimeMillis(), 36) + NbHub.device().hashCode() % 1000);
        o.put("text", text); o.put("note", note.getText().toString()); o.put("device", NbHub.device());
        o.put("source", "share"); o.put("at", System.currentTimeMillis()); if (pkg != null) o.put("pkg", pkg);
      } catch (Exception ignored) {}
      new Thread(new Runnable() { public void run() {
        final boolean sent = NbHub.send(ShareActivity.this, o);
        if (sent) { NbHub.flush(ShareActivity.this); NbHub.icon(ShareActivity.this, pkg); }
        h.post(new Runnable() { public void run() {
          Toast.makeText(ShareActivity.this, sent ? "已收进群星笔记本 ✦" : "群星没连上：先存在本机，连上后自动补传", Toast.LENGTH_LONG).show();
          finish();
        } });
      } }).start();
    } });
  }
}
