package com.we.pkg.desk.preview;

import com.we.pkg.core.Pkg;
import com.we.pkg.scene.FramePlan;
import com.we.pkg.scene.Renderer;
import com.we.pkg.scene.TexSource;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;
import java.util.Locale;
import javax.imageio.ImageIO;

/**
 * Desk preview / fidelity harness for WE scene packages.
 *
 *   PreviewMain <scene.pkg | extractedDir> [project.json] [options]
 *
 *   --t 0,2.5,5         render PNG snapshots at the given times (default: render a video)
 *   --fps 30            video frame rate (default 30)
 *   --seconds 8         video duration (default 8)
 *   --action 1          project.json action value (default: project.json default)
 *   --size 1280x720     output size (equals the design size when omitted)
 *   --width / --height  output size components
 *   --out /tmp/scenetest
 *   --no-audio          do not mux the selected music track
 *   --frames N          limit the number of video frames (debug)
 */
public final class PreviewMain {
    public static void main(String[] args) throws Exception {
        System.setProperty("java.awt.headless", "true");
        if (args.length == 0) {
            usage();
            return;
        }
        String target = args[0];
        String projectJson = null;
        double[] snapshots = null;
        double fps = 30;
        double seconds = 8;
        String action = null;
        int outW = 0, outH = 0;
        String outDir = "/tmp/scenetest";
        boolean audio = true;
        boolean dump = false;
        double loops = 0;
        java.util.Map<String, String> userProps = new java.util.LinkedHashMap<String, String>();
        String waveGrid = null;
        int maxFrames = Integer.MAX_VALUE;

        for (int i = 1; i < args.length; i++) {
            String a = args[i];
            if ("--t".equals(a)) {
                snapshots = parseTimes(args[++i]);
            } else if ("--fps".equals(a)) {
                fps = Double.parseDouble(args[++i]);
            } else if ("--seconds".equals(a)) {
                seconds = Double.parseDouble(args[++i]);
            } else if ("--action".equals(a)) {
                action = args[++i];
            } else if ("--size".equals(a)) {
                String[] wh = args[++i].toLowerCase(Locale.US).split("x");
                outW = Integer.parseInt(wh[0]);
                outH = Integer.parseInt(wh[1]);
            } else if ("--width".equals(a)) {
                outW = Integer.parseInt(args[++i]);
            } else if ("--height".equals(a)) {
                outH = Integer.parseInt(args[++i]);
            } else if ("--out".equals(a)) {
                outDir = args[++i];
            } else if ("--no-audio".equals(a)) {
                audio = false;
            } else if ("--frames".equals(a)) {
                maxFrames = Integer.parseInt(args[++i]);
            } else if ("--dump".equals(a)) {
                dump = true;
            } else if ("--loops".equals(a)) {
                loops = Double.parseDouble(args[++i]);
            } else if ("--props".equals(a)) {
                parseProps(args[++i], userProps);
            } else if ("--wavegrid".equals(a)) {
                waveGrid = args[++i];
            } else if ("--help".equals(a) || "-h".equals(a)) {
                usage();
                return;
            } else if (!a.startsWith("--")) {
                projectJson = new String(Files.readAllBytes(new File(a).toPath()), StandardCharsets.UTF_8);
            } else {
                System.err.println("unknown option: " + a);
                usage();
                return;
            }
        }

        File outDirFile = new File(outDir);
        if (!outDirFile.isDirectory() && !outDirFile.mkdirs()) throw new IOException("cannot create " + outDir);

        File targetFile = new File(target);
        Pkg pkg = targetFile.isDirectory() ? new DirPkg(targetFile) : Pkg.open(targetFile);
        Assets assets = new Assets(pkg);
        TexSource texSource = assets.texSource();
        FrameSource frames = assets.frameSource();

        if (projectJson == null && !targetFile.isDirectory()) {
            // WE workshop packages keep project.json next to scene.pkg (not inside it)
            File sibling = new File(targetFile.getParentFile(), "project.json");
            if (sibling.isFile()) {
                projectJson = new String(Files.readAllBytes(sibling.toPath()), StandardCharsets.UTF_8);
            }
        }
        if (projectJson == null) {
            try {
                projectJson = pkg.readText("project.json");
            } catch (Exception ignore) {
                projectJson = null;
            }
        }

        if (waveGrid != null) {
            String[] wh = waveGrid.toLowerCase(Locale.US).split("x");
            if (wh.length == 2) com.we.pkg.scene.Wave.setGridSize(Integer.parseInt(wh[0].trim()), Integer.parseInt(wh[1].trim()));
        }
        Renderer renderer = Renderer.load(pkg, projectJson, action,
                userProps.isEmpty() ? null : userProps, texSource);
        if (outW <= 0 || outH <= 0) {
            outW = renderer.width();
            outH = renderer.height();
        }
        double duration = seconds;
        if (loops > 0 && renderer.loopSeconds() > 0) duration = renderer.loopSeconds() * loops;

        StringBuilder report = new StringBuilder();
        report.append("scene: ").append(target).append('\n');
        report.append(String.format(Locale.US, "design: %dx%d  loop: %.3fs  layers: %d  actions: %d  wanted duration: %.3fs%n",
                renderer.width(), renderer.height(), renderer.loopSeconds(), renderer.layerCount(), renderer.actionCount(), duration));
        report.append(renderer.cameraSummary()).append('\n');
        report.append("wave grid: ").append(com.we.pkg.scene.Wave.gridCols()).append('x').append(com.we.pkg.scene.Wave.gridRows()).append('\n');
        report.append("action: ").append(renderer.action()).append('\n');
        for (int i = 0; i < renderer.actionCount(); i++) {
            report.append("  action").append(i + 1).append(": ")
                    .append(renderer.actionName(i)).append(" (value=").append(renderer.actionValueAt(i + 1)).append(")\n");
        }
        if (!renderer.providedProperties().isEmpty()) {
            report.append("userProps: ").append(renderer.providedProperties()).append('\n');
        }
        report.append("property values: ").append(renderer.propertyValues()).append('\n');
        report.append("music: ").append(renderer.selectedMusicLabel())
                .append(" -> ").append(renderer.musicSoundPath()).append('\n');
        report.append("textures: ").append(renderer.texturePaths().size()).append('\n');
        for (String t : renderer.texturePaths()) report.append("  ").append(t).append('\n');
        report.append("layers (design px / frames / loop):\n");
        for (String ls : renderer.layerSummary()) report.append("  ").append(ls).append('\n');
        report.append("warnings (").append(renderer.warnings().size()).append("):\n");
        for (String w : renderer.warnings()) report.append("  - ").append(w).append('\n');

        SceneCanvas canvas = new SceneCanvas(frames, renderer.width(), renderer.height(), outW, outH);
        FramePlan plan = new FramePlan();
        plan.ops = new ArrayList<com.we.pkg.scene.DrawOp>();
        String safeAction = safe(renderer.action());
        String propTag = "";
        if (!renderer.providedProperties().isEmpty()) {
            StringBuilder pb = new StringBuilder("_p");
            for (java.util.Map.Entry<String, String> e : renderer.providedProperties().entrySet()) {
                pb.append(safe(e.getKey())).append('-').append(safe(e.getValue())).append('_');
                if (pb.length() > 32) break;
            }
            propTag = pb.toString();
        }
        String base = "scene_a" + safeAction + "_" + outW + "x" + outH + propTag;

        if (snapshots != null) {
            // warm up plan/mesh JIT so the reported per-frame plan time is steady-state
            for (int warm = 0; warm < 3; warm++) {
                for (double tw : snapshots) renderer.plan(tw, plan);
            }
            long totalNs = 0, totalPlanNs = 0;
            for (double t : snapshots) {
                long p0 = System.nanoTime();
                renderer.plan(t, plan);
                long planNs = System.nanoTime() - p0;
                long t0 = System.nanoTime();
                BufferedImage img = canvas.render(plan);
                long ns = System.nanoTime() - t0;
                totalNs += ns;
                totalPlanNs += planNs;
                String name = base + "_t" + String.format(Locale.US, "%.3f", t) + ".png";
                File png = new File(outDirFile, name);
                ImageIO.write(img, "png", png);
                System.out.println(String.format(Locale.US, "t=%.3fs ops=%d plan=%.3fms render=%.1fms -> %s",
                        t, plan.ops.size(), planNs / 1e6, ns / 1e6, png.getPath()));
                report.append(String.format(Locale.US, "snapshot t=%.3f plan=%.3fms render=%.1fms -> %s%n",
                        t, planNs / 1e6, ns / 1e6, png.getPath()));
                StringBuilder opsDump = new StringBuilder();
                for (int oi = 0; oi < plan.ops.size(); oi++) {
                    com.we.pkg.scene.DrawOp op = plan.ops.get(oi);
                    String line;
                    if (op.text != null) {
                        float outScale = (float) outW / renderer.width();
                        line = String.format(Locale.US, "  op%d TEXT \"%s\" font='%s' size=%.1f color=%08x align=%d box=%.1fx%.1f rect=(%.2f,%.2f %.2fx%.2f) a=%.2f",
                                oi, op.text, op.fontPath, op.fontSize, op.textColor, op.textAlign, op.w, op.h,
                                op.m[2] * outScale, op.m[5] * outScale, op.w * outScale, op.h * outScale, op.alpha);
                    } else {
                        String meshInfo = "no";
                        if (op.mesh != null && op.meshCols > 0) {
                            float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
                            for (int k = 0; k + 1 < op.mesh.length; k += 2) {
                                minX = Math.min(minX, op.mesh[k]);
                                maxX = Math.max(maxX, op.mesh[k]);
                                minY = Math.min(minY, op.mesh[k + 1]);
                                maxY = Math.max(maxY, op.mesh[k + 1]);
                            }
                            float maxDev = 0f;
                            for (int j = 0; j <= op.meshRows; j++) {
                                float yy = (float) j / op.meshRows * op.h;
                                for (int i2 = 0; i2 <= op.meshCols; i2++) {
                                    float xx = (float) i2 / op.meshCols * op.w;
                                    int vi = (j * (op.meshCols + 1) + i2) * 2;
                                    float bx = op.m[0] * xx + op.m[1] * yy + op.m[2];
                                    float by = op.m[3] * xx + op.m[4] * yy + op.m[5];
                                    maxDev = Math.max(maxDev, (float) Math.hypot(op.mesh[vi] - bx, op.mesh[vi + 1] - by));
                                }
                            }
                            meshInfo = String.format(Locale.US, "%dx%d bbox=[%.1f,%.1f]-[%.1f,%.1f] maxDev=%.2f",
                                    op.meshCols, op.meshRows, minX, minY, maxX, maxY, maxDev);
                        }
                        float outScale = (float) outW / renderer.width();
                        line = String.format(Locale.US, "  op%d %s page=%d src=%d,%d %dx%d box=%.1fx%.1f rect=(%.2f,%.2f %.2fx%.2f) mesh=%s blur=%.1f a=%.2f tint=%08x blend=%d",
                                oi, op.texPath, op.srcPage, op.srcX, op.srcY, op.srcW, op.srcH, op.w, op.h,
                                op.m[2] * outScale, op.m[5] * outScale, op.w * outScale, op.h * outScale,
                                meshInfo, op.blurPx, op.alpha, op.tint, op.blendMode);
                    }
                    opsDump.append(line).append('\n');
                    if (dump) System.out.println(line);
                }
                report.append(opsDump);
            }
            report.append(String.format(Locale.US, "snapshot avg: plan %.3f ms, render %.1f ms%n",
                    totalPlanNs / 1e6 / Math.max(1, snapshots.length), totalNs / 1e6 / Math.max(1, snapshots.length)));
        } else {
            int total = (int) Math.round(duration * fps);
            if (maxFrames < total) total = maxFrames;
            if (total < 1) total = 1;
            String audioPath = null;
            if (audio && renderer.musicSoundPath() != null) {
                try {
                    byte[] sound = pkg.read(renderer.musicSoundPath());
                    String name = renderer.musicSoundPath();
                    int slash = name.lastIndexOf('/');
                    if (slash >= 0) name = name.substring(slash + 1);
                    File af = new File(outDirFile, "music_" + safe(name));
                    Files.write(af.toPath(), sound);
                    audioPath = af.getPath();
                    report.append("audio: ").append(audioPath).append('\n');
                } catch (Exception ex) {
                    System.out.println("[preview warn] 音频提取失败: " + ex.getMessage());
                    report.append("audio: FAILED ").append(ex.getMessage()).append('\n');
                }
            }
            File mp4 = new File(outDirFile, base + "_" + (int) Math.round(fps) + "fps.mp4");
            File log = new File(outDirFile, "ffmpeg.log");
            encodeVideo(canvas, renderer, plan, total, fps, outW, outH, mp4, log, audioPath, report);
            report.append("mp4: ").append(mp4.getPath()).append('\n');
            System.out.println("ffprobe:");
            String probe = run(Arrays.asList("ffprobe", "-v", "error", "-show_entries",
                    "format=duration,size:stream=codec_name,width,height,nb_frames", "-of", "default=nw=1", mp4.getPath()), null);
            System.out.println(probe);
            report.append("ffprobe:\n").append(probe).append('\n');
        }

        long peak = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            MemoryUsage u = pool.getPeakUsage();
            if (u != null) peak += u.getUsed();
        }
        String mem = String.format(Locale.US, "heap: max %.0f MB, peak used %.0f MB (Xmx untouched)", Runtime.getRuntime().maxMemory() / 1048576.0, peak / 1048576.0);
        System.out.println(mem);
        report.append(mem).append('\n');

        File reportFile = new File(outDirFile, "scene_report.txt");
        Files.write(reportFile.toPath(), report.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("report -> " + reportFile.getPath());
        frames.close();
        pkg.close();
        canvas.dispose();
    }

    private static void encodeVideo(SceneCanvas canvas, Renderer renderer, FramePlan plan, int total, double fps,
                                    int outW, int outH, File mp4, File log, String audioPath, StringBuilder report) throws Exception {
        List<String> cmd = new ArrayList<String>();
        cmd.add("ffmpeg");
        cmd.add("-y");
        cmd.add("-loglevel");
        cmd.add("error");
        cmd.add("-f");
        cmd.add("rawvideo");
        cmd.add("-pix_fmt");
        cmd.add("rgb24");
        cmd.add("-s");
        cmd.add(outW + "x" + outH);
        cmd.add("-r");
        cmd.add(String.format(Locale.US, "%.6f", fps));
        cmd.add("-i");
        cmd.add("-");
        boolean withAudio = audioPath != null;
        if (withAudio) {
            cmd.add("-i");
            cmd.add(audioPath);
        }
        cmd.add("-map");
        cmd.add("0:v");
        if (withAudio) {
            cmd.add("-map");
            cmd.add("1:a");
            cmd.add("-c:a");
            cmd.add("aac");
            cmd.add("-b:a");
            cmd.add("128k");
        }
        cmd.add("-c:v");
        cmd.add("libx264");
        cmd.add("-preset");
        cmd.add("veryfast");
        cmd.add("-crf");
        cmd.add("20");
        cmd.add("-pix_fmt");
        cmd.add("yuv420p");
        if (withAudio) cmd.add("-shortest");
        cmd.add(mp4.getPath());

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.to(log));
        Process proc = pb.start();
        OutputStream stdin = new BufferedOutputStream(proc.getOutputStream(), 1 << 20);
        byte[] rgb = new byte[outW * outH * 3];
        long[] times = new long[total];
        long planTotal = 0;
        long startAll = System.nanoTime();
        for (int i = 0; i < total; i++) {
            double t = i / fps;
            long p0 = System.nanoTime();
            renderer.plan(t, plan);
            planTotal += System.nanoTime() - p0;
            long t0 = System.nanoTime();
            BufferedImage img = canvas.render(plan);
            long ns = System.nanoTime() - t0;
            times[i] = ns;
            toRgb(img, rgb);
            stdin.write(rgb);
            if (i < 3 || i % 30 == 0 || i == total - 1) {
                System.out.println(String.format(Locale.US, "frame %d/%d t=%.3fs %.1f ms", i + 1, total, t, ns / 1e6));
            }
        }
        stdin.close();
        int code = proc.waitFor();
        long allNs = System.nanoTime() - startAll;
        if (code != 0) {
            throw new IOException("ffmpeg failed (" + code + "), see " + log.getPath());
        }
        long min = Long.MAX_VALUE, max = 0, sum = 0;
        for (long v : times) {
            min = Math.min(min, v);
            max = Math.max(max, v);
            sum += v;
        }
        double avg = sum / 1e6 / times.length;
        double planAvg = planTotal / 1e6 / times.length;
        System.out.println(String.format(Locale.US, "render: %d frames, plan avg %.3f ms, java2d min %.1f ms, avg %.1f ms, max %.1f ms, wall %.1fs",
                total, planAvg, min / 1e6, avg, max / 1e6, allNs / 1e9));
        report.append(String.format(Locale.US, "render: %d frames @%sfps, plan avg %.3fms, java2d min %.1fms avg %.1fms max %.1fms wall %.1fs%n",
                total, fps, planAvg, min / 1e6, avg, max / 1e6, allNs / 1e9));
    }

    private static void toRgb(BufferedImage img, byte[] out) {
        int w = img.getWidth(), h = img.getHeight();
        int[] px;
        if (img.getType() == BufferedImage.TYPE_INT_ARGB) {
            px = ((DataBufferInt) img.getRaster().getDataBuffer()).getData();
        } else {
            px = img.getRGB(0, 0, w, h, null, 0, w);
        }
        int k = 0;
        for (int i = 0; i < w * h; i++) {
            int c = px[i];
            out[k++] = (byte) (c >> 16);
            out[k++] = (byte) (c >> 8);
            out[k++] = (byte) c;
        }
    }

    private static String run(List<String> cmd, File log) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.redirectErrorStream(true);
        if (log != null) pb.redirectOutput(ProcessBuilder.Redirect.to(log));
        Process p = pb.start();
        java.io.InputStream in = p.getInputStream();
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        p.waitFor();
        return new String(bo.toByteArray(), StandardCharsets.UTF_8);
    }

    private static double[] parseTimes(String s) {
        String[] parts = s.split(",");
        double[] out = new double[parts.length];
        for (int i = 0; i < parts.length; i++) out[i] = Double.parseDouble(parts[i].trim());
        return out;
    }

    private static void parseProps(String spec, java.util.Map<String, String> out) {
        for (String part : spec.split(",")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            out.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
        }
    }

    private static String safe(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '.' ? c : '_');
        }
        return b.toString();
    }

    private static void usage() {
        System.out.println("usage: PreviewMain <scene.pkg|extractedDir> [project.json] [--t 0,2.5,5] [--fps 30 --seconds 8]");
        System.out.println("                   [--action 1] [--props k=v,k2=v2] [--loops 2] [--size 1280x720] [--out /tmp/scenetest]");
        System.out.println("                   [--no-audio] [--frames N] [--dump] [--wavegrid 96x24]");
    }
}