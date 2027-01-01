package org.higurashi.aplus.lab;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

public final class TreeData {
    private static final String STREAMING_ASSETS = "StreamingAssets";
    private static final String DLL_PATH = "Managed/Assembly-CSharp.dll";
    private static final String[] SCRIPT_DIRS_WITH_CHINESE = {
            "CompiledChineseScripts", "CompiledUpdateScripts", "CompiledScripts"
    };
    private static final String[] SCRIPT_DIRS_NO_CHINESE = {
            "CompiledUpdateScripts", "CompiledScripts"
    };
    private static final int BUFFER_SIZE = 64 * 1024;

    private final Context context;
    private final ContentResolver resolver;
    private final Uri tree;
    private final String rootDocumentId;
    private final ChapterRegistry.Entry profile;
    private final Object lock = new Object();
    private String scriptWarning = "";
    private String variantLabel = "";
    private String runtimeDataId = "";
    private final Map<String, Map<String, Child>> directories = new HashMap<>();
    private final Map<String, Uri> resolved = new HashMap<>();

    public TreeData(Context context, Uri tree) throws IOException {
        if (context == null || tree == null || !DocumentsContract.isTreeUri(tree)) {
            throw new IOException("请选择 HigurashiEp01_Data–HigurashiEp08_Data 文件夹");
        }
        this.context = context.getApplicationContext();
        this.resolver = this.context.getContentResolver();
        this.tree = tree;
        try {
            String documentId = DocumentsContract.getTreeDocumentId(tree);
            Uri rootUri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId);
            Document root = queryDocument(rootUri);
            ChapterRegistry.Entry matched = root.directory ? ChapterRegistry.forDataDir(root.name) : null;
            if (matched == null) {
                throw new IOException("所选目录必须是 HigurashiEp01_Data–HigurashiEp08_Data");
            }
            profile = matched;
            rootDocumentId = documentId;
        } catch (IllegalArgumentException | SecurityException e) {
            throw new IOException("无法读取所选 SAF 目录", e);
        }
    }

    ChapterRegistry.Entry profile() {
        return profile;
    }

    String scriptWarning() {
        return scriptWarning;
    }

    String variantLabel() {
        return variantLabel;
    }

    String runtimeDataId() {
        return runtimeDataId.isEmpty() ? profile.dataId : runtimeDataId;
    }

    public File prepare() throws IOException {
        synchronized (lock) {
            try {
                Document gameRoot = new Document(rootDocumentId, profile.dataDir, true);
                Document streaming = requireChild(gameRoot, STREAMING_ASSETS, true);
                Document managed = requireChild(gameRoot, "Managed", true);
                Document dll = requireChild(managed, "Assembly-CSharp.dll", false);
                requireHash(dll, profile.dllSha256, DLL_PATH);

                // The native runtime reads nested tips.json before the data-root sidecar.
                Document nestedTips = profile.tipsFile.equals("tips.json") ? findChild(streaming, "tips.json") : null;
                boolean useNestedTips = nestedTips != null && !nestedTips.directory;
                Document tips = useNestedTips ? nestedTips : requireRelativeFile(gameRoot, profile.tipsFile);
                String tipsSource = useNestedTips ? STREAMING_ASSETS + "/tips.json" : profile.tipsFile;
                String tipsHash = sha256(tips, tipsSource);
                boolean tipsExact = profile.tipsSha256.equals(tipsHash);
                if (!tipsExact && profile.eagent2NormalizedTipsSha256.isEmpty()) {
                    throw new IOException("文件缺失或版本不符: " + tipsSource);
                }

                Map<String, Document> auxDocs = new LinkedHashMap<>();
                for (Map.Entry<String, String> aux : profile.auxFiles.entrySet()) {
                    Document auxDoc = requireRelativeFile(gameRoot, aux.getKey());
                    requireHash(auxDoc, aux.getValue(), aux.getKey());
                    auxDocs.put(aux.getKey(), auxDoc);
                }

                Map<String, SelectedScript> selected = selectScripts(streaming);
                boolean extraDummy = (profile.chapter == 2 || profile.chapter == 6)
                        && selected.size() == profile.expectedMgCount + 1 && selected.containsKey("dummy");
                if (!extraDummy && selected.size() != profile.expectedMgCount) {
                    throw new IOException("MG 文件数量不符");
                }
                TreeMap<String, String[]> byStem = new TreeMap<>();
                for (Map.Entry<String, SelectedScript> entry : selected.entrySet()) {
                    SelectedScript script = entry.getValue();
                    String path = canonicalScriptPath(script.profilePath);
                    byStem.put(entry.getKey(), new String[]{path, sha256(script.document, path)});
                }
                String computedId = canonicalDataId(profile.dllSha256, byStem, tipsHash, profile.auxFiles);
                boolean registered = profile.eagent2DataId.equals(computedId);
                boolean mismatch = false;
                if (registered) {
                    if (!tipsExact && !profile.eagent2NormalizedTipsSha256.equals(sha256Lf(tips))) {
                        throw new IOException("文件缺失或版本不符: " + tipsSource);
                    }
                    // The exact ID pins the extra dummy's path and bytes, and Ep06's five moved scripts.
                } else {
                    if (!tipsExact) throw new IOException("文件缺失或版本不符: " + tipsSource);
                    if (extraDummy) throw new IOException("MG 文件数量不符");
                    mismatch = hasBaselineScriptMismatch(byStem, computedId);
                }

                String dataId = registered ? computedId : profile.dataId;
                String cacheName = dataId + (mismatch ? ".variant-" + actualScriptDigest(byStem) : "");
                Map<String, String> expected = new LinkedHashMap<>();
                expected.put(profile.tipsFile, tipsHash);
                expected.putAll(profile.auxFiles);
                for (Map.Entry<String, String[]> entry : byStem.entrySet()) {
                    if (extraDummy && entry.getKey().equals("dummy")) continue;
                    String[] script = entry.getValue();
                    expected.put(STREAMING_ASSETS + "/" + script[0], script[1]);
                }

                File parent = new File(context.getFilesDir(), "tree-data/" + cacheName);
                File streamingCache = new File(parent, STREAMING_ASSETS);
                if (isReusable(parent, dataId, expected)) {
                    setPreparedIdentity(dataId, registered, mismatch);
                    return streamingCache;
                }

                File base = parent.getParentFile();
                if (!base.isDirectory() && !base.mkdirs()) throw new IOException("无法创建私有缓存目录");
                File staging = new File(base, cacheName + ".staging-" + System.nanoTime());
                File backup = new File(base, cacheName + ".previous-" + System.nanoTime());
                if (!staging.mkdir()) throw new IOException("无法创建私有缓存暂存目录");
                boolean movedOld = false;
                try {
                    copyVerified(tips, new File(staging, profile.tipsFile), tipsHash, tipsSource);
                    for (Map.Entry<String, String> aux : profile.auxFiles.entrySet()) {
                        copyVerified(auxDocs.get(aux.getKey()), new File(staging, aux.getKey()),
                                aux.getValue(), aux.getKey());
                    }
                    for (Map.Entry<String, String[]> entry : byStem.entrySet()) {
                        if (extraDummy && entry.getKey().equals("dummy")) continue;
                        String[] script = entry.getValue();
                        copyVerified(selected.get(entry.getKey()).document,
                                new File(staging, STREAMING_ASSETS + "/" + script[0]), script[1], script[0]);
                    }
                    File marker = new File(staging, ".tree-data-id");
                    try (FileOutputStream out = new FileOutputStream(marker)) {
                        out.write((dataId + "\n").getBytes("US-ASCII"));
                        out.getFD().sync();
                    }
                    if (parent.exists()) {
                        if (!parent.renameTo(backup)) throw new IOException("无法隔离旧缓存");
                        movedOld = true;
                    }
                    if (!staging.renameTo(parent)) {
                        if (movedOld) backup.renameTo(parent);
                        throw new IOException("无法提交已核验缓存");
                    }
                    deleteTree(backup);
                    setPreparedIdentity(dataId, registered, mismatch);
                    return streamingCache;
                } catch (IOException | RuntimeException e) {
                    deleteTree(staging);
                    if (movedOld && !parent.exists()) backup.renameTo(parent);
                    throw e;
                }
            } catch (SecurityException e) {
                throw new IOException("SAF 读取授权已失效", e);
            }
        }
    }

    public String resolve(String relative) {
        if (relative == null) return "";
        final String normalized;
        try {
            normalized = normalizeRelative(relative);
        } catch (IllegalArgumentException e) {
            return "";
        }
        synchronized (lock) {
            Uri cached = resolved.get(normalized);
            if (cached != null) return cached.toString();
            try {
                Document current = new Document(rootDocumentId, profile.dataDir, true);
                current = requireChild(current, STREAMING_ASSETS, true);
                int start = 0;
                int len = normalized.length();
                while (start < len) {
                    int slash = normalized.indexOf('/', start);
                    boolean last = slash < 0;
                    String part = last ? normalized.substring(start) : normalized.substring(start, slash);
                    current = findChild(current, part);
                    if (current == null) return "";
                    if (!last && !current.directory) return "";
                    if (last) break;
                    start = slash + 1;
                }
                if (current.directory) return "";
                Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, current.id);
                resolved.put(normalized, uri);
                return uri.toString();
            } catch (IOException | SecurityException | IllegalArgumentException e) {
                throw new IllegalStateException("无法解析 SAF 资源: " + relative, e);
            }
        }
    }

    InputStream openUiAtlasSource() throws IOException {
        if (profile.atlasCacheDir.isEmpty()) {
            throw new IOException("当前章节暂不支持界面图集提取");
        }
        // Recheck the live data root without modifying the script and media lookup caches.
        Document gameRoot = new Document(rootDocumentId, profile.dataDir, true);
        Child source = queryChildren(gameRoot).get("sharedassets0.assets");
        if (source == null || source.ambiguous || source.document.directory) {
            throw new IOException("缺少匹配的界面资源");
        }
        return open(source.document);
    }

    File uiAtlasCacheDirectory() {
        return profile.atlasCacheDir.isEmpty() ? null : new File(context.getCacheDir(), profile.atlasCacheDir);
    }

    private Map<String, SelectedScript> selectScripts(Document streaming) throws IOException {
        String[] dirs = profile.useChineseDir ? SCRIPT_DIRS_WITH_CHINESE : SCRIPT_DIRS_NO_CHINESE;
        Map<String, SelectedScript> selected = new LinkedHashMap<>();
        Set<String> actualProfiles = new HashSet<>();
        for (int priority = 0; priority < dirs.length; priority++) {
            String folderName = dirs[priority];
            Document folder = findChild(streaming, folderName);
            if (folder == null) continue;
            if (!folder.directory) throw new IOException("脚本目录损坏: " + folderName);
            for (Child child : listChildren(folder).values()) {
                Document file = child.document;
                if (child.ambiguous && file.name.toLowerCase(Locale.ROOT).endsWith(".mg"))
                    throw new IOException("脚本目录存在大小写冲突: " + file.name);
                if (file.directory || !file.name.toLowerCase(Locale.ROOT).endsWith(".mg")) continue;
                String profilePath = folderName + "/" + file.name;
                String stem = scriptKey(profilePath);
                if (!actualProfiles.add(priority + ":" + stem)) {
                    throw new IOException("脚本目录存在大小写冲突: " + profilePath);
                }
                SelectedScript previous = selected.get(stem);
                if (previous == null || priority < previous.priority) {
                    selected.put(stem, new SelectedScript(file, priority, profilePath));
                }
            }
        }
        return selected;
    }

    private void setPreparedIdentity(String dataId, boolean registered, boolean mismatch) {
        runtimeDataId = dataId;
        variantLabel = registered ? "EAgent_2 整合包版" : "";
        scriptWarning = registered ? profile.eagent2Warning
                : mismatch ? "脚本版本不完全匹配，可能无法正常运行" : "";
    }

    private boolean hasBaselineScriptMismatch(TreeMap<String, String[]> byStem, String computedId) throws IOException {
        Map<String, String> pinned = profile.pinnedScripts();
        boolean mismatch = false;
        if (pinned != null) {
            if (pinned.size() != profile.expectedMgCount) throw new IOException("内置脚本清单数量不符");
            for (Map.Entry<String, String> entry : pinned.entrySet()) {
                String[] actual = byStem.get(scriptKey(entry.getKey()));
                if (actual == null) throw new IOException("缺少脚本: " + entry.getKey());
                if (!actual[0].equals(canonicalScriptPath(entry.getKey()))) {
                    throw new IOException("脚本优先级冲突: " + entry.getKey());
                }
                if (!entry.getValue().equals(actual[1])) mismatch = true;
            }
        } else {
            mismatch = !profile.dataId.equals(computedId);
        }
        if (!profile.scriptInventorySha256.isEmpty()
                && !profile.scriptInventorySha256.equals(scriptInventorySha256(byStem))) {
            throw new IOException("MG 文件清单或优先级不符");
        }
        return mismatch;
    }

    private boolean isReusable(File parent, String dataId, Map<String, String> expected) throws IOException {
        File marker = new File(parent, ".tree-data-id");
        if (!marker.isFile() || Files.isSymbolicLink(parent.toPath())) return false;
        Set<String> files = new HashSet<>(expected.keySet());
        files.add(marker.getName());
        Set<String> dirs = new HashSet<>();
        for (String file : files) {
            for (int i = file.indexOf('/'); i >= 0; i = file.indexOf('/', i + 1)) {
                dirs.add(file.substring(0, i));
            }
        }
        // A stale higher-priority MG or nested tips file could shadow a verified file.
        if (!matchCacheFiles(parent, "", files, dirs) || !files.isEmpty()) return false;
        try (InputStream in = new BufferedInputStream(new java.io.FileInputStream(marker))) {
            for (int i = 0; i < dataId.length(); i++) if (in.read() != dataId.charAt(i)) return false;
            if (in.read() != '\n' || in.read() != -1) return false;
        }
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            if (!entry.getValue().equals(sha256(new File(parent, entry.getKey())))) return false;
        }
        return true;
    }

    private static boolean matchCacheFiles(File directory, String prefix, Set<String> remaining, Set<String> dirs) {
        File[] children = directory.listFiles();
        if (children == null) return false;
        for (File child : children) {
            if (Files.isSymbolicLink(child.toPath())) return false;
            String path = prefix + child.getName();
            if (child.isDirectory()) {
                if (!dirs.contains(path) || !matchCacheFiles(child, path + "/", remaining, dirs)) return false;
            } else if (!child.isFile() || !remaining.remove(path)) {
                return false;
            }
        }
        return true;
    }

    private void copyVerified(Document source, File target, String expected, String label) throws IOException {
        File dir = target.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建缓存目录: " + label);
        MessageDigest digest = sha256Digest();
        try (InputStream in = new BufferedInputStream(open(source));
             BufferedOutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int count;
            while ((count = in.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
                out.write(buffer, 0, count);
            }
        } catch (SecurityException e) {
            throw new IOException("无法读取 SAF 文件: " + label, e);
        }
        String actual = hex(digest.digest());
        if (!expected.equals(actual)) {
            target.delete();
            throw new IOException("文件在校验后发生变化: " + label);
        }
    }

    private String sha256(Document document, String label) throws IOException {
        try (InputStream in = new BufferedInputStream(open(document))) {
            MessageDigest digest = sha256Digest();
            byte[] buffer = new byte[BUFFER_SIZE];
            int count;
            while ((count = in.read(buffer)) != -1) digest.update(buffer, 0, count);
            return hex(digest.digest());
        } catch (SecurityException e) {
            throw new IOException("无法读取 SAF 文件: " + label, e);
        }
    }

    private String sha256Lf(Document document) throws IOException {
        MessageDigest digest = sha256Digest();
        try (InputStream in = new BufferedInputStream(open(document))) {
            boolean pendingCr = false;
            int value;
            while ((value = in.read()) != -1) {
                if (pendingCr && value != '\n') digest.update((byte) '\r');
                pendingCr = value == '\r';
                if (!pendingCr) digest.update((byte) value);
            }
            if (pendingCr) digest.update((byte) '\r');
        }
        return hex(digest.digest());
    }

    private void requireHash(Document document, String expected, String label) throws IOException {
        String actual = sha256(document, label);
        if (!expected.equals(actual)) throw new IOException("文件缺失或版本不符: " + label);
    }

    private Document requireRelativeFile(Document root, String relativePath) throws IOException {
        String[] parts = relativePath.split("/");
        Document current = root;
        for (int i = 0; i < parts.length; i++) {
            current = requireChild(current, parts[i], i < parts.length - 1);
        }
        return current;
    }

    private static String canonicalScriptPath(String profilePath) {
        int slash = profilePath.indexOf('/');
        if (slash < 0) return profilePath.toLowerCase(Locale.ROOT);
        return profilePath.substring(0, slash + 1) + profilePath.substring(slash + 1).toLowerCase(Locale.ROOT);
    }

    private static String scriptInventorySha256(java.util.TreeMap<String, String[]> selectedByStem) {
        StringBuilder value = new StringBuilder();
        for (Map.Entry<String, String[]> entry : selectedByStem.entrySet()) {
            value.append(entry.getKey()).append('\0').append(entry.getValue()[0]).append('\n');
        }
        return sha256(value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String actualScriptDigest(java.util.TreeMap<String, String[]> selectedByStem) {
        StringBuilder value = new StringBuilder();
        for (Map.Entry<String, String[]> entry : selectedByStem.entrySet()) {
            value.append(entry.getKey()).append('\0').append(entry.getValue()[0]).append('\0')
                    .append(entry.getValue()[1]).append('\n');
        }
        return sha256(value.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static String canonicalDataId(String dllSha256, java.util.TreeMap<String, String[]> selectedByStem,
                                          String tipsSha256, Map<String, String> auxFiles) throws IOException {
        StringBuilder json = new StringBuilder();
        json.append('[');
        appendJsonString(json, dllSha256);
        json.append(", {");
        boolean first = true;
        for (Map.Entry<String, String[]> entry : selectedByStem.entrySet()) {
            if (!first) json.append(", ");
            first = false;
            appendJsonString(json, entry.getKey());
            json.append(": [");
            appendJsonString(json, entry.getValue()[0]);
            json.append(", ");
            appendJsonString(json, entry.getValue()[1]);
            json.append(']');
        }
        json.append("}, ");
        appendJsonString(json, tipsSha256);
        if (!auxFiles.isEmpty()) {
            json.append(", {");
            java.util.TreeMap<String, String> sortedAux = new java.util.TreeMap<>(auxFiles);
            boolean firstAux = true;
            for (Map.Entry<String, String> entry : sortedAux.entrySet()) {
                if (!firstAux) json.append(", ");
                firstAux = false;
                appendJsonString(json, entry.getKey());
                json.append(": ");
                appendJsonString(json, entry.getValue());
            }
            json.append('}');
        }
        json.append(']');
        try {
            MessageDigest digest = sha256Digest();
            digest.update(json.toString().getBytes("UTF-8"));
            return hex(digest.digest());
        } catch (java.io.UnsupportedEncodingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void appendJsonString(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '"' || ch == '\\') out.append('\\').append(ch);
            else if (ch < 0x20) out.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
            else out.append(ch);
        }
        out.append('"');
    }

    private InputStream open(Document document) throws IOException {
        Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, document.id);
        InputStream stream = resolver.openInputStream(uri);
        if (stream == null) throw new IOException("SAF 未提供文件内容: " + document.name);
        return stream;
    }

    private Document requireChild(Document parent, String name, boolean directory) throws IOException {
        Document child = findChild(parent, name);
        if (child == null || child.directory != directory) throw new IOException("缺少目录或文件: " + name);
        return child;
    }

    private Document findChild(Document parent, String name) throws IOException {
        Map<String, Child> children = listChildren(parent);
        Child child = children.get(name.toLowerCase(Locale.ROOT));
        if (child == null) return null;
        if (child.ambiguous) throw new IOException("目录存在大小写冲突: " + name);
        return child.document;
    }

    private Map<String, Child> listChildren(Document parent) throws IOException {
        Map<String, Child> cached = directories.get(parent.id);
        if (cached != null) return cached;
        Map<String, Child> found = Collections.unmodifiableMap(queryChildren(parent));
        directories.put(parent.id, found);
        return found;
    }

    private Map<String, Child> queryChildren(Document parent) throws IOException {
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent.id);
        Map<String, Child> found = new HashMap<>();
        String[] projection = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
        };
        try (Cursor cursor = resolver.query(childrenUri, projection, null, null, null)) {
            if (cursor == null) throw new IOException("SAF 未返回目录内容: " + parent.name);
            int idColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID);
            int nameColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME);
            int typeColumn = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE);
            while (cursor.moveToNext()) {
                String id = cursor.getString(idColumn);
                String name = cursor.getString(nameColumn);
                String mime = cursor.getString(typeColumn);
                if (id == null || name == null || name.isEmpty()) throw new IOException("SAF 返回无效目录项");
                String key = name.toLowerCase(Locale.ROOT);
                Document document = new Document(id, name,
                        DocumentsContract.Document.MIME_TYPE_DIR.equals(mime));
                Child prior = found.get(key);
                if (prior == null) found.put(key, new Child(document));
                else prior.ambiguous = true;
            }
        } catch (SecurityException e) {
            throw new IOException("SAF 目录读取授权已失效", e);
        }
        return found;
    }

    private Document queryDocument(Uri uri) throws IOException {
        String[] projection = {
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE
        };
        try (Cursor cursor = resolver.query(uri, projection, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) throw new IOException("无法读取所选目录");
            String id = cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID));
            String name = cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME));
            String mime = cursor.getString(cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE));
            if (id == null || name == null) throw new IOException("SAF 目录信息无效");
            return new Document(id, name, DocumentsContract.Document.MIME_TYPE_DIR.equals(mime));
        } catch (SecurityException e) {
            throw new IOException("SAF 目录读取授权已失效", e);
        }
    }

    private static String normalizeRelative(String path) {
        String value = path.replace('\\', '/');
        if (value.startsWith("/") || value.indexOf(':') >= 0) throw new IllegalArgumentException("absolute path");
        String[] raw = value.split("/+");
        List<String> parts = new ArrayList<>();
        for (String part : raw) {
            if (part.isEmpty() || ".".equals(part)) continue;
            if ("..".equals(part)) throw new IllegalArgumentException("parent path");
            parts.add(part.toLowerCase(Locale.ROOT));
        }
        if (parts.isEmpty()) throw new IllegalArgumentException("empty path");
        return join(parts);
    }

    private static String scriptKey(String path) {
        String normalized = normalizeRelative(path);
        int slash = normalized.indexOf('/');
        if (slash < 0 || !normalized.endsWith(".mg")) {
            throw new IllegalArgumentException("not an MG script");
        }
        return normalized.substring(slash + 1, normalized.length() - 3);
    }

    private static String join(List<String> parts) {
        StringBuilder result = new StringBuilder();
        for (String part : parts) {
            if (result.length() > 0) result.append('/');
            result.append(part);
        }
        return result.toString();
    }

    private static String sha256(File file) throws IOException {
        if (!file.isFile()) return "";
        try (InputStream in = new BufferedInputStream(new java.io.FileInputStream(file))) {
            MessageDigest digest = sha256Digest();
            byte[] buffer = new byte[BUFFER_SIZE];
            int count;
            while ((count = in.read(buffer)) != -1) digest.update(buffer, 0, count);
            return hex(digest.digest());
        }
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("Android 缺少 SHA-256", e);
        }
    }

    private static String sha256(byte[] bytes) {
        MessageDigest digest = sha256Digest();
        return hex(digest.digest(bytes));
    }

    private static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] result = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            result[i * 2] = digits[value >>> 4];
            result[i * 2 + 1] = digits[value & 15];
        }
        return new String(result);
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = Files.isSymbolicLink(file.toPath()) ? null : file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }

    private static final class Document {
        final String id;
        final String name;
        final boolean directory;
        Document(String id, String name, boolean directory) {
            this.id = id;
            this.name = name;
            this.directory = directory;
        }
    }

    private static final class Child {
        final Document document;
        boolean ambiguous;
        Child(Document document) { this.document = document; }
    }

    private static final class SelectedScript {
        final Document document;
        final int priority;
        final String profilePath;
        SelectedScript(Document document, int priority, String profilePath) {
            this.document = document;
            this.priority = priority;
            this.profilePath = profilePath;
        }
    }
}
