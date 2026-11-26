package com.ouou.voicerecorder;

import androidx.annotation.Nullable;

/**
 * Общий вид движка распознавания «на лету»: Vosk (Transcriber) или онлайн (OnlineTranscriber).
 * Сервис записи отдаёт звук в feed() и не знает, какой движок работает.
 */
public interface SpeechEngine {

    /** Вызывается в главном потоке, когда текст изменился. */
    interface Callback {
        void onText(String finalText, String partial);
    }

    void start();

    /** Кусочек звука 16 кГц моно. Вызывается из потока записи. */
    void feed(short[] pcm, int count);

    /** Закончить; afterSave выполнится в фоне, когда .txt уже записан. keep=false — удалить файлы. */
    void finish(boolean keep, @Nullable Runnable afterSave);
}
