package org.higurashi.aplus.lab;

import android.content.Context;
import android.net.Uri;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Exercises real external trees through the read-only DocumentsProvider double. */
public final class StorageExternalTest {
    private static final String STREAMING = "StreamingAssets";
    private static final String UPDATE = "CompiledUpdateScripts/";
    private static final String ORIGINAL = "CompiledScripts/";
    private static final String CHINESE = "CompiledChineseScripts/";
    private static final String DUMMY = UPDATE + "dummy.mg";
    private static final String MARKER = ".tree-data-id";
    private static final String VISIBLE_LABEL = "EAgent_2 整合包版";
    private static final String VOICE_WARNING = "部分台词可能无声";
    private static final List<String> MOVED = List.of("&endroll_staff6", "&eye", "&eyecamp", "&toketu", "&toketu2");
    private static final FileTime REUSE_STAMP = FileTime.fromMillis(946684800000L);

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static TreeData tree(Context context, Path data, String fault) throws IOException {
        context.provider.fault = fault;
        return new TreeData(context, new Uri(data.toString(), false));
    }

    private static Set<Path> children(Path root) throws IOException {
        if (!Files.isDirectory(root)) return Set.of();
        try (var files = Files.list(root)) {
            return files.map(Path::getFileName).collect(Collectors.toSet());
        }
    }

    private static void sameBytes(Path source, Path cached) throws IOException {
        check(Files.isRegularFile(cached), "missing cached file: " + cached);
        check(Arrays.equals(Files.readAllBytes(source), Files.readAllBytes(cached)),
                "different cached bytes for " + source + " at " + cached);
    }

    private static Path tipsSource(int chapter, Path data, String cachePath) {
        Path nested = data.resolve(STREAMING + "/tips.json");
        return chapter != 8 && Files.isRegularFile(nested) ? nested : data.resolve(cachePath);
    }

    private static Map<String, Path> selectedPaths(Path streaming, int chapter, boolean external) throws IOException {
        Map<String, Path> byStem = new TreeMap<>();
        for (String folder : List.of(CHINESE, UPDATE, ORIGINAL)) {
            if (chapter == 8 && folder.equals(CHINESE)) continue;
            Path dir = streaming.resolve(folder);
            if (!Files.isDirectory(dir)) continue;
            try (var files = Files.list(dir)) {
                for (Path path : files.collect(Collectors.toList())) {
                    String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (name.endsWith(".mg") && Files.isRegularFile(path)) {
                        byStem.putIfAbsent(name.substring(0, name.length() - 3), path);
                    }
                }
            }
        }
        if (external && (chapter == 2 || chapter == 6)) {
            Path dummy = byStem.remove("dummy");
            check(streaming.resolve(DUMMY).equals(dummy) && Files.size(dummy) == 41,
                    "expected the real 41-byte extra dummy in chapter " + chapter);
        }
        Map<String, Path> byPath = new TreeMap<>();
        for (Path source : byStem.values()) {
            byPath.put(streaming.relativize(source).toString().replace('\\', '/'), source);
        }
        return byPath;
    }

    private static void checkAlias(TreeData tree, String alias) {
        check(tree.runtimeDataId().equals(alias), "wrong runtimeDataId: " + tree.runtimeDataId() + " != " + alias);
        check(tree.variantLabel().equals(VISIBLE_LABEL), "wrong variant label: " + tree.variantLabel());
        if (tree.profile().chapter == 7) {
            check(tree.scriptWarning().contains(VOICE_WARNING), "Ep07 missing-voice warning not shown");
        } else {
            check(tree.scriptWarning().isEmpty(), "known verified package should not receive the unknown-script warning");
        }
    }

    private static void checkCache(Path cached, Path data, ChapterRegistry.Entry profile,
                                   Map<String, Path> selected, String alias) throws IOException {
        Path parent = cached.getParent();
        check(Files.readString(parent.resolve(MARKER)).equals(alias + "\n"), "wrong cache marker at " + parent);
        check(!Files.exists(parent.resolve("Managed/Assembly-CSharp.dll")), "unnecessary DLL cached");
        sameBytes(tipsSource(profile.chapter, data, profile.tipsFile), parent.resolve(profile.tipsFile));
        for (String aux : profile.auxFiles.keySet()) sameBytes(data.resolve(aux), parent.resolve(aux));
        try (var files = Files.walk(cached)) {
            Set<String> actual = files.filter(Files::isRegularFile)
                    .map(p -> cached.relativize(p).toString().replace('\\', '/'))
                    .filter(p -> p.endsWith(".mg")).collect(Collectors.toSet());
            check(actual.equals(selected.keySet()), "cached wrong script paths for chapter " + profile.chapter);
        }
        for (var entry : selected.entrySet()) sameBytes(entry.getValue(), cached.resolve(entry.getKey()));
    }

    private static void rejects(Context context, Path data, Path caches, String fault, String diagnostic)
            throws IOException {
        Set<Path> before = children(caches);
        try {
            tree(context, data, fault).prepare();
            throw new AssertionError("accepted invalid import for " + data.getFileName() + ": " + fault);
        } catch (IOException expected) {
            check(diagnostic == null || String.valueOf(expected.getMessage()).contains(diagnostic),
                    "wrong refusal for " + data.getFileName() + " / " + fault + ": " + expected);
        }
        check(before.equals(children(caches)), "refusal created or removed a cache for fault: " + fault);
    }

    private static Path legacyWarning(Context context, Path data, String fault, String baseline)
            throws IOException {
        TreeData near = tree(context, data, fault);
        Path cached = near.prepare().toPath();
        check(near.runtimeDataId().equals(baseline) && near.variantLabel().isEmpty() && !near.scriptWarning().isEmpty(),
                "legacy warning import claimed a known alternate identity for fault: " + fault);
        check(!cached.getParent().getFileName().toString().equals(baseline), "warning wrote in baseline cache");
        return cached;
    }

    private static void checkStrictFaults(Context context, Path data, Path caches, int chapter, String baseline)
            throws IOException {
        switch (chapter) {
            case 2:
                rejects(context, data, caches, "file-corrupt:" + DUMMY, null);
                rejects(context, data, caches, "rename-row:" + DUMMY, null);
                break;
            case 3:
                rejects(context, data, caches, "file-corrupt:StreamingAssets/tips.json", "tips.json");
                // A valid sidecar is used only when the preferred JSON is absent, not when it is corrupt.
                Path fallback = legacyWarning(context, data, "hide-row:StreamingAssets/tips.json", baseline);
                sameBytes(data.resolve("tips.json"), fallback.getParent().resolve("tips.json"));
                break;
            case 4:
                rejects(context, data, caches, "file-corrupt:chapterjump.json", "chapterjump.json");
                rejects(context, data, caches, "hide-row:chapterjump.json", "chapterjump.json");
                // The stem still exists in the update folder, so this must fail on path, not count.
                rejects(context, data, caches, "hide-row:" + CHINESE + "hima_001.mg", "优先级不符");
                break;
            case 6:
                rejects(context, data, caches, "file-corrupt:tips.json", "tips.json");
                rejects(context, data, caches, "lf-only:tips.json", null);
                rejects(context, data, caches, "add-row:" + DUMMY, null);
                rejects(context, data, caches, "hide-row:" + ORIGINAL + "&endroll_sion.mg", null);
                rejects(context, data, caches, "rename-row:" + ORIGINAL + "&endroll_sion.mg", null);
                rejects(context, data, caches, "case-conflict:" + UPDATE + "&eye.mg", "大小写冲突");
                // Hiding one update row keeps the stem and count via the original folder, but only four moves remain.
                check(Files.isRegularFile(data.resolve(STREAMING + "/" + ORIGINAL + "&eye.mg")),
                        "fixture lacks the original &eye copy");
                rejects(context, data, caches, "hide-row:" + UPDATE + "&eye.mg", null);
                rejects(context, data, caches, "file-corrupt:" + UPDATE + "&eye.mg", null);
                break;
            case 8:
                rejects(context, data, caches, "dll-corrupt", "Assembly-CSharp.dll");
                rejects(context, data, caches, "file-corrupt:StreamingAssets/Data/tips.txt", "tips.txt");
                for (String aux : List.of("localflags.txt", "globalflags.txt", "fragmentdata.txt")) {
                    rejects(context, data, caches, "file-corrupt:StreamingAssets/Data/" + aux, aux);
                }
                break;
            default:
                break;
        }
    }

    public static void main(String[] args) throws Exception {
        System.setOut(new java.io.PrintStream(System.out, true, java.nio.charset.StandardCharsets.UTF_8));
        check(args.length == 1 + 8 * 6, "expected cache path and eight chapter/external-root/base/alias/count/baseline-root records");
        Context context = new Context();
        context.files = Path.of(args[0]).toFile();
        Path caches = context.files.toPath().resolve("tree-data");
        Set<Path> acceptedCaches = new HashSet<>();
        for (int i = 1; i < args.length; i += 6) {
            int chapter = Integer.parseInt(args[i]);
            Path data = Path.of(args[i + 1]);
            String baseline = args[i + 2], alias = args[i + 3];
            int scriptCount = Integer.parseInt(args[i + 4]);
            TreeData initial = tree(context, data, "");
            ChapterRegistry.Entry profile = initial.profile();
            check(profile.chapter == chapter && profile.dataId.equals(baseline), "wrong baseline profile for " + data);
            check(!alias.equals(baseline), "report alternate identity equals baseline");
            Path baselineCache = caches.resolve(baseline);
            Path baselineMarker = baselineCache.resolve(MARKER);
            Path baselineData = "-".equals(args[i + 5]) ? null : Path.of(args[i + 5]);
            Map<String, Path> baselineScripts = null;
            if (baselineData != null) {
                TreeData original = tree(context, baselineData, "");
                Path cached = original.prepare().toPath();
                check(cached.equals(baselineCache.resolve(STREAMING)), "baseline cache path changed: " + cached);
                check(original.runtimeDataId().equals(baseline), "wrong baseline runtime identity for Ep0" + chapter);
                check(original.variantLabel().isEmpty() && original.scriptWarning().isEmpty(),
                        "baseline was unexpectedly labelled or warned for Ep0" + chapter);
                baselineScripts = selectedPaths(baselineData.resolve(STREAMING), chapter, false);
                check(baselineScripts.size() == scriptCount, "wrong real baseline fixture script count in Ep0" + chapter);
                checkCache(cached, baselineData, original.profile(), baselineScripts, baseline);
            } else if (!Files.isRegularFile(baselineMarker)) {
                Files.createDirectories(baselineCache);
                // A marker-only guard detects a variant accidentally publishing over the baseline cache.
                Files.writeString(baselineMarker, baseline + "\n");
            }
            Map<Path, FileTime> baselineTimes = new TreeMap<>();
            try (var files = Files.walk(baselineCache)) {
                for (Path file : files.filter(Files::isRegularFile).collect(Collectors.toList())) {
                    baselineTimes.put(file, Files.getLastModifiedTime(file));
                }
            }
            if (chapter == 7) {
                Path cached = initial.prepare().toPath();
                checkAlias(initial, alias);
                check(cached.getParent().getParent().equals(caches), "Ep07 warning cache outside tree-data");
                check(cached.getParent().getFileName().toString().equals(alias), "Ep07 warning cache not isolated");
                check(acceptedCaches.add(cached.getParent()), "variants reused one cache directory");
                checkCache(cached, data, profile, selectedPaths(data.resolve(STREAMING), chapter, true), alias);
                rejects(context, data, caches, "file-corrupt:StreamingAssets/Data/tips.txt", "tips.txt");
                legacyWarning(context, data, "mg-change:" + CHINESE + "_mina_008.mg", baseline);
                TreeData reused = tree(context, data, "");
                check(cached.equals(reused.prepare().toPath()), "Ep07 cache location changed on re-import");
                checkAlias(reused, alias);
                System.out.printf("prepared\t%d\t%s%n", chapter, cached);
                System.out.println("PASS Ep07: exact package allowed with missing-voice warning; near-match never receives alias");
            } else {
                Path cached = initial.prepare().toPath();
                checkAlias(initial, alias);
                check(cached.getParent().getParent().equals(caches), "variant cached outside tree-data");
                check(!cached.getParent().equals(baselineCache), "variant overwrote the baseline cache");
                check(acceptedCaches.add(cached.getParent()), "variants reused one cache directory");
                Path streaming = data.resolve(STREAMING);
                Map<String, Path> selected = selectedPaths(streaming, chapter, true);
                check(selected.size() == scriptCount, "wrong real fixture script count in Ep0" + chapter);
                checkCache(cached, data, profile, selected, alias);
                if (chapter == 2 || chapter == 6) check(!Files.exists(cached.resolve(DUMMY)), "extra dummy was cached");
                if (chapter == 3 || chapter == 6) {
                    Path source = tipsSource(chapter, data, profile.tipsFile);
                    Path expected = data.resolve(chapter == 3 ? STREAMING + "/tips.json" : "tips.json");
                    check(source.equals(expected), "wrong expected real tips fixture for Ep0" + chapter);
                    byte[] alternate = Files.readAllBytes(source);
                    if (chapter == 3) check(!Arrays.equals(alternate, Files.readAllBytes(data.resolve("tips.json"))),
                            "Ep03 primary and fallback tips must have distinct raw bytes");
                    else check(Files.readString(source).contains("\r\n"), "Ep06 fixture lacks CRLF tips");
                }
                if (chapter == 6) {
                    for (String stem : MOVED) {
                        sameBytes(streaming.resolve(UPDATE + stem + ".mg"), cached.resolve(UPDATE + stem + ".mg"));
                        check(!Files.exists(cached.resolve(ORIGINAL + stem + ".mg")), "migration cached at old path: " + stem);
                    }
                    check(Files.isRegularFile(cached.resolve(ORIGINAL + "&endroll_sion.mg")), "unmoved script changed directory");
                }
                Path marker = cached.getParent().resolve(MARKER);
                Files.setLastModifiedTime(marker, REUSE_STAMP);
                FileTime stamped = Files.getLastModifiedTime(marker);
                checkStrictFaults(context, data, caches, chapter, baseline);
                TreeData reused = tree(context, data, "");
                check(cached.equals(reused.prepare().toPath()), "cache location changed on re-import");
                checkAlias(reused, alias);
                check(Files.getLastModifiedTime(marker).equals(stamped), "verified cache was rewritten on re-import or refusal");
                if (chapter == 2 || chapter == 6) {
                    // A stale dummy in private storage must not survive verified cache reuse.
                    Files.copy(streaming.resolve(DUMMY), cached.resolve(DUMMY));
                    TreeData repaired = tree(context, data, "");
                    check(cached.equals(repaired.prepare().toPath()), "cache location changed after repair");
                    checkAlias(repaired, alias);
                    check(!Files.exists(cached.resolve(DUMMY)), "stale dummy survived cache repair");
                }
                checkCache(cached, data, profile, selected, alias);
                System.out.printf("prepared\t%d\t%s%n", chapter, cached);
                System.out.printf("PASS Ep%02d: alternate identity, actual cached bytes, independent cache and re-use%n", chapter);
            }
            check(Files.readString(baselineMarker).equals(baseline + "\n"), "baseline marker altered: " + baselineCache);
            try (var files = Files.walk(baselineCache)) {
                check(files.filter(Files::isRegularFile).collect(Collectors.toSet()).equals(baselineTimes.keySet()),
                        "baseline cache file set changed: " + baselineCache);
            }
            for (var file : baselineTimes.entrySet()) {
                check(file.getValue().equals(Files.getLastModifiedTime(file.getKey())), "baseline file rewritten: " + file.getKey());
            }
            if (baselineData != null) {
                checkCache(baselineCache.resolve(STREAMING), baselineData, profile, baselineScripts, baseline);
                System.out.printf("PASS baseline Ep%02d: unlabelled import, stable original cache and marker%n", chapter);
            }
        }
        check(acceptedCaches.size() == 8, "wrong number of verified alternate caches");
        System.out.println("PASS TreeData external regression (8 aliases, Ep07 warning, strict provider faults)");
    }
}
