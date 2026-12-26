# 技术核查-10-Android媒体生命周期与音频焦点

> 核查基准：`minSdk = 26`（Android 8.0）、`targetSdk = 35`（Android 15）、`arm64-v8a`；宿主单 `HandlerThread` 串行调用 JNI；前台横屏 Galgame（无后台连续播放需求）。  
> AOSP 固定修订基准：[`android-15.0.0_r1` (`4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3`)](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3) 与 [`android-16.0.0_r1` (`99b01a65cc4c104933788b3143285ab6bae65827`)](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827)。

---

## 最影响移植的 3 个结论与最小复现

### 结论 1：targetSdk 35 非前台禁止申请音频焦点，且同步 `prepare()` 会将请求推迟或卡死游戏线程
- **判定**：**【源码证实】【版本限定】**
- **依据**：Android 15（API 35）起，`AudioService.requestAudioFocus()` 调用 [`HardeningEnforcer.blockFocusMethod()`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/HardeningEnforcer.java#L138-L165) 检查 `AppOpsManager.OP_TAKE_AUDIO_FOCUS`（在 [`AppOpsManager.opToDefaultMode()`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/app/AppOpsManager.java#L3269-L3275) 中默认返回 `MODE_FOREGROUND`）。当 `targetSdk >= 35` 时，若应用既非 **top app** 又无 **foreground service**，直接返回 `AudioManager.AUDIOFOCUS_REQUEST_FAILED`（`-1`）（见 [Android 15 行为变更#audio-focus](https://developer.android.com/about/versions/15/behavior-changes-15#audio-focus)）。
- **最小复现**：
  1. 在 `targetSdk = 35` 包中保留现有游戏线程同步 `mediaPlayer.prepare()`。
  2. 玩家点击下一句触发慢速 SAF URI 的语音加载，同时瞬间按 Home 键或切入分屏/通知栏。
  3. 同步 `prepare()` 阻塞 `HandlerThread` 直到 `Activity` 离开前台；随后音频模块请求焦点，系统返回 `AUDIOFOCUS_REQUEST_FAILED`。若宿主未对失败做静音降级，可能阻止后续发声甚至阻塞剧本推进。

### 结论 2：`VideoView` 默认抢占音频焦点并永久挤掉宿主焦点栈，且错误/后台直接摧毁状态
- **判定**：**【源码证实】**
- **依据**：
  1. [`VideoView`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L140) 默认 `mAudioFocusType = AudioManager.AUDIOFOCUS_GAIN`，并在 [`openVideo()`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L382-L385) 以 `listener = null` 请求焦点。在 [`AudioManager.getIdForAudioFocusListener()`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/AudioManager.java#L4355-L4360) 中，`null` 监听器生成不同的 `clientId`，因此会在 [`MediaFocusControl.propagateFocusLossFromGain_syncAf()`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/MediaFocusControl.java#L382-L405) 中向宿主的 `OnAudioFocusChangeListener` 立即派发 `AUDIOFOCUS_LOSS`（同 UID 不走淡出，见 [`FocusRequester.frameworkHandleFocusLoss()`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/FocusRequester.java#L457-L461)），并将宿主焦点条目的栈项移除；影片结束调 [`abandonAudioFocus(null)`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L552-L554) 时宿主再也收不到 `AUDIOFOCUS_GAIN` 恢复。
  2. [`surfaceDestroyed()`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L697-L703) 直接调用 `release(true)` 清空播放器和进度；若未设 `OnErrorListener` 或返回 `false`，[`mErrorListener`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L580-L616) 会弹出系统 `AlertDialog` 阻塞剧本。
- **最小复现**：
  1. 宿主用自建 `AudioFocusRequest` 获焦播放 BGM 后，打开未调用 `setAudioFocusRequest(AUDIOFOCUS_NONE)` 的 `VideoView` 播 OP。
  2. 宿主的焦点监听器立即收到 `AUDIOFOCUS_LOSS`，宿主暂停或标记永久失焦。
  3. 影片播放一半切后台再回来，画面黑屏且进度归零；或点击“跳过”与完成回调竞态，触发两次脚本恢复。

### 结论 3：`MediaPlayer` 异步回调绑死创建线程 Looper，且 AOSP `setDataSource(AFD)` 与 `setDataSource(FD, offset, len)` 存在隐蔽边界缺陷
- **判定**：**【源码证实】**
- **依据**：
  1. [`MediaPlayer` 构造器](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L687-L694) 将 `EventHandler` 绑定到当前线程的 `Looper.myLooper()`。同槽新语音覆盖旧语音时，若旧 `MediaPlayer` 在 `Preparing` 阶段被替换，仅靠 `reset()`/`release()` 无法保证拦截已入队回调，必须用**单调递增 `slotGeneration` + 实例引用比对**隔离过期回调。
  2. [`MediaPlayer.setDataSource(AssetFileDescriptor)`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L1253-L1264) 在 `declaredLength < 0`（`UNKNOWN_LENGTH`）时改调 `setDataSource(afd.getFileDescriptor())`，会**丢失 `afd.getStartOffset()`**；而 [`setDataSource(FileDescriptor, long, long)`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L1293-L1304) 捕获并仅打印 warning **吞掉了 `IOException`**（`Ignoring IO error while setting data source`）。
- **最小复现**：
  1. 连续快点推进两句台词，第 1 句异步 `prepareAsync()` 尚未回调即被第 2 句覆盖；随后立刻切后台。
  2. 第 1 句的 `MEDIA_PREPARED` 延迟到达；若无 `generation` 与生命周期状态守卫，旧语音会在后台突然调用 `start()` 发声。

---

## 1. Android 8、12、14、15 及更高版本音频焦点与生命周期核查

### 1.1 分版本系统行为对比（API 26–36+）

| 系统版本 | 焦点申请与放弃机制 | 降低音量（Ducking）行为 | 焦点丢失 / 淡出 / 来电静音 | 状态标注与依据 |
|---|---|---|---|---|
| **Android 8.0–11** (API 26–30) | 必须构造同一 `AudioFocusRequest` 实例调用 `requestAudioFocus(req)` 与 `abandonAudioFocusRequest(req)`；`AudioAttributes` 取代流类型。 | **系统自动 Ducking**：若失去焦点的玩家未设 `setWillPauseWhenDucked(true)` 且非 `CONTENT_TYPE_SPEECH`，框架通过 `VolumeShaper` 将音量降至 `0.2f`（-14 dB；胜出方为 `USAGE_ASSISTANT` 时强压至 `0.017783f` / -35 dB），**不回调** `OnAudioFocusChangeListener`。 | 收到 `AUDIOFOCUS_LOSS` / `AUDIOFOCUS_LOSS_TRANSIENT` 依赖 App 自觉暂停，系统不强制淡出或静音。 | **【源码证实】【版本限定】**<br>[官方#audio-focus-8-0](https://developer.android.com/media/optimize/audio-focus#audio-focus-8-0)<br>[`PlaybackActivityMonitor.java#L93-L118`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/PlaybackActivityMonitor.java#L93-L118) |
| **Android 12–13** (API 31–33) | 同上。 | 同 Android 8+；若任意正在播放（`PLAYER_STATE_STARTED`）音轨是 `CONTENT_TYPE_SPEECH`，则跳过自动 Ducking 并派发 `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`。 | **系统强制淡出**：仅 `USAGE_MEDIA`/`USAGE_GAME` + `AUDIOFOCUS_GAIN` + 非 `CONTENT_TYPE_SPEECH` + 未设 `setWillPauseWhenDucked(true)` 时，新应用 `AUDIOFOCUS_GAIN` 抢焦会先强制淡出 `2000 ms`，淡出结束再派发 `AUDIOFOCUS_LOSS`。<br>**来电系统静音**：振铃/通话时自动静音 `USAGE_MEDIA` 与 `USAGE_GAME`（`setVolume(0.0f)`）。 | **【源码证实】【版本限定】**<br>[官方#audio-focus-12](https://developer.android.com/media/optimize/audio-focus#audio-focus-12)<br>[`FadeConfigurations.java#L46-L77`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/FadeConfigurations.java#L46-L77)<br>[`MediaFocusControl.java#L1039-L1040`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/MediaFocusControl.java#L1039-L1040) |
| **Android 14** (API 34) | 焦点 API 同上。动态广播注册新增导出标志要求，但**仅接收系统广播例外**。 | 同上。 | 同上；后台/前台服务须声明 `foregroundServiceType`（本项目无后台播放，**禁止**声明多余 FGS）。 | **【源码证实】【版本限定】**<br>[官方#runtime-receivers-exported](https://developer.android.com/about/versions/14/behavior-changes-14#runtime-receivers-exported)<br>[官方#system-broadcasts](https://developer.android.com/about/versions/14/behavior-changes-14#system-broadcasts) |
| **Android 15** (API 35, `targetSdk 35`) | **硬性准入限制**：`HardeningEnforcer` 校验 `OP_TAKE_AUDIO_FOCUS`，`targetSdk >= 35` 时**必须为 top app 或运行前景服务**，否则返回 `AUDIOFOCUS_REQUEST_FAILED`。 | 同上。 | 同上。注意异步回调或 `onPause` 之后补发的 `requestAudioFocus` 在 target 35 下必然失败。 | **【源码证实】【版本限定】**<br>[官方#audio-focus](https://developer.android.com/about/versions/15/behavior-changes-15#audio-focus)<br>[`HardeningEnforcer.java#L138-L165`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/HardeningEnforcer.java#L138-L165) |
| **Android 16+** (API 36+) | 沿用 `OP_TAKE_AUDIO_FOCUS` 前台校验；`HardeningEnforcer` 新增 `OP_CONTROL_AUDIO` / `OP_CONTROL_AUDIO_PARTIAL` 与 `mShouldEnableAllHardening` 分级拦截框架（控制音频焦点与音量 API）。 | 同上（受 `FadeManagerConfiguration` 开关管理）。 | 同上。建议音量调节全走玩家内 `MediaPlayer.setVolume()`，不调 `AudioManager.setStreamVolume()`。 | **【源码证实】【版本限定】**<br>[`16/HardeningEnforcer.java#L132-L247`](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/audio/HardeningEnforcer.java#L132-L247) |

> **关键细节（Galgame 混播语音与 BGM 的系统行为差异）**：【源码证实】  
> 当只有 BGM（`USAGE_GAME` + `CONTENT_TYPE_MUSIC`）播放时，通知提示触发自动 ducking（不通知 App），外部音乐抢焦触发 `2000 ms` 淡出后才收 `AUDIOFOCUS_LOSS`。但只要同一 UID 下有一个 `VOICE` 槽（`USAGE_GAME` + `CONTENT_TYPE_SPEECH`）处于 `PLAYER_STATE_STARTED`，[`PlaybackActivityMonitor.duckPlayers()`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/PlaybackActivityMonitor.java#L833-L840) 与 [`fadeOutPlayers()`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/PlaybackActivityMonitor.java#L979-L988) 会**整批退回并立刻向你的监听器派发事件**！  
> **工程建议**：本运行时的单一 `AudioFocusRequest` 建议采用 `USAGE_GAME` + `CONTENT_TYPE_MUSIC`、`setWillPauseWhenDucked(false)`、`setAcceptsDelayedFocusGain(false)`；同时在监听器里**显式处理** `AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK`（当语音正在播放时，主动将 BGM 压低到 `0.25f` 并暂停/保留语音，或在语音台词场景全部短暂暂停后再 `AUDIOFOCUS_GAIN` 恢复，避免“有语音时系统不自动 duck、App 又忽略回调”导致语音被导航提示彻底掩盖）。

### 1.2 专项场景核查与处置策略

1. **切换视频（`VideoView` 播 MP4）** — **【源码证实】**  
   - 默认 `VideoView` 会以 `AUDIOFOCUS_GAIN` + `null` 监听器向 `AudioManager` 申请焦点（[`VideoView.java#L382-L385`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L382-L385)），与宿主 `AudioFocusRequest` 冲突并踢出宿主的 `FocusRequester`。  
   - **处置**：初始化 `VideoView` 时立即调用 `videoView.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)` 与 `videoView.setAudioAttributes(...)`，焦点全程由宿主 `AudioFocusController` 统一持有；切换进视频前先由宿主暂停/淡出 BGM/VOICE 槽，视频结束返回剧本后再由脚本决定恢复 BGM。
2. **蓝牙或有线耳机断开** — **【源码证实】**  
   - 系统不会因为耳机拔出而派发 `onAudioFocusChange`，而是发送受保护系统广播 `AudioManager.ACTION_AUDIO_BECOMING_NOISY`（[`AndroidManifest.xml#L319`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/res/AndroidManifest.xml#L319)）。  
   - **处置**：仅在 `onResume()` 到 `onPause()` 之间动态注册该广播接收器；target 34+ 按 [系统广播例外规则](https://developer.android.com/about/versions/14/behavior-changes-14#system-broadcasts) 可直接调用两参 `registerReceiver(noisyReceiver, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))`。收到广播后**立即暂停所有音轨并置 `userPaused = true`、`resumeOnFocusGain = false`**（不放弃或可暂留焦点直到用户点击恢复），防止重新连回设备或他端放焦时外放炸音。
3. **来电 / 振铃** — **【源码证实】**  
   - 来电时系统向焦点栈派发 `AUDIOFOCUS_LOSS_TRANSIENT`（且 Android 12+ 强制静音 `USAGE_MEDIA`/`USAGE_GAME`，见 [`MediaFocusControl.java#L1039-L1040`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/MediaFocusControl.java#L1039-L1040)）。  
   - **处置**：收到 `AUDIOFOCUS_LOSS_TRANSIENT` 时记录 `wasPlayingBeforeTransientLoss = true` 并暂停音轨（若为 `VideoView` 正在播则同步 `pause()`）；通话结束收到 `AUDIOFOCUS_GAIN` 时，仅当 `isResumed && !userPaused && wasPlayingBeforeTransientLoss` 才恢复播放。
4. **用户主动暂停** — **【源码证实】【工程建议】**  
   - [`AudioFocusRequest.java#L212-L215`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/AudioFocusRequest.java#L212-L215) 明确提示用户暂停或停止时必须清 `mResumeOnFocusGain = false`。  
   - **处置**：置 `userPaused = true`、`resumeOnFocusGain = false`，暂停音轨并调用 `abandonAudioFocusRequest()`（避免后台或外部短提示结束后误恢复）。用户再次点击播放或触发下一段发声时重新 `requestAudioFocus()`。
5. **退后台与多窗口 / 系统弹窗（`onPause` vs `onStop`）** — **【源码证实】【工程建议】**  
   - 在 Android 7.0+ 分屏/多窗口（[官方#lifecycle](https://developer.android.com/guide/topics/large-screens/multi-window-support#lifecycle)）或弹出 SAF 文件选择器、权限框时，Activity 会触发 `onPause()` 而不一定触发 `onStop()`。当前架构已约定 **`Activity.onPause` 暂停音轨，`onResume` 恢复**。  
   - **处置**：`onPause()` 立即暂停/取消渐变、注销 `ACTION_AUDIO_BECOMING_NOISY`、标记 `pausedByLifecycle = true`、`resumeOnFocusGain = false`，并调用 `abandonAudioFocusRequest()`（退后台释放焦点符合前台无后台播放原则）。`onResume()` 重新注册 noisy 接收器；若存在未手动暂停的待恢复音轨，先申请焦点，若 target 35 下处于分屏过渡态暂未成为 top app 导致 `AUDIOFOCUS_REQUEST_FAILED`，则标记 `pendingFocusRetry = true` 保持静音，待 `onWindowFocusChanged(true)` 时重试一次申请。

### 1.3 AndroidManifest.xml 声明清单（最小化原则）

| 声明项 | 分类 | 说明 |
|---|---|---|
| `<activity ... android:screenOrientation="sensorLandscape" ...>` | **必要**（已有宿主配置） | 维持横屏与常规生命周期行为；**不要**靠 `configChanges` 掩盖状态恢复逻辑，VideoView 仍需 `onSaveInstanceState`。 |
| 音频焦点 / `MediaPlayer` / `VideoView` / SAF URI / `ACTION_AUDIO_BECOMING_NOISY` | **无需任何 Manifest 声明或权限** | `AudioManager` 焦点接口、`MediaPlayer`、`VideoView`、SAF 持久化 URI 授权以及动态注册 `AUDIO_BECOMING_NOISY` 均无需权限。 |
| `android.permission.WAKE_LOCK` | **可选项（不建议）** | `VideoView` 与 `MediaPlayer.setScreenOnWhilePlaying(true)` 通过 Window/Surface `setKeepScreenOn` 保亮，**不需要** `WAKE_LOCK`（仅 `MediaPlayer.setWakeMode()` 需要，见 [`MediaPlayer.java#L1695-L1738`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L1695-L1738)）。 |
| `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_MEDIA_PLAYBACK` / `READ_EXTERNAL_STORAGE` / `READ_MEDIA_AUDIO` / `READ_MEDIA_VIDEO` / `MODIFY_AUDIO_SETTINGS` | **禁止 / 不要申请** | 本项目无后台连续播放需求且通过 SAF 读取用户自备目录，申请常驻服务或存储/音频修改权限属过量权限且增加审核拒审风险。 |

---

## 2. 异步准备、同槽抢占、过期回调隔离、释放与音量渐变

### 2.1 线程模型与槽位数据结构（【源码证实】【工程建议】）

- **唯一串行线程**：[`MediaPlayer` 构造器](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L687-L694) 将 `EventHandler` 绑定到调用线程的 `Looper.myLooper()`；[`AudioManager.registerAudioFocusRequest()`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/AudioManager.java#L4369-L4375) 将 `OnAudioFocusChangeListener` 绑定到传入的 `Handler`。
- **关键约束**：所有 `MediaPlayer` 的创建、状态变更、回调（`OnPrepared`/`OnCompletion`/`OnError`）、焦点回调、渐变定时器全部运行在**同一 `gameHandler`（游戏 `HandlerThread`）**；`Activity.onPause()` / `onResume()` 从主线程通过 `gameHandler.postAtFrontOfQueue(...)`（或带同步屏障的 `AtomicBoolean lifecycleActive` + 消息）投递状态迁移。

#### 槽位状态与参数定义表

| 字段 | 类型 / 单位 | 索引 / 范围 | 默认值 | 缺失 / 异常值处理 |
|---|---|---|---|---|
| `slotKey` | 枚举/整型索引 | `BGM=0`, `VOICE=1`, `SE_0..SE_7=2..9` | 无 | 超出 SE 槽上限时按 LRU（最早 `STARTED` 非循环槽）淘汰并释放 |
| `generation` | `long`（单调递增令牌） | `>= 1` | `0` | 每次同槽 `play` / `stop` / `release` 必 `+1`；任何异步回调 `cbGen != slot.generation` 立即丢弃 |
| `state` | 符号枚举 | `IDLE`, `PREPARING`, `PREPARED`, `STARTED`, `PAUSED_LIFECYCLE`, `PAUSED_FOCUS`, `PAUSED_USER` | `IDLE` | 非预期状态迁移记录 warn 并强制 `releaseSlot()` 回 `IDLE` |
| `desiredVolume` | `float`（线性标量） | `[0.0f, 1.0f]` | `1.0f` | 夹紧 `Math.max(0f, Math.min(1f, v))`；脚本传入 `NaN` 回退 `1.0f` |
| `currentGain` | `float`（线性标量） | `[0.0f, 1.0f]` | `0.0f` | 仅在 `{Idle, Initialized, Stopped, Prepared, Started, Paused, PlaybackCompleted}` 调 `setVolume()`；`PREPARING` 禁调，待 `onPrepared` 补设 |
| `fadeDurationMs` | `long`（毫秒 `ms`） | `>= 0` | `0` | `<= 0` 或非 `STARTED` 时跳过步进直接生效目标音量 |
| `prepareTimeoutMs` | `long`（毫秒 `ms`） | `1000..10000` | `4000` | 异步准备超时看门狗触发后等同 `OnError`，释放槽位静音继续剧本 |

### 2.2 精确演绎：“旧语音准备 → 新语音覆盖 → 旧回调到达 → 切后台 → 恢复”

以下全部状态校验与副作用按同一 `gameHandler` 串行队列执行（主线程仅置原子标志 `isUiResumed` 并向 `gameHandler` 投递生命周期事件）：

| 时序 | 触发源 / 线程 | 动作与前置条件 | 状态变化与幂等规则 |
|---|---|---|---|
| **T0** | `gameHandler` | 脚本请求播旧语音 `V10` | `VOICE.generation = 10`，`VOICE.state = PREPARING`，构造 `mp10` 调 `prepareAsync()`，挂 `4000 ms` 准备超时任务（携带 `gen=10`）。 |
| **T1** | `gameHandler` | 新语音 `V11` 覆盖（同槽抢占） | 1. **立即失效旧令牌**：`VOICE.generation = 11`。<br>2. 取消 `gen=10` 超时任务与渐变任务。<br>3. 清理 `mp10`：先将 `mp10` 所有监听器置 `null`，直接调 `mp10.release()`（若担心 `Preparing` 期底层 `release()` 耗时，可把 `mp10.release()` 交由单线程释放执行器 `releaseExecutor`，主游戏线程立即可创建 `mp11` **【工程建议】**）。<br>4. 创建 `mp11`，`VOICE.state = PREPARING`，设目标状态 `wantPlayOnPrepared = true`，调 `mp11.prepareAsync()`。 |
| **T2** | `gameHandler` | `mp10` 的旧 `MEDIA_PREPARED` 或 `MEDIA_ERROR` 延迟到达 | `EventHandler` 进入 `onPrepared(mp10)`（注：即使已调 `reset()`/`release()`，在临界窗口已出队的消息仍可能执行）。回调比对 `cbGen(10) != VOICE.generation(11)` **或** `mp10 != VOICE.activePlayer` → **直接 `return` 丢弃**（幂等无副作用）。 |
| **T3** | `main` → `gameHandler` | `Activity.onPause()` 切后台 | 主线程设 `isUiResumed = false`，向 `gameHandler` 投递 `ON_PAUSE`：<br>1. `VOICE.state` 当前为 `PREPARING`（`mp11` 未准备好）：**不可调 `mp11.pause()`**（[`MediaPlayer.java#L386`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L386) 在 `Initialized`/`Preparing` 调 `pause()` 违法/未定义），而是置 `VOICE.pausedByLifecycle = true`、`wantPlayOnPrepared = false`。<br>2. 对已 `STARTED` 的 BGM/SE 槽位调 `pause()` 并置 `pausedByLifecycle = true`。<br>3. 放弃音频焦点 `abandonAudioFocusRequest()`。 |
| **T4** | `gameHandler` | 后台期间 `mp11` 的 `onPrepared(mp11)` 到达 | 比对 `cbGen(11) == VOICE.generation(11)` 匹配！但检查 `!isUiResumed || VOICE.pausedByLifecycle || !focusController.hasFocus()` → 状态切为 `PAUSED_LIFECYCLE`（或 `PREPARED` 挂起），应用初始音量 `setVolume(...)`，**绝不调用 `mp11.start()`**！ |
| **T5** | `main` → `gameHandler` | `Activity.onResume()` 回到前台 | 主线程设 `isUiResumed = true`，向 `gameHandler` 投递 `ON_RESUME`：<br>1. 重申请焦点 `requestAudioFocus()`（此时为 top app）。<br>2. 若获焦且 `!userPaused && VOICE.pausedByLifecycle`：若 `VOICE.state == PAUSED_LIFECYCLE`（已 Prepared）则调 `mp11.start()` 切入 `STARTED`；若 `mp11` 仍在 `PREPARING`，仅恢复 `wantPlayOnPrepared = true`，等 T4 到达时启动。<br>3. 多次重复 `ON_RESUME` 时，因已清 `pausedByLifecycle = false` 且已在 `STARTED`，操作完全幂等。 |

### 2.3 特殊 URI、`AssetFileDescriptor` 与解码失败容错

1. **不可定位 URI（虚拟/流式 SAF 文档）** — **【源码证实】【工程建议】**  
   - 底层可能通过 `OnInfoListener` 上报 `MediaPlayer.MEDIA_INFO_NOT_SEEKABLE`（`801`，[`MediaPlayer.java#L4544`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L4544)）。  
   - **策略**：音频槽不依赖 `seekTo` 时仅记录不可定位标志并允许继续播放；若后续 BGM 需要无缝循环但流不支持 `seekTo(0)` 引发 `MEDIA_ERROR`，在 `OnErrorListener` 中捕获并静音释放，**不中断 MGSC 剧本**。
2. **`AssetFileDescriptor` 有偏移（`startOffset > 0`）或未知长度（`UNKNOWN_LENGTH == -1`）** — **【源码证实】**  
   - [`MediaPlayer.setDataSource(AssetFileDescriptor)`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L1253-L1264) 源码：当 `afd.getDeclaredLength() < 0` 时调用单参 `setDataSource(afd.getFileDescriptor())`，传给 native `offset = 0, length = 0x7ffffffffffffffL`（[`L1278`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L1278)）。  
   - **三项必守规则**：  
     1. 禁止手动把 `afd.getDeclaredLength()`（`-1`）直接传给三参 `setDataSource(fd, offset, length)`。  
     2. 若自定义分包/Provider 同时出现 `startOffset > 0` 与 `declaredLength == UNKNOWN_LENGTH (-1)`，单参 `setDataSource(afd)` 会错从文件头 `0` 读取！此时必须用 `ParcelFileDescriptor.getStatSize()` 计算 `actualLen = statSize - startOffset`（若 `statSize > startOffset`）调三参版本，或通过 `MediaDataSource`（API 23+）包装带偏移随机读。常规 SAF 单文件（`startOffset == 0`）直接调 `setDataSource(afd)` 并在返回后立即 `afd.close()`（[`MediaPlayer.java#L1245-L1246`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L1245-L1246) 保证返回后关闭安全，防止 fd 泄漏）。  
     3. 因 [`MediaPlayer.java#L1301-L1303`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L1301-L1303) 吞掉了 `IOException`，务必在 `setDataSource` 前校验 `afd != null`，并在 `prepareAsync()` 后挂接 `4000 ms` 超时看门狗。
3. **OGG / MP4 解码失败继续剧情** — **【源码证实】**  
   - 必须注册 `OnErrorListener` 并**始终返回 `true`**。若返回 `false` 或未注册，[`MediaPlayer.EventHandler`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L3609-L3618) 会再触发 `OnCompletionListener`。  
   - 遇到 `MEDIA_ERROR_MALFORMED (-1007)`、`MEDIA_ERROR_UNSUPPORTED (-1010)`、`MEDIA_ERROR_IO (-1004)`、`MEDIA_ERROR_TIMED_OUT (-110)`、`MEDIA_ERROR_UNKNOWN (1)` 或 `MEDIA_ERROR_SERVER_DIED (100)` 时：释放该槽 `MediaPlayer` 回 `IDLE`，按静音处理（若 BGM/SE 失败不阻断台词；若 VOICE 失败同时通知口型/自动推进模块视为“无声或已结束”继续脚本，避免自动推进死等语音完成回调）。

### 2.4 音量渐变算法（50Hz 步进 + 状态守卫）

- 单位：进度 `u ∈ [0.0f, 1.0f]`，时间 `SystemClock.uptimeMillis()`（`ms`），步长 `20 ms`。
- 感知曲线：`MediaPlayer.setVolume(g, g)` 接受线性振幅标量 `[0.0f, 1.0f]`（[`MediaPlayer.java#L2375-L2376`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L2375-L2376)）。淡入/淡出用平方曲线 `gain = startGain + (targetGain - startGain) * (u * u)`（淡出时可反向 `1 - (1 - u)^2` 或指数插值，避免线性滑杆听感突变）。
- 状态守卫：仅允许在 `PREPARED / STARTED / PAUSED` 调 `setVolume()`；若渐变到达终点且 `stopAfterFade == true`（如淡出停止 BGM），停止并释放该槽；若中途被同槽新曲目抢占或 `onPause()` 触发，`generation` 与 `fadeId` 自动使旧步进消息作废。

---

## 3. `VideoView` 最小状态机与单次脚本恢复

### 3.1 `VideoView` 自带焦点与自建焦点冲突核查

- **结论**：**存在严重冲突，必须禁用 `VideoView` 自带焦点** — **【源码证实】**
  - [`VideoView.java#L140`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L140) 默认 `mAudioFocusType = AudioManager.AUDIOFOCUS_GAIN`。
  - [`openVideo()`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L382-L385) 调用 `mAudioManager.requestAudioFocus(null, mAudioAttributes, mAudioFocusType, 0)`；由于监听器为 `null`，其 `clientId` 与宿主带监听器的 `AudioFocusRequest` 不同（[`AudioManager.java#L4355-L4360`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/AudioManager.java#L4355-L4360)），导致宿主 `FocusRequester` 被压失焦并弹出栈；`VideoView` 自身又因为传了 `null` 而无法感知后续来电等焦点丢失。
  - **解决方案**：在 `VideoView` 初始化后立即调用 `videoView.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)`（[`VideoView.java#L305-L314`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L305-L314)，API 26+ 均支持）。

### 3.2 `VideoView` 最小状态机与单次恢复不变量

**核心不变量**：
1. 每次脚本下发播片分配全局单调递增 `long videoToken`（`>= 1`），并设 `boolean scriptResumedForToken = false`。
2. 任何结束路径（自然结束 `ON_COMPLETION`、跳过 `USER_SKIP`、错误 `ON_ERROR`、准备超时）**必须且只能**通过单一入口 `finishVideoOnce(token, reason)` 恢复脚本：检查 `token == currentVideoToken && !scriptResumedForToken && currentProcessInstanceId.equals(ownerProcessId)`，通过后立即置 `scriptResumedForToken = true`、状态转 `FINISHED`、`stopPlayback()`、隐藏视频层，再向 `gameHandler` 派发一次 JNI 恢复脚本回调。
3. **进程级令牌 `PROCESS_INSTANCE_ID`**：静态 `final String`（进程启动时生成 UUID，存入 `onSaveInstanceState`）。Activity 旋转/配置重建时两者相等（允许恢复视频续播）；进程被杀冷重启时两者不等，此时 C++17 MGSC 内存现场已重置，**严禁**依据残留 `Bundle` 触发旧 `videoToken` 的脚本恢复，改为进入宿主冷启动/自动读档恢复流程。

#### `VideoView` 状态迁移表

| 当前状态 | 事件 | 条件 / 动作 | 下一状态 | 恢复脚本次数 |
|---|---|---|---|---|
| `IDLE` | `PLAY_VIDEO(uri, token)` | 暂停/静音 BGM+VOICE 槽；申请主焦点（失败则静音播画）；设 `AUDIOFOCUS_NONE`；`setVideoURI(uri)` + 挂准备超时 | `OPENING` | `0` |
| `OPENING` | `ON_PREPARED` | 若 `savedPosMs > 0` 则 `seekTo(savedPosMs)`；若前台且未失焦则 `start()`，否则停在首帧/挂起 | `PLAYING` / `PAUSED_LIFECYCLE` | `0` |
| `OPENING` / `PLAYING` / `PAUSED_*` | `ON_COMPLETION` / `USER_SKIP` / `ON_ERROR`（返回 `true`） / `PREPARE_TIMEOUT` | 调用 `finishVideoOnce(token, reason)`：`stopPlayback()`、隐藏视图、归还主线程脚本恢复 | `FINISHED` | **`+1`（总计 `1`）** |
| `FINISHED` | 任何延迟的 `ON_COMPLETION` / `ON_ERROR` / `USER_SKIP` | 被 `!scriptResumedForToken` 与 `state == FINISHED` 拦截 | `FINISHED` | `0`（总计仍为 `1`） |
| `OPENING` / `PLAYING` | `ON_PAUSE` / `SURFACE_DESTROYED` | 记录有效进度 `if (isInPlaybackState()) savedPosMs = getCurrentPosition()`；不恢复脚本；`surfaceDestroyed` 内部会调 `release(true)`（[`VideoView.java#L702`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L702)） | `PAUSED_LIFECYCLE` | `0` |
| `PAUSED_LIFECYCLE` | `ON_RESUME`（含同进程 Activity 重建） | 重新申请焦点（target 35 失败则静音）；重新 `setVideoURI(uri)`、`seekTo(savedPosMs)`、`start()` | `OPENING` → `PLAYING` | `0` |
| `PAUSED_LIFECYCLE` / `PLAYING` | `ACTIVITY_RECREATE`（`onSaveInstanceState`） | 保存 `{PROCESS_INSTANCE_ID, videoToken, uri, savedPosMs, videoState, scriptResumedForToken}` | 重建后恢复原状态 | `0` |
| 任意 | `PROCESS_DEATH` 后重启 | `savedBundle.processId != PROCESS_INSTANCE_ID` → 丢弃过期 `videoToken`，走冷启动/读档流程 | `IDLE` | `0`（不触旧回调） |

> 注：[`VideoView.openVideo()`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L431-L442) 捕获 `IOException`/`IllegalArgumentException` 时未释放已新建的 `mMediaPlayer`；因此 `OnErrorListener` 内务必调 `videoView.stopPlayback()` 兜底释放资源。

---

## 4. API 矩阵、Java 8 伪代码、设备差异与验证资产

### 4.1 API 矩阵

| API / 方法 | 最低 API | 适用版本变化 | 关键行为与工程要求 |
|---|---|---|---|
| `AudioFocusRequest.Builder` + `AudioManager.requestAudioFocus(AudioFocusRequest)` | 26 | 35+ 非 top/FGS 返回 `AUDIOFOCUS_REQUEST_FAILED` | 用 `setOnAudioFocusChangeListener(listener, gameHandler)` 绑定到游戏线程；保存同一实例供 `abandonAudioFocusRequest()` 使用（[文档](https://developer.android.com/reference/android/media/AudioFocusRequest.Builder)）。 |
| `AudioAttributes.Builder` | 21 | 26+ 取代流类型；31+ 决定自动 duck/fade | 统一宿主焦点用 `USAGE_GAME` + `CONTENT_TYPE_MUSIC`；语音 `MediaPlayer` 可用 `CONTENT_TYPE_SPEECH` 以便系统识别语音频道。 |
| `AudioFocusRequest.Builder.setWillPauseWhenDucked(boolean)` | 26 | 26+ 决定是否接收 `CAN_DUCK` | `false` 时非语音由系统自动 -14 dB duck；`true` 时强制收回调且跳过 31+ 系统淡出。 |
| `AudioManager.ACTION_AUDIO_BECOMING_NOISY` + `registerReceiver` | 3 | 34+ 动态注册原则上要 flag，系统广播例外 | 保护系统广播（[`AndroidManifest.xml#L319`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/res/AndroidManifest.xml#L319)），前台播放态动态注册，收到立即暂停并清 `resumeOnFocusGain = false`（[文档#becoming-noisy](https://developer.android.com/guide/topics/media-apps/volume-and-earphones#becoming-noisy)）。 |
| `MediaPlayer.prepareAsync()` / `setAudioAttributes()` | 1 / 21 | 全版本 | 严禁在 `HandlerThread` 调同步 `prepare()`；`setAudioAttributes` 必须在 `prepareAsync()` 前调用（[`MediaPlayer.java#L421-L423`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L421-L423)）。 |
| `MediaPlayer.setDataSource(AssetFileDescriptor)` | 24 | 全版本 | 若 `declaredLength < 0` 且 `startOffset > 0` 会丢失偏移；调完后立即 `afd.close()`（[`MediaPlayer.java#L1245-L1264`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L1245-L1264)）。 |
| `MediaPlayer.setVolume(float, float)` | 1 | 31+ 与系统 `VolumeShaper` 叠加生效 | 参数为线性标量 `0.0f..1.0f`，禁止在 `Preparing`/`Error`/`End` 状态调用（[`MediaPlayer.java#L509-L513`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L509-L513)）。 |
| `VideoView.setAudioFocusRequest(int)` | 26 | 26+ | **必调 `AudioManager.AUDIOFOCUS_NONE`**，关闭自带焦点管理（[文档](https://developer.android.com/reference/android/widget/VideoView#setAudioFocusRequest(int))）。 |

### 4.2 Java 8 工程参考伪代码（【工程建议】）

> 说明：以下为严格 Java 8 语法占位参考（包名 `com.example.higu.media`），可由工程师直接对接 JNI 桥梁。

```java
package com.example.higu.media;

import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.widget.VideoView;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class GameMediaHost {

    public enum SlotId { BGM, VOICE, SE_0 }
    public enum SlotState { IDLE, PREPARING, PREPARED, STARTED, PAUSED_LIFECYCLE, PAUSED_FOCUS, PAUSED_USER }
    public enum VideoState { IDLE, OPENING, PLAYING, PAUSED_LIFECYCLE, FINISHED }

    public static final String PROCESS_INSTANCE_ID = UUID.randomUUID().toString();
    private static final long PREPARE_TIMEOUT_MS = 4000L;
    private static final long FADE_STEP_MS = 20L;

    private final Context appContext;
    private final Handler gameHandler; // 唯一游戏 HandlerThread 的 Handler
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AudioManager audioManager;
    private final ExecutorService releaseExecutor = Executors.newSingleThreadExecutor();
    private final ScriptBridge scriptBridge;

    private volatile boolean uiResumed = false;
    private boolean userPaused = false;
    private boolean resumeOnFocusGain = false;
    private boolean hasAudioFocus = false;
    private boolean focusDuckActive = false;
    private boolean pendingFocusRetryOnWindowFocus = false;
    private boolean noisyRegistered = false;

    private final AudioAttributes gameAudioAttrs = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build();
    private final AudioFocusRequest focusRequest;

    private static final class AudioSlot {
        final SlotId id;
        long generation = 0L;
        long fadeToken = 0L;
        Object prepareTimeoutToken = null;
        SlotState state = SlotState.IDLE;
        MediaPlayer player = null;
        Uri pendingUri = null;
        long pendingFadeInMs = 0L;
        boolean looping = false;
        boolean wantPlayOnPrepared = false;
        boolean pausedByLifecycle = false;
        boolean pausedByFocus = false;
        float desiredVolume = 1.0f;
        float appliedGain = 0.0f;

        AudioSlot(SlotId id) { this.id = id; }
    }

    private final Map<SlotId, AudioSlot> slots = new HashMap<SlotId, AudioSlot>();

    // VideoView 状态机字段（主线程维护，通过 scriptBridge 通知 gameHandler）
    private VideoView videoView;
    private VideoState videoState = VideoState.IDLE;
    private long currentVideoToken = 0L;
    private boolean scriptResumedForToken = false;
    private Uri currentVideoUri = null;
    private int savedVideoPositionMs = 0;

    public interface ScriptBridge {
        void onVideoFinishedOnGameThread(long token, String reason);
    }

    public GameMediaHost(Context context, Looper gameLooper, ScriptBridge bridge) {
        this.appContext = context.getApplicationContext();
        this.gameHandler = new Handler(gameLooper);
        this.scriptBridge = bridge;
        this.audioManager = (AudioManager) appContext.getSystemService(Context.AUDIO_SERVICE);

        for (SlotId id : SlotId.values()) {
            slots.put(id, new AudioSlot(id));
        }
        this.focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(gameAudioAttrs)
                .setWillPauseWhenDucked(false)
                .setAcceptsDelayedFocusGain(false)
                .setOnAudioFocusChangeListener(this::onAudioFocusChangedOnGameThread, gameHandler)
                .build();
    }

    // --- 1. 焦点与 Noisy 管理（调用均在 gameHandler 或经由主线程投递） ---

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                gameHandler.post(() -> handleUserOrNoisyPause());
            }
        }
    };

    private boolean ensureAudioFocusForPlayback() {
        if (hasAudioFocus) {
            return true;
        }
        if (!uiResumed) {
            pendingFocusRetryOnWindowFocus = true;
            return false; // target 35 非前台禁止申请焦点：直接静音降级
        }
        int res = audioManager.requestAudioFocus(focusRequest);
        if (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            hasAudioFocus = true;
            focusDuckActive = false;
            pendingFocusRetryOnWindowFocus = false;
            return true;
        }
        // AUDIOFOCUS_REQUEST_FAILED（含 target 35 过渡窗口非 top app 场景）
        hasAudioFocus = false;
        pendingFocusRetryOnWindowFocus = true;
        return false;
    }

    private void abandonFocusIfHeld() {
        if (hasAudioFocus) {
            audioManager.abandonAudioFocusRequest(focusRequest);
            hasAudioFocus = false;
            focusDuckActive = false;
        }
        resumeOnFocusGain = false;
    }

    private void onAudioFocusChangedOnGameThread(int focusChange) {
        switch (focusChange) {
            case AudioManager.AUDIOFOCUS_GAIN:
                hasAudioFocus = true;
                focusDuckActive = false;
                if (uiResumed && !userPaused && resumeOnFocusGain) {
                    resumeOnFocusGain = false;
                    resumeFocusPausedSlots();
                } else {
                    refreshAllActiveVolumes();
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                focusDuckActive = true;
                refreshAllActiveVolumes();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                hasAudioFocus = false;
                resumeOnFocusGain = !userPaused && hasAnyAudiblePlayback();
                pauseAllForFocusLoss();
                break;
            case AudioManager.AUDIOFOCUS_LOSS:
                hasAudioFocus = false;
                resumeOnFocusGain = false; // 永久失焦不自动恢复
                pauseAllForFocusLoss();
                break;
            default:
                break;
        }
    }

    // --- 2. 异步准备、同槽抢占、AFD 偏移/未知长度处理与隔离 ---

    public void playSlotAsync(final SlotId slotId, final Uri contentUri, final boolean looping,
                              final float volume, final long fadeInMs) {
        gameHandler.post(() -> {
            final AudioSlot slot = slots.get(slotId);
            final long gen = ++slot.generation;
            slot.fadeToken++;
            teardownPlayer(slot); // 先断开旧监听并异步释放，保证不阻塞 gameHandler

            slot.looping = looping;
            slot.desiredVolume = clamp01(volume);
            slot.pendingUri = contentUri;
            slot.pendingFadeInMs = fadeInMs;
            slot.pausedByLifecycle = !uiResumed;
            slot.pausedByFocus = false;
            slot.wantPlayOnPrepared = uiResumed && !userPaused;

            if (!uiResumed || (slot.wantPlayOnPrepared && !ensureAudioFocusForPlayback())) {
                // target 35 非前台或未获焦：不阻塞剧本，置为 PAUSED_FOCUS 静音待命，回前台获焦后补播
                slot.state = SlotState.PAUSED_FOCUS;
                slot.pausedByFocus = true;
                slot.wantPlayOnPrepared = false;
                return;
            }
            slot.pendingUri = null;

            final MediaPlayer mp = new MediaPlayer(); // 绑定到 gameHandler.getLooper()
            slot.player = mp;
            slot.state = SlotState.PREPARING;
            final AudioAttributes attrs = (slotId == SlotId.VOICE)
                    ? new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
                    : gameAudioAttrs;
            mp.setAudioAttributes(attrs);
            mp.setLooping(looping);

            mp.setOnPreparedListener(readyMp -> {
                if (gen != slot.generation || readyMp != slot.player) {
                    return; // 过期回调隔离
                }
                if (slot.prepareTimeoutToken != null) {
                    gameHandler.removeCallbacksAndMessages(slot.prepareTimeoutToken);
                    slot.prepareTimeoutToken = null;
                }
                slot.state = SlotState.PREPARED;
                if (!uiResumed || slot.pausedByLifecycle) {
                    slot.state = SlotState.PAUSED_LIFECYCLE;
                    return;
                }
                if (!hasAudioFocus) {
                    slot.state = SlotState.PAUSED_FOCUS;
                    slot.pausedByFocus = true;
                    return;
                }
                float initialGain = (fadeInMs > 0L) ? 0.0f : effectiveGain(slot);
                safeSetVolume(readyMp, initialGain);
                slot.appliedGain = initialGain;
                readyMp.start();
                slot.state = SlotState.STARTED;
                if (fadeInMs > 0L) {
                    startVolumeFade(slot, gen, initialGain, effectiveGain(slot), fadeInMs, false);
                }
            });

            mp.setOnCompletionListener(doneMp -> {
                if (gen != slot.generation || doneMp != slot.player) {
                    return;
                }
                if (!slot.looping) {
                    slot.generation++;
                    teardownPlayer(slot);
                    slot.state = SlotState.IDLE;
                }
            });

            mp.setOnErrorListener((errMp, what, extra) -> {
                if (gen == slot.generation && errMp == slot.player) {
                    slot.generation++;
                    teardownPlayer(slot);
                    slot.state = SlotState.IDLE;
                }
                return true; // 必须返回 true，阻止再触发 OnCompletion 与系统弹窗
            });

            if (!bindSafDataSource(mp, contentUri)) {
                slot.generation++;
                teardownPlayer(slot);
                slot.state = SlotState.IDLE; // 数据源异常，静音继续剧本
                return;
            }

            // 准备超时看门狗（兜底 MediaPlayer.java#L1301 吞 IOException 情况）
            final Object timeoutToken = new Object();
            slot.prepareTimeoutToken = timeoutToken;
            gameHandler.postAtTime(() -> {
                if (gen == slot.generation && slot.state == SlotState.PREPARING) {
                    slot.generation++;
                    teardownPlayer(slot);
                    slot.state = SlotState.IDLE;
                }
            }, timeoutToken, SystemClock.uptimeMillis() + PREPARE_TIMEOUT_MS);

            try {
                mp.prepareAsync();
            } catch (IllegalStateException ex) {
                slot.generation++;
                teardownPlayer(slot);
                slot.state = SlotState.IDLE;
            }
        });
    }

    private boolean bindSafDataSource(MediaPlayer mp, Uri uri) {
        ContentResolver resolver = appContext.getContentResolver();
        try (AssetFileDescriptor afd = resolver.openAssetFileDescriptor(uri, "r")) {
            if (afd == null) {
                return false;
            }
            long offset = afd.getStartOffset();
            long length = afd.getDeclaredLength();
            if (length >= 0L) {
                mp.setDataSource(afd.getFileDescriptor(), offset, length);
            } else if (offset > 0L) {
                // 规避 MediaPlayer.setDataSource(afd) 在 UNKNOWN_LENGTH 时忽略 startOffset 的缺陷
                long statSize = afd.getParcelFileDescriptor().getStatSize();
                if (statSize > offset) {
                    mp.setDataSource(afd.getFileDescriptor(), offset, statSize - offset);
                } else {
                    return false; // 不可定位且有未知偏移，跳过以保剧本推进
                }
            } else {
                mp.setDataSource(afd);
            }
            return true; // try-with-resources 在此立即安全关闭 afd（MediaPlayer.java#L1245）
        } catch (IOException | SecurityException | IllegalArgumentException | IllegalStateException e) {
            return false;
        }
    }

    private void teardownPlayer(AudioSlot slot) {
        if (slot.prepareTimeoutToken != null) {
            gameHandler.removeCallbacksAndMessages(slot.prepareTimeoutToken);
            slot.prepareTimeoutToken = null;
        }
        final MediaPlayer old = slot.player;
        slot.player = null;
        if (old != null) {
            old.setOnPreparedListener(null);
            old.setOnCompletionListener(null);
            old.setOnErrorListener(null);
            releaseExecutor.execute(() -> {
                try {
                    old.release();
                } catch (RuntimeException ignored) { }
            });
        }
    }

    private void startVolumeFade(final AudioSlot slot, final long gen, final float from,
                                 final float to, final long durationMs, final boolean stopAtEnd) {
        final long fadeId = ++slot.fadeToken;
        final long startMs = SystemClock.uptimeMillis();
        final Runnable step = new Runnable() {
            @Override
            public void run() {
                if (gen != slot.generation || fadeId != slot.fadeToken || slot.player == null) {
                    return;
                }
                if (slot.state != SlotState.STARTED && slot.state != SlotState.PREPARED
                        && slot.state != SlotState.PAUSED_FOCUS) {
                    return;
                }
                float u = Math.min(1.0f, (SystemClock.uptimeMillis() - startMs) / (float) durationMs);
                float curved = (to >= from) ? (u * u) : (1.0f - (1.0f - u) * (1.0f - u));
                float g = from + (to - from) * curved;
                safeSetVolume(slot.player, g);
                slot.appliedGain = g;
                if (u < 1.0f) {
                    gameHandler.postDelayed(this, FADE_STEP_MS);
                } else if (stopAtEnd) {
                    slot.generation++;
                    teardownPlayer(slot);
                    slot.state = SlotState.IDLE;
                }
            }
        };
        gameHandler.post(step);
    }

    // --- 3. 生命周期（onPause / onResume / onWindowFocusChanged） ---

    public void onActivityPause() {
        uiResumed = false;
        if (noisyRegistered) {
            try {
                appContext.unregisterReceiver(noisyReceiver);
            } catch (IllegalArgumentException ignored) { }
            noisyRegistered = false;
        }
        gameHandler.postAtFrontOfQueue(() -> {
            resumeOnFocusGain = false;
            for (AudioSlot slot : slots.values()) {
                slot.fadeToken++;
                if (slot.state == SlotState.PREPARING) {
                    slot.pausedByLifecycle = true;
                    slot.wantPlayOnPrepared = false;
                } else if (slot.state == SlotState.STARTED) {
                    if (slot.player != null) {
                        try { slot.player.pause(); } catch (IllegalStateException ignored) { }
                    }
                    slot.state = SlotState.PAUSED_LIFECYCLE;
                    slot.pausedByLifecycle = true;
                }
            }
            abandonFocusIfHeld();
        });
        pauseVideoOnMainThread();
    }

    public void onActivityResume() {
        uiResumed = true;
        if (!noisyRegistered) {
            appContext.registerReceiver(noisyReceiver,
                    new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
            noisyRegistered = true;
        }
        gameHandler.post(() -> retryAudioAfterForeground());
        resumeVideoOnMainThread();
    }

    public void onWindowFocusChanged(boolean hasFocus) {
        if (hasFocus && uiResumed) {
            gameHandler.post(() -> {
                if (pendingFocusRetryOnWindowFocus) {
                    retryAudioAfterForeground();
                }
            });
        }
    }

    private void retryAudioAfterForeground() {
        if (!uiResumed || userPaused) {
            return;
        }
        boolean needAny = false;
        for (AudioSlot s : slots.values()) {
            if (s.pausedByLifecycle || s.pausedByFocus) {
                needAny = true;
                break;
            }
        }
        if (!needAny) {
            return;
        }
        if (!ensureAudioFocusForPlayback()) {
            return;
        }
        for (AudioSlot s : slots.values()) {
            if (s.player == null && s.pendingUri != null
                    && (s.pausedByLifecycle || s.pausedByFocus)) {
                Uri uriToPlay = s.pendingUri;
                s.pendingUri = null;
                playSlotAsync(s.id, uriToPlay, s.looping, s.desiredVolume, s.pendingFadeInMs);
            } else if (s.player != null && (s.state == SlotState.PAUSED_LIFECYCLE
                    || s.state == SlotState.PAUSED_FOCUS || s.state == SlotState.PREPARED)) {
                s.pausedByLifecycle = false;
                s.pausedByFocus = false;
                safeSetVolume(s.player, effectiveGain(s));
                try {
                    s.player.start();
                    s.state = SlotState.STARTED;
                } catch (IllegalStateException ignored) { }
            }
        }
    }

    // --- 4. VideoView 单次恢复状态机（主线程调用） ---

    public void attachVideoView(VideoView vv) {
        this.videoView = vv;
        vv.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE); // 关闭自带焦点，防止与宿主冲突
        vv.setAudioAttributes(gameAudioAttrs);
    }

    public void startVideo(final Uri uri, final long token, final int startPosMs) {
        mainHandler.post(() -> {
            currentVideoToken = token;
            scriptResumedForToken = false;
            currentVideoUri = uri;
            savedVideoPositionMs = startPosMs;
            videoState = VideoState.OPENING;
            if (videoView == null) {
                finishVideoOnce(token, "NO_VIEW");
                return;
            }
            videoView.setOnPreparedListener(mp -> {
                if (token != currentVideoToken || videoState == VideoState.FINISHED) {
                    return;
                }
                if (savedVideoPositionMs > 0) {
                    videoView.seekTo(savedVideoPositionMs);
                }
                if (uiResumed) {
                    videoView.start();
                    videoState = VideoState.PLAYING;
                } else {
                    videoState = VideoState.PAUSED_LIFECYCLE;
                }
            });
            videoView.setOnCompletionListener(mp -> finishVideoOnce(token, "COMPLETION"));
            videoView.setOnErrorListener((mp, what, extra) -> {
                finishVideoOnce(token, "ERROR_" + what);
                return true;
            });
            videoView.setVideoURI(uri);
        });
    }

    public void skipCurrentVideo() {
        mainHandler.post(() -> finishVideoOnce(currentVideoToken, "USER_SKIP"));
    }

    private void finishVideoOnce(final long token, final String reason) {
        if (token <= 0L || token != currentVideoToken || scriptResumedForToken) {
            return;
        }
        scriptResumedForToken = true;
        videoState = VideoState.FINISHED;
        if (videoView != null) {
            try { videoView.stopPlayback(); } catch (RuntimeException ignored) { }
        }
        gameHandler.post(() -> scriptBridge.onVideoFinishedOnGameThread(token, reason));
    }

    private void pauseVideoOnMainThread() {
        mainHandler.post(() -> {
            if (videoView != null && (videoState == VideoState.PLAYING || videoState == VideoState.OPENING)) {
                if (videoView.isPlaying()) {
                    savedVideoPositionMs = videoView.getCurrentPosition();
                    videoView.pause();
                }
                videoState = VideoState.PAUSED_LIFECYCLE;
            }
        });
    }

    private void resumeVideoOnMainThread() {
        mainHandler.post(() -> {
            if (videoView != null && videoState == VideoState.PAUSED_LIFECYCLE
                    && !scriptResumedForToken && currentVideoUri != null) {
                videoState = VideoState.OPENING;
                videoView.setVideoURI(currentVideoUri); // surfaceDestroyed 已 release(true)，需重开并 seek
            }
        });
    }

    public void saveVideoInstanceState(Bundle out) {
        out.putString("proc_id", PROCESS_INSTANCE_ID);
        out.putLong("video_token", currentVideoToken);
        out.putString("video_state", videoState.name());
        out.putBoolean("script_resumed", scriptResumedForToken);
        out.putInt("video_pos_ms", savedVideoPositionMs);
        if (currentVideoUri != null) {
            out.putString("video_uri", currentVideoUri.toString());
        }
    }

    public void restoreVideoInstanceState(Bundle in) {
        if (in == null || !PROCESS_INSTANCE_ID.equals(in.getString("proc_id"))) {
            return; // 跨进程被杀冷启：忽略旧令牌，不触发脚本恢复
        }
        currentVideoToken = in.getLong("video_token", 0L);
        scriptResumedForToken = in.getBoolean("script_resumed", false);
        savedVideoPositionMs = in.getInt("video_pos_ms", 0);
        String u = in.getString("video_uri");
        currentVideoUri = (u != null) ? Uri.parse(u) : null;
        videoState = VideoState.valueOf(in.getString("video_state", VideoState.IDLE.name()));
        if (videoState == VideoState.PLAYING || videoState == VideoState.OPENING) {
            videoState = VideoState.PAUSED_LIFECYCLE;
        }
    }

    // --- 辅助方法占位 ---
    private void handleUserOrNoisyPause() {
        userPaused = true;
        resumeOnFocusGain = false;
        for (AudioSlot s : slots.values()) {
            if (s.state == SlotState.STARTED && s.player != null) {
                try { s.player.pause(); } catch (IllegalStateException ignored) { }
                s.state = SlotState.PAUSED_USER;
            }
        }
    }
    private void pauseAllForFocusLoss() {
        for (AudioSlot s : slots.values()) {
            if (s.state == SlotState.STARTED && s.player != null) {
                try { s.player.pause(); } catch (IllegalStateException ignored) { }
                s.state = SlotState.PAUSED_FOCUS;
                s.pausedByFocus = true;
            }
        }
    }
    private void resumeFocusPausedSlots() {
        for (AudioSlot s : slots.values()) {
            if (s.state == SlotState.PAUSED_FOCUS && s.player != null) {
                s.pausedByFocus = false;
                safeSetVolume(s.player, effectiveGain(s));
                try { s.player.start(); s.state = SlotState.STARTED; } catch (IllegalStateException ignored) { }
            }
        }
    }
    private boolean hasAnyAudiblePlayback() {
        for (AudioSlot s : slots.values()) {
            if (s.state == SlotState.STARTED) { return true; }
        }
        return false;
    }
    private void refreshAllActiveVolumes() {
        for (AudioSlot s : slots.values()) {
            if (s.player != null && (s.state == SlotState.STARTED || s.state == SlotState.PREPARED)) {
                safeSetVolume(s.player, effectiveGain(s));
            }
        }
    }
    private float effectiveGain(AudioSlot s) {
        return focusDuckActive ? s.desiredVolume * 0.25f : s.desiredVolume;
    }
    private static void safeSetVolume(MediaPlayer mp, float v) {
        try { mp.setVolume(v, v); } catch (IllegalStateException ignored) { }
    }
    private static float clamp01(float v) {
        return Float.isNaN(v) ? 1.0f : Math.max(0.0f, Math.min(1.0f, v));
    }
}
```

### 4.3 设备相关行为单列（【待实机确认】）

1. **厂商后台策略与窗口切换过渡态**：部分 OEM（MIUI / ColorOS / OneUI）在手势上滑悬停、浮窗或游戏助手遮罩弹出时，`Activity` 的 top-resumed 状态与 `onWindowFocusChanged` 时序可能略晚于 `onResume()`，影响 target 35 `OP_TAKE_AUDIO_FOCUS` 判定；需实机验证 `onWindowFocusChanged(true)` 补申请。
2. **第三方 SAF `DocumentsProvider` 行为差异**：部分网盘/第三方文件管理器 Provider 返回不可 seek 流、错误 `StatSize` 或仅在 `openAssetFileDescriptor` 时触发远端读取，导致准备耗时超过 `1 s`，需按实机测试调整 `PREPARE_TIMEOUT_MS`。
3. **蓝牙固件 / OEM 硬件混音的 Duck 与淡出曲线**：虽然 AOSP [`PlaybackActivityMonitor`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/PlaybackActivityMonitor.java#L93-L143) 定义了 `DUCK_VSHAPE`（0.2f）和 `FadeConfigurations`（2000 ms），部分车载或定制 ROM 的 `FadeManagerConfiguration` / 蓝牙绝对音量曲线与 AOSP 默认值存在差异；另外耳机拔出后蓝牙 A2DP `ACTION_AUDIO_BECOMING_NOISY` 在不同固件上可能有数十至数百毫秒延迟。

### 4.4 可执行真机手测步骤（对应 10-01 至 10-08）

- **准备工作**：构建 `targetSdk = 35`、`minSdk = 26` 测试包，接入可触发 BGM、VOICE、SE 与 MP4 过场影片的测试脚本入口，准备一份损坏 OGG 文件放入 SAF 目录。
- **手测清单**：
  1. **10-01（target 35 后台焦点拒绝）**：执行 `adb shell cmd appops set <pkg> TAKE_AUDIO_FOCUS ignore` 或脚本切曲瞬间按 Home 退后台，确认不崩溃、不卡剧本；恢复权限/回前台后自动恢复发声。
  2. **10-02（同槽覆盖 + 旧回调 + 切后台）**：快速连点两句语音台词后立刻按电源键锁屏，1 秒后解锁回前台，核对仅第二句语音发声、第一句绝不串音。
  3. **10-03（Duck 与系统淡出）**：在仅播 BGM 时触发系统导航/短语音提示，确认压低约 -14 dB 后自动还原；随后从后台音乐播放器点击播放抢焦，确认 BGM 约 2 秒淡出并暂停，音乐停止后不自动抢播。
  4. **10-04（蓝牙/有线耳机断开）**：戴耳机播放 BGM+语音时直接断开蓝牙/拔下有线耳机，确认立刻静音暂停且外放不炸音；重连耳机前不会自行恢复。
  5. **10-05（畸形 OGG / 偏移 AFD 容错）**：在 SAF 目录放置截断头文件的 `.ogg` 触发播放，确认无系统弹窗、无崩溃、剧本继续向后推进。
  6. **10-06（VideoView 跳过与完成/错误竞态）**：在播 MP4 过场时狂点跳过并注入异常，确认 `VideoView` 未抢占宿主焦点且剧本仅前进一次。
  7. **10-07（VideoView 切后台与 Activity 重建）**：播放 MP4 至中段开启分屏或修改系统深色模式触发 Activity 重建，确认回前台从断点续播并在结束时只恢复一次剧本。
  8. **10-08（VideoView 期间进程被杀）**：播 MP4 时切后台执行 `adb shell am kill <pkg>` 后从最近任务重开应用，确认不会用过期 `videoToken` 误触发脚本回调，而是走冷启动/读档恢复。

### 4.5 最小测试向量（合法 JSON 数组）

```json
[
  {
    "id": "10-01",
    "initial": {
      "targetSdk": 35,
      "deviceApi": 35,
      "appTopState": "BACKGROUND",
      "hasForegroundService": false,
      "focusState": "NONE",
      "bgmSlot": {
        "state": "IDLE",
        "generation": 1,
        "desiredVolume": 0.8
      }
    },
    "events": [
      {
        "tMs": 0,
        "thread": "gameHandler",
        "action": "SCRIPT_PLAY_BGM",
        "uri": "content://com.example.higu.provider/bgm/01.ogg"
      }
    ],
    "expected": {
      "requestAudioFocusResult": "AUDIOFOCUS_REQUEST_FAILED",
      "focusState": "NONE",
      "bgmSlotState": "PAUSED_FOCUS",
      "audibleOutput": false,
      "scriptBlocked": false,
      "retryOnWindowFocusGained": true
    },
    "evidence": {
      "aosp": "https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/HardeningEnforcer.java#L138-L165",
      "docs": "https://developer.android.com/about/versions/15/behavior-changes-15#audio-focus"
    },
    "manual_check": "1. 在 API 35 设备安装 targetSdk=35 构建。\n2. 触发场景切换前按 Home 退后台（或使用 adb shell cmd appops set <pkg> TAKE_AUDIO_FOCUS ignore 模拟非前台焦点受限）。\n3. 确认 requestAudioFocus 返回 AUDIOFOCUS_REQUEST_FAILED(-1)，切回前台后剧本未卡死且获焦后恢复 BGM。"
  },
  {
    "id": "10-02",
    "initial": {
      "targetSdk": 35,
      "deviceApi": 35,
      "appTopState": "TOP_RESUMED",
      "focusState": "GRANTED",
      "voiceSlot": {
        "state": "PREPARING",
        "generation": 10,
        "uri": "content://com.example.higu.provider/voice/v10.ogg"
      }
    },
    "events": [
      {
        "tMs": 20,
        "thread": "gameHandler",
        "action": "SCRIPT_PLAY_VOICE",
        "uri": "content://com.example.higu.provider/voice/v11.ogg"
      },
      {
        "tMs": 35,
        "thread": "gameHandler",
        "action": "MP_ON_PREPARED",
        "playerGeneration": 10
      },
      {
        "tMs": 50,
        "thread": "main",
        "action": "ACTIVITY_ON_PAUSE"
      },
      {
        "tMs": 60,
        "thread": "gameHandler",
        "action": "MP_ON_PREPARED",
        "playerGeneration": 11
      },
      {
        "tMs": 500,
        "thread": "main",
        "action": "ACTIVITY_ON_RESUME"
      }
    ],
    "expected": {
      "activeGeneration": 11,
      "staleCallbackIgnoredCount": 1,
      "v10Started": false,
      "v11StateAtT60": "PAUSED_LIFECYCLE",
      "v11StartedAtT500": true,
      "focusAbandonAtPause": true,
      "focusReacquiredAtResume": true
    },
    "evidence": {
      "aosp": "https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L687-L694",
      "docs": "https://developer.android.com/reference/android/media/MediaPlayer#prepareAsync()"
    },
    "manual_check": "1. 在对话界面快速连点两句语音台词（新语音覆盖准备中的旧语音）。\n2. 覆盖后立刻锁屏或切分屏触发 onPause，等待 1 秒后回前台。\n3. 确认仅第二句语音在回前台后发声，绝无第一句串音或后台偷跑。"
  },
  {
    "id": "10-03",
    "initial": {
      "targetSdk": 35,
      "deviceApi": 31,
      "appTopState": "TOP_RESUMED",
      "focusState": "GRANTED",
      "focusRequestWillPauseWhenDucked": false,
      "bgmSlot": {
        "state": "STARTED",
        "usage": "USAGE_GAME",
        "contentType": "CONTENT_TYPE_MUSIC",
        "desiredVolume": 1.0
      },
      "voiceSlot": {
        "state": "IDLE",
        "usage": "USAGE_GAME",
        "contentType": "CONTENT_TYPE_SPEECH"
      }
    },
    "events": [
      {
        "tMs": 0,
        "thread": "system",
        "action": "OTHER_APP_REQUEST_FOCUS",
        "gainType": "AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK"
      },
      {
        "tMs": 1500,
        "thread": "system",
        "action": "OTHER_APP_ABANDON_FOCUS"
      },
      {
        "tMs": 3000,
        "thread": "system",
        "action": "OTHER_APP_REQUEST_FOCUS",
        "gainType": "AUDIOFOCUS_GAIN",
        "contentType": "CONTENT_TYPE_MUSIC"
      }
    ],
    "expected": {
      "listenerNotifiedOnDuck": false,
      "systemDuckGainScalar": 0.2,
      "systemRestoredAtMs": 1500,
      "systemFadeOutDurationMs": 2000,
      "listenerLossDeliveredAtMs": 5000,
      "bgmStateAfterLoss": "PAUSED_FOCUS",
      "resumeOnFutureFocusGain": false
    },
    "evidence": {
      "aosp": "https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/FadeConfigurations.java#L46-L77",
      "docs": "https://developer.android.com/media/optimize/audio-focus#audio-focus-12"
    },
    "manual_check": "1. Android 12+ 设备仅播 BGM 时触发短语音提示，确认音量自动压低（-14 dB）并在提示结束恢复。\n2. 随后从浮窗启动外部音乐播放器抢焦，观察 BGM 约 2 秒平滑淡出后暂停，且音乐退出后不擅自自动恢复。"
  },
  {
    "id": "10-04",
    "initial": {
      "targetSdk": 35,
      "deviceApi": 34,
      "appTopState": "TOP_RESUMED",
      "focusState": "GRANTED",
      "noisyReceiverRegistered": true,
      "outputRoute": "BLUETOOTH_A2DP",
      "bgmSlot": {
        "state": "STARTED"
      },
      "voiceSlot": {
        "state": "STARTED"
      }
    },
    "events": [
      {
        "tMs": 0,
        "thread": "main",
        "action": "BROADCAST_RECEIVED",
        "intentAction": "android.media.AUDIO_BECOMING_NOISY"
      },
      {
        "tMs": 1000,
        "thread": "system",
        "action": "AUDIO_FOCUS_CHANGE",
        "focusChange": "AUDIOFOCUS_GAIN"
      }
    ],
    "expected": {
      "bgmState": "PAUSED_USER",
      "voiceState": "PAUSED_USER",
      "userPaused": true,
      "resumeOnFocusGain": false,
      "autoResumedAtT1000": false
    },
    "evidence": {
      "aosp": "https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/res/AndroidManifest.xml#L319",
      "docs": "https://developer.android.com/guide/topics/media-apps/volume-and-earphones#becoming-noisy"
    },
    "manual_check": "1. 连接蓝牙或有线耳机播放 BGM+语音。\n2. 直接关闭蓝牙耳机电源或拔出耳机。\n3. 确认音轨立即暂停（未通过外放炸音），且重连耳机前不会自行恢复。"
  },
  {
    "id": "10-05",
    "initial": {
      "targetSdk": 35,
      "deviceApi": 35,
      "appTopState": "TOP_RESUMED",
      "focusState": "GRANTED",
      "bgmSlot": {
        "state": "IDLE",
        "generation": 3
      }
    },
    "events": [
      {
        "tMs": 0,
        "thread": "gameHandler",
        "action": "SCRIPT_PLAY_BGM",
        "sourceKind": "AFD_OFFSET_UNKNOWN_LENGTH",
        "startOffsetBytes": 4096,
        "declaredLengthBytes": -1
      },
      {
        "tMs": 30,
        "thread": "gameHandler",
        "action": "MP_ON_ERROR",
        "what": -1007,
        "extra": 0,
        "onErrorReturnTrue": true
      }
    ],
    "expected": {
      "mustAvoidSingleArgAfdBug": true,
      "afdClosedImmediatelyAfterSetDataSource": true,
      "onCompletionFiredAfterError": false,
      "bgmSlotState": "IDLE",
      "scriptContinuedMuted": true,
      "alertDialogShown": false
    },
    "evidence": {
      "aosp": "https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L1253-L1264",
      "docs": "https://developer.android.com/reference/android/media/MediaPlayer#setDataSource(android.content.res.AssetFileDescriptor)"
    },
    "manual_check": "1. 在 SAF 目录放置截断头文件的 .ogg 曲目。\n2. 触发播放后确认宿主捕获 MEDIA_ERROR_MALFORMED(-1007) 并静音释放，游戏文字与后续脚本正常推进且无弹窗。"
  },
  {
    "id": "10-06",
    "initial": {
      "targetSdk": 35,
      "deviceApi": 35,
      "appTopState": "TOP_RESUMED",
      "focusState": "GRANTED",
      "videoViewAudioFocusConfig": "AUDIOFOCUS_NONE",
      "videoState": "PLAYING",
      "videoToken": 42,
      "scriptResumedCount": 0,
      "processInstanceId": "proc-a"
    },
    "events": [
      {
        "tMs": 1000,
        "thread": "main",
        "action": "USER_CLICK_SKIP"
      },
      {
        "tMs": 1005,
        "thread": "main",
        "action": "VIDEOVIEW_ON_COMPLETION",
        "videoToken": 42
      },
      {
        "tMs": 1010,
        "thread": "main",
        "action": "VIDEOVIEW_ON_ERROR",
        "videoToken": 42,
        "what": 1,
        "extra": 0
      }
    ],
    "expected": {
      "videoState": "FINISHED",
      "scriptResumedCount": 1,
      "resumeTrigger": "USER_SKIP",
      "videoViewRequestedSystemFocus": false,
      "hostFocusRemainsIntact": true
    },
    "evidence": {
      "aosp": "https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L305-L314",
      "docs": "https://developer.android.com/reference/android/widget/VideoView#setAudioFocusRequest(int)"
    },
    "manual_check": "1. OP 播放中途快速点击跳过，同时竞争触发完成或错误回调。\n2. 验证 C++ 脚本仅收到 1 次视频结束通知，画面隐藏且后续 BGM 顺利接管。"
  },
  {
    "id": "10-07",
    "initial": {
      "targetSdk": 35,
      "deviceApi": 35,
      "appTopState": "TOP_RESUMED",
      "videoViewAudioFocusConfig": "AUDIOFOCUS_NONE",
      "videoState": "PLAYING",
      "videoToken": 77,
      "savedPositionMs": 12450,
      "scriptResumedCount": 0,
      "processInstanceId": "proc-a"
    },
    "events": [
      {
        "tMs": 0,
        "thread": "main",
        "action": "ACTIVITY_ON_PAUSE"
      },
      {
        "tMs": 10,
        "thread": "main",
        "action": "SURFACE_DESTROYED"
      },
      {
        "tMs": 200,
        "thread": "main",
        "action": "ACTIVITY_RECREATE_WITH_SAVE_INSTANCE_STATE",
        "processInstanceId": "proc-a"
      },
      {
        "tMs": 300,
        "thread": "main",
        "action": "ACTIVITY_ON_RESUME"
      }
    ],
    "expected": {
      "videoStateAfterSurfaceDestroyed": "PAUSED_LIFECYCLE",
      "scriptResumedCountBeforeResume": 0,
      "restoredPositionMs": 12450,
      "videoStateAfterRecreateResume": "PLAYING",
      "coldRestartRequired": false
    },
    "evidence": {
      "aosp": "https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L697-L703",
      "docs": "https://developer.android.com/reference/android/widget/VideoView"
    },
    "manual_check": "1. 播 MP4 至约 12 秒时切换系统深色模式或分屏触发同进程 Activity 重建。\n2. 确认重建期间未提前恢复剧本，回前台后从约 12 秒续播至结束并只恢复一次脚本。"
  },
  {
    "id": "10-08",
    "initial": {
      "targetSdk": 35,
      "deviceApi": 35,
      "appTopState": "BACKGROUND",
      "videoViewAudioFocusConfig": "AUDIOFOCUS_NONE",
      "videoState": "PAUSED_LIFECYCLE",
      "videoToken": 88,
      "savedPositionMs": 8000,
      "scriptResumedCount": 0,
      "savedBundleProcessId": "proc-a"
    },
    "events": [
      {
        "tMs": 0,
        "thread": "system",
        "action": "PROCESS_KILLED"
      },
      {
        "tMs": 500,
        "thread": "main",
        "action": "ACTIVITY_COLD_RESTART",
        "currentProcessInstanceId": "proc-b"
      }
    ],
    "expected": {
      "processIdMatched": false,
      "oldTokenIgnored": true,
      "scriptResumedCount": 0,
      "coldRestartRequired": true,
      "staleBundleCleared": true
    },
    "evidence": {
      "aosp": null,
      "docs": "https://developer.android.com/guide/components/activities/activity-lifecycle"
    },
    "manual_check": "1. 播放 MP4 时按 Home 退后台并执行 adb shell am kill <pkg>。\n2. 从最近任务重开游戏，确认不崩溃、不向未初始化或刚重启的 C++ 引擎误发旧 videoToken 完成回调，而是正常走冷启动或自动读档。"
  }
]
```

### 4.6 最可能导致错误实现的反例

> **反例：未禁用 `VideoView` 自带焦点 + `OnErrorListener` 返回 `false`（或缺失 `videoToken` 单次恢复门禁）**

- **错误写法**：开发者在播放过场 MP4 时直接使用默认 `VideoView`，仅在 `OnCompletionListener` 里恢复 MGSC 剧本，并在 `OnErrorListener` 中返回 `false`（或只打 log 后忘记返回 `true`，甚至另行在 `OnErrorListener` 和跳过按钮中各自调用 `nativeOnVideoFinished()`）。
- **导致的三重灾难后果**：
  1. `VideoView` 内部以 `AUDIOFOCUS_GAIN` + `null` 监听器抢焦点，**直接将宿主音轨主焦点从 `MediaFocusControl.mFocusStack` 中彻底剔除**（[`FocusRequester.java#L457-L461`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/FocusRequester.java#L457-L461) + [`MediaFocusControl.java#L382-L405`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/services/core/java/com/android/server/audio/MediaFocusControl.java#L382-L405)），影片播完后宿主再也收不到 `AUDIOFOCUS_GAIN` 恢复通知。
  2. 一旦部分设备硬解 MP4 失败触发 `OnErrorListener` 返回 `false`：`VideoView` 弹出系统阻塞 `AlertDialog`（[`VideoView.java#L601-L615`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L601-L615)）；而若底层是直接调 `MediaPlayer` 且 `OnErrorListener` 返回 `false`，框架在调完 `onError` 后**还会再调一次 `onCompletion`**（[`MediaPlayer.java#L3615-L3618`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/media/java/android/media/MediaPlayer.java#L3615-L3618)），若两边都恢复剧本或与玩家“点击跳过”并发，会向 MGSC 引擎连续注入两次脚本恢复事件，引发剧情跳段、状态机错乱或崩溃。
  3. 再叠加未做 `videoToken` + `PROCESS_INSTANCE_ID` 校验，一旦中途切后台触发 `surfaceDestroyed()` -> `release(true)`（[`VideoView.java#L697-L703`](https://android.googlesource.com/platform/frameworks/base/+/4e43ad12e1b211f15152e9c5b16b0fe88e6b93f3/core/java/android/widget/VideoView.java#L697-L703)），重建回来不仅进度丢失卡死在黑屏，进程被杀冷启后还可能错误消费残余状态。
