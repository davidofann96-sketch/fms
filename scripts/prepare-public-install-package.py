"""准备固定公共迁移包；不连接数据库、不执行SQL，不授予安装许可。"""
import hashlib
import json
from pathlib import Path
import re
import runpy
import subprocess
import uuid

ROOT = Path(__file__).absolute().parents[1]
PATH_GUARD = runpy.run_path(str(ROOT / 'scripts/archive-source-version.py'))
local, require = PATH_GUARD['local'], PATH_GUARD['require']
HISTORY = runpy.run_path(str(ROOT / 'scripts/public-install-history.py'))
plan_history, version = HISTORY['plan_history'], HISTORY['version']
SOURCE_ROOT = ROOT / 'sql/migrations/tenant-directory'
JAVA = Path('F:/deve_env/java21/bin/java.exe')
NATIVE_HELPER = ROOT / 'scripts/java/PublicMigrationChecksum.java'
FLYWAY_JAR = ROOT / '.m2/repository/org/flywaydb/flyway-core/10.10.0/flyway-core-10.10.0.jar'

TOKEN = re.compile(r'''(?P<space>\s+|\ufeff)|(?P<comment>--(?=\s|$)[^\r\n]*|\#[^\r\n]*|/\*.*?\*/)|(?P<identifier>`(?:``|\\.|[^`\\])*`)|(?P<literal>'(?:''|\\.|[^'\\])*'|"(?:""|\\.|[^"\\])*")|(?P<word>[A-Za-z_][A-Za-z0-9_$]*)|(?P<symbol>.)''', re.DOTALL)

WECOM_CREATE_SPEC = """CREATE TABLE wecom_login_attempt (
id VARBINARY(16) NOT NULL COMMENT '_', tenant_id BIGINT NOT NULL COMMENT '_',
entry_reference LONGBLOB NOT NULL COMMENT '_', application_reference LONGBLOB NOT NULL COMMENT '_',
callback_reference LONGBLOB NOT NULL COMMENT '_', config_revision BIGINT NOT NULL COMMENT '_',
purpose VARBINARY(16) NOT NULL COMMENT '_', state_verifier VARBINARY(32) NOT NULL COMMENT '_',
issued_at DATETIME(6) NOT NULL COMMENT '_', expires_at DATETIME(6) NOT NULL COMMENT '_',
state VARBINARY(16) NOT NULL COMMENT '_', revision BIGINT NOT NULL COMMENT '_',
consumed_at DATETIME(6) NULL COMMENT '_', create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '_',
update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '_',
PRIMARY KEY (id), UNIQUE KEY uk_wecom_login_attempt_verifier (state_verifier)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin COMMENT='_';"""


def wecom_create_tokens(text):
    values = []
    for match in TOKEN.finditer(text):
        kind, value = match.lastgroup, match.group()
        if kind == 'space':
            require(re.fullmatch(r'[ \t\r\n\f]+', value), 'PUBLIC_WECOM_SOURCE_INVALID')
        elif kind == 'comment':
            require(value == '--' or value.startswith(('-- ', '--\t')), 'PUBLIC_WECOM_SOURCE_INVALID')
        elif kind == 'literal':
            require(re.fullmatch(r"'[^'\\]*'", value) and (values[-1:] == ['COMMENT'] or values[-2:] == ['COMMENT','=']),
                    'PUBLIC_WECOM_SOURCE_INVALID')
            values.append("'_'")
        else:
            require(kind == 'word' or kind == 'symbol' and value in '(),;=0123456789', 'PUBLIC_WECOM_SOURCE_INVALID')
            values.append(value)
    return values


def require_wecom_login_attempt_source(payload):
    require(wecom_create_tokens(payload.decode('utf-8', errors='strict')) == wecom_create_tokens(WECOM_CREATE_SPEC),
            'PUBLIC_WECOM_SOURCE_INVALID')


def require_auxiliary_preset_source(payload):
    codes = ('BRAND', 'DEPARTMENT', 'EMPLOYEE', 'SUPPLIER', 'CUSTOMER',
             'REGION', 'PROJECT', 'CUSTOM1', 'CUSTOM2', 'CUSTOM3')
    defaults = json.dumps(dict.fromkeys(codes, True), separators=(',', ':'))
    expected = ("CREATE TABLE system_auxiliary_type_preset_version ("
                "version_no BIGINT NOT NULL COMMENT '_', defaults_json JSON NOT NULL COMMENT '_', "
                "created_at_utc DATETIME(6) NOT NULL COMMENT '_', PRIMARY KEY (version_no)) "
                "ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC COMMENT='_'; "
                "INSERT INTO system_auxiliary_type_preset_version (version_no, defaults_json, created_at_utc) "
                f"VALUES (1, '{defaults}', UTC_TIMESTAMP(6));")

    def statement_tokens(sql):
        result = []
        for match in TOKEN.finditer(sql):
            kind, value = match.lastgroup, match.group()
            if kind == 'space':
                continue
            if kind == 'comment':
                require(value.startswith('-- '), 'PUBLIC_AUXILIARY_PRESET_SOURCE_INVALID')
                continue
            if kind == 'literal' and (result[-1:] == ['COMMENT'] or result[-2:] == ['COMMENT', '=']):
                require(re.fullmatch(r"'[^'\\]+'", value), 'PUBLIC_AUXILIARY_PRESET_SOURCE_INVALID')
                value = "'_'"
            result.append(value)
        return result

    require(statement_tokens(payload.decode('utf-8')) == statement_tokens(expected),
            'PUBLIC_AUXILIARY_PRESET_SOURCE_INVALID')


def guard_create_tables(payload, add_guard):
    text = payload.decode('utf-8', errors='strict')
    tokens = []
    for match in TOKEN.finditer(text):
        kind, value = match.lastgroup, match.group()
        if kind == 'comment' and value.startswith(('/*!', '/*+')):
            raise ValueError('EXECUTABLE_COMMENT_UNSUPPORTED')
        if kind == 'symbol' and (value in "'\"`" or text.startswith('/*', match.start())):
            raise ValueError('UNTERMINATED_SQL_TOKEN')
        if kind not in ('space', 'comment'):
            tokens.append((kind, value, match.start(), match.end()))
    insertions, names = [], []
    start = True
    for index, token in enumerate(tokens):
        if start and token[0] == 'word' and token[1].upper() == 'CREATE':
            tail = tokens[index + 1:]
            if not tail or tail[0][0] != 'word' or tail[0][1].upper() != 'TABLE':
                raise ValueError('CREATE_TABLE_REQUIRED')
            has_guard = [item[1].upper() for item in tail[1:4]] == ['IF', 'NOT', 'EXISTS']
            name_index = 4 if has_guard else 1
            if len(tail) <= name_index + 1 or tail[name_index][0] not in ('word', 'identifier') or tail[name_index + 1][1] != '(':
                raise ValueError('UNQUALIFIED_TABLE_REQUIRED')
            names.append(tail[name_index][1].strip('`').replace('``', '`'))
            if add_guard and not has_guard:
                insertions.append(tail[0][3])
        start = token[1] == ';'
    for position in reversed(insertions):
        text = text[:position] + ' IF NOT EXISTS' + text[position:]
    return text.encode('utf-8'), names


def digest(path):
    return hashlib.sha256(local(path).read_bytes()).hexdigest().upper()


def json_file(path):
    def unique(pairs):
        data = {}
        for key, value in pairs:
            require(key not in data, 'DUPLICATE_JSON_KEY')
            data[key] = value
        return data
    return json.loads(local(path).read_bytes().decode('utf-8-sig'), object_pairs_hook=unique)


def native_fingerprints(paths):
    paths = [local(path) for path in paths]
    result = subprocess.run([str(JAVA), '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8',
                             '-Dstderr.encoding=UTF-8', '-cp', str(local(FLYWAY_JAR)),
                             str(local(NATIVE_HELPER)), *map(str, paths)],
                            capture_output=True, timeout=60)
    require(result.returncode == 0, 'NATIVE_CHECKSUM_FAILED')
    rows = {}
    for line in result.stdout.decode('utf-8').splitlines():
        fields = line.split('\t')
        require(len(fields) == 3 and re.fullmatch('[A-F0-9]{64}', fields[1]), 'NATIVE_OUTPUT_INVALID')
        name, sha256, checksum = fields
        require(name not in rows, 'NATIVE_OUTPUT_DUPLICATE')
        rows[name] = {'sha256': sha256, 'checksum': int(checksum)}
    require(set(rows) == {path.relative_to(ROOT).as_posix() for path in paths}, 'NATIVE_OUTPUT_SET_MISMATCH')
    return rows


def prior_package_manifest(path):
    return path.name == 'manifest.json' and path.parent.parent == ROOT / 'sql/install-packages'


def read_prior_package(path, sha256):
    path = local(path)
    require(prior_package_manifest(path) and isinstance(sha256, str) and re.fullmatch('[A-F0-9]{64}', sha256),
            'PRIOR_PACKAGE_INPUT_INVALID')
    require(digest(path) == sha256, 'PRIOR_PACKAGE_MANIFEST_DRIFT')
    data = json_file(path)
    require(data['formatVersion'] == 1 and data['database'] == 'finance_test'
            and data['schemaHistoryTable'] == 'flyway_schema_history', 'PRIOR_PACKAGE_IDENTITY_MISMATCH')
    by_script = {row['script']: row for row in data['migrations']}
    require(len(by_script) == len(data['migrations']) and digest(path) == sha256, 'PRIOR_PACKAGE_MANIFEST_INVALID')
    return by_script


def read_prior_execution(path, row, migration, original):
    require(row is not None and all(row[key] == migration[key]
            for key in ('version', 'script', 'source', 'sourceSha256', 'sourceNativeChecksum', 'executionPath'))
            and row['guardAdded'] is True, 'PRIOR_PACKAGE_MIGRATION_MISMATCH')
    payload = local(path.parent / migration['executionPath']).read_bytes()
    require(hashlib.sha256(payload).hexdigest().upper() == row['executionSha256'], 'PRIOR_PACKAGE_SQL_DRIFT')
    expected, _ = guard_create_tables(original, True)
    require(payload != original and payload == expected, 'PRIOR_PACKAGE_VARIANT_MISMATCH')
    return payload


def prepare(history_path, output, *, prior_manifest=None, prior_manifest_sha256=None):
    history_path, output = local(history_path), local(output)
    require(history_path.suffix.lower() == '.json' and any(history_path.is_relative_to(ROOT / root)
            for root in ('docs-dev/test-evidence', 'tests/tmp')), 'HISTORY_INPUT_PATH_INVALID')
    require(any(output.is_relative_to(ROOT / root) for root in ('sql/install-packages', 'tests/tmp')),
            'PACKAGE_OUTPUT_PATH_INVALID')
    PATH_GUARD['relative'](output.relative_to(ROOT).as_posix())
    require(not output.exists() and output.parent.is_dir(), 'PACKAGE_OUTPUT_CONFLICT')
    catalog_path = local(ROOT / 'sql/tenant-table-catalog.json')
    contract = local(ROOT / 'finance-design-1.0/技术设计/公共企业控制表版本接管技术方案.md')
    sources = list(local(SOURCE_ROOT).glob('V*.sql'))
    versions = {}
    # 文件名规则只解析版本格式，实际可接管的版本和具名迁移由后续校验限定。
    for path in sources:
        match = re.fullmatch(r'V1_([1-9][0-9]?)_0__[a-z0-9_]+\.sql', path.name)
        require(match is not None and int(match[1]) not in versions, 'SOURCE_VERSION_SET_MISMATCH')
        versions[int(match[1])] = local(path)
    require(set(versions) == set(range(1, 37)), 'SOURCE_VERSION_SET_MISMATCH')
    require([versions[n].name for n in (15, 16, 17, 18, 19)] == [
        'V1_15_0__identity_qualification.sql', 'V1_16_0__wecom_login_session.sql',
        'V1_17_0__platform_audit_source_identity.sql', 'V1_18_0__platform_business_audit_event.sql',
        'V1_19_0__platform_audit_archive.sql'], 'SOURCE_VERSION_SET_MISMATCH')
    require([versions[n].name for n in range(20, 37)] == [
        'V1_20_0__global_login_identity.sql', 'V1_21_0__password_login_session.sql',
        'V1_22_0__public_login_challenge.sql', 'V1_23_0__identity_notice_reliable_delivery.sql',
        'V1_24_0__identity_password_history.sql', 'V1_25_0__wecom_session_source_snapshot.sql',
        'V1_26_0__global_login_identity_coverage.sql', 'V1_27_0__cross_authorization_revision.sql',
        'V1_28_0__identity_notice_channel_preference.sql', 'V1_29_0__identity_password_recovery.sql',
        'V1_30_0__wecom_recovery_attempt.sql', 'V1_31_0__wecom_recovery_source_user.sql',
        'V1_32_0__cross_authorization_legacy_source.sql',
        'V1_33_0__platform_login_lock_revision.sql',
        'V1_34_0__system_auxiliary_type_preset_version.sql',
        'V1_35_0__platform_print_template_versions.sql',
        'V1_36_0__shared_auxiliary_preset_records.sql'], 'SOURCE_VERSION_SET_MISMATCH')
    sources = [versions[n] for n in range(1, 37)]
    tools = [Path(__file__).absolute(), ROOT / 'scripts/public-install-history.py',
             ROOT / 'scripts/archive-source-version.py', NATIVE_HELPER, FLYWAY_JAR]
    inputs = {path.relative_to(ROOT).as_posix(): digest(path)
              for path in sources + tools + [catalog_path, history_path, contract]}
    require((prior_manifest is None) == (prior_manifest_sha256 is None), 'PRIOR_PACKAGE_INPUT_INVALID')
    prior = {}
    if prior_manifest is not None:
        prior_manifest = local(prior_manifest)
        prior = read_prior_package(prior_manifest, prior_manifest_sha256)
        inputs[prior_manifest.relative_to(ROOT).as_posix()] = prior_manifest_sha256
    java_sha = hashlib.sha256(JAVA.read_bytes()).hexdigest().upper()
    catalog, observed = json_file(catalog_path), json_file(history_path)
    require(isinstance(observed, dict) and observed.get('database') == 'finance_test', 'TARGET_DATABASE_MISMATCH')
    declared = [row for row in catalog['definition_inputs'] if row['path'].startswith('sql/migrations/tenant-directory/')]
    source_names = {path.relative_to(ROOT).as_posix() for path in sources}
    require(len(declared) == len(sources) and {row['path'] for row in declared} == source_names, 'CATALOG_SOURCE_SET_MISMATCH')
    require(all(inputs[row['path']] == row['sha256'].upper() for row in declared), 'CATALOG_SOURCE_DRIFT')
    public = [row for row in catalog['tables'] if row['ownership'] == 'public']
    require(public and len({row['name'] for row in public}) == len(public)
            and {'wecom_login_attempt', 'identity_qualification_anchor', 'identity_qualification_target',
                 'wecom_login_session', 'platform_audit_identity_guard', 'platform_business_audit_event',
                 'platform_audit_archive_batch', 'platform_audit_archive_object',
                 'platform_audit_archive_index', 'platform_audit_archive_pin', 'identity_password_session',
                 'public_login_challenge', 'platform_identity_notice_event_intent', 'platform_identity_notice_recipient_receipt',
                 'platform_identity_notice_channel_task', 'platform_identity_notice_delivery_attempt',
                 'identity_password_history', 'global_login_identity_coverage', 'cross_tenant_assignment_revision',
                 'platform_identity_notice_channel_preference','identity_password_recovery_request',
                 'identity_password_recovery_verification', 'system_auxiliary_type_preset_version',
                 'platform_system_print_template_version'} <= {row['name'] for row in public},
            'PUBLIC_OBJECT_SET_MISMATCH')
    require(all(row['definition_file'] in source_names for row in public), 'PUBLIC_OBJECT_SOURCE_MISMATCH')
    original = native_fingerprints(sources)
    require(all(row['sha256'] == inputs[name] for name, row in original.items()), 'SOURCE_SNAPSHOT_DRIFT')
    resolved, carried = [], {}
    history = {version(row['version']): row for row in observed['history'] if row['type'] == 'SQL'} if prior else {}
    for n, path in enumerate(sources, 1):
        name = f'1.{n}.0'
        checksum = original[path.relative_to(ROOT).as_posix()]['checksum']
        recorded = history.get((1, n))
        previous = prior.get(path.name)
        if (previous is not None and recorded is not None and n < 14
                and recorded['checksum'] != checksum and recorded['checksum'] == previous['executionNativeChecksum']):
            require(recorded['script'] == path.name, 'PRIOR_PACKAGE_HISTORY_SCRIPT_MISMATCH')
            checksum = previous['executionNativeChecksum']
            carried[name] = previous
        resolved.append({'version': name, 'checksum': checksum})
    plan = plan_history(observed['history'], resolved)
    # 失败只留下明确标记的准备目录，最终location在完整回读成功前不存在。
    staging = local(output.parent / ('.' + output.name + '-preparing-' + uuid.uuid4().hex))
    staging.mkdir()
    local(staging / 'originals').mkdir()
    local(staging / 'migrations').mkdir()
    migrations, artifacts = [], []
    for n, path in enumerate(sources, 1):
        source_name, version_name = path.relative_to(ROOT).as_posix(), f'1.{n}.0'
        payload = local(path).read_bytes()
        require(hashlib.sha256(payload).hexdigest().upper() == inputs[source_name], 'SOURCE_SNAPSHOT_DRIFT')
        if n == 14:
            require_wecom_login_attempt_source(payload)
        if n == 34:
            require_auxiliary_preset_source(payload)
        migration = {'version': version_name, 'script': path.name, 'source': source_name,
                     'sourceSha256': inputs[source_name], 'sourceNativeChecksum': original[source_name]['checksum'],
                     'executionPath': 'migrations/' + path.name, 'applied': version_name in plan['applied']}
        execution, tables = guard_create_tables(payload, not migration['applied'] and n < 14)
        if version_name in carried:
            execution = read_prior_execution(prior_manifest, carried[version_name], migration, payload)
        expected_tables = [row['name'] for row in public if row['definition_file'] == source_name]
        require(sorted(tables) == sorted(expected_tables), 'SOURCE_OBJECT_SET_MISMATCH')
        for folder, data in (('originals', payload), ('migrations', execution)):
            target = local(staging / folder / path.name)
            with target.open('xb') as stream:
                stream.write(data)
            artifacts.append({'path': target.relative_to(staging).as_posix(), 'bytes': len(data), 'sha256': digest(target)})
        migrations.append({**migration, 'executionSha256': digest(staging / migration['executionPath']),
                           'guardAdded': execution != payload})
    execution_fingerprints = native_fingerprints([staging / row['executionPath'] for row in migrations])
    for row in migrations:
        actual = execution_fingerprints[(staging / row['executionPath']).relative_to(ROOT).as_posix()]
        require(actual['sha256'] == row['executionSha256'], 'EXECUTION_SNAPSHOT_DRIFT')
        if row['version'] in carried:
            require(actual['checksum'] == carried[row['version']]['executionNativeChecksum'], 'PRIOR_PACKAGE_NATIVE_CHECKSUM_MISMATCH')
        row['executionNativeChecksum'] = actual['checksum']
    definitions = local(staging / 'public-definitions.json')
    definitions.write_text(json.dumps(public, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    artifacts.append({'path': definitions.name, 'bytes': definitions.stat().st_size, 'sha256': digest(definitions)})
    for row in artifacts:
        require(digest(staging / row['path']) == row['sha256'], 'PACKAGE_ARTIFACT_DRIFT')
    require(all(digest(ROOT / name) == value for name, value in inputs.items()), 'PACKAGE_INPUT_DRIFT')
    require(hashlib.sha256(JAVA.read_bytes()).hexdigest().upper() == java_sha, 'JAVA_LAUNCHER_DRIFT')
    require({path.name for path in local(SOURCE_ROOT).glob('V*.sql')} == {path.name for path in sources}, 'SOURCE_VERSION_SET_MISMATCH')
    manifest = {'formatVersion': 1, 'database': 'finance_test', 'schemaHistoryTable': 'flyway_schema_history',
                'location': 'filesystem:' + (output / 'migrations').as_posix(), 'plan': plan,
                'inputs': inputs, 'migrations': migrations, 'artifacts': artifacts,
                'observedHistory': [{key: row[key] for key in ('installed_rank', 'version', 'type', 'success', 'checksum')}
                                    for row in observed['history']],
                'toolchain': {'flywayVersion': '10.10.0', 'javaLauncher': str(JAVA), 'javaLauncherSha256': java_sha},
                'restoreReference': {'contract': contract.relative_to(ROOT).as_posix(), 'sha256': inputs[contract.relative_to(ROOT).as_posix()],
                                     'executableRestoreProvided': False},
                'permanentInstallReady': False, 'migrationApplied': False,
                'requiredGates': ['新鲜目标与历史逐版本预检', '全部当前公共对象及身份/关联/锁/水位核验',
                                  '外键/触发器等必要元数据可见性', '全部写入者停写、精确备份和可执行恢复验证',
                                  '1.13—1.36增量结构与整包差异复核', '同版固定安装及恢复入口和精确操作门禁']}
    manifest_path = local(staging / 'manifest.json')
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    require(json_file(manifest_path) == manifest, 'MANIFEST_READBACK_MISMATCH')
    require(not local(output).exists(), 'PACKAGE_OUTPUT_CONFLICT')
    staging.rename(output)
    return manifest
