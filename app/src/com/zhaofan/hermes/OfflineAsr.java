package com.zhaofan.hermes;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import com.k2fsa.sherpa.onnx.EndpointConfig;
import com.k2fsa.sherpa.onnx.EndpointRule;
import com.k2fsa.sherpa.onnx.FeatureConfig;
import com.k2fsa.sherpa.onnx.OnlineModelConfig;
import com.k2fsa.sherpa.onnx.OnlineRecognizer;
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OnlineStream;
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig;
import com.k2fsa.sherpa.onnx.OnlineZipformer2CtcModelConfig;
import java.io.File;

/**
 * 内置离线语音识别（2.0）：sherpa-onnx 流式 Zipformer 中文 int8 模型随包内置
 * （assets/asr-zh，约 26MB），不依赖系统识别服务/语言包/网络。
 * 点语音后实时出字，静音约 0.85 秒自动结束并立即触发 ask（2.6 延迟改造：
 * 预热常驻、断句尾巴 1.4s→0.85s、聆听期间并行预热 TTS）；失败如实报错并回退系统识别。
 */
public class OfflineAsr {
    private static OnlineRecognizer recognizer = null;
    private static boolean broken = false;
    private static int failCount = 0; // 连续失败次数：满 2 次才标记 broken，单次抖动不永久禁用
    private static volatile boolean listening = false;
    private static volatile boolean cancelNext = false; // stop() 取消：丢弃结果，不提交
    private static java.lang.ref.WeakReference<MainActivity> lastA =
            new java.lang.ref.WeakReference<>(null);
    private static String status = "未初始化（首次点语音时加载内置识别模型）";
    // 闲置释放：模型常驻本身不耗 CPU，但占内存。2.6 常驻优先：普通模式
    // 15 分钟才释放（冷重载期间先生的话会丢/等），省电/低内存机 60 秒；
    // 唤醒/连续模式不释放。
    private static final android.os.Handler IDLE_H =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private static final Runnable IDLE_RELEASE = () -> releaseIdleNow();

    public static boolean isLoaded() { return recognizer != null; }

    static boolean powerSave(MainActivity a) {
        try { return a != null && a.sp != null && a.sp.getBoolean("powerSave", false); }
        catch (Exception e) { return false; }
    }
    static boolean lowRam(MainActivity a) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    a.getSystemService(android.content.Context.ACTIVITY_SERVICE);
            return am != null && am.isLowRamDevice();
        } catch (Exception e) { return false; }
    }

    private static void scheduleIdleRelease(MainActivity a) {
        IDLE_H.removeCallbacks(IDLE_RELEASE);
        if (a != null && (a.wakeMode || a.continuous)) return; // 唤醒守候中：释放=每轮重载，更耗电
        long delay = (powerSave(a) || lowRam(a)) ? 60_000L : 900_000L;
        IDLE_H.postDelayed(IDLE_RELEASE, delay);
    }

    /** 立即释放闲置模型（省电模式开启时由 Lane4 调用）；正在聆听则等本轮结束再排。 */
    public static void releaseIdleNow() {
        synchronized (OfflineAsr.class) {
            if (listening || recognizer == null) return;
            try { recognizer.release(); } catch (Throwable ignored) {}
            recognizer = null;
            status = "已闲置释放（省内存，下次点语音重新加载）";
        }
    }

    public static String diag() {
        return "内置离线识别：" + status
                + (broken ? "（已停用，设置里点「重新检测语音识别」可恢复）" : "");
    }
    public static boolean isListening() { return listening; }

    /** 预热常驻：回前台/点语音前后台加载识别模型，点语音即开录不丢开头。幂等。 */
    public static void prewarm(final MainActivity a) {
        if (a == null || broken || recognizer != null) return;
        IDLE_H.removeCallbacks(IDLE_RELEASE);
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            if (ensure(a)) Tts.lat(a, "离线ASR预热完成", System.currentTimeMillis() - t0);
            scheduleIdleRelease(a);
        }, "hermes-offline-asr-prewarm").start();
    }
    public static boolean isBroken() { return broken; }

    /** 取消聆听并丢弃本次结果（停止键/打断时用），界面状态一并复位。 */
    public static void stop() {
        if (!listening) return;
        cancelNext = true;
        listening = false;
        MainActivity a = lastA.get();
        if (a != null) a.h.post(() -> endUi(a));
    }

    /** 清失败记忆，下次点语音重新尝试离线识别（设置「重新检测语音识别」连带调用）。 */
    public static void resetBroken() {
        broken = false;
        failCount = 0;
        if (recognizer == null) status = "未初始化（首次点语音时加载内置识别模型）";
    }

    /** true=已接管聆听；false=离线不可用，调用方走系统识别。 */
    public static boolean listen(MainActivity a) {
        if (a == null || broken) return false;
        if (listening) { listening = false; return true; } // 再点一次=结束并提交
        IDLE_H.removeCallbacks(IDLE_RELEASE);
        listening = true;
        cancelNext = false;
        lastA = new java.lang.ref.WeakReference<>(a);
        a.listening = true;
        a.listenStart = System.currentTimeMillis();
        a.coreState("listening");
        if (a.wave != null) a.wave.setVisibility(android.view.View.VISIBLE);
        // 模型还没加载好时先明说「加载中」，免得先生对着没开的麦克风白说一句。
        if (a.micBtn != null) a.micBtn.setText(recognizer != null
                ? "\uD83D\uDD34 离线聆听中…再点结束"
                : "\uD83D\uDD34 正在加载离线识别…稍等再说");
        new Thread(() -> run(a), "hermes-offline-asr").start();
        return true;
    }

    private static void run(MainActivity a) {
        AudioRecord ar = null;
        OnlineStream stream = null;
        try {
            if (!ensure(a)) { fail(a); return; }
            int sr = 16000;
            int minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
            ar = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sr,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(minBuf, sr * 2));
            if (ar.getState() != AudioRecord.STATE_INITIALIZED)
                throw new Exception("录音设备初始化失败");
            stream = recognizer.createStream("");
            ar.startRecording();
            // 先生说话期间并行预热回复声音（云流式则不用离线，Tts 内部判断），
            // 回复到达时模型已常驻，首音频不付冷启动。
            Tts.prewarmForReply(a);
            failCount = 0; // 成功开录 = 通道健康，清连续失败计数
            // 真正开录了才切「聆听中」并从此刻算延迟，加载耗时不算进识别延迟。
            a.listenStart = System.currentTimeMillis();
            a.h.post(() -> {
                if (a.micBtn != null) a.micBtn.setText("\uD83D\uDD34 离线聆听中…再点结束");
            });
            short[] buf = new short[1600]; // 100ms
            float[] samplesBuf = new float[1600]; // 复用，免得低端机每100ms分配数组触发GC
            // 静音门控：唤醒/连续模式大半时间在听静音，全量喂解码器是纯烧电。
            // 还没听到人声且音量极低时只留最近300ms预滚缓冲，不解码；一有人声先把
            // 预滚补喂进去再正常解码，开头音节不丢。已听到人声后不再门控（保断句）。
            float[][] preroll = new float[3][1600];
            int[] prerollLen = new int[3];
            int prerollN = 0;
            long lastWaveAt = 0;
            long waveGapMs = powerSave(a) ? 300 : 100; // 省电时波形/核心变形降帧
            String lastText = "";
            long lastSpeechAt = System.currentTimeMillis();
            long lastTextAt = lastSpeechAt; // 文本最后变化时刻（断句需文本也稳定）
            long startAt = lastSpeechAt;
            boolean heard = false;
            int readErr = 0;
            while (listening) {
                int n = ar.read(buf, 0, buf.length);
                if (n < 0) { // 录音设备错误码：别空转烧 CPU，连续几次就放弃走兜底
                    if (++readErr >= 5) throw new Exception("录音读取失败（错误码 " + n + "）");
                    Thread.sleep(50);
                    continue;
                }
                if (n == 0) continue;
                readErr = 0;
                float[] samples = n == samplesBuf.length ? samplesBuf : new float[n];
                double energy = 0;
                for (int i = 0; i < n; i++) { samples[i] = buf[i] / 32768f; energy += samples[i] * samples[i]; }
                double rms = Math.sqrt(energy / n);
                final float level = (float) Math.min(1.0, rms * 8);
                long waveNow = System.currentTimeMillis();
                if (waveNow - lastWaveAt >= waveGapMs) {
                    lastWaveAt = waveNow;
                    a.h.post(() -> { if (a.wave != null) a.wave.push(level); a.onVoiceLevel(level); });
                }
                if (rms > 0.012) { heard = true; lastSpeechAt = System.currentTimeMillis(); }
                if (!heard && rms < 0.0025) {
                    // 静音门控（阈值远低于人声判定0.012，轻声说话不会被门掉）：
                    // 只滚动保留预滚，不喂解码器。超时判定在循环尾照常走。
                    if (prerollN == preroll.length) { // 滚动丢最旧一块（交换引用，不分配）
                        float[] tmp = preroll[0];
                        System.arraycopy(preroll, 1, preroll, 0, preroll.length - 1);
                        System.arraycopy(prerollLen, 1, prerollLen, 0, prerollLen.length - 1);
                        preroll[preroll.length - 1] = tmp; prerollN--;
                    }
                    System.arraycopy(samples, 0, preroll[prerollN], 0, n);
                    prerollLen[prerollN++] = n;
                    long gateNow = System.currentTimeMillis();
                    if (gateNow - startAt > 8000) break;   // 没说话超时（与下方一致）
                    if (gateNow - startAt > 30000) break;
                    continue;
                }
                if (prerollN > 0) { // 人声来了：先补喂预滚，保住开头音节
                    for (int i = 0; i < prerollN; i++) stream.acceptWaveform(
                            prerollLen[i] == preroll[i].length ? preroll[i]
                                    : java.util.Arrays.copyOf(preroll[i], prerollLen[i]), sr);
                    prerollN = 0;
                }
                stream.acceptWaveform(samples, sr);
                while (recognizer.isReady(stream)) recognizer.decode(stream);
                String text = recognizer.getResult(stream).getText();
                if (text != null && !text.equals(lastText)) {
                    lastText = text;
                    final String t = a.hotfix(text); // 边说边上屏，热词一并纠
                    a.h.post(() -> {
                        if (a.input == null) return;
                        a.input.setText(t);
                        try { a.input.setSelection(t.length()); } catch (Exception ignored) {}
                    });
                    // 识别器已出字 = 肯定在说话（轻声/离得远 rms 够不着时保底 heard）。
                    // 但文本修订会在停口后继续冒出来，刷新 lastSpeechAt 会把断句
                    // 尾巴拖长——只记 lastTextAt，断句要求静音+文本双稳定。
                    if (!t.trim().isEmpty()) {
                        heard = true;
                        lastTextAt = System.currentTimeMillis();
                    }
                }
                long now = System.currentTimeMillis();
                // 说完即触发：静音 850ms 且文本 350ms 没再变就结束（旧版 1400ms
                // +文本刷新拖尾，先生说完要干等约 1.5s 才开始请求大模型）。
                // 唤醒/连续模式多留 350ms，防句中思考停顿被截断续听误触发。
                long tailMs = (a.continuous || a.wakeMode) ? 1200 : 850;
                if (heard && now - lastSpeechAt > tailMs && now - lastTextAt > 350) break;
                if (!heard && now - startAt > 8000) break;          // 没说话超时
                if (now - startAt > 30000) break;                   // 上限 30 秒
            }
            if (cancelNext) { // 被 stop() 取消：静默丢弃，不提交、不 nag
                cancelNext = false;
                a.h.post(() -> { endUi(a); if (a.input != null) a.input.setText(""); });
                return;
            }
            long endpointAt = System.currentTimeMillis();
            stream.inputFinished();
            while (recognizer.isReady(stream)) recognizer.decode(stream);
            String text = recognizer.getResult(stream).getText();
            Tts.lat(a, "ASR断句→提交ask", System.currentTimeMillis() - endpointAt);
            final String finalText = a.hotfix(text == null ? "" : text.trim());
            a.lastAsrMs = System.currentTimeMillis() - a.listenStart;
            a.h.post(() -> {
                endUi(a);
                if (a.input != null) a.input.setText(""); // 已消费，清 partial 残留
                if (finalText.isEmpty()) {
                    // 唤醒/连续模式没听清是常态，静默续听，不刷屏；手动点才提示。
                    if (!a.continuous && !a.wakeMode)
                        a.append("景兆", "先生，我没听清。再点一次语音，靠近一点慢慢说。");
                    a.maybeContinue();
                } else {
                    a.onVoiceText(finalText);
                }
            });
        } catch (Throwable t) {
            status = "识别失败：" + t;
            failCount++;
            if (failCount >= 2) broken = true; // 单次抖动（麦克风被占等）不永久禁用离线
            final boolean wasCancel = cancelNext;
            cancelNext = false;
            a.h.post(() -> {
                endUi(a);
                if (wasCancel) return;
                a.append("景兆", "（先生，内置离线识别这一下没起来"
                        + (broken ? "，我先停用它" : "")
                        + "，切回系统识别，您再说一次。原因：" + humanErr(t) + "）");
                Voice.listenSystem(a); // 真正切回系统识别，而不是只嘴上说说
            });
        } finally {
            listening = false;
            if (ar != null) { try { ar.stop(); } catch (Exception ignored) {} ar.release(); }
            if (stream != null) try { stream.release(); } catch (Exception ignored) {}
            scheduleIdleRelease(a);
        }
    }

    private static void endUi(MainActivity a) {
        a.listening = false;
        if (a.wave != null) a.wave.setVisibility(android.view.View.INVISIBLE);
        if (a.micBtn != null) a.micBtn.setText("\uD83C\uDFA4 语音");
        a.coreState("idle");
    }

    private static void fail(MainActivity a) {
        listening = false;
        if (cancelNext) { cancelNext = false; a.h.post(() -> endUi(a)); return; }
        a.h.post(() -> {
            endUi(a);
            a.append("景兆", "（先生，内置识别模型没加载起来，切回系统识别，您再说一次。"
                    + "详情在设置语音诊断里。）");
            Voice.listenSystem(a);
        });
    }

    /** 异常翻人话：不把类名/null 直接甩给先生。 */
    static String humanErr(Throwable t) {
        String m = t == null ? null : t.getMessage();
        if (m != null && !m.trim().isEmpty() && !"null".equals(m)) return m;
        if (t instanceof SecurityException) return "麦克风权限被系统拒绝";
        if (t instanceof OutOfMemoryError) return "内存不够，模型没加载起来";
        return "未知错误（" + (t == null ? "无" : t.getClass().getSimpleName()) + "）";
    }

    private static synchronized boolean ensure(MainActivity a) {
        if (recognizer != null) return true;
        long t0 = System.currentTimeMillis();
        try {
            File dir = new File(a.getFilesDir(), "asr-zh");
            OfflineTts.extractAssetsPublic(a.getAssets(), "asr-zh", dir);
            File enc = new File(dir, "encoder.int8.onnx");
            File ctc = new File(dir, "model.int8.onnx");
            boolean isCtc = !enc.isFile() && ctc.isFile();
            OnlineModelConfig mc = new OnlineModelConfig();
            if (isCtc) {
                mc.setZipformer2Ctc(new OnlineZipformer2CtcModelConfig(ctc.getAbsolutePath()));
                mc.setModelType("zipformer2_ctc");
            } else {
                mc.setTransducer(new OnlineTransducerModelConfig(
                    enc.getAbsolutePath(),
                    new File(dir, "decoder.int8.onnx").getAbsolutePath(),
                    new File(dir, "joiner.int8.onnx").getAbsolutePath()));
                mc.setModelType("zipformer");
            }
            mc.setTokens(new File(dir, "tokens.txt").getAbsolutePath());
            // 省电/低内存机单线程解码：慢一点但少占一个核、少发热；普通机双线程保实时。
            mc.setNumThreads((powerSave(a) || lowRam(a)) ? 1 : 2);
            mc.setDebug(false);
            mc.setProvider("cpu");
            OnlineRecognizerConfig cfg = new OnlineRecognizerConfig();
            cfg.setFeatConfig(new FeatureConfig(16000, 80, 0f));
            cfg.setModelConfig(mc);
            cfg.setEndpointConfig(new EndpointConfig(
                new EndpointRule(false, 2.4f, 0f),
                new EndpointRule(true, 1.2f, 0f),
                new EndpointRule(false, 0f, 30f)));
            cfg.setEnableEndpoint(true);
            cfg.setDecodingMethod("greedy_search");
            recognizer = new OnlineRecognizer(null, cfg);
            status = "已就绪（流式 Zipformer " + (isCtc ? "CTC" : "Transducer")
                + " 中文，加载 " + (System.currentTimeMillis() - t0) + "ms）";
            return true;
        } catch (Throwable t) {
            status = "加载失败：" + t;
            // 首次复制模型可能因存储一时不足失败：连续两次才停用，给一次重试机会。
            if (++failCount >= 2) broken = true;
            return false;
        }
    }
}
