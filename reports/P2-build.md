# 鬼隐篇 0.2.0-p22 安装与复测

[第一章测试包](../build/sample/higu-debug.apk) · [签后检查](P2-signed.md) · [用例索引](P22-index.md)

`org.higurashi.aplus.lab`，versionCode 2，arm64-v8a，最低 API 26，目标 API 35。1,540,569 字节，SHA-256 `826c70d7b30ef6dff5db45e3b36bb74adb69a9d55c23b2f313c9b16353c2df5f`。调试证书 SHA-256 `bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc`，与 v1 主包相同。

## 安装与复测

- 已装 `build/sample` 的 v1 时直接覆盖安装，保留授权和应用数据。若签名冲突请停止，勿卸载或清数据。历史 `build/android` 的[备用包](P2-build-alt.md)使用另一把证书。回退目录保存了旧包，系统不一定允许直接降级。
- 首装时选择本机完整的 `HigurashiEp01_Data` 目录。仅支持本次核验的第一章 YCX 数据，含 `Managed/Assembly-CSharp.dll`、`tips.json` 和 `StreamingAssets`。DLL 仅校验哈希，包内无游戏数据。已授权且目录未变时无需再复制。
- 从头启动，确认片头能自然结束。再开一次，单击画面跳过。检查标题、遮罩和 `onik_000` 下一 PC 353 的约十秒四层运镜。首次尽量不点击，确认能自然结束。脚本禁用输入时应让动画自行走完。
- 在「第四日样片」检查打字、语音卡顿和立绘。单击补完文字或推进，双击打开菜单，上滑或下滑进入可滚动历史。按住三指强制快进，松到不足三指应停止。普通「快进已读」遇到未读停止。部分设备的三指截图可能与应用手势冲突。
- 右黑边够宽时放置菜单键，上方有足够黑边时用上方。没有合适黑边则隐藏，双击或系统返回仍可打开阅读菜单。检查多人物时切换主机、重制、原版风格，背景单独切换。对话框使用本机窗口皮肤，菜单按钮为 Android 绘制。
- 连续推进语音，再切后台、锁屏、回前台，检查是否串音。耳机断开或永久失焦后可在阅读菜单点「恢复声音」。影片切后台再回来应回到原进度附近。Activity 重建或进程被杀仍需从主界面读档。
- 正常开局和第四日样片各一个手动档。文字停稳且允许存档时可保存，需要确认覆盖。先试读旧档，勿用测试存档覆盖重要进度。重开后比对当前页、下一句和子脚本返回。
- 若仍卡住，在操作快进之前双击，记录菜单顶部脚本名、PC、等待类型、是否禁止输入、实际等待秒数，另附机型和系统版本。无需发剧情素材。

## 本机复现

在工作区根用 Git Bash 运行。主机准备见 [P1-host.md](P1-host.md)。本次样片使用 `tools/sample.py` 和 `local/sample-signing/` 下专用调试证书。`tools/android_build.py` 使用另一把密钥，报告已单独写到 `P2-build-alt.md`。

```bash
python -I -B -X utf8 higu-runtime/tools/host.py --data ../*：1*/Hig*_Data
python -I -B -X utf8 higu-runtime/tests/storage_host.py ../*：1*/Hig*_Data
python -I -B -X utf8 higu-runtime/tests/media_host.py --source higu-runtime/android/java/org/higurashi/aplus/lab/Bridge.java
python -I -B -X utf8 higu-runtime/tools/sample.py
python -I -B -X utf8 higu-runtime/tools/verify_apk.py
```

私有工具位置为 `local/android-tools/downloads/<标签>/extracted/<包根>`。已核对 Google 官方清单和压缩包摘要。用 JDK 21 编译 Java 8，AAPT2 链接清单，D8 生成 DEX，NDK 构建 arm64 单库。对齐后签名，重建会改变 ZIP 时间和签名字节。

| 标签与包根 | 官方下载 | SHA-256 |
|---|---|---|
| `ndk-r28c/extracted/android-ndk-r28c` | [NDK r28c](https://dl.google.com/android/repository/android-ndk-r28c-windows.zip) | `6bec98ac2354d8a919760889a1a41d020132e5e8cfa1b1fe51610a72c36a466b` |
| `platform-35_r02/extracted/android-35` | [API 35](https://dl.google.com/android/repository/platform-35_r02.zip) | `0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0` |
| `build-tools-35.0.1/extracted/android-15` | [Build Tools 35.0.1](https://dl.google.com/android/repository/build-tools_r35.0.1_windows.zip) | `79748cb4ab64b61fa678af21639985c7e394d874a4e31f082f4026d5c57e01a3` |

## 验证范围

[STATUS](../STATUS.md) 记录桌面模拟和 JNI 的具体验收范围。用户在 v1 上确认 OP 和对话可用，v2 尚未进行手机性能、音画、触控、SAF 授权和生命周期验收。
