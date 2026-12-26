# P23 四份技术核查独立复核 · 2026-12-25

> **版本说明（2026-12-26 整理）。** 本索引第一版是**修正前快照**：下方“证据身份与边界”“有决定意义的独立复核事实”“S 截图清单与 G 停止门禁逐项状态”“分类结论与未证实项”描述的是复测版之前的只读复核，所引源码行号和“当前实现”的判断已经过时，原样保留备查，不再逐格修订；只有“分类结论与未证实项”“回退与后续证据入口”两节末尾各追加了一条 2026-12-26 补充。复测版（`build/p23/higu-debug.apk`，SHA-256 `ec232638c6c729fe9669bc81b42bf0c54eb618e9a4c1c849439735de70e6f485`，versionCode 3 / 0.2.3-p23，第一章手机调试版、非 RC）的现状以“修正后更新”一节的简表为准，版本入口见 [STATUS.md](../STATUS.md) 顶部。两版不变之处：44 个向量 JSON 和 S01–S15、G01–G12 都没有执行或验收，**没有手机证据**；建议、JSON 预期和主机结果都不等于通过。

本索引记录 ZIP 内报告、第一章工作副本、既有测试入口及本机基线的独立复核。只读；没有改源码、运行构建/测试、安装设备或访问/输出游戏媒体、台词、DLL、存档及密钥。建议、JSON 预期与报告自述都不视为通过。

## 证据身份与边界

| 报告（ZIP 根成员） | SHA-256 前缀 | 实际 JSON 向量 ID | 复核定位与证据分类 |
|---|---|---|---|
| 技术核查-11-PC界面与输入语义.md | 493c9767a900 | TV11-01…TV11-10（10） | ZIP 只读；TV 是规格草案。当前手势现状可由 android/java/org/higurashi/aplus/lab/FrameControls.java:12-49、MainActivity.java:188-215,243-245,410-419,443-466、tests/Controls.java:19-38 直接复核。PC A/B 多处仅转引，报告自身标记未核实的标题右键、按钮完整顺序及坐标不能升级为事实。 |
| 技术核查-12-口型同步与Android音频回调.md | 625667deb339 | TV-12-01…TV-12-12（12） | ZIP 只读；向量为混合的源码事实/转引/设计契约，未运行。PCM 样例和包络是报告给定样本的主机静态解码记录，不是 Android 播放同步结果。A/B、AOSP 与 OEM 结论按报告标为转引或未证实。 |
| 技术核查-13-第一章PC一致性与原版UI验收.md | f6f612b35b83 | V01…V12（12）；没有 S 或 G JSON | ZIP 只读。S01–S15 是截图验收清单；G01–G12 是停止门禁表，不是执行向量。V 是建议输入，不是通过记录。其流程/分支需以第一章静态资料和现存工程分别判断。 |
| 技术核查-14-Android性能与生命周期.md | cefb3fca6ace | PERF-01…PERF-10（10） | ZIP 只读；性能阈值是目标，时序 JSON 未执行；线程/阻塞项可静态对照现有 Java/JNI，真机/OEM结果仍未证实。 |

向量范围合计 44 个真实 JSON ID（10+12+12+10）。不要把标题编号 S01–S15、门禁 G01–G12、建议字段或 expected 结果算作测试通过。

## 修正后更新（复测版 `ec232638…f485`，2026-12-26）

本节只登记证据入口和现状，不重写后面的快照。运行证据来自 `build/p23-checks/` 的 9 份最终日志（2026-12-25 23:40–23:41），分解见 [STATUS.md](../STATUS.md) 顶部。索引整理者本次只读取日志和代码行号、重算了指纹清单，没有重跑构建、测试或设备。**G01–G12 的验收状态全部仍是 unconfirmed**：没有 Android 真机或模拟器，没有截图、性能采样或装机记录。

### 原 8 项事实的现状

| 原事实 | 复测版现状 | 依据 |
|---|---|---|
| 1 回退基线 98 项无错 | 回退副本的 98 项本次没有重算。P2.2 主包仍在 `build/sample/`，SHA-256 `826c70d7…df5f` 未变；另新增首包留存 `build/p23/first-4460cb13/`（`4460cb13…9a67`） | `targeted0-hash-33py2env.log` 记 `v2 baseline intact`；本次 `sha256sum` 三份 APK |
| 2 手势与硬语义冲突 | 冲突在代码层已消除：两指同点发右键，三指发带纪元的 hold，旧 `fire()` 为空操作 | `android/java/org/higurashi/aplus/lab/FrameControls.java:18–19、57–63、81–90、95–105、134`；`tests/Controls.java:17、26、33–36、42`；`targeted0-host` 188 行。真机触控未验 |
| 3 PC 右键分支与标题按钮顺序 | 静态事实未变。新增设置项“两指右键”接 `GRightClickMenu`，默认 false | `android/jni/bridge.cpp:192、232`；`MainActivity.java:759–760`；`tests/Bridge.java:174、179–180` |
| 4 标题流程与两条 OP 路径 | 桌面 JNI 用真实第一章跑通标题、OP 请求、遮罩和两条脚本 OP 路径 | `targeted0-host` 202、204 行。截图与真机未验 |
| 5 实时 PCM 口型是硬门 | JNI 不再恒零：`level` 改调 Java 取峰，核心按 0.3 和 0.7 切帧 | `bridge.cpp:42、103–108`；`runtime/mg/src/game.cpp:953–961`；`targeted0-media` 14、18–19 行；`targeted0-host` 205 行。桌面的峰值由 stub 注入，真机同步未验 |
| 6 channel=8 反例 | 已改为别名到物理槽 14，与 SE 通道 0 争用；越界通道仍拒绝 | `runtime/mg/src/audio.h:10–14`；`game.cpp:891–895`；`bridge.cpp:83–88`；`tests/Bridge.java:678`；`targeted0-host` 165–167、206 行 |
| 7 S/G 只是目标清单 | 未变。仍无截图，逐项见下表 | 无 |
| 8 工具会覆盖产物 | 目标已变：`tools/sample.py` 现覆盖 `build/p23/higu-debug.apk` 与 `reports/P23-signed.md`，`tools/verify_apk.py` 现写 `P23-signed.md`；`host.py`、`verify_play.py`、`media_host.py` 的写入行为不变 | `tools/sample.py:14、63–67`；`tools/verify_apk.py:14–15、96` |

### G01–G12 证据入口更新

本表更新下方快照表“S 截图清单与 G 停止门禁逐项状态”里“本批可核的入口/证据”一列的现状。它只说明每一门禁现在能从哪里取证、哪一层已有记录，**不是验收结果**。

| ID | 复测版证据入口 | 已有的主机或模拟记录 | 仍未验证 |
|---|---|---|---|
| G01 | `targeted0-host` 189–208 行；`reports/P23-play.json` | 桌面 JNI 走真实第一章的标题、OP 请求、遮罩；六档通关回标题 | 真机标题、片头与截图；PC 运行对照 |
| G02 | `GameUiState.java`；`tests/Controls.java:46–58`；`bridge.cpp:26–27、173–191` | 父帧恢复断言；章末 Tips 继续与隔离槽 29 存读；Extras 的 16 个目标与跳转 | 真机章节子列表；Canvas 皮肤截图 |
| G03 | `FrameControls.java:18–19、57–91`；`tests/Controls.java:17、33–36`；`bridge.cpp:192` | 纯 Java 手势断言；op24 默认值与显式开关断言 | 真机触控边沿、换指与超时 |
| G04 | `FrameControls.java:63、78、95–105`；`tests/Controls.java:26、42`；`bridge.cpp:168`；`tests/Bridge.java:735–747` | hold 纪元断言；桌面 JNI 中 Ctrl 按住和松开都保持运镜坐标 | 真机释放竞态 |
| G05 | `bridge.cpp:42、83–88、103–108`；`game.cpp:953–961`；`VoiceEnvelope.java`；`tests/VoiceAudioTest.java`；`MainActivity.java:757` | 媒体模拟的 PCM 分窗、50 ms 完整窗、静音与播放位置；桌面 JNI 的双说话者与阈值 | 真机 PCM 到画面的同步；口型开关的实机效果 |
| G06 | `audio.h:9–16`；`game.cpp:891–905`；`bridge.cpp:83–88`；`tests/Bridge.java:678、691` | 边界用例 24 项，拒 9 和 -1；媒体模拟的槽 14 SE0、语音换代与同槽抢占 | 真机听感；槽 14 争用 |
| G07 | 无 | 无 | 手机与 PC 的同步和视觉验收；不得由主机结果代替 |
| G08 | `bridge.cpp:154–164、173–191`；`tests/Bridge.java:230–253` | op8、17、18、20、23；跨进程存读档 31+20；六档六次重启记录相等；错误版本的档被拒；历史重播与旧全局设置迁移断言 | 真机章末存读档；旧数据迁移 |
| G09 | `targeted0-storage`；`targeted0-media` 21–22、26–28 行 | 模拟 SAF 的 82 MG 与失败保留旧缓存；解码失败保留原语音；慢 SAF 打开超时；画面缓存 | 真实 SAF 提供方与 OEM |
| G10 | `targeted0-media` 9–13、16–17、25 行；`bridge.cpp:229`；`MainActivity.java:259–264、1075` | 临时失焦保留准备；共享槽只恢复当前代次；失焦停轮询；准备超时；完成回调 | 真机焦点；VideoView；Activity 重建后的影片恢复 |
| G11 | `MainActivity.java:1155–1162` | 无采样。只有调试包内的诊断计数 | 性能、帧预算与内存 |
| G12 | `targeted0-signed`；`targeted0-hash`；`reports/P23-signed.md` | v2/v3 签名、证书、版本号、16 KiB 对齐、白名单、CRC、旧包完整 | 这是未装机的调试包，非 RC；真机门禁未过 |

### 四份向量组的证据入口

四个报告里的向量 JSON 都在 ZIP 内，本次和上次都没有读取或执行。下表只登记同主题的代码与日志入口。

| 报告 | 向量 ID | 同主题的证据入口 | 向量状态 |
|---|---|---|---|
| 11 PC 界面与输入语义 | TV11-01…TV11-10 | `FrameControls.java:18–19、46–134`；`tests/Controls.java:13–64`（`targeted0-host` 188 行）；`MainActivity.java:53–56、747–762`；`bridge.cpp:192–193、232–233`；`tests/Bridge.java:16–17、173–180、230–253` | 未执行。所列是同主题的主机断言 |
| 12 口型同步与 Android 音频回调 | TV-12-01…TV-12-12 | `VoiceEnvelope.java`；`PcmEnvelope.java`（非编译输入）；`tests/VoiceAudioTest.java`；`tests/media_host.py`（`targeted0-media`，24 组 169 断言）；`bridge.cpp:36–42、83–108`；`game.cpp:891–905、953–961`；`audio.h:9–16` | 未执行。记录来自模拟的 MediaPlayer 和 Looper，不是 MediaCodec、OEM 或真机同步 |
| 13 第一章 PC 一致性与原版 UI | V01…V12 | `reports/P23-play.json`；`targeted0-host` 189–208 行；`targeted-play0`；`bridge.cpp:265–276` | 未执行。S01–S15 没有截图；G 见上表 |
| 14 Android 性能与生命周期 | PERF-01…PERF-10 | `MainActivity.java:1155–1162`（诊断字段）；`targeted0-media` 的超时、失焦与所有权断言；`MainActivity.java:259–264、1075` | 未执行。没有手机性能采样 |

### 第二轮修正的首败现场

复测版之前保留的失败记录，入口与结果见 [STATUS.md](../STATUS.md) 顶部的对照表：`build/p23-touch-ui.cHLxghrr/`、`build/p23-audio-owner-fix-first/`、`build/p23-jni-contract-local/`、`build/p23-recheck-AyQD8C/`。首包对照副本在 `build/p23/first-4460cb13/`。

## 有决定意义的独立复核事实（8 项，修正前快照）

1. **回退基线通过静态逐项复算。** higu-runtime/build/rollback-p22-826c70d7/manifest.json 中 98 个登记文件逐个按 SHA-256 比对，结果为 **98 required; mismatches: []**。APK 登记摘要为 826c70d7b30ef6dff5db45e3b36bb74adb69a9d55c23b2f313c9b16353c2df5f，与最新交接一致；这只验证已存在副本，不是构建、验签或设备运行。另有旧 v1 回退目录，不应混称为 P22 副本。

2. **当前手势实现与最新硬语义直接冲突。** 单指存在 215ms 延迟且双击进菜单；多指路径置 multi 后抬起不发右键；滑动方向不区分；send() 的 active/modal 门禁可吞 hold(false)，存在在途 op=12 竞态。源码入口：FrameControls.java:12-49、MainActivity.java:188-215,243-245,410-419,443-466；旧 Controls.java 断言仍把双击单指当菜单，故其旧通过记录不能证明 P2.3 手势通过。按交接 HANDOFF…:8-24,106-113，两指同步点是右键，三指是独立 Ctrl 强制加速，角落菜单仅宿主级。

3. **PC 右键分支与标题按钮顺序已有本机静态证据，报告 11 的“未核”标记不能当结论。** 对安装版第一章 Assembly-CSharp.dll 用本机 `make_profiles.py` 的只读 PE/IL 读取路径核到 `StateNormal.InputHandler`：先读 `RightClickMenu`，真走 `SwitchToRightClickMenu`，假走 `SwitchToHiddenWindow2`（IL 036d/037a/0387）；另核 `TitleScreenButton.OnClick` 字面顺序 `0-Start,1-Load,2-Config,3-CGGallery,4-Exit`（#5846），`TitleScreen.Enter` 按通关标志选 BG1/BG2 并看最高章节标志（#5844），`StateTitle.InputHandler` 直接返回 false（#6360）。GameSystem.cs:560-573 直接显示隐藏消息窗会弹回并恢复等待/立绘；:592-598 建立隐藏窗；`StateHistory.cs:31-40,55-76` 关闭历史弹栈并恢复消息窗、上下滚动。以上是静态源码/IL，不是 PC 运行或截图；报告所称按钮精确坐标、图像像素、全部状态视觉和打字竞态仍未证实。TV11 JSON 仍未执行。

4. **标题流程的关键顺序和两条 OP 条件路径不可合并。** 本地第一章记录 reports/P1-play.json:139-151 及交接旧基线注明冷启动先 LanguagePrompt，再 OpeningQuestion，再 Title；报告 13 自己在 ZIP:15-32 也作了顺序勘误。静态 P1-opcodes.csv 可见 OpeningQuestion 在 &opening.mg、TitleScreen 在 flow.mg/Title、ModPlayMovie 在 OpeningLaunch（对应记录行 20/71 等，版本列不同）。OpeningLaunch 与 OpeningStory 的电影触发受不同 GVideoOpening 条件控制；报告 13 的流程图把条件入口表述成单一路径，故 S06/V08 的一次模拟不能覆盖两条分支。可用的既有主机轨迹只覆盖其记录的样本路径，不代表每种设置均实际执行。

5. **实时 PCM 口型是硬门；主机与模拟证据没有证明手机同步。** 工作副本 JNI 音频 level() 恒为 0（android/jni/bridge.cpp:68-77），画面取静态帧逻辑在 bridge.cpp:169-225；Android Java 仅有 MediaPlayer 生命周期桥（Bridge.java:109-203）。桌面 C SDL mixer 的峰值实现不是 APK 包含路径（tools/sample.py:31-46 编译白名单未含 SDL renderer/audio_mixer）。报告 12 对 A 的对照是 50ms 窗、全交错样本的正峰、严格阈值 >0.3/>0.7；工作副本 C 的桌面代码则是绝对峰并用 0.12/0.35，且 i+=2 只采一侧（runtime/mg/src/audio_mixer.cpp:12-23,53-62,84-91、renderer.cpp:401-413）。不能把 C 算法或报告建议说成 PC 规则，也不能把任何一个阈值/窗口写成 Android 已验收。报告 12 对 PC 历史/读档重播路径本批由本机安装版 IL 直接复核：#6599 HistoryTextButton.OnClick 调 PlayVoices，#6985 PlayVoices 调普通 PlayAudio，#6875 LoadGame 调 DeSerializeCurrentAudio，#6965 的反序列化也调普通 PlayAudio；现场 LS 分支另见 #6832。当前 Android 历史只导出文字（bridge.cpp:118-123），读档路径见 save.cpp:307-343；PC 重播非现场 LS 与 Android 实际回放仍是不同证据层，不可把报告建议当已实现。

6. **channel=8 是必须留档的第一章反例，不能按建议过滤掉或伪扩槽通过。** 报告 12 的主机静态扫描记录第一章 onik_001 一条 channel=8、flag=true 的可解码语音；工作副本 commands.cpp:185-193 将 channel 映射到 voice base 后以 slot >= kSeBase 丢弃。固定槽布局为 BGM 0–5、语音 6–13、SE 14–21（audio.h:9-23）。PC 声道映射细节在报告中来自 A 源码静态 IL，但同一映射可能与 SE 槽 14 重叠；具体播放/抢占听感未在本次运行验证。应把这作为隔离测试和兼容决策，不放宽边界、不删素材来宣称通过。

7. **报告 13 的 S/G 是目标清单；原版 UI 与截图仍未验收。** 当前首页/游戏面板是过渡实现（MainActivity.java:79-108,292-345），状态返回及历史入口也未形成报告建议的完整父状态栈（MainActivity.java:287-291,401-409）。P22-index.md:1-17 的历史主机和桌面 JNI 结果仅属各自层级；不能证明 PC 像素布局或 Android 真机画面。S01–S15 涉及截图、比例与多状态对照，均未在本次产生截图。G01–G12 是 Go/No-Go 门禁，不能因条目已写入报告而计通过；尤其 G05 仍被恒零 level 直接否定，G07/G11/G12 真机证据未确认。

8. **真实工具命令有覆盖/副作用，报告中的测试命令不适合本次只读复核。** tools/host.py:61-90 会重建 profile/build、执行 CMake/CTest/JVM；加 --data 还执行真实数据回归并写入 local/、build/jni-test。tools/sample.py:22-61 会编译、签名并以 tmp.replace(target) 覆盖 build/sample/higu-debug.apk。即使只做验包，tools/verify_apk.py:53-59,66-69 会覆盖 reports/P2-signed.md。tests/media_host.py 会写入 build/glm-media 和 media-host.log（:1087-1102,1166-1167）；Controls/桌面 JNI 入口亦会创建输出目录或档案。未来如另行授权隔离验证，须把所有输出定向到新的隔离副本并先确认脚本的目标/临时路径；本次未运行这些命令。

## S 截图清单与 G 停止门禁逐项状态（修正前快照）

**此表是修正前快照。** 表内源码行号和“当前代码静态反证”等判断对应复测版之前的工作副本，例如 G03 的“延迟/吞多指”和 G05 的“level 恒 0”在复测版中已不成立。表格原样保留，不再逐格修订；逐项现状见上方“G01–G12 证据入口更新”。S01–S15 至今没有任何截图。

下表逐项登记 ZIP 报告 13 的完整 ID 范围。所有 S/G 都是报告提出的验收规格，**本批未执行，验收状态一律 unconfirmed**；标注“静态反证/部分证据”表示只能核到当前代码事实，不能抵作验收通过。

| ID | 项目 | 本批可核的入口/证据 | 验收状态 |
|---|---|---|---|
| S01 | 冷启动标题与片头顺序 | flow BrandLogo/Title 静态 MG；P1-play 历史轨迹 | unconfirmed；轨迹只覆盖记录路径 |
| S02 | 首次语言选择及开场选择 | `flow` 130/183；`&opening` Select 461 | unconfirmed；未交互截图 |
| S03 | 标题按钮与回退 | PC IL #5844/#5846/#6360；Android MainActivity.java:292-345 | unconfirmed；PC 有静态顺序，视觉/交互未测 |
| S04 | 章节预览继续/返回 | `flow` ChapterPreview 5765、Game/Title 调用点；MainActivity.java:292-345 | unconfirmed |
| S05 | 章节结束与回标题 | `flow` ViewChapterScreen 1666；Game::uiDone | unconfirmed |
| S06 | OpeningLaunch 条件 OP | `&opening` 条件 645、ModPlayMovie 696 | unconfirmed；条件为 GVideoOpening >= 3 |
| S07 | OpeningStory 条件 OP | `&opening` 条件 725、ModPlayMovie 815 | unconfirmed；条件为 GVideoOpening >= 2，不能与 S06 合并 |
| S08 | Tips/Extras 分派与回退 | `flow` ViewTipsDisplay 1606/1666/1726；MainActivity.java:292-345 | unconfirmed |
| S09 | Choice 选择回流 | Game::uiDone Select，MainActivity.java:292-345 | unconfirmed |
| S10 | Config 父状态与恢复 | PC IL #5846 SwitchToConfig；Android MainActivity.java:311-345 | unconfirmed |
| S11 | Save/Load 父状态、存档有效性 | save.cpp:28-51,143-151,307-343；PC IL #6875 | unconfirmed |
| S12 | History 滚动/关闭/语音 | PC StateHistory.cs:31-40,55-76；Android MainActivity.java:287-291 | unconfirmed；没有 Android 视觉/回放验收 |
| S13 | ADV/NVL 三种布局 | init MG 2398/2504/2589、SetGuiPosition 2693；ScenePainter.java:133-175 | unconfirmed；只有静态参数 |
| S14 | 16:9/20:9/4:3 舞台与覆盖层 | FrameControls.java:66-72、ScenePainter.java:60-77、MainActivity.java:243,346 | unconfirmed；纯 Viewport 旧断言不等于像素截图 |
| S15 | 运镜/遮罩/淡变/多层场景 | `onik_000` 静态扫描：DrawSceneWithMask 11488，四 MoveBustshot 下一 PC 350–353 | unconfirmed；主机日志 panPc=353 不是 Android/PC 像素对照 |
| G01 | PC 参考入口/流程基线 | 本机第一章 PC IL #5844/#5846/#6344/#6360；`flow`/`&opening` 静态 MG | unconfirmed；部分静态事实已证，运行与截图缺失 |
| G02 | UI 状态栈及返回语义 | Game::uiDone，MainActivity.java:401-409；PC StateHistory.cs | unconfirmed |
| G03 | 输入边沿及两指右键 | FrameControls.java:12-50、MainActivity.java:443-466；Controls.java:19-38 | unconfirmed；当前实现静态反证 P2.3 手势要求 |
| G04 | 三指强制加速隔离/释放 | Game::setForceSkipping game.cpp:210-219；JNI op 12；Activity send 门禁 | unconfirmed；释放竞态未实测 |
| G05 | 实时 PCM 口型 | bridge.cpp:68-77 level 恒 0；Bridge.java:109-203 无 PCM 取样 | unconfirmed；当前代码静态反证硬门 |
| G06 | 语音槽、角色层绑定与停止 | commands.cpp:185-193；audio.h:9-23；首章 channel=8 样本 | unconfirmed；槽冲突/端到端未测 |
| G07 | 手机与 PC 同步/视觉验收 | P22-index.md 历史层级；本批无设备 | unconfirmed；没有手机截图或同步数据 |
| G08 | 读档/历史/音轨回退 | save.cpp:307-343；PC IL #6599/#6875/#6965/#6985 | unconfirmed；PC 普通重播路径已静态核到，Android 未实现/未测 |
| G09 | SAF/资源缺失和回退 | TreeData.java、assets.cpp:106-135、ScenePainter.java:101-125；storage_host 仅本地文件模拟 | unconfirmed；provider/OEM 未测 |
| G10 | 生命周期、影片与音频焦点 | MainActivity.java:351-431、Bridge.java:77-243；media_host 假播放器 | unconfirmed；真实 VideoView/设备未测 |
| G11 | 性能、帧预算与内存 | report 14 PERF-01…10 是目标；本机无外部 adb | unconfirmed；无手机性能采样 |
| G12 | 最终发布/真机门禁 | verify_apk.py 只验静态 APK；本批未安装 | unconfirmed；不得由签名/对齐代替真机通过 |

## 分类结论与未证实项

- **源码静态事实**：当前手势延迟/吞多指、JNI level 恒零、当前菜单简化、历史数据字段、工具写入/覆盖路径及回退副本哈希核对。
- **主机**：P1/P22 历史报告有既有主机回归记录；本批没有执行。报告 12 的素材解码汇总是主机侧静态数据检查，不等于实时播放。
- **桌面 JNI**：P22 历史报告记录过桌面 JVM/JNI；没有重跑，也不是 Android Canvas 或原版 PC 实机。
- **模拟 Android**：旧 media_host 是 Java 假 MediaPlayer/Looper 等模拟，测生命周期断言；不测 MediaCodec PCM、真实位置、VideoView 或 OEM。
- **模拟器与手机**：未找到工作区外 SDK adb（PATH 与常见 SDK 路径均无），所以没有执行 `adb devices`，可用设备数量为 unconfirmed；也没有模拟器记录。真机/手机截图、性能、SAF provider、焦点和 P2.3 口型端到端均未证实。不得将主机、桌面 JNI、模拟 Android 代称手机通过。
- **报告转引**：参考 A/B 与 AOSP 的未直读结论保留“转引”；报告提出的工程建议、阈值、时限、UI 清单、JSON expected 均不是验收结果。
- **修正后（2026-12-26）的变化**：上面“主机”“桌面 JNI”“模拟 Android”三条里的“本批没有执行”“没有重跑”只描述 12-25 的只读复核。统一流程随后在 23:40–23:41 跑完这三层，结果见“修正后更新”和 [STATUS.md](../STATUS.md) 顶部：CTest 9/9，桌面 JNI 走真实第一章，媒体模拟 24 组 169/169。三层的性质没有变：桌面 JNI 的语音状态与焦点由 stub 注入，媒体模拟仍是假 MediaPlayer 和 Looper。“模拟器与手机”一条不变，至今没有任何设备记录。

## 回退与后续证据入口

P22 回退独立副本为 build/rollback-p22-826c70d7/，本次已逐项核对 98 项无不匹配。若后续获准实施且出现首败，应保留失败现场与日志，按副本记录逐项回退；不从固定上游覆盖工作副本，不覆盖旧回退、签名材料或用户数据。复核入口以本索引中的源码路径、reports/P1-play.json、reports/P1-opcodes.csv、reports/P22-index.md 和最新 HANDOFF 为准。所有本批执行状态只说明本次确实运行过的只读哈希核对；未执行测试均为未运行。

**2026-12-26 补充。** 复测版是 `build/p23/higu-debug.apk`（`ec232638…f485`），首份 P2.3 留存在 `build/p23/first-4460cb13/`，源码指纹在 `reports/P23-source-sha256.json`（95 条，另列 `apk_sha256`）。P2.2 主包哈希未变；回退副本 `build/rollback-p22-826c70d7/` 的 98 项本次没有重算。`tools/sample.py` 现在以 `build/p23/higu-debug.apk` 为目标并用 `tmp.replace(target)` 覆盖，`tools/verify_apk.py` 现在写 `reports/P23-signed.md`；上方“事实 8”所写的 P2.2 目标是旧值。装机步骤尚未执行，执行时覆盖安装，不要卸载或清数据。获准实施后如出现首败，仍按保留现场、再按副本 manifest 逐项回退的顺序处理。
