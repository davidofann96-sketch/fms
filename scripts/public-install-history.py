"""公共安装的逐版本历史预检；只计算集合，不连接数据库或修改历史。"""
import re


class PublicInstallError(ValueError):
    pass


def require(condition, code):
    if not condition:
        raise PublicInstallError(code)


def version(value):
    require(isinstance(value, str) and re.fullmatch(r'[0-9]+(?:[._][0-9]+)*', value), 'INVALID_VERSION')
    parts = [int(part) for part in value.replace('_', '.').split('.')]
    while len(parts) > 1 and parts[-1] == 0:
        parts.pop()
    return tuple(parts)


def plan_history(history, resolved):
    require(isinstance(resolved, list) and len(resolved) in (12, 13, 14, 17, 18, 19, 26, 27, 28, 29, 30, 31, 32, 33, 34, 35, 36), 'RESOLVED_VERSION_SET_MISMATCH')
    expected = [(1, n) for n in range(1, len(resolved) + 1)]
    versions = []
    checksums = {}
    for row in resolved:
        require(isinstance(row, dict) and {'version', 'checksum'} <= row.keys(), 'RESOLVED_RECORD_INVALID')
        current = version(row['version'])
        checksum = row['checksum']
        require(type(checksum) is int and -(2**31) <= checksum < 2**31, 'RESOLVED_CHECKSUM_INVALID')
        versions.append(current)
        checksums[current] = checksum
    require(sorted(versions) == expected, 'RESOLVED_VERSION_SET_MISMATCH')

    require(isinstance(history, list), 'HISTORY_RECORD_INVALID')
    ranks = set()
    for row in history:
        require(isinstance(row, dict) and {'installed_rank', 'version', 'type', 'success', 'checksum'} <= row.keys(),
                'HISTORY_RECORD_INVALID')
        rank = row['installed_rank']
        require(type(rank) is int and rank > 0 and rank not in ranks, 'HISTORY_RANK_INVALID')
        ranks.add(rank)
    applied = []
    baseline = False
    for row in sorted(history, key=lambda item: item['installed_rank']):
        require(type(row['success']) in (bool, int) and row['success'] == 1, 'HISTORY_FAILED')
        current = version(row['version'])
        if row['type'] == 'BASELINE':
            require(not baseline and not applied and current == (1,) and row['checksum'] is None, 'BASELINE_MISMATCH')
            baseline = True
            continue
        require(row['type'] == 'SQL', 'HISTORY_TYPE_UNKNOWN')
        require(current in checksums, 'HISTORY_VERSION_UNKNOWN')
        require(current not in applied, 'HISTORY_VERSION_DUPLICATE')
        checksum = row['checksum']
        require(type(checksum) is int and -(2**31) <= checksum < 2**31, 'HISTORY_CHECKSUM_INVALID')
        require(checksum == checksums[current], 'HISTORY_CHECKSUM_MISMATCH')
        applied.append(current)
    require(applied == expected[:len(applied)], 'HISTORY_NOT_CONTIGUOUS')
    names = [f'1.{n}.0' for n in range(1, len(resolved) + 1)]
    return {'baseline': baseline, 'applied': names[:len(applied)], 'pending': names[len(applied):]}
