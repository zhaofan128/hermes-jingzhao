package com.zhaofan.hermes;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Base64;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;

/** 路2 学习助手：翻译 / 词典 / 拍照识字OCR / 数学计算 / 单位换算。
 *  集成：ask() 里 if(Lane2.handle(this,s)) return;  菜单加一项 Lane2.menu(this);
 *  onActivityResult 里 Lane2.onOcrResult(this,req,res,data);（请求码 8202） */
public class Lane2 {
    public static final int REQ_OCR = 8202;
    static Uri pendingUri = null;      // 相机全尺寸照片的目标 Uri
    static Uri lastImageUri = null;    // 最近一次选/拍的图片 Uri
    static boolean fromCamera = false;

    // ---------------- 入口 ----------------
    public static boolean handle(MainActivity a, String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty()) return false;
        // OCR
        if (t.matches("(拍照识字|图片识字|相册识字|图片转文字|识别图片|扫描文字|识字|OCR|ocr)[。！？!?]?")
                || t.matches("(帮我|请)?(拍照识字|图片识字|相册识字|扫描文字)(一下)?[。！？!?]?")) { ocrChoose(a); return true; }
        // 翻译：把X翻译成英文 / X翻译成中文
        Matcher m = Pattern.compile("^(?:把)?(.+?)翻译成(英文|英语|中文|汉语|汉字)$").matcher(t);
        if (m.matches()) { translate(a, m.group(1).trim(), isEn(m.group(2))); return true; }
        m = Pattern.compile("^翻译成(英文|英语|中文|汉语|汉字)[:：\\s]*(.+)$").matcher(t);
        if (m.matches()) { translate(a, m.group(2).trim(), isEn(m.group(1))); return true; }
        m = Pattern.compile("^(?:英译中|中译英|翻译)[:：\\s]+(.+)$").matcher(t);
        if (m.matches()) {
            String q = m.group(1).trim();
            boolean toEn = t.startsWith("中译英") || (!t.startsWith("英译中") && hasChinese(q));
            translate(a, q, toEn); return true;
        }
        if (t.equals("翻译") || t.equals("中译英") || t.equals("英译中")) { inputDialog(a, "翻译", "输入要翻译的文字（自动判断中英方向）", "翻译 "); return true; }
        // 查词
        m = Pattern.compile("^(?:查词|查单词|查一下单词|单词|词典)[:：\\s]+(.+)$").matcher(t);
        if (m.matches()) { dict(a, m.group(1).trim()); return true; }
        m = Pattern.compile("^([A-Za-z][A-Za-z'\\-]{1,30})\\s*(?:是什么意思|什么意思|的释义|怎么读)$").matcher(t);
        if (m.matches()) { dict(a, m.group(1)); return true; }
        if (t.equals("查词") || t.equals("查单词") || t.equals("词典")) { inputDialog(a, "查词典", "输入英文单词，如 serendipity", "查词 "); return true; }
        // 单位换算（先于裸表达式，避免“100华氏度”被误判）
        if (tryUnit(a, t)) return true;
        // 数学计算
        m = Pattern.compile("^(?:算一下|计算一下|计算|算|求值)[:：\\s]*(.+)$").matcher(t);
        if (m.matches() && (hasDigit(m.group(1))
                || m.group(1).matches(".*[一二两三四五六七八九十百].*(加|减|乘|除).*"))) { calc(a, m.group(1)); return true; }
        if (t.matches("\\d{4}-\\d{1,2}-\\d{1,2}")) return false; // 日期不是算式
        String bare = t.replaceAll("(等于多少|等于几|是多少|等于|[=？?]+)$", "").trim();
        if (bare.matches("[0-9\\s\\.\\+\\-\\*/\\(\\)\\^%!√π°×÷]+") && hasDigit(bare)
                && bare.matches(".*[\\+\\-\\*/\\^%!√×÷].*")) { calc(a, bare); return true; }
        if (t.equals("计算") || t.equals("算一下")) { inputDialog(a, "数学计算", "如 (3+5)*2^3、sqrt(2)、sin(30°)、5!", "算一下 "); return true; }
        if (t.equals("换算") || t.equals("单位换算")) { inputDialog(a, "单位换算", "如 5公里等于多少米、100华氏度", "换算 "); return true; }
        return false;
    }

    public static void menu(MainActivity a) {
        String[] items = {"翻译（中英互译）", "查词典（英文释义音标）", "拍照识字（相机）",
                "相册识字（选图片）", "数学计算", "单位换算", "学习助手说明"};
        a.hudShow(a.hud("学习助手").setAdapter(a.hudAdapter(items), (d, w) -> {
            switch (w) {
                case 0: inputDialog(a, "翻译", "输入文字，自动判断方向；也可说「翻译成英文 你好」", "翻译 "); break;
                case 1: inputDialog(a, "查词典", "输入英文单词，如 serendipity", "查词 "); break;
                case 2: ocrCamera(a); break;
                case 3: ocrGallery(a); break;
                case 4: inputDialog(a, "数学计算", "如 (3+5)*2^3、sqrt(2)、sin(30°)、ln(e)、5!", "算一下 "); break;
                case 5: inputDialog(a, "单位换算", "如 5公里等于多少米、100华氏度、2GB等于多少MB", "换算 "); break;
                default: showText(a, "学习助手说明",
                        "先生，可以这样对我说：\n"
                        + "· 翻译 hello / 翻译成英文 你好（免费接口，无需 key）\n"
                        + "· 查词 serendipity（英文释义+音标；中文词走翻译兜底）\n"
                        + "· 拍照识字 / 相册识字（用设置里已配的视觉模型识别文字，需先在设置填 key 且模型支持看图）\n"
                        + "· 算一下 (3+5)*2^3（四则、括号、幂、开方 sqrt、三角 sin/cos/tan 按角度、ln/log、阶乘 !、百分比 %）\n"
                        + "· 换算 5公里等于多少米 / 100华氏度（长度、重量、温度、面积、体积、速度、数据、时间）");
            }
        }));
    }

    static boolean isEn(String w) { return w.startsWith("英"); }
    static boolean hasChinese(String s) { return s.matches(".*[\\u4e00-\\u9fff].*"); }
    static boolean hasDigit(String s) { return s.matches(".*[0-9].*"); }

    static void inputDialog(MainActivity a, String title, String hint, String prefix) {
        EditText e = a.hudEdit(hint);
        a.hudShow(a.hud(title).setView(a.hudWrap(e))
                .setPositiveButton("确定", (d, w) -> {
                    String v = e.getText().toString().trim();
                    if (!v.isEmpty()) handle(a, prefix + v);
                }).setNegativeButton("取消", null));
    }

    static void showText(MainActivity a, String title, String body) {
        a.hudShow(a.hud(title).setView(a.hudBody(body))
                .setPositiveButton("复制", (d, w) -> copy(a, body))
                .setNegativeButton("关闭", null), 0.92f, 0.7f);
    }
    static void copy(MainActivity a, String s) {
        try { ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("景兆", s));
            Toast.makeText(a, "已复制，先生。", Toast.LENGTH_SHORT).show();
        } catch (Exception e) { Toast.makeText(a, "复制失败，先生。", Toast.LENGTH_SHORT).show(); }
    }

    // ---------------- 网络 ----------------
    static String httpGet(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(12000); c.setReadTimeout(20000);
            c.setRequestProperty("User-Agent", "Hermes/1.8");
            int code = c.getResponseCode();
            if (code >= 400) throw new Exception(code == 404 ? "接口说没找到（HTTP 404）"
                    : code == 429 ? "接口太忙被限流了（HTTP 429），过会儿再试"
                    : "接口返回错误（HTTP " + code + "）");
            InputStream in = c.getInputStream();
            return in == null ? "" : new String(readAll(in), "UTF-8");
        } catch (java.net.UnknownHostException e) {
            throw new Exception("网络不通（域名解析不了，多半没网）");
        } catch (java.net.SocketTimeoutException e) {
            throw new Exception("网络太慢，请求超时了");
        } finally { c.disconnect(); }
    }
    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream(); byte[] buf = new byte[8192]; int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n); return o.toByteArray();
    }
    static String brief(String s) { s = s.replaceAll("\\s+", " ").trim(); return s.length() > 160 ? s.substring(0, 160) + "…" : s; }
    static String enc(String s) throws Exception { return URLEncoder.encode(s, "UTF-8"); }

    /** MyMemory 免费无 key 翻译；失败抛异常，绝不编造。 */
    static String myMemory(String q, boolean toEn) throws Exception {
        String pair = toEn ? "zh-CN|en" : "en|zh-CN";
        String url = "https://api.mymemory.translated.net/get?q=" + enc(q) + "&langpair=" + enc(pair);
        JSONObject j = new JSONObject(httpGet(url));
        JSONObject rd = j.optJSONObject("responseData");
        String out = rd == null ? "" : rd.optString("translatedText", "").trim();
        String up = out.toUpperCase(Locale.US);
        if (up.contains("USED ALL AVAILABLE FREE TRANSLATIONS"))
            throw new Exception("免费翻译接口今日额度已用完（按 IP 计），明天再试，先生");
        if (out.isEmpty() || up.contains("MYMEMORY WARNING")
                || up.contains("QUERY LENGTH LIMIT") || up.contains("INVALID"))
            throw new Exception("翻译接口返回异常：" + brief(out.isEmpty() ? j.toString() : out));
        return out;
    }

    // ---------------- 1 翻译 ----------------
    static void translate(MainActivity a, String q, boolean toEn) {
        if (q.isEmpty()) { a.reply("先生，要翻译什么？比如说「翻译 hello」。"); return; }
        a.append("景兆", "正在翻译，先生…");
        new Thread(() -> {
            try {
                String out = translateLong(q, toEn);
                String body = q + "\n\n→ " + out + "\n\n（" + (toEn ? "中 → 英" : "英 → 中") + "，MyMemory 免费接口）";
                a.h.post(() -> { a.append("景兆", out); a.speak(out); showText(a, "翻译", body); });
            } catch (Exception e) {
                a.h.post(() -> a.reply("先生，翻译没成功：" + e.getMessage() + "。"));
            }
        }).start();
    }
    /** MyMemory 单次约 500 字上限：长文按句切块逐段翻，不整段报错。 */
    static String translateLong(String q, boolean toEn) throws Exception {
        if (q.length() <= 400) return myMemory(q, toEn);
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < q.length()) {
            int end = Math.min(q.length(), i + 400);
            if (end < q.length()) {
                int cut = Math.max(q.lastIndexOf('。', end), Math.max(q.lastIndexOf('.', end),
                        Math.max(q.lastIndexOf('！', end), q.lastIndexOf('？', end))));
                if (cut > i + 100) end = cut + 1;
            }
            if (out.length() > 0) out.append(toEn ? " " : "");
            out.append(myMemory(q.substring(i, end), toEn));
            i = end;
        }
        return out.toString();
    }

    // ---------------- 2 词典 ----------------
    static void dict(MainActivity a, String word) {
        word = word.replaceAll("[。.!！?？]+$", "").trim();
        if (word.isEmpty()) { a.reply("先生，要查哪个词？比如说「查词 serendipity」。"); return; }
        if (!hasChinese(word) && word.contains(" ")) {
            a.reply("先生，词典一次查一个词。「" + word + "」是短语，我改用翻译给您。");
            translate(a, word, false); return;
        }
        if (hasChinese(word)) { // 中文词：翻译兜底并说明
            final String w = word;
            a.append("景兆", "正在查，先生…");
            new Thread(() -> {
                try {
                    String out = myMemory(w, true);
                    String body = w + " → " + out + "\n\n（词典接口只支持英文词，中文词这里用翻译接口兜底，不是词典释义。）";
                    a.h.post(() -> { a.append("景兆", body); a.speak(w + "，" + out); showText(a, "查词", body); });
                } catch (Exception e) {
                    a.h.post(() -> a.reply("先生，查词没成功：" + e.getMessage() + "。词典接口只支持英文词，中文词走翻译接口，这次网络没通。"));
                }
            }).start();
            return;
        }
        final String w = word.toLowerCase(Locale.US);
        a.append("景兆", "正在查词典，先生…");
        new Thread(() -> {
            try {
                String resp = httpGet("https://api.dictionaryapi.dev/api/v2/entries/en/" + enc(w));
                JSONArray arr = new JSONArray(resp);
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < arr.length() && i < 2; i++) {
                    JSONObject e = arr.getJSONObject(i);
                    sb.append(e.optString("word", w));
                    String phon = e.optString("phonetic", "");
                    JSONArray phs = e.optJSONArray("phonetics");
                    if (phon.isEmpty() && phs != null)
                        for (int k = 0; k < phs.length(); k++) {
                            String t = phs.getJSONObject(k).optString("text", "");
                            if (!t.isEmpty()) { phon = t; break; }
                        }
                    if (!phon.isEmpty()) sb.append("  ").append(phon);
                    sb.append("\n");
                    JSONArray ms = e.optJSONArray("meanings");
                    if (ms != null) for (int j = 0; j < ms.length() && j < 4; j++) {
                        JSONObject mn = ms.getJSONObject(j);
                        sb.append("\n【").append(mn.optString("partOfSpeech", "")).append("】\n");
                        JSONArray defs = mn.optJSONArray("definitions");
                        if (defs != null) for (int k = 0; k < defs.length() && k < 3; k++) {
                            JSONObject df = defs.getJSONObject(k);
                            sb.append(k + 1).append(". ").append(df.optString("definition", "")).append("\n");
                            String ex = df.optString("example", "");
                            if (!ex.isEmpty()) sb.append("   例：").append(ex).append("\n");
                        }
                        JSONArray syn = mn.optJSONArray("synonyms");
                        if (syn != null && syn.length() > 0) {
                            sb.append("   近义：");
                            for (int k = 0; k < syn.length() && k < 6; k++)
                                sb.append(k > 0 ? ", " : "").append(syn.optString(k));
                            sb.append("\n");
                        }
                    }
                    sb.append("\n");
                }
                try { sb.append("中文参考：").append(myMemory(w, false)).append("\n"); } catch (Exception ignore) {}
                sb.append("（dictionaryapi.dev 免费词典）");
                String body = sb.toString().trim();
                a.h.post(() -> { a.append("景兆", body); showText(a, "词典 · " + w, body); });
            } catch (Exception e) {
                // 未收录/失败：如实说明，再试翻译兜底
                String extra = "";
                try { extra = "\n翻译参考：" + w + " → " + myMemory(w, false); } catch (Exception ignore) {}
                final String msg = "先生，词典里没查到「" + w + "」（" + e.getMessage() + "）。可能拼写有误或未收录。" + extra;
                a.h.post(() -> { a.append("景兆", msg); showText(a, "查词", msg); });
            }
        }).start();
    }

    // ---------------- 3 拍照识字 OCR ----------------
    static void ocrChoose(MainActivity a) {
        String[] items = {"拍照识字（相机）", "相册识字（选图片）"};
        a.hudShow(a.hud("拍照识字").setAdapter(a.hudAdapter(items), (d, w) -> {
            if (w == 0) ocrCamera(a); else ocrGallery(a);
        }));
    }
    static void ocrCamera(MainActivity a) {
        fromCamera = true; pendingUri = null;
        Intent i = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        try { // 全尺寸存入相册，拿到 Uri（无需 FileProvider）
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, "hermes_ocr_" + System.currentTimeMillis() + ".jpg");
            cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
            if (Build.VERSION.SDK_INT >= 29)
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Hermes");
            pendingUri = a.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
        } catch (Exception e) { pendingUri = null; }
        if (pendingUri != null) {
            a.sp.edit().putString("lane2_pending_ocr", pendingUri.toString()).apply();
            i.putExtra(MediaStore.EXTRA_OUTPUT, pendingUri);
            i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        try { a.startActivityForResult(i, REQ_OCR); }
        catch (Exception e) { a.reply("先生，相机没打开：" + e.getMessage() + "。可以改用相册识字。"); }
    }
    static void ocrGallery(MainActivity a) {
        fromCamera = false; pendingUri = null;
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType("image/*"); i.addCategory(Intent.CATEGORY_OPENABLE);
        try { a.startActivityForResult(Intent.createChooser(i, "选一张图片识字"), REQ_OCR); }
        catch (Exception e) { a.reply("先生，相册没打开：" + e.getMessage()); }
    }

    /** 集成：在 MainActivity.onActivityResult 里调用本方法。 */
    public static void onOcrResult(MainActivity a, int req, int res, Intent data) {
        if (req != REQ_OCR) return;
        if (pendingUri == null) { // 拍照期间进程被回收时从存档恢复
            String saved = a.sp.getString("lane2_pending_ocr", "");
            if (!saved.isEmpty()) pendingUri = Uri.parse(saved);
        }
        a.sp.edit().remove("lane2_pending_ocr").apply();
        if (res != Activity.RESULT_OK) {
            if (pendingUri != null) try { a.getContentResolver().delete(pendingUri, null, null); } catch (Exception e) {}
            pendingUri = null;
            a.append("景兆", "先生，识字取消了。");
            return;
        }
        Uri uri = data != null ? data.getData() : null;
        Bitmap thumb = null;
        if (uri == null && pendingUri != null) uri = pendingUri;
        if (uri == null && data != null && data.getExtras() != null) {
            Object o = data.getExtras().get("data");
            if (o instanceof Bitmap) thumb = (Bitmap) o;
        }
        pendingUri = null;
        lastImageUri = uri;
        if (uri == null && thumb == null) { a.reply("先生，没拿到图片，识字没法进行。再拍一次试试。"); return; }
        String key = a.sp.getString("key", "");
        if (a.sp.getBoolean("localMode", false)) {
            a.reply("先生，您开着本地模式，识字要联网调用视觉接口，我没擅自发图。关掉设置里的本地模式再试。");
            return;
        }
        if (key.isEmpty()) {
            a.hudShow(a.hud("拍照识字")
                    .setMessage("先生，识字要用您已配置的视觉接口，但设置里还没填 API key。\n\n去设置填好地址、key 和支持看图的模型，再回来拍照识字。")
                    .setPositiveButton("去设置", (d, w) -> a.settings())
                    .setNegativeButton("知道了", null));
            return;
        }
        a.append("景兆", "正在识别图片文字，先生…");
        final Uri fUri = uri; final Bitmap fThumb = thumb;
        new Thread(() -> {
            try {
                Bitmap bmp = fThumb != null ? fThumb : decodeScaled(a, fUri, 1600);
                if (bmp == null) throw new Exception("图片解码失败");
                String text = visionOcr(a, bmp);
                a.h.post(() -> {
                    a.append("景兆", text);
                    a.speak(text.length() > 120 ? "先生，识别完成，文字比较长，我显示在屏幕上了。" : text);
                    showText(a, "识字结果", text);
                });
            } catch (Exception e) {
                a.h.post(() -> a.reply("先生，识字没成功：" + e.getMessage()
                        + "。请确认设置里的模型支持看图（视觉模型），网络也通。"));
            }
        }).start();
    }

    static Bitmap decodeScaled(MainActivity a, Uri uri, int maxSide) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options(); o.inJustDecodeBounds = true;
        InputStream in = a.getContentResolver().openInputStream(uri);
        BitmapFactory.decodeStream(in, null, o); if (in != null) in.close();
        if (o.outWidth <= 0 || o.outHeight <= 0) throw new Exception("这张图读不出来，可能已损坏或格式不支持");
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options(); o2.inSampleSize = sample;
        in = a.getContentResolver().openInputStream(uri);
        Bitmap bmp = BitmapFactory.decodeStream(in, null, o2); if (in != null) in.close();
        if (bmp != null && Math.max(bmp.getWidth(), bmp.getHeight()) > maxSide) {
            float r = (float) maxSide / Math.max(bmp.getWidth(), bmp.getHeight());
            bmp = Bitmap.createScaledBitmap(bmp, Math.max(1, (int) (bmp.getWidth() * r)),
                    Math.max(1, (int) (bmp.getHeight() * r)), true);
        }
        // 按 EXIF 方向转正，竖拍照片不再横着喂给模型
        try {
            InputStream ein = a.getContentResolver().openInputStream(uri);
            if (ein != null) {
                android.media.ExifInterface ex = new android.media.ExifInterface(ein);
                ein.close();
                int ori = ex.getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION,
                        android.media.ExifInterface.ORIENTATION_NORMAL);
                int deg = ori == android.media.ExifInterface.ORIENTATION_ROTATE_90 ? 90
                        : ori == android.media.ExifInterface.ORIENTATION_ROTATE_180 ? 180
                        : ori == android.media.ExifInterface.ORIENTATION_ROTATE_270 ? 270 : 0;
                if (deg != 0 && bmp != null) {
                    Matrix mx = new Matrix(); mx.postRotate(deg);
                    bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), mx, true);
                }
            }
        } catch (Exception ignored) {}
        return bmp;
    }

    /** OpenAI 兼容视觉接口：sp 的 base/key/model，image_url 消息。 */
    static String visionOcr(MainActivity a, Bitmap bmp) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        if (!bmp.compress(Bitmap.CompressFormat.JPEG, 85, bo) || bo.size() == 0)
            throw new Exception("图片压缩失败");
        String b64 = Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
        String base = a.sp.getString("base", "https://developer.amd.com.cn/radeon/api/v1");
        String key = a.sp.getString("key", "");
        String model = a.sp.getString("model", "DeepSeek-V4.1-Flash-1214");
        String url = base.replaceAll("/+$", "");
        if (!url.endsWith("/chat/completions")) url += "/chat/completions";
        JSONObject textPart = new JSONObject().put("type", "text")
                .put("text", "请提取这张图片中的全部文字，按原有顺序和换行输出，只输出文字本身，不要解释。如果没有文字，只回复：图中没有可识别的文字。");
        JSONObject imgPart = new JSONObject().put("type", "image_url")
                .put("image_url", new JSONObject().put("url", "data:image/jpeg;base64," + b64));
        JSONObject body = new JSONObject().put("model", model)
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user")
                        .put("content", new JSONArray().put(textPart).put(imgPart))));
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST"); c.setConnectTimeout(15000); c.setReadTimeout(90000);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("Authorization", "Bearer " + key); c.setDoOutput(true);
        c.getOutputStream().write(body.toString().getBytes("UTF-8"));
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        String resp = in == null ? "" : new String(readAll(in), "UTF-8");
        if (code == 401 || code == 403) throw new Exception("接口拒绝了（HTTP " + code + "），多半是 key 不对或没权限");
        if (code == 400 || code == 404 || code == 422)
            throw new Exception("接口不接受这张图（HTTP " + code + "），多半是当前模型不支持看图，或地址/模型名不对");
        if (code >= 400) throw new Exception("接口返回错误（HTTP " + code + "）");
        JSONObject msg = new JSONObject(resp).getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message");
        String out = msg.optString("content", "").trim();
        if (out.isEmpty()) { // 有些接口把 content 返回成数组
            JSONArray parts = msg.optJSONArray("content");
            if (parts != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject pt = parts.optJSONObject(i);
                    if (pt != null) sb.append(pt.optString("text", ""));
                }
                out = sb.toString().trim();
            }
        }
        if (out.isEmpty()) throw new Exception("接口返回为空");
        return out;
    }

    // ---------------- 4 数学计算（本地求值） ----------------
    static void calc(MainActivity a, String expr) {
        String e = expr.trim().replaceAll("(等于多少|等于几|是多少|等于|=?？)$", "").trim();
        try {
            Expr p = new Expr(prep(e));
            double v = p.parse();
            String r = fmt(v);
            a.reply("先生，" + e + " = " + r + (p.trig ? "（三角函数按角度制）" : ""));
        } catch (Exception ex) {
            a.reply("先生，这个算式我没算出来：" + ex.getMessage()
                    + "。支持四则、括号、幂 ^、开方 sqrt、三角 sin/cos/tan、ln/log、阶乘 !、百分比 %，比如「算一下 (3+5)*2^3」。");
        }
    }
    static String prep(String e) {
        // 中文算式：三加五 / 十乘二 / 百分之五十（先换百分之，再逐字换数字与运算符）
        Matcher pm = Pattern.compile("百分之([零一二两三四五六七八九十百点]+)").matcher(e);
        StringBuffer pb = new StringBuffer();
        while (pm.find()) {
            double v = cnNum(pm.group(1));
            pm.appendReplacement(pb, Matcher.quoteReplacement(Double.isNaN(v) ? pm.group(0) : fmt(v) + "%"));
        }
        pm.appendTail(pb); e = pb.toString();
        if (e.matches(".*[一二两三四五六七八九十].*") && e.matches(".*(加|减|乘|除).*")) {
            e = e.replace("加", "+").replace("减", "-").replace("乘以", "*").replace("乘", "*")
                 .replace("除以", "/").replace("除", "/");
            Matcher nm = Pattern.compile("[零一二两三四五六七八九十百千万亿点]+").matcher(e);
            StringBuffer nb = new StringBuffer();
            while (nm.find()) {
                double v = cnNum(nm.group(0));
                nm.appendReplacement(nb, Matcher.quoteReplacement(Double.isNaN(v) ? nm.group(0) : fmt(v)));
            }
            nm.appendTail(nb); e = nb.toString();
        }
        e = e.replaceAll("\\s+", "").replace('×', '*').replace('÷', '/')
                .replace('−', '-').replace('（', '(').replace('）', ')')
                .replace("²", "^2").replace("³", "^3")
                .replace("平方根", "sqrt").replace("开方", "sqrt")
                .replaceAll("百分之([0-9]+(?:\\.[0-9]+)?)", "$1%")
                .replaceAll("([0-9]+(?:\\.[0-9]+)?)的平方", "($1)^2")
                .replaceAll("([0-9]+(?:\\.[0-9]+)?)的立方", "($1)^3")
                .replaceAll("([0-9]),([0-9]{3})", "$1$2");
        return e;
    }
    static String fmt(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return String.valueOf(v);
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return String.valueOf((long) v);
        String s = String.format(Locale.US, "%.10g", v);
        if (s.contains("e")) {
            String[] p2 = s.split("e", 2);
            String mant = p2[0].contains(".") ? p2[0].replaceAll("0+$", "").replaceAll("\\.$", "") : p2[0];
            return mant + "×10^" + Integer.parseInt(p2[1]);
        }
        if (s.contains(".")) s = s.replaceAll("0+$", "").replaceAll("\\.$", "");
        return s;
    }
    static class Expr {
        final String s; int p = 0; boolean trig = false;
        Expr(String s) { this.s = s; }
        double parse() {
            if (s.isEmpty()) throw new IllegalArgumentException("算式是空的");
            double v = expr();
            if (p < s.length()) throw new IllegalArgumentException("看不懂「" + s.substring(p) + "」这部分");
            if (Double.isNaN(v)) throw new IllegalArgumentException("结果无定义（比如负数开方、log 负数）");
            if (Double.isInfinite(v)) throw new IllegalArgumentException("结果超出范围（比如除以零）");
            return v;
        }
        char peek() { return p < s.length() ? s.charAt(p) : 0; }
        boolean eat(char c) { if (peek() == c) { p++; return true; } return false; }
        double expr() {
            double v = term();
            while (true) {
                if (eat('+')) v += term();
                else if (eat('-')) v -= term();
                else return v;
            }
        }
        double term() {
            double v = unary();
            while (true) {
                if (eat('*')) v *= unary();
                else if (eat('/')) { double d = unary(); if (d == 0) throw new IllegalArgumentException("不能除以零"); v /= d; }
                else if (peek() == '(' || peek() == '√' || peek() == 'π' || Character.isLetter(peek())) v *= unary(); // 隐式乘法 2(3+1)、2π
                else return v;
            }
        }
        double unary() {
            if (eat('-')) return -unary();
            if (eat('+')) return unary();
            return power();
        }
        double power() {
            double base = postfix();
            if (eat('^')) return Math.pow(base, unary()); // 右结合，允许 2^-3
            return base;
        }
        double postfix() {
            double v = primary();
            while (true) {
                if (eat('!')) v = factorial(v);
                else if (peek() == '%') {
                    char nx = p + 1 < s.length() ? s.charAt(p + 1) : 0;
                    if (Character.isDigit(nx) || nx == '(') { p++; double d = unary(); if (d == 0) throw new IllegalArgumentException("不能对零取余"); v %= d; }
                    else { p++; v /= 100.0; } // 百分比
                }
                else if (eat('°')) { /* 角度标记，三角按角度制 */ }
                else return v;
            }
        }
        double factorial(double v) {
            if (v < 0 || v != Math.rint(v) || v > 170) throw new IllegalArgumentException("阶乘只支持 0 到 170 的整数");
            double r = 1; for (int i = 2; i <= v; i++) r *= i; return r;
        }
        double primary() {
            char c = peek();
            if (c == '(') { p++; double v = expr(); if (!eat(')')) throw new IllegalArgumentException("括号没配对"); return v; }
            if (c == '√') { p++; double v = primary(); if (v < 0) throw new IllegalArgumentException("负数不能开平方"); return Math.sqrt(v); }
            if (c == 'π') { p++; return Math.PI; }
            if (Character.isDigit(c) || c == '.') {
                int st = p; boolean dot = false;
                while (p < s.length() && (Character.isDigit(s.charAt(p)) || s.charAt(p) == '.')) {
                    if (s.charAt(p) == '.') { if (dot) break; dot = true; } p++;
                }
                try { return Double.parseDouble(s.substring(st, p)); }
                catch (Exception e) { throw new IllegalArgumentException("数字写错了"); }
            }
            if (Character.isLetter(c)) {
                int st = p;
                while (p < s.length() && Character.isLetter(s.charAt(p))) p++;
                String name = s.substring(st, p).toLowerCase(Locale.US);
                if (name.equals("log") && s.startsWith("10", p)) { name = "log10"; p += 2; }
                if (name.equals("pi")) return Math.PI;
                if (name.equals("e")) return Math.E;
                double arg;
                if (eat('(')) { arg = expr(); if (!eat(')')) throw new IllegalArgumentException("括号没配对"); }
                else arg = primary();
                switch (name) {
                    case "sqrt": if (arg < 0) throw new IllegalArgumentException("负数不能开平方"); return Math.sqrt(arg);
                    case "sin": trig = true; return Math.sin(Math.toRadians(arg));
                    case "cos": trig = true; return Math.cos(Math.toRadians(arg));
                    case "tan": trig = true;
                        if (Math.abs(((arg % 180) + 180) % 180 - 90) < 1e-9)
                            throw new IllegalArgumentException("tan(90°) 无定义");
                        return Math.tan(Math.toRadians(arg));
                    case "asin": trig = true; return Math.toDegrees(Math.asin(arg));
                    case "acos": trig = true; return Math.toDegrees(Math.acos(arg));
                    case "atan": trig = true; return Math.toDegrees(Math.atan(arg));
                    case "ln": if (arg <= 0) throw new IllegalArgumentException("ln 的真数要大于零"); return Math.log(arg);
                    case "log": case "log10": if (arg <= 0) throw new IllegalArgumentException("log 的真数要大于零"); return Math.log10(arg);
                    case "abs": return Math.abs(arg);
                    case "exp": return Math.exp(arg);
                    case "floor": return Math.floor(arg);
                    case "ceil": return Math.ceil(arg);
                    case "round": return Math.round(arg);
                    default: throw new IllegalArgumentException("不认识函数「" + name + "」");
                }
            }
            throw new IllegalArgumentException(c == 0 ? "算式没写完" : "看不懂「" + c + "」");
        }
    }

    // ---------------- 5 单位换算 ----------------
    static class U { String name, cat; double f; U(String n, String c, double f) { name = n; cat = c; this.f = f; } }
    static final Map<String, U> UNITS = new LinkedHashMap<>();
    static final Map<String, String[]> COMMON = new LinkedHashMap<>();
    static {
        // 长度（基准 米）
        reg("长度", "米", 1, "m"); reg("长度", "千米", 1000, "公里", "km");
        reg("长度", "厘米", 0.01, "cm"); reg("长度", "毫米", 0.001, "mm");
        reg("长度", "分米", 0.1, "dm"); reg("长度", "英里", 1609.344, "mile", "miles");
        reg("长度", "英尺", 0.3048, "foot", "feet", "ft"); reg("长度", "英寸", 0.0254, "inch", "in");
        reg("长度", "码", 0.9144, "yard"); reg("长度", "海里", 1852, "nmi");
        reg("长度", "里", 500); reg("长度", "丈", 10.0 / 3); reg("长度", "尺", 1.0 / 3); reg("长度", "寸", 1.0 / 30);
        // 重量（基准 千克）
        reg("重量", "千克", 1, "公斤", "kg"); reg("重量", "克", 0.001, "g");
        reg("重量", "毫克", 1e-6, "mg"); reg("重量", "吨", 1000, "t");
        reg("重量", "斤", 0.5); reg("重量", "两", 0.05);
        reg("重量", "磅", 0.45359237, "lb", "lbs"); reg("重量", "盎司", 0.028349523125, "oz");
        // 面积（基准 平方米）
        reg("面积", "平方米", 1, "㎡", "m2"); reg("面积", "平方千米", 1e6, "平方公里", "km2");
        reg("面积", "平方厘米", 1e-4, "cm2"); reg("面积", "公顷", 1e4, "ha");
        reg("面积", "亩", 2000.0 / 3); reg("面积", "平方英尺", 0.09290304, "sqft");
        reg("面积", "英亩", 4046.8564224, "acre");
        // 体积（基准 升）
        reg("体积", "升", 1, "l"); reg("体积", "毫升", 0.001, "ml");
        reg("体积", "立方米", 1000, "m3"); reg("体积", "立方厘米", 0.001, "cm3", "cc");
        reg("体积", "加仑", 3.785411784, "gal");
        // 速度（基准 米每秒）
        reg("速度", "米每秒", 1, "m/s"); reg("速度", "千米每小时", 1000.0 / 3600, "公里每小时", "km/h", "公里/小时", "千米/小时");
        reg("速度", "英里每小时", 0.44704, "mph"); reg("速度", "节", 1852.0 / 3600, "knot");
        // 数据（基准 字节；KB=1000，KiB=1024）
        reg("数据", "字节", 1, "b", "byte"); reg("数据", "比特", 0.125, "bit");
        reg("数据", "KB", 1e3); reg("数据", "MB", 1e6); reg("数据", "GB", 1e9);
        reg("数据", "TB", 1e12); reg("数据", "PB", 1e15);
        reg("数据", "KiB", 1024); reg("数据", "MiB", 1048576);
        reg("数据", "GiB", 1073741824); reg("数据", "TiB", 1099511627776.0);
        // 时间（基准 秒）
        reg("时间", "秒", 1, "s"); reg("时间", "分钟", 60, "min");
        reg("时间", "小时", 3600, "h"); reg("时间", "天", 86400); reg("时间", "周", 604800);
        // 温度（特殊换算，f 不用）
        reg("温度", "摄氏度", 0, "℃", "°c"); reg("温度", "华氏度", 0, "℉", "°f");
        reg("温度", "开尔文", 0, "k");
        COMMON.put("长度", new String[]{"千米", "米", "厘米", "英里", "英尺"});
        COMMON.put("重量", new String[]{"吨", "千克", "斤", "克", "磅"});
        COMMON.put("面积", new String[]{"平方千米", "公顷", "亩", "平方米", "平方英尺"});
        COMMON.put("体积", new String[]{"立方米", "升", "毫升", "加仑"});
        COMMON.put("速度", new String[]{"千米每小时", "米每秒", "英里每小时", "节"});
        COMMON.put("数据", new String[]{"TB", "GB", "MB", "KB", "字节"});
        COMMON.put("时间", new String[]{"天", "小时", "分钟", "秒"});
        COMMON.put("温度", new String[]{"摄氏度", "华氏度", "开尔文"});
    }
    static void reg(String cat, String name, double f, String... aliases) {
        U u = new U(name, cat, f);
        UNITS.put(name.toLowerCase(Locale.US), u);
        for (String al : aliases) UNITS.put(al.toLowerCase(Locale.US), u);
    }
    static String unitAlt() {
        List<String> keys = new ArrayList<>(UNITS.keySet());
        keys.sort((x, y) -> y.length() - x.length());
        StringBuilder sb = new StringBuilder();
        for (String k : keys) { if (sb.length() > 0) sb.append('|'); sb.append(Pattern.quote(k)); }
        return sb.toString();
    }
    static double cnNum(String s) {
        Map<Character, Integer> d = new HashMap<>();
        String ds = "零一二三四五六七八九"; for (int i = 0; i < ds.length(); i++) d.put(ds.charAt(i), i);
        d.put('两', 2);
        double total = 0, section = 0, num = 0; boolean any = false;
        String[] parts = s.split("点", 2);
        for (char c : parts[0].toCharArray()) {
            if (d.containsKey(c)) { num = d.get(c); any = true; }
            else if (c == '十') { section += (num == 0 ? 1 : num) * 10; num = 0; }
            else if (c == '百') { section += (num == 0 ? 1 : num) * 100; num = 0; }
            else if (c == '千') { section += (num == 0 ? 1 : num) * 1000; num = 0; }
            else if (c == '万') { total += (section + num) * 10000; section = 0; num = 0; }
            else if (c == '亿') { total += (section + num) * 1e8; section = 0; num = 0; }
        }
        // 口语省读：二百五=250、一千五=1500（末位单个数字按下一位单位计）
        if (section >= 100 && num > 0 && num < 10 && parts[0].length() >= 3
                && (parts[0].endsWith("百") == false) && !parts[0].contains("十")
                && parts[0].charAt(parts[0].length() - 2) == '百') section += num * 9;
        else if (section >= 1000 && num > 0 && num < 10 && parts[0].length() >= 3
                && !parts[0].contains("百") && !parts[0].contains("十")
                && parts[0].charAt(parts[0].length() - 2) == '千') section += num * 99;
        double v = total + section + num;
        if (parts.length == 2) {
            double frac = 0, base = 0.1;
            for (char c : parts[1].toCharArray()) if (d.containsKey(c)) { frac += d.get(c) * base; base /= 10; }
            v += frac;
        }
        return any || v != 0 ? v : Double.NaN;
    }
    static double toCelsius(double v, String unit) {
        if (unit.equals("华氏度")) return (v - 32) * 5.0 / 9;
        if (unit.equals("开尔文")) return v - 273.15;
        return v;
    }
    static double fromCelsius(double c, String unit) {
        if (unit.equals("华氏度")) return c * 9.0 / 5 + 32;
        if (unit.equals("开尔文")) return c + 273.15;
        return c;
    }
    static boolean tryUnit(MainActivity a, String t) {
        String alt = unitAlt();
        Pattern p = Pattern.compile("^(换算|转换)?\\s*(零下)?\\s*(-?[0-9]+(?:\\.[0-9]+)?|半|[零一二两三四五六七八九十百千万亿点]+)\\s*(" + alt
                + ")(半)?\\s*(?:等于|换算成|转换成|转成|是|为)?\\s*(?:多少)?\\s*(" + alt + ")?\\s*(?:等于多少|是多少|多少)?$",
                Pattern.CASE_INSENSITIVE);
        Matcher m = p.matcher(t);
        if (!m.matches()) {
            if (t.startsWith("换算") || t.startsWith("转换")) {
                a.reply("先生，这个换算我没认出来。支持长度、重量、温度、面积、体积、速度、数据、时间，比如「换算 5公里等于多少米」「100华氏度」「2GB等于多少MB」。");
                return true;
            }
            return false;
        }
        boolean hasPrefix = m.group(1) != null;
        U src = UNITS.get(m.group(4).toLowerCase(Locale.US));
        U dst = m.group(6) == null ? null : UNITS.get(m.group(6).toLowerCase(Locale.US));
        boolean isTemp = src.cat.equals("温度");
        // 裸「100K」多半不是开尔文：温度裸报只认全称/符号
        if (!hasPrefix && dst == null && isTemp
                && !t.contains("摄氏") && !t.contains("华氏") && !t.contains("开尔文")
                && !t.contains("℃") && !t.contains("℉")) return false;
        if (!hasPrefix && dst == null && !isTemp && !t.contains("多少") && !t.contains("等于")) return false;
        double v;
        if (m.group(3).equals("半")) v = 0.5;
        else try { v = Double.parseDouble(m.group(3)); } catch (Exception e) { v = cnNum(m.group(3)); }
        if (m.group(5) != null) v += 0.5; // 一斤半
        if (m.group(2) != null) v = -Math.abs(v); // 零下五摄氏度
        if (Double.isNaN(v)) return false;
        if (dst != null && !dst.cat.equals(src.cat)) {
            a.reply("先生，" + src.name + "是" + src.cat + "单位，" + dst.name + "是" + dst.cat + "单位，不能互相换算。");
            return true;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("先生，").append(fmt(v)).append(src.name);
        if (dst != null) {
            double r = isTemp ? fromCelsius(toCelsius(v, src.name), dst.name) : v * src.f / dst.f;
            sb.append(" = ").append(fmt(r)).append(dst.name);
        } else {
            sb.append("换算一下：");
            for (String name : COMMON.get(src.cat)) {
                if (name.equals(src.name)) continue;
                U u = UNITS.get(name.toLowerCase(Locale.US));
                double r = isTemp ? fromCelsius(toCelsius(v, src.name), name) : v * src.f / u.f;
                sb.append("\n· ").append(fmt(r)).append(name);
            }
        }
        if (src.cat.equals("数据")) sb.append("\n（KB/MB/GB 按 1000 进制，KiB/MiB/GiB 按 1024 进制）");
        a.reply(sb.toString());
        return true;
    }
}
