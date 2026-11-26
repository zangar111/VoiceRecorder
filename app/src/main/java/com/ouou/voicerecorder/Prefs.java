package com.ouou.voicerecorder;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.appcompat.app.AppCompatDelegate;

/**
 * Настройки приложения, сохранённые в SharedPreferences.
 */
public final class Prefs {

    private static final String FILE = "settings";
    private static final String KEY_PRESET = "preset";
    private static final String KEY_THEME = "theme";

    // Пресеты качества: 0 — речь, 1 — стандарт, 2 — высокое
    public static final int PRESET_SPEECH = 0;
    public static final int PRESET_STANDARD = 1;
    public static final int PRESET_HIGH = 2;

    public static final int[] BITRATE = {64000, 128000, 192000};      // бит в секунду
    public static final int[] SAMPLE_RATE = {22050, 44100, 48000};    // Гц
    public static final int[] CHANNELS = {1, 1, 2};                   // моно / стерео

    // Тема: 0 — как в системе, 1 — светлая, 2 — тёмная
    public static final int THEME_SYSTEM = 0;
    public static final int THEME_LIGHT = 1;
    public static final int THEME_DARK = 2;

    private Prefs() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static int getPreset(Context c) {
        return sp(c).getInt(KEY_PRESET, PRESET_STANDARD);
    }

    public static void setPreset(Context c, int preset) {
        sp(c).edit().putInt(KEY_PRESET, preset).apply();
    }

    // Язык распознавания: -1 — выключено, иначе ModelManager.KZ / RU / EN
    public static final int ASR_OFF = -1;
    private static final String KEY_ASR = "asr_lang";

    public static int getAsrLang(Context c) {
        return sp(c).getInt(KEY_ASR, ASR_OFF);
    }

    public static void setAsrLang(Context c, int lang) {
        sp(c).edit().putInt(KEY_ASR, lang).apply();
    }

    // Движок распознавания: Vosk (без интернета) или онлайн (системный, обычно Google)
    public static final int ENGINE_VOSK = 0;
    public static final int ENGINE_ONLINE = 1;
    private static final String KEY_ENGINE = "asr_engine";

    public static int getAsrEngine(Context c) {
        return sp(c).getInt(KEY_ENGINE, ENGINE_VOSK);
    }

    public static void setAsrEngine(Context c, int engine) {
        sp(c).edit().putInt(KEY_ENGINE, engine).apply();
    }

    /** Можно ли распознавать язык lang выбранным движком прямо сейчас (модель скачана / движок есть). */
    public static boolean isAsrReady(Context c, int engine, int lang) {
        if (lang == ASR_OFF) return false;
        if (engine == ENGINE_ONLINE) return isOnlineAsrSupported(c);
        return ModelManager.get(c).isInstalled(lang);
    }

    /** Онлайн-движок есть на этом устройстве? Нужен Android 13+: звук ему отдаём из своей записи. */
    public static boolean isOnlineAsrSupported(Context c) {
        return android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
                && android.speech.SpeechRecognizer.isRecognitionAvailable(c);
    }

    // Скорость воспроизведения
    public static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f};
    private static final String KEY_SPEED = "speed";

    public static int getSpeedIndex(Context c) {
        return sp(c).getInt(KEY_SPEED, 2);   // по умолчанию 1×
    }

    public static void setSpeedIndex(Context c, int index) {
        sp(c).edit().putInt(KEY_SPEED, index).apply();
    }

    // ---------- ИИ (DeepSeek) ----------
    // Ключ лежит в отдельном файле secret.xml, который исключён из резервных копий
    private static final String SECRET_FILE = "secret";
    private static final String KEY_DEEPSEEK = "deepseek_key";
    private static final String KEY_AUTO_SUMMARY = "auto_summary";

    /** Ключ для запросов: введённый в Настройках, а если поле пустое — встроенный из local.properties. */
    public static String getDeepSeekKey(Context c) {
        String own = getOwnDeepSeekKey(c);
        return own.isEmpty() ? BuildConfig.DEEPSEEK_API_KEY : own;
    }

    /** Только ключ, введённый пользователем (встроенный в поле не показываем). */
    public static String getOwnDeepSeekKey(Context c) {
        return c.getSharedPreferences(SECRET_FILE, Context.MODE_PRIVATE).getString(KEY_DEEPSEEK, "");
    }

    public static boolean hasBuiltInKey() {
        return !BuildConfig.DEEPSEEK_API_KEY.isEmpty();
    }

    public static void setDeepSeekKey(Context c, String key) {
        c.getSharedPreferences(SECRET_FILE, Context.MODE_PRIVATE).edit()
                .putString(KEY_DEEPSEEK, key.trim()).apply();
    }

    public static boolean isAutoSummary(Context c) {
        return sp(c).getBoolean(KEY_AUTO_SUMMARY, true);
    }

    public static void setAutoSummary(Context c, boolean on) {
        sp(c).edit().putBoolean(KEY_AUTO_SUMMARY, on).apply();
    }

    public static int getTheme(Context c) {
        return sp(c).getInt(KEY_THEME, THEME_SYSTEM);
    }

    public static void setTheme(Context c, int theme) {
        sp(c).edit().putInt(KEY_THEME, theme).apply();
        applyTheme(theme);
    }

    // Переключаем светлую/тёмную тему для всего приложения
    public static void applyTheme(int theme) {
        int mode;
        if (theme == THEME_LIGHT) mode = AppCompatDelegate.MODE_NIGHT_NO;
        else if (theme == THEME_DARK) mode = AppCompatDelegate.MODE_NIGHT_YES;
        else mode = AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        AppCompatDelegate.setDefaultNightMode(mode);
    }

    // Короткое описание текущего пресета для экрана записи
    public static String describe(Context c) {
        int p = getPreset(c);
        int[] ids = {R.string.preset_speech_spec, R.string.preset_standard_spec, R.string.preset_high_spec};
        return c.getString(ids[p]);
    }
}
