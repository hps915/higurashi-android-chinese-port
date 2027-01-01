// Script memory: named flags (local and global, by numeric ID) and declared variables.
#pragma once
#include <map>
#include <string>
#include <unordered_map>
#include <vector>

namespace mg {

class Flags {
public:
    Flags();

    // Flag names map to fixed IDs, shared by the local and global tables. Names the table
    // doesn't know (other chapters add their own, e.g. LWatanagashiDay) get a new ID.
    int id(const std::string& name);
    bool known(const std::string& name) const { return ids_.count(name) != 0; }
    // Strictly parses Ep08-style localflags.txt / globalflags.txt (lines matching
    // `{id: <digits>, name: "<ident>"}`). Loads atomically before defaults/globals are applied.
    bool loadFlagTables(const std::string& localPath, const std::string& globalPath, std::string& error);
    // Strict parser helper for tests and callers providing raw file text.
    static bool parseFlagTableText(const std::string& text,
                                   std::vector<std::pair<std::string, int>>& out,
                                   std::string& error);

    int getLocal(const std::string& n) { auto it = local_.find(id(n)); return it == local_.end() ? 0 : it->second; }
    bool tryGetLocal(const std::string& n, int& out) const {
        auto k = ids_.find(n);
        if (k == ids_.end()) return false;
        auto it = local_.find(k->second);
        out = it == local_.end() ? 0 : it->second;
        return true;
    }
    int peekLocal(const std::string& n) const {
        auto k = ids_.find(n);
        if (k == ids_.end()) return 0;
        auto it = local_.find(k->second);
        return it == local_.end() ? 0 : it->second;
    }
    void setLocal(const std::string& n, int v) { local_[id(n)] = v; }
    int getGlobal(const std::string& n) { auto it = global_.find(id(n)); return it == global_.end() ? 0 : it->second; }
    int peekGlobal(const std::string& n) const {
        auto k = ids_.find(n);
        if (k == ids_.end()) return 0;
        auto it = global_.find(k->second);
        return it == global_.end() ? 0 : it->second;
    }
    void setGlobal(const std::string& n, int v);
    void setGlobalId(int id, int v) {
        auto it = global_.find(id);
        if (it == global_.end() || it->second != v) globalsDirty_ = true;
        global_[id] = v;
    }
    int getGlobalId(int id) const { auto it = global_.find(id); return it == global_.end() ? 0 : it->second; }

    void resetLocals(); // new game
    bool globalsDirty() const { return globalsDirty_; }
    void clearGlobalsDirty() { globalsDirty_ = false; }

    std::map<int, int>& local() { return local_; }
    std::map<int, int>& global() { return global_; }

private:
    std::unordered_map<std::string, int> ids_;
    std::map<int, int> local_;
    std::map<int, int> global_;
    int nextId_ = 1000;
    bool globalsDirty_ = false;
};

// A declared script variable (int x; char Item[2];), visible from its call depth upwards.
struct Variable {
    int scope = 0;
    bool isString = false;
    std::vector<int> ints;
    std::vector<std::string> strs;
};

class Variables {
public:
    void declare(const std::string& name, bool isString, int size, int scope);
    bool has(const std::string& name) const { return vars_.count(name) != 0; }
    Variable* get(const std::string& name);
    void dropAbove(int scope); // leaving a call: forget variables declared deeper than `scope`
    void clear() { vars_.clear(); }
    std::map<std::string, Variable>& all() { return vars_; }

private:
    std::map<std::string, Variable> vars_;
};

} // namespace mg
