#include "chapter_profile.h"

namespace mg {
namespace {

struct ChapterDataAlias {
    int chapter;
    std::string_view dataId;
};

// Verified EAgent_2 IDs, matching the launchable variants in Android's ChapterRegistry.
constexpr std::array<ChapterDataAlias, 8> kEAgent2Aliases = {{
    {1, "595510231ce39745ee5a28b5a46b183da8b98cb5b526da6396966e1db8ae5fb2"},
    {2, "de115a8c97b1903a60575515fa3cf0383c331d6edde50fa7760e6a84c0144f61"},
    {3, "f03a2479bc07f72dcbfffdbdeac5d903ce4f8dfb1809b3612a49b40c7a0c5d33"},
    {4, "264712648f9afd0df8c6098519842513e55dca7a8db0e3e0ecea02ad1777f0b5"},
    {5, "d38204bc729c60b321f8279eccac9ddd2a46fb69a8f959210e111d3ba926346c"},
    {6, "02f77b1685189c73aa2d969be0370d6913daf360be3971b71b61f0adf451294e"},
    {7, "b65159475ad658f26ea025f58fa3ea73b13699554f40cbfa4d188b450bf11285"},
    {8, "7e249a71e7f505de60ec25550641bf7f7b8ebe4f7c3df577c4e867de9ae7f785"},
}};

} // namespace

const std::array<const char*, 16> kEp01ChapterBlocks = {
    "Day1", "Day2", "Day3", "Day4", "Day5", "Day9", "Day9_2", "Day10",
    "Day11", "Day12", "Day13", "Day14", "Day14_2", "Day15", "Day15_2", "Day15_3"
};

const std::array<const char*, 20> kEp01TipTitles = {
    "我们是混合编班？", "我们可以不穿校服？", "前原宅邸", "水坝工地碎尸案（报纸版）",
    "雏见泽水坝计划", "周刊专题报道", "蕾娜这个名字是怎么回事？", "传阅板",
    "北条夫妇坠落事故", "古手神社神主病逝", "主妇遇害案", "无线电记录",
    "凶手至少有四人？", "搜查笔记", "本部长通告", "能诱发自杀的药物？",
    "威胁", "没什么精神呢。", "双重人格？？？", "在七号超市"
};

const std::array<ChapterProfile, 8>& allChapterProfiles() {
    // Verified against build/p25-checks/chapter-constants.json (schema higu-chapter-constants-v1).
    static const std::array<ChapterProfile, 8> kProfiles = {{
        {
            1, "HigurashiEp01_Data", "鬼隐篇",
            "39ff63420d53a7f494659e9787de1ff8f53d4c5ede1ceb002125b31a810c64be",
            "334a56418617e4da9ebbe2306c8d6ef4df784a737e8ff79c747be4b36a91d188",
            true, 82, "tips.json", TipsMode::UnlockChapter,
            "omake_01", "msys14", "cg/haikei.png", "ep01-ui-atlas-v2",
            false, false, false, true, true, true, true
        },
        {
            2, "HigurashiEp02_Data", "绵流篇",
            "8948b6d49881f0237d5d7739718c8c80f408f36b115627a4f58d601ec3e8ae23",
            "ef28552d3383013e8c978dbe844d2a6d4e4f1af16742148bbc7df6995cc7899d",
            true, 102, "tips.json", TipsMode::UnlockChapter,
            "omake_02", "msys14", "cg/background/jsa1.png", "",
            false, false, false, true, true, true, true
        },
        {
            3, "HigurashiEp03_Data", "祟杀篇",
            "2edcb0faf8c4d86a53e34af98c102535c56760d883dbdc8c09aed4576cc60e73",
            "4a3485df44c2410b3261bed40b55ce093291ede4b92d7f8e1af89233d9bd3e0d",
            true, 83, "tips.json", TipsMode::UnlockChapter,
            "omake_03", "msys14", "cg/background/ho1.png", "",
            false, false, false, true, true, true, true
        },
        {
            4, "HigurashiEp04_Data", "暇溃篇",
            "3ad3b2b18fd20b6c1f11141540797f1fdd75d395994fbc583571c5ec2f65c0fe",
            "09e39ead61d971690c173a8b17080cc8db0bcb01fced24279a1f31c863972810",
            true, 42, "tips.json", TipsMode::UnlockChapter,
            "omake_04", "msys14", "cg/background/js1.png", "",
            true, false, false, true, true, true, true
        },
        {
            5, "HigurashiEp05_Data", "目明篇",
            "f94c1be93c8485af85d180c3ba7e1ebb494f11c56a8fe32edd17dd57f617c177",
            "1615554b437f19d9facc806e2f86710b1bcf7d6a26ec813a39220a6edee3218a",
            true, 103, "tips.json", TipsMode::Range,
            "staffroom", "OMAKE2", "cg/background/so2.png", "",
            false, false, false, false, true, true, true
        },
        {
            6, "HigurashiEp06_Data", "罪灭篇",
            "31cd2e060c40a39a7e1266cfac2e72ada5a04f1ef9629accad73659e563db224",
            "aaa9ebb3c5fbf44945f10c991a243d16395ae4260807b75a747d83e419128c7c",
            true, 66, "tips.json", TipsMode::Range,
            "staffroom", "OMAKE2", "cg/g1_01_menu.png", "",
            false, false, false, false, true, true, true
        },
        {
            7, "HigurashiEp07_Data", "皆杀篇",
            "098bbce3a81fa49576eb117fd220b9d19701c7593083828c8429b6275df22bba",
            "5762028170d92d9ad0a4ac34dbd4d4b5870ed3dc0ddd6ac277637945163f7635",
            true, 63, "tips.json", TipsMode::Range,
            "staffroom", "OMAKE2", "cg/ji1_menu.png", "",
            false, false, false, false, true, true, true
        },
        {
            8, "HigurashiEp08_Data", "祭囃篇",
            "8a22dd1e89c5c81762618be0901dfa9f0f32c9813d6ce9bc053503a24e3ea4ad",
            "fb6a1c16e0eb8f193f344559f45b7da4bf945633490b076bfa52155509a000a1",
            false, 98, "StreamingAssets/Data/tips.txt", TipsMode::Range,
            "staffroom", "OMAKE2", "cg/background/jt1.png", "",
            false, true, true, false, true, true, true
        },
    }};
    return kProfiles;
}

const ChapterProfile* chapterProfileFor(int chapter) {
    if (chapter < 1 || chapter > 8) return nullptr;
    return &allChapterProfiles()[static_cast<size_t>(chapter - 1)];
}

const ChapterProfile* chapterProfileForDataId(std::string_view dataId) {
    for (const auto& profile : allChapterProfiles()) {
        if (profile.dataId == dataId) return &profile;
    }
    for (const auto& alias : kEAgent2Aliases) {
        if (alias.dataId == dataId) return chapterProfileFor(alias.chapter);
    }
    return nullptr;
}

bool chapterDataIdMatches(int chapter, std::string_view dataId) {
    const auto* profile = chapterProfileForDataId(dataId);
    return profile && profile->chapter == chapter;
}

} // namespace mg
