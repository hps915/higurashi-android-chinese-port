#include "util.h"

#include <cctype>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <vector>

namespace mg {

bool readFile(const std::string& path, std::string& out) {
    namespace fs = std::filesystem;
    std::ifstream f(fs::u8path(path), std::ios::binary | std::ios::ate);
    if (!f) return false;
    const std::streampos size = f.tellg();
    if (size >= 0) {
        out.resize(static_cast<size_t>(size));
        f.seekg(0, std::ios::beg);
        if (size > 0 && !f.read(out.data(), static_cast<std::streamsize>(size))) return false;
        return true;
    }
    f.clear();
    f.seekg(0, std::ios::beg);
    out.assign(std::istreambuf_iterator<char>(f), std::istreambuf_iterator<char>());
    return true;
}

bool writeFileAtomic(const std::string& path, const std::string& data) {
    namespace fs = std::filesystem;
    const std::string tmp = path + ".tmp";
    {
        std::ofstream f(fs::u8path(tmp), std::ios::binary | std::ios::trunc);
        if (!f) return false;
        f.write(data.data(), static_cast<std::streamsize>(data.size()));
        f.close();
        if (!f) return false;
    }
    std::error_code ec;
    fs::rename(fs::u8path(tmp), fs::u8path(path), ec);
    return !ec;
}

std::string fmt(const char* f, ...) {
    va_list ap;
    va_start(ap, f);
    va_list ap2;
    va_copy(ap2, ap);
    int n = std::vsnprintf(nullptr, 0, f, ap);
    va_end(ap);
    std::vector<char> buf(n > 0 ? n + 1 : 1);
    std::vsnprintf(buf.data(), buf.size(), f, ap2);
    va_end(ap2);
    return std::string(buf.data());
}

std::string lower(std::string s) {
    for (auto& c : s) c = (char)std::tolower((unsigned char)c);
    return s;
}

float ease(int type, float t) {
    t = std::clamp(t, 0.0f, 1.0f);
    const float pi = 3.14159265f;
    switch (type) {
    case 1: return t * t;                                  // ease in (quad)
    case 2: return 1 - (1 - t) * (1 - t);                  // ease out (quad)
    case 3: return t < 0.5f ? 2 * t * t : 1 - std::pow(-2 * t + 2, 2.0f) / 2; // in-out
    case 4: return t * t * t;
    case 5: return 1 - std::pow(1 - t, 3.0f);
    case 6: return t < 0.5f ? 4 * t * t * t : 1 - std::pow(-2 * t + 2, 3.0f) / 2;
    case 7: return 1 - std::cos(t * pi / 2);               // sine in
    case 8: return std::sin(t * pi / 2);                   // sine out
    case 9: return -(std::cos(pi * t) - 1) / 2;            // sine in-out
    default: return t;
    }
}

} // namespace mg
