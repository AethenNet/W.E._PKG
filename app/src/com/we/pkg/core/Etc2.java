package com.we.pkg.core;

import java.io.IOException;

/**
 * CPU decoder for ETC2 RGB8 and ETC2_EAC RGBA8 blocks (Wallpaper Engine
 * texture type 5).
 *
 * <p>Blocks are big-endian 64-bit words. RGBA8 blocks are 16 bytes: an 8-byte
 * EAC alpha block followed by an 8-byte ETC2 RGB block. Algorithm follows the
 * Khronos Data Format Specification / OpenGL ES 3.0 ETC2 description.</p>
 */
public final class Etc2 {
    private Etc2() {}

    // ETC intensity modifier tables, indexed by [table codeword][pixel index].
    private static final int[][] ETC_MOD = {
        {2, 8, -2, -8},
        {5, 17, -5, -17},
        {9, 29, -9, -29},
        {13, 42, -13, -42},
        {18, 60, -18, -60},
        {24, 80, -24, -80},
        {33, 106, -33, -106},
        {47, 183, -47, -183},
    };
    private static final int[] ETC_DIST = {3, 6, 11, 16, 23, 32, 41, 64};
    private static final int[][] EAC_MOD = {
        {-3, -6, -9, -15, 2, 5, 8, 14},
        {-3, -7, -10, -13, 2, 6, 9, 12},
        {-2, -5, -8, -13, 1, 4, 7, 12},
        {-2, -4, -6, -13, 1, 3, 5, 12},
        {-3, -6, -8, -12, 2, 5, 7, 11},
        {-3, -7, -9, -11, 2, 6, 8, 10},
        {-4, -7, -8, -11, 3, 6, 7, 10},
        {-3, -5, -8, -11, 2, 4, 7, 10},
        {-2, -6, -8, -10, 1, 5, 7, 9},
        {-2, -5, -8, -10, 1, 4, 7, 9},
        {-2, -4, -8, -10, 1, 3, 7, 9},
        {-2, -5, -7, -10, 1, 4, 6, 9},
        {-3, -4, -7, -10, 2, 3, 6, 9},
        {-1, -2, -3, -10, 0, 1, 2, 9},
        {-4, -6, -8, -9, 3, 5, 7, 8},
        {-3, -5, -7, -9, 2, 4, 6, 8},
    };

    /** ETC2/EAC RGBA8 (16 bytes/block) or ETC2 RGB8 (8 bytes/block), auto-detected. */
    public static int[] decode(int w, int h, byte[] data) throws IOException {
        return decodeRegionOrFull(w, h, data, 0, 0, w, h);
    }

    /** Explicit RGBA8 (EAC) or RGB8 decode. */
    public static int[] decode(int w, int h, byte[] data, boolean rgba) throws IOException {
        if (rgba) return decodeRegionOrFull(w, h, data, 0, 0, w, h);
        return decodeRegionOrFull(w, h, data, 0, 0, w, h);
    }

    /** Decodes only the blocks covering the given rectangle (top-left origin). */
    public static int[] decodeRegion(int w, int h, byte[] data, int x, int y, int cw, int ch) throws IOException {
        return decodeRegionOrFull(w, h, data, x, y, cw, ch);
    }

    private static int[] decodeRegionOrFull(int w, int h, byte[] data, int rx, int ry, int rw, int rh) throws IOException {
        if (w <= 0 || h <= 0) throw new IOException("ETC2: bad size " + w + "x" + h);
        if (data == null) throw new IOException("ETC2: null data");
        if (rx < 0 || ry < 0 || rw <= 0 || rh <= 0 || rx + rw > w || ry + rh > h) {
            throw new IOException("ETC2: bad region " + rx + "," + ry + " " + rw + "x" + rh + " in " + w + "x" + h);
        }
        long blocks = ((long) ((w + 3) >>> 2)) * ((h + 3) >>> 2);
        boolean rgba;
        if (data.length >= blocks * 16L) rgba = true;
        else if (data.length >= blocks * 8L) rgba = false;
        else throw new IOException("ETC2: short data for " + w + "x" + h + " need " + (blocks * 8L) + " got " + data.length);
        int bw = (w + 3) >>> 2;
        int bx0 = rx >>> 2, by0 = ry >>> 2;
        int bx1 = (rx + rw - 1) >>> 2, by1 = (ry + rh - 1) >>> 2;
        int stride = rgba ? 16 : 8;
        int[] out = new int[rw * rh];
        int[] block = new int[16];
        for (int by = by0; by <= by1; by++) {
            for (int bx = bx0; bx <= bx1; bx++) {
                decodeBlockPixels(data, (by * bw + bx) * stride, rgba, block);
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

    private static void decodeBlockPixels(byte[] data, int off, boolean rgba, int[] out) {
        long alphaBlock = rgba ? readBe64(data, off) : -1L;
        long rgb = readBe64(data, off + (rgba ? 8 : 0));
        for (int py = 0; py < 4; py++) {
            for (int px = 0; px < 4; px++) {
                int[] c = decodeTexel(rgb, px, py);
                if (rgba) c[3] = eacAlpha(alphaBlock, px, py);
                out[(py << 2) + px] = (c[3] << 24) | (c[0] << 16) | (c[1] << 8) | c[2];
            }
        }
    }

    private static long readBe64(byte[] d, int off) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (d[off + i] & 0xFFL);
        return v;
    }

    private static int bits(long v, int shift, int mask) {
        return (int) ((v >>> shift) & mask);
    }

    private static int intBits(long w, int shift, int mask) {
        return (int) ((w >>> shift) & mask);
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    private static int extend4(long v) {
        int c = (int) (v & 0xF);
        return (c << 4) | c;
    }

    private static int extend5(long v) {
        int c = (int) (v & 0x1F);
        return (c << 3) | (c >>> 2);
    }

    private static int extend6(long v) {
        int c = (int) (v & 0x3F);
        return (c << 2) | (c >>> 4);
    }

    private static int extend7(long v) {
        int c = (int) (v & 0x7F);
        return (c << 1) | (c >>> 6);
    }

    private static int signExtend(int v, int bitsN) {
        int s = 1 << (bitsN - 1);
        return (v ^ s) - s;
    }

    private static int[] decodeTexel(long w, int x, int y) {
        int pixel = 4 * x + y;
        int index = (bits(w, pixel + 16, 1) << 1) | bits(w, pixel, 1);
        if (bits(w, 33, 1) == 0) {
            return etcSubblock(w, x, y, index, false);
        }
        int r = bits(w, 59, 0x1F);
        int g = bits(w, 51, 0x1F);
        int b = bits(w, 43, 0x1F);
        int dr = signExtend(bits(w, 56, 7), 3);
        int dg = signExtend(bits(w, 48, 7), 3);
        int db = signExtend(bits(w, 40, 7), 3);
        if (r + dr < 0 || r + dr > 31) return etcT(w, index);
        if (g + dg < 0 || g + dg > 31) return etcH(w, index);
        if (b + db < 0 || b + db > 31) return etcPlanar(w, x, y);
        return etcSubblock(w, x, y, index, true);
    }

    private static int[] etcSubblock(long w, int x, int y, int index, boolean differential) {
        boolean flip = bits(w, 32, 1) == 1;
        boolean second = (!flip && x >= 2) || (flip && y >= 2);
        int r, g, b;
        if (!differential) {
            if (!second) {
                r = extend4(w >>> 60);
                g = extend4(w >>> 52);
                b = extend4(w >>> 44);
            } else {
                r = extend4(w >>> 56);
                g = extend4(w >>> 48);
                b = extend4(w >>> 40);
            }
        } else {
            if (!second) {
                r = extend5(w >>> 59);
                g = extend5(w >>> 51);
                b = extend5(w >>> 43);
            } else {
                r = extend5(intBits(w, 59, 0x1F) + signExtend(bits(w, 56, 7), 3));
                g = extend5(intBits(w, 51, 0x1F) + signExtend(bits(w, 48, 7), 3));
                b = extend5(intBits(w, 43, 0x1F) + signExtend(bits(w, 40, 7), 3));
            }
        }
        int table = second ? bits(w, 34, 7) : bits(w, 37, 7);
        int m = ETC_MOD[table][index];
        return new int[] {clamp255(r + m), clamp255(g + m), clamp255(b + m), 255};
    }

    private static int[] paint(int[] c, int d) {
        return new int[] {clamp255(c[0] + d), clamp255(c[1] + d), clamp255(c[2] + d), 255};
    }

    private static int[] etcT(long w, int index) {
        int[] c1 = {
            extend4(bits(w, 57, 0xC) | bits(w, 56, 3)),
            extend4(w >>> 52),
            extend4(w >>> 48),
        };
        int[] c2 = {
            extend4(w >>> 44),
            extend4(w >>> 40),
            extend4(w >>> 36),
        };
        int d = ETC_DIST[bits(w, 33, 6) | bits(w, 32, 1)];
        switch (index) {
            case 0: return paint(c1, 0);
            case 1: return paint(c2, d);
            case 2: return paint(c2, 0);
            default: return paint(c2, -d);
        }
    }

    private static int[] etcH(long w, int index) {
        int r1 = bits(w, 59, 0xF);
        int g1 = bits(w, 55, 0xE) | bits(w, 52, 1);
        int b1 = bits(w, 48, 0x8) | bits(w, 47, 7);
        int r2 = bits(w, 43, 0xF);
        int g2 = bits(w, 39, 0xF);
        int b2 = bits(w, 35, 0xF);
        int di = bits(w, 32, 4) | bits(w, 31, 2);
        if (((r1 << 8) | (g1 << 4) | b1) >= ((r2 << 8) | (g2 << 4) | b2)) di |= 1;
        int d = ETC_DIST[di];
        int[] c1 = {extend4(r1), extend4(g1), extend4(b1)};
        int[] c2 = {extend4(r2), extend4(g2), extend4(b2)};
        switch (index) {
            case 0: return paint(c1, d);
            case 1: return paint(c1, -d);
            case 2: return paint(c2, d);
            default: return paint(c2, -d);
        }
    }

    private static int[] etcPlanar(long w, int x, int y) {
        int[] o = {
            extend6(w >>> 57),
            extend7(bits(w, 50, 0x40) | bits(w, 49, 0x3F)),
            extend6(bits(w, 43, 0x20) | bits(w, 40, 0x18) | bits(w, 39, 7)),
        };
        int[] h = {
            extend6(bits(w, 33, 0x3E) | bits(w, 32, 1)),
            extend7(w >>> 25),
            extend6(w >>> 19),
        };
        int[] v = {
            extend6(w >>> 13),
            extend7(w >>> 6),
            extend6(w),
        };
        int[] out = new int[4];
        for (int c = 0; c < 3; c++) {
            out[c] = clamp255((x * (h[c] - o[c]) + y * (v[c] - o[c]) + 4 * o[c] + 2) >> 2);
        }
        out[3] = 255;
        return out;
    }

    private static int eacAlpha(long w, int x, int y) {
        int pixel = 4 * x + y;
        int index = bits(w, 45 - 3 * pixel, 7);
        int base = (int) (w >>> 56);
        int mul = bits(w, 52, 0xF);
        int mod = EAC_MOD[bits(w, 48, 0xF)][index];
        return clamp255(base + mod * mul);
    }
}
