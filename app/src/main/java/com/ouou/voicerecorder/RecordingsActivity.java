package com.ouou.voicerecorder;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.media.MediaMetadataRetriever;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextWatcher;
import android.text.method.LinkMovementMethod;
import android.text.method.ScrollingMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.graphics.Typeface;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.DividerItemDecoration;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Список записей: поиск, воспроизведение с «караоке» и метками,
 * скорость, переименование, удаление, отправка.
 */
public class RecordingsActivity extends AppCompatActivity
        implements RecordingsAdapter.Callbacks, SummaryManager.Listener {

    // Краткое содержание от ИИ в плеере
    private View summaryPanel;
    private TextView tvSummary, btnSummaryRegen, btnSummaryCopy;
    private boolean summaryExpanded = false;

    private RecordingsAdapter adapter;
    private final List<Recording> all = new ArrayList<>();   // все записи (без фильтра)
    private String query = "";

    private TextView tvEmpty, tvCount, tvPlayerName, tvPlayerTime, btnSpeed;
    private View player, btnClearSearch;
    private GlyphButton btnPlay;
    private MarkedSeekBar seek;
    private View textPanel, marksScroll;
    private LinearLayout marksList;
    private TextView tvPlayerText, btnTextExpand;
    private boolean textExpanded = false;

    // Длительность файлов читаем в фоне, чтобы не тормозить экран
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private MediaPlayer mediaPlayer;
    private Recording playing;

    // Караоке: слова с временем и выделение текущего слова
    private List<Word> words = new ArrayList<>();
    private int karaokeState = Integer.MIN_VALUE;   // чтобы не перерисовывать без изменений
    private ForegroundColorSpan spokenSpan;         // уже прозвучавший текст — тёмный
    private BackgroundColorSpan currentSpan;        // слово, которое звучит сейчас

    // Обновляем ползунок, время и караоке 20 раз в секунду
    private final Runnable progressTick = new Runnable() {
        @Override
        public void run() {
            if (mediaPlayer != null) {
                int pos = mediaPlayer.getCurrentPosition();
                seek.setProgress(pos);
                showPlayerTime(pos);
                updateKaraoke(pos);
                handler.postDelayed(this, 50);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_recordings);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.ime());   // клавиатура не закрывает список
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        tvEmpty = findViewById(R.id.tvEmpty);
        tvCount = findViewById(R.id.tvCount);
        player = findViewById(R.id.player);
        tvPlayerName = findViewById(R.id.tvPlayerName);
        tvPlayerTime = findViewById(R.id.tvPlayerTime);
        btnPlay = findViewById(R.id.btnPlay);
        seek = findViewById(R.id.seek);
        btnSpeed = findViewById(R.id.btnSpeed);
        marksScroll = findViewById(R.id.marksScroll);
        marksList = findViewById(R.id.marksList);
        textPanel = findViewById(R.id.textPanel);
        tvPlayerText = findViewById(R.id.tvPlayerText);
        btnTextExpand = findViewById(R.id.btnTextExpand);
        btnClearSearch = findViewById(R.id.btnClearSearch);

        int signal = ContextCompat.getColor(this, R.color.signal);
        spokenSpan = new ForegroundColorSpan(ContextCompat.getColor(this, R.color.ink));
        currentSpan = new BackgroundColorSpan(ColorUtils.setAlphaComponent(signal, 0x40));

        findViewById(R.id.btnBack).setOnClickListener(v -> finish());

        RecyclerView list = findViewById(R.id.list);
        list.setLayoutManager(new LinearLayoutManager(this));
        DividerItemDecoration divider = new DividerItemDecoration(this, DividerItemDecoration.VERTICAL);
        divider.setDrawable(ContextCompat.getDrawable(this, R.drawable.divider_hairline));
        list.addItemDecoration(divider);
        adapter = new RecordingsAdapter(this);
        list.setAdapter(adapter);

        // Поиск: фильтруем при каждом изменении текста
        EditText etSearch = findViewById(R.id.etSearch);
        etSearch.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                query = s.toString().trim().toLowerCase();
                btnClearSearch.setVisibility(query.isEmpty() ? View.GONE : View.VISIBLE);
                applyFilter();
            }
        });
        btnClearSearch.setOnClickListener(v -> etSearch.setText(""));
        // Кнопка «Найти» на клавиатуре прячет клавиатуру, чтобы были видны результаты
        etSearch.setOnEditorActionListener((v, actionId, event) -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            v.clearFocus();
            return true;
        });

        btnPlay.setOnClickListener(v -> togglePlay());
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (fromUser && mediaPlayer != null) {
                    mediaPlayer.seekTo(progress);
                    showPlayerTime(progress);
                    updateKaraoke(progress);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });

        // Скорость: каждое нажатие — следующее значение по кругу
        showSpeed();
        btnSpeed.setOnClickListener(v -> {
            int i = (Prefs.getSpeedIndex(this) + 1) % Prefs.SPEEDS.length;
            Prefs.setSpeedIndex(this, i);
            showSpeed();
            applySpeed();
        });

        summaryPanel = findViewById(R.id.summaryPanel);
        tvSummary = findViewById(R.id.tvSummary);
        btnSummaryRegen = findViewById(R.id.btnSummaryRegen);
        btnSummaryCopy = findViewById(R.id.btnSummaryCopy);
        btnSummaryRegen.setOnClickListener(v -> {
            if (playing != null) SummaryManager.get(this).enqueue(playing.file);
        });
        btnSummaryCopy.setOnClickListener(v -> copySummary());
        tvSummary.setOnClickListener(v -> {
            summaryExpanded = !summaryExpanded;
            tvSummary.setMaxLines(summaryExpanded ? 40 : 3);
        });

        btnTextExpand.setOnClickListener(v -> setTextExpanded(!textExpanded));
        findViewById(R.id.btnTextCopy).setOnClickListener(v -> copyText());
        findViewById(R.id.btnTextShare).setOnClickListener(v -> shareText());
    }

    @Override
    protected void onStart() {
        super.onStart();
        SummaryManager.get(this).setListener(this);
        loadRecordings();
    }

    @Override
    protected void onStop() {
        super.onStop();
        SummaryManager.get(this).setListener(null);
        stopPlayer();   // при уходе с экрана звук останавливается
    }

    // Очередь ИИ что-то обработала — обновляем список и блок «Кратко»
    @Override
    public void onSummariesChanged() {
        loadRecordings();
        if (playing != null) showSummary(playing);
    }

    @Override
    public void onSummaryRetry(Recording r) {
        SummaryManager.get(this).enqueue(r.file);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        executor.shutdown();
    }

    // ---------- Загрузка списка и поиск ----------

    private void loadRecordings() {
        File dir = getExternalFilesDir(Environment.DIRECTORY_MUSIC);
        executor.execute(() -> {
            List<Recording> result = new ArrayList<>();
            File[] files = dir != null ? dir.listFiles() : null;
            if (files != null) {
                for (File f : files) {
                    // Пропускаем файл, который сейчас записывается
                    if (!f.getName().endsWith(".m4a") || f.getAbsolutePath().equals(RecorderService.activePath)) {
                        continue;
                    }
                    result.add(new Recording(f, readDuration(f)));
                }
            }
            // Новые записи — сверху; номер «дорожки» — по порядку записи
            result.sort((a, b) -> Long.compare(b.date, a.date));
            for (int i = 0; i < result.size(); i++) result.get(i).number = result.size() - i;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                all.clear();
                all.addAll(result);
                applyFilter();
            });
        });
    }

    private long readDuration(File f) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(f.getAbsolutePath());
            String d = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            return d != null ? Long.parseLong(d) : 0;
        } catch (RuntimeException e) {
            return 0;   // повреждённый файл
        } finally {
            try {
                mmr.release();
            } catch (Exception ignored) {
            }
        }
    }

    // Оставляем записи, у которых строка поиска есть в названии или в тексте
    private void applyFilter() {
        List<Recording> shown = new ArrayList<>();
        for (Recording r : all) {
            if (query.isEmpty() || r.name.toLowerCase().contains(query)
                    || r.transcript.toLowerCase().contains(query)) {
                shown.add(r);
            }
        }
        adapter.setItems(shown, query);
        tvEmpty.setText(all.isEmpty() ? R.string.empty_list : R.string.search_empty);
        tvEmpty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        tvCount.setText(String.format(Locale.US, "%02d", shown.size()));
    }

    // ---------- Нажатия на строки ----------

    @Override
    public void onItemClick(Recording r) {
        if (playing != null && playing.file.equals(r.file)) {
            togglePlay();
            return;
        }
        startPlayer(r);
        // Открыли из поиска — переходим к первому слову, где встречается запрос
        if (!query.isEmpty() && mediaPlayer != null) {
            String first = query.split("\\s+")[0];
            for (Word w : words) {
                if (w.text.toLowerCase().contains(first)) {
                    seekTo(w.startMs);
                    break;
                }
            }
        }
    }

    @Override
    public void onMoreClick(Recording r, View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 1, 0, R.string.menu_rename);
        menu.getMenu().add(0, 2, 1, R.string.menu_share);
        menu.getMenu().add(0, 3, 2, R.string.menu_delete);
        // Для записей с текстом (в том числе старых) — краткое содержание по запросу
        if (!r.transcript.isEmpty()) menu.getMenu().add(0, 4, 3, R.string.menu_summary);
        menu.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    askRename(r);
                    return true;
                case 2:
                    share(r);
                    return true;
                case 3:
                    askDelete(r);
                    return true;
                case 4:
                    SummaryManager.get(this).enqueue(r.file);
                    return true;
            }
            return false;
        });
        menu.show();
    }

    // ---------- Плеер ----------

    private void startPlayer(Recording r) {
        stopPlayer();
        mediaPlayer = new MediaPlayer();
        try {
            mediaPlayer.setDataSource(r.file.getAbsolutePath());
            mediaPlayer.prepare();
        } catch (IOException | RuntimeException e) {
            mediaPlayer.release();
            mediaPlayer = null;
            Toast.makeText(this, R.string.play_error, Toast.LENGTH_SHORT).show();
            return;
        }
        // Когда дослушали — возвращаемся в начало и ставим значок «play»
        mediaPlayer.setOnCompletionListener(mp -> {
            mp.seekTo(0);
            seek.setProgress(0);
            showPlayerTime(0);
            updateKaraoke(0);
            btnPlay.setGlyph(GlyphButton.PLAY);
        });
        mediaPlayer.start();
        applySpeed();
        playing = r;

        player.setVisibility(View.VISIBLE);
        tvPlayerName.setText(r.name);
        int duration = mediaPlayer.getDuration();
        seek.setMax(duration);
        seek.setProgress(0);
        seek.setMarks(r.marks, duration);
        btnPlay.setGlyph(GlyphButton.PAUSE);
        adapter.setPlaying(r.file.getAbsolutePath());

        words = Word.load(Recording.wordsFile(r.file));
        summaryExpanded = false;
        tvSummary.setMaxLines(3);
        showSummary(r);
        showText(r);
        showMarks(r);
        handler.post(progressTick);
    }

    private void togglePlay() {
        if (mediaPlayer == null) return;
        if (mediaPlayer.isPlaying()) {
            mediaPlayer.pause();
            btnPlay.setGlyph(GlyphButton.PLAY);
        } else {
            mediaPlayer.start();
            applySpeed();
            btnPlay.setGlyph(GlyphButton.PAUSE);
        }
    }

    private void seekTo(long ms) {
        if (mediaPlayer == null) return;
        mediaPlayer.seekTo((int) ms);
        seek.setProgress((int) ms);
        showPlayerTime((int) ms);
        updateKaraoke(ms);
    }

    private void stopPlayer() {
        handler.removeCallbacks(progressTick);
        if (mediaPlayer != null) {
            mediaPlayer.release();
            mediaPlayer = null;
        }
        playing = null;
        words = new ArrayList<>();
        player.setVisibility(View.GONE);
        adapter.setPlaying(null);
    }

    private void showPlayerTime(int pos) {
        int total = mediaPlayer != null ? mediaPlayer.getDuration() : 0;
        tvPlayerTime.setText(TimeFormat.clock(pos) + " / " + TimeFormat.clock(total));
    }

    // ---------- Скорость ----------

    private void showSpeed() {
        float s = Prefs.SPEEDS[Prefs.getSpeedIndex(this)];
        String text = (s == (int) s) ? String.valueOf((int) s) : String.valueOf(s);
        btnSpeed.setText(text + "×");
    }

    // Скорость меняем только во время игры: на паузе setPlaybackParams сам запускает звук
    private void applySpeed() {
        if (mediaPlayer == null || !mediaPlayer.isPlaying()) return;
        try {
            mediaPlayer.setPlaybackParams(mediaPlayer.getPlaybackParams()
                    .setSpeed(Prefs.SPEEDS[Prefs.getSpeedIndex(this)]));
        } catch (RuntimeException ignored) {
            // устройство не поддерживает эту скорость
        }
    }

    // ---------- Метки ----------

    private void showMarks(Recording r) {
        marksList.removeAllViews();
        marksScroll.setVisibility(r.marks.isEmpty() ? View.GONE : View.VISIBLE);
        int signal = ContextCompat.getColor(this, R.color.signal);
        LayoutInflater inflater = getLayoutInflater();
        for (long m : r.marks) {
            TextView chip = (TextView) inflater.inflate(R.layout.item_mark_chip, marksList, false);
            // Время — красным, рядом слова, которые звучат в этот момент
            SpannableStringBuilder sb = new SpannableStringBuilder(TimeFormat.clock(m));
            sb.setSpan(new ForegroundColorSpan(signal), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            String near = wordsNear(m);
            if (!near.isEmpty()) sb.append("  ").append(near);
            chip.setText(sb);
            chip.setOnClickListener(v -> seekTo(Math.max(0, m - 1000)));   // на секунду раньше
            marksList.addView(chip);
        }
    }

    // Три слова, звучащие около момента ms
    private String wordsNear(long ms) {
        if (words.isEmpty()) return "";
        int i = Math.max(0, Word.indexAt(words, ms));
        StringBuilder sb = new StringBuilder();
        for (int k = i; k < Math.min(words.size(), i + 3); k++) {
            if (sb.length() > 0) sb.append(' ');
            sb.append(words.get(k).text);
        }
        return sb + "…";
    }

    // ---------- Краткое содержание ----------

    private void showSummary(Recording r) {
        // Блок показываем, только если есть что пересказывать
        summaryPanel.setVisibility(r.transcript.isEmpty() ? View.GONE : View.VISIBLE);
        Summary s = Summary.load(r.file);
        int muted = ContextCompat.getColor(this, R.color.ink_muted);
        if (s != null && s.isDone()) {
            // Заголовок жирным, под ним короткий пересказ
            SpannableStringBuilder sb = new SpannableStringBuilder(s.title);
            sb.setSpan(new StyleSpan(Typeface.BOLD), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (sb.length() > 0) sb.append("\n");
            sb.append(s.summary);
            tvSummary.setText(sb);
            tvSummary.setTextColor(ContextCompat.getColor(this, R.color.ink));
            btnSummaryRegen.setText(R.string.ai_regenerate);
            btnSummaryCopy.setVisibility(View.VISIBLE);
            return;
        }
        // Ещё нет: показываем состояние
        String text;
        if (s == null) text = getString(R.string.ai_none);
        else if (Summary.WORKING.equals(s.status)) text = getString(R.string.ai_status_working);
        else if (Summary.ERROR.equals(s.status)) text = getString(R.string.ai_status_error);
        else if (Summary.SKIPPED.equals(s.status)) text = getString(R.string.ai_status_skipped);
        else text = getString(R.string.ai_status_queued);
        if (s != null && !s.reason.isEmpty() && !Summary.WORKING.equals(s.status)) text += " · " + s.reason;
        tvSummary.setText(text);
        tvSummary.setTextColor(muted);
        btnSummaryRegen.setText(s == null ? R.string.ai_make : R.string.ai_regenerate);
        btnSummaryCopy.setVisibility(View.GONE);
    }

    private void copySummary() {
        if (playing == null) return;
        Summary s = Summary.load(playing.file);
        if (s == null || !s.isDone()) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText(playing.name, s.toPlainText()));
        Toast.makeText(this, R.string.ai_copied, Toast.LENGTH_SHORT).show();
    }

    // ---------- Текст записи и караоке ----------

    private void showText(Recording r) {
        textPanel.setVisibility(r.transcript.isEmpty() ? View.GONE : View.VISIBLE);
        karaokeState = Integer.MIN_VALUE;
        if (words.isEmpty()) {
            // Нет времени слов — обычный текст
            tvPlayerText.setMovementMethod(new ScrollingMovementMethod());
            tvPlayerText.setTextColor(ContextCompat.getColor(this, R.color.ink));
            tvPlayerText.setText(r.transcript);
        } else {
            // Каждое слово — нажимаемая ссылка на свой момент записи
            SpannableString s = new SpannableString(Word.buildText(words));
            for (Word w : words) {
                s.setSpan(new WordSpan(w.startMs), w.from, w.to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            tvPlayerText.setMovementMethod(LinkMovementMethod.getInstance());
            tvPlayerText.setTextColor(ContextCompat.getColor(this, R.color.ink_muted));
            tvPlayerText.setText(s, TextView.BufferType.SPANNABLE);
        }
        setTextExpanded(false);
    }

    /** Выделить слово, которое звучит в момент pos, и прокрутить к нему. */
    private void updateKaraoke(long pos) {
        if (words.isEmpty()) return;
        int i = Word.indexAt(words, pos);
        boolean speaking = i >= 0 && pos <= words.get(i).endMs + 150;
        int state = i * 2 + (speaking ? 1 : 0);
        if (state == karaokeState) return;
        karaokeState = state;

        CharSequence cs = tvPlayerText.getText();
        if (!(cs instanceof Spannable)) return;
        Spannable text = (Spannable) cs;
        text.removeSpan(spokenSpan);
        text.removeSpan(currentSpan);
        if (i < 0) {
            tvPlayerText.scrollTo(0, 0);
            return;
        }
        Word w = words.get(i);
        text.setSpan(spokenSpan, 0, w.to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (speaking) text.setSpan(currentSpan, w.from, w.to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        scrollToOffset(w.from);
    }

    // Держим строку с текущим словом в видимой части текста
    private void scrollToOffset(int offset) {
        Layout layout = tvPlayerText.getLayout();
        if (layout == null) return;
        int line = layout.getLineForOffset(offset);
        int visible = tvPlayerText.getHeight() - tvPlayerText.getTotalPaddingTop()
                - tvPlayerText.getTotalPaddingBottom();
        int lineHeight = tvPlayerText.getLineHeight();
        int y = layout.getLineTop(line) - (textExpanded ? lineHeight : 0);
        int max = Math.max(0, layout.getHeight() - visible);
        tvPlayerText.scrollTo(0, Math.max(0, Math.min(max, y)));
    }

    /** Слово в тексте: нажатие переходит к его началу. Без подчёркивания и синего цвета. */
    private class WordSpan extends ClickableSpan {
        private final long startMs;

        WordSpan(long startMs) {
            this.startMs = startMs;
        }

        @Override
        public void onClick(@NonNull View widget) {
            seekTo(startMs);
        }

        @Override
        public void updateDrawState(@NonNull TextPaint ds) {
            // оставляем цвет текста как есть
        }
    }

    private void setTextExpanded(boolean expanded) {
        textExpanded = expanded;
        tvPlayerText.setMaxLines(expanded ? 8 : 2);
        btnTextExpand.setText(expanded ? R.string.text_collapse : R.string.text_expand);
        karaokeState = Integer.MIN_VALUE;   // после смены высоты прокрутим заново
        tvPlayerText.post(() -> {
            if (mediaPlayer != null) updateKaraoke(mediaPlayer.getCurrentPosition());
            else tvPlayerText.scrollTo(0, 0);
        });
    }

    private void copyText() {
        if (playing == null) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText(playing.name, playing.transcript));
        Toast.makeText(this, R.string.text_copied, Toast.LENGTH_SHORT).show();
    }

    private void shareText() {
        if (playing == null) return;
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_SUBJECT, playing.name);
        send.putExtra(Intent.EXTRA_TEXT, playing.transcript);
        startActivity(Intent.createChooser(send, getString(R.string.share_text_title)));
    }

    // ---------- Действия ----------

    private void askRename(Recording r) {
        View view = getLayoutInflater().inflate(R.layout.dialog_rename, (ViewGroup) null);
        EditText et = view.findViewById(R.id.etName);
        et.setText(r.name);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.rename_title)
                .setView(view)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.ok, null)   // обработчик ставим ниже, чтобы диалог не закрывался при ошибке
                .create();
        // Сразу показываем клавиатуру
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dialog.setOnShowListener(d -> {
            et.requestFocus();
            et.selectAll();   // старое имя выделено — можно сразу печатать новое
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String newName = et.getText().toString().trim();
                File target = new File(r.file.getParentFile(), newName + ".m4a");
                // Имя не пустое, без слэшей и такого файла ещё нет
                if (newName.isEmpty() || newName.contains("/") || target.exists()) {
                    et.setError(getString(R.string.rename_bad));
                    return;
                }
                if (playing != null && playing.file.equals(r.file)) stopPlayer();
                if (r.file.renameTo(target)) {
                    // Текст, слова и метки переименовываем вместе с записью
                    Recording.renameSideFiles(r.file, target);
                    dialog.dismiss();
                    loadRecordings();
                } else {
                    et.setError(getString(R.string.rename_bad));
                }
            });
        });
        dialog.show();
    }

    private void askDelete(Recording r) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.delete_title)
                .setMessage(r.name + "\n\n" + getString(R.string.delete_message))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.menu_delete, (d, w) -> {
                    if (playing != null && playing.file.equals(r.file)) stopPlayer();
                    r.file.delete();
                    Recording.deleteSideFiles(r.file);   // и текст, и слова, и метки
                    loadRecordings();
                })
                .show();
    }

    private void share(Recording r) {
        // FileProvider даёт другим приложениям временный доступ к файлу
        Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", r.file);
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("audio/mp4");
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.setClipData(ClipData.newRawUri(r.name, uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(send, getString(R.string.share_title)));
    }
}
