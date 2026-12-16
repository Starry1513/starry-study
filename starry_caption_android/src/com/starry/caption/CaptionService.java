package com.starry.caption;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.WindowManager;

import java.io.File;

/** 抓手机里正在播放的声音（全部，或只抓某个 App）→ 本地识别 → 悬浮字幕。 */
public class CaptionService extends Service {
    static volatile String status = "";
    static volatile boolean running = false;
    static final String ACT_STOP = "com.starry.caption.STOP";

    private MediaProjection mp;
    private AudioRecord rec;
    private Thread worker;
    private volatile boolean go;
    private OverlayView ov;
    private WindowManager wm;
    private final Handler ui = new Handler(Looper.getMainLooper());

    static void say(String s) { status = s; MainActivity.ping(); }

    @Override public int onStartCommand(Intent in, int flags, int id) {
        if (in != null && ACT_STOP.equals(in.getAction())) { stopSelf(); return START_NOT_STICKY; }
        if (running) return START_NOT_STICKY;
        // Android 14：必须先以 mediaProjection 类型进前台，才能拿到录屏/录音授权
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("cap", "群星字幕", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, CaptionService.class).setAction(ACT_STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "cap").setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("群星字幕运行中").setContentText("点「停止」关闭字幕").setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "停止", stop).build()).build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(7, n);

        int code = in == null ? 0 : in.getIntExtra("code", 0);
        Intent data = in == null ? null : (Intent) in.getParcelableExtra("data");
        if (code != Activity.RESULT_OK || data == null) { say("没有拿到录音授权"); stopSelf(); return START_NOT_STICKY; }
        mp = ((MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE)).getMediaProjection(code, data);
        if (mp == null) { say("拿不到录音授权"); stopSelf(); return START_NOT_STICKY; }
        mp.registerCallback(new MediaProjection.Callback() { @Override public void onStop() { ui.post(new Runnable() { public void run() { stopSelf(); } }); } }, ui);

        SharedPreferences sp = getSharedPreferences("cap", MODE_PRIVATE);
        showOverlay(sp.getInt("font", 22));
        running = true;
        go = true;
        final String lang = sp.getString("lang", "auto"), app = sp.getString("app", "");
        final int uid = sp.getInt("uid", -1);
        worker = new Thread(new Runnable() { public void run() { loop(lang, app, uid); } }, "caption");
        worker.start();
        return START_NOT_STICKY;
    }

    private void showOverlay(int sp) {
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        float px = sp * getResources().getDisplayMetrics().scaledDensity;
        ov = new OverlayView(this, px);
        final android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        final SharedPreferences prefs = getSharedPreferences("cap", MODE_PRIVATE);
        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                (int) (dm.widthPixels * 0.86f), ov.wantedHeight(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        // 位置：上次拖到哪就在哪（没拖过：屏幕下方居中）
        lp.x = prefs.getInt("ovx", (int) (dm.widthPixels * 0.07f));
        lp.y = prefs.getInt("ovy", dm.heightPixels - ov.wantedHeight() - (int) (70 * dm.density));
        if (Build.VERSION.SDK_INT >= 31) lp.alpha = 0.8f;   // 穿透触摸需要的透明度上限
        ov.setHost(new OverlayView.Host() {
            public void onDrag(float dx, float dy) {
                android.util.DisplayMetrics m = getResources().getDisplayMetrics();
                lp.x = Math.max(-lp.width / 2, Math.min(m.widthPixels - lp.width / 2, lp.x + (int) dx));
                lp.y = Math.max(0, Math.min(m.heightPixels - lp.height / 2, lp.y + (int) dy));
                try { wm.updateViewLayout(ov, lp); } catch (Exception ignored) {}
            }
            public void onDragEnd() { prefs.edit().putInt("ovx", lp.x).putInt("ovy", lp.y).apply(); }
            public void onActive(boolean showing) {   // 有字幕时能用手指拖；没字幕时不接触摸，不挡下面的 App
                if (showing) lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                else lp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                try { wm.updateViewLayout(ov, lp); } catch (Exception ignored) {}
            }
        });
        try { wm.addView(ov, lp); } catch (Exception e) { say("悬浮窗权限没开：" + e.getMessage()); ov = null; }
    }

    private void loop(String lang, String app, int uid) {
        Asr asr = null;
        try {
            File models = Models.find(this);
            if (models == null) { say("模型还没准备好"); return; }
            say("加载模型…");
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            ((android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(mi);
            boolean allowAuto = mi.totalMem > 7L * 1024 * 1024 * 1024;   // 「自动」要同时装两个模型（约 1.3GB），内存大的机器才开
            asr = new Asr(models, lang, 4, allowAuto, new Asr.Listener() {
                public void onPartial(final String s, final String t) { ui.post(new Runnable() { public void run() { if (ov != null) ov.partial(s, t); } }); }
                public void onFinal(final String t) { ui.post(new Runnable() { public void run() { if (ov != null) ov.fin(t); } }); }
            });
            AudioPlaybackCaptureConfiguration.Builder b = new AudioPlaybackCaptureConfiguration.Builder(mp);
            if (uid >= 0) b.addMatchingUid(uid);                      // 只听这个 App
            else { b.addMatchingUsage(AudioAttributes.USAGE_MEDIA); b.addMatchingUsage(AudioAttributes.USAGE_GAME); b.addMatchingUsage(AudioAttributes.USAGE_UNKNOWN); }
            AudioFormat fmt = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(Asr.SR).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build();
            int min = AudioRecord.getMinBufferSize(Asr.SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT);
            rec = new AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(Math.max(min, Asr.SR * 4))
                    .setAudioPlaybackCaptureConfig(b.build()).build();
            rec.startRecording();
            say(uid >= 0 ? "在听：" + app : "在听：全部声音");
            float[] buf = new float[Asr.SR / 10];
            while (go) {
                int n = rec.read(buf, 0, buf.length, AudioRecord.READ_BLOCKING);
                if (n <= 0) continue;
                float[] c = new float[n]; System.arraycopy(buf, 0, c, 0, n);
                asr.feed(c);
            }
        } catch (SecurityException e) {
            say("没有录音权限");
        } catch (Throwable e) {
            say("出错：" + e);
        } finally {
            if (rec != null) try { rec.stop(); rec.release(); } catch (Throwable ignored) {}
            if (asr != null) asr.release();
            ui.post(new Runnable() { public void run() { stopSelf(); } });
        }
    }

    @Override public void onDestroy() {
        go = false; running = false;
        if (ov != null && wm != null) try { wm.removeView(ov); } catch (Throwable ignored) {}
        if (mp != null) try { mp.stop(); } catch (Throwable ignored) {}
        if (!status.startsWith("出错") && !status.startsWith("没有") && !status.startsWith("模型")) say("已停止");
        else MainActivity.ping();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
