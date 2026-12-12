package com.we.pkg.scene;

import java.util.Map;

/** Parsed model (models/*.json inside the pkg). */
public final class Model {
    public String path;
    public String materialPath;
    public boolean autosize;
    public boolean noPadding;
    public int width, height;
    public float cropX, cropY;

    public static Model parse(String path, String json) {
        Model m = new Model();
        m.path = path;
        Map<String, Object> root = Json.asObj(Json.parse(json));
        m.materialPath = Json.str(root, "material", null);
        m.autosize = Json.bool(root, "autosize", false);
        m.noPadding = Json.bool(root, "nopadding", false);
        m.width = Json.integer(root, "width", 0);
        m.height = Json.integer(root, "height", 0);
        float[] crop = Json.vec2(root, "cropoffset", new float[] { 0f, 0f });
        m.cropX = crop[0];
        m.cropY = crop[1];
        return m;
    }
}
