"""固定安装入口消费执行包前的完整性核验；不连接数据库或执行SQL。"""
import hashlib
from pathlib import Path
import re
import runpy

ROOT = Path(__file__).absolute().parents[1]
producer = runpy.run_path(str(ROOT / 'scripts/prepare-public-install-package.py'))
local, require, digest, json_file = [producer[key] for key in ('local', 'require', 'digest', 'json_file')]


def verified_package(directory, manifest_sha256):
    directory = local(directory)
    require(any(directory.is_relative_to(ROOT / root) for root in ('sql/install-packages', 'tests/tmp')),
            'PACKAGE_PATH_INVALID')
    require(isinstance(manifest_sha256, str) and re.fullmatch('[A-F0-9]{64}', manifest_sha256), 'MANIFEST_DIGEST_INVALID')
    manifest_path = local(directory / 'manifest.json')
    require(digest(manifest_path) == manifest_sha256, 'MANIFEST_DIGEST_MISMATCH')
    data = json_file(manifest_path)
    required = {'formatVersion','database','schemaHistoryTable','location','plan','inputs','migrations','artifacts',
                'observedHistory','toolchain','restoreReference','permanentInstallReady','migrationApplied','requiredGates'}
    require(isinstance(data, dict) and set(data) == required and type(data['formatVersion']) is int
            and data['formatVersion'] == 1, 'PACKAGE_FORMAT_INVALID')
    require(data['database'] == 'finance_test' and data['schemaHistoryTable'] == 'flyway_schema_history'
            and data['location'] == 'filesystem:' + (directory / 'migrations').as_posix(), 'PACKAGE_IDENTITY_MISMATCH')
    require(data['permanentInstallReady'] is False and data['migrationApplied'] is False, 'PACKAGE_STATUS_INVALID')
    require(isinstance(data['migrations'], list) and len(data['migrations']) in (12, 13, 14, 17, 18, 19, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36), 'PACKAGE_VERSION_SET_MISMATCH')
    migration_count = len(data['migrations'])
    migration_keys = {'version','script','source','sourceSha256','sourceNativeChecksum','executionPath',
                      'executionSha256','applied','guardAdded','executionNativeChecksum'}
    for n, row in enumerate(data['migrations'], 1):
        require(isinstance(row, dict) and set(row) == migration_keys, 'PACKAGE_MIGRATION_FORMAT_INVALID')
        require(row['version'] == f'1.{n}.0' and isinstance(row['script'], str)
                and re.fullmatch(rf'V1_{n}_0__[a-z0-9_]+\.sql', row['script']), 'PACKAGE_VERSION_SET_MISMATCH')
        require(row['source'] == 'sql/migrations/tenant-directory/' + row['script']
                and row['executionPath'] == 'migrations/' + row['script'], 'PACKAGE_SOURCE_PATH_INVALID')
        require(type(row['applied']) is bool and type(row['guardAdded']) is bool, 'PACKAGE_MIGRATION_FORMAT_INVALID')
        require(all(type(row[key]) is int and -(2**31) <= row[key] < 2**31
                    for key in ('sourceNativeChecksum','executionNativeChecksum')), 'PACKAGE_MIGRATION_FORMAT_INVALID')
    scripts = {row['script'] for row in data['migrations']}
    require(len(scripts) == migration_count, 'PACKAGE_VERSION_SET_MISMATCH')
    roots = list(directory.iterdir())
    require({node.name for node in roots} == {'manifest.json','public-definitions.json','originals','migrations'},
            'PACKAGE_NODE_SET_MISMATCH')
    for node in roots:
        local(node)
        require(node.is_dir() if node.name in ('originals','migrations') else node.is_file(), 'PACKAGE_NODE_FORMAT_INVALID')
    for folder in ('originals','migrations'):
        nodes = list(local(directory / folder).iterdir())
        require({node.name for node in nodes} == scripts, 'PACKAGE_NODE_SET_MISMATCH')
        require(all(local(node).is_file() for node in nodes), 'PACKAGE_NODE_FORMAT_INVALID')
    source_paths = {row['source'] for row in data['migrations']}
    fixed = source_paths | {'scripts/prepare-public-install-package.py','scripts/public-install-history.py',
                            'scripts/archive-source-version.py','scripts/java/PublicMigrationChecksum.java',
                            producer['FLYWAY_JAR'].relative_to(ROOT).as_posix(),'sql/tenant-table-catalog.json',
                            'finance-design-1.0/技术设计/公共企业控制表版本接管技术方案.md'}
    require(isinstance(data['inputs'], dict) and fixed <= data['inputs'].keys(), 'PACKAGE_INPUT_SET_INVALID')
    additional = set(data['inputs']) - fixed
    prior_paths = {name for name in additional if producer['prior_package_manifest'](ROOT / name)}
    require(len(prior_paths) <= 1, 'PACKAGE_INPUT_SET_INVALID')
    history_paths = additional - prior_paths
    require(len(history_paths) == 1, 'PACKAGE_INPUT_SET_INVALID')
    history_name = next(iter(history_paths))
    require(isinstance(history_name, str) and history_name.endswith('.json')
            and history_name.startswith(('docs-dev/test-evidence/','tests/tmp/')), 'PACKAGE_HISTORY_PATH_INVALID')
    for name, value in data['inputs'].items():
        producer['PATH_GUARD']['relative'](name)
        require(isinstance(value, str) and re.fullmatch('[A-F0-9]{64}', value), 'PACKAGE_INPUT_FORMAT_INVALID')
        require(digest(ROOT / name) == value, 'PACKAGE_INPUT_DRIFT')
    prior = {}
    if prior_paths:
        prior_name = next(iter(prior_paths))
        prior_path = ROOT / prior_name
        prior = producer['read_prior_package'](prior_path, data['inputs'][prior_name])
    require(data['toolchain']['javaLauncher'] == str(producer['JAVA']) and data['toolchain']['flywayVersion'] == '10.10.0',
            'PACKAGE_TOOLCHAIN_INVALID')
    require(hashlib.sha256(producer['JAVA'].read_bytes()).hexdigest().upper() == data['toolchain']['javaLauncherSha256'],
            'PACKAGE_JAVA_DRIFT')
    paths = {'public-definitions.json'} | {'originals/' + script for script in scripts} | {'migrations/' + script for script in scripts}
    require(isinstance(data['artifacts'], list) and len(data['artifacts']) == 2 * migration_count + 1
            and {row['path'] for row in data['artifacts']} == paths, 'PACKAGE_ARTIFACT_SET_INVALID')
    for row in data['artifacts']:
        require(set(row) == {'path','bytes','sha256'} and type(row['bytes']) is int and row['bytes'] >= 0,
                'PACKAGE_ARTIFACT_FORMAT_INVALID')
        path = local(directory / row['path'])
        require(path.stat().st_size == row['bytes'] and digest(path) == row['sha256'], 'PACKAGE_ARTIFACT_DRIFT')
    catalog = json_file(ROOT / 'sql/tenant-table-catalog.json')
    public = [row for row in catalog['tables'] if row['ownership'] == 'public']
    archive_names = {'platform_audit_archive_batch', 'platform_audit_archive_object',
                     'platform_audit_archive_index', 'platform_audit_archive_pin'}
    names = {row['name'] for row in public}
    require(public and len(names) == len(public)
            and ('wecom_login_attempt' in names) == (migration_count >= 14)
            and (migration_count < 17 or {'identity_qualification_anchor', 'identity_qualification_target',
                 'wecom_login_session', 'platform_audit_identity_guard'} <= names)
            and ('platform_business_audit_event' in names) == (migration_count >= 18)
            and archive_names.intersection(names) == (archive_names if migration_count >= 19 else set())
            and (migration_count < 26 or {'identity_password_session','public_login_challenge','identity_password_history',
                 'platform_identity_notice_event_intent','platform_identity_notice_recipient_receipt',
                 'platform_identity_notice_channel_task','platform_identity_notice_delivery_attempt','global_login_identity_coverage'} <= names)
            and ('platform_system_print_template_version' in names) == (migration_count >= 35)
            and ('system_auxiliary_type_preset_version' in names) == (migration_count >= 34)
            and ('cross_tenant_assignment_revision' in names) == (migration_count >= 27)
            and ('platform_identity_notice_channel_preference' in names) == (migration_count >= 28)
            and {'identity_password_recovery_request','identity_password_recovery_verification'}.intersection(names) ==
                ({'identity_password_recovery_request','identity_password_recovery_verification'} if migration_count >= 29 else set())
            and json_file(directory / 'public-definitions.json') == public, 'PACKAGE_PUBLIC_DEFINITIONS_MISMATCH')
    declared = [row for row in catalog['definition_inputs'] if row['path'].startswith('sql/migrations/tenant-directory/')]
    require(len(declared) == migration_count and {row['path'] for row in declared} == source_paths
            and all(row['sha256'].upper() == data['inputs'][row['path']] for row in declared), 'PACKAGE_CATALOG_SOURCE_MISMATCH')
    observed = json_file(ROOT / history_name)
    history_fields = ('installed_rank','version','type','success','checksum')
    require(observed['database'] == 'finance_test'
            and [{key: row[key] for key in history_fields} for row in observed['history']] == data['observedHistory'],
            'PACKAGE_STARTING_HISTORY_MISMATCH')
    plan = producer['plan_history'](data['observedHistory'], [{'version': row['version'], 'checksum': row['executionNativeChecksum']}
                                                            for row in data['migrations']])
    require(plan == data['plan'], 'PACKAGE_HISTORY_PLAN_MISMATCH')
    native_paths = []
    for row in data['migrations']:
        original_path = local(directory / 'originals' / row['script'])
        execution_path = local(directory / row['executionPath'])
        require(digest(original_path) == row['sourceSha256'] == data['inputs'][row['source']]
                and digest(execution_path) == row['executionSha256'], 'PACKAGE_MIGRATION_DIGEST_MISMATCH')
        original = original_path.read_bytes()
        if row['version'] == '1.14.0':
            producer['require_wecom_login_attempt_source'](original)
        if row['version'] == '1.34.0':
            producer['require_auxiliary_preset_source'](original)
        applied = row['version'] in plan['applied']
        guardable = int(row['version'].split('.')[1]) < 14
        expected, names = producer['guard_create_tables'](original, not applied and guardable)
        if applied and row['guardAdded']:
            previous = prior.get(row['script'])
            require(guardable and previous is not None
                    and row['executionNativeChecksum'] == previous['executionNativeChecksum'], 'PRIOR_PACKAGE_CHECKSUM_MISMATCH')
            expected = producer['read_prior_execution'](prior_path, previous, row, original)
        require(execution_path.read_bytes() == expected, 'PACKAGE_EXECUTION_VARIANT_MISMATCH')
        require(row['applied'] == applied and row['guardAdded'] == (original != expected), 'PACKAGE_MIGRATION_STATE_MISMATCH')
        require(sorted(names) == sorted(table['name'] for table in public if table['definition_file'] == row['source']),
                'PACKAGE_OBJECT_SET_MISMATCH')
        native_paths += [original_path, execution_path]
    native = producer['native_fingerprints'](native_paths)
    for row in data['migrations']:
        for folder, expected_sha, checksum in [('originals',row['sourceSha256'],row['sourceNativeChecksum']),
                                               ('migrations',row['executionSha256'],row['executionNativeChecksum'])]:
            actual = native[(directory / folder / row['script']).relative_to(ROOT).as_posix()]
            require(actual['sha256'] == expected_sha and actual['checksum'] == checksum, 'PACKAGE_NATIVE_CHECKSUM_MISMATCH')
    contract = 'finance-design-1.0/技术设计/公共企业控制表版本接管技术方案.md'
    require(data['restoreReference'] == {'contract': contract,'sha256': data['inputs'][contract], 'executableRestoreProvided': False},
            'PACKAGE_RESTORE_REFERENCE_INVALID')
    require(digest(manifest_path) == manifest_sha256 and all(digest(ROOT / name) == value for name, value in data['inputs'].items())
            and all(digest(directory / row['path']) == row['sha256'] for row in data['artifacts']), 'PACKAGE_CHANGED_DURING_VERIFY')
    return data
