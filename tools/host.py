"""Build the Windows host, run CTest, then exercise the shared JNI implementation."""
import argparse
import csv
import json
import os
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
BUILD = ROOT / 'build/native'


def profiles():
    tables = []
    for ep in range(1, 9):
        p = ROOT / f'profiles/ep{ep:02}.tsv'
        if not p.exists():
            continue
        with p.open(encoding='utf-8-sig', newline='') as f:
            rows = list(csv.DictReader(f, delimiter='\t'))
        ops = {}
        for row in rows:
            index = int(row['id'])
            if index < 0:
                continue
            name = row['name']
            sig = row['signature'].strip()
            if not re.fullmatch(r'[A-Za-z_0-9]+',name) or index in ops or index > 1024:
                raise ValueError((p,row))
            argc = len(sig) if re.fullmatch('[a-zA-Z]*',sig) else -1
            ops[index] = '{' + json.dumps(name) + ',' + str(argc) + '}'
        table = ',\n'.join(ops.get(i,'{nullptr,-1}') for i in range(max(ops)+1))
        tables.append('case %d: { static const mg::Opcodes ops = {\n%s\n}; return ops; }' % (ep,table))
    out = ROOT / 'build/generated/profiles.h'
    out.parent.mkdir(exist_ok=True,parents=True)
    if not tables:
        tables = ['case 1: return mg::mgOpcodes(); // pre-profile baseline, chapter 1 only']
    elif len(tables) != 8:
        raise ValueError('incomplete profile set')
    src = '''#pragma once
#include "mgfile.h"
#include <stdexcept>
inline const mg::Opcodes& profileFor(int chapter) {
    switch (chapter) {
''' + '\n'.join(tables) + '''
    default: throw std::invalid_argument("unsupported chapter");
    }
}
'''
    if not out.exists() or out.read_text('utf8') != src:
        out.write_text(src, encoding='utf8', newline='\n')
    print('Profile tables:',len(tables),flush=True)


def run(*args):
    subprocess.run(args, check=True, cwd=ROOT.parent)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--data', type=Path, help='HigurashiEp01_Data, required for the real-data and JNI tests')
    args = ap.parse_args()
    os.environ['PATH'] = os.pathsep.join([str(ROOT/'local/cmake/cmake/data/bin'), 'C:/msys64/mingw64/bin', os.environ['PATH']])
    profiles()
    run('cmake','-S',ROOT,'-B',BUILD,'-G','Ninja','-DCMAKE_BUILD_TYPE=Release')
    run('cmake','--build',BUILD,'-j','8')
    run('ctest','--test-dir',BUILD,'-N')
    run('ctest','--test-dir',BUILD,'-V','--output-on-failure')
    controls = ROOT/'build/controls-test'
    controls.mkdir(exist_ok=True)
    ui_sources = ROOT/'android/java/org/higurashi/aplus/lab'
    run('javac','-encoding','UTF-8','--release','8','-d',controls,ROOT/'tests/Controls.java',
        ui_sources/'FrameControls.java',ui_sources/'GameUiState.java')
    run('java','-cp',controls,'org.higurashi.aplus.lab.Controls')
    if not args.data:
        return
    data = args.data.resolve()
    (ROOT/'local').mkdir(exist_ok=True)
    run(sys.executable,'-I','-B','-X','utf8',ROOT/'tools/verify_play.py',data)
    jdk = Path(os.environ['JAVA_HOME'])
    dest = ROOT/'build/jni-test'
    dest.mkdir(exist_ok=True)
    # Keep MinGW linker inputs relative so binutils never has to transcode the workspace path.
    local = lambda p: p.relative_to(ROOT.parent)
    run('g++','-std=c++17','-O2','-shared','-static','-I',jdk/'include','-I',jdk/'include/win32',
        '-I',local(ROOT/'runtime/mg/src'),'-I',local(ROOT/'build/generated'),local(ROOT/'android/jni/bridge.cpp'),
        local(BUILD/'runtime/mg/tests/libmgcore.a'),'-o',local(dest/'higu.dll'))
    run('javac','-encoding','UTF-8','-d',dest,ROOT/'tests/Bridge.java',ROOT/'android/java/org/higurashi/aplus/lab/DataProfile.java')
    run('java','-Xcheck:jni','-cp',dest,'org.higurashi.aplus.lab.Bridge',dest/'higu.dll',data/'StreamingAssets',ROOT/'local')


if __name__ == '__main__':
    main()
