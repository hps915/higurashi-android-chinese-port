"""Build the standalone A+ Android debug APK without Gradle."""
from __future__ import annotations
import hashlib
import os
import re
import shutil
import struct
import subprocess
import tempfile
from pathlib import Path
from typing import NoReturn
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

ROOT = Path(__file__).resolve().parents[1]
DOWNLOADS = ROOT / "local/android-tools/downloads"
BT = DOWNLOADS / "build-tools-35.0.1/extracted/android-15"
ANDROID_JAR = DOWNLOADS / "platform-35_r02/extracted/android-35/android.jar"
NDK_BIN = DOWNLOADS / "ndk-r28c/extracted/android-ndk-r28c/toolchains/llvm/prebuilt/windows-x86_64/bin"
BUILD = ROOT / "build/android"
KEY = ROOT / "local/android-tools/higu-aplus-debug.jks"
APK = BUILD / "higu-debug.apk"
REPORT = ROOT / "reports/P2-build-alt.md"


def fail(message: str) -> NoReturn:
    raise SystemExit(message)


def run(*args: object, capture: bool = False) -> str:
    command = [str(x) for x in args]
    result = subprocess.run(command, cwd=ROOT, check=False, text=True, encoding="utf-8",
                            errors="replace", capture_output=capture)
    if result.returncode:
        raise RuntimeError(f"command failed ({result.returncode}): {' '.join(command)}\n{result.stderr if capture else ''}")
    return result.stdout if capture else ""


def require_inputs() -> None:
    needed = [BT / "aapt2.exe", BT / "lib/d8.jar", BT / "lib/apksigner.jar",
              BT / "zipalign.exe", BT / "core-lambda-stubs.jar", ANDROID_JAR,
              NDK_BIN / "clang++.exe", ROOT / "android/AndroidManifest.xml",
              ROOT / "build/generated/profiles.h"]
    missing = [str(p) for p in needed if not p.is_file()]
    if missing:
        fail("missing local build input(s):\n" + "\n".join(missing))


def source_list() -> list[Path]:
    text = (ROOT / "runtime/mg/tests/CMakeLists.txt").read_text(encoding="utf-8")
    names = re.findall(r"\$\{SRC\}/([A-Za-z0-9_]+\.cpp)", text)
    if "log_stderr.cpp" not in names:
        fail("tests/CMakeLists.txt did not contain log_stderr.cpp")
    names = ["log_android.cpp" if n == "log_stderr.cpp" else n for n in names]
    paths = [ROOT / "android/jni/bridge.cpp"] + [ROOT / "runtime/mg/src" / n for n in names]
    missing = [str(p) for p in paths if not p.is_file()]
    if missing:
        fail("missing native source(s):\n" + "\n".join(missing))
    return paths


def elf_load_align(path: Path) -> list[int]:
    data = path.read_bytes()
    if data[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<H", data, 18)[0] != 183:
        fail("native output is not an AArch64 ELF")
    phoff = struct.unpack_from("<Q", data, 32)[0]
    entsize, count = struct.unpack_from("<HH", data, 54)
    values = [struct.unpack_from("<Q", data, phoff + i * entsize + 48)[0]
              for i in range(count) if struct.unpack_from("<I", data, phoff + i * entsize)[0] == 1]
    if not values or min(values) < 16384:
        fail(f"native PT_LOAD alignment is below 16 KiB: {values}")
    return values


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main() -> None:
    require_inputs()
    sources = source_list()
    BUILD.mkdir(parents=True, exist_ok=True)
    work = Path(tempfile.mkdtemp(prefix="android-build-", dir=BUILD))
    try:
        classes, dex = work / "classes", work / "dex"
        classes.mkdir(); dex.mkdir()
        java_dir = ROOT / "android/java/org/higurashi/aplus/lab"
        java_sources = sorted(java_dir.glob("*.java"))
        expected = {"Bridge.java", "DataProfile.java", "MainActivity.java", "TreeData.java"}
        if {p.name for p in java_sources} != expected:
            fail("Android Java set does not contain the four real source files")
        boot = os.pathsep.join([str(BT / "core-lambda-stubs.jar"), str(ANDROID_JAR)])
        run("javac", "-encoding", "UTF-8", "-source", "8", "-target", "8", "-bootclasspath", boot,
            "-d", classes, *java_sources)
        classes_jar = work / "classes.jar"
        with ZipFile(classes_jar, "w", ZIP_DEFLATED) as z:
            for path in sorted(classes.rglob("*.class")):
                z.write(path, path.relative_to(classes).as_posix())
        run("java", "-cp", BT / "lib/d8.jar", "com.android.tools.r8.D8", "--min-api", "26",
            "--lib", ANDROID_JAR, "--output", dex, classes_jar)
        base = work / "base.apk"
        run(BT / "aapt2.exe", "link", "-I", ANDROID_JAR, "--manifest",
            ROOT / "android/AndroidManifest.xml", "-o", base)
        native = work / "libhigu.so"
        run(NDK_BIN / "clang++.exe", "--target=aarch64-linux-android26", "-std=c++17", "-fPIC",
            "-shared", "-O2", "-fexceptions", "-frtti", "-static-libstdc++",
            "-Wl,-z,max-page-size=16384", "-Wl,--no-undefined", "-Wl,-soname,libhigu.so",
            "-Wl,--strip-all", "-Iruntime/mg/src", "-Ibuild/generated", *sources, "-llog", "-o", native)
        load_align = elf_load_align(native)
        with ZipFile(base, "a") as z:
            z.write(native, "lib/arm64-v8a/libhigu.so", ZIP_STORED)
            z.write(dex / "classes.dex", "classes.dex", ZIP_DEFLATED)
        aligned = work / "aligned.apk"
        run(BT / "zipalign.exe", "-P", "16", "4", base, aligned)
        if not KEY.exists():
            run("keytool", "-genkeypair", "-keystore", KEY, "-alias", "higu-aplus-debug",
                "-dname", "CN=Higu Aplus Local Debug", "-keyalg", "RSA", "-keysize", "3072",
                "-validity", "3650", "-storepass", "android", "-keypass", "android")
        signed = work / "signed.apk"
        run("java", "-jar", BT / "lib/apksigner.jar", "sign", "--ks", KEY,
            "--ks-key-alias", "higu-aplus-debug", "--ks-pass", "pass:android",
            "--key-pass", "pass:android", "--v2-signing-enabled", "true", "--v3-signing-enabled", "true",
            "--out", signed, aligned)
        alignment = run(BT / "zipalign.exe", "-c", "-P", "16", "-v", "4", signed, capture=True)
        signature = run("java", "-jar", BT / "lib/apksigner.jar", "verify", "--verbose", "--print-certs", signed, capture=True)
        badging = run(BT / "aapt2.exe", "dump", "badging", signed, capture=True)
        with ZipFile(signed) as z:
            if z.testzip() is not None:
                fail("signed APK CRC check failed")
            entries = z.namelist()
            allowed = {"AndroidManifest.xml", "resources.arsc", "classes.dex", "lib/arm64-v8a/libhigu.so"}
            allowed |= {n for n in entries if n.startswith("META-INF/")}
            extra = sorted(set(entries) - allowed)
            if extra:
                fail("unexpected APK entries: " + ", ".join(extra))
            dex_bytes = z.read("classes.dex")
            for name in (b"MainActivity;", b"Bridge;", b"TreeData;", b"DataProfile;"):
                if b"Lorg/higurashi/aplus/lab/" + name not in dex_bytes:
                    fail(f"DEX is missing {name.decode()}")
            native_bytes = z.read("lib/arm64-v8a/libhigu.so")
            for name in (b"open", b"frame", b"close"):
                if b"Java_org_higurashi_aplus_lab_Bridge_" + name + b"\0" not in native_bytes:
                    fail(f"JNI {name.decode()} export missing")
        if "Verified using v2 scheme (APK Signature Scheme v2): true" not in signature:
            fail("APK v2 verification failed")
        if "package: name='org.higurashi.aplus.lab' versionCode='1'" not in badging:
            fail("manifest package/version check failed")
        if "minSdkVersion:'26'" not in badging or "targetSdkVersion:'35'" not in badging:
            fail("manifest SDK check failed")
        if "launchable-activity: name='org.higurashi.aplus.lab.MainActivity'" not in badging:
            fail("launcher activity check failed")
        shutil.copyfile(signed, APK)
        cert = [line.strip() for line in signature.splitlines() if "certificate SHA-256" in line]
        report = ["# P2 A+ Android 调试版构建", "",
                  "构建命令：`python -I -B -X utf8 higu-runtime/tools/android_build.py`（工作区根目录执行）。", "",
                  "## 输入与工具", "",
                  "- 未下载或解压工具；使用 build-tools 35.0.1、platform 35 r02、NDK r28c 和 PATH 中 JDK 21。",
                  "- 使用真实 `android/java/**/*.java`，包含 `TreeData.java`；没有测试替身进入 APK。",
                  "- native 清单取自 `runtime/mg/tests/CMakeLists.txt`，用 `log_android.cpp` 替换 `log_stderr.cpp`。",
                  f"- 源文件数：{len(sources)}；目标 `aarch64-linux-android26`、C++17、静态 libc++、16 KiB linker page size。", "",
                  "## 产物与离线验收", "", f"- APK：`build/android/higu-debug.apk`，{APK.stat().st_size:,} 字节。",
                  f"- SHA-256：`{sha256(APK)}`。", f"- ELF PT_LOAD 对齐：`{load_align}`。",
                  "- zipalign `-P 16 -c -v 4`、ZIP CRC、入口白名单、DEX 类名和 JNI 符号检查通过。",
                  "- Manifest package/version/SDK/launcher 检查通过。",
                  "- apksigner v2/v3 验签通过；独立密钥 `local/android-tools/higu-aplus-debug.jks`，别名 `higu-aplus-debug`。",
                  *([f"- 证书 SHA-256：{cert[0]}"] if cert else []), "", "## 复现限制", "",
                  "- 只做离线编译、打包和静态验收；未连接设备、安装 APK 或运行实机回归。",
                  "- APK 依赖运行时通过 SAF 选择合法 `HigurashiEp01_Data` 目录，未把 PC 数据写入 APK。", "",
                  "```text", alignment.strip(), signature.strip(), "```", ""]
        REPORT.parent.mkdir(parents=True, exist_ok=True)
        REPORT.write_text("\n".join(report), encoding="utf-8", newline="\n")
        print(APK)
    finally:
        shutil.rmtree(work, ignore_errors=True)


if __name__ == "__main__":
    main()
