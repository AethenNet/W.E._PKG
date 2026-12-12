package com.we.pkg.desk.coretest;

import com.we.pkg.core.Dxt;
import com.we.pkg.core.Etc2;
import com.we.pkg.core.Pkg;
import com.we.pkg.core.Tex;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import javax.imageio.ImageIO;

/**
 * JVM acceptance test for the core binary decoders (Pkg/Tex/Lz4/Dxt/Etc2).
 *
 * <p>PART 1 decodes every .tex under the extracted scene materials (recursively,
 * including materials/masks), writes PNGs, checks page/frame metadata and crop
 * behaviour and reports texFormat/storage histograms plus failures.
 * <br>PART 1b is an explicit regression for the three embedded-PNG textures.
 * <br>PART 2 opens the real scene.pkg: lists entries, extracts scene.json and
 * project.json, cross-checks extracted materials byte-for-byte and randomly
 * decodes 10 .tex entries verifying dimensions/pages/frames.
 * <br>PART 3 runs fixed DXT/ETC2 codec vectors (expected values generated with
 * independent decoders: Pillow's DDS/BCn and texture2ddecoder).
 * <br>Everything is written to report.txt in the output dir.</p>
 */
public final class CoreTest {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String DEFAULT_MATERIALS = "/tmp/we_scene/materials";
    private static final String DEFAULT_PKG = "/sdcard/Download/Steam/酒鬼女神的酒诡   梵·醺儿动态壁纸（多动作，音乐）/scene.pkg";
    private static final String DEFAULT_OUT = "/tmp/coretest";

    private final StringBuilder report = new StringBuilder();
    private final Path outDir;
    private String materialsDir;
    private final Map<Integer, Integer> texFormatHist = new TreeMap<Integer, Integer>();
    private final Map<Integer, Integer> imageFormatHist = new TreeMap<Integer, Integer>();
    private final Map<String, Integer> storageHist = new TreeMap<String, Integer>();
    private final Map<String, Integer> containerHist = new TreeMap<String, Integer>();
    private final List<String> failures = new ArrayList<String>();
    private int pngCount;

    public static void main(String[] args) throws Exception {
        String materials = args.length > 0 ? args[0] : DEFAULT_MATERIALS;
        String pkgPath = args.length > 1 ? args[1] : DEFAULT_PKG;
        String out = args.length > 2 ? args[2] : DEFAULT_OUT;
        CoreTest t = new CoreTest(Paths.get(out));
        int rc = t.run(materials, pkgPath);
        System.out.println("report -> " + t.outDir.resolve("report.txt"));
        System.out.println("RESULT " + (rc == 0 ? "OK" : "FAIL") + " png=" + t.pngCount + " failures=" + t.failures.size());
        if (rc != 0) System.exit(rc);
    }

    private CoreTest(Path outDir) throws IOException {
        this.outDir = outDir;
        Files.createDirectories(outDir);
    }

    private int run(String materials, String pkgPath) throws Exception {
        this.materialsDir = materials;
        log("WEPkgStudio core decoder test");
        log("date=" + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new java.util.Date()));
        log("java=" + System.getProperty("java.version") + " maxHeap=" + (Runtime.getRuntime().maxMemory() >> 20) + "MB");
        log("materials=" + materials);
        log("pkg=" + pkgPath);
        log("out=" + outDir);
        log("");
        log("TEX layout used by this decoder (byte-verified against real packages):");
        log("  header: @0 TEXV0005 @9 TEXI0001 @18 texFormat @22 fmtB(legacy flags, 4=IsGif 32=video)");
        log("          @26/30 image(display) size, @34/38 texture size, @42 unknown, @46 TEXB0004");
        log("  container @55 pages, @59 imageFormat (13=PNG, 35=MP4, -1=none)");
        log("  page mip0: width,height,compression,uncompressed,compressed then data; PNG data begins with the PNG magic");
        log("  pixel layout decision: embedded PNG/JPEG magic -> bpp=4 RGBA8 -> declared DXT/ETC2 -> bpp=2 RG88 -> bpp=1 GREY8 -> bpp=0.5 DXT1");
        log("  memory: decode() keeps source bytes + only <=32MB page payloads; 4K LZ4 pages stay lazy and crop() streams them");
        log("");
        testMaterials(materials);
        testEmbeddedPngRegression(materials);
        testPkg(pkgPath);
        testCodecVectors();
        testStreamingCrop(materials);

        log("");
        log("================ SUMMARY ================");
        log("PNG written: " + pngCount + " -> " + outDir);
        log("texFormat histogram: " + histString(texFormatHist) + "  " + describeTexFormats());
        log("storage histogram: " + histString(storageHist));
        log("imageFormat histogram: " + histString(imageFormatHist));
        log("container histogram: " + histString(containerHist));
        if (failures.isEmpty()) {
            log("failures: none");
        } else {
            log("failures: " + failures.size());
            for (String f : failures) log("  FAIL " + f);
        }
        Files.write(outDir.resolve("report.txt"), report.toString().getBytes(UTF8));
        return failures.isEmpty() ? 0 : 2;
    }

    // ------------------------------------------------------------- materials

    private void testMaterials(String materials) throws Exception {
        log("========== PART 1: extracted scene materials ==========");
        File dir = new File(materials);
        if (!dir.isDirectory()) {
            failures.add("materials dir not found: " + materials);
            log("FAIL materials dir not found: " + materials);
            return;
        }
        List<File> tex = new ArrayList<File>();
        collectTex(dir, tex);
        Collections.sort(tex, (a, b) -> a.getPath().compareTo(b.getPath()));
        log("found " + tex.size() + " .tex files under " + materials);
        log("");
        int ok = 0;
        int idx = 0;
        for (File f : tex) {
            idx++;
            long t0 = System.nanoTime();
            String name = relative(dir, f);
            String line;
            int[] px = null;
            Tex texObj = null;
            try {
                byte[] bytes = Files.readAllBytes(f.toPath());
                Tex peek = Tex.peek(bytes);
                texObj = Tex.decode(bytes);
                checkPeekDecodeAgree(name, peek, texObj);
                texFormatHist.put(texObj.texFormat, get(texFormatHist, texObj.texFormat) + 1);
                imageFormatHist.put(texObj.imageFormat, get(imageFormatHist, texObj.imageFormat) + 1);
                String kind = texObj.storageKind();
                storageHist.put(kind, get(storageHist, kind) + 1);
                containerHist.put("TEXB000" + texObj.containerVersion, get(containerHist, "TEXB000" + texObj.containerVersion) + 1);
                String meta = metaString(texObj);
                String note = "";
                if (texObj.isVideo) {
                    note = " [video/mp4: pixels skipped]";
                } else {
                    px = texObj.argb();
                    if (px.length != texObj.pixelWidth() * texObj.pixelHeight()) {
                        throw new IOException("argb length " + px.length + " != " + texObj.pixelWidth() + "x" + texObj.pixelHeight());
                    }
                    String pngName = String.format("%02d_", idx) + safe(name) + ".png";
                    texObj.payload = null; // page payloads stay in pagePayload; PNG encode is the big allocation
                    writePng(pngName, px, texObj.pixelWidth(), texObj.pixelHeight());
                    note = " -> " + pngName;
                    validateCrop(name, texObj);
                }
                double ms = (System.nanoTime() - t0) / 1e6;
                line = String.format("%-46s %s %s %s%s (%.0f ms)", name, meta, kind, pageFrameString(texObj), note, ms);
                if (texObj.warning != null) line += " warning=" + texObj.warning;
                ok++;
                px = null;
                texObj.release();
            } catch (Throwable e) {
                line = name + " FAILED: " + e;
                failures.add(name + ": " + e);
            } finally {
                px = null;
                texObj = null;
            }
            log(line);
        }
        log("");
        log("materials decoded OK: " + ok + "/" + tex.size() + ", png=" + pngCount + ", failures=" + failures.size());
        log("");
    }

    private void validateCrop(String name, Tex t) throws IOException {
        if (t.imageCount <= 0) return;
        int[] full = t.argb();
        int fw = t.pixelWidth(), fh = t.pixelHeight();
        int[] region = cropRegion(fw, fh);
        int[] got = t.crop(region[0], region[1], region[2], region[3]);
        int[] exp = copyRegion(full, fw, fh, region[0], region[1], region[2], region[3]);
        if (!Arrays.equals(got, exp)) {
            throw new IOException("crop mismatch page0 " + region[0] + "," + region[1] + " " + region[2] + "x" + region[3]);
        }
        // Multi-page: crop a page-1 region and compare against that page's full pixels when affordable.
        if (t.imageCount > 1) {
            int pw = t.pageWidth(1), ph = t.pageHeight(1);
            int[] r1 = cropRegion(pw, ph);
            int[] full1 = ((long) pw * ph <= 20L * 1000 * 1000) ? t.argb(1) : null;
            int[] got1 = t.crop(1, r1[0], r1[1], r1[2], r1[3]);
            if (got1.length != r1[2] * r1[3]) throw new IOException("page1 crop wrong length");
            if (full1 != null) {
                int[] exp1 = copyRegion(full1, pw, ph, r1[0], r1[1], r1[2], r1[3]);
                if (!Arrays.equals(got1, exp1)) throw new IOException("crop mismatch page1");
                full1 = null;
            }
        }
    }

    private void testEmbeddedPngRegression(String materials) throws Exception {
        log("========== PART 1b: embedded PNG regression (former ArrayStoreException) ==========");
        String[] names = {
            "21scayl_2x_digital-art-4x.tex",
            "D179ADFC29CC50717D8D32545EB31906_upscayl_2x_digital-art-4x.tex",
            "D17D8D32545EB31906_upscayl_2x_digital-art-4x.tex",
        };
        File dir = new File(materials);
        for (String n : names) {
            File f = new File(dir, n);
            if (!f.isFile()) {
                log("  " + n + " (not present, skipped)");
                continue;
            }
            try {
                byte[] bytes = Files.readAllBytes(f.toPath());
                Tex peek = Tex.peek(bytes);
                Tex t = Tex.decode(bytes);
                if (!"embedded-png".equals(t.storageKind())) throw new IOException("expected embedded-png, got " + t.storageKind());
                int[] px = t.argb();
                if (px.length != t.pixelWidth() * t.pixelHeight()) throw new IOException("argb length mismatch");
                int[] sub = t.crop(0, 0, Math.min(16, t.pixelWidth()), Math.min(16, t.pixelHeight()));
                if (sub.length != Math.min(16, t.pixelWidth()) * Math.min(16, t.pixelHeight())) throw new IOException("crop failed");
                log("  OK " + n + " " + t.imageFormat + " " + t.pixelWidth() + "x" + t.pixelHeight() + " px=" + px.length
                        + " peekFrameDur=" + peek.frameDur + " pages=" + t.pageCount());
                t.release();
            } catch (Throwable e) {
                failures.add("embedded-png:" + n + ": " + e);
                log("  FAIL " + n + ": " + e);
            }
        }
        log("");
    }

    // -------------------------------------------------------------- real pkg

    private void testPkg(String pkgPath) throws Exception {
        log("========== PART 2: real scene.pkg ==========");
        File pf = new File(pkgPath);
        if (!pf.isFile()) {
            failures.add("pkg not found: " + pkgPath);
            log("FAIL pkg not found: " + pkgPath);
            return;
        }
        Pkg pkg = Pkg.open(pf);
        try {
            File src = pkg.file();
            log("file=" + (src == null ? "null" : src.getAbsolutePath()));
            log("size=" + pf.length());
            log("magic=" + pkg.magic() + " entries=" + pkg.count() + " dataStart=" + pkg.dataStart());
            Map<String, Integer> ext = new TreeMap<String, Integer>();
            for (Pkg.Entry e : pkg.entries()) {
                String x = extensionOf(e.path);
                ext.put(x, get(ext, x) + 1);
                log(String.format("  %-70s off=%-10d size=%d", e.path, e.offset, e.size));
            }
            log("entry extensions: " + histString(ext));
            log("");

            Pkg.Entry scene = pkg.findSuffix("scene.json");
            Pkg.Entry project = pkg.findSuffix("project.json");
            if (scene == null) {
                failures.add("pkg: scene.json not found");
                log("FAIL scene.json not found");
            } else {
                byte[] b = pkg.read(scene);
                Files.write(outDir.resolve("scene.json"), b);
                String s = new String(b, UTF8);
                log("scene.json: " + scene.path + " " + b.length + " bytes, camera=" + s.contains("\"camera\"")
                        + " objects=" + s.contains("\"objects\"") + " general=" + s.contains("\"general\"")
                        + " -> " + outDir.resolve("scene.json"));
            }
            if (project != null) {
                writeProject(pkg, project, "in-pkg");
            } else {
                File sibling = new File(pf.getParentFile(), "project.json");
                if (sibling.isFile()) writeProjectFile(sibling, "sibling-file");
                else {
                    failures.add("pkg: project.json not found (not in pkg, no sibling)");
                    log("FAIL project.json not found");
                }
            }
            log("");

            crossCheckMaterials(pkg);
            log("");

            List<Pkg.Entry> texEntries = new ArrayList<Pkg.Entry>();
            for (Pkg.Entry e : pkg.entries()) if (e.path.toLowerCase().endsWith(".tex")) texEntries.add(e);
            log("tex entries in pkg: " + texEntries.size());
            int samples = Math.min(10, texEntries.size());
            List<Pkg.Entry> shuffled = new ArrayList<Pkg.Entry>(texEntries);
            Collections.shuffle(shuffled, new Random(20261212L));
            int decoded = 0;
            Path pkgPngDir = outDir.resolve("pkg");
            Files.createDirectories(pkgPngDir);
            for (int i = 0; i < samples; i++) {
                Pkg.Entry e = shuffled.get(i);
                long t0 = System.nanoTime();
                try {
                    byte[] bytes = pkg.read(e);
                    Tex peek = Tex.peek(bytes);
                    Tex t = Tex.decode(bytes);
                    checkPeekDecodeAgree("pkg:" + e.path, peek, t);
                    texFormatHist.put(t.texFormat, get(texFormatHist, t.texFormat) + 1);
                    imageFormatHist.put(t.imageFormat, get(imageFormatHist, t.imageFormat) + 1);
                    String kind = t.storageKind();
                    storageHist.put(kind, get(storageHist, kind) + 1);
                    containerHist.put("TEXB000" + t.containerVersion, get(containerHist, "TEXB000" + t.containerVersion) + 1);
                    checkPayloadSize(e.path, t);
                    String note = "";
                    if (t.isVideo) {
                        note = " [video/mp4: pixels skipped]";
                    } else {
                        int[] px = t.argb();
                        int pw = t.pixelWidth(), ph = t.pixelHeight();
                        if (px.length != pw * ph) {
                            throw new IOException("argb length mismatch " + px.length + " vs " + pw + "x" + ph);
                        }
                        validateCrop(e.path, t);
                        note = " argb=" + pw + "x" + ph;
                        if ((long) pw * ph <= 16L * 1000 * 1000) {
                            String pngName = String.format("%02d_", i + 1) + safe(new File(e.path).getName()) + ".png";
                            t.payload = null;
                            writePng(pkgPngDir.resolve(pngName).toString(), px, pw, ph);
                            note += " -> pkg/" + pngName;
                        }
                    }
                    double ms = (System.nanoTime() - t0) / 1e6;
                    log(String.format("  pkg sample %2d %-58s %s %s %s%s (%.0f ms)",
                            i + 1, e.path, metaString(t), kind, pageFrameString(t), note, ms));
                    decoded++;
                    t.release();
                } catch (Throwable ex) {
                    failures.add("pkg:" + e.path + ": " + ex);
                    log("  pkg sample FAILED: " + e.path + " -> " + ex);
                }
            }
            log("");
            log("pkg tex samples decoded: " + decoded + "/" + samples);
        } finally {
            pkg.close();
        }
        log("");
    }

    private void writeProject(Pkg pkg, Pkg.Entry e, String how) throws IOException {
        try {
            writeProjectFile(e, pkg.read(e), how);
        } catch (IOException ex) {
            failures.add("pkg: project.json read failed: " + ex);
        }
    }

    private void writeProjectFile(Pkg.Entry e, byte[] b, String how) throws IOException {
        Files.write(outDir.resolve("project.json"), b);
        log("project.json: (" + how + ") " + e.path + " " + b.length + " bytes -> " + outDir.resolve("project.json"));
    }

    private void writeProjectFile(File f, String how) throws IOException {
        byte[] b = Files.readAllBytes(f.toPath());
        Files.write(outDir.resolve("project.json"), b);
        String s = new String(b, UTF8);
        log("project.json: (" + how + ") " + f.getAbsolutePath() + " " + b.length + " bytes hasFile="
                + s.contains("\"file\"") + " -> " + outDir.resolve("project.json"));
    }

    private void crossCheckMaterials(Pkg pkg) throws IOException {
        File dir = new File(materialsDir);
        List<File> tex = new ArrayList<File>();
        collectTex(dir, tex);
        int checked = 0, matched = 0;
        for (File f : tex) {
            String rel = relative(dir, f);
            Pkg.Entry e = pkg.find("materials/" + rel);
            if (e == null) e = pkg.findSuffix("materials/" + rel);
            if (e == null) continue;
            checked++;
            byte[] a = Files.readAllBytes(f.toPath());
            byte[] b = pkg.read(e);
            if (Arrays.equals(a, b)) matched++;
            else failures.add("pkg/extracted mismatch: " + rel);
        }
        log("cross-check extracted materials vs pkg entries: " + matched + "/" + checked + " byte-identical");
    }

    private void checkPayloadSize(String name, Tex t) throws IOException {
        for (int page = 0; page < t.pageCount(); page++) {
            if ("embedded-png".equals(t.storageKind(page)) || "embedded-jpeg".equals(t.storageKind(page))) continue;
            long pixels = (long) t.pageWidth(page) * t.pageHeight(page);
            long need = -1;
            switch (t.texFormat) {
                case 0: need = pixels * 4; break;
                case 1: need = pixels * 3; break;
                case 2: need = pixels * 2; break;
                case 8: need = pixels * 2; break;
                case 9: need = pixels; break;
                case 4: case 6: need = ((long) ((t.pageWidth(page) + 3) / 4)) * ((t.pageHeight(page) + 3) / 4) * 16; break;
                case 7: need = ((long) ((t.pageWidth(page) + 3) / 4)) * ((t.pageHeight(page) + 3) / 4) * 8; break;
                case 5: need = ((long) ((t.pageWidth(page) + 3) / 4)) * ((t.pageHeight(page) + 3) / 4) * 16; break;
                default: continue;
            }
            long have = t.pageUncompressedBytes(page);
            if (have < need) {
                throw new IOException("payload too short page " + page + " texFormat " + t.texFormat + ": " + have + " < " + need);
            }
        }
    }

    // --------------------------------------------------- streaming / OOM

    private void testStreamingCrop(String materials) throws Exception {
        log("========== PART 4: 4K streaming crop (Android OOM regression) ==========");
        File f = new File(new File(materials), "粉毛小人_4K.tex");
        if (!f.isFile()) {
            failures.add("streaming-crop: 粉毛小人_4K.tex not found under " + materials);
            log("FAIL 粉毛小人_4K.tex not found");
            return;
        }
        byte[] bytes = Files.readAllBytes(f.toPath());
        Tex t = Tex.decode(bytes);
        log("decode: pages=" + t.pageCount() + " fmt=" + t.texFormat
                + " pageDims=" + t.pageWidth(0) + "x" + t.pageHeight(0) + ";" + t.pageWidth(1) + "x" + t.pageHeight(1)
                + " frames=" + t.frameCount + " " + t.frameW() + "x" + t.frameH() + " dur=" + t.frameDur()
                + " lazyPayload=" + (t.payload == null) + " page0Lazy=" + t.isPageLazy(0) + " page1Lazy=" + t.isPageLazy(1));
        if (t.payload != null || !t.isPageLazy(0) || !t.isPageLazy(1)) {
            failures.add("streaming-crop: large LZ4 page payload was materialised eagerly at decode()");
            log("FAIL large page payload not lazy after decode()");
        }
        // Full-page reference pixels (JVM only; Android uses crop).
        long t0 = System.nanoTime();
        int[] full0 = t.argb(0);
        int[] full1 = t.argb(1);
        log("full-page reference decode: " + full0.length + "+" + full1.length + " px in "
                + ((System.nanoTime() - t0) / 1000000) + " ms");
        int fw0 = t.pageWidth(0), fh0 = t.pageHeight(0), fw1 = t.pageWidth(1), fh1 = t.pageHeight(1);
        t.release();

        // Full-frame streaming crops: peak allocation must stay far below a 199MB full page.
        checkStreamingCrop("crop page0 3840x2160", bytes, 0, 0, 0, 3840, 2160, full0, fw0, fh0, 60);
        checkStreamingCrop("crop page1 3840x2160", bytes, 1, 0, 0, 3840, 2160, full1, fw1, fh1, 60);

        // 200 random regions, each decoded lazily (streaming path) and compared pixel-exactly.
        Random rnd = new Random(20261213L);
        int bad = 0;
        long totalNs = 0;
        long maxDeltaMb = 0;
        for (int i = 0; i < 200; i++) {
            int p = (i & 1);
            int fw = p == 0 ? fw0 : fw1;
            int fh = p == 0 ? fh0 : fh1;
            int w = 1 + rnd.nextInt(Math.min(512, fw));
            int h = 1 + rnd.nextInt(Math.min(512, fh));
            int x = rnd.nextInt(fw - w + 1);
            int y = rnd.nextInt(fh - h + 1);
            Tex fresh = Tex.decode(bytes);
            long base = (i % 20 == 0) ? gcUsed() : 0;
            long s = System.nanoTime();
            int[] got = fresh.crop(p, x, y, w, h);
            long elapsed = System.nanoTime() - s;
            long delta = (i % 20 == 0) ? (gcUsed() - base) / (1024 * 1024) : 0;
            fresh.release();
            totalNs += elapsed;
            if (delta > maxDeltaMb) maxDeltaMb = delta;
            int[] exp = copyRegion(p == 0 ? full0 : full1, fw, fh, x, y, w, h);
            if (!Arrays.equals(got, exp)) {
                bad++;
                if (bad <= 5) log("  crop mismatch page=" + p + " " + x + "," + y + " " + w + "x" + h);
            }
        }
        if (bad != 0) failures.add("streaming-crop: " + bad + "/200 random regions mismatch");
        log("200 random regions: mismatches=" + bad + "/200, total=" + (totalNs / 1000000) + " ms, maxGcDelta=" + maxDeltaMb + "MB");
        log("");
    }

    private void checkStreamingCrop(String label, byte[] bytes, int page, int x, int y, int w, int h,
                                    int[] full, int fw, int fh, int maxMb) throws Exception {
        Tex fresh = Tex.decode(bytes);
        if (!fresh.isPageLazy(page)) {
            failures.add(label + ": page was not lazy before crop");
            log("  FAIL " + label + " not lazy");
            fresh.release();
            return;
        }
        long base = gcUsed();
        long s = System.nanoTime();
        int[] got = fresh.crop(page, x, y, w, h);
        long elapsed = System.nanoTime() - s;
        long deltaMb = (gcUsed() - base) / (1024 * 1024);
        fresh.release();
        boolean ok = Arrays.equals(got, copyRegion(full, fw, fh, x, y, w, h));
        log(String.format("  %-24s %dx%d px, %d ms, gcDelta=%dMB, lazyPayload=true, %s",
                label, w, h, elapsed / 1000000, deltaMb, ok ? "pixels match" : "PIXEL MISMATCH"));
        if (!ok) failures.add(label + ": pixels differ from full-page slice");
        if (deltaMb >= maxMb) failures.add(label + ": peak allocation " + deltaMb + "MB >= " + maxMb + "MB");
    }

    private static long gcUsed() {
        for (int i = 0; i < 3; i++) {
            System.gc();
            try { Thread.sleep(30); } catch (InterruptedException ignored) { }
        }
        return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
    }

    // -------------------------------------------------------------- codecs

    private void testCodecVectors() throws IOException {
        log("========== PART 3: fixed DXT/ETC2 codec vectors ==========");
        log("expected values generated by independent decoders (Pillow DDS/BCn, texture2ddecoder)");
        checkVector("dxt1-4color", "dxt1", "00f81f00e4e4e4e4",
                "FFFF0000,FF0000FF,FFAA0055,FF5500AA,FFFF0000,FF0000FF,FFAA0055,FF5500AA,FFFF0000,FF0000FF,FFAA0055,FF5500AA,FFFF0000,FF0000FF,FFAA0055,FF5500AA");
        checkVector("dxt1-3color", "dxt1", "1f0000f8e4e4e4e4",
                "FF0000FF,FFFF0000,FF7F007F,00000000,FF0000FF,FFFF0000,FF7F007F,00000000,FF0000FF,FFFF0000,FF7F007F,00000000,FF0000FF,FFFF0000,FF7F007F,00000000");
        checkVector("dxt3", "dxt3", "3a7272fd5e9345d45689c00aec72e9ab",
                "AA8C28B5,3334483C,22603878,7734483C,22603878,778C28B5,DD34483C,FF085900,EE085900,55603878,33603878,9934483C,5534483C,44603878,44603878,DD603878");
        checkVector("dxt5", "dxt5", "09b0d246f44fe66787af95c07be436e2",
                "2ABD5B86,2AB5A75F,4BBD5B86,4BC610AD,6DADF339,09C610AD,8EB5A75F,FFBD5B86,FFB5A75F,B0C610AD,B0BD5B86,4BADF339,00B5A75F,FFADF339,B0B5A75F,4BBD5B86");
        checkVector("etc2-rgb-planar", "etc2rgb", "175feb773096c8dc",
                "FF2CDFBA,FF5DB39E,FF8E8882,FFBE5C65,FF58B9A8,FF898D8C,FFB9616F,FFEA3653,FF849396,FFB46779,FFE53B5D,FFFF0F41,FFAF6C83,FFE04167,FFFF154B,FFFF002F");
        checkVector("etc2-rgb-diff", "etc2rgb", "9f41bd5bcbb0f1d7",
                "FFB95FDA,FF7F25A0,FF7F25A0,FFB95FDA,FFB95FDA,FF9339B4,FF9339B4,FFB95FDA,FFFEB4FF,FFFEB4FF,FFB56BC6,FF2A003B,FFB56BC6,FF2A003B,FF732984,FF2A003B");
        checkVector("etc2-rgb-t", "etc2rgb", "0efaeaa308cd7e55",
                "FFE8A4A4,FFF4B0B0,FF66FFAA,FFF4B0B0,FF66FFAA,FF66FFAA,FFF4B0B0,FFF4B0B0,FFE8A4A4,FFE8A4A4,FFF4B0B0,FFF4B0B0,FFEEAAAA,FFEEAAAA,FFE8A4A4,FF66FFAA");
        checkVector("etc2-rgb-h", "etc2rgb", "b114b8abba6a2b9d",
                "FF5B2806,FF5B2806,FF5B2806,FF821C60,FF821C60,FF821C60,FF6C064A,FF6C064A,FF5B2806,FF821C60,FF713E1C,FF713E1C,FF6C064A,FF5B2806,FF6C064A,FF821C60");
        checkVector("etc2a8-planar", "etc2rgba", "94976194cbd505098d94f38a4bb42005",
                "3118955D,4C16827D,D314709C,4C125DBC,7934704B,31325D6A,B8304A8A,A62E38A9,314F4B39,674D3858,4C4B2578,67491297,676B2526,31691346,79670065,67650085");
        checkVector("etc2a8-diff", "etc2rgba", "07322896709fa62e38c2af2ea1b70afc",
                "0034C1A8,0028B59C,0A2CC998,0046E3B2,0034C1A8,0028B59C,2B63FFCF,012CC998,0028B59C,1C4AD7BE,2B46E3B2,1346E3B2,004AD7BE,0128B59C,0063FFCF,1C2CC998");
        log("");
    }

    private void checkVector(String name, String kind, String blockHex, String expectedCsv) throws IOException {
        byte[] block = hex(blockHex);
        String[] parts = expectedCsv.split(",");
        int[] expected = new int[16];
        for (int i = 0; i < 16; i++) expected[i] = (int) Long.parseLong(parts[i].trim(), 16);
        int[] got;
        int[] region;
        if ("dxt1".equals(kind)) {
            got = Dxt.decode(4, 4, block, Dxt.DXT1);
            region = Dxt.decodeRegion(4, 4, block, Dxt.DXT1, 1, 1, 2, 2);
        } else if ("dxt3".equals(kind)) {
            got = Dxt.decode(4, 4, block, Dxt.DXT3);
            region = Dxt.decodeRegion(4, 4, block, Dxt.DXT3, 1, 1, 2, 2);
        } else if ("dxt5".equals(kind)) {
            got = Dxt.decode(4, 4, block, Dxt.DXT5);
            region = Dxt.decodeRegion(4, 4, block, Dxt.DXT5, 1, 1, 2, 2);
        } else if ("etc2rgb".equals(kind)) {
            got = Etc2.decode(4, 4, block, false);
            region = Etc2.decodeRegion(4, 4, block, 1, 1, 2, 2);
        } else {
            got = Etc2.decode(4, 4, block, true);
            region = Etc2.decodeRegion(4, 4, block, 1, 1, 2, 2);
        }
        if (!Arrays.equals(got, expected)) {
            failures.add("codec-vector:" + name + ": full block mismatch (" + diff(got, expected) + ")");
            log("  FAIL " + name + " full mismatch " + diff(got, expected));
            return;
        }
        int[] expRegion = {expected[5], expected[6], expected[9], expected[10]};
        if (!Arrays.equals(region, expRegion)) {
            failures.add("codec-vector:" + name + ": region mismatch");
            log("  FAIL " + name + " region mismatch");
            return;
        }
        log("  OK " + name + " (full + region)");
    }

    private static String diff(int[] got, int[] exp) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < exp.length; i++) {
            if (got[i] != exp[i]) {
                if (sb.length() > 0) sb.append(',');
                sb.append(i).append(String.format(": got %08X want %08X", got[i], exp[i]));
            }
        }
        return sb.toString();
    }

    private static byte[] hex(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    // ---------------------------------------------------------------- helpers

    private static void collectTex(File dir, List<File> out) {
        File[] all = dir.listFiles();
        if (all == null) return;
        Arrays.sort(all, (a, b) -> a.getName().compareTo(b.getName()));
        for (File f : all) {
            if (f.isDirectory()) collectTex(f, out);
            else if (f.isFile() && f.getName().toLowerCase().endsWith(".tex")) out.add(f);
        }
    }

    private static String relative(File root, File f) {
        String base = root.getAbsolutePath();
        String abs = f.getAbsolutePath();
        if (abs.startsWith(base)) {
            String rel = abs.substring(base.length());
            if (rel.startsWith(File.separator)) rel = rel.substring(1);
            return rel.replace(File.separatorChar, '/');
        }
        return f.getName();
    }

    private String metaString(Tex t) {
        return String.format("fmt=%d/img=%d flags=%d TEXB000%d %dx%d bpp=%.2f",
                t.texFormat, t.imageFormat, t.fmtB, t.containerVersion, t.width, t.height, t.texelBytes());
    }

    private String pageFrameString(Tex t) {
        StringBuilder sb = new StringBuilder();
        sb.append("pages=").append(t.pageCount()).append(" mips=[");
        for (int p = 0; p < t.pageCount(); p++) {
            if (p > 0) sb.append(',');
            try { sb.append(t.pageBlockCount(p)); } catch (IOException e) { sb.append('?'); }
        }
        sb.append("] pageDims=[");
        boolean lazy = false;
        for (int p = 0; p < t.pageCount(); p++) {
            if (p > 0) sb.append(',');
            sb.append(t.pageWidth[p]).append('x').append(t.pageHeight[p]);
            try { if (t.isPageLazy(p)) lazy = true; } catch (IOException ignored) { }
        }
        sb.append("] comp=[");
        for (int p = 0; p < t.pageCount(); p++) {
            if (p > 0) sb.append(',');
            try { sb.append(t.pageCompression(p) == 1 ? "lz4" : "raw"); } catch (IOException e) { sb.append('?'); }
        }
        sb.append("] stored=[");
        for (int p = 0; p < t.pageCount(); p++) {
            if (p > 0) sb.append(',');
            try { sb.append(t.pageStoredBytes(p)); } catch (IOException e) { sb.append('?'); }
        }
        sb.append("] unc=[");
        for (int p = 0; p < t.pageCount(); p++) {
            if (p > 0) sb.append(',');
            try { sb.append(t.pageUncompressedBytes(p)); } catch (IOException e) { sb.append('?'); }
        }
        sb.append(']');
        if (lazy) sb.append(" lazyPayload");
        if (t.frameCount > 0) {
            sb.append(" frames=").append(t.frameCount);
            if (t.frameWidth > 0) sb.append(' ').append(t.frameWidth).append('x').append(t.frameHeight);
            sb.append(String.format(" dur=%.3fs", t.frameDur));
        } else if (t.frameDur > 0) {
            sb.append(String.format(" dur=%.3fs", t.frameDur));
        }
        return sb.toString();
    }

    private void checkPeekDecodeAgree(String name, Tex a, Tex b) {
        if (a.width != b.width || a.height != b.height || a.texFormat != b.texFormat
                || a.imageFormat != b.imageFormat || a.containerVersion != b.containerVersion
                || a.pageCount() != b.pageCount() || a.frameCount() != b.frameCount()) {
            failures.add(name + ": peek/decode metadata mismatch");
        }
        if (a.frameDur != b.frameDur) {
            failures.add(name + ": peek/decode frameDur mismatch " + a.frameDur + " vs " + b.frameDur);
        }
    }

    private static int[] cropRegion(int fw, int fh) {
        int w = Math.max(1, Math.min(32, fw / 3));
        int h = Math.max(1, Math.min(32, fh / 3));
        int x = Math.min(Math.max(0, fw / 3), fw - w);
        int y = Math.min(Math.max(0, fh / 3), fh - h);
        return new int[] {x, y, w, h};
    }

    private static int[] copyRegion(int[] full, int fw, int fh, int x, int y, int w, int h) throws IOException {
        if (x < 0 || y < 0 || w <= 0 || h <= 0 || x + w > fw || y + h > fh) throw new IOException("bad crop");
        int[] out = new int[w * h];
        for (int row = 0; row < h; row++) System.arraycopy(full, (y + row) * fw + x, out, row * w, w);
        return out;
    }

    private void writePng(String name, int[] argb, int w, int h) throws IOException {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, w, h, argb, 0, w);
        Path p = outDir.resolve(name);
        ImageIO.write(img, "png", p.toFile());
        pngCount++;
    }

    private static String safe(String name) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == '-') sb.append(c);
            else sb.append('_');
        }
        return sb.toString();
    }

    private static String extensionOf(String path) {
        int i = path.lastIndexOf('.');
        return i >= 0 ? path.substring(i + 1).toLowerCase() : "(none)";
    }

    private static int get(Map<String, Integer> m, String k) {
        Integer v = m.get(k);
        return v == null ? 0 : v;
    }

    private static int get(Map<Integer, Integer> m, Integer k) {
        Integer v = m.get(k);
        return v == null ? 0 : v;
    }

    private static String histString(Map<?, Integer> m) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<?, Integer> e : m.entrySet()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.length() == 0 ? "(empty)" : sb.toString();
    }

    private static String describeTexFormats() {
        return "[0=ARGB8888/raw-RGBA, 1=RGB888, 2=RGB565, 4=DXT5, 5=ETC2/EAC, 6=DXT3, 7=DXT1, 8=RG88, 9=R8/GREY8]";
    }

    private void log(String s) {
        System.out.println(s);
        report.append(s).append('\n');
    }
}