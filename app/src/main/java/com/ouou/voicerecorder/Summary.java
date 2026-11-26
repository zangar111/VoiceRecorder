package com.ouou.voicerecorder;

import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;

/**
 * Краткое содержание записи от ИИ и его состояние.
 * Хранится в rec_….summary.json рядом с записью:
 * короткий заголовок (для строки списка) и 1–3 предложения пересказа.
 */
public class Summary {

    public static final String QUEUED = "queued";     // ждёт сети или ключа
    public static final String WORKING = "working";   // запрос отправлен
    public static final String DONE = "done";
    public static final String ERROR = "error";       // нужна ручная повторная попытка
    public static final String SKIPPED = "skipped";   // текста слишком мало

    public String status = QUEUED;
    public String reason = "";      // почему в очереди или ошибка — для строки состояния
    public String title = "";
    public String summary = "";

    public boolean isDone() {
        return DONE.equals(status);
    }

    /** Строка для списка: заголовок, а если его нет — первое предложение пересказа. */
    public String headline() {
        if (!title.isEmpty()) return title;
        int dot = summary.indexOf(". ");
        return dot > 0 ? summary.substring(0, dot + 1) : summary;
    }

    /** Текст для копирования. */
    public String toPlainText() {
        return title.isEmpty() ? summary : title + "\n\n" + summary;
    }

    // ---------- Файл ----------

    public static File file(File audio) {
        return Recording.sideFile(audio, ".summary.json");
    }

    @Nullable
    public static Summary load(File audio) {
        String json = Recording.readText(file(audio));
        if (json.isEmpty()) return null;
        try {
            JSONObject o = new JSONObject(json);
            Summary s = new Summary();
            s.status = o.optString("status", QUEUED);
            s.reason = o.optString("reason", "");
            s.title = o.optString("title", "");
            s.summary = o.optString("summary", "");
            return s;
        } catch (JSONException e) {
            return null;
        }
    }

    public void save(File audio) {
        // Запись успели удалить или переименовать — ничего не пишем, чтобы не было «сирот»
        if (!audio.exists()) return;
        try {
            JSONObject o = new JSONObject();
            o.put("status", status);
            o.put("reason", reason);
            o.put("title", title);
            o.put("summary", summary);
            Recording.writeText(file(audio), o.toString(2));
        } catch (JSONException ignored) {
        }
    }
}
