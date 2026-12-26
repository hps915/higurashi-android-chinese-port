"""Join independent script occurrences to fixed upstream evidence and local overrides."""
import collections
import csv
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
REPORT = ROOT / 'reports'


def rows(name):
    with (REPORT / name).open(encoding='utf-8-sig',newline='') as f:
        return list(csv.DictReader(f))


upstream = {r['name']: r for r in rows('P1-upstream.csv')}
actual = rows('P1-opcodes.csv')
changes = {
    'ModPlayMovie': '主机 JNI 验证 MP4 请求。单击跳过、播放器实例隔离与同 Activity 续播待真机验证。',
    'DrawSceneWithMask': 'JNI 与 Canvas 已传递遮罩和进度。渐变公式和像素仍待对照。',
    'ModDrawCharacter': '保存脚本表情，桌面 JNI 已验证两人同屏切换三套资源。口型、原版坐标夹紧待补。',
    'ModDrawCharacterWithFiltering': '已接入脚本表情、遮罩与颜色矩阵。精确混合和动态口型待补。',
    'MoveBustshot': '第一章开场四层十秒运动在 JNI 验证，设备帧率和视觉仍待验证。',
    'MoveSprite': '已按 1 - 透明度/256 处理，补角度和淡出回收。缓动曲线待对照。',
    'DrawSprite': '已接入优先级、透明度、角度和锚点。特殊 shader 未验证。',
    'SetValidityOfSkipping': '脚本指令会停止快进，普通与按住模式均检查权限。三指系统冲突待实测。',
    'ModPlayBGM': '已按流记忆和播放。淡入时序与版本特有同曲重播待验。',
    'ModFadeOutBGM': '已按流清除并决定等待。Android 后端的实际音量曲线待补。',
    'ModAddAudioset': '已注册四项索引，支持切换和跨流恢复。首目录安装检查及说明待补。',
    'ModPlayVoiceLS': '请求真实语音。Android 无口型驱动，快进语音和历史重播待补。',
}
counts = collections.defaultdict(set)
with (REPORT/'compatibility.csv').open('w',encoding='utf-8-sig',newline='') as out:
    w=csv.writer(out)
    w.writerow(['chapter','id','name','frequency','first_file','first_block','first_opcode_offset','handler','upstream_status','upstream_evidence','local_status','gap'])
    for row in actual:
        ep = int(row['chapter'])
        meta = json.loads((ROOT/f'profiles/ep{ep:02}.json').read_text('utf8'))
        aliases = {r['name']:r['alias'] for r in meta['aliases']}
        name = row['name']
        handler = aliases.get(name,name)
        evidence = upstream.get(handler,{})
        status = evidence.get('status','未识别')
        local = '部分' if name in changes else status
        gap = changes.get(name,evidence.get('gap','本章新增操作。尚无经验证的执行处理器。'))
        w.writerow([ep,row['id'],name,row['frequency'],row['first_file'],row['first_block'],row['first_offset'],handler,
                    status,evidence.get('evidence',''),local,gap])
        counts[local].add(name)
print('rows',len(actual),'by status', {k:len(v) for k,v in counts.items()})
print('unhandled',sorted(counts['未识别']))
