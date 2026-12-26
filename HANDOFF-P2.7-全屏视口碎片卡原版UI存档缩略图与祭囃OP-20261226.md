# 寒蝉 A+ 安卓运行时 P2.7 交接文档：全屏视口、碎片卡网格、原版 UI、存档默认保存与缩略图、祭囃 OP 汉化

> **给新对话执行模型的完整任务说明。**
> **模型与思考强度**：与上一对话一致（`Gemini Helium (XHigh)` / `gemini-helium-xhigh`）。
> **额度硬截停规则（用户明确要求）**：执行过程中随时关注剩余额度；**只要额度低于 5%，必须立即截停**（停止启动新任务/不唤醒多余 worker），盘点当前磁盘上已完成与未完成的工作，并写一份**详尽的中文交接文档**直接回复给用户，方便换其他模型继续。本交接生成时剩余额度为 **37%**（预计 `2026-12-26 22:46:28 +08:00` 重置）。

---

## 0. 开工前必读与基线环境

- 工作目录：`D:\Galgame\寒蝉鸣泣之时\安卓移植版1`（**不是 git 仓库**；Windows 11 Pro，PowerShell 5.1 / Git Bash 均可用）。
- 各章 PC 游戏数据目录：`D:\Galgame\寒蝉鸣泣之时\寒蝉鸣泣之时：1鬼隐篇\` .. `寒蝉鸣泣之时：8祭囃篇\`（绝不修改原数据，绝不把原版版权素材打包进 APK）。
- 先按顺序读取：
  1. 本文件。
  2. `higu-runtime/STATUS.md` 顶部的 **P2.6** 段（历史 P2.5/P2.4/P2.3 段保留勿删）。
  3. `higu-runtime/HANDOFF-P2.6-八章启动壳存档导入导出与图标-20261226.md` 与 `higu-runtime/HANDOFF-P2.5-性能三指修复与八章适配-20261226.md`（需要背景细节时查）。
  4. **必须用 `read_file` 亲眼查看以下 7 张用户实机反馈截图**（已永久保存在工作区，与本文一一对应）：
     - `higu-runtime/build/p26-phone-feedback-20261226/01-gameplay-small-box.jpg`
     - `higu-runtime/build/p26-phone-feedback-20261226/02-chapter-end-small-box.jpg`
     - `higu-runtime/build/p26-phone-feedback-20261226/03-ep08-fragments-list.jpg`
     - `higu-runtime/build/p26-phone-feedback-20261226/04-ep06-title-overlay.jpg`
     - `higu-runtime/build/p26-phone-feedback-20261226/05-ep06-preview-overlay.jpg`
     - `higu-runtime/build/p26-phone-feedback-20261226/06-choice-alignment.jpg`
     - `higu-runtime/build/p26-phone-feedback-20261226/07-saveload-default-load-no-thumb.jpg`
  5. 先建立 P2.6 独立回退快照 `higu-runtime/build/rollback-p26-df1ed314/`（复制 `reports/P26-source-sha256.json` 全部 141 项 + `build/p26/higu-debug.apk` + `reports/P26-signed.md` + `reports/P26-source-sha256.json` + `STATUS.md` + `HANDOFF-P2.6-*.md` 并写 `manifest.json` 核验 0 差异），再开始改代码。

### 当前基线（P2.6，已实机安装，正常流程可用）

- APK：`higu-runtime/build/p26/higu-debug.apk`
- 大小：`2,852,590 B`（`2.72 MiB`）
- SHA-256：`df1ed3146e9dcd2fefb3ece1b24fcb10858b6d206d1c52984dd76dd589a38721`
- 身份：`org.higurashi.aplus.lab` · `versionCode 6` · `versionName 0.2.6-p26` · `label='寒蝉鸣泣之时'` · `icon='res/mipmap-anydpi-v26/ic_launcher.xml'` · `arm64-v8a` · `minSdk 26 / targetSdk 35` · **0 权限**
- 签名证书 SHA-256：`bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`（v2/v3 通过；**P2.7 必须沿用同一证书和包名，直接覆盖升级勿卸载**）
- 源码指纹：`higu-runtime/reports/P26-source-sha256.json`（141 项，含 16 个 `android/res/` 文件、`SaveArchive.java`、`tests/save_archive_host.py`）
- 既有回退副本（**禁止修改/删除**）：
  - `higu-runtime/build/rollback-p25-13b06eb7/`（129 项，`build/p25/higu-debug.apk` = `13b06eb7...`）
  - `higu-runtime/build/rollback-p24-d2cfe15d/`（119 项，`build/p24/higu-debug.apk` = `d2cfe15d...`）
  - `higu-runtime/build/rollback-p23-ec232638/`（101 项，`build/p23/higu-debug.apk` = `ec232638...`）
- 本机无 `adb` / Android 设备 / 模拟器；工具链均已就绪（JDK 21、Python 3.12、CMake 3.31.6 `higu-runtime/local/cmake/cmake/data/bin/`、Ninja/MinGW `C:\msys64\mingw64\bin\`、Android build-tools 35.0.1 / platform 35 / NDK r28c 在 `higu-runtime/local/android-tools/`）。

---

## 1. 用户实机测试反馈（P2.6 · 已测《鬼隐篇》《罪灭篇》《祭囃篇》）

用户确认这三篇的**正常游戏主流程没什么问题**，并集中反馈了 **7 项明确问题/改进要求**（均附真实手机截图）：

### Bug 1（全 8 章统一）：游戏画面未填满屏幕，只在中间一小框
- **证据截图**：`01`～`07` 全部 7 张。
- **现象**：16:9 游戏舞台上下左右都有很大黑边（高度看起来只占约 70%–75%，左侧黑边远宽于右侧，整体偏右/缩小），宿主右上角菜单按钮 `≡` 孤立悬浮在右侧大黑边里。
- **用户要求**：修复全 8 章统一缩放与居中问题，让游戏画面最大化填充屏幕（例如 20:9 手机上 16:9 画面**上下贴边无黑边**，仅左右保留合理窄黑边，且严格居中；同时把宿主 `≡` 入口收拢到不侵占画面面积、不让舞台缩成一小框的位置，兼顾安全区/挖孔）。
- **排查起点**：检查 `MainActivity.java` 的 `Stage` 布局计算（`area`、`measure`/`onLayout`/`onSizeChanged`、`WindowInsets`、`host` 预留栏位与 `setDecorFitsSystemWindows(false)` / `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES` 的叠加扣减！尤其注意是不是既扣除了 `host` 宽度/顶栏高度，又对 `insets` 和 `displayCutout` 做了二次/对称缩放导致高度暴缩并偏移）。编写覆盖 `16:9`、`20:9`（含左侧挖孔 inset 模拟）、`21:9`、`4:3`、`16:10` 的确定性尺寸与居中测试断言（确保至少一边贴合可用区域、居中误差 ≤ 1px、无二次扣减！）。

### Bug 2（后 7 章统一 + 选项/预览）：界面文字与控件未对齐到正中，且标题/预览出现叠加
- **证据截图**：`02-chapter-end-small-box.jpg`、`04-ep06-title-overlay.jpg`、`05-ep06-preview-overlay.jpg`、`06-choice-alignment.jpg`。
- **现象**：
  - `02`（章节结束）：整体画框偏缩，按钮与文字受舞台缩放/布局影响视觉未居于屏幕正中。
  - `04`（《罪灭篇》标题）：游戏原版标题背景图里**自带 `寒蝉鸣泣之时解` 艺术字 Logo**，我们回退层又在中间直接叠打了纯文本 `寒蝉鸣泣之时` + `罪灭篇` + 4 个扁平矩形块按钮，显得生硬且重复叠加。
  - `05`（《罪灭篇》章节预览）：底部 `返回标题`/`开始` 是扁平黑框贴块，正文和红条/`寒蝉鸣泣之时解` Logo 重叠在一起。
  - `06`（选项界面）：三个选项条与红色渐变条在屏幕视觉上明显偏左/未居中对齐（请核查是舞台偏移还是 `ScenePainter` 选项绘制的 `x` / `textAlign` / `area` 计算问题，并核查章节中看 Tips 界面及所有居中界面文字的水平/垂直居中 `FontMetrics` 基线！）。
- **要求**：系统核查 `ScenePainter.java` 与 `MainActivity.java` 所有非阅读界面（标题、章节开始/预览、章节结束、选项、Tips、碎片、菜单、设置、存读档、历史）的居中对齐与文字基线，并补充三比例 + 带挖孔 inset 的主机预览断言（含 Ep06/Ep08 场景！）。

### Bug 3（《祭囃篇》Ep08 专属）：初次进入问是否开启 OP 的提示未汉化
- **用户原意**：初次进入游戏问是否要开启 OP 时，只有《祭囃篇》是没有翻译的版本。
- **排查起点**：
  - Ep08 只有 `CompiledUpdateScripts`（`useChineseDir = false`），无 `CompiledChineseScripts`；早前发现部分文本已在 `CompiledUpdateScripts` 内汉化（如 `_mats_001.mg`），但 OP 提示可能位于 `flow.mg` 或其他未汉化分支/脚本，或者被 `Update` 英文/日文字符串覆盖。
  - 先用只读脚本定位 `HigurashiEp08_Data/StreamingAssets/CompiledUpdateScripts/`（及 `Update/`、`Data/`）里 OP 询问语句的精确来源脚本、PC 和原文语种，对照 Ep01–07 的汉化写法。
  - 若源目录内确实没有中文译文（或存在另一份中文文件），在运行时仅对确认的 Ep08 OP 询问选项做最小精确本地化映射（不篡改用户原始游戏数据文件、不硬编无关剧情文本），并在报告中写明来源与核验结果。

### Bug 4（《祭囃篇》Ep08 专属）：碎片列表未还原原版 4×2 带缩略图卡片网格 + 玻璃破碎效果
- **证据截图**：`03-ep08-fragments-list.jpg`（现状是从上到下 8 行文字列表 + 右侧一个长条 `未阅` 按钮，毫无原版质感）。
- **用户要求**：还原 PC 原版类似 Tips 界面的 **横向 4 格 × 纵向 2 格（一共 8 格/页）** 碎片卡片网格！
  - 每个方框显示该碎片的**缩略图**（查明 Ep08 `HigurashiEp08_Data` 的碎片缩略图资源位于何处：`sharedassets0.assets` / `.resS` / `StreamingAssets/CG/` / `fragmentdata.txt`）。
  - 如果碎片处于破损状态（`Broken` / `BrokenButFixable`），卡片上方叠加**玻璃破碎效果**（优先从 Ep08 原版资源提取碎裂叠加贴图；若确无独立纹理或待提取，再用精致锐利的矢量/半透明裂纹叠加层并注明来源）。
  - 保留已阅/未阅/破损/可修复状态标识、翻页（52 块按 8/页共 7 页）、锁定规则（ID 51/52 前置条件）与点击进入/返回逻辑。

### Bug 5（全 8 章，重点 Ep02–08）：还原原版 UI 按钮与标题画面贴图，不要简陋色块贴图
- **证据截图**：`02`、`03`、`04`、`05`、`06`、`07`。
- **用户原意**：「你这所有的按键就像是一个贴图直接贴上去的一样，不管是章节中间界面、开始界面什么的，特别是那个标题界面，上面直接打几个字，下面放几块贴图。要尽量还原原版游戏的界面，实在不行直接从原版游戏里把他们按键的贴图导出来直接贴上，也比你这贴图好啊」。
- **技术路线（接续 P2.5/P2.6 的 WP-4 规划）**：
  - **严格遵守底线：绝对不要把游戏原版 `sharedassets0.assets` / `.resS` / 游戏图片打包进 APK！** 必须和 Ep01 的 `UiAtlas` / `UiAtlasData` 一样，**在手机运行期通过用户授权的 SAF 目录本地提取并缓存**（隔离缓存目录如 `ep0X-ui-atlas-v1`，Ep01 保持 `ep01-ui-atlas-v2` 不变，建议核查磁盘空间预算与冷载耗时，做好失败优雅回退）。
  - 实地探测本机全部 8 章 `sharedassets0.assets`（及 Ep03–08 的 `sharedassets0.assets.resS`）：
    - Ep01：`5.2.2f1 fmt=15` 内联 RGBA32（已实现）。
    - Ep02：`5.2.2f1 fmt=15` 内联（不同大小/哈希）。
    - Ep03–04：`5.4.x fmt=15` + `.resS`（63–86 MB）。
    - Ep05–07：`5.5–5.6 fmt=17` + `.resS`（60–79 MB）。
    - Ep08：`2017.2.5f1 fmt=17` + `.resS`（113.6 MB）。
  - 尽量做成**通用 Unity SerializedFile（fmt=15/17）+ `.resS` 流式贴图/Sprite 按名索引提取器**（而不是硬编码 8 份魔法偏移！），直接从各章原版资源中提取：标题按钮（开始/继续/读档/设置/附加/退出 + hover）、章节预览/结束按钮、菜单按钮、设置面板/滑条/九宫格底板、存档槽底框、Tips 与 Ep08 碎片卡片框/缩略图/碎裂叠加图、阅读底栏图标等；并正确对齐原版标题布局（**背景已有 `寒蝉鸣泣之时解` Logo 时不要再硬叠纯白文字标题**！）。
  - 若某章个别裁片因格式/压缩（如 DXT/ETC/BC/CRN 等）暂无法纯 Java 解码，务必实测记录具体纹理格式与解码结果，逐项打通或诚实列出仍回退的条目，严禁伪装成全提取完成。

### Bug 6（全 8 章）：存档界面默认打开「保存」而不是「读取」
- **证据截图**：`07-saveload-default-load-no-thumb.jpg`（当前左上页签默认高亮在 `读取`）。
- **现象与风险**：玩家从游戏内打开存读档想保存进度，却默认停在 `读取`，非常容易误点旧档覆盖掉当前进度。
- **要求**：
  - 从游戏内菜单 / `ChapterScreen` 等**允许保存**的场景进入存读档界面时，**必须默认打开「保存」页签**（与 PC 原版一致）。
  - 仅在标题界面等明确不允许保存的场景（`canSave == false`）进入时，默认停在「读取」页签（且禁存时禁用/隐藏保存动作）。
  - 加确定性测试断言（覆盖游戏内打开→默认保存、标题打开→默认读取、保存后切换读取、章末 `canSave` 状态）。

### Bug 7（全 8 章）：存档槽位增加截图缩略图（尽量还原原版）
- **证据截图**：`07-saveload-default-load-no-thumb.jpg`（槽 `01` 左侧大片黑空，无缩略图）。
- **要求**：
  - 保存手动档位 `save_01..30.json` 时，同步抓取当前游戏舞台画面生成轻量缩略图（如 `320x180` 或 `256x144` WebP/JPEG，仅 ~10–30 KB/槽，30 槽也不超过 1 MB！）存放在同级目录（如 `save_01.jpg` / `save_01.webp`）。
  - 存读档界面每个已占用槽位左侧展示该缩略图（保持比例、圆角/原版框裁剪）；**兼容没有缩略图的旧档**（不崩溃，显示简洁占位底板）；覆盖保存/删除时同步更新缩略图。
  - **同步更新 `SaveArchive.java`**：导出/导入 ZIP 白名单同步支持可选的 `save_XX.{webp|jpg|png}` 缩略图文件（保持向后兼容无缩略图的旧备份 ZIP！），并补充 `save_archive_host.py` 回归测试。

---

## 2. 必须保留的既有成果（禁止回退）

- **P2.5-A 性能修复**：`Bridge.java` 的 `visible` 与 40 MiB `cache` 互斥所有权（`lip_active` p95 `28.7 ms → 32.7 µs`、0 慢帧/0 解码/0 GC）、`packedPosition`、`missingImages` LRU、`_config` 缓存；`game.{h,cpp}` 脏写门控 + 10s 延后刷盘；`ScenePainter.java` 缓存与键常量。
- **P2.5-B 三指持续加速**：`FrameControls.java` + `MainActivity.java` 跨场景保持活跃指针集合、`suspendGesture`/`cancelTouches` 分离、`hasHoldToRelease()`、`refusedHoldState` 防自旋（`force_hold_host.py` 134/0）。
- **P2.5 八章引擎**：`chapter_profile.{h,cpp}`、`ChapterRegistry.java`、16 个补齐指令、Ep04 `chapterjump.json`、B 世代 Tips 与 `Data/tips.txt`、Ep08 严格旗标解析（`GHighestChapter=28`）、碎片状态机、`ShiftSection`/`JumpScriptSection`/`Return(op10)`、按章隔离 `saves/ep0X/<dataId>/`（全 8 章 `unknown=0`、Ep02–08 全通且跨进程存读档 `equal=True`）。
- **P2.6 启动壳与图标**：应用名 **`寒蝉鸣泣之时`**、蕾娜主机版萌绘自适应+传统图标（`android/res/` 16 文件）、启动/选目录/退回均**不自动进入游戏**、全屏铺满 8 章启动壳 + 左上角章节选择框 + 每章独立 SAF 目录（兼容迁移旧 `tree`）+ 8 张无剧透 WebP 背景 + `SaveArchive.java` 安全 ZIP 导入/导出。
- **历史回退与基线报告**：不得修改/覆盖 `build/p23..p26/`、`build/rollback-p23..p25/` 及 `reports/P23..P26-*`（且 `tools/verify_play.py` 仍锚定 Ep01 `DataProfile.java`，执行 `host.py` 后记得保存/恢复 `reports/P24-play.json`）。

---

## 3. 版本、验证与交付要求

- **版本号提升**：`versionCode 7` / `versionName 0.2.7-p27`，输出 `higu-runtime/build/p27/higu-debug.apk`、`reports/P27-signed.md`、`reports/P27-source-sha256.json`；同步更新 `android/AndroidManifest.xml`、`tools/sample.py`、`tools/verify_apk.py`、`tests/test_p24_packaging.py`（包名 `org.higurashi.aplus.lab` 和证书 `bc5f3929...70edc` 不变）。
- **建议验证矩阵**（全部留存到 `higu-runtime/build/p27-checks/`）：
  - `unittest`（47+）、CTest（12+）、`Controls.java`、`save_archive_host.py`（67+，含缩略图回归）、`media_host.py`（27/27, 196/196）、`storage_host.py`、`ui_atlas_host.py`（扩展 Ep01–08 fmt=15/17+.resS 测试！）、`ui_preview_host.py`（扩展多比例含左挖孔 inset、Ep06/Ep08 标题/预览/选项居中、4×2 碎片卡与破损玻璃叠加、存档默认保存与缩略图预览 PNG！）、`return_title_host.py`（466/436）、`force_hold_host.py`（134/0）、`p25_bench.py`（确保视口/图集/缩略图改动未回退 `lip_active` 或阅读性能！）。
  - 签后复验 `verify_apk.py --check-only`（v2/v3、CRC、16 KiB、DEX、exports、label/icon/res 白名单）。
  - 若需交付手机，完成后可更新 `STATUS.md`、写出 `HANDOFF-P2.7-...md`，并把新文档 + P2.7 APK 通过本机 QQ（`C:\hps\QQ\QQ.exe`，主窗口 `0xC06AC`）发给「我的手机」（发前确认窗口标题为「我的手机」并核验截图 `已发送`）。
- **诚实边界**：本机无 `adb`/真机，所有主机 PNG 预览、模拟音频和桌面 JNI 均不得冒充 Android 实机验收。若途中额度低于 **5%**，立即截停并按实盘进度写详细交接文档。
