# P2.5 签后 APK 离线验收

`higu-debug.apk`，1,794,521 字节，SHA-256 `13b06eb777e9aa442c5bb139a167db2276c73ed728f680e695282c17a873f39f`。

ARM64 ELF LOAD 对齐字节数 `[16384, 16384, 16384, 16384]`，已核对 open、frame、renderFrame、close 动态导出。DEX 含主界面、JNI、章节注册表、目录适配、输入指纹和 UI 状态栈类。APK 入口白名单与 ZIP CRC 已通过。未安装，真机待测。

```text
package: name='org.higurashi.aplus.lab' versionCode='5' versionName='0.2.5-p25' platformBuildVersionName='15' platformBuildVersionCode='35' compileSdkVersion='35' compileSdkVersionCodename='15'
minSdkVersion:'26'
targetSdkVersion:'35'
application: label='寒蝉 A+ · 鬼隐测试' icon=''
launchable-activity: name='org.higurashi.aplus.lab.MainActivity'  label='' icon=''
native-code: 'arm64-v8a'
AndroidManifest.xml
resources.arsc
lib/arm64-v8a/libhigu.so
classes.dex
META-INF/HIGU-LAB.SF
META-INF/HIGU-LAB.RSA
META-INF/MANIFEST.MF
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
Signer #1 certificate SHA-256 digest: bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc
Signer #1 certificate SHA-1 digest: ee4592d4200b3c32e16dbdaf7139f08250dc0000
Signer #1 certificate MD5 digest: be0c70b1e226484f5ce49f54289ab8b5
Signer #1 key algorithm: RSA
Signer #1 key size (bits): 3072
Signer #1 public key SHA-256 digest: 0c9ead9c4a1dac95134c6bb8aa9578e2e21f5969791659d5b4841951812107bf
Signer #1 public key SHA-1 digest: a2a494f317540957a7599adb71b78cc9bb6fda50
Signer #1 public key MD5 digest: 80963729b3c6dc206f2164237be9b04e
Archive: D:\Galgame\寒蝉鸣泣之时\安卓移植版1\higu-runtime\build\p25\build-p0w6cqhx\higu-debug.apk
On disk: 1,794,521 bytes | Entries: 7 | Files: 7
Reported expanded bytes: 1,903,652
Compression methods:
             5  DEFLATED
             2  STORED
Top-level directories:
             3  (root)
             3  META-INF
             1  lib
Top extensions by expanded bytes:
     1,650,896  .so
       248,112  .dex
         2,176  .xml
         1,539  .rsa
           508  .sf
           381  .mf
            40  .arsc
Largest entries:
     1,650,896  'lib/arm64-v8a/libhigu.so'
       248,112  'classes.dex'
         2,176  'AndroidManifest.xml'
         1,539  'META-INF/HIGU-LAB.RSA'
           508  'META-INF/HIGU-LAB.SF'
           381  'META-INF/MANIFEST.MF'
            40  'resources.arsc'
ABIs: arm64-v8a
Native libraries (1): 'lib/arm64-v8a/libhigu.so'
Asset directories:
Engine hints:
  Unknown
v1-style metadata (signature not verified): 'META-INF/HIGU-LAB.SF', 'META-INF/HIGU-LAB.RSA'
[OK] No findings in the selected APK checks.
CRC check (reading all payloads):
[OK] All payload CRCs matched.
```
