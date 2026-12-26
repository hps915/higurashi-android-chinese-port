"""Cross-check C++ opcode traces with the original MGSC files and the independent inventory."""
import argparse
import csv
from collections import Counter
import hashlib
import json
from pathlib import Path
import struct
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
DLLS = '''39ff63420d53a7f494659e9787de1ff8f53d4c5ede1ceb002125b31a810c64be
8948b6d49881f0237d5d7739718c8c80f408f36b115627a4f58d601ec3e8ae23
2edcb0faf8c4d86a53e34af98c102535c56760d883dbdc8c09aed4576cc60e73
3ad3b2b18fd20b6c1f11141540797f1fdd75d395994fbc583571c5ec2f65c0fe
f94c1be93c8485af85d180c3ba7e1ebb494f11c56a8fe32edd17dd57f617c177
31cd2e060c40a39a7e1266cfac2e72ada5a04f1ef9629accad73659e563db224
098bbce3a81fa49576eb117fd220b9d19701c7593083828c8429b6275df22bba
8a22dd1e89c5c81762618be0901dfa9f0f32c9813d6ce9bc053503a24e3ea4ad'''.split()


def digest(data):
    return hashlib.sha256(data).hexdigest()


def fnv(data):
    v = 14695981039346656037
    for b in data:
        v = (v ^ b) * 1099511628211 & ((1 << 64) - 1)
    return f'{v:016x}'


def argument_check(raw, start, end, opcode, fields, ops):
    # Independent cursor on raw bytes, also descends into variable indices and nested calls.
    base = len(raw) - struct.unpack_from('<i',raw,16)[0]
    assert struct.unpack_from('<hh',raw,base+start) == (2,opcode)
    pos = base + start + 4
    dynamic = False

    def number(fmt):
        nonlocal pos
        value = struct.unpack_from(fmt, raw, pos)[0]
        pos += struct.calcsize(fmt)
        return value

    def string():
        nonlocal pos
        n = 0
        for shift in range(0,35,7):
            c = number('<B')
            n |= (c & 127) << shift
            if c < 128:
                break
        pos += n
        assert pos <= base + end
        return raw[pos-n:pos]

    def value(depth=0):
        nonlocal dynamic
        assert depth < 96
        kind = number('<h')
        if kind == 3:
            literal = string()
            return fnv(literal) if not depth else '-'
        if kind == 2:
            number('<i')
        elif kind == 4:
            number('<B')
        elif kind == 5:
            dynamic = True
            string()
            value(depth+1)
            if number('<B'):
                value(depth+1)
        elif kind == 6:
            dynamic = True
            for _ in ops[number('<h')]['signature']:
                value(depth+1)
        elif kind == 8:
            dynamic = True
            number('<h')
            value(depth+1)
            value(depth+1)
        else:
            assert kind == 1
        return '-'

    for field in fields:
        assert value() == field
    assert pos == base + end
    return not dynamic


def check(pc):
    static = json.loads((ROOT/'local/static/static-summary.json').read_text(encoding='utf-8-sig'))
    with (ROOT / 'reports/P1-opcodes.csv').open(encoding='utf-8-sig',newline='') as f:
        frequencies = list(csv.DictReader(f))
    inventory = None
    source_csv = ROOT / 'reports/P1-script-sources.csv'
    if source_csv.exists():
        with source_csv.open(encoding='utf-8-sig',newline='') as f:
            inventory = list(csv.DictReader(f))
    tmp = Path(tempfile.mkdtemp(prefix='C++ 八章 ',dir=ROOT/'local'))
    chapters = []
    total = Counter()
    for ep,dll in enumerate(DLLS,1):
        (data,) = pc.glob(f'*：{ep}*/HigurashiEp{ep:02}_Data')
        assert digest((data/'Managed/Assembly-CSharp.dll').read_bytes()) == dll
        root = data/'StreamingAssets'
        expected = {r['source']:r['sha256'] for r in static['chapters'][ep-1]['scripts']}
        if inventory is not None:
            assert expected == {r['path']:r['sha256'] for r in inventory if int(r['chapter']) == ep}
        with (ROOT/f'profiles/ep{ep:02}.tsv').open(encoding='utf-8-sig',newline='') as f:
            ops = {int(r['id']):r for r in csv.DictReader(f,delimiter='\t')}
        paths = {}
        counts = Counter()
        literal = Counter()
        dynamic = Counter()
        audit = tmp/f'{ep}.tsv'
        with audit.open('wb') as stream:
            subprocess.run([ROOT/'build/native/bin/higu_probe.exe','audit',root,tmp/str(ep),str(ep),
                            '1' if ep != 8 else '0',dll,'0'],stdout=stream,check=True,cwd=tmp,timeout=120)
        last = None
        with audit.open(encoding='utf8') as stream:
            for line in stream:
                kind,record = line.rstrip().split('\t',1)
                if kind == 'source':
                    key,path = record.split(' ',1)
                    assert digest((root/path).read_bytes()) == expected[path]
                    paths[key] = path
                elif kind == 'op':
                    stem,off,end,op,name,*fields = record.split()
                    if last != stem:
                        raw = (root/paths[stem]).read_bytes()
                        last = stem
                    assert ops[int(op)]['name'] == name and len(ops[int(op)]['signature']) == len(fields)
                    matched = argument_check(raw,int(off),int(end),int(op),fields,ops)
                    (literal if matched else dynamic)[name] += 1
                elif kind == 'count':
                    name,n = record.split()
                    counts[name] += int(n)
                else:
                    raise ValueError(kind)
        assert set(expected) == set(paths.values())
        if ep == 6:
            assert not list((root/'CompiledUpdateScripts').glob('*.mg'))
        if ep == 7:
            assert paths['_mina_009_1'].startswith('CompiledUpdateScripts/')
        if ep == 8:
            assert paths['_mats_022'].startswith('CompiledUpdateScripts/')
        independent = Counter({r['name']:int(r['frequency']) for r in frequencies if int(r['chapter']) == ep})
        assert counts == independent, (ep, counts-independent, independent-counts)
        total.update(counts)
        chapters.append(dict(chapter=ep,dll=dll,files=len(paths),calls=counts.total(),counts=counts,
                             compared_literal=literal,compared_dynamic=dynamic,trace_sha256=digest(audit.read_bytes())))
        print(ep,len(paths),counts.total(),literal.total(),dynamic.total(),flush=True)
    result = dict(chapters=chapters,independent_csv=inventory is not None,operations=len(total),calls=total.total(),files=sum(r['files'] for r in chapters))
    print('files, operations, calls:',result['files'],len(total),total.total())
    (ROOT/'reports/P1-cpp.json').write_text(json.dumps(result,ensure_ascii=False,indent=2)+'\n',encoding='utf8')
    assert (result['files'],len(total),total.total()) == (639,105,645731), 'this fixture differs from P0'


if __name__ == '__main__':
    if not __debug__:
        raise SystemExit('Do not use -O')
    ap = argparse.ArgumentParser()
    ap.add_argument('pc',type=Path)
    check(ap.parse_args().pc.resolve())
