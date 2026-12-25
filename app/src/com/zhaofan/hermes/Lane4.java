package com.zhaofan.hermes;

import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.NotificationManager;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.StatFs;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 路4 手机管家：应用使用统计 / 清理缓存引导 / 勿扰 / 亮度 / 截屏分享 / 手机状态。
 * 原则：能真做的真做并回读验证；权限不足一律如实说明并引导去系统设置页，绝不假装成功。
 * 接入方式（由主线完成，本文件不改 MainActivity）：
 *   ask() 里在 deviceCmd 前后加： if (Lane4.handle(this, s)) return;
 *   menu() 里加一项「手机管家」点击调 Lane4.menu(this);
 */
public class Lane4 {

    // ================= 入口 =================

    public static boolean handle(MainActivity a, String s) {
        if (a == null || s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        try {
            // 1 应用使用统计
            if (has(t, "使用时长", "使用统计", "屏幕使用", "应用使用", "用了多久", "玩了多久",
                    "使用排行", "时长排行", "今天用了什么", "手机用了多久", "玩手机多久")) {
                usageTop(a); return true;
            }
            // 2 清理缓存（大小只统计；清理真清本App）
            if (has(t, "缓存大小", "缓存多大", "缓存占", "多少缓存")) { cacheInfo(a, false); return true; }
            if (has(t, "清理缓存", "清缓存", "缓存清理", "清理垃圾", "清一下缓存", "清一清缓存")) {
                cacheInfo(a, true); return true;
            }
            // 3 勿扰
            if (t.contains("勿扰")) { dndCmd(a, t); return true; }
            // 4 亮度（「亮度伤眼吗」这类提问不劫持）
            if (t.contains("亮度") && !(t.contains("伤眼") || t.contains("为什么"))) { brightnessCmd(a, t); return true; }
            // 5 截屏分享（只截本App当前界面）
            if ((t.contains("截屏") || t.contains("截图分享") || t.equals("截图")
                    || t.contains("截个图") || t.contains("截一张图"))
                    && !t.contains("怎么") && !t.contains("如何")) {
                screenshotShare(a, 0); return true;
            }
            // 6 省电模式（真生效：停核心动画+模型闲置释放+规划走本地+波形降帧）
            if (has(t, "省电模式", "省电", "省流量", "低电量模式")
                    && !has(t, "为什么", "伤电池", "伤不伤")) { powerSaveCmd(a, t); return true; }
            // 7 手机状态 / 手机管家菜单
            if (t.contains("手机管家") && !has(t, "状态", "信息")) { menu(a); return true; }
            if (has(t, "手机状态", "手机信息", "设备状态", "存储空间", "还剩多少存储",
                    "内存使用", "还剩多少内存", "内存还剩", "网络状态", "什么网络", "连的什么网",
                    "网络类型")) {
                phoneStatus(a); return true;
            }
        } catch (Exception e) {
            a.reply("先生，这项我没执行成功" + (e.getMessage() == null ? "" : "：" + e.getMessage())
                    + "。我没有假装完成，您再试一次或从菜单里点手机管家。");
            return true;
        }
        return false;
    }

    public static void menu(MainActivity a) {
        String dnd = "未知";
        try {
            NotificationManager nm = (NotificationManager) a.getSystemService(Context.NOTIFICATION_SERVICE);
            dnd = nm != null ? filterName(nm.getCurrentInterruptionFilter()) : "未知";
        } catch (Exception ignored) {}
        String[] items = {
            "今日应用使用时长 Top10",
            "清理缓存（真清景兆自己的，其他App引导去系统清）",
            "勿扰模式（当前：" + dnd + "）",
            "亮度调节（当前系统约 " + (systemBrightnessPct(a) < 0 ? "未知" : systemBrightnessPct(a) + "%") + "）",
            "截屏分享（截景兆当前界面存相册）",
            "手机状态（电量/存储/内存/网络）",
            "省电模式（当前：" + (a.sp.getBoolean("powerSave", false) ? "开" : "关") + "）"
        };
        a.hudShow(a.hud("手机管家").setAdapter(a.hudAdapter(items), (d, w) -> {
            switch (w) {
                case 0: usageTop(a); break;
                case 1: cacheInfo(a, true); break;
                case 2: dndDialog(a); break;
                case 3: brightnessDialog(a); break;
                case 4: screenshotShare(a, 450); break; // 等菜单收起再截，免得把菜单截进去
                case 5: phoneStatus(a); break;
                case 6: setPowerSave(a, !a.sp.getBoolean("powerSave", false)); break;
            }
        }));
    }

    private static boolean has(String t, String... keys) {
        for (String k : keys) if (t.contains(k)) return true;
        return false;
    }

    /** 长报告：全文进聊天记录+弹窗，只口头播一句摘要，免得 TTS 念一长串数字。 */
    private static void report(MainActivity a, String title, String body, String speakShort) {
        a.append("景兆", body);
        a.hudShow(a.hud(title).setView(a.hudBody(body)).setPositiveButton("知道了", null));
        if (speakShort != null && !speakShort.isEmpty()) a.speak(speakShort);
    }

    private static void openSettings(MainActivity a, Intent i, String failMsg) {
        try { a.startActivity(i); }
        catch (Exception e) {
            try { a.startActivity(new Intent(Settings.ACTION_SETTINGS)); }
            catch (Exception e2) { a.append("景兆", failMsg); }
        }
    }

    // ================= 1 应用使用统计 =================

    private static boolean hasUsageAccess(MainActivity a) {
        try {
            AppOpsManager ops = (AppOpsManager) a.getSystemService(Context.APP_OPS_SERVICE);
            if (ops == null) return false;
            int mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                    android.os.Process.myUid(), a.getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) { return false; }
    }

    private static void usageTop(MainActivity a) {
        if (Build.VERSION.SDK_INT < 21) {
            a.reply("先生，这台手机系统太旧，没有应用使用统计接口，我读不到各App时长。");
            return;
        }
        if (!hasUsageAccess(a)) {
            String msg = "先生，我现在还没有「使用情况访问」权限，读不到各App用了多久，也不会编数字给您。\n\n"
                    + "点下面按钮去系统设置，在列表里找到「景兆」打开开关，回来再说一次「使用时长」就行。";
            a.append("景兆", msg);
            a.speak("先生，还没有使用情况访问权限。我带您去系统设置里打开，回来再问我。");
            a.hudShow(a.hud("需要授权：使用情况访问").setView(a.hudBody(msg))
                    .setPositiveButton("去系统设置打开", (d, w) ->
                            openSettings(a, new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS),
                                    "先生，设置页没打开。您手动去：设置 → 应用 → 特殊应用权限 → 使用情况访问，找到景兆打开。"))
                    .setNegativeButton("先不", null));
            return;
        }
        // 后台查，避免卡界面
        new Thread(() -> {
            String body; String speakShort;
            try {
                UsageStatsManager usm = (UsageStatsManager) a.getSystemService(Context.USAGE_STATS_SERVICE);
                Calendar cal = Calendar.getInstance();
                cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0);
                cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0);
                long start = cal.getTimeInMillis(), now = System.currentTimeMillis();
                Map<String, UsageStats> map = usm.queryAndAggregateUsageStats(start, now);
                List<UsageStats> list = new ArrayList<>();
                long total = 0;
                if (map != null) for (UsageStats u : map.values()) {
                    long fg = u.getTotalTimeInForeground();
                    if (fg > 0) { list.add(u); total += fg; }
                }
                Collections.sort(list, new Comparator<UsageStats>() {
                    public int compare(UsageStats x, UsageStats y) {
                        return Long.compare(y.getTotalTimeInForeground(), x.getTotalTimeInForeground());
                    }
                });
                if (list.isEmpty()) {
                    body = "先生，权限是开着的，但系统今天还没统计到任何App的前台使用时长。刚授权的话系统要过一会儿才有数据，晚点再问我。";
                    speakShort = "先生，系统今天还没统计到使用时长，晚点再问我。";
                } else {
                    StringBuilder sb = new StringBuilder();
                    sb.append("先生，今天（0点到现在）各App前台使用时长 Top")
                      .append(Math.min(10, list.size())).append("，合计约 ").append(fmtDur(total)).append("：\n");
                    int n = Math.min(10, list.size());
                    for (int i = 0; i < n; i++) {
                        UsageStats u = list.get(i);
                        sb.append(i + 1).append(". ").append(appLabel(a, u.getPackageName()))
                          .append("  ").append(fmtDur(u.getTotalTimeInForeground())).append("\n");
                    }
                    sb.append("\n（数据来自系统使用统计，按天分桶聚合，可能有几分钟延迟；后台播放、画中画不计入前台时长。）");
                    body = sb.toString();
                    speakShort = "先生，今天用得最多的是" + appLabel(a, list.get(0).getPackageName())
                            + "，约" + fmtDur(list.get(0).getTotalTimeInForeground())
                            + "。前十名我列在屏幕上了。";
                }
            } catch (Exception e) {
                body = "先生，使用统计读取失败：" + e.getMessage() + "。权限可能被系统收回了，您去设置里确认景兆的「使用情况访问」还开着。";
                speakShort = "先生，使用统计读取失败，详情在屏幕上。";
            }
            final String b = body, spk = speakShort;
            a.h.post(() -> report(a, "今日应用使用时长", b, spk));
        }).start();
    }

    private static String appLabel(MainActivity a, String pkg) {
        try {
            ApplicationInfo ai = a.getPackageManager().getApplicationInfo(pkg, 0);
            CharSequence label = a.getPackageManager().getApplicationLabel(ai);
            if (label != null && label.length() > 0) return label.toString();
        } catch (Exception ignored) {
            // Android 11+ 包可见性限制下查不到名字时如实显示包名（manifest 加 QUERY_ALL_PACKAGES 可解）
        }
        return pkg;
    }

    private static String fmtDur(long ms) {
        long sec = ms / 1000;
        if (sec < 60) return sec + "秒";
        long min = sec / 60;
        if (min < 60) return min + "分钟";
        return (min / 60) + "小时" + (min % 60) + "分钟";
    }

    // ================= 2 清理缓存引导 =================

    private static List<File> cacheDirs(MainActivity a) {
        List<File> dirs = new ArrayList<>();
        try { if (a.getCacheDir() != null) dirs.add(a.getCacheDir()); } catch (Exception ignored) {}
        // 不清 codeCacheDir：运行中删代码缓存可能让系统重新优化甚至闪退
        try { File ext = a.getExternalCacheDir(); if (ext != null) dirs.add(ext); } catch (Exception ignored) {}
        return dirs;
    }

    private static long dirSize(File f) { return dirSize(f, 0); }
    private static long dirSize(File f, int depth) {
        if (f == null || depth > 12 || !f.exists()) return 0;
        if (f.isFile()) return f.length();
        long sum = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) sum += dirSize(k, depth + 1);
        return sum;
    }

    /** 删目录内容（保留目录本身），返回删除是否全部成功。 */
    private static boolean deleteContents(File f) { return deleteContents(f, 0); }
    private static boolean deleteContents(File f, int depth) {
        if (depth > 12) return false;
        boolean ok = true;
        File[] kids = f.listFiles();
        if (kids == null) return true;
        for (File k : kids) {
            if (k.isDirectory()) { if (!deleteContents(k, depth + 1)) ok = false; }
            if (!k.delete()) ok = false;
        }
        return ok;
    }

    private static void cacheInfo(MainActivity a, boolean doClear) {
        a.append("景兆", doClear ? "先生，我来清景兆自己的缓存，稍等。" : "先生，我统计一下景兆的缓存大小，稍等。");
        new Thread(() -> {
            List<File> dirs = cacheDirs(a);
            long before = 0;
            for (File d : dirs) before += dirSize(d);
            long after = before; boolean allOk = true;
            if (doClear) {
                for (File d : dirs) if (!deleteContents(d)) allOk = false;
                after = 0;
                for (File d : dirs) after += dirSize(d);
            }
            long modelBytes = dirSize(new File(a.getFilesDir(), "asr-zh"))
                    + dirSize(new File(a.getFilesDir(), "tts-fanchen"));
            final long b = before, af = after, mb = modelBytes;
            final boolean ok = allOk;
            a.h.post(() -> {
                StringBuilder sb = new StringBuilder();
                if (doClear) {
                    sb.append("先生，景兆自己的缓存已清理：清理前 ").append(fmtSize(b))
                      .append("，清理后 ").append(fmtSize(af))
                      .append("，实际腾出 ").append(fmtSize(Math.max(0, b - af))).append("。\n");
                    if (!ok) sb.append("（有少量文件正被占用没删掉，重启景兆后再清一次即可。）\n");
                    sb.append("只清了缓存目录，您的记忆、设置、账号都没动。\n\n");
                } else {
                    sb.append("先生，景兆自己的缓存现在是 ").append(fmtSize(b)).append("。\n\n");
                }
                if (mb > 0) sb.append("另外离线语音模型文件占 ").append(fmtSize(mb))
                        .append("，那是识别和发声的本体，不在缓存里，清缓存不会动它，删了就没离线语音了。\n\n");
                sb.append("其他App的缓存我清不了——安卓不允许一个App删别家App的缓存，"
                        + "市面上说能一键全清的多半是假的。真要清，得去系统存储设置里逐个App点「清除缓存」，"
                        + "我可以带您过去。");
                String body = sb.toString();
                a.append("景兆", body);
                a.speak(doClear
                        ? "先生，景兆自己的缓存清好了，腾出" + fmtSize(Math.max(0, b - af))
                          + "。其他App的缓存安卓不让我清，我带您去系统存储设置。"
                        : "先生，景兆的缓存是" + fmtSize(b) + "，详情在屏幕上。");
                a.hudShow(a.hud(doClear ? "缓存清理" : "缓存大小").setView(a.hudBody(body))
                        .setPositiveButton("去系统存储设置清其他App", (d, w) ->
                                openSettings(a, new Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
                                        "先生，存储设置页没打开。您手动去：设置 → 存储，逐个App点清除缓存。"))
                        .setNeutralButton(doClear ? "再清一次本App" : "清本App缓存",
                                (d, w) -> cacheInfo(a, true))
                        .setNegativeButton("知道了", null));
            });
        }).start();
    }

    private static String fmtSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.CHINA, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.CHINA, "%.1f MB", mb);
        return String.format(Locale.CHINA, "%.2f GB", mb / 1024.0);
    }

    // ================= 3 勿扰模式 =================

    private static String filterName(int f) {
        switch (f) {
            case NotificationManager.INTERRUPTION_FILTER_ALL: return "关（全部通知正常响）";
            case NotificationManager.INTERRUPTION_FILTER_PRIORITY: return "开（仅优先通知）";
            case NotificationManager.INTERRUPTION_FILTER_NONE: return "完全静音（连闹钟都不响）";
            case NotificationManager.INTERRUPTION_FILTER_ALARMS: return "仅闹钟";
            default: return "未知";
        }
    }

    private static void dndCmd(MainActivity a, String t) {
        if (has(t, "关勿扰", "关闭勿扰", "取消勿扰", "退出勿扰", "勿扰关")) {
            setDnd(a, NotificationManager.INTERRUPTION_FILTER_ALL); return;
        }
        if (has(t, "完全勿扰", "全静音", "彻底勿扰")) {
            setDnd(a, NotificationManager.INTERRUPTION_FILTER_NONE); return;
        }
        if (has(t, "只留闹钟", "仅闹钟")) {
            setDnd(a, NotificationManager.INTERRUPTION_FILTER_ALARMS); return;
        }
        if (has(t, "开勿扰", "打开勿扰", "开启勿扰", "勿扰开", "进入勿扰")) {
            setDnd(a, NotificationManager.INTERRUPTION_FILTER_PRIORITY); return;
        }
        dndDialog(a); // 只说「勿扰模式」：报当前状态并给按钮
    }

    private static void dndDialog(MainActivity a) {
        NotificationManager nm = (NotificationManager) a.getSystemService(Context.NOTIFICATION_SERVICE);
        String cur = nm != null ? filterName(nm.getCurrentInterruptionFilter()) : "未知";
        boolean granted = nm != null && nm.isNotificationPolicyAccessGranted();
        String msg = "先生，勿扰当前是：" + cur + "。\n"
                + (granted ? "权限已开，我可以直接帮您切换。"
                           : "但景兆还没有「勿扰模式访问」权限，现在还切换不了，点任意一项我带您去授权。");
        a.append("景兆", msg);
        String[] items = {"开勿扰（仅优先通知，闹钟照响）", "关勿扰（全部通知正常）",
                          "完全静音（连闹钟都不响，慎用）", "仅闹钟"};
        int[] filters = {NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                         NotificationManager.INTERRUPTION_FILTER_ALL,
                         NotificationManager.INTERRUPTION_FILTER_NONE,
                         NotificationManager.INTERRUPTION_FILTER_ALARMS};
        LinearLayout lay = new LinearLayout(a);
        lay.setOrientation(LinearLayout.VERTICAL);
        lay.setPadding(a.dp(20), a.dp(8), a.dp(20), a.dp(4));
        lay.addView(a.tv(msg, 15, MainActivity.HUD_SUB));
        final android.app.AlertDialog[] holder = new android.app.AlertDialog[1];
        for (int i = 0; i < items.length; i++) {
            final int f = filters[i];
            android.widget.Button b = a.btn(items[i]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = a.dp(8); b.setLayoutParams(lp);
            b.setOnClickListener(v -> { if (holder[0] != null) holder[0].dismiss(); setDnd(a, f); });
            lay.addView(b);
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.addView(lay);
        holder[0] = a.hudShow(a.hud("勿扰模式").setView(sv).setNegativeButton("取消", null));
    }

    private static void setDnd(MainActivity a, int filter) {
        NotificationManager nm = (NotificationManager) a.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) { a.reply("先生，这台手机读不到通知服务，勿扰切换不了。"); return; }
        if (!nm.isNotificationPolicyAccessGranted()) {
            String msg = "先生，景兆还没有「勿扰模式访问」权限，所以勿扰还没切换，我不假装成功。\n\n"
                    + "点下面按钮去系统设置，在列表里找到「景兆」打开开关，回来再说一次「开勿扰」就行。";
            a.append("景兆", msg);
            a.speak("先生，还没有勿扰权限。我带您去系统设置里打开，回来再说一次。");
            a.hudShow(a.hud("需要授权：勿扰模式访问").setView(a.hudBody(msg))
                    .setPositiveButton("去系统设置打开", (d, w) ->
                            openSettings(a, new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS),
                                    "先生，设置页没打开。您手动去：设置 → 应用 → 特殊应用权限 → 勿扰模式访问，找到景兆打开。"))
                    .setNegativeButton("先不", null));
            return;
        }
        try {
            nm.setInterruptionFilter(filter);
            int now = nm.getCurrentInterruptionFilter(); // 回读验证，不凭调用就报成功
            if (now == filter) {
                a.reply("先生，勿扰已切换为：" + filterName(now) + "。"
                        + (filter == NotificationManager.INTERRUPTION_FILTER_PRIORITY
                           ? "星标联系人和您设的优先应用仍可能响，闹钟照常。" : ""));
            } else {
                a.reply("先生，我发出了切换指令，但系统回读仍是：" + filterName(now)
                        + "，没真正切过去。可能是厂商系统限制，您从下拉通知栏手动切一下。");
            }
        } catch (SecurityException se) {
            a.reply("先生，系统拒绝了切换（权限被收回）。您去设置里确认景兆的「勿扰模式访问」还开着。");
        } catch (Exception e) {
            a.reply("先生，勿扰切换失败：" + e.getMessage());
        }
    }

    // ================= 4 亮度调节 =================

    private static int systemBrightnessPct(MainActivity a) {
        try {
            int v = Settings.System.getInt(a.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS, 128);
            return Math.max(1, Math.min(100, Math.round(v * 100f / 255f)));
        } catch (Exception e) { return -1; }
    }

    private static boolean autoBrightness(MainActivity a) {
        try {
            return Settings.System.getInt(a.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                    == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC;
        } catch (Exception e) { return false; }
    }

    private static void brightnessCmd(MainActivity a, String t) {
        if (has(t, "自动亮度", "恢复自动", "亮度自动")) { setAutoBrightness(a); return; }
        Integer pct = parseExplicitPercent(t); // 50% / 百分之50 / 百分之五十，优先级最高
        if (pct == null) {
            int cur = systemBrightnessPct(a);
            if (cur < 0) cur = 50;
            if (has(t, "调高", "亮一点", "大一点", "高一点", "再亮")) pct = Math.min(100, cur + 20);
            else if (has(t, "调低", "暗一点", "小一点", "低一点", "再暗")) pct = Math.max(1, cur - 20);
            else if (has(t, "最高", "最亮")) pct = 100;
            else if (has(t, "最低", "最暗")) pct = 1;
            else if (has(t, "多少", "当前", "现在")) {
                a.reply("先生，系统亮度现在约 " + cur + "%，"
                        + (autoBrightness(a) ? "自动亮度开着，会随环境光变化。" : "手动模式。")
                        + "说「亮度调到50%」我直接帮您调。");
                return;
            } else pct = parseLoosePercent(t); // 调到五十 / 亮度80
        }
        if (pct == null) { brightnessDialog(a); return; }
        applyBrightness(a, pct);
    }

    /** 明确百分比：「50%」「百分之50」「百分之五十」；没有返回 null。 */
    private static Integer parseExplicitPercent(String t) {
        Matcher m = Pattern.compile("(\\d{1,3})\\s*(%|％)").matcher(t);
        if (m.find()) return clampPct(Integer.parseInt(m.group(1)));
        m = Pattern.compile("百分之\\s*(\\d{1,3})").matcher(t);
        if (m.find()) return clampPct(Integer.parseInt(m.group(1)));
        m = Pattern.compile("百分之\\s*([零一二两三四五六七八九十百]+)").matcher(t);
        if (m.find()) {
            Integer v = parseChineseNum(m.group(1));
            if (v != null) return clampPct(v);
        }
        return null;
    }

    /** 宽松解析：「调到五十」「亮度80」；中文数字必须跟在调到/设为等词后，防误吞「亮一点」的「一」。 */
    private static Integer parseLoosePercent(String t) {
        Matcher m = Pattern.compile("(?:调到|调成|设为|改成|到)\\s*([零一二两三四五六七八九十百]+)").matcher(t);
        if (m.find()) {
            Integer v = parseChineseNum(m.group(1));
            if (v != null && v >= 0 && v <= 100) return clampPct(v);
        }
        m = Pattern.compile("(\\d{1,3})").matcher(t);
        if (m.find()) return clampPct(Integer.parseInt(m.group(1)));
        return null;
    }

    private static int clampPct(int v) { return Math.max(0, Math.min(100, v)); }

    private static Integer parseChineseNum(String s) {
        // 只处理 0-100：一百 / 五十 / 五十五 / 十五 / 十 / 五
        if (s.equals("一百") || s.equals("百")) return 100;
        String chars = "零一二两三四五六七八九";
        int[] vals = {0, 1, 2, 2, 3, 4, 5, 6, 7, 8, 9};
        java.util.HashMap<Character, Integer> map = new java.util.HashMap<>();
        for (int i = 0; i < chars.length(); i++) map.put(chars.charAt(i), vals[i]);
        try {
            if (s.startsWith("一百") && s.length() == 3 && map.containsKey(s.charAt(2)))
                return 100 + map.get(s.charAt(2));
            if (s.contains("十")) {
                String[] parts = s.split("十", -1);
                int tens = parts[0].isEmpty() ? 1 : map.get(parts[0].charAt(0));
                int ones = parts.length > 1 && !parts[1].isEmpty() ? map.get(parts[1].charAt(0)) : 0;
                return tens * 10 + ones;
            }
            if (s.length() == 1 && map.containsKey(s.charAt(0))) return map.get(s.charAt(0));
        } catch (Exception ignored) {}
        return null;
    }

    private static void brightnessDialog(MainActivity a) {
        int cur = systemBrightnessPct(a);
        if (cur < 0) cur = 50;
        final float origWindow = a.getWindow().getAttributes().screenBrightness;
        LinearLayout lay = new LinearLayout(a);
        lay.setOrientation(LinearLayout.VERTICAL);
        lay.setPadding(a.dp(20), a.dp(8), a.dp(20), a.dp(4));
        final TextView label = a.tv("亮度 " + cur + "%（拖动时先预览景兆窗口，点应用才改系统）",
                15, MainActivity.HUD_SUB);
        lay.addView(label);
        final SeekBar bar = new SeekBar(a);
        bar.setMax(99); bar.setProgress(cur - 1);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                int pct = p + 1;
                label.setText("亮度 " + pct + "%（拖动时先预览景兆窗口，点应用才改系统）");
                setWindowBrightness(a, pct);
            }
            public void onStartTrackingTouch(SeekBar sb) {}
            public void onStopTrackingTouch(SeekBar sb) {}
        });
        lay.addView(bar);
        if (!Settings.System.canWrite(a)) {
            lay.addView(a.tv("注意：还没授予「修改系统设置」权限，点应用只能改景兆窗口，改不了全系统，我会带您去授权。",
                    13, MainActivity.HUD_DIM));
        }
        android.app.AlertDialog dlg = a.hudShow(a.hud("亮度调节").setView(lay)
                .setPositiveButton("应用", (d, w) -> applyBrightness(a, bar.getProgress() + 1))
                .setNeutralButton("恢复自动", (d, w) -> { restoreWindowBrightness(a, origWindow); setAutoBrightness(a); })
                .setNegativeButton("取消", (d, w) -> restoreWindowBrightness(a, origWindow)));
        // 返回键/点外面取消时也要恢复预览亮度，不能把预览留着
        dlg.setOnCancelListener(d -> restoreWindowBrightness(a, origWindow));
    }

    private static void setWindowBrightness(MainActivity a, int pct) {
        WindowManager.LayoutParams lp = a.getWindow().getAttributes();
        lp.screenBrightness = Math.max(0.01f, Math.min(1f, pct / 100f)); // 下限1%防黑屏找不到路
        a.getWindow().setAttributes(lp);
    }

    private static void restoreWindowBrightness(MainActivity a, float orig) {
        WindowManager.LayoutParams lp = a.getWindow().getAttributes();
        lp.screenBrightness = orig;
        a.getWindow().setAttributes(lp);
    }

    private static void applyBrightness(MainActivity a, int pct) {
        pct = clampPct(pct);
        int eff = Math.max(1, pct); // 0% 会黑屏，按最低1%执行并如实说明
        setWindowBrightness(a, eff); // 窗口亮度无需权限，先真生效
        if (!Settings.System.canWrite(a)) {
            String msg = "先生，景兆窗口亮度已调到 " + eff + "%（只在景兆里生效）。"
                    + (pct == 0 ? "您说的0%会黑屏，我按最低1%执行。" : "")
                    + "\n但全系统亮度还没改——景兆没有「修改系统设置」权限，我不假装改了。"
                    + "\n点下面按钮去授权，回来再说一次「亮度调到" + eff + "%」，我就把系统亮度一起改。";
            a.append("景兆", msg);
            a.speak("先生，窗口亮度调好了。系统亮度还需要授权，我带您去打开。");
            Intent i = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:" + a.getPackageName()));
            a.hudShow(a.hud("需要授权：修改系统设置").setView(a.hudBody(msg))
                    .setPositiveButton("去系统设置授权", (d, w) ->
                            openSettings(a, i, "先生，授权页没打开。您手动去：设置 → 应用 → 特殊应用权限 → 修改系统设置，找到景兆打开。"))
                    .setNegativeButton("只改窗口就行", null));
            return;
        }
        try {
            Settings.System.putInt(a.getContentResolver(), Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
            int v = Math.max(1, Math.min(255, Math.round(eff * 255f / 100f)));
            boolean okPut = Settings.System.putInt(a.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS, v);
            int back = systemBrightnessPct(a); // 回读验证
            if (okPut && Math.abs(back - eff) <= 2) {
                a.reply("先生，亮度调好了：系统亮度 " + back + "%（手动模式），景兆窗口同步。"
                        + (pct == 0 ? "0%会黑屏，我按最低1%执行。" : ""));
            } else {
                a.reply("先生，窗口亮度已调到 " + eff + "%，但系统亮度回读是 " + back
                        + "%，没完全对上，可能是厂商系统接管了。您下拉通知栏确认一下。");
            }
        } catch (Exception e) {
            a.reply("先生，窗口亮度已调到 " + eff + "%，但系统亮度写入失败：" + e.getMessage());
        }
    }

    private static void setAutoBrightness(MainActivity a) {
        restoreWindowBrightness(a, -1f); // 窗口恢复跟随系统
        if (!Settings.System.canWrite(a)) {
            String msg = "先生，景兆窗口已恢复跟随系统亮度。但把系统切回自动亮度需要「修改系统设置」权限，现在还没切，我不假装成功。点下面按钮去授权，回来再说一次「自动亮度」。";
            a.append("景兆", msg);
            a.speak("先生，恢复自动亮度还需要授权，我带您去打开。");
            Intent i = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                    Uri.parse("package:" + a.getPackageName()));
            a.hudShow(a.hud("需要授权：修改系统设置").setView(a.hudBody(msg))
                    .setPositiveButton("去系统设置授权", (d, w) ->
                            openSettings(a, i, "先生，授权页没打开。您手动去：设置 → 应用 → 特殊应用权限 → 修改系统设置，找到景兆打开。"))
                    .setNegativeButton("先不", null));
            return;
        }
        try {
            boolean ok = Settings.System.putInt(a.getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS_MODE,
                    Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC);
            a.reply(ok && autoBrightness(a)
                    ? "先生，已恢复自动亮度，会随环境光变化。"
                    : "先生，我发出了指令但回读还没变成自动，可能是厂商系统接管了，您下拉通知栏确认一下。");
        } catch (Exception e) {
            a.reply("先生，自动亮度切换失败：" + e.getMessage());
        }
    }

    // ================= 5 截屏分享 =================

    private static void screenshotShare(MainActivity a, int delayMs) {
        Runnable job = () -> {
            Bitmap bmp = null;
            try {
                View v = a.getWindow().getDecorView();
                // 按规格走 decorView 绘图缓存
                v.setDrawingCacheEnabled(true);
                v.buildDrawingCache();
                Bitmap cache = v.getDrawingCache();
                if (cache != null && cache.getWidth() > 0 && cache.getHeight() > 0) {
                    bmp = Bitmap.createBitmap(cache);
                }
                v.setDrawingCacheEnabled(false);
                if (bmp == null) { // 缓存拿不到时退而把 decorView 画到 Bitmap，仍是真截本App界面
                    if (v.getWidth() <= 0 || v.getHeight() <= 0) throw new Exception("界面还没画出来");
                    bmp = Bitmap.createBitmap(v.getWidth(), v.getHeight(), Bitmap.Config.ARGB_8888);
                    v.draw(new Canvas(bmp));
                }
                final Bitmap shot = bmp;
                new Thread(() -> {
                    Uri uri = null; String err = null;
                    try { uri = saveToAlbum(a, shot); }
                    catch (Exception e) { err = e.getMessage(); }
                    final Uri u = uri; final String er = err;
                    a.h.post(() -> {
                        if (u == null) {
                            a.reply("先生，截屏没存进相册：" + er
                                    + "。安卓10以下需要存储权限，您在系统设置里给景兆开存储权限后再试；我没有假装存好。");
                            return;
                        }
                        a.append("景兆", "先生，截屏已存入相册（Pictures/景兆），分享窗口打开了，您选发给谁。"
                                + "\n（只截了景兆当前界面，安卓不让我截其他App；若画面发黑，多半是核心 WebView 硬件加速的限制，告诉我，我换截法。）");
                        a.speak("先生，截屏存好相册了，分享窗口打开了。");
                        Intent share = new Intent(Intent.ACTION_SEND);
                        share.setType("image/jpeg");
                        share.putExtra(Intent.EXTRA_STREAM, u);
                        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        try { a.startActivity(Intent.createChooser(share, "分享截屏")); }
                        catch (Exception e) {
                            a.append("景兆", "先生，分享窗口没打开（" + e.getMessage()
                                    + "），但图已经在相册 Pictures/景兆 里，您可以从相册发。");
                        }
                    });
                }).start();
            } catch (Exception e) {
                a.reply("先生，截屏失败：" + e.getMessage() + "。我没有假装截好，您再说一次试试。");
            }
        };
        if (delayMs > 0) a.h.postDelayed(job, delayMs); else job.run();
    }

    private static Uri saveToAlbum(MainActivity a, Bitmap bmp) throws Exception {
        String name = "JingZhao_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.CHINA)
                .format(new Date()) + ".jpg"; // JPEG: 编码快、文件小，低端机不卡
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/景兆");
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = a.getContentResolver().insert(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new Exception("相册插入失败");
            try {
                OutputStream out = a.getContentResolver().openOutputStream(uri);
                if (out == null) throw new Exception("相册写入流打不开");
                boolean ok = bmp.compress(Bitmap.CompressFormat.JPEG, 85, out);
                out.close();
                if (!ok) throw new Exception("图片编码失败");
            } catch (Exception e) {
                try { a.getContentResolver().delete(uri, null, null); } catch (Exception ignored) {}
                throw e;
            }
            cv.clear();
            cv.put(MediaStore.MediaColumns.IS_PENDING, 0);
            a.getContentResolver().update(uri, cv, null, null);
            return uri;
        }
        // 安卓9及以下：写公共 Pictures 并登记 MediaStore（需要 WRITE_EXTERNAL_STORAGE，manifest 限 maxSdk 28）
        File dir = new File(Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_PICTURES), "景兆");
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("相册目录建不了（多半是没存储权限）");
        File f = new File(dir, name);
        FileOutputStream out = new FileOutputStream(f);
        boolean ok = bmp.compress(Bitmap.CompressFormat.JPEG, 85, out);
        out.close();
        if (!ok) throw new Exception("图片编码失败");
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        cv.put(MediaStore.MediaColumns.DATA, f.getAbsolutePath());
        Uri uri = a.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
        if (uri == null) throw new Exception("图已写到 " + f.getAbsolutePath() + "，但相册登记失败");
        return uri;
    }

    // ================= 6 省电模式 =================

    private static void powerSaveCmd(MainActivity a, String t) {
        boolean cur = a.sp.getBoolean("powerSave", false);
        if (has(t, "关省电", "关闭省电", "退出省电", "省电关", "不用省电", "取消省电")) {
            setPowerSave(a, false); return;
        }
        if (has(t, "开省电", "打开省电", "开启省电", "省电开", "进入省电", "省点电", "省流量")) {
            setPowerSave(a, true); return;
        }
        // 只问状态/怎么省电：如实报当前状态和它到底省在哪，不擅自切换
        a.reply("先生，省电模式现在是" + (cur ? "开" : "关") + "的。开着时：核心动画暂停、"
                + "离线语音模型闲置就释放省内存、规划走本地不发请求、聆听波形降帧。"
                + "说「开省电模式」或「关省电模式」我就切换。"
                + (a.wakeMode || a.continuous
                        ? "提醒一句：唤醒/连续监听现在开着，那是耗电大头，省电模式也压不住它，"
                          + "不用时记得在菜单里关掉。" : ""));
    }

    static void setPowerSave(MainActivity a, boolean on) {
        a.sp.edit().putBoolean("powerSave", on).apply();
        try {
            if (a.core != null)
                a.core.evaluateJavascript("setPaused(" + (on ? "true" : "false") + ")", null);
        } catch (Exception ignored) {}
        if (on) { // 立刻释放闲置模型，不等超时；正在听/念的本轮不受影响，结束后按省电节奏释放
            OfflineAsr.releaseIdleNow();
            OfflineTts.releaseIdleNow();
        }
        a.reply(on
                ? "先生，省电模式开了：核心动画已暂停，闲置的离线语音模型已释放省内存，"
                  + "之后规划走本地不发请求、新闻搜索走缓存压缩、聆听波形降帧。"
                  + (a.wakeMode || a.continuous
                        ? "但唤醒/连续监听还开着，那才是耗电大头，不用时在菜单里关掉最省。" : "")
                : "先生，省电模式关了，核心动画恢复，模型按普通节奏常驻，连聊更跟手。");
    }

    // ================= 7 手机状态 =================

    private static void phoneStatus(MainActivity a) {
        StringBuilder sb = new StringBuilder("先生，手机状态（实时读取）：\n");

        // 电量
        String battSpeak = "";
        try {
            Intent bi = a.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bi != null) {
                int level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int pct = (level >= 0 && scale > 0) ? Math.round(level * 100f / scale) : -1;
                int status = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                int plugged = bi.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                int temp = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
                int volt = bi.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1);
                String st = status == BatteryManager.BATTERY_STATUS_CHARGING ? "充电中"
                        : status == BatteryManager.BATTERY_STATUS_FULL ? "已充满"
                        : status == BatteryManager.BATTERY_STATUS_DISCHARGING ? "放电中"
                        : status == BatteryManager.BATTERY_STATUS_NOT_CHARGING ? "未充电" : "状态未知";
                String plug = plugged == BatteryManager.BATTERY_PLUGGED_AC ? "（电源适配器）"
                        : plugged == BatteryManager.BATTERY_PLUGGED_USB ? "（USB）"
                        : plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS ? "（无线充）" : "";
                sb.append("电量：").append(pct >= 0 ? pct + "%" : "读不到")
                  .append("，").append(st).append(plug);
                if (temp > 0) sb.append("，电池温度 ").append(String.format(Locale.CHINA, "%.1f℃", temp / 10f));
                if (volt > 0) sb.append("，电压 ").append(String.format(Locale.CHINA, "%.2fV", volt / 1000f));
                sb.append("\n");
                battSpeak = pct >= 0 ? "电量" + pct + "%" + st + "，" : "";
            } else sb.append("电量：读不到\n");
        } catch (Exception e) { sb.append("电量：读取失败（").append(e.getMessage()).append("）\n"); }

        // 存储（内部存储分区）
        String storeSpeak = "";
        try {
            StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
            long total = fs.getTotalBytes(), avail = fs.getAvailableBytes();
            int usedPct = total > 0 ? (int) Math.round((total - avail) * 100.0 / total) : -1;
            sb.append("存储：可用 ").append(fmtSize(avail)).append(" / 总 ").append(fmtSize(total))
              .append("（已用 ").append(usedPct).append("%）\n");
            storeSpeak = "存储还剩" + fmtSize(avail) + "，";
        } catch (Exception e) { sb.append("存储：读取失败（").append(e.getMessage()).append("）\n"); }

        // 内存
        try {
            ActivityManager am = (ActivityManager) a.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            int usedPct = mi.totalMem > 0
                    ? (int) Math.round((mi.totalMem - mi.availMem) * 100.0 / mi.totalMem) : -1;
            sb.append("内存：可用 ").append(fmtSize(mi.availMem)).append(" / 总 ").append(fmtSize(mi.totalMem))
              .append("（已用 ").append(usedPct).append("%）")
              .append(mi.lowMemory ? "，系统已报低内存" : "").append("\n");
        } catch (Exception e) { sb.append("内存：读取失败（").append(e.getMessage()).append("）\n"); }

        // 网络
        String net = networkDesc(a);
        sb.append("网络：").append(net).append("\n");

        // 省电与离线模型常驻（低端机最关心：模型占着内存没有）
        sb.append("省电模式：").append(a.sp.getBoolean("powerSave", false) ? "开" : "关")
          .append("；离线识别模型").append(OfflineAsr.isLoaded() ? "常驻中" : "未加载/已释放")
          .append("，离线语音模型").append(OfflineTts.isLoaded() ? "常驻中" : "未加载/已释放")
          .append("\n");
        try {
            android.os.Debug.MemoryInfo dmi = new android.os.Debug.MemoryInfo();
            android.os.Debug.getMemoryInfo(dmi);
            sb.append("景兆自身占用：约 ").append(fmtSize(dmi.getTotalPss() * 1024L)).append("\n");
        } catch (Exception ignored) {}

        // 机型/系统（顺带，真实读取）
        sb.append("机型：").append(Build.MANUFACTURER).append(" ").append(Build.MODEL)
          .append("，安卓 ").append(Build.VERSION.RELEASE)
          .append("，CPU ").append(Runtime.getRuntime().availableProcessors()).append(" 核");

        report(a, "手机状态", sb.toString(),
                "先生，" + battSpeak + storeSpeak + "网络是" + net + "。详情列在屏幕上了。");
    }

    private static String networkDesc(MainActivity a) {
        try {
            ConnectivityManager cm = (ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "读不到（无连接服务）";
            String type = null;
            boolean validated = false, metered = false, hasInternetCap = false;
            if (Build.VERSION.SDK_INT >= 23) {
                Network n = cm.getActiveNetwork();
                if (n == null) return "无连接（飞行模式或没网）";
                NetworkCapabilities cap = cm.getNetworkCapabilities(n);
                if (cap != null) {
                    String under = cap.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "Wi-Fi"
                            : cap.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "移动数据"
                            : cap.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ? "有线网络"
                            : cap.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) ? "蓝牙共享" : null;
                    // VPN 叠在 Wi-Fi/流量之上，两个 transport 会同时为真，不能只报底层
                    type = cap.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                            ? "VPN" + (under != null ? "（底层" + under + "）" : "") : under;
                    hasInternetCap = cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
                    validated = cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                    metered = !cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
                }
            }
            // 补充子类型（如 LTE/5G NR），只需 ACCESS_NETWORK_STATE
            try {
                NetworkInfo ni = cm.getActiveNetworkInfo();
                if (ni == null || !ni.isConnected()) {
                    if (type == null) return "无连接";
                } else {
                    String sub = ni.getSubtypeName();
                    if (type == null) type = ni.getTypeName();
                    if (sub != null && !sub.isEmpty() && !"UNKNOWN".equalsIgnoreCase(sub)
                            && "移动数据".equals(type)) type = type + "（" + sub + "）";
                }
            } catch (Exception ignored) {}
            if (type == null) type = "已连接（类型未知）";
            StringBuilder sb = new StringBuilder(type);
            if (Build.VERSION.SDK_INT >= 23) {
                sb.append(validated ? "，互联网已验证可用"
                        : hasInternetCap ? "，已连上但互联网未验证（可能没外网）" : "，无互联网能力");
                if (metered) sb.append("，计费网络");
            }
            return sb.toString();
        } catch (SecurityException se) {
            return "读不到（缺 ACCESS_NETWORK_STATE 权限，manifest 加上即可）";
        } catch (Exception e) {
            return "读取失败（" + e.getMessage() + "）";
        }
    }
}
