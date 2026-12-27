package org.higurashi.aplus.lab;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** Reader for verified PC chapter UI asset containers (Unity 5.2–2017.2, fmt=15/17, inline RGBA32). */
final class UiAtlasData {
    static final int LENGTH = 101173904;
    static final String SHA256 = "23c5d60d2f8985e59084ed1fb126b92bf3343fcd478613a7ce9b5df9a933db35";
    static final int MAX_PIXELS = 512 * 384;
    static final int PIXEL_BUDGET = 6 * 1024 * 1024;
    static final int MAX_IMAGES = 240;
    static final int GEN_PIXEL_BUDGET = 9 * 1024 * 1024;
    static final int GEN_MAX_IMAGES = 320;
    private static final int DATA_START = 68208;
    private static final int OBJECT_COUNT_OFFSET = 1993;
    private static final int OBJECT_COUNT = 2337;
    private static final int OBJECT_START = 2000;
    private static final int OBJECT_STRIDE = 28;

    private static final Sheet[] SHEETS = {
            new Sheet("title", 1674, 16, 32, "TitleHigurashi", 512, 1024),
            new Sheet("menu", 2195, 30, 55, "HigurashiMenu", 1024, 1024),
            new Sheet("main", 1670, 18, 51, "MainUI", 256, 256),
            new Sheet("config", 1668, 14, 23, "ConfigHigurashi", 256, 512),
            new Sheet("save", 1672, 67, 25, "saveloadhigurashi", 512, 1024),
            new Sheet("prompt", 1671, 27, 41, "PromptHigurashi", 256, 512),
            new Sheet("tips", 1673, 58, 24, "TipsPrefab", 2048, 2048),
            new Sheet("preview", 2196, 8, 21, "ChapterPreview", 1024, 1024),
            new Sheet("bg", 0, 0, 47, "configbg", 1024, 768),
            new Sheet("bg", 0, 0, 39, "saveloadbg", 1024, 768),
            new Sheet("bg", 0, 0, 35, "SGMenu990000", 1024, 768),
            new Sheet("bg", 0, 0, 44, "dialog_save", 486, 195)
    };

    private static final Map<String, String> ATLAS_GROUPS = createAtlasGroups();
    private static final Map<String, Integer> BG_TEXTURES = createBgTextures();

    private static Map<String, String> createAtlasGroups() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("titlehigurashi", "title");
        m.put("higurashimenu", "menu");
        m.put("mainui", "main");
        m.put("confighigurashi", "config");
        m.put("saveloadhigurashi", "save");
        m.put("prompthigurashi", "prompt");
        m.put("tipsprefab", "tips");
        m.put("chapterpreview", "preview");
        return m;
    }

    private static Map<String, Integer> createBgTextures() {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("configbg", 2);
        m.put("saveloadbg", 2);
        m.put("sgmenu990000", 2);
        m.put("dialog_save", 1);
        return m;
    }

    interface ImageSink {
        void image(String group, String name, int width, int height, byte[] rgba) throws IOException;
    }

    /** A cold load snapshots the same stream it hashes, including for pipe-backed SAF providers. */
    static void verify(InputStream source, OutputStream snapshot) throws IOException {
        verify(source, snapshot, LENGTH, SHA256);
    }

    static void verify(InputStream source, OutputStream snapshot, int expectedLength, String expectedSha256)
            throws IOException {
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
        byte[] block = new byte[64 * 1024];
        int total = 0;
        int count;
        while ((count = source.read(block)) != -1) {
            total += count;
            require(total <= expectedLength, "length");
            digest.update(block, 0, count);
            if (snapshot != null) snapshot.write(block, 0, count);
        }
        require(total == expectedLength, "length");
        byte[] actual = digest.digest();
        for (int i = 0; i < actual.length; i++) {
            int expected = Integer.parseInt(expectedSha256.substring(2 * i, 2 * i + 2), 16);
            require((actual[i] & 255) == expected, "digest");
        }
    }

    /** Chapter 1 fast path preserved for exact UIA2 cache & host regression compatibility. */
    static void extract(RandomAccessFile source, ImageSink sink) throws IOException {
        require(source.length() == LENGTH, "length");
        byte[] metadata = new byte[DATA_START];
        source.seek(0);
        source.readFully(metadata);
        ByteBuffer header = ByteBuffer.wrap(metadata);
        require(header.getInt() == 68177 && header.getInt() == LENGTH
                && header.getInt() == 15 && header.getInt() == DATA_START && header.getInt() == 0,
                "header");
        byte[] version = new byte[8];
        header.get(version);
        require("5.2.2f1\0".equals(new String(version, StandardCharsets.US_ASCII)), "unity version");
        ByteBuffer objects = header.order(ByteOrder.LITTLE_ENDIAN);
        require(objects.getInt(OBJECT_COUNT_OFFSET) == OBJECT_COUNT, "object count");
        Map<Long, Asset> assets = new HashMap<>();
        for (int i = 0; i < OBJECT_COUNT; i++) {
            int at = OBJECT_START + i * OBJECT_STRIDE;
            int start = objects.getInt(at + 8);
            int size = objects.getInt(at + 12);
            require(start >= 0 && size >= 0 && (long) DATA_START + start + size <= LENGTH, "object bounds");
            assets.put(objects.getLong(at), new Asset(DATA_START + start, size, objects.getShort(at + 20)));
        }
        int budget = PIXEL_BUDGET;
        for (Sheet sheet : SHEETS) {
            Asset texture = assets.get((long) sheet.texture);
            require(texture != null && texture.kind == 28, sheet.textureName);
            ByteBuffer tex = read(source, texture.start, Math.min(texture.size, 128));
            require(readName(tex).equals(sheet.textureName), sheet.textureName);
            int position = tex.position();
            int length = sheet.width * sheet.height * 4;
            require(tex.getInt() == sheet.width && tex.getInt() == sheet.height
                    && tex.getInt() == length && tex.getInt() == 4
                    && tex.getInt(position + 56) == length
                    && texture.size == position + 60 + length, "RGBA32 layout");
            long pixelStart = texture.start + position + 60;
            if (sheet.atlas == 0) {
                int step = sheet.width == 1024 ? 2 : 1;
                budget -= crop(source, sheet.group, pixelStart, sheet.width, sheet.height,
                        sheet.textureName.toLowerCase(Locale.ROOT), 0, 0, sheet.width, sheet.height, step, sink);
            } else {
                Asset table = assets.get((long) sheet.atlas);
                require(table != null && table.kind == 114 && table.size <= 8192, "sprite table");
                ByteBuffer atlas = read(source, table.start, table.size);
                atlas.position(28);
                readName(atlas);
                atlas.position(atlas.position() + 12);
                require(atlas.getInt() == sheet.count, sheet.group);
                for (int i = 0; i < sheet.count; i++) {
                    String name = readName(atlas).toLowerCase(Locale.ROOT);
                    int x = atlas.getInt(), y = atlas.getInt();
                    int width = atlas.getInt(), height = atlas.getInt();
                    atlas.position(atlas.position() + 32); // NGUI borders and padding
                    if ("preview".equals(sheet.group) && name.endsWith("_jp")) continue;
                    budget -= crop(source, sheet.group, pixelStart, sheet.width, sheet.height,
                            name, x, y, width, height, 1, sink);
                    require(budget >= 0, "pixel budget");
                }
                require(atlas.remaining() == 24 && atlas.getFloat() == 1.0f, "sprite table tail");
                while (atlas.hasRemaining()) require(atlas.getInt() == 0, "sprite table tail");
            }
            require(budget >= 0, "pixel budget");
        }
    }

    /** Generic extractor for Chapters 2-8 (Unity 5.2-2017.2, fmt=15/17, inline RGBA32 sheets). */
    static void extractGeneric(RandomAccessFile source, int expectedLength, ImageSink sink) throws IOException {
        long fileLen = source.length();
        require(fileLen == expectedLength && fileLen >= 32, "length");
        byte[] prefix = new byte[20];
        source.seek(0);
        source.readFully(prefix);
        ByteBuffer hdr = ByteBuffer.wrap(prefix);
        int metaSize = hdr.getInt();
        int declaredSize = hdr.getInt();
        int fmt = hdr.getInt();
        int dataOff = hdr.getInt();
        byte endian = hdr.get();
        require((fmt == 15 || fmt == 17) && endian == 0 && declaredSize == expectedLength
                && dataOff >= 32 && dataOff <= 2 * 1024 * 1024 && dataOff < fileLen
                && metaSize > 0 && metaSize <= dataOff, "header");
        byte[] metadata = new byte[dataOff];
        source.seek(0);
        source.readFully(metadata);
        int pos = 20;
        int verEnd = pos;
        while (verEnd < metadata.length && metadata[verEnd] != 0) verEnd++;
        require(verEnd < metadata.length, "unity version");
        String unityVersion = new String(metadata, pos, verEnd - pos, StandardCharsets.US_ASCII);
        require(unityVersion.startsWith("5.") || unityVersion.startsWith("2017."), "unity version");
        ByteBuffer meta = ByteBuffer.wrap(metadata).order(ByteOrder.LITTLE_ENDIAN);
        pos = verEnd + 1 + 4; // targetPlatform
        require(pos + 5 <= metadata.length && meta.get(pos) == 0, "type tree unsupported");
        pos++;
        require(pos + 4 <= metadata.length, "type count bounds");
        int typeCount = meta.getInt(pos);
        pos += 4;
        require(typeCount > 0 && typeCount <= 1024, "type count");
        int[] typeClassIds = new int[typeCount];
        for (int i = 0; i < typeCount; i++) {
            require(pos + 4 <= metadata.length, "type table bounds");
            int classId = meta.getInt(pos);
            pos += 4;
            if (fmt >= 16) pos += 1; // isStrippedType
            if (fmt >= 17) pos += 2; // scriptTypeIndex
            if (fmt >= 13) {
                if ((fmt < 16 && classId < 0) || (fmt >= 16 && classId == 114)) pos += 16;
                pos += 16;
            }
            typeClassIds[i] = classId;
            require(pos <= metadata.length, "type table bounds");
        }
        require(pos + 4 <= metadata.length, "object count bounds");
        int objectCount = meta.getInt(pos);
        pos = (pos + 4 + 3) & ~3;
        require(objectCount > 0 && objectCount <= 20000, "object count");
        Map<Long, Asset> assets = new LinkedHashMap<>();
        for (int i = 0; i < objectCount; i++) {
            require(pos + 20 <= metadata.length, "object table bounds");
            long pathId = meta.getLong(pos);
            int byteStart = meta.getInt(pos + 8);
            int byteSize = meta.getInt(pos + 12);
            int typeId = meta.getInt(pos + 16);
            pos += 20;
            int classId;
            if (fmt < 16) {
                require(pos + 4 <= metadata.length, "object table bounds");
                classId = meta.getShort(pos);
                pos += 4; // classId (2) + isDestroyed (2)
            } else {
                require(typeId >= 0 && typeId < typeClassIds.length, "type id");
                classId = typeClassIds[typeId];
            }
            if (fmt == 15 || fmt == 16) {
                pos = (pos + 1 + 3) & ~3;
            }
            long absStart = (long) dataOff + (byteStart & 0xffffffffL);
            require(byteSize >= 0 && absStart >= dataOff && absStart + (byteSize & 0xffffffffL) <= fileLen,
                    "object bounds");
            assets.put(pathId, new Asset(absStart, byteSize, classId));
        }

        // Index all inline RGBA32 Texture2D objects.
        Map<Long, TexInfo> textures = new HashMap<>();
        Map<String, TexInfo> bgDone = new HashMap<>();
        for (Map.Entry<Long, Asset> entry : assets.entrySet()) {
            Asset asset = entry.getValue();
            if (asset.kind != 28 || asset.size <= 1024) continue;
            TexInfo info = parseInlineRgba32(source, asset);
            if (info == null) continue;
            textures.put(entry.getKey(), info);
            String lowerName = info.name.toLowerCase(Locale.ROOT);
            if (BG_TEXTURES.containsKey(lowerName) && !bgDone.containsKey(lowerName)) {
                bgDone.put(lowerName, info);
            }
        }

        // Discover NGUI UIAtlas MonoBehaviours and join via Material._MainTex -> Texture2D.
        int budget = GEN_PIXEL_BUDGET;
        int emitted = 0;
        Map<String, Boolean> atlasDone = new HashMap<>();
        for (Asset asset : assets.values()) {
            if (asset.kind != 114 || asset.size < 48 || asset.size > 65536) continue;
            ParsedAtlas parsed = parseNguiAtlas(source, asset);
            if (parsed == null) continue;
            Asset matAsset = assets.get(parsed.materialPathId);
            if (matAsset == null || matAsset.kind != 21) continue;
            long texPid = findMaterialMainTex(source, matAsset);
            TexInfo tex = textures.get(texPid);
            if (tex == null) continue;
            String group = ATLAS_GROUPS.get(tex.name.toLowerCase(Locale.ROOT));
            if (group == null || atlasDone.containsKey(group)) continue;
            atlasDone.put(group, Boolean.TRUE);
            for (SpriteRect sprite : parsed.sprites) {
                String name = sprite.name.toLowerCase(Locale.ROOT);
                if (name.endsWith("_jp")) continue;
                if ("tips".equals(group) && name.endsWith("_hover")
                        && (name.startsWith("tips") || name.startsWith("k_"))) continue;
                int used = crop(source, group, tex.pixelStart, tex.width, tex.height,
                        name, sprite.x, sprite.y, sprite.w, sprite.h, 1, sink);
                if (used > 0) {
                    emitted++;
                    budget -= used;
                    require(emitted <= GEN_MAX_IMAGES && budget >= 0, "atlas budget");
                }
            }
        }

        // Emit background textures (half-resolution for 1024x768 sheets).
        for (Map.Entry<String, TexInfo> entry : bgDone.entrySet()) {
            TexInfo tex = entry.getValue();
            int step = BG_TEXTURES.get(entry.getKey());
            if (tex.width / step <= 0 || tex.height / step <= 0) step = 1;
            int used = crop(source, "bg", tex.pixelStart, tex.width, tex.height,
                    entry.getKey(), 0, 0, tex.width, tex.height, step, sink);
            if (used > 0) {
                emitted++;
                budget -= used;
                require(emitted <= GEN_MAX_IMAGES && budget >= 0, "atlas budget");
            }
        }
        require(!atlasDone.isEmpty(), "no ui atlas found");
    }

    private static TexInfo parseInlineRgba32(RandomAccessFile source, Asset asset) throws IOException {
        int headLen = Math.min(asset.size, 256);
        ByteBuffer head = read(source, asset.start, headLen);
        String name = readNameLenient(head, 96);
        if (name == null || head.remaining() < 20) return null;
        int pos = head.position();
        int w = head.getInt(pos);
        int h = head.getInt(pos + 4);
        int completeSize = head.getInt(pos + 8);
        int texFmt = head.getInt(pos + 12);
        if (w <= 0 || h <= 0 || w > 4096 || h > 4096 || texFmt != 4) return null;
        long expectedBytes = (long) w * h * 4L;
        if (completeSize != expectedBytes) return null;
        for (int off = pos + 40; off + 4 <= head.limit() && off <= pos + 100; off += 4) {
            int dataLen = head.getInt(off);
            if (dataLen == completeSize) {
                long tail = asset.size - ((long) off + 4L + dataLen);
                if (tail == 0 || tail == 12) {
                    return new TexInfo(name, w, h, asset.start + off + 4L);
                }
            }
        }
        return null;
    }

    private static ParsedAtlas parseNguiAtlas(RandomAccessFile source, Asset asset) throws IOException {
        ByteBuffer buf = read(source, asset.start, asset.size);
        if (buf.limit() < 48) return null;
        buf.position(28);
        if (readNameLenient(buf, 96) == null || buf.remaining() < 16) return null;
        int matFid = buf.getInt();
        long matPid = buf.getLong();
        int count = buf.getInt();
        if (matFid != 0 || count <= 0 || count > 500) return null;
        SpriteRect[] sprites = new SpriteRect[count];
        for (int i = 0; i < count; i++) {
            String sn = readNameLenient(buf, 96);
            if (sn == null || buf.remaining() < 48) return null;
            int x = buf.getInt(), y = buf.getInt(), w = buf.getInt(), h = buf.getInt();
            if (x < 0 || y < 0 || w <= 0 || h <= 0 || x > 8192 || y > 8192 || w > 4096 || h > 4096) return null;
            buf.position(buf.position() + 32); // border + padding
            sprites[i] = new SpriteRect(sn, x, y, w, h);
        }
        if (buf.remaining() != 24) return null;
        float pixelSize = buf.getFloat();
        if (Math.abs(pixelSize - 1.0f) > 0.01f) return null;
        return new ParsedAtlas(matPid, sprites);
    }

    private static long findMaterialMainTex(RandomAccessFile source, Asset matAsset) throws IOException {
        if (matAsset.size <= 0 || matAsset.size > 65536) return -1;
        byte[] raw = new byte[matAsset.size];
        source.seek(matAsset.start);
        source.readFully(raw);
        byte[] key = "_MainTex".getBytes(StandardCharsets.US_ASCII);
        for (int i = 0; i <= raw.length - key.length - 12; i++) {
            boolean match = true;
            for (int j = 0; j < key.length; j++) {
                if (raw[i + j] != key[j]) { match = false; break; }
            }
            if (!match) continue;
            int p = (i + key.length + 3) & ~3;
            if (p + 12 > raw.length) continue;
            ByteBuffer bb = ByteBuffer.wrap(raw, p, 12).order(ByteOrder.LITTLE_ENDIAN);
            int fid = bb.getInt();
            long pid = bb.getLong();
            if (fid == 0 && pid > 0) return pid;
        }
        return -1;
    }

    private static int crop(RandomAccessFile source, String group, long start, int sheetWidth, int sheetHeight,
                            String name, int x, int y, int width, int height, int step, ImageSink sink) throws IOException {
        require(x >= 0 && y >= 0 && width > 0 && height > 0
                && width <= sheetWidth - x && height <= sheetHeight - y, "crop bounds");
        int outWidth = width / step, outHeight = height / step;
        require(outWidth > 0 && outHeight > 0 && (long) outWidth * outHeight <= MAX_PIXELS, "crop size");
        byte[] pixels = new byte[outWidth * outHeight * 4];
        byte[] row = new byte[width * 4];
        boolean nonempty = false;
        for (int j = 0; j < outHeight; j++) {
            // NGUI stores its rectangle from the top; Unity's RGBA32 rows start at the bottom.
            int sourceRow = sheetHeight - 1 - y - j * step;
            source.seek(start + ((long) sourceRow * sheetWidth + x) * 4L);
            source.readFully(row);
            for (int i = 0; i < outWidth; i++) {
                int from = i * step * 4;
                System.arraycopy(row, from, pixels, (j * outWidth + i) * 4, 4);
                nonempty |= row[from + 3] != 0;
            }
        }
        if (!nonempty) return 0;
        sink.image(group, name, outWidth, outHeight, pixels);
        return outWidth * outHeight;
    }

    private static ByteBuffer read(RandomAccessFile source, long start, int size) throws IOException {
        byte[] data = new byte[size];
        source.seek(start);
        source.readFully(data);
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static String readName(ByteBuffer data) throws IOException {
        if (data.remaining() < 4) throw new EOFException("atlas name");
        int count = data.getInt();
        require(count >= 0 && count <= 96 && count <= data.remaining(), "atlas name");
        byte[] bytes = new byte[count];
        data.get(bytes);
        int aligned = (data.position() + 3) & ~3;
        require(aligned <= data.limit(), "atlas name alignment");
        data.position(aligned);
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    private static String readNameLenient(ByteBuffer data, int maxLen) {
        if (data.remaining() < 4) return null;
        int count = data.getInt();
        if (count < 0 || count > maxLen || count > data.remaining()) return null;
        byte[] bytes = new byte[count];
        data.get(bytes);
        int aligned = (data.position() + 3) & ~3;
        if (aligned > data.limit()) return null;
        data.position(aligned);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static void require(boolean valid, String reason) throws IOException {
        if (!valid) throw new IOException("Invalid UI atlas: " + reason);
    }

    private static final class Asset {
        final long start;
        final int size, kind;

        Asset(long start, int size, int kind) {
            this.start = start;
            this.size = size;
            this.kind = kind;
        }
    }

    private static final class TexInfo {
        final String name;
        final int width, height;
        final long pixelStart;

        TexInfo(String name, int width, int height, long pixelStart) {
            this.name = name;
            this.width = width;
            this.height = height;
            this.pixelStart = pixelStart;
        }
    }

    private static final class SpriteRect {
        final String name;
        final int x, y, w, h;

        SpriteRect(String name, int x, int y, int w, int h) {
            this.name = name;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
    }

    private static final class ParsedAtlas {
        final long materialPathId;
        final SpriteRect[] sprites;

        ParsedAtlas(long materialPathId, SpriteRect[] sprites) {
            this.materialPathId = materialPathId;
            this.sprites = sprites;
        }
    }

    private static final class Sheet {
        final String group, textureName;
        final int atlas, count, texture, width, height;

        Sheet(String group, int atlas, int count, int texture, String textureName, int width, int height) {
            this.group = group;
            this.atlas = atlas;
            this.count = count;
            this.texture = texture;
            this.textureName = textureName;
            this.width = width;
            this.height = height;
        }
    }
}
