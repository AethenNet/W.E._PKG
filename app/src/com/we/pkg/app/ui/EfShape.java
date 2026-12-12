package com.we.pkg.app.ui;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * Endfield primitive: a square-cornered rectangle whose bottom-right (and optionally top-left)
 * corner is cut, with an optional 1px rule, a 45 degree ink hatch and a signal wipe.
 * Cut corner = pressable; plain rectangle = display.
 */
public class EfShape extends Drawable {
    public static final int CUT_NONE = 0;
    public static final int CUT_BR = 1;
    public static final int CUT_TL = 2;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hatchPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint wipePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    private int fillColor;
    private int strokeColor;
    private float strokePx;
    private float cutPx;
    private int cutMode = CUT_NONE;
    private float wipe;
    private int wipeColor;
    private boolean hatch;
    private float hatchStep;
    private float hatchLine = 1.5f;

    public EfShape() {
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(1f);
        strokePaint.setStrokeJoin(Paint.Join.MITER);
        hatchPaint.setStyle(Paint.Style.STROKE);
        hatchPaint.setColor(ThemeX.HATCH_INK);
        wipePaint.setStyle(Paint.Style.FILL);
    }

    public EfShape fill(int color) {
        fillColor = color;
        fillPaint.setColor(color);
        invalidateSelf();
        return this;
    }

    public EfShape stroke(int color, float px) {
        strokeColor = color;
        strokePx = px > 0f ? px : 0f;
        strokePaint.setColor(color);
        strokePaint.setStrokeWidth(Math.max(1f, strokePx));
        invalidateSelf();
        return this;
    }

    public EfShape cut(int mode, float px) {
        cutMode = mode;
        cutPx = Math.max(0f, px);
        invalidateSelf();
        return this;
    }

    public EfShape hatch(boolean on, int color, float stepPx) {
        hatch = on;
        hatchPaint.setColor(color);
        hatchStep = Math.max(4f, stepPx);
        hatchLine = Math.max(1f, hatchStep * 0.163f);
        hatchPaint.setStrokeWidth(hatchLine);
        invalidateSelf();
        return this;
    }

    public void setWipe(float fraction) {
        wipe = Math.max(0f, Math.min(1f, fraction));
        invalidateSelf();
    }

    public float getWipe() { return wipe; }

    public void setWipeColor(int color) {
        wipeColor = color;
        wipePaint.setColor(color);
    }

    /** true when the tap landed inside the shape (cut corners stay clickable, as usual for apps). */
    public boolean contains(float x, float y) {
        Rect b = getBounds();
        return x >= b.left && x <= b.right && y >= b.top && y <= b.bottom;
    }

    @Override public void draw(Canvas c) {
        Rect b = getBounds();
        int w = b.width();
        int h = b.height();
        if (w <= 0 || h <= 0) return;
        buildPath(b, w, h);
        if ((fillColor >>> 24) != 0) c.drawPath(path, fillPaint);
        if (hatch) {
            int save = c.save();
            c.clipPath(path);
            for (float x = b.left - h; x < b.right + h; x += hatchStep) {
                c.drawLine(x, b.bottom, x + h, b.top, hatchPaint);
            }
            c.restoreToCount(save);
        }
        if (wipe > 0f && (wipeColor >>> 24) != 0) {
            int save = c.save();
            c.clipPath(path);
            c.clipRect(b.left, b.top, b.left + w * wipe, b.bottom);
            c.drawRect(b, wipePaint);
            c.restoreToCount(save);
        }
        if (strokePx > 0f && (strokeColor >>> 24) != 0) c.drawPath(path, strokePaint);
    }

    private void buildPath(Rect b, int w, int h) {
        path.reset();
        float l = b.left;
        float t = b.top;
        float r = b.right;
        float bo = b.bottom;
        float cut = Math.max(0f, Math.min(cutPx, Math.min(w, h) * 0.5f));
        path.moveTo(l, t);
        path.lineTo(r, t);
        if ((cutMode & CUT_BR) != 0 && cut > 0.5f) {
            path.lineTo(r, bo - cut);
            path.lineTo(r - cut, bo);
        } else {
            path.lineTo(r, bo);
        }
        path.lineTo(l, bo);
        if ((cutMode & CUT_TL) != 0 && cut > 0.5f) {
            path.lineTo(l, t + cut);
            path.lineTo(l + cut, t);
        } else {
            path.lineTo(l, t);
        }
        path.close();
    }

    @Override public void setAlpha(int alpha) { }
    @Override public void setColorFilter(ColorFilter cf) { }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
