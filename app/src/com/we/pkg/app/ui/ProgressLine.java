package com.we.pkg.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/** 连续填充的细线进度条（撤销倒计时）：按浮点 fraction 画，不做离散格。 */
public class ProgressLine extends View {
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float fraction;

    public ProgressLine(Context c) {
        super(c);
        bgPaint.setColor(ThemeX.CHIP);
        fgPaint.setColor(ThemeX.SIGNAL);
    }

    public void setFraction(float f) {
        float v = Math.max(0f, Math.min(1f, f));
        if (Math.abs(v - fraction) > 0.001f) {
            fraction = v;
            invalidate();
        }
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        setMeasuredDimension(MeasureSpec.getSize(wSpec), ThemeX.px(getContext(), 4));
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;
        c.drawRect(0f, 0f, w, h, bgPaint);
        if (fraction > 0f) c.drawRect(0f, 0f, w * fraction, h, fgPaint);
    }
}
