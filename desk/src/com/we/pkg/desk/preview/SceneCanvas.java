package com.we.pkg.desk.preview;

import com.we.pkg.scene.DrawOp;
import com.we.pkg.scene.FramePlan;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Composite;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Java2D renderer for scene FramePlan (desk preview only). */
public final class SceneCanvas {
    private final FrameSource source;
    private final int designW, designH, outW, outH;
    private final float sx, sy;
    private final BufferedImage target;
    private final Graphics2D g;
    private final Map<String, BufferedImage> fxCache = new HashMap<String, BufferedImage>();
    private final Set<String> warned = new HashSet<String>();

    public SceneCanvas(FrameSource source, int designW, int designH, int outW, int outH) {
        this.source = source;
        this.designW = designW;
        this.designH = designH;
        this.outW = outW;
        this.outH = outH;
        this.sx = (float) outW / designW;
        this.sy = (float) outH / designH;
        this.target = new BufferedImage(outW, outH, BufferedImage.TYPE_INT_ARGB);
        this.g = target.createGraphics();
        this.g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        this.g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        this.g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
    }

    public BufferedImage render(FramePlan plan) {
        g.setTransform(new AffineTransform());
        g.setComposite(AlphaComposite.Src);
        g.setColor(new Color(plan.backgroundArgb, true));
        g.fillRect(0, 0, outW, outH);
        g.setComposite(AlphaComposite.SrcOver);
        for (DrawOp op : plan.ops) {
            if (op.text != null) drawText(op);
            else drawImageOp(op);
        }
        g.setTransform(new AffineTransform());
        g.setComposite(AlphaComposite.SrcOver);
        return target;
    }

    public void dispose() {
        g.dispose();
        fxCache.clear();
    }

    public int outWidth() { return outW; }

    public int outHeight() { return outH; }

    private void drawImageOp(DrawOp op) {
        if (op.texPath == null) return;
        float bxx = (float) Math.hypot(op.m[0], op.m[3]);
        float byy = (float) Math.hypot(op.m[1], op.m[4]);
        if (bxx <= 0.0001f) bxx = 1f;
        if (byy <= 0.0001f) byy = 1f;
        int dw = Math.max(1, Math.round(op.w * sx * bxx));
        int dh = Math.max(1, Math.round(op.h * sy * byy));
        String baseKey = op.texPath + "|" + op.srcX + "," + op.srcY + "," + op.srcW + "," + op.srcH + "|" + dw + "x" + dh;
        BufferedImage img;
        try {
            img = source.frame(op.texPath, op.srcPage, op.srcX, op.srcY, op.srcW, op.srcH, dw, dh);
        } catch (IOException ex) {
            warnOnce("tex:" + op.texPath, "贴图解码失败 " + op.texPath + ": " + ex.getMessage());
            return;
        }
        if (op.blurPx > 0f) {
            int radius = Math.max(1, Math.round(op.blurPx * sx));
            String key = baseKey + "|blur" + radius;
            BufferedImage blurred = fxCache.get(key);
            if (blurred == null) {
                blurred = blur(img, radius);
                fxCache.put(key, blurred);
            }
            img = blurred;
        }
        if ((op.tint & 0xFFFFFFFF) != 0xFFFFFFFF) {
            String key = baseKey + "|tint" + Integer.toHexString(op.tint);
            BufferedImage tinted = fxCache.get(key);
            if (tinted == null) {
                tinted = tint(img, op.tint);
                fxCache.put(key, tinted);
            }
            img = tinted;
        }
        Composite comp = op.blendMode == 1
                ? AlphaComposite.getInstance(AlphaComposite.SRC_OVER, op.alpha)
                : AlphaComposite.getInstance(AlphaComposite.SRC_OVER, op.alpha);
        if (op.blendMode == 1) warnOnce("blend:add", "additive 混合在 Java2D 预览里按 SRC_OVER 处理（Android 端用 PorterDuff.ADD）");
        g.setComposite(comp);
        if (op.mesh != null && op.meshCols > 0 && op.meshRows > 0) {
            drawMesh(img, op);
        } else {
            AffineTransform at = new AffineTransform();
            at.scale(sx, sy);
            at.concatenate(new AffineTransform(op.m[0], op.m[3], op.m[1], op.m[4], op.m[2], op.m[5]));
            at.scale((float) op.w / dw, (float) op.h / dh);
            g.drawImage(img, at, null);
        }
    }

    private void drawMesh(BufferedImage img, DrawOp op) {
        int cols = op.meshCols, rows = op.meshRows;
        int need = (cols + 1) * (rows + 1) * 2;
        if (op.mesh.length < need) return;
        int iw = img.getWidth(), ih = img.getHeight();
        Path2D.Float quad = new Path2D.Float();
        Shape oldClip = g.getClip();
        for (int j = 0; j < rows; j++) {
            float s0y = (float) j * ih / rows;
            float s1y = (float) (j + 1) * ih / rows;
            for (int i = 0; i < cols; i++) {
                float s0x = (float) i * iw / cols;
                float s1x = (float) (i + 1) * iw / cols;
                int b00 = (j * (cols + 1) + i) * 2;
                int b10 = b00 + 2;
                int b01 = (((j + 1) * (cols + 1)) + i) * 2;
                int b11 = b01 + 2;
                float x00 = op.mesh[b00] * sx, y00 = op.mesh[b00 + 1] * sy;
                float x10 = op.mesh[b10] * sx, y10 = op.mesh[b10 + 1] * sy;
                float x01 = op.mesh[b01] * sx, y01 = op.mesh[b01 + 1] * sy;
                float x11 = op.mesh[b11] * sx, y11 = op.mesh[b11 + 1] * sy;
                AffineTransform at = affine(s0x, s0y, s1x, s0y, s0x, s1y, x00, y00, x10, y10, x01, y01);
                if (at == null) continue;
                quad.reset();
                quad.moveTo(x00, y00);
                quad.lineTo(x10, y10);
                quad.lineTo(x11, y11);
                quad.lineTo(x01, y01);
                quad.closePath();
                g.clip(quad);
                g.drawImage(img, at, null);
                g.setClip(oldClip);
            }
        }
        g.setClip(oldClip);
    }

    private static AffineTransform affine(double x0, double y0, double x1, double y1, double x2, double y2,
                                          double X0, double Y0, double X1, double Y1, double X2, double Y2) {
        double ux = x1 - x0, uy = y1 - y0, vx = x2 - x0, vy = y2 - y0;
        double det = ux * vy - vx * uy;
        if (Math.abs(det) < 1e-9) return null;
        double Ux = X1 - X0, Uy = Y1 - Y0, Vx = X2 - X0, Vy = Y2 - Y0;
        double a = (Ux * vy - Vx * uy) / det;
        double b = (Vx * ux - Ux * vx) / det;
        double c = (Uy * vy - Vy * uy) / det;
        double d = (Vy * ux - Uy * vx) / det;
        double tx = X0 - a * x0 - b * y0;
        double ty = Y0 - c * x0 - d * y0;
        return new AffineTransform(a, c, b, d, tx, ty);
    }

    private void drawText(DrawOp op) {
        if (op.text == null || op.text.isEmpty()) return;
        AffineTransform at = new AffineTransform();
        at.scale(sx, sy);
        at.concatenate(new AffineTransform(op.m[0], op.m[3], op.m[1], op.m[4], op.m[2], op.m[5]));
        g.setTransform(at);
        g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, op.alpha));
        int size = Math.max(1, Math.round(op.fontSize));
        g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, size));
        FontMetrics fm = g.getFontMetrics();
        int tw = fm.stringWidth(op.text);
        float x = op.textAlign == 0 ? 0f : (op.textAlign == 2 ? op.w - tw : (op.w - tw) / 2f);
        float y = (op.h - fm.getHeight()) / 2f + fm.getAscent();
        g.setColor(new Color(op.textColor, true));
        g.drawString(op.text, x, y);
        g.setTransform(new AffineTransform());
    }

    private static BufferedImage tint(BufferedImage src, int tint) {
        int tr = (tint >> 16) & 0xFF, tg = (tint >> 8) & 0xFF, tb = tint & 0xFF;
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        int[] a = data(src), b = data(out);
        for (int i = 0; i < a.length; i++) {
            int c = a[i];
            int alpha = (c >>> 24) & 0xFF;
            int r = ((c >> 16) & 0xFF) * tr / 255;
            int gg = ((c >> 8) & 0xFF) * tg / 255;
            int bb = (c & 0xFF) * tb / 255;
            b[i] = (alpha << 24) | (r << 16) | (gg << 8) | bb;
        }
        return out;
    }

    private static BufferedImage blur(BufferedImage src, int radius) {
        int f = 4;
        int sw = Math.max(1, src.getWidth() / f);
        int sh = Math.max(1, src.getHeight() / f);
        BufferedImage small = new BufferedImage(sw, sh, BufferedImage.TYPE_INT_ARGB);
        Graphics2D sg = small.createGraphics();
        sg.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        sg.drawImage(src, 0, 0, sw, sh, null);
        sg.dispose();
        int r = Math.max(1, Math.round((float) radius / f));
        for (int pass = 0; pass < 3; pass++) {
            boxBlurH(small, r);
            boxBlurV(small, r);
        }
        BufferedImage out = new BufferedImage(src.getWidth(), src.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D og = out.createGraphics();
        og.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        og.drawImage(small, 0, 0, src.getWidth(), src.getHeight(), null);
        og.dispose();
        return out;
    }

    private static void boxBlurH(BufferedImage img, int r) {
        int w = img.getWidth(), h = img.getHeight();
        int[] px = data(img);
        int[] tmp = new int[w];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int ar = 0, ag = 0, ab = 0, aa = 0;
            for (int k = -r; k <= r; k++) {
                int x = clamp(k, 0, w - 1);
                int c = px[row + x];
                aa += (c >>> 24) & 0xFF; ar += (c >> 16) & 0xFF; ag += (c >> 8) & 0xFF; ab += c & 0xFF;
            }
            int n = 2 * r + 1;
            for (int x = 0; x < w; x++) {
                tmp[x] = ((aa / n) << 24) | ((ar / n) << 16) | ((ag / n) << 8) | (ab / n);
                int xa = clamp(x - r, 0, w - 1), xb = clamp(x + r + 1, 0, w - 1);
                int ca = px[row + xa], cb = px[row + xb];
                aa += ((cb >>> 24) & 0xFF) - ((ca >>> 24) & 0xFF);
                ar += ((cb >> 16) & 0xFF) - ((ca >> 16) & 0xFF);
                ag += ((cb >> 8) & 0xFF) - ((ca >> 8) & 0xFF);
                ab += (cb & 0xFF) - (ca & 0xFF);
            }
            System.arraycopy(tmp, 0, px, row, w);
        }
    }

    private static void boxBlurV(BufferedImage img, int r) {
        int w = img.getWidth(), h = img.getHeight();
        int[] px = data(img);
        int[] tmp = new int[h];
        for (int x = 0; x < w; x++) {
            int ar = 0, ag = 0, ab = 0, aa = 0;
            for (int k = -r; k <= r; k++) {
                int y = clamp(k, 0, h - 1);
                int c = px[y * w + x];
                aa += (c >>> 24) & 0xFF; ar += (c >> 16) & 0xFF; ag += (c >> 8) & 0xFF; ab += c & 0xFF;
            }
            int n = 2 * r + 1;
            for (int y = 0; y < h; y++) {
                tmp[y] = ((aa / n) << 24) | ((ar / n) << 16) | ((ag / n) << 8) | (ab / n);
                int ya = clamp(y - r, 0, h - 1), yb = clamp(y + r + 1, 0, h - 1);
                int ca = px[ya * w + x], cb = px[yb * w + x];
                aa += ((cb >>> 24) & 0xFF) - ((ca >>> 24) & 0xFF);
                ar += ((cb >> 16) & 0xFF) - ((ca >> 16) & 0xFF);
                ag += ((cb >> 8) & 0xFF) - ((ca >> 8) & 0xFF);
                ab += (cb & 0xFF) - (ca & 0xFF);
            }
            for (int y = 0; y < h; y++) px[y * w + x] = tmp[y];
        }
    }

    private static int[] data(BufferedImage img) {
        return ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
    }

    private static int clamp(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

    private void warnOnce(String key, String msg) {
        if (warned.add(key)) System.out.println("[preview warn] " + msg);
    }
}