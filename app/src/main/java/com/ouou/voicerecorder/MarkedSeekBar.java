package com.ouou.voicerecorder;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;

import androidx.appcompat.widget.AppCompatSeekBar;
import androidx.core.content.ContextCompat;

import java.util.ArrayList;
import java.util.List;

/**
 * Ползунок плеера, на котором видны метки — тонкие тёмные риски поверх шкалы.
 */
public class MarkedSeekBar extends AppCompatSeekBar {

    private final List<Long> marks = new ArrayList<>();
    private long durationMs = 0;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;

    public MarkedSeekBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
        paint.setColor(ContextCompat.getColor(context, R.color.ink));
    }

    public void setMarks(List<Long> list, long durationMs) {
        marks.clear();
        marks.addAll(list);
        this.durationMs = durationMs;
        invalidate();
    }

    @Override
    protected synchronized void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (durationMs <= 0) return;
        float left = getPaddingLeft();
        float width = getWidth() - getPaddingLeft() - getPaddingRight();
        float cy = getHeight() / 2f;
        for (long m : marks) {
            float x = left + width * Math.min(1f, m / (float) durationMs);
            canvas.drawRect(x - dp, cy - 6 * dp, x + dp, cy + 6 * dp, paint);
        }
    }
}
