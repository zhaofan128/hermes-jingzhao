package com.zhaofan.hermes;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.DownloadListener;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

// 景兆 卡片化 HUD（红色赛博粒子风，与 MainActivity 色板统一）：功能结果在 App 内以卡片呈现，不跳第三方。
//   show()    结果卡片（天气/新闻/行程/账单/日程等纯文本结果）
//   showWeb() App 内 WebView 卡片打开网页（搜索结果/新闻原文），拦截一切外跳 scheme
//   card()    可复用的 HUD 卡片组件（卡片墙/列表行都用它）
//   menu()    功能卡片墙入口，点卡片在 App 内打开对应功能
// 依赖同包 MainActivity 的 hud()/hudShow()/btn()/tv()/dp()/h/sp 与 Lane1-5 现有入口；
// 地图/音乐分别调用 Nav.open(MainActivity,String) / Music.open(MainActivity)（其他 lane 新建）。
public class Cards {

    // ================= 入场动画 (Lane5) =================
    // 卡片 stagger 入场: 淡入+上移+微缩回弹, 每张错开45ms; 省电/减动效(a.reducedMotion)直接呈现
    static void prepareEnter(MainActivity a, View v) {
        if (a.reducedMotion()) return;
        v.setAlpha(0f); v.setTranslationY(a.dp(18)); v.setScaleX(0.96f); v.setScaleY(0.96f);
    }
    static void playEnter(MainActivity a, View v, int idx) {
        if (a.reducedMotion()) { v.setAlpha(1f); v.setTranslationY(0f); return; }
        v.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setStartDelay(Math.min(idx, 12) * 45L).setDuration(320)
                .setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();
    }
    static void enter(MainActivity a, View v, int idx) {
        prepareEnter(a, v);
        v.post(() -> playEnter(a, v, idx));
    }

    // ================= 结果卡片 =================

    /** 深色 HUD 卡片 dialog：标题 + 正文滚动（可选中复制）+ 知道了。任意线程可调。 */
    public static void show(final MainActivity a, final String title, final String body) {
        if (a == null) return;
        runOnUi(a, () -> {
            final String t = (title == null || title.trim().isEmpty()) ? "景兆" : title.trim();
            final String text = body == null ? "" : body;
            boolean empty = text.trim().isEmpty();
            TextView tv = a.tv(empty ? "先生，这里暂时没有内容。\n有需要您喊我，我马上给您补上。" : text,
                    15, empty ? MainActivity.HUD_DIM
                            : (a.lightMode == 1 ? MainActivity.HUD_TEXT : MainActivity.HUD_SUB));
            tv.setLineSpacing(a.dp(3), 1.32f);
            tv.setTextIsSelectable(true);
            tv.setPadding(a.dp(20), a.dp(12), a.dp(20), a.dp(16));
            ScrollView sv = new ScrollView(a);
            sv.setBackgroundColor(0);
            sv.setVerticalFadingEdgeEnabled(true);
            sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            sv.addView(tv);
            AlertDialog.Builder b = a.hud(t).setView(sv)
                    .setPositiveButton("知道了", null)
                    .setNeutralButton("复制", (d, w) -> copy(a, text));
            prepareEnter(a, sv);
            // 长正文给固定高度让 ScrollView 真正滚动，短正文自适应不占满屏
            if (text.length() > 420) a.hudShow(b, 0.94f, 0.85f);
            else a.hudShow(b);
            sv.post(() -> playEnter(a, sv, 0));
        });
    }

    // ================= App 内网页卡片 =================

    /**
     * App 内 WebView 卡片打开网页，不跳浏览器：HUD 顶栏（返回/标题/刷新/关闭）+ 进度条。
     * http/https 在卡片内导航；intent://、market:、微信/支付宝等 App scheme、tel:/mailto:
     * 等一切外跳一律拦下并提示，留在景兆内。下载同样拦下（不唤起系统下载器）。
     */
    public static void showWeb(final MainActivity a, final String title, final String url) {
        if (a == null) return;
        runOnUi(a, () -> {
            String u = url == null ? "" : url.trim();
            if (u.isEmpty()) { show(a, title, "先生，这条没有链接，我打不开。"); return; }
            String scheme = Uri.parse(u).getScheme();
            if (scheme == null) { u = "https://" + u; scheme = "https"; }
            if (!scheme.equalsIgnoreCase("http") && !scheme.equalsIgnoreCase("https")) {
                // orpheus://、intent:// 等第三方 App 深链：不跳出，说明白
                show(a, title, "先生，这个链接要跳到其他应用（" + scheme + "://…），"
                        + "我按您的规矩拦下了，留在景兆里。\n\n" + u);
                return;
            }

            LinearLayout root = new LinearLayout(a);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(MainActivity.HUD_BG);

            // ---- HUD 顶栏：返回 | 标题+域名 | 刷新 | 关闭 ----
            LinearLayout bar = new LinearLayout(a);
            bar.setOrientation(LinearLayout.HORIZONTAL);
            bar.setGravity(Gravity.CENTER_VERTICAL);
            bar.setPadding(a.dp(10), a.dp(10), a.dp(10), a.dp(8));

            final Button backBtn = topBtn(a, "‹ 返回");
            LinearLayout titleBox = new LinearLayout(a);
            titleBox.setOrientation(LinearLayout.VERTICAL);
            titleBox.setPadding(a.dp(8), 0, a.dp(8), 0);
            final TextView titleTv = a.tv(
                    (title == null || title.trim().isEmpty()) ? "网页" : title.trim(),
                    15, MainActivity.HUD_TEXT);
            titleTv.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            titleTv.setLetterSpacing(0.01f);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            final TextView hostTv = a.tv("加载中 · " + hostOf(u), 11, MainActivity.HUD_HINT);
            hostTv.setLetterSpacing(0.03f);
            hostTv.setPadding(0, a.dp(2), 0, 0);
            hostTv.setSingleLine(true);
            hostTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            titleBox.addView(titleTv);
            titleBox.addView(hostTv);
            Button reloadBtn = topBtn(a, "刷新");
            Button closeBtn = topBtn(a, "关闭");

            // 顶栏按钮间隔拉开, 关闭与刷新之间留10dp, 单手误触不误关
            LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(-2, -2);
            backLp.rightMargin = a.dp(6);
            bar.addView(backBtn, backLp);
            bar.addView(titleBox, new LinearLayout.LayoutParams(0, -2, 1));
            LinearLayout.LayoutParams reloadLp = new LinearLayout.LayoutParams(-2, -2);
            reloadLp.leftMargin = a.dp(6); reloadLp.rightMargin = a.dp(10);
            bar.addView(reloadBtn, reloadLp);
            closeBtn.setMinWidth(a.dp(56)); closeBtn.setMinimumWidth(a.dp(56));
            bar.addView(closeBtn);
            root.addView(bar);

            final ProgressBar progress = new ProgressBar(a, null,
                    android.R.attr.progressBarStyleHorizontal);
            progress.setMax(100);
            progress.setProgressTintList(
                    android.content.res.ColorStateList.valueOf(MainActivity.HUD_CYAN));
            progress.setProgressBackgroundTintList(
                    android.content.res.ColorStateList.valueOf(0x33FF3B2A));
            root.addView(progress, new LinearLayout.LayoutParams(-1, a.dp(2)));

            // ---- WebView ----
            final WebView web = new WebView(a);
            web.setBackgroundColor(MainActivity.HUD_BG);
            web.setOverScrollMode(android.view.View.OVER_SCROLL_NEVER);
            web.setVerticalScrollBarEnabled(false); web.setHorizontalScrollBarEnabled(false);
            WebSettings ws = web.getSettings();
            ws.setJavaScriptEnabled(true);
            ws.setDomStorageEnabled(true);
            ws.setLoadWithOverviewMode(true);
            ws.setUseWideViewPort(true);
            ws.setBuiltInZoomControls(true);
            ws.setDisplayZoomControls(false);
            ws.setSupportMultipleWindows(false); // target=_blank 也留在本卡片
            ws.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
            ws.setUserAgentString(ws.getUserAgentString() + " Jingzhao/1.9");

            web.setWebChromeClient(new WebChromeClient() {
                @Override public void onProgressChanged(WebView v, int p) {
                    progress.setProgress(p);
                    progress.setVisibility(p >= 100 ? View.GONE : View.VISIBLE);
                }
            });
            web.setWebViewClient(new WebViewClient() {
                @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                    return intercept(a, req.getUrl());
                }
                @SuppressWarnings("deprecation")
                @Override public boolean shouldOverrideUrlLoading(WebView v, String link) {
                    return intercept(a, Uri.parse(link));
                }
                @Override public void onPageStarted(WebView v, String link,
                        android.graphics.Bitmap favicon) {
                    progress.setVisibility(View.VISIBLE);
                    hostTv.setText("加载中 · " + hostOf(link));
                }
                @Override public void onPageFinished(WebView v, String link) {
                    progress.setVisibility(View.GONE);
                    hostTv.setText(hostOf(link));
                }
                @Override public void doUpdateVisitedHistory(WebView v, String link, boolean reload) {
                    super.doUpdateVisitedHistory(v, link, reload);
                    backBtn.setEnabled(v.canGoBack());
                    backBtn.setAlpha(v.canGoBack() ? 1f : 0.4f);
                    hostTv.setText(hostOf(link));
                }
                @Override public void onReceivedError(WebView v, WebResourceRequest req,
                                                      WebResourceError err) {
                    if (req.isForMainFrame()) {
                        progress.setVisibility(View.GONE);
                        hostTv.setText("加载失败 · 点刷新重试，或先关闭");
                        Toast.makeText(a, "先生，这页没加载出来：" + err.getDescription()
                                + "。点刷新再试，或先关闭。", Toast.LENGTH_LONG).show();
                    }
                }
                @Override public void onReceivedSslError(WebView v, SslErrorHandler handler,
                                                         android.net.http.SslError err) {
                    handler.cancel(); // 不静默放行坏证书
                    Toast.makeText(a, "先生，这页证书有问题，我没打开，安全要紧。",
                            Toast.LENGTH_LONG).show();
                }
            });
            web.setDownloadListener(new DownloadListener() {
                @Override public void onDownloadStart(String dl, String ua, String cd,
                                                      String mime, long len) {
                    Toast.makeText(a, "先生，下载我拦下了，留在景兆里看就好。",
                            Toast.LENGTH_SHORT).show();
                }
            });
            root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));

            if (!a.reducedMotion()) root.setAlpha(0f);
            final AlertDialog dlg = a.hudShow(a.hud("").setView(root), 0.97f, 0.94f);
            if (!a.reducedMotion()) root.animate().alpha(1f).setDuration(280).start();
            // hud() 的标题栏与自绘顶栏重复，藏掉系统标题行
            TextView sysTitle = (TextView) dlg.findViewById(android.R.id.title);
            if (sysTitle != null) {
                sysTitle.setVisibility(View.GONE);
                ViewGroup parent = (ViewGroup) sysTitle.getParent();
                if (parent != null) parent.setVisibility(View.GONE);
            }

            backBtn.setEnabled(false);
            backBtn.setAlpha(0.4f);
            backBtn.setOnClickListener(v -> { if (web.canGoBack()) web.goBack(); });
            reloadBtn.setOnClickListener(v -> web.reload());
            closeBtn.setOnClickListener(v -> dlg.dismiss());
            // 系统返回键：先退网页历史，退无可退再关卡片
            dlg.setOnKeyListener((d, keyCode, event) -> {
                if (keyCode == KeyEvent.KEYCODE_BACK
                        && event.getAction() == KeyEvent.ACTION_UP && web.canGoBack()) {
                    web.goBack();
                    return true;
                }
                return false;
            });
            dlg.setOnDismissListener(d -> {
                try {
                    web.stopLoading();
                    ViewGroup parent = (ViewGroup) web.getParent();
                    if (parent != null) parent.removeView(web);
                    web.destroy();
                } catch (Exception ignored) {}
            });

            web.loadUrl(u);
        });
    }

    /** true=拦下（外跳 scheme）；false=http/https 放行在卡片内打开。 */
    private static boolean intercept(MainActivity a, Uri uri) {
        String scheme = uri == null ? null : uri.getScheme();
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)
                || "about".equalsIgnoreCase(scheme) || "data".equalsIgnoreCase(scheme)
                || "blob".equalsIgnoreCase(scheme)) return false;
        Toast.makeText(a, "先生，这个链接想跳到其他应用，我拦下了，留在景兆里。",
                Toast.LENGTH_SHORT).show();
        return true;
    }

    private static String hostOf(String url) {
        try {
            String host = Uri.parse(url).getHost();
            return host == null ? url : host;
        } catch (Exception e) { return url == null ? "" : url; }
    }

    private static Button topBtn(MainActivity a, String text) {
        Button b = a.btn(text);
        b.setTextSize(13);
        b.setMinHeight(a.dp(48)); // 单手可达下限, 原40dp易误触
        b.setMinimumHeight(a.dp(48));
        b.setMinWidth(a.dp(48));
        b.setMinimumWidth(a.dp(48));
        b.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
        return b;
    }

    // ================= 卡片组件 =================

    /**
     * 一张 HUD 卡片：左侧红色光条 + 标题 + 正文（可空）+ 右侧箭头。深红玻璃底、圆角、红边，
     * 按下有高亮。调用方自行 setOnClickListener / 设 LayoutParams 后 addView。
     */
    public static LinearLayout card(MainActivity a, String title, String body) {
        LinearLayout root = new LinearLayout(a);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(a.dp(16), a.dp(14), a.dp(12), a.dp(14));
        root.setBackground(cardBg(a));
        root.setClickable(true);
        root.setFocusable(true);
        root.setMinimumHeight(a.dp(76));
        a.pressFeedback(root);

        View accent = new View(a);
        GradientDrawable ag = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{MainActivity.HUD_EMBER, MainActivity.HUD_CYAN, MainActivity.HUD_DEEP});
        ag.setCornerRadius(a.dp(2));
        accent.setBackground(ag);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(a.dp(4), -1);
        alp.rightMargin = a.dp(12);
        root.addView(accent, alp);

        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = a.tv((title == null || title.trim().isEmpty()) ? "景兆" : title.trim(),
                15, MainActivity.HUD_TEXT);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        t.setLetterSpacing(0.01f);
        texts.addView(t);
        if (body != null && !body.trim().isEmpty()) {
            TextView b = a.tv(body.trim(), 13,
                    a.lightMode == 1 ? MainActivity.HUD_SUB : MainActivity.HUD_DIM);
            b.setTextSize(12.5f);
            b.setLineSpacing(a.dp(2), 1.28f);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
            blp.topMargin = a.dp(4);
            texts.addView(b, blp);
        }
        root.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));

        TextView chevron = a.tv("›", 20, MainActivity.HUD_CYAN);
        chevron.setAlpha(0.75f);
        chevron.setPadding(a.dp(6), 0, a.dp(2), 0);
        root.addView(chevron);
        return root;
    }

    private static StateListDrawable cardBg(MainActivity a) {
        boolean bright = a.lightMode == 1; // 强光: 全不透明底+粗亮描边, 不被环境光吃掉
        GradientDrawable normal = a.grad(bright ? 0xFF3A0B07 : 0xE62E0806,
                bright ? 0xFF200606 : 0xE61A0404, 16);
        normal.setStroke(Math.max(1, a.dp(bright ? 2 : 1)), bright ? 0xCCFF6A4D : 0x55FF3B2A);
        GradientDrawable pressed = a.grad(0xF04A0D08, 0xF02A0706, 16);
        pressed.setStroke(Math.max(1, a.dp(1)), 0xCCFF6A4D);
        StateListDrawable st = new StateListDrawable();
        st.addState(new int[]{android.R.attr.state_pressed}, pressed);
        st.addState(new int[]{android.R.attr.state_focused}, pressed);
        st.addState(new int[]{}, normal);
        return st;
    }

    // ================= 功能卡片墙 =================

    /**
     * 功能卡片墙（两列网格，可滚动）：点卡片在 App 内打开对应功能，不跳第三方。
     * 天气/账单/日程/购物走 Lane1 现有 dialog 入口，新闻/搜索/文件/计划走 Lane5，
     * 行程走 MainActivity.tripDialog，学习/娱乐/手机走 Lane2/3/4 菜单，
     * 音乐 Music.open(a)，地图先问去向再 Nav.open(a, 去向)。
     */
    public static void menu(final MainActivity a) {
        if (a == null) return;
        runOnUi(a, () -> {
            // {标题, 说明}，顺序即墙面顺序；动作在 action() 里按下标分发
            final String[][] defs = {
                    {"天气卡", "今日与未来三天"},
                    {"新闻卡", "今日简报，原文 App 内读"},
                    {"行程卡", "规划路线与站点"},
                    {"音乐卡", "App 内选歌播放"},
                    {"地图卡", "查地点，规划去向"},
                    {"账单卡", "本月收支汇总"},
                    {"日程卡", "查看与添加日程"},
                    {"搜索卡", "网页搜索，结果 App 内开"},
                    {"购物卡", "清单勾选"},
                    {"学习卡", "翻译 · 查词 · 识字 · 计算"},
                    {"娱乐卡", "笑话 · 游戏 · 壁纸"},
                    {"手机卡", "使用时长 · 缓存 · 勿扰 · 亮度"},
                    {"文件卡", "我的文件与预览"},
                    {"计划卡", "目标拆步与进度"},
            };
            LinearLayout grid = new LinearLayout(a);
            grid.setOrientation(LinearLayout.VERTICAL);
            grid.setPadding(a.dp(14), a.dp(4), a.dp(14), a.dp(12));
            TextView hint = a.tv("点一张卡，功能都在景兆里打开，不跳其他应用。", 13,
                    a.lightMode == 1 ? MainActivity.HUD_DIM : MainActivity.HUD_HINT);
            hint.setTextSize(12.5f);
            hint.setPadding(a.dp(4), a.dp(2), a.dp(4), a.dp(8));
            grid.addView(hint);
            final AlertDialog[] holder = new AlertDialog[1];
            final boolean[] clicked = {false}; // 连点防护: 只认第一下
            final java.util.ArrayList<View> cardViews = new java.util.ArrayList<>();
            for (int i = 0; i < defs.length; i += 2) {
                LinearLayout row = new LinearLayout(a);
                row.setOrientation(LinearLayout.HORIZONTAL);
                for (int j = i; j < Math.min(i + 2, defs.length); j++) {
                    final int idx = j;
                    LinearLayout c = card(a, defs[j][0], defs[j][1]);
                    c.setMinimumHeight(a.dp(86));
                    c.setContentDescription(defs[j][0]);
                    prepareEnter(a, c);
                    cardViews.add(c);
                    c.setOnClickListener(v -> {
                        if (clicked[0]) return;
                        clicked[0] = true; v.setEnabled(false);
                        if (holder[0] != null) holder[0].dismiss();
                        action(a, idx);
                    });
                    LinearLayout.LayoutParams lp =
                            new LinearLayout.LayoutParams(0, -2, 1);
                    lp.leftMargin = a.dp(5);
                    lp.rightMargin = a.dp(5);
                    lp.topMargin = a.dp(5);
                    lp.bottomMargin = a.dp(5);
                    row.addView(c, lp);
                }
                if (i + 1 >= defs.length) { // 奇数个时右半边留空占位
                    View spacer = new View(a);
                    LinearLayout.LayoutParams lp =
                            new LinearLayout.LayoutParams(0, -2, 1);
                    lp.leftMargin = a.dp(4);
                    lp.rightMargin = a.dp(4);
                    row.addView(spacer, lp);
                }
                grid.addView(row);
            }
            ScrollView sv = new ScrollView(a);
            sv.setBackgroundColor(0);
            sv.setVerticalFadingEdgeEnabled(true);
            sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            sv.addView(grid);
            holder[0] = a.hudShow(a.hud("功能卡片").setView(sv)
                    .setNegativeButton("关闭", null), 0.96f, 0.9f);
            // 卡片墙 stagger 入场: 按墙面顺序逐张落位
            grid.post(() -> {
                for (int i = 0; i < cardViews.size(); i++) playEnter(a, cardViews.get(i), i);
            });
        });
    }

    private static void action(final MainActivity a, int idx) {
        switch (idx) {
            case 0: Lane1.weather(a, a.sp.getString("city", "南昌"), true); break;
            case 1: Lane5.news(a); break;
            case 2: a.tripDialog(); break;
            case 3: Music.open(a); break;
            case 4: mapPrompt(a); break;
            case 5: Lane1.ledgerDialog(a); break;
            case 6: Lane1.scheduleDialog(a); break;
            case 7: Lane5.searchDialog(a); break;
            case 8: Lane1.shoppingDialog(a); break;
            case 9: Lane2.menu(a); break;
            case 10: Lane3.menu(a); break;
            case 11: Lane4.menu(a); break;
            case 12: Lane5.files(a); break;
            case 13: Lane5.showProgress(a, true); break;
            default: break;
        }
    }

    /** 地图卡：先在 App 内问去向，再把目的地交给 Nav（App 内地图）。 */
    private static void mapPrompt(final MainActivity a) {
        final EditText e = a.hudEdit("去哪儿，如：南昌西站 / 秋水广场");
        a.hudShow(a.hud("地图").setView(a.hudWrap(e))
                .setPositiveButton("打开地图", (d, w) -> {
                    String dest = e.getText().toString().trim();
                    final String target = dest.isEmpty() ? a.sp.getString("city", "南昌") : dest;
                    a.openNavTransition(() -> Nav.open(a, target)); // 环粒子拆散->地图粒子重组
                })
                .setNegativeButton("取消", null));
    }

    // ================= 小工具 =================

    private static void runOnUi(MainActivity a, Runnable r) {
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else a.h.post(r);
    }

    private static void copy(MainActivity a, String text) {
        try {
            ClipboardManager cm =
                    (ClipboardManager) a.getSystemService(MainActivity.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("景兆", text));
            Toast.makeText(a, "已复制，先生。", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(a, "复制失败，先生。", Toast.LENGTH_SHORT).show();
        }
    }
}
