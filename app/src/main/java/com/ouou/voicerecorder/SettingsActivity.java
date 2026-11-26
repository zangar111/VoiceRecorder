package com.ouou.voicerecorder;

import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.format.Formatter;
import android.view.View;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.IOException;

/**
 * Настройки: качество записи, распознавание речи (модели) и тема оформления.
 */
public class SettingsActivity extends AppCompatActivity implements ModelManager.Listener {

    private View[] presetRows;
    private View[] themeRows;
    private View asrOffRow;
    private View[] engineRows;
    private boolean onlineSupported;
    private final View[] modelBlocks = new View[3];   // строки KZ, RU, EN
    private ModelManager models;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_settings);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        findViewById(R.id.btnBack).setOnClickListener(v -> finish());
        models = ModelManager.get(this);

        // Порядок строк совпадает с номерами пресетов и тем в Prefs
        presetRows = new View[]{
                findViewById(R.id.presetSpeech),
                findViewById(R.id.presetStandard),
                findViewById(R.id.presetHigh)};
        themeRows = new View[]{
                findViewById(R.id.themeSystem),
                findViewById(R.id.themeLight),
                findViewById(R.id.themeDark)};

        for (int i = 0; i < presetRows.length; i++) {
            final int preset = i;
            presetRows[i].setOnClickListener(v -> {
                Prefs.setPreset(this, preset);
                select(presetRows, preset);
            });
        }
        for (int i = 0; i < themeRows.length; i++) {
            final int theme = i;
            themeRows[i].setOnClickListener(v -> {
                select(themeRows, theme);
                Prefs.setTheme(this, theme);   // экран пересоздастся в новой теме
            });
        }

        // Движок распознавания: Vosk или онлайн
        onlineSupported = Prefs.isOnlineAsrSupported(this);
        engineRows = new View[]{findViewById(R.id.engineVosk), findViewById(R.id.engineOnline)};
        TextView onlineSpec = findViewById(R.id.tvEngineOnlineSpec);
        if (!onlineSupported) {
            // Онлайн-движку нужен Android 13+ (звук передаётся распознавателю из нашей записи)
            onlineSpec.setText(Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                    ? R.string.engine_online_old : R.string.engine_online_missing);
            onlineSpec.setTextColor(ContextCompat.getColor(this, R.color.signal));
            engineRows[Prefs.ENGINE_ONLINE].setAlpha(0.5f);
        }
        for (int i = 0; i < engineRows.length; i++) {
            final int engine = i;
            engineRows[i].setOnClickListener(v -> {
                if (engine == Prefs.ENGINE_ONLINE && !onlineSupported) return;
                Prefs.setAsrEngine(this, engine);
                refreshModels();
            });
        }

        // Распознавание речи: язык
        asrOffRow = findViewById(R.id.asrOff);
        asrOffRow.setOnClickListener(v -> {
            Prefs.setAsrLang(this, Prefs.ASR_OFF);
            refreshModels();
        });
        modelBlocks[ModelManager.KZ] = findViewById(R.id.asrKz);
        modelBlocks[ModelManager.RU] = findViewById(R.id.asrRu);
        modelBlocks[ModelManager.EN] = findViewById(R.id.asrEn);
        for (int i = 0; i < 3; i++) {
            final int lang = i;
            View block = modelBlocks[i];
            ((TextView) block.findViewById(R.id.tvTitle)).setText(ModelManager.TITLES[i]);
            block.findViewById(R.id.row).setOnClickListener(v -> {
                Prefs.setAsrLang(this, lang);
                // Vosk, а модели ещё нет — сразу начинаем скачивать
                if (Prefs.getAsrEngine(this) == Prefs.ENGINE_VOSK && !models.isInstalled(lang)
                        && !models.isDownloading(lang)) models.download(lang);
                refreshModels();
            });
            block.findViewById(R.id.btnAction).setOnClickListener(v -> onModelAction(lang));
        }

        select(presetRows, Prefs.getPreset(this));
        select(themeRows, Prefs.getTheme(this));
        setupAi();
    }

    // ---------- ИИ: ключ DeepSeek ----------

    private boolean keyVisible = false;

    private void setupAi() {
        EditText etKey = findViewById(R.id.etApiKey);
        TextView btnShow = findViewById(R.id.btnShowKey);
        TextView tvStatus = findViewById(R.id.tvKeyStatus);
        View rowAuto = findViewById(R.id.rowAutoSummary);

        etKey.setText(Prefs.getOwnDeepSeekKey(this));
        // Поле пустое, но в сборку зашит ключ — подсказываем, что он будет использован
        if (Prefs.hasBuiltInKey()) etKey.setHint(R.string.ai_key_builtin);
        // Ключ сохраняем при каждом изменении; если он появился — досылаем очередь
        etKey.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                Prefs.setDeepSeekKey(SettingsActivity.this, s.toString());
                tvStatus.setText("");
            }
        });

        // Показать / скрыть ключ
        btnShow.setOnClickListener(v -> {
            keyVisible = !keyVisible;
            etKey.setInputType(InputType.TYPE_CLASS_TEXT | (keyVisible
                    ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    : InputType.TYPE_TEXT_VARIATION_PASSWORD));
            etKey.setSelection(etKey.length());
            btnShow.setText(keyVisible ? R.string.ai_key_hide : R.string.ai_key_show);
        });

        // Проверка ключа маленьким запросом (в фоне)
        findViewById(R.id.btnCheckKey).setOnClickListener(v -> {
            String key = Prefs.getDeepSeekKey(this);
            if (key.isEmpty()) {
                showKeyStatus(tvStatus, getString(R.string.ai_key_empty), false);
                return;
            }
            showKeyStatus(tvStatus, getString(R.string.ai_checking), true);
            new Thread(() -> {
                String text;
                boolean ok = false;
                try {
                    DeepSeekClient.ping(key);
                    text = getString(R.string.ai_check_ok);
                    ok = true;
                } catch (IOException e) {
                    text = getString(R.string.ai_check_offline);
                } catch (DeepSeekClient.ApiException e) {
                    text = getString(R.string.ai_check_fail, e.getMessage());
                }
                final String t = text;
                final boolean good = ok;
                runOnUiThread(() -> {
                    showKeyStatus(tvStatus, t, good);
                    if (good) SummaryManager.get(this).processQueue();   // ключ верный — досылаем очередь
                });
            }, "deepseek-check").start();
        });

        rowAuto.setSelected(Prefs.isAutoSummary(this));
        rowAuto.setOnClickListener(v -> {
            boolean on = !Prefs.isAutoSummary(this);
            Prefs.setAutoSummary(this, on);
            rowAuto.setSelected(on);
        });
    }

    private void showKeyStatus(TextView tv, String text, boolean good) {
        tv.setText(text);
        tv.setTextColor(ContextCompat.getColor(this, good ? R.color.ink : R.color.signal));
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Вышли из настроек — вдруг ввели ключ: пробуем обработать очередь
        SummaryManager.get(this).processQueue();
    }

    @Override
    protected void onStart() {
        super.onStart();
        models.setListener(this);
        refreshModels();
    }

    @Override
    protected void onStop() {
        super.onStop();
        models.setListener(null);   // загрузка продолжится в фоне
    }

    @Override
    public void onModelsChanged() {
        refreshModels();
    }

    // Кнопка справа: скачать / отменить / удалить
    private void onModelAction(int lang) {
        if (models.isDownloading(lang)) {
            models.cancel(lang);
        } else if (models.isInstalled(lang)) {
            if (RecorderService.activePath != null) {
                Toast.makeText(this, R.string.model_busy, Toast.LENGTH_SHORT).show();
                return;
            }
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.model_delete_title)
                    .setMessage(ModelManager.TITLES[lang] + "\n\n" + getString(R.string.model_delete_message))
                    .setNegativeButton(R.string.cancel, null)
                    .setPositiveButton(R.string.model_delete, (d, w) -> models.delete(lang))
                    .show();
        } else {
            models.download(lang);
        }
    }

    private void refreshModels() {
        int selected = Prefs.getAsrLang(this);
        int engine = Prefs.getAsrEngine(this);
        if (engine == Prefs.ENGINE_ONLINE && !onlineSupported) engine = Prefs.ENGINE_VOSK;
        boolean online = engine == Prefs.ENGINE_ONLINE;
        select(engineRows, engine);
        ((TextView) findViewById(R.id.tvAsrNote)).setText(online ? R.string.asr_note_online : R.string.asr_note);
        asrOffRow.setSelected(selected == Prefs.ASR_OFF);
        for (int i = 0; i < 3; i++) {
            View block = modelBlocks[i];
            TextView status = block.findViewById(R.id.tvStatus);
            TextView action = block.findViewById(R.id.btnAction);
            ProgressBar bar = block.findViewById(R.id.progress);
            block.findViewById(R.id.row).setSelected(selected == i);

            int color = R.color.ink_muted;
            // Онлайн: модели не нужны — ни кнопок, ни полоски загрузки
            action.setVisibility(online ? View.GONE : View.VISIBLE);
            if (online) {
                bar.setVisibility(View.GONE);
                status.setText(getString(R.string.online_lang_status, ModelManager.TAGS[i]));
                status.setTextColor(ContextCompat.getColor(this, color));
                continue;
            }
            if (models.isDownloading(i)) {
                int p = models.getProgress(i);
                status.setText(getString(p < 85 ? R.string.model_loading : R.string.model_unpacking, p));
                action.setText(R.string.model_cancel);
                bar.setVisibility(View.VISIBLE);
                bar.setProgress(p);
            } else {
                bar.setVisibility(View.GONE);
                if (models.isInstalled(i)) {
                    status.setText(getString(R.string.model_ready,
                            Formatter.formatShortFileSize(this, models.installedSize(i))));
                    action.setText(R.string.model_delete);
                } else if (models.hasFailed(i)) {
                    status.setText(R.string.model_failed);
                    action.setText(R.string.model_download);
                    color = R.color.signal;
                } else {
                    status.setText(getString(R.string.model_not_loaded, ModelManager.DOWNLOAD_MB[i]));
                    action.setText(R.string.model_download);
                }
            }
            status.setTextColor(ContextCompat.getColor(this, color));
        }
    }

    // Отмечаем выбранную строку (квадратик становится красным)
    private void select(View[] rows, int index) {
        for (int i = 0; i < rows.length; i++) {
            rows[i].setSelected(i == index);
        }
    }
}
