package com.we.pkg.app.ui;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Typeface;

import java.util.HashMap;

/**
 * Endfield token set for WEPkgStudio.
 *
 * Variant: standard x dark  (yellow / neutral paper / standard cut / plain ground / compact / calm)
 *   paper  #191919  panel #222222  ink #EDEDED  ink2 #A3A3A3  rule #353535  chip #2E2E2E
 *   signal #FFFA00  - the only accent, fill only (current / pressable / attention)
 *   Saira (wide Latin + figures) for labels, fields and numbers; the system CJK sans for Chinese.
 * All shapes are square: a cut corner means pressable, everything else is a right angle.
 */
public final class ThemeX {
    public static final int PAPER = 0xFF191919;
    public static final int PANEL = 0xFF222222;
    public static final int INK = 0xFFEDEDED;
    public static final int INK2 = 0xFFA3A3A3;
    public static final int RULE = 0xFF353535;
    public static final int CHIP = 0xFF2E2E2E;
    public static final int SIGNAL = 0xFFFFFA00;
    public static final int ON_SIGNAL = 0xFF161616;
    public static final int TAG_BG = 0xFF3A3A3A;
    public static final int TAG_FG = 0xFFEDEDED;
    public static final int DANGER = 0xFFFF8A7A;
    public static final int SCRIM = 0xA0000000;
    public static final int COMMAND = 0xFF161616;
    public static final int TRI_A = 0xFFFF00F0;
    public static final int TRI_C = 0xFF00FFA2;
    /** ink at 22% over the dark paper: the 45 degree hatch under empty / disabled things. */
    public static final int HATCH_INK = 0x38EDEDED;
    /** ink at 9%: contour ground, only used behind the page corners. */
    public static final int GROUND_INK = 0x17EDEDED;

    private static final HashMap<String, Typeface> FACES = new HashMap<String, Typeface>();
    private static AssetManager assets;
    private static Typeface saira;

    private ThemeX() { }

    /** Called once from the Activity so the type helpers can reach the packaged Saira variable font. */
    public static void init(Context c) {
        if (assets == null && c != null) assets = c.getApplicationContext().getAssets();
    }

    /** Reading face: the system CJK sans, regular weight. */
    public static Typeface ui() { return Typeface.DEFAULT; }

    /** Reading face, bold (headings and row names). */
    public static Typeface uiBold() { return Typeface.DEFAULT_BOLD; }

    /** Saira at a fixed weight / width axis for Latin labels, fields and figures. */
    public static Typeface latin(int weight, float width) {
        String key = weight + ":" + Math.round(width);
        Typeface t = FACES.get(key);
        if (t != null) return t;
        t = buildSaira(weight, width);
        if (t == null) t = weight >= 600 ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT;
        FACES.put(key, t);
        return t;
    }

    private static Typeface buildSaira(int weight, float width) {
        if (assets == null) return null;
        try {
            Class<?> cls = Class.forName("android.graphics.Typeface$Builder");
            Object b = cls.getConstructor(AssetManager.class, String.class)
                    .newInstance(assets, "fonts/Saira.ttf");
            cls.getMethod("setFontVariationSettings", String.class)
                    .invoke(b, "'wght' " + weight + ", 'wdth' " + width);
            cls.getMethod("setWeight", Integer.TYPE).invoke(b, Integer.valueOf(weight));
            return (Typeface) cls.getMethod("build").invoke(b);
        } catch (Throwable ignored) { }
        try {
            if (saira == null) saira = Typeface.createFromAsset(assets, "fonts/Saira.ttf");
            return saira;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean motionChecked;
    private static boolean motionOn = true;

    /** Respect the system "remove animations" setting: every mechanical motion then lands instantly. */
    public static boolean motionOn(Context c) {
        if (motionChecked) return motionOn;
        motionChecked = true;
        try {
            float scale = android.provider.Settings.Global.getFloat(c.getContentResolver(),
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
            motionOn = scale > 0f;
        } catch (Throwable ignored) {
            motionOn = true;
        }
        return motionOn;
    }

    public static float dp(Context c, float v) {
        return v * c.getResources().getDisplayMetrics().density;
    }

    public static int px(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }
}
