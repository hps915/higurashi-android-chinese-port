// Minimal JSON value with parse/dump, for tips.json, saves and settings.
#pragma once
#include <map>
#include <string>
#include <string_view>
#include <variant>
#include <vector>

namespace mg {

void appendJsonInt(std::string& out, long long v);
void appendJsonString(std::string& out, std::string_view s);

class Json {
public:
    enum Type { Null, Bool, Number, String, Array, Object };

    Json() = default;
    Json(bool b) : data_(b) {}
    Json(int n) : data_(static_cast<double>(n)) {}
    Json(double n) : data_(n) {}
    Json(const char* s) : data_(std::string(s)) {}
    Json(std::string s) : data_(std::move(s)) {}
    static Json array() { Json j; j.data_.emplace<std::vector<Json>>(); return j; }
    static Json object() { Json j; j.data_.emplace<std::map<std::string, Json>>(); return j; }

    Type type() const { return static_cast<Type>(data_.index()); }
    bool isNull() const { return data_.index() == Null; }
    double num(double def = 0) const {
        if (const auto* d = std::get_if<double>(&data_)) return *d;
        if (const auto* b = std::get_if<bool>(&data_)) return *b ? 1.0 : 0.0;
        return def;
    }
    int integer(int def = 0) const { return static_cast<int>(num(def)); }
    bool boolean(bool def = false) const {
        if (const auto* b = std::get_if<bool>(&data_)) return *b;
        if (const auto* d = std::get_if<double>(&data_)) return *d != 0;
        return def;
    }
    const std::string& str() const {
        if (const auto* s = std::get_if<std::string>(&data_)) return *s;
        return emptyString();
    }
    std::string str(const std::string& def) const {
        if (const auto* s = std::get_if<std::string>(&data_)) return *s;
        return def;
    }

    // Arrays
    size_t size() const {
        if (const auto* a = std::get_if<std::vector<Json>>(&data_)) return a->size();
        if (const auto* o = std::get_if<std::map<std::string, Json>>(&data_)) return o->size();
        return 0;
    }
    const Json& operator[](size_t i) const {
        if (const auto* a = std::get_if<std::vector<Json>>(&data_))
            return i < a->size() ? (*a)[i] : nullValue();
        return nullValue();
    }
    void push(Json v) {
        auto* a = std::get_if<std::vector<Json>>(&data_);
        if (!a) a = &data_.emplace<std::vector<Json>>();
        a->push_back(std::move(v));
    }
    const std::vector<Json>& items() const {
        if (const auto* a = std::get_if<std::vector<Json>>(&data_)) return *a;
        return emptyArray();
    }

    // Objects
    const Json& operator[](const std::string& k) const {
        if (const auto* o = std::get_if<std::map<std::string, Json>>(&data_)) {
            auto it = o->find(k);
            return it == o->end() ? nullValue() : it->second;
        }
        return nullValue();
    }
    Json& set(const std::string& k, Json v) {
        auto* o = std::get_if<std::map<std::string, Json>>(&data_);
        if (!o) o = &data_.emplace<std::map<std::string, Json>>();
        return (*o)[k] = std::move(v);
    }
    bool has(const std::string& k) const {
        const auto* o = std::get_if<std::map<std::string, Json>>(&data_);
        return o && o->count(k) != 0;
    }
    const std::map<std::string, Json>& members() const {
        if (const auto* o = std::get_if<std::map<std::string, Json>>(&data_)) return *o;
        return emptyObject();
    }

    static Json parse(const std::string& text, std::string* error = nullptr);
    std::string dump() const;

private:
    using Storage = std::variant<std::monostate, bool, double, std::string, std::vector<Json>, std::map<std::string, Json>>;
    static_assert(Null == 0 && Bool == 1 && Number == 2 && String == 3 && Array == 4 && Object == 5);
    static const Json& nullValue() { static const Json n; return n; }
    static const std::string& emptyString() { static const std::string s; return s; }
    static const std::vector<Json>& emptyArray() { static const std::vector<Json> a; return a; }
    static const std::map<std::string, Json>& emptyObject() { static const std::map<std::string, Json> o; return o; }
    void dumpTo(std::string& out) const;
    Storage data_;
};

} // namespace mg
