# 《寒蝉鸣泣之时》A+ 运行时开发交接 · 第一章调试样片之后

2026-12-13 · 北京时间 · 第 2 份独立交接 · 适用于新对话附带 Gemini 03–10 八份核查报告的场景

**接手点在 P2.2。** 第一章真实 YCX 数据已经能由独立 C++ 运行时从正常入口执行。六档主线自动推进和指定点的跨进程读档验证通过。已生成单独包名的 Android 调试 APK，完成离线检查。**没有手机或模拟器上的启动、授权、声音、画面和触控验收记录。** Android 目前只开放本机第一章。第 6、7、8 章有五个主机片段用例，其余章节只到静态检查和 C++ 解码。

新对话先读第 0–3 节即可开工。处理具体问题时按需读后文和对应源码。当前工程在 `higu-runtime/`，文内链接相对该目录。即便作为单独附件阅读，也可按第 1 节的绝对路径定位。原始路线计划中“尚未创建工程，从 P1.1 开始”是历史状态，已由本文件更新。

## 0. 可直接粘贴到新对话的开工指令

> 请读这份《寒蝉 A+ 运行时开发交接》和我附带的 Gemini 03–10 八份报告，在原工作区 `higu-runtime/` 接续 P2.2 实施。路线已定，无需重新选型。先核对 `STATUS.md`、主包和工作副本是否有新变化，按报告编号建立简短的证据和用例索引。别把八份全文反复灌入主上下文。主模型负责技术决策、合并、验收和交接。需要大量阅读的辅助任务可以用 Start Plan 的 GLM-5.4 最高思考档，或 `magpie/gpt/gpt-6.2-sol`。不要恢复旧 Workflow、旧子会话或旧的逐句文本修复。PC 数据、旧工程、旧包和签名材料保持原状。
>
> 有设备和相应操作授权时，优先验证现有第一章调试包的冷启动、SAF、第四日音画、存读档和片头。没有设备也继续推进。先将报告 02 中的 11 组用例与现有运行时对照，优先补真实会影响中文显示、快进和存读档的测试，再按 03、04、05、10 的证据修复已确认差异。06–09 同步梳理，按真实样片需要实施。每批先保留基线和复现失败，再改动、回归、记录。保持已有六档主线和跨进程读档证据。请实际开发，别只输出报告摘要。每轮维护 `higu-runtime/STATUS.md`，说明通过、失败、未测、下一步。

## 1. 工作位置、边界与选择

| 项目 | 接手时的实际情况 |
|---|---|
| 工作区根 | `D:\Galgame\寒蝉鸣泣之时\安卓移植版1`，Windows 11 x64，Git Bash。工作区根和新工程根都没有 Git 版本历史 |
| 唯一开发目录 | `D:\Galgame\寒蝉鸣泣之时\安卓移植版1\higu-runtime`。日常进度看 [STATUS.md](STATUS.md) |
| PC 数据根 | `D:\Galgame\寒蝉鸣泣之时`，即工作区根的 `..`。每章安装为 `寒蝉鸣泣之时：1鬼隐篇` 至 `寒蝉鸣泣之时：8祭囃篇`，冒号为全角。其他章依次为绵流、祟杀、暇溃、目明、罪灭、皆杀 |
| 第一章导入根 | `D:\Galgame\寒蝉鸣泣之时\寒蝉鸣泣之时：1鬼隐篇\HigurashiEp01_Data`。脚本和媒体在其 `StreamingAssets` 内，另有 `tips.json` 与 `Managed/Assembly-CSharp.dll` |
| 原方案 | [工作计划与首次勘测](../HANDOFF-寒蝉-A+安卓运行时-工作计划与交接-20261213.md)。保留其 P2–P4 范围、PC 基准、资源差异及发布要求 |
| 上游检出 | [VN Player v0.4.1](https://github.com/abdurrahmakar-png/vn-player/tree/ba5c17739db8b214656ed99c994a7b9dc7cb7d79)，`upstream/vn-player/`，HEAD `ba5c17739db8b214656ed99c994a7b9dc7cb7d79`，交接复核时检出干净 |
| 参考源码 | 工作区 `tools/higurashi-assembly/` 在 `c6b8d537f89130bc606691b09d8792167d628ce2`。另一个公开历史参考为 `16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7`。参考行为要结合分章 DLL、脚本和实测核对 |

用户已确认 PC 八章通关，未发现明显问题。第 1–7 章为 YCX，8 为雪原署名的同人仿 YCX 风格汉化。以这批已安装数据为目标。出现未命中路径时先核对条件分支和资源搜索顺序，暂不替换标识符、不改剧情、不推断 PC 有错。

- A+ 路线使用小型 Android 应用、用户自备已安装 PC 数据、专用 MGSC 解释器和逐步补齐的 07th Mod 功能。安卓存档独立。没有承诺 PC 或旧 Ren'Py 存档互通。
- 仅改 `higu-runtime/`。保护旧分支 `分支-小包存档与质量门禁-20261127/`、旧版 `work/`、`output/`、旧 APK、基线及签名。不要运行 PC 游戏、补丁安装器，或把任何脚本、媒体、DLL、私有存档发给外部模型。DLL 本地只读哈希和静态元数据。不要上传、推送或公开发布。
- 私有测试现场、调试密钥和工具链在 `local/`。`build/` 有构建中间件、失败记录和回退产物。不要整目录打包外发。外部下载及解压使用独立空目录，脚本另放。读取外部数据时用 `python -I -B -X utf8`，路径显式传参，禁用 `-O`，否则断言失效。
- `runtime/mg/` 才是改造后的工作副本。上游仅作固定对照，避免用上游重新复制覆盖现有适配。上游 README 说明整体按 GPL 分发，单独 MG 子集及依赖许可、署名和源码提供义务仍须在公开分发前核清。

## 2. 下一轮建议顺序

### 2.1 开始后先做的三件事

1. **保全当前版本。** 查看 [源码指纹](reports/P2-source-sha256.json) 和 [签后验收](reports/P2-signed.md)。主包与指纹见第 4 节。先确认新对话期间有无用户新改动，别按旧指纹自动还原。若要改代码和重打包，先将这轮的源码、配置、报告与主包按版本另存到新工程内的独立回退目录。记录文件范围，排除私有数据、密钥和上游下载。`sample.py` 成功时会更新固定交付路径，`verify_apk.py` 会改写签后报告。
2. **核对 8 份新报告。** 用户计划在新对话同时附上 03–10。本次交接时本地只有 01 和 02，尚未读取 03–10 的结论。检查附件和根目录，按标题及编号匹配，避免重名或旧版混用。按第 3 节提取差异、证据和用例。未收到的编号列明，能继续的任务先做。
3. **优先现有 APK 的真机基线。** 如果用户已经试过，先获取设备、系统、步骤、错误信息和菜单中的脚本名及 PC。无设备时立刻推进主机回归、文本和 Android 生命周期问题。不要用“等待真机”结束可在本机完成的工作。

### 2.2 建议的第一批可合并改动

- 把 02 的 TV-01 至 TV-11 逐项映射到“参考 A / 参考 B / 固定上游 C / 当前工作副本”。先做能自动断言的最小文本状态用例。推荐新增独立 `tests/text_flow.cpp` 和 CTest 目标。测试只用自造短文本。重点含 0–4 模式、空名空文、半角标点、实际换行与字面反斜线 n、打字首击、清屏、子脚本内读档后返回。记录改动前首先失败的用例。
- 查实际已选 MG 使用哪些模式和格式。`game.h` 的 `windowLayout()` 只看 `advMode()`，`commands.cpp` 临时 NVL 只改局部标志，JNI 也只把 `advMode()` 传给 Java。需要同时核对布局、`GLinemodeSp`、读档及切回行为。不要让临时 NVL 无意改变脚本按全局 `GADVMode` 求值的结果。真实 `ModEnableNVLModeInADVMode` 只见于第 3 章 `tata_014.mg` 的一次调用，操作编号偏移 45625。第一章回归覆盖不到它。
- 对照 `text.cpp` 的补空格和换行处理。原版 English 槽作为当前显示语言时，参考 A 未走后台英文补空格分支。当前 C++ 会在上一段以部分 ASCII 标点结尾时给下一非空段加前导空格。先用 `P.` 加 `Q`、`P.` 加 ` Q`、中文加半角标点的测试，再看实际脚本。不对真实剧情做逐句修补。
- `LineMode` 当前只有 0–3，参考 A 还含 4。若补 4，同时查 `waitText`、`click`、`save.cpp` 对模式范围的校验和自动模式。不要只加枚举。`WaitForInput` 与 `Normal` 的清屏回调有别，确认手动、自动和快进时的不同路径。
- `saveAtClick()` 已保存当前页和下一指令，恢复测试通过。保留该基线，先明确“显示停稳页后继续”与“从当前句重打、重播语音”的差别。决定重播策略时，把恢复动作和新的剧情语音请求分开计数。增加“先存、改全局设置、再读旧档”的用例，区分全局设置与剧情状态。改存档格式或指令位置含义时做明确版本处理，保留可拒绝和可回退路径。
- Android 首批优先处理可证实的启动、点击、后台恢复、媒体叠播或卡顿。核对 `Bridge.java` 的同步 `MediaPlayer.prepare()`、`MainActivity` 忙时延迟重发输入、电影回调和生命周期的竞态。以上是待测点，目前没有真机故障记录。给每项写复现或模拟验证后再改。

### 2.3 后续范围与停止条件

- 每批完成后跑第 7 节相应用例，保留失败位置、最小修复与复测。修复影响剧情语义时，复跑第一章六档和五个跨章片段。为预期变化附证据，避免只改断言使其通过。
- P2.2 接下来还要验证第 8 章 `flow`、`_kakera01`、`_kakera09` 碎片往返，第 6 章 `_tsum_024_1` 或第 4 章 `hima_003_03` 的真实选择与选项前读档。先对照报告 08/09 并用实际脚本确认入口。第 7 章跨目录已有主机证据，仍缺设备回归。
- P2.3 的样片验收需要设备上确认授权持久化、字幕与等待、图层、音轨、选项、碎片、OP 跳过、历史重播、快进停止、后台及重启读档。达到后再扩章。P3 继续补 Mod 和章节专属行为，P4 按 1 → 6 → 8 → 7 → 4 → 5 → 2 → 3 推进整章及发布前回归。暂无可靠完成百分比或总工期。

## 3. Gemini 报告接收与协作方式

### 3.1 已收到的两份

**[01 音频与语音调用链](../技术核查-07thMod音频与语音调用链-20261213.md)** 已部分落地。核对过本地参考 A 的 BGM 分流、注册和切换。普通 BGM 写入各流，Mod 指令按目标流记录。流不匹配时不播放、不淡出、不等待。`GAudioSet` 为 1 起始的预设标记，目录 `GAltBGM` 与流程 `GAltBGMflow` 分开。当前工作副本已实现基础分流、跨流记忆、预设切换、存档恢复和 10 项专项测试。设备端淡变曲线、同曲重播的版本差异、安装检查、语音自然结束与读档重播、口型和历史重播尚需核对。没有证据支持自动改写 `org/`、`ps2/`、`ps3/`。

**[02 文本显示与读档边界](../技术核查-02-07thMod文本显示与读档边界.md)** 含合法 JSON 数组 TV-01 至 TV-11，已解析数量并对照一部分参考 A 源码。GLM-5.4 最高档做过只读交叉核对。空名增加空行需要没有续写且实际 `NameFormat` 含换行。`OutputLine` 的日文槽与 `OutputLineAll` 处理字面换行，英文槽在该命令层未见同样转换。实际编译脚本如何编码仍须抽查。参考 A/B 在历史推入时机等处不同。报告中的 C 是固定上游，当前 `saveAtClick()` 已改变页首重放逻辑。**11 组用例尚未全部变成可执行测试，报告 02 后未据此改写已交付运行时。**

### 3.2 用户将在新对话交回的八份

[提示词索引及预期报告名](gemini/README.md) · [提示词 ZIP](gemini/Gemini-03-10.zip)。以下只表示任务范围，不预设报告结论。不要再让用户重复跑已有报告。

| 编号和主题 | 首先对照本地实现 | 优先验证的输出 |
|---|---|---|
| 03 立绘背景与资源回退 | `assets.cpp`、`TreeData.java`、JNI `frame()` | 目录与后缀的查找顺序、背景独立开关、切换和缺图，第四日三套立绘路径作对照 |
| 04 口型与历史语音重播 | `commands.cpp`、`audio.h`、`text.cpp`、`Bridge.java` | 角色和声道绑定、频谱、静态立绘缺帧、旧回调、历史语音队列。当前 Android 音量级回调为 0 |
| 05 已读快进与自动推进 | `game.cpp`、`mgfile.cpp`、`memory.cpp`、`save.cpp` | 已读键、跳过约束、未读停下、同一帧多输入、快进和自动的等待顺序 |
| 06 坐标图层与转场 | `scene.cpp`、JNI 图层、Java `Stage.onDraw()` | 坐标和优先级、遮罩、滤镜、缩放、动画中断。固定上游 `renderer.cpp` 不参与当前 APK 绘制 |
| 07 Tips 章节菜单与进度 | `game.cpp` 的 `loadTips/uiDone`、Java `scriptMenu()` | 返回码、解锁、列表关闭和重入、已读持久化。第一章读到 20 条 Tips 不等于已验证菜单 |
| 08 第七八章碎片与跳转 | `profiles/ep07.tsv`、`ep08.tsv`、`game.cpp` 调用栈、`commands.cpp` | `ShiftSection`、`JumpScriptSection`、碎片 UI 与进度、显式 `Return` 操作和命令类型 0 的区别 |
| 09 选择分支变量与随机数 | `game.cpp` 的 `eval/step/uiDone`、`memory.cpp`、`commands.cpp` | 选项索引与返回值、遮蔽和作用域、随机区间、读档改选。静态 `Select` 17 次，`GetRandomNumber` 只见第 6 章 `_tsum_003_3` |
| 10 Android 媒体生命周期与音频焦点 | Java `Bridge`、`MainActivity`，JNI `Host::Audio` | 同槽异步抢占、焦点和中断、SAF 不可定位流、影片结束/跳过/错误只恢复一次、系统 API 差异 |

建议把报告处理结果记成简短表格，每项含编号、版本与方法、实际代码位置、是否适用于本机、最小测试、当前结果、下一步。优先提取每份前三个结论和测试数组。把可解析的 JSON 与已自动执行的测试分开统计。若缺依据、用例冲突、A/B 不同或与私有版本不符，保留待核并标出区分它们的最小实验。避免无区别采纳“已证实”标签。

### 3.3 任务分配和上下文控制

- 主模型负责架构、决策、代码整合、运行验收、对用户汇报。用户希望控制主对话的上下文和花费。尽量由确定性工具先做计数、索引与摘要，主模型只读关键分歧和失败现场。不要逐章倾倒台词、全文日志或重复全部报告。
- 原 `magpie/a/gpt-6.2-sol` 已被用户告知额度用尽，用户要求切到 `magpie/gpt/gpt-6.2-sol`。用户另授权 Start Plan 的 `account:bigmodel-start-plan/GLM-5.4$max`，GLM 使用最高思考档。适合查证据、枚举、测试设计和重复性核查。需要指定模型时先核实当时可用的精确 ID，不要声称普通代理自动选中了指定模型。
- 建议按 03+06、04+10、02+05、07+08+09 分组只读核查。给辅助任务明确输入、输出、可写路径和停止条件，不再派生子代理。需要实现时让一个文件只有一个写入方。等待终态后由主模型收口并复测。权限审批、超时和额度不足是不同情形。
- 上轮原 SAF 对话与接手对话已空闲。此前原对话两个只读 Explore 子任务元数据仍标 `running`，仅见停滞提醒，原计划模式拒绝了停止请求。未确认其物理结束或持续计费。它们不承担现有开发，无需恢复。不要改客户端内部状态。另一个辅助构建在中断后仍有文件落盘，造成同包名不同签名，处理见第 4 节。不要恢复旧 Workflow。

## 4. 第一章 Android 样片与签名注意事项

**当前交付 [build/sample/higu-debug.apk](build/sample/higu-debug.apk)** · [安装和工具版本](reports/P2-build.md) · [签名、清单、ELF 与 CRC 检查](reports/P2-signed.md)。应用名“寒蝉 A+ · 鬼隐测试”，包名 `org.higurashi.aplus.lab`，versionCode `1`，versionName `0.1.0-p2`，仅 `arm64-v8a`，最低 API 26，目标 API 35。体积 1,487,321 字节，约 1.42 MiB。无商业素材，需用户自备数据。

| 用途 | 主交付包 | 另一个辅助调试包 |
|---|---|---|
| APK 位置 | `build/sample/higu-debug.apk` | `build/android/higu-debug.apk` |
| 脚本 | `tools/sample.py` | `tools/android_build.py`，此次开发不要混用 |
| APK SHA-256 | `d1ff6a5af947857418ec6002ca3572bce661f2c54d45a00178496bb3694591fa` | `94aa593c46ad335c1ec14aa48d1d38d48b7392c40a7e48b7b3f2fe4ee1de64e3` |
| 证书 SHA-256 | `bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc` | `233f7096a16e4f1e4b9b887caee6e9e7d3a81b9c3cd19e1db603e106b6ccc80e` |
| 密钥位置，仅本机保留 | `local/sample-signing/higu-lab.jks` | `local/android-tools/higu-aplus-debug.jks` |
| 记录 | `reports/P2-build.md` 和 `reports/P2-signed.md` | [P2-build-alt.md](reports/P2-build-alt.md) |

两个包的清单、资源表、原生库和 DEX 的 SHA-256 逐项相同，签名不同。**不能互相覆盖升级。** 未来先确认已装版本的证书。不要卸载、清数据或为解决冲突换签名。不得使用正式签名。主包另有本机相同字节副本 `build/sample/build-i5_fnhas/higu-debug.apk`，交接时已对比哈希。生成物目录名会变化，始终以哈希为准。`P2-source-sha256.json` 固定了交付时 82 个文件，不含后来补回的备用 `tools/android_build.py`。该脚本现独立写入备用报告。

### 建议的真机首测

1. 记录机型、Android、ABI、安装状态与可用容量。第一章完整 `_Data` 在本机约 1.92 GiB。按用户授权将其放到手机可选择目录，如 `Documents/HigurashiEp01_Data`。不要在 PC 输入目录打包或生成文件。调试应用保留独立包名及私有存档。
2. 首次开应用选中 `HigurashiEp01_Data` 本身，授予系统目录选择器只读访问。选错上级或 `StreamingAssets` 应明确失败。验证能核对 82 个脚本并冷启动。重开确认授权保留。撤权、目录移动、同名冲突、损坏和空间不足时验证错误提示及旧缓存保护。
3. 先用“第四日样片”快速复测 `onik_004` 首次停顿，下一条指令 PC 12。样片从初始化自动推进、选择默认菜单答案、跳过前段实际音画并在第四日恢复 BGM。默认语音等级 2。检查中文、旁白、语音、SE、立绘、等待、历史、ADV/NVL、四套音乐及三套立绘。切档必须在分支执行前。打字时首击和停稳后点击各测一次。
4. 在可保存的点击等待点存档，先连续推进作为参照，再退出重开读档。核对眼前的页、下一句、声音和从子脚本返回位置。普通开局与样片分别存入 `files/saves/ep01/<DataProfile.ID>/normal` 和 `.../day4`，每个模式一个手动槽 `01`，重存覆盖本模式旧档。用测试档，注意保留既有档。没有自动恢复保证。
5. 另从头启动，检查语言菜单、初始选择、标题、章节预览和 MP4 片头。实测 `&opening.mg` 两个 `mv01` 请求点偏移 694 和 813。测试自然结束、跳过、错误、返回键、后台恢复和进程结束后的重新打开。记录首个差异的脚本、PC、开关、动作、等待与实际结果。没有设备时此节保留待测。

## 5. 真实数据与已验证的结果

### 5.1 结构和来源

[输入报告](reports/P1-inputs.md) · [每个文件和版本指纹](reports/P1-inputs.json) · [选中来源 CSV](reports/P1-script-sources.csv) · [独立静态检查](reports/P1-static.md) · [C++ 对照](reports/P1-cpp.json) · [每章操作频次和首次位置](reports/P1-opcodes.csv)。

| 章 | DLL 摘要前 12 位 | 选中 MG | OutputLine / ModCallScriptSection / ModPlayVoiceLS | 覆盖证据 |
|---|---|---:|---|---|
| 1 鬼隐 | `39ff63420d53` | 82 | 16 / 127 / 130 | 六档主线、读档、主机 JNI 与 SAF 模拟、调试包 |
| 2 绵流 | `8948b6d49881` | 102 | 16 / 129 / 132 | 静态和解码 |
| 3 祟杀 | `2edcb0faf8c4` | 83 | 16 / 129 / 132 | 静态和解码 |
| 4 暇溃 | `3ad3b2b18fd2` | 42 | 17 / 130 / 133 | 静态和解码 |
| 5 目明 | `f94c1be93c84` | 103 | 17 / 132 / 135 | 静态和解码，单独验证元数据宽度 |
| 6 罪灭 | `31cd2e060c40` | 66 | 17 / 136 / 139 | 加两个主机片段 |
| 7 皆杀 | `098bbce3a81f` | 63 | 17 / 141 / 144 | 加一个主机跨目录片段 |
| 8 祭囃 | `8a22dd1e89c5` | 98 | 17 / 146 / 149 | 加两个主机片段 |

- 1,513 个 `.mg` 候选头、行表、块表范围有效。取中文合并集后 639 个文件走完整独立静态解析与 C++ 解码，操作共 645,731 次、105 个名称，含嵌套。1,413/1,413 个调用目标已定位。五类关键指令 `OutputLine`、`OutputLineAll`、`ModCallScriptSection`、`ModPlayVoiceLS`、`ModPlayBGM` 对照 313,029 处，其中 265,365 处纯字面，47,664 处含动态表达式。核对的是参数边界、字面字符串摘要、编号和计数，不能推出所有指令的动态效果。
- 第 1–7 章中文开时逐文件 `CompiledChineseScripts → CompiledUpdateScripts → CompiledScripts`。中文关和第 8 章用更新 → 基础。合并后来源为中文 497、更新 132、基础 10。不能只取中文主集 593 个。第 6 章更新为空，第 8 章以 English 槽显示中文。TXT 可供静态核查，不参与新解释器的真实数据加载。
- 前七章中文 MG 索引 497 条长度和 MD5 通过。第八章 96 条 MD5 对应 `Update/*.txt`。第二章源 TXT 索引有一条 `dummy` 无文件，记录长度 21，MD5 `63D9CE6C84AEB174FA6FB941D815D310`，已单列忽略项，未计入成功校验。第一章 `onik_004` 中文开取中文目录，关或单文件缺失取更新目录。损坏高优先级文件拒绝加载。Android 样片另外锁定第一章选中集合指纹，缺失引起版本变化时会拒绝导入。
- 8 份独立配置、7 种编号排列。第 5 章 MethodDef 行数 8192，注意元数据索引宽度边界。已核实 132 为 `ModCallScriptSection`、135 为 `ModPlayVoiceLS`、147 为 `ModPlayBGM`。早期报告曾写错，已更正并加测试。第八章 `ShiftSection` 与 `JumpScriptSection` 是早期少算的两处目标，分别指向 `flow/FragmentChapterDisplay` 块偏移 3672、`flow/Title` 偏移 559，执行语义仍需补齐。
- `P1-opcodes.csv` 的 `first_offset` 指向操作编号。顶层调用的 MGSC 命令起点通常比它早 2 字节。主机运行轨迹以数据段为基准，`文件/块:字节偏移:指令下标:栈深`。MG 行表索引、`LineNum`、操作偏移、宿主显示的下一条 PC、TXT 行号各自含义不同。

### 5.2 第一章真实运行

[六档与存档明细](reports/P1-play.json) · [最近一次全套主机日志](build/host-final.log)。第一章输入 ID `334a56418617e4da9ebbe2306c8d6ef4df784a737e8ff79c747be4b36a91d188`，由 DLL、选中的 MG 路径与哈希、tips 指纹计算。未对所有媒体做版本锁定。

- 正常测试从 `init → flow → OpeningQuestion → Title → ChapterPreview → onik_op → onik_000` 到前三日和 `flow/Day4`。首个 `onik_000` 清屏偏移 206，正文 277，英文槽中文和原始字节摘要一致。第一条有声请求偏移 10728，`ps3/s19/00/992600001`，后续文本偏移 10782。主机只记录音画请求和文件查找。
- `onik_004` 偏移 26330 的条件分支，0–1 档在 26465 调 `zonik_004_vm00_n01/dialog000`，此段没有语音。2–5 档在 26373 调 `zonik_004_vm0x_n01/dialog000`，请求 `ps3/s19/04/990400085`。两侧返回后首个主脚本文本偏移均为 26530。阈值只适用于这处脚本，不能推广到全章。
- `dialog020` 栈深 2 时，0–1 档保存下一条偏移 13485 / PC 298，2–5 档为 14310 / PC 309。新进程读档后第一条剧情语音 `ps2/04/990400088`，首条新文本分别为 13535 和 14360。跨子脚本返回并继续到 `onik_004` 偏移 40967 / PC 903。六档各自与连续运行比较 91 条记录完全匹配，含 41 次文本事件与 16 次语音请求。另测错误数据 ID 拒读。加载瞬间的 BGM 恢复被排除在新增剧情请求比较外。并未证明与 PC 原版的语音重播、历史、自动模式和每个动画帧一致。

| GCensor | 指令数 | 非空文本回调 | 语音请求 | 访问脚本数 |
|---|---:|---:|---:|---:|
| 0 / 1 各 | 66,303 | 13,862 | 4,648 | 28 |
| 2 | 66,304 | 13,862 | 4,649 | 32 |
| 3 | 66,313 | 13,865 | 4,651 | 31 |
| 4 / 5 各 | 66,313 | 13,865 | 4,651 | 28 |

各档独立空目录启动，默认选项并继续主线，均观察到 `GFlag_GameClear=1` 后回到标题。每档有一处空语音参数，非空语音路径未命中数为零，未识别操作为零。六条路径合计访问 35/82 个脚本，未覆盖全部 Tips、附加内容和互斥路径。该结果证明此批数据能由主机无界面执行，不构成手机通关。

### 5.3 其他五个主机用例与设备模拟

[跨章片段](reports/P2-slices.json) 使用固定版本指令窗口，重放各自 `init` 的资源注册，手工设置 English 槽、ADV、GCensor、BGM flow 后从指定偏移执行。**这些用例没有从其他章节的正常菜单开局。** 当前夹具将档位 3 配流 0、4 配流 1，后续应补交叉组合以分离两个变量的影响。

- 第 6 章 `_tsum_008` 从 116309 开始，流 0 请求 `yabaisemi`，流 1 请求 `semi_r`，两流均保留记录。3、4 档分别走 `vm00` 与 `vm0x` 的 `dialog002` 等，主脚本输出点 117275。
- 第 7 章中文 `flow/Game` 6260 调更新目录 `_mina_009_1`，返回 6284。最初 4 次音效未命中，重放实际 `ExtraSE:SE` 注册后全部命中。该演出片段没有文本事件。
- 第 8 章 `_mats_022` 从 341901 开始，3、4 档分别进入 `vm00` 与 `vm0x` 的 `dialog004`，命中 `ps3/s13/10/ds41100439`，各自文本摘要不同，返回后主脚本输出点 342471。五个片段未命中的音频请求均为零。
- `tests/storage_host.py` 在桌面模拟 `DocumentsContract`，使用实际 `TreeData.java`。验证 82 MG、tips、DLL 不缓存、懒查询、大小写与分隔符、缓存复用、缺失、损坏、冲突、撤权及保留旧缓存。私有缓存含标记约 3,919,071 字节。真实 Android 提供方的权限和性能尚未验收。
- `tests/Bridge.java` 用真实 `android/jni/bridge.cpp` 配桌面文件 URI 和无声回调。验证第四日 PC 12、销毁重开后读档、5 档、ADV、历史。四套预设的 `msys02.ogg` 依次命中 BGM、OGBGM、HouPlusDemoBGM、HouPlusBGM，第一套由 April2019BGM 回退。`sprite/me3_def_a1_0` 命中 CG、CGAlt、OGSprites 三处。没有验证实际像素、发声、焦点和嘴型。

## 6. 工程地图与故障线索

| 文件 | 关键入口及已知注意事项 |
|---|---|
| [game.cpp](runtime/mg/src/game.cpp)、[game.h](runtime/mg/src/game.h) | `startCompiled` 约 93 行是正式编译脚本入口。旧 `start()` 可编译 TXT，保留给上游测试。`click` 226、`waitText` 258、`step` 343、`requestBgm` 475、`selectAudioSet` 489。单步先推进 PC，再处理指令和回调 |
| [mgfile.cpp](runtime/mg/src/mgfile.cpp)、[script.h](runtime/mg/src/script.h) | 约 268 行显式传章节表，保留 MG 偏移，校验跳转边界和嵌套深度。默认上游表只适合对应版本与合成夹具 |
| [commands.cpp](runtime/mg/src/commands.cpp) | 输出、分支、菜单、画面和音频命令。首次使用 DLL 表卡在 `flow/Title`，修正 `ViewTips`、`ViewChapterScreen`、`ViewExtras`、`ChapterPreview`、`SetTextFade`、`SetGuiPosition` 六个枚举别名后恢复 |
| [text.cpp](runtime/mg/src/text.cpp)、[text.h](runtime/mg/src/text.h) | `TextBox::add`、逐字显示、历史与 `restore`。注意 `onTextLine` 返回的是命令文本，最终画面还经过姓名、拼接、富文本处理与 Java 布局 |
| [save.cpp](runtime/mg/src/save.cpp)、[memory.cpp](runtime/mg/src/memory.cpp) | `saveAtClick` 约 168、`load` 约 229。格式 2。手动档恢复点击等待、页面及下一 PC。`global.json` 独立。临时 NVL 专用布局、语音和历史等不能假定已全部恢复 |
| [assets.cpp](runtime/mg/src/assets.cpp)、[scene.cpp](runtime/mg/src/scene.cpp) | 大小写兼容、媒体路径回调和场景状态。Android 当前不使用上游 SDL 图形音频宿主 |
| [bridge.cpp](android/jni/bridge.cpp) | `Host::seekDay4` 约 71，`frame` 98，`open` 174。当前固定 `profileFor(1)`，JNI 返回 UTF-8 JSON，操作码与 Java 调用方需同步。检查点值 `-1` 正常、`-2` 读样片命名空间、非负值自动走到第四日 |
| [MainActivity.java](android/java/org/higurashi/aplus/lab/MainActivity.java) | 系统选目录、入口、HandlerThread、菜单、VideoView、生命周期、Canvas。片头使用 MP4，OGV 尚未接入。Tips 和章节 UI 有简化，快进和历史目前功能有限 |
| [Bridge.java](android/java/org/higurashi/aplus/lab/Bridge.java)、[TreeData.java](android/java/org/higurashi/aplus/lab/TreeData.java) | Java 媒体通道和缓存，`prepare` 65、`resolve` 137、`selectScripts` 167。读取 SAF 树，私有缓存只写高优先级选中的脚本、tips 和标识。匹配键要用不含目录的脚本名，缓存路径按规范清单保留目录。媒体按相对路径查找，不全局猜文件名 |
| [host.py](tools/host.py)、[verify_play.py](tools/verify_play.py) | 生成 `build/generated/profiles.h`，构建并运行真实用例。`verify_play.py` 成功后会生成 Android `DataProfile.java` 和 `P1-play.json`。不要手改生成物或让多个任务并发改写 |
| [probe.cpp](tests/probe.cpp)、[slices.py](tests/slices.py) | `new/load`、`finish`、`audit`、`sources`、`slice` 模式。审计日志只保留标识、路径、摘要。文本短摘要为 UTF-8 FNV-1a 64，文件身份用 SHA-256 |

[上游说明](reports/P1-upstream.md) 对照的是固定上游。[当前兼容清单](reports/compatibility.csv) 有 629 个分章记录，按 105 个实际名称归类为代码层已实现 49、部分 26、空操作 14、未识别 16。这是源码初筛，**不能用 49/105 估算整个项目完成度**。新增处理器后同步更新 `tools/coverage.py` 的本地差异和回归证据。

第一章静态集尚有 9 种空操作，涉及文字摆动、返回图标、画面控制时的窗口、文字淡入、两项成就、字号、描边和 `ModGenericCall`。其他章未识别的 16 项为 `ActivateScreenEffectForcedly`、`ChangeBustshot`、`DisplayWindow`、`DrawFragment`、`DrawSpriteFixedSize`、`FragmentListScreen`、`FragmentViewChapterScreen`、`GetRandomNumber`、`JumpScriptSection`、`Return`、`SetColorOfMessage`、`SetValidityOfLoading`、`SetWindowBackground`、`ShiftSection`、`StopFragment`、`Update`。先看真实脚本首次位置及是否可达，不把测试脚本或枚举名直接当成主线阻塞。

## 7. 复现命令和输出影响

所有命令从**工作区根**用 Git Bash 执行。`../*：1*/Hig*_Data` 在本机应只匹配一个目录。路径含中文及空格，必要时用带引号的绝对路径。不要从 PC 安装目录或下载目录启动解释器和构建工具。

**环境** · Git 2.54.0.windows.1、Python 3.12.10、dnfile 0.18.0、pefile 2024.8.26、JDK 21.0.12、CMake 3.31.6、MSYS2 MinGW-w64 GCC 16.2.0、Ninja 1.13.2。未安装 WSL 发行版。CMake 位于 `local/cmake/cmake/data/bin`。NDK r28c、API 35 r02、Build Tools 35.0.1 在 `local/android-tools/downloads` 的各自子目录。工具哈希和安装参考见 [主机报告](reports/P1-host.md) 与 [Android 报告](reports/P2-build.md)。

### 7.1 日常复测

```bash
python -I -B -X utf8 -m unittest discover -s higu-runtime/tests -p 'test_*.py' -v
python -I -B -X utf8 higu-runtime/tools/host.py --data ../*：1*/Hig*_Data
python -I -B -X utf8 higu-runtime/tools/crosscheck.py ..
python -I -B -X utf8 higu-runtime/tests/slices.py ..
python -I -B -X utf8 higu-runtime/tests/storage_host.py ../*：1*/Hig*_Data
```

预期 Python 22 项成功。主机打印 `Profile tables: 8`，CTest `unit` 42 项和 `audio` 10 项均通过。上游额外 `headless_onikakushi`、`headless_onikakushi_compiled`、`mg_roundtrip` 因没有引入对应数据未注册。`--compiled` 会重编 TXT，不能作为现成 YCX MG 的运行证据。`host.py` 不带 `--data` 只重建并跑 CTest。若生成器打印表数 1，可能走了缺表时的第一章预备表，不应作为分章验收。

主机建在 `build/native`，目标包括 `mg_unit`、`mg_headless`、`higu_probe`、`higu_audio`。从 `higu-runtime` 工程根配置 CMake，直接以 `runtime/mg/tests` 为根会触发 MinGW 中文对象路径问题。`local/P1.4 真实数据 *` 每次新建现场，`0`–`5` 子目录里有 `new.tsv`、`load.tsv`、存档，`finish*` 有整章记录。`crosscheck.py` 和 `slices.py` 依赖 `local/static/static-summary.json`。若缺失，请先做 7.2。主机 JNI 检查依赖本地 `JAVA_HOME`。

### 7.2 数据或提取逻辑变化时重建

```bash
python -I -B -X utf8 higu-runtime/tools/inputs.py --pc-root ..
python -I -B -X utf8 higu-runtime/tools/make_profiles.py --pc-root .. --profiles higu-runtime/profiles
python -I -B -X utf8 higu-runtime/tools/static_mg.py --pc-root ..
python -I -B -X utf8 higu-runtime/tools/upstream_audit.py .
python -I -B -X utf8 higu-runtime/tools/coverage.py
```

这些命令会更新清单、分章配置和报告。先保留旧证据，然后再跑 7.1。旧版计数仅对本批数据有效，核对 DLL、来源、哈希和参数差异，不要为另一版本强制通过断言。`host.py` 和 APK 构建使用工作副本与生成头，不自动选择任意未知版本。

### 7.3 重建第一章调试包

```bash
python -I -B -X utf8 higu-runtime/tools/sample.py
python -I -B -X utf8 higu-runtime/tools/verify_apk.py
```

先保留主包和报告，确认 7.1 通过。`sample.py` 显式列四个 Java 文件和 C++ 源文件，增加新文件时要同步清单。Java 8 使用 `core-lambda-stubs.jar` 与 `android.jar`，AAPT2 输入采用相对路径，`dump badging` 字段名为 `minSdkVersion`。签后验收包括包名、versionCode、最低和目标 API、启动 Activity、入口白名单、签名、ZIP 和 ELF 对齐、CRC。`verify_apk.py` 现在锁定版本号 1 和当前库/类名，升版时同步修改校验预期。它调用本机 `galgame-android-port` 技能目录的 `check_apk_layout.py`，必要时以 `--checker` 指定。签名后如需更改，回到未签名阶段重建。没有可靠的逐字节复现保证。

## 8. 本次交接时重新确认了什么

- 交接前核对固定提交和干净状态、82 个已登记文件的哈希、两包各自的完整哈希与非签名载荷、ZIP CRC、主包 v2/v3 验签和 `zipalign -c -P 16 4`。主包与上轮指纹一致。重新运行 Python 22 项测试全部通过。
- 整章六档、JNI、模拟 SAF、跨章片段和独立静态执行结果来自本轮开发阶段的现有实测记录。写交接时复核了报告和日志，没有重新跑整套构建、改 APK 或运行游戏。真机仍待测。
- 新对话更新时，优先在 [STATUS.md](STATUS.md) 记录时间、输入与源码版本、所用报告、首次失败、修正、命令、设备、结果和未测项。保留本交接为 0.1.0-p2 的固定快照。如果用户随后带来新实测或新文件，以实际版本和最新可复现结果为准。
