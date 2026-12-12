package com.we.pkg.encode;

/** ARGB int[] -> YUV420 (planar I420 or semi-planar NV12), BT.601 limited range. */
public final class Yuv {
    private Yuv() { }

    public static void toYuv(int[] argb, byte[] out, int w, int h, boolean semiPlanar) {
        int frame = w * h;
        int half = frame / 4;
        // Y plane
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int c = argb[row + x];
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                int yy = ((66 * r + 129 * g + 25 * b + 128) >> 8) + 16;
                out[row + x] = (byte) (yy < 16 ? 16 : (yy > 235 ? 235 : yy));
            }
        }
        // chroma planes (2x2 average)
        int ci = frame;
        for (int y = 0; y < h; y += 2) {
            for (int x = 0; x < w; x += 2) {
                int r = 0, g = 0, b = 0;
                for (int dy = 0; dy < 2; dy++) {
                    int row = (y + dy) * w;
                    for (int dx = 0; dx < 2; dx++) {
                        int c = argb[row + x + dx];
                        r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255;
                    }
                }
                r /= 4; g /= 4; b /= 4;
                int u = ((-38 * r - 74 * g + 112 * b + 128) >> 8) + 128;
                int v = ((112 * r - 94 * g - 18 * b + 128) >> 8) + 128;
                if (u < 0) u = 0; if (u > 255) u = 255;
                if (v < 0) v = 0; if (v > 255) v = 255;
                int idx = (y / 2) * (w / 2) + (x / 2);
                if (semiPlanar) {
                    out[ci + idx * 2] = (byte) u;
                    out[ci + idx * 2 + 1] = (byte) v;
                } else {
                    out[ci + idx] = (byte) u;
                    out[ci + half + idx] = (byte) v;
                }
            }
        }
    }
}
