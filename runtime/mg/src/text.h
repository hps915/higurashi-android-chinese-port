// Message window text: what OutputLine has accumulated in each language, and typing progress.
#pragma once
#include <string>
#include <vector>

namespace mg {

enum LineMode { LineNormal = 0, LineContinue = 1, LineWaitForInput = 2, LineContinueAfterTyping = 3, LineWaitThenContinue = 4 };

struct HistoryVoice {
    std::string name;
    int channel = 0;
    int volume = 0;
};

using HistoryVoiceBatch = std::vector<HistoryVoice>;

struct HistoryEntry {
    std::string jp, en;
    std::vector<HistoryVoiceBatch> voices; // sequential lines, simultaneous voices within a line
};

// Counts the characters a reader sees (UTF-8 code points, rich-text tags excluded).
int visibleLength(const std::string& s);
// Byte offset in `s` after `n` visible characters (tags before that point are included).
size_t visiblePrefix(const std::string& s, int n);
// Removes <tags>.
std::string stripTags(const std::string& s);

class TextBox {
public:
    std::string jp, en;           // full text currently in the window, with rich-text tags
    std::vector<HistoryEntry> history; // closed pages, one entry each
    std::string nameFormat = "{0}"; // 07th-Mod ADV: "<size=+4>{0}\n</size>"

    // Adds a line. `speed` is the 0..100 message speed (100 = instant). The name heads a page:
    // a line appended to a page that has begun is written without it, as in the original engine.
    void add(const std::string& nameJp, const std::string& textJp, const std::string& nameEn,
             const std::string& textEn, int mode, bool english, int speed, double now);
    void clear();
    void appendPadding(const std::string& pad);
    void registerVoice(const HistoryVoice& voice) { nextVoices_.push_back(voice); }
    void restore(const std::string& j, const std::string& e, int mode) {
        jp = j; en = e; mode_ = mode; setTypeStartForRestore(true);
    }
    const std::string& strippedEn() const { return strippedEn_; }
    bool typing(double now) const { return now < typeEnd_; }
    void finishTyping() { typeEnd_ = 0; }
    void retimeTyping(bool english, int speed, double now);
    // Glyphs of the current language visible at `now` (for the typewriter effect). Line breaks
    // have no glyph and are not counted, so this is an index into the laid-out text.
    int visibleChars(bool english, double now) const;
    int lastMode() const { return mode_; }
    void setTypeStartForRestore(bool english);

private:
    void pushHistory();
    int mode_ = LineNormal;
    int typedFrom_[2] = {0, 0}; // glyphs already shown before the current line [jp, en]
    int glyphCounts_[2] = {0, 0}; // cached glyphs in [jp, en]
    std::string strippedEn_;
    double typeStart_ = 0, typeEnd_ = 0;
    std::string pendingJp_, pendingEn_;
    HistoryVoiceBatch nextVoices_;
    std::vector<HistoryVoiceBatch> pendingVoices_;
};

} // namespace mg
