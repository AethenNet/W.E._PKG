package com.we.pkg.app;

import android.app.ActivityManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;

import com.we.pkg.core.Pkg;
import com.we.pkg.core.Tex;
import com.we.pkg.draw.BitmapCache;
import com.we.pkg.draw.PlanDrawer;
import com.we.pkg.scene.FramePlan;
import com.we.pkg.scene.Renderer;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 素材提取任务：与 UI 解耦，任何后台线程都可同步调用（不要在 UI 线程跑）。
 * 输出全部经 {@link Out} 写入导出目录（默认 {@code Download/WE_pkg}，可用
 * {@link Out#setCustomTree} 换成自定义目录；默认路径无需存储权限）。
 *
 * <ul>
 *   <li>{@link #exportOriginalImages}：materials 下的 .tex 逐张解成 PNG → {@code <base>_原图/}</li>
 *   <li>{@link #exportCompositeImage}：场景 t=0 渲染一帧 → {@code <base>_合成_<w>x<h>.png}</li>
 *   <li>{@link #exportAllMedia}：包内 mp4/png/jpg 原样导出 → {@code <base>_媒体/}</li>
 * </ul>
 *
 * <p>失败处理：单个文件失败只记日志并继续，最后汇总成功/失败数；{@link Callback#stopped()} 为 true
 * 时尽快退出并返回已完成的数量。返回值 = 成功写出的文件数。</p>
 *
 * <p>内存：一张 4K 贴图整页 ARGB int[] 与 Bitmap 各约 33MB，所以逐张处理、编码完立即 recycle；
 * 超过 24M 像素的贴图（如 7680x6480）直接走 {@link Tex#crop} 分带解码，整页解码 OOM 时同样退化为分带。</p>
 *
 * <p>勾选导出：{@link #scanItems(Pkg)} 列出全部可导出项（贴图/媒体，含宽高与大小），
 * {@link #exportSelected} 按选中的包内路径导出（贴图出 PNG、媒体原样出）。</p>
 *
 * <p>所有输出都经 {@link Out}，因此自动支持自定义导出目录与 {@link HistoryStore} 导出历史。
 * 批量导出（原图/媒体/勾选）用 Out 的“文件夹记录”模式：整批只记一条 kind=folder 历史
 * （首张当缩略图，带文件数与总字节），删除历史时连同文件夹一起删；合成图仍是单文件记录。
 * 调用方只要在后台线程跑这些方法（如 {@code new Thread(() -> ...)}），stop 用已有的 stopFlag。</p>
 */
public final class ExtractTasks {

    /** 提取任务的日志/进度/停止回调（与 ExportJob.Callback 同形，便于 UI 复用同一个实现）。 */
    public interface Callback {
        void log(String s);

        void progress(int pct);

        boolean stopped();
    }

    /** 合成图最大宽度；设计宽高更小时保持设计尺寸。 */
    private static final int MAX_OUT_W = 3840;
    /** 分带解码时每一带的像素上限（8M px ≈ 32MB int[]）：大图约 6 趟解压，实测 7680x6480 约 4s。 */
    private static final long TILE_BUDGET_PX = 8L * 1024 * 1024;
    /** 超过这个像素数（整页 int[] 约 96MB）就直接分带解码，不先整页 argb()。 */
    private static final long ARG_PATH_MAX_PX = 24L * 1024 * 1024;
    /** 失败清单最多逐条打印的条数。 */
    private static final int MAX_FAIL_LINES = 8;

    /** 勾选项类型：贴图（materials/*.tex）。 */
    public static final int KIND_TEX = 0;
    /** 勾选项类型：包内媒体（.mp4/.png/.jpg）。 */
    public static final int KIND_MEDIA = 1;

    /** 一个可导出项，用于勾选列表。 */
    public static final class Item {
        /** {@link #KIND_TEX} 或 {@link #KIND_MEDIA}。 */
        public int kind;
        /** 包内路径（导出时原样传回 {@link #exportSelected}）。 */
        public String path;
        /** 压缩后字节数（贴图=entry.size，媒体=entry.size）。 */
        public long size;
        /** 贴图的像素宽高；媒体为 0。 */
        public int w, h;
        /** 显示用短名（文件名）。 */
        public String label;
    }

    private ExtractTasks() { }

    // ------------------------------------------------------------ 0) 扫描 / 勾选导出

    /**
     * 扫描包内全部可导出项，顺序与包内条目顺序一致。
     * 贴图：materials/**.tex（排除 masks/ 与 preview），用 {@link Tex#peek} 取宽高（失败留 0）。
     * 媒体：.mp4/.png/.jpg(.jpeg)（排除 preview），w/h=0，size 取条目大小。
     */
    public static List<Item> scanItems(Pkg pkg) {
        List<Item> out = new ArrayList<Item>();
        if (pkg == null) return out;
        for (Pkg.Entry e : pkg.entries()) {
            String p = e.path == null ? "" : e.path.replace('\\', '/');
            String low = p.toLowerCase(Locale.ROOT);
            if (low.endsWith(".tex") && low.contains("materials/")
                    && !low.contains("masks/") && !low.contains("preview")) {
                Item it = new Item();
                it.kind = KIND_TEX;
                it.path = e.path;
                it.size = e.size;
                it.label = baseFileName(e.path);
                try {
                    Tex t = Tex.peek(pkg.read(e));
                    if (t != null) {
                        it.w = Math.max(0, t.width);
                        it.h = Math.max(0, t.height);
                    }
                } catch (Throwable ignored) { }
                out.add(it);
            } else if ((low.endsWith(".mp4") || low.endsWith(".png")
                    || low.endsWith(".jpg") || low.endsWith(".jpeg"))
                    && !low.contains("preview")) {
                Item it = new Item();
                it.kind = KIND_MEDIA;
                it.path = e.path;
                it.size = e.size;
                it.label = baseFileName(e.path);
                out.add(it);
            }
        }
        return out;
    }

    /**
     * 只导出选中的项（{@link #scanItems} 返回的 path）。贴图解码成 PNG 放
     * {@code <base>_原图/}，媒体原样放 {@code <base>_媒体/}；单个失败只记日志继续，
     * 每项查 stopped()。两类各只记一条文件夹历史（某类为空则不产生记录）。
     * 返回成功写出的文件数。
     */
    public static int exportSelected(Context ctx, Pkg pkg, String baseName,
                                     List<String> selectedPaths, Callback cb) {
        if (ctx == null || pkg == null) {
            log(cb, "导出选中失败：Context/Pkg 为空");
            return 0;
        }
        if (selectedPaths == null || selectedPaths.isEmpty()) {
            log(cb, "没有选中任何项");
            progress(cb, 100);
            return 0;
        }
        final String base = safeName(baseName);
        final String texDir = base + "_原图";
        final String mediaDir = base + "_媒体";
        final int total = selectedPaths.size();
        log(cb, "导出选中：共 " + total + " 项 → " + Out.targetLabel(ctx) + "/" + texDir
                + " 或 " + mediaDir);

        // 按类型分两批：每批一个“文件夹记录”模式（每批只记一条历史）
        List<String> texPaths = new ArrayList<String>();
        List<String> mediaPaths = new ArrayList<String>();
        for (String p : selectedPaths) {
            String low = p == null ? "" : p.toLowerCase(Locale.ROOT);
            if (low.endsWith(".tex")) texPaths.add(p);
            else mediaPaths.add(p);
        }

        int ok = 0, fail = 0, done = 0;
        Set<String> texNames = new LinkedHashSet<String>();
        Set<String> mediaNames = new LinkedHashSet<String>();
        List<String> failed = new ArrayList<String>();

        // ---- 贴图批 ----
        if (!texPaths.isEmpty()) {
            int texOk = 0;
            long texBytes = 0;
            Uri texFirst = null;
            Out.beginFolder(ctx, texDir);
            try {
                for (String requested : texPaths) {
                    if (stopped(cb)) {
                        log(cb, "已停止：还剩 " + (total - done) + " 项未处理");
                        break;
                    }
                    String label = requested == null ? "?" : baseFileName(requested);
                    try {
                        Pkg.Entry entry = findEntry(pkg, requested);
                        if (entry == null) throw new IOException("包内找不到条目");
                        String p = entry.path == null ? "" : entry.path.replace('\\', '/');
                        WriteResult wr = exportTexItem(ctx, pkg, entry, p, texDir, texNames, done);
                        texOk++;
                        ok++;
                        texBytes += wr.bytes;
                        if (texFirst == null) texFirst = wr.uri;
                        log(cb, "  " + wr.name + " " + wr.wh[0] + "x" + wr.wh[1] + " 成功");
                    } catch (Throwable t) {
                        fail++;
                        String why = reason(t);
                        failed.add(label + ": " + why);
                        log(cb, "  " + label + " 失败: " + why);
                    } finally {
                        done++;
                        progress(cb, (int) ((long) done * 100 / total));
                    }
                }
            } finally {
                Out.finishFolder(ctx, texDir, texOk, texBytes, texFirst);
            }
        }

        // ---- 媒体批 ----
        if (!mediaPaths.isEmpty() && !stopped(cb)) {
            int mediaOk = 0;
            long mediaBytes = 0;
            Uri mediaFirst = null;
            Out.beginFolder(ctx, mediaDir);
            try {
                for (String requested : mediaPaths) {
                    if (stopped(cb)) {
                        log(cb, "已停止：还剩 " + (total - done) + " 项未处理");
                        break;
                    }
                    String label = requested == null ? "?" : baseFileName(requested);
                    try {
                        Pkg.Entry entry = findEntry(pkg, requested);
                        if (entry == null) throw new IOException("包内找不到条目");
                        String p = entry.path == null ? "" : entry.path.replace('\\', '/');
                        WriteResult wr = exportMediaItem(ctx, pkg, entry, p, mediaDir, mediaNames);
                        mediaOk++;
                        ok++;
                        mediaBytes += wr.bytes;
                        if (mediaFirst == null) mediaFirst = wr.uri;
                        log(cb, "  " + wr.name + " · " + fmtSize(wr.bytes) + " 成功");
                    } catch (Throwable t) {
                        fail++;
                        String why = reason(t);
                        failed.add(label + ": " + why);
                        log(cb, "  " + label + " 失败: " + why);
                    } finally {
                        done++;
                        progress(cb, (int) ((long) done * 100 / total));
                    }
                }
            } finally {
                Out.finishFolder(ctx, mediaDir, mediaOk, mediaBytes, mediaFirst);
            }
        }

        log(cb, "选中导出完成：成功 " + ok + " 项，失败 " + fail + " 项");
        for (int i = 0; i < failed.size() && i < MAX_FAIL_LINES; i++) log(cb, "  失败 " + failed.get(i));
        if (failed.size() > MAX_FAIL_LINES) log(cb, "  …其余 " + (failed.size() - MAX_FAIL_LINES) + " 条失败略");
        return ok;
    }

    /** 单个导出结果：文件名、目标 Uri、字节数；贴图另带宽高。 */
    private static final class WriteResult {
        String name;
        Uri uri;
        long bytes;
        int[] wh;
    }

    /** 导出一张贴图为 PNG，返回目标 Uri/字节数/宽高。 */
    private static WriteResult exportTexItem(Context ctx, Pkg pkg, Pkg.Entry entry, String path,
                                             String texDir, Set<String> names, int seq) throws IOException {
        WriteResult res = new WriteResult();
        res.name = uniqueName(names, texPngName(path));
        File tmp = Out.cache(ctx, "sel_" + seq + ".png");
        try {
            if (tmp.exists() && !tmp.delete()) throw new IOException("无法覆盖临时文件 " + tmp.getName());
            res.wh = texToPng(pkg, entry, tmp);
            res.bytes = tmp.length();
            res.uri = Out.copyInUri(ctx, tmp, texDir, res.name, "image/png");
            return res;
        } finally {
            if (tmp.exists() && !tmp.delete()) tmp.deleteOnExit();
        }
    }

    /** 导出一个媒体文件（原样字节），返回目标 Uri/字节数。 */
    private static WriteResult exportMediaItem(Context ctx, Pkg pkg, Pkg.Entry entry, String path,
                                               String mediaDir, Set<String> names) throws IOException {
        WriteResult res = new WriteResult();
        res.name = uniqueName(names, baseFileName(path));
        byte[] data = pkg.read(entry);
        res.bytes = data.length;
        res.uri = writeBytes(ctx, mediaDir, res.name, mimeOf(path), data);
        return res;
    }

    /** pkg.find 精确路径，失败再按 "/文件名" 后缀兜底。 */
    private static Pkg.Entry findEntry(Pkg pkg, String path) {
        if (path == null || path.isEmpty()) return null;
        try {
            Pkg.Entry e = pkg.find(path);
            if (e != null) return e;
        } catch (Throwable ignored) { }
        try {
            int slash = path.lastIndexOf('/');
            String suffix = slash >= 0 ? path.substring(slash) : "/" + path;
            return pkg.findSuffix(suffix);
        } catch (Throwable ignored) { }
        return null;
    }

    // ------------------------------------------------------------ 1) 原图

    /**
     * 把包内 {@code materials/**.tex} 逐张解码成 PNG，存到 {@code <导出目录>/<baseName>_原图/}。
     *
     * <p>筛选：路径以 {@code .tex} 结尾、含 {@code materials/}；排除 {@code masks/} 与含 {@code preview} 的项。
     * 视频贴图（payload 是 mp4）与解码失败的贴图只记失败并继续。</p>
     *
     * <p>每张写一行日志：文件名 + WxH + 成功/失败；异常不会中断整批。
     * 整批只写一条 kind=folder 的导出历史（首张 PNG 当缩略图，停止/失败时记录已写部分）。</p>
     *
     * @return 成功写出的图片数
     */
    public static int exportOriginalImages(Context ctx, Pkg pkg, String baseName, Callback cb) {
        if (ctx == null || pkg == null) {
            log(cb, "原图导出失败：Context/Pkg 为空");
            return 0;
        }
        final String base = safeName(baseName);
        final String subDir = base + "_原图";

        List<Pkg.Entry> items = new ArrayList<Pkg.Entry>();
        for (Pkg.Entry e : pkg.entries()) {
            String p = e.path == null ? "" : e.path.replace('\\', '/');
            String low = p.toLowerCase(Locale.ROOT);
            if (!low.endsWith(".tex")) continue;
            if (!low.contains("materials/")) continue;
            if (low.contains("masks/")) continue;
            if (low.contains("preview")) continue;
            items.add(e);
        }
        log(cb, "原图导出：materials/*.tex 共 " + items.size() + " 张 → " + Out.targetLabel(ctx) + "/" + subDir);
        if (items.isEmpty()) {
            log(cb, "包里没有可导出的 materials/*.tex（视频/图片壁纸请用「包内媒体」）");
            progress(cb, 100);
            return 0;
        }

        int ok = 0, fail = 0, done = 0;
        long totalBytes = 0;
        Uri firstOut = null;
        Set<String> usedNames = new LinkedHashSet<String>();
        List<String> failed = new ArrayList<String>();
        // 整批只记一条 kind=folder 历史（含首张缩略图/数量/总字节）；停止/异常时 finally 记录已写部分
        Out.beginFolder(ctx, subDir);
        try {
            for (Pkg.Entry e : items) {
                if (stopped(cb)) {
                    log(cb, "已停止：原图还剩 " + (items.size() - done) + " 张未处理");
                    break;
                }
                String name = uniqueName(usedNames, texPngName(e.path));
                File tmp = Out.cache(ctx, "orig_" + done + ".png");
                try {
                    if (tmp.exists() && !tmp.delete()) throw new IOException("无法覆盖临时文件 " + tmp.getName());
                    int[] wh = texToPng(pkg, e, tmp);
                    Uri outUri = Out.copyInUri(ctx, tmp, subDir, name, "image/png");
                    ok++;
                    totalBytes += tmp.length();
                    if (firstOut == null) firstOut = outUri;
                    log(cb, "  " + name + " " + wh[0] + "x" + wh[1] + " 成功");
                } catch (Throwable t) {
                    fail++;
                    String why = reason(t);
                    failed.add(name + ": " + why);
                    log(cb, "  " + name + " 失败: " + why);
                } finally {
                    done++;
                    if (tmp.exists() && !tmp.delete()) tmp.deleteOnExit();
                    progress(cb, (int) ((long) done * 100 / items.size()));
                }
            }
            log(cb, "原图完成：成功 " + ok + " 张，失败 " + fail + " 张 → " + Out.targetLabel(ctx) + "/" + subDir);
            for (int i = 0; i < failed.size() && i < MAX_FAIL_LINES; i++) log(cb, "  失败 " + failed.get(i));
            if (failed.size() > MAX_FAIL_LINES) log(cb, "  …其余 " + (failed.size() - MAX_FAIL_LINES) + " 条失败略");
        } finally {
            Out.finishFolder(ctx, subDir, ok, totalBytes, firstOut);
        }
        return ok;
    }

    /** 解码单张 .tex 成 PNG；返回 {宽,高}。整页 ARGB + Bitmap 放不下时退化为分带 crop。 */
    private static int[] texToPng(Pkg pkg, Pkg.Entry entry, File dst) throws IOException {
        byte[] data = pkg.read(entry);
        Tex tex = Tex.decode(data);
        Bitmap bmp = null;
        try {
            int w = tex.width, h = tex.height;
            if (w <= 0 || h <= 0) throw new IOException("贴图头尺寸异常 " + w + "x" + h);
            if ((long) w * h > ARG_PATH_MAX_PX) {
                // 7680x6480 这类大图整页 int[] 要 199MB：直接丢掉整页缓存，改用分带 crop
                tex.release();
                bmp = tiledBitmap(data, w, h);
            } else {
                try {
                    bmp = argbBitmap(tex, w, h);
                } catch (OutOfMemoryError oom) {
                    // 整页 int[] 放不下：先丢掉 Tex 缓存的整页像素，再用分带 crop 重新解析
                    tex.release();
                    bmp = tiledBitmap(data, w, h);
                }
            }
            writePng(bmp, dst);
            return new int[] { w, h };
        } finally {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            tex.release();
        }
    }

    /** 整页解码：tex.argb() 的 int[] 会被 Tex 缓存，调用方负责 release。 */
    private static Bitmap argbBitmap(Tex tex, int w, int h) throws IOException {
        int[] argb = tex.argb();
        return Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888);
    }

    /** 分带解码：Bitmap 全尺寸先分配，再逐带 crop + setPixels，峰值只有一条带。 */
    private static Bitmap tiledBitmap(byte[] data, int w, int h) throws IOException {
        Tex tex = Tex.decode(data);
        Bitmap bmp = null;
        try {
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            int rowsPerTile = (int) Math.max(1L, Math.min((long) h, TILE_BUDGET_PX / Math.max(1, w)));
            int y = 0;
            while (y < h) {
                int rows = Math.min(rowsPerTile, h - y);
                int[] px = tex.crop(0, 0, y, w, rows);
                bmp.setPixels(px, 0, w, 0, y, w, rows);
                y += rows;
            }
            return bmp;
        } catch (OutOfMemoryError oom) {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            throw new IOException("内存不足：贴图 " + w + "x" + h + " 无法解码", oom);
        } catch (IOException e) {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            throw e;
        } finally {
            tex.release();
        }
    }

    // ------------------------------------------------------------ 2) 合成图

    /**
     * 渲染场景在 t=0 的一帧到 ARGB Bitmap，存为 {@code Download/WE_pkg/<baseName>_合成_<w>x<h>.png}。
     *
     * <p>用 {@link ExportJob#loadRenderer} 载入（兼容带 userProps 的 Renderer），输出宽 =
     * {@code min(3840, 设计宽)}，高度等比并取偶；{@link PlanDrawer#setHideText} 控制是否跳过文字图层。
     * 日志输出画布尺寸、图层 op 数、警告数。</p>
     *
     * @param userProps project.json 功能键值（可为 null）
     * @param hideText  是否跳过时钟/日期等文字图层
     * @return 成功写出的文件数（0 或 1）
     */
    public static int exportCompositeImage(Context ctx, Pkg pkg, String projectJson,
                                           Map<String, String> userProps, boolean hideText,
                                           String baseName, Callback cb) {
        if (ctx == null || pkg == null) {
            log(cb, "合成导出失败：Context/Pkg 为空");
            return 0;
        }
        if (stopped(cb)) {
            log(cb, "已停止：未开始合成");
            return 0;
        }
        final String base = safeName(baseName);
        Renderer renderer;
        try {
            log(cb, "加载场景（project.json / scene.json / models / materials）…");
            renderer = ExportJob.loadRenderer(pkg, projectJson, null, userProps);
        } catch (Throwable t) {
            log(cb, "合成导出失败：场景加载失败 " + reason(t));
            return 0;
        }

        final int designW = Math.max(1, renderer.width());
        final int designH = Math.max(1, renderer.height());
        int outW = Math.min(MAX_OUT_W, designW) & ~1;
        if (outW < 2) outW = 2;
        final float scale = outW / (float) designW;
        int outH = (int) Math.round(designH * (double) outW / designW) & ~1;
        if (outH < 2) outH = 2;
        final String outName = base + "_合成_" + outW + "x" + outH + ".png";
        log(cb, "画布：设计 " + designW + "x" + designH + " → 输出 " + outW + "x" + outH
                + "（scale " + String.format(Locale.US, "%.4f", scale) + "，PNG，t=0）");
        progress(cb, 10);

        Bitmap bmp = null;
        BitmapCache cache = null;
        File tmp = null;
        try {
            try {
                bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888);
            } catch (OutOfMemoryError oom) {
                throw new IOException("内存不足：合成图 " + outW + "x" + outH + " 约需 "
                        + ((long) outW * outH * 4L / (1024 * 1024)) + "MB，可降低分辨率后重试", oom);
            }
            Canvas canvas = new Canvas(bmp);
            cache = new BitmapCache(pkg, cacheBudgetBytes(ctx, outW, outH));
            PlanDrawer drawer = new PlanDrawer(pkg, cache);
            drawer.setHideText(hideText);

            FramePlan plan = new FramePlan();
            renderer.plan(0.0, plan);
            log(cb, "图层 op " + plan.ops.size() + " 个（renderer 图层 " + renderer.layerCount() + "）");
            int warnCount = plan.warnings.size() + renderer.warnings().size();
            log(cb, "警告 " + warnCount + " 条");
            int shown = 0;
            for (int i = 0; i < plan.warnings.size() && shown < MAX_FAIL_LINES; i++, shown++) {
                log(cb, "  " + plan.warnings.get(i));
            }
            for (int i = 0; i < renderer.warnings().size() && shown < MAX_FAIL_LINES; i++, shown++) {
                log(cb, "  " + renderer.warnings().get(i));
            }
            if (warnCount > shown) log(cb, "  …其余 " + (warnCount - shown) + " 条警告略");

            if (stopped(cb)) {
                log(cb, "已停止：未绘制");
                return 0;
            }
            progress(cb, 40);
            drawer.draw(canvas, plan, scale);
            progress(cb, 75);

            if (stopped(cb)) {
                log(cb, "已停止：未保存合成图");
                return 0;
            }
            if ((long) outW * outH >= 8L * 1024 * 1024) {
                log(cb, "编码 PNG（" + outW + "x" + outH + "，可能需要十几秒）…");
            }
            tmp = Out.cache(ctx, "composite_" + outW + "x" + outH + ".png");
            if (tmp.exists() && !tmp.delete()) throw new IOException("无法覆盖临时文件 " + tmp.getName());
            writePng(bmp, tmp);
            Out.copyIn(ctx, tmp, null, outName, "image/png");
            progress(cb, 100);
            log(cb, "合成图已保存 " + Out.targetLabel(ctx) + "/" + outName);
            return 1;
        } catch (Throwable t) {
            log(cb, "合成导出失败: " + reason(t));
            return 0;
        } finally {
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            if (cache != null) cache.clear();
            if (tmp != null && tmp.exists() && !tmp.delete()) tmp.deleteOnExit();
        }
    }

    // ------------------------------------------------------------ 3) 包内媒体

    /**
     * 把包内 {@code .mp4}（视频壁纸）/ {@code .png} / {@code .jpg(.jpeg)} 原样导出到
     * {@code Download/WE_pkg/<baseName>_媒体/}，跳过路径含 {@code preview} 的项。
     *
     * <p>直接 {@link Out#insert} + ContentResolver 流写入，大视频不落缓存副本；单个文件失败只记日志并继续。
     * 整批只写一条 kind=folder 的导出历史（首个 image/video 当缩略图）。</p>
     *
     * @return 成功写出的文件数
     */
    public static int exportAllMedia(Context ctx, Pkg pkg, String baseName, Callback cb) {
        if (ctx == null || pkg == null) {
            log(cb, "媒体导出失败：Context/Pkg 为空");
            return 0;
        }
        final String base = safeName(baseName);
        final String subDir = base + "_媒体";

        List<Pkg.Entry> items = new ArrayList<Pkg.Entry>();
        for (Pkg.Entry e : pkg.entries()) {
            String p = e.path == null ? "" : e.path.replace('\\', '/');
            String low = p.toLowerCase(Locale.ROOT);
            if (low.contains("preview")) continue;
            if (low.endsWith(".mp4") || low.endsWith(".png")
                    || low.endsWith(".jpg") || low.endsWith(".jpeg")) {
                items.add(e);
            }
        }
        log(cb, "包内媒体：mp4/png/jpg 共 " + items.size() + " 个 → " + Out.targetLabel(ctx) + "/" + subDir);
        if (items.isEmpty()) {
            log(cb, "包里没有可导出的 mp4/png/jpg");
            progress(cb, 100);
            return 0;
        }

        int ok = 0, fail = 0, done = 0;
        long totalBytes = 0;
        Uri firstOut = null;
        Set<String> usedNames = new LinkedHashSet<String>();
        List<String> failed = new ArrayList<String>();
        // 整批只记一条 kind=folder 历史（首个 image/video 当缩略图）
        Out.beginFolder(ctx, subDir);
        try {
            for (Pkg.Entry e : items) {
                if (stopped(cb)) {
                    log(cb, "已停止：媒体还剩 " + (items.size() - done) + " 个未处理");
                    break;
                }
                String mime = mimeOf(e.path);
                String name = uniqueName(usedNames, baseFileName(e.path));
                try {
                    byte[] data = pkg.read(e);
                    Uri outUri = writeBytes(ctx, subDir, name, mime, data);
                    ok++;
                    totalBytes += data.length;
                    if (firstOut == null) firstOut = outUri;
                    log(cb, "  " + name + " · " + fmtSize(data.length) + " 成功");
                } catch (Throwable t) {
                    fail++;
                    String why = reason(t);
                    failed.add(name + ": " + why);
                    log(cb, "  " + name + " 失败: " + why);
                } finally {
                    done++;
                    progress(cb, (int) ((long) done * 100 / items.size()));
                }
            }
            log(cb, "媒体完成：成功 " + ok + " 个，失败 " + fail + " 个 → " + Out.targetLabel(ctx) + "/" + subDir);
            for (int i = 0; i < failed.size() && i < MAX_FAIL_LINES; i++) log(cb, "  失败 " + failed.get(i));
            if (failed.size() > MAX_FAIL_LINES) log(cb, "  …其余 " + (failed.size() - MAX_FAIL_LINES) + " 条失败略");
        } finally {
            Out.finishFolder(ctx, subDir, ok, totalBytes, firstOut);
        }
        return ok;
    }

    // ------------------------------------------------------------ helpers

    /** 直接写进导出目录（insert → 写流 → Out.finish 收尾；失败删除半成品），返回目标 Uri。 */
    private static Uri writeBytes(Context ctx, String subDir, String name, String mime, byte[] data) throws IOException {
        Uri uri = Out.insert(ctx, subDir, name, mime);
        if (uri == null) throw new IOException("无法创建输出文件 " + name);
        boolean ok = false;
        try {
            OutputStream os = ctx.getContentResolver().openOutputStream(uri);
            if (os == null) throw new IOException("无法打开输出流 " + name);
            try {
                os.write(data);
                os.flush();
            } finally {
                try { os.close(); } catch (IOException ignored) { }
            }
            ok = true;
            Out.finish(ctx, uri);
            return uri;
        } finally {
            if (!ok) {
                try { ctx.getContentResolver().delete(uri, null, null); } catch (Throwable ignored) { }
            }
        }
    }

    /** Bitmap 编码成 PNG 文件（调用方负责 recycle）。 */
    private static void writePng(Bitmap bmp, File dst) throws IOException {
        FileOutputStream os = new FileOutputStream(dst);
        try {
            if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, os)) throw new IOException("PNG 编码失败");
        } finally {
            try { os.close(); } catch (IOException ignored) { }
        }
    }

    /** 与 ExportJob 相同的位图缓存预算：按大堆上限给，4K 时收紧。 */
    private static long cacheBudgetBytes(Context ctx, int outW, int outH) {
        long budgetMb = 220;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                int memClassMb = am.getLargeMemoryClass();
                budgetMb = Math.max(96, Math.min(384, memClassMb * 2L / 3L));
                if ((long) outW * outH >= 3840L * 2160L) budgetMb = Math.min(budgetMb, 160);
            }
        } catch (Throwable ignored) { }
        return budgetMb * 1024L * 1024L;
    }

    private static String mimeOf(String path) {
        String low = path.toLowerCase(Locale.ROOT);
        if (low.endsWith(".mp4")) return "video/mp4";
        if (low.endsWith(".png")) return "image/png";
        return "image/jpeg";
    }

    /** 去掉目录后的文件名，并做一次文件名安全化（保留中文，只替换文件系统非法字符）。 */
    private static String baseFileName(String path) {
        String p = path == null ? "" : path.replace('\\', '/');
        int slash = p.lastIndexOf('/');
        return slash >= 0 ? p.substring(slash + 1) : p;
    }

    /** materials/a/b.tex → b.png */
    private static String texPngName(String path) {
        String n = baseFileName(path);
        if (n.toLowerCase(Locale.ROOT).endsWith(".tex")) n = n.substring(0, n.length() - 4);
        return n + ".png";
    }

    private static String safeName(String s) {
        if (s == null) return "wallpaper";
        StringBuilder b = new StringBuilder();
        String in = s.trim();
        for (int i = 0; i < in.length(); i++) {
            char c = in.charAt(i);
            if (c == '/' || c == '\\' || c == ':' || c == '*' || c == '?' || c == '"'
                    || c == '<' || c == '>' || c == '|' || c < 0x20) {
                b.append('_');
            } else {
                b.append(c);
            }
        }
        String out = b.toString().trim();
        while (out.startsWith(".")) out = out.substring(1);
        return out.isEmpty() ? "wallpaper" : out;
    }

    /** 同名文件加 _2/_3 后缀（MediaStore 同目录重名也会自动改名，这里先自己保证唯一）。 */
    private static String uniqueName(Set<String> used, String fileName) {
        String name = safeName(fileName);
        int dot = name.lastIndexOf('.');
        String stem = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        String candidate = name;
        int i = 2;
        while (!used.add(candidate.toLowerCase(Locale.ROOT))) {
            candidate = stem + "_" + i + ext;
            i++;
        }
        return candidate;
    }

    private static String fmtSize(long bytes) {
        if (bytes < 1024) return bytes + "B";
        if (bytes < 1024L * 1024L) return (bytes / 1024) + "KB";
        return String.format(Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0));
    }

    private static String reason(Throwable t) {
        String m = t == null ? null : t.getMessage();
        return m == null || m.isEmpty() ? String.valueOf(t) : m;
    }

    private static void log(Callback cb, String s) {
        if (cb == null) return;
        try { cb.log(s); } catch (Throwable ignored) { }
    }

    private static void progress(Callback cb, int pct) {
        if (cb == null) return;
        int p = pct < 0 ? 0 : (pct > 100 ? 100 : pct);
        try { cb.progress(p); } catch (Throwable ignored) { }
    }

    private static boolean stopped(Callback cb) {
        if (cb == null) return false;
        try { return cb.stopped(); } catch (Throwable ignored) { return false; }
    }
}
