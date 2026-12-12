package com.we.pkg.scene;

/** One waterwaves pass evaluated on the layer quad. */
public final class Wave {
    public static final int DEFAULT_GRID_COLS = 96;
    public static final int DEFAULT_GRID_ROWS = 24;

    private static int gridCols = DEFAULT_GRID_COLS;
    private static int gridRows = DEFAULT_GRID_ROWS;

    static {
        // Optional override for tuning/benchmarks: -Dwe.scene.waveGrid=48x12
        try {
            String v = System.getProperty("we.scene.waveGrid");
            if (v != null) {
                String[] parts = v.toLowerCase(java.util.Locale.US).split("x");
                if (parts.length == 2) setGridSize(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()));
            }
        } catch (RuntimeException ignore) { }
    }

    /** Current mesh resolution used when a renderer is loaded. Must be called before Renderer.load to take effect. */
    public static void setGridSize(int cols, int rows) {
        if (cols < 4) cols = 4;
        if (rows < 2) rows = 2;
        if (cols > 256) cols = 256;
        if (rows > 128) rows = 128;
        gridCols = cols;
        gridRows = rows;
    }

    public static int gridCols() { return gridCols; }

    public static int gridRows() { return gridRows; }

    public float scale = 200f;
    public float speed = 5f;
    /** Shader uses strength*strength; precomputed here. */
    public float strength2 = 0.01f;
    public float dirX = 0f, dirY = 1f;
    public float exponent = 1f;
    /** Per-vertex phase term: (u*dirX + vUp*dirY)*scale + timeOffset*speed. */
    public float[] phase;
    /** dirY*strength2 / -dirX*strength2 (the shader's offset = (dir.y, -dir.x) * strength^2). */
    public float offX, offY;
    /** Mask samples on the (gridCols+1)x(gridRows+1) vertex grid, row-major, or null = 1. */
    public float[] mask;

    /** Grid resolution captured when this wave was created. */
    public int cols = gridCols, rows = gridRows;

    public void prepare(float timeOffset) {
        cols = gridCols();
        rows = gridRows();
        phase = new float[(cols + 1) * (rows + 1)];
        for (int j = 0; j <= rows; j++) {
            float vUp = 1f - (float) j / rows;
            for (int i = 0; i <= cols; i++) {
                float u = (float) i / cols;
                phase[j * (cols + 1) + i] = (u * dirX + vUp * dirY) * scale + timeOffset * speed;
            }
        }
        offX = dirY * strength2;
        offY = -dirX * strength2;
    }

    public void sampleMask(int[] argb, int maskW, int maskH) {
        if (argb == null || maskW <= 0 || maskH <= 0) return;
        cols = gridCols();
        rows = gridRows();
        float[] out = new float[(cols + 1) * (rows + 1)];
        for (int j = 0; j <= rows; j++) {
            int row = (int) ((float) j / rows * (maskH - 1) + 0.5f);
            if (row < 0) row = 0;
            if (row >= maskH) row = maskH - 1;
            for (int i = 0; i <= cols; i++) {
                int col = (int) ((float) i / cols * (maskW - 1) + 0.5f);
                if (col < 0) col = 0;
                if (col >= maskW) col = maskW - 1;
                int c = argb[row * maskW + col];
                out[j * (cols + 1) + i] = ((c >> 16) & 0xFF) / 255f;
            }
        }
        mask = out;
    }
}
