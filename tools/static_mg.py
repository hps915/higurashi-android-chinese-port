"""Independently validate MGSC v1 streams and merged chapter targets."""
import argparse
import csv
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import struct
import sys

ROOT = Path(__file__).resolve().parents[1]
EXPECTED_DLLS = '''39ff63420d53a7f494659e9787de1ff8f53d4c5ede1ceb002125b31a810c64be
8948b6d49881f0237d5d7739718c8c80f408f36b115627a4f58d601ec3e8ae23
2edcb0faf8c4d86a53e34af98c102535c56760d883dbdc8c09aed4576cc60e73
3ad3b2b18fd20b6c1f11141540797f1fdd75d395994fbc583571c5ec2f65c0fe
f94c1be93c8485af85d180c3ba7e1ebb494f11c56a8fe32edd17dd57f617c177
31cd2e060c40a39a7e1266cfac2e72ada5a04f1ef9629accad73659e563db224
098bbce3a81fa49576eb117fd220b9d19701c7593083828c8429b6275df22bba
8a22dd1e89c5c81762618be0901dfa9f0f32c9813d6ce9bc053503a24e3ea4ad'''.split()


class StaticError(ValueError):
    pass


def digest(data):
    return hashlib.sha256(data).hexdigest()


class Reader:
    def __init__(self, data, pos=0):
        self.data = data
        self.pos = pos

    def take(self, size):
        if size < 0 or self.pos + size > len(self.data):
            raise StaticError(f'truncated stream at {self.pos} (need {size} bytes)')
        value = self.data[self.pos:self.pos + size]
        self.pos += size
        return value

    def i16(self):
        return struct.unpack('<h', self.take(2))[0]

    def i32(self):
        return struct.unpack('<i', self.take(4))[0]

    def u8(self):
        return self.take(1)[0]

    def bstr(self):
        length = 0
        shift = 0
        for _ in range(5):
            byte = self.u8()
            length |= (byte & 0x7f) << shift
            if byte < 0x80:
                if length > len(self.data) - self.pos:
                    raise StaticError(f'string length {length} exceeds remaining stream')
                try:
                    result = self.take(length).decode('utf-8', errors='strict')
                except UnicodeDecodeError as exc:
                    raise StaticError(f'invalid UTF-8 string at {self.pos - length}') from exc
                return result
            shift += 7
        raise StaticError(f'invalid 7-bit string length at {self.pos}')


class Scanner:
    def __init__(self, data, profile, stem, source, chapter):
        self.data = data
        self.profile = profile
        self.stem = stem
        self.source = source
        self.chapter = chapter
        self.ops = []
        self.calls = []
        self.commands = []
        self.strings = 0
        self.values = 0
        self.current_line = None
        self.reader, self.blocks, self.lines = self.header()

    def header(self):
        if len(self.data) < 20 or self.data[:4] != b'MGSC':
            raise StaticError('bad or truncated MGSC header')
        version, nblocks, nlines, data_len = struct.unpack_from('<4i', self.data, 4)
        if version != 1:
            raise StaticError(f'unsupported MGSC version {version}')
        if min(nblocks, nlines, data_len) < 0:
            raise StaticError('negative header count or data length')
        if nblocks > (len(self.data) - 20) // 5 or nlines > (len(self.data) - 20) // 4:
            raise StaticError('header table count exceeds file size')
        reader = Reader(self.data, 20)
        blocks = {}
        for _ in range(nblocks):
            name = reader.bstr()
            offset = reader.i32()
            if name in blocks:
                raise StaticError(f'duplicate block {name!r}')
            blocks[name] = offset
        lines = [reader.i32() for _ in range(nlines)]
        if data_len != len(self.data) - reader.pos:
            raise StaticError(f'data length mismatch: header {data_len}, actual {len(self.data) - reader.pos}')
        reader.data = self.data[reader.pos:]
        reader.pos = 0
        return reader, blocks, lines

    def location(self, offset):
        block = None
        for name, start in sorted(self.blocks.items(), key=lambda item: item[1]):
            if start > offset:
                break
            block = name
        linenum = None
        for number, start in enumerate(self.lines):
            if start > offset:
                break
            linenum = number
        return block, linenum

    def value(self, depth=0):
        if depth > 128:
            raise StaticError(f'nested value depth exceeded at {self.reader.pos}')
        self.values += 1
        pos = self.reader.pos
        kind = self.reader.i16()
        if kind == 1:
            return ('null', None)
        if kind == 2:
            return ('int', self.reader.i32())
        if kind == 3:
            self.strings += 1
            return ('string', self.reader.bstr())
        if kind == 4:
            value = self.reader.u8()
            if value not in (0, 1):
                raise StaticError(f'invalid bool {value} at {pos}')
            return ('bool', value)
        if kind == 5:
            return ('var', self.reference(depth + 1))
        if kind == 6:
            number = self.reader.i16()
            return ('op', self.operation(number, depth + 1))
        if kind == 8:
            math_type = self.reader.i16()
            if math_type not in range(11):
                raise StaticError(f'unknown math opcode {math_type} at {pos}')
            left = self.value(depth + 1)
            right = self.value(depth + 1)
            return ('math', (math_type, left, right))
        raise StaticError(f'unknown BGI value type {kind} at {pos}')

    def reference(self, depth):
        if depth > 128:
            raise StaticError(f'reference depth exceeded at {self.reader.pos}')
        name = self.reader.bstr()
        member = self.value(depth + 1)
        has_ref = self.reader.u8()
        if has_ref not in (0, 1):
            raise StaticError(f'invalid reference flag {has_ref} at {self.reader.pos - 1}')
        return (name, member, self.reference(depth + 1) if has_ref else None)

    def operation(self, number, depth=0):
        spec = self.profile.get(number)
        if spec is None:
            raise StaticError(f'unknown opcode {number} at {self.reader.pos - 2}')
        pos = self.reader.pos - 2
        block, line = self.location(pos)
        record = dict(chapter=self.chapter, id=number, name=spec['name'], signature=spec['signature'],
                      file=self.source, stem=self.stem, offset=pos, block=block, line=self.current_line)
        self.ops.append(record)
        params = [self.value(depth + 1) for _ in spec['signature']]
        self.record_call(record, params)
        return (record, params)

    def record_call(self, record, params):
        name = record['name']
        targets = {'CallScript': (0, 'main'), 'JumpScript': (0, 'main'),
                   'CallSection': (None, 0), 'JumpSection': (None, 0),
                   'ShiftSection': (None, 0), 'ModCallScriptSection': (0, 1),
                   'JumpScriptSection': (0, 1)}
        if name not in targets:
            return
        script_index, section_index = targets[name]
        script = self.stem if script_index is None else (
            params[script_index][1] if script_index < len(params) and params[script_index][0] == 'string' else None)
        section = section_index if isinstance(section_index, str) else (
            params[section_index][1] if section_index < len(params) and params[section_index][0] == 'string'
            else None)
        record_location = dict(chapter=self.chapter, file=self.source, stem=self.stem,
                               offset=record['offset'], block=record['block'], line=record['line'],
                               kind=name, script=script, section=section)
        if script is None or section is None:
            record_location['dynamic'] = True
        self.calls.append(record_location)

    def scan(self):
        r = self.reader
        while r.pos < len(r.data):
            start = r.pos
            command = r.i16()
            event = dict(offset=start, command=command)
            if command == 0:
                pass
            elif command == 1:
                self.current_line = r.i32()
                event['line'] = self.current_line
            elif command == 2:
                number = r.i16()
                record, params = self.operation(number)
                event['operation'] = record
                event['params'] = params
            elif command == 3:
                event['condition'] = self.value()
                event['jump'] = r.i32()
            elif command == 4:
                event['decl_type'] = r.bstr()
                event['decl_name'] = r.bstr()
                event['decl_value'] = self.value()
            elif command == 5:
                event['lhs'] = self.value()
                if event['lhs'][0] != 'var':
                    raise StaticError(f'assignment lhs is not a variable at {start}')
                event['rhs'] = self.value()
            elif command == 6:
                event['jump'] = r.i32()
            else:
                raise StaticError(f'unknown command {command} at {start}')
            event['end'] = r.pos
            self.commands.append(event)
        boundaries = {event['offset'] for event in self.commands}
        boundaries.add(len(r.data))
        for name, offset in self.blocks.items():
            if offset not in boundaries or offset >= len(r.data):
                raise StaticError(f'block {name!r} offset {offset} is not an instruction boundary')
        for index, offset in enumerate(self.lines):
            if offset not in boundaries or offset >= len(r.data):
                raise StaticError(f'line {index} offset {offset} is not an instruction boundary')
        for event in self.commands:
            if 'jump' in event and event['jump'] not in boundaries:
                raise StaticError(f'jump at {event["offset"]} targets non-boundary {event["jump"]}')
        if not self.blocks or self.blocks.get('main') is None:
            raise StaticError('missing main block')
        if self.blocks['main'] not in boundaries:
            raise StaticError('main block is not at an instruction boundary')
        return dict(commands=len(self.commands), operations=self.ops, calls=self.calls,
                    nested_values=self.values, strings=self.strings,
                    blocks=self.blocks, lines=len(self.lines), data_bytes=len(r.data))


def merged_files(streaming, episode):
    priority = (['CompiledChineseScripts', 'CompiledUpdateScripts', 'CompiledScripts']
                if episode < 8 else ['CompiledUpdateScripts', 'CompiledScripts'])
    selected = {}
    for directory in priority:
        root = streaming / directory
        if not root.is_dir():
            continue
        for path in sorted(root.iterdir(), key=lambda p: p.name.casefold()):
            if path.is_file() and path.suffix.casefold() == '.mg':
                stem = path.stem.casefold()
                if stem in selected:
                    continue
                selected[stem] = (path, f'{directory}/{path.name}')
    return selected


def load_profile(profile_dir, episode, dll_path):
    metadata = json.loads((profile_dir / f'ep{episode:02}.json').read_text(encoding='utf-8'))
    raw_dll = dll_path.read_bytes()
    actual = digest(raw_dll)
    if actual != metadata['dll_sha256'] or actual != EXPECTED_DLLS[episode - 1]:
        raise StaticError(f'ep{episode:02}: DLL fingerprint differs from pinned profile')
    if metadata['chapter'] != episode or metadata['mgsc_version'] != 1:
        raise StaticError(f'ep{episode:02}: invalid profile metadata')
    tsv_path = profile_dir / f'ep{episode:02}.tsv'
    raw_tsv = tsv_path.read_bytes()
    if digest(raw_tsv) != metadata['profile_sha256']:
        raise StaticError(f'ep{episode:02}: profile TSV fingerprint mismatch')
    with tsv_path.open(encoding='utf-8', newline='') as stream:
        rows = list(csv.DictReader(stream, delimiter='\t'))
    profile = {}
    for row in rows:
        number = int(row['id'])
        if number in profile or any(c not in 'isvb' for c in row['signature']):
            raise StaticError(f'ep{episode:02}: invalid profile row {number}')
        profile[number] = dict(name=row['name'], signature=row['signature'])
    return profile, metadata


def full_names(profile, metadata):
    names = {item['name']: dict(name=item['name'], id=number, signature=item['signature'])
             for number, item in profile.items()}
    names.update(metadata['runtime_names'])
    names['NullOp'] = dict(name='NullOp', id=-1, signature='')
    return names


def check_targets(scanned, calls, episode):
    missing = []
    dynamic = []
    verified = 0
    for call in calls:
        if call.get('dynamic'):
            dynamic.append(call)
            continue
        target = scanned.get(call['script'].casefold())
        if target is None:
            missing.append(dict(**call, error='script missing from selected chapter set'))
        elif call['section'] not in target['blocks']:
            missing.append(dict(**call, error='section missing from target script'))
        else:
            verified += 1
    if missing:
        first = missing[0]
        raise StaticError(f'ep{episode:02} {first["file"]}:{first["offset"]} {first["kind"]} '
                          f'{first["script"]}/{first["section"]}: {first["error"]} ({len(missing)} total)')
    return verified, dynamic


def scan_chapter(pc, episode, profile_dir):
    installs = sorted(pc.glob(f'*：{episode}*/HigurashiEp{episode:02}_Data'))
    if len(installs) != 1:
        raise StaticError(f'ep{episode:02}: expected one installation, got {len(installs)}')
    data = installs[0]
    profile, metadata = load_profile(profile_dir, episode, data / 'Managed/Assembly-CSharp.dll')
    streaming = data / 'StreamingAssets'
    files = merged_files(streaming, episode)
    if not files:
        raise StaticError(f'ep{episode:02}: no merged MG scripts')
    scanned = {}
    all_ops = []
    all_calls = []
    totals = Counter()
    starts = {}
    for stem, (path, source) in sorted(files.items()):
        raw = path.read_bytes()
        result = Scanner(raw, profile, stem, source, episode).scan()
        for op in result['operations']:
            key = (op['id'], op['name'], op['signature'])
            totals[key] += 1
            starts.setdefault(key, op)
        all_ops.extend(result['operations'])
        all_calls.extend(result['calls'])
        scanned[stem] = dict(source=source, sha256=digest(raw), size=len(raw), **{
            key: value for key, value in result.items() if key not in ('operations', 'calls')})
    verified, dynamic = check_targets(scanned, all_calls, episode)
    return dict(chapter=episode, dll_sha256=metadata['dll_sha256'], files=scanned,
                operations=all_ops, calls=all_calls, dynamic_calls=dynamic,
                verified_targets=verified, totals=totals, starts=starts,
                source_counts=dict(Counter(item['source'].split('/', 1)[0]
                                           for item in scanned.values())))


def write_reports(chapters, report_dir, local_dir):
    report_dir.mkdir(parents=True, exist_ok=True)
    local_dir.mkdir(parents=True, exist_ok=True)
    rows = []
    operations = Counter()
    total_files = 0
    total_calls = 0
    verified_calls = 0
    dynamic_calls = 0
    for result in chapters:
        episode = result['chapter']
        total_files += len(result['files'])
        total_calls += len(result['calls'])
        dynamic_calls += len(result['dynamic_calls'])
        verified_calls += result['verified_targets']
        operations.update(result['totals'])
        for number, record in sorted(result['totals'].items()):
            start = result['starts'][number]
            rows.append(dict(chapter=episode, id=number[0], name=number[1], signature=number[2],
                             frequency=record, first_file=start['file'], first_block=start['block'] or '',
                             first_offset=start['offset'], first_line='' if start['line'] is None else start['line'],
                             status='static occurrence checked; execution semantics pending'))
    with (report_dir / 'P1-opcodes.csv').open('w', encoding='utf-8-sig', newline='') as stream:
        writer = csv.DictWriter(stream, fieldnames=['chapter', 'id', 'name', 'signature', 'frequency',
                                                    'first_file', 'first_block', 'first_offset',
                                                    'first_line', 'status'], lineterminator='\n')
        writer.writeheader()
        writer.writerows(rows)
    summary = dict(chapters=[dict(chapter=ch['chapter'], files=len(ch['files']),
                                  calls=len(ch['calls']),
                                  verified_static_targets=ch['verified_targets'],
                                  dynamic_calls=len(ch['dynamic_calls']),
                                  operations=sum(ch['totals'].values()),
                                  source_counts=ch['source_counts'],
                                  dll_sha256=ch['dll_sha256'],
                                  dynamic=[dict(file=call['file'], offset=call['offset'], kind=call['kind'])
                                           for call in ch['dynamic_calls']],
                                  scripts=[dict(file=k, **v) for k, v in sorted(ch['files'].items())])
                             for ch in chapters],
                   totals=dict(files=total_files, script_calls=total_calls,
                               verified_static_targets=verified_calls, dynamic_targets=dynamic_calls,
                               operation_occurrences=sum(operations.values()),
                               distinct_operations=len({(k[1]) for k in operations})),
                   note='Static validation only; instruction implementation semantics are not certified.')
    (local_dir / 'static-summary.json').write_text(json.dumps(summary, ensure_ascii=False, indent=2) + '\n',
                                                  encoding='utf-8')
    total_text = sum(sum(f['data_bytes'] for f in ch['files'].values()) for ch in chapters)
    lines = ['# P1 独立静态 MG 检查', '',
             '仅解析 MGSC 元数据、结构和指令；不执行脚本，不读取/输出剧情正文，不触碰 PC 文件。', '',
             '| 章 | 合并文件 | 指令调用 | 操作出现次数 | 调用目标 | 来源计数 | DLL SHA-256 |',
             '|---:|---:|---:|---:|---|---|---|']
    for ch in chapters:
        verified = ch['verified_targets']
        lines.append(f'| {ch["chapter"]:02} | {len(ch["files"])} | {len(ch["operations"])} | '
                     f'{sum(ch["totals"].values())} | {verified}/{len(ch["calls"])} static, '
                     f'{len(ch["dynamic_calls"])} dynamic | '
                     f'{json.dumps(ch["source_counts"], ensure_ascii=False, sort_keys=True)} | '
                     f'`{ch["dll_sha256"][:12]}` |')
    lines += ['', f'- 合计：{total_files} 个 MG，{sum(len(ch["operations"]) for ch in chapters):,} 次操作出现，'
              f'{verified_calls:,}/{total_calls:,} 个静态调用目标通过定位，另有 {dynamic_calls} 个动态目标未推断；'
              f'脚本数据段 {total_text:,} 字节。',
              '- 检查了 MGSC v1 头部/表范围、命令和嵌套值边界、opcode 参数签名、块/行入口与跳转边界。',
              '- 每个可静态确定的目标均检查脚本和段落；动态目标单列，未作猜测。',
              '- 第五章单独核对：DLL 完整哈希、`OperationHandler.FillParamValues` IL 摘要、枚举和签名。'
              '编号 17=`OutputLine`/`ssssi`，132=`ModCallScriptSection`/`ss`，135=`ModPlayVoiceLS`/`iisib`，147=`ModPlayBGM`/`isiii`。',
              '- 第 2、3 章配置分别由各自 DLL 生成，未因表面相同而合并指纹。',
              '- 本报告不代表语义已由 C++ 引擎实现；语义/空操作整合留待主模型复核。',
              '- 频次及首次位置详见 `P1-opcodes.csv`；逐文件摘要、来源和命令计数保存在本机 `local/static/static-summary.json`。', '',
              '## 可复现命令', '',
              '```powershell',
              'python -I -B -X utf8 higu-runtime/tools/make_profiles.py --pc-root "D:/Galgame/寒蝉鸣泣之时" --profiles "D:/Galgame/寒蝉鸣泣之时/安卓移植版1/higu-runtime/profiles"',
              'python -I -B -X utf8 higu-runtime/tools/static_mg.py --pc-root "D:/Galgame/寒蝉鸣泣之时" --profiles "higu-runtime/profiles" --report-dir "higu-runtime/reports" --local-dir "higu-runtime/local/static"',
              'python -I -B -X utf8 -m unittest discover -s higu-runtime/tests -p "test_static*.py" -v', '```', '']
    (report_dir / 'P1-static.md').write_text('\n'.join(lines), encoding='utf-8')


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--pc-root', type=Path, required=True)
    parser.add_argument('--profiles', type=Path, default=ROOT / 'profiles')
    parser.add_argument('--report-dir', type=Path, default=ROOT / 'reports')
    parser.add_argument('--local-dir', type=Path, default=ROOT / 'local/static')
    parser.add_argument('--allow-count-drift', action='store_true')
    args = parser.parse_args(argv)
    if not __debug__:
        raise SystemExit('Do not use -O')
    pc = args.pc_root.resolve()
    profile_dir = args.profiles.resolve()
    results = []
    for episode in range(1, 9):
        result = scan_chapter(pc, episode, profile_dir)
        print(f'ep{episode:02}: {len(result["files"])} MG, {len(result["operations"])} operations, '
              f'{len(result["calls"])} targets checked; sources={result["source_counts"]}', flush=True)
        results.append(result)
    total = sum(len(ch['files']) for ch in results)
    counts = Counter()
    for result in results:
        counts.update(result['source_counts'])
    expected_sources = {'CompiledChineseScripts': 497, 'CompiledUpdateScripts': 132,
                        'CompiledScripts': 10}
    if not args.allow_count_drift and (total != 639 or counts != expected_sources):
        raise StaticError(f'merged inventory differs from handoff baseline: {total} files, {dict(counts)}')
    write_reports(results, args.report_dir.resolve(), args.local_dir.resolve())
    print(f'TOTAL: {total} MG, {sum(len(ch["operations"]) for ch in results)} opcode occurrences, '
          f'{sum(len(ch["calls"]) for ch in results)} targets; source counts {dict(counts)}', flush=True)
    return 0


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except (OSError, ValueError, KeyError, struct.error) as exc:
        print(f'static_mg: {exc}', file=sys.stderr)
        raise SystemExit(1)
