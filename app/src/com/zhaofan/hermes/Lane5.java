package com.zhaofan.hermes;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 路5 智能增强：多轮任务规划 / 文件管理 / 网页搜索播报 / 新闻简报。
 * 入口：handle() 接语音/文字指令，menu() 弹菜单。网络失败如实报错，不编造。
 * 计划清单存 SharedPreferences 键 lane5Tasks（JSON 数组；不用旧键 tasks，
 * 因为 MainActivity.runTask 把它当纯文本日志追加，混写会互相破坏；
 * 新建计划时仍往 tasks 追加一行日志保持兼容）。
 */
public class Lane5 {

    // ================= 入口 =================
    public static boolean handle(MainActivity a, String s) {
        if (a == null || s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;

        // 新闻简报
        if (t.contains("新闻简报") || t.contains("新闻播报") || t.contains("播报新闻")
                || t.contains("今日新闻") || t.contains("最新新闻")
                || t.contains("读新闻") || t.contains("念新闻")) {
            news(a); return true;
        }
        // 浏览器搜索兜底（须在普通搜索之前）
        Matcher bm = Pattern.compile("^(?:用浏览器搜|浏览器搜索|浏览器搜一下)[:：]?\\s*(.+)").matcher(t);
        if (bm.find()) { openBrowserSearch(a, cleanQuery(bm.group(1))); return true; }
        // 网页搜索
        Matcher sm = Pattern.compile("^(?:请|麻烦)?(?:帮我搜一下|帮我搜|网上搜一下|网上搜|搜一下|搜索一下|搜搜|搜索)[:：\\s]+(.+)").matcher(t);
        if (!sm.find()) {
            sm = Pattern.compile("^(?:搜一下|搜索一下)(.+)").matcher(t);
            if (!sm.find()) sm = null;
        }
        if (sm != null) {
            String q = cleanQuery(sm.group(1));
            if (q.startsWith("引擎") || q.startsWith("功能")) return false;
            if (q.isEmpty()) { a.reply("先生，要搜什么？说「搜一下」加上关键词即可。"); }
            else search(a, q);
            return true;
        }
        if (t.equals("搜一下") || t.equals("搜索")) {
            a.reply("先生，要搜什么？说「搜一下」加上关键词即可。"); return true;
        }
        // 文件：删除/分享指定文件（须在文件列表之前）
        Matcher dm = Pattern.compile("删除文件[:：]?\\s*(.+)").matcher(t);
        if (dm.find()) { deleteByName(a, dm.group(1).trim()); return true; }
        Matcher fm = Pattern.compile("分享文件[:：]?\\s*(.+)").matcher(t);
        if (fm.find()) { shareByName(a, fm.group(1).trim()); return true; }
        if (t.contains("我的文件") || t.contains("文件管理") || t.contains("查看文件")
                || t.contains("文件列表") || t.contains("下载目录") || t.contains("我的下载")) {
            files(a); return true;
        }
        // 计划：完成第N步 / 这一步完成
        Matcher cm = Pattern.compile("(?:完成第|打勾第)([0-9一二三四五六七八九十]+)(?:步|个)").matcher(t);
        boolean cmFound = cm.find();
        if (!cmFound) {
            cm = Pattern.compile("第([0-9一二三四五六七八九十]+)(?:步|个)(?:完成|打勾|做完了|好了)").matcher(t);
            cmFound = cm.find();
        }
        if (cmFound) { completeStep(a, parseNum(cm.group(1))); return true; }
        if (t.contains("这一步完成") || t.contains("完成这一步") || t.contains("这步做完了")) {
            completeStep(a, 0); return true; // 0 = 第一个未完成步
        }
        // 计划：取消
        if (t.contains("取消计划") || t.contains("清空计划") || t.contains("删除计划")) {
            cancelPlan(a); return true;
        }
        // 计划：查看进度（须在新建计划之前，"我的计划"含"计划"）
        if (t.contains("查看进度") || t.contains("计划进度") || t.contains("任务进度")
                || t.contains("我的计划") || t.contains("当前计划") || t.contains("计划到哪")
                || t.equals("下一步") || t.contains("下一步是什么") || t.contains("下一步做什么")) {
            showProgress(a, true); return true;
        }
        // 计划：新建（行程/路线归行程规划，不抢）
        if (!t.contains("行程") && !t.contains("路线") && !t.contains("出行")) {
            String goal = extractGoal(t);
            if (goal != null) {
                if (goal.isEmpty()) planDialog(a);
                else makePlan(a, goal);
                return true;
            }
        }
        return false;
    }

    public static void menu(MainActivity a) {
        MainActivity.VItem[] items = {
            new MainActivity.VItem("PLAN","规划目标（拆步骤清单）","把目标拆成可执行步骤",null),
            new MainActivity.VItem("PLAN","查看计划进度","查看各计划完成度",null),
            new MainActivity.VItem("FILES","我的文件","浏览下载目录与文件",null),
            new MainActivity.VItem("WEB","网页搜索","App 内打开搜索结果",null),
            new MainActivity.VItem("WEB","新闻简报","今日要闻简报",null),
        };
        a.showVizorMenu("INTELLIGENCE","智能增强",items, w -> {
            switch (w) {
                case 0: planDialog(a); break;
                case 1: showProgress(a, true); break;
                case 2: files(a); break;
                case 3: searchDialog(a); break;
                case 4: news(a); break;
            }
        });
    }

    // ================= 通用小工具 =================
    static void say(MainActivity a, String full, String spoken) {
        a.append("景兆", full);
        a.saveHist("assistant", full);
        a.speak(spoken);
    }
    static String cleanQuery(String q) {
        return q.replaceAll("[。！？!?，,]+$", "").trim();
    }
    static int parseNum(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) {}
        String cn = "一二三四五六七八九";
        if (s.equals("十")) return 10;
        int shi = s.indexOf('十');
        if (shi >= 0) {
            int tens = shi == 0 ? 1 : cn.indexOf(s.charAt(shi - 1)) + 1;
            int ones = shi + 1 < s.length() ? cn.indexOf(s.charAt(shi + 1)) + 1 : 0;
            if (tens <= 0 || ones < 0 || shi > 1 || s.length() - shi > 2) return -1;
            return tens * 10 + ones;
        }
        int i = cn.indexOf(s);
        return i >= 0 && s.length() == 1 ? i + 1 : -1;
    }
    // 响应缓存：新闻RSS 10分钟、搜索页 3分钟内重复问直接用缓存，不重复烧流量/电。
    // 只缓存成功响应，最多8条（低端机内存友好）；过期即删。时效在播报文案里
    // 仍按取数时刻标注——缓存命中时新闻标题自带发布时间，不冒充实时。
    private static final java.util.LinkedHashMap<String, Object[]> HTTP_CACHE =
            new java.util.LinkedHashMap<>();
    private static String cacheGet(String url) {
        synchronized (HTTP_CACHE) {
            Object[] e = HTTP_CACHE.get(url);
            if (e == null) return null;
            if (System.currentTimeMillis() > (Long) e[0]) { HTTP_CACHE.remove(url); return null; }
            return (String) e[1];
        }
    }
    private static void cachePut(String url, String body) {
        long ttl = (url.contains("rss") || url.endsWith(".xml")) ? 600_000L : 180_000L;
        synchronized (HTTP_CACHE) {
            HTTP_CACHE.put(url, new Object[]{System.currentTimeMillis() + ttl, body});
            while (HTTP_CACHE.size() > 8)
                HTTP_CACHE.remove(HTTP_CACHE.keySet().iterator().next());
        }
    }

    static String httpGet(String url) throws Exception {
        String hit = cacheGet(url);
        if (hit != null) return hit;
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(12000); c.setReadTimeout(15000);
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 Chrome/120 Safari/537.36");
        c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        // gzip：RSS/搜索HTML 压缩后通常只剩 1/5~1/10 流量，移动数据下差别明显。
        // 显式声明后系统不再自动解压，必须自己按 Content-Encoding 解。
        c.setRequestProperty("Accept-Encoding", "gzip");
        try {
            int code = c.getResponseCode();
            if (code >= 400) throw new Exception("HTTP " + code);
            InputStream in = c.getInputStream();
            String enc = c.getContentEncoding();
            if (enc != null && enc.toLowerCase(Locale.ROOT).contains("gzip"))
                in = new java.util.zip.GZIPInputStream(in);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[8192]; int n;
            // 上限1MB：只取前几条结果/新闻，整页下完是浪费流量和解析电量
            while ((n = in.read(buf)) > 0) { o.write(buf, 0, n); if (o.size() > 1_000_000) break; }
            in.close();
            String body = new String(o.toByteArray(), "UTF-8");
            cachePut(url, body);
            return body;
        } finally { c.disconnect(); }
    }
    static String stripHtml(String s) {
        if (s == null) return "";
        s = s.replaceAll("(?s)<[^>]+>", "");
        s = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
             .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
             .replace("&nbsp;", " ");
        Matcher m = Pattern.compile("&#(\\d+);").matcher(s);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            int cp;
            try { cp = Integer.parseInt(m.group(1)); } catch (Exception e) { cp = -1; }
            m.appendReplacement(sb, Matcher.quoteReplacement(cp > 0 && cp < 0x110000
                    ? new String(Character.toChars(cp)) : ""));
        }
        m.appendTail(sb);
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    // ================= 1. 多轮任务规划 =================
    static String extractGoal(String t) {
        String[] pats = {
            "(?:帮我规划一下|帮我规划|规划一下|我想规划|请规划)[:：]?\\s*(.*)",
            "(?:帮我计划一下|帮我计划|计划一下)[:：]?\\s*(.*)",
            "(?:制定|做个|做一个|定个)(.+?)(?:的)?(?:计划|规划)(?:吧)?[。！？!?]*$",
            "^规划[:：]\\s*(.+)",
            "^计划[:：]\\s*(.+)"
        };
        for (String p : pats) {
            Matcher m = Pattern.compile(p).matcher(t);
            if (m.find()) {
                String g = m.group(1) == null ? "" : m.group(1).replaceAll("[。！？!?，,吧]+$", "").trim();
                g = g.replaceAll("^(一下|下)", "").trim();
                return g;
            }
        }
        if (t.equals("规划") || t.equals("做计划") || t.equals("制定计划")
                || t.equals("做个计划") || t.equals("做一个计划") || t.equals("定个计划")
                || t.equals("计划")) return "";
        return null;
    }

    static void planDialog(MainActivity a) {
        android.widget.EditText e = a.hudEdit("目标，如：周末学习 / 一周健身 / 复习数学");
        a.hudShow(a.hud("规划目标").setView(a.hudWrap(e))
                .setPositiveButton("拆步骤", (d, w) -> {
                    String g = e.getText().toString().trim();
                    if (!g.isEmpty()) { a.append("先生", "帮我规划" + g); makePlan(a, g); }
                })
                .setNegativeButton("取消", null));
    }

    static boolean hasApi(MainActivity a) {
        // 省电模式下规划也走本地模板：不发API请求，省流量也省射频唤醒的电
        return !a.sp.getString("key", "").isEmpty() && !a.sp.getBoolean("localMode", false)
                && !a.sp.getBoolean("powerSave", false);
    }

    static void makePlan(MainActivity a, String goal) {
        if (hasApi(a)) {
            a.append("景兆", "好的，先生。我来把「" + goal + "」拆成步骤清单，稍等。");
            a.speak("好的，先生，正在为您拆解计划。");
            new Thread(() -> {
                String r = a.callApi("先生的目标是：「" + goal + "」。请把它拆成5到8个具体可执行的步骤，"
                        + "只输出编号清单，每行一步，格式：1. 步骤内容。不要标题，不要解释，不要总结。");
                ArrayList<String> steps = parseSteps(r);
                boolean apiOk = steps.size() >= 3 && !r.contains("API 暂时没接通");
                a.h.post(() -> {
                    if (apiOk) saveAndShow(a, goal, steps, "API 生成");
                    else saveAndShow(a, goal, localSteps(goal),
                            "本地模板拆解（API 未接通或返回不可用，已如实降级）");
                });
            }).start();
        } else {
            saveAndShow(a, goal, localSteps(goal), a.sp.getBoolean("powerSave", false)
                    ? "本地模板拆解（省电模式，未发API请求）"
                    : "本地模板拆解（未配置 API key 或本地模式）");
        }
    }

    static ArrayList<String> parseSteps(String r) {
        ArrayList<String> out = new ArrayList<>();
        if (r == null) return out;
        for (String line : r.split("\n")) {
            String s = line.trim()
                    .replaceAll("^[0-9一二三四五六七八九十]+\\s*[.、．)）:：]\\s*", "")
                    .replaceAll("^[-*•·]\\s*", "").replace("**", "").trim();
            if (s.endsWith("：") || s.endsWith(":") || s.contains("以下是") || s.startsWith("好的")
                    || s.startsWith("当然")) continue; // 引言行不是步骤
            if (s.length() >= 2 && s.length() <= 80 && !s.contains("API 暂时没接通")) out.add(s);
            if (out.size() >= 10) break;
        }
        return out;
    }

    static ArrayList<String> localSteps(String goal) {
        ArrayList<String> s = new ArrayList<>();
        String g = goal;
        if (g.matches(".*(学习|复习|考试|背书|作业|数学|英语|语文|物理|化学).*")) {
            s.add("列出「" + g + "」要覆盖的科目和章节，按重要程度排序");
            s.add("准备资料：课本、笔记、错题本，手机调静音");
            s.add("第一轮：过一遍重点概念，每章做小结");
            s.add("第二轮：做练习题，错题标记并回看对应知识点");
            s.add("限时模拟一小套题，检验掌握程度");
            s.add("整理错题和薄弱点，写下下次优先复习清单");
            s.add("复盘：记录今天完成量，定好下一次学习时间");
        } else if (g.matches(".*(健身|运动|跑步|锻炼|减肥|增肌).*")) {
            s.add("定目标和频次：每周几次、每次多久，写进日程");
            s.add("热身5分钟，活动关节，避免受伤");
            s.add("主训练：按计划完成组数，动作质量优先于重量/速度");
            s.add("有氧收尾10到20分钟，心率保持能说话的强度");
            s.add("拉伸放松5分钟，补充水分和蛋白质");
            s.add("记录今天数据（时长/组数/感受），对比上次");
            s.add("保证睡眠，肌肉在休息时生长");
        } else if (g.matches(".*(旅行|旅游|出游|度假).*")) {
            s.add("定目的地、日期和预算上限");
            s.add("查交通：车票/机票时间，提前订好");
            s.add("订住宿：看位置和评价，确认退改规则");
            s.add("列想去的景点，按区域分组排顺序");
            s.add("打包清单：证件、充电器、衣物、常用药");
            s.add("出发前一天确认天气和行程，设好闹钟");
        } else if (g.matches(".*(编程|代码|开发|做App|做app|项目).*")) {
            s.add("写清「" + g + "」的最小可用版本包含什么功能");
            s.add("拆模块：界面、逻辑、数据，各列待办");
            s.add("先跑通主流程，再补细节和异常处理");
            s.add("自测：正常路径和出错路径各走一遍");
            s.add("修掉自测发现的问题，记录已知限制");
            s.add("打包发布，写一句使用说明");
        } else if (g.matches(".*(读书|阅读|看书).*")) {
            s.add("选定书目和每天页数，固定阅读时段");
            s.add("先看目录和序言，知道全书结构");
            s.add("逐章读，划重点，章末写一句话总结");
            s.add("读完后整理笔记：三个收获、一个疑问");
            s.add("把收获用一句话讲给别人听，检验理解");
        } else if (g.matches(".*(工作|汇报|报告|方案).*")) {
            s.add("明确「" + g + "」的交付物和截止时间");
            s.add("收集材料和数据，列大纲");
            s.add("先写初稿：结论先行，再补论据");
            s.add("自查：数据对不对、逻辑顺不顺、有无遗漏");
            s.add("润色排版，预演一遍讲解");
            s.add("提前提交，留出修改余量");
        } else {
            s.add("把「" + g + "」写成一句话目标，定好完成标准和期限");
            s.add("列出需要的资源：时间、工具、要请教的人");
            s.add("拆出第一步能立刻动手的小事，先做15分钟");
            s.add("按顺序推进主体部分，每完成一块打个勾");
            s.add("中途检查：方向对不对，要不要调整");
            s.add("收尾验收：对照完成标准逐项核对");
            s.add("复盘记录：做成了什么，下次改进什么");
        }
        return s;
    }

    static JSONArray loadPlans(MainActivity a) {
        try { return new JSONArray(a.sp.getString("lane5Tasks", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }
    static void storePlans(MainActivity a, JSONArray plans) {
        a.sp.edit().putString("lane5Tasks", plans.toString()).apply();
    }
    static JSONObject activePlan(MainActivity a) {
        JSONArray p = loadPlans(a);
        if (p.length() == 0) return null;
        return p.optJSONObject(p.length() - 1);
    }

    static void saveAndShow(MainActivity a, String goal, ArrayList<String> steps, String source) {
        try {
            JSONArray plans = loadPlans(a);
            JSONObject plan = new JSONObject();
            plan.put("goal", goal);
            plan.put("created", System.currentTimeMillis());
            plan.put("source", source);
            JSONArray arr = new JSONArray();
            for (String st : steps) arr.put(new JSONObject().put("t", st).put("done", false));
            plan.put("steps", arr);
            plans.put(plan);
            while (plans.length() > 20) plans.remove(0);
            storePlans(a, plans);
            // 兼容旧 tasks 纯文本日志
            String log = a.sp.getString("tasks", "");
            if (log.length() > 4000) log = log.substring(log.length() - 4000);
            a.sp.edit().putString("tasks", log + "\n"
                    + new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date())
                    + " 规划「" + goal + "」共" + steps.size() + "步（" + source + "）").apply();
        } catch (Exception e) {
            a.reply("先生，计划保存失败：" + e.getMessage());
            return;
        }
        StringBuilder sb = new StringBuilder("计划清单，先生（" + source + "）：\n目标：" + goal + "\n");
        for (int i = 0; i < steps.size(); i++) sb.append("☐ ").append(i + 1).append(". ").append(steps.get(i)).append("\n");
        sb.append("做完一步就说「完成第1步」，或点清单里的步骤打勾；说「查看进度」看完成情况。");
        say(a, sb.toString(), "先生，计划拆好了，一共" + steps.size() + "步。第一步是："
                + (steps.isEmpty() ? "（空）" : steps.get(0))
                + "。做完说完成第几步，我给您打勾。");
        showPlanDialog(a);
    }

    static void showPlanDialog(MainActivity a) {
        JSONObject plan = activePlan(a);
        if (plan == null) { a.reply("先生，还没有计划。说「帮我规划周末学习」我就给您拆清单。"); return; }
        JSONArray steps = plan.optJSONArray("steps");
        if (steps == null || steps.length() == 0) { a.reply("先生，这份计划是空的，重新规划一个吧。"); return; }
        String[] items = new String[steps.length()];
        int done = 0;
        for (int i = 0; i < steps.length(); i++) {
            JSONObject st = steps.optJSONObject(i);
            boolean d = st != null && st.optBoolean("done", false);
            if (d) done++;
            items[i] = (d ? "☑ " : "☐ ") + (i + 1) + ". " + (st == null ? "" : st.optString("t", ""));
        }
        a.hudShow(a.hud("计划：" + plan.optString("goal", "") + "（" + done + "/" + steps.length() + "）")
                .setAdapter(a.hudAdapter(items), (d, w) -> toggleStep(a, w))
                .setPositiveButton("关闭", null));
    }

    static void toggleStep(MainActivity a, int idx) {
        JSONArray plans = loadPlans(a);
        if (plans.length() == 0) return;
        JSONObject plan = plans.optJSONObject(plans.length() - 1);
        JSONArray steps = plan == null ? null : plan.optJSONArray("steps");
        if (steps == null || idx < 0 || idx >= steps.length()) return;
        JSONObject st = steps.optJSONObject(idx);
        if (st == null) { a.reply("先生，这一步数据坏了，重新规划一个吧。"); return; }
        boolean now = !st.optBoolean("done", false);
        try { st.put("done", now); } catch (Exception e) {}
        storePlans(a, plans);
        a.append("景兆", (now ? "☑" : "☐") + " 第" + (idx + 1) + "步" + (now ? "完成" : "已取消打勾")
                + "：" + st.optString("t", "") + "。" + progressLine(plan));
        showPlanDialog(a);
    }

    static String progressLine(JSONObject plan) {
        JSONArray steps = plan.optJSONArray("steps");
        int total = steps == null ? 0 : steps.length(), done = 0, next = -1;
        for (int i = 0; i < total; i++) {
            JSONObject st = steps.optJSONObject(i);
            if (st != null && st.optBoolean("done", false)) done++;
            else if (next < 0) next = i;
        }
        String bar = "";
        for (int i = 0; i < total; i++) bar += i < done ? "█" : "░";
        String s = "进度 " + done + "/" + total + " " + bar;
        if (total > 0 && done == total) s += "，全部完成，先生，漂亮。";
        else if (next >= 0) {
            JSONObject nx = steps.optJSONObject(next);
            s += "，下一步第" + (next + 1) + "步：" + (nx == null ? "" : nx.optString("t", ""));
        }
        return s;
    }

    static void completeStep(MainActivity a, int n) {
        JSONArray plans = loadPlans(a);
        if (plans.length() == 0) { a.reply("先生，还没有计划。先说「帮我规划」加目标，我给您拆清单。"); return; }
        JSONObject plan = plans.optJSONObject(plans.length() - 1);
        JSONArray steps = plan == null ? null : plan.optJSONArray("steps");
        if (steps == null || steps.length() == 0) { a.reply("先生，这份计划是空的。"); return; }
        int idx = n - 1;
        if (n == 0) { // 第一个未完成步
            idx = -1;
            for (int i = 0; i < steps.length(); i++) {
                JSONObject si = steps.optJSONObject(i);
                if (si == null || !si.optBoolean("done", false)) { idx = i; break; }
            }
            if (idx < 0) { a.reply("先生，计划已经全部完成了。"); return; }
        }
        if (idx < 0 || idx >= steps.length()) {
            a.reply("先生，这份计划一共" + steps.length() + "步，没有第" + n + "步。");
            return;
        }
        JSONObject st = steps.optJSONObject(idx);
        if (st == null) { a.reply("先生，这一步数据坏了，重新规划一个吧。"); return; }
        if (st.optBoolean("done", false)) {
            a.reply("先生，第" + (idx + 1) + "步之前已经打过勾了。" + progressLine(plan));
            return;
        }
        try { st.put("done", true); } catch (Exception e) {}
        storePlans(a, plans);
        a.reply("打勾了，先生。第" + (idx + 1) + "步完成：" + st.optString("t", "") + "。" + progressLine(plan));
    }

    static void showProgress(MainActivity a, boolean dialog) {
        JSONObject plan = activePlan(a);
        if (plan == null) { a.reply("先生，还没有计划。说「帮我规划周末学习」我就给您拆清单。"); return; }
        JSONArray steps = plan.optJSONArray("steps");
        StringBuilder sb = new StringBuilder("当前计划，先生：").append(plan.optString("goal", ""))
                .append("（").append(plan.optString("source", "")).append("）\n");
        if (steps != null) for (int i = 0; i < steps.length(); i++) {
            JSONObject st = steps.optJSONObject(i);
            sb.append(st != null && st.optBoolean("done", false) ? "☑ " : "☐ ")
              .append(i + 1).append(". ").append(st == null ? "" : st.optString("t", "")).append("\n");
        }
        sb.append(progressLine(plan));
        say(a, sb.toString(), "先生，" + progressLine(plan) + "。");
        if (dialog) showPlanDialog(a);
    }

    static void cancelPlan(MainActivity a) {
        JSONArray plans = loadPlans(a);
        if (plans.length() == 0) { a.reply("先生，本来就没有计划。"); return; }
        JSONObject plan = plans.optJSONObject(plans.length() - 1);
        String goal = plan == null ? "" : plan.optString("goal", "");
        plans.remove(plans.length() - 1);
        storePlans(a, plans);
        a.reply("取消了，先生。计划「" + goal + "」已删除。"
                + (plans.length() > 0 ? "还剩" + plans.length() + "份旧计划，当前回到上一份。" : ""));
    }

    // ================= 2. 文件管理 =================
    static class Entry { File f; String tag; boolean appOwned; }
    static ArrayList<Entry> collectFiles(MainActivity a, StringBuilder note) {
        ArrayList<Entry> out = new ArrayList<>();
        addDir(out, a.getExternalFilesDir(null), "App文件", true);
        addDir(out, a.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "App下载", true);
        addDir(out, a.getFilesDir(), "App内部", true);
        addDir(out, a.getCacheDir(), "App缓存", true);
        File pub = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        int before = out.size();
        addDir(out, pub, "系统下载", false);
        if (out.size() == before)
            note.append("系统下载目录未读到文件（安卓分区存储限制，App 无权直接列公共下载目录；"
                    + "App 自己的文件都在上面，可分享/删除）。\n");
        Collections.sort(out, (x, y) -> Long.compare(y.f.lastModified(), x.f.lastModified()));
        if (out.size() > 60) out = new ArrayList<>(out.subList(0, 60));
        return out;
    }
    static void addDir(ArrayList<Entry> out, File dir, String tag, boolean appOwned) {
        if (dir == null) return;
        File[] fs = null;
        try { fs = dir.listFiles(); } catch (Exception e) {}
        if (fs == null) return;
        for (File f : fs) {
            if (f.isDirectory()) continue;
            for (Entry e : out) if (e.f.getAbsolutePath().equals(f.getAbsolutePath())) { f = null; break; }
            if (f == null) continue;
            Entry e = new Entry(); e.f = f; e.tag = tag; e.appOwned = appOwned;
            out.add(e);
        }
    }
    static String fmtSize(long n) {
        if (n < 1024) return n + " B";
        if (n < 1024 * 1024) return String.format(Locale.CHINA, "%.1f KB", n / 1024.0);
        if (n < 1024L * 1024 * 1024) return String.format(Locale.CHINA, "%.1f MB", n / 1048576.0);
        return String.format(Locale.CHINA, "%.2f GB", n / 1073741824.0);
    }

    static void files(MainActivity a) {
        StringBuilder note = new StringBuilder();
        ArrayList<Entry> list = collectFiles(a, note);
        if (list.isEmpty()) {
            a.reply("先生，App 文件目录和下载目录都是空的。生成文档后文件会出现在这里，说「我的文件」就能看。\n" + note);
            return;
        }
        String[] items = new String[list.size()];
        long total = 0;
        SimpleDateFormat df = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);
        for (int i = 0; i < list.size(); i++) {
            Entry e = list.get(i); total += e.f.length();
            items[i] = "[" + e.tag + "] " + e.f.getName() + "\n"
                    + fmtSize(e.f.length()) + " · " + df.format(new Date(e.f.lastModified()));
        }
        a.append("景兆", "先生，共" + list.size() + "个文件，合计" + fmtSize(total)
                + "。点文件可预览、分享或删除（删除仅限 App 内文件）。\n" + note);
        a.speak("先生，共" + list.size() + "个文件，合计" + fmtSize(total) + "。点文件可以预览、分享或删除。");
        a.hudShow(a.hud("我的文件（" + list.size() + "）")
                .setAdapter(a.hudAdapter(items), (d, w) -> fileActions(a, list.get(w)))
                .setPositiveButton("关闭", null), 0.94f, 0.85f);
    }

    static void fileActions(MainActivity a, Entry e) {
        String[] ops = e.appOwned
                ? new String[]{"预览（文本）", "分享文件", "复制路径", "删除文件"}
                : new String[]{"预览（文本）", "分享文件", "复制路径"};
        a.hudShow(a.hud(e.f.getName())
                .setMessage("[" + e.tag + "] " + fmtSize(e.f.length()) + "\n" + e.f.getAbsolutePath()
                        + (e.appOwned ? "" : "\n系统下载目录的文件我无权删除，请在文件管理器里删。"))
                .setAdapter(a.hudAdapter(ops), (d, w) -> {
                    if (w == 0) preview(a, e.f);
                    else if (w == 1) shareFile(a, e.f);
                    else if (w == 2) {
                        ClipboardManager cm = (ClipboardManager) a.getSystemService(MainActivity.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("path", e.f.getAbsolutePath()));
                        Toast.makeText(a, "路径已复制，先生", Toast.LENGTH_SHORT).show();
                    } else confirmDelete(a, e);
                })
                .setNegativeButton("返回", (d, w) -> files(a)));
    }

    static void preview(MainActivity a, File f) {
        if (f.length() > 512 * 1024) {
            a.reply("先生，" + f.getName() + " 有" + fmtSize(f.length()) + "，太大不预览。点分享用其他应用打开吧。");
            return;
        }
        new Thread(() -> {
            String text;
            try {
                InputStream in = new FileInputStream(f);
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] buf = new byte[8192]; int n;
                while ((n = in.read(buf)) > 0 && o.size() < 16384) o.write(buf, 0, n);
                in.close();
                text = new String(o.toByteArray(), "UTF-8");
                if (text.indexOf('\0') >= 0) text = "（这不是文本文件，预览不了。点分享用其他应用打开。）";
                else if (f.length() > o.size()) text += "\n\n（只预览了前 " + fmtSize(o.size())
                        + "，全文 " + fmtSize(f.length()) + "，点分享用其他应用看全文。）";
            } catch (Exception ex) { text = "读取失败：" + ex.getMessage(); }
            final String ft = text;
            a.h.post(() -> a.hudShow(a.hud(f.getName()).setView(a.hudBody(ft))
                    .setPositiveButton("知道了", null), 0.94f, 0.85f));
        }).start();
    }

    static String mimeOf(File f) {
        String name = f.getName();
        int i = name.lastIndexOf('.');
        if (i > 0) {
            String m = MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                    name.substring(i + 1).toLowerCase(Locale.ROOT));
            if (m != null) return m;
        }
        return "application/octet-stream";
    }

    /** 分享：优先拷入系统下载区(MediaStore)拿到可授权 Uri；失败则文本分享/复制路径，如实说明。 */
    static void shareFile(MainActivity a, File f) {
        new Thread(() -> {
            Uri uri = null; String err = null;
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    ContentValues cv = new ContentValues();
                    cv.put(MediaStore.Downloads.DISPLAY_NAME, f.getName());
                    cv.put(MediaStore.Downloads.MIME_TYPE, mimeOf(f));
                    cv.put(MediaStore.Downloads.IS_PENDING, 1);
                    uri = a.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                    if (uri != null) {
                        OutputStream out = a.getContentResolver().openOutputStream(uri);
                        if (out == null) throw new Exception("系统下载区写入流打不开");
                        InputStream in = new FileInputStream(f);
                        byte[] buf = new byte[8192]; int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        in.close(); out.close();
                        ContentValues done = new ContentValues();
                        done.put(MediaStore.Downloads.IS_PENDING, 0);
                        a.getContentResolver().update(uri, done, null, null);
                    }
                } catch (Exception ex) {
                    err = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                    uri = null;
                }
            }
            final Uri fu = uri; final String fe = err;
            a.h.post(() -> {
                if (fu != null) {
                    Intent i = new Intent(Intent.ACTION_SEND);
                    i.setType(mimeOf(f));
                    i.putExtra(Intent.EXTRA_STREAM, fu);
                    i.putExtra(Intent.EXTRA_SUBJECT, f.getName());
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    try {
                        a.startActivity(Intent.createChooser(i, "分享 " + f.getName()));
                        a.append("景兆", "分享面板打开了，先生：" + f.getName()
                                + "（已在系统下载区生成一份副本用于分享）。");
                        return;
                    } catch (Exception ex) { /* 落到文本兜底 */ }
                }
                // 兜底：小文本文件直接分享内容；否则复制路径并如实说明
                if (f.length() <= 64 * 1024) {
                    try {
                        InputStream in = new FileInputStream(f);
                        ByteArrayOutputStream o = new ByteArrayOutputStream();
                        byte[] buf = new byte[8192]; int n;
                        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                        in.close();
                        String text = new String(o.toByteArray(), "UTF-8");
                        if (text.indexOf('\0') < 0) {
                            Intent i = new Intent(Intent.ACTION_SEND);
                            i.setType("text/plain");
                            i.putExtra(Intent.EXTRA_SUBJECT, f.getName());
                            i.putExtra(Intent.EXTRA_TEXT, text);
                            a.startActivity(Intent.createChooser(i, "分享 " + f.getName()));
                            a.append("景兆", "先生，文件本体分享没走通" + (fe == null ? "" : "（" + fe + "）")
                                    + "，我把文本内容打开分享了：" + f.getName());
                            return;
                        }
                    } catch (Exception ex) {}
                }
                ClipboardManager cm = (ClipboardManager) a.getSystemService(MainActivity.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("path", f.getAbsolutePath()));
                a.reply("先生，这个文件没能直接分享" + (fe == null ? "" : "（" + fe + "）")
                        + "。路径已复制：" + f.getAbsolutePath() + "，可在文件管理器里找到它再分享。");
            });
        }).start();
    }

    static Entry findByName(MainActivity a, String name) {
        return findByName(a, name, null);
    }
    /** 精确同名优先；多个部分匹配时把候选放进 ambiguous，不擅自挑一个分享/删除。 */
    static Entry findByName(MainActivity a, String name, ArrayList<Entry> ambiguous) {
        StringBuilder note = new StringBuilder();
        ArrayList<Entry> partial = new ArrayList<>();
        for (Entry e : collectFiles(a, note)) {
            if (e.f.getName().equals(name)) return e;
            if (!name.isEmpty() && e.f.getName().contains(name)) partial.add(e);
        }
        if (partial.size() == 1) return partial.get(0);
        if (partial.size() > 1 && ambiguous != null) ambiguous.addAll(partial);
        return null;
    }
    static String ambiguousText(String name, ArrayList<Entry> cand) {
        StringBuilder sb = new StringBuilder("先生，叫「" + name + "」的文件有 " + cand.size()
                + " 个，我先不擅自挑：\n");
        for (int i = 0; i < Math.min(6, cand.size()); i++)
            sb.append("· ").append(cand.get(i).f.getName()).append("\n");
        return sb.append("说全文件名，或说「我的文件」点选。").toString();
    }
    static void deleteByName(MainActivity a, String name) {
        ArrayList<Entry> amb = new ArrayList<>();
        Entry e = findByName(a, name, amb);
        if (e == null && !amb.isEmpty()) { a.reply(ambiguousText(name, amb)); return; }
        if (e == null) { a.reply("先生，没找到叫「" + name + "」的文件。说「我的文件」看列表。"); return; }
        if (!e.appOwned) { a.reply("先生，" + e.f.getName() + " 在系统下载目录，我无权删除，请在文件管理器里删。"); return; }
        confirmDelete(a, e);
    }
    static void shareByName(MainActivity a, String name) {
        ArrayList<Entry> amb = new ArrayList<>();
        Entry e = findByName(a, name, amb);
        if (e == null && !amb.isEmpty()) { a.reply(ambiguousText(name, amb)); return; }
        if (e == null) { a.reply("先生，没找到叫「" + name + "」的文件。说「我的文件」看列表。"); return; }
        shareFile(a, e.f);
    }
    static void confirmDelete(MainActivity a, Entry e) {
        a.hudShow(a.hud("删除文件")
                .setMessage("确定删除 " + e.f.getName() + "（" + fmtSize(e.f.length()) + "）吗，先生？删了找不回来。")
                .setPositiveButton("删除", (d, w) -> {
                    boolean ok = false;
                    try { ok = e.f.delete(); } catch (Exception ex) {}
                    a.reply(ok ? "删掉了，先生：" + e.f.getName()
                               : "先生，没删掉：" + e.f.getName() + "，可能正被占用。");
                })
                .setNegativeButton("取消", null));
    }

    // ================= 3. 网页搜索播报 =================
    static void searchDialog(MainActivity a) {
        android.widget.EditText e = a.hudEdit("搜什么，如：南昌明天天气");
        a.hudShow(a.hud("网页搜索").setView(a.hudWrap(e))
                .setPositiveButton("搜索", (d, w) -> {
                    String q = e.getText().toString().trim();
                    if (!q.isEmpty()) { a.append("先生", "搜一下" + q); search(a, q); }
                })
                .setNeutralButton("App内搜", (d, w) -> {
                    String q = e.getText().toString().trim();
                    if (!q.isEmpty()) openBrowserSearch(a, q);
                })
                .setNegativeButton("取消", null));
    }

    static void openBrowserSearch(MainActivity a, String q) {
        try {
            String url = "https://duckduckgo.com/?q=" + URLEncoder.encode(q, "UTF-8");
            Cards.showWeb(a, "搜索：" + q, url);
            a.append("景兆", "先生，已在景兆内打开搜索页：" + q);
            a.speak("先生，已在景兆内打开搜索页。");
        } catch (Exception e) {
            a.reply("先生，搜索页没打开：" + e.getMessage());
        }
    }

    private static volatile boolean searchBusy = false, newsBusy = false;

    static void search(MainActivity a, String q) {
        if (searchBusy) { a.append("景兆", "先生，上一搜还在进行，稍等一下，结果马上到。"); return; }
        searchBusy = true;
        a.append("景兆", "正在搜「" + q + "」，先生，稍等。");
        new Thread(() -> {
            try {
                String url = "https://html.duckduckgo.com/html/?q=" + URLEncoder.encode(q, "UTF-8");
                String html = httpGet(url);
                ArrayList<String[]> results = parseDdg(html);
                if (results.isEmpty()) throw new Exception("搜索接口没返回结果（可能被限流或需验证码）");
                StringBuilder sb = new StringBuilder("搜到了，先生，「" + q + "」前"
                        + Math.min(5, results.size()) + "条（DuckDuckGo）：\n");
                StringBuilder spoken = new StringBuilder("先生，搜到了。");
                for (int i = 0; i < Math.min(5, results.size()); i++) {
                    String[] r = results.get(i);
                    sb.append(i + 1).append(". ").append(r[0]).append("\n");
                    if (!r[1].isEmpty()) sb.append("   ").append(r[1]).append("\n");
                    if (!r[2].isEmpty()) sb.append("   ").append(r[2]).append("\n");
                    if (i < 3) {
                        spoken.append("第").append(i + 1).append("条，").append(r[0]).append("。");
                        if (!r[1].isEmpty())
                            spoken.append(r[1].length() > 90 ? r[1].substring(0, 90) : r[1]).append("。");
                    }
                }
                a.h.post(() -> {
                    searchBusy = false;
                    say(a, sb.toString().trim(), spoken.toString());
                    showSearchDialog(a, q, results);
                });
            } catch (Exception e) {
                a.h.post(() -> {
                    searchBusy = false;
                    say(a, "先生，网页搜索没成功：" + e.getMessage()
                            + "。我不编结果。您可以点下面用浏览器打开搜索页自己看。",
                            "先生，网页搜索没成功，我不编结果。可以改用浏览器打开搜索页。");
                    a.hudShow(a.hud("搜索失败")
                            .setMessage("「" + q + "」没搜成：" + e.getMessage() + "\n改用浏览器打开搜索页？")
                            .setPositiveButton("浏览器打开", (d, w) -> openBrowserSearch(a, q))
                            .setNegativeButton("算了", null));
                });
            }
        }).start();
    }

    static ArrayList<String[]> parseDdg(String html) {
        // 摘要按位置配对：取本条标题之后、下一条标题之前的 result__snippet，
        // 某条没摘要时不会把下一条的摘要错安到它头上
        ArrayList<String[]> out = new ArrayList<>();
        Matcher m = Pattern.compile("(?s)result__a\" href=\"([^\"]+)\"[^>]*>(.*?)</a>").matcher(html);
        ArrayList<int[]> spans = new ArrayList<>();
        ArrayList<String[]> raw = new ArrayList<>();
        while (m.find() && raw.size() < 8) {
            String title = stripHtml(m.group(2));
            if (title.isEmpty()) continue;
            String href = m.group(1).replace("&amp;", "&");
            String real = href;
            try {
                Matcher um = Pattern.compile("[?&]uddg=([^&]+)").matcher(href);
                if (um.find()) real = URLDecoder.decode(um.group(1), "UTF-8");
                else if (href.startsWith("//")) real = "https:" + href;
            } catch (Exception e) {}
            raw.add(new String[]{title, "", real});
            spans.add(new int[]{m.end(), html.length()});
            if (spans.size() > 1) spans.get(spans.size() - 2)[1] = m.start();
        }
        Pattern snp = Pattern.compile("(?s)result__snippet\"[^>]*>(.*?)</a>");
        for (int i = 0; i < raw.size(); i++) {
            Matcher sn = snp.matcher(html.substring(spans.get(i)[0], spans.get(i)[1]));
            if (sn.find()) raw.get(i)[1] = stripHtml(sn.group(1));
            out.add(raw.get(i));
        }
        return out;
    }

    static void showSearchDialog(MainActivity a, String q, ArrayList<String[]> results) {
        int n = Math.min(5, results.size());
        String[] items = new String[n];
        for (int i = 0; i < n; i++)
            items[i] = (i + 1) + ". " + results.get(i)[0]
                    + (results.get(i)[1].isEmpty() ? "" : "\n" + results.get(i)[1]);
        a.hudShow(a.hud("搜索：" + q)
                .setAdapter(a.hudAdapter(items), (d, w) -> {
                    String url = results.get(w)[2];
                    if (url == null || url.isEmpty()) {
                        Toast.makeText(a, "这条没有链接，先生", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Cards.showWeb(a, results.get(w)[0], url);
                })
                .setPositiveButton("App内搜", (d, w) -> openBrowserSearch(a, q))
                .setNegativeButton("关闭", null), 0.94f, 0.85f);
    }

    // ================= 4. 新闻简报 =================
    // 实测可达（2026-12-25 curl 200）：中新网即时新闻 RSS 为主，BBC 中文 RSS 为备。
    static final String[][] NEWS_SOURCES = {
            {"中新网即时新闻", "https://www.chinanews.com.cn/rss/scroll-news.xml"},
            {"BBC中文", "https://feeds.bbci.co.uk/zhongwen/simp/rss.xml"}
    };

    static void news(MainActivity a) {
        if (newsBusy) { a.append("景兆", "先生，新闻正在取，稍等一下。"); return; }
        newsBusy = true;
        a.append("景兆", "正在取新闻，先生，稍等。");
        new Thread(() -> {
            String lastErr = "";
            for (String[] src : NEWS_SOURCES) {
                try {
                    String xml = httpGet(src[1]);
                    ArrayList<String[]> items = parseRss(xml);
                    if (items.isEmpty()) { lastErr = src[0] + " 返回为空"; continue; }
                    int n = Math.min(8, items.size());
                    StringBuilder sb = new StringBuilder("新闻简报，先生（来源：" + src[0]
                            + "，每条后是发布时间）：\n");
                    StringBuilder spoken = new StringBuilder("先生，新闻简报，来源" + src[0] + "。");
                    for (int i = 0; i < n; i++) {
                        sb.append(i + 1).append(". ").append(items.get(i)[0]);
                        if (!items.get(i)[2].isEmpty()) sb.append("（").append(items.get(i)[2]).append("）");
                        sb.append("\n");
                        if (!items.get(i)[1].isEmpty()) sb.append("   ").append(items.get(i)[1]).append("\n");
                        spoken.append("第").append(i + 1).append("条，").append(items.get(i)[0]).append("。");
                    }
                    final String full = sb.toString().trim(), sp = spoken.toString();
                    final ArrayList<String[]> fi = items;
                    final String srcName = src[0];
                    a.h.post(() -> { newsBusy = false; say(a, full, sp); showNewsDialog(a, srcName, fi); });
                    return;
                } catch (Exception e) {
                    lastErr = src[0] + "：" + e.getMessage();
                }
            }
            final String fe = lastErr;
            a.h.post(() -> {
                newsBusy = false;
                say(a, "先生，新闻没取到：" + fe + "。网络或新闻源的问题，我不编新闻。稍后再说「新闻简报」试试，"
                        + "或点下面在景兆内打开中新网。",
                        "先生，新闻没取到，我不编新闻。稍后再试，或在景兆内打开中新网。");
                a.hudShow(a.hud("新闻取不到")
                        .setMessage(fe + "\n在景兆内打开中新网滚动新闻？")
                        .setPositiveButton("App内打开", (d, w) ->
                            Cards.showWeb(a, "中新网滚动新闻", "https://www.chinanews.com.cn/scroll-news/news1.html"))
                        .setNegativeButton("算了", null));
            });
        }).start();
    }

    static ArrayList<String[]> parseRss(String xml) {
        ArrayList<String[]> out = new ArrayList<>();
        Matcher im = Pattern.compile("(?s)<item>(.*?)</item>").matcher(xml);
        while (im.find() && out.size() < 12) {
            String block = im.group(1);
            String title = tagText(block, "title");
            if (title.isEmpty()) continue;
            boolean dup = false;
            for (String[] r : out) if (r[0].equals(title)) { dup = true; break; }
            if (dup) continue;
            out.add(new String[]{title, tagText(block, "link"), fmtPubDate(tagText(block, "pubDate"))});
        }
        return out;
    }
    static String tagText(String block, String tag) {
        Matcher m = Pattern.compile("(?s)<" + tag + "(?:\\s[^>]*)?>(.*?)</" + tag + ">").matcher(block);
        if (!m.find()) return "";
        String s = m.group(1).trim();
        if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) s = s.substring(9, s.length() - 3);
        return stripHtml(s);
    }
    static String fmtPubDate(String s) {
        if (s == null || s.isEmpty()) return "";
        String[] fmts = {"EEE, dd MMM yyyy HH:mm:ss Z", "yyyy-MM-dd HH:mm:ss",
                "yyyy/MM/dd HH:mm:ss", "yyyy-MM-dd'T'HH:mm:ss"};
        for (String f : fmts) {
            try {
                Date d = new SimpleDateFormat(f, Locale.US).parse(s.trim());
                if (d != null) return new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(d);
            } catch (Exception ignored) {}
        }
        return "";
    }

    static void showNewsDialog(MainActivity a, String srcName, ArrayList<String[]> items) {
        int n = Math.min(8, items.size());
        String[] arr = new String[n];
        for (int i = 0; i < n; i++)
            arr[i] = (i + 1) + ". " + items.get(i)[0]
                    + (items.get(i)[2].isEmpty() ? "" : "\n" + items.get(i)[2]);
        a.hudShow(a.hud("新闻简报 · " + srcName)
                .setAdapter(a.hudAdapter(arr), (d, w) -> {
                    String url = items.get(w)[1];
                    if (url == null || url.isEmpty()) {
                        Toast.makeText(a, "这条没有链接，先生", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    Cards.showWeb(a, items.get(w)[0], url);
                })
                .setPositiveButton("关闭", null), 0.94f, 0.85f);
    }
}
