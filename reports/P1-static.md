# P1 独立静态 MG 检查

仅解析 MGSC 元数据、结构和指令；不执行脚本，不读取/输出剧情正文，不触碰 PC 文件。

| 章 | 合并文件 | 指令调用 | 操作出现次数 | 调用目标 | 来源计数 | DLL SHA-256 |
|---:|---:|---:|---:|---|---|---|
| 01 | 82 | 71322 | 71322 | 183/183 static, 0 dynamic | {"CompiledChineseScripts": 80, "CompiledScripts": 1, "CompiledUpdateScripts": 1} | `39ff63420d53` |
| 02 | 102 | 86156 | 86156 | 239/239 static, 0 dynamic | {"CompiledChineseScripts": 91, "CompiledUpdateScripts": 11} | `8948b6d49881` |
| 03 | 83 | 84675 | 84675 | 267/267 static, 0 dynamic | {"CompiledChineseScripts": 81, "CompiledUpdateScripts": 2} | `2edcb0faf8c4` |
| 04 | 42 | 36835 | 36835 | 144/144 static, 0 dynamic | {"CompiledChineseScripts": 41, "CompiledUpdateScripts": 1} | `3ad3b2b18fd2` |
| 05 | 103 | 76985 | 76985 | 196/196 static, 0 dynamic | {"CompiledChineseScripts": 90, "CompiledUpdateScripts": 13} | `f94c1be93c84` |
| 06 | 66 | 84850 | 84850 | 117/117 static, 0 dynamic | {"CompiledChineseScripts": 60, "CompiledScripts": 6} | `31cd2e060c40` |
| 07 | 63 | 92032 | 92032 | 109/109 static, 0 dynamic | {"CompiledChineseScripts": 54, "CompiledScripts": 1, "CompiledUpdateScripts": 8} | `098bbce3a81f` |
| 08 | 98 | 112876 | 112876 | 158/158 static, 0 dynamic | {"CompiledScripts": 2, "CompiledUpdateScripts": 96} | `8a22dd1e89c5` |

- 合计：639 个 MG，645,731 次操作出现，1,413/1,413 个静态调用目标通过定位，另有 0 个动态目标未推断；脚本数据段 36,078,774 字节。
- 检查了 MGSC v1 头部/表范围、命令和嵌套值边界、opcode 参数签名、块/行入口与跳转边界。
- 每个可静态确定的目标均检查脚本和段落；动态目标单列，未作猜测。
- 第五章单独核对：DLL 完整哈希、`OperationHandler.FillParamValues` IL 摘要、枚举和签名。编号 17=`OutputLine`/`ssssi`，132=`ModCallScriptSection`/`ss`，135=`ModPlayVoiceLS`/`iisib`，147=`ModPlayBGM`/`isiii`。
- 第 2、3 章配置分别由各自 DLL 生成，未因表面相同而合并指纹。
- 本报告不代表语义已由 C++ 引擎实现；语义/空操作整合留待主模型复核。
- 频次及首次位置详见 `P1-opcodes.csv`；逐文件摘要、来源和命令计数保存在本机 `local/static/static-summary.json`。

## 可复现命令

```powershell
python -I -B -X utf8 higu-runtime/tools/make_profiles.py --pc-root "D:/Galgame/寒蝉鸣泣之时" --profiles "D:/Galgame/寒蝉鸣泣之时/安卓移植版1/higu-runtime/profiles"
python -I -B -X utf8 higu-runtime/tools/static_mg.py --pc-root "D:/Galgame/寒蝉鸣泣之时" --profiles "higu-runtime/profiles" --report-dir "higu-runtime/reports" --local-dir "higu-runtime/local/static"
python -I -B -X utf8 -m unittest discover -s higu-runtime/tests -p "test_static*.py" -v
```
