package com.ouou.voicerecorder;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Экран записи. Сама запись идёт в RecorderService,
 * а этот экран только показывает состояние и отправляет команды.
 */
public class MainActivity extends AppCompatActivity implements RecorderService.Listener {

    private static final int REQUEST_PERMISSIONS = 100;
    private static final int TICK_MS = 1000 / WaveformView.SAMPLES_PER_SECOND;   // 50 мс

    private RecorderService service;   // null, пока не подключились

    private TextView tvState, tvTimer, tvTenths, tvFile, tvFormat, tvPauseLabel, tvRecordLabel;
    private TextView tvLang, tvTranscript;
    private ScrollView scrollTranscript;
    private String lastFinal = "", lastPartial = "";   // текст последней записи
    private View lamp;
    private WaveformView waveform;
    private GlyphButton btnRecord, btnPause, btnList;
    private TextView tvListLabel;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private int tickCount = 0;

    // Каждые 50 мс: берём громкость для волны и обновляем таймер
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (service != null) {
                int state = service.getState();
                if (state == RecorderService.STATE_RECORDING) {
                    waveform.addAmplitude(service.getMaxAmplitude());
                    lamp.setAlpha(1f);
                } else if (state == RecorderService.STATE_PAUSED) {
                    // На паузе лампочка мигает раз в полсекунды
                    lamp.setAlpha((tickCount / 10) % 2 == 0 ? 1f : 0.15f);
                }
                showTime(service.getElapsedMs());
            }
            tickCount++;
            handler.postDelayed(this, TICK_MS);
        }
    };

    // Подключение к сервису записи
    private final ServiceConnection connection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((RecorderService.LocalBinder) binder).getService();
            service.setListener(MainActivity.this);
            render(service.getState());
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            service = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_main);
        // Отступы, чтобы элементы не залезали под статус-бар и навигацию
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        tvState = findViewById(R.id.tvState);
        tvTimer = findViewById(R.id.tvTimer);
        tvTenths = findViewById(R.id.tvTenths);
        tvFile = findViewById(R.id.tvFile);
        tvFormat = findViewById(R.id.tvFormat);
        tvPauseLabel = findViewById(R.id.tvPauseLabel);
        tvRecordLabel = findViewById(R.id.tvRecordLabel);
        tvListLabel = findViewById(R.id.tvListLabel);
        btnList = findViewById(R.id.btnList);
        lamp = findViewById(R.id.lamp);
        waveform = findViewById(R.id.waveform);
        btnRecord = findViewById(R.id.btnRecord);
        btnPause = findViewById(R.id.btnPause);
        tvLang = findViewById(R.id.tvLang);
        tvTranscript = findViewById(R.id.tvTranscript);
        scrollTranscript = findViewById(R.id.scrollTranscript);

        btnRecord.setOnClickListener(v -> onRecordClick());
        btnPause.setOnClickListener(v -> {
            if (service != null) service.togglePause();
        });
        // Правая кнопка: во время записи — «Метка», в остальное время — список записей
        btnList.setOnClickListener(v -> {
            if (service != null && service.getState() != RecorderService.STATE_IDLE) {
                service.addMark();
                waveform.addMark();
            } else {
                startActivity(new Intent(this, RecordingsActivity.class));
            }
        });
        findViewById(R.id.btnSettings).setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));

        render(RecorderService.STATE_IDLE);
    }

    @Override
    protected void onStart() {
        super.onStart();
        // Подключаемся к сервису (если он уже пишет — узнаем его состояние)
        bindService(new Intent(this, RecorderService.class), connection, Context.BIND_AUTO_CREATE);
        handler.post(tick);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Пресет и язык могли поменяться в настройках
        renderTranscript();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Запись при этом НЕ останавливается — её ведёт сервис
        handler.removeCallbacks(tick);
        if (service != null) {
            service.setListener(null);
            service = null;
        }
        unbindService(connection);
    }

    // ---------- Кнопки ----------

    private void onRecordClick() {
        if (service != null && service.getState() != RecorderService.STATE_IDLE) {
            service.stopRecording();
            return;
        }
        String[] missing = missingPermissions();
        if (missing.length > 0) {
            ActivityCompat.requestPermissions(this, missing, REQUEST_PERMISSIONS);
        } else {
            startRecording();
        }
    }

    private void startRecording() {
        waveform.clear();
        lastFinal = "";
        lastPartial = "";
        Intent i = new Intent(this, RecorderService.class).setAction(RecorderService.ACTION_START);
        ContextCompat.startForegroundService(this, i);
    }

    // Микрофон обязателен, уведомления (Android 13+) — желательны
    private String[] missingPermissions() {
        List<String> list = new ArrayList<>();
        if (!granted(Manifest.permission.RECORD_AUDIO)) list.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && !granted(Manifest.permission.POST_NOTIFICATIONS)) {
            list.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        return list.toArray(new String[0]);
    }

    private boolean granted(String permission) {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_PERMISSIONS) return;
        if (granted(Manifest.permission.RECORD_AUDIO)) {
            startRecording();
        } else {
            Toast.makeText(this, R.string.no_mic, Toast.LENGTH_LONG).show();
        }
    }

    // ---------- События от сервиса ----------

    @Override
    public void onStateChanged(int state) {
        render(state);
    }

    @Override
    public void onSaved(@Nullable File file) {
        if (file != null) {
            tvFile.setText(getString(R.string.saved_prefix) + " " + file.getName());
        } else {
            tvFile.setText(R.string.too_short);
        }
    }

    @Override
    public void onTranscript(String finalText, String partial) {
        lastFinal = finalText;
        lastPartial = partial;
        renderTranscript();
    }

    @Override
    public void onError() {
        Toast.makeText(this, R.string.record_error, Toast.LENGTH_LONG).show();
        render(RecorderService.STATE_IDLE);
    }

    // ---------- Отрисовка состояния ----------

    private void render(int state) {
        boolean idle = state == RecorderService.STATE_IDLE;
        boolean recording = state == RecorderService.STATE_RECORDING;

        // Главная кнопка: точка «запись» или квадрат «стоп»
        btnRecord.setGlyph(idle ? GlyphButton.DOT : GlyphButton.STOP);
        tvRecordLabel.setText(idle ? R.string.btn_record : R.string.btn_stop);

        // Пауза доступна только во время записи; на паузе значок — точка «продолжить»
        btnPause.setEnabled(!idle);
        btnPause.setGlyph(state == RecorderService.STATE_PAUSED ? GlyphButton.DOT : GlyphButton.PAUSE);
        tvPauseLabel.setText(state == RecorderService.STATE_PAUSED ? R.string.btn_resume : R.string.btn_pause);
        tvPauseLabel.setAlpha(idle ? 0.4f : 1f);

        // Правая кнопка: флажок «Метка» с количеством или список записей
        btnList.setGlyph(idle ? GlyphButton.LIST : GlyphButton.MARK);
        int marks = (!idle && service != null) ? service.getMarkCount() : 0;
        tvListLabel.setText(idle ? getString(R.string.btn_list)
                : getString(R.string.btn_mark) + (marks > 0 ? " · " + marks : ""));

        waveform.setActive(recording);

        int color = ContextCompat.getColor(this, idle ? R.color.ink_muted : R.color.signal);
        tvState.setTextColor(color);
        if (idle) {
            tvState.setText(R.string.state_ready);
            lamp.setAlpha(0.25f);
            tvTimer.setTextColor(ContextCompat.getColor(this, R.color.ink));
        } else {
            tvState.setText(recording ? R.string.state_recording : R.string.state_paused);
            File f = service != null ? service.getFile() : null;
            if (f != null) tvFile.setText(f.getName());
        }
        if (idle && service == null) showTime(0);
        if (!idle && service != null) {
            lastFinal = service.getTranscriptFinal();
            lastPartial = service.getTranscriptPartial();
        }
        renderTranscript();
    }

    // ---------- Распознанный текст ----------

    private void renderTranscript() {
        boolean active = service != null && service.getState() != RecorderService.STATE_IDLE;
        // Язык и движок: во время записи — те, с которыми она идёт; иначе — из настроек
        int lang = active ? service.getAsrLang() : Prefs.getAsrLang(this);
        int engine = active ? service.getAsrEngine() : Prefs.getAsrEngine(this);
        boolean online = engine == Prefs.ENGINE_ONLINE;
        boolean hasModel = Prefs.isAsrReady(this, engine, lang);

        tvFormat.setText(active && service.getAsrLang() != Prefs.ASR_OFF
                ? getString(online ? R.string.asr_format_online : R.string.asr_format)
                : Prefs.describe(this));

        tvLang.setVisibility(lang != Prefs.ASR_OFF ? View.VISIBLE : View.INVISIBLE);
        if (lang != Prefs.ASR_OFF) tvLang.setText(ModelManager.CODES[lang]);
        int muted = ContextCompat.getColor(this, R.color.ink_muted);

        // Нет модели или распознавание выключено — тихая подсказка со ссылкой в настройки
        if (!hasModel || (active && service.getAsrLang() == Prefs.ASR_OFF)) {
            tvTranscript.setText(lang == Prefs.ASR_OFF
                    ? getString(R.string.asr_off_hint)
                    : online ? getString(R.string.asr_no_online_hint)
                    : getString(R.string.asr_no_model_hint, ModelManager.TITLES[lang]));
            tvTranscript.setTextColor(muted);
            tvTranscript.setOnClickListener(v ->
                    startActivity(new Intent(this, SettingsActivity.class)));
            return;
        }
        tvTranscript.setOnClickListener(null);
        tvTranscript.setClickable(false);

        if (lastFinal.isEmpty() && lastPartial.isEmpty()) {
            tvTranscript.setText(active ? R.string.asr_waiting : R.string.asr_ready);
            tvTranscript.setTextColor(muted);
            return;
        }
        // Окончательный текст — обычным цветом, текущая фраза — бледнее
        SpannableStringBuilder sb = new SpannableStringBuilder(lastFinal);
        if (!lastPartial.isEmpty()) {
            if (sb.length() > 0) sb.append(' ');
            int start = sb.length();
            sb.append(lastPartial);
            sb.setSpan(new ForegroundColorSpan(muted), start, sb.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        tvTranscript.setTextColor(ContextCompat.getColor(this, R.color.ink));
        tvTranscript.setText(sb);
        // Прокручиваем вниз, к последним словам
        scrollTranscript.post(() -> scrollTranscript.fullScroll(View.FOCUS_DOWN));
    }

    private void showTime(long ms) {
        tvTimer.setText(TimeFormat.clock(ms));
        tvTenths.setText(TimeFormat.tenths(ms));
    }
}
