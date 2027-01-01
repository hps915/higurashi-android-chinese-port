package org.higurashi.aplus.lab;

import android.graphics.Bitmap;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.CheckedOutputStream;

final class UiAtlas {
    static final UiAtlas EMPTY = new UiAtlas(Collections.emptyMap());
    private static final int CACHE_MAGIC_EP01 = 0x55494132; // UIA2, Ep01 corrected Unity row order
    private static final int CACHE_MAGIC_GENERIC = 0x55494133; // UIA3, Ep02-08 generic Unity fmt=15/17 extractor
    private static final Object[] CHAPTER_LOCKS = initLocks();
    private final Map<String, Bitmap> images;

    private static Object[] initLocks() {
        Object[] locks = new Object[8];
        for (int i = 0; i < locks.length; ++i) locks[i] = new Object();
        return locks;
    }

    private static Object lockFor(int chapter) {
        return chapter >= 1 && chapter <= CHAPTER_LOCKS.length ? CHAPTER_LOCKS[chapter - 1] : UiAtlas.class;
    }

    private UiAtlas(Map<String, Bitmap> images) {
        this.images = images;
    }

    /** Run on a background worker. Verifies the live source without holding decoded Bitmaps in RAM. */
    static boolean verifyCache(TreeData tree) {
        if (tree == null || tree.profile() == null) return false;
        ChapterRegistry.Entry profile = tree.profile();
        if (profile.atlasCacheDir.isEmpty() || profile.atlasLength <= 0 || profile.atlasSha256.isEmpty()) return false;
        final boolean isEp01 = profile.chapter == 1;
        final int magic = isEp01 ? CACHE_MAGIC_EP01 : CACHE_MAGIC_GENERIC;
        final int pixelBudget = isEp01 ? UiAtlasData.PIXEL_BUDGET : UiAtlasData.GEN_PIXEL_BUDGET;
        final int maxImages = isEp01 ? UiAtlasData.MAX_IMAGES : UiAtlasData.GEN_MAX_IMAGES;
        final String cacheName = (isEp01 ? "uia2-" : "uia3-") + profile.atlasSha256 + ".rgba";
        synchronized (lockFor(profile.chapter)) {
            try {
                File directory = tree.uiAtlasCacheDirectory();
                File cache = new File(directory, cacheName);
                new File(directory, "source.staging").delete();
                new File(directory, "slices.staging").delete();
                if (cache.isFile() && checkCacheFile(cache, magic, profile.atlasSha256, pixelBudget, maxImages)) {
                    try (InputStream source = tree.openUiAtlasSource()) {
                        UiAtlasData.verify(source, null, profile.atlasLength, profile.atlasSha256);
                    }
                    return true;
                }
                cache.delete();
            } catch (IOException | RuntimeException e) {
                return false;
            }
            UiAtlas built = load(tree);
            if (built == EMPTY) return false;
            for (Bitmap bitmap : built.images.values()) bitmap.recycle();
            return !built.images.isEmpty();
        }
    }

    /** Run on the tree preparation worker. Each load verifies the current live source. */
    static UiAtlas load(TreeData tree) {
        if (tree == null || tree.profile() == null) return EMPTY;
        ChapterRegistry.Entry profile = tree.profile();
        if (profile.atlasCacheDir.isEmpty() || profile.atlasLength <= 0 || profile.atlasSha256.isEmpty()) return EMPTY;
        final boolean isEp01 = profile.chapter == 1;
        final int magic = isEp01 ? CACHE_MAGIC_EP01 : CACHE_MAGIC_GENERIC;
        final int pixelBudget = isEp01 ? UiAtlasData.PIXEL_BUDGET : UiAtlasData.GEN_PIXEL_BUDGET;
        final int maxImages = isEp01 ? UiAtlasData.MAX_IMAGES : UiAtlasData.GEN_MAX_IMAGES;
        final String cacheName = (isEp01 ? "uia2-" : "uia3-") + profile.atlasSha256 + ".rgba";
        synchronized (lockFor(profile.chapter)) {
        Builder atlas = new Builder(pixelBudget, maxImages);
        try {
            File directory = tree.uiAtlasCacheDirectory();
            File cache = new File(directory, cacheName);
            File snapshot = new File(directory, "source.staging");
            File staging = new File(directory, "slices.staging");
            // Discard staging left by an interrupted worker before checking the reusable cache.
            snapshot.delete();
            staging.delete();
            if (cache.isFile()) {
                try {
                    readCache(cache, magic, profile.atlasSha256, atlas);
                } catch (IOException | RuntimeException e) {
                    atlas.recycle();
                    cache.delete();
                }
                if (!atlas.images.isEmpty()) {
                    try (InputStream source = tree.openUiAtlasSource()) {
                        UiAtlasData.verify(source, null, profile.atlasLength, profile.atlasSha256);
                    }
                    return new UiAtlas(atlas.images);
                }
            }
            if (!directory.isDirectory() && !directory.mkdirs()) return EMPTY;
            // Only a cold load needs room for the source snapshot.
            long usable = directory.getUsableSpace();
            if (usable > 0 && usable < profile.atlasLength) return EMPTY;
            try {
                try (InputStream source = tree.openUiAtlasSource();
                     BufferedOutputStream copy = new BufferedOutputStream(new FileOutputStream(snapshot))) {
                    UiAtlasData.verify(source, copy, profile.atlasLength, profile.atlasSha256);
                }
                writeCache(snapshot, staging, profile, magic, atlas);
                try {
                    Files.move(staging.toPath(), cache.toPath(), StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException | RuntimeException ignored) {
                    // The decoded atlas can still be used if publishing the optional cache fails.
                }
                return new UiAtlas(atlas.images);
            } finally {
                snapshot.delete();
                staging.delete();
            }
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            atlas.recycle();
            return EMPTY;
        }
        }
    }

    private static boolean localizedEp08Group(String key) {
        return key.startsWith("title/") || key.startsWith("preview/") || key.startsWith("menu/");
    }

    static UiAtlas chineseEp08(UiAtlas own, UiAtlas donor) {
        Map<String, Bitmap> selected = new HashMap<>();
        if (own != null) own.images.forEach((key, value) -> {
            if (!localizedEp08Group(key)) selected.put(key,value);
        });
        if (donor != null) donor.images.forEach((key, value) -> {
            if (localizedEp08Group(key)) selected.put(key,value);
        });
        return new UiAtlas(selected);
    }

    Bitmap get(String group, String name) {
        if (group == null || name == null) return null;
        return images.get(key(group.toLowerCase(Locale.ROOT), name.toLowerCase(Locale.ROOT)));
    }

    private static String key(String group, String name) {
        return group + '/' + name;
    }

    private static boolean checkCacheFile(File cache, int magic, String expectedSha256, int pixelBudget, int maxImages) {
        long limit = pixelBudget * 4L + maxImages * 330L + 128;
        if (cache.length() > limit) return false;
        try (BufferedInputStream raw = new BufferedInputStream(new FileInputStream(cache), 64 * 1024)) {
            CRC32 crc = new CRC32();
            DataInputStream in = new DataInputStream(new CheckedInputStream(raw, crc));
            if (in.readInt() != magic || !in.readUTF().equals(expectedSha256)) return false;
            java.util.HashSet<String> seen = new java.util.HashSet<>();
            int pixels = 0;
            byte[] skipBuf = new byte[64 * 1024];
            while (in.readBoolean()) {
                String group = in.readUTF(), name = in.readUTF();
                int width = in.readInt(), height = in.readInt();
                long area = (long) width * height;
                if (group.isEmpty() || group.length() > 8 || name.isEmpty() || name.length() > 96
                        || width <= 0 || height <= 0 || area > UiAtlasData.MAX_PIXELS
                        || pixels + area > pixelBudget || seen.size() == maxImages
                        || !seen.add(key(group, name))) {
                    return false;
                }
                pixels += (int) area;
                long remaining = area * 4L;
                while (remaining > 0) {
                    int chunk = in.read(skipBuf, 0, (int) Math.min(remaining, skipBuf.length));
                    if (chunk < 0) return false;
                    remaining -= chunk;
                }
            }
            long actual = crc.getValue();
            long expected = new DataInputStream(raw).readLong();
            return actual == expected && raw.read() == -1 && !seen.isEmpty();
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static void readCache(File cache, int magic, String expectedSha256, Builder atlas) throws IOException {
        long limit = atlas.pixelBudget * 4L + atlas.maxImages * 330L + 128;
        if (cache.length() > limit) throw new IOException("UI atlas cache size");
        try (BufferedInputStream raw = new BufferedInputStream(new FileInputStream(cache), 64 * 1024)) {
            CRC32 crc = new CRC32();
            DataInputStream in = new DataInputStream(new CheckedInputStream(raw, crc));
            if (in.readInt() != magic || !in.readUTF().equals(expectedSha256))
                throw new IOException("UI atlas cache version");
            while (in.readBoolean()) {
                String group = in.readUTF(), name = in.readUTF();
                int width = in.readInt(), height = in.readInt();
                atlas.reserve(group, name, width, height);
                byte[] rgba = new byte[width * height * 4];
                in.readFully(rgba);
                atlas.store(group, name, width, height, rgba);
            }
            long actual = crc.getValue();
            long expected = new DataInputStream(raw).readLong();
            if (actual != expected || raw.read() != -1 || atlas.images.isEmpty())
                throw new IOException("UI atlas cache checksum");
        }
    }

    private static void writeCache(File snapshot, File staging, ChapterRegistry.Entry profile, int magic, Builder atlas)
            throws IOException {
        try (RandomAccessFile source = new RandomAccessFile(snapshot, "r");
             BufferedOutputStream raw = new BufferedOutputStream(new FileOutputStream(staging))) {
            CRC32 crc = new CRC32();
            DataOutputStream out = new DataOutputStream(new CheckedOutputStream(raw, crc));
            out.writeInt(magic);
            out.writeUTF(profile.atlasSha256);
            UiAtlasData.ImageSink sink = (group, name, width, height, rgba) -> {
                atlas.reserve(group, name, width, height);
                atlas.store(group, name, width, height, rgba);
                out.writeBoolean(true);
                out.writeUTF(group);
                out.writeUTF(name);
                out.writeInt(width);
                out.writeInt(height);
                out.write(rgba);
            };
            if (profile.chapter == 1) UiAtlasData.extract(source, sink);
            else UiAtlasData.extractGeneric(source, profile.atlasLength, sink);
            out.writeBoolean(false);
            new DataOutputStream(raw).writeLong(crc.getValue());
        }
    }

    private static final class Builder {
        final Map<String, Bitmap> images = new HashMap<>();
        final int pixelBudget, maxImages;
        int pixels;

        Builder(int pixelBudget, int maxImages) {
            this.pixelBudget = pixelBudget;
            this.maxImages = maxImages;
        }

        void reserve(String group, String name, int width, int height) throws IOException {
            long area = (long) width * height;
            if (group.isEmpty() || group.length() > 8 || name.isEmpty() || name.length() > 96
                    || width <= 0 || height <= 0 || area > UiAtlasData.MAX_PIXELS
                    || pixels + area > pixelBudget || images.size() == maxImages
                    || images.containsKey(key(group, name))) {
                throw new IOException("UI atlas bitmap bounds");
            }
            pixels += (int) area;
        }

        void store(String group, String name, int width, int height, byte[] rgba) {
            int[] argb = new int[width * height];
            for (int i = 0, p = 0; i < argb.length; i++, p += 4) {
                argb[i] = (rgba[p + 3] & 255) << 24 | (rgba[p] & 255) << 16
                        | (rgba[p + 1] & 255) << 8 | (rgba[p + 2] & 255);
            }
            images.put(key(group, name), Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888));
        }

        void recycle() {
            for (Bitmap bitmap : images.values()) bitmap.recycle();
            images.clear();
            pixels = 0;
        }
    }
}
