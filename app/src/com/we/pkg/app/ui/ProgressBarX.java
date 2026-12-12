package com.we.pkg.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.SystemClock;
import android.view.View;
import android.view.animation.PathInterpolator;

/**
 * 24-segment progress bar: lit segments are the signal fill, the rest stay chip.
 * Fills with the mech curve (220ms); no spinner anywhere in the app.
 */
public class ProgressBarX extends View {
    private static final int SEGMENTS = 24;

    private final Paint onPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint offPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final PathInterpolator mech = new PathInterpolator(0.7f, 0f, 0.2f, 1f);
    private final int density;

    private float target;
    private float shown;
    private float from;
    private long animStart;
    private boolean animating;

    public ProgressBarX(Context c) {
        super(c);
        density = Math.max(1, Math.round(c.getResources().getDisplayMetrics().density));
        onPaint.setStyle(Paint.Style.FILL);
        onPaint.setColor(ThemeX.SIGNAL);
        offPaint.setStyle(Paint.Style.FILL);
        offPaint.setColor(ThemeX.CHIP);
        setContentDescription("进度");
    }

    public void setProgress(int pct) {
        float v = Math.max(0f, Math.min(1f, pct / 100f));
        if (Math.abs(v - target) < 0.0005f) {
            target = v;
            invalidate();
            return;
        }
        from = shown;
        target = v;
        animStart = SystemClock.uptimeMillis();
        animating = ThemeX.motionOn(getContext());
        shown = animating ? shown : v;
        invalidate();
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension(MeasureSpec.getSize(wSpec), ThemeX.px(getContext(), 10));
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (animating) {
            float t = Math.min(1f, (SystemClock.uptimeMillis() - animStart) / 220f);
            shown = from + (target - from) * mech.getInterpolation(t);
            if (t >= 1f) {
                animating = false;
                shown = target;
            } else {
                postInvalidateDelayed(16);
            }
        }
        float gap = 3f * density;
        float segW = (w - gap * (SEGMENTS - 1)) / SEGMENTS;
        if (segW <= 0f) return;
        for (int i = 0; i < SEGMENTS; i++) {
            float x = i * (segW + gap);
            c.drawRect(x, 0f, x + segW, h, offPaint);
            float frac = Math.max(0f, Math.min(1f, shown * SEGMENTS - i));
            if (frac > 0f) c.drawRect(x, 0f, x + segW * frac, h, onPaint);
        }
    }
}
