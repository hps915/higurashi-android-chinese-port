// Per-chapter immutable metadata shared across Chapters 1-8.
#pragma once
#include <array>
#include <string_view>

namespace mg {

enum class TipsMode {
    UnlockChapter, // Ep01-04 (A-era: UnlockChapter vs L*Day / G*Day)
    Range,         // Ep05-08 (B-era: NewTipsStart, NewTipsCount, GTotalTips, GFlag_GameClear)
};

struct ChapterProfile {
    int chapter = 0;                       // 1..8 (0 = unregistered/synthetic fallback)
    std::string_view dataDir;              // "HigurashiEp01_Data" .. "HigurashiEp08_Data"
    std::string_view displayTitle;         // UTF-8 chapter title
    std::string_view dllSha256;            // Managed/Assembly-CSharp.dll SHA-256
    std::string_view dataId;               // Canonical profile data ID
    bool useChineseDir = true;             // true Ep01-07, false Ep08 (Chinese in CompiledUpdateScripts)
    int expectedMgCount = 0;
    std::string_view tipsFile;             // "tips.json" Ep01-07, "StreamingAssets/Data/tips.txt" Ep08
    TipsMode tipsMode = TipsMode::UnlockChapter;
    std::string_view castReviewScript;     // "omake_01".."omake_04", "staffroom"
    std::string_view tipsBgm;              // "msys14" Ep01-04, "OMAKE2" Ep05-08
    std::string_view titleArt;             // Relative title background image under StreamingAssets
    std::string_view atlasCacheDir;        // "ep01-ui-atlas-v2" for Ep01, "" fallback for Ep02-08
    bool hasChapterJumpJson = false;       // Ep04 chapterjump.json
    bool hasFlagsTxt = false;              // Ep08 Data/{localflags,globalflags}.txt
    bool hasFragments = false;             // Ep08 Data/fragmentdata.txt + fragment screens
    // Runtime behavior flags (enabled for all registered chapters Ep01-08).
    bool showLockedTips = false;           // true for Ep01-04 (UnlockChapter mode==2); false for fallback/Range
    bool slowSkipDelay = true;             // GSlowSkip page delay
    bool carryVoiceCut = true;             // GCutVoiceOnClick carry-over across intermediate waits
    bool voiceSlotProtection = true;       // voiceOwnsAliasSlot_, missing-cue guard, batch retirement
};

// Returns nullptr if chapter is not in 1..8.
const ChapterProfile* chapterProfileFor(int chapter);
// Resolves a baseline or registered variant ID to its chapter's canonical profile.
// Returns nullptr for unknown IDs. Keep the supplied ID for saves.
const ChapterProfile* chapterProfileForDataId(std::string_view dataId);
// True only for an ID registered for this chapter.
bool chapterDataIdMatches(int chapter, std::string_view dataId);
// All 8 registered chapter profiles in chapter order (1..8).
const std::array<ChapterProfile, 8>& allChapterProfiles();

// Ep01 pinned tables preserved verbatim for backward compatibility.
extern const std::array<const char*, 16> kEp01ChapterBlocks;
extern const std::array<const char*, 20> kEp01TipTitles;

} // namespace mg
