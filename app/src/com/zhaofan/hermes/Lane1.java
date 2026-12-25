package com.zhaofan.hermes;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.provider.AlarmClock;
import android.view.View;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.*;

// 景兆 1.8 路1 生活管家：天气 / 日程 / 闹钟 / 记账 / 购物清单
// 入口：handle() 处理自然语言指令（命中返回 true），menu() 弹 HUD 菜单。
// 数据全部存本机 SharedPreferences：schedules / ledger / shopping（JSONArray 字符串）。
public class Lane1 {
    interface Cb { void run(String s); }

    // ================= 入口 =================
    public static boolean handle(MainActivity a, String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        if (quietCmd(a, t)) return true; // 上课/睡觉/吃饭安静口令，先于其他指令
        if (t.contains("生活管家") || t.contains("生活菜单")) { menu(a); return true; }
        Matcher cityM = Pattern.compile("(?:我住在|我家在|默认城市(?:是|设为)?|把城市设为|城市设为)\\s*([\\u4e00-\\u9fa5]{2,10})").matcher(t);
        if (cityM.find()) {
            String c = cityM.group(1).replaceAll("(市|区|县)$", "");
            a.sp.edit().putString("city", c).apply();
            a.reply("记下了，先生。以后查天气默认查" + c + "。");
            return true;
        }
        if (t.contains("清单") || t.contains("勾掉") || t.contains("划掉")) return shopping(a, t);
        if (t.contains("天气") || (t.contains("下雨") && (t.contains("吗") || t.contains("会不会")))) {
            weather(a, extractCity(a, t), false); return true;
        }
        if (t.contains("闹钟") && !t.contains("怎么办") && !t.contains("为什么") && !t.contains("不响")) return alarm(a, t);
        if (t.contains("日程")) return schedule(a, t);
        if (t.contains("记账软件") || t.contains("账单日")) return false;
        if (t.contains("记账") || t.contains("账单") || t.contains("记一笔")
                || (t.contains("花了") && Pattern.compile("[0-9一二两三四五六七八九十百千万]").matcher(t).find())
                || t.contains("查账") || ((t.contains("收入") || t.contains("支出") || t.contains("赚了"))
                && Pattern.compile("[0-9一二两三四五六七八九十]").matcher(t).find())) return ledger(a, t);
        if (t.contains("买完") && t.length() <= 14) return shopping(a, t);
        return false;
    }

    public static void menu(final MainActivity a) {
        String[] items = {"天气 · " + a.sp.getString("city", "南昌"), "查其他城市天气",
            "我的日程", "添加日程", "设闹钟", "记一笔", "本月账单", "购物清单", "添加购物"};
        a.hudShow(a.hud("生活管家").setAdapter(a.hudAdapter(items), (d, w) -> {
            switch (w) {
                case 0: weather(a, a.sp.getString("city", "南昌"), true); break;
                case 1: prompt(a, "查天气", "城市名，如：北京（留空查南昌）",
                        s -> weather(a, s.isEmpty() ? "南昌" : s, true)); break;
                case 2: scheduleDialog(a); break;
                case 3: prompt(a, "添加日程", "如：明天15点开会", s -> { if (!s.isEmpty()) addSchedule(a, s); }); break;
                case 4: prompt(a, "设闹钟", "如：明早7点 / 晚上10点半", s -> { if (!s.isEmpty()) setAlarm(a, s); }); break;
                case 5: prompt(a, "记一笔", "如：花了30吃饭 / 收入500工资", s -> { if (!s.isEmpty()) addLedger(a, s); }); break;
                case 6: ledgerDialog(a); break;
                case 7: shoppingDialog(a); break;
                case 8: prompt(a, "添加购物", "如：牛奶、鸡蛋", s -> { if (!s.isEmpty()) addShopping(a, s); }); break;
            }
        }).setNegativeButton("关闭", null));
    }

    // ================= 安静口令（上课/睡觉/吃饭，判定在 Tts.quietReason） =================
    // 只认明确的短句，避免误伤正常聊天/记账（如「花了30吃饭」走记账，不进这里）。
    static boolean quietCmd(MainActivity a, String t) {
        long now = System.currentTimeMillis();
        if (t.contains("可以说话了") || t.contains("取消安静") || t.contains("退出安静")
                || t.contains("关掉安静") || t.contains("安静模式关")) {
            a.sp.edit().putLong("quietUntil", 0).putLong("mealUntil", 0).apply();
            a.reply("好的，先生。声音恢复了，我照常陪您说话。");
            return true;
        }
        if (t.contains("关掉上课静音") || t.contains("上课可以出声") || t.contains("不用上课静音")) {
            a.sp.edit().putBoolean("quietClassHours", false).apply();
            a.reply("记下了，先生。以后工作日上课时段我也照常出声；"
                    + "但勿扰和静音我还是会尊重，那是您亲手定的。想恢复就说「打开上课静音」。");
            return true;
        }
        if (t.contains("打开上课静音") || t.contains("上课别出声")) {
            a.sp.edit().putBoolean("quietClassHours", true).apply();
            a.reply("好的，先生。工作日上课时段我只留文字、不主动出声；"
                    + "您喊我我还是会答，戴耳机也照常。");
            return true;
        }
        // 说的是将来的事（「明天去上课」）或在设日程/提醒，不是现在要安静。
        if (t.contains("明天") || t.contains("后天") || t.contains("日程")
                || t.contains("提醒") || t.contains("闹钟")) return false;
        if (t.length() <= 12 && (t.contains("我睡了") || t.contains("睡觉了")
                || t.contains("去睡觉") || t.contains("晚安"))) {
            Calendar c = Calendar.getInstance();
            c.set(Calendar.HOUR_OF_DAY, 7); c.set(Calendar.MINUTE, 0);
            c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
            if (c.getTimeInMillis() <= now) c.add(Calendar.DAY_OF_YEAR, 1);
            a.sp.edit().putLong("quietUntil", c.getTimeInMillis()).apply();
            // 先设安静再回复：这句晚安只显示文字，不出声吵先生——说到做到。
            a.reply("晚安，先生。明早七点前我把声音收起来，提醒也只发静默通知，"
                    + "您安心睡。夜里醒了喊我，文字我都在；想出声就说「可以说话了」。");
            return true;
        }
        if (t.length() <= 12 && (t.contains("上课了") || t.contains("上课模式")
                || t.contains("去上课") || t.contains("开会了") || t.contains("安静模式"))) {
            long mins = t.contains("安静模式") ? 120 : t.contains("开会") ? 60 : 50;
            a.sp.edit().putLong("quietUntil", now + mins * 60000L).apply();
            a.reply("好的，先生。接下来约" + mins + "分钟我不出声，话都写在屏幕上，"
                    + "提醒也只发静默通知。下课了说「可以说话了」我就回来。");
            return true;
        }
        if (t.length() <= 12 && (t.contains("我在吃饭") || t.contains("吃饭模式")
                || t.contains("去吃饭了") || t.contains("吃饭去了"))) {
            a.sp.edit().putLong("mealUntil", now + 45 * 60000L).apply();
            a.reply("先生慢慢吃。接下来约45分钟我不主动出声打扰，提醒只震动不响铃；"
                    + "您喊我我再答，声音也放轻些。吃完说「可以说话了」即可。");
            return true;
        }
        return false;
    }

    static void prompt(final MainActivity a, String title, String hint, final Cb cb) {
        final EditText e = a.hudEdit(hint);
        a.hudShow(a.hud(title).setView(a.hudWrap(e))
            .setPositiveButton("确定", (d, w) -> cb.run(e.getText().toString().trim()))
            .setNegativeButton("取消", null));
    }

    // ================= 1 天气（Open-Meteo，免费无 key） =================
    static String extractCity(MainActivity a, String s) {
        String c = s.replaceAll("帮我|请问|麻烦|告诉我|我想知道|我想看|请|查一下|查查|查询|看看|看一下|一下|今天|明天|后天|大后天|现在|会不会|会下雨|下雨|天气|怎么样|如何|好不好|好吗|的|吗|呢|吧|[？?。，,\\s]", "");
        if (c.length() >= 2 && c.length() <= 10) return c;
        return a.sp.getString("city", "南昌");
    }

    static void weather(final MainActivity a, final String city, final boolean dialog) {
        a.append("景兆", "先生，我去查" + city + "的天气，稍等。");
        new Thread(() -> {
            try {
                double lat = 28.68, lon = 116.06; String name = "南昌";
                if (!city.equals("南昌")) {
                    JSONObject g = getJson("https://geocoding-api.open-meteo.com/v1/search?name="
                        + URLEncoder.encode(city, "UTF-8") + "&count=1&language=zh&format=json");
                    JSONArray r = g.optJSONArray("results");
                    if (r == null || r.length() == 0) throw new Exception("没找到「" + city + "」这个城市，换个写法试试");
                    JSONObject o = r.getJSONObject(0);
                    lat = o.getDouble("latitude"); lon = o.getDouble("longitude");
                    name = o.optString("name", city);
                    String admin = o.optString("admin1", "");
                    if (!admin.isEmpty() && !admin.contains(name)) name = admin + name;
                }
                JSONObject j = getJson("https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon
                    + "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m"
                    + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"
                    + "&timezone=auto&forecast_days=4");
                JSONObject cur = j.getJSONObject("current");
                StringBuilder sb = new StringBuilder();
                sb.append("先生，").append(name).append("现在").append(wmo(cur.optInt("weather_code", -1)))
                  .append("，").append(fmt1(cur.optDouble("temperature_2m"))).append("度，体感")
                  .append(fmt1(cur.optDouble("apparent_temperature"))).append("度，湿度")
                  .append(cur.isNull("relative_humidity_2m") ? "未知" : cur.optInt("relative_humidity_2m") + "%").append("，风速")
                  .append(fmt1(cur.optDouble("wind_speed_10m"))).append("公里每小时。");
                JSONObject daily = j.optJSONObject("daily");
                if (daily != null) {
                    JSONArray time = daily.optJSONArray("time"), code = daily.optJSONArray("weather_code"),
                        mx = daily.optJSONArray("temperature_2m_max"), mn = daily.optJSONArray("temperature_2m_min"),
                        pp = daily.optJSONArray("precipitation_probability_max");
                    String[] label = {"今天", "明天", "后天", "大后天"};
                    sb.append("\n未来三天：");
                    for (int i = 1; i < 4 && time != null && i < time.length(); i++) {
                        if (i > 1) sb.append("；");
                        sb.append(label[i]).append("（").append(dayLabel(time.optString(i))).append("）")
                          .append(wmo(code == null ? -1 : code.optInt(i, -1))).append("，")
                          .append(fmt1(mn == null ? Double.NaN : mn.optDouble(i))).append("到")
                          .append(fmt1(mx == null ? Double.NaN : mx.optDouble(i))).append("度");
                        if (pp != null && !pp.isNull(i)) sb.append("，降雨概率").append(pp.optInt(i)).append("%");
                    }
                    sb.append("。");
                }
                final String text = sb.toString();
                final String title = name + "天气";
                // 查其他城市不覆盖默认城市；改默认城市说「我住在X」
                a.h.post(() -> {
                    a.reply(text);
                    if (dialog) a.hudShow(a.hud(title).setView(a.hudBody(text)).setPositiveButton("知道了", null));
                });
            } catch (final Exception e) {
                a.h.post(() -> a.reply("先生，天气没查成：" + errText(e) + "。我不编数字，网络好了您再喊我查。"));
            }
        }).start();
    }

    static JSONObject getJson(String url) throws Exception {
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

    static String wmo(int code) {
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

    static String dayLabel(String ymd) {
        try {
            Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).parse(ymd);
            return new SimpleDateFormat("MM月dd日EEEE", Locale.CHINA).format(d);
        } catch (Exception e) { return ymd; }
    }

    // ================= 2 日程 =================
    static JSONArray load(MainActivity a, String key) {
        try { return new JSONArray(a.sp.getString(key, "[]")); } catch (Exception e) { return new JSONArray(); }
    }
    static void save(MainActivity a, String key, JSONArray arr) {
        a.sp.edit().putString(key, arr.toString()).apply();
    }

    static boolean schedule(MainActivity a, String s) {
        if (s.contains("删除") || s.contains("取消") || s.contains("删掉")) return deleteSchedule(a, s);
        if (s.contains("我的日程") || s.contains("查看") || s.contains("看看") || s.equals("日程")
                || s.contains("今天日程") || s.contains("明天日程") || s.contains("日程表")) {
            int dayOff = s.contains("明天") ? 1 : (s.contains("今天") ? 0 : -1);
            rearmAll(a);
            a.reply(scheduleText(a, dayOff)); return true;
        }
        addSchedule(a, s); return true;
    }

    static void addSchedule(MainActivity a, String s) {
        When w = parseWhen(s);
        if (w.invalid != null) { a.reply("先生，" + w.invalid + "，我没记。换个说法再试。"); return; }
        String title = cleanTitle(w.rest);
        if (title.isEmpty()) {
            a.reply("先生，日程内容没听清。像这样说：「日程 明天15点开会」。"); return;
        }
        if (!w.hasDate && !w.hasTime) {
            a.reply("先生，「" + title + "」安排在什么时候？像这样说：「日程 明天15点" + title + "」，我再记，免得记错日子。");
            return;
        }
        if (!w.hasTime) { w.cal.set(Calendar.HOUR_OF_DAY, 9); w.cal.set(Calendar.MINUTE, 0); }
        w.cal.set(Calendar.SECOND, 0);
        JSONArray arr = load(a, "schedules");
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && o.optLong("at") == w.cal.getTimeInMillis()
                    && o.optString("title").equals(title)) {
                a.reply("先生，这条日程已经记过了：" + whenText(w.cal.getTimeInMillis(), w.hasTime)
                    + " " + title + "，我不重复记。");
                return;
            }
        }
        JSONObject item;
        try {
            item = new JSONObject().put("at", w.cal.getTimeInMillis()).put("title", title)
                .put("hasTime", w.hasTime).put("created", System.currentTimeMillis());
            arr.put(item);
        } catch (Exception e) { a.reply("先生，日程没记上：" + errText(e)); return; }
        save(a, "schedules", arr);
        boolean future = w.cal.getTimeInMillis() > System.currentTimeMillis();
        boolean reminded = future && armReminder(a, item);
        a.reply("记下了，先生。" + whenText(w.cal.getTimeInMillis(), w.hasTime) + "：" + title
            + (w.hasTime ? "。" : "（没说几点，我先记在上午9点）。")
            + (!future ? "注意：这个时间已经过了，我只记录、不提醒。"
               : reminded ? "到时我" + Tts.reminderModeText(Tts.reminderMode(a,
                       w.cal.getTimeInMillis(),
                       title.contains("吃药") || title.contains("闹钟") || title.contains("起床")
                               || title.contains("赶车") || title.contains("航班")
                               || title.contains("高铁")))
                       + "提醒您（勿扰/静音开着的话，到时以那个为准，我不出声）。"
               : "但提醒没设上（系统限制），请您自己留意时间。"));
    }

    static int reminderId(JSONObject o) {
        return (o.optString("title") + "@" + o.optLong("at")).hashCode() & 0x3fffffff;
    }
    static PendingIntent reminderPi(MainActivity a, JSONObject o, boolean create) {
        Intent i = new Intent(a, ReminderReceiver.class);
        i.putExtra("text", "日程到了：" + o.optString("title"));
        i.putExtra("at", o.optLong("at"));
        // 吃药/赶车这类错过就误事的，深夜也震动叫醒；普通日程深夜只静默躺着。
        String title = o.optString("title");
        i.putExtra("urgent", title.contains("吃药") || title.contains("闹钟")
                || title.contains("起床") || title.contains("赶车")
                || title.contains("航班") || title.contains("高铁"));
        int flags = PendingIntent.FLAG_IMMUTABLE
                | (create ? PendingIntent.FLAG_UPDATE_CURRENT : PendingIntent.FLAG_NO_CREATE);
        return PendingIntent.getBroadcast(a, reminderId(o), i, flags);
    }
    static boolean armReminder(MainActivity a, JSONObject o) {
        long at = o.optLong("at");
        if (at <= System.currentTimeMillis()) return false;
        try {
            AlarmManager am = (AlarmManager) a.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return false;
            PendingIntent pi = reminderPi(a, o, true);
            try {
                if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms())
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
                else if (Build.VERSION.SDK_INT >= 23)
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
                else am.set(AlarmManager.RTC_WAKEUP, at, pi);
            } catch (SecurityException se) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            }
            return true;
        } catch (Exception e) { return false; }
    }
    static void rearmAll(MainActivity a) {
        // 旧版本记的日程没有提醒，查看时给未来的补上（同 id 覆盖，不重复）
        JSONArray arr = load(a, "schedules");
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) armReminder(a, o);
        }
    }
    static void cancelReminder(MainActivity a, JSONObject o) {
        try {
            AlarmManager am = (AlarmManager) a.getSystemService(Context.ALARM_SERVICE);
            PendingIntent pi = reminderPi(a, o, false);
            if (am != null && pi != null) { am.cancel(pi); pi.cancel(); }
        } catch (Exception ignored) {}
    }

    static ArrayList<JSONObject> sortedSchedules(MainActivity a) {
        JSONArray arr = load(a, "schedules");
        ArrayList<JSONObject> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) { JSONObject o = arr.optJSONObject(i); if (o != null) list.add(o); }
        Collections.sort(list, (x, y) -> Long.compare(x.optLong("at"), y.optLong("at")));
        return list;
    }

    static String scheduleText(MainActivity a, int dayOff) {
        ArrayList<JSONObject> list = sortedSchedules(a);
        long now = System.currentTimeMillis();
        Calendar target = Calendar.getInstance(); target.add(Calendar.DAY_OF_YEAR, Math.max(0, dayOff));
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (int i = 0; i < list.size(); i++) {
            JSONObject o = list.get(i); long at = o.optLong("at");
            if (dayOff >= 0 && !sameDay(at, target.getTimeInMillis())) continue;
            shown++;
            sb.append(shown).append(". ").append(whenText(at, o.optBoolean("hasTime", true)))
              .append(" ").append(o.optString("title")).append(at < now ? "（已过）" : "").append("\n");
        }
        if (shown == 0) return dayOff == 0 ? "先生，今天没有日程。" : dayOff == 1 ? "先生，明天没有日程。"
            : "先生，您还没有日程。说「日程 明天15点开会」我来记。";
        String head = dayOff == 0 ? "先生，今天的日程：\n" : dayOff == 1 ? "先生，明天的日程：\n" : "先生，您的日程：\n";
        return head + sb.toString().trim() + "\n删除说「删除日程 编号」或「删除日程 开会」。";
    }

    static boolean deleteSchedule(MainActivity a, String s) {
        ArrayList<JSONObject> list = sortedSchedules(a);
        if (list.isEmpty()) { a.reply("先生，没有日程可删。"); return true; }
        String kw = cleanTitle(s.replaceAll("删除|取消|删掉", ""));
        JSONObject hit = null;
        Matcher num = Pattern.compile("^(\\d{1,2})$").matcher(kw);
        if (num.find()) {
            int idx = Integer.parseInt(num.group(1)) - 1;
            if (idx >= 0 && idx < list.size()) hit = list.get(idx);
        } else if (!kw.isEmpty()) {
            ArrayList<JSONObject> hits = new ArrayList<>();
            for (JSONObject o : list) if (o.optString("title").contains(kw)) hits.add(o);
            if (hits.size() == 1) hit = hits.get(0);
            else if (hits.size() > 1) {
                a.reply("先生，叫「" + kw + "」的日程有 " + hits.size() + " 条，我先不乱删。\n"
                    + scheduleText(a, -1)); return true;
            }
        }
        if (hit == null) { a.reply("先生，没找到要删的那条。\n" + scheduleText(a, -1)); return true; }
        removeSchedule(a, hit);
        a.reply("删掉了，先生：" + whenText(hit.optLong("at"), hit.optBoolean("hasTime", true))
            + " " + hit.optString("title") + "。");
        return true;
    }

    static void removeSchedule(MainActivity a, JSONObject target) {
        JSONArray arr = load(a, "schedules"); JSONArray out = new JSONArray();
        boolean removed = false;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (!removed && o != null && o.optLong("at") == target.optLong("at")
                    && o.optString("title").equals(target.optString("title"))) { removed = true; continue; }
            if (o != null) out.put(o);
        }
        save(a, "schedules", out);
        if (removed) cancelReminder(a, target);
    }

    static void scheduleDialog(final MainActivity a) {
        rearmAll(a);
        final ArrayList<JSONObject> list = sortedSchedules(a);
        if (list.isEmpty()) {
            a.hudShow(a.hud("我的日程").setView(a.hudBody("先生，还没有日程。点「添加」记一条。"))
                .setPositiveButton("添加", (d, w) -> prompt(a, "添加日程", "如：明天15点开会",
                    s -> { if (!s.isEmpty()) addSchedule(a, s); }))
                .setNegativeButton("关闭", null));
            return;
        }
        String[] items = new String[list.size()];
        long now = System.currentTimeMillis();
        for (int i = 0; i < list.size(); i++) {
            JSONObject o = list.get(i);
            items[i] = whenText(o.optLong("at"), o.optBoolean("hasTime", true)) + "  " + o.optString("title")
                + (o.optLong("at") < now ? "（已过）" : "");
        }
        a.hudShow(a.hud("我的日程（点一条删除）").setAdapter(a.hudAdapter(items), (d, w) -> {
            final JSONObject o = list.get(w);
            a.hudShow(a.hud("删除这条日程？")
                .setMessage(whenText(o.optLong("at"), o.optBoolean("hasTime", true)) + " " + o.optString("title"))
                .setPositiveButton("删除", (d2, w2) -> { removeSchedule(a, o);
                    a.reply("删掉了，先生：" + o.optString("title") + "。"); })
                .setNegativeButton("留着", null));
        }).setPositiveButton("添加", (d, w) -> prompt(a, "添加日程", "如：明天15点开会",
            s -> { if (!s.isEmpty()) addSchedule(a, s); }))
          .setNegativeButton("关闭", null));
    }

    // ================= 3 闹钟（系统时钟） =================
    static boolean alarm(MainActivity a, String s) {
        if (s.contains("查看") || s.contains("我的闹钟") || s.equals("闹钟")) {
            try { a.startActivity(new Intent(AlarmClock.ACTION_SHOW_ALARMS));
                a.reply("先生，系统闹钟列表打开了。");
            } catch (Exception e) { a.reply("先生，系统闹钟没打开：" + errText(e)); }
            return true;
        }
        if (s.contains("删除") || s.contains("取消") || s.contains("关掉")) {
            try { a.startActivity(new Intent(AlarmClock.ACTION_SHOW_ALARMS));
                a.reply("先生，闹钟在系统时钟里管，我把列表打开了，您在里面关掉即可，我不假装已删。");
            } catch (Exception e) { a.reply("先生，系统闹钟没打开：" + errText(e)); }
            return true;
        }
        setAlarm(a, s); return true;
    }

    static void setAlarm(MainActivity a, String s) {
        When w = parseWhen(s);
        if (w.invalid != null) { a.reply("先生，" + w.invalid + "，闹钟没设。"); return; }
        if (!w.hasTime) { a.reply("先生，几点叫您？像这样说：「闹钟 明早7点」。"); return; }
        boolean daily = s.contains("每天") || s.contains("每日");
        boolean workdays = s.contains("工作日");
        if (w.hasDate && !daily && !workdays) {
            // 系统闹钟只有时刻、没有日期：指定日不是下一次响铃日时改用日程提醒，不假装
            Calendar next = Calendar.getInstance();
            next.set(Calendar.HOUR_OF_DAY, w.cal.get(Calendar.HOUR_OF_DAY));
            next.set(Calendar.MINUTE, w.cal.get(Calendar.MINUTE));
            next.set(Calendar.SECOND, 0); next.set(Calendar.MILLISECOND, 0);
            if (next.getTimeInMillis() <= System.currentTimeMillis()) next.add(Calendar.DAY_OF_YEAR, 1);
            if (!sameDay(next.getTimeInMillis(), w.cal.getTimeInMillis())) {
                String title = cleanTitle(w.rest);
                if (title.isEmpty() || title.equals("起床")) title = "闹钟提醒";
                try {
                    JSONObject item = new JSONObject().put("at", w.cal.getTimeInMillis())
                        .put("title", title).put("hasTime", true)
                        .put("created", System.currentTimeMillis());
                    JSONArray arr = load(a, "schedules"); arr.put(item); save(a, "schedules", arr);
                    boolean ok = armReminder(a, item);
                    a.reply("先生，系统闹钟只能设时刻、设不了具体日期。您说的"
                        + whenText(w.cal.getTimeInMillis(), true) + "，我改记成日程"
                        + (ok ? "并设了到时通知提醒（是通知、不是闹钟铃声）。" : "，但提醒没设上，请留意。")
                        + "要每天响就说「每天" + w.cal.get(Calendar.HOUR_OF_DAY) + "点闹钟」。");
                } catch (Exception e) { a.reply("先生，闹钟没设上：" + errText(e)); }
                return;
            }
        }
        int hour = w.cal.get(Calendar.HOUR_OF_DAY), min = w.cal.get(Calendar.MINUTE);
        String label = cleanTitle(w.rest.replaceAll("每天|每日|工作日", " "));
        if (label.isEmpty() || label.equals("起床")) label = "景兆闹钟";
        // 先试静默设置（需 manifest 声明 SET_ALARM 权限），失败回退打开系统时钟让先生确认
        try {
            Intent i = new Intent(AlarmClock.ACTION_SET_ALARM);
            i.putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, min)
             .putExtra(AlarmClock.EXTRA_MESSAGE, label).putExtra(AlarmClock.EXTRA_SKIP_UI, true);
            if (daily) i.putExtra(AlarmClock.EXTRA_DAYS,
                    new ArrayList<>(Arrays.asList(1, 2, 3, 4, 5, 6, 7)));
            if (workdays) i.putExtra(AlarmClock.EXTRA_DAYS,
                    new ArrayList<>(Arrays.asList(2, 3, 4, 5, 6)));
            a.startActivity(i);
            a.reply("闹钟设好了，先生。" + (daily ? "每天" : workdays ? "工作日" : "")
                    + String.format(Locale.CHINA, "%02d:%02d", hour, min) + "，" + label
                    + "。若系统时钟弹出来让您确认，点保存即可。");
            return;
        } catch (Exception e1) {
            try {
                Intent i = new Intent(AlarmClock.ACTION_SET_ALARM);
                i.putExtra(AlarmClock.EXTRA_HOUR, hour).putExtra(AlarmClock.EXTRA_MINUTES, min)
                 .putExtra(AlarmClock.EXTRA_MESSAGE, label).putExtra(AlarmClock.EXTRA_SKIP_UI, false);
                if (daily) i.putExtra(AlarmClock.EXTRA_DAYS,
                        new ArrayList<>(Arrays.asList(1, 2, 3, 4, 5, 6, 7)));
                if (workdays) i.putExtra(AlarmClock.EXTRA_DAYS,
                        new ArrayList<>(Arrays.asList(2, 3, 4, 5, 6)));
                a.startActivity(i);
                a.reply("先生，我把系统闹钟打开了，时间已填好 "
                    + String.format(Locale.CHINA, "%02d:%02d", hour, min) + "，您点保存确认一下。");
            } catch (Exception e2) {
                a.reply("先生，系统闹钟没调起来：" + errText(e2) + "。您手动在时钟里设 "
                    + String.format(Locale.CHINA, "%02d:%02d", hour, min) + " 吧。");
            }
        }
    }

    // ================= 4 记账 =================
    static boolean ledger(MainActivity a, String s) {
        if ((s.contains("删除") || s.contains("删掉")) && s.contains("账单") && !s.contains("最后一笔")) {
            a.reply("先生，账单是汇总、不能整份删。要删最近一笔说「删最后一笔账」，或点「本月账单」逐笔删。");
            return true;
        }
        if (s.contains("账单") || s.contains("汇总") || s.contains("查账") || s.contains("花了多少")
                || s.contains("支出多少") || s.contains("收入多少") || s.equals("记账")) {
            int off = s.contains("上月") || s.contains("上个月") ? -1 : 0;
            boolean todayOnly = s.contains("今天") || s.contains("今日");
            a.reply(ledgerText(a, off, todayOnly)); return true;
        }
        if (s.contains("删") && s.contains("账")) {
            JSONArray arr = load(a, "ledger");
            if (arr.length() == 0) { a.reply("先生，账本是空的。"); return true; }
            JSONObject last = arr.optJSONObject(arr.length() - 1);
            arr.remove(arr.length() - 1); save(a, "ledger", arr);
            a.reply("删掉了最后一笔，先生：" + (last == null ? "" :
                (last.optString("type").equals("in") ? "收入" : "支出") + money(last.optDouble("amount"))
                + "元 " + last.optString("note")) + "。");
            return true;
        }
        addLedger(a, s); return true;
    }

    static void addLedger(MainActivity a, String s) {
        boolean income = !s.contains("花了") && !s.contains("支出")
            && (s.contains("收入") || s.contains("赚了") || s.contains("进账")
            || s.contains("收款") || s.contains("到账") || s.contains("收到")
            || s.contains("发工资") || s.contains("工资"));
        int from = 0;
        for (String k : new String[]{"花了", "收入", "支出", "赚了", "记账", "记一笔"}) {
            int p = s.indexOf(k); if (p >= 0) { from = p + k.length(); break; }
        }
        Matcher m = Pattern.compile("([0-9]+(?:\\.[0-9]{1,2})?|[一二两三四五六七八九十百千万]+)\\s*(?:元|块钱|块)?")
            .matcher(s.substring(from));
        if (!m.find() && from > 0) m = Pattern.compile("([0-9]+(?:\\.[0-9]{1,2})?|[一二两三四五六七八九十百千万]+)")
            .matcher(s);
        if (!m.find()) { a.reply("先生，金额没听清。像这样说：「花了30吃饭」或「记账 收入500工资」。"); return; }
        double amount = parseAmount(m.group(1));
        // 口语「五块五」=5.5、「五块五毛」=5.5
        Matcher kuai = Pattern.compile("([0-9]+|[一二两三四五六七八九十]+)块([0-9]|[一二两三四五六七八九])毛?").matcher(s);
        if (kuai.find() && amount == parseAmount(kuai.group(1)))
            amount += parseAmount(kuai.group(2)) / 10.0;
        if (amount <= 0 || amount > 100000000) { a.reply("先生，这个金额不对，我没记。"); return; }
        String note = cleanTitle(s.replace(m.group(0), " ")
            .replaceAll("记账|记一笔|花了|收入|支出|赚了|进账|收款", " "));
        if (note.isEmpty()) note = income ? "收入" : "支出";
        String cat = category(note, income);
        JSONArray arr = load(a, "ledger");
        try {
            arr.put(new JSONObject().put("at", System.currentTimeMillis()).put("amount", amount)
                .put("type", income ? "in" : "out").put("cat", cat).put("note", note));
        } catch (Exception e) { a.reply("先生，账没记上：" + errText(e)); return; }
        save(a, "ledger", arr);
        a.reply("记下了，先生。" + (income ? "收入" : "支出") + money(amount) + "元，" + note
            + "（" + cat + "）。说「本月账单」我给您汇总。");
    }

    static String category(String note, boolean income) {
        String[][] rules = {
            {"餐饮", "吃饭|外卖|奶茶|咖啡|食品|零食|水果|买菜|餐厅|早餐|午饭|晚饭|夜宵|饮料|粉|面|饭"},
            {"交通", "打车|公交|地铁|加油|停车|高铁|火车|机票|滴滴|出租"},
            {"购物", "淘宝|京东|拼多多|衣服|鞋|购物|网购"},
            {"通讯", "话费|流量|宽带"},
            {"娱乐", "电影|游戏|会员|演唱会|ktv|KTV"},
            {"医疗", "药|医院|看病|体检"},
            {"学习", "书|课程|培训|学费|文具"},
            {"居住", "房租|水电|物业|燃气"},
            {"工资", "工资|奖金|薪"},
        };
        for (String[] r : rules) if (Pattern.compile(r[1]).matcher(note).find()) return r[0];
        return income ? "其他收入" : "其他";
    }

    static String ledgerText(MainActivity a, int monthOff, boolean todayOnly) {
        JSONArray arr = load(a, "ledger");
        Calendar cal = Calendar.getInstance(); cal.add(Calendar.MONTH, monthOff);
        int y = cal.get(Calendar.YEAR), mo = cal.get(Calendar.MONTH);
        double out = 0, in = 0; int count = 0;
        TreeMap<String, Double> byCat = new TreeMap<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i); if (o == null) continue;
            long at = o.optLong("at");
            if (todayOnly) { if (!sameDay(at, System.currentTimeMillis())) continue; }
            else {
                Calendar c = Calendar.getInstance(); c.setTimeInMillis(at);
                if (c.get(Calendar.YEAR) != y || c.get(Calendar.MONTH) != mo) continue;
            }
            count++;
            double amt = o.optDouble("amount");
            if (o.optString("type").equals("in")) in += amt;
            else { out += amt; byCat.put(o.optString("cat", "其他"),
                (byCat.containsKey(o.optString("cat", "其他")) ? byCat.get(o.optString("cat", "其他")) : 0) + amt); }
        }
        String head = todayOnly ? "先生，今天" : monthOff == -1 ? "先生，上个月" : "先生，本月";
        if (count == 0) return head + "还没有账。说「花了30吃饭」我来记。";
        StringBuilder sb = new StringBuilder(head + "共 " + count + " 笔：支出 " + money(out)
            + " 元，收入 " + money(in) + " 元，结余 " + money(in - out) + " 元。");
        if (!byCat.isEmpty()) {
            ArrayList<Map.Entry<String, Double>> es = new ArrayList<>(byCat.entrySet());
            Collections.sort(es, (x, z) -> Double.compare(z.getValue(), x.getValue()));
            sb.append("\n支出分类：");
            for (int i = 0; i < es.size(); i++) {
                if (i > 0) sb.append("，");
                sb.append(es.get(i).getKey()).append(" ").append(money(es.get(i).getValue())).append("元");
            }
            sb.append("。");
        }
        return sb.toString();
    }

    static void ledgerDialog(final MainActivity a) {
        final JSONArray arr = load(a, "ledger");
        LinearLayout lay = new LinearLayout(a); lay.setOrientation(LinearLayout.VERTICAL);
        lay.setPadding(a.dp(20), a.dp(8), a.dp(20), a.dp(4));
        TextView sum = a.tv(ledgerText(a, 0, false), 15, MainActivity.HUD_SUB);
        sum.setLineSpacing(a.dp(2), 1.2f); lay.addView(sum);
        if (arr.length() > 0) {
            lay.addView(a.hudHead("最近几笔（点一条删除）"));
            int start = Math.max(0, arr.length() - 8);
            for (int i = arr.length() - 1; i >= start; i--) {
                final int idx = i; JSONObject o = arr.optJSONObject(i); if (o == null) continue;
                Button b = a.btn(new SimpleDateFormat("MM-dd", Locale.CHINA).format(new Date(o.optLong("at")))
                    + "  " + (o.optString("type").equals("in") ? "+" : "-") + money(o.optDouble("amount"))
                    + "  " + o.optString("note") + "（" + o.optString("cat") + "）");
                b.setGravity(android.view.Gravity.LEFT);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
                lp.topMargin = a.dp(6); b.setLayoutParams(lp);
                final String desc = b.getText().toString();
                b.setOnClickListener(v -> a.hudShow(a.hud("删除这笔账？").setMessage(desc)
                    .setPositiveButton("删除", (d, w) -> {
                        JSONArray cur = load(a, "ledger");
                        if (idx < cur.length()) { cur.remove(idx); save(a, "ledger", cur); }
                        a.reply("删掉了那笔账，先生。"); ledgerDialog(a);
                    }).setNegativeButton("留着", null)));
                lay.addView(b);
            }
        }
        ScrollView sv = new ScrollView(a); sv.setBackgroundColor(0); sv.addView(lay);
        a.hudShow(a.hud("本月账单").setView(sv)
            .setPositiveButton("记一笔", (d, w) -> prompt(a, "记一笔", "如：花了30吃饭 / 收入500工资",
                s -> { if (!s.isEmpty()) addLedger(a, s); }))
            .setNegativeButton("关闭", null), 0.94f, 0.85f);
    }

    // ================= 5 购物清单 =================
    static boolean shopping(MainActivity a, String s) {
        if (s.contains("清空")) {
            int n = load(a, "shopping").length();
            save(a, "shopping", new JSONArray());
            a.reply(n == 0 ? "先生，购物清单本来就是空的。" : "清空了，先生。原清单 " + n + " 件都移除了。");
            return true;
        }
        if (s.contains("勾掉") || s.contains("划掉") || s.contains("买完了") || s.contains("买完")
                || s.contains("已买")) {
            String kw = cleanTitle(s.replaceAll("勾掉|划掉|买完了|买完|已买|购物清单|清单|里的|的", " "));
            return toggleShopping(a, kw, true);
        }
        if (s.contains("删除") || s.contains("移除") || s.contains("去掉")) {
            String kw = cleanTitle(s.replaceAll("删除|移除|去掉|购物清单|清单|里的|的", " "));
            return removeShopping(a, kw);
        }
        if (s.contains("查看") || s.contains("看看") || s.contains("我的") || s.equals("购物清单")
                || s.equals("清单") || s.contains("购物清单有什么") || s.contains("清单有什么")) {
            a.reply(shoppingText(a)); return true;
        }
        String body = s.replaceAll("^(添加|加|添)", " ")
            .replaceAll("(加|添加|添)?到?(购物)?清单(里)?", " ")
            .replaceAll("购物清单|清单", " ");
        body = cleanTitle(body.replaceAll("^(加|添加|添)\\s*", ""));
        if (body.isEmpty()) { a.reply(shoppingText(a)); return true; }
        addShopping(a, body); return true;
    }

    static void addShopping(MainActivity a, String body) {
        String[] parts = body.split("[、,，/]|和");
        JSONArray arr = load(a, "shopping");
        ArrayList<String> added = new ArrayList<>(), dup = new ArrayList<>();
        for (String p : parts) {
            String name = p.trim().replaceAll("^(买|要买|需要)", "").trim();
            if (name.isEmpty()) continue;
            boolean exists = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && o.optString("name").equals(name)) {
                    if (!o.optBoolean("done")) exists = true;
                    else { // 之前买完勾掉的同名物品：恢复为待买，不造重复条目
                        try { o.put("done", false); } catch (Exception e) {}
                        added.add(name); exists = true;
                    }
                    break;
                }
            }
            if (exists) { if (!added.contains(name)) dup.add(name); continue; }
            try { arr.put(new JSONObject().put("name", name).put("done", false)
                .put("at", System.currentTimeMillis())); added.add(name); } catch (Exception e) {}
        }
        save(a, "shopping", arr);
        if (added.isEmpty() && dup.isEmpty()) { a.reply("先生，没听清要买什么。像这样说：「购物清单 加牛奶」。"); return; }
        StringBuilder sb = new StringBuilder("先生，");
        if (!added.isEmpty()) sb.append("已加进购物清单：").append(join(added)).append("。");
        if (!dup.isEmpty()) sb.append(join(dup)).append("清单里已经有了，没重复加。");
        sb.append("现在共 ").append(arr.length()).append(" 件。");
        a.reply(sb.toString());
    }

    static String shoppingText(MainActivity a) {
        JSONArray arr = load(a, "shopping");
        if (arr.length() == 0) return "先生，购物清单是空的。说「购物清单 加牛奶」我来记。";
        StringBuilder sb = new StringBuilder("先生，购物清单：\n");
        int left = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i); if (o == null) continue;
            boolean done = o.optBoolean("done"); if (!done) left++;
            sb.append(i + 1).append(". ").append(done ? "☑ " : "☐ ").append(o.optString("name")).append("\n");
        }
        return sb.toString().trim() + "\n还有 " + left + " 件没买。买完说「勾掉牛奶」，清空说「清空购物清单」。";
    }

    static int findShopping(JSONArray arr, String kw) {
        if (kw.matches("\\d{1,2}")) {
            int idx = Integer.parseInt(kw) - 1;
            return idx >= 0 && idx < arr.length() ? idx : -1;
        }
        int partial = -1, partialCount = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i); if (o == null) continue;
            String name = o.optString("name");
            if (name.equals(kw)) return i;
            if (name.contains(kw) || kw.contains(name)) { partial = i; partialCount++; }
        }
        return partialCount == 1 ? partial : -2;
    }

    static boolean toggleShopping(MainActivity a, String kw, boolean done) {
        JSONArray arr = load(a, "shopping");
        if (arr.length() == 0) { a.reply("先生，购物清单是空的。"); return true; }
        if (kw.isEmpty()) { a.reply("先生，勾掉哪一件？\n" + shoppingText(a)); return true; }
        int idx = findShopping(arr, kw);
        if (idx == -2) { a.reply("先生，叫「" + kw + "」的不止一件，我先不乱勾。\n" + shoppingText(a)); return true; }
        if (idx < 0) { a.reply("先生，清单里没有「" + kw + "」。\n" + shoppingText(a)); return true; }
        JSONObject o = arr.optJSONObject(idx);
        try { o.put("done", done); } catch (Exception e) {}
        save(a, "shopping", arr);
        int left = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject x = arr.optJSONObject(i); if (x != null && !x.optBoolean("done")) left++;
        }
        a.reply("勾掉了，先生：" + o.optString("name") + "。" + (left == 0 ? "清单全买齐了。" : "还剩 " + left + " 件没买。"));
        return true;
    }

    static boolean removeShopping(MainActivity a, String kw) {
        JSONArray arr = load(a, "shopping");
        if (arr.length() == 0) { a.reply("先生，购物清单是空的。"); return true; }
        int idx = kw.isEmpty() ? -1 : findShopping(arr, kw);
        if (idx < 0) { a.reply("先生，没找到要删的那件。\n" + shoppingText(a)); return true; }
        JSONObject o = arr.optJSONObject(idx);
        arr.remove(idx); save(a, "shopping", arr);
        a.reply("从清单移除了，先生：" + (o == null ? kw : o.optString("name")) + "。");
        return true;
    }

    static void shoppingDialog(final MainActivity a) {
        final JSONArray arr = load(a, "shopping");
        if (arr.length() == 0) {
            a.hudShow(a.hud("购物清单").setView(a.hudBody("先生，清单是空的。点「添加」记一件。"))
                .setPositiveButton("添加", (d, w) -> prompt(a, "添加购物", "如：牛奶、鸡蛋",
                    s -> { if (!s.isEmpty()) addShopping(a, s); }))
                .setNegativeButton("关闭", null));
            return;
        }
        String[] items = new String[arr.length()];
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            items[i] = o == null ? "" : (o.optBoolean("done") ? "☑ " : "☐ ") + o.optString("name");
        }
        a.hudShow(a.hud("购物清单（点一件勾掉/恢复）").setAdapter(a.hudAdapter(items), (d, w) -> {
            JSONArray cur = load(a, "shopping");
            JSONObject o = cur.optJSONObject(w);
            if (o != null) {
                try { o.put("done", !o.optBoolean("done")); } catch (Exception e) {}
                save(a, "shopping", cur);
                a.append("景兆", (o.optBoolean("done") ? "勾掉了：" : "恢复了：") + o.optString("name"));
            }
            shoppingDialog(a);
        }).setPositiveButton("添加", (d, w) -> prompt(a, "添加购物", "如：牛奶、鸡蛋",
            s -> { if (!s.isEmpty()) addShopping(a, s); }))
          .setNeutralButton("清空", (d, w) -> {
              a.hudShow(a.hud("清空购物清单？").setMessage("共 " + load(a, "shopping").length() + " 件，清空后不能恢复。")
                  .setPositiveButton("清空", (d2, w2) -> { save(a, "shopping", new JSONArray());
                      a.reply("购物清单清空了，先生。"); })
                  .setNegativeButton("留着", null));
          })
          .setNegativeButton("关闭", null));
    }

    // ================= 时间 / 数字解析 =================
    static class When { Calendar cal; boolean hasDate, hasTime; String rest; String invalid; }

    static When parseWhen(String s) {
        When w = new When();
        w.cal = Calendar.getInstance();
        String rest = s;
        String period = "";
        // 相对偏移：一小时后 / 半小时后 / 30分钟后
        Matcher off = Pattern.compile("(半|[0-9]+|[一二两三四五六七八九十]+)\\s*(小时|分钟|分)后").matcher(rest);
        if (off.find()) {
            double n = off.group(1).equals("半") ? 0.5 : parseAmount(off.group(1));
            long mins = Math.round(n * (off.group(2).equals("小时") ? 60 : 1));
            if (mins > 0) {
                w.cal.add(Calendar.MINUTE, (int) mins);
                w.hasDate = true; w.hasTime = true;
                rest = rest.replace(off.group(0), " ");
                w.rest = rest;
                return w;
            }
        }
        // 月日
        Matcher md = Pattern.compile("(\\d{1,2})月(\\d{1,2})[日号]?").matcher(rest);
        if (md.find()) {
            int mo = Integer.parseInt(md.group(1)), dy = Integer.parseInt(md.group(2));
            if (mo < 1 || mo > 12 || dy < 1 || dy > 31) {
                w.invalid = mo + "月" + dy + "日不是有效日期";
            } else {
                w.cal.set(Calendar.MONTH, mo - 1);
                w.cal.set(Calendar.DAY_OF_MONTH, dy);
                if (w.cal.get(Calendar.MONTH) != mo - 1 || w.cal.get(Calendar.DAY_OF_MONTH) != dy)
                    w.invalid = mo + "月" + dy + "日不存在（这个月没有这一天）";
                else w.hasDate = true;
            }
            rest = rest.replace(md.group(0), " ");
        }
        // 相对日
        String[][] rel = {{"大后天", "3", ""}, {"后天", "2", ""}, {"明天", "1", ""},
            {"明早", "1", "早上"}, {"明晨", "1", "早上"}, {"明晚", "1", "晚上"},
            {"今天", "0", ""}, {"今早", "0", "早上"}, {"今晨", "0", "早上"}, {"今晚", "0", "晚上"}};
        for (String[] r : rel) if (rest.contains(r[0])) {
            if (!w.hasDate) w.cal.add(Calendar.DAY_OF_YEAR, Integer.parseInt(r[1]));
            w.hasDate = true; period = r[2];
            rest = rest.replace(r[0], " "); break;
        }
        // 星期
        Matcher wk = Pattern.compile("(下)?(?:周|星期)([一二三四五六日天1-7])").matcher(rest);
        if (wk.find() && !w.hasDate) {
            int target = "一二三四五六".indexOf(wk.group(2)) + 2; // 周一=2 ... 周六=7
            if (wk.group(2).equals("日") || wk.group(2).equals("天")) target = 1;
            if (wk.group(2).matches("[1-7]")) target = Integer.parseInt(wk.group(2)) % 7 + 1;
            int cur = w.cal.get(Calendar.DAY_OF_WEEK);
            int diff;
            if (wk.group(1) != null) {
                // 下周X：下周一为基准（周一=0..周日=6）
                int curOff = (cur + 5) % 7, tgtOff = (target + 5) % 7;
                diff = (7 - curOff) + tgtOff;
            } else {
                diff = (target - cur + 7) % 7;
                if (diff == 0) diff = 7;
            }
            w.cal.add(Calendar.DAY_OF_YEAR, diff);
            w.hasDate = true;
            rest = rest.replace(wk.group(0), " ");
        }
        if (rest.contains("周末") && !w.hasDate) {
            int cur = w.cal.get(Calendar.DAY_OF_WEEK);
            int diff = (Calendar.SATURDAY - cur + 7) % 7; // 本周六（今天是周六就是今天）
            w.cal.add(Calendar.DAY_OF_YEAR, diff);
            w.hasDate = true;
            rest = rest.replace("周末", " ");
        }
        // 时刻
        Matcher tm = Pattern.compile("(凌晨|早上|上午|中午|下午|傍晚|晚上|夜里)?\\s*"
            + "([0-9]{1,2}|[一二两三四五六七八九十]{1,3})\\s*[:：点时]\\s*"
            + "(半|一刻|三刻|[0-9]{1,2}|[一二三四五六七八九十]{1,3})?\\s*分?").matcher(rest);
        if (tm.find()) {
            if (tm.group(1) != null) period = tm.group(1);
            int hour = (int) parseAmount(tm.group(2));
            int min = 0;
            if (tm.group(3) != null) min = tm.group(3).equals("半") ? 30
                    : tm.group(3).equals("一刻") ? 15 : tm.group(3).equals("三刻") ? 45
                    : (int) parseAmount(tm.group(3));
            if (hour < 0 || hour > 24 || min < 0 || min >= 60) {
                w.invalid = "「" + tm.group(0).trim() + "」不是有效时间";
            } else {
                if (hour == 24) hour = 0;
                if ((period.equals("下午") || period.equals("傍晚") || period.equals("晚上")
                        || period.equals("夜里")) && hour < 12) hour += 12;
                if (period.equals("中午") && hour < 11) hour += 12;
                if (period.equals("凌晨") && hour == 12) hour = 0;
                if (period.equals("晚上") && hour == 12) { hour = 0; w.cal.add(Calendar.DAY_OF_YEAR, 1); } // 今晚12点=明晨0点
                w.cal.set(Calendar.HOUR_OF_DAY, hour);
                w.cal.set(Calendar.MINUTE, min);
                w.hasTime = true;
                rest = rest.replace(tm.group(0), " ");
            }
        }
        w.cal.set(Calendar.SECOND, 0); w.cal.set(Calendar.MILLISECOND, 0);
        // 明确月日但已过去：按明年理解
        if (w.hasDate && w.cal.getTimeInMillis() < System.currentTimeMillis() - 86400000L
                && Pattern.compile("\\d{1,2}月\\d{1,2}").matcher(s).find())
            w.cal.add(Calendar.YEAR, 1);
        w.rest = rest;
        return w;
    }

    static String cleanTitle(String s) {
        String t = s.replaceAll("[，。,.：:；;！!？?、]", " ").trim();
        t = t.replaceAll("^(日程|闹钟|添加|新建|加|添|记一下|记|安排|设置|设|定|把|请|帮我|叫我|提醒我|的|\\s)+", "");
        t = t.replaceAll("(加到日程|记到日程|到日程|日程|购物清单|清单)$", "");
        t = t.replaceAll("^(日程|闹钟|添加|新建|加|添|记一下|记|安排|设置|设|定|把|请|帮我|叫我|提醒我|的|\\s)+", "");
        return t.replaceAll("\\s+", " ").trim();
    }

    static double parseAmount(String s) {
        if (s == null || s.isEmpty()) return 0;
        try { return Double.parseDouble(s); } catch (Exception e) {}
        // 一百五=150 / 一千五=1500 的口语省读
        Matcher mw = Pattern.compile("^(.+万)([一二两三四五六七八九])$").matcher(s);
        if (mw.find()) return parseAmount(mw.group(1)) + digitOf(mw.group(2).charAt(0)) * 1000;
        Matcher m = Pattern.compile("^(.+[百千])([一二两三四五六七八九])$").matcher(s);
        if (m.find()) {
            double base = parseAmount(m.group(1));
            double unit = m.group(1).endsWith("百") ? 10 : 100;
            return base + digitOf(m.group(2).charAt(0)) * unit;
        }
        if (s.contains("万")) {
            String[] p = s.split("万", 2);
            double hi = p[0].isEmpty() ? 1 : parseAmount(p[0]);
            double lo = p.length > 1 && !p[1].isEmpty() ? parseAmount(p[1]) : 0;
            return hi * 10000 + lo;
        }
        double result = 0, pending = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int d = digitOf(c);
            if (d >= 0) { pending = d; continue; }
            double unit = c == '十' ? 10 : c == '百' ? 100 : c == '千' ? 1000 : 0;
            if (unit > 0) {
                result += (pending < 0 ? 1 : pending) * unit;
                pending = -1;
            }
        }
        if (pending > 0) result += pending;
        return result;
    }

    static int digitOf(char c) {
        int i = "零一二三四五六七八九".indexOf(c);
        if (i >= 0) return i;
        if (c == '两') return 2;
        return -1;
    }

    // ================= 小工具 =================
    static boolean sameDay(long x, long y) {
        Calendar a = Calendar.getInstance(), b = Calendar.getInstance();
        a.setTimeInMillis(x); b.setTimeInMillis(y);
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
            && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }

    static String whenText(long at, boolean hasTime) {
        Calendar c = Calendar.getInstance(); c.setTimeInMillis(at);
        Calendar now = Calendar.getInstance();
        int diff = (int) ((stripDay(at) - stripDay(System.currentTimeMillis())) / 86400000L);
        String day = diff == 0 ? "今天" : diff == 1 ? "明天" : diff == 2 ? "后天" : diff == -1 ? "昨天"
            : new SimpleDateFormat("MM月dd日EEEE", Locale.CHINA).format(new Date(at));
        if (!hasTime) return day;
        return day + " " + String.format(Locale.CHINA, "%02d:%02d",
            c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE));
    }

    static long stripDay(long t) {
        Calendar c = Calendar.getInstance(); c.setTimeInMillis(t);
        c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0);
        return c.getTimeInMillis();
    }

    static String money(double v) {
        if (v == Math.floor(v)) return String.valueOf((long) v);
        return String.format(Locale.CHINA, "%.2f", v).replaceAll("0+$", "").replaceAll("\\.$", "");
    }

    static String fmt1(double v) {
        if (Double.isNaN(v)) return "未知";
        if (Math.abs(v) < 0.05) v = 0;
        return v == Math.floor(v) ? String.valueOf((long) v)
            : String.format(Locale.CHINA, "%.1f", v);
    }

    static String join(ArrayList<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) { if (i > 0) sb.append("、"); sb.append(list.get(i)); }
        return sb.toString();
    }

    static String errText(Exception e) {
        if (e instanceof UnknownHostException) return "网络不通（域名解析不了，多半没网）";
        if (e instanceof SocketTimeoutException) return "网络太慢，请求超时了";
        if (e instanceof ConnectException) return "连不上服务器（网络不通）";
        String m = e.getMessage();
        if (m == null || m.isEmpty()) return "出了点小问题（" + e.getClass().getSimpleName() + "）";
        return m.length() > 80 ? m.substring(0, 80) : m;
    }
}
