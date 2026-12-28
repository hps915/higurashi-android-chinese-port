#include <jni.h>
#include <algorithm>
#include <array>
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

// This object and all of its callbacks run on one host thread.
struct Host {
    JNIEnv* env;
    jobject peer;
    jmethodID resolve, sound, active, pending, voiceLevel;
    bool seeking = false;
    bool historyMode = false;
    LruMap<std::string> mediaCache{8192};
    LruMap<LayerImage> imageCache{2048};
    int imageArt = -1, imageBackground = -1;
    bool imageJapanese = false, imageArtRegistered = false;
    std::string imageFolders;
    std::string lastRender;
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

    Json configJson(const ConfigValues& values) const {
        Json config = Json::object();
        for (size_t i = 0; i < values.size(); ++i) {
            const auto& field = configFields[i];
            const int value = values[i];
            switch (field.type) {
            case Integer: config.set(field.json, value); break;
            case Toggle: config.set(field.json, value != 0); break;
            case ActiveMode: config.set(field.json, value == 1); break;
            case Percent: config.set(field.json, std::clamp(value, 0, 100)); break;
            case PresetIndex: config.set(field.json,
                value > 0 && static_cast<size_t>(value) <= game->audioSets.size() ? value - 1 : -1); break;
            }
        }
        Json presets = Json::array();
        for (const auto& preset : game->audioSets) presets.push(stripTags(preset.name));
        config.set("presets", std::move(presets));
        return config;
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
        Json out = Json::object();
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
        case 3: out.set("saved",g.saveManual(value)); break;
        case 4: {
            const bool loaded = g.loadManual(value);
            if (loaded) historyMode = false;
            out.set("loaded",loaded);
            break;
        }
        case 5: g.flags.setGlobal("GCensor",std::clamp(value,0,5)); g.saveGlobals(); break;
        case 6: g.flags.setGlobal("GADVMode",value ? 1 : 0); g.syncTextMode(); g.saveGlobals(); break;
        case 7: g.flags.setGlobal("GArtStyle",std::clamp(value,0,2)); g.saveGlobals(); break;
        case 8: {
            Json history = Json::array();
            Json voices = Json::array();
            for (const auto& h : g.text.history) {
                history.push(h.en);
                voices.push(!h.voices.empty());
            }
            out.set("history",std::move(history));
            out.set("historyVoice",std::move(voices));
            break;
        }
        case 9: g.setSkipping(value != 0); break;
        case 10: g.clearSkipping(); if (g.globalsDirty() || g.readDirty()) g.saveGlobals(); return bytes(env,out.dump()); // lifecycle, no frame or SAF reads
        case 11: if (g.selectAudioSet(value)) g.saveGlobals(); break;
        case 12: g.setForceSkipping(value != 0); break;
        case 13: g.setAuto(value != 0); break;
        case 14: g.flags.setGlobal("GBackgroundSet",value ? 1 : 0); g.saveGlobals(); break;
        // Operation 15 is handled by the Java audio host.
        case 16: out.set("saves",g.manualSaves()); break;
        case 17: {
            const bool replayed = value >= 0 && g.startHistoricalReplay(static_cast<size_t>(value));
            if (replayed) historyMode = true;
            out.set("replayed",replayed);
            break;
        }
        case 18: {
            const bool returned = g.requestTitleReturn();
            if (returned) historyMode = false;
            out.set("returned",returned);
            break;
        }
        case 19: g.setLipSync(value != 0); g.saveGlobals(); break;
        case 20: g.stopHistoricalReplay(); historyMode = false; break;
        case 21: out.set("openedExtras",g.openExtras()); break;
        case 22: break; // refresh player samples and the frame without advancing game time
        case 23: // Only the history slots are polled.
            if (historyMode) g.pollHistoricalReplay();
            break;
        case 24: if (value == 0 || value == 1) g.setRightClickMenu(value != 0); break;
        case 25: if (value == 0 || value == 1) g.setClickDuringAuto(value != 0); break;
        case 26: out.set("jumped",g.jumpChapter(value)); break;
        case 27: case 28: case 29: case 30: case 31: case 32:
        case 33: case 34: case 35: case 36: case 37:
            out.set("optionSet",g.setReaderOption(op,value));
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
        out.set("ui",(int)g.ui().kind);
        out.set("uiArg",g.ui().arg);
        out.set("uiRequestId",static_cast<double>(g.uiRequestId()));
        out.set("canOpenExtras",g.canOpenExtras());
        out.set("canViewExtrasTips",g.canViewExtrasTips());
        out.set("canCastReview",g.canCastReview());
        out.set("gameClear",g.flags.getGlobal("GFlag_GameClear") != 0);
        out.set("highestChapter",g.flags.getGlobal("GHighestChapter"));
        out.set("chapter", g.chapterProfile().chapter);
        out.set("tips",g.visibleTips());
        out.set("chapters",g.ui().kind == UiRequest::Extras ? g.visibleChapters() : Json::array());
        if (g.ui().kind == UiRequest::Fragments) {
            out.set("fragments", g.visibleFragments());
            out.set("fragmentPage", g.fragmentPage());
        }
        if (g.messageColor.enabled) {
            Json mc = Json::array();
            mc.push(g.messageColor.r);
            mc.push(g.messageColor.g);
            mc.push(g.messageColor.b);
            out.set("messageColor", std::move(mc));
        }
        if (!g.windowBg.empty()) out.set("windowBg", g.windowBg);
        if (g.activeFragment.active) {
            Json af = Json::object();
            af.set("cubemap", g.activeFragment.cubemap);
            af.set("name", g.activeFragment.name);
            af.set("fadeMs", g.activeFragment.fadeMs);
            out.set("activeFragment", std::move(af));
        }
        Json choices = Json::array();
        const bool localizeEp08Opening = g.chapterProfile().chapter == 8 && g.current().file == "&opening";
        for (auto& s : g.ui().choices) {
            std::string label = stripTags(s);
            if (localizeEp08Opening) {
                if (label == "Enable opening") label = u8"启用播放";
                else if (label == "Disable opening") label = u8"禁用播放";
            }
            choices.push(std::move(label));
        }
        out.set("choices",choices);
        if (g.ui().kind == UiRequest::Movie && !g.ui().choices.empty()) {
            out.set("movie",media("movies/" + g.ui().choices.front() + ".mp4"));
        }
        out.set("file",g.current().file);
        out.set("pc",g.current().pc);
        out.set("callDepth",static_cast<int>(g.stack().size()));
        out.set("adv",g.displayAdv());
        out.set("auto",g.autoMode());
        out.set("tick",tick);
        out.set("lipOnlyTick",lipOnly);
        out.set("historyTick",historyMode && tick);
        out.set("input",g.inputEnabled);
        out.set("interface",g.interfaceEnabled);
        out.set("canSave",g.canSaveAtClick());
        out.set("canSkip",g.skipEnabled);
        out.set("wait",(int)g.waitState());
        out.set("timedMotion",g.waitingForTimedMotion());
        out.set("page",page);
        out.set("typing",g.text.typing(g.now()));
        out.set("skip",g.normalSkipping());
        out.set("forced",g.forceSkipping());
        out.set("lipSync",g.lipSyncEnabled());
        out.set("ended",g.ended());
        out.set("idle",g.waitingForClick() && !g.text.typing(g.now()));
        out.set("text",stripTags(g.text.en));
        out.set("visible",g.text.visibleChars(true,g.now()));
        const double now = g.now();
        const double window = g.scene.windowAlpha.at(now);
        out.set("window",window);
        out.set("guiX",static_cast<double>(g.guiOffset()));
        const WindowLayout& layout = g.windowLayout();
        Json box = Json::object();
        box.set("x",layout.x + (int)g.guiOffset()); box.set("y",layout.y); box.set("w",layout.w); box.set("h",layout.h);
        box.set("marginL",layout.marginL); box.set("marginT",layout.marginT);
        box.set("marginR",layout.marginR); box.set("marginB",layout.marginB);
        box.set("fontSize",layout.fontSize); box.set("lineSpacing",layout.lineSpacing);
        out.set("layout",box);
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
            imageFolders = folders;
        }
        // The fixed window texture can also skin the host's in-game panels.
        auto menuSkin = media("cg/windo_filter.png");
        if (!menuSkin.empty()) out.set("menuSkin",menuSkin);
        if (g.ui().kind == UiRequest::Title) {
            out.set("chapterTitle", std::string(g.chapterProfile().displayTitle));
            auto titleArt = media(std::string(g.chapterProfile().titleArt));
            if (!titleArt.empty()) out.set("titleArt",titleArt);
        }
        if (!g.text.en.empty() || (g.ui().kind == UiRequest::Select && window > 0)) {
            const char* skin = g.displayAdv() ? "windo_filter_adv" :
                (g.advMode() || g.flags.getGlobal("GRyukishiMode")) ? "windo_filter_nvladv" : "windo_filter";
            out.set("skin",image(skin).path);
        }
        const auto& tr = g.scene.transition;
        out.set("transitionSerial",tr.serial);
        if (tr.active) {
            out.set("transitionProgress",(double)tr.progress.at(now));
            if (!tr.mask.empty()) out.set("maskUri",image(tr.mask).path);
        }
        float shakeX = 0, shakeY = 0;
        g.scene.shakeOffset(now,shakeX,shakeY);
        const auto& fx = g.scene.film;
        if (fx.active) {
            Json film = Json::array();
            film.push(fx.type); film.push(fx.r); film.push(fx.g); film.push(fx.b);
            film.push((double)fx.power.at(now)); out.set("film",std::move(film));
        }
        out.set("width",(double)g.screenWidth());
        Json layers = Json::array();
        std::vector<std::string> warm;
        auto addWarm = [&](const std::string& path) {
            if (warm.size() < 6 && !path.empty() && std::find(warm.begin(),warm.end(),path) == warm.end())
                warm.push_back(path);
        };
        if (compact && g.current().file == "init") addWarm(media(std::string(g.chapterProfile().titleArt)));
        auto draw = [&](const Layer& l, bool bg, int index) {
            if (!l.active || l.tex.empty()) return;
            const bool character = index >= 0 && !l.lipPrefix.empty() && !l.expression.empty();
            const LayerImage selected = character ? g.resolveLayerImage(index) : image(l.tex);
            if (compact && character && imageArt == 0 && g.lipSyncEnabled() && l.lipImages.complete) {
                for (const auto& variant : l.lipImages.mouth)
                    if (variant.path != selected.path) addWarm(variant.path);
            }
            Json item = Json::array();
            item.push(selected.path); item.push((double)(l.x.at(now)+shakeX)); item.push((double)(l.y.at(now)+shakeY));
            item.push((double)l.scale.at(now)); item.push((double)l.alpha.at(now));
            item.push(l.centered || bg); item.push((double)l.angle.at(now)); item.push(selected.name);
            item.push(l.priority);
            bool fading = !l.prevTex.empty() && l.texFade.running(now);
            item.push(fading ? image(l.prevTex).path : std::string());
            item.push(fading ? (double)l.texFade.at(now) : 1.0);
            bool masked = !l.mask.empty() && l.maskRange.running(now);
            item.push(masked ? image(l.mask).path : std::string());
            item.push(masked ? (double)l.maskRange.at(now) : 1.0);
            item.push(!masked || l.maskFadeIn); item.push((double)l.maskFuzz);
            item.push(l.filter); item.push(l.filterAlpha); item.push((double)l.originX); item.push((double)l.originY);
            item.push(bg && lower(selected.folder)=="ogbackgrounds" && g.flags.getGlobal("GStretchBackgrounds")==1);
            item.push(fading ? l.prevTex : std::string());
            item.push(selected.fallbackPath); // 21: safe static URI if the preferred bitmap cannot decode
            layers.push(std::move(item));
        };
        draw(g.scene.bg,true,-1);
        std::array<int, kLayerCount> order{};
        size_t orderCount = 0;
        for (int i=0;i<kLayerCount;++i) if (g.scene.layers[i].active) order[orderCount++] = i;
        std::stable_sort(order.begin(),order.begin()+orderCount,[&](int a,int b){
            return g.scene.layers[a].priority < g.scene.layers[b].priority;
        });
        for (size_t k=0;k<orderCount;++k) draw(g.scene.layers[order[k]],false,order[k]);
        if (g.scene.face.active && !g.scene.face.tex.empty())
            out.set("faceLayer",static_cast<int>(layers.size()));
        draw(g.scene.face,false,-1);
        out.set("layers",std::move(layers));
        // Only inspect the next straight-line block. Never evaluate script expressions for prefetch.
        if (compact && tick == false && g.waitingForClick() && g.ui().kind == UiRequest::None) {
            const auto& next = g.current();
            auto script = g.scripts().find(next.file);
            if (script != g.scripts().end() && next.pc >= 0) {
                const auto& code = script->second.code;
                const auto start = static_cast<size_t>(next.pc);
                for (size_t i = start; i < code.size() && i - start < 18 && warm.size() < 6; ++i) {
                    const auto& ins = code[i];
                    if (ins.kind != Instr::Call) break;
                    const auto& cmd = ins.expr.name;
                    const auto& args = ins.expr.args;
                    auto literal = [&](size_t index) {
                        if (index < args.size() && args[index].kind == Expr::Str)
                            addWarm(image(args[index].name).path);
                    };
                    if (cmd == "DrawScene" || cmd == "ChangeScene" || cmd == "DrawBG" ||
                        cmd == "DrawBGWithMask" || cmd == "FadeSceneWithMask") literal(0);
                    else if (cmd == "DrawSceneWithMask") { literal(0); literal(1); }
                    else if (cmd == "DrawBustshot") literal(1);
                    else if (cmd == "DrawBustshotWithFiltering") { literal(1); literal(2); }
                    else if (cmd != "ClearMessage" && cmd != "Wait" && cmd != "WaitForInput") break;
                }
            }
        }
        if (!warm.empty()) {
            Json candidates = Json::array();
            for (const auto& path : warm) candidates.push(path);
            out.set("warmImages",std::move(candidates));
        }
        if (!compact) {
            const Json settings = configJson(config);
            for (const auto& [name, value] : settings.members()) out.set(name, value);
            return bytes(env, out.dump());
        }
        // Compare the dynamic frame independently of the optional configuration object.
        auto rendered = out.dump();
        if (!configChanged) {
            if (rendered == lastRender) return nullptr;
            lastRender = std::move(rendered);
            return bytes(env, lastRender);
        }
        if (passive) lastRender = rendered;
        rendered.pop_back();
        rendered += ",\"_config\":" + configJson(config).dump() + "}";
        auto packet = bytes(env, rendered);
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
