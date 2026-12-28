#include "game.h"
#include "chapter_profile.h"
#include "fixture.h"
#include <algorithm>
#include <iostream>
#include <fstream>
#include <sstream>
#include <cstdint>
#include <map>
#include <optional>
#include <set>
#include <vector>
#include "profiles.h"
using namespace mg;

// Stable event fingerprints, not a substitute for a cryptographic data identity.
static std::string tag(const std::string& s) {
    uint64_t v = 14695981039346656037ull;
    for (unsigned char c : s) v = (v ^ c) * 1099511628211ull;
    return fmt("%016llx", static_cast<unsigned long long>(v));
}
static void emit(const std::string& type, const std::string& detail) {
    std::cout << type << '\t' << detail << '\n';
}
static std::string position(Game& g, const Frame& f, int d) {
    auto& file = g.scripts().at(f.file);
    int best = -1;
    std::string block;
    for (auto& [key, pc] : file.blocks) if (pc <= f.pc && pc > best) { best = pc; block = key; }
    int offset = f.pc < (int)file.code.size() ? file.code[f.pc].offset : -1;
    return fmt("%s/%s:%d:%d:%d", f.file.c_str(), block.c_str(), offset, f.pc, d);
}
static void countCalls(const Expr& e, std::map<std::string,int>& counts) {
    if (e.kind == Expr::Call) ++counts[e.name];
    for (auto& a : e.args) countCalls(a, counts);
}
static int audit(Game& g) {
    std::map<std::string,int> counts;
    for (auto& [file, code] : g.scripts()) {
        for (auto& i : code.code) {
            countCalls(i.expr, counts);
            countCalls(i.target, counts);
            if (i.kind == Instr::Call && (i.expr.name == "OutputLine" || i.expr.name == "ModCallScriptSection" || i.expr.name == "ModPlayVoiceLS" || i.expr.name == "ModPlayBGM" || i.expr.name == "OutputLineAll")) {
                std::string args;
                for (auto& a : i.expr.args) args += " " + (a.kind == Expr::Str ? tag(a.name) : "-");
                emit("op", file + fmt(" %d %d %d ", i.offset, i.endOffset, i.expr.line) + i.expr.name + args);
            }
        }
    }
    for (auto& [key, n] : counts) emit("count", key + " " + std::to_string(n));
    return 0;
}
static int play(Game& g, int level, const std::string& mode) {
    bool saved = false, reached = false;
    int after = 0, uiCount = 0;
    std::string spoken, audio, image;
    g.trackAssets = true;
    g.onAudio = [&](int slot, const std::string& name, const std::string& path) {
        audio += fmt(" %d:%s:%d", slot, name.c_str(), !path.empty());
    };
    g.onImage = [&](const std::string& name) { image += " " + name; };
    g.onTextLine = [&](const std::string& text) { spoken = text; };
    g.onStep = [&](const Frame& from, const Instr& i, int depth) {
        auto here = position(g, from, depth);
        auto dest = position(g, g.current(), (int)g.stack().size());
        if (from.file == "onik_004" && i.offset == 26330) reached = true;
        if (!audio.empty()) { emit("audio", here + audio); audio.clear(); }
        if (!image.empty()) { emit("image", here + image); image.clear(); }
        if (!spoken.empty()) {
            emit("text", here + fmt(" %d %d %d %d ",g.english(),g.text.lastMode(),(int)g.waitState(),visibleLength(spoken)) + tag(spoken));
            spoken.clear();
            if (saved) ++after;
        }
        if (i.kind == Instr::If && from.file == "onik_004" && i.offset >= 26330 && i.offset <= 26422)
            emit("if", here + " GCensor=" + std::to_string(g.flags.getGlobal("GCensor")) + " " + dest);
        if (i.kind == Instr::Call && i.expr.name == "ClearMessage") emit("clear", here);
        if (from.file != g.current().file || depth != (int)g.stack().size())
            emit(i.kind == Instr::Return ? "return" : "enter", here + " " + dest);
    };
    auto state = [&]() {
        emit("state", position(g, g.current(), (int)g.stack().size()) + " " + tag(g.text.en) + " " + tag(g.stateDigestInput()) + " " + std::to_string(g.flags.getGlobal("GCensor")) + " " + std::to_string((int)g.waitState()));
    };
    if (mode == "load") {
        if (!g.load("probe")) return 4;
        audio.clear();  // the resumed music is not a new script instruction
        reached = saved = true;
        state();
    } else emit("start", position(g, g.current(), 0));
    for (int tick = 0; tick < 500000 && !g.ended(); ++tick) {
        if (!g.errors.empty()) break;
        if (g.waitState() == Wait::Ui) {
            int kind = g.ui().kind;
            if (kind == UiRequest::Title) {
                g.flags.setGlobal("GCensor",level);
                g.flags.setGlobal("GLanguage",1);
            }
            int choice = kind == UiRequest::LanguagePrompt || kind == UiRequest::ChapterPreview ? 1 :
                kind == UiRequest::Tips || kind == UiRequest::Extras ? -1 : 0;
            emit("ui", fmt("%d %d", kind, choice));
            if (++uiCount > 100) break;
            g.uiDone(choice);
        } else if (g.waitingForClick() && !g.text.typing(g.now())) {
            if (reached && !saved && g.current().file.find("zonik_004_") == 0 && g.canSave()) {
                if (!g.saveAtClick("probe")) return 5;
                saved = true;
                state();
            }
            if (saved && after >= 40) {
                state();
                for (auto& key : g.unknownCommands) emit("unknown", key);
                emit("done", std::to_string(after));
                return g.errors.empty() ? 0 : 6;
            }
            g.click();
        } else g.update(50);
    }
    emit("stopped", position(g,g.current(),(int)g.stack().size()) + fmt(" wait=%d reached=%d saved=%d",(int)g.waitState(), reached, saved));
    return 7;
}
static int finishChapter(Game& g, int level) {
    std::set<std::string> visited;
    int texts = 0, voice = 0, unresolved = 0, empty = 0, menus = 0;
    g.trackAssets = true;
    g.onTextLine = [&](const std::string&) { ++texts; };
    g.onAudio = [&](int s, const std::string& name, const std::string& path) {
        if (s >= kVoiceBase && s < kSeBase) {
            ++voice;
            if (name.empty()) ++empty;
            else if (path.empty()) { ++unresolved; emit("missingVoice", name); }
        }
    };
    g.onStep = [&](const Frame& f, const Instr&, int) { if (visited.insert(f.file).second) emit("visit",f.file); };
    for (int tick=0; tick<3000000 && !g.ended() && g.errors.empty(); ++tick) {
        if (g.waitState() == Wait::Ui) {
            const auto kind = g.ui().kind;
            if (++menus > 500) break;
            if (kind == UiRequest::Title) {
                if (g.flags.getGlobal("GFlag_GameClear") == 1) {
                    for (auto& name : g.unknownCommands) emit("unknown",name);
                    for (auto& name : g.assets.missing) emit("missingAsset",name);
                    emit("clear",fmt("%lld %d %d %d %d %d %d",g.instructionsRun,texts,voice,empty,unresolved,(int)visited.size(),(int)g.unknownCommands.size()));
                    return g.unknownCommands.empty() ? 0 : 6;
                }
                g.flags.setGlobal("GLanguage",1);
                g.flags.setGlobal("GCensor",level);
            }
            int result = kind == UiRequest::ChapterPreview || kind == UiRequest::LanguagePrompt ? 1 :
                         kind == UiRequest::Tips || kind == UiRequest::Extras ? -1 : 0;
            emit("ui",fmt("%d %d",kind,result));
            g.uiDone(result);
        } else if (g.waitingForClick() && !g.text.typing(g.now())) g.click();
        else g.update(50);
    }
    emit("stopped",position(g,g.current(),(int)g.stack().size()));
    return 7;
}
// Isolated, version-pinned instruction windows. No implication of a normal chapter start.
static int slice(Game& g, int chapter, int level) {
    const std::string stem = chapter == 6 ? "_tsum_008" : chapter == 7 ? "flow" : "_mats_022";
    const int start = chapter == 6 ? 116309 : chapter == 7 ? 6260 : 341901;
    const auto& code = g.scripts().at(stem).code;
    auto first = std::find_if(code.begin(),code.end(),[&](auto& i){ return i.offset == start; });
    if (first == code.end()) return 2;
    // Replay just the content registration commands from this chapter's init.mg.
    for (const auto& i : g.scripts().at("init").code) {
        if (i.kind != Instr::Call) continue;
        const auto& n = i.expr.name;
        if (n == "ModAddBGMset" || n == "ModAddSEset" || n == "ModAddArtset" || n == "ModAddAudioset")
            g.eval(i.expr);
    }
    emit("registered",g.bgmFolders() + " " + g.seFolders());
    g.current() = {stem, (int)(first-code.begin())};
    g.flags.setGlobal("GCensor",level);
    g.flags.setGlobal("GAltBGMflowMaxNum",1);
    g.flags.setGlobal("GAltBGMflow",level-3);
    g.flags.setGlobal("GLanguage",1);
    g.flags.setGlobal("GADVMode",1);
    g.trackAssets = true;
    bool called = false, returned = false, done = false;
    int texts = 0;
    g.onTextLine = [&](const std::string& text) {
        emit("line",g.current().file + " " + std::to_string(visibleLength(text)) + " " + tag(text));
        ++texts;
    };
    g.onAudio = [&](int s,const std::string& name,const std::string& path) {
        emit("audio",std::to_string(s) + " " + name + (path.empty() ? " missing" : " found"));
    };
    g.onStep = [&](const Frame& from,const Instr& i,int depth) {
        if (i.kind==Instr::Call && (i.expr.name=="ModCallScriptSection" || i.expr.name=="CallScript")) {
            emit("enter",position(g,from,depth) + " " + position(g,g.current(),(int)g.stack().size()));
            called=true;
        }
        if (called && i.kind==Instr::Return && g.current().file==stem) {
            emit("return",position(g,from,depth) + " " + position(g,g.current(),(int)g.stack().size()));
            returned=true;
            if (chapter==7) done=true;
        }
        if (returned && from.file==stem && i.kind==Instr::Call && i.expr.name=="OutputLine") {
            emit("after",position(g,from,depth)); done=true;
        }
        if (done) g.quit();
    };
    for (int tick=0;tick<15000 && !g.ended();++tick) {
        if (g.waitingForClick() && !g.text.typing(g.now())) g.click();
        else if (g.waitState()==Wait::Ui) g.uiDone(0);
        else g.update(50);
    }
    for (auto& cmd:g.unknownCommands) emit("unknown",cmd);
    if (chapter==6) for (auto& [key,slots] : g.music) for (auto& [slot,t] : slots)
        emit("track",std::to_string(key) + " " + std::to_string(slot) + " " + t.name);
    emit("end",position(g,g.current(),(int)g.stack().size()) + " texts=" + std::to_string(texts));
    return done && g.errors.empty() ? 0 : 7;
}
struct ChapterOpts {
    int chapter = 0;
    std::string mode;
    std::string data;
    std::string saveDir;
    std::optional<std::string> dataId;
    bool chineseSet = false;
    bool chinese = true;
    int level = 0;
    int selectIndex = 0;
    std::string saveSlot = "probe";
    std::string checkpointScript;
    int checkpointAfterTexts = 20;
    int afterTexts = 40;
    int maxTicks = 3500000;
    bool hasSeed = false;
    uint32_t seed = 0;
    std::string script;
    std::string block = "main";
    bool wrapCaller = false;
    bool trackAssets = true;
    bool fastTyping = false;
};

static bool parseChapterArgs(int argc, char** argv, ChapterOpts& o, std::string& err) {
    auto next = [&](int& i) -> const char* {
        if (i + 1 >= argc) { err = std::string("missing value for ") + argv[i]; return nullptr; }
        return argv[++i];
    };
    for (int i = 1; i < argc; ++i) {
        std::string k = argv[i];
        const char* v = nullptr;
        if (k == "--chapter") { if (!(v = next(i))) return false; o.chapter = std::stoi(v); }
        else if (k == "--mode") { if (!(v = next(i))) return false; o.mode = v; }
        else if (k == "--data") { if (!(v = next(i))) return false; o.data = v; }
        else if (k == "--save-dir") { if (!(v = next(i))) return false; o.saveDir = v; }
        else if (k == "--data-id") { if (!(v = next(i))) return false; o.dataId = v; }
        else if (k == "--chinese") { if (!(v = next(i))) return false; o.chineseSet = true; o.chinese = std::stoi(v) != 0; }
        else if (k == "--level") { if (!(v = next(i))) return false; o.level = std::stoi(v); }
        else if (k == "--select-index") { if (!(v = next(i))) return false; o.selectIndex = std::stoi(v); }
        else if (k == "--save-slot") { if (!(v = next(i))) return false; o.saveSlot = v; }
        else if (k == "--checkpoint-script") { if (!(v = next(i))) return false; o.checkpointScript = lower(v); }
        else if (k == "--checkpoint-after-texts") { if (!(v = next(i))) return false; o.checkpointAfterTexts = std::stoi(v); }
        else if (k == "--after-texts") { if (!(v = next(i))) return false; o.afterTexts = std::stoi(v); }
        else if (k == "--max-ticks") { if (!(v = next(i))) return false; o.maxTicks = std::stoi(v); }
        else if (k == "--seed") { if (!(v = next(i))) return false; o.hasSeed = true; o.seed = static_cast<uint32_t>(std::stoul(v)); }
        else if (k == "--script") { if (!(v = next(i))) return false; o.script = lower(v); }
        else if (k == "--block") { if (!(v = next(i))) return false; o.block = v; }
        else if (k == "--wrap-caller") { if (!(v = next(i))) return false; o.wrapCaller = std::stoi(v) != 0; }
        else if (k == "--track-assets") { if (!(v = next(i))) return false; o.trackAssets = std::stoi(v) != 0; }
        else if (k == "--fast-typing") { if (!(v = next(i))) return false; o.fastTyping = std::stoi(v) != 0; }
        else { err = "unknown option: " + k; return false; }
    }
    if (o.chapter < 1 || o.chapter > 8 || o.mode.empty() || o.data.empty() || o.saveDir.empty()) {
        err = "required: --chapter 1..8 --mode ... --data ... --save-dir ...";
        return false;
    }
    return true;
}

static bool exprArgIntNoSideEffect(const Game& g, const std::vector<Expr>& args, size_t idx, int& out) {
    if (idx >= args.size()) return false;
    const Expr& e = args[idx];
    if (e.kind == Expr::Int) { out = e.ival; return true; }
    if (e.kind == Expr::Var && e.args.empty()) {
        if (const Variable* v = const_cast<Game&>(g).vars.get(e.name)) {
            if (!v->isString && !v->ints.empty()) { out = v->ints[0]; return true; }
        } else if (g.flags.known(e.name)) {
            out = g.flags.peekLocal(e.name);
            return true;
        }
    }
    return false;
}

static void recordExprCalls(const Expr& e, std::map<std::string, int>& hits) {
    if (e.kind == Expr::Call) ++hits[e.name];
    for (const auto& a : e.args) recordExprCalls(a, hits);
}

static void replayInitRegistrations(Game& g) {
    auto it = g.scripts().find("init");
    if (it == g.scripts().end()) return;
    for (const auto& i : it->second.code) {
        if (i.kind != Instr::Call) continue;
        const auto& n = i.expr.name;
        if (n == "ModAddBGMset" || n == "ModAddSEset" || n == "ModAddArtset" ||
            n == "ModAddAudioset" || n == "ModClearArtsets")
            g.eval(i.expr);
    }
}

struct AudioEvt {
    int slot = -1;
    std::string name;
    bool found = false;
};

struct ChapterMetrics {
    std::set<std::string> visited;
    std::map<std::string, int> opcodeHits;
    std::vector<AudioEvt> pendingAudio;
    std::vector<std::string> missingVoices;
    std::vector<std::string> selectEvents;
    int pages = 0;
    int clearMessages = 0;
    int texts = 0;
    int voices = 0;
    int emptyVoices = 0;
    int unresolvedNonemptyVoices = 0;
    int playSE0Count = 0;
    int playSE5Count = 0;
    int se0Slot14Audio = 0;
    int voiceCh8Calls = 0;
    int voiceCh8Slot14Audio = 0;
    int voiceCh9Calls = 0;
    int fadeOutBgm1000Calls = 0;
    int fadeOutBgmOorCalls = 0;
    int tipsScreenVisits = 0;
    int chapterScreenVisits = 0;
    int fragmentScreenVisits = 0;
    int selectCount = 0;
    int randomCalls = 0;
    int shiftSectionCalls = 0;
    int jumpScriptSectionCalls = 0;
    int returnOp10Calls = 0;
    int drawFragmentCalls = 0;
    int stopFragmentCalls = 0;
    bool sawMessageColor = false;
    bool sawWindowBg = false;
    bool sawActiveFragment = false;
    std::string lastRandomResult;
    std::vector<int> randomSamples;

    void inspectStep(const Game& g, const Instr& i) {
        recordExprCalls(i.expr, opcodeHits);
        recordExprCalls(i.target, opcodeHits);
        const std::string cmd = i.kind == Instr::Call ? i.expr.name : std::string();
        if (cmd == "ClearMessage") ++clearMessages;
        if (cmd == "ShiftSection") ++shiftSectionCalls;
        if (cmd == "JumpScriptSection") ++jumpScriptSectionCalls;
        if (cmd == "Return") ++returnOp10Calls;
        if (cmd == "DrawFragment") ++drawFragmentCalls;
        if (cmd == "StopFragment") ++stopFragmentCalls;
        if (cmd == "PlaySE") {
            int ch = -999;
            if (exprArgIntNoSideEffect(g, i.expr.args, 0, ch)) {
                if (ch == 0) ++playSE0Count;
                if (ch == 5) ++playSE5Count;
            }
            for (const auto& a : pendingAudio) {
                if (a.slot == kSeBase + 0) ++se0Slot14Audio;
            }
        } else if (cmd == "PlayVoice" || cmd == "ModPlayVoiceLS") {
            int ch = -999;
            if (exprArgIntNoSideEffect(g, i.expr.args, 0, ch)) {
                if (ch == 8) ++voiceCh8Calls;
                if (ch == 9) ++voiceCh9Calls;
            }
            for (const auto& a : pendingAudio) {
                if (a.slot >= kVoiceBase && a.slot <= kVoiceAliasSlot) {
                    ++voices;
                    if (a.name.empty()) ++emptyVoices;
                    else if (!a.found) { ++unresolvedNonemptyVoices; missingVoices.push_back(a.name); }
                    if (a.slot == kVoiceBase + 8) ++voiceCh8Slot14Audio;
                }
            }
        } else if (cmd == "FadeOutBGM") {
            int slot = -999;
            if (exprArgIntNoSideEffect(g, i.expr.args, 0, slot)) {
                if (slot == 1000) ++fadeOutBgm1000Calls;
                if (slot < 0 || slot >= kBgmCount) ++fadeOutBgmOorCalls;
            }
        }
        // Check GetRandomNumber inside Assign RHS (or Call).
        const Expr* randCall = nullptr;
        if (i.kind == Instr::Assign && i.expr.kind == Expr::Call && i.expr.name == "GetRandomNumber")
            randCall = &i.expr;
        else if (i.kind == Instr::Call && i.expr.name == "GetRandomNumber")
            randCall = &i.expr;
        if (randCall) {
            ++randomCalls;
            if (i.kind == Instr::Assign && i.target.kind == Expr::Var) {
                if (const Variable* v = const_cast<Game&>(g).vars.get(i.target.name)) {
                    if (!v->isString && !v->ints.empty()) randomSamples.push_back(v->ints[0]);
                }
            }
        }
        if (g.messageColor.enabled) sawMessageColor = true;
        if (!g.windowBg.empty()) sawWindowBg = true;
        if (g.activeFragment.active) sawActiveFragment = true;
        pendingAudio.clear();
    }

    void emitSummary(Game& g, const std::string& status) const {
        for (const auto& s : visited) emit("visit", s);
        for (const auto& u : g.unknownCommands) emit("unknown", u);
        for (const auto& mv : missingVoices) emit("missingVoice", mv);
        static const char* kTrackedOps[] = {
            "ActivateScreenEffectForcedly", "SetValidityOfLoading", "DisplayWindow", "Update",
            "SetColorOfMessage", "GetRandomNumber", "ChangeBustshot", "DrawSpriteFixedSize",
            "SetWindowBackground", "ShiftSection", "JumpScriptSection", "Return",
            "DrawFragment", "StopFragment", "FragmentViewChapterScreen", "FragmentListScreen",
            "PlaySE", "PlayVoice", "ModPlayVoiceLS", "FadeOutBGM", "Select"
        };
        for (const char* op : kTrackedOps) {
            auto it = opcodeHits.find(op);
            if (it != opcodeHits.end()) emit("opHit", std::string(op) + " " + std::to_string(it->second));
        }
        for (const auto& se : selectEvents) emit("select", se);
        for (int rv : randomSamples) emit("randSample", std::to_string(rv));
        emit("metrics",
             fmt("status=%s instructions=%lld scriptsVisited=%d pages=%d clearMessages=%d texts=%d "
                 "voices=%d emptyVoices=%d unresolvedNonemptyVoices=%d unknownCommands=%d "
                 "playSE0=%d se0Slot14=%d playSE5=%d voiceCh8=%d voiceCh8Slot14=%d voiceCh9Calls=%d "
                 "fadeOutBgm1000Calls=%d fadeOutBgmOorCalls=%d tipsCount=%d chapterJumpCount=%d "
                 "fragmentCount=%d selectCount=%d tipsVisits=%d chapterVisits=%d fragmentVisits=%d "
                 "randomCalls=%d shiftSection=%d jumpScriptSection=%d returnOp10=%d "
                 "drawFragment=%d stopFragment=%d sawMessageColor=%d sawWindowBg=%d sawActiveFragment=%d "
                 "highestChapterId=%d highestChapterVal=%d gameClear=%d missingAssets=%d errors=%d",
                 status.c_str(), g.instructionsRun, (int)visited.size(), pages, clearMessages, texts,
                 voices, emptyVoices, unresolvedNonemptyVoices, (int)g.unknownCommands.size(),
                 playSE0Count, se0Slot14Audio, playSE5Count, voiceCh8Calls, voiceCh8Slot14Audio, voiceCh9Calls,
                 fadeOutBgm1000Calls, fadeOutBgmOorCalls, (int)g.tips.size(), (int)g.chapterBlocks.size(),
                 (int)g.fragments().size(), selectCount, tipsScreenVisits, chapterScreenVisits, fragmentScreenVisits,
                 randomCalls, shiftSectionCalls, jumpScriptSectionCalls, returnOp10Calls,
                 drawFragmentCalls, stopFragmentCalls, (int)sawMessageColor, (int)sawWindowBg, (int)sawActiveFragment,
                 g.flags.id("GHighestChapter"), g.flags.getGlobal("GHighestChapter"),
                 g.flags.getGlobal("GFlag_GameClear"), (int)g.assets.missing.size(), (int)g.errors.size()));
    }
};

static int runChapterFull(Game& g, const ChapterOpts& opts) {
    ChapterMetrics m;
    std::string spoken;
    g.trackAssets = opts.trackAssets;
    g.onTextLine = [&](const std::string& t) { ++m.texts; spoken = t; };
    g.onAudio = [&](int s, const std::string& name, const std::string& path) {
        m.pendingAudio.push_back({s, name, !path.empty()});
    };
    g.onStep = [&](const Frame& f, const Instr& i, int) {
        m.visited.insert(f.file);
        m.inspectStep(g, i);
        spoken.clear();
    };
    int menus = 0, titles = 0;
    bool fragmentsExhausted = false, reread50 = false;
    std::string status = "max_ticks";
    for (int tick = 0; tick < opts.maxTicks && !g.ended() && g.errors.empty(); ++tick) {
        if (g.waitState() == Wait::Ui) {
            m.pendingAudio.clear();
            const auto& req = g.ui();
            const auto kind = req.kind;
            if (++menus > 1000) { status = "menu_limit"; break; }
            int result = 0;
            if (kind == UiRequest::Title) {
                ++titles;
                if (g.flags.getGlobal("GFlag_GameClear") == 1) {
                    emit("ui", fmt("%d %d", kind, -1));
                    status = "clear";
                    m.emitSummary(g, status);
                    return g.unknownCommands.empty() && g.errors.empty() ? 0 : 6;
                }
                if (titles > 2) { status = "title_reentered"; break; }
                g.flags.setGlobal("GLanguage", 1);
                g.flags.setGlobal("GCensor", opts.level);
                result = 0;
            } else if (kind == UiRequest::ChapterPreview || kind == UiRequest::LanguagePrompt) {
                result = 1;
            } else if (kind == UiRequest::Tips) {
                ++m.tipsScreenVisits;
                emit("tipsUi", fmt("arg=%d visible=%d", req.arg, (int)g.visibleTips().size()));
                result = -1;
            } else if (kind == UiRequest::Extras) {
                result = -1;
            } else if (kind == UiRequest::ChapterScreen) {
                ++m.chapterScreenVisits;
                emit("chapterUi", fmt("arg=%d", req.arg));
                result = (req.arg == 1 && !fragmentsExhausted && m.fragmentScreenVisits < 64) ? 1 : 0;
            } else if (kind == UiRequest::Fragments) {
                ++m.fragmentScreenVisits;
                const Json vis = g.visibleFragments();
                emit("fragmentUi", fmt("visible=%d", (int)vis.size()));
                result = -1;
                if (m.fragmentScreenVisits <= 64) {
                    for (const auto& item : vis.items()) {
                        if (!item["read"].boolean() && item["prereqsOk"].boolean()) {
                            result = item["id"].integer();
                            break;
                        }
                    }
                }
                if (result == -1) {
                    if (!reread50 && g.flags.peekLocal("FragmentRead51") != 0 &&
                        g.flags.peekLocal("LFragmentLoop") != 0) {
                        result = 50;
                        reread50 = true;
                    } else {
                        fragmentsExhausted = true;
                    }
                }
            } else if (kind == UiRequest::Select) {
                ++m.selectCount;
                const int n = static_cast<int>(req.choices.size());
                result = n > 0 ? std::clamp(opts.selectIndex, 0, n - 1) : 0;
                m.selectEvents.push_back(fmt("%s count=%d pick=%d", g.current().file.c_str(), n, result));
            } else if (kind == UiRequest::Movie) {
                result = 0;
            }
            emit("ui", fmt("%d %d", kind, result));
            g.uiDone(result);
        } else if (g.waitingForClick()) {
            if (opts.fastTyping && g.text.typing(g.now())) {
                g.click();
            } else if (!g.text.typing(g.now())) {
                if (!g.text.en.empty() || !g.text.jp.empty()) ++m.pages;
                g.click();
            } else {
                g.update(50);
            }
        } else {
            g.update(50);
        }
    }
    if (g.ended()) status = "ended";
    else if (!g.errors.empty()) status = "error";
    emit("stopped", position(g, g.current(), (int)g.stack().size()));
    m.emitSummary(g, status);
    return (status == "clear" || status == "ended") && g.unknownCommands.empty() && g.errors.empty() ? 0 : 7;
}

static int runChapterSaveOrLoad(Game& g, const ChapterOpts& opts, bool isLoad) {
    ChapterMetrics m;
    bool saved = false, reached = false;
    int after = 0, menus = 0, titles = 0;
    std::string spoken, audio, image;
    g.trackAssets = opts.trackAssets;
    g.onAudio = [&](int slot, const std::string& name, const std::string& path) {
        m.pendingAudio.push_back({slot, name, !path.empty()});
        audio += fmt(" %d:%s:%d", slot, name.c_str(), !path.empty());
    };
    g.onImage = [&](const std::string& name) { image += " " + name; };
    g.onTextLine = [&](const std::string& text) { ++m.texts; spoken = text; };
    g.onStep = [&](const Frame& from, const Instr& i, int depth) {
        m.visited.insert(from.file);
        m.inspectStep(g, i);
        auto here = position(g, from, depth);
        auto dest = position(g, g.current(), (int)g.stack().size());
        if (!opts.checkpointScript.empty() && from.file.find(opts.checkpointScript) != std::string::npos)
            reached = true;
        if (saved) {
            if (!audio.empty()) { emit("audio", here + audio); }
            if (!image.empty()) { emit("image", here + image); }
            if (!spoken.empty()) {
                emit("text", here + fmt(" %d %d %d %d ", g.english(), g.text.lastMode(), (int)g.waitState(), visibleLength(spoken)) + tag(spoken));
                ++after;
            }
            if (i.kind == Instr::Call && i.expr.name == "ClearMessage") emit("clear", here);
            if (from.file != g.current().file || depth != (int)g.stack().size())
                emit(i.kind == Instr::Return ? "return" : "enter", here + " " + dest);
        }
        audio.clear();
        image.clear();
        spoken.clear();
    };
    auto emitState = [&]() {
        emit("state", position(g, g.current(), (int)g.stack().size()) + " " + tag(g.text.en) + " " +
                      tag(g.stateDigestInput()) + " " + std::to_string(g.flags.getGlobal("GCensor")) + " " +
                      std::to_string((int)g.waitState()));
    };
    if (isLoad) {
        if (!g.load(opts.saveSlot)) {
            std::cerr << "load failed for slot " << opts.saveSlot << '\n';
            return 4;
        }
        audio.clear();
        image.clear();
        m.pendingAudio.clear();
        reached = saved = true;
        emitState();
    } else {
        emit("start", position(g, g.current(), 0));
    }
    for (int tick = 0; tick < opts.maxTicks && !g.ended() && g.errors.empty(); ++tick) {
        if (g.waitState() == Wait::Ui) {
            m.pendingAudio.clear();
            audio.clear();
            image.clear();
            const auto& req = g.ui();
            const int kind = req.kind;
            if (++menus > 500) break;
            int result = 0;
            if (kind == UiRequest::Title) {
                ++titles;
                if (titles > 2) break;
                g.flags.setGlobal("GCensor", opts.level);
                g.flags.setGlobal("GLanguage", 1);
                result = 0;
            } else if (kind == UiRequest::LanguagePrompt || kind == UiRequest::ChapterPreview) {
                result = 1;
            } else if (kind == UiRequest::Tips || kind == UiRequest::Extras || kind == UiRequest::Fragments) {
                result = -1;
            } else if (kind == UiRequest::Select) {
                const int n = static_cast<int>(req.choices.size());
                result = n > 0 ? std::clamp(opts.selectIndex, 0, n - 1) : 0;
            }
            if (saved) emit("ui", fmt("%d %d", kind, result));
            g.uiDone(result);
        } else if (g.waitingForClick()) {
            if (opts.fastTyping && g.text.typing(g.now())) {
                g.click();
            } else if (!g.text.typing(g.now())) {
                bool readyForCheckpoint = opts.checkpointScript.empty()
                    ? (m.texts >= opts.checkpointAfterTexts)
                    : (reached && g.current().file.find(opts.checkpointScript) != std::string::npos);
                if (!saved && readyForCheckpoint && g.canSave()) {
                    if (!g.saveAtClick(opts.saveSlot)) {
                        std::cerr << "saveAtClick failed for slot " << opts.saveSlot << '\n';
                        return 5;
                    }
                    saved = true;
                    audio.clear();
                    image.clear();
                    m.pendingAudio.clear();
                    emitState();
                }
                if (saved && after >= opts.afterTexts) {
                    emitState();
                    emit("done", std::to_string(after));
                    m.emitSummary(g, "ok");
                    return g.errors.empty() ? 0 : 6;
                }
                if (!g.text.en.empty() || !g.text.jp.empty()) ++m.pages;
                g.click();
            } else {
                g.update(50);
            }
        } else {
            g.update(50);
        }
    }
    emit("stopped", position(g, g.current(), (int)g.stack().size()) +
                    fmt(" wait=%d reached=%d saved=%d after=%d", (int)g.waitState(), reached, saved, after));
    m.emitSummary(g, "stopped");
    return 7;
}

static int runChapterScript(Game& g, const ChapterOpts& opts) {
    if (opts.script.empty() || !g.scripts().count(opts.script)) {
        std::cerr << "missing script: " << opts.script << '\n';
        return 2;
    }
    const auto& sf = g.scripts().at(opts.script);
    auto bit = sf.blocks.find(opts.block);
    if (bit == sf.blocks.end()) {
        std::cerr << "missing block: " << opts.script << "/" << opts.block << '\n';
        return 2;
    }
    replayInitRegistrations(g);
    g.flags.setGlobal("GCensor", opts.level);
    g.flags.setGlobal("GLanguage", 1);
    g.flags.setGlobal("GADVMode", 1);
    g.trackAssets = opts.trackAssets;

    ChapterMetrics m;
    bool returnedToCaller = false, jumpedToFlowTitle = false;
    std::string callerFile = g.current().file;
    g.onAudio = [&](int slot, const std::string& name, const std::string& path) {
        m.pendingAudio.push_back({slot, name, !path.empty()});
    };
    g.onTextLine = [&](const std::string&) { ++m.texts; };
    g.onStep = [&](const Frame& from, const Instr& i, int depth) {
        m.visited.insert(from.file);
        m.inspectStep(g, i);
        if (i.kind == Instr::Call && i.expr.name == "JumpScriptSection" &&
            g.current().file == "flow" && g.stack().empty()) {
            jumpedToFlowTitle = true;
            g.quit();
        }
        if (opts.wrapCaller && depth >= 1 && g.stack().empty() && g.current().file == callerFile) {
            returnedToCaller = true;
            g.quit();
        }
    };

    if (opts.wrapCaller) {
        g.callScript(opts.script, opts.block);
    } else {
        g.current() = {opts.script, bit->second};
    }

    int menus = 0;
    std::string status = "max_ticks";
    for (int tick = 0; tick < opts.maxTicks && !g.ended() && g.errors.empty(); ++tick) {
        if (g.waitState() == Wait::Ui) {
            m.pendingAudio.clear();
            const auto& req = g.ui();
            if (++menus > 200) { status = "menu_limit"; break; }
            if (req.kind == UiRequest::Title) { status = "title"; break; }
            int result = req.kind == UiRequest::Tips || req.kind == UiRequest::Extras || req.kind == UiRequest::Fragments ? -1 :
                         req.kind == UiRequest::LanguagePrompt || req.kind == UiRequest::ChapterPreview ? 1 : 0;
            if (req.kind == UiRequest::Select && !req.choices.empty())
                result = std::clamp(opts.selectIndex, 0, (int)req.choices.size() - 1);
            emit("ui", fmt("%d %d", req.kind, result));
            g.uiDone(result);
        } else if (g.waitingForClick()) {
            if (opts.fastTyping && g.text.typing(g.now())) g.click();
            else if (!g.text.typing(g.now())) {
                if (!g.text.en.empty() || !g.text.jp.empty()) ++m.pages;
                g.click();
            } else g.update(50);
        } else {
            g.update(50);
        }
    }
    if (jumpedToFlowTitle) status = "jumped_flow_title";
    else if (returnedToCaller) status = "returned_to_caller";
    else if (g.ended()) status = "ended";
    else if (!g.errors.empty()) status = "error";
    emit("scriptResult", fmt("script=%s block=%s status=%s returnedToCaller=%d jumpedToFlowTitle=%d stackSize=%d endFile=%s",
                             opts.script.c_str(), opts.block.c_str(), status.c_str(),
                             (int)returnedToCaller, (int)jumpedToFlowTitle, (int)g.stack().size(),
                             g.current().file.c_str()));
    m.emitSummary(g, status);
    return g.errors.empty() ? 0 : 6;
}

static int runChapterTips(Game& g, const ChapterOpts& opts) {
    const ChapterProfile& p = g.chapterProfile();
    replayInitRegistrations(g);
    g.flags.setGlobal("GLanguage", 1);
    const int initialTips = static_cast<int>(g.tips.size());
    int visibleInitial = 0, visibleAll = 0, visibleClear = 0;
    if (p.tipsMode == TipsMode::UnlockChapter) {
        g.flags.setGlobal("GOnikakushiDay", 0);
        g.flags.setLocal("TipsMode", 0);
        visibleInitial = static_cast<int>(g.visibleTipIndices(0).size());
        g.flags.setGlobal("GOnikakushiDay", 999);
        visibleAll = static_cast<int>(g.visibleTipIndices(2).size());
        visibleClear = visibleAll;
    } else {
        g.flags.setGlobal("GTotalTips", 0);
        g.flags.setGlobal("GFlag_GameClear", 0);
        visibleInitial = static_cast<int>(g.visibleTipIndices(2).size());
        g.flags.setGlobal("GTotalTips", 999);
        visibleAll = static_cast<int>(g.visibleTipIndices(2).size());
        g.flags.setGlobal("GTotalTips", 0);
        g.flags.setGlobal("GFlag_GameClear", 1);
        visibleClear = static_cast<int>(g.visibleTipIndices(2).size());
    }
    int minTipId = 0, maxTipId = 0;
    if (!g.tips.empty()) {
        minTipId = g.tips.front().id;
        maxTipId = g.tips.back().id;
        for (const auto& t : g.tips) {
            minTipId = std::min(minTipId, t.id);
            maxTipId = std::max(maxTipId, t.id);
        }
    }
    std::string tipsBgmFound;
    if (!p.tipsBgm.empty()) tipsBgmFound = g.assets.findAudio(g.bgmFolders(), std::string(p.tipsBgm));
    for (const auto& cb : g.chapterBlocks) {
        emit("chapterBlock", fmt("%d %s", cb.chapterNumber, cb.blockName.c_str()));
    }
    emit("tipsCheck", fmt("chapter=%d tipsMode=%s tipsCount=%d minTipId=%d maxTipId=%d "
                          "visibleInitial=%d visibleAll=%d visibleClear=%d chapterJumpCount=%d "
                          "tipsBgm=%s tipsBgmFound=%d castReviewScript=%s highestChapterId=%d "
                          "totalTipsId=%d fragmentCount=%d",
                          p.chapter, p.tipsMode == TipsMode::UnlockChapter ? "UnlockChapter" : "Range",
                          initialTips, minTipId, maxTipId, visibleInitial, visibleAll, visibleClear,
                          (int)g.chapterBlocks.size(), std::string(p.tipsBgm).c_str(), !tipsBgmFound.empty(),
                          std::string(p.castReviewScript).c_str(), g.flags.id("GHighestChapter"),
                          g.flags.id("GTotalTips"), (int)g.fragments().size()));
    return 0;
}

static int runChapterFragments(Game& g, const ChapterOpts& opts) {
    replayInitRegistrations(g);
    g.flags.setGlobal("GLanguage", 1);
    g.flags.setGlobal("GADVMode", 1);
    g.speedOverride = 100;
    g.trackAssets = opts.trackAssets;

    const auto& frags = g.fragments();
    emit("fragMeta", fmt("count=%d vis51Init=%d vis52Init=%d highestChapterId=%d",
                         (int)frags.size(), (int)g.fragmentVisible(51), (int)g.fragmentVisible(52),
                         g.flags.id("GHighestChapter")));
    for (const auto& f : frags) {
        std::string pre;
        for (size_t k = 0; k < f.prereqs.size(); ++k) {
            if (k) pre += ",";
            pre += std::to_string(f.prereqs[k]);
        }
        if (f.id == 51 || f.id == 52) {
            emit("fragSpecial", fmt("id=%d script=%s prereqs=%s", f.id, f.script.c_str(), pre.c_str()));
        }
    }

    auto findFrag = [&](int id) -> const Fragment* {
        for (const auto& f : frags) if (f.id == id) return &f;
        return nullptr;
    };
    const Fragment* f51 = findFrag(51);
    const Fragment* f52 = findFrag(52);
    // Find a fragment with non-empty prereqs whose first prereq itself has no prereqs.
    const Fragment* missTarget = nullptr;
    const Fragment* basePrereq = nullptr;
    for (const auto& f : frags) {
        if (f.id >= 51 || f.prereqs.empty()) continue;
        bool allBase = true;
        for (int pid : f.prereqs) {
            const Fragment* pf = findFrag(pid);
            if (!pf || !pf->prereqs.empty()) { allBase = false; break; }
        }
        if (allBase) { missTarget = &f; basePrereq = findFrag(f.prereqs[0]); break; }
    }
    if (!missTarget || !basePrereq) {
        std::cerr << "could not locate base missTarget/prereq fragment\n";
        return 3;
    }

    // Exercise FragmentViewChapterScreen (arg=1) -> FragmentListScreen -> kakera_miss -> prereq -> BrokenButFixable.
    bool sawChapterScreenArg1 = false, sawFragmentsUi = false, enteredKakeraMiss = false;
    std::string activeFragScript;
    g.onStep = [&](const Frame& from, const Instr&, int) {
        if (from.file == "kakera_miss") enteredKakeraMiss = true;
    };
    auto driveUntilUi = [&](int maxTicks) {
        for (int t = 0; t < maxTicks && g.waitState() != Wait::Ui && !g.ended() && g.errors.empty(); ++t) {
            if (g.waitingForClick()) g.click();
            else g.update(50);
        }
    };

    // Call FragmentViewChapterScreen / FragmentListScreen via the real flow script or direct UI request.
    g.waitUi({UiRequest::ChapterScreen, 1, {}});
    sawChapterScreenArg1 = (g.ui().kind == UiRequest::ChapterScreen && g.ui().arg == 1);
    g.uiDone(1);
    const int tipsModeAfterBtn1 = g.flags.getLocal("TipsMode");
    g.waitUi({UiRequest::Fragments, 0, {}});
    sawFragmentsUi = (g.ui().kind == UiRequest::Fragments);
    g.uiDone(missTarget->id); // unmet prereqs -> kakera_miss, FragmentStatus=2, badge=Broken
    driveUntilUi(20000);
    const int missStatus = g.flags.getLocal(fmt("FragmentStatus%02d", missTarget->id));
    const int missBadge = static_cast<int>(g.fragmentBadge(missTarget->id));
    const int readAfterMiss = g.flags.getLocal("LFragmentRead");

    // Now read every prereq of missTarget via UiRequest::Fragments.
    for (int pid : missTarget->prereqs) {
        g.waitUi({UiRequest::Fragments, 0, {}});
        g.uiDone(pid);
        driveUntilUi(20000);
    }
    const int readAfterPrereqs = g.flags.getLocal("LFragmentRead");
    const int fixableBadge = static_cast<int>(g.fragmentBadge(missTarget->id));
    const int prereqReadFlag = g.flags.getLocal(fmt("FragmentRead%02d", basePrereq->id));
    const int prereqStatusFlag = g.flags.getLocal(fmt("FragmentStatus%02d", basePrereq->id));

    // Close FragmentListScreen cleanly.
    g.waitUi({UiRequest::Fragments, 0, {}});
    g.uiDone(-1);
    const int tipsModeAfterClose = g.flags.getLocal("TipsMode");
    const bool savingAfterClose = g.savingEnabled;

    // Verify ID 51 and ID 52 prerequisite & clear/miss gating on REAL fragmentdata.txt!
    bool vis51Before = false, vis51After = false;
    bool vis52NoClear = false, vis52ClearNoMiss = false, vis52ClearWithMiss = false;
    if (f51) {
        vis51Before = g.fragmentVisible(51);
        for (int pid : f51->prereqs) g.flags.setLocal(fmt("FragmentRead%02d", pid), 1);
        vis51After = g.fragmentVisible(51);
    }
    if (f52) {
        for (int pid : f52->prereqs) g.flags.setLocal(fmt("FragmentRead%02d", pid), 1);
        g.flags.setGlobal("GFlag_GameClear", 0);
        g.flags.setLocal("LFragmentMiss", 0);
        vis52NoClear = g.fragmentVisible(52);
        g.flags.setGlobal("GFlag_GameClear", 1);
        vis52ClearNoMiss = g.fragmentVisible(52);
        g.flags.setLocal("LFragmentMiss", 1);
        vis52ClearWithMiss = g.fragmentVisible(52);
        g.flags.setLocal("LFragmentMiss", 0);
    }

    emit("fragCheck",
         fmt("sawChapterArg1=%d tipsModeAfterBtn1=%d sawFragmentsUi=%d "
             "missTarget=%d missPrereqCount=%d enteredKakeraMiss=%d missStatus=%d missBadge=%d "
             "readAfterMiss=%d readAfterPrereqs=%d prereqId=%d prereqReadFlag=%d prereqStatusFlag=%d "
             "fixableBadge=%d tipsModeAfterClose=%d savingAfterClose=%d "
             "vis51Before=%d vis51After=%d vis52NoClear=%d vis52ClearNoMiss=%d vis52ClearWithMiss=%d errors=%d",
             (int)sawChapterScreenArg1, tipsModeAfterBtn1, (int)sawFragmentsUi,
             missTarget->id, (int)missTarget->prereqs.size(), (int)enteredKakeraMiss, missStatus, missBadge,
             readAfterMiss, readAfterPrereqs, basePrereq->id, prereqReadFlag, prereqStatusFlag,
             fixableBadge, tipsModeAfterClose, (int)savingAfterClose,
             (int)vis51Before, (int)vis51After, (int)vis52NoClear, (int)vis52ClearNoMiss,
             (int)vis52ClearWithMiss, (int)g.errors.size()));
    return g.errors.empty() ? 0 : 6;
}

static int runChapterCli(int argc, char** argv) {
    ChapterOpts opts;
    std::string err;
    if (!parseChapterArgs(argc, argv, opts, err)) {
        std::cerr << err << '\n';
        return 2;
    }
    const ChapterProfile* prof = chapterProfileFor(opts.chapter);
    if (!prof) {
        std::cerr << "unsupported chapter: " << opts.chapter << '\n';
        return 2;
    }
    const std::string dataId = opts.dataId.value_or(std::string(prof->dataId));
    if (!chapterDataIdMatches(opts.chapter, dataId)) {
        std::cerr << "chapter dataId mismatch for chapter " << opts.chapter << '\n';
        return 2;
    }
    const bool chinese = opts.chineseSet ? opts.chinese : prof->useChineseDir;
    Game g(fs::u8path(opts.data).generic_u8string(), fs::u8path(opts.saveDir).generic_u8string(), nullptr);
    if (opts.hasSeed) g.seedRandom(opts.seed);
    if (!g.startCompiled(profileFor(opts.chapter), chinese, dataId, err)) {
        std::cerr << err << '\n';
        return 3;
    }
    emit("meta", fmt("chapter=%d dataId=%s chinese=%d loadedScripts=%d expectedScripts=%d "
                     "tipsCount=%d chapterJumpCount=%d fragmentCount=%d highestChapterId=%d",
                     opts.chapter, dataId.c_str(), (int)chinese, (int)g.scripts().size(), prof->expectedMgCount,
                     (int)g.tips.size(), (int)g.chapterBlocks.size(), (int)g.fragments().size(),
                     g.flags.id("GHighestChapter")));
    if (opts.mode == "chapter-full") return runChapterFull(g, opts);
    if (opts.mode == "chapter-save") return runChapterSaveOrLoad(g, opts, false);
    if (opts.mode == "chapter-load") return runChapterSaveOrLoad(g, opts, true);
    if (opts.mode == "chapter-script") return runChapterScript(g, opts);
    if (opts.mode == "chapter-tips") return runChapterTips(g, opts);
    if (opts.mode == "chapter-fragments") return runChapterFragments(g, opts);
    std::cerr << "unknown mode: " << opts.mode << '\n';
    return 2;
}

TEST_MAIN
    if (argc >= 2 && std::string(argv[1]).rfind("--", 0) == 0) {
        try { return runChapterCli(argc, &argv[0]); }
        catch (const std::exception& e) { std::cerr << e.what() << '\n'; return 8; }
    }
    if (argc != 8) return 2;
    try {
        const std::string mode = argv[1];
        int chapter = std::stoi(argv[4]);
        Game g(fs::u8path(argv[2]).generic_u8string(),fs::u8path(argv[3]).generic_u8string(),nullptr);
        std::string error;
        if (!g.startCompiled(profileFor(chapter), std::stoi(argv[5]) != 0, argv[6], error)) {
            std::cerr << error << '\n'; return 3;
        }
        for (auto& [key,path] : g.sources) emit("source", key + " " + path);
        if (mode == "audit") return audit(g);
        if (mode == "slice" && chapter >= 6 && chapter <= 8) return slice(g,chapter,std::stoi(argv[7]));
        if (mode == "sources") return 0;
        if (mode == "finish" && chapter == 1) return finishChapter(g, std::stoi(argv[7]));
        if (chapter != 1 || (mode != "new" && mode != "load")) return 2;
        return play(g, std::stoi(argv[7]), mode);
    } catch (const std::exception& e) { std::cerr << e.what() << '\n'; return 8; }
}
