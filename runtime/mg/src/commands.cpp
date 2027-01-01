// Script commands. Parameter orders follow the engine's signatures (see docs/higurashi-engine.md).
// Times are milliseconds; a trailing bool "wait" makes the script block until animations end.
#include <cstdlib>

#include "game.h"
#include "util.h"

namespace mg {
namespace {

void loadWindowLayout(WindowLayout& w, Game& g, const std::vector<Expr>& a) {
    auto i = [&](size_t k) { return k < a.size() ? g.evalInt(a[k]) : 0; };
    w.nameFormat = a.empty() ? std::string() : g.evalStr(a[0]);
    w.x = i(1); w.y = i(2); w.w = i(3); w.h = i(4);
    w.marginL = i(5); w.marginT = i(6); w.marginR = i(7); w.marginB = i(8);
    w.fontId = i(9); w.charSpacing = i(10); w.lineSpacing = i(11); w.fontSize = i(12);
}

void fadeOutBgm(Game& g, int slot, double ms, bool wait) {
    g.stopSlot(slot, ms);
    if (wait) g.waitTime(ms);
}

struct A {
    Game& g;
    const std::vector<Expr>& a;
    size_t n() const { return a.size(); }
    int i(size_t k, int def = 0) { return k < a.size() ? g.evalInt(a[k]) : def; }
    float f(size_t k, float def = 0) { return (float)i(k, (int)def); }
    bool b(size_t k) { return i(k) != 0; }
    std::string s(size_t k) { return k < a.size() ? g.evalStr(a[k]) : std::string(); }
    bool null(size_t k) { return k >= a.size() || a[k].kind == Expr::Null; }
    // Parameter that names a variable/flag ("v" in the engine's signatures).
    std::string name(size_t k) {
        if (k >= a.size()) return "";
        if (a[k].kind == Expr::Var || a[k].kind == Expr::Str) return a[k].name;
        return g.evalStr(a[k]);
    }
    double ms(size_t k) { return g.dur(i(k)); }
};

#define CMD(...) [](Game& g, const std::vector<Expr>& args) -> Value { A a{g, args}; (void)a; __VA_ARGS__; return Value(); }
#define FN(...) [](Game& g, const std::vector<Expr>& args) -> Value { A a{g, args}; (void)a; __VA_ARGS__; }

void finish(Game& g, bool wait) {
    if (wait) g.waitActions();
}

void outputLine(Game& g, const std::string& nameJp, const std::string& jp, const std::string& nameEn,
                const std::string& en, int mode) {
    if (g.text.jp.empty() && g.text.en.empty()) g.takeSnapshot();
    g.text.nameFormat = g.windowLayout().nameFormat;
    if (g.scene.windowAlpha.to < 1) g.scene.windowAlpha.animate(1, g.now(), g.dur(200));
    g.text.add(nameJp, jp, nameEn, en, mode, g.english(), g.messageSpeed(), g.now());
    if (g.onTextLine) {
        const std::string& t = g.english() ? en : jp;
        const std::string& nm = g.english() ? nameEn : nameJp;
        if (!t.empty() || !nm.empty()) g.onTextLine(nm.empty() ? t : nm + "| " + t);
    }
    g.waitText(mode);
}

// Layer drawing shared by DrawBustshot / ModDrawCharacter.
void drawBustshot(Game& g, int layer, const std::string& tex, int x, int y, int z, bool move, int ox, int oy,
                  int oz, int type, int priority, double ms, bool wait) {
    g.touchImage(tex);
    g.scene.drawLayer(layer, tex, (float)x, (float)y, (float)z, move, (float)ox, (float)oy, (float)oz, priority,
                      type, g.now(), ms, true);
    finish(g, wait);
}

const std::unordered_map<std::string_view, Handler>& buildTable() {
    static std::unordered_map<std::string_view, Handler> t;
    t.reserve(160);

    // ---------------------------------------------------------------- flags and flow
    t["StoreValueToLocalWork"] = CMD(g.flags.setLocal(a.name(0), a.i(1)));
    t["SetLocalFlag"] = CMD(g.flags.setLocal(a.name(0), a.i(1)));
    t["LoadValueFromLocalWork"] = FN(return Value::of(g.flags.getLocal(a.name(0))));
    t["GetLocalFlag"] = FN(return Value::of(g.flags.getLocal(a.name(0))));
    t["SetGlobalFlag"] = CMD(
        const std::string nm = a.name(0);
        g.flags.setGlobal(nm, a.i(1));
        if (nm == "GFlag_GameClear" && (g.globalsDirty() || g.readDirty())) g.saveGlobals());
    t["GetGlobalFlag"] = FN(return Value::of(g.flags.getGlobal(a.name(0))));
    t["CallScript"] = CMD(g.callScript(a.s(0), "main"));
    t["JumpScript"] = CMD(g.jumpScript(a.s(0), "main"));
    t["CallSection"] = CMD(g.callScript(g.current().file, a.s(0)));
    t["JumpSection"] = CMD(g.jumpScript(g.current().file, a.s(0)));
    t["ShiftSection"] = CMD(g.shiftSection(a.s(0)));
    t["JumpScriptSection"] = CMD(
        if (g.globalsDirty() || g.readDirty()) g.saveGlobals();
        g.jumpScript(a.s(0), a.s(1)));
    t["Return"] = CMD(
        if (g.chapterProfile().hasFragments || g.chapterProfile().chapter >= 8) {
            if (g.globalsDirty() || g.readDirty()) g.saveGlobals();
            g.returnFromScript();
        });
    t["ModCallScriptSection"] = CMD(g.callScript(a.s(0), a.s(1)));
    t["GetRandomNumber"] = FN(
        int bound = a.i(0);
        if (bound <= 0) {
            g.warnOnce("GetRandomNumber:" + std::to_string(bound),
                       fmt("GetRandomNumber(%d): non-positive bound, returning 0", bound));
            return Value::of(0);
        }
        return Value::of(g.randomInt(bound)));
    t["Wait"] = CMD(g.waitTime(a.ms(0)));
    t["WaitForInput"] = CMD(g.waitText(LineWaitForInput));
    t["SetValidityOfInput"] = CMD(g.inputEnabled = a.b(0); if (!g.inputEnabled) g.clearSkipping());
    t["SetValidityOfSkipping"] = CMD(g.skipEnabled = a.b(0); g.clearSkipping());
    t["SetValidityOfSaving"] = CMD(g.savingEnabled = a.b(0));
    t["SetValidityOfInterface"] = CMD(g.interfaceEnabled = a.b(0));
    t["SavePoint"] = CMD(g.savePointJp = a.s(0); g.savePointEn = a.s(1));
    t["Break"] = CMD();
    t["ModSetHighestChapterFlag"] = CMD(
        int arc = a.i(0);
        if (arc == 0) g.flags.setGlobal("GHighestChapter", a.i(1));
        else if (arc > 0 && arc <= 64) g.flags.setGlobalId(610 + arc, a.i(1)));
    t["ModGetHighestChapterFlag"] = FN(
        int arc = a.i(0);
        if (arc == 0) return Value::of(g.flags.getGlobal("GHighestChapter"));
        return Value::of(arc > 0 && arc <= 64 ? g.flags.getGlobalId(610 + arc) : 0));
    t["ModEnableNVLModeInADVMode"] = CMD(g.flags.setLocal("NVL_in_ADV", 1); g.syncTextMode());
    t["ModDisableNVLModeInADVMode"] = CMD(g.flags.setLocal("NVL_in_ADV", 0); g.syncTextMode());

    // ---------------------------------------------------------------- text
    t["OutputLine"] = CMD(outputLine(g, a.s(0), a.s(1), a.s(2), a.s(3), a.i(4)));
    t["OutputLineAll"] = CMD(
        std::string name = a.s(0), text = a.s(1);
        outputLine(g, name, text, name, text, a.i(2)));
    t["ClearMessage"] = CMD(g.clearMessage());
    t["DisableWindow"] = CMD(
        if (g.scene.windowAlpha.to > 0) {
            g.scene.windowAlpha.animate(0, g.now(), g.dur(500));
            g.waitActions();
        });
    t["DisplayWindow"] = CMD(
        if (g.scene.windowAlpha.to < 1) {
            g.scene.windowAlpha.animate(1, g.now(), g.dur(500));
            g.waitActions();
        });
    t["SetColorOfMessage"] = CMD(g.messageColor = {a.b(0), a.i(1), a.i(2), a.i(3)});
    t["SetWindowBackground"] = CMD(g.windowBg = a.s(0));
    t["SetDrawingPointOfMessage"] = CMD(
        std::string pad(std::max(0, a.i(1)), '\n');
        for (int k = 0; k < a.i(0); k++) pad += "\xE3\x80\x80"; // U+3000 ideographic space
        if (!pad.empty()) g.text.appendPadding(pad));
    t["SetSpeedOfMessage"] = CMD(
        g.speedOverride = a.b(0) ? (int)std::clamp<long long>(50LL * a.i(1) / 100, 0, 100) : -1);
    t["SetNameFormat"] = CMD(g.adv_.nameFormat = a.s(0));
    for (const char* noop : {"SetStyleOfMessageSwinging", "SetFontOfMessage", "EnableJumpingOfReturnIcon",
                             "SetValidityOfWindowDisablingWhenGraphicsControl", "SpringText", "PreloadBitmap",
                             "SetValidityOfTextFade", "SetFontId", "SetCharSpacing", "SetValidityOfUserEffectSpeed",
                             "SetSkipAll", "ExecutePlannedControl", "SetValidityOfFilmToFace",
                             "ModSetConfigFontSize", "ModSetChapterJumpFontSize", "ModSetMainFontOutlineWidth",
                             "GetAchievement", "CheckTipsAchievements", "ModGenericCall", "PlaceViewTip",
                             "PlaceViewTip2", "OpenGallery", "HideGallery", "RevealGallery", "CloseGallery",
                             "ModRyukishiSetGuiPosition",
                             "ActivateScreenEffectForcedly", "SetValidityOfLoading", "Update",
                             "DrawSpriteFixedSize"})
        t[noop] = CMD();
    t["SetLineSpacing"] = CMD(g.adv_.lineSpacing = g.nvl_.lineSpacing = a.i(0));
    t["SetFontSize"] = CMD(g.adv_.fontSize = g.nvl_.fontSize = a.i(0));
    t["SetWindowPos"] = CMD(WindowLayout& w = g.advMode() ? g.adv_ : g.nvl_; w.x = a.i(0); w.y = a.i(1));
    t["SetWindowSize"] = CMD(WindowLayout& w = g.advMode() ? g.adv_ : g.nvl_; w.w = a.i(0); w.h = a.i(1));
    t["SetWindowMargins"] = CMD(
        WindowLayout& w = g.advMode() ? g.adv_ : g.nvl_;
        w.marginL = a.i(0); w.marginT = a.i(1); w.marginR = a.i(2); w.marginB = a.i(3));
    t["ModADVModeSettingLoad"] = CMD(loadWindowLayout(g.adv_, g, a.a));
    t["ModNVLModeSettingLoad"] = CMD(loadWindowLayout(g.nvl_, g, a.a));
    t["ModNVLADVModeSettingLoad"] = CMD(loadWindowLayout(g.nvlInAdv_, g, a.a));
    t["ModRyukishiModeSettingLoad"] = CMD();
    t["SetScreenAspect"] = CMD(
        float v = (float)std::atof(a.s(0).c_str());
        if (v > 0.3f && v < 2.0f) g.aspect_ = v);
    t["SetGUIPosition"] = CMD(g.guiX_ = a.f(0));

    // ---------------------------------------------------------------- UI screens
    t["TitleScreen"] = CMD(g.waitUi({UiRequest::Title}));
    t["ShowChapterPreview"] = CMD(g.waitUi({UiRequest::ChapterPreview}));
    t["ShowChapterScreen"] = CMD(g.waitUi({UiRequest::ChapterScreen}));
    t["ShowTips"] = CMD(UiRequest r; r.kind = UiRequest::Tips; r.arg = a.i(0); g.waitUi(r));
    t["ShowExtras"] = CMD(g.waitUi({UiRequest::Extras}));
    t["FragmentViewChapterScreen"] = CMD(UiRequest r; r.kind = UiRequest::ChapterScreen; r.arg = 1; g.waitUi(r));
    t["FragmentListScreen"] = CMD(g.waitUi({UiRequest::Fragments}));
    t["DrawFragment"] = CMD(
        g.activeFragment.active = true;
        g.activeFragment.cubemap = a.s(0);
        g.activeFragment.name = a.s(1);
        g.activeFragment.fadeMs = a.ms(2));
    t["StopFragment"] = CMD(
        g.activeFragment.active = false;
        g.activeFragment.fadeMs = a.ms(0));
    t["ModPlayMovie"] = CMD(
        UiRequest req;
        req.kind = UiRequest::Movie;
        req.choices.push_back(a.s(0));
        g.waitUi(std::move(req)));
    t["LanguagePrompt"] = CMD(g.waitUi({UiRequest::LanguagePrompt}));
    t["Select"] = CMD(
        UiRequest r;
        r.kind = UiRequest::Select;
        int count = a.i(0);
        if (Variable* v = g.vars.get(a.name(1)))
            for (int k = 0; k < count && k < (int)v->strs.size(); k++) r.choices.push_back(v->strs[k]);
        g.waitUi(r));

    // ---------------------------------------------------------------- audio
    t["PlayBGM"] = CMD(g.requestBgm(a.i(0), a.s(1), a.i(2), a.i(3)));
    t["ModPlayBGM"] = CMD(g.requestBgm(a.i(0), a.s(1), a.i(2), a.i(3), a.i(4)));
    t["StopBGM"] = CMD(int s = a.i(0); if (s >= 0 && s < kBgmCount) { g.forgetBgm(s); g.stopSlot(s); });
    t["FadeOutBGM"] = CMD(
        int s = a.i(0);
        if (s >= 0 && s < kBgmCount) { g.forgetBgm(s); fadeOutBgm(g, s, a.ms(1), a.b(2)); }
        else g.warnOnce("FadeOutBGM:" + std::to_string(s), fmt("FadeOutBGM slot %d out of range (ignored)", s)));
    t["ModFadeOutBGM"] = CMD(
        int s = a.i(0);
        if (s >= 0 && s < kBgmCount && g.forgetBgm(s,a.i(3))) fadeOutBgm(g,s,a.ms(1),a.b(2)));
    t["FadeOutMultiBGM"] = CMD(
        for (int c = std::max(0, a.i(0)); c <= a.i(1) && c < kBgmCount; c++) {
            g.forgetBgm(c); g.stopSlot(c, a.ms(2));
        }
        if (a.b(3)) g.waitTime(a.ms(2)));
    t["ChangeVolumeOfBGM"] = CMD(
        int s = kBgmBase + a.i(0);
        if (s >= 0 && s < kVoiceBase) {
            g.slots[s].scriptVolume = a.i(1);
            for (auto& [flow, tracks] : g.music) {
                auto it = tracks.find(s);
                if (it != tracks.end()) it->second.scriptVolume = a.i(1);
            }
            g.audioBackend().setVolume(s, g.slotVolume(s, a.i(1)), a.ms(2));
        });
    t["PlaySE"] = CMD(
        int ch = a.i(0);
        if (ch >= 0 && ch < kSeCount) g.playAudio(kSeBase + ch, g.seFolders(), a.s(1), a.i(2), false, 0));
    t["StopSE"] = CMD(int ch = a.i(0); if (ch >= 0 && ch < kSeCount) g.stopSlot(kSeBase + ch));
    t["FadeOutSE"] = CMD(int ch = a.i(0); if (ch >= 0 && ch < kSeCount) g.stopSlot(kSeBase + ch, a.ms(1)));
    t["WaitToFinishSEPlaying"] = CMD(
        int ch = a.i(0); if (!g.skipping() && ch >= 0 && ch < kSeCount) g.waitSlot(kSeBase + ch));
    t["PlayVoice"] = CMD(g.playVoice(a.i(0), a.s(1), a.i(2)));
    t["ModPlayVoiceLS"] = CMD(g.playVoice(a.i(0), a.s(2), a.i(3), a.b(4) ? a.i(1) : -1));
    t["WaitToFinishVoicePlaying"] = CMD(
        int ch = a.i(0); if (!g.skipping() && ch >= 0 && ch < kVoiceChannelCount) g.waitSlot(kVoiceBase + ch));
    t["ModAddBGMset"] = CMD(g.bgmSets.push_back(a.s(2)));
    t["ModAddSEset"] = CMD(g.seSets.push_back(a.s(2)));
    t["ModAddAudioset"] = CMD(g.audioSets.push_back({a.s(0),a.i(4),a.i(5),a.i(6),a.i(7)}));

    // ---------------------------------------------------------------- backgrounds and scenes
    t["DrawScene"] = CMD(g.touchImage(a.s(0)); g.scene.drawScene(a.s(0), "", 0.45f, g.now(), a.ms(1)); g.waitActions(true));
    t["ChangeScene"] = CMD(g.touchImage(a.s(0)); g.scene.drawScene(a.s(0), "", 0.45f, g.now(), a.ms(2)); g.waitActions(true));
    t["DrawSceneWithMask"] = CMD(
        g.touchImage(a.s(0)); g.touchImage(a.s(1));
        g.scene.drawScene(a.s(0), a.s(1), 0.45f, g.now(), a.ms(4));
        g.waitActions(true));
    t["FadeScene"] = CMD(g.scene.drawScene("black", "", 0.45f, g.now(), a.ms(0)); g.waitActions(true));
    t["FadeSceneWithMask"] = CMD(g.touchImage(a.s(0)); g.scene.drawScene("black", a.s(0), 0.45f, g.now(), a.ms(3)); g.waitActions(true));
    t["DrawBG"] = CMD(g.touchImage(a.s(0)); g.scene.drawBg(a.s(0), g.now(), a.ms(1)); finish(g, a.b(2)));
    t["FadeBG"] = CMD(g.scene.drawBg("black", g.now(), a.ms(0)); finish(g, a.b(1)));
    t["DrawBGWithMask"] = CMD(g.touchImage(a.s(0)); g.scene.drawBg(a.s(0), g.now(), a.ms(3)); finish(g, a.b(4)));

    // ---------------------------------------------------------------- bustshots / sprites
    // DrawBustshot(layer, img, x, y, z, move, ox, oy, oz, _, _, _, type, priority, ms, wait)
    t["DrawBustshot"] = CMD(drawBustshot(g, a.i(0), a.s(1), a.i(2), a.i(3), a.i(4), a.b(5), a.i(6), a.i(7),
                                         a.i(8), a.i(12), a.i(13), a.ms(14), a.b(15)));
    // ModDrawCharacter(layer, char, prefix, expr, x, y, z, move, ox, oy, oz, _, _, _, type, priority, ms, wait)
    t["ModDrawCharacter"] = CMD(
        int layer = a.i(0);
        std::string prefix = a.s(2);
        const std::string expression = a.s(3);
        drawBustshot(g, layer, prefix + expression, a.i(4), a.i(5), a.i(6), a.b(7),
                     a.i(8), a.i(9), a.i(10), a.i(14), a.i(15), a.ms(16), a.b(17));
        g.bindCharacter(layer, a.i(1), prefix, expression));
    // MoveBustshot(layer, img|NULL, x, y, z, _, ms, wait)
    t["MoveBustshot"] = CMD(
        std::string img = a.null(1) ? "" : a.s(1);
        g.touchImage(img);
        g.scene.moveLayer(a.i(0), img, a.f(2), a.f(3), a.f(4), 0, 1, 0, g.now(), g.motionDuration(a.i(6)), false);
        finish(g, a.b(7)));
    // ChangeBustshot(layer, img, ms, wait): swap texture keeping transform/priority/centered.
    t["ChangeBustshot"] = CMD(
        std::string tex = a.s(1);
        g.touchImage(tex);
        if (Layer* l = g.scene.layer(a.i(0))) {
            if (l->active && !l->removeWhenDone && !tex.empty()) {
                double ms = a.ms(2);
                l->invalidateLip();
                l->lipPrefix.clear();
                l->expression.clear();
                l->lipImages = {};
                l->prevTex = l->tex;
                l->tex = tex;
                l->texFade.animateFrom(0, 1, g.now(), ms);
                if (ms <= 0) l->prevTex.clear();
            }
        }
        finish(g, a.b(3)));
    // FadeBustshot(layer, move, x, y, z, angle, ms, wait)
    t["FadeBustshot"] = CMD(
        int layer = a.i(0);
        if (a.b(1)) g.scene.moveLayer(layer, "", a.f(2), a.f(3), a.f(4), a.f(5), 0, 0, g.now(), a.ms(6), false);
        g.scene.fadeLayer(layer, g.now(), a.ms(6));
        finish(g, a.b(7)));
    // DrawBustshotWithFiltering(layer, img, mask, _, x, y, move, ox, oy, oz, z, originx, priority, ms, wait)
    t["DrawBustshotWithFiltering"] = CMD(
        g.touchImage(a.s(1)); g.touchImage(a.s(2));
        g.scene.drawLayerMasked(a.i(0), a.s(1), a.s(2), 0.45f, a.f(4), a.f(5), a.f(10), a.b(6), a.f(7), a.f(8),
                                a.f(9), a.i(12), g.now(), a.ms(13), true);
        finish(g, a.b(14)));
    // ModDrawCharacterWithFiltering(layer, char, prefix, expr, mask, _, x, y, move, ox, oy, oz, z, originx, priority, ms, wait)
    t["ModDrawCharacterWithFiltering"] = CMD(
        int layer = a.i(0);
        std::string prefix = a.s(2);
        const std::string expression = a.s(3);
        std::string img = prefix + expression;
        g.touchImage(img); g.touchImage(a.s(4));
        g.scene.drawLayerMasked(layer, img, a.s(4), 0.45f, a.f(6), a.f(7), a.f(12), a.b(8), a.f(9), a.f(10),
                                a.f(11), a.i(14), g.now(), a.ms(15), true);
        g.bindCharacter(layer, a.i(1), prefix, expression);
        finish(g, a.b(16)));
    // FadeBustshotWithFiltering(layer, mask, style, _, _, _, ms, wait)
    t["FadeBustshotWithFiltering"] = CMD(
        g.touchImage(a.s(1));
        g.scene.fadeLayerMasked(a.i(0), a.s(1), a.i(2) != 0 ? 0.15f : 0.45f, g.now(), a.ms(6));
        finish(g, a.b(7)));
    t["FadeAllBustshots"] = CMD(g.scene.fadeAllBustshots(g.now(), a.ms(0)); finish(g, a.b(1)));
    t["FadeAllBustshots2"] = t["FadeAllBustshots"];
    t["FadeAllBustshots3"] = t["FadeAllBustshots"];
    // DrawSprite(layer, img, mask, x, y, z, ox, oy, angle, _, _, style, alpha, priority, ms, wait)
    t["DrawSprite"] = CMD(
        g.touchImage(a.s(1));
        int x = a.i(3), y = a.i(4);
        float alpha = 1 - std::clamp(a.f(12) / 256.0f, 0.0f, 1.0f);
        Layer* l = g.scene.layer(a.i(0));
        if (!l) return Value();
        l->active = false; // DrawSprite replaces rather than crossfades the texture.
        g.scene.drawLayer(a.i(0), a.s(1), (float)x, (float)y, a.f(5), false, 0, 0, 0, a.i(13), 0, g.now(),
                          a.ms(14), x == 0 && y == 0 && !a.i(6) && !a.i(7), alpha);
        l->priority = a.i(13); l->angle.set(a.f(8));
        l->originX = a.f(6); l->originY = a.f(7);
        finish(g, a.b(15)));
    // DrawSpriteWithFiltering(layer, img, mask, style, x, y, _, _, _, _, priority, ms, wait)
    t["DrawSpriteWithFiltering"] = CMD(
        g.touchImage(a.s(1)); g.touchImage(a.s(2));
        int x = a.i(4), y = a.i(5);
        g.scene.drawLayerMasked(a.i(0), a.s(1), a.s(2), a.i(3) != 0 ? 0.15f : 0.45f, (float)x, (float)y, 0,
                                false, 0, 0, 0, a.i(10), g.now(), a.ms(11), x == 0 && y == 0);
        finish(g, a.b(12)));
    t["FadeSprite"] = CMD(g.scene.fadeLayer(a.i(0), g.now(), a.ms(1)); finish(g, a.b(2)));
    t["FadeSpriteWithFiltering"] = CMD(
        g.scene.fadeLayerMasked(a.i(0), a.s(1), a.i(2) != 0 ? 0.15f : 0.45f, g.now(), a.ms(3));
        finish(g, a.b(4)));
    // MoveSprite(layer, x, y, z, angle, alpha, easing, _, ms, wait)
    t["MoveSprite"] = CMD(
        float alpha = 1 - std::clamp(a.f(5) / 256.0f, 0.0f, 1.0f);
        g.scene.moveLayer(a.i(0), "", a.f(1), a.f(2), a.f(3), a.f(4), alpha, a.i(6), g.now(), g.motionDuration(a.i(8)), true);
        finish(g, a.b(9)));
    t["DrawFace"] = CMD(
        g.touchImage(a.s(0));
        Layer& f = g.scene.face;
        f.reset(); f.active = true; f.tex = a.s(0); f.priority = 63; f.x.set(0); f.y.set(0); f.scale.set(1);
        f.alpha.animateFrom(0, 1, g.now(), a.ms(1));
        finish(g, a.b(2)));
    t["FadeFace"] = CMD(
        Layer& f = g.scene.face;
        if (f.active) { f.alpha.animate(0, g.now(), a.ms(0)); f.removeWhenDone = true; }
        finish(g, a.b(1)));
    t["ModSetLayerFilter"] = CMD(
        if (Layer* l = g.scene.layer(a.i(0))) { l->filterAlpha = a.i(1); l->filter = a.s(2); });

    // ---------------------------------------------------------------- effects
    // ShakeScreen(vector, level, speed, loops, attenuation): always waits.
    t["ShakeScreen"] = CMD(
        if (!g.skipping()) {
            g.scene.startShake(a.i(0), a.f(1), a.i(2), std::max(1, a.i(3)), a.f(4), g.now());
            g.waitActions();
        });
    t["ShakeScreenSx"] = CMD(
        if (!g.skipping()) { g.scene.startShake(a.i(0), a.f(1), 50, 3, 20, g.now()); g.waitActions(); });
    // StartShakingOfAllObjects(speed, level, attenuation, vector, loops, wait)
    t["StartShakingOfAllObjects"] = CMD(
        if (!g.skipping()) { g.scene.startShake(a.i(3), a.f(1), a.i(0), a.i(4), a.f(2), g.now()); finish(g, a.b(5) && a.i(4) > 0); });
    t["StartShakingOfBustshot"] = CMD(
        if (!g.skipping()) { g.scene.startShake(a.i(4), a.f(2), a.i(1), a.i(5), a.f(3), g.now()); finish(g, a.b(6) && a.i(5) > 0); });
    t["StartShakingOfSprite"] = t["StartShakingOfBustshot"];
    t["StartShakingOfWindow"] = CMD();
    t["TerminateShakingOfAllObjects"] = CMD(g.scene.stopShake());
    t["TerminateShakingOfBustshot"] = CMD(g.scene.stopShake());
    t["TerminateShakingOfSprite"] = CMD(g.scene.stopShake());
    t["TerminateShakingOfWindow"] = CMD();
    // DrawFilm(type, r, g, b, power, style, ms, wait)
    t["DrawFilm"] = CMD(
        g.scene.drawFilm(a.i(0), a.i(1), a.i(2), a.i(3), std::clamp(a.f(4) / 256.0f, 0.0f, 1.0f), a.i(5), g.now(), a.ms(6));
        finish(g, a.b(7)));
    t["FadeFilm"] = CMD(g.scene.fadeFilm(g.now(), a.ms(0)); finish(g, a.b(1)));
    t["Negative"] = CMD(g.scene.drawFilm(3, 0, 0, 0, 1, 0, g.now(), a.ms(0)); finish(g, a.b(1)));
    for (const char* unsupported : {"EnableHorizontalGradation", "DisableGradation", "EnlargeScreen",
                                    "DisableEffector", "EnableBlur", "DisableBlur", "BlurOffOn",
                                    "ControlMotionOfSprite", "MoveSpriteEx", "GetPositionOfSprite",
                                    "DrawStandgraphic", "DrawBustFace", "PlusStandgraphic1", "PlusStandgraphic2",
                                    "PlusStandgraphic3"})
        t[unsupported] = CMD();

    // ---------------------------------------------------------------- 07th-Mod configuration
    t["ModAddArtset"] = CMD(g.assets.artsets.push_back({a.s(0), a.s(1), a.s(2)}));
    t["ModClearArtsets"] = CMD(g.assets.artsets.clear());
    // DLL enum names differ from the corresponding compiler entry points.
    t["ViewTips"] = t.at("ShowTips");
    t["ViewChapterScreen"] = t.at("ShowChapterScreen");
    t["ViewExtras"] = t.at("ShowExtras");
    t["ChapterPreview"] = t.at("ShowChapterPreview");
    t["SetTextFade"] = t.at("SetValidityOfTextFade");
    t["SetGuiPosition"] = t.at("SetGUIPosition");
    return t;
}

} // namespace

const std::unordered_map<std::string_view, Handler>& commandTable() {
    static const std::unordered_map<std::string_view, Handler>& t = buildTable();
    return t;
}

} // namespace mg
