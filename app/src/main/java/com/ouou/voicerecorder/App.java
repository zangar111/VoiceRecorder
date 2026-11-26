package com.ouou.voicerecorder;

import android.app.Application;

/**
 * Класс приложения: при запуске применяем выбранную тему.
 */
public class App extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Prefs.applyTheme(Prefs.getTheme(this));
        // Досылаем краткие содержания, которые ждали сети с прошлого запуска
        SummaryManager.get(this).processQueue();
    }
}
