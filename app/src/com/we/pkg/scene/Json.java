package com.we.pkg.scene;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal dependency-free JSON parser (pure Java 8).
 * Values: Map&lt;String,Object&gt;, List&lt;Object&gt;, String, Double, Boolean, null.
 * Deliberately no org.json / Android dependency so scene code builds on the JVM desk harness.
 */
public final class Json {
    private final String s;
    private int p;

    private Json(String s) { this.s = s; }

    public static Object parse(String text) {
        if (text == null) throw new IllegalArgumentException("null json text");
        Json j = new Json(text);
        if (j.p < text.length() && text.charAt(j.p) == '\uFEFF') j.p++;
        j.skipWs();
        Object v = j.value();
        j.skipWs();
        if (j.p != text.length()) {
            throw j.err("trailing characters at " + j.p);
        }
        return v;
    }

    private IllegalArgumentException err(String msg) {
        int from = Math.max(0, p - 40), to = Math.min(s.length(), p + 40);
        return new IllegalArgumentException("JSON " + msg + " near: " + s.substring(from, to).replace('\n', ' '));
    }

    private void skipWs() {
        while (p < s.length()) {
            char c = s.charAt(p);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') p++;
            else break;
        }
    }

    private Object value() {
        if (p >= s.length()) throw err("unexpected end");
        char c = s.charAt(p);
        switch (c) {
            case '{': return object();
            case '[': return array();
            case '"': return string();
            case 't':
                expect("true"); return Boolean.TRUE;
            case 'f':
                expect("false"); return Boolean.FALSE;
            case 'n':
                expect("null"); return null;
            default:
                if (c == '-' || (c >= '0' && c <= '9')) return number();
                throw err("unexpected char '" + c + "'");
        }
    }

    private void expect(String lit) {
        if (s.startsWith(lit, p)) { p += lit.length(); return; }
        throw err("expected " + lit);
    }

    private Map<String, Object> object() {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        p++; // {
        skipWs();
        if (p < s.length() && s.charAt(p) == '}') { p++; return m; }
        while (true) {
            skipWs();
            if (p >= s.length() || s.charAt(p) != '"') throw err("expected object key");
            String k = string();
            skipWs();
            if (p >= s.length() || s.charAt(p) != ':') throw err("expected ':'");
            p++;
            skipWs();
            m.put(k, value());
            skipWs();
            if (p >= s.length()) throw err("unexpected end in object");
            char c = s.charAt(p++);
            if (c == '}') return m;
            if (c != ',') throw err("expected ',' or '}'");
        }
    }

    private List<Object> array() {
        List<Object> l = new ArrayList<Object>();
        p++; // [
        skipWs();
        if (p < s.length() && s.charAt(p) == ']') { p++; return l; }
        while (true) {
            skipWs();
            l.add(value());
            skipWs();
            if (p >= s.length()) throw err("unexpected end in array");
            char c = s.charAt(p++);
            if (c == ']') return l;
            if (c != ',') throw err("expected ',' or ']'");
        }
    }

    private String string() {
        p++; // opening quote
        StringBuilder b = new StringBuilder();
        while (true) {
            if (p >= s.length()) throw err("unterminated string");
            char c = s.charAt(p++);
            if (c == '"') return b.toString();
            if (c != '\\') { b.append(c); continue; }
            if (p >= s.length()) throw err("bad escape");
            char e = s.charAt(p++);
            switch (e) {
                case '"': b.append('"'); break;
                case '\\': b.append('\\'); break;
                case '/': b.append('/'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'n': b.append('\n'); break;
                case 'r': b.append('\r'); break;
                case 't': b.append('\t'); break;
                case 'u':
                    if (p + 4 > s.length()) throw err("bad \\u escape");
                    b.append((char) Integer.parseInt(s.substring(p, p + 4), 16));
                    p += 4;
                    break;
                default: throw err("bad escape \\" + e);
            }
        }
    }

    private Double number() {
        int st = p;
        if (s.charAt(p) == '-') p++;
        while (p < s.length()) {
            char c = s.charAt(p);
            if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') p++;
            else break;
        }
        try {
            return Double.valueOf(s.substring(st, p));
        } catch (NumberFormatException ex) {
            throw err("bad number");
        }
    }

    // ---------------- convenience helpers ----------------

    @SuppressWarnings("unchecked")
    public static Map<String, Object> asObj(Object o) {
        return (o instanceof Map) ? (Map<String, Object>) o : java.util.Collections.<String, Object>emptyMap();
    }

    @SuppressWarnings("unchecked")
    public static List<Object> asList(Object o) {
        return (o instanceof List) ? (List<Object>) o : java.util.Collections.<Object>emptyList();
    }

    public static Map<String, Object> obj(Map<String, Object> o, String key) {
        return asObj(o == null ? null : o.get(key));
    }

    public static List<Object> list(Map<String, Object> o, String key) {
        return asList(o == null ? null : o.get(key));
    }

    public static String str(Map<String, Object> o, String key, String def) {
        if (o == null) return def;
        Object v = o.get(key);
        return (v instanceof String) ? (String) v : def;
    }

    public static double dbl(Map<String, Object> o, String key, double def) {
        if (o == null) return def;
        Object v = o.get(key);
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v instanceof String) {
            try { return Double.parseDouble(((String) v).trim()); } catch (NumberFormatException ignore) { }
        }
        return def;
    }

    public static float flt(Map<String, Object> o, String key, float def) {
        return (float) dbl(o, key, def);
    }

    public static int integer(Map<String, Object> o, String key, int def) {
        return (int) Math.round(dbl(o, key, def));
    }

    public static boolean bool(Map<String, Object> o, String key, boolean def) {
        if (o == null) return def;
        Object v = o.get(key);
        if (v instanceof Boolean) return ((Boolean) v).booleanValue();
        if (v instanceof Number) return ((Number) v).doubleValue() != 0;
        return def;
    }

    /** Parses a whitespace separated vector such as "1920.00000 1080.00000 0.00000". */
    public static float[] vec(Map<String, Object> o, String key, float[] def) {
        return vec(str(o, key, null), def);
    }

    public static float[] vec(String text, float[] def) {
        if (text == null) return def;
        String t = text.trim();
        if (t.isEmpty()) return def;
        String[] parts = t.split("[\\s,]+");
        if (parts.length == 0) return def;
        float[] out = new float[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) out[i] = Float.parseFloat(parts[i]);
        } catch (NumberFormatException e) {
            return def;
        }
        return out;
    }

    public static float[] vec3(Map<String, Object> o, String key, float[] def) {
        float[] v = vec(o, key, null);
        if (v == null) return def;
        float[] r = new float[] { def[0], def[1], def[2] };
        for (int i = 0; i < Math.min(3, v.length); i++) r[i] = v[i];
        return r;
    }

    public static float[] vec2(Map<String, Object> o, String key, float[] def) {
        float[] v = vec(o, key, null);
        if (v == null) return def;
        float[] r = new float[] { def[0], def[1] };
        for (int i = 0; i < Math.min(2, v.length); i++) r[i] = v[i];
        return r;
    }

    public static List<String> strList(Map<String, Object> o, String key) {
        List<String> out = new ArrayList<String>();
        for (Object item : list(o, key)) {
            if (item instanceof String) out.add((String) item);
            else out.add(null);
        }
        return out;
    }
}
