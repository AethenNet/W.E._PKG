package com.we.pkg.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.Inflater;

/**
 * Minimal, platform-independent PNG decoder used for embedded textures.
 * Supports non-interlaced images with bit depths 1/2/4/8/16 and color types
 * 0 (gray), 2 (RGB), 3 (palette), 4 (gray+alpha) and 6 (RGBA).
 *
 * <p>Decoding is row-streaming: the zlib stream is inflated one scanline at a
 * time and only the requested scanlines/columns are converted, so a crop never
 * materialises the whole image (no full raw buffer, no full ARGB array).</p>
 */
final class Png {
    private static final byte[] SIG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    private Png() {}

    static boolean isPng(byte[] d, int off) {
        if (d == null || off < 0 || off + 8 > d.length) return false;
        for (int i = 0; i < 8; i++) if (d[off + i] != SIG[i]) return false;
        return true;
    }

    /** Width/height from the IHDR chunk (big-endian). */
    static int[] dimensions(byte[] d, int off) throws IOException {
        if (!isPng(d, off) || off + 24 > d.length) throw new IOException("PNG: bad header");
        return new int[] {be32(d, off + 16), be32(d, off + 20)};
    }

    static int[] decode(byte[] d) throws IOException {
        return decode(d, 0, d.length);
    }

    static int[] decode(byte[] d, int off, int len) throws IOException {
        return decodeImpl(d, off, len, -1, -1, -1, -1);
    }

    /** Decodes only the given rectangle (top-left origin), row by row. */
    static int[] decodeCrop(byte[] d, int off, int len, int x, int y, int w, int h) throws IOException {
        return decodeImpl(d, off, len, x, y, w, h);
    }

    private static int[] decodeImpl(byte[] d, int off, int len, int cropX, int cropY, int cropW, int cropH) throws IOException {
        if (d == null) throw new IOException("PNG: null data");
        if (off < 0 || len < 8 || off + len > d.length) throw new IOException("PNG: bad range");
        if (!isPng(d, off)) throw new IOException("PNG: bad signature");
        int p = off + 8;
        int end = off + len;
        int width = 0, height = 0, bitDepth = 0, colorType = -1, interlace = 0;
        boolean sawIhdr = false;
        byte[] palette = null;
        byte[] trns = null;
        List<int[]> idat = new ArrayList<int[]>();
        while (p + 8 <= end) {
            int clen = be32(d, p);
            if (clen < 0) throw new IOException("PNG: bad chunk length");
            String type = new String(d, p + 4, 4, "US-ASCII");
            p += 8;
            if (p + clen + 4 > end) throw new IOException("PNG: chunk past end: " + type);
            if ("IHDR".equals(type)) {
                if (clen < 13) throw new IOException("PNG: short IHDR");
                width = be32(d, p);
                height = be32(d, p + 4);
                bitDepth = d[p + 8] & 0xFF;
                colorType = d[p + 9] & 0xFF;
                int compression = d[p + 10] & 0xFF;
                int filter = d[p + 11] & 0xFF;
                interlace = d[p + 12] & 0xFF;
                if (compression != 0) throw new IOException("PNG: unsupported compression " + compression);
                if (filter != 0) throw new IOException("PNG: unsupported filter method " + filter);
                if (interlace != 0) throw new IOException("PNG: interlaced images unsupported");
                sawIhdr = true;
            } else if ("PLTE".equals(type)) {
                palette = new byte[clen];
                System.arraycopy(d, p, palette, 0, clen);
            } else if ("tRNS".equals(type)) {
                trns = new byte[clen];
                System.arraycopy(d, p, trns, 0, clen);
            } else if ("IDAT".equals(type)) {
                idat.add(new int[] {p, clen});
            } else if ("IEND".equals(type)) {
                break;
            }
            p += clen + 4;
        }
        if (!sawIhdr) throw new IOException("PNG: missing IHDR");
        if (width <= 0 || height <= 0 || width > 65535 || height > 65535) throw new IOException("PNG: bad dimensions " + width + "x" + height);
        if (idat.isEmpty()) throw new IOException("PNG: missing IDAT");
        int channels;
        switch (colorType) {
            case 0: channels = 1; break;
            case 2: channels = 3; break;
            case 3: channels = 1; break;
            case 4: channels = 2; break;
            case 6: channels = 4; break;
            default: throw new IOException("PNG: unsupported color type " + colorType);
        }
        if (bitDepth != 1 && bitDepth != 2 && bitDepth != 4 && bitDepth != 8 && bitDepth != 16) {
            throw new IOException("PNG: unsupported bit depth " + bitDepth);
        }
        if (colorType == 3 && palette == null) throw new IOException("PNG: palette image without PLTE");
        long rowBytesL = ((long) width * channels * bitDepth + 7) / 8;
        if (rowBytesL > Integer.MAX_VALUE || rowBytesL + 1 > Integer.MAX_VALUE) throw new IOException("PNG: image too wide " + width);
        int rowBytes = (int) rowBytesL;
        int bpp = Math.max(1, (channels * bitDepth) / 8);
        int rx, ry, rw, rh;
        if (cropW <= 0) {
            rx = 0; ry = 0; rw = width; rh = height;
        } else {
            rx = cropX; ry = cropY; rw = cropW; rh = cropH;
            if (rx < 0 || ry < 0 || rw <= 0 || rh <= 0 || rx + rw > width || ry + rh > height) {
                throw new IOException("PNG: crop " + rx + "," + ry + " " + rw + "x" + rh + " outside " + width + "x" + height);
            }
        }
        int[] out = new int[rw * rh];
        byte[] row = new byte[1 + rowBytes];
        byte[] prev = new byte[rowBytes];
        Inflater inf = new Inflater();
        int idatIdx = 0;
        try {
            for (int y = 0; y < height; y++) {
                int filled = 0;
                while (filled < row.length) {
                    if (inf.needsInput()) {
                        if (idatIdx >= idat.size()) {
                            if (inf.finished()) break;
                            throw new IOException("PNG: truncated zlib stream at row " + y);
                        }
                        int[] r = idat.get(idatIdx++);
                        inf.setInput(d, r[0], r[1]);
                    }
                    int n = inf.inflate(row, filled, row.length - filled);
                    if (n == 0) {
                        if (inf.finished()) break;
                        if (inf.needsDictionary()) throw new IOException("PNG: zlib stream needs a dictionary");
                    }
                    filled += n;
                }
                if (filled != row.length) throw new IOException("PNG: inflated " + filled + " of " + row.length + " bytes at row " + y);
                int filter = row[0] & 0xFF;
                int[] pref = null;
                for (int i = 0; i < rowBytes; i++) {
                    int val = row[1 + i] & 0xFF;
                    int a = i >= bpp ? (row[1 + i - bpp] & 0xFF) : 0;
                    int b = prev[i] & 0xFF;
                    int c = i >= bpp ? (prev[i - bpp] & 0xFF) : 0;
                    int recon;
                    switch (filter) {
                        case 0: recon = val; break;
                        case 1: recon = val + a; break;
                        case 2: recon = val + b; break;
                        case 3: recon = val + ((a + b) >>> 1); break;
                        case 4: recon = val + paeth(a, b, c); break;
                        default: throw new IOException("PNG: bad row filter " + filter);
                    }
                    row[1 + i] = (byte) recon;
                }
                System.arraycopy(row, 1, prev, 0, rowBytes);
                if (y < ry || y >= ry + rh) continue;
                int outRow = (y - ry) * rw;
                int maxVal = (1 << bitDepth) - 1;
                for (int xx = 0; xx < rw; xx++) {
                    int x = rx + xx;
                    int r, g, b, al = 255;
                    if (bitDepth < 8) {
                        int idx = sampleBits(row, 1, x * bitDepth, bitDepth);
                        if (colorType == 3) {
                            if (idx * 3 + 2 >= palette.length) throw new IOException("PNG: palette index out of range");
                            r = palette[idx * 3] & 0xFF;
                            g = palette[idx * 3 + 1] & 0xFF;
                            b = palette[idx * 3 + 2] & 0xFF;
                            if (trns != null && idx < trns.length) al = trns[idx] & 0xFF;
                        } else {
                            int v = idx * 255 / maxVal;
                            r = g = b = v;
                        }
                    } else if (bitDepth == 8) {
                        int o = 1 + x * channels;
                        if (colorType == 0) {
                            r = g = b = row[o] & 0xFF;
                        } else if (colorType == 2) {
                            r = row[o] & 0xFF; g = row[o + 1] & 0xFF; b = row[o + 2] & 0xFF;
                        } else if (colorType == 3) {
                            int idx = row[o] & 0xFF;
                            if (idx * 3 + 2 >= palette.length) throw new IOException("PNG: palette index out of range");
                            r = palette[idx * 3] & 0xFF;
                            g = palette[idx * 3 + 1] & 0xFF;
                            b = palette[idx * 3 + 2] & 0xFF;
                            if (trns != null && idx < trns.length) al = trns[idx] & 0xFF;
                        } else if (colorType == 4) {
                            r = g = b = row[o] & 0xFF;
                            al = row[o + 1] & 0xFF;
                        } else {
                            r = row[o] & 0xFF; g = row[o + 1] & 0xFF; b = row[o + 2] & 0xFF; al = row[o + 3] & 0xFF;
                        }
                    } else {
                        int o = 1 + x * channels * 2;
                        if (colorType == 0) {
                            r = g = b = row[o] & 0xFF;
                        } else if (colorType == 2) {
                            r = row[o] & 0xFF; g = row[o + 2] & 0xFF; b = row[o + 4] & 0xFF;
                        } else if (colorType == 4) {
                            r = g = b = row[o] & 0xFF;
                            al = row[o + 2] & 0xFF;
                        } else {
                            r = row[o] & 0xFF; g = row[o + 2] & 0xFF; b = row[o + 4] & 0xFF; al = row[o + 6] & 0xFF;
                        }
                    }
                    out[outRow + xx] = (al << 24) | (r << 16) | (g << 8) | b;
                }
            }
        } catch (java.util.zip.DataFormatException e) {
            throw new IOException("PNG: bad zlib stream: " + e.getMessage(), e);
        } finally {
            inf.end();
        }
        return out;
    }

    private static int sampleBits(byte[] raw, int rowStart, int bitPos, int bitDepth) {
        int byteIndex = rowStart + (bitPos >>> 3);
        int bitInByte = bitPos & 7;
        int shift = 8 - bitDepth - bitInByte;
        return (raw[byteIndex] >>> shift) & ((1 << bitDepth) - 1);
    }

    private static int paeth(int a, int b, int c) {
        int p = a + b - c;
        int pa = Math.abs(p - a), pb = Math.abs(p - b), pc = Math.abs(p - c);
        if (pa <= pb && pa <= pc) return a;
        if (pb <= pc) return b;
        return c;
    }

    private static int be32(byte[] d, int p) {
        return ((d[p] & 0xFF) << 24) | ((d[p + 1] & 0xFF) << 16) | ((d[p + 2] & 0xFF) << 8) | (d[p + 3] & 0xFF);
    }
}
