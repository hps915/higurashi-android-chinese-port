#include "game.h"

#include <filesystem>
namespace fs = std::filesystem;

#include <cmath>
#include <cstdlib>
#include <fstream>
#include <sstream>

#include "mgfile.h"
#include "util.h"

namespace mg {
namespace {

constexpr double kSlowSkipPageMs = 120;

ChapterProfile defaultFallbackProfile(bool chinese) {
    ChapterProfile p;
    p.chapter = 0;
    p.useChineseDir = chinese;
    p.tipsMode = TipsMode::UnlockChapter;
    p.castReviewScript = "omake_01";
    p.tipsBgm = "";
    p.showLockedTips = false;
    p.slowSkipDelay = false;
    p.carryVoiceCut = false;
    p.voiceSlotProtection = false;
    return p;
}

} // namespace

int Value::asInt() const {
    if (type == Int) return i;
    if (type == Str) return std::atoi(s.c_str());
    return 0;
}

static bool readFile(const std::string& path, std::string& out) {
    std::ifstream f(fs::u8path(path), std::ios::binary);
    if (!f) return false;
    std::stringstream ss;
    ss << f.rdbuf();
    out = ss.str();
    return true;
}

static bool writeFile(const std::string& path, const std::string& data) {
    std::string tmp = path + ".tmp";
    {
        std::ofstream f(fs::u8path(tmp), std::ios::binary | std::ios::trunc);
        if (!f) return false;
        f << data;
        f.close();
        if (!f) return false;
    }
    std::error_code ec;
    fs::rename(fs::u8path(tmp), fs::u8path(path), ec);
    return !ec;
}

static std::string parentDir(const std::string& p) {
    std::string s = p;
    while (s.size() > 1 && s.back() == '/') s.pop_back();
    size_t k = s.rfind('/');
    return k == std::string::npos ? "." : s.substr(0, k);
}

Game::Game(const std::string& streamingAssets, const std::string& saveDirectory, std::unique_ptr<AudioBackend> audio)
    : assets(streamingAssets), saveDir(saveDirectory), profile_(defaultFallbackProfile(true)),
      audio_(std::move(audio)) {
    if (!audio_) audio_ = std::make_unique<SilentAudio>();
    while (saveDir.size() > 1 && saveDir.back() == '/') saveDir.pop_back();
    adv_.nameFormat = "<size=+4>{0}\\n</size>";
}

void Game::setChapterProfile(const ChapterProfile& profile) {
    profile_ = profile;
    profileExplicit_ = true;
}

bool Game::start(std::string& error) {
    // Same sources and order as the original engine: compiled scripts first, then text scripts,
    // a later source replacing an earlier one of the same name (07th-Mod ships Update/*.txt,
    // the Steam release CompiledScripts/*.mg).
    const std::pair<const char*, const char*> sources[] = {
        {"CompiledScripts", ".mg"}, {"CompiledUpdateScripts", ".mg"}, {"Scripts", ".txt"}, {"Update", ".txt"}};
    std::string summary;
    for (auto& [dir, ext] : sources) {
        int loaded = 0;
        std::string extLen = ext;
        for (auto& f : assets.listFiles(dir)) {
            if (f.size() <= extLen.size() || lower(f.substr(f.size() - extLen.size())) != ext) continue;
            std::string src;
            if (!readFile(assets.find(std::string(dir) + "/" + f), src)) continue;
            std::string name = lower(f.substr(0, f.size() - extLen.size()));
            try {
                scripts_[name] = extLen == ".mg" ? loadMg(name, src) : compileScript(name, src);
                loaded++;
            } catch (const ParseError& e) {
                errors.push_back(fmt("%s/%s: line %d: %s", dir, f.c_str(), e.line, e.message.c_str()));
                MG_ERROR("Script error in %s/%s line %d: %s", dir, f.c_str(), e.line, e.message.c_str());
            }
        }
        if (loaded) summary += fmt(" %s: %d", dir, loaded);
    }
    if (scripts_.empty()) {
        error = "No scripts found in " + assets.root() +
                ". Expected CompiledScripts/*.mg (Steam release) or Update/*.txt (07th-Mod).";
        return false;
    }
    MG_INFO("Loaded %zu scripts from %s (%s )", scripts_.size(), assets.root().c_str(), summary.c_str());

    return enter(error);
}

bool Game::startCompiled(const Opcodes& ops, bool chinese, const std::string& dataId, std::string& error) {
    if (ops.empty() || dataId.empty() || !scripts_.empty()) { error = "invalid or reused profile"; return false; }
    dataId_ = dataId;
    try {
        for (std::string dir : {"CompiledChineseScripts", "CompiledUpdateScripts", "CompiledScripts"}) {
            if (!chinese && dir == "CompiledChineseScripts") continue;
            for (auto& file : assets.listFiles(dir)) {
                std::string key = lower(file);
                if (key.size() > 3 && key.substr(key.size() - 3) == ".mg")
                    sources.emplace(key.substr(0, key.size() - 3), dir + "/" + file);
            }
        }
        for (auto& [name, path] : sources) {
            std::string bytes;
            if (!readFile(assets.find(path), bytes)) { error = "cannot read " + path; return false; }
            auto script = loadMg(name, bytes, ops);
            if (!script.blocks.count("main")) { error = path + ": missing main"; return false; }
            scripts_.emplace(name, std::move(script));
        }
        return enter(error);
    } catch (const ParseError& e) {
        error = sources.at(e.file) + ": " + e.message;
    } catch (const std::exception& e) { error = e.what(); }
    return false;
}

bool Game::enter(std::string& error) {
    if (!profileExplicit_) {
        if (const ChapterProfile* matched = chapterProfileForDataId(dataId_)) profile_ = *matched;
    }
    if (profile_.hasFlagsTxt) {
        const std::string localPath = assets.find("Data/localflags.txt");
        const std::string globalPath = assets.find("Data/globalflags.txt");
        if (!flags.loadFlagTables(localPath, globalPath, error)) return false;
    }
    loadGlobals();

    std::string dataDir = parentDir(assets.root());
    std::string tipsPath;
    if (profile_.tipsFile == "StreamingAssets/Data/tips.txt") {
        tipsPath = assets.find("Data/tips.txt");
    } else {
        tipsPath = assets.find("tips.json");
        if (tipsPath.empty()) {
            const std::string sidecar = dataDir + "/tips.json";
            if (fs::exists(fs::u8path(sidecar))) tipsPath = sidecar;
        }
        if (tipsPath.empty()) tipsPath = assets.find("Data/tips.txt");
    }
    if (!tipsPath.empty()) loadTips(tipsPath);

    chapterBlocks.clear();
    if (profile_.hasChapterJumpJson) {
        std::string jumpPath = assets.find("chapterjump.json");
        if (jumpPath.empty()) {
            const std::string sidecar = dataDir + "/chapterjump.json";
            if (fs::exists(fs::u8path(sidecar))) jumpPath = sidecar;
        }
        if (!jumpPath.empty()) loadChapterJump(jumpPath);
    } else if (profile_.chapter == 1) {
        for (size_t i = 0; i < kEp01ChapterBlocks.size(); ++i)
            chapterBlocks.push_back({kEp01ChapterBlocks[i], static_cast<int>(i + 1), "", ""});
    }

    fragments_.clear();
    if (profile_.hasFragments) {
        const std::string fragPath = assets.find("Data/fragmentdata.txt");
        if (fragPath.empty()) {
            error = "missing Data/fragmentdata.txt";
            return false;
        }
        loadFragments(fragPath);
    }

    std::string entry = scripts_.count("init") ? "init" : "flow";
    if (!scripts_.count(entry)) {
        error = "Neither init nor flow was found in the scripts folder.";
        return false;
    }
    cur_ = Frame{entry, scripts_[entry].blocks.count("main") ? scripts_[entry].blocks["main"] : 0};
    return true;
}

void Game::loadTips(const std::string& path) {
    tips.clear();
    std::string src;
    if (!readFile(path, src)) return;
    std::string err;
    Json j = Json::parse(src, &err);
    if (!err.empty()) { MG_WARN("tips: %s", err.c_str()); return; }
    auto appendList = [&](const Json& list) {
        for (const auto& t : list.items()) {
            Tip tip;
            tip.id = t["Id"].integer();
            tip.script = lower(t["Script"].str(""));
            tip.title = t["Title"].str("");
            tip.titleJp = t["TitleJp"].str("");
            tip.unlockChapter = t["UnlockChapter"].integer();
            tips.push_back(tip);
        }
    };
    const std::string arcKey = flags.known("LConsoleArc") ? std::to_string(flags.getLocal("LConsoleArc")) : "0";
    if (j.type() == Json::Array) {
        appendList(j);
    } else if (j.type() == Json::Object) {
        if (j.has(arcKey)) appendList(j[arcKey]);
        else if (j.has("0")) appendList(j["0"]);
    }
    MG_INFO("Loaded %zu tips from %s", tips.size(), path.c_str());
}

void Game::loadChapterJump(const std::string& path) {
    std::string src;
    if (!readFile(path, src)) return;
    std::string err;
    Json j = Json::parse(src, &err);
    if (!err.empty()) { MG_WARN("chapterjump.json: %s", err.c_str()); return; }
    auto appendList = [&](const Json& list) {
        for (const auto& item : list.items()) {
            ChapterBlock block;
            block.blockName = item["BlockName"].str("");
            block.chapterNumber = item["ChapterNumber"].integer();
            block.titleEn = item["English"].str("");
            block.titleJp = item["Japanese"].str("");
            if (!block.blockName.empty() && block.chapterNumber > 0)
                chapterBlocks.push_back(std::move(block));
        }
    };
    const std::string arcKey = flags.known("LConsoleArc") ? std::to_string(flags.getLocal("LConsoleArc")) : "0";
    if (j.type() == Json::Array) {
        appendList(j);
    } else if (j.type() == Json::Object) {
        if (j.has(arcKey)) appendList(j[arcKey]);
        else if (j.has("0")) appendList(j["0"]);
    }
    MG_INFO("Loaded %zu chapter jump entries", chapterBlocks.size());
}

void Game::loadFragments(const std::string& path) {
    std::string src;
    if (!readFile(path, src)) return;
    std::string err;
    Json j = Json::parse(src, &err);
    if (!err.empty() || j.type() != Json::Array) {
        MG_WARN("fragmentdata.txt: %s", err.empty() ? "expected array" : err.c_str());
        return;
    }
    for (const auto& item : j.items()) {
        Fragment f;
        f.id = item["Id"].integer();
        f.script = lower(item["Script"].str(""));
        f.title = item["Title"].str("");
        f.description = item["Description"].str("");
        f.titleJp = item["TitleJp"].str("");
        f.descriptionJp = item["DescriptionJp"].str("");
        for (const auto& p : item["Prereqs"].items()) f.prereqs.push_back(p.integer());
        if (f.id > 0 && !f.script.empty()) fragments_.push_back(std::move(f));
    }
    MG_INFO("Loaded %zu fragments", fragments_.size());
}

void Game::loadGlobals() {
    std::string src;
    if (saveDir.empty() || !readFile(saveDir + "/global.json", src)) return;
    Json j = Json::parse(src);
    for (auto& [k, v] : j["flags"].members()) flags.global()[std::atoi(k.c_str())] = v.integer();
    // P22 persisted the old default of 1 with every global record.
    const Json& configured = j["rightClickMenuConfigured"];
    rightClickMenuConfigured_ = configured.type() == Json::Bool && configured.boolean();
    if (!rightClickMenuConfigured_) flags.setGlobal("GRightClickMenu", 0);
    // Read progress belongs to this installed profile, never to a manual slot.
    if (j["profile"].str() == dataId_) {
        for (auto& [name, ranges] : j["read"].members()) {
            auto it = scripts_.find(name);
            if (it == scripts_.end()) continue;
            std::set<int> valid;
            for (const auto& cmd : it->second.code) if (cmd.markedLine) valid.insert(cmd.line);
            for (const auto& pair : ranges.items()) {
                if (pair.size() != 2) continue;
                int end = pair[1].integer(-1);
                for (auto n = valid.lower_bound(pair[0].integer()); n != valid.end() && *n <= end; ) {
                    read_[name].insert(*n);
                    n = valid.erase(n);
                }
            }
        }
    }
    flags.clearGlobalsDirty();
}

void Game::setRightClickMenu(bool enabled) {
    rightClickMenuConfigured_ = true;
    flags.setGlobal("GRightClickMenu", enabled ? 1 : 0);
    saveGlobals();
}

void Game::setClickDuringAuto(bool enabled) {
    flags.setGlobal("GClickDuringAuto", enabled ? 1 : 0);
    saveGlobals();
}

bool Game::setReaderOption(int op, int value) {
    static constexpr std::array<const char*, 11> names = {
        "GCutVoiceOnClick", "GMessageSpeed", "GAutoSpeed", "GAutoAdvSpeed", "GWindowOpacity",
        "GVoiceVolume", "GBGMVolume", "GSEVolume", "GSkipUnread", "GHideButtons", "GSlowSkip"
    };
    if (op < 27 || op > 37 || value < 0 || value > (op == 27 || op >= 35 ? 1 : 100)) return false;

    const int previousSpeed = messageSpeed();
    const int id = flags.id(names[op - 27]);
    auto& globals = flags.global();
    const auto original = globals.find(id);
    const bool present = original != globals.end();
    const int previous = present ? original->second : 0;
    globals[id] = value;
    if (!saveGlobals()) {
        if (present) globals[id] = previous;
        else globals.erase(id);
        return false;
    }

    if (op == 27 && value == 0) pendingVoiceCut_.reset();
    const int speed = messageSpeed();
    if (speed != previousSpeed) text.retimeTyping(english(), speed, now_);
    if (op == 30 && autoAt_ >= 0) autoAt_ = readingDeadline();
    if (op >= 32 && op <= 34) {
        for (int slot = 0; slot < kSystemBase; ++slot) {
            const int volumeOp = slot < kVoiceBase ? 33 : isVoiceSlot(slot) ? 32 : 34;
            if (op == volumeOp && !slots[slot].path.empty())
                audio_->setVolume(slot, slotVolume(slot, slots[slot].scriptVolume), 0);
        }
        if (op == 32) {
            for (int i = 0; i < kHistorySlotCount; ++i)
                if (historySlots_[i])
                    audio_->setVolume(kSystemBase + i, slotVolume(kVoiceBase, historyVolumes_[i]), 0);
        }
    }
    return true;
}

bool Game::saveGlobals() {
    if (saveDir.empty() || seeking) return false;
    std::error_code ec;
    if (!saveDirReady_ || saveDirCreated_ != saveDir) {
        fs::create_directories(fs::u8path(saveDir), ec);
        if (!ec) {
            saveDirReady_ = true;
            saveDirCreated_ = saveDir;
        }
    }
    Json j = Json::object();
    Json f = Json::object();
    for (auto& [k, v] : flags.global()) f.set(std::to_string(k), Json(v));
    j.set("flags", f);
    if (rightClickMenuConfigured_) j.set("rightClickMenuConfigured", true);
    Json read = Json::object();
    for (const auto& [file, lines] : read_) {
        Json ranges = Json::array();
        for (auto it = lines.begin(); it != lines.end();) {
            int start = *it, end = *it++;
            while (it != lines.end() && *it - 1 == end) end = *it++;
            Json range = Json::array(); range.push(start); range.push(end); ranges.push(std::move(range));
        }
        read.set(file, std::move(ranges));
    }
    j.set("profile", dataId_);
    j.set("read", std::move(read));
    if (!writeFile(saveDir + "/global.json", j.dump())) {
        saveDirReady_ = false;
        saveDirCreated_.clear();
        return false;
    }
    flags.clearGlobalsDirty();
    readDirty_ = false;
    nextFlush_ = now_ + 2000;
    hardFlush_ = now_ + 10000;
    return true;
}

int Game::messageSpeed() {
    if (speedOverride >= 0) return speedOverride;
    return std::clamp(flags.getGlobal(auto_ ? "GAutoSpeed" : "GMessageSpeed"), 0, 100);
}

bool Game::canStartSkipping() const {
    return inputEnabled && skipEnabled && !historyReplayOpen_ &&
        wait_ != Wait::Ui && wait_ != Wait::Ended;
}

void Game::setSkipping(bool on) {
    const bool wasSkipping = skipping();
    skipping_ = on && canStartSkipping();
    if (!wasSkipping && skipping_) {
        pendingVoiceCut_.reset();
        setAuto(false);
        const int lastSlot = profile_.voiceSlotProtection && voiceOwnsAliasSlot_ ? kVoiceAliasSlot : kSeBase - 1;
        for (int slot = kVoiceBase; slot <= lastSlot; ++slot) stopSlot(slot);
    }
}

void Game::setForceSkipping(bool on) {
    const bool wasSkipping = skipping();
    forceSkip_ = on && canStartSkipping();
    if (!wasSkipping && forceSkip_) {
        pendingVoiceCut_.reset();
        setAuto(false);
        const int lastSlot = profile_.voiceSlotProtection && voiceOwnsAliasSlot_ ? kVoiceAliasSlot : kSeBase - 1;
        for (int slot = kVoiceBase; slot <= lastSlot; ++slot) stopSlot(slot);
    }
}

void Game::setAuto(bool on) {
    auto_ = on && inputEnabled && !historyReplayOpen_ && wait_ != Wait::Ui && wait_ != Wait::Ended;
    if (auto_) clearSkipping();
    autoAt_ = -1;
}

void Game::error(const std::string& msg) {
    std::string where = fmt("%s (statement %d): ", cur_.file.c_str(), cur_.pc - 1);
    errors.push_back(where + msg);
    MG_ERROR("%s%s", where.c_str(), msg.c_str());
}

void Game::warnOnce(const std::string& key, const std::string& msg) {
    if (warnedUnknown_.insert(key).second) MG_WARN("%s", msg.c_str());
}

int Game::randomInt(int bound) {
    if (bound <= 1) return 0;
    std::uniform_int_distribution<int> dist(0, bound - 1);
    return dist(rng_);
}

void Game::setFragmentPage(int page) {
    flags.setLocal("LFragmentPage", std::max(0, page));
}

// ---------------------------------------------------------------- time, waits and input

void Game::update(double dtMs) {
    if (historyReplayOpen_) {
        updateHistoryReplay();
        return;
    }
    if (wait_ == Wait::Ended) return;
    now_ += dtMs;
    scene.update(now_);
    if (skipping() && wait_ != Wait::Ui) {
        text.finishTyping();
        if (!waitingForTimedMotion()) {
            scene.finishAll(now_);
            if (wait_ == Wait::Click) {
                const bool delay = !forceSkip_ && profile_.slowSkipDelay &&
                    now_ < slowSkipAt_ && flags.getGlobal("GSlowSkip");
                if (!delay) {
                    if (clearAtInput_) text.clear();
                    wait_ = Wait::None;
                }
            } else if (wait_ == Wait::Time || wait_ == Wait::Typing || wait_ == Wait::Actions || wait_ == Wait::Slot) {
                wait_ = Wait::None;
            }
        }
    }
    resolveWait();
    runScript();
    const bool dirty = flags.globalsDirty() || readDirty_;
    if (!dirty) {
        if (now_ >= nextFlush_) nextFlush_ = now_ + 2000;
        hardFlush_ = now_ + 10000;
    } else {
        const bool settled = wait_ == Wait::Click && !text.typing(now_) &&
            !scene.busy(now_) && !scene.shake.active && !skipping();
        if ((now_ >= nextFlush_ && settled) || now_ >= hardFlush_) {
            saveGlobals();
            // Always advance timers so a persistent write failure cannot retry every tick.
            nextFlush_ = now_ + 2000;
            hardFlush_ = now_ + 10000;
        }
    }
}

bool Game::resolveWait() {
    switch (wait_) {
    case Wait::Time: if (now_ >= waitUntil_) wait_ = Wait::None; break;
    case Wait::Typing: if (!text.typing(now_)) wait_ = Wait::None; break;
    case Wait::Actions: if (!scene.busy(now_)) wait_ = Wait::None; break;
    case Wait::Slot: if (!audio_->pending(waitSlot_)) wait_ = Wait::None; break;
    case Wait::Click:
        if (auto_ && !text.typing(now_)) {
            if (autoAt_ < 0) autoAt_ = readingDeadline();
            if (now_ < autoAt_) break;
            bool voice = false;
            for (int s = kVoiceBase; s < kSeBase; ++s) voice |= audio_->pending(s);
            if (voiceOwnsAliasSlot_) voice |= audio_->pending(kVoiceAliasSlot);
            if (!voice) {
                if (clearAtInput_) text.clear();
                wait_ = Wait::None;
                autoAt_ = -1;
            }
        }
        break;
    default: break;
    }
    return wait_ == Wait::None;
}

void Game::click() {
    if (historyReplayOpen_ || wait_ == Wait::Ui || wait_ == Wait::Ended || !inputEnabled || wait_ == Wait::None) return;
    if (auto_ && !flags.getGlobal("GClickDuringAuto")) { setAuto(false); return; }
    if (skipping()) { clearSkipping(); return; }
    if (text.typing(now_)) {
        // While the text is typing, the click only completes the text (07th-Mod ClearWait).
        text.finishTyping();
        if (wait_ == Wait::Typing) wait_ = Wait::None;
        return;
    }
    const bool wasPageWait = wait_ == Wait::Click;
    switch (wait_) {
    case Wait::Click:
        if (clearAtInput_) text.clear();
        // The script waits for the reader, not for the scene: what still moves was not waited
        // for and keeps moving.
        wait_ = Wait::None;
        break;
    case Wait::Actions:
        if (waitingForTimedMotion()) return;
        scene.finishAll(now_);
        wait_ = Wait::None;
        break;
    case Wait::Slot:
    case Wait::Time:
    case Wait::Typing:
        wait_ = Wait::None;
        break;
    default: return;
    }
    const bool cut = flags.getGlobal("GCutVoiceOnClick") != 0;
    if (cut && wasPageWait) {
        pendingVoiceCut_.reset();
        stopVoices();
    } else if (cut && profile_.carryVoiceCut && !pendingVoiceCut_) {
        // A click that skips a script wait can reach the next page through further waits.
        pendingVoiceCut_ = PendingVoiceCut{textPageGeneration_, text.jp.empty() && text.en.empty(), voiceGenerations_};
    }
    runScript();
}

void Game::waitTime(double ms) {
    if (ms <= 0 || skipping()) return;
    waitUntil_ = now_ + ms;
    wait_ = Wait::Time;
}

void Game::waitActions(bool sceneCut) {
    if (!scene.busy(now_)) return;
    if (skipping() && ((sceneCut && forceSkip_) || !scene.hasParallelMotion(now_))) scene.finishAll(now_);
    else wait_ = Wait::Actions;
}

void Game::clearMessage() {
    ++textPageGeneration_;
    voiceBatchOpen_ = false;
    text.clear();
}

void Game::waitText(int mode) {
    // Text, including a continuation, ends the batch of voice commands preceding it.
    voiceBatchOpen_ = false;
    if (skipping()) text.finishTyping();
    if (mode == LineNormal || mode == LineWaitForInput) {
        clearAtInput_ = mode == LineNormal;
        // Yield at a page even while skipping: an ACTION_POINTER_UP must get a turn.
        wait_ = Wait::Click;
        slowSkipAt_ = now_ + kSlowSkipPageMs;
    } else if ((mode == LineContinueAfterTyping || mode == LineWaitThenContinue) && text.typing(now_)) wait_ = Wait::Typing;
    autoAt_ = auto_ && wait_ == Wait::Click && !text.typing(now_) ? readingDeadline() : -1;
}

double Game::readingDeadline() {
    double k = (100 - std::clamp(flags.getGlobal("GAutoAdvSpeed"), 0, 100)) / 50.0;
    return now_ + (1000 + 10 * visibleLength(english() ? text.en : text.jp)) * k;
}

void Game::waitUi(UiRequest req) {
    pendingVoiceCut_.reset();
    voiceBatchOpen_ = false;
    clearSkipping();
    setAuto(false);
    if (req.kind == UiRequest::Title) {
        text = TextBox();
        snapshot_ = Json();
        chapterSnapshot_ = Json();
        chapterAudio_.reset();
    }
    if (req.kind == UiRequest::ChapterScreen) {
        saveRestoreChapterAudio();
        if (!chapterSnapshot_.isNull())
            text.restore(chapterSnapshot_["jp"].str(), chapterSnapshot_["en"].str(), LineNormal);
    }
    if (req.kind == UiRequest::Tips) {
        for (int slot = 0; slot < 3; ++slot) fadeBgmForUi(slot, 500);
        if (!profile_.tipsBgm.empty())
            playAudio(kBgmBase, "BGM", std::string(profile_.tipsBgm), 90, false, 0);
    }
    if (req.kind == UiRequest::Fragments) {
        fadeBgmForUi(1, 500);
        fadeBgmForUi(2, 500);
        for (int se = 0; se < 3; ++se) stopSlot(kSeBase + se, 500);
        savingEnabled = false;
    }
    ui_ = std::move(req);
    ++uiRequestId_;
    wait_ = Wait::Ui;
    if (flags.globalsDirty() || readDirty_) saveGlobals();
}

bool Game::hasBlock(const std::string& file, const std::string& block) const {
    auto script = scripts_.find(file);
    return script != scripts_.end() && script->second.blocks.count(block);
}

void Game::fadeBgmForUi(int slot, double ms) {
    forgetBgm(slot);
    if (!slots[slot].name.empty()) stopSlot(slot, ms);
}

void Game::saveRestoreChapterAudio() {
    if (chapterAudio_) {
        stopAllAudio();
        music = chapterAudio_->music;
        for (int slot = 0; slot < kSeBase; ++slot) {
            const auto& track = chapterAudio_->slots[slot];
            if (!track.name.empty() && (slot < kVoiceBase || !track.path.empty()))
                playAudio(slot, slot < kVoiceBase ? bgmFolders() : "voice",
                          track.name, track.scriptVolume, track.loop, 0);
        }
    } else {
        chapterAudio_.emplace();
    }
    std::copy_n(slots, kSeBase, chapterAudio_->slots.begin());
    chapterAudio_->music = music;
}

bool Game::requestTitleReturn() {
    if (!hasBlock("flow", "Title") || ended() || ui_.kind == UiRequest::Movie) return false;
    if (wait_ == Wait::Ui && ui_.kind == UiRequest::Title) return true;

    stopAllAudio();
    chapterAudio_.reset();
    tipRead_.reset();
    music.clear();
    const int serial = scene.transition.serial;
    scene = Scene();
    scene.transition.serial = serial + 1;
    text = TextBox();
    snapshot_ = Json();
    savePointJp.clear();
    savePointEn.clear();
    speedOverride = -1;
    messageColor = {};
    windowBg.clear();
    activeFragment = {};
    flags.setLocal("NVL_in_ADV", 0);
    flags.setLocal("TipsMode", 0);
    syncTextMode();
    clearSkipping();
    setAuto(false);
    wait_ = Wait::None;
    waitSlot_ = -1;
    clearAtInput_ = false;
    continuousSteps_ = 0;
    ui_ = {};
    inputEnabled = savingEnabled = skipEnabled = interfaceEnabled = true;
    jumpScript("flow", "Title");
    runScript();
    if (flags.globalsDirty() || readDirty_) saveGlobals();
    return true;
}

bool Game::canOpenExtras() {
    return wait_ == Wait::Ui && ui_.kind == UiRequest::Title && cur_.file == "flow" &&
        flags.getGlobal("GHighestChapter") > 0 && hasBlock("flow", "ViewTipsDisplay") && hasBlock("flow", "Title");
}

bool Game::canViewExtrasTips() const {
    return wait_ == Wait::Ui && ui_.kind == UiRequest::Extras && !tips.empty();
}

bool Game::canCastReview() {
    return wait_ == Wait::Ui && ui_.kind == UiRequest::Extras &&
        flags.getGlobal("GFlag_GameClear") != 0 &&
        !profile_.castReviewScript.empty() &&
        hasBlock(std::string(profile_.castReviewScript), "main");
}

bool Game::openExtras() {
    if (!canOpenExtras()) return false;
    flags.setLocal("LOCALWORK_NO_RESULT", 1);
    flags.setLocal("TipsMode", 1);
    fadeBgmForUi(2, 1000);
    cur_.pc = scripts_.at("flow").blocks.at("Title");
    callScript("flow", "ViewTipsDisplay");
    ui_ = {};
    wait_ = Wait::None;
    scene.drawScene("black", "", 0.45f, now_, 500);
    waitActions();
    return true;
}

const ChapterBlock* Game::unlockedChapterBlock(int number) {
    if (wait_ != Wait::Ui || ui_.kind != UiRequest::Extras ||
        cur_.file != "flow" || historyReplayOpen_ || number < 1) return nullptr;

    const int highest = flags.getGlobal("GHighestChapter");
    if (highest <= 0) return nullptr;
    for (const auto& block : chapterBlocks) {
        if (block.chapterNumber != number) continue;
        const bool unlocked = profile_.hasChapterJumpJson
            ? (flags.getGlobal("GFlag_GameClear") != 0 || highest + 1 >= block.chapterNumber)
            : (block.chapterNumber - 1 <= highest || flags.getGlobal("GFlag_GameClear") != 0);
        if (!unlocked) return nullptr;
        return hasBlock("flow", block.blockName) ? &block : nullptr;
    }
    return nullptr;
}

Json Game::visibleChapters() {
    Json chapters = Json::array();
    for (const auto& block : chapterBlocks) {
        if (!unlockedChapterBlock(block.chapterNumber)) continue;
        Json item = Json::object();
        item.set("number", block.chapterNumber);
        if (profile_.hasChapterJumpJson) {
            item.set("block", block.blockName);
            item.set("title", english() || block.titleJp.empty() ? block.titleEn : block.titleJp);
        }
        chapters.push(std::move(item));
    }
    return chapters;
}

bool Game::jumpChapter(int number) {
    const ChapterBlock* block = unlockedChapterBlock(number);
    if (!block) return false;

    flags.setLocal("LOCALWORK_NO_RESULT", 0);
    flags.setLocal("TipsMode", 0);
    ui_ = {};
    wait_ = Wait::None;
    continuousSteps_ = 0;
    jumpScript("flow", block->blockName);
    runScript();
    return true;
}

bool Game::tipVisible(int index, int mode) {
    if (index < 0 || index >= (int)tips.size() || mode < 0 || mode > 2) return false;
    const Tip& tip = tips[index];
    if (!hasBlock(tip.script, "main")) return false;
    if (profile_.tipsMode == TipsMode::Range) {
        const int start = flags.getLocal("NewTipsStart");
        const int end = start + flags.getLocal("NewTipsCount");
        if (mode == 1) return start <= tip.id && tip.id < end;
        if (mode == 0) return tip.id < end;
        return tip.id < (flags.getGlobal("GFlag_GameClear") ? 999 : flags.getGlobal("GTotalTips"));
    }
    const int day = mode == 2 ? flags.getGlobal("GOnikakushiDay") : flags.getLocal("LOnikakushiDay");
    return mode == 1 ? tip.unlockChapter == day : tip.unlockChapter <= day;
}

std::vector<int> Game::visibleTipIndices(int mode) {
    std::vector<int> visible;
    for (int index = 0; index < (int)tips.size(); ++index)
        if (tipVisible(index, mode)) visible.push_back(index);
    return visible;
}

Json Game::visibleTips() {
    Json list = Json::array();
    if (wait_ != Wait::Ui || ui_.kind != UiRequest::Tips) return list;
    const bool ep01 = profile_.chapter == 1;
    const bool showLocked = profile_.showLockedTips && ui_.arg == 2;
    for (int index = 0; index < static_cast<int>(tips.size()); ++index) {
        const bool unlocked = tipVisible(index, ui_.arg);
        if (!unlocked && !showLocked) continue;
        const Tip& tip = tips[index];
        Json item = Json::object();
        item.set("index", index);
        if (profile_.chapter != 0) {
            item.set("id", tip.id);
            item.set("locked", !unlocked);
        }
        std::string title;
        if (unlocked) {
            if (ep01 && tip.id >= 0 && tip.id < static_cast<int>(kEp01TipTitles.size()))
                title = kEp01TipTitles[tip.id];
            else
                title = stripTags(english() || tip.titleJp.empty() ? tip.title : tip.titleJp);
        }
        item.set("title", title);
        list.push(std::move(item));
    }
    return list;
}

const Fragment* Game::findFragment(int id) const {
    for (const auto& f : fragments_)
        if (f.id == id) return &f;
    return nullptr;
}

bool Game::fragmentPrereqsMet(const Fragment& entry) const {
    for (int pid : entry.prereqs) {
        if (flags.peekLocal(fmt("FragmentRead%02d", pid)) == 0) return false;
    }
    return true;
}

bool Game::fragmentVisible(int id) const {
    const Fragment* entry = findFragment(id);
    if (!entry || !hasBlock(entry->script, "main")) return false;
    if (id < 51) return true;
    const bool prereqsOk = fragmentPrereqsMet(*entry);
    if (id == 51) return prereqsOk;
    if (id == 52) {
        return flags.peekGlobal("GFlag_GameClear") != 0 &&
            flags.peekLocal("LFragmentMiss") == 0 && prereqsOk;
    }
    return prereqsOk;
}

FragmentBadge Game::fragmentBadge(int id) const {
    const Fragment* entry = findFragment(id);
    if (!entry) return FragmentBadge::Unviewed;
    const int status = flags.peekLocal(fmt("FragmentStatus%02d", id));
    if (status == 1) return FragmentBadge::Viewed;
    if (status == 2) return fragmentPrereqsMet(*entry) ? FragmentBadge::BrokenButFixable : FragmentBadge::Broken;
    return FragmentBadge::Unviewed;
}

Json Game::visibleFragments() const {
    Json list = Json::array();
    if (wait_ != Wait::Ui || ui_.kind != UiRequest::Fragments) return list;
    const bool useEn = flags.peekGlobal("GLanguage") != 0;
    const int page = fragmentPage();
    for (const auto& entry : fragments_) {
        if (!fragmentVisible(entry.id)) continue;
        const bool prereqsOk = fragmentPrereqsMet(entry);
        const int rawStatus = flags.peekLocal(fmt("FragmentStatus%02d", entry.id));
        const FragmentBadge badge = fragmentBadge(entry.id);
        const char* badgeName = badge == FragmentBadge::Viewed ? "viewed"
            : badge == FragmentBadge::Broken ? "broken"
            : badge == FragmentBadge::BrokenButFixable ? "broken_fixable" : "unviewed";
        Json item = Json::object();
        item.set("id", entry.id);
        item.set("script", entry.script);
        item.set("title", stripTags(useEn || entry.titleJp.empty() ? entry.title : entry.titleJp));
        item.set("description", stripTags(useEn || entry.descriptionJp.empty() ? entry.description : entry.descriptionJp));
        Json prereqs = Json::array();
        for (int pid : entry.prereqs) prereqs.push(pid);
        item.set("prereqs", std::move(prereqs));
        item.set("prereqsOk", prereqsOk);
        item.set("read", flags.peekLocal(fmt("FragmentRead%02d", entry.id)) != 0);
        item.set("rawStatus", rawStatus);
        item.set("badge", static_cast<int>(badge));
        item.set("badgeName", badgeName);
        item.set("page", page);
        list.push(std::move(item));
    }
    return list;
}

// Meanings of `result` per screen:
//  Title:          0 start (continue the script)   -1 quit
//  ChapterPreview: 1 play                          0 back to title
//  ChapterScreen:  arg=0: 0 continue, 1 new tips, 2 all local tips
//                  arg=1: 0 continue, 1 fragments, 3/4 tips
//  Tips:           k >= 0 read tip k (index into `tips`)   -1 close
//  Fragments:      id >= 0 select fragment Id (1..52)      -1 close
//  Extras:         -1 close, 1 all tips (global), 2 cast review (after game clear)
//  Select:         index of the chosen option
//  LanguagePrompt: 1 English                       0 Japanese
void Game::uiDone(int result) {
    if (wait_ != Wait::Ui || historyReplayOpen_) return;
    if (ui_.kind == UiRequest::Select && (result < 0 || (size_t)result >= ui_.choices.size())) return;
    if (ui_.kind == UiRequest::Tips && result != -1 && !tipVisible(result, ui_.arg)) return;
    if (ui_.kind == UiRequest::Fragments && result != -1 && !fragmentVisible(result)) return;
    if (ui_.kind == UiRequest::Extras &&
        !(result == -1 || (result == 1 && canViewExtrasTips()) || (result == 2 && canCastReview()))) return;
    UiRequest req = ui_;
    ui_ = UiRequest();
    wait_ = Wait::None;
    switch (req.kind) {
    case UiRequest::Title:
        if (result < 0) { wait_ = Wait::Ended; return; }
        flags.setLocal("LOCALWORK_NO_RESULT", 0);
        stopAllAudio();
        music.clear();
        break;
    case UiRequest::ChapterPreview:
        flags.setLocal("LOCALWORK_NO_RESULT", result == 1 ? 1 : 0);
        break;
    case UiRequest::ChapterScreen:
        if (req.arg == 1) {
            if (result == 1 || result == 3 || result == 4) {
                flags.setLocal("TipsMode", result);
                flags.setLocal("LOCALWORK_NO_RESULT", 1);
            } else {
                flags.setLocal("TipsMode", 0);
                flags.setLocal("LOCALWORK_NO_RESULT", 0);
                chapterAudio_.reset();
                if (!chapterSnapshot_.isNull()) text.clear();
                chapterSnapshot_ = Json();
            }
        } else {
            if (result == 1 || result == 2) {
                flags.setLocal("TipsMode", result == 1 ? 4 : 3);
                flags.setLocal("LOCALWORK_NO_RESULT", 1);
            } else {
                flags.setLocal("LOCALWORK_NO_RESULT", 0);
                chapterAudio_.reset();
                if (!chapterSnapshot_.isNull()) text.clear();
                chapterSnapshot_ = Json();
            }
        }
        break;
    case UiRequest::Tips:
        fadeBgmForUi(0, 500);
        if (result >= 0) {
            text.clear();
            tipRead_ = TipRead{stack_.size() + 1, savingEnabled};
            savingEnabled = false;
            callScript(tips[result].script, "main");
        } else {
            flags.setLocal("TipsMode", req.arg == 2 ? 1 : 2);
            flags.setLocal("LOCALWORK_NO_RESULT", 1);
        }
        break;
    case UiRequest::Fragments:
        if (result >= 0) {
            const Fragment* entry = findFragment(result);
            if (!entry) return;
            text.clear();
            const std::string readKey = fmt("FragmentRead%02d", entry->id);
            const std::string statusKey = fmt("FragmentStatus%02d", entry->id);
            if (fragmentPrereqsMet(*entry)) {
                if (flags.getLocal(readKey) == 0)
                    flags.setLocal("LFragmentRead", flags.getLocal("LFragmentRead") + 1);
                flags.setLocal(readKey, 1);
                flags.setLocal(statusKey, 1);
                tipRead_ = TipRead{stack_.size() + 1, true};
                savingEnabled = false;
                callScript(entry->script, "main");
            } else {
                flags.setLocal(statusKey, 2);
                tipRead_ = TipRead{stack_.size() + 1, true};
                savingEnabled = false;
                callScript("kakera_miss", "main");
            }
        } else {
            flags.setLocal("TipsMode", 0);
            savingEnabled = true;
        }
        break;
    case UiRequest::Extras:
        if (result == 1) {
            flags.setLocal("TipsMode", 5);
            flags.setLocal("LOCALWORK_NO_RESULT", 1);
        } else if (result == 2) {
            callScript(std::string(profile_.castReviewScript), "main");
        } else {
            flags.setLocal("TipsMode", 0);
            flags.setLocal("LOCALWORK_NO_RESULT", 0);
            if (cur_.file == "flow" && hasBlock("flow", "Title")) {
                chapterAudio_.reset();
                fadeBgmForUi(0, 1000);
                jumpScript("flow", "Title");
            }
        }
        break;
    case UiRequest::Select:
        flags.setLocal("SelectResult", std::max(0, result));
        break;
    case UiRequest::LanguagePrompt:
        flags.setGlobal("GLanguage", result == 0 ? 0 : 1);
        break;
    case UiRequest::Movie: // Host completed, skipped or could not open the movie.
    case UiRequest::None: break;
    }
    runScript();
}

// ---------------------------------------------------------------- interpreter

void Game::runScript() {
    // Give the host a chance to process controls even on long runs of immediate commands.
    for (int n = 0; n < 256 && wait_ == Wait::None; ++n) {
        step();
        ++continuousSteps_;
    }
    if (pendingVoiceCut_ && (wait_ == Wait::Click || wait_ == Wait::Ended)) {
        const auto& cut = *pendingVoiceCut_;
        if (wait_ == Wait::Click && (cut.emptyPage || cut.pageGeneration != textPageGeneration_) &&
            (!text.jp.empty() || !text.en.empty()))
            stopVoices(&cut.voices);
        pendingVoiceCut_.reset();
    }
    if (wait_ != Wait::None) continuousSteps_ = 0;
    if (continuousSteps_ >= 2000000) {
        error("script did not stop running (endless loop?)");
        wait_ = Wait::Ended;
    }
}

void Game::step() {
    auto it = scripts_.find(cur_.file);
    if (it == scripts_.end() || cur_.pc < 0 || cur_.pc >= (int)it->second.code.size()) {
        ret();
        return;
    }
    const auto origin = cur_;
    const int depth = (int)stack_.size();
    const Instr& in = it->second.code[cur_.pc++];
    if (in.markedLine && !seeking) {
        auto& lines = read_[origin.file];
        if (lines.insert(in.line).second) {
            readDirty_ = true;
            if (skipping_ && !forceSkip_ && !flags.getGlobal("GSkipUnread")) setSkipping(false);
        }
    }
    instructionsRun++;
    switch (in.kind) {
    case Instr::Call: execCall(in.expr, nullptr); break;
    case Instr::If:
        // The engine treats only the value 1 as true.
        if (evalInt(in.expr) != 1) cur_.pc = in.jump;
        break;
    case Instr::Jump: cur_.pc = in.jump; break;
    case Instr::Decl:
        vars.declare(in.name, in.type == "char" || in.type == "string", in.size, (int)stack_.size());
        break;
    case Instr::Assign: {
        Variable* v = vars.get(in.target.name);
        if (!v) {
            // Assigning to a flag name (not used by the games, but cheap to support).
            if (flags.known(in.target.name)) flags.setLocal(in.target.name, evalInt(in.expr));
            else error("assignment to undeclared variable " + in.target.name);
            break;
        }
        int idx = in.target.args.empty() ? 0 : evalInt(in.target.args[0]);
        if (v->isString) {
            if (idx >= 0 && idx < (int)v->strs.size()) v->strs[idx] = evalStr(in.expr);
        } else if (idx >= 0 && idx < (int)v->ints.size()) {
            v->ints[idx] = evalInt(in.expr);
        }
        break;
    }
    case Instr::Return: ret(); break;
    }
    if (in.kind == Instr::Call && in.expr.name == "SavePoint" && !tipRead_) captureChapterSavePoint();
    if (onStep) onStep(origin, in, depth);
}

void Game::ret() {
    if (stack_.empty()) {
        MG_INFO("Script finished");
        wait_ = Wait::Ended;
        return;
    }
    cur_ = stack_.back();
    stack_.pop_back();
    vars.dropAbove((int)stack_.size());
    if (tipRead_ && stack_.size() < tipRead_->depth) {
        savingEnabled = tipRead_->previouslySavingEnabled;
        tipRead_.reset();
    }
    if (!chapterSnapshot_.isNull() && stack_.size() < chapterSnapshot_["stack"].size())
        chapterSnapshot_ = Json();
}

void Game::callScript(const std::string& file, const std::string& block) {
    std::string f = lower(file);
    auto it = scripts_.find(f);
    if (it == scripts_.end()) { error("script not found: " + file); return; }
    auto b = it->second.blocks.find(block);
    if (b == it->second.blocks.end()) { error("block not found: " + file + "/" + block); return; }
    stack_.push_back(cur_);
    cur_ = Frame{f, b->second};
}

void Game::jumpScript(const std::string& file, const std::string& block) {
    std::string f = lower(file);
    auto it = scripts_.find(f);
    if (it == scripts_.end()) { error("script not found: " + file); return; }
    auto b = it->second.blocks.find(block);
    if (b == it->second.blocks.end()) { error("block not found: " + file + "/" + block); return; }
    stack_.clear();
    vars.dropAbove(0);
    chapterSnapshot_ = Json();
    if (tipRead_) {
        savingEnabled = tipRead_->previouslySavingEnabled;
        tipRead_.reset();
    }
    cur_ = Frame{f, b->second};
}

void Game::shiftSection(const std::string& block) {
    auto it = scripts_.find(cur_.file);
    if (it == scripts_.end()) { error("script not found: " + cur_.file); return; }
    auto b = it->second.blocks.find(block);
    if (b == it->second.blocks.end()) { error("block not found: " + cur_.file + "/" + block); return; }
    cur_.pc = b->second;
}

void Game::execCall(const Expr& call, Value* result) {
    auto& table = commandTable();
    auto it = table.find(call.name);
    if (it == table.end()) {
        if (unknownCommands.insert(call.name).second) MG_WARN("Unknown command %s (ignored)", call.name.c_str());
        if (result) *result = Value();
        return;
    }
    Value v = it->second(*this, call.args);
    if (result) *result = std::move(v);
}

Value Game::eval(const Expr& e) {
    switch (e.kind) {
    case Expr::Null: return Value();
    case Expr::Int: return Value::of(e.ival);
    case Expr::Str: return Value::of(e.name);
    case Expr::Call: { Value v; execCall(e, &v); return v; }
    case Expr::Math: {
        int a = evalInt(e.args[0]), b = evalInt(e.args[1]);
        switch (e.op) {
        case MathOp::Eq: return Value::of(a == b ? 1 : 0);
        case MathOp::Ne: return Value::of(a != b ? 1 : 0);
        case MathOp::Le: return Value::of(a <= b ? 1 : 0);
        case MathOp::Ge: return Value::of(a >= b ? 1 : 0);
        case MathOp::Lt: return Value::of(a < b ? 1 : 0);
        case MathOp::Gt: return Value::of(a > b ? 1 : 0);
        case MathOp::Add: return Value::of(a + b);
        case MathOp::Sub: return Value::of(a - b);
        case MathOp::Mul: return Value::of(a * b);
        case MathOp::Div: return Value::of(b == 0 ? 0 : a / b);
        case MathOp::Mod: return Value::of(b == 0 ? 0 : a % b);
        }
        return Value();
    }
    case Expr::Var: {
        if (Variable* v = vars.get(e.name)) {
            int idx = e.args.empty() ? 0 : evalInt(e.args[0]);
            if (v->isString) return idx >= 0 && idx < (int)v->strs.size() ? Value::of(v->strs[idx]) : Value();
            return idx >= 0 && idx < (int)v->ints.size() ? Value::of(v->ints[idx]) : Value();
        }
        if (flags.known(e.name)) return Value::of(flags.getLocal(e.name));
        if (warnedUnknown_.insert(e.name).second) MG_WARN("Unknown variable %s (treated as 0)", e.name.c_str());
        return Value();
    }
    }
    return Value();
}

std::string Game::evalStr(const Expr& e) { return eval(e).asStr(); }

void Game::touchImage(const std::string& name) {
    if (onImage && !name.empty()) onImage(name);
    if (!trackAssets || name.empty()) return;
    assets.artset = flags.getGlobal("GArtStyle");
    assets.backgroundSet = flags.getGlobal("GBackgroundSet");
    assets.findImage(name, !english());
}

// Plain BGM operations apply to all flows. Mod operations update just the addressed one.
void Game::requestBgm(int slot, const std::string& name, int volume, double ms, int flow) {
    if (slot < 0 || slot >= kBgmCount) return;
    int max = std::clamp(flags.getGlobal("GAltBGMflowMaxNum"), 0, 64);
    for (int i = 0; i <= max; ++i) if (flow == -1 || flow == i)
        music[i][slot] = {name,"",volume,true};
    if (flow == -1 || flow == flags.getGlobal("GAltBGMflow"))
        playAudio(slot,bgmFolders(),name,volume,true,ms);
}

bool Game::forgetBgm(int slot, int flow) {
    for (auto& [key, tracks] : music) if (flow == -1 || key == flow) tracks.erase(slot);
    return flow == -1 || flow == flags.getGlobal("GAltBGMflow");
}

bool Game::selectAudioSet(int index) {
    if (index < 0 || index >= (int)audioSets.size()) return false;
    const auto& preset = audioSets[index];
    if (preset.bgm < 0 || preset.bgm >= (int)bgmSets.size() ||
        preset.se < 0 || preset.se >= (int)seSets.size()) return false;
    flags.setGlobal("GAudioSet", index+1);
    flags.setGlobal("GAltBGM",preset.bgm);
    flags.setGlobal("GAltBGMflow",preset.bgmFlow);
    flags.setGlobal("GAltSE",preset.se);
    flags.setGlobal("GAltSEflow",preset.seFlow);
    for (int s=0; s<kBgmCount; ++s) { audio_->stop(s,500); slots[s] = {}; }
    for (const auto& [s, track] : music[preset.bgmFlow])
        playAudio(s,bgmFolders(),track.name,track.scriptVolume,true,500);
    return true;
}

std::string Game::bgmFolders() {
    int i = flags.getGlobal("GAltBGM");
    return i >= 0 && i < (int)bgmSets.size() ? bgmSets[i] : "BGM";
}

std::string Game::seFolders() {
    int i = flags.getGlobal("GAltSE");
    return i >= 0 && i < (int)seSets.size() ? seSets[i] : "SE";
}

bool Game::isVoiceSlot(int slot) const {
    return (slot >= kVoiceBase && slot < kSeBase) ||
        (slot == kVoiceAliasSlot && voiceOwnsAliasSlot_);
}

float Game::slotVolume(int slot, int scriptVolume) {
    const char* type = slot < kVoiceBase ? "GBGMVolume" : isVoiceSlot(slot) ? "GVoiceVolume" : "GSEVolume";
    float v = std::clamp(scriptVolume / 128.0f, 0.0f, 1.0f) * std::clamp(flags.getGlobal(type), 0, 100) / 100.0f;
    return v;
}

void Game::playAudio(int slot, const std::string& folders, const std::string& name, int volume, bool loop,
                     double fadeInMs) {
    if (slot < 0 || slot >= kSystemBase) return;
    invalidateVoiceSlot(slot);
    std::string path = assets.findAudio(folders, name);
    if (onAudio) onAudio(slot, name, path);
    slots[slot] = SlotState{name, path, volume, loop};
    if (slot >= kVoiceBase && slot < kSeBase && !loop && fadeInMs == 0)
        audio_->playVoice(slot, path, slotVolume(slot, volume), false);
    else
        audio_->play(slot, path, slotVolume(slot, volume), loop, fadeInMs);
}

void Game::invalidateVoiceSlot(int slot) {
    if (slot < kVoiceBase || slot > kVoiceAliasSlot) return;
    if (slot == kVoiceAliasSlot) voiceOwnsAliasSlot_ = false;
    const int channel = slot - kVoiceBase;
    ++voiceGenerations_[channel];
    lipVoices_[channel] = {};
}

void Game::stopSlot(int slot, double fadeOutMs) {
    if (slot < 0 || slot >= kSystemBase) return;
    invalidateVoiceSlot(slot);
    slots[slot] = {};
    audio_->stop(slot, fadeOutMs);
}

void Game::stopVoices(const std::array<uint64_t, kVoiceChannelCount>* previous) {
    const int lastSlot = profile_.voiceSlotProtection && voiceOwnsAliasSlot_ ? kVoiceAliasSlot : kSeBase - 1;
    for (int slot = kVoiceBase; slot <= lastSlot; ++slot) {
        const int channel = slot - kVoiceBase;
        if (previous && ((*previous)[channel] != voiceGenerations_[channel] || slots[slot].path.empty())) continue;
        // The last voice request remains saveable after the reader cuts it.
        invalidateVoiceSlot(slot);
        audio_->stop(slot, 0);
    }
}

void Game::stopAllAudio() {
    pendingVoiceCut_.reset();
    voiceBatchOpen_ = false;
    stopHistoricalReplay();
    for (int slot = 0; slot < kSystemBase; ++slot) stopSlot(slot);
}

void Game::playVoice(int channel, const std::string& name, int volume, int lipCharacter) {
    if (channel < 0 || channel >= kVoiceChannelCount) {
        MG_WARN("Unsupported voice channel %d", channel);
        return;
    }
    const int slot = kVoiceBase + channel;
    const bool protect = profile_.voiceSlotProtection;
    if (skipping()) {
        if (!seeking && !name.empty() && (!protect || !assets.findAudio("voice", name).empty()))
            text.registerVoice({name, channel, volume});
        return;
    }
    const std::string path = protect && name.empty() ? std::string() : assets.findAudio("voice", name);
    if (onAudio) onAudio(slot, name, path);
    if (protect) {
        // An unresolved cue cannot displace a playing or preparing request.
        if (path.empty()) return;
        if (!voiceBatchOpen_ && !flags.getGlobal("GCutVoiceOnClick")) {
            // The backend replaces this slot atomically. Retire only the other slots
            // belonging to the previous batch, including slot 14 only when voice owns it.
            for (int old = kVoiceBase; old <= kVoiceAliasSlot; ++old) {
                if (old != slot && isVoiceSlot(old) && !slots[old].path.empty()) stopSlot(old);
            }
        }
        voiceBatchOpen_ = true;
    }
    invalidateVoiceSlot(slot);
    if (slot == kVoiceAliasSlot) voiceOwnsAliasSlot_ = true;
    slots[slot] = {name, path, volume, false};

    const int layer = scene.layerForCharacter(lipCharacter);
    const bool lips = !path.empty() && layer >= 0 && !seeking && canAnimateMouth() &&
        resolveCharacterImages(scene.layers[layer]).complete;
    if (lips) {
        for (auto& voice : lipVoices_)
            if (voice.character == lipCharacter) voice = {};
        lipVoices_[channel] = {lipCharacter, layer, scene.layers[layer].lipLayerGeneration,
                               voiceGenerations_[channel], 0, true};
    }
    audio_->playVoice(slot, path, slotVolume(slot, volume), lips);
    if (!seeking && !path.empty()) text.registerVoice({name, channel, volume});
}

void Game::bindCharacter(int layer, int character, const std::string& prefix, const std::string& expression) {
    scene.bindLip(layer, character, prefix, expression, ++nextLayerGeneration_);
}

bool Game::currentLipVoice(int channel) const {
    const auto& voice = lipVoices_[channel];
    if (voice.layer < 0 || voice.slotGeneration != voiceGenerations_[channel]) return false;
    const Layer& layer = scene.layers[voice.layer];
    return layer.active && !layer.removeWhenDone && !layer.tex.empty() && layer.lipChar == voice.character &&
        layer.lipLayerGeneration == voice.layerGeneration;
}

bool Game::canAnimateMouth() {
    return flags.getGlobal("GArtStyle") == 0 && lipSyncEnabled() && !skipping();
}

bool Game::hasActiveLipVoice() const {
    for (int channel = 0; channel < kVoiceChannelCount; ++channel)
        if (lipVoices_[channel].needsSample && currentLipVoice(channel)) return true;
    return false;
}

bool Game::refreshLipSync() {
    const bool animate = canAnimateMouth();
    for (int channel = 0; channel < kVoiceChannelCount; ++channel) {
        auto& voice = lipVoices_[channel];
        if (!currentLipVoice(channel)) {
            voice = {};
            continue;
        }
        voice.mouth = 0;
        voice.needsSample = false;
        if (!animate) continue;
        const int slot = kVoiceBase + channel;
        // The wait signal can drop during a focus or history pause. Hide the mouth and stop
        // polling until the host draws again. A replacement always takes a new slot generation.
        if (!audio_->playing(slot)) continue;
        // Preparation retains the request but yields no positive PCM peak.
        if (!resolveCharacterImages(scene.layers[voice.layer]).complete) continue;
        voice.needsSample = true;
        const float peak = audio_->level(slot);
        if (std::isfinite(peak)) voice.mouth = peak > 0.7f ? 2 : peak > 0.3f ? 1 : 0;
    }
    return hasActiveLipVoice();
}

const Layer::CharacterImages& Game::resolveCharacterImages(Layer& layer) {
    auto& images = layer.lipImages;
    assets.artset = flags.getGlobal("GArtStyle");
    assets.backgroundSet = flags.getGlobal("GBackgroundSet");
    const int art = assets.artset;
    const bool japanese = !english();
    const std::string folders = art >= 0 && art < (int)assets.artsets.size() ?
        assets.artsets[art].folders : std::string();
    if (images.art == art && images.background == assets.backgroundSet &&
        images.japanese == japanese && images.folders == folders) return images;
    if (seeking || (assets.isSeeking && assets.isSeeking())) return images;

    images = {};
    images.art = art;
    images.background = assets.backgroundSet;
    images.japanese = japanese;
    images.folders = folders;
    auto resolve = [&](std::string name, bool exact) {
        LayerImage result;
        result.name = std::move(name);
        result.path = assets.findImageQuiet(result.name, japanese, &result.folder, exact);
        return result;
    };
    for (int i = 0; i < 3; ++i) images.mouth[i] = resolve(layer.lipPrefix + std::to_string(i), true);
    const std::string original = layer.lipPrefix + layer.expression;
    if (art == 0 && layer.expression.size() == 1 && layer.expression[0] >= '0' && layer.expression[0] <= '2')
        images.expression = images.mouth[layer.expression[0] - '0'];
    else
        images.expression = resolve(original, false);
    const auto& base = images.mouth[0];
    images.complete = !base.path.empty() &&
        std::all_of(images.mouth.begin() + 1, images.mouth.end(), [&](const LayerImage& frame) {
            return !frame.path.empty() && frame.folder == base.folder;
        });
    return images;
}

LayerImage Game::resolveLayerImage(int index, bool lips) {
    Layer* layer = scene.layer(index);
    if (!layer || !layer->active || layer->tex.empty()) return {};
    if (layer->lipPrefix.empty() || layer->expression.empty()) {
        assets.artset = flags.getGlobal("GArtStyle");
        assets.backgroundSet = flags.getGlobal("GBackgroundSet");
        LayerImage image;
        image.name = layer->tex;
        image.path = assets.findImage(image.name, !english(), &image.folder);
        return image;
    }

    const auto& images = resolveCharacterImages(*layer);
    const LayerImage* selected = &images.expression;
    if (lips && canAnimateMouth() && images.complete) {
        int mouth = 0;
        for (int channel = 0; channel < kVoiceChannelCount; ++channel) {
            const auto& voice = lipVoices_[channel];
            if (voice.layer == index && currentLipVoice(channel)) {
                mouth = voice.mouth;
                break;
            }
        }
        selected = &images.mouth[mouth];
    } else if (selected->path.empty()) {
        for (const auto& candidate : images.mouth) {
            if (candidate.path.empty()) continue;
            selected = &candidate;
            break;
        }
    }

    LayerImage image = *selected;
    for (const auto* fallback : {&images.expression, &images.mouth[0], &images.mouth[1], &images.mouth[2]}) {
        if (!fallback->path.empty() && fallback->path != image.path) {
            image.fallbackPath = fallback->path;
            break;
        }
    }
    return image;
}

bool Game::startHistoricalReplay(size_t historyIndex) {
    if (historyIndex >= text.history.size() || seeking || ended()) return false;
    const auto& voices = text.history[historyIndex].voices;
    if (voices.empty()) return false;
    const bool wasOpen = historyReplayOpen_;
    stopHistoricalReplay();
    historyReplayOpen_ = true;
    for (const auto& batch : voices) {
        // Within a script line the newest request on each channel wins. Stage at most the two
        // available history channels together, then continue with the remaining distinct voices.
        std::array<size_t, kVoiceChannelCount> latest;
        latest.fill(batch.size());
        for (size_t i = 0; i < batch.size(); ++i) {
            const int channel = batch[i].channel;
            if (channel >= 0 && channel < kVoiceChannelCount) latest[channel] = i;
        }
        HistoryVoiceBatch wave;
        for (size_t i = 0; i < batch.size(); ++i) {
            const HistoryVoice& cue = batch[i];
            if (cue.channel < 0 || cue.channel >= kVoiceChannelCount || latest[cue.channel] != i || cue.name.empty()) continue;
            wave.push_back(cue);
            if (wave.size() == kHistorySlotCount) {
                historyWaves_.push_back(std::move(wave));
                wave.clear();
            }
        }
        if (!wave.empty()) historyWaves_.push_back(std::move(wave));
    }
    updateHistoryReplay();
    if (historyReplayPending()) return true;
    historyReplayOpen_ = wasOpen;
    return false;
}

void Game::pollHistoricalReplay() {
    if (historyReplayOpen_) updateHistoryReplay();
}

bool Game::historyReplayPending() const {
    return !historyWaves_.empty() ||
        std::any_of(historySlots_.begin(), historySlots_.end(), [](bool active) { return active; });
}

void Game::updateHistoryReplay() {
    for (int i = 0; i < kHistorySlotCount; ++i)
        if (historySlots_[i] && !audio_->playing(kSystemBase + i)) historySlots_[i] = false;
    if (std::any_of(historySlots_.begin(), historySlots_.end(), [](bool active) { return active; })) return;
    while (!historyWaves_.empty()) {
        HistoryVoiceBatch wave = std::move(historyWaves_.front());
        historyWaves_.pop_front();
        size_t i = 0;
        for (const auto& cue : wave) {
            std::string path = assets.findAudio("voice", cue.name);
            if (path.empty()) continue;
            const int slot = kSystemBase + static_cast<int>(i);
            audio_->play(slot, path, slotVolume(kVoiceBase, cue.volume), false, 0);
            if (audio_->playing(slot)) {
                historyVolumes_[i] = cue.volume;
                historySlots_[i++] = true;
            }
        }
        if (i != 0) return;
    }
}

void Game::stopHistoricalReplay() {
    historyReplayOpen_ = false;
    historyWaves_.clear();
    for (int i = 0; i < kHistorySlotCount; ++i) {
        if (!historySlots_[i]) continue;
        historySlots_[i] = false;
        audio_->stop(kSystemBase + i, 0);
    }
}

} // namespace mg
