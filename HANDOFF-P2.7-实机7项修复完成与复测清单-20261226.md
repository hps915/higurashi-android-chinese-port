# 寒蝉 A+ 安卓运行时 P2.7 交接与实机复测文档

- **日期**：2026-12-26
- **产物**：[build/p27/higu-debug.apk](build/p27/higu-debug.apk)
- **大小**：`2,864,878` B（展开 `3,022,364` B）
- **APK SHA-256**：`59ceb795aae7cfba42ea038c680e3b47b8a1dca5c3978e269cefd2addcd0e6c7`
- **版本身份**：`org.higurashi.aplus.lab` · `versionCode 7` · `versionName 0.2.7-p27` · `arm64-v8a` · `minSdk 26 / targetSdk 35` · `label='寒蝉鸣泣之时'` · **0 权限**
- **签名证书 SHA-256**：`bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`（v2/v3 通过，与 P2.2–P2.6 完全一致，可直接覆盖升级）
- **源码指纹**：[reports/P27-source-sha256.json](reports/P27-source-sha256.json)（142 项，较 P2.6 改 18 项、增 1 项 `tests/ui_atlas_all_host.py`）
- **回退快照**：`build/rollback-p26-df1ed314/`（141 项 `bad=0`），另有 `rollback-p25`（123）、`rollback-p24`（114）、`rollback-p23`（95）及全部历史 APK（`sample`/`p23`/`p24`/`p25`/`p26`）校验均完整未动。
- **诚实边界**：本机无 `adb`、无 Android 设备/模拟器；全部测试与预览 PNG 均基于桌面主机/Java2D/模拟 SAF/桌面 JNI，**P2.7 尚未在真机安装验收**。

---

## 1. 7 项实机反馈根因与修复汇总

| 编号 | 问题 | 根因 | P2.7 修复 | 关键证据 |
| --- | --- | --- | --- | --- |
| Bug 1 | 全 8 章画面缩在中间偏右小框，`≡` 孤立在右侧大黑边 | `MainActivity.buildStage()` 将 `WindowInsets.Type.mandatorySystemGestures()` 叠进 `stageFrame` padding，在手势导航机上扣掉约 20% 高度并叠加挖孔偏移（实机图 `2000×894` 仅剩 `1271×715`，中心右偏 50 px） | 移除 `mandatorySystemGestures()` padding；新增 `ScenePainter.StageArea.layoutStage()`，仅在舞台实际碰撞挖孔时平移/缩放（20:9/21:9 上下贴边、居中误差 < 1 px）；`≡` 改为安全区内圆角半透明胶囊，16:10 自动缩放徽标不挤偏舞台 | `P24UiPreview.checkViewportMatrix()`（覆盖 2400×1080、2000×894、2520×1080、1920×1080、2048×1536、1920×1200） |
| Bug 2 | 选项未居中；Ep06 标题/预览双层叠加 | `choiceUi()` 将 `guiX=170`（+106.25 逻辑 px）加到了选项中心；`titleLayer()` 未识别 `*_menu`/`titlelogo*`/`sgtitle*` 导致重复叠打纯白标题；`previewUi()` 使用大黑框按钮压住 Logo | 选项严格以 `w * 0.5f` 居中；`titleLayer()` 识别 `titleArt` 含 `_menu` 及 `titlelogo*`/`sgtitle*`；`previewUi()` 改为精简底栏直接渲染 `ChapterPreview` 原版条形贴图 | `ep06-title.png`、`ep06-preview.png`、`choice-centered-20x9.png` |
| Bug 3 | 《祭囃篇》初次 OP 询问未汉化 | 实查 `CompiledUpdateScripts/&opening.mg`（对应 `Update/&opening.txt`），提示行已译为「开场动画包含剧透，要播放吗？」，仅两项选项保留英文 `Enable opening`/`Disable opening` | `android/jni/bridge.cpp` 仅针对 `chapter == 8 && file == "&opening"` 映射为 `启用播放`/`禁用播放`（对齐 Ep05–07 解题篇），不篡改用户原始游戏文件 | 桌面 JNI `PASS Ep08 &opening localized via JNI: choices=["启用播放","禁用播放"]` |
| Bug 4 | 《祭囃篇》碎片列表为纯文本竖列表 | `fragmentsUi()` 沿用了 `Style.EXTRAS` 行列表，未接入 `Ep08 TipsPrefab`（4096×4096 内联 RGBA32）中的碎片缩略图与状态叠图 | 改为 `Style.FRAGMENTS` 4×2（8 格/页，52 块共 7 页）卡片网格；提取并渲染 `k_1..k_52`（含 `na` 替图）、`fragment_complete`（已阅蓝框）、`fragment_fail`（原版碎裂玻璃）、`fragment_recoverable`（碎裂玻璃+蓝框），并配状态角标与无图集矢量裂纹回退 | `ep08-fragments-4x2.png`（实看原版碎裂玻璃清晰） |
| Bug 5 | 全 8 章按键/标题生硬像色块贴片 | 仅 Ep01 实现了硬编码偏移 `UiAtlasData`，Ep02–08 始终走 `UiAtlas.EMPTY` 回退；Ep01 标题/菜单切边重绘也遮蔽了原版美术 | 新增通用 Unity SerializedFile（`fmt=15/17`、Unity `5.2–2017.2`、内联 RGBA32）提取器，运行期通过 SAF 本地提取并缓存至 `ep02..08-ui-atlas-v1`（`UIA3`），保留 Ep01 `ep01-ui-atlas-v2`（`UIA2`）不变；**零版权资产进 APK**。原比例直绘 `TitleHigurashi`（出题篇居中胶囊 / 解题篇右下红渐变条）、`HigurashiMenu`、`ChapterPreview` 与 `TipsPrefab`；`heading()` 改为纯渐变条避免 Ep08 `SGMenu990000` 内置 `"MENU"` 穿字 | `ui_atlas_all_host.py`（Ep01–08 全部冷+暖验证通过）；`ep06-title.png`、`ep08-title.png`、Ep01 `title.png`/`game-menu.png` |
| Bug 6 | 存读档默认打开「读取」易误操作 | `MainActivity.openSlots()` 硬编码 `savingSlots = false` | 改为 `savingSlots = !fromTitle && last != null && last.optBoolean("canSave")`，游戏内可存时默认「保存」并加金色底线高亮当前页签；标题或禁存场景默认「读取」 | `saveload-default-save-thumb.png`、`ui_preview_host.py` |
| Bug 7 | 存档槽无缩略图 | 保存时未采集舞台画面，槽位左侧留空 | 确认保存时调用 `ScenePainter.drawSceneSnapshot()` 渲染纯舞台画面（不含存读档弹窗）生成 `256×144` JPEG（`save_XX.jpg`）原子写入同级目录，兼容无缩略图旧档；`SaveArchive.java` 扩展白名单支持可选 `save_01..30.{jpg|webp|png}`（魔数校验 + 512 KiB 上限，兼容旧纯 JSON 备份） | `save_archive_host.py`（81 项 PASS）、`saveload-default-save-thumb.png` |

---

## 2. 离线回归与签后验收（`build/p27-checks/release/`）

| 验证项 | 结果 | 日志 |
| --- | --- | --- |
| Python `unittest` | `Ran 47 tests OK` | `unittest.log` |
| `tools/host.py`（CTest / Controls / 六档 / 桌面 JNI） | PASS（`P24-play.json` 已无损还原，备份为 `P27-ep01-play.json`） | `host.log` |
| `tests/media_host.py` | `27 通过，0 失败，0 跳过；断言 196/196` | `media.log` |
| `tests/storage_host.py` | PASS（82 MG、Tips、SAF 异常保留旧数据） | `storage.log` |
| `tests/save_archive_host.py` | `81 checks PASS`（含 JPG/PNG/WebP 缩略图往返、魔数拦截、孤立缩略图忽略、纯 JSON 旧包兼容） | `save_archive.log` |
| `tests/ui_atlas_host.py`（Ep01 `UIA2`） | PASS | `ui_atlas_ep01.log` |
| `tests/ui_atlas_all_host.py`（Ep01–08） | 全部 8 章冷+暖提取通过；Ep08 `k_1..k_52` 与 `fragment_*` 齐备 | `ui_atlas_all.log` |
| `tests/ui_preview_host.py` | `1,676 assertions PASS`（16:9 / 20:9 / 4:3 + 6 比例视口矩阵） | `ui_preview.log` |
| `tests/return_title_host.py` | `466 checks, 436 native ticks PASS` | `return_title.log` |
| `tests/force_hold_host.py` | `134 checks, 0 failures PASS` | `force_hold.log` |
| Ep08 `&opening` 桌面 JNI | `PASS choices=["启用播放","禁用播放"]` | `integrity_and_ep08_op.log` |
| `tools/sample.py` + `tools/verify_apk.py` | 16 KiB 对齐、v2/v3、证书一致、23 条目白名单、12 个 DEX 类、4 个 JNI 导出、CRC 全过 | `sample.log`、`verify_apk.log`、`reports/P27-signed.md` |

---

## 3. 真机覆盖升级与复测清单

覆盖安装命令（**勿卸载、勿清应用数据**）：

```powershell
adb install -r "D:\Galgame\寒蝉鸣泣之时\安卓移植版1\higu-runtime\build\p27\higu-debug.apk"
```

真机重点复测项：
1. **视口与挖孔（Bug 1）**：任意章进入正文，确认 20:9 手机上下贴边无黑边、左右窄边对称严格居中，`≡` 收在右上黑边内且不遮挡挖孔。
2. **标题/预览/选项（Bug 2 & 5）**：分别打开《鬼隐篇》（出题篇胶囊按钮）、《罪灭篇》（`g1_01_menu` 无双层叠加 + 右下中文渐变条 + 精简红渐变预览按钮）、《祭囃篇》（原版英文标题条 + 无穿字标题栏），确认选项严格居中。
   - 注：Ep08 首次进入从 `sharedassets0.assets`（146 MB）冷提取约 24.6 MB UI 图集缓存，首次打开需数秒并建议预留至少 180 MiB 应用缓存空间；后续启动直接复用 `ep08-ui-atlas-v1` 暖缓存。
3. **《祭囃篇》OP 选项（Bug 3）**：新档进入祭囃篇，确认开场动画提示的两个选项显示为「启用播放」「禁用播放」。
4. **《祭囃篇》4×2 碎片卡（Bug 4）**：进入碎片列表，确认 4×2 卡片网格、缩略图、破损玻璃叠图（`破损` / `可修复`）、`已阅` 蓝框及翻页（7 页）与点击进出正常。
5. **存读档默认「保存」+ 缩略图（Bug 6 & 7）**：从游戏内菜单打开存读档确认默认选中「保存」（金色底线）；保存一个新槽位确认立即出现舞台缩略图且不含存读档界面；从标题打开确认仅显示「读取」；导出/导入存档 ZIP 确认缩略图随备份一起还原；旧无缩略图存档不崩溃。
6. **回归项**：`lip_active` 流畅度、三指跨场景持续加速、确认返回标题、声音与切立绘、启动页 8 章选择与不自动进游戏均应保持正常。
