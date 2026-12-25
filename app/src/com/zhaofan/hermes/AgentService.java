package com.zhaofan.hermes;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;

/** 无障碍全控服务：屏幕理解（读控件树文本）+ 跨 App 操作（点按/滑动/返回/主页）。
 *  需先生在系统设置手动开启「景兆」无障碍服务，App 内有引导。 */
public class AgentService extends AccessibilityService {
    public static AgentService instance = null;

    protected void onServiceConnected() { instance = this; }
    public void onAccessibilityEvent(AccessibilityEvent e) {}
    public void onInterrupt() {}
    public boolean onUnbind(android.content.Intent i) { instance = null; return super.onUnbind(i); }
    public void onDestroy() { if (instance == this) instance = null; super.onDestroy(); }

    public String screenText() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return "";
        List<String> out = new ArrayList<>();
        collect(root, out, 0);
        StringBuilder sb = new StringBuilder();
        for (String s : out) { if (sb.length() > 3000) break; sb.append(s).append("\n"); }
        return sb.toString().trim();
    }

    private void collect(AccessibilityNodeInfo n, List<String> out, int depth) {
        if (n == null || depth > 40 || out.size() > 200) return;
        CharSequence t = n.getText();
        if (t == null || t.length() == 0) t = n.getContentDescription();
        if (t != null && t.length() > 0) {
            String s = t.toString().trim();
            if (!s.isEmpty() && !out.contains(s)) out.add(s);
        }
        for (int i = 0; i < n.getChildCount(); i++) collect(n.getChild(i), out, depth + 1);
    }

    public boolean clickText(String target) {
        if (target == null || target.trim().isEmpty()) return false;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return false;
        List<AccessibilityNodeInfo> nodes = root.findAccessibilityNodeInfosByText(target);
        if (nodes == null || nodes.isEmpty()) return false;
        // findAccessibilityNodeInfosByText 是包含匹配：「搜索」会先命中「搜索历史」。
        // 先只试文字完全一致的节点，没有再退到包含匹配，免得点错。
        List<AccessibilityNodeInfo> exact = new ArrayList<>();
        for (AccessibilityNodeInfo n : nodes) {
            CharSequence t = n.getText();
            if (t == null) t = n.getContentDescription();
            if (t != null && target.equals(t.toString().trim())) exact.add(n);
        }
        if (tryClick(exact)) return true;
        return tryClick(nodes);
    }

    private boolean tryClick(List<AccessibilityNodeInfo> nodes) {
        for (AccessibilityNodeInfo n : nodes) {
            if (!n.isVisibleToUser()) continue;
            AccessibilityNodeInfo cur = n;
            while (cur != null) {
                if (cur.isClickable() && cur.isEnabled()
                        && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
                cur = cur.getParent();
            }
            android.graphics.Rect r = new android.graphics.Rect();
            n.getBoundsInScreen(r);
            if (r.width() > 0 && r.height() > 0 && r.left >= 0 && r.top >= 0
                    && tap(r.centerX(), r.centerY())) return true;
        }
        return false;
    }

    public boolean tap(float x, float y) {
        Path p = new Path(); p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(p, 0, 80)).build();
        return dispatchGesture(g, null, null);
    }

    public boolean swipe(float x1, float y1, float x2, float y2) {
        Path p = new Path(); p.moveTo(x1, y1); p.lineTo(x2, y2);
        GestureDescription g = new GestureDescription.Builder()
            .addStroke(new GestureDescription.StrokeDescription(p, 0, 350)).build();
        return dispatchGesture(g, null, null);
    }

    public boolean scroll(boolean down) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float cx = dm.widthPixels / 2f;
        return down ? swipe(cx, dm.heightPixels * 0.75f, cx, dm.heightPixels * 0.3f)
                    : swipe(cx, dm.heightPixels * 0.3f, cx, dm.heightPixels * 0.75f);
    }

    public boolean back() { return performGlobalAction(GLOBAL_ACTION_BACK); }
    public boolean home() { return performGlobalAction(GLOBAL_ACTION_HOME); }
    public boolean recents() { return performGlobalAction(GLOBAL_ACTION_RECENTS); }
}
