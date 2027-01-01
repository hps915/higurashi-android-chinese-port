#include <jni.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdio>
#include <iterator>
#include <list>
#include <stdexcept>
#include <memory>
#include <optional>
#include <string_view>
#include <unordered_map>
#include "chapter_profile.h"
#include "game.h"
#include "profiles.h"

namespace {
using namespace mg;
std::string utf8(JNIEnv* e, jbyteArray b) {
    if (!b) return {};
    std::string out(e->GetArrayLength(b), '\0');
    e->GetByteArrayRegion(b, 0, (jsize)out.size(), reinterpret_cast<jbyte*>(out.data()));
    return out;
}
jbyteArray bytes(JNIEnv* e, const std::string& s) {
    auto b = e->NewByteArray((jsize)s.size());
    if (b) e->SetByteArrayRegion(b, 0, (jsize)s.size(), reinterpret_cast<const jbyte*>(s.data()));
    return b;
}

template <typename V>
class LruMap {
    using Entry = std::pair<std::string, V>;
    using List = std::list<Entry>;
    size_t cap_;
    List order_;
    std::unordered_map<std::string_view, typename List::iterator> index_;
public:
    explicit LruMap(size_t cap) : cap_(cap) {}
    V* find(std::string_view key) {
        auto it = index_.find(key);
        if (it == index_.end()) return nullptr;
        order_.splice(order_.begin(), order_, it->second);
        return &it->second->second;
    }
    V& put(const std::string& key, V value) {
        auto it = index_.find(key);
        if (it != index_.end()) {
            it->second->second = std::move(value);
            order_.splice(order_.begin(), order_, it->second);
            return it->second->second;
        }
        if (order_.size() >= cap_) {
            index_.erase(order_.back().first);
            order_.pop_back();
        }
        order_.emplace_front(key, std::move(value));
        index_.emplace(order_.front().first, order_.begin());
        return order_.front().second;
    }
    void clear() {
        index_.clear();
        order_.clear();
    }
};

// Zero-DOM JSON emitter writing directly into a reusable std::string.
struct JsonWriter {
    std::string& buf;
    explicit JsonWriter(std::string& out) : buf(out) {}
    void comma() {
        if (!buf.empty()) {
            const char back = buf.back();
            if (back != '{' && back != '[' && back != ':') buf.push_back(',');
        }
    }
    void objBegin() { comma(); buf.push_back('{'); }
    void objEnd() { buf.push_back('}'); }
    void arrBegin() { comma(); buf.push_back('['); }
    void arrEnd() { buf.push_back(']'); }
    void key(std::string_view k) {
        comma();
        buf.push_back('"');
        buf.append(k);
        buf.append("\":");
    }
    void rawVal(std::string_view v) { buf.append(v); }
    void val(bool b) { buf.append(b ? "true" : "false"); }
    void val(int n) { appendJsonInt(buf, n); }
    void val(long long n) { appendJsonInt(buf, n); }
    void val(double d) {
        if (std::isfinite(d) && std::floor(d) == d && std::fabs(d) < 1e15) {
            appendJsonInt(buf, static_cast<long long>(d));
        } else {
            char b[32];
            const int n = std::snprintf(b, sizeof b, "%.9g", d);
            if (n > 0) buf.append(b, static_cast<size_t>(n));
            else buf.append("0");
        }
    }
    void val(std::string_view s) { appendJsonString(buf, s); }
    void item(bool b) { comma(); val(b); }
    void item(int n) { comma(); val(n); }
    void item(double d) { comma(); val(d); }
    void item(std::string_view s) { comma(); val(s); }
    void field(std::string_view k, bool b) { key(k); val(b); }
    void field(std::string_view k, int n) { key(k); val(n); }
    void field(std::string_view k, double d) { key(k); val(d); }
    void field(std::string_view k, std::string_view s) { key(k); val(s); }
    void fieldRaw(std::string_view k, std::string_view v) { key(k); rawVal(v); }
};

// This object and all of its callbacks run on one host thread.
struct Host {
    JNIEnv* env;
    jobject peer;
    jmethodID resolve, sound, active, pending, voiceLevel;
    bool seeking = false;
    bool historyMode = false;
    LruMap<std::string> mediaCache{16384};
    LruMap<LayerImage> imageCache{2048};
    int imageArt = -1, imageBackground = -1;
    bool imageJapanese = false, imageArtRegistered = false;
    std::string imageFolders;
    std::string lastRender, renderBuf;
    std::vector<std::string> warmBuf;
    std::string stripBuf;
    enum ConfigType { Integer, Toggle, ActiveMode, Percent, PresetIndex };
    struct ConfigField { const char* json; const char* flag; ConfigType type; };
    static constexpr ConfigField configFields[] = {
        {"level", "GCensor", Integer}, {"advSetting", "GADVMode", ActiveMode},
        {"art", "GArtStyle", Integer}, {"background", "GBackgroundSet", Integer},
        {"rightClickMenu", "GRightClickMenu", Toggle}, {"clickDuringAuto", "GClickDuringAuto", Toggle},
        {"audioSet", "GAudioSet", PresetIndex},
        {"cutVoiceOnClick", "GCutVoiceOnClick", Toggle}, {"messageSpeed", "GMessageSpeed", Percent},
        {"autoSpeed", "GAutoSpeed", Percent}, {"autoAdvSpeed", "GAutoAdvSpeed", Percent},
        {"opacity", "GWindowOpacity", Percent}, {"voiceVolume", "GVoiceVolume", Percent},
        {"bgmVolume", "GBGMVolume", Percent}, {"seVolume", "GSEVolume", Percent},
        {"skipUnread", "GSkipUnread", Toggle}, {"hideButtons", "GHideButtons", Toggle},
        {"slowSkip", "GSlowSkip", Toggle},
    };
    using ConfigValues = std::array<int, std::size(configFields)>;
    ConfigValues configIds{}, lastConfig{};
    bool haveConfig = false;
    size_t lastPresetCount = 0;
    uint64_t lastConfigUi = 0;

    void initConfigIds() {
        for (size_t i = 0; i < configIds.size(); ++i)
            configIds[i] = game->flags.id(configFields[i].flag);
    }

    void writeConfigMembers(JsonWriter& w, const ConfigValues& values) const {
        for (size_t i = 0; i < values.size(); ++i) {
            const auto& field = configFields[i];
            const int value = values[i];
            switch (field.type) {
            case Integer: w.field(field.json, value); break;
            case Toggle: w.field(field.json, value != 0); break;
            case ActiveMode: w.field(field.json, value == 1); break;
            case Percent: w.field(field.json, std::clamp(value, 0, 100)); break;
            case PresetIndex: w.field(field.json,
                value > 0 && static_cast<size_t>(value) <= game->audioSets.size() ? value - 1 : -1); break;
            }
        }
        w.key("presets");
        w.arrBegin();
        for (const auto& preset : game->audioSets) w.item(stripTags(preset.name));
        w.arrEnd();
    }
    // A settled page can only change through mouth frames or a command.
    struct SettledPage {
        bool lips = false;
        std::vector<std::pair<int, LayerImage>> mouths;
        bool operator==(const SettledPage& rhs) const {
            if (lips != rhs.lips || mouths.size() != rhs.mouths.size()) return false;
            for (size_t i = 0; i < mouths.size(); ++i) {
                const auto& a = mouths[i];
                const auto& b = rhs.mouths[i];
                if (a.first != b.first || a.second.name != b.second.name || a.second.path != b.second.path ||
                    a.second.fallbackPath != b.second.fallbackPath) return false;
            }
            return true;
        }
    };
    std::optional<SettledPage> lastSettled;

    const LayerImage& image(const std::string& name) {
        if (auto* found = imageCache.find(name)) return *found;
        LayerImage result;
        result.name = name;
        result.path = game->assets.findImage(name, imageJapanese, &result.folder);
        return imageCache.put(name, std::move(result));
    }
    int page = 0;
    std::unique_ptr<Game> game;
    Host(JNIEnv* e, jobject obj) : env(e) {
        auto cls = e->GetObjectClass(obj);
        check();
        resolve = e->GetMethodID(cls,"resolve","([B)[B");
        check();
        sound = e->GetMethodID(cls,"sound","(II[BFZ)V");
        check();
        active = e->GetMethodID(cls,"active","(I)Z");
        check();
        pending = e->GetMethodID(cls,"pending","(I)Z");
        check();
        voiceLevel = e->GetMethodID(cls,"level","(I)F");
        check();
        e->DeleteLocalRef(cls);
        peer = e->NewGlobalRef(obj);
        check();
    }
    ~Host() { game.reset(); env->DeleteGlobalRef(peer); }
    void check() {
        if (env->ExceptionCheck()) throw std::runtime_error("media provider failed");
    }
    std::string media(const std::string& path) {
        if (seeking) return {};
        if (auto* hit = mediaCache.find(path)) return *hit;
        auto arg = bytes(env, path);
        if (!arg) { check(); return {}; }
        auto result = (jbyteArray)env->CallObjectMethod(peer, resolve, arg);
        env->DeleteLocalRef(arg);
        check();
        std::string out;
        if (result) {
            out = utf8(env, result);
            env->DeleteLocalRef(result);
            check();
        }
        // Cache the physical candidate, never the logical sprite name. No JNI calls for
        // unchanged layers, including misses while trying static expression alternatives.
        return mediaCache.put(path, std::move(out));
    }
    struct Audio : AudioBackend {
        Host& h;
        explicit Audio(Host& host) : h(host) {}
        void send(int kind, int slot, const std::string& path, float vol, bool loop) {
            if (h.seeking || slot < 0 || slot >= kSlotCount) return;
            // Skip transient one-shot SE/Voice IPC churn during 3-finger force-skip; BGM/looping ambient stay synced.
            if (!loop && slot >= kVoiceBase && (kind == 0 || kind == 3 || kind == 4) && h.game && h.game->forceSkipping())
                return;
            auto arg = bytes(h.env,path);
            if (!arg) { h.check(); return; }
            h.env->CallVoidMethod(h.peer, h.sound, kind, slot, arg, vol, (jboolean)loop);
            h.env->DeleteLocalRef(arg);
            h.check();
        }
        void play(int s, const std::string& p, float v, bool loop, double) override { send(0,s,p,v,loop); }
        void playVoice(int s, const std::string& p, float v, bool lips) override {
            if (s < kVoiceBase || s > kVoiceAliasSlot) return;
            // Slot 14 is shared with SE0, so its ordinary voice requests have a separate action.
            const int ordinary = s == kVoiceAliasSlot ? 4 : 0;
            send(lips ? 3 : ordinary,s,p,v,false);
        }
        void stop(int s, double) override { send(1,s,"",0,false); }
        void setVolume(int s, float v, double) override { send(2,s,"",v,false); }
        bool playing(int s) override {
            if (h.seeking || s < 0 || s >= kSlotCount || (h.historyMode && s < kSystemBase)) return false;
            auto value = h.env->CallBooleanMethod(h.peer, h.active, s);
            h.check();
            return value;
        }
        bool pending(int s) override {
            if (h.seeking || s < 0 || s >= kSlotCount) return false;
            const auto value = h.env->CallBooleanMethod(h.peer, h.pending, s);
            h.check();
            return value;
        }
        float level(int s) override {
            if (h.seeking || s < kVoiceBase || s > kVoiceAliasSlot) return 0;
            const auto peak = h.env->CallFloatMethod(h.peer, h.voiceLevel, s);
            h.check();
            return peak;
        }
    };
    void seekDay4(int level) {
        auto& g = *game;
        g.seeking = seeking = true;
        for (int tick=0; tick<500000 && !g.ended(); ++tick) {
            if (!g.errors.empty()) throw std::runtime_error(g.errors.front());
            if (g.current().file == "onik_004" && g.waitingForClick() && !g.text.typing(g.now())) {
                g.seeking = seeking = false;
                for (int s = 0; s < kBgmCount; ++s) {
                    auto track = g.slots[s];
                    if (!track.name.empty()) g.playAudio(s, g.bgmFolders(), track.name, track.scriptVolume, true, 0);
                }
                g.text.history.clear();
                return;
            }
            if (g.waitState() == Wait::Ui) {
                auto kind = g.ui().kind;
                if (kind == UiRequest::Title) {
                    g.flags.setGlobal("GCensor", level);
                    g.flags.setGlobal("GLanguage", 1);
                }
                g.uiDone(kind == UiRequest::LanguagePrompt || kind == UiRequest::ChapterPreview ? 1 :
                         kind == UiRequest::Tips || kind == UiRequest::Extras ? -1 : 0);
            } else if (g.waitingForClick() && !g.text.typing(g.now())) g.click();
            else g.update(50);
        }
        throw std::runtime_error("day 4 checkpoint not reached");
    }
    // Null is reserved for an unchanged Android render. Legacy callers always receive JSON.
    jbyteArray frame(int op, int value, bool compact) {
        auto& g = *game;
        renderBuf.clear();
        if (renderBuf.capacity() < 4096) renderBuf.reserve(4096);
        JsonWriter w(renderBuf);
        w.objBegin();
        const bool passive = compact && (op == 0 || op == 22 || op == 23);
        if (!passive) {
            lastRender.clear();
            lastSettled.reset();
            if (op == 4 || op == 5 || op == 6 || op == 7 || op == 11 || op == 14 ||
                op == 19 || op == 24 || op == 25 || (op >= 27 && op <= 37)) {
                haveConfig = false;
            }
        }
        switch (op) {
        case 0: if (g.needsTick()) g.update(std::clamp(value,0,100)); break;
        case 1: g.click(); break;
        case 2: g.uiDone(value); break;
        case 3: w.field("saved",g.saveManual(value)); break;
        case 4: {
            const bool loaded = g.loadManual(value);
            if (loaded) historyMode = false;
            w.field("loaded",loaded);
            break;
        }
        case 5: g.flags.setGlobal("GCensor",std::clamp(value,0,5)); g.saveGlobals(); break;
        case 6: g.flags.setGlobal("GADVMode",value ? 1 : 0); g.syncTextMode(); g.saveGlobals(); break;
        case 7: g.flags.setGlobal("GArtStyle",std::clamp(value,0,2)); g.saveGlobals(); break;
        case 8: {
            w.key("history"); w.arrBegin();
            for (const auto& h : g.text.history) w.item(h.en);
            w.arrEnd();
            w.key("historyVoice"); w.arrBegin();
            for (const auto& h : g.text.history) w.item(!h.voices.empty());
            w.arrEnd();
            break;
        }
        case 9: g.setSkipping(value != 0); break;
        case 10: g.clearSkipping(); if (g.globalsDirty() || g.readDirty()) g.saveGlobals(); return bytes(env, "{}"); // lifecycle, no frame or SAF reads
        case 11: if (g.selectAudioSet(value)) g.saveGlobals(); break;
        case 12: g.setForceSkipping(value != 0); break;
        case 13: g.setAuto(value != 0); break;
        case 14: g.flags.setGlobal("GBackgroundSet",value ? 1 : 0); g.saveGlobals(); break;
        // Operation 15 is handled by the Java audio host.
        case 16: w.fieldRaw("saves",g.manualSaves().dump()); break;
        case 17: {
            const bool replayed = value >= 0 && g.startHistoricalReplay(static_cast<size_t>(value));
            if (replayed) historyMode = true;
            w.field("replayed",replayed);
            break;
        }
        case 18: {
            const bool returned = g.requestTitleReturn();
            if (returned) historyMode = false;
            w.field("returned",returned);
            break;
        }
        case 19: g.setLipSync(value != 0); g.saveGlobals(); break;
        case 20: g.stopHistoricalReplay(); historyMode = false; break;
        case 21: w.field("openedExtras",g.openExtras()); break;
        case 22: break; // refresh player samples and the frame without advancing game time
        case 23: // Only the history slots are polled.
            if (historyMode) g.pollHistoricalReplay();
            break;
        case 24: if (value == 0 || value == 1) g.setRightClickMenu(value != 0); break;
        case 25: if (value == 0 || value == 1) g.setClickDuringAuto(value != 0); break;
        case 26: w.field("jumped",g.jumpChapter(value)); break;
        case 27: case 28: case 29: case 30: case 31: case 32:
        case 33: case 34: case 35: case 36: case 37:
            w.field("optionSet",g.setReaderOption(op,value));
            break;
        default: throw std::runtime_error("invalid input");
        }
        if (!g.errors.empty()) throw std::runtime_error(g.errors.front());
        g.refreshLipSync();
        const bool tick = g.needsTick();
        const bool lipOnly = tick && g.lipOnlyTick();
        ConfigValues config{};
        for (size_t i = 0; i < config.size(); ++i) config[i] = g.flags.getGlobalId(configIds[i]);
        // Presets are append-only in scripts; a manual load replaces the vector and resets this cache.
        const auto uiId = g.uiRequestId();
        const auto presetCount = g.audioSets.size();
        const bool configChanged = !haveConfig || config != lastConfig || presetCount != lastPresetCount ||
            uiId != lastConfigUi;
        std::optional<SettledPage> settled;
        if (passive && !historyMode && g.waitingForClick() && (!tick || lipOnly)) {
            settled.emplace();
            settled->lips = lipOnly;
            if (lipOnly) {
                for (int i = 0; i < kLayerCount; ++i) {
                    const auto& layer = g.scene.layers[i];
                    if (layer.active && !layer.tex.empty() && !layer.lipPrefix.empty() && !layer.expression.empty())
                        settled->mouths.emplace_back(i, g.resolveLayerImage(i));
                }
            }
            if (!configChanged && lastSettled && *settled == *lastSettled) return nullptr;
        }
        lastSettled = std::move(settled);
        const UiRequest& ui = g.ui();
        w.field("ui",(int)ui.kind);
        w.field("uiArg",ui.arg);
        w.field("uiRequestId",static_cast<double>(g.uiRequestId()));
        w.field("canOpenExtras",g.canOpenExtras());
        w.field("canViewExtrasTips",g.canViewExtrasTips());
        w.field("canCastReview",g.canCastReview());
        w.field("gameClear",g.flags.getGlobal("GFlag_GameClear") != 0);
        w.field("highestChapter",g.flags.getGlobal("GHighestChapter"));
        w.field("chapter",g.chapterProfile().chapter);
        if (ui.kind == UiRequest::Tips) w.fieldRaw("tips",g.visibleTips().dump());
        else w.fieldRaw("tips","[]");
        if (ui.kind == UiRequest::Extras) w.fieldRaw("chapters",g.visibleChapters().dump());
        else w.fieldRaw("chapters","[]");
        if (ui.kind == UiRequest::Fragments) {
            w.fieldRaw("fragments",g.visibleFragments().dump());
            w.field("fragmentPage",g.fragmentPage());
        }
        if (g.messageColor.enabled) {
            w.key("messageColor"); w.arrBegin();
            w.item(g.messageColor.r); w.item(g.messageColor.g); w.item(g.messageColor.b);
            w.arrEnd();
        }
        if (!g.windowBg.empty()) w.field("windowBg",g.windowBg);
        if (g.activeFragment.active) {
            w.key("activeFragment"); w.objBegin();
            w.field("cubemap",g.activeFragment.cubemap);
            w.field("name",g.activeFragment.name);
            w.field("fadeMs",g.activeFragment.fadeMs);
            w.objEnd();
        }
        w.key("choices"); w.arrBegin();
        const bool localizeEp08Opening = g.chapterProfile().chapter == 8 && g.current().file == "&opening";
        for (const auto& s : ui.choices) {
            std::string label = stripTags(s);
            if (localizeEp08Opening) {
                if (label == "Enable opening") label = u8"启用播放";
                else if (label == "Disable opening") label = u8"禁用播放";
            }
            w.item(label);
        }
        w.arrEnd();
        if (ui.kind == UiRequest::Movie && !ui.choices.empty()) {
            w.field("movie",media("movies/" + ui.choices.front() + ".mp4"));
        }
        const double now = g.now();
        w.field("file",g.current().file);
        w.field("pc",g.current().pc);
        w.field("callDepth",static_cast<int>(g.stack().size()));
        w.field("adv",g.displayAdv());
        w.field("auto",g.autoMode());
        w.field("tick",tick);
        w.field("lipOnlyTick",lipOnly);
        w.field("historyTick",historyMode && tick);
        w.field("input",g.inputEnabled);
        w.field("interface",g.interfaceEnabled);
        w.field("canSave",g.canSaveAtClick());
        w.field("canSkip",g.skipEnabled);
        w.field("wait",(int)g.waitState());
        w.field("timedMotion",g.waitingForTimedMotion());
        w.field("page",page);
        w.field("typing",g.text.typing(now));
        w.field("skip",g.normalSkipping());
        w.field("forced",g.forceSkipping());
        w.field("lipSync",g.lipSyncEnabled());
        w.field("ended",g.ended());
        w.field("idle",g.waitingForClick() && !g.text.typing(now));
        w.field("text",g.text.strippedEn());
        w.field("visible",g.text.visibleChars(true,now));
        const double window = g.scene.windowAlpha.at(now);
        w.field("window",window);
        w.field("guiX",static_cast<double>(g.guiOffset()));
        const WindowLayout& layout = g.windowLayout();
        w.key("layout"); w.objBegin();
        w.field("x",layout.x + (int)g.guiOffset()); w.field("y",layout.y); w.field("w",layout.w); w.field("h",layout.h);
        w.field("marginL",layout.marginL); w.field("marginT",layout.marginT);
        w.field("marginR",layout.marginR); w.field("marginB",layout.marginB);
        w.field("fontSize",layout.fontSize); w.field("lineSpacing",layout.lineSpacing);
        w.objEnd();
        g.assets.artset = g.flags.getGlobal("GArtStyle");
        g.assets.backgroundSet = g.flags.getGlobal("GBackgroundSet");
        const bool jp = !g.english();
        const auto artIndex = static_cast<size_t>(g.assets.artset);
        const bool artRegistered = !g.assets.artsets.empty();
        const auto folders = artIndex < g.assets.artsets.size() ?
            std::string_view(g.assets.artsets[artIndex].folders) : std::string_view();
        if (imageArt != g.assets.artset || imageBackground != g.assets.backgroundSet || imageJapanese != jp ||
            imageArtRegistered != artRegistered || imageFolders != folders) {
            imageCache.clear();
            imageArt = g.assets.artset;
            imageBackground = g.assets.backgroundSet;
            imageJapanese = jp;
            imageArtRegistered = artRegistered;
            imageFolders.assign(folders);
        }
        // Only export menuSkin to legacy callers; Android does not read or render Screen.menuSkin.
        if (!compact) {
            auto menuSkin = media("cg/windo_filter.png");
            if (!menuSkin.empty()) w.field("menuSkin",menuSkin);
        }
        if (ui.kind == UiRequest::Title) {
            w.field("chapterTitle",g.chapterProfile().displayTitle);
            auto titleArt = media(std::string(g.chapterProfile().titleArt));
            if (!titleArt.empty()) w.field("titleArt",titleArt);
        }
        if (!g.text.en.empty() || (ui.kind == UiRequest::Select && window > 0)) {
            const char* skin = g.displayAdv() ? "windo_filter_adv" :
                (g.advMode() || g.flags.getGlobal("GRyukishiMode")) ? "windo_filter_nvladv" : "windo_filter";
            w.field("skin",image(skin).path);
        }
        const auto& tr = g.scene.transition;
        w.field("transitionSerial",tr.serial);
        if (tr.active) {
            w.field("transitionProgress",(double)tr.progress.at(now));
            if (!tr.mask.empty()) w.field("maskUri",image(tr.mask).path);
        }
        float shakeX = 0, shakeY = 0;
        g.scene.shakeOffset(now,shakeX,shakeY);
        const auto& fx = g.scene.film;
        if (fx.active) {
            w.key("film"); w.arrBegin();
            w.item(fx.type); w.item(fx.r); w.item(fx.g); w.item(fx.b);
            w.item((double)fx.power.at(now));
            w.arrEnd();
        }
        w.field("width",(double)g.screenWidth());
        static constexpr size_t kMaxWarm = 12;
        warmBuf.clear();
        auto addWarm = [&](const std::string& path) {
            if (warmBuf.size() < kMaxWarm && !path.empty() &&
                std::find(warmBuf.begin(),warmBuf.end(),path) == warmBuf.end())
                warmBuf.push_back(path);
        };
        if (compact && g.current().file == "init") addWarm(media(std::string(g.chapterProfile().titleArt)));
        std::array<int, kLayerCount> order{};
        size_t orderCount = 0;
        for (int i=0;i<kLayerCount;++i) if (g.scene.layers[i].active) order[orderCount++] = i;
        std::stable_sort(order.begin(),order.begin()+orderCount,[&](int a,int b){
            return g.scene.layers[a].priority < g.scene.layers[b].priority;
        });
        int faceLayerIndex = -1;
        if (g.scene.face.active && !g.scene.face.tex.empty()) {
            faceLayerIndex = (g.scene.bg.active && !g.scene.bg.tex.empty() ? 1 : 0);
            for (size_t k=0;k<orderCount;++k)
                if (!g.scene.layers[order[k]].tex.empty()) ++faceLayerIndex;
            w.field("faceLayer",faceLayerIndex);
        }
        w.key("layers"); w.arrBegin();
        auto draw = [&](const Layer& l, bool bg, int index) {
            if (!l.active || l.tex.empty()) return;
            const bool character = index >= 0 && !l.lipPrefix.empty() && !l.expression.empty();
            const LayerImage selected = character ? g.resolveLayerImage(index) : image(l.tex);
            if (compact && character && imageArt == 0 && g.lipSyncEnabled() && l.lipImages.complete) {
                for (const auto& variant : l.lipImages.mouth)
                    if (variant.path != selected.path) addWarm(variant.path);
            }
            const bool fading = !l.prevTex.empty() && l.texFade.running(now);
            const bool masked = !l.mask.empty() && l.maskRange.running(now);
            w.arrBegin();
            w.item(selected.path);
            w.item((double)(l.x.at(now)+shakeX));
            w.item((double)(l.y.at(now)+shakeY));
            w.item((double)l.scale.at(now));
            w.item((double)l.alpha.at(now));
            w.item(l.centered || bg);
            w.item((double)l.angle.at(now));
            w.item(selected.name);
            w.item(l.priority);
            w.item(fading ? image(l.prevTex).path : std::string());
            w.item(fading ? (double)l.texFade.at(now) : 1.0);
            w.item(masked ? image(l.mask).path : std::string());
            w.item(masked ? (double)l.maskRange.at(now) : 1.0);
            w.item(!masked || l.maskFadeIn);
            w.item((double)l.maskFuzz);
            w.item(l.filter);
            w.item(l.filterAlpha);
            w.item((double)l.originX);
            w.item((double)l.originY);
            w.item(bg && lower(selected.folder)=="ogbackgrounds" && g.flags.getGlobal("GStretchBackgrounds")==1);
            w.item(fading ? l.prevTex : std::string());
            w.item(selected.fallbackPath); // 21: safe static URI if the preferred bitmap cannot decode
            w.arrEnd();
        };
        draw(g.scene.bg,true,-1);
        for (size_t k=0;k<orderCount;++k) draw(g.scene.layers[order[k]],false,order[k]);
        draw(g.scene.face,false,-1);
        w.arrEnd();
        // Straight-line look-ahead prefetch for both normal reading and skip/force-skip.
        // Never mutate script state or call arbitrary script functions; only follow known
        // read-only global flag guards (GADVMode/GLanguage/GCensor/GHideCG) forward.
        if (compact && ((tick == false && g.waitingForClick()) || g.skipping()) && ui.kind == UiRequest::None) {
            const auto& next = g.current();
            auto script = g.scripts().find(next.file);
            if (script != g.scripts().end() && next.pc >= 0) {
                auto evalSafeFlag = [&](const Expr& e, int& outVal) -> bool {
                    if (e.kind == Expr::Int) { outVal = e.ival; return true; }
                    if (e.kind == Expr::Call && e.name == "GetGlobalFlag" && e.args.size() == 1 &&
                        (e.args[0].kind == Expr::Var || e.args[0].kind == Expr::Str)) {
                        const std::string& fname = e.args[0].name;
                        if (fname == "GADVMode" || fname == "GLanguage" || fname == "GCensor" || fname == "GHideCG") {
                            outVal = g.flags.peekGlobal(fname);
                            return true;
                        }
                    }
                    return false;
                };
                auto evalSafeCond = [&](const Expr& cond, bool& outTrue) -> bool {
                    int v = 0;
                    if (evalSafeFlag(cond, v)) { outTrue = (v == 1); return true; }
                    if (cond.kind == Expr::Math && cond.args.size() == 2) {
                        int a = 0, b = 0;
                        if (!evalSafeFlag(cond.args[0], a) || !evalSafeFlag(cond.args[1], b)) return false;
                        switch (cond.op) {
                        case MathOp::Eq: outTrue = (a == b); return true;
                        case MathOp::Ne: outTrue = (a != b); return true;
                        case MathOp::Le: outTrue = (a <= b); return true;
                        case MathOp::Ge: outTrue = (a >= b); return true;
                        case MathOp::Lt: outTrue = (a < b); return true;
                        case MathOp::Gt: outTrue = (a > b); return true;
                        default: return false;
                        }
                    }
                    return false;
                };
                const auto& code = script->second.code;
                size_t i = static_cast<size_t>(next.pc);
                std::array<size_t, 8> skipTargets{};
                size_t skipDepth = 0;
                for (int steps = 0; i < code.size() && steps < 160 && warmBuf.size() < kMaxWarm; ++steps) {
                    const auto& ins = code[i];
                    if (ins.kind == Instr::Return) break;
                    if (ins.kind == Instr::If) {
                        bool takeTrue = false;
                        if (ins.jump <= static_cast<int>(i) || static_cast<size_t>(ins.jump) > code.size() ||
                            !evalSafeCond(ins.expr, takeTrue)) break;
                        if (takeTrue) {
                            const size_t elsePos = static_cast<size_t>(ins.jump);
                            // Remember forward jump at end of then-branch to skip the else-branch cleanly.
                            if (elsePos > i + 1 && elsePos <= code.size() &&
                                code[elsePos - 1].kind == Instr::Jump &&
                                code[elsePos - 1].jump > static_cast<int>(elsePos - 1) &&
                                static_cast<size_t>(code[elsePos - 1].jump) <= code.size() &&
                                skipDepth < skipTargets.size()) {
                                skipTargets[skipDepth++] = static_cast<size_t>(code[elsePos - 1].jump);
                            }
                            ++i;
                        } else {
                            i = static_cast<size_t>(ins.jump);
                        }
                        continue;
                    }
                    if (ins.kind == Instr::Jump) {
                        if (skipDepth > 0 && ins.jump > static_cast<int>(i) &&
                            static_cast<size_t>(ins.jump) == skipTargets[skipDepth - 1]) {
                            --skipDepth;
                            i = static_cast<size_t>(ins.jump);
                            continue;
                        }
                        break;
                    }
                    ++i;
                    if (ins.kind != Instr::Call) continue;
                    const std::string_view cmd = ins.expr.name;
                    const auto& args = ins.expr.args;
                    auto literal = [&](size_t idx) {
                        if (idx < args.size() && args[idx].kind == Expr::Str)
                            addWarm(image(args[idx].name).path);
                    };
                    auto modChar = [&](size_t prefixIdx, size_t exprIdx) {
                        if (prefixIdx < args.size() && exprIdx < args.size() &&
                            args[prefixIdx].kind == Expr::Str && args[exprIdx].kind == Expr::Str) {
                            stripBuf.assign(args[prefixIdx].name);
                            stripBuf.append(args[exprIdx].name);
                            addWarm(image(stripBuf).path);
                            if (imageArt == 0 && g.lipSyncEnabled()) {
                                for (char d = '0'; d <= '2' && warmBuf.size() < kMaxWarm; ++d) {
                                    stripBuf.assign(args[prefixIdx].name);
                                    stripBuf.push_back(d);
                                    addWarm(image(stripBuf).path);
                                }
                            }
                        }
                    };
                    if (cmd == "DrawScene" || cmd == "ChangeScene" || cmd == "DrawBG" ||
                        cmd == "DrawBGWithMask" || cmd == "FadeSceneWithMask" || cmd == "DrawFace") literal(0);
                    else if (cmd == "DrawSceneWithMask") { literal(0); literal(1); }
                    else if (cmd == "DrawBustshot" || cmd == "ChangeBustshot" || cmd == "MoveBustshot" ||
                             cmd == "DrawSprite" || cmd == "FadeBustshotWithFiltering" ||
                             cmd == "FadeSpriteWithFiltering") literal(1);
                    else if (cmd == "DrawBustshotWithFiltering" || cmd == "DrawSpriteWithFiltering") {
                        literal(1); literal(2);
                    } else if (cmd == "ModDrawCharacter") modChar(2, 3);
                    else if (cmd == "ModDrawCharacterWithFiltering") { modChar(2, 3); literal(4); }
                    else if (cmd == "Select" || cmd == "TitleScreen" || cmd == "ShowTips" ||
                             cmd == "ShowExtras" || cmd == "ShowChapterScreen" || cmd == "ShowChapterPreview" ||
                             cmd == "FragmentListScreen" || cmd == "FragmentViewChapterScreen" ||
                             cmd == "ModPlayMovie" || cmd == "CallScript" || cmd == "JumpScript" ||
                             cmd == "CallSection" || cmd == "JumpSection" || cmd == "JumpScriptSection" ||
                             cmd == "ModCallScriptSection") break;
                }
            }
        }
        if (!warmBuf.empty()) {
            w.key("warmImages"); w.arrBegin();
            for (const auto& path : warmBuf) w.item(path);
            w.arrEnd();
        }
        if (!compact) {
            writeConfigMembers(w, config);
            w.objEnd();
            return bytes(env, renderBuf);
        }
        w.objEnd();
        // Compare the dynamic frame independently of the optional configuration object.
        if (!configChanged) {
            if (renderBuf == lastRender) return nullptr;
            lastRender.swap(renderBuf);
            return bytes(env, lastRender);
        }
        if (passive) lastRender = renderBuf;
        renderBuf.pop_back();
        renderBuf.append(",\"_config\":{");
        writeConfigMembers(w, config);
        renderBuf.append("}}");
        auto packet = bytes(env, renderBuf);
        if (packet) {
            lastConfig = config;
            lastPresetCount = presetCount;
            lastConfigUi = uiId;
            haveConfig = true;
        }
        return packet;
    }
};
void fail(JNIEnv* e, const char* msg) {
    if (!e->ExceptionCheck()) e->ThrowNew(e->FindClass("java/lang/IllegalStateException"),msg);
}
}
#define BRIDGE(name) Java_org_higurashi_aplus_lab_Bridge_##name
extern "C" JNIEXPORT jlong JNICALL BRIDGE(open)(JNIEnv* e,jobject obj,jbyteArray root,jbyteArray save,jbyteArray id,jint level,jint chapter) {
    try {
        const ChapterProfile* profile = chapterProfileFor(static_cast<int>(chapter));
        if (!profile) throw std::runtime_error("unsupported chapter");
        const std::string dataId = utf8(e,id);
        if (!chapterDataIdMatches(profile->chapter, dataId)) throw std::runtime_error("chapter dataId mismatch");
        if (level >= 0 && profile->chapter != 1) throw std::runtime_error("day4 checkpoint only supports Ep01");
        auto h = std::make_unique<Host>(e,obj);
        h->check();
        h->game = std::make_unique<mg::Game>(utf8(e,root),utf8(e,save),std::make_unique<Host::Audio>(*h));
        auto& g = *h->game;
        g.setChapterProfile(*profile);
        g.assets.isSeeking = [host=h.get()] { return host->seeking; };
        g.onStep = [host=h.get()](const Frame&, const Instr& command, int) {
            if (command.kind == Instr::Call && (command.expr.name == "OutputLine" ||
                command.expr.name == "OutputLineAll" || command.expr.name == "WaitForInput")) ++host->page;
        };
        g.assets.media = [host=h.get()](const std::string& path) { return host->media(path); };
        std::string error;
        if (!g.startCompiled(profileFor(profile->chapter),profile->useChineseDir,dataId,error)) throw std::runtime_error(error);
        g.flags.setGlobal("GLanguage",1);
        if (level >= 0) h->seekDay4(std::clamp((int)level,0,5));
        h->initConfigIds();
        return reinterpret_cast<jlong>(h.release());
    } catch (const std::exception& ex) { fail(e,ex.what()); return 0; }
}
extern "C" JNIEXPORT jbyteArray JNICALL BRIDGE(frame)(JNIEnv* e,jobject,jlong ptr,jint op,jint value) {
    try {
        auto h = reinterpret_cast<Host*>(ptr);
        if (!h) throw std::runtime_error("session closed");
        h->env = e;
        return h->frame(op,value,false);
    } catch (const std::exception& ex) { fail(e,ex.what()); return nullptr; }
}
extern "C" JNIEXPORT jbyteArray JNICALL BRIDGE(renderFrame)(JNIEnv* e,jobject,jlong ptr,jint op,jint value) {
    try {
        auto h = reinterpret_cast<Host*>(ptr);
        if (!h) throw std::runtime_error("session closed");
        h->env = e;
        return h->frame(op,value,true);
    } catch (const std::exception& ex) { fail(e,ex.what()); return nullptr; }
}
extern "C" JNIEXPORT void JNICALL BRIDGE(close)(JNIEnv* e,jobject,jlong ptr) {
    auto h = reinterpret_cast<Host*>(ptr);
    if (!h) return;
    h->env = e;
    delete h;
}
