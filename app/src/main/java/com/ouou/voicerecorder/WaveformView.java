package com.ouou.voicerecorder;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Бегущая волна уровня входа. Новые столбики появляются справа
 * и уезжают влево, как лента в магнитофоне. Снизу — шкала с делениями.
 */
public class WaveformView extends View {

    // Сколько замеров в секунду присылает экран записи (каждые 50 мс)
    public static final int SAMPLES_PER_SECOND = 20;

    private final float[] levels = new float[600];   // кольцевой буфер уровней 0..1
    private int count = 0;                           // сколько всего замеров добавлено
    private boolean active = false;                  // идёт ли запись прямо сейчас

    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint();
    private final Paint headPaint = new Paint();
    private final Paint flagPaint = new Paint();
    private final List<Integer> marks = new ArrayList<>();   // номера замеров, где стоят метки

    private final int colorSignal, colorIdle;
    private final float dp, barWidth, barGap, rulerHeight;

    public WaveformView(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
        barWidth = 2 * dp;
        barGap = 2 * dp;
        rulerHeight = 14 * dp;
        colorSignal = ContextCompat.getColor(context, R.color.signal);
        colorIdle = ContextCompat.getColor(context, R.color.wave_idle);

        barPaint.setStrokeWidth(barWidth);
        barPaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setColor(ContextCompat.getColor(context, R.color.hairline));
        linePaint.setStrokeWidth(dp);
        headPaint.setColor(colorSignal);
        headPaint.setStrokeWidth(dp);
        flagPaint.setColor(colorSignal);
    }

    /** Добавить новый замер. amp — значение MediaRecorder.getMaxAmplitude() (0..32767). */
    public void addAmplitude(int amp) {
        float level = 0f;
        if (amp > 0) {
            // Переводим в децибелы, чтобы тихий голос тоже был заметен:
            // -50 дБ и тише = 0, 0 дБ = 1
            double db = 20 * Math.log10(amp / 32767.0);
            level = (float) ((db + 50) / 50);
            level = Math.max(0f, Math.min(1f, level));
        }
        levels[count % levels.length] = level;
        count++;
        invalidate();
    }

    public void clear() {
        Arrays.fill(levels, 0f);
        count = 0;
        marks.clear();
        invalidate();
    }

    /** Отметить метку на текущем месте волны (рисуется красным флажком сверху). */
    public void addMark() {
        marks.add(count);
        invalidate();
    }

    public void setActive(boolean active) {
        this.active = active;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float waveBottom = h - rulerHeight;
        float mid = waveBottom / 2f;
        float maxHalf = mid - 6 * dp;
        float headX = w - 10 * dp;             // «головка» — откуда появляется волна
        float step = barWidth + barGap;

        // Средняя линия и линия шкалы
        canvas.drawLine(0, mid, w, mid, linePaint);
        canvas.drawLine(0, waveBottom, w, waveBottom, linePaint);

        int visible = Math.min((int) (headX / step), levels.length);
        barPaint.setColor(active ? colorSignal : colorIdle);

        for (int i = 0; i < visible; i++) {
            int index = count - 1 - i;
            if (index < 0) break;
            float x = headX - i * step - barWidth;

            // Левый край плавно растворяется
            float fade = Math.min(1f, (visible - i) / (visible * 0.2f));
            barPaint.setAlpha((int) (255 * fade));

            float half = Math.max(dp, levels[index % levels.length] * maxHalf);
            canvas.drawLine(x, mid - half, x, mid + half, barPaint);

            // Деления шкалы: короткое каждую секунду, длинное каждые 5 секунд
            if (index % SAMPLES_PER_SECOND == 0) {
                boolean big = index % (SAMPLES_PER_SECOND * 5) == 0;
                float tick = big ? 8 * dp : 4 * dp;
                canvas.drawLine(x, waveBottom, x, waveBottom + tick, linePaint);
            }
        }

        // Метки: тонкая линия и маленький флажок сверху
        for (int m : marks) {
            int i = count - 1 - m;
            if (i < 0 || i >= visible) continue;
            float x = headX - i * step - barWidth;
            canvas.drawLine(x, 0, x, waveBottom, headPaint);
            canvas.drawRect(x, 0, x + 6 * dp, 4 * dp, flagPaint);
        }

        // Тонкая красная линия «головки записи»
        if (active) {
            canvas.drawLine(headX, 0, headX, waveBottom, headPaint);
        }
    }
}
