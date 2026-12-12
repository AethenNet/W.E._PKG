package com.we.pkg.app.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.widget.LinearLayout;

/**
 * A pressable record row: no box, separated by 1px rules.
 * Pressing drops a 4dp signal bar on the left and lifts the row to chip; focus draws a signal rule.
 */
public class EfRow extends LinearLayout {
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint focusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int density;
    private boolean pressed;

    public EfRow(Context c) {
        super(c);
        density = Math.max(1, Math.round(c.getResources().getDisplayMetrics().density));
        setOrientation(HORIZONTAL);
        setGravity(android.view.Gravity.CENTER_VERTICAL);
        setWillNotDraw(false);
        setClickable(true);
        setFocusable(true);
        barPaint.setStyle(Paint.Style.FILL);
        barPaint.setColor(ThemeX.SIGNAL);
        pressPaint.setStyle(Paint.Style.FILL);
        pressPaint.setColor(0x0FEDEDED);
        focusPaint.setStyle(Paint.Style.STROKE);
        focusPaint.setStrokeWidth(Math.max(1f, density * 1.5f));
        focusPaint.setColor(ThemeX.SIGNAL);
        setPadding(0, ThemeX.px(c, 12), 0, ThemeX.px(c, 12));
        setMinimumHeight(ThemeX.px(c, 48));
    }

    @Override protected void onDraw(Canvas c) {
        if (pressed) {
            c.drawRect(0, 0, getWidth(), getHeight(), pressPaint);
            c.drawRect(0, 0, 3.5f * density, getHeight(), barPaint);
        }
        if (isFocused()) {
            float inset = focusPaint.getStrokeWidth() / 2f;
            c.drawRect(inset, inset, getWidth() - inset, getHeight() - inset, focusPaint);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = true;
                invalidate();
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                pressed = false;
                invalidate();
                break;
            default:
                break;
        }
        return super.onTouchEvent(e);
    }
}
