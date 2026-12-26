// Synthetic tests for Assets::findImage: the 03-01..03-07 vectors of
// 技术核查-03-立绘背景与资源回退 (the lookup order of the 07th-Mod AssetManager), several sprites
// switching artsets at once, and lookups while the host seeks. Every fixture makes empty
// placeholder files in a new folder; no game data is read.
// Usage: image_lookup [folder for the fixtures]      (link with -municode under MinGW)
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <functional>
#include <initializer_list>
#include <random>
#include <stdexcept>
#include <string>
#include <type_traits>
#include <utility>
#include <vector>

#include "assets.h"
#include "util.h"

namespace fs = std::filesystem;
using mg::Assets;

// The tests also build against Assets as it was before the 03 additions, to show the old lookup
// failing: what it lacks (GBackgroundSet, the folder, the seek hook) is then left alone.
template <class A, class = void> struct Has03 : std::false_type {};
template <class A> struct Has03<A, std::void_t<decltype(std::declval<A&>().backgroundSet = 0)>> : std::true_type {};
template <class A> void setBackground(A& a, int value) {
    if constexpr (Has03<A>::value) a.backgroundSet = value;
}
template <class A> int backgroundSetOf(A& a) {
    if constexpr (Has03<A>::value) return a.backgroundSet;
    return -1;
}
template <class A> void setSeeking(A& a, std::function<bool()> seeking) {
    if constexpr (Has03<A>::value) a.isSeeking = std::move(seeking);
}
// The lookup, leaving `folder` as the caller handed it over.
template <class A> std::string findImageInto(A& a, const std::string& name, bool japanese, std::string& folder) {
    if constexpr (Has03<A>::value) return a.findImage(name, japanese, &folder);
    else return a.findImage(name, japanese);
}
template <class A> std::string findImage(A& a, const std::string& name, bool japanese, std::string& folder) {
    folder.clear();
    return findImageInto(a, name, japanese, folder);
}

static int checks = 0, failures = 0;
static std::string g_nonCanonical; // the first path handed to a provider that was not lower-case with '/'
static std::string show(const std::string& s) { return "\"" + s + "\""; }
static std::string show(const char* s) { return s ? show(std::string(s)) : "null"; }
static std::string show(const std::vector<std::string>& v) {
    std::string out = "[";
    for (size_t i = 0; i < v.size(); i++) out += (i ? ", " : "") + show(v[i]);
    return out + "]";
}
#define CHECK(cond) do { checks++; if (!(cond)) { failures++; std::printf("    FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); } } while (0)
#define CHECK_EQ(a, b) do { checks++; auto _a = (a); auto _b = (b); if (!(_a == _b)) { failures++; \
    std::printf("    FAIL %s:%d: %s == %s\n      got:      %s\n      expected: %s\n", __FILE__, __LINE__, #a, #b, \
                show(_a).c_str(), show(_b).c_str()); } } while (0)

static std::string canonical(const std::string& path) {
    std::string s = mg::lower(path);
    for (auto& c : s) if (c == '\\') c = '/';
    return s;
}

// An expected list of probes. Compared without regard to case, like Fixture::probes(): the
// order and the identity of the paths matter here, not their spelling.
static std::vector<std::string> paths(std::initializer_list<const char*> xs) {
    std::vector<std::string> out;
    for (auto* x : xs) out.push_back(canonical(x));
    return out;
}

static std::string scratch(const std::string& base) {
    std::random_device rng;
    for (int i = 0; i < 10; ++i) {
        std::string dir = base + "/images 夹具 " + std::to_string(rng());
        if (fs::create_directory(fs::u8path(dir))) return fs::absolute(fs::u8path(dir)).generic_u8string();
    }
    throw std::runtime_error("cannot create a fixture folder in " + base);
}

// A StreamingAssets folder of empty placeholder files. The lookup goes through a media provider
// (as on Android) that notes every path it is asked for and then reads the real folder.
struct Fixture {
    std::string root;
    Assets assets;
    std::string folder;             // cascade folder of the last lookup ("" if nothing was found)
    std::vector<std::string> asked; // paths asked for since the last lookup, as handed over
    bool images = true;             // the current lookup is an image one (provider paths are checked for those)

    Fixture(const std::string& base, const std::vector<std::string>& files) : root(scratch(base)), assets(root) {
        for (auto& f : files) put(f);
        assets.media = [this](const std::string& path) {
            if (images && g_nonCanonical.empty() && canonical(path) != path) g_nonCanonical = path;
            asked.push_back(path);
            return assets.find(path);
        };
    }
    void put(const std::string& relative) {
        fs::path p = fs::u8path(root) / fs::u8path(relative);
        fs::create_directories(p.parent_path());
        std::ofstream(p, std::ios::binary);
    }
    void useArtsets(const std::vector<std::string>& sets) {
        assets.artsets.clear();
        for (auto& s : sets) assets.artsets.push_back({"", "", s});
    }
    // Real path of the image relative to the root ("" if there is none); see `folder` and `asked`.
    std::string image(const std::string& name, bool japanese = false) {
        asked.clear();
        images = true;
        return relative(findImage(assets, name, japanese, folder));
    }
    std::string audio(const std::string& folders, const std::string& name) {
        asked.clear();
        images = false;
        return relative(assets.findAudio(folders, name));
    }
    // What was asked for since the last lookup, lower-case with '/'.
    std::vector<std::string> probes() const {
        std::vector<std::string> out;
        for (auto& p : asked) out.push_back(canonical(p));
        return out;
    }
    bool missing(const std::string& name) const { return assets.missing.count("image:" + name) != 0; }
    std::string relative(const std::string& path) const {
        return path.compare(0, root.size(), root) == 0 && path.size() > root.size() ? path.substr(root.size() + 1) : path;
    }
};

// What the caller does with `folder` when GHideCG is on (07th-Mod SceneController.MODSkipImage):
// only Console CGs are hidden, that is "scene/" images found in the CG folder.
static bool hiddenByHideCg(const Fixture& fx, const std::string& name) {
    return name.rfind("scene/", 0) == 0 && mg::lower(fx.folder) == "cg";
}

// What init.txt registers: 0 = Console, 1 = Remake, 2 = Original.
const std::vector<std::string> kModArtsets = {"CG", "CGAlt:CG", "OGBackgrounds:OGSprites:CG"};

// 03-01: a mouth frame Remake lacks is replaced by another frame of the same folder before the
// next folder is tried: CGAlt's frame 0 wins over CG's frame 1.
static void test0301(const std::string& base) {
    Fixture fx(base, {"CG/sprite/re1a_def_a1_0.png"});
    fx.useArtsets(kModArtsets);
    fx.assets.artset = 1;
    CHECK_EQ(fx.image("sprite/re1a_def_a1_1"), "CG/sprite/re1a_def_a1_0.png");
    CHECK_EQ(fx.folder, "CG");
    CHECK_EQ(fx.probes(), paths({"CGAlt/sprite/re1a_def_a1_1.png", "CGAlt/sprite/re1a_def_a1_0.png",
                                 "CGAlt/sprite/re1a_def_a1_2.png", "CG/sprite/re1a_def_a1_1.png",
                                 "CG/sprite/re1a_def_a1_0.png"}));
    CHECK(!fx.missing("sprite/re1a_def_a1_1"));
}

// 03-02: with console backgrounds the OGBackgrounds folder is not looked at at all.
static void test0302(const std::string& base) {
    Fixture fx(base, {"OGBackgrounds/bg/mori_01.png", "OGSprites/bg/mori_01.png", "CG/bg/mori_01.png"});
    fx.useArtsets(kModArtsets);
    fx.assets.artset = 2;
    CHECK(backgroundSetOf(fx.assets) == 0); // the default
    CHECK_EQ(fx.image("bg/mori_01"), "OGSprites/bg/mori_01.png");
    CHECK_EQ(fx.folder, "OGSprites");
    CHECK_EQ(fx.probes(), paths({"OGSprites/bg/mori_01.png"}));
}

// 03-03: in Japanese the whole cascade is searched for "<name>_j.png" before any "<name>.png",
// so the Japanese title image in CG beats the plain one in CGAlt.
static void test0303(const std::string& base) {
    Fixture fx(base, {"CGAlt/bg/title.png", "CGAlt/bg/title_en.png", "CG/bg/title_j.png"});
    fx.useArtsets(kModArtsets);
    fx.assets.artset = 1;
    CHECK_EQ(fx.image("bg/title", true), "CG/bg/title_j.png");
    CHECK_EQ(fx.folder, "CG");
    CHECK_EQ(fx.probes(), paths({"CGAlt/bg/title_j.png", "CG/bg/title_j.png"}));
    // The plain image only gets a turn once no folder has the Japanese one.
    CHECK_EQ(fx.image("bg/title_en", true), "CGAlt/bg/title_en.png");
    CHECK_EQ(fx.probes(), paths({"CGAlt/bg/title_en_j.png", "CG/bg/title_en_j.png", "CGAlt/bg/title_en.png"}));
    // English never asks for "_j".
    CHECK_EQ(fx.image("bg/title"), "CGAlt/bg/title.png");
    CHECK_EQ(fx.probes(), paths({"CGAlt/bg/title.png"}));
}

// 03-04: original backgrounds on: OGBackgrounds is looked in first, for every kind of image.
static void test0304(const std::string& base) {
    Fixture fx(base, {"OGBackgrounds/bg/hinamizawa_01.png", "CG/bg/hinamizawa_01.png",
                      "CG/sprite/re1a_def_a1_0.png", "CG/scene/303c.png"});
    fx.useArtsets(kModArtsets);
    fx.assets.artset = 0;
    setBackground(fx.assets, 1);
    auto draw = [&](const std::string& name) { fx.image(name); return hiddenByHideCg(fx, name); };
    CHECK_EQ(fx.image("bg/hinamizawa_01"), "OGBackgrounds/bg/hinamizawa_01.png");
    CHECK_EQ(fx.folder, "OGBackgrounds");
    CHECK_EQ(fx.probes(), paths({"OGBackgrounds/bg/hinamizawa_01.png"}));
    // Console artsets don't substitute mouth frames: only the exact name is looked for.
    CHECK_EQ(fx.image("sprite/re1a_def_a1_0"), "CG/sprite/re1a_def_a1_0.png");
    CHECK_EQ(fx.probes(), paths({"OGBackgrounds/sprite/re1a_def_a1_0.png", "CG/sprite/re1a_def_a1_0.png"}));
    CHECK_EQ(fx.image("scene/303c"), "CG/scene/303c.png");
    CHECK_EQ(fx.probes(), paths({"OGBackgrounds/scene/303c.png", "CG/scene/303c.png"}));
    CHECK(!draw("bg/hinamizawa_01"));
    CHECK(!draw("sprite/re1a_def_a1_0"));
    CHECK(draw("scene/303c")); // found in CG: with GHideCG on the caller keeps the current picture
}

// 03-05: names are matched without regard to case, and '\' is a folder separator.
static void test0305(const std::string& base) {
    Fixture fx(base, {"CG/Sprite/Re1A_Def_A1_0.PNG"});
    fx.useArtsets({"CG", "CGAlt:CG"});
    fx.assets.artset = 1;
    CHECK_EQ(fx.image("Sprite\\RE1A_DEF_A1_0"), "CG/Sprite/Re1A_Def_A1_0.PNG"); // the real name, as on disk
    CHECK_EQ(fx.folder, "CG");
    CHECK_EQ(fx.probes(), paths({"CGAlt/sprite/re1a_def_a1_0.png", "CGAlt/sprite/re1a_def_a1_1.png",
                                 "CGAlt/sprite/re1a_def_a1_2.png", "CG/sprite/re1a_def_a1_0.png"}));
    // The same for the folders of an artset written in another case.
    fx.useArtsets({"cg", "cgalt:cg"});
    CHECK_EQ(fx.image("sprite/re1a_def_A1_0"), "CG/Sprite/Re1A_Def_A1_0.PNG");
    CHECK_EQ(fx.folder, "cg"); // as registered
    CHECK_EQ(fx.probes(), paths({"cgalt/sprite/re1a_def_a1_0.png", "cgalt/sprite/re1a_def_a1_1.png",
                                 "cgalt/sprite/re1a_def_a1_2.png", "cg/sprite/re1a_def_a1_0.png"}));
}

// 03-06: nothing found: an empty path (the caller draws a placeholder, never the previous
// image), the name is recorded, and the call simply returns.
static void test0306(const std::string& base) {
    Fixture fx(base, {"CG/bg/existing.png"});
    fx.useArtsets({"CG"});
    fx.assets.artset = 0;
    CHECK_EQ(fx.image("bg/existing", true), "CG/bg/existing.png");
    CHECK_EQ(fx.image("bg/missing_cg", true), "");
    CHECK_EQ(fx.folder, "");
    CHECK_EQ(fx.probes(), paths({"CG/bg/missing_cg_j.png", "CG/bg/missing_cg.png"}));
    CHECK(fx.missing("bg/missing_cg"));
    CHECK(!fx.missing("bg/existing"));
    // A name asked for in another case is recorded in lower-case with '/'.
    CHECK_EQ(fx.image("BG\\Nothing_Here"), "");
    CHECK(fx.missing("bg/nothing_here"));
}

// 03-07: a layer that is on screen when the artset changes resolves to the new artset.
static void test0307(const std::string& base) {
    Fixture fx(base, {"CG/sprite/re1a_def_a1_0.png", "CGAlt/sprite/re1a_def_a1_0.png"});
    fx.useArtsets({"CG", "CGAlt:CG"});
    fx.assets.artset = 0;
    CHECK_EQ(fx.image("sprite/re1a_def_a1_0"), "CG/sprite/re1a_def_a1_0.png");
    fx.assets.artset = 1;
    CHECK_EQ(fx.image("sprite/re1a_def_a1_0"), "CGAlt/sprite/re1a_def_a1_0.png");
    CHECK_EQ(fx.probes(), paths({"CGAlt/sprite/re1a_def_a1_0.png"}));
}

// 03-07 with several sprites: three characters, a portrait and a CG stay on screen over a
// background while the artset and the background set change. Every layer follows at once.
static void test0307Sprites(const std::string& base) {
    Fixture fx(base, {
        "CG/bg/mori_01.png", "CG/scene/101a.png",
        "CG/sprite/re1a_def_a1_0.png", "CG/sprite/re1a_def_a1_1.png", "CG/sprite/re1a_def_a1_2.png",
        "CG/sprite/kei2_def_a1_0.png", "CG/sprite/kei2_def_a1_1.png", "CG/sprite/mion_1_def_a1_0.png",
        "CG/portrait/si_n4_00.png", "CG/portrait/si_n4_01.png",
        "CGAlt/sprite/re1a_def_a1_0.png", "CGAlt/sprite/re1a_def_a1_1.png", "CGAlt/sprite/kei2_def_a1_1.png",
        "CGAlt/portrait/si_n4_00.png",
        "OGBackgrounds/bg/mori_01.png", "OGSprites/bg/mori_01.png", "OGSprites/sprite/mion_1_def_a1_0.png",
    });
    fx.useArtsets(kModArtsets);
    const std::vector<std::pair<const char*, const char*>> console = {
        {"sprite/re1a_def_a1_0", "CG/sprite/re1a_def_a1_0.png"},
        {"sprite/re1a_def_a1_1", "CG/sprite/re1a_def_a1_1.png"},
        {"sprite/re1a_def_a1_2", "CG/sprite/re1a_def_a1_2.png"},
        {"sprite/kei2_def_a1_0", "CG/sprite/kei2_def_a1_0.png"},
        {"sprite/mion_1_def_a1_0", "CG/sprite/mion_1_def_a1_0.png"},
        {"portrait/si_n4_01", "CG/portrait/si_n4_01.png"},
        {"scene/101a", "CG/scene/101a.png"},
    };
    // Remake lacks Rena's frame 2 (its frame 0 stands in, not CG's frame 2), has Keiichi only
    // with the open mouth (that frame stands in for the closed one) and has no Mion at all.
    const std::vector<std::pair<const char*, const char*>> remake = {
        {"sprite/re1a_def_a1_0", "CGAlt/sprite/re1a_def_a1_0.png"},
        {"sprite/re1a_def_a1_1", "CGAlt/sprite/re1a_def_a1_1.png"},
        {"sprite/re1a_def_a1_2", "CGAlt/sprite/re1a_def_a1_0.png"},
        {"sprite/kei2_def_a1_0", "CGAlt/sprite/kei2_def_a1_1.png"},
        {"sprite/mion_1_def_a1_0", "CG/sprite/mion_1_def_a1_0.png"},
        {"portrait/si_n4_01", "CGAlt/portrait/si_n4_00.png"},
        {"scene/101a", "CG/scene/101a.png"},
    };
    // Original only has Mion's sprite and its own backgrounds.
    const std::vector<std::pair<const char*, const char*>> original = {
        {"sprite/re1a_def_a1_0", "CG/sprite/re1a_def_a1_0.png"},
        {"sprite/re1a_def_a1_1", "CG/sprite/re1a_def_a1_1.png"},
        {"sprite/re1a_def_a1_2", "CG/sprite/re1a_def_a1_2.png"},
        {"sprite/kei2_def_a1_0", "CG/sprite/kei2_def_a1_0.png"},
        {"sprite/mion_1_def_a1_0", "OGSprites/sprite/mion_1_def_a1_0.png"},
        {"portrait/si_n4_01", "CG/portrait/si_n4_01.png"},
        {"scene/101a", "CG/scene/101a.png"},
    };
    // Checks every layer as it is on screen for this artset and background set.
    auto screen = [&](int artset, int backgroundSet, const std::vector<std::pair<const char*, const char*>>& layers,
                      const char* background) {
        fx.assets.artset = artset;
        setBackground(fx.assets, backgroundSet);
        std::vector<std::pair<const char*, const char*>> all = layers;
        all.emplace_back("bg/mori_01", background);
        for (auto& [name, path] : all) {
            std::string got = fx.image(name), want = path;
            std::string wantFolder = want.substr(0, want.find('/'));
            checks++;
            if (got != want || fx.folder != wantFolder) {
                failures++;
                std::printf("    FAIL artset %d, background set %d, %s\n      got:      %s in \"%s\"\n"
                            "      expected: %s in \"%s\"\n", artset, backgroundSet, name, got.c_str(),
                            fx.folder.c_str(), want.c_str(), wantFolder.c_str());
            }
        }
    };
    screen(0, 0, console, "CG/bg/mori_01.png");
    screen(1, 0, remake, "CG/bg/mori_01.png");
    screen(2, 0, original, "OGSprites/bg/mori_01.png");
    screen(2, 1, original, "OGBackgrounds/bg/mori_01.png");
    screen(1, 1, remake, "OGBackgrounds/bg/mori_01.png");
    screen(0, 1, console, "OGBackgrounds/bg/mori_01.png");
    screen(0, 0, console, "CG/bg/mori_01.png"); // back where it began: nothing was remembered

    // The searches behind that, in Remake: the other mouth frames are tried in the folder
    // before the next one, and only for sprites and portraits.
    fx.assets.artset = 1;
    setBackground(fx.assets, 0);
    fx.image("sprite/re1a_def_a1_2");
    CHECK_EQ(fx.probes(), paths({"CGAlt/sprite/re1a_def_a1_2.png", "CGAlt/sprite/re1a_def_a1_0.png"}));
    fx.image("sprite/kei2_def_a1_0");
    CHECK_EQ(fx.probes(), paths({"CGAlt/sprite/kei2_def_a1_0.png", "CGAlt/sprite/kei2_def_a1_1.png"}));
    fx.image("sprite/mion_1_def_a1_0");
    CHECK_EQ(fx.probes(), paths({"CGAlt/sprite/mion_1_def_a1_0.png", "CGAlt/sprite/mion_1_def_a1_1.png",
                                 "CGAlt/sprite/mion_1_def_a1_2.png", "CG/sprite/mion_1_def_a1_0.png"}));
    fx.image("portrait/si_n4_01");
    CHECK_EQ(fx.probes(), paths({"CGAlt/portrait/si_n4_01.png", "CGAlt/portrait/si_n4_00.png"}));
    fx.image("scene/101a");
    CHECK_EQ(fx.probes(), paths({"CGAlt/scene/101a.png", "CG/scene/101a.png"}));
    fx.image("bg/mori_01");
    CHECK_EQ(fx.probes(), paths({"CGAlt/bg/mori_01.png", "CG/bg/mori_01.png"}));
    // ... and in Original with original backgrounds on.
    fx.assets.artset = 2;
    setBackground(fx.assets, 1);
    fx.image("bg/mori_01");
    CHECK_EQ(fx.probes(), paths({"OGBackgrounds/bg/mori_01.png"}));
    fx.image("sprite/mion_1_def_a1_0");
    CHECK_EQ(fx.probes(), paths({"OGBackgrounds/sprite/mion_1_def_a1_0.png", "OGBackgrounds/sprite/mion_1_def_a1_1.png",
                                 "OGBackgrounds/sprite/mion_1_def_a1_2.png", "OGSprites/sprite/mion_1_def_a1_0.png"}));
    fx.image("sprite/re1a_def_a1_0");
    CHECK_EQ(fx.probes(), paths({"OGBackgrounds/sprite/re1a_def_a1_0.png", "OGBackgrounds/sprite/re1a_def_a1_1.png",
                                 "OGBackgrounds/sprite/re1a_def_a1_2.png", "OGSprites/sprite/re1a_def_a1_0.png",
                                 "OGSprites/sprite/re1a_def_a1_1.png", "OGSprites/sprite/re1a_def_a1_2.png",
                                 "CG/sprite/re1a_def_a1_0.png"}));
}

// The two rounds of a Japanese lookup: "_j" over every folder, then ".png" over every folder.
// The mouth frames are tried inside each folder of both rounds.
static void testJapanese(const std::string& base) {
    Fixture fx(base, {"CGAlt/sprite/re1a_def_a1_0.png", "CGAlt/sprite/kei2_def_a1_0.png",
                      "CG/sprite/re1a_def_a1_1_j.png"});
    fx.useArtsets({"CG", "CGAlt:CG"});
    fx.assets.artset = 1;
    // A Japanese mouth variant in CG beats Remake's plain image.
    CHECK_EQ(fx.image("sprite/re1a_def_a1_0", true), "CG/sprite/re1a_def_a1_1_j.png");
    CHECK_EQ(fx.folder, "CG");
    CHECK_EQ(fx.probes(), paths({"CGAlt/sprite/re1a_def_a1_0_j.png", "CGAlt/sprite/re1a_def_a1_1_j.png",
                                 "CGAlt/sprite/re1a_def_a1_2_j.png", "CG/sprite/re1a_def_a1_0_j.png",
                                 "CG/sprite/re1a_def_a1_1_j.png"}));
    // No Japanese image anywhere: the plain round, again with the mouth frames per folder.
    CHECK_EQ(fx.image("sprite/kei2_def_a1_2", true), "CGAlt/sprite/kei2_def_a1_0.png");
    CHECK_EQ(fx.probes(), paths({"CGAlt/sprite/kei2_def_a1_2_j.png", "CGAlt/sprite/kei2_def_a1_0_j.png",
                                 "CGAlt/sprite/kei2_def_a1_1_j.png", "CG/sprite/kei2_def_a1_2_j.png",
                                 "CG/sprite/kei2_def_a1_0_j.png", "CG/sprite/kei2_def_a1_1_j.png",
                                 "CGAlt/sprite/kei2_def_a1_2.png", "CGAlt/sprite/kei2_def_a1_0.png"}));
}

// GHideCG only hides Console CGs: the folder tells the caller which artset the image is from.
static void testHideCg(const std::string& base) {
    Fixture fx(base, {"CG/scene/303c.png", "CGAlt/scene/303c.png", "OGBackgrounds/scene/303c.png", "CG/bg/eki.png"});
    fx.useArtsets(kModArtsets);
    auto hidden = [&](const std::string& name) { fx.image(name); return hiddenByHideCg(fx, name); };
    fx.assets.artset = 1;
    CHECK(!hidden("scene/303c")); // Remake has its own version: shown
    CHECK_EQ(fx.folder, "CGAlt");
    fx.assets.artset = 0;
    CHECK(hidden("scene/303c"));
    CHECK_EQ(fx.folder, "CG");
    setBackground(fx.assets, 1);
    CHECK(!hidden("scene/303c")); // the original background set replaces it: shown
    CHECK_EQ(fx.folder, "OGBackgrounds");
    fx.assets.artset = 1;
    CHECK(!hidden("scene/404a")); // nothing found: the placeholder is drawn
    CHECK_EQ(fx.folder, "");
    fx.assets.artset = 0;
    setBackground(fx.assets, 0);
    CHECK(!hidden("bg/eki")); // not a CG
    CHECK_EQ(fx.folder, "CG");
}

// No artsets registered, an index outside the table, and what GBackgroundSet does with the
// OGBackgrounds folder of the current artset.
static void testArtsets(const std::string& base) {
    Fixture fx(base, {"CG/sprite/re1a_def_a1_0.png", "CG/sprite/re1a_def_a1_1.png", "CGAlt/sprite/re1a_def_a1_0.png",
                      "CG/bg/cg_only.png", "CG/bg/dup.png", "CGAlt/bg/dup.png", "OGBackgrounds/bg/dup.png",
                      "OGBackgrounds/bg/mori_01.png", "OGSprites/bg/mori_01.png", "Other/bg/other.png"});
    // Nothing registered: the game's own two artsets.
    fx.assets.artset = 0;
    CHECK_EQ(fx.image("sprite/re1a_def_a1_0"), "CG/sprite/re1a_def_a1_0.png");
    CHECK_EQ(fx.probes(), paths({"CG/sprite/re1a_def_a1_0.png"}));
    fx.assets.artset = 1;
    CHECK_EQ(fx.image("sprite/re1a_def_a1_0"), "CGAlt/sprite/re1a_def_a1_0.png");
    CHECK_EQ(fx.probes(), paths({"CGAlt/sprite/re1a_def_a1_0.png"}));
    CHECK_EQ(fx.image("sprite/re1a_def_a1_2"), "CGAlt/sprite/re1a_def_a1_0.png"); // Remake: mouth frames stand in
    fx.assets.artset = 2;
    CHECK_EQ(fx.image("sprite/re1a_def_a1_2"), "CG/sprite/re1a_def_a1_0.png");
    CHECK_EQ(fx.probes(), paths({"CG/sprite/re1a_def_a1_2.png", "CG/sprite/re1a_def_a1_0.png"}));
    fx.assets.artset = -1;
    CHECK_EQ(fx.image("sprite/re1a_def_a1_0"), "CG/sprite/re1a_def_a1_0.png");
    // An index outside the table is the Console artset, not the nearest registered one.
    fx.useArtsets({"CG", "CGAlt:CG"});
    fx.assets.artset = 5;
    CHECK_EQ(fx.image("sprite/re1a_def_a1_0"), "CG/sprite/re1a_def_a1_0.png");
    CHECK_EQ(fx.probes(), paths({"CG/sprite/re1a_def_a1_0.png"}));
    fx.assets.artset = -3;
    CHECK_EQ(fx.image("sprite/re1a_def_a1_0"), "CG/sprite/re1a_def_a1_0.png");
    fx.assets.artset = 1;
    CHECK_EQ(fx.image("sprite/re1a_def_a1_0"), "CGAlt/sprite/re1a_def_a1_0.png");
    // A registered artset is searched as registered: CG is not added to it.
    fx.useArtsets({"CG", "Other"});
    fx.assets.artset = 1;
    CHECK_EQ(fx.image("bg/cg_only"), "");
    CHECK_EQ(fx.folder, "");
    CHECK_EQ(fx.probes(), paths({"Other/bg/cg_only.png"}));
    CHECK(fx.missing("bg/cg_only"));
    CHECK_EQ(fx.image("bg/other"), "Other/bg/other.png");
    CHECK_EQ(fx.folder, "Other");
    // An artset without any folder still has the Console one.
    fx.useArtsets({""});
    fx.assets.artset = 0;
    CHECK_EQ(fx.image("bg/cg_only"), "CG/bg/cg_only.png");
    CHECK_EQ(fx.probes(), paths({"CG/bg/cg_only.png"}));

    // A folder listed twice is searched once. OGBackgrounds is skipped while GBackgroundSet is 0,
    // searched first when it is 1, and left in place for other values.
    fx.useArtsets({"OGBackgrounds:OGSprites:CGAlt:CGAlt:CG"});
    fx.assets.artset = 0;
    setBackground(fx.assets, 0);
    CHECK_EQ(fx.image("bg/cg_only"), "CG/bg/cg_only.png");
    CHECK_EQ(fx.probes(), paths({"OGSprites/bg/cg_only.png", "CGAlt/bg/cg_only.png", "CG/bg/cg_only.png"}));
    CHECK_EQ(fx.image("bg/dup"), "CGAlt/bg/dup.png");
    CHECK_EQ(fx.probes(), paths({"OGSprites/bg/dup.png", "CGAlt/bg/dup.png"}));
    setBackground(fx.assets, 1);
    CHECK_EQ(fx.image("bg/cg_only"), "CG/bg/cg_only.png");
    CHECK_EQ(fx.probes(), paths({"OGBackgrounds/bg/cg_only.png", "OGSprites/bg/cg_only.png",
                                 "CGAlt/bg/cg_only.png", "CG/bg/cg_only.png"}));
    CHECK_EQ(fx.image("bg/dup"), "OGBackgrounds/bg/dup.png");
    CHECK_EQ(fx.probes(), paths({"OGBackgrounds/bg/dup.png"}));
    setBackground(fx.assets, 2);
    CHECK_EQ(fx.image("bg/dup"), "OGBackgrounds/bg/dup.png");
    CHECK_EQ(fx.probes(), paths({"OGBackgrounds/bg/dup.png"}));
    // Original backgrounds on with an index outside the table: OGBackgrounds, then CG.
    fx.assets.artset = 9;
    setBackground(fx.assets, 1);
    CHECK_EQ(fx.image("bg/cg_only"), "CG/bg/cg_only.png");
    CHECK_EQ(fx.probes(), paths({"OGBackgrounds/bg/cg_only.png", "CG/bg/cg_only.png"}));
    // Also when no artset lists the folder: it still comes first.
    fx.useArtsets({"CG", "CGAlt:CG"});
    fx.assets.artset = 1;
    CHECK_EQ(fx.image("bg/dup"), "OGBackgrounds/bg/dup.png");
    CHECK_EQ(fx.folder, "OGBackgrounds");
    CHECK_EQ(fx.probes(), paths({"OGBackgrounds/bg/dup.png"}));
    // An artset that lists OGBackgrounds only has no folder left with console backgrounds on:
    // the Console artset stands in.
    fx.useArtsets({"CG", "OGBackgrounds"});
    fx.assets.artset = 1;
    setBackground(fx.assets, 0);
    CHECK_EQ(fx.image("bg/cg_only"), "CG/bg/cg_only.png");
    CHECK_EQ(fx.folder, "CG");
    CHECK_EQ(fx.probes(), paths({"CG/bg/cg_only.png"}));
    setBackground(fx.assets, 1);
    CHECK_EQ(fx.image("bg/dup"), "OGBackgrounds/bg/dup.png");
    CHECK_EQ(fx.probes(), paths({"OGBackgrounds/bg/dup.png"}));
    // Where OGBackgrounds is not the first folder of the artset, only GBackgroundSet 1 moves it
    // to the front.
    fx.useArtsets({"OGSprites:OGBackgrounds:CG"});
    fx.assets.artset = 0;
    setBackground(fx.assets, 0);
    CHECK_EQ(fx.image("bg/mori_01"), "OGSprites/bg/mori_01.png");
    CHECK_EQ(fx.probes(), paths({"OGSprites/bg/mori_01.png"}));
    setBackground(fx.assets, 2);
    CHECK_EQ(fx.image("bg/cg_only"), "CG/bg/cg_only.png");
    CHECK_EQ(fx.probes(), paths({"OGSprites/bg/cg_only.png", "OGBackgrounds/bg/cg_only.png", "CG/bg/cg_only.png"}));
    CHECK_EQ(fx.image("bg/mori_01"), "OGSprites/bg/mori_01.png");
    setBackground(fx.assets, 1);
    CHECK_EQ(fx.image("bg/mori_01"), "OGBackgrounds/bg/mori_01.png");
    CHECK_EQ(fx.probes(), paths({"OGBackgrounds/bg/mori_01.png"}));
}

// While the host seeks (fast-forwards the script) it resolves no media. Such a lookup finds
// nothing and must leave no trace: afterwards the same image resolves again.
static void testSeeking(const std::string& base) {
    Fixture fx(base, {"CG/sprite/re1a_def_a1_0.png", "BGM/rain.ogg"});
    bool seeking = false;
    setSeeking(fx.assets, [&] { return seeking; });
    CHECK_EQ(fx.image("sprite/re1a_def_a1_0"), "CG/sprite/re1a_def_a1_0.png");
    CHECK_EQ(fx.audio("BGM", "rain"), "BGM/rain.ogg");
    seeking = true;
    CHECK_EQ(fx.image("sprite/re1a_def_a1_0"), "");
    CHECK_EQ(fx.folder, "");
    CHECK(fx.asked.empty()); // nothing is asked of the provider
    CHECK(!fx.missing("sprite/re1a_def_a1_0"));
    CHECK_EQ(fx.audio("BGM", "rain"), "");
    CHECK(fx.asked.empty());
    CHECK(fx.assets.missing.empty());
    seeking = false;
    CHECK_EQ(fx.image("sprite/re1a_def_a1_0"), "CG/sprite/re1a_def_a1_0.png");
    CHECK_EQ(fx.audio("BGM", "rain"), "BGM/rain.ogg");
    CHECK(fx.assets.missing.empty());
    // Without the hook a provider that resolves nothing looks exactly like absent files. That
    // is why the host sets it: only then stays `missing` (the error log) free of seek lookups.
    Fixture plain(base, {"CG/sprite/re1a_def_a1_0.png"});
    plain.assets.media = [](const std::string&) { return std::string(); };
    CHECK_EQ(plain.image("sprite/re1a_def_a1_0"), "");
    CHECK(plain.missing("sprite/re1a_def_a1_0"));
}

// findImage(name, japanese) still is a call of its own: Renderer::image, Game::touchImage and
// the JNI frame use it without a folder, and get the same image.
static void testApi(const std::string& base) {
    Fixture fx(base, {"CG/sprite/re1a_def_a1_0.png", "CGAlt/sprite/re1a_def_a1_0.png"});
    fx.useArtsets({"CG", "CGAlt:CG"});
    CHECK(backgroundSetOf(fx.assets) == 0); // GBackgroundSet defaults to 0
    fx.assets.artset = 1;
    CHECK_EQ(fx.relative(fx.assets.findImage("sprite/re1a_def_a1_0", false)), "CGAlt/sprite/re1a_def_a1_0.png");
    fx.assets.artset = 0;
    CHECK_EQ(fx.relative(fx.assets.findImage("sprite/re1a_def_a1_0", true)), "CG/sprite/re1a_def_a1_0.png");
}

// A caller that reuses one `folder` for lookup after lookup (the JNI frame does): a miss never
// leaves the folder of an earlier hit in it, or a missing CG would pass for one to hide.
static void testFolderResets(const std::string& base) {
    Fixture fx(base, {"CG/scene/303c.png"});
    fx.assets.artset = 0;
    std::string folder = "left over";
    CHECK_EQ(fx.relative(findImageInto(fx.assets, "scene/303c", false, folder)), "CG/scene/303c.png");
    CHECK_EQ(folder, "CG");
    CHECK_EQ(fx.relative(findImageInto(fx.assets, "scene/404a", false, folder)), "");
    CHECK_EQ(folder, "");
    CHECK_EQ(fx.relative(findImageInto(fx.assets, "scene/303c", true, folder)), "CG/scene/303c.png");
    CHECK_EQ(folder, "CG");
    bool seeking = true;
    setSeeking(fx.assets, [&] { return seeking; });
    CHECK_EQ(fx.relative(findImageInto(fx.assets, "scene/303c", false, folder)), "");
    CHECK_EQ(folder, "");
    seeking = false;
    CHECK_EQ(fx.relative(findImageInto(fx.assets, "scene/404a", false, folder)), "");
    CHECK_EQ(folder, "");
}

// Whatever case and separators the script used, the provider is asked in lower-case with '/'.
static void testProviderPaths(const std::string&) {
    CHECK_EQ(g_nonCanonical, "");
}

#ifdef _WIN32
int wmain(int argc, wchar_t** wide) {
    std::vector<std::string> args;
    for (int i = 0; i < argc; ++i) args.push_back(fs::path(wide[i]).u8string());
    std::vector<char*> argv;
    for (auto& s : args) argv.push_back(s.data());
#else
int main(int argc, char** argv) {
#endif
    std::string base = argc > 1 ? argv[1] : ".";
    std::error_code ec;
    fs::create_directories(fs::u8path(base), ec);
    struct Case { const char* name; void (*run)(const std::string&); };
    const Case cases[] = {
        {"03-01", test0301}, {"03-02", test0302}, {"03-03", test0303}, {"03-04", test0304},
        {"03-05", test0305}, {"03-06", test0306}, {"03-07", test0307}, {"03-07 sprites", test0307Sprites},
        {"Japanese rounds", testJapanese}, {"GHideCG folder", testHideCg}, {"artsets", testArtsets},
        {"seeking", testSeeking}, {"folder resets", testFolderResets}, {"api", testApi},
        {"provider paths", testProviderPaths},
    };
    for (auto& c : cases) {
        int before = failures;
        try {
            c.run(base);
        } catch (const std::exception& e) {
            failures++;
            std::printf("    FAIL %s threw: %s\n", c.name, e.what());
        }
        std::printf("%s %s\n", failures == before ? "PASS" : "FAIL", c.name);
    }
    std::printf("%d checks, %d failures\n", checks, failures);
    return failures ? 1 : 0;
}
