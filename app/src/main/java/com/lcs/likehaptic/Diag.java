package com.lcs.likehaptic;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** 环形日志：服务往这里写，界面直接读出来看，不用连电脑 */
public final class Diag {

    private static final int CAP = 80;
    private static final ArrayDeque<String> LINES = new ArrayDeque<String>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);

    private Diag() {
    }

    public static void add(String s) {
        String line = FMT.format(new Date()) + "  " + s;
        synchronized (LINES) {
            if (LINES.size() >= CAP) {
                LINES.removeFirst();
            }
            LINES.addLast(line);
        }
        android.util.Log.i("LikeHaptic", s);
    }

    public static String dump() {
        StringBuilder sb = new StringBuilder();
        synchronized (LINES) {
            for (String s : LINES) {
                sb.append(s).append('\n');
            }
        }
        return sb.toString();
    }

    public static void clear() {
        synchronized (LINES) {
            LINES.clear();
        }
    }
}
