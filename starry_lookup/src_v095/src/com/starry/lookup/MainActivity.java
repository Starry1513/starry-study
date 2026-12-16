package com.starry.lookup;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.text.InputType;
import android.content.SharedPreferences;
import android.widget.Toast;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** 群星取词：状态、无障碍开关、取词开关、主题色（宇宙风，和群星同一套主题） */
public class MainActivity extends Activity {
  TextView st;
  int theme() { return getSharedPreferences("look", MODE_PRIVATE).getInt("theme", 0); }
  int dp(float v) { return (int) (v * getResources().getDisplayMetrics().density); }

  LinearLayout card(LinearLayout parent) {
    LinearLayout c = new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL);
    c.setPadding(dp(18), dp(14), dp(18), dp(16)); c.setBackground(StarField.glass(this, StarField.accent(theme())));
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(14); parent.addView(c, lp); return c;
  }
  Button btn(String t, boolean pri) {
    Button b = new Button(this); b.setText(t); b.setAllCaps(false); b.setTextColor(Color.WHITE); b.setTextSize(15);
    b.setBackground(StarField.button(this, StarField.accent(theme()), pri)); return b;
  }
  TextView label(LinearLayout l, String s) {
    TextView t = new TextView(this); t.setText(s); t.setTextColor(0xFFA4ADC2); t.setTextSize(12); t.setLetterSpacing(0.12f); l.addView(t); return t;
  }

  @Override protected void onCreate(Bundle b) {
    super.onCreate(b);
    int acc = StarField.accent(theme());
    getWindow().setStatusBarColor(StarField.base(theme())); getWindow().setNavigationBarColor(StarField.base(theme()));
    FrameLayout root = new FrameLayout(this);
    root.addView(new StarField(this, theme()), new FrameLayout.LayoutParams(-1, -1));
    ScrollView sv = new ScrollView(this);
    LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); l.setPadding(dp(20), dp(30), dp(20), dp(20));
    sv.addView(l); root.addView(sv, new FrameLayout.LayoutParams(-1, -1));

    TextView t = new TextView(this); t.setText("✦  群星学习"); t.setTextSize(28); t.setLetterSpacing(0.08f);
    t.setTextColor(acc); t.setShadowLayer(22, 0, 0, acc); l.addView(t);
    TextView sub = new TextView(this); sub.setText("刷视频练英语思维：查词 · 扒字幕讲语感 · 实时字幕 · 收进笔记本"); sub.setTextColor(0xFFA4ADC2); sub.setPadding(0, dp(4), 0, 0); l.addView(sub);

    // ───── 扒字幕 ─────
    final SharedPreferences spl = getSharedPreferences("look", MODE_PRIVATE);
    LinearLayout g1 = card(l);
    label(g1, "扒字幕 · 语感分析（小红书 / B 站 / YouTube / Instagram / TikTok）");
    final TextView gst = new TextView(this); gst.setTextSize(14); gst.setTextColor(0xFFEEF1F8); gst.setLineSpacing(0, 1.35f); gst.setPadding(0, dp(6), 0, dp(10)); g1.addView(gst);
    final Runnable gref = new Runnable() { public void run() {
      gst.setText((spl.getBoolean("grab_on", true) ? "●  在这些 App 里，侧边会出现粉色「扒」" : "○  「扒」按钮关着")
          + "\n刷到好视频点「扒」：自动拿链接 → 电脑扒整段字幕 → DeepSeek 讲语气、韵味、对谁说、怎么化为己用 → 你看过再「放进笔记本」");
    } };
    gref.run();
    LinearLayout gr = new LinearLayout(this);
    Button gTg = btn("开 / 关「扒」", true);
    gTg.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { spl.edit().putBoolean("grab_on", !spl.getBoolean("grab_on", true)).apply(); gref.run();
      LookupService s = LookupService.I; if (s != null && s.grab != null && !spl.getBoolean("grab_on", true)) s.grab.hidePill(); } });
    LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(0, dp(48), 1); glp.rightMargin = dp(10); gr.addView(gTg, glp);
    Button gNb = btn("打开笔记本", false);
    gNb.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(LookupService.HUBS[0] + "/notebook?k=" + getSharedPreferences("s", 0).getString("token", "xIAAHxjR85iVR2w2")))); } });
    gr.addView(gNb, new LinearLayout.LayoutParams(0, dp(48), 1));
    g1.addView(gr);

    // ───── 实时字幕 + 收进 ─────
    LinearLayout g2 = card(l);
    label(g2, "实时字幕 · 收进笔记本");
    TextView g2t = new TextView(this); g2t.setTextSize(14); g2t.setTextColor(0xFFC9CFDD); g2t.setLineSpacing(0, 1.35f); g2t.setPadding(0, dp(6), 0, dp(10));
    g2t.setText("· 实时字幕：没有字幕的视频，听声音实时出英文字幕（本机识别）\n· 收进：任何 App 里「分享 → 收进群星」或长按选中文字 → 「收进群星」，写句想法存进笔记本");
    g2.addView(g2t);
    LinearLayout g2r = new LinearLayout(this);
    Button cap = btn("打开实时字幕", true);
    cap.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      Intent i = getPackageManager().getLaunchIntentForPackage("com.starry.caption");
      if (i != null) startActivity(i); else Toast.makeText(MainActivity.this, "这台设备还没装字幕引擎", Toast.LENGTH_SHORT).show(); } });
    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(48), 1); clp.rightMargin = dp(10); g2r.addView(cap, clp);
    Button keys = btn("API 设置", false);
    keys.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(LookupService.HUBS[0] + "/keys?k=" + getSharedPreferences("s", 0).getString("token", "xIAAHxjR85iVR2w2")))); } });
    g2r.addView(keys, new LinearLayout.LayoutParams(0, dp(48), 1));
    g2.addView(g2r);

    LinearLayout c1 = card(l);
    label(c1, "查词");
    st = new TextView(this); st.setTextSize(15); st.setTextColor(0xFFEEF1F8); st.setLineSpacing(0, 1.35f); st.setPadding(0, dp(6), 0, dp(12)); c1.addView(st);
    LinearLayout row = new LinearLayout(this);
    Button tg = btn("开 / 关取词", true);
    tg.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { LookupService s = LookupService.I; if (s != null) s.setOn(!s.on); refresh(); } });
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1); lp.rightMargin = dp(10); row.addView(tg, lp);
    Button go = btn("无障碍开关", false);
    go.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      try { startActivity(new Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").putExtra("android.intent.extra.COMPONENT_NAME", getPackageName() + "/.LookupService")); }
      catch (Exception e) { startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
    } });
    row.addView(go, new LinearLayout.LayoutParams(0, dp(48), 1));
    c1.addView(row);
    Button ocr = btn("读不到文字时用 OCR：开 / 关", false);
    ocr.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      SharedPreferences sp0 = getSharedPreferences("look", MODE_PRIVATE);
      sp0.edit().putBoolean("ocr_on", !sp0.getBoolean("ocr_on", true)).apply(); refresh(); } });
    LinearLayout.LayoutParams ol = new LinearLayout.LayoutParams(-1, dp(46)); ol.topMargin = dp(10); c1.addView(ocr, ol);

    LinearLayout c2 = card(l);
    label(c2, "主题色（取词弹窗、右侧「词」圆点、下划线都跟着变）");
    LinearLayout sw = new LinearLayout(this); sw.setPadding(0, dp(10), 0, dp(4));
    for (int i = 0; i < StarField.THEMES.length; i++) {
      final int idx = i;
      View dot = new View(this);
      GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{Color.parseColor(StarField.THEMES[i][4]), Color.parseColor(StarField.THEMES[i][2]), Color.parseColor(StarField.THEMES[i][3])});
      g.setShape(GradientDrawable.OVAL); if (i == theme()) g.setStroke(dp(3), Color.WHITE);
      dot.setBackground(g); dot.setContentDescription(StarField.THEMES[i][0]);
      dot.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
        getSharedPreferences("look", MODE_PRIVATE).edit().putInt("theme", idx).apply();
        LookupService s = LookupService.I; if (s != null) s.paintDot();   // 圆点马上换色
        recreate(); } });
      LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(dp(38), dp(38)); dl.rightMargin = dp(12); sw.addView(dot, dl);
    }
    c2.addView(sw);
    TextView tn = new TextView(this); tn.setText(StarField.THEMES[theme()][0]); tn.setTextColor(0xFFA4ADC2); tn.setTextSize(12); c2.addView(tn);

    LinearLayout c4 = card(l);
    label(c4, "AI 语境意（点词时请求一次，不预加载）");
    final SharedPreferences sp = getSharedPreferences("look", MODE_PRIVATE);
    final TextView aiSt = new TextView(this); aiSt.setTextColor(0xFFC9CFDD); aiSt.setLineSpacing(0, 1.35f); aiSt.setPadding(0, dp(6), 0, dp(10)); c4.addView(aiSt);
    final Runnable aiRefresh = new Runnable() { public void run() {
      LookupService s = LookupService.I;
      aiSt.setText((sp.getBoolean("ai_on", true) ? "●  弹窗里显示 AI 语境意" : "○  弹窗里不显示 AI")
          + "\n" + (sp.getBoolean("ai_eudic", true) ? "先用欧路 AI（LSPosed 模块），" + sp.getInt("ai_wait", 6) + " 秒没反应或出错转 DeepSeek" : "直接用 DeepSeek")
          + "\nDeepSeek key：" + (sp.getString("ds_key", "").trim().isEmpty() ? "没填（欧路不行时就没有备用）" : "已填") + " · 模型 " + sp.getString("ds_model", "deepseek-chat")
          + "\n本地缓存：" + (s != null && s.ai != null ? s.ai.cacheSize() + " 条" : "服务没开"));
    } };
    aiRefresh.run();
    LinearLayout r1 = new LinearLayout(this);
    Button bOn = btn("开 / 关 AI", true);
    bOn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { sp.edit().putBoolean("ai_on", !sp.getBoolean("ai_on", true)).apply(); aiRefresh.run(); } });
    LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0, dp(46), 1); l1.rightMargin = dp(10); r1.addView(bOn, l1);
    Button bEu = btn("欧路 / DeepSeek", false);
    bEu.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { sp.edit().putBoolean("ai_eudic", !sp.getBoolean("ai_eudic", true)).apply(); aiRefresh.run(); } });
    r1.addView(bEu, new LinearLayout.LayoutParams(0, dp(46), 1));
    c4.addView(r1);
    LinearLayout r2 = new LinearLayout(this); r2.setPadding(0, dp(10), 0, 0);
    Button bPing = btn("测试欧路模块", false);
    bPing.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      LookupService s = LookupService.I; if (s == null || s.ai == null) { Toast.makeText(MainActivity.this, "先打开无障碍服务", Toast.LENGTH_SHORT).show(); return; }
      s.ai.ping(); } });
    LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0, dp(46), 1); l2.rightMargin = dp(10); r2.addView(bPing, l2);
    Button bClr = btn("清空缓存", false);
    bClr.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { LookupService s = LookupService.I; if (s != null && s.ai != null) s.ai.clearCache(); aiRefresh.run(); } });
    r2.addView(bClr, new LinearLayout.LayoutParams(0, dp(46), 1));
    c4.addView(r2);
    label(c4, "DeepSeek API key（在群星「API 设置」填一次会自动推过来；这里也能手填）").setPadding(0, dp(14), 0, dp(4));
    final EditText ek = new EditText(this); ek.setSingleLine(true); ek.setTextColor(0xFFEEF1F8); ek.setHintTextColor(0xFF6B7488); ek.setHint("sk-...");
    ek.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD); ek.setText(sp.getString("ds_key", "")); c4.addView(ek);
    label(c4, "等欧路几秒（默认 6）").setPadding(0, dp(10), 0, dp(4));
    final EditText ew = new EditText(this); ew.setSingleLine(true); ew.setTextColor(0xFFEEF1F8); ew.setInputType(InputType.TYPE_CLASS_NUMBER); ew.setText(String.valueOf(sp.getInt("ai_wait", 6))); c4.addView(ew);
    LinearLayout r3 = new LinearLayout(this); r3.setPadding(0, dp(10), 0, 0);
    Button bModel = btn("模型：chat / reasoner", false);
    bModel.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      sp.edit().putString("ds_model", "deepseek-chat".equals(sp.getString("ds_model", "deepseek-chat")) ? "deepseek-reasoner" : "deepseek-chat").apply(); aiRefresh.run(); } });
    LinearLayout.LayoutParams l3 = new LinearLayout.LayoutParams(0, dp(46), 1); l3.rightMargin = dp(10); r3.addView(bModel, l3);
    Button bSave = btn("保存", true);
    bSave.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
      int sec = 6; try { sec = Math.max(2, Math.min(30, Integer.parseInt(ew.getText().toString().trim()))); } catch (Exception ignored) {}
      sp.edit().putString("ds_key", ek.getText().toString().trim()).putInt("ai_wait", sec).apply();
      Toast.makeText(MainActivity.this, "已保存", Toast.LENGTH_SHORT).show(); aiRefresh.run(); } });
    r3.addView(bSave, new LinearLayout.LayoutParams(0, dp(46), 1));
    c4.addView(r3);

    LinearLayout c3 = card(l);
    label(c3, "小提示");
    TextView tip = new TextView(this); tip.setTextColor(0xFFC9CFDD); tip.setLineSpacing(0, 1.35f); tip.setPadding(0, dp(6), 0, 0);
    tip.setText("· 屏幕右侧的「词」小圆点：点一下开关取词，按住可以拖动，长按切换下划线\n· 下拉快捷设置里也有「取词」开关\n· 弹窗里「＋ 记下」会存进群星的生词本");
    c3.addView(tip);
    setContentView(root);
  }
  @Override protected void onResume() { super.onResume(); refresh(); }
  void refresh() {
    LookupService s = LookupService.I;
    st.setText(s == null ? "○  无障碍服务还没打开\n点「无障碍开关」，把「群星学习」打开（查词和「扒」都要它）。"
        : (s.on ? "●  取词开着" : "○  取词关着") + "\n服务正在运行"
          + "\nOCR（Notion、PDF、图片等读不到文字的 App）：" + (getSharedPreferences("look", MODE_PRIVATE).getBoolean("ocr_on", true) ? "开" : "关")
          + (s.lastMode.isEmpty() ? "" : "\n上次扫描：" + s.lastCount + " 个词 · " + s.lastMode));
  }
}
