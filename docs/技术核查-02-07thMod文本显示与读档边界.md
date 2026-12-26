# 《寒蝉鸣泣之时》07th Mod 兼容运行时第二项独立技术核查：ADV/NVL 文本显示、等待与存读档边界

- **核查日期**：2026-12-13
- **核查约束**：仅依据公开源码进行独立核查，未使用任何本机游戏资源、剧情或补丁文件，未运行游戏或安装器，未修改工程源码。公开版本的行为**不代表**也不等同于任何本机 YCX/汉化补丁的行为。
- **目标提交访问确认（全部可访问并已逐行核对）**：
  1. `07th-mod/higurashi-assembly`（`mod` 分支 HEAD）：[`c6b8d537f89130bc606691b09d8792167d628ce2`](https://github.com/07th-mod/higurashi-assembly/tree/c6b8d537f89130bc606691b09d8792167d628ce2)（简称 `c6b8d53`）
  2. `07th-mod/higurashi-assembly`（历史 `matsuri-mod` 合并提交）：[`16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7`](https://github.com/07th-mod/higurashi-assembly/tree/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7)（简称 `16f8aac`）
  3. `abdurrahmakar-png/vn-player`（`engines/mg` 独立 C++ 复刻引擎）：[`ba5c17739db8b214656ed99c994a7b9dc7cb7d79`](https://github.com/abdurrahmakar-png/vn-player/tree/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg)（简称 `ba5c177`）

---

## 一、`OutputLine` 与 `OutputLineAll` 调用链、参数语义与行模式状态转移表

### 1.1 参数、槽位、语言选择与边界输入【已证实 + 版本限定】

1. **参数读取与槽位映射**
   - `OutputLine(nameJp, textJp, nameEn, textEn, textMode)`（[`BurikoScriptFile.cs` (`c6b8d53`) `OperationOutputLine` L331-L357](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L331-L357)；[`16f8aac` L370-L400](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L370-L400)）：
     - `nameJp`（arg0）、`nameEn`（arg2）：若为 `BurikoValueType.Null`（脚本传入 `NULL`），赋为 `""`（`string.Empty`）；否则读 `StringValue()`。
     - `textJp`（arg1）：读取后执行 `text3 = text3.Replace("\\n", "\n")`（字面反斜杠 `n` 转换行）。
     - `textEn`（arg3）：直接读取 `StringValue()`，**原版未对 `textEn` 执行 `.Replace("\\n", "\n")`**（而 `vn-player` [`text.cpp` L62-L70](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/text.cpp#L62-L70) 对日/英双槽均做 `unescape()`）。
     - `textMode`（arg4）：`IntValue()` 强转为 `(BurikoTextModes)num`。
     - 随后依次执行：`TextHistory.RegisterLine(textEn, textJp, nameEn, nameJp)` → `TextController.SetText(nameJp, textJp, textMode, 1)` → `TextController.SetText(nameEn, textEn, textMode, 2)` → `ExecuteActions()` → `TakeSaveSnapshot(string.Empty)`。
   - `OutputLineAll(name, text, textMode)`（[`BurikoScriptFile.cs` (`c6b8d53`) `OperationOutputLineAll` L359-L380](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L359-L380)；[`16f8aac` L402-L423](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L402-L423)）：
     - `name`（arg0）判 `Null` 逻辑同上；`text`（arg1）做 `.Replace("\\n", "\n")`。
     - 双语历史槽位均传 `(text, text, name, name)`；**若 `textMode == Normal (0)` 会立即调用 `TextHistory.PushHistory()`**；随后**仅调用一次** `TextController.SetText(name, text, textMode, 0)`（`language == 0`）。
   - **【版本限定】`OperationOutputLine` 入历史推入时机**：
     - `16f8aac`（[`BurikoScriptFile.cs` L391-L394](https://github.com/07th-mod/higurashi-assembly/blob/16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L391-L394)）中，`OutputLine` 遇到 `Normal (0)` 会立即调用 `TextHistory.PushHistory()`。
     - `c6b8d53`（[`BurikoScriptFile.cs` L351-L355](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L351-L355)）移除了该处的 `PushHistory()`，改为留在 `TextHistory.last` 中，直到下一次 `ClearMessage()` 或下一条以 `"\n"` 开头的 `RegisterLine()` 才推入 `TextHistory.lines`。

2. **`null`、空字符串 `""`、换行、富文本标记与 `NameFormat` 拼接**（[`TextController.cs` (`c6b8d53`) L289-L541](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.TextWindow/TextController.cs#L289-L541)）：
   - **空名 / `NULL`**：`SetText` L440-L443 当 `!appendNext` 时**无条件**执行 `text = string.Format(NameFormat, name) + text;`（**不判断 `name == ""`**）。因此在 ADV 模式默认 `NameFormat = "<size=+4>{0}\n</size>"` 下，传入 `NULL` 或 `""` 仍会在正文前拼出 `"<size=+4>\n</size>"`（产生额外空行）。相比之下，[`TextHistory.FormatName` L51-L62](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.History/TextHistory.cs#L51-L62) 与 `vn-player` [`applyNameFormat` (`text.cpp` L51-L60)](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/text.cpp#L51-L60) 均对 `name == ""` 返回 `""`。
   - **换行与历史切行**：`TextHistory.RegisterLine`（[`TextHistory.cs` L67-L78](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.History/TextHistory.cs#L67-L78)）会先移除 `<size=...>` / `</size>` 标签；若 `english.StartsWith("\n")`，会删去双语全部 `\n` 并强制调用 `PushHistory()`，若删完双语均为空则直接 `return` 不新建 `HistoryLine`（用于仅换行占位）。
   - **富文本标记与打字**：`TextController.AddText`（L307-L342）遇到 `'<'` 置 `flag = true` 直到 `'>'`，遇到 `'\\'` 置 `flag2 = true` 到下一非 `'\\'` 字符；在 `!isFade || flag || flag2` 时加入 `(c, 0f, 0f)`，不累加 `textTimeRemaining`。
     - **已证实源码细节（`displayimmediate` 偏移 bug）**：`CreateText` L367 将 `displayimmediate` 设为格式化后 `string.Format(NameFormat, name).Length`（含 `<size=+4>` 等标签字符数），但 `AddText` 在 `flag == true` 时直接 `continue` 分支而不递减 `displayimmediate`，导致 `NameFormat` 内每有 1 个标签字符，正文前就会多 1 个非标签字符被瞬间显示而不参与渐显打字。
   - **打字时间公式**：每非标签字符耗时 `timePerChar * num * num2`，其中 `timePerChar = 0.025f`，`num = (100 - speed) / 100f * 2f`（`OverrideTextSpeed != -1` 优先，其次 `IsAuto` 用 `AutoSpeed`，否则 `TextSpeed`），`num2 = UseEnglishText ? 1 : 2`（日文每字时间翻倍）。逐字渐显通过 [`TextCharacter.GetCharacter(delta)` (`TextCharacter.cs` L29-L47)](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.TextWindow/TextCharacter.cs#L29-L47) 生成 `<alpha=#XX>` 实现。
   - **命令收到 vs 屏幕实际可见时间点【已证实】**：
     1. 执行 `OutputLine` / `OutputLineAll` 时，`ExecuteActions()`（[`GameSystem.cs` L460-L477](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core/GameSystem.cs#L460-L477)）将 `CanAdvance = false` 并启动 `ActionRunner` 协程等待 **2 帧**（两次 `yield return null`）才恢复推进。
     2. 若当前 `MessageBoxVisible == true` 或 `IsSkipping == true`：`SetText` 同步执行 `CreateText`（写入 `charList`）。其中 `IsSkipping == true` 时立即在同帧调 `UpdateTextArea()` 写入 `TextArea.text`；`IsSkipping == false` 时要等到**下一帧 `GameSystem.Update()` → `TextController.Update()` → `UpdateTextArea()`**（[`TextController.cs` L543-L548](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.TextWindow/TextController.cs#L543-L548)）才刷新 `TextArea.text` 呈现可见文字（并从 0 透明开始渐显）。
     3. 若 `!MessageBoxVisible && !IsSkipping`：`SetText`（L524-L532）发起 `MainUIController.FadeIn(0.2f)`（立刻置 `MessageBoxVisible = true` 并加 `0.2s` `WaitForMove`），**延迟到 0.2s 后该 `WaitForMove` 结束回调才执行 `CreateText` 并更新 `appendNext`**，随后下一帧渲染可见。

### 1.2 行模式整数（`BurikoTextModes`）状态转移表【已证实】

枚举定义见 [`BurikoTextModes.cs` (`c6b8d53`) L3-L10](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoTextModes.cs#L3-L10)，文本状态机见 [`TextController.cs` L345-L419, L521/L530/L537](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.TextWindow/TextController.cs#L345-L419) 与 [`GameSystem.cs` L773-L849, L968-L993](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core/GameSystem.cs#L773-L849)：

| 整数值与枚举名 | 追加/替换 (`appendNext` 在本次与之后) | 何时开始/结束打字 | 是否等输入 (`WaitForInput`) | 第一次点击是否只补完文字 (`!IsSkipping`) | 何时清屏 (`ClearText`) | 哪一步执行下一条指令 | 何时入历史 (`TextHistory`) |
|---|---|---|---|---|---|---|---|
| **`0` (`Normal`)** | 依当前 `appendNext`（`false` 清 `charList` 替换、`true` 追加）；本次 `CreateText` 后置 `appendNext = false` | `!IsSkipping` 时同次 `CreateText` 置 `isFading = true` 加 `WaitForText`；打字时间归零或点击后结束（若 `!MessageBoxVisible` 延后 0.2s） | **是**（加 `WaitForInput`，回调为 `ClearText`） | **是**（有 `WaitForText` 时 `ClearWait()` 仅调 `ClearTextWait(true)` 补完文字，保留 `WaitForInput`） | 1) 非自动：`WaitForInput` 被第二次点击（或已打完字后的第一次点击）触发 `ClearText` 清屏；2) 跳过：`ClearAllWaits` 触发 `ClearText`；3) 自动：`HasExistingWaits` 移除 `WaitForInput` 不调回调，由下页 `appendNext == false` 覆盖 `charList` | `WaitForInput` 被清除且 `ActionRunner` 2 帧结束后 | 1) `OutputLine`：`c6b8d53` 留 `last`，待 `ClearMessage()` 或 `\n` 开头下条入 `lines`；`16f8aac` 立即 `PushHistory()`；2) `OutputLineAll`：立即 `PushHistory()` |
| **`1` (`Continue`)** | 依当前 `appendNext`；之后置 `appendNext = true`（下条追加） | `!IsSkipping` 时置 `isFading = true`，**不加 `WaitForText`**，文字在后台边推进边渐显；或被后续带 `WaitForText` 的文本合并结束 | **否** | 无阻塞等待；若此时玩家点击，先清当前等待链上的已有等待并触发 `StopVoiceOnClick` | 不清屏 | 立即（仅受 `ExecuteActions` 2 帧与下条指令自身延迟约束），**不等打字完成** | 仅调用 `RegisterLine` 写入/追加到 `last`（不 `PushHistory`） |
| **`2` (`WaitForInput`)** | 依当前 `appendNext`；之后置 `appendNext = true`（下条继续追加） | 同 `0`（加 `WaitForText`） | **是**（加 `WaitForInput`，**回调为 `null`**） | **是**（有 `WaitForText` 时第一次点击只补完文字，第二次点击才解除 `WaitForInput`） | **不清屏**（保留当前文字供下条追加，直到后续 `0` / `ClearMessage`） | `WaitForInput` 被第二次点击（或打完字后首击）解除后 | `RegisterLine` 写入 `last`；**不 `PushHistory`**（对比 `vn-player` `text.cpp:90`：模式 0 和 2 均立即 `pushHistory`） |
| **`3` (`ContinueAftertyping`)** | 依当前 `appendNext`；之后置 `appendNext = true` | 同 `0`（加 `WaitForText`） | **否** | **是，但仅需这一次点击**：`ClearWait()` 清除 `WaitForText` 并补完文字后，无 `WaitForInput` 阻挡，立即继续 | 不清屏 | `WaitForText` 计时结束或首次点击补完后立即执行下一条 | `RegisterLine` 写入 `last`（不 `PushHistory`） |
| **`4` (`WaitThenContinue`)** | 依当前 `appendNext`；之后置 `appendNext = true` | 同 `3`（在 `CreateText` 的 `switch` 中与 `3` 完全同分支，加 `WaitForText`） | **否** | 同 `3`（首次点击补完并立即推进） | 不清屏 | `WaitForText` 结束或首次点击补完后 | `RegisterLine` 写入 `last`（不 `PushHistory`）；注：若后续进入 `SetAutoTextWait()`，`lastMode == 4` 会加字符数×0.01s 阅读时长，而 `1`/`3` 不加 |
| **其他整数（如 `5`、`-1`）** | 强转为枚举后 `textMode != Normal`，故置 `appendNext = true` | 置 `isFading = !IsSkipping`，**不命中 `switch`**，不加 `WaitForText` | **否** | 同 `1`（但不置 `MODLineContinueDetect`，`Update()` 也不调 `ClearVoiceWaits`） | 不清屏 | 立即（仅受 2 帧 `ExecuteActions` 限制） | 仅 `RegisterLine` 写入 `last`（`OutputLineAll` 中也不触发 `PushHistory`） |

---

## 二、ADV / NVL / 临时 NVL 开关、布局命令、英文空格核查与可见差异

### 2.1 脚本层决定 vs 宿主行为改变【已证实】

| 开关 / 命令 | 脚本层作用 | 宿主（C# 引擎）实际行为变化 | 源码依据 |
|---|---|---|---|
| **`GADVMode` (Global 500)** | 脚本读 `GetGlobalFlag(GADVMode)` 选 ADV/NVL 台词与清屏分支 | 1) `MainUIController.ShowLayerBackground` 用其选窗底图 `"windo_filter_adv"` vs `"windo_filter"`/`"windo_filter_nvladv"`；2) `ADVModeSettingLoad`/`NVLModeSettingLoad` 用其决定加载后是否立即生效；3) `Enable/DisableNVLModeINADVMode` 仅在 `GADVMode == 1` 时切换布局 | [`MainUIController.cs` L122](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI/MainUIController.cs#L122), [`MODMainUIController.cs` L176, L198](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/MOD.Scripts.UI/MODMainUIController.cs#L176-L202) |
| **`NVL_in_ADV` (Local 518)** | 标记当前是否处于 ADV 中的临时 NVL 段落（存局部 `flags`，随存档保存） | 由 `ModEnable/DisableNVLModeInADVMode` 设为 `1/0`；当 `GADVMode == 1` 时立刻切换窗口底图（`windo_filter_nvladv` ↔ `windo_filter_adv`）、`GLinemodeSp`（`2` ↔ `0`）和 `NVLADVModeSettingStore` ↔ `ADVModeSettingStore` 布局；读档时（`LoadGame` L463-L470）也会依三者同步 | [`BurikoScriptFile.cs` L2402-L2414](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L2402-L2414), [`MODActions.cs` L291-L316](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/MOD.Scripts.UI/MODActions.cs#L291-L316) |
| **`GLinemodeSp` (Global 501)** | **主要由脚本分支读取**（控制是否插入 `\n` 与清屏方式） | `TextController` **不读它**控制文本拼接；宿主仅在预设同步、`*SettingLoad` 写入及读档检查（`LoadGame` L463-L470）时读写它 | [`MODActions.cs` L236, L258, L273](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/MOD.Scripts.UI/MODActions.cs#L223-L280), [`BurikoScriptSystem.cs` L463-L470](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptSystem.cs#L463-L470) |
| **`GRyukishiMode` (Global 526)** | 标识 Ryukishi/OG 预设 | 宿主在 `GADVMode != 1` 时选 `"windo_filter_nvladv"` 底图；在 `MODMainUIController` 中强制置 `GLinemodeSp = 2` 并套用 `RyukishiModeSettingStore()`（`1024x768`，`NameFormat = ""`） | [`MainUIController.cs` L168-L186](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI/MainUIController.cs#L168-L186), [`MODMainUIController.cs` L108-L123, L205, L241](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/MOD.Scripts.UI/MODMainUIController.cs#L108-L123) |
| **`ModEnableNVLModeInADVMode` / `ModDisableNVLModeInADVMode`** | 更新局部 Flag `NVL_in_ADV` 为 `1` / `0` | 若 `GADVMode == 1` 立即重绘窗底、改 `GLinemodeSp` 并切换 `NVLADVModeSettingStore` / `ADVModeSettingStore`；**不清理当前文本缓冲**。对比 `vn-player`（[`commands.cpp` L90-L91](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/commands.cpp#L90-L91), [`game.h` L93](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/game.h#L93)）：仅设 `NVL_in_ADV`，**既不切换布局也不改 `GLinemodeSp`** | [`MODActions.cs` L291-L316](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/MOD.Scripts.UI/MODActions.cs#L291-L316) |
| **布局加载命令（4 类）** | 均由脚本传 13 个布局参数写入 `MODMainUIController` 静态字段 | `ADVModeSettingLoad` 在 `GADVMode == 1` 时立刻生效；`NVLModeSettingLoad` 在 `GADVMode != 1` 时立刻生效（若 `GRyukishiMode == 1` 优先 Ryukishi）；**`NVLADVModeSettingLoad` 永不立即生效**；`RyukishiModeSettingLoad` 仅 `GRyukishiMode == 1` 时立即生效 | [`BurikoScriptFile.cs` L2416-L2498](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L2416-L2498), [`MODMainUIController.cs` L161-L242](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/MOD.Scripts.UI/MODMainUIController.cs#L161-L242) |
| **`SetNameFormat`** | 脚本显式指定格式串 | 立即覆盖 `TextController.NameFormat`（注意：`*SettingStore()` 会用预设格式串覆盖它；`vn-player` [`commands.cpp` L109](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/commands.cpp#L109) 仅改 `g.adv_.nameFormat`） | [`BurikoScriptFile.cs` L1900-L1906](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L1900-L1906) |
| **`ClearMessage`** | 脚本显式清页并入历史 | 立即 `TextController.ClearText()` + `TextHistory.PushHistory()` | [`BurikoScriptFile.cs` L382-L388](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L382-L388) |
| **`DisableWindow`** | 隐藏对话框与头像框 | 非跳过时 `FadeOut(0.5f, isBlocking: true)` + `FadeFace(0.5f, true)`，置 `MessageBoxVisible = false` 并阻塞 0.5s (`WaitForScene`)；跳过时耗时 0s 不阻塞（`vn-player` 调 `waitActions()` 亦做同样淡出） | [`BurikoScriptFile.cs` L416-L431](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L416-L431) |
| **`WaitForInput`** | 脚本显式插入点击停顿 | 若 `isFading` 先加 `WaitForText`；调 `ExecuteActions()`；加 `Wait(0f, WaitForInput, onFinish: null)`（**结束不清屏**）；若 `IsAuto` 加 `WaitForAuto`（注意 `vn-player` [`commands.cpp` L76](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/commands.cpp#L76) 直接 `wait_ = Wait::Click`，不单独加 `WaitForText`） | [`BurikoScriptFile.cs` L283-L294](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L283-L294) |

### 2.2 非英文模式下 English 文本槽是否自动插空格？哪些规则只适合英文？【已证实】

1. **原版 `higurashi-assembly`（[`TextController.cs` L456-L475](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.TextWindow/TextController.cs#L456-L475)）**：
   - 当 **`UseEnglishText == true`**（当前显示英文）时，英文槽进入 `else` 分支直接 `CreateText`，**完全没有自动插空格**。
   - 自动插空格逻辑**仅存在于 `language == 2 && !UseEnglishText`（即当前处于日文模式、后台缓存英文槽）分支中**：
     - 规则 A：若 `englishprev` 以 `,`、`.`、`!`、`?` 结尾，则给本次 `text` **末尾**拼接 `" "`（`text += " "`）。
     - 规则 B：`englishprev[last] > 'a' && englishprev[last] < 'Z'`（因 ASCII `'a' (97) > 'Z' (90)`，**该条件恒为假，永不触发**）。
     - 若把中文/非英文文本放进 English 文本槽且处于非英文显示模式：只要上一段不以英文半角标点 `,` / `.` / `!` / `?` 结尾（中文标点 `，`、`。`、`！`、`？` 不会命中），**不会**自动插空格；若以英文 `,`/`.`/`!`/`?` 结尾，则会把空格加到新段**末尾**（也是原版移植残留 bug），切回英文模式（`L` 键 `SwapLanguages`）时可见。
2. **对比 `vn-player (ba5c177)`（[`text.cpp` L71-L75](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/text.cpp#L71-L75)）**：
   - **完全相反且会污染英文模式下的中文槽**：`vn-player` 在 `TextBox::add` 中**无论当前语言设置如何**，只要 `en` 非空且末尾为 `.`/`,`/`!`/`?`/`"`（且不以 `\n` 或 `' '` 结尾），就**一定在 `addEn` 开头插入 `" "`（`addEn = " " + addEn`）**。
   - **仅适合英文的规则总结**：上述半角英文标点后补空格规则仅适用于英文分词排版；若将中文文本写入 `textEn` 槽位并在英文标点后拼句，`vn-player` 会强行插入多余西文空格，且 [`text.cpp` L86-L87](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/text.cpp#L86-L87) 与 [`TextController.cs` L301-L304](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.TextWindow/TextController.cs#L301-L304) 的打字速度计算仍按 `GLanguage == 1`（英文 `1x`）而非 `0`（日文 `2x`）计速。

### 2.3 同一命令序列在 ADV、NVL、ADV 中临时 NVL 的实际可见差异【已证实】

假设执行相同序列：
`OutputLine("レナ", "「あはは。", "Rena", "\"Ahaha.", 2); OutputLine(NULL, "どうしたの？」", NULL, "What's wrong?\"", 0);`

| 对比维度 | ADV (`GADVMode=1, NVL_in_ADV=0`) | NVL (`GADVMode=0, GRyukishiMode=0`) | ADV 中临时 NVL (`GADVMode=1, NVL_in_ADV=1`) |
|---|---|---|---|
| **窗口背景纹理** | `windo_filter_adv`（底栏） | `windo_filter`（全屏半透框） | `windo_filter_nvladv`（由 `EnableNVLModeINADVMode` 重绘） |
| **默认几何尺寸/字号**（[`MODMainUIController.cs` L9-L85](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/MOD.Scripts.UI/MODMainUIController.cs#L9-L85)） | `pos=(-170,-300)`, `size=(1150,250)`, `fontSize=30` | `pos=(-170,-10)`, `size=(1240,720)`, `fontSize=34` | `pos=(-170,-10)`, `size=(1240,720)`, `fontSize=34`（采用 `NVLADVMode*` 参数） |
| **默认 `NameFormat`** | `"<size=+4>{0}\n</size>"`（说话人名放大 4 号独占一行） | `""`（空串！`string.Format("", name)` 直接抹掉说话人名） | `""`（同 NVL 默认，抹掉说话人名） |
| **实际屏幕可见文本（英文模式）** | `<size=+4>Rena\n</size>"Ahaha.What's wrong?"`（注意：第 2 条无名但 `appendNext == true`，不拼 `NameFormat`；两句间无空格） | `"Ahaha.What's wrong?"`（说话人名被空 `NameFormat` 丢弃） | `"Ahaha.What's wrong?"`（全屏框显示，说话人名被丢弃） |
| **行模式与清屏行为（宿主层）** | **完全相同**：`2 (WaitForInput)` 均设 `appendNext = true`，`0 (Normal)` 均于停顿后清屏（宿主不读 `GLinemodeSp`） | **完全相同**（真实游戏里是脚本自身读 `GADVMode` / `GLinemodeSp` 改发了不同的 `OutputLine` 与 `ClearMessage`） | **完全相同**；仅当之后执行 `ModDisableNVLModeInADVMode()` 时恢复底栏与 `ADVModeNameFormat` |

---

## 三、存读档精确过程、子脚本调用与例外情况

### 3.1 概念区分：页首快照、当前帧、下一条 PC、MG 行号 (`LineNum`)、操作偏移 (`Position`)【已证实】

| 概念 | `07th-mod/higurashi-assembly` (`c6b8d53` / `16f8aac`) | `vn-player` (`ba5c177`) |
|---|---|---|
| **MG 行号 (`LineNum`)** | 编译器在每条语句前插入 `BurikoCommands.LineNum + int32`；`.mg` 头存 `lineLookup[LineNum] → Position` | `loadMg` 读取 `.mg` 时跳过 `cmd == 1 (LineNum)`，**不保存 `LineNum`**（[`mgfile.cpp` L282](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/mgfile.cpp#L282)） |
| **操作偏移 (`Position`)** | `dataStream.Position`（字节偏移）。仅运行时执行与 `If`/`Jump` 使用；**`CallScript` 压栈与 `TakeSaveSnapshot` 写盘虽然字段有 `Position`，但 `Return()` 与 `LoadGame()` 全部不用它，而是 `JumpToLineNum(...)`！** | `cur_.pc` 为扁平化 `code[]` 的**指令下标**（`step()` 在译码后立刻 `cur_.pc++`） |
| **当前帧与调用栈** | `callStack` 存 `BurikoStackEntry(Script, Position, LineNum)`；`Return()` 调 `JumpToLineNum(LineNum + 1)`（[`BurikoScriptSystem.cs` L114, L145](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptSystem.cs#L114-L145)） | `stack_` 存 `Frame{file, pc}`，其中 `pc` 在 `callScript` 时已是 `Call` 指令的**下一条指令下标**（[`game.cpp` L352-L364](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/game.cpp#L352-L364)） |
| **页首快照时机** | **每一条** `OutputLine`、`OutputLineAll` 与 `SavePoint` 末尾均调用 `TakeSaveSnapshot`，记录**当前这条语句的 `LineNum`** 与**执行前的 `prevText` + `prevAppendState`**（[`BurikoScriptFile.cs` L355, L378, L1770](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L355)） | **仅在本页第一条** `OutputLine`（即 `text.jp.empty() && text.en.empty()`）开头调用 `takeSnapshot()`，记录该页首 `OutputLine` 的 `cur_.pc - 1`（[`commands.cpp` L39](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/commands.cpp#L39), [`save.cpp` L80](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/save.cpp#L80)） |

### 3.2 自制占位符 `A`、`B`、`C` 与 `v1`、`v2` 描述子脚本存读档全过程【已证实】

设主脚本 `A` 在 `LineNum = 10` 调用 `CallScript("B")`；子脚本 `B` 内：
- `LineNum = 20`: `ModPlayVoiceLS(0, 1, "v1", 128, TRUE);`
- `LineNum = 21`: `OutputLine(NULL, "C", NULL, "C", 2);`（`WaitForInput`，即本页第 1 句）
- `LineNum = 22`: `ModPlayVoiceLS(0, 1, "v2", 128, TRUE);`
- `LineNum = 23`: `OutputLine(NULL, "D", NULL, "D", 0);`（`Normal`，同页第 2 句）
- `LineNum = 24`: `Return`（返回 `A`）

**情景：在 `B` 的 `LineNum = 23`（`"CD"` 已打出，处于 `WaitForInput` 等待点击时）存档并重新加载**：

1. **存档写入内容（`TakeSaveSnapshot` 拍于 `LineNum = 23` 末尾）**：
   - **在 `higurashi-assembly` (`c6b8d53` / `16f8aac`)**：
     - 快照记录：`callStack = [(A, LineNum=10)]`，`currentScript = B, LineNum = 23`，`fullText = "CD"`，`prevText = "C"`，`prevAppendState = true`，`currentAudio[BGM]` + `currentAudio[Voice] = {ch0: "v2"}`，以及局部变量（含 `scope`）与 `$audioTracking`（[`BurikoScriptSystem.cs` L247-L294](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptSystem.cs#L247-L294)）。
   - **在 `vn-player` (`ba5c177`)**：
     - 快照拍于 `LineNum = 21`（页首 `"C"` 开头）：`stack = [(A, pc_after_Call)]`，`cur = (B, pc_of_Line21)`，**不存 `Voice`（只存 `bgm`）**，不存 `prevText`（[`save.cpp` L67-L126](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/save.cpp#L67-L126)）。

2. **重新加载后按序发生什么**：
   - **先看到什么**：
     - `higurashi-assembly`：`LoadGame`（[`BurikoScriptSystem.cs` L371-L478](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptSystem.cs#L371-L478)）因为 `prevAppendState == true`，调 `TypeTextImmediately("C")` 把 `"C"` 立即填入 `charList`，设 `appendNext = true`，并 `JumpToLineNum(23)`。**因为 `LoadGame` 不加 `WaitForInput`**，下一帧脚本立即从 `LineNum = 23` 重跑 `OutputLine(..., "D", 0)`，于是玩家先看到已存在的 `"C"` 加上正在打字渐显的 `"D"`，随后停在 `LineNum = 23` 的 `WaitForInput`。
     - `vn-player`：`load` 恢复 `cur = (B, pc_of_Line21)` 并清空屏幕，下一帧从 `LineNum = 21` 重跑整个页首：先打出 `"C"` 并停在 `LineNum = 21` 等待点击，点击后再执行 `LineNum = 22`（播 `"v2"`）与 `LineNum = 23`（打出 `"D"`）。
   - **是否重播当前语音**：
     - `higurashi-assembly`：**会从头重播 `"v2"`**！因为 `AudioController.DeSerializeCurrentAudio`（L121-L129）对存档时刻仍在 `currentAudio[Voice]` 字典中的 `"v2"` 调用 `PlayAudio("v2.ogg", Voice, ...)`（注：即使 `"v2"` 存档前已自然播完，`OnAudioEnd` 只停播但不从 `currentAudio[Voice]` 移除，直到 `ClearText()` 才清队列；且读档重播走 `PlayVoice` 不走 `MODPlayVoiceLS`，**不触发口型**）。
     - `vn-player`：**不会重播 `"v2"`**（读档停全 24 槽且不存 Voice）；但若停在 `LineNum = 21` 后点击推进到 `LineNum = 22`，脚本会重新执行 `"v2"`。
   - **历史项是否重复**：
     - `higurashi-assembly`：**不会重复，反而会丢失整页之前与本句之前的 `"C"`**：因为 `LoadGame` 先调 `TextHistory.ClearHistory()`（L455）清空了全部历史，随后只重跑 `LineNum = 23`，因此当前历史仅剩 `"D"`（且不带 `LineNum = 22` 的 `"v2"` 语音关联）。
     - `vn-player`：**不会清空历史，但如果读档前正处于未入历史的 `Continue`/`ContinueAfterTyping` 半句，`load()` 调用 `text.clear()`（[`text.cpp` L102](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/text.cpp#L102)）会先把读档前的半句推入历史**；然后从 `LineNum = 21` 重跑，把 `"C"` 和 `"D"` 作为新条目再追加进历史（与跨存档前已入历史的条目并存）。
   - **下一次点击执行哪一步**：
     - `higurashi-assembly`：若 `"D"` 还在打字，首击补完 `"D"`；再次点击（或打完字后首击）解除 `WaitForInput`，回调 `ClearText()` 清屏，下一帧继续执行 `LineNum = 24`（`Return`）。
     - `vn-player`：因为读档回退到了页首 `LineNum = 21`，点击解除 `LineNum = 21` 的点击等待后，会先执行 `LineNum = 22`（`ModPlayVoiceLS("v2")`）和 `LineNum = 23`（`"D"`）。
   - **返回父脚本 `A` 后怎样衔接**：
     - `higurashi-assembly`：`LineNum = 24` 执行 `BurikoScriptSystem.Return()`（[`BurikoScriptSystem.cs` L128-L147](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptSystem.cs#L128-L147)），弹栈取得 `(A, LineNum=10)`，执行 `A.JumpToLineNum(10 + 1)`（跳过 `A` 中原 `CallScript("B")` 所在行 `10`，从下一行 `11` 继续），并调用 `BurikoMemory.DropScope()` 释放 `B` 的局部变量。
     - `vn-player`：`ret()` 弹栈取得 `(A, pc_after_Call)`，调用 `vars.dropAbove(stack_.size())` 释放 `B` 变量，从 `A` 调用后的下一指令继续。

### 3.3 例外情况与「剧情状态 vs 全局设置」【已证实】

1. **自动模式 (`IsAuto`)**：
   - 在 `higurashi-assembly` 中，按 `F5`/`F7` 快捷键进行快存/快读会被 [`StateNormal.cs` L144, L163](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.State/StateNormal.cs#L144-L170) 直接拒绝（`if (... || gameSystem.IsAuto ...) return false;`）。读档会强行置 `IsAuto = false`。
   - `HasExistingWaits()` 在 `IsAuto == true` 时会直接移除 `WaitForInput`（不触发其 `ClearText` 回调），改为依赖 `WaitForAuto` 与 `WaitForVoice` 定时推进（[`GameSystem.cs` L844-L847](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core/GameSystem.cs#L844-L847)）。
2. **快进模式 (`IsSkipping` / `IsForceSkip`)**：
   - 快存/快读快捷键 `F5`/`F7` 同样被 `StateNormal` 拒绝；且 `CommandLineNum` 会在遇到未读行（且 `!IsForceSkip && !SkipUnreadMessages`）时自动停止快进（[`BurikoScriptFile.cs` L1975-L1978](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptFile.cs#L1975-L1978)）。读档重置 `IsSkipping = false`。
3. **语音未结束 (`WaitForVoice` / `WaitToFinishVoicePlaying`)**：
   - 快存快捷键 `F5` 检查 `HasWaitOfType(WaitTypes.WaitForInput)`；若脚本正阻塞在 `WaitToFinishVoicePlaying`（`WaitForAudio`）或 `WaitForText` 上（尚未有 `WaitForInput`），`F5` 不触发快存；而右键菜单存档只检查 `GameSystem.CanSave`（[`SaveLoadManager.cs` L133-L136](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.UI.SaveLoad/SaveLoadManager.cs#L133-L136)）。
4. **禁存档 (`SetValidityOfSaving(FALSE)` → `CanSave = false`)**：
   - `TakeSaveSnapshot` 开头检查 `if (GameSystem.Instance.CanSave)`（[`BurikoScriptSystem.cs` L249](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptSystem.cs#L249)）：`CanSave == false` 时**既阻止 `F5` 与存档菜单按钮，也停止更新 `snapshotData`**（`vn-player` 同理：`canSave()` 检查 `savingEnabled && !snapshot_.isNull()`，但 `commands.cpp:39` 未看 `savingEnabled` 仍拍了内存快照，只禁用 `save()` 写盘！）。
5. **剧情状态 vs 全局设置**：
   - **单次存档 (`saveNNN.dat` / `save_XX.json`)**：仅保存当前剧本 `callStack`、位置、局部变量 `memorylist`、局部 `flags`（含 `NVL_in_ADV`、`LTextFade`）、当前场景与 BGM（及原版 Voice/`$audioTracking`）。
   - **全局设置 (`global.dat` / `global.json`)**：独立保存 `globalFlags`（含 `GLanguage`、`GADVMode`、`GLinemodeSp`、`GRyukishiMode`、`GMessageSpeed`、`GAutoSpeed`、`GCensor`、`GAudioSet`、`GAltBGM` 等）、已读行 `readText`、CG 标记 `cgflags`（原版 `SaveGame()` 会顺带调用 `SaveGlobals()` 落盘）。读档**不会把单个存档回滚到存档时的 `globalFlags`**。

---

## 四、可自动化的最小测试向量（11 个 JSON 测试向量）

说明：下列向量均基于公开源码可证状态转移构造；凡涉特定章节真实字体排版高度、不可见渲染中间帧或未公开音频文件存在性，均填 `null` 并附最小实机验证法。

```json
[
  {
    "id": "TV-01",
    "name": "连续拼句（Continue -> WaitForInput -> Normal）",
    "initial_flags": { "GLanguage": 1, "GADVMode": 1, "LTextFade": 1, "MessageBoxVisible": true, "IsSkipping": false, "IsAuto": false },
    "instructions": [
      "0: OutputLine(NULL, \"A\", NULL, \"Hello.\", 1)",
      "1: OutputLine(NULL, \"B\", NULL, \" Wait\", 2)",
      "2: OutputLine(NULL, \"C\", NULL, \" End\", 0)",
      "3: OutputLine(NULL, \"D\", NULL, \"Next\", 0)"
    ],
    "steps": [
      "exec 0 (Continue)",
      "wait 2 frames (ActionRunner), exec 1 (WaitForInput)",
      "finish typing + click (clear WaitForInput)",
      "wait 2 frames, exec 2 (Normal)",
      "finish typing + click (clear WaitForInput)"
    ],
    "expected_screen_text": {
      "after_exec_0": "<size=+4>\\n</size>Hello.",
      "after_exec_1": "<size=+4>\\n</size>Hello. Wait",
      "after_exec_2": "<size=+4>\\n</size>Hello. Wait End",
      "after_click_exec_2": ""
    },
    "wait_reason": {
      "after_exec_0": "None (Continue 不加 WaitForText)",
      "after_exec_1": "WaitForText -> WaitForInput(onFinish=null)",
      "after_exec_2": "WaitForText -> WaitForInput(onFinish=ClearText)"
    },
    "history_count": {
      "c6b8d53": "after_exec_2: 0 (存在 last 未 Push); ClearMessage 后: 1",
      "16f8aac": "after_exec_2: 1 (Normal 立即 PushHistory)",
      "vn_player_ba5c177": "after_exec_1: 1; after_exec_2: 2 (模式2与0各推一次)"
    },
    "voice_request": null,
    "next_pc_or_label": "Line 3 (after_click_exec_2)"
  },
  {
    "id": "TV-02",
    "name": "空名 NULL 与空正文处理（含 NameFormat 副作用）",
    "initial_flags": { "GLanguage": 1, "GADVMode": 1, "NameFormat": "<size=+4>{0}\n</size>", "MessageBoxVisible": true, "IsSkipping": false },
    "instructions": [
      "0: OutputLine(NULL, \"\", NULL, \"\", 0)",
      "1: OutputLine(\"\", \"\", \"\", \"Body\", 0)"
    ],
    "steps": [
      "exec 0",
      "finish typing + click"
    ],
    "expected_screen_text": {
      "higurashi_assembly_after_0": "<size=+4>\n</size>",
      "vn_player_ba5c177_after_0": ""
    },
    "wait_reason": "WaitForInput(onFinish=ClearText)（注意：即使正文为空，NameFormat 的 16 个字符让 displayimmediate=16，不加有效打字时长或 textTimeRemaining=0）",
    "history_count": {
      "c6b8d53_after_0": 0,
      "16f8aac_after_0": 1,
      "vn_player_ba5c177_after_0": 0
    },
    "voice_request": null,
    "next_pc_or_label": "Line 1 (after click)"
  },
  {
    "id": "TV-03",
    "name": "纯换行与反斜杠 n 切历史",
    "initial_flags": { "GLanguage": 1, "GADVMode": 0, "NameFormat": "", "MessageBoxVisible": true },
    "instructions": [
      "0: OutputLine(NULL, \"L1\", NULL, \"L1\", 2)",
      "1: OutputLine(NULL, \"\\\\n\", NULL, \"\\n\", 2)"
    ],
    "steps": [
      "exec 0 -> finish + click",
      "exec 1"
    ],
    "expected_screen_text": {
      "higurashi_assembly_after_1": "L1\n",
      "note": "higurashi-assembly 对 textEn 未做 .Replace('\\\\n','\\n')；若脚本传真 '\\n' 则 RegisterLine 触发 StartsWith('\\n') 推入 L1 到 lines 并因空串 return"
    },
    "wait_reason": "WaitForText -> WaitForInput(onFinish=null)",
    "history_count": {
      "after_exec_0": 0,
      "after_exec_1_if_textEn_starts_with_newline": 1
    },
    "voice_request": null,
    "next_pc_or_label": "Line 1 (WaitForInput)"
  },
  {
    "id": "TV-04",
    "name": "ClearMessage 清屏 + DisableWindow + WaitForInput",
    "initial_flags": { "GLanguage": 1, "GADVMode": 1, "MessageBoxVisible": true, "IsSkipping": false },
    "instructions": [
      "0: OutputLine(\"Rena\", \"A\", \"Rena\", \"Hello\", 2)",
      "1: ClearMessage()",
      "2: DisableWindow()",
      "3: WaitForInput()",
      "4: OutputLine(NULL, \"B\", NULL, \"After\", 0)"
    ],
    "steps": [
      "exec 0 -> finish + click",
      "exec 1 (ClearMessage)",
      "exec 2 (DisableWindow)",
      "wait 0.5s (WaitForScene)",
      "exec 3 (WaitForInput)",
      "click",
      "exec 4 (OutputLine)"
    ],
    "expected_screen_text": {
      "after_1": "",
      "during_4_first_0_2s": "文本框正在 FadeIn(0.2f)，MessageBoxVisible=true 但 CreateText 尚未执行（屏幕暂空）",
      "after_4_fadeIn_0_2s_next_frame": "<size=+4>\\n</size>After"
    },
    "wait_reason": {
      "after_2": "WaitForScene (0.5s)",
      "after_3": "WaitForInput (onFinish=null)",
      "after_4_start": "WaitForMove (0.2s FadeIn)"
    },
    "history_count": {
      "after_1": 1,
      "after_4": "c6b8d53: 1 (last='After') / 16f8aac: 2"
    },
    "voice_request": null,
    "next_pc_or_label": "Line 4 after click at Line 3"
  },
  {
    "id": "TV-05",
    "name": "同一语音跨多段 Continue 事件（正常与 IsAuto）",
    "initial_flags": { "GLanguage": 1, "GADVMode": 1, "IsAuto": true, "IsSkipping": false, "MessageBoxVisible": true },
    "instructions": [
      "0: ModPlayVoiceLS(0, 1, \"ps3/v100\", 128, TRUE)",
      "1: OutputLine(\"Rena\", \"Part1\", \"Rena\", \"Part1\", 1)",
      "2: OutputLine(NULL, \"Part2\", NULL, \"Part2\", 0)"
    ],
    "steps": [
      "exec 0 (voice starts playing, duration > typing)",
      "exec 1 (Continue)",
      "exec 2 (Normal)"
    ],
    "expected_screen_text": {
      "after_exec_2": "<size=+4>Rena\n</size>Part1Part2"
    },
    "wait_reason": {
      "after_exec_1": "TextController.Update() 因 lastMode==Continue 清除 WaitForVoice；MODLineContinueDetect=true",
      "after_exec_2": "WaitForText + WaitForAuto + WaitForVoice (剩余语音时长)"
    },
    "history_count": {
      "c6b8d53": "0 (待下页 ClearMessage 推入，且该 HistoryLine.VoiceFiles 含 [ps3/v100.ogg])",
      "16f8aac": "1 (VoiceFiles 含 [ps3/v100.ogg])"
    },
    "voice_request": {
      "channel": 0,
      "path": "voice/ps3/v100.ogg",
      "press_R_replay": "PlayVoices([[ch0: voice/ps3/v100.ogg]])"
    },
    "next_pc_or_label": "Wait until WaitForText, WaitForAuto, WaitForVoice all complete"
  },
  {
    "id": "TV-06",
    "name": "ADV 中切换临时 NVL（ModEnable/DisableNVLModeInADVMode）",
    "initial_flags": { "GADVMode": 1, "GLinemodeSp": 0, "NVL_in_ADV": 0, "MessageBoxVisible": true },
    "instructions": [
      "0: ModADVModeSettingLoad(\"<size=+4>{0}\n</size>\", -170, -300, 1150, 250, 60,30,50,30, 1, 0, 8, 30)",
      "1: ModNVLADVModeSettingLoad(\"\", -170, -10, 1240, 720, 60,30,50,30, 1, 0, 8, 34)",
      "2: ModEnableNVLModeInADVMode()",
      "3: OutputLine(\"Rena\", \"Test\", \"Rena\", \"Test\", 0)",
      "4: ModDisableNVLModeInADVMode()"
    ],
    "steps": [
      "exec 0, 1, 2, 3 -> click",
      "exec 4"
    ],
    "expected_screen_text": {
      "higurashi_assembly_at_3": "Test (NameFormat='' 抹掉 'Rena'，窗口底图为 windo_filter_nvladv，720高全屏框)",
      "vn_player_ba5c177_at_3": "<size=+4>Rena\n</size>Test (vn-player 未切换布局，仍用 g.adv_)"
    },
    "wait_reason": "at 3: WaitForText -> WaitForInput(ClearText)",
    "history_count": {
      "c6b8d53_at_3": "0 (但 HistoryLine.TextEnglish 含 'RenaTest'，因 TextHistory 不用 TextController.NameFormat)",
      "16f8aac_at_3": 1
    },
    "voice_request": null,
    "next_pc_or_label": "Line 4 after click at Line 3 (GLinemodeSp 恢复 0，NameFormat 恢复 <size=+4>{0}\\n</size>)"
  },
  {
    "id": "TV-07",
    "name": "子调用 B 中存读档（LineNum=23）再返回父脚本 A",
    "initial_flags": { "GLanguage": 1, "GADVMode": 1, "CanSave": true, "MessageBoxVisible": true },
    "instructions": [
      "A@10: CallScript(\"B\")",
      "A@11: OutputLine(NULL, \"BackA\", NULL, \"BackA\", 0)",
      "B@20: ModPlayVoiceLS(0, 1, \"v1\", 128, TRUE)",
      "B@21: OutputLine(NULL, \"C\", NULL, \"C\", 2)",
      "B@22: ModPlayVoiceLS(0, 1, \"v2\", 128, TRUE)",
      "B@23: OutputLine(NULL, \"D\", NULL, \"D\", 0)",
      "B@24: Return"
    ],
    "steps": [
      "run to B@23 WaitForInput -> SaveGame(1)",
      "advance to A@11",
      "LoadGame(1)",
      "wait 1 frame -> finish typing -> click"
    ],
    "expected_screen_text": {
      "higurashi_assembly_immediately_after_load_next_frame": "TypeTextImmediately('C') + 重跑 B@23 打字 'D' -> '<size=+4>\\n</size>CD'",
      "vn_player_ba5c177_immediately_after_load_next_frame": "重跑页首 B@21 -> 'C' (需多点一次才到 B@22/23)",
      "after_return_A_11": "<size=+4>\\n</size>BackA"
    },
    "wait_reason": "LoadGame 瞬间 WaitList=空 -> 次帧执行 B@23 后进入 WaitForText -> WaitForInput",
    "history_count": {
      "higurashi_assembly_after_load_and_B23": "0 (LoadGame 调用 ClearHistory 清空历史，B@23 暂存 last，C 已丢失)",
      "vn_player_ba5c177_after_load_and_B21": "不清空旧历史；并在 B@21 再推一条"
    },
    "voice_request": {
      "higurashi_assembly_on_LoadGame": "DeSerializeCurrentAudio 从头重播 voice/v2.ogg（无口型）",
      "vn_player_ba5c177_on_LoadGame": "不重播语音；点击 B@21 后重跑 B@22 才播 v2"
    },
    "next_pc_or_label": "B@23 (after LoadGame) -> click -> B@24 (Return) -> A@11"
  },
  {
    "id": "TV-08",
    "name": "打字中首击：Normal vs ContinueAfterTyping",
    "initial_flags": { "GLanguage": 1, "GADVMode": 1, "TextSpeed": 50, "LTextFade": 1, "MessageBoxVisible": true, "IsSkipping": false },
    "instructions": [
      "CaseA@0: OutputLine(NULL, \"LongText\", NULL, \"LongText\", 0)",
      "CaseA@1: OutputLine(NULL, \"Next\", NULL, \"Next\", 0)",
      "CaseB@0: OutputLine(NULL, \"LongText\", NULL, \"LongText\", 3)",
      "CaseB@1: OutputLine(NULL, \"Next\", NULL, \"Next\", 0)"
    ],
    "steps": [
      "CaseA: exec 0 -> 1帧后(打字未完) click #1 -> click #2",
      "CaseB: exec 0 -> 1帧后(打字未完) click #1"
    ],
    "expected_screen_text": {
      "CaseA_after_click_1": "<size=+4>\\n</size>LongText (全显但不清屏，不执行 CaseA@1)",
      "CaseA_after_click_2": "清屏并执行 CaseA@1",
      "CaseB_after_click_1": "<size=+4>\\n</size>LongText 后立即执行 CaseB@1 追加 'Next'"
    },
    "wait_reason": {
      "CaseA_after_click_1": "WaitForText 被 ClearTextWait 移除，仍余 WaitForInput",
      "CaseB_after_click_1": "WaitForText 被移除，无 WaitForInput，等待链清空"
    },
    "history_count": null,
    "voice_request": null,
    "next_pc_or_label": {
      "CaseA_after_click_1": "仍停在 CaseA@0 等待点击",
      "CaseB_after_click_1": "CaseB@1"
    },
    "missing_proof_verification": "history_count 取决于版本（c6b8d53 为 0，16f8aac 为 1）及 TMP 帧时间；实机可在 TextSpeed=50 下于首帧后点鼠标左键观察光标（Carret）是否出现及文本是否立即推进验证"
  },
  {
    "id": "TV-09",
    "name": "自动模式（IsAuto）与快进模式（IsSkipping）推进差异",
    "initial_flags": { "GLanguage": 1, "GADVMode": 1, "MessageBoxVisible": true },
    "instructions": [
      "0: OutputLine(NULL, \"A\", NULL, \"Auto1\", 0)",
      "1: OutputLine(NULL, \"B\", NULL, \"Auto2\", 0)"
    ],
    "steps": [
      "SubTest1 (IsAuto=true, IsSkipping=false): exec 0 -> 等待 WaitForText + WaitForAuto 到期",
      "SubTest2 (IsSkipping=true): exec 0"
    ],
    "expected_screen_text": {
      "SubTest1": "WaitForInput 被 HasExistingWaits 移除不调 ClearText；WaitForAuto 到期后执行 1 覆盖 charList 为 '<size=+4>\\n</size>Auto2'",
      "SubTest2": "CreateText 无 WaitForText；WaitForInput 在下帧 ClearAllWaits 触发 ClearText 后直接执行 1"
    },
    "wait_reason": {
      "SubTest1": "WaitForText + WaitForAuto (无 WaitForInput 阻塞)",
      "SubTest2": "跳过延迟 skipWait (0.1s 若 SkipModeDelay=true) -> ClearAllWaits"
    },
    "history_count": {
      "SubTest1_after_0": "c6b8d53: 0 (last='Auto1' 在 exec 1 时被覆盖，有丢失风险！) / 16f8aac: 1",
      "SubTest2_after_0": "c6b8d53: 0 / 16f8aac: 1"
    },
    "voice_request": null,
    "next_pc_or_label": "Line 1"
  },
  {
    "id": "TV-10",
    "name": "日文模式下 English 文本槽尾随空格 & L 键切换语言",
    "initial_flags": { "GLanguage": 0, "UseEnglishText": false, "GADVMode": 0, "NameFormat": "", "MessageBoxVisible": true },
    "instructions": [
      "0: OutputLine(NULL, \"一。\", NULL, \"Hello.\", 2)",
      "1: OutputLine(NULL, \"二\", NULL, \"World\", 0)"
    ],
    "steps": [
      "exec 0 -> finish + click",
      "exec 1 -> finish",
      "按 L 键触发 SwapLanguages()"
    ],
    "expected_screen_text": {
      "before_L_key": "一。二",
      "higurashi_assembly_after_L_key": "Hello.World ",
      "vn_player_ba5c177_after_L_key": "Hello. World"
    },
    "wait_reason": "WaitForInput (Line 1)",
    "history_count": null,
    "voice_request": null,
    "next_pc_or_label": "Line 1 (WaitForInput)",
    "missing_proof_verification": "TextController.cs L458-460 在 !UseEnglishText 时把 ' ' 加在第二句 text 末尾（'World '）而非开头；实机在日文模式跑两句后按 L 键切至英文并查看行尾光标位置即可验证"
  },
  {
    "id": "TV-11",
    "name": "禁存档 SetValidityOfSaving(FALSE) 期间过页与读档",
    "initial_flags": { "GLanguage": 1, "GADVMode": 1, "CanSave": true, "MessageBoxVisible": true },
    "instructions": [
      "0: OutputLine(NULL, \"Safe\", NULL, \"Safe\", 0)",
      "1: SetValidityOfSaving(FALSE)",
      "2: OutputLine(NULL, \"Unsafe\", NULL, \"Unsafe\", 0)"
    ],
    "steps": [
      "exec 0 -> finish + click",
      "exec 1 -> exec 2",
      "尝试按 F5 快存 / 打开菜单保存"
    ],
    "expected_screen_text": {
      "at_2": "<size=+4>\\n</size>Unsafe",
      "if_forced_save_not_possible": "F5 与 SaveLoadManager.CanSave() 均禁止写入；且 snapshotData 仍保留 Line 0 ('Safe') 未被 Line 2 覆盖"
    },
    "wait_reason": "WaitForInput (Line 2)",
    "history_count": {
      "c6b8d53_at_2": 0,
      "16f8aac_at_2": 2
    },
    "voice_request": null,
    "next_pc_or_label": "Line 2 (WaitForInput)"
  }
]
```

---

## 五、按影响排序的 5 个运行时差异（`07th-mod/higurashi-assembly` vs `vn-player/ba5c177`）及最小修复建议

### 1. 临时 NVL 开关 `ModEnableNVLModeInADVMode` / `ModDisableNVLModeInADVMode` 在 `vn-player` 中完全不切换窗口布局【高影响】
- **现象与源码依据**：
  - `higurashi-assembly`（[`MODActions.cs` L291-L316](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/MOD.Scripts.UI/MODActions.cs#L291-L316)）在 `GADVMode == 1` 时立刻将布局从底栏切换为全屏 `NVLADVModeSettingStore` 并改 `NameFormat = ""`、设 `GLinemodeSp = 2`（以及读档同步 [`BurikoScriptSystem.cs` L463-L470](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.Buriko/BurikoScriptSystem.cs#L463-L470)）。
  - `vn-player`（[`commands.cpp` L90-L91](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/commands.cpp#L90-L91)、[`game.h` L93](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/game.h#L93)）仅置 `NVL_in_ADV = 1/0`，`windowLayout()` 只看 `advMode()`，导致长段 NVL 独白溢出 250px 高的 ADV 窄框。
- **最小修复建议**：`windowLayout()` 改为 `advMode() ? (flags.getLocal("NVL_in_ADV") == 1 ? nvlInAdv_ : adv_) : nvl_`，并在 `ModEnable/DisableNVLModeInADVMode` 同步 `GLinemodeSp`（`2` / `0`）。

### 2. 多句拼页存读档语义不同：页尾快照 + 重播语音 vs 页首回退 + 丢弃语音【高影响】
- **现象与源码依据**：
  - `higurashi-assembly` 每条 `OutputLine` 末尾都拍快照，存当前 `LineNum`、`prevText`、`prevAppendState` 及 `currentAudio[Voice]`，读档清历史并从当前句起接续重播语音。
  - `vn-player`（[`commands.cpp` L39](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/commands.cpp#L39)、[`save.cpp` L112-L120, L206-L209](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/save.cpp#L206-L209)）仅在页首（`jp/en` 均空）拍快照且不存 `Voice`，读档回退到本页第一句且不重播当前句前播放的语音。
- **最小修复建议**：在兼容运行时中，对每一条 `OutputLine` 更新快照（带 `prevJp/prevEn` 与 `prevAppendState`），并在存档 JSON 中增加 `voice` 槽位以在读档后恢复（或显式标注回退至页首重跑语音命令的策略）。

### 3. `OutputLine` / `OutputLineAll` 的 `NameFormat` 空名处理与双语 `\\n` 转义差异【中影响】
- **现象与源码依据**：
  - `higurashi-assembly` 在 `SetText` 对 `NULL`/`""` 说话人仍套用 `NameFormat`（产生空行），且仅对日文槽做 `.Replace("\\n", "\n")`；而 `vn-player`（[`text.cpp` L51-L69](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/text.cpp#L51-L69)）对空名直接返回 `""` 且对双语槽均做 `unescape`。
- **最小修复建议**：兼容运行时建议保留 `vn-player` 对空名跳过 `NameFormat` 及双语转义 `\n` 的合理清洗行为（但在需要 1:1 复刻原版行距测算时需注意 ADV 旁白首行差一空行）。

### 4. 英文文本槽标点自动插空格逻辑差异（影响英文模式/中文填英文槽）【中影响】
- **现象与源码依据**：
  - `higurashi-assembly`（[`TextController.cs` L458-L465](https://github.com/07th-mod/higurashi-assembly/blob/c6b8d537f89130bc606691b09d8792167d628ce2/Assets.Scripts.Core.TextWindow/TextController.cs#L458-L465)）仅在日文模式下对后台英文槽末尾加空格（含 `> 'a' && < 'Z'` 死条件），英文模式不插空格。
  - `vn-player`（[`text.cpp` L71-L75](https://github.com/abdurrahmakar-png/vn-player/blob/ba5c17739db8b214656ed99c994a7b9dc7cb7d79/engines/mg/src/text.cpp#L71-L75)）在任何语言模式下都强制在 `addEn` 开头加 `" "`。
- **最小修复建议**：仅当 `en` 末字符与 `addEn` 首字符均为 ASCII 拉丁字母/半角标点时才插空格，防止非英文文本写入英文槽后被强插空格。

### 5. `TextHistory` 推入与读档清理策略差异（含 `c6b8d53` vs `16f8aac` 差异）【中低影响】
- **现象与源码依据**：
  - `16f8aac` 与 `vn-player` 在 `Normal (0)` 时立即推入历史（`vn-player` 在 `2` 也立即推入），而 `c6b8d53` 将 `OutputLine(..., 0)` 留在 `last` 直到 `ClearMessage()`（导致在 `IsAuto` 自动推进或未调 `ClearMessage` 直接接下一句 `OutputLine` 时可能被覆盖）。
  - 读档时 `higurashi-assembly` 调 `ClearHistory()` 清空历史，而 `vn-player` 保留读档前历史且 `text.clear()` 可能把读档前残余 `pending` 推入历史。
- **最小修复建议**：兼容运行时应在 `Line_Normal (0)` 执行完或 `ClearMessage()` 时统一落盘入历史（避免 `IsAuto` 吞掉上一句历史），并在 `load()` 时先丢弃读档前未入历史的 `pending` 残片再按设计决定是否保留历史。
