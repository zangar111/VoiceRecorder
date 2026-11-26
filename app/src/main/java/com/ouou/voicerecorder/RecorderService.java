package com.ouou.voicerecorder;

import android.annotation.SuppressLint;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ServiceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Binder;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Сервис, который ведёт запись. Работает как foreground-сервис с уведомлением,
 * поэтому запись не прерывается, когда приложение свёрнуто или экран выключен.
 *
 * Звук берём через AudioRecord (сырые отсчёты PCM). Каждый кусочек идёт
 * в два места: в AacWriter (файл .m4a) и в движок распознавания речи
 * (Transcriber — Vosk без интернета, OnlineTranscriber — системный онлайн).
 */
public class RecorderService extends Service {

    public static final String ACTION_START = "com.ouou.voicerecorder.START";
    public static final String ACTION_STOP = "com.ouou.voicerecorder.STOP";
    public static final String ACTION_TOGGLE_PAUSE = "com.ouou.voicerecorder.TOGGLE_PAUSE";
    public static final String ACTION_MARK = "com.ouou.voicerecorder.MARK";

    public static final int STATE_IDLE = 0;
    public static final int STATE_RECORDING = 1;
    public static final int STATE_PAUSED = 2;

    /** Vosk работает с 16 кГц моно. */
    public static final int ASR_SAMPLE_RATE = 16000;

    private static final String CHANNEL_ID = "recording";
    private static final int NOTIFICATION_ID = 1;

    /** Путь к файлу, который пишется сейчас (чтобы список его не показывал). */
    public static volatile String activePath = null;

    /** Через этот интерфейс сервис сообщает экрану о событиях. */
    public interface Listener {
        void onStateChanged(int state);

        void onSaved(@Nullable File file);   // null — запись слишком короткая

        void onError();

        void onTranscript(String finalText, String partial);
    }

    public class LocalBinder extends Binder {
        public RecorderService getService() {
            return RecorderService.this;
        }
    }

    private final IBinder binder = new LocalBinder();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private AudioRecord audioRecord;
    private AacWriter writer;
    private SpeechEngine transcriber;
    private Thread captureThread;
    private volatile boolean running = false;
    private volatile boolean paused = false;
    private volatile int peak = 0;      // максимальная громкость с прошлого запроса

    // Только для отладки (у эмулятора «немой» микрофон): если в debug-сборке в папке
    // приложения лежит debug_input.wav (16 кГц моно), звук берётся из него вместо микрофона
    private short[] debugPcm;
    private int debugPos;

    private File file;
    private final List<Long> marks = new ArrayList<>();   // метки текущей записи, мс
    private int state = STATE_IDLE;
    private int asrLang = Prefs.ASR_OFF;  // язык распознавания текущей записи
    private int asrEngine = Prefs.ENGINE_VOSK;   // движок текущей записи
    private String transcriptFinal = "";
    private String transcriptPartial = "";
    private long accumulatedMs = 0;   // время прошлых отрезков (до пауз)
    private long segmentStart = 0;    // когда начался текущий отрезок
    private Listener listener;

    // Раз в секунду обновляем время в уведомлении
    private final Runnable notificationTick = new Runnable() {
        @Override
        public void run() {
            if (state != STATE_IDLE) {
                updateNotification();
                handler.postDelayed(this, 1000);
            }
        }
    };

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_START.equals(action)) {
            startRecording();
        } else if (ACTION_STOP.equals(action)) {
            stopRecording();
        } else if (ACTION_TOGGLE_PAUSE.equals(action)) {
            togglePause();
        } else if (ACTION_MARK.equals(action)) {
            addMark();
        }
        // Если система убьёт сервис, не перезапускаем его сами
        return START_NOT_STICKY;
    }

    // ---------- Запись ----------

    @SuppressLint("MissingPermission")   // разрешение на микрофон проверяет MainActivity
    private void startRecording() {
        if (state != STATE_IDLE) return;

        // Сначала показываем уведомление — Android требует сделать это сразу
        createChannel();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(NOTIFICATION_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } else {
            startForeground(NOTIFICATION_ID, buildNotification());
        }

        File dir = getExternalFilesDir(Environment.DIRECTORY_MUSIC);
        String base = "rec_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        file = new File(dir, base + ".m4a");

        // Распознавание включено и движок готов (модель скачана / онлайн доступен)? Тогда пишем 16 кГц моно
        int lang = Prefs.getAsrLang(this);
        ModelManager models = ModelManager.get(this);
        asrEngine = Prefs.getAsrEngine(this);
        asrLang = Prefs.isAsrReady(this, asrEngine, lang) ? lang : Prefs.ASR_OFF;

        int preset = Prefs.getPreset(this);
        int sampleRate = asrLang != Prefs.ASR_OFF ? ASR_SAMPLE_RATE : Prefs.SAMPLE_RATE[preset];
        int channels = asrLang != Prefs.ASR_OFF ? 1 : Prefs.CHANNELS[preset];
        // При 16 кГц больше 64 кбит/с для AAC смысла нет
        int bitRate = asrLang != Prefs.ASR_OFF ? Math.min(64000, Prefs.BITRATE[preset]) : Prefs.BITRATE[preset];

        int channelMask = channels == 2 ? AudioFormat.CHANNEL_IN_STEREO : AudioFormat.CHANNEL_IN_MONO;
        int minBuf = AudioRecord.getMinBufferSize(sampleRate, channelMask, AudioFormat.ENCODING_PCM_16BIT);
        int bufBytes = Math.max(minBuf * 2, sampleRate * channels * 2 / 4);   // ~250 мс

        try {
            audioRecord = new AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate,
                    channelMask, AudioFormat.ENCODING_PCM_16BIT, bufBytes);
            if (audioRecord.getState() != AudioRecord.STATE_INITIALIZED) {
                throw new IOException("AudioRecord not initialized");
            }
            writer = new AacWriter(file, sampleRate, channels, bitRate);
            audioRecord.startRecording();
        } catch (IOException | RuntimeException e) {
            if (audioRecord != null) audioRecord.release();
            audioRecord = null;
            if (writer != null) writer.finish();
            writer = null;
            file.delete();
            finish();
            if (listener != null) listener.onError();
            return;
        }

        transcriptFinal = "";
        transcriptPartial = "";
        if (asrLang != Prefs.ASR_OFF) {
            SpeechEngine.Callback cb = (f, p) -> {
                transcriptFinal = f;
                transcriptPartial = p;
                if (listener != null) listener.onTranscript(f, p);
            };
            if (asrEngine == Prefs.ENGINE_ONLINE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                transcriber = new OnlineTranscriber(this, asrLang, file, cb);
            } else {
                transcriber = new Transcriber(models.modelDir(asrLang), asrLang, sampleRate, file, cb);
            }
            transcriber.start();
        }

        marks.clear();
        debugPcm = loadDebugInput(sampleRate, channels);
        debugPos = 0;

        activePath = file.getAbsolutePath();
        accumulatedMs = 0;
        segmentStart = SystemClock.elapsedRealtime();
        paused = false;
        running = true;
        captureThread = new Thread(() -> captureLoop(sampleRate * channels / 20), "capture");
        captureThread.start();
        setState(STATE_RECORDING);
        handler.post(notificationTick);
    }

    /** Поток записи: читаем микрофон кусочками по 50 мс. */
    private void captureLoop(int chunk) {
        short[] buf = new short[chunk];
        while (running) {
            if (paused) {
                // На паузе микрофон отключаем совсем
                if (audioRecord.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) audioRecord.stop();
                SystemClock.sleep(20);
                continue;
            }
            if (audioRecord.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                audioRecord.startRecording();
            }
            int n = audioRecord.read(buf, 0, buf.length);
            if (n <= 0) {
                SystemClock.sleep(10);
                continue;
            }
            if (debugPcm != null) {
                // Отладка: подменяем звук микрофона кусочком из файла, после конца — тишина
                for (int i = 0; i < n; i++) {
                    buf[i] = debugPos < debugPcm.length ? debugPcm[debugPos++] : 0;
                }
            }
            // Громкость для волны: самый громкий отсчёт в кусочке
            int max = 0;
            for (int i = 0; i < n; i++) {
                int v = Math.abs(buf[i]);
                if (v > max) max = v;
            }
            if (max > peak) peak = max;

            writer.write(buf, n);
            if (transcriber != null) transcriber.feed(buf, n);
        }
        if (audioRecord.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) audioRecord.stop();
    }

    @Nullable
    private short[] loadDebugInput(int sampleRate, int channels) {
        boolean debuggable = (getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
        File wav = new File(getExternalFilesDir(null), "debug_input.wav");
        if (!debuggable || sampleRate != ASR_SAMPLE_RATE || channels != 1 || !wav.exists()) return null;
        try {
            return WavReader.read(new FileInputStream(wav));
        } catch (IOException e) {
            return null;
        }
    }

    /** Поставить метку в текущем месте записи. Сразу сохраняем в .marks.json. */
    public void addMark() {
        if (state == STATE_IDLE || writer == null) return;
        long ms = writer.getWrittenMs();   // время в файле, паузы не считаются
        if (!marks.isEmpty() && ms - marks.get(marks.size() - 1) < 500) return;   // защита от двойного нажатия
        marks.add(ms);
        Recording.saveMarks(Recording.marksFile(file), marks);
        updateNotification();
        if (listener != null) listener.onStateChanged(state);
    }

    public int getMarkCount() {
        return marks.size();
    }

    public void togglePause() {
        if (state == STATE_RECORDING) {
            paused = true;
            accumulatedMs += SystemClock.elapsedRealtime() - segmentStart;
            setState(STATE_PAUSED);
        } else if (state == STATE_PAUSED) {
            paused = false;
            segmentStart = SystemClock.elapsedRealtime();
            setState(STATE_RECORDING);
        }
        updateNotification();
    }

    public void stopRecording() {
        if (state == STATE_IDLE) return;
        // Запоминаем итоговую длительность, чтобы таймер её показывал
        if (state == STATE_RECORDING) accumulatedMs += SystemClock.elapsedRealtime() - segmentStart;

        running = false;
        try {
            captureThread.join(2000);   // ждём, пока поток записи допишет последний кусочек
        } catch (InterruptedException ignored) {
        }
        audioRecord.release();
        audioRecord = null;

        boolean ok = writer.finish();
        writer = null;
        if (transcriber != null) {
            // Текст сохранится в фоне; после этого — в очередь на краткое содержание
            final File audio = file;
            final boolean summarize = ok && Prefs.isAutoSummary(this);
            final SummaryManager summaries = SummaryManager.get(this);
            transcriber.finish(ok, () -> {
                if (summarize && Recording.textFile(audio).exists()) summaries.enqueue(audio);
            });
            transcriber = null;
        }
        File saved = file;
        if (!ok) {
            file.delete();   // запись слишком короткая
            Recording.marksFile(file).delete();
            saved = null;
        }
        activePath = null;
        setState(STATE_IDLE);
        finish();
        if (listener != null) listener.onSaved(saved);
    }

    // Убираем уведомление и останавливаем сервис
    private void finish() {
        handler.removeCallbacks(notificationTick);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void setState(int newState) {
        state = newState;
        if (listener != null) listener.onStateChanged(state);
    }

    // ---------- Для экрана записи ----------

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public int getState() {
        return state;
    }

    /** Язык распознавания текущей записи или Prefs.ASR_OFF. */
    public int getAsrLang() {
        return asrLang;
    }

    /** Движок текущей записи (Prefs.ENGINE_…). */
    public int getAsrEngine() {
        return asrEngine;
    }

    public String getTranscriptFinal() {
        return transcriptFinal;
    }

    public String getTranscriptPartial() {
        return transcriptPartial;
    }

    /** Сколько миллисекунд записано (без учёта пауз). */
    public long getElapsedMs() {
        if (state == STATE_RECORDING) {
            return accumulatedMs + SystemClock.elapsedRealtime() - segmentStart;
        }
        return accumulatedMs;
    }

    /** Громкость с прошлого вызова: 0..32767. */
    public int getMaxAmplitude() {
        int value = peak;
        peak = 0;
        return state == STATE_RECORDING ? value : 0;
    }

    @Nullable
    public File getFile() {
        return file;
    }

    // ---------- Уведомление ----------

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            getSystemService(NotificationManager.class).createNotificationChannel(ch);
        }
    }

    private PendingIntent serviceIntent(String action, int code) {
        Intent i = new Intent(this, RecorderService.class).setAction(action);
        return PendingIntent.getService(this, code, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private android.app.Notification buildNotification() {
        // Нажатие на уведомление открывает экран записи
        Intent open = new Intent(this, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        boolean isPaused = state == STATE_PAUSED;
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_rec)
                .setColor(ContextCompat.getColor(this, R.color.signal))
                .setContentTitle(getString(isPaused ? R.string.notif_paused : R.string.notif_recording))
                .setContentText(TimeFormat.clock(getElapsedMs())
                        + (marks.isEmpty() ? "" : "  ·  " + getString(R.string.marks_count, marks.size())))
                .setContentIntent(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .addAction(0, getString(isPaused ? R.string.notif_resume : R.string.notif_pause),
                        serviceIntent(ACTION_TOGGLE_PAUSE, 1))
                .addAction(0, getString(R.string.notif_mark), serviceIntent(ACTION_MARK, 3))
                .addAction(0, getString(R.string.notif_stop), serviceIntent(ACTION_STOP, 2))
                .build();
    }

    private void updateNotification() {
        if (state == STATE_IDLE) return;
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, buildNotification());
        } catch (SecurityException e) {
            // Нет разрешения на уведомления — запись всё равно идёт
        }
    }

    @Override
    public void onDestroy() {
        // Если сервис уничтожают во время записи — сохраняем файл
        if (state != STATE_IDLE) stopRecording();
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
