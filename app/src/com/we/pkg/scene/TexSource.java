package com.we.pkg.scene;

import com.we.pkg.core.Pkg;
import com.we.pkg.core.Tex;
import java.io.IOException;

/**
 * Texture access used by the Renderer while planning frames.
 * The default implementation goes through com.we.pkg.core.Tex (Android + desk contract);
 * a JVM-only preview / test harness may inject its own implementation (see PreviewMain).
 *
 * peek() only needs the TEX header (size + sprite frame duration).
 * pixels() returns the full texture as ARGB int[] top-down (used for effect masks).
 */
public interface TexSource {

    Tex peek(String texPath) throws IOException;

    int[] pixels(String texPath) throws IOException;

    /**
     * Flattened page layout of a texture: [pageCount, w0, h0, w1, h1, ...].
     * Multi-page TEXB sprite sheets (e.g. 8 frames split over a 2x3 and a 1x2 page) use this to
     * address frames as (page, frame-in-page). Default implementation exposes a single page.
     */
    default int[] pageSizes(String texPath) throws IOException {
        Tex t = peek(texPath);
        return new int[] { 1, t.width, t.height };
    }

    /** Default implementation backed by the core Pkg/Tex decoders. */
    static TexSource core(final Pkg pkg) {
        return new TexSource() {
            @Override
            public Tex peek(String texPath) throws IOException {
                return Tex.peek(pkg.read(texPath));
            }

            @Override
            public int[] pixels(String texPath) throws IOException {
                Tex t = Tex.decode(pkg.read(texPath));
                return t.argb();
            }
        };
    }
}