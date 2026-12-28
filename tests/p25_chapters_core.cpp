#include <cstdio>
#include <filesystem>
#include <fstream>
#include <map>
#include <memory>
#include <sstream>
#include <string>
#include <vector>

#include "chapter_profile.h"
#include "fixture.h"
#include "game.h"
#include "json.h"
#include "mgwrite.h"

using namespace mg;

namespace {

// The handoff's verified variant IDs, including the Ep07 warning case.
constexpr std::array<std::string_view, 8> kEAgent2DataIds = {{
    "595510231ce39745ee5a28b5a46b183da8b98cb5b526da6396966e1db8ae5fb2",
    "de115a8c97b1903a60575515fa3cf0383c331d6edde50fa7760e6a84c0144f61",
    "f03a2479bc07f72dcbfffdbdeac5d903ce4f8dfb1809b3612a49b40c7a0c5d33",
    "264712648f9afd0df8c6098519842513e55dca7a8db0e3e0ecea02ad1777f0b5",
    "d38204bc729c60b321f8279eccac9ddd2a46fb69a8f959210e111d3ba926346c",
    "02f77b1685189c73aa2d969be0370d6913daf360be3971b71b61f0adf451294e",
    "b65159475ad658f26ea025f58fa3ea73b13699554f40cbfa4d188b450bf11285",
    "7e249a71e7f505de60ec25550641bf7f7b8ebe4f7c3df577c4e867de9ae7f785",
}};

int checks = 0, failures = 0;
#define CHECK(test) do { ++checks; if (!(test)) { ++failures; std::printf("FAIL %d: %s\n", __LINE__, #test); } } while (0)

struct TrackedAudio final : AudioBackend {
    struct Req { std::string path; float vol = 0; bool playing = false, voice = false, lips = false; };
    std::map<int, Req> slots;
    std::vector<int> stops;
    void play(int slot, const std::string& path, float vol, bool, double) override {
        slots[slot] = {path, vol, !path.empty(), false, false};
    }
    void playVoice(int slot, const std::string& path, float vol, bool lips) override {
        slots[slot] = {path, vol, !path.empty(), true, lips};
    }
    void stop(int slot, double) override {
        stops.push_back(slot);
        slots[slot].playing = false;
    }
    void setVolume(int slot, float vol, double) override { slots[slot].vol = vol; }
    bool playing(int slot) override {
        auto it = slots.find(slot);
        return it != slots.end() && it->second.playing;
    }
    float level(int) override { return 0; }
};

void writeText(const std::string& path, const std::string& content) {
    fs::create_directories(fs::u8path(path).parent_path());
    std::ofstream out(fs::u8path(path), std::ios::binary | std::ios::trunc);
    out << content;
    if (!out) throw std::runtime_error("cannot write " + path);
}

std::string readText(const std::string& path) {
    std::ifstream in(fs::u8path(path), std::ios::binary);
    std::ostringstream ss;
    ss << in.rdbuf();
    return ss.str();
}

const Opcodes& extendedOpcodes() {
    static Opcodes ops;
    if (ops.empty()) {
        ops = mgOpcodes();
        ops.push_back({"ActivateScreenEffectForcedly", 1});
        ops.push_back({"SetValidityOfLoading", 1});
        ops.push_back({"DisplayWindow", 0});
        ops.push_back({"Update", 0});
        ops.push_back({"SetColorOfMessage", 4});
        ops.push_back({"GetRandomNumber", 1});
        ops.push_back({"ChangeBustshot", 4});
        ops.push_back({"DrawSpriteFixedSize", 18});
        ops.push_back({"SetWindowBackground", 1});
        ops.push_back({"ShiftSection", 1});
        ops.push_back({"JumpScriptSection", 2});
        ops.push_back({"Return", 0});
        ops.push_back({"DrawFragment", 3});
        ops.push_back({"StopFragment", 1});
        ops.push_back({"FragmentViewChapterScreen", 0});
        ops.push_back({"FragmentListScreen", 0});
    }
    return ops;
}

std::string encodeExt(const ScriptFile& f) {
    const auto& ops = extendedOpcodes();
    std::map<std::string, int> idx;
    for (size_t i = 0; i < ops.size(); ++i) idx.emplace(ops[i].first, static_cast<int>(i));

    struct W {
        std::string out;
        void i16(int v) { int16_t x = static_cast<int16_t>(v); out.append(reinterpret_cast<const char*>(&x), 2); }
        void i32(int v) { int32_t x = v; out.append(reinterpret_cast<const char*>(&x), 4); }
        void u8(int v) { out.push_back(static_cast<char>(v)); }
        void str(const std::string& s) {
            uint32_t n = static_cast<uint32_t>(s.size());
            do { uint8_t c = n & 0x7F; n >>= 7; if (n) c |= 0x80; out.push_back(static_cast<char>(c)); } while (n);
            out += s;
        }
    };
    std::function<void(W&, const Expr&)> writeVal;
    auto writeCall = [&](W& w, const Expr& e) {
        auto it = idx.find(e.name);
        if (it == idx.end()) throw std::runtime_error("missing ext opcode: " + e.name);
        const int op = it->second;
        const int argc = ops[op].second;
        w.i16(op);
        for (int i = 0; i < argc; ++i) {
            if (i < static_cast<int>(e.args.size())) writeVal(w, e.args[i]);
            else w.i16(1);
        }
    };
    writeVal = [&](W& w, const Expr& e) {
        switch (e.kind) {
        case Expr::Null: w.i16(1); break;
        case Expr::Int: w.i16(2); w.i32(e.ival); break;
        case Expr::Str: w.i16(3); w.str(e.name); break;
        case Expr::Var:
            w.i16(5); w.str(e.name);
            if (e.args.empty()) { w.i16(2); w.i32(-1); } else writeVal(w, e.args[0]);
            w.u8(0);
            break;
        case Expr::Call: w.i16(6); writeCall(w, e); break;
        case Expr::Math: w.i16(8); w.i16(static_cast<int>(e.op)); writeVal(w, e.args[0]); writeVal(w, e.args[1]); break;
        }
    };
    auto emit = [&](W& w, const Instr& in, const std::vector<int>& offs, int& line) {
        switch (in.kind) {
        case Instr::Return: w.i16(1); w.i32(line++); w.i16(0); break;
        case Instr::Call: w.i16(1); w.i32(line++); w.i16(2); writeCall(w, in.expr); break;
        case Instr::If: w.i16(1); w.i32(line++); w.i16(3); writeVal(w, in.expr); w.i32(offs[in.jump]); break;
        case Instr::Jump: w.i16(6); w.i32(offs[in.jump]); break;
        case Instr::Decl:
            w.i16(4); w.str(in.type); w.str(in.name);
            if (in.size > 0) { w.i16(2); w.i32(in.size); } else w.i16(1);
            break;
        case Instr::Assign: w.i16(5); writeVal(w, in.target); writeVal(w, in.expr); break;
        }
    };
    std::vector<int> offs(f.code.size() + 1, 0);
    W sizing;
    int line = 0;
    for (size_t i = 0; i < f.code.size(); ++i) {
        offs[i] = static_cast<int>(sizing.out.size());
        emit(sizing, f.code[i], std::vector<int>(f.code.size() + 1, 0), line);
    }
    offs[f.code.size()] = static_cast<int>(sizing.out.size());
    W data;
    line = 0;
    for (const auto& in : f.code) emit(data, in, offs, line);
    W w;
    w.out = "MGSC";
    w.i32(1);
    w.i32(static_cast<int>(f.blocks.size()));
    w.i32(0);
    w.i32(static_cast<int>(data.out.size()));
    for (const auto& [nm, pc] : f.blocks) { w.str(nm); w.i32(offs[pc]); }
    return w.out + data.out;
}

void writeCompiledExt(const std::string& root, const std::string& name, const std::string& code,
                      const std::string& dir = "CompiledUpdateScripts") {
    writeText(root + "/" + dir + "/" + name + ".mg", encodeExt(compileScript(name, code)));
}

void testChapterProfiles() {
    const auto& all = allChapterProfiles();
    CHECK(all.size() == 8);
    CHECK(chapterProfileFor(0) == nullptr && chapterProfileFor(9) == nullptr);
    for (const std::string_view id : {std::string_view{}, std::string_view{"unknown"}}) {
        CHECK(chapterProfileForDataId(id) == nullptr);
        for (int ch = 1; ch <= 8; ++ch) CHECK(!chapterDataIdMatches(ch, id));
    }

    const auto* ep1 = chapterProfileFor(1);
    CHECK(ep1 && ep1->dataId == "334a56418617e4da9ebbe2306c8d6ef4df784a737e8ff79c747be4b36a91d188");
    CHECK(ep1->useChineseDir && ep1->tipsMode == TipsMode::UnlockChapter && ep1->showLockedTips);
    CHECK(ep1->tipsBgm == "msys14" && ep1->castReviewScript == "omake_01" && ep1->atlasCacheDir == "ep01-ui-atlas-v2");
    CHECK(ep1->titleArt == "cg/haikei.png" && ep1->expectedMgCount == 82);

    const auto* ep4 = chapterProfileFor(4);
    CHECK(ep4 && ep4->hasChapterJumpJson && !ep4->hasFlagsTxt && !ep4->hasFragments);
    CHECK(ep4->tipsBgm == "msys14" && ep4->castReviewScript == "omake_04" && ep4->expectedMgCount == 42);

    const auto* ep5 = chapterProfileFor(5);
    CHECK(ep5 && ep5->tipsMode == TipsMode::Range && !ep5->showLockedTips);
    CHECK(ep5->tipsBgm == "OMAKE2" && ep5->castReviewScript == "staffroom");

    const auto* ep8 = chapterProfileFor(8);
    CHECK(ep8 && !ep8->useChineseDir && ep8->hasFlagsTxt && ep8->hasFragments);
    CHECK(ep8->tipsFile == "StreamingAssets/Data/tips.txt" && ep8->tipsMode == TipsMode::Range);
    CHECK(ep8->tipsBgm == "OMAKE2" && ep8->castReviewScript == "staffroom" && ep8->expectedMgCount == 98);
    CHECK(chapterProfileForDataId(ep8->dataId) == ep8);

    for (int ch = 1; ch <= 8; ++ch) {
        const auto* p = chapterProfileFor(ch);
        CHECK(p && p->chapter == ch && chapterProfileForDataId(p->dataId) == p);
        CHECK(p->slowSkipDelay && p->carryVoiceCut && p->voiceSlotProtection);

        const auto variantId = kEAgent2DataIds[ch - 1];
        CHECK(chapterProfileForDataId(variantId) == p);
        for (int requested = 0; requested <= 9; ++requested) {
            CHECK(chapterDataIdMatches(requested, p->dataId) == (requested == ch));
            CHECK(chapterDataIdMatches(requested, variantId) == (requested == ch));
        }
    }

    CHECK(Game::pageCountForItems(0) == 0);
    CHECK(Game::pageCountForItems(1) == 0);
    CHECK(Game::pageCountForItems(8) == 0);
    CHECK(Game::pageCountForItems(9) == 1);
    CHECK(Game::pageCountForItems(16) == 1);
    CHECK(Game::pageCountForItems(17) == 2);
}

void testVariantSaveIdentity() {
    const auto root = scratch("p25-variant-save");
    writeCompiledExt(root, "init", R"(void main() { OutputLineAll(NULL,"Shared script",Line_Normal); })");
    const auto& ep1 = *chapterProfileFor(1);
    const std::string baselineId(ep1.dataId);
    const std::string variantId(kEAgent2DataIds[0]);
    std::string err;

    // Use the same save directory to verify that even manually mixed saves are rejected.
    Game baseline(root, root + "/save", std::make_unique<TrackedAudio>());
    Game variant(root, root + "/save", std::make_unique<TrackedAudio>());
    CHECK(baseline.startCompiled(extendedOpcodes(), true, baselineId, err));
    CHECK(variant.startCompiled(extendedOpcodes(), true, variantId, err));
    CHECK(variant.chapterProfile().chapter == ep1.chapter);
    CHECK(variant.chapterProfile().dataId == ep1.dataId);
    CHECK(variant.chapterBlocks.size() == kEp01ChapterBlocks.size());

    baseline.speedOverride = variant.speedOverride = 100;
    baseline.update(0);
    variant.update(0);
    CHECK(baseline.saveManual(1));
    CHECK(variant.saveManual(2));
    CHECK(Json::parse(readText(root + "/save/save_01.json"))["dataId"].str() == baselineId);
    CHECK(Json::parse(readText(root + "/save/save_02.json"))["dataId"].str() == variantId);
    CHECK(baseline.loadManual(1) && variant.loadManual(2));
    CHECK(!baseline.loadManual(2) && !variant.loadManual(1));
}

void testStrictFlagParserAndIsolation() {
    std::vector<std::pair<std::string, int>> out;
    std::string err;

    // Valid BOM + CRLF + brackets + optional trailing comma.
    const std::string good = "\xEF\xBB\xBF[\r\n  {id: 28, name: \"GHighestChapter\"},\r\n  {id: 9, name: \"GTotalTips\"}\r\n]\r\n";
    CHECK(Flags::parseFlagTableText(good, out, err));
    CHECK(out.size() == 2 && out[0].first == "GHighestChapter" && out[0].second == 28 && out[1].second == 9);

    // Reject loose JSON / malformed lines / negative / overflow / empty.
    CHECK(!Flags::parseFlagTableText("{id: -1, name: \"Bad\"}", out, err));
    CHECK(!Flags::parseFlagTableText("{\"id\": 1, \"name\": \"QuotedKey\"}", out, err));
    CHECK(!Flags::parseFlagTableText("{id: 1, name: \"Bad-Name\"}", out, err));
    CHECK(!Flags::parseFlagTableText("{id: 99999999999999, name: \"Overflow\"}", out, err));
    CHECK(!Flags::parseFlagTableText("[\n]\n", out, err));

    // Default Flags keeps Ep01-04 GHighestChapter=3.
    Flags ep1Flags;
    CHECK(ep1Flags.id("GHighestChapter") == 3);

    // Ep08 loadFlagTables fails atomically on bad globalflags.txt without mutating ids_.
    const auto dir = scratch("p25-flags");
    writeText(dir + "/local_ok.txt", "{id: 58, name: \"LFragmentRead\"},\n{id: 120, name: \"FragmentRead01\"}\n");
    writeText(dir + "/global_bad.txt", "{id: 28, name: \"GHighestChapter\"}\nGARBAGE\n");
    Flags testFlags;
    CHECK(!testFlags.loadFlagTables(dir + "/local_ok.txt", dir + "/global_bad.txt", err));
    CHECK(testFlags.id("GHighestChapter") == 3);

    // Valid Ep08 tables override GHighestChapter=28 and preserve default IDs.
    writeText(dir + "/global_ok.txt", "{id: 28, name: \"GHighestChapter\"},\n{id: 9, name: \"GTotalTips\"},\n{id: 30, name: \"GMatsuribayashiDay\"}\n");
    CHECK(testFlags.loadFlagTables(dir + "/local_ok.txt", dir + "/global_ok.txt", err));
    CHECK(testFlags.id("GHighestChapter") == 28);
    CHECK(testFlags.id("GTotalTips") == 9);
    CHECK(testFlags.id("GMatsuribayashiDay") == 30);
    CHECK(testFlags.id("LFragmentRead") == 58);
    CHECK(testFlags.id("FragmentRead01") == 120);
    CHECK(testFlags.getGlobal("GMessageSpeed") == 60);
    CHECK(!testFlags.globalsDirty());
}

void testTipsArcRangeAndPrecedence() {
    // 1. Ep02 UnlockChapter: arc scoping ("0" only, not "1"), locked cards, EN/JP titles, msys14 BGM.
    {
        const auto root = scratch("p25-tips-ep02");
        writeCompiledExt(root, "init", R"(void main() { ShowTips(2); ShowTips(0); TitleScreen(); })");
        writeCompiledExt(root, "tip_a", R"(void main() { OutputLineAll(NULL,"A",Line_Normal); })");
        writeCompiledExt(root, "tip_b", R"(void main() { OutputLineAll(NULL,"B",Line_Normal); })");
        writeText(root + "/tips.json", R"({
            "0": [
                {"Id": 21, "Script": "tip_a", "Title": "EN Tip 21", "TitleJp": "JP Tip 21", "UnlockChapter": 1},
                {"Id": 22, "Script": "tip_b", "Title": "EN Tip 22", "TitleJp": "JP Tip 22", "UnlockChapter": 5}
            ],
            "1": [
                {"Id": 99, "Script": "tip_a", "Title": "Other Arc", "TitleJp": "Other Arc", "UnlockChapter": 0}
            ]
        })");
        auto audioPtr = std::make_unique<TrackedAudio>();
        auto* audio = audioPtr.get();
        Game g(root, root + "/save", std::move(audioPtr));
        g.assets.media = [](const std::string& p) { return p.rfind("BGM/", 0) == 0 ? "ok:" + p : ""; };
        std::string err;
        CHECK(g.startCompiled(extendedOpcodes(), true, std::string(chapterProfileFor(2)->dataId), err));
        CHECK(g.tips.size() == 2); // arc "1" must NOT be flattened in
        g.flags.setGlobal("GWatanagashiDay", 2);
        g.flags.setGlobal("GLanguage", 1);
        g.update(0);
        CHECK(g.ui().kind == UiRequest::Tips && g.ui().arg == 2);
        CHECK(audio->slots[0].path == "ok:BGM/msys14.ogg");
        Json list = g.visibleTips();
        CHECK(list.size() == 2);
        CHECK(list[0]["id"].integer() == 21 && !list[0]["locked"].boolean() && list[0]["title"].str() == "EN Tip 21");
        CHECK(list[1]["id"].integer() == 22 && list[1]["locked"].boolean() && list[1]["title"].str().empty());
        g.flags.setGlobal("GLanguage", 0);
        CHECK(g.visibleTips()[0]["title"].str() == "JP Tip 21");
    }

    // 2. Ep07 prefers tips.json over Data/tips.txt; Range visibility + OMAKE2 BGM + staffroom.
    {
        const auto root = scratch("p25-tips-ep07");
        writeCompiledExt(root, "flow", R"(
            void main() { ShowTips(1); ShowTips(0); ShowTips(2); TitleScreen(); }
            void Title() { TitleScreen(); }
            void ViewTipsDisplay() { ShowExtras(); }
        )");
        writeCompiledExt(root, "staffroom", R"(void main() { OutputLineAll(NULL,"Staff",Line_Normal); })");
        writeCompiledExt(root, "t38", R"(void main() { OutputLineAll(NULL,"T",Line_Normal); })");
        writeCompiledExt(root, "t39", R"(void main() { OutputLineAll(NULL,"T",Line_Normal); })");
        writeCompiledExt(root, "t40", R"(void main() { OutputLineAll(NULL,"T",Line_Normal); })");
        writeText(root + "/tips.json", R"({"0":[
            {"Id":38,"Script":"t38","Title":"FromJson38","TitleJp":"J38"},
            {"Id":39,"Script":"t39","Title":"FromJson39","TitleJp":"J39"},
            {"Id":40,"Script":"t40","Title":"FromJson40","TitleJp":"J40"}
        ]})");
        writeText(root + "/Data/tips.txt", R"([{"Id":38,"Script":"t38","Title":"FromTxt38","TitleJp":"T38"}])");
        auto audioPtr = std::make_unique<TrackedAudio>();
        auto* audio = audioPtr.get();
        Game g(root, root + "/save", std::move(audioPtr));
        g.assets.media = [](const std::string& p) { return p.rfind("BGM/", 0) == 0 ? "ok:" + p : ""; };
        std::string err;
        CHECK(g.startCompiled(extendedOpcodes(), true, std::string(chapterProfileFor(7)->dataId), err));
        CHECK(g.tips.size() == 3 && g.tips[0].title == "FromJson38");
        g.flags.setLocal("NewTipsStart", 39);
        g.flags.setLocal("NewTipsCount", 1); // [39, 40)
        g.flags.setGlobal("GTotalTips", 40);
        g.update(0);
        CHECK(audio->slots[0].path == "ok:BGM/OMAKE2.ogg");
        // mode=1: only ID 39
        CHECK(g.visibleTips().size() == 1 && g.visibleTips()[0]["id"].integer() == 39);
        g.uiDone(-1);
        // mode=0: IDs < 40 -> 38, 39
        CHECK(g.ui().arg == 0 && g.visibleTips().size() == 2);
        g.uiDone(-1);
        // mode=2: IDs < GTotalTips (40) -> 38, 39
        CHECK(g.ui().arg == 2 && g.visibleTips().size() == 2);
        g.flags.setGlobal("GFlag_GameClear", 1);
        CHECK(g.visibleTips().size() == 3); // IDs < 999
        g.uiDone(-1);
        // Extras cast review opens staffroom!
        g.flags.setGlobal("GHighestChapter", 1);
        CHECK(g.openExtras());
        g.update(500);
        CHECK(g.ui().kind == UiRequest::Extras && g.canCastReview());
        g.uiDone(2);
        CHECK(g.text.en == "Staff");
    }
}

void testEp04ChapterJump() {
    const auto root = scratch("p25-ep04-jump");
    writeCompiledExt(root, "flow", R"(
        void main() { TitleScreen(); }
        void Title() { TitleScreen(); }
        void ViewTipsDisplay() { ShowExtras(); }
        void Day1() { OutputLineAll(NULL,"D1",Line_Normal); }
        void Day2() { OutputLineAll(NULL,"D2",Line_Normal); }
        void Day3() { OutputLineAll(NULL,"D3",Line_Normal); }
    )");
    writeText(root + "/chapterjump.json", R"({"0":[
        {"BlockName":"Day1","ChapterNumber":1,"English":"Ep4 D1","Japanese":"暇1"},
        {"BlockName":"Day2","ChapterNumber":2,"English":"Ep4 D2","Japanese":"暇2"},
        {"BlockName":"Day3","ChapterNumber":3,"English":"Ep4 D3","Japanese":"暇3"}
    ]})");
    Game g(root, root + "/save", std::make_unique<TrackedAudio>());
    std::string err;
    CHECK(g.startCompiled(extendedOpcodes(), true, std::string(chapterProfileFor(4)->dataId), err));
    CHECK(g.chapterBlocks.size() == 3);
    g.update(0);
    g.flags.setGlobal("GHighestChapter", 1);
    CHECK(g.openExtras());
    g.update(500);
    CHECK(g.ui().kind == UiRequest::Extras);
    // highest + 1 == 2 -> chapters 1 and 2 unlocked, chapter 3 locked.
    Json chs = g.visibleChapters();
    CHECK(chs.size() == 2 && chs[0]["number"].integer() == 1 && chs[1]["number"].integer() == 2);
    CHECK(chs[1]["title"].str() == "Ep4 D2");
    CHECK(!g.jumpChapter(3));
    CHECK(g.jumpChapter(2) && g.text.en == "D2");
}

void testNewOpcodesAndControlFlow() {
    // 1. No-ops, DisplayWindow, SetColorOfMessage, SetWindowBackground, GetRandomNumber, ChangeBustshot,
    //    DrawFragment/StopFragment, FadeOutBGM(1000), save/load round-trip.
    {
        const auto root = scratch("p25-opcodes");
        writeCompiledExt(root, "init", R"(void main() {
            ActivateScreenEffectForcedly(TRUE);
            SetValidityOfLoading(FALSE);
            Update();
            DrawSpriteFixedSize(1,"x",NULL,0,0,0,0,0,0,0,0,0,0,0,0,FALSE,0,FALSE);
            FadeOutBGM(1000,0,FALSE);
            FadeOutBGM(1000,0,FALSE);
            SetColorOfMessage(TRUE,200,100,50);
            SetWindowBackground("r_black");
            DrawFragment("minacubemap","FragmentGroup/Cube",1500);
            DrawBustshot(2,"sprite/re_a",15,-25,40,FALSE,0,0,0,0,0,0,0,9,0,FALSE);
            DisableWindow();
            DisplayWindow();
            ChangeBustshot(2,"sprite/re_b",400,TRUE);
            StopFragment(500);
            int r;
            r = GetRandomNumber(3);
            int z;
            z = GetRandomNumber(1);
            int neg;
            neg = GetRandomNumber(0);
            OutputLineAll(NULL,"Check",Line_Normal);
        })");
        Game g(root, root + "/save", std::make_unique<TrackedAudio>());
        g.seedRandom(42);
        std::string err;
        CHECK(g.startCompiled(extendedOpcodes(), true, std::string(chapterProfileFor(6)->dataId), err));
        g.update(0);
        CHECK(g.waitState() == Wait::Actions && g.scene.windowAlpha.to == 0);
        g.update(500); // DisableWindow finishes -> DisplayWindow starts
        CHECK(g.waitState() == Wait::Actions && g.scene.windowAlpha.to == 1);
        g.update(500); // DisplayWindow finishes -> ChangeBustshot starts
        g.bindCharacter(2, 1, "sprite/re_", "0");
        g.update(0);
        CHECK(g.waitState() == Wait::Actions);
        // Checkbustshot ran before bindCharacter in script above; verify transform preserved:
        const Layer& l = g.scene.layers[2];
        CHECK(l.tex == "sprite/re_b" && l.prevTex == "sprite/re_a");
        CHECK(l.x.to == 15 && l.y.to == -25 && l.priority == 9 && l.centered);
        g.update(400); // ChangeBustshot finishes -> OutputLineAll
        CHECK(g.waitingForClick());
        CHECK(g.unknownCommands.empty());
        CHECK(g.messageColor.enabled && g.messageColor.r == 200 && g.messageColor.g == 100 && g.messageColor.b == 50);
        CHECK(g.windowBg == "r_black");
        CHECK(!g.activeFragment.active);
        const int r = g.vars.get("r")->ints[0];
        CHECK(r >= 0 && r < 3);
        CHECK(g.vars.get("z")->ints[0] == 0);
        CHECK(g.vars.get("neg")->ints[0] == 0);

        // Bind lip then invoke ChangeBustshot directly to verify lip invalidation.
        g.bindCharacter(2, 4, "sprite/re_", "0");
        CHECK(g.scene.layerForCharacter(4) == 2);
        const ScriptFile swap = compileScript("tmp", R"(void main() { ChangeBustshot(2,"sprite/re_c",0,FALSE); })");
        commandTable().at("ChangeBustshot")(g, swap.code[0].expr.args);
        CHECK(g.scene.layerForCharacter(4) == -1);
        CHECK(g.scene.layers[2].tex == "sprite/re_c");

        // Finish typing so saveAtClick sees Wait::Click && !typing, then verify round-trip.
        g.click();
        CHECK(!g.text.typing(g.now()));
        g.activeFragment = {true, "minacubemap", "Cube", 1000};
        CHECK(g.saveAtClick("01"));
        g.messageColor = {};
        g.windowBg.clear();
        g.activeFragment = {};
        CHECK(g.load("01"));
        CHECK(g.messageColor.enabled && g.messageColor.r == 200 && g.messageColor.g == 100 && g.messageColor.b == 50);
        CHECK(g.windowBg == "r_black");
        CHECK(g.activeFragment.active && g.activeFragment.cubemap == "minacubemap" && g.activeFragment.name == "Cube");
    }

    // 2. ShiftSection keeps stack & scope; JumpScriptSection clears stack/scope/tipRead & flushes globals;
    //    Return() opcode 10 is gated on Ep08/hasFragments.
    {
        const auto root = scratch("p25-flow-ep08");
        writeText(root + "/Data/localflags.txt", "{id: 0, name: \"LOCALWORK_NO_RESULT\"},\n{id: 1, name: \"TipsMode\"}\n");
        writeText(root + "/Data/globalflags.txt", "{id: 1, name: \"GFlag_GameClear\"},\n{id: 28, name: \"GHighestChapter\"}\n");
        writeText(root + "/Data/tips.txt", "[]");
        writeText(root + "/Data/fragmentdata.txt", "[]");
        writeCompiledExt(root, "flow", R"(
            void main() {
                int rootVar;
                rootVar = 7;
                CallSection("Loop");
                OutputLineAll(NULL,"AfterLoop",Line_Normal);
            }
            void Loop() {
                int kept;
                kept = 1;
                if (GetLocalFlag(LOCALWORK_NO_RESULT) == 0) {
                    SetLocalFlag(LOCALWORK_NO_RESULT, 1);
                    ShiftSection("Loop");
                }
                if (GetLocalFlag(LOCALWORK_NO_RESULT) == 1) {
                    SetLocalFlag(LOCALWORK_NO_RESULT, 2);
                    CallScript("sub");
                }
                OutputLineAll(NULL,"BackFromSub",Line_Normal);
            }
            void Title() { OutputLineAll(NULL,"AtTitle",Line_Normal); }
        )");
        writeCompiledExt(root, "sub", R"(void main() {
            int inner;
            inner = 99;
            SetGlobalFlag(GFlag_GameClear, 1);
            Return();
            OutputLineAll(NULL,"Unreachable",Line_Normal);
        })");
        writeCompiledExt(root, "jump", R"(void main() { JumpScriptSection("flow", "Title"); })");
        Game g(root, root + "/save", std::make_unique<TrackedAudio>());
        g.speedOverride = 100;
        std::string err;
        CHECK(g.startCompiled(extendedOpcodes(), false, std::string(chapterProfileFor(8)->dataId), err));
        g.update(0);
        // ShiftSection kept stack depth 1 and kept inner variable "kept".
        CHECK(g.waitingForClick() && g.text.en == "BackFromSub");
        CHECK(g.stack().size() == 1);
        CHECK(g.vars.has("kept") && !g.vars.has("inner"));
        // GFlag_GameClear flushed global.json immediately.
        const std::string globalPath = root + "/save/global.json";
        CHECK(fs::exists(fs::u8path(globalPath)) && !g.globalsDirty());
        CHECK(Json::parse(readText(globalPath))["flags"]["1"].integer() == 1);

        // JumpScriptSection clears stack, drops scope > 0, and flushes dirty globals.
        g.flags.setGlobal("GHighestChapter", 28);
        CHECK(g.globalsDirty());
        g.callScript("jump", "main");
        g.click();
        CHECK(g.stack().empty() && !g.vars.has("kept") && g.vars.has("rootVar"));
        CHECK(g.text.en == "AtTitle" && !g.globalsDirty());
        CHECK(Json::parse(readText(globalPath))["flags"]["28"].integer() == 28);
    }

    // 3. Return() opcode 10 is a no-op on Ep04-07.
    {
        const auto root = scratch("p25-return-ep07");
        writeCompiledExt(root, "init", R"(void main() { CallScript("sub"); })");
        writeCompiledExt(root, "sub", R"(void main() {
            Return();
            OutputLineAll(NULL,"Continued",Line_Normal);
        })");
        Game g(root, root + "/save", std::make_unique<TrackedAudio>());
        std::string err;
        CHECK(g.startCompiled(extendedOpcodes(), true, std::string(chapterProfileFor(7)->dataId), err));
        g.update(0);
        CHECK(g.waitingForClick() && g.text.en == "Continued");
    }
}

void testEp08FragmentsAndCrossChapterSave() {
    const auto root = scratch("p25-ep08-fragments");
    writeText(root + "/Data/localflags.txt",
        "{id: 0, name: \"LOCALWORK_NO_RESULT\"},\n"
        "{id: 1, name: \"TipsMode\"},\n"
        "{id: 54, name: \"LFragmentLoop\"},\n"
        "{id: 55, name: \"LFragmentMiss\"},\n"
        "{id: 56, name: \"LFragmentPage\"},\n"
        "{id: 58, name: \"LFragmentRead\"},\n"
        "{id: 60, name: \"FragmentStatus01\"},\n"
        "{id: 61, name: \"FragmentStatus02\"},\n"
        "{id: 110, name: \"FragmentStatus51\"},\n"
        "{id: 111, name: \"FragmentStatus52\"},\n"
        "{id: 120, name: \"FragmentRead01\"},\n"
        "{id: 121, name: \"FragmentRead02\"},\n"
        "{id: 170, name: \"FragmentRead51\"},\n"
        "{id: 171, name: \"FragmentRead52\"}\n");
    writeText(root + "/Data/globalflags.txt",
        "{id: 1, name: \"GFlag_GameClear\"},\n"
        "{id: 28, name: \"GHighestChapter\"}\n");
    writeText(root + "/Data/tips.txt", R"([{"Id":51,"Script":"_mats_tips_01","Title":"Tip51","TitleJp":"T51"}])");
    writeText(root + "/Data/fragmentdata.txt", R"([
        {"Id":1,"Script":"_kakera01","Title":"F1","Description":"D1","TitleJp":"J1","DescriptionJp":"JD1","Prereqs":[2]},
        {"Id":2,"Script":"_kakera02","Title":"F2","Description":"D2","TitleJp":"J2","DescriptionJp":"JD2","Prereqs":[]},
        {"Id":51,"Script":"_kakera51","Title":"F51","Description":"D51","TitleJp":"J51","DescriptionJp":"JD51","Prereqs":[1]},
        {"Id":52,"Script":"_kakera52","Title":"F52","Description":"D52","TitleJp":"J52","DescriptionJp":"JD52","Prereqs":[51]}
    ])");
    writeCompiledExt(root, "flow", R"(
        void main() {
            SavePoint("カケラ紡ぎをする", "编织碎片");
            FragmentViewChapterScreen();
            if (GetLocalFlag(TipsMode) == 1) {
                PlayBGM(0, "bgm0", 128, 0);
                PlayBGM(1, "bgm1", 128, 0);
                PlaySE(0, "se0", 128, 0);
                FragmentListScreen();
                ShiftSection("main");
            }
            TitleScreen();
        }
    )");
    writeCompiledExt(root, "_kakera01", R"(void main() { OutputLineAll(NULL,"ReadF1",Line_Normal); })");
    writeCompiledExt(root, "_kakera02", R"(void main() { OutputLineAll(NULL,"ReadF2",Line_Normal); })");
    writeCompiledExt(root, "_kakera51", R"(void main() { OutputLineAll(NULL,"ReadF51",Line_Normal); })");
    writeCompiledExt(root, "_kakera52", R"(void main() { OutputLineAll(NULL,"ReadF52",Line_Normal); })");
    writeCompiledExt(root, "kakera_miss", R"(void main() { OutputLineAll(NULL,"Missed",Line_Normal); })");
    writeCompiledExt(root, "_mats_tips_01", R"(void main() { OutputLineAll(NULL,"Tip51",Line_Normal); })");

    auto audioPtr = std::make_unique<TrackedAudio>();
    auto* audio = audioPtr.get();
    Game g(root, root + "/save", std::move(audioPtr));
    g.speedOverride = 100;
    g.assets.media = [](const std::string& p) { return "ok:" + p; };
    std::string err;
    CHECK(g.startCompiled(extendedOpcodes(), false, std::string(chapterProfileFor(8)->dataId), err));
    g.update(0);
    CHECK(g.ui().kind == UiRequest::ChapterScreen && g.ui().arg == 1);
    CHECK(g.canSave());
    // Choose Fragments button (result=1) -> TipsMode=1 -> FragmentListScreen.
    g.uiDone(1);
    CHECK(g.flags.getLocal("TipsMode") == 1);
    CHECK(g.ui().kind == UiRequest::Fragments);
    // BGM1 & SE0 faded, BGM0 untouched!
    CHECK(audio->playing(0) && !audio->playing(1) && !audio->playing(kSeBase + 0));
    CHECK(!g.savingEnabled);
    // ID 1 and 2 visible; 51 and 52 hidden.
    CHECK(g.fragmentVisible(1) && g.fragmentVisible(2) && !g.fragmentVisible(51) && !g.fragmentVisible(52));
    // Picking ID 1 without prereq 2 -> FragmentStatus01=2, calls kakera_miss, badge Broken.
    g.setFragmentPage(3);
    g.uiDone(1);
    CHECK(g.text.en == "Missed" && g.flags.getLocal("FragmentStatus01") == 2);
    CHECK(g.fragmentBadge(1) == FragmentBadge::Broken && g.flags.getLocal("LFragmentRead") == 0);
    g.click(); // returns from kakera_miss -> ShiftSection("main") -> FragmentViewChapterScreen
    CHECK(g.ui().kind == UiRequest::ChapterScreen && g.flags.getLocal("LFragmentPage") == 3);
    g.uiDone(1);
    CHECK(g.ui().kind == UiRequest::Fragments);
    // Pick ID 2 (no prereqs) -> LFragmentRead=1, FragmentRead02=1, FragmentStatus02=1.
    g.uiDone(2);
    CHECK(g.text.en == "ReadF2" && g.flags.getLocal("LFragmentRead") == 1);
    CHECK(g.flags.getLocal("FragmentRead02") == 1 && g.flags.getLocal("FragmentStatus02") == 1);
    // Now ID 1 prereqs are met -> badge is BrokenButFixable!
    CHECK(g.fragmentBadge(1) == FragmentBadge::BrokenButFixable);
    g.click();
    g.uiDone(1);
    // Read ID 1 -> Viewed, LFragmentRead=2, unlocks ID 51.
    g.uiDone(1);
    CHECK(g.text.en == "ReadF1" && g.flags.getLocal("LFragmentRead") == 2);
    CHECK(g.fragmentBadge(1) == FragmentBadge::Viewed && g.fragmentVisible(51));
    // Re-read ID 1 -> LFragmentRead stays 2!
    g.click();
    g.uiDone(1);
    g.uiDone(1);
    CHECK(g.flags.getLocal("LFragmentRead") == 2);
    // Unlock and verify ID 52 requires GFlag_GameClear && LFragmentMiss==0 && prereqsOk.
    g.click();
    g.uiDone(1);
    g.uiDone(51);
    CHECK(g.text.en == "ReadF51" && g.flags.getLocal("FragmentRead51") == 1);
    CHECK(!g.fragmentVisible(52)); // not cleared yet
    g.flags.setGlobal("GFlag_GameClear", 1);
    CHECK(g.fragmentVisible(52));
    g.flags.setLocal("LFragmentMiss", 1);
    CHECK(!g.fragmentVisible(52));
    g.flags.setLocal("LFragmentMiss", 0);
    CHECK(g.fragmentVisible(52));
    // Close FragmentListScreen with -1 -> TipsMode=0, savingEnabled=true, page preserved.
    g.click();
    g.uiDone(1);
    g.uiDone(-1);
    CHECK(g.flags.getLocal("TipsMode") == 0 && g.savingEnabled && g.flags.getLocal("LFragmentPage") == 3);
    // Save at FragmentViewChapterScreen and reload into Ep08 vs reject in Ep01.
    CHECK(g.ui().kind == UiRequest::ChapterScreen && g.save("01"));
    CHECK(g.load("01"));
    CHECK(g.flags.getLocal("FragmentRead51") == 1 && g.flags.getLocal("LFragmentRead") == 3);
    CHECK(g.flags.getLocal("LFragmentPage") == 3);
    // Ep01 refuses Ep08 save!
    Game ep1(root, root + "/save", std::make_unique<TrackedAudio>());
    CHECK(ep1.startCompiled(extendedOpcodes(), true, std::string(chapterProfileFor(1)->dataId), err));
    CHECK(!ep1.load("01"));
}

void testPlaySe0VsVoice8Universal() {
    const auto root = scratch("p25-se0-voice8");
    writeCompiledExt(root, "init", R"(void main() {
        PlayVoice(8, "v8", 128);
        PlaySE(0, "se0", 128, 0);
        PlayVoice(1, "v1", 128);
        OutputLineAll(NULL, "Line", Line_Normal);
    })");
    auto audioPtr = std::make_unique<TrackedAudio>();
    auto* audio = audioPtr.get();
    Game g(root, root + "/save", std::move(audioPtr));
    g.speedOverride = 100;
    g.assets.media = [](const std::string& p) { return "ok:" + p; };
    std::string err;
    CHECK(g.startCompiled(extendedOpcodes(), true, std::string(chapterProfileFor(6)->dataId), err));
    g.update(0);
    // PlaySE(0) owns slot 14; subsequent PlayVoice(1) batch cleanup must NOT stop slot 14!
    CHECK(audio->slots[kVoiceAliasSlot].path == "ok:SE/se0.ogg" && audio->playing(kVoiceAliasSlot));
    CHECK(audio->slots[kVoiceBase + 1].path == "ok:voice/v1.ogg" && audio->playing(kVoiceBase + 1));
    g.flags.setGlobal("GCutVoiceOnClick", 1);
    g.click();
    // GCutVoiceOnClick stops v1, NOT SE0!
    CHECK(!audio->playing(kVoiceBase + 1) && audio->playing(kVoiceAliasSlot));
}

} // namespace

TEST_MAIN
    testChapterProfiles();
    testVariantSaveIdentity();
    testStrictFlagParserAndIsolation();
    testTipsArcRangeAndPrecedence();
    testEp04ChapterJump();
    testNewOpcodesAndControlFlow();
    testEp08FragmentsAndCrossChapterSave();
    testPlaySe0VsVoice8Universal();
    std::printf("%d P2.5 chapters core checks, %d failures\n", checks, failures);
    return failures != 0;
}
