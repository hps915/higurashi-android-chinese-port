# 技术核查-12：口型同步、语音槽与 Android 异步回调核查

> **核查性质**：只读离线技术核查（不修改工程代码、不联网、不访问私有 PC 目录/媒体/DLL/存档/密钥/`local/`/`downloads/`/`work/`/`output/`/`higurashi-repo/`/APK）。  
> **证据来源诚实分级**：
> 1. **本地直读**：工作副本 `higu-runtime/...` 与固定上游 C `higu-runtime/upstream/vn-player/...`（已通过 `git rev-parse HEAD` 核验为 `ba5c17739db8b214656ed99c994a7b9dc7cb7d79`），均附精确相对路径与行号。
> 2. **转引既有报告**：参考 A（`07th-mod/higurashi-assembly@c6b8d537f89130bc606691b09d8792167d628ce2`）与参考 B（`07th-mod/higurashi-assembly@16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7`）在本次离线环境中无本地克隆，凡涉及 A/B 细节均明确标注 **“转引既有报告 XX（本次离线未直读原提交 A/B）”**；涉及 AOSP 15/16 源码细节均转引 `技术核查-10-Android媒体生命周期与音频焦点.md`（本次离线未直读 AOSP）。
> 3. **`[未核实]`**：离线 `spectrum` 生产工具算法/参数、Android 真机上 `Visualizer` 静音与音量耦合、具体 OEM `getCurrentPosition()` 粒度、第三方 SAF `DocumentsProvider` 二次打开并发表现、以及无设备连接下的真机口型实测结果，一律标注 `[未核实]`，绝不推断为源码事实或假设备结果。

---

## 一、5 个最高优先级结论

### 结论 1：Android 当前完全没有口型音量驱动，`bridge.cpp` 恒返回 `level() == 0` 且从不读取 `voiceChar`，`artset==0 && GLipSync==1` 时还会静态锁死 `"0"` 帧 `[源码证实]`
- **本地直读证据**：
  - `higu-runtime/android/jni/bridge.cpp:77`：`float level(int) override { return 0; }`。
  - `higu-runtime/android/jni/bridge.cpp:175,200`：仅计算 `const bool lips = g.assets.artset == 0 && g.flags.getGlobal("GLipSync") == 1;` 并调用 `l.imageFor(lips)`（`higu-runtime/runtime/mg/src/scene.h:36-38`），**从未读取 `g.voiceChar[]` 或 `g.audioBackend().level()`**，因此在 `artset == 0 && GLipSync == 1` 下无论是否发声都固定拼接 `"0"` 闭嘴帧（甚至覆盖脚本原本指定的静态非 `"0"` 表情）。
  - 同时 `higu-runtime/runtime/mg/src/game.h:107-111` 的 `needsTick()` **未纳入“语音槽播放中/需要驱动口型”条件**；在停稳点击等待页（`wait_ == Wait::Click && !text.typing(now_) && !skipping_ && !auto_ && !scene.busy(now_) && !scene.shake.active`），`MainActivity.java:235` 会停止 `stage.postOnAnimation(tick)`，即使后续补上 `level()` 也会让口型停刷卡在张嘴帧。
- **对比上游 C**：`higu-runtime/upstream/vn-player/engines/mg/src/audio_mixer.cpp:15-23,89-91` 与 `renderer.cpp:401-411` 在桌面 SDL 路径上确有原子峰值与口型选帧，但 Android 宿主走 `bridge.cpp` + `Bridge.java` + `ScenePainter.java`，**完全绕开了 `audio_mixer.cpp` 与 `renderer.cpp`**。

### 结论 2：参考 A/B 已通过 `CoroutineId[character]` + `MODLipSync_Bool[character]` 做角色级隔离，但 A 漏清离场/读档残留、B 把 `layer` 错当 `character` 索引 `[版本限定]`
- **转引既有报告 `技术核查-04-口型与历史语音重播.md`（本次离线未直读原提交 A/B）**：
  - **参考 A（`c6b8d53`）**：`FadeBustshot`/`DrawScene`/`LoadGame` 只将 `MODLipSync_Bool` 置 `false`，**不递增 `CoroutineId`**；`MODDrawLipSync` 退出循环后仍会执行 `MODLipSyncProcess(character, exp4, coroutineId)` 复位闭嘴，若层已被 `HideLayer()` 回收，`GetLayer(layer)` 可能重新激活池化层绘出旧立绘（幽灵立绘风险）。
  - **参考 B（`16f8aac`）**：虽在 `SwapActiveScenes()` 与 `HideAllLayers()` 补齐了 `MODLipSyncInvalidateAndGenerateIdsForAll()`，但在 `SceneController.cs` 的 `DrawBustshot`/`FadeSprite`/`FadeBustshotWithFiltering` 等 11 处误将 **`layer`（层号 0..63）传给 `MODLipSyncInvalidateAndGenerateId(layer)`**（以 `character` 0..99 为下标），导致层号与别的角色 ID 碰撞时误杀他人口型、漏杀本人。
- **本地工作副本差距 `[源码证实]`**：`higu-runtime/runtime/mg/src/scene.h:33-34`、`game.h:123` 只有 `Layer.lipChar/lipPrefix/expression` 与 `Game.voiceChar[kSlotCount]`，**完全没有 `lipGen[100]`（角色代次令牌）或 `Layer.lipMissing`（缺帧标志）**；`scene.cpp:167-186` 在 `ms > 0` 淡出期间保留 `lipChar/lipPrefix` 直至 `retire()`；`scene.cpp:77-80` 在 `drawScene` 时保留 `priority >= 32` 的层且不重置 `voiceChar` 或任何代次令牌。

### 结论 3：`Bridge.active(slot)` 只是 `channels[slot] != null`，不等于正在发声；`PREPARING`、`PAUSED`、`suspended` 下仍返回 `true`，绝不能用于驱动张嘴或判定口型 `[源码证实]`
- **本地直读证据**：`higu-runtime/android/java/org/higurashi/aplus/lab/Bridge.java:158-163` 中 `active(slot)` 仅判断 `muted || disposed` 和 `channels[slot] != null`，**未排除 `preparing[slot]`、`suspended[slot]`、`paused`、`transientLoss`、`movieFocus != null`**。
- **叠加风险**：转引既有报告 `技术核查-04-口型与历史语音重播.md`（本次离线未直读原提交 A/B），A/B 原版的 `currentAudio[Voice]` 在自然播完（`AudioLayerUnity.OnAudioEnd`）和点击切断（`StopAllVoice`）时**也不会移除键**。因此无论是 C++ 侧 `slots[s]` 还是 Android 侧 `Bridge.active(s)`，都**不能等价于“声道正在发出声音”**。
- **当前 `media_host.py` 边界 `[源码证实]`**：`higu-runtime/tests/media_host.py:553-556,295-296` 的 stub 不调用 `Bridge.step()`，且假 `MediaPlayer.getCurrentPosition()` 恒返回 `0`，因此 59/59 通过只证明音频生命周期/旧回调隔离，**未覆盖任何口型采样、音量包络或 `level()` 逻辑**。

### 结论 4：只有现场 `ModPlayVoiceLS` 驱动口型；`R` 重播、历史点击重播与读档重播全部无口型；且 `artset == 0` 静态缺帧不可画蓝框或让立绘消失 `[源码证实]`
- **本地直读证据 + 转引既有报告 `技术核查-04`（本次离线未直读原提交 A/B）**：
  - A/B 的 `TextHistory` 只存 `List<List<AudioInfo>>`（无 `character` 与口型标志）；按 `R` 和点击历史走 `AudioController.PlayVoices()`，读档走 `DeSerializeCurrentAudio()` -> `PlayAudio()`，**均无口型**。
  - 工作副本 `higu-runtime/runtime/mg/src/text.h:10-12`、`text.cpp:149-155`、`bridge.cpp:118-123` 中 `HistoryEntry` 只有 `{jp, en}`；`save.cpp:140-147,321-323` 不保存/不重播语音并清零 `voiceChar[s] = -1`。但 `save.cpp:28-30,49-51` 会保存/恢复 `Layer.lipChar/lipPrefix/expression`，配合 `bridge.cpp:175,200` 在读档瞬间强制 `l.imageFor(true)` 会把非 `"0"` 静态表情压成 `"0"`。
  - **缺帧行为冲突**：转引 `技术核查-04`（本次离线未直读 A/B），A/B 在 `artset==0` 缺 `1`/`2` 帧时捕获 `LoadTexture` 异常返回 `false` 放弃口型（保持 `0`）；上游 C `higu-runtime/upstream/vn-player/engines/mg/src/renderer.cpp:283-290,377-381,401-411` 会画出 `0x4060A0A0` 蓝框与 `"missing: <name>"`；工作副本 Android 路径 `Bridge.java:291-293` + `ScenePainter.java:115-118` 在 `uri == ""` 且 `bitmap == null` 时直接不绘制，导致**角色立绘整张消失**（且 `assets.cpp:111` 规定 `artset == 0` 禁用 `0/1/2` 回退，不会兜底到 `_0`）。
  - 注意 `P22-index.md:10` 已提示 `03` 与 `04` 对缺图是否抛错措辞略有不同：转引 `技术核查-03`（`LoadTexture` 缺图返共享 `0x0` `dummyTexture` 不阻塞）与 `技术核查-04`（`MODLipsyncCache.LoadWithoutCache` 缺帧时 `LoadTexture` 抛异常被捕获返回 `false` 放弃口型）。本次离线未直读 A/B `AssetManager.cs#L721-L738` 原文，故 **A/B 内部是否先判缺失抛错再捕获的精确控制流标 `[未核实]`**；但两份报告一致确认**不阻塞剧本、不留蓝框、保持安全静态帧**。

### 结论 5：Android 无需 `RECORD_AUDIO` 即可取得 `<= 50 ms` PCM 音量级；`spectrum` 生产工具细节与 OEM 表现仍未核实 `[未核实]`
- **架构结论 `[工程建议]` + 本地约束 `[源码证实]`**：`higu-runtime/android/AndroidManifest.xml:1-11` 未声明 `RECORD_AUDIO` 或 `MODIFY_AUDIO_SETTINGS`，且 `Bridge.java:35,146` 在 `HiguRuntime` 单 `HandlerThread` 上串行操作 `MediaPlayer` 与 SAF `content://` URI（`TreeData.java:132-160`）。
  - **推荐长期主路径**：语音槽 `6..13` 使用独立线程 `MediaExtractor` + `MediaCodec` 流式解码至 `AudioTrack`，在写入前按 `50 ms` 分窗提取 PCM 绝对峰值（发布至无锁原子槽），不需 `RECORD_AUDIO`、不受系统/用户音量衰减归零影响、不阻塞 `HandlerThread`。
  - **最小改动过渡路径**：保留 `Bridge.java` 的 `MediaPlayer[24]`，在后台线程池用 `MediaExtractor` + `MediaCodec` 只异步提取 `float[] peaks50ms` 包络表，前台仅对 `STARTED` 语音槽读取 `getCurrentPosition()` 对齐帧索引（失败则安全退回 `level = 0`）。
  - **`Visualizer` 不推荐**：通常依赖 `RECORD_AUDIO` 权限、多槽混音与抢占销毁易异常，且输出受播放音量/静音策略影响的设备差异大（具体行为本次离线 `[未核实]`）。
- **`spectrum` 与实机未知项 `[未核实]`**：转引 `技术核查-04`（本次离线未直读 A/B），A/B 中 `SceneController.forceComputedLipsync` 默认为 `true`，仅 `ModGenericCall("LipSyncSettings", ...)` 显式设为 `false` 时才读 `StreamingAssets/spectrum/<name>.txt`（按 `','` 切分、步长 `0.0666s`、跳过 `k=0,1`），而工作副本 `commands.cpp:115` 中 `ModGenericCall` 仍为空操作。**离线 `spectrum/*.txt` 生产端工具（特征算法 RMS/峰值/FFT、量化阈值、首尾补帧、实际覆盖文件范围）在公开源码中不存在，标 `[未核实]`。**

---

## 二、核心问题核查详析

### 2.1 `ModDrawCharacter` / `ModDrawCharacterWithFiltering` 绑定与 A/B 差异

- **本地工作副本参数与签名核对 `[源码证实]`**：
  - `higu-runtime/runtime/mg/src/mgfile.cpp:141-142`：`"ModDrawCharacter"` 18 参、`"ModDrawCharacterWithFiltering"` 17 参。
  - `higu-runtime/runtime/mg/src/commands.cpp:215-222`（`ModDrawCharacter`）：`layer = a.i(0)`，`char = a.i(1)`，`prefix = a.s(2)`，`expr = a.s(3)`，`x/y/z = a.i(4..6)`，`move = a.b(7)`，`ox/oy/oz = a.i(8..10)`，`type = a.i(14)`，`priority = a.i(15)`，`ms = a.ms(16)`，`wait = a.b(17)`。
  - `higu-runtime/runtime/mg/src/commands.cpp:241-252`（`ModDrawCharacterWithFiltering`）：`layer = a.i(0)`，`char = a.i(1)`，`prefix = a.s(2)`，`expr = a.s(3)`，`mask = a.s(4)`，`x/y = a.f(6..7)`，`move = a.b(8)`，`ox/oy/oz = a.f(9..11)`，`z = a.f(12)`，`priority = a.i(14)`，`ms = a.ms(15)`，`wait = a.b(16)`。
- **工作副本当前缺陷 `[源码证实]`**：
  1. `commands.cpp:219,245` 只判 `bool lip = g.flags.getGlobal("GLipSync") == 1;`，**漏判 `g.assets.artset == 0`（注意 `memory.cpp:36` 中 `GArtStyle` 默认值为 `1`！）和 `!g.skipping()`**，导致在非 0 画风或快进下 `touchImage()` 和 `drawBustshot()`/`drawLayerMasked()` 先以 `prefix + "0"` 入场（尽管 `bridge.cpp:175` 随后按 `artset == 0 && GLipSync == 1` 取 `imageFor(lips)`）。
  2. `commands.cpp:222,250` 无条件写入 `l->lipChar = a.i(1); l->lipPrefix = prefix; l->expression = a.s(3);`（而上游 C `commands.cpp:211,237` 写为 `l->lipChar = lip ? a.i(1) : -1;` 且无 `expression` 字段）。保存 `expression` 有利于切画风恢复，但若下游 `renderer.cpp:401` 不检查 `GLipSync`/`artset` 则会误启口型。
  3. **工作副本与上游 C 在 `scene.cpp` 的重要差异 `[源码证实]`**：上游 `scene.cpp:96-105` 在 `drawLayer()` 中保留了旧 `lipChar/lipPrefix`，且上游 `moveLayer()`（`150-156`）不清空它们（容易把旧角色口型泄漏给后续同层 `DrawBustshot`/`DrawSprite`）；工作副本 `scene.cpp:100` 用 `l->reset()` 清除了 `lipChar/lipPrefix/expression`，再由 `ModDrawCharacter*` 回填，且 `moveLayer()`（`151-156`）在换图时清空三者。但工作副本在 `ModDrawCharacter` 时**未检查 `a.i(1)` 是否越界（0..99）**，且**未递增任何角色 `lipGen`**。
- **A/B 的 generation token 差异与 B 的 bug（转引既有报告 `技术核查-04`，本次离线未直读原提交 A/B）**：
  - 两者均使用 `MODLipSync_CoroutineId[character]`（`MAX_CHARACTERS = 100`）与 `MODLipSync_Bool[character]`。
  - **A**：`OperationMODDrawCharacter*` 入口递增 `CoroutineId[character]`，2 帧后经延迟 Action 执行 `MODLipSyncStoreValue(layer, character, textureName, ...)`；但在 `FadeBustshot`/`DrawScene`/`LoadGame` 只置 `Bool = false` 不递增 `CoroutineId`，可能导致旧协程收尾 `exp4` 激活已回收池化层。
  - **B**：在 `SwapActiveScenes()` 与 `HideAllLayers()` 补充 `MODLipSyncInvalidateAndGenerateIdsForAll()` 堵住切景/读档残留，但在 `SceneController.cs#L210,L251,L266,L283,L332,L361,L375,L392,L413,L613,L620` 等 11 处误把 `layer` 传给 `MODLipSyncInvalidateAndGenerateId(layer)`。

### 2.2 `ModPlayVoiceLS` 精确状态机与各场景对比

- 签名：`ModPlayVoiceLS(channel, character, filename, volume, flag)`，5 参（`mgfile.cpp:143`）。
- 本地工作副本 `commands.cpp:187-192`：
  ```cpp
  int slot = kVoiceBase + a.i(0);
  if (slot < kVoiceBase || slot >= kSeBase) return Value();
  if (!g.skipping()) g.playAudio(slot, "voice", a.s(2), a.i(3), false, 0);
  else g.slots[slot] = SlotState{a.s(2), "", a.i(3), false};
  g.voiceChar[slot] = !g.skipping() && a.b(4) && a.i(1)>=0 && a.i(1)<100 ? a.i(1) : -1;
  ```
- 与上游 C `commands.cpp:181-186` 差异：工作副本增加了 `slot < kSeBase` 越界防护、`a.i(1) >= 0 && a.i(1) < 100` 检查以及快进时置 `voiceChar[slot] = -1`。
- 与 A/B 差异（转引 `技术核查-04` 与 `技术核查-07thMod音频与语音调用链-20261213.md`，本次离线未直读原提交 A/B）：
  - **快进**：A/B 在 `IsSkipping` 下仍调用 `PlayVoice`（有声无口型）并跳过 `MODLipsyncCache` 预缓存；工作副本在 `skipping_` 下完全不调用 `playAudio`（无声无口型）。（若需与手机 UX 或 PC 一致，需明确选型：PC 原版为有声无口型，当前 C++ 副本为静音无口型，二者均**严禁带口型**。）
  - **语音路径**：恒定只查 `voice/<lowercase(filename)>.ogg`，无 `org/`/`ps2/`/`ps3/` 自动改名或回退，`GCensor` 仅作用于脚本分支层，`GAltVoice`/`GAltVoicePriority` 在 A/B 中无注册表实际失效。
  - **同槽抢占 / 自然结束 / 点击切断 / 切画风 / 离场 / 换表情 / 读档 / 历史重播**完整规则见第三章三张状态表。

### 2.3 `forceComputedLipsync`、`spectrum`、采样窗口与阈值对比

| 维度 | 参考 A/B（转引 `技术核查-04`，本次离线未直读 A/B） | 固定上游 C / 工作副本 `audio_mixer.cpp` + `renderer.cpp`（本地直读） | 证据等级 |
|---|---|---|---|
| 默认模式 | `forceComputedLipsync = true`（实时 PCM）；仅 `ModGenericCall("LipSyncSettings", ...)` 设为 `false` 时查 `StreamingAssets/spectrum/<name>.txt`，缺失仍回退实时 | 无 `spectrum` 读取；`commands.cpp:115` 中 `ModGenericCall` 为空操作 | A/B `[版本限定]` 转引；C `[源码证实]` |
| 离线 `spectrum` 读取 | 首行按 `','` 拆分，空串→`"0"`，忽略 `k=0,1`，值变化时刷帧，固定等待 `0.0666s`（约 15 fps，未锁音频时间戳） | 不支持 | 转引 `技术核查-04` |
| 离线 `spectrum` **生产工具** | 公开源码仅含读取端，无生成工具；特征算法（RMS/峰值/FFT）、量化阈值、首尾补帧、覆盖范围均不可推断 | 无 | **`[未核实]`** |
| 实时 PCM 采样窗口 | `CHUNK_LENGTH_SECONDS = 0.05f`（`50 ms`），按 `audioSource.timeSamples` 读 `(int)(0.05f * frequency)` 帧；剩余帧不足时退出 | `SDL_mixer` 音频回调 `measure()`（`audio_mixer.cpp:15-21`）每缓冲更新 `gLevel[slot]`；**注意 `i += 2` 仅采偶下标样本（立体声交错时只采左声道）** | A/B 转引；C `[源码证实]` |
| 振幅极性 | **仅正半轴最大值**（不取绝对值，负半轴大波峰忽略） | **全波绝对峰值**：`std::abs((int)s[i]) / 32768.0f`（转 `int` 防 `-32768` 溢出） | A/B 转引；C `[源码证实]` |
| 阈值与帧号映射 | 默认 `0.3f` / `0.7f`：`> 0.7f -> 2`、`> 0.3f -> 1`、否则 `0` | `renderer.cpp:407-408`：`> 0.35f -> 2`、`> 0.12f -> 1`、否则 `0` | A/B 转引；C `[源码证实]` |
| Android 端现状 | — | `bridge.cpp:77` 恒返回 `0`；`bridge.cpp:175,200` 仅传静态 `0` 或 `expression` | **`[源码证实]`** |

### 2.4 Android 取得 `<= 50 ms` PCM 音量级与线程/回调安全方案对比

结合当前工程约束（`AndroidManifest.xml:2` `minSdk=26, targetSdk=35`，无 `RECORD_AUDIO`；`TreeData.java:132-160` 仅暴露 SAF `content://` URI；`Bridge.java:35,110-163,259-263` 运行在单个 `HiguRuntime` `HandlerThread`）：

| 方案 | 权限 | 能否取 `<= 50 ms` 真实单轨 PCM | 受系统/用户音量或静音影响 | 对 `HiguRuntime` 线程影响 | 与当前 `Bridge.java` / SAF 兼容性及风险 | 推荐结论 |
|---|---|---|---|---|---|---|
| **方案 1：`Visualizer` API** | 通常需 `RECORD_AUDIO`（危险权限，本工程未声明） | 仅捕获混音后低精度字节波形（8-bit 无符号），难区分语音双槽 `ch0`/`ch1` | 常见设备上受音量/静音影响，静音或零音量时可能无波形 `[未核实]` | 回调/轮询绑定会话，销毁/抢占易抛异常 | 与 `MediaPlayer[24]` 多槽重建耦合脆，需动态弹窗索权 | **不推荐** |
| **方案 2（长期推荐）：语音槽 `6..13` 用 `MediaExtractor` + `MediaCodec` 流式解码到 `AudioTrack`** | **无额外权限** | **是**：写入 `AudioTrack` 前按 `50 ms` 精确分窗取 `int16`/`float` 绝对峰值（可选兼测正峰值）；每槽完全独立支持双角色并发 | **否**：解码后原始 PCM 与 `GVoiceVolume`/媒体音量解耦（静音时口型仍准确） | 解码/写入/释放全在独立语音线程，游戏线程只做原子读 `level(slot)` 与非阻塞投递 | 用 `ContentResolver.openAssetFileDescriptor(uri,"r")` 并正确处理 `offset`/`UNKNOWN_LENGTH` 后立即 `afd.close()`（规避 `技术核查-10` 提到的 `MediaPlayer.setDataSource(afd)` 缺陷）；BGM/SE 仍保留 `MediaPlayer`；需处理 `playbackHeadPosition` 与音频缓冲延迟对齐及损坏 OGG 容错 | **首选目标方案** |
| **方案 3（过渡可选）：保留 `MediaPlayer[24]` + 后台 `MediaExtractor`/`MediaCodec` 异步提取 `float[] peaks50ms` 与 `getCurrentPosition()` 对齐** | **无额外权限** | 近似 `50 ms` 包络（数组极小，10 秒仅 200 float）；解码未完成前返回 `0` | **否**（包络来自解码源） | 提取在后台线程池，游戏线程仅查表；注意 `getCurrentPosition()` 只允许在 `PREPARED/STARTED/PAUSED` 态调用，建议 `>= 30 ms` 限频缓存 | 同一 OGG 被打开和解码两次；若第三方 SAF Provider 不支持并发读或 `getCurrentPosition()` 粒度偏粗（40–100 ms+），精度弱于方案 2 `[未核实]`；可作为最小风险灰度验证 | **可作 P2.3 过渡方案** |
| **方案 4：离线 `spectrum/*.txt` 解析** | **无额外权限** | 固定 `66.6 ms`（15 fps）帧号，非实时 PCM | **否** | 异步读文本 | 公开仓无生成工具 `[未核实]`；且本次离线未访问用户目录，不能假设存在；即使支持也应与播放时间戳对齐而非 `WaitForSeconds` | **仅作可选增强，不能作主方案** |

**如何避免在 `HandlerThread` 上同步 `prepare`/解码与迟到回调**：
1. 现有 `Bridge.java:146` 的 `setDataSource(context, uri)` 与 `Bridge.java:92` 的 `player.release()`、以及 `Bridge.java:259-261` 的图片 `openInputStream` + `BitmapFactory.decodeStream` 仍同步运行在 `HiguRuntime` `HandlerThread` 上。新增的语音 `MediaExtractor`/`MediaCodec` 解码与包络提取**严禁**放进 `HiguRuntime`，必须派发至独立 `ExecutorService`（如 `voiceExecutor`）；旧 `MediaPlayer.release()` 也建议参照 `技术核查-10` 移出游戏线程至单线程 `releaseExecutor`。
2. **双层身份门禁（`generation` + `player identity`）**：
   - Java 音频层：保持现有 `generations[slot]`（每次 `play`/`stop`/`release` 单调 `+1`）+ `channels[slot] == ready/failed/done`（实例引用比对）。凡 `OnPrepared`、`OnError`、`OnCompletion`、超时看门狗、以及新增的**异步包络提取完成回调/解码线程状态回写**，必须同时满足 `cbGen == generations[slot] && cbPlayer == channels[slot]`（对于 `AudioTrack` 方案则比对 `cbGen == voiceGen[slot] && cbTrack == activeTrack[slot]`）才允许修改槽状态、`warning` 或 PCM 峰值原子值。
   - **区分三套独立的 `generation`**：`MainActivity.java:27` 的 `generation` 仅管 UI/导入/会话生命周期；`Bridge.java:40` 的 `generations[24]` 仅管槽位播放器实例；新增 C++ `Game::lipGen_[100]` 仅管角色口型绑定代次。**三者职责正交，绝不可混用**。

### 2.5 缺帧、回退、非 0 `artset`、历史与读档一致性规则

- **静态缺帧与非 0 `artset`**：
  - `assets.cpp:111` 规定仅 `artset != 0` 且为 `sprite/` 或 `portrait/` 时启用 `0/1/2` 文件回退；`artset == 0` **禁用**回退（为保留缺失诊断）。
  - 因此在 `artset == 0 && GLipSync == 1` 下，**必须先探测 `<prefix>0`、`1`、`2` 的物理存在性（不得污染 `assets.missing` 统计，也不得每帧反复 JNI/SAF 查询！）**：
    - `1` 与 `2` 均不存在 → 标记 `lipCap = None`，**保留原 `prefix + expression`**（禁止强改 `"0"`、禁止画蓝框、禁止因 `uri==""` 在 `ScenePainter` 消失）。
    - 仅缺 `1`（有 `0` 与 `2`）→ 可按 `技术核查-04` 工程建议将 `frame == 1` 安全降级映射至 `2` 或 `0`（须明确记为工程降级）；仅缺 `2`（有 `0` 与 `1`）→ 将 `frame == 2` 钳位至 `1`。
    - 三帧齐全 → `lipCap = Full`，允许口型驱动。
  - 当 `artset != 0`（如默认 `1` `CGAlt:CG` 或 `2` `OGBackgrounds:OGSprites:CG`）→ **彻底禁用口型**，总是显示 `prefix + expression`（并保留 `assets.cpp:111` 的 `0/1/2` 资源回退用于静态图查找）。
- **历史重播与读档重播**：
  - 与 PC（A/B）保持一致：**均不带口型**。
  - 读档瞬间：停止旧音频、递增全部 `lipGen_[0..99]`、清空 `voiceChar[6..13] = -1`、清空历史；若有未播完语音按 PC A/B 规则走无口型重播或按当前 MG v2 规则仅重启 BGM（无论选哪条，**严禁仅凭 `slots[s].name` 非空自动张嘴**）。
  - 历史重播：若后续补齐 `HistoryEntry.voiceBatches` 并允许点击重播或 `R` 键重播，走独立 `replayVoices()` 通道（**强制 `lipEnabled = false`、`voiceChar = -1`**），绝不复用 `ModPlayVoiceLS` 开嘴路径。

---

## 三、三张核心状态表

### 表 1：`Character -> Layer` 状态表（正交索引 `charId: 0..99` ↔ `layerId: 0..63`）

| 触发操作 / 状态 | `Layer[layerId]` 变化（工作副本目标契约） | `LipSync[charId]` 变化 | `lipGen[charId]` | 旧异步回调/协程防护 | 当前工作副本与 A/B 差异 |
|---|---|---|---|---|---|
| 初始 / 空闲 | `active=false, lipChar=-1, lipPrefix="", expression=""` | `layerId=-1, channel=-1, enabled=false` | `0` | 无绑定 | 工作副本缺 `LipSync[100]` 与 `lipGen[100]` |
| `ModDrawCharacter(L, C, P, E, ...)` / `WithFiltering` | `reset()` 后置 `active=true, lipChar=C, lipPrefix=P, expression=E`；仅 `artset==0 && GLipSync==1 && !skipping && lipCap!=None` 才首绘 `P+"0"`，否则 `P+E` | 若 `0<=C<100`：更新 `layerId=L, prefix=P, enabled=true`；若原 `L` 上有旧角色 `C_old!=C`，解绑 `C_old` | `lipGen[C]++`（若同层换人亦 `lipGen[C_old]++`） | 旧 `C`（或 `C_old`）换表情前未完成的重置/帧更新被 `cbGen != lipGen[C]` 拦截，不会回写旧表情 | 工作副本未判 `artset==0`/`!skipping` 且无 `lipGen`；B 在此多处误传 `L` 给 `Invalidate`（转引 `04`） |
| 说话中同角色换表情 `ModDrawCharacter(L, C, P2, E2, ...)` | 覆写 `lipPrefix=P2, expression=E2` | 指向 `P2`，重新探测 `P2` 的 `0/1/2` `lipCap` | **`lipGen[C]++`** | 彻底阻断旧 `P1` 的 `exp4` 复位或旧包络写回 | A/B 均递增 `CoroutineId[C]`（转引 `04`）；工作副本仅靠每帧查 `l.lipPrefix` 但缺 `lipGen` 和 `lipCap` |
| `DrawBustshot*` / `DrawSprite*`（占同层 `L`） | `reset()` 清空 `lipChar=-1, lipPrefix="", expression=""` | 若 `L` 原属 `C_old`，设 `layerId=-1, enabled=false` | **`lipGen[C_old]++`** | 防止非 `ModDrawCharacter` 图层被旧角色语音驱动 | 上游 C `scene.cpp:96-105` **错误保留**旧 `lipChar/lipPrefix`；工作副本 `scene.cpp:100` 已 `reset()`，但缺 `lipGen` |
| `MoveBustshot(L, img)` / `MoveSprite(L, ...)` | 若 `img` 为空：保留绑定；若 `img` 非空且 `img != l.tex`：清空 `lipChar/lipPrefix/expression` | 若换图则解绑 `C_old` | 换图时 `lipGen[C_old]++` | 避免被替换后的普通贴图继续张嘴 | 上游 C `scene.cpp:150-156` 未清空；工作副本已清空（缺 `lipGen`） |
| `FadeBustshot*(L, ms)` / `FadeSprite*(L, ms)` | **发起淡出瞬间**立即置 `lipChar=-1`（或标 `fadingOut=true` 禁止口型写回），保留当前帧供淡出，结束时 `retire()` 调 `reset()` | 立即 `enabled=false` | **`lipGen[C]++`**（严禁传 `L`！） | 禁止淡出完成/回收后把池化层重新激活绘出 `exp4` | A 仅设 `Bool=false` 留幽灵立绘风险；B 误传 `L` 给 `Invalidate`（转引 `04`）；工作副本 `ms>0` 时淡出期仍未清 `lipChar` |
| `FadeAllBustshots(ms)` | 遍历 `L=1..19` 执行同上淡出解绑 | 涉及角色均 `enabled=false` | 涉及角色均 `lipGen[C]++` | 全部在途回调失效 | B 在 `HideAllLayers()` 全量 `InvalidateAll`（转引 `04`） |
| `DrawScene*` / `ChangeScene` / `FadeScene*` | 重置所有 `priority < 32` 的层；`priority >= 32` 层保留（可按策略保留或禁旧语音） | 重置被清层对应角色；`>=32` 层视是否被切景静音 | 被清角色 `lipGen[C]++` | 防止跨场景旧语音驱动残留/新层 | 工作副本 `scene.cpp:77-80` 仅按 `priority < 32` 清层，不重置 `voiceChar` 或 `lipGen` |
| `GArtStyle` 从 `0` 切到 `1/2`（切画风） | `lipChar/lipPrefix/expression` 保留以备切回 `0`；渲染立即选用 `l.imageFor(false)` = `P+E` | `isLipActive` 立即判 `false` | 不必销毁绑定，但渲染端即时失效口型帧 | 不得把 `0` 帧写入非 0 立绘，也不得卡在 `1`/`2` 张嘴帧 | 工作副本 `bridge.cpp:175` 已判 `artset==0`，但 `renderer.cpp:401` 未判；`assets.cpp` 缓存键建议核查（`bridge.cpp:43-55` 缓物理路径，已正确避免碰撞） |
| `LoadGame`（读档） | 全量 `scene = Scene()` 后从存档恢复 `lipChar/lipPrefix/expression`（`save.cpp:49-51`） | 全部重置，不继承旧会话绑定 | **全量 `lipGen[0..99]++`** | 读档前任何异步准备/解码回调全量丢弃 | A 未全量递增 `CoroutineId`；B 在 `SwapActiveScenes()` 全量递增（转引 `04`）；工作副本无 `lipGen` |

### 表 2：`VoiceSlot -> Character` 状态表（槽位 `slot = 6..13`，即 `channel = 0..7`）

| 事件 / 场景 | `slots[slot]`（剧本记录） | `voiceChar[slot]` | `voiceLipGen[slot]`（绑角色代次） | 后端播放状态 `PlaybackState` | `isAudible` / `level(slot)` | 口型输出规则 | 历史记录行为 |
|---|---|---|---|---|---|---|---|
| 初始 / 空槽 | `name=""` | `-1` | `0` | `IDLE` | `false / 0.0f` | 闭嘴 `"0"`（或 `expr`） | 不变 |
| `ModPlayVoiceLS(ch, C, file, vol, flag)`（常规，`!skipping`） | `{file, resolvedPath, vol, false}` | `flag && 0<=C<100 && artset==0 && GLipSync==1 ? C : -1` | 捕获当前 `lipGen[C]`（若 `flag==false` 则 `-1`） | `PREPARING` → `STARTED` | `PREPARING`: `false / 0.0f`；`STARTED`: `true / pcmPeak` | 仅当 `flag && !skipping && artset==0 && GLipSync==1 && lipCap!=None && voiceLipGen[slot]==lipGen[C]` 时按峰值切 `0/1/2` | 追加至 `lastVoice`（A/B，转引 `04`）；工作副本暂未存语音历史 |
| **不同角色双槽并发**（`ch0->C1`, `ch1->C2`） | `slots[6]`, `slots[7]` 独立保存 | `voiceChar[6]=C1`, `voiceChar[7]=C2` | 各自独立捕获 `lipGen[C1]`, `lipGen[C2]` | 两槽各自 `STARTED` | 各自独立输出 `level(6)`, `level(7)` | `C1` 只受 `slot 6` 驱动，`C2` 只受 `slot 7` 驱动，互不串扰 | 并行批次 `[v1(ch0), v2(ch1)]`（转引 `04`） |
| **同槽抢占**（`ch0` 原 `C1`，新 `ModPlayVoiceLS(0, C2, ...)`） | 覆写 `slots[6]` 为新语音 | `voiceChar[6]` 立即从 `C1` 改为 `C2` | 立即递增槽 `gen` 并捕获 `lipGen[C2]` | 旧播放器立即 `release(6)`，新播放器 `PREPARING` | 旧瞬归 `false / 0.0f` | `C1` 因不再有绑定的活跃槽立即闭嘴 `"0"`；`C2` 待新语音 `STARTED` 且有真实峰值才张嘴 | `lastVoice` 依次登记两条（转引 `04`） |
| **自然结束**（`OnCompletion`） | A/B **保留键**；工作副本未清 `slots[slot]` | **置 `-1`**（目标契约；现状未清） | 失效 | `IDLE`（释放播放器） | `false / 0.0f` | 立即闭嘴 `"0"`，绝不因 `slots[slot].name` 非空继续张嘴 | 不变（不从历史删除） |
| **点击切断**（`GCutVoiceOnClick == 1`） | A/B 不清 `currentAudio[Voice]`；工作副本 `game.cpp:295` 只调 `stop(s,0)` | **应置 `-1`**（现状未清） | 递增槽 `gen` 失活 | `IDLE`（停止并释放） | `false / 0.0f` | 立即闭嘴 `"0"`；`ClearMessage` 时才归档/清队列 | 不变（后续批次不再触发，转引 `04`） |
| **快进 / 强制快进**（`skipping=true`） | 工作副本写入 `{file, "", vol, false}`；A/B 照播（转引 `04`） | `-1` | `-1` | 工作副本：`IDLE`；A/B：无口型播放 | `false`（工作副本）或无口型 | **始终无口型**（若中途切入快进，立即停用口型并置闭嘴 `"0"`） | A/B 正常登记 |
| **切画风 / 关 `GLipSync`** | 不中断音频播放 | 音频可续播，口型门禁实时关闭 | — | 不变（继续发声） | `true`（仅音频）；口型屏蔽 | `artset!=0` 时显示 `P+E`；`GLipSync==0` 时显示 `P+E`（不复位成误覆盖的 `"0"`） | 不变 |
| **离场 / 换表情**（角色 `C` 被替换或淡出） | 音频可继续播（除非脚本另停） | 若 `voiceChar[slot]==C`，`voiceLipGen[slot] != lipGen[C]` 自动失配 | 不变（旧快照自然失效） | 继续发声 | `true`（音频），口型已解绑 | 旧音声绝不再推动新表情或已淡出层 | 不变 |
| **读档**（`LoadGame`） | 工作副本清空全 24 槽（只重播 BGM）；A/B 重播存档 `currentAudio[Voice]` | 全部 **`-1`** | 全部失效 | 停止旧槽；A/B 无口型重启存档语音 | `false`（工作副本）或无口型播放 | **绝对无口型** | 清空 `TextHistory` |
| **历史点击 / `R` 键重播** | 覆盖目标槽运行态（如支持） | **`-1`**（不写 `character`） | `-1` | 播放历史语音批次 | `true`（音频）；**无口型** | **绝对无口型** | 不重复登记 |

### 表 3：`generation / player callback` 状态表（Android 异步回调门禁）

| 宿主状态（槽 `s`） | 事件 / 回调源 | 校验条件 | 是否允许写回槽态 / `warning` / 启动 / 改口型 | 目标状态与副作用 |
|---|---|---|---|---|
| 任意 | `sound(PLAY, s, uri, vol, loop)`（抢占/新播） | `s ∈ [0,23] && !disposed` | 是（新代次） | `cancelTimeout(s)` → `generations[s]++` → 清零旧 `envelope[s]` / `peak[s]=0` → 异步释放旧 `player` → `state[s]=PREPARING` → 挂 4 s 超时 → 若 `canPlay() && requestFocus()` 发起 `prepareAsync()`（与后台语音解码） |
| `PREPARING` | `OnPrepared(mp)`（**当前代次**） | `cbGen == generations[s] && channels[s] == mp && state[s] == PREPARING` | 是 | 取消超时；设 `loop`/`volume`；若 `!canPlay() || movieFocus != null || !hasFocus` → `state[s]=PAUSED_LIFECYCLE/PAUSED_FOCUS`（**严禁 `start()`**）；否则 `mp.start()`、`state[s]=STARTED` |
| `PREPARING` / `STARTED` / `IDLE` | `OnPrepared(oldMp)`（**旧代次**） | `cbGen != generations[s] \|\| channels[s] != oldMp` | **否（静默丢弃）** | 无副作用：不 `start()`、不改 `state`、不清超时、不改 `warning`、不写 `peak` |
| `PREPARING` / `STARTED` / `PAUSED_*` | `OnError(mp, what, extra)`（**当前代次**） | `cbGen == generations[s] && channels[s] == mp` | 是（**必返回 `true`**） | 记录 `warning`（限流）、`release(s)`（`generations[s]++`、`peak[s]=0`、`state[s]=IDLE`）；返回 `true` 阻断系统补发 `OnCompletion` 与 `AlertDialog` |
| 任意 | `OnError(oldMp, what, extra)`（**旧代次**） | `cbGen != generations[s] \|\| channels[s] != oldMp` | **否（必返回 `true` 丢弃）** | **绝不改写 `warning`**，绝不释放当前新槽播放器 |
| `STARTED` / `PAUSED_*` | `OnCompletion(mp)`（**当前代次**） | `cbGen == generations[s] && channels[s] == mp` | 是 | 非循环槽 `release(s)` → `state[s]=IDLE, peak[s]=0`；通知 C++ `voiceChar[s] = -1`（若需清理） |
| 任意 | `OnCompletion(oldMp)`（**旧代次**） | `cbGen != generations[s] \|\| channels[s] != oldMp` | **否（丢弃）** | 不得释放当前新槽 |
| `PREPARING` | 准备超时看门狗（4000 ms） | `cbGen == generations[s] && channels[s] == mp && state[s] == PREPARING` | 是 | `release(s)`、`state[s]=IDLE, peak[s]=0`、`warning="音频准备超时"`；不卡死剧本/自动推进 |
| `PREPARING` | `Activity.onPause()` / `AUDIOFOCUS_LOSS_TRANSIENT` | `state[s] == PREPARING` | 仅改宿主挂起标志 | **严禁调 `mp.pause()`**（非法态）；设 `suspended[s]=true, state[s]=PREPARING_SUSPENDED`；放弃焦点；`peak[s]=0` |
| `STARTED` | `Activity.onPause()` / `AUDIOFOCUS_LOSS_TRANSIENT` | `state[s] == STARTED && mp != null` | 是 | 调 `mp.pause()`、`suspended[s]=true, state[s]=PAUSED_LIFECYCLE/PAUSED_FOCUS`；`peak[s]=0`（闭嘴） |
| `PAUSED_*` | `Activity.onResume()` / `AUDIOFOCUS_GAIN` | `canPlay() && movieFocus == null && suspended[s]` | 是（幂等单次启动） | 若获焦：调 `mp.start()`（仅一次！）、`suspended[s]=false, state[s]=STARTED`；若失焦拒绝且 `s >= 6` 则 `release(s)` |
| 任意 | `ACTION_AUDIO_BECOMING_NOISY` / `AUDIOFOCUS_LOSS` | `!disposed` | 是 | `muted=true`、暂停 BGM、释放槽 `>=6`、`peak=0`；等用户显式恢复 |
| 任意 | **异步包络提取完成 / PCM 缓冲回调**（新增） | `cbGen == generations[s] && cbPlayer == channels[s] && state[s] != IDLE` | 仅匹配时写入 `envelopes[s]` 或 `pcmPeak[s]` | 若失配（已被抢占/停止/读档）直接丢弃，不污染新音频音量包络 |
| 任意 | `VideoView` 完成 / 错误 / 跳过 | `view == movie && !movieFinishedOnce` | 仅首次执行 | 转引 `技术核查-10` 与 `MainActivity.java:351,387-399`：`AUDIOFOCUS_NONE` + 单次门禁通知 `send(2,0)` |

---

## 四、12 个合法 JSON 测试向量

> 覆盖全部 12 类必测场景：双角色并发、同槽抢占、旧回调、缺帧、负峰值、快进、换表情、离场、读档、历史、切画风、后台。  
> 字段 `evidence_class` 明确标注结论依据属于本地直读 `[SOURCE_LOCAL]`、转引报告 A/B `[REPORT_REF_AB]` 或工程目标契约 `[DESIGN_CONTRACT]`。

```json
[
  {
    "id": "TV-12-01",
    "scenario": "dual_character_concurrent_slots",
    "initial": {
      "GLipSync": 1,
      "GArtStyle": 0,
      "skipping": false,
      "layers": {
        "1": { "charId": 1, "prefix": "chr_a_", "expr": "0", "lipCap": "Full" },
        "2": { "charId": 2, "prefix": "chr_b_", "expr": "0", "lipCap": "Full" }
      },
      "voiceSlots": {
        "6": { "state": "IDLE", "charId": -1, "gen": 0 },
        "7": { "state": "IDLE", "charId": -1, "gen": 0 }
      }
    },
    "events": [
      { "tMs": 0, "op": "ModPlayVoiceLS", "args": [0, 1, "v_a01", 128, true] },
      { "tMs": 20, "op": "ModPlayVoiceLS", "args": [1, 2, "v_b01", 128, true] },
      { "tMs": 60, "op": "SlotState", "slot": 6, "state": "STARTED", "absPeak": 0.78 },
      { "tMs": 80, "op": "SlotState", "slot": 7, "state": "STARTED", "absPeak": 0.25 },
      { "tMs": 120, "op": "TickRender", "thresholds": { "half": 0.12, "full": 0.35 } }
    ],
    "expected": {
      "voiceSlot6Char": 1,
      "voiceSlot7Char": 2,
      "layer1Frame": "chr_a_2",
      "layer2Frame": "chr_b_1",
      "needsTickWhileVoicePlaying": true,
      "crossTalk": false
    },
    "evidence_class": "SOURCE_LOCAL+REPORT_REF_AB",
    "sources": [
      "higu-runtime/runtime/mg/src/commands.cpp#L187-L192",
      "higu-runtime/runtime/mg/src/renderer.cpp#L401-L411",
      "higu-runtime/runtime/mg/src/game.h#L107-L111",
      "技术核查-04-口型与历史语音重播.md (04-01)"
    ]
  },
  {
    "id": "TV-12-02",
    "scenario": "same_slot_preemption",
    "initial": {
      "GLipSync": 1,
      "GArtStyle": 0,
      "skipping": false,
      "layers": {
        "1": { "charId": 1, "prefix": "chr_a_", "expr": "0", "lipCap": "Full" },
        "2": { "charId": 2, "prefix": "chr_b_", "expr": "0", "lipCap": "Full" }
      },
      "voiceSlots": {
        "6": { "state": "STARTED", "charId": 1, "gen": 10, "absPeak": 0.85, "file": "v_a01" }
      }
    },
    "events": [
      { "tMs": 100, "op": "ModPlayVoiceLS", "args": [0, 2, "v_b02", 128, true] },
      { "tMs": 110, "op": "TickRender", "note": "slot6_preparing_new_voice" },
      { "tMs": 160, "op": "SlotState", "slot": 6, "state": "STARTED", "gen": 11, "absPeak": 0.45 },
      { "tMs": 170, "op": "TickRender" }
    ],
    "expected": {
      "slot6GenAfterPreempt": 11,
      "oldPlayerReleasedCount": 1,
      "voiceSlot6Char": 2,
      "layer1FrameAt110ms": "chr_a_0",
      "layer2FrameAt110ms": "chr_b_0",
      "layer1FrameAt170ms": "chr_a_0",
      "layer2FrameAt170ms": "chr_b_2"
    },
    "evidence_class": "SOURCE_LOCAL+REPORT_REF_AB",
    "sources": [
      "higu-runtime/android/java/org/higurashi/aplus/lab/Bridge.java#L82-L93",
      "higu-runtime/android/java/org/higurashi/aplus/lab/Bridge.java#L110-L163",
      "技术核查-04-口型与历史语音重播.md (04-01)"
    ]
  },
  {
    "id": "TV-12-03",
    "scenario": "stale_player_and_envelope_callbacks_blocked",
    "initial": {
      "GLipSync": 1,
      "GArtStyle": 0,
      "warning": "",
      "voiceSlots": {
        "6": { "state": "PREPARING", "charId": 1, "gen": 10, "playerId": "mp10" }
      }
    },
    "events": [
      { "tMs": 10, "op": "ModPlayVoiceLS", "args": [0, 2, "v_b02", 128, true], "newGen": 11, "newPlayerId": "mp11" },
      { "tMs": 20, "op": "CallbackOnPrepared", "slot": 6, "cbGen": 10, "cbPlayerId": "mp10" },
      { "tMs": 25, "op": "CallbackOnError", "slot": 6, "cbGen": 10, "cbPlayerId": "mp10", "what": -1007, "extra": 0 },
      { "tMs": 30, "op": "CallbackOnCompletion", "slot": 6, "cbGen": 10, "cbPlayerId": "mp10" },
      { "tMs": 35, "op": "CallbackEnvelopeReady", "slot": 6, "cbGen": 10, "cbPlayerId": "mp10", "peaks50ms": [0.95, 0.9] },
      { "tMs": 60, "op": "CallbackOnPrepared", "slot": 6, "cbGen": 11, "cbPlayerId": "mp11" }
    ],
    "expected": {
      "staleCallbacksIgnored": 4,
      "warningUnchanged": "",
      "mp10Started": false,
      "mp11Released": false,
      "mp11Started": true,
      "slot6EnvelopeFromMp10Rejected": true,
      "onErrorReturnedTrue": true
    },
    "evidence_class": "SOURCE_LOCAL+DESIGN_CONTRACT",
    "sources": [
      "higu-runtime/android/java/org/higurashi/aplus/lab/Bridge.java#L125-L146",
      "higu-runtime/tests/media_host.py#L823-L855",
      "技术核查-10-Android媒体生命周期与音频焦点.md (10-02)"
    ]
  },
  {
    "id": "TV-12-04",
    "scenario": "missing_mouth_frames_artset0_safe_static",
    "initial": {
      "GLipSync": 1,
      "GArtStyle": 0,
      "skipping": false,
      "existingFiles": ["CG/sprite/chr_s_0.png"],
      "missingFiles": ["CG/sprite/chr_s_1.png", "CG/sprite/chr_s_2.png"]
    },
    "events": [
      { "tMs": 0, "op": "ModDrawCharacter", "args": [1, 3, "chr_s_", "0", 0, 0, 0] },
      { "tMs": 20, "op": "ModPlayVoiceLS", "args": [0, 3, "v_s01", 128, true] },
      { "tMs": 60, "op": "SlotState", "slot": 6, "state": "STARTED", "absPeak": 0.92 },
      { "tMs": 80, "op": "TickRender" }
    ],
    "expected": {
      "detectedLipCap": "None",
      "voiceStillPlays": true,
      "displayedTexture": "chr_s_0",
      "blueMissingPlaceholderDrawn": false,
      "blankInvisibleSpriteDrawn": false,
      "missingSetPollutedByProbe": false
    },
    "evidence_class": "SOURCE_LOCAL+REPORT_REF_AB+DESIGN_CONTRACT",
    "sources": [
      "higu-runtime/runtime/mg/src/assets.cpp#L111-L128",
      "higu-runtime/android/java/org/higurashi/aplus/lab/ScenePainter.java#L115-L118",
      "higu-runtime/upstream/vn-player/engines/mg/src/renderer.cpp#L283-L290",
      "技术核查-04-口型与历史语音重播.md (04-03)"
    ]
  },
  {
    "id": "TV-12-05",
    "scenario": "negative_peak_vs_absolute_peak",
    "initial": {
      "GLipSync": 1,
      "GArtStyle": 0,
      "layers": {
        "1": { "charId": 1, "prefix": "chr_a_", "expr": "0", "lipCap": "Full" }
      },
      "chunk50ms": { "positivePeak": 0.25, "negativePeak": -0.9 }
    },
    "events": [
      { "tMs": 0, "op": "EvaluateMouthFrame", "policy": "AB_POSITIVE_PEAK", "thresholds": { "half": 0.3, "full": 0.7 } },
      { "tMs": 0, "op": "EvaluateMouthFrame", "policy": "C_ABS_PEAK", "thresholds": { "half": 0.12, "full": 0.35 } },
      { "tMs": 0, "op": "EvaluateMouthFrame", "policy": "ABS_PEAK_WITH_AB_THRESHOLDS", "thresholds": { "half": 0.3, "full": 0.7 } }
    ],
    "expected": {
      "abPositivePeakValue": 0.25,
      "abFrame": "0",
      "cAbsPeakValue": 0.9,
      "cFrame": "2",
      "absPeakWithAbThresholdsFrame": "2",
      "int16MinSafeAbs": true
    },
    "evidence_class": "SOURCE_LOCAL+REPORT_REF_AB",
    "sources": [
      "higu-runtime/runtime/mg/src/audio_mixer.cpp#L15-L21",
      "higu-runtime/runtime/mg/src/renderer.cpp#L406-L409",
      "技术核查-04-口型与历史语音重播.md (04-02)"
    ]
  },
  {
    "id": "TV-12-06",
    "scenario": "skip_and_force_skip_suppress_lipsync",
    "initial": {
      "GLipSync": 1,
      "GArtStyle": 0,
      "skipping": true,
      "forceSkipping": true,
      "layers": {
        "1": { "charId": 1, "prefix": "chr_a_", "expr": "2", "lipCap": "Full" }
      }
    },
    "events": [
      { "tMs": 0, "op": "ModDrawCharacter", "args": [1, 1, "chr_a_", "2", 0, 0, 0] },
      { "tMs": 10, "op": "ModPlayVoiceLS", "args": [0, 1, "v_a01", 128, true] },
      { "tMs": 50, "op": "SetForceSkipping", "value": false },
      { "tMs": 60, "op": "TickRender" }
    ],
    "expected": {
      "lipsyncActiveDuringSkip": false,
      "voiceCharDuringSkip": -1,
      "mgWorkcopyPlaysAudioDuringSkip": false,
      "abReferencePlaysAudioWithoutLipsyncDuringSkip": true,
      "mouthStuckOpenAfterSkipEnds": false
    },
    "evidence_class": "SOURCE_LOCAL+REPORT_REF_AB",
    "sources": [
      "higu-runtime/runtime/mg/src/commands.cpp#L187-L192",
      "higu-runtime/runtime/mg/src/commands.cpp#L219,L245",
      "higu-runtime/runtime/mg/src/game.cpp#L204-L215",
      "技术核查-04-口型与历史语音重播.md (04-07)"
    ]
  },
  {
    "id": "TV-12-07",
    "scenario": "expression_change_while_speaking",
    "initial": {
      "GLipSync": 1,
      "GArtStyle": 0,
      "layers": {
        "1": { "charId": 1, "prefix": "chr_a_smile_", "expr": "0", "lipCap": "Full" }
      },
      "lipGen": { "1": 2 },
      "voiceSlots": {
        "6": { "state": "STARTED", "charId": 1, "voiceLipGen": 2, "absPeak": 0.8 }
      }
    },
    "events": [
      { "tMs": 100, "op": "ModDrawCharacter", "args": [1, 1, "chr_a_angry_", "0", 0, 0, 0] },
      { "tMs": 110, "op": "LateMouthReset", "charId": 1, "capturedLipGen": 2, "oldTex": "chr_a_smile_0" },
      { "tMs": 120, "op": "TickRender" }
    ],
    "expected": {
      "lipGenAfterDraw": 3,
      "voiceSlot6LipGenMatches": false,
      "lateSmileResetBlocked": true,
      "displayedTexture": "chr_a_angry_0",
      "layerPrefix": "chr_a_angry_"
    },
    "evidence_class": "REPORT_REF_AB+DESIGN_CONTRACT",
    "sources": [
      "higu-runtime/runtime/mg/src/scene.cpp#L91-L125",
      "技术核查-04-口型与历史语音重播.md (04-05)"
    ]
  },
  {
    "id": "TV-12-08",
    "scenario": "character_exit_fade_bustshot_and_layer_char_separation",
    "initial": {
      "GLipSync": 1,
      "GArtStyle": 0,
      "layers": {
        "2": { "charId": 1, "prefix": "chr_a_", "expr": "0", "lipCap": "Full" },
        "5": { "charId": 2, "prefix": "chr_b_", "expr": "0", "lipCap": "Full" }
      },
      "lipGen": { "1": 4, "2": 7 },
      "voiceSlots": {
        "6": { "state": "STARTED", "charId": 1, "voiceLipGen": 4, "absPeak": 0.8 },
        "7": { "state": "STARTED", "charId": 2, "voiceLipGen": 7, "absPeak": 0.8 }
      }
    },
    "events": [
      { "tMs": 0, "op": "FadeBustshot", "args": [2, false, 0, 0, 0, 0, 300, false] },
      { "tMs": 50, "op": "LateMouthWrite", "charId": 1, "capturedLipGen": 4, "targetLayer": 2, "tex": "chr_a_2" },
      { "tMs": 320, "op": "SceneUpdate" },
      { "tMs": 330, "op": "LateMouthReset", "charId": 1, "capturedLipGen": 4, "targetLayer": 2, "tex": "chr_a_0" }
    ],
    "expected": {
      "lipGenChar1AfterFade": 5,
      "lipGenChar2Untouched": 7,
      "refBBugAvoided": true,
      "char2StillLipsyncing": true,
      "layer2ActiveAfter320ms": false,
      "ghostSpriteReactivated": false
    },
    "evidence_class": "SOURCE_LOCAL+REPORT_REF_AB+DESIGN_CONTRACT",
    "sources": [
      "higu-runtime/runtime/mg/src/scene.cpp#L167-L172",
      "技术核查-04-口型与历史语音重播.md (04-06 及 B 提交 layer bug)"
    ]
  },
  {
    "id": "TV-12-09",
    "scenario": "load_game_stops_stale_and_replays_without_lipsync",
    "initial": {
      "GLipSync": 1,
      "GArtStyle": 0,
      "runtimeBeforeLoad": {
        "lipGen": { "1": 5 },
        "voiceSlots": { "6": { "state": "PREPARING", "charId": 1, "gen": 20 } },
        "historyCount": 12
      },
      "saveSlot": {
        "click": true,
        "layers": { "1": { "lipChar": 1, "lipPrefix": "chr_a_", "expression": "3" } },
        "savedVoiceAB": { "0": "v_saved.ogg" }
      }
    },
    "events": [
      { "tMs": 0, "op": "LoadGame", "slot": "01" },
      { "tMs": 30, "op": "CallbackOnPrepared", "slot": 6, "cbGen": 20 },
      { "tMs": 60, "op": "TickRender" }
    ],
    "expected": {
      "lipGenChar1AfterLoad": 6,
      "stalePreparedBlocked": true,
      "historyCleared": true,
      "voiceCharAfterLoad": -1,
      "savedVoiceReplayHasLipsync": false,
      "mgWorkcopyReplaysSavedVoice": false,
      "abReferenceReplaysSavedVoiceWithoutLipsync": true,
      "autoOpenMouthFromSavedVoice": false
    },
    "evidence_class": "SOURCE_LOCAL+REPORT_REF_AB+DESIGN_CONTRACT",
    "sources": [
      "higu-runtime/runtime/mg/src/save.cpp#L49-L51",
      "higu-runtime/runtime/mg/src/save.cpp#L321-L323",
      "技术核查-04-口型与历史语音重播.md (04-06)"
    ]
  },
  {
    "id": "TV-12-10",
    "scenario": "history_and_r_key_replay_without_lipsync",
    "initial": {
      "GLipSync": 1,
      "GArtStyle": 0,
      "layers": {
        "1": { "charId": 1, "prefix": "chr_a_", "expr": "0", "lipCap": "Full" }
      },
      "historyBatch": [["v_ch0.ogg", "v_ch1.ogg"], ["v_next.ogg"]],
      "voiceSlots": {
        "6": { "state": "IDLE", "recordedNameInSave": "v_ch0.ogg", "charId": -1 }
      }
    },
    "events": [
      { "tMs": 0, "op": "ReplayHistoryBatch", "lineIndex": 0, "absPeak": 0.9 },
      { "tMs": 40, "op": "TickRender" },
      { "tMs": 100, "op": "QueryPlayingByRecordedEntry", "slot": 6 }
    ],
    "expected": {
      "replayHasAudio": true,
      "replayHasLipsync": false,
      "voiceCharDuringReplay": -1,
      "layer1Frame": "chr_a_0",
      "recordedNameImpliesPlaying": false,
      "mgWorkcopyCurrentHistoryHasVoice": false
    },
    "evidence_class": "SOURCE_LOCAL+REPORT_REF_AB",
    "sources": [
      "higu-runtime/runtime/mg/src/text.h#L10-L12",
      "higu-runtime/android/jni/bridge.cpp#L118-L123",
      "higu-runtime/android/java/org/higurashi/aplus/lab/MainActivity.java#L287-L291",
      "技术核查-04-口型与历史语音重播.md (04-04, 04-08)"
    ]
  },
  {
    "id": "TV-12-11",
    "scenario": "artstyle_switch_while_speaking",
    "initial": {
      "GLipSync": 1,
      "GArtStyle": 0,
      "artsets": [
        { "index": 0, "folders": "CG" },
        { "index": 1, "folders": "CGAlt:CG" }
      ],
      "layers": {
        "1": { "charId": 1, "prefix": "chr_a_", "expr": "2", "lipCap": "Full" }
      },
      "voiceSlots": {
        "6": { "state": "STARTED", "charId": 1, "voiceLipGen": 1, "absPeak": 0.85 }
      }
    },
    "events": [
      { "tMs": 0, "op": "TickRender" },
      { "tMs": 50, "op": "SetGlobalFlag", "flag": "GArtStyle", "value": 1 },
      { "tMs": 60, "op": "TickRender" },
      { "tMs": 100, "op": "SetGlobalFlag", "flag": "GArtStyle", "value": 0 },
      { "tMs": 110, "op": "TickRender" }
    ],
    "expected": {
      "layer1ImageAt0ms": "chr_a_2",
      "artset1LipsyncEnabled": false,
      "layer1ImageAt60ms": "chr_a_2",
      "artset1UsesRawExpression": true,
      "artset1Allows012FallbackForMissingAsset": true,
      "artset0Allows012FallbackForMissingAsset": false,
      "layer1ImageAt110msDrivenByLivePeak": true
    },
    "evidence_class": "SOURCE_LOCAL+REPORT_REF_AB",
    "sources": [
      "higu-runtime/android/jni/bridge.cpp#L175,L200",
      "higu-runtime/runtime/mg/src/scene.h#L36-L38",
      "higu-runtime/runtime/mg/src/assets.cpp#L111-L128",
      "技术核查-03-立绘背景与资源回退.md (03-07)"
    ]
  },
  {
    "id": "TV-12-12",
    "scenario": "background_pause_focus_loss_and_preparing_not_audible",
    "initial": {
      "GLipSync": 1,
      "GArtStyle": 0,
      "foreground": true,
      "hasFocus": true,
      "layers": {
        "1": { "charId": 1, "prefix": "chr_a_", "expr": "0", "lipCap": "Full" }
      },
      "voiceSlots": {
        "6": { "state": "PREPARING", "charId": 1, "gen": 5, "playerId": "mp5" }
      }
    },
    "events": [
      { "tMs": 10, "op": "QueryAudibleAndLevel", "slot": 6 },
      { "tMs": 20, "op": "ActivityOnPause" },
      { "tMs": 40, "op": "CallbackOnPrepared", "slot": 6, "cbGen": 5, "cbPlayerId": "mp5" },
      { "tMs": 50, "op": "TickRender" },
      { "tMs": 300, "op": "ActivityOnResume", "focusGranted": true },
      { "tMs": 310, "op": "ActivityOnResume", "focusGranted": true },
      { "tMs": 320, "op": "AudioFocusChange", "change": "AUDIOFOCUS_LOSS_TRANSIENT" },
      { "tMs": 330, "op": "TickRender" }
    ],
    "expected": {
      "audibleAt10ms": false,
      "levelAt10ms": 0.0,
      "pauseCalledWhilePreparing": false,
      "startedWhileBackgroundAt40ms": false,
      "layer1FrameAt50ms": "chr_a_0",
      "startTransitionsAfterDoubleResume": 1,
      "levelAt330msAfterTransientLoss": 0.0,
      "layer1FrameAt330ms": "chr_a_0"
    },
    "evidence_class": "SOURCE_LOCAL+DESIGN_CONTRACT",
    "sources": [
      "higu-runtime/android/java/org/higurashi/aplus/lab/Bridge.java#L125-L135",
      "higu-runtime/android/java/org/higurashi/aplus/lab/Bridge.java#L158-L184",
      "higu-runtime/android/java/org/higurashi/aplus/lab/Bridge.java#L193-L203",
      "higu-runtime/tests/media_host.py#L857-L876",
      "技术核查-10-Android媒体生命周期与音频焦点.md (10-02)"
    ]
  }
]
```

---

## 五、当前代码差距与最小新增接口清单（不替换引擎）

| 文件 | 已经存在的字段 / 接口（本地直读） | 缺失 / 差距 | 最小新增字段、签名与线程归属 |
|---|---|---|---|
| `runtime/mg/src/scene.h` & `scene.cpp` | `Layer::{active, tex, prevTex, lipChar, lipPrefix, expression, originX, originY, imageFor(bool)}`；`drawLayer` 重置 `lip*`；`moveLayer` 换图清 `lip*`；`drawScene` 清 `priority < 32` | 无 `lipCap` 缺帧枚举；淡出中（`ms>0`）不立即解绑 `lipChar`；`imageFor(bool)` 仅支持静态 `0`/`expression` | `enum class LipCap : uint8_t { Unknown = 0, None, OnlyHalf, OnlyFull, Full };`<br>`Layer` 新增 `LipCap lipCap = LipCap::Unknown;`<br>方法 `std::string Layer::imageFor(bool lips, int mouthFrame) const;`（`mouthFrame` 0/1/2 按 `lipCap` 安全降级，`None` 返 `lipPrefix + expression`）；`fadeLayer`/`fadeLayerMasked` 入口即置 `l->lipChar = -1;`（保留 `tex` 淡出）。归属：`HiguRuntime` 单线程。 |
| `runtime/mg/src/audio.h` | `kBgmBase=0..5, kVoiceBase=6..13, kSeBase=14..21, kSlotCount=24`；`AudioBackend::{play, stop, setVolume, playing, level}`；`SlotState` | `playing()` 未区分 `PREPARING` / `PAUSED` / `STARTED`；无口型专用“实发声”接口 | 在 `AudioBackend` 新增默认虚函数（不破坏现有测试 stub）：<br>`virtual bool audible(int slot) { return playing(slot); }`<br>`virtual int positionMs(int slot) { return -1; }`<br>`virtual uint64_t slotGeneration(int) { return 0; }`<br>语义：`audible()` 仅底层真在出声时为 `true`；`level()` 仅在 `audible()` 为 `true` 时返 `[0,1]` 峰值。归属：`HiguRuntime` 线程读取（底层峰值经原子发布）。 |
| `runtime/mg/src/audio_mixer.h` & `audio_mixer.cpp` | 桌面 SDL `MixerAudio`；`std::atomic<float> gLevel[kSlotCount]`；`measure()` `std::abs((int)s[i])/32768.0f` | `measure()` 步长 `i += 2` 只采立体声单声道；`level()` 未区分暂停 | 仅桌面路径：按 `Mix_QuerySpec` 声道数或 `i += 1` 全样本扫峰值（无痛改进，非 Android 阻断）。 |
| `runtime/mg/src/assets.h` & `assets.cpp` | `findImage(name, jp, *folder)`；`artset != 0` 才做 `0/1/2` 回退；`missing` 集合；`isSeeking` | 无“不记录 `missing` 的存在性探测”，导致探测 `1`/`2` 缺帧时污染统计并触发失败警告 | 新增 `bool hasImageQuiet(const std::string& name, bool japanese);`（查缓存/`media`，不插入 `missing`）或 `LipCap probeLipFrames(const std::string& prefix, bool japanese);`（在 `ModDrawCharacter*` 时探测一次并缓存至 `Layer::lipCap`，切 `GLanguage`/`GArtStyle` 时失效重测）。归属：`HiguRuntime`。 |
| `runtime/mg/src/game.h` & `game.cpp` | `voiceChar[kSlotCount]`；`slots[kSlotCount]`；`needsTick()`；`GCutVoiceOnClick` 调 `stop(s,0)` | 缺角色口型代次 `lipGen_[100]` 与槽位绑定的 `voiceLipGen_[kSlotCount]`；`needsTick()` 未检查活跃语音口型；`GCutVoiceOnClick` 和 `load` 外未主动清 `voiceChar` | 新增：<br>`uint64_t lipGen_[100] = {};`（角色 0..99 代次）<br>`uint64_t voiceLipGen_[kSlotCount] = {};`（入槽时捕获的 `lipGen_[char]`）<br>`uint64_t invalidateLipChar(int c);` / `void invalidateAllLipChars();`<br>`int mouthFrameForChar(int c);`（仅 `artset==0 && GLipSync==1 && !skipping_` 查所有 `s∈[6,14)` 满足 `voiceChar[s]==c && voiceLipGen[s]==lipGen_[c] && audio_->audible(s)`，取最大 `level(s)`，阈值默认 `0.12f/0.35f` 并支持可配置参数）<br>`needsTick()` 增加：`|| anyActiveLipVoice()`（当有 `voiceChar[s] >= 0 && audio_->audible(s)` 时保持刷新，语音结束即停刷！）。<br>`GCutVoiceOnClick` 同时清 `voiceChar[s] = -1; voiceLipGen_[s] = 0;`。归属：`HiguRuntime`。 |
| `runtime/mg/src/commands.cpp` | `ModPlayVoiceLS`（5 参、防越界、快进清 `voiceChar`）；`ModDrawCharacter` / `WithFiltering`；`ModGenericCall` 空操作 | `ModDrawCharacter*` 未判 `artset==0` / `!skipping`、未调 `invalidateLipChar` / `probeLipFrames`；`FadeBustshot*`/`DrawScene*` 未失效 `lipGen_`；`ModPlayVoiceLS` 未记录 `voiceLipGen_`、未区分 `play` 与 `replay` | `ModDrawCharacter*`：调 `g.invalidateLipChar(ch)`（同层旧角色一并失效），计算 `lipCap`，仅 `artset==0 && GLipSync==1 && !g.skipping() && lipCap!=None` 才首绘 `"0"`。<br>`ModPlayVoiceLS`：捕获 `voiceLipGen_[slot] = g.lipGenOf(ch)`（`!skipping && flag && 0<=ch<100`）。<br>`FadeBustshot*`/`FadeSprite*`/`FadeAllBustshots`/`DrawScene*`：对退场/覆盖层原 `lipChar` 调 `invalidateLipChar(oldChar)`。 |
| `runtime/mg/src/text.h` & `text.cpp` | `HistoryEntry { std::string jp, en; }`；上限 300 裁剪 50 | 无语音历史批次，不支持 `R` 键/历史重播 | 如 P2.3 同步做历史语音：新增 `struct HistoryVoice { std::string name; int channel, volume; };` 与 `std::vector<std::vector<HistoryVoice>> voiceBatches;`（**不含 `character` 和口型标志**），重播走独立 `replayHistoryVoice(idx)` 且强置 `voiceChar[slot]=-1`。 |
| `runtime/mg/src/save.cpp` | `layerToJson`/`layerFromJson` 已存取 `lipChar/lipPrefix/expression`；`load()` 停全槽、清 `voiceChar[s]=-1` | `load()` 未调 `invalidateAllLipChars()` | 在 `Game::load()` 调 `invalidateAllLipChars()`；重播策略保持与 PC 一致（绝不带口型）。 |
| `android/jni/bridge.cpp` | `Host::Audio::{play, stop, setVolume, playing}`；`mediaCache` 缓物理路径；导出 `layers[i]` 数组 | `level()` 恒 `0`；未绑定 `Bridge.level(I)F` / `audible(I)Z`；`frame()` 调 `l.imageFor(lips)` 从不查 `mouthFrameForChar()` | `Host` 新增 `jmethodID audible, level;`（可选 `lipReady`）；<br>`Host::Audio::audible(s)` 调 Java `Bridge.audible(s)`；<br>`Host::Audio::level(s)` 调 Java `Bridge.level(s)`（仅对 `voiceChar[s] >= 0` 的活跃槽调用，避免每帧无谓跨 JNI）；<br>`Host::frame()` 将 `auto name = l.imageFor(lips);` 改为 `int mf = lips ? g.mouthFrameForChar(l.lipChar) : 0; auto name = l.imageFor(lips && l.lipCap != LipCap::None, mf);`；若 `name` 未找到且曾试 `1`/`2`，不得导致整层变空。 |
| `android/java/.../Bridge.java` | `MediaPlayer[24]`、`generations[24]`、`preparing[24]`、`suspended[24]`、`timeout[24]`、`focusRequest`、`noisyReceiver`、`movie()`、`visible`+`LruCache` | 无 PCM 包络提取或 `AudioTrack` 语音解码器；`active()` 不区分 `PREPARING`/`PAUSED`/`STARTED`；无 `audible(int)`/`level(int)`；`player.release()`/`setDataSource()` 同步跑在 `HiguRuntime`；`step()` 错误提示会把缺帧报成“图片不可用” | **最小过渡新增（方案 3）**或**目标新增（方案 2）**：<br>1. `private final int[] slotState = new int[24];`（`0=IDLE,1=PREPARING,2=PREPARED,3=STARTED,4=PAUSED_LIFE,5=PAUSED_FOCUS`）<br>2. `private final AtomicIntegerArray peakBits = new AtomicIntegerArray(8);`（槽 6..13，无锁发布 `Float.floatToRawIntBits(peak)`）<br>3. `private final ExecutorService voiceExecutor`（提取包络或 `MediaExtractor+MediaCodec+AudioTrack` 流式播放与测量）+ `private final ExecutorService releaseExecutor`（异步释放旧 `MediaPlayer`）<br>4. 新包私有方法供 JNI：`private boolean audible(int slot)`、`private float level(int slot)`（校验 `slotState[slot] == STARTED && canPlay() && movieFocus == null && hasFocus`；若用 `MediaPlayer` 包络方案则读取 `envelopes[slot]` 并以低频缓存 `getCurrentPosition()` 对齐；每次 `release(slot)` 与 `pauseSlots()` 立即归零 `peakBits`）。<br>**保留**既有 `Bridge(Context,TreeData,File,int)`、`sound`、`active`、`pause`、`dispose`、`foreground` 签名以兼容 `media_host.py`。 |
| `android/java/.../MainActivity.java` | `HandlerThread("HiguRuntime")`、`worker`、`active`、`generation`（UI 代次）、`show()` 按 `tick` 调度 `postOnAnimation`、`playMovie()`（`AUDIOFOCUS_NONE`） | `onPause()` 仅异步 post `suspendGame()`；无口型帧率观测埋点；`history()` 仅纯文本 | 无需改动核心线程架构；配合 `Game::needsTick()` 自动按 `tick` 驱动口型刷新（可选在语音活跃时限制口型刷新间隔 `~33-50 ms` 以降低 Canvas 重绘压力）；若后续加历史语音重播，新增 `op`（不带口型）。 |
| `android/java/.../ScenePainter.java` | `scene()`/`layer()` 绘制 `screen.bitmaps[i]` | 当 `b == null` 且非 `"white"/"black"` 时静默跳过（立绘消失） | 配合 `assets.cpp` / `bridge.cpp` 的 `LipCap` 防护：缺口型帧时 JNI 端就不应发出不存在的 `1`/`2` 帧 URI；`ScenePainter` 本身无需引入口型业务状态（保持纯绘制）。 |
| `tests/media_host.py` | 8 组 59/59 断言测 `sound/active/pause/dispose/foreground` | 不测 `audible()`、`level()`、`getCurrentPosition()` 推进、包络回调隔离、`VideoView` | 扩展假播放器 stub 支持可配置 `positionMs`、追加 `audible()`/`level()`/`envelope` 迟到回调与准备中 `audible==false` 断言（本次不修改代码）。 |

**锁 / 原子 / 线程归属总结**：
- `HiguRuntime` 单线程拥有：`mg::Game`（含 `lipGen_[100]`、`voiceLipGen_[24]`、`voiceChar[24]`、`Layer`）、`Bridge.channels/generations/slotState/envelopes`、JNI `Host`、`mediaCache`。
- `voiceExecutor`（独立后台线程）：只读不可变入参 `(slot, gen, uri, fd/offset/len)`，通过 `AtomicIntegerArray peakBits`（relaxed）或投递 `gameHandler.post(() -> { if (gen == generations[slot] && player == channels[slot]) ... })` 回写，**绝不直接触碰 `MediaPlayer` 状态或 JNI `env`**。
- `releaseExecutor`（单线程）：只执行已摘除监听器且已从 `channels[slot]` 置空的 `oldPlayer.release()`。
- 主线程（UI）：只写 `volatile foreground` 与操作 `VideoView`（禁焦点），通过 `worker.post(...)` 与 `HiguRuntime` 通信。

---

## 六、证据与精确源码文件 / 行号 / 链接清单

### 6.1 本次直读本地文件（`higu-runtime/` 与固定上游 C `ba5c17739db8b214656ed99c994a7b9dc7cb7d79`）

| 文件相对路径 | 关键行号 | 证实内容 |
|---|---|---|
| `higu-runtime/gemini/Gemini-12-口型同步与Android音频回调.txt` | L1-L33 | 任务范围与 6 项必查/输出要求 |
| `higu-runtime/HANDOFF-寒蝉-A+运行时-P2.3-手机PC一致性目标-20261225.md` | L24,L74,L82,L124-L131 | 口型为硬验收项；`Bridge.active()` 不等于发声；`level()` 仍为 0 |
| `higu-runtime/STATUS.md` | L14,L21,L27 | P2.2 现状：`media_host.py` 59/59 仅模拟音频桥接；实时口型与历史语音未完成 |
| `higu-runtime/reports/P22-index.md` | L9-L17 | 03/04 对缺图抛错措辞差异；10 的依据与未测项 |
| `higu-runtime/android/AndroidManifest.xml` | L1-L11 | `minSdk=26, targetSdk=35`，无 `RECORD_AUDIO` / `MODIFY_AUDIO_SETTINGS` |
| `higu-runtime/android/java/org/higurashi/aplus/lab/Bridge.java` | L35-L44,L59-L62,L82-L102,L110-L203,L212-L247,L258-L262,L275-L296 | 单 `HandlerThread`；`generations[24]`+实例比对；`active()` 只判 `channels[slot]!=null`；`setDataSource`/`release`/`decodeStream` 在 `HiguRuntime`；`warning` 设“图片不可用” |
| `higu-runtime/android/java/org/higurashi/aplus/lab/MainActivity.java` | L19-L21,L27,L220-L236,L287-L291,L350-L399,L409-L433 | UI `generation` 独立；`tick` 由 `needsTick()` 控制；`history()` 纯文本；`VideoView` 已设 `AUDIOFOCUS_NONE` |
| `higu-runtime/android/java/org/higurashi/aplus/lab/ScenePainter.java` | L99-L128 | `b==null` 且非黑白时直接 `return`（缺图立绘消失） |
| `higu-runtime/android/java/org/higurashi/aplus/lab/TreeData.java` | L132-L160 | SAF `content://` URI 解析与缓存 |
| `higu-runtime/android/jni/bridge.cpp` | L25,L43-L55,L68-L77,L118-L123,L150-L154,L175,L200-L225 | `mediaCache` 缓物理路径；`level()` 恒 `0`；`frame()` 仅调 `l.imageFor(lips)`；`history` 只导文本 |
| `higu-runtime/tests/media_host.py` | L295-L296,L553-L556,L823-L920 | stub 不调 `step()`，`getCurrentPosition()` 恒 `0`；覆盖 8 组异步/旧回调/超时 |
| `higu-runtime/runtime/mg/src/scene.h` | L12-L13,L33-L39 | `kLayerCount=64, kUpperPriority=32`；`lipChar/lipPrefix/expression/imageFor(bool)` |
| `higu-runtime/runtime/mg/src/scene.cpp` | L52,L77-L80,L91-L125,L148-L186 | `drawLayer` 调 `reset()`；`moveLayer` 换图清三者；`fadeLayer` 淡出期保留 `lipChar`；`drawScene` 保留 `priority>=32` |
| `higu-runtime/runtime/mg/src/commands.cpp` | L115,L184-L193,L215-L222,L241-L252 | `ModGenericCall` 空操作；`ModPlayVoiceLS` 越界/快进防护；`ModDrawCharacter*` 漏判 `artset==0` 与 `!skipping` |
| `higu-runtime/runtime/mg/src/mgfile.cpp` | L141-L143 | 参数个数：`ModDrawCharacter=18`, `WithFiltering=17`, `ModPlayVoiceLS=5` |
| `higu-runtime/runtime/mg/src/audio.h` | L9-L33 | 槽位布局 0–5/6–13/14–21/22–23 与 `AudioBackend::level()` 接口 |
| `higu-runtime/runtime/mg/src/audio_mixer.h` & `audio_mixer.cpp` | `cpp` L12-L23,L61-L62,L89-L91 | SDL `gLevel` 原子峰值，`i+=2` 偶下标 `abs(s)/32768.0f` |
| `higu-runtime/runtime/mg/src/game.h` & `game.cpp` | `h` L107-L111,L123；`cpp` L52,L260-L266,L295-L296,L594-L600 | `needsTick()` 缺语音状态；`GCutVoiceOnClick` 未清 `voiceChar` |
| `higu-runtime/runtime/mg/src/memory.cpp` | L16-L20,L26,L36 | `GVoiceVolume=19(75)`, `GArtStyle=50(1)`, `GCutVoiceOnClick=22(0)`, `GLipSync=522(1)` |
| `higu-runtime/runtime/mg/src/text.h` & `text.cpp` | `h` L10-L12；`cpp` L149-L155 | `HistoryEntry` 仅 `{jp, en}`，无语音记录 |
| `higu-runtime/runtime/mg/src/assets.h` & `assets.cpp` | `h` L25-L49；`cpp` L111-L128 | 仅 `artset!=0` 启用 `0/1/2` 回退；无静默探测方法 |
| `higu-runtime/runtime/mg/src/save.cpp` | L28-L30,L49-L51,L140-L147,L321-L323 | 保存/恢复 `lip*`；不存不播语音；`load` 清 `voiceChar` |
| `higu-runtime/runtime/mg/src/renderer.cpp` | L276-L290,L377-L381,L401-L411 | 蓝框占位 `0x4060A0A0`；阈值 `0.12f/0.35f`；未判 `GLipSync`/`artset` |
| `higu-runtime/upstream/vn-player/engines/mg/src/scene.h` | L32-L34 | 上游无 `expression` 与 `imageFor()` |
| `higu-runtime/upstream/vn-player/engines/mg/src/scene.cpp` | L96-L105,L150-L156 | 上游 `drawLayer` 误保留旧 `lipChar/lipPrefix`，`moveLayer` 未清 |
| `higu-runtime/upstream/vn-player/engines/mg/src/commands.cpp` | L116,L180-L186,L205-L211,L229-L238 | 上游 `ModPlayVoiceLS` 无 `0..99`/上界/快进过滤；`ModDrawCharacter*` 按 `lip ? char : -1` |
| `higu-runtime/upstream/vn-player/engines/mg/src/audio_mixer.cpp` | L15-L23,L89-L91 | 与工作副本一致（`ba5c177`） |
| `higu-runtime/upstream/vn-player/engines/mg/src/renderer.cpp` | L401-L411 | 与工作副本一致（`ba5c177`） |
| `higu-runtime/upstream/vn-player/engines/mg/src/assets.cpp` | L83-L101 | 上游无 `GBackgroundSet`、无 `0/1/2` 回退、`_j.png` 放循环内 |

### 6.2 转引既有核查报告（本次离线未直读原提交 A/B 或 AOSP）

- **参考 A**：`07th-mod/higurashi-assembly@c6b8d537f89130bc606691b09d8792167d628ce2`  
  **参考 B**：`07th-mod/higurashi-assembly@16f8aac9c28becb1a648d6fa1fc5d3e20e4dbea7`
  - 转引 `技术核查-04-口型与历史语音重播.md`：`OperationHandler.cs`（A#L164, B#L183）、`BurikoScriptFile.cs`（A#L331-L357,L2513-L2650,L2829-L2844；B#L370-L400,L2850-L2987）、`MODSceneController.cs`（#L13,L157-L175,L260-L270,L300-L358）、`MODLipsyncCache.cs`（#L138,L186-L189,L275-L294）、`MODTextureController.cs`（#L25-L45）、`SceneController.cs`（A#L80-L82,L905-L1080；B#L84-L86,L210/251/266/283/332/361/375/392/413/613/620,L737,L951,L1160-L1176）、`AudioController.cs`（#L17,L102-L131,L325-L365,L460-L484,L548）、`AudioLayerUnity.cs`（#L87-L109,L211-L219）、`TextHistory.cs`（#L12-L152）、`HistoryTextButton.cs`（#L53-L59）、`StateNormal.cs`（#L57-L62）、`BurikoScriptSystem.cs`（A#L449-L455）、`GameSystem.cs`（#L460-L477,L828-L831）。
  - 转引 `技术核查-03-立绘背景与资源回退.md`：`AssetManager.cs`（A#L275-L316,L688-L696,L721-L733；B#L156-L198,L455-L477）、`MODTextureController.cs`（#L59-L69）、`SceneController.cs`（A#L818-L833；B#L918-L930）。
  - 转引 `技术核查-07thMod音频与语音调用链-20261213.md`：`GAltVoice`/`GAltVoicePriority`/`GCensor` 分层隔离与 `org/`/`ps2/`/`ps3/` 无自动回退。
  - 转引 `技术核查-10-Android媒体生命周期与音频焦点.md`（所引 AOSP `android-15.0.0_r1` / `android-16.0.0_r1`）：`HardeningEnforcer.java#L138-L165`、`MediaPlayer.java#L386,L687-L694,L1245-L1264,L1293-L1304,L3609-L3618`、`VideoView.java#L140,L305-L314,L382-L385,L601-L615,L697-L703`。

---

## 七、错误实现反例专章（“看似能通过但没有口型”及严重后果）

| # | 错误实现模式 | 为什么看似能通过测试 | 可观测的灾难后果 |
|---|---|---|---|
| 1 | **静态口型帧切换（定时器/打字字数/固定 `"0"`↔`"1"`↔`"2"` 轮播）** | 录屏或肉眼粗看“角色嘴在动”，甚至能骗过非音频断言的单测 | 静音停顿、句尾余音、加载中、后台静音时嘴仍机械开合；音频重音/爆发音与嘴型完全错位，不是口型同步。 |
| 2 | **只查 `Bridge.active(slot)` 或 `slots[slot].name != ""` 就张嘴** | `media_host.py` 显示 `play` 后 `active==true`、`stop/complete` 后 `active==false` | `PREPARING`（还未发声）、`onPause` 挂起、短暂失焦暂停时角色依然张嘴；若借鉴 A/B 存留 `currentAudio[Voice]`，自然播完与点击切断后角色永久卡在张嘴帧且自动推进死锁。 |
| 3 | **无 `generation` + 实例比对的回调（或只用 `player.release()` 当同步屏障）** | 低频慢速手测中偶发正常 | 连点推进/同槽抢占/4 s 超时后，旧 `onPrepared` / `onError` / 异步包络回调迟到，覆写新语音 `warning`、误释放新槽播放器、或让新语音口型被旧包络乱跳；若 `OnErrorListener` 返回 `false`，还会再触发 `OnCompletion` 与弹窗。 |
| 4 | **误把 `layer` 当作 `character` 索引（参考 B 实证）** | 若测试场景恰好 `layer == charId`（如角色 1 站层 1），Bug 完全隐身 | 双角色且 `layer != charId`（如角色 1 站层 2、角色 2 站层 5）时，`FadeBustshot(2)` 误杀角色 2 口型、漏杀角色 1，产生幽灵复位与串扰。 |
| 5 | **负峰值 / 绝对值 / `int16_t` 极值错判** | 普通正负对称长元音勉强能触发 | 若照搬 A/B 只取正半轴峰值而遇偏负波形（如 `-0.90 / +0.25`），大声喊叫却始终闭嘴 `0`；若 C++ 端写 `std::abs(int16_t)` 不先转 `int`，遇 `-32768` 触发 UB/负数导致峰值失真；若照搬 `audio_mixer.cpp` 的 `i += 2`，单声道偏右或双声道极偏素材可能漏采。 |
| 6 | **未申请/拒绝 `RECORD_AUDIO` 却依赖 `Visualizer`，或未隔离系统/用户音量** | 开发者调试机恰好授过权且开大外放时能看到波形跳动 | 正式无 `RECORD_AUDIO` 包直接抛异常退回 0 波形（完全没口型）；用户调小媒体音量或静音时口型僵死闭嘴；多槽并发时 `Visualizer` 混入 BGM/SE 导致**没说话的角色随 BGM 鼓点张嘴**（最典型假口型）。 |
| 7 | **只在 `bridge.cpp` 接上 `level()`，却忘记补 `Game::needsTick()`** | 打字中（`typing==true`）或运镜中能看到嘴动 | 一旦打字完成停在 `Wait::Click` 但长台词语音仍在播，`MainActivity.java:235` 停止 `postOnAnimation(tick)`，角色嘴巴冻结在停刷那一帧（常卡在全张嘴 `"2"`）。 |
| 8 | **在 `artset==0` 缺 `1`/`2` 帧时强拼后缀不探测** | 全三帧齐全的常用角色正常 | 遇到静态/配角/差分缺帧，桌面渲染器画蓝框 `missing: ...`；Android `ScenePainter.java:115-118` 因 `bitmap == null` 直接**把整个人物擦除消失**，且每次切帧刷屏警告“图片不可用”。 |
| 9 | **只在 `ModPlayVoiceLS` 里挂口型，但读档/历史重播/`R` 重播共用同一入口** | 初次正常播台词时口型正确 | 历史重播或读档重播违背 PC 结论擅自张嘴，且因历史记录无 `character` 可能张错当前场上其他角色的嘴。 |
| 10 | **在 `HiguRuntime` `HandlerThread` 上同步做 `MediaExtractor`/`MediaCodec` 解码或 `prepare()`** | 主机单元测试与极小本地文件看似瞬间完成 | 在真实手机/慢速 SAF 提供方上直接卡死 `HiguRuntime`，打字、动画、触控、超时看门狗全部冻结，触发 ANR 或切后台后在 `targetSdk 35` 下焦点申请失败。 |

---

*报告结束。本次核查严格保持只读，未修改任何文件、未联网、未访问受限目录，未伪造任何设备测试结果。*
