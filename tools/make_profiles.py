"""Generate chapter opcode profiles by reading installed DLL metadata and IL only."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import struct

import dnfile
from dnfile import base, enums


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def chapters(pc):
    for episode in range(1, 9):
        matches = sorted(pc.glob(f'*：{episode}*/HigurashiEp{episode:02}_Data'))
        if len(matches) != 1:
            raise ValueError(f'ep{episode:02}: expected one installation, found {len(matches)}')
        yield episode, matches[0]


def coded_index_size(self, tag_bits, table_names):
    # ECMA-335 II.24.2.6 requires a strict inequality at the row-count limit.
    largest = max((self._tables_rowcnt[enums.MetadataTables[name].value] or 0
                   for name in table_names if name), default=0)
    return 'H' if largest < (1 << (16 - tag_bits)) else 'I'


def read_pe(path):
    original = base.MDTableRow._clr_coded_index_struct_size
    base.MDTableRow._clr_coded_index_struct_size = coded_index_size
    try:
        return dnfile.dnPE(data=path.read_bytes(), clr_lazy_load=False)
    finally:
        base.MDTableRow._clr_coded_index_struct_size = original


def method_body(pe, method):
    header = pe.get_data(method.Rva, 12)
    if header[0] & 3 == 2:
        return pe.get_data(method.Rva + 1, header[0] >> 2)
    flags, _, size = struct.unpack_from('<HHI', header)
    if flags & 3 != 3:
        raise ValueError('unsupported IL method header')
    return pe.get_data(method.Rva + (flags >> 12) * 4, size)


def il_instructions(body):
    """Decode the deliberately small IL subset used by FillParamValues."""
    pos = 0
    while pos < len(body):
        start = pos
        op = body[pos]
        pos += 1
        arg = None
        if op in (0x72, 0x73, 0x7e, 0x6f, 0x28):
            arg = struct.unpack_from('<I', body, pos)[0]
            pos += 4
        elif op == 0x1f:
            arg = struct.unpack_from('<b', body, pos)[0]
            pos += 1
        elif op == 0x20:
            arg = struct.unpack_from('<i', body, pos)[0]
            pos += 4
        elif 0x15 <= op <= 0x1e:
            arg = op - 0x16
        elif op not in (0, 0x2a):
            raise ValueError(f'unsupported FillParamValues IL 0x{op:02x} at {start}')
        yield start, op, arg


def declarations(pe, method):
    body = method_body(pe, method)
    records = []
    pending = []
    for offset, op, arg in il_instructions(body):
        if op == 0x72:
            if arg >> 24 != 0x70:
                raise ValueError('ldstr has an invalid token')
            pending.append(('string', pe.net.user_strings.get(arg & 0xffffff).value))
        elif 0x15 <= op <= 0x20:
            pending.append(('int', arg))
        elif op == 0x7e:
            table = pe.net.mdtables.tables[arg >> 24]
            field = table.rows[(arg & 0xffffff) - 1]
            if str(field.Name) == 'Empty':
                pending.append(('string', ''))
            elif str(field.Name) != 'paramLookup':
                raise ValueError(f'unexpected static field {field.Name}')
        elif op == 0x73:
            ctor = pe.net.mdtables.MethodDef.rows[(arg & 0xffffff) - 1]
            if str(ctor.Name) != '.ctor' or [x[0] for x in pending] != ['string', 'int', 'string']:
                raise ValueError(f'invalid OpType declaration at IL {offset}')
            alias, opcode, signature = [x[1] for x in pending]
            if any(c not in 'isvb' for c in signature):
                raise ValueError(f'invalid signature for {alias}')
            records.append(dict(alias=alias, id=opcode, signature=signature, il_offset=offset))
            pending.clear()
    if pending or not records:
        raise ValueError('incomplete FillParamValues declarations')
    return records, body


def enum_values(pe, typedef):
    fields = {f.row_index: str(f.row.Name) for f in typedef.FieldList
              if str(f.row.Name) != 'value__'}
    values = {}
    for row in pe.net.mdtables.Constant:
        if row.Parent.table.name == 'Field' and row.Parent.row_index in fields:
            blob = row.Value.value
            if row.Type != 8 or len(blob) != 4:
                raise ValueError('expected an int32 opcode enum constant')
            number = struct.unpack('<i', blob)[0]
            if number in values:
                raise ValueError('duplicate enum number')
            values[number] = fields[row.Parent.row_index]
    if len(values) != len(fields):
        raise ValueError('missing enum constants')
    return values


def extract(path):
    pe = read_pe(path)
    try:
        types = {str(t.TypeName): t for t in pe.net.mdtables.TypeDef}
        method = next(m.row for m in types['OperationHandler'].MethodList
                      if str(m.row.Name) == 'FillParamValues')
        names = enum_values(pe, types['BurikoOperations'])
        records, body = declarations(pe, method)
        signatures = {-1: ''}
        aliases = []
        for record in records:
            number = record['id']
            if number not in names:
                raise ValueError(f'IL opcode {number} is absent from enum')
            if number in signatures and signatures[number] != record['signature']:
                raise ValueError(f'conflicting signature at {number}')
            signatures[number] = record['signature']
            if names[number] != record['alias']:
                aliases.append(dict(record, name=names[number]))
        missing = {n: name for n, name in names.items() if n not in signatures}
        # These enum-only operations have no compiler registrations. Their runtime
        # readers are checked separately and recorded in the generated metadata.
        enum_only = {'Return': '', 'HideWindow': '', 'Update': '', 'NullOp': ''}
        for number, name in missing.items():
            if name not in enum_only:
                raise ValueError(f'no DLL compiler signature for {number} {name}')
            signatures[number] = enum_only[name]
        rows = [(n, name, signatures[n]) for n, name in sorted(names.items())]
        runtime_names = {alias['alias']: dict(name=alias['name'], id=alias['id'],
                                               signature=alias['signature'])
                         for alias in aliases}
        runtime_signatures = {'GetRandomNumber': 'i', 'ActivateScreenEffectForcedly': 'b',
                              'ChangeBustshot': 'isib', 'DisplayWindow': '', 'DrawFragment': 'ssi',
                              'SetColorOfMessage': 'biii', 'SetValidityOfLoading': 'b',
                              'StopFragment': 'i', 'RotateBG': 'iiii'}
        runtime_names.update({name: dict(name=name, id=None, signature=signature)
                              for name, signature in runtime_signatures.items()})
        evidence = dict(dll_sha256=sha256(path.read_bytes()),
                        runtime_names=runtime_names,
                        fill_param_values_sha256=sha256(body),
                        fill_param_values_rva=method.Rva,
                        enum_constants=len(names), declarations=len(records), aliases=aliases,
                        enum_only=[dict(id=n, name=name, signature=signatures[n])
                                   for n, name in missing.items()],
                        metadata_index_rule='row_count < 2**(16-tag_bits)',
                        method_def_rows=pe.net.mdtables.MethodDef.num_rows,
                        member_ref_row_size=pe.net.mdtables.MemberRef.row_size)
        return rows, evidence
    finally:
        pe.close()


def generate(pc, output):
    results = []
    for episode, data in chapters(pc):
        dll = data / 'Managed/Assembly-CSharp.dll'
        rows, evidence = extract(dll)
        output.mkdir(parents=True, exist_ok=True)
        target = output / f'ep{episode:02}.tsv'
        with target.open('w', encoding='utf-8', newline='') as stream:
            writer = csv.writer(stream, delimiter='\t', lineterminator='\n')
            writer.writerow(['id', 'name', 'signature'])
            writer.writerows(rows)
        version = data / 'Managed/Assembly-CSharp.version.txt'
        versions = sorted(data.rglob('Assembly-CSharp.version.txt'))
        if versions:
            version = versions[0]
        evidence.update(chapter=episode, mgsc_version=1, profile=target.name,
                        profile_sha256=sha256(target.read_bytes()),
                        dll_relative_path='Managed/Assembly-CSharp.dll',
                        version_text=version.read_text(encoding='utf-8-sig').strip() if version.is_file() else None,
                        script_priority=(['CompiledChineseScripts'] if episode < 8 else []) +
                                        ['CompiledUpdateScripts', 'CompiledScripts'],
                        chinese_text_slot='English',
                        special_entry='fragment system' if episode >= 7 else 'init/main')
        (output / f'ep{episode:02}.json').write_text(
            json.dumps(evidence, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
        results.append(evidence)
        print(f'ep{episode:02}: {len(rows)} opcodes, DLL {evidence["dll_sha256"][:12]}, {target.name}', flush=True)
    return results


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--pc-root', type=Path, required=True)
    parser.add_argument('--profiles', type=Path, required=True)
    args = parser.parse_args()
    generate(args.pc_root.resolve(), args.profiles.resolve())
