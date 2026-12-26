"""Read-only Ep02-08 real-data replay, feature, and cross-process save/load verification harness."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[1]
GAME_PARENT = ROOT.parent.parent
CONSTANTS_PATH = ROOT / 'build/p25-checks/chapter-constants.json'
WP3_ROOT = ROOT / 'build/p25-checks/wp3'
DEFAULT_PROBE = WP3_ROOT / 'native/bin/higu_probe.exe'
DEFAULT_REPORT = WP3_ROOT / 'chapters-report.json'
ROLLBACK_P24_REPORT = ROOT / 'build/rollback-p24-d2cfe15d/reports/P24-play.json'
LIVE_P24_REPORT = ROOT / 'reports/P24-play.json'
TRACE_PREFIXES = ('state\t', 'enter\t', 'return\t', 'text\t', 'audio\t', 'image\t', 'clear\t', 'ui\t')


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open('rb') as f:
        for chunk in iter(lambda: f.read(1 << 20), b''):
            h.update(chunk)
    return h.hexdigest()


def parse_kv(text: str) -> dict:
    out = {}
    for token in text.strip().split():
        if '=' not in token:
            continue
        k, v = token.split('=', 1)
        if re.fullmatch(r'-?\d+', v):
            out[k] = int(v)
        else:
            out[k] = v
    return out


def parse_probe_stdout(raw: bytes) -> dict:
    lines = raw.decode('utf8', errors='replace').splitlines()
    data = {
        'meta': {},
        'metrics': {},
        'tipsCheck': {},
        'fragMeta': {},
        'fragCheck': {},
        'fragSpecial': [],
        'scriptResult': {},
        'visits': [],
        'unknowns': [],
        'missingVoices': [],
        'opHits': {},
        'selects': [],
        'randSamples': [],
        'chapterBlocks': [],
        'tipsUi': [],
        'chapterUi': [],
        'fragmentUi': [],
        'ui': [],
        'trace': [],
        'stopped': None,
        'done': None,
    }
    for line in lines:
        if line.startswith('meta\t'):
            data['meta'] = parse_kv(line[5:])
        elif line.startswith('metrics\t'):
            data['metrics'] = parse_kv(line[8:])
        elif line.startswith('tipsCheck\t'):
            data['tipsCheck'] = parse_kv(line[10:])
        elif line.startswith('fragMeta\t'):
            data['fragMeta'] = parse_kv(line[9:])
        elif line.startswith('fragCheck\t'):
            data['fragCheck'] = parse_kv(line[10:])
        elif line.startswith('fragSpecial\t'):
            data['fragSpecial'].append(parse_kv(line[12:]))
        elif line.startswith('scriptResult\t'):
            data['scriptResult'] = parse_kv(line[13:])
        elif line.startswith('visit\t'):
            data['visits'].append(line[6:])
        elif line.startswith('unknown\t'):
            data['unknowns'].append(line[8:])
        elif line.startswith('missingVoice\t'):
            data['missingVoices'].append(line[13:])
        elif line.startswith('opHit\t'):
            parts = line[6:].split()
            if len(parts) == 2:
                data['opHits'][parts[0]] = int(parts[1])
        elif line.startswith('select\t'):
            data['selects'].append(line[7:])
        elif line.startswith('randSample\t'):
            data['randSamples'].append(int(line[11:]))
        elif line.startswith('chapterBlock\t'):
            parts = line[13:].split(maxsplit=1)
            if len(parts) == 2:
                data['chapterBlocks'].append({'number': int(parts[0]), 'block': parts[1]})
        elif line.startswith('tipsUi\t'):
            data['tipsUi'].append(parse_kv(line[7:]))
        elif line.startswith('chapterUi\t'):
            data['chapterUi'].append(parse_kv(line[10:]))
        elif line.startswith('fragmentUi\t'):
            data['fragmentUi'].append(parse_kv(line[11:]))
        elif line.startswith('stopped\t'):
            data['stopped'] = line[8:]
        elif line.startswith('done\t'):
            data['done'] = line[5:]
        if line.startswith('ui\t'):
            data['ui'].append(line[3:])
        if line.startswith(TRACE_PREFIXES):
            data['trace'].append(line)
    return data


def count_stderr_warnings(stderr_bytes: bytes) -> dict:
    text = stderr_bytes.decode('utf8', errors='replace')
    lines = text.splitlines()
    voice_ch9 = sum(1 for ln in lines if 'Unsupported voice channel 9' in ln)
    fadeout_1000 = sum(1 for ln in lines if 'FadeOutBGM slot 1000 out of range' in ln)
    warn_lines = [ln for ln in lines if ln.startswith('[mg warn]')]
    error_lines = [ln for ln in lines if ln.startswith('[mg error]')]
    return {
        'voiceCh9Warnings': voice_ch9,
        'fadeOutBgm1000Warnings': fadeout_1000,
        'warnCount': len(warn_lines),
        'errorCount': len(error_lines),
        'sampleErrors': error_lines[:5],
    }


def locate_chapter_dir(entry: dict) -> Path:
    ch = entry['chapter']
    data_dir = entry['dataDir']
    matches = sorted(
        p / data_dir
        for p in GAME_PARENT.iterdir()
        if p.is_dir() and p.name.startswith(f'寒蝉鸣泣之时：{ch}') and (p / data_dir).is_dir()
    )
    if len(matches) != 1:
        raise RuntimeError(f'Ep{ch:02d}: expected 1 directory matching {data_dir}, found {matches}')
    return matches[0]


def verify_chapter_integrity(entry: dict, data_root: Path) -> dict:
    dll_path = data_root / 'Managed/Assembly-CSharp.dll'
    dll_sha = sha256_file(dll_path)
    sa = data_root / 'StreamingAssets'
    use_cn = bool(entry['useChineseDir'])
    folders = ['CompiledScripts', 'CompiledUpdateScripts'] + (['CompiledChineseScripts'] if use_cn else [])
    selected = {}
    update_dir_mg_count = 0
    for folder in folders:
        folder_path = sa / folder
        if not folder_path.is_dir():
            continue
        for f in folder_path.glob('*.mg'):
            if folder == 'CompiledUpdateScripts':
                update_dir_mg_count += 1
            selected[f.stem.lower()] = {'stem': f.stem.lower(), 'path': f'{folder}/{f.name}', 'sha256': sha256_file(f)}
    selected_list = [selected[k] for k in sorted(selected)]
    expected_mgs = entry['selectedMgs']
    mg_match = (selected_list == expected_mgs)
    selected_dict = {item['stem']: [item['path'], item['sha256']] for item in selected_list}

    tips_path = data_root / entry['tipsFile']
    tips_sha = sha256_file(tips_path)
    aux_hashes = {}
    for rel, expected_hash in entry.get('auxHashes', {}).items():
        aux_path = data_root / rel
        aux_hashes[rel] = sha256_file(aux_path) if aux_path.is_file() else None
    if aux_hashes:
        computed_id = hashlib.sha256(json.dumps([dll_sha, selected_dict, tips_sha, aux_hashes], sort_keys=True).encode()).hexdigest()
    else:
        computed_id = hashlib.sha256(json.dumps([dll_sha, selected_dict, tips_sha], sort_keys=True).encode()).hexdigest()
    return {
        'dllMatch': dll_sha == entry['dllSha256'],
        'mgCount': len(selected_list),
        'expectedMgCount': entry['expectedMgCount'],
        'mgCountMatch': len(selected_list) == entry['expectedMgCount'],
        'mgListMatch': mg_match,
        'tipsShaMatch': tips_sha == entry['tipsSha256'],
        'auxMatch': aux_hashes == entry.get('auxHashes', {}),
        'dataIdMatch': computed_id == entry['dataId'],
        'updateDirMgCount': update_dir_mg_count,
    }


def run_probe(probe: Path, chapter: int, mode: str, sa: Path, save_dir: Path, log_dir: Path, tag: str, extra: list[str], timeout: int = 300) -> dict:
    save_dir.mkdir(parents=True, exist_ok=True)
    log_dir.mkdir(parents=True, exist_ok=True)
    cmd = [
        str(probe),
        '--chapter', str(chapter),
        '--mode', mode,
        '--data', str(sa),
        '--save-dir', str(save_dir),
        *extra,
    ]
    t0 = time.monotonic()
    r = subprocess.run(cmd, capture_output=True, timeout=timeout)
    elapsed = round(time.monotonic() - t0, 3)
    (log_dir / f'{tag}.stdout.tsv').write_bytes(r.stdout)
    (log_dir / f'{tag}.stderr.log').write_bytes(r.stderr)
    parsed = parse_probe_stdout(r.stdout)
    warns = count_stderr_warnings(r.stderr)
    return {
        'tag': tag,
        'rc': r.returncode,
        'elapsedSec': elapsed,
        'parsed': parsed,
        'warnings': warns,
    }


def clean_dir(path: Path) -> None:
    if path.exists():
        shutil.rmtree(path)
    path.mkdir(parents=True, exist_ok=True)


def check_ep_features(ch: int, entry: dict, data_root: Path, sa: Path, probe: Path, data_base: Path, log_dir: Path, full_res: dict) -> dict:
    checks = {}
    full_m = full_res['parsed']['metrics']
    full_v = set(full_res['parsed']['visits'])
    full_ops = full_res['parsed']['opHits']
    full_w = full_res['warnings']

    tips_save = data_base / 'tips'
    clean_dir(tips_save)
    tips_res = run_probe(probe, ch, 'chapter-tips', sa, tips_save, log_dir, 'tips', ['--track-assets', '0'], timeout=60)
    tc = tips_res['parsed']['tipsCheck']
    checks['tipsCheck'] = {
        'rc': tips_res['rc'],
        'tipsCount': tc.get('tipsCount'),
        'expectedTipsCount': entry['tipsCount'],
        'tipsCountOk': tc.get('tipsCount') == entry['tipsCount'],
        'tipsModeOk': tc.get('tipsMode') == entry['tipsMode'],
        'minTipId': tc.get('minTipId'),
        'maxTipId': tc.get('maxTipId'),
        'visibleInitial': tc.get('visibleInitial'),
        'visibleAll': tc.get('visibleAll'),
        'visibleClear': tc.get('visibleClear'),
        'tipsBgm': tc.get('tipsBgm'),
        'tipsBgmFound': tc.get('tipsBgmFound') == 1,
        'chapterJumpCount': tc.get('chapterJumpCount'),
        'highestChapterId': tc.get('highestChapterId'),
        'fragmentCount': tc.get('fragmentCount'),
    }

    # Cast review script (omake_02..04 / staffroom)
    cast_script = entry['castReviewScript']
    cast_save = data_base / 'cast_review'
    clean_dir(cast_save)
    cast_res = run_probe(
        probe, ch, 'chapter-script', sa, cast_save, log_dir, f'script-{cast_script}',
        ['--script', cast_script, '--fast-typing', '1', '--max-ticks', '400000'], timeout=120,
    )
    checks['castReview'] = {
        'script': cast_script,
        'rc': cast_res['rc'],
        'status': cast_res['parsed']['scriptResult'].get('status'),
        'texts': cast_res['parsed']['metrics'].get('texts'),
        'voices': cast_res['parsed']['metrics'].get('voices'),
        'unknownCommands': cast_res['parsed']['metrics'].get('unknownCommands'),
        'unresolvedNonemptyVoices': cast_res['parsed']['metrics'].get('unresolvedNonemptyVoices'),
        'voiceCh9Warnings': cast_res['warnings']['voiceCh9Warnings'],
        'fadeOutBgm1000Warnings': cast_res['warnings']['fadeOutBgm1000Warnings'],
        'playSE0': cast_res['parsed']['metrics'].get('playSE0'),
        'voiceCh8': cast_res['parsed']['metrics'].get('voiceCh8'),
    }

    if ch == 2:
        checks['entryWata001'] = 'wata_001' in full_v
        checks['tipsStartId21'] = tc.get('minTipId') == 21
        # Test GCensor 0 vs 2 branch reaching zwata_*
        censor_hits = {}
        for lvl in (0, 2):
            cs = data_base / f'censor_{lvl}'
            clean_dir(cs)
            r = run_probe(
                probe, ch, 'chapter-full', sa, cs, log_dir, f'censor-{lvl}',
                ['--level', str(lvl), '--fast-typing', '1', '--max-ticks', '300000', '--track-assets', '0'],
                timeout=120,
            )
            zw = sorted(v for v in r['parsed']['visits'] if v.startswith('zwata_'))
            censor_hits[str(lvl)] = {
                'zwataCount': len(zw),
                'hasVm00': any('_vm00_' in v for v in zw),
                'hasVm0x': any('_vm0x_' in v for v in zw),
                'sample': zw[:3],
            }
        checks['gcensorBranch'] = censor_hits
        checks['gcensorBranchOk'] = censor_hits['0']['hasVm00'] and censor_hits['2']['hasVm0x']
        checks['voiceCh9WarningTotal'] = full_w['voiceCh9Warnings'] + cast_res['warnings']['voiceCh9Warnings']
        checks['voiceCh9WarningExpected'] = 1
        checks['voiceCh9WarningOk'] = checks['voiceCh9WarningTotal'] == 1

    elif ch == 3:
        checks['entryTata001'] = 'tata_001' in full_v
        censor_hits = {}
        for lvl in (0, 2):
            cs = data_base / f'censor_{lvl}'
            clean_dir(cs)
            r = run_probe(
                probe, ch, 'chapter-full', sa, cs, log_dir, f'censor-{lvl}',
                ['--level', str(lvl), '--fast-typing', '1', '--max-ticks', '300000', '--track-assets', '0'],
                timeout=120,
            )
            zt = sorted(v for v in r['parsed']['visits'] if v.startswith('ztata_'))
            censor_hits[str(lvl)] = {
                'ztataCount': len(zt),
                'hasVm00': any('_vm00_' in v for v in zt),
                'hasVm0x': any('_vm0x_' in v for v in zt),
                'sample': zt[:3],
            }
        checks['gcensorBranch'] = censor_hits
        checks['gcensorBranchOk'] = censor_hits['0']['hasVm00'] and censor_hits['2']['hasVm0x']
        checks['playSE5Count'] = full_m.get('playSE5', 0) + cast_res['parsed']['metrics'].get('playSE5', 0)
        checks['playSE5Ok'] = checks['playSE5Count'] > 0
        checks['voiceCh9WarningTotal'] = full_w['voiceCh9Warnings'] + cast_res['warnings']['voiceCh9Warnings']
        checks['voiceCh9WarningExpected'] = 2
        checks['voiceCh9WarningOk'] = checks['voiceCh9WarningTotal'] == 2

    elif ch == 4:
        checks['entryHima001'] = 'hima_001' in full_v
        checks['selectCount'] = full_m.get('selectCount', 0)
        checks['selectEvents'] = full_res['parsed']['selects']
        blocks = [b['block'] for b in tips_res['parsed']['chapterBlocks']]
        checks['chapterBlocks'] = blocks
        checks['chapterJumpOk'] = len(blocks) == 10 and blocks[0] == 'Day1' and blocks[-1] == 'Day4'

    elif ch == 5:
        checks['entryMeak001'] = '_meak_001' in full_v
        checks['endingMeakEp03'] = '_meak_ep_03' in full_v
        checks['changeBustshotHits'] = full_ops.get('ChangeBustshot', 0)
        checks['displayWindowHits'] = full_ops.get('DisplayWindow', 0)
        checks['playSE0Count'] = full_m.get('playSE0', 0)
        checks['se0Slot14Audio'] = full_m.get('se0Slot14', 0)
        checks['rangeTipsOk'] = tc.get('tipsMode') == 'Range' and tc.get('tipsCount') == 23 and tc.get('visibleClear') == 23

    elif ch == 6:
        checks['entryTsumOp'] = '_tsum_op' in full_v
        checks['endingTsum026a'] = '_tsum_026a' in full_v
        checks['setColorOfMessageHits'] = full_ops.get('SetColorOfMessage', 0)
        checks['playSE0Count'] = full_m.get('playSE0', 0)
        checks['se0Slot14Audio'] = full_m.get('se0Slot14', 0)
        checks['voiceCh8Calls'] = full_m.get('voiceCh8', 0)
        checks['voiceCh8Slot14Audio'] = full_m.get('voiceCh8Slot14', 0)
        rnd_save = data_base / 'script_tsum_003_3'
        clean_dir(rnd_save)
        rnd_res = run_probe(
            probe, ch, 'chapter-script', sa, rnd_save, log_dir, 'script-_tsum_003_3',
            ['--script', '_tsum_003_3', '--seed', '42', '--fast-typing', '1', '--max-ticks', '200000', '--track-assets', '0'],
            timeout=90,
        )
        samples = rnd_res['parsed']['randSamples']
        checks['getRandomNumber3'] = {
            'rc': rnd_res['rc'],
            'calls': rnd_res['parsed']['metrics'].get('randomCalls', 0),
            'samples': samples,
            'inRangeOk': bool(samples) and all(0 <= x < 3 for x in samples),
        }
        checks['rangeTipsOk'] = tc.get('tipsMode') == 'Range' and tc.get('tipsCount') == 14 and tc.get('visibleClear') == 14

    elif ch == 7:
        checks['entryMinaOp'] = '_mina_op' in full_v
        checks['endingMinaEp'] = '_mina_ep' in full_v
        checks['tipsJsonPrecedenceOk'] = (
            (data_root / 'tips.json').is_file()
            and (sa / 'Data/tips.txt').is_file()
            and tc.get('tipsCount') == 13
        )
        s_op = run_probe(
            probe, ch, 'chapter-script', sa, data_base / 'script_mina_op', log_dir, 'script-_mina_op',
            ['--script', '_mina_op', '--fast-typing', '1', '--max-ticks', '100000', '--track-assets', '0'], timeout=60,
        )
        s_13 = run_probe(
            probe, ch, 'chapter-script', sa, data_base / 'script_mina_013', log_dir, 'script-_mina_013',
            ['--script', '_mina_013', '--fast-typing', '1', '--max-ticks', '200000', '--track-assets', '0'], timeout=60,
        )
        s_23 = run_probe(
            probe, ch, 'chapter-script', sa, data_base / 'script_mina_023_2', log_dir, 'script-_mina_023_2',
            ['--script', '_mina_023_2', '--fast-typing', '1', '--max-ticks', '200000', '--track-assets', '0'], timeout=60,
        )
        checks['minaOpFragments'] = {
            'rc': s_op['rc'],
            'drawFragment': s_op['parsed']['metrics'].get('drawFragment', 0),
            'stopFragment': s_op['parsed']['metrics'].get('stopFragment', 0),
            'sawActiveFragment': s_op['parsed']['metrics'].get('sawActiveFragment', 0),
        }
        checks['mina013VoiceCh9'] = {
            'rc': s_13['rc'],
            'voiceCh9Calls': s_13['parsed']['metrics'].get('voiceCh9Calls', 0),
            'voiceCh9Warnings': s_13['warnings']['voiceCh9Warnings'],
        }
        checks['mina023FadeOutBgm1000'] = {
            'rc': s_23['rc'],
            'fadeOutBgm1000Calls': s_23['parsed']['metrics'].get('fadeOutBgm1000Calls', 0),
            'fadeOutBgm1000Warnings': s_23['warnings']['fadeOutBgm1000Warnings'],
        }
        checks['fullFadeOutBgm1000Warnings'] = full_w['fadeOutBgm1000Warnings']
        checks['fullVoiceCh9Warnings'] = full_w['voiceCh9Warnings']

    elif ch == 8:
        checks['entryMatsOp'] = '_mats_op' in full_v
        checks['endingMats025'] = '_mats_025' in full_v
        checks['highestChapterId28Ok'] = tc.get('highestChapterId') == 28
        checks['tipsTxtCount1Ok'] = tc.get('tipsCount') == 1
        frag_save = data_base / 'fragments'
        clean_dir(frag_save)
        fr = run_probe(
            probe, ch, 'chapter-fragments', sa, frag_save, log_dir, 'fragments',
            ['--track-assets', '0'], timeout=120,
        )
        fc = fr['parsed']['fragCheck']
        fm = fr['parsed']['fragMeta']
        checks['fragmentsSm'] = {
            'rc': fr['rc'],
            'meta': fm,
            'specials': fr['parsed']['fragSpecial'],
            'check': fc,
            'ok': (
                fr['rc'] == 0
                and fm.get('count') == 52
                and fm.get('vis51Init') == 0
                and fm.get('vis52Init') == 0
                and fc.get('sawChapterArg1') == 1
                and fc.get('tipsModeAfterBtn1') == 1
                and fc.get('sawFragmentsUi') == 1
                and fc.get('enteredKakeraMiss') == 1
                and fc.get('missStatus') == 2
                and fc.get('missBadge') == 2
                and fc.get('readAfterMiss') == 0
                and fc.get('prereqReadFlag') == 1
                and fc.get('prereqStatusFlag') == 1
                and fc.get('fixableBadge') == 3
                and fc.get('tipsModeAfterClose') == 0
                and fc.get('savingAfterClose') == 1
                and fc.get('vis51Before') == 0
                and fc.get('vis51After') == 1
                and fc.get('vis52NoClear') == 0
                and fc.get('vis52ClearNoMiss') == 1
                and fc.get('vis52ClearWithMiss') == 0
                and fc.get('errors') == 0
            ),
        }
        k50_save = data_base / 'script_kakera50'
        clean_dir(k50_save)
        k50 = run_probe(
            probe, ch, 'chapter-script', sa, k50_save, log_dir, 'script-_kakera50',
            ['--script', '_kakera50', '--wrap-caller', '1', '--fast-typing', '1', '--max-ticks', '200000', '--track-assets', '0'],
            timeout=90,
        )
        checks['kakera50ReturnOp10'] = {
            'rc': k50['rc'],
            'result': k50['parsed']['scriptResult'],
            'returnOp10Calls': k50['parsed']['metrics'].get('returnOp10', 0),
            'ok': k50['rc'] == 0 and k50['parsed']['scriptResult'].get('returnedToCaller') == 1 and k50['parsed']['metrics'].get('returnOp10', 0) >= 1,
        }
        k52_save = data_base / 'script_kakera52'
        clean_dir(k52_save)
        k52 = run_probe(
            probe, ch, 'chapter-script', sa, k52_save, log_dir, 'script-_kakera52',
            ['--script', '_kakera52', '--fast-typing', '1', '--max-ticks', '200000', '--track-assets', '0'],
            timeout=90,
        )
        checks['kakera52JumpScriptSection'] = {
            'rc': k52['rc'],
            'result': k52['parsed']['scriptResult'],
            'jumpScriptSectionCalls': k52['parsed']['metrics'].get('jumpScriptSection', 0),
            'ok': k52['rc'] == 0 and k52['parsed']['scriptResult'].get('jumpedToFlowTitle') == 1 and k52['parsed']['metrics'].get('jumpScriptSection', 0) >= 1,
        }
        checks['playSE0Count'] = full_m.get('playSE0', 0)
        checks['voiceCh8Calls'] = full_m.get('voiceCh8', 0)

    return checks


CHECKPOINTS = {
    2: 'wata_001',
    3: 'tata_001',
    4: 'hima_001',
    5: '_meak_001',
    6: '_tsum_001',
    7: '_mina_001',
    8: '_mats_001',
}


def verify_ep01_regression(probe: Path, constants: dict, log_dir: Path) -> dict:
    ep1 = next(c for c in constants['chapters'] if c['chapter'] == 1)
    data_root = locate_chapter_dir(ep1)
    backup = WP3_ROOT / 'P24-play.backup.json'
    baseline = ROLLBACK_P24_REPORT.read_bytes()
    shutil.copyfile(LIVE_P24_REPORT, backup)
    try:
        t0 = time.monotonic()
        r = subprocess.run(
            [sys.executable, '-I', '-B', '-X', 'utf8', str(ROOT / 'tools/verify_play.py'), str(data_root), '--probe', str(probe)],
            capture_output=True, timeout=300,
        )
        elapsed = round(time.monotonic() - t0, 3)
        (log_dir / 'ep01-verify_play.stdout.log').write_bytes(r.stdout)
        (log_dir / 'ep01-verify_play.stderr.log').write_bytes(r.stderr)
        generated = LIVE_P24_REPORT.read_bytes() if LIVE_P24_REPORT.is_file() else b''
        byte_match = (r.returncode == 0 and generated == baseline)
        return {
            'rc': r.returncode,
            'elapsedSec': elapsed,
            'byteMatchRollback': byte_match,
            'generatedSha256': hashlib.sha256(generated).hexdigest(),
            'baselineSha256': hashlib.sha256(baseline).hexdigest(),
        }
    finally:
        shutil.copyfile(ROLLBACK_P24_REPORT, LIVE_P24_REPORT)
        if backup.exists():
            backup.unlink()


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--probe', type=Path, default=DEFAULT_PROBE)
    ap.add_argument('--report', type=Path, default=DEFAULT_REPORT)
    ap.add_argument('--chapters', default='2,3,4,5,6,7,8')
    ap.add_argument('--verify-ep01', action='store_true')
    ap.add_argument('--max-ticks', type=int, default=6000000)
    ap.add_argument('--fast-typing', action='store_true', default=True)
    args = ap.parse_args()

    constants = json.loads(CONSTANTS_PATH.read_text(encoding='utf8'))
    by_ch = {c['chapter']: c for c in constants['chapters']}
    target_chapters = [int(x) for x in args.chapters.split(',') if x.strip()]
    probe = args.probe.resolve()
    WP3_ROOT.mkdir(parents=True, exist_ok=True)

    report = {
        'schema': 'higu-wp3-chapters-report-v1',
        'probe': str(probe),
        'ep01Regression': None,
        'chapters': [],
    }

    if args.verify_ep01:
        ep1_log = WP3_ROOT / 'logs/ep01'
        ep1_log.mkdir(parents=True, exist_ok=True)
        print('Running Ep01 verify_play.py regression check...', flush=True)
        report['ep01Regression'] = verify_ep01_regression(probe, constants, ep1_log)
        print('Ep01 regression:', report['ep01Regression'], flush=True)

    for ch in target_chapters:
        entry = by_ch[ch]
        data_root = locate_chapter_dir(entry)
        sa = data_root / 'StreamingAssets'
        data_base = WP3_ROOT / f'data/ep{ch:02d}'
        log_dir = WP3_ROOT / f'logs/ep{ch:02d}'
        print(f'=== Ep{ch:02d} ({entry["dataDir"]}) ===', flush=True)

        integrity = verify_chapter_integrity(entry, data_root)
        print(f'  integrity: dll={integrity["dllMatch"]} mg={integrity["mgCount"]}/{integrity["expectedMgCount"]} '
              f'mgList={integrity["mgListMatch"]} id={integrity["dataIdMatch"]}', flush=True)

        # Cross-process save/load verification (real timer stepping, fast-typing=0)
        sl_dir = data_base / 'saveload'
        clean_dir(sl_dir)
        cp_script = CHECKPOINTS[ch]
        save_res = run_probe(
            probe, ch, 'chapter-save', sa, sl_dir, log_dir, 'saveload-save',
            ['--checkpoint-script', cp_script, '--after-texts', '40', '--max-ticks', '1000000'],
            timeout=180,
        )
        load_res = run_probe(
            probe, ch, 'chapter-load', sa, sl_dir, log_dir, 'saveload-load',
            ['--after-texts', '40', '--max-ticks', '1000000'],
            timeout=180,
        )
        save_trace = save_res['parsed']['trace']
        load_trace = load_res['parsed']['trace']
        first_diff = None
        if save_trace != load_trace:
            for idx, (a, b) in enumerate(zip(save_trace, load_trace)):
                if a != b:
                    first_diff = {'index': idx, 'save': a, 'load': b}
                    break
            if first_diff is None:
                first_diff = {'index': min(len(save_trace), len(load_trace)), 'saveLen': len(save_trace), 'loadLen': len(load_trace)}
        sl_equal = (save_res['rc'] == 0 and load_res['rc'] == 0 and save_trace == load_trace and len(save_trace) > 0)
        print(f'  saveload: save_rc={save_res["rc"]} load_rc={load_res["rc"]} '
              f'records={len(save_trace)}/{len(load_trace)} equal={sl_equal}', flush=True)

        # Full-play chapter run
        full_dir = data_base / 'full'
        clean_dir(full_dir)
        full_extra = ['--max-ticks', str(args.max_ticks)]
        if args.fast_typing:
            full_extra += ['--fast-typing', '1']
        full_res = run_probe(probe, ch, 'chapter-full', sa, full_dir, log_dir, 'full', full_extra, timeout=600)
        fm = full_res['parsed']['metrics']
        print(f'  full: rc={full_res["rc"]} status={fm.get("status")} time={full_res["elapsedSec"]}s '
              f'visited={fm.get("scriptsVisited")}/{entry["expectedMgCount"]} pages={fm.get("pages")} '
              f'texts={fm.get("texts")} voices={fm.get("voices")} unres={fm.get("unresolvedNonemptyVoices")} '
              f'unk={fm.get("unknownCommands")} warnCh9={full_res["warnings"]["voiceCh9Warnings"]} '
              f'warnFade={full_res["warnings"]["fadeOutBgm1000Warnings"]}', flush=True)

        features = check_ep_features(ch, entry, data_root, sa, probe, data_base, log_dir, full_res)
        print(f'  features: cast={features["castReview"]["rc"]}/{features["castReview"]["status"]} '
              f'tips={features["tipsCheck"]["tipsCount"]}/{features["tipsCheck"]["expectedTipsCount"]}', flush=True)

        report['chapters'].append({
            'chapter': ch,
            'dataDir': entry['dataDir'],
            'dataId': entry['dataId'],
            'useChineseDir': entry['useChineseDir'],
            'integrity': integrity,
            'saveLoad': {
                'checkpointScript': cp_script,
                'saveRc': save_res['rc'],
                'loadRc': load_res['rc'],
                'saveRecords': len(save_trace),
                'loadRecords': len(load_trace),
                'equal': sl_equal,
                'firstDiff': first_diff,
                'saveElapsedSec': save_res['elapsedSec'],
                'loadElapsedSec': load_res['elapsedSec'],
                'traceSha256': hashlib.sha256(('\n'.join(load_trace) + '\n').encode()).hexdigest() if load_trace else '',
            },
            'fullPlay': {
                'rc': full_res['rc'],
                'elapsedSec': full_res['elapsedSec'],
                'metrics': fm,
                'warnings': full_res['warnings'],
                'unknowns': full_res['parsed']['unknowns'],
                'unresolvedVoiceCount': len(full_res['parsed']['missingVoices']),
                'unresolvedVoiceSample': sorted(set(full_res['parsed']['missingVoices']))[:10],
                'opHits': full_res['parsed']['opHits'],
                'visitedScripts': sorted(full_res['parsed']['visits']),
                'stopped': full_res['parsed']['stopped'],
                'tipsUi': full_res['parsed']['tipsUi'],
                'chapterUi': full_res['parsed']['chapterUi'],
                'fragmentUi': full_res['parsed']['fragmentUi'],
                'uiCount': len(full_res['parsed']['ui']),
            },
            'features': features,
        })

    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(report, indent=2, ensure_ascii=False) + '\n', encoding='utf8')
    print(f'Wrote report: {args.report}', flush=True)


if __name__ == '__main__':
    if not __debug__:
        raise SystemExit('Do not use -O')
    main()
