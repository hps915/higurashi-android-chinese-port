# 寒蝉 A+ 安卓运行时 P2.8 交接文档：三指切景加速顿挫、正常阅读微卡顿排查、Ep08 英文 UI 彻底治理与全章原版贴图精修

> **给下一执行模型的完整、零猜测任务说明。**
> **生成原因**：前序模型（多模态看图分析）已亲眼逐张查看用户上传的全部 **11 张 P2.7 真机实拍截图** 并完成代码与原版 `sharedassets0.assets` 贴图级取证；因剩余额度约 15%，按用户指示**未擅自改动 P2.7 代码与 APK，直接输出完整调研+精确修复蓝图供接续实施**。
> **基线状态**：P2.7 已在用户手机安装测试并确认 **「没什么大 bug，全屏视口、碎片卡、存读档默认保存与缩略图、正常对话快进均已大幅改善」**。本轮只做 P2.8 精修与性能优化（**禁止回退 P2.5–P2.7 任何成果**）。

---

## 0. 基线与工作区现场

- 工作目录：`D:\Galgame\寒蝉鸣泣之时\安卓移植版1`（**非 git 仓库**；Windows 11 Pro，PowerShell 5.1）。
- PC 原始数据目录：`D:\Galgame\寒蝉鸣泣之时\寒蝉鸣泣之时：1鬼隐篇\` .. `8祭囃篇\`（**只读，绝不修改原数据，绝不把任何游戏版权图片打包进 APK**）。
- 当前已发给用户并装机测过的基线版本（**P2.7**）：
  - APK：`higu-runtime/build/p27/higu-debug.apk`（`2,864,878` B，SHA-256 `59ceb795aae7cfba42ea038c680e3b47b8a1dca5c3978e269cefd2addcd0e6c7`）
  - 身份：`org.higurashi.aplus.lab` · `versionCode 7` · `versionName 0.2.7-p27` · `arm64-v8a` · `minSdk 26 / targetSdk 35` · **0 权限**
  - 签名证书 SHA-256：`bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`（P2.8 须沿用同一证书和包名，直接覆盖升级勿卸载）
  - 源码指纹：`higu-runtime/reports/P27-source-sha256.json`（142 项）
  - **开工前必做**：先建立独立回退快照 `higu-runtime/build/rollback-p27-59ceb795/`（校验 142 项 `bad=0`），不动 `build/p23..p27/`、`build/rollback-p23..p26/` 及 `reports/P23..P27-*`。
- 本轮已永久归档的 **11 张 P2.7 真机实拍反馈截图**（新模型务必先用 `read_file` 亲眼查看！）：
  `higu-runtime/build/p27-phone-feedback-20261226/`
  1. `01-ep01-or-04-title-pills.jpg`（出题篇标题：4 个白边胶囊按钮）
  2. `02-ep08-title-english.jpg`（**祭囃篇标题：全英文 + 排版与黑条**）
  3. `03-ep08-config-text-overlap.jpg`（**祭囃篇设置：中文与背景英文 `"T"` 严重重叠**）
  4. `04-ep08-load-prompt-patch.jpg`（**祭囃篇读档弹窗：方形黑块糊在胶囊按钮上 + 底部蝉线稿露边**）
  5. `05-ep08-saveload-overlap-english.jpg`（**祭囃篇存读档：左上 `"存档/读档"` 压住 `"SAVE & LOAD"` + 返回键黑块 + 英文空槽 LOGO**）
  6. `06-ep08-chapter-end-save-english.jpg`（**祭囃篇章节结束：中间 `SAVE & LOAD` 英文且尺寸与另 3 个中文胶囊不一致**）
  7. `07-ep04-chapter-end-size-mismatch.jpg`（**出题篇章节结束：`保存与载入` 贴图偏小模糊，与另 3 个矢量胶囊不协调**）
  8. `08-ep04-new-tips-return-patch.jpg`（**出题篇本章新提示：右上 `返回` 胶囊中间被黑方块糊住；空卡框略生硬**）
  9. `09-return-title-prompt-patch.jpg`（**返回标题确认弹窗：同 #4，方形黑块糊在按钮上 + 底部白线稿露边**）
  10. `10-ep06-title-boxy-strips.jpg`（**罪灭篇标题：中文正确无重影，但每行背后的暗色半透明横条有生硬矩形边缘**）
  11. `11-ep08-preview-english-overlap.jpg`（**祭囃篇章节预览：底部 `Exit` / `Start` 为英文，且 `Start` 压住右下角 `07th Expansion presents...`**）
- **已验证通过、禁止回退的 P2.7 改善**：
  - 20:9 全屏视口上下贴边无黑边、严格居中、`≡` 圆角胶囊位置（11 张图全满分！）。
  - Ep06 标题无双层白字压图、Ep08 4×2 碎片卡网格 + 原版碎裂玻璃、存读档默认打开「保存」并配金色底线、保存缩略图与 `SaveArchive.java` 安全 ZIP 同步、Ep08 `&opening` OP 选项已汉化为 `启用播放`/`禁用播放`。
- **工具链**：本机无 `adb`/真机；JDK 21、Python 3.12、CMake 3.31.6、Ninja/MinGW、Android SDK 35 / build-tools 35.0.1 / NDK r28c 均就绪（详见 `HANDOFF-P2.7-*.md`）。

---

## 1. 第一类问题：性能与流畅度（P2.8 性能专题）

### 1.1 【明确 Bug】三指加速时每次「切换场景」都明显顿一下（正常对话加速很快）

**用户原话**：
> 「三指加速的时候，在切换场景的画面会顿一下，然后才会再接着加速，一到切换场景就会顿顿的。正常的对话是正常的很快加速，这个修复」

**已定位的代码根因（4 处叠加）**：
1. **同步 SAF 解码阻塞 worker 线程（主因！）**
   - 文件：`android/java/org/higurashi/aplus/lab/Bridge.java` 行 `817–828`（`image()`）。
   - 现状：`warmImages`（`android/jni/bridge.cpp` 行 `433`）目前**只预热 `init` 阶段的 `titleArt` 和口型嘴部帧**，完全不预热即将切换的场景背景/立绘/遮罩！
   - 后果：正常对话快进时背景和立绘全在 `visible`/`cache` 里命中（耗时 < 1 ms）；一旦遇到 `DrawScene` / `DrawSceneWithMask` 切景，worker 线程必须同步通过 SAF `ContentResolver.openInputStream(uri)` 打开并 `BitmapFactory.decodeStream()` 解码新背景 PNG + 遮罩 PNG + 新立绘（真机上单张 `1280×960` / `1920×1080` PNG 常阻塞 **50–300 ms**），肉眼表现就是**每切一次场景顿一下**！
2. **`DrawScene` / 运镜 / `Wait::Actions` 与跳过门控联动**
   - 文件：`runtime/mg/src/game.cpp` 行 `464–478`、`571–574` 与 `runtime/mg/src/commands.cpp` 行 `241–243`。
   - 排查重点：
     - 检查 `scene.hasParallelMotion(now_)` / `waitingForTimedMotion()` 在三指强制加速（`forceSkip_ == true`）时是否仍让 `DrawScene` / `DrawSceneWithMask` / `MoveBustshot` 走 `Wait::Actions` 真实动画时长，而不是立即 `finishAll(now_)` 瞬切完成！
     - 检查 `forceSkip_` 状态下遇到 `SetValidityOfSkipping(false)` → `canSkip=false` 时，`MainActivity.updateInputGate()`（`releaseHoldIfDisallowed()`）会发 `FORCE_SKIP=0` 断开加速，随后恢复 `canSkip=true` 再重发 `FORCE_SKIP=1`；若切景前后短暂开关 skipping，也会产生一顿一顿的体感！
     - 检查 `game.cpp:585` `waitText()`：在 `skipping()` 时每页 `Wait::Click` 都 yield 一次（注：原本是为了给 `ACTION_POINTER_UP` 留机会，但可以核查三指加速期间是否可以一次 `tick` 内在不吞掉松手事件的前提下合并无新图片的连续空文本/命令帧，避免多趟 JNI/UI 往返）。
3. **转场离屏图层与遮罩开销**
   - 文件：`android/java/org/higurashi/aplus/lab/ScenePainter.java` 行 `240–248`。
   - 若三指加速期间 `transitionProgress < 1` 未被 `scene.finishAll(now_)` 置 1，每帧还会触发全屏 `saveLayerAlpha` + `ColorMatrixColorFilter(DST_IN)` 离屏合成，大幅增加 GPU/CPU 负担！
4. **切景解码优化方案建议（按收益排序，务必保留 P2.5-A `visible` 与 40 MiB `cache` 互斥所有权！）**：
   - **① 快进期间强制完成转场与遮罩**：在 `forceSkip_ == true`（且无必须交互）时，核实 `DrawScene` / `DrawSceneWithMask` 直接跳过 `ms` 过渡动画并把 `transition.active = false`、`progress = 1`，杜绝 `saveLayerAlpha` 和无意义的 `Wait::Actions` 帧等待。
   - **② 异步/并行解码 + 低成本缩放**：
     - 给 `Bridge.java` 的 `image()` 解码检查 `inPreferredConfig = RGB_565`（仅对确定**无透明通道的 `bg`/`haikei` 背景层**，内存和解码带宽直接减半！立绘/遮罩保持 `ARGB_8888`）。
     - **跳过时跳帧/合并前瞻**：`forceSkip_` 模式下在 `game.cpp` 的单次 `update()` 里（设定小时间预算如 8–12 ms 或最多跳过 N 个纯命令/无新图页）连续推进直到出现新画面或 `Wait::Ui` 或松手信号；或者增加轻量 **剧本前瞻预热**（在 C++ 扫描当前脚本接下来数条指令的 `DrawScene` / `DrawSceneWithMask` / `DrawBustshot` 目标图像 URI，放入 `warmImages` 供 `IMAGE_WARMER` 后台线程预先解码进 `cache`，切景时零阻塞命中！）。
   - **③ `FrameControls` / `MainActivity` 实测诊断日志**：补充三指加速切景专项基准到 `p25_bench.py` 或新脚本 `p28_skip_bench.py`（统计每百页快进的总耗时、切景单帧 p50/p95/max、同步 `decodeStream` 次数与耗时、GC 次数），对比优化前后数据。
   - **④ 注意内存红线**：P2.5-A 已知 `visible + 40 MiB cache` 叠加峰值可达 ~80 MB；预热背景用 `RGB_565` 可压低峰值，同时可实现 `onTrimMemory(TRIM_MEMORY_RUNNING_LOW)` 清理 `cache`（不动 `visible`）。

### 1.2 【探索优化】正常对话阅读时偶尔「顿一下」

**用户原话**：
> 「另外探索，正常对话的时候，还能不能在性能优化更流畅？现在已经很完美了，但是偶尔还是会有顿一下的感觉，不排除我有错觉的现象」

**已发现的潜在微卡顿点（供 P2.8 排查与定量压测）**：
1. **`ScenePainter.heading()` 每帧分配 `LinearGradient`（P2.7 新增的小隐患）**：
   - 文件：`ScenePainter.java` 约行 `495–505`（非 `configbg`/`saveloadbg` 标题分支）。改为按 `r` 缓存复用字段（如同 `answerTitleBg`），避免重绘时产生无谓对象分配。
2. **打字期间每帧 JSON 序列化/反序列化**：
   - 文件：`android/jni/bridge.cpp` + `Bridge.java:930`。
   - 打字机每吐 1 个字（`visible` 变化），`bridge.cpp` 都会 dump 整份帧 JSON（含全部 layers、choices、tips、layout），`Bridge.java` 又 `new JSONObject(text(lastFrame))` 整包解析！可在 P2.8 评估：仅变化 `visible`/`lip` 时走极简增量字段或复用解析结构，降低 GC 尖峰（特别是 Android ART 年轻代 GC 偶发 8–16 ms 微卡顿）。
3. **文字 `setShadowLayer` 与首次立绘/表情同步解码**：
   - 核查 Android 硬件加速下 `uiFont.setShadowLayer` / `font.setShadowLayer` 是否在某些 OEM GPU 上触发额外离屏/纹理上传。
   - 核查正常对话中第一次出现新立绘表情时的同步 `decodeStream`（可通过上述前瞻预热 `warmImages` 解决）。
4. **验证方法**：引导用户遇到微卡顿时点右上 `≡ → 运行诊断`，抄录 `draw intervals / slow / max`、`worker latest/max / queue/UI`；并在桌面用 `p25_bench.py` 做严格前后 A/B（确保不退化 P2.5-A `lip_active` p95 `32.7 µs` / 0 慢帧 / 0 GC 指标）。

---

## 2. 第二类问题：11 张真机截图逐项剖析与 UI 彻底治理

> **用户最高原则（务必严格遵守！）**：
> - **「你弄贴图的时候，弄出来的是中文版的贴图，不要导出英文或日文贴图」**
> - **「祭囃篇由于和前面 7 篇的汉化组不一致，所以要单独对待，但大部分都是通用的」**
> - **绝不把游戏版权资产打包进 APK！** 所有原版图片只能运行期从用户本机授权目录提取。

### 2.1 【事实取证】为什么只有 Ep08（祭囃篇）全英文、设置重叠？

本次已亲手从本机 `HigurashiEp08_Data/sharedassets0.assets` 导出原图查证（对照 `Ep06` 同名资产）：

| 资源名 | Ep01–04（出题篇，YCX 汉化） | Ep05–07（解题篇，同汉化组） | Ep08（祭囃篇，**另一汉化组，未汉化 Unity UI！**） |
| --- | --- | --- | --- |
| `TitleHigurashi` | 中文白边胶囊（`开始游戏`/`继续游戏`/`系统设置`/`追加内容`/`退出游戏`） | 中文右下红渐变条（`开始游戏`/`继续游戏`/`系统设置`/`附加内容`/`退出`）+ `(C) 龙骑士07` | **全英文**（`START`/`CONTINUE`/`CONFIG`/`EXTRA`/`QUIT`）+ `(C) Ryukishi07 / 07th Expansion` |
| `ChapterPreview` | 中文红/蓝条（`退出`/`开始`） | 中文红/蓝条（`退出`/`开始`） | **全英文**（`Exit`/`Start`） |
| `HigurashiMenu` | 中文图标胶囊（`保存与载入`/`系统设置`/`隐藏文本框`/`返回到主菜单`/`退出游戏`） | 中文图标胶囊 | **全英文**（如 `SAVE & LOAD`） |
| `configbg` | 左侧空白红条（无内嵌英文字） | 左侧空白红条（或对应中文） | **左侧内嵌巨型英文**：左上 `CONFIG SYSTEM SETTINGS`，每一行从 `x=218` 开始直接印着 `TEXTBOX OPACITY` / `VOICE VOLUME` / `MUSIC VOLUME` / ... → **导致我们的中文 `"设置"`、`"文字速度"` 直接压在 `"T"` 上！** |
| `saveloadbg` | 左上干净底条 + 中文小 LOGO 空槽 | 中文/干净底条 | **左上内嵌 `"SAVE & LOAD"`** + 10 个英文 `Higurashi When They Cry` 空槽 + 底部 `Quick Save 1..3` → **导致 `"存档 / 读档"` 直接压在 `"SAVE & LOAD"` 上！** |
| `dialog_save` | 顶部白字 `"要保存存档吗？"` + 左侧中文 LOGO + 右下灰色寒蝉线稿水印 | 顶部中文 `"要保存存档吗？"` + 寒蝉水印 | 顶部英文 `"SAVE DATA?"` + 左侧英文 LOGO + 右下灰色寒蝉线稿水印 |
| `SGMenu990000` | 干净渐变背景 | 干净渐变背景 | 左上内嵌 `"MENU"`（P2.7 已用渐变条修复标题栏穿字） |
| `TipsPrefab` | `tips000..019` 中文/图卡 | `tips_001..051` | `k_1..k_52` + `fragment_*` 可用，但 `exit_normal` 为英文 `"EXIT"` |

**结论非常清楚**：Ep08 的 `sharedassets0.assets` **本身就没有汉化任何 UI 贴图**！只有 `CompiledUpdateScripts` 中的剧情文本与 `fragmentdata.txt`（大部分）被汉化了。

### 2.2 P2.8 推荐的统一 UI 架构（彻底消除英文、重叠、贴图感）

**核心策略：双层方案（零版权进 APK + 全 8 章纯中文高质感！）**

1. **彻底根除 `capsule()` 的「方形黑块糊上去」Bug（影响截图 `04`、`05`、`08`、`09` — 全 8 章共通！）**
   - **根因位置**：`ScenePainter.java` 的 `capsule()` 方法（行 `~700–710`）执行了：
     ```java
     fill(c, l, r.top+r.height()*.21f, right, r.bottom-r.height()*.21f, 0xa8000000 | (color&0xffffff));
     ```
     为了遮盖原版精灵中央的英文/日文字，它粗暴地画了一个**深棕不透明矩形**盖在白色圆角胶囊中间！肉眼看就是「整个方形贴图糊上去」。
   - **精确修复**：对于所有需要**动态中文文案**的按钮（`返回`、`取消`、`读取`、`保存`、`返回标题`、`退出`），**不要再把原版带文字精灵切开糊黑块！** 统一改为高质量矢量寒蝉风格圆角胶囊（`drawRoundRect` + 柔和暗红/玄黑垂直渐变填充 + 1.5–1.8 px 柔和白/金边 + 按下时亮红渐变发光 + 居中 serif 中文），与 `HigurashiMenu` / 标题胶囊视觉浑然一体且边缘丝滑无任何方框接缝！

2. **彻底根除 `configbg` / `saveloadbg` 内嵌英文重叠（截图 `03`、`05`）**
   - **根因位置**：`ScenePainter.heading()` 和 `ScenePainter.settingRule()` 硬编码裁切 `configbg (218, 10, 348, 25)` 和 `saveloadbg (74, 7, 168, 24)`。
   - **精确修复**：
     - **`heading()`** 与 **`settingRule()`**：统一使用**纯代码平滑红色横向渐变条**（左端深绯红 `0xe68b181b` / `0xcc5a1014` 平滑淡出至透明 `0x00000000` + 细竖高亮标线），**不再从 `configbg` / `saveloadbg` 裁切任何带字区域！** 这样全 8 章（无论 Ep01 还是 Ep08）的设置行和顶部标题栏都**绝对干净、零英文重影、100% 统一质感！**
     - **存读档空槽**：对 `Ep08`（或检测到 `saveloadbg` 为英文版时），空槽左侧占位改为干净暗色带细框 + 半透明暗红中文小标（如 `寒蝉` / 留白）而不是英文 `Higurashi When They Cry`！

3. **彻底根除确认弹窗（`Style.PROMPT`）底部线稿露边与接缝（截图 `04`、`09`）**
   - **根因位置**：`ScenePainter.prompt()` 用 `dialog_save` 四角切片拼接，却在中间硬盖 `fill(l+5, t+17, r-5, b-17, BLACK)`，导致底部 `dialog_save (0, 146, 486, 195)` 中的灰色寒蝉翅膀/线稿只露出半截在右下边缘，像破图！
   - **精确修复**：改为精致的矢量寒蝉确认弹窗（`drawRoundRect` 圆角玄黑半透明毛玻璃底 `0xf00a0709` + 柔和白边 `2px` + 顶部/底部细红装饰线 + 微弱外阴影），两个按钮用上面修好的无方框胶囊。干净、大气、全 8 章统一、零露边零接缝！

4. **彻底根除章节结束界面（`Style.CHAPTER`）按钮大小不一与英文 `SAVE & LOAD`（截图 `06`、`07`）**
   - **根因位置**：`ScenePainter.drawMenuButton()` 中，只有 `"存档／读档"` 命中了 `case "存档／读档": normalKey="save_normal"` 而画出较小的原始 `342×58` 精灵（Ep08 为英文 `SAVE & LOAD`，Ep01–07 为偏小模糊的 `保存与载入`），其余 3 项（`新提示`、`全部本章提示`、`继续`）走矢量圆角胶囊（更宽更大更清晰）！
   - **精确修复**：在 `Style.CHAPTER`（含 Ep08 碎片入口页）中，**全部 4–5 个按钮统一使用同尺寸同风格的矢量寒蝉胶囊**（或若用图标，只裁切 `save_normal` 左侧白色软盘**纯图标区域** `x ∈ [0, 0.18]` 配 crisp 中文「存档／读档」），杜绝「一个英文小图夹在三个中文大按钮中间」的割裂感！同理 `Style.GAME_MENU` 中 Ep08 也绝不能显示英文 `SAVE & LOAD` / `CONFIG` / `HIDE` 等！

5. **Ep08（祭囃篇）标题界面 & 章节预览界面英文彻底中文化（截图 `02`、`11`）**
   - **问题**：Ep08 自身的 `TitleHigurashi` 和 `ChapterPreview` 全是英文（`START/CONTINUE/CONFIG/EXTRA/QUIT`、`Exit/Start`），且 `ChapterPreview` 的 `Start` 压住了右下角 `07th Expansion presents...`。
   - **两种合法、零版权进 APK 的修复方案（强烈建议组合：方案 B 优先 + 方案 A 兜底！）**：
     - **方案 B（用户本机跨章中文 UI 复用，最还原 PC 原版！）**：
       - 解题篇 Ep05、Ep06、Ep07 的 `TitleHigurashi`、`ChapterPreview`、`HigurashiMenu` 和 `07copyright` 与 Ep08 规格**完全同构**（`1024×1024` / `534×55` / `342×58`）且**已是精美中文**！
       - 在 `MainActivity` 启动/校验 Ep08 时，检查用户本机是否已授权 `chapterSlots[5]`（Ep06 `罪灭篇`）或 `chapterSlots[4]`（Ep05）或 `chapterSlots[6]`（Ep07）且其 `UiAtlas` 已就绪。若是，则**按组借用该中文解题篇 atlas 的 `title`（含 `07copyright` = `(C) 龙骑士07`）、`preview`、`menu` 组**（绝不借用 `tips` / 碎片 `k_1..k_52` / `fragment_*`，那些仍来自 Ep08！）。
     - **方案 A（零跨章依赖中文矢量兜底，保证哪怕用户只装了 Ep08 也 100% 全中文！）**：
       - 当 `chapter == 8` 且没有已授权的 Ep05–07 中文图集时，不渲染 Ep08 的英文 `TitleHigurashi` / `ChapterPreview` / `HigurashiMenu` / `07copyright`！
       - 改用**高质感中文排版**：
         - **标题按钮（解题篇通用，同时修复截图 `10` Ep06 的生硬暗色方条！）**：**去掉硬边缘矩形 `answerTitleBg`！** 改为右对齐纯 serif 中文（如 `开始游戏`/`继续游戏`/`系统设置`/`附加内容`/`退出`）配多层柔和文字阴影（或在最右侧加一整块极柔的纵向大羽化暗幕，绝不一条一条框出黑矩形！）；仅在手指按下/选中某一项时，从右向左拉出原版红色羽化渐变光条！版权行显示中文 `(C) 龙骑士07 / 07th Expansion`。
         - **章节预览 `返回标题` / `开始`**：使用平滑左右羽化的红/蓝渐变中文条，并将右侧 `开始` **适当收窄/微调纵向位置**（避开 `07th Expansion presents...` 文字重叠，如贴最底边 `y=436..472` 或左对齐/更纤细紧凑高度 `28–30px`）。
         - **游戏菜单（Ep08）**：统一高清白边图标胶囊 + 中文文案。
   - **顺带微调截图 `01`（出题篇 Ep01–04 标题胶囊）**：检查 `titleButton` 的垂直间距与高度（当前 4/5 按钮 `y=261..430`，略紧且 `系统设置` 略贴白线），可按 PC 原版比例微调上下留白与宽度（或 slightly downscale `fitImage` 到 92% 留出呼吸感），并核实 `start-normal` 在出题篇有略微羽化的描边而非过粗白边。
   - **顺带核查截图 `08`（Tips 空卡位）**：当前 2 张提示卡后面跟着 6 个空白深框，略显呆板；可把空槽边框透明度调极低（`0x286c5149` / `0x18100c0e`）或仅画淡淡底框，视觉更干净聚焦。

6. **Ep08 章节预览顶栏日文 `祭囃し編 ~最後くらい幸せな夢を~` 说明（截图 `11`）**
   - 此文字**内嵌在 Ep08 `StreamingAssets/CG/` 的原版预览背景 CG 图里**，不是 UI 控件或脚本文字；向用户诚实说明或核查 Ep08 `CG/` 下是否有中文版预览 CG（`_c`/`_zh` 后缀）——若有则优先选用，无则保持原版背景图不强行涂抹破坏画质。

7. **全 8 章逐章自检矩阵（防止「只修了 1/4/6/8 漏掉 2/3/5/7」）**
   - 在 `tests/ui_atlas_all_host.py` 中新增**UI 语言与贴图检查**：导出并亲眼用 `read_file` 查看 **Ep02、Ep03、Ep05、Ep07** 的 `TitleHigurashi`、`ChapterPreview`、`HigurashiMenu`、`configbg`、`saveloadbg` 抽样联系表，确认这 4 篇哪些是中文、哪些含英文，**逐章登记进 `ChapterRegistry.java`（如布尔字段 `boolean nativeChineseUi`）**！

---

## 3. 建议执行顺序与验收门槛

1. **建立回退快照**：`build/rollback-p27-59ceb795/`（校验 `reports/P27-source-sha256.json` 142 项 `bad=0`）。
2. **排查并修复性能（§1）**：
   - 先写/跑基准复现「三指加速切景耗时」与「正常对话逐帧分配」，重点查 `game.cpp` (`hasParallelMotion`/`waitingForTimedMotion`/`Wait::Actions`/`forceSkip_`) 与 `Bridge.java` (背景同步解码 + `RGB_565` + 剧本前瞻预热 `warmImages`) 与 `ScenePainter.java` (`heading()` 缓存 `LinearGradient`)。
   - 验证 P2.5-A `lip_active` 性能不退化（p95 ~33 µs、0 慢帧、0 GC）。
3. **检查 Ep02/03/05/07 贴图语言**并完善 `ChapterRegistry.java`。
4. **修复全部 11 张截图对应的 UI 问题（§2.2）**：
   - 移除 `capsule()` 方形黑块、移除 `configbg`/`saveloadbg` 带字区域裁切、改精致矢量 `PROMPT` 弹窗、统一 `CHAPTER` 4/5 按钮尺寸与中文、去掉 Ep06/08 `TITLE` 生硬矩形暗条、实现 Ep08 **跨章复用 Ep05–07 中文 `title`/`preview`/`menu` + 纯中文矢量兜底**、微调 `previewUi()` 避开 `07th Expansion` 字样、淡化 `TIPS` 空卡框。
5. **渲染并亲眼检查全套预览 PNG**（`read_file`）：Ep01/04/06/08 的 Title、Preview、GameMenu、ChapterEnd、Config、SaveLoad（含缩略图）、Prompt、Tips、Ep08 Fragments 4×2 —— **确保零英文残留、零重叠、零方形黑块、零切边露线稿！**
6. **版本升级与完整回归**：提升为 `versionCode 8 / 0.2.8-p28`（同包名同证书），跑通 `unittest`、`host.py`（还原 `P24-play.json`）、`media_host`、`storage_host`、`save_archive_host`、`ui_atlas_host`、`ui_atlas_all_host`、`ui_preview_host`、`return_title_host`、`force_hold_host`、Ep08 `&opening` JNI、`p25_bench.py` / 切景加速专项、`sample.py`、`verify_apk.py --check-only`。
7. **归档与交付**：生成 `reports/P28-signed.md`、`reports/P28-source-sha256.json`、更新 `STATUS.md`、写出 `HANDOFF-P2.8-...md`，并通过电脑 QQ（`HWND=0xC06AC`「我的手机」）将 P2.8 报告和 APK 一并发送并截图确认「已发送」。
