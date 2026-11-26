package com.ouou.voicerecorder;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognitionPart;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Онлайн-распознавание через системный SpeechRecognizer (обычно это Google, нужен интернет).
 *
 * Микрофон по-прежнему читает только RecorderService: звук из него идёт в файл и сюда,
 * а отсюда — через «трубу» (pipe) в распознаватель (EXTRA_AUDIO_SOURCE, Android 13+).
 * Поэтому запись и распознавание не спорят за микрофон, а паузы не попадают ни туда, ни туда.
 *
 * Время слов: на Android 14+ просим у распознавателя точное время слов (если он умеет).
 * Иначе время оцениваем: фраза занимает отрезок звука между результатами,
 * слова раскладываются по нему пропорционально длине. Для караоке этого хватает «примерно».
 */
@RequiresApi(api = Build.VERSION_CODES.TIRAMISU)
public class OnlineTranscriber implements SpeechEngine {

    private static final int SAMPLE_RATE = RecorderService.ASR_SAMPLE_RATE;
    private static final long RESTART_DELAY_MS = 3000;   // не чаще одного перезапуска за 3 с
    private static final long FINISH_TIMEOUT_MS = 10000; // сколько ждём последний результат после стопа
    private static final int MAX_QUEUE = 200;            // ~10 с звука; дальше не копим

    private final Context context;
    private final int lang;
    @Nullable private final File audioFile;
    @Nullable private final SpeechEngine.Callback callback;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService writer = Executors.newSingleThreadExecutor();   // пишет звук в трубу
    private final AtomicInteger queued = new AtomicInteger();

    // Только из главного потока
    private SpeechRecognizer recognizer;
    /** Читающий конец трубы: держим открытым до destroy(), т.к. startListening() асинхронный. */
    private ParcelFileDescriptor readSide;
    private boolean finishing = false;
    private boolean completed = false;
    private boolean restartPending = false;
    private boolean sessionActive = false;     // сеанс запущен и ещё не закончился
    private long lastStartAt = 0;
    @Nullable private Runnable afterSave;
    private boolean keep = true;

    // Состояние текущего сеанса распознавания
    private volatile OutputStream out;        // пишущий конец трубы (только из потока writer)
    private volatile boolean sessionAlive = false;
    private volatile long writtenSamples = 0; // сколько отсчётов ушло в распознаватель за всю запись
    private long sessionStartMs = 0;          // время в файле, когда начался текущий сеанс
    private long phraseStartMs = 0;           // где начинается следующая фраза

    private final StringBuilder finalText = new StringBuilder();
    private final List<Word> words = new ArrayList<>();
    private String partial = "";
    private String status = "";               // сообщение об ошибке (показываем вместо текущей фразы)

    public OnlineTranscriber(Context context, int lang, @Nullable File audioFile,
                             @Nullable SpeechEngine.Callback callback) {
        this.context = context.getApplicationContext();
        this.lang = lang;
        this.audioFile = audioFile;
        this.callback = callback;
    }

    @Override
    public void start() {
        main.post(this::startSession);
    }

    @Override
    public void feed(short[] pcm, int count) {
        if (queued.get() > MAX_QUEUE) return;   // распознаватель не читает — не копим звук в памяти
        // Переводим в байты сразу: буфер записи тут же перезапишется
        final byte[] bytes = new byte[count * 2];
        for (int i = 0; i < count; i++) {
            bytes[2 * i] = (byte) pcm[i];
            bytes[2 * i + 1] = (byte) (pcm[i] >> 8);
        }
        queued.incrementAndGet();
        writer.execute(() -> {
            queued.decrementAndGet();
            OutputStream o = out;
            if (o != null && sessionAlive) {
                try {
                    o.write(bytes);
                } catch (IOException e) {
                    sessionAlive = false;   // распознаватель закрыл трубу
                }
            }
            writtenSamples += bytes.length / 2;
            if (!sessionAlive) main.post(this::maybeRestart);
        });
    }

    @Override
    public void finish(boolean keep, @Nullable Runnable afterSave) {
        // Закрываем трубу после всего уже отданного звука: распознаватель увидит конец и отдаст хвост
        writer.execute(this::closeOut);
        writer.shutdown();
        main.post(() -> {
            this.keep = keep;
            this.afterSave = afterSave;
            finishing = true;
            if (!sessionActive) {
                // Дадим потоку writer дописать и закрыть трубу, затем завершаем
                main.postDelayed(this::complete, 300);
            } else {
                main.postDelayed(this::complete, FINISH_TIMEOUT_MS);
            }
        });
    }

    // ---------- Сеанс распознавания (главный поток) ----------

    private void startSession() {
        if (finishing || completed || sessionActive) return;
        restartPending = false;
        lastStartAt = SystemClock.elapsedRealtime();
        destroyRecognizer();

        ParcelFileDescriptor[] pipe;
        try {
            pipe = ParcelFileDescriptor.createPipe();
        } catch (IOException e) {
            setStatus(context.getString(R.string.online_err_other));
            return;
        }
        final OutputStream newOut = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]);

        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, ModelManager.TAGS[lang])
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pipe[0])
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
                // Один длинный сеанс на всю запись: фразы приходят в onSegmentResults
                .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            intent.putExtra(RecognizerIntent.EXTRA_REQUEST_WORD_TIMING, true);
        }

        try {
            recognizer = SpeechRecognizer.createSpeechRecognizer(context);
            recognizer.setRecognitionListener(listener);
            recognizer.startListening(intent);
        } catch (RuntimeException e) {
            destroyRecognizer();
            closeQuietly(newOut);
            closeQuietly(pipe[0]);
            setStatus(context.getString(R.string.online_err_other));
            return;
        }
        readSide = pipe[0];   // закрыть нельзя сразу: startListening() парселит fd позже
        sessionActive = true;

        final long startSamples = writtenSamples;
        sessionStartMs = startSamples * 1000 / SAMPLE_RATE;
        phraseStartMs = sessionStartMs;
        // Подменяем трубу в потоке writer, чтобы звук не перемешался
        if (!onWriter(() -> {
            closeOut();
            out = newOut;
            sessionAlive = true;
        })) closeQuietly(newOut);
    }

    /** Сеанс оборвался (ошибка сети и т.п.) — пробуем снова, когда снова пойдёт звук. */
    private void maybeRestart() {
        if (finishing || completed || restartPending || sessionActive) return;
        long wait = RESTART_DELAY_MS - (SystemClock.elapsedRealtime() - lastStartAt);
        restartPending = true;
        main.postDelayed(this::startSession, Math.max(0, wait));
    }

    private void sessionEnded() {
        sessionActive = false;
        sessionAlive = false;
        if (finishing) {
            complete();
            return;
        }
        onWriter(this::closeOut);
        // иначе перезапуск сделает feed(), когда придёт следующий звук
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override
        public void onReadyForSpeech(Bundle params) {
        }

        @Override
        public void onBeginningOfSpeech() {
        }

        @Override
        public void onRmsChanged(float rmsdB) {
        }

        @Override
        public void onBufferReceived(byte[] buffer) {
        }

        @Override
        public void onEndOfSpeech() {
        }

        @Override
        public void onError(int error) {
            if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                // Тишина — это не ошибка
            } else if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT
                    || error == SpeechRecognizer.ERROR_SERVER || error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED) {
                setStatus(context.getString(R.string.online_err_network));
            } else if (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                    || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                setStatus(context.getString(R.string.online_err_lang));
            } else if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                setStatus(context.getString(R.string.online_err_other));
            } else {
                setStatus(context.getString(R.string.online_err_other));
            }
            sessionEnded();
        }

        @Override
        public void onResults(Bundle results) {
            // Распознаватель без «длинных сеансов» отдаёт одну фразу и заканчивает
            addPhrase(results);
            sessionEnded();
        }

        @Override
        public void onPartialResults(Bundle partialResults) {
            partial = firstResult(partialResults);
            if (!partial.isEmpty()) status = "";
            publish();
        }

        @Override
        public void onSegmentResults(Bundle segmentResults) {
            addPhrase(segmentResults);
        }

        @Override
        public void onEndOfSegmentedSession() {
            sessionEnded();
        }

        @Override
        public void onEvent(int eventType, Bundle params) {
        }
    };

    // ---------- Текст и время слов ----------

    private void addPhrase(Bundle results) {
        String text = firstResult(results);
        long endMs = writtenSamples * 1000 / SAMPLE_RATE;
        partial = "";
        if (!text.isEmpty()) {
            status = "";
            addWords(text, timestamps(results), phraseStartMs, endMs);
            save();
        }
        phraseStartMs = endMs;
        publish();
    }

    /** Время начала слов от распознавателя (Android 14+), если он его прислал. */
    @Nullable
    private long[] timestamps(Bundle results) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null;
        ArrayList<RecognitionPart> parts =
                results.getParcelableArrayList(SpeechRecognizer.RECOGNITION_PARTS, RecognitionPart.class);
        if (parts == null || parts.isEmpty()) return null;
        long[] ts = new long[parts.size()];
        for (int i = 0; i < ts.length; i++) ts[i] = parts.get(i).getTimestampMillis();
        return ts;
    }

    private synchronized void addWords(String text, @Nullable long[] ts, long startMs, long endMs) {
        String[] parts = text.trim().split("\\s+");
        List<String> list = new ArrayList<>();
        for (String p : parts) {
            String w = p.replaceAll("[.!?…]+$", "");   // точку в конце фразы поставим сами
            if (!w.isEmpty()) list.add(w);
        }
        if (list.isEmpty()) return;
        int n = list.size();
        long[] starts = new long[n];
        long[] ends = new long[n];

        boolean exact = ts != null && ts.length == n;
        if (exact) {
            for (int i = 0; i < n; i++) {
                starts[i] = sessionStartMs + ts[i];
                boolean bad = starts[i] < sessionStartMs || starts[i] > endMs + 1000
                        || (i > 0 && starts[i] < starts[i - 1]);
                if (bad) {
                    exact = false;
                    break;
                }
            }
        }
        if (exact) {
            for (int i = 0; i < n; i++) {
                ends[i] = i + 1 < n ? starts[i + 1] : Math.min(endMs, starts[i] + 1500);
                if (ends[i] <= starts[i]) ends[i] = starts[i] + 200;
            }
        } else {
            // Примерно: фраза кончилась чуть раньше результата (пауза + задержка сети)
            long end = Math.max(startMs + 250L * n, endMs - 700);
            end = Math.min(end, Math.max(endMs, startMs + 1));
            long total = 0;
            for (String w : list) total += w.length() + 1;
            long t = startMs;
            long acc = 0;
            for (int i = 0; i < n; i++) {
                starts[i] = t;
                acc += list.get(i).length() + 1;
                t = startMs + (end - startMs) * acc / total;
                ends[i] = Math.max(t, starts[i] + 1);
            }
        }
        for (int i = 0; i < n; i++) {
            words.add(new Word(list.get(i), starts[i], ends[i], i == n - 1));
        }
        // Текст фразы — как у Vosk: заглавная буква и точка
        String phrase = String.join(" ", list);
        phrase = phrase.substring(0, 1).toUpperCase(Locale.ROOT) + phrase.substring(1) + ".";
        if (finalText.length() > 0) finalText.append(' ');
        finalText.append(phrase);
    }

    private static String firstResult(@Nullable Bundle b) {
        if (b == null) return "";
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return list == null || list.isEmpty() || list.get(0) == null ? "" : list.get(0).trim();
    }

    private void setStatus(String s) {
        status = s;
        publish();
    }

    private void publish() {
        if (callback == null) return;
        final String f = getText();
        final String p = partial.isEmpty() ? status : partial;
        main.post(() -> callback.onText(f, p));
    }

    public synchronized String getText() {
        return finalText.toString();
    }

    private synchronized void save() {
        if (audioFile == null) return;
        File txt = Recording.textFile(audioFile);
        File wordsFile = Recording.wordsFile(audioFile);
        if (finalText.length() == 0) {
            txt.delete();
            wordsFile.delete();
            return;
        }
        Recording.writeText(txt, finalText.toString());
        Recording.writeText(wordsFile, Word.toJson(words));
    }

    // ---------- Завершение ----------

    private void complete() {
        if (completed) return;
        completed = true;
        main.removeCallbacksAndMessages(null);
        // Последняя фраза так и не стала окончательной — берём её как есть
        if (!partial.isEmpty()) {
            addWords(partial, null, phraseStartMs, writtenSamples * 1000 / SAMPLE_RATE + 700);
            partial = "";
        }
        status = "";
        destroyRecognizer();
        final boolean k = keep;
        final Runnable after = afterSave;
        publish();
        new Thread(() -> {
            if (k) {
                save();
            } else if (audioFile != null) {
                Recording.textFile(audioFile).delete();
                Recording.wordsFile(audioFile).delete();
            }
            if (after != null) after.run();
        }, "online-asr-save").start();
    }

    private void destroyRecognizer() {
        if (readSide != null) { closeQuietly(readSide); readSide = null; }
        if (recognizer != null) {
            try {
                recognizer.destroy();
            } catch (RuntimeException ignored) {
            }
            recognizer = null;
        }
    }

    /** Выполнить в потоке writer; false — он уже остановлен (запись закончилась). */
    private boolean onWriter(Runnable r) {
        try {
            writer.execute(r);
            return true;
        } catch (java.util.concurrent.RejectedExecutionException e) {
            return false;
        }
    }

    // Только из потока writer
    private void closeOut() {
        OutputStream o = out;
        out = null;
        if (o != null) closeQuietly(o);
    }

    private static void closeQuietly(@Nullable java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (IOException ignored) {
        }
    }
}
