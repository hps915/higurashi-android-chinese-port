#include <array>
#include <chrono>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <memory>
#include <set>
#include <sstream>
#include <string>
#include <vector>

#include "assets.h"
#include "fixture.h"
#include "game.h"
#include "json.h"
#include "mgwrite.h"

using namespace mg;

namespace {
constexpr char ep01Id[] = "334a56418617e4da9ebbe2306c8d6ef4df784a737e8ff79c747be4b36a91d188";
int checks, failures;
#define CHECK(test) do { ++checks; if (!(test)) { ++failures; std::printf("FAIL %d: %s\n", __LINE__, #test); } } while (0)

struct Silent final : AudioBackend {
    void play(int, const std::string&, float, bool, double) override {}
    void stop(int, double) override {}
    void setVolume(int, float, double) override {}
    bool playing(int) override { return false; }
    float level(int) override { return 0; }
};

void writeCompiled(const std::string& root, const std::string& name, const std::string& code) {
    fs::create_directories(fs::u8path(root + "/CompiledScripts"));
    std::ofstream out(fs::u8path(root + "/CompiledScripts/" + name + ".mg"), std::ios::binary);
    out << mgtest::encode(compileScript(name, code));
    if (!out) throw std::runtime_error("compiled fixture failed");
}

std::string readText(const std::string& path) {
    std::ifstream in(fs::u8path(path), std::ios::binary);
    std::ostringstream ss;
    ss << in.rdbuf();
    return ss.str();
}

void testDirtyAndDeferredFlush() {
    // 1. Mid-typing defers past 2000ms, then flushes when page settles at Wait::Click.
    {
        const auto root = scratch("p25-flush-typing");
        writeCompiled(root, "init", R"(void main() {
            OutputLineAll(NULL,"This is a long typing line to test deferred global flush behavior cleanly.",Line_Normal);
        })");
        Game g(root, root + "/save", std::make_unique<Silent>());
        std::string err;
        CHECK(g.startCompiled(mgOpcodes(), true, ep01Id, err));
        CHECK(!g.globalsDirty() && !g.readDirty());
        g.speedOverride = 0; // slow typing
        g.update(0);
        CHECK(g.text.typing(g.now()));
        g.flags.setGlobal("GMessageSpeed", 55);
        CHECK(g.globalsDirty());
        const std::string globalPath = root + "/save/global.json";
        // Advance past 2000ms while still mid-typing.
        g.update(2100);
        CHECK(g.text.typing(g.now()));
        CHECK(g.globalsDirty());
        CHECK(!fs::exists(fs::u8path(globalPath)));
        // Finish typing -> Wait::Click settled -> should flush immediately!
        g.click();
        g.update(0);
        CHECK(g.waitingForClick() && !g.text.typing(g.now()));
        CHECK(!g.globalsDirty() && !g.readDirty());
        CHECK(fs::exists(fs::u8path(globalPath)));
        Json loaded = Json::parse(readText(globalPath));
        CHECK(loaded["flags"]["10"].integer(-1) == 55);
    }

    // 2. Mid-pan defers past 2000ms and flushes at the >= 10000ms hard cap.
    {
        const auto root = scratch("p25-flush-pan");
        writeCompiled(root, "init", R"(void main() {
            DrawBustshot(1,"layer",0,0,0,FALSE,0,0,0,0,0,0,0,0,0,FALSE);
            MoveBustshot(1,NULL,0,100,0,0,12000,TRUE);
            OutputLineAll(NULL,"Done",Line_Normal);
        })");
        Game g(root, root + "/save", std::make_unique<Silent>());
        std::string err;
        CHECK(g.startCompiled(mgOpcodes(), true, ep01Id, err));
        g.update(0);
        CHECK(g.waitState() == Wait::Actions && g.scene.busy(g.now()));
        g.flags.setGlobal("GAutoSpeed", 42);
        CHECK(g.globalsDirty());
        const std::string globalPath = root + "/save/global.json";
        g.update(2500);
        CHECK(g.scene.busy(g.now()) && g.globalsDirty());
        CHECK(!fs::exists(fs::u8path(globalPath)));
        g.update(7400); // now = 9900 < 10000
        CHECK(g.globalsDirty() && !fs::exists(fs::u8path(globalPath)));
        g.update(100); // now = 10000 >= hardFlush_
        CHECK(!g.globalsDirty() && !g.readDirty());
        CHECK(fs::exists(fs::u8path(globalPath)));
        Json loaded = Json::parse(readText(globalPath));
        CHECK(loaded["flags"]["11"].integer(-1) == 42);
    }

    // 3. Clean session never rewrites global.json on update past 10s.
    {
        const auto root = scratch("p25-flush-clean");
        writeCompiled(root, "init", R"(void main() {
            Wait(15000);
            TitleScreen();
        })");
        Game g(root, root + "/save", std::make_unique<Silent>());
        std::string err;
        CHECK(g.startCompiled(mgOpcodes(), true, ep01Id, err));
        const std::string globalPath = root + "/save/global.json";
        g.update(0); // starts Wait(15000) and marks line 0 read
        CHECK(g.saveGlobals()); // flush once so session is now completely clean
        CHECK(!g.globalsDirty() && !g.readDirty());
        fs::remove(fs::u8path(globalPath));
        g.update(2500);
        g.update(10000);
        CHECK(!g.globalsDirty() && !g.readDirty());
        CHECK(!fs::exists(fs::u8path(globalPath)));
    }

    // 4. Dirty flush on waitUi (UI open) and saveDirReady_ reset on write failure + recovery.
    {
        const auto root = scratch("p25-flush-ui");
        writeCompiled(root, "init", R"(void main() {
            Wait(500);
            TitleScreen();
        })");
        Game g(root, root + "/save", std::make_unique<Silent>());
        std::string err;
        CHECK(g.startCompiled(mgOpcodes(), true, ep01Id, err));
        g.update(0); // schedule Wait(500) at t=0
        g.flags.setGlobal("GSEVolume", 37);
        const std::string globalPath = root + "/save/global.json";
        g.update(500);
        CHECK(g.ui().kind == UiRequest::Title);
        CHECK(!g.globalsDirty() && fs::exists(fs::u8path(globalPath)));
        CHECK(Json::parse(readText(globalPath))["flags"]["21"].integer(-1) == 37);

        // Remove save dir entirely after saveDirReady_ was cached; failure must reset saveDirReady_
        // so the subsequent call recreates the directory and succeeds!
        fs::remove_all(fs::u8path(root + "/save"));
        g.flags.setGlobal("GSEVolume", 61);
        CHECK(!g.saveGlobals()); // fails because dir vanished
        CHECK(g.globalsDirty());
        CHECK(g.saveGlobals());  // retries create_directories and succeeds
        CHECK(!g.globalsDirty());
        CHECK(Json::parse(readText(globalPath))["flags"]["21"].integer(-1) == 61);
    }

    // 5. Dirty flush on requestTitleReturn vs clean no-op.
    {
        const auto root = scratch("p25-flush-title");
        writeCompiled(root, "flow", R"(
            void main() { TitleScreen(); }
            void Title() { TitleScreen(); }
        )");
        writeCompiled(root, "story", R"(void main() { Wait(100); })");
        Game g(root, root + "/save", std::make_unique<Silent>());
        std::string err;
        CHECK(g.startCompiled(mgOpcodes(), true, ep01Id, err));
        const std::string globalPath = root + "/save/global.json";
        // Prime flow/Title once and flush globals so GLinemodeSp and Title line are already clean.
        CHECK(g.requestTitleReturn());
        CHECK(fs::exists(fs::u8path(globalPath)));
        fs::remove(fs::u8path(globalPath));
        g.waitUi({UiRequest::ChapterPreview, 0, {}});
        CHECK(!g.globalsDirty() && !g.readDirty());
        CHECK(g.requestTitleReturn());
        CHECK(!fs::exists(fs::u8path(globalPath)));
        g.waitUi({UiRequest::ChapterPreview, 0, {}});
        g.flags.setGlobal("GBGMVolume", 29);
        CHECK(g.requestTitleReturn());
        CHECK(!g.globalsDirty() && fs::exists(fs::u8path(globalPath)));
        CHECK(Json::parse(readText(globalPath))["flags"]["20"].integer(-1) == 29);
    }
}

void testAssetsImageFoldersCache() {
    Assets a("/virtual");
    std::vector<std::string> queried;
    a.media = [&](const std::string& path) -> std::string {
        queried.push_back(path);
        if (path == "cgalt/bg/a.png" || path == "ogbackgrounds/bg/b.png" ||
            path == "custom/bg/c.png" || path == "cg/bg/d.png") return "ok:" + path;
        return "";
    };

    // Unregistered artsets: artset=1 -> CGAlt, CG; artset=0 -> CG.
    a.artset = 1; a.backgroundSet = 0;
    CHECK(a.findImage("bg/a", false) == "ok:cgalt/bg/a.png");
    a.artset = 0; queried.clear();
    CHECK(a.findImage("bg/a", false).empty());
    CHECK((queried == std::vector<std::string>{"cg/bg/a.png"}));

    // Toggle backgroundSet=1 -> OGBackgrounds checked first.
    a.backgroundSet = 1; queried.clear();
    CHECK(a.findImage("bg/b", false) == "ok:ogbackgrounds/bg/b.png");
    CHECK((queried == std::vector<std::string>{"ogbackgrounds/bg/b.png"}));

    // Register artsets and mutate folders string in place -> cache must invalidate!
    a.artsets = {{"orig", "orig", "CG"}, {"alt", "alt", "OGBackgrounds:CGAlt:CG"}};
    a.artset = 1; a.backgroundSet = 0; queried.clear();
    CHECK(a.findImage("bg/b", false).empty()); // OGBackgrounds stripped when backgroundSet == 0
    CHECK((queried == std::vector<std::string>{"cgalt/bg/b.png", "cg/bg/b.png"}));
    a.artsets[1].folders = "Custom:CG";
    queried.clear();
    CHECK(a.findImage("bg/c", false) == "ok:custom/bg/c.png");
    CHECK((queried == std::vector<std::string>{"custom/bg/c.png"}));

    // Out-of-bounds artset falls back to CG.
    a.artset = 9; a.backgroundSet = 0; queried.clear();
    CHECK(a.findImage("bg/d", false) == "ok:cg/bg/d.png");
    CHECK((queried == std::vector<std::string>{"cg/bg/d.png"}));
}

void testJsonDumpRoundTrip() {
    CHECK(Json::object().dump() == "{}");
    CHECK(Json::array().dump() == "[]");
    CHECK(Json("a\"b\\c\n\t").dump() == "\"a\\\"b\\\\c\\n\\t\"");

    Json frame = Json::object();
    for (int i = 0; i < 32; ++i) frame.set("k" + std::to_string(i), i);
    frame.set("text", std::string("寒蝉鸣泣之时\n\"测试\""));
    Json layers = Json::array();
    for (int i = 0; i < 4; ++i) {
        Json row = Json::array();
        row.push("content://bench.local/cg/sprite/re1a_" + std::to_string(i) + ".png");
        row.push(1.5);
        layers.push(std::move(row));
    }
    frame.set("layers", std::move(layers));
    const std::string dumped = frame.dump();
    std::string err;
    Json parsed = Json::parse(dumped, &err);
    CHECK(err.empty());
    CHECK(parsed["k31"].integer(-1) == 31);
    CHECK(parsed["text"].str() == "寒蝉鸣泣之时\n\"测试\"");
    CHECK(parsed["layers"].size() == 4);

    // Large object beyond 65536 estimate cap.
    Json big = Json::object();
    for (int i = 0; i < 2000; ++i) big.set("key_" + std::to_string(i), std::string(40, 'x'));
    const std::string bigDumped = big.dump();
    Json bigParsed = Json::parse(bigDumped, &err);
    CHECK(err.empty() && bigParsed.size() == 2000 && bigParsed["key_1999"].str().size() == 40);
}
} // namespace

TEST_MAIN
    testDirtyAndDeferredFlush();
    testAssetsImageFoldersCache();
    testJsonDumpRoundTrip();
    std::printf("%d P2.5 perf core checks, %d failures\n", checks, failures);
    return failures != 0;
}
