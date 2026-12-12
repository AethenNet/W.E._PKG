package com.we.pkg.app;

import com.we.pkg.core.Pkg;

import java.util.ArrayList;
import java.util.List;

/** project.json general.properties (功能键): combo/bool/color/slider/text. */
public final class WeProps {
    public static final class Prop {
        public String name;      // property key (used by scene.json visible.user.name)
        public String label;     // display text from project.json "text"
        public String type;      // combo / bool / color / ...
        public String value;     // current value
        public String min, max;  // for numeric properties when present
        public final List<String[]> options = new ArrayList<>(); // {value,label}
    }

    public static List<Prop> parse(Pkg pkg, String projectJson) {
        List<Prop> out = new ArrayList<>();
        try {
            String proj = projectJson != null ? projectJson : pkg.readText("project.json");
            if (proj == null) return out;
            org.json.JSONObject j = new org.json.JSONObject(proj);
            org.json.JSONObject g = j.optJSONObject("general");
            org.json.JSONObject ps = g == null ? null : g.optJSONObject("properties");
            if (ps == null) return out;
            java.util.Iterator<String> it = ps.keys();
            while (it.hasNext()) {
                String name = it.next();
                if ("action".equals(name) || "music".equals(name)) continue;
                org.json.JSONObject o = ps.optJSONObject(name);
                if (o == null) continue;
                Prop p = new Prop();
                p.name = name;
                p.label = o.optString("text", name);
                if (p.label == null || p.label.isEmpty()) p.label = name;
                p.type = o.optString("type", "");
                p.value = o.optString("value", "");
                org.json.JSONArray opts = o.optJSONArray("options");
                if (opts != null) {
                    for (int i = 0; i < opts.length(); i++) {
                        org.json.JSONObject po = opts.optJSONObject(i);
                        if (po == null) continue;
                        String v = po.optString("value", "");
                        String l = po.optString("label", v);
                        p.options.add(new String[]{v, l});
                    }
                }
                if (o.has("min")) p.min = o.optString("min", "");
                if (o.has("max")) p.max = o.optString("max", "");
                if (p.options.isEmpty() && p.value.isEmpty()) {
                    // bool-like without options: keep default false when missing
                    if ("bool".equalsIgnoreCase(p.type)) p.value = "false";
                }
                out.add(p);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    private WeProps() { }
}