"""第一章帧基准：在同一台主机、同一套替身与节拍下，对照 P2.3 回退快照与当前源码的真实逐帧路径。

用法（在工作区根目录执行）：
    python -I -B -X utf8 higu-runtime/tests/frame_bench.py --data <HigurashiEp01_Data> --baseline higu-runtime/build/rollback-p23-ec232638

两侧各用自己的源码，按完全相同的步骤构建（JNI 库、Java 替身、驱动、JVMTI 代理），再在各自的独立 JVM 里
跑同一组场景：onik_000 四层运镜、点击翻页阅读（按住 1 帧与 100 毫秒两种）、打字中按住 100 毫秒、静止口型页，以及标题、游戏菜单、
设置、存读档、历史、附加内容、提示七种界面的组合与绘制。被测的是未经改动的生产代码（MainActivity、Bridge、
ScenePainter、bridge.cpp 与引擎）；这里只加固定节拍的假时钟、触摸注入和计数。

读与写：数据目录与基线目录只读（运行前后比对两者的文件清单）；每次运行都在 higu-runtime/build/ 下新建隔离
目录 p24-bench-<时间>-<随机>，任何一步失败都以非零码退出并保留目录与首败日志。不联网、不安装、不改生产
源码、不写 build/ 以外的位置。主机数字不能证明手机帧率，只用于两个源码版本之间的相对对照。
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
import struct
import subprocess
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
TESTS = ROOT / 'tests'
BUILD = ROOT / 'build'
WORKSPACE = ROOT.parent
PACKAGE = 'org/higurashi/aplus/lab'
MAIN = 'org.higurashi.aplus.lab.P24Bench'
MG_SOURCES = 'script memory util scene text assets json chapter_profile game commands save mgfile log_stderr'.split()
MINGW = 'C:/msys64/mingw64/bin'
# 编译器用绝对路径调用：Windows 的 CreateProcess 按本进程的 PATH 查找可执行文件，改子进程环境变量并不生效。
GXX = MINGW + '/g++.exe'
SDK = ROOT / 'local/android-tools/downloads/platform-35_r02/extracted/android-35/android.jar'
PROFILES_H = ('#include "mgfile.h"\n#include <stdexcept>\n'
              'inline const mg::Opcodes& profileFor(int c) {\n'
              ' if (c != 1) throw std::invalid_argument("unsupported chapter");\n'
              ' return mg::mgOpcodes();\n}\n')
GENERATED_PROFILES = BUILD / 'generated' / 'profiles.h'
# 显示帧记录的列，与 P24Bench.java 保持一致
W, N, U, D, A, B, C, UP, DC, S, AW, AU, AD, AA = range(14)
BUILD_TIMEOUT, RUN_TIMEOUT = 900, 3600
SCENARIOS = ['pan', 'reading', 'reading_hold100', 'typing_hold100', 'lip_static', 'ui_title', 'ui_menu', 'ui_config',
             'ui_slots', 'ui_history', 'ui_extras', 'ui_tips']
NOTE = ('范围：桌面 JVM 基准。栅格化、真实字体排版、SAF、MediaPlayer 与 PCM 都由替身代替；计时只用于两个源码'
        '版本之间的相对对照，不能证明手机帧率。')


class Failure(Exception):
    """任何使本次基准不可信的错误；main 把它变成非零退出码。"""


def tool(jdk, name):
    """JDK 工具用绝对路径调用（与编译器同理，不依赖调用方的 PATH）。"""
    candidate = jdk / 'bin' / (name + '.exe')
    if not candidate.is_file():
        candidate = jdk / 'bin' / name
    return str(candidate)


def load(name):
    """按路径载入同目录的测试模块（python -I 不把脚本目录加入 sys.path）。"""
    spec = importlib.util.spec_from_file_location(name, TESTS / (name + '.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def stubs():
    merged = {}
    for name in ('P24BenchStubs', 'P24BenchJson'):
        for key, source in load(name).STUBS.items():
            if key in merged and merged[key] != source:
                raise Failure('替身重复定义: ' + key)
            merged[key] = source
    return merged


# java.lang.Object 的成员：类层次走到顶时用它收尾，其余 JDK 类无法在这里核对，记为 unverified。
OBJECT_MEMBERS = {
    'method': set(('<init>()V', 'equals(Ljava/lang/Object;)Z', 'hashCode()I', 'toString()Ljava/lang/String;',
                   'getClass()Ljava/lang/Class;', 'clone()Ljava/lang/Object;', 'finalize()V', 'notify()V',
                   'notifyAll()V', 'wait()V', 'wait(J)V', 'wait(JI)V')),
    'field': set(),
}


def class_info(path):
    """只读类文件头：常量池里的方法/字段引用，以及本类声明的方法、字段与父类（不读代码）。"""
    data = path.read_bytes()
    if data[:4] != bytes((0xCA, 0xFE, 0xBA, 0xBE)):
        raise Failure('不是类文件: %s' % path)
    pos = 8

    def u2():
        nonlocal pos
        value = struct.unpack_from('>H', data, pos)[0]
        pos += 2
        return value

    count = u2()
    pool = [None] * count
    raw_refs = []
    index = 1
    while index < count:
        tag = data[pos]
        pos += 1
        if tag == 1:  # Utf8
            length = u2()
            pool[index] = data[pos:pos + length].decode('utf-8', 'replace')
            pos += length
        elif tag in (3, 4):  # Integer / Float
            pos += 4
        elif tag in (5, 6):  # Long / Double：占两个位置
            pos += 8
            index += 1
        elif tag in (7, 8, 16, 19, 20):  # Class / String / MethodType / Module / Package：一个 u2
            pool[index] = u2()
        elif tag == 15:  # MethodHandle
            pos += 1
            pool[index] = u2()
        elif tag in (9, 10, 11):  # Fieldref / Methodref / InterfaceMethodref：类索引 + 名字与描述符索引
            raw_refs.append((u2(), u2(), 'field' if tag == 9 else 'method'))
        elif tag == 12:  # NameAndType
            pool[index] = (u2(), u2())
        elif tag in (17, 18):  # Dynamic / InvokeDynamic：引导方法索引 + 名字与描述符索引
            pool[index] = (u2(), u2())
        else:
            raise Failure('未知常量池标签 %d: %s' % (tag, path))
        index += 1
    u2()  # 访问标志
    this, super_name = u2(), u2()
    supers = [pool[pool[super_name]]] if super_name else []
    interfaces = u2()
    supers += [pool[pool[u2()]] for _ in range(interfaces)]
    members = {'method': set(), 'field': set()}
    for kind in ('field', 'method'):
        for _ in range(u2()):
            u2()  # 访问标志
            members[kind].add(pool[u2()] + pool[u2()])
            for _ in range(u2()):
                u2()
                pos += struct.unpack_from('>I', data, pos)[0] + 4
    refs = [(pool[pool[owner]], pool[pool[nat][0]] + pool[pool[nat][1]], kind)
            for owner, nat, kind in raw_refs]
    return dict(name=pool[pool[this]], supers=supers, members=members, refs=refs, path=path)


def link_check(classes, shims):
    """生产类与驱动在常量池里引用的每个方法/字段，只要目标落在替身或生产类上，就必须能在运行期的类层次
    （替身 + 生产类 + java.lang.Object）里找到完全相同的描述符；否则运行期会 NoSuchMethodError。"""
    known = {}
    for directory in (shims, classes):
        for path in sorted(directory.rglob('*.class')):
            info = class_info(path)
            known[info['name']] = info
    problems, unverified, checked = [], 0, 0
    for owner in sorted(known.values(), key=lambda info: info['name']):
        if shims in owner['path'].parents:
            continue  # 替身不引用 Android 类，不需要核对
        for target, member, kind in owner['refs']:
            if target not in known:
                continue  # JDK 类或未替换的 android.jar 类：按真实类解析
            checked += 1
            queue, seen, state = [target], set(), 'missing'
            while queue:
                current = queue.pop()
                if current in seen:
                    continue
                seen.add(current)
                if current == 'java/lang/Object':
                    if member in OBJECT_MEMBERS[kind]:
                        state = 'found'
                        break
                    continue  # 沿另一条继承线继续找
                info = known.get(current)
                if info is None:
                    state = 'unverified'  # 这条线进入了 JDK 类，无法在这里核对
                    continue
                if member in info['members'][kind]:
                    state = 'found'
                    break
                queue.extend(info['supers'])
            if state == 'missing':
                problems.append('%s 引用 %s.%s（%s）没有同描述符的成员' % (owner['name'], target, member, kind))
            elif state == 'unverified':
                unverified += 1
    return problems, unverified, checked


def sha256(path):
    digest = hashlib.sha256()
    with open(path, 'rb') as handle:
        for block in iter(lambda: handle.read(1 << 20), b''):
            digest.update(block)
    return digest.hexdigest()


def tree_state(root, cap=400000):
    """只读快照：相对路径 → (大小, 修改时间纳秒)。"""
    state = {}
    base = str(root)
    for current, dirs, files in os.walk(base):
        dirs.sort()
        for name in sorted(files):
            path = os.path.join(current, name)
            info = os.stat(path, follow_symlinks=False)
            state[os.path.relpath(path, base).replace(os.sep, '/')] = (info.st_size, info.st_mtime_ns)
            if len(state) > cap:
                raise Failure('目录文件数超过上限: %s' % root)
    return state


def source_state(source):
    """参与构建的每个源文件的摘要，用来钉住“到底测的是哪一版”。"""
    files = {}
    lab = source / 'android/java' / PACKAGE
    for path in sorted(lab.glob('*.java')):
        files[path.relative_to(source).as_posix()] = sha256(path)
    for path in sorted((source / 'runtime/mg/src').glob('*')):
        if path.suffix in ('.cpp', '.h'):
            files[path.relative_to(source).as_posix()] = sha256(path)
    for relative in ('android/jni/bridge.cpp', 'android/AndroidManifest.xml'):
        if (source / relative).is_file():
            files[relative] = sha256(source / relative)
    return files


def show(path):
    try:
        return os.path.relpath(path, WORKSPACE).replace(os.sep, '/')
    except ValueError:
        return str(path)


def rel(path):
    """交给 MinGW 的路径一律相对工作区根：只含 ASCII，binutils 不必转写含中文的工作区路径。"""
    return os.path.relpath(path, WORKSPACE).replace(os.sep, '/')


def jdk_home():
    home = os.environ.get('JAVA_HOME')
    if home and (Path(home) / 'include' / 'jni.h').is_file():
        return Path(home)
    javac = shutil.which('javac')
    if javac:
        candidate = Path(javac).resolve().parent.parent
        if (candidate / 'include' / 'jni.h').is_file():
            return candidate
    raise Failure('找不到带 include/jni.h 的 JDK：请设置 JAVA_HOME')


class Runner:
    """每条命令与输出都写进日志文件，同时把命令和末尾几行回显到 stdout。"""

    def __init__(self, log):
        self.log = log

    def say(self, text=''):
        print(text, flush=True)
        self.log.write(text + '\n')
        self.log.flush()

    def keep(self, text):
        if text.strip():
            self.log.write(text)
            if not text.endswith('\n'):
                self.log.write('\n')
            self.log.flush()

    def tail(self, text, limit=3):
        lines = [line for line in text.strip().splitlines() if line.strip()]
        for line in lines[-limit:]:
            print('    ' + line[:220], flush=True)

    def run(self, argv, env, timeout, check=True, cwd=None):
        """执行一条命令；check=False 时即使退出码非零也返回输出，由调用方决定如何失败。"""
        argv = [str(arg) for arg in argv]
        self.say('$ ' + subprocess.list2cmdline(argv))
        try:
            done = subprocess.run(argv, cwd=str(cwd or WORKSPACE), env=env, stdin=subprocess.DEVNULL,
                                  stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
        except (OSError, subprocess.TimeoutExpired) as error:
            self.say('!! 无法执行: %s' % error)
            raise Failure('命令无法执行或超时: %s' % argv[0])
        text = done.stdout.decode('utf-8', errors='replace')
        self.keep(text)
        self.tail(text)
        if check and done.returncode != 0:
            lines = [line for line in text.strip().splitlines() if 'error' in line.lower() or '错误' in line][:6]
            raise Failure('命令退出码 %d（%s）%s' % (done.returncode, Path(argv[0]).name,
                                                  '：' + ' | '.join(line.strip()[:160] for line in lines) if lines else ''))
        return text


def compile_native(run, source, side, jdk, env):
    """与 tools/host.py 相同的优化级别：引擎源 -O3 -DNDEBUG，bridge.cpp -O2，静态链接。"""
    native = side / 'native'
    obj = native / 'obj'
    obj.mkdir(parents=True)
    if GENERATED_PROFILES.is_file():
        # 与 tools/host.py 生成的桌面 JNI 库用同一份章节指令表（只读取，不改）。
        shutil.copyfile(GENERATED_PROFILES, native / 'profiles.h')
        profiles = 'generated sha256=%s' % sha256(GENERATED_PROFILES)[:16]
    else:
        (native / 'profiles.h').write_text(PROFILES_H, encoding='ascii', newline='\n')
        profiles = 'builtin-mgOpcodes（build/generated/profiles.h 不存在，退回引擎内置的第一章指令表）'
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
        raise Failure('原生编译失败: ' + ', '.join(failed))
    dll = native / 'higu.dll'
    run.run([GXX, '-shared', '-static', '-o', rel(dll)] + [rel(obj / (name + '.o')) for name in MG_SOURCES + ['bridge']],
            env, BUILD_TIMEOUT)
    return dll, profiles


def build_agent(run, out, jdk, env):
    agent = out / 'agent'
    agent.mkdir()
    dll = agent / 'bench_agent.dll'
    run.run([GXX, '-std=c++17', '-O2', '-shared', '-static', '-I', str(jdk / 'include'),
             '-I', str(jdk / 'include/win32'), rel(TESTS / 'P24BenchAgent.cpp'), '-o', rel(dll)], env, BUILD_TIMEOUT)
    return dll


def build_java(run, source, side, jdk, env):
    shim_source, shims, classes = side / 'shim-source', side / 'shims', side / 'classes'
    for directory in (shim_source, shims, classes):
        directory.mkdir(parents=True)
    tree_key = PACKAGE + '/TreeData'
    written = []
    for key, text in sorted(stubs().items()):
        path = shim_source / (key + '.java')
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding='utf8', newline='\n')
        written.append(path)
    javac = [tool(jdk, 'javac'), '--release', '8', '-encoding', 'UTF-8', '-Xlint:-options', '-J-Duser.language=en',
             '-J-Dfile.encoding=UTF-8', '-J-Dstdout.encoding=UTF-8', '-J-Dstderr.encoding=UTF-8']
    # 1) 替身单独编译。
    run.run(javac + ['-d', shims] + [path for path in written if path != shim_source / (tree_key + '.java')], env,
            BUILD_TIMEOUT)
    lab = source / 'android/java' / PACKAGE
    production = [path for path in sorted(lab.glob('*.java')) if path.name != 'TreeData.java']
    if not production:
        raise Failure('生产 Java 目录为空: %s' % show(lab))
    # 2) 生产源码按 android.jar 原样编译；只有 SAF 的 TreeData 换成本地只读目录的替身。
    run.run(javac + ['-cp', SDK, '-d', classes] + production + [shim_source / (tree_key + '.java')], env, BUILD_TIMEOUT)
    # 3) 驱动按替身 API 编译。
    classpath = os.pathsep.join([str(shims), str(classes), str(SDK)])
    run.run(javac + ['-cp', classpath, '-d', classes, TESTS / 'P24Bench.java'], env, BUILD_TIMEOUT)
    # 4) 链接核对：生产代码按 android.jar 编译，运行期却由替身顶替；描述符对不上的引用在这里一次列全。
    problems, unverified, checked = link_check(classes, shims)
    run.say('BENCH link_check refs=%d problems=%d unverified=%d' % (checked, len(problems), unverified))
    if problems:
        raise Failure('生产类引用了替身里没有同描述符的成员（运行期会 NoSuchMethodError/NoSuchFieldError）: '
                      + ' | '.join(problems[:12]) + (' …共 %d 处' % len(problems) if len(problems) > 12 else ''))


def build_side(run, name, source, out, jdk, dll_override, env):
    side = out / name
    side.mkdir()
    (side / 'work').mkdir()
    before = source_state(source)
    if dll_override is None:
        dll, profiles = compile_native(run, source, side, jdk, env)
        origin = 'own-build（引擎 -O3 -DNDEBUG，bridge -O2，与 tools/host.py 的桌面 JNI 库同级）'
    else:
        dll = Path(dll_override).resolve()
        profiles = 'n/a'
        if not dll.is_file():
            raise Failure('指定的 DLL 不存在: %s' % dll)
        origin = 'external（调用方提供，未由本基准构建；两侧的优化级别可能不同）'
    if source_state(source) != before:
        raise Failure('%s 一侧的源码在原生构建期间发生变化，请重跑' % name)
    build_java(run, source, side, jdk, env)
    after = source_state(source)
    if after != before:
        raise Failure('%s 一侧的源码在 Java 构建期间发生变化，请重跑' % name)
    run.say('BENCH side=%s source=%s dll=%s origin=%s profiles=%s' % (name, show(source), show(dll), origin, profiles))
    return dict(side=side, dll=dll, origin=origin, profiles=profiles, sources=before, source_changed=False)


def extract(text):
    first, last = text.find('BENCH_JSON_BEGIN'), text.find('BENCH_JSON_END')
    if first < 0 or last < 0:
        raise Failure('驱动没有输出结果 JSON（缺少 BENCH_JSON 标记）')
    return json.loads(text[first + len('BENCH_JSON_BEGIN'):last])


def scenario_errors(result):
    errors = []
    for name, scenario in sorted((result.get('scenarios') or {}).items()):
        if scenario.get('error'):
            errors.append('%s: %s' % (name, scenario['error'].splitlines()[0]))
    atlas = result.get('atlas') or {}
    if atlas.get('error'):
        errors.append('atlas: %s' % atlas['error'].splitlines()[0])
    return errors or ['没有场景结果']


def run_side(run, name, built, data, agent, jdk, args, env, number):
    """一侧的第 number 遍：第 1 遍先冒烟再计时，之后每遍只计时；每遍都是独立 JVM。"""
    side = built['side']
    classpath = os.pathsep.join([str(side / 'shims'), str(side / 'classes'), str(SDK)])
    library = built['dll'].parent
    app = [MAIN, str(data), str(side / 'work'), '--rounds', args.rounds, '--warmup', args.warmup, '--frames', args.frames,
           '--step', args.step, '--ui-rounds', args.ui_rounds, '--ui-cycles', args.ui_cycles, '--ui-steady', args.ui_steady,
           '--stage', args.stage]
    if not args.decode:
        app.append('--no-decode')
    if args.only:
        app += ['--only', args.only]

    def jvm(extra):
        return ([tool(jdk, 'java'), '-Xms512m', '-Xmx512m', '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8',
                 '-Dstderr.encoding=UTF-8', '-Djava.io.tmpdir=' + str(tmp)] + extra + ['-agentpath:' + str(agent), '-Djava.library.path=' + str(library),
                                                        '-cp', classpath])
    # 桌面上的路径分隔符 accommodation：生产 Bridge 把 File.getPath() 交给引擎，Windows 上是反斜杠；引擎用 '/' 截取
    # 数据目录去读 tips.json，于是落到进程当前目录的 ./tips.json。把数据目录的 tips.json 原样复制到该侧的当前目录，
    # 提示列表才与手机上一致可用（否则两侧都没有“查看提示”入口）。
    cwd = side / 'cwd'
    cwd.mkdir(exist_ok=True)
    tips = data / 'tips.json'
    if tips.is_file():
        if not (cwd / 'tips.json').exists():
            shutil.copyfile(tips, cwd / 'tips.json')
        built['tips'] = 'copied sha256=%s' % sha256(cwd / 'tips.json')[:16]
    else:
        built['tips'] = '数据目录没有 tips.json'
    tmp = side / 'tmp'
    tmp.mkdir(exist_ok=True)
    smoke = None
    if number == 1:
        # 第一遍先在 -Xcheck:jni 下冒烟（与计时运行分开，检查开销不进入计时）。
        text = run.run(jvm(['-Xcheck:jni']) + app + ['--smoke'], env, RUN_TIMEOUT, check=False, cwd=cwd)
        smoke = extract(text)
        (side / 'result-smoke.json').write_text(json.dumps(smoke, ensure_ascii=False), encoding='utf8')
        bad = [line.strip() for line in text.splitlines()
               if 'WARNING in JNI' in line or 'FATAL ERROR in native method' in line]
        if bad:
            raise Failure('%s 的 -Xcheck:jni 报告问题: %s' % (name, ' | '.join(line[:160] for line in bad[:4])))
        if not smoke.get('ok'):
            raise Failure('%s 冒烟运行失败: %s' % (name, '; '.join(scenario_errors(smoke))))
    text = run.run(jvm([]) + app, env, RUN_TIMEOUT, check=False, cwd=cwd)
    result = extract(text)
    (side / ('result-pass%d.json' % number)).write_text(json.dumps(result, ensure_ascii=False), encoding='utf8')
    if not result.get('ok'):
        raise Failure('%s 计时运行失败: %s' % (name, '; '.join(scenario_errors(result))))
    return smoke, result


# ---- 统计 ----
def med(values):
    values = sorted(values)
    if not values:
        return float('nan')
    count = len(values)
    return values[count // 2] if count % 2 else (values[count // 2 - 1] + values[count // 2]) / 2


def pct(values, fraction):
    if not values:
        return float('nan')
    ordered = sorted(values)
    k = (len(ordered) - 1) * fraction
    low, high = math.floor(k), math.ceil(k)
    return float(ordered[low] if low == high else ordered[low] + (ordered[high] - ordered[low]) * (k - low))


def timing(values):
    return dict(p50=med(values), p95=pct(values, .95), max=max(values) if values else float('nan'), n=len(values),
                timing=True)


def loop_metrics(results, name, step_ms):
    rounds = [rnd for result in results
              for rnd in (result.get('scenarios', {}).get(name, {}).get('rounds') or [])]
    rows = [row for rnd in rounds for row in rnd['frames']]
    if not rows:
        return None
    active = [row for row in rows if row[C] > 0]
    drawn = [row for row in rows if row[DC] > 0]
    calls = sum(row[C] for row in rows)
    frames = len(rows)
    total = {}
    for rnd in rounds:
        for key, value in rnd.items():
            if key not in ('frames', 'end', 'openNs') and isinstance(value, (int, float)):
                total[key] = total.get(key, 0) + value
    longest = 0
    draw_intervals = []
    for rnd in rounds:
        run = 0
        previous_draw = None
        for frame, row in enumerate(rnd['frames']):
            run = run + 1 if row[UP] == 0 else 0
            longest = max(longest, run)
            if row[DC] > 0:
                if previous_draw is not None:
                    draw_intervals.append((frame - previous_draw) * step_ms)
                previous_draw = frame

    def per_frame(key):
        return total.get(key, 0) / frames

    medians = [med([sum(row[k] for k in (W, U, D, A)) / 1e3 for row in rnd['frames'] if row[C] > 0]) for rnd in rounds]
    simple = {
        'frames': (frames, '显示帧', None),
        'activeFrames': (len(active), '显示帧', None),
        'updatesPerFrame': (sum(row[UP] for row in rows) / frames, '引擎更新/显示帧', None),
        'noUpdateFrames': (sum(row[UP] == 0 for row in rows), '显示帧', None),
        'maxNoUpdateRun': (longest, '连续显示帧', None),
        'jniCallsPerFrame': (calls / frames, '调用/显示帧', True),
        'bytesPerFrame': (sum(row[B] for row in rows) / frames, '字节/显示帧', True),
        'bytesPerCallP50': (med([row[B] / row[C] for row in active]), '字节/JNI调用', None),
        'identicalFraction': (sum(row[S] for row in rows) / calls if calls else 0, '占JNI调用', None),
        'drawsPerFrame': (len(drawn) / frames, '次/显示帧', True),
        'invalidatePerFrame': (per_frame('invalidateCalls'), '次/显示帧', True),
        'drawCallsPerFrame': (sum(row[DC] for row in rows) / frames, '次/显示帧', True),
        'drawCallsPerDraw': (sum(row[DC] for row in drawn) / len(drawn) if drawn else 0, '次/onDraw', None),
        'newInterfacesPerFrame': (per_frame('newInterfaces'), '个/显示帧', True),
        'parsesPerFrame': (per_frame('parses'), '次/显示帧', True),
        'jsonGetsPerFrame': (per_frame('jsonGets'), '次/显示帧', True),
        'layoutsBuilt': (total.get('layoutsBuilt', 0), '次', None),
        'allocPerActiveFrame': (med([sum(row[k] for k in (AW, AU, AD, AA)) for row in active]), '字节/活动帧', True),
        'allocWorker': (med([row[AW] for row in active]), '字节/活动帧', True),
        'allocUi': (med([row[AU] for row in active]), '字节/活动帧', True),
        'allocDraw': (med([row[AD] for row in drawn]), '字节/绘制帧', True),
        'decodes': (total.get('decodes', 0), '次', None),
        'imageOpens': (total.get('imageOpens', 0), '次', None),
        'soundsStarted': (total.get('soundsStarted', 0), '次', None),
        'safResolves': (total.get('safResolves', 0), '次', None),
        'touchDowns': (total.get('touchDowns', 0), '次', None),
        'inputDrops': (total.get('inputDrops', 0), '次（生产自计数）', True),
        'textMeasuresPerFrame': (per_frame('textMeasures'), '次/显示帧', True),
        'colorFiltersPerFrame': (per_frame('colorFilters'), '个/显示帧', True),
        'sessionOpenUs': (med([rnd.get('openNs', 0) for rnd in rounds]) / 1e3, '微秒（原生会话打开）', True),
    }
    timed = {
        'workerUs': ([row[W] / 1e3 for row in active], '微秒/活动帧：游戏队列', True),
        'nativeUs': ([row[N] / 1e3 for row in active], '微秒/活动帧：其中原生 frame()', True),
        'uiUs': ([row[U] / 1e3 for row in active], '微秒/活动帧：UI队列', True),
        'drawUs': ([row[D] / 1e3 for row in drawn], '微秒/绘制帧：onDraw', True),
        'frameUs': ([sum(row[k] for k in (W, U, D, A)) / 1e3 for row in active], '微秒/活动帧：游戏/UI/绘制/节拍耗时之和', True),
        'drawIntervalMs': (draw_intervals, '毫秒：固定节拍下同一轮相邻绘制间隔', True),
    }
    metrics = dict((key, dict(value=value, unit=unit, lower=lower)) for key, (value, unit, lower) in simple.items())
    for key, (values, unit, lower) in timed.items():
        entry = timing(values)
        entry.update(unit=unit, lower=lower)
        metrics[key] = entry
    metrics['_medians'] = medians
    if name == 'typing_hold100':
        metrics.update(typing_hold_metrics([rnd['typingHold'] for rnd in rounds]))
    return metrics


def typing_hold_metrics(windows):
    count = len(windows)

    def average(key):
        return sum(window[key] for window in windows) / count

    simple = {
        'holdWindows': (count, '次完整按住'),
        'holdFrames': (sum(window['frames'] for window in windows), '松手前显示帧（合计）'),
        'holdElapsedMs': (average('elapsedMs'), '固定节拍毫秒/按住'),
        'holdLogicMs': (average('logicMs'), 'JNI 更新实参毫秒/按住'),
        'holdRemainingGlyphs': (min(window['remainingGlyphs'] for window in windows), '按下时未显示字符（最小值）'),
        'holdNewGlyphs': (average('newGlyphs'), '新提交绘制字符/按住'),
        'holdGlyphFrames': (average('glyphFrames'), '有新字符的显示帧/按住'),
        'holdDrawFrames': (average('drawFrames'), '发生绘制的显示帧/按住'),
        'holdUpdates': (average('updates'), 'JNI 更新调用/按住'),
        'holdUpdateFrames': (average('updateFrames'), '有 JNI 更新的显示帧/按住'),
        'holdMaxNoUpdateRun': (max(window['maxNoUpdateRun'] for window in windows), '单个按住窗口内连续显示帧（最大值）'),
        'holdControlNewGlyphs': (average('controlNewGlyphs'), '空手对照新提交绘制字符/窗口'),
        'holdUpClicks': (average('upClicks'), '松手后点击调用/按住'),
    }
    return {key: dict(value=value, unit=unit, lower=None) for key, (value, unit) in simple.items()}


def ui_metrics(results, name):
    rounds = [rnd for result in results
              for rnd in (result.get('scenarios', {}).get(name, {}).get('rounds') or [])]
    if not rounds:
        return None
    cycles = sum(rnd['cycles'] for rnd in rounds)
    steady = max(1, rounds[0]['steadyPerCycle'])

    def per_cycle(key):
        return sum(rnd[key] for rnd in rounds) / cycles

    def column(key, scale=1):
        return [value / scale for rnd in rounds for value in rnd[key]]

    kinds = {}
    for label in ('openKinds', 'steadyKinds'):
        merged = {}
        for rnd in rounds:
            for key, value in rnd[label].items():
                merged[key] = merged.get(key, 0) + value
        kinds[label] = merged
    simple = {
        'cycles': (cycles, '次进入', None),
        'entries': (med([value for rnd in rounds for value in rnd['entries']]), '项/界面', None),
        'openAlloc': (med(column('openAlloc')), '字节/次进入', True),
        'openCalls': (med(column('openCalls')), '次/首次绘制', None),
        'openBlits': (per_cycle('openBlits'), '次/次进入', None),
        'openBlitArea': (per_cycle('openBlitArea'), '像素²/次进入', None),
        'openTextChars': (per_cycle('openTextChars'), '字符/次进入', None),
        'steadyAlloc': (med(column('steadyAlloc')), '字节/次刷新', True),
        'steadyCalls': (med(column('calls')), '次/次绘制', None),
        'steadyBlits': (per_cycle('steadyBlits') / steady, '次/次绘制', None),
        'steadyBlitArea': (per_cycle('steadyBlitArea') / steady, '像素²/次绘制', None),
        'steadyTextChars': (per_cycle('steadyTextChars') / steady, '字符/次绘制', None),
    }
    total_open = [(o + d) / 1e3 for rnd in rounds for o, d in zip(rnd['openNs'], rnd['openDrawNs'])]
    timed = {
        'openUs': (column('openNs', 1e3), '微秒/次进入：从点击到界面组合完成', True),
        'openDrawUs': (column('openDrawNs', 1e3), '微秒/次进入：首次绘制（含点击期间为看清界面多画的帧）', True),
        'openTotalUs': (total_open, '微秒/次进入：openUs+openDrawUs', True),
        'refreshUs': (column('refreshNs', 1e3), '微秒/次刷新：refresh()', True),
        'steadyDrawUs': (column('drawNs', 1e3), '微秒/次绘制：onDraw', True),
    }
    metrics = dict((key, dict(value=value, unit=unit, lower=lower)) for key, (value, unit, lower) in simple.items())
    for key, (values, unit, lower) in timed.items():
        entry = timing(values)
        entry.update(unit=unit, lower=lower)
        metrics[key] = entry
    metrics['_medians'] = [med(rnd['openNs']) for rnd in rounds]
    metrics['_kinds'] = kinds
    return metrics


def f3(value):
    if isinstance(value, float):
        if math.isnan(value):
            return 'nan'
        return '%.1f' % value if abs(value) >= 100 else '%.3f' % value
    return str(value)


def delta(before, after):
    return (after - before) / before * 100 if before else float('nan')


def verdict(baseline, current):
    """按每轮中位数判断：两侧的轮间范围不重叠才算更快或更慢，否则记为噪声。"""
    low, high = baseline.get('_medians') or [], current.get('_medians') or []
    if not low or not high:
        return 'n/a'
    if max(high) < min(low):
        return '更快'
    if min(high) > max(low):
        return '更慢'
    return '噪声内（轮间范围重叠）'


def compare(run, name, baseline, current):
    """逐项列出两侧的值；两侧都有时给出差值与判定，只有一侧时只列值、明确写明未对照。"""
    sides = [(label, metrics) for label, metrics in (('baseline', baseline), ('current', current))
             if metrics is not None]
    if not sides:
        run.say('BENCH scenario=%s 没有数据' % name)
        return
    single = len(sides) == 1
    if single:
        run.say('BENCH scenario=%s 只有 %s 一侧的数据，未做对照' % (name, sides[0][0]))
    first = sides[0][1]
    if 'cycles' in first:
        run.say('BENCH scenario=%s 分母：进入/退出次数 %s'
                % (name, ' '.join('%s=%s' % (label, f3(m['cycles']['value'])) for label, m in sides)))
    else:
        run.say('BENCH scenario=%s 分母：显示帧 %s；轮数 %s'
                % (name, ' '.join('%s=%s' % (label, f3(m['frames']['value'])) for label, m in sides),
                   ' '.join('%s=%d' % (label, len(m['_medians'])) for label, m in sides)))
    if 'holdWindows' in first:
        run.say('BENCH scenario=%s 按住分母：%s。只统计 DOWN 后、UP 前的显示节拍。'
                '空手对照每个 JVM 一次，字符数取生产 onDraw 提交的可见前缀。'
                '逻辑毫秒是实际送入 JNI 更新的 dt 总和，固定节拍和主机耗时均不能推导手机帧率。'
                % (name, ' '.join('%s=%d 窗口/%d 帧' % (label, m['holdWindows']['value'], m['holdFrames']['value'])
                                  for label, m in sides)))
    for key in first:
        if key.startswith('_') or any(key not in metrics for _, metrics in sides):
            continue
        if first[key].get('timing'):
            cells = ['%s=%s/%s/%s(n=%s)' % (label, f3(metrics[key]['p50']), f3(metrics[key]['p95']),
                                            f3(metrics[key]['max']), metrics[key]['n']) for label, metrics in sides]
            line = 'BENCH   %s.%s [%s] p50/p95/max %s' % (name, key, first[key]['unit'], ' '.join(cells))
            if not single:
                line += ' Δp50=%+.1f%%' % delta(first[key]['p50'], sides[1][1][key]['p50'])
        else:
            cells = ['%s=%s' % (label, f3(metrics[key]['value'])) for label, metrics in sides]
            line = 'BENCH   %s.%s [%s] %s' % (name, key, first[key]['unit'], ' '.join(cells))
            if not single:
                line += ' Δ=%+.1f%%' % delta(first[key]['value'], sides[1][1][key]['value'])
        run.say(line)
    if '_kinds' in first:
        for label in ('openKinds', 'steadyKinds'):
            names = sorted(set(sum([list(metrics['_kinds'][label]) for _, metrics in sides], [])))
            pairs = ['%s=%s' % (kind, '/'.join(f3(metrics['_kinds'][label].get(kind, 0)) for _, metrics in sides))
                     for kind in names if any(metrics['_kinds'][label].get(kind, 0) for _, metrics in sides)]
            run.say('BENCH   %s.%s（绘制调用种类，按 baseline/current 顺序） %s' % (name, label, ' '.join(pairs)))
    cells = ['%s=%s' % (label, [round(value, 1) for value in metrics['_medians']]) for label, metrics in sides]
    if single:
        run.say('BENCH   %s.roundMediansUs（微秒，游戏/UI/绘制/节拍耗时之和每活动帧） %s' % (name, ' '.join(cells)))
    else:
        run.say('BENCH   %s.roundMediansUs（微秒，游戏/UI/绘制/节拍耗时之和每活动帧） %s 判定=%s'
                % (name, ' '.join(cells), verdict(first, sides[1][1])))


def parse_args(argv):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--data', type=Path, required=True, help='第一章 HigurashiEp01_Data 目录（只读）')
    parser.add_argument('--baseline', type=Path, required=True,
                        help='P2.3 回退快照目录，例如 higu-runtime/build/rollback-p23-ec232638（只读）')
    parser.add_argument('--out-root', type=Path, default=BUILD, help='新隔离目录的父目录，必须位于 higu-runtime/build 之下')
    parser.add_argument('--passes', type=int, default=1, help='每个源码版本各跑几遍计时（两侧交替先后）')
    parser.add_argument('--rounds', type=int, default=5, help='循环类场景每遍的测量轮数（另有一轮整体丢弃的预热）')
    parser.add_argument('--warmup', type=int, default=60, help='每轮先丢弃的显示帧数')
    parser.add_argument('--step', type=int, default=16, help='固定逻辑步长，即显示帧间隔（毫秒）')
    parser.add_argument('--frames', type=int, default=300, help='每轮测量的显示帧数')
    parser.add_argument('--ui-rounds', type=int, default=2, help='界面类场景每遍的测量轮数')
    parser.add_argument('--ui-cycles', type=int, default=30, help='界面类场景每轮的进入/退出次数')
    parser.add_argument('--ui-steady', type=int, default=20, help='界面类场景每次进入后的刷新+绘制次数')
    parser.add_argument('--stage', default='2400x1080@3', help='舞台像素尺寸与密度，例如 2400x1080@3')
    parser.add_argument('--only', default='', help='只跑这些场景，逗号分隔')
    parser.add_argument('--side', choices=('both', 'baseline', 'current'), default='both',
                        help='只构建并运行一侧（隔离局测用）；默认两侧对照')
    parser.add_argument('--no-decode', dest='decode', action='store_false',
                        help='位图首次打开只读文件头，不做真实解码')
    parser.add_argument('--current-dll', type=Path, help='当前侧改用现成的 JNI 库，例如 build/jni-test/higu.dll')
    parser.add_argument('--baseline-dll', type=Path, help='基线侧改用现成的 JNI 库')
    args = parser.parse_args(argv)
    if min(args.passes, args.rounds, args.warmup, args.frames, args.ui_rounds, args.ui_cycles, args.ui_steady, args.step) < 1:
        parser.error('--passes/--rounds/--warmup/--frames/--ui-*/--step 都必须不小于 1')
    return args


def main(argv=None):
    args = parse_args(argv)
    try:
        out_root = args.out_root.resolve()
        if out_root != BUILD.resolve() and BUILD.resolve() not in out_root.parents:
            raise Failure('--out-root 必须位于 higu-runtime/build 之下')
        data, baseline = args.data.resolve(), args.baseline.resolve()
        if any(out_root == source or source in out_root.parents for source in (data, baseline)):
            raise Failure('--out-root 必须与只读数据及基线目录隔离')
        if not (data / 'StreamingAssets').is_dir():
            raise Failure('--data 不是第一章数据目录（缺 StreamingAssets）: %s' % data)
        for needed in ('android/jni/bridge.cpp', 'runtime/mg/src/game.cpp', 'android/java/%s/Bridge.java' % PACKAGE):
            if not (baseline / needed).is_file():
                raise Failure('--baseline 不是源码快照（缺 %s）: %s' % (needed, baseline))
        if not SDK.is_file():
            raise Failure('找不到 android.jar: %s' % SDK)
        if not Path(GXX).is_file():
            raise Failure('找不到 MinGW g++: %s' % GXX)
        jdk = jdk_home()
        out_root.mkdir(parents=True, exist_ok=True)
        out = out_root / ('p24-bench-%s-%s' % (time.strftime('%Y%m%d-%H%M%S'), secrets.token_hex(3)))
        out.mkdir()  # 每次新建，绝不复用
        env = dict(os.environ)
        env['PATH'] = MINGW + os.pathsep + env.get('PATH', '')  # 供 g++ 及其 cc1plus/ld 运行时找同目录 DLL
    except Failure as error:
        print('BENCH result=FAIL 原因=%s' % error, flush=True)
        return 1
    except KeyboardInterrupt:
        print('BENCH result=FAIL 原因=用户中断', flush=True)
        return 130
    except Exception as error:  # 参数检查阶段的意外错误：非零退出并说明原因
        print('BENCH result=FAIL 原因=参数检查意外错误 %s: %s' % (type(error).__name__, error), flush=True)
        return 1
    # 日志保持打开期间汇报结果：失败时也一定写出 BENCH result=FAIL 与日志路径。
    with open(out / 'bench.log', 'x', encoding='utf8') as log:
        run = Runner(log)
        try:
            return work(run, out, data, baseline, jdk, env, args)
        except Failure as error:
            run.say('BENCH result=FAIL 原因=%s' % error)
        except KeyboardInterrupt:
            run.say('BENCH result=FAIL 原因=用户中断')
        except Exception as error:  # 意外错误同样非零退出，并把 traceback 留在日志里
            import traceback
            run.keep(traceback.format_exc())
            run.say('BENCH result=FAIL 原因=意外错误 %s: %s' % (type(error).__name__, error))
        run.say('BENCH log=%s' % show(out / 'bench.log'))
        run.say('BENCH result_json=%s' % show(out / 'result.json') if (out / 'result.json').is_file() else 'BENCH result_json=（未生成）')
        run.say('BENCH out=%s' % show(out))
        return 1


def work(run, out, data, baseline, jdk, env, args):
    started = time.strftime('%Y-%m-%d %H:%M:%S')
    run.say('BENCH start out=%s time=%s' % (show(out), started))
    run.say('BENCH inputs data=%s baseline=%s current=%s' % (show(data), show(baseline), show(ROOT)))
    run.say('BENCH parameters passes=%d rounds=%d warmup=%d frames=%d stepMs=%d stage=%s decode=%s'
            % (args.passes, args.rounds, args.warmup, args.frames, args.step, args.stage, args.decode))
    failures = []
    before = {'data': tree_state(data), 'baseline': tree_state(baseline)}
    agent = build_agent(run, out, jdk, env)
    run.say('BENCH sides=%s%s' % (args.side, '（只跑一侧，不做对照）' if args.side != 'both' else ''))
    overrides = {'baseline': args.baseline_dll, 'current': args.current_dll}
    sides = ('baseline', 'current') if args.side == 'both' else (args.side,)
    built = {}
    for name in sides:
        try:
            built[name] = build_side(run, name, baseline if name == 'baseline' else ROOT, out, jdk, overrides[name], env)
        except Failure as error:
            failures.append('%s 构建: %s' % (name, error))
            run.say('BENCH side=%s 构建失败: %s' % (name, error))
    passes = dict((name, []) for name in sides)
    smoke = {}
    if len(built) == len(sides):
        # 每遍一个独立 JVM，两侧交替先后，减少温度与漂移对一侧的偏向。
        for number in range(1, args.passes + 1):
            order = ('baseline', 'current') if number % 2 else ('current', 'baseline')
            for name in order:
                if name not in built:
                    continue
                try:
                    first, result = run_side(run, name, built[name], data, agent, jdk, args, env, number)
                    if number == 1:
                        smoke[name] = first
                    passes[name].append(result)
                except Failure as error:
                    failures.append('%s 运行: %s' % (name, error))
                    run.say('BENCH side=%s 运行失败: %s' % (name, error))
    after = {'data': tree_state(data), 'baseline': tree_state(baseline)}
    for label in ('data', 'baseline'):
        if before[label] != after[label]:
            failures.append('%s 目录在运行期间发生变化（本基准应当只读）' % label)
    report = dict(started=started, finished=time.strftime('%Y-%m-%d %H:%M:%S'), note=NOTE,
                  data=show(data), baseline=show(baseline), current=show(ROOT),
                  parameters=dict(passes=args.passes, rounds=args.rounds, warmup=args.warmup, frames=args.frames,
                                  stepMs=args.step, stage=args.stage, decode=args.decode, uiRounds=args.ui_rounds,
                                  uiCycles=args.ui_cycles, uiSteady=args.ui_steady),
                  sides={}, metrics={})
    for name, side in built.items():
        report['sides'][name] = dict(source=show(baseline if name == 'baseline' else ROOT), dll=show(side['dll']),
                                     dllSha256=sha256(side['dll']), dllOrigin=side['origin'], profiles=side['profiles'],
                                     tips=side.get('tips', ''),
                                     sources=side['sources'],
                                     passes=len(passes[name]),
                                     environment=(passes[name] or [smoke.get(name) or {}])[0].get('environment', {}),
                                     atlas=(passes[name] or [smoke.get(name) or {}])[0].get('atlas', {}))
        run.say('BENCH side=%s environment %s atlas=%s'
                % (name, ' '.join('%s=%s' % item for item in sorted(report['sides'][name]['environment'].items())),
                   ' '.join('%s=%s' % item for item in sorted(report['sides'][name]['atlas'].items())) or 'n/a'))
        atlas = report['sides'][name]['atlas']
        if atlas.get('present'):
            run.say('BENCH side=%s atlas 界面图集 UiAtlas.load：冷加载=%s ms 缓存加载=%s ms 图片=%s 张（只在本侧源码带 UiAtlas 时存在）'
                    % (name, f3(atlas.get('coldNs', 0) / 1e6), f3(atlas.get('warmNs', 0) / 1e6), atlas.get('images')))
    only = [name for name in SCENARIOS if not args.only or name in args.only.split(',')]
    if 'typing_hold100' in only:
        controls = {(hold['start'], hold['controlVisible'])
                    for results in passes.values() for result in results
                    for rnd in result['scenarios']['typing_hold100']['rounds'] for hold in (rnd['typingHold'],)}
        if len(controls) > 1:
            failures.append('typing_hold100 打字起点或空手可见前缀轨迹不一致：' + repr(sorted(controls)))
        elif controls:
            start, visible = next(iter(controls))
            run.say('BENCH typing_hold100 同一起点 %s 空手可见前缀=%s' % (start, visible))
    for name in only:
        metrics, checks = {}, {}
        for side in sides:
            results = passes[side]
            if not results:
                continue
            metrics[side] = (ui_metrics(results, name) if name.startswith('ui_')
                             else loop_metrics(results, name, args.step))
            checks[side] = results[0].get('scenarios', {}).get(name, {}).get('checks', 0)
        report['metrics'][name] = dict((side, dict((key, value) for key, value in value.items() if not key.startswith('_')))
                                       for side, value in metrics.items() if value is not None)
        compare(run, name, metrics.get('baseline'), metrics.get('current'))
        run.say('BENCH   %s.assertionsPassed（两侧各自通过的断言数） %s'
                % (name, ' '.join('%s=%s' % (side, checks.get(side, 'n/a')) for side in ('baseline', 'current')
                                  if side in sides)))
    changed = {name: source_state(baseline if name == 'baseline' else ROOT) != built[name]['sources']
               for name in built}
    for name, moved in changed.items():
        if moved:
            report['sides'][name]['sourceChangedAfterBuild'] = True
            run.say('BENCH side=%s 源码在构建之后又有改动（已构建的产物不受影响，但结果对应的是构建时的那一版）' % name)
    (out / 'result.json').write_text(json.dumps(report, ensure_ascii=False, indent=1), encoding='utf8')
    ok = not failures
    run.say('BENCH 说明：%s' % NOTE)
    if failures:
        run.say('BENCH result=FAIL')
        for item in failures:
            run.say('BENCH failure=%s' % item)
    else:
        run.say('BENCH result=PASS')
    run.say('BENCH out=%s' % show(out))
    run.say('BENCH log=%s' % show(out / 'bench.log'))
    run.say('BENCH result_json=%s' % show(out / 'result.json'))
    for name in built:
        run.say('BENCH %s_side_dir=%s' % (name, show(out / name)))
    return 0 if ok else 1


if __name__ == '__main__':
    sys.exit(main())
