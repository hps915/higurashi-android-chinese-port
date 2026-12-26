"""Small isolated regression tests for input selection and MG header checks."""
import hashlib
import importlib.util
import json
from pathlib import Path
import struct
import tempfile
import unittest

MODULE_PATH = Path(__file__).resolve().parents[1] / "tools" / "inputs.py"
SPEC = importlib.util.spec_from_file_location("higu_inputs", MODULE_PATH)
inputs = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(inputs)


def make_mg(blocks=None, line_offsets=(), data=b"\x00\x00"):
    blocks = blocks or [("main", 0)]

    def write_string(value):
        encoded = value.encode("utf-8")
        length = len(encoded)
        prefix = bytearray()
        while length >= 0x80:
            prefix.append((length & 0x7F) | 0x80)
            length >>= 7
        prefix.append(length)
        return bytes(prefix) + encoded

    header = bytearray(b"MGSC")
    header.extend(struct.pack("<4i", 1, len(blocks), len(line_offsets), len(data)))
    for name, offset in blocks:
        header.extend(write_string(name))
        header.extend(struct.pack("<i", offset))
    for offset in line_offsets:
        header.extend(struct.pack("<i", offset))
    return bytes(header) + data


def put_script(root, directory, name, content=None):
    path = root / directory / name
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(content if content is not None else make_mg())
    return path


class InputSelectionTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="higu-inputs-")
        self.sa = Path(self.temp.name) / "StreamingAssets"
        self.sa.mkdir()

    def tearDown(self):
        self.temp.cleanup()

    def test_missing_higher_priority_mg_falls_back_per_file(self):
        base = put_script(self.sa, "CompiledScripts", "story.mg")
        result = inputs.scan_script_sources(self.sa, chapter=1, chinese_enabled=True)
        story = next(item for item in result["resolved_scripts"] if item["key"] == "story")
        self.assertEqual(story["selected"]["path"], "CompiledScripts/story.mg")
        self.assertEqual(story["selected"]["sha256"], hashlib.sha256(base.read_bytes()).hexdigest())
        self.assertEqual(story["status"], "selected")

    def test_same_name_txt_is_recorded_but_never_selected(self):
        put_script(self.sa, "CompiledChineseScripts", "story.mg")
        put_script(self.sa, "CompiledScripts", "story.mg", make_mg(data=b"\x01\x00"))
        txt = self.sa / "Update" / "story.txt"
        txt.parent.mkdir(parents=True)
        txt.write_text("TXT must not override the selected MG", encoding="utf-8")
        result = inputs.scan_script_sources(self.sa, chapter=1, chinese_enabled=True)
        story = next(item for item in result["resolved_scripts"] if item["key"] == "story")
        self.assertEqual(story["selected"]["path"], "CompiledChineseScripts/story.mg")
        self.assertEqual(story["same_name_txt_ignored"], ["Update/story.txt"])

    def test_chinese_disabled_skips_chinese_directory(self):
        put_script(self.sa, "CompiledChineseScripts", "story.mg")
        put_script(self.sa, "CompiledUpdateScripts", "story.mg", make_mg(data=b"\x01\x00"))
        result = inputs.scan_script_sources(self.sa, chapter=1, chinese_enabled=False)
        story = next(item for item in result["resolved_scripts"] if item["key"] == "story")
        self.assertEqual(story["selected"]["path"], "CompiledUpdateScripts/story.mg")

    def test_chapter_eight_uses_update_then_base_and_not_chinese(self):
        put_script(self.sa, "CompiledChineseScripts", "story.mg")
        update = put_script(self.sa, "CompiledUpdateScripts", "story.mg", make_mg(data=b"\x01\x00"))
        result = inputs.scan_script_sources(self.sa, chapter=8, chinese_enabled=True)
        story = next(item for item in result["resolved_scripts"] if item["key"] == "story")
        self.assertEqual(story["selected"]["path"], "CompiledUpdateScripts/story.mg")
        self.assertEqual(story["selected"]["sha256"], hashlib.sha256(update.read_bytes()).hexdigest())

    def test_damaged_high_priority_mg_blocks_fallback(self):
        put_script(self.sa, "CompiledChineseScripts", "story.mg", b"MGSC\x01")
        put_script(self.sa, "CompiledScripts", "story.mg")
        result = inputs.scan_script_sources(self.sa, chapter=1, chinese_enabled=True)
        story = next(item for item in result["resolved_scripts"] if item["key"] == "story")
        self.assertEqual(story["status"], "blocked")
        self.assertIsNone(story["selected"])
        self.assertIn("fallback blocked", story["selection_reason"])
        self.assertTrue(any(error["code"] == "selected_mg_invalid_or_ambiguous" for error in result["errors"]))

    def test_same_name_different_directories_is_reported_as_conflict(self):
        chinese = make_mg()
        update = make_mg(data=b"\x01\x00")
        put_script(self.sa, "CompiledChineseScripts", "flow.mg", chinese)
        put_script(self.sa, "CompiledUpdateScripts", "flow.mg", update)
        result = inputs.scan_script_sources(self.sa, chapter=7, chinese_enabled=True)
        flow = next(item for item in result["resolved_scripts"] if item["key"] == "flow")
        self.assertEqual(flow["selected"]["path"], "CompiledChineseScripts/flow.mg")
        self.assertTrue(flow["shadowed_source_conflict"])
        self.assertEqual(len(flow["alternates"]), 1)

    def test_casefold_filename_collision_is_rejected(self):
        candidates = {
            "CompiledChineseScripts": [
                {"name": "Flow.mg", "valid": True},
                {"name": "flow.mg", "valid": True},
            ]
        }
        with self.assertRaisesRegex(inputs.InputError, "case-insensitive MG filename conflict"):
            inputs.choose_script(candidates, ("CompiledChineseScripts", "CompiledScripts"))

    def test_mg_block_and_line_offsets_must_be_in_data_range(self):
        valid = inputs.inspect_mg_header(make_mg(blocks=[("main", 2)], line_offsets=[0]))
        self.assertEqual(valid["block_offset_max"], 2)
        self.assertEqual(valid["line_offset_min"], 0)
        with self.assertRaisesRegex(inputs.InputError, r"block\[main\].*outside data range"):
            inputs.inspect_mg_header(make_mg(blocks=[("main", 3)]))
        with self.assertRaisesRegex(inputs.InputError, r"line\[0\].*outside data range"):
            inputs.inspect_mg_header(make_mg(line_offsets=[-1]))

    def test_compiled_mg_index_checks_length_and_md5(self):
        source_dir = self.sa / "CompiledChineseScripts"
        script = put_script(self.sa, "CompiledChineseScripts", "story.mg")
        index = source_dir / "scriptsInfo.json"
        index.write_text(json.dumps([{
            "name": "story",
            "length": script.stat().st_size,
            "md5String": hashlib.md5(script.read_bytes()).hexdigest().upper(),
        }]), encoding="utf-8")
        result = inputs._index_check(index, source_dir, ".mg", "compiled_mg", self.sa)
        self.assertEqual(result["status"], "ok")
        self.assertEqual(result["matched"], 1)
        index.write_text(json.dumps([{"name": "story", "length": 1, "md5String": "0" * 32}]), encoding="utf-8")
        broken = inputs._index_check(index, source_dir, ".mg", "compiled_mg", self.sa)
        self.assertEqual(broken["status"], "mismatch")
        self.assertIn("length mismatch", broken["issues"][0]["reason"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
