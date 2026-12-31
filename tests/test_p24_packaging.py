"""P2.15 packaging contract: identity, output isolation and whitelist gates, exercised without building."""
import contextlib
import importlib.util
import io
from pathlib import Path
import re
import struct
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import warnings
from xml.etree import ElementTree
from zipfile import ZIP_DEFLATED, ZipFile

ROOT = Path(__file__).resolve().parents[1]
ANDROID = '{http://schemas.android.com/apk/res/android}'
PACKAGE = 'org.higurashi.aplus.lab'
VERSION_CODE = '15'
VERSION_NAME = '0.2.15-p215'
APP_LABEL = '寒蝉鸣泣之时'
APP_ICON = '@mipmap/ic_launcher'
# Public digest of the original lab certificate (reports/P23-signed.md); not key material.
CERT_SHA256 = 'bc5f39298e023e2e7b8ab9ab65cfbfbbc1b1ea848b6e35e3590d7a4ff0570edc'
CHAPTER1_DLL = '39ff63420d53a7f494659e9787de1ff8f53d4c5ede1ceb002125b31a810c64be'
CHAPTER1_DATA_ID = '334a56418617e4da9ebbe2306c8d6ef4df784a737e8ff79c747be4b36a91d188'
# Sources in the production package that are deliberately not compiled into the APK (STATUS.md).
NON_INPUT_SOURCES = {'PcmEnvelope'}
DEX_PREFIX = 'Lorg/higurashi/aplus/lab/'
# Detect past APK routes through P2.11, not prose version labels.
HISTORICAL_APK_ROUTE = re.compile(r'(?<![A-Za-z0-9.])[pP]2(?:[3-9]|1[01])(?![0-9])')
P23_TOKEN = re.compile(r'(?<![A-Za-z0-9.])[pP]23(?![0-9])')


def load(name):
    spec = importlib.util.spec_from_file_location(f'higu_{name}', ROOT / f'tools/{name}.py')
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


sample = load('sample')
verify_apk = load('verify_apk')
verify_play = load('verify_play')


def manifest_root():
    return ElementTree.parse(ROOT / 'android/AndroidManifest.xml').getroot()


def tool_text(name):
    return (ROOT / f'tools/{name}.py').read_text(encoding='utf-8')


def tool_names(call):
    return [Path(arg).name for arg in call]


JNI_METHODS = (b'open', b'frame', b'renderFrame', b'close')


def fake_elf(align=16384, exports=JNI_METHODS, machine=183, *, symbol_override=None):
    """Minimal ELF64 LOAD, executable text, dynamic strings and dynamic symbols."""
    ident = b'\x7fELF\x02\x01\x01' + bytes(9)
    text_offset = 64 + 56
    code = bytes(4)  # Fixture only. The ELF is never loaded.
    strings = bytearray(b'\0')
    dynsym = bytearray(24)
    for name in exports:
        info, visibility, section = (0x12, 0, 1)
        if symbol_override is not None and name == symbol_override[0]:
            info, visibility, section = symbol_override[1:]
        dynsym.extend(struct.pack('<IBBHQQ', len(strings), info, visibility, section, text_offset, len(code)))
        strings.extend(b'Java_org_higurashi_aplus_lab_Bridge_' + name + b'\0')
    str_offset = text_offset + len(code)
    sym_offset = str_offset + len(strings)
    sh_offset = sym_offset + len(dynsym)
    shdr = '<IIQQQQIIQQ'
    sections = bytes(64) + b''.join((
        struct.pack(shdr, 0, 1, 6, text_offset, text_offset, len(code), 0, 0, 4, 0),
        struct.pack(shdr, 0, 3, 2, str_offset, str_offset, len(strings), 0, 0, 1, 0),
        struct.pack(shdr, 0, 11, 2, sym_offset, sym_offset, len(dynsym), 2, 1, 8, 24),
    ))
    ehdr = ident + struct.pack('<HHIQQQIHHHHHH', 3, machine, 1, 0, 64, sh_offset, 0, 64, 56, 1, 64, 4, 0)
    phdr = struct.pack('<IIQQQQQQ', 1, 5, 0, 0, 0, sh_offset, sh_offset, align)
    return ehdr + phdr + code + strings + dynsym + sections


class ManifestIdentityTests(unittest.TestCase):
    def test_p215_identity_keeps_package_sdk_and_adds_no_permission(self):
        root = manifest_root()
        self.assertEqual(root.get('package'), PACKAGE)
        self.assertEqual(root.get(ANDROID + 'versionCode'), VERSION_CODE)
        self.assertEqual(root.get(ANDROID + 'versionName'), VERSION_NAME)
        sdk = root.find('uses-sdk')
        self.assertEqual((sdk.get(ANDROID + 'minSdkVersion'), sdk.get(ANDROID + 'targetSdkVersion')), ('26', '35'))
        app = root.find('application')
        self.assertEqual(app.get(ANDROID + 'label'), APP_LABEL)
        self.assertEqual(app.get(ANDROID + 'icon'), APP_ICON)
        self.assertEqual(app.get(ANDROID + 'debuggable'), 'true')
        self.assertEqual(app.get(ANDROID + 'allowBackup'), 'false')
        self.assertEqual([tag.tag for tag in root.iter() if 'permission' in tag.tag], [])
        activity = app.findall('activity')
        self.assertEqual([(a.get(ANDROID + 'name'), a.get(ANDROID + 'exported')) for a in activity],
                         [('.MainActivity', 'true')])
        self.assertEqual([e.get(ANDROID + 'name') for e in root.iter('action')], ['android.intent.action.MAIN'])


class OutputRoutingTests(unittest.TestCase):
    def test_sample_publishes_only_p215_artifacts(self):
        self.assertEqual(sample.OUT, ROOT / 'build/p215')
        text = tool_text('sample')
        self.assertRegex(text, r"work\s*/\s*'P215-signed\.md'")
        self.assertRegex(text, r"ROOT\s*/\s*'reports/P215-signed\.md'")
        self.assertEqual(sample.KEY, ROOT / 'local/sample-signing/higu-lab.jks')  # path only; never opened here
        self.assertIn('ChapterRegistry', sample.JAVA_CLASSES)
        self.assertIn('SaveArchive', sample.JAVA_CLASSES)
        self.assertIn('chapter_profile', text)
        self.assertIn("'compile'", text)
        self.assertNotRegex(text, HISTORICAL_APK_ROUTE)

    def test_verify_apk_defaults_to_p215_with_the_original_certificate(self):
        self.assertEqual(verify_apk.DEFAULT_APK, ROOT / 'build/p215/higu-debug.apk')
        self.assertEqual(verify_apk.REPORT, ROOT / 'reports/P215-signed.md')
        self.assertEqual(verify_apk.CERT_SHA256, CERT_SHA256)
        self.assertNotRegex(tool_text('verify_apk'), HISTORICAL_APK_ROUTE)

    def test_verify_play_reports_p24_with_the_same_data_identity(self):
        self.assertEqual(verify_play.REPORT, ROOT / 'reports/P24-play.json')
        self.assertEqual((verify_play.DLL, verify_play.DATA_ID), (CHAPTER1_DLL, CHAPTER1_DATA_ID))
        self.assertEqual(verify_play.PROFILE, ROOT / 'android/java/org/higurashi/aplus/lab/DataProfile.java')
        text = tool_text('verify_play')
        self.assertIn("mkdtemp(prefix='P2.4 真实数据 ', dir=ROOT / 'local')", text)
        self.assertIsNone(P23_TOKEN.search(text))


class WhitelistSyncTests(unittest.TestCase):
    def test_production_sources_match_both_whitelists(self):
        sources = {p.stem for p in (ROOT / 'android/java/org/higurashi/aplus/lab').glob('*.java')}
        classes = {'Bridge', 'ChapterRegistry', 'DataProfile', 'FrameControls', 'GameUiState', 'MainActivity',
                   'SaveArchive', 'ScenePainter', 'TreeData', 'UiAtlas', 'UiAtlasData', 'VoiceEnvelope'}
        self.assertEqual(len(sample.JAVA_CLASSES), len(classes))
        self.assertEqual(set(sample.JAVA_CLASSES), classes)
        self.assertEqual(sources - NON_INPUT_SOURCES, classes)
        self.assertEqual(tuple(verify_apk.DEX_CLASSES), tuple(sample.JAVA_CLASSES))
        res_entries = {
            *(f'res/drawable-nodpi-v4/bg_ep{i:02}.webp' for i in range(1, 9)),
            *(f'res/mipmap-{dpi}-v4/ic_launcher.png' for dpi in ('mdpi', 'hdpi', 'xhdpi', 'xxhdpi', 'xxxhdpi')),
            'res/mipmap-anydpi-v26/ic_launcher.xml',
            'res/mipmap-xxxhdpi-v4/ic_launcher_bg.png',
            'res/mipmap-xxxhdpi-v4/ic_launcher_fg.png',
        }
        self.assertEqual(verify_apk.REQUIRED_RES_ENTRIES, res_entries)
        self.assertEqual(verify_apk.REQUIRED_ENTRIES,
                         {'AndroidManifest.xml', 'resources.arsc', 'classes.dex', 'lib/arm64-v8a/libhigu.so'}
                         | res_entries)
        self.assertEqual(verify_apk.SIGNATURE_ENTRIES,
                         {'META-INF/HIGU-LAB.SF', 'META-INF/HIGU-LAB.RSA', 'META-INF/MANIFEST.MF'})


class VerifyApkBehaviourTests(unittest.TestCase):
    """Drive verify_apk.verify with canned SDK output and a synthetic APK; no SDK tool runs."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix='higu-p24-verify-')
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        (self.root / 'build').mkdir()
        (self.root / 'reports').mkdir()
        self.calls = []
        self.badging_lines = self.badging()
        self.signature = [
            'Verifies',
            'Verified using v1 scheme (JAR signing): false',
            'Verified using v2 scheme (APK Signature Scheme v2): true',
            'Verified using v3 scheme (APK Signature Scheme v3): true',
            'Number of signers: 1',
            f'Signer #1 certificate SHA-256 digest: {CERT_SHA256}',
        ]
        self.dump = self.dex_dump(verify_apk.DEX_CLASSES)
        patcher = mock.patch.multiple(verify_apk, ROOT=self.root, BT=self.root / 'bt', run=self.fake_run)
        patcher.start()
        self.addCleanup(patcher.stop)
        self.apk = self.root / 'higu-debug.apk'
        self.write_apk(self.apk)

    def badging(self, version_code=None, version_name=None, package=None):
        """aapt2 badging lines as aapt2 renders them from the checked-in manifest."""
        root = manifest_root()
        package = package or root.get('package')
        version_code = version_code or root.get(ANDROID + 'versionCode')
        version_name = version_name or root.get(ANDROID + 'versionName')
        return [
            f"package: name='{package}' versionCode='{version_code}' versionName='{version_name}'"
            " platformBuildVersionName='15' platformBuildVersionCode='35'",
            "minSdkVersion:'26'",
            "targetSdkVersion:'35'",
            f"application: label='{APP_LABEL}' icon='res/mipmap-anydpi-v26/ic_launcher.xml'",
            'application-debuggable',
            "launchable-activity: name='org.higurashi.aplus.lab.MainActivity'  label='' icon=''",
            "native-code: 'arm64-v8a'",
        ]

    @staticmethod
    def dex_dump(names):
        return ''.join(f"Class #{i}            -\n  Class descriptor  : '{DEX_PREFIX}{name};'\n"
                       for i, name in enumerate(names))

    def fake_run(self, *args):
        self.calls.append(args)
        names = tool_names(args)
        if 'apksigner.jar' in names:
            return '\n'.join(self.signature)
        if 'zipalign.exe' in names:
            return 'Verifying alignment\nVerification successful'
        if 'aapt2.exe' in names:
            return '\n'.join(self.badging_lines)
        if 'dexdump.exe' in names:
            return self.dump
        if 'check_apk_layout.py' in names:
            return f'Archive: {args[-4]}\npage-size-16k ok, crc ok'
        self.fail(f'unexpected external command: {args[:3]}')

    def write_apk(self, path, extra=(), without=(), native=None, compression=None):
        entries = {name: b'res' for name in verify_apk.REQUIRED_RES_ENTRIES}
        entries.update({'AndroidManifest.xml': b'manifest', 'resources.arsc': b'arsc', 'classes.dex': b'dex',
                        verify_apk.NATIVE_LIB: fake_elf() if native is None else native})
        entries.update({name: b'signature' for name in verify_apk.SIGNATURE_ENTRIES})
        entries.update({name: b'unexpected' for name in extra})
        path.parent.mkdir(parents=True, exist_ok=True)
        with ZipFile(path, 'w', **({'compression': compression} if compression else {})) as z:
            for name, data in entries.items():
                if name not in without:
                    z.writestr(name, data)

    def verify(self, apk=None):
        return verify_apk.verify((apk or self.apk).resolve(), self.root / 'check_apk_layout.py')

    def test_p215_apk_passes_every_gate_and_renders_the_p215_report(self):
        report = self.verify()
        self.assertTrue(report.startswith('# P2.15 签后 APK 离线验收\n'), report[:80])
        self.assertIn(f"versionCode='{VERSION_CODE}' versionName='{VERSION_NAME}'", report)
        self.assertIn('`higu-debug.apk`，', report)
        self.assertIn('\nArchive: higu-debug.apk\n', report)
        self.assertNotIn(str(self.apk.resolve()), report)
        self.assertIn('ARM64 ELF LOAD 对齐字节数 `[16384]`', report)
        for name in sorted(verify_apk.REQUIRED_ENTRIES | verify_apk.SIGNATURE_ENTRIES):
            self.assertIn('\n' + name + '\n', report)
        align = [c for c in self.calls if 'zipalign.exe' in tool_names(c)]
        self.assertEqual(len(align), 1)
        self.assertEqual(align[0][1:], ('-c', '-P', '16', '-v', '4', self.apk.resolve()))
        checker = [c for c in self.calls if 'check_apk_layout.py' in tool_names(c)]
        self.assertEqual(len(checker), 1)
        self.assertEqual(checker[0][-3:], ('--strict', '--page-size-16k', '--crc'))

    def test_prior_and_other_identities_are_rejected(self):
        for kwargs in ({'version_code': '3', 'version_name': '0.2.3-p23'},
                       {'version_code': '4', 'version_name': '0.2.4-p24'},
                       {'version_code': '5', 'version_name': '0.2.5-p25'},
                       {'version_code': '6', 'version_name': '0.2.6-p26'}, {'version_code': '6'},
                       {'version_code': '7', 'version_name': '0.2.7-p27'},
                       {'version_code': '8', 'version_name': '0.2.8-p28'},
                       {'version_code': '9', 'version_name': '0.2.9-p29'}, {'version_code': '9'},
                       {'version_code': '10', 'version_name': '0.2.10-p210'},
                       {'version_code': '11', 'version_name': '0.2.11-p211'}, {'version_code': '11'},
                       {'version_code': '12', 'version_name': '0.2.12-p212'}, {'version_code': '12'},
                       {'version_code': '13', 'version_name': '0.2.13-p213'}, {'version_code': '13'},
                       {'version_name': '0.2.13-p213'}, {'version_name': '0.2.11-p211'}, {'version_name': '0.2.9-p29'},
                       {'package': PACKAGE + '.other'}):
            with self.subTest(**kwargs):
                self.badging_lines = self.badging(**kwargs)
                with self.assertRaises(AssertionError):
                    self.verify()

    def test_sdk_debug_and_launcher_gates_still_apply(self):
        original = self.badging()
        for index, replacement in ((1, "minSdkVersion:'24'"), (2, "targetSdkVersion:'34'"),
                                   (3, "application: label='旧标题' icon='res/mipmap-anydpi-v26/ic_launcher.xml'"),
                                   (3, f"application: label='{APP_LABEL}' icon=''"),
                                   (4, ''),
                                   (5, "launchable-activity: name='org.higurashi.aplus.lab.Other'  label='' icon=''"),
                                   (6, "native-code: 'armeabi-v7a'")):
            with self.subTest(line=index):
                lines = list(original)
                lines[index] = replacement
                self.badging_lines = lines
                with self.assertRaises(AssertionError):
                    self.verify()

    def test_any_permission_line_is_rejected(self):
        for line in ("uses-permission: name='android.permission.INTERNET'",
                     "implied-permission: name='android.permission.READ_EXTERNAL_STORAGE'"):
            with self.subTest(line=line):
                self.badging_lines = self.badging()
                self.badging_lines.insert(1, line)
                with self.assertRaisesRegex(AssertionError, 'Unexpected permission'):
                    self.verify()

    def test_signature_gates(self):
        good = list(self.signature)
        for index, line in ((2, 'Verified using v2 scheme (APK Signature Scheme v2): false'),
                            (3, 'Verified using v3 scheme (APK Signature Scheme v3): false'),
                            (4, 'Number of signers: 2'),
                            (5, 'Signer #1 certificate SHA-256 digest: ' + '0' * 64)):
            with self.subTest(line=line):
                self.signature = good[:index] + [line] + good[index + 1:]
                with self.assertRaises(AssertionError):
                    self.verify()

    def test_entry_whitelist(self):
        other = self.root / 'extra' / 'higu-debug.apk'
        for entry in ('assets/extra.txt', 'assets/ui.png', 'assets/StreamingAssets/Update/init.mg'):
            with self.subTest(entry=entry):
                self.write_apk(other, extra=(entry,))
                with self.assertRaisesRegex(AssertionError, 'APK entries differ from the whitelist'):
                    self.verify(other)
        other = self.root / 'missing' / 'higu-debug.apk'
        self.write_apk(other, without=('resources.arsc',))
        with self.assertRaisesRegex(AssertionError, 'APK entries differ from the whitelist'):
            self.verify(other)
        other = self.root / 'deflated' / 'higu-debug.apk'
        self.write_apk(other, compression=ZIP_DEFLATED)
        with self.assertRaises(AssertionError):
            self.verify(other)

    def test_duplicate_entry_and_corrupt_crc_are_rejected(self):
        other = self.root / 'dup' / 'higu-debug.apk'
        other.parent.mkdir()
        with warnings.catch_warnings():
            warnings.simplefilter('ignore', UserWarning)
            with ZipFile(other, 'w') as z:
                for name in [*sorted(verify_apk.REQUIRED_ENTRIES),
                             *verify_apk.SIGNATURE_ENTRIES, 'classes.dex']:
                    z.writestr(name, b'x')
        with self.assertRaisesRegex(AssertionError, 'Duplicate APK entry'):
            self.verify(other)
        other = self.root / 'crc' / 'higu-debug.apk'
        self.write_apk(other)
        other.write_bytes(other.read_bytes().replace(b'manifest', b'Manifest'))
        with self.assertRaises(AssertionError):
            self.verify(other)

    def test_elf_alignment_machine_and_exports(self):
        for label, elf in (('4k', fake_elf(align=4096)),
                           ('x86-64', fake_elf(machine=62)), ('truncated', b'\x7fELF\x02\x01' + bytes(58))):
            with self.subTest(case=label):
                other = self.root / label / 'higu-debug.apk'
                self.write_apk(other, native=elf)
                with self.assertRaises(AssertionError):
                    self.verify(other)

    def test_required_jni_names_must_be_defined_dynamic_functions(self):
        for missing in JNI_METHODS:
            with self.subTest(missing=missing):
                exports = tuple(name for name in JNI_METHODS if name != missing)
                incidental_name = b'Java_org_higurashi_aplus_lab_Bridge_' + missing + b'\0'
                self.write_apk(self.apk, native=fake_elf(exports=exports) + incidental_name)
                with self.assertRaisesRegex(AssertionError, 'Missing JNI export: ' + missing.decode() + '$'):
                    self.verify()
        for kind, fields in (('undefined', (0x12, 0, 0)), ('local', (0x02, 0, 1)),
                             ('hidden', (0x12, 2, 1)), ('object', (0x11, 0, 1)),
                             ('non-executable', (0x12, 0, 2))):
            with self.subTest(kind=kind):
                self.write_apk(self.apk, native=fake_elf(symbol_override=(b'renderFrame', *fields)))
                with self.assertRaisesRegex(AssertionError, 'Missing JNI export: renderFrame$'):
                    self.verify()

    def test_dex_whitelist_gates(self):
        classes = list(verify_apk.DEX_CLASSES)
        for missing in ('ChapterRegistry', 'SaveArchive', 'UiAtlas', 'UiAtlasData', 'VoiceEnvelope'):
            with self.subTest(missing=missing):
                self.dump = self.dex_dump([name for name in classes if name != missing])
                with self.assertRaisesRegex(AssertionError, f'Missing production DEX classes: .*{missing};'):
                    self.verify()
        for extra in ('Rogue', 'Rogue$1', 'java/lang/String', '$1', 'PcmEnvelope', 'PcmEnvelope$Builder',
                      'Controls', 'UiAtlasTest', 'ReturnTitle', 'P24UiPreview', 'P24Bench'):
            with self.subTest(extra=extra):
                self.dump = self.dex_dump(classes + [extra])
                with self.assertRaisesRegex(AssertionError, 'Unexpected DEX class definition'):
                    self.verify()
        self.dump = self.dex_dump(classes + ['Bridge$1', 'MainActivity$Click', 'UiAtlasData$ImageSink'])
        self.assertTrue(self.verify().startswith('# P2.15 签后 APK 离线验收'))

    def test_dex_dump_uses_a_cleaned_p215_temporary_directory(self):
        self.verify()
        dexdump = [c for c in self.calls if 'dexdump.exe' in tool_names(c)]
        self.assertEqual(len(dexdump), 1)
        self.assertIn('p215-dex-', str(dexdump[0][-1]))
        self.assertEqual(list((self.root / 'build').glob('p215-dex-*')), [])

    def run_main(self, argv, report):
        """Execute the tool's real __main__ block with verify() stubbed and sys.argv replaced."""
        source = tool_text('verify_apk')
        block = source[source.index("if __name__ == '__main__':"):]
        stub = lambda apk, checker: '# P2.15 签后 APK 离线验收\n'
        with mock.patch.object(verify_apk, 'REPORT', report), mock.patch.object(sys, 'argv', ['verify_apk.py', *argv]), \
                mock.patch.object(verify_apk, 'verify', stub):
            namespace = dict(vars(verify_apk))
            namespace['__name__'] = '__main__'
            out = io.StringIO()
            with contextlib.redirect_stdout(out):
                exec(compile(block, str(ROOT / 'tools/verify_apk.py'), 'exec'), namespace)
        return out.getvalue()

    def test_check_only_prints_without_writing_and_the_default_writes_the_report(self):
        report = self.root / 'reports' / 'P215-signed.md'
        out = self.run_main(['--apk', str(self.apk), '--check-only'], report)
        self.assertEqual(out, '# P2.15 签后 APK 离线验收\n')
        self.assertFalse(report.exists())
        out = self.run_main(['--apk', str(self.apk)], report)
        self.assertEqual(report.read_text(encoding='utf8'), out)


class SampleOrchestrationTests(unittest.TestCase):
    """Run sample.main against a fake project root; every external command is recorded, none executes."""

    def setUp(self):
        tmp = tempfile.TemporaryDirectory(prefix='higu-p24-sample-')
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        for rel in ('android/res', 'build/generated', 'reports', 'keys'):
            (self.root / rel).mkdir(parents=True)
        (self.root / 'build/generated/profiles.h').write_text('#pragma once\n', encoding='utf-8')
        self.key = self.root / 'keys' / 'not-a-real-key.jks'  # placeholder file; nothing reads it
        self.key.write_bytes(b'placeholder')
        self.calls = []
        patcher = mock.patch.multiple(sample, ROOT=self.root, OUT=self.root / 'build/p215',
                                      ANDROID=self.root / 'local/android.jar', KEY=self.key,
                                      BT=self.root / 'local/bt', NDK=self.root / 'local/ndk', run=self.fake_run)
        patcher.start()
        self.addCleanup(patcher.stop)

    def fake_run(self, *args, stdout=None):
        self.calls.append(args)
        names = tool_names(args)
        if 'com.android.tools.r8.D8' in args:
            (Path(args[args.index('--output') + 1]) / 'classes.dex').write_bytes(b'dex')
        elif 'clang++.exe' in names:
            (self.root / args[args.index('-o') + 1]).write_bytes(b'fake lib')
        elif 'aapt2.exe' in names:
            ZipFile(self.root / args[args.index('-o') + 1], 'w').close()
        elif 'zipalign.exe' in names:
            Path(args[-1]).write_bytes(Path(args[-2]).read_bytes())
        elif 'apksigner.jar' in names:
            Path(args[args.index('--out') + 1]).write_bytes(b'fake signed apk')
        elif 'verify_apk.py' in names:
            stdout.write(b'# P2.15 signed report\n')
        elif names[0] == 'javac':
            pass
        else:
            self.fail(f'unexpected external command: {args[:3]}')

    def run_main(self):
        out = io.StringIO()
        with contextlib.redirect_stdout(out):
            sample.main()
        return out.getvalue()

    def test_publishes_p215_apk_and_report_after_verification(self):
        printed = self.run_main()
        self.assertEqual(Path(printed.strip()), self.root / 'build/p215/higu-debug.apk')
        self.assertEqual((self.root / 'build/p215/higu-debug.apk').read_bytes(), b'fake signed apk')
        self.assertEqual((self.root / 'reports/P215-signed.md').read_bytes(), b'# P2.15 signed report\n')
        self.assertEqual(sorted(p.name for p in (self.root / 'reports').iterdir()), ['P215-signed.md'])
        self.assertEqual(sorted(p.name for p in (self.root / 'build').iterdir()), ['generated', 'p215'])
        verify = [i for i, c in enumerate(self.calls) if 'verify_apk.py' in tool_names(c)]
        sign = [i for i, c in enumerate(self.calls) if 'apksigner.jar' in tool_names(c)]
        self.assertEqual(len(verify), 1)
        self.assertGreater(verify[0], sign[0])

    def test_signing_alignment_and_manifest_arguments_are_unchanged(self):
        self.run_main()
        sign = next(c for c in self.calls if 'apksigner.jar' in tool_names(c))
        self.assertEqual(sign[sign.index('--ks') + 1], self.key)
        self.assertEqual(sign[sign.index('--ks-key-alias') + 1], 'higu-lab')
        self.assertEqual((sign[sign.index('--v2-signing-enabled') + 1], sign[sign.index('--v3-signing-enabled') + 1]),
                         ('true', 'true'))
        align = next(c for c in self.calls if 'zipalign.exe' in tool_names(c))
        self.assertEqual(align[1:4], ('-P', '16', '4'))
        aapt_calls = [(i, c) for i, c in enumerate(self.calls) if 'aapt2.exe' in tool_names(c)]
        self.assertEqual(len(aapt_calls), 2)
        comp_i, comp = aapt_calls[0]
        link_i, link = aapt_calls[1]
        self.assertEqual(comp[1:4], ('compile', '--dir', 'android/res'))
        self.assertGreater(link_i, comp_i)
        self.assertEqual(link[1], 'link')
        self.assertEqual(link[link.index('--manifest') + 1], 'android/AndroidManifest.xml')
        self.assertEqual(link[link.index('-I') + 1], Path('local/android.jar'))
        self.assertEqual(link[-1], comp[comp.index('-o') + 1])
        self.assertIn('-Wl,-z,max-page-size=16384', next(c for c in self.calls if 'clang++.exe' in tool_names(c)))
        self.assertIn('runtime/mg/src/chapter_profile.cpp', next(c for c in self.calls if 'clang++.exe' in tool_names(c)))
        javac = self.calls[0]
        self.assertEqual(tool_names(javac)[0], 'javac')
        source_root = self.root / 'android/java/org/higurashi/aplus/lab'
        self.assertEqual([Path(a) for a in javac if str(a).endswith('.java')],
                         [source_root / f'{name}.java' for name in sample.JAVA_CLASSES])
        verify = next(c for c in self.calls if 'verify_apk.py' in tool_names(c))
        self.assertEqual(verify[1:5], ('-I', '-B', '-X', 'utf8'))
        self.assertEqual(Path(verify[verify.index('--apk') + 1]).name, 'higu-debug.apk')
        self.assertIn('--check-only', verify)

    def test_failed_verification_publishes_nothing(self):
        def failing(*args, stdout=None):
            if 'verify_apk.py' in tool_names(args):
                raise RuntimeError('verification failed')
            return self.fake_run(*args, stdout=stdout)
        with mock.patch.object(sample, 'run', failing):
            with self.assertRaisesRegex(RuntimeError, 'verification failed'):
                self.run_main()
        self.assertEqual(sorted(p.name for p in (self.root / 'reports').iterdir()), [])
        self.assertFalse((self.root / 'build/p215/higu-debug.apk').exists())

    def test_missing_original_key_stops_before_signing(self):
        self.key.unlink()
        with self.assertRaisesRegex(SystemExit, 'Original lab signing key missing'):
            self.run_main()
        self.assertFalse(any('apksigner.jar' in tool_names(c) for c in self.calls))

    def test_requires_the_host_step_first(self):
        (self.root / 'build/generated/profiles.h').unlink()
        with self.assertRaisesRegex(SystemExit, 'Run tools/host.py first'):
            self.run_main()
        self.assertEqual(self.calls, [])


class VerifyPlayTests(unittest.TestCase):
    def test_checked_in_profile_matches_the_pinned_chapter1_identity(self):
        text = verify_play.PROFILE.read_text(encoding='utf8')
        identity = re.search(r'static final String ID = "([0-9a-f]{64})";', text).group(1)
        tips = re.search(r'static final String TIPS = "([0-9a-f]{64})";', text).group(1)
        files = dict(sorted((Path(path).stem.lower(), (path, digest)) for path, digest in
                            re.findall(r'files\.put\("([^"]+)", "([0-9a-f]{64})"\);', text)))
        self.assertEqual(identity, verify_play.DATA_ID)
        self.assertEqual(len(files), 82)
        verify_play.check_profile(files, identity, tips)
        changed = {'hash': ({**files, 'init': (files['init'][0], '0' * 64)}, identity, tips),
                   'missing': ({k: v for k, v in files.items() if k != 'init'}, identity, tips),
                   'identity': (files, '0' * 64, tips), 'tips': (files, identity, '0' * 64)}
        for label, args in changed.items():
            with self.subTest(case=label):
                with self.assertRaisesRegex(RuntimeError, 'DataProfile.java changed; the P2.4 input profile is fixed'):
                    verify_play.check_profile(*args)


class CliContractTests(unittest.TestCase):
    def help_text(self, name):
        proc = subprocess.run([sys.executable, '-I', '-B', '-X', 'utf8', str(ROOT / f'tools/{name}.py'), '--help'],
                              capture_output=True, text=True, encoding='utf8', timeout=120)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        return proc.stdout

    def test_verify_apk_keeps_its_options_including_check_only(self):
        text = self.help_text('verify_apk')
        for flag in ('--apk', '--checker', '--check-only'):
            self.assertIn(flag, text)

    def test_verify_play_keeps_data_and_probe(self):
        text = self.help_text('verify_play')
        for flag in ('data', '--probe'):
            self.assertIn(flag, text)


if __name__ == '__main__':
    unittest.main()
