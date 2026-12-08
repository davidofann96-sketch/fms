"""准备并编译字段表具名维护工具；准备过程不启动应用或访问数据库。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import runpy
import subprocess

ROOT = Path(__file__).absolute().parents[1]
GUARD = runpy.run_path(str(ROOT / 'scripts/archive-source-version.py'))
local, require = GUARD['local'], GUARD['require']
METADATA = ROOT / 'tests/tmp/wecom-configuration-b78b888e9c7d456586a3637548d88f33/wecom-browser-simulation-input.json'
METADATA_SHA256 = '9BF127B8E857C84B547636482DF6F1C537280CA1ADAFC96E4A97E1FEAEAEE935'
JAVAC_SHA256 = '2892DAC5A040CF2F29496A416A74991FDFFF5BA7A436712DD69797932A3800FB'
SOURCES = ['TenantFieldInstallCommand', 'TenantFieldInstallInspector', 'TenantFieldInstallPackage',
           'TenantTableStructure', 'TenantDirectoryIdentity', 'TenantCodeValidator',
           'TenantLifecycleFenceException', 'TenantStatus', 'TenantFieldTestBaseline', 'TenantFieldTestBaselineCommand',
           'TenantFieldInstallExecutor']
LIBRARIES = {'jackson-annotations-2.17.3.jar', 'jackson-core-2.17.3.jar',
             'jackson-databind-2.17.3.jar', 'mysql-connector-j-8.3.0.jar'}


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest().upper()


def prepare(output):
    output = local(output)
    require(output.is_relative_to(ROOT / 'tests/tmp') and not output.exists()
            and output.parent.is_dir(), 'TOOL_OUTPUT_REJECTED')
    require(digest(local(METADATA)) == METADATA_SHA256, 'APPROVED_METADATA_CHANGED')
    frozen = json.loads(METADATA.read_text(encoding='utf-8-sig'))['backend']
    java = Path(frozen['javaPath'])
    javac = java.with_name('javac.exe')
    require(digest(java) == frozen['javaSha256'], 'JAVA_VERSION_CHANGED')
    require(digest(javac) == JAVAC_SHA256, 'JAVAC_VERSION_CHANGED')
    protected = json.loads(local(ROOT / 'docs-dev/test-evidence/01-17-batch01-20261102/DOC-01-current-adoption-candidate.json')
        .read_text(encoding='utf-8-sig'))['excludedProtected']
    source_paths = [local(ROOT / f'fms-server/src/main/java/com/fms/tenant/{name}.java') for name in SOURCES]
    require(not {local(ROOT / item['path']) for item in protected}.intersection(source_paths), 'PROTECTED_SOURCE')
    selected = [item for item in frozen['classpathLibraries'] if Path(item['path']).name in LIBRARIES]
    require(len(selected) == 4 and {Path(item['path']).name for item in selected} == LIBRARIES, 'LIBRARY_SET')
    for item in selected:
        item['original'] = local(ROOT / item['path'])
        require(digest(item['original']) == item['sha256'], 'LIBRARY_CHANGED')
    output.mkdir()
    for name in ['sources', 'libraries', 'classes', 'empty-sourcepath', 'entry-inputs']:
        (output / name).mkdir()
    sources = []
    for path in source_paths:
        target = output / 'sources' / path.name
        target.write_bytes(path.read_bytes())
        sources.append({'original': str(path.relative_to(ROOT)).replace('\\', '/'),
                        'path': 'sources/' + path.name, 'sha256': digest(target)})
    libraries = []
    for item in selected:
        target = output / 'libraries' / item['original'].name
        target.write_bytes(item['original'].read_bytes())
        require(digest(target) == item['sha256'], 'LIBRARY_CHANGED_DURING_COPY')
        libraries.append({'path': 'libraries/' + target.name, 'sha256': digest(target)})
    classpath = ';'.join(str(output / item['path']) for item in libraries)
    args = [str(javac), '-encoding', 'UTF-8', '-proc:none', '-sourcepath', str(output / 'empty-sourcepath'),
            '-cp', classpath, '-d', str(output / 'classes'), *[str(output / item['path']) for item in sources]]
    environment = {k: v for k, v in os.environ.items() if k.upper() not in
                   {'JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'JDK_JAVAC_OPTIONS', 'CLASSPATH', 'MYSQL_PWD'}}
    result = subprocess.run(args, capture_output=True, env=environment, timeout=60)
    (output / 'compile.log').write_bytes(result.stdout + result.stderr)
    require(result.returncode == 0, 'TOOL_COMPILE_FAILED')
    for item in sources:
        require(digest(local(ROOT / item['original'])) == item['sha256'], 'SOURCE_CHANGED_DURING_COMPILE')
        require(digest(output / item['path']) == item['sha256'], 'FROZEN_SOURCE_CHANGED')
    for item in libraries:
        require(digest(output / item['path']) == item['sha256'], 'FROZEN_LIBRARY_CHANGED')
    require(digest(java) == frozen['javaSha256'] and digest(javac) == JAVAC_SHA256, 'JDK_CHANGED_DURING_COMPILE')
    inputs = ['scripts/prepare-tenant-field-install-tool.py', 'scripts/inspect-tenant-field-install.ps1',
              'scripts/test-db-credential-store.ps1', 'scripts/status-env.ps1', 'scripts/check-test.ps1',
              'docs-dev/runtime/current-environment-checklist.md', 'scripts/prepare-tenant-field-test-baseline.ps1',
              'scripts/backup-test-database.ps1']
    entries = {}
    for name in inputs:
        original = local(ROOT / name)
        copy = output / 'entry-inputs' / original.name
        copy.write_bytes(original.read_bytes())
        entries[name] = {'path': 'entry-inputs/' + original.name, 'sha256': digest(copy)}
    (output / 'entry-inputs' / METADATA.name).write_bytes(METADATA.read_bytes())
    require(digest(METADATA) == METADATA_SHA256, 'METADATA_CHANGED_DURING_PREPARATION')
    binding = {'formatVersion': 1, 'operation': 'TenantFieldInstall', 'mainClass': 'com.fms.tenant.TenantFieldInstallCommand',
               'java': {'path': str(java), 'sha256': digest(java)},
               'javac': {'path': str(javac), 'sha256': digest(javac)},
               'sources': sources, 'libraries': libraries,
               'classes': {str(path.relative_to(output / 'classes')).replace('\\', '/'): digest(path)
                           for path in sorted((output / 'classes').rglob('*.class'))},
               'entryInputs': entries,
               'metadataSha256': digest(METADATA), 'compileArguments': args, 'compileExit': 0,
               'target': {'server': '127.0.0.1', 'port': 3306, 'database': 'finance_test', 'mysqlVersion': '8.0.12'},
               'databaseConnected': False, 'credentialsRead': False, 'projectServiceStarted': False}
    manifest = output / 'tool-manifest.json'
    manifest.write_text(json.dumps(binding, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    return manifest


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--output', required=True, type=Path)
    args = parser.parse_args()
    manifest = prepare(args.output)
    print('TENANT_FIELD_TOOL_PREPARED manifest=' + str(manifest) + ' sha256=' + digest(manifest))
