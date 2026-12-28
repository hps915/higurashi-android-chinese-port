"""Check the final signed APK without installing it or consulting a device."""
import argparse
from hashlib import sha256
from pathlib import Path
import re
import struct
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

ROOT = Path(__file__).resolve().parents[1]
BT = ROOT / 'local/android-tools/downloads/build-tools-35.0.1/extracted/android-15'
DEFAULT_APK = ROOT / 'build/p213/higu-debug.apk'
REPORT = ROOT / 'reports/P213-signed.md'
CERT_SHA256 = 'bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc'
# Keep the expected project classes in sync with sample.py.
DEX_CLASSES = (
    'Bridge', 'ChapterRegistry', 'DataProfile', 'FrameControls', 'GameUiState', 'MainActivity',
    'SaveArchive', 'ScenePainter', 'TreeData', 'UiAtlas', 'UiAtlasData', 'VoiceEnvelope',
)
NATIVE_LIB = 'lib/arm64-v8a/libhigu.so'
# Exact compiled res/ entries emitted by aapt2 for android/res/.
REQUIRED_RES_ENTRIES = {
    *(f'res/drawable-nodpi-v4/bg_ep0{i}.webp' for i in range(1, 9)),
    'res/mipmap-mdpi-v4/ic_launcher.png',
    'res/mipmap-hdpi-v4/ic_launcher.png',
    'res/mipmap-xhdpi-v4/ic_launcher.png',
    'res/mipmap-xxhdpi-v4/ic_launcher.png',
    'res/mipmap-xxxhdpi-v4/ic_launcher.png',
    'res/mipmap-xxxhdpi-v4/ic_launcher_bg.png',
    'res/mipmap-xxxhdpi-v4/ic_launcher_fg.png',
    'res/mipmap-anydpi-v26/ic_launcher.xml',
}
REQUIRED_ENTRIES = {'AndroidManifest.xml', 'resources.arsc', 'classes.dex', NATIVE_LIB} | REQUIRED_RES_ENTRIES
SIGNATURE_ENTRIES = {'META-INF/HIGU-LAB.SF', 'META-INF/HIGU-LAB.RSA', 'META-INF/MANIFEST.MF'}


def run(*args):
    p = subprocess.run(args, capture_output=True, cwd=ROOT.parent)
    if p.returncode:
        raise RuntimeError((p.returncode, p.stdout.decode('utf8','replace'), p.stderr.decode('utf8','replace')))
    return p.stdout.decode('utf8','replace').replace('\r','').strip()


def verify_dex(dex):
    with TemporaryDirectory(dir=ROOT / 'build', prefix='p213-dex-') as work:
        path = Path(work) / 'classes.dex'
        path.write_bytes(dex)
        # The Windows SDK reader needs a relative input path for this workspace.
        dump = run(BT/'dexdump.exe', '-f', path.relative_to(ROOT.parent))
    classes = set(re.findall(r"^ +Class descriptor\s+: '([^']+)'$", dump, re.MULTILINE))
    prefix = 'Lorg/higurashi/aplus/lab/'
    expected = {f'{prefix}{name};' for name in DEX_CLASSES}
    assert expected <= classes, f'Missing production DEX classes: {sorted(expected - classes)}'
    for descriptor in classes - expected:
        match = re.fullmatch(prefix + r'([^$/;]+)\$[^/;]+;', descriptor)
        assert match and match[1] in DEX_CLASSES, 'Unexpected DEX class definition'


def verify_jni_exports(elf):
    # Android resolves JNI names from .dynsym. A name in .strtab, debug data,
    # or an undefined symbol of the same name cannot satisfy this contract.
    offset = struct.unpack_from('<Q', elf, 40)[0]
    size, count = struct.unpack_from('<HH', elf, 58)
    assert size == 64 and count and 64 <= offset <= len(elf) - size * count, 'ELF section table'
    sections = list(struct.iter_unpack('<IIQQQQIIQQ', elf[offset:offset + size * count]))
    exports = set()
    for _, kind, _, _, start, length, link, _, _, entry_size in sections:
        if kind != 11:  # SHT_DYNSYM
            continue
        assert entry_size == 24 and length % entry_size == 0 and start + length <= len(elf), 'ELF dynamic symbols'
        assert link < count and sections[link][1] == 3, 'ELF dynamic string table'
        string_start, string_size = sections[link][4:6]
        assert string_start + string_size <= len(elf), 'ELF dynamic string table bounds'
        strings = elf[string_start:string_start + string_size]
        for name, info, other, section, _, _ in struct.iter_unpack('<IBBHQQ', elf[start:start + length]):
            # Defined exported function with default/protected visibility in executable code.
            if (info & 15) != 2 or (info >> 4) not in (1, 2) or (other & 3) not in (0, 3):
                continue
            if not 0 < section < count or not (sections[section][2] & 4):
                continue
            end = strings.find(b'\0', name)
            if end != -1:
                exports.add(strings[name:end])
    for name in ('open', 'frame', 'renderFrame', 'close'):
        assert b'Java_org_higurashi_aplus_lab_Bridge_' + name.encode('ascii') in exports, f'Missing JNI export: {name}'


def verify(apk, checker):
    sig = run('java','-jar',BT/'lib/apksigner.jar','verify','--verbose','--print-certs',apk)
    signature_lines = sig.splitlines()
    for scheme in (2, 3):
        assert f'Verified using v{scheme} scheme (APK Signature Scheme v{scheme}): true' in signature_lines, scheme
    assert 'Number of signers: 1' in signature_lines
    assert f'Signer #1 certificate SHA-256 digest: {CERT_SHA256}' in signature_lines
    alignment = run(BT/'zipalign.exe','-c','-P','16','-v','4',apk)
    manifest = run(BT/'aapt2.exe','dump','badging',apk)
    manifest_lines = manifest.splitlines()
    assert manifest.startswith("package: name='org.higurashi.aplus.lab' versionCode='13' versionName='0.2.13-p213'")
    assert any(line.startswith("application: label='寒蝉鸣泣之时' icon='") and not line.endswith("icon=''")
               for line in manifest_lines), 'Unexpected application label or icon'
    assert "minSdkVersion:'26'" in manifest_lines and "targetSdkVersion:'35'" in manifest_lines
    assert 'application-debuggable' in manifest_lines and "native-code: 'arm64-v8a'" in manifest_lines
    assert "launchable-activity: name='org.higurashi.aplus.lab.MainActivity'" in manifest
    assert not any(line.startswith(('uses-permission', 'implied-permission')) for line in manifest_lines), 'Unexpected permission'
    with ZipFile(apk) as z:
        entries = z.namelist()
        assert len(entries) == len(set(entries)), 'Duplicate APK entry'
        required = REQUIRED_ENTRIES | SIGNATURE_ENTRIES
        assert set(entries) == required, f'APK entries differ from the whitelist: {sorted(set(entries) ^ required)}'
        assert all(entry.compress_type in (ZIP_STORED, ZIP_DEFLATED) for entry in z.infolist())
        assert z.getinfo(NATIVE_LIB).compress_type == ZIP_STORED
        assert z.testzip() is None
        verify_dex(z.read('classes.dex'))
        elf = z.read(NATIVE_LIB)
    layout = run(sys.executable,'-I','-B','-X','utf8',checker,'--apk',apk,'--strict','--page-size-16k','--crc')
    assert elf[:6] == b'\x7fELF\x02\x01' and struct.unpack_from('<H',elf,18)[0] == 183
    ph = struct.unpack_from('<Q',elf,32)[0]
    size, n = struct.unpack_from('<HH',elf,54)
    loads = [struct.unpack_from('<Q',elf,p+48)[0] for p in range(ph,ph+size*n,size) if struct.unpack_from('<I',elf,p)[0] == 1]
    assert loads and all(a >= 16384 for a in loads)
    verify_jni_exports(elf)
    details = ['# P2.13 签后 APK 离线验收', '', f'`{apk.name}`，{apk.stat().st_size:,} 字节，SHA-256 `{sha256(apk.read_bytes()).hexdigest()}`。',
               '', f'ARM64 ELF LOAD 对齐字节数 `{loads}`，已核对 open、frame、renderFrame、close 动态导出。DEX 含主界面、JNI、章节注册表、目录适配、输入指纹、存档导入导出和 UI 状态栈类。APK 入口白名单（含章节背景与图标资源）与 ZIP CRC 已通过。未安装，真机待测。', '', '```text',
               *[s for s in manifest.splitlines() if s.startswith(('package:', 'minSdkVersion:', 'targetSdkVersion:', 'launchable-activity:', 'native-code:', 'application:'))],
               *entries, alignment.splitlines()[-1], sig,
               *[f'Archive: {apk.name}' if line.startswith('Archive: ') else line for line in layout.splitlines()],
               '```', '']
    return '\n'.join(details)


if __name__ == '__main__':
    if not __debug__:
        raise SystemExit('Do not use -O')
    ap = argparse.ArgumentParser()
    ap.add_argument('--apk',type=Path,default=DEFAULT_APK)
    ap.add_argument('--checker',type=Path,default=Path.home()/'.agents/skills/galgame-android-port/scripts/check_apk_layout.py')
    ap.add_argument('--check-only', action='store_true', help='print the report without writing it')
    a = ap.parse_args()
    report = verify(a.apk.resolve(), a.checker.resolve())
    if not a.check_only:
        REPORT.write_text(report, encoding='utf8')
    print(report, end='')
