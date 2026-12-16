package com.starry.caption;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * 悬浮字幕（和电脑版同样的显示方式）：
 *  左对齐、最多两行滚动；白字一个个打出来（积压多了加速）；还没打到/没定下来的字是灰色；
 *  深色底条；7 秒没新字自动隐藏。只在主线程调用。
 */
public class OverlayView extends View {
    /** 手指拖动字幕条：由 CaptionService 移动悬浮窗；没字幕时窗口改回"不接触摸"，不挡下面的 App */
    public interface Host { void onDrag(float dx, float dy); void onDragEnd(); void onActive(boolean showing); }
    private Host host;
    private float lx, ly;
    private boolean dragging = false, active = false;
    public void setHost(Host h) { host = h; }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: lx = e.getRawX(); ly = e.getRawY(); dragging = true; last = SystemClock.uptimeMillis(); return true;
            case MotionEvent.ACTION_MOVE:
                if (host != null) host.onDrag(e.getRawX() - lx, e.getRawY() - ly);
                lx = e.getRawX(); ly = e.getRawY(); last = SystemClock.uptimeMillis(); return true;
            case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                dragging = false; if (host != null) host.onDragEnd(); return true;
        }
        return true;
    }

    private final Paint white = new Paint(Paint.ANTI_ALIAS_FLAG), grey = new Paint(Paint.ANTI_ALIAS_FLAG), old = new Paint(Paint.ANTI_ALIAS_FLAG), bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<String> history = new ArrayList<>();
    private String target = "", shown = "", tail = "";
    private boolean done = false;
    private long last = 0;
    private final int lines = 2;
    private final float pad;
    private List<String[]> rows = new ArrayList<>();   // {白, 灰, 是否旧句}

    public OverlayView(Context c, float textPx) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        pad = 10 * d;
        for (Paint p : new Paint[]{white, grey, old}) { p.setTextSize(textPx); p.setTypeface(Typeface.DEFAULT_BOLD); }
        white.setColor(0xFFFFFFFF); grey.setColor(0xFF8F96AA); old.setColor(0xFFB9C0D0);
        bg.setColor(0xD90B0E1C);
        post(tick);
    }

    public int wantedHeight() { return (int) (lineH() * lines + pad); }
    private float lineH() { return white.getTextSize() * 1.55f; }

    public void partial(String stable, String t) {
        last = SystemClock.uptimeMillis();
        if (done) { shown = target; finish(); }
        if (stable.startsWith(target) || shown.isEmpty()) target = stable;
        else target = target + Asr.restAfter(stable, target);
        tail = t;
    }

    public void fin(String text) {
        last = SystemClock.uptimeMillis();
        // 只差标点 → 保留已显示的、补上后面；实字不同才整句换（准确率优先）
        if (!shown.isEmpty() && Asr.strip(text).startsWith(Asr.strip(shown))) target = shown + Asr.restAfter(text, shown);
        else target = text;
        tail = ""; done = true;
    }

    private void finish() {
        if (!shown.isEmpty()) { history.add(shown); while (history.size() > 3) history.remove(0); }
        target = shown = tail = ""; done = false;
    }

    private final Runnable tick = new Runnable() { public void run() { step(); postDelayed(this, 30); } };

    private void step() {
        if (!target.startsWith(shown)) shown = target;
        else if (shown.length() < target.length()) {
            int back = target.length() - shown.length();
            shown = target.substring(0, Math.min(target.length(), shown.length() + 1 + back / 12));
        }
        if (done && shown.equals(target)) finish();
        boolean idle = SystemClock.uptimeMillis() - last > 7000;
        List<String[]> r = new ArrayList<>();
        if (!idle) {
            if (!history.isEmpty()) for (String l : wrap(history.get(history.size() - 1))) r.add(new String[]{l.trim(), "", "1"});
            String cur = shown, g = target.substring(Math.min(shown.length(), target.length())) + tail;
            if (!cur.isEmpty() || !g.isEmpty()) {
                int pos = 0, n = cur.length();
                for (String l : wrap(cur + g)) {
                    int w = Math.max(0, Math.min(l.length(), n - pos));
                    r.add(new String[]{l.substring(0, w), l.substring(w), ""});
                    pos += l.length();
                }
            }
        } else history.clear();
        while (r.size() > lines) r.remove(0);
        if (!same(r, rows)) { rows = r; invalidate(); }
        boolean showing = !rows.isEmpty() || dragging;
        if (showing != active) { active = showing; if (host != null) host.onActive(showing); }
    }

    private static boolean same(List<String[]> a, List<String[]> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) for (int j = 0; j < 3; j++) if (!a.get(i)[j].equals(b.get(i)[j])) return false;
        return true;
    }

    /** 按像素折行，不丢字（各行拼起来 == 原文）；英文尽量在空格处断 */
    private List<String> wrap(String text) {
        float max = Math.max(100, getWidth() - 2 * pad - 8);
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (white.measureText(line.toString() + ch) <= max || line.length() == 0) { line.append(ch); continue; }
            int sp = line.lastIndexOf(" ");
            if (sp > line.length() / 2 && ch != ' ') { out.add(line.substring(0, sp + 1)); String rest = line.substring(sp + 1); line.setLength(0); line.append(rest).append(ch); }
            else { out.add(line.toString()); line.setLength(0); line.append(ch); }
        }
        if (line.length() > 0) out.add(line.toString());
        return out;
    }

    @Override protected void onDraw(Canvas c) {
        float lh = lineH(), base = white.getTextSize();
        float top = getHeight() - rows.size() * lh - pad / 2;   // 贴着底部往上排
        for (int i = 0; i < rows.size(); i++) {
            String[] r = rows.get(i);
            float y = top + i * lh;
            float w1 = white.measureText(r[0]), w2 = grey.measureText(r[1]);
            if (w1 + w2 <= 0) continue;
            c.drawRoundRect(new RectF(pad - 10, y, pad + w1 + w2 + 10, y + lh - 4), 10, 10, bg);
            float ty = y + (lh - 4) / 2 + base * 0.36f;
            c.drawText(r[0], pad, ty, r[2].isEmpty() ? white : old);
            if (!r[1].isEmpty()) c.drawText(r[1], pad + w1, ty, grey);
        }
    }
}
