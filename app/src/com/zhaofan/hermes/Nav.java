package com.zhaofan.hermes;
import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.hardware.*;
import android.location.*;
import android.net.ConnectivityManager;
import android.os.*;
import android.util.Log;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.regex.*;

// ===== 景兆 · App 内红色粒子 3D 地图导航 =====
// assets/nav.html: WebGL 点云, 真实 OSM 道路/建筑轮廓(内置 assets/mapdata.json 优先,
//   缺失/移出覆盖区时 Overpass 在线补) + Nominatim 搜索 + OSRM 步行/驾车路线
// 搜索/路线/Overpass 经原生桥发请求(带 User-Agent, 避 CORS); 定位 GPS+网络推送给 WebView
// 全国/任意地区: 不预设城市。无实时定位时用上次定位(24h 内, 精度按粗略标注)垫底,
//   再不行就等定位/靠搜索, Overpass 按当前 bbox 动态加载并缓存(见下方缓存层)
// 全屏 Dialog(无标题/无原生按钮, 页面内只有一个关闭按钮), WebView 占满全屏防布局挤压
// 集成需在 AndroidManifest 加: ACCESS_FINE_LOCATION / ACCESS_COARSE_LOCATION (运行时请求 code=41)
// 入口: handle(a,s) 指令驱动; open(a,dest) 打开地图(dest 可为 null); menu(a) 菜单
public class Nav {
    static final int PERM_CODE = 41;
    static final String UA = "Jingzhao-Hermes/2.0 (Android in-app map; OSM Nominatim/OSRM/Overpass client)";
    static final String TAG = "JingzhaoNav";

    static Dialog dlg; static WebView web; static LocationManager lm;
    static LocationListener listener; static boolean pageReady = false, locating = false;
    static String pendingDest; static boolean pendingNearby = false;
    static Location lastLoc; static MainActivity act;
    static Runnable permPoll;
    // 生活场景状态: JS 经 Bridge.setNavState 同步。导航中才保持亮屏+高频 GPS,
    // 浏览地图降频省电; 光感 lux 推给页面做强光提亮/夜间压暗
    static volatile boolean navNavigating = false;
    static volatile String navMode = "foot";
    static String locProfile = "";
    static SensorManager sensorMgr; static SensorEventListener lightListener;
    static long lastLuxPushAt = 0; static float lastLuxPushed = -1;
    static float windowBrightApplied = -2f;
    static String lastSpeakText = ""; static long lastSpeakAt = 0;
    static Location lastPushedLoc; static long lastPushAt = 0;

    // ---------- 入口: 指令识别 ----------
    public static boolean handle(MainActivity a, String s) {
        if (a == null || s == null) return false;
        String t = s.trim().replaceAll("[。！？!?]+$", "");
        if (t.isEmpty()) return false;
        try {
            if (t.equals("打开地图") || t.equals("看地图") || t.equals("地图") || t.equals("地图导航")
                    || t.equals("导航") || t.contains("打开地图") || t.contains("打开导航")) {
                a.reply("好的，先生。地图打开了，正在为您定位。");
                open(a, null); return true;
            }
            String dest = null; boolean nearby = false;
            Matcher m;
            if ((m = Pattern.compile("^(?:请|帮我|麻烦)?(?:导航去|导航到|带我去|带我到|路线到)(.+)$").matcher(t)).find()) dest = m.group(1);
            else if ((m = Pattern.compile("^去(.+?)(?:怎么走|的路线)$").matcher(t)).find()) dest = m.group(1);
            else if ((m = Pattern.compile("^怎么去(.+)$").matcher(t)).find()) dest = m.group(1);
            else if ((m = Pattern.compile("^到(.+?)的路线$").matcher(t)).find()) dest = m.group(1);
            else if ((m = Pattern.compile("^(.+?)怎么走$").matcher(t)).find()) dest = m.group(1);
            else if (!t.contains("推荐") && (m = Pattern.compile("(?:附近的|附近有|附近|周边的|周边)(.+?)(?:吗)?$").matcher(t)).find()) {
                dest = m.group(1); nearby = true;
            }
            if (dest != null) {
                dest = cleanDest(dest);
                if (dest.isEmpty() || dest.equals("这") || dest.equals("那") || dest.equals("这里") || dest.equals("那里")) {
                    a.reply("好的，先生。地图打开了，您在地图上点一下目的地，或者搜一下。");
                    open(a, null); return true;
                }
                if (nearby) {
                    a.reply("好的，先生。我在地图上帮您找附近的" + dest + "。");
                    openInternal(a, dest, true);
                } else {
                    a.reply("好的，先生。为您导航去" + dest + "，路线画在地图上，跟着走我会提前提醒转弯。");
                    open(a, dest);
                }
                return true;
            }
        } catch (Exception e) {
            a.reply("先生，地图这一下没打开好：" + e.getMessage());
            return true;
        }
        return false;
    }

    static String cleanDest(String d) {
        return d.trim().replaceAll("^(一下|一趟)", "").replaceAll("(吧|呢|啊|呀|嘛)$", "").trim();
    }

    public static void menu(final MainActivity a) {
        MainActivity.VItem[] items = {
            new MainActivity.VItem("MAP","打开地图","看我在哪 · 红色粒子 3D 地图",null),
            new MainActivity.VItem("MAP","导航去…","输入目的地，规划路线与语音播报",null),
            new MainActivity.VItem("MAP","搜附近…","如：咖啡 / 便利店",null),
            new MainActivity.VItem("INFO","说明：定位与数据来源","OSM 数据 · 手势 · 跟随 · 光线",null),
        };
        a.showVizorMenu("NAVIGATION","地图导航",items, w -> {
            if (w == 0) open(a, null);
            else if (w == 1) promptDest(a, false);
            else if (w == 2) promptDest(a, true);
            else a.hudShow(a.hud("地图导航说明").setMessage(
                    "先生，地图是红色粒子构成的 3D 地图，粒子来自 OpenStreetMap 的真实道路和建筑轮廓，全国任意城市都能用：走到哪、拖到哪，就按那一带动态加载，加载过的地方会缓存一周，再打开不用重新下载；断网时先用缓存顶着。搜索和路线也用 OSM 公开数据，在 App 内打开，不跳第三方。\n\n"
                    + "单指拖动平移（松手带惯性），双指捏合缩放、扭转旋转，双击放大，拖动时自动解除跟随，点地图选目的地会先让您确认，防误触。起点默认用您的实时定位；一时定不到位时，先用上次定位到的位置垫底（地图上精度会显示得比较粗），定位成功后自动换成您的实时位置。没开定位权限也可以直接搜索任意城市。\n\n"
                    + "点「开始导航」后界面只留大按钮，屏幕保持常亮，地图按您的朝向转、按速度缩放，接近转弯处按速度提前语音提醒（驾车更早、步行不吵），到达时也会说一声；「播报」按钮可随时静音。导航中点地图不会改目的地，拖动后跟随会自动回来。强光下自动提亮、夜间自动压暗防眩光，也可点「光线」手动切。步行和驾车在开始导航前切换。")
                    .setPositiveButton("知道了", null));
        });
    }

    static void promptDest(final MainActivity a, final boolean nearby) {
        final EditText e = a.hudEdit(nearby ? "想找附近的什么，如：咖啡" : "目的地，如：火车站 / 某商场 / 某学校");
        a.hudShow(a.hud(nearby ? "搜附近" : "导航去").setView(a.hudWrap(e))
                .setPositiveButton("出发", (d, w) -> {
                    String v = e.getText().toString().trim();
                    if (v.isEmpty()) open(a, null); else openInternal(a, v, nearby);
                })
                .setNegativeButton("取消", null));
    }

    // ---------- 打开地图 ----------
    public static void open(MainActivity a, String dest) { openInternal(a, dest, false); }

    static void openInternal(final MainActivity a, String dest, boolean nearby) {
        act = a; loadSavedLoc(a); // 无实时定位时先垫上次位置(任意城市), 定位成功后覆盖
        pendingDest = (dest == null || dest.trim().isEmpty()) ? null : dest.trim();
        pendingNearby = nearby;
        if (dlg != null && dlg.isShowing() && web != null) { // 已打开: 直接换目的地
            if (pageReady) injectInit();
            startLocating(a);
            return;
        }
        pageReady = false;
        navNavigating = false; navMode = "foot"; locProfile = "";
        lastPushedLoc = null; lastPushAt = 0; windowBrightApplied = -2f;
        web = new WebView(a);
        web.setBackgroundColor(0xFF070202);
        web.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        // 地图手势全在页面里: 按下即禁止父容器(Dialog decor)中途拦截触摸,
        // 否则拖动会被原生层抢走、页面只收到 pointercancel, 表现为地图拖不动
        web.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN
                    && v.getParent() != null) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
            }
            return false; // 不消费, 照常交给 WebView 页面手势
        });
        web.setHorizontalScrollBarEnabled(false);
        web.setVerticalScrollBarEnabled(false);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setLoadWithOverviewMode(false);   // viewport meta 已声明 device-width, 不再整体缩放挤压
        ws.setUseWideViewPort(true);
        ws.setSupportZoom(false);            // 缩放/旋转/平移全由页面手势处理
        ws.setBuiltInZoomControls(false);
        ws.setDisplayZoomControls(false);
        ws.setTextZoom(100);
        // 页面 fetch/XHR 读同目录内置粒子数据 assets/mapdata.json(仅本 App 资产页, 导航已被下方拦截)
        ws.setAllowFileAccess(true);
        ws.setAllowFileAccessFromFileURLs(true);
        ws.setUserAgentString(ws.getUserAgentString() + " JingzhaoHermes/2.0");
        web.addJavascriptInterface(new Bridge(a), "Bridge");
        web.setWebViewClient(new WebViewClient() {
            public void onPageFinished(WebView v, String u) {
                pageReady = true;
                injectInit();
                if (lastLoc != null) pushLoc(lastLoc);
                pushLocStatus();
            }
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                return true; // 不跳出 App
            }
            public boolean shouldOverrideUrlLoading(WebView v, String u) { return true; }
        });
        web.loadUrl("file:///android_asset/nav.html");
        // 全屏 Dialog: 无标题、无原生按钮(旧版标题+按钮挤压 WebView 且与页面关闭重复)
        dlg = new Dialog(a, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        dlg.setContentView(web, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        dlg.setCanceledOnTouchOutside(false);
        Window win = dlg.getWindow();
        if (win != null) {
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            win.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFF070202));
            win.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        dlg.show();
        startLightSensor(a);
        dlg.setOnDismissListener(d -> cleanup());
        a.append("景兆", pendingDest == null ? "先生，地图打开了。" :
                (pendingNearby ? "先生，正在地图上找附近的" + pendingDest + "。"
                               : "先生，正在为您规划去" + pendingDest + "的路线。"));
        startLocating(a);
    }

    static void injectInit() {
        if (web == null || !pageReady) return;
        String js = "window.initNav && window.initNav("
                + (pendingDest == null ? "null" : JSONObject.quote(pendingDest))
                + "," + pendingNearby + ")";
        web.evaluateJavascript(js, null);
    }

    static void cleanup() {
        stopLocating();
        stopLightSensor();
        navNavigating = false; locProfile = "";
        // 还原窗口: 关保持亮屏、亮度交还系统, 不影响 App 其他界面
        try {
            if (dlg != null && dlg.getWindow() != null) {
                Window w = dlg.getWindow();
                w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
                w.setAttributes(lp);
            }
        } catch (Exception e) {}
        windowBrightApplied = -2f;
        if (act != null && permPoll != null) act.h.removeCallbacks(permPoll);
        permPoll = null;
        if (web != null) {
            try { web.stopLoading(); web.onPause(); web.destroy(); } catch (Exception e) {}
            web = null;
        }
        dlg = null; pageReady = false; pendingDest = null; pendingNearby = false;
    }

    // ---------- 环境光: 强光提亮 / 夜间压暗(页面做迟滞平滑, 这里节流推送) ----------
    static void startLightSensor(MainActivity a) {
        try {
            stopLightSensor();
            sensorMgr = (SensorManager) a.getSystemService(Context.SENSOR_SERVICE);
            if (sensorMgr == null) return;
            Sensor light = sensorMgr.getDefaultSensor(Sensor.TYPE_LIGHT);
            if (light == null) return; // 无光感: 页面按时段判断
            lastLuxPushAt = 0; lastLuxPushed = -1;
            lightListener = new SensorEventListener() {
                public void onSensorChanged(SensorEvent ev) {
                    if (ev.values == null || ev.values.length == 0) return;
                    float lux = ev.values[0];
                    long now = System.currentTimeMillis();
                    boolean bigChange = lastLuxPushed < 0
                            || lux > lastLuxPushed * 1.8f + 5
                            || lux < lastLuxPushed / 1.8f - 2;
                    if (!bigChange && now - lastLuxPushAt < 8000) return;
                    lastLuxPushAt = now; lastLuxPushed = lux;
                    if (act != null) act.h.post(() -> {
                        if (web != null && pageReady)
                            web.evaluateJavascript(String.format(Locale.US,
                                    "window.onNativeLight && window.onNativeLight(%.1f)", lux), null);
                    });
                }
                public void onAccuracyChanged(Sensor s, int acc) {}
            };
            sensorMgr.registerListener(lightListener, light, SensorManager.SENSOR_DELAY_NORMAL);
        } catch (Exception e) {}
    }

    static void stopLightSensor() {
        try {
            if (sensorMgr != null && lightListener != null)
                sensorMgr.unregisterListener(lightListener);
        } catch (Exception e) {}
        lightListener = null;
    }

    // ---------- 原生定位 ----------
    static boolean hasPerm(MainActivity a) {
        return a.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
            || a.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    static void startLocating(final MainActivity a) { startLocating(a, false); }

    static void startLocating(final MainActivity a, final boolean burst) {
        if (!hasPerm(a)) {
            try {
                a.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION}, PERM_CODE);
            } catch (Exception e) {}
            if (lastLoc != null) pushLoc(lastLoc); // 上次位置垫底, 不等授权
            pushLocStatus();
            // MainActivity 未必转发 code=41 的结果, 轮询权限, 授权后自动开始定位
            if (permPoll == null) {
                permPoll = new Runnable() {
                    public void run() {
                        if (dlg == null || !dlg.isShowing()) { permPoll = null; return; }
                        if (hasPerm(a)) { permPoll = null; startLocating(a); return; }
                        a.h.postDelayed(this, 4000);
                    }
                };
                a.h.postDelayed(permPoll, 4000);
            }
            return;
        }
        if (locating && listener != null) {
            applyLocationProfile(a, burst);
            if (lastLoc != null) pushLoc(lastLoc);
            pushLocStatus(); return;
        }
        try {
            lm = (LocationManager) a.getSystemService(Context.LOCATION_SERVICE);
            if (lm == null) { pushLocStatus(); return; }
            listener = new LocationListener() {
                public void onLocationChanged(Location loc) {
                    if (loc == null) return;
                    if (lastLoc == null || loc.getTime() >= lastLoc.getTime() - 5000
                            || (loc.hasAccuracy() && (!lastLoc.hasAccuracy() || loc.getAccuracy() < lastLoc.getAccuracy()))) {
                        lastLoc = loc; pushLoc(loc); saveLoc(a, loc);
                        // 首定加速档拿到好精度后立刻降回对应档(浏览/步行/驾车), 不一直双源高频烧电
                        if ("burst".equals(locProfile)
                                && loc.hasAccuracy() && loc.getAccuracy() <= 30f)
                            applyLocationProfile(a, false);
                    }
                }
                public void onProviderEnabled(String p) { locProfile = ""; applyLocationProfile(a, false); }
                public void onProviderDisabled(String p) { locProfile = ""; applyLocationProfile(a, false); pushLocStatus(); }
                public void onStatusChanged(String p, int st, Bundle ex) {}
            };
            locProfile = "";
            applyLocationProfile(a, burst || lastLoc == null);
            // 先用最近一次已知位置垫底, 等新定位覆盖
            Location best = null;
            for (String p : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER}) {
                try {
                    Location l = lm.getLastKnownLocation(p);
                    if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                } catch (Exception e) {}
            }
            if (best != null && System.currentTimeMillis() - best.getTime() < 10 * 60 * 1000L) {
                lastLoc = best; pushLoc(best); saveLoc(a, best);
            }
            pushLocStatus();
        } catch (Exception e) {
            pushLocStatus();
        }
    }

    static void stopLocating() {
        if (lm != null && listener != null) {
            try { lm.removeUpdates(listener); } catch (Exception e) {}
        }
        listener = null; locating = false; locProfile = "";
    }

    // GPS 耗电分档(旧版双 provider 2-3 秒常开, 只是看地图也满负荷):
    //  burst 首定/手动定位: 双源高频尽快拿到; 拿到好精度自动降档
    //  car   驾车导航: 只开 GPS 1 秒(车内信号好, 网络定位纯耗电), GPS 关时才用网络
    //  foot  步行导航: GPS 2 秒 + 网络 5 秒辅助(楼群间 GPS 漂移时兜底)
    //  browse 浏览地图: GPS 6 秒/15 米 + 网络 8 秒, 静止时基本不唤醒
    static synchronized void applyLocationProfile(MainActivity a, boolean burst) {
        if (lm == null || listener == null || a == null || !hasPerm(a)) return;
        String profile = burst ? "burst"
                : navNavigating ? ("car".equals(navMode) ? "car" : "foot") : "browse";
        if (profile.equals(locProfile) && locating) return;
        long gpsMs; float gpsM; long netMs; float netM; boolean useNet;
        switch (profile) {
            case "burst": gpsMs = 1000; gpsM = 2f;  netMs = 2000; netM = 5f;  useNet = true;  break;
            case "car":   gpsMs = 1000; gpsM = 5f;  netMs = 2000; netM = 10f; useNet = false; break;
            case "foot":  gpsMs = 2000; gpsM = 3f;  netMs = 5000; netM = 10f; useNet = true;  break;
            default:      gpsMs = 6000; gpsM = 15f; netMs = 8000; netM = 25f; useNet = true;  break;
        }
        try { lm.removeUpdates(listener); } catch (Exception e) {}
        boolean any = false, gpsOn = false;
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, gpsMs, gpsM, listener, Looper.getMainLooper());
                any = true; gpsOn = true;
            }
        } catch (Exception e) {}
        if (useNet || !gpsOn) {
            try {
                if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, netMs, netM, listener, Looper.getMainLooper());
                    any = true;
                }
            } catch (Exception e) {}
        }
        locating = any;
        locProfile = any ? profile : "";
        Log.i(TAG, "location profile " + locProfile);
    }

    // 上次定位持久化: 全国任意地区垫底用, 不预设城市。24h 内有效;
    // 超过 10 分钟的旧位置精度至少标 1000 米, 明示只是粗略垫底, 实时定位到后立即覆盖
    static long lastSaveAt = 0; static double lastSaveLat = 999, lastSaveLon = 999;
    static void saveLoc(Context ctx, Location loc) {
        if (ctx == null || loc == null) return;
        long now = System.currentTimeMillis();
        if (now - lastSaveAt < 60000
                && Math.abs(loc.getLatitude() - lastSaveLat) < 0.002
                && Math.abs(loc.getLongitude() - lastSaveLon) < 0.002) return; // 节流写盘
        lastSaveAt = now; lastSaveLat = loc.getLatitude(); lastSaveLon = loc.getLongitude();
        try {
            ctx.getSharedPreferences("nav", Context.MODE_PRIVATE).edit()
                    .putLong("lat", Double.doubleToLongBits(loc.getLatitude()))
                    .putLong("lon", Double.doubleToLongBits(loc.getLongitude()))
                    .putLong("time", loc.getTime() > 0 ? loc.getTime() : now)
                    .putFloat("acc", loc.hasAccuracy() ? loc.getAccuracy() : -1f)
                    .apply();
        } catch (Exception e) {}
    }

    static void loadSavedLoc(Context ctx) {
        if (ctx == null || lastLoc != null) return;
        try {
            SharedPreferences p = ctx.getSharedPreferences("nav", Context.MODE_PRIVATE);
            long time = p.getLong("time", 0);
            long age = System.currentTimeMillis() - time;
            if (time <= 0 || age < 0 || age > 24 * 3600 * 1000L) return;
            double lat = Double.longBitsToDouble(p.getLong("lat", 0));
            double lon = Double.longBitsToDouble(p.getLong("lon", 0));
            if (!(lat > -90 && lat < 90 && lon > -180 && lon < 180) || (lat == 0 && lon == 0)) return;
            Location l = new Location("saved");
            l.setLatitude(lat); l.setLongitude(lon); l.setTime(time);
            float acc = p.getFloat("acc", -1f);
            l.setAccuracy(age > 10 * 60 * 1000L ? Math.max(acc, 1000f) : Math.max(acc, 50f));
            lastLoc = l;
        } catch (Exception e) {}
    }

    static void pushLoc(final Location loc) {
        if (act == null || loc == null) return;
        act.h.post(() -> {
            if (web == null || !pageReady) return;
            // 推送节流: 浏览时 2.5 秒内没挪 12 米不推(省 JS/渲染), 导航中 0.7 秒一推保及时
            long now = System.currentTimeMillis();
            if (lastPushedLoc != null) {
                long minGap = navNavigating ? 700 : 2500;
                float moved = 0;
                try { moved = loc.distanceTo(lastPushedLoc); } catch (Exception e) {}
                if (now - lastPushAt < minGap && moved < (navNavigating ? 8f : 12f)) return;
            }
            lastPushedLoc = new Location(loc); lastPushAt = now;
            String js = String.format(Locale.US,
                    "window.onNativeLocation && window.onNativeLocation(%.7f,%.7f,%.1f,%.1f,%.2f)",
                    loc.getLatitude(), loc.getLongitude(),
                    loc.hasAccuracy() ? loc.getAccuracy() : -1f,
                    loc.hasBearing() ? loc.getBearing() : -1f,
                    loc.hasSpeed() ? loc.getSpeed() : -1f);
            web.evaluateJavascript(js, null);
        });
    }

    static void pushLocStatus() {
        if (act == null) return;
        final String msg;
        if (lastLoc != null) msg = ""; // 已有实时/上次位置垫底, 页面会显示精度
        else if (!hasPerm(act)) msg = "未开定位权限：授权后自动定位，也可以先搜索任意城市";
        else if (locating) msg = "正在定位…定位成功后自动移到您的位置，也可以先搜索任意城市";
        else msg = "定位服务未开：请打开手机定位开关，或先搜索任意城市";
        act.h.post(() -> {
            if (web != null && pageReady)
                web.evaluateJavascript("window.onNativeLocStatus && window.onNativeLocStatus("
                        + JSONObject.quote(msg) + ")", null);
        });
    }

    // 搜索/路线小缓存+在途去重: 连点、偏航重规划、切模式切回不重复打接口耗流量
    static final LinkedHashMap<String, Object[]> SIMPLE_CACHE = new LinkedHashMap<>();
    static final Map<String, List<Waiter>> SIMPLE_IN_FLIGHT = new HashMap<>();

    // ---------- JS 桥 ----------
    public static class Bridge {
        final MainActivity a;
        Bridge(MainActivity a) { this.a = a; }

        // 播报不吵的原生兜底: 同句 12 秒内只说一次, 超长截断(页面已节流, 这里防叠加)
        boolean speakGate(String t) {
            long now = System.currentTimeMillis();
            synchronized (Nav.class) {
                if (t.equals(lastSpeakText) && now - lastSpeakAt < 12000) return false;
                lastSpeakText = t; lastSpeakAt = now;
                return true;
            }
        }

        @JavascriptInterface
        public void speak(final String text) { // 转向播报(不刷聊天记录)
            if (text == null || text.trim().isEmpty()) return;
            String t = text.trim();
            if (t.length() > 120) t = t.substring(0, 120);
            if (!speakGate(t)) return;
            final String ft = t;
            a.h.post(() -> a.speak(ft));
        }

        @JavascriptInterface
        public void announce(final String text) { // 重要播报: 写聊天 + 语音(路线概要/到达)
            if (text == null || text.trim().isEmpty()) return;
            String t = text.trim();
            boolean say = speakGate(t);
            a.h.post(() -> { a.append("景兆", t); if (say) a.speak(t); });
        }

        @JavascriptInterface
        public void note(final String text) { // 静音时重要信息只写聊天, 不发声
            if (text == null || text.trim().isEmpty()) return;
            a.h.post(() -> a.append("景兆", text.trim()));
        }

        @JavascriptInterface
        public void close() {
            a.h.post(() -> { if (dlg != null) dlg.dismiss(); });
        }

        @JavascriptInterface
        public void requestLocation() { a.h.post(() -> startLocating(a, true)); }

        // 页面同步导航状态: 导航中保持亮屏(开车不用摸手机解锁)+GPS 提频, 结束即还原省电
        @JavascriptInterface
        public void setNavState(final boolean navigating, final String mode) {
            navNavigating = navigating;
            navMode = "car".equals(mode) ? "car" : "foot";
            a.h.post(() -> {
                try {
                    if (dlg != null && dlg.getWindow() != null) {
                        if (navigating)
                            dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        else
                            dlg.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    }
                } catch (Exception e) {}
                if (locating) applyLocationProfile(a, false);
                else if (navigating) startLocating(a, false);
            });
        }

        // 整窗亮度: 强光 1.0 / 夜间 0.18 / -1 交还系统; 微小变化不重复设
        @JavascriptInterface
        public void setWindowBrightness(final float level) {
            float v = level < 0 ? -1f : Math.max(0.08f, Math.min(1f, level));
            if (Math.abs(v - windowBrightApplied) < 0.03f) return;
            windowBrightApplied = v;
            a.h.post(() -> {
                try {
                    if (dlg == null || dlg.getWindow() == null) return;
                    Window w = dlg.getWindow();
                    WindowManager.LayoutParams lp = w.getAttributes();
                    lp.screenBrightness = v < 0
                            ? WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE : v;
                    w.setAttributes(lp);
                } catch (Exception e) {}
            });
        }

        // 返回 true=领队去拉取; false=缓存命中已回/已挂在途请求等同一份结果
        boolean joinOrLead(String key, int id, String cb, long ttlMs) {
            synchronized (SIMPLE_CACHE) {
                Object[] hit = SIMPLE_CACHE.get(key);
                if (hit != null && System.currentTimeMillis() - (Long) hit[0] < ttlMs) {
                    deliver("window." + cb + " && window." + cb + "(" + id + ","
                            + JSONObject.quote((String) hit[1]) + ")");
                    return false;
                }
                List<Waiter> list = SIMPLE_IN_FLIGHT.get(key);
                if (list != null) { list.add(new Waiter(this, id, cb)); return false; }
                list = new ArrayList<>();
                list.add(new Waiter(this, id, cb));
                SIMPLE_IN_FLIGHT.put(key, list);
                return true;
            }
        }

        void finishSimple(String key, String out) {
            List<Waiter> waiters;
            synchronized (SIMPLE_CACHE) {
                if (out != null && !out.contains("\"error\"")) {
                    SIMPLE_CACHE.put(key, new Object[]{System.currentTimeMillis(), out});
                    while (SIMPLE_CACHE.size() > 80) {
                        Iterator<String> it = SIMPLE_CACHE.keySet().iterator();
                        it.next(); it.remove();
                    }
                }
                waiters = SIMPLE_IN_FLIGHT.remove(key);
            }
            if (waiters == null) return;
            String quoted = JSONObject.quote(out);
            for (Waiter w : waiters) {
                if (w.webSnapshot != null && w.webSnapshot != web) continue;
                w.bridge.deliver("window." + w.cb + " && window." + w.cb
                        + "(" + w.id + "," + quoted + ")");
            }
        }

        // 地点搜索: Nominatim 全国搜索, 以当前位置(或上次位置) viewbox 偏置就近优先;
        // nearby 时偏置更强。页面传的 lat/lon 无定位时可能是页面默认值, 原生有位置时以原生为准
        @JavascriptInterface
        public void search(final String q, final double lat, final double lon,
                           final boolean nearby, final int id) {
            double kLat = lastLoc != null ? lastLoc.getLatitude() : lat;
            double kLon = lastLoc != null ? lastLoc.getLongitude() : lon;
            final String key = String.format(Locale.US, "search|%s|%d|%.2f,%.2f",
                    q, nearby ? 1 : 0, kLat, kLon);
            if (!joinOrLead(key, id, "onNativeSearch", 10 * 60 * 1000L)) return;
            new Thread(() -> {
                String out;
                try {
                    double cLat = lastLoc != null ? lastLoc.getLatitude() : lat;
                    double cLon = lastLoc != null ? lastLoc.getLongitude() : lon;
                    StringBuilder u = new StringBuilder("https://nominatim.openstreetmap.org/search?q=")
                            .append(URLEncoder.encode(q, "UTF-8"))
                            .append("&format=json&limit=8&accept-language=zh-CN&addressdetails=1");
                    if (cLat > -90 && cLat < 90 && cLon > -180 && cLon < 180 && !(cLat == 0 && cLon == 0)) {
                        double dLat = nearby ? 0.15 : 0.6, dLon = nearby ? 0.18 : 0.7;
                        u.append(String.format(Locale.US,
                                "&viewbox=%.5f,%.5f,%.5f,%.5f&bounded=0",
                                cLon - dLon, cLat + dLat, cLon + dLon, cLat - dLat));
                    }
                    out = httpGet(u.toString(), 2 * 1024 * 1024);
                } catch (Exception e) {
                    out = "{\"error\":" + JSONObject.quote("搜索失败：" + e.getMessage()) + "}";
                }
                finishSimple(key, out);
            }).start();
        }

        // 路线规划: OSRM (routed-foot 步行 / routed-car 驾车)
        @JavascriptInterface
        public void route(final String mode, final double sLat, final double sLon,
                          final double dLat, final double dLon, final int id) {
            // 起点吸附到约 100 米网格作缓存键: 偏航重规划/原地重试命中缓存不耗流量
            final String key = String.format(Locale.US, "route|%s|%.3f,%.3f|%.5f,%.5f",
                    mode, sLat, sLon, dLat, dLon);
            if (!joinOrLead(key, id, "onNativeRoute", 5 * 60 * 1000L)) return;
            new Thread(() -> {
                String out;
                try {
                    String profile = "car".equals(mode) ? "routed-car" : "routed-foot";
                    String u = String.format(Locale.US,
                            "https://routing.openstreetmap.de/%s/route/v1/driving/%.7f,%.7f;%.7f,%.7f"
                            + "?overview=full&geometries=geojson&steps=true",
                            profile, sLon, sLat, dLon, dLat);
                    out = httpGet(u, 8 * 1024 * 1024);
                } catch (Exception e) {
                    out = "{\"error\":" + JSONObject.quote("路线规划失败：" + e.getMessage()) + "}";
                }
                finishSimple(key, out);
            }).start();
        }

        // 粒子地图数据: Overpass 拉 bbox 内道路(+建筑)轮廓, out geom 直接带坐标
        // 全国任意地区: bbox 先向外吸附到 0.005° 网格作缓存键(见下方缓存层),
        //   内存/磁盘缓存命中直接回, 未命中多镜像轮换拉取; 同网格并发请求去重合并,
        //   含建筑的缓存可顶替只要道路的请求(超集)。回调签名不变: onNativeOverpass(id,json)
        // JS 侧已限流(单飞/最小间隔/bbox 半径<=1.85km); 这里再校验 bbox 跨度防滥用
        @JavascriptInterface
        public void overpass(final double s, final double w, final double n, final double e,
                             final boolean buildingsIn, final int id) {
            if (!(s > -85 && n < 85 && s < n && w > -180 && e < 180 && w < e
                    && n - s <= 0.09 && e - w <= 0.12)) { // NaN 也会被这里挡下
                deliver("window.onNativeOverpass && window.onNativeOverpass(" + id + ","
                        + JSONObject.quote("{\"error\":\"Overpass 区域过大\"}") + ")");
                return;
            }
            // 省流量兜底: 驾车导航中只拉道路; 计费网络(移动数据)大区域也只拉道路
            boolean buildings = buildingsIn;
            if (buildings && navNavigating && "car".equals(navMode)) buildings = false;
            // 移动网络不再禁用建筑：bbox 已限制在 ~1.5km，流量可控；只有驾车导航中退回仅道路
            final GridBox box = new GridBox(s, w, n, e, buildings);
            String hit = memGet(box.key);
            if (hit == null && !buildings) hit = memGet(box.supersetKey());
            if (hit != null) {
                deliver("window.onNativeOverpass && window.onNativeOverpass(" + id + ","
                        + JSONObject.quote(hit) + ")");
                return;
            }
            // 请求去重: 同网格已有在途请求就挂上去等同一份结果, 不重复打 Overpass
            boolean leader;
            synchronized (IN_FLIGHT_LOCK) {
                List<Waiter> list = IN_FLIGHT.get(box.key);
                if (list == null && !buildings) list = IN_FLIGHT.get(box.supersetKey());
                if (list != null) { list.add(new Waiter(this, id)); leader = false; }
                else {
                    list = new ArrayList<>();
                    list.add(new Waiter(this, id));
                    IN_FLIGHT.put(box.key, list);
                    leader = true;
                }
            }
            if (leader) NET_POOL.execute(() -> runOverpass(this, box));
        }

        // 真实路况(可选): 百度 traffic/v1/bound 矩形区域查询。AK 由用户在页面里填、
        //   只存 WebView localStorage, 经桥传来发请求(避 CORS); 绝不写日志/落盘。
        //   没 AK 页面根本不会调这里, 也就没有任何路况色。回调 onNativeTraffic(id,json)
        @JavascriptInterface
        public void traffic(final String ak, final double s, final double w,
                            final double n, final double e, final int id) {
            if (ak == null || ak.length() == 0 || ak.length() > 128
                    || !(s > -85 && n < 85 && s < n && w > -180 && e < 180 && w < e
                    && n - s <= 0.03 && e - w <= 0.04)) { // 百度要求对角线<=2km, 这里再兜底
                deliver("window.onNativeTraffic && window.onNativeTraffic(" + id + ","
                        + JSONObject.quote("{\"error\":\"路况查询区域过大\"}") + ")");
                return;
            }
            new Thread(() -> {
                String out;
                try {
                    String u = "https://api.map.baidu.com/traffic/v1/bound?ak="
                            + URLEncoder.encode(ak, "UTF-8")
                            + String.format(Locale.US,
                                    "&bounds=%.6f,%.6f;%.6f,%.6f"
                                    + "&coord_type_input=wgs84&coord_type_output=gcj02",
                                    s, w, n, e);
                    out = httpGet(u, 1024 * 1024);
                } catch (Exception ex) {
                    out = "{\"error\":" + JSONObject.quote("路况请求失败：" + ex.getMessage()) + "}";
                }
                deliver("window.onNativeTraffic && window.onNativeTraffic(" + id + ","
                        + JSONObject.quote(out) + ")");
            }).start();
        }

        // 内置粒子数据兜底: 页面 fetch/XHR 读不到 assets/mapdata.json 时,
        // 原生读资产文件分块(256K字符)送回 onNativeLocalChunk; 文件不存在则送空块, 页面静默转在线
        @JavascriptInterface
        public void loadLocalMap(final int id) {
            new Thread(() -> {
                String text = null;
                try {
                    InputStream in = a.getAssets().open("mapdata.json");
                    ByteArrayOutputStream o = new ByteArrayOutputStream();
                    byte[] buf = new byte[65536]; int n;
                    while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
                    in.close();
                    if (o.size() <= 24 * 1024 * 1024) text = new String(o.toByteArray(), "UTF-8");
                } catch (Exception e) { text = null; }
                if (text == null) text = "";
                final int CH = 262144;
                final int total = Math.max(1, (text.length() + CH - 1) / CH);
                for (int i = 0; i < total; i++) {
                    final int idx = i;
                    final String chunk = text.substring(i * CH, Math.min(text.length(), (i + 1) * CH));
                    deliver("window.onNativeLocalChunk && window.onNativeLocalChunk("
                            + id + "," + idx + "," + total + "," + JSONObject.quote(chunk) + ")");
                }
            }).start();
        }

        void deliver(final String js) {
            a.h.post(() -> { if (web != null && pageReady) web.evaluateJavascript(js, null); });
        }
    }

    // ===== Overpass 动态加载层: 网格缓存 + 多镜像轮换退避 + 分级超时 =====
    // 网格: bbox 四边向外吸附到 0.005°(约 550 米)格线, 吸附后的 bbox 既是查询范围
    //   (超集, 保证覆盖原请求)也是缓存键。拖动/缩放小范围变化常落回同一网格而命中缓存,
    //   全国任意经纬度同一套规则, 不预设城市。含建筑=超集, 可顶替只要道路的请求。
    // 缓存: 内存 LRU(约 24M 字符, 30 分钟) + 磁盘 filesDir/nav-overpass-cache
    //   (新鲜期 TTL 7 天; 总量上限 64MB/2000 条, 超限先淘汰过期、再按最近使用淘汰;
    //   单条 >16MB 不落盘)。过期缓存不立刻删, 网络全失败时照样顶上
    //   (旧粒子好过没粒子), 联网成功后刷新。
    // 镜像: 4 个公开 Overpass 实例轮换起手(摊开负载), 失败进冷却(15s 起指数退避,
    //   上限 5 分钟, 尊重 429/503 的 Retry-After), 冷却中的镜像排到最后/跳过;
    //   全部失败再进全局退避(10s 起, 上限 60s), 期间有缓存用缓存, 没缓存快速失败
    //   让页面按其节奏重试, 不连环打服务。
    // 超时分级: 按 bbox 跨度+是否含建筑分三档(连接/读/QL timeout), 换镜像重试时
    //   读超时逐档放宽, 全程有总截止时间, 响应体有大小上限防爆内存。
    static final int GRID_PER_DEG = 200;                    // 0.005°
    static final long CACHE_TTL_MS = 7L * 24 * 3600 * 1000;
    static final long CACHE_MAX_BYTES = 64L * 1024 * 1024;
    static final long CACHE_ENTRY_MAX_BYTES = 24L * 1024 * 1024;
    static final int MEM_CACHE_MAX_CHARS = 24 * 1024 * 1024;
    static final int MAX_RESPONSE_BYTES = 32 * 1024 * 1024;

    static class GridBox {
        final int sI, wI, nI, eI; final boolean buildings;
        final double s, w, n, e; final String key;
        GridBox(double s, double w, double n, double e, boolean buildings) {
            this((int) Math.floor(s * GRID_PER_DEG + 1e-7), (int) Math.floor(w * GRID_PER_DEG + 1e-7),
                    (int) Math.ceil(n * GRID_PER_DEG - 1e-7), (int) Math.ceil(e * GRID_PER_DEG - 1e-7),
                    buildings);
        }
        GridBox(int sI, int wI, int nI, int eI, boolean buildings) {
            this.sI = sI; this.wI = wI; this.nI = nI; this.eI = eI; this.buildings = buildings;
            this.s = sI / (double) GRID_PER_DEG; this.w = wI / (double) GRID_PER_DEG;
            this.n = nI / (double) GRID_PER_DEG; this.e = eI / (double) GRID_PER_DEG;
            this.key = "ovq_" + sI + "_" + wI + "_" + nI + "_" + eI + "_" + (buildings ? 1 : 0);
        }
        String supersetKey() { return "ovq_" + sI + "_" + wI + "_" + nI + "_" + eI + "_1"; }
        GridBox superset() { return new GridBox(sI, wI, nI, eI, true); }
    }

    static class Waiter {
        final Bridge bridge; final int id; final WebView webSnapshot; final String cb;
        Waiter(Bridge bridge, int id) { this(bridge, id, "onNativeOverpass"); }
        Waiter(Bridge bridge, int id, String cb) {
            this.bridge = bridge; this.id = id; this.cb = cb; this.webSnapshot = web;
        }
    }
    static final Object IN_FLIGHT_LOCK = new Object();
    static final Map<String, List<Waiter>> IN_FLIGHT = new HashMap<>();
    static final ExecutorService NET_POOL = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "nav-overpass"); t.setDaemon(true); return t;
    });

    // 内存缓存(LRU, 按字符数计容量, 30 分钟过期后回落到磁盘/网络重新校验新鲜度;
    // 只放新鲜数据, 过期兜底数据不进内存, 免得挡住网络恢复后的刷新)
    static final long MEM_TTL_MS = 30 * 60 * 1000L;
    static final LinkedHashMap<String, String> MEM_CACHE = new LinkedHashMap<>(16, 0.75f, true);
    static final Map<String, Long> MEM_TIME = new HashMap<>();
    static int memChars = 0;
    static String memGet(String key) {
        synchronized (MEM_CACHE) {
            String v = MEM_CACHE.get(key);
            if (v == null) return null;
            Long t = MEM_TIME.get(key);
            if (t == null || System.currentTimeMillis() - t > MEM_TTL_MS) {
                MEM_CACHE.remove(key); MEM_TIME.remove(key); memChars -= v.length();
                return null;
            }
            return v;
        }
    }
    static void memPut(String key, String json) {
        if (json == null || json.length() > MEM_CACHE_MAX_CHARS / 2) return;
        synchronized (MEM_CACHE) {
            String old = MEM_CACHE.put(key, json);
            MEM_TIME.put(key, System.currentTimeMillis());
            memChars += json.length() - (old == null ? 0 : old.length());
            Iterator<Map.Entry<String, String>> it = MEM_CACHE.entrySet().iterator();
            while (memChars > MEM_CACHE_MAX_CHARS && it.hasNext()) {
                Map.Entry<String, String> en = it.next();
                if (en.getKey().equals(key)) continue;
                memChars -= en.getValue().length(); MEM_TIME.remove(en.getKey()); it.remove();
            }
        }
    }

    // 磁盘缓存: 文件首行 "JZ1 <抓取时刻毫秒>", 其后为 Overpass 原始 JSON。
    // TTL 看首行时刻; 文件 mtime 在命中时刷新, 只作容量淘汰的最近使用序。
    static class DiskEntry { String json; boolean fresh; }
    static File cacheDir(Context ctx) {
        File d = new File(ctx.getFilesDir(), "nav-overpass-cache");
        if (!d.exists()) d.mkdirs();
        return d;
    }
    static DiskEntry diskRead(Context ctx, GridBox box) {
        File f = new File(cacheDir(ctx), box.key + ".json");
        if (!f.isFile()) return null;
        if (f.length() > CACHE_ENTRY_MAX_BYTES + 64) { try { f.delete(); } catch (Exception e) {} return null; }
        try {
            byte[] raw = readFileCapped(f, CACHE_ENTRY_MAX_BYTES + 64);
            int nl = -1;
            for (int i = 0; i < Math.min(raw.length, 64); i++) if (raw[i] == '\n') { nl = i; break; }
            if (nl < 0) throw new IOException("bad header");
            String head = new String(raw, 0, nl, "UTF-8");
            if (!head.startsWith("JZ1 ")) throw new IOException("bad header");
            long fetchedAt = Long.parseLong(head.substring(4).trim());
            DiskEntry de = new DiskEntry();
            de.json = new String(raw, nl + 1, raw.length - nl - 1, "UTF-8");
            de.fresh = System.currentTimeMillis() - fetchedAt < CACHE_TTL_MS;
            if (de.fresh) f.setLastModified(System.currentTimeMillis()); // LRU 触摸
            return de;
        } catch (Exception e) {
            try { f.delete(); } catch (Exception ignored) {} // 损坏文件清掉, 当未命中
            return null;
        }
    }
    static void diskWrite(Context ctx, GridBox box, String json) {
        try {
            byte[] body = json.getBytes("UTF-8");
            if (body.length > CACHE_ENTRY_MAX_BYTES) return;
            File dir = cacheDir(ctx);
            File tmp = new File(dir, box.key + "." + Thread.currentThread().getId() + ".tmp");
            FileOutputStream fos = new FileOutputStream(tmp);
            fos.write(("JZ1 " + System.currentTimeMillis() + "\n").getBytes("UTF-8"));
            fos.write(body); fos.close();
            File dst = new File(dir, box.key + ".json");
            if (!tmp.renameTo(dst)) { // 个别文件系统 rename 覆盖失败时兜底
                if (dst.exists()) dst.delete();
                if (!tmp.renameTo(dst)) tmp.delete();
            }
            pruneCache(ctx);
        } catch (Exception e) { Log.w(TAG, "overpass cache write failed: " + e.getMessage()); }
    }
    static long lastPruneAt = 0;
    static void pruneCache(Context ctx) {
        long now = System.currentTimeMillis();
        synchronized (Nav.class) {
            if (now - lastPruneAt < 10 * 60 * 1000L) return; // 至多 10 分钟扫一遍
            lastPruneAt = now;
        }
        try {
            File[] files = cacheDir(ctx).listFiles();
            if (files == null) return;
            List<File> entries = new ArrayList<>();
            final Map<File, Boolean> expired = new HashMap<>();
            long total = 0;
            for (File f : files) {
                String name = f.getName();
                if (name.endsWith(".tmp")) {
                    if (now - f.lastModified() > 3600 * 1000L) f.delete();
                } else if (name.endsWith(".json")) {
                    long fetchedAt = readFetchedAt(f);
                    if (fetchedAt <= 0) { f.delete(); continue; } // 头损坏直接清
                    // 过期(>7天)不立刻删: 留作断网兜底, 只在容量/数量超限时优先淘汰
                    expired.put(f, now - fetchedAt >= CACHE_TTL_MS);
                    entries.add(f); total += f.length();
                }
            }
            if (total <= CACHE_MAX_BYTES && entries.size() <= 2000) return;
            entries.sort((x, y) -> { // 过期优先, 其次最久未用
                int c = Boolean.compare(expired.get(y), expired.get(x));
                return c != 0 ? c : Long.compare(x.lastModified(), y.lastModified());
            });
            int count = entries.size();
            for (File f : entries) {
                if (total <= CACHE_MAX_BYTES && count <= 2000) break;
                total -= f.length(); count--; f.delete();
            }
            Log.i(TAG, "overpass cache pruned to " + total + " bytes");
        } catch (Exception e) {}
    }
    static long readFetchedAt(File f) {
        try {
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[64]; int n = in.read(buf); in.close();
            if (n <= 0) return -1;
            String head = new String(buf, 0, n, "UTF-8");
            int nl = head.indexOf('\n');
            if (nl < 0 || !head.startsWith("JZ1 ")) return -1;
            return Long.parseLong(head.substring(4, nl).trim());
        } catch (Exception e) { return -1; }
    }
    static byte[] readFileCapped(File f, long cap) throws IOException {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[65536]; int n;
        while ((n = in.read(buf)) > 0) {
            o.write(buf, 0, n);
            if (o.size() > cap) { in.close(); throw new IOException("too large"); }
        }
        in.close();
        return o.toByteArray();
    }

    // 镜像池与退避状态
    static class Mirror {
        final String url, host; int fails; volatile long cooldownUntil;
        Mirror(String url) { this.url = url; this.host = URI.create(url).getHost(); }
    }
    static final Mirror[] MIRRORS = {
            new Mirror("https://overpass-api.de/api/interpreter"),
            new Mirror("https://overpass.kumi.systems/api/interpreter"),
            new Mirror("https://overpass.private.coffee/api/interpreter"),
            new Mirror("https://overpass.osm.ch/api/interpreter"),
            new Mirror("https://maps.mail.ru/osm/tools/overpass/api/interpreter"),
            new Mirror("https://overpass.nchc.org.tw/api/interpreter")};
    static final AtomicInteger mirrorCursor = new AtomicInteger();
    static final Object MIRROR_LOCK = new Object();
    static int globalFailStreak = 0; static volatile long globalCooldownUntil = 0;

    static void mirrorSuccess(Mirror m) {
        synchronized (MIRROR_LOCK) {
            m.fails = 0; m.cooldownUntil = 0;
            globalFailStreak = 0; globalCooldownUntil = 0;
        }
    }
    static void mirrorFailure(Mirror m, HttpError he) {
        synchronized (MIRROR_LOCK) {
            m.fails++;
            long backoff = Math.min(300000L, 15000L << Math.min(m.fails - 1, 4)); // 15s→5min
            backoff += (long) (Math.random() * 5000); // 抖动, 防多请求同刻重试
            if (he != null && he.retryAfterSec > 0)
                backoff = Math.max(backoff, Math.min(he.retryAfterSec, 600) * 1000L);
            m.cooldownUntil = System.currentTimeMillis() + backoff;
            Log.w(TAG, "overpass mirror " + m.host + " failed x" + m.fails
                    + ", cooldown " + backoff / 1000 + "s");
        }
    }
    static void globalFailure() {
        synchronized (MIRROR_LOCK) {
            globalFailStreak++;
            long backoff = Math.min(60000L, 10000L << Math.min(globalFailStreak - 1, 3)); // 10s→60s
            globalCooldownUntil = System.currentTimeMillis() + backoff;
        }
    }

    // 在途请求的领队执行: 磁盘缓存 → 全局退避判断 → 镜像拉取 → 过期缓存兜底 → 回调所有等待者
    static void runOverpass(Bridge bridge, GridBox box) {
        String out = null; boolean fresh = false, fromNetwork = false;
        try {
            DiskEntry de = diskRead(bridge.a, box);
            if (de == null && !box.buildings) de = diskRead(bridge.a, box.superset());
            if (de != null && de.fresh) {
                out = de.json; fresh = true;
                Log.i(TAG, "overpass disk cache hit, " + out.length() + " chars");
            } else {
                long waitMs = globalCooldownUntil - System.currentTimeMillis();
                if (waitMs > 3000 && de != null) {
                    out = de.json; // 退避期先用过期缓存, 不打服务(不进内存, 恢复后能刷新)
                } else if (waitMs > 3000) {
                    throw new Exception("地图数据服务忙，约 " + (waitMs + 999) / 1000 + " 秒后自动重试");
                } else {
                    try {
                        out = fetchFromMirrors(box); fresh = true; fromNetwork = true;
                    } catch (Exception ex) {
                        if (de != null) out = de.json; // 全失败: 过期缓存顶上
                        else throw ex;
                    }
                }
            }
        } catch (Throwable ex) { // 连 Error 也要释放等待者, 不能让页面永远等
            out = "{\"error\":" + JSONObject.quote("Overpass " + ex.getMessage()) + "}";
            fresh = false; fromNetwork = false;
        }
        if (fresh) memPut(box.key, out);
        if (fromNetwork) diskWrite(bridge.a, box, out);
        List<Waiter> waiters;
        synchronized (IN_FLIGHT_LOCK) { waiters = IN_FLIGHT.remove(box.key); }
        if (waiters == null) return;
        String quoted = JSONObject.quote(out);
        for (Waiter w : waiters) {
            // 地图关掉重开后页面 id 会从头计, 旧请求结果不能串给新页面
            if (w.webSnapshot != null && w.webSnapshot != web) continue;
            w.bridge.deliver("window.onNativeOverpass && window.onNativeOverpass("
                    + w.id + "," + quoted + ")");
        }
    }

    static String fetchFromMirrors(GridBox box) throws Exception {
        // 超时分级: 跨度越大/含建筑, QL 与读超时越宽
        double latSpan = box.n - box.s;
        int qlTimeout, connectMs, readMs;
        if (!box.buildings && latSpan <= 0.03)       { qlTimeout = 10; connectMs = 5000; readMs = 12000; }
        else if (!box.buildings)                     { qlTimeout = 15; connectMs = 6000; readMs = 18000; }
        else if (latSpan <= 0.045)                   { qlTimeout = 18; connectMs = 6000; readMs = 20000; }
        else                                         { qlTimeout = 25; connectMs = 7000; readMs = 26000; }
        if (box.buildings) readMs += 8000;
        long deadline = System.currentTimeMillis() + Math.min(56000L, readMs * 2L + 12000L);
        String bb = String.format(Locale.US, "(%.6f,%.6f,%.6f,%.6f)", box.s, box.w, box.n, box.e);
        String ql = "[out:json][timeout:" + qlTimeout + "];("
                + "way[\"highway\"]" + bb + ";way[\"railway\"=\"rail\"]" + bb + ";"
                + "way[\"waterway\"]" + bb + ";way[\"natural\"~\"water|wood\"]" + bb + ";"
                + "way[\"leisure\"~\"park|garden|pitch|nature_reserve\"]" + bb + ";"
                + "way[\"landuse\"~\"grass|forest|meadow|recreation_ground\"]" + bb + ";";
        if (box.buildings) {
            // 建筑 / POI / 学校 relation 仅在全量阶段查：首屏先出道路粒子，建筑随后补齐
            ql += "way[\"amenity\"]" + bb + ";way[\"shop\"]" + bb + ";way[\"tourism\"]" + bb + ";"
                    + "node[\"amenity\"]" + bb + ";node[\"shop\"]" + bb + ";"
                    + "node[\"tourism\"]" + bb + ";node[\"place\"][\"name\"]" + bb + ";"
                    + "way[\"building\"]" + bb + ";way[\"building:part\"]" + bb + ";"
                    + "relation[\"building\"]" + bb + ";"
                    + "relation[\"amenity\"~\"school|university|college|kindergarten|hospital\"]" + bb + ";";
        }
        ql += ");out geom;";
        String form = "data=" + URLEncoder.encode(ql, "UTF-8");

        // 轮换起手摊开负载; 冷却中的镜像排最后(按冷却到期先后)
        int start = Math.floorMod(mirrorCursor.getAndIncrement(), MIRRORS.length);
        long now = System.currentTimeMillis();
        List<Mirror> order = new ArrayList<>();
        for (int i = 0; i < MIRRORS.length; i++) {
            Mirror m = MIRRORS[(start + i) % MIRRORS.length];
            if (m.cooldownUntil <= now) order.add(m);
        }
        List<Mirror> cooling = new ArrayList<>();
        for (int i = 0; i < MIRRORS.length; i++) {
            Mirror m = MIRRORS[(start + i) % MIRRORS.length];
            if (m.cooldownUntil > now) cooling.add(m);
        }
        cooling.sort(Comparator.comparingLong(m -> m.cooldownUntil));
        order.addAll(cooling);

        Exception last = null; int attempt = 0; int begin = 0;

        // 首轮镜像两路并发竞速：谁先返回有效数据用谁，另一路立即断开。
        // 首个镜像卡死/超时不再阻塞整个首屏（此前串行最多等 2×readMs）。
        if (order.size() >= 2) {
            final Mirror m0 = order.get(0), m1 = order.get(1);
            final AtomicReference<Object>[] res = new AtomicReference[]{new AtomicReference<>(), new AtomicReference<>()};
            final AtomicReference<HttpURLConnection>[] conns = new AtomicReference[]{
                    new AtomicReference<>(), new AtomicReference<>()};
            final long raceEnd = deadline;
            final int fConnect = connectMs, fRead = readMs;
            Thread t0 = new Thread(() -> {
                try { String b = overpassPost(m0.url, form, fConnect, fRead, raceEnd, conns[0]);
                    validateOverpass(b); res[0].set(b);
                } catch (Exception ex) { res[0].set(ex); }
            }, "overpass-race-0");
            Thread t1 = new Thread(() -> {
                try { String b = overpassPost(m1.url, form, fConnect, fRead, raceEnd, conns[1]);
                    validateOverpass(b); res[1].set(b);
                } catch (Exception ex) { res[1].set(ex); }
            }, "overpass-race-1");
            t0.setDaemon(true); t1.setDaemon(true);
            long t0ms = System.currentTimeMillis();
            t0.start(); t1.start();
            long waitUntil = Math.min(raceEnd, t0ms + readMs + 500L);
            while (System.currentTimeMillis() < waitUntil) {
                Object a = res[0].get(), b = res[1].get();
                if (a instanceof String || b instanceof String) break;
                if (a != null && b != null) break;
                try { Thread.sleep(50); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt(); break;
                }
            }
            int win = res[0].get() instanceof String ? 0 : res[1].get() instanceof String ? 1 : -1;
            if (win >= 0) {
                Mirror wm = win == 0 ? m0 : m1;
                Mirror lm = win == 0 ? m1 : m0;
                Thread lt = win == 0 ? t1 : t0;
                try { HttpURLConnection lc = conns[1 - win].get();
                    if (lc != null) lc.disconnect(); } catch (Exception ignored) {}
                lt.interrupt();
                mirrorSuccess(wm);
                String body = (String) res[win].get();
                Log.i(TAG, "overpass(race) " + wm.host + " ok in "
                        + (System.currentTimeMillis() - t0ms) + "ms, " + body.length() + " chars");
                return body;
            }
            // 两路都失败/超时：记失败状态，剩余镜像继续串行兜底
            begin = 2;
            boolean fatal = false;
            for (int i = 0; i < 2; i++) {
                Mirror m = i == 0 ? m0 : m1;
                Thread th = i == 0 ? t0 : t1;
                Object r = res[i].get();
                try { HttpURLConnection lc = conns[i].get(); if (lc != null) lc.disconnect(); } catch (Exception ignored) {}
                th.interrupt();
                if (r instanceof HttpError) {
                    last = (HttpError) r; mirrorFailure(m, (HttpError) r);
                    if (((HttpError) r).code == 400 || ((HttpError) r).code == 413) fatal = true;
                } else if (r instanceof Exception) {
                    last = (Exception) r; mirrorFailure(m, null);
                } else { // 超时仍未返回，视作失败
                    last = new Exception("镜像超时"); mirrorFailure(m, null);
                }
            }
            if (fatal) { globalFailure(); throw last; }
        }

        for (int oi = begin; oi < order.size(); oi++) {
            Mirror m = order.get(oi);
            long remain = deadline - System.currentTimeMillis();
            if (attempt > 0 && remain < 5000) break; // 总截止: 不再开新尝试
            long coolWait = m.cooldownUntil - System.currentTimeMillis();
            if (coolWait > 10000) break;             // 还在长冷却: 不硬打, 交给退避/缓存
            if (coolWait > 0) sleepQuiet(Math.min(coolWait, Math.max(0, remain - 5000)));
            if (attempt > 0) // 换镜像前短退避+抖动, 防连环请求
                sleepQuiet(Math.min(3000L, 500L << Math.min(attempt - 1, 2))
                        + (long) (Math.random() * 300));
            if (attempt > 0 && deadline - System.currentTimeMillis() < 5000) break;
            attempt++;
            int attemptReadMs = (int) Math.min(readMs,
                    Math.max(8000L, deadline - System.currentTimeMillis()));
            long t0 = System.currentTimeMillis();
            try {
                String body = overpassPost(m.url, form, connectMs, attemptReadMs, deadline);
                validateOverpass(body);
                mirrorSuccess(m);
                Log.i(TAG, "overpass " + m.host + " ok in "
                        + (System.currentTimeMillis() - t0) + "ms, " + body.length() + " chars");
                return body;
            } catch (HttpError he) {
                last = he; mirrorFailure(m, he);
                if (he.code == 400 || he.code == 413) break; // 查询本身问题, 换镜像也没用
            } catch (Exception ex) {
                last = ex; mirrorFailure(m, null);
            }
        }
        globalFailure();
        throw last != null ? last : new Exception("无可用镜像，稍后自动重试");
    }

    // Overpass 即使 HTTP 200 也可能带 remark 报错(查询超时等, elements 是残缺的), 不能缓存
    static void validateOverpass(String body) throws Exception {
        JSONObject j = new JSONObject(body);
        if (j.has("error")) throw new Exception(String.valueOf(j.opt("error")));
        String remark = j.optString("remark", "");
        String low = remark.toLowerCase(Locale.US);
        if (low.contains("error") || low.contains("timed out") || low.contains("timeout"))
            throw new Exception("查询超时或出错");
        if (!(j.opt("elements") instanceof JSONArray)) throw new Exception("响应缺少 elements");
    }

    static void sleepQuiet(long ms) {
        if (ms <= 0) return;
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    static class HttpError extends Exception {
        final int code; final long retryAfterSec;
        HttpError(int code, long retryAfterSec, String msg) {
            super(msg); this.code = code; this.retryAfterSec = retryAfterSec;
        }
    }

    static String httpGet(String url, int maxBytes) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000); c.setReadTimeout(18000);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        c.setRequestProperty("Accept", "application/json");
        // 不手动设 Accept-Encoding: Android 自动 gzip 并解压, 省流量
        return readResponse(c, maxBytes);
    }

    // Overpass POST: 带 UA(公开实例要求可识别客户端), 分级超时由调用方传入,
    // 总截止时间内读完, 响应超上限直接放弃; 非 2xx 抛 HttpError 带状态码与 Retry-After
    static String overpassPost(String url, String formBody, int connectMs, int readMs,
                               long deadlineMs) throws Exception {
        return overpassPost(url, formBody, connectMs, readMs, deadlineMs, null);
    }

    static String overpassPost(String url, String formBody, int connectMs, int readMs,
                               long deadlineMs, AtomicReference<HttpURLConnection> connRef) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        if (connRef != null) connRef.set(c);
        try {
            c.setConnectTimeout(connectMs); c.setReadTimeout(readMs);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            byte[] body = formBody.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(body.length);
            OutputStream os = c.getOutputStream();
            os.write(body); os.close();
            int code = c.getResponseCode();
            if (code >= 400) {
                long retryAfter = -1;
                try {
                    String ra = c.getHeaderField("Retry-After");
                    if (ra != null) retryAfter = Long.parseLong(ra.trim());
                } catch (Exception ignored) {}
                drainQuiet(c.getErrorStream());
                String hint = code == 429 ? " 请求太频繁" : code == 503 ? " 服务忙" : "";
                throw new HttpError(code, retryAfter, "HTTP " + code + hint);
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[16384]; int n;
            while ((n = in.read(buf)) > 0) {
                o.write(buf, 0, n);
                if (o.size() > MAX_RESPONSE_BYTES)
                    throw new HttpError(413, -1, "区域数据过大");
                if (System.currentTimeMillis() > deadlineMs)
                    throw new Exception("加载超时");
                if (Thread.currentThread().isInterrupted()) throw new Exception("已取消");
            }
            return new String(o.toByteArray(), "UTF-8");
        } finally {
            if (connRef != null) connRef.compareAndSet(c, null);
            try { c.disconnect(); } catch (Exception ignored) {}
        }
    }

    static void drainQuiet(InputStream in) {
        if (in == null) return;
        try {
            byte[] buf = new byte[4096]; int total = 0, n;
            while ((n = in.read(buf)) > 0 && (total += n) < 65536) { /* 读掉错误体便于连接复用 */ }
            in.close();
        } catch (Exception ignored) {}
    }

    static String readResponse(HttpURLConnection c, int maxBytes) throws Exception {
        int code = c.getResponseCode();
        InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[16384]; int n;
        if (in != null) while ((n = in.read(buf)) > 0) {
            o.write(buf, 0, n);
            if (o.size() > maxBytes) throw new Exception("响应过大");
        }
        if (code >= 400) throw new Exception("HTTP " + code);
        return new String(o.toByteArray(), "UTF-8");
    }
}
