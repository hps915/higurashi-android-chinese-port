package org.higurashi.aplus.lab;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Safe portable ZIP backup/restore for higu-runtime saves. Zero R.* or Android UI deps. */
final class SaveArchive {
    static final String FORMAT = "higurashi-aplus-saves";
    static final int ARCHIVE_VERSION = 1;
    static final int MAX_ENTRIES = 512;
    static final long MAX_FILE_BYTES = 4L * 1024L * 1024L;
    static final long MAX_THUMB_BYTES = 512L * 1024L;
    static final long MAX_TOTAL_BYTES = 64L * 1024L * 1024L;
    static final int MAX_MANIFEST_BYTES = 1024 * 1024;
    private static final String MANIFEST_NAME = "manifest.json";
    private static final int BUFFER_SIZE = 16 * 1024;
    private static final Pattern SAVE_PATH = Pattern.compile(
            "^saves/ep0([1-8])/([0-9a-f]{64})/(normal|day4)/(global\\.json|save_(0[1-9]|[12][0-9]|30)\\.(json|jpg|webp|png))$");
    private static final Pattern HEX64 = Pattern.compile("^[0-9a-f]{64}$");

    private SaveArchive() { }

    static final class Result {
        final boolean ok;
        final int chapters;
        final int fileCount;
        final long bytes;
        final String message;
        final List<Integer> chapterNumbers;

        private Result(boolean ok, int chapters, int fileCount, long bytes, String message, List<Integer> chapterNumbers) {
            this.ok = ok;
            this.chapters = chapters;
            this.fileCount = fileCount;
            this.bytes = bytes;
            this.message = message;
            this.chapterNumbers = Collections.unmodifiableList(chapterNumbers);
        }

        static Result success(Set<Integer> chapterSet, int fileCount, long bytes, String message) {
            List<Integer> sorted = new ArrayList<>(chapterSet);
            Collections.sort(sorted);
            return new Result(true, sorted.size(), fileCount, bytes, message, sorted);
        }

        static Result error(String message) {
            return new Result(false, 0, 0, 0, message, Collections.<Integer>emptyList());
        }
    }

    static boolean hasAnySaves(File filesDir) {
        if (filesDir == null) return false;
        File savesRoot = new File(filesDir, "saves");
        if (!savesRoot.isDirectory() || isSymlink(savesRoot)) return false;
        try {
            String canonicalRoot = savesRoot.getCanonicalPath();
            return findAnySave(savesRoot, canonicalRoot, "", 0);
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean findAnySave(File dir, String canonicalRoot, String prefix, int depth) throws IOException {
        if (depth > 4 || isSymlink(dir)) return false;
        File[] children = dir.listFiles();
        if (children == null) return false;
        for (File child : children) {
            if (isSymlink(child)) continue;
            String canonical = child.getCanonicalPath();
            if (!isInside(canonicalRoot, canonical)) continue;
            String rel = prefix.isEmpty() ? child.getName() : prefix + "/" + child.getName();
            if (child.isDirectory()) {
                if (findAnySave(child, canonicalRoot, rel, depth + 1)) return true;
            } else if (child.isFile() && isJsonSavePath("saves/" + rel)) {
                return true;
            }
        }
        return false;
    }

    static Result exportAll(File filesDir, OutputStream out) {
        if (filesDir == null || out == null) return Result.error("导出参数无效。");
        File savesRoot = new File(filesDir, "saves");
        if (!savesRoot.isDirectory() || isSymlink(savesRoot)) {
            return Result.error("当前应用内还没有可导出的存档。");
        }
        try {
            String canonicalRoot = savesRoot.getCanonicalPath();
            TreeMap<String, ExportItem> items = new TreeMap<>();
            long totalBytes = 0;
            collectSaves(savesRoot, canonicalRoot, "", 0, items);
            if (items.isEmpty()) {
                return Result.error("当前应用内还没有可导出的存档。");
            }
            if (items.size() > MAX_ENTRIES - 1) {
                return Result.error("存档文件数量超过导出上限（" + (MAX_ENTRIES - 1) + " 个）。");
            }
            TreeSet<Integer> chapters = new TreeSet<>();
            for (ExportItem item : items.values()) {
                long limit = item.path.endsWith(".json") ? MAX_FILE_BYTES : MAX_THUMB_BYTES;
                if (item.file.length() > limit) {
                    return Result.error("单个存档文件超过上限：" + item.path);
                }
                HashSize hs = hashFile(item.file, limit);
                item.size = hs.size;
                item.sha256 = hs.sha256;
                totalBytes += hs.size;
                if (totalBytes > MAX_TOTAL_BYTES) {
                    return Result.error("存档总大小超过 64 MiB 上限。");
                }
                chapters.add(item.chapter);
            }

            byte[] manifestBytes = buildManifest(chapters, items).getBytes(StandardCharsets.UTF_8);
            if (manifestBytes.length > MAX_MANIFEST_BYTES) {
                return Result.error("存档清单超出大小限制。");
            }
            if (totalBytes + manifestBytes.length > MAX_TOTAL_BYTES) {
                return Result.error("存档总大小（含清单）超过 64 MiB 上限。");
            }

            ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(out), StandardCharsets.UTF_8);
            writeZipEntry(zos, MANIFEST_NAME, manifestBytes);
            for (ExportItem item : items.values()) {
                long limit = item.path.endsWith(".json") ? MAX_FILE_BYTES : MAX_THUMB_BYTES;
                ZipEntry entry = new ZipEntry(item.path);
                zos.putNextEntry(entry);
                MessageDigest digest = sha256Digest();
                long written = 0;
                try (InputStream fis = new BufferedInputStream(new FileInputStream(item.file))) {
                    byte[] buf = new byte[BUFFER_SIZE];
                    int n;
                    while ((n = fis.read(buf)) != -1) {
                        written += n;
                        if (written > limit) {
                            throw new IOException("导出过程中文件体积超限：" + item.path);
                        }
                        digest.update(buf, 0, n);
                        zos.write(buf, 0, n);
                    }
                }
                zos.closeEntry();
                if (written != item.size || !item.sha256.equals(hex(digest.digest()))) {
                    throw new IOException("导出过程中存档发生变化，请重试：" + item.path);
                }
            }
            zos.finish();
            zos.flush();
            return Result.success(chapters, items.size(), totalBytes,
                    "已导出 " + chapters.size() + " 个章节，共 " + items.size() + " 个存档文件。");
        } catch (IOException | RuntimeException e) {
            return Result.error("导出存档失败：" + safeMessage(e));
        }
    }

    static Result importArchive(File filesDir, InputStream in) {
        if (filesDir == null || in == null) return Result.error("导入参数无效。");
        File savesRoot = new File(filesDir, "saves");
        if (savesRoot.exists() && (!savesRoot.isDirectory() || isSymlink(savesRoot))) {
            return Result.error("应用存档目录异常，无法导入。");
        }
        if (isSymlink(filesDir)) {
            return Result.error("应用数据目录异常，无法导入。");
        }
        long nano = System.nanoTime();
        File stagingDir = new File(filesDir, "saves.import-" + nano);
        if (!filesDir.isDirectory() && !filesDir.mkdirs()) {
            return Result.error("无法创建应用数据目录。");
        }
        if (!stagingDir.mkdir()) {
            return Result.error("无法创建导入临时目录。");
        }
        List<File> backupsToClean = new ArrayList<>();
        try {
            String canonicalStaging = stagingDir.getCanonicalPath();
            byte[] manifestBytes = null;
            Set<String> seenEntries = new HashSet<>();
            Map<String, StagedFile> stagedFiles = new LinkedHashMap<>();
            int entryCount = 0;
            long totalBytes = 0;

            ZipInputStream zis = new ZipInputStream(new BufferedInputStream(in), StandardCharsets.UTF_8);
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > MAX_ENTRIES) {
                    return Result.error("存档包条目过多（上限 " + MAX_ENTRIES + " 个）。");
                }
                String name = entry.getName();
                if (name == null || name.isEmpty() || entry.isDirectory()) {
                    return Result.error("存档包包含非法目录或空条目。");
                }
                if (name.indexOf('\\') >= 0 || name.startsWith("/") || name.indexOf('\0') >= 0
                        || name.contains("..")) {
                    return Result.error("存档包包含非法路径：" + name);
                }
                String dedupKey = name.toLowerCase(Locale.ROOT);
                if (!seenEntries.add(dedupKey)) {
                    return Result.error("存档包包含重复条目：" + name);
                }
                if (MANIFEST_NAME.equals(name)) {
                    manifestBytes = readBounded(zis, MAX_MANIFEST_BYTES, "manifest.json");
                    totalBytes += manifestBytes.length;
                    if (totalBytes > MAX_TOTAL_BYTES) {
                        return Result.error("存档包解压总大小超过 64 MiB 上限。");
                    }
                    zis.closeEntry();
                    continue;
                }
                Matcher matcher = SAVE_PATH.matcher(name);
                if (!matcher.matches()) {
                    return Result.error("存档包包含未授权的文件路径：" + name);
                }
                int chapter = Integer.parseInt(matcher.group(1));
                String dataId = matcher.group(2);
                String fileName = matcher.group(4);

                File dest = new File(stagingDir, name);
                File parent = dest.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs()) {
                    return Result.error("无法创建暂存目录：" + name);
                }
                if (!isInside(canonicalStaging, dest.getCanonicalPath())) {
                    return Result.error("存档路径越界：" + name);
                }
                long fileLimit = fileName.endsWith(".json") ? MAX_FILE_BYTES : MAX_THUMB_BYTES;
                HashSize hs = streamToFile(zis, dest, fileLimit, MAX_TOTAL_BYTES - totalBytes, name);
                totalBytes += hs.size;
                stagedFiles.put(name, new StagedFile(name, chapter, dataId, fileName, dest, hs.size, hs.sha256));
                zis.closeEntry();
            }

            if (manifestBytes == null) {
                return Result.error("存档包缺少 manifest.json，无法校验完整性。");
            }
            if (stagedFiles.isEmpty()) {
                return Result.error("存档包内没有可导入的存档文件。");
            }

            Manifest manifest = parseAndValidateManifest(manifestBytes, stagedFiles);
            TreeSet<Integer> chapters = new TreeSet<>();
            TreeMap<String, Bucket> buckets = new TreeMap<>();
            for (StagedFile sf : stagedFiles.values()) {
                if (sf.fileName.endsWith(".json")) validateSaveJson(sf);
                else validateThumbnail(sf);
                chapters.add(sf.chapter);
                String key = "ep0" + sf.chapter + "/" + sf.dataId;
                if (!buckets.containsKey(key)) {
                    buckets.put(key, new Bucket(sf.chapter, sf.dataId));
                }
            }
            if (manifest.declaredChapters != null && !manifest.declaredChapters.equals(chapters)) {
                return Result.error("manifest.json 的章节列表与实际存档文件不符。");
            }

            if (!savesRoot.exists() && !savesRoot.mkdirs()) {
                return Result.error("无法创建存档根目录。");
            }

            // Atomically swap each saves/ep0X/<dataId>/ directory so unrelated chapters are never touched.
            List<SwappedBucket> swapped = new ArrayList<>();
            try {
                for (Bucket bucket : buckets.values()) {
                    File stagedBucket = new File(stagingDir, "saves/ep0" + bucket.chapter + "/" + bucket.dataId);
                    File targetDir = new File(savesRoot, "ep0" + bucket.chapter + "/" + bucket.dataId);
                    File chapterDir = targetDir.getParentFile();
                    if (chapterDir.exists() && (!chapterDir.isDirectory() || isSymlink(chapterDir))) {
                        throw new IOException("章节存档目录异常：ep0" + bucket.chapter);
                    }
                    if (!chapterDir.exists() && !chapterDir.mkdirs()) {
                        throw new IOException("无法创建章节存档目录：ep0" + bucket.chapter);
                    }
                    if (targetDir.exists() && isSymlink(targetDir)) {
                        throw new IOException("目标存档目录为非法链接：" + targetDir.getName());
                    }
                    File backupDir = new File(chapterDir, bucket.dataId + ".backup-" + nano);
                    SwappedBucket record = new SwappedBucket(stagedBucket, targetDir, backupDir);
                    if (targetDir.exists()) {
                        if (!targetDir.renameTo(backupDir)) {
                            throw new IOException("无法备份原存档目录：ep0" + bucket.chapter);
                        }
                        record.movedOld = true;
                        backupsToClean.add(backupDir);
                    }
                    if (!stagedBucket.renameTo(targetDir)) {
                        swapped.add(record);
                        throw new IOException("无法提交新存档目录：ep0" + bucket.chapter);
                    }
                    record.movedNew = true;
                    swapped.add(record);
                }
            } catch (IOException | RuntimeException e) {
                rollbackSwaps(swapped, nano, backupsToClean);
                return Result.error("导入存档失败（已回滚）：" + safeMessage(e));
            }

            // All swaps succeeded: clean up backups.
            for (File backup : backupsToClean) {
                deleteTree(backup);
            }
            backupsToClean.clear();
            long saveBytes = 0;
            for (StagedFile sf : stagedFiles.values()) saveBytes += sf.size;
            return Result.success(chapters, stagedFiles.size(), saveBytes,
                    "已导入 " + chapters.size() + " 个章节，共 " + stagedFiles.size() + " 个存档文件。");
        } catch (IOException | RuntimeException e) {
            return Result.error("导入存档失败：" + safeMessage(e));
        } finally {
            deleteTree(stagingDir);
        }
    }

    private static void rollbackSwaps(List<SwappedBucket> swapped, long nano, List<File> backupsToClean) {
        for (int i = swapped.size() - 1; i >= 0; i--) {
            SwappedBucket r = swapped.get(i);
            if (r.movedNew && r.target.exists()) {
                File discard = new File(r.target.getParentFile(), r.target.getName() + ".rollback-" + nano);
                if (r.target.renameTo(discard)) {
                    deleteTree(discard);
                } else {
                    deleteTree(r.target);
                }
            }
            if (r.movedOld && r.backup.exists() && !r.target.exists()) {
                if (r.backup.renameTo(r.target)) {
                    backupsToClean.remove(r.backup);
                }
            }
        }
    }

    private static void collectSaves(File dir, String canonicalRoot, String prefix, int depth,
                                     Map<String, ExportItem> out) throws IOException {
        if (depth > 4 || isSymlink(dir)) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (isSymlink(child)) continue;
            String canonical = child.getCanonicalPath();
            if (!isInside(canonicalRoot, canonical)) continue;
            String rel = prefix.isEmpty() ? child.getName() : prefix + "/" + child.getName();
            if (child.isDirectory()) {
                collectSaves(child, canonicalRoot, rel, depth + 1, out);
            } else if (child.isFile()) {
                String archivePath = "saves/" + rel;
                Matcher m = SAVE_PATH.matcher(archivePath);
                if (m.matches()) {
                    out.put(archivePath, new ExportItem(archivePath, Integer.parseInt(m.group(1)), child));
                }
            }
        }
    }

    private static Manifest parseAndValidateManifest(byte[] bytes, Map<String, StagedFile> staged) throws IOException {
        Object parsed = parseStrictJsonUtf8(bytes, MANIFEST_NAME);
        if (!(parsed instanceof Map)) {
            throw new IOException("manifest.json 必须是 JSON 对象。");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> root = (Map<String, Object>) parsed;
        Object format = root.get("format");
        if (!FORMAT.equals(format)) {
            throw new IOException("存档包格式不匹配：" + format);
        }
        Object version = root.get("version");
        if (!(version instanceof Long) || ((Long) version).longValue() != ARCHIVE_VERSION) {
            throw new IOException("不支持的存档包版本：" + version);
        }
        TreeSet<Integer> declaredChapters = null;
        if (root.containsKey("chapters")) {
            Object chObj = root.get("chapters");
            if (!(chObj instanceof List)) {
                throw new IOException("manifest.json chapters 字段无效。");
            }
            declaredChapters = new TreeSet<>();
            for (Object item : (List<?>) chObj) {
                if (!(item instanceof Long)) throw new IOException("manifest.json 章节号必须是整数。");
                long ch = ((Long) item).longValue();
                if (ch < 1 || ch > 8) throw new IOException("manifest.json 章节号超出范围：" + ch);
                if (!declaredChapters.add((int) ch)) throw new IOException("manifest.json 章节号重复：" + ch);
            }
        }
        Object filesObj = root.get("files");
        if (!(filesObj instanceof List)) {
            throw new IOException("manifest.json 缺少 files 数组。");
        }
        List<?> files = (List<?>) filesObj;
        if (files.isEmpty()) {
            throw new IOException("manifest.json files 数组为空。");
        }
        Set<String> listed = new HashSet<>();
        for (Object item : files) {
            if (!(item instanceof Map)) {
                throw new IOException("manifest.json files 条目无效。");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> meta = (Map<String, Object>) item;
            Object pathObj = meta.get("path");
            Object sizeObj = meta.get("size");
            Object shaObj = meta.get("sha256");
            if (!(pathObj instanceof String) || !(sizeObj instanceof Long) || !(shaObj instanceof String)) {
                throw new IOException("manifest.json files 条目缺少必要字段。");
            }
            String path = (String) pathObj;
            long expectedSize = ((Long) sizeObj).longValue();
            String expectedSha = (String) shaObj;
            if (!SAVE_PATH.matcher(path).matches()) {
                throw new IOException("manifest.json 包含非法路径：" + path);
            }
            if (!HEX64.matcher(expectedSha).matches()) {
                throw new IOException("manifest.json SHA-256 格式无效：" + path);
            }
            if (expectedSize < 0 || expectedSize > (path.endsWith(".json") ? MAX_FILE_BYTES : MAX_THUMB_BYTES)) {
                throw new IOException("manifest.json 文件大小越界：" + path);
            }
            if (!listed.add(path)) {
                throw new IOException("manifest.json 包含重复文件记录：" + path);
            }
            StagedFile actual = staged.get(path);
            if (actual == null) {
                throw new IOException("存档包缺少清单声明的文件：" + path);
            }
            if (actual.size != expectedSize) {
                throw new IOException("存档文件大小校验失败：" + path);
            }
            if (!actual.sha256.equals(expectedSha)) {
                throw new IOException("存档文件 SHA-256 校验失败：" + path);
            }
        }
        if (listed.size() != staged.size()) {
            for (String path : staged.keySet()) {
                if (!listed.contains(path)) {
                    throw new IOException("存档包包含未在 manifest.json 声明的文件：" + path);
                }
            }
        }
        return new Manifest(declaredChapters);
    }

    private static boolean isJsonSavePath(String path) {
        return path.endsWith(".json") && SAVE_PATH.matcher(path).matches();
    }

    private static void validateThumbnail(StagedFile sf) throws IOException {
        byte[] bytes = readFileBounded(sf.file, MAX_THUMB_BYTES, sf.path);
        if (sf.fileName.endsWith(".jpg")) {
            if (bytes.length < 4 || (bytes[0] & 255) != 0xff || (bytes[1] & 255) != 0xd8 || (bytes[2] & 255) != 0xff) {
                throw new IOException("存档缩略图不是有效的 JPEG 文件：" + sf.path);
            }
        } else if (sf.fileName.endsWith(".png")) {
            if (bytes.length < 8 || (bytes[0] & 255) != 0x89 || bytes[1] != 'P' || bytes[2] != 'N' || bytes[3] != 'G'
                    || bytes[4] != '\r' || bytes[5] != '\n' || bytes[6] != 0x1a || bytes[7] != '\n') {
                throw new IOException("存档缩略图不是有效的 PNG 文件：" + sf.path);
            }
        } else if (sf.fileName.endsWith(".webp")) {
            if (bytes.length < 12 || bytes[0] != 'R' || bytes[1] != 'I' || bytes[2] != 'F' || bytes[3] != 'F'
                    || bytes[8] != 'W' || bytes[9] != 'E' || bytes[10] != 'B' || bytes[11] != 'P') {
                throw new IOException("存档缩略图不是有效的 WebP 文件：" + sf.path);
            }
        } else {
            throw new IOException("不支持的缩略图格式：" + sf.path);
        }
    }

    private static void validateSaveJson(StagedFile sf) throws IOException {
        byte[] bytes = readFileBounded(sf.file, MAX_FILE_BYTES, sf.path);
        Object parsed = parseStrictJsonUtf8(bytes, sf.path);
        if (!(parsed instanceof Map)) {
            throw new IOException("存档 JSON 根节点必须是对象：" + sf.path);
        }
        if ("global.json".equals(sf.fileName)) {
            return;
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> obj = (Map<String, Object>) parsed;
        Object version = obj.get("version");
        if (!(version instanceof Long) || ((Long) version).longValue() != 2L) {
            throw new IOException("手动存档 version 必须为 2：" + sf.path);
        }
        Object dataId = obj.get("dataId");
        if (!(dataId instanceof String) || !sf.dataId.equals(dataId)) {
            throw new IOException("手动存档 dataId 与路径不匹配：" + sf.path);
        }
    }

    private static String buildManifest(Set<Integer> chapters, Map<String, ExportItem> items) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT);
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\n");
        sb.append("  \"format\": ");
        appendJsonString(sb, FORMAT);
        sb.append(",\n  \"version\": ").append(ARCHIVE_VERSION);
        sb.append(",\n  \"exportedAt\": ");
        appendJsonString(sb, fmt.format(new Date()));
        sb.append(",\n  \"chapters\": [");
        boolean firstCh = true;
        for (Integer ch : chapters) {
            if (!firstCh) sb.append(", ");
            firstCh = false;
            sb.append(ch);
        }
        sb.append("],\n  \"files\": [\n");
        boolean firstFile = true;
        for (ExportItem item : items.values()) {
            if (!firstFile) sb.append(",\n");
            firstFile = false;
            sb.append("    {\"path\": ");
            appendJsonString(sb, item.path);
            sb.append(", \"size\": ").append(item.size);
            sb.append(", \"sha256\": ");
            appendJsonString(sb, item.sha256);
            sb.append('}');
        }
        sb.append("\n  ]\n}\n");
        return sb.toString();
    }

    private static void appendJsonString(StringBuilder sb, String value) {
        sb.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
    }

    private static void writeZipEntry(ZipOutputStream zos, String name, byte[] data) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        zos.putNextEntry(entry);
        zos.write(data);
        zos.closeEntry();
    }

    private static byte[] readBounded(InputStream in, int maxBytes, String label) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[BUFFER_SIZE];
        int total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > maxBytes) {
                throw new IOException("文件超过大小上限：" + label);
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static byte[] readFileBounded(File file, long maxBytes, String label) throws IOException {
        if (file.length() > maxBytes) throw new IOException("文件超过大小上限：" + label);
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            return readBounded(in, (int) maxBytes, label);
        }
    }

    private static HashSize hashFile(File file, long maxBytes) throws IOException {
        MessageDigest digest = sha256Digest();
        long size = 0;
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            byte[] buf = new byte[BUFFER_SIZE];
            int n;
            while ((n = in.read(buf)) != -1) {
                size += n;
                if (size > maxBytes) throw new IOException("文件超过大小上限：" + file.getName());
                digest.update(buf, 0, n);
            }
        }
        return new HashSize(size, hex(digest.digest()));
    }

    private static HashSize streamToFile(InputStream in, File dest, long maxFile, long remainingTotal, String label)
            throws IOException {
        MessageDigest digest = sha256Digest();
        long written = 0;
        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
            byte[] buf = new byte[BUFFER_SIZE];
            int n;
            while ((n = in.read(buf)) != -1) {
                written += n;
                if (written > maxFile) {
                    throw new IOException("单个存档文件超过上限（" + maxFile + " 字节）：" + label);
                }
                if (written > remainingTotal) {
                    throw new IOException("存档包解压总大小超过 64 MiB 上限。");
                }
                digest.update(buf, 0, n);
                out.write(buf, 0, n);
            }
        }
        return new HashSize(written, hex(digest.digest()));
    }

    private static boolean isInside(String canonicalRoot, String canonicalPath) {
        if (canonicalPath.equals(canonicalRoot)) return true;
        String prefix = canonicalRoot.endsWith(File.separator) ? canonicalRoot : canonicalRoot + File.separator;
        return canonicalPath.startsWith(prefix);
    }

    private static boolean isSymlink(File file) {
        try {
            return Files.isSymbolicLink(file.toPath());
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        if (!isSymlink(file)) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteTree(child);
            }
        }
        file.delete();
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("缺少 SHA-256 支持", e);
        }
    }

    private static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xff;
            out[i * 2] = digits[v >>> 4];
            out[i * 2 + 1] = digits[v & 15];
        }
        return new String(out);
    }

    private static String safeMessage(Throwable t) {
        String msg = t.getMessage();
        return (msg == null || msg.trim().isEmpty()) ? t.getClass().getSimpleName() : msg;
    }

    // Strict UTF-8 decoding + strict RFC 8259 JSON parser (rejects trailing junk, comments, duplicate keys).
    private static Object parseStrictJsonUtf8(byte[] bytes, String label) throws IOException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        final String text;
        try {
            text = decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IOException("文件不是有效的 UTF-8 编码：" + label, e);
        }
        JsonParser parser = new JsonParser(text, label);
        Object value = parser.parseValue(0);
        parser.skipWhitespace();
        if (!parser.eof()) {
            throw new IOException("JSON 末尾存在多余内容：" + label);
        }
        return value;
    }

    private static final class JsonParser {
        private static final int MAX_DEPTH = 64;
        private final String s;
        private final String label;
        private int pos;

        JsonParser(String s, String label) {
            this.s = s;
            this.label = label;
        }

        boolean eof() { return pos >= s.length(); }

        void skipWhitespace() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
                else break;
            }
        }

        private char peek() throws IOException {
            if (eof()) throw new IOException("JSON 意外结束：" + label);
            return s.charAt(pos);
        }

        private void expect(char expected) throws IOException {
            if (eof() || s.charAt(pos) != expected) {
                throw new IOException("JSON 语法错误（预期 '" + expected + "'）：" + label);
            }
            pos++;
        }

        Object parseValue(int depth) throws IOException {
            if (depth > MAX_DEPTH) throw new IOException("JSON 嵌套过深：" + label);
            skipWhitespace();
            char c = peek();
            switch (c) {
                case '{': return parseObject(depth + 1);
                case '[': return parseArray(depth + 1);
                case '"': return parseString();
                case 't': return parseLiteral("true", Boolean.TRUE);
                case 'f': return parseLiteral("false", Boolean.FALSE);
                case 'n': return parseLiteral("null", null);
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) return parseNumber();
                    throw new IOException("JSON 非法字符：" + label);
            }
        }

        private Object parseLiteral(String literal, Object value) throws IOException {
            if (!s.startsWith(literal, pos)) throw new IOException("JSON 非法字面量：" + label);
            pos += literal.length();
            return value;
        }

        private Map<String, Object> parseObject(int depth) throws IOException {
            expect('{');
            skipWhitespace();
            Map<String, Object> map = new HashMap<>();
            if (peek() == '}') {
                pos++;
                return map;
            }
            for (;;) {
                skipWhitespace();
                if (peek() != '"') throw new IOException("JSON 对象键必须是字符串：" + label);
                String key = parseString();
                if (map.containsKey(key)) throw new IOException("JSON 存在重复键 '" + key + "'：" + label);
                skipWhitespace();
                expect(':');
                Object val = parseValue(depth);
                map.put(key, val);
                skipWhitespace();
                char c = peek();
                if (c == ',') {
                    pos++;
                    continue;
                }
                if (c == '}') {
                    pos++;
                    return map;
                }
                throw new IOException("JSON 对象语法错误：" + label);
            }
        }

        private List<Object> parseArray(int depth) throws IOException {
            expect('[');
            skipWhitespace();
            List<Object> list = new ArrayList<>();
            if (peek() == ']') {
                pos++;
                return list;
            }
            for (;;) {
                list.add(parseValue(depth));
                skipWhitespace();
                char c = peek();
                if (c == ',') {
                    pos++;
                    continue;
                }
                if (c == ']') {
                    pos++;
                    return list;
                }
                throw new IOException("JSON 数组语法错误：" + label);
            }
        }

        private String parseString() throws IOException {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (!eof()) {
                char c = s.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c < 0x20) throw new IOException("JSON 字符串包含未转义控制字符：" + label);
                if (c == '\\') {
                    if (eof()) throw new IOException("JSON 转义意外结束：" + label);
                    char esc = s.charAt(pos++);
                    switch (esc) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'u':
                            if (pos + 4 > s.length()) throw new IOException("JSON Unicode 转义不完整：" + label);
                            int code = 0;
                            for (int i = 0; i < 4; i++) {
                                char h = s.charAt(pos++);
                                int d = (h >= '0' && h <= '9') ? h - '0'
                                        : (h >= 'a' && h <= 'f') ? h - 'a' + 10
                                        : (h >= 'A' && h <= 'F') ? h - 'A' + 10 : -1;
                                if (d < 0) throw new IOException("JSON Unicode 转义无效：" + label);
                                code = (code << 4) | d;
                            }
                            sb.append((char) code);
                            break;
                        default:
                            throw new IOException("JSON 非法转义字符：" + label);
                    }
                } else {
                    sb.append(c);
                }
            }
            throw new IOException("JSON 字符串未闭合：" + label);
        }

        private Number parseNumber() throws IOException {
            int start = pos;
            if (s.charAt(pos) == '-') pos++;
            if (eof()) throw new IOException("JSON 数字不完整：" + label);
            char first = s.charAt(pos);
            if (first == '0') {
                pos++;
            } else if (first >= '1' && first <= '9') {
                while (!eof() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            } else {
                throw new IOException("JSON 数字格式错误：" + label);
            }
            boolean isFloat = false;
            if (!eof() && s.charAt(pos) == '.') {
                isFloat = true;
                pos++;
                if (eof() || s.charAt(pos) < '0' || s.charAt(pos) > '9') {
                    throw new IOException("JSON 小数部分缺失：" + label);
                }
                while (!eof() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            }
            if (!eof() && (s.charAt(pos) == 'e' || s.charAt(pos) == 'E')) {
                isFloat = true;
                pos++;
                if (!eof() && (s.charAt(pos) == '+' || s.charAt(pos) == '-')) pos++;
                if (eof() || s.charAt(pos) < '0' || s.charAt(pos) > '9') {
                    throw new IOException("JSON 指数部分缺失：" + label);
                }
                while (!eof() && s.charAt(pos) >= '0' && s.charAt(pos) <= '9') pos++;
            }
            String token = s.substring(start, pos);
            try {
                if (!isFloat) return Long.valueOf(token);
                double d = Double.parseDouble(token);
                if (!Double.isFinite(d)) throw new IOException("JSON 非有限浮点数：" + label);
                return Double.valueOf(d);
            } catch (NumberFormatException e) {
                if (!isFloat) {
                    try {
                        double d = Double.parseDouble(token);
                        if (Double.isFinite(d)) return Double.valueOf(d);
                    } catch (NumberFormatException ignored) { }
                }
                throw new IOException("JSON 数字超出范围：" + label, e);
            }
        }
    }

    private static final class ExportItem {
        final String path;
        final int chapter;
        final File file;
        long size;
        String sha256;

        ExportItem(String path, int chapter, File file) {
            this.path = path;
            this.chapter = chapter;
            this.file = file;
        }
    }

    private static final class StagedFile {
        final String path;
        final int chapter;
        final String dataId;
        final String fileName;
        final File file;
        final long size;
        final String sha256;

        StagedFile(String path, int chapter, String dataId, String fileName, File file, long size, String sha256) {
            this.path = path;
            this.chapter = chapter;
            this.dataId = dataId;
            this.fileName = fileName;
            this.file = file;
            this.size = size;
            this.sha256 = sha256;
        }
    }

    private static final class Bucket {
        final int chapter;
        final String dataId;

        Bucket(int chapter, String dataId) {
            this.chapter = chapter;
            this.dataId = dataId;
        }
    }

    private static final class SwappedBucket {
        final File staged;
        final File target;
        final File backup;
        boolean movedOld;
        boolean movedNew;

        SwappedBucket(File staged, File target, File backup) {
            this.staged = staged;
            this.target = target;
            this.backup = backup;
        }
    }

    private static final class Manifest {
        final TreeSet<Integer> declaredChapters;

        Manifest(TreeSet<Integer> declaredChapters) {
            this.declaredChapters = declaredChapters;
        }
    }

    private static final class HashSize {
        final long size;
        final String sha256;

        HashSize(long size, String sha256) {
            this.size = size;
            this.sha256 = sha256;
        }
    }
}
