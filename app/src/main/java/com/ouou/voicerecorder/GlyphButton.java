package com.ouou.voicerecorder;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.core.content.ContextCompat;

/**
 * Круглая кнопка, которая сама рисует свой значок на Canvas
 * (точка записи, стоп, пауза, play, список). Без картинок.
 */
public class GlyphButton extends View {

    public static final int DOT = 0;
    public static final int STOP = 1;
    public static final int PAUSE = 2;
    public static final int PLAY = 3;
    public static final int LIST = 4;
    public static final int MARK = 5;

    private int glyph;
    private boolean primary;   // большая главная кнопка — с двойным кольцом

    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private final Path path = new Path();

    private final int colorInk, colorSignal, colorHairline, colorPanel;
    private final float dp;

    public GlyphButton(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
        colorInk = ContextCompat.getColor(context, R.color.ink);
        colorSignal = ContextCompat.getColor(context, R.color.signal);
        colorHairline = ContextCompat.getColor(context, R.color.hairline);
        colorPanel = ContextCompat.getColor(context, R.color.panel);

        TypedArray a = context.obtainStyledAttributes(attrs, R.styleable.GlyphButton);
        glyph = a.getInt(R.styleable.GlyphButton_glyph, DOT);
        primary = a.getBoolean(R.styleable.GlyphButton_primary, false);
        a.recycle();

        ringPaint.setStyle(Paint.Style.STROKE);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeCap(Paint.Cap.SQUARE);
        setClickable(true);
        setFocusable(true);
    }

    public void setGlyph(int glyph) {
        if (this.glyph != glyph) {
            this.glyph = glyph;
            invalidate();
        }
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        setAlpha(enabled ? 1f : 0.3f);   // неактивная кнопка — бледная
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        invalidate();   // перерисовываем при нажатии
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float r = Math.min(cx, cy) - 2 * dp;

        // Подложка при нажатии
        if (isPressed()) {
            fillPaint.setColor(colorPanel);
            canvas.drawCircle(cx, cy, r, fillPaint);
        }

        // Кольцо: у главной кнопки толще и тёмное, у остальных — тонкая линия
        if (primary) {
            ringPaint.setColor(colorInk);
            ringPaint.setStrokeWidth(2 * dp);
            canvas.drawCircle(cx, cy, r, ringPaint);
            ringPaint.setColor(colorHairline);
            ringPaint.setStrokeWidth(dp);
            canvas.drawCircle(cx, cy, r - 7 * dp, ringPaint);
        } else {
            ringPaint.setColor(colorHairline);
            ringPaint.setStrokeWidth(dp);
            canvas.drawCircle(cx, cy, r, ringPaint);
        }

        float s = r * (primary ? 0.36f : 0.30f);   // размер значка
        switch (glyph) {
            case DOT:
                fillPaint.setColor(colorSignal);
                canvas.drawCircle(cx, cy, s, fillPaint);
                break;
            case STOP:
                fillPaint.setColor(primary ? colorSignal : colorInk);
                float h = s * 0.78f;
                rect.set(cx - h, cy - h, cx + h, cy + h);
                canvas.drawRoundRect(rect, 2 * dp, 2 * dp, fillPaint);
                break;
            case PAUSE:
                fillPaint.setColor(colorInk);
                float bw = s * 0.38f, gap = s * 0.30f, bh = s * 0.85f;
                rect.set(cx - gap - bw, cy - bh, cx - gap, cy + bh);
                canvas.drawRect(rect, fillPaint);
                rect.set(cx + gap, cy - bh, cx + gap + bw, cy + bh);
                canvas.drawRect(rect, fillPaint);
                break;
            case PLAY:
                fillPaint.setColor(colorInk);
                path.reset();
                path.moveTo(cx - s * 0.6f, cy - s * 0.9f);
                path.lineTo(cx + s * 0.9f, cy);
                path.lineTo(cx - s * 0.6f, cy + s * 0.9f);
                path.close();
                canvas.drawPath(path, fillPaint);
                break;
            case LIST:
                linePaint.setColor(colorInk);
                linePaint.setStrokeWidth(1.5f * dp);
                for (int i = -1; i <= 1; i++) {
                    float y = cy + i * s * 0.55f;
                    // строки разной длины, как список дорожек
                    float right = (i == 1) ? cx + s * 0.3f : cx + s * 0.8f;
                    canvas.drawLine(cx - s * 0.8f, y, right, y, linePaint);
                }
                break;
            case MARK:
                // Флажок: древко и красный треугольный флаг
                linePaint.setColor(colorInk);
                linePaint.setStrokeWidth(1.5f * dp);
                float px = cx - s * 0.55f;
                canvas.drawLine(px, cy - s, px, cy + s, linePaint);
                fillPaint.setColor(colorSignal);
                path.reset();
                path.moveTo(px, cy - s);
                path.lineTo(px + s * 1.25f, cy - s * 0.55f);
                path.lineTo(px, cy - s * 0.1f);
                path.close();
                canvas.drawPath(path, fillPaint);
                break;
        }
    }
}
