package org.higurashi.aplus.lab;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Verified immutable metadata for Chapters 1-8 (sourced from chapter-constants.json). */
final class ChapterRegistry {
    enum TipsMode { UNLOCK_CHAPTER, RANGE }
    static final List<Integer> EP08_UI_DONORS = Collections.unmodifiableList(Arrays.asList(6,5,7));

    static final class Entry {
        final int chapter;
        final String dataDir;
        final String displayTitle;
        final String dllSha256;
        final String dataId;
        final String scriptInventorySha256;
        final String eagent2DataId;
        final String eagent2Warning;
        final String eagent2NormalizedTipsSha256;
        final boolean useChineseDir;
        final int expectedMgCount;
        final String tipsFile;
        final String tipsSha256;
        final TipsMode tipsMode;
        final String castReviewScript;
        final String tipsBgm;
        final boolean hasChapterJumpJson;
        final boolean hasFlagsTxt;
        final boolean hasFragments;
        final String titleArt;
        final String atlasCacheDir;
        final int atlasLength;
        final String atlasSha256;
        final Map<String, String> auxFiles;

        Entry(int chapter, String dataDir, String displayTitle, String dllSha256, String dataId,
              String scriptInventorySha256, String eagent2DataId, String eagent2Warning,
              String eagent2NormalizedTipsSha256,
              boolean useChineseDir, int expectedMgCount, String tipsFile, String tipsSha256,
              TipsMode tipsMode, String castReviewScript, String tipsBgm,
              boolean hasChapterJumpJson, boolean hasFlagsTxt, boolean hasFragments,
              String titleArt, String atlasCacheDir, int atlasLength, String atlasSha256,
              Map<String, String> auxFiles) {
            this.chapter = chapter;
            this.dataDir = dataDir;
            this.displayTitle = displayTitle;
            this.dllSha256 = dllSha256;
            this.dataId = dataId;
            this.scriptInventorySha256 = scriptInventorySha256;
            this.eagent2DataId = eagent2DataId;
            this.eagent2Warning = eagent2Warning;
            this.eagent2NormalizedTipsSha256 = eagent2NormalizedTipsSha256;
            this.useChineseDir = useChineseDir;
            this.expectedMgCount = expectedMgCount;
            this.tipsFile = tipsFile;
            this.tipsSha256 = tipsSha256;
            this.tipsMode = tipsMode;
            this.castReviewScript = castReviewScript;
            this.tipsBgm = tipsBgm;
            this.hasChapterJumpJson = hasChapterJumpJson;
            this.hasFlagsTxt = hasFlagsTxt;
            this.hasFragments = hasFragments;
            this.titleArt = titleArt;
            this.atlasCacheDir = atlasCacheDir;
            this.atlasLength = atlasLength;
            this.atlasSha256 = atlasSha256;
            this.auxFiles = Collections.unmodifiableMap(new LinkedHashMap<>(auxFiles));
        }

        boolean nativeChineseUi() {
            return chapter != 8;
        }

        Map<String, String> pinnedScripts() {
            return chapter == 1 ? DataProfile.scripts() : null;
        }

        String saveRoot() {
            return "saves/ep0" + chapter + "/" + dataId;
        }
    }

    private static Map<String, String> aux(String... kv) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) map.put(kv[i], kv[i + 1]);
        return map;
    }

    private static final Entry[] ENTRIES = {
        new Entry(1, "HigurashiEp01_Data", "鬼隐篇",
                DataProfile.DLL, DataProfile.ID,
                "9a555dcebc367fcfa545ebb966d1726d7dbe2bd7c84e614363bce26cebd71d50",
                "595510231ce39745ee5a28b5a46b183da8b98cb5b526da6396966e1db8ae5fb2", "", "",
                true, 82, "tips.json", DataProfile.TIPS,
                TipsMode.UNLOCK_CHAPTER, "omake_01", "msys14",
                false, false, false,
                "cg/haikei.png", "ep01-ui-atlas-v2",
                101173904, "23c5d60d2f8985e59084ed1fb126b92bf3343fcd478613a7ce9b5df9a933db35",
                Collections.emptyMap()),
        new Entry(2, "HigurashiEp02_Data", "绵流篇",
                "8948b6d49881f0237d5d7739718c8c80f408f36b115627a4f58d601ec3e8ae23",
                "ef28552d3383013e8c978dbe844d2a6d4e4f1af16742148bbc7df6995cc7899d",
                "27182f13ecc5e9aac3f052dd5ff93717a3a925e19724adc92b992e24ad779d47",
                "de115a8c97b1903a60575515fa3cf0383c331d6edde50fa7760e6a84c0144f61", "", "",
                true, 102, "tips.json",
                "06ed5c14dd365c6bf22ce0ecdc8f3e98a878c6d195486af078325a4684de0772",
                TipsMode.UNLOCK_CHAPTER, "omake_02", "msys14",
                false, false, false,
                "cg/background/jsa1.png", "ep02-ui-atlas-v1",
                99926256, "f446c85c1cfab964c4650e151d5e1acaa6fbb889e7da49d625a8251001dce4a9",
                Collections.emptyMap()),
        new Entry(3, "HigurashiEp03_Data", "祟杀篇",
                "2edcb0faf8c4d86a53e34af98c102535c56760d883dbdc8c09aed4576cc60e73",
                "4a3485df44c2410b3261bed40b55ce093291ede4b92d7f8e1af89233d9bd3e0d",
                "738da80b17e2ff1356d57e6d9df9697ecb2d03fc44f1f00de2fd268aa29c426d",
                "f03a2479bc07f72dcbfffdbdeac5d903ce4f8dfb1809b3612a49b40c7a0c5d33", "",
                "028e6cbc692eca65794f7205d88d3a8bf434859d77b736dab0a2306b0ea781d7",
                true, 83, "tips.json",
                "8f522540727a0e0c387ee38684e2767ccce987bb0a97979bc2b2cfc634096fb8",
                TipsMode.UNLOCK_CHAPTER, "omake_03", "msys14",
                false, false, false,
                "cg/background/ho1.png", "ep03-ui-atlas-v1",
                96908760, "5302abe9b5bdceadc6abf39ecf73ed071a9ab93eb8693bc718ac62b427ef538f",
                Collections.emptyMap()),
        new Entry(4, "HigurashiEp04_Data", "暇溃篇",
                "3ad3b2b18fd20b6c1f11141540797f1fdd75d395994fbc583571c5ec2f65c0fe",
                "09e39ead61d971690c173a8b17080cc8db0bcb01fced24279a1f31c863972810",
                "3a91e19a4293636afad097f2baf18702355ee6d739e66a92fbc2698c76c11aee",
                "264712648f9afd0df8c6098519842513e55dca7a8db0e3e0ecea02ad1777f0b5", "", "",
                true, 42, "tips.json",
                "17c3b23de2320e7b289bdaa6e198608fa41960249360074377af80d2127dbebe",
                TipsMode.UNLOCK_CHAPTER, "omake_04", "msys14",
                true, false, false,
                "cg/background/js1.png", "ep04-ui-atlas-v1",
                113673120, "4484762bcd0ee468c78420aae9c703e9bf64d47defc8cbc49c41d6ee1b63f41b",
                aux("chapterjump.json", "06a0f68b3cb152ca39b69509e8211c8c760e26e7cc79e4e452be3fdc6cff96da")),
        new Entry(5, "HigurashiEp05_Data", "目明篇",
                "f94c1be93c8485af85d180c3ba7e1ebb494f11c56a8fe32edd17dd57f617c177",
                "1615554b437f19d9facc806e2f86710b1bcf7d6a26ec813a39220a6edee3218a",
                "45b8e1f953710a63498bfc0d30975936c410f95a9b990c3611a4b2fafc298ee4",
                "d38204bc729c60b321f8279eccac9ddd2a46fb69a8f959210e111d3ba926346c", "", "",
                true, 103, "tips.json",
                "45c5666be68c65e0ca68af0f78a4bdea04d049e6e3f495a8d22addc0e163ca66",
                TipsMode.RANGE, "staffroom", "OMAKE2",
                false, false, false,
                "cg/background/so2.png", "ep05-ui-atlas-v1",
                99003012, "0a71d797e052f5b9f24a4665b62a73425e3cfa236b50b6e631bab88b3f6f0d0f",
                Collections.emptyMap()),
        new Entry(6, "HigurashiEp06_Data", "罪灭篇",
                "31cd2e060c40a39a7e1266cfac2e72ada5a04f1ef9629accad73659e563db224",
                "aaa9ebb3c5fbf44945f10c991a243d16395ae4260807b75a747d83e419128c7c",
                "d4e962698118d784376520c76ef423e8b194d159b577ecfca22e7c726f56c414",
                "02f77b1685189c73aa2d969be0370d6913daf360be3971b71b61f0adf451294e", "",
                "18e8029036449b030d3b9f2589d78f2760488a7c802d24b692d9e6c2e4de678f",
                true, 66, "tips.json",
                "18e8029036449b030d3b9f2589d78f2760488a7c802d24b692d9e6c2e4de678f",
                TipsMode.RANGE, "staffroom", "OMAKE2",
                false, false, false,
                "cg/g1_01_menu.png", "ep06-ui-atlas-v1",
                99003956, "b54ca9e7d9b6843b44eb16ba2bb112430e165c42520974de2de320f6e5fdb031",
                Collections.emptyMap()),
        new Entry(7, "HigurashiEp07_Data", "皆杀篇",
                "098bbce3a81fa49576eb117fd220b9d19701c7593083828c8429b6275df22bba",
                "5762028170d92d9ad0a4ac34dbd4d4b5870ed3dc0ddd6ac277637945163f7635",
                "5035cde63eddf680c56b070ca9348e7b2f503005d94c6e11016aefc476985e75",
                "b65159475ad658f26ea025f58fa3ea73b13699554f40cbfa4d188b450bf11285",
                "该版本的原始整合包曾测得 3,335 个语音资源缺失（比基线多 3,328 个），部分台词可能无声。", "",
                true, 63, "tips.json",
                "5df505ac535dde789b11d66fe34e7403f90ec300ef5c382a4ca2d4c5eab5135e",
                TipsMode.RANGE, "staffroom", "OMAKE2",
                false, false, false,
                "cg/ji1_menu.png", "ep07-ui-atlas-v1",
                115779788, "cfb8491fd12c2db90a891fd96f02dd3f5579d3eda51476a70576343d93f5c2a2",
                aux("StreamingAssets/Data/tips.txt", "606e5e22852d51d553255a4abee0b7d482263fd9f2125d736b9c6fdb40165a71")),
        new Entry(8, "HigurashiEp08_Data", "祭囃篇",
                "8a22dd1e89c5c81762618be0901dfa9f0f32c9813d6ce9bc053503a24e3ea4ad",
                "fb6a1c16e0eb8f193f344559f45b7da4bf945633490b076bfa52155509a000a1",
                "b5b8275645692223854288609ce63827999fb0bcde377cb4fe3cc8c297d8d5e6",
                "7e249a71e7f505de60ec25550641bf7f7b8ebe4f7c3df577c4e867de9ae7f785", "", "",
                false, 98, "StreamingAssets/Data/tips.txt",
                "d90009f965e1e29cee52e121e6fe0fa2ffd234391050ee158a771ce7f333c035",
                TipsMode.RANGE, "staffroom", "OMAKE2",
                false, true, true,
                "cg/background/jt1.png", "ep08-ui-atlas-v1",
                146168624, "fafae153f0f293c6434ec09c2738a625f176f651cd8557a971a5acd59838e1cb",
                aux("StreamingAssets/Data/localflags.txt", "0f07e05422892ba27947dfe3e430303c45d0ea80ba94216c1f52d972d35a88bf",
                    "StreamingAssets/Data/globalflags.txt", "57cfb9addd7f3d20528ce1093aef9e865d388d9351aa09c1c911606b200702aa",
                    "StreamingAssets/Data/fragmentdata.txt", "f5e90b09e0ee02c5d0bfe138c28781770798068e3afe8133c2cd927ae10d10a0")),
    };

    private static final List<Entry> ALL = Collections.unmodifiableList(Arrays.asList(ENTRIES));

    private ChapterRegistry() { }

    static List<Entry> all() { return ALL; }

    static Entry forChapter(int chapter) {
        return chapter >= 1 && chapter <= ENTRIES.length ? ENTRIES[chapter - 1] : null;
    }

    static Entry forDataDir(String dirName) {
        if (dirName == null) return null;
        String key = dirName.toLowerCase(Locale.ROOT);
        for (Entry entry : ENTRIES) {
            if (entry.dataDir.toLowerCase(Locale.ROOT).equals(key)) return entry;
        }
        return null;
    }

    static Entry forDataId(String dataId) {
        if (dataId == null) return null;
        for (Entry entry : ENTRIES) {
            if (entry.dataId.equals(dataId)
                    || entry.eagent2DataId.equals(dataId)) return entry;
        }
        return null;
    }
}
