"""固定备份入口消费公共Plan前的只读核验；不执行数据库操作。"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import runpy

ROOT = Path(__file__).absolute().parents[1]
producer = runpy.run_path(str(ROOT / 'scripts/public-install-plan.py'))
local = producer['producer']['local']
require = producer['require']


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, 'PUBLIC_PLAN_JSON_DUPLICATE_KEY')
        result[key] = value
    return result


def verify_plan(path, expected_sha256):
    path = local(path)
    require(producer['digest'](expected_sha256), 'PUBLIC_PLAN_CONFIRMATION_INVALID')
    require(any(path.is_relative_to(ROOT / root) for root in ('docs-dev/tmp','tests/tmp'))
            and re.fullmatch('public-install-plan-[a-f0-9]{32}[.]json', path.name), 'PUBLIC_PLAN_PATH_INVALID')
    raw = path.read_bytes()
    record = json.loads(raw.decode('utf-8-sig'), object_pairs_hook=unique_object)
    require(type(record) is dict and set(record) == {'Payload','PlanSha256'}, 'PUBLIC_PLAN_FORMAT_INVALID')
    payload = record['Payload']
    require(type(payload) is dict and type(payload.get('SchemaVersion')) is int and payload['SchemaVersion'] == 2
            and payload.get('Kind') == 'PublicInstall' and payload.get('OperationAuthorized') is False,
            'PUBLIC_PLAN_FORMAT_INVALID')
    canonical = json.dumps(payload, ensure_ascii=False, separators=(',', ':')).encode('utf-8')
    require(record['PlanSha256'] == expected_sha256 and hashlib.sha256(canonical).hexdigest().upper() == expected_sha256,
            'PUBLIC_PLAN_CONFIRMATION_MISMATCH')
    reference = payload.get('Request')
    require(type(reference) is dict and set(reference) == {'Path','Sha256'}, 'PUBLIC_PLAN_REQUEST_REFERENCE_INVALID')
    producer['producer']['PATH_GUARD']['relative'](reference['Path'])
    rebuilt = producer['payload_for_request'](ROOT / reference['Path'], reference['Sha256'])
    require(canonical == json.dumps(rebuilt, ensure_ascii=False, separators=(',', ':')).encode('utf-8'),
            'PUBLIC_PLAN_PAYLOAD_MISMATCH')
    require(local(path).read_bytes() == raw, 'PUBLIC_PLAN_CHANGED_DURING_VERIFY')
    return {'kind': 'PublicInstall', 'path': str(path), 'planSha256': expected_sha256,
            'fileSha256': hashlib.sha256(raw).hexdigest().upper(), 'operationAuthorized': False}


def verify_application(payload):
    reference = payload['Application']
    archive_tool = producer['producer']['PATH_GUARD']
    version = archive_tool['version_name'](reference['sourceVersion'])
    directory = local(ROOT / '.local-versions/01-17/versions' / version)
    manifest, archive = directory / 'source-manifest.json', directory / 'source.zip'
    require(manifest.is_file() and archive.is_file(), 'PUBLIC_APPLICATION_VERSION_UNAVAILABLE')
    require(hashlib.sha256(manifest.read_bytes()).hexdigest().upper() == reference['manifestSha256']
            and hashlib.sha256(archive.read_bytes()).hexdigest().upper() == reference['archiveSha256'], 'PUBLIC_APPLICATION_VERSION_CHANGED')
    data = archive_tool['verify'](directory, version)
    files = {row['path']: row['sha256'].upper() for row in data['files']}
    for name, expected in payload['InputSha256'].items():
        if name.startswith('scripts/') or name == producer['CONTROL_MAPPER'] or name in payload['Catalog']['TemplateInputs']:
            require(files.get(name) == expected, 'PUBLIC_APPLICATION_INSTALLER_VERSION_MISMATCH')
    require(hashlib.sha256(manifest.read_bytes()).hexdigest().upper() == reference['manifestSha256']
            and hashlib.sha256(archive.read_bytes()).hexdigest().upper() == reference['archiveSha256'], 'PUBLIC_APPLICATION_VERSION_CHANGED')


def validate_live_state(payload, package, definitions, sources, observed, after=False):
    require(not after or 'TestFixtureReset' not in payload, 'PUBLIC_TEST_FIXTURE_RESET_ONLY')
    require(type(observed) is dict and observed.get('principal') == 'root', 'PUBLIC_LIVE_SCHEMA_IDENTITY_MISMATCH')
    pending = [] if after else payload['VersionPlan']['pending']
    try:
        shape = producer['schema']['validate_public_schema'](definitions, sources, observed, pending)
    except (ValueError, KeyError, TypeError):
        raise ValueError('PUBLIC_LIVE_SCHEMA_MISMATCH')
    history = sorted(observed['history'], key=lambda row: row['installed_rank'])
    keys = ('installed_rank', 'version', 'type', 'script', 'checksum', 'success')
    projection = [{key: row[key] for key in keys} for row in history]
    original = sorted(payload['History'], key=lambda row: row['installed_rank'])
    require(projection[:len(original)] == [{key: row[key] for key in keys} for row in original], 'PUBLIC_LIVE_HISTORY_CHANGED')
    if after:
        resolved = [{'version': row['version'], 'checksum': row['executionNativeChecksum']} for row in package['migrations']]
        scripts = {producer['version'](row['version']): row['script'] for row in package['migrations']}
        require(all(row['type'] != 'SQL' or row['script'] == scripts.get(producer['version'](row['version']))
                    for row in history), 'PUBLIC_LIVE_HISTORY_INVALID')
        try:
            state = producer['producer']['plan_history'](history, resolved)
        except (ValueError, KeyError, TypeError):
            raise ValueError('PUBLIC_LIVE_HISTORY_INVALID')
        require(not state['pending'] and observed['history_exists'] == 1 and not shape['missing'], 'PUBLIC_LIVE_INSTALLATION_INCOMPLETE')
    else:
        require(projection == [{key: row[key] for key in keys} for row in original]
                and shape['missing'] == payload['InitialMissingPublicTables'], 'PUBLIC_LIVE_START_CHANGED')
    watermarks = producer['schema']['public_watermarks'](observed, shape, 'PUBLIC_LIVE_WATERMARK_INVALID')
    for name, original_watermark in payload['InitialPublicWatermarks'].items():
        current = watermarks[name]
        legacy = after and name == 'tenant' and '1.2.0' in payload['VersionPlan']['pending'] and current is None
        require(legacy or current == original_watermark, 'PUBLIC_LIVE_WATERMARK_CHANGED')
    return shape


def verify_install_state(path, expected_sha256, phase, observed=None):
    proof = verify_plan(path, expected_sha256)
    record = json.loads(local(path).read_bytes().decode('utf-8-sig'), object_pairs_hook=unique_object)
    require(hashlib.sha256(local(path).read_bytes()).hexdigest().upper() == proof['fileSha256'], 'PUBLIC_PLAN_CHANGED_DURING_VERIFY')
    payload = record['Payload']
    if phase == 'Application':
        verify_application(payload)
    else:
        directory = local(payload['Package']['Location'].removeprefix('filesystem:')).parent
        verifier = runpy.run_path(str(ROOT / 'scripts/public-install-package-verifier.py'))
        package = verifier['verified_package'](directory, payload['Package']['ManifestSha256'])
        definitions = json.loads((directory / 'public-definitions.json').read_text(encoding='utf-8'))
        sources = {row['source']: (directory / 'originals' / row['script']).read_bytes() for row in package['migrations']}
        validate_live_state(payload, package, definitions, sources, observed, phase == 'After')
    require(hashlib.sha256(local(path).read_bytes()).hexdigest().upper() == proof['fileSha256'], 'PUBLIC_PLAN_CHANGED_DURING_VERIFY')
    return {'kind': 'PublicInstallState', 'phase': phase, 'success': True, 'planSha256': expected_sha256}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description='只读重算公共安装Plan及其全部冻结输入。')
    parser.add_argument('--plan', required=True, type=Path)
    parser.add_argument('--plan-sha256', required=True)
    parser.add_argument('--state', choices=('Application', 'Before', 'After'))
    args = parser.parse_args()
    try:
        if args.state:
            import sys
            raw = sys.stdin.buffer.read(1048577)
            require(len(raw) <= 1048576, 'PUBLIC_LIVE_OBSERVATION_TOO_LARGE')
            observed = json.loads(raw.decode('utf-8'), object_pairs_hook=unique_object) if raw else None
            print(json.dumps(verify_install_state(args.plan, args.plan_sha256, args.state, observed)))
        else:
            print(json.dumps(verify_plan(args.plan, args.plan_sha256)))
    except Exception as failure:
        code = str(failure)
        print(code if re.fullmatch('[A-Z][A-Z0-9_]+', code) else 'PUBLIC_PLAN_VERIFICATION_FAILED')
        raise SystemExit(1)
