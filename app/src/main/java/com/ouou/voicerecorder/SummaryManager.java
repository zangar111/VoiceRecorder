package com.ouou.voicerecorder;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Очередь «кратких содержаний». Работает в одном фоновом потоке:
 * берёт записи со статусом «в очереди» и отправляет их текст в DeepSeek.
 * Нет сети или ключа — запись остаётся в очереди и обработается,
 * когда сеть появится (следим через ConnectivityManager) или ключ будет введён.
 * Очередь — это сами файлы .summary.json, поэтому она переживает перезапуск приложения.
 */
public final class SummaryManager {

    /** Меньше этого числа слов — пересказывать нечего. */
    private static final int MIN_WORDS = 8;
    /** Очень длинный текст обрезаем: начало + конец (примерно 1,5 часа речи всё равно влезает в смысл). */
    private static final int MAX_CHARS = 24000;

    public interface Listener {
        void onSummariesChanged();
    }

    private static SummaryManager instance;

    public static synchronized SummaryManager get(Context context) {
        if (instance == null) instance = new SummaryManager(context.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    @Nullable private Listener listener;

    private SummaryManager(Context app) {
        this.app = app;
        // Сеть появилась — пробуем обработать очередь
        ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
        cm.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                processQueue();
            }
        });
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    /** Поставить запись в очередь (после записи, из меню или «Пересоздать»). */
    public void enqueue(File audio) {
        worker.execute(() -> {
            Summary s = new Summary();
            s.status = Summary.QUEUED;
            s.save(audio);
            notifyChanged();
        });
        processQueue();
    }

    /** Пройтись по всем записям и обработать те, что ждут в очереди. */
    public void processQueue() {
        worker.execute(() -> {
            File dir = app.getExternalFilesDir(Environment.DIRECTORY_MUSIC);
            File[] files = dir != null ? dir.listFiles() : null;
            if (files == null) return;
            for (File f : files) {
                if (!f.getName().endsWith(".m4a")) continue;
                Summary s = Summary.load(f);
                // «Обрабатывается» после перезапуска приложения тоже возвращаем в работу
                if (s != null && (Summary.QUEUED.equals(s.status) || Summary.WORKING.equals(s.status))) {
                    process(f);
                }
            }
        });
    }

    // Обработка одной записи (в фоновом потоке)
    private void process(File audio) {
        Summary s = new Summary();
        String transcript = Recording.readText(Recording.textFile(audio));
        if (transcript.split("\\s+").length < MIN_WORDS) {
            s.status = Summary.SKIPPED;
            s.reason = app.getString(R.string.ai_too_short);
            finish(audio, s);
            return;
        }
        String key = Prefs.getDeepSeekKey(app);
        if (key.isEmpty()) {
            s.reason = app.getString(R.string.ai_reason_no_key);
            finish(audio, s);   // остаёмся в очереди до ввода ключа
            return;
        }
        if (!isOnline()) {
            s.reason = app.getString(R.string.ai_reason_offline);
            finish(audio, s);   // ждём сеть
            return;
        }

        s.status = Summary.WORKING;
        finish(audio, s);

        // Длинный текст: начало и конец, середину выбрасываем
        boolean truncated = transcript.length() > MAX_CHARS;
        if (truncated) {
            transcript = transcript.substring(0, MAX_CHARS * 2 / 3) + " […] "
                    + transcript.substring(transcript.length() - MAX_CHARS / 3);
        }

        Summary result = new Summary();
        try {
            JSONObject o = DeepSeekClient.summarize(key, transcript, truncated);
            result.status = Summary.DONE;
            result.title = o.optString("title", "").trim();
            result.summary = o.optString("summary", "").trim();
            if (result.summary.isEmpty()) {
                result.status = Summary.ERROR;
                result.reason = app.getString(R.string.ai_reason_empty);
            }
        } catch (IOException e) {
            // Сеть пропала посреди запроса — вернёмся, когда появится
            result.status = Summary.QUEUED;
            result.reason = app.getString(R.string.ai_reason_offline);
        } catch (DeepSeekClient.ApiException e) {
            // Временные ошибки (429, 5xx) оставляем в очереди, остальные ждут ручного «Повторить»
            result.status = e.isTemporary() ? Summary.QUEUED : Summary.ERROR;
            result.reason = e.getMessage();
        }
        finish(audio, result);
    }

    private void finish(File audio, Summary s) {
        s.save(audio);
        notifyChanged();
    }

    private boolean isOnline() {
        ConnectivityManager cm = app.getSystemService(ConnectivityManager.class);
        Network n = cm.getActiveNetwork();
        NetworkCapabilities caps = n != null ? cm.getNetworkCapabilities(n) : null;
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    private void notifyChanged() {
        main.post(() -> {
            if (listener != null) listener.onSummariesChanged();
        });
    }
}
