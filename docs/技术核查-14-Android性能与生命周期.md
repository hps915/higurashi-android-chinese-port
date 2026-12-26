# 技术核查-14-Android性能与生命周期

> **核查范围与基线**：只读静态审计 `org.higurashi.aplus.lab` 当前主线源码（`0.2.0-p22` / `versionCode 2` / `arm64-v8a` / `minSdk 26` / `targetSdk 35`），结合 `HANDOFF-寒蝉-A+运行时-P2.3-手机PC一致性目标-20261225.md`、`STATUS.md`、`reports/P22-index.md`、`reports/P2-build.md`、`reports/P2-signed.md`、`技术核查-10-Android媒体生命周期与音频焦点.md` 与 `tests/{media_host.py,storage_host.py,Controls.java}`。  
> **严格边界**：未修改代码、未联网、未访问私有数据/PC 目录/媒体/DLL/存档/密钥/`local/`/`downloads/`/`work/`/`output/`/`higurashi-repo/` 或 `.apk`。凡涉及 AOSP 源码级结论均标注 **“转引报告 10”**，并与当前仓库实现逐行比对差异。当前无 ADB 真机证据，所有性能阈值均为**下一版硬验收规格**，不代表已通过真机测试。

---

## 0. 线程边界、锁与阻塞点全景核查

### 0.1 线程分工与跨线程共享状态表

| 线程 | 负责组件与入口 | 共享可变状态 / 同步机制 | 阻塞风险摘要 |
|---|---|---|---|
| **UI 主线程 (`main`)** | `MainActivity` 生命周期、`Stage.onDraw()` (`MainActivity.java:442`)、`ScenePainter.*`、`Stage.onTouchEvent()` (`MainActivity.java:454`)、`FrameControls`、`Bridge.noisyReceiver.onReceive()` (`Bridge.java:46-50`)、`VideoView` 回调 (`MainActivity.java:357-367`)、`panel()`/`history()` View 构建 (`MainActivity.java:243-290`) | `MainActivity.active` (`volatile`, L25)、`MainActivity.bridge` (`volatile`, L22)、`MainActivity.busy`/`pendingOp`（仅主线程访问，无锁，L24, L38）、`Bridge.foreground` (`volatile`, `Bridge.java:43`) | `setVideoURI()` 同步打开 SAF；`detachMovie()` 同步 `stopPlayback()`/`release()`；`takePersistableUriPermission()` 同步 Binder；`typeset()` 最多 13 次 `StaticLayout` 迭代；多处 `saveLayer` 与每帧新建 `ColorMatrixColorFilter` |
| **游戏工作线程 (`HiguRuntime` `HandlerThread`)** | `MainActivity.prepare()` (`L122`)、`MainActivity.start()` (`L144`)、`Bridge` 构造 (`L55-68`)、`Bridge.step()` (`L277-295`)、`Bridge.sound()`/`release()`/`pause()`/`suspendGame()`/`dispose()`、`AudioManager` 焦点回调 (`Bridge.java:62`)、JNI `open`/`frame`/`close` (`bridge.cpp:237-263`) | **无 C++ mutex**（依赖单线程约定 `bridge.cpp:21`）；`TreeData.lock`（唯一显式 Java `synchronized` 锁，`TreeData.java:41`）；单 FIFO 队列混跑导入校验、游戏帧、音视频生命周期、存档与释放 | **全项目最大瓶颈**：同一 `HiguRuntime` 队列串行执行 SAF `query()`/`openInputStream()`/全文件 SHA-256/`fsync`、PNG 同步解码 + `prepareToDraw()`、`MediaPlayer.setDataSource()`/`release()`/`isPlaying()`、`global.json` 写盘 + `rename`、每帧 JSON 编解码 |
| **系统 / RenderThread / Binder** | `Canvas` 硬件绘制回放、`mediaserver`、`DocumentsProvider` 跨进程服务端 | 通过 Binder IPC 与 `main`、`HiguRuntime` 交互 | 任何 `DocumentsProvider` 或 `mediaserver` 卡顿都会无超时直接反向挂死 `main` 或 `HiguRuntime` |

### 0.2 仍可能阻塞游戏线程或 UI 线程的具体调用清单

| 编号 | 所在线程 | 文件 / 方法 / 行号 | 锁范围 | 具体阻塞调用 | 阻塞与副作用机制 |
|---|---|---|---|---|---|
| B-01 | `HiguRuntime` | `Bridge.java` / `image()` / `L259-261` | 无锁（占满 `HiguRuntime`） | `openInputStream(Uri)` + `BitmapFactory.decodeStream(in)` + `b.prepareToDraw()` | 同步打开 SAF 流、全尺寸解码 PNG（无 `inSampleSize`、无超时、无异步线程）、上传纹理解码准备；转场/多层运镜首帧串行阻塞多张图 |
| B-02 | `HiguRuntime` | `TreeData.java` / `resolve()` / `L145-163` → `listChildren()` / `L277` | **`synchronized (TreeData.lock)`** (`L145`) | `resolver.query(childrenUri, ...)` | 帧内经 `bridge.cpp:41-56` → `Bridge.resolve()` (`L71`) 同步跨进程枚举目录；`CG/`/`voice/` 大目录一次性全读入内存 `HashMap`；异常直接抛 `IllegalStateException` (`L162`) 终止游戏 |
| B-03 | `HiguRuntime` | `TreeData.java` / `prepare()` / `L65-135`、`open()` / `L246`、`requireHash()` / `L232`、`copyVerified()` / `L210` | **`synchronized (TreeData.lock)`** (`L66`) | `resolver.query()` + `openInputStream()` + SHA-256 + `out.getFD().sync()` (`L114`) | 与运行时共用同一个 `HiguRuntime` `HandlerThread` (`MainActivity.java:20,122`) 与同一把 `TreeData.lock`；慢 Provider 会阻塞队列内后续 `dispose()` / `suspendGame()` / 重授权 |
| B-04 | `HiguRuntime` | `Bridge.java` / `sound()` / `L146` | 无锁（占满 `HiguRuntime`） | `player.setDataSource(context, Uri.parse(...))` | **在 4000ms 超时看门狗 (`L152`) 挂接之前**执行同步 Binder + SAF 打开；Provider 挂起时看门狗根本来不及启动 |
| B-05 | `HiguRuntime` | `Bridge.java` / `release()` / `L92`、`sound()` / `L124`、`pauseSlots()` / `L168`、`resumeSlots()` / `L177` | 无锁（占满 `HiguRuntime`） | `player.release()`、`new MediaPlayer()`、`p.isPlaying()`/`p.pause()`、循环内重复 `requestFocus()` | 同槽高频抢占时 `release()` 同步等待 `NuPlayerDriver` 回收；`pauseSlots()` 最多 24 槽串行 Binder；`resumeSlots()` 在焦点被拒时对最多 24 个槽重复调 `requestAudioFocus()` |
| B-06 | `HiguRuntime` | `bridge.cpp` / `frame()` / `L125, 260` & `game.cpp` / `saveGlobals()` / `L180, 252-254` | 无锁（占满 `HiguRuntime`） | `fs::create_directories` + `ofstream` + `fs::rename`；每帧 `Json::dump()` + `JSONObject` (`Bridge.java:279`) | 每 2000ms 若脏则同步写 `global.json.tmp` 并 rename；`case 10` (`suspendGame`) **无论是否变脏**都无条件写盘；每帧全量 JSON 往返触发持续 GC 抖动 |
| B-07 | `HiguRuntime` | `bridge.cpp` / `open()` / `L79-100, 252` | 无锁（占满 `HiguRuntime`） | `g.startCompiled()` + `seekDay4()`（最多 `500000` tick） | 同步加载解析 82 个 MG 文件；第四日样片同步空跑前三天脚本，期间 `HiguRuntime` 不可响应 `onPause` / `dispose` |
| B-08 | `main` | `MainActivity.java` / `playMovie()` / `L377`、`onPause()` / `L415-416`、`detachMovie()` / `L391` | UI 主线程 | `view.setVideoURI(Uri)`、`movie.getCurrentPosition()`、`old.stopPlayback()` | 主线程直接打开 SAF 视频 URI 与同步释放 `VideoView` 底层 `MediaPlayer`，慢 Provider 或卡死的 `mediaserver` 可直接触发 `onPause` 超时 / ANR |
| B-09 | `main` | `MainActivity.java` / `onActivityResult()` / `L118` | UI 主线程 | `getContentResolver().takePersistableUriPermission(...)` | 同步 Binder IPC 调用 `UriGrantsManagerService` |
| B-10 | `main` | `ScenePainter.java` / `typeset()` / `L134-155`、`draw()` / `L70`、`scene()` / `L89-95`、`mask()` / `L56`、`layer()` / `L124` | UI 主线程 / RenderThread | 循环最多 13 次 `StaticLayout.Builder.build()`、每帧 `new ColorMatrixColorFilter` / `new ColorMatrix` / `new Viewport`、多处 `saveLayer` / `saveLayerAlpha` | 切长页/窄屏缩小字号时主线程排版抖动；转场/遮罩/反色去色滤镜触发 2–4 层全屏离屏 FBO 与对象分配抖动 |

---

## 1. 最高优先级性能风险列表

证据级别说明：`【源码证实】`（本仓库源码直接核实）；`【转引报告 10 · AOSP 证实】`（AOSP `android-15.0.0_r1` / `16.0.0_r1`）；`【主机模拟】`（桌面 JVM/Python 假替身）；`【真机未测】`（尚无 Android 设备实测数据）。

| 级别 | ID | 风险描述 | 绑定文件 / 方法 / 行号 / 锁 | 玩家可见现象 | 证据级别 |
|---|---|---|---|---|---|
| **P0** | R-01 | **帧内同步 SAF 打开与全尺寸 PNG 解码无超时、无降采样**。`image()` 在 `HiguRuntime` 同步执行 `openInputStream` + `decodeStream` + `prepareToDraw`；遇到 1080p/更高 PNG 或慢 Provider 会卡死整个游戏循环及排队的 `suspendGame`/`dispose`。 | `Bridge.java` / `image()` / `L252-265`（`HiguRuntime`，无超时无取消） | 对话卡卡的、切图掉帧、纯卡死（慢盘/云盘） | 【源码证实】【真机未测】 |
| **P0** | R-02 | **`TreeData.resolve()` 持锁同步跨进程 `query()` 且异常直接踢回首页**。与 `prepare()` 共用 `TreeData.lock`；权限撤销、文件移动或 provider 异常被包装为 `IllegalStateException`，经 JNI `Host::check()` 杀死当前会话并 `home()`；且 `directories`/`resolved` 永不失效，文件移动后永久死链。 | `TreeData.java` / `prepare()` `L66`、`resolve()` `L145-162`、`listChildren()` `L277`；`bridge.cpp` `L38-39`；`MainActivity.java` `L217` | 纯卡死、游戏中途突然退出回首页、静音/缺图不自愈 | 【源码证实】【真机未测】 |
| **P0** | R-03 | **`MediaPlayer.setDataSource(context, Uri)` 早于 4000ms 看门狗且未处理 AFD 偏移/未知长度缺陷**。若 SAF Provider 在打开 AFD 阶段挂起，看门狗根本未调度；同步 `release()` 在 `HiguRuntime` 阻塞同槽高频抢占；`MediaPlayer.setDataSource(AFD)` 在 `declaredLength < 0 && startOffset > 0` 时丢偏移且 `setDataSource(fd,off,len)` 吞 `IOException`。 | `Bridge.java` / `sound()` `L146-153`、`release()` `L92` | 音频切换卡顿、慢 SAF 触发永久卡死、偏移打包音频异常 | 【源码证实】【转引报告 10 · AOSP 证实】【真机未测】 |
| **P0** | R-04 | **`busy` 忙碌期单槽 `pendingOp` 覆盖与 215ms 双击窗状态变更吞点击**。`FrameControls` 将单击延迟 `215ms`，若期间打字完成或翻页，`Stage.tap()` 直接丢弃点击；`MainActivity.send()` 仅有一个 `pendingOp` 槽，连续操作互相覆盖（如 `MENU` 可被 `op=12` 覆盖，`tap` 可被 `history` 挡掉）。同时 `FrameControls.pointers()` 仍将双指视为 `multi` 取消而非右键（未达 P2.3 要求）。 | `FrameControls.java` `L12, 29-48`；`MainActivity.java` `L38, 191-195, 212-215, 447-450` | 点击无反应、快点吞键、三指/双指语义不符 | 【源码证实】【真机未测】 |
| **P0** | R-05 | **生命周期挂起异步排队 + `onSaveInstanceState` 缺失 + `configChanges` 不全**。`onPause()` 异步投递 `bridge.suspendGame()` 到可能已阻塞的 `HiguRuntime`（未 `postAtFrontOfQueue`，也未在主线程注销 `noisyReceiver`）；Manifest 未含 `uiMode`/`smallestScreenSize`/`density`/`fontScale`，切深色模式/分屏即销毁重建，`onCreate(Bundle)` 忽略状态、`VideoView` 进度与内存会话全部丢失；无 `PROCESS_INSTANCE_ID` 区分重建与被杀。 | `AndroidManifest.xml` `L4`；`MainActivity.java` `L70, 410-435`；`Bridge.java` `L46-50, 213-225, 232-235` | 后台迟迟不停声/拔耳机延迟炸音、切深色模式丢进度回首页、影片进度归零 | 【源码证实】【转引报告 10 · AOSP 证实】【真机未测】 |
| **P1** | R-06 | **位图三重滞留 + 缺 `onTrimMemory()` 导致 1080p 多层/转场爆穿 40 MiB LRU**。`Bridge.cache` (40 MiB) + `Bridge.visible`（无上限强引用）+ `ScenePainter.current`/`previous`（完整 `Screen` 快照）同时滞留；`visible.get(uri)` 命中时不刷新 LRU 顺序；`MainActivity` 无 `onTrimMemory()`/`onLowMemory()`；`home()` 未显式清空 `ScenePainter` 引用。 | `Bridge.java` `L241, 248-265, 293`；`ScenePainter.java` `L19, 43-48`；`MainActivity.java` `L79-90` | 切场景抖动反复解码、低内存 LMK 闪退/杀进程 | 【源码证实】【真机未测】 |
| **P1** | R-07 | **`needsTick()` 在无视觉变化状态（`Wait::Slot`、`Auto`、`Wait::Time`）仍满帧 60/120Hz 空转，且 `active(slot)` 不区分 `PREPARING`/`PAUSED`/`STARTED`**。`active()` 只判 `channels[slot] != null`，若失焦/暂停 (`suspended=true`) 未解除或语音准备挂起 4s，会满帧空转且 `Wait::Slot`/自动推进永不放行；快进下 `PlayBGM`/`PlaySE` 仍反复创建/销毁 `MediaPlayer`，且快进速率随刷新率成倍变化（120Hz 是 60Hz 的 2 倍）。 | `game.h` `L107-111`；`game.cpp` `L258-277, 322-328`；`commands.cpp` `L163-188`；`Bridge.java` `L158-163`；`MainActivity.java` `L235` | 静止等语音/自动时发热掉电、失焦后对话纯卡死、快进卡顿且跨刷新率节奏不一致 | 【源码证实】【真机未测】 |
| **P1** | R-08 | **targetSdk 35 非前台焦点拒绝后无补申请、无待播保留**。`Bridge.sound()` 焦点被拒直接丢弃请求；`playMovie()` 焦点被拒静音起播且 `MainActivity` 未实现 `onWindowFocusChanged(true)` 重试；`Bridge.java:60` 使用 `setWillPauseWhenDucked(true)`（导航提示直接全停 BGM 与影片，而非报告 10 建议的 ducking）；后台 `canPlay()==false` 期间 `sound()` 仍创建 `MediaPlayer` 并 `prepareAsync()`。 | `Bridge.java` `L60, 118-120, 124-153, 177-180, 198-201`；`MainActivity.java` `L368-373, 380-385` | 分屏/过渡态打开后永久无声、短提示打断 BGM 和片头、后台浪费解码 IO | 【源码证实】【转引报告 10 · AOSP 证实】【真机未测】 |
| **P1** | R-09 | **每帧 JSON 全量序列化/反序列化 + `ScenePainter` 每帧对象分配与多层 `saveLayer` + `typeset()` 迭代排版**。60/120Hz 下每帧 `Json::dump()` → UTF-8 `byte[]` → `String` → `JSONObject`；`mask()`/`scene()` 每帧新建 `ColorMatrixColorFilter` 与最多 3–4 层离屏 FBO；`mediaCache` 达 8192 全表 `clear()` (`bridge.cpp:54`) 引发突发 JNI 查询风暴；`AndroidManifest.xml:3` 为 `debuggable="true"` 放大运行时/GC 耗时。 | `bridge.cpp` `L54, 260`；`Bridge.java` `L279`；`ScenePainter.java` `L56, 70, 76, 89-95, 124, 134-155`；`AndroidManifest.xml` `L3` | 对话打字/4 层运镜/遮罩动画持续掉帧与 GC 停顿 | 【源码证实】【真机未测】 |
| **P1** | R-10 | **零性能/卡顿可观测埋点**。全部 6 个 Java 文件与 `bridge.cpp` 无任何 `android.util.Log`、`Trace.beginSection` 或耗时统计，只有 `log_android.cpp` 打印 `MG_*` 脚本日志。线上/用户复现卡顿无法区分 UI 掉帧、SAF 慢、解图慢、音频慢还是脚本 `Wait`。 | 全 `android/java/**`、`bridge.cpp`、`log_android.cpp` | 用户只能报“卡卡的/纯卡死”，无法定位根因 PC 与耗时阶段 | 【源码证实】 |
| **P2** | R-11 | **`onPause()` 期间飞行中的 `history` (`op=8`) 响应被吞 + `op != 0` 吞 `dt` + `Math.min(100, dt)` 慢动作拖影 + `FrameControls.move()` 未追踪 `pointerId`**。`show()` 在 `!active` 时早退不重挂 `history`；`send()` 对 `op!=0` 更新 `lastTick` 但 C++ 不推进 `now_`；`busy` 超 100ms 时截断 `dt`。 | `MainActivity.java` `L203-204, 225, 234, 424-427, 454-465`；`FrameControls.java` `L34-36` | 切后台瞬间历史记录丢失、卡顿后动画变慢动作、多指滑移误判 | 【源码证实】【真机未测】 |
| **P2** | R-12 | **`VideoView` 未监听独立 `surfaceDestroyed`、`seekTo` 未等 `OnSeekComplete`、且 `media` `warning` 单槽被覆盖**。无 `SurfaceHolder.Callback`；`playMovie()` 先 `setVolume` 再 `start()` 若 `bridge.movie()` 晚到会出现“先静音后有声”；`Bridge.warning` 是单字符串字段（`Bridge.java:53, 294`），同帧多个失败相互覆盖且 Toast 节流 3000ms (`MainActivity.java:228`)。 | `MainActivity.java` `L228-230, 362-385`；`Bridge.java` `L53, 294` | 影片断点续播回退关键帧/黑屏、提示丢失 | 【源码证实】【真机未测】 |
| **P2** | R-13 | **`TreeData.prepare()` 与 `global.json` 同步磁盘 I/O 及 `TreeData.directories` 无界常驻**。每次 `suspendGame` 无条件写 `global.json`；`Bridge.image()` 失败返回 `null` 后移出画面再进会再次走 SAF；`media_host.py` Stub 设 `AUDIOFOCUS_REQUEST_FAILED = 0` 而报告 10 正文写 `(-1)`（`Bridge.java:99` 仅比对 `AUDIOFOCUS_REQUEST_GRANTED`，未受影响，但测试向量与文档须统一）。 | `TreeData.java` `L42-43`；`bridge.cpp` `L125`；`game.cpp` `L180`；`Bridge.java` `L99, 255-265`；`media_host.py` | 后台切换多一次写盘、坏图反复 IO、文档常量混淆 | 【源码证实】【主机模拟】 |

---

## 2. 线程 / 状态 / 生命周期时序图

### 2.1 当前代码关键路径时序（揭示阻塞与异步错位）

```mermaid
sequenceDiagram
    participant U as UI 主线程 (main)
    participant W as 游戏线程 (HiguRuntime)
    participant S as SAF DocumentsProvider
    participant M as MediaPlayer / mediaserver

    U->>U: onTouchEvent -> FrameControls (延迟 215ms)
    U->>U: send(op, val): 若 busy 写入单槽 pendingOp (可能覆盖)
    U->>W: worker.post(bridge.step(cmd, dt))
    W->>W: JNI frame() -> Game::update/click (最多 256 步)
    W->>S: TreeData.resolve() [synchronized lock] -> resolver.query()
    S-->>W: Cursor (慢时无超时; 撤权时抛 IllegalStateException!)
    W->>M: sound(): release() [同步] + new MediaPlayer()
    W->>S: setDataSource(ctx, Uri) [早于 4000ms 看门狗!]
    W->>M: prepareAsync() + postDelayed(timeout, 4000ms)
    W->>S: image(): openInputStream() + decodeStream() [无超时/无降采样]
    W->>W: prepareToDraw() + cache.put(40MiB) + Json::dump()
    W-->>U: runOnUiThread(show): JSONObject 已解析, invalidate()
    U->>U: onDraw(): saveLayer + new ColorMatrixColorFilter + StaticLayout

    Note over U,W: 并发风险: onPause() 异步投递 suspendGame()
    U->>U: onPause(): active=false, foreground(false), detachMovie() [同步 stopPlayback]
    U->>W: worker.post(suspendGame) [排在阻塞 step() 之后!]
    W-->>M: 延迟后才 pauseSlots() + abandonFocus() + unregister(noisy)
```

### 2.2 建议的 SAF 超时 / 不可定位 / 撤权 / 文件移动降级状态机

```mermaid
stateDiagram-v2
    [*] --> SAF_OK
    SAF_OK --> SAF_SLOW_DEGRADED: "query > 250ms 或 open/AFD > 500ms (转异步 IO 池, 先出占位/静音)"
    SAF_SLOW_DEGRADED --> SAF_OK: "异步预热成功返回有效 URI/Bitmap"
    SAF_SLOW_DEGRADED --> SAF_MISSING_MUTED: "硬超时 (音频 1500ms / 图片 2000ms)"

    SAF_OK --> SAF_NON_SEEKABLE: "OnInfo: MEDIA_INFO_NOT_SEEKABLE (801)"
    SAF_NON_SEEKABLE --> SAF_MISSING_MUTED: "循环或 seek 失败触发 MEDIA_ERROR"

    SAF_OK --> SAF_FILE_MOVED_RETRY: "FileNotFoundException / open 返回 null"
    SAF_FILE_MOVED_RETRY --> SAF_OK: "定向失效目录与 resolved 条目后重试 1 次命中"
    SAF_FILE_MOVED_RETRY --> SAF_MISSING_MUTED: "重试仍失败 (写入负缓存 TTL)"

    SAF_OK --> SAF_AUTH_REVOKED: "SecurityException (不抛 IllegalStateException!)"
    SAF_SLOW_DEGRADED --> SAF_AUTH_REVOKED: "后台捕获 SecurityException"
    SAF_AUTH_REVOKED --> SAF_AUTH_REVOKED: "保留已缓存 MG 与内存画面, 音频静音降级, 弹出宿主重授权横幅"
    SAF_AUTH_REVOKED --> SAF_RECOVERED: "用户完成重授权 (getPersistedUriPermissions 校验通过)"
    SAF_RECOVERED --> SAF_OK: "重建 TreeData 并清除负缓存"

    SAF_MISSING_MUTED --> SAF_OK: "重授权 / 目录刷新后清除负缓存"
```

### 2.3 `Bridge` 音频槽位与 `VideoView` 生命周期状态（现状对比目标）

```mermaid
stateDiagram-v2
    [*] --> IDLE
    IDLE --> PREPARING: "play(): gen++, 异步 release 旧实例, 挂 AFD+prepare 总超时"
    PREPARING --> PREPARING: "同槽新 play(): gen++, 丢弃旧实例"
    PREPARING --> PAUSED_LIFECYCLE: "onPause() 或 onPrepared 到达时 !foreground"
    PREPARING --> PAUSED_FOCUS: "target 35 requestFocus 失败 (保留 pendingUri)"
    PREPARING --> STARTED: "onPrepared 且 gen 匹配 & foreground & hasFocus"
    PREPARING --> IDLE: "总超时 / OnError(返回 true) / 静音放行 Wait::Slot"
    STARTED --> PAUSED_LIFECYCLE: "onPause() (主线程先标暂停, 队列头执行)"
    STARTED --> PAUSED_FOCUS: "LOSS_TRANSIENT (CAN_DUCK 降为 duck)"
    STARTED --> MUTED_USER: "LOSS (永久) 或 BECOMING_NOISY (释放 6..23)"
    PAUSED_LIFECYCLE --> STARTED: "onResume() 且获焦 & !muted"
    PAUSED_FOCUS --> STARTED: "GAIN 或 onWindowFocusChanged(true) 重试获焦"
    MUTED_USER --> IDLE: "用户显式点恢复声音 (op=15)"
    STARTED --> IDLE: "OnCompletion (非循环) / stop / dispose"
```

---

## 3. 帧调度、内存预算与指标映射核查

### 3.1 `needsTick()` 逐状态核查、目标帧率与停止条件

当前 `game.h:107-111`：
```cpp
bool needsTick() const {
    return wait_ != Wait::Ui && wait_ != Wait::Ended &&
        (!waitingForClick() || text.typing(now_) || skipping_ || auto_ || scene.busy(now_) || scene.shake.active);
}
```
对应 `MainActivity.java:235`：`if (last.optBoolean("tick")) stage.postOnAnimation(tick);`（无差别按屏幕刷新率满帧调度）。

| 游戏/宿主状态 | 当前 `needsTick()` | 当前实际调度 | 问题诊断 | 下一版目标帧率 | 精确停止条件 |
|---|---|---|---|---|---|
| **静止点击页** (`Wait::Click`, 无动画/打字/自动/快进) | `false` | `0 fps` | 正确 | **`0 fps`**（仅事件重绘） | 进入 `Wait::Click` 且 `!(typing \|\| skip \|\| auto \|\| scene.busy \|\| shake.active)` |
| **打字中** (`text.typing(now_)`) | `true` | 满刷新率 (60/90/120Hz) | 汉字速度 `perChar = 0..100ms` (`text.cpp:143`)；120Hz 重复渲染同前缀且每帧全量 JSON | **`30–60 fps`**（仅 `visible` 字符数变化时重绘） | `now_ >= typeEnd_` 或点击补完 `finishTyping()` |
| **自动阅读** (`auto_==true`, 已打完字) | `true` | 满刷新率空转 | 静止倒计时 `autoAt_` 期间白跑 JNI/JSON/`onDraw` | **`0 fps` 绘制 + 单次定时器** (`postDelayed(remaining)`)，等语音时 `<= 4 Hz` 轮询或回调唤醒 | `now_ >= autoAt_` 且无语音在播时推下一页；用户点击/进菜单/切后台停表 |
| **快进（已读 / 三指 Ctrl 强制）** (`skipping_==true`) | `true` | 满刷新率（每帧最多 1 页，`game.cpp:325`） | 120Hz 快进速度是 60Hz 的 2 倍；每页仍创建/释放 BGM/SE `MediaPlayer` | **节流至固定逻辑步长（例如 `<= 30 页/s` 或每页 `>= 33ms`）**，快进期间抑制短 SE 实例化 | 普通快进遇未读行/禁用跳过/UI；强制快进少于 3 指/取消/进菜单/后台/选择/影片 |
| **移动/淡变** (`x/y/scale/angle/alpha/texFade`) | `true` | 满刷新率 | 四层运镜（如 `onik_000` PC 353）需平滑，但每帧 JSON 编解码拉高 GC | **跟刷新率 (`60/90/120 fps`)**（受帧预算门禁约束） | `now_ >= maxEnd(layer)` 后 `scene.update()` retire |
| **震动** (`shake.active`) | `true` | 满刷新率 | `loops > 0` 定时结束；`loops == 0` 靠 `stopShake()` | **跟刷新率 (`60 fps` 封顶或跟刷)** | `loops > 0 && now_ >= shake.end()` 或 `TerminateShaking*` |
| **遮罩/转场** (`transition.active` / `l.maskRange`) | `true` | 满刷新率 + `saveLayer` | 每帧重建 `ColorMatrixColorFilter` + 全屏离屏层 | **跟刷新率 (`60 fps` 最低基线)** | `now_ >= progress.end()` 或 `now_ >= maskRange.end()` |
| **`film` 静态 / 动态** | 静态 `false`；动态 `power.dur > 0` 为 `true` | 正确（但动态 `type 2/3` 每帧 `saveLayer`） | `type 2/3` 缺滤波器缓存 | 静态 **`0 fps`**；动态 **`60 fps`** | `now_ >= film.power.end()`（`removeWhenDone` 时清空） |
| **纯延时** (`Wait::Time`) | `true` | 满刷新率空转 | 无视觉变化仍每帧跑 JNI/JSON/`onDraw` | **`0 fps` 绘制 + 单次 `postDelayed(waitUntil_ - now_)`** | `now_ >= waitUntil_` |
| **音频等待** (`Wait::Slot`) | `true` | 满刷新率空转 | `active()` 混同 `PREPARING`/`PAUSED`/`STARTED`，失焦/挂起可卡死 | **`0 fps` 绘制 + 完成/错误/超时事件回调唤醒**（兜底轮询 `<= 2 Hz`） | 目标槽进入 `COMPLETE` / `ERROR` / `TIMEOUT` / `MUTED` / 用户点击（且 `inputEnabled`） |
| **音频准备中** (`preparing[slot]==true`) | 暴露为 `active()==true` | 无独立态，4s 看门狗 | C++ 与 UI 无法区分准备中与播放中（影响口型与自动推进） | **`0 fps`**（不得因准备阻塞主渲染） | `onPrepared` / `onError` / `1500–4000ms` 总超时 |
| **UI / 弹窗 / 影片** (`Wait::Ui` / `modal==true` / `movie!=null`) | `false` (`game.h:108`) | `0 fps`（`removeCallbacks(tick)`） | **缺陷**：飞行中 `op=8` 历史响应遇 `onPause` 被 `show()` `L225` 吞掉 | **`0 fps`**（影片由 `VideoView` Surface 独立呈现） | `uiDone()` / `closePanel(true)` / `endMovie()` |

### 3.2 Bitmap LRU、三重引用与内存预算核算（20:9 手机 vs 平板）

代码核查（`Bridge.java:248-265, 293`；`ScenePainter.java:19, 43-48, 120`；`bridge.cpp:195-217`）：
- `Bridge.cache` 上限：`40 * 1024 * 1024 = 41,943,040 B`（`40.00 MiB`），按 `getAllocationByteCount()` 计费。
- `BitmapFactory.decodeStream(in)` 未设 `inSampleSize` 与 `inPreferredConfig`，默认 `ARGB_8888`（`4 B/px`）；虽然绘制时 `ScenePainter.layer()` `L120` 按 `Math.min(1f, 480f / b.getHeight())` 缩小绘制，**但内存中仍保留原始全尺寸像素**！
- 单帧最坏三份位图（前景 `bitmaps[i]` + 旧图 `previous[i]` + 遮罩 `masks[i]`）按分辨率核算：

| 单图尺寸 (ARGB_8888) | 单张字节 | 同层 3 份 (`tex`+`prevTex`+`mask`) | 转场峰值估算（旧场景 bg+3 层 + 新场景 bg+mask+skin + 1 层淡变/遮罩） | 与 40 MiB LRU 关系 |
|---|---|---|---|---|
| **1280×720** | `3.52 MiB` | `10.55 MiB` | 约 **`35.16 MiB`**（10 张） | 逼近上限，若再加 2 层立绘即驱逐 |
| **1920×1080** | `7.91 MiB` | `23.73 MiB` | 约 **`71.19–87.01 MiB`**（9–11 张） | **严重爆穿 40 MiB**，触发 LRU 抖动反复解码 |
| **2560×1440** (HD 补丁) | `14.06 MiB` | `42.19 MiB` | **> `126 MiB`** | 单层 3 份即击穿整个 LRU，极易 OOM |

- **额外 GPU 离屏层 (`saveLayer`) 字节估算**（逻辑视口按 `FrameControls.Viewport` `FrameControls.java:66-69` 计算）：
  - **20:9 手机（2400×1080）**：16:9 内容视口 `1920×1080` → 单层全屏 `saveLayer` ≈ `7.91 MiB`；转场 + `film(2/3)` + 1 遮罩层 ≈ **`23.73 MiB`** 显存读写/帧。
  - **4:3 平板（2048×1536）**：16:9 内容视口 `2048×1152` → 单层全屏 `saveLayer` ≈ `9.00 MiB`；叠加 3 层 ≈ **`27.00 MiB`** 显存读写/帧。
  - **16:10 平板（2560×1600）**：16:9 内容视口 `2560×1440` → 单层全屏 `saveLayer` ≈ `14.06 MiB`；叠加 3 层 ≈ **`42.19 MiB`** 显存读写/帧！
- **引用与重复 URI 缺陷**：
  1. `Bridge.visible` 强持有当帧所有位图且不计入 LRU 上限；`ScenePainter.current` 和 `ScenePainter.previous`（转场期间不释放）再额外滞留最多 2 份 `Screen`；`home()` (`MainActivity.java:82`) 未显式清理 `ScenePainter` 引用。
  2. `Bridge.visible.get(uri)` (`Bridge.java:257`) 命中后未调 `cache.get(uri)` 刷新 LRU 热度，长期驻屏底图/皮肤会先被挤出 `cache`。
  3. 失败 URI 只存入 `visible` 为 `null`，移出屏幕再进会重新触发 SAF + `decodeStream`。
  4. 无 `onTrimMemory()` / `onLowMemory()` 响应（低内存不释放非屏内 LRU）。
  5. `TreeData.directories` 与 `resolved` 永不淘汰；`bridge.cpp:54` `mediaCache` 达 `8192` 条目直接全表 `clear()`。
- **20:9 手机与平板测量方法**：
  - 内存：`adb shell dumpsys meminfo org.higurashi.aplus.lab`（重点采样 `Java Heap`、`Native Heap`、`Graphics`、`EGL mtrack`/`GL mtrack`、`TOTAL PSS`；转场前、4 层运镜峰值、连续 20 次切立绘/换装后、触发 `am send-trim-memory` 后各采 1 次）。
  - 掉帧：`adb shell dumpsys gfxinfo org.higurashi.aplus.lab reset` → 执行固定脚本路径 → `adb shell dumpsys gfxinfo org.higurashi.aplus.lab framestats`（导出逐帧 UI/RenderThread 时间戳、Janky frames%、P50/P90/P95/P99、Slow UI thread、Slow bitmap uploads）。
  - 系统跟踪：`adb shell perfetto -o /data/misc/perfetto-traces/higu.perfetto-trace -t 15s sched gfx view binder_driver am memory`（待补 `Trace.beginSection` 后直接关联 `bridge.step` / `image.decode` / `saf.query` / `mp.release`）。

---

## 4. `targetSdk 35` 音频焦点、广播与生命周期专项核查

| 核查项 | AOSP 行为【转引报告 10】 | 当前代码实际实现与差异 | OEM 未测项【真机未测】 |
|---|---|---|---|
| **AudioFocus (`targetSdk 35`)** | `OP_TAKE_AUDIO_FOCUS` 默认 `MODE_FOREGROUND`；非 top app 且无 FGS 时返回 `AUDIOFOCUS_REQUEST_FAILED`（注：报告 10 正文写 `-1`，`media_host.py` Stub 写 `0`；以 Android 系统常量为准）。Android 12+ 仅在非 `SPEECH` 轨播放时系统自动 duck (`0.2f`) 及 2000ms 淡出；混入 `SPEECH` 会立即派发事件。 | `Bridge.java:99` 仅比对 `AUDIOFOCUS_REQUEST_GRANTED`（未硬编码失败值，安全）。**差异**：`Bridge.java:60` 设为 `setWillPauseWhenDucked(true)`（短提示直接全停 BGM 与影片）；焦点被拒后直接丢弃请求且无 `onWindowFocusChanged(true)` 重试；`canPlay()==false` 时仍创建 `MediaPlayer` 并 `prepareAsync()`；`resumeSlots()` (`L177`) 在循环内重复调 `requestFocus()`。 | MIUI/ColorOS/OneUI 游戏助手浮窗、手势悬停时 top-resumed 与 `onWindowFocusChanged` 乱序导致焦点申请失败或无法恢复；车载/蓝牙绝对音量与 OEM `FadeManagerConfiguration` 差异。 |
| **`ACTION_AUDIO_BECOMING_NOISY`** | 受保护系统广播；动态注册于 API 34+ 属系统广播例外，无需导出。 | `Bridge.java:208` API>=33 传 `Context.RECEIVER_NOT_EXPORTED`；`onReceive` (`L46-49`) 运行在 `main` 再 `post` 到 `HiguRuntime` 尾部（若队列阻塞将延迟外放炸音！）；仅在 `worker` 的 `pause(true)` (`L218`) 中异步注销。 | 各品牌 ROM 上 `RECEIVER_NOT_EXPORTED` 是否正常接收受保护系统广播；蓝牙 A2DP 断开到广播到达的延迟（可能达数百 ms）。 |
| **`onPause` / `onResume`** | 分屏/多窗口/SAF 选择器只触 `onPause()` 未必触 `onStop()`。 | `MainActivity.java:410-420` 立即置 `active=false`/`foreground(false)` 并 `detachMovie()`，但 `suspendGame()` 经普通 `worker.post` 排队（非 `postAtFrontOfQueue`）。`onResume()` 缺 `onWindowFocusChanged` 焦点补申；飞行中 `op=8` 历史响应可能被吞。 | 分屏拖动、小窗模式、来电浮窗、通知栏下拉时的 `onPause`/`onResume` 组合顺序。 |
| **Activity 重建** | 除 `configChanges` 覆盖项外，配置变更均销毁重建 Activity。 | `AndroidManifest.xml:4` 仅声明 `screenSize\|orientation\|keyboardHidden`，**未含 `uiMode\|smallestScreenSize\|density\|fontScale\|locale`**。`MainActivity` **未覆写 `onSaveInstanceState`**，`onCreate(Bundle)` (`L70`) 忽略 `Bundle` 直接重回 `home()`，丢失进度与影片位置。 | 折叠屏开合、深色模式切换、字体/显示缩放调整、开发者选项“不保留活动”。 |
| **`VideoView` Surface 销毁** | 默认抢占焦点踢出宿主焦点栈；`surfaceDestroyed()` 调 `release(true)` 清空进度；`OnError` 返回 `false` 会弹系统框。 | **已做防护**：`MainActivity.java:351` 调 `setAudioFocusRequest(AUDIOFOCUS_NONE)`；`L360` `OnError` 返回 `true`；`view != movie` 拦截旧实例。**缺口**：无 `SurfaceHolder.Callback`；`onPause()` `L415` 仅在 `movieReady` 时存进度；`seekTo` 未等 `OnSeekComplete`；无 `videoToken` 跨重建恢复；10s 超时且 `setVideoURI` 在主线程。 | 硬解 MP4 的 GOP 关键帧回退与黑屏闪烁；画中画/灭屏时 `surfaceDestroyed` 早于 `onPause` 的极端 ROM。 |
| **进程被杀** | LMK/`am kill` 后静态与内存 C++ 状态清零，残留 `Bundle` 仍会回传给新进程 `onCreate(Bundle)`。 | 无 `PROCESS_INSTANCE_ID`、无自动断点快照；`onDestroy()` 不保证触发；依赖手动存档 `01` 与每 2s/`suspendGame` 的 `global.json`。 | 各 OEM 激进后台杀进程策略（锁屏 1–5 分钟后冷重启）。 |

---

## 5. 用户反馈 → 可观测指标映射与当前埋点缺口

### 5.1 当前源码日志与埋点现状

- **6 个 Java 文件**（`Bridge.java`、`MainActivity.java`、`ScenePainter.java`、`FrameControls.java`、`TreeData.java`、`DataProfile.java`）：**0 处 `android.util.Log`，0 处 `Trace.beginSection`，0 处耗时统计**。
- **`bridge.cpp`**：**0 处 `__android_log_*`，0 处 `std::chrono` 耗时统计**。
- **`runtime/mg/src/log_android.cpp`**：仅输出 `MG_INFO`/`MG_WARN`/`MG_ERROR`（脚本错误、未知命令、tips 数量）至 tag `"Higurashi"`。
- **现有唯一运行时诊断**：`MainActivity.menu()` (`L314-316`) 标题栏静态显示 `file / pc · waitLabel [· 禁止输入]`；`Bridge.warning` 通过 3000ms 节流 Toast 显示，无落盘、易被覆盖。

### 5.2 反馈现象到可观测指标的精准映射表

| 用户反馈 | 主线程帧间隔 (`ui_frame_ms`) | 游戏 tick 间隔 (`tick_gap_ms`) | JNI step 时间 (`jni_step_ms`) | 图片解码时间 (`img_decode_ms` + `saf_query_ms`) | 音频准备时间 (`mp_setds_ms` + `mp_prep_ms` + `mp_rel_ms`) | 当前 PC / Wait 状态 (`file:pc`, `wait`, `input`, `slot_state`) | 判定与对应代码 |
|---|---|---|---|---|---|---|---|
| **“对话卡卡的”** | `> 16.7ms` (60Hz) 或 `> 8.3ms` (120Hz)，`Slow UI thread` / `Slow bitmap uploads` | 突发尖峰 `30–500ms`（`dt` 被 `L203` 钳位至 `100ms`） | `> 5ms`（256 步指令突发或每 2s 写 `global.json` 或 `Json::dump` GC） | 单张未命中 `> 10–300ms`（1080p PNG 全尺寸解压 / 40 MiB LRU 抖动反复解码 / `mediaCache` 8192 清表） | `mp_rel_ms > 15ms` 或 `mp_setds_ms > 20ms`（快进/连点频繁建毁 `MediaPlayer`） | `Wait::Typing` / `Wait::Actions`（4 层运镜/遮罩/震动），`scene.busy=true`，`saveLayer` 层数 `>= 2` | `Bridge.java:259-261`, `L92, L146`, `ScenePainter.java:56,70,95,124,150`, `bridge.cpp:54,260` |
| **“纯卡死”** | 正常（16.7ms 静止）**或** ANR（`> 5000ms` 若 `setVideoURI`/`stopPlayback` 堵主线程） | 队列停滞 `> 2000ms`（`HiguRuntime` 被 SAF/AFD 挂死）或 `0`（误判停刷 / `Wait` 死等） | 单次阻塞不返回（卡在 `TreeData.resolve` `synchronized lock` 或 `seekDay4`） | `saf_query_ms` / `openInputStream` 永不返回（无超时） | `mp_setds_ms` 挂死在看门狗 `L152` 之前；或 `preparing`/`suspended` 导致 `active()==true` 悬停 | `Wait::Slot` + `slot_state=PAUSED_FOCUS/PREPARING`；`Wait::Actions` + `input=false`；或 `Wait::Ui` 但 `movie/panel` 未拉起 | `TreeData.java:145,277`, `Bridge.java:146,158,259`, `game.cpp:258-277` |
| **“点击无反应”** | 正常 | `tick_gap_ms` 正常或 `busy=true` 持续 `> 200ms` | 若正常则看触控层日志 | 忙期触发解码导致 `busy=true` 吞掉并发输入 | 若 `Wait::Slot` 且 `input=false`，点击被 `game.cpp:283` 直接忽略 | `Wait::Click` + `typing` 在 215ms 双击窗内翻转导致 `Stage.tap()` `L448` 丢点击；`pendingOp` 被 `MENU`/`op=12` 覆盖；`input=false`；`Wait::Ui` 弹出模态 | `FrameControls.java:12,46`, `MainActivity.java:191-195,214,448`, `game.cpp:283` |

### 5.3 下一版必须新增的最小结构化埋点字段（单行 JSON / tag `HiguPerf` + `Trace.beginSection`）

- 每帧/超预算事件：`ts_ms`, `tid`, `file`, `pc`, `wait`, `input`, `skip`, `force_skip`, `auto`, `ui_kind`, `busy_ms`, `tick_gap_ms`, `jni_step_ms`, `cmd_count`, `json_bytes`, `saf_q_cnt`, `saf_q_ms`, `img_miss`, `img_decode_ms`, `img_bytes_alloc`, `lru_bytes`, `vis_bytes`, `mp_setds_ms`, `mp_prep_ms`, `mp_rel_ms`, `slot_states[24]`, `focus_state`, `touch_op`, `touch_drop_reason`, `save_io_ms`。

---

## 6. 10 个最小合法 Android 测试向量（JSON）

```json
[
  {
    "id": "PERF-01",
    "category": "same_slot_preemption",
    "initial": {
      "targetSdk": 35,
      "appState": "TOP_RESUMED",
      "focusState": "GRANTED",
      "voiceSlot": {
        "slot": 6,
        "generation": 10,
        "state": "PREPARING",
        "uri": "content://test.provider/voice/v10.ogg"
      }
    },
    "events": [
      {
        "tMs": 15,
        "thread": "HiguRuntime",
        "action": "PLAY_SAME_SLOT",
        "slot": 6,
        "uri": "content://test.provider/voice/v11.ogg"
      },
      {
        "tMs": 25,
        "thread": "HiguRuntime",
        "action": "STALE_CB_PREPARED_AND_ERROR",
        "playerGeneration": 10,
        "what": -1007
      },
      {
        "tMs": 60,
        "thread": "HiguRuntime",
        "action": "CURRENT_CB_PREPARED",
        "playerGeneration": 11
      }
    ],
    "expected": {
      "activeGeneration": 11,
      "oldPlayerReleaseOffGameThread": true,
      "gameThreadReleaseBlockMsMax": 2.0,
      "staleWarningOverwritten": false,
      "v10Started": false,
      "v11Started": true,
      "activeDistinguishesPreparingVsStarted": true
    },
    "evidenceBasis": "Bridge.java:82-92,109-153; media_host.py stale case (host only)"
  },
  {
    "id": "PERF-02",
    "category": "background_target35_focus",
    "initial": {
      "targetSdk": 35,
      "deviceApi": 35,
      "appState": "TOP_RESUMED",
      "focusState": "GRANTED",
      "bgmSlot": {
        "slot": 0,
        "state": "STARTED"
      },
      "voiceSlot": {
        "slot": 6,
        "state": "PREPARING"
      },
      "gameThreadBlockedByDecodeMs": 300
    },
    "events": [
      {
        "tMs": 0,
        "thread": "main",
        "action": "ACTIVITY_ON_PAUSE"
      },
      {
        "tMs": 50,
        "thread": "HiguRuntime",
        "action": "SCRIPT_PLAY_BGM_DURING_PAUSE",
        "slot": 0
      },
      {
        "tMs": 80,
        "thread": "HiguRuntime",
        "action": "CURRENT_CB_PREPARED",
        "slot": 6
      },
      {
        "tMs": 600,
        "thread": "main",
        "action": "ACTIVITY_ON_RESUME",
        "windowFocused": false
      },
      {
        "tMs": 680,
        "thread": "main",
        "action": "ON_WINDOW_FOCUS_CHANGED",
        "hasFocus": true
      }
    ],
    "expected": {
      "suspendPreemptsQueueFront": true,
      "focusAbandonedOnPauseMsMax": 50,
      "newPlayerCreatedWhileBackground": false,
      "voiceStartedWhileBackground": false,
      "focusRetriedOnWindowFocusGained": true,
      "bgmResumedAtT680": true,
      "scriptBlocked": false
    },
    "evidenceBasis": "MainActivity.java:410-428; Bridge.java:60,118-124,213-225; Report 10 10-01/10-02"
  },
  {
    "id": "PERF-03",
    "category": "becoming_noisy",
    "initial": {
      "targetSdk": 35,
      "deviceApi": 35,
      "receiverFlag": "RECEIVER_NOT_EXPORTED",
      "outputRoute": "BLUETOOTH_A2DP",
      "bgmSlot": {
        "slot": 0,
        "state": "STARTED"
      },
      "voiceSlot": {
        "slot": 6,
        "state": "STARTED"
      },
      "gameThreadDecodeInFlightMs": 250
    },
    "events": [
      {
        "tMs": 0,
        "thread": "system",
        "action": "DISCONNECT_HEADSET",
        "broadcast": "android.media.AUDIO_BECOMING_NOISY"
      },
      {
        "tMs": 1000,
        "thread": "system",
        "action": "AUDIO_FOCUS_CHANGE",
        "focusChange": "AUDIOFOCUS_GAIN"
      }
    ],
    "expected": {
      "broadcastDeliveredToNotExportedReceiver": true,
      "pauseLatencyMsMax": 100,
      "mutedUntilUserAction": true,
      "voiceReleased": true,
      "autoResumedAtT1000": false,
      "speakerBlastObserved": false
    },
    "evidenceBasis": "Bridge.java:46-50,186-191,205-218; Report 10 10-04 (OEM untested)"
  },
  {
    "id": "PERF-04",
    "category": "saf_slow_provider",
    "initial": {
      "targetSdk": 35,
      "appState": "TOP_RESUMED",
      "providerLatencyProfile": {
        "queryMs": 1200,
        "openInputStreamMs": 3000,
        "openAssetFileDescriptorMs": 5000
      },
      "scriptState": {
        "file": "onik_004",
        "pc": 120,
        "wait": "Click",
        "input": true
      }
    },
    "events": [
      {
        "tMs": 0,
        "thread": "main",
        "action": "SINGLE_TAP_ADVANCE"
      },
      {
        "tMs": 10,
        "thread": "HiguRuntime",
        "action": "DRAW_SCENE_AND_PLAY_VOICE",
        "imageUri": "content://slow.provider/cg/bg.png",
        "audioUri": "content://slow.provider/voice/v.ogg"
      }
    ],
    "expected": {
      "uiAnrTriggered": false,
      "gameThreadHardBlockedOverMs": 500,
      "audioOpenTimeoutTriggeredBeforeSetDataSourceHang": true,
      "degradedToMutedAndPlaceholder": true,
      "scriptStillAdvanceable": true,
      "onPauseStillCompletesMsMax": 150
    },
    "evidenceBasis": "Bridge.java:146-153,259-261; TreeData.java:145,277 (gap: zero timeout currently)"
  },
  {
    "id": "PERF-05",
    "category": "saf_revoked_and_moved",
    "initial": {
      "targetSdk": 35,
      "appState": "TOP_RESUMED",
      "persistedPermissionValid": true,
      "cachedTreeData": {
        "mgCount": 82,
        "resolvedCacheEntries": 120
      },
      "scriptState": {
        "file": "onik_004",
        "pc": 200,
        "wait": "Click"
      }
    },
    "events": [
      {
        "tMs": 0,
        "thread": "system",
        "action": "RENAME_FILE_ON_STORAGE",
        "path": "cg/bg_room.png"
      },
      {
        "tMs": 20,
        "thread": "HiguRuntime",
        "action": "RESOLVE_AND_DECODE",
        "path": "cg/bg_room.png"
      },
      {
        "tMs": 200,
        "thread": "system",
        "action": "REVOKE_PERSISTED_TREE_URI"
      },
      {
        "tMs": 250,
        "thread": "HiguRuntime",
        "action": "RESOLVE_UNCACHED",
        "path": "voice/ps3/s19/04/990400085.ogg"
      }
    ],
    "expected": {
      "staleUriInvalidatedAndRetriedOnce": true,
      "kickedBackToHomeOnSecurityException": false,
      "degradedToMutedWithReauthBanner": true,
      "existingVerifiedMgCacheIntact": true,
      "saveSlotAccessible": true
    },
    "evidenceBasis": "TreeData.java:42-43,145-162; bridge.cpp:38-39; storage_host.py (missing runtime test)"
  },
  {
    "id": "PERF-06",
    "category": "movie_finish_skip_race",
    "initial": {
      "targetSdk": 35,
      "appState": "TOP_RESUMED",
      "focusState": "GRANTED",
      "videoViewAudioFocus": "AUDIOFOCUS_NONE",
      "movieToken": 1,
      "movieState": "PLAYING",
      "scriptUiKind": 8,
      "scriptResumedCount": 0
    },
    "events": [
      {
        "tMs": 1000,
        "thread": "main",
        "action": "USER_TAP_SKIP_MOVIE"
      },
      {
        "tMs": 1002,
        "thread": "main",
        "action": "VIDEOVIEW_ON_COMPLETION",
        "movieToken": 1
      },
      {
        "tMs": 1004,
        "thread": "main",
        "action": "VIDEOVIEW_ON_ERROR",
        "movieToken": 1,
        "what": 1,
        "extra": -1004
      },
      {
        "tMs": 10000,
        "thread": "main",
        "action": "MOVIE_PREPARE_TIMEOUT",
        "movieToken": 1
      }
    ],
    "expected": {
      "scriptResumedCount": 1,
      "videoViewStoleHostFocus": false,
      "hostFocusIntact": true,
      "alertDialogShown": false,
      "movieLayerDetached": true,
      "bgmAfterMovieStartsNormally": true
    },
    "evidenceBasis": "MainActivity.java:351-399; Report 10 10-06 (device untested)"
  },
  {
    "id": "PERF-07",
    "category": "surface_recreate_process_death",
    "initial": {
      "targetSdk": 35,
      "manifestConfigChanges": "screenSize|orientation|keyboardHidden",
      "movieState": "PLAYING",
      "moviePositionMs": 12450,
      "processInstanceId": "proc-1",
      "scriptUiKind": 8
    },
    "events": [
      {
        "tMs": 0,
        "thread": "system",
        "action": "SURFACE_DESTROYED"
      },
      {
        "tMs": 20,
        "thread": "system",
        "action": "TOGGLE_DARK_MODE_UI_MODE"
      },
      {
        "tMs": 250,
        "thread": "main",
        "action": "ACTIVITY_RECREATE_SAME_PROCESS",
        "processInstanceId": "proc-1"
      },
      {
        "tMs": 2000,
        "thread": "system",
        "action": "AM_KILL_AND_COLD_RESTART",
        "processInstanceId": "proc-2"
      }
    ],
    "expected": {
      "positionPreservedOnSameProcessRecreate": true,
      "restoredPositionToleranceMs": 1000,
      "scriptResumedPrematurelyOnSurfaceDestroyed": false,
      "staleMovieTokenIgnoredAfterProcessDeath": true,
      "cleanColdStartOrSaveLoadOffered": true
    },
    "evidenceBasis": "AndroidManifest.xml:4; MainActivity.java:70,410-428; Report 10 10-07/10-08 (missing onSaveInstanceState)"
  },
  {
    "id": "PERF-08",
    "category": "mask_transition_and_multilayer_pan",
    "initial": {
      "targetSdk": 35,
      "resolution": "2400x1080",
      "refreshRateHz": 120,
      "scene": "onik_000_pc353_4layer_10s_plus_masked_transition",
      "sourceImageSize": "1920x1080",
      "lruLimitBytes": 41943040
    },
    "events": [
      {
        "tMs": 0,
        "thread": "HiguRuntime",
        "action": "DRAW_SCENE_WITH_MASK",
        "durationMs": 1000,
        "layersActive": 4,
        "hasPrevTex": true,
        "hasFilmDrain": true
      },
      {
        "tMs": 500,
        "thread": "main",
        "action": "MEASURE_MIDPOINT_FRAME"
      },
      {
        "tMs": 1000,
        "thread": "HiguRuntime",
        "action": "TRANSITION_END_CHECK"
      }
    ],
    "expected": {
      "midpointFrameChanged": true,
      "previousScreenReleasedAfterEnd": true,
      "jankyFramesPercentMax": 5.0,
      "p95FrameMsMax": 12.0,
      "noPerFrameColorFilterAllocations": true,
      "saveLayerPassCountMax": 2,
      "lruThrashRedecodeCount": 0
    },
    "evidenceBasis": "ScenePainter.java:43-58,70,89-95,124; Bridge.java:248-265; scene.cpp:56-75"
  },
  {
    "id": "PERF-09",
    "category": "low_memory_trim",
    "initial": {
      "targetSdk": 35,
      "lruLimitBytes": 41943040,
      "cachedOffscreenBitmapsBytes": 35000000,
      "visibleOnscreenBitmapsBytes": 24000000,
      "scenePainterPreviousRetainedBytes": 16000000
    },
    "events": [
      {
        "tMs": 0,
        "thread": "system",
        "action": "ON_TRIM_MEMORY",
        "level": "TRIM_MEMORY_RUNNING_LOW"
      },
      {
        "tMs": 100,
        "thread": "system",
        "action": "ON_TRIM_MEMORY",
        "level": "TRIM_MEMORY_BACKGROUND"
      },
      {
        "tMs": 200,
        "thread": "main",
        "action": "RETURN_TO_HOME"
      }
    ],
    "expected": {
      "offscreenLruEvictedOnRunningLow": true,
      "allLruEvictedOnBackground": true,
      "scenePainterBitmapsClearedOnHome": true,
      "onscreenBitmapsStillValidAfterRunningLow": true,
      "oomOrLmkKillOnReturn": false
    },
    "evidenceBasis": "Bridge.java:241,248-251; ScenePainter.java:19; MainActivity.java:79-90 (missing onTrimMemory)"
  },
  {
    "id": "PERF-10",
    "category": "busy_touch_queue_and_edge_semantics",
    "initial": {
      "targetSdk": 35,
      "scriptState": {
        "file": "onik_004",
        "page": 12,
        "typing": true,
        "wait": "Typing"
      },
      "workerBusyMs": 180
    },
    "events": [
      {
        "tMs": 0,
        "thread": "main",
        "action": "SINGLE_FINGER_TAP",
        "page": 12,
        "typing": true
      },
      {
        "tMs": 120,
        "thread": "HiguRuntime",
        "action": "TYPING_FINISHES_NATURALLY",
        "page": 12,
        "typing": false
      },
      {
        "tMs": 220,
        "thread": "main",
        "action": "TWO_FINGER_SIMULTANEOUS_TAP"
      },
      {
        "tMs": 260,
        "thread": "main",
        "action": "THREE_FINGER_HOLD_DOWN"
      },
      {
        "tMs": 300,
        "thread": "main",
        "action": "THREE_FINGER_RELEASE_TO_TWO"
      }
    ],
    "expected": {
      "singleTapLatencyNoDoubleClickWait": true,
      "singleTapNeverSkipsTwoPages": true,
      "twoFingerTapTriggersRightClickCloseWindow": true,
      "threeFingerHoldUsesIndependentForceSkip": true,
      "releaseToTwoFingersStopsForceSkip": true,
      "pendingEventsDroppedDuringBusy": 0
    },
    "evidenceBasis": "FrameControls.java:12,22-48; MainActivity.java:38,191-195,212-215,447-450; P2.3 Handoff Sec 0"
  }
]
```

---

## 7. 设备手测表

> **说明**：性能基线测量建议另出 `profileable`（非 `debuggable="true"`）对照包，以免 ART debuggable 解释执行与 GC 放大误差；签名/数据保持同 `HigurashiEp01_Data` 隔离目录。

| 机型档位 | Android 版本 | 分辨率 / 比例 | 刷新率 | ABI | 缓存状态 | 操作步骤 | 需采集日志字段与建议命令 | 量化通过标准 |
|---|---|---|---|---|---|---|---|---|
| **低端入门机**（4GB RAM, eMMC/UFS 2.1, Snapdragon 680 / Helio G88 级） | Android 11–13 (API 30–33) | 1600×720 或 2400×1080 (20:9) | 60Hz | `arm64-v8a` | **冷缓存**（首次授权）+ **热缓存**（重进复用） | 1. 导入第一章目录；2. 播 OP 完结 + 重开单点跳过；3. 跑 `onik_000` 10s 四层运镜（不点击）；4. 第四日连点 30 句带语音+立绘；5. 切三种画风；6. 遮罩转场 + `onPause`/锁屏/回前台 | `adb logcat -s Higurashi HiguPerf`；`adb shell dumpsys gfxinfo org.higurashi.aplus.lab framestats`；`adb shell dumpsys meminfo org.higurashi.aplus.lab`；`adb shell perfetto -o /data/misc/perfetto-traces/low.pftrace -t 20s sched gfx view binder_driver memory` | 冷启动 `prepare()` 无 ANR；运镜 P95 帧时间 `<= 20ms`（目标 `<= 16.7ms`），Janky `< 8%`；`TOTAL PSS <= 280 MiB`；无 LMK 杀进程；切画风/连点 30 句 0 次丢输入、0 次串音、0 次踢回首页 |
| **中端主力手机**（8GB RAM, UFS 3.1, Snapdragon 7+ / Dimensity 8200 级） | Android 14–15 (API 34–35) | 2400×1080 (20:9) | 90Hz / 120Hz | `arm64-v8a` | 热缓存 | 1. 覆写测试 `targetSdk 35` 音频焦点（`adb shell cmd appops set org.higurashi.aplus.lab TAKE_AUDIO_FOCUS ignore` 或切曲瞬间 Home）；2. 分屏拖动触发 `onPause`；3. 拔有线/断蓝牙耳机；4. 切系统深色模式 (`uiMode`)；5. 三指按住强制快进 5s 再松至 2 指；6. 双指同步右键关窗；7. 播 OP 中狂点跳过 | 同上 + `adb shell dumpsys audio` + `adb shell cmd activity get-config` + `adb shell dumpsys SurfaceFlinger --latency`；采样 `focus_state`, `slot_states`, `mp_prep_ms`, `mp_rel_ms`, `touch_drop_reason` | 后台拒绝焦点 0 崩溃 0 卡剧本，回前台 `<= 300ms` 恢复；拔耳机外放无炸音（暂停延迟 `<= 150ms`）；90Hz P95 `<= 11.1ms` / 120Hz P95 `<= 12ms`，Janky `< 5%`；OP 单次恢复（`scriptResumedCount=1`）；深色模式重建续播不丢档 |
| **旗舰高刷手机**（12GB+ RAM, Snapdragon 8 Gen 2/3 级） | Android 15–16 (API 35–36) | 2712×1220 或 3200×1440 (20:9) | 120Hz | `arm64-v8a` | 冷缓存 + 热缓存 | 1. 用外置 SD / 慢 SAF Provider（或网盘文档）测试 `PERF-04/05`；2. 测试中途撤权 & 改名图片；3. 后台 `adb shell am kill org.higurashi.aplus.lab` 后从最近任务重开；4. 连续播放 10 分钟并监测温控/GC | `adb shell logcat -b all -s Higurashi HiguPerf AndroidRuntime`；`adb shell dumpsys meminfo`；`perfetto` 含 `am`/`memory`/`gfx`；记录 `saf_q_ms`, `img_decode_ms`, `lru_bytes`, `vis_bytes` | `HiguRuntime` 无永久挂起，撤权不退回首页且保留横幅提示；静止点击页持续 `0 fps`（`gfxinfo` 帧数零增长）；`am kill` 重开不消费旧 `movieToken`；10 分钟 PSS 波动 `< 10%`（无持续上涨泄漏） |
| **16:9 基准手机 / 小屏**（6GB RAM） | Android 12–14 (API 31–34) | 1920×1080 (16:9) | 60Hz | `arm64-v8a` | 热缓存 | 1. 检查全屏无黑边下宿主角落菜单与 PC 右下角菜单互不遮挡；2. 连续 20 次 `DrawSceneWithMask` 转场；3. 检查 ADV/NVL/历史/设置截图 | `gfxinfo framestats` + `meminfo` + 截图比对；记录 `saveLayer` 次数、视口尺寸、`img_bytes_alloc` | 有效游戏画面 0 遮挡；60Hz P95 `<= 16.7ms`，P99 `<= 25ms`；转场结束 `previous` 即时释放；连续 20 次切场景 `Graphics` 内存回落至稳态 |
| **4:3 / 16:10 平板**（8GB RAM） | Android 13–15 (API 33–35) | 2048×1536 (4:3) 或 2560×1600 (16:10) | 60Hz / 120Hz | `arm64-v8a` | 热缓存 | 1. 核对视口居中与上黑边宿主入口；2. 运行 `onik_000` 10s 四层运镜 + `film` 去色/反色 + 遮罩层；3. 分屏与横竖旋转边界测试 | `gfxinfo framestats` + `meminfo`（重点看 `EGL mtrack`/`Graphics`）；`perfetto` GPU/RenderThread slice | 大面积 `saveLayer`（`2560×1440` ≈ `14.06 MiB/层`）下 60Hz P95 `<= 16.7ms`、120Hz P95 `<= 12ms`；`Graphics + Native + Java PSS <= 380 MiB`；触控坐标映射误差 `< 2dp` |

---

## 8. 证据边界声明

**严禁将任何桌面模拟、JVM 单测或静态检查表述为“真机通过”、“卡顿已解决”或“与 PC 版一致”。** 当前仓库每项能力的真实证据级别如下：

| 能力模块 | 当前已有证据（仅主机/模拟/离线） | 明确缺失的真机/未验证证据 |
|---|---|---|
| 音频桥接 (`Bridge.java`) | `tests/media_host.py`（8 组 59/59）：用假 `MediaPlayer` / 假 `Looper` / 假 `AudioManager` 验证 `sound/active/pause/dispose`、同槽代次隔离与 4000ms 看门狗 | 未测真实 `mediaserver`/`NuPlayerDriver` `setDataSource` 阻塞、`release()` 耗时、AFD 偏移/未知长度、真实 `AUDIOFOCUS_REQUEST_FAILED`、`RECEIVER_NOT_EXPORTED` 下 `ACTION_AUDIO_BECOMING_NOISY`、蓝牙延迟、OEM 焦点策略 |
| `VideoView` 过场影片 (`MainActivity.java`) | 仅静态核查（`media_host.py` **不覆盖** `MainActivity`/`VideoView`） | 未测 `setVideoURI` 主线程耗时、硬解 MP4、跳过/完成/错误竞态、独立 `surfaceDestroyed`、深色模式重建续播、`am kill` 冷启 |
| SAF 存储与权限 (`TreeData.java`) | `tests/storage_host.py`：用本地 `File` 模拟 `DocumentsContract` 跑通 82 MG、`tips.json`、缓存复用与缺失/损坏/冲突/撤权保护旧缓存 | 未测真实 `DocumentsProvider` 慢查询、大目录 Cursor 耗时、不可 seek 流、云盘虚拟文档、运行时撤权不崩溃、文件移动重查、SD 卡拔出 |
| 触控、手势与视口 (`FrameControls.java`) | `tests/Controls.java`：验证现有单击/双击/三指/滑动/返回键/20:9·16:9·4:3 `Viewport` 纯算法 | 未测真实 `MotionEvent` 多指 `pointerId` 跟踪、OEM 三指截屏冲突、`MainActivity` 单槽 `pendingOp` 竞争；**且两指同步右键与 P2.3 要求的 PC UI 语义尚未实现** |
| 脚本执行、存读档与 JNI (`bridge.cpp`, `runtime/mg`) | CTest 6/6（399 检查）、Python 22/22、桌面 JVM 跑 JNI（ titles/OP 请求/4 层运镜/第四日 PC 12/20 稳定帧） | 未测 `arm64-v8a` 真机 `Canvas` 像素渲染、真实 `StaticLayout` 字体排版、口型驱动（`Host::Audio::level()` 仍固定为 `0`）、`libhigu.so` 实际帧时间与 GC |
| 构建与 APK 静态合规 | `P2-signed.md`（v2/v3 签名、zipalign、4×ELF LOAD 16 KiB、DEX/JNI 入口、CRC） | `0.2.0-p22` 未在任何真机安装、覆盖升级、启动或测量帧率；仅用户对旧 `v1` 反馈过“OP 和对话可用，但卡顿、动效瞬切/无响应、立绘不全、UI 遮挡” |

---

## 9. 下一版本帧预算与不丢输入硬性门禁

下一版本在声称“第一章性能达标”并开放第 2–8 章适配之前，必须在至少 **1 台低端 (60Hz) + 1 台中端 (90/120Hz) + 1 台平板** 的 `profileable`/Release 对照包上**全部满足**以下硬性门禁：

### 9.1 60Hz / 90Hz / 120Hz 帧预算硬门禁

| 预算分项 | 60Hz 目标 (`16.67ms`/帧) | 90Hz 目标 (`11.11ms`/帧) | 120Hz 目标 (`8.33ms`/帧) | 强制工程前提 |
|---|---|---|---|---|
| **总端到端帧时间 (P95 / P99)** | `<= 16.0ms` / `<= 22.0ms` | `<= 10.5ms` / `<= 15.0ms` | `<= 8.0ms` / `<= 12.0ms`（中端放宽上限 `12.0ms`） | `debuggable="false"` 或 `profileable` 测量；Janky frames `< 5%`（低端 `< 8%`） |
| **UI 主线程 (`main` `onDraw` + `layout` + 触控)** | `<= 6.0ms` | `<= 4.5ms` | `<= 3.5ms` | 预建并缓存 `ColorMatrixColorFilter` / `Viewport`；`saveLayer` 叠加 `<= 2` 层；`typeset` 不在动画帧重算 |
| **RenderThread / GPU 绘制回放** | `<= 8.0ms` | `<= 5.5ms` | `<= 4.0ms` | 静止页 `0 fps`；`Auto`/`Wait::Time`/`Wait::Slot` 无视觉变化时不得驱动无效重绘 |
| **JNI `frame()` + C++ `step()` (不含解码与 I/O)** | `<= 2.0ms` | `<= 1.5ms` | `<= 1.0ms` | 用扁平数组/二进制或增量字段替代每帧全量 `Json::dump()` + `JSONObject`；脏标未变不写 `global.json` |
| **单帧异步位图解码（移出 `HiguRuntime` 后）** | 阻塞主/游戏线程 **`<= 1.0ms`**；后台解码 `1080p <= 25ms` | 阻塞 **`<= 1.0ms`**；后台 `<= 20ms` | 阻塞 **`<= 1.0ms`**；后台 `<= 16ms` | 解码线程 + `inSampleSize` 按目标视口降采样（遮罩优先 `ALPHA_8`/不透明背景 `RGB_565`）；单槽 LRU 与 `visible` 统一计账 + `onTrimMemory` |
| **SAF 查询 / `openInputStream` / AFD** | 阻塞 `HiguRuntime` **`<= 0.5ms`（仅缓存命中）**；软超时 `250ms` 查/`500ms` 开；硬超时降级 `<= 2000ms` | 同左 | 同左 | 异步 I/O 池；异常不抛 `IllegalStateException` 退出游戏；`FileNotFoundException` 失效重试 1 次；`SecurityException` 静音横幅引导 |
| **音频 `MediaPlayer` (`setDataSource`/`prepare`/`release`)** | 阻塞 `HiguRuntime` **`<= 2.0ms`**（`release()` 卸载到独立 `releaseExecutor`）；`prepareAsync` 总超时 `<= 4000ms` | 同左 | 同左 | 总超时覆盖 AFD 打开 + `prepareAsync()`；区分 `PREPARING`/`STARTED`/`PAUSED`/`COMPLETE`；`onPause` 经 `postAtFrontOfQueue` 立即暂停并在主线程注销 `noisy` |
| **内存上限 (`TOTAL PSS`)** | 手机 `<= 280 MiB`；平板 `<= 380 MiB` | 同左 | 同左 | 统一管理 LRU + 屏内引用 + `ScenePainter.previous` 及时置空；`home()` 立即回收 |

### 9.2 触控队列、边沿消费与不丢输入硬性门禁（对齐 P2.3 语义）

1. **移除单击 215ms 双击等待窗**：单指轻触直接按“鼠标左键”边沿触发（满足 P2.3：不得为了双击检测延迟单点）；两根手指**同时按下**（建议判定窗 `<= 80ms`，且全程按 `pointerId` 跟踪）独立映射“鼠标右键 / 关闭对话框”。
2. **用有界保序队列替代单槽 `pendingOp`**：`busy` 期间的输入事件（至少支持容量 `16` 的 FIFO，且强制释放类事件 `FORCE_SKIP_UP` / `MENU` / `ON_PAUSE` 不得被普通点击挤出或互相覆盖）按原始 `eventTime` 顺序消费；严禁静默丢弃 `MENU`、`RIGHT_CLICK`、`HISTORY` 或 `FORCE_SKIP_UP`。
3. **防跨页误触的严格边沿绑定**：每个 `TAP_LEFT` 事件携带按下瞬间的 `(page, typing, wait, inputEnabled)` 令牌；仅允许**“同一页内补完打字”或“打字已完成时推进 1 页”**，**严禁一次点击跨两句**，也**严禁在打字自然结束的 1–200ms 竞态窗内静默吞掉用户有效点击**（若按下时 `typing==true`、到达游戏线程时 `typing` 刚结束，应明确消费策略并在单测中锁定，不得依赖 `215ms` 计时器撞运）。
4. **三指 `Ctrl` 强制快进严格隔离**：与菜单“已读快进”使用独立标志（不得复用开关语义）；`pointerCount >= 3` 进入、`pointerCount < 3` / `ACTION_CANCEL` / 进菜单 / `onPause` / `Wait::Ui` / `movie` 立即退出，且保证松指事件 100% 投递至游戏线程（不丢 UP），逻辑推进速率与屏幕刷新率解耦（例如统一 `<= 30 页/s`）。
5. **不丢输入量化指标**：在 `PERF-10` 与低端/中端实机 10 分钟压测中，`touch_drop_reason != "expected_guard"`（如 `queue_overflow`、`overwritten_by_single_slot`、`stale_215ms_timer`）计数值必须严格 **`== 0`**；每 100 次合法单指/双指/三指/滑动输入，游戏状态机响应率 **`== 100%`**；同槽语音/影片结束事件触发脚本恢复次数 **`== 1`**。

---

*(报告完毕。所有结论均绑定当前实际源码与已核实行号；未执行任何写操作与网络访问。)*
