package com.we.pkg.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.PathInterpolator;

/**
 * Square segmented control: 1px rule box, current segment filled with ink and paper text
 * (the one place that does not use the signal yellow). The ink thumb slides with the mech curve.
 */
public class Segmented extends View {
    public interface OnChange { void onChanged(int index); }

    private final String[] items;
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final PathInterpolator mech = new PathInterpolator(0.7f, 0f, 0.2f, 1f);
    private final int density;

    private int selected;
    private float pos;
    private float animFrom;
    private float animTo;
    private long animStart;
    private boolean animating;
    private OnChange listener;

    public Segmented(Context c, String[] items, int selected) {
        super(c);
        this.items = items;
        this.selected = Math.max(0, Math.min(items.length - 1, selected));
        pos = this.selected;
        density = Math.max(1, Math.round(c.getResources().getDisplayMetrics().density));
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(Math.max(1f, density));
        borderPaint.setColor(ThemeX.RULE);
        fillPaint.setStyle(Paint.Style.FILL);
        fillPaint.setColor(ThemeX.INK);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11.5f,
                c.getResources().getDisplayMetrics()));
        textPaint.setTypeface(ThemeX.uiBold());
        setClickable(true);
        setFocusable(true);
        setContentDescription("分段选择");
    }

    public void setListener(OnChange l) { listener = l; }

    public int getSelected() { return selected; }

    public void setSelected(int index, boolean notify) {
        if (index < 0 || index >= items.length) return;
        if (index == selected && !animating) return;
        selected = index;
        animFrom = pos;
        animTo = index;
        animStart = SystemClock.uptimeMillis();
        animating = ThemeX.motionOn(getContext());
        pos = animating ? pos : index;
        invalidate();
        if (notify && listener != null) listener.onChanged(index);
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int h = ThemeX.px(getContext(), 48);
        setMeasuredDimension(MeasureSpec.getSize(wSpec), resolveSize(h, hSpec));
    }

    @Override protected void onDraw(Canvas c) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0 || h <= 0) return;
        if (animating) {
            float t = Math.min(1f, (SystemClock.uptimeMillis() - animStart) / 280f);
            pos = animFrom + (animTo - animFrom) * mech.getInterpolation(t);
            if (t >= 1f) {
                animating = false;
                pos = animTo;
            } else {
                postInvalidateDelayed(16);
            }
        }
        float half = Math.max(0.5f, density * 0.5f);
        c.drawRect(half, half, w - half, h - half, borderPaint);
        float segW = w / items.length;
        for (int i = 1; i < items.length; i++) {
            c.drawLine(i * segW, 0f, i * segW, h, borderPaint);
        }
        // ink thumb, bottom-right corner cut like every pressable thing
        float cut = Math.min(5f * density, segW * 0.2f);
        float x0 = pos * segW + half;
        float x1 = x0 + segW - half * 2f;
        path.reset();
        path.moveTo(x0, half);
        path.lineTo(x1, half);
        path.lineTo(x1, h - half - cut);
        path.lineTo(x1 - cut, h - half);
        path.lineTo(x0, h - half);
        path.close();
        c.drawPath(path, fillPaint);
        float baseline = h / 2f - (textPaint.ascent() + textPaint.descent()) / 2f;
        for (int i = 0; i < items.length; i++) {
            boolean on = i == selected;
            textPaint.setColor(on ? ThemeX.PAPER : ThemeX.INK2);
            c.drawText(items[i], segW * i + segW / 2f, baseline, textPaint);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_UP) {
            float segW = getWidth() / (float) items.length;
            int idx = (int) (e.getX() / segW);
            idx = Math.max(0, Math.min(items.length - 1, idx));
            if (idx == selected) {
                invalidate();
                return true;
            }
            setSelected(idx, true);
            performClick();
            return true;
        }
        return true;
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }
}
