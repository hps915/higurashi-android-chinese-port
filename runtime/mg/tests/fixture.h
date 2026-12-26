#pragma once
#include <filesystem>
#include <random>
#include <stdexcept>
#ifdef _WIN32
#include <windows.h>
#endif
namespace fs = std::filesystem;
// Never clean or reuse an existing directory, including after an interrupted run.
inline std::string scratch(const std::string& tag) {
    std::random_device rng;
    for (int i = 0; i < 10; ++i) {
        std::string dir = tag + " 夹具 " + std::to_string(rng());
        if (fs::create_directory(fs::u8path(dir))) return dir;
    }
    throw std::runtime_error("cannot create isolated fixture");
}
#ifdef _WIN32
#define TEST_MAIN int wmain(int argc, wchar_t** wide) { \
    std::vector<std::string> args; for (int i=0; i<argc; ++i) args.push_back(fs::path(wide[i]).u8string()); \
    std::vector<char*> argv; for (auto& s : args) argv.push_back(s.data());
#else
#define TEST_MAIN int main(int argc, char** argv) {
#endif
