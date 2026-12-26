"""Synthetic MGSC v1 structural and control-flow regression tests."""
import importlib.util
from pathlib import Path
import struct
import unittest

TOOL = Path(__file__).resolve().parents[1] / 'tools/static_mg.py'
SPEC = importlib.util.spec_from_file_location('static_mg', TOOL)
static_mg = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(static_mg)


class Encoder:
    def __init__(self):
        self.data = bytearray()

    def i16(self, value):
        self.data.extend(struct.pack('<h', value))

    def i32(self, value):
        self.data.extend(struct.pack('<i', value))

    def byte(self, value):
        self.data.append(value)

    def string(self, value):
        raw = value.encode('utf-8')
        size = len(raw)
        while size >= 128:
            self.byte((size & 127) | 128)
            size >>= 7
        self.byte(size)
        self.data.extend(raw)


def wrap(code, blocks=None, lines=None):
    blocks = blocks or {'main': 0}
    lines = lines or [0]
    header = Encoder()
    header.data.extend(b'MGSC')
    for value in (1, len(blocks), len(lines), len(code)):
        header.i32(value)
    for name, offset in blocks.items():
        header.string(name)
        header.i32(offset)
    for offset in lines:
        header.i32(offset)
    header.data.extend(code)
    return bytes(header.data)


def sample():
    code = Encoder()
    code.i16(1)
    code.i32(42)
    code.i16(2)
    code.i16(6)
    code.i16(3)
    code.string('target')
    code.i16(2)
    code.i16(6)
    code.i16(6)
    code.i16(6)
    code.i16(3)
    code.string('nested')
    code.i16(6)
    code.i32(len(code.data) + 6)
    code.i16(0)
    return wrap(code.data)


class StaticMgTests(unittest.TestCase):
    def scan(self, raw=None, profile=None):
        return static_mg.Scanner(raw or sample(), profile or {
            6: {'name': 'CallScript', 'signature': 's'},
        }, 'entry', 'CompiledChineseScripts/entry.mg', 1).scan()

    def test_nested_values_and_boundaries(self):
        result = self.scan()
        self.assertEqual(result['commands'], 5)
        self.assertEqual(result['nested_values'], 3)
        self.assertEqual(len(result['calls']), 3)
        self.assertEqual(result['calls'][0]['script'], 'target')
        self.assertEqual(result['calls'][1]['script'], 'nested')
        self.assertFalse(result['calls'][1].get('dynamic', False))
        self.assertIsNone(result['calls'][2]['script'])
        self.assertTrue(result['calls'][2]['dynamic'])
        self.assertEqual(result['blocks']['main'], 0)

    def test_rejects_truncated_string(self):
        code = Encoder()
        code.i16(2)
        code.i16(6)
        code.i16(3)
        code.byte(0x7f)
        with self.assertRaisesRegex(static_mg.StaticError, 'string length'):
            self.scan(wrap(code.data))

    def test_rejects_unknown_opcode(self):
        code = Encoder()
        code.i16(2)
        code.i16(30)
        with self.assertRaisesRegex(static_mg.StaticError, 'unknown opcode'):
            self.scan(wrap(code.data), {})

    def test_rejects_bad_jump_boundary(self):
        code = Encoder()
        code.i16(6)
        code.i32(1)
        with self.assertRaisesRegex(static_mg.StaticError, 'non-boundary'):
            self.scan(wrap(code.data))

    def test_rejects_unknown_command(self):
        code = Encoder()
        code.i16(7)
        with self.assertRaisesRegex(static_mg.StaticError, 'unknown command'):
            self.scan(wrap(code.data))

    def test_rejects_bad_block_and_line_offsets(self):
        code = Encoder()
        code.i16(0)
        with self.assertRaisesRegex(static_mg.StaticError, 'block'):
            self.scan(wrap(code.data, {'main': 1}, [0]))
        with self.assertRaisesRegex(static_mg.StaticError, 'line'):
            self.scan(wrap(code.data, {'main': 0}, [1]))

    def test_rejects_invalid_boolean(self):
        code = Encoder()
        code.i16(2)
        code.i16(6)
        code.i16(4)
        code.byte(2)
        with self.assertRaisesRegex(static_mg.StaticError, 'invalid bool'):
            self.scan(wrap(code.data), {6: {'name': 'CallScript', 'signature': 'b'}})

    def test_target_static_lookup(self):
        code = Encoder()
        code.i16(2)
        code.i16(6)
        code.i16(3)
        code.string('other')
        scanner = static_mg.Scanner(wrap(code.data), {6: {'name': 'CallScript', 'signature': 's'}},
                                    'entry', 'CompiledChineseScripts/entry.mg', 1)
        result = scanner.scan()
        self.assertEqual(result['calls'][0]['script'], 'other')
        self.assertEqual(result['calls'][0]['section'], 'main')

    def test_shift_and_jump_script_section_targets(self):
        code = Encoder()
        code.i16(2)
        code.i16(136)
        code.i16(3)
        code.string('FragmentChapterDisplay')
        code.i16(2)
        code.i16(140)
        code.i16(3)
        code.string('flow')
        code.i16(3)
        code.string('Title')
        scanner = static_mg.Scanner(wrap(code.data), {
            136: {'name': 'ShiftSection', 'signature': 's'},
            140: {'name': 'JumpScriptSection', 'signature': 'ss'},
        }, 'flow', 'CompiledUpdateScripts/flow.mg', 8)
        result = scanner.scan()
        self.assertEqual([(call['script'], call['section']) for call in result['calls']], [
            ('flow', 'FragmentChapterDisplay'), ('flow', 'Title')])

    def test_target_checker_rejects_missing_script_or_section(self):
        with self.assertRaisesRegex(static_mg.StaticError, 'script missing'):
            static_mg.check_targets({}, [dict(file='flow.mg', offset=1, kind='JumpScriptSection',
                                                script='missing', section='main')], 8)
        with self.assertRaisesRegex(static_mg.StaticError, 'section missing'):
            static_mg.check_targets({'flow': {'blocks': {'main': 0}}}, [
                dict(file='flow.mg', offset=1, kind='ShiftSection', script='flow', section='missing')], 8)


if __name__ == '__main__':
    unittest.main()
