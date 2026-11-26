package com.ouou.voicerecorder;

import android.content.Context;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Проверка распознавания без микрофона: подаём заранее записанную речь (WAV, 16 кГц моно)
 * в тот же класс Transcriber, которым пользуется сервис записи.
 * Нужна скачанная модель (в приложении: Настройки → Распознавание речи).
 */
@RunWith(AndroidJUnit4.class)
public class TranscriberTest {

    private static final String TAG = "TranscriberTest";

    @Test
    public void recognizesEnglish() throws Exception {
        String text = transcribe(ModelManager.EN, "test_en.wav");
        // В файле диктуют цифры: "one zero zero zero one ..."
        assertTrue("got: " + text, text.toLowerCase().contains("zero"));
    }

    @Test
    public void recognizesRussian() throws Exception {
        String text = transcribe(ModelManager.RU, "test_ru.wav");
        // В файле: "Привет. Сегодня мы проверяем распознавание речи на русском языке."
        String lower = text.toLowerCase();
        assertTrue("got: " + text, lower.contains("речи") || lower.contains("русском"));
    }

    private String transcribe(int lang, String asset) throws Exception {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ModelManager models = ModelManager.get(app);
        assumeTrue("модель " + ModelManager.CODES[lang] + " не скачана", models.isInstalled(lang));

        Context testContext = InstrumentationRegistry.getInstrumentation().getContext();
        short[] pcm = WavReader.read(testContext.getAssets().open(asset));

        Transcriber t = new Transcriber(models.modelDir(lang), lang, 16000, null, null);
        t.start();
        // Подаём кусочками по 50 мс — как это делает сервис записи
        int chunk = 800;
        short[] buf = new short[chunk];
        for (int i = 0; i < pcm.length; i += chunk) {
            int n = Math.min(chunk, pcm.length - i);
            System.arraycopy(pcm, i, buf, 0, n);
            t.feed(buf, n);
        }
        String text = t.finishAndWait(60);
        Log.i(TAG, ModelManager.CODES[lang] + ": " + text);
        // Время слов должно идти по порядку и укладываться в длину файла
        java.util.List<Word> words = t.getWords();
        assertTrue("нет времени слов", !words.isEmpty());
        long durationMs = pcm.length * 1000L / 16000;
        for (int i = 0; i < words.size(); i++) {
            Word w = words.get(i);
            assertTrue(w.startMs <= w.endMs && w.endMs <= durationMs + 100);
            if (i > 0) assertTrue(words.get(i - 1).startMs <= w.startMs);
        }
        Log.i(TAG, "words: " + Word.toJson(words));
        return text;
    }
}
