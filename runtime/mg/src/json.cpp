#include "json.h"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>

namespace mg {
namespace {

struct P {
    const std::string& s;
    size_t i = 0;
    int depth = 0;
    std::string err;

    void ws() {
        while (i < s.size() && (s[i] == ' ' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++;
        if (i == 0 && s.compare(0, 3, "\xEF\xBB\xBF") == 0) { i = 3; ws(); }
    }
    bool fail(const char* m) { if (err.empty()) err = std::string(m) + " at " + std::to_string(i); return false; }

    static void utf8(std::string& o, unsigned cp) {
        if (cp < 0x80) o += (char)cp;
        else if (cp < 0x800) { o += (char)(0xC0 | (cp >> 6)); o += (char)(0x80 | (cp & 0x3F)); }
        else if (cp < 0x10000) {
            o += (char)(0xE0 | (cp >> 12)); o += (char)(0x80 | ((cp >> 6) & 0x3F)); o += (char)(0x80 | (cp & 0x3F));
        } else {
            o += (char)(0xF0 | (cp >> 18)); o += (char)(0x80 | ((cp >> 12) & 0x3F));
            o += (char)(0x80 | ((cp >> 6) & 0x3F)); o += (char)(0x80 | (cp & 0x3F));
        }
    }

    bool str(std::string& out) {
        if (s[i] != '"') return fail("expected string");
        i++;
        while (i < s.size() && s[i] != '"') {
            char c = s[i++];
            if (c != '\\') { out += c; continue; }
            if (i >= s.size()) return fail("bad escape");
            char e = s[i++];
            switch (e) {
            case 'n': out += '\n'; break;
            case 't': out += '\t'; break;
            case 'r': out += '\r'; break;
            case 'b': out += '\b'; break;
            case 'f': out += '\f'; break;
            case 'u': {
                if (i + 4 > s.size()) return fail("bad \\u");
                auto hex4 = [&](size_t at, unsigned& val) -> bool {
                    val = 0;
                    for (int k = 0; k < 4; ++k) {
                        char ch = s[at + k];
                        unsigned d = (ch >= '0' && ch <= '9') ? (unsigned)(ch - '0')
                                   : (ch >= 'a' && ch <= 'f') ? (unsigned)(ch - 'a' + 10)
                                   : (ch >= 'A' && ch <= 'F') ? (unsigned)(ch - 'A' + 10) : 16;
                        if (d >= 16) return false;
                        val = (val << 4) | d;
                    }
                    return true;
                };
                unsigned cp = 0;
                if (!hex4(i, cp)) return fail("bad \\u");
                i += 4;
                if (cp >= 0xD800 && cp < 0xDC00 && i + 6 <= s.size() && s[i] == '\\' && s[i + 1] == 'u') {
                    unsigned lo = 0;
                    if (hex4(i + 2, lo) && lo >= 0xDC00 && lo <= 0xDFFF) {
                        i += 6;
                        cp = 0x10000 + ((cp - 0xD800) << 10) + (lo - 0xDC00);
                    }
                }
                utf8(out, cp);
                break;
            }
            default: out += e;
            }
        }
        if (i >= s.size()) return fail("unterminated string");
        i++;
        return true;
    }

    bool value(Json& out) {
        if (++depth > 128) return fail("nesting too deep");
        struct Pop { int& d; ~Pop() { --d; } } pop{depth};
        ws();
        if (i >= s.size()) return fail("unexpected end");
        char c = s[i];
        if (c == '{') {
            i++;
            out = Json::object();
            ws();
            if (i < s.size() && s[i] == '}') { i++; return true; }
            while (true) {
                ws();
                std::string k;
                if (!str(k)) return false;
                ws();
                if (i >= s.size() || s[i] != ':') return fail("expected ':'");
                i++;
                Json v;
                if (!value(v)) return false;
                out.set(k, std::move(v));
                ws();
                if (i < s.size() && s[i] == ',') { i++; continue; }
                if (i < s.size() && s[i] == '}') { i++; return true; }
                return fail("expected ',' or '}'");
            }
        }
        if (c == '[') {
            i++;
            out = Json::array();
            ws();
            if (i < s.size() && s[i] == ']') { i++; return true; }
            while (true) {
                Json v;
                if (!value(v)) return false;
                out.push(std::move(v));
                ws();
                if (i < s.size() && s[i] == ',') { i++; continue; }
                if (i < s.size() && s[i] == ']') { i++; return true; }
                return fail("expected ',' or ']'");
            }
        }
        if (c == '"') { std::string v; if (!str(v)) return false; out = Json(v); return true; }
        if (s.compare(i, 4, "true") == 0) { i += 4; out = Json(true); return true; }
        if (s.compare(i, 5, "false") == 0) { i += 5; out = Json(false); return true; }
        if (s.compare(i, 4, "null") == 0) { i += 4; out = Json(); return true; }
        char* end = nullptr;
        double d = std::strtod(s.c_str() + i, &end);
        if (end == s.c_str() + i) return fail("unexpected character");
        i = end - s.c_str();
        out = Json(d);
        return true;
    }
};

void appendIntImpl(std::string& out, long long v) {
    char buf[24];
    char* p = buf + sizeof(buf);
    unsigned long long mag = v < 0 ? (0ULL - static_cast<unsigned long long>(v)) : static_cast<unsigned long long>(v);
    do {
        *--p = static_cast<char>('0' + (mag % 10));
        mag /= 10;
    } while (mag != 0);
    if (v < 0) *--p = '-';
    out.append(p, static_cast<size_t>((buf + sizeof(buf)) - p));
}

void escape(std::string& out, std::string_view s) {
    out.push_back('"');
    size_t start = 0;
    for (size_t i = 0; i < s.size(); ++i) {
        const unsigned char c = static_cast<unsigned char>(s[i]);
        const char* esc = nullptr;
        switch (c) {
        case '"': esc = "\\\""; break;
        case '\\': esc = "\\\\"; break;
        case '\n': esc = "\\n"; break;
        case '\r': esc = "\\r"; break;
        case '\t': esc = "\\t"; break;
        default:
            if (c < 0x20) {
                if (i > start) out.append(s.data() + start, i - start);
                char b[8];
                std::snprintf(b, sizeof b, "\\u%04x", c);
                out.append(b, 6);
                start = i + 1;
            }
            continue;
        }
        if (i > start) out.append(s.data() + start, i - start);
        out.append(esc, 2);
        start = i + 1;
    }
    if (s.size() > start) out.append(s.data() + start, s.size() - start);
    out.push_back('"');
}

} // namespace

void appendJsonInt(std::string& out, long long v) { appendIntImpl(out, v); }
void appendJsonString(std::string& out, std::string_view s) { escape(out, s); }

Json Json::parse(const std::string& text, std::string* error) {
    P p{text};
    Json out;
    if (!p.value(out)) {
        if (error) *error = p.err;
        return Json();
    }
    return out;
}

std::string Json::dump() const {
    std::string out;
    size_t estimate = 16;
    if (const auto* s = std::get_if<std::string>(&data_)) estimate = s->size() + 2;
    else if (const auto* a = std::get_if<std::vector<Json>>(&data_)) estimate = a->size() * 32 + 2;
    else if (const auto* o = std::get_if<std::map<std::string, Json>>(&data_)) {
        estimate = 2;
        for (const auto& [k, v] : *o) {
            estimate += k.size() + 4;
            if (const auto* vs = std::get_if<std::string>(&v.data_)) estimate += vs->size() + 2;
            else if (const auto* va = std::get_if<std::vector<Json>>(&v.data_)) estimate += va->size() * 48 + 2;
            else if (const auto* vo = std::get_if<std::map<std::string, Json>>(&v.data_)) estimate += vo->size() * 32 + 2;
            else estimate += 16;
        }
    }
    out.reserve(std::min<size_t>(estimate, 65536));
    dumpTo(out);
    return out;
}

void Json::dumpTo(std::string& out) const {
    switch (type()) {
    case Null: out += "null"; break;
    case Bool: out += std::get<bool>(data_) ? "true" : "false"; break;
    case Number: {
        const double num = std::get<double>(data_);
        if (std::floor(num) == num && std::fabs(num) < 1e15) {
            appendIntImpl(out, static_cast<long long>(num));
        } else {
            char b[32];
            int n = std::snprintf(b, sizeof b, "%.9g", num);
            if (n > 0) out.append(b, static_cast<size_t>(n));
        }
        break;
    }
    case String: escape(out, std::get<std::string>(data_)); break;
    case Array: {
        const auto& arr = std::get<std::vector<Json>>(data_);
        out += '[';
        for (size_t i = 0; i < arr.size(); i++) { if (i) out += ','; arr[i].dumpTo(out); }
        out += ']';
        break;
    }
    case Object: {
        const auto& obj = std::get<std::map<std::string, Json>>(data_);
        out += '{';
        bool first = true;
        for (const auto& [k, v] : obj) {
            if (!first) out += ',';
            first = false;
            escape(out, k);
            out += ':';
            v.dumpTo(out);
        }
        out += '}';
        break;
    }
    }
}

} // namespace mg
