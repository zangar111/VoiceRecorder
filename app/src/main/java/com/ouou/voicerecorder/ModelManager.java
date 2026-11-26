package com.ouou.voicerecorder;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Скачивание, распаковка и удаление моделей Vosk.
 * Модели не входят в APK: каждая весит 40–60 МБ, пользователь скачивает только нужную.
 */
public final class ModelManager {

    public static final int KZ = 0;
    public static final int RU = 1;
    public static final int EN = 2;

    /** Короткий значок языка на экране записи. */
    public static final String[] CODES = {"KZ", "RU", "EN"};
    public static final String[] TITLES = {"Қазақша", "Русский", "English"};
    /** Языковые теги для онлайн-распознавания. */
    public static final String[] TAGS = {"kk-KZ", "ru-RU", "en-US"};
    /** Малые модели с https://alphacephei.com/vosk/models */
    public static final String[] MODEL_NAMES = {
            "vosk-model-small-kz-0.42",
            "vosk-model-small-ru-0.22",
            "vosk-model-small-en-us-0.15"};
    /** Размер архива для скачивания, МБ. */
    public static final int[] DOWNLOAD_MB = {60, 46, 41};

    private static final String BASE_URL = "https://alphacephei.com/vosk/models/";
    private static final String READY_MARK = ".ready";   // признак, что распаковка закончена

    /** Экран настроек подписывается, чтобы обновлять прогресс. */
    public interface Listener {
        void onModelsChanged();
    }

    private static ModelManager instance;

    public static synchronized ModelManager get(Context context) {
        if (instance == null) instance = new ModelManager(context.getApplicationContext());
        return instance;
    }

    private final File root;
    private final File cacheDir;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final int[] progress = {-1, -1, -1};          // -1 — не качается, иначе 0..100
    private final boolean[] failed = new boolean[3];
    private final long[] sizeCache = {-1, -1, -1};
    private volatile boolean[] cancel = new boolean[3];
    @Nullable private Listener listener;

    private ModelManager(Context app) {
        root = new File(app.getFilesDir(), "models");
        cacheDir = app.getCacheDir();
    }

    public void setListener(@Nullable Listener listener) {
        this.listener = listener;
    }

    public File modelDir(int lang) {
        return new File(root, CODES[lang].toLowerCase());
    }

    public boolean isInstalled(int lang) {
        return new File(modelDir(lang), READY_MARK).exists();
    }

    public boolean isDownloading(int lang) {
        return progress[lang] >= 0;
    }

    public int getProgress(int lang) {
        return progress[lang];
    }

    public boolean hasFailed(int lang) {
        return failed[lang];
    }

    /** Сколько места модель занимает на устройстве, байт. */
    public long installedSize(int lang) {
        if (sizeCache[lang] < 0) sizeCache[lang] = sizeOf(modelDir(lang));
        return sizeCache[lang];
    }

    public void download(int lang) {
        if (isDownloading(lang)) return;
        progress[lang] = 0;
        failed[lang] = false;
        cancel[lang] = false;
        notifyChanged();
        new Thread(() -> doDownload(lang), "model-download").start();
    }

    public void cancel(int lang) {
        cancel[lang] = true;
    }

    public void delete(int lang) {
        Transcriber.releaseModel(lang);
        deleteRecursive(modelDir(lang));
        sizeCache[lang] = -1;
        notifyChanged();
    }

    // ---------- Скачивание (в отдельном потоке) ----------

    private void doDownload(int lang) {
        File zip = new File(cacheDir, CODES[lang] + ".zip");
        File tmpDir = new File(root, CODES[lang].toLowerCase() + ".tmp");
        try {
            // 1. Скачиваем архив: это 0–85% прогресса
            HttpURLConnection con = (HttpURLConnection)
                    new URL(BASE_URL + MODEL_NAMES[lang] + ".zip").openConnection();
            con.setConnectTimeout(15000);
            con.setReadTimeout(30000);
            con.setInstanceFollowRedirects(true);
            if (con.getResponseCode() != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + con.getResponseCode());
            }
            long total = con.getContentLengthLong();
            try (InputStream in = new BufferedInputStream(con.getInputStream());
                 OutputStream out = new FileOutputStream(zip)) {
                byte[] buf = new byte[64 * 1024];
                long done = 0;
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (cancel[lang]) throw new IOException("cancelled");
                    out.write(buf, 0, n);
                    done += n;
                    if (total > 0) setProgress(lang, (int) (done * 85 / total));
                }
            } finally {
                con.disconnect();
            }

            // 2. Распаковываем: 85–100%. В архиве всё лежит в папке с именем модели — её отбрасываем
            deleteRecursive(tmpDir);
            tmpDir.mkdirs();
            long zipSize = zip.length();
            try (FileInputStream fin = new FileInputStream(zip);
                 ZipInputStream zin = new ZipInputStream(new BufferedInputStream(fin))) {
                ZipEntry entry;
                byte[] buf = new byte[64 * 1024];
                while ((entry = zin.getNextEntry()) != null) {
                    if (cancel[lang]) throw new IOException("cancelled");
                    String name = entry.getName();
                    int slash = name.indexOf('/');
                    if (slash < 0 || slash == name.length() - 1) continue;
                    File target = new File(tmpDir, name.substring(slash + 1));
                    // Защита: файл не должен оказаться за пределами папки модели
                    if (!target.getCanonicalPath().startsWith(tmpDir.getCanonicalPath() + File.separator)) {
                        throw new IOException("bad zip entry");
                    }
                    if (entry.isDirectory()) {
                        target.mkdirs();
                        continue;
                    }
                    File parent = target.getParentFile();
                    if (parent != null) parent.mkdirs();
                    try (OutputStream out = new FileOutputStream(target)) {
                        int n;
                        while ((n = zin.read(buf)) != -1) out.write(buf, 0, n);
                    }
                    setProgress(lang, 85 + (int) (fin.getChannel().position() * 15 / Math.max(1, zipSize)));
                }
            }
            if (!new File(tmpDir, READY_MARK).createNewFile() && !new File(tmpDir, READY_MARK).exists()) {
                throw new IOException("cannot mark model");
            }

            // 3. Готовую папку ставим на место
            Transcriber.releaseModel(lang);
            deleteRecursive(modelDir(lang));
            if (!tmpDir.renameTo(modelDir(lang))) throw new IOException("rename failed");
            sizeCache[lang] = -1;
        } catch (IOException | RuntimeException e) {
            failed[lang] = !cancel[lang];   // отмена — не ошибка
            deleteRecursive(tmpDir);
        } finally {
            zip.delete();
            progress[lang] = -1;
            notifyChanged();
        }
    }

    private void setProgress(int lang, int value) {
        if (value != progress[lang]) {
            progress[lang] = value;
            notifyChanged();
        }
    }

    private void notifyChanged() {
        main.post(() -> {
            if (listener != null) listener.onModelsChanged();
        });
    }

    private static long sizeOf(File f) {
        if (!f.exists()) return 0;
        if (f.isFile()) return f.length();
        long sum = 0;
        File[] list = f.listFiles();
        if (list != null) for (File c : list) sum += sizeOf(c);
        return sum;
    }

    private static void deleteRecursive(File f) {
        File[] list = f.listFiles();
        if (list != null) for (File c : list) deleteRecursive(c);
        f.delete();
    }
}
