// TextBox on synthetic script lines: the TV-nn vectors of 技术核查-02-07thMod文本显示与读档边界.md,
// reduced to what the message window does by itself (no Game, no scripts, no game data).
// Standalone, with its own main():
//   g++ -std=c++17 -Isrc src/text.cpp tests/text_flow.cpp -o text_flow && ./text_flow
#include <algorithm>
#include <cstdio>
#include <string>

#include "text.h"

static int failures = 0, checks = 0;
#define CHECK(cond) do { checks++; if (!(cond)) { failures++; std::printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); } } while (0)
#define CHECK_EQ(a, b) do { checks++; auto _a = (a); auto _b = (b); if (!(_a == _b)) { failures++; \
    std::printf("FAIL %s:%d: %s == %s   (got %s, expected %s)\n", __FILE__, __LINE__, #a, #b, \
                str(_a).c_str(), str(_b).c_str()); } } while (0)

// Failure output stays ASCII whatever the console code page is.
static std::string str(const std::string& s) {
    std::string out;
    for (unsigned char c : s) {
        if (c == '\n') out += "\\n";
        else if (c < 0x20 || c >= 0x7F) { char b[8]; std::snprintf(b, sizeof b, "\\x%02X", c); out += b; }
        else out += (char)c;
    }
    return out;
}
template <class T> static std::string str(const T& v) { return std::to_string(v); }

static const char* kAdvName = "<size=+4>{0}\\n</size>"; // 07th-Mod ADV default, with a literal backslash-n
static const int kInstant = 100;

// TV-01, Continue -> WaitForInput -> Normal: one page; the script supplies its own spaces.
static void testContinuePage() {
    mg::TextBox t;
    t.nameFormat = kAdvName;
    t.add("", "A", "", "Hello.", mg::LineContinue, true, kInstant, 0);
    t.add("", "B", "", " Wait", mg::LineWaitForInput, true, kInstant, 1);
    CHECK_EQ(t.en, std::string("Hello. Wait"));
    CHECK_EQ(t.jp, std::string("AB"));
    CHECK_EQ(t.history.size(), (size_t)0);
    t.add("", "C", "", " End", mg::LineNormal, true, kInstant, 2);
    CHECK_EQ(t.en, std::string("Hello. Wait End"));
    CHECK_EQ(t.jp, std::string("ABC"));
    CHECK_EQ(t.history.size(), (size_t)1);
    CHECK_EQ(mg::stripTags(t.history[0].en), std::string("Hello. Wait End"));
    CHECK_EQ(t.lastMode(), (int)mg::LineNormal);
}

// TV-02, a line with neither name nor body: nothing on the page, nothing in the history.
static void testEmptyLine() {
    mg::TextBox t;
    t.nameFormat = kAdvName;
    t.add("", "", "", "", mg::LineNormal, true, kInstant, 0);
    CHECK(t.jp.empty() && t.en.empty());
    CHECK_EQ(t.history.size(), (size_t)0);
    t.add("", "", "", "Body", mg::LineNormal, true, kInstant, 1);
    CHECK_EQ(t.en, std::string("Body"));
}

// TV-03, a line that is a line break only, written for real in one slot and as a literal
// backslash-n in the other: it closes the history entry and leaves no entry of its own.
static void testLineBreakLine() {
    mg::TextBox t; // NVL: NameFormat ""
    t.add("", "L1", "", "L1", mg::LineWaitForInput, true, kInstant, 0);
    t.add("", "\\n", "", "\n", mg::LineWaitForInput, true, kInstant, 1);
    CHECK_EQ(t.en, std::string("L1\n"));
    CHECK_EQ(t.jp, std::string("L1\n"));
    CHECK_EQ(t.history.size(), (size_t)1);
    CHECK_EQ(t.history[0].en, std::string("L1"));
    // A line that opens with a line break keeps its words in the history, without the break.
    t.add("", "L2", "", "\nL2", mg::LineWaitForInput, true, kInstant, 2);
    CHECK_EQ(t.en, std::string("L1\n\nL2"));
    t.clear();
    CHECK_EQ(t.history.size(), (size_t)2);
    CHECK_EQ(t.history[1].en, std::string("L2"));
}

// The name and the lines appended after it make one history entry, closed by the Normal line
// (where OutputLineAll lands too) or by ClearMessage.
static void testHistoryPage() {
    mg::TextBox t;
    t.nameFormat = kAdvName;
    t.add("Rena", "Part1", "Rena", "Part1", mg::LineWaitForInput, true, kInstant, 0);
    CHECK_EQ(t.history.size(), (size_t)0);
    t.add("", "Part2", "", "Part2", mg::LineNormal, true, kInstant, 1);
    CHECK_EQ(t.history.size(), (size_t)1);
    CHECK_EQ(mg::stripTags(t.history[0].en), std::string("Rena\nPart1Part2"));
    t.clear();
    t.add("", "", "", "", mg::LineNormal, true, kInstant, 2);
    CHECK_EQ(t.history.size(), (size_t)1); // an empty line leaves no entry
    t.add("Keiichi", "Part3", "Keiichi", "Part3", mg::LineWaitForInput, true, kInstant, 3);
    CHECK_EQ(t.history.size(), (size_t)1);
    t.clear();
    CHECK_EQ(t.history.size(), (size_t)2);
    CHECK_EQ(mg::stripTags(t.history[1].en), std::string("Keiichi\nPart3"));
}

// TV-05, the speaker on the first line of the page.
static void testNamedPage() {
    mg::TextBox t;
    t.nameFormat = kAdvName;
    t.add("Rena", "Part1", "Rena", "Part1", mg::LineContinue, true, kInstant, 0);
    t.add("", "Part2", "", "Part2", mg::LineNormal, true, kInstant, 1);
    CHECK_EQ(t.en, std::string("<size=+4>Rena\n</size>Part1Part2"));
    CHECK_EQ(t.jp, std::string("<size=+4>Rena\n</size>Part1Part2"));
    CHECK_EQ(mg::stripTags(t.history[0].en), std::string("Rena\nPart1Part2"));
}

// 技术核查-02 section 2.3: the name is written while the page is empty (appendNext == false);
// a line appended to a page that has begun brings no name of its own.
static void testNameOnContinuation() {
    mg::TextBox t;
    t.nameFormat = kAdvName;
    t.add("Rena", "\"Ahaha.", "Rena", "\"Ahaha.", mg::LineWaitForInput, true, kInstant, 0);
    t.add("Keiichi", " What's wrong?\"", "Keiichi", " What's wrong?\"", mg::LineNormal, true, kInstant, 1);
    CHECK_EQ(t.en, std::string("<size=+4>Rena\n</size>\"Ahaha. What's wrong?\""));
    CHECK_EQ(t.jp, std::string("<size=+4>Rena\n</size>\"Ahaha. What's wrong?\""));
    t.clear();
    t.add("Keiichi", "\"Fine.\"", "Keiichi", "\"Fine.\"", mg::LineWaitForInput, true, kInstant, 2);
    CHECK_EQ(t.en, std::string("<size=+4>Keiichi\n</size>\"Fine.\""));
    // SetDrawingPointOfMessage pads the window directly; that is not a page that has begun.
    t.clear();
    t.appendPadding("\n");
    t.add("Rena", "\"Hi.\"", "Rena", "\"Hi.\"", mg::LineWaitForInput, true, kInstant, 3);
    CHECK_EQ(t.en, std::string("\n<size=+4>Rena\n</size>\"Hi.\""));
    // A restored page has begun too.
    mg::TextBox r;
    r.nameFormat = kAdvName;
    r.restore("CD", "CD", mg::LineNormal);
    r.add("Rena", "E", "Rena", "E", mg::LineNormal, true, kInstant, 0);
    CHECK_EQ(r.en, std::string("CDE"));
}

// TV-10 and 技术核查-02 section 2.2: Chinese lines travel in the English slot. A space is only
// ever put between two Latin words.
static void testChineseInEnglishSlot() {
    mg::TextBox t;
    t.add("", "一。", "", "Hello.", mg::LineWaitForInput, false, kInstant, 0); // Japanese on screen
    t.add("", "二", "", "World", mg::LineNormal, false, kInstant, 1);
    CHECK_EQ(t.jp, std::string("一。二"));
    CHECK_EQ(t.en, std::string("Hello. World"));

    t.clear();
    t.add("", "", "", "你好。", mg::LineContinue, true, kInstant, 0);
    t.add("", "", "", "再见。", mg::LineWaitForInput, true, kInstant, 1);
    CHECK_EQ(t.en, std::string("你好。再见。"));
    // Half-width punctuation and quotes around Chinese do not make it Latin text.
    t.clear();
    t.add("", "", "", "好!", mg::LineContinue, true, kInstant, 0);
    t.add("", "", "", "再见?", mg::LineNormal, true, kInstant, 1);
    CHECK_EQ(t.en, std::string("好!再见?"));
    t.clear();
    t.add("", "", "", "\"你好.\"", mg::LineWaitForInput, true, kInstant, 0);
    t.add("", "", "", "\"再见.\"", mg::LineNormal, true, kInstant, 1);
    CHECK_EQ(t.en, std::string("\"你好.\"\"再见.\""));
    // Latin words keep their space, also after a Chinese sentence or inside quotes.
    t.clear();
    t.add("", "", "", "这是 file.", mg::LineWaitForInput, true, kInstant, 0);
    t.add("", "", "", "OK", mg::LineNormal, true, kInstant, 1);
    CHECK_EQ(t.en, std::string("这是 file. OK"));
    t.clear();
    t.add("", "", "", "\"Hello.\"", mg::LineWaitForInput, true, kInstant, 0);
    t.add("", "", "", "\"Bye.\"", mg::LineNormal, true, kInstant, 1);
    CHECK_EQ(t.en, std::string("\"Hello.\" \"Bye.\""));
}

// What the renderer draws for that slot: the first visibleChars() of the glyphs the font lays
// out, one a code point and none for tags or line breaks (nothing wraps here).
static int drawn(const mg::TextBox& t, bool english, double now) {
    std::string plain = mg::stripTags(english ? t.en : t.jp);
    int glyphs = 0;
    for (unsigned char c : plain)
        if ((c & 0xC0) != 0x80 && c != '\n' && c != '\r') glyphs++;
    return std::min(t.visibleChars(english, now), glyphs);
}

// While typing() holds a tap is taken to complete the text: glyphs must stay hidden until the
// very last moment, in every slot, or that tap is swallowed with nothing left to show.
static void checkTypingEndsWithText(const mg::TextBox& t, double from) {
    int all[2] = {drawn(t, false, 1e9), drawn(t, true, 1e9)};
    double lastHidden[2] = {-1, -1}, lastTyping = -1;
    for (double now = from; now < from + 5000; now += 1) {
        for (int k = 0; k < 2; k++)
            if (drawn(t, k == 1, now) < all[k]) lastHidden[k] = now;
        if (t.typing(now)) lastTyping = now;
    }
    CHECK(lastTyping >= from);
    for (int k = 0; k < 2; k++)
        if (lastHidden[k] >= 0) CHECK_EQ(lastHidden[k], lastTyping);
}

// TV-08, a tap while the text types completes it and nothing else. 50 is 25 ms a glyph here.
static void testFirstTapWhileTyping() {
    // CaseA, Normal: the first tap only completes the text, the page stays.
    mg::TextBox a;
    a.add("", "LongText", "", "LongText", mg::LineNormal, true, 50, 0);
    CHECK_EQ(a.visibleChars(true, 100), 4);
    CHECK(a.typing(100));
    a.finishTyping();
    CHECK(!a.typing(100));
    CHECK_EQ(a.visibleChars(true, 100), 8);
    CHECK_EQ(a.en, std::string("LongText"));
    CHECK_EQ(a.lastMode(), (int)mg::LineNormal);

    // CaseB, ContinueAfterTyping: after the tap the next line is appended and types on its own.
    mg::TextBox b;
    b.add("", "LongText", "", "LongText", mg::LineContinueAfterTyping, true, 50, 0);
    b.finishTyping();
    b.add("", "Next", "", "Next", mg::LineNormal, true, 50, 16);
    CHECK_EQ(b.en, std::string("LongTextNext"));
    CHECK_EQ(b.visibleChars(true, 16), 8); // nothing of "Next" before its time
    CHECK(b.typing(100));
    CHECK_EQ(b.visibleChars(true, 100), 11);
    CHECK(!b.typing(116));
    CHECK_EQ(b.visibleChars(true, 116), 12);

    // A page with a name line, and NVL paragraphs: the line breaks are not glyphs, so they must
    // not keep the clock running after the last one is on screen.
    mg::TextBox named;
    named.nameFormat = kAdvName;
    named.add("Rena", "Hello.", "Rena", "Hello.", mg::LineNormal, true, 50, 0);
    CHECK_EQ(named.visibleChars(true, 0), 0);
    checkTypingEndsWithText(named, 0);
    named.finishTyping();
    named.add("", "Bye.", "", "Bye.", mg::LineNormal, true, 50, 1000);
    CHECK_EQ(named.visibleChars(true, 1000), 10); // one line break: 10 glyphs before "Bye."
    checkTypingEndsWithText(named, 1000);
    mg::TextBox nvl;
    nvl.add("", "L1\nL2\nL3\n", "", "L1\nL2\nL3\n", mg::LineWaitForInput, true, 50, 0);
    checkTypingEndsWithText(nvl, 0);

    // A restored page is fully shown at once; only the line appended after it types.
    mg::TextBox restored;
    restored.restore("CD", "CD", mg::LineNormal);
    CHECK(!restored.typing(5));
    CHECK_EQ(restored.visibleChars(true, 5), 2);
    restored.add("", "E", "", "E", mg::LineNormal, true, 50, 10);
    CHECK_EQ(restored.visibleChars(true, 10), 2);
    CHECK_EQ(restored.visibleChars(true, 34), 2);
    CHECK_EQ(restored.visibleChars(true, 35), 3);
}

int main() {
    testContinuePage();
    testEmptyLine();
    testLineBreakLine();
    testHistoryPage();
    testNamedPage();
    testNameOnContinuation();
    testChineseInEnglishSlot();
    testFirstTapWhileTyping();
    std::printf("%d checks, %d failures\n", checks, failures);
    return failures ? 1 : 0;
}
