package com.zhaofan.hermes;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

/**
 * 日程提醒通知（上课/睡觉/吃饭审计后分三档，判定见 Tts.reminderMode）：
 *   白天正常时段：提示音 + 轻震动，不弹横幅（旧版 HIGH 渠道会横幅+响铃，
 *                 上课时手机一亮一响全班都看得见）；
 *   上课/饭点/震动模式：只震动不响铃，口袋里能感觉到，教室里不吵人；
 *   深夜/勿扰/静音/手动安静：静默通知，只躺在通知栏，明早先生自己看。
 * 吃药/闹钟类紧急提醒深夜也只震动，绝不在睡梦里响铃。
 * 注：震动需要 manifest 声明 VIBRATE 权限，未声明时系统会忽略震动（不崩）。
 */
public class ReminderReceiver extends BroadcastReceiver {

    private static final String CH_NORMAL = "jingzhao_remind";
    private static final String CH_VIBE = "jingzhao_remind_vibe";
    private static final String CH_SILENT = "jingzhao_remind_silent";
    private static final long[] VIBE = {0, 200, 120, 200}; // 两下轻震，不像来电那样催命

    public void onReceive(Context c, Intent i) {
        String text = i.getStringExtra("text");
        if (text == null) text = "提醒时间到了";
        boolean urgent = i.getBooleanExtra("urgent", false);
        long at = i.getLongExtra("at", System.currentTimeMillis());
        int mode = Tts.reminderMode(c, System.currentTimeMillis(), urgent);

        NotificationManager nm = (NotificationManager)
                c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        String channel = mode == Tts.REMIND_SILENT ? CH_SILENT
                : mode == Tts.REMIND_VIBE ? CH_VIBE : CH_NORMAL;
        if (Build.VERSION.SDK_INT >= 26) {
            // 渠道一旦建好重要性/声音就改不动，旧的高重要性渠道直接删掉换新三档，
            // 免得先生在系统设置里看到两个「景兆提醒」分不清。
            try { nm.deleteNotificationChannel("jingzhao"); } catch (Exception ignored) {}
            NotificationChannel normal = new NotificationChannel(
                    CH_NORMAL, "景兆提醒", NotificationManager.IMPORTANCE_DEFAULT);
            normal.setDescription("日程提醒：白天有提示音，上课/饭点只震动，深夜静默");
            // 提示音走通知音量而非媒体音量：媒体静音看视频时提醒照样能听见，
            // 提醒也不会跟着媒体音量拉满吓一跳。渠道声音建好后改不动，必须建时定。
            normal.setSound(Settings.System.DEFAULT_NOTIFICATION_URI,
                    new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build());
            normal.enableVibration(true);
            normal.setVibrationPattern(VIBE);
            nm.createNotificationChannel(normal);

            NotificationChannel vibe = new NotificationChannel(
                    CH_VIBE, "景兆提醒（只震动）", NotificationManager.IMPORTANCE_DEFAULT);
            vibe.setSound(null, null);
            vibe.enableVibration(true);
            vibe.setVibrationPattern(VIBE);
            nm.createNotificationChannel(vibe);

            NotificationChannel silent = new NotificationChannel(
                    CH_SILENT, "景兆提醒（静默）", NotificationManager.IMPORTANCE_LOW);
            silent.setSound(null, null);
            silent.enableVibration(false);
            silent.setShowBadge(false);
            nm.createNotificationChannel(silent);
        }

        // id 按内容+原定时间算：同一条提醒重发是更新，不同提醒不互相顶掉
        // （旧版用毫秒取模，撞号时会把上一条未看的提醒覆盖掉）。
        int id = (text + "@" + at).hashCode() & 0x3fffffff;
        Intent open = new Intent(c, MainActivity.class);
        open.setData(Uri.parse("jingzhao://remind/" + id)); // 让每条的 PendingIntent 互不串扰
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, id, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, channel) : new Notification.Builder(c);
        b.setContentTitle("景兆 · 提醒")
         .setContentText("先生，" + text)
         .setStyle(new Notification.BigTextStyle().bigText("先生，" + text)) // 长提醒不截断
         .setSmallIcon(android.R.drawable.ic_dialog_info)
         .setContentIntent(pi)
         .setAutoCancel(true)
         .setOnlyAlertOnce(true)
         .setCategory(Notification.CATEGORY_REMINDER)
         // 锁屏只显示「景兆 · 提醒」，内容解锁才看——课桌上/饭桌上不露先生的事
         .setVisibility(Notification.VISIBILITY_PRIVATE)
         .setWhen(at)
         .setShowWhen(true);
        if (mode == Tts.REMIND_SILENT) {
            b.setSound(null);
            b.setVibrate(null);
            b.setDefaults(0);
            b.setPriority(Notification.PRIORITY_LOW);
        } else if (mode == Tts.REMIND_VIBE) {
            b.setSound(null);
            b.setVibrate(VIBE);
            b.setPriority(Notification.PRIORITY_DEFAULT);
        } else {
            b.setSound(Settings.System.DEFAULT_NOTIFICATION_URI);
            b.setVibrate(VIBE);
            b.setDefaults(Notification.DEFAULT_LIGHTS);
            b.setPriority(Notification.PRIORITY_DEFAULT);
        }
        nm.notify(id, b.build());
    }
}
