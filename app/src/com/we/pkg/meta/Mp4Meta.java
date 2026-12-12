package com.we.pkg.meta;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * Post-processes a MediaMuxer-written MP4 to control its metadata:
 *  - optionally remove Android's own moov/meta (key com.android.version -> "Writing operating system")
 *  - optionally write a custom com.android.version value (same key, so MediaInfo keeps showing it as OS)
 *  - optionally add iTunes-style udta/meta title / author(performer) / comment
 * Pure Java (no Android APIs), so it also runs in the JVM desktop harness.
 */
public final class Mp4Meta {
    private static final Charset UTF8 = Charset.forName("UTF-8");

    public static final class Options {
        public boolean clearAndroid = true;
        public String osVersion;          // null/empty -> do not write; otherwise com.android.version value
        public String title;
        public String author;
        public String comment;
    }

    private static final class Box {
        byte[] type;
        int off, size, header;

        long end() { return (long) off + size; }
    }

    public static boolean rewrite(File f, Options o) {
        try {
            byte[] data = readAll(f);
            byte[] out = rewrite(data, o);
            if (out == null) return false;
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
            fos.write(out);
            fos.close();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static byte[] rewrite(byte[] data, Options o) throws IOException {
        List<Box> top = parseBoxes(data, 0, data.length);
        Box moov = null;
        for (Box b : top) if (eq(b.type, "moov")) { moov = b; break; }
        if (moov == null) return null;
        List<Box> kids = parseBoxes(data, moov.off + moov.header, (int) moov.end());
        List<byte[]> keep = new ArrayList<byte[]>();
        for (Box k : kids) {
            if (eq(k.type, "udta") || eq(k.type, "meta")) continue; // replaced below
            keep.add(slice(data, k.off, k.size));
        }
        if (o.title != null || o.author != null || o.comment != null) {
            keep.add(buildUdta(o));
        }
        if (!o.clearAndroid && o.osVersion != null && !o.osVersion.isEmpty()) {
            keep.add(buildAndroidMeta(o.osVersion));
        }
        byte[] body = concatList(keep);
        byte[] moovNew = box("moov", body);
        byte[] before = slice(data, 0, moov.off);
        byte[] after = slice(data, (int) moov.end(), data.length - (int) moov.end());
        byte[] result = concat(before, moovNew, after);
        int delta = moovNew.length - moov.size;
        if (delta != 0) patchChunkOffsets(result, moov.off, delta);
        return result;
    }

    // ---------- box parsing ----------

    private static List<Box> parseBoxes(byte[] d, int start, int end) {
        List<Box> out = new ArrayList<Box>();
        int p = start;
        while (p + 8 <= end) {
            long size = u32(d, p);
            Box b = new Box();
            b.type = new byte[]{d[p + 4], d[p + 5], d[p + 6], d[p + 7]};
            b.off = p;
            b.header = 8;
            if (size == 1) {
                if (p + 16 > end) break;
                size = u64(d, p + 8);
                b.header = 16;
            } else if (size == 0) {
                size = end - p;
            }
            if (size < b.header || p + size > end) break;
            b.size = (int) size;
            out.add(b);
            p += (int) size;
        }
        return out;
    }

    private static boolean eq(byte[] t, String s) {
        if (t.length != s.length()) return false;
        for (int i = 0; i < t.length; i++) if (t[i] != (byte) s.charAt(i)) return false;
        return true;
    }

    private static long u32(byte[] d, int p) {
        return ((long) (d[p] & 255) << 24) | ((d[p + 1] & 255) << 16) | ((d[p + 2] & 255) << 8) | (d[p + 3] & 255);
    }

    private static long u64(byte[] d, int p) {
        long v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | (d[p + i] & 255);
        return v;
    }

    private static byte[] slice(byte[] d, int off, int len) {
        byte[] b = new byte[len];
        System.arraycopy(d, off, b, 0, len);
        return b;
    }

    private static byte[] concatList(List<byte[]> parts) {
        byte[] out = new byte[0];
        for (byte[] p : parts) out = concat(out, p);
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        int n = 0;
        for (byte[] p : parts) n += p.length;
        byte[] out = new byte[n];
        int o = 0;
        for (byte[] p : parts) { System.arraycopy(p, 0, out, o, p.length); o += p.length; }
        return out;
    }

    private static byte[] box(String type, byte[] payload) {
        byte[] out = new byte[8 + payload.length];
        put32(out, 0, 8 + payload.length);
        for (int i = 0; i < 4; i++) out[4 + i] = (byte) type.charAt(i);
        System.arraycopy(payload, 0, out, 8, payload.length);
        return out;
    }

    private static byte[] boxWithType(byte[] fourcc, byte[] payload) {
        byte[] out = new byte[8 + payload.length];
        put32(out, 0, 8 + payload.length);
        System.arraycopy(fourcc, 0, out, 4, 4);
        System.arraycopy(payload, 0, out, 8, payload.length);
        return out;
    }

    private static void put32(byte[] b, int p, int v) {
        b[p] = (byte) (v >>> 24);
        b[p + 1] = (byte) (v >>> 16);
        b[p + 2] = (byte) (v >>> 8);
        b[p + 3] = (byte) v;
    }

    // ---------- metadata builders ----------

    private static byte[] dataBox(String text) {
        byte[] s = text.getBytes(UTF8);
        byte[] payload = new byte[8 + s.length];
        put32(payload, 0, 1);      // UTF-8
        put32(payload, 4, 0);      // locale
        System.arraycopy(s, 0, payload, 8, s.length);
        return box("data", payload);
    }

    private static byte[] hdlr(String handler, String name) {
        byte[] nm = name.getBytes(UTF8);
        byte[] payload = new byte[4 + 4 + 4 + 12 + nm.length + 1];
        for (int i = 0; i < 4; i++) payload[8 + i] = (byte) handler.charAt(i);
        System.arraycopy(nm, 0, payload, 24, nm.length);
        return box("hdlr", payload);
    }

    /** iTunes-style: moov/udta/meta(hdlr=mdir)/ilst with (c)nam,(c)ART,(c)cmt. */
    private static byte[] buildUdta(Options o) {
        List<byte[]> items = new ArrayList<byte[]>();
        if (o.title != null && !o.title.isEmpty()) items.add(item("©nam", o.title));
        if (o.author != null && !o.author.isEmpty()) items.add(item("©ART", o.author));
        if (o.comment != null && !o.comment.isEmpty()) items.add(item("©cmt", o.comment));
        byte[] ilst = box("ilst", concatList(items));
        byte[] meta = box("meta", concat(new byte[]{0, 0, 0, 0}, hdlr("mdir", "appl"), ilst));
        return box("udta", meta);
    }

    private static byte[] item(String fourcc, String text) {
        byte[] t = new byte[4];
        for (int i = 0; i < 4; i++) t[i] = (byte) fourcc.charAt(i);
        return boxWithType(t, dataBox(text));
    }

    /** Android-style: moov/meta(hdlr=mdta)/keys/ilst with com.android.version. */
    private static byte[] buildAndroidMeta(String version) {
        byte[] key = "com.android.version".getBytes(UTF8);
        byte[] keysPayload = new byte[4 + 4 + 8 + key.length];
        put32(keysPayload, 4, 1);
        put32(keysPayload, 8, 8 + key.length);
        for (int i = 0; i < 4; i++) keysPayload[12 + i] = (byte) "mdta".charAt(i);
        System.arraycopy(key, 0, keysPayload, 16, key.length);
        byte[] keys = box("keys", keysPayload);
        byte[] idx = new byte[4];
        put32(idx, 0, 1);
        byte[] ent = boxWithType(idx, dataBox(version));
        byte[] ilst = box("ilst", ent);
        byte[] meta = box("meta", concat(new byte[]{0, 0, 0, 0}, hdlr("mdta", ""), keys, ilst));
        return meta;
    }

    // ---------- chunk offset fix (only needed when moov is not the last box) ----------

    private static void patchChunkOffsets(byte[] d, int moovOff, int delta) {
        // crude: walk all stco/co64 boxes inside the new moov, add delta to offsets >= insertion point
        int moovSize = (int) u32(d, moovOff);
        int end = moovOff + moovSize;
        for (int p = moovOff + 8; p + 8 <= end; p++) {
            if (d[p + 4] == 's' && d[p + 5] == 't' && d[p + 6] == 'c' && d[p + 7] == 'o') {
                int cnt = (int) u32(d, p + 12);
                int base = p + 16;
                for (int i = 0; i < cnt && base + i * 4 + 4 <= end; i++) {
                    long v = u32(d, base + i * 4);
                    if (v >= moovOff) put32(d, base + i * 4, (int) (v + delta));
                }
            } else if (d[p + 4] == 'c' && d[p + 5] == 'o' && d[p + 6] == '6' && d[p + 7] == '4') {
                int cnt = (int) u32(d, p + 12);
                int base = p + 16;
                for (int i = 0; i < cnt && base + i * 8 + 8 <= end; i++) {
                    long v = u64(d, base + i * 8);
                    if (v >= moovOff) {
                        long nv = v + delta;
                        for (int k = 0; k < 8; k++) d[base + i * 8 + k] = (byte) (nv >>> (8 * (7 - k)));
                    }
                }
            }
        }
    }

    private static byte[] readAll(File f) throws IOException {
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            long len = raf.length();
            if (len > Integer.MAX_VALUE) throw new IOException("file too large");
            byte[] b = new byte[(int) len];
            raf.readFully(b);
            return b;
        } finally {
            raf.close();
        }
    }

    private Mp4Meta() { }
}