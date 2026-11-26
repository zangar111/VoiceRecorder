package com.ouou.voicerecorder;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Одно распознанное слово с временем начала и конца (в мс от начала файла).
 * Хранятся в rec_….words.json рядом с записью — для «караоке» в плеере.
 */
public class Word {
    public final String text;
    public final long startMs;
    public final long endMs;
    public final boolean phraseEnd;   // последнее слово фразы — после него ставим точку

    // Позиция слова в собранном тексте (заполняется в buildText)
    public int from, to;

    public Word(String text, long startMs, long endMs, boolean phraseEnd) {
        this.text = text;
        this.startMs = startMs;
        this.endMs = endMs;
        this.phraseEnd = phraseEnd;
    }

    /** Собрать текст из слов так же, как Transcriber: заглавная буква и точка у каждой фразы. */
    public static String buildText(List<Word> words) {
        StringBuilder sb = new StringBuilder();
        boolean phraseStart = true;
        for (Word w : words) {
            if (sb.length() > 0) sb.append(' ');
            String t = w.text;
            if (phraseStart && !t.isEmpty()) {
                t = t.substring(0, 1).toUpperCase(Locale.ROOT) + t.substring(1);
            }
            w.from = sb.length();
            sb.append(t);
            w.to = sb.length();
            if (w.phraseEnd) sb.append('.');
            phraseStart = w.phraseEnd;
        }
        return sb.toString();
    }

    /** Индекс слова, которое звучит в момент ms (или последнего перед ним), -1 если ещё ни одного. */
    public static int indexAt(List<Word> words, long ms) {
        int lo = 0, hi = words.size() - 1, found = -1;
        while (lo <= hi) {   // двоичный поиск по началу слова
            int mid = (lo + hi) / 2;
            if (words.get(mid).startMs <= ms) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return found;
    }

    // ---------- Файл .words.json ----------

    public static String toJson(List<Word> words) {
        JSONArray arr = new JSONArray();
        try {
            for (Word w : words) {
                JSONObject o = new JSONObject();
                o.put("w", w.text);
                o.put("s", w.startMs);
                o.put("e", w.endMs);
                if (w.phraseEnd) o.put("end", true);
                arr.put(o);
            }
        } catch (JSONException ignored) {
        }
        return arr.toString();
    }

    public static List<Word> load(File f) {
        List<Word> list = new ArrayList<>();
        String json = Recording.readText(f);
        if (json.isEmpty()) return list;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                list.add(new Word(o.getString("w"), o.getLong("s"), o.getLong("e"),
                        o.optBoolean("end", false)));
            }
        } catch (JSONException e) {
            list.clear();   // файл повреждён — просто покажем обычный текст
        }
        return list;
    }
}
