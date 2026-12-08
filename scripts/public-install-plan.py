"""为调用者已核验的执行包计算公共安装/恢复边界；不读取数据库、不授予操作许可。"""
from pathlib import Path
import argparse
import hashlib
import json
import re
import runpy
import sys

ROOT = Path(__file__).absolute().parents[1]
CODE_BINDINGS = {('scripts/' + name): hashlib.sha256((ROOT / 'scripts' / name).read_bytes()).hexdigest().upper()
                 for name in ('public-install-plan.py','public-install-schema.py','public-install-package-verifier.py',
                              'prepare-public-install-package.py','public-install-history.py','archive-source-version.py','backup-test-database.ps1',
                              'public-install-plan-verifier.py','install-test-public.ps1','test-db-credential-store.ps1',
                              'public-install-inspection.ps1','test-mysql-readonly.ps1','status-env.ps1','status-dev.ps1','status-test.ps1',
                              'java/PublicInstallMigration.java','public-install-runtime.json','public-install-binlog.py')}
schema = runpy.run_path(str(ROOT / 'scripts/public-install-schema.py'))
CONTROL_MAPPER = 'fms-server/src/main/java/com/fms/tenant/TenantLifecycleControlMapper.java'
CODE_BINDINGS[CONTROL_MAPPER] = hashlib.sha256((ROOT / CONTROL_MAPPER).read_bytes()).hexdigest().upper()
producer = schema['producer']
require = producer['require']
version = runpy.run_path(str(ROOT / 'scripts/public-install-history.py'))['version']


def digest(value):
    return isinstance(value, str) and re.fullmatch('[A-F0-9]{64}', value) is not None


def runtime_inputs(raw):
    runtime = json.loads(raw.decode('utf-8'))
    require(type(runtime) is dict and set(runtime) == {'schemaVersion','adapter','classPath'}
            and type(runtime['schemaVersion']) is int and runtime['schemaVersion'] == 1
            and runtime['adapter'] == 'scripts/java/PublicInstallMigration.java', 'PUBLIC_PLAN_RUNTIME_INVALID')
    jars = runtime['classPath']
    require(type(jars) is list and len(jars) == 8, 'PUBLIC_PLAN_RUNTIME_INVALID')
    for row in jars:
        require(type(row) is dict and set(row) == {'path','sha256'} and digest(row['sha256']), 'PUBLIC_PLAN_RUNTIME_INVALID')
        producer['PATH_GUARD']['relative'](row['path'])
        require(re.fullmatch(r'[.]m2/repository/[A-Za-z0-9_./-]+[.]jar', row['path']), 'PUBLIC_PLAN_RUNTIME_INVALID')
    require(len({row['path'] for row in jars}) == len(jars), 'PUBLIC_PLAN_RUNTIME_INVALID')
    return jars


def build_plan(package, manifest_sha256, definitions, sources, observed, inventory, application, test_fixture_reset=None):
    require(digest(manifest_sha256), 'PUBLIC_PLAN_PACKAGE_DIGEST_INVALID')
    require(package['database'] == 'finance_test' and package['schemaHistoryTable'] == 'flyway_schema_history',
            'PUBLIC_PLAN_PACKAGE_IDENTITY_INVALID')
    require(observed['principal'] == 'root' and type(observed['history_exists']) is int and observed['history_exists'] in (0,1),
            'PUBLIC_PLAN_OBSERVATION_INVALID')
    resolved = [{'version': row['version'], 'checksum': row['executionNativeChecksum']} for row in package['migrations']]
    history = observed['history']
    if test_fixture_reset is not None:
        require(test_fixture_reset == 'FailedReadOnlyV15', 'PUBLIC_PLAN_TEST_FIXTURE_RESET_INVALID')
        fields = {'installed_rank','version','type','success','checksum','script'}
        require(type(history) is list and len(history) == 5
                and all(type(row) is dict and set(row) == fields and type(row['installed_rank']) is int for row in history)
                and sorted(row['installed_rank'] for row in history) == [1,2,3,4,5], 'PUBLIC_PLAN_TEST_FIXTURE_RESET_START_INVALID')
        ordered = sorted(history, key=lambda row: row['installed_rank'])
        history_plan = producer['plan_history'](ordered[:4], resolved)
        failed = ordered[-1]
        require(not history_plan['baseline'] and history_plan['applied'] == ['1.1.0','1.2.0','1.3.0','1.4.0']
                and type(failed['success']) in (bool, int) and failed['success'] == 0 and failed['type'] == 'SQL'
                and version(failed['version']) == (1,5) and type(failed['checksum']) is int
                and failed['checksum'] == resolved[4]['checksum'] and package['observedHistory'] == []
                and observed['history_exists'] == 1, 'PUBLIC_PLAN_TEST_FIXTURE_RESET_START_INVALID')
    else:
        history_plan = producer['plan_history'](history, resolved)
    projection = [{key: row[key] for key in ('installed_rank','version','type','success','checksum')}
                  for row in sorted(observed['history'], key=lambda row: row['installed_rank'])]
    origin = sorted(package['observedHistory'], key=lambda row: row['installed_rank'])
    require(history_plan['baseline'] == package['plan']['baseline'] and projection[:len(origin)] == origin,
            'PUBLIC_PLAN_HISTORY_CHANGED')
    migration_names = {version(row['version']): row['script'] for row in package['migrations']}
    require(all(row['type'] != 'SQL' or row['script'] == migration_names[version(row['version'])]
                for row in observed['history']), 'PUBLIC_PLAN_HISTORY_SCRIPT_MISMATCH')
    require(observed['history_exists'] or not observed['history'], 'PUBLIC_PLAN_HISTORY_PRESENCE_INVALID')
    shape = schema['validate_public_schema'](definitions, sources, observed, history_plan['pending'])
    if test_fixture_reset is not None:
        require(shape['existing'] == sorted(['tenant','tenant_creation_reservation','system_accounting_subject_template',
                                            'platform_system_subject_version','platform_system_subject_change']),
                'PUBLIC_PLAN_TEST_FIXTURE_RESET_START_INVALID')
    names = sorted(row['name'] for row in definitions)
    archive_names = {'platform_audit_archive_batch', 'platform_audit_archive_object',
                     'platform_audit_archive_index', 'platform_audit_archive_pin'}
    count = len(resolved)
    require(count in (12,13,14,17,18,19,26,27,28,29,30,31,32,33,34,35,36)
            and names and len(names) == len(set(names))
            and ('wecom_login_attempt' in names) == (count >= 14)
            and (count < 17 or {'identity_qualification_anchor', 'identity_qualification_target',
                 'wecom_login_session', 'platform_audit_identity_guard'} <= set(names))
            and ('platform_business_audit_event' in names) == (count >= 18)
            and archive_names.intersection(names) == (archive_names if count >= 19 else set())
            and (count < 26 or {'identity_password_session','public_login_challenge','identity_password_history',
                 'platform_identity_notice_event_intent','platform_identity_notice_recipient_receipt',
                 'platform_identity_notice_channel_task','platform_identity_notice_delivery_attempt','global_login_identity_coverage'} <= set(names))
            and ('platform_system_print_template_version' in names) == (count >= 35)
            and ('system_auxiliary_type_preset_version' in names) == (count >= 34)
            and ('cross_tenant_assignment_revision' in names) == (count >= 27)
            and ('platform_identity_notice_channel_preference' in names) == (count >= 28)
            and {'identity_password_recovery_request','identity_password_recovery_verification'}.intersection(names) ==
                ({'identity_password_recovery_request','identity_password_recovery_verification'} if count >= 29 else set())
            and 'flyway_schema_history' not in names, 'PUBLIC_PLAN_OBJECT_SET_INVALID')
    fields = {'database','server_version','port','principal','tables','existing_schema_sha256','keep_schema_sha256'}
    require(type(inventory) is dict and set(inventory) == fields, 'PUBLIC_PLAN_INVENTORY_INVALID')
    require(inventory['database'] == 'finance_test' and inventory['server_version'] == '8.0.12'
            and type(inventory['port']) is int and inventory['port'] == 3306 and inventory['principal'] == 'root',
            'PUBLIC_PLAN_INVENTORY_IDENTITY_INVALID')
    existing = inventory['tables']
    require(type(existing) is list and all(isinstance(name, str) and re.fullmatch('[A-Za-z0-9_]{1,64}', name) for name in existing)
            and len({name.casefold() for name in existing}) == len(existing), 'PUBLIC_PLAN_INVENTORY_INVALID')
    require(digest(inventory['existing_schema_sha256']) and digest(inventory['keep_schema_sha256']),
            'PUBLIC_PLAN_SCHEMA_DIGEST_INVALID')
    require(sorted(set(existing) & set(names)) == shape['existing']
            and ('flyway_schema_history' in existing) == observed['history_exists'], 'PUBLIC_PLAN_INVENTORY_SNAPSHOT_MISMATCH')
    require(type(application) is dict and set(application) == {'sourceVersion','manifestSha256','archiveSha256'}
            and isinstance(application['sourceVersion'], str) and re.fullmatch('SRC-[0-9]{8}-[0-9]{3}', application['sourceVersion'])
            and digest(application['manifestSha256']) and digest(application['archiveSha256']), 'PUBLIC_PLAN_APPLICATION_REFERENCE_INVALID')
    watermarks = schema['public_watermarks'](observed, shape, 'PUBLIC_PLAN_WATERMARK_INVALID')
    managed = set(names) | {'flyway_schema_history'}
    payload = {'SchemaVersion': 2, 'Kind': 'PublicInstall',
            'DatabaseIdentity': {'Host': '127.0.0.1', 'Port': 3306, 'Database': 'finance_test', 'Account': 'root', 'ServerVersion': '8.0.12'},
            'Package': {'ManifestSha256': manifest_sha256, 'Location': package['location']},
            'Catalog': {'PublicNames': names, 'SchemaHistoryTable': 'flyway_schema_history',
                        'TemplateInputs': {path: sha for path, sha in package['inputs'].items()
                                           if path == 'sql/tenant-table-catalog.json' or path in sources}},
            'Objects': {'ExistingTables': sorted(existing), 'Drop': sorted(set(existing) & managed), 'Create': sorted(managed),
                        'Keep': sorted(set(existing) - managed), 'ExistingSchemaSha256': inventory['existing_schema_sha256'],
                        'KeepSchemaSha256': inventory['keep_schema_sha256']},
            'InitialMissingPublicTables': shape['missing'], 'InitialPublicWatermarks': watermarks,
            'History': observed['history'], 'VersionPlan': history_plan, 'Application': dict(application),
            'OperationAuthorized': False,
            'RequiredGates': list(package['requiredGates'])}
    if test_fixture_reset is not None:
        payload['TestFixtureReset'] = test_fixture_reset
    return payload


def payload_for_request(request_path, request_sha256):
    local = producer['local']
    bindings = {}

    def read_bound(path, expected):
        path = local(path)
        require(digest(expected), 'PUBLIC_PLAN_INPUT_DIGEST_INVALID')
        raw = path.read_bytes()
        require(hashlib.sha256(raw).hexdigest().upper() == expected, 'PUBLIC_PLAN_INPUT_DRIFT')
        name = path.relative_to(ROOT).as_posix()
        require(name not in bindings or bindings[name] == expected, 'PUBLIC_PLAN_INPUT_BINDING_CONFLICT')
        bindings[name] = expected
        return raw

    def metadata_path(name):
        producer['PATH_GUARD']['relative'](name)
        path = local(ROOT / name)
        require(path.suffix == '.json' and any(path.is_relative_to(ROOT / root) for root in ('docs-dev/tmp','tests/tmp')),
                'PUBLIC_PLAN_METADATA_PATH_INVALID')
        return path

    request_path = metadata_path(local(request_path).relative_to(ROOT).as_posix())
    request = json.loads(read_bound(request_path, request_sha256).decode('utf-8-sig'))
    fields = {'packageDirectory','manifestSha256','observation','inventory','application'}
    require(type(request) is dict and set(request) in (fields, fields | {'testFixtureReset'}),
            'PUBLIC_PLAN_REQUEST_INVALID')
    if 'testFixtureReset' in request:
        require(request['testFixtureReset'] == 'FailedReadOnlyV15', 'PUBLIC_PLAN_TEST_FIXTURE_RESET_INVALID')
    producer['PATH_GUARD']['relative'](request['packageDirectory'])
    directory = local(ROOT / request['packageDirectory'])
    for path, expected in CODE_BINDINGS.items():
        read_bound(ROOT / path, expected)
    runtime = runtime_inputs(read_bound(ROOT / 'scripts/public-install-runtime.json', CODE_BINDINGS['scripts/public-install-runtime.json']))
    for row in runtime:
        read_bound(ROOT / row['path'], row['sha256'])
    verifier = runpy.run_path(str(ROOT / 'scripts/public-install-package-verifier.py'))
    package = verifier['verified_package'](directory, request['manifestSha256'])
    read_bound(directory / 'manifest.json', request['manifestSha256'])
    artifact_hashes = {row['path']: row['sha256'] for row in package['artifacts']}
    definitions = json.loads(read_bound(directory / 'public-definitions.json', artifact_hashes['public-definitions.json']).decode('utf-8'))
    sources = {row['source']: read_bound(directory / 'originals' / row['script'], row['sourceSha256']) for row in package['migrations']}
    for path, expected in package['inputs'].items():
        read_bound(ROOT / path, expected)
    for row in package['artifacts']:
        bindings[(directory / row['path']).relative_to(ROOT).as_posix()] = row['sha256']
    facts = {}
    for field in ('observation','inventory'):
        reference = request[field]
        require(type(reference) is dict and set(reference) == {'path','sha256'}, 'PUBLIC_PLAN_METADATA_REFERENCE_INVALID')
        facts[field] = json.loads(read_bound(metadata_path(reference['path']), reference['sha256']).decode('utf-8-sig'))
    payload = build_plan(package, request['manifestSha256'], definitions, sources, facts['observation'], facts['inventory'], request['application'], request.get('testFixtureReset'))
    payload['Request'] = {'Path': request_path.relative_to(ROOT).as_posix(), 'Sha256': request_sha256}
    python = Path(sys.executable).absolute()
    python_sha256 = hashlib.sha256(python.read_bytes()).hexdigest().upper()
    payload['PlanToolchain'] = {'PythonExecutable': str(python), 'PythonSha256': python_sha256}
    for name in ('java','javac'):
        executable = Path('F:/deve_env/java21/bin') / (name + '.exe')
        require(executable.is_file() and executable.resolve() == executable.absolute(), 'PUBLIC_PLAN_JAVA_INVALID')
        payload['PlanToolchain'][name.capitalize() + 'Executable'] = str(executable)
        payload['PlanToolchain'][name.capitalize() + 'Sha256'] = hashlib.sha256(executable.read_bytes()).hexdigest().upper()
    payload['PlanToolchain']['JavaClassPath'] = [row['path'] for row in runtime]
    payload['InputSha256'] = dict(bindings)
    for path, expected in bindings.items():
        require(hashlib.sha256(local(ROOT / path).read_bytes()).hexdigest().upper() == expected, 'PUBLIC_PLAN_INPUT_DRIFT')
    require(hashlib.sha256(python.read_bytes()).hexdigest().upper() == python_sha256, 'PUBLIC_PLAN_PYTHON_DRIFT')
    for name in ('Java','Javac'):
        require(hashlib.sha256(Path(payload['PlanToolchain'][name + 'Executable']).read_bytes()).hexdigest().upper()
                == payload['PlanToolchain'][name + 'Sha256'], 'PUBLIC_PLAN_JAVA_DRIFT')
    return payload


def prepare(request_path, request_sha256, output):
    output = producer['local'](output)
    require(any(output.is_relative_to(ROOT / root) for root in ('docs-dev/tmp','tests/tmp'))
            and re.fullmatch('public-install-plan-[a-f0-9]{32}[.]json', output.name) and output.parent.is_dir(),
            'PUBLIC_PLAN_OUTPUT_PATH_INVALID')
    require(not output.exists(), 'PUBLIC_PLAN_OUTPUT_CONFLICT')
    payload = payload_for_request(request_path, request_sha256)
    canonical = json.dumps(payload, ensure_ascii=False, separators=(',', ':')).encode('utf-8')
    result = {'Payload': payload, 'PlanSha256': hashlib.sha256(canonical).hexdigest().upper()}
    raw = (json.dumps(result, ensure_ascii=False, indent=2) + '\n').encode('utf-8')
    with output.open('xb') as stream:
        stream.write(raw)
    require(output.read_bytes() == raw, 'PUBLIC_PLAN_OUTPUT_READBACK_MISMATCH')
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description='准备公共安装候选Plan；不连接数据库或授权操作。')
    parser.add_argument('--request', required=True, type=Path)
    parser.add_argument('--request-sha256', required=True)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    try:
        result = prepare(args.request, args.request_sha256, args.output)
        print(json.dumps({'result': 'PUBLIC_INSTALL_PLAN_PREPARED', 'planSha256': result['PlanSha256'], 'operationAuthorized': False}))
    except Exception as failure:
        code = str(failure)
        print(code if re.fullmatch('[A-Z][A-Z0-9_]+', code) else 'PUBLIC_INSTALL_PLAN_PREPARATION_FAILED')
        raise SystemExit(1)
