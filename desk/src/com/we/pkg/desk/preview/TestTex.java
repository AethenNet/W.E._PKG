package com.we.pkg.desk.preview;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * JVM test decoder for Wallpaper Engine .tex files: reads the multi-page TEXB container itself so the
 * desk preview can verify per-page sprite sheets (粉毛 = page0 2x3 + page1 1x2) without waiting for the
 * core decoder's page API. Supports embedded PNG, RGBA8 (texFormat 0 / flags 7) and 8-bit gray (fmt 9).
 */
final class TestTex {
    private static final byte[] PNG_SIG = { (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A };

    static final class Raw {
        int w, h;
        /** RGBA8 (4 bytes/px) or gray8 (1 byte/px) when argb == null. */
        byte[] rgba;
        boolean gray;
        int[] argb;
    }

    static final class Pages {
        int count;
        Raw[] pages;
        int frameCount;
        int frameW, frameH;
        double frameDur;
        int[] pageW, pageH;
    }

    private TestTex() { }

    private static final class PageInfo {
        int w, h, compression, uncompressed, payloadOff, compressed;
    }

    static Pages decodePages(byte[] data) throws IOException {
        if (data.length < 64 || !"TEXV0005".equals(readStr(data, 0, 9))) throw new IOException("not TEX data");
        int strSize = 9;
        if (!"TEXI0001".equals(readStr(data, 9, 9))) {
            if ("TEXV0005".equals(readStr(data, 0, 16)) && "TEXI0001".equals(readStr(data, 16, 16))) strSize = 16;
            else throw new IOException("TEX header mismatch");
        }
        int p = 2 * strSize;
        int texFormat = i32(data, p); p += 4;
        int flags = i32(data, p); p += 4;
        p += 8; // image width/height
        int texW = i32(data, p); p += 4;
        int texH = i32(data, p); p += 4;
        p += 4; // unknown
        String cont = readStr(data, p, strSize); p += strSize;
        if (!cont.startsWith("TEXB000")) throw new IOException("unsupported TEX container " + cont);
        int version = Integer.parseInt(cont.substring(4, 8));
        int pageCount = i32(data, p); p += 4;
        if (pageCount <= 0 || pageCount > 1024) throw new IOException("bad TEX page count " + pageCount);
        int imageFormat = -1;
        if (version >= 3) {
            imageFormat = i32(data, p); p += 4;
            if (version == 4) {
                int video = i32(data, p); p += 4;
                if (imageFormat != 35 && video == 0) version = 3;
            }
        }
        List<PageInfo> infos = new ArrayList<PageInfo>(pageCount);
        for (int image = 0; image < pageCount; image++) {
            int mips = i32(data, p); p += 4;
            if (mips <= 0 || mips > 64) throw new IOException("bad mip count " + mips);
            for (int mip = 0; mip < mips; mip++) {
                if (version == 4) {
                    p += 8;
                    while (p < data.length && data[p] != 0) p++;
                    p++;
                    p += 4;
                }
                int mw = i32(data, p); p += 4;
                int mh = i32(data, p); p += 4;
                int compression = 0, uncompressed = 0;
                if (version >= 2) {
                    compression = i32(data, p); p += 4;
                    uncompressed = i32(data, p); p += 4;
                }
                int compressed = i32(data, p); p += 4;
                if (mw <= 0 || mh <= 0 || mw > 20000 || mh > 20000) throw new IOException("bad mip size " + mw + "x" + mh);
                if (p + compressed > data.length) throw new IOException("truncated TEX payload");
                if (mip == 0) {
                    PageInfo pi = new PageInfo();
                    pi.w = mw;
                    pi.h = mh;
                    pi.compression = compression;
                    pi.uncompressed = uncompressed;
                    pi.payloadOff = p;
                    pi.compressed = compressed;
                    infos.add(pi);
                }
                p += compressed;
            }
        }
        Pages pages = new Pages();
        pages.count = pageCount;
        pages.pages = new Raw[pageCount];
        pages.pageW = new int[pageCount];
        pages.pageH = new int[pageCount];
        boolean isGray = texFormat == 9;
        boolean isRgba = texFormat == 0 && flags == 7;
        for (int i = 0; i < pageCount; i++) {
            PageInfo pi = infos.get(i);
            Raw raw = decodePage(data, pi, isGray, isRgba);
            pages.pages[i] = raw;
            pages.pageW[i] = raw.w;
            pages.pageH[i] = raw.h;
        }
        readAnimation(data, p, strSize, pages);
        if (pages.frameW <= 0) pages.frameW = texW;
        if (pages.frameH <= 0) pages.frameH = texH;
        return pages;
    }

    private static Raw decodePage(byte[] data, PageInfo pi, boolean isGray, boolean isRgba) throws IOException {
        Raw raw = new Raw();
        int png = indexOf(data, PNG_SIG, pi.payloadOff, pi.payloadOff + pi.compressed);
        if (png >= 0) {
            int len = pi.payloadOff + pi.compressed - png;
            try {
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(data, png, len));
                if (img != null) {
                    int iw = img.getWidth(), ih = img.getHeight();
                    int[] argb = new int[iw * ih];
                    img.getRGB(0, 0, iw, ih, argb, 0, iw);
                    raw.w = iw;
                    raw.h = ih;
                    raw.argb = argb;
                    return raw;
                }
            } catch (IOException ignore) { }
        }
        if (!isGray && !isRgba) {
            throw new IOException("TestTex unsupported TEX encoding texFormat=" + (isGray ? 9 : -1) + " (core Tex handles it)");
        }
        int bpp = isRgba ? 4 : 1;
        long expectedL = (long) pi.w * pi.h * bpp;
        if (expectedL > 420000000L) throw new IOException("TEX page too large " + expectedL);
        int expected = (int) expectedL;
        byte[] out = new byte[expected];
        if (pi.compression == 1) {
            int got = lz4(data, pi.payloadOff, pi.compressed, out, expected);
            if (got != expected) throw new IOException("TEX LZ4 size " + got + " != " + expected);
        } else {
            if (pi.compressed < expected) throw new IOException("TEX raw payload too small");
            System.arraycopy(data, pi.payloadOff, out, 0, expected);
        }
        raw.w = pi.w;
        raw.h = pi.h;
        raw.gray = isGray;
        raw.rgba = out;
        return raw;
    }

    private static void readAnimation(byte[] data, int p, int strSize, Pages pages) {
        try {
            int tagPos = -1;
            if (p + strSize <= data.length && readStr(data, p, strSize).startsWith("TEXS000")) tagPos = p;
            if (tagPos < 0) tagPos = indexOf(data, "TEXS000".getBytes(), 0, data.length);
            if (tagPos < 0) return;
            String tag = readStr(data, tagPos, strSize);
            int ver = tag.charAt(7) - '0';
            if (ver < 1 || ver > 3) return;
            int q = tagPos + strSize;
            int frames = i32(data, q); q += 4;
            if (frames <= 0 || frames > 100000) return;
            pages.frameCount = frames;
            if (ver == 3) {
                pages.frameW = i32(data, q);
                pages.frameH = i32(data, q + 4);
                q += 8;
            }
            float ft = Float.intBitsToFloat(i32(data, q + 4));
            if (ft >= 0.005f && ft <= 5f) pages.frameDur = ft;
        } catch (RuntimeException ignore) { }
    }

    static int[] fullArgb(Raw raw) {
        if (raw.argb != null) return raw.argb;
        int n = raw.w * raw.h;
        int[] out = new int[n];
        if (raw.gray) {
            for (int i = 0; i < n; i++) {
                int v = raw.rgba[i] & 0xFF;
                out[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
            }
        } else {
            for (int i = 0; i < n; i++) {
                int o = i * 4;
                out[i] = ((raw.rgba[o + 3] & 0xFF) << 24)
                        | ((raw.rgba[o] & 0xFF) << 16)
                        | ((raw.rgba[o + 1] & 0xFF) << 8)
                        | (raw.rgba[o + 2] & 0xFF);
            }
        }
        return out;
    }

    static BufferedImage scaleRegion(Raw raw, int sx, int sy, int sw, int sh, int dw, int dh) {
        BufferedImage img = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_ARGB);
        int[] out = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
        float fx = (float) sw / dw;
        float fy = (float) sh / dh;
        int maxW = raw.w - 1, maxH = raw.h - 1;
        for (int y = 0; y < dh; y++) {
            float syf = sy + (y + 0.5f) * fy - 0.5f;
            int y0 = (int) Math.floor(syf);
            float ty = syf - y0;
            int y1 = y0 + 1;
            if (y0 < 0) y0 = 0;
            if (y0 > maxH) y0 = maxH;
            if (y1 < 0) y1 = 0;
            if (y1 > maxH) y1 = maxH;
            int row = y * dw;
            for (int x = 0; x < dw; x++) {
                float sxf = sx + (x + 0.5f) * fx - 0.5f;
                int x0 = (int) Math.floor(sxf);
                float tx = sxf - x0;
                int x1 = x0 + 1;
                if (x0 < 0) x0 = 0;
                if (x0 > maxW) x0 = maxW;
                if (x1 < 0) x1 = 0;
                if (x1 > maxW) x1 = maxW;
                out[row + x] = bilerp(pixel(raw, x0, y0), pixel(raw, x1, y0), pixel(raw, x0, y1), pixel(raw, x1, y1), tx, ty);
            }
        }
        return img;
    }

    private static int pixel(Raw raw, int x, int y) {
        if (raw.argb != null) return raw.argb[y * raw.w + x];
        int i = y * raw.w + x;
        if (raw.gray) {
            int v = raw.rgba[i] & 0xFF;
            return 0xFF000000 | (v << 16) | (v << 8) | v;
        }
        int o = i * 4;
        return ((raw.rgba[o + 3] & 0xFF) << 24)
                | ((raw.rgba[o] & 0xFF) << 16)
                | ((raw.rgba[o + 1] & 0xFF) << 8)
                | (raw.rgba[o + 2] & 0xFF);
    }

    private static int bilerp(int c00, int c10, int c01, int c11, float tx, float ty) {
        float w00 = (1f - tx) * (1f - ty), w10 = tx * (1f - ty), w01 = (1f - tx) * ty, w11 = tx * ty;
        int a = (int) (((c00 >>> 24) & 0xFF) * w00 + ((c10 >>> 24) & 0xFF) * w10 + ((c01 >>> 24) & 0xFF) * w01 + ((c11 >>> 24) & 0xFF) * w11 + 0.5f);
        int r = (int) (((c00 >> 16) & 0xFF) * w00 + ((c10 >> 16) & 0xFF) * w10 + ((c01 >> 16) & 0xFF) * w01 + ((c11 >> 16) & 0xFF) * w11 + 0.5f);
        int g = (int) (((c00 >> 8) & 0xFF) * w00 + ((c10 >> 8) & 0xFF) * w10 + ((c01 >> 8) & 0xFF) * w01 + ((c11 >> 8) & 0xFF) * w11 + 0.5f);
        int b = (int) ((c00 & 0xFF) * w00 + (c10 & 0xFF) * w10 + (c01 & 0xFF) * w01 + (c11 & 0xFF) * w11 + 0.5f);
        return (clamp255(a) << 24) | (clamp255(r) << 16) | (clamp255(g) << 8) | clamp255(b);
    }

    private static int clamp255(int v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }

    // -------------------------------------------------------------- byte utils

    static int i32(byte[] d, int o) {
        return (d[o] & 0xFF) | ((d[o + 1] & 0xFF) << 8) | ((d[o + 2] & 0xFF) << 16) | ((d[o + 3] & 0xFF) << 24);
    }

    private static String readStr(byte[] data, int pos, int size) {
        int n = 0;
        while (n < size && pos + n < data.length && data[pos + n] != 0) n++;
        return new String(data, pos, n, java.nio.charset.Charset.forName("US-ASCII"));
    }

    static int indexOf(byte[] d, byte[] needle, int from, int to) {
        int n = Math.min(d.length, to) - needle.length;
        outer:
        for (int i = Math.max(0, from); i <= n; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (d[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    /** Raw LZ4 block decompress (same variant as the core Lz4 decoder for TEXB payloads). */
    static int lz4(byte[] src, int srcOff, int srcLen, byte[] dst, int dstLen) throws IOException {
        int end = srcOff + srcLen;
        int sp = srcOff;
        int dp = 0;
        while (sp < end) {
            int token = src[sp++] & 0xFF;
            int lit = token >>> 4;
            if (lit == 15) {
                int b;
                do {
                    if (sp >= end) throw new IOException("LZ4 truncated");
                    b = src[sp++] & 0xFF;
                    lit += b;
                } while (b == 255);
            }
            if (dp + lit > dstLen) throw new IOException("LZ4 overflow");
            System.arraycopy(src, sp, dst, dp, lit);
            sp += lit;
            dp += lit;
            if (sp >= end) break;
            int off = (src[sp] & 0xFF) | ((src[sp + 1] & 0xFF) << 8);
            sp += 2;
            int match = token & 0xF;
            if (match == 15) {
                int b;
                do {
                    if (sp >= end) throw new IOException("LZ4 truncated");
                    b = src[sp++] & 0xFF;
                    match += b;
                } while (b == 255);
            }
            match += 4;
            int mp = dp - off;
            if (mp < 0) throw new IOException("LZ4 bad match");
            if (dp + match > dstLen) throw new IOException("LZ4 overflow");
            for (int i = 0; i < match; i++) dst[dp + i] = dst[mp + i];
            dp += match;
        }
        return dp;
    }
}
