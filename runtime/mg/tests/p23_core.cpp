#include <array>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <set>
#include <sstream>
#include <string>
#include <vector>

#include "fixture.h"
#include "game.h"
#include "mgwrite.h"

using namespace mg;

static int checks, failures;
#define CHECK(test) do { ++checks; if (!(test)) { ++failures; std::printf("FAIL %d: %s\n", __LINE__, #test); } } while (0)

namespace {

struct Audio final : AudioBackend {
    enum State { Idle, Preparing, Playing, Paused };
    struct Request {
        State state = Idle;
        std::string path;
        float volume = 0, peak = 0;
        bool voice = false, lips = false, loop = false;
    };
    std::array<Request, kSlotCount> requests;
    std::vector<int> starts, stops;
    int reads = 0;

    void play(int slot, const std::string& path, float volume, bool loop, double) override {
        starts.push_back(slot);
        requests.at(slot) = {path.empty() ? Idle : Preparing, path, volume, 0, false, false, loop};
    }
    void playVoice(int slot, const std::string& path, float volume, bool lips) override {
        play(slot, path, volume, false, 0);
        requests.at(slot).voice = true;
        requests.at(slot).lips = lips;
    }
    void stop(int slot, double) override {
        stops.push_back(slot);
        requests.at(slot) = {};
    }
    void setVolume(int, float, double) override {}
    bool playing(int slot) override {
        const auto state = requests.at(slot).state;
        return state == Preparing || state == Playing || (slot >= kSystemBase && state == Paused);
    }
    bool pending(int slot) override { return requests.at(slot).state != Idle; }
    float level(int slot) override {
        ++reads;
        const auto& request = requests.at(slot);
        return request.state == Playing ? request.peak : 0;
    }
    void sample(int slot, float peak) {
        auto& request = requests.at(slot);
        request.state = Playing;
        request.peak = peak;
    }
};

void source(const std::string& root, const std::string& name, const std::string& code) {
    fs::create_directories(fs::u8path(root + "/Update"));
    std::ofstream out(fs::u8path(root + "/Update/" + name + ".txt"));
    out << code;
    if (!out) throw std::runtime_error("fixture source failed");
}

void compiledSource(const std::string& root, const std::string& name, const std::string& code) {
    fs::create_directories(fs::u8path(root + "/CompiledScripts"));
    std::ofstream out(fs::u8path(root + "/CompiledScripts/" + name + ".mg"), std::ios::binary);
    out << mgtest::encode(compileScript(name, code));
    if (!out) throw std::runtime_error("compiled fixture source failed");
}

constexpr char ep01Id[] = "334a56418617e4da9ebbe2306c8d6ef4df784a737e8ff79c747be4b36a91d188";

struct Fixture {
    const std::string root;
    Audio* audio = nullptr;
    std::unique_ptr<Game> g;
    std::set<std::string> images;
    int imageQueries = 0;

    explicit Fixture(std::string dir, const char* profile = nullptr) : root(std::move(dir)) {
        auto backend = std::make_unique<Audio>();
        audio = backend.get();
        g = std::make_unique<Game>(root, root + "/save", std::move(backend));
        g->assets.media = [this](const std::string& path) -> std::string {
            if (path.rfind("voice/", 0) == 0 || path.rfind("BGM/", 0) == 0 || path.rfind("SE/", 0) == 0)
                return "fixture:" + path;
            ++imageQueries;
            return images.count(path) ? "fixture:" + path : "";
        };
        std::string err;
        const bool started = profile ? g->startCompiled(mgOpcodes(), false, profile, err) : g->start(err);
        if (!started) throw std::runtime_error(err);
        g->speedOverride = 100;
    }

    void full(const std::string& prefix) {
        for (int frame = 0; frame < 3; ++frame)
            images.insert("cg/sprite/" + prefix + std::to_string(frame) + ".png");
    }
};

void invoke(Game& g, const std::string& call) {
    const auto script = compileScript("command", "void main() { " + call + "; }");
    g.eval(script.code.at(0).expr);
}

const char* drawA = R"(ModDrawCharacter(1,4,"sprite/a_","2",0,0,0,FALSE,0,0,0,0,0,0,0,1,0,FALSE))";
const char* drawB = R"(ModDrawCharacterWithFiltering(4,1,"sprite/b_","2","mask",0,0,0,FALSE,0,0,0,0,0,4,0,FALSE))";

void testLive() {
    const auto root = scratch("p23-live");
    source(root, "init", "void main() { " + std::string(drawA) + ";" + drawB + R"(;
        ModPlayVoiceLS(3,4,"a",128,TRUE); ModPlayVoiceLS(2,1,"b",128,TRUE);
        OutputLineAll(NULL,"First",Line_Normal);
        OutputLineAll(NULL,"Second",Line_Normal);
    })");
    Fixture fx(root);
    auto& g = *fx.g;
    auto& audio = *fx.audio;
    g.flags.setGlobal("GArtStyle", 0);
    CHECK(g.lipSyncEnabled());
    fx.full("a_"); fx.full("b_");
    g.update(0);
    CHECK(g.waitingForClick() && g.text.en == "First");
    CHECK(audio.starts == std::vector<int>({9,8}));
    CHECK(g.refreshLipSync() && g.needsTick());
    CHECK(g.layerImage(1, true) == "sprite/a_0" && g.layerImage(4, true) == "sprite/b_0");
    const int queries = fx.imageQueries;
    audio.sample(9, 0.7f); audio.sample(8, 0.3f);
    CHECK(g.refreshLipSync());
    CHECK(g.layerImage(1, true) == "sprite/a_1" && g.layerImage(4, true) == "sprite/b_0");
    audio.sample(9, 0.701f); audio.sample(8, 0.301f);
    g.refreshLipSync();
    CHECK(g.layerImage(1, true) == "sprite/a_2" && g.layerImage(4, true) == "sprite/b_1");
    CHECK(fx.imageQueries == queries && g.scene.layers[1].tex == "sprite/a_2");
    CHECK(g.resolveLayerImage(1).fallbackPath == "fixture:cg/sprite/a_0.png");

    invoke(g, R"(MoveBustshot(1,NULL,40,0,0,0,0,FALSE))");
    g.refreshLipSync();
    CHECK(g.layerImage(1, true) == "sprite/a_2");
    audio.requests[9].state = Audio::Paused;
    audio.requests[8].state = Audio::Paused;
    CHECK(!g.refreshLipSync() && !g.needsTick() && g.layerImage(1, true) == "sprite/a_0");
    audio.sample(9, .71f);
    CHECK(g.refreshLipSync() && g.layerImage(1, true) == "sprite/a_2");
    audio.sample(8, .31f);
    audio.sample(9, -0.95f);
    g.refreshLipSync();
    CHECK(g.layerImage(1, true) == "sprite/a_0");

    invoke(g, R"(ModPlayVoiceLS(3,1,"new",128,TRUE))");
    g.refreshLipSync();
    CHECK(g.layerImage(1, true) == "sprite/a_0" && g.layerImage(4, true) == "sprite/b_0");
    audio.sample(9, .9f);
    CHECK(g.refreshLipSync() && g.layerImage(4, true) == "sprite/b_2");
    audio.requests[9].state = Audio::Idle;
    CHECK(!g.refreshLipSync() && !g.needsTick());
    CHECK(audio.playing(8) && g.layerImage(4, true) == "sprite/b_0");

    invoke(g, R"(ModPlayVoiceLS(3,4,"a",128,TRUE))");
    audio.sample(9,.9f);
    g.refreshLipSync();
    const auto layerGeneration = g.scene.layers[1].lipLayerGeneration;
    invoke(g, drawA);
    CHECK(g.scene.layers[1].lipLayerGeneration != layerGeneration);
    CHECK(!g.refreshLipSync() && g.layerImage(1, true) == "sprite/a_0");
    invoke(g, R"(ModPlayVoiceLS(3,4,"a",128,TRUE))");
    audio.sample(9,.9f);
    g.refreshLipSync();
    invoke(g, R"(PlayVoice(3,"plain",128))");
    audio.sample(9,.9f);
    CHECK(!g.refreshLipSync() && g.layerImage(1, true) == "sprite/a_0");
    invoke(g, R"(ModPlayVoiceLS(3,4,"plain",128,FALSE))");
    audio.sample(9,.9f);
    CHECK(!g.refreshLipSync() && g.layerImage(1, true) == "sprite/a_0");

    invoke(g, R"(ModPlayVoiceLS(3,4,"a",128,TRUE))");
    audio.sample(9,.9f);
    g.refreshLipSync();
    invoke(g, R"(FadeBustshot(1,FALSE,0,0,0,0,100,FALSE))");
    CHECK(g.scene.layers[1].active && g.scene.layers[1].removeWhenDone);
    CHECK(!g.refreshLipSync() && g.layerImage(1, true) == "sprite/a_0");
    invoke(g, drawA);
    invoke(g, R"(ModPlayVoiceLS(3,4,"a",128,TRUE))");
    audio.sample(9,.9f);
    g.refreshLipSync();
    g.scene.layers[1].priority = 32;
    g.scene.drawScene("new-scene","",.45f,g.now(),0);
    CHECK(g.scene.layers[1].active && !g.refreshLipSync());
    invoke(g, drawA);
    invoke(g, R"(ModPlayVoiceLS(3,4,"a",128,TRUE))");
    g.flags.setGlobal("GCutVoiceOnClick", 1);
    g.click();
    CHECK(g.text.en == "Second" && !audio.playing(9) && !g.refreshLipSync());
}

void testArtAndSkip() {
    const auto root = scratch("p23-art");
    source(root, "init", "void main() { OutputLineAll(NULL,\"Page\",Line_Normal); }");
    Fixture fx(root);
    auto& g = *fx.g;
    auto& audio = *fx.audio;
    g.assets.artsets = {{"", "", "CG"}, {"", "", "CGAlt:CG"}, {"", "", "OGSprites:CG"}};
    g.flags.setGlobal("GArtStyle",0);
    fx.full("a_");
    fx.images.insert("cgalt/sprite/a_2.png");
    fx.images.insert("ogsprites/sprite/a_2.png");
    fx.images.insert("cg/sprite/partial_0.png");
    fx.images.insert("cg/sprite/partial_2.png");
    fx.images.insert("cg/sprite/a_0_j.png");
    g.update(0);
    invoke(g, drawA);
    invoke(g, R"(ModPlayVoiceLS(0,4,"a",128,TRUE))");
    audio.sample(6,.5f);
    g.refreshLipSync();
    CHECK(g.resolveLayerImage(1).path == "fixture:cg/sprite/a_1.png");
    const int reads = audio.reads;
    g.flags.setGlobal("GArtStyle",1);
    CHECK(!g.refreshLipSync() && g.resolveLayerImage(1).path == "fixture:cgalt/sprite/a_2.png");
    g.flags.setGlobal("GArtStyle",2);
    CHECK(!g.refreshLipSync() && g.resolveLayerImage(1).path == "fixture:ogsprites/sprite/a_2.png");
    CHECK(reads == audio.reads && audio.playing(6));
    g.flags.setGlobal("GArtStyle",0);
    CHECK(g.refreshLipSync() && g.layerImage(1,true) == "sprite/a_1");
    g.setLipSync(false);
    CHECK(!g.refreshLipSync() && g.layerImage(1,true) == "sprite/a_2" && audio.playing(6));
    g.setLipSync(true);
    g.flags.setGlobal("GLanguage",0);
    audio.sample(6,.3f);
    CHECK(g.refreshLipSync() && g.resolveLayerImage(1).path == "fixture:cg/sprite/a_0_j.png");

    invoke(g, R"(ModDrawCharacter(3,9,"sprite/partial_","2",0,0,0,FALSE,0,0,0,0,0,0,0,3,0,FALSE))");
    invoke(g, R"(ModPlayVoiceLS(1,9,"partial",128,TRUE))");
    audio.sample(7,.5f);
    g.refreshLipSync();
    const auto safe = g.resolveLayerImage(3);
    CHECK(safe.path == "fixture:cg/sprite/partial_2.png");
    CHECK(safe.fallbackPath == "fixture:cg/sprite/partial_0.png");
    CHECK(!g.assets.missing.count("image:sprite/partial_1"));
    fx.images.insert("cg/sprite/nozero_1.png");
    invoke(g, R"(ModDrawCharacter(5,55,"sprite/nozero_","1",0,0,0,FALSE,0,0,0,0,0,0,0,5,0,FALSE))");
    invoke(g, R"(ModPlayVoiceLS(2,55,"nozero",128,TRUE))");
    audio.sample(8,.9f);
    g.refreshLipSync();
    CHECK(g.resolveLayerImage(5).path == "fixture:cg/sprite/nozero_1.png");
    CHECK(!g.assets.missing.count("image:sprite/nozero_0"));

    g.setSkipping(true);
    CHECK(g.normalSkipping() && !g.forceSkipping() && !audio.playing(6) && !audio.playing(7));
    g.setForceSkipping(true); g.setForceSkipping(false);
    CHECK(g.normalSkipping() && g.skipping() && !g.forceSkipping());
    g.setForceSkipping(true); g.setSkipping(false);
    CHECK(!g.normalSkipping() && g.skipping() && g.forceSkipping());
    const auto starts = audio.starts.size();
    invoke(g, R"(ModPlayVoiceLS(1,9,"skipped",128,TRUE))");
    CHECK(audio.starts.size() == starts && !g.refreshLipSync());
    g.waitUi({UiRequest::Select, 0, {"ok"}});
    CHECK(!g.skipping() && !g.forceSkipping());
    g.uiDone(-1);
    CHECK(g.ui().kind == UiRequest::Select);
}

void testHistory() {
    const auto root = scratch("p23-history");
    source(root,"init",R"(void main() {
        PlayBGM(2,"music",128,0); PlaySE(0,"effect",128,0);
        PlayVoice(0,"a",64); ModPlayVoiceLS(2,4,"b",128,TRUE);
        OutputLineAll(NULL,"Part one ",Line_Continue);
        PlayVoice(1,"c",128); OutputLineAll(NULL,"part two",Line_Normal);
        PlayVoice(3,"d",128); ClearMessage();
        OutputLineAll(NULL,"\nNext",Line_Normal);
    })");
    Fixture fx(root);
    auto& g = *fx.g;
    auto& audio = *fx.audio;
    g.flags.setGlobal("GVoiceVolume",80);
    g.update(0);
    CHECK(g.text.history.size() == 1);
    const auto& batches = g.text.history.at(0).voices;
    CHECK(batches.size() == 2 && batches.at(0).size() == 2 && batches.at(1).at(0).name == "c");
    const auto pc = g.current().pc;
    const double now = g.now();
    CHECK(!g.startHistoricalReplay((size_t)-1));
    CHECK(g.startHistoricalReplay(0) && g.needsTick());
    CHECK(audio.requests[22].path == "fixture:voice/a.ogg" && audio.requests[23].path == "fixture:voice/b.ogg");
    CHECK(std::abs(audio.requests[22].volume - .4f) < .0001);
    CHECK(audio.playing(2) && audio.playing(6) && audio.playing(7) && audio.playing(8) && audio.playing(14));
    CHECK(!g.refreshLipSync());
    audio.requests[22].state = Audio::Idle;
    g.update(500);
    CHECK(!audio.playing(22) && audio.playing(23));
    audio.requests[23].state = Audio::Idle;
    g.update(500);
    CHECK(audio.requests[22].path == "fixture:voice/c.ogg");
    CHECK(g.current().pc == pc && g.now() == now && g.waitingForClick());
    CHECK(g.startHistoricalReplay(0));
    g.stopHistoricalReplay();
    CHECK(!audio.playing(22) && !audio.playing(23));
    CHECK(audio.playing(2) && audio.playing(6) && audio.playing(8) && audio.playing(14));
    g.click();
    CHECK(g.text.history.size() == 2 && g.text.history.at(1).voices.at(0).at(0).name == "d");
}

void testChannelBoundary() {
    const auto root = scratch("p23-channel");
    source(root, "init", "void main() { " + std::string(drawA) + R"(;
        PlaySE(0,"first-effect",128,0);
        ModPlayVoiceLS(8,4,"first-voice",128,TRUE);
        WaitToFinishSEPlaying(0);
        OutputLineAll(NULL,"First page",Line_Normal);
        WaitToFinishVoicePlaying(8);
        OutputLineAll(NULL,"Second page",Line_Normal);
    })");
    Fixture fx(root);
    auto& g = *fx.g;
    auto& audio = *fx.audio;
    const int slot = kVoiceAliasSlot;
    auto& request = audio.requests[slot];
    g.flags.setGlobal("GArtStyle", 0);
    g.flags.setGlobal("GVoiceVolume", 80);
    g.flags.setGlobal("GSEVolume", 25);
    fx.full("a_");

    g.update(0);
    CHECK(kSlotCount == 24 && slot == 14 && g.waitState() == Wait::Slot);
    CHECK(audio.starts == std::vector<int>({slot, slot}));
    CHECK(request.state == Audio::Preparing && request.path == "fixture:voice/first-voice.ogg");
    CHECK(request.voice && request.lips && std::abs(request.volume - .80f) < .001f);
    audio.sample(slot, .95f);
    CHECK(g.refreshLipSync() && g.layerImage(1, true) == "sprite/a_2");
    request.state = Audio::Paused;
    g.update(200);
    CHECK(g.waitState() == Wait::Slot && audio.pending(slot) && !audio.playing(slot));
    CHECK(!g.refreshLipSync() && g.layerImage(1, true) == "sprite/a_0");

    invoke(g, R"(PlaySE(0,"last-effect",128,0))");
    CHECK(request.state == Audio::Preparing && request.path == "fixture:SE/last-effect.ogg");
    CHECK(!request.voice && !request.lips && std::abs(request.volume - .25f) < .001f);
    const auto reads = audio.reads;
    audio.sample(slot, .99f);
    CHECK(!g.refreshLipSync() && audio.reads == reads);
    g.update(0);
    CHECK(g.waitState() == Wait::Slot);
    invoke(g, "StopSE(0)");
    g.update(0);
    CHECK(g.waitingForClick() && g.text.history.size() == 1);
    const auto& first = g.text.history.at(0);
    CHECK(first.voices.size() == 1 && first.voices.at(0).at(0).channel == kVoiceAliasChannel);

    invoke(g, R"(PlayVoice(8,"ordinary",128))");
    CHECK(request.state == Audio::Preparing && request.voice && !request.lips &&
          request.path == "fixture:voice/ordinary.ogg" && std::abs(request.volume - .80f) < .001f);
    const auto starts = audio.starts.size();
    invoke(g, R"(PlayVoice(9,"invalid",128))");
    invoke(g, R"(ModPlayVoiceLS(-1,4,"invalid",128,TRUE))");
    invoke(g, R"(PlaySE(8,"invalid",128,0))");
    invoke(g, "WaitToFinishVoicePlaying(9)");
    invoke(g, "WaitToFinishVoicePlaying(-1)");
    CHECK(audio.starts.size() == starts && request.voice && g.waitingForClick());

    invoke(g, "StopSE(0)");
    CHECK(!audio.pending(slot) && audio.stops.back() == slot && g.slots[slot].name.empty());
    invoke(g, R"(PlaySE(0,"wait-for-effect",128,0))");
    g.click();
    CHECK(g.waitState() == Wait::Slot);
    request.state = Audio::Paused;
    g.update(200);
    CHECK(g.waitState() == Wait::Slot);
    invoke(g, "StopSE(0)");
    g.update(0);
    CHECK(g.waitingForClick() && !audio.pending(slot));

    invoke(g, R"(PlaySE(0,"still-effect",128,0))");
    CHECK(g.startHistoricalReplay(0));
    CHECK(audio.requests[kSystemBase].path == "fixture:voice/first-voice.ogg");
    CHECK(!audio.requests[kSystemBase].lips && std::abs(audio.requests[kSystemBase].volume - .80f) < .001f);
    CHECK(audio.pending(slot) && !request.voice);
    g.stopHistoricalReplay();
    invoke(g, R"(PlayVoice(8,"last-voice",128))");
    g.setForceSkipping(true);
    CHECK(audio.pending(slot) && request.voice);
}

void testAutoPreparation() {
    const auto root = scratch("p23-auto");
    source(root, "init", R"(void main() {
        PlayVoice(0,"pending",128); OutputLineAll(NULL,"Ready",Line_Normal);
        OutputLineAll(NULL,"After",Line_Normal);
    })");
    Fixture fx(root);
    auto& g = *fx.g;
    g.flags.setGlobal("GAutoAdvSpeed", 100);
    g.setAuto(true);
    g.update(0); g.update(500);
    CHECK(g.text.en == "Ready" && fx.audio->requests[6].state == Audio::Preparing);
    fx.audio->sample(6, .6f);
    g.update(0);
    CHECK(g.text.en == "Ready");
    fx.audio->requests[6].state = Audio::Paused;
    CHECK(!fx.audio->playing(6) && fx.audio->pending(6));
    g.update(500);
    CHECK(g.text.en == "Ready");
    const int shared = kVoiceAliasSlot;
    invoke(g, R"(PlayVoice(8,"alias-pending",128))");
    fx.audio->requests[6].state = Audio::Idle;
    auto& alias = fx.audio->requests[shared];
    CHECK(alias.voice && alias.state == Audio::Preparing);
    g.update(0);
    CHECK(g.text.en == "Ready");
    fx.audio->sample(shared, .6f);
    g.update(100);
    CHECK(g.text.en == "Ready");
    alias.state = Audio::Paused;
    CHECK(!fx.audio->playing(shared) && fx.audio->pending(shared));
    g.update(100);
    CHECK(g.text.en == "Ready");
    alias.state = Audio::Idle;
    g.update(0);
    CHECK(g.text.en == "After" && !fx.audio->pending(shared));

    for (bool replacesVoice : {false, true}) {
        Fixture effectFx(root);
        auto& effectGame = *effectFx.g;
        auto& audio = *effectFx.audio;
        effectGame.flags.setGlobal("GAutoAdvSpeed", 100);
        effectGame.setAuto(true);
        effectGame.update(0);
        CHECK(effectGame.text.en == "Ready");
        audio.requests[6].state = Audio::Idle;
        if (replacesVoice) {
            invoke(effectGame, R"(PlayVoice(8,"displaced-voice",128))");
            effectGame.update(0);
            CHECK(effectGame.text.en == "Ready" && audio.pending(shared));
        }
        invoke(effectGame, R"(PlaySE(0,"replacement-effect",128,0))");
        auto& effect = audio.requests[shared];
        CHECK(!effect.voice && audio.pending(shared));
        // Even a pending report in the displaced voice's last state cannot make SE0 a voice.
        effect.state = replacesVoice ? Audio::Paused : Audio::Playing;
        effectGame.update(0);
        CHECK(effectGame.text.en == "After" && !effect.voice && audio.pending(shared));
    }
}

void testPan() {
    for (int mode : {0, 1, 2, 3}) {
        const auto root = scratch("p23-pan");
        std::string script = "void main() {";
        for (int layer = 1; layer <= 4; ++layer)
            script += fmt("DrawBustshot(%d,\"layer\",0,0,0,FALSE,0,0,0,0,0,0,0,0,0,FALSE);", layer);
        for (int layer = 1; layer <= 4; ++layer)
            script += fmt("MoveBustshot(%d,NULL,0,%d,-480,0,10000,%s);",
                          layer, layer * 50, layer == 4 ? "TRUE" : "FALSE");
        script += R"(OutputLineAll(NULL,"Finished",Line_Normal); })";
        compiledSource(root, "init", script);
        Fixture fx(root, "pan-fixture");
        auto& g = *fx.g;
        if (mode == 3) g.setForceSkipping(true);
        g.update(0);
        const auto pc = g.current().pc;
        CHECK(g.waitState() == Wait::Actions && g.needsTick());
        CHECK(g.scene.layers[4].y.at(g.now()) == 0);
        g.update(5000);
        if (mode == 1) {
            g.click();
            g.click();
            CHECK(g.scene.layers[4].y.at(g.now()) == 100);
        }
        if (mode == 2) {
            g.setForceSkipping(true);
            g.update(100);
            g.setForceSkipping(false);
            CHECK(g.scene.layers[4].y.at(g.now()) > 100 && g.scene.layers[4].y.at(g.now()) < 103);
        }
        CHECK(g.current().pc == pc && g.waitState() == Wait::Actions && g.needsTick());
        for (int layer = 1; layer <= 4; ++layer) {
            const auto& y = g.scene.layers[layer].y;
            CHECK(y.running(g.now()) && y.at(g.now()) > 0 && y.at(g.now()) < layer * 50);
        }
        g.update(10000 - g.now() - 1);
        CHECK(g.current().pc == pc && g.waitState() == Wait::Actions);
        g.update(1);
        g.setForceSkipping(false);
        CHECK(g.scene.layers[4].y.at(g.now()) == 200);
        CHECK(!g.needsTick() && g.waitingForClick() && g.text.en == "Finished");
    }
}

void testChapterAudio() {
    const auto root = scratch("p23-chapter");
    source(root,"init","void main() { " + std::string(drawA) + R"(;
        PlayBGM(0,"chapter",128,0); ModPlayVoiceLS(3,4,"chapter",128,TRUE);
        ShowChapterScreen();
        if (LoadValueFromLocalWork(LOCALWORK_NO_RESULT) == 1) {
            ViewTips(LoadValueFromLocalWork(TipsMode) - 3);
            ShowChapterScreen();
        }
        OutputLineAll(NULL,"Next chapter",Line_Normal);
    })");
    Fixture fx(root);
    auto& g = *fx.g;
    g.flags.setGlobal("GArtStyle", 0);
    fx.full("a_");
    g.update(0);
    CHECK(g.ui().kind == UiRequest::ChapterScreen);
    CHECK(!g.canSaveAtClick() && !g.saveManual(1));
    fx.audio->sample(9,.8f);
    CHECK(g.refreshLipSync());
    g.uiDone(2);
    CHECK(g.ui().kind == UiRequest::Tips && g.ui().arg == 0 && !fx.audio->playing(0));
    invoke(g, R"(PlayBGM(4,"temporary",128,0))");
    g.uiDone(-1);
    CHECK(g.ui().kind == UiRequest::ChapterScreen && !fx.audio->playing(4));
    CHECK(fx.audio->requests[0].path == "fixture:BGM/chapter.ogg");
    CHECK(fx.audio->requests[9].path == "fixture:voice/chapter.ogg");
    fx.audio->sample(9,.8f);
    CHECK(!g.refreshLipSync() && g.layerImage(1,true) == "sprite/a_0");
    CHECK(g.flags.getLocal("LOCALWORK_NO_RESULT") == 1);
    g.uiDone(0);
    CHECK(g.waitingForClick() && g.flags.getLocal("LOCALWORK_NO_RESULT") == 0 && fx.audio->playing(0));
}

void testTitle() {
    const auto root = scratch("p23-title");
    source(root,"flow",R"(void main() { JumpSection("Title"); }
    void Title() {
        SetValidityOfSaving(FALSE); PlayBGM(2,"title",128,0); TitleScreen();
        CallSection("Preview"); JumpSection("Title");
    }
    void Preview() { ChapterPreview(); if (LoadValueFromLocalWork(LOCALWORK_NO_RESULT) == 1) CallScript("story"); }
    void ViewTipsDisplay() {
        SetValidityOfSaving(TRUE); DisableWindow();
        if (LoadValueFromLocalWork(TipsMode) == 1) ViewExtras();
        if (LoadValueFromLocalWork(TipsMode) == 5) ViewTips(2);
        if (LoadValueFromLocalWork(LOCALWORK_NO_RESULT) == 1) CallSection("ViewTipsDisplay");
    })");
    source(root,"story",R"(void main() { PlayVoice(0,"story",128); OutputLineAll(NULL,"Story",Line_Normal); })");
    source(root,"tip",R"(void main() { OutputLineAll(NULL,"Tip",Line_Normal); })");
    source(root,"omake_01",R"(void main() { OutputLineAll(NULL,"Cast",Line_Normal); })");
    Fixture fx(root);
    auto& g=*fx.g;
    g.tips={{1,"tip","One","One",1},{2,"tip","Two","Two",2}};
    g.update(0);
    CHECK(g.ui().kind == UiRequest::Title && !g.canOpenExtras() && !g.openExtras());
    g.uiDone(0);
    CHECK(g.ui().kind == UiRequest::ChapterPreview);
    g.uiDone(1);
    CHECK(g.current().file == "story" && g.waitingForClick() && fx.audio->playing(6));
    g.flags.setGlobal("GHighestChapter",1);
    CHECK(g.requestTitleReturn());
    CHECK(g.ui().kind == UiRequest::Title && g.stack().empty() && !fx.audio->playing(6));
    CHECK(g.flags.getGlobal("GHighestChapter") == 1 && g.text.history.empty());
    CHECK(g.openExtras());
    g.update(500); g.update(500);
    CHECK(g.ui().kind == UiRequest::Extras && !g.canCastReview() && !fx.audio->playing(2));
    g.uiDone(2);
    CHECK(g.ui().kind == UiRequest::Extras);
    g.uiDone(1);
    CHECK(g.ui().kind == UiRequest::Tips && g.ui().arg == 2);
    const auto visible = g.visibleTips();
    CHECK(visible.size() == 1 && visible[0]["index"].integer(-1) == 0 && visible[0]["title"].str() == "One");
    g.uiDone(1);
    CHECK(g.ui().kind == UiRequest::Tips);
    g.uiDone(0);
    CHECK(g.current().file == "tip" && g.text.typing(g.now()) && !g.canSaveAtClick());
    g.click();
    CHECK(g.current().file == "tip" && g.waitingForClick() && !g.text.typing(g.now()));
    g.click();
    CHECK(g.waitState() == Wait::Actions); // the real dispatcher hides the message window first
    g.update(499);
    CHECK(g.waitState() == Wait::Actions);
    g.update(1);
    CHECK(g.ui().kind == UiRequest::Tips);
    g.uiDone(-1);
    CHECK(g.ui().kind == UiRequest::Extras);
    g.flags.setGlobal("GFlag_GameClear",1);
    CHECK(g.canCastReview());
    g.uiDone(-1);
    CHECK(g.ui().kind == UiRequest::Title && g.stack().empty());
    CHECK(g.flags.getGlobal("GHighestChapter") == 1 && g.flags.getGlobal("GFlag_GameClear") == 1);
}

std::string read(const std::string& path) {
    std::ifstream file(fs::u8path(path), std::ios::binary);
    std::ostringstream contents;
    contents << file.rdbuf();
    return contents.str();
}

void enterExtras(Game& g) {
    g.update(0);
    CHECK(g.ui().kind == UiRequest::Title && g.visibleChapters().size() == 0);
    CHECK(!g.jumpChapter(1));
    g.flags.setGlobal("GHighestChapter", 1);
    CHECK(g.openExtras());
    g.update(500);
    CHECK(g.ui().kind == UiRequest::Extras);
}

void testChapters() {
    const std::string main = R"(
        void main() { JumpSection("Title"); }
        void Title() { TitleScreen(); }
        void ViewTipsDisplay() { int extra; extra = 3; ShowExtras(); }
    )";
    const std::array<const char*, 16> targets = {
        "Day1", "Day2", "Day3", "Day4", "Day5", "Day9", "Day9_2", "Day10",
        "Day11", "Day12", "Day13", "Day14", "Day14_2", "Day15", "Day15_2", "Day15_3"
    };
    const auto root = scratch("p23-chapters");
    std::string flow = main;
    for (size_t i = 0; i < targets.size(); ++i)
        flow += fmt("void %s() { OutputLineAll(NULL,\"Target %d\",Line_Normal); }", targets[i], (int)i + 1);
    compiledSource(root, "flow", flow);
    {
        Fixture fx(root, ep01Id);
        auto& g = *fx.g;
        enterExtras(g);
        const auto visible = g.visibleChapters();
        CHECK(visible.dump() == R"([{"number":1},{"number":2}])");
        const auto request = g.uiRequestId();
        const auto pc = g.current().pc;
        CHECK(!g.jumpChapter(0) && !g.jumpChapter(-1) && !g.jumpChapter(3) && !g.jumpChapter(17));
        CHECK(g.uiRequestId() == request && g.current().pc == pc && g.stack().size() == 1 && g.vars.has("extra"));
        g.flags.setGlobal("GHighestChapter", 0);
        CHECK(!g.jumpChapter(1) && g.visibleChapters().size() == 0);
        CHECK(g.uiRequestId() == request && g.current().pc == pc);
    }
    for (int number = 1; number <= (int)targets.size(); ++number) {
        Fixture fx(root, ep01Id);
        auto& g = *fx.g;
        enterExtras(g);
        g.flags.setGlobal("GFlag_GameClear", 1);
        const auto visible = g.visibleChapters();
        CHECK(visible.size() == targets.size() && visible[number - 1]["number"].integer() == number);
        auto expectedPc = g.scripts().at("flow").blocks.at(targets[number - 1]);
        int firstPc = -1, depth = -1;
        g.onStep = [&](const Frame& frame, const Instr&, int d) {
            if (firstPc == -1) { firstPc = frame.pc; depth = d; }
        };
        CHECK(g.jumpChapter(number));
        CHECK(firstPc == expectedPc && depth == 0 && g.stack().empty() && !g.vars.has("extra"));
        CHECK(g.text.en == "Target " + std::to_string(number) && g.waitingForClick());
        CHECK(g.flags.getGlobal("GHighestChapter") == 1 && g.flags.getLocal("TipsMode") == 0 &&
              g.flags.getLocal("LOCALWORK_NO_RESULT") == 0);
        CHECK(!g.jumpChapter(number));
    }
    {
        Fixture otherProfile(root, "other-profile");
        enterExtras(*otherProfile.g);
        CHECK(otherProfile.g->visibleChapters().size() == 0 && !otherProfile.g->jumpChapter(1));
    }
    const auto missing = scratch("p23-missing-target");
    compiledSource(missing, "flow", main + "void Day1() { Wait(10); }");
    Fixture incomplete(missing, ep01Id);
    enterExtras(*incomplete.g);
    CHECK(incomplete.g->visibleChapters().dump() == R"([{"number":1}])" && !incomplete.g->jumpChapter(2));
}

void testInputSettings() {
    const auto root = scratch("p23-input-settings");
    source(root, "init", R"(void main() {
        OutputLineAll(NULL,"First",Line_Normal);
        OutputLineAll(NULL,"Second",Line_Normal);
        OutputLineAll(NULL,"Third",Line_Normal);
    })");
    {
        Fixture fresh(root);
        CHECK(fresh.g->flags.getGlobal("GRightClickMenu") == 0);
        CHECK(fresh.g->flags.getGlobal("GClickDuringAuto") == 0);
    }
    fs::create_directories(fs::u8path(root + "/save"));
    const std::string path = root + "/save/global.json";
    const std::string legacy = R"({"flags":{"17":1,"16":1,"3":3,"20":58},"profile":"","read":{}})";
    std::ofstream(fs::u8path(path)) << legacy;
    {
        Fixture loaded(root);
        auto& g = *loaded.g;
        CHECK(read(path) == legacy);
        CHECK(!g.flags.getGlobal("GRightClickMenu") && g.flags.getGlobal("GClickDuringAuto") == 1);
        CHECK(g.flags.getGlobal("GHighestChapter") == 3 && g.flags.getGlobal("GBGMVolume") == 58);
        g.update(0);
        g.setAuto(true);
        g.click();
        CHECK(g.autoMode() && g.text.en == "Second");
        g.setClickDuringAuto(false);
        g.click();
        CHECK(!g.autoMode() && g.text.en == "Second");
        g.setRightClickMenu(true);
    }
    {
        Fixture enabled(root);
        CHECK(enabled.g->flags.getGlobal("GRightClickMenu") == 1);
        CHECK(!enabled.g->flags.getGlobal("GClickDuringAuto") && enabled.g->flags.getGlobal("GBGMVolume") == 58);
        enabled.g->setRightClickMenu(false);
    }
    Fixture disabled(root);
    CHECK(disabled.g->flags.getGlobal("GRightClickMenu") == 0);
    CHECK(disabled.g->flags.getGlobal("GHighestChapter") == 3);
}

void writeChapterFixture(const std::string& root) {
    compiledSource(root, "flow", "void main() { CallSection(\"Day\"); } void Day() { " +
        std::string(drawA) + R"(;
        PlayBGM(0,"chapter-bgm",128,0); ModPlayVoiceLS(3,4,"chapter-voice",128,TRUE);
        PlayVoice(8,"alias",128);
        SetValidityOfSaving(FALSE);
        SavePoint("Chapter end JP","Chapter end EN");
        CallSection("SetDay");
        CallSection("ChapterDisplay");
        OutputLineAll(NULL,"Continue once",Line_Normal);
    }
    void SetDay() {
        if (GetGlobalFlag(GHighestChapter) < 1) SetGlobalFlag(GHighestChapter, 1);
        StoreValueToLocalWork(LOnikakushiDay, 1);
        StoreValueToLocalWork(SelectResult, LoadValueFromLocalWork(SelectResult) + 1);
    }
    void ChapterDisplay() {
        SetValidityOfSaving(TRUE); DisableWindow(); DrawScene("blank",0);
        if (LoadValueFromLocalWork(TipsMode) <= 2) ShowChapterScreen();
        if (LoadValueFromLocalWork(TipsMode) > 2) ShowTips(0);
        if (LoadValueFromLocalWork(LOCALWORK_NO_RESULT) == 1) CallSection("ChapterDisplay");
    })");
    compiledSource(root, "tip", R"(void main() {
        SetValidityOfSaving(TRUE);
        PlayBGM(4,"tip-bgm",128,0); PlayVoice(1,"tip-voice",128); PlaySE(1,"tip-effect",128,0);
        OutputLineAll(NULL,"Tip page",Line_Normal);
    })");
    Fixture fx(root, ep01Id);
    auto& g = *fx.g;
    auto& audio = *fx.audio;
    fx.full("a_");
    g.tips = {{1, "tip", "Tip", "Tip", 1}};
    g.flags.setGlobal("GArtStyle", 0);
    g.update(0);
    CHECK(g.waitState() == Wait::Actions && !g.canSaveAtClick());
    g.update(499);
    CHECK(!g.canSaveAtClick());
    g.update(1);
    CHECK(g.ui().kind == UiRequest::ChapterScreen && g.stack().size() == 2 && g.canSaveAtClick());
    CHECK(g.text.en == "Chapter end EN" && g.text.jp == "Chapter end JP");
    CHECK(g.flags.getLocal("SelectResult") == 1 && g.flags.getGlobal("GHighestChapter") == 1);
    CHECK(audio.requests[9].lips && g.saveManual(3) && g.manualSaves()[2]["exists"].boolean());
    const std::string savePath = root + "/save/save_03.json";
    const auto saved = read(savePath);
    const auto record = Json::parse(saved);
    const auto& prior = g.scripts().at("flow").code.at(record["pc"].integer() - 1);
    CHECK(record["chapterEnd"].boolean() && record["stack"].size() == 1 &&
          record["file"].str() == "flow" && prior.expr.name == "SavePoint");
    CHECK(record["flags"]["2"].integer() == 0 && record["voices"].size() == 1 &&
          record["voices"][0]["channel"].integer() == 3);

    g.uiDone(2);
    CHECK(g.ui().kind == UiRequest::Tips && g.stack().size() == 2 && !g.canSaveAtClick());
    CHECK(g.slots[kBgmBase].name != "chapter-bgm" && audio.pending(kBgmBase) &&
          !audio.requests[kBgmBase].loop && audio.requests[kBgmBase].volume > 0);
    CHECK(!g.saveManual(3) && read(savePath) == saved);
    g.uiDone(0);
    CHECK(g.current().file == "tip" && g.waitingForClick() && g.savingEnabled && !g.canSaveAtClick());
    CHECK(!g.saveManual(3) && !g.save("03") && read(savePath) == saved);
    g.click();
    g.update(500);
    CHECK(g.ui().kind == UiRequest::Tips && g.stack().size() == 3 && audio.pending(kBgmBase));
    g.uiDone(-1);
    CHECK(g.ui().kind == UiRequest::ChapterScreen && g.stack().size() == 4 && g.canSaveAtClick());
    CHECK(g.text.en == "Chapter end EN" && g.text.jp == "Chapter end JP" && g.flags.getLocal("SelectResult") == 1);
    CHECK(g.slots[kBgmBase].name == "chapter-bgm" && audio.pending(kBgmBase) && audio.requests[kBgmBase].loop);
    CHECK(audio.pending(9) && audio.requests[9].voice && !audio.requests[9].lips);
    CHECK(!audio.pending(4) && !audio.pending(7) && !audio.pending(kVoiceAliasSlot) && !audio.pending(kSeBase + 1));
    CHECK(g.saveManual(4));
    const auto returned = Json::parse(read(root + "/save/save_04.json"));
    CHECK(returned["pc"].integer() == record["pc"].integer() && returned["stack"].dump() == record["stack"].dump());
    CHECK(returned["voices"].dump() == record["voices"].dump() && returned["bgm"].dump() == record["bgm"].dump());
    g.uiDone(0);
    CHECK(g.waitingForClick() && g.text.en == "Continue once" && g.stack().size() == 1 && audio.pending(0));
    auto corrupted = record;
    corrupted.set("pc", record["pc"].integer() + 1);
    std::ofstream(fs::u8path(root + "/save/save_05.json")) << corrupted.dump();
}

void readChapterFixture(const std::string& root) {
    Fixture fx(root, ep01Id);
    auto& g = *fx.g;
    auto& audio = *fx.audio;
    g.flags.setGlobal("GHighestChapter", 7);
    CHECK(!g.loadManual(5) && !g.manualSaves()[4]["exists"].boolean());
    CHECK(g.loadManual(4) && g.current().file == "flow" && g.stack().size() == 1);
    CHECK(g.ui().kind == UiRequest::None && g.waitState() == Wait::None && !g.canSaveAtClick());
    CHECK(g.text.en == "Chapter end EN" && g.flags.getLocal("SelectResult") == 0 && !g.savingEnabled);
    CHECK(audio.starts == std::vector<int>({0, 9}) && audio.requests[9].voice && !audio.requests[9].lips);
    CHECK(g.text.history.empty() && !g.refreshLipSync());
    g.update(0);
    CHECK(g.waitState() == Wait::Actions && g.needsTick() && g.flags.getLocal("SelectResult") == 1);
    g.update(500);
    CHECK(g.ui().kind == UiRequest::ChapterScreen && g.stack().size() == 2 && g.canSaveAtClick());
    CHECK(g.flags.getGlobal("GHighestChapter") == 7 && g.flags.getLocal("LOnikakushiDay") == 1);
    g.uiDone(0);
    CHECK(g.waitingForClick() && g.text.en == "Continue once" && audio.pending(0));
    CHECK(g.flags.getLocal("SelectResult") == 1 && g.errors.empty());
}

void writeSaveFixture(const std::string& root) {
    source(root,"init",R"(void main() { CallScript("child"); })");
    source(root,"child","void main() { " + std::string(drawA) + R"(;
        PlayBGM(2,"music",128,0); ModPlayVoiceLS(3,4,"saved",128,TRUE);
        OutputLineAll(NULL,"Save point",Line_Normal);
    })");
    Fixture fx(root);
    auto& g=*fx.g;
    g.flags.setGlobal("GArtStyle",0);
    g.flags.setGlobal("GHighestChapter",3);
    fx.full("a_");
    g.update(10);
    CHECK(g.canSaveAtClick() && g.saveManual(0) && g.saveManual(30) && !g.saveManual(31));
    const auto before = read(root + "/save/save_01.json");
    const auto pc = g.current().pc;
    const auto slots = g.manualSaves();
    CHECK(slots.size() == 30 && slots[0]["exists"].boolean() && slots[29]["exists"].boolean());
    CHECK(slots[0]["slot"].str() == "01" && slots[29]["slot"].str() == "30");
    CHECK(slots[0]["description"].str() == "Save point" && slots[0]["time"].num() > 0);
    CHECK(!slots[1]["exists"].boolean() && g.now() == 10 && g.current().pc == pc);
    g.savingEnabled = false;
    CHECK(!g.saveManual(1) && before == read(root + "/save/save_01.json"));
    const Json saved = Json::parse(before);
    CHECK(saved["version"].integer() == 2 && saved["voices"].size() == 1);
    CHECK(saved["voices"][0]["channel"].integer() == 3 && saved["voices"][0]["name"].str() == "saved");
    Json old = Json::object();
    for (const auto& [key,value] : saved.members()) if (key != "voices") old.set(key,value);
    std::ofstream(fs::u8path(root + "/save/save_02.json")) << old.dump();
    std::ofstream(fs::u8path(root + "/expected.json")) << g.stateDigestInput();
}

void readSaveFixture(const std::string& root) {
    Fixture fx(root);
    auto& g=*fx.g;
    auto& audio=*fx.audio;
    fx.full("a_");
    CHECK(g.flags.getGlobal("GHighestChapter") == 3);
    CHECK(g.loadManual(30) && g.waitingForClick());
    CHECK(g.stack().size() == 1 && g.current().file == "child" && g.text.en == "Save point");
    CHECK(g.stateDigestInput() == read(root + "/expected.json"));
    CHECK(audio.starts == std::vector<int>({2,9}) && audio.requests[9].path == "fixture:voice/saved.ogg");
    audio.sample(9,.99f);
    CHECK(!g.refreshLipSync() && g.layerImage(1,true) == "sprite/a_0" && audio.reads == 0);
    CHECK(g.text.history.empty() && !g.startHistoricalReplay(0));
    CHECK(g.loadManual(2) && g.text.history.empty() && !audio.playing(9) && audio.playing(2));
    CHECK(!g.loadManual(-1));
}

} // namespace

TEST_MAIN
    if (argc == 2 && std::string(argv[1]) == "--channel") {
        testChannelBoundary();
    } else if (argc == 3 && std::string(argv[1]) == "--write") {
        writeSaveFixture(argv[2]);
        writeChapterFixture(std::string(argv[2]) + "/chapter");
    } else if (argc == 3 && std::string(argv[1]) == "--read") {
        readSaveFixture(argv[2]);
        readChapterFixture(std::string(argv[2]) + "/chapter");
    } else {
        testLive();
        testArtAndSkip();
        testHistory();
        testAutoPreparation();
        testPan();
        testChapters();
        testInputSettings();
        testChapterAudio();
        testTitle();
    }
    std::printf("%d native checks, %d failures\n", checks, failures);
    return failures != 0;
}
