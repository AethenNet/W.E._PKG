package com.we.pkg.core;

import java.io.IOException;

/** DXT1/BC1, DXT3/BC2 and DXT5/BC3 block decoders. Output is row-major ARGB int[]. */
public final class Dxt {
    public static final int DXT1 = 1, DXT3 = 3, DXT5 = 5;
    private Dxt() {}

    /** Decodes a full texture. */
    public static int[] decode(int w, int h, byte[] data, int type) throws IOException {
        return decodeRegionOrFull(w, h, data, type, 0, 0, w, h);
    }

    /**
     * Decodes only the block-aligned pixels covering the given rectangle
     * (top-left origin). Output is {@code cw * ch} ARGB pixels.
     */
    public static int[] decodeRegion(int w, int h, byte[] data, int type, int x, int y, int cw, int ch) throws IOException {
        return decodeRegionOrFull(w, h, data, type, x, y, cw, ch);
    }

    private static int[] decodeRegionOrFull(int w, int h, byte[] data, int type, int rx, int ry, int rw, int rh) throws IOException {
        if (w <= 0 || h <= 0) throw new IOException("DXT: bad size " + w + "x" + h);
        if (type != DXT1 && type != DXT3 && type != DXT5) throw new IOException("DXT: unsupported type " + type);
        if (data == null) throw new IOException("DXT: null data");
        if (rx < 0 || ry < 0 || rw <= 0 || rh <= 0 || rx + rw > w || ry + rh > h) {
            throw new IOException("DXT: bad region " + rx + "," + ry + " " + rw + "x" + rh + " in " + w + "x" + h);
        }
        int bw = (w + 3) >>> 2;
        int bh = (h + 3) >>> 2;
        int blockBytes = (type == DXT1) ? 8 : 16;
        long need = (long) bw * (long) bh * (long) blockBytes;
        if (need > Integer.MAX_VALUE) throw new IOException("DXT: texture too large " + w + "x" + h);
        if (data.length < need) {
            throw new IOException("DXT: short data for " + w + "x" + h + " type " + type + " need " + need + " got " + data.length);
        }
        int[] out = new int[rw * rh];
        int bx0 = rx >>> 2;
        int by0 = ry >>> 2;
        int bx1 = (rx + rw - 1) >>> 2;
        int by1 = (ry + rh - 1) >>> 2;
        int[] block = new int[16];
        for (int by = by0; by <= by1; by++) {
            for (int bx = bx0; bx <= bx1; bx++) {
                decodeBlockPixels(data, (by * bw + bx) * blockBytes, type, block);
                int gy0 = by << 2;
                for (int py = 0; py < 4; py++) {
                    int gy = gy0 + py;
                    if (gy < ry || gy >= ry + rh) continue;
                    int outRow = (gy - ry) * rw;
                    for (int px = 0; px < 4; px++) {
                        int gx = (bx << 2) + px;
                        if (gx < rx || gx >= rx + rw) continue;
                        out[outRow + (gx - rx)] = block[(py << 2) + px];
                    }
                }
            }
        }
        return out;
    }

    private static void decodeBlockPixels(byte[] data, int base, int type, int[] out) {
        int[] pal = new int[4];
        int[] alpha = new int[16];
        int colorBase;
        if (type == DXT1) {
            colorBase = base;
            for (int i = 0; i < 16; i++) alpha[i] = 255;
        } else if (type == DXT3) {
            colorBase = base + 8;
            for (int i = 0; i < 16; i++) {
                int nib = (data[base + (i >>> 1)] >>> ((i & 1) * 4)) & 0xF;
                alpha[i] = nib * 17;
            }
        } else {
            colorBase = base + 8;
            decodeDxt5Alpha(data, base, alpha);
        }
        int c0 = (data[colorBase] & 0xFF) | ((data[colorBase + 1] & 0xFF) << 8);
        int c1 = (data[colorBase + 2] & 0xFF) | ((data[colorBase + 3] & 0xFF) << 8);
        int r0 = ((c0 >>> 11) & 0x1F), g0 = ((c0 >>> 5) & 0x3F), b0 = (c0 & 0x1F);
        int r1 = ((c1 >>> 11) & 0x1F), g1 = ((c1 >>> 5) & 0x3F), b1 = (c1 & 0x1F);
        int rr0 = (r0 << 3) | (r0 >>> 2), gg0 = (g0 << 2) | (g0 >>> 4), bb0 = (b0 << 3) | (b0 >>> 2);
        int rr1 = (r1 << 3) | (r1 >>> 2), gg1 = (g1 << 2) | (g1 >>> 4), bb1 = (b1 << 3) | (b1 >>> 2);
        pal[0] = 0xFF000000 | (rr0 << 16) | (gg0 << 8) | bb0;
        pal[1] = 0xFF000000 | (rr1 << 16) | (gg1 << 8) | bb1;
        // BC2/BC3 color blocks always use four colors; only BC1 signals 1-bit alpha via c0 <= c1.
        boolean fourColor = (type != DXT1) || c0 > c1;
        if (fourColor) {
            pal[2] = 0xFF000000 | (((2 * rr0 + rr1) / 3) << 16) | (((2 * gg0 + gg1) / 3) << 8) | ((2 * bb0 + bb1) / 3);
            pal[3] = 0xFF000000 | (((rr0 + 2 * rr1) / 3) << 16) | (((gg0 + 2 * gg1) / 3) << 8) | ((bb0 + 2 * bb1) / 3);
        } else {
            pal[2] = 0xFF000000 | (((rr0 + rr1) / 2) << 16) | (((gg0 + gg1) / 2) << 8) | ((bb0 + bb1) / 2);
            pal[3] = 0x00000000;
        }
        int bits = (data[colorBase + 4] & 0xFF)
                | ((data[colorBase + 5] & 0xFF) << 8)
                | ((data[colorBase + 6] & 0xFF) << 16)
                | ((data[colorBase + 7] & 0xFF) << 24);
        for (int i = 0; i < 16; i++) {
            int idx = (bits >>> (i << 1)) & 3;
            int p = pal[idx];
            int a = (type == DXT1) ? (p >>> 24) : alpha[i];
            out[i] = (p & 0x00FFFFFF) | (a << 24);
        }
    }

    private static void decodeDxt5Alpha(byte[] data, int base, int[] alpha) {
        int a0 = data[base] & 0xFF;
        int a1 = data[base + 1] & 0xFF;
        int[] tab = new int[8];
        tab[0] = a0;
        tab[1] = a1;
        if (a0 > a1) {
            for (int i = 1; i < 7; i++) tab[i + 1] = ((7 - i) * a0 + i * a1) / 7;
        } else {
            for (int i = 1; i < 5; i++) tab[i + 1] = ((5 - i) * a0 + i * a1) / 5;
            tab[6] = 0;
            tab[7] = 255;
        }
        long bits = 0;
        for (int i = 0; i < 6; i++) bits |= ((long) (data[base + 2 + i] & 0xFF)) << (8 * i);
        for (int i = 0; i < 16; i++) alpha[i] = tab[(int) ((bits >>> (3 * i)) & 7)];
    }
}
