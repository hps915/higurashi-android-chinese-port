"""Pin the independently extracted profile schema and fifth-chapter opcodes."""
import csv
import importlib.util
import json
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location('make_profiles', ROOT / 'tools/make_profiles.py')
make_profiles = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(make_profiles)


class StaticProfileTests(unittest.TestCase):
    def test_eight_profile_files_and_hash_metadata(self):
        for episode in range(1, 9):
            tsv = ROOT / f'profiles/ep{episode:02}.tsv'
            meta = json.loads((ROOT / f'profiles/ep{episode:02}.json').read_text(encoding='utf-8'))
            with tsv.open(encoding='utf-8', newline='') as stream:
                reader = csv.DictReader(stream, delimiter='\t')
                self.assertEqual(reader.fieldnames, ['id', 'name', 'signature'])
                rows = list(reader)
            self.assertEqual(meta['chapter'], episode)
            self.assertEqual(meta['profile_sha256'], make_profiles.sha256(tsv.read_bytes()))
            self.assertEqual(len({int(row['id']) for row in rows}), len(rows))
            self.assertTrue(all(set(row['signature']) <= set('isvb') for row in rows))

    def test_fifth_and_eighth_chapter_critical_opcodes(self):
        tsv = ROOT / 'profiles/ep05.tsv'
        with tsv.open(encoding='utf-8', newline='') as stream:
            rows = {int(row['id']): row for row in csv.DictReader(stream, delimiter='\t')}
        self.assertEqual((rows[17]['name'], rows[17]['signature']), ('OutputLine', 'ssssi'))
        self.assertEqual((rows[132]['name'], rows[132]['signature']), ('ModCallScriptSection', 'ss'))
        self.assertEqual((rows[135]['name'], rows[135]['signature']), ('ModPlayVoiceLS', 'iisib'))
        self.assertEqual((rows[147]['name'], rows[147]['signature']), ('ModPlayBGM', 'isiii'))
        meta = json.loads((ROOT / 'profiles/ep05.json').read_text(encoding='utf-8'))
        self.assertEqual(meta['method_def_rows'], 8192)
        self.assertEqual(meta['member_ref_row_size'], 12)
        self.assertEqual(meta['dll_sha256'],
                         'f94c1be93c8485af85d180c3ba7e1ebb494f11c56a8fe32edd17dd57f617c177')
        self.assertTrue(meta['fill_param_values_sha256'])
        tsv8 = ROOT / 'profiles/ep08.tsv'
        with tsv8.open(encoding='utf-8', newline='') as stream:
            rows8 = {int(row['id']): row for row in csv.DictReader(stream, delimiter='\t')}
        self.assertEqual((rows8[136]['name'], rows8[136]['signature']), ('ShiftSection', 's'))
        self.assertEqual((rows8[140]['name'], rows8[140]['signature']), ('JumpScriptSection', 'ss'))

    def test_eagent2_launchable_ids_match_java_and_native(self):
        java = (ROOT / 'android/java/org/higurashi/aplus/lab/ChapterRegistry.java').read_text(encoding='utf-8')
        native = (ROOT / 'runtime/mg/src/chapter_profile.cpp').read_text(encoding='utf-8')
        entries = re.findall(r'new Entry\(([1-8]),[^\n]*\n[^\n]*\n(?:[^\n]*\n)?'
                             r'\s*"[0-9a-f]{64}",\s*\n\s*"([0-9a-f]{64})",\s*"([^"]*)"', java)
        self.assertEqual([int(chapter) for chapter, _, _ in entries], list(range(1, 9)))
        self.assertEqual(len({data_id for _, data_id, _ in entries}), 8)
        self.assertEqual([chapter for chapter, _, warning in entries if warning], ['7'])
        expected = {chapter: data_id for chapter, data_id, _ in entries}
        aliases = re.findall(r'\{([1-8]), "([0-9a-f]{64})"\}', native)
        self.assertEqual(len(aliases), len(expected))
        self.assertEqual(dict(aliases), expected)

    def test_runtime_aliases_keep_upstream_names_and_signatures(self):
        meta = json.loads((ROOT / 'profiles/ep05.json').read_text(encoding='utf-8'))
        self.assertEqual(meta['runtime_names']['ShowTips']['name'], 'ViewTips')
        self.assertEqual(meta['runtime_names']['ShowTips']['id'], 89)
        self.assertEqual(meta['runtime_names']['SetValidityOfTextFade']['name'], 'SetTextFade')
        self.assertEqual(meta['runtime_names']['SetValidityOfTextFade']['id'], 110)
        self.assertEqual(meta['runtime_names']['DrawFragment']['signature'], 'ssi')


if __name__ == '__main__':
    unittest.main()
