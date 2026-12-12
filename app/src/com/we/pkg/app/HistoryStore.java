package com.we.pkg.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 导出历史（本机 App 私有目录 filesDir/history.json，不涉及任何权限）。
 *
 * <p>记录字段：显示名、Uri、MIME、kind（video/image/file）、字节数、时间、目录标签。
 * 最多 {@value #MAX_RECORDS} 条，最新在前；全部读写 synchronized；JSON 损坏时自动重置为空。</p>
 *
 * <p>UI 用法：{@link #list(Context)} 取列表 → 逐条 {@link #thumb(Context, Rec, int)} 取缩略图；
 * {@link #clear(Context)} 清空。缩略图为同步解码，建议放后台线程或用小尺寸（px）。</p>
 *
 * <p>删除/撤销：{@link #find(Context, String)} 确认记录还在；{@link #deleteEntry(Context, Rec)}
 * 删除记录对应内容（单文件或 kind=folder 递归删整个文件夹，不改 JSON）；{@link #deleteFile(Context, Rec)}
 * 只删单个文件；{@link #remove(Context, Rec)} 只移除记录；{@link #restore(Context, Rec, int)}
 * 把记录插回原下标（去重、限上限），用于"撤销"。全部 synchronized。</p>
 *
 * <p>文件夹条目：一次批量导出（原图/解包/媒体）可用 {@link #addFolder(Context, Rec)} 只记一条
 * kind={@link #KIND_FOLDER} 的记录，folderRef 指向文件夹；缩略图取 firstUri 的首帧。</p>
 */
public final class HistoryStore {
    public static final String KIND_VIDEO = "video";
    public static final String KIND_IMAGE = "image";
    public static final String KIND_FILE = "file";
    /** 文件夹条目：一次批量导出（原图/解包/媒体）只记一条，folderRef 指向整个文件夹。 */
    public static final String KIND_FOLDER = "folder";

    /** 最多保留的记录条数。 */
    public static final int MAX_RECORDS = 200;

    private static final String FILE_NAME = "history.json";
    private static final String TMP_NAME = "history.json.tmp";
    private static final long MAX_FILE_BYTES = 4L * 1024 * 1024;
    private static final Object LOCK = new Object();

    /** 一条导出记录。字段全部 public，UI 直接读。 */
    public static final class Rec {
        public String name;
        /** 输出文件的 content:// Uri 字符串（MediaStore 或 SAF document）。 */
        public String uriString;
        public String mime;
        /** {@link #KIND_VIDEO} / {@link #KIND_IMAGE} / {@link #KIND_FILE}。 */
        public String kind;
        public long sizeBytes;
        public long timeMs;
        /** 目录标签，如 Download/WE_pkg 或自定义目录名（+子目录）。 */
        public String dirLabel;
        /** kind=folder 时的文件夹引用：默认是 Download/WE_pkg 下的相对路径，SAF 是目录 document Uri。 */
        public String folderRef;
        /** kind=folder 时的缩略图来源（首个 image/video 的 Uri 字符串，可为空）。 */
        public String firstUri;
        /** kind=folder 时文件夹内文件数。 */
        public int itemCount;
        /** kind=folder 时文件夹内文件总字节数。 */
        public long totalBytes;
    }

    private HistoryStore() { }

    /** mime → kind（video/、image/ 前缀，其余 file）。 */
    public static String kindOf(String mime) {
        if (mime == null) return KIND_FILE;
        String m = mime.toLowerCase(Locale.ROOT);
        if (m.startsWith("video/")) return KIND_VIDEO;
        if (m.startsWith("image/")) return KIND_IMAGE;
        return KIND_FILE;
    }

    /** 加一条记录（按 uriString 去重：同一文件重复完成只保留最新一条；超过上限丢最旧）。 */
    public static void add(Context ctx, String name, String uriString, String mime,
                           String kind, long sizeBytes, long timeMs, String dirLabel) {
        if (ctx == null || uriString == null || uriString.isEmpty()) return;
        Rec r = new Rec();
        r.name = name == null || name.trim().isEmpty() ? "未命名" : name;
        r.uriString = uriString;
        r.mime = mime == null ? "" : mime;
        r.kind = kind == null || kind.isEmpty() ? kindOf(mime) : kind;
        r.sizeBytes = sizeBytes < 0 ? 0 : sizeBytes;
        r.timeMs = timeMs <= 0 ? System.currentTimeMillis() : timeMs;
        r.dirLabel = dirLabel == null ? "" : dirLabel;
        synchronized (LOCK) {
            List<Rec> list = load(ctx);
            for (int i = list.size() - 1; i >= 0; i--) {
                if (uriString.equals(list.get(i).uriString)) list.remove(i);
            }
            list.add(0, r);
            while (list.size() > MAX_RECORDS) list.remove(list.size() - 1);
            save(ctx, list);
        }
    }

    /** 加一条记录（Rec 版本）。 */
    public static void add(Context ctx, Rec rec) {
        if (rec == null) return;
        add(ctx, rec.name, rec.uriString, rec.mime, rec.kind, rec.sizeBytes, rec.timeMs, rec.dirLabel);
    }

    /**
     * 加一条文件夹记录（与 add 同一存储，kind 强制 {@link #KIND_FOLDER}）：
     * name=folder 名、folderRef=文件夹引用、firstUri=缩略图来源、itemCount/totalBytes=汇总。
     * 同一 folderRef 的旧记录会被替换（去重后插到最前）。
     */
    public static void addFolder(Context ctx, Rec rec) {
        if (ctx == null || rec == null) return;
        Rec r = normalized(rec);
        r.kind = KIND_FOLDER;
        String key = !r.folderRef.isEmpty() ? r.folderRef : r.uriString;
        synchronized (LOCK) {
            List<Rec> list = load(ctx);
            if (!key.isEmpty()) {
                for (int i = list.size() - 1; i >= 0; i--) {
                    Rec old = list.get(i);
                    String oldKey = entryKey(old);
                    if (key.equals(oldKey)) list.remove(i);
                }
            }
            list.add(0, r);
            while (list.size() > MAX_RECORDS) list.remove(list.size() - 1);
            save(ctx, list);
        }
    }

    /**
     * 删除一条记录对应的实际内容（不改 history.json，调用方按需再 {@link #remove}）：
     * kind=folder 时递归删整个文件夹（SAF document 树按 document Uri 枚举递归；
     * 默认目录按 MediaStore relative_path 前缀查询后逐条删）；其它 kind 走 {@link #deleteFile}。
     * 全部删除成功返回 true；有失败返回 false；异常一律 catch 并写一条 Log，不抛。
     */
    /** Files/documents removed by the most recent deleteEntry() call (diagnostics). */
    public static volatile int lastDeletedCount = 0;

    public static boolean deleteEntry(Context ctx, Rec rec) {
        lastDeletedCount = 0;
        if (ctx == null || rec == null) return false;
        if (!KIND_FOLDER.equals(rec.kind)) return deleteFile(ctx, rec);
        String ref = rec.folderRef == null ? "" : rec.folderRef.trim();
        if (ref.isEmpty()) {
            logWarn("文件夹记录没有 folderRef，无法删除: " + rec.name);
            return false;
        }
        if (ref.startsWith("content://")) return deleteSafFolder(ctx, ref);
        return deleteMediaFolder(ctx, ref);
    }

    /**
     * 只从 history.json 移除一条记录（不删实际文件）：优先按 uriString 匹配；
     * uriString 为空时按 timeMs + name 匹配。同步、线程安全；找不到时不写盘。
     */
    public static void remove(Context ctx, Rec rec) {
        if (ctx == null || rec == null) return;
        synchronized (LOCK) {
            List<Rec> list = load(ctx);
            boolean changed = false;
            String uri = rec.uriString == null ? "" : rec.uriString;
            if (!uri.isEmpty()) {
                for (int i = list.size() - 1; i >= 0; i--) {
                    if (uri.equals(list.get(i).uriString)) {
                        list.remove(i);
                        changed = true;
                    }
                }
            }
            if (!changed) {
                for (int i = list.size() - 1; i >= 0; i--) {
                    Rec r = list.get(i);
                    if (r.timeMs == rec.timeMs && sameName(r.name, rec.name)) {
                        list.remove(i);
                        changed = true;
                        break;
                    }
                }
            }
            if (changed) save(ctx, list);
        }
    }

    /** 按 uriString 找一条记录（删除/撤销前确认还在）；找不到返回 null。 */
    public static Rec find(Context ctx, String uriString) {
        if (ctx == null || uriString == null || uriString.isEmpty()) return null;
        synchronized (LOCK) {
            List<Rec> list = load(ctx);
            for (int i = 0; i < list.size(); i++) {
                if (uriString.equals(list.get(i).uriString)) return list.get(i);
            }
        }
        return null;
    }

    /**
     * 撤销：把记录插回原位置（index 为原列表下标，越界自动收敛到 0..size）。
     * 同一 uriString 已存在时先去重再插入，保持顺序与 {@value #MAX_RECORDS} 条上限。
     */
    public static void restore(Context ctx, Rec rec, int index) {
        addAt(ctx, rec, index);
    }

    /** {@link #restore(Context, Rec, int)} 的别名。 */
    public static void addAt(Context ctx, Rec rec, int index) {
        if (ctx == null || rec == null) return;
        Rec r = normalized(rec);
        synchronized (LOCK) {
            List<Rec> list = load(ctx);
            for (int i = list.size() - 1; i >= 0; i--) {
                Rec o = list.get(i);
                boolean same = false;
                if (!r.uriString.isEmpty() && r.uriString.equals(o.uriString)) same = true;
                if (!same && !r.folderRef.isEmpty() && r.folderRef.equals(o.folderRef)) same = true;
                if (!same && r.timeMs == o.timeMs && sameName(r.name, o.name)) same = true;
                if (same) list.remove(i);
            }
            int at = index;
            if (at < 0) at = 0;
            if (at > list.size()) at = list.size();
            list.add(at, r);
            while (list.size() > MAX_RECORDS) list.remove(list.size() - 1);
            save(ctx, list);
        }
    }

    /**
     * 删除记录对应的实际文件（不改 history.json，调用方按需再 {@link #remove}）：
     * 先 ContentResolver.delete；失败再对 SAF document Uri 尝试 DocumentsContract.deleteDocument。
     * 都失败返回 false（调用方决定怎么提示）；所有异常一律 catch。
     */
    public static boolean deleteFile(Context ctx, Rec rec) {
        if (ctx == null || rec == null) return false;
        String s = rec.uriString == null ? "" : rec.uriString;
        if (s.isEmpty()) return false;
        Uri uri;
        try {
            uri = Uri.parse(s);
        } catch (Throwable t) {
            return false;
        }
        ContentResolver cr = ctx.getContentResolver();
        try {
            if (cr.delete(uri, null, null) > 0) return true;
        } catch (Throwable ignored) { }
        try {
            if (DocumentsContract.isDocumentUri(ctx, uri)) {
                if (DocumentsContract.deleteDocument(cr, uri)) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** 文件夹记录的唯一键：优先 folderRef，其次 uriString。 */
    private static String entryKey(Rec r) {
        if (r == null) return "";
        if (r.folderRef != null && !r.folderRef.isEmpty()) return r.folderRef;
        return r.uriString == null ? "" : r.uriString;
    }

    /** folder 缩略图：firstUri 先按图片解，失败再按视频首帧。 */
    private static Bitmap folderThumb(Context ctx, String firstUri, int target) {
        if (firstUri == null || firstUri.isEmpty()) return null;
        try {
            Uri uri = Uri.parse(firstUri);
            Bitmap bmp = null;
            try {
                bmp = imageThumb(ctx, uri, target);
            } catch (Throwable ignored) { }
            if (bmp != null) return bmp;
            return videoThumb(ctx, uri, target);
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------ 文件夹删除

    private static boolean deleteSafFolder(Context ctx, String ref) {
        try {
            Uri uri = Uri.parse(ref);
            return deleteDocumentTree(ctx, ctx.getContentResolver(), uri);
        } catch (Throwable t) {
            logWarn("SAF 文件夹删除失败 " + ref + " -> " + t);
            return false;
        }
    }

    /** 递归删 document 树：先删子项，再删目录本身；任何一个失败都记 false。 */
    private static boolean deleteDocumentTree(Context ctx, ContentResolver cr, Uri doc) {
        boolean ok = true;
        try {
            if (isDirectoryDoc(cr, doc)) {
                List<Uri> children = listChildren(cr, doc);
                for (int i = 0; i < children.size(); i++) {
                    if (!deleteDocumentTree(ctx, cr, children.get(i))) ok = false;
                }
            }
        } catch (Throwable t) {
            ok = false;
            logWarn("枚举 SAF 子项失败 " + doc + " -> " + t);
        }
        try {
            if (DocumentsContract.deleteDocument(cr, doc)) lastDeletedCount++;
            else ok = false;
        } catch (Throwable t) {
            ok = false;
            logWarn("删除 SAF 文档失败 " + doc + " -> " + t);
        }
        return ok;
    }

    private static boolean isDirectoryDoc(ContentResolver cr, Uri doc) {
        Cursor c = null;
        try {
            c = cr.query(doc, new String[]{DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null);
            if (c != null && c.moveToFirst()) {
                return DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(0));
            }
        } catch (Throwable ignored) {
        } finally {
            closeQuietly(c);
        }
        return false;
    }

    /** 列出 SAF 目录下的直接子项（document Uri）。父 Uri 必须是树内 document Uri。 */
    private static List<Uri> listChildren(ContentResolver cr, Uri doc) {
        List<Uri> out = new ArrayList<Uri>();
        String treeId;
        try {
            treeId = DocumentsContract.getTreeDocumentId(doc);
        } catch (Throwable t) {
            // A plain document Uri has no tree id; derive it from "primary:Download/...".
            try {
                String docId = DocumentsContract.getDocumentId(doc);
                int colon = docId == null ? -1 : docId.indexOf(0x3a);
                treeId = colon > 0 ? docId.substring(0, colon + 1) : null;
            } catch (Throwable t2) {
                treeId = null;
            }
            if (treeId == null) return out;
        }
        Uri tree;
        try {
            tree = DocumentsContract.buildTreeDocumentUri(doc.getAuthority(), treeId);
        } catch (Throwable t) {
            return out;
        }
        Cursor c = null;
        try {
            String docId = DocumentsContract.getDocumentId(doc);
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
            c = cr.query(children, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID},
                    null, null, null);
            if (c != null) {
                while (c.moveToNext()) {
                    String id = c.getString(0);
                    if (id != null && !id.isEmpty()) {
                        out.add(DocumentsContract.buildDocumentUriUsingTree(tree, id));
                    }
                }
            }
        } catch (Throwable t) {
            logWarn("查询 SAF 子项失败 " + doc + " -> " + t);
        } finally {
            closeQuietly(c);
        }
        return out;
    }

    /** 默认目录：按 relative_path 前缀查 MediaStore Downloads 的文件夹内容并逐条删除。 */
    private static boolean deleteMediaFolder(Context ctx, String ref) {
        boolean ok = true;
        Cursor c = null;
        try {
            Uri downloads = Uri.parse("content://media/external/downloads");
            ContentResolver cr = ctx.getContentResolver();
            // MediaStore may store RELATIVE_PATH with a trailing slash and nested files use
            // "ref/sub/...", so match all three shapes; fall back to a parent-prefix scan.
            String r0 = ref.endsWith("/") ? ref.substring(0, ref.length() - 1) : ref;
            c = cr.query(downloads, new String[]{"_id"},
                    "relative_path = ? OR relative_path = ? OR relative_path LIKE ?",
                    new String[]{r0, r0 + "/", r0 + "/%"}, null);
            if (c != null) {
                while (c.moveToNext()) {
                    Uri uri = ContentUris.withAppendedId(downloads, c.getLong(0));
                    try {
                        if (cr.delete(uri, null, null) > 0) lastDeletedCount++;
                        else ok = false;
                    } catch (Throwable t) {
                        ok = false;
                        logWarn("删除文件失败 " + uri + " -> " + t);
                    }
                }
            }
            if (lastDeletedCount == 0) {
                int slash = r0.lastIndexOf(0x2f);
                String parent = slash > 0 ? r0.substring(0, slash) : "Download";
                Cursor c2 = null;
                try {
                    c2 = cr.query(downloads, new String[]{"_id", "relative_path"},
                            "relative_path LIKE ?", new String[]{parent + "/%"}, null);
                    if (c2 != null) {
                        while (c2.moveToNext()) {
                            String rp = c2.getString(1);
                            if (rp == null) continue;
                            String rr = rp.endsWith("/") ? rp.substring(0, rp.length() - 1) : rp;
                            if (!rr.equals(r0) && !rr.startsWith(r0 + "/")) continue;
                            Uri uri = ContentUris.withAppendedId(downloads, c2.getLong(0));
                            try {
                                if (cr.delete(uri, null, null) > 0) lastDeletedCount++;
                                else ok = false;
                            } catch (Throwable t) {
                                ok = false;
                                logWarn("删除文件失败(回退) " + uri + " -> " + t);
                            }
                        }
                    }
                } catch (Throwable t) {
                    logWarn("回退查询文件夹失败 " + ref + " -> " + t);
                } finally {
                    closeQuietly(c2);
                }
            }
        } catch (Throwable t) {
            ok = false;
            logWarn("查询 MediaStore 文件夹失败 " + ref + " -> " + t);
        } finally {
            closeQuietly(c);
        }
        removeEmptyDirs(ref);
        return ok;
    }

    private static boolean removeEmptyDirs(String ref) {
        try {
            java.io.File ext = android.os.Environment.getExternalStorageDirectory();
            java.io.File dir = new java.io.File(ext, ref);
            deleteTree(dir);
            return !dir.exists();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean deleteTree(java.io.File f) {
        try {
            if (f == null || !f.exists()) return true;
            java.io.File[] kids = f.listFiles();
            boolean ok = true;
            if (kids != null) {
                for (int i = 0; i < kids.length; i++) {
                    if (kids[i].isDirectory()) ok &= deleteTree(kids[i]);
                    else ok &= kids[i].delete();
                }
            }
            return ok & f.delete();
        } catch (Throwable t) {
            return false;
        }
    }

    private static void logWarn(String msg) {
        try {
            Log.w("HistoryStore", msg);
        } catch (Throwable ignored) { }
    }

    /** 记录副本 + 默认值补全（撤销插回时用，避免和调用方对象共享字段）。 */
    private static Rec normalized(Rec rec) {
        Rec r = new Rec();
        r.name = rec.name == null || rec.name.trim().isEmpty() ? "未命名" : rec.name;
        r.uriString = rec.uriString == null ? "" : rec.uriString;
        r.mime = rec.mime == null ? "" : rec.mime;
        r.kind = rec.kind == null || rec.kind.isEmpty() ? kindOf(rec.mime) : rec.kind;
        r.sizeBytes = rec.sizeBytes < 0 ? 0 : rec.sizeBytes;
        r.timeMs = rec.timeMs <= 0 ? System.currentTimeMillis() : rec.timeMs;
        r.dirLabel = rec.dirLabel == null ? "" : rec.dirLabel;
        r.folderRef = rec.folderRef == null ? "" : rec.folderRef;
        r.firstUri = rec.firstUri == null ? "" : rec.firstUri;
        r.itemCount = rec.itemCount < 0 ? 0 : rec.itemCount;
        r.totalBytes = rec.totalBytes < 0 ? 0 : rec.totalBytes;
        return r;
    }

    private static boolean sameName(String a, String b) {
        if (a == null) return b == null;
        return a.equals(b);
    }

    /** 历史列表，最新在前；文件不存在或损坏时返回空表（损坏文件会被删掉）。 */
    public static List<Rec> list(Context ctx) {
        synchronized (LOCK) {
            return load(ctx);
        }
    }

    /** 清空历史（删除 JSON 文件）。 */
    public static void clear(Context ctx) {
        synchronized (LOCK) {
            if (ctx == null) return;
            try {
                File f = file(ctx);
                if (f.exists() && !f.delete()) f.deleteOnExit();
            } catch (Throwable ignored) { }
            try {
                File t = new File(ctx.getFilesDir(), TMP_NAME);
                if (t.exists() && !t.delete()) t.deleteOnExit();
            } catch (Throwable ignored) { }
        }
    }

    /**
     * 取缩略图：image 用 BitmapFactory（inSampleSize 降采样）；video 用 MediaMetadataRetriever
     * 取第 0 帧。失败返回 null，不抛异常。调用方负责在不用时 recycle（返回的 Bitmap 由调用方持有）。
     */
    public static Bitmap thumb(Context ctx, Rec rec, int px) {
        if (ctx == null || rec == null) return null;
        int target = px <= 0 ? 160 : px;
        try {
            if (KIND_FOLDER.equals(rec.kind)) return folderThumb(ctx, rec.firstUri, target);
            Uri uri = Uri.parse(rec.uriString);
            if (KIND_IMAGE.equals(rec.kind)) return imageThumb(ctx, uri, target);
            if (KIND_VIDEO.equals(rec.kind)) return videoThumb(ctx, uri, target);
        } catch (Throwable ignored) { }
        return null;
    }

    // ------------------------------------------------------------ JSON

    private static File file(Context c) {
        return new File(c.getFilesDir(), FILE_NAME);
    }

    private static List<Rec> load(Context c) {
        List<Rec> out = new ArrayList<Rec>();
        if (c == null) return out;
        File f = file(c);
        if (!f.isFile()) return out;
        byte[] data;
        try {
            data = readAll(f);
        } catch (Throwable t) {
            return out;
        }
        try {
            JSONArray arr = new JSONArray(new String(data, StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length() && out.size() < MAX_RECORDS; i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Rec r = new Rec();
                r.name = o.optString("name", "");
                r.uriString = o.optString("uri", "");
                r.mime = o.optString("mime", "");
                r.kind = o.optString("kind", kindOf(r.mime));
                r.sizeBytes = o.optLong("size", 0);
                r.timeMs = o.optLong("time", 0);
                r.dirLabel = o.optString("dir", "");
                r.folderRef = o.optString("folder", "");
                r.firstUri = o.optString("first", "");
                r.itemCount = o.optInt("count", 0);
                r.totalBytes = o.optLong("bytes", 0);
                if (r.uriString.isEmpty() && r.folderRef.isEmpty()) continue;
                out.add(r);
            }
        } catch (Throwable t) {
            // 损坏：重置（删除文件，返回空表）
            out.clear();
            try {
                if (f.exists() && !f.delete()) f.deleteOnExit();
            } catch (Throwable ignored) { }
        }
        return out;
    }

    private static void save(Context c, List<Rec> list) {
        File f = file(c);
        File tmp = new File(c.getFilesDir(), TMP_NAME);
        try {
            JSONArray arr = new JSONArray();
            for (Rec r : list) {
                JSONObject o = new JSONObject();
                o.put("name", r.name == null ? "" : r.name);
                o.put("uri", r.uriString == null ? "" : r.uriString);
                o.put("mime", r.mime == null ? "" : r.mime);
                o.put("kind", r.kind == null ? KIND_FILE : r.kind);
                o.put("size", r.sizeBytes);
                o.put("time", r.timeMs);
                o.put("dir", r.dirLabel == null ? "" : r.dirLabel);
                o.put("folder", r.folderRef == null ? "" : r.folderRef);
                o.put("first", r.firstUri == null ? "" : r.firstUri);
                o.put("count", r.itemCount);
                o.put("bytes", r.totalBytes);
                arr.put(o);
            }
            byte[] data = arr.toString().getBytes(StandardCharsets.UTF_8);
            FileOutputStream os = new FileOutputStream(tmp);
            try {
                os.write(data);
                os.flush();
            } finally {
                os.close();
            }
            if (f.exists() && !f.delete()) {
                // 继续尝试 rename，失败再直接覆盖写
            }
            if (!tmp.renameTo(f)) {
                FileOutputStream os2 = new FileOutputStream(f);
                try {
                    os2.write(data);
                    os2.flush();
                } finally {
                    os2.close();
                }
                if (tmp.exists() && !tmp.delete()) tmp.deleteOnExit();
            }
        } catch (Throwable t) {
            try {
                if (tmp.exists() && !tmp.delete()) tmp.deleteOnExit();
            } catch (Throwable ignored) { }
        }
    }

    private static byte[] readAll(File f) throws Exception {
        long len = f.length();
        if (len <= 0 || len > MAX_FILE_BYTES) throw new Exception("history size " + len);
        byte[] out = new byte[(int) len];
        FileInputStream is = new FileInputStream(f);
        try {
            int off = 0;
            while (off < out.length) {
                int n = is.read(out, off, out.length - off);
                if (n <= 0) break;
                off += n;
            }
            if (off != out.length) throw new Exception("history truncated");
            return out;
        } finally {
            is.close();
        }
    }

    // ------------------------------------------------------------ thumbs

    private static Bitmap imageThumb(Context ctx, Uri uri, int target) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        InputStream is = ctx.getContentResolver().openInputStream(uri);
        if (is == null) return null;
        try {
            BitmapFactory.decodeStream(is, null, o);
        } finally {
            closeQuietly(is);
        }
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        o.inJustDecodeBounds = false;
        o.inSampleSize = sampleSize(o.outWidth, o.outHeight, target);
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        is = ctx.getContentResolver().openInputStream(uri);
        if (is == null) return null;
        Bitmap bmp;
        try {
            bmp = BitmapFactory.decodeStream(is, null, o);
        } finally {
            closeQuietly(is);
        }
        return scaleDown(bmp, target);
    }

    private static Bitmap videoThumb(Context ctx, Uri uri, int target) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(ctx, uri);
            return scaleDown(mmr.getFrameAtTime(0), target);
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                mmr.release();
            } catch (Throwable ignored) { }
        }
    }

    private static int sampleSize(int w, int h, int target) {
        int sample = 1;
        while (w / (sample * 2) >= target && h / (sample * 2) >= target) sample *= 2;
        return sample;
    }

    private static Bitmap scaleDown(Bitmap src, int target) {
        if (src == null) return null;
        int w = src.getWidth(), h = src.getHeight();
        int max = Math.max(w, h);
        if (max <= target || w <= 0 || h <= 0) return src;
        float s = target / (float) max;
        Bitmap out = Bitmap.createScaledBitmap(src,
                Math.max(1, Math.round(w * s)), Math.max(1, Math.round(h * s)), true);
        if (out != src) src.recycle();
        return out;
    }

    private static void closeQuietly(InputStream is) {
        if (is == null) return;
        try {
            is.close();
        } catch (Throwable ignored) { }
    }

    private static void closeQuietly(Cursor c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Throwable ignored) { }
    }
}
