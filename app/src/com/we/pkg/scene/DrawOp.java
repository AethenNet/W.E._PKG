package com.we.pkg.scene;

/**
 * One draw command of one texture frame, or one text run.
 *
 * All coordinates are DESIGN canvas pixels of Renderer.width() x Renderer.height()
 * (origin top-left, x right, y down). Output-resolution scaling is the backend's job.
 *
 * m: 3x3 row-major affine matrix mapping the layer-local box (0,0)-(w,h) to design canvas pixels.
 *      x' = m[0]*x + m[1]*y + m[2]
 *      y' = m[3]*x + m[4]*y + m[5]
 *    For textured ops the bitmap cropped by (srcX,srcY,srcW,srcH) is stretched over that local box.
 *    For text ops the text is laid out inside that local box (see textAlign).
 *
 * mesh: optional, (meshCols+1)*(meshRows+1)*2 floats of DESIGN canvas coordinates, row-major,
 *       describing the deformed quad of the bitmap cropped by srcRect (spritesheet frames included).
 *       When mesh != null the backend ignores m for geometry (alpha/tint/blend still apply).
 */
public class DrawOp {
    public String texPath;
    /** TEXB page of the sprite sheet this frame lives on (0-based; 0 for single-page textures). */
    public int srcPage = 0;
    public int srcX, srcY, srcW, srcH;
    public float[] m = new float[9];
    /** Layer box size in design pixels (input space of m). */
    public float w, h;
    public float alpha = 1f;
    public int tint = 0xFFFFFFFF;
    /** 0 = SRC_OVER (translucent), 1 = ADD. */
    public int blendMode = 0;
    /** Approximate per-layer blur radius in design px; 0 = none. */
    public float blurPx = 0f;
    public float[] mesh;
    public int meshCols, meshRows;

    // ---- text layer (texPath/srcRect ignored when text != null) ----
    public String text;
    /** pkg font path (e.g. fonts/x.ttf) or "" for the platform default font. */
    public String fontPath = "";
    /** Font size in design px, already including the layer scale. */
    public float fontSize = 0f;
    public int textColor = 0xFFFFFFFF;
    /** 0 = left, 1 = center, 2 = right; vertically centered in the local box. */
    public int textAlign = 1;
}