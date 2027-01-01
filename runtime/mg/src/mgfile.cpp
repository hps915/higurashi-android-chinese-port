#include "mgfile.h"

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <string_view>

#include "util.h"

namespace mg {

const std::vector<std::pair<const char*, int>>& mgOpcodes() {
    static const std::vector<std::pair<const char*, int>> ops = {
    {"StoreValueToLocalWork", 2},
    {"LoadValueFromLocalWork", 1},
    {"SetLocalFlag", 2},
    {"SetGlobalFlag", 2},
    {"GetLocalFlag", 1},
    {"GetGlobalFlag", 1},
    {"CallScript", 1},
    {"JumpScript", 1},
    {"CallSection", 1},
    {"JumpSection", 1},
    {"Wait", 1},
    {"WaitForInput", 0},
    {"SetValidityOfSkipping", 1},
    {"SetValidityOfSaving", 1},
    {"SetValidityOfInput", 1},
    {"SetValidityOfUserEffectSpeed", 1},
    {"OutputLine", 5},
    {"OutputLineAll", 3},
    {"ClearMessage", 0},
    {"SetFontOfMessage", 3},
    {"SetSpeedOfMessage", 2},
    {"DisableWindow", 0},
    {"SpringText", 2},
    {"SetStyleOfMessageSwinging", 1},
    {"Select", 2},
    {"PlayBGM", 4},
    {"StopBGM", 1},
    {"ChangeVolumeOfBGM", 3},
    {"FadeOutBGM", 3},
    {"FadeOutMultiBGM", 4},
    {"PlaySE", 4},
    {"StopSE", 1},
    {"FadeOutSE", 2},
    {"WaitToFinishSEPlaying", 1},
    {"PlayVoice", 3},
    {"WaitToFinishVoicePlaying", 1},
    {"PreloadBitmap", 1},
    {"StartShakingOfAllObjects", 6},
    {"TerminateShakingOfAllObjects", 2},
    {"StartShakingOfWindow", 6},
    {"TerminateShakingOfWindow", 2},
    {"StartShakingOfBustshot", 7},
    {"TerminateShakingOfBustshot", 3},
    {"StartShakingOfSprite", 7},
    {"TerminateShakingOfSprite", 3},
    {"ShakeScreen", 5},
    {"ShakeScreenSx", 2},
    {"DrawBG", 3},
    {"FadeBG", 2},
    {"DrawBGWithMask", 5},
    {"DrawScene", 2},
    {"DrawSceneWithMask", 5},
    {"ChangeScene", 3},
    {"FadeScene", 1},
    {"FadeSceneWithMask", 4},
    {"DrawBustshot", 16},
    {"MoveBustshot", 8},
    {"FadeBustshot", 8},
    {"DrawBustshotWithFiltering", 15},
    {"DrawFace", 3},
    {"FadeFace", 2},
    {"ExecutePlannedControl", 1},
    {"DrawSprite", 16},
    {"DrawSpriteWithFiltering", 13},
    {"FadeSprite", 3},
    {"FadeSpriteWithFiltering", 5},
    {"MoveSprite", 10},
    {"MoveSpriteEx", 11},
    {"ControlMotionOfSprite", 4},
    {"GetPositionOfSprite", 2},
    {"EnableHorizontalGradation", 3},
    {"DisableGradation", 2},
    {"EnlargeScreen", 7},
    {"DisableEffector", 2},
    {"EnableBlur", 3},
    {"DisableBlur", 2},
    {"DrawFilm", 8},
    {"FadeFilm", 2},
    {"SetValidityOfFilmToFace", 1},
    {"FadeAllBustshots", 2},
    {"FadeBustshotWithFiltering", 8},
    {"SetDrawingPointOfMessage", 2},
    {"Negative", 2},
    {"EnableJumpingOfReturnIcon", 0},
    {"SetValidityOfWindowDisablingWhenGraphicsControl", 1},
    {"SetValidityOfInterface", 1},
    {"ShowTips", 1},
    {"ShowChapterScreen", 0},
    {"ShowExtras", 0},
    {"ShowChapterPreview", 0},
    {"SavePoint", 2},
    {"PlaceViewTip", 1},
    {"PlaceViewTip2", 2},
    {"DrawStandgraphic", 6},
    {"DrawBustFace", 4},
    {"PlusStandgraphic1", 2},
    {"PlusStandgraphic2", 2},
    {"PlusStandgraphic3", 2},
    {"FadeAllBustshots2", 2},
    {"FadeAllBustshots3", 2},
    {"BlurOffOn", 2},
    {"TitleScreen", 0},
    {"OpenGallery", 0},
    {"HideGallery", 0},
    {"RevealGallery", 0},
    {"CloseGallery", 0},
    {"SetSkipAll", 1},
    {"SetValidityOfTextFade", 1},
    {"Break", 0},
    {"LanguagePrompt", 0},
    {"GetAchievement", 1},
    {"CheckTipsAchievements", 0},
    {"SetFontId", 1},
    {"SetCharSpacing", 1},
    {"SetLineSpacing", 1},
    {"SetFontSize", 1},
    {"SetWindowPos", 2},
    {"SetWindowSize", 2},
    {"SetWindowMargins", 4},
    {"SetNameFormat", 1},
    {"SetScreenAspect", 1},
    {"SetGUIPosition", 2},
    {"ModEnableNVLModeInADVMode", 0},
    {"ModDisableNVLModeInADVMode", 0},
    {"ModADVModeSettingLoad", 13},
    {"ModNVLModeSettingLoad", 13},
    {"ModNVLADVModeSettingLoad", 13},
    {"ModCallScriptSection", 2},
    {"ModDrawCharacter", 18},
    {"ModDrawCharacterWithFiltering", 17},
    {"ModPlayVoiceLS", 5},
    {"ModPlayMovie", 1},
    {"ModSetConfigFontSize", 1},
    {"ModSetChapterJumpFontSize", 2},
    {"ModSetHighestChapterFlag", 2},
    {"ModGetHighestChapterFlag", 1},
    {"ModSetMainFontOutlineWidth", 1},
    {"ModSetLayerFilter", 3},
    {"ModAddArtset", 3},
    {"ModClearArtsets", 0},
    {"ModRyukishiModeSettingLoad", 13},
    {"ModRyukishiSetGuiPosition", 2},
    {"ModPlayBGM", 5},
    {"ModFadeOutBGM", 4},
    {"ModAddBGMset", 3},
    {"ModAddSEset", 3},
    {"ModAddAudioset", 8},
    {"ModGenericCall", 2}
    };
    return ops;
}

namespace {

class Reader {
public:
    Reader(std::string_view file, const std::string& b, size_t begin, size_t end)
        : file_(file), b_(b), p_(begin), base_(begin), end_(end) {}

    const Opcodes* table = nullptr;
    int depth = 0;
    size_t offset() const { return p_ - base_; }
    bool atEnd() const { return p_ >= end_; }
    void seekData(size_t off) { p_ = base_ + off; }

    [[noreturn]] void fail(const std::string& m) const {
        throw ParseError{std::string(file_), 0, fmt("compiled script: %s at byte %zu", m.c_str(), offset())};
    }
    void need(size_t n) const { if (n > end_ - p_) fail("unexpected end of data"); }
    int16_t i16() { need(2); int16_t v; std::memcpy(&v, &b_[p_], 2); p_ += 2; return v; }
    int32_t i32() { need(4); int32_t v; std::memcpy(&v, &b_[p_], 4); p_ += 4; return v; }
    uint8_t u8() { need(1); return (uint8_t)b_[p_++]; }
    std::string str() {
        // .NET BinaryWriter string: 7-bit encoded length, then UTF-8 bytes.
        uint32_t len = 0;
        for (int shift = 0;; shift += 7) {
            if (shift > 28) fail("bad string length");
            uint8_t c = u8();
            if (shift == 28 && c > 7) fail("string length overflow");
            len |= (uint32_t)(c & 0x7F) << shift;
            if (!(c & 0x80)) break;
        }
        need(len);
        std::string s = b_.substr(p_, len);
        p_ += len;
        return s;
    }

private:
    std::string_view file_;
    const std::string& b_;
    size_t p_, base_, end_;
};

enum ValueType { VNone = 0, VNull, VInt, VString, VBool, VVariable, VOperation, VAssignment, VMath };

Expr readValue(Reader& r);

Expr readCall(Reader& r) {
    int op = r.i16();
    const auto& ops = *r.table;
    if (op < 0 || op >= (int)ops.size()) r.fail(fmt("unknown command number %d", op));
    Expr e;
    e.kind = Expr::Call;
    e.line = op; // compiled opcode for diagnostics
    if (!ops[op].first || ops[op].second < 0) r.fail(fmt("no signature for opcode %d", op));
    e.name = ops[op].first;
    for (int i = 0; i < ops[op].second; i++) e.args.push_back(readValue(r));
    return e;
}

Expr readVariable(Reader& r) {
    Expr v;
    v.kind = Expr::Var;
    v.name = r.str();
    Expr index = readValue(r);
    if (!(index.kind == Expr::Int && index.ival == -1)) v.args.push_back(std::move(index));
    if (r.u8()) { // member access (ST_* structs): keep as "name.member"
        Expr m = readValue(r);
        v.name += "." + (m.kind == Expr::Var ? m.name : std::string("?"));
    }
    return v;
}

Expr readValue(Reader& r) {
    if (++r.depth > 96) r.fail("expression too deep");
    struct Pop { int& n; ~Pop() { --n; } } pop{r.depth};
    int type = r.i16();
    Expr e;
    switch (type) {
    case VNull: e.kind = Expr::Null; return e;
    case VInt: e.kind = Expr::Int; e.ival = r.i32(); return e;
    case VString: e.kind = Expr::Str; e.name = r.str(); return e;
    case VBool: e.kind = Expr::Int; e.ival = r.u8() ? 1 : 0; return e;
    case VVariable: return readVariable(r);
    case VOperation: return readCall(r);
    case VMath: {
        int m = r.i16();
        if (m < 0 || m > (int)MathOp::Mod) r.fail(fmt("unknown math operator %d", m));
        e.kind = Expr::Math;
        e.op = (MathOp)m;
        e.args.push_back(readValue(r));
        e.args.push_back(readValue(r));
        return e;
    }
    default: r.fail(fmt("unknown value type %d", type));
    }
}

} // namespace

ScriptFile loadMg(const std::string& name, const std::string& b) {
    return loadMg(name, b, mgOpcodes());
}

ScriptFile loadMg(const std::string& name, const std::string& b, const Opcodes& ops) {
    Reader h(name, b, 0, b.size());
    if (b.size() < 20 || b.compare(0, 4, "MGSC") != 0) h.fail("not an MGSC file");
    h.seekData(4);
    if (h.i32() != 1) h.fail("unsupported version");
    int nBlocks = h.i32(), nLines = h.i32(), dataLen = h.i32();
    if (nBlocks < 0 || nLines < 0 || dataLen < 0) h.fail("bad header");
    std::vector<std::pair<std::string, int>> blocks;
    for (int i = 0; i < nBlocks; i++) {
        std::string bn = h.str();
        blocks.push_back({bn, h.i32()});
    }
    std::vector<int> lines;
    for (int i = 0; i < nLines; i++) lines.push_back(h.i32());
    size_t dataStart = h.offset();
    if (dataStart > b.size() || (size_t)dataLen != b.size() - dataStart) h.fail("data segment past end of file");

    ScriptFile f;
    f.name = name;
    Reader r(name, b, dataStart, dataStart + dataLen);
    r.table = &ops;
    int line = -1;
    bool marked = false;
    // Instruction index at each byte offset where one starts; jumps are byte offsets (monotonically increasing).
    std::vector<std::pair<int, int>> at;
    at.reserve(dataLen / 8 + 16);
    std::vector<std::pair<int, int>> fixups; // (instruction index, byte target)
    while (!r.atEnd()) {
        int off = (int)r.offset();
        int cmd = r.i16();
        at.emplace_back(off, (int)f.code.size());
        if (cmd == 1) { line = r.i32(); marked = true; continue; }
        Instr in;
        in.line = line;
        in.markedLine = marked && line >= 0;
        marked = false;
        in.offset = off;
        switch (cmd) {
        case 0: in.kind = Instr::Return; break;
        case 2: in.kind = Instr::Call; in.expr = readCall(r); break;
        case 3:
            in.kind = Instr::If;
            in.expr = readValue(r);
            fixups.push_back({(int)f.code.size(), r.i32()});
            break;
        case 4: {
            in.kind = Instr::Decl;
            in.type = r.str();
            in.name = r.str();
            Expr size = readValue(r);
            in.size = size.kind == Expr::Int ? size.ival : 0;
            break;
        }
        case 5:
            in.kind = Instr::Assign;
            in.target = readValue(r);
            if (in.target.kind != Expr::Var) r.fail("assignment to a non-variable");
            in.expr = readValue(r);
            break;
        case 6:
            in.kind = Instr::Jump;
            fixups.push_back({(int)f.code.size(), r.i32()});
            break;
        default: r.fail(fmt("unknown command type %d", cmd));
        }
        in.endOffset = (int)r.offset();
        f.code.push_back(std::move(in));
    }
    // A target may point at a LineNum (no instruction): use the next instruction after it.
    auto resolve = [&](int byteOff) -> int {
        if (byteOff == dataLen) return (int)f.code.size();
        auto it = std::lower_bound(at.begin(), at.end(), byteOff,
                                   [](const std::pair<int, int>& entry, int value) { return entry.first < value; });
        if (it == at.end() || it->first != byteOff) r.fail(fmt("invalid target %d", byteOff));
        return it->second;
    };
    for (int off : lines) resolve(off);
    for (auto& [idx, target] : fixups) f.code[idx].jump = resolve(target);
    for (auto& [bn, off] : blocks) f.blocks[bn] = resolve(off);
    return f;
}

} // namespace mg
