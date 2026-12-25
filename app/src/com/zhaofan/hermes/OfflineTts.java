package com.zhaofan.hermes;

import android.content.res.AssetManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import com.k2fsa.sherpa.onnx.GeneratedAudio;
import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayDeque;

/**
 * 内置离线中文 TTS（2.0：声音不依赖系统语音包/在线接口）。
 * 模型：sherpa-onnx vits-zh-hf-fanchen-C（中文男声，Apache-2.0 上游），
 * 随 APK 打包在 assets/tts/，首次使用复制到内部存储后加载。
 * 合成在后台线程逐句进行，generateWithCallback 边合成边播（首块音频即出声，
 * 不等整句合成完），可被 flush/停止键打断。2.6 延迟改造：预热常驻
 * （Voice.onResumeCheck/开始聆听时 prewarm，先生说话+等首字期间并行加载）、
 * 首句切短优先、播放采样率压低降调（低沉稳重，不克隆任何真人声音）。
 * 初始化或合成失败时如实报错并回调 Tts.speakLegacy 走旧兜底链，不静默。
 */
public class OfflineTts {
    private static final String ASSET_DIR = "tts";
    private static final String MODEL = "vits-zh-hf-fanchen-C.onnx";
    /** 随 APK 内置的轻量中文男声（Piper chaowen int8，18MB），无外部资产时直接可用 */
    private static final String PIPER_MODEL = "zh_CN-chaowen-medium.onnx";
    private static final Object LOCK = new Object();
    private static final ArrayDeque<String> QUEUE = new ArrayDeque<>();
    private static com.k2fsa.sherpa.onnx.OfflineTts engine = null;
    private static boolean initStarted = false;
    private static boolean ready = false;
    private static boolean broken = false;
    private static boolean workerRunning = false;
    private static int gen = 0;
    private static AudioTrack track = null;
    private static String status = "未初始化（首次播报时加载内置模型）";
    private static String lastError = "无";
    private static long initMs = -1;
    private static boolean prewarmStarted = false;
    private static long enqueueAt = 0;      // 本轮 flush 首句入队时刻（首音频打点基准）
    private static boolean firstAudioDone = true;
    // generate 非线程安全：worker 合成与预热暖机共用一把锁，绝不并发进引擎。
    private static final Object GEN_LOCK = new Object();
    // 降调系数：AudioTrack 以 sr*DEEP 播放 = 音高约降 1.4 个半音、语速同步变慢，
    // 合成 speed 反向补偿（见 speedOf），净语速不变、只变低沉。sp ttsDeep 可调。
    static float deepOf(MainActivity a) {
        // 2.8：0.92（约降1.4半音）→0.94（约降1.1半音）：仍低沉稳重，
        // 但不再发闷拖沓、离精英青年声线更近。Fanchen 本就是另一个发音人，
        // 只能调气质、变不成博主/MiniMax 音色（不克隆真人）。
        float d = a.sp.getFloat("ttsDeep", 0.94f);
        return Math.max(0.85f, Math.min(1.0f, d));
    }
    // 闲置释放：121MB 模型常驻不耗 CPU，但占内存。真机首音频 12.1s 的主因之一
    // 就是闲置释放后冷重载（读 121MB+建 ORT 会话+首句整句合成）。
    // 2.6 改常驻优先：普通模式闲置 30 分钟才释放，省电/低内存机 5 分钟；
    // Lane4 省电开关仍可 releaseIdleNow 立即释放。
    private static final android.os.Handler IDLE_H =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private static final Runnable IDLE_RELEASE = () -> releaseIdleNow();

    public static boolean isLoaded() { synchronized (LOCK) { return ready && engine != null; } }

    private static void scheduleIdleRelease(MainActivity a) {
        IDLE_H.removeCallbacks(IDLE_RELEASE);
        long delay = (OfflineAsr.powerSave(a) || OfflineAsr.lowRam(a)) ? 300_000L : 1_800_000L;
        IDLE_H.postDelayed(IDLE_RELEASE, delay);
    }

    /** 立即释放闲置引擎（省电模式开启时由 Lane4 调用）；播报/排队中不动。 */
    public static void releaseIdleNow() {
        synchronized (LOCK) {
            if (workerRunning || !QUEUE.isEmpty() || engine == null) return;
            try { engine.release(); } catch (Throwable ignored) {}
            engine = null; ready = false;
            status = "已闲置释放（省内存，下次播报重新加载）";
        }
    }

    public static boolean isBroken() { synchronized (LOCK) { return broken; } }

    /**
     * 预热常驻：后台加载引擎并暖机合成一句短话（ORT 内存池/算子首跑都在这付掉），
     * 先生说话+等大模型首字期间并行完成，回复到达时直接出声。
     * 幂等：已就绪/已在预热/已知损坏直接返回；失败不标记 broken 之外的副作用，
     * 真播报时 worker 仍会 ensureEngine 兜底。
     */
    public static void prewarm(final MainActivity a) {
        if (a == null) return;
        synchronized (LOCK) {
            if (ready || broken || prewarmStarted) return;
            prewarmStarted = true;
        }
        IDLE_H.removeCallbacks(IDLE_RELEASE);
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            try {
                if (!ensureEngine(a)) return;
                synchronized (LOCK) { if (workerRunning || !QUEUE.isEmpty()) return; }
                synchronized (GEN_LOCK) {
                    synchronized (LOCK) { if (workerRunning || !QUEUE.isEmpty()) return; }
                    engine.generate("我在。", 0, 1.0f); // 暖机短句：占 GEN_LOCK 越短越好，回复来了不排队
                }
                Tts.lat(a, "离线TTS预热完成", System.currentTimeMillis() - t0);
            } catch (Throwable ignored) {
            } finally {
                synchronized (LOCK) { prewarmStarted = false; }
                scheduleIdleRelease(a);
            }
        }, "hermes-offline-tts-prewarm").start();
    }

    /** 是否正在出声/排队（音乐 duck 恢复、状态反馈用）。 */
    public static boolean isSpeaking() {
        synchronized (LOCK) { return workerRunning || !QUEUE.isEmpty() || track != null; }
    }

    /** 清失败记忆，下次播报重新尝试离线（试听/重新检测时连带调用）。 */
    public static void resetBroken() {
        synchronized (LOCK) {
            broken = false;
            if (!ready) status = "未初始化（首次播报时加载内置模型）";
        }
    }

    /** 接管播报。true=已排入离线队列；false=离线已知不可用，调用方走旧链。 */
    public static boolean speak(MainActivity a, String clean, boolean flush) {
        synchronized (LOCK) { if (broken) return false; }
        java.util.List<String> parts = splitForOffline(clean);
        if (parts.isEmpty()) return true;
        a.ensureVolume();
        IDLE_H.removeCallbacks(IDLE_RELEASE);
        boolean start = false;
        synchronized (LOCK) {
            if (flush) { gen++; QUEUE.clear(); stopTrackLocked(); a.ttsQueue = 0; a.pendingSpeak = null;
                enqueueAt = System.currentTimeMillis(); firstAudioDone = false; }
            QUEUE.addAll(parts);
            a.ttsQueue += parts.size();
            if (!workerRunning) { workerRunning = true; start = true; }
        }
        if (flush) {
            if (a.tts != null) try { a.tts.stop(); } catch (Exception ignored) {}
            Tts.stopOnline(a); // 在线免费的残余播放也停掉，免得两路声音叠在一起
        }
        if (start) new Thread(() -> worker(a), "hermes-offline-tts").start();
        return true;
    }

    /**
     * 离线分句：首句切到 ≤18 字优先出声（VITS 首块延迟随首句长度涨），
     * 其余 ≤60 字逐句合成。优先在标点处断，断点太靠前（<8 字）则硬切保节奏。
     */
    static java.util.List<String> splitForOffline(String clean) {
        java.util.List<String> out = new java.util.ArrayList<>();
        for (String seg : Tts.splitForFree(clean)) {
            String s = seg;
            if (out.isEmpty() && s.length() > 18) {
                int cut = -1;
                for (int i = 17; i >= 8; i--) {
                    if ("，。、,；;：: ".indexOf(s.charAt(i)) >= 0) { cut = i + 1; break; }
                }
                if (cut < 0) cut = 18;
                if (cut > 1 && Character.isHighSurrogate(s.charAt(cut - 1))) cut--;
                out.add(s.substring(0, cut));
                s = s.substring(cut).trim();
            }
            while (s.length() > 60) {
                int cut = -1;
                for (int i = 59; i > 20; i--) {
                    if ("，。、,；;：: ".indexOf(s.charAt(i)) >= 0) { cut = i + 1; break; }
                }
                if (cut < 0) cut = 60;
                if (cut > 1 && Character.isHighSurrogate(s.charAt(cut - 1))) cut--;
                out.add(s.substring(0, cut));
                s = s.substring(cut).trim();
            }
            if (!s.trim().isEmpty()) out.add(s);
        }
        return out;
    }

    /** 停止键/打断：清队列、停当前播放。 */
    public static void stop() {
        synchronized (LOCK) { gen++; QUEUE.clear(); stopTrackLocked(); }
    }

    public static String diag() {
        synchronized (LOCK) {
            return "内置离线语音：vits-zh-hf-fanchen-C 中文男声（sherpa-onnx，随包内置）\n"
                + "离线模型状态：" + status
                + (initMs >= 0 ? "（加载耗时 " + initMs + "ms）" : "")
                + "\n离线队列剩 " + QUEUE.size() + " 句，上次离线错误：" + lastError
                + (broken ? "\n离线已停用（点试听可重新检测）" : "");
        }
    }

    public static boolean isReady() { synchronized (LOCK) { return ready; } }

    // ------------------------------------------------------------------ worker

    private static void worker(MainActivity a) {
        String curPart = null; // 正在合成/播放的这一句，失败时要连它一起交回旧链
        try {
            if (!ensureEngine(a)) { failAll(a, null, status); return; }
            while (true) {
                String part; int myGen;
                synchronized (LOCK) { part = QUEUE.poll(); myGen = gen; }
                if (part == null) return;
                curPart = part;
                float speed = speedOf(a);
                boolean stale;
                // 流式：回调来一块播一块，首块即出声；整句合成完才播是旧版 12s 的帮凶。
                int r = streamPlay(a, part, speed, myGen);
                synchronized (LOCK) { stale = myGen != gen; }
                if (stale) continue; // 已被 flush 打断：队列计数已由 flush 重置，不再扣减
                if (r == 2) { // 空音频：跳过这句不整链失败
                    if (a.ttsQueue > 0) a.ttsQueue--;
                    curPart = null;
                    continue;
                }
                if (r != 0) { // 合成/播放通道坏了：整句+余下交回旧链，不静默吞句
                    failAll(a, part, "内置离线语音没起来（" + lastError + "）");
                    return;
                }
                synchronized (LOCK) { stale = myGen != gen; }
                if (!stale && a.ttsQueue > 0) a.ttsQueue--;
                curPart = null;
                // 队列里还有句子就别切 idle，免得核心状态一闪一闪。
                boolean more;
                synchronized (LOCK) { more = !QUEUE.isEmpty(); }
                if (!more) a.h.post(() -> a.coreState("idle"));
            }
        } catch (Throwable t) {
            // 兜底：worker 任何意外都不能让播报静默消失，剩余文本交回旧链。
            synchronized (LOCK) { lastError = "播报线程异常：" + t; }
            failAll(a, curPart, "内置离线语音出了问题：" + OfflineAsr.humanErr(t));
        } finally {
            synchronized (LOCK) { workerRunning = false; }
            scheduleIdleRelease(a);
        }
    }

    private static float speedOf(MainActivity a) {
        float rf = 1f;
        String emo = a.emotion == null ? "平静" : a.emotion;
        switch (emo) {
            case "开心": rf = 1.04f; break;
            case "低落": rf = 0.93f; break;
            case "焦虑": rf = 0.95f; break;
            case "疲惫": rf = 0.91f; break;
            case "专注": rf = 0.98f; break;
            default: break;
        }
        // 净语速 = 合成 speed × 播放降调系数；反向补偿后语速不变、音高变低。
        // 净语速默认 0.96：管家从容但不拖（旧 0.93+降调补偿后仍显慢）。
        float s = a.sp.getFloat("rate", 0.96f) * rf / deepOf(a);
        return Math.max(0.5f, Math.min(1.8f, s));
    }

    /**
     * 流式合成+播放：先建 AudioTrack 并 play()，generateWithCallback 每来一块
     * PCM 立即写入，第一块到就出声。返回 0=播完/被打断，1=故障交回旧链，2=空音频。
     * 回调在合成线程执行，write 阻塞形成背压；flush 时 stopTrackLocked 的
     * pause+flush 让阻塞的 write 返回，回调查世代后返回 0 停合成。
     */
    private static int streamPlay(MainActivity a, String part, float speed, int myGen) {
        int sr = 22050;
        try { int s = engine.sampleRate(); if (s > 0) sr = s; } catch (Throwable ignored) {}
        AudioTrack t = newTrack(a, sr);
        if (t == null) { synchronized (LOCK) { lastError = "音频通道初始化失败"; } return 1; }
        synchronized (LOCK) {
            if (myGen != gen) { t.release(); return 0; }
            track = t;
        }
        final long genT0 = System.currentTimeMillis();
        final boolean[] gotAny = {false};
        final boolean[] writeErr = {false};
        try {
            t.play();
            GeneratedAudio audio;
            synchronized (GEN_LOCK) {
                audio = engine.generateWithCallback(part, 0, speed,
                    new kotlin.jvm.functions.Function1<float[], Integer>() {
                        public Integer invoke(float[] samples) {
                            synchronized (LOCK) { if (myGen != gen) return 0; }
                            if (samples == null || samples.length == 0) return 1;
                            if (!gotAny[0]) {
                                gotAny[0] = true;
                                markFirstAudio(a, "离线首块合成", genT0);
                                a.h.post(() -> a.coreState("speaking"));
                            }
                            short[] buf = new short[samples.length];
                            for (int j = 0; j < samples.length; j++) {
                                float v = Math.max(-1f, Math.min(1f, samples[j]));
                                buf[j] = (short) (v * 32767f);
                            }
                            int off = 0;
                            while (off < buf.length) {
                                int w = t.write(buf, off, buf.length - off);
                                if (w <= 0) {
                                    synchronized (LOCK) { if (myGen == gen) writeErr[0] = true; }
                                    return 0;
                                }
                                off += w;
                            }
                            return 1;
                        }
                    });
            }
            synchronized (LOCK) { if (myGen != gen) return 0; }
            if (writeErr[0]) { synchronized (LOCK) { lastError = "音频写入失败"; } return 1; }
            if (!gotAny[0]) {
                // 回调没给块（个别模型/版本行为差异）：退回整句音频播，绝不吞句。
                if (audio == null || audio.getSamples() == null
                        || audio.getSamples().length == 0) return 2;
                markFirstAudio(a, "离线整句合成(回调无块)", genT0);
                return playSamples(a, t, audio.getSamples(), sr, myGen) ? 0 : 1;
            }
            // 等尾音播完：播放头停滞 350ms 视为播完，上限兜底防卡死。
            long deadline = System.currentTimeMillis() + 3000;
            int lastHead = -1; long lastMove = System.currentTimeMillis();
            while (System.currentTimeMillis() < deadline) {
                synchronized (LOCK) { if (myGen != gen) break; }
                int head = t.getPlaybackHeadPosition();
                if (head != lastHead) { lastHead = head; lastMove = System.currentTimeMillis(); }
                else if (System.currentTimeMillis() - lastMove > 180) break; // 播完了（句间停顿别拖）
                Thread.sleep(30);
            }
            return 0;
        } catch (Throwable th) {
            synchronized (LOCK) { lastError = "流式合成失败：" + th; }
            return 1;
        } finally {
            synchronized (LOCK) { if (track == t) track = null; }
            try { t.stop(); } catch (Exception ignored) {}
            t.release();
        }
    }

    /** 首音频打点：距本轮首句入队 + 本句合成耗时，写日志与诊断。 */
    private static void markFirstAudio(MainActivity a, String stage, long genT0) {
        long now = System.currentTimeMillis();
        boolean first;
        synchronized (LOCK) { first = !firstAudioDone; firstAudioDone = true; }
        if (first) {
            a.lastTtsMs = Math.max(0, now - enqueueAt);
            Tts.lat(a, stage + " 首音频(距首句入队)", a.lastTtsMs);
            a.h.post(() -> a.tick0());
        }
        Tts.lat(a, stage + " 本句首块", now - genT0);
    }

    private static AudioTrack newTrack(MainActivity a, int sr) {
        try {
            int minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
            AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder()
                    .setSampleRate(sr)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                // 小缓冲保首音频低延迟（约 0.25s），背压靠 write 阻塞。
                .setBufferSizeInBytes(Math.max(minBuf, sr / 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
            if (t.getState() != AudioTrack.STATE_INITIALIZED) { t.release(); return null; }
            // 降调：以 sr*deep 播放，音高降低、时长拉长（speedOf 已补偿语速）。
            try { t.setPlaybackRate(Math.round(sr * deepOf(a))); } catch (Exception ignored) {}
            return t;
        } catch (Exception e) { return null; }
    }

    private static boolean playSamples(MainActivity a, AudioTrack t, float[] samples,
                                       int sr, int myGen) {
        try {
            short[] buf = new short[4096];
            int i = 0;
            while (i < samples.length) {
                synchronized (LOCK) { if (myGen != gen) return true; }
                int n = Math.min(buf.length, samples.length - i);
                for (int j = 0; j < n; j++) {
                    float v = Math.max(-1f, Math.min(1f, samples[i + j]));
                    buf[j] = (short) (v * 32767f);
                }
                int w = t.write(buf, 0, n);
                if (w <= 0) { synchronized (LOCK) { return myGen != gen; } }
                i += w;
            }
            Thread.sleep(Math.min(3000L, samples.length * 1000L / sr / 4 + 300));
            return true;
        } catch (Exception e) { return false; }
    }

    /** true=播完或被正常打断；false=音频通道故障，调用方应把这句交回旧链。 */
    private static boolean play(MainActivity a, GeneratedAudio audio, int myGen) {
        float[] samples = audio.getSamples();
        int sr = audio.getSampleRate() > 0 ? audio.getSampleRate() : 22050;
        int minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack t = new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(new AudioFormat.Builder()
                .setSampleRate(sr)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(Math.max(minBuf, sr))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build();
        synchronized (LOCK) {
            if (myGen != gen) { t.release(); return true; }
            track = t;
        }
        a.lastTtsMs = Math.max(0, System.currentTimeMillis() - a.speakStart);
        a.h.post(() -> a.coreState("speaking"));
        try {
            if (t.getState() != AudioTrack.STATE_INITIALIZED)
                throw new Exception("音频通道初始化失败");
            t.play();
            short[] buf = new short[4096];
            int i = 0;
            while (i < samples.length) {
                synchronized (LOCK) { if (myGen != gen) break; }
                int n = Math.min(buf.length, samples.length - i);
                for (int j = 0; j < n; j++) {
                    float v = Math.max(-1f, Math.min(1f, samples[i + j]));
                    buf[j] = (short) (v * 32767f);
                }
                int w = t.write(buf, 0, n);
                if (w <= 0) { // 写入错误且不是被打断：报故障交回旧链，别假装播完
                    synchronized (LOCK) { if (myGen == gen) return false; }
                    break;
                }
                i += w; // write 可能只写进一部分，按实际写入推进，免得丢音节
            }
            // 等播完（或被打断）
            if (i >= samples.length) {
                long waitMs = (long) (samples.length * 1000L / sr) + 300;
                long end = System.currentTimeMillis() + waitMs;
                while (System.currentTimeMillis() < end) {
                    synchronized (LOCK) { if (myGen != gen) break; }
                    if (t.getPlaybackHeadPosition() >= samples.length) break;
                    Thread.sleep(120); // 播完检测降频，少唤醒CPU（已有+300ms余量）
                }
            }
            return true;
        } catch (Exception e) {
            synchronized (LOCK) { lastError = "播放失败：" + e; }
            return false;
        } finally {
            synchronized (LOCK) { if (track == t) track = null; }
            try { t.stop(); } catch (Exception ignored) {}
            t.release();
        }
    }

    private static void stopTrackLocked() {
        AudioTrack t = track; track = null;
        if (t != null) {
            try { t.pause(); t.flush(); } catch (Exception ignored) {}
            try { t.stop(); } catch (Exception ignored) {}
        }
    }

    /**
     * 离线整体失败：标记 broken，当前句（cur，可为 null）连同队列剩余一起
     * 交回旧兜底链并如实告知——当前句不能丢，丢了先生就少听一句话。
     */
    private static void failAll(MainActivity a, String cur, String why) {
        String rest;
        synchronized (LOCK) {
            broken = true; ready = false;
            StringBuilder sb = new StringBuilder();
            if (cur != null) sb.append(cur);
            String p; while ((p = QUEUE.poll()) != null) sb.append(p);
            rest = sb.toString();
            a.ttsQueue = 0;
        }
        a.h.post(() -> a.append("景兆", "（先生，内置离线语音没起来：" + why
                + "。已切回旧语音通道，刚才那句我重新念。设置里点试听可重新检测离线。）"));
        if (!rest.isEmpty()) Tts.speakLegacy(a, rest, true);
    }

    // ------------------------------------------------------------------ 初始化

    // synchronized：初始化只跑一份，避免两个 worker 同时复制模型/建引擎互相踩。
    private static synchronized boolean ensureEngine(MainActivity a) {
        synchronized (LOCK) {
            if (ready && engine != null) return true;
            initStarted = true;
            status = "正在加载内置模型…";
        }
        long t0 = System.currentTimeMillis();
        try {
            File dir = new File(a.getFilesDir(), "tts-fanchen");
            // 已完整提取过（标记文件+模型大小对）就跳过逐文件 size 检查，
            // 冷启动少开 17 个 asset；首次/不完整才走全量复制并落标记。
            File marker = new File(dir, ".extracted-v2");
            File modelFile = new File(dir, MODEL);
            File piperFile = new File(dir, PIPER_MODEL);
            if (!marker.isFile()
                    || ((!modelFile.isFile() || modelFile.length() < 10_000_000L)
                        && (!piperFile.isFile() || piperFile.length() < 10_000_000L))) {
                extractAssets(a.getAssets(), ASSET_DIR, dir);
                try { new FileOutputStream(marker).close(); } catch (Exception ignored) {}
            }
            // 本机放了 fanchen-C 高精度男声则优先；否则用 APK 内置的 Piper 中文男声
            boolean piper = !(modelFile.isFile() && modelFile.length() >= 10_000_000L);
            File model = piper ? piperFile : modelFile;
            if (!model.isFile() || model.length() < 10_000_000L)
                throw new Exception("模型文件不完整：" + model.length() + " 字节");
            synchronized (LOCK) { status = "正在加载内置模型…"; }
            OfflineTtsVitsModelConfig vits = new OfflineTtsVitsModelConfig();
            vits.setModel(model.getAbsolutePath());
            File lex = new File(dir, "lexicon.txt");
            vits.setLexicon(lex.isFile() ? lex.getAbsolutePath() : "");
            vits.setTokens(new File(dir, "tokens.txt").getAbsolutePath());
            File dict = new File(dir, "dict");
            vits.setDictDir(!piper && dict.isDirectory() ? dict.getAbsolutePath() : "");
            vits.setNoiseScale(0.667f);
            vits.setNoiseScaleW(0.8f);
            vits.setLengthScale(1.0f);
            OfflineTtsModelConfig mc = new OfflineTtsModelConfig();
            mc.setVits(vits);
            // 普通机 4 线程合成（A93 八核，首块延迟优先）；省电 1、低内存 2。
            mc.setNumThreads(OfflineAsr.powerSave(a) ? 1 : OfflineAsr.lowRam(a) ? 2 : 4);
            mc.setDebug(false);
            mc.setProvider("cpu");
            OfflineTtsConfig cfg = new OfflineTtsConfig();
            cfg.setModel(mc);
            StringBuilder fsts = new StringBuilder();
            for (String name : new String[]{"phone.fst", "date.fst", "number.fst", "new_heteronym.fst"}) {
                File f = new File(dir, name);
                if (f.isFile()) { if (fsts.length() > 0) fsts.append(','); fsts.append(f.getAbsolutePath()); }
            }
            cfg.setRuleFsts(fsts.toString());
            cfg.setMaxNumSentences(1);
            com.k2fsa.sherpa.onnx.OfflineTts e =
                new com.k2fsa.sherpa.onnx.OfflineTts(null, cfg);
            int sr = e.sampleRate();
            synchronized (LOCK) {
                engine = e; ready = true; broken = false;
                initMs = System.currentTimeMillis() - t0;
                status = "已就绪（采样率 " + sr + "Hz，发音人 " + e.numSpeakers() + " 个）";
            }
            return true;
        } catch (Throwable t) {
            synchronized (LOCK) {
                status = "加载失败：" + t;
                lastError = String.valueOf(t);
            }
            return false;
        }
    }

    public static void extractAssetsPublic(AssetManager am, String assetPath, File outDir) throws Exception {
        extractAssets(am, assetPath, outDir);
    }

    /** assets/tts 递归复制到内部存储；已存在且大小一致则跳过（断点续装友好）。 */
    private static void extractAssets(AssetManager am, String assetPath, File outDir) throws Exception {
        String[] children = am.list(assetPath);
        if (children == null || children.length == 0) {
            // 文件
            if (outDir.isFile()) {
                try (InputStream in = am.open(assetPath)) {
                    if (in.available() == outDir.length()) return;
                } catch (Exception ignored) {}
            }
            File parent = outDir.getParentFile();
            if (parent != null) parent.mkdirs();
            File tmp = new File(outDir.getAbsolutePath() + ".tmp");
            try (InputStream in = am.open(assetPath);
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16];
                int n; while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            if (!tmp.renameTo(outDir)) {
                // rename 失败则直接覆盖
                try (InputStream in = am.open(assetPath);
                     FileOutputStream out = new FileOutputStream(outDir)) {
                    byte[] buf = new byte[1 << 16];
                    int n; while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                tmp.delete();
            }
            return;
        }
        outDir.mkdirs();
        for (String c : children) extractAssets(am, assetPath + "/" + c, new File(outDir, c));
    }
}
