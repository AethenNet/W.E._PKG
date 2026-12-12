package com.we.pkg.scene;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One effect instance attached to a layer, resolved against effects/<name>/effect.json. */
public final class Effect {
    public static final int UNKNOWN = 0;
    public static final int WATERWAVES = 1;
    public static final int SCROLL = 2;
    public static final int SHAKE = 3;
    public static final int PULSE = 4;
    public static final int OPACITY = 5;
    public static final int TINT = 6;
    public static final int BLUR = 7;
    public static final int FOLIAGE = 8;
    public static final int CLOUD = 9;

    public String file;
    /** effect.json "replacementkey" (may be null for workshop effects). */
    public String key;
    public int type = UNKNOWN;
    public boolean visible = true;
    /** Parsed effect.json (replacementkey/passes/fbos), null when missing; used to derive blur radius etc. */
    public Map<String, Object> def;

    /** Merged constantshadervalues from all instance passes. */
    public final Map<String, Object> params = new LinkedHashMap<String, Object>();
    /** Merged combos from all instance passes. */
    public final Map<String, Integer> combos = new LinkedHashMap<String, Integer>();
    /** Non-null per-pass textures (pass texture index 0 is the layer itself). */
    public final List<String> maskNames = new ArrayList<String>();

    // precomputed values
    public float speed;
    public float scale;
    public float exponent = 1f;
    public float dirRad;
    public float phase;
    public float amplitudeX;
    public float amplitudeY;
    public float alphaFactor = 1f;
    public float tintR = 1f, tintG = 1f, tintB = 1f;
    public float blurPx;
    public float scrollSpeedX;
    public float scrollSpeedY;
    /** Waterwaves passes (1, or 2 with the DUALWAVES combo). */
    public List<Wave> waves;

    public String describe() {
        return key != null ? key : file;
    }
}