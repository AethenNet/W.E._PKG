package com.we.pkg.scene;

import com.we.pkg.core.Pkg;
import com.we.pkg.core.Tex;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Scene renderer: parses project.json / scene.json / models / materials / effects and plans frames.
 *
 * All output geometry is in DESIGN coordinates (width() x height(), 3840x2160 for most WE scenes,
 * origin top-left, y down). Output-resolution scaling is the backend's job.
 *
 * plan(t) reuses the same DrawOp objects and mesh arrays on every call, so it is safe to call at 30fps.
 */
public class Renderer {
    private static final Pattern THIS_VALUE = Pattern.compile("THIS_VALUE\\s*=\\s*'([^']*)'");

    private Pkg pkg;
    private TexSource texSource;
    private Project project;
    private String action = "1";

    private int width = 3840;
    private int height = 2160;
    private int backgroundArgb = 0xFF000000;
    private double loopSeconds;

    private final List<Layer> layers = new ArrayList<Layer>();
    private final List<String> warnings = new ArrayList<String>();
    private final Set<String> warningKeys = new HashSet<String>();
    private final Set<String> textureSet = new LinkedHashSet<String>();
    private final List<String> texturePaths = new ArrayList<String>();

    private final Map<String, String> soundByValue = new HashMap<String, String>();
    private final Map<String, String> soundByName = new HashMap<String, String>();
    private String musicValue;
    private String musicLabel;
    private String musicSound;

    /** Effective user property values: project.json defaults overridden by the optional userProps map. */
    private final Map<String, String> propValues = new LinkedHashMap<String, String>();
    private final Map<String, String> providedProps = new LinkedHashMap<String, String>();
    private final Set<String> propWarned = new HashSet<String>();

    // ---- camera / general (orthographic) ----
    private float zoom = 1f;
    private float projW = 3840f, projH = 2160f;
    private boolean cameraShakeEnabled;
    private float camShakeAmplitude = 0.5f;
    private float camShakeSpeed = 3f;
    private float camShakeRoughness = 1f;
    private boolean cameraParallax;
    private boolean cameraFade;
    private String cameraSummary = "";
    /** Camera shake offset for the current plan(t) call (design px). */
    private float camShakeX, camShakeY;

    // ------------------------------------------------------------------ load

    public static Renderer load(Pkg pkg, String projectJson, String action) throws IOException {
        return load(pkg, projectJson, action, null, TexSource.core(pkg));
    }

    /** Load with WE user property overrides (visible.user conditions on non-action properties). */
    public static Renderer load(Pkg pkg, String projectJson, String action, Map<String, String> userProps) throws IOException {
        return load(pkg, projectJson, action, userProps, TexSource.core(pkg));
    }

    /** Same as {@link #load(Pkg, String, String)} but with an injectable texture source (desk tests). */
    public static Renderer load(Pkg pkg, String projectJson, String action, TexSource texSource) throws IOException {
        return load(pkg, projectJson, action, null, texSource);
    }

    /**
     * Full load: userProps overrides project.json property defaults (used only for visible.user conditions;
     * WE scripts are not executed). action==null means "project.json action default, unless userProps has action".
     */
    public static Renderer load(Pkg pkg, String projectJson, String action, Map<String, String> userProps, TexSource texSource) throws IOException {
        Renderer r = new Renderer();
        r.pkg = pkg;
        r.texSource = texSource != null ? texSource : TexSource.core(pkg);

        try {
            r.project = Project.parse(projectJson);
        } catch (RuntimeException ex) {
            r.warnOnce("project", "project.json 解析失败（按无属性处理）: " + ex.getMessage());
            r.project = new Project();
        }

        r.propValues.putAll(r.project.propertyDefaults);
        if (userProps != null) {
            for (Map.Entry<String, String> e : userProps.entrySet()) {
                if (e.getKey() == null || e.getKey().isEmpty() || e.getValue() == null) continue;
                r.providedProps.put(e.getKey(), e.getValue());
                r.propValues.put(e.getKey(), e.getValue());
            }
        }

        // action: explicit argument wins; otherwise the "action" user property (map override or project default)
        String act = action;
        if (act == null || act.isEmpty()) act = r.propValues.get("action");
        if (act == null || act.isEmpty()) act = r.project.actionValue;
        if (act == null || act.isEmpty()) act = "1";
        r.action = act;

        String sceneJson = readText(pkg, r.project.sceneFile);
        if (sceneJson == null && !"scene.json".equals(r.project.sceneFile)) {
            sceneJson = readText(pkg, "scene.json");
        }
        if (sceneJson == null) {
            throw new IOException("包内没有 scene.json（视频壁纸包请直接导入 mp4）");
        }
        Map<String, Object> scene;
        try {
            scene = Json.asObj(Json.parse(sceneJson));
        } catch (RuntimeException ex) {
            throw new IOException("scene.json 解析失败: " + ex.getMessage());
        }

        Map<String, Object> general = Json.obj(scene, "general");
        Map<String, Object> ortho = Json.obj(general, "orthogonalprojection");
        int w = Json.integer(ortho, "width", 0);
        int h = Json.integer(ortho, "height", 0);
        r.projW = w > 0 ? w : 3840f;
        r.projH = h > 0 ? h : 2160f;
        r.width = (int) r.projW;
        r.height = (int) r.projH;
        float[] clear = Json.vec3(general, "clearcolor", new float[] { 0f, 0f, 0f });
        r.backgroundArgb = 0xFF000000 | (to255(clear[0]) << 16) | (to255(clear[1]) << 8) | to255(clear[2]);
        r.parseCamera(general, Json.obj(scene, "camera"));

        List<Object> objects = Json.list(scene, "objects");

        // sounds / music mapping (also for invisible layers - the audio layers are usually hidden)
        for (Object oo : objects) {
            Map<String, Object> o = Json.asObj(oo);
            if (o.containsKey("sound")) r.collectSound(o);
        }
        r.resolveMusic();

        for (Object oo : objects) {
            r.parseObject(Json.asObj(oo));
        }

        for (Layer l : r.layers) {
            if (l.animated && l.cycleSeconds > r.loopSeconds) r.loopSeconds = l.cycleSeconds;
        }
        r.texturePaths.addAll(r.textureSet);
        return r;
    }

    /** Orthographic camera: zoom + projection size are baked into every layer matrix; shake is per frame. */
    private void parseCamera(Map<String, Object> general, Map<String, Object> camera) {
        zoom = Json.flt(general, "zoom", 1f);
        if (!(zoom > 0.001f) || Float.isNaN(zoom) || Float.isInfinite(zoom)) zoom = 1f;
        float[] eye = Json.vec3(camera, "eye", new float[] { 0f, 0f, 0f });
        float[] center = Json.vec3(camera, "center", new float[] { 0f, 0f, -1f });
        float[] up = Json.vec3(camera, "up", new float[] { 0f, 1f, 0f });
        if (Math.abs(eye[0]) > 1e-3f || Math.abs(eye[1]) > 1e-3f
                || Math.abs(center[0]) > 1e-3f || Math.abs(center[1]) > 1e-3f
                || Math.abs(up[0]) > 1e-3f || Math.abs(up[2]) > 1e-3f || Math.abs(up[1] - 1f) > 1e-3f) {
            warnOnce("camera:nondefault", "camera eye/center/up 非默认（正交俯视），按正视角处理");
        }
        cameraShakeEnabled = Json.bool(general, "camerashake", false);
        camShakeAmplitude = Math.max(0f, Json.flt(general, "camerashakeamplitude", 0.5f));
        camShakeSpeed = Math.max(0.01f, Json.flt(general, "camerashakespeed", 3f));
        camShakeRoughness = clamp01(Json.flt(general, "camerashakeroughness", 1f));
        if (cameraShakeEnabled) {
            warnOnce("camera:shake", String.format(java.util.Locale.US,
                    "camerashake 按多正弦连续抖动近似（amp=%.2f speed=%.2f roughness=%.2f，作用于所有层平移）",
                    camShakeAmplitude, camShakeSpeed, camShakeRoughness));
        }
        cameraParallax = Json.bool(general, "cameraparallax", false);
        if (cameraParallax) {
            warnOnce("camera:parallax", "cameraparallax 需要鼠标输入，导出无输入 → 按静态相机处理");
        }
        cameraFade = Json.bool(general, "camerafade", false);
        boolean fadeConst = false;
        if (cameraFade) {
            for (String key : general.keySet()) {
                if (key == null || !key.startsWith("camerafade") || "camerafade".equals(key)) continue;
                fadeConst = true;
                break;
            }
            if (!fadeConst) warnOnce("camera:fade", "camerafade 开启但缺少衰减参数（仅开关），跳过");
        }
        cameraSummary = String.format(java.util.Locale.US,
                "camera: proj=%dx%d zoom=%.3f shake=%s(amp=%.2f speed=%.2f roughness=%.2f) parallax=%s(static) fade=%s%s",
                (int) projW, (int) projH, zoom, cameraShakeEnabled ? "on" : "off",
                camShakeAmplitude, camShakeSpeed, camShakeRoughness,
                cameraParallax ? "on" : "off", cameraFade ? "on" : "off",
                (cameraFade && !fadeConst) ? "(skipped:no-params)" : "");
    }

    /** Continuous pseudo-random camera shake: incommensurate sines, roughness raises the high frequencies. */
    private void updateCameraShake(double t) {
        if (!cameraShakeEnabled) {
            camShakeX = 0f;
            camShakeY = 0f;
            return;
        }
        double ts = t * camShakeSpeed;
        float rough = 0.5f + 0.5f * camShakeRoughness;
        float amp = camShakeAmplitude * width * 0.01f * (0.5f + 0.5f * camShakeRoughness);
        camShakeX = amp * (float) (0.55 * Math.sin(ts)
                + 0.30 * Math.sin(ts * 2.17 + 1.3)
                + 0.15 * rough * Math.sin(ts * 4.73 + 2.7));
        camShakeY = amp * (float) (0.55 * Math.cos(ts * 1.13 + 0.7)
                + 0.30 * Math.sin(ts * 2.61 + 2.1)
                + 0.15 * rough * Math.cos(ts * 5.31 + 0.2));
    }

    // ------------------------------------------------------------- accessors

    public int width() { return width; }

    public int height() { return height; }

    public double loopSeconds() { return loopSeconds; }

    public int actionCount() {
        return project == null || project.actionOptions.isEmpty() ? 1 : project.actionOptions.size();
    }

    public String actionName(int i) {
        if (project != null && i >= 0 && i < project.actionOptions.size()) return project.actionOptions.get(i).label;
        return i == 0 ? action : null;
    }

    /** project.json action option value for 1-based index i, null if out of range. */
    public String actionValueAt(int i) {
        if (project == null || project.actionOptions.isEmpty() || i < 1 || i > project.actionOptions.size()) return null;
        return project.actionOptions.get(i - 1).value;
    }

    /** The action value this renderer was loaded for. */
    public String action() { return action; }

    public int musicCount() {
        return project == null ? 0 : project.musicOptions.size();
    }

    public String musicLabel(int i) {
        if (project == null || i < 0 || i >= project.musicOptions.size()) return null;
        return project.musicOptions.get(i).label;
    }

    public String musicValueAt(int i) {
        if (project == null || i < 1 || i > project.musicOptions.size()) return null;
        return project.musicOptions.get(i - 1).value;
    }

    public String selectedMusicLabel() { return musicLabel; }

    /** pkg path of the selected music (e.g. sounds/IDLE.mp3), or null. */
    public String musicSoundPath() { return musicSound; }

    public List<String> texturePaths() { return texturePaths; }

    /** Effective user property values (project.json defaults + overrides). */
    public Map<String, String> propertyValues() { return new LinkedHashMap<String, String>(propValues); }

    /** Only the user property overrides passed to load(). */
    public Map<String, String> providedProperties() { return new LinkedHashMap<String, String>(providedProps); }

    public String propertyValue(String propertyName) { return propValues.get(propertyName); }

    /** One-line camera status for export reports. */
    public String cameraSummary() { return cameraSummary; }

    public float zoom() { return zoom; }

    public boolean cameraShakeEnabled() { return cameraShakeEnabled; }

    public int layerCount() { return layers.size(); }

    /** Human readable per-layer timing/size summary (for export reports and timeline checks). */
    public java.util.List<String> layerSummary() {
        java.util.List<String> out = new ArrayList<String>();
        for (Layer l : layers) {
            if (l.isText) {
                out.add(String.format(java.util.Locale.US,
                        "text '%s' box=%.1fx%.1f fontSize=%.1f color=%08x align=%d alpha=%.3f",
                        l.name, l.designW, l.designH, l.fontSize, l.textColor, l.textAlign, l.baseAlpha));
            } else {
                out.add(String.format(java.util.Locale.US,
                        "layer '%s' tex=%s pages=%d frameCount=%d frame=%dx%d frameDur=%.3f cycle=%.3fs design=%.1fx%.1f origin=(%.2f,%.2f) angle=%.3f alpha=%.3f tint=%08x blur=%.1f blend=%d",
                        l.name, l.texPath, l.pageCount, l.frameCount, l.modelW, l.modelH, l.frameDur, l.cycleSeconds,
                        l.designW, l.designH, l.originX, l.originY, l.angleDeg, l.baseAlpha, l.baseTint, l.blurPx, l.blendMode));
            }
        }
        return out;
    }

    public List<String> warnings() { return warnings; }

    public void plan(double t, FramePlan out) {
        updateCameraShake(t);
        out.width = width;
        out.height = height;
        out.backgroundArgb = backgroundArgb;
        out.ops.clear();
        out.warnings.clear();
        for (int i = 0; i < layers.size(); i++) {
            Layer l = layers.get(i);
            if (l.isText) planText(l, out);
            else planImage(l, t, out);
        }
    }

    // ------------------------------------------------------------ plan frames

    private void planText(Layer l, FramePlan out) {
        DrawOp op = l.op;
        // Backend text path only supports an axis-aligned box: bake camera zoom/rotation-free placement here.
        float z = zoom;
        float tx = width * 0.5f - z * projW * 0.5f;
        float ty = height * 0.5f + z * projH * 0.5f;
        float boxW = l.designW * z;
        float boxH = l.designH * z;
        op.m[0] = 1f; op.m[1] = 0f; op.m[2] = z * l.originX + tx - boxW * 0.5f + camShakeX;
        op.m[3] = 0f; op.m[4] = 1f; op.m[5] = ty - z * l.originY - boxH * 0.5f + camShakeY;
        op.m[6] = 0f; op.m[7] = 0f; op.m[8] = 1f;
        op.w = boxW;
        op.h = boxH;
        op.fontSize = l.fontSize * z;
        op.alpha = l.baseAlpha;
        op.tint = l.baseTint;
        op.blurPx = l.blurPx;
        op.mesh = null;
        op.meshCols = 0;
        op.meshRows = 0;
        op.texPath = null;
        out.ops.add(op);
    }

    private void planImage(Layer l, double t, FramePlan out) {
        DrawOp op = l.op;
        int frame = 0;
        if (l.animated && l.frameDur > 0 && l.cycleSeconds > 0) {
            double ph = t % l.cycleSeconds;
            if (ph < 0) ph += l.cycleSeconds;
            frame = (int) (ph / l.frameDur);
            if (frame >= l.frameCount) frame %= l.frameCount;
        }
        int page = 0;
        int inPage = frame;
        for (int pg = 0; pg < l.pageCount; pg++) {
            if (inPage < l.pageFrames[pg]) {
                page = pg;
                break;
            }
            inPage -= l.pageFrames[pg];
        }
        if (page >= l.pageCount) {
            page = 0;
            inPage = 0;
        }
        int pageCols = Math.max(1, l.pageCols[page]);
        int srcX = (inPage % pageCols) * l.modelW;
        int srcY = (inPage / pageCols) * l.modelH;

        float shakeX = 0f, shakeY = 0f, pulse = 1f;
        boolean scroll = false;
        float scrollX = 0f, scrollY = 0f;
        float swayX = 0f, swayY = 0f;
        float cloudX = 0f, cloudY = 0f;
        List<Effect> effects = l.effects;
        for (int i = 0; i < effects.size(); i++) {
            Effect ef = effects.get(i);
            switch (ef.type) {
                case Effect.SHAKE:
                    shakeX += ef.amplitudeX * (float) Math.sin(t * ef.speed + ef.phase);
                    shakeY += ef.amplitudeY * (float) Math.cos(t * ef.speed * 0.83 + ef.phase);
                    break;
                case Effect.PULSE:
                    pulse *= 1f + ef.amplitudeY * (float) Math.sin(t * ef.speed + ef.phase);
                    break;
                case Effect.SCROLL:
                    scroll = true;
                    scrollX += ef.scrollSpeedX;
                    scrollY += ef.scrollSpeedY;
                    break;
                case Effect.FOLIAGE:
                    swayX += ef.amplitudeX * (float) Math.sin(t * ef.speed + ef.phase);
                    swayY += ef.amplitudeY * (float) Math.sin(t * ef.speed * 0.73 + 1.7 + ef.phase);
                    break;
                case Effect.CLOUD:
                    cloudX -= ef.scrollSpeedX * (float) t * width;
                    cloudY -= ef.scrollSpeedY * (float) t * height;
                    if (ef.amplitudeY != 0f) swayY += ef.amplitudeY * (float) Math.sin(t * ef.speed);
                    break;
                default:
                    break;
            }
        }

        float[] m = op.m;
        float[] bm = l.baseM;
        if (pulse != 1f) {
            float cx = l.designW * 0.5f, cy = l.designH * 0.5f;
            float tx = cx * (1f - pulse), ty = cy * (1f - pulse);
            m[0] = bm[0] * pulse;
            m[1] = bm[1] * pulse;
            m[2] = bm[0] * tx + bm[1] * ty + bm[2];
            m[3] = bm[3] * pulse;
            m[4] = bm[4] * pulse;
            m[5] = bm[3] * tx + bm[4] * ty + bm[5];
            m[6] = 0; m[7] = 0; m[8] = 1;
        } else {
            m[0] = bm[0]; m[1] = bm[1]; m[2] = bm[2];
            m[3] = bm[3]; m[4] = bm[4]; m[5] = bm[5];
            m[6] = 0; m[7] = 0; m[8] = 1;
        }

        if (scroll && (scrollX != 0f || scrollY != 0f)) {
            int roomX = l.pageW[page] - l.modelW;
            int roomY = l.pageH[page] - l.modelH;
            if (!l.animated && (roomX > 0 || roomY > 0)) {
                if (roomX > 0) srcX = wrap(srcX + (int) Math.round(scrollX * t * l.texW), roomX + 1);
                if (roomY > 0) srcY = wrap(srcY + (int) Math.round(scrollY * t * l.texH), roomY + 1);
            } else {
                m[2] -= scrollX * (float) t * l.texW;
                m[5] -= scrollY * (float) t * l.texH;
            }
        }

        // layer time effects + camera shake (design px), applied before the wave mesh so it follows
        m[2] += shakeX + swayX + cloudX + camShakeX;
        m[5] += shakeY + swayY + cloudY + camShakeY;

        if (l.hasWaves) {
            computeMesh(l, t, m);
            op.mesh = l.mesh;
            op.meshCols = l.meshCols;
            op.meshRows = l.meshRows;
        } else {
            op.mesh = null;
            op.meshCols = 0;
            op.meshRows = 0;
        }

        op.texPath = l.texPath;
        op.srcPage = page;
        op.srcX = srcX;
        op.srcY = srcY;
        op.srcW = l.modelW;
        op.srcH = l.modelH;
        op.w = l.designW;
        op.h = l.designH;
        op.alpha = l.baseAlpha;
        op.tint = l.baseTint;
        op.blendMode = l.blendMode;
        op.blurPx = l.blurPx;
        op.text = null;
        op.fontPath = "";
        op.fontSize = 0f;
        out.ops.add(op);
    }

    private void computeMesh(Layer l, double t, float[] m) {
        float[] mesh = l.mesh;
        float dw = l.designW, dh = l.designH;
        List<Wave> waves = l.waves;
        int nw = waves.size();
        int cols = l.meshCols, rows = l.meshRows;
        int idx = 0;
        for (int j = 0; j <= rows; j++) {
            float y = (float) j / rows * dh;
            for (int i = 0; i <= cols; i++) {
                float x = (float) i / cols * dw;
                float baseX = m[0] * x + m[1] * y + m[2];
                float baseY = m[3] * x + m[4] * y + m[5];
                int vi = j * (cols + 1) + i;
                float accU = 0f, accV = 0f;
                for (int k = 0; k < nw; k++) {
                    Wave w = waves.get(k);
                    if (w.phase == null || vi >= w.phase.length) continue;
                    float d = (float) (w.speed * t) + w.phase[vi];
                    float sn = (float) Math.sin(d);
                    float val;
                    if (w.exponent == 1f) val = sn;
                    else val = (float) Math.signum(sn) * (float) Math.pow(Math.abs(sn), w.exponent);
                    float mk = (w.mask == null || vi >= w.mask.length) ? 1f : w.mask[vi];
                    float kk = mk * val;
                    accU += w.offX * kk;
                    accV += w.offY * kk;
                }
                mesh[idx++] = baseX - accU * dw;
                mesh[idx++] = baseY + accV * dh;
            }
        }
    }

    // ------------------------------------------------------------ scene parse

    private void parseObject(Map<String, Object> o) {
        String imagePath = Json.str(o, "image", null);
        boolean isText = !o.containsKey("image") && o.containsKey("text");
        if (imagePath == null && !isText) {
            if (o.containsKey("children")) warnOnce("children", "分组/子图层暂不支持，已跳过（含 children 的对象）");
            return;
        }
        String name = Json.str(o, "name", imagePath == null ? "text" : imagePath);
        if (!isVisible(o, name)) return;
        if (isText) parseTextLayer(o, name);
        else parseImageLayer(o, imagePath, name);
    }

    private boolean isVisible(Map<String, Object> o, String name) {
        Object v = o.get("visible");
        if (v == null) return true;
        if (v instanceof Boolean) {
            boolean b = ((Boolean) v).booleanValue();
            if (!b) warnOnce("hidden:" + name, "图层「" + name + "」visible=false，跳过");
            return b;
        }
        Map<String, Object> vm = Json.asObj(v);
        boolean value = Json.bool(vm, "value", true);
        Object user = vm.get("user");
        if (user instanceof Map) {
            Map<String, Object> um = Json.asObj(user);
            String cond = Json.str(um, "condition", null);
            String propName = Json.str(um, "name", null);
            if (cond != null) {
                if (propName != null && !propName.isEmpty() && !"action".equals(propName)) {
                    String pv = propValues.get(propName);
                    if (pv == null) {
                        warnOnce("prop:" + propName, "可见性引用的用户属性 \"" + propName + "\" 不在 project.json 且未提供，按 visible.value=" + value + " 处理（不执行脚本）");
                        if (!value) warnOnce("hidden:" + name, "图层「" + name + "」visible.value=false，跳过");
                        return value;
                    }
                    return propEquals(pv, cond);
                }
                return propEquals(action, cond);
            }
            if (!value) warnOnce("hidden:" + name, "图层「" + name + "」visible.value=false，跳过");
            return value;
        }
        if (user instanceof String) {
            String un = (String) user;
            boolean known = propValues.containsKey(un);
            warnOnce("propstr:" + un, "图层「" + name + "」绑定字符串用户属性 \"" + un + "\""
                    + (known ? "" : "（不在 project.json）")
                    + "，按 visible.value=" + value + " 处理（不执行 WE 脚本）");
            if (!value) warnOnce("hidden:" + name, "图层「" + name + "」visible.value=false，跳过");
            return value;
        }
        if (!value) warnOnce("hidden:" + name, "图层「" + name + "」visible.value=false，跳过");
        return value;
    }

    /** Compares a user property value with a visible.user condition: booleans case-insensitive, numbers numerically. */
    private static boolean propEquals(String actual, String expected) {
        if (actual == null || expected == null) return false;
        String a = actual.trim();
        String b = expected.trim();
        if (a.equalsIgnoreCase(b)) return true;
        Double da = parseDouble(a);
        Double db = parseDouble(b);
        if (da != null && db != null) return da.doubleValue() == db.doubleValue();
        return false;
    }

    private static Double parseDouble(String s) {
        if (s.isEmpty()) return null;
        int i = 0;
        if (s.charAt(0) == '-' || s.charAt(0) == '+') i++;
        if (i >= s.length()) return null;
        boolean digit = false;
        for (; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '0' && c <= '9') {
                digit = true;
            } else if (c == '.' || c == 'e' || c == 'E' || c == '-' || c == '+') {
                // keep scanning, Double.parseDouble validates
            } else {
                return null;
            }
        }
        if (!digit) return null;
        try {
            return Double.valueOf(s);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private void parseImageLayer(Map<String, Object> o, String imagePath, String name) {
        String modelJson = readText(pkg, imagePath);
        if (modelJson == null) {
            warnOnce("model:" + imagePath, "跳过图层「" + name + "」：模型缺失 " + imagePath);
            return;
        }
        Model model;
        try {
            model = Model.parse(imagePath, modelJson);
        } catch (RuntimeException ex) {
            warnOnce("model:" + imagePath, "跳过图层「" + name + "」：模型解析失败 " + ex.getMessage());
            return;
        }
        if (model.materialPath == null) {
            warnOnce("mat:" + imagePath, "跳过图层「" + name + "」：模型没有 material");
            return;
        }
        String matJson = readText(pkg, model.materialPath);
        if (matJson == null) {
            warnOnce("mat:" + model.materialPath, "跳过图层「" + name + "」：材质缺失 " + model.materialPath);
            return;
        }
        Material material;
        try {
            material = Material.parse(model.materialPath, matJson);
        } catch (RuntimeException ex) {
            warnOnce("mat:" + model.materialPath, "跳过图层「" + name + "」：材质解析失败 " + ex.getMessage());
            return;
        }
        if (material.passes.isEmpty()) {
            warnOnce("mat:" + model.materialPath, "跳过图层「" + name + "」：材质没有 pass");
            return;
        }
        Material.Pass pass = material.passes.get(0);
        String texName = firstTexture(pass);
        if (texName == null) {
            warnOnce("tex:" + model.materialPath, "跳过图层「" + name + "」：材质没有贴图");
            return;
        }
        String texPath = resolveTex(texName);
        if (texPath == null) {
            warnOnce("tex:" + texName, "跳过图层「" + name + "」：贴图缺失 " + texName);
            return;
        }
        Tex tex;
        try {
            tex = texSource.peek(texPath);
        } catch (Throwable ex) {
            warnOnce("tex:" + texPath, "跳过图层「" + name + "」：贴图头解析失败（" + texPath + "）: " + ex.getMessage());
            return;
        }
        if (tex == null || tex.width <= 0 || tex.height <= 0) {
            warnOnce("tex:" + texPath, "跳过图层「" + name + "」：贴图尺寸异常 " + texPath);
            return;
        }

        int modelW = (model.autosize || model.width <= 0) ? tex.width : model.width;
        int modelH = (model.autosize || model.height <= 0) ? tex.height : model.height;
        if (modelW <= 0) modelW = tex.width;
        if (modelH <= 0) modelH = tex.height;

        boolean spritesheet = pass.hasCombo("SPRITESHEET");
        int fw, fh;
        if (spritesheet) {
            fw = (tex.frameWidth > 0 && tex.frameHeight > 0) ? tex.frameWidth : modelW;
            fh = (tex.frameWidth > 0 && tex.frameHeight > 0) ? tex.frameHeight : modelH;
        } else {
            fw = tex.width;
            fh = tex.height;
        }
        if (fw <= 0) fw = Math.max(1, tex.width);
        if (fh <= 0) fh = Math.max(1, tex.height);

        // multi-page TEXB sprite sheets: frames are addressed as (page, frame-in-page)
        int[] layout;
        try {
            layout = texSource.pageSizes(texPath);
        } catch (Throwable ex) {
            layout = new int[] { 1, tex.width, tex.height };
            warnOnce("pages:" + texPath, "贴图页布局不可用，按单页处理: " + texPath);
        }
        int pageCount = layout.length >= 3 ? Math.max(1, layout[0]) : 1;
        int[] pageW = new int[pageCount];
        int[] pageH = new int[pageCount];
        int[] pageCols = new int[pageCount];
        int[] pageRows = new int[pageCount];
        int[] pageFrames = new int[pageCount];
        int totalFrames = 0;
        for (int pg = 0; pg < pageCount; pg++) {
            int pw = (1 + pg * 2) < layout.length ? layout[1 + pg * 2] : tex.width;
            int ph = (2 + pg * 2) < layout.length ? layout[2 + pg * 2] : tex.height;
            if (pw <= 0) pw = tex.width;
            if (ph <= 0) ph = tex.height;
            pageW[pg] = pw;
            pageH[pg] = ph;
            pageCols[pg] = spritesheet ? Math.max(1, pw / fw) : 1;
            pageRows[pg] = spritesheet ? Math.max(1, ph / fh) : 1;
            pageFrames[pg] = pageCols[pg] * pageRows[pg];
            totalFrames += pageFrames[pg];
            if (spritesheet && (pw % fw != 0 || ph % fh != 0)) {
                warnOnce("sheet:" + texPath, "spritesheet 页尺寸不能被帧尺寸整除，按 " + pageCols[pg] + "x" + pageRows[pg] + " 切分: " + texPath);
            }
        }
        int frameCount;
        if (!spritesheet) {
            frameCount = 1;
        } else if (tex.frameCount > 0) {
            frameCount = Math.min(tex.frameCount, Math.max(1, totalFrames));
        } else {
            frameCount = Math.max(1, totalFrames);
        }
        if (spritesheet && tex.frameCount > 0 && tex.frameCount != totalFrames) {
            warnOnce("framecount:" + texPath, "spritesheet TEXS 帧数=" + tex.frameCount + "，页布局可渲 " + totalFrames + " 帧，实际渲染 " + frameCount + " 帧: " + texPath);
        }
        if (pageCount > 1) {
            warnOnce("multipage:" + texPath, "多页图集按 (页,页内帧) 渲染 " + frameCount + " 帧（页数 " + pageCount + "）: " + texPath);
        }

        Layer l = new Layer();
        l.name = name;
        l.objectId = Json.integer(o, "id", 0);
        l.texPath = texPath;
        l.texW = tex.width;
        l.texH = tex.height;
        l.modelW = fw;
        l.modelH = fh;
        l.cols = pageCols[0];
        l.rows = pageRows[0];
        l.pageCount = pageCount;
        l.pageW = pageW;
        l.pageH = pageH;
        l.pageCols = pageCols;
        l.pageRows = pageRows;
        l.pageFrames = pageFrames;
        l.frameCount = frameCount;
        l.texFrameDur = tex.frameDur;
        l.animated = frameCount > 1;
        l.frameDur = l.animated ? (float) (tex.frameDur > 0 ? tex.frameDur : 0.1) : 0f;
        l.cycleSeconds = l.animated ? (double) l.frameCount * l.frameDur : 0;

        float[] origin = Json.vec3(o, "origin", new float[] { width * 0.5f, height * 0.5f, 0f });
        float[] scale = Json.vec3(o, "scale", new float[] { 1f, 1f, 1f });
        float[] angles = Json.vec3(o, "angles", new float[] { 0f, 0f, 0f });
        l.originX = origin[0];
        l.originY = origin[1];
        l.scaleX = scale[0];
        l.scaleY = scale[1];
        l.scaleZ = scale[2];
        l.angleDeg = angles[2];
        l.alpha = clamp01(Json.flt(o, "alpha", 1f));
        float[] color = Json.vec3(o, "color", new float[] { 1f, 1f, 1f });
        if (o.containsKey("color2")) {
            float[] c2 = Json.vec3(o, "color2", new float[] { 1f, 1f, 1f });
            color = new float[] { color[0] * c2[0], color[1] * c2[1], color[2] * c2[2] };
        }
        l.tint = 0xFF000000 | (to255(color[0]) << 16) | (to255(color[1]) << 8) | to255(color[2]);
        l.designW = Math.abs(fw * scale[0]);
        l.designH = Math.abs(fh * scale[1]);
        if (l.designW <= 0f || l.designH <= 0f) {
            warnOnce("scale:" + name, "跳过图层「" + name + "」：尺寸为 0");
            return;
        }
        if (scale[0] < 0 || scale[1] < 0) {
            warnOnce("negscale:" + name, "图层「" + name + "」负缩放暂不做镜像，按绝对值处理");
        }
        l.blendMode = pass.additive() ? 1 : 0;
        computeBaseM(l);
        parseEffects(o, l);

        l.op.texPath = texPath;
        l.op.w = l.designW;
        l.op.h = l.designH;
        l.op.alpha = l.baseAlpha;
        l.op.tint = l.baseTint;
        l.op.blendMode = l.blendMode;
        l.op.blurPx = l.blurPx;

        addTexture(texPath);
        layers.add(l);
    }

    private void parseTextLayer(Map<String, Object> o, String name) {
        Layer l = new Layer();
        l.isText = true;
        l.name = name;
        l.objectId = Json.integer(o, "id", 0);

        Map<String, Object> textObj = Json.obj(o, "text");
        String value = Json.str(textObj, "value", "");
        if (value == null) value = "";
        if (value.indexOf('\u0000') >= 0) value = "";
        l.textValue = value;
        l.fontNameRaw = Json.str(o, "font", "");
        l.fontPath = resolveFont(l.fontNameRaw);
        if (!l.fontNameRaw.isEmpty() && l.fontPath.isEmpty()) {
            warnOnce("font:" + name, "文字层「" + name + "」字体 " + l.fontNameRaw + " 不在包内，使用系统默认字体");
        }

        float[] size = Json.vec2(o, "size", new float[] { 100f, 50f });
        float[] scale = Json.vec3(o, "scale", new float[] { 1f, 1f, 1f });
        float[] origin = Json.vec3(o, "origin", new float[] { width * 0.5f, height * 0.5f, 0f });
        float[] angles = Json.vec3(o, "angles", new float[] { 0f, 0f, 0f });
        l.scaleX = scale[0];
        l.scaleY = scale[1];
        l.scaleZ = scale[2];
        l.originX = origin[0];
        l.originY = origin[1];
        l.angleDeg = angles[2];
        l.alpha = clamp01(Json.flt(o, "alpha", 1f));
        float[] color = Json.vec3(o, "color", new float[] { 1f, 1f, 1f });
        if (o.containsKey("color2")) {
            float[] c2 = Json.vec3(o, "color2", new float[] { 1f, 1f, 1f });
            color = new float[] { color[0] * c2[0], color[1] * c2[1], color[2] * c2[2] };
        }
        l.textColor = 0xFF000000 | (to255(color[0]) << 16) | (to255(color[1]) << 8) | to255(color[2]);
        l.tint = 0xFFFFFFFF;
        if (Math.abs(l.angleDeg) > 0.5f) {
            warnOnce("textrot:" + name, "文字层「" + name + "」旋转 " + l.angleDeg + "° 在文字框路径中不支持，已按轴对齐处理");
        }
        l.designW = Math.abs(size[0] * scale[0]);
        l.designH = Math.abs(size[1] * scale[1]);
        if (l.designW <= 0f) l.designW = 100f;
        if (l.designH <= 0f) l.designH = 50f;
        float pointsize = Json.flt(o, "pointsize", 24f);
        l.fontSize = Math.max(1f, pointsize * 3f * Math.abs(scale[1]));
        String align = Json.str(o, "horizontalalign", "center");
        l.textAlign = "left".equalsIgnoreCase(align) ? 0 : ("right".equalsIgnoreCase(align) ? 2 : 1);
        computeBaseM(l);
        parseEffects(o, l);

        l.op.text = l.textValue;
        l.op.fontPath = l.fontPath;
        l.op.fontSize = l.fontSize;
        l.op.textColor = l.textColor;
        l.op.textAlign = l.textAlign;
        l.op.w = l.designW;
        l.op.h = l.designH;
        l.op.alpha = l.baseAlpha;
        l.op.tint = l.baseTint;
        l.op.blurPx = l.blurPx;
        l.op.blendMode = 0;
        warnOnce("text:" + name, "文字层「" + name + "」脚本未执行，使用静态 text.value（近似）");
        layers.add(l);
    }

    /**
     * Bakes the orthographic camera into the layer matrix: world (y-up, 0..projW/0..projH) ->
     * design canvas (y-down, 0..width/0..height). zoom==1 and proj==canvas reduces to the old formula.
     */
    private void computeBaseM(Layer l) {
        float w = l.designW, h = l.designH;
        double th = Math.toRadians(l.angleDeg);
        float c = (float) Math.cos(th), sn = (float) Math.sin(th);
        float z = zoom;
        float tx = width * 0.5f - z * projW * 0.5f;
        float ty = height * 0.5f + z * projH * 0.5f;
        l.baseM[0] = z * c;
        l.baseM[1] = z * sn;
        l.baseM[2] = z * (l.originX - w * 0.5f * c - h * 0.5f * sn) + tx;
        l.baseM[3] = -z * sn;
        l.baseM[4] = z * c;
        l.baseM[5] = ty - z * (l.originY - w * 0.5f * sn + h * 0.5f * c);
        l.baseM[6] = 0f;
        l.baseM[7] = 0f;
        l.baseM[8] = 1f;
    }

    // --------------------------------------------------------------- effects

    private void parseEffects(Map<String, Object> obj, Layer layer) {
        for (Object eo : Json.list(obj, "effects")) {
            Map<String, Object> e = Json.asObj(eo);
            if (!Json.bool(e, "visible", true)) continue;
            String file = Json.str(e, "file", null);
            if (file == null || file.isEmpty()) continue;
            Effect eff = new Effect();
            eff.file = file;
            eff.visible = true;
            String ej = readText(pkg, file);
            if (ej != null) {
                try {
                    eff.def = Json.asObj(Json.parse(ej));
                    eff.key = Json.str(eff.def, "replacementkey", null);
                } catch (RuntimeException ex) {
                    warnOnce("effjson:" + file, "特效定义解析失败: " + file);
                }
            }
            for (Object po : Json.list(e, "passes")) {
                Map<String, Object> p = Json.asObj(po);
                eff.params.putAll(Json.obj(p, "constantshadervalues"));
                Map<String, Object> combos = Json.obj(p, "combos");
                for (Map.Entry<String, Object> ce : combos.entrySet()) {
                    Object v = ce.getValue();
                    if (v instanceof Number) eff.combos.put(ce.getKey(), Integer.valueOf((int) ((Number) v).doubleValue()));
                }
                List<String> textures = Json.strList(p, "textures");
                for (int i = 1; i < textures.size(); i++) {
                    String tn = textures.get(i);
                    if (tn != null && !"null".equals(tn)) eff.maskNames.add(tn);
                }
            }
            eff.type = classify(eff);
            configureEffect(eff);
            if (eff.type == Effect.UNKNOWN) {
                warnOnce("eff:" + file, "跳过未支持特效: " + file + (eff.key != null ? " (" + eff.key + ")" : ""));
            }
            layer.effects.add(eff);
        }
        bakeEffects(layer);
        for (Effect eff : layer.effects) {
            if (eff.type == Effect.WATERWAVES && eff.waves != null) layer.waves.addAll(eff.waves);
        }
        layer.hasWaves = !layer.waves.isEmpty();
        if (layer.hasWaves) {
            layer.meshCols = Wave.gridCols();
            layer.meshRows = Wave.gridRows();
            layer.mesh = new float[(layer.meshCols + 1) * (layer.meshRows + 1) * 2];
        }
    }

    private int classify(Effect eff) {
        String s = (eff.key != null ? eff.key : eff.file).toLowerCase();
        if (s.contains("waterwave")) return Effect.WATERWAVES;
        if (s.contains("scroll")) return Effect.SCROLL;
        if (s.contains("shake")) return Effect.SHAKE;
        if (s.contains("pulse")) return Effect.PULSE;
        if (s.contains("opacity")) return Effect.OPACITY;
        if (s.contains("tint") || s.contains("colorize") || s.contains("hue")) return Effect.TINT;
        if (s.contains("blur")) return Effect.BLUR;
        if (s.contains("foliage") || s.contains("sway") || s.contains("wind") || s.contains("tree")) return Effect.FOLIAGE;
        if (s.contains("cloud")) return Effect.CLOUD;
        return Effect.UNKNOWN;
    }

    private void configureEffect(Effect eff) {
        switch (eff.type) {
            case Effect.WATERWAVES: configureWaterwaves(eff); break;
            case Effect.SCROLL: configureScroll(eff); break;
            case Effect.SHAKE: configureShake(eff); break;
            case Effect.PULSE: configurePulse(eff); break;
            case Effect.OPACITY: eff.alphaFactor = clamp01(firstNum(eff.params, 1f, "value", "opacity", "alpha")); break;
            case Effect.TINT: {
                float[] c = firstVec(eff.params, new float[] { 1f, 1f, 1f }, "color", "tint", "compositecolor");
                eff.tintR = c[0];
                eff.tintG = c.length > 1 ? c[1] : c[0];
                eff.tintB = c.length > 2 ? c[2] : c[0];
                break;
            }
            case Effect.BLUR: configureBlur(eff); break;
            case Effect.FOLIAGE: configureFoliage(eff); break;
            case Effect.CLOUD: configureCloud(eff); break;
            default: break;
        }
    }

    private void configureWaterwaves(Effect eff) {
        eff.speed = num(eff.params, "speed", 5f);
        eff.scale = num(eff.params, "scale", 200f);
        float strength = Math.max(0f, num(eff.params, "strength", 0.1f));
        eff.exponent = Math.max(0.01f, num(eff.params, "exponent", 1f));
        eff.dirRad = num(eff.params, "direction", 0f);

        int[] maskPx = null;
        int maskW = 0, maskH = 0;
        if (!eff.maskNames.isEmpty()) {
            String maskPath = resolveTex(eff.maskNames.get(0));
            if (maskPath != null) {
                try {
                    Tex mt = texSource.peek(maskPath);
                    maskW = mt.width;
                    maskH = mt.height;
                    maskPx = texSource.pixels(maskPath);
                    addTexture(maskPath);
                } catch (Throwable ex) {
                    warnOnce("mask:" + maskPath, "特效遮罩解码失败，按无遮罩处理: " + maskPath + " (" + ex.getMessage() + ")");
                    maskPx = null;
                }
            } else {
                warnOnce("maskmiss:" + eff.maskNames.get(0), "特效遮罩贴图缺失: " + eff.maskNames.get(0));
            }
        }

        int maskCount = maskPx == null ? 0 : 1;
        boolean dual = comboOn(eff, "DUALWAVES");
        eff.waves = new ArrayList<Wave>(dual ? 2 : 1);
        Wave w = new Wave();
        w.scale = eff.scale;
        w.speed = eff.speed;
        w.strength2 = strength * strength;
        w.exponent = eff.exponent;
        w.dirX = (float) -Math.sin(eff.dirRad);
        w.dirY = (float) Math.cos(eff.dirRad);
        if (maskCount > 0) w.sampleMask(maskPx, maskW, maskH);
        w.prepare(0f);
        eff.waves.add(w);
        if (dual) {
            Wave w2 = new Wave();
            w2.scale = num(eff.params, "scale2", 66f);
            w2.speed = num(eff.params, "speed2", 3f);
            w2.strength2 = strength * strength;
            w2.exponent = Math.max(0.01f, num(eff.params, "exponent2", 1f));
            float dir2 = num(eff.params, "direction2", 0f);
            w2.dirX = (float) -Math.sin(dir2);
            w2.dirY = (float) Math.cos(dir2);
            if (maskCount > 0) w2.sampleMask(maskPx, maskW, maskH);
            w2.prepare(num(eff.params, "offset2", 0f));
            eff.waves.add(w2);
        }
        Wave first = eff.waves.get(0);
        warnOnce("approx:waterwaves", "waterwaves 按 " + first.cols + "x" + first.rows + " 顶点网格 + mask 近似实现（非逐像素）");
    }

    private void configureScroll(Effect eff) {
        eff.scrollSpeedX = firstNum(eff.params, 0.1f, "speedx", "speed_x", "scrollspeedx", "x");
        eff.scrollSpeedY = firstNum(eff.params, 0f, "speedy", "speed_y", "scrollspeedy", "y");
        Object sp = eff.params.get("speed");
        if (sp instanceof String) {
            float[] v = Json.vec((String) sp, null);
            if (v != null && v.length > 0) {
                eff.scrollSpeedX = v[0];
                if (v.length > 1) eff.scrollSpeedY = v[1];
            }
        } else if (sp instanceof Number) {
            eff.scrollSpeedX = ((Number) sp).floatValue();
        }
        warnOnce("approx:scroll", "scroll 特效按贴图/矩阵位移近似实现");
    }

    private void configureShake(Effect eff) {
        float amp = firstNum(eff.params, 0.5f, "strength", "amplitude", "amount");
        eff.amplitudeX = amp * 40f;
        eff.amplitudeY = amp * 40f;
        eff.speed = firstNum(eff.params, 8f, "speed");
        warnOnce("approx:shake", "shake 特效按正弦位移近似实现");
    }

    private void configurePulse(Effect eff) {
        eff.amplitudeY = firstNum(eff.params, 0.05f, "strength", "amplitude", "amount");
        eff.speed = firstNum(eff.params, 2f, "speed");
        warnOnce("approx:pulse", "pulse 特效按缩放振荡近似实现");
    }

    /**
     * Derives the blur radius from the effect definition instead of a fixed guess:
     * blur = downsample(fbo.scale, usually 4) -> gaussian_x/y at that resolution with
     * KERNEL taps (13/7/3 => radius 6/3/1 px at fbo res) and instance "scale" (default 1,1).
     * Result is in design px and clamped later to 5% of the design width.
     */
    private void configureBlur(Effect eff) {
        int fboScale = 4;
        int gaussianPasses = 0;
        try {
            for (Object fo : Json.list(eff.def, "fbos")) {
                Map<String, Object> fb = Json.asObj(fo);
                int sc = Json.integer(fb, "scale", 0);
                if (sc > fboScale) fboScale = sc;
            }
            for (Object po : Json.list(eff.def, "passes")) {
                Map<String, Object> p = Json.asObj(po);
                String mat = Json.str(p, "material", "").toLowerCase(java.util.Locale.US);
                if (mat.contains("gaussian")) gaussianPasses++;
            }
        } catch (RuntimeException ignore) { }
        int kernel = eff.combos.containsKey("KERNEL") ? eff.combos.get("KERNEL").intValue() : 0;
        float[] sc = firstVec(eff.params, new float[] { 1f, 1f }, "scale");
        float sx = Math.abs(sc[0]);
        float sy = sc.length > 1 ? Math.abs(sc[1]) : sx;
        if (sx <= 0.001f) sx = 1f;
        if (sy <= 0.001f) sy = 1f;
        int taps = kernel <= 0 ? 6 : (kernel == 1 ? 3 : 1);
        float radius = fboScale * taps * (float) Math.sqrt((sx * sx + sy * sy) * 0.5);
        // The x/y gaussian pair widens the effective kernel slightly more than one axis alone.
        if (gaussianPasses > 1) radius *= 1.05f;
        if (radius <= 0.5f || Float.isNaN(radius)) radius = 20f;
        eff.blurPx = radius;
        float[] cc = firstVec(eff.params, null, "compositecolor");
        if (cc != null && cc.length >= 3) {
            eff.tintR = cc[0];
            eff.tintG = cc[1];
            eff.tintB = cc[2];
        }
        warnOnce("approx:blur", "blur 半径由 effect.json fbos/KERNEL/实例 scale 推导（整层高斯近似，combine mask 忽略）");
    }

    private void configureFoliage(Effect eff) {
        float amp = firstNum(eff.params, 30f, "strength", "amplitude", "amount", "swayamount", "sway");
        if (amp > 0f && amp <= 2f) amp *= 60f; // UI fractions -> design px
        eff.amplitudeX = amp;
        eff.amplitudeY = amp * 0.35f;
        eff.speed = firstNum(eff.params, 1.5f, "speed", "frequency", "windspeed", "windstrength");
        eff.phase = 0f;
        warnOnce("approx:foliage", "foliage/sway/wind 类特效按正弦位移近似实现");
    }

    private void configureCloud(Effect eff) {
        float sx = firstNum(eff.params, 0.02f, "speedx", "speed_x");
        float sy = firstNum(eff.params, 0f, "speedy", "speed_y");
        Object sp = eff.params.get("speed");
        if (sp instanceof String) {
            float[] v = Json.vec((String) sp, null);
            if (v != null && v.length > 0) {
                sx = v[0];
                if (v.length > 1) sy = v[1];
            }
        } else if (sp instanceof Number) {
            sx = ((Number) sp).floatValue();
        }
        eff.scrollSpeedX = sx;
        eff.scrollSpeedY = sy;
        eff.amplitudeY = firstNum(eff.params, 8f, "bob", "amplitude", "strength");
        eff.speed = firstNum(eff.params, 0.5f, "bobspeed");
        warnOnce("approx:cloud", "cloudmotion 类特效按匀速漂移 + 轻微上下浮动近似实现");
    }

    private void bakeEffects(Layer layer) {
        layer.baseAlpha = layer.alpha;
        layer.baseTint = layer.tint;
        layer.blurPx = 0f;
        for (Effect eff : layer.effects) {
            switch (eff.type) {
                case Effect.OPACITY:
                    layer.baseAlpha *= eff.alphaFactor;
                    break;
                case Effect.TINT:
                    layer.baseTint = mulColor(layer.baseTint, eff.tintR, eff.tintG, eff.tintB);
                    break;
                case Effect.BLUR:
                    layer.baseTint = mulColor(layer.baseTint, eff.tintR, eff.tintG, eff.tintB);
                    // stacked blur passes add in quadrature (convolution of gaussians)
                    layer.blurPx = (float) Math.sqrt((double) layer.blurPx * layer.blurPx
                            + (double) eff.blurPx * eff.blurPx);
                    break;
                default:
                    break;
            }
        }
        layer.baseAlpha = clamp01(layer.baseAlpha);
        float cap = width * 0.05f;
        if (layer.blurPx > cap) layer.blurPx = cap;
    }

    // ------------------------------------------------------------ pkg reading

    private static String readText(Pkg pkg, String path) {
        if (pkg == null || path == null) return null;
        try {
            Pkg.Entry e = pkg.find(path);
            if (e != null) return pkg.readText(path);
        } catch (Exception ignore) { }
        try {
            int slash = path.lastIndexOf('/');
            String suffix = slash >= 0 ? path.substring(slash) : "/" + path;
            Pkg.Entry e = pkg.findSuffix(suffix);
            if (e != null) return pkg.readText(e.path);
        } catch (Exception ignore) { }
        return null;
    }

    private String resolveTex(String name) {
        if (name == null || name.isEmpty() || "null".equals(name)) return null;
        String p = name;
        if (!p.endsWith(".tex")) p = p + ".tex";
        if (!p.startsWith("materials/")) p = "materials/" + p;
        try {
            if (pkg.find(p) != null) return p;
        } catch (Exception ignore) { }
        try {
            int slash = p.lastIndexOf('/');
            Pkg.Entry e = pkg.findSuffix(p.substring(slash));
            if (e != null) return e.path;
        } catch (Exception ignore) { }
        return null;
    }

    private String resolveFont(String font) {
        if (font == null || font.isEmpty()) return "";
        try {
            if (pkg.find(font) != null) return font;
        } catch (Exception ignore) { }
        try {
            Pkg.Entry e = pkg.findSuffix("/" + font);
            if (e != null) return e.path;
        } catch (Exception ignore) { }
        return "";
    }

    private void addTexture(String path) {
        if (path != null) textureSet.add(path);
    }

    private static String firstTexture(Material.Pass pass) {
        for (String t : pass.textures) {
            if (t != null && !t.isEmpty() && !"null".equals(t)) return t;
        }
        return null;
    }

    // ------------------------------------------------------------------ audio

    private void collectSound(Map<String, Object> o) {
        List<String> sounds = Json.strList(o, "sound");
        String path = null;
        for (String s : sounds) {
            if (s != null && !s.isEmpty()) {
                path = s;
                break;
            }
        }
        if (path == null) return;
        String value = null;
        Map<String, Object> volume = Json.obj(o, "volume");
        String script = Json.str(volume, "script", null);
        if (script != null) {
            Matcher m = THIS_VALUE.matcher(script);
            if (m.find()) value = m.group(1);
        }
        String name = Json.str(o, "name", "");
        if (value != null && !soundByValue.containsKey(value)) soundByValue.put(value, path);
        soundByName.put(normalize(name), path);
    }

    private void resolveMusic() {
        if (project == null || project.musicOptions.isEmpty()) {
            musicValue = project == null ? null : project.musicValue;
            musicSound = musicValue == null ? null : soundByValue.get(musicValue);
            return;
        }
        int idx = Project.indexOf(project.musicOptions, project.musicValue);
        if (idx < 0) idx = 0;
        musicValue = project.musicOptions.get(idx).value;
        musicLabel = project.musicOptions.get(idx).label;
        musicSound = soundByValue.get(musicValue);
        if (musicSound == null) {
            String want = normalize(musicLabel);
            musicSound = soundByName.get(want);
            if (musicSound == null) {
                for (Map.Entry<String, String> e : soundByName.entrySet()) {
                    String key = e.getKey();
                    if (key.startsWith(want) || want.startsWith(key)) {
                        musicSound = e.getValue();
                        break;
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ utils

    private void warnOnce(String key, String message) {
        if (warningKeys.add(key)) warnings.add(message);
    }

    private static String normalize(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        String up = s.toUpperCase();
        for (int i = 0; i < up.length(); i++) {
            char c = up.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) b.append(c);
        }
        return b.toString();
    }

    private static boolean comboOn(Effect eff, String name) {
        Integer v = eff.combos.get(name);
        return v != null && v.intValue() != 0;
    }

    private static int wrap(int v, int mod) {
        if (mod <= 0) return v;
        int r = v % mod;
        if (r < 0) r += mod;
        return r;
    }

    private static int to255(float v) {
        int i = (int) (v * 255f + 0.5f);
        return i < 0 ? 0 : (i > 255 ? 255 : i);
    }

    private static float clamp01(float v) {
        return v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    private static int mulColor(int argb, float r, float g, float b) {
        int a = (argb >>> 24) & 0xFF;
        int cr = (argb >> 16) & 0xFF;
        int cg = (argb >> 8) & 0xFF;
        int cb = argb & 0xFF;
        return (a << 24) | (to255(cr / 255f * r) << 16) | (to255(cg / 255f * g) << 8) | to255(cb / 255f * b);
    }

    private static float num(Map<String, Object> p, String key, float def) {
        Object v = p.get(key);
        if (v instanceof Number) return ((Number) v).floatValue();
        if (v instanceof String) {
            try { return Float.parseFloat(((String) v).trim()); } catch (NumberFormatException ignore) { }
        }
        return def;
    }

    private static float firstNum(Map<String, Object> p, float def, String... keys) {
        for (String k : keys) {
            if (p.containsKey(k)) return num(p, k, def);
        }
        return def;
    }

    private static float[] firstVec(Map<String, Object> p, float[] def, String... keys) {
        for (String k : keys) {
            Object v = p.get(k);
            if (v instanceof String) {
                float[] f = Json.vec((String) v, null);
                if (f != null) return f;
            }
        }
        return def;
    }
}
