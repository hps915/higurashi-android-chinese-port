# 技术核查-07-Tips章节菜单与进度

> **实际核查提交（均已通过 GitHub Raw 源码直读核验）**：
> - **参考 A**：[`07th-mod/higurashi-assembly@c6b8d537`](https://github.com/07th-mod/higurashi-assembly/tree/c6b8d537f89130bc606691b09d8792167d628ce2)（早期章节，含鬼隐篇硬编码表与 07th-Mod 补丁）
> - **参考 B**：[`07th-mod/higurashi-assembly@16f8aac9`](https://github.com/07th-mod/higurashi-assembly/tree/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7)（第八章时期架构，外置 `Data/*.txt` 与碎片前置接口）
> - **固定上游 C**：[`abdurrahmakar-png/vn-player@ba5c1773/engines/mg`](https://github.com/abdurrahmakar-png/vn-player/tree/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg)（C++17 重写引擎，仅对应早期章节 `.mg` 协议）
> - **未核实边界**：本报告未读取本机游戏包体内的 `.mg`/`.txt`/`tips.json`/`chapterjump.json`/Unity Prefab 与 `Data/*.txt` 实机内容；脚本内部如何根据 `LOCALWORK_NO_RESULT` 与 `TipsMode` 跳转的具体块名与日计数赋值时机属“外部脚本数据依赖”，凡依赖该部分处均已标注。

---

## 最影响移植的 3 个结论与最小复现

### 结论 1：`.mg` 菜单操作码索引与脚本文本函数名在 A/C 与 B 之间发生漂移，且 C 仅兼容 A 的 148 项指令表
- **结论标注**：**源码证实** / **版本限定**（A/C vs B）
- **事实依据**：
  - 在 A（[`BurikoOperations.cs#L92-L107`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoOperations.cs#L92-L107)）与 C（[`mgfile.cpp#L11-L163`](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/mgfile.cpp#L11-L163)）中，操作码枚举共 `148` 项（从 `0` 起）：`ViewTips`/`ShowTips = 86`、`ViewChapterScreen`/`ShowChapterScreen = 87`、`ViewExtras`/`ShowExtras = 88`、`ChapterPreview`/`ShowChapterPreview = 89`、`SavePoint = 90`、`TitleScreen = 101`、`ModSetHighestChapterFlag = 134`、`ModGetHighestChapterFlag = 135`。注意 C# 枚举名（`View*`/`ChapterPreview`）与 C++ 文本解析名（`Show*`/`ShowChapterPreview`）不同，但对应同一 `.mg` int16 操作码。
  - 在 B（[`BurikoOperations.cs#L16-L160`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.Buriko/BurikoOperations.cs#L16-L160)）中，因插入 `Return`（下标 11）等新指令，表长变为 `167` 项，菜单操作码全部偏移：`ViewTips = 92`、`ViewChapterScreen = 93`、`ViewExtras = 94`、`ChapterPreview = 95`、`SavePoint = 96`、`TitleScreen = 108`、`ModSetHighestChapterFlag = 153`、`ModGetHighestChapterFlag = 154`。
- **工程影响**：C++17 解释器若直接沿用 C 的静态 `mgOpcodes()`，遇到 B 时代编译的 `.mg` 会在任意下标 `>= 11` 的指令处解错操作码。
- **最小复现**：用 C 的 `loadMg()` 解析含 `ShowChapterScreen()` 的 B 时代 `.mg` 文件（操作码 `93` 被误译为 A 表索引 `93` 的 `PlaceViewTip(1)` 并多读 1 个参数，立即错位崩溃）。

### 结论 2：Tips 的数据来源、解锁机制与局部 Flag 表在 B 代发生根本替换，且 C 未对齐 Mod 分卷逻辑与回退机制
- **结论标注**：**源码证实** / **版本限定**
- **事实依据**：
  - **A**：无 `tips.json` 时回退到源码硬编码 20 条 `TipsData.Tips`（[`TipsData.cs#L10-L172`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.Tips/TipsData.cs#L10-L172)）；解锁比对 `tip.UnlockChapter` 与本地 `LOnikakushiDay`（ID `30`）或全局 `GOnikakushiDay`（ID `3`）（[`TipsData.cs#L174-L215`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.Tips/TipsData.cs#L174-L215)）。
  - **B**：移除了 `TipsDataEntry.UnlockChapter`（[`TipsDataEntry.cs#L3-L12`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.UI.Tips/TipsDataEntry.cs#L3-L12)）；无 `tips.json` 时从 `StreamingAssets/Data/tips.txt` 读取 JSON（[`TipsData.cs#L17-L28`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.UI.Tips/TipsData.cs#L17-L28)）；本地/全局 Flag 映射也改为加载 `Data/localflags.txt` 与 `Data/globalflags.txt`（[`BurikoMemory.cs#L45-L70`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.Buriko/BurikoMemory.cs#L45-L70)）；解锁改用脚本写入的局部区间 `NewTipsStart`..`NewTipsStart+NewTipsCount` 与全局 `GTotalTips`（通关 `GFlag_GameClear` 时上限为 `999`）（[`TipsData.cs#L35-L85`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.UI.Tips/TipsData.cs#L35-L85)）。
  - **C**：无任何内置回退与 `tips.txt` 读取；读取 `tips.json` 时把所有 `arc` 键扁平化合并（[`game.cpp#L101-L119`](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/game.cpp#L101-L119)），且未实现 `ChapterJump`/`chapterjump.json`、`ViewAllTips(0)`、`Title` 的 `3-CGGallery` 入口、`readText` 已读持久化及临时音频/快照保护。
- **最小复现**：用 C 运行含多篇合并 `tips.json`（key `"0"` 与 `"1"`）的目录时，在第一章就会把其它 `arc` 的 Tips 一并列出；而无 `tips.json` 的原版目录在 C 中 Tips 列表为空。

### 结论 3：章节/Tips 菜单的副作用远不止写两个 Flag——跨菜单状态恢复依赖 `TempSnapshot`、`TempAudio`、`CanSave` 与调用栈耦合
- **结论标注**：**源码证实**
- **事实依据**：
  - `ViewChapterScreen` 进入时同时执行 `AudioController.SaveRestoreTempAudio()` 与 `scriptSystem.RestoreTempSnapshot()`（[`BurikoScriptFile.cs#L1727-L1735`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L1727-L1735)），保证 Tips 读完返回章节菜单后，BGM 和 `SavePoint` 文本能还原，且只有点 `Continue` 才 `ClearTempAudio()`（[`ChapterButton.cs#L49-L53`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.ChapterScreen/ChapterButton.cs#L49-L53)）。
  - `StateViewTips.OpenTips()` 置 `CanSave = false`（[`StateViewTips.cs#L32`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.State/StateViewTips.cs#L32)），`TipsButton("ExitButton")` 才恢复 `CanSave = true`（[`TipsButton.cs#L57`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.Tips/TipsButton.cs#L57)）。且 B 修复了 A 中“先 `CallScript` 再 `PopStateStack`”导致的帧内状态竞态（[`B:StateViewTips.cs#L32-L36`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.State/StateViewTips.cs#L32-L36)）。
  - A/B 的 `ExtraButton("Continue")` 直接调用 `JumpToBlock("Title")` 清栈（[`ExtraButton.cs#L54-L60`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.Extra/ExtraButton.cs#L54-L60)），而 `TitleScreenButton("3-CGGallery")` 直接 `CallBlock("ViewTipsDisplay")`（[`TitleScreenButton.cs#L54-L62`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.TitleScreen/TitleScreenButton.cs#L54-L62)）。
- **最小复现**：若只按 C 的 `Game::uiDone` 改 Flag 而省略 `CanSave=false`、`SaveRestoreTempAudio`、`RestoreTempSnapshot` 与 `ExtraButton("Continue")->JumpToBlock("Title")`，则玩家在阅读 Tip 期间可存档并污染调用栈、退回章节菜单后音乐消失、从标题进 Extras 后点返回可能无法回标题。

---

## 一、5 个菜单屏幕与变量归属分析

### 1. 进入条件、UI 行为/返回值与副作用对照

> 说明：**脚本指令层无函数返回值**——A/B 中 5 个 `Operation*` 均返回 `BurikoVariable.Null`（[`A:BurikoScriptFile.cs#L1684-L1761`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L1684-L1761)）。C 中的 `uiDone(int result)` 仅是 C++ UI 宿主与解释器核之间的内部回调编码（[`C:game.cpp#L240-L295`](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/game.cpp#L240-L295)）。

| 屏幕 / 指令 | 进入条件与进入副作用 | UI 动作（C 协议 `result`） | 写回的局部 Flag 与退出副作用 | 证据链接 |
| :--- | :--- | :--- | :--- | :--- |
| **`TitleScreen`** | 无解锁门槛。A/B：停跳过/自动、`ClearHistory()`、`DisableNVLModeINADVMode(false)`；B 额外 `ResetFlags()`。读 `GFlag_GameClear` 切 `BG2`/`BG1`；读 `GetHighestChapterFlags().Any(x>0)` 决定 `3-CGGallery` 显隐。C 无底图切换与 `3-CGGallery`。 | `0-Start` (`result=0`)<br>`1-Load` (入 `StateSaveLoad`)<br>`2-Config` (`SwitchToConfig`)<br>`3-CGGallery` (仅任意章进度>0时可见；C 无)<br>`4-Exit` (`result=-1` in C) | `0-Start`：写 `LOCALWORK_NO_RESULT=0`，停全音频，播 `wa_040.ogg`，弹栈（C 仅解阻塞）。<br>`3-CGGallery`：写 `LOCALWORK_NO_RESULT=1`、`TipsMode=1`，淡出 BGM2(1s)，`CallBlock("ViewTipsDisplay")`，黑幕 0.5s，弹栈。<br>`1-Load` 读档成功时先 `RequestLeaveImmediate()` 再 `LoadGame()`。 | **源码证实**：[A:StateTitle](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.State/StateTitle.cs#L14-L46), [B:StateTitle#L20](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.State/StateTitle.cs#L20), [A:TitleScreen#L67-L83](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.TitleScreen/TitleScreen.cs#L67-L83), [A:TitleScreenButton#L41-L69](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.TitleScreen/TitleScreenButton.cs#L41-L69), [A:SaveLoadButton#L54-L60](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.SaveLoad/SaveLoadButton.cs#L54-L60), [C:menus.cpp#L112-L120](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/menus.cpp#L112-L120) |
| **`ChapterPreview`** / **`ShowChapterPreview`** | 脚本调用，无门槛与额外副作用。 | `StartButton` (`result=1`)<br>其它返回按钮/取消 (`result=0`) | `StartButton`：写 `LOCALWORK_NO_RESULT=1`，弹栈。<br>其它按钮：写 `LOCALWORK_NO_RESULT=0`，弹栈。 | **源码证实**：[A:BurikoScriptFile#L1756-L1761](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L1756-L1761), [A:ChapterPreviewButton#L24-L32](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.ChapterPreview/ChapterPreviewButton.cs#L24-L32), [C:game.cpp#L257-L259](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/game.cpp#L257-L259) |
| **`ViewChapterScreen`** / **`ShowChapterScreen`** | 脚本于章节末调用。A/B：调 `AudioController.SaveRestoreTempAudio()`（首次存，重进先恢复再存）、清 `TipsManager.ReturnPage=0`、调 `RestoreTempSnapshot()`；`CastReview` 需 `GFlag_GameClear`。C 无快照/音频保护。 | `NewTips` (`result=1`)<br>`ViewAllTips` (C 缺失)<br>`SaveLoad` (C 无菜单项)<br>`Continue` (`result=0`)<br>`Fragments` (仅 B) | `NewTips`：`TipsMode=4`, `LOCALWORK_NO_RESULT=1`, 弹栈。<br>`ViewAllTips`：`TipsMode=3`, `LOCALWORK_NO_RESULT=1`, 弹栈。<br>`SaveLoad`：压入 `StateSaveLoad(false)`，不改 Flag（读档时强销毁章节菜单）。<br>`Continue`：`LOCALWORK_NO_RESULT=0`, `ClearTempAudio()`, 弹栈。<br>`Fragments`(B)：`TipsMode=1`, 弹栈。 | **源码证实**：[A:BurikoScriptFile#L1727-L1735](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L1727-L1735), [A:ChapterScreen#L19-L55](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.ChapterScreen/ChapterScreen.cs#L19-L55), [A:ChapterButton#L34-L54](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.ChapterScreen/ChapterButton.cs#L34-L54), [B:ChapterButton#L43-L56](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.UI.ChapterScreen/ChapterButton.cs#L43-L56), [C:game.cpp#L260-L267](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/game.cpp#L260-L267) |
| **`ViewTips(mode)`** / **`ShowTips(arg)`** | 入参 `0`=本地全、`1`=仅新、`2`=全局全（其它值在 A/B 抛异常）。A/B：淡出 BGM 0/1/2(500ms)，停跳过/自动，恢复 `ReturnPage`，淡入后播菜单 BGM（A:`msys14.ogg`；B:`OMAKE2.ogg`）。C 无 BGM 处理。 | 点击解锁条目 `TipsEntry` (`result=k>=0`)<br>点击 `ExitButton` / 取消 (`result=-1`)<br>翻页 `PageLeft`/`PageRight` | 点条目：淡出 BGM0(500ms)，`ClearText()`，**`CanSave=false`**，存 `ReturnPage=page`，弹栈，**`CallScript(tip.Script)`**（A 先 CallScript 后 Hide，B 在 Hide 回调弹栈后再 CallScript；C 在 `CallScript` 前 `repeatCurrentInstruction()`）；**不写 `TipsMode` 与 `LOCALWORK_NO_RESULT`**。<br>点关闭：`CanSave=true`，淡出 BGM0(500ms)，存 `ReturnPage`，弹栈；写 `TipsMode=(mode==2 ? 1 : 2)`、`LOCALWORK_NO_RESULT=1`。 | **源码证实**：[A:BurikoScriptFile#L1745-L1754](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L1745-L1754), [A:StateViewTips#L27-L58](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.State/StateViewTips.cs#L27-L58), [B:StateViewTips#L27-L37](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.State/StateViewTips.cs#L27-L37), [A:TipsManager#L103-L153](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.Tips/TipsManager.cs#L103-L153), [B:TipsManager#L126-L155](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.UI.Tips/TipsManager.cs#L126-L155), [A:TipsButton#L47-L58](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.Tips/TipsButton.cs#L47-L58), [C:game.cpp#L268-L276](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/game.cpp#L268-L276) |
| **`ViewExtras`** / **`ShowExtras`** | 脚本调用。清 `ReturnPage=0`。`CastReview` 需 `GFlag_GameClear!=0` 才显示；`ViewTips` 显隐条件 A 为清单非空，B 为全局可见 Tips 非空；未通关时 A/B 整体上移按钮 30px。 | `ViewTips` (`result=1`)<br>`Continue` (`result=-1`)<br>`CastReview` (C 无)<br>`ChapterJump` (C 无) | `ViewTips`：`TipsMode=5`, `LOCALWORK_NO_RESULT=1`, 弹栈。<br>`Continue`：A/B 写 `LOCALWORK_NO_RESULT=0`, `ClearTempAudio()`, 淡出 BGM0(1s), `JumpToBlock("Title")`, 弹栈；C 写 `TipsMode=0`, `LOCALWORK_NO_RESULT=0`（不跳转）。<br>`CastReview`：A `CallScript("omake_01")`；B `CallScript("staffroom")`。<br>`ChapterJump`：等 0.5s 压入 `StateChapterJump()`。 | **源码证实**：[A:ExtraManager#L21-L32](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.Extra/ExtraManager.cs#L21-L32), [A:ExtraButton#L36-L92](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.Extra/ExtraButton.cs#L36-L92), [B:ExtraButton#L36-L106](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.UI.Extra/ExtraButton.cs#L36-L106), [C:game.cpp#L277-L285](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/game.cpp#L277-L285) |

---

### 2. 核心变量职责与写入方分类

- **由菜单写（源码证实）**：
  - `LOCALWORK_NO_RESULT`（局部 Flag，ID `0`）：由 `TitleScreenButton`、`ChapterPreviewButton`、`ChapterButton`、`StateViewTips.RequestLeave`、`ExtraButton`（C 中由 `Game::uiDone`）直接写入；脚本根据它判断继续主线还是循环处理子菜单。
  - `TipsMode`（局部 Flag，ID `1`）：由菜单写入（`1/3/4/5` 指示要开启的视图或返回源，`2` 表示从本地 Tips 退出，`0` 仅见于 C 的 Extras 退出）。
  - `s_jump`（**版本限定 B**，局部 Flag，ID 见外部 `localflags.txt`）：仅在 B 的 `ChapterJumpButton.OnClick()` 写入所选 `ChapterNumber`（[`B:ChapterJumpButton.cs#L60`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.UI.ChapterJump/ChapterJumpButton.cs#L60)）。
- **由后续/主线脚本写，菜单只读（源码证实）**：
  - **章节日计数**：本地 `LOnikakushiDay`（或各章 `L*Day`，A/C 固定映射 ID `30`）与全局 `GOnikakushiDay`（或各章 `G*Day`，A/C 映射 ID `3`，见 [`A:BurikoMemory.cs#L53,L58`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoMemory.cs#L53)、[`C:memory.cpp#L48-L49`](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/memory.cpp#L48-L49)）。菜单仅在过滤 Tips 时读取，绝不写入。
  - **B 代 Tips 区间与全局总数**：`NewTipsStart`、`NewTipsCount`（局部）与 `GTotalTips`（全局）由脚本写入，菜单仅读取（[`B:TipsData.cs#L41-L61`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.UI.Tips/TipsData.cs#L41-L61)）。
  - **最高章节**：`GHighestChapter`（ID `3`，与 `GOnikakushiDay` 同槽位，对应 `arc == 0`）及 Mod 多篇扩展槽位全局 ID `611..619`（对应 `arc == 1..9`，通过 `ModSetHighestChapterFlag(arc, val)` 写入，[`A:BurikoMemory.cs#L259-L272`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoMemory.cs#L259-L272)、[`C:commands.cpp#L83-L86`](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/commands.cpp#L83-L86)）。菜单仅用于显隐 `3-CGGallery` 与 `ChapterJumpButton`。
  - **通关标志**：`GFlag_GameClear`（全局 ID `1`），由主线结局脚本写入；菜单仅读取以切换标题背景、显示 `CastReview`、全解锁 `ChapterJump` 及 B 版全局 Tips 上限置 `999`。
- **需外部数据才能判断的变量（未核实/外部依赖）**：
  - `LOCALWORK_NO_RESULT` 与 `TipsMode` 在不同章节脚本中具体的跳转块名、循环条件，以及 `L*Day`/`NewTipsStart`/`GTotalTips`/`GHighestChapter`/`GFlag_GameClear` 的精确赋值位置（需实机脚本 `.mg`/`.txt`）。
  - B 版本所有自定义局部/全局 Flag 名称与 ID（包含 `LConsoleArc`, `NewTipsStart`, `NewTipsCount`, `GTotalTips`, `s_jump` 等），完全依赖 `StreamingAssets/Data/localflags.txt` 与 `globalflags.txt`（[`B:BurikoMemory.cs#L45-L70`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.Buriko/BurikoMemory.cs#L45-L70)）；注：A 版本虽在 `MODTipsController.cs#L54` 尝试读取 `LConsoleArc`，但 A 硬编码表未注册该 Flag，实跑必抛异常并被 `catch` 回退为 `arc = 0`（[`A:MODTipsController.cs#L51-L59`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/MOD.Scripts.UI.Tips/MODTipsController.cs#L51-L59)）。

---

## 二、数据文件格式、PC 原版与 Mod 读法及第八章差异

### 1. `tips.json` 与文本表 `tips.txt` 的读法、回退及解锁条件

| 维度 | 参考 A（早期章节 + Mod） | 参考 B（第八章时期 + Mod） | 上游 C（`vn-player`） |
| :--- | :--- | :--- | :--- |
| **外置路径** | `MODSystem.BaseDirectory + "/tips.json"`（即 `*_Data/tips.json`） | 同 A | 依次查 `StreamingAssets/tips.json`、`*_Data/tips.json` |
| **Mod 读法** | 反序列化为 `Dictionary<int, List<TipsDataEntry>>`，按局部 Flag `LConsoleArc`（异常回退 `0`）取对应列表；**若文件已加载但无该 `arc` key，返回空表不回退** | 同 A（但 `TipsDataEntry` 无 `UnlockChapter` 字段） | 遍历所有 `[arc, list]` 全部 `push_back` 到同一 `vector<Tip>`，**忽略 `arc` 区分** |
| **无文件回退（PC 原版读法）** | **有硬编码回退**：`TipsData.Tips` 硬编码 20 条（[`A:TipsData.cs#L10-L172`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.Tips/TipsData.cs#L10-L172)） | **有外部文本表回退**：读取 `StreamingAssets/Data/tips.txt` JSON 数组；无硬编码（[`B:TipsData.cs#L17-L28`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.UI.Tips/TipsData.cs#L17-L28)） | **无回退**：`tips` 为空向量 |
| **解锁条件** | `onlyNew`: `UnlockChapter == LOnikakushiDay`<br>`localAll`: `UnlockChapter <= LOnikakushiDay`<br>`global`: `UnlockChapter <= GOnikakushiDay`（未解锁计入 `TipsAvailable` 并在列表显 `"tipslocked"`） | `onlyNew`: `NewTipsStart <= Id < NewTipsStart + NewTipsCount`<br>`localAll`: `Id < NewTipsStart + NewTipsCount`<br>`global`: `Id < (GFlag_GameClear ? 999 : GTotalTips)`（仅计数可见条目） | 同 A 的 `UnlockChapter` 比较，但全局与本地均**不生成**锁定占位槽 |
| **图标资源名** | `tips{Id:D3}_normal` / `tips{Id:D3}na_normal`（[`A:TipsEntry.cs#L29-L44`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.Tips/TipsEntry.cs#L29-L44)） | `tips_{Id:D3}_normal` / `tips_{Id:D3}na_normal`（多下划线，[`B:TipsEntry.cs#L29-L44`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.UI.Tips/TipsEntry.cs#L29-L44)） | 仅文本按钮（[`C:menus.cpp#L164`](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/menus.cpp#L164)） |

- **最小虚构数据样例（A/C 格式 `tips.json`）**：
```json
{
  "0": [
    { "Id": 0, "Script": "tip_sample_01", "UnlockChapter": 1, "Title": "Sample Tip 1", "TitleJp": "示例条目一" },
    { "Id": 1, "Script": "tip_sample_02", "UnlockChapter": 3, "Title": "Sample Tip 2", "TitleJp": "示例条目二" }
  ]
}
```
- **最小虚构数据样例（B 原版 `StreamingAssets/Data/tips.txt` 格式）**：
```json
[
  { "Id": 0, "Title": "Sample Tip 1", "TitleJp": "示例条目一", "Script": "tip_sample_01" },
  { "Id": 1, "Title": "Sample Tip 2", "TitleJp": "示例条目二", "Script": "tip_sample_02" }
]
```

### 2. `chapterjump.json` 读法、回退与解锁条件

- **路径与格式**（[`MODChapterJumpController.cs#L15-L50`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/MOD.Scripts.UI.ChapterJump/MODChapterJumpController.cs#L15-L50)）：位于 `MODSystem.BaseDirectory + "/chapterjump.json"`，结构为 `Dictionary<int, List<ChapterJumpEntry>>`，加载时按外层 `arc` 升序排序并将 `arc.Key` 赋给 `ChapterJumpEntry.ArcNumber`。
- **回退机制（PC 原版 vs Mod vs 独立移植）**：
  - **Mod**：有 `chapterjump.json` 则销毁 Prefab 原生按钮并动态重建分页按钮；**无文件或解析异常时有内置回退**，返回 `null` 后保留 Unity Prefab 中预置的 `ChapterJumpButton` 列表（[`ChapterJumpManager.cs#L136-L191`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.ChapterJump/ChapterJumpManager.cs#L136-L191)）。
  - **PC 原版与独立运行时**：PC 原版依赖 Prefab 资产无独立 JSON；**C++17 独立运行时不解析 Unity Prefab，若缺失 `chapterjump.json` 将无内置回退数据**（**工程建议**：需自备或要求 Mod 包内带 `chapterjump.json`，否则隐藏跳转入口）。
  - **C 上游**：未实现 `ChapterJump`。
- **解锁条件**（[`A:ChapterJumpButton.cs#L92-L98`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.ChapterJump/ChapterJumpButton.cs#L92-L98)）：`GFlag_GameClear != 0 || (GetHighestChapterFlag(ArcNumber) + 1) >= ChapterNumber` 时激活按钮，否则隐藏。
- **最小虚构数据样例（`chapterjump.json`）**：
```json
{
  "0": [
    { "English": "Prologue", "Japanese": "序章", "ChapterNumber": 1, "BlockName": "Block_Ch1", "FileName": "arc_script_01" },
    { "English": "Day 2", "Japanese": "二日目", "ChapterNumber": 2, "BlockName": "Block_Ch2", "FileName": null }
  ]
}
```

### 3. 第八章时期（B 提交 `16f8aac9`）可确认辅助数据差异单列

1. **Flag 映射外置化（`Data/localflags.txt`、`Data/globalflags.txt`）**：JSON 数组 `[{"Id": int, "Name": string}]`（[`B:BurikoFlagInfo.cs`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.Buriko/BurikoFlagInfo.cs#L1-L9)、[`B:BurikoMemory.cs#L45-L70`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.Buriko/BurikoMemory.cs#L45-L70)），取代 A 中大部分硬编码 Flag；且未设局部 Flag 读取时 B 返回 `0` 而不抛异常（[`B:BurikoMemory.cs#L283-L287`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.Buriko/BurikoMemory.cs#L283-L287)）。
2. **Tips 文本表外置与字段删减（`Data/tips.txt`）**：去除 `UnlockChapter`，改由 `NewTipsStart`、`NewTipsCount`、`GTotalTips` 驱动（[`B:TipsData.cs#L21-L84`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.UI.Tips/TipsData.cs#L21-L84)）。
3. **碎片辅助数据（`Data/fragmentdata.txt`）**：JSON 数组，字段为 `Id`, `Title`, `TitleJp`, `Description`, `DescriptionJp`, `Script`, `Prereqs` (`int[]`), `ViewType`（枚举 `Unviewed/Broken/BrokenButFixable/Viewed`，[`B:FragmentData.cs`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/FragmentData.cs#L5-L14)、[`B:FragmentDataEntry.cs`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/FragmentDataEntry.cs#L3-L20)、[`B:FragmentViewType.cs`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/FragmentViewType.cs#L1-L7)），对应新增操作码 `FragmentViewChapterScreen` 与 `FragmentListScreen`（碎片系统另有任务，此处仅列数据边界）。
4. **Steam 文本表（`Data/steamId.txt`、`Data/achievements.txt`）**：B 改为按文件存在性与文本加载（[`B:SteamController.cs#L35-L41`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.SteamWorks/SteamController.cs#L35-L41)）。
5. **`.mg` 操作码表扩容与编号位移**：从 148 项增至 167 项（见结论 1）。
6. **`ChapterJumpButton` 行为扩展**：点击时写 `s_jump = ChapterNumber`，且 `BlockName` 为空时默认跳 `"Game"`（[`B:ChapterJumpButton.cs#L60-L68`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.UI.ChapterJump/ChapterJumpButton.cs#L60-L68)）。
7. **Extras 与 BGM 细节**：`CastReview` 改调 `"staffroom"`（A 为 `"omake_01"`）；Tips 列表 BGM 为 `"OMAKE2.ogg"`（A 为 `"msys14.ogg"`）；Tips 精灵名加下划线 `tips_{Id:D3}...`。

---

## 三、全链路状态追踪、持久化与章节跳转解锁判断

### 1. 追踪：“章节结束 → 新 Tips → 阅读一条 → 返回列表 → 再读 → 关闭 → 下一章”

| 阶段 | 历史 (`TextHistory`) | 已读 (`readText`) | 音乐 (`AudioController`) | 调用栈与 `LineNum` | 当前 UI 与 `CanSave` |
| :--- | :--- | :--- | :--- | :--- | :--- |
| **① 章节结束 (`SavePoint` + `ViewChapterScreen`)** | 保留之前主线文本（不清空） | 主线行号已在 `CommandLineNum` 写入内存 `readText` | `SaveRestoreTempAudio()` 将当前音轨序列化存入 `tempSavedAudio` | 停在 `ViewChapterScreen` 语句；`RestoreTempSnapshot()` 恢复 `SavePoint` 快照与文本 | 压入 `StateChapterScreen`；重置 `ReturnPage = 0`；`CanSave` 保持脚本状态 |
| **② 点 `NewTips` → 脚本调 `ViewTips(1)`** | 不清空 | 不变 | 淡出 BGM 0/1/2 (500ms)；淡入后从头播 `msys14.ogg`(A)/`OMAKE2.ogg`(B) | 弹出 `StateChapterScreen`；脚本读 `TipsMode=4, LOCALWORK_NO_RESULT=1` 后执行 `ViewTips(1)` | 压入 `StateViewTips(1)`；恢复 `ReturnPage`（此时为 `0`） |
| **③ 点读第一条 Tip (`OpenTips`)** | `TextController.ClearText()` 清当前框，**`TextHistory` 不清**，Tip 文本继续追加进同一历史队列（上限 100 条） | Tip 执行每行 `CommandLineNum` 时 `MarkLineAsRead(Filename, LineNum)` 写入内存 | 淡出 BGM 0 (500ms)；Tip 脚本内可自播 BGM | `CallScript(tip.Script)` 压入 `(caller, LineNum)` 并 `AddScope()`（A 先压栈再 Hide；B 等 Hide 回调 `PopStateStack` 后再压栈） | 隐藏时写 `ReturnPage = page`；弹出 `StateViewTips` 回 `Normal`；**置 `CanSave = false`** |
| **④ Tip `Return` → 返回列表 (`ViewTips(1)`)** | 保留主线+刚读完的 Tip 文本 | `readText` 已含第一条 Tip；**注意 `MarkLineAsRead` 不触发 `SaveGlobalsIfRequired()`** | 再次淡出 BGM 0/1/2 (500ms) 并重头播菜单 BGM | `Return()` 出栈、`DropScope()`、跳回 `caller` 的 `LineNum + 1`（C 依赖之前 `repeatCurrentInstruction()` 直接重进 `ShowTips`） | 重新压入 `StateViewTips(1)`；自动翻到 **`ReturnPage` 原页码**；`CanSave` 仍为 `false` |
| **⑤ 再读第二条 → 点 `ExitButton` 关闭** | 累计保留第 2 条 Tip 文本 | 第二条 Tip 行号写入内存 `readText` | 关闭时淡出 BGM 0 (500ms) | 第 2 条 `Return()` 回列表后，点 `ExitButton` 弹出 `StateViewTips` 并写 `TipsMode=2`, `LOCALWORK_NO_RESULT=1` | 退出时存 `ReturnPage = page`；**恢复 `CanSave = true`** |
| **⑥ 回章节菜单 → 点 `Continue` → 下一章** | **全程未被章节/Tips 菜单清空**（仅 `TitleScreen` 或 `LoadGame` 清空） | 全部保留在内存中 | 重进 `ViewChapterScreen` 时 `SaveRestoreTempAudio()` 发现非空，**恢复进入菜单前的原 BGM/Voice**；点 `Continue` 调 `ClearTempAudio()` | 点 `Continue` 写 `LOCALWORK_NO_RESULT=0` 弹出菜单，脚本进入下一章（或 `JumpScript`/`CallScript`） | 回到 `GameState.Normal`；`ChapterScreen.Show()` 重置 `ReturnPage=0` |

- **证据链（源码证实）**：[A:BurikoScriptFile#L1727-L1774,L1972-L1980](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L1727-L1774)、[A:AudioController#L149-L166](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Audio/AudioController.cs#L149-L166)、[A:BurikoScriptSystem#L101-L147,L236-L245](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptSystem.cs#L101-L147)、[A:TextHistory#L42-L115](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.History/TextHistory.cs#L42-L115)、[A:StateViewTips#L27-L58](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.State/StateViewTips.cs#L27-L58)、[A:TipsManager#L125-L153](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.Tips/TipsManager.cs#L125-L153)。

### 2. 中途退出后的持久化状态

- **A/B 持久化文件 `global.dat`**（CLZF2 压缩 + KeyEncode，A 用 `WriteAllBytesSemiAtomic` + `.temporarybackup` 容错，B 为直接 `WriteAllBytes`）：序列化 4 段 BSON——① `globalFlags`（`GFlag_GameClear`、`GHighestChapter`/`GOnikakushiDay`、`611..619`、`GTotalTips`、设置项等）、② `cgflags`、③ `readText`（含全部已读 Tip 行号）、④ `customFlagPreset.Flags`（[`A:BurikoMemory.cs#L522-L644`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoMemory.cs#L522-L644)）。
- **落盘时机差异（源码证实）**：
  - 正常退出 `OnApplicationQuit()` 写 `global.dat`（[`GameSystem.cs#L1015`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core/GameSystem.cs#L1015)）；A 在 `SaveGame()` 写（B 漏写了该调用，[`B:BurikoScriptSystem.cs#L328-L339`](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.Buriko/BurikoScriptSystem.cs#L328-L339)）。
  - A 在 `JumpToScript`/`CallScript`/`Return` 调 `SaveGlobalsIfRequired()`，但仅修改**已存在键**且值变化才置脏位，`MarkLineAsRead` 与新增键均不置脏位（[`A:BurikoMemory.cs#L234-L246,L333-L344`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoMemory.cs#L234-L246)）。因此 Android 若在 Tips 内被系统强杀，刚读完的 Tip 已读标记可能丢失（**工程建议**：在 `Return` 出 Tip 与 Android `onStop` 时强制刷盘全局数据）。
  - **C 持久化文件 `global.json`**：仅存 `global_` 整数表（每 2s 脏检查写盘），**不存 `readText` 与 `cgflags`**（[`C:game.cpp#L129-L137,L168`](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/game.cpp#L129-L137)）。
- **不持久化的易失状态**：所有局部 Flag（`LOCALWORK_NO_RESULT`, `TipsMode`, `L*Day`, `NewTipsStart`, `NewTipsCount`）、脚本调用栈、`TextHistory`、`ReturnPage`、`tempSavedAudio`（除非玩家在 `ChapterScreen` 点 `SaveLoad` 手动建立存档 `saveXXX.dat`/`qsaveX.dat`）。

### 3. 章节跳转是否允许提前解锁？

- **源码证实：不允许跳过当前正在进行的章节提前解锁，除非已通关**。
  - [`ChapterJumpButton.cs#L92-L98`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.ChapterJump/ChapterJumpButton.cs#L92-L98)：仅当 `GFlag_GameClear != 0` **或** `(GetHighestChapterFlag(ArcNumber) + 1) >= ChapterNumber` 时激活；由于脚本在章节结束后才推进 `HighestChapter`，`+1` 表示允许跳转到**当前已到达/待开始的下一章**，禁止提前跳转到更后续章节。

---

## 四、可交付算法规格、菜单状态表与按钮返回码

### 1. 工程数据结构与状态规格（单位/索引/默认值/缺失处理）

- **Flag 空间**（局部表 `localFlags` 与全局表 `globalFlags` 独立存放，共享名称映射）：
  - **早期模式 (A/C)**：硬编码 `LOCALWORK_NO_RESULT=0`, `TipsMode=1`, `SelectResult=2`, `ChapterNumber=10`, `L*Day=30`, `LTextFade=31`；全局 `GFlag_FirstPlay=0`, `GFlag_GameClear=1`, `GQsaveNum=2`, `G*Day/GHighestChapter=3`, `GHighestChapter[1..9]=611..619`, `GLanguage=24`（默认 `1`=英/`0`=日）。未设局部 Flag 首次读时：A 抛异常（`InitFlags()` 仅预置 4 个键）；B/C 缺失返回 `0`。**工程建议**：独立运行时对未写入的局部/全局 Flag 均按默认值 `0` 返回，避免脚本首次读取抛异常。
  - **后期模式 (B)**：启动时按 `Data/localflags.txt` 与 `Data/globalflags.txt` 构建名称→ID 映射，再叠加 `500..530`。
- **Tips 清单加载与过滤算法**（时间单位：`ms`；页码 `page` 从 `0` 索引；每页容量：A/B UI 为 `8` 条/页，C UI 为 `7` 条/页）：
  1. 若存在 `tips.json` 且 JSON 合法：按 `arc = localFlags["LConsoleArc"]`（无则 `0`）取列表；若缺该 `arc` key 则返回空表 `[]`（注意与 C 行为不同，C++17 原版兼容性应按 A/B 实现按 `arc` 取表）。
  2. 若无 `tips.json` 或解析失败：若存在 `Data/tips.txt`（B 代数据）加载之；否则回退到内置静态表（如 A 代鬼隐 20 条）；两者皆无则为空表 `[]` 并记警告。
  3. 计算可见集合：
     - **A 模式（条目含 `UnlockChapter`）**：`mode=1` 取 `UnlockChapter == localDay`；`mode=0` 取 `UnlockChapter <= localDay`；`mode=2` 取 `UnlockChapter <= globalDay`（若需显示锁定槽位，可保留 `UnlockChapter > globalDay` 条目并标记 `locked=true` 不可点击）。
     - **B 模式（条目无 `UnlockChapter`）**：令 `start = local["NewTipsStart"]`, `end = start + local["NewTipsCount"]`；`mode=1` 取 `start <= Id && Id < end`；`mode=0` 取 `Id < end`；`mode=2` 取 `Id < (global["GFlag_GameClear"] ? 999 : global["GTotalTips"])`。
  4. **页码公式（修复 A 整除溢出 bug）**：`maxPage = max(0, ceil(visibleCount / pageSize) - 1)`（A 源码 `TipsAvailable / 8` 在恰好 8 的倍数时会多出一页空白页，B 已改为 `CeilToInt(count / 8f) - 1`），`page = (ReturnPage <= maxPage) ? ReturnPage : 0`。

### 2. 菜单状态与按钮返回码表（可直接作为 Java/JNI ↔ C++17 协议）

| `GameState` | 触发指令 / 来源 | 按钮 / 事件 | Java 回调传参建议 | C++17 状态与 Flag 副作用 | 后续脚本行为 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `TitleScreen` | `TitleScreen()` | `0-Start` | `MENU_TITLE, 0` | `LOCALWORK_NO_RESULT=0`; 停音频; 清历史; 出栈 | 继续 `Title` 后主线 (`待实机确认`) |
| `TitleScreen` | `TitleScreen()` | `1-Load` | 打开原生读档界面 | 不改 Flag; 读档成功则强退 `TitleScreen` 并 `LoadGame` | 恢复存档点 |
| `TitleScreen` | `TitleScreen()` | `3-CGGallery` | `MENU_TITLE, 3` | 仅当 `any(HighestChapter(0..9)>0)` 显示; 写 `LOCALWORK_NO_RESULT=1`, `TipsMode=1`; 淡出 BGM2(`1000ms`); `CallBlock("ViewTipsDisplay")`; 出栈 | 进入 `ViewTipsDisplay` 块 (`源码证实`) |
| `TitleScreen` | `TitleScreen()` | `4-Exit` | 宿主退出确认 | 确认后结束运行时（不改 Flag） | 终止 |
| `ChapterPreview` | `ChapterPreview()` / `ShowChapterPreview()` | `StartButton` | `MENU_PREVIEW, 1` | `LOCALWORK_NO_RESULT=1`; 出栈 | 进入章节正文 (`源码证实`) |
| `ChapterPreview` | 同上 | `Cancel/Return` | `MENU_PREVIEW, 0` | `LOCALWORK_NO_RESULT=0`; 出栈 | 退回标题 (`源码证实`) |
| `ChapterScreen` | `ViewChapterScreen()` / `ShowChapterScreen()` | `NewTips` | `MENU_CHAPTER, 1` | `TipsMode=4`, `LOCALWORK_NO_RESULT=1`; 出栈 | 调 `ViewTips(1)` (`待实机确认`) |
| `ChapterScreen` | 同上 | `ViewAllTips` | `MENU_CHAPTER, 2` | `TipsMode=3`, `LOCALWORK_NO_RESULT=1`; 出栈 | 调 `ViewTips(0)` (`待实机确认`) |
| `ChapterScreen` | 同上 | `SaveLoad` | 打开原生存取档界面 | 保留 `TempSnapshot` 供存档; 读档则毁章节栈并 `LoadGame` | 保持或切档 |
| `ChapterScreen` | 同上 | `Continue` | `MENU_CHAPTER, 0` | `LOCALWORK_NO_RESULT=0`; `ClearTempAudio()`; 出栈 | 推进下一章 (`源码证实`) |
| `ChapterScreen` | `FragmentViewChapterScreen()` (仅 B) | `Fragments` | `MENU_CHAPTER, 3` | `TipsMode=1`; 出栈（碎片任务另议） | 进碎片流程 (`未核实`) |
| `TipsScreen` | `ViewTips(mode)` / `ShowTips(arg)` | 点击解锁 Tip (`id/index`) | `MENU_TIPS, tipIndex (>=0)` | `ReturnPage=page`; 淡出 BGM0(`500ms`); 清当前文本框(不清历史); `CanSave=false`; 出栈后 `CallScript(tip.Script)`（C 需回退 PC 或由脚本循环） | 播 Tip 剧本直到 `Return` (`源码证实`) |
| `TipsScreen` | 同上 | 点击锁定 Tip | 无操作（拦截） | 不触发 `OpenTips` | 保持列表 |
| `TipsScreen` | 同上 | `ExitButton` / 返回 | `MENU_TIPS, -1` | `ReturnPage=page`; `CanSave=true`; 淡出 BGM0(`500ms`); 写 `TipsMode=(mode==2?1:2)`, `LOCALWORK_NO_RESULT=1`; 出栈 | 按 `TipsMode` 返章节/Extras/标题 (`源码证实`) |
| `ExtraScreen` | `ViewExtras()` / `ShowExtras()` | `ViewTips` | `MENU_EXTRAS, 1` | `TipsMode=5`, `LOCALWORK_NO_RESULT=1`; 出栈 | 调 `ViewTips(2)` (`源码证实`) |
| `ExtraScreen` | 同上 | `CastReview` | `MENU_EXTRAS, 2` | 仅 `GFlag_GameClear!=0` 可见; 出栈并 `CallScript(A:"omake_01" / B:"staffroom")` | 播后日谈 (`源码证实`) |
| `ExtraScreen` | 同上 | `ChapterJump` | 打开 `ChapterJump` 界面 | 等 `500ms` 压入 `StateChapterJump` | 选章或返回 (`源码证实`) |
| `ExtraScreen` | 同上 | `Continue` / 返回 | `MENU_EXTRAS, 0` | `LOCALWORK_NO_RESULT=0`; `ClearTempAudio()`; 淡出 BGM0(`1000ms`); **`JumpToBlock("Title")`**; 出栈（C 写 `TipsMode=0` 不跳转） | 回标题 (`源码证实`) |
| `ChapterJumpScreen` | 从 `ExtraScreen` 进入 | 点击某章节 | `MENU_JUMP, entryIndex` | 解锁条件见 2.2; B 版写 `s_jump=ChapterNumber`; `FileName!=null` 则 `JumpToScript(FileName, BlockName)` 否则 `JumpToBlock(BlockName)`; 出栈 | 跳至指定章节 (`源码证实`) |
| `ChapterJumpScreen` | 同上 | `Return` / 返回 | `MENU_JUMP, -1` | 仅出栈（不改 Flag） | 由脚本衔接 |

---

## 五、最小测试向量（JSON）

```json
[
  {
    "id": "07-01",
    "initial": {
      "variant": "A",
      "game_state": "Normal",
      "global_flags": {
        "GFlag_GameClear": 0,
        "GHighestChapter": 0
      },
      "local_flags": {
        "LOCALWORK_NO_RESULT": 1,
        "TipsMode": 0
      },
      "can_save": true,
      "call_stack_depth": 1
    },
    "events": [
      {
        "op": "TitleScreen"
      },
      {
        "op": "ui_click",
        "screen": "TitleScreen",
        "button": "0-Start"
      }
    ],
    "expected": {
      "title_bg": "BG1",
      "title_cg_gallery_visible": false,
      "local_flags": {
        "LOCALWORK_NO_RESULT": 0,
        "TipsMode": 0
      },
      "game_state": "Normal",
      "history_cleared": true,
      "call_stack_depth": 1,
      "script_branch_after_title": null
    },
    "evidence": [
      "A:Assets.Scripts.UI.TitleScreen/TitleScreen.cs#L67-L83",
      "A:Assets.Scripts.UI.TitleScreen/TitleScreenButton.cs#L41-L47",
      "A:Assets.Scripts.Core.State/StateTitle.cs#L30-L35"
    ],
    "manual_check": "以空存档目录启动进入TitleScreen，确认第4个入口按钮被销毁且底图为BG1；点击Start后检查LOCALWORK_NO_RESULT==0且TextHistory已清空。"
  },
  {
    "id": "07-02",
    "initial": {
      "variant": "A",
      "game_state": "Normal",
      "local_flags": {
        "LOnikakushiDay": 2,
        "LOCALWORK_NO_RESULT": 0,
        "TipsMode": 0
      },
      "tips_return_page": 0,
      "can_save": true,
      "bgm_ch0": "bgm_end.ogg",
      "temp_audio_saved": false,
      "tips_catalog": [
        { "Id": 0, "Script": "tip_01", "UnlockChapter": 1 },
        { "Id": 1, "Script": "tip_02", "UnlockChapter": 2 },
        { "Id": 9, "Script": "tip_10", "UnlockChapter": 2 }
      ]
    },
    "events": [
      { "op": "SavePoint", "jp": "JP_END", "en": "EN_END" },
      { "op": "ViewChapterScreen" },
      { "op": "ui_click", "screen": "ChapterScreen", "button": "NewTips" },
      { "op": "ViewTips", "arg": 1 },
      { "op": "ui_click", "screen": "TipsScreen", "button": "PageRight" },
      { "op": "ui_click", "screen": "TipsScreen", "tip_script": "tip_10" },
      { "op": "Return" },
      { "op": "ViewTips", "arg": 1 },
      { "op": "ui_click", "screen": "TipsScreen", "tip_script": "tip_02" },
      { "op": "Return" },
      { "op": "ViewTips", "arg": 1 },
      { "op": "ui_click", "screen": "TipsScreen", "button": "ExitButton" },
      { "op": "ViewChapterScreen" },
      { "op": "ui_click", "screen": "ChapterScreen", "button": "Continue" }
    ],
    "expected": {
      "local_flags": {
        "TipsMode": 2,
        "LOCALWORK_NO_RESULT": 0
      },
      "can_save_during_tip": false,
      "can_save_after_exit": true,
      "tips_return_page_restored_on_reenter": 1,
      "history_preserved_across_tips": true,
      "bgm_restored_on_chapter_reenter": "bgm_end.ogg",
      "temp_audio_cleared_on_continue": true,
      "read_text_contains": [ "tip_10.mg", "tip_02.mg" ],
      "next_chapter_branch": null
    },
    "evidence": [
      "A:Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L1727-L1774",
      "A:Assets.Scripts.Core.State/StateViewTips.cs#L27-L58",
      "A:Assets.Scripts.UI.Tips/TipsManager.cs#L103-L153",
      "A:Assets.Scripts.Core.Audio/AudioController.cs#L149-L166",
      "A:Assets.Scripts.UI.ChapterScreen/ChapterButton.cs#L36-L53"
    ],
    "manual_check": "章节末选NewTips进列表，翻页后点读一条Tip，验证CanSave==false且菜单BGM淡出；Return回列表验证仍在第2页；再读一条并点ExitButton重进ChapterScreen，验证原BGM与SavePoint文本恢复，点Continue后清空tempSavedAudio。"
  },
  {
    "id": "07-03",
    "initial": {
      "variant": "A_vs_C",
      "local_flags": {
        "LOnikakushiDay": 2
      },
      "tips_catalog": [
        { "Id": 0, "Script": "tip_01", "UnlockChapter": 1 },
        { "Id": 1, "Script": "tip_02", "UnlockChapter": 2 },
        { "Id": 2, "Script": "tip_03", "UnlockChapter": 5 }
      ]
    },
    "events": [
      { "op": "ui_click", "screen": "ChapterScreen", "button": "ViewAllTips" },
      { "op": "ViewTips", "arg": 0 }
    ],
    "expected": {
      "local_flags": {
        "TipsMode": 3,
        "LOCALWORK_NO_RESULT": 1
      },
      "visible_tip_ids": [ 0, 1 ],
      "locked_entry_behavior_local": "hidden_when_only_unlocked_counted",
      "locked_entry_behavior_global_A": "rendered_as_tipslocked_unclickable",
      "locked_entry_behavior_C": "omitted_from_visible_list"
    },
    "evidence": [
      "A:Assets.Scripts.UI.Tips/TipsData.cs#L174-L215",
      "A:Assets.Scripts.UI.Tips/TipsManager.cs#L78-L98",
      "A:Assets.Scripts.UI.Tips/TipsEntry.cs#L71-L80",
      "C:menus.cpp#L39-L47"
    ],
    "manual_check": "在ChapterScreen选ViewAllTips以TipsMode=0打开列表，确认仅Id=0,1可点击；UnlockChapter=5的tip_03不可打开；若在global模式下，验证A会显示tipslocked占位而C省略。"
  },
  {
    "id": "07-04",
    "initial": {
      "variant": "B",
      "global_flags": {
        "GTotalTips": 2,
        "GFlag_GameClear": 0
      },
      "tips_catalog": [
        { "Id": 0, "Script": "tip_a" },
        { "Id": 1, "Script": "tip_b" },
        { "Id": 2, "Script": "tip_c" }
      ]
    },
    "events": [
      { "op": "ViewExtras" },
      { "op": "ui_click", "screen": "ExtraScreen", "button": "ViewTips" },
      { "op": "ViewTips", "arg": 2 },
      { "op": "SetGlobalFlag", "name": "GFlag_GameClear", "value": 1 },
      { "op": "ViewTips", "arg": 2 }
    ],
    "expected": {
      "local_flags": {
        "TipsMode": 5,
        "LOCALWORK_NO_RESULT": 1
      },
      "visible_ids_before_clear": [ 0, 1 ],
      "visible_ids_after_clear": [ 0, 1, 2 ],
      "global_limit_after_clear": 999
    },
    "evidence": [
      "B:Assets.Scripts.UI.Tips/TipsData.cs#L39-L59",
      "B:Assets.Scripts.UI.Extra/ExtraButton.cs#L55-L59"
    ],
    "manual_check": "使用B版格式设GTotalTips=2、GFlag_GameClear=0，从Extras打开全局Tips验证仅见Id<2；置GFlag_GameClear=1后重开，验证Id=2立即解锁。"
  },
  {
    "id": "07-05",
    "initial": {
      "variant": "A_and_C",
      "local_flags": {
        "LOCALWORK_NO_RESULT": 0,
        "TipsMode": 4
      }
    },
    "events": [
      { "op": "ChapterPreview" },
      { "op": "ui_cancel", "screen": "ChapterPreview" },
      { "op": "ViewTips", "arg": 1 },
      { "op": "ui_click", "screen": "TipsScreen", "button": "ExitButton" },
      { "op": "ViewExtras" },
      { "op": "ui_click", "screen": "ExtraScreen", "button": "Continue" }
    ],
    "expected": {
      "after_preview_cancel": {
        "LOCALWORK_NO_RESULT": 0
      },
      "after_tips_exit_from_mode1": {
        "TipsMode": 2,
        "LOCALWORK_NO_RESULT": 1
      },
      "after_extras_continue_A": {
        "LOCALWORK_NO_RESULT": 0,
        "jump_target": "Title",
        "call_stack_cleared": true
      },
      "after_extras_continue_C": {
        "TipsMode": 0,
        "LOCALWORK_NO_RESULT": 0,
        "jump_target": null
      }
    },
    "evidence": [
      "A:Assets.Scripts.UI.ChapterPreview/ChapterPreviewButton.cs#L24-L32",
      "A:Assets.Scripts.Core.State/StateViewTips.cs#L39-L58",
      "A:Assets.Scripts.UI.Extra/ExtraButton.cs#L54-L60",
      "C:game.cpp#L257-L285",
      "C:menus.cpp#L262-L266"
    ],
    "manual_check": "依次取消ChapterPreview、直接关闭Tips(1)、在Extras点Continue，核对每步后的LOCALWORK_NO_RESULT与TipsMode，并验证A/B调JumpToBlock(\"Title\")清调用栈而C仅解阻塞。"
  },
  {
    "id": "07-06",
    "initial": {
      "variant": "A",
      "global_flags": {
        "GFlag_GameClear": 1,
        "GHighestChapter": 3
      },
      "local_flags": {
        "LOCALWORK_NO_RESULT": 0,
        "TipsMode": 0
      }
    },
    "events": [
      { "op": "TitleScreen" },
      { "op": "ui_click", "screen": "TitleScreen", "button": "3-CGGallery" },
      { "op": "ui_click", "screen": "ExtraScreen", "button": "ViewTips" },
      { "op": "ViewTips", "arg": 2 },
      { "op": "ui_click", "screen": "TipsScreen", "button": "ExitButton" }
    ],
    "expected": {
      "title_bg": "BG2",
      "title_cg_gallery_visible": true,
      "after_title_gallery_click": {
        "LOCALWORK_NO_RESULT": 1,
        "TipsMode": 1,
        "called_block": "ViewTipsDisplay"
      },
      "after_global_tips_exit": {
        "TipsMode": 1,
        "LOCALWORK_NO_RESULT": 1
      }
    },
    "evidence": [
      "A:Assets.Scripts.UI.TitleScreen/TitleScreen.cs#L69-L77",
      "A:Assets.Scripts.UI.TitleScreen/TitleScreenButton.cs#L54-L62",
      "A:Assets.Scripts.Core.State/StateViewTips.cs#L53-L56"
    ],
    "manual_check": "设GHighestChapter=3且GFlag_GameClear=1进TitleScreen，确认底图为BG2且入口按钮可见；点入ViewTips(2)后关闭，验证TipsMode回写为1而非2。"
  },
  {
    "id": "07-07",
    "initial": {
      "variant": "B",
      "global_flags": {
        "GFlag_GameClear": 0,
        "GHighestChapter": 2
      },
      "chapterjump_entries": [
        { "English": "Ch1", "Japanese": "一章", "ChapterNumber": 1, "ArcNumber": 0, "BlockName": "Ch1_Block", "FileName": null },
        { "English": "Ch3", "Japanese": "三章", "ChapterNumber": 3, "ArcNumber": 0, "BlockName": "Ch3_Block", "FileName": "arc_ch3" },
        { "English": "Ch4", "Japanese": "四章", "ChapterNumber": 4, "ArcNumber": 0, "BlockName": "Ch4_Block", "FileName": null }
      ]
    },
    "events": [
      { "op": "ViewExtras" },
      { "op": "ui_click", "screen": "ExtraScreen", "button": "ChapterJump" },
      { "op": "ui_click", "screen": "ChapterJumpScreen", "entry_chapter": 3 }
    ],
    "expected": {
      "visible_chapters": [ 1, 3 ],
      "hidden_chapters": [ 4 ],
      "after_jump_click": {
        "local_s_jump": 3,
        "jump_script": "arc_ch3",
        "jump_block": "Ch3_Block",
        "call_stack_cleared": true
      }
    },
    "evidence": [
      "B:Assets.Scripts.UI.ChapterJump/ChapterJumpButton.cs#L50-L100",
      "B:MOD.Scripts.UI.ChapterJump/MODChapterJumpController.cs#L34-L50"
    ],
    "manual_check": "未通关且GHighestChapter=2时打开ChapterJump，验证ChapterNumber=1,3可见而4隐藏(因2+1<4)；点击ChapterNumber=3验证local s_jump==3且触发JumpToScript(\"arc_ch3\",\"Ch3_Block\")。"
  },
  {
    "id": "07-08",
    "initial": {
      "variant": "A_B_C",
      "local_flags": {
        "LConsoleArc": 1
      },
      "tips_json_content": {
        "0": [
          { "Id": 0, "Script": "arc0_t1", "UnlockChapter": 1 }
        ]
      }
    },
    "events": [
      { "op": "load_tips_catalog" }
    ],
    "expected": {
      "A_with_tips_json_missing_arc1": [],
      "B_with_tips_json_missing_arc1": [],
      "C_with_tips_json_missing_arc1": [
        { "Id": 0, "Script": "arc0_t1", "UnlockChapter": 1 }
      ],
      "A_without_tips_json": "fallback_hardcoded_20_tips",
      "B_without_tips_json": "fallback_StreamingAssets_Data_tips_txt",
      "C_without_tips_json": []
    },
    "evidence": [
      "A:MOD.Scripts.UI.Tips/MODTipsController.cs#L49-L63",
      "B:Assets.Scripts.UI.Tips/TipsData.cs#L17-L28",
      "C:game.cpp#L87-L118"
    ],
    "manual_check": "提供仅含key \"0\" 的tips.json并设LConsoleArc=1，验证A/B返回空列表而不回退内置表，C却将其混入全局列表；删除tips.json后再核对三者回退行为。"
  }
]
```

---

## 六、最可能导致错误实现的反例

**反例：照搬上游 C（`vn-player`）的 `repeatCurrentInstruction()` + 扁平化 `tips.json` + “仅写 Flag 不管 `TempAudio`/`TempSnapshot`/`CanSave`/`JumpToBlock`”实现菜单层。**
- **为什么必然出错**：
  1. **Tips 返回循环逻辑冲突**：C 的 `uiDone(k)` 通过 `repeatCurrentInstruction()` 在 Tip 剧本 `Return` 后**强制原地重执行 `ShowTips`**（[`C:game.cpp#L270`](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/game.cpp#L270)），而 A/B 原版引擎中 `Return()` 会跳到 `LineNum + 1`（[`A:BurikoScriptSystem.cs#L145`](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptSystem.cs#L145)），靠脚本自身的条件循环重调 `ViewTips`（`TipsMode` 未被 `OpenTips` 改为 `2`）。若部分脚本在 `ViewTips` 之后还有后置语句（如清理或分支判断），`repeatCurrentInstruction()` 会导致永远卡在 `ShowTips` 与 `Return` 之间死循环，或跳过原版脚本应执行的中间语句；反之若未按原版保持 `TipsMode` 与 `LOCALWORK_NO_RESULT` 原值，返回列表后则会直接退出 Tips 界面。
  2. **跨章数据污染与存档损坏**：C 不按 `LConsoleArc` 过滤 `tips.json` 会把合集补丁中的他章剧透 Tips 全部暴露；未实现 `CanSave = false` 与 `RestoreTempSnapshot()` 会让玩家在阅读 Tip 时把调用栈和临时文本框写死进存档，读档后直接丢主线进度甚至在 Tip 末尾 `Return` 时因栈深错乱抛异常。
