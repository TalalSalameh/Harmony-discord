package com.talal.harmony;

import android.os.Handler;
import android.os.Looper;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** Keeps the last log lines in memory so the screen can show them. */
public final class LogBuffer {
    public interface Listener { void onChanged(); }

    private static final int MAX = 200;
    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static Listener listener;

    private LogBuffer() {}

    public static void add(String msg) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        synchronized (lines) {
            lines.addLast(t + "  " + msg);
            while (lines.size() > MAX) lines.removeFirst();
        }
        android.util.Log.i("Harmony", msg);
        main.post(() -> { if (listener != null) listener.onChanged(); });
    }

    public static String text() {
        StringBuilder sb = new StringBuilder();
        synchronized (lines) {
            for (String l : lines) sb.append(l).append('\n');
        }
        return sb.toString();
    }

    public static void clear() {
        synchronized (lines) { lines.clear(); }
        main.post(() -> { if (listener != null) listener.onChanged(); });
    }

    public static void setListener(Listener l) { listener = l; }
}
