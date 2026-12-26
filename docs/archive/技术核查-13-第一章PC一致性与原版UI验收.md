# 技术核查-13：鬼隐篇第一章 PC 一致性、UI 资源与截图验收规格

- **文档定位**：鬼隐篇（第一章）Android 运行时对齐 PC 原版体验的可截图、可测量、可回归验收规格与 Go/No-Go 门禁。
- **基线范围**：当前已核验的第一章调试包 `org.higurashi.aplus.lab`（`versionCode 2` / `0.2.0-p22`，`arm64-v8a`，API 26–35，SHA-256 `826c70d7b30ef6dff5db45e3b36bb74adb69a9d55c23b2f313c9b16353c2df5f`，输入数据标识 `334a56418617e4da9ebbe2306c8d6ef4df784a737e8ff79c747be4b36a91d188`）。
- **边界声明**：只读核查，未修改任何代码，未联网，未访问用户 PC 游戏目录、私有数据、媒体、DLL、存档、密钥、`local/`、`downloads/`、`work/`、`output/`、`higurashi-repo/` 或 `.apk`。全文**不包含剧情台词与私有媒体文件路径**（仅保留脚本名、块名、指令名、PC/偏移、等待关系、提示词指定的固定窗口皮肤资源名及公开报告已引用的 UI 固定标识）。
- **证据来源分级**：
  1. **本次直读本地工作副本与报告**：`higu-runtime/HANDOFF-寒蝉-A+运行时-P2.3-手机PC一致性目标-20261225.md`、`higu-runtime/HANDOFF-寒蝉-A+运行时-P2样片与Gemini八报告接手-20261213.md`、`higu-runtime/STATUS.md`、`higu-runtime/gemini/Gemini-13-第一章PC一致性与原版UI验收.txt`、`higu-runtime/profiles/ep01.tsv`、`higu-runtime/reports/{P22-index.md,P1-inputs.md,P1-static.md,P1-upstream.md,P1-play.json,P1-opcodes.csv,compatibility.csv,P2-slices.json,P2-build.md}`、`higu-runtime/android/java/org/higurashi/aplus/lab/{MainActivity.java,FrameControls.java,ScenePainter.java,Bridge.java,TreeData.java}`、`higu-runtime/android/jni/bridge.cpp`、`higu-runtime/runtime/mg/src/{commands.cpp,scene.h,scene.cpp,game.h,game.cpp,menus.cpp,renderer.cpp,assets.cpp,text.h,text.cpp,save.cpp,memory.cpp,mgfile.cpp,util.h,util.cpp,audio.h}`、`higu-runtime/tests/{click_wait.cpp,playback.cpp,Controls.java,text_flow.cpp,Bridge.java}`。
  2. **转引既有报告（无本地克隆源码）**：参考 A（`07th-mod/higurashi-assembly` @ `c6b8d537f89130bc606691b09d8792167d628ce2`）、参考 B（`16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7`）及固定上游 C（`vn-player` @ `ba5c17739db8b214656ed99c994a7b9dc7cb7d79`，本次未直读 `higu-runtime/upstream/vn-player/` 原文件），引用处均明确标“转引既有报告 XX”。
  3. **未核实项**：凡当前公开报告与本地源码无法证实的 Unity Prefab 像素坐标、按钮贴图名、PC `.shader` 混合公式、真机实测数据等，一律标注 `[未核实]`，绝不编造 PC/偏移或行号。

---

## 1. 第一章可见状态流程图

> **顺序勘误（重要）**：根据本次直读的 `higu-runtime/reports/P1-play.json:142-151` 与 `HANDOFF-寒蝉-A+运行时-P2样片与Gemini八报告接手-20261213.md:181`，真实第一章冷启动菜单序列是 **`LanguagePrompt (ui=7)` → `OpeningQuestion (Select, ui=6)` → `Title (ui=1)` → `ChapterPreview (ui=2)` → `OP (Movie, ui=8)`**，而非“先 `Title` 后 `OpeningQuestion`”。下图标注了脚本名、块名、`UiRequest::Kind` 整数码（`game.h:35`）与已验证偏移。

```mermaid
flowchart TD
    ColdStart["冷启动 (Android 主入口 / 授权校验 82 MG)"] --> Init["init.mg / main (注册窗体布局、artset、BGM/SE 预设)"]
    Init --> FlowMain["flow.mg / main -> BrandLogo"]
    FlowMain --> Lang["LanguagePrompt (ui=7, flow.mg/BrandLogo off=183)"]
    Lang -->|"GLanguage=1 (YCX 中文在 English 槽)"| OpeningQ["OpeningQuestion (Select, ui=6, &opening.mg/OpeningQuestion off=461)"]
    OpeningQ -->|"选择默认项 (SelectResult=0)"| Title["Title (ui=1, flow.mg/Title off=1093)"]

    Title -->|"0-Start (LOCALWORK_NO_RESULT=0)"| Preview["ChapterPreview (ui=2, flow.mg/ChapterPreview off=5765)"]
    Title -->|"1-Load (读取存档)"| SaveLoad["SaveLoad 读档界面 (成功则强退 Title)"]
    Title -->|"2-Config (设置)"| Config["PC 原版设置界面 (Config)"]
    Title -->|"3-CGGallery (任意章进度>0 可见)"| ViewTipsDisp["flow.mg/ViewTipsDisplay (Tips/Extras)"]
    Title -->|"4-Exit"| Exit["退出 / 返回宿主数据页"]

    Preview -->|"Cancel/Back (result=0)"| Title
    Preview -->|"StartButton (result=1)"| OP["OP 视频 (&opening.mg/OpeningLaunch, ui=8, off=696 与 813)"]

    OP -->|"自然结束 / 单指跳过 / 错误 / 10s 超时"| OnikOp["onik_op.mg / main (片头演职/过渡)"]
    OnikOp --> Onik000["onik_000.mg / main (首清屏 off=206, 首正文 off=277, 首语音 off=10728)"]
    Onik000 --> FirstPan["第一处长运镜 (onik_000, wait=4 Wait::Actions, next pc=353, 约 10s 四层 MoveBustshot)"]
    FirstPan -->|"自然到期 / 点击 / 快进"| Days1to3["onik_001 .. onik_003 (前三日正文, 含 ShakeScreen/DrawFilm/FadeFilm)"]
    Days1to3 --> ChapterEnd["ChapterScreen (ui=3, flow.mg/ViewTipsDisplay, 章节结束)"]
    ChapterEnd -->|"NewTips (TipsMode=4)"| Tips["Tips 列表 (ui=4, ViewTips) 与阅读 (CanSave=false)"]
    Tips -->|"ExitButton (CanSave=true)"| ChapterEnd
    ChapterEnd -->|"Continue (LOCALWORK_NO_RESULT=0)"| Day4["第四日 onik_004.mg (GCensor 分支 off=26330; 样片停点 pc=12)"]
    Day4 --> MainRest["onik_005 .. onik_015_03 (主线终局 -> GFlag_GameClear=1)"]
    MainRest -->|"回流"| Title

    Onik000 -.->|"两指同步点 (PC 右键)"| RightClick["关闭对话框 / 隐藏窗口"]
    Onik000 -.->|"上滑/下滑 (PC 滚轮)"| History["历史对话界面 (可滚动, 拟补语音重播策略)"]
    Onik000 -.->|"点击右下角原版菜单"| GameMenu["PC 右下角游戏菜单 (存档/读档/设置/历史/快进/自动)"]
    Onik000 -.->|"三指按住 (PC Ctrl)"| ForceSkip["强制快进 (穿透未读, 松指即停)"]
    Onik000 -.->|"角落安卓菜单键"| HostMenu["宿主系统级菜单 (数据页/诊断/授权/恢复声音)"]
```

- **已验证的关键锚点**：
  - `init.mg / main`（`P1-opcodes.csv`）：`ModADVModeSettingLoad` 偏移 `2398`、`ModNVLModeSettingLoad` 偏移 `2504`、`ModNVLADVModeSettingLoad` 偏移 `2589`、`SetScreenAspect` 偏移 `2674`、`SetGuiPosition` 偏移 `2693`、`ModAddArtset` 偏移 `2747`、`ModAddBGMset` 偏移 `2903`、`ModAddSEset` 偏移 `3172`、`ModAddAudioset` 偏移 `3266`。
  - `flow.mg`：`LanguagePrompt` `BrandLogo` 偏移 `183`；`DrawSceneWithMask` 首次偏移 `341`（`BrandLogo`）；`TitleScreen` 偏移 `1093`（`Title`）；`ChapterPreview` 偏移 `5765`（`ChapterPreview`）；`ViewExtras` `1606`、`ViewChapterScreen` `1666`、`ViewTips` `1726`（均在 `ViewTipsDisplay`）。
  - `&opening.mg`：`Select` `OpeningQuestion` 偏移 `461`；`DisableWindow` 偏移 `623`；`ModPlayMovie` `OpeningLaunch` 首次操作偏移 `696`（`HANDOFF-P2.2:120` 记两个 MP4 请求起点偏移为 `694` 与 `813`，`694 + 2 = 696` 正好吻合命令头占 2 字节）。
  - `onik_000.mg`：`first_clear` 偏移 `206`（`P1-play.json:157`）；`first_text` 偏移 `277`（`P1-play.json:153`）；`first_voice` 偏移 `10728`（`P1-play.json:158`）；`MoveBustshot` 首次出现偏移 `13936`（`P1-opcodes.csv`）；桌面 JNI 实测四层 10 秒运镜停在 `onik_000` `wait=4`（`Wait::Actions`）、下一 `pc=353`、100 帧 × 100 ms（`tests/Bridge.java:53-68`）。
  - `onik_004.mg`：第四日样片首次停顿 `idle=true`、`pc=12`（`tests/Bridge.java:81`）；`GCensor` 分支偏移 `26330`（`P1-play.json` & `HANDOFF-P2.2:182`）。
  - 通关统计（`P1-play.json`）：`level 0–1` 执行 `66,303` 条指令、`13,862` 次文本回调、`4,648` 次语音请求、`28` 个访问脚本；`level 2–5` 最高 `66,313` 条指令、`13,865` 次文本回调、`4,651` 次语音请求、合计 `35/82` 个脚本，且均观测到 `GFlag_GameClear=1` 与 11 次 `ui=3`（`ChapterScreen`）。

---

## 2. PC UI / 资源 / 布局对照表与多比例量化

### 2.1 各界面 UI 资源名、布局、字体/边距、遮罩、返回行为与音轨对照

> 说明：凡 PC Unity Prefab 内预置的按钮 PNG 文件名、精确像素坐标、字体族与按钮边距，公开仓库 C# 源码与本地文件均未包含，统一标 `[未核实]`。

| 界面 / 状态 | 资源名与使用分支 | 布局 / 坐标 / 字体 / 边距（PC vs 当前 Android 过渡） | 遮罩 / 透明度 / 过渡 | 返回行为（PC 目标 vs 当前 Android） | 音轨行为 | 证据来源 |
|---|---|---|---|---|---|---|
| **ADV 对话框** (`GADVMode=1, NVL_in_ADV=0`) | **`windo_filter_adv.png`**（`bridge.cpp:177` 查 `"windo_filter_adv"`；`GLanguage=1` 时不查 `_j.png`） | **PC 默认**（转引报告 02）：`pos=(-170,-300)`、`size=(1150,250)`、`margin=(60,30,50,30)`、`fontSize=30`、`lineSpacing=8`、`NameFormat="<size=+4>{0}\n</size>"`（基准高度 `768`）；`init.mg` 实际字面参数 `[未核实]`。<br>**Android 过渡**：`ScenePainter.java:136-146` 按 `u=h/768f` 映射，强制 `textY=max(h*0.742f, textY)`，字号夹紧 `[23,46]*u`，行距乘 `0.65f`，`marginB` **被忽略**改写死 `10*u`；缺图回退黑矩形 `0..w, h*0.727f..h`；`▼` 位于 `(w*0.954f, h*0.971f)`、`h*0.023f`。 | 整幅皮肤拉伸到视口 `(0,0,w,h)`，透明乘 `windowAlpha * (GWindowOpacity/100)`（默认 `50%`，`memory.cpp:32`）；`DisableWindow` 500ms 淡出（`commands.cpp:99-103`）。 | 正常态两指同步点应执行 PC 右键关闭对话框/菜单；当前 `MainActivity.java:407` 物理返回弹过渡菜单。 | 随当前剧情 BGM/SE/Voice；`GCutVoiceOnClick==1` 时点击停全语音（`game.cpp:295`）。 | 直读 `bridge.cpp:177-180`、`ScenePainter.java:134-189`、`memory.cpp:32`；默认几何转引 `技术核查-02` §2.3 |
| **NVL 对话框** (`GADVMode=0, GRyukishiMode=0`) | **`windo_filter.png`**（`bridge.cpp:178`） | **PC 默认**（转引报告 02）：`pos=(-170,-10)`、`size=(1240,720)`、`fontSize=34`、`NameFormat=""`（抹掉说话人名）；`init.mg` 实际参数 `[未核实]`。<br>**Android 过渡**：同 `typeset()`，缺图回退全视口矩形 `0..w, 0..h`。 | 同上；`windo_filter` 在 PC 参考 A 有持久内存缓存风险（转引报告 03），Android 按物理 URI + `visible` 引用缓存（`Bridge.java:248-266`）。 | 同 ADV。 | 同 ADV。 | 直读 `bridge.cpp:177-178`、`ScenePainter.java:164-169`；转引 `技术核查-02` §2.3、`技术核查-03` §2 |
| **临时 NVL / 龙骑士模式** (`NVL_in_ADV=1` 或 `GRyukishiMode!=0`) | **`windo_filter_nvladv.png`**（`bridge.cpp:178`） | **PC 默认**（转引报告 02）：`NVLADVMode*` 为 `pos=(-170,-10)`、`size=(1240,720)`、`fontSize=34`、`NameFormat=""`；`Ryukishi` 为 `1024×768`。注意第一章回归**不含** `ModEnableNVLModeInADVMode`（转引 `HANDOFF-P2.2:57`，仅第 3 章出现 1 次）。 | `ModEnable/DisableNVLModeInADVMode` 同步改 `GLinemodeSp` (`2`/`0`) 与布局，不清文字缓冲（`commands.cpp:89-90`、`game.h:93`）。 | 同 ADV。 | 同 ADV。 | 直读 `bridge.cpp:177-178`、`commands.cpp:89-90`、`game.h:93`；转引 `技术核查-02` §2.1 |
| **标题 / 开始画面** (`TitleScreen`, `ui=1`) | PC：`BG1`（未通关）/ `BG2`（`GFlag_GameClear!=0`）（转引报告 07）；按钮贴图名 `[未核实]`。脚本层 `flow.mg/Title` 另有 `DrawSprite`/`DrawSpriteWithFiltering`/`MoveSprite`/`FadeSprite`（`P1-opcodes.csv`）。 | **PC 结构**（转引报告 07）：`0-Start`、`1-Load`、`2-Config`、`3-CGGallery`（任意章最高进度 `>0` 才显示）、`4-Exit`；坐标/字体 `[未核实]`。<br>**Android 过渡**：`MainActivity.java:272-275,299-307` 用右对齐 `224dp` 圆角 `GradientDrawable` 卡片，仅放 3 项（`开始阅读`/`读取存档`/`返回数据页`），**缺 `Config` 与 `3-CGGallery`/附加入口**。 | **PC**：`StateTitle` 清跳过/自动、清历史；参考 B 额外 `ResetFlags()`（转引报告 07）。<br>**Android**：卡片背景 `0x18000000` 暗罩，仍透出底层 `flow.mg/Title` 场景图。 | **PC**：`4-Exit` 退出。<br>**Android**：`FrameControls.dismissOnBack(false, 1)` 允许返回宿主首页（`FrameControls.java:13-15`、`MainActivity.java:404-405`）。 | **PC**：点 `0-Start` 停全音轨并播 `wa_040.ogg`；点 `3-CGGallery` 淡出 BGM2（1000ms）（转引报告 07）。标题界面自身 BGM 资源名不在此列。 | 直读 `MainActivity.java:247-276,299-308`、`P1-opcodes.csv`；转引 `技术核查-07` §一 |
| **右下角游戏菜单**（PC `SlideBox` / 右键菜单） | 菜单底图、按钮图资源名 `[未核实]` | **PC**：游戏内右下角可呼出 `Start`/保存/读取/设置/历史/快进/自动等入口（`HANDOFF-P2.3:22`）；精确坐标/边距 `[未核实]`。<br>**Android 过渡**：`MainActivity.java:171-185,311-344` 在黑边放单个 `"≡"`（`40dp`，16:9 下直接 `View.GONE`），点开为全屏居中 13 项双列 Android 卡片，**混杂了宿主功能（返回数据页、恢复声音）与游戏菜单功能**。 | Android 使用 `0x83060409` 全屏半透遮罩 + `0xf42b2024` 渐变卡片，未复用 PC 原版菜单皮肤。 | **PC**：右键/`ESC` 开关菜单（转引报告 05）。<br>**Android**：`cancelable=true`，点背景或返回关闭并 `send(0,0)`；**违背 P2.3 要求（角落菜单只能做宿主菜单）**。 | 不停 BGM；打开菜单时清 `skip`（`MainActivity.java:196-198`）。 | 直读 `MainActivity.java:171-185,243-276,311-344`、`HANDOFF-P2.3:16-24` |
| **设置画面** (`Config`) | PC 原版 Config 贴图/滑条资源名 `[未核实]` | **PC**：独立 Config 界面，含文字速度、自动速度/翻页、窗口透明度、BGM/SE/语音音量、语言、画风等；坐标/字号 `[未核实]`。<br>**Android 过渡**：无独立界面，仅把立绘、背景、ADV/NVL、语音等级、音乐预设塞进 `menu()` 子列表；**缺音量滑条、文字速度、自动速度、窗口透明度 UI**。 | `[未核实]`（PC）；Android 为复用 `panel()` 遮罩。 | PC 返回上级（标题或阅读态）；Android 关闭子卡片即退回正文而非上级菜单。 | 切音乐预设即时淡出旧 BGM（500ms）并按新 `GAltBGMflow` 恢复（`game.cpp:489-501`；Android 尚无渐变曲线）。 | 直读 `MainActivity.java:311-344`、`bridge.cpp:115-129`、`game.cpp:489-501` |
| **存档 / 读档** (`SaveLoad`) | PC 槽位面板/缩略图资源名 `[未核实]` | **PC**：多槽分页 + 时间 + 摘要/缩略图（`menus.cpp:64-103` 上游桌面参照为每页 8 槽 × 4 页；PC 原版具体页数 `[未核实]`）。<br>**Android 过渡**：`Bridge.java:63` 与 `bridge.cpp:111-112` 硬编码**每模式仅 1 个槽 `"01"`**（`normal` / `day4`），无缩略图/时间戳/分页。 | Android 为 `choose("覆盖本模式的唯一存档？", ...)` 确认卡片。 | PC 返回标题或主菜单；Android 读档失败停留在调用处并 Toast。 | **PC**：读档恢复 BGM 与 `currentAudio[Voice]`（不触发口型，转引报告 02/04）。<br>**Android**：停全 24 槽后仅重启 BGM（`save.cpp:312-315`）。 | 直读 `Bridge.java:63`、`bridge.cpp:111-112`、`save.cpp:184-335`；转引 `技术核查-02` §3.2、`技术核查-04` §3 |
| **历史记录** (`HistoryWindow`) | PC 滚动条/语音播放图标资源名 `[未核实]` | **PC**：滚轮进入，支持条目点播语音（转引报告 04）。字体/坐标/边距 `[未核实]`。<br>**Android 过渡**：`MainActivity.java:286-290` 为纯文本 `ScrollView`，倒序拼字符串，`bridge.cpp:118-121` **仅导出 `h.en`**，无语音回放图标、无说话人独立样式。 | Android 使用 `0x83060409` 暗罩 + `panel("阅读记录", ...)`。 | Android `cancelable=true`，关闭恢复 `send(0,0)`；`onPause` 不改变脚本位置，但历史重播策略未实现。 | **PC**：点历史条目走 `PlayVoices`（无口型，转引报告 04）。<br>**Android**：无语音数据与重播功能。 | 直读 `MainActivity.java:286-290`、`bridge.cpp:118-121`；转引 `技术核查-04` §1.2/3 |
| **章节预览 / 章节结束 / Tips / 附加** (`ui=2,3,4,5`) | **Tips 图标**（转引报告 07）：参考 A 为 `tips{Id:D3}_normal` / `tips{Id:D3}na_normal`，锁定位为 `tipslocked`；预览/章节结束/Extras 按钮图名 `[未核实]`。 | **PC**：`ChapterPreview` 含开始/返回标题；`ChapterScreen` 含新 Tips/全部 Tips/存读档/继续；`Tips` 每页 8 条（转引报告 07）；`Extras` 含 `ViewTips`/`CastReview`（通关可见）/`ChapterJump`/`Continue`。<br>**Android 过渡**：`MainActivity.java:299-301` 把 `Tips`/`Extras` 简化为**仅剩 `"关闭"` 按钮**，`ChapterScreen` 仅剩 **`"继续下一日"`**，`ChapterPreview` 仅剩 `"开始"`/`"返回标题"`。 | PC Tips `0`..`2`；Android `panel()` 遮罩。 | **PC**：`ChapterPreview` 取消写 `0` 回标题，`Tips` 关闭恢复 `CanSave=true` 并回写 `TipsMode`，`Extras` 退出跳 `Title`。<br>**Android**：`FrameControls.dismissOnBack` 对 `ui=2,3,4,5` 全返回 `false`，物理返回被吞死。 | **PC**：`ViewTips` 淡出 BGM 0/1/2 (500ms) 并播 `msys14.ogg`(A) / `OMAKE2.ogg`(B)；`ChapterScreen` 用 `SaveRestoreTempAudio` 保护音轨；`Extras` 返回淡出 BGM0 (1000ms)（转引报告 07）。Android 未实现。 | 直读 `MainActivity.java:292-309`、`FrameControls.java:13-15`；转引 `技术核查-07` §一/三 |
| **选择分支** (`Select`, `ui=6`) | 选项按钮底图资源名 `[未核实]` | **PC**（转引报告 09）：`count<=8` 单列，`count>8` 双列，无双语言槽，0 起点。<br>**Android 过渡**：`MainActivity.java:294-298` 项数 `>=6` 且宽 `>540dp` 时双列，其余单列；无原版按钮图与淡入动画（PC `0.125s`，转引报告 05）。 | Android `0x83060409` 半透暗罩。 | **PC & Android 均不可取消**（`dismissOnBack(false, 6)==false`）；进选项强制停快进（`game.cpp:337-339`）。 | 不切音轨。 | 直读 `MainActivity.java:294-298`、`FrameControls.java:13-15`、`game.cpp:337-339`；转引 `技术核查-09` §1.2 |
| **片头动画** (`ModPlayMovie`, `ui=8`) | `movies/<name>.mp4`（`bridge.cpp:142` 拼接，**无 `.ogv` 回退**） | **PC**：全屏播放；Android `VideoView` 全屏居中 `FrameLayout` 纯黑底（`MainActivity.java:346-356`），无宽高比强制裁剪逻辑以外的装饰。 | 纯黑底 `Color.BLACK`，无对话窗；覆盖透明全屏点击层 `tap`。 | 点击任意处或按返回键调 `endMovie(view)`，清监听并仅投递一次 `uiDone(0)`（`MainActivity.java:355,395-400,402`）；**10s** 准备超时同样收口（`L376`）。 | `VideoView.setAudioFocusRequest(AUDIOFOCUS_NONE)`，由 `Bridge.movie()` 统一暂停槽位并申请焦点（`Bridge.java:220-224`）。 | 直读 `MainActivity.java:346-402`、`Bridge.java:220-224`、`bridge.cpp:142` |

### 2.2 四种屏幕比例的缩放、黑边、裁剪与可用区域量化表

公式依据：`FrameControls.java:66-71`、`ScenePainter.java:63-78,134-146`、`MainActivity.java:176-185`。设逻辑舞台高恒为 `480`，默认 16:9 舞台逻辑宽 `Lw = 480 × 16 / 9 ≈ 853.333`；若脚本触发 4:3 模式（`SetScreenAspect("0.75")`）则 `Lw = 640`。

| 屏幕规格（物理分辨率） | 舞台目标比例 | `scale` (`px/逻辑单位`) | 有效舞台 `[left, top, vw, vh]` (px) | 黑边分布 (px) | 裁剪行为（无溢出前提） | ADV 文本默认参数估算 (`ScenePainter.java:136-146`)* | `menuEntry` (`40dp`)* 落点 |
|---|---|---|---|---|---|---|---|
| **4:3 显示器 / 窗体** (`1280×960`) | 16:9 (`Lw=853.33`) | `1.5000` | `[0, 120, 1280, 720]` | **上下各 `120`**（Letterbox） | `ScenePainter` 以 `clipRect` 裁至 `[0,120,1280,840]`，无拉伸 | `u=0.9375`, 框 `1078.1×234.4`, `left=0.0`, `top=485.6`, `textX=56.2`, `textY=534.2`, `tw=975`, `maxH=176.4`, 字号 `28.1`, `▼=(1221.1,699.1)` | 例 `2x` (`80px`): `top=120≥80` → **上黑边 (`bar=2`)** |
| **4:3 显示器 / 窗体** (`1280×960`) | 4:3 (`Lw=640`) | `2.0000` | `[0, 0, 1280, 960]` | 无黑边 | 满屏 `640×480` 映射；若 16:9 源图且不拉伸会被左右裁切 | 按 `h=960` 计算 (`u=1.25`) | `left=0, top=0` → **隐藏 (`bar=0`)** |
| **16:9 手机** (`1920×1080`) | 16:9 (`Lw=853.33`) | `2.2500` | `[0, 0, 1920, 1080]` | **无黑边** | 全屏 `16:9` 满幅显示；`OGBackgrounds` 未开 `GStretchBackgrounds` 时按 4:3 留边/立绘夹紧 `[-320,320]`（PC 参考 A/B，`bridge.cpp:216` 仅导出了拉伸标记，未实现立绘夹紧） | `u=1.40625`, 框 `1617.2×351.6`, `left=0.0`, `top=728.4`, `textX=84.4`, `textY=801.4`, `tw=1462`, `maxH=264.6`, 字号 `42.2`, `▼=(1831.7,1048.7)` | `left=0, top=0` → **隐藏 (`bar=0`)** |
| **20:9 手机** (`2400×1080`) | 16:9 (`Lw=853.33`) | `2.2500` | `[240, 0, 1920, 1080]` | **左右各 `240`**（Pillarbox） | **严禁向左右 240px 黑边溢出**；`ScenePainter.java:65,77` 已加 `clipRect`；20:9 挖孔/圆角安全区 `[未核实]` | 与 `1920×1080` 视口内部像素完全一致（相对于 `left=240`） | 例 `3x` (`120px`): `left=240≥120` → **右黑边 (`bar=1`)**, `rightMargin=60px` |
| **4:3 平板** (`2048×1536`) | 16:9 (`Lw=853.33`) | `2.4000` | `[0, 192, 2048, 1152]` | **上下各 `192`**（Letterbox） | 有效区域居中；不得在上下黑边绘立绘/转场层 | `u=1.5000`, 框 `1725.0×375.0`, `left=0.0`, `top=777.0`, `textX=90.0`, `textY=854.8`, `tw=1560`, `maxH=282.2`, 字号 `45.0`, `▼=(1953.8,1118.6)` | 例 `2x` (`80px`): `top=192≥80` → **上黑边 (`bar=2`)**, `topMargin=56px` |
| **4:3 平板** (`2048×1536`) | 4:3 (`Lw=640`) | `3.2000` | `[0, 0, 2048, 1536]` | 无黑边 | 满屏 `4:3`；16:9 非立绘需明确裁切/拉伸规则（PC `GRyukishiMode43CGScalingMode`，转引报告 06） | 按 `h=1536` 计算 (`u=2.0`) | `left=0, top=0` → **隐藏 (`bar=0`)** |

\* 注：上表 ADV 文本框估算采用参考 A/B 默认值 `x=-170, y=-300, w=1150, h=250, margin=(60,30,50,30), fontSize=30`（转引 `技术核查-02` §2.3）；`init.mg` 的实际运行时数值当前 `[未核实]`。可见因 `ScenePainter.java:139` 对 `left` 做了 `clamp(..., 0, w-bw)`，负偏移 `-170` 实际被贴到 `left=0`。`menuBar(size)` 在 `16:9` 隐藏、在 `20:9` 放右黑边、在 `4:3 平板` 放上黑边；但按 **P2.3 硬要求**，该角落按钮仅能作为**宿主系统级菜单**，PC 原版右下角游戏菜单必须始终位于**有效舞台内**。

---

## 3. 第一章 15 个截图验收点（S01–S15）

> 容差基准说明：逻辑缩放与浮点坐标容差取 `±2 px`（参照 `技术核查-06` §4 浮点公式与 PC 整数网格 3px 差值上限）；涉及 Canvas 近似滤镜/遮罩处标注视觉趋势与像素阈值。所有截图均不得包含未核验的蓝色 `missing` 占位框。

| 编号 | 屏幕比例 / 分辨率 | 状态与脚本锚点 | 应该可见的资源（不含私有路径） | 布局 / 坐标容差 | 是否允许进入黑边 | 失败判定标准 |
|---|---|---|---|---|---|---|
| **S01** | `16:9` (`1920×1080`) | 冷启动语言选择 `LanguagePrompt` (`flow.mg/BrandLogo` off=`183`, `ui=7`) | 原版背景/品牌层 + 语言选项 UI（目标复用 PC 布局；过渡态为语言按钮） | 按钮居中偏差 `≤ 4 px`；无截断、无重叠 | 无黑边 | 直接弹出 Android 首页“第四日样片”弹窗；跳过语言阶段；出现黑屏超过 3s 或文字重叠 |
| **S02** | `16:9` (`1920×1080`) | 初始提问选择 `OpeningQuestion` (`&opening.mg/OpeningQuestion` off=`461`, `ui=6`) | 背景图 + 选择按钮列表（0-based，不可取消） | 选项框水平居中偏差 `≤ 4 px`，文字与按钮边距 `≥ 12 px` | 无黑边 | 选项文字被截断/溢出屏幕；按返回键直接丢弃进度退出到启动器；出现 0 个选项按钮导致卡死 |
| **S03** | `20:9` (`2400×1080`) | PC 原版 `Title` 标题画面（未通关，`flow.mg/Title` off=`1093`, `ui=1`） | 未通关标题底图 `BG1` + 标题精灵层（`Title` 块 `DrawSprite`）+ 开始/读取/设置/退出入口 | 有效舞台 `[240,0,1920,1080]`，容差 `±2 px`；菜单项与 PC 右下/目标区一致 | **否**（左右各 `240 px` 必须纯黑 `#000000`，仅允许宿主系统小角标） | 使用 Android `224dp` 卡片代替原版标题；缺少“设置”入口；标题图/按钮溢出到左右黑边；未通关错误显示 `BG2` |
| **S04** | `4:3 平板` (`2048×1536`) | 通关后或解锁进度后 `Title`（`GFlag_GameClear=1`） | 通关底图 `BG2` + 开始/读取/设置/附加内容(`3-CGGallery`)/退出 | 有效舞台 `[0,192,2048,1152]`，容差 `±2 px` | **否**（上下各 `192 px` 纯黑，除可选宿主系统入口） | `3-CGGallery`/附加入口缺失；文字或按钮越过 `y=192` 或 `y=1344`；画面被强行拉伸至 4:3 |
| **S05** | `16:9` (`1920×1080`) | `ChapterPreview` 章节预览 (`flow.mg/ChapterPreview` off=`5765`, `ui=2`) | 章节预览背景、立绘层与“开始 / 返回标题”入口 | 预览元素居中/右对齐偏差 `≤ 4 px` | 无黑边 | 仍为两行简陋居中 Android 卡片；返回键无响应或直接退回启动器而非回到 `Title` |
| **S06** | `20:9` (`2400×1080`) | 片头 OP 播放中 (`&opening.mg/OpeningLaunch` off=`696`, `ui=8`) | 全屏 MP4 视频帧（无对话窗、无 `AUTO`/`▶▶` 角标） | 视频保持原始宽高比居中，容差 `±2 px` | 视视频原比例居中；黑边必须纯黑，无残留上一画面 | 出现黑屏无声且超过 10s 未收口；单指点击跳过未生效或连跳两次把后续首句也跳掉；OP 声音与 BGM 叠播 |
| **S07** | `16:9` (`1920×1080`) | `onik_000` 首次遮罩转场中点（`DrawSceneWithMask`, `t ≈ 0.5`） | 旧场景 + 新场景 + 灰度遮罩合成帧（过渡 `fuzz=0.45`） | 整屏 `[0,0,1920,1080]`，容差 `±2 px`；亮度/混合单调过渡 | 无黑边 | 瞬间硬切（无中间帧）；纯黑闪烁帧；转场结束后 `priority < 32` 的旧立绘残留在画面上 |
| **S08** | `20:9` (`2400×1080`) | `onik_000` 第一处四层 10 秒长运镜中点（`wait=4`, `pc=353`, `t=5000ms`） | 四层运动场景图层（缩放/位移中点明显异于 `t=0` 与 `t=10000`） | 有效舞台 `[240,0,1920,1080]`，图层坐标与插值误差 `≤ 4 px` | **否**（运动边缘必须在 `x=240` 与 `x=2160` 处严格裁剪） | 点击/无点击时瞬间跳终态；超过 12s 仍卡死不退出 `Wait::Actions`；运动图层像素渗漏到左右 `240 px` 黑边 |
| **S09** | `16:9` (`1920×1080`) | ADV 正常对话稳态（`GADVMode=1, NVL_in_ADV=0`, `idle=true`） | 背景 + 立绘 + **`windo_filter_adv.png`** + 姓名与正文 + `▼` 等待符 + 右下角 PC 原版菜单入口 | `textX`/`textY`/框高偏差 `≤ 4 px`（基于实际 `init.mg` 参数复核）；`▼` 不压正文 | 无黑边 | 文本框底图缺失退回硬矩形；右下角菜单入口在 16:9 下消失不可点；菜单图标遮挡最后一行汉字或 `▼` |
| **S10** | `4:3` (`1280×960`) | NVL 与临时 NVL 皮肤分支（`GADVMode=0` vs `NVL_in_ADV=1`） | 标准 NVL 用 **`windo_filter.png`**；临时 NVL / 龙骑士模式用 **`windo_filter_nvladv.png`** + 全框正文 | 有效舞台 `[0,120,1280,720]`，文字不越底边/右边（留边距 `≥ 10 px`） | **否**（上下各 `120 px` 纯黑，文本与皮肤不得进入） | 切到 `NVL_in_ADV` 后仍加载 `windo_filter_adv.png` 或沿用 ADV 窄框；正文溢出窗口底边；`GADVMode` 全局值被意外篡改 |
| **S11** | `16:9` (`1920×1080`) | 两指同步点（等价 PC 右键）关闭对话框态 | 背景 + 立绘清晰完整可见，对话框/`▼` 淡出隐藏，**无宿主系统菜单弹窗** | 画面层位移 `0 px`；隐藏态透明度 `= 0` | 无黑边 | 两指点击误触发单指推进（翻到下一句）；弹出 Android 角落菜单或旧版 13 项卡片；再次点击无法恢复对话框 |
| **S12** | `20:9` (`2400×1080`) | 右下角 PC 原版游戏菜单展开态 + 宿主菜单隔离 | 有效舞台右下角显示 PC 游戏菜单（开始/设置/存读档/历史/快进/自动等）；黑边内可选显示宿主小图标 | 游戏菜单锚点在舞台内右下象限，不遮挡人物面部核心区；宿主入口仅限黑边/角落 | 宿主小入口允许在右黑边 `x∈[2160,2400]`；**游戏菜单主体不得越过 `x=2160`** | 角落悬浮按钮直接替代游戏内菜单；游戏菜单里混入“返回数据页/诊断/授权”等宿主功能；16:9 下无游戏内入口 |
| **S13** | `16:9` (`1920×1080`) | 设置（Config）或存档/读档界面 | PC 风格设置项（含音量/速度/透明度/画风/背景/文本模式）或多槽存档列表（非单槽 `"01"` 弹窗） | 交互热区最小高 `≥ 44 dp`，文字对比度清晰、无裁切 | 无黑边 | 仍为单一覆盖槽弹窗；调整 `GArtStyle`/`GBackgroundSet` 后底层已显示立绘不即时重载；点返回直接丢弃进度 |
| **S14** | `20:9` (`2400×1080`) | 上滑/下滑（PC 滚轮）打开历史对话界面 | 历史条目列表（含说话人、正文与待实现的语音回放图标占位状态） | 有效舞台内滚动流畅，首/末条完整可见；关闭后恢复原脚本画面与 `pc` | **否**（历史面板主框不侵占非预期区域，关闭后黑边恢复纯黑） | 上滑/下滑变成普通页面滚动未进入历史状态；关闭历史后重复播放 BGM、误翻页或丢失正在进行的非阻塞动画 |
| **S15** | `16:9` (`1920×1080`) | 第四日样片（`onik_004`, `pc=12`）双人同屏 + 三套立绘 + 口型同步 | 两人同屏依次切主机/重制/原版立绘套 + **`windo_filter_adv.png`** + 主机套发声时 `0/1/2` 嘴型变化 | 立绘锚点与层级（高 `priority` 在前）误差 `≤ 2 px`；缺 `1/2` 帧保持安全静态表情 | 无黑边 | 切风格仍命中旧缓存未变化；发声期间 `level()` 恒为 `0` 嘴型完全不动；缺口型帧时绘制蓝色 `missing` 占位框 |

---

## 4. 12 个脚本等待 / 动效最小复现合法 JSON 向量

> 下方为严格合法 JSON（无注释、无尾逗号），可直接用于后续 C++ `playback` / `click_wait`、桌面 JNI 与 Android 自动化回归脚本。向量覆盖：正常等待、禁止输入、阻塞动画、非阻塞动画、遮罩、film、震动、片头跳过、后台恢复、读档、长运镜点击不截断、快进收口。

```json
[
  {
    "id": "V01",
    "category": "normal_wait",
    "name": "正常等待：打字中首击仅补完文字，次击才翻页",
    "initial": {
      "script": "syn_v01",
      "pc": 0,
      "GMessageSpeed": 50,
      "inputEnabled": true,
      "skipping": false,
      "auto": false,
      "waitState": "Typing"
    },
    "events": [
      { "tMs": 0, "op": "exec", "cmd": "OutputLine(NULL, \"JP\", NULL, \"SyntheticLineOne\", 0)" },
      { "tMs": 100, "op": "tap_single", "source": "1finger_left" },
      { "tMs": 116, "op": "tap_single", "source": "1finger_left" }
    ],
    "expected": {
      "afterFirstTap": { "typing": false, "waitState": "Click", "textCleared": false, "pcAdvanced": false },
      "afterSecondTap": { "waitState": "None", "textCleared": true, "pcAdvanced": true }
    },
    "evidence": "runtime/mg/src/game.cpp:282-300; tests/text_flow.cpp:192-210"
  },
  {
    "id": "V02",
    "category": "input_disabled",
    "name": "禁止输入：SetValidityOfInput(FALSE) 期间点击与快进均被拦截，定时到期后恢复",
    "initial": {
      "script": "syn_v02",
      "inputEnabled": true,
      "skipping": false,
      "auto": false,
      "waitState": "None"
    },
    "events": [
      { "tMs": 0, "op": "exec", "cmd": "SetValidityOfInput(FALSE)" },
      { "tMs": 0, "op": "exec", "cmd": "Wait(1500)" },
      { "tMs": 300, "op": "tap_single", "source": "1finger_left" },
      { "tMs": 350, "op": "hold_3finger", "pressed": true },
      { "tMs": 1500, "op": "tick", "dtMs": 1200 },
      { "tMs": 1500, "op": "exec", "cmd": "SetValidityOfInput(TRUE)" }
    ],
    "expected": {
      "at300Ms": { "waitState": "Time", "inputEnabled": false, "clickConsumed": false },
      "at350Ms": { "skipping": false, "forceSkip": false },
      "at1500Ms": { "waitState": "None", "inputEnabled": true, "deadlock": false }
    },
    "evidence": "runtime/mg/src/commands.cpp:77; runtime/mg/src/game.cpp:210-219,282-283"
  },
  {
    "id": "V03",
    "category": "blocking_animation",
    "name": "阻塞动画：MoveBustshot(wait=TRUE) 阻塞脚本并在点击后立刻到达终态",
    "initial": {
      "script": "syn_v03",
      "layer": 1,
      "x": -200,
      "y": 0,
      "inputEnabled": true,
      "waitState": "None"
    },
    "events": [
      { "tMs": 0, "op": "exec", "cmd": "MoveBustshot(1, NULL, 200, 0, 0, 0, 4000, TRUE)" },
      { "tMs": 2000, "op": "tick", "dtMs": 2000 },
      { "tMs": 2016, "op": "tap_single", "source": "1finger_left" }
    ],
    "expected": {
      "at2000Ms": { "waitState": "Actions", "needsTick": true, "layer1XBetween": [-199, 199] },
      "at2016Ms": { "waitState": "None", "layer1X": 200, "animRunning": false }
    },
    "evidence": "runtime/mg/src/commands.cpp:224-228; runtime/mg/src/game.cpp:301-304; tests/click_wait.cpp:114-126"
  },
  {
    "id": "V04",
    "category": "non_blocking_animation",
    "name": "非阻塞动画：翻页点击不截断未等待的立绘移动",
    "initial": {
      "script": "syn_v04",
      "layer": 1,
      "GMessageSpeed": 100,
      "inputEnabled": true,
      "waitState": "None"
    },
    "events": [
      { "tMs": 0, "op": "exec", "cmd": "DrawBustshot(1, \"spr_a\", 200, 0, 0, TRUE, -200, 0, 0, 0, 0, 0, 0, 1, 4000, FALSE)" },
      { "tMs": 0, "op": "exec", "cmd": "OutputLine(NULL, \"A\", NULL, \"LineA\", 2)" },
      { "tMs": 2000, "op": "tick", "dtMs": 2000 },
      { "tMs": 2000, "op": "tap_single", "source": "1finger_left" },
      { "tMs": 4100, "op": "tick", "dtMs": 2100 }
    ],
    "expected": {
      "at2000MsAfterTap": { "pcAdvanced": true, "layer1XKeptBeforeClick": true, "animStillRunning": true, "layer1XLessThan": 200 },
      "at4100Ms": { "layer1X": 200, "animStillRunning": false }
    },
    "evidence": "runtime/mg/src/game.cpp:293-300; tests/click_wait.cpp:74-93"
  },
  {
    "id": "V05",
    "category": "mask_transition",
    "name": "遮罩转场：DrawSceneWithMask 恒阻塞且完成后清除 priority<32 层并保留高层",
    "initial": {
      "script": "syn_v05",
      "layers": {
        "2": { "priority": 2, "active": true },
        "40": { "priority": 32, "active": true }
      },
      "faceActive": true
    },
    "events": [
      { "tMs": 0, "op": "exec", "cmd": "DrawSceneWithMask(\"bg_b\", \"mask_a\", 0, 0, 500)" },
      { "tMs": 250, "op": "tick", "dtMs": 250 },
      { "tMs": 550, "op": "tick", "dtMs": 300 }
    ],
    "expected": {
      "at250Ms": { "waitState": "Actions", "transitionActive": true, "transitionProgress": 0.5, "fuzz": 0.45 },
      "at550Ms": { "waitState": "None", "transitionActive": false, "layer2Active": false, "layer40Active": true, "faceActive": false }
    },
    "evidence": "runtime/mg/src/commands.cpp:201-204; runtime/mg/src/scene.h:13; runtime/mg/src/scene.cpp:65-81; tests/playback.cpp:58-62"
  },
  {
    "id": "V06",
    "category": "film_effect",
    "name": "胶片滤镜：DrawFilm 透明度按 power/256 映射，FadeFilm 到期后卸载 film 状态",
    "initial": {
      "script": "syn_v06",
      "filmActive": false
    },
    "events": [
      { "tMs": 0, "op": "exec", "cmd": "DrawFilm(2, 0, 0, 0, 128, 0, 400, TRUE)" },
      { "tMs": 200, "op": "tick", "dtMs": 200 },
      { "tMs": 400, "op": "tick", "dtMs": 200 },
      { "tMs": 400, "op": "exec", "cmd": "FadeFilm(400, TRUE)" },
      { "tMs": 850, "op": "tick", "dtMs": 450 }
    ],
    "expected": {
      "at200Ms": { "waitState": "Actions", "filmType": 2, "filmPowerApprox": 0.25 },
      "at400Ms": { "waitState": "None", "filmActive": true, "filmPower": 0.5 },
      "at850Ms": { "waitState": "None", "filmActive": false }
    },
    "evidence": "runtime/mg/src/commands.cpp:323-326; runtime/mg/src/scene.cpp:192-209; android/java/org/higurashi/aplus/lab/ScenePainter.java:86-96,110"
  },
  {
    "id": "V07",
    "category": "shake_screen",
    "name": "屏幕震动：ShakeScreen 持续 period*2*max(1,loops) 并始终等待；快进时跳过且无残留",
    "initial": {
      "script": "syn_v07",
      "skipping": false,
      "shakeActive": false
    },
    "events": [
      { "tMs": 0, "op": "exec", "cmd": "ShakeScreen(0, 12, 100, 3, 10)" },
      { "tMs": 150, "op": "tick", "dtMs": 150 },
      { "tMs": 600, "op": "tick", "dtMs": 450 },
      { "tMs": 600, "op": "set_skip", "enabled": true },
      { "tMs": 600, "op": "exec", "cmd": "ShakeScreen(2, 12, 100, 3, 10)" }
    ],
    "expected": {
      "at150Ms": { "waitState": "Actions", "shakeActive": true, "dxNonZero": true },
      "at600MsBeforeSkip": { "waitState": "None", "shakeActive": false, "durationMs": 600 },
      "at600MsWhileSkipping": { "waitState": "None", "shakeActive": false }
    },
    "evidence": "runtime/mg/src/commands.cpp:304-308; runtime/mg/src/scene.h:69; runtime/mg/src/scene.cpp:211-240"
  },
  {
    "id": "V08",
    "category": "movie_skip",
    "name": "片头跳过：UiRequest::Movie 遇点击/返回/超时/错误只收口一次并恢复音轨焦点",
    "initial": {
      "script": "&opening",
      "ui": 8,
      "movieReady": true,
      "bgmPausedForMovie": true
    },
    "events": [
      { "tMs": 0, "op": "tap_single", "source": "movieLayer" },
      { "tMs": 16, "op": "on_movie_completion_late", "source": "stale_VideoView" },
      { "tMs": 32, "op": "on_movie_error_late", "source": "stale_VideoView" }
    ],
    "expected": {
      "uiDoneSentCount": 1,
      "uiDoneValue": 0,
      "movieLayerDetached": true,
      "movieFocusCleared": true,
      "bgmResumedOnce": true,
      "staleCallbacksIgnored": true
    },
    "evidence": "android/java/org/higurashi/aplus/lab/MainActivity.java:346-402; android/java/org/higurashi/aplus/lab/Bridge.java:220-224"
  },
  {
    "id": "V09",
    "category": "background_resume",
    "name": "后台恢复：onPause 停音轨并清快进落盘全局；onResume 恢复焦点且不丢当前等待与三指归零",
    "initial": {
      "script": "onik_004",
      "pc": 12,
      "waitState": "Click",
      "forceSkip": true,
      "activeVoiceSlot": 6,
      "ui": 0
    },
    "events": [
      { "tMs": 0, "op": "lifecycle", "name": "onPause" },
      { "tMs": 5000, "op": "lifecycle", "name": "onResume" }
    ],
    "expected": {
      "afterPause": { "op10Sent": true, "skipping": false, "forceSkip": false, "audioPaused": true, "focusAbandoned": true, "globalsSaved": true },
      "afterResume": { "waitState": "Click", "pc": 12, "forceSkip": false, "controlsReset": true, "movieRestartIfUi8": true }
    },
    "evidence": "android/java/org/higurashi/aplus/lab/MainActivity.java:410-428; android/java/org/higurashi/aplus/lab/Bridge.java:209-229; android/jni/bridge.cpp:125"
  },
  {
    "id": "V10",
    "category": "save_load",
    "name": "存读档边界：停稳页写入 format 2 档并拒写禁存档；读档校验 dataId 并保留全局设置",
    "initial": {
      "script": "child",
      "waitState": "Click",
      "typing": false,
      "savingEnabled": true,
      "GCensor": 2
    },
    "events": [
      { "tMs": 0, "op": "save_slot", "slot": "01" },
      { "tMs": 100, "op": "exec", "cmd": "SetValidityOfSaving(FALSE)" },
      { "tMs": 116, "op": "save_slot", "slot": "01" },
      { "tMs": 132, "op": "set_global", "name": "GCensor", "value": 4 },
      { "tMs": 148, "op": "load_slot", "slot": "01" },
      { "tMs": 164, "op": "load_mismatched_data_id", "slot": "01" }
    ],
    "expected": {
      "firstSave": true,
      "saveWhileDisabled": false,
      "originalSlotOverwritten": false,
      "afterLoad": { "loaded": true, "waitState": "Click", "GCensor": 4, "voiceReplayedOnLoad": false, "layoutRestored": true },
      "mismatchedLoad": false
    },
    "evidence": "runtime/mg/src/save.cpp:184-210,249-335; tests/playback.cpp:35-48"
  },
  {
    "id": "V11",
    "category": "long_pan_onik000",
    "name": "onik_000 四层 10 秒长运镜：中点不截断，支持自然结束、点击与强制快进三种收口",
    "initial": {
      "script": "onik_000",
      "layers": [1, 2, 3, 4],
      "targetY": [290, 280, 230, 200],
      "durationMs": 10000,
      "waitedLayer": 4
    },
    "events": [
      { "tMs": 0, "op": "exec", "cmd": "MoveBustshot_1_to_3_wait_FALSE_and_4_wait_TRUE" },
      { "tMs": 5000, "op": "tick", "dtMs": 5000 },
      { "tMs": 10000, "op": "finish_mode_matrix", "modes": ["natural_wait_5000ms", "single_tap", "force_skip_1ms_then_release"] }
    ],
    "expected": {
      "at5000Ms": { "waitState": "Actions", "needsTick": true, "layer4Y": 100 },
      "afterEachFinishMode": { "layer4Y": 200, "waitState": "Click", "needsTick": false }
    },
    "evidence": "tests/playback.cpp:78-96; tests/Bridge.java:53-68"
  },
  {
    "id": "V12",
    "category": "skip_convergence",
    "name": "快进收口：三指强制快进与已读快进分离，单帧最多放行 1 页，遇 UI 或松指立即停止",
    "initial": {
      "script": "syn_v12",
      "readLines": [1],
      "unreadLines": [2, 3],
      "GSkipUnread": 0,
      "skipEnabled": true
    },
    "events": [
      { "tMs": 0, "op": "set_read_skip", "enabled": true },
      { "tMs": 16, "op": "tick", "dtMs": 16 },
      { "tMs": 32, "op": "hold_3finger", "pressed": true },
      { "tMs": 48, "op": "tick", "dtMs": 16 },
      { "tMs": 64, "op": "hold_3finger", "pressed": false },
      { "tMs": 80, "op": "hold_3finger", "pressed": true },
      { "tMs": 80, "op": "enter_ui", "kind": "Select" }
    ],
    "expected": {
      "at16MsReadSkipOnUnread": { "skipping": false, "stoppedOnLine": 2 },
      "at48MsForceSkipOnePagePerFrame": { "skipping": true, "forceSkip": true, "pagesAdvancedThisTick": 1 },
      "at64MsAfterRelease": { "skipping": false, "forceSkip": false },
      "at80MsOnSelect": { "skipping": false, "forceSkip": false, "needsTick": false }
    },
    "evidence": "runtime/mg/src/game.cpp:210-220,322-330,337-339,426-431; tests/playback.cpp:32-34,49-51,98-105; tests/click_wait.cpp:154-164"
  }
]
```

---

## 5. Android 过渡实现与 PC 目标的差异清单

### 5.1 已证实（源码直接核实）

1. **单指左键延迟 215 ms**：`FrameControls.java:12,43` 每次抬起单指无条件挂 `DOUBLE_MS = 215` 定时器等待双击菜单，违背 `HANDOFF-P2.3:10` “禁止延迟成双击菜单”。
2. **两指同时点（右键）被吞掉，无关闭对话框语义**：`FrameControls.java:29-33,36-37` 在 `count > 1` 时置 `multi=true` 并取消点击，抬起时直接 `return`，未发射任何右键回调；双击单指却被映射为 `menu()`（`FrameControls.java:23,41`、`MainActivity.java:451`）。
3. **角落宿主菜单与游戏内右下角菜单混用，且 16:9 隐藏入口**：`MainActivity.java:171-185` 在 16:9 屏令 `menuEntry` 为 `View.GONE`（`FrameControls.java:71`）；`MainActivity.java:311-344` 把宿主功能（`返回数据页`/`恢复声音`）与游戏菜单（历史/存读档/立绘/背景/快进/自动）混在一个 Android `LinearLayout` 卡片里。
4. **标题/章节/Tips/附加内容被简陋 Android 卡片替代且功能残缺**：`MainActivity.java:243-276,292-309` 用 `GradientDrawable` 卡片替代全部 `UiRequest`；`Title` 缺少 `Config` 与 `3-CGGallery`；`ChapterScreen` 仅剩 `"继续下一日"`；`Tips` 与 `Extras` 仅剩 `"关闭"` 按钮。
5. **返回键策略错误阻断非选择 UI**：`FrameControls.java:13-15` 仅允许 `cancelable || screen==1` 返回，导致 `ChapterPreview`/`Tips`/`Extras` 无法按 PC 语义回退（对比转引 `技术核查-07` §一/四）。
6. **口型同步音量驱动恒为 `0`**：`android/jni/bridge.cpp:77` 固定返回 `float level(int) override { return 0; }`；`scene.h:36-39` 在 `GArtStyle==0 && GLipSync==1` 时恒拼闭嘴帧 `"0"`。
7. **存读档仅单槽 `"01"` 且无语音重播/缩略图**：`Bridge.java:63` 与 `bridge.cpp:111-112` 硬编码单槽 `"01"`；`save.cpp:312-315` 读档仅重启 BGM、不重播 `currentAudio[Voice]`（与参考 A/B 差异转引 `技术核查-02` §3.2）。
8. **历史面板仅存纯英文槽字符串、无语音回放**：`bridge.cpp:118-121` 仅输出 `h.en`；`MainActivity.java:286-290` 无点播语音能力（对比转引 `技术核查-04` §3）。
9. **三指 `move` 仅追踪主指，且模态切换可能丢掉释放通知**：`MainActivity.java:456,462` 只取主指针 `(e.getX(), e.getY())`；`MainActivity.java:188` 在 `modal==true` 时早退可能拦截 `hold(false)`（目前依赖 `bridge.cpp:125,131` 兜底停跳）。
10. **`Bridge.active(slot)` 未区分 `PREPARING`/`PAUSED`**：`Bridge.java:158-163` 直接返回 `channels[slot] != null`，在 4 秒准备超时或后台暂停时仍报告“播放中”，影响自动推进判定（`HANDOFF-P2.3:75` 亦已指出）。
11. **片头仅查 `.mp4` 且重建 Activity 丢失进度**：`bridge.cpp:142` 硬拼 `movies/<name>.mp4` 无 `.ogv` 回退；`MainActivity.java:35,415` `moviePosition` 仅存实例字段，未写入 `onSaveInstanceState`。
12. **局部布局/渲染已知缺陷**：
    - `ScenePainter.java:144` 忽略 `marginB`（硬编码 `10*u`）；
    - `ScenePainter.java:107` 假设 `i==0` 必为背景层，若 `bg` 未激活会误应用给首个立绘层；
    - `ScenePainter.java:31-37` 仅注册 4 个命名滤镜，不支持 `"r,g,b"` 与 9 元自定义矩阵（对比 `renderer.cpp:91-106`）；
    - `commands.cpp:140` `SetGUIPosition` 只消费第 0 参数，`commands.cpp:136` `ModRyukishiModeSettingLoad` 为空操作，`commands.cpp:99-103` `DisableWindow` 未同步淡出 `face` 层，`commands.cpp:113-117` 第一章仍有 9 种空操作（`P1-opcodes.csv` & `HANDOFF-P2.2:198`）；
    - `bridge.cpp:54` `mediaCache` 达 `8192` 项时整表清空。
13. **第一章缺 `WaitForInput`（opcode 11）静态样本**：本次检索 `P1-opcodes.csv` 确认 **ep01（及全部八章）共 0 次出现** opcode `11`（`profiles/ep01.tsv:13` 仅声明该操作码）；所有第一章停顿均由 `OutputLine`/`OutputLineAll` 的模式 `0`/`2` 触发。
14. **参考 A/B 与工作副本的已知语义差异**：`text.cpp:122` 在英文槽下对西文标点补空格（中文标点已免疫，但混用拉丁句仍有别于参考 A 英文模式不补空格，转引 `技术核查-02` §2.2）；`text.cpp:138` 在模式 `0` 立即推历史、模式 `2` 不推（与参考 A/B 分化，转引 `技术核查-02` §1.2）；`commands.cpp:195-204` 遮罩 `fuzz` 固定 `0.45f`；`game.cpp:447` 无 `GetRandomNumber`（第一章未使用，跨章问题）；`save.cpp:200` `saveAtClick` 停稳页方案异于参考 A/B 页内重演（转引 `技术核查-02` §3.2）。

### 5.2 近似（已有实现但未与 PC 像素/曲线等价）

1. **遮罩渐变与透明合成**：`ScenePainter.java:51-58` 使用 `ColorMatrixColorFilter` + `DST_IN` 近似上游 C shader 公式 `(uRange*(1+uFuzz)-m)/uFuzz`，且 `ScenePainter.java:70-73` 转场 `fuzz` 固定 `0.45f`；PC Unity `.shader` 源码不在 A/B 仓库中，**等价性属近似**（转引 `技术核查-06` §2.1）。
2. **`film` 滤镜与着色器混合顺序**：`ScenePainter.java:86-110` 用 `ColorMatrix` + `drawColor` 近似 `type 0/1/2/3`，未复刻模糊类（`10`/`12`）与 `shader==3` 正片叠底混合模式。
3. **文字排印与字形描边**：`ScenePainter.java:134-156` 使用 Android `StaticLayout` + `Typeface.SERIF` + `setShadowLayer` 近似 Unity TextMeshPro 字体、行距（`* 0.65f`）及 `ModSetMainFontOutlineWidth`（空操作）。
4. **动画缓动与震动曲线**：`util.cpp:26-41` 仅近似 iTween 编号 1–9；`scene.cpp:221-240` 使用半正弦衰减与伪随机角度近似 Unity/iTween 震动轨迹。
5. **音频淡变与多声道混音**：`Bridge.java:108-156` `prepareAsync()` + `setVolume()` 未实现毫秒级 `fadeInMs` / `fadeOutMs` 平滑渐变（`bridge.cpp:69-71` 丢弃了 `fadeInMs`/`fadeOutMs`/`ms` 参数）。
6. **16:9 下的 `OGBackgrounds` 4:3 立绘夹紧与坐标回退**：`bridge.cpp:216` 传出了 `GStretchBackgrounds` 拉伸标记，但未实现参考 A/B 的 `MODRyukishiRevertSpritePosition`（`±240→±160`, `±320→±240`）与 `[-320,320]` 裁剪（转引 `技术核查-06` §1.3）。

### 5.3 未测 / 未核实

1. **Android 真机运行全项未测**：v2（`0.2.0-p22`）无 ADB 真机安装、覆盖升级、冷/热缓存耗时、低/中端机型帧率/掉帧与内存峰值数据（`STATUS.md:13`、`HANDOFF-P2.3:46`）。
2. **PC 原版真实资源布局与 `init.mg` 精确参数 `[未核实]`**：`init.mg` 传入 `ModADVModeSettingLoad`/`ModNVLModeSettingLoad`/`ModNVLADVModeSettingLoad` 的 13 个实参、标题/菜单/Config/SaveLoad/ChapterPreview/Select 按钮贴图名与 Unity Prefab 像素坐标，公开报告均未导出。
3. **PC Unity `.shader` 内部公式 `[未核实]`**：`SceneFadeWithMask`、`LayerMasked`、`LayerCrossfade4`、`LayerMultiply` 等源码不在参考 A/B 仓库（转引 `技术核查-06` 顶部声明）。
4. **第一章真实脚本中各目标指令的“剧情播放时序首现点” `[未核实]`**：`P1-opcodes.csv` 按文件扫描字母序记录首次出现（例如 `SetValidityOfInput` 首现记在 `omake_01.mg`，`MoveBustshot` 首现记在 `onik_000.mg` 偏移 `13936` 但未必等同 `pc=353`）；静态定位方法见下节附注。
5. **SAF 真实提供方行为、挖孔/折叠屏、耳机拔出、永久失焦、三指系统截图冲突与 Activity 重建恢复**：仅桌面 `storage_host.py` 和 `media_host.py` 模拟通过，真机未测（`HANDOFF-P2.3:56,64`、`P2-build.md:11-14`）。
6. **口型同步 `spectrum/*.txt` 生成规则与历史/读档口型对照**：离线生成端未在公开源码中（转引 `技术核查-04` §2）；Android 实时 PCM 策略尚未编写，效果未测。
7. **跨段语音、多声道历史重播、Tips 分页与解锁、`omake_01` 后日谈完整流程**：第一章六档回归仅访问 `35/82` 个脚本，未覆盖 `omake_01` 与全部 20 条 Tips（`P1-play.json` & `HANDOFF-P2.2:184`）。

> **静态定位验证命令（供后续只读定位，不输出台词或媒体路径）**：
> - 检查第一章目标指令首现：`Select-String -Path 'higu-runtime/reports/P1-opcodes.csv' -Pattern '^1,' | Where-Object { $_.Line -match 'MoveBustshot|MoveSprite|DrawSceneWithMask|DrawFilm|ShakeScreen|SetValidityOfInput|WaitForInput|DisableWindow' }`
> - 复核当前主机测试基线：`python -I -B -X utf8 higu-runtime/tools/host.py --data ../*：1*/Hig*_Data`、`python -I -B -X utf8 higu-runtime/tests/media_host.py --source higu-runtime/android/java/org/higurashi/aplus/lab/Bridge.java`

### 5.4 第一章 8 项高风险指令静态定位汇总表（直读 `P1-opcodes.csv` / `profiles/ep01.tsv` / `commands.cpp`）

| 指令名 | ep01 opcode / 签名 | 全章静态出现次数 | 扫描首现脚本 / 块 | `first_offset`（指令下标） | 等待关系与卡死/瞬切风险 |
|---|---|---:|---|---|---|
| **`MoveBustshot`** | `56` / `isiiiiib` | `10` | `CompiledChineseScripts/onik_000.mg` / `main` | `13936`（idx `277`）* | 参数 7 `wait`：`TRUE` 阻塞 `Wait::Actions`（`commands.cpp:224-228`）；`FALSE` 后台移动不得被点击截断。`onik_000` 四层 10s 运镜在 JNI 实测停点 `pc=353`（未必与 `13936` 同条）。 |
| **`MoveSprite`** | `66` / `iiiiiiiiib` | `4` | `CompiledChineseScripts/flow.mg` / `Title` | `833`（idx `28`） | 参数 9 `wait`：`TRUE` 阻塞 `Wait::Actions`；参数 5 透明度已修为 `1-alpha/256`（`commands.cpp:285-288`），缓动曲线近似；若目标层不存在则静默空转。 |
| **`DrawSceneWithMask`** | `51` / `ssiii` | `596` | `CompiledChineseScripts/flow.mg` / `BrandLogo` | `341`（idx `13`） | 无 `wait` 参数，**恒阻塞** `Wait::Actions`（`commands.cpp:201-204`），`ms<=0` 应立即终态；遮罩缺图时不能卡死或渗漏黑边。 |
| **`DrawFilm`** | `76` / `iiiiiiib` | `14` | `CompiledChineseScripts/onik_014_02.mg` / `main` | `152203`（idx `2692`） | 参数 7 `wait`：`TRUE` 阻塞 `Wait::Actions`（`commands.cpp:323-325`）；`power` 按 `arg4/256` 映射；`type 10/12` 模糊未实现。 |
| **`ShakeScreen`** | `45` / `iiiii` | `94` | `CompiledChineseScripts/onik_001.mg` / `main` | `77601`（idx `1388`） | **恒阻塞** `Wait::Actions`，持续 `period * 2 * max(1,loops)`（`commands.cpp:304-308`, `scene.h:69`）；快进时跳过且无残留。 |
| **`SetValidityOfInput`** | `14` / `b` | `570` | `CompiledChineseScripts/omake_01.mg` / `main` | `121`（idx `5`）* | 即时写 `g.inputEnabled`（`commands.cpp:77`）。**高危**：`FALSE` 期间点击/快进/自动均失效；若后接 `Wait::Click`（无自动）或永久等待则纯卡死。 |
| **`WaitForInput`** | `11` / （无参） | **`0`**（全 8 章均无行） | `[未核实（P1-opcodes.csv 在 ep01 无记录，仅 ep01.tsv:13 声明 opcode 11）]` | `[未核实]` | 若合成/未来脚本调用，`commands.cpp:76` 调 `waitText(LineWaitForInput)` 进 `Wait::Click` 且不停清屏；第一章实际停顿依赖 `OutputLine`/`OutputLineAll` mode `0`/`2`。 |
| **`DisableWindow`** | `21` / （无参） | `1942` | `CompiledChineseScripts/&opening.mg` / `OpeningQuestion` | `623`（idx `8`） | `windowAlpha.to > 0` 时 500ms 淡出并**恒阻塞** `Wait::Actions`（`commands.cpp:99-103`）；快进时 `dur(500)==0` 瞬完；差异：未单独淡出 `face` 层。 |

\* 提醒：`P1-opcodes.csv` 中 `first_offset` 指向操作码编号本身，顶层命令起点通常早 2 字节（`HANDOFF-P2.2:166`）；文件扫描按字母序（如 `omake_01.mg` 早于 `onik_000.mg`），剧情首次可达位置 `[未核实]`。

---

## 6. 下一版本严格停止条件（Go / No-Go Gate）

> **铁律**：下列 **G01–G12** 中**任意一条未通过真机验收或自动化断言，严禁启动第 2–8 章（P3/P4）适配工作**。每条均具备“截图 / 可测量 / 可回归”判据。

| 门禁编号 | 必须通过的条件 | 可测量 / 可截图 / 可回归判据 | 当前基线状态 |
|---|---|---|---|
| **G01** | **手势语义严格对齐 PC** | 1) 单指轻点无 `215 ms` 延迟，单次边沿不跨两句（自动化 `Controls.java` + 真机录屏时间戳差 `≤ 50 ms`）；2) 两指同时点（触点差窗口内）触发 PC 右键关闭对话框，绝不打开菜单；3) 三指按住进入强制快进（穿透未读），松至 `<3` 指 `1` 帧内停止，进 UI/后台/选择/OP 必清零；4) 上滑/下滑进入可滚动历史面板。 | **未通过**（单指延迟 215ms、两指被吞） |
| **G02** | **宿主菜单与游戏内菜单彻底分离** | 在 `16:9`、`20:9`、`4:3 平板` 截图中：PC 原版右下角游戏菜单均位于有效舞台内且可点（`16:9` 不隐藏）；角落安卓悬浮入口仅包含“返回数据页 / 授权 / 诊断 / 恢复声音 / 退出”等宿主级项，不含存读档/快进/自动/画风。 | **未通过**（混用且 16:9 隐藏） |
| **G03** | **原版标题、菜单与流程 UI 落地** | `S01–S05`、`S12–S13` 真机截图通过：`Title` 使用原版 `BG1`/`BG2` 及开始/读取/设置/附加入口；`ChapterPreview`/`ChapterScreen`/`Tips`/`Extras` 具备完整按钮、返回码与 `CanSave` 门禁（`Tips` 内不可存档且退出恢复）；`Select` 不可取消；**禁用 Android `AlertDialog` / 简陋渐变卡片充当游戏主菜单**。 | **未通过**（当前为过渡卡片） |
| **G04** | **皮肤分支与多比例黑边零溢出** | `S03/S04/S08/S09/S10/S14` 截图检测：`20:9` 左右 `240 px` 与 `4:3 平板` 上下 `192 px` 黑边像素均值 `#000000`（除宿主小图标外 0 溢出像素）；`windo_filter_adv`、`windo_filter`、`windo_filter_nvladv` 三分支命中正确；`marginB` 生效且无正文截断；零 `missing` 蓝框。 | **未通过**（真机未测且 `marginB` 忽略） |
| **G05** | **口型同步真实音量驱动落地** | `Host::Audio::level()` 不再恒返回 `0`；角色 ID、立绘层、语音槽、generation token 四者分离；真机 `S15`（`GArtStyle=0, GLipSync=1`）录屏/逐帧对比可见 `0/1/2` 帧随真实语音变化；静态缺 `1/2` 帧保持安全闭嘴/原表情无蓝框；覆盖同槽抢占、自然结束、点击切断、切画风、离场、后台恢复、历史重播与读档重播（按 PC 无口型策略）回归通过。 | **未通过**（`level()` 固定 0） |
| **G06** | **12 个 JSON 向量自动化全过** | 第 4 节 `V01–V12` 全部接入 CTest / JVM / 设备自动化并 `12/12` 通过，且既有 `CTest 6/6`、`Python 22/22`、`media_host.py 59/59`、`storage_host.py` 全部保持绿灯；六档整章推进与跨进程读档 91 条记录零回退。 | **部分通过**（旧单测绿，但 `V01–V12` 未全量接入） |
| **G07** | **片头 OP 与第一章长运镜真机通过** | `S06/S07/S08` 真机实测：OP 自然结束与单指跳过各 3 次零叠音、零黑屏、零连跳；`onik_000` `pc=353` 四层 10 秒运镜不点击自然走完（时长 `9.5–11.5 s`）、点击可收口、三指快进可收口、后台切回无永久卡死或瞬切终态。 | **未测**（仅桌面 JNI） |
| **G08** | **音频生命周期与自动模式状态分离** | `Bridge.active(slot)` 严格区分 `PREPARING` / `STARTED` / `PAUSED` / `COMPLETE`；语音/BGM/SE 准备与解码不阻塞主循环（单帧 `step()` 停顿记录）；耳机拔出、永久失焦、来电临时失焦及 `onPause`/`onResume` 恢复无串音、无死锁、无旧实例回调污染。 | **未通过**（`active()` 仅判 `!= null`，未真机测） |
| **G09** | **存读档多槽与设置持久化** | 至少支持多槽位存读档（非单槽覆盖）、展示时间与摘要、禁存期间拒覆原档；读档后当前页、下一 PC、调用栈、局部布局与 BGM 正确恢复，不回滚全局设置；错误 `dataId` 拒绝加载；`global.json` 的已读区间在 `onPause`/强杀后不丢。 | **未通过**（仅单槽 `"01"`） |
| **G10** | **历史对话与返回恢复** | 上滑/下滑进入历史，内容含中文显示槽与说话人格式，退出后画面、音频与等待态零漂移；历史语音回放策略明确实现（按 PC 行为：回放无口型，不打断主线进度且不触发错误推进）。 | **未通过**（纯文本无回放） |
| **G11** | **性能基线与缓存证据** | 至少在 1 台低端/中端（推荐再加 1 台主流）真机上记录：机型、Android 版本、ABI、屏幕分辨率/密度、冷/热缓存加载耗时、`onik_000` 长运镜与第四日连续对话的帧时间 P50/P95/P99 与掉帧数；稳定页连续 20 帧新增图片解码/SAF 查询数为 `0`。 | **未测**（无真机连接） |
| **G12** | **第一章覆盖补全（非仅 `35/82` 脚本）** | 除主线 6 档外，实机至少手工验证：`Title`→`Extras`→`Tips` 阅读至少 2 条并返回原页码与音轨、`ChapterScreen` 退出进第四日、`onik_004` 三套立绘与四套音乐切换、以及 `onik_000`..`onik_015_03` 关键高风险指令（`MoveBustshot`/`DrawFilm`/`ShakeScreen`/`DisableWindow`/`SetValidityOfInput`）无卡死与无瞬间跳过。 | **未测** |

---

*报告结束。本报告严格遵循只读、无联网、无私有数据与无台词/私有路径输出约束；凡缺少本地或公开源码实证之处均已标注 `[未核实]`。*
