package com.we.pkg.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Method;

/**
 * Wallpaper Engine .tex decoder.
 *
 * <p>Fixed header: "TEXV0005", "TEXI0001", then int32 fields at offsets
 * 18 (texFormat), 22 (fmtB / legacy flags), 26/30 (image/display size),
 * 34/38 (texture size), 42 (unknown), then a TEXB0001..TEXB0004 container at
 * offset 46. Container: u32 pages, (v3+) i32 imageFormat, and per page a
 * mipmap list. Mipmap payloads may be raw, LZ4-compressed, or an embedded
 * image file (PNG/JPEG).</p>
 *
 * <p>Memory: {@link #decode(byte[])} keeps the source bytes and only eagerly
 * materialises page payloads up to {@value #EAGER_PAYLOAD_LIMIT} bytes; larger
 * LZ4 pages stay lazy. {@link #crop(int, int, int, int, int)} decodes only the
 * requested region (streaming LZ4 with a 64 KiB back-reference window for raw
 * formats, row-streaming PNG, block-aligned DXT/ETC2), so a 4K page crop peaks
 * at roughly the returned ARGB region instead of the full 199 MB page.</p>
 */
public class Tex {
    /** First mipmap pixel dimensions of page 0. */
    public int width, height;
    /** WE texture format (header off 18): 0=ARGB8888, 1=RGB888, 2=RGB565, 4=DXT5, 5=ETC2, 6=DXT3, 7=DXT1, 8=RG88/RG16, 9=R8/GREY8. */
    public int texFormat;
    /** FreeImage base-image format from the container (13=PNG, 2=JPEG, 35=MP4), -1 when absent. */
    public int imageFormat;
    /** First animation frame duration in seconds, 0 when not animated. */
    public double frameDur;

    // ---- extended metadata (public helper fields; contract above unchanged) ----
    public int imageWidth, imageHeight;
    public int texWidth, texHeight;
    /** Header fmtB (off 22): historical "flags" field (4=isGif, 32=video), not the pixel format. */
    public int fmtB;
    /** Alias of {@link #fmtB}. */
    public int flags;
    public int containerVersion;
    public int imageCount;
    public int mipCount;
    public int[] pageMipCount;
    public int mipWidth, mipHeight;
    /** 0=raw, 1=LZ4 (page 0). */
    public int payloadCompression;
    public boolean isVideo;
    public boolean isAnimated;
    public int frameCount;
    public int frameWidth, frameHeight;
    /** Page 0 mip 0 payload when currently materialised (may be null for large lazy LZ4 pages). */
    public byte[] payload;
    /** Non-fatal parse note, null when clean. */
    public String warning;
    /** Materialised page payloads; lazy pages are null until requested. */
    public byte[][] pagePayload;
    public int[] pageWidth;
    public int[] pageHeight;

    private int[] pageDataOffset;
    private int[] pageStoredBytes;
    private int[] pageUncompressedBytes;
    private int[] pageCompressionFlag;
    private byte[] src;
    private int[][] decodedPages;
    private int[] decodedPageW;
    private int[] decodedPageH;
    private int decodedWidth, decodedHeight;

    private static final int MAX_DIM = 32768;
    private static final long MAX_DECOMPRESSED = 512L * 1024 * 1024;
    /** LZ4/raw page payloads above this size are kept lazy so Android heap survives 4K textures. */
    private static final int EAGER_PAYLOAD_LIMIT = 32 * 1024 * 1024;

    private Tex() {}

    /** Reads headers and first-mipmap metadata only; does not inflate pixels and does not keep the source bytes. */
    public static Tex peek(byte[] data) throws IOException {
        return parse(data, false);
    }

    /** Parses headers, keeps the source bytes and materialises small page payloads (large LZ4 pages stay lazy). */
    public static Tex decode(byte[] data) throws IOException {
        return parse(data, true);
    }

    private static Tex parse(byte[] data, boolean keepSource) throws IOException {
        if (data == null) throw new IOException("Tex: null data");
        if (data.length < 64) throw new IOException("Tex: too short (" + data.length + " bytes)");

        int strSize = 9;
        if (!("TEXV0005".equals(readStr(data, 0, 9)) && "TEXI0001".equals(readStr(data, 9, 9)))) {
            if ("TEXV0005".equals(readStr(data, 0, 16)) && "TEXI0001".equals(readStr(data, 16, 16))) {
                strSize = 16;
            } else {
                throw new IOException("Tex: not a TEX file (magic mismatch)");
            }
        }

        Tex t = new Tex();
        int p = 2 * strSize;
        need(data, p, 28);
        t.texFormat = i32(data, p);
        t.fmtB = i32(data, p + 4);
        t.flags = t.fmtB;
        t.imageWidth = i32(data, p + 8);
        t.imageHeight = i32(data, p + 12);
        t.texWidth = i32(data, p + 16);
        t.texHeight = i32(data, p + 20);
        p += 28;
        if (t.texWidth <= 0 || t.texHeight <= 0 || t.texWidth > MAX_DIM || t.texHeight > MAX_DIM) {
            throw new IOException("Tex: bad texture size " + t.texWidth + "x" + t.texHeight);
        }
        if (t.imageWidth <= 0 || t.imageWidth > MAX_DIM) t.imageWidth = t.texWidth;
        if (t.imageHeight <= 0 || t.imageHeight > MAX_DIM) t.imageHeight = t.texHeight;

        need(data, p, strSize);
        String cont = readStr(data, p, strSize);
        p += strSize;
        if (cont.length() < 8 || !cont.startsWith("TEXB000")) {
            throw new IOException("Tex: unsupported container '" + cont + "'");
        }
        int version;
        try {
            version = Integer.parseInt(cont.substring(4, 8));
        } catch (NumberFormatException e) {
            throw new IOException("Tex: bad container version '" + cont + "'", e);
        }
        if (version < 1 || version > 4) throw new IOException("Tex: unsupported container version " + version);

        need(data, p, 4);
        t.imageCount = i32(data, p);
        p += 4;
        if (t.imageCount <= 0 || t.imageCount > 1024) throw new IOException("Tex: bad page count " + t.imageCount);
        t.pageWidth = new int[t.imageCount];
        t.pageHeight = new int[t.imageCount];
        t.pageMipCount = new int[t.imageCount];
        t.pageDataOffset = new int[t.imageCount];
        t.pageStoredBytes = new int[t.imageCount];
        t.pageUncompressedBytes = new int[t.imageCount];
        t.pageCompressionFlag = new int[t.imageCount];
        if (keepSource) {
            t.pagePayload = new byte[t.imageCount][];
            t.decodedPages = new int[t.imageCount][];
            t.decodedPageW = new int[t.imageCount];
            t.decodedPageH = new int[t.imageCount];
            t.src = data;
        }

        t.imageFormat = -1;
        boolean isVideoMp4 = false;
        if (version >= 3) {
            need(data, p, 4);
            t.imageFormat = i32(data, p);
            p += 4;
            if (version == 4) {
                need(data, p, 4);
                isVideoMp4 = i32(data, p) != 0;
                p += 4;
                if (t.imageFormat != 35 && !isVideoMp4) version = 3;
            }
        }
        t.containerVersion = version;
        t.isVideo = (t.fmtB & 32) != 0 || t.imageFormat == 35 || isVideoMp4;
        t.isAnimated = (t.fmtB & 4) != 0 || t.isVideo;

        for (int page = 0; page < t.imageCount; page++) {
            need(data, p, 4);
            int mipmaps = i32(data, p);
            p += 4;
            if (mipmaps <= 0 || mipmaps > 64) throw new IOException("Tex: bad mipmap count " + mipmaps);
            t.pageMipCount[page] = mipmaps;
            if (page == 0) t.mipCount = mipmaps;
            for (int mip = 0; mip < mipmaps; mip++) {
                if (version == 4) {
                    need(data, p, 8);
                    p += 8;
                    p = skipCString(data, p);
                    need(data, p, 4);
                    p += 4;
                }
                need(data, p, 8);
                int mw = i32(data, p);
                int mh = i32(data, p + 4);
                p += 8;
                if (mw <= 0 || mh <= 0 || mw > MAX_DIM || mh > MAX_DIM) {
                    throw new IOException("Tex: bad mipmap size " + mw + "x" + mh);
                }
                int compression = 0;
                int uncompressed = 0;
                if (version >= 2) {
                    need(data, p, 8);
                    compression = i32(data, p);
                    uncompressed = i32(data, p + 4);
                    p += 8;
                    if (compression != 0 && compression != 1) {
                        throw new IOException("Tex: bad mipmap compression flag " + compression);
                    }
                    if (uncompressed < 0) uncompressed = 0;
                }
                need(data, p, 4);
                int compressed = i32(data, p);
                p += 4;
                need(data, p, compressed);
                if (mip == 0) {
                    t.pageWidth[page] = mw;
                    t.pageHeight[page] = mh;
                    t.pageDataOffset[page] = p;
                    t.pageStoredBytes[page] = compressed;
                    t.pageUncompressedBytes[page] = compression == 1 ? uncompressed : compressed;
                    t.pageCompressionFlag[page] = compression;
                    if (page == 0) {
                        t.mipWidth = mw;
                        t.mipHeight = mh;
                        t.width = mw;
                        t.height = mh;
                        t.payloadCompression = compression;
                    }
                    if (keepSource) {
                        int materialise = compression == 1 ? uncompressed : compressed;
                        if (materialise >= 0 && materialise <= EAGER_PAYLOAD_LIMIT) {
                            t.pagePayload[page] = loadPayload(data, p, compressed, compression, uncompressed);
                            if (page == 0) t.payload = t.pagePayload[0];
                        }
                    }
                }
                p += compressed;
            }
        }
        if (t.width <= 0 || t.height <= 0) throw new IOException("Tex: empty texture");

        if (p + strSize <= data.length) {
            String tag = readStr(data, p, strSize);
            if (tag.startsWith("TEXS000")) {
                readAnimation(data, p, strSize, t);
            } else if (t.isAnimated) {
                int found = indexOf(data, "TEXS000", p);
                if (found >= 0) readAnimation(data, found, strSize, t);
            }
        }
        return t;
    }

    private static byte[] loadPayload(byte[] data, int off, int stored, int compression, int uncompressed) throws IOException {
        if (compression == 1) {
            if (uncompressed <= 0) throw new IOException("Tex: bad LZ4 uncompressed size " + uncompressed);
            if (uncompressed > MAX_DECOMPRESSED) throw new IOException("Tex: texture too large to decompress (" + uncompressed + " bytes)");
            return Lz4.decompress(data, off, stored, uncompressed);
        }
        byte[] pl = new byte[stored];
        System.arraycopy(data, off, pl, 0, stored);
        return pl;
    }

    private static void readAnimation(byte[] data, int tagPos, int strSize, Tex t) {
        try {
            String tag = readStr(data, tagPos, strSize);
            if (!tag.startsWith("TEXS000") || tag.length() < 8) return;
            int ver = tag.charAt(7) - '0';
            if (ver < 1 || ver > 3) return;
            int p = tagPos + strSize;
            need(data, p, 4);
            int frames = i32(data, p);
            p += 4;
            if (frames <= 0 || frames > 100000) return;
            t.frameCount = frames;
            if (ver == 3) {
                need(data, p, 8);
                t.frameWidth = i32(data, p);
                t.frameHeight = i32(data, p + 4);
                p += 8;
            }
            need(data, p, 8);
            float ft = Float.intBitsToFloat(i32(data, p + 4));
            if (ft >= 0.005f && ft <= 5.0f) t.frameDur = ft;
        } catch (IOException ignored) {
            // animation metadata is optional
        }
    }

    private static int skipCString(byte[] data, int p) throws IOException {
        int end = p;
        while (end < data.length && data[end] != 0) end++;
        if (end >= data.length) throw new IOException("Tex: unterminated string at " + p);
        return end + 1;
    }

    private static int indexOf(byte[] data, String needle, int from) {
        byte[] n = needle.getBytes(java.nio.charset.Charset.forName("US-ASCII"));
        outer:
        for (int i = Math.max(0, from); i + n.length <= data.length; i++) {
            for (int j = 0; j < n.length; j++) if (data[i + j] != n[j]) continue outer;
            return i;
        }
        return -1;
    }

    private static String readStr(byte[] data, int pos, int size) throws IOException {
        need(data, pos, size);
        int n = 0;
        while (n < size && data[pos + n] != 0) n++;
        return new String(data, pos, n, java.nio.charset.Charset.forName("US-ASCII"));
    }

    private static void need(byte[] data, int pos, int len) throws IOException {
        if (pos < 0 || len < 0 || (long) pos + len > data.length) {
            throw new IOException("Tex: truncated at " + pos + " (+" + len + ", size " + data.length + ")");
        }
    }

    private static int i32(byte[] d, int p) {
        return (d[p] & 0xFF) | ((d[p + 1] & 0xFF) << 8) | ((d[p + 2] & 0xFF) << 16) | ((d[p + 3] & 0xFF) << 24);
    }

    // ------------------------------------------------------- metadata getters

    public int pageCount() { return imageCount; }

    public int mipCount(int page) throws IOException {
        checkPage(page);
        return pageMipCount == null ? 0 : pageMipCount[page];
    }

    /** Mipmap blocks (levels) stored in a page; 1 for typical textures/pages. */
    public int pageBlockCount(int page) throws IOException {
        return mipCount(page);
    }

    public int pageCompression(int page) throws IOException {
        checkPage(page);
        return pageCompressionFlag == null ? 0 : pageCompressionFlag[page];
    }

    /** Stored (possibly LZ4-compressed) byte count of the page's first mipmap. */
    public int pageStoredBytes(int page) throws IOException {
        checkPage(page);
        return pageStoredBytes == null ? 0 : pageStoredBytes[page];
    }

    /** Uncompressed byte count of the page's first mipmap. */
    public int pageUncompressedBytes(int page) throws IOException {
        checkPage(page);
        return pageUncompressedBytes == null ? 0 : pageUncompressedBytes[page];
    }

    /** True when the page payload is still packed/lazy in memory (not decoded yet). */
    public boolean isPageLazy(int page) throws IOException {
        checkPage(page);
        return pagePayload == null || pagePayload[page] == null;
    }

    public int pageWidth(int page) throws IOException { checkPage(page); return pageWidth[page]; }
    public int pageHeight(int page) throws IOException { checkPage(page); return pageHeight[page]; }

    /** First-mipmap payload of a page; large lazy pages are decompressed here (may be a big allocation). */
    public byte[] pagePayload(int page) throws IOException {
        checkPage(page);
        if (pagePayload == null) throw new IOException("Tex: no payload storage (use Tex.decode)");
        if (pagePayload[page] == null) {
            if (src == null) throw new IOException("Tex: source bytes released");
            pagePayload[page] = loadPayload(src, pageDataOffset[page], pageStoredBytes[page],
                    pageCompressionFlag[page], pageUncompressedBytes[page]);
        }
        if (page == 0) payload = pagePayload[0];
        return pagePayload[page];
    }

    public int frameCount() { return frameCount; }
    public int frameW() { return frameWidth; }
    public int frameH() { return frameHeight; }
    public double frameDur() { return frameDur; }

    private void checkPage(int page) throws IOException {
        if (page < 0 || page >= imageCount) throw new IOException("Tex: page " + page + " out of 0.." + (imageCount - 1));
    }

    /** Frees source bytes, raw payloads and decoded pixel caches; metadata stays readable. */
    public void release() {
        payload = null;
        pagePayload = null;
        decodedPages = null;
        src = null;
        decodedWidth = 0;
        decodedHeight = 0;
    }

    public double texelBytes() { return texelBytes(0); }

    public double texelBytes(int page) {
        if (page < 0 || page >= imageCount) return 0;
        int w = pageWidth[page], h = pageHeight[page];
        if (w <= 0 || h <= 0) return 0;
        long bytes = pageCompressionFlag != null && pageCompressionFlag[page] == 1
                ? pageUncompressedBytes[page] : pageStoredBytes[page];
        if (bytes <= 0 && pagePayload != null && pagePayload[page] != null) bytes = pagePayload[page].length;
        return (double) bytes / ((long) w * h);
    }

    public String storageKind() { return storageKind(0); }

    public String storageKind(int page) {
        if (page < 0 || page >= imageCount) return "unknown";
        if (isVideo) return "mp4-video";
        byte[] pl = (pagePayload == null) ? null : pagePayload[page];
        if (pl != null) return classify(pl, pageWidth[page], pageHeight[page]);
        if (src != null) {
            int off = pageDataOffset[page];
            if (Png.isPng(src, off)) return "embedded-png";
            if (findJpeg(src, off, pageStoredBytes[page]) >= 0) return "embedded-jpeg";
            return classifyMeta(page);
        }
        return "not-decoded";
    }

    private String classify(byte[] pl, int w, int h) {
        if (findPng(pl) >= 0) return "embedded-png";
        if (findJpeg(pl) >= 0) return "embedded-jpeg";
        if (isVideo) return "mp4-video";
        double bpp = (w > 0 && h > 0) ? (double) pl.length / ((long) w * h) : 0;
        if (bpp >= 3.5) return "raw-rgba";
        if (texFormat == 1) return "raw-rgb888";
        if (texFormat == 2) return "raw-rgb565";
        if (texFormat == 4) return "dxt5";
        if (texFormat == 6) return "dxt3";
        if (texFormat == 5) return "etc2";
        if (texFormat == 7) return "dxt1";
        if (texFormat == 8) return "raw-rg88";
        if (texFormat == 9) return "raw-r8";
        if (bpp >= 1.5) return "raw-rg88";
        if (bpp >= 0.75) return "raw-r8";
        if (bpp >= 0.375) return "dxt1";
        return "unknown";
    }

    /** Classification from metadata only (payload still packed). */
    private String classifyMeta(int page) {
        int w = pageWidth[page], h = pageHeight[page];
        if (w <= 0 || h <= 0) return "unknown";
        long bytes = pageCompressionFlag[page] == 1 ? pageUncompressedBytes[page] : pageStoredBytes[page];
        double bpp = (double) bytes / ((long) w * h);
        if (bpp >= 3.5) return "raw-rgba";
        if (texFormat == 1) return "raw-rgb888";
        if (texFormat == 2) return "raw-rgb565";
        if (texFormat == 4) return "dxt5";
        if (texFormat == 6) return "dxt3";
        if (texFormat == 5) return "etc2";
        if (texFormat == 7) return "dxt1";
        if (texFormat == 8) return "raw-rg88";
        if (texFormat == 9) return "raw-r8";
        if (bpp >= 1.5) return "raw-rg88";
        if (bpp >= 0.75) return "raw-r8";
        if (bpp >= 0.375) return "dxt1";
        return "unknown";
    }

    // ---------------------------------------------------------------- pixels

    public int[] argb() throws IOException { return argb(0); }

    /** Decodes the given page's first mipmap into non-premultiplied row-major ARGB (full page!). */
    public int[] argb(int page) throws IOException {
        checkPage(page);
        if (decodedPages != null && decodedPages[page] != null) {
            decodedWidth = decodedPageW[page];
            decodedHeight = decodedPageH[page];
            return decodedPages[page];
        }
        if (isVideo) throw new IOException("Tex: video texture (mp4) has no ARGB pixels; use the payload");
        byte[] pl = pagePayload(page);
        int w = pageWidth[page], h = pageHeight[page];
        int[] out;
        int pngOff = findPng(pl);
        if (pngOff >= 0) {
            out = decodePngEmbedded(pl, pngOff);
        } else {
            int jpegOff = findJpeg(pl);
            if (jpegOff >= 0) {
                out = decodeViaPlatform(pl, jpegOff);
                if (out == null) throw new IOException("Tex: embedded JPEG texture needs ImageIO (JVM) or BitmapFactory (Android)");
            } else {
                out = decodeRaw(pl, w, h);
            }
        }
        if (decodedPages == null) {
            decodedPages = new int[imageCount][];
            decodedPageW = new int[imageCount];
            decodedPageH = new int[imageCount];
        }
        decodedPages[page] = out;
        decodedPageW[page] = decodedWidth;
        decodedPageH[page] = decodedHeight;
        return out;
    }

    public int pixelWidth() { return decodedWidth; }
    public int pixelHeight() { return decodedHeight; }

    public int[] crop(int x, int y, int w, int h) throws IOException { return crop(0, x, y, w, h); }

    /**
     * Copies a rectangular region (top-left origin) out of a page's first
     * mipmap without materialising the full page: raw LZ4 pages stream through
     * a 64 KiB sliding window writing only the requested rows; PNG pages
     * inflate row by row; DXT/ETC2 decode only overlapping 4x4 blocks.
     */
    public int[] crop(int page, int x, int y, int w, int h) throws IOException {
        checkPage(page);
        if (isVideo) throw new IOException("Tex.crop(): video texture has no pixels");
        int w0 = pageWidth[page], h0 = pageHeight[page];
        if (w0 <= 0 || h0 <= 0) throw new IOException("Tex: bad page size");
        if (x < 0 || y < 0 || w <= 0 || h <= 0 || x + w > w0 || y + h > h0) {
            throw new IOException("Tex.crop: region " + x + "," + y + " " + w + "x" + h + " outside " + w0 + "x" + h0);
        }
        byte[] pl = (pagePayload == null) ? null : pagePayload[page];
        if (pl != null) return cropFromPayload(pl, page, x, y, w, h);
        if (src == null) throw new IOException("Tex.crop(): source released; call Tex.decode() first");
        int off = pageDataOffset[page];
        int stored = pageStoredBytes[page];
        if (Png.isPng(src, off)) {
            int[] dims = Png.dimensions(src, off);
            if (x + w > dims[0] || y + h > dims[1]) throw new IOException("Tex.crop: PNG region out of bounds");
            return Png.decodeCrop(src, off, stored, x, y, w, h);
        }
        if (findJpeg(src, off, stored) >= 0) {
            pl = pagePayload(page); // JPEG decoding needs the whole file; textures are small
            return cropFromPayload(pl, page, x, y, w, h);
        }
        String kind = classifyMeta(page);
        if (pageCompressionFlag[page] == 1) {
            if (isRawKind(kind)) return cropStreamingRaw(page, off, stored, kind, x, y, w, h);
            pl = pagePayload(page); // DXT/ETC2 are <= 1 byte/texel; materialise then block-decode
            return cropFromPayload(pl, page, x, y, w, h);
        }
        // Uncompressed raw payload stored directly in the source bytes.
        return cropFromSource(page, off, kind, x, y, w, h);
    }

    private int[] cropFromPayload(byte[] pl, int page, int x, int y, int w, int h) throws IOException {
        int w0 = pageWidth[page], h0 = pageHeight[page];
        int pngOff = findPng(pl);
        if (pngOff >= 0) {
            int[] dims = Png.dimensions(pl, pngOff);
            if (x + w > dims[0] || y + h > dims[1]) throw new IOException("Tex.crop: PNG region out of bounds");
            return Png.decodeCrop(pl, pngOff, pl.length - pngOff, x, y, w, h);
        }
        int jpegOff = findJpeg(pl);
        if (jpegOff >= 0) {
            int[] full = argb(page);
            return copyRegion(full, decodedPageW[page], decodedPageH[page], x, y, w, h);
        }
        String kind = classify(pl, w0, h0);
        if ("raw-rgba".equals(kind)) return cropRgba(pl, 0, w0, x, y, w, h);
        if ("raw-rgb888".equals(kind)) return cropRgb888(pl, 0, w0, x, y, w, h);
        if ("raw-rgb565".equals(kind)) return cropRgb565(pl, 0, w0, x, y, w, h);
        if ("raw-rg88".equals(kind)) return cropRg88(pl, 0, w0, x, y, w, h);
        if ("raw-r8".equals(kind)) return cropR8(pl, 0, w0, x, y, w, h);
        if ("dxt5".equals(kind)) return Dxt.decodeRegion(w0, h0, pl, Dxt.DXT5, x, y, w, h);
        if ("dxt3".equals(kind)) return Dxt.decodeRegion(w0, h0, pl, Dxt.DXT3, x, y, w, h);
        if ("dxt1".equals(kind)) return Dxt.decodeRegion(w0, h0, pl, Dxt.DXT1, x, y, w, h);
        if ("etc2".equals(kind)) return Etc2.decodeRegion(w0, h0, pl, x, y, w, h);
        throw new IOException("Tex: unsupported storage '" + kind + "' for crop (texFormat=" + texFormat + ")");
    }

    private int[] cropFromSource(int page, int off, String kind, int x, int y, int w, int h) throws IOException {
        int w0 = pageWidth[page];
        if ("raw-rgba".equals(kind)) return cropRgba(src, off, w0, x, y, w, h);
        if ("raw-rgb888".equals(kind)) return cropRgb888(src, off, w0, x, y, w, h);
        if ("raw-rgb565".equals(kind)) return cropRgb565(src, off, w0, x, y, w, h);
        if ("raw-rg88".equals(kind)) return cropRg88(src, off, w0, x, y, w, h);
        if ("raw-r8".equals(kind)) return cropR8(src, off, w0, x, y, w, h);
        byte[] pl = pagePayload(page);
        return cropFromPayload(pl, page, x, y, w, h);
    }

    private static boolean isRawKind(String kind) {
        return "raw-rgba".equals(kind) || "raw-rgb888".equals(kind) || "raw-rgb565".equals(kind)
                || "raw-rg88".equals(kind) || "raw-r8".equals(kind);
    }

    private static int bppOfKind(String kind) {
        if ("raw-rgba".equals(kind)) return 4;
        if ("raw-rgb888".equals(kind)) return 3;
        if ("raw-rgb565".equals(kind) || "raw-rg88".equals(kind)) return 2;
        return 1;
    }

    private static int modeOfKind(String kind) {
        if ("raw-rgba".equals(kind)) return 0;
        if ("raw-rgb888".equals(kind)) return 1;
        if ("raw-rgb565".equals(kind)) return 4;
        if ("raw-rg88".equals(kind)) return 2;
        return 3;
    }

    /** LZ4 streams the page and writes only the requested row/column rectangle. */
    private int[] cropStreamingRaw(int page, int dataOff, int stored, String kind, int x, int y, int w, int h) throws IOException {
        int w0 = pageWidth[page], h0 = pageHeight[page];
        int bpp = bppOfKind(kind);
        int mode = modeOfKind(kind);
        int rowBytes = w0 * bpp;
        int[] out = new int[w * h];
        RawRowsSink sink = new RawRowsSink(out, mode, bpp, rowBytes, w0, x, y, w, h);
        long expected = pageUncompressedBytes[page];
        Lz4.decompress(src, dataOff, stored, expected, sink);
        return out;
    }

    private static final class RawRowsSink implements Lz4.Sink {
        private final int[] out;
        private final int mode;
        private final int bpp;
        private final int rowBytes;
        private final int w0;
        private final int x0;
        private final int y0;
        private final int w;
        private final int h;
        private final int colStart;
        private final int colEnd;
        private final byte[] pix;
        private int pixLen;

        RawRowsSink(int[] out, int mode, int bpp, int rowBytes, int w0, int x, int y, int w, int h) {
            this.out = out;
            this.mode = mode;
            this.bpp = bpp;
            this.rowBytes = rowBytes;
            this.w0 = w0;
            this.x0 = x;
            this.y0 = y;
            this.w = w;
            this.h = h;
            this.colStart = x * bpp;
            this.colEnd = (x + w) * bpp;
            this.pix = new byte[bpp];
        }

        @Override public void write(byte[] buf, int off, int len, long outPos) {
            int i = off;
            int end = off + len;
            while (i < end) {
                long absolute = outPos + (i - off);
                long row = absolute / rowBytes;
                int col = (int) (absolute % rowBytes);
                long rowBase = row * rowBytes;
                long rowEnd = rowBase + rowBytes;
                if (row >= y0 + h) return; // past the requested rows
                if (row < y0) {
                    i += (int) Math.min(end - i, rowEnd - absolute);
                    pixLen = 0;
                    continue;
                }
                if (col >= colEnd) {
                    i += (int) Math.min(end - i, rowEnd - absolute);
                    pixLen = 0;
                    continue;
                }
                if (col < colStart) {
                    i += (int) Math.min(end - i, colStart - col);
                    pixLen = 0;
                    continue;
                }
                int avail = (int) Math.min(end - i, colEnd - col);
                int rowOut = (int) (row - y0) * w;
                int pixel = (col - colStart) / bpp;
                int k = 0;
                while (k < avail) {
                    int need = bpp - pixLen;
                    int take = Math.min(need, avail - k);
                    System.arraycopy(buf, i + k, pix, pixLen, take);
                    pixLen += take;
                    k += take;
                    if (pixLen == bpp) {
                        out[rowOut + pixel] = convert(pix, mode);
                        pixel++;
                        pixLen = 0;
                    }
                }
                i += avail;
            }
        }

        private static int convert(byte[] p, int mode) {
            switch (mode) {
                case 0: return ((p[3] & 0xFF) << 24) | ((p[0] & 0xFF) << 16) | ((p[1] & 0xFF) << 8) | (p[2] & 0xFF);
                case 1: return 0xFF000000 | ((p[0] & 0xFF) << 16) | ((p[1] & 0xFF) << 8) | (p[2] & 0xFF);
                case 2: return 0xFF000000 | ((p[0] & 0xFF) << 16) | ((p[1] & 0xFF) << 8);
                case 3: { int v = p[0] & 0xFF; return 0xFF000000 | (v << 16) | (v << 8) | v; }
                default: {
                    int v = (p[0] & 0xFF) | ((p[1] & 0xFF) << 8);
                    int r = (v >>> 11) & 0x1F, g = (v >>> 5) & 0x3F, b = v & 0x1F;
                    return 0xFF000000 | (((r << 3) | (r >>> 2)) << 16) | (((g << 2) | (g >>> 4)) << 8) | ((b << 3) | (b >>> 2));
                }
            }
        }
    }

    private static int[] copyRegion(int[] full, int fw, int fh, int x, int y, int w, int h) throws IOException {
        if (x < 0 || y < 0 || w <= 0 || h <= 0 || x + w > fw || y + h > fh) throw new IOException("Tex.crop: bad region");
        int[] out = new int[w * h];
        for (int row = 0; row < h; row++) System.arraycopy(full, (y + row) * fw + x, out, row * w, w);
        return out;
    }

    private int[] decodePngEmbedded(byte[] pl, int off) throws IOException {
        try {
            int[] dims = Png.dimensions(pl, off);
            int[] px = Png.decode(pl, off, pl.length - off);
            decodedWidth = dims[0];
            decodedHeight = dims[1];
            return px;
        } catch (IOException e) {
            int[] px = decodeViaPlatform(pl, off);
            if (px == null) throw e;
            return px;
        }
    }

    private int[] decodeRaw(byte[] pl, int w, int h) throws IOException {
        String kind = classify(pl, w, h);
        if ("raw-rgba".equals(kind)) { decodedWidth = w; decodedHeight = h; return decodeRgba(pl, 0, w, h); }
        if ("raw-rgb888".equals(kind)) { decodedWidth = w; decodedHeight = h; return decodeRgb888(pl, 0, w, h); }
        if ("raw-rgb565".equals(kind)) { decodedWidth = w; decodedHeight = h; return decodeRgb565(pl, 0, w, h); }
        if ("raw-rg88".equals(kind)) { decodedWidth = w; decodedHeight = h; return decodeRg88(pl, 0, w, h); }
        if ("raw-r8".equals(kind)) { decodedWidth = w; decodedHeight = h; return decodeR8(pl, 0, w, h); }
        if ("dxt5".equals(kind)) { decodedWidth = w; decodedHeight = h; return Dxt.decode(w, h, pl, Dxt.DXT5); }
        if ("dxt3".equals(kind)) { decodedWidth = w; decodedHeight = h; return Dxt.decode(w, h, pl, Dxt.DXT3); }
        if ("dxt1".equals(kind)) { decodedWidth = w; decodedHeight = h; return Dxt.decode(w, h, pl, Dxt.DXT1); }
        if ("etc2".equals(kind)) { decodedWidth = w; decodedHeight = h; return Etc2.decode(w, h, pl); }
        throw new IOException("Tex: unsupported storage (texFormat=" + texFormat + ", fmtB=" + fmtB
                + ", bpp=" + ((double) pl.length / ((long) w * h)) + ", " + w + "x" + h + ", payload=" + pl.length + " bytes)");
    }

    private static int[] decodeRgba(byte[] pl, int base, int w, int h) {
        int n = w * h;
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            int o = base + i * 4;
            out[i] = ((pl[o + 3] & 0xFF) << 24) | ((pl[o] & 0xFF) << 16) | ((pl[o + 1] & 0xFF) << 8) | (pl[o + 2] & 0xFF);
        }
        return out;
    }

    private static int[] decodeRgb888(byte[] pl, int base, int w, int h) {
        int n = w * h;
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            int o = base + i * 3;
            out[i] = 0xFF000000 | ((pl[o] & 0xFF) << 16) | ((pl[o + 1] & 0xFF) << 8) | (pl[o + 2] & 0xFF);
        }
        return out;
    }

    private static int[] decodeRgb565(byte[] pl, int base, int w, int h) {
        int n = w * h;
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            int o = base + i * 2;
            int v = (pl[o] & 0xFF) | ((pl[o + 1] & 0xFF) << 8);
            int r = (v >>> 11) & 0x1F, g = (v >>> 5) & 0x3F, b = v & 0x1F;
            out[i] = 0xFF000000 | (((r << 3) | (r >>> 2)) << 16) | (((g << 2) | (g >>> 4)) << 8) | ((b << 3) | (b >>> 2));
        }
        return out;
    }

    private static int[] decodeRg88(byte[] pl, int base, int w, int h) {
        int n = w * h;
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            int o = base + i * 2;
            int r = pl[o] & 0xFF, g = pl[o + 1] & 0xFF;
            out[i] = 0xFF000000 | (r << 16) | (g << 8);
        }
        return out;
    }

    private static int[] decodeR8(byte[] pl, int base, int w, int h) {
        int n = w * h;
        int[] out = new int[n];
        for (int i = 0; i < n; i++) {
            int v = pl[base + i] & 0xFF;
            out[i] = 0xFF000000 | (v << 16) | (v << 8) | v;
        }
        return out;
    }

    private static int[] cropRgba(byte[] pl, int base, int w0, int x, int y, int w, int h) {
        int[] out = new int[w * h];
        for (int row = 0; row < h; row++) {
            int srcRow = base + ((y + row) * w0 + x) * 4;
            int dstRow = row * w;
            for (int col = 0; col < w; col++) {
                int o = srcRow + col * 4;
                out[dstRow + col] = ((pl[o + 3] & 0xFF) << 24) | ((pl[o] & 0xFF) << 16) | ((pl[o + 1] & 0xFF) << 8) | (pl[o + 2] & 0xFF);
            }
        }
        return out;
    }

    private static int[] cropRgb888(byte[] pl, int base, int w0, int x, int y, int w, int h) {
        int[] out = new int[w * h];
        for (int row = 0; row < h; row++) {
            int srcRow = base + ((y + row) * w0 + x) * 3;
            int dstRow = row * w;
            for (int col = 0; col < w; col++) {
                int o = srcRow + col * 3;
                out[dstRow + col] = 0xFF000000 | ((pl[o] & 0xFF) << 16) | ((pl[o + 1] & 0xFF) << 8) | (pl[o + 2] & 0xFF);
            }
        }
        return out;
    }

    private static int[] cropRgb565(byte[] pl, int base, int w0, int x, int y, int w, int h) {
        int[] out = new int[w * h];
        for (int row = 0; row < h; row++) {
            int srcRow = base + ((y + row) * w0 + x) * 2;
            int dstRow = row * w;
            for (int col = 0; col < w; col++) {
                int o = srcRow + col * 2;
                int v = (pl[o] & 0xFF) | ((pl[o + 1] & 0xFF) << 8);
                int r = (v >>> 11) & 0x1F, g = (v >>> 5) & 0x3F, b = v & 0x1F;
                out[dstRow + col] = 0xFF000000 | (((r << 3) | (r >>> 2)) << 16) | (((g << 2) | (g >>> 4)) << 8) | ((b << 3) | (b >>> 2));
            }
        }
        return out;
    }

    private static int[] cropRg88(byte[] pl, int base, int w0, int x, int y, int w, int h) {
        int[] out = new int[w * h];
        for (int row = 0; row < h; row++) {
            int srcRow = base + ((y + row) * w0 + x) * 2;
            int dstRow = row * w;
            for (int col = 0; col < w; col++) {
                int o = srcRow + col * 2;
                int r = pl[o] & 0xFF, g = pl[o + 1] & 0xFF;
                out[dstRow + col] = 0xFF000000 | (r << 16) | (g << 8);
            }
        }
        return out;
    }

    private static int[] cropR8(byte[] pl, int base, int w0, int x, int y, int w, int h) {
        int[] out = new int[w * h];
        for (int row = 0; row < h; row++) {
            int srcRow = base + (y + row) * w0 + x;
            int dstRow = row * w;
            for (int col = 0; col < w; col++) {
                int v = pl[srcRow + col] & 0xFF;
                out[dstRow + col] = 0xFF000000 | (v << 16) | (v << 8) | v;
            }
        }
        return out;
    }

    private static int findPng(byte[] d) {
        int max = Math.min(d.length - 8, 64);
        for (int i = 0; i <= max; i++) {
            if (Png.isPng(d, i)) return i;
        }
        return -1;
    }

    private static int findJpeg(byte[] d) {
        return findJpeg(d, 0, d.length);
    }

    private static int findJpeg(byte[] d, int start, int len) {
        int end = Math.min(d.length, start + len) - 3;
        int max = Math.min(end, start + 64);
        for (int i = start; i <= max; i++) {
            if ((d[i] & 0xFF) == 0xFF && (d[i + 1] & 0xFF) == 0xD8 && (d[i + 2] & 0xFF) == 0xFF) return i;
        }
        return -1;
    }

    private int[] decodeViaPlatform(byte[] data, int off) {
        try {
            Class<?> imageIO = Class.forName("javax.imageio.ImageIO");
            Class<?> bufferedImage = Class.forName("java.awt.image.BufferedImage");
            Object img = imageIO.getMethod("read", java.io.InputStream.class)
                    .invoke(null, new ByteArrayInputStream(data, off, data.length - off));
            if (img != null) {
                int w = (Integer) bufferedImage.getMethod("getWidth").invoke(img);
                int h = (Integer) bufferedImage.getMethod("getHeight").invoke(img);
                int[] px = new int[w * h];
                Method getRgb = bufferedImage.getMethod("getRGB", int.class, int.class, int.class, int.class, int[].class, int.class, int.class);
                getRgb.invoke(img, 0, 0, w, h, px, 0, w);
                decodedWidth = w;
                decodedHeight = h;
                return px;
            }
        } catch (ClassNotFoundException e) {
            // no AWT; try Android
        } catch (NoClassDefFoundError e) {
            // no AWT; try Android
        } catch (Throwable t) {
            // fall through
        }
        try {
            Class<?> factory = Class.forName("android.graphics.BitmapFactory");
            Object bmp = factory.getMethod("decodeByteArray", byte[].class, int.class, int.class)
                    .invoke(null, data, off, data.length - off);
            if (bmp != null) {
                Class<?> bitmap = Class.forName("android.graphics.Bitmap");
                int w = (Integer) bitmap.getMethod("getWidth").invoke(bmp);
                int h = (Integer) bitmap.getMethod("getHeight").invoke(bmp);
                int[] px = new int[w * h];
                bitmap.getMethod("getPixels", int[].class, int.class, int.class, int.class, int.class, int.class, int.class)
                        .invoke(bmp, px, 0, w, 0, 0, w, h);
                decodedWidth = w;
                decodedHeight = h;
                return px;
            }
        } catch (ClassNotFoundException e) {
            // no Android
        } catch (NoClassDefFoundError e) {
            // no Android
        } catch (Throwable t) {
            // give up
        }
        return null;
    }
}
