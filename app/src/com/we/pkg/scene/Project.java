package com.we.pkg.scene;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Parsed project.json (user properties: action, music, ...). */
public final class Project {
    public static final class Opt {
        public final String label;
        public final String value;

        public Opt(String label, String value) {
            this.label = label;
            this.value = value;
        }
    }

    public String sceneFile = "scene.json";
    public final List<Opt> actionOptions = new ArrayList<Opt>();
    public final List<Opt> musicOptions = new ArrayList<Opt>();
    public String actionValue;
    public String musicValue;

    /** Default value of every user property (general.properties), as the string WE writes in conditions. */
    public final Map<String, String> propertyDefaults = new LinkedHashMap<String, String>();
    /** Declared type of every user property ("combo", "checkbox", "color", "slider", ...). */
    public final Map<String, String> propertyTypes = new LinkedHashMap<String, String>();

    public static Project parse(String json) {
        Project p = new Project();
        if (json == null || json.trim().isEmpty()) return p;
        Map<String, Object> root = Json.asObj(Json.parse(json));
        p.sceneFile = Json.str(root, "file", "scene.json");
        Map<String, Object> props = Json.obj(Json.obj(root, "general"), "properties");
        for (Map.Entry<String, Object> e : props.entrySet()) {
            String key = e.getKey();
            if (key == null || key.isEmpty()) continue;
            Map<String, Object> pr = Json.asObj(e.getValue());
            String type = Json.str(pr, "type", null);
            if (type != null) p.propertyTypes.put(key, type);
            String def = valueToString(pr.get("value"));
            if (def != null) p.propertyDefaults.put(key, def);
        }
        Map<String, Object> action = Json.obj(props, "action");
        readOptions(action, p.actionOptions);
        p.actionValue = Json.str(action, "value", p.actionOptions.isEmpty() ? null : p.actionOptions.get(0).value);
        Map<String, Object> music = Json.obj(props, "music");
        readOptions(music, p.musicOptions);
        p.musicValue = Json.str(music, "value", p.musicOptions.isEmpty() ? null : p.musicOptions.get(0).value);
        return p;
    }

    private static void readOptions(Map<String, Object> prop, List<Opt> out) {
        for (Object oo : Json.list(prop, "options")) {
            Map<String, Object> o = Json.asObj(oo);
            String label = Json.str(o, "label", "");
            String value = Json.str(o, "value", label);
            if (value != null) out.add(new Opt(label == null ? "" : label, value));
        }
    }

    public static int indexOf(List<Opt> list, String value) {
        if (value == null) return -1;
        for (int i = 0; i < list.size(); i++) {
            if (value.equals(list.get(i).value)) return i;
        }
        return -1;
    }

    /** String form of a JSON property value: strings as-is, booleans "true"/"false", numbers without .0. */
    public static String valueToString(Object v) {
        if (v == null) return null;
        if (v instanceof String) return (String) v;
        if (v instanceof Boolean) return ((Boolean) v).booleanValue() ? "true" : "false";
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf((long) d);
            return String.valueOf(d);
        }
        return null;
    }
}
