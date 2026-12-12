package com.we.pkg.scene;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Parsed material model (materials/*.json inside the pkg). */
public final class Material {
    public static final class Pass {
        public String shader;
        public String blending;
        public String cullMode;
        public Map<String, Integer> combos = new LinkedHashMap<String, Integer>();
        public List<String> textures = new ArrayList<String>();
        public Map<String, Object> shaderValues = new LinkedHashMap<String, Object>();

        public boolean hasCombo(String name) {
            Integer v = combos.get(name);
            return v != null && v.intValue() != 0;
        }

        public int combo(String name, int def) {
            Integer v = combos.get(name);
            return v == null ? def : v.intValue();
        }

        public boolean additive() {
            return "additive".equalsIgnoreCase(blending) || "add".equalsIgnoreCase(blending);
        }
    }

    public String path;
    public List<Pass> passes = new ArrayList<Pass>();

    public static Material parse(String path, String json) {
        Material m = new Material();
        m.path = path;
        Map<String, Object> root = Json.asObj(Json.parse(json));
        for (Object po : Json.list(root, "passes")) {
            Map<String, Object> p = Json.asObj(po);
            Pass pass = new Pass();
            pass.shader = Json.str(p, "shader", "");
            pass.blending = Json.str(p, "blending", "translucent");
            pass.cullMode = Json.str(p, "cullmode", "nocull");
            Map<String, Object> combos = Json.obj(p, "combos");
            for (Map.Entry<String, Object> e : combos.entrySet()) {
                Object v = e.getValue();
                if (v instanceof Number) pass.combos.put(e.getKey(), Integer.valueOf((int) ((Number) v).doubleValue()));
            }
            pass.textures = Json.strList(p, "textures");
            pass.shaderValues = Json.obj(p, "constantshadervalues");
            m.passes.add(pass);
        }
        return m;
    }
}
