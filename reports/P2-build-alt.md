# P2 A+ Android 调试版构建

构建命令：`python -I -B -X utf8 higu-runtime/tools/android_build.py`（工作区根目录执行）。

## 输入与工具

- 未下载或解压工具；使用 build-tools 35.0.1、platform 35 r02、NDK r28c 和 PATH 中 JDK 21。
- 使用真实 `android/java/**/*.java`，包含 `TreeData.java`；没有测试替身进入 APK。
- native 清单取自 `runtime/mg/tests/CMakeLists.txt`，用 `log_android.cpp` 替换 `log_stderr.cpp`。
- 源文件数：13；目标 `aarch64-linux-android26`、C++17、静态 libc++、16 KiB linker page size。

## 产物与离线验收

- APK：`build/android/higu-debug.apk`，1,487,321 字节。
- SHA-256：`94aa593c46ad335c1ec14aa48d1d38d48b7392c40a7e48b7b3f2fe4ee1de64e3`。
- ELF PT_LOAD 对齐：`[16384, 16384, 16384, 16384]`。
- zipalign `-P 16 -c -v 4`、ZIP CRC、入口白名单、DEX 类名和 JNI 符号检查通过。
- Manifest package/version/SDK/launcher 检查通过。
- apksigner v2/v3 验签通过；独立密钥 `local/android-tools/higu-aplus-debug.jks`，别名 `higu-aplus-debug`。
- 证书 SHA-256：Signer #1 certificate SHA-256 digest: 233f7096a16e4f1e4b9b887caee6e9e7d3a81b9c3cd19e1db603e106b6ccc80e

## 复现限制

- 只做离线编译、打包和静态验收；未连接设备、安装 APK 或运行实机回归。
- APK 依赖运行时通过 SAF 选择合法 `HigurashiEp01_Data` 目录，未把 PC 数据写入 APK。

```text
Verifying alignment of D:\Galgame\��������֮ʱ\��׿��ֲ��1\higu-runtime\build\android\android-build-zzv1d84t\signed.apk (4)...
      49 AndroidManifest.xml (OK - compressed)
     948 resources.arsc (OK)
   16384 lib/arm64-v8a/libhigu.so (OK)
 1447881 classes.dex (OK - compressed)
 1477087 META-INF/HIGU-APL.SF (OK - compressed)
 1477494 META-INF/HIGU-APL.RSA (OK - compressed)
 1478994 META-INF/MANIFEST.MF (OK - compressed)
Verification succesful
Verifies
Verified using v1 scheme (JAR signing): false
Verified using v2 scheme (APK Signature Scheme v2): true
Verified using v3 scheme (APK Signature Scheme v3): true
Verified using v3.1 scheme (APK Signature Scheme v3.1): false
Verified using v4 scheme (APK Signature Scheme v4): false
Verified for SourceStamp: false
Number of signers: 1
Signer #1 certificate DN: CN=Higu Aplus Local Debug
Signer #1 certificate SHA-256 digest: 233f7096a16e4f1e4b9b887caee6e9e7d3a81b9c3cd19e1db603e106b6ccc80e
Signer #1 certificate SHA-1 digest: ae04a05a2a10b7e545e527703c655f2d95507bc6
Signer #1 certificate MD5 digest: bacf98447f5431e8f18b848cd458952a
Signer #1 key algorithm: RSA
Signer #1 key size (bits): 3072
Signer #1 public key SHA-256 digest: 615ea0420216c99f3326bd88f108dd2244a8d875603b951c81dc34e4f3f2a482
Signer #1 public key SHA-1 digest: a07c9faaad07a49703914296c365c484e11a50eb
Signer #1 public key MD5 digest: 42f8457e3150937bd4f4570e7eb7ce6b
```
