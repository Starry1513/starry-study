package com.starry.caption;

import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizerResult;
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig;
import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 识别 + 断句 + 稳定输出（和电脑版 caption.py 同一套逻辑）：
 *  · 英文（lang=en 且有 Parakeet 模型）用 Parakeet TDT 0.6B，其余用 SenseVoice
 *  · silero VAD 断句（停顿 0.3 秒算一句说完）
 *  · 说话过程中只反复识别"还没定下来的那一小段"，不是整句重来 → 不会越说越慢
 *  · 连续两次结果里一样的词 → 定稿（白字），之后永远不改；其余是灰字
 *  · 定稿位置用词的时间戳记住，识别窗口往前滑，只留 1 秒上下文
 *  · 一句说完只把剩下的灰字定稿，不再整句重新识别替换
 */
public class Asr {
    public interface Listener { void onPartial(String stable, String tail); void onFinal(String text); }

    static final int SR = 16000;
    static final String PK_DIR = "sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8";
    private final OfflineRecognizer sv, pk;   // 自动：每句先用 SenseVoice 认语种，英语交给 Parakeet
    private OfflineRecognizer cur = null;
    private final Vad vad;
    private final int W;
    private final Listener out;
    public final String modelName;

    private float[] pending = new float[0];
    private float[] preroll = new float[0];

    // 当前这句话的状态
    private final List<float[]> buf = new ArrayList<>();
    private int blen = 0, decLen = 0;
    private double t0 = 0, cut = 0;
    private List<Word> prev = new ArrayList<>();
    private String text = "";
    private String lastNorm = null; private double lastT = 0;
    private long sentAt = 0, lastDec = 0, decMs = 200;
    private boolean fin = false;

    static final class Word { String w; final double t; Word(String w, double t) { this.w = w; this.t = t; } }

    static boolean parakeetReady(File models) { return new File(models, PK_DIR + "/encoder.int8.onnx").isFile(); }

    public Asr(File models, String lang, int threads, boolean allowAuto, Listener out) {
        this.out = out;
        boolean pkOk = parakeetReady(models);
        if (pkOk && "en".equals(lang)) { sv = null; pk = loadPk(models, threads); modelName = "Parakeet（英文）"; }
        else {
            sv = loadSv(models, lang, threads);
            if (pkOk && allowAuto && (lang == null || lang.isEmpty() || "auto".equals(lang))) { pk = loadPk(models, threads); modelName = "自动（英文 Parakeet / 其他 SenseVoice）"; }
            else { pk = null; modelName = "SenseVoice"; }
        }
        SileroVadModelConfig sc = new SileroVadModelConfig();
        sc.setModel(new File(models, "silero_vad.onnx").getAbsolutePath());
        sc.setThreshold(0.45f);
        sc.setMinSilenceDuration(0.3f);
        sc.setMinSpeechDuration(0.2f);
        sc.setMaxSpeechDuration(60f);
        VadModelConfig vc = new VadModelConfig();
        vc.setSileroVadModelConfig(sc);
        vc.setSampleRate(SR);
        vc.setNumThreads(1);
        vad = new Vad(null, vc);
        W = sc.getWindowSize();
    }

    private static OfflineRecognizer loadPk(File models, int threads) {
        File d = new File(models, PK_DIR);
        OfflineTransducerModelConfig t = new OfflineTransducerModelConfig();
        t.setEncoder(new File(d, "encoder.int8.onnx").getAbsolutePath());
        t.setDecoder(new File(d, "decoder.int8.onnx").getAbsolutePath());
        t.setJoiner(new File(d, "joiner.int8.onnx").getAbsolutePath());
        OfflineModelConfig m = new OfflineModelConfig();
        m.setTransducer(t); m.setModelType("nemo_transducer");
        m.setTokens(new File(d, "tokens.txt").getAbsolutePath());
        m.setNumThreads(threads); m.setDebug(false);
        OfflineRecognizerConfig rc = new OfflineRecognizerConfig();
        rc.setFeatConfig(new FeatureConfig()); rc.setModelConfig(m);
        return new OfflineRecognizer(null, rc);
    }
    private static OfflineRecognizer loadSv(File models, String lang, int threads) {
        File d = new File(models, Models.SV_DIR);
        OfflineSenseVoiceModelConfig s = new OfflineSenseVoiceModelConfig();
        s.setModel(new File(d, "model.int8.onnx").getAbsolutePath());
        s.setLanguage(lang == null || lang.isEmpty() ? "auto" : lang);
        s.setUseInverseTextNormalization(true);
        OfflineModelConfig m = new OfflineModelConfig();
        m.setSenseVoice(s);
        m.setTokens(new File(d, "tokens.txt").getAbsolutePath());
        m.setNumThreads(threads); m.setDebug(false);
        OfflineRecognizerConfig rc = new OfflineRecognizerConfig();
        rc.setFeatConfig(new FeatureConfig()); rc.setModelConfig(m);
        return new OfflineRecognizer(null, rc);
    }

    public void release() { try { if (sv != null) sv.release(); } catch (Throwable ignored) {} try { if (pk != null) pk.release(); } catch (Throwable ignored) {} try { vad.release(); } catch (Throwable ignored) {} }

    // ---------- 文字工具（OverlayView 也用） ----------
    static final String PUNCT = "。.？?！!，,、；;：:“”\"'‘’（）() -—…·";
    static final String END_P = "。.？?！!";
    static boolean isP(char c) { return PUNCT.indexOf(c) >= 0; }
    static int ncount(String s) { int n = 0; for (int i = 0; i < s.length(); i++) if (!isP(s.charAt(i))) n++; return n; }
    static String strip(String s) { StringBuilder b = new StringBuilder(); for (int i = 0; i < s.length(); i++) if (!isP(s.charAt(i))) b.append(s.charAt(i)); return b.toString(); }
    static String norm(String s) { return strip(s.toLowerCase()); }
    static boolean cjk(String s) { for (int i = 0; i < s.length(); i++) if (s.charAt(i) >= 0x2e80) return true; return false; }
    static String afterN(String t, int n) {
        if (n <= 0) return t;
        int k = 0;
        for (int i = 0; i < t.length(); i++) if (!isP(t.charAt(i)) && ++k == n) return t.substring(i + 1);
        return "";
    }
    /** t 里接在已显示文字之后的部分：先用最后几个字当锚点找，找不到再按字数对齐 */
    static String restAfter(String t, String committed) {
        int n = ncount(committed);
        if (n <= 0) return t;
        String cn = strip(committed);
        List<Integer> idx = new ArrayList<>();
        StringBuilder tn = new StringBuilder();
        for (int i = 0; i < t.length(); i++) if (!isP(t.charAt(i))) { idx.add(i); tn.append(t.charAt(i)); }
        for (int k = 4; k >= 2; k--) {
            if (cn.length() < k) continue;
            String a = cn.substring(cn.length() - k);
            int best = -1, j = tn.indexOf(a);
            while (j >= 0) {
                int end = j + k;
                if (best < 0 || Math.abs(end - n) < Math.abs(best - n)) best = end;
                j = tn.indexOf(a, j + 1);
            }
            if (best >= 0 && Math.abs(best - n) <= 6) return t.substring(idx.get(best - 1) + 1);
        }
        return afterN(t, n);
    }
    static String rstrip(String t, String chars) { int e = t.length(); while (e > 0 && chars.indexOf(t.charAt(e - 1)) >= 0) e--; return t.substring(0, e); }

    // ---------- 识别 ----------
    private List<Word> decode() {
        List<Word> ws = new ArrayList<>();
        if (blen < SR * 0.15) return ws;
        float[] audio = concat(buf, blen);
        long st = System.currentTimeMillis();
        if (cur == null) {
            if (pk == null) cur = sv;
            else if (sv == null) cur = pk;
            else if (blen >= SR || fin) { String lg = run(sv, audio).getLang(); cur = lg != null && lg.contains("en") ? pk : sv; }
            else return ws;                                  // 不到 1 秒，先不猜语种
        }
        OfflineRecognizerResult r = run(cur, audio);
        decMs = System.currentTimeMillis() - st; lastDec = System.currentTimeMillis(); decLen = blen;
        String[] toks = r.getTokens(); float[] ts = r.getTimestamps();
        if (toks == null || ts == null) return ws;
        boolean space = false;
        for (int i = 0; i < Math.min(toks.length, ts.length); i++) {
            String tok = toks[i].replace('▁', ' ');
            if (tok.isEmpty() || tok.startsWith("<|")) continue;
            String sx = tok.trim();
            if (sx.isEmpty()) { space = true; continue; }    // 单独一个分词符：下一个 token 开新词（"get 50" 不粘连）
            if (space && !tok.startsWith(" ") && !cjk(tok)) tok = " " + tok;
            space = false;
            boolean punct = true;
            for (int k = 0; k < sx.length(); k++) if (!isP(sx.charAt(k))) { punct = false; break; }
            Word lastW = ws.isEmpty() ? null : ws.get(ws.size() - 1);
            if (lastW != null && (punct || (!tok.startsWith(" ") && !cjk(tok) && !cjk(lastW.w)))) lastW.w += tok;
            else ws.add(new Word(tok, t0 + ts[i]));
        }
        return ws;
    }

    private static OfflineRecognizerResult run(OfflineRecognizer rec, float[] audio) {
        OfflineStream s = rec.createStream();
        s.acceptWaveform(audio, SR);
        rec.decode(s);
        OfflineRecognizerResult r = rec.getResult(s);
        s.release();
        return r;
    }

    private void commit(List<Word> ws) {
        for (Word w : ws) {
            String s = text.isEmpty() ? w.w.replaceAll("^ +", "") : w.w;
            text += s; lastNorm = norm(s); lastT = w.t;
            String r = s.trim();
            if (!r.isEmpty() && END_P.indexOf(r.charAt(r.length() - 1)) >= 0) {   // 句末标点定下来了 → 交出这句，下一句另起一行
                out.onFinal(text); text = ""; sentAt = System.currentTimeMillis();
            }
        }
    }

    private void step(boolean fin) {
        List<Word> ws = decode();
        List<Word> nw = new ArrayList<>();
        for (Word w : ws) if (w.t >= cut - 0.08) nw.add(w);
        while (!nw.isEmpty() && lastNorm != null && norm(nw.get(0).w).equals(lastNorm) && nw.get(0).t < cut + 0.35) nw.remove(0);
        // 开头几个词拼起来正好是已定稿文字的结尾（被认了两遍）→ 去掉
        String done = norm(text.length() > 60 ? text.substring(text.length() - 60) : text);
        for (int j = Math.min(5, nw.size()); j > 0; j--) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < j; i++) b.append(norm(nw.get(i).w));
            if (b.length() >= 2 && done.endsWith(b.toString()) && nw.get(j - 1).t < cut + 1.2) { nw = new ArrayList<>(nw.subList(j, nw.size())); break; }
        }
        if (fin) { commit(nw); return; }
        double endT = t0 + (double) blen / SR;
        int k = 0;
        while (k < nw.size() - 1 && k < prev.size() && norm(nw.get(k).w).equals(norm(prev.get(k).w)) && nw.get(k).t < endT - 0.4) k++;
        while (k < nw.size() - 1 && nw.get(k).t < endT - 4.0) k++;   // 结果一直不稳：超过 4 秒的老词直接定稿，窗口不越拖越长
        if (k > 0) { commit(nw.subList(0, k)); cut = nw.get(k).t - 0.04; }
        prev = new ArrayList<>(nw.subList(k, nw.size()));
        StringBuilder tb = new StringBuilder();
        for (Word w : prev) tb.append(w.w);
        String tail = rstrip(tb.toString(), "。.？?！!，,、；;：: ");
        if (text.isEmpty()) tail = tail.replaceAll("^ +", "");
        if (!text.isEmpty() || (!tail.isEmpty() && blen > SR * 0.6)) out.onPartial(text, tail);
        // 窗口往前滑：定稿位置之前只留 1 秒上下文
        if (k > 0 && blen > SR * 4) {
            int keep = (int) ((cut - 1.0 - t0) * SR);
            if (keep > 0) {
                float[] a = concat(buf, blen);
                float[] r = new float[a.length - keep];
                System.arraycopy(a, keep, r, 0, r.length);
                buf.clear(); buf.add(r); blen = r.length; t0 += (double) keep / SR;
                decLen -= keep;                              // "上次识别到哪"跟着窗口挪，不然会卡住好几秒
            }
        }
        long longFor = System.currentTimeMillis() - sentAt;
        if (k > 0 && !text.isEmpty() && ((longFor > 10000 && END_P.indexOf(text.charAt(text.length() - 1)) >= 0) || longFor > 25000)) {
            out.onFinal(text); text = ""; sentAt = System.currentTimeMillis();
        }
    }

    private void reset() {
        buf.clear(); blen = 0; decLen = 0; t0 = 0; cut = 0; prev = new ArrayList<>(); text = "";
        lastNorm = null; lastT = 0; sentAt = 0; lastDec = 0; decMs = 200; fin = false; cur = null;
    }

    private static float[] concat(List<float[]> parts, int len) {
        float[] r = new float[len]; int o = 0;
        for (float[] p : parts) { System.arraycopy(p, 0, r, o, p.length); o += p.length; }
        return r;
    }
    private static float[] cat(float[] a, float[] b) { float[] r = new float[a.length + b.length]; System.arraycopy(a, 0, r, 0, a.length); System.arraycopy(b, 0, r, a.length, b.length); return r; }
    private static float[] last(float[] a, int n) { if (a.length <= n) return a; float[] r = new float[n]; System.arraycopy(a, a.length - n, r, 0, n); return r; }

    /** 喂一段 16kHz 单声道音频。一小格（32ms）一小格地喂 VAD，每格声音归哪句话严格跟 VAD 对齐 */
    public void feed(float[] chunk) {
        pending = cat(pending, chunk);
        int off = 0;
        while (pending.length - off >= W) {
            float[] w = new float[W]; System.arraycopy(pending, off, w, 0, W); off += W;
            vad.acceptWaveform(w);
            if (vad.isSpeechDetected()) {
                if (buf.isEmpty()) { buf.add(preroll); blen += preroll.length; sentAt = System.currentTimeMillis(); }
                buf.add(w); blen += w.length;
            } else {
                preroll = last(cat(preroll, w), (int) (SR * 0.4));
            }
            while (!vad.empty()) {                          // 一句说完：剩下的灰字定稿
                vad.pop();
                preroll = new float[0];
                if (!buf.isEmpty()) { fin = true; step(true); }
                if (!text.isEmpty()) out.onFinal(text);
                reset();
            }
        }
        if (off > 0) { float[] r = new float[pending.length - off]; System.arraycopy(pending, off, r, 0, r.length); pending = r; }
        long now = System.currentTimeMillis();
        // 上一次识别花多久，就至少隔多久再识别（CPU 慢时自动放慢）；新音频不到 0.15 秒不识别
        if (!buf.isEmpty() && vad.isSpeechDetected() && now - lastDec > Math.max(250, decMs * 6 / 5) && blen - decLen > SR * 0.15) step(false);
    }
}
