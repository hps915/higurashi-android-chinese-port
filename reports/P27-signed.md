# P2.7 签后 APK 离线验收

`higu-debug.apk`，2,864,878 字节，SHA-256 `59ceb795aae7cfba42ea038c680e3b47b8a1dca5c3978e269cefd2addcd0e6c7`。

ARM64 ELF LOAD 对齐字节数 `[16384, 16384, 16384, 16384]`，已核对 open、frame、renderFrame、close 动态导出。DEX 含主界面、JNI、章节注册表、目录适配、输入指纹、存档导入导出和 UI 状态栈类。APK 入口白名单（含章节背景与图标资源）与 ZIP CRC 已通过。未安装，真机待测。

```text
package: name='org.higurashi.aplus.lab' versionCode='7' versionName='0.2.7-p27' platformBuildVersionName='15' platformBuildVersionCode='35' compileSdkVersion='35' compileSdkVersionCodename='15'
minSdkVersion:'26'
targetSdkVersion:'35'
application: label='寒蝉鸣泣之时' icon='res/mipmap-anydpi-v26/ic_launcher.xml'
launchable-activity: name='org.higurashi.aplus.lab.MainActivity'  label='' icon=''
native-code: 'arm64-v8a'
AndroidManifest.xml
res/drawable-nodpi-v4/bg_ep01.webp
res/drawable-nodpi-v4/bg_ep02.webp
res/drawable-nodpi-v4/bg_ep03.webp
res/drawable-nodpi-v4/bg_ep04.webp
res/drawable-nodpi-v4/bg_ep05.webp
res/drawable-nodpi-v4/bg_ep06.webp
res/drawable-nodpi-v4/bg_ep07.webp
res/drawable-nodpi-v4/bg_ep08.webp
res/mipmap-mdpi-v4/ic_launcher.png
res/mipmap-hdpi-v4/ic_launcher.png
res/mipmap-xhdpi-v4/ic_launcher.png
res/mipmap-xxhdpi-v4/ic_launcher.png
res/mipmap-xxxhdpi-v4/ic_launcher.png
res/mipmap-xxxhdpi-v4/ic_launcher_bg.png
res/mipmap-xxxhdpi-v4/ic_launcher_fg.png
res/mipmap-anydpi-v26/ic_launcher.xml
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
Archive: D:\Galgame\寒蝉鸣泣之时\安卓移植版1\higu-runtime\build\p27\build-at3aomzc\higu-debug.apk
On disk: 2,864,878 bytes | Entries: 23 | Files: 23
Reported expanded bytes: 3,022,364
Compression methods:
            17  STORED
             6  DEFLATED
Top-level directories:
            16  res
             3  (root)
             3  META-INF
             1  lib
Top extensions by expanded bytes:
     1,651,328  .so
       748,050  .webp
       324,240  .dex
       287,928  .png
         2,652  .xml
         2,304  .arsc
         2,225  .sf
         2,098  .mf
         1,539  .rsa
Largest entries:
     1,651,328  'lib/arm64-v8a/libhigu.so'
       324,240  'classes.dex'
       177,046  'res/mipmap-xxxhdpi-v4/ic_launcher_fg.png'
       165,996  'res/drawable-nodpi-v4/bg_ep01.webp'
       115,144  'res/drawable-nodpi-v4/bg_ep06.webp'
       114,182  'res/drawable-nodpi-v4/bg_ep08.webp'
       105,366  'res/drawable-nodpi-v4/bg_ep04.webp'
        77,194  'res/drawable-nodpi-v4/bg_ep07.webp'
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
