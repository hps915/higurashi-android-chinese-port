#include <array>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <string>
#include <vector>

#include "fixture.h"
#include "game.h"
#include "mgwrite.h"

using namespace mg;

namespace {
constexpr char ep01Id[] = "334a56418617e4da9ebbe2306c8d6ef4df784a737e8ff79c747be4b36a91d188";
int checks, failures;
#define CHECK(test) do { ++checks; if (!(test)) { ++failures; std::printf("FAIL %d: %s\n", __LINE__, #test); } } while (0)

struct Audio final : AudioBackend {
    struct Slot {
        std::string path;
        unsigned generation = 0;
        float volume = 0;
        float pcm = 0;
        bool active = false;
    };
    std::array<Slot, kSlotCount> slots;
    std::vector<int> stops;
    void play(int slot, const std::string& path, float volume, bool, double) override {
        auto& s = slots.at(slot);
        s = {path, s.generation + 1, volume, 0, !path.empty()};
    }
    void stop(int slot, double) override {
        stops.push_back(slot);
        play(slot, "", 0, false, 0);
    }
    void setVolume(int slot, float volume, double) override { slots.at(slot).volume = volume; }
    bool playing(int slot) override { return slots.at(slot).active; }
    float level(int slot) override { return slots.at(slot).pcm; }
    void prepared(int slot, unsigned generation, float value) {
        auto& s = slots.at(slot);
        if (s.generation == generation && s.active) s.pcm = value;
    }
};

void source(const std::string& root, const std::string& name, const std::string& code) {
    fs::create_directories(fs::u8path(root + "/CompiledScripts"));
    std::ofstream out(fs::u8path(root + "/CompiledScripts/" + name + ".mg"), std::ios::binary);
    out << mgtest::encode(compileScript(name, code));
    if (!out) throw std::runtime_error("compiled fixture source failed");
}

struct Fixture {
    Audio* audio;
    std::unique_ptr<Game> game;
    explicit Fixture(const std::string& root, const char* profile = ep01Id) {
        auto backend = std::make_unique<Audio>();
        audio = backend.get();
        game = std::make_unique<Game>(root, root + "/save", std::move(backend));
        game->assets.media = [](const std::string& path) {
            return path.find("missing") == std::string::npos ? "fixture:" + path : "";
        };
        std::string error;
        if (!game->startCompiled(mgOpcodes(), true, profile, error)) throw std::runtime_error(error);
        game->speedOverride = 100;
    }
};

void testVoiceBatches() {
    const auto root = scratch("p24-voice");
    source(root, "init", R"(void main() {
        PlayBGM(0,"bgm",128,0);
        PlayVoice(0,"old",128);
        PlayVoice(8,"old-alias",128);
        Wait(50);
        PlayVoice(2,"old-partner",128);
        OutputLineAll(NULL,"Old",Line_Normal);
        PlayVoice(0,"",128);
        PlayVoice(8,"missing",128);
        OutputLineAll(NULL,"Narration",Line_Normal);
        PlayVoice(3,"new",128);
        PlayVoice(4,"new-partner",128);
        OutputLineAll(NULL,"Continuation",Line_Continue);
        PlaySE(0,"effect",128,0);
        PlayVoice(5,"new-line",128);
        OutputLineAll(NULL,"New line",Line_Normal);
    })");
    Fixture fx(root);
    auto& g = *fx.game;
    auto& audio = *fx.audio;
    g.update(0);
    CHECK(g.waitState() == Wait::Time && audio.playing(6) && audio.playing(14));
    const unsigned old = audio.slots[6].generation;
    g.update(50);
    CHECK(g.waitingForClick() && audio.playing(6) && audio.playing(8) && audio.playing(14));
    g.click();
    CHECK(g.text.en == "Narration" && audio.playing(6) && audio.playing(8) && audio.playing(14));
    CHECK(g.text.history.size() == 2 && g.text.history[1].voices.empty());
    g.click();
    CHECK(g.waitingForClick() && g.text.en.find("New line") != std::string::npos);
    CHECK((audio.stops == std::vector<int>{6, 8, 14, 9, 10}));
    CHECK(audio.playing(0) && audio.playing(11) && audio.slots[14].path == "fixture:SE/effect.ogg");
    audio.prepared(6, old, .99f);
    CHECK(!audio.playing(6) && audio.slots[6].pcm == 0);
    CHECK(g.text.history[2].voices.size() == 2 && g.text.history[2].voices[0].size() == 2 &&
          g.text.history[2].voices[1].size() == 1);
    CHECK(g.startHistoricalReplay(0));
    CHECK(audio.playing(22) && audio.playing(23) && audio.playing(11));
    g.stopHistoricalReplay();
}

void testExplicitBoundaries() {
    const auto root = scratch("p24-boundaries");
    source(root, "init", R"(void main() {
        PlayVoice(8,"prior-alias",128);
        WaitForInput();
        PlayVoice(1,"prior-channel",128);
        Wait(50);
        ClearMessage();
        PlaySE(0,"effect-owner",128,0);
        PlayVoice(2,"first",128);
        PlayVoice(3,"partner",128);
        OutputLineAll(NULL,"Parallel",Line_Normal);
    })");
    Fixture fx(root);
    auto& g = *fx.game;
    auto& audio = *fx.audio;
    g.update(0);
    CHECK(g.waitingForClick() && audio.playing(14));
    g.click();
    CHECK(g.waitState() == Wait::Time && audio.playing(7) && !audio.playing(14));
    g.update(50);
    CHECK(g.waitingForClick() && audio.playing(8) && audio.playing(9));
    CHECK((audio.stops == std::vector<int>{14, 7}));
    CHECK(audio.slots[14].path == "fixture:SE/effect-owner.ogg");
    CHECK(g.setReaderOption(32, 60) && std::abs(audio.slots[8].volume - .6f) < .001f);
    CHECK(std::abs(audio.slots[14].volume - .5f) < .001f);
    g.playVoice(8, "alias-owner", 64);
    CHECK(g.setReaderOption(32, 70) && std::abs(audio.slots[14].volume - .35f) < .001f);
    CHECK(g.setReaderOption(34, 99) && std::abs(audio.slots[14].volume - .35f) < .001f);
}

void testCut() {
    const auto root = scratch("p24-click-cut");
    source(root, "init", R"(void main() {
        PlayBGM(0,"bgm",128,0);
        PlayVoice(1,"normal",128);
        PlayVoice(8,"alias",128);
        OutputLineAll(NULL,"Typing",Line_Normal);
        PlayVoice(2,"explicit",128);
        WaitToFinishVoicePlaying(2);
        OutputLineAll(NULL,"After",Line_Normal);
    })");
    Fixture fx(root);
    auto& g = *fx.game;
    auto& audio = *fx.audio;
    g.flags.setGlobal("GCutVoiceOnClick", 1);
    g.speedOverride = 0;
    g.update(0);
    CHECK(g.text.typing(g.now()) && audio.playing(7) && audio.playing(14));
    const auto aliasGeneration = audio.slots[14].generation;
    g.setAuto(true);
    g.click();
    CHECK(!g.autoMode() && g.text.typing(g.now()) && audio.playing(7));
    g.click();
    CHECK(!g.text.typing(g.now()) && audio.playing(7) && audio.playing(14));
    g.click();
    CHECK(g.waitState() == Wait::Slot && !audio.playing(7) && audio.playing(8) && !audio.playing(14));
    audio.prepared(14, aliasGeneration, .99f);
    CHECK(audio.slots[14].pcm == 0);
    g.click();
    CHECK(g.waitingForClick() && !audio.playing(8) && !audio.playing(14) && audio.playing(0));
}

void testVoiceCutWaitBoundaries() {
    const auto root = scratch("p24-cut-boundaries");
    source(root, "init", R"(void main() {
        PlayVoice(1,"voice",128);
        OutputLineAll(NULL,"Start",Line_Continue);
        Wait(50);
        Wait(50);
        OutputLineAll(NULL,"of the same sentence",Line_Normal);
        PlayVoice(0,"old",128);
        PlayVoice(1,"other-old",128);
        PlaySE(0,"effect",128,0);
        WaitToFinishVoicePlaying(0);
        PlayVoice(0,"replacement",128);
        Wait(50);
        PlayVoice(3,"partner",128);
        OutputLineAll(NULL,"New page",Line_Normal);
    })");
    Fixture fx(root);
    auto& g = *fx.game;
    auto& audio = *fx.audio;
    CHECK(g.setReaderOption(27, 1));
    g.update(0);
    CHECK(g.waitState() == Wait::Time && audio.playing(7));
    const auto before = g.text.en;
    g.click();
    CHECK(g.waitState() == Wait::Time && g.text.en == before && audio.playing(7) && audio.stops.empty());
    g.click();
    CHECK(g.waitingForClick() && g.text.en.size() > before.size() && audio.playing(7) && audio.stops.empty());
    g.click();
    CHECK(g.waitState() == Wait::Slot && audio.playing(6) && audio.playing(7) && audio.playing(14));
    audio.stops.clear();
    g.click();
    CHECK(g.waitState() == Wait::Time && audio.playing(7) && audio.stops.empty());
    g.update(50);
    CHECK(g.waitingForClick() && g.text.en == "New page" && !audio.playing(7));
    CHECK(audio.slots[6].path == "fixture:voice/replacement.ogg" && audio.playing(6));
    CHECK(audio.slots[9].path == "fixture:voice/partner.ogg" && audio.playing(9));
    CHECK(audio.slots[14].path == "fixture:SE/effect.ogg" && audio.playing(14));
    CHECK((audio.stops == std::vector<int>{7}));
}

void testReaderOptions() {
    const auto root = scratch("p24-options");
    source(root, "init", R"(void main() {
        PlayBGM(0,"bgm",128,0);
        PlaySE(0,"effect",128,0);
        PlayVoice(3,"spoken",64);
        OutputLineAll(NULL,"ABCDEFGHIJ",Line_Normal);
        OutputLineAll(NULL,"Auto page",Line_Normal);
        TitleScreen();
    })");
    Fixture fx(root);
    auto& g = *fx.game;
    auto& audio = *fx.audio;
    const std::array<const char*, 11> names = {"GCutVoiceOnClick", "GMessageSpeed", "GAutoSpeed",
        "GAutoAdvSpeed", "GWindowOpacity", "GVoiceVolume", "GBGMVolume", "GSEVolume",
        "GSkipUnread", "GHideButtons", "GSlowSkip"};
    const std::array<int, 11> settings = {1, 80, 40, 100, 45, 22, 31, 42, 1, 1, 1};
    CHECK(g.flags.getGlobal("GSkipUnread") == 0 && g.flags.getGlobal("GCutVoiceOnClick") == 0);
    g.speedOverride = -1;
    g.update(0);
    g.update(80);
    const auto pc = g.current().pc;
    const auto instructions = g.instructionsRun;
    const auto glyphs = g.text.visibleChars(true, g.now());
    CHECK(glyphs == 4 && g.text.typing(g.now()));
    for (size_t i = 0; i < settings.size(); ++i) {
        CHECK(g.setReaderOption(27 + static_cast<int>(i), settings[i]));
        CHECK(g.flags.getGlobal(names[i]) == settings[i]);
    }
    CHECK(g.text.visibleChars(true, g.now()) == glyphs && g.current().pc == pc && g.instructionsRun == instructions);
    CHECK(!g.setReaderOption(26, 1) && !g.setReaderOption(38, 1) && !g.setReaderOption(27, 2));
    CHECK(!g.setReaderOption(35, -1) && !g.setReaderOption(32, 101) && !g.setReaderOption(37, 99));
    CHECK(std::abs(audio.slots[0].volume - .31f) < .001f &&
          std::abs(audio.slots[9].volume - .11f) < .001f &&
          std::abs(audio.slots[14].volume - .42f) < .001f);
    CHECK(g.startHistoricalReplay(0));
    CHECK(g.setReaderOption(32, 40) && std::abs(audio.slots[22].volume - .2f) < .001f);
    CHECK(g.setReaderOption(32, 22) && std::abs(audio.slots[22].volume - .11f) < .001f);
    g.stopHistoricalReplay();
    fs::create_directory(fs::u8path(g.saveDir + "/global.json.tmp"));
    CHECK(!g.setReaderOption(32, 90) && g.flags.getGlobal("GVoiceVolume") == 22 &&
          std::abs(audio.slots[9].volume - .11f) < .001f);
    g.update(59);
    CHECK(g.text.typing(g.now()));
    g.update(1);
    CHECK(!g.text.typing(g.now()) && g.current().pc == pc);
    CHECK(g.startHistoricalReplay(0));
    CHECK(!g.setReaderOption(32, 0) && std::abs(audio.slots[22].volume - .11f) < .001f);
    g.stopHistoricalReplay();

    Fixture reload(root);
    auto& next = *reload.game;
    for (size_t i = 0; i < settings.size(); ++i) CHECK(next.flags.getGlobal(names[i]) == settings[i]);
    next.setAuto(true);
    next.speedOverride = -1;
    next.update(0);
    next.update(100);
    CHECK(next.text.typing(next.now()) && next.text.visibleChars(true, next.now()) == 3);
    next.update(10000);
    CHECK(next.text.en == "ABCDEFGHIJ" && reload.audio->playing(9));
    reload.audio->stop(9, 0);
    next.update(0);
    CHECK(next.text.en == "Auto page");
}

void testSkipAndLipOnly() {
    const auto root = scratch("p24-motion");
    source(root, "init", R"(void main() {
        ModDrawCharacter(1,4,"sprite/a_","2",0,0,0,FALSE,0,0,0,0,0,0,0,1,0,FALSE);
        ModPlayVoiceLS(3,4,"lip",128,TRUE);
        OutputLineAll(NULL,"Typing",Line_Normal);
        OutputLineAll(NULL,"Second",Line_Normal);
        OutputLineAll(NULL,"Third",Line_Normal);
    })");
    Fixture fx(root);
    auto& g = *fx.game;
    auto& audio = *fx.audio;
    g.flags.setGlobal("GArtStyle", 0);
    g.speedOverride = 0;
    g.update(0);
    audio.prepared(9, audio.slots[9].generation, .9f);
    CHECK(g.refreshLipSync() && g.needsTick() && !g.lipOnlyTick());
    CHECK(g.layerImage(1, true) == "sprite/a_2");
    g.click();
    CHECK(g.refreshLipSync() && g.lipOnlyTick());
    g.scene.windowAlpha.animate(.5f, g.now(), 100);
    CHECK(g.needsTick() && !g.lipOnlyTick());
    g.update(100);
    CHECK(g.lipOnlyTick());
    g.scene.startShake(0, 1, 50, 0, 0, g.now());
    CHECK(g.needsTick() && !g.lipOnlyTick());
    g.scene.stopShake();
    g.setAuto(true);
    CHECK(g.needsTick() && !g.lipOnlyTick());
    g.setAuto(false);
    audio.stop(9, 0);
    CHECK(!g.refreshLipSync() && !g.needsTick() && !g.lipOnlyTick());
    CHECK(g.layerImage(1, true) == "sprite/a_0");

    // All-pages skip must use real elapsed time for each page. Force skip bypasses the delay.
    CHECK(g.setReaderOption(35, 1) && g.setReaderOption(37, 1));
    g.setSkipping(true);
    g.update(19);
    CHECK(g.text.en == "Typing" && g.normalSkipping());
    g.update(1);
    CHECK(g.text.en == "Second" && g.normalSkipping());
    g.update(119);
    CHECK(g.text.en == "Second");
    g.setForceSkipping(true);
    g.update(0);
    CHECK(g.text.en == "Third" && g.forceSkipping());
}

void testTips() {
    const auto root = scratch("p24-tips");
    source(root, "init", R"(void main() {
        ShowTips(2);
        ShowTips(0);
        ShowTips(1);
        TitleScreen();
    })");
    source(root, "tip", R"(void main() { OutputLineAll(NULL,"Tip",Line_Normal); })");
    Fixture fx(root);
    auto& g = *fx.game;
    g.tips = {{6, "tip", "Name", "Name", 4}, {0, "tip", "Class", "Class", 1},
              {19, "tip", "Store", "Store", 13}};
    g.flags.setGlobal("GOnikakushiDay", 4);
    g.flags.setLocal("LOnikakushiDay", 1);
    g.update(0);
    const Json global = g.visibleTips();
    CHECK(global.size() == 3 && global[0]["id"].integer(-1) == 6 &&
          global[0]["index"].integer(-1) == 0 && global[0]["title"].str() == "蕾娜这个名字是怎么回事？");
    CHECK(global[2]["id"].integer(-1) == 19 && global[2]["index"].integer(-1) == 2 &&
          global[2]["locked"].type() == Json::Bool && global[2]["locked"].boolean() &&
          global[2]["title"].type() == Json::String && global[2]["title"].str().empty());
    g.uiDone(2);
    CHECK(g.ui().kind == UiRequest::Tips && g.ui().arg == 2);
    g.flags.setGlobal("GOnikakushiDay", 13);
    const Json unlocked = g.visibleTips();
    CHECK(unlocked[2]["id"].integer(-1) == 19 && unlocked[2]["index"].integer(-1) == 2 &&
          !unlocked[2]["locked"].boolean() && unlocked[2]["title"].str() == "在七号超市");
    g.uiDone(-1);
    CHECK(g.ui().arg == 0 && g.visibleTips().size() == 1 && g.visibleTips()[0]["index"].integer(-1) == 1);
    g.uiDone(-1);
    CHECK(g.ui().arg == 1 && g.visibleTips().size() == 1 && !g.visibleTips()[0]["locked"].boolean());
    g.uiDone(-1);
    CHECK(g.ui().kind == UiRequest::Title && g.flags.getLocal("TipsMode") == 2);

    Fixture other(root, "other-profile");
    auto& otherGame = *other.game;
    otherGame.tips = g.tips;
    otherGame.flags.setGlobal("GOnikakushiDay", 1);
    otherGame.update(0);
    const auto legacy = otherGame.visibleTips();
    CHECK(legacy.size() == 1 && legacy[0]["index"].integer(-1) == 1 && legacy[0]["title"].str() == "Class");
}
} // namespace

TEST_MAIN
    testVoiceBatches();
    testExplicitBoundaries();
    testCut();
    testVoiceCutWaitBoundaries();
    testReaderOptions();
    testSkipAndLipOnly();
    testTips();
    std::printf("%d P2.4 native checks, %d failures\n", checks, failures);
    return failures != 0;
}
