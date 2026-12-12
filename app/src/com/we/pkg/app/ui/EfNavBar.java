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
 * App bottom tab bar: paper with a 1px rule on top; the current tab is one solid signal block
 * with a cut bottom-right corner, wide upper-case Latin over bold Chinese, no icons required.
 */
public class EfNavBar extends View {
    public interface OnTab { void onTab(int index); }

    private static final String[] EN = {"EXPORT", "HISTORY", "SETTINGS"};
    private static final String[] ZH = {"导出", "历史", "设置"};

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rulePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cellPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint enPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zhPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final PathInterpolator mech = new PathInterpolator(0.7f, 0f, 0.2f, 1f);
    private final int density;

    private int insetBottom;
    private int selected;
    private float pos;
    private float animFrom;
    private float animTo;
    private long animStart;
    private boolean animating;
    private OnTab listener;

    public EfNavBar(Context c) {
        super(c);
        density = Math.max(1, Math.round(c.getResources().getDisplayMetrics().density));
        bgPaint.setColor(ThemeX.PAPER);
        rulePaint.setStyle(Paint.Style.STROKE);
        rulePaint.setStrokeWidth(Math.max(1f, density));
        rulePaint.setColor(ThemeX.RULE);
        cellPaint.setStyle(Paint.Style.FILL);
        cellPaint.setColor(ThemeX.SIGNAL);
        enPaint.setTextAlign(Paint.Align.CENTER);
        enPaint.setTypeface(ThemeX.latin(600, 125f));
        enPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 9f,
                c.getResources().getDisplayMetrics()));
        enPaint.setLetterSpacing(0.14f);
        zhPaint.setTextAlign(Paint.Align.CENTER);
        zhPaint.setTypeface(ThemeX.uiBold());
        zhPaint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13f,
                c.getResources().getDisplayMetrics()));
        setClickable(true);
        setContentDescription("底部导航，当前 " + ZH[0]);
    }

    public void setOnTab(OnTab l) { listener = l; }

    public int getSelected() { return selected; }

    public void setInsetBottom(int px) {
        insetBottom = Math.max(0, px);
        requestLayout();
        invalidate();
    }

    public void setSelected(int index, boolean notify) {
        if (index < 0 || index >= EN.length) return;
        if (index == selected) {
            invalidate();
            return;
        }
        selected = index;
        animFrom = pos;
        animTo = index;
        animStart = SystemClock.uptimeMillis();
        animating = ThemeX.motionOn(getContext());
        pos = animating ? pos : index;
        setContentDescription("底部导航，当前 " + ZH[index]);
        invalidate();
        if (notify && listener != null) listener.onTab(index);
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int h = ThemeX.px(getContext(), 62) + insetBottom;
        setMeasuredDimension(MeasureSpec.getSize(wSpec), resolveSize(h, hSpec));
    }

    @Override protected void onDraw(Canvas c) {
        int w = getWidth();
        int h = getHeight() - insetBottom;
        if (w <= 0 || h <= 0) return;
        c.drawRect(0, 0, w, getHeight(), bgPaint);
        c.drawLine(0, 0.5f, w, 0.5f, rulePaint);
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
        float segW = w / (float) EN.length;
        float cut = Math.min(7f * density, h * 0.22f);
        float x0 = pos * segW;
        float x1 = x0 + segW;
        path.reset();
        path.moveTo(x0, 0);
        path.lineTo(x1, 0);
        path.lineTo(x1, h - cut);
        path.lineTo(x1 - cut, h);
        path.lineTo(x0, h);
        path.close();
        c.drawPath(path, cellPaint);

        float enH = enPaint.descent() - enPaint.ascent();
        float zhH = zhPaint.descent() - zhPaint.ascent();
        float gap = 5f * density;
        float block = enH + gap + zhH;
        float top = (h - block) / 2f;
        for (int i = 0; i < EN.length; i++) {
            boolean on = i == selected;
            int color = on ? ThemeX.ON_SIGNAL : ThemeX.INK2;
            enPaint.setColor(color);
            zhPaint.setColor(color);
            float cx = segW * i + segW / 2f;
            c.drawText(EN[i], cx, top - enPaint.ascent(), enPaint);
            c.drawText(ZH[i], cx, top + enH + gap - zhPaint.ascent(), zhPaint);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_UP:
                int w = getWidth();
                int barH = getHeight() - insetBottom;
                if (w <= 0 || barH <= 0) return true;
                float segW = w / (float) EN.length;
                int idx = (int) (e.getX() / segW);
                idx = Math.max(0, Math.min(EN.length - 1, idx));
                setSelected(idx, true);
                performClick();
                return true;
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_CANCEL:
                return true;
            default:
                return true;
        }
    }

    @Override public boolean performClick() {
        super.performClick();
        return true;
    }
}
