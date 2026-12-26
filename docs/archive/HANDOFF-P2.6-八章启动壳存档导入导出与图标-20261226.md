# 寒蝉 A+ 安卓运行时 · P2.6 八章启动壳、存档导入导出与图标交接

**发布时间**：2026-12-26 · **包体**：[`build/p26/higu-debug.apk`](build/p26/higu-debug.apk)（`2,852,590` B，`versionCode 6 / 0.2.6-p26`，SHA-256 `df1ed3146e9dcd2fefb3ece1b24fcb10858b6d206d1c52984dd76dd589a38721`） · **签后报告**：[`reports/P26-signed.md`](reports/P26-signed.md) · **源码指纹**：[`reports/P26-source-sha256.json`](reports/P26-source-sha256.json)（141 项）

> 当前工作区无 ADB/真机连接，P2.6 **未安装、真机待测**。以下验收结论限离线静态、桌面 JVM、模拟 Android 环境与签后 APK 检查。

## 1. PC 与手机存档是否共通？

**结论：不兼容（双向均不兼容），请勿将 PC 存档直接放入导出包导入手机，也勿将手机 JSON 拷入 PC。**

| 维度 | PC 版（MangaGamer Unity / 07th-Mod） | 手机安卓运行时（`higu-runtime`） |
| --- | --- | --- |
| 实际路径 | `%APPDATA%\MangaGamer\higurashi01..08\`（实查 8 章目录均存在；游戏目录内仅含 `tips.json`、`bgmInfo.json` 等静态表，无存档） | `context.getFilesDir()/saves/ep0<1..8>/<dataId>/{normal\|day4}/` |
| 文件名 | `global.dat`、`save000.dat`..`save002.dat`、`qsave0.dat`（Ep05）及配套 `*.png` 缩略图 | `global.json`、`save_01.json`..`save_30.json` |
| 文件格式 | 不透明二进制 `.dat`（`save000.dat` 头 `FA 2E E9 57 7B A4 7F 9E 45 ...`，`global.dat` 头 `.. .. AF 04 2D B6 4E AE 45 ...`）+ PNG | 明文 UTF-8 JSON（手动档 `version: 2`） |
| 状态绑定 | Unity 运行时自身序列化 | 绑定本运行时 `dataId` 与编译后 `.mg` 的 `pc`/`stack` 偏移（不同 `dataId` 亦不互通） |

实查 `%APPDATA%\MangaGamer\` 各章文件数：Ep01/02/04/07/08 各 5 个（`global.dat` + `save000/001` `.dat/.png`），Ep03 共 3 个（`global.dat` + `save000` `.dat/.png`），Ep05 共 7 个（含 `qsave0.dat/.png`），Ep06 共 7 个（含 `save002.dat/.png`）。两者仅剧情标志 ID 语义沿用 MangaGamer/07th-Mod，持久化格式完全独立。

## 2. P2.6 改动亮点

- **应用名与定制桌面图标**
  - [`android/AndroidManifest.xml`](android/AndroidManifest.xml) 应用名由 `寒蝉 A+ · 鬼隐测试` 改为 **`寒蝉鸣泣之时`**，新增 `android:icon="@mipmap/ic_launcher"`。
  - 定制蕾娜主机版萌绘全出血无白边图标：自适应图标（`mipmap-anydpi-v26/ic_launcher.xml` + `ic_launcher_bg.png`/`ic_launcher_fg.png` `432×432`，贝雷帽最大半径 `297.7 px`，完全位于 `66dp` 安全区 `R=313 px` 内）+ 5 档传统 `ic_launcher.png`（`mdpi`–`xxxhdpi`）。
- **取消自动进游戏与全屏 8 章启动壳**（[`MainActivity.java`](android/java/org/higurashi/aplus/lab/MainActivity.java)）
  - 移除旧版启动/选完目录即自动 `start(-1,false)` 的逻辑；现 `start(-1,false)` 仅保留在显式点击 **`开始游戏`** 时触发（`MainActivity.java:863`）。
  - 全屏铺满含挖孔区：`LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`（API 28+，`MainActivity.java:190`）、`setDecorFitsSystemWindows(false)`（API 30+，`MainActivity.java:194`）、透明系统栏与安全 `WindowInsets` 交互层。
  - 左上角磨砂可展开章节选择框（2 列 8 章网格，按返回键优先收起）；底部左侧展示标题、状态条、**`开始游戏`** / **`选择数据目录`** 与手势说明；右上角提供 **`导入存档`** / **`导出存档`** / **`诊断`**（诊断框展示 `0.2.6-p26 (build 6)`、8 章状态及 Ep01 就绪时的 **`第四日样片`** 入口）。
  - 每章独立持久化 SAF 目录（`tree_ep01`..`tree_ep08`）与 `selected_chapter`。首次启动一次性迁移旧 `tree` 键（置 `tree_migrated=true`），保留旧 Ep01 已授权目录且不自动进游戏；选错章节目录时拒绝覆盖当前槽位，并提示绑定/切换至检测到的章节。
- **8 章无剧透主机版画风背景 CG**（`android/res/drawable-nodpi/bg_ep01..08.webp`，均 `1280×720` RGB WebP，共 `748,050` B）
  - **Ep01/03/04/05/06/07/08**：由 Nano Banana 图生图锚定主机版立绘生成。
  - **Ep02**：因生图配额 `429`，使用本机 `me1a_def_a1_0.png` + `je1.png` 合成（景深虚化摊位避免可读文字，暮蓝渐变 + 暖黄灯笼光晕；预览图 [`build/p26-checks/ep02_preview.png`](build/p26-checks/ep02_preview.png)）。图标母版预览见 [`build/p26-checks/icon_master_preview.png`](build/p26-checks/icon_master_preview.png)。
  - 全部 8 章均为无剧透构图，**Ep07 无羽入**。代码经 `getResources().getIdentifier("bg_ep0"+chapter,"drawable",getPackageName())` 动态加载（`MainActivity.java:635`），零 `R.*` 依赖；切换带 `260 ms` 交叉淡变、遮罩暗角与轻量花瓣覆盖层（`onPause`/`clearSession`/`onDestroy` 自动暂停）。
- **零权限安全 ZIP 存档导出/导入**（新增纯 Java [`SaveArchive.java`](android/java/org/higurashi/aplus/lab/SaveArchive.java)，`40,562` B，零 `R.*`/Android UI/`org.json` 依赖）
  - 通过系统 SAF 文档选择器 `ACTION_CREATE_DOCUMENT`（`EXPORT_SAVES=43`）/ `ACTION_OPEN_DOCUMENT`（`IMPORT_SAVES=44`）在 `worker` 线程读写，**零额外权限**，自动忽略 `tree-data/` 等非存档文件。
  - 包格式含 `manifest.json`（`format: "higurashi-aplus-saves", version: 1, exportedAt, chapters, files:[{path,size,sha256}]`）与严格正则路径白名单 `saves/ep0[1-8]/[0-9a-f]{64}/(normal|day4)/(global.json|save_(0[1-9]|[12][0-9]|30).json)`。
  - 安全校验：防路径穿越/反斜杠/绝对路径/目录项/重复项（含大小写冲突）/未登记或缺失项；防压缩炸弹（`MAX_ENTRIES=512`、单文件 `MAX_FILE_BYTES=4 MiB`、总计 `MAX_TOTAL_BYTES=64 MiB`、清单 `MAX_MANIFEST_BYTES=1 MiB`）；逐文件流式校验 SHA-256 与字节数，严格 UTF-8 / RFC 8259 JSON 校验（拒绝重复键，`save_XX.json` 强校验 `version==2` 与 `dataId` 匹配路径）。
  - 原子替换：先全部解包校验至 `filesDir/saves.import-<nano>/`，再按 **`saves/ep0X/<dataId>/`** 分桶原子切换（导入单章不破坏其他章节）；任一环节失败经 `.backup-<nano>` 逆序回滚并清理临时目录。
- **核心与打包同步**：`Bridge.java`、`ChapterRegistry.java`、`DataProfile.java`、`FrameControls.java`、`ScenePainter.java`、`TreeData.java`、`UiAtlas.java`、`bridge.cpp`、`game.{h,cpp}` 与 `rollback-p25-13b06eb7` 逐字节一致。打包脚本 `tools/sample.py` 增加 `aapt2 compile --dir android/res` 阶段，`tools/verify_apk.py` 锁定 16 个资源条目白名单并新增 `SaveArchive` 至 12 类 DEX 校验。

## 3. 最终 P2.6 APK 身份、签后核验与历史完整性

| 字段 | 实核结果 |
| --- | --- |
| 文件路径 / 体积 | [`build/p26/higu-debug.apk`](build/p26/higu-debug.apk) · `2,852,590` B（展开 `3,002,204` B） |
| SHA-256 | `df1ed3146e9dcd2fefb3ece1b24fcb10858b6d206d1c52984dd76dd589a38721` |
| 包名 / 版本 | `org.higurashi.aplus.lab` · `versionCode='6'` / `versionName='0.2.6-p26'` |
| SDK / 架构 / 权限 | `minSdkVersion='26'` · `targetSdkVersion='35'` · `compileSdkVersion='35'` · `arm64-v8a` · `debuggable="true"` · **0 权限** |
| 应用名 / 图标 | `label='寒蝉鸣泣之时'` · `icon='res/mipmap-anydpi-v26/ic_launcher.xml'` |
| 条目 / 压缩 | **23** 个文件条目（17 `STORED` / 6 `DEFLATED`：16 `res/` + 3 根 + 1 `lib/` + 3 `META-INF/`） |
| DEX / ELF / JNI | **12** 个生产 DEX 类（含 `SaveArchive`，`classes.dex` `304,512` B / `142,908` B 压缩） · `libhigu.so` `1,650,896` B · 4×`16,384` B PT_LOAD · 导出 `open`/`frame`/`renderFrame`/`close` |
| 签名与 CRC | `v2=true`, `v3=true`, `v1=false`, 1 signer · 证书 SHA-256 `bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`（与 P2.2–P2.5 相同） · 全部 payload CRC 通过 |
| 签后报告 / 源码指纹 | [`reports/P26-signed.md`](reports/P26-signed.md)（`4,035` B，`795091df8cff...`） · [`reports/P26-source-sha256.json`](reports/P26-source-sha256.json)（`14,741` B，`3ac9773dbbf6...`，**141 项** = P2.5 的 123 项 + 新增 18 项［16 `android/res/` + `SaveArchive.java` + `tests/save_archive_host.py`］，修改 8 项，删除 0 项） |

`android/res/` 共 16 个文件、`1,036,229` B：`bg_ep01..08.webp`（`165,996` / `32,504` / `73,582` / `105,366` / `64,082` / `115,144` / `77,194` / `114,182` B，合计 `748,050` B）；`ic_launcher.xml`（源 `251` B，APK 内 `448` B / `220` B 压缩）、`ic_launcher_bg.png`（`1,427` B）、`ic_launcher_fg.png`（`177,046` B）；5 档 `ic_launcher.png`（`mdpi` `4,762`、`hdpi` `9,415`、`xhdpi` `15,282`、`xxhdpi` `30,202`、`xxxhdpi` `49,794` B）。

**历史包与回退副本完整性（均实算 `0` 错配）**：

- `build/p25/higu-debug.apk`（`1,794,521` B，`13b06eb777e9aa442c5bb139a167db2276c73ed728f680e695282c17a873f39f`）
- `build/p24/higu-debug.apk`（`1,704,409` B，`d2cfe15d38ebb01dcf1b7077a248b9f534162ee255a6bd5b3ee2ef035760fb4d`）
- `build/p23/higu-debug.apk`（`1,663,449` B，`ec232638c6c729fe9669bc81b42bf0c54eb618e9a4c1c849439735de70e6f485`）
- `build/sample/higu-debug.apk`（`1,540,569` B，`826c70d7b30ef6dff5db45e3b36bb74adb69a9d55c23b2f313c9b16353c2df5f`）
- 回退快照：`build/rollback-p25-13b06eb7`（`129/129`）、`build/rollback-p24-d2cfe15d`（`119/119`）、`build/rollback-p23-ec232638`（`101/101`）均 `bad=0`；`reports/P25-{ch1-play.json,signed.md,source-sha256.json}` 与 `reports/P24-{play.json,signed.md,source-sha256.json}` 原样保留。

## 4. 全套离线回归结果

全部日志位于 [`build/p26-checks/release/`](build/p26-checks/release/)（因 C++/JNI/`Bridge.java`/`ChapterRegistry.java` 未改动，`return_title_host` 与 `force_hold_host` 复用 `build/jni-test/higu.dll`，未重跑 P2.5 的 CTest/六档/桌面性能基准）：

| 检查项 | 结果 | 日志路径 |
| --- | --- | --- |
| 构建与签名（`tools/sample.py`） | exit 0（含 3 条 javac `-source/-target 8` 及过时 API 提示） | [`sample.log`](build/p26-checks/release/sample.log) |
| 签后 APK 验收（`tools/verify_apk.py`） | exit 0（23 条目、12 DEX、4×16,384 PT_LOAD、v2/v3、CRC OK） | [`verify_apk.log`](build/p26-checks/release/verify_apk.log) |
| APK 条目清单 | 23 条目（17 `STORED` / 6 `DEFLATED`）大小与压缩方法核对 | [`apk_entries.log`](build/p26-checks/release/apk_entries.log) |
| Python 单测与打包契约（`unittest discover`） | `Ran 47 tests in 0.332s — OK` | [`unittest_discover.log`](build/p26-checks/release/unittest_discover.log) |
| 存档 ZIP 导出/导入安全测试（`save_archive_host.py`） | `PASS: 67 checks`（空导出、多章往返、单章保他章、SHA/炸弹/穿越/JSON/原子回滚） | [`save_archive_host.log`](build/p26-checks/release/save_archive_host.log) |
| SAF 与旧数据隔离（`storage_host.py`） | `PASS TreeData: 82 MG, tips, ...` | [`storage_host.log`](build/p26-checks/release/storage_host.log) |
| UI 图集与降级（`ui_atlas_host.py`） | `PASS UiAtlas: 20 normal + 20 hover Tips, ...` | [`ui_atlas_host.log`](build/p26-checks/release/ui_atlas_host.log) |
| 三比例主机图文预览（`ui_preview_host.py`） | `PASS 1468 assertions`（16:9、20:9、4:3 桌面 Java2D PNG） | [`ui_preview_host.log`](build/p26-checks/release/ui_preview_host.log) |
| 返回标题专项（`return_title_host.py`） | `PASS Stage return title, 466 checks, 436 native ticks` | [`return_title_host.log`](build/p26-checks/release/return_title_host.log) |
| 三指跨场景持续加速（`force_hold_host.py`） | `SUMMARY: 134 checks, 0 failures — PASS ForceHold all 9 scenarios` | [`force_hold_host.log`](build/p26-checks/release/force_hold_host.log) |
| 模拟 Android 音频（`media_host.py`） | 当前 `Bridge.java`：`27 通过，0 失败，0 跳过；断言 196/196`（历史 v1 基线：`5/1/2，43/44`，符合预期） | [`media_host.log`](build/p26-checks/release/media_host.log) |

## 5. 手机实测清单

1. **覆盖升级，勿卸载、勿清数据**：包名与调试证书沿用 P2.2–P2.5，直接执行 `adb install -r higu-runtime/build/p26/higu-debug.apk`（**严禁卸载或 `pm clear`**，否则丢失旧存档、已读与目录授权）。
2. **启动行为与旧 Ep01 目录迁移**：首次打开应停留在 8 章启动壳、**不再自动进入游戏**；确认原已授权的 `HigurashiEp01_Data` 仍自动识别就绪，旧存档/已读/设置完整保留。
3. **桌面图标与名称检查**：在桌面与近期任务中确认应用名为 **《寒蝉鸣泣之时》**；检查圆形/圆角矩形/方形遮罩下蕾娜贝雷帽无裁切、四周无白边或接缝。
4. **8 章启动壳视觉与交互**：点击左上角章节选择框，逐一浏览第 1–8 章，确认背景交叉淡变、全屏铺满挖孔区无黑边、返回键优先收起选择框；重点目视 **Ep02 合成背景**观感与 **Ep07 无羽入**。
5. **逐章绑定与第 2–8 章进游实测**：逐章点击 **`选择数据目录`** 绑定对应 `HigurashiEp0X_Data` 并点 **`开始游戏`** 进入（另可故意选错章目录，确认拦截覆盖并提示切换/绑定）；核查右上角 **`诊断`** 显示 `0.2.6-p26 (build 6)` 与各章状态。
6. **存档 ZIP 导出与导入**：先点 **`导出存档`** 保存至本机可见目录，核查生成 ZIP 可正常分享/备份；测试导回后存档/已读完整恢复、单章包不覆盖其他章节；无存档时应友好提示。**勿把 PC `.dat` 混入导出包导入。**
7. **仍待真机确认的项**：
   - 本版所有实机安装、视觉、触控与 SAF 实测（含 `WindowInsets` 在挖孔/刘海屏与折叠屏/平板上的排布）。
   - 沿用 P2.5 待真机确认项：真实 FPS / `dumpsys gfxinfo`、内存峰值（`visible + 40 MiB cache`）与 `onTrimMemory`、三指跨场景持续加速手感、Ep02–08 原版 UI 图集提取、`voice ch 9`（5 处告警）、音频焦点切换与口型同步。
