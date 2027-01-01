# 更新日志（Changelog）

对外发布采用标准语义化版本号（如 `v0.2.11`）；括号内标注对应的内部开发里程碑代号与工程验证记录，详细归档报告见 [`docs/archive/`](docs/archive/) 与 [`reports/`](reports/)。

---

## `v0.2.16`（P2.16）

- **启动器并发隔离与内存优化**（`MainActivity.java` / `UiAtlas.java` / `TreeData.java`）：
  - 新增低优先级 `HiguScan` 后台线程负责章节目录扫描与校验，避免启动页切换章节与主运行线程 `HiguRuntime` 抢占 CPU；`HiguRuntime` 提升至 `MAX_PRIORITY - 1`。
  - 新增 `UiAtlas.verifyCache()`（按章节分锁）与 `chapterBgResCache` 资源 ID 缓存，仅对当前选中章节（及 Ep08 所需解题篇供体）即时解码图集，并在进入游戏时释放其它章节图集位图；缓存 `LauncherSurface.computeLayout()` 布局计算。
  - 优化 `TreeData.resolve()` 路径分段，消除 `String.split("/")` 正则与数组分配。
- **C++ 核心与 JNI 帧序列化极限优化**（`runtime/mg/src/` / `android/jni/bridge.cpp`）：
  - `commandTable()` 与 `Flags::ids_` 改为 `std::unordered_map`（配合 `std::string_view` 与 `tryGetLocal()`），`mgfile.cpp` 编译跳转解析改为连续 `vector` + `lower_bound`，`assets.cpp` 去 `<sstream>` 并复用查找缓冲，`game.cpp` 缓存当前脚本/已读集合并将 `saveGlobals()` 改为流式 JSON 拼接。
  - `json.{h,cpp}` 增加零分配整数写入与批量分段转义；`runScript()` 单批步进上限提至 `512`。
  - `bridge.cpp` 预读逻辑支持只读穿透 `if (GetGlobalFlag(GADVMode/GLanguage/GCensor/GHideCG))` 前向分支，解决切镜/立绘预热盲区；强制快进期间在 `Host::Audio::send` 跳过一次性非循环 SE/Voice IPC 抖动（保留 BGM 与循环环境音）。
- **图像解码与 `LruCache` 调度极限优化**（`Bridge.java` / `ScenePainter.java` / `MainActivity.java`）：
  - API 28+ 启用 `ImageDecoder`（`ALLOCATOR_SOFTWARE`）单次打开解码（API 26–27 保留 `BitmapFactory` 双通回退）；超屏高横版背景/CG 按 `displayHeight` 等比降采样；`MAX_TEXTURE_DIM=4096` 兜底 `Ep03–Ep08` 超高演职表；`WARM_BYTES` 提至 `28 MiB`（覆盖 `Ep06 fight6.png` `2560×2716`）。
  - 对纯色图 `white/black/red/alphaimage.png` 做像素校验后无损折叠为 `1×1`（原各 `7.91 MiB`），通过 `origDims` 与 `ScenePainter.layer()` 保持原始绘制边界与锚点不变。
  - 新增 `demandPin` 固定强快进帧依赖直至提交 `visible`，彻底消除 `onik_000 pc=365` 的 `LruCache` 驱逐抖动与 10 秒假死；新增 `speculativeEvicted` 冷却表与 3/4 缓存预算统计。
- **验证与模拟器实测**：
  - 宿主机 11 项回归全部通过（`unittest 48/48`、`host.py`、`media_host.py 27/27 (196/196)`、`storage_host.py`、`launcher_geometry_host.py 519`、`ui_preview_host.py 1864`、`save_archive_host.py 100`、`return_title_host.py 466`、`force_hold_host.py 134`、`ui_atlas_all_host.py` 八章冷热图集、`verify_apk.py`）。同步修复 `VoiceAudioTest.java` 在 `fresh()` 翻转 `SDK_INT` 后未重算 `expectedOpens` 的测试缺陷。
  - Android 15（API 35）x86_64 模拟器经 `libndk_translation` 直接实测原版 `arm64-v8a` APK（**非真机**）：18 秒三指强制快进（`onik_000 → onik_001`）`MediaProvider` 底层打开 `597 → 21` 次、快进保留画面 `729 → 11` 帧、同步解码平均/峰值 `93.9/841.5 → 30.5/80.7 ms`、总渲染帧数 `306 → 957`、Janky frames `3.27% → 0.84%`、`99th 36 → 26 ms`、最大 `drawIntervalMs 10067.63 → 1250.25 ms`；正常对话 `legacy jank 0.00%`（`99th = 19 ms`）。启动/SAF/OP 视频/快进/对话/历史/菜单/设置/字号 130%/跨版本存读档/后台恢复/返回标题均正常。
  - **Android 15 提示**：向 `/sdcard/Download/HigurashiEp0X_Data` 拷入大量小文件后，`ModernMediaScanner` 可能占用 `MediaProvider` 锁导致 SAF 挂起，建议先放 `.nomedia`。
- **发布身份**：版本 `0.2.16-p216`、`versionCode=16`，沿用包名 `org.higurashi.aplus.lab` 与原签名证书（`bc5f3929...`），`0` 权限、16 KiB 对齐、`debuggable="true"`，可直接覆盖升级 `v0.2.15` 及更早同证书版本；APK 不含游戏数据。
- **验证范围**：见 `reports/P216-signed.md`；已完成宿主机与 Android 15 模拟器实测，**未做 ARM64 真机验证**。

---

## `v0.2.15`（P2.15）

- **Java 死代码清理与渐变复用**：
  - 清理 `MainActivity.java` 遗留的 P2.6–P2.8 旧启动器死壳层（`PetalOverlay`、16 个未实例化视图字段、`frostedPillButton`、`roundedBox`、`pillDot`、`label`、`statusColor`、`rebuildPickerGrid`、`togglePicker`、`fragmentBadgeLabel` 及未使用常量与导入，净减 169 行）。
  - 清理 `ScenePainter.java`（未使用 `ColorFilter hot`、`titleLink`）、`Bridge.java`（只写未读的 `frameConfig`）与 `ChapterRegistry.java`（`saveRoot()`、`forDataId()`）的死代码。
  - 在 `ScenePainter.previewHighlight()` 复用 `LinearGradient`，消除章节预览与解题篇标题高亮按压时的逐帧 Shader 分配。
- **C++ 核心精简与热路径优化**（不改动存档格式与 JNI ABI）：
  - 移除 `runtime/mg/src/memory.cpp` 对 `<regex>` 的唯一依赖，替换为零分配 `std::string_view` 严格解析器。
  - 将 `TextBox` 的 `glyphLength()` 改为单遍计数，缓存 `jp`/`en` 字形数与去标签 `strippedEn()`（经 `appendPadding()` 同步 `SetDrawingPointOfMessage` 填充），消除 `bridge.cpp` 每帧重复 `stripTags()`。
  - 提取 `util.{h,cpp}` 的 `readFile()` / `writeFileAtomic()` 统一 `game.cpp` / `memory.cpp` / `save.cpp` 文件读写；合并 `setSkipping` / `setForceSkipping` 为 `setSkipFlag()`；提取 `selectArcArray()` 复用 `loadTips` / `loadChapterJump`；简化 `unlockedChapterBlock()` 等价分支并消除 `highest + 1` 溢出隐患；去除 `resolveWait()` 无用返回值、`extLen` 多余拷贝、无用 `#include` 与 `class Log;` 前置声明。
- **测试桩与工具/文档卫生**：
  - 修复 `return_title_host.py`、`force_hold_host.py`、`P24BenchJson.py` 缺失的 `TreeData` 桩方法（`variantLabel()`、`scriptWarning()`、`runtimeDataId()` 及 `profile()`），移除 `p25_bench.py` 的临时热补；补齐 `P24UiBridge.java` 的 6 参构造并移除 3 个宿主脚本的重复字符串替换补丁；为 `frame_bench.py` 补回 `chapter_profile`。
  - 移除已失效且使用旧签名密钥的 `tools/android_build.py`；修正 `README.md` / `README.en.md` 中 Python 单元测试计数（`47` → `48`）及工作区根目录 `README.md` 版本与归档链接。
- **发布身份**：版本 `0.2.15-p215`、`versionCode=15`，沿用包名与原签名证书，可直接覆盖升级 `v0.2.14` 及更早同证书版本；APK 不含游戏数据。
- **验证范围**：见 `reports/P215-signed.md`；未做 Android 真机验证。

---

## `v0.2.14`（P2.14）

- **正文字号调节（默认 100%）**：在「设置 → 画面与操作」新增 `正文字号` 选项，支持 `小 90%` / `标准 100%` / `较大 115%` / `大 130%` 四档循环切换，同步作用于正文对话框与历史记录页；采用应用级 `SharedPreferences` 持久化，切换章节自动保留，不改动存档格式与 C++/JNI。
- **对话框排版与溢出修复**：
  - 移除过时的底部 `READING_BAR_TOP = 449` 截断，释放右下竖排按钮左侧的底部空间（ADV 可用高度由 `79.9` 恢复至 `108.1` 逻辑 px）。
  - 回收 `16:9` / `20:9` 下 ADV 右侧闲置留白（可见按钮时由 `650` 扩宽至 `732` px，隐藏按钮时对称边距达 `778` px）；修复 `4:3` 下 ADV/NVL 正文与右侧阅读按钮重叠问题。
  - 移除长句强行缩字至 `23*u` 的旧逻辑，严格按用户所选字号排版，超长页自动上滑显示下方最新文字（前文可在历史记录查看）。
  - 修复 `▼` 续读标记可能压住右侧阅读按钮及旧纵坐标截断问题；将 `fontScale` 与阅读按钮边界纳入排版缓存与 `Stage.compose()` 重绘键。
- **发布身份**：版本 `0.2.14-p214`、`versionCode=14`，沿用包名与原签名证书，可直接覆盖升级 `v0.2.13` 及更早同证书版本；APK 不含游戏数据。
- **验证范围**：通过全量生产 Java 编译（`android-35`）、Java2D 宿主预览 `1,864` 项断言（含 `16:9`/`20:9`/`4:3` 多档字号与溢出上滑 PNG 目检）、启动页几何 `519` 项断言、Python 单元测试 `48/48` 及 APK 离线验签/16 KiB/CRC 验收；未做 Android 真机验证（不同系统 Serif 中文字体行高倍率仍需真机核验）。

---

## `v0.2.13`（P2.13）

- **Ep07 精确版本告警放行**：已验证的 EAgent_2 Ep07 版本现在使用独立 dataId、缓存和存档桶正常进入游戏，并显示“部分台词可能无声”提示；不再把可完成主线的资源缺口误判为无法启动。缺失语音计数仍作为风险提示，不代表语音完整。
- **原有隔离与严格匹配保留**：DLL、Tips、脚本和章节附属文件仍按精确指纹识别；基线 Ep07 无警告，近似未登记版本不会获得 EAgent_2 身份。
- **发布身份**：版本 `0.2.13-p213`、`versionCode=13`，沿用包名和原签名证书，可覆盖升级 v0.2.11/v0.2.12；APK 不含游戏数据。
- **验证范围**：Windows 宿主验证八章基线和八个备用身份导入、跨进程存读档、基线与备用存档隔离。Ep07 使用真实备用 ID 跑通 Level 0–5，每档均为 3,337 次未解析语音调用（3,335 个不同资源）；未做 Android 真机验证。

---

## `v0.2.12`（P2.12）

- **EAgent_2 精确版本支持**：为 Ep01–Ep06、Ep08 的七个已验证版本登记独立数据身份。按 DLL、实际采用的 tips、有效脚本路径与内容、章节附属文件的指纹匹配。只有精确匹配才接受已知差异（Ep03/Ep06 的 tips 换行、Ep02/Ep06 的额外空 `dummy.mg`、Ep06 的五处脚本路径变化）；额外 `dummy.mg` 计入身份但不进入运行缓存。其它数据仍遵循 v0.2.11 的校验边界：若只有 `.mg` 内容不同，则告警后允许启动。
- **Ep07 暂未放行（仅本地候选）**：该 EAgent_2 样本测得 3,335 个独立缺失语音资源；P2.13 改为精确识别后告警放行。
- **缓存与存档隔离**：七个备用版本分别使用自己的 `dataId` 与缓存、存档目录，基线目录不变。ZIP 导入只替换备份里列出的章节／`dataId` 存档桶。旧版写在基线桶里的整合版存档不会自动迁移。
- **升级与发布范围**：保留包名 `org.higurashi.aplus.lab` 与原发布证书；`versionCode=12`、`versionName=0.2.12-p212`，用于同签名覆盖升级。APK 不含任何游戏数据。
- **验证范围**：v0.2.12 在 Windows 上验证了八章基线导入、七章备用 ID 的导入和主线通关（Level 0）、Java 缓存的 native 读取、跨进程存读档，以及已知不完整 Ep07 的拒绝路径。Python 48/48、CTest 12/12、启动页几何 519 项、存档归档 100 项和基线 Ep01 JNI 回归通过。arm64 APK 通过原证书 v2/v3 验签、16 KiB 对齐及 CRC 检查；未做 Android 真机验证。

---

## `v0.2.11`（P2.11 · 2026-12-27）

- **脚本版本兼容**：保留 DLL、tips、章节附属文件、脚本数量、目录优先级和大小写冲突的严格检查；对已齐全但 `.mg` 内容哈希不同的章节显示“脚本版本不完全匹配，可能无法正常运行”警告并允许启动。
- **缓存与存档安全**：继续运行用户目录中的实际脚本，不静默替换内容；脚本变体使用独立内容缓存目录，章节原有 `dataId` 和存档命名空间不变。未知脚本变体仍可能无法解析或与旧存档不兼容，请先备份。
- **实测依据**：本轮验证的鬼隐篇整合包仅修改一处台词；两套数据均通过主机六档通跑和跨版本存档恢复测试。Android 真机回归需在发布后继续覆盖验证。

---

## `v0.2.10`（P2.10 · 2026-12-27）

- **启动页视觉与触控修复**：
  - 修复左下角「寒蝉鸣泣之时 · 出题篇/解题篇」与暗红竖杠重叠问题，按字体度量垂直居中并保留 `10u` 间距。
  - 抽取统一布局计算供绘制与命中共享，修复左下角「开始游戏」「选择数据目录」与右上角「导入存档｜导出存档｜诊断」点击判定错位（按钮文案严格居中，分隔符 `|` 对称居中）；增加顶部垂直渐变暗角遮罩，改善亮色背景下的右上工具可读性。
  - 恢复启动器首页状态提示与错误详情展示（避免权限拒绝、导出/导入进度或目录校验失败原因被吞没）。
  - 修复抽屉右侧暗遮罩死代码、抽屉动画期间点穿底部按钮、快速切换抽屉动画串状态及文字重影透出问题；补充 `异常`/`校验中` 状态标注、`ACTION_CANCEL` 防滑误触、挖孔屏安全区边距、渐变缓存与动画释放。
  - 移除诊断弹窗中的「第四日样片」UI 入口（保留底层 `day4` 测试与旧样片存档兼容逻辑）。
- **全面代码逻辑审查与缺陷修复**：
  - **`Bridge.java`**：修复三指强制快进期间 `warmRejected` 可能导致画面永久冻结的问题；补充超限位图 `recycle()`、`art`/`background` 切换清理失败缓存、`pause()` 销毁守卫及 `ParcelFileDescriptor` 判空。
  - **`FrameControls.java`**：`suspendSurface()` 保留 `dragClaimed`，避免拖动被打断时误触发强制快进。
  - **`ScenePainter.java`**：修复解题篇/第 8 章仅存在 `*_down` 贴图时绘制空白按钮与 `aNorm` 未限宽的问题；`layoutStage()` 改用 `Math.ceil(rail)`。
  - **`SaveArchive.java`**：`exportAll()` 将 `manifest.json` 计入 64 MiB 总上限，修正写入循环限额与提示信息，`\u` 转义改为严格 ASCII 十六进制；导入完成提示明确说明会完整替换备份所含章节目录。
  - **`VoiceEnvelope.java` / `UiAtlas.java` / `UiAtlasData.java`**：前置 `channels` 校验防除零/溢出，放宽缓存上限至兼容非 ASCII 名称，补充 `meta.getInt` 边界检查。
  - **C++ / JNI（`commands.cpp` / `game.cpp` / `bridge.cpp` / `mgfile.cpp` / `json.cpp`）**：修正 `SetSpeedOfMessage` 整数除法截断；补齐 `ModSetHighestChapterFlag` 越界检查与标脏；`ChangeVolumeOfBGM` 同步更新 `music` 跟踪表音量；快进/强制快进同步停止共享语音通道 8（槽 14）；`frame`/`renderFrame`/`close` 入口刷新 `JNIEnv*` 并补空/OOM 检查；防 32 位长度溢出并加固 JSON 代理对与递归深度校验。
- **回归验证**：Python 47/47、新增启动页几何测试 `517` 项、CTest 12/12、Ep01 真实数据 6 级通跑与 JNI、`save_archive_host` 81 项、`storage_host`、`ui_atlas_all_host` 全 8 章、`ui_preview_host` 1,670 项、`return_title_host` 466 项、`force_hold_host` 134 项、`media_host` 27/27（196/196）、16 KiB 对齐与 v2/v3 同证书签后校验全部通过；真机待测。

---

## `v0.2.9`（P2.9 · 2026-12-27）

- **启动前端视觉改版**：
  - 更换 8 张 `1280×720` WebP 启动背景（`android/res/drawable-nodpi/bg_ep01..08.webp`，AI 原创生成，不含原作官方提取素材）。
  - 收起态改为左向右淡出渐变 + 底部操作对比度渐变；左上角改为单行章节入口与细下划线；右上角「导入存档｜导出存档｜诊断」改为轻量无框文字。
  - 左下信息与「开始游戏」「选择数据目录」整体上移，避免遮挡底部手势提示。
  - 左侧抽屉改为全高单列 01–08，按「出题篇」「解题篇」分组，未授权项降亮并加锁定标识。
- **回归验证**：Python 47 项单元测试、CTest 12/12、Java2D 游戏舞台预览 1,670 项断言、16 KiB 对齐与 v2/v3 签后校验通过；真机待测。

---

## `v0.2.8`（P2.8 · 2026-12-26）

- **三指快进切景加速优化**：
  - 三指按住期间场景切换直接完成过渡，并在后台线程前瞻预读后续剧本可静态识别的图片，冷图未就绪时先保留上一完整帧不卡主线程，松手恢复当前画面。
  - 保留原有 ARGB 精度与 40 MiB 后台缓存；诊断界面新增同步解码次数、峰值耗时与后台完成统计。
- **第 8 章（祭囃篇）中文界面精修**：
  - 当用户同时授权第 5/6/7 章任意一章时，祭囃篇自动复用已授权解题篇的原生中文标题、预览与菜单图集；仅授权第 8 章时切换为纯中文绘制，避免原始英文 Unity UI 与中文文案重叠。
  - 修复全局确认框、返回键与章节结束按钮的方形黑块接缝，统一为矢量圆角渐变胶囊；调整祭囃篇预览左下按钮位置以避开右下署名。

---

## `v0.2.7`（P2.7 · 2026-12-26）

- **实机 7 项深度修复**：
  1. **20:9 挖孔屏全屏与居中**：移除 `WindowInsets.Type.mandatorySystemGestures()` 二次扣减，仅在舞台碰撞挖孔时平移/缩放，误差 < 1 px；收拢右上 `≡` 浮标胶囊。
  2. **选项居中与标题去重影**：`choiceUi()` 移除 `guiX` 横向偏移；`titleLayer()` 识别 `titlelogo*`、`sgtitle*`、`*_menu`，消除 Ep06/07 双层白字叠图。
  3. **祭囃篇 OP 询问汉化**：在 `bridge.cpp` 中针对 `chapter == 8 && file == "&opening"` 将选项映射为「启用播放 / 禁用播放」，不修改用户原文件。
  4. **祭囃篇 4×2 碎片卡与碎裂玻璃**：从 Ep08 `TipsPrefab` 提取并渲染 `k_1..k_52` 缩略图与 `fragment_complete` / `fragment_fail` / `fragment_recoverable` 叠图。
  5. **全 8 章运行期原版 UI 图集提取**：保留 Ep01 `UIA2`，新增通用 Unity SerializedFile（`fmt=15/17`、Unity `5.2–2017.2`、内联 RGBA32）动态提取器（`UIA3`），零原作游戏素材进 APK。
  6. **存读档默认打开「保存」**：游戏内可保存时默认选中「保存」页签并加金色底线，标题或禁存场景默认「读取」。
  7. **存档缩略图与 ZIP 同步**：保存时渲染纯舞台画面至 `256×144` JPEG（`save_XX.jpg`）原子落盘，并扩展 `SaveArchive.java` 白名单同步导入/导出（魔数校验 + 512 KiB 单文件上限）。

---

## `v0.2.6`（P2.6 · 2026-12-26）

- **8 章统一启动壳与定制桌面图标**：取消选完目录即自动进游戏逻辑；新增 AI 原创生成的全出血蕾娜自适应桌面图标（`mipmap-anydpi-v26` + 5 档传统图标）；支持每章独立绑定与校验 `tree_ep01..08`（兼容旧版 `tree` 自动迁移至 Ep01）。
- **零权限 ZIP 存档备份（`SaveArchive.java`）**：基于系统 SAF 实现 `.zip` 导出与导入，含 `manifest.json`、SHA-256 校验、防路径穿越/防压缩炸弹，以及分章分桶原子替换与失败回滚。

---

## `v0.2.5`（P2.5 · 2026-12-26）

- **性能顿挫与 `lip_active` 互斥缓存修复**：修复 `Bridge.java` 中在屏 `visible` 与 40 MiB `LruCache` 混占导致的 `lip_active` 帧耗时退化；优化全局档脏检查与九宫格/渐变绘制缓存。
- **三指跨场景持续加速**：`FrameControls` 改为追踪活跃指针集合，与场景切换/等待状态解耦（9 类场景 134 项校验全部通过）。
- **第 1–8 章全章适配**：新增 `ChapterRegistry` 与 `chapter_profile.{h,cpp}`，补齐 16 条缺失指令与严格标志表解析，完成 Ep01–Ep08 全章脚本通跑与跨进程存读档验证。

---

## `v0.2.4` / `v0.2.3`（P2.3–P2.4 · 2026-12-25 – 2026-12-26）

- 完成安卓端与 PC 端行为对齐：修复确认返回标题卡住、长按打字中断、「翻页截断语音」开关、多声道语音并行/接替、口型同步与历史语音重播。
- 首度实现 Ep01 运行期原版 UI 图集按名提取（`UIA2`）与中文 8/8/4 分页 Tips 卡片。

---

## `v0.2.0` / `v0.1.0`（P1–P2.2 · 2026-12-13）

- 参考开源项目 [VN Player](https://github.com/abdurrahmakar-png/vn-player)（`v0.4.1`，`engines/mg`）立项原生 Android 运行时路线，取代早期 Ren'Py 7.3.5 大包方案。
- 完成 PC 八章 `.mg` 指令集静/动态勘测（639 个合并脚本、7 种指令枚举排列），打通第一章主机端解析、Android JNI 桥接、SAF 只读目录加载与 16 KiB 对齐签名打包。
