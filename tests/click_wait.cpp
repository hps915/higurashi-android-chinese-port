// Synthetic regression for Game::click(): a click turns the page and ends only what the script
// is waiting for. Animations the script did not wait for keep moving, as in the original game,
// where a click runs the callback of the wait it clears and only blocking scene commands finish
// animations. The scripts are written to a new folder per fixture; no game data is read.
// Usage: click_wait [folder for the fixtures]      (link with -municode under MinGW)
#include <cmath>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <functional>
#include <initializer_list>
#include <memory>
#include <random>
#include <stdexcept>
#include <string>
#include <vector>

#include "game.h"

namespace fs = std::filesystem;

static int checks = 0, failures = 0;
#define CHECK(cond) do { checks++; if (!(cond)) { failures++; std::printf("    FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); } } while (0)
#define CHECK_NEAR(a, b) do { checks++; double _a = (a), _b = (b); if (!(std::abs(_a - _b) < 0.01)) { failures++; \
    std::printf("    FAIL %s:%d: %s == %s\n      got:      %g\n      expected: %g\n", __FILE__, __LINE__, #a, #b, _a, _b); } } while (0)

static std::string scratch(const std::string& base) {
    std::random_device rng;
    for (int i = 0; i < 10; ++i) {
        std::string dir = base + "/click 夹具 " + std::to_string(rng());
        if (fs::create_directory(fs::u8path(dir))) return fs::absolute(fs::u8path(dir)).generic_u8string();
    }
    throw std::runtime_error("cannot create a fixture folder in " + base);
}

// An init script that runs the given statements.
static std::string script(std::initializer_list<std::string> statements) {
    std::string out = "void main() {\n";
    for (auto& s : statements) out += "  " + s + "\n";
    return out + "}\n";
}

// A bustshot on layer 1 slides in from x = -200 to x = 200 over 4000 ms; its fade-in takes as
// long. The last argument says whether the script waits for that.
const std::string kSlideWaited = "DrawBustshot(1, \"sprite/re1a_def_a1_0\", 200, 0, 0, TRUE, -200, 0, 0, 0, 0, 0, 0, 1, 4000, TRUE);";
const std::string kSlide = "DrawBustshot(1, \"sprite/re1a_def_a1_0\", 200, 0, 0, TRUE, -200, 0, 0, 0, 0, 0, 0, 1, 4000, FALSE);";
const std::string kLineOne = "OutputLine(NULL, \"one\", NULL, \"One.\", Line_WaitForInput);";
const std::string kLineTwo = "OutputLine(NULL, \"two\", NULL, \"Two.\", Line_WaitForInput);";

// The script in a new StreamingAssets folder, and a game started on it. The script begins with
// the first frame, so everything it starts is timed from g->now() == 16.
struct Fixture {
    std::string root;
    std::unique_ptr<mg::Game> g;
    std::vector<std::string> lines; // the text output so far, one entry per line

    Fixture(const std::string& base, const std::string& src) : root(scratch(base)) {
        fs::create_directories(fs::u8path(root) / "Update");
        std::ofstream(fs::u8path(root) / "Update" / "init.txt", std::ios::binary) << src;
        g = std::make_unique<mg::Game>(root, root + "/save", nullptr);
        g->onTextLine = [this](const std::string& line) { lines.push_back(line); };
        std::string error;
        if (!g->start(error)) throw std::runtime_error("the game did not start: " + error);
    }
    // Runs 16 ms frames until `until` holds; false if it still does not after `frames`.
    bool runUntil(const std::function<bool()>& until, int frames = 5000) {
        for (int i = 0; i < frames && !until(); i++) g->update(16);
        return until();
    }
    bool runUntil(double time) { return runUntil([&] { return g->now() >= time; }); }
    double now() const { return g->now(); }
    mg::Layer* bustshot() { return g->scene.layer(1); }
};

// The Android observation: the first line waits for a click while the bustshot is still sliding
// in. The click turns the page; the bustshot is not waited for and keeps sliding.
static void testClickKeepsMotion(const std::string& base) {
    Fixture fx(base, script({kSlide, kLineOne, kLineTwo}));
    fx.g->speedOverride = 100; // the text is there at once, so the click turns the page
    fx.runUntil(2016);         // half way through the slide
    mg::Layer* l = fx.bustshot();
    float before = l->x.at(fx.now());
    CHECK(fx.g->waitingForClick() && fx.lines.size() == 1);
    CHECK(before > -200 && before < 200);
    CHECK(l->alpha.at(fx.now()) < 1);
    fx.g->click();
    CHECK(fx.lines.size() == 2);         // the page was turned ...
    CHECK_NEAR(l->x.at(fx.now()), before); // ... and the bustshot is where it was
    CHECK(l->x.running(fx.now()));
    CHECK(l->alpha.running(fx.now()));
    fx.runUntil(3900);
    CHECK(l->x.at(fx.now()) < 200);      // nothing finished it early
    fx.runUntil(4100);
    CHECK_NEAR(l->x.at(fx.now()), 200);  // it arrives on its own, in its own time
    CHECK(!l->x.running(fx.now()));
}

// A click while the text is typing only completes the text: the page needs a second click, and
// neither click touches the bustshot.
static void testClickCompletesTextFirst(const std::string& base) {
    Fixture fx(base, script({kSlide, "OutputLine(NULL, \"one\", NULL, \"One two three four.\", Line_WaitForInput);", kLineTwo}));
    fx.g->update(16);
    mg::Layer* l = fx.bustshot();
    float before = l->x.at(fx.now());
    CHECK(fx.g->text.typing(fx.now())); // 19 characters, 20 ms each at the default speed
    fx.g->click();
    CHECK(!fx.g->text.typing(fx.now()));
    CHECK(fx.g->waitingForClick() && fx.lines.size() == 1);
    CHECK_NEAR(l->x.at(fx.now()), before);
    CHECK(l->x.running(fx.now()));
    fx.g->click(); // the next click turns the page
    CHECK(fx.lines.size() == 2);
    CHECK_NEAR(l->x.at(fx.now()), before);
    CHECK(l->x.running(fx.now()));
}

// The other way round: the script waits for the slide itself. A click ends that wait, which
// brings the slide to its end, and the script goes on.
static void testClickEndsWaitedMotion(const std::string& base) {
    Fixture fx(base, script({kSlideWaited, kLineOne}));
    fx.runUntil(2016);
    mg::Layer* l = fx.bustshot();
    CHECK(fx.g->waitState() == mg::Wait::Actions && fx.lines.empty());
    CHECK(l->x.at(fx.now()) > -200 && l->x.at(fx.now()) < 200);
    fx.g->click();
    CHECK(fx.lines.size() == 1);
    CHECK_NEAR(l->x.at(fx.now()), 200);
    CHECK_NEAR(l->alpha.at(fx.now()), 1);
    CHECK(!l->x.running(fx.now()));
}

// Wait() holds the script only. A click ends it and leaves the bustshot alone.
static void testClickDuringWait(const std::string& base) {
    Fixture fx(base, script({kSlide, "Wait(3000);", kLineOne}));
    fx.runUntil(2016);
    mg::Layer* l = fx.bustshot();
    float before = l->x.at(fx.now());
    CHECK(fx.g->waitState() == mg::Wait::Time && fx.lines.empty());
    fx.g->click();
    CHECK(fx.lines.size() == 1);
    CHECK_NEAR(l->x.at(fx.now()), before);
    CHECK(l->x.running(fx.now()));
}

// Auto mode turns its pages through Game::click() as well.
static void testAutoKeepsMotion(const std::string& base) {
    std::string longSlide = kSlide;
    longSlide.replace(longSlide.rfind("4000"), 4, "10000");
    Fixture fx(base, script({longSlide, kLineOne, kLineTwo}));
    fx.g->speedOverride = 100;
    fx.g->setAuto(true);
    CHECK(fx.runUntil([&] { return fx.lines.size() == 2; }));
    mg::Layer* l = fx.bustshot();
    CHECK(fx.now() < 10016); // long before the end of the 10 s slide
    CHECK(l->x.at(fx.now()) > -200 && l->x.at(fx.now()) < 200);
    CHECK(l->x.running(fx.now()));
}

// Skip mode is the one thing that does finish everything, every frame.
static void testSkipFinishesMotion(const std::string& base) {
    Fixture fx(base, script({kSlide, kLineOne, kSlideWaited, kLineTwo}));
    fx.g->setSkipping(true);
    fx.g->update(16);
    // One page per host frame leaves a boundary to consume a three-finger release.
    CHECK(fx.lines.size() == 1 && fx.g->waitingForClick());
    fx.g->update(16);
    mg::Layer* l = fx.bustshot();
    CHECK(fx.lines.size() == 2);
    CHECK_NEAR(l->x.at(fx.now()), 200);
    CHECK(!l->x.running(fx.now()));
}

// The JNI host fast-forwards to its checkpoint like this (Host::seekDay4): a click whenever a
// line is typed out, otherwise 50 ms frames. With the clicks no longer finishing animations,
// the waited ones still end by themselves, so the loop gets through.
static void testCheckpointLoopGetsThrough(const std::string& base) {
    Fixture fx(base, script({kSlide, kLineOne, kSlideWaited, kLineTwo}));
    for (int tick = 0; tick < 500000 && !fx.g->ended(); tick++) {
        if (fx.g->waitingForClick() && !fx.g->text.typing(fx.now())) fx.g->click();
        else fx.g->update(50);
    }
    CHECK(fx.g->ended());
    CHECK(fx.lines.size() == 2);
    CHECK(fx.g->errors.empty());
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
        {"click keeps unwaited motion", testClickKeepsMotion},
        {"click completes the text first", testClickCompletesTextFirst},
        {"click ends a waited scene command", testClickEndsWaitedMotion},
        {"click during Wait() keeps unwaited motion", testClickDuringWait},
        {"auto mode keeps unwaited motion", testAutoKeepsMotion},
        {"skipping still finishes everything", testSkipFinishesMotion},
        {"checkpoint loop gets through", testCheckpointLoopGetsThrough},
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
