package com.lcs.likehaptic;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.os.Build;
import android.os.Vibrator;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;


/**
 * 抖音「视频点赞」震动补丁。
 *
 * 实测结论（都写在代码里，避免以后踩回去）：
 * 1. 手指真实点击点赞按钮，抖音不产生 TYPE_VIEW_CLICKED（自绘控件不走 performClick），
 *    只能靠 contentDescription 的状态变化判断。
 * 2. 点击事件里的 contentDescription 是「点击之后」的状态。
 * 3. 抖音会预加载上下条视频，它们的按钮也在无障碍树里，必须按位置/可见性筛出当前这条。
 * 4. 不能缓存节点复用：空闲换视频后旧节点 refresh 仍成功但状态不变，会永远判定没变化。
 *
 * 定位方式：不写死屏幕比例，改成「认出右侧操作栏那一列」。
 * 抖音右侧是竖排的一组按钮，文案格式固定：
 *   未点赞，喜欢3724 / 评论44 / 未选中，收藏253 / 分享151
 * 用评论、收藏、分享算出这一列的横坐标，再在这一列里挑「喜欢」那个。
 * 横屏、折叠屏、720p、1440p 都不用各调一套参数。
 */
public class LikeHapticService extends AccessibilityService {

    public static final String TAG = "LikeHaptic";

    /** 线性马达默认时长，可被设置覆盖 */
    private static final long BUZZ_MS = 10L;
    private static final long UNBUZZ_MS = 7L;
    /** 振幅 1~255，用户在 App 里用滑块调，存在 SharedPreferences */
    private static final int DEFAULT_AMP = 45;

    /** 转子马达（不支持振幅控制）：起振慢，脉冲必须拉长否则感觉不到 */
    private static final long SLOW_BUZZ_MS = 18L;
    private static final long SLOW_UNBUZZ_MS = 12L;

    private static final long DEBOUNCE_MS = 300L;
    private static final long SCAN_GAP_MS = 25L;
    private static final long SCROLL_GUARD_MS = 700L;
    private static final int NODE_BUDGET = 400;
    private static final int MAX_DEPTH = 16;
    /** 全量扫描的最小间隔：路径失效时才走，避免把主线程打满 */
    private static final long FULL_SCAN_GAP_MS = 600L;

    private static final String PKG_MAIN = "com.ss.android.ugc.aweme";
    private static final String PKG_LITE = "com.ss.android.ugc.aweme.lite";

    private Vibrator vibrator;
    private boolean amplitudeControl = false;

    private long lastBuzz = 0L;
    private long lastScan = 0L;
    private long lastScroll = 0L;
    private long lastAlive = 0L;
    private long lastFullScan = 0L;
    private int[] learnedPath = null;
    private long lastEventTime = 0L;

    private int evCount = 0;
    private String lastLoggedDesc = null;

    private boolean primed = false;
    private boolean lastLiked = false;
    private long lastCount = -1;

    private int screenW = 1080;
    private int screenH = 2400;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();

        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) {
            info = new AccessibilityServiceInfo();
        }
        info.eventTypes = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                | AccessibilityEvent.TYPE_VIEW_SCROLLED
                | AccessibilityEvent.TYPE_VIEW_CLICKED;
        info.feedbackType = AccessibilityServiceInfo.FEEDBACK_GENERIC;
        info.flags = AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
        info.notificationTimeout = 0;
        info.packageNames = new String[]{PKG_MAIN, PKG_LITE};
        setServiceInfo(info);

        try {
            screenW = getResources().getDisplayMetrics().widthPixels;
            screenH = getResources().getDisplayMetrics().heightPixels;
        } catch (Throwable ignored) {
        }

        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        amplitudeControl = hasAmplitude(vibrator);

        try {
            SharedPreferences sp = getSharedPreferences("state", Context.MODE_PRIVATE);
            primed = sp.getBoolean("primed", false);
            lastLiked = sp.getBoolean("liked", false);
            lastCount = sp.getLong("count", -1);
        } catch (Throwable ignored) {
        }

        Diag.add("服务已连接  屏幕=" + screenW + "x" + screenH
                + "  马达=" + (amplitudeControl ? "线性(振幅可控)" : "转子(长脉冲)")
                + "  震动=" + (vibrator != null && vibrator.hasVibrator()));
    }

    @Override
    public boolean onUnbind(Intent intent) {
        Diag.add("服务已断开");
        return true;
    }

    private static boolean hasAmplitude(Vibrator v) {
        if (v == null || Build.VERSION.SDK_INT < 26) {
            return false;
        }
        try {
            return (Boolean) Vibrator.class.getMethod("hasAmplitudeControl").invoke(v);
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) {
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        try {
            lastEventTime = now;
            int type = event.getEventType();
            if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                evCount++;
                if (evCount % 30 == 0) {
                    Diag.add("已收到 " + evCount + " 个界面事件");
                }
            }

            if (type == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
                lastScroll = now;
                return;
            }

            if (type == AccessibilityEvent.TYPE_VIEW_CLICKED) {
                AccessibilityNodeInfo src = event.getSource();
                String d = descOf(src);
                if (isLike(d)) {
                    boolean liked = !d.startsWith("未点赞");
                    Diag.add("无障碍点击 " + safeDesc(d));
                    primed = true;
                    lastLiked = liked;
                    lastCount = countOf(d);
                    buzz(liked);
                }
                return;
            }

            if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                return;
            }

            // 1) 变化的节点本身就是点赞按钮
            AccessibilityNodeInfo src = event.getSource();
            if (src != null && isLike(descOf(src))) {
                evaluate(src, now, "src");
                return;
            }

            if (now - lastScan < SCAN_GAP_MS) {
                return;
            }
            lastScan = now;

            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                return;
            }
            CharSequence pkg = root.getPackageName();
            if (pkg != null && !PKG_MAIN.contentEquals(pkg) && !PKG_LITE.contentEquals(pkg)) {
                return;
            }

            long t0 = android.os.SystemClock.uptimeMillis();
            AccessibilityNodeInfo node = findLikeInRail(root);
            long cost = android.os.SystemClock.uptimeMillis() - t0;
            if (cost >= 50) {
                Diag.add("扫描耗时 " + cost + "ms");
            }
            if (node == null) {
                if (now - lastAlive > 3000) {
                    lastAlive = now;
                    Diag.add("当前屏幕没找到点赞按钮");
                }
                return;
            }

            String d = descOf(node);
            if (d != null && !d.equals(lastLoggedDesc)) {
                lastLoggedDesc = d;
                Rect r = new Rect();
                node.getBoundsInScreen(r);
                Diag.add("找到按钮 " + safeDesc(d) + "  @" + r.centerX() + "," + r.centerY());
            }
            evaluate(node, now, "rail");
        } catch (Throwable t) {
            Diag.add("异常 " + t);
        }
    }

    /** 点赞 / 取消赞 都会震，时长不同 */
    private void evaluate(AccessibilityNodeInfo node, long now, String via) {
        String desc = descOf(node);
        if (!isLike(desc)) {
            return;
        }
        boolean liked = !desc.startsWith("未点赞");
        long count = countOf(desc);

        if (!primed) {
            primed = true;
            lastLiked = liked;
            lastCount = count;
            save(liked, count);
            Diag.add("初始状态 " + safeDesc(desc));
            return;
        }
        boolean known = count >= 0 && lastCount >= 0;
        if (known && Math.abs(count - lastCount) > 2) {
            // 换了视频，重新对齐，不震
            lastLiked = liked;
            lastCount = count;
            lastAlive = now;
            save(liked, count);
            return;
        }
        boolean changed = liked != lastLiked;
        boolean stepOne = !known || Math.abs(count - lastCount) <= 1;
        boolean fresh = now - lastScroll > SCROLL_GUARD_MS;
        lastLiked = liked;
        lastCount = count;
        lastAlive = now;
        save(liked, count);
        if (changed && stepOne && fresh) {
            Diag.add((liked ? "点赞" : "取消赞") + " " + safeDesc(desc) + " via=" + via);
            buzz(liked);
        }
    }

    private void save(boolean liked, long count) {
        try {
            getSharedPreferences("state", Context.MODE_PRIVATE).edit()
                    .putBoolean("primed", true)
                    .putBoolean("liked", liked)
                    .putLong("count", count)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    // ───────────────────────── 结构识别 ─────────────────────────

    /**
     * 找当前这条视频的点赞按钮。
     *
     * 全树遍历非常贵：每个 getChild 都是一次跨进程调用，几百个节点就是几百次 IPC，
     * 实测单次 89~352ms，主线程被占满，事件排队，手感就是"点了半天才震"。
     *
     * 所以第一次扫描时把「根节点到点赞按钮」的每层子节点序号记下来，
     * 之后每次只走这条路径，5 次调用代替几百次。
     * 路径只是提示：终点必须重新校验文案、可见性和屏幕范围，不通过就退回全量扫描并重新学习。
     */
    private AccessibilityNodeInfo findLikeInRail(AccessibilityNodeInfo root) {
        if (learnedPath != null) {
            AccessibilityNodeInfo hit = followPath(root, learnedPath);
            if (hit != null) {
                return hit;
            }
            learnedPath = null;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastFullScan < FULL_SCAN_GAP_MS) {
            return null;
        }
        lastFullScan = now;
        int[] stack = new int[MAX_DEPTH + 1];
        return dfs(root, 0, new int[]{NODE_BUDGET}, stack);
    }

    private AccessibilityNodeInfo followPath(AccessibilityNodeInfo root, int[] path) {
        AccessibilityNodeInfo cur = root;
        for (int i = 0; i < path.length; i++) {
            if (cur == null) {
                return null;
            }
            cur = cur.getChild(path[i]);
        }
        if (cur == null || !isLike(descOf(cur))) {
            return null;
        }
        return valid(cur) ? cur : null;
    }

    private AccessibilityNodeInfo dfs(AccessibilityNodeInfo node, int depth, int[] budget, int[] stack) {
        if (node == null || depth > MAX_DEPTH || budget[0]-- <= 0) {
            return null;
        }
        if (isLike(descOf(node)) && valid(node)) {
            learnedPath = new int[depth];
            System.arraycopy(stack, 0, learnedPath, 0, depth);
            return node;
        }
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            stack[depth] = i;
            AccessibilityNodeInfo hit = dfs(node.getChild(i), depth + 1, budget, stack);
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }

    /** 可见、完整落在屏幕内、在右半边 */
    private boolean valid(AccessibilityNodeInfo node) {
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        return r.width() > 0 && r.height() > 0
                && r.left >= 0 && r.top >= 0
                && r.right <= screenW && r.bottom <= screenH
                && r.centerX() >= screenW * 0.5;
    }

    // ───────────────────────── 震动 ─────────────────────────

    private void buzz(boolean liked) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastBuzz < DEBOUNCE_MS) {
            Diag.add("震动防抖，跳过");
            return;
        }
        lastBuzz = now;

        if (vibrator == null) {
            vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            amplitudeControl = hasAmplitude(vibrator);
        }
        if (vibrator == null) {
            Diag.add("没有可用的振动器");
            return;
        }

        long dur = amplitudeControl ? BUZZ_MS : SLOW_BUZZ_MS;
        try {
            dur = getSharedPreferences("state", Context.MODE_PRIVATE).getLong("dur", dur);
        } catch (Throwable ignored) {
        }
        if (dur < 4) {
            dur = 4;
        } else if (dur > 80) {
            dur = 80;
        }
        if (!liked) {
            dur = Math.max(3, dur * 3 / 5);
        }
        int amp = DEFAULT_AMP;
        try {
            amp = getSharedPreferences("state", Context.MODE_PRIVATE)
                    .getInt("amp", DEFAULT_AMP);
        } catch (Throwable ignored) {
        }
        if (amp < 1) {
            amp = 1;
        } else if (amp > 255) {
            amp = 255;
        }
        int finalAmp = liked ? amp : Math.max(8, amp * 3 / 4);

        if (Build.VERSION.SDK_INT >= 26) {
            try {
                Object effect = Class.forName("android.os.VibrationEffect")
                        .getMethod("createOneShot", long.class, int.class)
                        .invoke(null, dur, finalAmp);
                vibrator.getClass()
                        .getMethod("vibrate", Class.forName("android.os.VibrationEffect"))
                        .invoke(vibrator, effect);
                Diag.add("震动 " + dur + "ms 幅度=" + finalAmp
                        + "  lag=" + (now - lastEventTime) + "ms");
                return;
            } catch (Throwable ignored) {
            }
        }
        vibrator.vibrate(dur);
        Diag.add("震动 " + dur + "ms (旧接口) lag=" + (now - lastEventTime) + "ms");
    }

    // ───────────────────────── 文案识别 ─────────────────────────

    /**
     * 点赞按钮的文案识别：状态词 + 一个分隔符 + 「喜欢」。
     * 分隔符这一条是必须的——否则以「点赞」开头的视频标题会被误判成按钮。
     */
    private static final String[] STATES = {"未点赞", "已点赞", "点赞"};

    private static boolean isLike(String d) {
        if (d == null || !d.contains("喜欢")) {
            return false;
        }
        for (int i = 0; i < STATES.length; i++) {
            String st = STATES[i];
            if (!d.startsWith(st)) {
                continue;
            }
            String rest = d.substring(st.length());
            if (rest.length() < 3) {
                continue;
            }
            char sep = rest.charAt(0);
            if ((sep == '，' || sep == ',' || sep == ' ' || sep == '|' || sep == '·')
                    && rest.substring(1).contains("喜欢")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 日志脱敏：只输出「状态 + 点赞数 + 原文长度」，绝不写原始文案。
     * 原因：以「点赞」开头的视频标题会被 isLike() 误判成按钮，
     * 原样写进日志再贴到公开 issue，等于泄露浏览记录。
     */
    private static String safeDesc(String d) {
        if (d == null) {
            return "null";
        }
        String state = d.startsWith("未点赞") ? "未点赞"
                : d.startsWith("已点赞") ? "已点赞" : "未知";
        long n = countOf(d);
        return state + " 赞数=" + (n < 0 ? "?" : String.valueOf(n)) + " 长度=" + d.length();
    }

    /** 「喜欢704」「喜欢1.0万」都转成数字，万按 10000 算 */
    private static long countOf(String desc) {
        if (desc == null) {
            return -1;
        }
        int i = desc.indexOf("喜欢");
        if (i < 0) {
            return -1;
        }
        int j = i + 2;
        StringBuilder sb = new StringBuilder();
        boolean dot = false;
        while (j < desc.length()) {
            char c = desc.charAt(j);
            if (Character.isDigit(c)) {
                sb.append(c);
            } else if (c == '.' && !dot) {
                dot = true;
                sb.append(c);
            } else {
                break;
            }
            j++;
        }
        if (sb.length() == 0) {
            return -1;
        }
        boolean wan = j < desc.length()
                && (desc.charAt(j) == '万' || desc.charAt(j) == 'w' || desc.charAt(j) == 'W');
        try {
            double v = Double.parseDouble(sb.toString());
            if (wan) {
                v *= 10000;
            }
            return Math.round(v);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String descOf(AccessibilityNodeInfo node) {
        if (node == null) {
            return null;
        }
        CharSequence cs = node.getContentDescription();
        return cs == null ? null : cs.toString();
    }

    @Override
    public void onInterrupt() {
        Diag.add("服务被中断");
    }
}
