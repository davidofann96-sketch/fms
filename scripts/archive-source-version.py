"""仅按已核定清单封存、核验和独立展开；不选择交付入口M。"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import zipfile

PROJECT = Path(__file__).absolute().parents[1]


class ArchiveError(ValueError):
    pass


def require(condition, code):
    if not condition:
        raise ArchiveError(code)


def local(path):
    path = Path(os.path.abspath(path))
    require(path.is_relative_to(PROJECT), 'PATH_OUTSIDE_PROJECT')
    for node in [path, *path.parents]:
        if node.exists() or node.is_symlink():
            info = node.lstat()
            require(not stat.S_ISLNK(info.st_mode) and not getattr(info, 'st_file_attributes', 0) & 0x400, 'REPARSE_POINT')
        if node == PROJECT:
            break
    return path


def relative(name):
    require(isinstance(name, str) and name and '\\' not in name and ':' not in name and not any(ord(c) < 32 for c in name), 'INVALID_PATH')
    parts = name.split('/')
    for part in parts:
        require(part not in ('', '.', '..') and part[-1:] not in (' ', '.') and not any(c in part for c in '<>"|?*'), 'INVALID_PATH')
        require(not re.fullmatch(r'(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\..*)?', part), 'WINDOWS_RESERVED_PATH')
    lower = [p.casefold() for p in parts]
    require(not set(lower) & {'.local-versions', '.git', 'node_modules', 'target', 'dist', 'logs', 'uploads'}, 'FORBIDDEN_INPUT')
    require(not any(p == '.env' or p.startswith('.env.') for p in lower), 'FORBIDDEN_INPUT')
    require(Path(lower[-1]).suffix not in {'.pem', '.key', '.p12', '.pfx', '.jks', '.db', '.sqlite', '.sqlite3', '.log'}, 'FORBIDDEN_INPUT')
    return name


def version_name(value):
    require(isinstance(value, str) and re.fullmatch(r'SRC-\d{8}-\d{3}', value), 'INVALID_VERSION')
    return value


def manifest_data(raw, expected=None):
    data = json.loads(raw.decode('utf-8-sig'))
    version_name(data['sourceVersion'])
    require(expected is None or data['sourceVersion'] == expected, 'VERSION_MISMATCH')
    for field in ('previousVersion', 'designVersion', 'workOrders', 'toolchain', 'structureConfiguration', 'exclusions'):
        require(field in data and (field == 'previousVersion' or bool(data[field])), 'MANIFEST_METADATA_MISSING')
    if data['previousVersion'] is not None:
        version_name(data['previousVersion'])
        require(data['previousVersion'] != data['sourceVersion'], 'VERSION_SELF_REFERENCE')
    require(isinstance(data['files'], list) and data['files'], 'EMPTY_FILE_SET')
    names = set()
    for row in data['files']:
        name = relative(row['path']).casefold()
        require(name not in names, 'DUPLICATE_PATH')
        names.add(name)
        require(type(row['bytes']) is int and row['bytes'] >= 0 and re.fullmatch('[A-Fa-f0-9]{64}', row['sha256']), 'INVALID_FILE_METADATA')
        require(row.get('purpose') and row.get('basis'), 'FILE_BASIS_MISSING')
    for name in names:
        require(not any('/'.join(name.split('/')[:i]) in names for i in range(1, len(name.split('/')))), 'FILE_DIRECTORY_CONFLICT')
    return data


def checked_copy(stream, row, destination=None):
    digest = hashlib.sha256()
    size = 0
    while chunk := stream.read(1024 * 1024):
        size += len(chunk)
        require(size <= row['bytes'], 'FILE_SIZE_MISMATCH')
        digest.update(chunk)
        if destination is not None:
            destination.write(chunk)
    require(size == row['bytes'] and digest.hexdigest().casefold() == row['sha256'].casefold(), 'FILE_DIGEST_MISMATCH')


def verify(directory, version):
    directory = local(directory)
    require(directory.is_dir() and {p.name for p in directory.iterdir()} == {'source.zip', 'source-manifest.json'}, 'INCOMPLETE_VERSION')
    for name in ('source.zip', 'source-manifest.json'):
        require(local(directory / name).is_file(), 'VERSION_FILE_REQUIRED')
    data = manifest_data((directory / 'source-manifest.json').read_bytes(), version)
    rows = {r['path']: r for r in data['files']}
    with zipfile.ZipFile(directory / 'source.zip') as archive:
        infos = archive.infolist()
        require(len(infos) == len(rows), 'ARCHIVE_FILE_SET_MISMATCH')
        seen = set()
        for info in infos:
            name = relative(info.filename)
            require(name not in seen and name in rows, 'ARCHIVE_FILE_SET_MISMATCH')
            seen.add(name)
            require(not info.is_dir() and stat.S_IFMT(info.external_attr >> 16) in (0, stat.S_IFREG) and not info.flag_bits & 1, 'ARCHIVE_SPECIAL_ENTRY')
            require(info.file_size == rows[name]['bytes'], 'FILE_SIZE_MISMATCH')
            with archive.open(info) as stream:
                checked_copy(stream, rows[name])
    return data


def extract(directory, checks, version, check_id):
    require(re.fullmatch('[A-Za-z0-9][A-Za-z0-9_-]{0,63}', check_id), 'INVALID_CHECK_ID')
    data = verify(directory, version)
    target = local(checks / version / check_id)
    target.mkdir(parents=True, exist_ok=False)
    with zipfile.ZipFile(directory / 'source.zip') as archive:
        for row in data['files']:
            path = local(target / row['path'])
            path.parent.mkdir(parents=True, exist_ok=True)
            with archive.open(row['path']) as stream, path.open('xb') as output:
                checked_copy(stream, row, output)
    for row in data['files']:
        with local(target / row['path']).open('rb') as stream:
            checked_copy(stream, row)
    return data


def create(root, manifest, storage):
    manifest = local(root / manifest)
    require(manifest.is_relative_to(root) and manifest.is_file(), 'MANIFEST_OUTSIDE_ROOT')
    raw = manifest.read_bytes()
    data = manifest_data(raw)
    version = data['sourceVersion']
    stage = local(storage / 'staging' / version)
    final = local(storage / 'versions' / version)
    require(not stage.exists() and not final.exists(), 'VERSION_OCCUPIED')
    stage.mkdir(parents=True, exist_ok=False)
    with zipfile.ZipFile(stage / 'source.zip', 'x', compression=zipfile.ZIP_DEFLATED) as archive:
        for row in data['files']:
            source = local(root / row['path'])
            require(source.is_file(), 'SOURCE_FILE_MISSING')
            with source.open('rb') as stream, archive.open(row['path'], 'w') as output:
                checked_copy(stream, row, output)
    with (stage / 'source-manifest.json').open('xb') as output:
        output.write(raw)
    verify(stage, version)
    extract(stage, storage / 'checks', version, 'FREEZE-001')
    # 发布前再核源和清单，避免把复制期间的漂移封为正式版本。
    for row in data['files']:
        with local(root / row['path']).open('rb') as stream:
            checked_copy(stream, row)
    require(manifest.read_bytes() == raw, 'MANIFEST_CHANGED')
    local(final.parent).mkdir(parents=True, exist_ok=True)
    require(not final.exists(), 'VERSION_OCCUPIED')
    stage.rename(final)
    return data


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', default=str(PROJECT))
    commands = parser.add_subparsers(dest='action', required=True)
    commands.add_parser('create').add_argument('--manifest', required=True)
    commands.add_parser('verify').add_argument('--version', required=True)
    extract_parser = commands.add_parser('extract')
    extract_parser.add_argument('--version', required=True)
    extract_parser.add_argument('--check-id', required=True)
    args = parser.parse_args()
    try:
        root = local(args.root)
        require(root.is_dir(), 'SOURCE_ROOT_REQUIRED')
        storage = local(root / '.local-versions/01-17')
        if args.action == 'create':
            data = create(root, args.manifest, storage)
        else:
            version = version_name(args.version)
            directory = local(storage / 'versions' / version)
            data = verify(directory, version) if args.action == 'verify' else extract(directory, storage / 'checks', version, args.check_id)
        print(json.dumps({'result': 'SOURCE_VERSION_' + args.action.upper() + '_OK', 'sourceVersion': data['sourceVersion'], 'files': len(data['files'])}))
        return 0
    except (ValueError, KeyError, TypeError, OSError, zipfile.BadZipFile, RuntimeError) as error:
        code = str(error) if isinstance(error, ArchiveError) else 'SOURCE_ARCHIVE_FAILED'
        print(json.dumps({'result': code}))
        return 1


if __name__ == '__main__':
    raise SystemExit(main())
