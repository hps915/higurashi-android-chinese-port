# P1.2 输入盘点与脚本来源

- 生成时间：`2026-12-13T04:58:02+08:00`
- PC 根目录：`D:\Galgame\寒蝉鸣泣之时`
- 中文选择：`开启`
- 检查状态：`ok`；错误数：0
- 可运行命令：`python -I -B -X utf8 "higu-runtime/tools/inputs.py" "--pc-root" "D:\\Galgame\\寒蝉鸣泣之时" "--report-dir" "higu-runtime/reports"`

## 汇总

- 八章 MG 候选：1513 个，头表有效：1513 个。
- 当前选择：639 个。
- 选择来源：`CompiledChineseScripts` 497, `CompiledScripts` 10, `CompiledUpdateScripts` 132
- 交接基准中文开启候选分布：`CompiledChineseScripts` 497、`CompiledUpdateScripts` 132、`CompiledScripts` 10；仅用于版本差异比较。
- `txtInfoDictionary.json` 按 `Update/*.txt` 的长度和 MD5 校验，不用于校验 MG。TXT 永不覆盖已编译 MG。

## 分章结果

| 章 | DLL SHA-256 | 候选 MG | 有效 MG | 选中 MG | 来源分布 | 索引状态 | 辅助文件缺失 |
|---:|---|---:|---:|---:|---|---|---|
| 1 | `39ff63420d53a7f494659e9787de1ff8f53d4c5ede1ceb002125b31a810c64be` | 203 | 203 | 82 | ChineseScripts:80, Scripts:1, UpdateScripts:1 | compiled_mg=ok (80/80), source_txt=ok (81/81) | — |
| 2 | `8948b6d49881f0237d5d7739718c8c80f408f36b115627a4f58d601ec3e8ae23` | 241 | 241 | 102 | ChineseScripts:91, UpdateScripts:11 | compiled_mg=ok (91/91), source_txt=ok_with_ignored_sentinel (102/103) | — |
| 3 | `2edcb0faf8c4d86a53e34af98c102535c56760d883dbdc8c09aed4576cc60e73` | 208 | 208 | 83 | ChineseScripts:81, UpdateScripts:2 | compiled_mg=ok (81/81), source_txt=ok (83/83) | — |
| 4 | `3ad3b2b18fd20b6c1f11141540797f1fdd75d395994fbc583571c5ec2f65c0fe` | 110 | 110 | 42 | ChineseScripts:41, UpdateScripts:1 | compiled_mg=ok (41/41), source_txt=ok (42/42) | — |
| 5 | `f94c1be93c8485af85d180c3ba7e1ebb494f11c56a8fe32edd17dd57f617c177` | 258 | 258 | 103 | ChineseScripts:90, UpdateScripts:13 | compiled_mg=ok (90/90), source_txt=ok (103/103) | — |
| 6 | `31cd2e060c40a39a7e1266cfac2e72ada5a04f1ef9629accad73659e563db224` | 126 | 126 | 66 | ChineseScripts:60, Scripts:6 | compiled_mg=ok (60/60), source_txt=missing (0/0) | — |
| 7 | `098bbce3a81fa49576eb117fd220b9d19701c7593083828c8429b6275df22bba` | 177 | 177 | 63 | ChineseScripts:54, Scripts:1, UpdateScripts:8 | compiled_mg=ok (54/54), source_txt=ok (62/62) | — |
| 8 | `8a22dd1e89c5c81762618be0901dfa9f0f32c9813d6ce9bc053503a24e3ea4ad` | 190 | 190 | 98 | Scripts:2, UpdateScripts:96 | compiled_mg=missing (0/0), source_txt=ok (96/96) | — |

## 特殊规则与异常

- 第 6 章若更新脚本目录为空，按逐文件规则回退到中文或基础目录；缺少版本说明文件单独记录为可选项。
- `txtInfoDictionary.json` 中无配套 TXT 的 `dummy` 占位条目作为已知可选哨兵记录在索引 `ignored_entries`，不计为哈希校验通过或输入错误。
- 第 7 章不同目录的同名调用脚本会记录每个候选和最终优先级选择。
- 第 8 章按 `CompiledUpdateScripts → CompiledScripts` 选脚本；补丁中文位于 English 文本槽。
- 本次输入未发现缺失必需文件、损坏 MG 或索引不匹配。
