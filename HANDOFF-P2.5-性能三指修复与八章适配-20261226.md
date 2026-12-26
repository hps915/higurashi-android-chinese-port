# 寒蝉 A+ 安卓运行时交接：P2.5 性能顿挫修复、三指跨场景持续加速与第 1–8 章适配

> **证据边界说明。** 本文件每条结论按实证层级标注：**【自动化确定性检查通过】**（本机可执行脚本/CTest/JNI/签包核验 exit 0）、**【独立复核】**（独立代理或复算脚本对原始字节/日志复核，仅作辅助不替代命令）、**【判断/推断】**（基于源码与主机现象的分析，未做实机直接观测）、**【尚未验证】**（缺少 Android 真机/模拟器或尚未实施）。本工作目录 `D:\Galgame\寒蝉鸣泣之时\安卓移植版1` **不是 Git 仓库**，所有追溯依赖文件哈希、独立回退副本与首败/最终日志。全文不含版权剧情文本或对白。

---

## 1. 当前结论

- **性能顿挫（P2.5-A）**：已定位并修复 P2.4 多处确定性热路径冗余（全局档脏检查、帧 JSON 字段/配置去重、九宫格与标题/标签绘制缓存、资源路径 LRU），并在最终 ABBA/BAAB 回归中捕获并修复 `Bridge.java` 的 `visible` 与 40 MiB `LruCache` 混占引发的 **`lip_active` 退化**及 `TITLE↔EXTRAS` 额外 GC。【自动化确定性检查通过】【判断/推断（是否完全消除手机端偶发顿挫待真机验证）】
  - 量化亮点（**桌面 JVM + 替身 Canvas/JNI，非手机 FPS**）：`save_globals_clean` p50 `961.6 → 14.3 µs`（`ab-verify-r3` 中 `930.9 → 9.2 µs`，`-99.0%`，`fileWritten 12/12 → 0/12`）；`lip_active` 在 `lip-diag` 互斥所有权修复后帧耗时 `1.4 / 28,737.0 / 235,622.0 µs`（p50/p95/max，含 `ab-verify-r3` 修复前恶化至 `13.4 / 70,200.4 / 1,863,759.3 µs`）降至 **`1.1 / 32.7 / 170.2 µs`**，尾帧 `>8.3/>16.7/>33 ms` 从 `467/467/25`（修复前 `924/924/255`）降至 **`0/0/0`**，`GC` 从 `59/50 ms`（修复前 `126/114 ms`）降至 **`0/0 ms`**；`ui_config` / `ui_config_tabs` 绘制调用 `188 → 84`（`-55%`），`ui_extras` `66 → 34`（`-48%`），`reading` 每帧 `allocDraw` p50 `1,576 → 680 B`（`-57%`）。【自动化确定性检查通过】
- **三指强制加速跨场景持续（P2.5-B）**：已修复。活跃指针集合与 UI/场景/引擎等待生命周期解耦；P2.4 首败夹具为 **`127 checks, 34 failures, droppedForced=30`**，P2.5 最终实树为 **`134 checks, 0 failures, droppedForced=0`**（含 9 类必测场景、`hasHoldToRelease()` 防误投递 `WORK`、`refusedHoldState` 防自旋加固）。【自动化确定性检查通过】
- **第 1–8 章真实达到等级（P2.5-C）**：
  - **Ep01（鬼隐篇）**：资源识别 + 静态核验 + 主机全章回放与六档跨进程存读档（与 P2.4 报告逐字节一致）+ 桌面 JNI（含返回标题 `466`、三指 `134/0`、图集 `20+20`、三比例预览 `1,468`）+ 集成进 P2.5 ARM64 APK 离线签后核验。【自动化确定性检查通过】 真机 P2.5 复测【尚未验证】。
  - **Ep02–08（绵流/祟杀/暇溃/目明/罪灭/皆杀/祭囃）**：**7/7** 均已达到「资源识别 + `dllSha256`/`mg`/`tips`/`aux`/`dataId` 静态核验 + 跨进程存读档 `equal=True` + 全章自动通跑 `status=clear, unknown=0, errors=0` + 章独有特征核验（Tips/角色回顾/GCensor/随机/着色/章节跳转/Ep08 碎片菜单）+ `TreeData` + `UiAtlas.EMPTY` + 桌面 `-Xcheck:jni` 烟雾检查 + 集成进 P2.5 APK 离线签后核验」。【自动化确定性检查通过】 但 Ep02–08 尚未提取原版 `sharedassets0.assets` 图集（使用主题化 `UiAtlas.EMPTY` 回退），且全部 8 章在 P2.5 Android 真机/模拟器上均【尚未验证】。
- **最终 P2.5 APK 身份**：[`build/p25/higu-debug.apk`](build/p25/higu-debug.apk)，`1,794,521` 字节，SHA-256 `13b06eb777e9aa442c5bb139a167db2276c73ed728f680e695282c17a873f39f`，`org.higurashi.aplus.lab`，`versionCode 5 / versionName 0.2.5-p25`，`arm64-v8a`，`minSdk 26 / targetSdk 35`，沿用 P2.3/P2.4 同一调试证书 `bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`（v2/v3、4×16,384 B PT_LOAD、11 个 DEX 类、4 个 JNI 导出、7 项入口与全部 ZIP CRC 通过）。【自动化确定性检查通过（签后离线验收）；未安装，真机待测】

---

## 2. 用户报告的两点原意转述

用户对 P2.4 体验的原意反馈如下（本轮工作全程**无真机测试**，未连接 ADB/Android 设备）：

1. **偶发顿挫**：整体已接近预期，但性能仍可继续优化，运行时偶尔仍有“顿一下”的感觉。【用户反馈；真机复现与否尚未验证】
2. **三指长按跨场景丢强制加速**：三指按住触发强制加速后，一旦加速推进到场景切换，强制加速会自动失效，需要松手重新三指按住。要求优化为只要三指仍按住，持续保持强制加速状态；修完上述两项小 bug 后，直接开始推进第 2–8 章适配（不再受旧交接“先真机验收第一章”gate 阻塞）。【用户反馈；修复已通过桌面 JNI 确定性复现与回归，真机待测】

---

## 3. 修改与新增的全部文件（32 修改 + 9 新增）

指纹清单见 [`reports/P25-source-sha256.json`](reports/P25-source-sha256.json)（共 `123` 条 = P2.4 的 `114` 条 + 新增 `9` 条；相对 P2.4 修改 `32` 个，删除 `0` 个；绑定最终 `apk_sha256 = 13b06eb777e9aa442c5bb139a167db2276c73ed728f680e695282c17a873f39f`）。【自动化确定性检查通过】

### 3.1 修改文件（32 个）

| 路径（相对 `higu-runtime/`） | SHA-256（前 12 位）P2.4 → P2.5 | 作用与关键行号 | 影响范围 |
|---|---|---|---|
| `android/AndroidManifest.xml` | `7cb1d2b43987 → 0196d859ca69` | `versionCode="5"`、`versionName="0.2.5-p25"`，保持包名、API 26/35、零权限 | 全部 8 章 / APK |
| `android/java/org/higurashi/aplus/lab/Bridge.java` | `a937044ab6be → c744812b0d52` | 966 行。保留兼容 5 参 `native long open(...)`（`L46`）及 4 参构造委托；新增 `suspendGame()`（`L711`）、`volatile long packedPosition`（`L307`）、有界 `missingImages` LRU（`L739`）；**`lip-diag` 关键修复**：定义 `IMAGE_CACHE_BYTES = 40 * 1024 * 1024`（`L730`），令 `visible`（在屏固定）与 `cache`（40 MiB 离屏 LRU，`L736`）互斥所有权（`image()` 用 `cache.remove(uri)` 晋升 `L821`，`images()` 换出时回填 `cache` `L888`）；隔离 `saves/ep0X/<dataId>/`；`art`/`background` 变更时清理 `missingImages` | 全部 8 章 |
| `android/java/org/higurashi/aplus/lab/FrameControls.java` | `4c5b25b91d25 → 7566c1561aa1` | 199 行。以 `Map<Integer, Pointer> active`（`L37`）追踪活跃指针集合；`syncHold()` 由 `accepting && !busy && !dragClaimed && active.size() >= 3` 推导，附 `holdEpoch`（`L42, L104`）；新增 `suspendSurface()`（保留 `active` 集合并同步 hold），`cancel()`/`reset()`（`L128, L158`）彻底清空 | 全部 8 章 |
| `android/java/org/higurashi/aplus/lab/MainActivity.java` | `ece3e2757eac → 0444129d142b` | 1,789 行。三指跨场景状态恢复与生命周期清理（`clearSession` `L139`、`onPause` `L1402`、`onWindowFocusChanged` `L1427`、`onSizeChanged` `L1565`）；`hasHoldToRelease()`（`L423`）与 `releaseHoldIfDisallowed()`（`L470-472`）防止无 hold 时误投递队首 `WORK`；`refusedHoldEpoch`/`refusedHoldState`/`holdStateKey()`（`L72, L143, L337-349, L426`）与 `postEngageHold()`（`L430`）防止持续拒跳过时每帧自旋；Ep01–08 目录提示与章节启动、Ep01 门控“诊断”按钮（`L180`）、`chapterUi`（`L839`, 含 `arg=1` 碎片菜单 5 按钮）、`fragmentsUi`（`L1074, L1100`, 8/页分页与徽标）、`chapterJumpUi` 显示 Ep04 块标题、诊断字段（`L1461-1470`） | 全部 8 章 |
| `android/java/org/higurashi/aplus/lab/ScenePainter.java` | `910d5a688e07 → 7d1ee115e554` | 1,119 行。九宫格位图缓存 `nineSliceCache`（`L43`，上限 24 条/2 MiB/单张 512 KiB）、`clearNineSliceCache()`（`L226-227` 同步置空 `nineSliceProbe.bitmap`）、按夹紧后 `renderScale` 计算 `scaleKey`（`L258-261`）；缓存 `tipTitles`（`L37`）与不可变 `tipPaints`（`L42, L952`）；`case TITLE` 支持 `chapterTitle` 2 行回退（`L445-449`，缺省“鬼隐篇”） | 全部 8 章 |
| `android/java/org/higurashi/aplus/lab/TreeData.java` | `d08bfb5e5334 → 69f9db7a8ee5` | 550 行。按 `HigurashiEp01_Data`–`HigurashiEp08_Data` 大小写不敏感识别（`L49, L60`）；校核 `DLL`、`tipsFile` 与 `auxFiles` SHA-256（`L86, L139`）；按 `profile.useChineseDir` 选目录（`L223`，Ep08 为 `false` 且忽略 `.bak`）；Ep01 钉死 `DataProfile.scripts()`，Ep02–08 规范 `canonicalDataId()` 校验全部 639 脚本（`L121`）；维持惰性 `resolve()`；保持 Ep01 `uiAtlasCacheDirectory()` 为 `ep01-ui-atlas-v2`（`L218`） | 全部 8 章 |
| `android/java/org/higurashi/aplus/lab/UiAtlas.java` | `43429a6b9c30 → b9094528ca89` | 171 行。`chapter != 1` 时直接返回 `UiAtlas.EMPTY`，不打开 `sharedassets0.assets`（`L36`） | Ep02–08 回退；Ep01 原逻辑不变 |
| `android/jni/bridge.cpp` | `bd7faf2af0af → d95b13bedb13` | 583 行。有界 `LruMap<std::string> mediaCache{8192}`（`L29-36, L71`）；基于 `configChanged`（`L333, L520`）与 `lastSettled`（`L346`）的静默帧去重；5 参 `open(..., chapter)` 校验 `chapterProfileFor(chapter)`（`L545`）与 `dataId` 匹配；导出 `chapterTitle`（`L439`）、`fragments`（`L361`）及可选 `messageColor`/`windowBg`/`activeFragment`（仅激活时导出，Ep01 输出不变） | 全部 8 章 |
| `runtime/mg/src/assets.h` / `assets.cpp` | `a778bd01a397 → 75470f974d2a` / `92361de8ae7b → 8360eae5586a` | 76 / 172 行。目录项缓存与资源查找优化（`assets.cpp:L17`），减少重复大小写扫描与文件枚举 | 全部 8 章 |
| `runtime/mg/src/commands.cpp` | `092f8de307bd → 3fcb783f8b29` | 415 行。补齐全部 16 个缺失指令（详见 §6.2；如 `L78 JumpScriptSection`、`L145` 四空操作、`L178 FragmentListScreen`、`L179 DrawFragment`、`L272 ChangeBustshot`）；`SetGlobalFlag("GFlag_GameClear", ...)` 立即刷盘；`FadeOutBGM(1000)` 告警一次并安全忽略 | 全部 8 章 |
| `runtime/mg/src/game.h` / `game.cpp` | `0ad8bb24f08a → e0d6ad45aefe` / `13d71415f53d → 7ef4dbf88bed` | 394 / 1,531 行。新增 `Fragment`、`FragmentBadge`、`MessageColor`、`ActiveFragmentEffect`、`UiRequest::Fragments`（`game.h:L41, L62-80`）；解除 `kEp01DataId` 硬编码，保留 `chapter==0` 兼容默认，Ep01–08 统一启用 `slowSkipDelay`/`carryVoiceCut`/`voiceSlotProtection`；支持 `TipsMode::Range`（`game.cpp:L776`）、`pageCountForItems`、`Ep04 chapterjump.json`、`Ep08` 碎片状态机与徽标（`L621, L859, L903`）、`shiftSection()`（`L1123`）、`returnFromScript()`、`warnOnce()`、`randomInt()`/`seedRandom()`；`canStartSkipping()`（`L403-420`） | 全部 8 章 |
| `runtime/mg/src/json.cpp` | `1326806a144a → 956c99bac6fe` | 202 行。JSON 序列化/解析路径微优化（减少小分配与转义开销） | 全部 8 章 |
| `runtime/mg/src/memory.h` / `memory.cpp` | `b970a3d1b933 → f668b8e1d0d1` / `e97cde04409d → 3460a58c10b0` | 81 / 207 行。严格行解析器 `Flags::parseFlagTableText()`（`memory.cpp:L75`）、原子加载 `Flags::loadFlagTables()`（`L131-146`）、只读 `peekLocal()`/`peekGlobal()`（`memory.h:L28`），支撑 Ep08 `localflags.txt`/`globalflags.txt` 与 B 代标志 ID | 全部 8 章（Ep08 核心） |
| `runtime/mg/src/save.cpp` | `c751a8c7e079 → acc26c09cd56` | 506 行。`global.json` 脏标志门控写盘（干净时跳过重写）；可选 v2 快照字段 `messageColor`（`L182-186`）、`windowBg`、`fragment`（`L191-194`），仅激活时写出（Ep01 存档字节不变） | 全部 8 章 |
| `runtime/mg/tests/CMakeLists.txt` | `7f08d7967649 → 52e4cb64ba71` | 编入 `chapter_profile.cpp` 到 `mgcore`，注册 `p25_perf_core` 与 `p25_chapters_core` | 测试构建 |
| `tests/Bridge.java` | `d3652d33efa3 → 6dc8f02b8f23` | 适配 5 参 `open(..., chapter)`（保留 Ep01 8 项 PASS 断言） | Ep01 JNI 测试 |
| `tests/Controls.java` | `b8f6a6437b4f → 8709ac140c26` | 扩充 `FrameControls` 跨场景三指/取消/失焦回归 | 手势单测 |
| `tests/P24BenchStubs.py` | `807c15e0ba9c → 78533ab13813` | 适配基准测试桩（`UiAtlas`/Canvas/Bridge 计量钩子） | 性能基准 |
| `tests/P24UiCanvas.java` | `31e4afc12d01 → fc0b94ffd7c6` | 适配 UI 预览 Canvas 替身计量/绘制接口 | UI 预览/基准 |
| `tests/P24UiGraphics.py` | `572ed5e93478 → 3537a383903f` | 适配 `P24UiGraphics` 替身桩 | UI 预览/基准 |
| `tests/playback.cpp` | `7681e962a2c5 → d367156572a4` | 扩充 playback 断言至 70 项 | 原生核心测试 |
| `tests/probe.cpp` | `af7a6b3988ca → 492be4c69851` | 逐字节保留 `argc==8` Ep01 路径；新增 `--chapter`/`--mode` 支持 `chapter-full`/`save`/`load`/`script`/`tips`/`fragments` 及槽 14 归因、`opHit` 统计 | Ep01–08 探测 |
| `tests/return_title_host.py` | `08a6a5681a34 → cb160f90dcee` | 适配 `ChapterRegistry`/`chapter_profile.cpp` 与 5 参 `open` | 返回标题专项 |
| `tests/storage_host.py` | `99f756313a94 → 5d9b3ac2962e` | 适配 `TreeData.profile()` 与 `ChapterRegistry` | SAF 模拟测试 |
| `tests/test_p24_packaging.py` | `1087e7ad0151 → c489bd66c7d8` | 契约升至 P2.5（`5 / 0.2.5-p25`、11 类、`chapter_profile.cpp`，拒绝 P2.3/P2.4/6）；`VerifyPlayTests` 仍钉死 Ep01 `P24-play.json` | Python 打包单测 |
| `tests/ui_atlas_host.py` | `70b3dd2e3a4e → 524f4f71f1ae` | 适配 `ChapterRegistry` 与 `TreeData.profile()` | 图集回归 |
| `tests/ui_preview_host.py` | `1dfbd8457f3b → 42803bf7b2a5` | `kEp01TipTitles` 改读 `chapter_profile.cpp`；编译名单加 `ChapterRegistry.java`（1,468 断言不变） | 三比例 UI 预览 |
| `tools/sample.py` | `0bdf19dd4e91 → 5569269b7801` | `srcs` 加入 `chapter_profile`（13 个 C++ 文件）；`JAVA_CLASSES` 加入 `ChapterRegistry`（11 类）；输出目标改为 `build/p25/higu-debug.apk` 与 `reports/P25-signed.md` | APK 构建签名 |
| `tools/verify_apk.py` | `057a3a763f10 → dd069aa8c2ad` | 校验 `versionCode='5' versionName='0.2.5-p25'`、11 个 DEX 类、`p25-dex-` 临时目录、`# P2.5 签后 APK 离线验收` | 签后离线验包 |

### 3.2 新增文件（9 个）

| 路径（相对 `higu-runtime/`） | SHA-256（前 12 位） | 作用 | 影响范围 |
|---|---|---|---|
| `android/java/org/higurashi/aplus/lab/ChapterRegistry.java` | `dd4891b28445` | 175 行。Ep01–08 只读注册表（Ep01 直接委托 `DataProfile`），集中管理 `DLL`/`ID`/`tipsFile`/`auxFiles`/`tipsMode`/`useChineseDir`/`expectedMgCount`/`castReviewScript`/`tipsBgm`/`titleArt`/`atlasCacheDir`/`saveRoot()` | 全部 8 章 |
| `runtime/mg/src/chapter_profile.h` | `bae066c06630` | `TipsMode`、`ChapterProfile` 与查询接口声明 | 全部 8 章 |
| `runtime/mg/src/chapter_profile.cpp` | `45d51ab53ef7` | 101 行。Ep01–08 `ChapterProfile` 数据表、`kEp01ChapterBlocks`（16，含 `L5`）与 `kEp01TipTitles`（20，含 `L10`）、`chapterProfileFor()`（`L89`） | 全部 8 章 |
| `tests/P25Bench.java` | `8290024eeefa` | 25 场景桌面基准驱动（含 `save_globals_clean/dirty`、`typing_hold100/250`、`lip_active`、UI 开闭/切页） | 性能基准 |
| `tests/p25_bench.py` | `d53904b3ecd3` | ABBA/BAAB（`--order both`）基准编排与统计汇总脚本 | 性能基准 |
| `tests/force_hold_host.py` | `98bc37335f82` | 真实 Ep01 JNI 三指跨场景持续加速 9 类场景自动化夹具（134 项检查） | 三指回归 |
| `tests/p25_chapters_core.cpp` | `7f2f95bec4d5` | 150 项多章原生核心单元测试（表解析原子性、Range Tips、16 指令、Ep08 碎片状态机、跨章存档拒载等） | Ep01–08 核心测试 |
| `tests/p25_perf_core.cpp` | `105a5cd8fb5b` | 62 项性能核心单元测试（脏检查、配置去重、LRU 边界等） | 性能核心测试 |
| `tests/verify_chapters.py` | `eceb94b74222` | 只读 Ep02–08 完整性、跨进程存读档、全章通跑、特征检查及 `--verify-ep01` 回归器 | Ep01–08 验收 |

---

## 4. 性能证据（主机微基准与边界说明）

### 4.1 主机环境与测试口径

- **主机**：Microsoft Windows 11 专业版 `10.0.26100`（`Windows-11-10.0.26100-SP0`），`Intel(R) Core(TM) i5-14600KF`（20 逻辑核），内存 `33,380,420 KB`（约 32 GiB），OpenJDK Temurin `21.0.12+8` 64-bit，Python `3.12.10`。
- **基准参数**（`ab-verify-r3` 与 `lip-diag` 相同）：`order=both`，调度 `['baseline','current','current','baseline','current','baseline','baseline','current']`（ABBA + BAAB 共 8 次），`stage=2400x1080@3`，`stepMs=16`，`rounds=3`，`warmup=60`，`frames=240`（每常规情景 `n=2,880` 帧），`decode=true`，`uiRounds=2`，`uiCycles=12`，`uiSteady=12`（每 UI 情景 `96` 次打开循环），`atlasLoads=3`，`audioPrepareMs=0`。
- **边界限制**：桌面 HotSpot JVM + Java2D/Canvas 替身 + 模拟 JNI 音频桩，**不是 Android ART、不是真实 `MediaPlayer`/SAF Binder、不是 GPU 合成帧耗时，也不能直接等同于手机 FPS**。【判断/推断】

### 4.2 全量 25 场景 ABBA/BAAB 对照（`ab-verify-r3`，修复 `lip_active` 前）

原始文件：[`build/p25-checks/ab-verify-r3/summary.md`](build/p25-checks/ab-verify-r3/summary.md) 与 `result.json`（`p25-bench-20261226-132840-e07ccd`）。图集两侧均加载（`images=234`）：P2.4 cold `[120.3, 205.4, 190.6]` ms / warm `[79.9, 79.0, 78.7]` ms；P2.5 cold `[121.3, 205.5, 191.8]` ms / warm `[79.3, 78.5, 76.9]` ms。【自动化确定性检查通过】

| Scenario | P2.4 p50/p95/max (us) | P2.5 p50/p95/max (us) | Δp50 | >8.3/>16.7/>33ms (B→C) | GC cnt/ms (B→C) | allocW p50 (B→C) | allocD p50 (B→C) | dc/draw (B→C) | jsonGets/f (B→C) |
|---|---|---|---:|---|---|---|---|---|---|
| `reading_static` | 0.0/0.0/0.0 | 0.0/0.0/0.0 | n/a | 0/0/0→0/0/0 | 0/0→0/0 | 0→0 | 0→0 | -→- | 0.0→0.0 |
| `typing_isolated` | 17.1/37.8/1406.4 | 17.4/47.1/316.4 | +1.8% | 0/0/0→0/0/0 | 7/12→7/12 | 21264→21232 | 1600→704 | 45.1→45.1 | 222.0→148.5 |
| `reading` | 16.0/52.4/2213.2 | 15.7/47.8/1598.7 | -1.9% | 0/0/0→0/0/0 | 0/0→0/0 | 20896→20856 | 1576→680 | 44.2→44.6 | 77.7→62.4 |
| `reading_hold100` | 15.5/36.6/1339.6 | 15.4/46.6/3384.4 | -0.6% | 0/0/0→0/0/0 | 0/0→0/0 | 20888→20840 | 1032→680 | 44.2→44.6 | 64.2→51.4 |
| `reading_hold250` | 15.3/25.5/1479.8 | 15.0/44.1/2905.7 | -2.0% | 0/0/0→0/0/0 | 0/0→0/0 | 20856→10480 | 888→324 | 44.3→44.6 | 52.3→42.1 |
| `typing_hold100` | 0.0/0.0/74.7 | 0.0/0.0/88.7 | n/a | 0/0/0→0/0/0 | 0/0→0/0 | 0→0 | 0→0 | 43.5→45.0 | 7.9→7.2 |
| `typing_hold250` | 0.0/19.9/137.8 | 0.0/20.1/135.4 | n/a | 0/0/0→0/0/0 | 0/0→0/0 | 0→0 | 0→0 | 50.4→51.1 | 11.5→10.3 |
| `pan` | 33.2/43.9/326.5 | 34.1/89.3/415.7 | +2.7% | 0/0/0→0/0/0 | 0/0→0/0 | 34632→34632 | 720→720 | 43.0→43.0 | 63.1→45.1 |
| `lip_static` | 0.6/1.6/110.2 | 0.6/3.5/85.7 | +0.0% | 0/0/0→0/0/0 | 0/0→0/0 | 72→72 | 0→0 | -→- | 19.0→19.5 |
| **`lip_active`（捕获首败退化）** | **0.8/27673.3/140702.8** | **11.3/70124.3/1863659.6** | **+1235.3%** | **463/463/14→924/924/255** | **59/43→126/114** | 72→72 | 0→0 | 52.0→52.0 | 49.5→43.9 |
| `transition_mask` | 16.4/39.9/271.3 | 16.9/71.8/5654.1 | +3.0% | 0/0/0→0/0/0 | 0/0→0/0 | 18072→18072 | 496→496 | 22.9→22.9 | 65.0→47.0 |
| `ui_title` | 3.0/15.7/126.8 | 3.2/15.7/108.1 | +6.7% | 0/0/0→0/0/0 | 0/0→0/0 | 0→0 | 2784→1664 | 86.0→86.0 | -→- |
| `ui_menu` | 3.5/9.9/187.1 | 4.9/14.6/362.6 | +40.0% | 0/0/0→0/0/0 | 0/0→0/0 | 0→0 | 3824→2704 | 149.0→141.0 | -→- |
| `ui_config` | 3.1/7.4/53.3 | 4.3/10.4/78.8 | +38.7% | 0/0/0→0/0/0 | 0/0→0/0 | 0→0 | 464→464 | 188.0→84.0 | -→- |
| `ui_config_tabs` | 1.4/3.2/165.0 | 4.2/17.0/347.4 | +200.0% | 0/0/0→0/0/0 | 0/0→0/0 | 0→0 | 464→464 | 190.5→82.5 | -→- |
| `ui_slots` | 2.0/5.4/106.5 | 2.2/9.3/74.8 | +10.0% | 0/0/0→0/0/0 | 0/0→0/0 | 0→0 | 2456→1136 | 140.0→140.0 | -→- |
| `ui_slots_populated` | 2.2/3.6/33.2 | 2.0/5.5/302.7 | -9.1% | 0/0/0→0/0/0 | 0/0→0/0 | 0→0 | 2456→1136 | 160.0→160.0 | -→- |
| `ui_history` | 2.5/4.1/60.9 | 2.4/5.8/112.8 | -4.0% | 0/0/0→0/0/0 | 0/0→0/0 | 0→0 | 1412→1440 | 82.0→82.0 | -→- |
| `ui_history_300` | 1.2/1.9/63.6 | 1.2/3.1/33.4 | +0.0% | 0/0/0→0/0/0 | 0/0→0/0 | 0→0 | 1464→1464 | 115.8→91.8 | -→- |
| `ui_extras` | 0.5/0.7/18.8 | 0.5/1.2/34.9 | +0.0% | 0/0/0→0/0/0 | 3/2→5/6 | 0→0 | 384→408 | 66.0→34.0 | -→- |
| `ui_tips` | 1.8/5.9/49.6 | 2.0/8.4/58.2 | +11.1% | 0/0/0→0/0/0 | 3/3→8/7 | 0→0 | 1504→1528 | 124.0→116.0 | -→- |
| `ui_tips_page` | 1.4/3.9/100.0 | 1.6/4.1/32.3 | +14.3% | 0/0/0→0/0/0 | 4/3→8/7 | 0→0 | 1504→1504 | 126.2→116.2 | -→- |
| `save_globals_clean` `[fw:12/12→0/12]` | 930.9/1113.3/1174.6 | 9.2/13.6/16.2 | -99.0% | 0/0/0→0/0/0 | 0/0→0/0 | 0→0 | 0→0 | -→- | -→- |
| `save_globals_dirty` `[fw:12/12→12/12]` | 827.2/1119.5/1251.7 | 1028.8/1227.9/1296.5 | +24.4% | 0/0/0→0/0/0 | 0/0→0/0 | 0→0 | 0→0 | -→- | -→- |
| `audio_concurrency` | 15.5/42.8/1533.3 | 14.9/34.5/1501.9 | -3.9% | 0/0/0→0/0/0 | 0/0→0/0 | 20864→20856 | 1496→600 | 44.2→44.6 | 77.7→62.4 |

> 说明：上表 `summary.md` 为 `ab-verify-r3` 的原样汇总；`transition_mask` `5.65 ms`、`reading_hold100/250` `2.9–3.4 ms` 与 `lip_active` `1.86 s` 单点尖峰均出现在第 5 轮主机瞬态 CPU 争用时段（同轮 `lip_static` 等无 GC 场景同步抬升）。`ui_config` / `ui_config_tabs` 在替身 Canvas 下 p50 略高 `1.2–2.8 µs` 属 `LinkedHashMap.get` 与空操作 `counts[10]++` 之间的替身权衡，真实位图拷贝次数由 `131 → 27`（`-79.4%`）。【判断/推断 + 独立诊断脚本复核】

### 4.3 `lip_active` 退化根因与 `lip-diag` 互斥所有权修复前后对比

- **精确根因**：P2.5-A 在 `Bridge.java` 的 `visible` 命中路径上调用了 `cache.get(uri)`，把在屏 `1920×1080` 图片（`8,294,400 B`/张）每帧刷新为 MRU，侵占了 40 MiB（`41,943,040 B`）`LruCache` 预算。
  - **`lip_active`（`onik_004 pc=43`）**：`windo_filter_adv` + `background/gr1`（约 `16.6 MB`）常占缓存后只余约 `25.3 MB`，仅够放 1 张 `2560×1440` 口型立绘（`14,745,600 B`/张；Ep01 含 695 张此尺寸立绘），导致 P2.4 的约 `50%` 未命中率（3 张口型合计 `44.2 MB > 41.9 MB`）恶化为 **`100%` 未命中（`77/77` 绘制反复解码）**，叠加 GC 飙升与长尾抖动。【独立复核（`LipDiag.java`）/自动化确定性检查通过】
  - **`ui_extras` / `ui_tips` / `ui_tips_page`**：`TITLE` 中将 `windo_filter` 保持 MRU 挤出 `black.png`（`8.3 MB`），导致每次进入附加页多 1 次解码（约 `+392 KB` 分配），引发 GC 次数上升。
- **修复**：`Bridge.java`（`L730, L817-821, L888`）令 `visible`（在屏固定引用）与 `cache`（`40 MiB` 离屏 LRU）**所有权互斥**——`visible` 命中不再触碰 `cache`，`cache` 命中改为 `cache.remove(uri)` 晋升至 `visible`，新解码在屏图不再重复写入 `cache`，切走被替换的在屏图（`<= IMAGE_CACHE_BYTES`）才回填 `cache`。
- **修复后 ABBA/BAAB 实测**（`build/p25-checks/lip-diag/bench/p25-bench-20261226-175541-485f49/result.json`，耗时 7m40s 对比修复前 23m）：图集 `images=234`，P2.4 cold `[122.5, 213.8, 198.2]` ms / warm `[82.2, 81.7, 85.8]` ms；P2.5 cold `[128.9, 215.7, 500.6]` ms（第 3 次磁盘/OS 尖峰）/ warm `[83.5, 82.9, 80.4]` ms。【自动化确定性检查通过】

| 指标 / 场景 | P2.4 基线（`lip-diag` 同批） | P2.5 修复前（`ab-verify-r3`） | P2.5 修复后（`lip-diag`） |
|---|---|---|---|
| `lip_active` frameUs p50/p95/max | `1.4 / 28,737.0 / 235,622.0 µs` | `13.4 / 70,200.4 / 1,863,759.3 µs` | **`1.1 / 32.7 / 170.2 µs`**（`roundMedians` `1.05–1.25 µs`） |
| `lip_active` `>8.3/>16.7/>33 ms` | `467 / 467 / 25`（n=2,880） | `924 / 924 / 255` | **`0 / 0 / 0`**（n=2,880） |
| `lip_active` workerUs p50/p95/max | `50.2 / 29,304.3 / 235,579.8 µs` | `26,993.4 / 73,414.6 / 1,863,659.6 µs` | **`21.3 / 32.1 / 153.0 µs`**（native `12.7` / draw `1.7 µs`） |
| `lip_active` GC 次数/耗时 | `59 / 50 ms` | `126 / 114 ms` | **`0 / 0 ms`** |
| `lip_active` 解码/打开次数（`LipDiag` 独立探针） | `830 / 828`（`result.json` 未存该字段） | 约 `1,716 / 1,716`（探针估测） | **`0 / 0`**（探针） |
| `ui_extras` openAlloc / blits / GC / openCalls | `684,552 B / 39 / 4(4ms) / 66` | `1,072,784 B / 7 / 5(6ms) / 34` | **`686,872 B / 7 / 0(0ms) / 34`** |
| `ui_tips` openAlloc / blits / GC / openCalls | `738,160 B / 25 / 2(2ms) / 124` | `1,130,316 B / 17 / 8(7ms) / 116` | **`740,544 B / 17 / 4(3ms) / 116`** |
| `ui_tips_page` openAlloc / blits / GC / openCalls | `738,136 B / 25 / 4(4ms) / 124` | `1,130,296 B / 17 / 8(7ms) / 116` | **`740,520 B / 17 / 3(3ms) / 116`** |
| `ui_config` steadyDraw p50 / openBlits / openCalls | `3.80 µs / 131 / 188` | `4.3 µs / - / 84` | **`3.50 µs / 27 / 84`** |
| `ui_config_tabs` steadyDraw p50 / openBlits / openCalls | `2.10 µs / 131 / 188` | `4.2 µs / - / 82.5` | **`3.20 µs / 27 / 84`** |
| `save_globals_clean` frameUs p50/p95/max | `961.6 / 1,237.5 / 1,283.0 µs` | `9.2 / 13.6 / 16.2 µs` | **`14.3 / 22.0 / 23.3 µs`**（native `947.3 → 1.1 µs`） |
| `typing_isolated` frameUs p50 / allocD / jsonGets | `26.0 µs / 1,600 B / 222.0` | `17.4 µs (w) / 704 B / 148.5` | **`24.5 µs / 704 B / 148.5`**（GC `7/13 → 5/11 ms`） |
| `reading` frameUs p50 / allocD / jsonGets | `19.3 µs / 1,576 B / 77.7` | `15.7 µs (w) / 680 B / 62.4` | **`18.3 µs / 680 B / 62.4`**（GC `0/0 → 0/0 ms`） |
| `pan` frameUs p50 / allocD / jsonGets | `35.7 µs / 744 B / 63.1` | `34.1 µs (w) / 720 B / 45.1` | **`35.8 µs / 744 B / 45.1`**（GC `0/0 → 0/0 ms`） |
| `lip_static` frameUs p50/p95/max | `0.9 / 3.7 / 174.8 µs` | `0.6 / 3.5 / 85.7 µs` | **`0.9 / 3.6 / 90.5 µs`**（`0/0/0` 尾帧） |

> 注：以上 `ab-verify-r3` 中 `lip_active` 行的 `11.3 / 70124.3 / 1863659.6` 为 `summary.md` 汇总口径，`13.4 / 70200.4 / 1863759.3` 为 `lip-diag` 对照的 `frameUs` 原始口径；`lip-diag` 仅覆盖上述受影响与代表性 10+1 场景，未重跑全部 25 场景。
> **峰值内存诚实说明**：`visible` 与 `40 MiB`（`41,943,040 B`）离屏 `cache` 分离后，在屏位图不再挤占 LRU 预算，但也意味着两者**总占用可叠加至约 ~80 MB**（如 `lip_active` 下约 `39.6 MB` 在屏 + `29.5 MB` 离屏口型图，峰值上限接近 `visible + 40 MiB`；`TITLE↔EXTRAS` 约 `40–48 MB`）。目前尚未接入 `onTrimMemory()` 主动收缩或大图 `inSampleSize` 降采样，需在低内存真机上重点观察。【判断/推断；真机内存占用尚未验证】

---

## 5. 三指强制加速跨场景修复证据

### 5.1 精确根因与状态模型改动

- **根因**：P2.4 在切换场景、弹出过渡 UI、重绘/重建 `Interface`、`loaded=true` 或遇到越界触点时，清除了手势/按住状态或未从仍存活的活跃指针集合重新挂载 `FORCE_SKIP(1)`，导致三指未松却丢失强制加速（真实第一章 `onik_004 pc 12→468` 共丢 `30` 次）。
- **状态模型改动**：
  - `FrameControls.java`（`L37, L42, L95-113, L121-133`）：以 `Map<Integer, Pointer> active` 维护真实活跃触点，按 `accepting && !busy && !dragClaimed && active.size() >= 3` 推导并输出带递增 `holdEpoch` 的 `hold(true/false, epoch)`；`suspendSurface()` 不清 `active` 集合；`cancel()`/`reset()` 全量清零。
  - `MainActivity.java`：在 `tick()`（`L337-349`）、`postEngageHold()`（`L430`）、`updateInputGate()`（`L525`）中基于 `wantedHold` 重新挂载强制加速，与持久设置 `op=9`（已读快进）/`op=35`（快进未读）严格隔离；
    - **二次加固 1（修复 `ab-verify` 回归）**：新增 `hasHoldToRelease()`（`L423`）守护 `releaseHoldIfDisallowed()`（`L470-472`）及各调用点（`install`/`push`/`confirm`/`updateInputGate`），消除无活跃 hold 时误投递队首 `WORK` runnable（曾导致 `ui_preview_host.py` 的 `lipOnlyCadence` 失败）；
    - **二次加固 2（防自旋）**：新增 `refusedHoldEpoch` / `refusedHoldState` / `holdStateKey()`（`L72, L143, L337-349, L426`），原生拒绝 `FORCE_SKIP(1)` 时锁存 `(epoch, file:pc:page:ui:wait:input:canSkip)`，避免 `tick==true` 期间每帧重试自旋。

### 5.2 首败与最终对照及 9 类必测场景

- **P2.4 首败日志**：[`build/p25-checks/gesture/force-hold-first-fail.log`](build/p25-checks/gesture/force-hold-first-fail.log) → **`SUMMARY: 127 checks, 34 failures`**，`first-drop: i=91 file=onik_004 pc=468 page=3426 wait=4 canSkip=true input=true tick=true forced=false`，`ticks=121 pc 12->468 page 3317->3426 pageChanges=59 sceneChanges=20 transitions=30 droppedForced=30`。另有 `controls-first-fail.log`：`AssertionError:  vs +5 armed=false`。【自动化确定性检查通过（成功复现旧缺陷）】
- **P2.5 最终日志**：[`build/p25-checks/release/force-hold.log`](build/p25-checks/release/force-hold.log) → **`SUMMARY: 134 checks, 0 failures` / `PASS ForceHold all 9 scenarios`**，`ticks=121 pc 12->702 page 3317->3480 pageChanges=88 sceneChanges=31 transitions=1 droppedForced=0 active=3 forced=true`。【自动化确定性检查通过】

| 编号 | 必测场景（`tests/force_hold_host.py`） | P2.4 首败 | P2.5 最终 |
|---|---|---|---|
| S1 | 真实 Ep01 三指跨文本与场景切换 | 失败（`droppedForced=30`） | 通过（`droppedForced=0`） |
| S2 | 多次连续 `DrawScene`/`DrawSceneWithMask`/过渡 | 失败（与 S1 合计丢 30 次） | 通过（31 次换景，`droppedForced=0`） |
| S3 | `ui=0` 过渡、`SetValidityOfSkipping/Input(F→T)`、`ui=0→6→0`、`loaded=true`、越界指针、`S3e` 持续拒绝防自旋、`S3g` 无 hold 0 `WORK` | 失败（14 项断言失败） | 通过（0 失败） |
| S4 | `onSizeChanged`、菜单/确认窗/宿主菜单进出、忙指令恢复 | 失败（14 项断言失败） | 通过（0 失败） |
| S5 | 3→2 立即停止；跨 `page`/`ui.revision()` 变化 2→3 立即重开 | 失败（2 项断言失败） | 通过（0 失败） |
| S6 | `ACTION_CANCEL`、失焦、`onPause`、`clearSession`、`onDestroy` 全清零 | 通过 | 通过 |
| S7 | 1/2 指绝不触发强制加速；单击、双指右键、滑历史不变 | 通过 | 通过 |
| S8 | 与 `op=9`（`READ_SKIP`）/`op=35`（`SKIP_UNREAD`）严格分离 | 失败（3 项断言失败） | 通过（0 失败） |
| S9 | 连续过渡期间时间推进正确，不丢帧不误发单击（含 S1+S2+S9 联测） | 失败（见 S1） | 通过（0 失败） |

---

## 6. 第 1–8 章矩阵与共享引擎差异

### 6.1 第 1–8 章完整配置与实测等级矩阵

数据来源：[`build/p25-checks/chapter-constants.json`](build/p25-checks/chapter-constants.json)、[`build/p25-checks/wp3/chapters-report.json`](build/p25-checks/wp3/chapters-report.json)（Ep02–08 与 Ep01 回归）、[`reports/P25-ch1-play.json`](reports/P25-ch1-play.json)、`wp2/run_multi_smoke.py`（板帖 #54）。全部 8 章在 P2.5 ARM64 真机上均**【尚未验证】**。

| 章 | `dataDir` / 标题 | `dllSha256`（前 12 位） | `dataId`（前 12 位） | `mg` | `useZh` | `tipsFile` / `tipsMode` / `tipsCount` | `castReview` / `tipsBgm` | `titleArt` | `auxFiles` | 跨进程存读档 | 全章通跑（`unk=0, err=0`） | 未解析非空语音（源数据） | 告警 Ch9 / Fade1000 | 图集状态 | 真实达到等级 |
|---:|---|---|---|---:|---|---|---|---|---|---|---|---|---|---|---|
| 1 | `HigurashiEp01_Data` 鬼隐篇 | `39ff63420d53` | `334a56418617` | 82 | `true` | `tips.json` / `UnlockChapter` / 20 | `omake_01` / `msys14` | `cg/haikei.png` | 无 | 6 档各 `91/91` 相等 | 6 档 `clear`（`13862–13865` 文本、`4648–4651` 语音） | 0（各 1 空参） | 0 / 0 | 原版 `ep01-ui-atlas-v2` | **APK 离线验收**（含完整桌面 JNI/图集/三比例/返回/三指） |
| 2 | `HigurashiEp02_Data` 绵流篇 | `8948b6d49881` | `ef28552d3383` | 102 | `true` | `tips.json` / `UnlockChapter` / 24 | `omake_02` / `msys14` | `cg/background/jsa1.png` | 无 | `88/88` `equal=True`（`wata_001`） | `clear` 1.24s（40/102 脚本、14170 页、19053 文本、7912 语音） | 1（`org/ooishi1013)` 笔误） | 0 主线 / 1 回顾 | `UiAtlas.EMPTY` 主题回退 | **APK 离线验收 + 主机全章 + JNI 烟雾** |
| 3 | `HigurashiEp03_Data` 祟杀篇 | `2edcb0faf8c4` | `4a3485df44c2` | 83 | `true` | `tips.json` / `UnlockChapter` / 19 | `omake_03` / `msys14` | `cg/background/ho1.png` | 无 | `84/84` `equal=True`（`tata_001`） | `clear` 1.10s（39/83 脚本、14200 页、18063 文本、6627 语音） | 0 | 0 主线 / 2 回顾 | `UiAtlas.EMPTY` 主题回退 | **APK 离线验收 + 主机全章 + JNI 烟雾** |
| 4 | `HigurashiEp04_Data` 暇溃篇 | `3ad3b2b18fd2` | `09e39ead61d9` | 42 | `true` | `tips.json` / `UnlockChapter` / 14 | `omake_04` / `msys14` | `cg/background/js1.png` | `chapterjump.json`（10 块） | `88/88` `equal=True`（`hima_001`） | `clear` 0.51s（19/42 脚本、5554 页、7077 文本、2754 语音） | 0 | 0 / 0 | `UiAtlas.EMPTY` 主题回退 | **APK 离线验收 + 主机全章 + JNI 烟雾** |
| 5 | `HigurashiEp05_Data` 目明篇 | `f94c1be93c84` | `1615554b437f` | 103 | `true` | `tips.json` / `Range` / 23 | `staffroom` / `OMAKE2` | `cg/background/so2.png` | 无 | `80/80` `equal=True`（`_meak_001`） | `clear` 0.91s（55/103 脚本、13153 页、16744 文本、5817 语音） | 0 | 0 / 0 | `UiAtlas.EMPTY` 主题回退 | **APK 离线验收 + 主机全章 + JNI 烟雾** |
| 6 | `HigurashiEp06_Data` 罪灭篇 | `31cd2e060c40` | `aaa9ebb3c5fb` | 66 | `true` | `tips.json` / `Range` / 14 | `staffroom` / `OMAKE2` | `cg/g1_01_menu.png` | 无 | `103/103` `equal=True`（`_tsum_001`） | `clear` 2.03s（46/66 脚本、13860 页、18137 文本、6986 语音） | 261（源盘缺 `voice/org/`） | 0 / 0 | `UiAtlas.EMPTY` 主题回退 | **APK 离线验收 + 主机全章 + JNI 烟雾** |
| 7 | `HigurashiEp07_Data` 皆杀篇 | `098bbce3a81f` | `5762028170d9` | 63 | `true` | `tips.json` / `Range` / 13 | `staffroom` / `OMAKE2` | `cg/ji1_menu.png` | `StreamingAssets/Data/tips.txt` | `89/89` `equal=True`（`_mina_001`） | `clear` 1.39s（45/63 脚本、16673 页、22306 文本、10378 语音） | 7（`org/mobfF6046..52`） | 2 主线 / 1 `Fade1000` | `UiAtlas.EMPTY` 主题回退 | **APK 离线验收 + 主机全章 + JNI 烟雾** |
| 8 | `HigurashiEp08_Data` 祭囃篇 | `8a22dd1e89c5` | `fb6a1c16e0eb` | 98 | `false` | `StreamingAssets/Data/tips.txt` / `Range` / 1 | `staffroom` / `OMAKE2` | `cg/background/jt1.png` | `fragmentdata.txt`、`globalflags.txt`、`localflags.txt` | `78/78` `equal=True`（`_mats_001`） | `clear` 2.20s（87/98 脚本、20594 页、27025 文本、10059 语音） | 69（`_kakera*` 中文路径如 `vtk1_富竹1019`） | 0 / 0 | `UiAtlas.EMPTY` 主题回退 | **APK 离线验收 + 主机全章 + JNI 烟雾** |

完整 64 位 `dllSha256` / `dataId` 见 [`build/p25-checks/chapter-constants.json`](build/p25-checks/chapter-constants.json) 与 [`build/p25-checks/wp3/chapters-report.json`](build/p25-checks/wp3/chapters-report.json)。

### 6.2 共享引擎补齐的 16 个指令与章节特性说明

- **16 个新增指令（`runtime/mg/src/commands.cpp`）**：
  1. `ActivateScreenEffectForcedly`（空操作）
  2. `SetValidityOfLoading`（空操作）
  3. `Update`（空操作）
  4. `DrawSpriteFixedSize`（空操作）
  5. `DisplayWindow`（镜像 `DisableWindow` `dur(500)` + `waitActions()`）
  6. `SetColorOfMessage`
  7. `SetWindowBackground`
  8. `GetRandomNumber`（`[0, n)`，`n<=0` 告警并返回 0）
  9. `ChangeBustshot`（保持变换/优先级/居中 + 淡变 + `invalidateLip()`）
  10. `ShiftSection`（不改变调用栈与变量作用域的块内跳转）
  11. `JumpScriptSection`（含脏标志刷盘）
  12. `Return`（op 10，门控 `hasFragments || chapter >= 8` + 脏标志刷盘）
  13. `DrawFragment`（非阻塞状态记录）
  14. `StopFragment`（非阻塞状态清理）
  15. `FragmentViewChapterScreen`（`ChapterScreen arg=1`）
  16. `FragmentListScreen`（`UiRequest::Fragments`）
- **各章独有特性实测通过（`wp3/chapters-report.json`）**：Ep02 `GCensor` 0=`vm00`/2=`vm0x` 与 `minTipId=21`；Ep03 `GCensor` 分支与 `PlaySE(5)=1`；Ep04 2 处 `Select`（`&opening`/`&choicesdialog`）与 `chapterjump.json` `Day1..Day4` 全 10 块（JNI 均导出 `number`/`block`/`title`）；Ep05 `ChangeBustshot=3`、`DisplayWindow=2`、`SE0=288`、`TipsMode::Range`；Ep06 `GetRandomNumber(3)=[1]`、`SetColorOfMessage=54`、`SE0=1089`、`vCh8=1`；Ep07 `tips.json` 优先于 `Data/tips.txt`、`Draw/StopFragment=4/4`、`SE0=651`、`vCh8=18`；Ep08 52 碎片状态机（`vis51/52` 可见性规则、徽标 `0/1/2/3`、`ShiftSection=51`、`Return` op10=1、`kakera52 JumpScriptSection=1`、`GHighestChapter id=28`、`SE0=613`、`vCh8=4`），且跨章 `dataId` 与 `day4`（Ep02–08）均被拒绝。
- **已知非缺陷数据/边界告警**：
  - **源数据缺失语音**（非运行时 bug）：Ep02 `1`（`org/ooishi1013)` 笔误）、Ep06 `261`（源盘无 `voice/org/`，仅 `ps2`/`ps3`）、Ep07 `7`（`org/mobfF6046..52`）、Ep08 `69`（`_kakera*` 内含中文文件名）。
  - **Ep02/03/07 语音通道 9 与 Ep07 `FadeOutBGM(1000)`**：`audio.h` 保持 `kSlotCount=24` / `kVoiceChannelCount=9`，因此 Ep02 `omake_02`（1 次）、Ep03 `omake_03`（2 次）、Ep07 `_mina_013`（2 次）的 `ModPlayVoiceLS(9, ...)` 与 Ep07 `_mina_023_2` 的 `FadeOutBGM(1000)`（1 次）按契约单次告警并安全忽略，保住 `p23_voice_channel_boundary` 回归。
  - **Ep08 单独跑 `_kakera50`**：`chapter-script _kakera50` 因 `FragmentRead51=0` 走 EOF（`returnOp10=0`），而真实 Ep08 全章通跑在读完碎片 51 后重读碎片 50，正常触发 `Return` op 10 并通关至 `_mats_025`。
  - **Ep02–08 图集回退**：目前 `UiAtlas.java:L36` 对 `chapter != 1` 返回 `UiAtlas.EMPTY`，使用主题化中文界面回退，未提取原版 `sharedassets0.assets` + `.resS` 图集。

---

## 7. 第一章保护回归与最终验证

全部命令在最终实树（含 `lip-diag` `Bridge.java` 修复）执行，均 **exit 0**，日志位于 `higu-runtime/build/p25-checks/release/`。【自动化确定性检查通过】

| 套件 | 执行范围 / 结果 | exit | 日志路径 |
|---|---|---:|---|
| Python 契约与单测 (`unittest`) | `47/47 OK`（`0.304s`） | 0 | [`build/p25-checks/release/unittest.log`](build/p25-checks/release/unittest.log) |
| 原生 + 手势 + 六档 + 桌面 JNI (`tools/host.py`) | **CTest `12/12`**（`2.35s`，含 `audio 10`、`image_lookup 197`、`click_wait 39`、`playback 70`、`text_flow 68`、`unit 42`、`p23_core 339`、`p24_core 109`、`p25_perf_core 62`、`p25_chapters_core 150`、`p23_voice_channel_boundary 24`、`p23_save_new_process 31/20`）；`Controls.java` PASS；六档第一章各 `91` 条相等记录 + 通关回标题；`-Xcheck:jni` **8/8 PASS** | 0 | [`build/p25-checks/release/host.log`](build/p25-checks/release/host.log) |
| 模拟 Android 音频 (`media_host.py`) | 实测当前 `Bridge.java`（`c744812b0d52`）：`27` 通过、`0` 失败、`0` 跳过；断言 **`196/196`** | 0 | [`build/p25-checks/release/media.log`](build/p25-checks/release/media.log) |
| 模拟 SAF 存储 (`storage_host.py`) | `PASS TreeData`（82 MG、tips、不缓存 DLL、惰性查找、复用、异常保留旧数据） | 0 | [`build/p25-checks/release/storage.log`](build/p25-checks/release/storage.log) |
| 图集回归 (`ui_atlas_host.py`) | `PASS UiAtlas`（20+20 Tips、锁定卡、行序、不可 seek SAF、UIA1 隔离、UIA2 复用与降级） | 0 | [`build/p25-checks/release/ui-atlas.log`](build/p25-checks/release/ui-atlas.log) |
| 三比例 UI 预览 (`ui_preview_host.py`) | `16x9` / `20x9` / `4x3` 生产 Stage + Java2D，**`1,468` 断言**（新目录 `build/p24-ui-preview-vt6xovj8`；原 `uofaczmy` 未动） | 0 | [`build/p25-checks/release/ui-preview.log`](build/p25-checks/release/ui-preview.log) |
| 返回标题专项 (`return_title_host.py`) | **`PASS 466 checks, 436 native ticks`**，无需再点“隐藏对话框” | 0 | [`build/p25-checks/release/return-title.log`](build/p25-checks/release/return-title.log) |
| 三指跨场景持续 (`force_hold_host.py`) | **`SUMMARY: 134 checks, 0 failures`**，`PASS ForceHold all 9 scenarios` | 0 | [`build/p25-checks/release/force-hold.log`](build/p25-checks/release/force-hold.log) |
| 多章原生回归 (`verify_chapters.py`) | `wp3/chapters-report.json`（`48,425 B`；`runtime/mg/src/` 在其后 0 个文件变更）；`ep01Regression.byteMatchRollback=True`，Ep02–08 全部 `saveLoad.equal=True`、`fullPlay.rc=0` | 0 | [`build/p25-checks/wp3/chapters-report.json`](build/p25-checks/wp3/chapters-report.json) |
| 构建与签名 (`tools/sample.py`) | 产出 `build/p25/higu-debug.apk` 与 `reports/P25-signed.md`（javac 3 条选项警告 + 过时 API 提示） | 0 | [`build/p25-checks/release/sample.log`](build/p25-checks/release/sample.log) |
| 签后离线验收 (`tools/verify_apk.py --check-only`) | 身份/证书/v2+v3/7 入口/11 DEX/4×16 KiB/4 导出/ZIP CRC 全过 | 0 | [`build/p25-checks/release/verify-apk.log`](build/p25-checks/release/verify-apk.log) |
| 指纹与历史完整性 | 生成 `P25-source-sha256.json`（123 键），核验 P2.4/P2.3/P2.2 APK 与两份回退副本 0 错配 | 0 | [`build/p25-checks/release/integrity.log`](build/p25-checks/release/integrity.log) |

- **六档哈希一致**：[`reports/P25-ch1-play.json`](reports/P25-ch1-play.json)（`24,674 B`）与 [`reports/P24-play.json`](reports/P24-play.json)（`24,674 B`）及 `build/rollback-p24-d2cfe15d/reports/P24-play.json` SHA-256 逐字节相等，均为 `a66d3fb4fa9272f397754ce01a609cb4e6fdbe5dc95835d3c43f52ab066a4da5`。
- **历史包与回退副本完整性**（`integrity.log`）：
  - `build/p24/higu-debug.apk`：`1,704,409 B`，`d2cfe15d38ebb01dcf1b7077a248b9f534162ee255a6bd5b3ee2ef035760fb4d`（OK）
  - `build/p23/higu-debug.apk`：`1,663,449 B`，`ec232638c6c729fe9669bc81b42bf0c54eb618e9a4c1c849439735de70e6f485`（OK）
  - `build/sample/higu-debug.apk`：`1,540,569 B`，`826c70d7b30ef6dff5db45e3b36bb74adb69a9d55c23b2f313c9b16353c2df5f`（OK）
  - `build/rollback-p23-ec232638/`：`101/101`，0 mismatches
  - `build/rollback-p24-d2cfe15d/`：`119/119`，0 mismatches
  - `reports/P24-signed.md`（`3,129 B`）、`reports/P24-source-sha256.json`（`11,558 B`）亦与回退副本逐字节一致。

---

## 8. 最终 APK 身份与签后核验

来源：[`reports/P25-signed.md`](reports/P25-signed.md) 与 [`build/p25-checks/release/verify-apk.log`](build/p25-checks/release/verify-apk.log)。【自动化确定性检查通过（离线签后验收）；未安装，真机待测】

- **路径**：[`build/p25/higu-debug.apk`](build/p25/higu-debug.apk)
- **大小**：`1,794,521` 字节（解压后报告字节 `1,903,652`）
- **SHA-256**：`13b06eb777e9aa442c5bb139a167db2276c73ed728f680e695282c17a873f39f`
- **身份**：`package='org.higurashi.aplus.lab'`、`versionCode='5'`、`versionName='0.2.5-p25'`、`label='寒蝉 A+ · 鬼隐测试'`、`launchable-activity='org.higurashi.aplus.lab.MainActivity'`
- **ABI / SDK**：`arm64-v8a`，`minSdkVersion='26'`，`targetSdkVersion='35'`，`compileSdkVersion='35'`，无额外权限声明
- **签名证书**：单一签名者，`DN: CN=Higu Aplus Local Debug`，RSA `3072-bit`，SHA-256 `bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`（与 P2.2/P2.3/P2.4 一致）；v1=`false`、**v2=`true`**、**v3=`true`**
- **入口白名单（7 项，5 DEFLATED / 2 STORED）**：`AndroidManifest.xml`（`2,176 B`）、`resources.arsc`（`40 B`）、`lib/arm64-v8a/libhigu.so`（`1,650,896 B`）、`classes.dex`（`248,112 B`）、`META-INF/HIGU-LAB.SF`（`508 B`）、`META-INF/HIGU-LAB.RSA`（`1,539 B`）、`META-INF/MANIFEST.MF`（`381 B`）
- **DEX 类（11 个）**：`Bridge`、`ChapterRegistry`、`DataProfile`、`FrameControls`、`GameUiState`、`MainActivity`、`ScenePainter`、`TreeData`、`UiAtlas`、`UiAtlasData`、`VoiceEnvelope`
- **ELF 16 KiB 对齐**：4 个 ARM64 `PT_LOAD` 均为 `[16384, 16384, 16384, 16384]`
- **JNI `.dynsym` 动态导出（4 个）**：`open`、`frame`、`renderFrame`、`close`
- **ZIP CRC**：全部 payload CRC 匹配，`No findings in the selected APK checks`

---

## 9. 设备未覆盖项与详细手机复测步骤

当前开发机**无可用 ADB / Android 真机 / 模拟器**，以下项目均属**【尚未验证】**：真实触控/多指手势与 OLED/高刷刷新节奏、真实 SAF/OEM `MediaPlayer`/`MediaCodec`、音频焦点与耳机拔出、真实口型同步与音画延迟、Activity 重建与影片中断恢复、低内存/后台回收表现、Ep02–08 实机画面与操作、真实 FPS 与功耗/内存曲线。

### 手机复测步骤

1. **覆盖升级（勿卸载、勿清数据）**：核对 SHA-256 为 `13b06eb7…f39f` 后直接覆盖安装：`adb install -r higu-runtime/build/p25/higu-debug.apk`。因包名与证书一致且 `versionCode` 由 `4 → 5`，可直接保留已有存档、全局已读与设置。注意 Android 通常禁止直接覆盖降级回 `versionCode 4`。
2. **授权第 1–8 章目录**：在首页依次测试授权 `HigurashiEp01_Data`–`HigurashiEp08_Data`（注意 Ep01 需保留 `sharedassets0.assets` 并建议预留 ≥130 MiB 缓存空间；Ep02–08 暂以主题化回退 UI 启动）。核对各章独立隔离存档（`saves/ep0X/<dataId>/`）互不串档。
3. **验证三指强制加速跨场景**：
   - 保持三指按住，穿过普通阅读、多次 `DrawScene`/`DrawSceneWithMask` 转场、对话框显隐与菜单返回，确认持续保持强制加速且不需重新按下；
   - 三指抬起 1 根变 2 指，确认立即停止；跨页再补第 3 指，确认立即重新开启；
   - 按住中锁屏/切后台/触发系统手势取消，确认回到前台不会卡成永久加速；
   - 分别开关菜单“快进已读/未读”，确认不干扰三指临时 hold；同时抽检单击推进、双指右键与滑历史。
4. **验证口型、语音与翻页**：在 `onik_004 pc=43` 等多人/频繁口型片段观察是否顺滑无明显卡顿；测试“翻页截断语音”开/关两态（跨无声旁白续播、跨槽接替、首击补字不误切、同批多角色并行）；抽检 Ep02–08 声音与字幕切换。
5. **验证 Ep08 碎片菜单**：在祭囃篇推进至 `ChapterScreen(arg=1)`，确认 5 个按钮（碎片列表/查看提示/新提示/存档读档/继续），翻页查看 8/页列表与徽标（`未阅`/`已阅`/`破损`/`可修复`）及返回流程。
6. **记录宿主诊断字段**：遇顿挫或卡住时，点角落“≡ → 运行诊断”，抄录机型、Android 版本、`script / pc / page / wait / ui`、`stage=(x, y) w×h · Hz`、`draw intervals / slow / max`、`worker latest/max · queue/UI · input guards · movie completions`，并记录当时触摸与开关状态。
7. **真机性能采样命令（连接 ADB 后执行）**：
   - 帧耗时分布：`adb shell dumpsys gfxinfo org.higurashi.aplus.lab reset`，按复测剧本运行 60–120 s 后执行 `adb shell dumpsys gfxinfo org.higurashi.aplus.lab framestats`；
   - 内存峰值（重点观察 `visible + 40 MiB cache` 约 ~80 MB 上限）：`adb shell dumpsys meminfo org.higurashi.aplus.lab`（分别在 `TITLE`、`lip_active`、连续切景、Ep01 `EXTRAS↔TIPS` 后采集）；
   - 若仍存在可复现偶发顿挫，使用 `adb shell perfetto`（开启 `gfx`/`view`/`am`/`sched`/`binder_driver`）抓 15–30 s trace 对照 GC、SAF Binder 与主线程 `decodeStream`。

---

## 10. 历史首败与风险留存

以下首败日志与历史证据**全部原样保留**，未清理、未覆盖：

1. **P2.4 三指首败**：[`build/p25-checks/gesture/force-hold-first-fail.log`](build/p25-checks/gesture/force-hold-first-fail.log)（`127 checks, 34 failures, droppedForced=30`）与 `controls-first-fail.log`（`AssertionError:  vs +5 armed=false`）。
2. **`ab-verify` `releaseHoldIfDisallowed()` 误投递 `WORK` 回归**：[`build/p25-checks/ab-verify/g-ui-preview.log`](build/p25-checks/ab-verify/g-ui-preview.log)（`P24UiPreview.lipOnlyCadence` 断言失败），已在 `MainActivity.java:L423, L470-472` 修复并由 `S3g` 守护。
3. **`P25Bench.java` 3 处夹具首败**：`ab-verify` 基线 `--smoke` 中 22/25 通过、3 项因夹具问题失败——`save_globals_clean`/`save_globals_dirty` 误用 `step(10, 0)` 读 `{}` 的 `"layers"`（改调原生 `frame(ptr,10,0)` / `suspendGame()`），`typing_hold250` 限制 `onik_000` 未命中（放宽至 `onik_001`）。日志见 `build/p25-checks/ab-verify/bench.log`。
4. **`ab-verify-r3` 捕获 `lip_active` 退化首败**：[`build/p25-checks/ab-verify-r3/summary.md`](build/p25-checks/ab-verify-r3/summary.md)（`lip_active` p95 `27.7 → 70.1 ms`、`>16.7ms 463 → 924`、`GC 59/43 → 126/114 ms`）及 `ui_extras`/`ui_tips*` 额外 GC；已在 `Bridge.java` 改为互斥所有权并由 `lip-diag` 复测通过。
5. **真实源数据未解析语音**：Ep02（1）、Ep06（261）、Ep07（7）、Ep08（69），详见 §6.2；属本地 PC/汉化包数据现状，不应在运行时伪造补音。
6. **Ep02–08 未提取原版 UI 图集**：当前走 `UiAtlas.EMPTY` 主题化回退，尚未对齐原版 PC 按钮/边框纹理。
7. **内存回收与降采样风险**：`visible` + 40 MiB 离屏 `cache` 叠加可达 ~80 MB；尚未接入 `onTrimMemory()` 或 `inSampleSize`，中低端/低内存设备风险待真机评估。
8. **同步 I/O 边界**：冷图集读取/解码与部分首次位图 `openInputStream` 路径仍在游戏线程或有界打开线程上，慢 SAF 提供方在真实手机上的延迟未测。
9. **无 ADB / 设备**：本轮未完成任何 Android 真机或模拟器运行验证。

---

## 11. 下一位执行者精确起点

1. **优先（连接真机后）**：直接按 §9 覆盖安装 [`build/p25/higu-debug.apk`](build/p25/higu-debug.apk)（SHA-256 `13b06eb7…f39f`），优先验收：① 三指跨场景持续加速、② `lip_active` 实机帧率与内存峰值（`dumpsys gfxinfo` / `meminfo` / `perfetto`）、③ Ep01 完整复测 + Ep02–08 目录授权与 Ep08 碎片菜单实机交互。不要在代码未改动时重复跑已全绿的桌面 `host.py` / `verify_chapters.py` / `p25_bench.py`。
2. **可选 WP-4（无需真机即可推进）**：
   - 为 Ep02–08 的 `sharedassets0.assets` + `.resS` 实现图集提取器（按实测纹理格式如 fmt=15/17 扩展 `UiAtlasData.java` / `UiAtlas.java`），去掉 Ep02–08 的 `UiAtlas.EMPTY` 回退；
   - 评估将 `audio.h` 逻辑语音通道 9 扩展至物理槽 24（消除 Ep02/03/07 共 5 处 `ModPlayVoiceLS(9, ...)` 告警，同时同步更新并核验 `p23_voice_channel_boundary` 边界断言）；
   - 评估 Ep07 `DrawFragment`/`StopFragment` 3D 碎片特效呈现与 `FadeOutBGM(1000)` 映射；
   - 按真机 `meminfo` 结果决定是否接入 `onTrimMemory()` 收缩 `Bridge.cache` 与 `inSampleSize` 策略。
3. **保护底线**：切勿改动或删除 `build/p24/`、`build/p23/`、`build/sample/`、`build/rollback-p23-ec232638/`、`build/rollback-p24-d2cfe15d/`、`reports/P24-*` 及 `build/p25-checks/` 中的历史首败日志；如需新发版，提升 `versionCode` > 5 并输出至新目录 `build/p26/`，保持包名与同一调试证书。
