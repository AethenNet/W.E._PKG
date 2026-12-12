package com.we.pkg.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 导出目标与历史记录的唯一入口。
 *
 * <p>目标路由：默认写 MediaStore Downloads 的 {@code Download/WE_pkg}（无需存储权限）；
 * 调过 {@link #setCustomTree(Context, Uri)} 后改走 SAF（ACTION_OPEN_DOCUMENT_TREE 的树 Uri），
 * 在树目录下按 subDir 逐级建目录、建文件，同名文件自动加 _2/_3。</p>
 *
 * <p>所有写入完成后必须调用 {@link #finish(Context, Uri)}（{@link #copyIn} 内部已调）：
 * MediaStore 只在这里清 is_pending，SAF 不需要；两边都会写入一条 {@link HistoryStore} 记录。</p>
 */
public final class Out {
    /** 默认导出目录（MediaStore relative_path 前缀）。 */
    public static final String REL = "Download/WE_pkg";

    private static final String PREFS = "out_target";
    private static final String KEY_TREE = "custom_tree";
    private static final Uri DOWNLOADS = Uri.parse("content://media/external/downloads");
    /** insert 之后等 finish 的 uri 上限，防止调用方漏 finish 时字典无限长。 */
    private static final int PENDING_MAX = 128;

    private static final Object LOCK = new Object();
    /** 自定义树 Uri（null=默认 MediaStore）；treeLoaded 表示是否已从 SharedPreferences 读过。 */
    private static Uri treeUri;
    private static boolean treeLoaded;
    private static String labelCache;
    /** SAF 子目录缓存：subDir 相对路径 → 目录 document Uri。 */
    private static final Map<String, Uri> dirCache = new HashMap<String, Uri>();
    /** SAF 目录已有文件名缓存（小写）→ 同名自动加 _2/_3。 */
    private static final Map<String, Set<String>> childNames = new HashMap<String, Set<String>>();
    /** insert 的 Uri → subDir，finish 写历史记录时拼目录标签。 */
    private static final Map<String, String> pendingSubDirs = new HashMap<String, String>();
    /**
     * 本线程的“文件夹记录”模式栈（可重入）：模式开启时 insert 写文件不再逐条记历史，
     * 由 finishFolder 汇总成一条 kind=folder 记录。ThreadLocal 保证跨线程互不影响。
     */
    private static final ThreadLocal<List<FolderState>> FOLDER_STACK = new ThreadLocal<List<FolderState>>();

    private static final class FolderState {
        final String subDir;

        FolderState(String subDir) {
            this.subDir = subDir == null ? "" : subDir;
        }
    }

    private Out() { }

    public static File cache(Context c, String name) {
        File d = new File(c.getCacheDir(), "work");
        d.mkdirs();
        return new File(d, name);
    }

    public static String stamp() {
        return new java.text.SimpleDateFormat("MMdd_HHmmss", java.util.Locale.US)
                .format(new java.util.Date());
    }

    // ------------------------------------------------------------ 自定义导出目录

    /**
     * 设置自定义导出目录（ACTION_OPEN_DOCUMENT_TREE 返回的树 Uri）。
     * 会 takePersistableUriPermission（读+写）并把字符串存进 SharedPreferences，重启后仍有效。
     * 调用方在 onActivityResult 里拿到 data.getData() 后直接传进来即可。
     */
    public static void setCustomTree(Context c, Uri uri) {
        if (c == null || uri == null) return;
        try {
            c.getContentResolver().takePersistableUriPermission(uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        } catch (Throwable ignored) { }
        try {
            prefs(c).edit().putString(KEY_TREE, uri.toString()).apply();
        } catch (Throwable ignored) { }
        synchronized (LOCK) {
            treeUri = uri;
            treeLoaded = true;
            labelCache = null;
            dirCache.clear();
            childNames.clear();
        }
    }

    /** 恢复默认目录（Download/WE_pkg）：释放持久化权限并删除保存的树 Uri。 */
    public static void clearCustomTree(Context c) {
        Uri old;
        synchronized (LOCK) {
            old = treeUri;
            treeUri = null;
            treeLoaded = true;
            labelCache = null;
            dirCache.clear();
            childNames.clear();
        }
        if (c == null) return;
        if (old == null) old = loadTreeUri(c);
        if (old != null) {
            try {
                c.getContentResolver().releasePersistableUriPermission(old,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Throwable ignored) { }
        }
        try {
            prefs(c).edit().remove(KEY_TREE).apply();
        } catch (Throwable ignored) { }
    }

    /** 当前是否使用自定义目录。 */
    public static boolean hasCustomTree(Context c) {
        return tree(c) != null;
    }

    /** 导出目录的短标签：默认 "Download/WE_pkg"，自定义时取树目录最后一段名字。 */
    public static String targetLabel(Context c) {
        Uri tree = tree(c);
        if (tree == null) return REL;
        synchronized (LOCK) {
            if (labelCache != null) return labelCache;
        }
        String label = "自定义目录";
        try {
            String docId = DocumentsContract.getTreeDocumentId(tree);
            if (docId != null) {
                String s = docId;
                int colon = s.indexOf(':');
                if (colon >= 0) s = s.substring(colon + 1);
                while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
                int slash = s.lastIndexOf('/');
                if (slash >= 0) s = s.substring(slash + 1);
                if (!s.isEmpty()) label = s;
            }
        } catch (Throwable ignored) { }
        synchronized (LOCK) {
            labelCache = label;
        }
        return label;
    }

    // ------------------------------------------------------------ 文件夹记录模式

    /**
     * 开启“文件夹记录”模式（本线程内可重入）：此后本次导出的每个 insert/finish 只写文件，
     * 不再逐条写 HistoryStore；由 {@link #finishFolder} 汇总成一条 kind=folder 记录。
     * 必须在写文件之前、同一个线程调用。批量导出（原图/解包/媒体）用这类记录。
     */
    public static void beginFolder(Context c, String subDirName) {
        List<FolderState> stack = FOLDER_STACK.get();
        if (stack == null) {
            stack = new ArrayList<FolderState>();
            FOLDER_STACK.set(stack);
        }
        stack.add(new FolderState(subDirName));
    }

    /**
     * 结束“文件夹记录”模式并写入一条 kind=folder 的历史记录（name=subDirName，
     * folderRef=默认 REL+"/"+subDirName 或 SAF 目录 document Uri，firstUri=firstFile，
     * itemCount/totalBytes 用传入值）。中途停止/失败时也可以用已写数量调用，记录已写部分。
     * itemCount <= 0 时不产生空记录，只关闭模式。
     */
    public static void finishFolder(Context c, String subDirName, int itemCount, long totalBytes, Uri firstFile) {
        FolderState state = popFolder(subDirName);
        if (c == null || state == null) return;
        if (itemCount <= 0) return;
        String name = state.subDir.isEmpty() ? (subDirName == null ? "" : subDirName) : state.subDir;
        String ref = folderRef(c, name);
        if (ref == null || ref.isEmpty()) return;
        HistoryStore.Rec r = new HistoryStore.Rec();
        r.name = name.isEmpty() ? "导出文件夹" : name;
        r.kind = HistoryStore.KIND_FOLDER;
        r.folderRef = ref;
        r.firstUri = firstFile == null ? "" : firstFile.toString();
        r.itemCount = itemCount;
        r.totalBytes = totalBytes < 0 ? 0 : totalBytes;
        r.sizeBytes = r.totalBytes;
        r.timeMs = System.currentTimeMillis();
        r.mime = "";
        r.dirLabel = targetLabel(c) + (name.isEmpty() ? "" : "/" + name);
        HistoryStore.addFolder(c, r);
    }

    /** 只关闭“文件夹记录”模式，不写历史（用于彻底放弃本次导出）。 */
    public static void abortFolder(Context c) {
        popFolder(null);
    }

    /** 从栈顶（或按名字向下找）弹出一个 FolderState；栈空返回 null。 */
    private static FolderState popFolder(String subDirName) {
        List<FolderState> stack = FOLDER_STACK.get();
        if (stack == null || stack.isEmpty()) return null;
        int idx = stack.size() - 1;
        if (subDirName != null) {
            for (int i = stack.size() - 1; i >= 0; i--) {
                if (subDirName.equals(stack.get(i).subDir)) {
                    idx = i;
                    break;
                }
            }
        }
        FolderState state = stack.remove(idx);
        if (stack.isEmpty()) FOLDER_STACK.remove();
        return state;
    }

    private static boolean inFolderMode() {
        List<FolderState> stack = FOLDER_STACK.get();
        return stack != null && !stack.isEmpty();
    }

    /** 文件夹引用：默认目录用相对路径（REL/subDir）；自定义目录用目录 document Uri。 */
    private static String folderRef(Context c, String subDirName) {
        Uri tree = tree(c);
        if (tree == null) {
            return subDirName == null || subDirName.isEmpty() ? REL : REL + "/" + subDirName;
        }
        try {
            Uri dir = ensureDir(c.getContentResolver(), tree, subDirName == null ? "" : subDirName);
            return dir == null ? null : dir.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------ 写入目标

    /**
     * 创建一个待写文件。默认走 MediaStore（is_pending=1，需 {@link #finish} 收尾）；
     * 自定义目录时走 SAF，在树目录下逐级建 subDir 并 createDocument。返回 null 表示创建失败。
     */
    public static Uri insert(Context c, String subDir, String name, String mime) {
        if (c == null) return null;
        Uri tree = tree(c);
        if (tree != null) return insertSaf(c, tree, subDir, name, mime);
        String safe = safeName(name);
        ContentValues v = new ContentValues();
        v.put("_display_name", safe);
        v.put("mime_type", mime == null ? "application/octet-stream" : mime);
        v.put("relative_path", subDir == null || subDir.isEmpty() ? REL : REL + "/" + subDir);
        v.put("is_pending", 1);
        try {
            Uri uri = c.getContentResolver().insert(DOWNLOADS, v);
            pendingPut(uri, subDir);
            return uri;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 写入结束：MediaStore 清 is_pending（SAF 不需要），并写一条导出历史。
     * 直接使用 insert + 自己开流写文件的调用方，写完必须调这里，否则文件在相册/历史里不可见。
     */
    public static void finish(Context c, Uri uri) {
        if (c == null || uri == null) return;
        String subDir;
        synchronized (LOCK) {
            subDir = pendingSubDirs.remove(uri.toString());
        }
        try {
            if (isMediaStore(uri)) {
                ContentValues done = new ContentValues();
                done.put("is_pending", 0);
                try {
                    c.getContentResolver().update(uri, done, null, null);
                } catch (Throwable ignored) { }
            }
            if (!inFolderMode()) record(c, uri, subDir);
        } catch (Throwable ignored) { }
    }

    /**
     * 把本地文件复制到导出目录（insert → 写流 → finish，自动支持自定义目录与历史记录），
     * 并返回写出的目标 Uri（文件夹记录需要 firstUri 时用）。
     */
    public static Uri copyInUri(Context c, File src, String subDir, String name, String mime) throws IOException {
        Uri uri = insert(c, subDir, name, mime);
        if (uri == null) throw new IOException("无法创建输出文件: " + name);
        boolean ok = false;
        OutputStream os = null;
        try {
            os = c.getContentResolver().openOutputStream(uri);
            if (os == null) throw new IOException("无法打开输出流: " + name);
            FileInputStream is = new FileInputStream(src);
            try {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                os.flush();
            } finally {
                try {
                    is.close();
                } catch (IOException ignored) { }
            }
            ok = true;
        } finally {
            if (os != null) {
                try {
                    os.close();
                } catch (IOException ignored) { }
            }
            if (ok) {
                finish(c, uri);
            } else {
                deleteQuietly(c, uri);
            }
        }
        return uri;
    }

    /** 把本地文件复制到导出目录（copyInUri 的无返回值版本）。 */
    public static void copyIn(Context c, File src, String subDir, String name, String mime) throws IOException {
        copyInUri(c, src, subDir, name, mime);
    }

    // ------------------------------------------------------------ SAF 实现

    private static Uri insertSaf(Context c, Uri tree, String subDir, String name, String mime) {
        try {
            ContentResolver cr = c.getContentResolver();
            Uri dir = ensureDir(cr, tree, subDir);
            if (dir == null) return null;
            String m = mime == null || mime.isEmpty() ? "application/octet-stream" : mime;
            for (int attempt = 0; attempt < 3; attempt++) {
                String candidate = uniqueChildName(cr, tree, dir, name);
                Uri doc = null;
                try {
                    doc = DocumentsContract.createDocument(cr, dir, m, candidate);
                } catch (Throwable ignored) { }
                if (doc != null) {
                    pendingPut(doc, subDir);
                    return doc;
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** subDir（如 "名字_原图/sub"）逐级找/建目录，返回最后一层目录的 document Uri。 */
    private static Uri ensureDir(ContentResolver cr, Uri tree, String subDir) {
        try {
            Uri cur = DocumentsContract.buildDocumentUriUsingTree(tree,
                    DocumentsContract.getTreeDocumentId(tree));
            if (subDir == null || subDir.isEmpty()) return cur;
            StringBuilder key = new StringBuilder();
            String norm = subDir;
            String[] parts = norm.split("/");
            for (int i = 0; i < parts.length; i++) {
                String seg = parts[i] == null ? "" : parts[i].trim();
                if (seg.isEmpty()) continue;
                key.append('/').append(seg);
                String cacheKey = key.toString();
                Uri cached = dirGet(cacheKey);
                if (cached != null) {
                    cur = cached;
                    continue;
                }
                Uri child = findChild(cr, tree, cur, seg, true);
                if (child == null) {
                    try {
                        child = DocumentsContract.createDocument(cr, cur,
                                DocumentsContract.Document.MIME_TYPE_DIR, safeName(seg));
                    } catch (Throwable ignored) { }
                    if (child == null) child = findChild(cr, tree, cur, seg, true);
                }
                if (child == null) return null;
                dirPut(cacheKey, child);
                cur = child;
            }
            return cur;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 在 parent 下按显示名找子项（dirOnly=true 只找目录）。 */
    private static Uri findChild(ContentResolver cr, Uri tree, Uri parent, String name, boolean dirOnly) {
        if (name == null || name.isEmpty()) return null;
        Cursor c = null;
        try {
            String parentId = DocumentsContract.getDocumentId(parent);
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
            c = cr.query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null);
            if (c == null) return null;
            while (c.moveToNext()) {
                String n = c.getString(1);
                if (n == null || !n.equals(name)) continue;
                String mime = c.isNull(2) ? null : c.getString(2);
                if (dirOnly && !DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) continue;
                String id = c.getString(0);
                if (id == null) continue;
                return DocumentsContract.buildDocumentUriUsingTree(tree, id);
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) { }
            }
        }
        return null;
    }

    /** 目录下已有文件名集合（小写），首次查询后缓存。查询失败时返回空集合。 */
    private static Set<String> childNames(ContentResolver cr, Uri tree, Uri dir) {
        String key = dir.toString();
        synchronized (LOCK) {
            Set<String> cached = childNames.get(key);
            if (cached != null) return cached;
        }
        Set<String> names = new HashSet<String>();
        Cursor c = null;
        try {
            String dirId = DocumentsContract.getDocumentId(dir);
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, dirId);
            c = cr.query(children, new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                    null, null, null);
            if (c != null) {
                while (c.moveToNext()) {
                    String n = c.getString(0);
                    if (n != null && !n.isEmpty()) names.add(n.toLowerCase(Locale.ROOT));
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) {
                try {
                    c.close();
                } catch (Throwable ignored) { }
            }
        }
        synchronized (LOCK) {
            childNames.put(key, names);
        }
        return names;
    }

    /** 同名自动加 _2/_3（同时把结果记进缓存，避免同批次重复）。 */
    private static String uniqueChildName(ContentResolver cr, Uri tree, Uri dir, String name) {
        String safe = safeName(name);
        Set<String> used = childNames(cr, tree, dir);
        String stem = safe;
        String ext = "";
        int dot = safe.lastIndexOf('.');
        if (dot > 0) {
            stem = safe.substring(0, dot);
            ext = safe.substring(dot);
        }
        synchronized (LOCK) {
            String candidate = safe;
            int i = 2;
            while (used.contains(candidate.toLowerCase(Locale.ROOT))) {
                candidate = stem + "_" + i + ext;
                i++;
            }
            used.add(candidate.toLowerCase(Locale.ROOT));
            return candidate;
        }
    }

    // ------------------------------------------------------------ 历史记录

    /** 从目标 Uri 查显示名/MIME/大小，写一条 HistoryStore 记录。 */
    private static void record(Context c, Uri uri, String subDir) {
        Cursor q = null;
        try {
            ContentResolver cr = c.getContentResolver();
            String name = null;
            String mime = null;
            long size = 0;
            if (isMediaStore(uri)) {
                q = cr.query(uri, new String[]{
                        OpenableColumns.DISPLAY_NAME, "mime_type", OpenableColumns.SIZE}, null, null, null);
            } else {
                q = cr.query(uri, new String[]{
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_SIZE}, null, null, null);
            }
            if (q != null && q.moveToFirst()) {
                name = q.isNull(0) ? null : q.getString(0);
                mime = q.isNull(1) ? null : q.getString(1);
                size = q.isNull(2) ? 0 : q.getLong(2);
            }
            if (name == null || name.isEmpty()) name = lastSegment(uri);
            if (mime == null || mime.isEmpty()) mime = guessMime(name);
            String label = targetLabel(c);
            if (subDir != null && !subDir.isEmpty()) label = label + "/" + subDir;
            HistoryStore.add(c, name, uri.toString(), mime, HistoryStore.kindOf(mime),
                    size, System.currentTimeMillis(), label);
        } catch (Throwable ignored) {
        } finally {
            if (q != null) {
                try {
                    q.close();
                } catch (Throwable ignored) { }
            }
        }
    }

    // ------------------------------------------------------------ 小工具

    private static void pendingPut(Uri uri, String subDir) {
        if (uri == null) return;
        synchronized (LOCK) {
            if (pendingSubDirs.size() >= PENDING_MAX) pendingSubDirs.clear();
            pendingSubDirs.put(uri.toString(), subDir == null ? "" : subDir);
        }
    }

    private static void deleteQuietly(Context c, Uri uri) {
        if (c == null || uri == null) return;
        synchronized (LOCK) {
            pendingSubDirs.remove(uri.toString());
        }
        try {
            c.getContentResolver().delete(uri, null, null);
        } catch (Throwable ignored) { }
    }

    private static Uri dirGet(String key) {
        synchronized (LOCK) {
            return dirCache.get(key);
        }
    }

    private static void dirPut(String key, Uri uri) {
        synchronized (LOCK) {
            dirCache.put(key, uri);
        }
    }

    private static boolean isMediaStore(Uri uri) {
        return uri != null && "content".equals(uri.getScheme()) && "media".equals(uri.getAuthority());
    }

    private static String lastSegment(Uri uri) {
        try {
            String s = uri.getLastPathSegment();
            if (s != null && !s.isEmpty()) return Uri.decode(s);
        } catch (Throwable ignored) { }
        return "file";
    }

    private static String guessMime(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }

    /** 文件名安全化：去掉路径分隔符与文件系统非法字符（保留中文），空则给 file。 */
    private static String safeName(String s) {
        if (s == null || s.trim().isEmpty()) return "file";
        StringBuilder b = new StringBuilder();
        String in = s.trim();
        for (int i = 0; i < in.length(); i++) {
            char ch = in.charAt(i);
            if (ch == '/' || ch == (char) 92 || ch == ':' || ch == '*' || ch == '?'
                    || ch == '"' || ch == '<' || ch == '>' || ch == '|' || ch < 0x20) {
                b.append('_');
            } else {
                b.append(ch);
            }
        }
        String out = b.toString().trim();
        while (out.startsWith(".")) out = out.substring(1);
        return out.isEmpty() ? "file" : out;
    }

    private static Uri tree(Context c) {
        synchronized (LOCK) {
            if (!treeLoaded) {
                treeUri = loadTreeUri(c);
                treeLoaded = true;
            }
            return treeUri;
        }
    }

    private static Uri loadTreeUri(Context c) {
        if (c == null) return null;
        try {
            String s = prefs(c).getString(KEY_TREE, null);
            if (s != null && !s.isEmpty()) return Uri.parse(s);
        } catch (Throwable ignored) { }
        return null;
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
