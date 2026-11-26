package com.ouou.voicerecorder;

import java.util.Locale;

/**
 * Форматирование времени для таймеров.
 */
public final class TimeFormat {

    private TimeFormat() {
    }

    /** 75000 мс -> "01:15", больше часа -> "1:01:15". */
    public static String clock(long ms) {
        long sec = ms / 1000;
        long h = sec / 3600;
        long m = (sec / 60) % 60;
        long s = sec % 60;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d", h, m, s);
        return String.format(Locale.US, "%02d:%02d", m, s);
    }

    /** Десятые доли секунды: ".4" */
    public static String tenths(long ms) {
        return "." + (ms / 100) % 10;
    }
}
