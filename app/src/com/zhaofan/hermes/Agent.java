package com.zhaofan.hermes;

import android.content.Intent;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.BatteryManager;
import android.content.IntentFilter;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import org.json.JSONArray;
import org.json.JSONObject;

/** 超越博主的智能体能力：全控/屏幕理解/跨App任务/实时翻译耳机/健康感知。 */
public class Agent {

    public static void menu(MainActivity a) {
        a.translateMode = a.sp.getBoolean("translateMode", a.translateMode);
        MainActivity.VItem[] items = {
            new MainActivity.VItem("CONTROL","手机全控（无障碍）","开启后能看屏幕、点按滑动、跨 App 执行",
                AgentService.instance != null ? "已开启" : "未开启"),
            new MainActivity.VItem("CONTROL","看屏幕（屏幕理解）","读当前屏幕文字并解释",null),
            new MainActivity.VItem("CONTROL","跨 App 任务示例","如「打开抖音点搜索」「打开微信点发现」",null),
            new MainActivity.VItem("CONTROL","实时翻译耳机","说中文，英文念给您听","开/关：" + (a.translateMode ? "开" : "关")),
            new MainActivity.VItem("CONTROL","健康播报","步数 · 心率 · 电量状态",null),
            new MainActivity.VItem("DISPLAY","核心形态切换","莫比乌斯 / 立环 / 光环 / 无限 / 散开 / 聚能",null),
            new MainActivity.VItem("DISPLAY","动态壁纸","把景兆核心设为动态壁纸",null),
            new MainActivity.VItem("DISPLAY","桌面小部件说明","长按桌面添加景兆小部件",null),
            new MainActivity.VItem("BRIEF","播报简报","时间 · 地点 · 真实天气 · 提醒",null),
            new MainActivity.VItem("BRIEF","自动接话","回复后顺着接一句，沉默时轻轻开口",
                followEnabled(a) ? "开" : "关"),
            new MainActivity.VItem("BRIEF","安静两小时","两小时内不主动开口",null),
        };
        a.showVizorMenu("AGENT CONTROL", "智能体 · 全控", items, w -> {
            switch (w) {
                case 0: guideAccessibility(a); break;
                case 1: screenUnderstand(a); break;
                case 2: a.append("景兆", "先生，跨App任务这样说：「打开抖音点搜索」「打开微信点发现」「返回」「回到桌面」「往下滑」。先开全控，我就能替您操作。"); break;
                case 3: a.translateMode = !a.translateMode;
                    a.sp.edit().putBoolean("translateMode", a.translateMode).apply();
                    a.append("景兆", a.translateMode ? "实时翻译耳机已开，先生。点语音说中文，我译成英文念给您听；再说一句继续。说「关翻译」也能关。" : "实时翻译耳机已关，先生。");
                    a.speak(a.translateMode ? "实时翻译耳机已开，先生。" : "实时翻译耳机已关，先生。"); break;
                case 4: health(a); break;
                case 5: a.cycleMorph(); break;
                case 6: try { a.startActivity(new Intent(android.app.WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
                        .putExtra(android.app.WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                            new android.content.ComponentName(a, CoreWallpaper.class))); }
                    catch (Exception e) { a.append("景兆", "先生，去系统设置搜「动态壁纸」选景兆核心。"); } break;
                case 7: a.append("景兆", "先生，长按桌面空白处 → 小部件 → 景兆 HERMES，拖到桌面即可。点小部件直接打开我。"); break;
                case 8: briefing(a); break;
                case 9: setFollowEnabled(a, !followEnabled(a));
                    a.append("景兆", followEnabled(a)
                        ? "自动接话已开，先生。我会在回复后顺着往下接一句，沉默久了也会轻轻开口；安静时段不打扰。"
                        : "自动接话已关，先生。我只答您问的，不主动往下接了。"); break;
                case 10: quietFor(a, 2 * 3600000L);
                    a.append("景兆", "好的，先生。接下来两小时我安安静静守着，不主动开口；您喊我，我立刻在。"); break;
            }
        });
    }

    static void guideAccessibility(MainActivity a) {
        if (AgentService.instance != null) { a.append("景兆", "先生，手机全控已经开着，我能看屏幕、替您点按滑动了。"); return; }
        a.hudShow(a.hud("开启手机全控").setMessage(
            "先生，开启后我能：看懂当前屏幕、替您点按钮滑动、跨App执行任务。\n\n路径：系统设置 → 无障碍（或搜「无障碍」）→ 已安装的应用 → 景兆 → 开启。\n\n只在您下指令时操作，不会自己乱点。")
            .setPositiveButton("去开启", (d, w) -> {
                try { a.startActivity(new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)); }
                catch (Exception e) { a.append("景兆", "先生，去系统设置搜「无障碍」开启景兆。"); } })
            .setNegativeButton("先不", null));
    }

    static void screenUnderstand(MainActivity a) {
        if (AgentService.instance == null) { guideAccessibility(a); return; }
        String text = AgentService.instance.screenText();
        if (text.isEmpty()) {
            a.append("景兆", "先生，当前屏幕没读到文字。可能是图片/视频页面、锁屏，"
                    + "或全控刚开启还没生效。切到有文字的页面再让我看，或在无障碍里确认景兆是开着的。");
            return;
        }
        boolean truncated = text.length() > 1200;
        a.append("景兆 · 屏幕", truncated ? text.substring(0, 1200) + "\n…（太长，只列前一部分）" : text);
        a.speak(truncated ? "先生，屏幕内容很多，我把前一部分列在上面了。"
                : "先生，屏幕内容我读到了，列在上面了。");
    }

    /**
     * 跨App/全控指令。返回回复文本，null=不是全控指令。
     * 注意「点」不能见字就抢：「有点累」「一点」「快点」「点歌」都是正常聊天，
     * 只有明确的点按说法（点击/点一下/点开/以「点」开头/打开…点…）才算全控指令。
     */
    public static String handle(MainActivity a, String s) {
        if (a == null || s == null) return null;
        a.translateMode = a.sp.getBoolean("translateMode", a.translateMode);
        if (s.contains("关翻译") || s.contains("关闭翻译")) {
            a.translateMode = false;
            a.sp.edit().putBoolean("translateMode", false).apply();
            return "实时翻译耳机已关，先生。";
        }
        if (s.contains("开翻译") || s.contains("打开翻译耳机")) {
            a.translateMode = true;
            a.sp.edit().putBoolean("translateMode", true).apply();
            return "实时翻译耳机已开，先生。点语音说中文，我译成英文念给您听。";
        }
        // —— 自动接话 / 简报指令（明确说法才接管，不抢正常聊天）——
        String t = s.trim();
        if (t.contains("播报简报") || t.contains("念简报") || t.equals("简报")
                || t.contains("今日简报") || t.contains("晨间简报") || t.contains("晚间简报")
                || t.equals("汇报一下") || t.contains("汇报一下现在")
                || t.equals("播报一下") || t.contains("现在什么情况")) { briefing(a); return ""; }
        if (t.contains("安静一会儿") || t.contains("安静两小时") || t.contains("别主动说话")
                || t.contains("别接话了") || t.contains("不要接话")) {
            quietFor(a, 2 * 3600000L);
            return "好的，先生。接下来两小时我安安静静守着，不主动开口；您喊我，我立刻在。";
        }
        if (t.contains("关闭自动接话") || t.contains("关掉接话")) {
            setFollowEnabled(a, false); return "自动接话已关，先生。我只答您问的。";
        }
        if (t.contains("打开自动接话") || t.contains("恢复接话") || t.contains("可以接话了")) {
            setFollowEnabled(a, true);
            a.sp.edit().remove("agentQuietUntil").apply();
            return "好，先生。接话恢复，我会顺着您的话往下聊，沉默久了也会轻轻开口。";
        }
        if (t.equals("然后呢") || t.equals("接着说") || t.equals("继续说")
                || t.contains("刚才说到哪")) {
            // 有模型时交给模型顺着上下文展开（contextForPrompt 已带上文）；本地模式才用承接句兜底。
            boolean hasModel = !a.sp.getString("key", "").isEmpty()
                    && !a.sp.getBoolean("localMode", false);
            if (!hasModel) return continuationLine(a);
        }
        // —— 2.8 本地直达：时间/日期/电量/语速音色不走大模型，零首字等待 ——
        String local = localDirect(a, t);
        if (local != null) return local;
        if (s.contains("看屏幕") || s.contains("屏幕上有什么") || s.contains("读屏幕")) { screenUnderstand(a); return ""; }
        if (s.contains("健康") && (s.contains("播报") || s.contains("状态") || s.contains("报告"))) { health(a); return ""; }
        String clickTarget = clickTargetOf(s);
        boolean needControl = clickTarget != null || s.equals("返回") || s.contains("返回上一页")
            || s.contains("回到桌面") || s.equals("回桌面")
            || s.contains("往下滑") || s.contains("往上滑")
            || s.equals("下滑") || s.equals("上滑");
        if (!needControl) return null;
        if (AgentService.instance == null) { guideAccessibility(a); return "先生，先开手机全控，我才能替您操作。"; }
        AgentService svc = AgentService.instance;
        if (s.equals("返回") || s.contains("返回上一页"))
            return svc.back() ? "已返回，先生。" : "返回没成功，先生。可能已经在最上层了。";
        if (s.contains("回到桌面") || s.equals("回桌面"))
            return svc.home() ? "已回桌面，先生。" : "回桌面没成功，先生。再说一次试试。";
        if (s.contains("往下滑") || s.equals("下滑"))
            return svc.scroll(true) ? "滑下去了，先生。" : "滑动没成功，先生。当前页面可能滑不动。";
        if (s.contains("往上滑") || s.equals("上滑"))
            return svc.scroll(false) ? "滑上去了，先生。" : "滑动没成功，先生。当前页面可能滑不动。";
        if (clickTarget != null && !clickTarget.isEmpty()) {
            boolean ok = svc.clickText(clickTarget);
            return ok ? "已点「" + clickTarget + "」，先生。"
                    : "先生，当前屏幕没找到「" + clickTarget + "」。它可能还没加载出来，"
                      + "或名字和屏幕上写的不一样，您看一眼屏幕上的字再告诉我。";
        }
        return null;
    }

    /**
     * 本地直达指令（窄匹配，防抢正常聊天）：问时间/日期/星期/电量，
     * 以及调语速/音色/试听。命中即本地回复，不付大模型首字延迟。
     * 返回 null=不是本地指令，照常走后面的链。
     */
    static String localDirect(MainActivity a, String t) {
        String q = t.replaceAll("[。！？!?，,\\s]+$", "");
        // 带具体事项的问法（几点开会/下星期几考试）不是报时，交回正常链。
        if (q.matches(".*(开会|提醒|闹钟|出发|考试|上课|下周|下星期|明天|后天|预约).*")
                && !q.contains("语速") && !q.contains("声音")) return null;
        java.util.Calendar c = java.util.Calendar.getInstance();
        if (q.matches(".*(现在几点|几点了|几点钟|什么时间|报时).*") && q.length() <= 12) {
            return String.format(java.util.Locale.CHINA,
                    "先生，现在是%d点%02d分。", c.get(java.util.Calendar.HOUR_OF_DAY),
                    c.get(java.util.Calendar.MINUTE));
        }
        if (q.matches(".*(今天几号|今天日期|几月几号|星期几|周几).*") && q.length() <= 12) {
            String[] wk = {"日", "一", "二", "三", "四", "五", "六"};
            return String.format(java.util.Locale.CHINA, "先生，今天是%d月%d号，星期%s。",
                    c.get(java.util.Calendar.MONTH) + 1,
                    c.get(java.util.Calendar.DAY_OF_MONTH),
                    wk[c.get(java.util.Calendar.DAY_OF_WEEK) - 1]);
        }
        if (q.matches(".*(电量多少|还剩多少电|电池电量).*") && q.length() <= 12) {
            try {
                Intent bi = a.registerReceiver(null,
                        new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                int lvl = bi != null ? bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) : -1;
                int scale = bi != null ? bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100) : 100;
                if (lvl >= 0 && scale > 0)
                    return "先生，电量还剩百分之" + Math.round(lvl * 100f / scale) + "。";
            } catch (Exception ignored) {}
            return "先生，电量这一下没读到。";
        }
        // 语速/音色口头调节：改 sp 立即生效（云 speed 映射、离线净语速、降调系数）。
        if (q.contains("说快一点") || q.contains("语速快一点") || q.contains("说话快一点")) {
            float r = Math.min(1.25f, a.sp.getFloat("rate", 0.95f) + 0.07f);
            a.sp.edit().putFloat("rate", r).apply();
            return "好的，先生，我说快一点。";
        }
        if (q.contains("说慢一点") || q.contains("语速慢一点") || q.contains("说话慢一点")) {
            float r = Math.max(0.75f, a.sp.getFloat("rate", 0.95f) - 0.07f);
            a.sp.edit().putFloat("rate", r).apply();
            return "好的，先生，我放慢一点，慢慢说。";
        }
        if (q.contains("声音低沉一点") || q.contains("声音再低一点") || q.contains("低沉一点")) {
            float d = Math.max(0.88f, a.sp.getFloat("ttsDeep", 0.94f) - 0.02f);
            int p = Math.max(-6, a.sp.getInt("ttsPitch", 0) - 1);
            a.sp.edit().putFloat("ttsDeep", d).putInt("ttsPitch", p).apply();
            return "好的，先生，声音再低沉一点。";
        }
        if (q.contains("恢复原声") || q.contains("声音恢复默认") || q.contains("按博主的声音")
                || q.contains("按原作者的声音")) {
            // 回到原作者参数：MiniMax 精英青年 speed1.12/pitch0；离线降调 0.94、语速默认。
            a.sp.edit().remove("ttsSpeed").putInt("ttsPitch", 0)
                    .putFloat("ttsDeep", 0.94f).putFloat("rate", 0.95f).apply();
            return "好的，先生，已恢复原作者的声音参数。云端是精英青年音色，"
                    + "离线是内置男声调低沉——博主本人的声线不在仓库里，我没法克隆真人声音。";
        }
        if (q.equals("试听声音") || q.equals("试听一下声音")) {
            Tts.test(a);
            return "";
        }
        return null;
    }

    /** 提取明确点按指令的目标文字；不是点按指令返回 null。 */
    static String clickTargetOf(String s) {
        String t = s.trim();
        String[] verbs = {"点击", "点一下", "点开", "点按"};
        for (String v : verbs) {
            int i = t.indexOf(v);
            if (i >= 0) return cleanTarget(t.substring(i + v.length()));
        }
        if (t.startsWith("点") && t.length() > 1
                && !t.startsWith("点歌") && !t.startsWith("点外卖") && !t.startsWith("点餐"))
            return cleanTarget(t.substring(1));
        // 「打开抖音点搜索」：打开 App 的部分由 MainActivity 指令链处理，这里取点按目标
        if (t.contains("打开")) {
            int i = t.lastIndexOf("点");
            if (i > 0 && i < t.length() - 1) return cleanTarget(t.substring(i + 1));
        }
        return null;
    }

    private static String cleanTarget(String s) {
        String t = s.replaceAll("^[「『\"' ]+", "").replaceAll("[」』\"'。！？，, ]+$", "").trim();
        return t.isEmpty() ? null : t;
    }

    static void health(MainActivity a) {
        Intent bi = a.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int lvl = bi != null ? bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) : -1;
        int scale = bi != null ? bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100) : 100;
        int pct = lvl >= 0 && scale > 0 ? lvl * 100 / scale : -1;
        int temp = bi != null ? bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10 : 0;
        int battStatus = bi != null ? bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1) : -1;
        boolean charging = battStatus == BatteryManager.BATTERY_STATUS_CHARGING
                || battStatus == BatteryManager.BATTERY_STATUS_FULL;
        SensorManager sm = (SensorManager) a.getSystemService(MainActivity.SENSOR_SERVICE);
        Sensor step = sm != null ? sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) : null;
        Sensor hr = sm != null ? sm.getDefaultSensor(Sensor.TYPE_HEART_RATE) : null;
        StringBuilder sb = new StringBuilder("健康播报，先生。");
        if (pct >= 0) {
            sb.append("\n电量 ").append(pct).append("%")
              .append(charging ? "，正在充电" : pct < 20 ? "，有点低了，记得充电" : "");
            if (temp > 0) sb.append("，电池温度 ").append(temp).append("℃")
                    .append(temp >= 42 ? "，有点烫，先别边充边玩" : "");
            sb.append("。");
        } else {
            sb.append("\n电量没读到，先生。");
        }
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        sb.append(hour >= 23 || hour < 6 ? "\n夜深了，建议休息，屏幕亮度我可以帮您调低。" :
                  hour < 11 ? "\n早上好，记得吃早餐，活动活动。" : "\n久坐记得起身走走，喝口水。");
        if (step == null && hr == null) {
            sb.append("\n这台手机没有步数/心率传感器，我只能报电量和作息提醒，不编造健康数据。");
            a.append("景兆", sb.toString()); a.speak(sb.toString()); return;
        }
        // 步数和心率都读：等两个都到或 2.5 秒超时，再统一播报（旧版先到一个就报，另一个被丢掉）。
        final boolean[] done = {false};
        final String[] stepTxt = {null}, hrTxt = {null};
        SensorEventListener lis = new SensorEventListener() {
            public void onSensorChanged(SensorEvent e) {
                if (done[0]) return;
                if (e.sensor.getType() == Sensor.TYPE_STEP_COUNTER)
                    stepTxt[0] = "\n开机以来累计步数 " + (long) e.values[0] + " 步（不是今天单日的）。";
                if (e.sensor.getType() == Sensor.TYPE_HEART_RATE && e.values[0] > 0)
                    hrTxt[0] = "\n心率 " + (int) e.values[0] + " 次/分。";
                if ((step == null || stepTxt[0] != null) && (hr == null || hrTxt[0] != null))
                    finish();
            }
            public void onAccuracyChanged(Sensor s, int acc) {}
            void finish() {
                if (done[0]) return; done[0] = true;
                sm.unregisterListener(this);
                if (stepTxt[0] != null) sb.append(stepTxt[0]);
                if (hrTxt[0] != null) sb.append(hrTxt[0]);
                if (stepTxt[0] == null && hrTxt[0] == null)
                    sb.append("\n步数/心率传感器暂时没读数，先生（心率可能需要身体传感器权限）。");
                a.h.post(() -> { a.append("景兆", sb.toString()); a.speak(sb.toString()); });
            }
        };
        if (step != null) sm.registerListener(lis, step, SensorManager.SENSOR_DELAY_NORMAL);
        if (hr != null) sm.registerListener(lis, hr, SensorManager.SENSOR_DELAY_NORMAL);
        a.h.postDelayed(() -> {
            if (done[0]) return;
            // 超时也统一收尾，把已读到的那部分报出来，不无限等
            done[0] = true;
            sm.unregisterListener(lis);
            if (stepTxt[0] != null) sb.append(stepTxt[0]);
            if (hrTxt[0] != null) sb.append(hrTxt[0]);
            if (stepTxt[0] == null && hrTxt[0] == null)
                sb.append("\n步数/心率传感器暂时没读数，先生（心率可能需要身体传感器权限）。");
            a.append("景兆", sb.toString()); a.speak(sb.toString());
        }, 2500);
    }

    /**
     * 主动关心决策（供 MainActivity.proactiveTick 每分钟调用，或菜单打开时自查）：
     * 返回要说的话，null=现在不用打扰。规则：开关关/深夜已提醒过/2 小时内提醒过
     * 都不触发；低电量未充电、久未互动（白天 3 小时+）、情绪低落疲惫、深夜，
     * 按优先级取一条，并落盘节流。接线：String care = Agent.proactiveCheck(this);
     * if (care != null) reply(care);
     */
    public static String proactiveCheck(MainActivity a) {
        if (a == null || !a.sp.getBoolean("proactive", true)) return null;
        if (System.currentTimeMillis() < a.sp.getLong("agentQuietUntil", 0)) return null; // 先生说了安静，就真的安静
        long now = System.currentTimeMillis();
        if (now - a.sp.getLong("careLastAt", 0) < 2 * 3600000L) return null;
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        String day = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA)
                .format(new java.util.Date());
        Intent bi = a.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        int lvl = bi != null ? bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) : -1;
        int battStatus = bi != null ? bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1) : -1;
        boolean charging = battStatus == BatteryManager.BATTERY_STATUS_CHARGING
                || battStatus == BatteryManager.BATTERY_STATUS_FULL;
        String msg = null;
        if (lvl >= 0 && lvl < 20 && !charging
                && !day.equals(a.sp.getString("careBattDay", ""))) {
            msg = "先生，手机电量只剩百分之" + lvl + "了，还没在充电。记得插上，我守着。";
            a.sp.edit().putString("careBattDay", day).apply();
        } else if ((hour >= 23 || hour < 5)
                && !day.equals(a.sp.getString("careNightDay", ""))) {
            msg = "先生，夜深了。我在这儿守着，您早点休息，明天我还在。";
            a.sp.edit().putString("careNightDay", day).apply();
        } else if (hour >= 8 && hour < 10
                && !day.equals(a.sp.getString("careMorningDay", ""))) {
            msg = "早上好，先生。"
                    + new java.text.SimpleDateFormat("HH:mm", java.util.Locale.CHINA)
                            .format(new java.util.Date())
                    + "，南昌。今天有什么安排，我来记下。";
            a.sp.edit().putString("careMorningDay", day).apply();
        } else if (("疲惫".equals(a.emotion) || "低落".equals(a.emotion))
                && hour >= 8 && hour < 23) {
            msg = "疲惫".equals(a.emotion)
                    ? "先生，您听起来有些累了。先喝口水，休息十分钟，我在这儿守着。要我放首轻一点的歌吗？"
                    : "先生，我在。慢慢说，发生了什么，我陪您一起理。";
        } else {
            long last = a.sp.getLong("lastActive", 0);
            if (last > 0 && now - last > 3 * 3600000L && hour >= 9 && hour < 22)
                msg = "先生，好久没说话了。状态还好吗？需要我选首歌，还是陪您聊两句。";
        }
        if (msg != null) a.sp.edit().putLong("careLastAt", now).apply();
        return msg;
    }

    /** 实时翻译耳机：中文→英文译文播报（MyMemory 免费接口），失败如实说人话。 */
    public static void translateEarphone(MainActivity a, String zh) {
        if (zh == null || zh.trim().isEmpty()) {
            a.append("景兆", "先生，我没听清要翻译的话。再说一次。");
            a.maybeContinue();
            return;
        }
        a.append("先生", zh);
        new Thread(() -> {
            try {
                String url = "https://api.mymemory.translated.net/get?q="
                    + URLEncoder.encode(zh, "UTF-8") + "&langpair=zh-CN|en";
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(8000); c.setReadTimeout(10000);
                int code = c.getResponseCode();
                if (code != 200) throw new Exception("HTTP " + code);
                BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
                StringBuilder sb = new StringBuilder(); String line;
                while ((line = r.readLine()) != null) sb.append(line);
                r.close();
                JSONObject root = new JSONObject(sb.toString());
                String en = root.getJSONObject("responseData").optString("translatedText", "");
                // 免费额度用完时接口会把提示塞进译文里，别把提示当译文念出来。
                if (en.isEmpty() || en.toUpperCase().contains("MYMEMORY WARNING")
                        || en.toUpperCase().contains("QUERY LENGTH LIMIT")) {
                    a.h.post(() -> {
                        a.append("景兆", "先生，免费翻译额度今天用完了，或者这句太长。"
                                + "短一点再说，或稍后再试。原文是：「" + zh + "」");
                        a.maybeContinue();
                    });
                    return;
                }
                a.h.post(() -> { a.append("景兆 · 译文", en); a.speak(en); a.maybeContinue(); });
            } catch (Exception e) {
                String why = e instanceof java.net.UnknownHostException
                        ? "连不上翻译服务，多半是网络或节点不通"
                        : e instanceof java.net.SocketTimeoutException
                        ? "翻译服务响应超时，网络有点慢"
                        : "翻译接口没接通（" + OfflineAsr.humanErr(e) + "）";
                a.h.post(() -> {
                    a.append("景兆", "先生，" + why + "。检查网络后再说一次，我接着听。");
                    a.maybeContinue(); // 失败也续听，连续翻译不中断
                });
            }
        }).start();
    }

    // =====================================================================
    // 自动接话（2.6 Lane5）：回复后跟进一句 / 沉默主动开口 / 上下文承接 / 播报简报
    //
    // MainActivity 接线（只需三处，其余自动）：
    //   1) ask(String s) 第一行：        Agent.onUserTurn(this, s);
    //   2) reply(String r) 开头：        r = Agent.withFollowUp(this, r);
    //      reply() 结尾（speak 之后）：  Agent.armSilenceWatch(this);
    //   3) streamAsk 完成回调里用        Agent.onReplyDone(this, s, full.toString());
    //      替代 maybeContinue()（它内部会安排跟进句、续听与沉默计时）；
    //      本地兜底 reply(localReply(s)) 那条路同样在 reply 后调 onReplyDone 或只靠 2)。
    //   可选：buildSystemCtx() 末尾 sb.append(Agent.contextForPrompt(this));
    //         onCreate 末尾 Agent.start(this);  onPause 里 Agent.stop(this);
    //   不接线也能用：菜单「播报简报/自动接话/安静两小时」与口头指令
    //   「播报简报」「安静一会儿」「恢复接话」已走 Agent.handle 现有指令链。
    //
    // 克制规则：回复已带问句/邀请、长回复、报错、先生道别时不跟进；
    // 跟进有冷却且不重复上一句；沉默只开口两次（约75秒、再5分钟）就停，
    // 每日上限 8 次，安静时段（默认 23:00–07:00）与「安静一会儿」期间绝不主动开口，
    // 聆听中/翻译模式/全息时不抢话，先生一开口所有待发跟进与沉默计时立即取消。
    // =====================================================================

    private static String lastUserText = "", lastReplyText = "", lastTopic = "";
    private static long lastUserAt = 0, lastReplyAt = 0;
    private static int silenceStage = 0;              // 0=等第一次沉默开口 1=等第二次 2=本轮不再开口
    private static boolean suppressFollow = false;    // 内部播报（简报/沉默句）不叠加跟进句
    private static Runnable pendingFollow = null, pendingSilence = null;
    private static int followGen = 0;                 // 取消令牌：先生开口/打断即失效

    /** 开机/回前台调用：恢复上次话题、静默预取天气缓存、续上沉默计时。 */
    public static void start(MainActivity a) {
        if (a == null) return;
        loadContext(a);
        if (weatherCacheStale(a)) prefetchWeather(a);
        armSilenceWatch(a);
    }

    /** 退后台/打断时调用：取消所有待发的跟进句与沉默开口。 */
    public static void stop(MainActivity a) {
        followGen++;
        if (a != null) {
            if (pendingFollow != null) a.h.removeCallbacks(pendingFollow);
            if (pendingSilence != null) a.h.removeCallbacks(pendingSilence);
        }
        pendingFollow = null; pendingSilence = null;
    }

    public static boolean followEnabled(MainActivity a) {
        return a != null && a.sp.getBoolean("agentFollowOn", true);
    }

    public static void setFollowEnabled(MainActivity a, boolean on) {
        if (a == null) return;
        a.sp.edit().putBoolean("agentFollowOn", on).apply();
        if (!on) stop(a);
    }

    /** 安静一段时间：期间不跟进、不沉默开口、不主动关心（先生主动喊话不受影响）。 */
    public static void quietFor(MainActivity a, long ms) {
        if (a == null) return;
        a.sp.edit().putLong("agentQuietUntil", System.currentTimeMillis() + Math.max(0, ms)).apply();
        stop(a);
    }

    /** 安静时段（默认 23:00–07:00，可用 sp 键 agentQuietStart/agentQuietEnd 改整点）。 */
    public static boolean isQuietHour(MainActivity a) {
        if (a == null) return false;
        int start = a.sp.getInt("agentQuietStart", 23), end = a.sp.getInt("agentQuietEnd", 7);
        if (start == end) return false;
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        return start < end ? (hour >= start && hour < end) : (hour >= start || hour < end);
    }

    public static boolean isQuietNow(MainActivity a) {
        return a != null && (System.currentTimeMillis() < a.sp.getLong("agentQuietUntil", 0)
                || isQuietHour(a));
    }

    public static String lastUserText() { return lastUserText; }
    public static String lastTopic() { return lastTopic; }

    /**
     * 先生每说一句话就调（ask 入口）：记上下文、取消待发跟进/沉默、重置沉默段数。
     * 短应答（嗯/好/是啊）不覆盖话题，承接上一话题往下聊。
     */
    public static void onUserTurn(MainActivity a, String userText) {
        if (a == null || userText == null) return;
        loadContext(a);
        stop(a);                       // 先生开口了，之前排的跟进/沉默句全部作废
        silenceStage = 0;
        lastUserText = userText.trim();
        lastUserAt = System.currentTimeMillis();
        // 先生主动说话说明醒着/想聊，解除之前的安静期（「安静一会儿」会在 handle 里重新设上）
        if (!lastUserText.contains("安静")) a.sp.edit().remove("agentQuietUntil").apply();
        String topic = topicOf(lastUserText);
        if (topic != null && !isShortAck(lastUserText)) lastTopic = topic;
        if (isClosing(lastUserText))   // 道别后整夜安静，不再主动开口
            a.sp.edit().putLong("agentQuietUntil", lastUserAt + 6 * 3600000L).apply();
        persistContext(a);
    }

    /** 记下景兆刚说的话（withFollowUp/onReplyDone 内部已调，一般不用单独调）。 */
    public static void recordReply(MainActivity a, String replyText) {
        if (a == null || replyText == null || replyText.trim().isEmpty()) return;
        lastReplyText = replyText.trim();
        lastReplyAt = System.currentTimeMillis();
        String topic = topicOf(lastReplyText);
        if (topic != null && lastTopic.isEmpty()) lastTopic = topic;
        persistContext(a);
    }

    /**
     * 给一句回复配跟进句（纯决策，不播报、不记冷却）：追问/补充/下一步建议，返回 null=不跟进。
     * 克制：已带问句、长回复、报错、道别、翻译模式、安静期、冷却内（普通20秒/连聊12秒）都不跟进。
     */
    public static String followUpFor(MainActivity a, String userText, String replyText) {
        if (a == null || replyText == null || suppressFollow || a.translateMode) return null;
        if (!followEnabled(a)) return null;
        if (System.currentTimeMillis() < a.sp.getLong("agentQuietUntil", 0)) return null;
        String r = replyText.trim();
        if (r.length() < 4 || r.length() > 140) return null;
        if (r.contains("\n") && r.length() > 80) return null;          // 列表/长文不硬接
        if (isErrorReply(r) || alreadyInvites(r)) return null;
        String u = userText == null ? lastUserText : userText;
        if (isClosing(u) || isClosing(r)) return null;
        // 只在活跃对话里跟进：主动关心/菜单触发的播报不叠加跟进句
        if (lastUserAt == 0 || System.currentTimeMillis() - lastUserAt > 10 * 60000L) return null;
        long cooldown = (a.continuous || a.wakeMode) ? 12000L : 20000L;
        if (System.currentTimeMillis() - a.sp.getLong("agentLastFollowAt", 0) < cooldown)
            return null;
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        if (hour >= 23 || hour < 6) {
            // 深夜只轻声劝休息一次，之后不再接话打扰
            String day = dayKey();
            if (day.equals(a.sp.getString("agentNightFollowDay", ""))) return null;
            return "夜深了，先生。您先休息，我在这儿守着，明天接着聊。";
        }
        return followLine(a, u, r);
    }

    public static String followUpFor(MainActivity a, String replyText) {
        return followUpFor(a, lastUserText, replyText);
    }

    /**
     * reply() 路径专用：把跟进句并进同一句回复一起念（不断句、不抢麦），并记上下文。
     * 用法：void reply(String r){ r = Agent.withFollowUp(this, r); ...原有逻辑... }
     */
    public static String withFollowUp(MainActivity a, String replyText) {
        if (a == null || replyText == null) return replyText;
        String follow = followUpFor(a, lastUserText, replyText);
        recordReply(a, replyText);
        if (follow == null) return replyText;
        markFollow(a, follow);
        String r = replyText.trim();
        return r + (r.endsWith("。") || r.endsWith("！") || r.endsWith("？") ? "" : "。") + follow;
    }

    /**
     * 流式/异步回复完成时调（替代 maybeContinue）：等回复念完再自然跟进一句，
     * 随后安排续听（连聊/唤醒模式）与沉默计时。先生中途开口则跟进自动取消。
     */
    public static void onReplyDone(final MainActivity a, final String userText,
                                   final String replyText) {
        if (a == null || replyText == null) return;
        recordReply(a, replyText);
        final String follow = followUpFor(a, userText, replyText);
        if (follow == null) { a.maybeContinue(); armSilenceWatch(a); return; }
        final int myGen = ++followGen;
        final int actGen = a.gen;      // 先生按停/新一轮提问都会让 gen 变化，跟进随之作废
        final long userAt = lastUserAt;
        long waitMs = Math.max(1000L, Math.min(9000L, replyText.trim().length() * 140L));
        pendingFollow = () -> {
            pendingFollow = null;
            if (myGen != followGen || actGen != a.gen || lastUserAt != userAt) return;
            if (a.isFinishing() || a.isDestroyed() || a.listening || OfflineAsr.isListening()
                    || a.translateMode || isQuietNow(a)) { armSilenceWatch(a); return; }
            markFollow(a, follow);
            a.append("景兆", follow);
            a.saveHist("assistant", follow);
            recordReply(a, follow);
            a.speakQueue(follow, false);   // 排队念，不打断上一句的尾巴
            if (a.continuous || a.wakeMode)
                a.h.postDelayed(() -> { if (myGen == followGen) a.maybeContinue(); },
                        Math.max(1200L, follow.length() * 200L));
            armSilenceWatch(a);
        };
        a.h.postDelayed(pendingFollow, waitMs);
    }

    /**
     * 安排沉默开口：本轮对话后约 75 秒（连聊/唤醒 50 秒）没动静轻轻接一句，
     * 再过 5 分钟还沉默只补一句收尾，之后本轮不再开口。先生开口即取消并重置。
     * reply() 结尾与 onReplyDone 内部都会调；重复调只会重置计时，不会叠加。
     */
    public static void armSilenceWatch(final MainActivity a) {
        if (a == null) return;
        loadContext(a);
        if (pendingSilence != null) a.h.removeCallbacks(pendingSilence);
        pendingSilence = null;
        if (!followEnabled(a) || !a.sp.getBoolean("proactive", true) || a.translateMode) return;
        if (silenceStage >= 2) return;
        if (lastUserAt == 0 || System.currentTimeMillis() - lastUserAt > 15 * 60000L) return;
        final int myGen = followGen;
        final int actGen = a.gen;
        long delay = silenceStage == 0
                ? ((a.continuous || a.wakeMode) ? 50000L : 75000L)
                : 5 * 60000L;
        pendingSilence = () -> {
            pendingSilence = null;
            if (myGen != followGen || actGen != a.gen) return;
            if (a.isFinishing() || a.isDestroyed() || a.holo) return;
            if (a.listening || OfflineAsr.isListening()) {
                // 正在听先生说话，绝不抢话；稍后再看（不消耗沉默段数）
                a.h.postDelayed(() -> { if (myGen == followGen) armSilenceWatch(a); }, 30000L);
                return;
            }
            String msg = silenceCheck(a);
            if (msg == null) return;
            speakInternal(a, msg);
            if (a.continuous || a.wakeMode) a.maybeContinue();
            armSilenceWatch(a);        // 第二段计时；stage 已到 2 时自动不再排
        };
        a.h.postDelayed(pendingSilence, delay);
    }

    /**
     * 沉默决策（供 proactiveTick 每分钟轮询时替代手写判断，也可单独调）：
     * 到点且不打扰才返回要说的话并消耗一段沉默额度，否则 null。调用方负责播报，
     * 如：String m = Agent.silenceCheck(this); if (m != null) reply(m);
     */
    public static String silenceCheck(MainActivity a) {
        if (a == null || !followEnabled(a) || !a.sp.getBoolean("proactive", true)) return null;
        if (a.translateMode || isQuietNow(a)) return null;   // 安静时段/安静期绝不主动开口
        loadContext(a);
        long now = System.currentTimeMillis();
        if (silenceStage >= 2 || lastUserAt == 0 || lastReplyAt == 0) return null;
        if (lastUserAt > lastReplyAt) return null;           // 先生刚说完，还没轮到我接
        long need = silenceStage == 0
                ? ((a.continuous || a.wakeMode) ? 50000L : 75000L) : 5 * 60000L;
        if (now - lastReplyAt < need) return null;
        if (now - lastUserAt > 20 * 60000L) return null;     // 对话已凉透，交给 proactiveTick 的长时关心
        if (silenceStage == 0 && now - a.sp.getLong("agentLastSilenceAt", 0) < 8 * 60000L)
            return null;                                     // 两轮沉默开口至少隔 8 分钟
        String day = dayKey();
        int count = day.equals(a.sp.getString("agentSilenceDay", ""))
                ? a.sp.getInt("agentSilenceCount", 0) : 0;
        if (count >= 8) return null;                         // 每日上限，克制
        String msg = silenceLine(a, silenceStage);
        silenceStage++;
        a.sp.edit().putString("agentSilenceDay", day)
                .putInt("agentSilenceCount", count + 1)
                .putLong("agentLastSilenceAt", now).apply();
        return msg;
    }

    /**
     * 上下文承接块：拼到 system 提示末尾，让模型顺着上文聊、回复末尾自然跟进一句。
     * 用法：buildSystemCtx() 里 sb.append(Agent.contextForPrompt(this));
     */
    public static String contextForPrompt(MainActivity a) {
        if (a == null) return "";
        loadContext(a);
        StringBuilder sb = new StringBuilder("\n【对话承接】");
        if (!lastTopic.isEmpty()) sb.append("刚才聊到「").append(lastTopic).append("」；");
        if (!lastUserText.isEmpty())
            sb.append("先生上一句：「").append(clip(lastUserText, 60)).append("」；");
        if (!lastReplyText.isEmpty())
            sb.append("你上一句：「").append(clip(lastReplyText, 60)).append("」；");
        long gapMin = lastUserAt == 0 ? -1 : (System.currentTimeMillis() - lastUserAt) / 60000L;
        if (gapMin >= 30) sb.append("距上次说话约").append(gapMin >= 1440
                ? (gapMin / 1440 + "天") : (gapMin / 60 + "小时")).append("，先自然打个招呼再接上文；");
        if (followEnabled(a) && !isQuietNow(a))
            sb.append("像真人管家连续对话：回复末尾顺势跟进一句——追问一句、补充一点、"
                    + "或给下一步建议，三选一，只跟进一句，不连环追问；先生已道别或说安静时不要跟进。");
        else
            sb.append("先生现在不想被主动打扰：只答所问，不追问、不主动展开。");
        return sb.toString();
    }

    /** 「然后呢/接着说」的本地承接句（有模型时 handle 会放行给模型展开）。 */
    public static String continuationLine(MainActivity a) {
        loadContext(a);
        if (!lastTopic.isEmpty())
            return "先生，刚才我们说到" + lastTopic + "。"
                    + (lastReplyText.isEmpty() ? "" : "我刚说的是：「" + clip(lastReplyText, 50) + "」")
                    + "您想让我接着往下说，还是先把下一步定下来？";
        return "先生，我在。刚才没定下具体话题——要不我先给您播个简报，"
                + "时间、天气和提醒都在里面，您听完再定下一步。";
    }

    /**
     * 播报简报：时间、地点、真实天气（Open-Meteo 免费接口）、临近提醒、电量与话题承接。
     * 天气查不到就如实说或用 3 小时内缓存并注明，绝不编造。异步播报，不阻塞界面。
     */
    public static void briefing(final MainActivity a) {
        if (a == null) return;
        loadContext(a);
        final String city = a.sp.getString("city", "南昌");
        String cached = freshWeather(a, city, 30 * 60000L);
        if (cached != null) { speakInternal(a, composeBriefing(a, city, cached, false)); return; }
        a.append("景兆", "先生，我给您播报简报，稍等。");
        new Thread(() -> {
            String wx = null; boolean stale = false;
            try {
                wx = fetchWeatherPhrase(city);
                a.sp.edit().putString("agentWxText", wx).putString("agentWxCity", city)
                        .putLong("agentWxAt", System.currentTimeMillis()).apply();
            } catch (Exception e) {
                wx = freshWeather(a, city, 3 * 3600000L);   // 查不到就用旧缓存并注明
                stale = wx != null;
            }
            final String fwx = wx; final boolean fstale = stale;
            a.h.post(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                speakInternal(a, composeBriefing(a, city, fwx, fstale));
                armSilenceWatch(a);
            });
        }).start();
    }

    /**
     * 同步简报文本（只用 30 分钟内天气缓存，不联网）：开机问候可直接拼，
     * 如 speak(Agent.briefingText(this)) 替代 greetText()，或 append 后再 speak。
     */
    public static String briefingText(MainActivity a) {
        if (a == null) return "";
        loadContext(a);
        String city = a.sp.getString("city", "南昌");
        return composeBriefing(a, city, freshWeather(a, city, 30 * 60000L), false);
    }

    // ---------------- 内部实现 ----------------

    private static void speakInternal(MainActivity a, String msg) {
        suppressFollow = true;
        try { a.reply(msg); } finally { suppressFollow = false; }
        recordReply(a, msg);
    }

    private static void markFollow(MainActivity a, String follow) {
        a.sp.edit().putLong("agentLastFollowAt", System.currentTimeMillis())
                .putInt("agentFollowIdx", a.sp.getInt("agentFollowIdx", 0) + 1)
                .putString("agentLastFollowText", follow)
                .putString("agentNightFollowDay",
                        (java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) >= 23
                         || java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY) < 6)
                                ? dayKey() : a.sp.getString("agentNightFollowDay", ""))
                .apply();
    }

    private static String followLine(MainActivity a, String user, String reply) {
        String u = user == null ? "" : user;
        String topic = topicOf(u + " " + reply);
        if (topic == null) topic = lastTopic;
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        String[] pool;
        if (u.matches(".*(累|困|疲惫|没睡|熬夜).*") || "疲惫".equals(a.emotion)
                && u.matches(".*(累|困|休息).*")) {
            pool = new String[]{"要不先歇十分钟，先生？我给您选首慢歌，或者就陪您安静待会儿。",
                    "先喝口水，先生。剩下的事我帮您记着，缓过来再说。"};
        } else if (u.matches(".*(难过|低落|不开心|想哭|焦虑|紧张|压力|担心).*")) {
            pool = new String[]{"我在这儿，先生。慢慢说，是哪件事最压着您？",
                    "不用一次想完，先生。先把最要紧的一件告诉我，我们一件件理。"};
        } else if (u.matches(".*(开心|高兴|太好了|哈哈|成功了).*")) {
            pool = new String[]{"听您高兴我也放心，先生。要不要把这件好事记下来，往后翻出来看？",
                    "这份好心情值得庆祝一下，先生。想听首应景的歌吗？"};
        } else if ("天气".equals(topic)) {
            pool = new String[]{"出门前我再帮您盯着天气，先生。需要我顺便看看今天的安排吗？",
                    "要我根据天气帮您挑一下出门穿什么、带不带伞吗，先生？"};
        } else if ("音乐".equals(topic)) {
            pool = new String[]{"这首听完要我接着按这个风格放，还是换个心情，先生？",
                    "音量这样可以吗，先生？要我把这首记成您喜欢的风格吗？"};
        } else if ("导航出行".equals(topic)) {
            pool = new String[]{"出发前要我先查一下沿途天气和路况吗，先生？",
                    "到了之后要我提醒您什么吗，先生？我先记下。"};
        } else if ("提醒日程".equals(topic) || "安排计划".equals(topic)) {
            pool = new String[]{"还有别的安排要一起记下吗，先生？我按顺序给您排好。",
                    "要我到点提前几分钟再喊您一声吗，先生？"};
        } else if ("学习".equals(topic)) {
            pool = new String[]{"要我陪您把这一块再过一遍，还是先休息五分钟，先生？",
                    "卡住的地方告诉我，先生。我们拆小一点，一步步来。"};
        } else if ("工作".equals(topic)) {
            pool = new String[]{"下一步要我先帮您列个清单吗，先生？照着做不容易漏。",
                    "这件事的截止时间告诉我，先生，我帮您盯着。"};
        } else if ("饮食".equals(topic)) {
            String drink = a.sp.getString("drinkPref", "");
            pool = new String[]{drink.isEmpty()
                    ? "先生常喝什么告诉我，下次我直接照您的口味推荐。"
                    : "还是照老样子给您记着" + drink + "，先生。要换换口味也可以跟我说。",
                    "吃完要我提醒您活动活动吗，先生？久坐对身体不好。"};
        } else if ("购物".equals(topic)) {
            pool = new String[]{"要我帮您记下来吗，先生？免得回头忘了。",
                    "预算大概多少，先生？我按这个范围帮您挑。"};
        } else if ("新闻".equals(topic)) {
            pool = new String[]{"要我再挑一条跟您有关的细说吗，先生？",
                    "看完新闻，要我给您播个简报收尾吗，先生？"};
        } else if ("电量".equals(topic)) {
            pool = new String[]{"我帮您盯着电量，先生。低了就提醒您充电。",
                    "要开省电模式吗，先生？能多撑一阵。"};
        } else if ("推荐".equals(topic)) {
            pool = new String[]{"不合意就说「换一个」，先生，我再给您挑。",
                    "这个定下来吗，先生？还是我再给您两个备选比一比？"};
        } else if ("健康运动".equals(topic)) {
            pool = new String[]{"要我定个小目标陪您坚持吗，先生？每天提醒您一次。",
                    "运动完记得补水，先生。要我帮您记下今天的量吗？"};
        } else if ("打开应用".equals(topic)) {
            pool = new String[]{"打开了，先生。需要我帮您在里面找什么，直接说。",
                    "要我顺手帮您点进去吗，先生？说一下点哪里就行。"};
        } else if (isShortAck(u) && !lastTopic.isEmpty()) {
            pool = new String[]{"那我们接着刚才的" + lastTopic + "说，先生。您想先定哪一步？",
                    "好，先生。刚才的" + lastTopic + "还有什么要我补上的吗？"};
        } else if (hour >= 11 && hour < 13) {
            pool = new String[]{"到饭点了，先生。午饭想好吃什么了吗？要我推荐一个。",
                    "先吃饭再忙，先生。需要我帮您看看附近有什么吃的吗？"};
        } else if (hour >= 17 && hour < 20) {
            pool = new String[]{"忙了一天了，先生。晚饭有着落了吗？要我推荐一个。",
                    "今晚有什么打算，先生？要我选首歌放松一下吗？"};
        } else if (hour >= 5 && hour < 9) {
            pool = new String[]{"今天有什么安排，先生？我来记下，到点提醒您。",
                    "出门前要我播个简报吗，先生？天气和提醒都在里面。"};
        } else {
            pool = new String[]{"您接着说，先生，我听着。想到哪儿说到哪儿就行。",
                    "这件事您想让我帮您定下来，还是先陪您聊聊，先生？",
                    "还有什么要我一起办的吗，先生？一并交给我就行。"};
        }
        int idx = Math.abs(a.sp.getInt("agentFollowIdx", 0)
                + (u + reply).hashCode()) % pool.length;
        String pick = pool[idx];
        if (pick.equals(a.sp.getString("agentLastFollowText", "")) && pool.length > 1)
            pick = pool[(idx + 1) % pool.length];   // 不连着说同一句
        return pick;
    }

    private static String silenceLine(MainActivity a, int stage) {
        int hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        if (stage == 0) {
            if (!lastTopic.isEmpty())
                return "先生，我还在。刚才说到" + lastTopic
                        + "，您想接着聊，还是我先给您播个简报？";
            if (hour >= 11 && hour < 13) return "先生，到饭点了。午饭想好吃什么了吗？要我推荐一个。";
            if (hour >= 17 && hour < 20) return "先生，忙了一天了。今晚有什么打算，要我选首歌吗？";
            return "先生，我在这儿。状态还好吗？想聊两句，或者让我播个简报都行。";
        }
        // 第二段只收尾一句，之后安静守着，不再开口
        if (hour >= 21) return "先生，我先安静守着了。您早点休息，有事随时喊我。";
        return "先生，我先安静守着，不打扰您了。有事喊我一声，我立刻在。";
    }

    private static String composeBriefing(MainActivity a, String city,
                                          String weatherPhrase, boolean staleWeather) {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        int hour = cal.get(java.util.Calendar.HOUR_OF_DAY);
        StringBuilder sb = new StringBuilder("先生，简报。");
        sb.append(new java.text.SimpleDateFormat("MM月dd日 EEEE HH:mm", java.util.Locale.CHINA)
                .format(new java.util.Date()))
          .append("，").append(a.partOfDay(hour)).append("，").append(city);
        if (weatherPhrase != null && !weatherPhrase.isEmpty())
            sb.append(staleWeather ? "（刚才查的天气）" : "").append(weatherPhrase);
        else
            sb.append("的天气这次没查到，我不编数字，网络好了您喊我再查");
        sb.append("。");
        String rem = a.pendingRemindersText();
        sb.append(rem.isEmpty() ? "今天暂时没有临近的提醒。" : "临近提醒：" + rem + "。");
        int pct = a.batteryPct();
        if (pct >= 0 && pct < 30) sb.append("手机电量百分之").append(pct).append("，记得充电。");
        if (!lastTopic.isEmpty()
                && System.currentTimeMillis() - lastUserAt < 2 * 3600000L)
            sb.append("刚才我们聊到").append(lastTopic).append("，您想接着聊，我随时在。");
        else if (hour < 11) sb.append("今天有什么安排，我来记下。");
        else if (hour >= 21) sb.append("夜里了，先生，早点休息，我守着。");
        else sb.append("有什么需要，尽管吩咐。");
        return sb.toString();
    }

    private static boolean weatherCacheStale(MainActivity a) {
        return freshWeather(a, a.sp.getString("city", "南昌"), 30 * 60000L) == null;
    }

    private static String freshWeather(MainActivity a, String city, long maxAgeMs) {
        if (!city.equals(a.sp.getString("agentWxCity", ""))) return null;
        long at = a.sp.getLong("agentWxAt", 0);
        if (at == 0 || System.currentTimeMillis() - at > maxAgeMs) return null;
        String wx = a.sp.getString("agentWxText", "");
        return wx.isEmpty() ? null : wx;
    }

    private static void prefetchWeather(final MainActivity a) {
        final String city = a.sp.getString("city", "南昌");
        new Thread(() -> {
            try {
                String wx = fetchWeatherPhrase(city);
                a.sp.edit().putString("agentWxText", wx).putString("agentWxCity", city)
                        .putLong("agentWxAt", System.currentTimeMillis()).apply();
            } catch (Exception ignored) { /* 预取失败不打扰，简报时再如实说明 */ }
        }).start();
    }

    /** 真实天气一句（Open-Meteo 免费无 key）。 */
    private static String fetchWeatherPhrase(String city) throws Exception {
        double lat = 28.68, lon = 116.06;   // 南昌
        if (!"南昌".equals(city)) {
            JSONObject g = getJson("https://geocoding-api.open-meteo.com/v1/search?name="
                    + URLEncoder.encode(city, "UTF-8") + "&count=1&language=zh&format=json");
            JSONArray r = g.optJSONArray("results");
            if (r == null || r.length() == 0) throw new Exception("没找到城市");
            lat = r.getJSONObject(0).getDouble("latitude");
            lon = r.getJSONObject(0).getDouble("longitude");
        }
        JSONObject j = getJson("https://api.open-meteo.com/v1/forecast?latitude=" + lat
                + "&longitude=" + lon
                + "&current=temperature_2m,apparent_temperature,weather_code"
                + "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max"
                + "&timezone=auto&forecast_days=1");
        JSONObject cur = j.getJSONObject("current");
        int code = cur.optInt("weather_code", -1);
        double temp = cur.optDouble("temperature_2m", Double.NaN);
        double feel = cur.optDouble("apparent_temperature", Double.NaN);
        StringBuilder sb = new StringBuilder("现在").append(wmo(code));
        if (!Double.isNaN(temp)) sb.append("，").append(Math.round(temp)).append("度");
        if (!Double.isNaN(feel) && Math.abs(feel - temp) >= 2)
            sb.append("，体感").append(Math.round(feel)).append("度");
        JSONObject daily = j.optJSONObject("daily");
        int rainProb = -1;
        if (daily != null) {
            JSONArray mx = daily.optJSONArray("temperature_2m_max");
            JSONArray mn = daily.optJSONArray("temperature_2m_min");
            JSONArray pp = daily.optJSONArray("precipitation_probability_max");
            if (mx != null && mn != null && mx.length() > 0 && mn.length() > 0)
                sb.append("，今天").append(Math.round(mn.optDouble(0)))
                  .append("到").append(Math.round(mx.optDouble(0))).append("度");
            if (pp != null && pp.length() > 0 && !pp.isNull(0)) {
                rainProb = pp.optInt(0);
                sb.append("，降雨概率百分之").append(rainProb);
            }
        }
        if (rainProb >= 50 || (code >= 51 && code <= 67) || (code >= 80 && code <= 82) || code >= 95) sb.append("，出门记得带伞");
        else if (!Double.isNaN(temp) && temp <= 8) sb.append("，天冷，多穿一点");
        else if (!Double.isNaN(temp) && temp >= 33) sb.append("，天热，注意防暑补水");
        return sb.toString();
    }

    /** 话题粗分类；认不出返回 null（承接旧话题）。 */
    public static String topicOf(String s) {
        if (s == null || s.trim().isEmpty()) return null;
        if (s.matches(".*(天气|下雨|气温|带伞).*")) return "天气";
        if (s.matches(".*(导航|路线|怎么走|去.*站|出发|打车|地铁|公交).*")) return "导航出行";
        if (s.matches(".*(提醒我|闹钟|日程|几点.*开会|待办).*")) return "提醒日程";
        if (s.matches(".*(放首歌|放一首|听歌|音乐|选歌|下一首|暂停.*歌).*")) return "音乐";
        if (s.matches(".*(新闻|头条|热搜).*")) return "新闻";
        if (s.matches(".*(学习|作业|考试|复习|背单词|上课|学校).*")) return "学习";
        if (s.matches(".*(工作|代码|项目|开会|加班|部署|写.*程序).*")) return "工作";
        if (s.matches(".*(吃|喝|饭|外卖|奶茶|咖啡|拿铁|饿).*")) return "饮食";
        if (s.matches(".*(买|购物|下单|多少钱|便宜).*")) return "购物";
        if (s.matches(".*(电量|充电|没电|省电).*")) return "电量";
        if (s.matches(".*(推荐|换一个|换单).*")) return "推荐";
        if (s.matches(".*(运动|跑步|健身|步数|健康|心率).*")) return "健康运动";
        if (s.matches(".*(计划|安排|规划|周末).*")) return "安排计划";
        if (s.matches(".*(打开|开启|进入).{1,10}")) return "打开应用";
        if (s.matches(".*(累|困|难过|低落|焦虑|开心|高兴).*")) return "休息情绪";
        return null;
    }

    private static boolean isShortAck(String s) {
        String t = s == null ? "" : s.trim().replaceAll("[，。,.！!？?\\s]", "");
        return t.length() <= 4 && t.matches("(嗯+|好+|行|是啊?|对+|哦+|知道了|可以|没问题|好吧|ok|OK)");
    }

    private static boolean isClosing(String s) {
        return s != null && s.matches(".*(晚安|我睡了|睡觉了|拜拜|再见|不用了|别说了|先这样|没事了).*");
    }

    private static boolean isErrorReply(String r) {
        return r.matches(".*(没查成|没找到|失败|出错|没听清|额度.*用完|连不上|超时|没接通|不支持|未开启|先开.*全控).*");
    }

    private static boolean alreadyInvites(String r) {
        String tail = r.length() > 60 ? r.substring(r.length() - 60) : r;
        return tail.contains("？") || tail.contains("?")
                || tail.matches(".*(吗|呢)[。！]?$")
                || tail.contains("要不要") || tail.contains("需要我")
                || tail.contains("您想") || tail.contains("告诉我");
    }

    private static String clip(String s, int max) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, max) + "…";
    }

    private static String dayKey() {
        return new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA)
                .format(new java.util.Date());
    }

    private static void loadContext(MainActivity a) {
        if (a == null || lastUserAt != 0) return;
        lastUserText = a.sp.getString("agentLastUser", "");
        lastReplyText = a.sp.getString("agentLastReply", "");
        lastTopic = a.sp.getString("agentTopic", "");
        lastUserAt = a.sp.getLong("agentLastUserAt", 0);
        lastReplyAt = a.sp.getLong("agentLastReplyAt", 0);
    }

    private static void persistContext(MainActivity a) {
        a.sp.edit().putString("agentLastUser", clip(lastUserText, 200))
                .putString("agentLastReply", clip(lastReplyText, 200))
                .putString("agentTopic", lastTopic)
                .putLong("agentLastUserAt", lastUserAt)
                .putLong("agentLastReplyAt", lastReplyAt).apply();
    }

    /** Open-Meteo 请求（天气、出门简报用），失败抛出可读原因 */
    private static JSONObject getJson(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "JingZhao/1.8");
        try {
            int code = c.getResponseCode();
            InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            if (in != null) while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            if (code >= 400) throw new Exception(code == 429 ? "接口太忙（限流），过会儿再查"
                    : "天气接口返回错误（HTTP " + code + "）");
            JSONObject j;
            try { j = new JSONObject(new String(o.toByteArray(), "UTF-8")); }
            catch (Exception e) { throw new Exception("天气接口返回的数据看不懂，稍后再试"); }
            if (j.optBoolean("error", false)) throw new Exception(j.optString("reason", "接口返回错误"));
            return j;
        } finally { c.disconnect(); }
    }

    /** WMO 天气码转中文 */
    private static String wmo(int code) {
        switch (code) {
            case 0: return "晴"; case 1: return "大部晴朗"; case 2: return "多云"; case 3: return "阴";
            case 45: case 48: return "雾"; case 51: case 53: case 55: return "毛毛雨";
            case 56: case 57: return "冻毛毛雨"; case 61: return "小雨"; case 63: return "中雨"; case 65: return "大雨";
            case 66: case 67: return "冻雨"; case 71: return "小雪"; case 73: return "中雪"; case 75: return "大雪";
            case 77: return "雪粒"; case 80: return "阵雨"; case 81: return "较强阵雨"; case 82: return "暴雨阵雨";
            case 85: case 86: return "阵雪"; case 95: return "雷阵雨";
            case 96: case 99: return "雷阵雨伴冰雹"; default: return "天气状况未知";
        }
    }
}
