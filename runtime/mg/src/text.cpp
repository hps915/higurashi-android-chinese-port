#include "text.h"

#include <algorithm>

namespace mg {

static bool isContinuationByte(unsigned char c) { return (c & 0xC0) == 0x80; }
static bool isLineBreak(char c) { return c == '\n' || c == '\r'; }

int visibleLength(const std::string& s) {
    int n = 0;
    for (size_t i = 0; i < s.size();) {
        if (s[i] == '<') {
            size_t e = s.find('>', i);
            if (e != std::string::npos) { i = e + 1; continue; }
        }
        i++;
        while (i < s.size() && isContinuationByte((unsigned char)s[i])) i++;
        n++;
    }
    return n;
}

size_t visiblePrefix(const std::string& s, int n) {
    size_t i = 0;
    int seen = 0;
    while (i < s.size()) {
        if (s[i] == '<') {
            size_t e = s.find('>', i);
            if (e != std::string::npos) { i = e + 1; continue; }
        }
        if (seen >= n) break;
        i++;
        while (i < s.size() && isContinuationByte((unsigned char)s[i])) i++;
        seen++;
    }
    return i;
}

std::string stripTags(const std::string& s) {
    std::string out;
    for (size_t i = 0; i < s.size(); i++) {
        if (s[i] == '<') {
            size_t e = s.find('>', i);
            if (e != std::string::npos) { i = e; continue; }
        }
        out += s[i];
    }
    return out;
}

// Like visibleLength(), without the line breaks: the renderer lays out no glyph for those, so
// this is the number of glyphs in `s`.
static int glyphLength(const std::string& s) {
    int n = visibleLength(s);
    for (size_t i = 0; i < s.size(); i++) {
        if (s[i] == '<') {
            size_t e = s.find('>', i);
            if (e != std::string::npos) { i = e; continue; }
        }
        if (isLineBreak(s[i])) n--;
    }
    return n;
}

static std::string applyNameFormat(const std::string& format, const std::string& name) {
    if (name.empty()) return "";
    std::string out = format;
    size_t p = out.find("{0}");
    if (p == std::string::npos) return name + "\n";
    out.replace(p, 3, name);
    // The format string from the scripts contains a literal backslash-n.
    for (size_t q; (q = out.find("\\n")) != std::string::npos;) out.replace(q, 2, "\n");
    return out;
}

static std::string unescape(std::string s) {
    for (size_t q; (q = s.find("\\n")) != std::string::npos;) s.replace(q, 2, "\n");
    return s;
}

static std::string withoutLineBreaks(std::string s) {
    s.erase(std::remove_if(s.begin(), s.end(), isLineBreak), s.end());
    return s;
}

// Nothing a reader sees except the padding SetDrawingPointOfMessage writes straight into the
// window (line breaks and ideographic spaces): the page has not begun.
static bool isBlankPage(const std::string& s) {
    for (size_t i = 0; i < s.size();) {
        if (s.compare(i, 3, "\xE3\x80\x80") == 0) { i += 3; continue; }
        if (!isLineBreak(s[i])) return false;
        i++;
    }
    return true;
}

// Whether the line `added` needs a space between it and the page `shown` so far, both without
// tags. The space belongs between two Latin words only: Chinese or Japanese on either side of
// the joint never gets one, and a space the script supplies itself is not doubled.
static bool needsSpace(const std::string& shown, const std::string& added) {
    if (shown.empty() || added.empty()) return false;
    char last = shown.back();
    if (last != '.' && last != ',' && last != '!' && last != '?' && last != '"') return false;
    size_t a = shown.size() - 1, b = 0;
    while (a > 0 && shown[a] == '"') a--;                                  // closing quotes
    while (b < added.size() && (added[b] == '"' || added[b] == '\'')) b++; // opening quotes
    if (b >= added.size()) return false;
    unsigned char before = (unsigned char)shown[a], after = (unsigned char)added[b];
    return before < 0x80 && after >= 0x21 && after <= 0x7E;
}

static double glyphTime(bool english, int speed) {
    double ms = 0.025 * (100 - std::clamp(speed, 0, 100)) / 100.0 * 2.0 * 1000.0;
    return english ? ms : ms * 2;
}

void TextBox::add(const std::string& nameJp, const std::string& textJp, const std::string& nameEn,
                  const std::string& textEn, int mode, bool english, int speed, double now) {
    // A line break the script wrote out and a literal backslash-n end the line alike.
    std::string bodyJp = unescape(textJp), bodyEn = unescape(textEn);
    // The name heads a page only: while lines are appended to it (appendNext in the original
    // engine) no speaker is written into the middle of the text.
    bool pageStart = isBlankPage(jp) && isBlankPage(en);
    std::string addJp = (pageStart ? applyNameFormat(nameFormat, nameJp) : std::string()) + bodyJp;
    std::string addEn = (pageStart ? applyNameFormat(nameFormat, nameEn) : std::string()) + bodyEn;
    if (needsSpace(stripTags(en), stripTags(bodyEn))) addEn = " " + addEn;
    typedFrom_[0] = glyphLength(jp);
    typedFrom_[1] = glyphLength(en);
    jp += addJp;
    en += addEn;

    // History, as TextHistory.RegisterLine keeps it. A line opening with a line break closes
    // the entry before it and brings no line break of its own; one that is a line break alone
    // leaves nothing. A Normal line closes its entry at once, as does clear().
    if (!bodyEn.empty() && bodyEn[0] == '\n') {
        pushHistory();
        addJp = withoutLineBreaks(addJp);
        addEn = withoutLineBreaks(addEn);
    }
    if (!nextVoices_.empty() && (!stripTags(addJp).empty() || !stripTags(addEn).empty())) {
        pendingVoices_.push_back(std::move(nextVoices_));
        nextVoices_.clear();
    }
    pendingJp_ += addJp;
    pendingEn_ += addEn;
    if (mode == LineNormal) pushHistory();
    mode_ = mode;

    int chars = glyphLength(english ? addEn : addJp);
    typeStart_ = now;
    typeEnd_ = now + chars * glyphTime(english, speed);
}

void TextBox::retimeTyping(bool english, int speed, double now) {
    if (!typing(now)) return;
    const double progress = (now - typeStart_) / (typeEnd_ - typeStart_);
    const int glyphs = glyphLength(english ? en : jp) - typedFrom_[english ? 1 : 0];
    const double duration = glyphs * glyphTime(english, speed);
    typeStart_ = now - progress * duration;
    typeEnd_ = typeStart_ + duration;
}

void TextBox::pushHistory() {
    std::string j = stripTags(pendingJp_), e = stripTags(pendingEn_);
    if (!j.empty() || !e.empty()) history.push_back({j, e, std::move(pendingVoices_)});
    pendingVoices_.clear();
    if (history.size() > 300) history.erase(history.begin(), history.begin() + 50);
    pendingJp_.clear();
    pendingEn_.clear();
}

void TextBox::clear() {
    if (!pendingJp_.empty() || !pendingEn_.empty()) pushHistory();
    jp.clear();
    en.clear();
    typedFrom_[0] = typedFrom_[1] = 0;
    typeEnd_ = 0;
}

int TextBox::visibleChars(bool english, double now) const {
    int total = glyphLength(english ? en : jp);
    if (now >= typeEnd_ || typeEnd_ <= typeStart_) return total;
    int from = typedFrom_[english ? 1 : 0];
    double f = (now - typeStart_) / (typeEnd_ - typeStart_);
    return std::min(total, from + (int)((total - from) * f));
}

void TextBox::setTypeStartForRestore(bool) {
    typedFrom_[0] = glyphLength(jp);
    typedFrom_[1] = glyphLength(en);
    typeEnd_ = 0;
}

} // namespace mg
