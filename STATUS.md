# 寒蝉 A+ 安卓运行时交接

## P2.9 · 启动界面与章节背景改版

[验收报告](HANDOFF-P2.9-启动前端改版验收-20261226.md) · [APK](build/p29/higu-debug.apk) · [签后验收](reports/P29-signed.md)

P2.9 使用用户提供的八张启动背景，改为低饱和启动壳和全高单列章节抽屉。游戏运行界面与运行时未改动。APK 使用既有签名身份，支持覆盖更新；构建日志和桌面回归记录见 `build/p28-checks/`。新启动界面尚未通过 Android 真机复测。

## P2.8 · 切景快进与祭囃篇中文界面

[验收报告](HANDOFF-P2.8-修复验收与手机复测-20261226.md) · [APK](build/p28/higu-debug.apk) · [签后验收](reports/P28-signed.md) · [源码指纹](reports/P28-source-sha256.json)

0.2.8-p28／versionCode 8 已签名。沿用 P2.7 的包名和证书。桌面快进切景帧 p95 从 306.3 ms 降至 108.0 ms，活跃口型帧 p95 为 30.1 µs。两套祭囃篇中文控件组合及八章图集均已离线回归，P2.8 真机时延待复测。

## P2.7 实机 7 项问题修复（全屏视口、全 8 章原版 UI、4×2 碎片卡与碎裂玻璃、存档默认保存与缩略图、祭囃 OP 汉化） · 当前交接以本节为准 · 2026-12-26

[完整 P2.7 复测交接文档](HANDOFF-P2.7-实机7项修复完成与复测清单-20261226.md) · [下载 P2.7 APK](build/p27/higu-debug.apk) · `2,864,878` B（展开 `3,022,364` B） · `versionCode 7 / 0.2.7-p27` · `org.higurashi.aplus.lab` · ARM64（API 26–35） · `label='寒蝉鸣泣之时'` · `icon='res/mipmap-anydpi-v26/ic_launcher.xml'` · SHA-256 `59ceb795aae7cfba42ea038c680e3b47b8a1dca5c3978e269cefd2addcd0e6c7`。沿用同一调试证书 `bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`，零权限、v2/v3、23 条目（17 `STORED` / 6 `DEFLATED`）、12 个生产 DEX 类、4×16,384 B PT_LOAD、4 个 JNI 导出（`open`/`frame`/`renderFrame`/`close`）及全部 payload CRC 通过签后离线验收。[签后报告](reports/P27-signed.md) · [源码指纹（142 项，较 P2.6 改 18 增 1）](reports/P27-source-sha256.json)。**本机无 ADB/真机，P2.7 尚未装机实测。**

- **Bug 1 全屏视口与居中**：移除 `MainActivity.buildStage()` 中 `WindowInsets.Type.mandatorySystemGestures()` 的二次扣减，新增 `ScenePainter.StageArea.layoutStage()`，仅在真正撞到挖孔时才偏移/缩放（20:9 `2400×1080` / `2000×894` 含左侧挖孔均上下贴边无黑边、严格居中，误差 < 1 px）；`≡` 收拢为右上黑边/安全区内细边圆角半透明胶囊，16:10 自动缩放徽标不挤偏舞台。
- **Bug 2 非阅读界面对齐与去双层叠加**：`choiceUi()` 移除 `guiX=170` 偏移，三/多选项严格水平居中；`titleLayer()` 补充识别 `titlelogo*`、`sgtitle*`、`*_menu`（如 Ep06 `g1_01_menu.png`、Ep07 `ji1_menu.png`），消除纯白标题重复压图；`previewUi()` 改用精简底栏原版 `ChapterPreview` 贴图，不遮挡中央 Logo。
- **Bug 3 《祭囃篇》OP 询问选项汉化**：定位源脚本 `CompiledUpdateScripts/&opening.mg` 仅剩 `Enable opening`/`Disable opening` 未译（提示正文已是中文）；在 `android/jni/bridge.cpp` 精确对 `chapter==8 && file=="&opening"` 映射为 `启用播放`/`禁用播放`（对齐解题篇 Ep05–07），不改用户原文件。桌面 JNI 实测 `PASS`。
- **Bug 4 《祭囃篇》4×2 碎片卡与碎裂玻璃**：`fragmentsUi()` 改为与 Tips 一致的 `4×2`（8 格/页、52 块共 7 页）卡片网格，`ScenePainter.drawFragment()` 从 Ep08 `TipsPrefab` 提取并渲染 `k_1..k_52` 缩略图及原版叠加层 `fragment_complete`（已阅蓝框）、`fragment_fail`（原版碎裂玻璃）、`fragment_recoverable`（碎裂玻璃+蓝框），并配状态角标与无图集矢量裂纹回退。
- **Bug 5 全 8 章运行期原版 UI 图集提取**：**APK 内零版权游戏素材。** `UiAtlasData.java` / `UiAtlas.java` / `ChapterRegistry.java` 保留 Ep01 `ep01-ui-atlas-v2`（`UIA2`）不变，新增通用 Unity SerializedFile（`fmt=15/17`、Unity `5.2–2017.2`、内联 RGBA32）动态按名索引提取器，覆盖 Ep02–08（`ep02..08-ui-atlas-v1` / `UIA3`），跳过 `*_jp` 与 Ep02–08 冗余 `tips/k *_hover`（Ep08 约 24.6 MB）。直接原比例绘制 `TitleHigurashi`（出题篇居中白边胶囊 / 解题篇右下红渐变条）、`HigurashiMenu`、`ChapterPreview` 与 `TipsPrefab`（兼容 `tips000..019`、`tips_021..077`、`tips_001..051`），并修复 `heading()` 避免 Ep08 `SGMenu990000` 内置 `"MENU"` 穿字。
- **Bug 6 存读档默认打开「保存」**：`openSlots(fromTitle)` 改为 `!fromTitle && last != null && last.optBoolean("canSave")`，游戏内可存时默认「保存」（并加金色底线强调当前页签），标题或禁存场景默认「读取」。
- **Bug 7 存档缩略图与安全 ZIP 同步**：确认保存时通过 `ScenePainter.drawSceneSnapshot()` 渲染纯舞台画面（不含存读档弹窗）至 `256×144` JPEG（`save_XX.jpg`）原子落盘，槽位左侧按 16:9 居中裁切显示，兼容无缩略图旧档；`SaveArchive.java` 白名单支持可选 `save_01..30.{jpg|webp|png}`（魔数校验 + 512 KiB 上限，兼容纯 JSON 旧备份，孤立缩略图不计为存档）。
- **离线回归（全 exit 0，[`build/p27-checks/release/`](build/p27-checks/release/)）**：`unittest` `47/47` · `host.py`（CTest/Controls/六档/JNI）· `media_host` `27/27（196/196）` · `storage_host` PASS · `save_archive_host` `81` · `ui_atlas_host`（Ep01 `UIA2`）PASS · `ui_atlas_all_host`（Ep01–08 冷+暖提取及 `k_1..k_52`、`fragment_*` + Ep06/Ep08/SaveThumb 预览 PNG）PASS · `ui_preview_host` `1,676` · `return_title_host` `466/436` · `force_hold_host` `134/0` · Ep08 `&opening` JNI `启用播放`/`禁用播放` PASS。4 份回退快照（`rollback-p23` `95`、`rollback-p24` `114`、`rollback-p25` `123`、`rollback-p26` `141`）与 5 份历史 APK 全部 `bad=0`。
- **升级提示**：同证书覆盖安装 `adb install -r higu-runtime/build/p27/higu-debug.apk`（**勿卸载、勿清数据**）。
- **P2.7 真机反馈与 P2.8 交接**：用户实机测试 P2.7（瑕溃/罪灭/祭囃/鬼隐）确认无大 bug、全屏视口与碎片卡已显著改善，新增反馈 11 张截图（[`build/p27-phone-feedback-20261226/`](build/p27-phone-feedback-20261226/)）及两项性能需求（三指加速切景顿挫、正常阅读微卡顿探索）。已按额度策略完成全部看图取证与根因定位并产出详尽交接：[HANDOFF-P2.8-场景切换加速顿挫Ep08全英文UI与原版贴图精修-20261226.md](HANDOFF-P2.8-场景切换加速顿挫Ep08全英文UI与原版贴图精修-20261226.md)（P2.7 代码与 APK 未动）。

## P2.6 八章启动壳、存档导入导出与定制图标 · 历史归档 · 2026-12-26

[完整 P2.6 交接与手机实测文档](HANDOFF-P2.6-八章启动壳存档导入导出与图标-20261226.md) · [下载 P2.6 APK](build/p26/higu-debug.apk) · `2,852,590` B（展开 `3,002,204` B） · `versionCode 6 / 0.2.6-p26` · `org.higurashi.aplus.lab` · ARM64（API 26–35） · `label='寒蝉鸣泣之时'` · `icon='res/mipmap-anydpi-v26/ic_launcher.xml'` · SHA-256 `df1ed3146e9dcd2fefb3ece1b24fcb10858b6d206d1c52984dd76dd589a38721`。沿用同一调试证书 `bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`，零权限、v2/v3、23 条目（17 `STORED` / 6 `DEFLATED`）、12 个生产 DEX 类（新增 `SaveArchive`）、4×16,384 B PT_LOAD、4 个 JNI 导出（`open`/`frame`/`renderFrame`/`close`）及全部 payload CRC 通过签后离线验收。[签后报告](reports/P26-signed.md) · [源码指纹（141 项，较 P2.5 增 18 改 8）](reports/P26-source-sha256.json)。**当前无 ADB/真机，P2.6 未安装、真机待测。**

- **PC vs 手机存档**：**不兼容**。PC 实查 `%APPDATA%\MangaGamer\higurashi01..08\` 为不透明二进制 `.dat` + `.png`；本运行时 `filesDir/saves/ep0<1..8>/<dataId>/{normal|day4}/` 为明文 UTF-8 JSON（`save_01..30.json`、`global.json`），绑定 `dataId` 与编译 `.mg` 偏移。
- **启动壳、图标与 CG**：应用名改为《寒蝉鸣泣之时》，定制蕾娜主机版萌绘自适应 + 5 档传统全出血无白边图标（贝雷帽在 `66dp` 安全区内）。取消启动/选目录后自动进游戏（`start(-1,false)` 仅在点击`开始游戏`时触发）；全屏铺满含挖孔区（`SHORT_EDGES` + `setDecorFitsSystemWindows(false)`）+ 左上角可展开 2×4 章节选择框 + 每章独立绑定 `tree_ep01..08`（一次性迁移旧 `tree` 键保留 Ep01）。8 章 `1280×720` WebP 无剧透背景（`748,050` B，零 `R.*` 动态加载，Ep01/03–08 Nano Banana 图生图，Ep02 因 429 用本机 `me1a_def_a1_0.png` + `je1.png` 合成，Ep07 无羽入）。
- **零权限 ZIP 存档导入导出**：新增纯 Java `SaveArchive.java`（SAF `ACTION_CREATE_DOCUMENT`/`ACTION_OPEN_DOCUMENT`，无额外权限），含 `manifest.json`、路径白名单、防炸弹（≤512 条目 / 4 MiB 单文件 / 64 MiB 总计）、SHA-256 + 严格 JSON 校验、按 `saves/ep0X/<dataId>/` 原子切换与失败回滚；`save_archive_host.py` **67/67 通过**。
- **离线回归（全 exit 0，[`build/p26-checks/release/`](build/p26-checks/release/)）**：`unittest` `47/47` · `save_archive_host` `67` · `storage_host` PASS · `ui_atlas_host` PASS · `ui_preview_host` `1,468` · `return_title_host` `466/436`（复用 `build/jni-test/higu.dll`）· `force_hold_host` `134/0` · `media_host` `27/27（196/196）`（v1 基线 `5/1/2，43/44` 符合预期）。历史 APK（P2.5/P2.4/P2.3/P2.2）及 3 份回退副本（`rollback-p25-13b06eb7` `129/129`、`rollback-p24-d2cfe15d` `119/119`、`rollback-p23-ec232638` `101/101`）全部 `bad=0`。
- **升级提示**：同证书覆盖安装 `adb install -r higu-runtime/build/p26/higu-debug.apk`（**勿卸载、勿清数据**），实测清单见完整交接文档 §5。

## P2.5 性能/三指修复与八章适配版 · 当前交接以本节为准 · 2026-12-26

[完整 P2.5 中文交接文档](HANDOFF-P2.5-性能三指修复与八章适配-20261226.md) · [下载 P2.5 APK](build/p25/higu-debug.apk) · `1,794,521` 字节 · `versionCode 5 / 0.2.5-p25` · `org.higurashi.aplus.lab` · ARM64（Android 8.0 / API 26 起） · SHA-256 `13b06eb777e9aa442c5bb139a167db2276c73ed728f680e695282c17a873f39f`。沿用同一调试证书 `bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`，v2/v3、4×16,384 B PT_LOAD、11 个 DEX 类、4 个 JNI 导出（`open`/`frame`/`renderFrame`/`close`）、7 项入口与全部 ZIP CRC 已通过离线签后验收。[签后报告](reports/P25-signed.md) · [源码指纹（123 条，32 改 + 9 增）](reports/P25-source-sha256.json) · [第一章六档（与 P2.4 哈希一致）](reports/P25-ch1-play.json) · [第 2–8 章验证报告](build/p25-checks/wp3/chapters-report.json)。**当前无 ADB/真机，P2.5 未安装、真机待测。**

- **P2.5-A 性能与 `lip_active` 互斥缓存修复（桌面 JVM + 替身 Canvas/JNI，非手机 FPS）**：`save_globals_clean` p50 `961.6 → 14.3 µs`（`ab-verify-r3` 中 `930.9 → 9.2 µs`，`-99.0%`，`fileWritten 12/12 → 0/12`）；`ab-verify-r3` 捕获 `Bridge.java` `visible` 与 40 MiB `LruCache` 混占引发 `lip_active` 退化（p95 `27.7 → 70.1 ms`、`GC 59/43 → 126/114 ms`）及 `ui_extras`/`ui_tips*` 额外 GC，改为互斥所有权后（[`lip-diag result.json`](build/p25-checks/lip-diag/bench/p25-bench-20261226-175541-485f49/result.json)）`lip_active` 帧耗时 `1.4 / 28,737.0 / 235,622.0 µs → 1.1 / 32.7 / 170.2 µs`、尾帧 `467/467/25 → 0/0/0`、`GC 59/50 → 0/0 ms`；`ui_config*` draw calls `188 → 84`、`ui_extras` `66 → 34`、`reading` `allocDraw` `1,576 → 680 B`。（注：`visible + 40 MiB cache` 叠加峰值可达 ~80 MB，`onTrimMemory`/`inSampleSize` 待真机评估。）
- **P2.5-B 三指跨场景持续加速**：`FrameControls` + `MainActivity` 改为活跃指针集合推导并加 `hasHoldToRelease()` 防误投递 `WORK` 与 `refusedHoldState` 防自旋加固。P2.4 首败 [`force-hold-first-fail.log`](build/p25-checks/gesture/force-hold-first-fail.log) 为 `127 checks / 34 failures / droppedForced=30`，P2.5 最终 [`force-hold.log`](build/p25-checks/release/force-hold.log) 为 **`134 checks / 0 failures`（9 类场景全过）**。
- **P2.5-C 第 1–8 章适配等级**：新增 `ChapterRegistry.java`、`chapter_profile.{h,cpp}`、补齐 16 个指令与严格标志表解析。Ep01 维持完整保护回归（六档 SHA-256 `a66d3fb4fa9272f397754ce01a609cb4e6fdbe5dc95835d3c43f52ab066a4da5`，与 `P24-play.json` 逐字节一致）；**Ep02–08（7/7）** 全部达成 `dll`/`mg`/`tips`/`aux`/`dataId` 校验、跨进程存读档 `equal=True`、全章通跑 `status=clear, unknown=0, errors=0`、章独有特征（含 Ep04 10 块跳转、Ep08 52 碎片状态机）、`UiAtlas.EMPTY` 主题回退与桌面 JNI 烟雾通过。Ep02–08 原版图集提取、`voice ch 9`（5 处告警）与真机实测仍待后续完成。
- **最终统一回归（全 exit 0，`build/p25-checks/release/`）**：`unittest` `47/47` · `host.py`（CTest `12/12`、`Controls`、六档、`-Xcheck:jni` `8/8`）· `media_host` `27/27（196/196）` · `storage_host` PASS · `ui_atlas_host` PASS · `ui_preview_host` `1,468` · `return_title_host` `466/436` · `force_hold_host` `134/0`。历史包（P2.4/P2.3/P2.2）与两份回退副本（`rollback-p23-ec232638` `101/101`、`rollback-p24-d2cfe15d` `119/119`）校验 `0` 错配。
- **覆盖升级提示**：包名与证书未变，真机直接 `adb install -r higu-runtime/build/p25/higu-debug.apk`（**勿卸载、勿清数据**），详细复测步骤与 `dumpsys gfxinfo` / `meminfo` / `perfetto` 命令见完整交接文档 §9。

## P2.4 第一章手机调试版 · 当前交接以本节为准 · 2026-12-26

[下载 P2.4 APK](build/p24/higu-debug.apk) · 1,704,409 字节 · `versionCode 4 / 0.2.4-p24` · `org.higurashi.aplus.lab` · ARM64（Android 8.0 / API 26 起）。SHA-256 `d2cfe15d38ebb01dcf1b7077a248b9f534162ee255a6bd5b3ee2ef035760fb4d`。本版运行于 Android Java 与原生 C++/JNI 组件，解读既有第一章数据，**并未使用 Unity 运行时**。图片与游戏数据须由本地目录提供，APK 内无图集或游戏素材。现有验收限离线、桌面主机、桌面 JNI 和模拟后端，**P2.4 真机待验收**。本版范围限第一章，第 2–8 章沿用原状态。[签后核验，第 4–26 行](build/p24-checks/p24-final-verify-a6v6y45m.log) · [独立复核，第 2–9 行](build/p24-checks/p24-final-id-wf83o_e1.log)

P2.3 回退包仍在 [build/p23/higu-debug.apk](build/p23/higu-debug.apk)，SHA-256 `ec232638c6c729fe9669bc81b42bf0c54eb618e9a4c1c849439735de70e6f485`。独立回退目录 `build/rollback-p23-ec232638/` 的 101 项副本及旧包已随最终复核校验。两版使用同一调试证书，SHA-256 `bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`。本次交接复算了两份 APK 的散列。[P2.4 源码指纹](reports/P24-source-sha256.json) 以 P2.3 的 95 条为底重算，另加 19 条，合计 114 条，含图集代码、P2.4 回归入口及既有跨进程存档 CMake 脚本。键名相对 `higu-runtime`，范围限所列工程文件。[P2.3 源码指纹](reports/P23-source-sha256.json) · [独立复核，第 2–9 行](build/p24-checks/p24-final-id-wf83o_e1.log)

### 手机反馈、旧版复现和当前修正

- **P2.3 手机反馈（本会话用户转述）。** 整体“大体上已经很完美了”。游戏菜单确认返回标题后画面停住，设置和存档仍可点，点“隐藏对话框”才回标题。阅读还有掉帧、顿挫感，用户主观观察手机远未满载。用户希望补齐设置，能选择翻页截断或让语音跨无声旁白续播，有新语音时再切换。Tips 原作是 4×2 带图卡片，P2.3 只有英文条目，标题、设置、存档和右下角菜单也偏文字块，希望复用原界面素材并做中文排版。用户未提供机型或手机帧数据。
- **返回标题。** 生产 Stage 接到返回确认后持续处理 `ui=0` 的过渡帧，到达标题前锁住游戏操作。已有桌面 JNI 专项从游戏菜单确认后直接抵达标题，466 项检查、436 次原生更新，全程无需再点“隐藏对话框”。[MainActivity.java，第 470–479 行](android/java/org/higurashi/aplus/lab/MainActivity.java#L470) · [返回专项，第 16–18 行](build/p24-checks/p24-final0-return-wai8po7p.log)
- **旧版打字停更可复现。** P2.3 在无计时运镜时为触点预留输入窗口，按住中会中断打字更新。双向交替各三轮的 `typing_hold100` 专项覆盖 6 个 100 ms 按住窗口。每窗原生更新从 0 到 6 次，引擎推进从 0 到 96 ms，新绘字从 0 到 4 个，与不触摸的对照同为 4 字；松手只发一次点击。代价是每窗绘制从 1 到 5 帧。`reading_hold100` 是另一个常规阅读场景。普通阅读活动帧耗时 P95 从 62.645 升至 65.155 µs，运镜从 110.700 降至 95.015 µs，常规阅读按住从 57.790 降至 56.460 µs；普通阅读每活动帧分配从 25,576 降至 22,656 字节。这些是固定节拍下的桌面主机测量，手机 FPS 和其他卡顿仍待实测。[P2.3 触摸入口，第 1340–1343 行](build/rollback-p23-ec232638/android/java/org/higurashi/aplus/lab/MainActivity.java#L1340) · [基准日志，第 443–455 行](build/p24-bench-20261226-051114-242ff3/bench.log) · [基准结果，第 369、575、783、989、1197、1403 行](build/p24-bench-20261226-051114-242ff3/result.json)
- **翻页与语音。** 旧版的截断判定落在普通点击等待上。当前开启时，首击补齐文字、非翻页操作保留语音，实际翻页清退旧语音，含仍在准备的普通及共享声道语音。关闭时，无声旁白允许续播，下一批有效语音接替旧批（可跨槽），同批多角色可并行。11 项设置对应桌面 JNI op27–37，语音时序由模拟后端核对。[P2.3 game.cpp，第 325–341 行](build/rollback-p23-ec232638/runtime/mg/src/game.cpp#L325) · [当前 game.cpp，第 412–418、1009–1024 行](runtime/mg/src/game.cpp#L412) · [桌面 JNI，第 215–225 行](build/p24-checks/p24-final0-host-pd8jimut.log) · [媒体回归，第 32–33 行](build/p24-checks/p24-final0-audio-bmaemh0t.log)
- **图集和 Tips。** 标题、游戏菜单、设置、存读档与提示卡用本地原始裁片和中文重排；图集修正纹理行序，UIA2 与旧 UIA1 隔离。20 条中文 Tips 译名是工程新译，全部提示按 8/8/4 分页，锁定项不可进入，阅读后回到来源页。20 对普通/悬停裁片通过图集回归。16:9、20:9、4:3 的 [主机预览](build/p24-ui-preview-uofaczmy/) 使用生产 Stage 和 Java2D 替身，共 1,468 个断言；真实手机与 PC 的画面待对照。[UiAtlas.java，第 25–56 行](android/java/org/higurashi/aplus/lab/UiAtlas.java#L25) · [图集回归，第 6 行](build/p24-checks/p24-final0-atlas-b13yq59q.log) · [主机预览，第 5–8 行](build/p24-checks/p24-final0-ui-bclrx38l.log) · [Tips 回归，第 217–225 行](build/p24-checks/p24-final0-host-pd8jimut.log)

### 先在手机上检查这些步骤

1. **覆盖安装并保留数据。** 已装同证书 P2.3 可直接升级，无需卸载，**不要清除应用数据**。如提示授权，在“第一章 · 数据与授权”选完整的已安装 YCX 汉化 `HigurashiEp01_Data`，进入标题和首句后检查旧档、已读和设置。P2.3 包供回退核对，Android 通常会拦截从 versionCode 4 直接覆盖降到 3；覆盖失败时先保留现有数据。[目录入口，MainActivity.java，第 130–161 行](android/java/org/higurashi/aplus/lab/MainActivity.java#L130) · [旧数据与 SAF，第 2 行](build/p24-checks/p24-final0-saf-ke0ak2rv.log)
2. **检查原始图集和空间。** `HigurashiEp01_Data/sharedassets0.assets` 应位于目录根，与 `StreamingAssets` 同级。支持的原文件为 101,173,904 字节，SHA-256 `23c5d60d2f8985e59084ed1fb126b92bf3343fcd478613a7ce9b5df9a933db35`。建议预留至少 130 MiB 应用缓存空间，供冷载入的源快照与裁片缓存同时暂存。暖载入复用 UIA2 裁片并校验源文件；缺失、版本不符、撤销授权或无法创建快照时降级到内建界面。先查目录、授权和空间，既有脚本缓存及进度应保持可用。[TreeData.java，第 167–178 行](android/java/org/higurashi/aplus/lab/TreeData.java#L167) · [UiAtlasData.java，第 19–23 行](android/java/org/higurashi/aplus/lab/UiAtlasData.java#L19) · [UiAtlas.java，第 34–84、96–98 行](android/java/org/higurashi/aplus/lab/UiAtlas.java#L34) · [图集降级结果，第 6 行](build/p24-checks/p24-final0-atlas-b13yq59q.log)
3. **验证三类语音场景。** 在“设置 → 音量与语音 → 翻页截断语音”关闭时依次听有声句进入无声旁白、不同槽的下一句接替、同一行两人并行。再开启开关，检查首击补字时语音继续、实际翻页时旧声停止。顺带检查普通语音、带口型的现场语音和历史重播，留意槽 14 的普通/现场语音和 SE0 切换。[设置入口，第 802、836–843 行](android/java/org/higurashi/aplus/lab/MainActivity.java#L836) · [桌面 JNI，第 215–224 行](build/p24-checks/p24-final0-host-pd8jimut.log) · [媒体回归，第 15–26、32–33 行](build/p24-checks/p24-final0-audio-bmaemh0t.log)
4. **检查 Tips 和返回。** 在章末检查“本章提示”和“本章新提示”，通关后从“附加内容 → 查看提示”检查全部提示 8/8/4、中文标题、图卡、锁定和阅读后返回原页。保存后打开游戏菜单并确认“返回标题”，松手等标题出现，无需点“隐藏对话框”。[Tips 入口，第 903–925、939–954 行](android/java/org/higurashi/aplus/lab/MainActivity.java#L903) · [返回专项，第 17 行](build/p24-checks/p24-final0-return-wai8po7p.log)
5. **复测读字与运镜。** 打字时单指短按约 100 ms，观察按住仍出字、松手只触发一次；另测普通阅读和运镜。遇到顿挫或卡住，从角落“≡ → 运行诊断”记下机型、Android 版本、`script / pc / page / wait / ui`、阶段尺寸与刷新率、`draw intervals / slow / max`、`worker latest/max / queue/UI / input guards`，再记当时的触摸与开关状态。[诊断菜单，第 1050–1077 行](android/java/org/higurashi/aplus/lab/MainActivity.java#L1050) · [诊断字段，第 1272–1283 行](android/java/org/higurashi/aplus/lab/MainActivity.java#L1272)

### 已有最终复测与签后证据

下表来自已有日志，命令原样记录在各日志开头。本次整理未重新执行构建、测试、签名或设备验收。

| 项目 | 已有结果 |
| --- | --- |
| [Python 与 APK 契约](build/p24-checks/p24-final0-py-o7_dtpu1.log) | 第 51–53 行，47 项，`OK`。 |
| [媒体、声道与缓存](build/p24-checks/p24-final0-audio-bmaemh0t.log) | 第 33 行，27 项通过、0 项失败或跳过，196/196 断言，媒体后端为替身。 |
| [旧数据与 SAF](build/p24-checks/p24-final0-saf-ke0ak2rv.log) | 第 2 行，82 个 MG、Tips、惰性解析和目录异常保留旧数据。 |
| [图集和 20 对裁片](build/p24-checks/p24-final0-atlas-b13yq59q.log) | 第 6 行，20 普通 + 20 悬停、锁定卡、行序、不可 seek SAF、暖缓存复用和降级。 |
| [三比例中文图文预览](build/p24-checks/p24-final0-ui-bclrx38l.log) | 第 5–8 行，三种逻辑比例、1,468 项断言，产物为桌面主机 PNG。 |
| [CTest、真实六档与桌面 JNI](build/p24-checks/p24-final0-host-pd8jimut.log) | 第 168、193、203–226 行，P2.4 核心 109 项、CTest 10/10；真实第一章六档各对齐 91 条记录、41 条文本、16 条语音；JNI 和模拟界面回归见上。 |
| [确认返回后无需再操作](build/p24-checks/p24-final0-return-wai8po7p.log) | 第 16–17 行，生产 Stage + 桌面 JNI，466 项检查、436 次原生更新。 |
| [双向交替基准](build/p24-checks/p24-final-bench-un5_hsh0.log) | 第 1–4、415–418 行，两次交替，每次三轮，每轮 240 帧、预热 60 帧、固定 16 ms 步长，输出 `result.json`。 |
| [独立构建和签名](build/p24-checks/p24-final-build-c5clgpwy.log) | 第 1–8 行，`tools/sample.py` 产出 P2.4 APK，javac 有三条选项警告及过时 API 提示。 |
| [签后布局及 16 KiB 核验](build/p24-checks/p24-final-verify-a6v6y45m.log) | 第 4–32、73–74 行，四个 ELF LOAD 均为 16,384 字节对齐，JNI 导出、APK 入口、v2/v3 和 CRC 核验有记录。 |
| [独立复算证书、旧包和六档](build/p24-checks/p24-final-id-wf83o_e1.log) | 第 2–9 行，101 项 P2.3 独立副本、旧 APK、P2.4 签名与内容、真实六档报告一致。 |

## P2.3 第一章手机调试版（非 RC）· 当前版本以本节为准 · 2026-12-26 整理

**优先级。** 本节对应 SHA-256 `ec232638c6c729fe9669bc81b42bf0c54eb618e9a4c1c849439735de70e6f485` 的复测版 `build/p23/higu-debug.apk`，与其他段落冲突时以本节为准。其后的“P2.3 独立复核入口”“P2.3 目标澄清”“第一章实现批次”及七份自报、首败表和局部结果表都是过程记录，原样保留备查；其中“整套未运行”“仍为旧音频绑定”“分派止于 op23”“默认 rightClickMenu=true”等判断已被复测版取代，所引行号也随源码漂移。**没有可用手机验收**：本节的运行证据只到桌面主机、桌面 JNI 和 Java 模拟三层，不得据此宣称像素、性能或通关流程与实机一致。范围仍限第一章，不扩及其他章。

### 版本身份

- **复测版 APK**：[build/p23/higu-debug.apk](build/p23/higu-debug.apk)，第一章手机调试版，非 RC。`org.higurashi.aplus.lab`，versionCode 3 / 0.2.3-p23，arm64-v8a，minSdk 26、targetSdk 35，`android:debuggable="true"`，无权限项（`android/AndroidManifest.xml:1–3`）。1,663,449 字节。[签后验收](reports/P23-signed.md) 记录 v2/v3 签名通过、单一签名者、证书 SHA-256 `bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`（与 P2.2 主包相同）、四个 ARM64 ELF LOAD 均 16384 字节对齐、入口白名单与 ZIP CRC 通过。未安装。
- **首份 P2.3**：已留存于 `build/p23/first-4460cb13/`，含 `manifest.json`、当时的 `STATUS.md`、源码、APK（1,634,777 字节，SHA-256 `4460cb1386c8932546f275074c04985d2ab6bcdf68d02a01861bde2f69339a67`）和当时的两份报告。已被复测版取代，只作对照。
- **P2.2 主包**：仍在 `build/sample/higu-debug.apk`，SHA-256 `826c70d7b30ef6dff5db45e3b36bb74adb69a9d55c23b2f313c9b16353c2df5f`，未被替换；回退副本 `build/rollback-p22-826c70d7/`。
- **源码指纹**：[reports/P23-source-sha256.json](reports/P23-source-sha256.json) 沿用 [P2 清单](reports/P2-source-sha256.json) 的格式（`apk_sha256` 加 `files` 字典），共 95 条。P2 的 91 条按当前内容重算，其中 30 条相对 P2.2 已变、61 条未变；另加 `android/java/org/higurashi/aplus/lab/GameUiState.java`、同包 `VoiceEnvelope.java`、`runtime/mg/tests/p23_core.cpp`、`tests/VoiceAudioTest.java`。`PcmEnvelope.java` 非编译输入，未列入也未改动。旧清单保持原样。
- **报告**：[六档](reports/P23-play.json) 与 [签后](reports/P23-signed.md) 都是复测版产物。`P23-play.json` 与首包留存的副本同哈希，核心六档轨迹在两版之间没有变化。

### 统一流程实际执行与证据

日志均在 `build/p23-checks/`，时间 2026-12-25 23:40–23:41。本次整理只读取这些日志和代码行号，并重算了指纹，没有重跑构建、测试或设备。

| 层 | 日志 | 记录到的结果 |
|---|---|---|
| Python 单测 | `targeted0-python-njlpj7if.log` | `Ran 22 tests … OK` |
| 模拟 Android 音频 | `targeted0-media-xtted6jr.log` | 24 组通过、0 失败、0 跳过，断言 169/169。对当前 `Bridge.java` 去除 `loadLibrary` 1 处，模拟 `open`、`frame`、`close` 各 1 处，未模拟的 native 为无；所测文件 SHA-256 前缀 `c044a9f2403acfea` 与新清单一致 |
| 模拟 SAF | `targeted0-storage-dmrihytg.log` | `PASS TreeData: 82 MG, tips, no DLL cached, URI case/separators, lazy lookup, reuse, missing/corrupt/conflict/revoked preserve previous data` |
| 原生、手势、六档第一章和桌面 JNI | `targeted0-host-vqdn63fz.log` | 见下方分解 |
| 复测版六档数据 | `targeted-play0-fgeqpbp9.log` | `PASS runs, six restarts, wrong ID rejected`。六档各 91 条记录（41 文本、16 语音），新进程读档与连续运行相等；访问脚本 28/28/32/31/28/28，语音请求 4648/4648/4649/4651/4651/4651 |
| 复测版日志和首包副本 | `targeted-logs0-5m6n1e7i.log` | 单行 `PASS Ran 22 tests 169 media assertions; 0 tests failed out of 9 ; channel8 warnings 0` |
| P2.3 调试包构建 | `targeted0-sample-x_w3t_pm.log` | javac 3 条选项警告及过时 API 提示，输出 `build/p23/higu-debug.apk` |
| 签后 APK 与 16 KiB | `targeted0-signed-l3n_hdyg.log` | 与 `reports/P23-signed.md` 同文 |
| 独立证书、版本与旧包完整性 | `targeted0-hash-33py2env.log` | `PASS v2 baseline intact, v2/v3 signature, package & certificate`，附最终哈希与 1663449 字节 |

`targeted0-host-vqdn63fz.log` 分解：

- CTest 9/9（181 行）。既有六项 audio 10、image_lookup 197、click_wait 39、playback 57、text_flow 68、unit 42，合计 413；P2.2 时 playback 为 43。P2.3 四项：p23_core 339（156 行）、p23_voice_channel_boundary 24，只对 9 和 -1 给出 `Unsupported voice channel`（165–167 行）、p23_save_new_process 写 31 / 读 20（175–177 行）。
- 纯 Java 手势（188 行）`PASS pointer gestures, release gate, state parents, Unicode and viewport ratios`。
- 六档（189–201 行，`tools/verify_play.py`）：六档各 91 条记录，新进程读档与连续运行相等；六档从独立空档通关并回标题。
- 真实第一章桌面 `-Xcheck:jni`（202–229 行）：标题、OP 请求和遮罩，`onik_000` 四层运镜等待点下一 PC 353，100 次更新内四层坐标在动；章末 Tips 继续与隔离槽 29 存读；标题和预览返回、选择、两条脚本 OP 路径；两名说话者、PCM 阈值、暂停、历史重播、缺嘴帧；共享槽 14 与显式语音等待；通关后 Extras 的 16 个目标、分章跳转、无效目标留在 Extras；第四日 PC 12 的存读档、等级、ADV、历史、四套音乐预设和三套立绘。语音状态与焦点由 Java 侧 stub 注入，不是真机播放。

### 相对首包的实际新行为

1. **语音通道 8。** 逻辑通道 8 别名到物理槽 14，与 SE 通道 0 有意争用（`runtime/mg/src/audio.h:10–14`）。槽 14 上的普通语音用动作 4、现场语音用动作 3 发给 Java（`android/jni/bridge.cpp:83–88`），越界通道仍拒绝（`runtime/mg/src/game.cpp:891–895`）。桌面 JNI 断言 `real channel 8 maps to ordinary voice on physical slot 14`（`tests/Bridge.java:678`）。最终日志里该警告只剩边界用例对 9 和 -1 的两次。
2. **运镜断言。** 由比较整帧字符串的 `hashCode()` 改为比较四层坐标，并新增 `timedMotion` 宿主时序门禁断言（`tests/Bridge.java:729、741、755、757、769`）。
3. **新设置与操作。** op24 两指右键行为（游戏菜单或隐藏对话窗）、op25 自动时点击、op26 章节跳转（`android/jni/bridge.cpp:192–194`；常量 `MainActivity.java:53–56`；设置页选项 758–762 行）。默认 `rightClickMenu=false`（`tests/Bridge.java:174`）。
4. **JNI 音频与帧字段。** 已绑定 `pending` 与 `level`（`bridge.cpp:25、40、42、97–108`）；帧导出 `historyVoice`（162 行）、`menuSkin` 与 `titleArt`（265–271 行）、按消息窗可见性的 `skin`（272–276 行）、`historyTick`（229 行）、`rightClickMenu` 与 `clickDuringAuto`（232–233 行）。
5. **覆盖面。** 媒体模拟 17 组 122/122 变为 24 组 169/169，新增槽 14 的 SE0 与语音换代、临时失焦保留准备、共享槽只恢复当前代次、EOS 前只发布完整 50 ms 窗、包络期限、慢 SAF 打开超时、设置源期间保持播放器所有权。核心用例 92 变为 339，playback 43 变为 57，跨进程存读档 8+9 变为 31+20。`tests/VoiceAudioTest.java` 17,592 变为 31,410 字节，`runtime/mg/tests/p23_core.cpp` 21,005 变为 39,389 字节。

### 首包遗留与第二轮修正

首包 `4460cb13…` 留下五处问题，对照其源码副本和留存日志可核：

- **通道 8 被拒。** 首包的 `audio.h` 没有别名槽。首轮 `build/p23-checks/initial-host-fkt81els.log` 的边界用例只有 5 项，真实第一章桌面 JNI 段 4 次 `Unsupported voice channel 8`（205、212、216、220 行）。
- **运镜只比整帧哈希。** 首包副本 `tests/Bridge.java:482–483` 用第 1 和第 51 次更新的整帧字符串 `hashCode()` 判断“在动”，没有时序门禁。
- **缺三项设置和 `pending`。** 首包 `bridge.cpp` 分派止于 op23、没有 `pending` 查询；`MainActivity` 没有“两指右键”“自动时点击”和章节跳转；测试断言默认 `rightClickMenu=true`（首包副本 `tests/Bridge.java:158`）。
- **媒体模拟缺 7 组**，17 组 122/122，所测 `Bridge.java` SHA-256 前缀 `922da71b08ef9601`（`initial-media-o3gu7xpw.log`）。
- **用例数偏少**：p23_core 92、playback 43、跨进程存读档 8+9。

第二轮修正保留的首败现场，都在首包之后、复测版构建之前：

| 修正 | 首败 | 修正后 |
|---|---|---|
| 手势 | `build/p23-touch-ui.cHLxghrr/controls-first.log` `AssertionError:  vs +3 armed=false`；`android-javac-first.log` 报 `LambdaMetafactory` | 同目录 `controls-final.log`、`android-javac-final.log` |
| 音频所有者 | `build/p23-audio-owner-fix-first/media-host.log` 模拟桩缺 `setDataSource(FileDescriptor…)`，编译失败 | `build/p23-audio-owner-fix-regression1/media-host.log`，22 组 156/156 |
| Extras 章节列表与跳转 | `build/p23-jni-contract-local/jni-first.log`、`jni-second.log` 两个 `AssertionError` | `targeted0-host` 207 行 |
| 运镜时序门禁 | `build/p23-recheck-AyQD8C/jni-before.log` `all in-flight pan frames preserve the host timing gate` | `native-timed-build.log` 重建 8 步，`ctest-after.log` 4/4，`jni-after.log` |
| 空选择窗皮肤 | `build/p23-recheck-AyQD8C/jni-before-skin.log` `empty visible choice exports the selected NVL or ADV window texture` | 同上 `jni-after.log` |

初轮日志脚本的 `IndentationError` 按流程方告知已修。留存的 `.log` 里没有该错误的原文，在 `build/`、`local/` 下 2026-12-25 起修改的全部 `*.log` 中检索无命中，只能登记为“已修、无原始记录”。

### 分层可复现命令

在 `D:/Galgame/寒蝉鸣泣之时/安卓移植版1` 用 Git Bash 执行，勿用 `python -O`。下列命令按各脚本的参数接口整理，本次整理没有执行；统一流程的等价运行结果见上表。最终日志由流程的封装脚本产出并重定向，工程内没有找到留存的封装脚本，日志里也不含命令行。

```bash
# L1 Python 单测
python -I -B -X utf8 -m unittest discover -s higu-runtime/tests -p 'test_*.py' -v
# L2 模拟 Android 音频。统一流程的隔离目录是 build/p23-checks/targeted0-media；复跑请换新目录，勿覆盖留存证据
python -I -B -X utf8 higu-runtime/tests/media_host.py --source higu-runtime/android/java/org/higurashi/aplus/lab/Bridge.java --work-dir higu-runtime/build/p23-recheck-media
# L3 模拟 SAF
python -I -B -X utf8 higu-runtime/tests/storage_host.py ../*：1*/Hig*_Data
# L4 原生构建、CTest、手势、六档和桌面 JNI
python -I -B -X utf8 higu-runtime/tools/host.py --data ../*：1*/Hig*_Data
# L5 只重跑六档，依赖 L4 的 higu_probe.exe
python -I -B -X utf8 higu-runtime/tools/verify_play.py ../*：1*/Hig*_Data
# L6 构建、签名并替换 build/p23/higu-debug.apk 与 reports/P23-signed.md
python -I -B -X utf8 higu-runtime/tools/sample.py
# L7 签后验收；加 --check-only 只打印
python -I -B -X utf8 higu-runtime/tools/verify_apk.py
# L8 指纹
sha256sum higu-runtime/build/p23/higu-debug.apk higu-runtime/build/sample/higu-debug.apk
```

- L1–L3 不产生 APK。L3、L4、L5 读取真实第一章数据，只在桌面执行。
- L4 重建 `build/native`、`build/controls-test`、`build/jni-test`，在 `local/` 新建隔离数据现场，并重写 `reports/P23-play.json`。L6 替换 APK 与签后报告，L7 重写签后报告。要保留复测版，先另存 `build/p23/higu-debug.apk`、两份报告和 `build/p23-checks/`。
- `tools/sample.py` 和 `tools/verify_apk.py` 的目标已改为 `build/p23` 与 `P23-signed.md`（`tools/sample.py:14、63–67`，`tools/verify_apk.py:14–15`），不再是下方旧命令里的 P2.2 目标。
- 缺失的一层是 Android 真机或模拟器，本轮没有任何装机记录。

### 手机：授权、覆盖升级、勿卸载清数据

以下均未执行，没有可用手机。

- **覆盖升级。** 包名、证书与 P2.2 和 v1 相同，versionCode 升到 3，按 Android 的安装规则应可直接覆盖：`adb install -r higu-runtime/build/p23/higu-debug.apk`。装机前先核对哈希为 `ec232638…f485`。**不要卸载、不要 `pm clear`、不要在系统设置里清除应用数据。** 卸载会清掉应用私有目录里的全局设置、手动存档和已读记录，并撤销目录授权；保留旧数据才能顺便验证旧全局设置迁移，而它目前只在桌面 JNI 验过（`tests/Bridge.java:230、239、251–253`）。
- **授权。** 首页选“选择数据目录”，用系统文件选择器授权已安装 YCX 汉化的 `HigurashiEp01_Data` 目录本身（`MainActivity.java:126`）。目录不符或授权失效时首页提示“未能验证第一章…”（198 行）或“SAF 读取授权已失效”（`TreeData.java:132`），从宿主系统入口的“选择数据目录”重选（`MainActivity.java:934`）。授权只读，不改动 PC 目录。
- **回退。** 用 `build/rollback-p22-826c70d7/` 按 manifest 核验后恢复，同样覆盖安装。

### 手势（复测版代码口径，真机未验）

- **单指。** 按下时记下页与打字状态快照（`FrameControls.java:49–53`），抬起时未移动才推进（90 行）。纵向位移超过 44 且大于横向则打开历史（89 行）；移动超过 18 视为拖动，不算点击（33 行）。
- **双指同点等于鼠标右键。** 第二指在第一指按下后 80 ms 内加入（57–59 行），两指都未移动，总时长不超过 215 ms（83 行），最后一指抬起时发 `rightClick`（88 行）。第三指介入、换指、移动、超时或取消都不触发（60–62、70–77、127 行）。右键做什么由 PC 配置决定，设置页“两指右键”可选“游戏菜单”或“隐藏对话窗”（`MainActivity.java:759–760`），默认隐藏对话窗。
- **三指按住等于 Ctrl 强制加速。** 按住发带纪元的 `hold(true)`（63、95–99 行），少于三指、取消或进入忙/非活动门禁时发 `hold(false)`（78、101–104、114–121 行）。它与菜单里的已读加速是两个开关。历史界面拖动滚动会独占手势（93 行；`MainActivity.java:1320`）。
- 旧的 `busyFrame()` 与 `fire()` 是空操作（122、134 行）。角落悬浮入口只是安卓宿主系统菜单，提供运行诊断、恢复声音、选择数据目录、返回数据页（`MainActivity.java:929–945`）。按目标设计，游戏内标题和右下角菜单保留 PC 原版流程；这一点本次没有逐项核对代码。
- 自报里的“两指间距不超过 42 dp”在当前 `FrameControls.java:18–19` 没有对应常量，未核。

### 最优先的手机验证（均未执行，按序）

1. 覆盖安装、授权目录、标题、开始、片头请求、首句正文。确认首句没有被跳过，旧全局设置还在。
2. **主机版立绘。** 设置页把“立绘风格”依次切到“主机版”“重制版”“原版”（`MainActivity.java:752–754`），回到对话确认立绘完整切换、不缺层。这是 P2.2 用户反馈“切立绘不全”的复测点。
3. **口型开关。** “立绘口型”开、关各看一段带语音的对话（757 行），记录嘴部是否随语音变化，切换后是否停在安全静态帧。口型同步是下一版本的硬验收项。
4. 手势五项：单击推进；双指同点右键；三指按住加速，松开或取消后立即停止；上下滑历史；换指、移动、超时不误触右键。
5. 旧卡点：对话卡顿、动效瞬切、无点击响应。卡住时记下脚本名和下一 PC。
6. 历史点条目重播语音并返回；存档与读档 01–30；章末 Tips 返回；Extras 章节列表与跳转。
7. 切后台、锁屏、来电后的音频焦点与恢复；片头影片中断后的恢复；杀进程重开。

### 宿主诊断记录项

- **入口。** 游戏内角落悬浮的宿主系统入口，选“运行诊断”，弹出“宿主运行诊断”（`MainActivity.java:934、955–960`）。首页的“诊断”只提供第四日隔离样片和读取旧样片档 01（165、924–927 行）。
- **对话框字段**（1155–1162 行）：机型、ABI、Android 版本；数据目录位置；舞台位置与尺寸、刷新率；`draw intervals`、`slow`、`max` 帧耗时；`worker latest/max`；`input guards`；`movie completions`。反馈时连同截图原样抄录。
- 另记 P2.2 已要求的机型、Android、脚本、下一 PC、菜单等待类型、是否禁止输入、等待时长。这些数字是调试包自身的统计，不能代替外部帧率测量。

### 未验项与已过时的旧判断

**未验。** 没有手机，以下全部未执行：触控运镜、章节子列表、Canvas 皮肤与标题触区、文字字形和底栏、角色回顾与 Tips 的全流程截图；真实 SAF 与 OEM MediaPlayer/MediaCodec；音频焦点与实际口型同步；Activity 重建后的影片恢复；性能、帧预算与内存；覆盖安装、授权和旧数据迁移。主机 Stage 模拟本轮也没有重跑。

**仍成立的遗留。**

- Tips 入场 BGM0 仍在 `waitUi` 内立即提交（`runtime/mg/src/game.cpp:399–403`），与参考实现约 800 ms 淡入结束后的回调时序不同。参考文件行号沿用早先自报，本次未复核。
- 冷目录查询仍走 `TreeData.java:137`，位图首次打开仍在 `Bridge.java:702–710` 同步进行。
- 永久阻塞的提供方可占住有界打开线程，永久阻塞的 MediaPlayer 调用会推迟其 Looper 上的后续操作；媒体模拟只验证了超时与所有权断言。
- 空选择窗皮肤仍由 JNI 按消息窗可见性导出（`android/jni/bridge.cpp:272–276`）。

**已过时。** 下列早先判断在复测版中已不成立；对应功能只在桌面 JNI、核心用例或 Java 模拟里验证，真机部分仍未验。

- “`bridge.cpp:173–190` 分派止于 op23”，现含 op24–26（192–194 行）。
- “`tests/Bridge.java:158` 断言默认 rightClickMenu=true”，现断言默认 false（174 行），op24 可显式开关（179–180 行）。
- “`bridge.cpp:25、34、80` 仍为旧音频绑定，待接 pending 与动作 3/4”，已接（25、40、83–88、97–102 行）。
- “整套 host.py、六档、sample.py、verify_apk.py、签包未运行”，主机部分已由统一流程跑完；装机仍未运行。

**本次整理无法证实的。**

- 最终日志里的 `PASS logging`、`v2 baseline intact`、`channel8 warnings 0` 等汇总行，在 `tools/` 和 `tests/` 的脚本中找不到出处。
- `game.cpp:401` 的注释写 Tips 音量 0.7，402 行实参为 90，单位未核。
- `build/p23/` 下 2026-12-26 00:02 新增的 `Gemini-Bridge深度探索与反重力Skill说明.txt` 不是构建产物，本次未读未动。
- `crosscheck.py`、`coverage.py`、`slices.py`、`upstream_audit.py` 等跨章工具本轮没有日志，视为未运行。

## P2.3 独立复核入口 · 2026-12-25

[四份核查独立复核、证据表与回退说明](reports/P23-index.md)。本批仅静态读取 ZIP/源码/既有记录；未运行构建或测试、未安装或运行游戏。APK 现有哈希与登记吻合；P2.2 独立回退副本 98 项 `mismatches: []`。尚无可用外部 SDK ADB 设备列表；手机、模拟器端到端均未证实。回退目录：`build/rollback-p22-826c70d7/`；先保留首败与日志，再按 manifest 核验恢复，勿覆盖历史/旧回退、上游、签名材料或用户数据。

## P2.3 目标澄清 · 2026-12-25

最新用户要求和下一上下文开工点见 [P2.3 手机与 PC 一致性目标交接](HANDOFF-寒蝉-A+运行时-P2.3-手机PC一致性目标-20261225.md)。重要更正：两根手指同时点是鼠标右键并执行关闭对话框/原版右键行为，不是双击单指也不是打开菜单；三根手指按住是 Ctrl 强制加速，和菜单里的已读加速完全分开；角落悬浮入口只做安卓宿主系统级菜单；游戏内标题开始界面、右下角开始/设置/存读档/历史菜单必须保留 PC 原版流程；口型同步是下一版本硬验收项。Gemini 11–14 提示词见 `gemini/`，压缩包为 `gemini/Gemini-11-14.zip`。只有第一章真机完成这些验收后才适配其余七篇。

### 第一章实现批次 · 2026-12-25

以下按本次提供的七份作者自报登记。源码位置、命令结果和日志均沿用自报口径。本次只更新交接记录，未重跑任何构建、测试或设备检查。P2.3 仍待第一章完整验收。

#### 实现自报

1. **手势与 UI 状态模型。** `FrameControls` 增加 pointerId 事件。有效单指抬起即时发 tap，并使用按下时的 page/typing 快照。双指的当批判据为第二指在 80 ms 内加入、距离不超过 42 dp、手指未移动且总时长不超过 215 ms。换指、移动、超时、取消或三指介入使该点击失效。三指发带 epoch 的 hold。降至不足三指、取消或进入忙/非活动门禁时发释放，并拒绝迟到输入。忙帧不排队或回放事件，上下滑发历史请求。旧 `fire()` 保留为空操作。Unicode 和视口算法保留。新增 `GameUiState` 帧栈，覆盖标题、阅读、隐藏窗、游戏和宿主菜单、设置、存读档、历史、选择、影片、章节预览与结束、Tips、Extras，记录父帧、脚本页、调用深度、音轨位置和强制快进。当批仅完成模型及纯 Java 断言，Activity 接口与引擎副作用留给后续批次。见 `FrameControls.java`、`GameUiState.java`、`tests/Controls.java`。
2. **Activity 和舞台。** 授权验证后启动第一章真实 init/flow。标题接本机帧资源及开始、读档、设置、进度解锁的附加入口和退出确认。旧第四日样片与其档 01 移到宿主诊断。共用舞台接章节预览、章节结束、Choice、Tips、设置及手动存读档，保存和回标题有确认，子界面回来源状态。右下角游戏控件和宿主入口分开，宿主用安全黑边或预留顶边。Stage 用 pointerId 分派，worker 再核对左键的页、打字和等待状态，Ctrl 松指走独立队列。历史按原序展示和交接音轨，影片按请求和实例收口，记录超时、恢复位置和帧耗。当批只完成 Java 侧，作者当时看到 JNI 分派止于 op14。见 `MainActivity.java:175–218、298–377、498–530、618–807、873–1037、1072–1090、1142–1221`、`ScenePainter.java:81–106、152–216`。
3. **语音解码与播放器。** `VoiceEnvelope` 用两个后台线程从已授权 URI 解码，限定队列、时限和包络长度，处理描述符切片、缓冲区偏移、PTS 及 8/16 位与浮点 PCM，计算全声道 50 ms 正峰。Bridge 按实例、代次和播放位置采样，在准备、暂停、静音及失败等状态屏蔽旧数据。历史暂停现场音轨并保留准备状态，使用 22/23 槽重播，短暂失焦继续保留批次占用，关闭后恢复合格实例。见 `VoiceEnvelope.java:18、33、137`、`Bridge.java:116、174、293、323、363`、`runtime/mg/src/game.cpp:949`。
4. **C++ 核心、存档与脚本。** 现场口型分开校验角色、图层及图层/槽代次，Console 正峰严格大于 0.3 和 0.7 时切帧。抢占、替图、淡出、切景、快进和无声时切断旧口型或恢复安全静态帧，画风和语言变更时重解析。历史按条目提交语音，串行推进批次，22/23 槽内最多两声并行，余下声音分波继续。格式 2 增加可选 `voices`，兼容缺字段旧档，读档停旧音、清历史并用普通播放恢复语音。手动档支持 01–30，槽摘要只读，禁存保留原档。实际执行 `flow/Title` 回标题，按进度进 `ViewTipsDisplay`，按原下标解锁 Tips，章末返回恢复原 BGM 和普通语音。普通已读与强制快进独立，channel=8 的发声和显式等待被拒绝。见 `runtime/mg/src/game.cpp:210、376、393、435、464、485、790、834、895、937、991`、`text.cpp:113、153`、`save.cpp:164、196、253、275、402、409`、`commands.cpp:184`。
5. **JNI 分派与帧字段。** op3/4 接入手动档 01–30，0 兼容 01，op16 查询 30 档。op8 提供平行的 `historyVoice`，op17/20 播放和停止历史语音。帧导出标题本机资源、口型、Tips、解锁、存档/UI 门禁等状态及图层备用 URI。op22 纯刷新，op23 在点播成功后轮询历史槽并导出 `historyTick`。当批在桌面验证这些接口，Activity 当时尚待消费历史轮询、回退 URI、`replayed` 及原生解锁字段。见本批 `build/p23-jni-bridge/jni-same-pace.log` 和后续集成所列 `android/jni/bridge.cpp:159、172、175`。
6. **清单与交付工具。** 清单沿用 `org.higurashi.aplus.lab` 和 API 26/35，设置版本 3 / 0.2.3-p23，仍为调试包清单且无权限项。该批 Java/DEX 局部检查采用含 `GameUiState` 的七类白名单。主机入口编译新状态类，真实播放工具改用固定第一章 ID 和 82 项 `DataProfile` 检查，保留六档和拒错断言，目标报告为 `reports/P23-play.json`。打包工具以 `build/p23/higu-debug.apk` 为目标，签后报告为 `reports/P23-signed.md`，验收成功后才替换 P2.3 目标。见 `android/AndroidManifest.xml:1–10`、`tools/host.py`、`tools/verify_play.py`、`tools/sample.py`、`tools/verify_apk.py`。
7. **局部集成。** 作者报告 Activity 在点播成功后按 `historyTick` 走 op23，结束或暂失焦停轮询，退出依次 op20、恢复现场音轨、op22。已在实际播放且实例合格时从语音槽 6–13 取峰，获焦后纯刷新，主图解码失败尝试备用 URI。附加内容、全局 Tips、角色回顾和章末新/本章 Tips 接原生字段，重开同位置 UI 以请求号识别，存档再次检查 `canSave`。双指按 PC 配置进游戏内右键菜单或隐藏消息窗，换指不触发。Ctrl 松指和取消直接投递清除。生产 Java 与 DEX 白名单统一为八类，含 `VoiceEnvelope` 与 `GameUiState`。见 `MainActivity.java:254、307、337、432、527、539、599、650、671、814、828、1234`、`Bridge.java:173、299、317、329、369、389、496、513`、`tools/sample.py:14、17、63`、`tools/verify_apk.py:14、18、37`。

#### 首败与诊断记录（作者自报）

| 批次 | 保留的第一次失败和后续诊断 |
|---|---|
| 1 · 手势 | 首次 `javac` 指向 `build/controls-local-20261225` 时报告找不到 `GameUiState.java`。作者归因于 Windows 映射路径写错，称已清理误写副本。 |
| 2 · 舞台 | 显式生产源名单漏 `VoiceEnvelope`，`javac` 退出 1，共 5 处无法解析。见 `build/p23-ui-java-dvrb5K/java-first.log`。 |
| 3 · 音频 | `build/p23-audio-first/media-host.log` 记录原 59 项通过但缺两个新接口。`build/p23-audio-replay-red/media-host.log` 记录 112/113，暂停被误判为重播完成。 |
| 4 · 核心 | `build/p23-core-resume-20261225/first-ctest.log` 为 8/9，Tips 返回有四个失败断言。作者按首击补字、次击及 500 ms 关窗等待补齐输入再复测，仍检查回到 Tips、Extras、标题。真实流程首次仅轮询未到标题，见同目录 `real-flow.log`。 |
| 5 · JNI | 首败 `stable page save and interface gates`，后续又暴露调用栈假设和缺帧测试推进节奏差异。作者称按静态脚本对照修正假设和步骤，日志在 `build/p23-jni-bridge/`。 |
| 6 · 交付工具 | 来稿未列异常首败。旧 P2.2 DEX 缺 `GameUiState` 被拒是预期的负向检查。 |
| 7 · 集成 | `build/p23-integration-6trzqk4y/java-first.log` 记录漏 `VoiceEnvelope` 的 5 处编译错误。`controls-first.log` 记录较宽双指未触发右键。`media-first/media-host.log` 为 15 组通过、1 组失败，114/115，未实际播放仍返回非零峰值。`jni-build.log` 保留遗漏主机日志后端所致 `undefined reference to mg::logLine`。 |

#### 后续局部结果（作者自报，未独立复验）

| 批次 | 执行范围与结果 |
|---|---|
| 1 · 手势 | 作者用隔离输出 `build/controls-local-final-20261225` 编译并运行 `org.higurashi.aplus.lab.Controls`，输出 `PASS pointer gestures, release gate, state parents, Unicode and viewport ratios`。覆盖纯 Java 手势、返回模型、Unicode 和 20:9/16:9/4:3 视口。 |
| 2 · 舞台 | 本机 Android 35、Java 8 生产源码编译退出 0，含 3 条选项警告及过时 API 提示。独立 Controls 同输出，D8 退出 0，`classes.dex` 非空。见 `build/p23-ui-java-dvrb5K/{java-final,controls-final,d8}.log`。 |
| 3 · 音频 | 从 `higu-runtime` 执行 `python -I -B -X utf8 tests/media_host.py --source android/java/org/higurashi/aplus/lab/Bridge.java --work-dir build/p23-audio-complete`，作者报告 16 组、113/113，含原 59 项。同批报告 Java 8 编译和 JNI 描述符局部检查通过。见 `build/p23-audio-complete/media-host.log`。 |
| 4 · 核心 | `ctest --test-dir higu-runtime/build/p23-core-resume-20261225 -V` 报告 9/9，含既有 399 个检查、新核心 92 个检查及 channel=8、跨进程写读档。NDK `-fsyntax-only` 退出 0。隔离第一章流程在受控进度下覆盖 82 MG、标题/预览返回及解锁后 Extras/Tips 往返。见 `build/p23-core-resume-20261225/{final-ctest,real-flow-progress}.log`。SDL 未构建或运行。 |
| 5 · JNI | 隔离桌面 `-Xcheck:jni` 最终报告 PASS，覆盖两条 OP 请求、章末继续/Tips 返回、存读档、历史专用槽、两角色注入峰值、暂停和缺帧回退。另报 NDK 语法、Java 8 编译及 Java 媒体模拟 16 组、113/113。见 `build/p23-jni-bridge/jni-same-pace.log`、`android-media/media-host.log`（同目录）。 |
| 6 · 交付工具 | 自报四个 Python 工具语法和 help、纯 Java Controls、七类白名单 Java/D8 及仅清单 AAPT2 检查。校验器按预期拒绝旧 DEX，`DataProfile` 核到固定 ID 与 82 项，比较了两组六档循环和 25 个 AST 断言。该批未执行六档播放，也未产出 P2.3 APK、播放或签后报告。 |
| 7 · 集成 | 自报 Java/D8 退出 0，`PASS production Java/DEX whitelist 8`，Controls 复测通过。以同一 `media_host.py --source android/java/org/higurashi/aplus/lab/Bridge.java` 改用 `--work-dir build/p23-integration-6trzqk4y/media-final`，报告 17 组、122/122，含焦点恢复、历史暂停及备用位图。桌面 JNI 运行两条 OP 请求、PC 353 运镜等待、章末 Tips 和 PC 12 存读档/重播，口型峰值由回调注入。单跑 `ctest --test-dir build/p23-integration-6trzqk4y/core -R '^p23_core$' -V` 为 1/1、92 项零失败。隔离 MinGW 与 NDK ARM64 链接和三条 JNI 描述符核对完成。见 `build/p23-integration-6trzqk4y/` 内最终 Java、D8、Controls、媒体日志及 `jni-first-run.log`、`core.log`。 |

核心、交付工具和集成批次均报告现有 P2.2 APK SHA-256 仍为 `826c70d7b30ef6dff5db45e3b36bb74adb69a9d55c23b2f313c9b16353c2df5f`。上表的 Java 模拟、桌面 JNI、NDK 语法/隔离链接和主机 CTest 各自保持原覆盖范围。

#### 未完成和未执行的整套验证

- **交付物与完整回归。** 作者最后一批交付到源码、隔离 Java/DEX、原生编译和局部回归。统一流程的 `host.py`、`verify_play.py`、`sample.py`、签后 `verify_apk.py` 与六档真实全程/新进程回归还未完成。P2.3 成品 APK、签名、成品 16 KiB 布局与播放/签后报告待统一流程确认。
- **PC 流程与语音兼容。** 独立章节跳转及画廊解锁列表仍缺 Android 入口。角色回顾条件自报已接线，通关后的完整流程、原版章节临时场景和音轨恢复及精确像素待核。桌面 JNI 仍记 `Unsupported voice channel 8`，PC 上该请求的播放及与 SE 槽的抢占关系待单独核对。见 `build/p23-integration-6trzqk4y/jni-first-run.log:6`、`game.cpp:376、435、795`。
- **同步 I/O。** 包络解码已移出游戏循环，主播放器 `setDataSource`、`release` 和首次位图读取仍有同步调用。慢 SAF 与 Binder 的实际耗时待测。见集成批 `Bridge.java:153、283、469`。

#### 未测试设备

七份自报均无 Android 模拟器及手机运行结果，PC 游戏也未运行。真机触控、影片恢复、实际 PCM 到画面的同步、SAF/OEM 和音频焦点、低端与中端设备帧耗及截图对照均待第一章设备验收。后续章节仍以最新交接的第一章硬门为准。

## P2.2 · 2026-12-13 14:41 北京时间 · 第一章手机复测版

[主包 0.2.0-p22](build/sample/higu-debug.apk) · [覆盖安装和复测](reports/P2-build.md) · [签后验收](reports/P2-signed.md) · [91 文件指纹](reports/P2-source-sha256.json) · [报告 02–10 索引](reports/P22-index.md)

- `org.higurashi.aplus.lab`，versionCode 2，arm64-v8a，最低 API 26，目标 35。1,540,569 字节。SHA-256 `826c70d7b30ef6dff5db45e3b36bb74adb69a9d55c23b2f313c9b16353c2df5f`。证书 `bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc` 与 v1 主包一致。v2/v3、zipalign、四个 ELF LOAD 16 KiB、DEX 和 JNI 入口、白名单及 CRC 均通过。只使用原本机调试证书，主构建缺密钥会中止。不要使用备用脚本或换签、卸载、清数据。APK 没有随包脚本、媒体或 DLL。
- 先保全 v1 的 82 个登记文件、主包、报告、配置等，见 `build/rollback-v1-20261213-125755/manifest.json`（101 项已复核）。首个 v2 候选 `build/p22-candidate-2bee4e6f` 未含最后的菜单抢占与返回键修正。始终以当前主包哈希为准。保持固定上游、PC 目录、旧工程和签名材料原状，未联网发布或运行 PC 游戏。输入 ID 仍为 `334a56418617e4da9ebbe2306c8d6ef4df784a737e8ff79c747be4b36a91d188`。
- **真机证据只来自用户对 v1 的反馈**。OP 和对话可用，但对话卡顿、部分动效瞬切或无点击响应、切立绘不全、UI 遮挡。用户尚未提供具体卡点的脚本名和 PC。开发机未连接可供验收的 Android 设备。v2 未做真机安装、覆盖升级、帧率测量、音画、授权或触控验收。P2.3 仍未通过。

### 改动及首次失败

- `build/p22-red.log` 初测 22 项播放断言中 17 项失败，含首句被跳过导致未建档的连带失败。首轮修复后还存在自动延时起算过晚、旧快进测试要求同帧越过两页。即时文本改为输出时起算，语音与阅读时间并行。快进一帧最多通过一页，单独断言下一帧才能翻下一页。保留 `Instr.line`，增加紧邻 MGSC 行标记元数据，不改变 PC。按数据标识、脚本和行号范围存全局已读，第四日自动定位不记为已读。三指按住可越过未读，松开、取消、进菜单和退后台停止。手动档沿用格式 2 的停稳页与下一 PC，增加可选布局、表情和等待字段，禁存时不替换原档。
- `build/click-check/baseline.log` 38 项中 10 项失败。正常翻页和计时点击不再截断非阻塞动作。`needsTick()` 让打字、计时、音轨等待、震动、自动播放、过渡、移动持续推进，静止页停刷。Canvas 增加旧场景、遮罩、淡变、角度、锚点、透明度和优先级处理。读取用户目录中的窗口底图、标题和场景资源。按 768 高度的 UI 坐标排整页，字形及换行转换到 UTF-16，触控不再由文本滚动框拦截。设置和选择按钮由 Android 绘制。
- `build/images-check/baseline.log` 197 项中 130 项失败，含新接口和路径探测断言。立绘优先本套脚本表情，再在本目录尝试其他帧。日文扩展按语言优先，背景单独开关。第一章 1291 个字面请求按目录静态统计，强制后缀 0 时 CGAlt、OGSprites 仅命中 524、527。依次按原表情和备选帧，分别命中 1288、1291。缺图按套装顺序继续回退。媒体路径按物理候选缓存，屏内位图保留引用，减少同屏多图挤出缓存后的反复解码。
- `build/p22-captured-v1.log` 旧播放器模拟 5 通过、1 失败、2 跳过。旧槽迟到错误改写提示。新桥接在游戏线程异步准备，4 秒看门狗，播放器实例及代次检查，焦点变化和耳机断开处理。`VideoView` 禁用单独焦点，点击、错误、自然结束和超时按当前实例收口。模拟旧语音槽 6 在被抢占前捕获监听器，新语音准备中和启动后分别投递，`build/p22-release-media.log` 8 组 59/59 断言通过。模拟只覆盖音频桥接，未证明系统播放器与视频行为。
- 单击推进、双击菜单、上下滑打开历史、三指按住快进、片头单击跳过。双击判断窗 215 ms。菜单优先放右黑边，平板可放上黑边，空间不足隐藏，仍可双击或系统返回。选择界面系统返回不再直接丢弃进度。普通与第四日各一个手动槽，保存前确认覆盖。

### 最终验收与剩余问题

- `build/p22-release-host.log` 生成 8 张分章表，CTest 6/6。unit 42、audio 10、image_lookup 197、click_wait 39、playback 43、text_flow 68，共 399 个检查。`tests/Controls.java` 覆盖手势、取消、菜单释放、返回键、Unicode 和 20:9、16:9、4:3 视口。Python 单测 22/22，模拟 SAF 的 82 MG、目录校验、缓存复用、异常和保留旧缓存通过。
- 桌面 JVM 跑实际 JNI。正常开局命中标题、OP 请求和遮罩。`onik_000` 四层运镜等待点下一 PC 353，经 100 次 100 ms 更新后继续，中点帧内容改变。合成测试另测点击中断、快进及自然终态。第四日 PC 12 存读档、历史、四套音乐、两人同屏切换三种立绘和窗口皮肤路径通过。连续 20 次稳定帧未新增成功图片查询。未测安卓实际画面像素。
- [六档](reports/P1-play.json) 整章自动推进到通关并返回标题，与 v1 的整章统计相同。每档连续与新进程读档 91 条记录完全相等，含 41 文本、16 语音，返回 `onik_004` PC 903。新增层状态令 v1/v2 的序列化摘要不同，存档及结束位置、两处页面摘要一致。曾从隔离副本加载六份旧主机测试档，均到 PC 903。错误 ID 仍拒绝。五个[跨章片段](reports/P2-slices.json) 通过，八章独立交叉检查 639 脚本、105 种操作、645731 调用。新版兼容清单 46 已实现、29 部分、14 空操作、16 未识别。调整了若干仍待设备核验项的分类。
- 02–10 只完成向量索引及部分验证，72 组不等于 72 组通过。中文显示槽半角标点与续写、空历史行和打字计数有修正。纯拉丁文本自动补空格、空名格式、历史提交点仍与部分参考有差异。首图解码、SAF 打开与 setDataSource 仍在游戏线程，慢提供方可能卡顿。遮罩、滤镜时机和缓动为近似。实时口型、历史语音重播、完整音量淡变、Tips 和碎片 UI、选项改选与随机数、Activity 重建后自动续播仍未完成。未确认用户报告的所有卡点都消失。
- 下一步按[手机复测步骤](reports/P2-build.md)优先复测旧卡点。若仍卡住，记录机型、Android、脚本、下一 PC、菜单等待类型、是否禁止输入以及等待时长。确认 OP 前后台、切画风、多层运镜帧率和旧档实际恢复。第一章以外仍只做主机验证。

## 可复现命令

在 `D:/Galgame/寒蝉鸣泣之时/安卓移植版1` 用 Git Bash 执行，先准备 [主机构建工具](reports/P1-host.md) 与 [私有 Android 工具链](reports/P2-build.md)。本机 Python 3.12.10，dnfile 0.18.0、pefile 2024.8.26。重建分章表只需在输入或提取逻辑变化时执行。勿用 `python -O`。每次 `host.py --data` 在 `local/` 新建独立的测试数据现场。

```bash
python -I -B -X utf8 higu-runtime/tools/inputs.py --pc-root ..
python -I -B -X utf8 higu-runtime/tools/make_profiles.py --pc-root .. --profiles higu-runtime/profiles
python -I -B -X utf8 higu-runtime/tools/static_mg.py --pc-root ..
python -I -B -X utf8 -m unittest discover -s higu-runtime/tests -p 'test_*.py' -v
python -I -B -X utf8 higu-runtime/tools/host.py --data ../*：1*/Hig*_Data
python -I -B -X utf8 higu-runtime/tools/crosscheck.py ..
python -I -B -X utf8 higu-runtime/tools/upstream_audit.py .
python -I -B -X utf8 higu-runtime/tools/coverage.py
python -I -B -X utf8 higu-runtime/tests/slices.py ..
python -I -B -X utf8 higu-runtime/tests/storage_host.py ../*：1*/Hig*_Data
python -I -B -X utf8 higu-runtime/tests/media_host.py --source higu-runtime/android/java/org/higurashi/aplus/lab/Bridge.java
python -I -B -X utf8 higu-runtime/tools/sample.py
python -I -B -X utf8 higu-runtime/tools/verify_apk.py
```

## P1 证据与首轮问题

1. [主机基线](reports/P1-host.md) 的两个上游目标编译成功。基线 `unit` 42 项通过，另三项依赖外部数据，未注册。新增 `audio` 10 项通过，当前 CTest 2/2 通过。Python 22/22 通过。本机 `build/host-final.log` 记录运行结果。测试和存档隔离，Windows 中文与空格路径通过。早期从 tests 子目录构建时对象绝对路径导致汇编器失败，工程根 CMake 入口解决。
2. [输入报告](reports/P1-inputs.md) · [指纹及索引](reports/P1-inputs.json) · [每个脚本来源](reports/P1-script-sources.csv)。原目录只读。1513/1513 个 MG 头表通过。中文模式 639 个脚本，中文 497、更新 132、基础 10。前七章 497 个中文版 MG 的长度与 MD5 通过，第八章 96 条对应 TXT。第二章 TXT 索引有一条 `dummy` 无源文件，原始记录长度 21、MD5 `63D9CE6C84AEB174FA6FB941D815D310`。报告把该未匹配记录单列，不计作校验成功。`onik_004.mg` 中文开时选 `CompiledChineseScripts`，关或单文件缺失时选 `CompiledUpdateScripts`。对应 TXT 不参与执行。截断的优先项拒绝加载。Android 还额外锁定了完整输入指纹，验证后的某个中文文件缺失会拒绝导入，不会静默改语言。
3. [独立静态结果](reports/P1-static.md) · [C++ 对照](reports/P1-cpp.json) · [位置频次](reports/P1-opcodes.csv)。8 份 DLL 对应配置、7 种编号排列。639 个脚本的选中路径、SHA-256 与每章每项操作频次匹配。645731 次含嵌套调用、105 个操作名。五类关键命令独立比对 313029 处参数边界和字符串摘要。1413/1413 个调用目标存在。初版少算第八章 `ShiftSection`、`JumpScriptSection`。已独立核实 `flow/FragmentChapterDisplay` 和 `flow/Title` 块入口。第五章 DLL MethodDef 行数 8192，修正元数据索引宽度后核实 132 为 ModCallScriptSection，135 为 ModPlayVoiceLS，147 为 ModPlayBGM。首次直接使用枚举名停在 `flow/Title`，因 ChapterPreview 未映射。按声明补六个别名后通过。
4. [第一章真实执行](reports/P1-play.json) 读取 `寒蝉鸣泣之时：1鬼隐篇/HigurashiEp01_Data/StreamingAssets`。数据标识 `334a56418617e4da9ebbe2306c8d6ef4df784a737e8ff79c747be4b36a91d188`。从 init、flow、OpeningQuestion、Title、ChapterPreview 到 onik_op、onik_000 和第四日。`onik_000` 清屏偏移 206，正文 277，English 槽的 YCX 摘要与原始字节一致。语音请求偏移 10728，`ps3/s19/00/992600001.ogg` 存在。`onik_004` 偏移 26330 比较 GCensor，0–1 进入 `zonik_004_vm00_n01/dialog000` 无语音，2–5 进入 `zonik_004_vm0x_n01/dialog000` 请求 `ps3/s19/04/990400085`，两侧返回后首个文本均在 26530。
5. `dialog020` 内可保存点击等待点存档，六档各在新进程读档，和各自连续运行的 91 条记录完全匹配，包括 41 条文本、16 条语音、调用栈、变量、返回位置和等待。错误版本的档被拒绝。六档另从独立空档跑到 `GFlag_GameClear=1` 并回到标题，合计访问 35/82 个脚本。每档 13862–13865 个文本回调、4648–4651 次语音请求，各有一处空参数，无非空语音路径缺失。未遍历全部 Tips 和互斥脚本。上游空实现不计作实机功能通过。

## P2.1 历史记录（已由上方 P2.2 更新）

- 本机 `tests/storage_host.py` 通过模拟 DocumentsContract 运行正式 TreeData，覆盖 82 个脚本、tips、仅校验 DLL、媒体懒查询及失败保留旧缓存。首次发现 Child 类型、按目录区分脚本键和方法签名不一致，修正后重新编译、回归和验签通过。`tests/Bridge.java` 以同一 JNI 源码验证第四日 PC 12、存读档、ADV、历史、四个音乐预设和三套立绘的实际资源路径。主机不能验证真实设备上的音画渲染、授权和后台生命周期。
- [跨章片段](reports/P2-slices.json) 是主机从指定偏移开始的五个隔离用例，各自只重放对应 init 中的资源注册指令。第六章 `_tsum_008` 在空更新目录下，3 档/流 0 和 4 档/流 1 分别播放 `yabaisemi`、`semi_r`，同时保留两流记忆。第七章中文 flow 偏移 6260 调用更新 `_mina_009_1` 后返回 6284。最初没执行注册时 4 次 SE 未命中，引入真实 `ExtraSE:SE` 后全部命中。第八章 `_mats_022` 的 3、4 档分别进入 `vm00` 和 `vm0x` 的 `dialog004`，返回后均到 342471。五个用例未命中的音频请求均为零。未验证三章各自的完整初始化和菜单。
- [上游清单](reports/P1-upstream.md) · [实际出现操作及缺口](reports/compatibility.csv) 按名称初筛有 49 项实现、26 项部分、14 项空操作、16 项未识别，代表源码分派层，不能当成设备上的实现率。第一章实际涉及 9 种空操作，包括 ModGenericCall、SetTextFade 和成就相关操作。已实现音乐流记忆、播放/淡出条件、注册和切换。Android 声音后端尚未实现完整渐变，口型、历史语音、遮罩滤镜、Tips/碎片、读档时语音重启和跨版本状态仍需校对。未添加语音前缀替换或补音。
- 下一步先按 [上机步骤](reports/P2-build.md) 在独立包名验证前台启动、重启保留目录授权、第四日字幕/音轨/立绘、手动存档后杀进程重开、片头结束或跳过。记录设备及差异，优先处理真实设备上的首个失败点。再结合 Gemini 文本报告核对 ADV/NVL 的姓名、等待和页内续行。当前不能宣称已通过真机样片验收。
