"""P2.5 ABBA/BAAB desktop JVM+JNI benchmark comparing P2.4 rollback vs current tree.

Both sides MUST load UiAtlas (no confounding atlas.present mismatch). Keeps
tests/frame_bench.py and tests/P24BenchAgent.cpp untouched. Records raw per-frame
arrays, tail histograms (>8.3ms / >16.7ms / >33ms), median/P95/max, GC count/time,
allocWorker, allocDraw, drawCallsPerDraw, and jsonGetsPerFrame across the 9 handoff
scenarios.

Usage (from workspace root):
    python -I -B -X utf8 higu-runtime/tests/p25_bench.py \
        --data "寒蝉鸣泣之时：1鬼隐篇/HigurashiEp01_Data" \
        --baseline higu-runtime/build/rollback-p24-d2cfe15d \
        --order both --stage 2400x1080@3 --step 16
"""
import argparse
import concurrent.futures
import hashlib
import importlib.util
import json
import math
import os
import secrets
import shutil
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TESTS = ROOT / 'tests'
BUILD = ROOT / 'build'
WORKSPACE = ROOT.parent
PACKAGE = 'org/higurashi/aplus/lab'
MAIN = 'org.higurashi.aplus.lab.P25Bench'
MG_SOURCES = 'script memory util scene text assets json chapter_profile game commands save mgfile log_stderr'.split()
MINGW = 'C:/msys64/mingw64/bin'
GXX = MINGW + '/g++.exe'
SDK = ROOT / 'local/android-tools/downloads/platform-35_r02/extracted/android-35/android.jar'
PROFILES_H = ('#include "mgfile.h"\n#include <stdexcept>\n'
              'inline const mg::Opcodes& profileFor(int c) {\n'
              ' if (c != 1) throw std::invalid_argument("unsupported chapter");\n'
              ' return mg::mgOpcodes();\n}\n')
GENERATED_PROFILES = BUILD / 'generated' / 'profiles.h'
W, N, U, D, A, B, C, UP, DC, S, AW, AU, AD, AA = range(14)
BUILD_TIMEOUT, RUN_TIMEOUT = 900, 3600
SCENARIOS = [
    'reading_static', 'typing_isolated', 'reading', 'reading_hold100', 'reading_hold250',
    'typing_hold100', 'typing_hold250', 'pan', 'lip_static', 'lip_active', 'transition_mask', 'force_scene',
    'ui_title', 'ui_menu', 'ui_config', 'ui_config_tabs', 'ui_slots', 'ui_slots_populated',
    'ui_history', 'ui_history_300', 'ui_extras', 'ui_tips', 'ui_tips_page',
    'save_globals_clean', 'save_globals_dirty', 'audio_concurrency',
]
ORDER_PATTERNS = {
    'abba': ('baseline', 'current', 'current', 'baseline'),
    'baab': ('current', 'baseline', 'baseline', 'current'),
    'both': ('baseline', 'current', 'current', 'baseline',
             'current', 'baseline', 'baseline', 'current'),
}
NOTE = ('Desktop JVM+JNI benchmark with UiAtlas on both sides. Rasterization, font shaping, '
        'SAF, MediaPlayer and PCM are stubbed; use strictly for relative P2.4-vs-P2.5 comparisons.')


class Failure(Exception):
    pass


def load_mod(name):
    spec = importlib.util.spec_from_file_location(name, TESTS / (name + '.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def frame_bench_mod():
    return load_mod('frame_bench')


def stubs(audio_prepare_ms):
    fb = frame_bench_mod()
    merged = fb.stubs()
    key = PACKAGE + '/TreeData'
    merged[key] = merged[key].replace('public class TreeData {',
        'public class TreeData {' + chr(10) +
        '    ChapterRegistry.Entry profile() { return ChapterRegistry.forChapter(1); }', 1)
    if audio_prepare_ms > 0:
        mp = merged['android/media/MediaPlayer']
        old = 'lane.post(() -> {\n                if (released || state != State.PREPARING) return;'
        new = (f'lane.postDelayed(() -> {{\n                if (released || state != State.PREPARING) return;')
        if old not in mp:
            raise Failure('MediaPlayer stub layout changed; cannot inject audio_prepare_ms')
        mp = mp.replace(old, new, 1)
        old_end = 'if (onPrepared != null) onPrepared.onPrepared(this);\n            });'
        new_end = f'if (onPrepared != null) onPrepared.onPrepared(this);\n            }}, {audio_prepare_ms}L);'
        if old_end not in mp:
            raise Failure('MediaPlayer stub prepareAsync tail changed')
        merged['android/media/MediaPlayer'] = mp.replace(old_end, new_end, 1)
    return merged


def sha256(path):
    digest = hashlib.sha256()
    with open(path, 'rb') as handle:
        for block in iter(lambda: handle.read(1 << 20), b''):
            digest.update(block)
    return digest.hexdigest()


def rel(path):
    return os.path.relpath(path, WORKSPACE).replace(os.sep, '/')


def show(path):
    try:
        return os.path.relpath(path, WORKSPACE).replace(os.sep, '/')
    except ValueError:
        return str(path)


def build_agent(run, out, jdk, env):
    agent = out / 'agent'
    agent.mkdir()
    src = (TESTS / 'P24BenchAgent.cpp').read_text(encoding='utf8')
    target = '"org/higurashi/aplus/lab/P24Bench"'
    if target not in src:
        raise Failure('P24BenchAgent.cpp missing P24Bench class target')
    cpp = agent / 'P25BenchAgent.cpp'
    cpp.write_text(src.replace(target, '"org/higurashi/aplus/lab/P25Bench"'), encoding='utf8', newline='\n')
    dll = agent / 'bench_agent.dll'
    run.run([GXX, '-std=c++17', '-O2', '-shared', '-static', '-I', str(jdk / 'include'),
             '-I', str(jdk / 'include/win32'), rel(cpp), '-o', rel(dll)], env, BUILD_TIMEOUT)
    return dll


def compile_native(run, source, side, jdk, env):
    native = side / 'native'
    obj = native / 'obj'
    obj.mkdir(parents=True)
    if GENERATED_PROFILES.is_file():
        shutil.copyfile(GENERATED_PROFILES, native / 'profiles.h')
        profiles = 'generated sha256=%s' % sha256(GENERATED_PROFILES)[:16]
    else:
        (native / 'profiles.h').write_text(PROFILES_H, encoding='ascii', newline='\n')
        profiles = 'builtin-mgOpcodes'
    src = source / 'runtime/mg/src'
    jobs = [[GXX, '-std=c++17', '-O3', '-DNDEBUG', '-c', '-I', rel(src), rel(src / (name + '.cpp')),
             '-o', rel(obj / (name + '.o'))] for name in MG_SOURCES]
    jobs.append([GXX, '-std=c++17', '-O2', '-c', '-I', rel(src), '-I', rel(native), '-I', str(jdk / 'include'),
                 '-I', str(jdk / 'include/win32'), rel(source / 'android/jni/bridge.cpp'), '-o', rel(obj / 'bridge.o')])
    failed = []
    with concurrent.futures.ThreadPoolExecutor(max(1, min(8, os.cpu_count() or 2))) as pool:
        for job, done in zip(jobs, pool.map(lambda job: subprocess.run(
                job, cwd=str(WORKSPACE), env=env, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                stderr=subprocess.STDOUT, timeout=BUILD_TIMEOUT), jobs)):
            text = done.stdout.decode('utf-8', errors='replace')
            run.keep('$ ' + subprocess.list2cmdline(job) + '\n' + text)
            if done.returncode != 0:
                failed.append(job[job.index('-o') + 1])
                run.tail(text, 8)
    if failed:
        raise Failure('native compile failed: ' + ', '.join(failed))
    dll = native / 'higu.dll'
    run.run([GXX, '-shared', '-static', '-o', rel(dll)] + [rel(obj / (name + '.o')) for name in MG_SOURCES + ['bridge']],
            env, BUILD_TIMEOUT)
    return dll, profiles


def build_java(run, fb, source, side, jdk, env, audio_prepare_ms):
    shim_source, shims, classes = side / 'shim-source', side / 'shims', side / 'classes'
    for directory in (shim_source, shims, classes):
        directory.mkdir(parents=True)
    tree_key = PACKAGE + '/TreeData'
    written = []
    for key, text in sorted(stubs(audio_prepare_ms).items()):
        path = shim_source / (key + '.java')
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding='utf8', newline='\n')
        written.append(path)
    javac = [fb.tool(jdk, 'javac'), '--release', '8', '-encoding', 'UTF-8', '-Xlint:-options',
             '-J-Duser.language=en', '-J-Dfile.encoding=UTF-8', '-J-Dstdout.encoding=UTF-8', '-J-Dstderr.encoding=UTF-8']
    run.run(javac + ['-d', shims] + [p for p in written if p != shim_source / (tree_key + '.java')], env, BUILD_TIMEOUT)
    lab = source / 'android/java' / PACKAGE
    production = [p for p in sorted(lab.glob('*.java')) if p.name != 'TreeData.java']
    run.run(javac + ['-cp', SDK, '-d', classes] + production + [shim_source / (tree_key + '.java')], env, BUILD_TIMEOUT)
    classpath = os.pathsep.join([str(shims), str(classes), str(SDK)])
    run.run(javac + ['-cp', classpath, '-d', classes, TESTS / 'P25Bench.java'], env, BUILD_TIMEOUT)
    problems, unverified, checked = fb.link_check(classes, shims)
    run.say('P25BENCH link_check refs=%d problems=%d unverified=%d' % (checked, len(problems), unverified))
    if problems:
        raise Failure('link_check failed: ' + ' | '.join(problems[:12]))


def build_side(run, fb, name, source, out, jdk, dll_override, env, audio_prepare_ms, skip_native=False):
    side = out / name
    side.mkdir()
    (side / 'work').mkdir()
    before = fb.source_state(source)
    if skip_native:
        dll = None
        profiles = 'skipped (compile-only)'
    elif dll_override is None:
        dll, profiles = compile_native(run, source, side, jdk, env)
    else:
        dll = Path(dll_override).resolve()
        profiles = 'external'
        if not dll.is_file():
            raise Failure('DLL not found: %s' % dll)
    build_java(run, fb, source, side, jdk, env, audio_prepare_ms)
    if fb.source_state(source) != before:
        raise Failure('%s sources changed during build' % name)
    return dict(side=side, dll=dll, profiles=profiles, sources=before)


def extract(text):
    first, last = text.find('BENCH_JSON_BEGIN'), text.find('BENCH_JSON_END')
    if first < 0 or last < 0:
        raise Failure('missing BENCH_JSON markers in P25Bench output')
    return json.loads(text[first + len('BENCH_JSON_BEGIN'):last])


def run_pass(run, fb, name, built, data, agent, jdk, args, env, seq, do_smoke):
    side = built['side']
    classpath = os.pathsep.join([str(side / 'shims'), str(side / 'classes'), str(SDK)])
    cwd = side / 'cwd'
    cwd.mkdir(exist_ok=True)
    tips = data / 'tips.json'
    if tips.is_file() and not (cwd / 'tips.json').exists():
        shutil.copyfile(tips, cwd / 'tips.json')
    tmp = side / 'tmp'
    tmp.mkdir(exist_ok=True)
    app = [MAIN, str(data), str(side / 'work'), '--rounds', args.rounds, '--warmup', args.warmup,
           '--frames', args.frames, '--step', args.step, '--ui-rounds', args.ui_rounds,
           '--ui-cycles', args.ui_cycles, '--ui-steady', args.ui_steady,
           '--atlas-loads', args.atlas_loads, '--audio-prepare-ms', args.audio_prepare_ms,
           '--stage', args.stage]
    if not args.decode:
        app.append('--no-decode')
    if args.only:
        app += ['--only', args.only]

    def jvm(extra):
        return ([fb.tool(jdk, 'java'), '-Xms512m', '-Xmx512m', '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8',
                 '-Dstderr.encoding=UTF-8', '-Djava.io.tmpdir=' + str(tmp)] + extra
                + ['-agentpath:' + str(agent), '-Djava.library.path=' + str(built['dll'].parent), '-cp', classpath])

    if do_smoke:
        text = run.run(jvm(['-Xcheck:jni']) + app + ['--smoke'], env, RUN_TIMEOUT, check=False, cwd=cwd)
        smoke = extract(text)
        (side / 'result-smoke.json').write_text(json.dumps(smoke, ensure_ascii=False), encoding='utf8')
        bad = [l.strip() for l in text.splitlines() if 'WARNING in JNI' in l or 'FATAL ERROR in native method' in l]
        if bad:
            raise Failure('%s -Xcheck:jni reported: %s' % (name, ' | '.join(bad[:4])))
        if not smoke.get('ok'):
            raise Failure('%s smoke failed: %s' % (name, fb.scenario_errors(smoke)))
    text = run.run(jvm([]) + app, env, RUN_TIMEOUT, check=False, cwd=cwd)
    result = extract(text)
    (side / ('result-pass%d.json' % seq)).write_text(json.dumps(result, ensure_ascii=False), encoding='utf8')
    if not result.get('ok'):
        raise Failure('%s pass %d failed: %s' % (name, seq, fb.scenario_errors(result)))
    atlas = result.get('atlas') or {}
    if not args.allow_no_atlas and not atlas.get('present'):
        raise Failure('%s does not have UiAtlas loaded (refusing confounded comparison)' % name)
    return result


def med(values):
    values = sorted(values)
    if not values:
        return float('nan')
    k = len(values)
    return float(values[k // 2] if k % 2 else (values[k // 2 - 1] + values[k // 2]) / 2)


def pct(values, fraction):
    if not values:
        return float('nan')
    ordered = sorted(values)
    k = (len(ordered) - 1) * fraction
    lo, hi = math.floor(k), math.ceil(k)
    return float(ordered[lo] if lo == hi else ordered[lo] + (ordered[hi] - ordered[lo]) * (k - lo))


def hist_us(values):
    return {
        'gt8_3ms': sum(1 for v in values if v > 8300.0),
        'gt16_7ms': sum(1 for v in values if v > 16700.0),
        'gt33ms': sum(1 for v in values if v > 33000.0),
    }


def summarize_timing(values):
    return {
        'p50': med(values),
        'p95': pct(values, 0.95),
        'max': max(values) if values else float('nan'),
        'n': len(values),
        'hist': hist_us(values),
    }


def loop_metrics(results, name):
    rounds = [rnd for res in results for rnd in (res.get('scenarios', {}).get(name, {}).get('rounds') or [])]
    rows = [row for rnd in rounds for row in rnd.get('frames', [])]
    if not rows:
        return None
    active = [row for row in rows if row[C] > 0]
    drawn = [row for row in rows if row[DC] > 0]
    frames = len(rows)
    def tot(key): return sum(rnd.get(key, 0) for rnd in rounds)
    frame_us = [sum(row[k] for k in (W, U, D, A)) / 1e3 for row in rows]
    draw_us = [row[D] / 1e3 for row in drawn]
    worker_us = [row[W] / 1e3 for row in active]
    native_us = [row[N] / 1e3 for row in active]
    return {
        'frames': frames,
        'activeFrames': len(active),
        'drawnFrames': len(drawn),
        'frameUs': summarize_timing(frame_us),
        'drawUs': summarize_timing(draw_us),
        'workerUs': summarize_timing(worker_us),
        'nativeUs': summarize_timing(native_us),
        'allocWorkerP50': med([row[AW] for row in active]) if active else 0.0,
        'allocDrawP50': med([row[AD] for row in drawn]) if drawn else 0.0,
        'drawCallsPerDraw': sum(row[DC] for row in drawn) / len(drawn) if drawn else 0.0,
        'jsonGetsPerFrame': tot('jsonGets') / frames,
        'saveLayers': tot('saveLayers'),
        'gcCount': tot('gcCount'),
        'gcTimeMs': tot('gcTimeMs'),
        'rawFrameUs': [round(v, 3) for v in frame_us],
        'rawDrawUs': [round(v, 3) for v in draw_us],
        'roundMediansUs': [round(med([sum(r[k] for k in (W, U, D, A)) / 1e3 for r in rnd['frames']]), 3)
                           for rnd in rounds if rnd.get('frames')],
    }


def ui_metrics(results, name):
    rounds = [rnd for res in results for rnd in (res.get('scenarios', {}).get(name, {}).get('rounds') or [])]
    if not rounds:
        return None
    cycles = sum(rnd['cycles'] for rnd in rounds)
    steady = max(1, rounds[0]['steadyPerCycle'])
    open_draw = [v / 1e3 for rnd in rounds for v in rnd['openDrawNs']]
    steady_draw = [v / 1e3 for rnd in rounds for v in rnd['drawNs']]
    open_calls = [v for rnd in rounds for v in rnd['openCalls']]
    steady_calls = [v for rnd in rounds for v in rnd['calls']]
    return {
        'cycles': cycles,
        'openBlits': sum(rnd['openBlits'] for rnd in rounds) / cycles,
        'steadyBlits': sum(rnd['steadyBlits'] for rnd in rounds) / (cycles * steady),
        'openDrawUs': summarize_timing(open_draw),
        'steadyDrawUs': summarize_timing(steady_draw),
        'openCallsP50': med(open_calls),
        'steadyCallsP50': med(steady_calls),
        'openAllocP50': med([v for rnd in rounds for v in rnd['openAlloc']]),
        'steadyAllocP50': med([v for rnd in rounds for v in rnd['steadyAlloc']]),
        'gcCount': sum(rnd.get('gcCount', 0) for rnd in rounds),
        'gcTimeMs': sum(rnd.get('gcTimeMs', 0) for rnd in rounds),
        'roundMediansUs': [round(med([v / 1e3 for v in rnd['openDrawNs']]), 3) for rnd in rounds],
    }


def parse_args(argv):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--data', type=Path, required=True)
    parser.add_argument('--baseline', type=Path, required=True)
    parser.add_argument('--current', type=Path, default=ROOT, help='current source tree or frozen snapshot dir')
    parser.add_argument('--out-root', type=Path, default=BUILD)
    parser.add_argument('--order', choices=('abba', 'baab', 'both'), default='both')
    parser.add_argument('--passes', type=int, default=1, help='repeat count of the selected ABBA/BAAB pattern')
    parser.add_argument('--rounds', type=int, default=3)
    parser.add_argument('--warmup', type=int, default=60)
    parser.add_argument('--frames', type=int, default=240)
    parser.add_argument('--step', type=int, default=16, help='16 (60Hz), 11 (90Hz), or 8 (120Hz)')
    parser.add_argument('--ui-rounds', type=int, default=2)
    parser.add_argument('--ui-cycles', type=int, default=12)
    parser.add_argument('--ui-steady', type=int, default=12)
    parser.add_argument('--atlas-loads', type=int, default=3)
    parser.add_argument('--audio-prepare-ms', type=int, default=0)
    parser.add_argument('--stage', default='2400x1080@3', help='2400x1080@3, 1920x1080@2, 2048x1536@2')
    parser.add_argument('--only', default='')
    parser.add_argument('--side', choices=('both', 'baseline', 'current'), default='both')
    parser.add_argument('--allow-no-atlas', action='store_true')
    parser.add_argument('--no-decode', dest='decode', action='store_false')
    parser.add_argument('--current-dll', type=Path)
    parser.add_argument('--baseline-dll', type=Path)
    parser.add_argument('--compile-only', action='store_true', help='build & link_check only; do not run JVM benchmarks')
    args = parser.parse_args(argv)
    if args.step not in (16, 11, 8) and args.step < 1:
        parser.error('--step must be positive')
    return args


def main(argv=None):
    args = parse_args(argv)
    fb = frame_bench_mod()
    out_root = args.out_root.resolve()
    if out_root != BUILD.resolve() and BUILD.resolve() not in out_root.parents:
        print('P25BENCH result=FAIL reason=--out-root must be under higu-runtime/build', flush=True)
        return 1
    data, baseline, current = args.data.resolve(), args.baseline.resolve(), args.current.resolve()
    for needed in ('android/jni/bridge.cpp', 'runtime/mg/src/game.cpp', 'android/java/%s/Bridge.java' % PACKAGE):
        if not (current / needed).is_file():
            print('P25BENCH result=FAIL reason=--current missing %s: %s' % (needed, current), flush=True)
            return 1
    jdk = fb.jdk_home()
    out_root.mkdir(parents=True, exist_ok=True)
    out = out_root / ('p25-bench-%s-%s' % (time.strftime('%Y%m%d-%H%M%S'), secrets.token_hex(3)))
    out.mkdir()
    env = dict(os.environ)
    env['PATH'] = MINGW + os.pathsep + env.get('PATH', '')

    with open(out / 'bench.log', 'x', encoding='utf8') as log:
        run = fb.Runner(log)
        try:
            run.say('P25BENCH start out=%s order=%s stage=%s stepMs=%d current=%s'
                    % (show(out), args.order, args.stage, args.step, show(current)))
            before = {'data': fb.tree_state(data), 'baseline': fb.tree_state(baseline)}
            before_current_src = fb.source_state(current)
            agent = build_agent(run, out, jdk, env)
            sides = ('baseline', 'current') if args.side == 'both' else (args.side,)
            overrides = {'baseline': args.baseline_dll, 'current': args.current_dll}
            built = {}
            for name in sides:
                built[name] = build_side(run, fb, name, baseline if name == 'baseline' else current,
                                         out, jdk, overrides[name], env, args.audio_prepare_ms,
                                         skip_native=args.compile_only)
            if args.compile_only:
                run.say('P25BENCH compile_only=PASS out=%s' % show(out))
                return 0
            schedule = ORDER_PATTERNS[args.order] * args.passes if args.side == 'both' else sides * args.passes
            passes = {name: [] for name in sides}
            smoked = set()
            for seq, name in enumerate(schedule, 1):
                res = run_pass(run, fb, name, built[name], data, agent, jdk, args, env, seq, name not in smoked)
                smoked.add(name)
                passes[name].append(res)
            after = {'data': fb.tree_state(data), 'baseline': fb.tree_state(baseline)}
            if before != after or fb.source_state(current) != before_current_src:
                raise Failure('read-only data, baseline, or current sources changed during benchmark')
            only = [s for s in SCENARIOS if not args.only or s in args.only.split(',')]
            report = {
                'note': NOTE,
                'baseline': show(baseline),
                'current': show(current),
                'schedule': list(schedule),
                'parameters': {
                    'order': args.order, 'passes': args.passes, 'rounds': args.rounds, 'warmup': args.warmup,
                    'frames': args.frames, 'stepMs': args.step, 'stage': args.stage, 'decode': args.decode,
                    'uiRounds': args.ui_rounds, 'uiCycles': args.ui_cycles, 'uiSteady': args.ui_steady,
                    'atlasLoads': args.atlas_loads, 'audioPrepareMs': args.audio_prepare_ms,
                },
                'sides': {
                    name: {
                        'dllSha256': sha256(built[name]['dll']),
                        'profiles': built[name]['profiles'],
                        'passes': len(passes[name]),
                        'atlas': passes[name][0].get('atlas', {}) if passes[name] else {},
                    } for name in sides
                },
                'metrics': {},
            }
            for sc in only:
                report['metrics'][sc] = {}
                for name in sides:
                    m = ui_metrics(passes[name], sc) if sc.startswith('ui_') else loop_metrics(passes[name], sc)
                    if m is not None:
                        report['metrics'][sc][name] = m
            result_path = out / 'result.json'
            result_path.write_text(json.dumps(report, ensure_ascii=False, indent=1), encoding='utf8')
            run.say('P25BENCH result=PASS result_json=%s' % show(result_path))
            return 0
        except Failure as error:
            run.say('P25BENCH result=FAIL reason=%s' % error)
            return 1
        except Exception as error:
            import traceback
            run.keep(traceback.format_exc())
            run.say('P25BENCH result=FAIL error=%s: %s' % (type(error).__name__, error))
            return 1


if __name__ == '__main__':
    sys.exit(main())
