# P1.1 主机基线 · 2026-12-13

工作区下新目录 `higu-runtime/`。Git 2.54.0.windows.1，Windows x64，无 WSL 发行版。JDK 21.0.12，Python 3.12.10，MinGW-w64 GCC 16.2.0（MSYS2 Rev6），Ninja 1.13.2，私有 CMake 3.31.6。固定 [VN Player v0.4.1](https://github.com/abdurrahmakar-png/vn-player/tree/ba5c17739db8b214656ed99c994a7b9dc7cb7d79) 的 `git rev-parse HEAD` 为 `ba5c17739db8b214656ed99c994a7b9dc7cb7d79`。原检出在 `upstream/vn-player`。`runtime/mg` 基于该提交的 `engines/mg`，保留原目录结构，后续仅维护工作副本。源码没有拉取子模块或运行仓库的下载脚本。上游 README 第 39–40 行说明因 ONScripter-Jh 为 GPL-2.0，整个应用按 GPL 分发。仓库根未见独立 LICENSE，MG 子集单独分发条款及其他依赖还需发布前核实。本轮限本地调试。

在工作区根用 Git Bash 复现。首次缺少上游记录或 CMake 时才执行前两行，各自使用空目录。已有工作副本不重新覆盖。

```bash
git -c core.autocrlf=false clone --depth 1 --branch v0.4.1 --single-branch --no-recurse-submodules https://github.com/abdurrahmakar-png/vn-player.git higu-runtime/upstream/vn-player
python -I -B -X utf8 -m pip install --target higu-runtime/local/cmake --no-compile --no-deps --only-binary=:all: cmake==3.31.6
export PATH="$PWD/higu-runtime/local/cmake/cmake/data/bin:/c/msys64/mingw64/bin:$PATH"
cmake -S higu-runtime -B higu-runtime/build/native -G Ninja -DCMAKE_BUILD_TYPE=Release
cmake --build higu-runtime/build/native --target mg_unit mg_headless -j 8
ctest --test-dir higu-runtime/build/native -N
ctest --test-dir higu-runtime/build/native -R '^unit$' -V
```

原 tests 子目录直接作 CMake 源根会把中文绝对路径拼入对象名，本机汇编器报 `can't create ...util.cpp.obj: No such file or directory`。工程根作源根后对象使用相对路径，两个目标链接成功。主机核心仅使用 C++17 标准库和 stderr，无需图形或声音依赖。将单元和无界面夹具改为工作目录下随机新建带中文及空格的目录，用 `std::filesystem` 和 UTF-8 处理文件，不调用 shell、不清理固定目录。测试通过 CTest 在 build 下运行，保留现场。

基线注册 1，通过 1，失败 0，跳过 0。`unit` 内 8 组 parse、if==1、calls、flags、text、adv、scene、mg，共 42 checks, 0 failures。原始记录见 `build/native/Testing/Temporary/LastTest.log`（每次 CTest 会更新）。因未引入 third_party 测试数据，`headless_onikakushi`、`headless_onikakushi_compiled`、`mg_roundtrip` 三项未注册。上游 `--compiled` 会编译 TXT，只作合成测试。真实中文验证使用独立入口。
