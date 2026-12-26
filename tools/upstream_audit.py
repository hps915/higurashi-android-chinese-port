#!/usr/bin/env python3
"""Audit the fixed VN Player MG command catalog and write the P1 reports only."""
import argparse
import csv
import re
from pathlib import Path

PARTIAL = {
    "SetValidityOfSkipping": "处理器只写入 skipEnabled；上游 src 内没有跳过状态的完整输入/执行链，实际可用性取决于宿主是否遵守该标志。",
    "SetValidityOfInterface": "处理器只写入 interfaceEnabled；本目录中未找到相应界面输入门控，宿主菜单是否遵守需另行核验。",
    "SetSpeedOfMessage": "百分比计算使用整数除法，50*(value/100) 将常见 0..100 输入压缩成 0 或 50，且只有首参数启用时生效；消息速度细粒度控制受限。",
    "ModNVLADVModeSettingLoad": "设置保存到 nvlInAdv_，但 windowLayout() 只在 adv_ 与 nvl_ 间选择；ADV 中 NVL 布局设置未接入渲染。",
    "SetGUIPosition": "操作码有两个参数，处理器只读取第 0 个作为横向偏移；第 1 个参数未消费，纵向/附加位置语义不可见。",
    "TitleScreen": "命令可请求标题 UI，但显示的是 VN Player 自绘菜单而非原版 Unity 标题界面；视觉、选项与原版一致性未由该命令保证。",
    "ShowChapterPreview": "流程请求和返回值已接通，但界面由宿主自绘为 Play/Back 两个按钮，不是原版 Unity 章节预览画面。",
    "ShowChapterScreen": "章节结束和 Tips 返回流程已接通；宿主仅自绘章节标题、Continue/Tips，原版章节界面细节未覆盖。",
    "ShowTips": "已实现可见性筛选、分页与进入 tip 脚本；展示由宿主自绘，且无证据覆盖原版全部提示解锁/成就联动。",
    "ShowExtras": "只提供 All tips/Back 的自绘入口；原版额外内容/画廊等功能没有覆盖。",
    "LanguagePrompt": "语言请求及全局标志已接通；画面由宿主自绘，未复刻原版提示布局。",
    "Select": "选项执行路径可用；宿主使用自绘列表，屏幕尺寸、过长选项与原版呈现差异未覆盖。",
    "ModPlayBGM": "复用 PlayBGM 行为，仅读取槽位、名称、音量和淡入时长；该操作码第 5 个参数未消费。",
    "ModFadeOutBGM": "复用 FadeOutBGM 行为，只读取前三个参数；该操作码第 4 个参数未消费。",
    "DrawSceneWithMask": "遮罩转换可用，但 fuzz 固定为 0.45，脚本不能为该命令指定原版差异化阈值。",
    "DrawBGWithMask": "只触碰贴图并调用 drawBg；未把遮罩传给场景状态，背景遮罩过渡不会显示。",
    "ModNVLModeSettingLoad": "窗口几何、行距和字号可用；fontId 与 charSpacing 被存入字段但渲染排版未读取，字体选择/字距设置无效。",
    "ModADVModeSettingLoad": "窗口几何、行距和字号可用；fontId 与 charSpacing 被存入字段但渲染排版未读取，字体选择/字距设置无效。",
    "DrawSprite": "虽可绘制并设置透明度/层级，但忽略 mask、角度、移动原点和 shader/style 参数；alpha=0 还被改成 1，部分脚本效果不一致。",
    "MoveSprite": "alpha 仅在参数大于 0 时写入；无法通过此命令把已有精灵明确移动到完全透明。",
    "StartShakingOfBustshot": "参数驱动的是 Scene 唯一的全局 shake 状态，并非只摇指定立绘；其他对象可能同步抖动。",
    "StartShakingOfSprite": "别名到 StartShakingOfBustshot，共用单一全局 shake 状态；效果不是仅限指定精灵。",
    "TerminateShakingOfBustshot": "调用 Scene::stopShake() 停止唯一的全局 shake，不区分目标立绘。",
    "TerminateShakingOfSprite": "调用 Scene::stopShake() 停止唯一的全局 shake，不区分目标精灵。",
}

ALIASES = {
    "FadeAllBustshots2": "FadeAllBustshots",
    "FadeAllBustshots3": "FadeAllBustshots",
    "StartShakingOfSprite": "StartShakingOfBustshot",
}

SAME_HANDLER = {
    "SetLocalFlag": "StoreValueToLocalWork",
    "GetLocalFlag": "LoadValueFromLocalWork",
    "PlayBGM": "ModPlayBGM",
    "FadeOutBGM": "ModFadeOutBGM",
}

EXTRA_NOTES = {
    "ModEnableNVLModeInADVMode": "只设置 NVL_in_ADV 局部标志；本目录没有将其连接到窗口布局选择。",
    "ModDisableNVLModeInADVMode": "只清除 NVL_in_ADV 局部标志；本目录没有将其连接到窗口布局选择。",
    "ChangeScene": "与 DrawScene 使用相同场景转换路径；时长从第 2 个参数读取。",
    "FadeSceneWithMask": "使用场景转换遮罩；转换 fuzz 固定为 0.45，无法从脚本参数指定。",
    "ModAddBGMset": "只把第 3 个参数追加到 BGM 目录集合；前两个参数不参与路径选择。",
    "ModAddSEset": "只把第 3 个参数追加到 SE 目录集合；前两个参数不参与路径选择。",
}

NOOP_SUMMARY = "处理器显式注册为 CMD() 空操作；调用不会产生该命令预期的脚本可见效果。"
UNKNOWN_SUMMARY = "编译操作码存在但命令表无处理器；Game::execCall 只告警并忽略，依赖其副作用或返回值的脚本会失效。"
IMPLEMENTED_GAP = "静态源码未见明显缺口；此结论不是逐命令实机验收。"


def extract_catalog(src: str):
    start = src.index("const std::vector<std::pair<const char*, int>>& mgOpcodes")
    end = src.index("namespace {", start)
    section = src[start:end]
    entries = []
    for match in re.finditer(r'\{"([^\"]+)",\s*(\d+)\}', section):
        line = src.count("\n", 0, start + match.start()) + 1
        entries.append((match.group(1), int(match.group(2)), line))
    return entries


def line_for_name(lines, name):
    needle = f'"{name}"'
    for number, line in enumerate(lines, 1):
        if needle in line:
            return number
    return None


def build_reports(workspace: Path):
    base = workspace / "higu-runtime"
    src = base / "upstream/vn-player/engines/mg/src"
    commands_path = src / "commands.cpp"
    opcode_path = src / "mgfile.cpp"
    game_path = src / "game.cpp"
    commands = commands_path.read_text(encoding="utf-8")
    opcodes = opcode_path.read_text(encoding="utf-8")
    command_lines = commands.splitlines()
    opcode_lines = opcodes.splitlines()
    catalog = extract_catalog(opcodes)

    direct_handlers = set(re.findall(r't\["([^\"]+)"\]\s*=', commands))
    loop_noops = set()
    for match in re.finditer(r'for\s*\(const char\*\s+(?:noop|unsupported)\s*:\s*\{(.*?)\}\)', commands, re.S):
        loop_noops.update(re.findall(r'"([^\"]+)"', match.group(1)))
    handler_names = direct_handlers | loop_noops
    alias_matches = re.findall(r't\["([^\"]+)"\]\s*=\s*t\["([^\"]+)"\]\s*;', commands)
    direct_aliases = {name: target for name, target in alias_matches}

    rows = []
    for index, (name, argc, opcode_line) in enumerate(catalog):
        handler_line = line_for_name(command_lines, name)
        evidence = [f"mgfile.cpp:{opcode_line}（MGSC opcode #{index}, {argc} args）"]
        if name in handler_names:
            evidence.append(f"commands.cpp:{handler_line or 'handler table'}")
            status = "部分" if name in PARTIAL else "空操作" if name in loop_noops or re.search(
                rf't\["{re.escape(name)}"\]\s*=\s*CMD\(\)', commands
            ) else "已实现"
            gap = PARTIAL.get(name, NOOP_SUMMARY if status == "空操作" else IMPLEMENTED_GAP)
            alias = direct_aliases.get(name)
            if alias:
                evidence.append(f"别名：与 {alias} 共用同一 Handler")
            elif name in SAME_HANDLER:
                evidence.append(f"同处理器语义：{SAME_HANDLER[name]}")
            note = EXTRA_NOTES.get(name)
            if note:
                evidence.append("补充：" + note)
                if status == "已实现" and name != "ChangeScene":
                    status = "部分"
                    gap = note
        else:
            status = "未识别"
            gap = UNKNOWN_SUMMARY
            evidence.append("commands.cpp：无对应 Handler；game.cpp:378-385（查表失败后告警并忽略）")
        rows.append({"name": name, "status": status, "evidence": "; ".join(evidence), "gap": gap})

    reports = base / "reports"
    reports.mkdir(parents=True, exist_ok=True)
    csv_path = reports / "P1-upstream.csv"
    md_path = reports / "P1-upstream.md"
    with csv_path.open("w", encoding="utf-8-sig", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=["name", "status", "evidence", "gap"], lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)

    counts = {label: sum(row["status"] == label for row in rows)
              for label in ("已实现", "部分", "空操作", "未识别", "无需处理")}
    groups = {}
    for row in rows:
        groups.setdefault(row["status"], []).append(row["name"])
    aliases = [(name, target) for name, target in direct_aliases.items() if name in {r["name"] for r in rows}]
    md = [
        "# P1 上游 MG 命令语义清单",
        "",
        "- 审计日期：2026-12-13。",
        "- 对象：`higu-runtime/upstream/vn-player/engines/mg/src`，固定 VN Player v0.4.1；工作区基线记录的上游提交为 `ba5c17739db8b214656ed99c994a7b9dc7cb7d79`（见 `P1-host.md`）。",
        "- 覆盖：MGSC `mgOpcodes()` 的每个大小写保持的标准命令名；CSV 每个命令独立一行，未将别名折叠，以便按实际操作频次关联。",
        "- 方法：静态比对 `mgfile.cpp` 操作码/参数数、`commands.cpp` 处理器及空处理器、`game.cpp` 未识别分派；另沿调用检查 `scene.cpp`、`renderer.cpp`、`menus.cpp`、`text.cpp` 等同目录实现。没有执行上游代码或游戏数据，也没有进行 Android/实机 UI 逐命令回归。",
        "- CSV 为 UTF-8 with BOM，表头固定为 `name,status,evidence,gap`。源码行号针对上述固定版。",
        "",
        "## 状态统计",
        "",
        "| 状态 | 数量 |",
        "|---|---:|",
    ]
    for label, count in counts.items():
        md.append(f"| {label} | {count} |")
    md += ["", "状态定义：**已实现**=源码存在有意义的执行路径，静态未见明显缺口；**部分**=只覆盖子集、近似实现、宿主 UI 替代或存在参数/消费缺口；**空操作**=明确注册但无效果；**未识别**=MGSC 可解码但无运行时处理器，分派后告警并忽略；**无需处理**=本次目录中没有可证实应归入该类的操作码。所有“已实现”均非运行验收结论。", "", "## 别名", ""]
    if aliases:
        md.extend(["| 标准命令名 | 实际共用处理器 |", "|---|---|"])
        md.extend(f"| `{name}` | `{target}` |" for name, target in sorted(aliases))
    else:
        md.append("没有找到直接 Handler 别名。")
    md += ["", "另外，CSV 的 `evidence` 会标出语义相同但分别编写的处理器（例如本地标志 getter/setter 与 Mod BGM 命令），不把它们误称为直接函数指针别名。", "", "## 缺口摘要", ""]
    for label in ("部分", "空操作", "未识别"):
        names = groups.get(label, [])
        md.append(f"### {label}（{len(names)}）")
        md.append("")
        if label == "部分":
            for row in rows:
                if row["status"] == label:
                    md.append(f"- `{row['name']}`：{row['gap']}")
        elif names:
            md.append(", ".join(f"`{name}`" for name in names))
        else:
            md.append("无。")
        md.append("")
    md += ["## 结论与边界", "", "优先关注 CSV 标为“部分”的遮罩背景、精灵角度/样式/透明参数、目标级震动、ADV/NVL 布局字段消费，以及原版 UI 被宿主自绘 UI 替代等体验差异。空操作与未识别命令需要结合目标章节真实脚本的频次进一步排序；本清单没有导入或扫描游戏数据，因此不推断其出现频率。", ""]
    md_path.write_text("\n".join(md), encoding="utf-8")
    print(f"命令 {len(rows)}；" + "；".join(f"{k} {v}" for k, v in counts.items()))
    print(f"写入：{csv_path}")
    print(f"写入：{md_path}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("workspace", type=Path, help="工作区根目录")
    args = parser.parse_args()
    build_reports(args.workspace.resolve())


if __name__ == "__main__":
    main()
