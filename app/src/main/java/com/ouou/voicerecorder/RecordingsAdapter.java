package com.ouou.voicerecorder;

import android.content.Context;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.format.Formatter;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;
import androidx.recyclerview.widget.RecyclerView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Адаптер списка записей для RecyclerView. Умеет подсвечивать найденное слово.
 */
public class RecordingsAdapter extends RecyclerView.Adapter<RecordingsAdapter.Holder> {

    public interface Callbacks {
        void onItemClick(Recording r);

        void onMoreClick(Recording r, View anchor);

        void onSummaryRetry(Recording r);
    }

    private final List<Recording> items = new ArrayList<>();
    private final Callbacks callbacks;
    private final SimpleDateFormat dateFormat =
            new SimpleDateFormat("dd.MM.yyyy  HH:mm", Locale.getDefault());
    private String playingPath = null;   // какая запись сейчас играет
    private String query = "";           // строка поиска (в нижнем регистре)

    public RecordingsAdapter(Callbacks callbacks) {
        this.callbacks = callbacks;
    }

    public void setItems(List<Recording> list, String query) {
        items.clear();
        items.addAll(list);
        this.query = query;
        notifyDataSetChanged();
    }

    public void setPlaying(String path) {
        playingPath = path;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_recording, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        Recording r = items.get(position);
        Context c = h.itemView.getContext();
        // Номер дорожки, как на кассете: 01, 02, ... (самая новая — с наибольшим номером)
        h.number.setText(String.format(Locale.US, "%02d", r.number));
        h.name.setText(highlight(c, r.name));

        String meta = dateFormat.format(new Date(r.date)) + "  ·  "
                + Formatter.formatShortFileSize(c, r.size);
        h.meta.setText(meta);
        h.marks.setVisibility(r.marks.isEmpty() ? View.GONE : View.VISIBLE);
        h.marks.setText(c.getString(R.string.marks_count, r.marks.size()));
        h.duration.setText(TimeFormat.clock(r.durationMs));

        // Заголовок от ИИ, начало текста или, при поиске, кусочек вокруг найденного слова
        boolean hasTitle = query.isEmpty() && r.summary != null && r.summary.isDone()
                && !r.summary.headline().isEmpty();
        h.preview.setVisibility(r.transcript.isEmpty() && !hasTitle ? View.GONE : View.VISIBLE);
        h.preview.setTextColor(ContextCompat.getColor(c, hasTitle ? R.color.ink : R.color.ink_muted));
        if (hasTitle) {
            h.preview.setText(r.summary.headline());
        } else if (!r.transcript.isEmpty()) {
            int at = query.isEmpty() ? -1 : r.transcript.toLowerCase().indexOf(query);
            if (at > 40) {
                // Обрезаем начало, чтобы найденное слово попало в две строки превью
                int from = r.transcript.lastIndexOf(' ', at - 30);
                from = from < 0 ? at - 30 : from + 1;
                h.preview.setText(highlight(c, "…" + r.transcript.substring(from)));
            } else {
                h.preview.setText(highlight(c, r.transcript));
            }
        }

        // Играющая запись подсвечивается красным номером и полосой слева
        boolean playing = r.file.getAbsolutePath().equals(playingPath);
        h.number.setTextColor(ContextCompat.getColor(c, playing ? R.color.signal : R.color.ink_muted));
        h.marker.setVisibility(playing ? View.VISIBLE : View.INVISIBLE);

        // Строка состояния ИИ (кроме готового — там уже виден заголовок)
        Summary s = r.summary;
        if (s == null || s.isDone()) {
            h.aiStatus.setVisibility(View.GONE);
        } else {
            h.aiStatus.setVisibility(View.VISIBLE);
            int textId;
            if (Summary.WORKING.equals(s.status)) textId = R.string.ai_status_working;
            else if (Summary.ERROR.equals(s.status)) textId = R.string.ai_status_error;
            else if (Summary.SKIPPED.equals(s.status)) textId = R.string.ai_status_skipped;
            else textId = R.string.ai_status_queued;
            String text = c.getString(textId);
            if (!s.reason.isEmpty() && !Summary.WORKING.equals(s.status)) text += " · " + s.reason;
            h.aiStatus.setText(text);
            boolean error = Summary.ERROR.equals(s.status);
            h.aiStatus.setTextColor(ContextCompat.getColor(c, error ? R.color.signal : R.color.ink_muted));
            // Ошибку можно повторить нажатием
            h.aiStatus.setOnClickListener(error ? v -> callbacks.onSummaryRetry(r) : null);
            h.aiStatus.setClickable(error);
        }

        h.itemView.setOnClickListener(v -> callbacks.onItemClick(r));
        h.more.setOnClickListener(v -> callbacks.onMoreClick(r, v));
    }

    // Подсветка всех вхождений строки поиска: бледно-красный фон и тёмный текст
    private CharSequence highlight(Context c, String text) {
        if (query.isEmpty()) return text;
        SpannableString s = new SpannableString(text);
        String lower = text.toLowerCase();
        int bg = ColorUtils.setAlphaComponent(ContextCompat.getColor(c, R.color.signal), 0x40);
        int ink = ContextCompat.getColor(c, R.color.ink);
        int at = lower.indexOf(query);
        while (at >= 0) {
            s.setSpan(new BackgroundColorSpan(bg), at, at + query.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            s.setSpan(new ForegroundColorSpan(ink), at, at + query.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            at = lower.indexOf(query, at + query.length());
        }
        return s;
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class Holder extends RecyclerView.ViewHolder {
        final TextView number, name, meta, duration, preview, marks, aiStatus;
        final View more, marker;

        Holder(View v) {
            super(v);
            aiStatus = v.findViewById(R.id.tvAiStatus);
            marks = v.findViewById(R.id.tvMarks);
            preview = v.findViewById(R.id.tvPreview);
            number = v.findViewById(R.id.tvNumber);
            name = v.findViewById(R.id.tvName);
            meta = v.findViewById(R.id.tvMeta);
            duration = v.findViewById(R.id.tvDuration);
            more = v.findViewById(R.id.btnMore);
            marker = v.findViewById(R.id.marker);
        }
    }
}
