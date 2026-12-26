package com.zhaofan.hermes;

import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.util.Log;
import android.os.Build;
import android.os.PowerManager;
import android.speech.tts.TextToSpeech;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 景兆语音播报兜底（声音必响）。
 *
 * 策略链（speak 返回 true = 已接管播报，false = 集成方走原路）：
 *   1. 用户配了云音色（sp ttsBase+ttsKey）→ 本类流式云 TTS 优先（2.6）：
 *      Fish Audio /v1/tts（免费 s3-pro-free）/ MiniMax t2a_v2 / OpenAI 兼容 /audio/speech，均以 PCM
 *      边下边播，首音频目标 <1s；旧 a.cloudSpeak 是整句非流式（stream:false
 *      等整段 hex 回来才播）且会被离线模型抢先，真机首音频 12.1s 主因之一。
 *      原作者参数对齐（vizor-hermes-suite config 示例）：male-qn-jingying
 *      精英青年 + speech-2.8-turbo + speed 1.12 + pitch 0——旧版 pitch -2、
 *      speed 0.93 把声音压得又低又慢，正是「和博主不同」的来源之一；
 *      不克隆任何真人声音（博主本人声线不在仓库里，仓库只有系统音色 ID）；
 *      云失败自动落离线/旧链，
 *      不清用户配置。
 *   2. 未配云 → 内置离线 Fanchen（预热常驻+流式回调+降调，见 OfflineTts）；
 *   3. 本机 TTS 可用且中文包正常（a.ttsOk）→ 复用 a.tts；
 *   4. 本机不可用 / 缺中文包 / speak 返回 ERROR → 自动切免费在线 TTS
 *      （Google translate_tts 非官方接口，分句 ≤180 字，MediaPlayer 逐句播放，
 *        flush 语义 + a.cloudGen 世代打断）。在线也失败时明确 append 原因和出路，不静默。
 *
 * 开关：sp「freeTts」默认开；关掉后本机不可用时返回 false 交回原逻辑（pendingSpeak/报错）。
 * 注意：translate_tts 是非官方接口，无 SLA，可能限流/改版/被墙（国内需 VPN 节点），
 * 只作兜底通道，长期正道仍是下载中文语音包或配云音色。
 */
public class Tts {

    private static final String FREE_URL =
        "https://translate.google.com/translate_tts?ie=UTF-8&tl=zh-CN&client=tw-ob&q=";
    private static final String UA =
        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 "
        + "(KHTML, like Gecko) Chrome/120.0.6099.43 Mobile Safari/537.36";
    private static final int MAX_CHARS = 180;

    private static final Object LOCK = new Object();
    private static final ArrayDeque<String> QUEUE = new ArrayDeque<>();
    private static boolean workerRunning = false;   // 在线播报线程在跑
    private static int workerGen = -1;              // worker 当前认领的 cloudGen
    private static int flushGen = -1;               // 最近一次在线 flush 产生的 cloudGen（区分停止键的外部打断）
    private static MediaPlayer curMp = null;
    private static volatile HttpURLConnection curConn = null;
    private static boolean localBroken = false;     // 本机 speak 返回过 ERROR，本次运行内直走在线（test() 会复探）
    private static boolean switchNotified = false;  // 「已切在线」只提醒一次，本地恢复后重置
    private static boolean pendingSwitchNote = false;
    private static String lastChannel = "未播报";
    private static String lastError = "无";
    private static long lastFailNotifyAt = 0;

    // ---- 延迟打点（2.6）：Logcat tag HermesVoice + 诊断页最近 8 条 ----
    private static final ArrayDeque<String> LAT = new ArrayDeque<>();
    static void lat(MainActivity a, String stage, long ms) {
        String line = stage + " " + ms + "ms";
        Log.i("HermesVoice", line);
        synchronized (LOCK) {
            LAT.addLast(line);
            while (LAT.size() > 8) LAT.pollFirst();
        }
    }
    static String latDiag() {
        synchronized (LOCK) {
            if (LAT.isEmpty()) return "延迟打点：暂无（播报/识别后显示）";
            StringBuilder sb = new StringBuilder("延迟打点（最近）：");
            for (String l : LAT) sb.append("\n· ").append(l);
            return sb.toString();
        }
    }

    /**
     * 回复声音预热（开始聆听/回前台时调用）：配了云音色走流式云、无需离线模型
     * 常驻占内存；未配云则预热离线 TTS，先生说话期间并行加载。
     */
    public static void prewarmForReply(MainActivity a) {
        if (a == null) return;
        if (!cloudConfigured(a) && a.sp.getBoolean("offlineTts", true))
            OfflineTts.prewarm(a);
        // 2.8：原作者 warm() 同款——先生说话期间并行预热云 TTS 与大模型
        // 两条 HTTPS 连接的 TCP/TLS，首字/首音频不付冷握手（约 100-400ms）。
        warmTls(a, a.sp.getString("ttsBase", ""));
        warmTls(a, a.sp.getString("base", ""));
    }

    private static final java.util.HashMap<String, Long> WARMED = new java.util.HashMap<>();

    /** 轻量 GET 源站预热连接池（不带 key、不发业务请求）；同主机 45s 内只热一次。 */
    private static void warmTls(MainActivity a, String base) {
        if (base == null || base.trim().isEmpty()) return;
        final String origin;
        try {
            URL u = new URL(base.trim());
            if (!"https".equals(u.getProtocol()) && !"http".equals(u.getProtocol())) return;
            origin = u.getProtocol() + "://" + u.getHost()
                    + (u.getPort() > 0 ? ":" + u.getPort() : "") + "/";
        } catch (Exception e) { return; }
        synchronized (WARMED) {
            long now = System.currentTimeMillis();
            Long last = WARMED.get(origin);
            if (last != null && now - last < 45000L) return;
            WARMED.put(origin, now);
        }
        new Thread(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(origin).openConnection();
                c.setConnectTimeout(3000);
                c.setReadTimeout(3000);
                c.setRequestProperty("User-Agent", UA);
                c.getResponseCode();
                // 读掉少量响应体后关流，连接回池复用（disconnect 会废掉复用）。
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[1024];
                    int total = 0, n;
                    while (total < 8192 && (n = in.read(buf)) > 0) total += n;
                } catch (Exception ignored) {}
            } catch (Exception ignored) {
                // 预热失败无副作用：真请求时照常建连。
            }
        }, "hermes-tls-warm").start();
    }

    // ------------------------------------------------------------------ 接口

    /**
     * 接管播报。true=已接管（本机或在线免费，失败也会 append 说明）；
     * false=没接管，集成方走原 speakQueue（云音色已配置，或免费兜底被用户关掉且本机不可用）。
     */
    public static boolean speak(MainActivity a, String text, boolean flush) {
        return speakInternal(a, text, flush, false);
    }

    private static boolean speakInternal(MainActivity a, String text, boolean flush,
                                         boolean explicitTest) {
        if (a == null || text == null) return false;
        a.speakStart = System.currentTimeMillis();
        String clean = cleanForSpeech(text);
        if (clean.isEmpty()) return true; // 没什么可念的，算接管，避免原路再存 pendingSpeak
        // 生活安静闸（上课/睡觉/吃饭审计）：该静默时返回 true「已接管」，
        // 绝不返回 false——否则 MainActivity 会走云音色/本机原路照样出声，
        // 且各通道的 ensureVolume 还会把先生调到 0 的媒体音量强行拉到 1/3。
        // 文字回复 reply() 已经 append 在屏幕上，静默只是不出声，不丢内容。
        String quiet = quietReason(a, clean, explicitTest);
        if (quiet != null) {
            synchronized (LOCK) { lastChannel = "安静时段（未出声：" + quiet + "）"; }
            noteQuiet(a, quiet);
            return true;
        }
        applyVolumeCap(a, clean); // 时段音量上限（深夜放轻、音量为 0 时只轻抬并自动恢复）
        long routeT0 = System.currentTimeMillis();
        // 2.6：配了云音色（MiniMax/OpenAI 兼容）流式云优先——博主同款链路
        // （Speech 2.8 Turbo 流式首音频约 0.59s），离线模型只作兜底。
        // 旧版离线无条件抢先，云配置形同虚设，声音自然不像、还付冷启动。
        if (cloudUsable(a)) {
            enqueueCloud(a, clean, flush);
            synchronized (LOCK) { lastChannel = "云音色流式（" + cloudKind(a) + "）"; }
            lat(a, "TTS路由→云流式入队", System.currentTimeMillis() - routeT0);
            return true;
        }
        // 未配云：内置离线中文模型发声（预热常驻+流式回调）。
        if (a.sp.getBoolean("offlineTts", true) && OfflineTts.speak(a, clean, flush)) {
            synchronized (LOCK) { lastChannel = "内置离线（中文男声 · Piper/Fanchen）"; }
            lat(a, "TTS路由→离线入队", System.currentTimeMillis() - routeT0);
            return true;
        }
        return speakLegacy(a, clean, flush);
    }

    // ------------------------------------------------------------------ 生活安静闸
    // 管家分寸：先生正在跟我说话（5 分钟内互动过）就正常答，声音按时段放轻；
    // 不是先生刚喊的（主动关心/开机问候/异步结果回来），在深夜、上课、吃饭、
    // 息屏时只留文字，绝不突然出声。勿扰/静音/震动是先生亲手定的规矩，
    // 任何播报都尊重——除非戴着耳机，声音只进先生耳朵，不吵旁人。
    // 手动开关在 MainActivity.quietCmd：「我睡了」「上课了」「安静模式」「我在吃饭」
    // 「可以说话了」「关掉上课静音」。

    static final int REMIND_NORMAL = 0, REMIND_VIBE = 1, REMIND_SILENT = 2;

    private static int volRestoreTo = -1;   // 我们临时改音量前的原值，-1=没改过
    private static int volSetTo = -1;       // 我们设的值；先生中途改了就不跟他抢
    private static int volToken = 0;
    private static long capOverrideUntil = 0; // 先生手动改过音量后一段时间内不再压

    /** 现在不该出声的原因，null=可以出声。explicitTest=先生亲手点试听，只尊重硬规矩。 */
    static String quietReason(MainActivity a, String clean, boolean explicitTest) {
        try {
            if (headsetOn(a)) return null; // 耳机里说话不吵任何人，深夜/上课也照答
            long now = System.currentTimeMillis();
            if (a.sp.getLong("quietUntil", 0) > now) return "您让我先安静着";
            NotificationManager nm = (NotificationManager)
                    a.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && Build.VERSION.SDK_INT >= 23
                    && nm.getCurrentInterruptionFilter()
                            != NotificationManager.INTERRUPTION_FILTER_ALL)
                return "手机开着勿扰模式";
            AudioManager am = (AudioManager) a.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL)
                return am.getRingerMode() == AudioManager.RINGER_MODE_SILENT
                        ? "手机是静音" : "手机是震动模式";
            if (explicitTest) return null; // 亲手试听：时段规矩让路，硬规矩已在上面拦过
            boolean recent = now - a.sp.getLong("lastActive", 0) < 5 * 60000L;
            if (recent) return null; // 先生正跟我聊（吃饭时语音问答也算），正常答
            // 以下都是「不是先生刚喊的」：主动关心、开机问候、迟到的异步结果。
            PowerManager pm = (PowerManager) a.getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isInteractive()) return "手机息着屏，您可能在休息";
            if (isNight(now)) return "夜深了";
            if (scheduleQuiet(a, now)) return "日程上您这会儿在上课/开会";
            if (a.sp.getBoolean("quietClassHours", true) && isClassWindow(now))
                return "这个点多半在上课";
            if (a.sp.getLong("mealUntil", 0) > now) return "您在吃饭";
            if (isMealWindow(now) && isProactiveText(clean)) return "饭点，我不主动出声";
            return null;
        } catch (Exception e) {
            return null; // 判定本身出错时宁可出声，别把声音功能整体弄哑
        }
    }

    /** 主动关心的固定话术（MainActivity.proactiveTick / Agent.proactiveCheck）。 */
    private static boolean isProactiveText(String s) {
        return s.contains("没说话了") || s.contains("夜深了。我在这儿守着")
                || s.contains("今天有什么安排，我来记下") || s.contains("手机电量只剩")
                || s.contains("听起来有些累") || s.contains("慢慢说，发生了什么");
    }

    static boolean isNight(long at) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(at);
        int mins = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE);
        return mins >= 23 * 60 || mins < 6 * 60 + 30; // 23:00–06:30
    }

    /** 工作日上课时段（学生作息）：07:50–12:00、13:50–17:40。说「关掉上课静音」可关。 */
    static boolean isClassWindow(long at) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(at);
        int dow = c.get(java.util.Calendar.DAY_OF_WEEK);
        if (dow == java.util.Calendar.SATURDAY || dow == java.util.Calendar.SUNDAY) return false;
        int mins = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE);
        return (mins >= 470 && mins < 720) || (mins >= 830 && mins < 1060);
    }

    static boolean isMealWindow(long at) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(at);
        int mins = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE);
        return (mins >= 680 && mins < 760) || (mins >= 1040 && mins < 1120); // 11:20–12:40 / 17:20–18:40
    }

    /** 日程里正进行的上课/考试/自习/会议（开始前 5 分钟到开始后 60 分钟）。 */
    private static boolean scheduleQuiet(MainActivity a, long now) {
        try {
            JSONArray arr = new JSONArray(a.sp.getString("schedules", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                long at = o.optLong("at");
                if (now < at - 5 * 60000L || now > at + 60 * 60000L) continue;
                String t = o.optString("title");
                if (t.contains("下课") || t.contains("课间") || t.contains("放学")) continue;
                if (t.contains("课") || t.contains("考试") || t.contains("自习")
                        || t.contains("会议") || t.contains("上课")) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    static boolean headsetOn(Context c) {
        try {
            AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            if (Build.VERSION.SDK_INT >= 23) {
                for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                    int t = d.getType();
                    if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                            || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                            || t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                            || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                            || t == AudioDeviceInfo.TYPE_USB_HEADSET
                            || (Build.VERSION.SDK_INT >= 31 && t == 26)) // TYPE_BLE_HEADSET
                        return true;
                }
                return false;
            }
            return am.isWiredHeadsetOn() || am.isBluetoothA2dpOn();
        } catch (Exception e) { return false; }
    }

    /** 静默时在聊天区留一句说明（同原因 15 分钟只说一次），免得先生以为我哑了。 */
    private static void noteQuiet(MainActivity a, String reason) {
        long now = System.currentTimeMillis();
        if (reason.equals(a.sp.getString("quietNoteReason", ""))
                && now - a.sp.getLong("quietNoteAt", 0) < 15 * 60000L) return;
        a.sp.edit().putString("quietNoteReason", reason).putLong("quietNoteAt", now).apply();
        a.h.post(() -> a.append("景兆", "（先生，" + reason
                + "，我先不出声，话都在上面。想让我出声，关掉勿扰/静音，或说「可以说话了」。）"));
    }

    /** 时段音量上限：深夜 30%、清晨/临睡 50%、吃饭模式 70%，其余不压。 */
    private static float volumeCapFrac(MainActivity a) {
        long now = System.currentTimeMillis();
        if (isNight(now)) return 0.30f;
        java.util.Calendar c = java.util.Calendar.getInstance();
        int mins = c.get(java.util.Calendar.HOUR_OF_DAY) * 60 + c.get(java.util.Calendar.MINUTE);
        if (mins >= 22 * 60 || mins < 7 * 60 + 30) return 0.50f;
        if (a.sp.getLong("mealUntil", 0) > now) return 0.70f;
        return 1f;
    }

    /**
     * 播报前把媒体音量压到时段上限，播完自动恢复先生原来的音量。
     * 音量为 0 时只轻抬到 25%（先生的 ensureVolume 本会拉到 1/3，深夜太响），
     * 且恢复回 0，不给下一个视频埋雷。先生中途手动改音量则放弃恢复并停压半小时。
     * 三条通道（离线/云/本机/在线）共用 STREAM_MUSIC，一处处理全覆盖。
     */
    private static void applyVolumeCap(MainActivity a, String clean) {
        try {
            AudioManager am = (AudioManager) a.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            // 戴耳机声音只进先生耳朵，不压音量；仅音量为 0 时轻抬，免得耳机里突然炸响。
            float frac = headsetOn(a) ? 1f : volumeCapFrac(a);
            int cap = Math.max(1, Math.round(max * frac));
            int target = cur > cap ? cap : (cur == 0 ? Math.max(1, Math.min(cap, max / 4)) : cur);
            if (target == cur && volRestoreTo < 0) return; // 音量本就合适，不动先生的设置
            long now = System.currentTimeMillis();
            if (now < capOverrideUntil) return;
            if (volRestoreTo >= 0 && cur != volSetTo) { // 先生手动改过：听他的
                volRestoreTo = -1; volSetTo = -1; capOverrideUntil = now + 30 * 60000L;
                return;
            }
            if (volRestoreTo < 0) volRestoreTo = cur;
            if (target != cur) am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
            volSetTo = target;
            final int token = ++volToken;
            long estMs = Math.min(120000L, Math.max(4000L, clean.length() * 1000L / 4 + 3000L));
            a.h.postDelayed(() -> {
                if (token != volToken || volRestoreTo < 0) return;
                try {
                    AudioManager am2 = (AudioManager) a.getSystemService(Context.AUDIO_SERVICE);
                    if (am2 != null
                            && am2.getStreamVolume(AudioManager.STREAM_MUSIC) == volSetTo)
                        am2.setStreamVolume(AudioManager.STREAM_MUSIC, volRestoreTo, 0);
                    else capOverrideUntil = System.currentTimeMillis() + 30 * 60000L;
                } catch (Exception ignored) {}
                volRestoreTo = -1; volSetTo = -1;
            }, estMs);
        } catch (Exception ignored) {}
    }

    /**
     * 提醒该怎么响（ReminderReceiver 触发时用）：
     * 深夜静默（吃药/闹钟类紧急的只震动）、上课/饭点/震动模式只震动不响铃、
     * 勿扰/静音/手动安静一律静默，其余白天正常提示音。
     * at 在未来时只能按时段预判，勿扰/静音以触发那一刻为准。
     */
    static int reminderMode(Context c, long at, boolean urgent) {
        SharedPreferences sp = c.getSharedPreferences("hermes", Context.MODE_PRIVATE);
        boolean nowish = Math.abs(at - System.currentTimeMillis()) < 60000L;
        if (nowish) {
            if (sp.getLong("quietUntil", 0) > at) return REMIND_SILENT;
            try {
                NotificationManager nm = (NotificationManager)
                        c.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null && Build.VERSION.SDK_INT >= 23
                        && nm.getCurrentInterruptionFilter()
                                != NotificationManager.INTERRUPTION_FILTER_ALL)
                    return REMIND_SILENT;
                AudioManager am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
                if (am != null) {
                    if (am.getRingerMode() == AudioManager.RINGER_MODE_SILENT)
                        return REMIND_SILENT;
                    if (am.getRingerMode() == AudioManager.RINGER_MODE_VIBRATE)
                        return REMIND_VIBE;
                }
            } catch (Exception ignored) {}
        }
        java.util.Calendar cal = java.util.Calendar.getInstance();
        cal.setTimeInMillis(at);
        int mins = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE);
        if (mins >= 23 * 60 || mins < 7 * 60) return urgent ? REMIND_VIBE : REMIND_SILENT;
        if (sp.getLong("mealUntil", 0) > at) return REMIND_VIBE;
        if (sp.getBoolean("quietClassHours", true) && isClassWindow(at)) return REMIND_VIBE;
        if (isMealWindow(at)) return REMIND_VIBE;
        return REMIND_NORMAL;
    }

    static String reminderModeText(int mode) {
        switch (mode) {
            case REMIND_SILENT: return "只发静默通知，不出声、不震动";
            case REMIND_VIBE: return "只震动、不响铃";
            default: return "发通知并有提示音";
        }
    }

    /**
     * 念之前先洗文本：链接不念、markdown 只留文字、表情符号不念、
     * 代码块不念（念代码对先生没用，还拖时长），多余空白合并。
     */
    static String cleanForSpeech(String text) {
        String s = text;
        s = s.replaceAll("(?s)```.*?```", "。");              // 代码块整段跳过
        s = s.replaceAll("!\\[[^]]*]\\([^)]*\\)", "");        // markdown 图片
        s = s.replaceAll("\\[([^]]+)]\\([^)]*\\)", "$1");     // markdown 链接只留文字
        s = s.replaceAll("https?://\\S+", "");                // 裸链接
        s = s.replaceAll("[#*>`_~|]", "");                    // markdown 符号
        s = s.replaceAll("(?m)^\\s*(\\d+)[.．]\\s+", "$1、"); // 列表编号念「1、」不念「1点」
        s = s.replaceAll("(?:~|/(?:home|sdcard|storage|data|tmp|usr|etc))(?:/[\\w.\\-]+)+", "");          // 本地路径不念（原作者清洗同款）
        s = s.replaceAll("([。！？])\\1+", "$1");               // 重复句末标点合并，停顿不拖沓
        s = s.replaceAll("[\\uD83C-\\uD83E][\\uDC00-\\uDFFF]", ""); // 表情符号（代理对）
        s = s.replaceAll("[\\u2600-\\u27BF\\uFE0F]", "");      // 杂项符号/变体选择符
        s = s.replaceAll("[ \\t]+", " ").replaceAll("\\n{2,}", "\n").trim();
        return s;
    }

    /** 停在线免费+云流式的残余播放（离线 flush/开始聆听时防叠声、防回声）。 */
    static void stopOnline(MainActivity a) {
        if (a == null) return;
        interruptOnline(a);
        stopCloud(a);
    }

    /** 旧兜底链：云流式/本机/在线免费。 */
    static boolean speakLegacy(MainActivity a, String clean, boolean flush) {
        return speakLegacy(a, clean, flush, true);
    }

    private static boolean speakLegacy(MainActivity a, String clean, boolean flush,
                                       boolean allowCloud) {
        if (flush) OfflineTts.stop();
        if (allowCloud && cloudConfigured(a)) { enqueueCloud(a, clean, flush); return true; }

        boolean free = freeEnabled(a);
        boolean localUsable = a.ttsOk && a.tts != null && (!localBroken || !free);

        // 流式追加时在线队列还没念完：继续排在线，避免和本机声音叠在一起乱序
        if (!flush && free && onlineActive()) {
            enqueueOnline(a, clean, false);
            return true;
        }
        if (localUsable) return speakLocal(a, clean, flush, free);
        if (!free) return false; // 用户关了兜底：交回原逻辑（pendingSpeak / 报错提示）
        pendingSwitchNote = !switchNotified;
        enqueueOnline(a, clean, flush);
        return true;
    }

    /** 语音诊断：引擎名 / 中文包状态 / 当前播报通道 / 上次错误。 */
    public static String diag(MainActivity a) {
        if (a == null) return "语音诊断：无界面实例";
        String engine = "无";
        String zhPack;
        if (a.tts == null) {
            zhPack = "引擎未创建";
        } else {
            try {
                String e = a.tts.getDefaultEngine();
                if (e != null && !e.isEmpty()) engine = e;
            } catch (Exception ignored) {}
            if (a.ttsOk) {
                zhPack = "中文语音包正常";
            } else {
                int r = Integer.MIN_VALUE;
                try { r = a.tts.isLanguageAvailable(Locale.SIMPLIFIED_CHINESE); }
                catch (Exception ignored) {}
                if (r == TextToSpeech.LANG_MISSING_DATA) zhPack = "缺中文语音包（需下载）";
                else if (r == TextToSpeech.LANG_NOT_SUPPORTED) zhPack = "引擎不支持中文（需换引擎/下语音包）";
                else zhPack = "本机不可用";
                zhPack += "（" + a.ttsDiag + "）";
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(OfflineTts.diag()).append("\n");
        sb.append("内置离线开关：").append(a.sp.getBoolean("offlineTts", true) ? "开（默认发声）" : "关").append("\n");
        sb.append("系统语音引擎：").append(engine).append("\n");
        sb.append("中文语音包：").append(zhPack).append("\n");
        sb.append("当前播报通道：").append(channelOf(a));
        synchronized (LOCK) {
            if (workerRunning || !QUEUE.isEmpty())
                sb.append("（在线队列剩 ").append(QUEUE.size()).append(" 句）");
            sb.append("\n上次播报：").append(lastChannel);
            sb.append("\n上次错误：").append(lastError);
        }
        sb.append("\n免费在线兜底：").append(freeEnabled(a) ? "开" : "关（sp freeTts）");
        sb.append("\n云音色：").append(cloudConfigured(a)
                ? "已配置（" + cloudKind(a) + " 流式优先，模型 "
                  + cloudModel(a) + "，音色 "
                  + cloudVoice(a) + "，speed " + cloudSpeed(a) + "，pitch " + cloudPitch(a) + "）"
                : "未配置（设置里填 Fish Audio / MiniMax 地址+key 后流式优先）");
        if (cloudConfigured(a) && System.currentTimeMillis() < cloudBackoffUntil) {
            sb.append("\n云通道退避：").append(Math.max(1, (cloudBackoffUntil - System.currentTimeMillis() + 999) / 1000))
              .append(" 秒内直接走本地语音（上次失败：").append(cloudBackoffReason).append("）");
        }
        sb.append("\n").append(latDiag());
        String quiet = quietReason(a, "", true);
        sb.append("\n安静判定：").append(quiet == null
                ? "现在可以出声（时段音量上限 " + Math.round(volumeCapFrac(a) * 100) + "%）"
                : "现在不出声（" + quiet + "），文字照常显示");
        if (localBroken) sb.append("\n本机引擎本次运行报过错，已自动绕开（点试听可复探）");
        return sb.toString();
    }

    /** 云语音连通性自检：只做 DNS 解析 + TCP 连接，不调用合成接口、不消耗额度。 */
    public static void testCloud(final MainActivity a, final String baseOverride) {
        if (a == null) return;
        new Thread(() -> {
            String base = (baseOverride == null || baseOverride.trim().isEmpty())
                    ? a.sp.getString("ttsBase", "") : baseOverride.trim();
            String msg;
            long t0 = System.currentTimeMillis();
            try {
                if (base.isEmpty()) throw new Exception("云语音地址为空（先生成/填入地址）");
                URL u = new URL(base.contains("://") ? base : "https://" + base);
                String host = u.getHost();
                int port = u.getPort() > 0 ? u.getPort()
                        : ("https".equalsIgnoreCase(u.getProtocol()) ? 443 : 80);
                java.net.InetAddress[] addrs = java.net.InetAddress.getAllByName(host);
                String ip = addrs.length > 0 ? addrs[0].getHostAddress() : "?";
                java.net.Socket s = new java.net.Socket();
                try { s.connect(new java.net.InetSocketAddress(host, port), 4500); }
                finally { try { s.close(); } catch (Exception ignored) {} }
                msg = "云语音地址可连通：" + host + " → " + ip + "，" + (System.currentTimeMillis() - t0)
                        + "ms。若合成仍失败，看设置底部的语音诊断（HTTP 错误码）。";
                resetCloudBackoff();
            } catch (Throwable th) {
                String why;
                if (th instanceof java.net.SocketTimeoutException)
                    why = "连接超时（域名可能被 DNS 污染或网络不通；换网络/开代理，或把地址换成可用的中转）";
                else if (th instanceof java.net.UnknownHostException)
                    why = "域名解析失败（检查地址是否写对/DNS 是否正常）";
                else if (th instanceof java.net.ConnectException)
                    why = "连接被拒绝或被阻断（换网络/开代理，或换可用中转地址）";
                else why = String.valueOf(th.getMessage());
                msg = "云语音地址不通：" + (base.isEmpty() ? "（未填地址）" : base) + " → " + why;
            }
            final String out = msg;
            a.h.post(() -> {
                try { android.widget.Toast.makeText(a, out, android.widget.Toast.LENGTH_LONG).show(); } catch (Exception ignored) {}
                a.append("景兆", out);
            });
        }, "hermes-cloud-test").start();
    }

    /** 试听一句并在聊天区报告实际通道；顺带复探本机引擎（清 localBroken）。 */
    public static void test(MainActivity a) {
        if (a == null) return;
        synchronized (LOCK) { localBroken = false; lastFailNotifyAt = 0; }
        OfflineTts.resetBroken(); // 试听顺带复探离线，之前失败停用的也给一次机会
        OfflineAsr.resetBroken();
        String ch = channelOf(a);
        a.append("景兆", "试听中，先生。当前通道：" + ch + "。\n" + diag(a));
        String line;
        if (ch.startsWith("云音色")) line = "先生，我在。这是云端流式声音，低沉稳重，第一句很快就到。";
        else if (ch.startsWith("内置离线")) line = "先生，我在。这是内置离线声音，不用联网也能说话。";
        else if (ch.startsWith("本机")) line = "先生，我在。当前用的是本机声音。";
        else if (ch.startsWith("在线免费")) line = "先生，我在。当前用的是在线免费声音。";
        else {
            a.append("景兆", "（先生，现在没有可用声音通道：本机缺中文语音包，免费在线兜底又被关掉了。"
                + "请点设置里的「下载中文语音包 / 语音设置」装中文包，或把免费兜底打开。）");
            return;
        }
        // 试听是先生亲手点的：时段规矩让路，但勿扰/静音/手动安静仍尊重并说明，
        // 不然在教室点试听突然出声、或静默了先生还以为声音坏了。
        String quiet = quietReason(a, line, true);
        if (quiet != null) {
            a.append("景兆", "（先生，现在" + quiet + "，我先不出声，试听也一样。"
                    + "关掉勿扰/静音、或说「可以说话了」，再点试听我就出声。）");
            return;
        }
        if (!speakInternal(a, line, true, true)) {
            a.append("景兆", "（先生，试听没接上：" + diag(a).replace("\n", "；") + "）");
        }
    }

    // ------------------------------------------------------------------ 策略判断

    private static boolean cloudConfigured(MainActivity a) {
        return !a.sp.getString("ttsBase", "").isEmpty()
            && !a.sp.getString("ttsKey", "").isEmpty();
    }
    // 云通道刚失败（多为网络不通/超时）：60 秒内直接走本地，避免每句话都干等超时。
    private static volatile long cloudBackoffUntil = 0;
    private static volatile String cloudBackoffReason = "";
    public static void resetCloudBackoff() {
        cloudBackoffUntil = 0; cloudBackoffReason = "";
    }
    private static boolean cloudUsable(MainActivity a) {
        return cloudConfigured(a) && System.currentTimeMillis() >= cloudBackoffUntil;
    }

    private static boolean freeEnabled(MainActivity a) {
        return a.sp.getBoolean("freeTts", true);
    }

    private static boolean onlineActive() {
        synchronized (LOCK) { return workerRunning || !QUEUE.isEmpty(); }
    }

    /** 现在 speak() 会走哪条通道（与 speak 的判断保持一致）。 */
    private static String channelOf(MainActivity a) {
        if (cloudUsable(a)) return "云音色流式（" + cloudKind(a) + "）";
        // 离线开关开着但已失败停用时，实际走的是旧链，诊断不能还报离线。
        if (a.sp.getBoolean("offlineTts", true) && !OfflineTts.isBroken())
            return "内置离线（Fanchen 中文男声·降调）";
        boolean free = freeEnabled(a);
        if (free && onlineActive()) return "在线免费（Google translate_tts）";
        boolean broken;
        synchronized (LOCK) { broken = localBroken; }
        if (a.ttsOk && a.tts != null && (!broken || !free)) return "本机";
        if (free) return "在线免费（Google translate_tts，本机不可用时兜底）";
        return "无可用通道";
    }

    // ------------------------------------------------------------------ 本机通道（同原 speakQueue）

    private static boolean speakLocal(MainActivity a, String clean, boolean flush, boolean free) {
        if (flush) interruptOnline(a); // 打断在线/云的残余播放，避免叠声
        float pf = 1f, rf = 1f;
        String emo = a.emotion == null ? "平静" : a.emotion;
        switch (emo) {
            case "开心": pf = 1.05f; rf = 1.05f; break;
            case "低落": pf = 0.92f; rf = 0.88f; break;
            case "焦虑": pf = 0.95f; rf = 0.90f; break;
            case "疲惫": pf = 0.90f; rf = 0.85f; break;
            case "专注": pf = 0.98f; rf = 0.95f; break;
            default: break;
        }
        try {
            // 低沉稳重但不发闷：默认 pitch 0.88、rate 0.96（旧版 0.82×0.94≈0.77
            // 压得过低、和精英青年声线差得更远）；滑杆仍是相对控制。
            a.tts.setPitch(clamp(a.sp.getFloat("pitch", 0.88f) * pf));
            a.tts.setSpeechRate(clamp(a.sp.getFloat("rate", 0.96f) * rf));
        } catch (Exception ignored) {}
        a.ensureVolume();
        if (flush) { a.ttsQueue = 0; a.pendingSpeak = null; }
        int mode = flush ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
        boolean anyError = false;
        // 长句也切到 ≤180 字：部分引擎对超长 utterance 会截断或直接报错。
        for (String part : splitForFree(clean)) {
            if (part.trim().isEmpty()) continue;
            int r;
            try { r = a.tts.speak(part.trim(), mode, null, "hermes" + System.nanoTime()); }
            catch (Exception e) { r = TextToSpeech.ERROR; }
            mode = TextToSpeech.QUEUE_ADD;
            if (r == TextToSpeech.ERROR) { anyError = true; break; }
            a.ttsQueue++; // 只数真正排进去的，报错那句不虚增队列计数
        }
        if (!anyError) {
            synchronized (LOCK) { lastChannel = "本机"; switchNotified = false; }
            return true;
        }
        // 本机播报 ERROR：免费兜底开着就整句切在线重念（enqueue 阶段报错，尚未出声，不会重复）
        synchronized (LOCK) {
            lastError = "本机语音合成返回 ERROR（" + a.ttsDiag + "）";
            if (free) localBroken = true;
        }
        if (!free) {
            a.h.post(() -> a.append("景兆", "（先生，语音合成返回错误：" + a.ttsDiag + "）"));
            return true;
        }
        try { a.tts.stop(); } catch (Exception ignored) {}
        pendingSwitchNote = !switchNotified;
        enqueueOnline(a, clean, true);
        return true;
    }

    private static float clamp(float v) { return Math.max(0.5f, Math.min(1.8f, v)); }

    /** flush 到本机时打断在线/云播放：bump 世代 + 清队列 + 停当前 MediaPlayer/请求。 */
    private static void interruptOnline(MainActivity a) {
        MediaPlayer mp;
        synchronized (LOCK) {
            a.cloudGen++;
            QUEUE.clear();
            mp = curMp;
        }
        stopPlayer(mp);
        disconnectCur();
    }

    // ------------------------------------------------------------------ 在线免费通道

    private static void enqueueOnline(MainActivity a, String clean, boolean flush) {
        List<String> parts = splitFirstShort(clean);
        if (parts.isEmpty()) return;
        a.ensureVolume();
        MediaPlayer mpToStop = null;
        boolean startWorker = false;
        synchronized (LOCK) {
            if (flush) {
                a.cloudGen++;
                flushGen = a.cloudGen; // 标记这次世代变化是我们 flush 的，worker 认领新队列
                QUEUE.clear();
                mpToStop = curMp;
                a.pendingSpeak = null;
                a.ttsQueue = 0;
            } else if (workerRunning && workerGen != a.cloudGen && flushGen != a.cloudGen) {
                // 停止键/云播报刚打断过，旧队列已作废；新句认领当前世代，别被 worker 清掉
                QUEUE.clear();
                flushGen = a.cloudGen;
            }
            QUEUE.addAll(parts);
            a.ttsQueue += parts.size();
            if (!workerRunning) {
                workerRunning = true;
                workerGen = a.cloudGen;
                startWorker = true;
            }
        }
        if (flush) {
            stopPlayer(mpToStop); disconnectCur();
            if (a.tts != null) try { a.tts.stop(); } catch (Exception ignored) {}
        }
        if (startWorker) new Thread(() -> onlineWorker(a), "hermes-free-tts").start();
    }

    /**
     * 逐句取音频逐句播；播放当前句时预取下一句，减小句间停顿。
     * 世代检查：a.cloudGen 被外部 bump（停止键/云播报/本机 flush）→ 清队列退出；
     * 被我们自己的 flush bump（flushGen 标记）→ 丢弃旧句，认领新队列继续。
     */
    private static void onlineWorker(MainActivity a) {
        int myGen;
        synchronized (LOCK) { myGen = workerGen; }
        String nextPart = null;
        byte[] nextAudio = null;
        int nextGen = -1;
        Exception pendingErr = null;
        try {
            while (true) {
                int g0 = checkGen(a, myGen);
                if (g0 < 0) return; // 被外部打断，队列已清
                if (nextPart != null && nextGen != g0) { nextPart = null; nextAudio = null; }
                myGen = g0;
                String part;
                byte[] audio;
                if (nextPart != null) {
                    part = nextPart; audio = nextAudio;
                    nextPart = null; nextAudio = null;
                } else {
                    synchronized (LOCK) { part = QUEUE.poll(); }
                    if (part == null) return; // 念完了
                    try { audio = fetchFree(a, part, myGen); }
                    catch (Exception e) {
                        if (checkGen(a, myGen) < 0) return;
                        if (genChangedByFlush(a, myGen)) continue; // 旧句作废，念新队列
                        throw e;
                    }
                }
                int g = checkGen(a, myGen);
                if (g < 0) return;
                if (g != myGen) { myGen = g; continue; } // flush 换了内容，丢弃手上这句
                File f = new File(a.getCacheDir(), "freetts" + System.nanoTime() + ".mp3");
                MediaPlayer mp = new MediaPlayer();
                try {
                    FileOutputStream o = new FileOutputStream(f);
                    o.write(audio); o.close();
                    mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
                    mp.setDataSource(f.getAbsolutePath());
                    mp.prepare();
                    synchronized (LOCK) { curMp = mp; lastChannel = "在线免费（Google translate_tts）"; }
                    a.lastTtsMs = Math.max(0, System.currentTimeMillis() - a.speakStart);
                    mp.start();
                    if (pendingSwitchNote) {
                        pendingSwitchNote = false;
                        synchronized (LOCK) { switchNotified = true; }
                        a.h.post(() -> a.append("景兆",
                            "（先生，本机语音不可用，我已自动切到在线免费语音。下载中文语音包后可切回本机。）"));
                    }
                    // 播放期间预取下一句
                    synchronized (LOCK) { nextPart = QUEUE.poll(); }
                    nextGen = myGen;
                    if (nextPart != null) {
                        try { nextAudio = fetchFree(a, nextPart, myGen); }
                        catch (Exception e) { pendingErr = e; nextPart = null; nextAudio = null; }
                    }
                    while (mp.isPlaying()) {
                        if (checkGen(a, myGen) < 0) { stopPlayer(mp); return; }
                        Thread.sleep(100);
                    }
                } finally {
                    synchronized (LOCK) { if (curMp == mp) curMp = null; }
                    try { mp.release(); } catch (Exception ignored) {}
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                    if (a.ttsQueue > 0) a.ttsQueue--;
                }
                if (pendingErr != null) {
                    Exception e = pendingErr; pendingErr = null;
                    int g2 = checkGen(a, myGen);
                    if (g2 < 0) return;
                    if (g2 != myGen) { myGen = g2; continue; } // 已 flush 换内容，旧错误不报
                    throw e;
                }
            }
        } catch (Exception e) {
            // 在线也失败：清队列，明确告知原因+出路，绝不静默
            synchronized (LOCK) {
                QUEUE.clear();
                a.ttsQueue = 0;
                lastError = "在线免费语音失败：" + describe(e);
                lastChannel = "在线免费（失败）";
            }
            pendingSwitchNote = false;
            long now = System.currentTimeMillis();
            boolean notify;
            synchronized (LOCK) {
                notify = now - lastFailNotifyAt > 15000;
                if (notify) lastFailNotifyAt = now;
            }
            if (notify) {
                final String msg = "（先生，在线免费语音没接通：" + describe(e)
                    + "。请确认 VPN 节点已连接（Google 语音国内直连不通）；"
                    + "或下载中文语音包走本机：设置里点「下载中文语音包 / 语音设置」。"
                    + "文字回复在上面，不受影响。）";
                a.h.post(() -> a.append("景兆", msg));
            }
        } finally {
            synchronized (LOCK) { workerRunning = false; workerGen = -1; }
        }
    }

    /**
     * 世代核对。返回当前应认领的世代；-1 = 被外部打断（停止键/云/本机 flush），已清队列应退出。
     * 返回值 != myGen 表示被自己的 flush 换了内容，手上旧句应丢弃。
     */
    private static int checkGen(MainActivity a, int myGen) {
        synchronized (LOCK) {
            if (a.cloudGen == myGen) return myGen;
            if (a.cloudGen == flushGen) { workerGen = flushGen; return flushGen; }
            QUEUE.clear();
            return -1;
        }
    }

    private static boolean genChangedByFlush(MainActivity a, int myGen) {
        synchronized (LOCK) { return a.cloudGen != myGen && a.cloudGen == flushGen; }
    }

    private static void stopPlayer(MediaPlayer mp) {
        if (mp == null) return;
        try { if (mp.isPlaying()) mp.stop(); } catch (Exception ignored) {}
    }

    private static void disconnectCur() {
        HttpURLConnection c = curConn;
        if (c != null) try { c.disconnect(); } catch (Exception ignored) {}
    }

    /** 拉一句免费在线 TTS 的 mp3。网络类错误自动重试一次；HTTP 错误/非音频直接抛。 */
    private static byte[] fetchFree(MainActivity a, String part, int gen) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            HttpURLConnection c = null;
            try {
                String url = FREE_URL + URLEncoder.encode(part, "UTF-8");
                c = (HttpURLConnection) new URL(url).openConnection();
                curConn = c;
                c.setRequestMethod("GET");
                c.setConnectTimeout(5000);
                c.setReadTimeout(10000);
                c.setRequestProperty("User-Agent", UA);
                c.setRequestProperty("Accept", "audio/mpeg,audio/*;q=0.9,*/*;q=0.8");
                c.setRequestProperty("Referer", "https://translate.google.com/");
                int code = c.getResponseCode();
                if (code != 200) throw new HttpStatusException(code);
                byte[] audio;
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                    audio = o.toByteArray();
                }
                if (!looksLikeMp3(audio))
                    throw new Exception("接口返回的不是音频（可能被限流或拦截，"
                        + audio.length + " 字节）");
                return audio;
            } catch (HttpStatusException e) {
                throw e;
            } catch (Exception e) {
                last = e;
                if (a.cloudGen != gen) throw e; // 已被 flush/停止打断，别重试旧句
                if (attempt == 0) {
                    try { Thread.sleep(250); } catch (InterruptedException ie) { throw e; }
                }
            } finally {
                if (curConn == c) curConn = null;
                if (c != null) try { c.disconnect(); } catch (Exception ignored) {}
            }
        }
        throw last != null ? last : new Exception("未知网络错误");
    }

    private static boolean looksLikeMp3(byte[] b) {
        if (b == null || b.length < 500) return false;
        if (b[0] == 'I' && b[1] == 'D' && b[2] == '3') return true; // ID3 头
        return (b[0] & 0xFF) == 0xFF && (b[1] & 0xE0) == 0xE0;       // MP3 帧同步
    }

    private static class HttpStatusException extends Exception {
        final int code;
        HttpStatusException(int code) { super("HTTP " + code); this.code = code; }
    }

    /** 把异常翻成先生能照着做的话。 */
    private static String describe(Exception e) {
        if (e instanceof HttpStatusException) {
            int code = ((HttpStatusException) e).code;
            if (code == 403 || code == 429)
                return "免费接口拒绝/限流（HTTP " + code + "，非官方接口的常见毛病，稍后再试）";
            return "免费接口返回 HTTP " + code;
        }
        if (e instanceof UnknownHostException)
            return "连不上 Google 语音（域名解析失败，多半 VPN 没开或节点不通）";
        if (e instanceof SocketTimeoutException)
            return "连接 Google 语音超时（多半 VPN 没开或节点太慢）";
        if (e instanceof ConnectException)
            return "连接 Google 语音被拒/不通（多半 VPN 没开）";
        if (e instanceof javax.net.ssl.SSLException)
            return "和 Google 语音的安全连接没谈拢（多半节点被拦截，换个节点试试）";
        if (e instanceof java.io.EOFException || e instanceof java.net.SocketException)
            return "连接中途断了（网络不稳或节点掉线）";
        String m = e.getMessage();
        return m != null && !m.isEmpty() && !"null".equals(m) ? m
                : "未知错误（" + e.getClass().getSimpleName() + "）";
    }

    // ------------------------------------------------------------------ 云流式通道（2.6）
    // MiniMax t2a_v2（stream:true + PCM hex 分块）/ OpenAI 兼容 /audio/speech
    // （response_format:pcm 原始流）统一成 PCM16 单声道边下边播：
    // producer 线程逐句拉流、跨句预取进有界队列，consumer 线程写 AudioTrack。
    // 首块音频到达即出声，不等整句/整段合成。世代语义与在线免费通道一致：
    // 自己的 flush 认领新队列，外部 bump（停止键 interruptAll）立即停。
    // 失败（且本轮还没出过声）落回离线/旧链重念剩余文本，不清用户云配置；
    // 已出过声的句子不重念，防重复。默认原作者参数（见 cloudSpeed/cloudPitch），不克隆真人。

    private static final ArrayDeque<String> CLOUD_Q = new ArrayDeque<>();
    private static boolean cloudWorkerRunning = false;
    private static int cloudWorkerGen = -1;
    private static int cloudFlushGen = -1;
    private static volatile HttpURLConnection cloudConn = null;
    private static volatile AudioTrack cloudTrack = null;
    private static volatile MediaPlayer cloudMp = null;
    private static long cloudEnqueueAt = 0;
    private static boolean cloudFirstDone = true;
    private static boolean cloudPcmBroken = false; // 中转站不支持 pcm 时本轮改 mp3 整句

    private static boolean isMiniMax(MainActivity a) {
        return a.sp.getString("ttsBase", "").contains("minimax");
    }
    /** Fish Audio 云语音（/v1/tts，免费模型 s3-pro-free，自然度高）。 */
    private static boolean isFish(MainActivity a) {
        String b = a.sp.getString("ttsBase", "");
        return b.contains("fish.audio") || b.contains("fish.ai");
    }
    private static String cloudKind(MainActivity a) {
        return isFish(a) ? "Fish Audio" : isMiniMax(a) ? "MiniMax" : "OpenAI兼容";
    }
    private static int cloudSampleRate(MainActivity a) {
        return isMiniMax(a) ? 32000 : 24000; // OpenAI pcm 固定 24kHz；Fish 请求固定 24kHz
    }
    private static String cloudVoice(MainActivity a) {
        String v = a.sp.getString("ttsVoice", "").trim();
        if (!v.isEmpty()) return v;
        // Fish：留空 = 用 Fish 默认声音（不传 reference_id）
        if (isFish(a)) return "";
        // 沉稳男声默认（系统音色，非克隆）：MiniMax 精英青年 / OpenAI onyx（深沉男声）
        // male-qn-jingying 即原作者仓库 DEFAULT_MINIMAX_VOICE（精英青年·景兆）。
        return isMiniMax(a) ? "male-qn-jingying" : "onyx";
    }
    /** 当前云通道实际使用的模型名（兼容旧配置残留的其它引擎模型名）。 */
    static String cloudModel(MainActivity a) {
        String m = a.sp.getString("ttsModel", "").trim();
        if (isFish(a)) {
            if (m.isEmpty() || m.startsWith("speech-") || m.equals("tts-1")) return "s3-pro-free";
            return m;
        }
        if (isMiniMax(a))
            return (m.isEmpty() || m.equals("s3-pro-free") || m.equals("tts-1")) ? "speech-2.8-turbo" : m;
        if (m.isEmpty() || m.startsWith("speech-") || m.equals("s3-pro-free")) return "tts-1";
        return m;
    }

    /**
     * 云语速：原作者示例 speed 1.12（不是慢速管家腔）。设置滑杆 rate 默认
     * 0.95 映射到 1.12，先生拖滑杆仍等比生效；sp ttsSpeed 显式值优先。
     * OpenAI 兼容无原作者参数，沿用 rate 本身（默认 0.96）。
     */
    static float cloudSpeed(MainActivity a) {
        if (a.sp.contains("ttsSpeed"))
            return Math.max(0.5f, Math.min(2.0f, a.sp.getFloat("ttsSpeed", 1.12f)));
        float rate = a.sp.getFloat("rate", 0.95f);
        return isMiniMax(a)
                ? Math.max(0.5f, Math.min(2.0f, rate * (1.12f / 0.95f)))
                : Math.max(0.25f, Math.min(4.0f, rate));
    }

    /** 云音调：原作者 pitch 0（旧版默认 -2 是声音发闷/不像的主因之一）。 */
    static int cloudPitch(MainActivity a) {
        return Math.max(-12, Math.min(12, a.sp.getInt("ttsPitch", 0)));
    }

    private static void enqueueCloud(MainActivity a, String clean, boolean flush) {
        List<String> parts = splitFirstShort(clean);
        if (parts.isEmpty()) return;
        a.ensureVolume();
        boolean start = false;
        synchronized (LOCK) {
            if (flush) {
                a.cloudGen++;
                cloudFlushGen = a.cloudGen;
                CLOUD_Q.clear();
                a.pendingSpeak = null;
                a.ttsQueue = 0;
                cloudEnqueueAt = System.currentTimeMillis();
                cloudFirstDone = false;
                cloudPcmBroken = false;
            } else if (cloudWorkerRunning && cloudWorkerGen != a.cloudGen
                    && cloudFlushGen != a.cloudGen) {
                CLOUD_Q.clear();
                cloudFlushGen = a.cloudGen;
            }
            CLOUD_Q.addAll(parts);
            a.ttsQueue += parts.size();
            if (!cloudWorkerRunning) {
                cloudWorkerRunning = true;
                cloudWorkerGen = a.cloudGen;
                start = true;
            }
        }
        if (flush) {
            stopCloudPlayback();
            OfflineTts.stop();
            // 停在线免费残余但不 bump cloudGen（世代刚被本轮认领，bump 会自停）
            MediaPlayer mp;
            synchronized (LOCK) { QUEUE.clear(); mp = curMp; }
            stopPlayer(mp);
            disconnectCur();
            if (a.tts != null) try { a.tts.stop(); } catch (Exception ignored) {}
        }
        if (start) new Thread(() -> cloudWorker(a), "hermes-cloud-tts").start();
    }

    /** 停云流式（开始聆听/stopOnline）：bump 世代由调用方 interruptOnline 已做，
     *  这里断连接+停播放器，让阻塞的读/写立刻返回。 */
    private static void stopCloud(MainActivity a) {
        synchronized (LOCK) { CLOUD_Q.clear(); }
        stopCloudPlayback();
        HttpURLConnection c = cloudConn;
        if (c != null) try { c.disconnect(); } catch (Exception ignored) {}
    }

    private static void stopCloudPlayback() {
        AudioTrack t = cloudTrack; cloudTrack = null;
        if (t != null) {
            try { t.pause(); t.flush(); } catch (Exception ignored) {}
            try { t.stop(); } catch (Exception ignored) {}
        }
        MediaPlayer mp = cloudMp; cloudMp = null;
        stopPlayer(mp);
    }

    private static int cloudCheckGen(MainActivity a, int myGen) {
        synchronized (LOCK) {
            if (a.cloudGen == myGen) return myGen;
            if (a.cloudGen == cloudFlushGen) { cloudWorkerGen = cloudFlushGen; return cloudFlushGen; }
            CLOUD_Q.clear();
            return -1;
        }
    }

    private static void cloudWorker(MainActivity a) {
        int myGen;
        synchronized (LOCK) { myGen = cloudWorkerGen; }
        // PCM 块队列：byte[0] 空数组 = 句界标记（扣 ttsQueue）；null 哨兵用 END 对象
        LinkedBlockingQueue<Object> chunks = new LinkedBlockingQueue<>(96);
        final Object END = new Object();
        final int[] prodGen = {myGen};
        final Exception[] prodErr = {null};
        final String[] prodErrRest = {null}; // 失败时未念文本（当前句+队列剩余）
        final boolean[] prodAnyAudio = {false};
        Thread producer = new Thread(() -> {
            try {
                while (true) {
                    int g = cloudCheckGen(a, prodGen[0]);
                    if (g < 0) return;
                    prodGen[0] = g;
                    String part;
                    synchronized (LOCK) { part = CLOUD_Q.poll(); }
                    if (part == null) return;
                    try {
                        fetchCloudSentence(a, part, prodGen[0], chunks, prodAnyAudio);
                    } catch (Exception e) {
                        int g2 = cloudCheckGen(a, prodGen[0]);
                        if (g2 < 0) return;
                        if (g2 != prodGen[0]) { prodGen[0] = g2; continue; } // flush 换内容
                        // 收集未念文本交回兜底链（当前句没出声才重念，防重复）
                        StringBuilder rest = new StringBuilder();
                        if (!prodAnyAudio[0]) rest.append(part);
                        synchronized (LOCK) {
                            String q; while ((q = CLOUD_Q.poll()) != null) rest.append(q);
                        }
                        prodErr[0] = e;
                        prodErrRest[0] = rest.toString();
                        return;
                    }
                    chunks.offer(new byte[0]); // 句界
                }
            } finally {
                chunks.offer(END);
            }
        }, "hermes-cloud-tts-fetch");
        producer.start();

        AudioTrack track = null;
        boolean playedAny = false;
        try {
            while (true) {
                Object item = chunks.poll(300, TimeUnit.MILLISECONDS);
                if (item == null) {
                    if (cloudCheckGen(a, myGen) < 0) { stopCloudPlayback(); return; }
                    if (!producer.isAlive() && chunks.isEmpty()) break;
                    continue;
                }
                if (item == END) break;
                int g = cloudCheckGen(a, myGen);
                if (g < 0) { stopCloudPlayback(); return; }
                myGen = g;
                byte[] data = (byte[]) item;
                if (data.length == 0) { if (a.ttsQueue > 0) a.ttsQueue--; continue; }
                if (data.length > 4 && data[0] == 'M' && data[1] == 'P' && data[2] == '3'
                        && data[3] == 0) { // mp3 整句兜底块
                    byte[] mp3 = java.util.Arrays.copyOfRange(data, 4, data.length);
                    if (!playedAny) { markCloudFirst(a); playedAny = true; }
                    playCloudMp3(a, mp3, myGen);
                    continue;
                }
                if (track == null) {
                    track = newCloudTrack(a);
                    if (track == null) throw new Exception("音频通道初始化失败");
                    cloudTrack = track;
                    track.play();
                }
                if (!playedAny) { markCloudFirst(a); playedAny = true; }
                int off = 0;
                while (off < data.length) {
                    int w = track.write(data, off, data.length - off);
                    if (w <= 0) {
                        if (cloudCheckGen(a, myGen) < 0) return;
                        throw new Exception("音频写入失败");
                    }
                    off += w;
                }
            }
            // 等尾音：播放头停滞 350ms 视为播完
            if (track != null && playedAny) {
                int lastHead = -1; long lastMove = System.currentTimeMillis();
                long deadline = lastMove + 4000;
                while (System.currentTimeMillis() < deadline) {
                    if (cloudCheckGen(a, myGen) < 0) break;
                    int head = track.getPlaybackHeadPosition();
                    if (head != lastHead) { lastHead = head; lastMove = System.currentTimeMillis(); }
                    else if (System.currentTimeMillis() - lastMove > 180) break;
                    Thread.sleep(30);
                }
            }
            a.h.post(() -> a.coreState("idle"));
        } catch (Exception e) {
            synchronized (LOCK) { lastError = "云流式播放失败：" + e.getMessage(); }
        } finally {
            if (track != null) {
                if (cloudTrack == track) cloudTrack = null;
                try { track.stop(); } catch (Exception ignored) {}
                track.release();
            }
            synchronized (LOCK) { cloudWorkerRunning = false; cloudWorkerGen = -1; }
        }
        // producer 失败且还有未念文本：落回离线/旧链（不清云配置，下次仍先试云）
        if (prodErr[0] != null && prodErrRest[0] != null && !prodErrRest[0].trim().isEmpty()
                && cloudCheckGen(a, myGen) >= 0) {
            cloudBackoffUntil = System.currentTimeMillis() + 60000;
            cloudBackoffReason = describeCloud(prodErr[0]);
            synchronized (LOCK) {
                lastError = "云流式失败：" + describeCloud(prodErr[0]);
                lastChannel = "云音色流式（失败，已兜底）";
                a.ttsQueue = 0;
            }
            lat(a, "云流式失败兜底", 0);
            final String rest = prodErrRest[0];
            a.h.post(() -> a.append("景兆", "（先生，云声音这一下没接通："
                    + describeCloud(prodErr[0]) + "。我切回本地声音接着念；60 秒内先用本地语音，云配置没动。可在设置里点「测试云语音连通性」看网络。）"));
            if (a.sp.getBoolean("offlineTts", true) && OfflineTts.speak(a, rest, true)) return;
            speakLegacy(a, rest, true, false);
        }
    }

    private static void markCloudFirst(MainActivity a) {
        long now = System.currentTimeMillis();
        boolean first;
        synchronized (LOCK) { first = !cloudFirstDone; cloudFirstDone = true; }
        if (first) {
            a.lastTtsMs = Math.max(0, now - cloudEnqueueAt);
            lat(a, "云流式首音频(距首句入队)", a.lastTtsMs);
            a.h.post(() -> { a.coreState("speaking"); a.tick0(); });
        }
    }

    private static AudioTrack newCloudTrack(MainActivity a) {
        try {
            int sr = cloudSampleRate(a);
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
                .setBufferSizeInBytes(Math.max(minBuf, sr / 2)) // 约 0.25s，首音频低延迟
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
            if (t.getState() != AudioTrack.STATE_INITIALIZED) { t.release(); return null; }
            return t;
        } catch (Exception e) { return null; }
    }

    private static void playCloudMp3(MainActivity a, byte[] mp3, int myGen) throws Exception {
        File f = new File(a.getCacheDir(), "cloudtts" + System.nanoTime() + ".mp3");
        MediaPlayer mp = new MediaPlayer();
        try {
            FileOutputStream o = new FileOutputStream(f);
            o.write(mp3); o.close();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            mp.setDataSource(f.getAbsolutePath());
            mp.prepare();
            cloudMp = mp;
            mp.start();
            while (mp.isPlaying()) {
                if (cloudCheckGen(a, myGen) < 0) { stopPlayer(mp); return; }
                Thread.sleep(80);
            }
        } finally {
            if (cloudMp == mp) cloudMp = null;
            try { mp.release(); } catch (Exception ignored) {}
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
    }

    /**
     * 拉一句云 TTS 并把 PCM 块喂进队列。零音频失败自动重试一次；
     * PCM 被拒（HTTP 4xx）时本轮改 mp3 整句（中转站兼容），仍逐句不整段。
     */
    private static void fetchCloudSentence(MainActivity a, String part, int gen,
                                           LinkedBlockingQueue<Object> chunks,
                                           boolean[] anyAudio) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            boolean[] got = {false};
            try {
                fetchCloudOnce(a, part, gen, chunks, got);
                if (got[0]) anyAudio[0] = true;
                return;
            } catch (HttpStatusException e) {
                if ((e.code == 400 || e.code == 404 || e.code == 415 || e.code == 422)
                        && !cloudPcmBroken && !got[0]) {
                    cloudPcmBroken = true; // pcm 不受支持：改 mp3 再试本句
                    last = e;
                    continue;
                }
                throw e;
            } catch (Exception e) {
                last = e;
                if (got[0]) { anyAudio[0] = true; throw e; } // 已出声不重试防重复
                if (cloudCheckGen(a, gen) < 0) throw e;
                // 网络不通/超时/DNS 失败：重试无意义，立刻回落本地，别让先生干等
                if (e instanceof java.net.SocketTimeoutException || e instanceof java.net.ConnectException
                        || e instanceof java.net.UnknownHostException || e instanceof java.net.NoRouteToHostException)
                    throw e;
                if (attempt == 0) Thread.sleep(150);
            }
        }
        throw last != null ? last : new Exception("云语音未知错误");
    }

    private static void fetchCloudOnce(MainActivity a, String part, int gen,
                                       LinkedBlockingQueue<Object> chunks,
                                       boolean[] got) throws Exception {
        String base = a.sp.getString("ttsBase", "").replaceAll("/+$", "");
        String key = a.sp.getString("ttsKey", "");
        String model = a.sp.getString("ttsModel", "speech-2.8-turbo");
        boolean mm = isMiniMax(a);
        boolean fish = isFish(a);
        boolean pcm = !cloudPcmBroken;
        String url;
        if (mm) url = base.endsWith("/t2a_v2") ? base : base + "/t2a_v2";
        else if (fish) url = base.endsWith("/v1/tts") ? base
                : base.endsWith("/v1") ? base + "/tts" : base + "/v1/tts";
        else url = base.endsWith("/audio/speech") ? base : base + "/audio/speech";
        JSONObject body = new JSONObject();
        if (mm) {
            body.put("model", cloudModel(a));
            body.put("text", part);
            body.put("stream", pcm); // mp3 兜底走非流式 hex 整句
            body.put("output_format", "hex");
            JSONObject vs = new JSONObject();
            vs.put("voice_id", cloudVoice(a));
            vs.put("speed", (double) cloudSpeed(a)); // 原作者 1.12 基准
            vs.put("vol", 1);
            vs.put("pitch", cloudPitch(a)); // 原作者 0（-12..12）
            body.put("voice_setting", vs);
            body.put("audio_setting", new JSONObject()
                    .put("sample_rate", 32000)
                    .put("format", pcm ? "pcm" : "mp3")
                    .put("channel", 1));
            body.put("language_boost", "Chinese");
        } else if (fish) {
            // Fish Audio 免费模型：POST /v1/tts，model 走 header；免费层 s3-pro-free。
            body.put("text", part);
            String fv = cloudVoice(a);
            // 留空用 Fish 默认声音；旧配置残留的 MiniMax/OpenAI 音色名不能当 Fish reference_id
            if (!fv.isEmpty() && !fv.equals("male-qn-jingying") && !fv.equals("onyx"))
                body.put("reference_id", fv);
            body.put("format", pcm ? "pcm" : "mp3");
            if (pcm) body.put("sample_rate", cloudSampleRate(a));
            body.put("prosody", new JSONObject().put("speed", (double) cloudSpeed(a)));
            body.put("latency", "balanced");
        } else {
            body.put("model", model.isEmpty() || model.startsWith("speech-") ? "tts-1" : model);
            body.put("input", part);
            body.put("voice", cloudVoice(a));
            body.put("response_format", pcm ? "pcm" : "mp3");
            body.put("speed", (double) cloudSpeed(a));
        }
        long t0 = System.currentTimeMillis();
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        cloudConn = c;
        try {
            c.setRequestMethod("POST");
            c.setConnectTimeout(4000);
            c.setReadTimeout(14000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Authorization", "Bearer " + key);
            c.setRequestProperty("Accept", mm ? "text/event-stream" : "audio/*");
            if (fish) c.setRequestProperty("model", cloudModel(a));
            c.getOutputStream().write(body.toString().getBytes("UTF-8"));
            int code = c.getResponseCode();
            if (code >= 400) {
                String err = "";
                try (InputStream in = c.getErrorStream()) {
                    if (in != null) err = new String(readAll(in), "UTF-8");
                } catch (Exception ignored) {}
                throw new HttpStatusException(code);
            }
            lat(a, "云TTS首字节(" + cloudKind(a) + ")", System.currentTimeMillis() - t0);
            if (mm && pcm) {
                // SSE 分块：data: {data:{audio:"<hex>",status:1|2}}
                String firstPrefix = null;
                long totalHex = 0;
                try (BufferedReader br = new BufferedReader(
                        new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (cloudCheckGen(a, gen) < 0) return;
                        line = line.trim();
                        if (!line.startsWith("data:")) continue;
                        String d = line.substring(5).trim();
                        if (d.isEmpty() || d.equals("[DONE]")) continue;
                        JSONObject j = new JSONObject(d);
                        JSONObject data = j.optJSONObject("data");
                        if (data == null) continue;
                        String hex = data.optString("audio", "");
                        int status = data.optInt("status", 1);
                        if (hex.isEmpty()) continue;
                        // 保险：末块若是整段重复音频（与首块同前缀且不短于已收总量）跳过
                        if (status == 2 && firstPrefix != null
                                && hex.length() >= totalHex && hex.startsWith(firstPrefix))
                            continue;
                        if (firstPrefix == null)
                            firstPrefix = hex.substring(0, Math.min(64, hex.length()));
                        totalHex += hex.length();
                        byte[] pcmBytes = hexToBytes(hex);
                        if (pcmBytes.length > 0) {
                            got[0] = true;
                            putChunk(a, gen, chunks, pcmBytes);
                        }
                    }
                }
                if (!got[0]) throw new Exception("云语音返回空音频（查音色/额度）");
            } else if (mm) {
                JSONObject j = new JSONObject(new String(readAll(c.getInputStream()), "UTF-8"));
                String hex = j.getJSONObject("data").optString("audio", "");
                byte[] mp3 = hexToBytes(hex);
                if (mp3.length < 100) throw new Exception("云语音返回空音频（查音色/额度）");
                got[0] = true;
                putChunk(a, gen, chunks, tagMp3(mp3));
            } else if (pcm) {
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (cloudCheckGen(a, gen) < 0) return;
                        got[0] = true;
                        putChunk(a, gen, chunks, java.util.Arrays.copyOf(buf, n));
                    }
                }
                if (!got[0]) throw new Exception("云语音返回空音频（查音色/额度）");
            } else {
                byte[] mp3 = readAll(c.getInputStream());
                if (mp3.length < 100) throw new Exception("云语音返回空音频（查音色/额度）");
                got[0] = true;
                putChunk(a, gen, chunks, tagMp3(mp3));
            }
        } finally {
            if (cloudConn == c) cloudConn = null;
            try { c.disconnect(); } catch (Exception ignored) {}
        }
    }

    /** 有界队列投递：consumer 已退出（打断）时不无限阻塞 producer 线程。 */
    private static void putChunk(MainActivity a, int gen,
                                 LinkedBlockingQueue<Object> chunks, byte[] data)
            throws Exception {
        while (!chunks.offer(data, 200, TimeUnit.MILLISECONDS)) {
            if (cloudCheckGen(a, gen) < 0) throw new Exception("已被打断");
        }
    }

    private static byte[] tagMp3(byte[] mp3) {
        byte[] out = new byte[mp3.length + 4];
        out[0] = 'M'; out[1] = 'P'; out[2] = '3'; out[3] = 0;
        System.arraycopy(mp3, 0, out, 4, mp3.length);
        return out;
    }

    private static byte[] hexToBytes(String hex) {
        int len = hex.length() / 2;
        byte[] out = new byte[len];
        for (int i = 0; i < len; i++)
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        return o.toByteArray();
    }

    private static String describeCloud(Exception e) {
        if (e instanceof HttpStatusException) {
            int code = ((HttpStatusException) e).code;
            if (code == 401 || code == 403) return "云语音 key 被拒（HTTP " + code + "，查设置里的 key）";
            if (code == 402) return "云语音需要付费/余额不足（HTTP 402，Fish 请确认模型为 s3-pro-free）";
            if (code == 429) return "云语音限流/额度不足（HTTP 429）";
            return "云语音返回 HTTP " + code + "（查地址/模型/音色）";
        }
        if (e instanceof UnknownHostException) return "云语音域名解析失败（网络/VPN）";
        if (e instanceof SocketTimeoutException) return "云语音连接超时（网络太慢）";
        String m = e.getMessage();
        return m != null && !m.isEmpty() ? m : e.getClass().getSimpleName();
    }

    // ------------------------------------------------------------------ 分句

    /** 首句切短（≤18 字）优先出声，其余封顶 60 字。云/在线通道共用。
     *  2.8：首句 26→18 首音频合成量降约三成；后续 60 字封顶让预取合成
     *  跟得上播放，句间不长等待（与离线同口径）。仍优先标点断句保语气。 */
    static List<String> splitFirstShort(String clean) {
        List<String> parts = splitForFree(clean);
        if (parts.isEmpty() || parts.get(0).length() <= 18) return capParts(parts);
        String first = parts.get(0);
        int cut = -1;
        for (int i = 17; i >= 8; i--) {
            if ("，。、,；;：: ".indexOf(first.charAt(i)) >= 0) { cut = i + 1; break; }
        }
        if (cut < 0) cut = 18;
        if (cut > 1 && Character.isHighSurrogate(first.charAt(cut - 1))) cut--;
        List<String> out = new ArrayList<>();
        out.add(first.substring(0, cut));
        String rest = first.substring(cut).trim();
        if (!rest.isEmpty()) out.add(rest);
        out.addAll(parts.subList(1, parts.size()));
        return capParts(out);
    }

    private static List<String> capParts(List<String> parts) {
        List<String> capped = new ArrayList<>();
        for (String part : parts) {
            String s2 = part;
            while (s2.length() > 60) {
                int c2 = -1;
                for (int i = 59; i > 20; i--) {
                    if ("，。、,；;：: ".indexOf(s2.charAt(i)) >= 0) { c2 = i + 1; break; }
                }
                if (c2 < 0) c2 = 60;
                if (c2 > 1 && Character.isHighSurrogate(s2.charAt(c2 - 1))) c2--;
                capped.add(s2.substring(0, c2));
                s2 = s2.substring(c2).trim();
            }
            if (!s2.isEmpty()) capped.add(s2);
        }
        return capped;
    }

    /** 按句末标点切分，再把长句切到 ≤180 字（优先在逗号等处断），丢掉纯标点碎片。 */
    static List<String> splitForFree(String clean) {
        List<String> out = new ArrayList<>();
        for (String seg : clean.split("(?<=[。！？；!?;])|\\n+")) {
            String s = seg.trim();
            while (s.length() > MAX_CHARS) {
                int cut = -1;
                for (int i = MAX_CHARS - 1; i > 60; i--) {
                    char ch = s.charAt(i);
                    if ("，。、,；;：: ".indexOf(ch) >= 0) { cut = i + 1; break; }
                }
                if (cut < 0) cut = MAX_CHARS;
                if (cut > 1 && Character.isHighSurrogate(s.charAt(cut - 1))) cut--;
                addIfSpeakable(out, s.substring(0, cut));
                s = s.substring(cut).trim();
            }
            addIfSpeakable(out, s);
        }
        return out;
    }

    private static void addIfSpeakable(List<String> out, String s) {
        String t = s.trim();
        if (t.isEmpty()) return;
        for (int i = 0; i < t.length(); i++) {
            if (Character.isLetterOrDigit(t.charAt(i))) { out.add(t); return; }
        }
        // 纯标点/符号碎片不送接口，避免报错
    }
}
