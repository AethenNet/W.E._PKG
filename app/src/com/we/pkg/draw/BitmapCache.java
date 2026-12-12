package com.we.pkg.draw;

import android.graphics.Bitmap;
import com.we.pkg.core.Pkg;
import com.we.pkg.core.Tex;

import java.io.IOException;
import java.util.LinkedHashMap;

/**
 * Region-aware .tex -> Bitmap cache.
 * Keeps a small LRU of decoded Tex headers/source (streaming crops do not materialise whole pages),
 * plus an LRU of cropped bitmaps. decodeScale downsamples to the output resolution.
 */
public final class BitmapCache {
    private static final int TEX_CACHE = 6;

    private final Pkg pkg;
    private final LinkedHashMap<String, Entry> map = new LinkedHashMap<>(16, 0.75f, true);
    private final LinkedHashMap<String, Tex> texMap = new LinkedHashMap<String, Tex>(8, 0.75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Tex> eldest) {
            return size() > TEX_CACHE;
        }
    };
    private final long budgetBytes;

    private static final class Entry {
        Bitmap bmp;
        long bytes;
    }

    public BitmapCache(Pkg pkg, long budgetBytes) {
        this.pkg = pkg;
        this.budgetBytes = budgetBytes;
    }

    public Bitmap get(String texPath) throws IOException {
        return get(texPath, 0, 0, 0, 0, 0, 0f, 1f);
    }

    public Bitmap get(String texPath, int page, int sx, int sy, int sw, int sh, float blurPx) throws IOException {
        return get(texPath, page, sx, sy, sw, sh, blurPx, 1f);
    }

    public Bitmap get(String texPath, int page, int sx, int sy, int sw, int sh, float blurPx, float decodeScale) throws IOException {
        if (decodeScale <= 0f) decodeScale = 1f;
        if (decodeScale > 1f) decodeScale = 1f;
        int scaleKey = Math.round(decodeScale * 1000f);
        String key = texPath + "|p" + page + "|" + sx + "," + sy + "," + sw + "," + sh
                + "|b" + (blurPx > 0.5f ? Math.round(blurPx) : 0) + "|s" + scaleKey;
        Entry e = map.get(key);
        if (e != null) return e.bmp;
        try {
            return decodeAndCache(key, texPath, page, sx, sy, sw, sh, blurPx, decodeScale, scaleKey);
        } catch (OutOfMemoryError oom) {
            map.clear();
            texMap.clear();
            System.gc();
            return decodeAndCache(key, texPath, page, sx, sy, sw, sh, blurPx, decodeScale, scaleKey);
        }
    }

    private Bitmap decodeAndCache(String key, String texPath, int page, int sx, int sy, int sw, int sh,
                                  float blurPx, float decodeScale, int scaleKey) throws IOException {
        Tex tex = tex(texPath);
        int w, h;
        int[] argb;
        if (sw > 0 && sh > 0) {
            w = sw;
            h = sh;
            argb = tex.crop(page, sx, sy, sw, sh);
        } else {
            w = tex.width;
            h = tex.height;
            argb = tex.argb();
        }
        Bitmap bmp = Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888);
        argb = null;
        if (scaleKey < 1000) {
            int tw = Math.max(1, Math.round(w * decodeScale));
            int th = Math.max(1, Math.round(h * decodeScale));
            Bitmap scaled = Bitmap.createScaledBitmap(bmp, tw, th, true);
            if (scaled != bmp) bmp.recycle();
            bmp = scaled;
        }
        if (blurPx > 0.5f) bmp = Blur.stack(bmp, Math.max(1f, blurPx * decodeScale));
        Entry e = new Entry();
        e.bmp = bmp;
        e.bytes = (long) bmp.getWidth() * bmp.getHeight() * 4L;
        map.put(key, e);
        trim();
        return bmp;
    }

    private Tex tex(String texPath) throws IOException {
        Tex t = texMap.get(texPath);
        if (t != null) return t;
        byte[] data = readTex(texPath);
        t = Tex.decode(data);
        texMap.put(texPath, t);
        return t;
    }

    private byte[] readTex(String texPath) throws IOException {
        byte[] data = pkg.read(texPath);
        if (data == null && !texPath.endsWith(".tex")) data = pkg.read(texPath + ".tex");
        if (data == null) throw new IOException("缺少贴图: " + texPath);
        return data;
    }

    /** Drops oldest entries over budget. Does not recycle(): a draw may still reference them (GC frees). */
    private void trim() {
        long total = 0;
        for (Entry en : map.values()) total += en.bytes;
        java.util.Iterator<java.util.Map.Entry<String, Entry>> it = map.entrySet().iterator();
        while (total > budgetBytes && it.hasNext()) {
            if (map.size() <= 1) break;
            java.util.Map.Entry<String, Entry> it2 = it.next();
            total -= it2.getValue().bytes;
            it.remove();
        }
    }

    public void clear() {
        map.clear();
        texMap.clear();
    }
}
