# 编译与测试指南（Build & Test Guide）

本文档面向开发者，说明如何在本地运行单元测试、编译桌面宿主测试以及构建/签名 Android APK。

> **说明**：仓库本身不包含商业游戏资源，也不包含构建工具链或签名密钥；以下工具路径均为本工程约定的本地目录（已在 `.gitignore` 中排除）。

---

## 一、环境与版本要求

经实测验证的工具链版本如下：

| 组件 | 实测 / 要求版本 | 用途 |
| --- | --- | --- |
| **JDK** | OpenJDK 21（`javac` 按 `-source 8 -target 8` 编译） | 编译 Java 源码与运行 `d8` / `apksigner` / 桌面预览测试 |
| **Python** | Python 3.12+ | 运行打包脚本、契约测试与宿主校验脚本 |
| **Android SDK** | Platform 35（`android-35`） | `android.jar` 编译依赖 |
| **Android Build-Tools** | `35.0.1` | `aapt2`、`d8.jar`、`zipalign`（16 KiB 对齐）、`apksigner.jar` |
| **Android NDK** | `r28c`（`aarch64-linux-android26`） | 交叉编译 `libhigu.so`（C++17，16 KiB ELF 对齐 `-Wl,-z,max-page-size=16384`） |
| **CMake & 桌面编译器** | CMake 3.16+（实测 `3.31.6`）+ Ninja + MinGW-w64 `g++`（Windows 主机） | 构建本地 C++ 核心与运行 `ctest` / JNI 测试 |

---

## 二、目录约定（仅打包与本地测试需要）

1. **Android 工具链**：解压放置于 `local/android-tools/downloads/`，使以下路径存在（对应 `tools/sample.py` 约定）：
   - `local/android-tools/downloads/build-tools-35.0.1/extracted/android-15/`
   - `local/android-tools/downloads/platform-35_r02/extracted/android-35/android.jar`
   - `local/android-tools/downloads/ndk-r28c/extracted/android-ndk-r28c/toolchains/llvm/prebuilt/windows-x86_64/bin/`
2. **CMake（Windows 离线路径）**：可放于 `local/cmake/cmake/data/bin/`（或直接确保 `cmake` / `ctest` / `ninja` 在系统 `PATH` 中）。
3. **签名密钥库（仅打包签名需要）**：
   - `tools/sample.py` 默认读取 `local/sample-signing/higu-lab.jks`（alias：`higu-lab`，口令：`android`）。
   - 如果你自己签发测试包，可使用 `keytool` 生成自己的 `.jks` 并替换路径/凭据（注意：**不同签名密钥无法覆盖安装官方发布的 APK**）。

---

## 三、常用命令

### 1. 运行 Python 打包契约与静态单元测试（无需 Android SDK/游戏数据）

```powershell
python -I -B -X utf8 -m unittest discover -s tests -p "test_*.py"
```

### 2. 生成指令头文件并构建、运行桌面 C++ CTest 与手势测试

```powershell
python -I -B -X utf8 tools/host.py
```

如需同时运行第一章真实数据的 JNI 回放测试（需传入本机 `HigurashiEp01_Data` 路径并已设置 `JAVA_HOME`）：

```powershell
python -I -B -X utf8 tools/host.py --data "<path-to>/HigurashiEp01_Data"
```

### 3. 编译并签名生成 Android APK

前置条件：已先执行一次 `tools/host.py` 生成 `build/generated/profiles.h`，且 `local/android-tools/` 与签名密钥已就绪。

```powershell
python -I -B -X utf8 tools/sample.py
```

构建并通过签后离线检查后，输出：
- 已签名 APK：`build/p215/higu-debug.apk`（对外交付文件名：`Higurashi-Android-v0.2.15-arm64.apk`）
- 签后离线验收报告：`reports/P215-signed.md`

`v0.2.15` 的升级身份为 `org.higurashi.aplus.lab` / `versionCode=15` / `versionName=0.2.15-p215`。覆盖安装同系列旧版必须沿用原发布证书（SHA-256：`bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`）。交付时只复制或重命名已签名并校验的 APK，不修改文件字节。APK 不包含游戏数据或整合包；这些数据仅用于独立的运行时验证。

### 4. 独立离线校验已生成的 APK

检查清单包含：包名/版本/权限、16 KiB zipalign 与 ARM64 ELF LOAD 对齐、JNI 动态导出符号、DEX 类白名单、APK 条目白名单、原发布证书、v2/v3 签名与全包 ZIP CRC：

```powershell
python -I -B -X utf8 tools/verify_apk.py --apk build/p215/higu-debug.apk --check-only
```

离线验签不安装 APK，不能替代 Android 真机上的安装、覆盖升级、目录授权和存读档回归。

### 5. 启动页几何与命中区宿主机测试

```powershell
python -I -B -X utf8 tests/launcher_geometry_host.py
```
