// Save / load. Saves are JSON files in the save dir: save_<slot>.json.
#include <filesystem>
namespace fs = std::filesystem;

#include <cmath>
#include <ctime>
#include <fstream>
#include <limits>
#include <sstream>

#include "game.h"
#include "util.h"

namespace mg {
namespace {

Json layerToJson(const Layer& l) {
    Json j = Json::object();
    j.set("tex", l.tex);
    j.set("x", (double)l.x.to);
    j.set("y", (double)l.y.to);
    j.set("scale", (double)l.scale.to);
    j.set("alpha", (double)l.alpha.to);
    j.set("angle", (double)l.angle.to);
    j.set("priority", l.priority);
    j.set("centered", l.centered);
    j.set("shader", l.shader);
    j.set("filter", l.filter);
    j.set("filterAlpha", l.filterAlpha);
    j.set("lipChar", l.lipChar);
    j.set("lipPrefix", l.lipPrefix);
    j.set("expression", l.expression);
    j.set("originX", (double)l.originX); j.set("originY", (double)l.originY);
    return j;
}

void layerFromJson(Layer& l, const Json& j) {
    l.reset();
    l.active = true;
    l.tex = j["tex"].str("");
    l.x.set((float)j["x"].num());
    l.y.set((float)j["y"].num());
    l.scale.set((float)j["scale"].num(1));
    l.alpha.set((float)j["alpha"].num(1));
    l.angle.set((float)j["angle"].num());
    l.priority = j["priority"].integer();
    l.centered = j["centered"].boolean(true);
    l.shader = j["shader"].integer();
    l.filter = j["filter"].str("");
    l.filterAlpha = j["filterAlpha"].integer(256);
    l.lipChar = j["lipChar"].integer(-1);
    l.lipPrefix = j["lipPrefix"].str("");
    l.expression = j["expression"].str("");
    l.originX = (float)j["originX"].num(); l.originY = (float)j["originY"].num();
}

// Optional v2 fields. Old saves have just the two format strings.
Json layoutToJson(const WindowLayout& w) {
    Json a=Json::array(); a.push(w.nameFormat);
    for (int n : {w.x,w.y,w.w,w.h,w.marginL,w.marginT,w.marginR,w.marginB,w.fontId,w.charSpacing,w.lineSpacing,w.fontSize}) a.push(n);
    return a;
}
void restoreLayout(WindowLayout& w, const Json& a) {
    if (a.type()!=Json::Array || a.size()!=13) return;
    w.nameFormat=a[0].str(); int i=1;
    for (int* n : {&w.x,&w.y,&w.w,&w.h,&w.marginL,&w.marginT,&w.marginR,&w.marginB,&w.fontId,&w.charSpacing,&w.lineSpacing,&w.fontSize}) *n=a[i++].integer();
}

Json flagsToJson(const std::map<int, int>& m) {
    Json j = Json::object();
    for (auto& [k, v] : m) j.set(std::to_string(k), v);
    return j;
}

std::string firstWords(const std::string& s) {
    std::string t;
    for (size_t i = 0; i < s.size() && t.size() < 90; i++) {
        if (s[i] == '<') { size_t e = s.find('>', i); if (e != std::string::npos) { i = e; continue; } }
        t += s[i] == '\n' ? ' ' : s[i];
    }
    // Do not truncate in the middle of a UTF-8 sequence.
    if (!t.empty()) t.resize(visiblePrefix(t, std::max(0, visibleLength(t) - (t.size() >= 90 ? 1 : 0))));
    return t;
}

Json strings(const std::vector<std::string>& items) {
    Json out = Json::array();
    for (auto& s : items) out.push(s);
    return out;
}

void restoreStrings(const Json& j, std::vector<std::string>& v) {
    v.clear();
    for (auto& s : j.items()) v.push_back(s.str());
}

} // namespace

Json Game::makeSnapshot() {
    Json j = Json::object();
    j.set("version", 2);
    j.set("dataId", dataId_);
    // Resume at the OutputLine being executed (its pc was already advanced).
    Json stack = Json::array();
    for (auto& f : stack_) {
        Json fr = Json::object();
        fr.set("file", f.file);
        fr.set("pc", f.pc);
        stack.push(fr);
    }
    j.set("stack", stack);
    j.set("file", cur_.file);
    j.set("pc", cur_.pc - 1);
    j.set("flags", flagsToJson(flags.local()));
    Json vars = Json::object();
    for (auto& [name, v] : this->vars.all()) {
        Json vj = Json::object();
        vj.set("scope", v.scope);
        vj.set("string", v.isString);
        Json vals = Json::array();
        if (v.isString) for (auto& s : v.strs) vals.push(s);
        else for (int i : v.ints) vals.push(i);
        vj.set("values", vals);
        vars.set(name, vj);
    }
    j.set("vars", vars);
    Json layers = Json::object();
    for (int i = 0; i < kLayerCount; i++) {
        const Layer& l = scene.layers[i];
        if (l.active && !l.removeWhenDone && !l.tex.empty()) layers.set(std::to_string(i), layerToJson(l));
    }
    j.set("bg", scene.bg.tex);
    j.set("layers", layers);
    if (scene.face.active && !scene.face.removeWhenDone) j.set("face", layerToJson(scene.face));
    if (scene.film.active && !scene.film.removeWhenDone) {
        Json f = Json::object();
        f.set("type", scene.film.type);
        f.set("r", scene.film.r);
        f.set("g", scene.film.g);
        f.set("b", scene.film.b);
        f.set("style", scene.film.style);
        f.set("power", (double)scene.film.power.to);
        j.set("film", f);
    }
    Json bgm = Json::object();
    for (int s = kBgmBase; s < kBgmBase + kBgmCount; s++)
        if (!slots[s].name.empty()) {
            Json b = Json::object();
            b.set("name", slots[s].name);
            b.set("volume", slots[s].scriptVolume);
            bgm.set(std::to_string(s), b);
        }
    j.set("bgm", bgm);
    Json voices = Json::array();
    for (int slot = kVoiceBase; slot < kSeBase; ++slot) {
        const auto& voice = slots[slot];
        if (voice.name.empty() || voice.path.empty()) continue;
        Json item = Json::object();
        item.set("channel", slot - kVoiceBase);
        item.set("name", voice.name);
        item.set("volume", voice.scriptVolume);
        voices.push(std::move(item));
    }
    if (voices.size()) j.set("voices", std::move(voices));
    Json tracking = Json::array();
    for (auto& [flow, channel] : music) for (auto& [s, track] : channel) {
        Json item = Json::array();
        item.push(flow); item.push(s); item.push(track.name); item.push(track.scriptVolume);
        tracking.push(item);
    }
    j.set("tracking", tracking);
    Json sets = Json::array();
    for (auto& preset : audioSets) {
        Json item = Json::array();
        item.push(preset.name); item.push(preset.bgm); item.push(preset.bgmFlow);
        item.push(preset.se); item.push(preset.seFlow); sets.push(item);
    }
    j.set("audioSets", sets);
    j.set("speedOverride", speedOverride);
    j.set("savePointJp", savePointJp);
    j.set("savePointEn", savePointEn);
    if (messageColor.enabled) {
        Json mc = Json::object();
        mc.set("enabled", true);
        mc.set("r", messageColor.r);
        mc.set("g", messageColor.g);
        mc.set("b", messageColor.b);
        j.set("messageColor", std::move(mc));
    }
    if (!windowBg.empty()) j.set("windowBg", windowBg);
    if (activeFragment.active) {
        Json af = Json::object();
        af.set("cubemap", activeFragment.cubemap);
        af.set("name", activeFragment.name);
        j.set("fragment", std::move(af));
    }
    return j;
}

void Game::takeSnapshot() {
    snapshot_ = makeSnapshot();
    snapshotsTaken++;
}

std::string Game::stateDigestInput() { return makeSnapshot().dump(); }

void Game::addResumeState(Json& j) {
    j.set("pc", cur_.pc);
    j.set("advLayout",layoutToJson(adv_));
    j.set("nvlLayout",layoutToJson(nvl_));
    j.set("mixedLayout",layoutToJson(nvlInAdv_));
    j.set("skip", skipEnabled);
    j.set("interface", interfaceEnabled);
    j.set("advFormat", adv_.nameFormat);
    j.set("nvlFormat", nvl_.nameFormat);
    j.set("bgmSets", strings(bgmSets));
    j.set("seSets", strings(seSets));
    Json art = Json::array();
    for (auto& a : assets.artsets) art.push(strings({a.name, a.nameJp, a.folders}));
    j.set("art", art);
    j.set("aspect", (double)aspect_);
    j.set("guiX", (double)guiX_);
}

void Game::captureChapterSavePoint() {
    // The script is already positioned after SavePoint. Resume from here so SetDay and
    // the chapter dispatcher run against the original local flags and return addresses.
    Json record = makeSnapshot();
    addResumeState(record);
    record.set("chapterEnd", true);
    record.set("jp", savePointJp);
    record.set("en", savePointEn);
    record.set("mode", LineNormal);
    record.set("windowAlpha", (double)scene.windowAlpha.to);
    record.set("input", inputEnabled);
    record.set("saving", savingEnabled);
    chapterSnapshot_ = validSave(record) ? std::move(record) : Json();
}

bool Game::canSave() const {
    if (!savingEnabled || tipRead_ || historyReplayOpen_) return false;
    if (wait_ == Wait::Ui)
        return ui_.kind == UiRequest::ChapterScreen && inputEnabled && !chapterSnapshot_.isNull();
    return !snapshot_.isNull();
}

bool Game::canSaveAtClick() const {
    if (!savingEnabled || !inputEnabled || saveDir.empty() || tipRead_ || historyReplayOpen_) return false;
    if (wait_ == Wait::Ui) return canSave();
    return wait_ == Wait::Click && !text.typing(now_);
}

bool Game::saveAtClick(const std::string& slot) {
    if (!canSaveAtClick() || slot.empty()) return false;
    if (wait_ == Wait::Ui) return save(slot);

    Json previous = std::move(snapshot_);
    takeSnapshot();
    auto& page = snapshot_;
    addResumeState(page);
    page.set("click", true);
    page.set("jp", text.jp);
    page.set("en", text.en);
    page.set("mode", text.lastMode());
    page.set("clearAtInput", clearAtInput_);
    if (save(slot)) return true;
    snapshot_ = std::move(previous);
    return false;
}

bool Game::save(const std::string& slot) {
    if (!canSave() || saveDir.empty() || slot.empty()) return false;
    if (wait_ == Wait::Ui)
        return writeSave(slot, chapterSnapshot_, chapterSnapshot_[english() ? "en" : "jp"].str());

    const std::string& chapter = english() ? savePointEn : savePointJp;
    return writeSave(slot, snapshot_,
        (chapter.empty() ? std::string() : chapter + ": ") + firstWords(english() ? text.en : text.jp));
}

bool Game::writeSave(const std::string& slot, Json j, const std::string& description) {
    j.set("time", (double)std::time(nullptr));
    j.set("description", description);
    std::error_code ec;
    fs::create_directories(fs::u8path(saveDir), ec);
    std::string path = saveDir + "/save_" + slot + ".json";
    std::ofstream f(fs::u8path(path + ".tmp"), std::ios::binary | std::ios::trunc);
    f << j.dump();
    f.close();
    if (f) fs::rename(fs::u8path(path + ".tmp"), fs::u8path(path), ec);
    if (!f || ec) {
        MG_ERROR("Could not write %s", path.c_str());
        return false;
    }
    saveGlobals();
    MG_INFO("Saved slot %s", slot.c_str());
    return true;
}

static std::string manualSlot(int value) {
    if (value < 0 || value > 30) return {};
    return fmt("%02d", std::max(1, value));
}

bool Game::saveManual(int value) { return saveAtClick(manualSlot(value)); }
bool Game::loadManual(int value) { return load(manualSlot(value)); }

Json Game::manualSaves() {
    Json list = Json::array();
    for (int slot = 1; slot <= 30; ++slot) {
        const SaveInfo info = saveInfo(manualSlot(slot));
        Json item = Json::object();
        item.set("slot", info.slot);
        item.set("exists", info.exists);
        item.set("description", info.description);
        item.set("time", (double)info.time);
        list.push(std::move(item));
    }
    return list;
}

bool Game::validSave(const Json& record) const {
    auto validFrame = [&](const Json& frame) {
        auto file = scripts_.find(frame["file"].str());
        const double pc = frame["pc"].num(-1);
        return file != scripts_.end() && pc >= 0 && pc < file->second.code.size() && std::floor(pc) == pc;
    };
    if (record["version"].num() != 2 || record["dataId"].str() != dataId_ || !validFrame(record) ||
        record["stack"].type() != Json::Array || record["flags"].type() != Json::Object ||
        record["vars"].type() != Json::Object) return false;
    for (const auto& frame : record["stack"].items()) if (!validFrame(frame)) return false;
    if (record.has("chapterEnd")) {
        if (record["chapterEnd"].type() != Json::Bool || !record["chapterEnd"].boolean() ||
            record["click"].boolean() || record["pc"].integer() == 0) return false;
        const auto& code = scripts_.at(record["file"].str()).code;
        const auto& previous = code[record["pc"].integer() - 1];
        if (previous.kind != Instr::Call || previous.expr.name != "SavePoint") return false;
        const double window = record["windowAlpha"].num(-1);
        if (!(window >= 0 && window <= 1)) return false;
    }
    if (record["click"].boolean() || record["chapterEnd"].boolean()) {
        const double mode = record["mode"].num(-1);
        if (!(mode >= 0 && mode <= LineWaitThenContinue && std::floor(mode) == mode) ||
            record["en"].type() != Json::String || record["jp"].type() != Json::String) return false;
    }
    return true;
}

SaveInfo Game::saveInfo(const std::string& slot) {
    SaveInfo info;
    info.slot = slot;
    if (saveDir.empty() || slot.empty()) return info;
    std::ifstream f(fs::u8path(saveDir + "/save_" + slot + ".json"), std::ios::binary);
    if (!f) return info;
    std::stringstream ss;
    ss << f.rdbuf();
    std::string error;
    Json j = Json::parse(ss.str(), &error);
    if (!error.empty() || !validSave(j)) return info;
    info.exists = true;
    const double time = j["time"].num();
    if (time >= 0 && time < (double)std::numeric_limits<long long>::max())
        info.time = (long long)time;
    info.description = j["description"].str("");
    return info;
}

bool Game::load(const std::string& slot) {
    if (saveDir.empty() || slot.empty()) return false;
    std::ifstream f(fs::u8path(saveDir + "/save_" + slot + ".json"), std::ios::binary);
    if (!f) return false;
    std::stringstream ss;
    ss << f.rdbuf();
    std::string err;
    Json j = Json::parse(ss.str(), &err);
    std::string file = j["file"].str("");
    if (!err.empty() || !validSave(j)) {
        MG_ERROR("Save %s is unreadable or from another game (%s)", slot.c_str(), err.c_str());
        return false;
    }
    const bool chapter = j["chapterEnd"].boolean();
    const bool click = j["click"].boolean();
    stopAllAudio();
    chapterAudio_.reset();
    tipRead_.reset();
    chapterSnapshot_ = chapter ? j : Json();
    if (click || chapter) {
        adv_.nameFormat = j["advFormat"].str();
        nvl_.nameFormat = j["nvlFormat"].str();
        restoreLayout(adv_,j["advLayout"]);
        restoreLayout(nvl_,j["nvlLayout"]);
        restoreLayout(nvlInAdv_,j["mixedLayout"]);
        restoreStrings(j["bgmSets"], bgmSets);
        restoreStrings(j["seSets"], seSets);
        assets.artsets.clear();
        for (auto& a : j["art"].items()) assets.artsets.push_back({a[0].str(),a[1].str(),a[2].str()});
        aspect_ = (float)j["aspect"].num(0.75);
        guiX_ = (float)j["guiX"].num();
    }
    music.clear(); audioSets.clear();
    for (auto& v : j["tracking"].items()) {
        int s = v[1].integer(-1);
        if (s >= 0 && s < kBgmCount) music[v[0].integer()][s] = {v[2].str(),"",v[3].integer(),true};
    }
    for (auto& v : j["audioSets"].items())
        audioSets.push_back({v[0].str(),v[1].integer(),v[2].integer(),v[3].integer(),v[4].integer()});
    // Script position.
    stack_.clear();
    for (auto& fr : j["stack"].items()) stack_.push_back(Frame{fr["file"].str(""), fr["pc"].integer()});
    cur_ = Frame{file, j["pc"].integer()};
    flags.local().clear();
    for (auto& [k, v] : j["flags"].members()) flags.local()[std::atoi(k.c_str())] = v.integer();
    vars.clear();
    for (auto& [name, vj] : j["vars"].members()) {
        auto& items = vj["values"].items();
        vars.declare(name, vj["string"].boolean(), (int)items.size(), vj["scope"].integer());
        Variable* v = vars.get(name);
        for (size_t i = 0; i < items.size(); i++) {
            if (v->isString) v->strs[i] = items[i].str("");
            else v->ints[i] = items[i].integer();
        }
    }
    // Scene generations are rebuilt independently of the restored audio references.
    const int serial = scene.transition.serial;
    scene = Scene();
    scene.transition.serial = serial + 1;
    scene.bg.tex = j["bg"].str("black");
    for (auto& [k, lj] : j["layers"].members()) {
        int i = std::atoi(k.c_str());
        if (i >= 0 && i < kLayerCount) {
            auto& layer = scene.layers[i];
            layerFromJson(layer, lj);
            bindCharacter(i, layer.lipChar, layer.lipPrefix, layer.expression);
        }
    }
    if (j.has("face")) layerFromJson(scene.face, j["face"]);
    if (j.has("film")) {
        const Json& fj = j["film"];
        scene.drawFilm(fj["type"].integer(), fj["r"].integer(), fj["g"].integer(), fj["b"].integer(),
                       (float)fj["power"].num(), fj["style"].integer(), now_, 0);
    }
    speedOverride = j["speedOverride"].integer(-1);
    savePointJp = j["savePointJp"].str("");
    savePointEn = j["savePointEn"].str("");
    messageColor = {};
    if (j.has("messageColor")) {
        const Json& mc = j["messageColor"];
        messageColor.enabled = mc["enabled"].boolean(false);
        messageColor.r = mc["r"].integer(255);
        messageColor.g = mc["g"].integer(255);
        messageColor.b = mc["b"].integer(255);
    }
    windowBg = j["windowBg"].str("");
    activeFragment = {};
    if (j.has("fragment")) {
        const Json& af = j["fragment"];
        activeFragment.active = true;
        activeFragment.cubemap = af["cubemap"].str("");
        activeFragment.name = af["name"].str("");
    }
    text = TextBox();
    ui_ = UiRequest();
    wait_ = Wait::None;
    waitSlot_ = -1;
    clearSkipping();
    setAuto(false);
    continuousSteps_ = 0;
    clearAtInput_ = j["clearAtInput"].boolean(j["mode"].integer() == LineNormal);
    if (flags.getLocal("NVL_in_ADV") || flags.getGlobal("GLinemodeSp") != 0) syncTextMode();
    inputEnabled = savingEnabled = skipEnabled = interfaceEnabled = true;
    snapshot_ = Json();
    if (click || chapter) {
        text.restore(j["jp"].str(), j["en"].str(), j["mode"].integer());
        skipEnabled = j["skip"].boolean(true);
        interfaceEnabled = j["interface"].boolean(true);
    }
    if (click) {
        wait_ = Wait::Click;
        slowSkipAt_ = now_;
        snapshot_ = j;
    }
    if (chapter) {
        scene.windowAlpha.set((float)j["windowAlpha"].num());
        inputEnabled = j["input"].boolean(true);
        savingEnabled = j["saving"].boolean(true);
    }
    for (const auto& [key, bgm] : j["bgm"].members()) {
        if (key.size() == 1 && key[0] >= '0' && key[0] < '0' + kBgmCount)
            playAudio(key[0] - '0', bgmFolders(), bgm["name"].str(), bgm["volume"].integer(), true, 0);
    }
    // Missing in older format-2 files. Play directly so that loading registers no history
    // voices and owns no lip slot, even when the corresponding character is on screen.
    for (const auto& voice : j["voices"].items()) {
        const double channel = voice["channel"].num(-1);
        const auto& name = voice["name"].str();
        if (channel >= 0 && channel < kVoiceCount && std::floor(channel) == channel && !name.empty()) {
            const double volume = voice["volume"].num();
            if (volume >= std::numeric_limits<int>::min() && volume <= std::numeric_limits<int>::max())
                playAudio(kVoiceBase + (int)channel, "voice", name, (int)volume, false, 0);
        }
    }
    MG_INFO("Loaded slot %s (%s:%d)", slot.c_str(), file.c_str(), cur_.pc);
    return true;
}

} // namespace mg
