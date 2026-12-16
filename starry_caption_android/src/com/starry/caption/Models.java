package com.starry.caption;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 模型文件（约 240MB）。找的顺序：
 *  1. 群星电脑 adb 推过来的：/sdcard/Android/data/com.starry.caption/files/models
 *  2. 已经下载过的：App 私有目录
 * 都没有就下载：先从群星电脑（局域网/Tailscale 都行），再从 HuggingFace。
 */
public class Models {
    static final String SV_DIR = "sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2024-07-17";
    static final String[] FILES = { SV_DIR + "/model.int8.onnx", SV_DIR + "/tokens.txt", "silero_vad.onnx" };
    static final String HF = "https://huggingface.co/csukuangfj/" + SV_DIR.replace("-int8", "") + "/resolve/main/";
    static final String VAD_URL = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx";

    public interface Progress { void on(String msg); }

    static boolean ready(File dir) {
        if (dir == null) return false;
        for (String f : FILES) { File x = new File(dir, f); if (!x.isFile() || x.length() < 1000 && !f.endsWith(".txt")) return false; }
        return true;
    }

    static File find(Context c) {
        File ext = c.getExternalFilesDir("models");
        if (ready(ext)) return ext;
        File in = new File(c.getFilesDir(), "models");
        if (ready(in)) return in;
        return null;
    }

    /** 下载到 App 私有目录；hubs = "100.79.92.113:8787,192.168.0.229:8787" */
    static File download(Context c, String hubs, Progress p) throws Exception {
        File dir = new File(c.getFilesDir(), "models");
        new File(dir, SV_DIR).mkdirs();
        for (String f : FILES) {
            File dst = new File(dir, f);
            if (dst.isFile() && dst.length() > 0) continue;
            Exception last = null;
            boolean ok = false;
            for (String h : (hubs == null ? "" : hubs).split(",")) {
                h = h.trim(); if (h.isEmpty()) continue;
                try { fetch("http://" + h + "/caption-models/" + f, dst, f, p); ok = true; break; } catch (Exception e) { last = e; }
            }
            if (!ok) {
                String url = f.equals("silero_vad.onnx") ? VAD_URL : HF + f.substring(SV_DIR.length() + 1);
                try { fetch(url, dst, f, p); ok = true; } catch (Exception e) { last = e; }
            }
            if (!ok) throw new Exception("下载 " + f + " 失败：" + (last == null ? "" : last.getMessage()));
        }
        return dir;
    }

    private static void fetch(String url, File dst, String name, Progress p) throws Exception {
        File tmp = new File(dst.getPath() + ".part");
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
            h.setConnectTimeout(6000); h.setReadTimeout(30000); h.setInstanceFollowRedirects(false);
            int code = h.getResponseCode();
            if (code >= 300 && code < 400) { url = new URL(new URL(url), h.getHeaderField("Location")).toString(); h.disconnect(); continue; }
            if (code != 200) { h.disconnect(); throw new Exception("HTTP " + code); }
            long total = h.getContentLengthLong(), got = 0, lastShow = 0;
            try (InputStream in = h.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16]; int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n); got += n;
                    long now = System.currentTimeMillis();
                    if (now - lastShow > 500) { lastShow = now; p.on("下载 " + name.substring(name.lastIndexOf('/') + 1) + (total > 0 ? "  " + (got * 100 / total) + "%" : "  " + got / 1048576 + "MB")); }
                }
            }
            if (!tmp.renameTo(dst)) throw new Exception("保存失败");
            return;
        }
        throw new Exception("跳转太多次");
    }
}
