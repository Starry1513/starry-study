package com.starry.caption;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.View;

import java.util.Random;

/** 群星统一的宇宙背景：深色底 + 三团星云（跟主题色走）+ 闪烁的星星 + 偶尔一颗流星。和面板网页同一套主题。 */
public class StarField extends View {
    public static final String[][] THEMES = {   // 名字, 强调色, 星云1, 星云2, 星云3, 底色
        {"星云紫", "#c9a7ff", "#7c4dff", "#266eff", "#ff5caa", "#04040c"},
        {"极光", "#7ef0c0", "#00be96", "#1e5adc", "#78ffd2", "#02080b"},
        {"星辉金", "#ffd98a", "#c88232", "#503cbe", "#ffbe64", "#06050a"},
        {"绯红", "#ff8fa8", "#d22864", "#5a1eaa", "#ff785a", "#080309"},
        {"冰蓝", "#8fd3ff", "#288cff", "#143caa", "#8ce1ff", "#02050d"},
        {"深空", "#e8ecf5", "#505a82", "#28325a", "#96a0c8", "#020204"}};

    private final float[] sx = new float[160], sy = new float[160], sr = new float[160], sp = new float[160];
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int theme = 0;
    private long meteorAt = 0;
    private float mx, my;

    public StarField(Context c, int theme) {
        super(c);
        this.theme = Math.max(0, Math.min(THEMES.length - 1, theme));
        Random r = new Random(7);
        for (int i = 0; i < sx.length; i++) { sx[i] = r.nextFloat(); sy[i] = r.nextFloat(); sr[i] = (float) (Math.pow(r.nextFloat(), 2.2) * 2.2 + .5); sp[i] = r.nextFloat() * 6.28f; }
    }

    public void setTheme(int t) { theme = Math.max(0, Math.min(THEMES.length - 1, t)); invalidate(); }
    public static int accent(int t) { return Color.parseColor(THEMES[Math.max(0, Math.min(THEMES.length - 1, t))][1]); }
    public static int base(int t) { return Color.parseColor(THEMES[Math.max(0, Math.min(THEMES.length - 1, t))][5]); }

    /** 玻璃卡片的背景 */
    public static GradientDrawable glass(Context c, int accent) {
        float d = c.getResources().getDisplayMetrics().density;
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0x2A1C1E3C, 0x5A0A0B1C});
        g.setCornerRadius(18 * d);
        g.setStroke((int) Math.max(1, d), (accent & 0x00FFFFFF) | 0x33000000);
        return g;
    }
    /** 按钮背景（主按钮用强调色） */
    public static GradientDrawable button(Context c, int accent, boolean primary) {
        float d = c.getResources().getDisplayMetrics().density;
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(12 * d);
        g.setColor(primary ? ((accent & 0x00FFFFFF) | 0x40000000) : 0x14FFFFFF);
        g.setStroke((int) Math.max(1, d), primary ? ((accent & 0x00FFFFFF) | 0x99000000) : 0x22FFFFFF);
        return g;
    }

    private void blob(Canvas c, float x, float y, float r, String col, int alpha) {
        int base = Color.parseColor(col) & 0x00FFFFFF;
        p.setShader(new RadialGradient(x, y, r, new int[]{base | (alpha << 24), base | ((alpha / 3) << 24), base}, new float[]{0, .5f, 1}, Shader.TileMode.CLAMP));
        c.drawCircle(x, y, r, p);
        p.setShader(null);
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        String[] t = THEMES[theme];
        c.drawColor(Color.parseColor(t[5]));
        long now = SystemClock.uptimeMillis();
        float drift = (float) Math.sin(now / 30000.0) * 0.03f;
        blob(c, w * (.80f + drift), h * .16f, Math.max(w, h) * .55f, t[2], 0x55);
        blob(c, w * (.15f - drift), h * .85f, Math.max(w, h) * .50f, t[3], 0x4C);
        blob(c, w * .58f, h * (.55f + drift), Math.max(w, h) * .28f, t[4], 0x2C);
        for (int i = 0; i < sx.length; i++) {
            float a = .45f + .55f * (float) Math.sin(sp[i] + now / 1000.0 * (.5 + sr[i] * .4));
            p.setColor(Color.argb((int) (220 * a), 255, 255, 255));
            c.drawCircle(sx[i] * w, sy[i] * h, sr[i] * .7f, p);
            if (sr[i] > 1.9f) { p.setColor(Color.argb((int) (40 * a), 255, 255, 255)); c.drawCircle(sx[i] * w, sy[i] * h, sr[i] * 2.6f, p); }
        }
        // 流星：每 8~15 秒一颗
        if (now - meteorAt > 9000 + (sx[(int) (now % 160)] * 6000)) { meteorAt = now; mx = w * (.4f + sy[(int) (now % 160)] * .6f); my = h * .05f; }
        float life = (now - meteorAt) / 900f;
        if (life < 1) {
            float x = mx - life * w * .35f, y = my + life * h * .18f;
            p.setStrokeWidth(2.5f); p.setColor(Color.argb((int) (230 * (1 - life)), 255, 245, 225));
            c.drawLine(x, y, x + w * .08f, y - h * .04f, p);
        }
        postInvalidateDelayed(50);
    }
}
