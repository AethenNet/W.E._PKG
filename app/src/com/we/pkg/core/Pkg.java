package com.we.pkg.core;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Wallpaper Engine .pkg reader.
 *
 * Layout: i32 length-prefixed magic "PKG[VM]####", i32 entry count, then
 * entries of [i32 length-prefixed UTF-8 path][u32 offset][u32 size], where
 * offsets are relative to the end of the header. Paths are normalized to '/'.
 */
public class Pkg implements Closeable {
    public static class Entry {
        public String path;
        public long offset;
        public long size;
        @Override public String toString() {
            return path + " (" + size + " bytes @ " + offset + ")";
        }
    }

    private static final int MAX_ENTRIES = 100000;
    private static final int MAX_PATH = 4096;
    private static final Charset UTF8 = Charset.forName("UTF-8");

    private RandomAccessFile raf;
    private File sourceFile;
    private String magic = "";
    private int count;
    private long dataStart;
    private final List<Entry> entries = new ArrayList<Entry>();

    /** Opens a WE package. The file is kept open for lazy entry reads. */
    public static Pkg open(File file) throws IOException {
        if (file == null) throw new IOException("Pkg.open: null file");
        Pkg p = new Pkg();
        p.sourceFile = file;
        p.raf = new RandomAccessFile(file, "r");
        boolean ok = false;
        try {
            p.parseHeader();
            ok = true;
            return p;
        } finally {
            if (!ok) {
                try { p.raf.close(); } catch (IOException ignored) { }
                p.raf = null;
            }
        }
    }

    private void parseHeader() throws IOException {
        long fileLen = raf.length();
        int magicLen = readI32();
        if (magicLen <= 0 || magicLen > 64) throw new IOException("Pkg: invalid magic length " + magicLen);
        byte[] mb = new byte[magicLen];
        raf.readFully(mb);
        magic = new String(mb, UTF8).trim();
        if (!magic.matches("PKG[VM][0-9]{4}")) {
            throw new IOException("Not a Wallpaper Engine package (magic='" + magic + "')");
        }
        count = readI32();
        if (count <= 0 || count > MAX_ENTRIES) throw new IOException("Pkg: invalid entry count " + count);
        for (int i = 0; i < count; i++) {
            int pathLen = readI32();
            if (pathLen <= 0 || pathLen > MAX_PATH) throw new IOException("Pkg: invalid path length " + pathLen);
            byte[] pb = new byte[pathLen];
            raf.readFully(pb);
            Entry e = new Entry();
            e.path = new String(pb, UTF8).replace('\\', '/');
            e.offset = readU32();
            e.size = readU32();
            if (e.offset < 0 || e.size < 0) throw new IOException("Pkg: negative entry range for " + e.path);
            entries.add(e);
        }
        dataStart = raf.getFilePointer();
        if (dataStart > fileLen) throw new IOException("Pkg: header extends past end of file");
    }

    private int readI32() throws IOException {
        int a = raf.read(); int b = raf.read(); int c = raf.read(); int d = raf.read();
        if (a < 0 || b < 0 || c < 0 || d < 0) throw new IOException("Pkg: truncated header");
        return a | (b << 8) | (c << 16) | (d << 24);
    }

    private long readU32() throws IOException {
        long v = readI32() & 0xFFFFFFFFL;
        return v;
    }

    /** The source .pkg file this reader was opened from. */
    public File file() { return sourceFile; }

    public String magic() { return magic; }
    public int count() { return count; }
    public long dataStart() { return dataStart; }
    public List<Entry> entries() { return Collections.unmodifiableList(entries); }

    public Entry find(String path) {
        if (path == null) return null;
        String norm = path.replace('\\', '/');
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).path.equals(norm)) return entries.get(i);
        }
        // also accept a leading './'
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).path.equals(trimDot(norm))) return entries.get(i);
        }
        return null;
    }

    public Entry findSuffix(String suffix) {
        if (suffix == null) return null;
        for (int i = 0; i < entries.size(); i++) {
            String p = entries.get(i).path;
            if (p.endsWith(suffix)) return entries.get(i);
        }
        return null;
    }

    private static String trimDot(String s) {
        while (s.startsWith("./")) s = s.substring(2);
        return s;
    }

    public byte[] read(Entry e) throws IOException {
        if (e == null) throw new IOException("Pkg.read: null entry");
        if (raf == null) throw new IOException("Pkg.read: package is closed");
        if (e.size > Integer.MAX_VALUE) throw new IOException("Pkg: entry too large (>2GB): " + e.path);
        byte[] out = new byte[(int) e.size];
        synchronized (this) {
            raf.seek(dataStart + e.offset);
            raf.readFully(out);
        }
        return out;
    }

    public byte[] read(String path) throws IOException {
        Entry e = find(path);
        if (e == null) e = findSuffix(path);
        if (e == null) throw new IOException("Pkg: entry not found: " + path);
        return read(e);
    }

    /** Reads an entry as UTF-8 text, or returns null when it does not exist. */
    public String readText(String path) throws IOException {
        Entry e = find(path);
        if (e == null) e = findSuffix(path);
        if (e == null) return null;
        return new String(read(e), UTF8);
    }

    @Override public void close() throws IOException {
        RandomAccessFile r = raf;
        raf = null;
        if (r != null) r.close();
    }
}