package org.higurashi.aplus.lab;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.CRC32;
import java.util.zip.CheckedOutputStream;

public final class UiAtlasTest {
    public static void main(String[] args) throws Exception {
        Context context = new Context();
        context.files = new File(args[1]);
        Uri uri = new Uri(args[0], false);
        File scripts = new TreeData(context, uri).prepare();
        File script = new File(scripts, "CompiledChineseScripts/onik_004.mg");
        FileTime scriptTime = Files.getLastModifiedTime(script.toPath());
        byte[] scriptBytes = Files.readAllBytes(script.toPath());
        File progress = new File(context.files, "saves/ep01/" + DataProfile.ID + "/normal/progress-fixture");
        Files.createDirectories(progress.getParentFile().toPath());
        byte[] progressBytes = {17, 29, 31};
        Files.write(progress.toPath(), progressBytes);
        FileTime progressTime = Files.getLastModifiedTime(progress.toPath());

        File legacyDir = new File(context.getCacheDir(), "ep01-ui-atlas");
        Files.createDirectories(legacyDir.toPath());
        File legacy = new File(legacyDir, "uia1-" + UiAtlasData.SHA256 + ".rgba");
        writeLegacyCache(legacy);
        byte[] legacyBytes = Files.readAllBytes(legacy.toPath());
        FileTime legacyTime = Files.getLastModifiedTime(legacy.toPath());

        // Follow the persisted-tree start path after the P2.3 script cache already exists.
        TreeData tree = new TreeData(context, uri);
        check(tree.prepare().equals(scripts), "P2.3 script cache path changed");
        checkUnchanged(script, scriptBytes, scriptTime);
        check(UiAtlas.EMPTY.get("tips", "tipslocked") == null, "empty lookup");

        UiAtlas cold = UiAtlas.load(tree);
        if (cold == UiAtlas.EMPTY) {
            // Surface parser failures that the optional runtime path deliberately contains.
            File original = new File(args[0], "sharedassets0.assets");
            try (java.io.InputStream stream = Files.newInputStream(original.toPath());
                 RandomAccessFile source = new RandomAccessFile(original, "r")) {
                UiAtlasData.verify(stream, null);
                UiAtlasData.extract(source, (group, name, width, height, rgba) -> {});
            }
            throw new AssertionError("cold SAF load failed after direct parser verification");
        }
        int queries = context.provider.queries;
        int opens = context.provider.atlasOpens;
        check(opens == 1, "cold source opens");
        checkArt(cold);
        check(cold.get("TiPs", "Tips003_Normal") == cold.get("tips", "tips003_normal"),
                "case insensitive");
        check(cold.get("tips", "tips020_normal") == null, "unknown sprite");
        check(cold.get("missing", "menu-normal") == null, "unknown group");
        check(cold.get(null, "menu-normal") == null, "null group");
        check(cold.get("main", null) == null, "null sprite");
        check(context.provider.queries == queries && context.provider.atlasOpens == opens, "lookup touched SAF");
        cold = null;

        File directory = new File(context.getCacheDir(), "ep01-ui-atlas-v2");
        check(directory.equals(tree.uiAtlasCacheDirectory()), "isolated UIA2 directory");
        File cache = new File(directory, "uia2-" + UiAtlasData.SHA256 + ".rgba");
        check(cache.isFile() && cache.length() < 24 * 1024 * 1024, "bounded persistent cache");
        try (RandomAccessFile file = new RandomAccessFile(cache, "r")) {
            check(file.readInt() == 0x55494132, "UIA2 header");
        }
        FileTime sentinel = FileTime.fromMillis(1700000000000L);
        Files.setLastModifiedTime(cache.toPath(), sentinel);
        File orphan = new File(directory, "slices.staging");
        Files.write(orphan.toPath(), new byte[]{1});
        File snapshot = new File(directory, "source.staging");
        File blocked = new File(snapshot, "cannot-replace");
        Files.createDirectory(snapshot.toPath());
        Files.write(blocked.toPath(), new byte[]{1});
        TreeData warm = new TreeData(context, uri);
        check(warm.prepare().equals(scripts), "warm P2.3 script cache reuse");
        checkArt(UiAtlas.load(warm));
        check(!orphan.exists(), "interrupted staging was retained on warm load");
        check(context.provider.atlasOpens == 2, "warm source opens");
        check(sentinel.equals(Files.getLastModifiedTime(cache.toPath())), "valid cache was rewritten");

        for (String fault : new String[]{"atlas-missing", "atlas-duplicate", "atlas-short",
                "atlas-corrupt", "atlas-open-revoked", "revoked"}) {
            context.provider.fault = fault;
            check(UiAtlas.load(tree) == UiAtlas.EMPTY, "warm fallback: " + fault);
            check(sentinel.equals(Files.getLastModifiedTime(cache.toPath())), "fallback changed cache: " + fault);
            check(scriptTime.equals(Files.getLastModifiedTime(script.toPath())), "script cache changed: " + fault);
        }

        context.provider.fault = "";
        check(tree.prepare().equals(scripts), "original verified script cache reuse");
        Files.delete(blocked.toPath());
        Files.delete(snapshot.toPath());
        try (RandomAccessFile file = new RandomAccessFile(cache, "rw")) {
            long pixel = file.length() / 2;
            file.seek(pixel);
            int value = file.read();
            file.seek(pixel);
            file.write(value ^ 1);
        }
        Files.setLastModifiedTime(cache.toPath(), sentinel);
        checkArt(UiAtlas.load(tree));
        check(!sentinel.equals(Files.getLastModifiedTime(cache.toPath())), "damaged cache was reused");
        try (RandomAccessFile file = new RandomAccessFile(cache, "rw")) {
            file.writeInt(0);
        }
        Files.setLastModifiedTime(cache.toPath(), sentinel);
        checkArt(UiAtlas.load(tree));
        check(!sentinel.equals(Files.getLastModifiedTime(cache.toPath())), "incompatible cache was reused");

        // A UIA1 payload is ineligible even when found under the new filename with a valid CRC.
        Files.copy(legacy.toPath(), cache.toPath(), StandardCopyOption.REPLACE_EXISTING);
        Files.setLastModifiedTime(cache.toPath(), sentinel);
        checkArt(UiAtlas.load(tree));
        check(!sentinel.equals(Files.getLastModifiedTime(cache.toPath())), "relocated UIA1 cache was reused");

        check(cache.delete(), "remove test cache");
        for (String fault : new String[]{"atlas-missing", "atlas-short", "atlas-corrupt", "atlas-open-revoked"}) {
            context.provider.fault = fault;
            check(UiAtlas.load(tree) == UiAtlas.EMPTY, "cold fallback: " + fault);
            check(!cache.exists(), "unverified source was cached: " + fault);
        }
        context.provider.fault = "";
        Files.createDirectory(snapshot.toPath());
        Files.write(blocked.toPath(), new byte[]{1});
        int opensBeforeSnapshotFailure = context.provider.atlasOpens;
        check(UiAtlas.load(tree) == UiAtlas.EMPTY, "unwritable snapshot must fall back");
        check(context.provider.atlasOpens == opensBeforeSnapshotFailure + 1, "cold source was not opened");
        check(!cache.exists(), "cache published without a snapshot");
        check(tree.prepare().equals(scripts), "script cache unavailable after snapshot failure");
        checkUnchanged(script, scriptBytes, scriptTime);
        checkUnchanged(progress, progressBytes, progressTime);
        checkUnchanged(legacy, legacyBytes, legacyTime);
        Files.delete(blocked.toPath());
        Files.delete(snapshot.toPath());
        String[] files = directory.list();
        check(files != null && files.length == 0, "snapshot or staging file retained");
        System.out.println("PASS UiAtlas: 20 normal + 20 hover Tips, locked card, title/menu/main/config/save/prompt pixels,"
                + " backgrounds, RGBA orientation, non-seek SAF, UIA1 isolated, UIA2 warm reuse,"
                + " corrupt/incompatible cache recovery, missing/short/hash-mismatch/revoked/unwritable snapshot fallback,"
                + " P2.3 script cache and progress fixture retained");
    }

    private static void writeLegacyCache(File cache) throws Exception {
        try (FileOutputStream raw = new FileOutputStream(cache)) {
            CRC32 crc = new CRC32();
            DataOutputStream out = new DataOutputStream(new CheckedOutputStream(raw, crc));
            out.writeInt(0x55494131);
            out.writeUTF(UiAtlasData.SHA256);
            out.writeBoolean(true);
            out.writeUTF("tips");
            out.writeUTF("tips000_normal");
            out.writeInt(1);
            out.writeInt(2);
            out.write(new byte[]{1, 0, 0, -1, 2, 0, 0, -1});
            out.writeBoolean(false);
            new DataOutputStream(raw).writeLong(crc.getValue());
        }
    }

    private static void checkUnchanged(File file, byte[] content, FileTime time) throws Exception {
        check(Arrays.equals(content, Files.readAllBytes(file.toPath())), "content changed: " + file.getName());
        check(time.equals(Files.getLastModifiedTime(file.toPath())), "mtime changed: " + file.getName());
    }

    private static void checkArt(UiAtlas atlas) throws Exception {
        for (String state : new String[]{"normal", "hover"}) {
            MessageDigest hash = MessageDigest.getInstance("SHA-256");
            for (int id = 0; id < 20; id++) {
                String key = String.format(Locale.ROOT, "tips%03d_%s", id, state);
                addBitmap(hash, bitmap(atlas, "tips", key, 239, 150));
            }
            String expected = state.equals("normal") ? "0197c84a1725e4f6ba158757274fa529b927d4075a7688807a1ba6bdb875d832"
                    : "e7ee78a14763a26eb84be0bf77faa0c98a678777c809758847452f2101f92731";
            check(expected.equals(hex(hash.digest())), "Tips " + state + " oriented RGBA digest");
        }
        pixels(atlas, "tips", "tipslocked", 240, 150, "589484371110bde7260dea48472a77b0134ed6572fd25f0dd3870b5e89e1aa4b");
        pixels(atlas, "title", "start-normal", 294, 51, "75590b1486960d2bf5b197ce28b5918d78b58d779a26907b635f599f8dda232f");
        pixels(atlas, "menu", "hide_normal", 342, 58, "d53438217e4927d5f39a64e06587d783aa61af384e819c85381b275739b058e6");
        pixels(atlas, "menu", "save_normal", 342, 58, "95ac2a74b67019f63ef7fc6cf9bbe65a26ce7c8d6258cb6721ad24b5abf05217");
        pixels(atlas, "main", "menu-normal", 42, 42, "95d6211685cc3cedaaa8c6f5a8c0599be9ffd646711f534db2ecc3389637450f");
        pixels(atlas, "config", "btntemplate_normal", 90, 19, "036174a444fe119bf4e9c9e98227fc2820514a6676790c1709c8a5b609a63fb6");
        pixels(atlas, "config", "thumbnormal", 12, 34, "7eb665fd7a76764e02bffbc33ded9d4cc6211e6454bf93a5fe55f94e8cee093b");
        pixels(atlas, "config", "slider", 1, 1, "8092fe01b9ce31a49ce380fc2fe1ee6b6b7d5c15c5f1ecb6ad98c60c4273a435");
        pixels(atlas, "save", "load-normal", 88, 52, "440a4dc3549924edcd0902cbfa4a8ba0e9a69f08d51cc601ea65c103b8a1a078");
        pixels(atlas, "prompt", "btn_yes_normal", 90, 20, "12e40cc3ee39339b45d40b78b832b2c1d20b052bd81d4ea8540fa9a3c113d029");
        pixels(atlas, "bg", "configbg", 512, 384, "481f0a4aac82d6e585ed21e399672f7ff86c4c4eaa64b5d4ba9212f203f605b2");
        pixels(atlas, "bg", "saveloadbg", 512, 384, "e01306a1ef413f11d8b2f09b8a3c65c11846ab5962a019398c9283f86280be6d");
        pixels(atlas, "bg", "sgmenu990000", 512, 384, "bff12546f963d7581aa95b71ca5be027eb9647fc34bfe1eb97ec05ea10c1a1bb");
        pixels(atlas, "bg", "dialog_save", 486, 195, "d27bd58b5744ab5c8da2ce12eccd05ff3763bf01ee40b1187bcbf8b27b0b1caa");
    }

    private static void pixels(UiAtlas atlas, String group, String name, int width, int height, String expected)
            throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        addBitmap(hash, bitmap(atlas, group, name, width, height));
        check(expected.equals(hex(hash.digest())), group + "/" + name + " oriented RGBA digest");
    }

    private static Bitmap bitmap(UiAtlas atlas, String group, String name, int width, int height) {
        Bitmap bitmap = atlas.get(group, name);
        check(bitmap != null && bitmap.getWidth() == width && bitmap.getHeight() == height, group + "/" + name);
        return bitmap;
    }

    private static void addBitmap(MessageDigest hash, Bitmap bitmap) {
        for (int y = 0; y < bitmap.getHeight(); y++) {
            for (int x = 0; x < bitmap.getWidth(); x++) {
                int argb = bitmap.getPixel(x, y);
                hash.update((byte) (argb >>> 16));
                hash.update((byte) (argb >>> 8));
                hash.update((byte) argb);
                hash.update((byte) (argb >>> 24));
            }
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder value = new StringBuilder();
        for (byte b : bytes) value.append(String.format(Locale.ROOT, "%02x", b & 255));
        return value.toString();
    }

    private static void check(boolean value, String detail) {
        if (!value) throw new AssertionError(detail);
    }
}
