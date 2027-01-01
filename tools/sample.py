"""Package the checked-in Java/JNI sources only. No data or test doubles enter the APK."""
from pathlib import Path
import os
import subprocess
import sys
import tempfile
from zipfile import ZipFile, ZIP_STORED, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
SDK = ROOT / 'local/android-tools/downloads'
BT = SDK/'build-tools-35.0.1/extracted/android-15'
ANDROID = SDK/'platform-35_r02/extracted/android-35/android.jar'
NDK = SDK/'ndk-r28c/extracted/android-ndk-r28c/toolchains/llvm/prebuilt/windows-x86_64/bin'
OUT = ROOT/'build/p216'
KEY = ROOT/'local/sample-signing/higu-lab.jks'
# Explicit production sources; keep in sync with the DEX checks in verify_apk.py.
JAVA_CLASSES = (
    'Bridge', 'ChapterRegistry', 'DataProfile', 'FrameControls', 'GameUiState', 'MainActivity',
    'SaveArchive', 'ScenePainter', 'TreeData', 'UiAtlas', 'UiAtlasData', 'VoiceEnvelope',
)


def run(*args, stdout=None):
    subprocess.run(args, cwd=ROOT, check=True, stdout=stdout)


def main():
    if not (ROOT/'build/generated/profiles.h').is_file():
        raise SystemExit('Run tools/host.py first')
    OUT.mkdir(exist_ok=True, parents=True)
    work = Path(tempfile.mkdtemp(dir=OUT, prefix='build-'))
    dest = work/'classes'
    dest.mkdir()
    dex = work/'dex'
    dex.mkdir()
    src = ROOT/'android/java/org/higurashi/aplus/lab'
    java = [src/f'{name}.java' for name in JAVA_CLASSES]
    run('javac','-encoding','UTF-8','-source','8','-target','8','-bootclasspath',
        os.pathsep.join(map(str,[BT/'core-lambda-stubs.jar',ANDROID])),'-d',dest,*java)
    with ZipFile(work/'classes.jar','w') as z:
        for f in sorted(dest.rglob('*.class')):
            z.write(f,f.relative_to(dest).as_posix())
    run('java','-cp',BT/'lib/d8.jar','com.android.tools.r8.D8','--min-api','26','--lib',ANDROID,
        '--output',dex,work/'classes.jar')
    res_dir = ROOT/'android/res'
    if not res_dir.is_dir():
        raise SystemExit('android/res missing; add chapter backgrounds and launcher icons before packaging')
    res_zip = work/'res.zip'
    run(BT/'aapt2.exe','compile','--dir','android/res','-o',res_zip.relative_to(ROOT))
    run(BT/'aapt2.exe','link','-I',ANDROID.relative_to(ROOT),'--manifest','android/AndroidManifest.xml',
        '-o',(work/'base.apk').relative_to(ROOT),res_zip.relative_to(ROOT))
    srcs='script memory util scene text assets json game commands save mgfile chapter_profile log_android'.split()
    lib = work/'libhigu.so'
    run(NDK/'clang++.exe','--target=aarch64-linux-android26','-std=c++17','-O3','-flto',
        '-ffunction-sections','-fdata-sections',
        '-fPIC','-shared','-fexceptions','-frtti','-static-libstdc++','-Wl,--gc-sections',
        '-Wl,-z,max-page-size=16384','-Wl,--no-undefined',
        '-Wl,-soname,libhigu.so','-Wl,--strip-all','-Iruntime/mg/src','-Ibuild/generated',
        'android/jni/bridge.cpp',*[f'runtime/mg/src/{name}.cpp' for name in srcs],'-llog','-o',lib.relative_to(ROOT))
    with ZipFile(work/'base.apk','a') as z:
        z.write(lib,'lib/arm64-v8a/libhigu.so',ZIP_STORED)
        z.write(dex/'classes.dex','classes.dex',ZIP_DEFLATED)
    run(BT/'zipalign.exe','-P','16','4',work/'base.apk',work/'aligned.apk')
    if not KEY.is_file():
        raise SystemExit('Original lab signing key missing; cannot make a compatible update')
    apk=work/'higu-debug.apk'
    run('java','-jar',BT/'lib/apksigner.jar','sign','--ks',KEY,'--ks-key-alias','higu-lab','--ks-pass','pass:android',
        '--key-pass','pass:android','--v2-signing-enabled','true','--v3-signing-enabled','true','--out',apk,work/'aligned.apk')
    report = work/'P216-signed.md'
    with report.open('wb') as stream:
        run(sys.executable,'-I','-B','-X','utf8',ROOT/'tools/verify_apk.py',
            '--apk',apk,'--check-only',stdout=stream)
    # Keep the signed candidate in its own build directory.
    target = OUT/'higu-debug.apk'
    tmp = work/'verified.apk'
    tmp.write_bytes(apk.read_bytes())
    tmp.replace(target)
    report.replace(ROOT/'reports/P216-signed.md')
    print(target)


if __name__ == '__main__':
    main()
