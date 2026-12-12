package com.we.pkg.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import com.we.pkg.core.Pkg;
import com.we.pkg.draw.BitmapCache;
import com.we.pkg.meta.Mp4Meta;
import com.we.pkg.draw.PlanDrawer;
import com.we.pkg.encode.AacSource;
import com.we.pkg.encode.VideoEncoder;
import com.we.pkg.scene.DrawOp;
import com.we.pkg.scene.FramePlan;
import com.we.pkg.scene.Renderer;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Renders a scene wallpaper package to MP4. */
public final class ExportJob {
    private static String fmt(long ms) {
        if (ms <= 0) return "—";
        long sec = ms / 1000;
        if (sec < 60) return sec + "s";
        return (sec / 60) + "m" + (sec % 60) + "s";
    }

    public interface Callback {
        void log(String line);
        void progress(int pct);
        default void detail(String line) { }
        boolean stopped();
    }

    public static final class Options {
        public int fps = 30;
        public int outW = 0;
        public int outH = 0;
        public int loops = 2;
        public boolean audio = true;
        public int bitrateMbps = 0;
        /** null = export every action concatenated; otherwise only this project.json action value. */
        public String actionValue;
        /** project.json 功能键 values; renderer uses them for visible.user conditions. */
        public java.util.Map<String, String> userProps;
        /** skip text layers (clock/date/time) when true. */
        public boolean hideText;
        /** MP4 metadata (title/author/comment + Android OS marker). */
        public String metaTitle, metaAuthor, metaComment;
        public boolean metaClearAndroid = true;
        public String metaOsVersion;
    }

    /** Label of the project.json music option currently selected (or first), null if none. */
    public static String musicName(Pkg pkg, String projectJson) {
        try {
            String proj = projectJson != null ? projectJson : pkg.readText("project.json");
            if (proj == null) return null;
            org.json.JSONObject j = new org.json.JSONObject(proj);
            org.json.JSONObject g = j.optJSONObject("general");
            org.json.JSONObject props = g == null ? null : g.optJSONObject("properties");
            org.json.JSONObject music = props == null ? null : props.optJSONObject("music");
            if (music == null) return null;
            String value = music.optString("value", "");
            org.json.JSONArray opts = music.optJSONArray("options");
            if (opts == null || opts.length() == 0) return null;
            for (int i = 0; i < opts.length(); i++) {
                org.json.JSONObject o = opts.optJSONObject(i);
                if (o != null && o.optString("value").equals(value)) return o.optString("label");
            }
            return opts.optJSONObject(0).optString("label");
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** project.json action options as {value,label} pairs (may be empty when the project has no action property). */
    public static List<String[]> actionOptions(Pkg pkg, String projectJson) {
        List<String[]> out = new ArrayList<>();
        try {
            String proj = projectJson != null ? projectJson : pkg.readText("project.json");
            if (proj == null) return out;
            org.json.JSONObject j = new org.json.JSONObject(proj);
            org.json.JSONObject g = j.optJSONObject("general");
            org.json.JSONObject props = g == null ? null : g.optJSONObject("properties");
            org.json.JSONObject action = props == null ? null : props.optJSONObject("action");
            if (action == null) return out;
            org.json.JSONArray opts = action.optJSONArray("options");
            if (opts == null) return out;
            for (int i = 0; i < opts.length(); i++) {
                org.json.JSONObject o = opts.optJSONObject(i);
                if (o == null) continue;
                String value = o.optString("value", String.valueOf(i + 1));
                String label = o.optString("label", value);
                out.add(new String[]{value, label});
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** Loads a renderer, passing user properties when the renderer supports it (falls back gracefully). */
    public static Renderer loadRenderer(Pkg pkg, String projectJson, String action, java.util.Map<String, String> props) throws IOException {
        if (props != null && !props.isEmpty()) {
            try {
                java.lang.reflect.Method m = Renderer.class.getMethod("load", Pkg.class, String.class, String.class, java.util.Map.class);
                return (Renderer) m.invoke(null, pkg, projectJson, action, props);
            } catch (NoSuchMethodException ignored) {
            } catch (java.lang.reflect.InvocationTargetException ite) {
                Throwable cause = ite.getCause();
                if (cause instanceof IOException) throw (IOException) cause;
                throw new IOException(cause == null ? ite : cause);
            } catch (Throwable ignored) { }
        }
        return Renderer.load(pkg, projectJson, action);
    }

    public static File run(Context ctx, Pkg pkg, String projectJson, Options opt, Callback cb) throws Exception {
        Renderer probe = loadRenderer(pkg, projectJson, null, opt.userProps);
        int actionCount = Math.max(1, probe.actionCount());
        int designW = probe.width(), designH = probe.height();
        List<Renderer> actions = new ArrayList<>();
        if (opt.actionValue != null) {
            actions.add(loadRenderer(pkg, projectJson, opt.actionValue, opt.userProps));
        } else {
            for (int i = 1; i <= actionCount; i++) {
                String v = probe.actionValueAt(i);
                actions.add(v == null ? probe : loadRenderer(pkg, projectJson, v, opt.userProps));
            }
        }
        int outW = opt.outW > 0 ? opt.outW : designW;
        int outH = opt.outH > 0 ? opt.outH : designH;
        outW &= ~1;
        outH &= ~1;
        float scale = outW / (float) designW;

        int fps = opt.fps;
        if (!VideoEncoder.supportsSizeRate(outW, outH, fps)) {
            cb.log("注意：编码器未报告支持 " + outW + "x" + outH + " @ " + fps + "fps，仍按原参数尝试");
        }

        int frames = 0;
        for (Renderer r : actions) frames += Math.max(1, (int) Math.round(r.loopSeconds() * opt.loops * fps));
        cb.log("画布 " + outW + "x" + outH + " · " + (opt.actionValue != null ? "仅动作「" + opt.actionValue + "」" : "全部 " + actionCount + " 个动作")
                + " · 总帧 " + frames + " · " + fps + "fps");

        long bitrate = opt.bitrateMbps > 0 ? opt.bitrateMbps * 1_000_000L
                : Math.max(4_000_000L, Math.min(40_000_000L, (long) outW * outH * 4L));
        int totalUs = (int) (frames * 1_000_000L / fps);

        // 1) 先做音频：和旧版壁纸包工具一致——音频的 MediaCodec 全部释放后，再开视频编码器，
        //    避免“视频编码器已启动时再创建音频解码/编码器”在部分机型上抢 codec 资源导致卡死。
        AacSource audio = null;
        if (opt.audio) {
            try {
                cb.progress(1);
                cb.detail("准备音频（" + (totalUs / 1000000.0) + "s）…");
                cb.log("准备音轨（只解到视频长度 " + (totalUs / 1000000.0) + "s，再重编 AAC）…");
                long t0 = System.currentTimeMillis();
                audio = AacSource.prepare(ctx.getCacheDir(), pkg, projectJson, totalUs, cb::stopped);
                if (audio != null && audio.format != null) {
                    cb.log("音轨 " + audio.description + " · " + audio.samples.size() + " 包 · "
                            + (System.currentTimeMillis() - t0) / 1000.0 + "s");
                } else {
                    cb.log("包里没有可用音乐，仅导出视频");
                }
            } catch (Throwable t) {
                cb.log("音频失败，忽略音轨: " + t);
            }
        }

        // 2) 再开视频编码器（此时音频 codec 已全部释放）
        cb.progress(2);
        cb.detail("创建编码器 " + outW + "x" + outH + " @ " + fps + "fps…");
        cb.log("创建编码器 " + outW + "x" + outH + " @ " + fps + "fps…");
        File tmp = Out.cache(ctx, "export_" + fps + "_" + outW + "x" + outH + ".mp4");
        if (tmp.exists() && !tmp.delete()) cb.log("旧临时文件删除失败，将覆盖");
        VideoEncoder enc = new VideoEncoder(outW, outH, fps, (int) bitrate, tmp);
        cb.log("编码器就绪 · " + (bitrate / 1000000) + " Mbps");
        if (audio != null && audio.format != null) {
            enc.setAudioFormat(audio.format);
            for (int i = 0; i < audio.samples.size(); i++) {
                enc.queueAudio(audio.samples.get(i), audio.ptsUs.get(i));
            }
            cb.log("音轨已排队");
        }

        Bitmap frame = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(frame);
        long budgetMb = 220;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                int memClassMb = am.getLargeMemoryClass();
                budgetMb = Math.max(96, Math.min(384, memClassMb * 2 / 3));
                if (outW * outH >= 3840 * 2160) budgetMb = Math.min(budgetMb, 160);
            }
        } catch (Throwable ignored) { }
        long budget = budgetMb * 1024L * 1024L;
        cb.log("位图缓存 " + budgetMb + "MB · 开始渲染");
        BitmapCache cache = new BitmapCache(pkg, budget);
        PlanDrawer drawer = new PlanDrawer(pkg, cache);
        drawer.setHideText(opt.hideText);
        FramePlan plan = new FramePlan();
        int[] pixels = new int[outW * outH];
        long frameIdx = 0;
        long startedAt = System.currentTimeMillis();
        double avgFrameMs = 0;
        long lastFrameAt = startedAt;
        boolean completed = false;
        try {
            for (int ai = 0; ai < actions.size(); ai++) {
                Renderer r = actions.get(ai);
                int n = Math.max(1, (int) Math.round(r.loopSeconds() * opt.loops * fps));
                if (!r.warnings().isEmpty()) {
                    cb.log("动作 " + (ai + 1) + " 警告 " + r.warnings().size() + " 条（已跳过部分特效）");
                    int shown = 0;
                    for (String m : r.warnings()) {
                        cb.log("  " + m);
                        if (++shown >= 6) break;
                    }
                }
                long actionStart = System.currentTimeMillis();
                for (int i = 0; i < n; i++) {
                    if (cb.stopped()) throw new InterruptedException("用户停止");
                    r.plan((double) i / opt.fps, plan);
                    drawer.draw(canvas, plan, scale);
                    frame.getPixels(pixels, 0, outW, 0, 0, outW, outH);
                    enc.encode(pixels, frameIdx * 1_000_000L / fps);
                    frameIdx++;
                    long nowAt = System.currentTimeMillis();
                    long dt = nowAt - lastFrameAt;
                    lastFrameAt = nowAt;
                    if (frameIdx == 1) avgFrameMs = dt;
                    else avgFrameMs = avgFrameMs * 0.85 + dt * 0.15;
                    if (frameIdx % 5 == 0 || frameIdx == 1 || frameIdx >= frames) {
                        int pct = 2 + (int) (frameIdx * 98L / Math.max(1L, frames));
                        if (pct > 100) pct = 100;
                        long elapsed = nowAt - startedAt;
                        long eta = avgFrameMs > 0 ? (long) (avgFrameMs * (frames - frameIdx)) : 0;
                        double speed = avgFrameMs > 0 ? 1000.0 / avgFrameMs : 0;
                        cb.progress(pct);
                        cb.detail(pct + "% · 帧 " + frameIdx + "/" + frames
                                + " · 动作 " + (ai + 1) + "/" + actions.size()
                                + " · " + String.format(java.util.Locale.ROOT, "%.1f", speed) + " fps · 已用 "
                                + fmt(elapsed) + " · 剩余 " + fmt(eta));
                        if (frameIdx == 20) {
                            cb.log("预计总耗时约 " + fmt((long) (avgFrameMs * frames)) + "（按前 20 帧速度）");
                        }
                    }
                }
                cb.log("动作 " + (ai + 1) + " 完成 " + ((System.currentTimeMillis() - actionStart) / 1000.0) + "s · 累计 " + frameIdx + " 帧");
            }
            enc.finish();
            cb.progress(100);
            cb.detail("100% · 编码完成，正在写入元数据…");
            completed = true;
            try {
                Mp4Meta.Options mo = new Mp4Meta.Options();
                mo.clearAndroid = opt.metaClearAndroid;
                mo.osVersion = opt.metaOsVersion;
                mo.title = opt.metaTitle;
                mo.author = opt.metaAuthor;
                mo.comment = opt.metaComment;
                if (Mp4Meta.rewrite(tmp, mo)) {
                    cb.log("元数据已写入" + (opt.metaClearAndroid ? "（已清除 Android 标记）" : ""));
                } else {
                    cb.log("元数据写入失败，已保留原始文件");
                }
            } catch (Throwable t) {
                cb.log("元数据写入异常: " + t);
            }
        } catch (OutOfMemoryError oom) {
            throw new IllegalStateException("内存不足：这张壁纸的贴图太大。先试 1080p / 30fps / 循环 1x，或换更小的包", oom);
        } finally {
            cache.clear();
            if (!frame.isRecycled()) frame.recycle();
            if (!completed) {
                try { if (tmp.exists() && !tmp.delete()) tmp.deleteOnExit(); } catch (Throwable ignored) { }
            }
        }
        return tmp;
    }
}