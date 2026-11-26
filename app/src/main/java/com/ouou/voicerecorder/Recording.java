package com.ouou.voicerecorder;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Одна запись в списке: файл, данные о нём, распознанный текст и метки.
 *
 * Рядом с rec_1.m4a могут лежать «спутники»:
 *   rec_1.txt         — распознанный текст
 *   rec_1.words.json  — слова с временем (для караоке)
 *   rec_1.marks.json  — метки, поставленные во время записи
 *   rec_1.summary.json — краткое содержание от ИИ (DeepSeek)
 */
public class Recording {

    /** Окончания файлов-спутников. Переименовываются и удаляются вместе с записью. */
    public static final String[] SIDE_SUFFIXES = {".txt", ".words.json", ".marks.json", ".summary.json"};

    public final File file;
    public final String name;        // имя без ".m4a"
    public final long date;          // время изменения файла
    public final long durationMs;
    public final long size;          // байт
    public final String transcript;  // текст из .txt или ""
    public final List<Long> marks;   // метки, мс от начала
    @Nullable public final Summary summary;   // краткое содержание от ИИ или null
    public int number;               // номер «дорожки» в общем списке: 01, 02…

    public Recording(File file, long durationMs) {
        this.file = file;
        String n = file.getName();
        this.name = n.endsWith(".m4a") ? n.substring(0, n.length() - 4) : n;
        this.date = file.lastModified();
        this.durationMs = durationMs;
        this.size = file.length();
        this.transcript = readText(textFile(file));
        this.marks = loadMarks(marksFile(file));
        this.summary = Summary.load(file);
    }

    // ---------- Файлы-спутники ----------

    private static String baseName(File audio) {
        String n = audio.getName();
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    public static File sideFile(File audio, String suffix) {
        return new File(audio.getParentFile(), baseName(audio) + suffix);
    }

    /** rec_1.m4a -> rec_1.txt */
    public static File textFile(File audio) {
        return sideFile(audio, ".txt");
    }

    public static File wordsFile(File audio) {
        return sideFile(audio, ".words.json");
    }

    public static File marksFile(File audio) {
        return sideFile(audio, ".marks.json");
    }

    /** Переименовать все спутники вслед за записью. */
    public static void renameSideFiles(File oldAudio, File newAudio) {
        for (String s : SIDE_SUFFIXES) {
            File f = sideFile(oldAudio, s);
            if (f.exists()) f.renameTo(sideFile(newAudio, s));
        }
    }

    public static void deleteSideFiles(File audio) {
        for (String s : SIDE_SUFFIXES) sideFile(audio, s).delete();
    }

    // ---------- Чтение и запись ----------

    public static String readText(File f) {
        if (!f.exists()) return "";
        try (FileInputStream in = new FileInputStream(f);
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    public static void writeText(File f, String text) {
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(text);
        } catch (IOException ignored) {
        }
    }

    /** Метки хранятся как JSON-массив миллисекунд: [1200, 15300] */
    public static List<Long> loadMarks(File f) {
        List<Long> list = new ArrayList<>();
        String json = readText(f);
        if (json.isEmpty()) return list;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) list.add(arr.getLong(i));
        } catch (JSONException ignored) {
        }
        return list;
    }

    public static void saveMarks(File f, List<Long> marks) {
        JSONArray arr = new JSONArray();
        for (Long m : marks) arr.put(m);
        writeText(f, arr.toString());
    }
}
