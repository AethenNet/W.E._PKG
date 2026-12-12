package com.we.pkg.desk.preview;

import com.we.pkg.core.Pkg;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Read-only Pkg view over an extracted scene directory (desk testing without the binary pkg). */
public class DirPkg extends Pkg {
    private final File root;
    private final List<Entry> entries = new ArrayList<Entry>();
    private final Map<String, Entry> byPath = new HashMap<String, Entry>();
    private final Map<String, File> files = new HashMap<String, File>();

    public DirPkg(File root) throws IOException {
        this.root = root;
        if (!root.isDirectory()) throw new IOException("不是目录: " + root);
        scan(root, "");
    }

    private void scan(File dir, String prefix) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            String rel = prefix + f.getName();
            if (f.isDirectory()) {
                scan(f, rel + "/");
            } else {
                Entry e = new Entry();
                e.path = rel;
                e.offset = 0;
                e.size = f.length();
                entries.add(e);
                byPath.put(rel, e);
                files.put(rel, f);
            }
        }
    }

    @Override
    public String magic() { return "DIR"; }

    @Override
    public int count() { return entries.size(); }

    @Override
    public List<Entry> entries() { return entries; }

    @Override
    public Entry find(String path) { return byPath.get(path); }

    @Override
    public Entry findSuffix(String suffix) {
        for (Entry e : entries) {
            if (e.path.endsWith(suffix)) return e;
        }
        return null;
    }

    @Override
    public byte[] read(Entry e) throws IOException {
        File f = files.get(e.path);
        if (f == null) throw new IOException("no entry " + e.path);
        return Files.readAllBytes(f.toPath());
    }

    @Override
    public byte[] read(String path) throws IOException {
        Entry e = byPath.get(path);
        if (e == null) throw new IOException("no entry " + path);
        return read(e);
    }

    @Override
    public String readText(String path) throws IOException {
        return new String(read(path), StandardCharsets.UTF_8);
    }

    @Override
    public void close() { }

    public File root() { return root; }
}
