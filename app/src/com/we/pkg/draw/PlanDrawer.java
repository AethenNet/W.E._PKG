package com.we.pkg.draw;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import com.we.pkg.core.Pkg;
import com.we.pkg.scene.DrawOp;
import com.we.pkg.scene.FramePlan;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** Draws a FramePlan (design-space 3840x2160 by default) onto an Android Canvas at a given scale. */
public final class PlanDrawer {
    private final Pkg pkg;
    private final BitmapCache cache;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix matrix = new Matrix();
    private final Rect src = new Rect();
    private final RectF dst = new RectF();
    private final Map<String, Typeface> fonts = new HashMap<>();
    private boolean hideText;

    public PlanDrawer(Pkg pkg, BitmapCache cache) {
        this.pkg = pkg;
        this.cache = cache;
    }

    public BitmapCache cache() { return cache; }

    /** Skips text layers (clock / date / time / labels) when true. */
    public void setHideText(boolean hide) { this.hideText = hide; }

    public void draw(Canvas canvas, FramePlan plan, float scale) {
        canvas.drawColor(plan.backgroundArgb);
        for (int i = 0; i < plan.ops.size(); i++) {
            DrawOp op = plan.ops.get(i);
            if (op.text != null) {
                if (!hideText) drawText(canvas, op, scale);
                continue;
            }
            try {
                drawBitmapOp(canvas, op, scale);
            } catch (IOException e) {
                // skip broken texture, keep the rest of the frame
            }
        }
    }

    private void drawBitmapOp(Canvas canvas, DrawOp op, float scale) throws IOException {
        Bitmap bmp = cache.get(op.texPath, op.srcPage, op.srcX, op.srcY, op.srcW, op.srcH, op.blurPx, scale);
        boolean cropped = op.srcW > 0 && op.srcH > 0;
        int sw = cropped ? op.srcW : bmp.getWidth();
        int sh = cropped ? op.srcH : bmp.getHeight();
        src.set(cropped ? 0 : 0, cropped ? 0 : 0, sw, sh);

        paint.setAlpha(Math.max(0, Math.min(255, Math.round(op.alpha * 255f))));
        paint.setColorFilter(op.tint == 0xFFFFFFFF ? null
                : new PorterDuffColorFilter(op.tint, PorterDuff.Mode.SRC_ATOP));
        paint.setXfermode(op.blendMode == 1 ? new PorterDuffXfermode(PorterDuff.Mode.ADD) : null);

        if (op.mesh != null && op.mesh.length >= (op.meshCols + 1) * (op.meshRows + 1) * 2) {
            Bitmap frame = bmp;
            if (cropped && (sw != bmp.getWidth() || sh != bmp.getHeight())) {
                frame = Bitmap.createBitmap(bmp, 0, 0, sw, sh);
            }
            float[] mesh = new float[op.mesh.length];
            for (int k = 0; k < mesh.length; k++) mesh[k] = op.mesh[k] * scale;
            canvas.drawBitmapMesh(frame, op.meshCols, op.meshRows, mesh, 0, null, 0, paint);
            if (frame != bmp) frame.recycle();
        } else {
            matrix.setValues(new float[]{
                    op.m[0], op.m[1], op.m[2],
                    op.m[3], op.m[4], op.m[5],
                    0f, 0f, 1f});
            matrix.postScale(scale, scale);
            canvas.save();
            canvas.concat(matrix);
            dst.set(0f, 0f, op.w > 0 ? op.w : sw, op.h > 0 ? op.h : sh);
            canvas.drawBitmap(bmp, src, dst, paint);
            canvas.restore();
        }
        paint.setXfermode(null);
        paint.setColorFilter(null);
    }

    private void drawText(Canvas canvas, DrawOp op, float scale) {
        textPaint.setColor(op.textColor != 0 ? op.textColor : Color.WHITE);
        textPaint.setAlpha(Math.max(0, Math.min(255, Math.round(op.alpha * 255f))));
        textPaint.setTextSize(op.fontSize > 0 ? op.fontSize * scale : 24f * scale);
        Typeface tf = font(op.fontPath);
        if (tf != null) textPaint.setTypeface(tf);
        float boxW = op.w * scale;
        float boxH = op.h * scale;
        float x;
        Paint.Align align;
        if (op.textAlign == 1) { align = Paint.Align.CENTER; x = op.m[2] * scale + boxW / 2f; }
        else if (op.textAlign == 2) { align = Paint.Align.RIGHT; x = op.m[2] * scale + boxW; }
        else { align = Paint.Align.LEFT; x = op.m[2] * scale; }
        textPaint.setTextAlign(align);
        // vertically center the text box in the local box
        float y = op.m[5] * scale + boxH / 2f - (textPaint.ascent() + textPaint.descent()) / 2f;
        canvas.drawText(op.text, x, y, textPaint);
    }

    private Typeface font(String pkgPath) {
        if (pkgPath == null || pkgPath.isEmpty()) return null;
        Typeface tf = fonts.get(pkgPath);
        if (tf != null) return tf;
        try {
            byte[] data = pkg.read(pkgPath);
            if (data != null) {
                File f = File.createTempFile("wf" + Math.abs(pkgPath.hashCode()), ".ttf");
                FileOutputStream fos = new FileOutputStream(f);
                fos.write(data);
                fos.close();
                tf = Typeface.createFromFile(f);
            }
        } catch (Throwable ignored) { }
        if (tf == null) tf = Typeface.DEFAULT;
        fonts.put(pkgPath, tf);
        return tf;
    }
}