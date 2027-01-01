#include "assets.h"

#include <filesystem>
#include <set>
#include <string_view>

#include "util.h"

namespace mg {
namespace {

template <typename Fn>
void forEachSegment(std::string_view input, char delim, Fn&& fn) {
    size_t start = 0;
    while (start <= input.size()) {
        size_t pos = input.find(delim, start);
        if (pos == std::string_view::npos) pos = input.size();
        if (pos > start) fn(input.substr(start, pos - start));
        if (pos == input.size()) break;
        start = pos + 1;
    }
}

} // namespace

Assets::Assets(std::string root) : root_(std::move(root)) {
    while (root_.size() > 1 && root_.back() == '/') root_.pop_back();
}

Assets::Dir& Assets::dir(const std::string& realPath) {
    Dir& d = cache_[realPath];
    if (d.loaded) return d;
    d.loaded = true;
    namespace fs = std::filesystem;
    std::error_code ec;
    for (auto& entry : fs::directory_iterator(fs::u8path(realPath), ec)) {
        auto n = entry.path().filename().u8string();
        auto key = lower(n);
        if (!d.entries.emplace(key, n).second) throw std::runtime_error("ambiguous asset: " + n);
        if (entry.is_directory()) d.dirs.insert(key);
    }
    if (ec && ec != std::errc::no_such_file_or_directory) throw std::runtime_error(ec.message());
    return d;
}

std::string Assets::find(const std::string& relative) {
    std::string key = lower(relative);
    for (auto& c : key) if (c == '\\') c = '/';
    auto hit = found_.find(key);
    if (hit != found_.end()) return hit->second;

    std::string path = root_;
    std::vector<std::string_view> parts;
    forEachSegment(key, '/', [&](std::string_view part) { parts.push_back(part); });
    std::string partKey;
    for (size_t i = 0; i < parts.size(); i++) {
        Dir& d = dir(path);
        partKey.assign(parts[i]);
        auto it = d.entries.find(partKey);
        if (it == d.entries.end()) { found_[key] = ""; return ""; }
        bool last = i + 1 == parts.size();
        if (!last && !d.dirs.count(partKey)) { found_[key] = ""; return ""; }
        if (last && d.dirs.count(partKey)) { found_[key] = ""; return ""; }
        path += "/" + it->second;
    }
    found_[key] = path;
    return path;
}

std::vector<std::string> Assets::listFiles(const std::string& relativeDir) {
    std::string path = root_;
    if (!relativeDir.empty()) {
        // Resolve the directory case-insensitively.
        const std::string key = lower(relativeDir);
        bool missingDir = false;
        std::string partKey;
        forEachSegment(key, '/', [&](std::string_view part) {
            if (missingDir) return;
            Dir& d = dir(path);
            partKey.assign(part);
            auto it = d.entries.find(partKey);
            if (it == d.entries.end() || !d.dirs.count(partKey)) { missingDir = true; return; }
            path += "/" + it->second;
        });
        if (missingDir) return {};
    }
    std::vector<std::string> out;
    Dir& d = dir(path);
    for (auto& [l, real] : d.entries)
        if (!d.dirs.count(l)) out.push_back(real);
    return out;
}

// The images that may be replaced by another mouth frame: the last character is the frame.
static bool isSpriteOrPortrait(const std::string& name) {
    return name.rfind("sprite/", 0) == 0 || name.rfind("portrait/", 0) == 0;
}

// The folders findImage searches, most specific first and each once: those of the current
// artset, with OGBackgrounds in front while backgroundSet is 1 and left out while it is 0.
const std::vector<std::string>& Assets::imageFolders() const {
    static const std::string kEmpty;
    const std::string& activeFolders =
        (artset >= 0 && static_cast<size_t>(artset) < artsets.size()) ? artsets[artset].folders : kEmpty;
    if (imageFoldersValid_ && cachedArtset_ == artset && cachedBackgroundSet_ == backgroundSet &&
        cachedArtsetsSize_ == artsets.size() && cachedActiveFolders_ == activeFolders) {
        return cachedImageFolders_;
    }
    std::vector<std::string> folders;
    if (artsets.empty()) {
        if (artset == 1) folders = {"CGAlt", "CG"};
    } else if (artset >= 0 && artset < (int)artsets.size()) {
        forEachSegment(activeFolders, ':', [&](std::string_view folder) {
            folders.emplace_back(folder);
        });
        if (backgroundSet == 0) {
            auto skip = [](const std::string& f) { return lower(f) == "ogbackgrounds"; };
            folders.erase(std::remove_if(folders.begin(), folders.end(), skip), folders.end());
        }
    }
    if (folders.empty()) folders = {"CG"}; // none registered, none left, or an index past the table
    std::vector<std::string> cascade;
    std::set<std::string> seen;
    auto add = [&](const std::string& f) { if (seen.insert(lower(f)).second) cascade.push_back(f); };
    if (backgroundSet == 1) add("OGBackgrounds");
    for (auto& f : folders) add(f);
    cachedImageFolders_ = std::move(cascade);
    cachedArtset_ = artset;
    cachedBackgroundSet_ = backgroundSet;
    cachedArtsetsSize_ = artsets.size();
    cachedActiveFolders_ = activeFolders;
    imageFoldersValid_ = true;
    return cachedImageFolders_;
}

std::string Assets::findImage(const std::string& name, bool japanese, std::string* folder) {
    return lookupImage(name, japanese, folder, false, false);
}

std::string Assets::findImageQuiet(const std::string& name, bool japanese, std::string* folder, bool exact) {
    return lookupImage(name, japanese, folder, exact, true);
}

std::string Assets::lookupImage(const std::string& name, bool japanese, std::string* folder, bool exact, bool quiet) {
    if (folder) folder->clear();
    if (isSeeking && isSeeking()) return "";
    auto lookup = [&](const std::string& path) { return media ? media(path) : find(path); };
    std::string target = lower(name);
    for (auto& c : target) if (c == '\\') c = '/';
    // Another mouth frame (the last character) may stand in for a missing sprite or portrait,
    // but not in artset 0, where missing sprites are meant to be noticed.
    const bool lipsync = !exact && artset != 0 && isSpriteOrPortrait(target);
    const std::string stem = target.substr(0, target.size() ? target.size() - 1 : 0);
    const std::vector<std::string>& cascade = imageFolders();
    std::string candidate;
    candidate.reserve(target.size() + 24);
    for (int round = 0; round < (japanese ? 2 : 1); round++) {
        // Japanese: every folder is searched for "<name>_j.png" before any "<name>.png".
        const std::string_view ext = round == 0 && japanese ? "_j.png" : ".png";
        for (auto& f : cascade) {
            const std::string dir = lower(f);
            auto tryFile = [&](std::string_view file) {
                candidate.clear();
                candidate.append(dir).push_back('/');
                candidate.append(file).append(ext);
                return lookup(candidate);
            };
            std::string p = tryFile(target);
            if (p.empty() && lipsync)
                for (char digit = '0'; digit <= '2' && p.empty(); digit++)
                    if (digit != target.back()) {
                        candidate.clear();
                        candidate.append(dir).push_back('/');
                        candidate.append(stem).push_back(digit);
                        candidate.append(ext);
                        p = lookup(candidate);
                    }
            if (!p.empty()) {
                if (folder) *folder = f;
                return p;
            }
        }
    }
    if (!quiet) missing.insert("image:" + target);
    return "";
}

std::string Assets::findAudio(const std::string& folders, const std::string& name) {
    if (isSeeking && isSeeking()) return "";
    std::string rel;
    rel.reserve(folders.size() + name.size() + 6);
    std::string found;
    bool hit = false;
    forEachSegment(folders, ':', [&](std::string_view folder) {
        if (hit) return;
        rel.clear();
        rel.append(folder).push_back('/');
        rel.append(name).append(".ogg");
        std::string p = media ? media(rel) : find(rel);
        if (!p.empty()) { found = std::move(p); hit = true; }
    });
    if (hit) return found;
    missing.insert("audio:" + lower(folders + "/" + name));
    return "";
}

} // namespace mg
