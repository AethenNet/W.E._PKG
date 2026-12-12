package com.we.pkg.draw;

import android.graphics.Bitmap;

/** Simple 3-pass box blur on ARGB bitmaps (stack-blur style). */
final class Blur {
    private Blur() { }

    static Bitmap stack(Bitmap src, float radius) {
        int w = src.getWidth(), h = src.getHeight();
        int[] px = new int[w * h];
        src.getPixels(px, 0, w, 0, 0, w, h);
        int r = Math.max(1, Math.round(radius));
        for (int pass = 0; pass < 2; pass++) {
            px = boxH(px, w, h, r);
            px = boxV(px, w, h, r);
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        out.setPixels(px, 0, w, 0, 0, w, h);
        src.recycle();
        return out;
    }

    private static int[] boxH(int[] in, int w, int h, int r) {
        int[] out = new int[in.length];
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int a = 0, rr = 0, g = 0, b = 0, n = 0;
                int from = Math.max(0, x - r), to = Math.min(w - 1, x + r);
                for (int i = from; i <= to; i++) {
                    int c = in[row + i];
                    a += (c >>> 24) & 255; rr += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; n++;
                }
                out[row + x] = ((a / n) << 24) | ((rr / n) << 16) | ((g / n) << 8) | (b / n);
            }
        }
        return out;
    }

    private static int[] boxV(int[] in, int w, int h, int r) {
        int[] out = new int[in.length];
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) {
                int a = 0, rr = 0, g = 0, b = 0, n = 0;
                int from = Math.max(0, y - r), to = Math.min(h - 1, y + r);
                for (int i = from; i <= to; i++) {
                    int c = in[i * w + x];
                    a += (c >>> 24) & 255; rr += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255; n++;
                }
                out[y * w + x] = ((a / n) << 24) | ((rr / n) << 16) | ((g / n) << 8) | (b / n);
            }
        }
        return out;
    }
}
