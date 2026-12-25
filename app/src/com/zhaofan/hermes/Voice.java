package com.zhaofan.hermes;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.TextUtils;
import android.view.HapticFeedbackConstants;
import android.view.TouchDelegate;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.Toast;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * 语音识别（景兆 1.9 Lane3）：完整替代 MainActivity.listen()，集成方把调用改到
 * Voice.listen(this) 即可，原 listen() 可删除或保留不用。
 *
 * 修错误码 12（ERROR_LANGUAGE_UNAVAILABLE）：OPPO 等机器的识别服务缺中文离线
 * 语言包时，旧代码只试 zh-CN 一次就报「识别出错码 12」/切自录音弹窗。
 * 这里做语言自动切换重试链：上次成功语言 → zh-CN → zh-Hans-CN → zh →
 * 系统默认语言 → en-US，每次 onError 12/13 自动换下一种语言重试，
 * 全程不弹误导话术；优先在线识别（EXTRA_PREFER_OFFLINE=false），
 * 不强求离线语言包。全部语言失败/服务不可用才降级 recordFallback()，
 * 并把失败记进 sp「asrDead」，之后直接走自录音/输入法引导、不再反复弹窗。
 *
 * sp 键：asrLang（上次成功语言，下次优先）、asrDead/asrDeadAt/asrDeadWhy/
 * asrDeadSvc（失败记忆）、asrErr/asrErrAt/asrErrLang（上次错误，供 diag）、
 * asrOkAt、asrGuideAt（引导弹窗节流）、asrMsgAt（降级说明节流）。
 *
 * 麦克风权限引导：首次点语音先中文说明为什么需要麦克风、确认后再请求；
 * 被拒但还能再请求（shouldShowRequestPermissionRationale=true）给重试说明；
 * 永久拒绝（rationale=false 且已请求过）引导去系统设置应用详情页手动开，
 * 并给出一步步中文路径；从设置返回由 onResumeCheck 自动复检。
 * sp 键：micPermAsked（是否请求过）、micPermPendingSettings/micPermPendingAt
 * （已跳系统设置、等返回复检；用 commit 落盘，进程被杀也能复检）。
 */
public class Voice {
    // asrDead 冷却：12 小时内直接降级不再试系统识别；到期后下一次点语音自动重新探测。
    // 期间若用户换了系统默认语音输入服务（包名变化），立即重新探测，不等冷却。
    static final long DEAD_COOLDOWN_MS = 12L * 3600 * 1000;
    // 无转写接口时的引导弹窗（recordFallback 里的对话框）最多 24 小时弹一次，
    // 其余时候直接拉起输入法并用 Toast 说明原因。
    static final long GUIDE_POPUP_MS = 24L * 3600 * 1000;
    static final long MSG_THROTTLE_MS = 10L * 60 * 1000; // 降级说明 append 节流
    static final int RETRY_DELAY_MS = 300;  // 换语言重试前等识别器释放，避免 8 忙/5 客户端
    static final int BUSY_RETRY_MS = 700;   // 错误码 8 同语言重试一次的间隔
    static final int MIC_REQ = 1;           // 麦克风权限请求码，沿用 MainActivity 原回调
    // 跳系统设置后 30 分钟内返回才自动复检/自动开听，超时不再打扰（防隔天打开突然开听）。
    static final long SETTINGS_PENDING_MS = 30L * 60 * 1000;
    static final String SETTINGS_PATH = "设置 → 应用 → 景兆 → 权限 → 麦克风 → 允许";

    // 会话号：每次 listen() 自增，旧识别器的迟到回调凭此忽略（防重复 ask/弹窗）。
    private static volatile int session = 0;
    // 权限引导弹窗是否正显示：连续/唤醒模式反复调 listen() 时防叠弹窗。
    private static boolean permDialogShowing = false;
    // ---- 人类生活审计（嘈杂/单手/走路/吃饭）----
    // 走路颠簸/口袋误触的连点间隔：聆听刚开始 800ms 内的再次手动触发视为误触忽略，
    // 免得刚开口就被自己重启/截断；正常「说完再点结束」远在这个间隔之后，不受影响。
    static final long DOUBLE_TAP_GUARD_MS = 800;
    // 嘈杂判定：onRmsChanged 的 dB 值（约 -2~10，OEM 尺度不一，只作相对参考）。
    // 峰值够高却没听清，多半是环境吵而不是先生没说话，提示话术据此分开说。
    static final float NOISY_RMS = 6.5f;
    // 识别置信度门槛：嘈杂处系统识别常把旁人/噪声硬凑成一句低置信文本直接执行
    // （误开 App/误发指令）。有置信分且极低时按没听清处理；无分（-1/缺失）不拦，
    // 免得误伤不报置信度的 OEM 识别器。阈值取得很低，只拦明显凑数的。
    static final float LOW_CONFIDENCE = 0.25f;
    private static long lastListenStartAt = 0;
    private static String savedDraft = null; // 点语音前输入框里的草稿，识别失败时还回去
    private static int modeAudioFail = 0;    // 连续/唤醒下麦克风被占的连败计数

    private Voice() {}
    private static volatile boolean forceSystem = false;
    /** 离线识别失败时回退系统识别（绕过离线优先）。 */
    public static void listenSystem(MainActivity a) { forceSystem = true; listen(a); }

    // ------------------------------------------------------------------ 入口

    /** 完整替代原 MainActivity.listen()。权限请求沿用 requestCode 1。 */
    public static void listen(MainActivity a) {
        if (a == null) return;
        // 一次性消费 forceSystem：没权限走引导等提前返回时不能把标志留到下一次，
        // 否则下次正常点语音会莫名跳过离线识别。
        boolean force = forceSystem;
        forceSystem = false;
        enlargeMic(a); // 单手/吃饭时语音键是主入口，每次进门先保证它够大够好按
        // 走路误触防连点：手动聆听刚开始就被再点一次（颠簸/口袋/手滑），
        // 直接忽略，别把刚说出口的话截断重启。force（离线失败回退系统）和
        // 连续/唤醒的自动续听不拦——那不是先生的手在抖。
        long nowMs = System.currentTimeMillis();
        if (!force && !a.continuous && !a.wakeMode
                && (a.listening || OfflineAsr.isListening())
                && nowMs - lastListenStartAt < DOUBLE_TAP_GUARD_MS) {
            return;
        }
        lastListenStartAt = nowMs;
        // 草稿保护：先生打了一半改用语音时，partial 会覆盖输入框；识别失败要还回去，
        // 不能让一次没听清把打好的字吞了。只存手动模式，续听时框里是 partial 残留。
        if (!a.continuous && !a.wakeMode && a.input != null) {
            String cur = a.input.getText() == null ? "" : a.input.getText().toString();
            // 框里没字就清旧草稿：离线识别成功 Voice 无回调，旧草稿不清
            // 会在下一次失败时被当新草稿还回来，莫名其妙复活。
            savedDraft = cur.trim().isEmpty() ? null : cur;
        }
        try {
            // 先停播报再听：声音不停，麦克风会把自己的话录回去（回声自问自答）。
            // 但连续/唤醒模式的自动续听不能停——那是回复还没念完就被自己打断；
            // 先生手动点语音时 MainActivity 已先 interruptAll 停过播报。
            if (!a.continuous && !a.wakeMode) {
                if (a.tts != null) a.tts.stop();
                OfflineTts.stop();
                Tts.stopOnline(a);
            }
            if (!micGranted(a)) {
                // 没权限不直接弹系统框：先按状态走中文引导（首次说明/被拒重试/
                // 永久拒绝去系统设置），见 guideMicPermission。请求码仍沿用 1，
                // 结果由 MainActivity 回调 onMicPermissionResult。
                guideMicPermission(a);
                return;
            }
            // 音乐让路：边放歌边听，麦克风先听见的是歌词，嘈杂处更听不清先生。
            // 聆听期间把音乐压到近乎静音（唤醒模式只压一半，免得整天放歌都小声），
            // 停听后由 Music 自己轮询恢复；离线/系统/自录音三条路都覆盖。
            Music.duckForVoice(a, a.wakeMode && !a.continuous ? 0.35f : 0.08f);
            haptic(a); // 吃饭/走路不看屏：震一下确认「我开始听了」
            // 2.6 预热：先生说话期间并行加载回复声音模型（未配云时离线 TTS），
            // 回复到达直接出声，不付 121MB 冷启动。云流式无需预热，内部判断。
            Tts.prewarmForReply(a);
            // 2.0 默认：内置离线识别（不依赖系统服务/语言包/网络）
            if (!force && a.sp.getBoolean("offlineAsr", true) && OfflineAsr.listen(a)) return;
            final int my = ++session;
            SharedPreferences sp = sp(a);

            // 已确认系统识别不可用（且在冷却内、服务没换过）：直接降级，不再逐个试语言、
            // 不再反复弹窗。原因说清是识别服务的问题，不是先生操作的问题。
            if (deadValid(a)) {
                fallback(a, "先生，系统语音识别在这台手机上用不了（"
                        + sp.getString("asrDeadWhy", "识别服务不可用")
                        + "），是识别服务缺语言包，不是您操作的问题。");
                return;
            }
            if (!SpeechRecognizer.isRecognitionAvailable(a)) {
                markDead(a, "系统没有可用的语音识别服务");
                fallback(a, "先生，这台手机没有可用的系统语音识别服务。");
                return;
            }
            a.listenStart = System.currentTimeMillis();
            startAttempt(a, my, languageChain(a), 0, false, false);
        } catch (Exception e) {
            // 兜底：任何意外都降级自录音/输入法，绝不让点语音没反应。
            try { fallback(a, "先生，语音识别启动出了点问题（" + e.getClass().getSimpleName() + "）。"); }
            catch (Exception ignored) {}
        }
    }

    // ---------------------------------------------------------- 麦克风权限引导

    private static boolean micGranted(MainActivity a) {
        return a.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * 没麦克风权限时按状态分流引导（listen 入口与错误码 9 共用）：
     * 没请求过 → 先中文说明为什么需要、确认后再请求；
     * 请求过且 rationale=true → 被拒一次，给说明+重试；
     * 请求过且 rationale=false → 永久拒绝，引导去系统设置手动开。
     */
    private static void guideMicPermission(final MainActivity a) {
        boolean asked = sp(a).getBoolean("micPermAsked", false);
        boolean rationale = false;
        try {
            rationale = a.shouldShowRequestPermissionRationale(
                    Manifest.permission.RECORD_AUDIO);
        } catch (Exception ignored) {}
        if (!asked) {
            showPermDialog(a, "需要麦克风权限",
                    "先生，我需要用麦克风听您说话，把您说的转成文字，才能回答您。\n\n"
                    + "只在您点「语音」、开连续对话或唤醒监听时才会听；"
                    + "不开这个权限，我就听不到您，只能打字。\n\n"
                    + "点「去开启」后，系统会弹一个确认框，请选「允许」"
                    + "（或「仅在使用中允许」）。",
                    "去开启", () -> requestMic(a));
        } else if (rationale) {
            showRetryDialog(a);
        } else {
            showSettingsDialog(a, false);
        }
    }

    /** 被拒一次（还能再请求）：说明为什么需要 + 给重试，不让先生自己猜。 */
    private static void showRetryDialog(final MainActivity a) {
        showPermDialog(a, "麦克风还没开启",
                "先生，麦克风权限刚才没开，我还是听不到您。\n\n"
                + "语音对话、自录音转写都要用麦克风；只在您点「语音」时听。\n\n"
                + "点「再试一次」，在系统弹框里选「允许」就好。"
                + "实在不想开，也可以先打字。",
                "再试一次", () -> requestMic(a));
    }

    /**
     * 永久拒绝：应用内再请求系统也不会弹框，必须去系统设置手动开。
     * 点「去系统设置」直达景兆的应用详情页，并给出一步步中文路径；
     * stillDenied=true 表示刚从设置返回复检仍未开启。
     */
    private static void showSettingsDialog(final MainActivity a, boolean stillDenied) {
        showPermDialog(a, stillDenied ? "麦克风还没开启" : "需要去系统设置开启",
                (stillDenied
                        ? "先生，我检查过了，麦克风权限还没开，我还是听不到您。\n\n"
                        : "先生，麦克风权限已经被系统关死了，在应用里再弹框也开不了，"
                          + "得去系统设置里手动开一次。\n\n")
                + "点「去系统设置」会直接跳到景兆的应用详情页，然后按这条路走：\n"
                + SETTINGS_PATH + "\n\n"
                + "1. 在详情页点「权限」\n"
                + "2. 点「麦克风」\n"
                + "3. 选「允许」（或「仅在使用中允许」）\n"
                + "4. 返回景兆，我会自动检查，开好了直接开始听您说话。\n\n"
                + "（应用列表里名字可能显示为「景兆 HERMES」。）",
                "去系统设置", () -> openAppSettings(a));
    }

    /** 权限引导弹窗统一走现有 HUD 样式；「先打字」关模式并拉起输入法，不叠弹窗。 */
    private static void showPermDialog(final MainActivity a, String title, String msg,
                                       String posText, final Runnable posAction) {
        if (permDialogShowing || a.isFinishing() || a.isDestroyed()) return;
        try {
            AlertDialog d = a.hudShow(a.hud(title).setMessage(msg)
                    .setPositiveButton(posText, (dlg, w) -> posAction.run())
                    .setNegativeButton("先打字", (dlg, w) -> {
                        stopModes(a); // 没权限时连续/唤醒只会反复弹窗，先关掉
                        a.append("景兆", "好，先生。您打字给我；想说话时再点「语音」，"
                                + "我带您开麦克风。");
                        showIme(a);
                    }));
            permDialogShowing = true;
            d.setOnDismissListener(dlg -> permDialogShowing = false);
        } catch (Exception e) {
            permDialogShowing = false;
            // 弹窗出不来也不能没反应：聊天区说清路径，并拉起输入法兜底。
            stopModes(a);
            a.append("景兆", "先生，麦克风权限没开，我听不到您。请按这条路开："
                    + SETTINGS_PATH + "。或先打字给我。");
            showIme(a);
        }
    }

    private static void requestMic(MainActivity a) {
        // 先落盘「已请求过」：之后 rationale=false 才能判定为永久拒绝，
        // 不会把没请求过误判成永久拒绝。commit 防进程被杀丢记录。
        try { sp(a).edit().putBoolean("micPermAsked", true).commit(); }
        catch (Exception ignored) {}
        a.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC_REQ);
    }

    /** 跳景兆的应用详情页；记 pending，返回时 onResumeCheck 自动复检。 */
    private static void openAppSettings(MainActivity a) {
        try {
            sp(a).edit().putBoolean("micPermPendingSettings", true)
                    .putLong("micPermPendingAt", System.currentTimeMillis()).commit();
        } catch (Exception ignored) {}
        a.append("景兆", "先生，我带您去系统设置。按这条路开：" + SETTINGS_PATH
                + "。开好后返回景兆，我会自动检查。");
        try {
            a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + a.getPackageName())));
            return;
        } catch (Exception ignored) {}
        // 详情页跳不过去（极少数 ROM）：退到应用列表/设置首页，路径说明照样能走通。
        try {
            a.startActivity(new Intent(Settings.ACTION_APPLICATION_SETTINGS));
            return;
        } catch (Exception ignored) {}
        try {
            a.startActivity(new Intent(Settings.ACTION_SETTINGS));
        } catch (Exception e) {
            try {
                sp(a).edit().remove("micPermPendingSettings")
                        .remove("micPermPendingAt").commit();
            } catch (Exception ignored) {}
            toast(a, "先生，系统设置没打开。请手动按：" + SETTINGS_PATH);
        }
    }

    /**
     * 麦克风权限请求结果（MainActivity.onRequestPermissionsResult 转交，请求码 1）。
     * 授权 → 直接开始听；被拒 → 按 rationale 给重试或去设置引导；
     * 结果为空（请求被打断）→ 不误判永久拒绝，只说明可再点语音重试。
     */
    public static void onMicPermissionResult(MainActivity a, int[] res) {
        if (a == null) return;
        if (res != null && res.length > 0
                && res[0] == PackageManager.PERMISSION_GRANTED) {
            try {
                sp(a).edit().putBoolean("micPermAsked", true)
                        .remove("micPermPendingSettings")
                        .remove("micPermPendingAt").commit();
            } catch (Exception ignored) {}
            listen(a);
            return;
        }
        stopModes(a); // 没权限续听只会循环弹窗/报错，先关掉模式
        if (res == null || res.length == 0) {
            a.append("景兆", "先生，刚才的权限确认被打断了。再点一次「语音」重试，"
                    + "或先打字给我。");
            return;
        }
        boolean rationale = false;
        try {
            rationale = a.shouldShowRequestPermissionRationale(
                    Manifest.permission.RECORD_AUDIO);
        } catch (Exception ignored) {}
        if (rationale) showRetryDialog(a);       // 被拒一次：说明+重试
        else showSettingsDialog(a, false);       // 永久拒绝：去系统设置
    }

    /**
     * 从系统设置返回后自动复检（MainActivity.onResume 转交）。
     * 只在刚跳过设置（pending 且未超时）时动作：已开启 → 直接开始听；
     * 仍未开启 → 再弹一步步路径引导。pending 一次性消费，防反复触发。
     */
    public static void onResumeCheck(final MainActivity a) {
        if (a == null) return;
        // 2.6 预热常驻：回前台就后台加载离线识别+回复声音模型（幂等、已就绪
        // 直接返回），点语音即开录、回复即出声，冷启动不落在对话链路上。
        try {
            if (a.sp.getBoolean("offlineAsr", true)) OfflineAsr.prewarm(a);
            Tts.prewarmForReply(a);
        } catch (Exception ignored) {}
        // onResume 是每次回前台都会走的现成钩子：在这里把语音键放大，
        // 先生第一次伸手点之前它就已经是单手好按的尺寸，不用等点过一次才变大。
        enlargeMic(a);
        try {
            SharedPreferences sp = sp(a);
            if (!sp.getBoolean("micPermPendingSettings", false)) return;
            long at = sp.getLong("micPermPendingAt", 0);
            sp.edit().remove("micPermPendingSettings")
                    .remove("micPermPendingAt").commit();
            if (at <= 0 || System.currentTimeMillis() - at > SETTINGS_PENDING_MS) return;
            // 等界面完全恢复再弹窗/开听，避免 onResume 时机窗口未就绪。
            a.h.postDelayed(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                if (micGranted(a)) {
                    a.append("景兆", "先生，麦克风已开，我听着，您说。");
                    listen(a);
                } else {
                    stopModes(a);
                    showSettingsDialog(a, true);
                }
            }, 350);
        } catch (Exception ignored) {}
    }

    /** 识别服务报错误码 9 / SecurityException：权限真没开走引导，已开则说清检查路径。 */
    private static void micDeniedByService(MainActivity a) {
        stopModes(a);
        if (!micGranted(a)) {
            guideMicPermission(a);
        } else {
            a.append("景兆", "先生，系统识别说麦克风权限被拒，但景兆的麦克风权限"
                    + "显示是开着的，可能是识别服务那边的问题。请再确认一次："
                    + SETTINGS_PATH + "。或先打字给我。");
        }
    }

    /** 诊断串，供设置页显示。不改任何状态，永不抛异常。 */
    public static String diag(MainActivity a) {
        if (a == null) return "语音诊断：界面还没就绪。";
        try {
            SharedPreferences sp = sp(a);
            boolean avail = false;
            try { avail = SpeechRecognizer.isRecognitionAvailable(a); } catch (Exception ignored) {}
            String pkg = servicePkg(a);
            String label = pkg.isEmpty() ? "" : serviceLabel(a, pkg);
            boolean mic = a.checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;
            String okLang = sp.getString("asrLang", "");
            long okAt = sp.getLong("asrOkAt", 0);
            int err = sp.getInt("asrErr", 0);
            long errAt = sp.getLong("asrErrAt", 0);
            String errLang = sp.getString("asrErrLang", "");
            boolean dead = sp.getBoolean("asrDead", false);
            StringBuilder sb = new StringBuilder();
            sb.append(OfflineAsr.diag()).append("\n");
            sb.append("内置离线识别开关：")
              .append(sp.getBoolean("offlineAsr", true) ? "开（默认聆听）" : "关").append("\n");
            sb.append("系统语音识别：").append(avail ? "可用" : "不可用");
            sb.append("\n识别服务：").append(pkg.isEmpty() ? "未找到"
                    : pkg + (label.isEmpty() || label.equals(pkg) ? "" : "（" + label + "）"));
            boolean micAsked = sp.getBoolean("micPermAsked", false);
            boolean micRationale = false;
            try {
                micRationale = a.shouldShowRequestPermissionRationale(
                        Manifest.permission.RECORD_AUDIO);
            } catch (Exception ignored) {}
            sb.append("\n麦克风权限：").append(mic ? "已授权"
                    : !micAsked ? "未授权（还没请求过，点语音会先说明再请求）"
                    : micRationale ? "未授权（被拒过，点语音可重试）"
                    : "未授权（永久拒绝，需去系统设置开启）");
            sb.append("\n系统默认语言：").append(Locale.getDefault().toLanguageTag());
            sb.append("\n上次成功语言：").append(okLang.isEmpty() ? "还没有"
                    : okLang + (okAt > 0 ? "（" + fmtTime(okAt) + "）" : ""));
            sb.append("\n上次错误：").append(err == 0 ? "还没有"
                    : "错误码 " + err + " " + errText(err)
                    + (errLang.isEmpty() ? "" : "，语言 " + errLang)
                    + (errAt > 0 ? "（" + fmtTime(errAt) + "）" : ""));
            sb.append("\n失败状态：").append(dead
                    ? "已标记不可用（" + sp.getString("asrDeadWhy", "") + "）；12 小时后自动重试，"
                      + "换系统默认语音输入后立即重试"
                    : "正常");
            sb.append("\n自录音转写接口：")
              .append(sp.getString("asrBase", "").trim().isEmpty()
                      ? "未配置（系统识别不可用时走输入法语音）" : "已配置（系统识别不可用时自录音转写）");
            return sb.toString();
        } catch (Exception e) {
            return "语音诊断读取失败：" + e.getClass().getSimpleName();
        }
    }

    /** 设置页「重新检测语音」按钮调这个：系统识别与内置离线（识别+播报）失败记忆一起清。 */
    public static void resetDead(MainActivity a) {
        OfflineAsr.resetBroken();
        OfflineTts.resetBroken();
        if (a == null) return;
        try {
            sp(a).edit().remove("asrDead").remove("asrDeadAt").remove("asrDeadWhy")
                    .remove("asrDeadSvc").remove("asrGuideAt").apply();
        } catch (Exception ignored) {}
    }

    /** 错误码 → 中文人话。12/13 的文案按「已自动切换」写，最终失败时由 fallback 另行说明。 */
    public static String errText(int e) {
        switch (e) {
            case 1:  return "识别服务网络超时";                       // ERROR_NETWORK_TIMEOUT
            case 2:  return "识别服务网络不通";                       // ERROR_NETWORK
            case 3:  return "录音失败，麦克风可能被占用";              // ERROR_AUDIO
            case 4:  return "识别服务服务端出错";                     // ERROR_SERVER
            case 5:  return "识别服务没响应";                         // ERROR_CLIENT
            case 6:  return "没听到声音";                             // ERROR_SPEECH_TIMEOUT
            case 7:  return "没听清";                                 // ERROR_NO_MATCH
            case 8:  return "识别器忙";                               // ERROR_RECOGNIZER_BUSY
            case 9:  return "麦克风权限被拒";                         // ERROR_INSUFFICIENT_PERMISSIONS
            case 10: return "识别请求太频繁";                         // ERROR_TOO_MANY_REQUESTS
            case 11: return "识别服务断开了连接";                     // ERROR_SERVER_DISCONNECTED
            case 12: return "当前语言包不可用，已自动切换语言重试";    // ERROR_LANGUAGE_UNAVAILABLE
            case 13: return "当前语言不受支持，已自动切换语言重试";    // ERROR_LANGUAGE_NOT_SUPPORTED
            default: return "识别出错（未知错误码 " + e + "）";
        }
    }

    // ------------------------------------------------------------ 重试链主体

    /** 语言链：上次成功语言优先，其后 zh-CN → zh-Hans-CN → zh → 系统默认 → en-US，去重。 */
    static ArrayList<String> languageChain(MainActivity a) {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        addLang(m, sp(a).getString("asrLang", ""));
        addLang(m, "zh-CN");
        addLang(m, "zh-Hans-CN");
        addLang(m, "zh");
        try { addLang(m, Locale.getDefault().toLanguageTag()); } catch (Exception ignored) {}
        addLang(m, "en-US");
        return new ArrayList<>(m.values());
    }

    private static void addLang(LinkedHashMap<String, String> m, String tag) {
        if (tag == null) return;
        tag = tag.trim();
        if (tag.isEmpty() || tag.equalsIgnoreCase("und")) return;
        String key = tag.toLowerCase(Locale.ROOT);
        if (!m.containsKey(key)) m.put(key, tag);
    }

    private static void startAttempt(final MainActivity a, final int my,
                                     final ArrayList<String> langs, final int idx,
                                     final boolean busyRetried, final boolean noisyRetried) {
        if (my != session) return;
        final String lang = langs.get(idx);
        a.listening = true;
        lastListenStartAt = System.currentTimeMillis(); // 防连点窗口从真正开听算
        a.coreState("listening");
        if (a.wave != null) a.wave.setVisibility(View.VISIBLE);
        if (a.micBtn != null) a.micBtn.setText(noisyRetried
                ? "\uD83D\uDD34 再听一次…您说"
                : idx == 0 ? "\uD83D\uDD34 聆听中…点此重听"
                : "\uD83D\uDD34 聆听中…已切换语言重试");
        destroySr(a);
        final boolean[] done = {false}; // 本次尝试是否已终局，防 OEM 重复回调
        final float[] maxRms = {-99f};  // 本次峰值音量：区分「环境吵」与「没说话」
        try {
            SpeechRecognizer sr = SpeechRecognizer.createSpeechRecognizer(a);
            a.sr = sr;
            sr.setRecognitionListener(new RecognitionListener() {
                public void onReadyForSpeech(Bundle p) {
                    if (my != session || done[0]) return;
                    // ASR 延迟从真正开始听算起，换语言重试的耗时不算进识别延迟。
                    a.listenStart = System.currentTimeMillis();
                }
                public void onBeginningOfSpeech() {
                    if (my != session || done[0]) return;
                    modeAudioFail = 0; // 真听见声音了，麦克风通道是通的
                    if (a.micBtn != null) a.micBtn.setText("\uD83D\uDD34 聆听中…");
                }
                public void onRmsChanged(float v) {
                    if (my != session || done[0]) return;
                    if (v > maxRms[0]) maxRms[0] = v;
                    if (a.wave != null) a.wave.push((v + 2) / 12f);
                }
                public void onBufferReceived(byte[] b) {}
                public void onEndOfSpeech() {
                    if (my != session || done[0]) return;
                    Tts.lat(a, "系统ASR说完(onEndOfSpeech)", System.currentTimeMillis() - a.listenStart);
                    if (a.micBtn != null) a.micBtn.setText("\uD83D\uDD34 识别中…");
                }
                public void onPartialResults(Bundle p) {
                    if (my != session || done[0] || p == null) return;
                    ArrayList<String> r = p.getStringArrayList(
                            SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null && !r.isEmpty() && a.input != null) {
                        String t = a.hotfix(r.get(0)); // 边说边上屏，热词一并纠
                        a.input.setText(t);
                        try { a.input.setSelection(t.length()); } catch (Exception ignored) {}
                    }
                }
                public void onResults(Bundle r) {
                    if (my != session || done[0]) return;
                    done[0] = true;
                    a.lastAsrMs = System.currentTimeMillis() - a.listenStart;
                    Tts.lat(a, "系统ASR出结果→ask", a.lastAsrMs);
                    markViable(a, lang); // 能出结果 = 这门语言可用，记下来下次优先
                    terminalUi(a);
                    ArrayList<String> res = r == null ? null
                            : r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (a.input != null) a.input.setText(""); // 已消费，清掉 partial 残留
                    // 嘈杂处低置信凑数文本不执行：手动模式按没听清自动再听一次，
                    // 唤醒模式本就有「景兆」关键词门，不在此拦。无置信分不拦。
                    if (res != null && !res.isEmpty() && !res.get(0).trim().isEmpty()
                            && !a.continuous && !a.wakeMode && lowConfidence(r)) {
                        noMatch(a, my, langs, idx, busyRetried, noisyRetried, maxRms[0]);
                        return;
                    }
                    if (res != null && !res.isEmpty() && !res.get(0).trim().isEmpty()) {
                        savedDraft = null; // 识别成功，草稿已被语音取代，不再恢复
                        modeAudioFail = 0;
                        String t = a.hotfix(res.get(0).trim());
                        if (a.wakeMode && !a.continuous) {
                            if (t.contains("景兆")) {
                                String rest = t.replaceAll(".*景兆[，,]?", "").trim();
                                // 「景兆停」这类单字指令也要执行，不能只回「我在」。
                                if (!rest.isEmpty()) a.ask(rest);
                                else a.reply("我在，先生。您说，我听着。");
                            } else a.maybeContinue();
                        } else a.ask(t);
                    } else if (!a.continuous && !a.wakeMode) {
                        noMatch(a, my, langs, idx, busyRetried, noisyRetried, maxRms[0]);
                    } else {
                        a.maybeContinue();
                    }
                }
                public void onError(int e) {
                    if (my != session || done[0]) return;
                    done[0] = true;
                    recordErr(a, e, lang);
                    if (e == 12 || e == 13) {
                        // 语言包不可用/不受支持：自动换下一种语言重试，不打扰先生。
                        if (idx + 1 < langs.size()) {
                            destroySr(a);
                            if (a.micBtn != null)
                                a.micBtn.setText("\uD83D\uDD34 切换语言重试中…");
                            a.h.postDelayed(() -> startAttempt(a, my, langs, idx + 1, false, noisyRetried),
                                    RETRY_DELAY_MS);
                            return;
                        }
                        // 整条链都试过了：记失败状态，降级自录音/输入法。
                        markDead(a, "试过 " + join(langs) + " 都不可用（错误码 " + e + "）");
                        terminalUi(a);
                        fallback(a, "先生，系统识别的语言包不可用，中文、系统语言和英文我都试过了"
                                + "（错误码 " + e + "）。是这台手机的识别服务缺语言包，不是您操作的问题。");
                        return;
                    }
                    if (e == 8 && !busyRetried) {
                        // 识别器忙多半是上一个没释放干净：同语言稍等重试一次。
                        destroySr(a);
                        if (a.micBtn != null) a.micBtn.setText("\uD83D\uDD34 识别器忙，马上重试…");
                        a.h.postDelayed(() -> startAttempt(a, my, langs, idx, true, noisyRetried),
                                BUSY_RETRY_MS);
                        return;
                    }
                    terminalUi(a);
                    switch (e) {
                        case 6: case 7:
                            // 能听但没听清/没声音 = 这门语言是通的，记下来，别下次重走链。
                            markViable(a, lang);
                            if (!a.continuous && !a.wakeMode) {
                                // 吃饭手脏/走路单手：没听清别让先生再伸手点，
                                // 自动再听一次（只一次，免得嘈杂处把旁人的话听进来执行）。
                                noMatch(a, my, langs, idx, busyRetried, noisyRetried, maxRms[0]);
                            } else a.maybeContinue(); // 唤醒/连续模式靠这个续听
                            break;
                        case 9:
                            micDeniedByService(a); // 关模式+按权限状态引导（重试/去设置）
                            break;
                        case 1: case 2: case 4: case 5: case 10: case 11:
                            // 网络/服务端/客户端问题：语言链帮不上，降级（不记 asrDead，
                            // 网络恢复后下次点语音仍先试系统识别；弹窗由 fallback 节流）。
                            fallback(a, "先生，系统识别暂时用不了（" + errText(e)
                                    + "，错误码 " + e + "）。");
                            break;
                        case 3:
                            // 麦克风被占（多半在通话/录音）：连续/唤醒别每 3.5 秒
                            // 无限重试抢麦克风，连败两次就停模式并说清，通话结束
                            // 先生再点语音即可。手动则如实提示并还草稿。
                            if (a.continuous || a.wakeMode) {
                                if (++modeAudioFail >= 2) {
                                    stopModes(a); modeAudioFail = 0;
                                    a.append("景兆", "先生，麦克风一直被占着（可能在通话），"
                                            + "连续对话/唤醒先停了，免得跟通话抢。通话结束点「语音」我再听。");
                                } else a.maybeContinue();
                            } else {
                                restoreDraft(a);
                                toast(a, errText(e) + "，先生。通话或录音结束后再试。");
                            }
                            break;
                        default:
                            stopModes(a);
                            restoreDraft(a);
                            toast(a, errText(e) + "，先生。再说一次，或打字给我。");
                            break;
                    }
                }
                public void onEvent(int t, Bundle p) {}
            });
            sr.startListening(recognizeIntent(a, lang));
        } catch (SecurityException se) {
            if (!done[0]) {
                done[0] = true;
                recordErr(a, 9, lang);
                terminalUi(a);
                micDeniedByService(a); // 关模式+按权限状态引导（重试/去设置）
            }
        } catch (Exception ex) {
            if (!done[0]) {
                done[0] = true;
                recordErr(a, 5, lang);
                terminalUi(a);
                fallback(a, "先生，系统识别启动失败（" + ex.getClass().getSimpleName() + "）。");
            }
        }
    }

    private static Intent recognizeIntent(MainActivity a, String lang) {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang);
        // 允许服务在偏好语言之外兜底，而不是直接报错。
        i.putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false);
        // 优先在线识别：缺离线中文包正是错误码 12 的根源，不强求离线。
        i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, a.getPackageName());
        // 断句尾巴（2.6 收紧）：完整静音 1.2s/可能完整 0.8s——旧版 1.6/1.1s
        // 说完干等近两秒才请求大模型；句中短停顿靠 possibly 档兜底不截断。
        // 最短聆听 0.5s：「停」这类单字指令不用等满 1.2s。
        // 2.8 响应：说完尾巴 1200/800→900/550ms，少干等约 0.3s 再触发 ask
        // （离线识别尾巴已是 850ms，两条路手感一致；句中短停顿仍有余量）。
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 550);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 500);
        return i;
    }

    // ---------------------------------------------------- 嘈杂/单手/走路/吃饭

    /**
     * 手动模式没听清（错误码 6/7、空结果、低置信凑数共用）：
     * 第一次自动再听一次——吃饭手脏、走路单手时不用再伸手点按钮；
     * 只自动一次，嘈杂处反复自动听会把旁人的话听进来执行。
     * 第二次仍没听清：按峰值音量分清是「环境吵」还是「没说话」给对应建议，
     * 震动一下让不看屏的先生知道这次没成，并把输入框草稿还回去。
     * 调用前识别器已终局（terminalUi 已跑）；重试走同一会话号，
     * 先生中途点语音会自增 session，这次自动重试随即作废。
     */
    private static void noMatch(final MainActivity a, final int my,
                                final ArrayList<String> langs, final int idx,
                                final boolean busyRetried, final boolean noisyRetried,
                                float maxRms) {
        boolean noisy = maxRms >= NOISY_RMS;
        if (!noisyRetried) {
            haptic(a);
            toast(a, noisy ? "周围有点吵，先生。我再听一次，靠近麦克风慢慢说。"
                           : "没听清，先生。我再听一次，您说。");
            if (a.micBtn != null) a.micBtn.setText("\uD83D\uDD34 再听一次…您说");
            a.h.postDelayed(() -> {
                if (my != session) return; // 先生已手动重开/取消，别叠一层聆听
                Music.duckForVoice(a, 0.08f); // 自动重试同样让音乐让路
                startAttempt(a, my, langs, idx, busyRetried, true);
            }, 450);
            return;
        }
        restoreDraft(a);
        try {
            if (a.micBtn != null)
                a.micBtn.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        } catch (Exception ignored) {}
        toast(a, noisy ? "还是没听清，先生。周围太吵了，靠近些说短句，或打字给我。"
                       : "还是没听清，先生。再点语音慢慢说，或打字给我。");
        // 嘈杂建议节流进聊天区（Toast 一闪而过，走路时根本看不见）：
        // 10 分钟最多一条，不刷屏。
        if (noisy) {
            SharedPreferences sp = sp(a);
            long now = System.currentTimeMillis();
            if (now - sp.getLong("asrNoisyHintAt", 0) > MSG_THROTTLE_MS) {
                sp.edit().putLong("asrNoisyHintAt", now).apply();
                a.append("景兆", "先生，刚才周围声音大，我没听清。您可以把手机靠近些、"
                        + "避开风口说短句；实在吵就打字，我都接着。");
            }
        }
    }

    /** 有置信分且极低才算凑数；缺失/负数（不报分的 OEM）一律放行。 */
    private static boolean lowConfidence(Bundle r) {
        try {
            float[] conf = r == null ? null
                    : r.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES);
            return conf != null && conf.length > 0
                    && conf[0] >= 0f && conf[0] < LOW_CONFIDENCE;
        } catch (Exception e) {
            return false;
        }
    }

    /** 识别失败把点语音前的草稿还回输入框（partial 已覆盖它时才需要）。 */
    private static void restoreDraft(MainActivity a) {
        if (savedDraft == null) return;
        String draft = savedDraft;
        savedDraft = null;
        try {
            if (a.input != null && a.input.getText().toString().trim().isEmpty()) {
                a.input.setText(draft);
                a.input.setSelection(draft.length());
            }
        } catch (Exception ignored) {}
    }

    /** 不看屏确认：开始听/自动重试时轻震一下（吃饭、走路、口袋里都感知得到）。 */
    private static void haptic(MainActivity a) {
        try {
            if (a.micBtn != null)
                a.micBtn.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
        } catch (Exception ignored) {}
    }

    /**
     * 单手放大语音键：原尺寸是通用按钮的 44dp 高、约 70dp 宽，贴在底栏最左，
     * 右手单手拇指够它要跨过整个输入框，吃饭油手/走路颠簸时极易点偏到输入框。
     * 这里运行时放大到 52dp 高、至少 92dp 宽、字号 15，并用 TouchDelegate
     * 把可点区再向上下左各扩 10dp（右侧只扩 4dp，不抢输入框的点击）。
     * 位置在 MainActivity 布局里，本文件只改尺寸与热区，不挪布局。
     * 幂等：tag 标记后重复调用直接返回，onResume 每次调也不叠 delegate。
     */
    private static void enlargeMic(final MainActivity a) {
        try {
            if (a.micBtn == null) return;
            if (!"lane3-big-mic".equals(a.micBtn.getTag())) {
                a.micBtn.setTag("lane3-big-mic");
                a.micBtn.setMinHeight(a.dp(52));
                a.micBtn.setMinimumHeight(a.dp(52));
                a.micBtn.setMinWidth(a.dp(92));
                a.micBtn.setMinimumWidth(a.dp(92));
                a.micBtn.setTextSize(15);
                a.micBtn.setSingleLine(true);
                a.micBtn.setEllipsize(TextUtils.TruncateAt.END);
                a.micBtn.setPadding(a.dp(16), a.dp(12), a.dp(16), a.dp(12));
                a.micBtn.setContentDescription("语音说话");
            }
            // 热区扩张挂在底栏面板上（挂父行会被行高裁掉，扩了也点不到）；
            // 每次调用都按当前布局刷新矩形，横竖屏切换后下一次进门自动校准。
            final View panel = a.bottomPanel;
            if (panel == null) return;
            panel.post(() -> {
                try {
                    int[] micLoc = new int[2], panelLoc = new int[2];
                    a.micBtn.getLocationOnScreen(micLoc);
                    panel.getLocationOnScreen(panelLoc);
                    Rect r = new Rect(
                            micLoc[0] - panelLoc[0] - a.dp(10),
                            micLoc[1] - panelLoc[1] - a.dp(10),
                            micLoc[0] - panelLoc[0] + a.micBtn.getWidth() + a.dp(4),
                            micLoc[1] - panelLoc[1] + a.micBtn.getHeight() + a.dp(10));
                    panel.setTouchDelegate(new TouchDelegate(r, a.micBtn));
                } catch (Exception ignored) {}
            });
        } catch (Exception ignored) {}
    }

    // ------------------------------------------------------------------ 降级

    /**
     * 降级到自录音/输入法。reason 是给先生看的完整原因句（以「先生，」开头）。
     * 有转写接口 → 直接 recordFallback() 自录音（说明节流，不刷屏）；
     * 没接口 → 引导弹窗 24 小时最多弹一次（走 recordFallback 的对话框），
     * 其余时候直接拉起输入法 + Toast 说明，不反复弹窗。
     */
    static void fallback(MainActivity a, String reason) {
        a.listening = false;
        safeEnd(a);
        if (a.recording) { a.recordFallback(); return; } // 录音中再点语音 = 停录，静默处理
        SharedPreferences sp = sp(a);
        long now = System.currentTimeMillis();
        boolean hasAsr = !sp.getString("asrBase", "").trim().isEmpty();
        if (hasAsr) {
            if (now - sp.getLong("asrMsgAt", 0) > MSG_THROTTLE_MS) {
                sp.edit().putLong("asrMsgAt", now).apply();
                a.append("景兆", reason + "我切到自录音转写，您说完停顿一下就好。");
            } else toast(a, "自录音中，先生，您说。");
            a.recordFallback();
            return;
        }
        boolean modesWereOn = a.continuous || a.wakeMode;
        if (modesWereOn) stopModes(a); // 没转写接口时续听会反复弹窗/拉键盘，必须断开
        restoreDraft(a); // 接下来要打字/用输入法语音，先把点语音前的草稿还回去
        if (now - sp.getLong("asrGuideAt", 0) > GUIDE_POPUP_MS) {
            sp.edit().putLong("asrGuideAt", now).putLong("asrMsgAt", now).apply();
            a.append("景兆", reason + (modesWereOn ? "连续对话/唤醒先关了，免得反复弹窗。" : ""));
            a.recordFallback(); // 弹一次引导对话框（去设置 / 用输入法语音）
        } else {
            if (now - sp.getLong("asrMsgAt", 0) > MSG_THROTTLE_MS) {
                sp.edit().putLong("asrMsgAt", now).apply();
                a.append("景兆", reason
                        + (modesWereOn ? "连续对话/唤醒先关了，免得反复弹窗。" : "")
                        + "您点输入框，用键盘上的麦克风说话就好；或在设置里填语音转写接口，之后点语音我自录音。");
            }
            toast(a, "先生，用键盘上的麦克风说话，或去设置填转写接口。");
            showIme(a);
        }
    }

    private static void showIme(MainActivity a) {
        try {
            if (a.input == null) return;
            a.input.requestFocus();
            InputMethodManager imm = (InputMethodManager)
                    a.getSystemService(MainActivity.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(a.input, 0);
        } catch (Exception ignored) {}
    }

    private static void stopModes(MainActivity a) {
        a.continuous = false;
        a.wakeMode = false;
    }

    // -------------------------------------------------------------- 状态记录

    private static SharedPreferences sp(MainActivity a) {
        return a.sp != null ? a.sp
                : a.getSharedPreferences("hermes", MainActivity.MODE_PRIVATE);
    }

    /** 这门语言确认可用（出结果/没听清/没声音都算）：记 asrLang 并清失败状态。 */
    private static void markViable(MainActivity a, String lang) {
        try {
            sp(a).edit().putString("asrLang", lang)
                    .putLong("asrOkAt", System.currentTimeMillis())
                    .putBoolean("asrDead", false).apply();
        } catch (Exception ignored) {}
    }

    private static void recordErr(MainActivity a, int code, String lang) {
        try {
            sp(a).edit().putInt("asrErr", code)
                    .putLong("asrErrAt", System.currentTimeMillis())
                    .putString("asrErrLang", lang).apply();
        } catch (Exception ignored) {}
    }

    private static void markDead(MainActivity a, String why) {
        try {
            sp(a).edit().putBoolean("asrDead", true)
                    .putLong("asrDeadAt", System.currentTimeMillis())
                    .putString("asrDeadWhy", why)
                    .putString("asrDeadSvc", servicePkg(a)).apply();
        } catch (Exception ignored) {}
    }

    /** asrDead 是否仍有效：冷却期内且识别服务没换过。过期/换服务则清掉、重新探测。 */
    private static boolean deadValid(MainActivity a) {
        SharedPreferences sp = sp(a);
        if (!sp.getBoolean("asrDead", false)) return false;
        long at = sp.getLong("asrDeadAt", 0);
        if (at > 0 && System.currentTimeMillis() - at > DEAD_COOLDOWN_MS) {
            sp.edit().putBoolean("asrDead", false).apply();
            return false;
        }
        String deadSvc = sp.getString("asrDeadSvc", "");
        String nowSvc = servicePkg(a);
        if (!deadSvc.isEmpty() && !nowSvc.isEmpty() && !deadSvc.equals(nowSvc)) {
            sp.edit().putBoolean("asrDead", false).apply();
            return false;
        }
        return true;
    }

    /** 当前识别服务包名：先读系统默认语音输入设置，再按 RecognitionService 意图解析。 */
    static String servicePkg(MainActivity a) {
        try {
            String flat = Settings.Secure.getString(a.getContentResolver(),
                    "voice_recognition_service");
            if (flat != null && !flat.isEmpty()) {
                ComponentName cn = ComponentName.unflattenFromString(flat);
                if (cn != null) return cn.getPackageName();
            }
        } catch (Exception ignored) {}
        try {
            Intent i = new Intent("android.speech.RecognitionService");
            ResolveInfo ri = a.getPackageManager().resolveService(i, 0);
            if (ri != null && ri.serviceInfo != null) return ri.serviceInfo.packageName;
            List<ResolveInfo> list = a.getPackageManager().queryIntentServices(i, 0);
            if (list != null && !list.isEmpty() && list.get(0).serviceInfo != null)
                return list.get(0).serviceInfo.packageName;
        } catch (Exception ignored) {}
        return "";
    }

    private static String serviceLabel(MainActivity a, String pkg) {
        try {
            PackageManager pm = a.getPackageManager();
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (Exception e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ 工具

    private static void destroySr(MainActivity a) {
        if (a.sr != null) {
            try { a.sr.cancel(); } catch (Exception ignored) {}
            try { a.sr.destroy(); } catch (Exception ignored) {}
            a.sr = null;
        }
    }

    /** 终局 UI：停聆听态并释放识别器（及时还麦克风，少触发错误码 8）。 */
    private static void terminalUi(MainActivity a) {
        a.listening = false;
        destroySr(a);
        safeEnd(a);
    }

    private static void safeEnd(MainActivity a) {
        try {
            if (a.wave != null && a.micBtn != null) a.endListen();
            else a.coreState("idle");
        } catch (Exception ignored) {}
    }

    private static void toast(MainActivity a, String s) {
        try { Toast.makeText(a, s, Toast.LENGTH_SHORT).show(); } catch (Exception ignored) {}
    }

    private static String join(ArrayList<String> langs) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < langs.size(); i++) {
            if (i > 0) sb.append("/");
            sb.append(langs.get(i));
        }
        return sb.toString();
    }

    private static String fmtTime(long t) {
        return new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date(t));
    }
}
