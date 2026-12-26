# P1 上游 MG 命令语义清单

- 审计日期：2026-12-13。
- 对象：`higu-runtime/upstream/vn-player/engines/mg/src`，固定 VN Player v0.4.1；工作区基线记录的上游提交为 `ba5c17739db8b214656ed99c994a7b9dc7cb7d79`（见 `P1-host.md`）。
- 覆盖：MGSC `mgOpcodes()` 的每个大小写保持的标准命令名；CSV 每个命令独立一行，未将别名折叠，以便按实际操作频次关联。
- 方法：静态比对 `mgfile.cpp` 操作码/参数数、`commands.cpp` 处理器及空处理器、`game.cpp` 未识别分派；另沿调用检查 `scene.cpp`、`renderer.cpp`、`menus.cpp`、`text.cpp` 等同目录实现。没有执行上游代码或游戏数据，也没有进行 Android/实机 UI 逐命令回归。
- CSV 为 UTF-8 with BOM，表头固定为 `name,status,evidence,gap`。源码行号针对上述固定版。

## 状态统计

| 状态 | 数量 |
|---|---:|
| 已实现 | 72 |
| 部分 | 29 |
| 空操作 | 47 |
| 未识别 | 0 |
| 无需处理 | 0 |

状态定义：**已实现**=源码存在有意义的执行路径，静态未见明显缺口；**部分**=只覆盖子集、近似实现、宿主 UI 替代或存在参数/消费缺口；**空操作**=明确注册但无效果；**未识别**=MGSC 可解码但无运行时处理器，分派后告警并忽略；**无需处理**=本次目录中没有可证实应归入该类的操作码。所有“已实现”均非运行验收结论。

## 别名

| 标准命令名 | 实际共用处理器 |
|---|---|
| `FadeAllBustshots2` | `FadeAllBustshots` |
| `FadeAllBustshots3` | `FadeAllBustshots` |
| `StartShakingOfSprite` | `StartShakingOfBustshot` |

另外，CSV 的 `evidence` 会标出语义相同但分别编写的处理器（例如本地标志 getter/setter 与 Mod BGM 命令），不把它们误称为直接函数指针别名。

## 缺口摘要

### 部分（29）

- `SetValidityOfSkipping`：处理器只写入 skipEnabled；上游 src 内没有跳过状态的完整输入/执行链，实际可用性取决于宿主是否遵守该标志。
- `SetSpeedOfMessage`：百分比计算使用整数除法，50*(value/100) 将常见 0..100 输入压缩成 0 或 50，且只有首参数启用时生效；消息速度细粒度控制受限。
- `Select`：选项执行路径可用；宿主使用自绘列表，屏幕尺寸、过长选项与原版呈现差异未覆盖。
- `StartShakingOfBustshot`：参数驱动的是 Scene 唯一的全局 shake 状态，并非只摇指定立绘；其他对象可能同步抖动。
- `TerminateShakingOfBustshot`：调用 Scene::stopShake() 停止唯一的全局 shake，不区分目标立绘。
- `StartShakingOfSprite`：别名到 StartShakingOfBustshot，共用单一全局 shake 状态；效果不是仅限指定精灵。
- `TerminateShakingOfSprite`：调用 Scene::stopShake() 停止唯一的全局 shake，不区分目标精灵。
- `DrawBGWithMask`：只触碰贴图并调用 drawBg；未把遮罩传给场景状态，背景遮罩过渡不会显示。
- `DrawSceneWithMask`：遮罩转换可用，但 fuzz 固定为 0.45，脚本不能为该命令指定原版差异化阈值。
- `FadeSceneWithMask`：使用场景转换遮罩；转换 fuzz 固定为 0.45，无法从脚本参数指定。
- `DrawSprite`：虽可绘制并设置透明度/层级，但忽略 mask、角度、移动原点和 shader/style 参数；alpha=0 还被改成 1，部分脚本效果不一致。
- `MoveSprite`：alpha 仅在参数大于 0 时写入；无法通过此命令把已有精灵明确移动到完全透明。
- `SetValidityOfInterface`：处理器只写入 interfaceEnabled；本目录中未找到相应界面输入门控，宿主菜单是否遵守需另行核验。
- `ShowTips`：已实现可见性筛选、分页与进入 tip 脚本；展示由宿主自绘，且无证据覆盖原版全部提示解锁/成就联动。
- `ShowChapterScreen`：章节结束和 Tips 返回流程已接通；宿主仅自绘章节标题、Continue/Tips，原版章节界面细节未覆盖。
- `ShowExtras`：只提供 All tips/Back 的自绘入口；原版额外内容/画廊等功能没有覆盖。
- `ShowChapterPreview`：流程请求和返回值已接通，但界面由宿主自绘为 Play/Back 两个按钮，不是原版 Unity 章节预览画面。
- `TitleScreen`：命令可请求标题 UI，但显示的是 VN Player 自绘菜单而非原版 Unity 标题界面；视觉、选项与原版一致性未由该命令保证。
- `LanguagePrompt`：语言请求及全局标志已接通；画面由宿主自绘，未复刻原版提示布局。
- `SetGUIPosition`：操作码有两个参数，处理器只读取第 0 个作为横向偏移；第 1 个参数未消费，纵向/附加位置语义不可见。
- `ModEnableNVLModeInADVMode`：只设置 NVL_in_ADV 局部标志；本目录没有将其连接到窗口布局选择。
- `ModDisableNVLModeInADVMode`：只清除 NVL_in_ADV 局部标志；本目录没有将其连接到窗口布局选择。
- `ModADVModeSettingLoad`：窗口几何、行距和字号可用；fontId 与 charSpacing 被存入字段但渲染排版未读取，字体选择/字距设置无效。
- `ModNVLModeSettingLoad`：窗口几何、行距和字号可用；fontId 与 charSpacing 被存入字段但渲染排版未读取，字体选择/字距设置无效。
- `ModNVLADVModeSettingLoad`：设置保存到 nvlInAdv_，但 windowLayout() 只在 adv_ 与 nvl_ 间选择；ADV 中 NVL 布局设置未接入渲染。
- `ModPlayBGM`：复用 PlayBGM 行为，仅读取槽位、名称、音量和淡入时长；该操作码第 5 个参数未消费。
- `ModFadeOutBGM`：复用 FadeOutBGM 行为，只读取前三个参数；该操作码第 4 个参数未消费。
- `ModAddBGMset`：只把第 3 个参数追加到 BGM 目录集合；前两个参数不参与路径选择。
- `ModAddSEset`：只把第 3 个参数追加到 SE 目录集合；前两个参数不参与路径选择。

### 空操作（47）

`SetValidityOfUserEffectSpeed`, `SetFontOfMessage`, `SpringText`, `SetStyleOfMessageSwinging`, `PreloadBitmap`, `StartShakingOfWindow`, `TerminateShakingOfWindow`, `ExecutePlannedControl`, `MoveSpriteEx`, `ControlMotionOfSprite`, `GetPositionOfSprite`, `EnableHorizontalGradation`, `DisableGradation`, `EnlargeScreen`, `DisableEffector`, `EnableBlur`, `DisableBlur`, `SetValidityOfFilmToFace`, `EnableJumpingOfReturnIcon`, `SetValidityOfWindowDisablingWhenGraphicsControl`, `PlaceViewTip`, `PlaceViewTip2`, `DrawStandgraphic`, `DrawBustFace`, `PlusStandgraphic1`, `PlusStandgraphic2`, `PlusStandgraphic3`, `BlurOffOn`, `OpenGallery`, `HideGallery`, `RevealGallery`, `CloseGallery`, `SetSkipAll`, `SetValidityOfTextFade`, `Break`, `GetAchievement`, `CheckTipsAchievements`, `SetFontId`, `SetCharSpacing`, `ModPlayMovie`, `ModSetConfigFontSize`, `ModSetChapterJumpFontSize`, `ModSetMainFontOutlineWidth`, `ModRyukishiModeSettingLoad`, `ModRyukishiSetGuiPosition`, `ModAddAudioset`, `ModGenericCall`

### 未识别（0）

无。

## 结论与边界

优先关注 CSV 标为“部分”的遮罩背景、精灵角度/样式/透明参数、目标级震动、ADV/NVL 布局字段消费，以及原版 UI 被宿主自绘 UI 替代等体验差异。空操作与未识别命令需要结合目标章节真实脚本的频次进一步排序；本清单没有导入或扫描游戏数据，因此不推断其出现频率。
