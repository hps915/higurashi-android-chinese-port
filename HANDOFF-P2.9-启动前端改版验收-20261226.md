# 寒蝉 A+ 安卓运行时 P2.9 启动前端改版工作报告与交接

**版本：** 0.2.9-p29（versionCode 9）  
**记录日期：** 2026-12-27  
**项目：** 寒蝉鸣泣之时 A+ Android runtime

## 1. 交付内容

| 项目 | 位置 |
| --- | --- |
| 最终签名 APK | `build/p29/higu-debug.apk` |
| 签名验收报告 | `reports/P29-signed.md` |
| 源码变更 | `android/java/org/higurashi/aplus/lab/MainActivity.java`、`android/res/drawable-nodpi/bg_ep01.webp` 至 `bg_ep08.webp`、Manifest 和构建/打包契约 |
| 用户提供的源背景 | `C:\Users\Administrator\Downloads\1.png` 至 `8.png`，原件保留 |
| QQ 发送记录截图 | `build/p28-checks/qq-p29-overlapfix-sent.png` |
| 测试与验签日志 | `build/p28-checks/p29-*` |

最终 APK SHA-256：`37f2b48399c510533dceca1c2b3eeb46ad159da564b93bf256e45ca4a7bba60a`  
文件大小：3,176,174 字节  
签名证书 SHA-256：`bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`

此包可以覆盖安装先前的 P2.7/P2.8，保留应用存档和用户已授权的章节数据目录。请勿卸载应用或清除应用数据。

## 2. 需求范围与保护边界

本轮工作针对启动后、进入游戏前的章节选择与启动壳。按用户要求，没有调整游戏运行阶段的界面、剧情、输入、存档或媒体逻辑。代码与 APK 的变更集中在 `MainActivity` 启动壳、八张静态启动背景和版本打包配置；没有改动 `ScenePainter`、Bridge/JNI 或 runtime C++。

游戏目录及用户存档没有修改。新图是用户提供、用于 APK 启动页的背景图，不包含 PC 游戏数据。

## 3. 启动页设计与最终细节

### 收起态

- 全屏显示当前章节背景。背景上叠加从左向右淡出的黑色渐变，底部用黑色渐变提高按钮与小字的对比度；画面中央和右侧仍能看到人物与场景。
- 左上章节入口使用一行文字及细下划线，去掉状态绿点和胶囊外框。
- 右上保留“导入存档｜导出存档｜诊断”三个已有动作，改成无独立按钮框的轻量文字。工具文字颜色加深到 `0xd9d0cbc3`，以改善浅色背景上的可读性。
- 左下采用“寒蝉鸣泣之时 · 篇章”小字、衬线章节标题、等宽字章节编号/数据目录/授权状态。主启动按钮使用暖白底，数据目录按钮使用轻描边。
- **最后一轮修正：左下信息和操作按钮作为同一组向上移动。** 按钮顶部位置由 `logicalH - 55` 改为 `logicalH - 105`，两个按钮均上移 50 个逻辑单位；按钮底边因此留在底部提示上方。篇章副标、竖线、章节名、状态行同步上移，避免只移动文字而按钮仍压住提示。
- 底部手势提示仍贴近安全区底部，颜色加深至 `0xffaaa49b`。它位于按钮下方，与按钮不再重叠。

### 章节抽屉

- 从左侧滑出，约占 38% 屏宽，覆盖可用高度；右侧保留当前背景可见区域。
- 单列列出 01–08，按“出题篇”和“解题篇”分组。不需要上下翻卡片即可看到全八章。
- 未授权项降低亮度并显示小锁，当前项以暗朱红细线和低透明度浅底标识。
- 点选章节后保存现有章节选择偏好、切换背景并收起抽屉。点抽屉右侧露出的区域或按返回也会收起。
- 章节授权、目录校验、开始游戏、导入/导出存档与诊断继续调用现有启动壳动作。

## 4. 八张章节背景

用户 Downloads 的 `1.png` 到 `8.png` 均为 1920×1080。按序映射 Ep01 到 Ep08，统一使用 Lanczos 缩放为 1280×720，并编码为 WebP，替换原有的 `bg_ep01.webp` 至 `bg_ep08.webp`。Android 仍通过既有章节资源名加载图片，章节间仍使用原有 260 ms 淡入淡出。

| 章节 | APK 资源 | 资源字节数 | SHA-256 |
| --- | --- | ---: | --- |
| Ep01 鬼隐篇 | `bg_ep01.webp` | 188,444 | `2a9dd81dccf59b86abf67f01569e16c067009c3a632f6dfcfda1f8becbcb2688` |
| Ep02 绵流篇 | `bg_ep02.webp` | 96,276 | `317184b6b1065aeb01cf4ef7a0072a756ff40ef861b10d9379e2262d312f88ec` |
| Ep03 祟杀篇 | `bg_ep03.webp` | 120,620 | `11ac82c21c857a86480cc4df537cdd902ff5500eafb1f2647707da3bf2f8be6d` |
| Ep04 暇溃篇 | `bg_ep04.webp` | 87,124 | `6446e1f474a00dbd22ab9d0b01df38fb80be9530c45f9ad6fa44a864bfe35db0` |
| Ep05 目明篇 | `bg_ep05.webp` | 83,042 | `9b6864e7c1dce1a2c8ccaa3a5883503ab1a4a36768271d42549121b21b13a53d` |
| Ep06 罪灭篇 | `bg_ep06.webp` | 146,414 | `9e64c32dc7174186ed951c8c7cc116159e11f1656325834de5cfa5c8ef759952` |
| Ep07 皆杀篇 | `bg_ep07.webp` | 142,120 | `a60948313d71751d0f66a77e811f57fc7b0db1d31b6667c5a70571d6c5594df2` |
| Ep08 祭囃篇 | `bg_ep08.webp` | 187,292 | `046aa1d4501f2f2c488e33deb769874cc759e122a0d5b65cf25b1830d4fe292d` |

八张 WebP 合计 1,051,332 字节，宽高均为 1280×720。

## 5. APK 身份与独立验收

- 包名：`org.higurashi.aplus.lab`
- 版本：`0.2.9-p29`，`versionCode 9`
- ABI：`arm64-v8a`
- SDK：`minSdk 26`、`targetSdk 35`
- 权限：0 项
- 签名：沿用原有 Higu Aplus Local Debug 证书；v2 和 v3 验签通过。
- 对齐：APK zipalign 与 ARM64 ELF LOAD 均为 16 KiB 对齐。
- APK 白名单为 23 个条目；全包 ZIP CRC、资源白名单、DEX 类核验和 JNI 导出核验通过。

详细 SDK 输出和 APK 条目清单见 [`reports/P29-signed.md`](reports/P29-signed.md)。

## 6. 回归结果与验证边界

已通过：

- Python 单元/契约测试：47 项全部通过（最近日志：`build/p28-checks/p29-small-fix-tests.log`）。
- CTest：12/12 通过；章节一宿主 JNI/音频检查通过（`build/p28-checks/p29-host.log`）。
- 既有 Java2D 游戏舞台预览：16:9、20:9、4:3 合计 1,670 项断言通过（`build/p28-checks/p29-ui-preview.log`）。
- P2.9 签名、v2/v3、16 KiB 对齐、资源白名单和 CRC 独立验收通过（`build/p28-checks/p29-overlap-fix-verify.log`、`reports/P29-signed.md`）。

本环境没有连接 Android 真机。1,670 项 UI 宿主断言属于现有游戏舞台预览回归，不是启动页在 Android 上的像素/手势实测。建议安装后快速复核：检查左下按钮与底部提示的间距；打开/关闭章节抽屉；点选章节观察右侧背景切换；在浅色背景上确认右上工具和底部提示清晰。

## 7. QQ 交付

用户要求交付的 APK 与本报告通过 QQ 发送到“我的手机”。两份文件显示“已发送”。最近发送状态截图：`build/p28-checks/qq-p29-overlapfix-sent.png`。
