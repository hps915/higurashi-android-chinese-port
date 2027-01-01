// The game: script interpreter + scene/text/audio state + UI requests.
//
// Time is engine milliseconds (`now`). Each frame the host calls update(dt); the script runs
// until something blocks (a wait, text waiting for a tap, an animation with block=TRUE, or a
// screen like the title menu that the UI must answer with uiDone()).
#pragma once
#include <array>
#include <cstdint>
#include <deque>
#include <functional>
#include <map>
#include <memory>
#include <optional>
#include <random>
#include <set>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

#include "assets.h"
#include "audio.h"
#include "chapter_profile.h"
#include "json.h"
#include "memory.h"
#include "mgfile.h"
#include "scene.h"
#include "script.h"
#include "text.h"

namespace mg {

struct Value {
    enum Type { Null, Int, Str } type = Null;
    int i = 0;
    std::string s;
    static Value of(int v) { Value x; x.type = Int; x.i = v; return x; }
    static Value of(std::string v) { Value x; x.type = Str; x.s = std::move(v); return x; }
    int asInt() const;
    std::string asStr() const { return type == Str ? s : type == Int ? std::to_string(i) : std::string(); }
};

struct UiRequest {
    enum Kind {
        None, Title, ChapterPreview, ChapterScreen, Tips, Extras, Select, LanguagePrompt, Movie,
        Fragments
    } kind = None;
    int arg = 0;                      // Tips: 0 all (local), 1 new, 2 all (global); ChapterScreen: 0 standard, 1 fragment
    std::vector<std::string> choices; // Select
};

struct Tip {
    int id = 0;
    std::string script, title, titleJp;
    int unlockChapter = 0;
};

struct ChapterBlock {
    std::string blockName;
    int chapterNumber = 0;
    std::string titleEn, titleJp;
};

struct Fragment {
    int id = 0;
    std::string script, title, description, titleJp, descriptionJp;
    std::vector<int> prereqs;
};

enum class FragmentBadge {
    Unviewed = 0,
    Viewed = 1,
    Broken = 2,
    BrokenButFixable = 3,
};

struct MessageColor {
    bool enabled = false;
    int r = 255, g = 255, b = 255;
};

struct ActiveFragmentEffect {
    bool active = false;
    std::string cubemap;
    std::string name;
    double fadeMs = 0;
};

// Message window geometry from ModADV/NVLModeSettingLoad (07th-Mod), in UI units.
struct WindowLayout {
    std::string nameFormat = "{0}";
    int x = 0, y = -10, w = 1240, h = 720; // vanilla defaults; 07th-Mod sets its own
    int marginL = 60, marginT = 30, marginR = 50, marginB = 30;
    int fontId = 0, charSpacing = 0, lineSpacing = 8, fontSize = 34;
};

struct Frame {
    std::string file;
    int pc = 0;
};

struct SaveInfo {
    std::string slot;        // "01".."30", "quick"
    std::string description; // chapter / first words of the page
    long long time = 0;      // unix seconds
    bool exists = false;
};

enum class Wait { None, Time, Click, Typing, Actions, Ui, Slot, Ended };

class Game {
public:
    Game(const std::string& streamingAssets, const std::string& saveDir, std::unique_ptr<AudioBackend> audio);

    // Loads scripts (StreamingAssets/Update/*.txt), tips.json and global settings, then starts
    // the "init" script (or "flow" for releases without one). Returns false with `error` set.
    bool start(std::string& error);
    // Compiled-only mode uses a caller-verified chapter profile. No TXT fallback.
    bool startCompiled(const Opcodes& ops, bool chinese, const std::string& dataId, std::string& error);
    // Optional explicit chapter profile override (must be called before start/startCompiled).
    void setChapterProfile(const ChapterProfile& profile);
    const ChapterProfile& chapterProfile() const { return profile_; }
    static int pageCountForItems(size_t count) { return count == 0 ? 0 : static_cast<int>((count + 7) / 8 - 1); }
    std::map<std::string, std::string> sources;
    const auto& scripts() const { return scripts_; }
    const auto& stack() const { return stack_; }
    std::function<void(const Frame&, const Instr&, int)> onStep;
    std::function<void(int, const std::string&, const std::string&)> onAudio;
    std::function<void(const std::string&)> onImage;

    void update(double dtMs);
    void click();                      // tap / Enter
    void setSkipping(bool on);
    void setForceSkipping(bool on);
    void clearSkipping() { skipping_ = forceSkip_ = false; }
    bool skipping() const { return skipping_ || forceSkip_; }
    bool normalSkipping() const { return skipping_; }
    bool forceSkipping() const { return forceSkip_; }
    void setAuto(bool on);
    bool autoMode() const { return auto_; }

    const UiRequest& ui() const { return ui_; }
    uint64_t uiRequestId() const { return ui_.kind == UiRequest::None ? 0 : uiRequestId_; }
    void uiDone(int result);           // answer the current UiRequest (see game.cpp for meanings)
    bool canOpenExtras();
    bool canViewExtrasTips() const;
    Json visibleChapters();
    bool jumpChapter(int number);
    void setRightClickMenu(bool enabled);
    void setClickDuringAuto(bool enabled);
    bool setReaderOption(int op, int value);
    bool canCastReview();
    std::vector<int> visibleTipIndices(int mode);
    Json visibleTips();
    // Ep08 Fragment List screen helpers.
    const std::vector<Fragment>& fragments() const { return fragments_; }
    bool fragmentVisible(int id) const;
    FragmentBadge fragmentBadge(int id) const;
    Json visibleFragments() const;
    int fragmentPage() const { return flags.peekLocal("LFragmentPage"); }
    void setFragmentPage(int page);
    // Optional deterministic seed for GetRandomNumber(n) tests (not persisted in saves).
    void seedRandom(uint32_t seed) { rng_.seed(seed); }
    int randomInt(int bound);
    void warnOnce(const std::string& key, const std::string& msg);
    void quit() { wait_ = Wait::Ended; }
    bool ended() const { return wait_ == Wait::Ended; }

    Wait waitState() const { return wait_; }
    bool waitingForClick() const { return wait_ == Wait::Click; }
    bool waitingForTimedMotion() const { return wait_ == Wait::Actions && scene.hasParallelMotion(now_); }
    bool english() { return flags.getGlobal("GLanguage") != 0; }
    bool advMode() { return flags.getGlobal("GADVMode") == 1; }
    int messageSpeed();
    bool displayAdv() { return advMode() && !flags.getLocal("NVL_in_ADV"); }
    const WindowLayout& windowLayout() { return !advMode() ? nvl_ : displayAdv() ? adv_ : nvlInAdv_; }
    void syncTextMode() { flags.setGlobal("GLinemodeSp", displayAdv() ? 0 : 2); }
    bool seeking = false; // Checkpoint setup is not reader progress.
    bool needsTick() const {
        if (historyReplayOpen_) return historyReplayPending();
        return wait_ != Wait::Ui && wait_ != Wait::Ended &&
            (needsSceneTick() || hasActiveLipVoice());
    }
    bool lipOnlyTick() const { return !historyReplayOpen_ && !needsSceneTick() && hasActiveLipVoice(); }
    // Pull one snapshot on the game thread before composing layers or reading needsTick().
    bool refreshLipSync();
    bool hasActiveLipVoice() const;
    LayerImage resolveLayerImage(int layer, bool lips = true);
    std::string layerImage(int layer, bool lips) { return resolveLayerImage(layer, lips).name; }
    bool lipSyncEnabled() { return flags.getGlobal("GLipSync") == 1; }
    void setLipSync(bool enabled) { flags.setGlobal("GLipSync", enabled ? 1 : 0); }
    double now() const { return now_; }
    float screenWidth() const { return 480.0f / aspect_; } // script units; height is 480
    float guiOffset() const { return guiX_; }

    // State shared with the renderer, UI and save system.
    Scene scene;
    TextBox text;
    Flags flags;
    Variables vars;
    Assets assets;
    std::vector<Tip> tips;
    std::vector<ChapterBlock> chapterBlocks;
    SlotState slots[kSlotCount];
    std::string saveDir;
    std::string savePointJp, savePointEn;
    MessageColor messageColor;
    std::string windowBg;
    ActiveFragmentEffect activeFragment;
    bool inputEnabled = true, savingEnabled = true, skipEnabled = true, interfaceEnabled = true;
    bool trackAssets = false;           // tests: look up every image/audio name the scripts use

    // Diagnostics (tests and the error log).
    std::set<std::string> unknownCommands;
    std::vector<std::string> errors;
    long long instructionsRun = 0;
    int snapshotsTaken = 0;
    std::function<void(const std::string& line)> onTextLine; // tests: every OutputLine (current language)

    AudioBackend& audioBackend() { return *audio_; }
    bool globalsDirty() const { return flags.globalsDirty(); }
    bool readDirty() const { return readDirty_; }
    bool saveGlobals();

    // Saves (save.cpp). A snapshot is taken whenever a new page of text starts; saving writes
    // the latest snapshot, loading resumes at that page.
    bool canSave() const;
    bool save(const std::string& slot);
    bool canSaveAtClick() const;
    bool saveAtClick(const std::string& slot);
    bool saveManual(int value);
    bool loadManual(int value);
    Json manualSaves();
    std::string stateDigestInput();
    bool load(const std::string& slot);
    SaveInfo saveInfo(const std::string& slot);
    void takeSnapshot();

    // --- used by the command handlers (commands.cpp) ---
    Value eval(const Expr& e);
    int evalInt(const Expr& e) { return eval(e).asInt(); }
    std::string evalStr(const Expr& e);
    double dur(double ms) const { return skipping() ? 0 : ms; }
    // Preserve long moves until the blocking command can see the whole parallel group.
    double motionDuration(double ms) const { return ms >= kLongMotionMs ? ms : dur(ms); }
    void waitTime(double ms);
    void waitActions(bool sceneCut = false);
    void waitText(int mode);
    void clearMessage();
    void waitUi(UiRequest req);
    void waitSlot(int slot) {
        if (slot < 0 || slot >= kSlotCount) return;
        waitSlot_ = slot;
        wait_ = Wait::Slot;
    }
    void callScript(const std::string& file, const std::string& block);
    void jumpScript(const std::string& file, const std::string& block);
    void shiftSection(const std::string& block);
    void returnFromScript() { ret(); }
    Frame& current() { return cur_; }
    void repeatCurrentInstruction() { cur_.pc--; }
    void error(const std::string& msg);
    void touchImage(const std::string& name);
    void playAudio(int slot, const std::string& folders, const std::string& name, int volume, bool loop,
                   double fadeInMs);
    void stopSlot(int slot, double fadeOutMs = 0);
    void playVoice(int channel, const std::string& name, int volume, int lipCharacter = -1);
    void bindCharacter(int layer, int character, const std::string& prefix, const std::string& expression);
    bool startHistoricalReplay(size_t historyIndex);
    void pollHistoricalReplay();
    void stopHistoricalReplay();
    bool requestTitleReturn();
    bool openExtras();
    float slotVolume(int slot, int scriptVolume);
    std::string bgmFolders();
    std::string seFolders();

    WindowLayout adv_, nvl_, nvlInAdv_;
    std::vector<std::string> bgmSets, seSets;
    struct AudioSet { std::string name; int bgm, bgmFlow, se, seFlow; };
    std::vector<AudioSet> audioSets;
    std::map<int,std::map<int,SlotState>> music;
    void requestBgm(int slot, const std::string& name, int volume, double ms, int flow = -1);
    bool forgetBgm(int slot, int flow = -1);
    bool selectAudioSet(int index);
    float aspect_ = 0.75f; // height / width; 07th-Mod sets 0.5625 (16:9)
    float guiX_ = 0;
    int speedOverride = -1;

private:
    std::string dataId_;
    ChapterProfile profile_;
    bool profileExplicit_ = false;
    std::vector<Fragment> fragments_;
    std::mt19937 rng_{std::random_device{}()};
    bool enter(std::string& error);
    void runScript();
    void step();
    void ret();
    void execCall(const Expr& call, Value* result);
    void loadTips(const std::string& path);
    void loadChapterJump(const std::string& path);
    void loadFragments(const std::string& path);
    void loadGlobals();
    void resolveWait();
    void setSkipFlag(bool& flag, bool on);
    bool needsSceneTick() const {
        return !waitingForClick() || text.typing(now_) || skipping() || auto_ || scene.busy(now_) ||
            scene.shake.active;
    }
    double readingDeadline();
    bool canStartSkipping() const;
    void stopVoices(const std::array<uint64_t, kVoiceChannelCount>* previous = nullptr);
    void stopAllAudio();
    void fadeBgmForUi(int slot, double ms);
    void saveRestoreChapterAudio();
    bool hasBlock(const std::string& file, const std::string& block) const;
    const ChapterBlock* unlockedChapterBlock(int number);
    const Fragment* findFragment(int id) const;
    bool fragmentPrereqsMet(const Fragment& entry) const;
    bool tipVisible(int index, int mode);
    bool validSave(const Json& record) const;
    Json makeSnapshot();
    void addResumeState(Json& record);
    void captureChapterSavePoint();
    bool writeSave(const std::string& slot, Json record, const std::string& description);

    struct LipVoice {
        int character = -1, layer = -1;
        uint64_t layerGeneration = 0, slotGeneration = 0;
        int mouth = 0;
        bool needsSample = false;
    };
    bool currentLipVoice(int channel) const;
    bool canAnimateMouth();
    bool isVoiceSlot(int slot) const;
    void invalidateVoiceSlot(int slot);
    const Layer::CharacterImages& resolveCharacterImages(Layer& layer);
    bool historyReplayPending() const;
    void updateHistoryReplay();

    std::unique_ptr<AudioBackend> audio_;
    std::map<std::string, ScriptFile> scripts_;
    std::vector<Frame> stack_;
    Frame cur_;
    double now_ = 0;
    Wait wait_ = Wait::None;
    double waitUntil_ = 0;
    int waitSlot_ = -1;
    UiRequest ui_;
    uint64_t uiRequestId_ = 0;
    std::map<std::string, std::set<int>> read_;
    const ScriptFile* curScript_ = nullptr;
    std::string curReadFile_;
    std::set<int>* curReadSet_ = nullptr;
    bool readDirty_ = false, forceSkip_ = false;
    bool skipping_ = false;
    uint64_t nextLayerGeneration_ = 0;
    struct PendingVoiceCut {
        uint64_t pageGeneration;
        bool emptyPage;
        std::array<uint64_t, kVoiceChannelCount> voices;
    };
    std::optional<PendingVoiceCut> pendingVoiceCut_;
    std::array<uint64_t, kVoiceChannelCount> voiceGenerations_{};
    std::array<LipVoice, kVoiceChannelCount> lipVoices_{};
    bool voiceOwnsAliasSlot_ = false;
    bool voiceBatchOpen_ = false;
    std::deque<HistoryVoiceBatch> historyWaves_;
    std::array<bool, kHistorySlotCount> historySlots_{};
    std::array<int, kHistorySlotCount> historyVolumes_{};
    bool historyReplayOpen_ = false;
    struct ChapterAudio {
        std::array<SlotState, kSeBase> slots;
        std::map<int, std::map<int, SlotState>> music;
    };
    std::optional<ChapterAudio> chapterAudio_;
    struct TipRead {
        size_t depth;
        bool previouslySavingEnabled;
    };
    std::optional<TipRead> tipRead_;
    bool rightClickMenuConfigured_ = false;
    bool auto_ = false;
    bool clearAtInput_ = false;
    uint64_t textPageGeneration_ = 0;
    double autoAt_ = -1, slowSkipAt_ = 0, nextFlush_ = 2000, hardFlush_ = 10000;
    bool saveDirReady_ = false;
    std::string saveDirCreated_;
    int continuousSteps_ = 0;
    std::set<std::string> warnedUnknown_;
    Json snapshot_;
    Json chapterSnapshot_;
};

// Command table (commands.cpp).
using Handler = Value (*)(Game&, const std::vector<Expr>&);
const std::unordered_map<std::string_view, Handler>& commandTable();

} // namespace mg
