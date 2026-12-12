package com.we.pkg.desk.preview;

import com.we.pkg.core.Pkg;
import com.we.pkg.core.Tex;
import com.we.pkg.scene.TexSource;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Texture + frame access for the desk preview. Works for a real .pkg and for an extracted
 * directory (both are Pkg views). Pixels and multi-page layouts go through the core Tex page API
 * (Tex.pageCount()/pageWidth()/crop(page,...)), i.e. the same decoder the Android backend uses;
 * TestTex is only a fallback for formats the core decoder rejects.
 */
final class Assets {
    private final Pkg pkg;
    private final Map<String, byte[]> bytes = new HashMap<String, byte[]>();
    private final Map<String, Tex> texs = new HashMap<String, Tex>();
    private final Map<String, BufferedImage> frames = new HashMap<String, BufferedImage>();
    private final Map<String, TestTex.Pages> fallbackPages = new HashMap<String, TestTex.Pages>();
    private final Set<String> warned = new HashSet<String>();

    Assets(Pkg pkg) { this.pkg = pkg; }

    private byte[] bytes(String texPath) throws IOException {
        byte[] b = bytes.get(texPath);
        if (b == null) {
            b = pkg.read(texPath);
            bytes.put(texPath, b);
        }
        return b;
    }

    private Tex tex(String texPath) throws IOException {
        Tex t = texs.get(texPath);
        if (t == null) {
            t = Tex.decode(bytes(texPath));
            texs.put(texPath, t);
        }
        return t;
    }

    TexSource texSource() {
        return new TexSource() {
            @Override
            public Tex peek(String texPath) throws IOException {
                return Tex.peek(bytes(texPath));
            }

            @Override
            public int[] pixels(String texPath) throws IOException {
                return tex(texPath).argb(0);
            }

            @Override
            public int[] pageSizes(String texPath) throws IOException {
                Tex t = tex(texPath);
                int n = t.pageCount();
                int[] out = new int[1 + n * 2];
                out[0] = n;
                for (int p = 0; p < n; p++) {
                    out[1 + p * 2] = t.pageWidth(p);
                    out[2 + p * 2] = t.pageHeight(p);
                }
                return out;
            }
        };
    }

    FrameSource frameSource() {
        return new FrameSource() {
            @Override
            public BufferedImage frame(String texPath, int page, int sx, int sy, int sw, int sh, int dw, int dh) throws IOException {
                String key = texPath + "#" + page + "|" + sx + "," + sy + "," + sw + "," + sh + "|" + dw + "x" + dh;
                BufferedImage img = frames.get(key);
                if (img != null) return img;
                try {
                    int[] px = tex(texPath).crop(page, sx, sy, sw, sh);
                    img = toImage(px, sw, sh, dw, dh);
                } catch (Throwable ex) {
                    warnFallback(texPath, ex);
                    TestTex.Pages pages = fallbackPages.get(texPath);
                    if (pages == null) {
                        pages = TestTex.decodePages(bytes(texPath));
                        fallbackPages.put(texPath, pages);
                    }
                    if (page < 0 || page >= pages.count) throw new IOException("page " + page + " of " + pages.count + " " + texPath);
                    img = TestTex.scaleRegion(pages.pages[page], sx, sy, sw, sh, dw, dh);
                }
                frames.put(key, img);
                return img;
            }

            @Override
            public void close() {
                bytes.clear();
                texs.clear();
                frames.clear();
                fallbackPages.clear();
            }
        };
    }

    private static BufferedImage toImage(int[] px, int sw, int sh, int dw, int dh) {
        BufferedImage full = new BufferedImage(sw, sh, BufferedImage.TYPE_INT_ARGB);
        int[] dst = ((DataBufferInt) full.getRaster().getDataBuffer()).getData();
        System.arraycopy(px, 0, dst, 0, Math.min(px.length, dst.length));
        if (sw == dw && sh == dh) return full;
        BufferedImage out = new BufferedImage(dw, dh, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(full, 0, 0, dw, dh, null);
        g.dispose();
        return out;
    }

    private void warnFallback(String texPath, Throwable ex) {
        if (warned.add(texPath)) {
            System.out.println("[preview warn] core Tex 解码失败，回退内置 TestTex: " + texPath + " (" + ex + ")");
        }
    }
}
