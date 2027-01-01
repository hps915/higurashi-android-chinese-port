#include "memory.h"
#include "util.h"

#include <cctype>
#include <climits>
#include <string_view>

namespace mg {
namespace {

bool isAsciiAlpha(char c) {
    return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
}

bool isIdentChar(char c) {
    return isAsciiAlpha(c) || (c >= '0' && c <= '9') || c == '_';
}

bool isDayFlag(std::string_view name, char prefix) {
    if (name.size() < 5 || name.front() != prefix || name.substr(name.size() - 3) != "Day")
        return false;
    for (size_t i = 1; i + 3 < name.size(); ++i)
        if (!isAsciiAlpha(name[i])) return false;
    return true;
}

void skipWs(std::string_view s, size_t& i) {
    while (i < s.size() && std::isspace(static_cast<unsigned char>(s[i]))) ++i;
}

bool matchFlagTableEntry(std::string_view line, std::string_view& idOut, std::string_view& nameOut) {
    size_t i = 0;
    skipWs(line, i);
    if (line.substr(i, 4) != "{id:") return false;
    i += 4;
    skipWs(line, i);
    const size_t idStart = i;
    while (i < line.size() && line[i] >= '0' && line[i] <= '9') ++i;
    if (i == idStart) return false;
    idOut = line.substr(idStart, i - idStart);
    if (i >= line.size() || line[i] != ',') return false;
    ++i;
    skipWs(line, i);
    if (line.substr(i, 5) != "name:") return false;
    i += 5;
    skipWs(line, i);
    if (i >= line.size() || line[i] != '"') return false;
    ++i;
    const size_t nameStart = i;
    while (i < line.size() && isIdentChar(line[i])) ++i;
    if (i == nameStart || i >= line.size() || line[i] != '"') return false;
    nameOut = line.substr(nameStart, i - nameStart);
    ++i;
    skipWs(line, i);
    if (i >= line.size() || line[i] != '}') return false;
    ++i;
    if (i < line.size() && line[i] == ',') ++i;
    skipWs(line, i);
    return i == line.size();
}

void applyGlobalDefaults(const std::unordered_map<std::string, int>& ids, std::map<int, int>& global) {
    const std::pair<const char*, int> defaults[] = {
        {"GMessageSpeed", 60}, {"GAutoSpeed", 50}, {"GAutoAdvSpeed", 50}, {"GWindowOpacity", 50},
        {"GUsePrompts", 1}, {"GVoiceVolume", 75}, {"GBGMVolume", 50},
        {"GSEVolume", 50}, {"GUseSystemSound", 1}, {"GLanguage", 1}, {"GVChie", 1}, {"GVEiji", 1},
        {"GVKana", 1}, {"GVKira", 1}, {"GVMast", 1}, {"GVMura", 1}, {"GVRiho", 1}, {"GVRmn_", 1},
        {"GVSari", 1}, {"GVTika", 1}, {"GVYayo", 1}, {"GVOther", 1}, {"GArtStyle", 1}, {"GLipSync", 1},
    };
    global.clear();
    for (auto& d : defaults) {
        auto it = ids.find(d.first);
        if (it != ids.end()) global[it->second] = d.second;
    }
}

} // namespace

Flags::Flags() {
    // Flag name -> ID table of the MangaGamer engine (with the 07th-Mod additions).
    // Local and global flags are separate tables that share these IDs.
    ids_ = {
        {"LOCALWORK_NO_RESULT", 0}, {"TipsMode", 1}, {"SelectResult", 2}, {"ChapterNumber", 10},
        {"LOnikakushiDay", 30}, {"LTextFade", 31},
        {"GFlag_FirstPlay", 0}, {"GFlag_GameClear", 1}, {"GQsaveNum", 2}, {"GOnikakushiDay", 3},
        {"GHighestChapter", 3}, {"GTotalTips", 9},
        {"GMessageSpeed", 10}, {"GAutoSpeed", 11}, {"GAutoAdvSpeed", 12},
        {"GUsePrompts", 13}, {"GSlowSkip", 14}, {"GSkipUnread", 15}, {"GClickDuringAuto", 16},
        {"GRightClickMenu", 17}, {"GWindowOpacity", 18}, {"GVoiceVolume", 19}, {"GBGMVolume", 20},
        {"GSEVolume", 21}, {"GCutVoiceOnClick", 22}, {"GUseSystemSound", 23}, {"GLanguage", 24},
        {"GVChie", 30}, {"GVEiji", 31}, {"GVKana", 32}, {"GVKira", 33}, {"GVMast", 34}, {"GVMura", 35},
        {"GVRiho", 36}, {"GVRmn_", 37}, {"GVSari", 38}, {"GVTika", 39}, {"GVYayo", 40}, {"GVOther", 41},
        {"GArtStyle", 50}, {"GHideButtons", 51},
        // B-era tip and fragment local slots (free in Ep01-04 local tables; overridden by Ep08 localflags.txt).
        {"NewTipsStart", 50}, {"NewTipsCount", 51}, {"TipsCount", 52}, {"LChapterPreviewMode", 53},
        {"LFragmentLoop", 54}, {"LFragmentMiss", 55}, {"LFragmentPage", 56},
        {"LFragmentFinal", 57}, {"LFragmentRead", 58},
        {"GADVMode", 500}, {"GLinemodeSp", 501}, {"GCensor", 502}, {"GEffectExtend", 503},
        {"GAltBGM", 504}, {"GAltSE", 505}, {"GAltBGMflow", 506}, {"GAltSEflow", 507}, {"GAltVoice", 508},
        {"GAltVoicePriority", 509}, {"GCensorMaxNum", 510}, {"GEffectExtendMaxNum", 511},
        {"GAltBGMflowMaxNum", 512}, {"GAltSEflowMaxNum", 513}, {"GMOD_SETTING_LOADER", 514},
        {"GFlagForTest1", 515}, {"GFlagForTest2", 516}, {"GFlagForTest3", 517}, {"NVL_in_ADV", 518},
        {"LFlagMonitor", 519}, {"DisableModHotkey", 520}, {"GMOD_DEBUG_MODE", 521}, {"GLipSync", 522},
        {"GVideoOpening", 523}, {"GChoiceMode", 524}, {"GHideCG", 525}, {"GRyukishiMode", 526},
        {"GStretchBackgrounds", 527}, {"GBackgroundSet", 528}, {"GAudioSet", 529},
        {"GRyukishiMode43Aspect", 530}, {"GRyukishiMode43CGScalingMode", 531},
    };
    applyGlobalDefaults(ids_, global_);
    resetLocals();
    globalsDirty_ = false;
}

bool Flags::parseFlagTableText(const std::string& text,
                               std::vector<std::pair<std::string, int>>& out,
                               std::string& error) {
    out.clear();
    error.clear();
    size_t pos = 0;
    if (text.size() >= 3 &&
        static_cast<unsigned char>(text[0]) == 0xEF &&
        static_cast<unsigned char>(text[1]) == 0xBB &&
        static_cast<unsigned char>(text[2]) == 0xBF) {
        pos = 3;
    }
    int lineNo = 0;
    while (pos <= text.size()) {
        size_t end = text.find('\n', pos);
        if (end == std::string::npos) end = text.size();
        std::string_view line(text.data() + pos, end - pos);
        if (!line.empty() && line.back() == '\r') line.remove_suffix(1);
        ++lineNo;

        size_t first = 0;
        skipWs(line, first);
        size_t last = line.size();
        while (last > first && std::isspace(static_cast<unsigned char>(line[last - 1]))) --last;
        const std::string_view trimmed = line.substr(first, last - first);
        if (!trimmed.empty() && trimmed != "[" && trimmed != "]") {
            std::string_view idStr, name;
            if (!matchFlagTableEntry(line, idStr, name)) {
                error = "invalid flag table line " + std::to_string(lineNo);
                out.clear();
                return false;
            }
            long long parsed = 0;
            for (char c : idStr) {
                parsed = parsed * 10 + (c - '0');
                if (parsed > INT_MAX) {
                    error = "flag id overflow at line " + std::to_string(lineNo);
                    out.clear();
                    return false;
                }
            }
            out.emplace_back(std::string(name), static_cast<int>(parsed));
        }
        if (end == text.size()) break;
        pos = end + 1;
    }
    if (out.empty()) {
        error = "flag table is empty";
        return false;
    }
    return true;
}

bool Flags::loadFlagTables(const std::string& localPath, const std::string& globalPath, std::string& error) {
    std::string localText, globalText;
    if (localPath.empty() || !readFile(localPath, localText)) {
        error = "cannot read localflags: " + localPath;
        return false;
    }
    if (globalPath.empty() || !readFile(globalPath, globalText)) {
        error = "cannot read globalflags: " + globalPath;
        return false;
    }
    std::vector<std::pair<std::string, int>> localEntries, globalEntries;
    if (!parseFlagTableText(localText, localEntries, error)) {
        error = "localflags.txt: " + error;
        return false;
    }
    if (!parseFlagTableText(globalText, globalEntries, error)) {
        error = "globalflags.txt: " + error;
        return false;
    }
    for (const auto& [name, val] : localEntries) ids_[name] = val;
    for (const auto& [name, val] : globalEntries) ids_[name] = val;
    applyGlobalDefaults(ids_, global_);
    resetLocals();
    globalsDirty_ = false;
    return true;
}

int Flags::id(const std::string& name) {
    auto it = ids_.find(name);
    if (it != ids_.end()) return it->second;
    // Other chapters name their day counters after the arc (LWatanagashiDay, GTatarigoroshiDay...);
    // the engine keeps them at the same slots as Onikakushi's.
    int v = isDayFlag(name, 'L') ? 30 : isDayFlag(name, 'G') ? 3 : nextId_++;
    ids_[name] = v;
    return v;
}

void Flags::setGlobal(const std::string& n, int v) {
    int k = id(n);
    auto it = global_.find(k);
    if (it == global_.end() || it->second != v) globalsDirty_ = true;
    global_[k] = v;
}

void Flags::resetLocals() {
    local_.clear();
    for (int i = 0; i < 11; i++) local_[i] = 0;
    local_[id("LTextFade")] = 1;
    local_[id("NVL_in_ADV")] = 0;
    local_[id("DisableModHotkey")] = 0;
    local_[id("LFlagMonitor")] = 0;
}

void Variables::declare(const std::string& name, bool isString, int size, int scope) {
    Variable v;
    v.scope = scope;
    v.isString = isString;
    int n = size > 0 ? size : 1;
    if (isString) v.strs.assign(n, std::string());
    else v.ints.assign(n, 0);
    vars_[name] = std::move(v); // redeclaring (re-entering a block) resets it
}

Variable* Variables::get(const std::string& name) {
    auto it = vars_.find(name);
    return it == vars_.end() ? nullptr : &it->second;
}

void Variables::dropAbove(int scope) {
    for (auto it = vars_.begin(); it != vars_.end();) {
        if (it->second.scope > scope) it = vars_.erase(it);
        else ++it;
    }
}

} // namespace mg
