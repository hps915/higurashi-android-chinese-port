// Finds game files under StreamingAssets. Lookups are case-insensitive (the data comes from
// Windows, phone storage is case-sensitive) and directory listings are cached.
#pragma once
#include <map>
#include <functional>
#include <set>
#include <string>
#include <vector>

namespace mg {

class Assets {
public:
    explicit Assets(std::string root); // StreamingAssets directory, with or without trailing '/'

    const std::string& root() const { return root_; }
    // Real path of `relative` ("CG/Sprite/Re1.png" in any case), or "" if it doesn't exist.
    std::string find(const std::string& relative);
    std::function<std::string(const std::string&)> media;
    // Lists files (not directories) in a directory, real names.
    std::vector<std::string> listFiles(const std::string& relativeDir);

    // Image lookup: script name (e.g. "sprite/re1b_def_a1_0") -> real PNG path, or "" if there
    // is none (the name is then in `missing`). Searched as 07th-Mod's AssetManager does:
    //  - in Japanese, every folder is searched for "<name>_j.png" before any "<name>.png";
    //  - the folders are those of the current artset (see `artsets`), "OGBackgrounds" first
    //    while backgroundSet is 1 and never while it is 0;
    //  - unless the artset is 0, a "sprite/" or "portrait/" image a folder doesn't have is
    //    looked for with its last character replaced by 0, 1 and 2 in that folder before the
    //    next one is tried (the other mouth frames).
    // `folder` receives the folder the image was found in ("CG", "CGAlt", ...; "" if none), as
    // registered. GHideCG goes by it: "scene/" images found in "CG" are the Console CGs to skip.
    std::string findImage(const std::string& name, bool japanese, std::string* folder = nullptr);
    // Quiet lookups do not record misses. Exact lookups never substitute another mouth suffix.
    std::string findImageQuiet(const std::string& name, bool japanese, std::string* folder = nullptr,
                               bool exact = true);
    // Audio lookup: folder cascade like "BGM" or "OGBGM:BGM".
    std::string findAudio(const std::string& folders, const std::string& name);

    // Artsets from ModAddArtset; the current one is chosen by the GArtStyle flag. With none
    // registered, artset 1 is "CGAlt:CG" and every other index "CG"; an index past the table is
    // "CG" as well.
    struct Artset { std::string name, nameJp, folders; };
    std::vector<Artset> artsets;
    int artset = 0;
    int backgroundSet = 0; // GBackgroundSet: 1 looks in OGBackgrounds before the artset's folders,
                           // 0 never looks there
    // Optional, set by the host: true while it fast-forwards through the script and resolves no
    // media. findImage and findAudio then return "" without asking the media provider and
    // without recording a miss, so nothing of it is remembered as missing afterwards.
    std::function<bool()> isSeeking;

    // Names that were looked up but not found (for the error log / tests).
    std::set<std::string> missing;

private:
    std::string lookupImage(const std::string& name, bool japanese, std::string* folder, bool exact, bool quiet);
    const std::vector<std::string>& imageFolders() const;
    struct Dir {
        bool loaded = false;
        std::map<std::string, std::string> entries; // lowercase name -> real name
        std::set<std::string> dirs;                 // lowercase names that are directories
    };
    Dir& dir(const std::string& realPath);
    std::string root_;
    std::map<std::string, Dir> cache_;
    std::map<std::string, std::string> found_; // lookup cache
    mutable bool imageFoldersValid_ = false;
    mutable int cachedArtset_ = -1;
    mutable int cachedBackgroundSet_ = -1;
    mutable size_t cachedArtsetsSize_ = 0;
    mutable std::string cachedActiveFolders_;
    mutable std::vector<std::string> cachedImageFolders_;
};

} // namespace mg
