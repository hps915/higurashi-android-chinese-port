"""Host unit tests for SaveArchive.java (pure JDK, no Android SDK or device required).

    python -I -B -X utf8 tests/save_archive_host.py --out build/p26-checks/coder/save-archive
"""
import argparse
from pathlib import Path
import shutil
import hashlib
import json
import subprocess
import sys
import warnings
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / 'build'
PACKAGE = 'org/higurashi/aplus/lab'

TEST_JAVA = r'''package org.higurashi.aplus.lab;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

final class SaveArchiveHostTest {
    private static final String ID1 = repeat("a", 64);
    private static final String ID2 = repeat("b", 64);
    private static final String ID3 = repeat("c", 64);
    private static int checks;

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder(s.length() * n);
        for (int i = 0; i < n; i++) sb.append(s);
        return sb.toString();
    }

    private static void check(boolean ok, String label) {
        checks++;
        if (!ok) throw new AssertionError("FAIL: " + label);
    }

    private static String sha256(byte[] data) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        byte[] h = d.digest(data);
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[h.length * 2];
        for (int i = 0; i < h.length; i++) {
            int v = h[i] & 0xff;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 15];
        }
        return new String(out);
    }

    private static File writeFile(File base, String rel, byte[] bytes) throws IOException {
        File f = new File(base, rel);
        File p = f.getParentFile();
        if (!p.isDirectory() && !p.mkdirs()) throw new IOException("mkdirs failed: " + p);
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(bytes);
        }
        return f;
    }

    private static byte[] readFile(File base, String rel) throws IOException {
        return Files.readAllBytes(new File(base, rel).toPath());
    }

    private static byte[] saveJson(String dataId, int version, String note) {
        return ("{\"version\":" + version + ",\"dataId\":\"" + dataId + "\",\"note\":\"" + note + "\"}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] globalJson(String profile, int flag) {
        return ("{\"profile\":\"" + profile + "\",\"flags\":{\"10\":" + flag + "},\"rightClickMenuConfigured\":true}")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] buildManifest(int[] chapters, Map<String, byte[]> files) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"format\":\"higurashi-aplus-saves\",\"version\":1,\"exportedAt\":\"2026-12-26T10:00:00Z\",\"chapters\":[");
        for (int i = 0; i < chapters.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(chapters[i]);
        }
        sb.append("],\"files\":[");
        boolean first = true;
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"path\":\"").append(e.getKey())
              .append("\",\"size\":").append(e.getValue().length)
              .append(",\"sha256\":\"").append(sha256(e.getValue())).append("\"}");
        }
        sb.append("]}");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] makeZip(List<ZipPair> entries) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            for (ZipPair p : entries) {
                ZipEntry ze = new ZipEntry(p.name);
                zos.putNextEntry(ze);
                if (p.data.length > 0) zos.write(p.data);
                zos.closeEntry();
            }
        }
        return baos.toByteArray();
    }

    private static final class ZipPair {
        final String name;
        final byte[] data;
        ZipPair(String name, byte[] data) { this.name = name; this.data = data; }
    }

    private static void assertNoTempLeft(File filesDir, String label) {
        File[] top = filesDir.listFiles();
        if (top != null) {
            for (File f : top) {
                check(!f.getName().startsWith("saves.import-"), label + ": stray staging dir " + f.getName());
            }
        }
        File saves = new File(filesDir, "saves");
        if (saves.isDirectory()) {
            File[] chs = saves.listFiles();
            if (chs != null) {
                for (File ch : chs) {
                    File[] ids = ch.listFiles();
                    if (ids != null) {
                        for (File id : ids) {
                            check(!id.getName().contains(".backup-") && !id.getName().contains(".rollback-"),
                                    label + ": stray backup dir " + id.getName());
                        }
                    }
                }
            }
        }
    }

    private static File freshDir(Path root, String name) throws IOException {
        return Files.createTempDirectory(root, name + "-").toFile();
    }

    private static Map<String, byte[]> unzipToMap(byte[] zip) throws IOException {
        Map<String, byte[]> out = new LinkedHashMap<>();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zip), StandardCharsets.UTF_8)) {
            ZipEntry e;
            while ((e = zis.getNextEntry()) != null) {
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = zis.read(buf)) != -1) b.write(buf, 0, n);
                out.put(e.getName(), b.toByteArray());
                zis.closeEntry();
            }
        }
        return out;
    }

    public static void main(String[] args) throws Exception {
        Path root = new File(args[0]).toPath();
        Files.createDirectories(root);

        // 1. Empty export
        {
            File empty = freshDir(root, "empty");
            check(!SaveArchive.hasAnySaves(empty), "empty hasAnySaves=false");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            SaveArchive.Result r = SaveArchive.exportAll(empty, out);
            check(!r.ok && r.fileCount == 0 && out.size() == 0, "empty export fails cleanly without writing bytes");
            assertNoTempLeft(empty, "empty");
        }

        // 2. Round-trip multi-chapter export/import + ignores non-save files & tree-data
        byte[] multiZip;
        Map<String, byte[]> expectedMulti = new LinkedHashMap<>();
        {
            File src = freshDir(root, "src-multi");
            expectedMulti.put("saves/ep01/" + ID1 + "/normal/global.json", globalJson(ID1, 1));
            expectedMulti.put("saves/ep01/" + ID1 + "/normal/save_01.json", saveJson(ID1, 2, "鬼隐存档1"));
            expectedMulti.put("saves/ep01/" + ID1 + "/day4/save_02.json", saveJson(ID1, 2, "第四日样片"));
            expectedMulti.put("saves/ep02/" + ID2 + "/normal/save_01.json", saveJson(ID2, 2, "绵流存档1"));
            expectedMulti.put("saves/ep02/" + ID2 + "/normal/save_30.json", saveJson(ID2, 2, "绵流存档30"));
            for (Map.Entry<String, byte[]> e : expectedMulti.entrySet()) {
                writeFile(src, e.getKey(), e.getValue());
            }
            // Ignored files
            writeFile(src, "tree-data/" + ID1 + "/StreamingAssets/init.mg", new byte[]{1, 2, 3});
            writeFile(src, "saves/ep01/" + ID1 + "/normal/notes.txt", "ignore".getBytes(StandardCharsets.UTF_8));
            writeFile(src, "saves/ep01/" + ID1 + "/normal/save_00.json", saveJson(ID1, 2, "invalid"));
            writeFile(src, "saves/ep01/" + ID1 + "/normal/save_31.json", saveJson(ID1, 2, "invalid"));
            writeFile(src, "saves/ep09/" + ID1 + "/normal/save_01.json", saveJson(ID1, 2, "invalid"));

            check(SaveArchive.hasAnySaves(src), "src hasAnySaves=true");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            SaveArchive.Result er = SaveArchive.exportAll(src, out);
            check(er.ok, "multi export ok: " + er.message);
            check(er.chapters == 2 && er.fileCount == 5, "multi export counts: ch=" + er.chapters + " files=" + er.fileCount);
            check(er.chapterNumbers.equals(Arrays.asList(1, 2)), "multi export chapters=[1,2]");
            multiZip = out.toByteArray();

            Map<String, byte[]> entries = unzipToMap(multiZip);
            check(entries.size() == 6 && entries.containsKey("manifest.json"), "zip contains manifest + 5 saves only");
            for (Map.Entry<String, byte[]> e : expectedMulti.entrySet()) {
                check(Arrays.equals(entries.get(e.getKey()), e.getValue()), "zip entry matches " + e.getKey());
            }

            File dst = freshDir(root, "dst-multi");
            SaveArchive.Result ir = SaveArchive.importArchive(dst, new ByteArrayInputStream(multiZip));
            check(ir.ok && ir.chapters == 2 && ir.fileCount == 5, "multi import ok: " + ir.message);
            for (Map.Entry<String, byte[]> e : expectedMulti.entrySet()) {
                check(Arrays.equals(readFile(dst, e.getKey()), e.getValue()), "imported file matches " + e.getKey());
            }
            assertNoTempLeft(dst, "multi-import");
        }

        // 3. Single-chapter import preserves unrelated chapters
        {
            File dst = freshDir(root, "partial");
            String p1 = "saves/ep01/" + ID1 + "/normal/save_01.json";
            String p3 = "saves/ep03/" + ID3 + "/normal/save_05.json";
            String p2 = "saves/ep02/" + ID2 + "/normal/save_01.json";
            byte[] b1 = saveJson(ID1, 2, "keep-ep01");
            byte[] b3 = saveJson(ID3, 2, "keep-ep03");
            byte[] b2 = saveJson(ID2, 2, "import-ep02");
            writeFile(dst, p1, b1);
            writeFile(dst, p3, b3);

            Map<String, byte[]> singleMap = new LinkedHashMap<>();
            singleMap.put(p2, b2);
            byte[] singleZip = makeZip(Arrays.asList(
                    new ZipPair(p2, b2), // deliberate: manifest AFTER entry to verify order-independence
                    new ZipPair("manifest.json", buildManifest(new int[]{2}, singleMap))
            ));
            SaveArchive.Result ir = SaveArchive.importArchive(dst, new ByteArrayInputStream(singleZip));
            check(ir.ok && ir.chapters == 1 && ir.fileCount == 1, "single import ok: " + ir.message);
            check(Arrays.equals(readFile(dst, p1), b1), "ep01 preserved");
            check(Arrays.equals(readFile(dst, p3), b3), "ep03 preserved");
            check(Arrays.equals(readFile(dst, p2), b2), "ep02 imported");
            assertNoTempLeft(dst, "partial");
        }

        // 4. Corrupt SHA-256 rejected & original untouched
        {
            File dst = freshDir(root, "bad-sha");
            String p1 = "saves/ep01/" + ID1 + "/normal/save_01.json";
            byte[] orig = saveJson(ID1, 2, "original");
            byte[] next = saveJson(ID1, 2, "tampered");
            writeFile(dst, p1, orig);

            Map<String, byte[]> goodMap = new LinkedHashMap<>();
            goodMap.put(p1, saveJson(ID1, 2, "expected"));
            byte[] badZip = makeZip(Arrays.asList(
                    new ZipPair("manifest.json", buildManifest(new int[]{1}, goodMap)),
                    new ZipPair(p1, next)
            ));
            SaveArchive.Result ir = SaveArchive.importArchive(dst, new ByteArrayInputStream(badZip));
            check(!ir.ok, "corrupt sha rejected");
            check(Arrays.equals(readFile(dst, p1), orig), "original untouched after corrupt sha");
            assertNoTempLeft(dst, "bad-sha");
        }

        // 5. Path traversal, backslashes, absolute paths, unknown entries, directory entries, duplicates
        {
            String p1 = "saves/ep01/" + ID1 + "/normal/save_01.json";
            byte[] b1 = saveJson(ID1, 2, "ok");
            Map<String, byte[]> m = new LinkedHashMap<>();
            m.put(p1, b1);
            byte[] manifest = buildManifest(new int[]{1}, m);

            String[] badNames = {
                    "../evil.json",
                    "saves/ep01/" + ID1 + "/normal/../../evil.json",
                    "saves\\ep01\\" + ID1 + "\\normal\\save_01.json",
                    "/saves/ep01/" + ID1 + "/normal/save_01.json",
                    "saves/ep01/" + ID1 + "/normal/save_00.json",
                    "saves/ep01/" + ID1 + "/normal/save_31.json",
                    "saves/ep01/" + ID1 + "/normal/extra.txt",
                    "tree-data/" + ID1 + "/StreamingAssets/init.mg",
                    "saves/ep01/" + ID1 + "/normal/",
            };
            for (String bad : badNames) {
                File dst = freshDir(root, "bad-path");
                byte[] z = makeZip(Arrays.asList(
                        new ZipPair("manifest.json", manifest),
                        new ZipPair(p1, b1),
                        new ZipPair(bad, b1)
                ));
                SaveArchive.Result ir = SaveArchive.importArchive(dst, new ByteArrayInputStream(z));
                check(!ir.ok, "rejected bad path: " + bad);
                assertNoTempLeft(dst, "bad-path");
            }

            // Duplicate entry (crafted via Python zipfile so duplicate names actually exist in the stream)
            File dstDup = freshDir(root, "dup-entry");
            byte[] dupZip = Files.readAllBytes(new File(args[1]).toPath());
            check(!SaveArchive.importArchive(dstDup, new ByteArrayInputStream(dupZip)).ok, "duplicate entry rejected");
            assertNoTempLeft(dstDup, "dup-entry");

            // Case-variant duplicate entry
            File dstDupCase = freshDir(root, "dup-case");
            byte[] dupCaseZip = makeZip(Arrays.asList(
                    new ZipPair("manifest.json", manifest),
                    new ZipPair("MANIFEST.JSON", manifest),
                    new ZipPair(p1, b1)
            ));
            check(!SaveArchive.importArchive(dstDupCase, new ByteArrayInputStream(dupCaseZip)).ok, "case-duplicate entry rejected");
            assertNoTempLeft(dstDupCase, "dup-case");

            // Missing manifest
            File dstNoMan = freshDir(root, "no-manifest");
            byte[] noMan = makeZip(Arrays.asList(new ZipPair(p1, b1)));
            check(!SaveArchive.importArchive(dstNoMan, new ByteArrayInputStream(noMan)).ok, "missing manifest rejected");
            assertNoTempLeft(dstNoMan, "no-manifest");

            // Unlisted file vs manifest mismatch
            String p2 = "saves/ep01/" + ID1 + "/normal/save_02.json";
            File dstExtra = freshDir(root, "extra-unlisted");
            byte[] extraZip = makeZip(Arrays.asList(
                    new ZipPair("manifest.json", manifest),
                    new ZipPair(p1, b1),
                    new ZipPair(p2, b1)
            ));
            check(!SaveArchive.importArchive(dstExtra, new ByteArrayInputStream(extraZip)).ok, "unlisted file rejected");
            assertNoTempLeft(dstExtra, "extra-unlisted");

            // Wrong chapters list in manifest
            File dstBadCh = freshDir(root, "bad-chapters");
            byte[] badChZip = makeZip(Arrays.asList(
                    new ZipPair("manifest.json", buildManifest(new int[]{2}, m)),
                    new ZipPair(p1, b1)
            ));
            check(!SaveArchive.importArchive(dstBadCh, new ByteArrayInputStream(badChZip)).ok, "mismatched chapters rejected");
            assertNoTempLeft(dstBadCh, "bad-chapters");
        }

        // 6. Wrong save_XX.json version / wrong dataId / malformed UTF-8 / malformed JSON / duplicate JSON key
        {
            String p1 = "saves/ep01/" + ID1 + "/normal/save_01.json";
            byte[][] badPayloads = {
                    saveJson(ID1, 1, "v1"),
                    saveJson(ID1, 3, "v3"),
                    ("{\"version\":\"2\",\"dataId\":\"" + ID1 + "\"}").getBytes(StandardCharsets.UTF_8),
                    ("{\"version\":2.0,\"dataId\":\"" + ID1 + "\"}").getBytes(StandardCharsets.UTF_8),
                    saveJson(ID2, 2, "wrong-dataId"),
                    new byte[]{(byte) 0xff, (byte) 0xfe, 0x7b, 0x7d},
                    ("{\"version\":2,\"dataId\":\"" + ID1 + "\"} trailing").getBytes(StandardCharsets.UTF_8),
                    ("{\"version\":2,\"version\":2,\"dataId\":\"" + ID1 + "\"}").getBytes(StandardCharsets.UTF_8),
                    "[]".getBytes(StandardCharsets.UTF_8),
            };
            for (int i = 0; i < badPayloads.length; i++) {
                File dst = freshDir(root, "bad-json-" + i);
                Map<String, byte[]> m = new LinkedHashMap<>();
                m.put(p1, badPayloads[i]);
                byte[] z = makeZip(Arrays.asList(
                        new ZipPair("manifest.json", buildManifest(new int[]{1}, m)),
                        new ZipPair(p1, badPayloads[i])
                ));
                check(!SaveArchive.importArchive(dst, new ByteArrayInputStream(z)).ok, "bad payload #" + i + " rejected");
                assertNoTempLeft(dst, "bad-json-" + i);
            }
        }

        // 7. Anti-zip-bomb: >512 entries, >4 MiB single file, >64 MiB total streamed
        {
            // >512 entries (513) crafted via Python zipfile (even with valid unique/duplicate names)
            File dstMany = freshDir(root, "too-many");
            byte[] manyZip = Files.readAllBytes(new File(args[2]).toPath());
            check(!SaveArchive.importArchive(dstMany, new ByteArrayInputStream(manyZip)).ok,
                    ">512 entries rejected");
            assertNoTempLeft(dstMany, "too-many");

            // >4 MiB single file (4 MiB + 1 byte, highly compressible!)
            File dstBigFile = freshDir(root, "big-file");
            String p1 = "saves/ep01/" + ID1 + "/normal/global.json";
            byte[] big = new byte[4 * 1024 * 1024 + 1];
            Arrays.fill(big, (byte) ' ');
            big[0] = '{';
            big[big.length - 1] = '}';
            Map<String, byte[]> bigMap = new LinkedHashMap<>();
            bigMap.put(p1, big);
            byte[] bigZip = makeZip(Arrays.asList(
                    new ZipPair("manifest.json", buildManifest(new int[]{1}, bigMap)),
                    new ZipPair(p1, big)
            ));
            check(!SaveArchive.importArchive(dstBigFile, new ByteArrayInputStream(bigZip)).ok,
                    ">4 MiB single file rejected");
            assertNoTempLeft(dstBigFile, "big-file");

            // >64 MiB total streamed (17 files x 4 MiB = 68 MiB, tiny compressed ZIP)
            File dstBomb = freshDir(root, "zip-bomb");
            byte[] fourMb = new byte[4 * 1024 * 1024];
            Arrays.fill(fourMb, (byte) ' ');
            fourMb[0] = '{';
            fourMb[fourMb.length - 1] = '}';
            Map<String, byte[]> bombMap = new LinkedHashMap<>();
            ByteArrayOutputStream bombOut = new ByteArrayOutputStream();
            try (ZipOutputStream zos = new ZipOutputStream(bombOut, StandardCharsets.UTF_8)) {
                for (int i = 1; i <= 17; i++) {
                    String name = String.format(java.util.Locale.ROOT,
                            "saves/ep01/%s/normal/save_%02d.json", ID1, i);
                    bombMap.put(name, new byte[0]);
                    zos.putNextEntry(new ZipEntry(name));
                    zos.write(fourMb);
                    zos.closeEntry();
                }
            }
            check(!SaveArchive.importArchive(dstBomb, new ByteArrayInputStream(bombOut.toByteArray())).ok,
                    ">64 MiB total streamed rejected");
            assertNoTempLeft(dstBomb, "zip-bomb");
        }

        // 8. Atomic rollback across multiple chapter buckets (ep02 target blocked -> ep01 rolled back!)
        {
            File dst = freshDir(root, "rollback");
            String p1 = "saves/ep01/" + ID1 + "/normal/save_01.json";
            String p2 = "saves/ep02/" + ID2 + "/normal/save_01.json";
            byte[] orig1 = saveJson(ID1, 2, "orig-ep01");
            byte[] new1 = saveJson(ID1, 2, "new-ep01");
            byte[] new2 = saveJson(ID2, 2, "new-ep02");
            writeFile(dst, p1, orig1);
            // Make saves/ep02 a regular file so ep02 chapterDir cannot be created -> fails on 2nd bucket!
            writeFile(dst, "saves/ep02", "blocker".getBytes(StandardCharsets.UTF_8));

            Map<String, byte[]> m = new LinkedHashMap<>();
            m.put(p1, new1);
            m.put(p2, new2);
            byte[] z = makeZip(Arrays.asList(
                    new ZipPair("manifest.json", buildManifest(new int[]{1, 2}, m)),
                    new ZipPair(p1, new1),
                    new ZipPair(p2, new2)
            ));
            SaveArchive.Result ir = SaveArchive.importArchive(dst, new ByteArrayInputStream(z));
            check(!ir.ok, "2nd bucket failure returns error");
            check(Arrays.equals(readFile(dst, p1), orig1), "ep01 rolled back to exact original bytes");
            assertNoTempLeft(dst, "rollback");
        }

        // 9. Valid global.json without profile key still accepted
        {
            File dst = freshDir(root, "global-min");
            String g = "saves/ep01/" + ID1 + "/normal/global.json";
            byte[] gb = "{\"flags\":{}}".getBytes(StandardCharsets.UTF_8);
            Map<String, byte[]> m = new LinkedHashMap<>();
            m.put(g, gb);
            byte[] z = makeZip(Arrays.asList(
                    new ZipPair("manifest.json", buildManifest(new int[]{1}, m)),
                    new ZipPair(g, gb)
            ));
            check(SaveArchive.importArchive(dst, new ByteArrayInputStream(z)).ok, "minimal global.json accepted");
            check(Arrays.equals(readFile(dst, g), gb), "minimal global.json content preserved");
            assertNoTempLeft(dst, "global-min");
        }

        // 13. Thumbnail support: JPEG/PNG/WebP round-trip, invalid magic rejected, orphan thumb ignored
        {
            File srcThumb = freshDir(root, "thumb-src");
            String pJson = "saves/ep08/" + ID1 + "/normal/save_01.json";
            String pJpg = "saves/ep08/" + ID1 + "/normal/save_01.jpg";
            String pPng = "saves/ep08/" + ID1 + "/normal/save_02.png";
            String pWebp = "saves/ep08/" + ID1 + "/normal/save_03.webp";
            byte[] bJson = saveJson(ID1, 2, "祭囃带缩略图");
            byte[] bJpg = new byte[]{(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0, 1, 2, 3};
            byte[] bPng = new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0};
            byte[] bWebp = new byte[]{'R', 'I', 'F', 'F', 4, 0, 0, 0, 'W', 'E', 'B', 'P', 0};
            writeFile(srcThumb, pJson, bJson);
            writeFile(srcThumb, pJpg, bJpg);
            writeFile(srcThumb, pPng, bPng);
            writeFile(srcThumb, pWebp, bWebp);
            check(SaveArchive.hasAnySaves(srcThumb), "thumb-src hasAnySaves=true");

            File orphan = freshDir(root, "thumb-orphan");
            writeFile(orphan, pJpg, bJpg);
            check(!SaveArchive.hasAnySaves(orphan), "orphan thumbnail alone does not count as saves");

            ByteArrayOutputStream tout = new ByteArrayOutputStream();
            SaveArchive.Result ter = SaveArchive.exportAll(srcThumb, tout);
            check(ter.ok && ter.fileCount == 4 && ter.chapters == 1, "export with thumbnails ok: " + ter.message);
            File dstThumb = freshDir(root, "thumb-dst");
            SaveArchive.Result tir = SaveArchive.importArchive(dstThumb, new ByteArrayInputStream(tout.toByteArray()));
            check(tir.ok && tir.fileCount == 4, "import with thumbnails ok: " + tir.message);
            check(Arrays.equals(readFile(dstThumb, pJpg), bJpg), "imported jpg matches");
            check(Arrays.equals(readFile(dstThumb, pPng), bPng), "imported png matches");
            check(Arrays.equals(readFile(dstThumb, pWebp), bWebp), "imported webp matches");
            assertNoTempLeft(dstThumb, "thumb-import");

            // Invalid JPEG magic rejected without modifying existing saves
            byte[] badJpg = "not a jpeg".getBytes(StandardCharsets.UTF_8);
            Map<String, byte[]> badMap = new LinkedHashMap<>();
            badMap.put(pJson, bJson);
            badMap.put(pJpg, badJpg);
            byte[] badZip = makeZip(Arrays.asList(
                    new ZipPair("manifest.json", buildManifest(new int[]{8}, badMap)),
                    new ZipPair(pJson, bJson),
                    new ZipPair(pJpg, badJpg)));
            File keep = freshDir(root, "thumb-bad");
            writeFile(keep, pJson, saveJson(ID1, 2, "keep"));
            SaveArchive.Result br = SaveArchive.importArchive(keep, new ByteArrayInputStream(badZip));
            check(!br.ok, "invalid thumbnail magic rejected");
            check(new String(readFile(keep, pJson), StandardCharsets.UTF_8).contains("keep"),
                    "rejected bad thumbnail leaves existing save untouched");
            assertNoTempLeft(keep, "thumb-bad");

            // Backward compatibility: JSON-only archive still imports cleanly
            Map<String, byte[]> legacyOnly = new LinkedHashMap<>();
            legacyOnly.put(pJson, bJson);
            byte[] legacyZip = makeZip(Arrays.asList(
                    new ZipPair("manifest.json", buildManifest(new int[]{8}, legacyOnly)),
                    new ZipPair(pJson, bJson)));
            File dstLegacy = freshDir(root, "thumb-legacy");
            SaveArchive.Result lr = SaveArchive.importArchive(dstLegacy, new ByteArrayInputStream(legacyZip));
            check(lr.ok && lr.fileCount == 1, "legacy json-only archive imports cleanly");
        }

        // 14. Ep01 baseline and verified EAgent_2 saves coexist under their actual dataIds.
        {
            // Pin the baseline DataProfile.ID and EAgent_2 verification report ID independently of the registry.
            String baselineId = "334a56418617e4da9ebbe2306c8d6ef4df784a737e8ff79c747be4b36a91d188";
            String alternateId = "595510231ce39745ee5a28b5a46b183da8b98cb5b526da6396966e1db8ae5fb2";
            String baselineSlot = "saves/ep01/" + baselineId + "/normal/save_01.json";
            String baselineGlobal = "saves/ep01/" + baselineId + "/normal/global.json";
            String alternateSlot = "saves/ep01/" + alternateId + "/normal/save_01.json";
            byte[] baselineSave = saveJson(baselineId, 2, "baseline slot 1");
            byte[] baselineProgress = globalJson(baselineId, 1);
            byte[] alternateSave = saveJson(alternateId, 2, "EAgent_2 slot 1");
            File dst = freshDir(root, "ep01-alternate-import");
            writeFile(dst, baselineSlot, baselineSave);
            writeFile(dst, baselineGlobal, baselineProgress);
            writeFile(dst, alternateSlot, saveJson(alternateId, 2, "old EAgent_2 slot 1"));

            byte[] alternateZip = makeZip(Arrays.asList(
                    new ZipPair("manifest.json", buildManifest(new int[]{1},
                            Collections.singletonMap(alternateSlot, alternateSave))),
                    new ZipPair(alternateSlot, alternateSave)));
            SaveArchive.Result ir = SaveArchive.importArchive(dst, new ByteArrayInputStream(alternateZip));
            check(ir.ok && ir.chapters == 1 && ir.fileCount == 1,
                    "actual EAgent_2 dataId accepted for alternate-only import: " + ir.message);
            check(Arrays.equals(readFile(dst, alternateSlot), alternateSave), "alternate slot replaced");
            check(Arrays.equals(readFile(dst, baselineSlot), baselineSave), "baseline slot untouched by alternate import");
            check(Arrays.equals(readFile(dst, baselineGlobal), baselineProgress),
                    "baseline global progress untouched by alternate import");
            assertNoTempLeft(dst, "ep01-alternate-import");

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            SaveArchive.Result er = SaveArchive.exportAll(dst, out);
            check(er.ok && er.chapterNumbers.equals(Collections.singletonList(1)) && er.fileCount == 3,
                    "both dataId buckets exported as one chapter: " + er.message);
            File restored = freshDir(root, "ep01-both-buckets");
            SaveArchive.Result rr = SaveArchive.importArchive(restored, new ByteArrayInputStream(out.toByteArray()));
            check(rr.ok && rr.chapters == 1 && rr.fileCount == 3, "both dataId buckets restored: " + rr.message);
            check(Arrays.equals(readFile(restored, baselineSlot), baselineSave), "baseline slot round-trips");
            check(Arrays.equals(readFile(restored, baselineGlobal), baselineProgress), "baseline progress round-trips");
            check(Arrays.equals(readFile(restored, alternateSlot), alternateSave), "alternate slot round-trips");

            // Same valid save and matching manifest checksum, but the manual save is in the wrong bucket.
            byte[] mismatchedZip = makeZip(Arrays.asList(
                    new ZipPair("manifest.json", buildManifest(new int[]{1},
                            Collections.singletonMap(alternateSlot, baselineSave))),
                    new ZipPair(alternateSlot, baselineSave)));
            SaveArchive.Result mr = SaveArchive.importArchive(restored, new ByteArrayInputStream(mismatchedZip));
            check(!mr.ok, "baseline manual save dataId rejected under EAgent_2 path");
            check(Arrays.equals(readFile(restored, alternateSlot), alternateSave), "mismatch leaves alternate slot untouched");
            check(Arrays.equals(readFile(restored, baselineSlot), baselineSave), "mismatch leaves baseline slot untouched");
            check(Arrays.equals(readFile(restored, baselineGlobal), baselineProgress), "mismatch leaves baseline progress untouched");
            assertNoTempLeft(restored, "ep01-both-buckets");
        }

        System.out.println("SaveArchiveHostTest PASS: " + checks + " checks");
    }
}
'''


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--out', type=Path, required=True, help='new directory under higu-runtime/build')
    args = ap.parse_args()
    out = args.out.resolve()
    if not out.is_relative_to(BUILD) or out.exists():
        ap.error('--out must be a new directory under higu-runtime/build')
    out.mkdir(parents=True)
    classes = out / 'classes'
    src_gen = out / 'src' / PACKAGE
    classes.mkdir()
    src_gen.mkdir(parents=True)
    test_file = src_gen / 'SaveArchiveHostTest.java'
    test_file.write_text(TEST_JAVA, encoding='utf8')
    prod = ROOT / 'android/java' / PACKAGE / 'SaveArchive.java'
    run_log = out / 'run.log'
    with run_log.open('x', encoding='utf8') as log:
        def cmd(*argv):
            argv = [str(a) for a in argv]
            print(subprocess.list2cmdline(argv), file=log, flush=True)
            proc = subprocess.run(argv, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
            text = proc.stdout.decode('utf8', errors='replace')
            print(text, end='')
            print(text, end='', file=log, flush=True)
            proc.check_returncode()

        dup_zip = out / 'dup.zip'
        id1 = 'a' * 64
        p1 = f'saves/ep01/{id1}/normal/save_01.json'
        b1 = json.dumps({'version': 2, 'dataId': id1, 'note': 'ok'}).encode('utf-8')
        manifest = json.dumps({
            'format': 'higurashi-aplus-saves',
            'version': 1,
            'chapters': [1],
            'files': [{'path': p1, 'size': len(b1), 'sha256': hashlib.sha256(b1).hexdigest()}],
        }).encode('utf-8')
        with warnings.catch_warnings():
            warnings.simplefilter('ignore', UserWarning)
            with ZipFile(dup_zip, 'w', ZIP_DEFLATED) as z:
                z.writestr('manifest.json', manifest)
                z.writestr(p1, b1)
                z.writestr(p1, b1)

        many_zip = out / 'many513.zip'
        with ZipFile(many_zip, 'w', ZIP_DEFLATED) as z:
            z.writestr('manifest.json', manifest)
            for i in range(512):
                ep = (i % 8) + 1
                sub = 'normal' if (i // 8) % 2 == 0 else 'day4'
                slot = (i // 16) % 30 + 1
                data_id = f'{i:064x}'
                z.writestr(f'saves/ep0{ep}/{data_id}/{sub}/save_{slot:02d}.json',
                           json.dumps({'version': 2, 'dataId': data_id}).encode('utf-8'))

        cmd('javac', '--release', '8', '-encoding', 'UTF-8', '-d', classes, prod, test_file)
        cmd('java', '-cp', classes, 'org.higurashi.aplus.lab.SaveArchiveHostTest', out / 'work', dup_zip, many_zip)


if __name__ == '__main__':
    main()
