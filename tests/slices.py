"""Pinned instruction windows only. These tests do not execute chapter initialization."""
import sys
import hashlib
import json
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def run(pc):
    summary = json.loads((ROOT/'local/static/static-summary.json').read_text('utf8'))
    output = []
    tmp = Path(tempfile.mkdtemp(prefix='P2 片段 ',dir=ROOT/'local'))
    for ep,level in [(6,3),(6,4),(7,3),(8,3),(8,4)]:
        (sa,) = pc.glob(f'*：{ep}*/HigurashiEp0{ep}_Data/StreamingAssets')
        inventory = summary['chapters'][ep-1]
        dll = hashlib.sha256((sa.parent/'Managed/Assembly-CSharp.dll').read_bytes()).hexdigest()
        assert dll == inventory['dll_sha256']
        for item in inventory['scripts']:
            assert hashlib.sha256((sa/item['source']).read_bytes()).hexdigest() == item['sha256']
        proc = subprocess.run([ROOT/'build/native/bin/higu_probe.exe','slice',sa,tmp/f'{ep}-{level}',
                               str(ep),str(int(ep!=8)),dll,str(level)],capture_output=True,timeout=60,check=True)
        lines = proc.stdout.decode('utf8').splitlines()
        paths = dict(row.split(' ',1) for row in (s[7:] for s in lines if s.startswith('source\t')))
        registered = next(s for s in lines if s.startswith('registered\t'))
        assert registered == 'registered\tExtraBGM:BGM ExtraSE:SE'
        events = [s for s in lines if not s.startswith(('source\t','registered\t'))]
        assert not [s for s in events if s.startswith('unknown')]
        entry = next(s for s in events if s.startswith('enter\t'))
        if ep == 6:
            assert not list((sa/'CompiledUpdateScripts').glob('*.mg'))
            assert events[0] == ('audio\t1 yabaisemi found' if level==3 else 'audio\t1 semi_r found')
            assert all(s in events for s in ('track\t0 1 yabaisemi','track\t1 1 semi_r'))
            assert any(s.startswith('after\t_tsum_008/main:117275:') for s in events)
        if ep == 7:
            assert paths['flow'].startswith('CompiledChineseScripts/')
            assert paths['_mina_009_1'].startswith('CompiledUpdateScripts/')
            assert 'flow/Game:6260:' in entry and '_mina_009_1/main:6:' in entry
            assert 'flow/Game:6284:' in events[-2] and events[-2].startswith('return\t')
        if ep == 8:
            assert paths['_mats_022'].startswith('CompiledUpdateScripts/')
            assert 'audio\t10 ps3/s13/10/ds41100439 found' in events
            assert any(s.startswith('after\t_mats_022/main:342471:') for s in events)
            assert ('8cf56bc5f160427e' if level==3 else '0221fd9377339193') in events[3]
        if ep != 7:
            assert ('_vm00_n01/' if level==3 else '_vm0x_n01/') in entry
            assert any(s.startswith('return\t') for s in events)
        misses = [s for s in events if s.endswith(' missing')]
        assert not misses, (ep, level, misses)
        output.append(dict(chapter=ep,level=level,bgm_flow=level-3,registration=registered,events=events,missing=misses))
        print(ep,level,entry,events[-1],'unresolved requests',len(misses))
    (ROOT/'reports/P2-slices.json').write_text(json.dumps(output,ensure_ascii=False,indent=2)+'\n',encoding='utf8')


if __name__ == '__main__':
    if not __debug__:
        raise SystemExit('Do not use -O')
    run(Path(sys.argv[1]).resolve())
