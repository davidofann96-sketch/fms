"""准备第70表具名安装包；不连接数据库、不执行SQL或授予安装许可。"""
import argparse
import copy
import hashlib
import json
from pathlib import Path
import re
import runpy

ROOT = Path(__file__).absolute().parents[1]
GUARD = runpy.run_path(str(ROOT / 'scripts/archive-source-version.py'))
local, require = GUARD['local'], GUARD['require']
SOURCE = 'sql/migrations/tenant-table-groups/V1_1_0__role_field_permission.sql'
NAME = 'role_field_permission'
REFERENCE = 'tmp_expected_0070'
# 本次只支持已保全并复核的69企业／22公共目录；数量不代替基线版本。
BASELINE_SHA256 = 'BF198262A71D724D72CD1272C3AB392F2DF987C64278B3B4D22D800C00775269'


def digest(data):
    return hashlib.sha256(data).hexdigest().upper()


def read_json(path, names):
    path = local(path)
    require(path.name in names, 'INPUT_NAME')
    require(path.is_file(), 'INPUT_FILE_REQUIRED')
    data = path.read_bytes()
    return json.loads(data.decode('utf-8-sig')), digest(data), data


def prepare(baseline_path, target_path, capture_path, output):
    baseline, baseline_hash, baseline_bytes = read_json(baseline_path,
        {'catalog-before.json', 'baseline-catalog.json', 'tenant-table-catalog.json', 'baseline.json'})
    target, target_hash, target_bytes = read_json(target_path,
        {'catalog-70-candidate.json', 'target-catalog.json', 'tenant-table-catalog.json', 'target.json'})
    capture, capture_hash, _ = read_json(capture_path, {'capture.json'})
    require(baseline_hash == BASELINE_SHA256, 'BASELINE_VERSION_NOT_SUPPORTED')
    source_bytes = local(ROOT / SOURCE).read_bytes()
    source_hash = digest(source_bytes)
    source_sql = source_bytes.decode('utf-8-sig')
    columns = []
    for line in source_sql.splitlines():
        match = re.match(r'\s*`([a-z_]+)`\s+([A-Z]+)\b', line)
        if match:
            columns.append({'name': match[1], 'type': match[2],
                'definition': re.sub(r'^`([a-z_]+)`', r'\1', line.strip().rstrip(','))})
    names = [column['name'] for column in columns]
    require(names == ['role_id', 'resource_code', 'field_code', 'access_level', 'revision', 'create_time', 'update_time'], 'FIELD_SOURCE_COLUMNS')
    require(capture['mode'] == 'Capture' and capture['sourcePath'] == SOURCE
        and capture['sourceSha256'] == source_hash and capture['logicalTable'] == NAME
        and capture['referenceName'] == REFERENCE and capture['columns'] == names
        and capture['primaryKey'] == names[:3], 'CAPTURE_SOURCE_MISMATCH')
    require(capture['target'] == {'server': '127.0.0.1', 'port': 3306, 'database': 'finance_test', 'requiredMySqlVersion': '8.0.12'}, 'CAPTURE_TARGET_MISMATCH')
    require(all(capture[key] is True for key in ('databaseConnected', 'referenceNameChecked',
        'permanentInventoryChecked', 'nativeStructureCollected', 'temporaryRemoved', 'clientClosed',
        'privateDirectoryRemoved')), 'CAPTURE_INCOMPLETE')
    phases = capture['phases']
    require([phase['name'] for phase in phases] == ['identity', 'before', 'create', 'show', 'columns', 'indexes', 'empty', 'drop', 'after']
        and all(phase['connectionId'] == capture['connectionId'] for phase in phases), 'CAPTURE_SESSION_MISMATCH')
    require(capture['permanentInventory']['before'] == capture['permanentInventory']['after'], 'CAPTURE_INVENTORY_CHANGED')
    native = capture['nativeStructure']
    require(native['emptyRowCount'] == 0 and type(native['emptyRowCount']) is int, 'CAPTURE_NOT_EMPTY')
    require([line.split('\t')[0] for line in native['fullColumns'].splitlines()] == names, 'CAPTURE_COLUMNS_MISMATCH')
    index_rows = [line.split('\t') for line in native['indexes'].splitlines()]
    require(len(index_rows) == 3 and all(row[0] == REFERENCE and row[1:4] == ['0', 'PRIMARY', str(i + 1)]
        and row[4] == names[i] for i, row in enumerate(index_rows)), 'CAPTURE_PRIMARY_MISMATCH')
    prefix, separator, show = native['showCreate'].partition('\t')
    require(separator and prefix == REFERENCE, 'CAPTURE_SHOW_HEADER')
    show = show.replace('\r\n', '\n').rstrip('\n')
    require(show.startswith('CREATE TEMPORARY TABLE `' + REFERENCE + '` (\n')
        and '\n) ENGINE=InnoDB ' in show, 'CAPTURE_SHOW_HEADER')
    require(type(baseline['enterprise_table_count']) is int and baseline['enterprise_table_count'] == 69
        and len([table for table in baseline['tables'] if table['ownership'] == 'enterprise']) == 69
        and not any(table['name'] == NAME for table in baseline['tables']), 'BASELINE_NOT_69')
    require(baseline['native_structure_reference']['format_version'] == 2, 'BASELINE_BINDING_FORMAT')
    expected = copy.deepcopy(baseline)
    keys = [line.strip().rstrip(',') for line in source_sql.splitlines() if line.strip().startswith('PRIMARY KEY')]
    require(len(keys) == 1, 'FIELD_SOURCE_PRIMARY')
    expected['tables'].append({'name': NAME, 'ownership': 'enterprise', 'definition_file': SOURCE,
        'definition_sha256': source_hash, 'columns': columns, 'keys': keys, 'source_nodes': [], 'definition_updates': []})
    expected['enterprise_table_count'] += 1
    expected['column_count'] += 7
    source = {'path': SOURCE, 'sha256': source_hash}
    expected['definition_inputs'].append(copy.deepcopy(source))
    binding = expected['native_structure_reference']['baseline']
    binding['definition_inputs'].append(copy.deepcopy(source))
    reference = binding['native_structure_reference']
    reference['tables'].append({'name': NAME, 'reference_name': REFERENCE, 'show_create': show})
    reference['definition_inputs_sha256'] = digest('\n'.join(item['path'] + '|' + item['sha256']
        for item in sorted(binding['definition_inputs'], key=lambda item: item['path'])).encode('utf-8'))
    require(json.dumps(target, sort_keys=True, ensure_ascii=False) == json.dumps(expected, sort_keys=True, ensure_ascii=False), 'TARGET_NOT_EXACT_FIELD_ADDITION')
    output = local(output)
    require(output.is_relative_to(ROOT / 'sql/install-packages') or output.is_relative_to(ROOT / 'tests/tmp'), 'OUTPUT_LOCATION')
    require(not output.exists(), 'OUTPUT_EXISTS')
    manifest = {'format_version': 1, 'purpose': '企业字段权限表具名安装包', 'logical_table': NAME,
        'template_code': Path(SOURCE).name, 'source_path': SOURCE, 'source_sha256': source_hash,
        'baseline_catalog_sha256': baseline_hash, 'target_catalog_sha256': target_hash,
        'capture_sha256': capture_hash, 'mysql_version': '8.0.12',
        'existing_enterprise_tables': 69, 'target_enterprise_tables': 70,
        'public_table_count': target['public_table_count'], 'sql_executed': False,
        'existing_data_policy': '保留原表、业务数据和版本记录；不默认生成字段授权。',
        'execution_gate': '真实目标、停写、精确备份恢复、版本核对及安装升级入口就绪后另行执行。',
        'files': {'schema.sql': source_hash, 'baseline-catalog.json': baseline_hash,
            'target-catalog.json': target_hash}}
    reference_bytes = (json.dumps(reference['tables'][-1], ensure_ascii=False, indent=2) + '\n').encode('utf-8')
    manifest['files']['native-reference.json'] = digest(reference_bytes)
    output.mkdir(parents=True, exist_ok=False)
    (output / 'schema.sql').write_bytes(source_bytes)
    (output / 'baseline-catalog.json').write_bytes(baseline_bytes)
    (output / 'target-catalog.json').write_bytes(target_bytes)
    (output / 'native-reference.json').write_bytes(reference_bytes)
    manifest_bytes = (json.dumps(manifest, ensure_ascii=False, indent=2) + '\n').encode('utf-8')
    (output / 'manifest.json').write_bytes(manifest_bytes)
    for name, expected_hash in manifest['files'].items():
        require(digest(local(output / name).read_bytes()) == expected_hash, 'OUTPUT_HASH_MISMATCH')
    return manifest


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('baseline', 'target', 'capture', 'output'):
        parser.add_argument('--' + name, required=True, type=Path)
    args = parser.parse_args()
    prepare(args.baseline, args.target, args.capture, args.output)
    print('TENANT_FIELD_INSTALL_PACKAGE_OK')
