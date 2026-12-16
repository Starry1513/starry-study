package com.starry.caption;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** 一页设置：听什么（全部 / 某个 App）、语言、字号；开始 / 停止；模型下载。 */
public class MainActivity extends Activity {
    private static MainActivity inst;
    private TextView st;
    private SharedPreferences sp;
    private final List<String[]> apps = new ArrayList<>();   // {名字, 包名, uid}
    private static final String[][] LANGS = {{"auto", "自动识别"}, {"zh", "中文"}, {"en", "英语"}, {"ja", "日语"}, {"ko", "韩语"}, {"yue", "粤语"}};
    private static final int[] FONTS = {16, 20, 24, 30};
    private static final String[] FONT_NAMES = {"小", "中", "大", "特大"};

    static void ping() { final MainActivity a = inst; if (a != null) a.runOnUiThread(new Runnable() { public void run() { a.refresh(); } }); }

    private int theme() { return sp.getInt("theme", 0); }
    private int acc() { return StarField.accent(theme()); }
    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        int p = (int) dp(16);
        c.setPadding(p, (int) dp(12), p, (int) dp(14));
        c.setBackground(StarField.glass(this, acc()));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = (int) dp(12);
        parent.addView(c, lp);
        return c;
    }
    private Button btn(String text, boolean primary) {
        Button b = new Button(this);
        b.setText(text); b.setAllCaps(false); b.setTextColor(Color.WHITE); b.setTextSize(15);
        b.setBackground(StarField.button(this, acc(), primary));
        return b;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        inst = this;
        sp = getSharedPreferences("cap", MODE_PRIVATE);
        getWindow().setStatusBarColor(StarField.base(theme()));
        getWindow().setNavigationBarColor(StarField.base(theme()));
        int p = (int) dp(20);
        FrameLayout root = new FrameLayout(this);
        root.addView(new StarField(this, theme()), new FrameLayout.LayoutParams(-1, -1));
        ScrollView sv = new ScrollView(this);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(p, (int) dp(28), p, p);
        sv.addView(l);
        root.addView(sv, new FrameLayout.LayoutParams(-1, -1));

        TextView title = new TextView(this);
        title.setText("✦  群星字幕");
        title.setTextSize(28);
        title.setLetterSpacing(0.08f);
        title.setTextColor(acc());
        title.setShadowLayer(22, 0, 0, acc());
        l.addView(title);
        TextView sub = new TextView(this);
        sub.setText("听手机里正在播放的声音，实时出字幕 · 本地识别不联网 · 中/英/日/韩/粤");
        sub.setTextColor(0xFFA4ADC2);
        sub.setPadding(0, (int) dp(4), 0, 0);
        l.addView(sub);

        LinearLayout c1 = card(l);
        label(c1, "听什么");
        final Spinner src = new Spinner(this);
        loadApps();
        List<String> names = new ArrayList<>();
        names.add("全部声音");
        for (String[] a : apps) names.add(a[0]);
        src.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
        String curPkg = sp.getString("pkg", "");
        for (int i = 0; i < apps.size(); i++) if (apps.get(i)[1].equals(curPkg)) src.setSelection(i + 1);
        c1.addView(src);
        TextView hint = new TextView(this);
        hint.setText("有的 App 不允许被录音（部分音乐 / 会员视频 App），那样只能选「全部声音」或录不到。");
        hint.setTextSize(12);
        hint.setTextColor(0xFF6F7A93);
        c1.addView(hint);

        label(c1, "语言");
        final Spinner lang = new Spinner(this);
        List<String> ln = new ArrayList<>(); for (String[] x : LANGS) ln.add(x[1]);
        lang.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, ln));
        for (int i = 0; i < LANGS.length; i++) if (LANGS[i][0].equals(sp.getString("lang", "auto"))) lang.setSelection(i);
        c1.addView(lang);

        label(c1, "字号");
        final Spinner font = new Spinner(this);
        font.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, FONT_NAMES));
        for (int i = 0; i < FONTS.length; i++) if (FONTS[i] == sp.getInt("font", 20)) font.setSelection(i);
        c1.addView(font);

        LinearLayout c2 = card(l);
        label(c2, "主题色");
        LinearLayout sw = new LinearLayout(this);
        sw.setPadding(0, (int) dp(6), 0, (int) dp(4));
        for (int i = 0; i < StarField.THEMES.length; i++) {
            final int idx = i;
            View dot = new View(this);
            android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                    new int[]{Color.parseColor(StarField.THEMES[i][4]), Color.parseColor(StarField.THEMES[i][2]), Color.parseColor(StarField.THEMES[i][3])});
            g.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            if (i == theme()) g.setStroke((int) dp(3), Color.WHITE);
            dot.setBackground(g);
            dot.setContentDescription(StarField.THEMES[i][0]);
            dot.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { sp.edit().putInt("theme", idx).apply(); recreate(); } });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams((int) dp(38), (int) dp(38));
            lp.rightMargin = (int) dp(12);
            sw.addView(dot, lp);
        }
        c2.addView(sw);
        TextView tn = new TextView(this); tn.setText(StarField.THEMES[theme()][0]); tn.setTextColor(0xFFA4ADC2); tn.setTextSize(12); c2.addView(tn);

        label(c2, "群星电脑地址（下载模型用，一般不用改）");
        final EditText hub = new EditText(this);
        hub.setText(sp.getString("hub", "100.79.92.113:8787,192.168.0.229:8787"));
        hub.setSingleLine(true);
        hub.setTextColor(Color.WHITE);
        hub.setTextSize(13);
        c2.addView(hub);

        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, (int) dp(16), 0, 0);
        Button start = btn("▶  开始字幕", true);
        start.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            int s = src.getSelectedItemPosition();
            SharedPreferences.Editor e = sp.edit();
            if (s == 0) e.putString("pkg", "").putString("app", "").putInt("uid", -1);
            else { String[] a = apps.get(s - 1); e.putString("pkg", a[1]).putString("app", a[0]).putInt("uid", Integer.parseInt(a[2])); }
            e.putString("lang", LANGS[lang.getSelectedItemPosition()][0]).putInt("font", FONTS[font.getSelectedItemPosition()])
             .putString("hub", hub.getText().toString().trim()).apply();
            begin();
        }});
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, (int) dp(50), 2);
        blp.rightMargin = (int) dp(10);
        row.addView(start, blp);
        Button stop = btn("■  停止", false);
        stop.setOnClickListener(new View.OnClickListener() { public void onClick(View v) {
            startService(new Intent(MainActivity.this, CaptionService.class).setAction(CaptionService.ACT_STOP));
        }});
        row.addView(stop, new LinearLayout.LayoutParams(0, (int) dp(50), 1));
        l.addView(row);

        LinearLayout c3 = card(l);
        st = new TextView(this);
        st.setTextColor(0xFFEEF1F8);
        st.setLineSpacing(0, 1.3f);
        c3.addView(st);
        setContentView(root);
        if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 3);
        refresh();
    }

    private void label(LinearLayout l, String s) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setPadding(0, (int) (14 * getResources().getDisplayMetrics().density), 0, 0);
        t.setTextColor(0xFFA4ADC2);
        t.setTextSize(12);
        t.setLetterSpacing(0.12f);
        l.addView(t);
    }

    private void loadApps() {
        PackageManager pm = getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<String> seen = new ArrayList<>();
        for (ResolveInfo r : pm.queryIntentActivities(i, 0)) {
            ApplicationInfo ai = r.activityInfo.applicationInfo;
            if (seen.contains(ai.packageName) || ai.packageName.equals(getPackageName())) continue;
            seen.add(ai.packageName);
            apps.add(new String[]{String.valueOf(r.loadLabel(pm)), ai.packageName, String.valueOf(ai.uid)});
        }
        Collections.sort(apps, new Comparator<String[]>() { public int compare(String[] a, String[] b) { return a[0].compareToIgnoreCase(b[0]); } });
    }

    // 开始：麦克风权限 → 悬浮窗权限 → 模型 → 系统"开始录制"授权 → 服务
    private void begin() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1); return;
        }
        if (!Settings.canDrawOverlays(this)) {
            CaptionService.say("先允许「显示在其他应用上层」，再回来点开始");
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))); return;
        }
        if (Models.find(this) == null) {
            final String hubs = sp.getString("hub", "");
            CaptionService.say("第一次使用，下载识别模型（约 240MB）…");
            new Thread(new Runnable() { public void run() {
                try {
                    Models.download(MainActivity.this, hubs, new Models.Progress() { public void on(String m) { CaptionService.say(m); } });
                    CaptionService.say("模型就绪");
                    runOnUiThread(new Runnable() { public void run() { begin(); } });
                } catch (Exception e) { CaptionService.say("下载失败：" + e.getMessage()); }
            }}).start();
            return;
        }
        MediaProjectionManager m = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(m.createScreenCaptureIntent(), 2);
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (code == 1 && r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) begin();
        else if (code == 1) CaptionService.say("需要「录音」权限才能听到声音");
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        if (req != 2) return;
        if (res != RESULT_OK) { CaptionService.say("取消了"); return; }
        Intent i = new Intent(this, CaptionService.class).putExtra("code", res).putExtra("data", data);
        startForegroundService(i);
        moveTaskToBack(true);   // 回到你刚才在看的东西
    }

    @Override protected void onResume() { super.onResume(); inst = this; refresh(); }
    @Override protected void onDestroy() { if (inst == this) inst = null; super.onDestroy(); }

    void refresh() {
        if (st == null) return;
        File m = Models.find(this);
        st.setText((CaptionService.running ? "●  运行中\n" : "○  没在运行\n") + (CaptionService.status.isEmpty() ? "" : CaptionService.status + "\n")
                + (m == null ? "模型：还没有（点开始会自动下载）" : "模型：已就绪"));
    }
}
