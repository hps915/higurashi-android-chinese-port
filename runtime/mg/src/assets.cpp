#include "assets.h"

#include <filesystem>
#include <sys/stat.h>

#include <sstream>

#include "util.h"

namespace mg {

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
    std::stringstream ss(key);
    std::string part;
    std::vector<std::string> parts;
    while (std::getline(ss, part, '/')) if (!part.empty()) parts.push_back(part);
    for (size_t i = 0; i < parts.size(); i++) {
        Dir& d = dir(path);
        auto it = d.entries.find(parts[i]);
        if (it == d.entries.end()) { found_[key] = ""; return ""; }
        bool last = i + 1 == parts.size();
        if (!last && !d.dirs.count(parts[i])) { found_[key] = ""; return ""; }
        if (last && d.dirs.count(parts[i])) { found_[key] = ""; return ""; }
        path += "/" + it->second;
    }
    found_[key] = path;
    return path;
}

std::vector<std::string> Assets::listFiles(const std::string& relativeDir) {
    std::string path = root_;
    if (!relativeDir.empty()) {
        // Resolve the directory case-insensitively.
        std::stringstream ss(lower(relativeDir));
        std::string part;
        while (std::getline(ss, part, '/')) {
            if (part.empty()) continue;
            Dir& d = dir(path);
            auto it = d.entries.find(part);
            if (it == d.entries.end() || !d.dirs.count(part)) return {};
            path += "/" + it->second;
        }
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
        std::stringstream ss(activeFolders);
        std::string folder;
        while (std::getline(ss, folder, ':')) if (!folder.empty()) folders.push_back(folder);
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
    for (int round = 0; round < (japanese ? 2 : 1); round++) {
        // Japanese: every folder is searched for "<name>_j.png" before any "<name>.png".
        const std::string ext = round == 0 && japanese ? "_j.png" : ".png";
        for (auto& f : cascade) {
            const std::string dir = lower(f) + "/";
            auto found = [&](const std::string& file) { return lookup(dir + file + ext); };
            std::string p = found(target);
            if (p.empty() && lipsync)
                for (char digit = '0'; digit <= '2' && p.empty(); digit++)
                    if (digit != target.back()) p = found(stem + digit);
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
    std::stringstream ss(folders);
    std::string folder;
    while (std::getline(ss, folder, ':')) {
        if (folder.empty()) continue;
        std::string rel = folder + "/" + name + ".ogg";
        std::string p = media ? media(rel) : find(rel);
        if (!p.empty()) return p;
    }
    missing.insert("audio:" + lower(folders + "/" + name));
    return "";
}

} // namespace mg
