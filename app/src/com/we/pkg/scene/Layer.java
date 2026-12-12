package com.we.pkg.scene;

import java.util.ArrayList;
import java.util.List;

/** One drawable scene object (image/model layer or text layer), precomputed at load time. */
public final class Layer {
    public String name = "";
    public int objectId;

    // ---- image layers ----
    public String texPath;
    public int texW, texH;
    /** Size of one sprite-sheet frame in texture pixels (== texW/texH for static layers). */
    public int modelW, modelH;
    public int cols = 1, rows = 1, frameCount = 1;
    /** Multi-page TEXB sprite sheet layout: per page columns/rows/frame counts + page sizes. */
    public int pageCount = 1;
    public int[] pageW, pageH, pageCols, pageRows, pageFrames;
    public double texFrameDur;
    public float frameDur;
    public boolean animated;
    public double cycleSeconds;
    /** Layer quad size in design pixels (already multiplied by the object scale). */
    public float designW, designH;

    // ---- transform ----
    public float originX, originY;
    public float scaleX = 1f, scaleY = 1f, scaleZ = 1f;
    /** Z rotation in degrees (WE design space is y-up, positive = counter clockwise there). */
    public float angleDeg;
    public float alpha = 1f;
    public int tint = 0xFFFFFFFF;
    /** Design->canvas matrix for the layer-local box (0,0)-(designW,designH). */
    public final float[] baseM = Mat.identity();

    // ---- baked effect results ----
    public float baseAlpha = 1f;
    public int baseTint = 0xFFFFFFFF;
    public float blurPx;
    public int blendMode;

    // ---- dynamic effects ----
    public final List<Effect> effects = new ArrayList<Effect>();
    public final List<Wave> waves = new ArrayList<Wave>();
    public boolean hasWaves;
    /** Mesh resolution captured at load (configurable via Wave.setGridSize before load). */
    public int meshCols = Wave.DEFAULT_GRID_COLS, meshRows = Wave.DEFAULT_GRID_ROWS;
    /** Reused mesh vertices: (meshCols+1)*(meshRows+1)*2 design-canvas floats. */
    public float[] mesh;

    // ---- text layers ----
    public boolean isText;
    public String textValue = "";
    public String fontNameRaw = "";
    public String fontPath = "";
    /** Design px, already multiplied by the layer scale. */
    public float fontSize;
    public int textColor = 0xFFFFFFFF;
    /** 0 left, 1 center, 2 right. */
    public int textAlign = 1;

    // ---- reused draw command ----
    public final DrawOp op = new DrawOp();

    public String label() {
        return name == null || name.isEmpty() ? ("#" + objectId) : name;
    }
}