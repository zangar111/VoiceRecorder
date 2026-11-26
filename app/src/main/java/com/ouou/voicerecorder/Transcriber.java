package com.ouou.voicerecorder;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Распознавание речи «на лету» через Vosk.
 * Звук приходит кусочками в feed(), а распознаёт его отдельный поток,
 * чтобы не задерживать запись. Рядом с записью сохраняются:
 * .txt (текст) и .words.json (слова с временем — для караоке в плеере).
 *
 * Время слов совпадает со временем в файле: на паузе мы не отдаём звук
 * ни кодеку, ни распознавателю, поэтому их «часы» идут одинаково.
 */
public class Transcriber implements SpeechEngine {

    // Модель большая и грузится несколько секунд — держим одну в памяти
    private static Model cachedModel;
    private static int cachedLang = -1;

    private final File modelDir;
    private final int lang;
    private final float sampleRate;
    @Nullable private final File audioFile;   // рядом с ним сохраняем текст; null — не сохранять
    @Nullable private final SpeechEngine.Callback callback;

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final StringBuilder finalText = new StringBuilder();
    private final List<Word> words = new ArrayList<>();
    private volatile String partial = "";
    private Recognizer recognizer;   // трогаем только из потока worker

    public Transcriber(File modelDir, int lang, float sampleRate,
                       @Nullable File audioFile, @Nullable SpeechEngine.Callback callback) {
        this.modelDir = modelDir;
        this.lang = lang;
        this.sampleRate = sampleRate;
        this.audioFile = audioFile;
        this.callback = callback;
    }

    /** Загрузить модель (в фоне). Звук, пришедший раньше, подождёт в очереди. */
    @Override
    public void start() {
        worker.execute(() -> {
            try {
                recognizer = new Recognizer(loadModel(lang, modelDir), sampleRate);
                recognizer.setWords(true);   // просим время начала и конца каждого слова
            } catch (IOException | RuntimeException e) {
                recognizer = null;   // модель повреждена — просто пишем звук без текста
            }
        });
    }

    /** Отдать кусочек звука. Массив копируем: запись тут же перезапишет буфер. */
    @Override
    public void feed(short[] pcm, int count) {
        final short[] copy = Arrays.copyOf(pcm, count);
        worker.execute(() -> {
            if (recognizer == null) return;
            if (recognizer.acceptWaveForm(copy, copy.length)) {
                // Фраза закончилась (пауза в речи) — это окончательный текст
                appendFinal(recognizer.getResult());
                partial = "";
                save();
            } else {
                partial = field(recognizer.getPartialResult(), "partial");
            }
            publish();
        });
    }

    /** Закончить: дораспознать хвост и сохранить файлы. keep=false — удалить их. */
    public void finish(boolean keep) {
        finish(keep, null);
    }

    /** То же, а afterSave выполнится в фоне, когда .txt уже записан на диск. */
    @Override
    public void finish(boolean keep, @Nullable Runnable afterSave) {
        worker.execute(() -> {
            if (recognizer != null) {
                appendFinal(recognizer.getFinalResult());
                partial = "";
                recognizer.close();
                recognizer = null;
            }
            if (keep) {
                save();
            } else if (audioFile != null) {
                Recording.textFile(audioFile).delete();
                Recording.wordsFile(audioFile).delete();
            }
            publish();
            if (afterSave != null) afterSave.run();
        });
        worker.shutdown();
    }

    /** Для теста: закончить и дождаться результата. */
    public String finishAndWait(long timeoutSec) throws InterruptedException {
        finish(true);
        worker.awaitTermination(timeoutSec, TimeUnit.SECONDS);
        return getText();
    }

    public synchronized String getText() {
        return finalText.toString();
    }

    public synchronized List<Word> getWords() {
        return new ArrayList<>(words);
    }

    // ---------- Вспомогательное ----------

    // Результат Vosk: {"text": "...", "result": [{"word": "...", "start": 1.2, "end": 1.5}, ...]}
    private synchronized void appendFinal(String json) {
        String text;
        try {
            JSONObject o = new JSONObject(json);
            text = o.optString("text", "").trim();
            JSONArray arr = o.optJSONArray("result");
            if (arr != null && arr.length() > 0) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject w = arr.getJSONObject(i);
                    words.add(new Word(w.getString("word"),
                            Math.round(w.getDouble("start") * 1000),
                            Math.round(w.getDouble("end") * 1000),
                            i == arr.length() - 1));
                }
            }
        } catch (JSONException e) {
            return;
        }
        if (text.isEmpty()) return;
        // Vosk отдаёт текст без заглавных букв и точек — добавим их к каждой фразе
        text = text.substring(0, 1).toUpperCase(Locale.ROOT) + text.substring(1) + ".";
        if (finalText.length() > 0) finalText.append(' ');
        finalText.append(text);
    }

    private void publish() {
        if (callback == null) return;
        final String f = getText();
        final String p = partial;
        main.post(() -> callback.onText(f, p));
    }

    private void save() {
        if (audioFile == null) return;
        File txt = Recording.textFile(audioFile);
        File wordsFile = Recording.wordsFile(audioFile);
        String text = getText();
        if (text.isEmpty()) {
            txt.delete();
            wordsFile.delete();
            return;
        }
        Recording.writeText(txt, text);
        Recording.writeText(wordsFile, Word.toJson(getWords()));
    }

    // Vosk возвращает JSON вида {"partial": "..."}
    private static String field(String json, String key) {
        try {
            return new JSONObject(json).optString(key, "");
        } catch (JSONException e) {
            return "";
        }
    }

    private static synchronized Model loadModel(int lang, File dir) throws IOException {
        if (cachedModel != null && cachedLang == lang) return cachedModel;
        if (cachedModel != null) cachedModel.close();
        cachedModel = null;
        cachedModel = new Model(dir.getAbsolutePath());
        cachedLang = lang;
        return cachedModel;
    }

    /** Выгрузить модель из памяти (перед удалением её файлов). */
    public static synchronized void releaseModel(int lang) {
        if (cachedModel != null && cachedLang == lang) {
            cachedModel.close();
            cachedModel = null;
            cachedLang = -1;
        }
    }
}
