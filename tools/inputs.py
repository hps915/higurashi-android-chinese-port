"""Inspect chapter inputs and resolve compiled MG scripts without modifying game data."""
import argparse
import csv
import hashlib
import json
from datetime import datetime
from pathlib import Path
import re
import struct
import sys

ROOT = Path(__file__).resolve().parents[1]
CHAPTER_TITLES = {
    1: "鬼隐篇", 2: "绵流篇", 3: "祟杀篇", 4: "暇溃篇",
    5: "目明篇", 6: "罪灭篇", 7: "皆杀篇", 8: "祭囃篇",
}
SCRIPT_DIRS = ("CompiledChineseScripts", "CompiledUpdateScripts", "CompiledScripts")
TEXT_DIRS = ("Scripts", "Update")


class InputError(ValueError):
    """An input tree or a compiled MG file is inconsistent."""


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def hash_file(path):
    sha = hashlib.sha256()
    md5 = hashlib.md5()
    size = 0
    with path.open("rb") as stream:
        while True:
            chunk = stream.read(1024 * 1024)
            if not chunk:
                break
            sha.update(chunk)
            md5.update(chunk)
            size += len(chunk)
    return {"size": size, "sha256": sha.hexdigest(), "md5": md5.hexdigest().upper()}


def _read_i32(data, offset, limit, label):
    if offset < 0 or offset + 4 > limit:
        raise InputError(f"{label} exceeds the MG header range")
    return struct.unpack_from("<i", data, offset)[0], offset + 4


def _read_7bit_string(data, offset, limit, label):
    value = 0
    shift = 0
    while True:
        if offset >= limit or shift > 28:
            raise InputError(f"{label} has a truncated or oversized 7-bit length")
        byte = data[offset]
        offset += 1
        value |= (byte & 0x7F) << shift
        if not byte & 0x80:
            break
        shift += 7
    if value > 0x7FFFFFFF or offset + value > limit:
        raise InputError(f"{label} string exceeds the MG header range")
    try:
        text = data[offset:offset + value].decode("utf-8")
    except UnicodeDecodeError as exc:
        raise InputError(f"{label} is not valid UTF-8") from exc
    return text, offset + value


def inspect_mg_header(data):
    """Validate MGSC v1 header tables and every block/line offset range."""
    if len(data) < 20 or data[:4] != b"MGSC":
        raise InputError("not an MGSC file or truncated fixed header")
    version, block_count, line_count, data_length = struct.unpack_from("<4i", data, 4)
    if version != 1:
        raise InputError(f"unsupported MGSC version {version}")
    if block_count < 0 or line_count < 0 or data_length < 0:
        raise InputError("negative block count, line count, or data length")
    if data_length > len(data) - 20:
        raise InputError("data segment extends past end of file")

    data_start = len(data) - data_length
    offset = 20
    block_offsets = []
    block_names = set()
    for index in range(block_count):
        name, offset = _read_7bit_string(data, offset, data_start, f"block[{index}] name")
        if not name:
            raise InputError(f"block[{index}] has an empty name")
        if name in block_names:
            raise InputError(f"duplicate block name {name!r}")
        block_names.add(name)
        block_offset, offset = _read_i32(data, offset, data_start, f"block[{name}] offset")
        if not 0 <= block_offset <= data_length:
            raise InputError(f"block[{name}] offset {block_offset} outside data range 0..{data_length}")
        block_offsets.append(block_offset)

    line_offsets = []
    for index in range(line_count):
        line_offset, offset = _read_i32(data, offset, data_start, f"line[{index}] offset")
        if not 0 <= line_offset <= data_length:
            raise InputError(f"line[{index}] offset {line_offset} outside data range 0..{data_length}")
        line_offsets.append(line_offset)

    if offset != data_start:
        raise InputError(f"header tables end at {offset}, expected data start {data_start}")

    return {
        "version": version,
        "block_count": block_count,
        "line_count": line_count,
        "data_length": data_length,
        "data_start": data_start,
        "block_offset_min": min(block_offsets) if block_offsets else None,
        "block_offset_max": max(block_offsets) if block_offsets else None,
        "line_offset_min": min(line_offsets) if line_offsets else None,
        "line_offset_max": max(line_offsets) if line_offsets else None,
    }


def _find_child(parent, name):
    if not parent or not parent.is_dir():
        return None
    matches = [item for item in parent.iterdir() if item.name.casefold() == name.casefold()]
    if len(matches) > 1:
        raise InputError(f"case-insensitive path collision under {parent}: {name}")
    return matches[0] if matches else None


def source_priority(chapter, chinese_enabled=True):
    if chapter == 8:
        # The fan patch stores Chinese in the English text slot of its update scripts.
        return ("CompiledUpdateScripts", "CompiledScripts")
    if chinese_enabled:
        return ("CompiledChineseScripts", "CompiledUpdateScripts", "CompiledScripts")
    return ("CompiledUpdateScripts", "CompiledScripts")


def _inspect_candidate(path, source, sa_root):
    record = {
        "name": path.name,
        "stem": path.stem,
        "source": source,
        "path": path.relative_to(sa_root).as_posix(),
        "valid": False,
        "error": None,
    }
    try:
        raw = path.read_bytes()
        record.update({
            "size": len(raw),
            "sha256": sha256_bytes(raw),
            "md5": hashlib.md5(raw).hexdigest().upper(),
            "mg_header": inspect_mg_header(raw),
        })
        record["valid"] = True
    except (OSError, InputError) as exc:
        record["error"] = str(exc)
    return record


def _safe_candidate(record):
    return {key: value for key, value in record.items() if not key.startswith("_")}


def choose_script(candidates, priority):
    """Choose the highest-priority existing MG; never hide a damaged winner."""
    for source in priority:
        matches = candidates.get(source, [])
        if len(matches) > 1:
            names = ", ".join(item["name"] for item in matches)
            raise InputError(f"case-insensitive MG filename conflict in {source}: {names}")
        if matches:
            candidate = matches[0]
            if not candidate["valid"]:
                raise InputError(
                    f"selected {source}/{candidate['name']} is damaged; lower-priority fallback blocked: "
                    f"{candidate['error']}"
                )
            return candidate
    return None


def _list_script_files(directory, suffix):
    if not directory or not directory.is_dir():
        return []
    return sorted(
        (item for item in directory.iterdir() if item.is_file() and item.suffix.casefold() == suffix),
        key=lambda item: (item.name.casefold(), item.name),
    )


def scan_script_sources(streaming_assets, chapter, chinese_enabled=True):
    """Inventory MG candidates and resolve one source per script name."""
    sa_root = Path(streaming_assets)
    priority = source_priority(chapter, chinese_enabled)
    directories = {}
    candidate_map = {}
    errors = []
    all_candidates = []

    for source in SCRIPT_DIRS:
        try:
            directory = _find_child(sa_root, source)
        except InputError as exc:
            errors.append({"code": "directory_case_conflict", "path": str(sa_root), "message": str(exc)})
            directory = None
        files = _list_script_files(directory, ".mg")
        directories[source] = {
            "present": directory is not None,
            "empty": directory is not None and not files,
            "path": directory.relative_to(sa_root).as_posix() if directory else None,
            "mg_count": len(files),
        }
        for path in files:
            candidate = _inspect_candidate(path, source, sa_root)
            all_candidates.append(candidate)
            candidate_map.setdefault(path.stem.casefold(), {}).setdefault(source, []).append(candidate)
            if not candidate["valid"]:
                errors.append({
                    "code": "invalid_mg",
                    "path": candidate["path"],
                    "message": candidate["error"],
                })

    text_map = {}
    text_dirs = {}
    for source in TEXT_DIRS:
        try:
            directory = _find_child(sa_root, source)
        except InputError as exc:
            errors.append({"code": "directory_case_conflict", "path": str(sa_root), "message": str(exc)})
            directory = None
        files = _list_script_files(directory, ".txt")
        text_dirs[source] = {
            "present": directory is not None,
            "txt_count": len(files),
            "path": directory.relative_to(sa_root).as_posix() if directory else None,
        }
        for path in files:
            text_map.setdefault(path.stem.casefold(), []).append(path.relative_to(sa_root).as_posix())

    resolved = []
    for key in sorted(candidate_map):
        by_source = candidate_map[key]
        candidates = [item for source in SCRIPT_DIRS for item in by_source.get(source, [])]
        try:
            selected = choose_script(by_source, priority)
        except InputError as exc:
            winner = next((by_source.get(source, [None])[0] for source in priority if by_source.get(source)), None)
            errors.append({
                "code": "selected_mg_invalid_or_ambiguous",
                "path": winner["path"] if winner else None,
                "message": str(exc),
            })
            selected = None
            status = "blocked"
            reason = str(exc)
        else:
            status = "selected" if selected else "missing"
            reason = (
                f"first existing MG in {', '.join(priority)}" if selected
                else f"no MG in {', '.join(priority)}"
            )
        hashes = {item.get("sha256") for item in candidates if item.get("sha256")}
        source_names = {item["source"] for item in candidates}
        same_name_txt = sorted(text_map.get(key, []))
        resolved.append({
            "script": selected["name"] if selected else (candidates[0]["name"] if candidates else key + ".mg"),
            "key": key,
            "status": status,
            "selected": _safe_candidate(selected) if selected else None,
            "alternates": [_safe_candidate(item) for item in candidates if item is not selected],
            "selection_reason": reason,
            "shadowed_source_conflict": len(source_names) > 1 and len(hashes) > 1,
            "same_name_txt_ignored": same_name_txt,
        })

    txt_stems = set(text_map)
    selected_stems = set(candidate_map)
    txt_without_mg = sorted(text_map[key][0] for key in txt_stems - selected_stems)
    non_ascii = sorted(item["path"] for item in all_candidates if not item["name"].isascii())
    return {
        "priority": list(priority),
        "directories": directories,
        "text_directories": text_dirs,
        "candidate_count": len(all_candidates),
        "valid_candidate_count": sum(1 for item in all_candidates if item["valid"]),
        "candidate_files": [_safe_candidate(item) for item in all_candidates],
        "resolved_scripts": resolved,
        "txt_without_mg": txt_without_mg,
        "non_ascii_mg_paths": non_ascii,
        "errors": errors,
    }


def _index_check(index_path, source_dir, extension, kind, sa_root):
    result = {
        "path": index_path.relative_to(sa_root).as_posix() if index_path else None,
        "kind": kind,
        "present": index_path is not None,
        "entries": 0,
        "matched": 0,
        "issues": [],
        "ignored_entries": [],
    }
    if not index_path:
        result["status"] = "missing"
        return result
    try:
        entries = json.loads(index_path.read_text(encoding="utf-8-sig"))
    except (OSError, UnicodeError, json.JSONDecodeError) as exc:
        result["status"] = "invalid_json"
        result["issues"].append({"name": None, "reason": f"cannot parse index: {exc}"})
        return result
    if not isinstance(entries, list):
        result["status"] = "invalid_format"
        result["issues"].append({"name": None, "reason": "index root is not a list"})
        return result
    result["entries"] = len(entries)
    if not source_dir or not source_dir.is_dir():
        result["status"] = "missing_source_directory"
        result["issues"].append({"name": None, "reason": "index target directory is missing"})
        return result

    target_files = _list_script_files(source_dir, extension)
    targets = {}
    for target in target_files:
        targets.setdefault(target.stem.casefold(), []).append(target)
    seen = set()
    for index, entry in enumerate(entries):
        if not isinstance(entry, dict):
            result["issues"].append({"name": None, "reason": f"entry[{index}] is not an object"})
            continue
        name = entry.get("name")
        if not isinstance(name, str) or not name or Path(name).name != name or "/" in name or "\\" in name:
            result["issues"].append({"name": str(name), "reason": f"entry[{index}] has an unsafe name"})
            continue
        stem = Path(name).stem if Path(name).suffix.casefold() == extension else name
        key = stem.casefold()
        if key in seen:
            result["issues"].append({"name": name, "reason": "duplicate case-insensitive index name"})
            continue
        seen.add(key)
        matches = targets.get(key, [])
        if not matches:
            if (
                name.casefold() == "dummy"
                and extension == ".txt"
                and entry.get("length") == 21
                and str(entry.get("md5String", "")).upper() == "63D9CE6C84AEB174FA6FB941D815D310"
            ):
                result["ignored_entries"].append({"name": name, "reason": "known optional dummy sentinel has no source TXT"})
                continue
            result["issues"].append({"name": name, "reason": f"indexed {extension} file is missing"})
            continue
        if len(matches) > 1:
            result["issues"].append({"name": name, "reason": "case-insensitive target filename conflict"})
            continue
        target = matches[0]
        try:
            actual = hash_file(target)
        except OSError as exc:
            result["issues"].append({"name": name, "reason": f"cannot read indexed file: {exc}"})
            continue
        expected_size = entry.get("length")
        expected_md5 = entry.get("md5String")
        if not isinstance(expected_size, int) or isinstance(expected_size, bool):
            result["issues"].append({"name": name, "reason": "index length is missing or not an integer"})
        elif expected_size != actual["size"]:
            result["issues"].append({
                "name": name,
                "reason": f"length mismatch: index={expected_size}, file={actual['size']}",
            })
        elif not isinstance(expected_md5, str) or not re.fullmatch(r"[0-9a-fA-F]{32}", expected_md5):
            result["issues"].append({"name": name, "reason": "index MD5 is missing or malformed"})
        elif expected_md5.upper() != actual["md5"]:
            result["issues"].append({"name": name, "reason": "MD5 mismatch"})
        else:
            result["matched"] += 1
    result["status"] = "ok" if not result["issues"] else "mismatch"
    if result["status"] == "ok" and result["ignored_entries"]:
        result["status"] = "ok_with_ignored_sentinel"
    return result


def _relative_meta(path, data_root, required, role, hash_always=False):
    result = {
        "path": path.relative_to(data_root).as_posix(),
        "required": required,
        "role": role,
        "present": path.is_file(),
    }
    if not result["present"]:
        return result
    try:
        result["size"] = path.stat().st_size
        if hash_always or result["size"] <= 1024 * 1024:
            result["sha256"] = hash_file(path)["sha256"]
        else:
            result["sha256"] = None
            result["hash_skipped"] = "file exceeds 1 MiB; large shared asset not rehashed"
    except OSError as exc:
        result["read_error"] = str(exc)
    return result


def _resolve_relative(root, relative):
    current = root
    for part in Path(relative).parts:
        current = _find_child(current, part)
        if current is None:
            return None
    return current


def _chapter_install(root, chapter):
    suffix = re.compile(rf"^(?:寒蝉鸣泣之时)?(?:：|:)\s*0?{chapter}.*篇$", re.IGNORECASE)
    matches = []
    for item in root.iterdir():
        if not item.is_dir() or not suffix.match(item.name):
            continue
        data = _find_child(item, f"HigurashiEp{chapter:02d}_Data")
        if data and data.is_dir():
            matches.append((item, data))
    if len(matches) > 1:
        raise InputError(f"multiple chapter {chapter} installations found: " + ", ".join(p.name for p, _ in matches))
    return matches[0] if matches else (None, None)


def _validate_indexes(sa_root, chapter, errors):
    results = []
    chinese_dir = _find_child(sa_root, "CompiledChineseScripts")
    update_dir = _find_child(sa_root, "CompiledUpdateScripts")
    txt_dir = _find_child(sa_root, "Update")

    scripts_index = _find_child(chinese_dir, "scriptsInfo.json") if chinese_dir else None
    script_result = _index_check(scripts_index, chinese_dir, ".mg", "compiled_mg", sa_root)
    script_result["expected"] = chapter <= 7
    if chapter <= 7 and scripts_index is None:
        script_result["status"] = "missing_expected_index"
        script_result["issues"].append({"name": None, "reason": "scriptsInfo.json is expected for chapters 1–7"})
    results.append(script_result)

    txt_index = _find_child(update_dir, "txtInfoDictionary.json") if update_dir else None
    txt_result = _index_check(txt_index, txt_dir, ".txt", "source_txt", sa_root)
    txt_result["expected"] = chapter != 6
    if chapter != 6 and txt_index is None:
        txt_result["status"] = "missing_expected_index"
        txt_result["issues"].append({"name": None, "reason": "txtInfoDictionary.json is expected for this chapter"})
    if chapter == 8 and txt_result["present"]:
        txt_result["note"] = "This index hashes Update/*.txt source files; it does not validate CompiledUpdateScripts/*.mg."
    results.append(txt_result)

    for item in results:
        if item["status"] not in ("ok", "ok_with_ignored_sentinel", "missing") and item["issues"]:
            for issue in item["issues"]:
                errors.append({
                    "code": "index_validation",
                    "path": item["path"],
                    "message": f"{item['kind']} {issue['name'] or ''}: {issue['reason']}".strip(),
                })
    return results


def _collect_auxiliary(data_root, sa_root, chapter, errors):
    specs = [("Managed/Assembly-CSharp.dll", True, "chapter version DLL", True)]
    specs.append(("Managed/Assembly-CSharp.version.txt", False, "optional patch version note", False))
    specs.append(("sharedassets0.assets", chapter == 8, "Unity UI/localization asset", False))
    if chapter <= 7:
        specs.append(("tips.json", True, "tips metadata", False))
        if chapter == 4:
            specs.append(("chapterjump.json", False, "chapter-jump metadata", False))
    else:
        for name in ("fragmentdata.txt", "globalflags.txt", "localflags.txt", "tips.txt"):
            specs.append((f"StreamingAssets/Data/{name}", True, "chapter 8 progression data", False))

    files = []
    dll_sha = None
    version_text = None
    for relative, required, role, hash_always in specs:
        try:
            path = _resolve_relative(data_root, relative)
        except InputError as exc:
            path = None
            errors.append({"code": "auxiliary_path_conflict", "path": relative, "message": str(exc)})
        if path is None:
            # Retain the canonical relative path in the report when a required file is absent.
            record = {"path": relative, "required": required, "role": role, "present": False}
        else:
            record = _relative_meta(path, data_root, required, role, hash_always)
            record["path"] = relative.replace("\\", "/") if path.relative_to(data_root).as_posix() == relative else path.relative_to(data_root).as_posix()
            if relative.endswith("Assembly-CSharp.dll") and record.get("present"):
                dll_sha = record.get("sha256")
            if relative.endswith("Assembly-CSharp.version.txt") and record.get("present"):
                try:
                    version_text = path.read_text(encoding="utf-8-sig", errors="replace").strip()
                except OSError as exc:
                    record["read_error"] = str(exc)
        if required and not record["present"]:
            errors.append({"code": "missing_auxiliary", "path": record["path"], "message": f"required auxiliary file missing: {role}"})
        files.append(record)
    return files, dll_sha, version_text


def inspect_pc_root(pc_root, chinese_enabled=True):
    root = Path(pc_root).expanduser().resolve()
    if not root.is_dir():
        raise InputError(f"PC root is not a directory: {root}")
    report = {
        "schema_version": 1,
        "generated_at": datetime.now().astimezone().isoformat(timespec="seconds"),
        "pc_root": str(root),
        "chinese_enabled": bool(chinese_enabled),
        "selection_policy": {
            "chapter_1_to_7": list(source_priority(1, chinese_enabled)),
            "chapter_8": list(source_priority(8, chinese_enabled)),
            "txt_policy": "TXT files are inventoried as source/index inputs and never override a compiled MG.",
            "damaged_winner": "A damaged highest-priority MG is reported as an error; lower-priority sources are not used.",
        },
        "reference_source_distribution_from_handoff": {
            "CompiledChineseScripts": 497,
            "CompiledUpdateScripts": 132,
            "CompiledScripts": 10,
            "note": "Comparison only; different patch versions are not required to match these counts.",
        },
        "chapters": [],
        "errors": [],
    }
    csv_rows = []
    global_errors = report["errors"]

    for chapter in range(1, 9):
        chapter_errors = []
        try:
            install_dir, data_root = _chapter_install(root, chapter)
        except InputError as exc:
            install_dir = data_root = None
            chapter_errors.append({"code": "chapter_directory_conflict", "path": str(root), "message": str(exc)})
        if data_root is None:
            chapter_errors.append({"code": "missing_chapter", "path": None, "message": f"chapter {chapter} installation or HigurashiEp{chapter:02d}_Data is missing"})
            chapter_record = {
                "chapter": chapter,
                "title": CHAPTER_TITLES[chapter],
                "installation_dir": install_dir.name if install_dir else None,
                "data_dir": None,
                "dll_sha256": None,
                "directories": {},
                "indexes": [],
                "auxiliary_files": [],
                "scripts": {"candidate_count": 0, "selected_count": 0, "source_distribution": {}, "resolved_scripts": []},
                "errors": chapter_errors,
            }
            report["chapters"].append(chapter_record)
            global_errors.extend({"chapter": chapter, **error} for error in chapter_errors)
            continue

        try:
            sa_root = _find_child(data_root, "StreamingAssets")
        except InputError as exc:
            sa_root = None
            chapter_errors.append({"code": "streaming_assets_path_conflict", "path": None, "message": str(exc)})
        auxiliary_files, dll_sha, version_text = _collect_auxiliary(data_root, sa_root, chapter, chapter_errors)

        if sa_root is None or not sa_root.is_dir():
            chapter_errors.append({"code": "missing_streaming_assets", "path": None, "message": "StreamingAssets directory is missing"})
            scan = {
                "priority": list(source_priority(chapter, chinese_enabled)),
                "directories": {}, "text_directories": {}, "candidate_count": 0,
                "valid_candidate_count": 0, "candidate_files": [], "resolved_scripts": [],
                "txt_without_mg": [], "non_ascii_mg_paths": [],
                "errors": [{"code": "missing_streaming_assets", "path": None, "message": "StreamingAssets directory is missing"}],
            }
            indexes = []
        else:
            scan = scan_script_sources(sa_root, chapter, chinese_enabled)
            chapter_errors.extend(scan["errors"])
            indexes = _validate_indexes(sa_root, chapter, chapter_errors)

        source_distribution = {}
        for resolution in scan["resolved_scripts"]:
            selected = resolution["selected"]
            if resolution["status"] == "selected" and selected:
                source_distribution[selected["source"]] = source_distribution.get(selected["source"], 0) + 1
                alternate_paths = [item["path"] for item in resolution["alternates"]]
                conflict = bool(resolution["shadowed_source_conflict"])
                csv_rows.append({
                    "chapter": chapter,
                    "path": selected["path"],
                    "sha256": selected["sha256"],
                    "source": selected["source"],
                    "selection_reason": resolution["selection_reason"],
                    "alternates": json.dumps(alternate_paths, ensure_ascii=False, separators=(",", ":")),
                    "content_conflict": str(conflict).lower(),
                    "same_name_txt_ignored": json.dumps(resolution["same_name_txt_ignored"], ensure_ascii=False, separators=(",", ":")),
                    "mg_version": selected["mg_header"]["version"],
                    "block_count": selected["mg_header"]["block_count"],
                    "line_count": selected["mg_header"]["line_count"],
                    "data_length": selected["mg_header"]["data_length"],
                })

        script_errors = [error for error in chapter_errors if error.get("code") in {
            "invalid_mg", "selected_mg_invalid_or_ambiguous", "directory_case_conflict",
        }]
        chapter_record = {
            "chapter": chapter,
            "title": CHAPTER_TITLES[chapter],
            "installation_dir": install_dir.name,
            "data_dir": data_root.name,
            "version_note": version_text,
            "dll_sha256": dll_sha,
            "directories": scan["directories"],
            "text_directories": scan["text_directories"],
            "indexes": indexes,
            "auxiliary_files": auxiliary_files,
            "scripts": {
                "priority": scan["priority"],
                "candidate_count": scan["candidate_count"],
                "valid_candidate_count": scan["valid_candidate_count"],
                "selected_count": sum(1 for row in scan["resolved_scripts"] if row["status"] == "selected"),
                "source_distribution": source_distribution,
                "txt_without_mg": scan["txt_without_mg"],
                "non_ascii_mg_paths": scan["non_ascii_mg_paths"],
                "candidate_files": scan["candidate_files"],
                "resolved_scripts": scan["resolved_scripts"],
                "errors": script_errors,
            },
            "errors": chapter_errors,
        }
        report["chapters"].append(chapter_record)
        global_errors.extend({"chapter": chapter, **error} for error in chapter_errors)

    total_distribution = {}
    for chapter in report["chapters"]:
        for source, count in chapter["scripts"].get("source_distribution", {}).items():
            total_distribution[source] = total_distribution.get(source, 0) + count
    report["summary"] = {
        "chapter_count": 8,
        "candidate_mg_count": sum(chapter["scripts"].get("candidate_count", 0) for chapter in report["chapters"]),
        "valid_candidate_mg_count": sum(chapter["scripts"].get("valid_candidate_count", 0) for chapter in report["chapters"]),
        "selected_mg_count": len(csv_rows),
        "selected_source_distribution": total_distribution,
        "error_count": len(global_errors),
        "status": "ok" if not global_errors else "errors",
    }
    return report, csv_rows


def _markdown_report(report, command):
    summary = report["summary"]
    lines = [
        "# P1.2 输入盘点与脚本来源",
        "",
        f"- 生成时间：`{report['generated_at']}`",
        f"- PC 根目录：`{report['pc_root']}`",
        f"- 中文选择：`{'开启' if report['chinese_enabled'] else '关闭'}`",
        f"- 检查状态：`{summary['status']}`；错误数：{summary['error_count']}",
        f"- 可运行命令：`{command}`",
        "",
        "## 汇总",
        "",
        f"- 八章 MG 候选：{summary['candidate_mg_count']} 个，头表有效：{summary['valid_candidate_mg_count']} 个。",
        f"- 当前选择：{summary['selected_mg_count']} 个。",
        "- 选择来源：" + (", ".join(f"`{key}` {value}" for key, value in sorted(summary["selected_source_distribution"].items())) or "无"),
        "- 交接基准中文开启候选分布：`CompiledChineseScripts` 497、`CompiledUpdateScripts` 132、`CompiledScripts` 10；仅用于版本差异比较。",
        "- `txtInfoDictionary.json` 按 `Update/*.txt` 的长度和 MD5 校验，不用于校验 MG。TXT 永不覆盖已编译 MG。",
        "",
        "## 分章结果",
        "",
        "| 章 | DLL SHA-256 | 候选 MG | 有效 MG | 选中 MG | 来源分布 | 索引状态 | 辅助文件缺失 |",
        "|---:|---|---:|---:|---:|---|---|---|",
    ]
    for chapter in report["chapters"]:
        idx_status = ", ".join(f"{item['kind']}={item['status']} ({item['matched']}/{item['entries']})" for item in chapter["indexes"]) or "未检查"
        missing_aux = [item["path"] for item in chapter["auxiliary_files"] if item.get("required") and not item.get("present")]
        dist = ", ".join(f"{name.removeprefix('Compiled')}:{count}" for name, count in sorted(chapter["scripts"].get("source_distribution", {}).items())) or "—"
        lines.append(
            f"| {chapter['chapter']} | `{chapter['dll_sha256'] or '缺失'}` | "
            f"{chapter['scripts'].get('candidate_count', 0)} | {chapter['scripts'].get('valid_candidate_count', 0)} | "
            f"{chapter['scripts'].get('selected_count', 0)} | {dist} | {idx_status} | "
            f"{', '.join(missing_aux) if missing_aux else '—'} |"
        )
    lines.extend(["", "## 特殊规则与异常", ""])
    lines.append("- 第 6 章若更新脚本目录为空，按逐文件规则回退到中文或基础目录；缺少版本说明文件单独记录为可选项。")
    lines.append("- `txtInfoDictionary.json` 中无配套 TXT 的 `dummy` 占位条目作为已知可选哨兵记录在索引 `ignored_entries`，不计为哈希校验通过或输入错误。")
    lines.append("- 第 7 章不同目录的同名调用脚本会记录每个候选和最终优先级选择。")
    lines.append("- 第 8 章按 `CompiledUpdateScripts → CompiledScripts` 选脚本；补丁中文位于 English 文本槽。")
    if report["errors"]:
        lines.extend(["", "### 需要处理的错误", ""])
        for error in report["errors"]:
            lines.append(f"- 第 {error['chapter']} 章 `{error.get('code')}` `{error.get('path') or ''}`：{error.get('message')}")
    else:
        lines.append("- 本次输入未发现缺失必需文件、损坏 MG 或索引不匹配。")
    lines.append("")
    return "\n".join(lines)


def write_reports(report, csv_rows, report_dir, command):
    output = Path(report_dir)
    output.mkdir(parents=True, exist_ok=True)
    (output / "P1-inputs.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n"
    )
    columns = [
        "chapter", "path", "sha256", "source", "selection_reason", "alternates", "content_conflict",
        "same_name_txt_ignored", "mg_version", "block_count", "line_count", "data_length",
    ]
    with (output / "P1-script-sources.csv").open("w", encoding="utf-8-sig", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=columns, lineterminator="\n")
        writer.writeheader()
        writer.writerows(csv_rows)
    (output / "P1-inputs.md").write_text(_markdown_report(report, command), encoding="utf-8", newline="\n")


def main(argv=None):
    parser = argparse.ArgumentParser(description="Read-only Higurashi chapter input and MG source inventory")
    parser.add_argument("--pc-root", required=True, type=Path, help="parent directory containing the eight chapter installations")
    parser.add_argument("--report-dir", type=Path, default=ROOT / "reports", help="output directory; defaults to higu-runtime/reports")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--chinese-enabled", dest="chinese_enabled", action="store_true", help="prefer CompiledChineseScripts (default)")
    mode.add_argument("--chinese-disabled", dest="chinese_enabled", action="store_false", help="prefer update then base MG")
    parser.set_defaults(chinese_enabled=True)
    args = parser.parse_args(argv)
    try:
        report, csv_rows = inspect_pc_root(args.pc_root, args.chinese_enabled)
        command = "python -I -B -X utf8 " + " ".join(json.dumps(str(arg), ensure_ascii=False) for arg in sys.argv)
        write_reports(report, csv_rows, args.report_dir, command)
    except (InputError, OSError) as exc:
        parser.exit(2, f"inputs.py: {exc}\n")
    summary = report["summary"]
    print(
        f"chapters=8 candidates={summary['candidate_mg_count']} valid={summary['valid_candidate_mg_count']} "
        f"selected={summary['selected_mg_count']} errors={summary['error_count']} status={summary['status']}"
    )
    print(f"reports={Path(args.report_dir).resolve()}")
    return 0 if summary["status"] == "ok" else 1


if __name__ == "__main__":
    raise SystemExit(main())
