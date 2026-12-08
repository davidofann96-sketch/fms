"""固定MySQL 8.0.12窗口的附加日志拒绝信号；仅读取固定审计锚初始行，不独立授予安装或恢复许可。"""
import re
import struct
import zlib
import hashlib
import json
import os
from pathlib import Path
import stat
from contextlib import ExitStack

ROOT = Path(__file__).absolute().parents[1]


class BinlogRejected(ValueError):
    pass


def capture_snapshot(metadata):
    base = _validate_metadata(metadata, sealed=False)
    payload = json.loads(json.dumps(metadata))
    for row in payload['files']:
        state = _file_state(base.parent / row['name'])
        _check(state['size'] == row['size'], 'FILE_CHANGED')
        row['identity'] = state['identity']
    _validate_metadata(payload, sealed=True)
    return {'kind':'PublicLogSnapshot','payload':payload,'sha256':_digest(payload)}


def verify_snapshots(start, end, receipts, migration_tables=None, handoff_connections=None):
    for snapshot in (start,end):
        _check(type(snapshot) is dict and set(snapshot) == {'kind','payload','sha256'}
               and snapshot['kind'] == 'PublicLogSnapshot' and snapshot['sha256'] == _digest(snapshot['payload']),
               'SNAPSHOT_SEAL_INVALID')
        _validate_metadata(snapshot['payload'], sealed=True)
    before, after = start['payload'], end['payload']
    adoption = None
    if handoff_connections is None:
        _check(before['context'] == after['context'], 'WINDOW_CHANGED')
        writers = _receipt_connections(receipts, before['context'])
        adoptions = [receipt['crossAdoption'] for receipt in receipts if 'crossAdoption' in receipt]
        _check(len(adoptions) <= 1, 'CROSS_ADOPTION_RECEIPT_INVALID')
        adoption = adoptions[0] if adoptions else None
        if adoption:
            _check(writers == {adoption['connectionId']} and not migration_tables, 'CROSS_ADOPTION_RECEIPT_INVALID')
    else:
        old, current = before['context'], after['context']
        fixed = ('planSha256','serverUuid','database','serverVersion','port','principal','serverId')
        _check(receipts is None and all(old[key] == current[key] for key in fixed)
               and old['windowId'] != current['windowId'] and old['guardConnectionId'] != current['guardConnectionId'],
               'WINDOW_CHANGED')
        _check(type(handoff_connections) is list and 1 <= len(handoff_connections) <= 64
               and all(type(value) is int and 0 < value < 2**32 and value not in
                       (old['guardConnectionId'],current['guardConnectionId']) for value in handoff_connections)
               and len(set(handoff_connections)) == len(handoff_connections), 'WRITER_UNDECLARED')
        writers = set(handoff_connections)
    _check(before['profile'] == after['profile']
           and before['logBase'] == after['logBase'] and before['dataDirectory'] == after['dataDirectory'],
           'WINDOW_CHANGED')
    _check(len(before['files']) == 1 and before['coordinate']['file'] == after['files'][0]['name'], 'CHAIN_INVALID')
    original, current = before['files'][0], after['files'][0]
    _check(all(original['identity'][key] == current['identity'][key] for key in ('device','inode','birthNs'))
           and original['size'] <= current['size'], 'FILE_REPLACED')
    migration_tables = _migration_tables(migration_tables)
    base = Path(after['logBase'])
    for row in after['files']:
        _check(_file_state(base.parent / row['name']) == {'size':row['size'],'identity':row['identity']}, 'FILE_CHANGED')
    if before['coordinate'] == after['coordinate']:
        result = {'files':1,'rotationLinksVerified':0,'events':0,'queryEvents':0,'historyInsertEvents':0,'auditGuardInsertEvents':0,
                  'migrationInsertEvents':0,'metadataChecksumsVerified':0,'payloadChecksumsUnverified':0,'skippedSqlBytes':0,'skippedRowBytes':0,
                  'rowValuesRead':False,'sqlTextRead':False,'standaloneRecoveryPermission':False}
    else:
        _check(writers, 'WRITER_UNDECLARED')
        with ExitStack() as opened:
            spans = []
            for index,row in enumerate(after['files']):
                # FileIO不预取后续行值，打开后再核句柄身份，防止路径替换。
                stream = opened.enter_context(open(base.parent / row['name'],'rb',buffering=0))
                _check(_state(os.fstat(stream.fileno())) == {'size':row['size'],'identity':row['identity']}, 'FILE_CHANGED')
                first = before['coordinate']['position'] if index == 0 else 4
                spans.append((row['name'],stream,first,row['size']))
            result = scan_chain(spans,before['context']['serverId'],writers,migration_tables,adoption=adoption)
            for row,(_,stream,_,_) in zip(after['files'],spans):
                _check(_state(os.fstat(stream.fileno())) == {'size':row['size'],'identity':row['identity']}, 'FILE_CHANGED')
    for row in after['files']:
        _check(_file_state(base.parent / row['name']) == {'size':row['size'],'identity':row['identity']}, 'FILE_CHANGED')
    if adoption:
        expected = {key: adoption[key] for key in ('relations','assignments')}
        expected['transactions'] = int(any(expected.values()))
        actual = result.get('crossAdoption', {'relations':0,'assignments':0,'transactions':0})
        _check(actual == expected and result['queryEvents'] == expected['transactions'] and
               not (result['historyInsertEvents'] or result['auditGuardInsertEvents'] or result['migrationInsertEvents']),
               'CROSS_ADOPTION_UPDATES_MISMATCH')
        result['crossAdoption'] = actual
    return {'kind':'PublicLogInterval','context':dict(after['context'] if handoff_connections is not None else before['context']),'startSha256':start['sha256'],
            'endSha256':end['sha256'],'result':result,'standaloneRecoveryPermission':False}


def _check(ok, code):
    if not ok:
        raise BinlogRejected('PUBLIC_BINLOG_' + code)


def _digest(value):
    return hashlib.sha256(json.dumps(value,ensure_ascii=False,sort_keys=True,separators=(',',':')).encode('utf-8')).hexdigest().upper()


def _directory(value):
    _check(type(value) is str and not any(ord(c) < 32 for c in value), 'PATH_INVALID')
    path = Path(value)
    _check(path.is_absolute() and all(part not in ('.','..') and not part.endswith((' ','.'))
           and ':' not in part for part in path.parts[1:]), 'PATH_INVALID')
    allowed = (Path('F:/deve_env/phpstudy_pro/Extensions/MySQL8.0.12'),ROOT/'tests/tmp')
    _check(any(path.is_relative_to(root) for root in allowed), 'PATH_INVALID')
    for node in (path,*path.parents):
        info = os.lstat(node)
        _check(stat.S_ISDIR(info.st_mode) and not getattr(info,'st_file_attributes',0) & 0x400, 'PATH_REPARSE_OR_INVALID')
    return path


def _validate_metadata(metadata, *, sealed):
    _check(type(metadata) is dict and set(metadata) == {'context','profile','logBase','dataDirectory','coordinate','files'}, 'SNAPSHOT_INVALID')
    context = metadata['context']
    _check(type(context) is dict and set(context) == {'windowId','planSha256','guardConnectionId','serverUuid','database','serverVersion','port','principal','serverId'}, 'CONTEXT_INVALID')
    _check(type(context['windowId']) is str and re.fullmatch('[a-f0-9]{32}',context['windowId'])
           and type(context['planSha256']) is str and re.fullmatch('[A-F0-9]{64}',context['planSha256'])
           and type(context['serverUuid']) is str and re.fullmatch('[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}',context['serverUuid'])
           and all(type(context[key]) is int and 0 < context[key] < 2**32 for key in ('guardConnectionId','serverId'))
           and context['database'] == 'finance_test' and context['serverVersion'] == '8.0.12'
           and type(context['port']) is int and context['port'] == 3306 and context['principal'] == 'root', 'CONTEXT_INVALID')
    profile = metadata['profile']
    _check(type(profile) is dict and set(profile) == {'logging','rowLogging','fullImage','crc32','noRowQueries','minimalMetadata','noPartialValues','unfiltered'}
           and all(type(value) is int and value == 1 for value in profile.values()), 'PROFILE_UNSUPPORTED')
    _check(type(metadata['logBase']) is str and not any(ord(c) < 32 for c in metadata['logBase']), 'PATH_INVALID')
    base = Path(metadata['logBase'])
    _check(base.is_absolute() and re.fullmatch('[A-Za-z0-9_.-]+',base.name) and '..' not in base.name, 'PATH_INVALID')
    _directory(str(base.parent)); _directory(metadata['dataDirectory'])
    coordinate, files = metadata['coordinate'], metadata['files']
    _check(type(coordinate) is dict and set(coordinate) == {'file','position'} and type(coordinate['position']) is int
           and 4 <= coordinate['position'] < 2**32 and type(files) is list and 1 <= len(files) <= 128, 'SNAPSHOT_INVALID')
    previous = None
    for row in files:
        _check(type(row) is dict and set(row) == ({'name','size','identity'} if sealed else {'name','size'}), 'SNAPSHOT_INVALID')
        match = re.fullmatch(re.escape(base.name)+r'[.]([0-9]{6,10})',row['name']) if type(row['name']) is str else None
        _check(match is not None and 0 < int(match[1]) < 2**32 and len(row['name']) <= 255
               and type(row['size']) is int and 4 <= row['size'] < 2**32, 'SNAPSHOT_INVALID')
        ordinal = int(match[1]); _check(previous is None or ordinal == previous+1, 'CHAIN_INVALID'); previous = ordinal
        if sealed:
            identity = row['identity']
            _check(type(identity) is dict and set(identity) == {'device','inode','birthNs','modifiedNs'}
                   and all(type(value) is str and re.fullmatch('[0-9]{1,24}',value) for value in identity.values())
                   and int(identity['inode']) > 0, 'SNAPSHOT_INVALID')
    _check(coordinate['file'] == files[-1]['name'] and coordinate['position'] == files[-1]['size'], 'COORDINATE_CHANGED')
    return base


def _state(info):
    _check(stat.S_ISREG(info.st_mode) and not getattr(info,'st_file_attributes',0) & 0x400 and info.st_ino > 0, 'FILE_REPARSE_OR_INVALID')
    return {'size':info.st_size,'identity':{'device':str(info.st_dev),'inode':str(info.st_ino),
            'birthNs':str(getattr(info,'st_birthtime_ns',info.st_ctime_ns)),'modifiedNs':str(info.st_mtime_ns)}}


def _file_state(path):
    return _state(os.lstat(path))


def _receipt_connections(receipts, context):
    _check(type(receipts) is list and len(receipts) <= 64, 'RECEIPT_INVALID')
    writers = set()
    for receipt in receipts:
        _check(type(receipt) is dict and type(receipt.get('success')) is bool, 'RECEIPT_INVALID')
        fields = {'kind','success','phase','planSha256','guardConnectionId','serverUuid','connectionIds'}
        fields.add('migrationsExecuted' if receipt['success'] else 'code')
        if 'crossAdoption' in receipt:
            fields.add('crossAdoption')
            adoption = receipt['crossAdoption']
            _check(receipt['success'] and receipt.get('phase') == 'Migrate' and receipt.get('migrationsExecuted') == 0
                   and type(adoption) is dict and set(adoption) == {'manifestSha256','connectionId','relations','assignments'}
                   and type(adoption['manifestSha256']) is str and re.fullmatch('[A-F0-9]{64}',adoption['manifestSha256'])
                   and type(adoption['connectionId']) is int and receipt.get('connectionIds') == [adoption['connectionId']]
                   and all(type(adoption[key]) is int and 0 <= adoption[key] <= 2**31-1 for key in ('relations','assignments')),
                   'CROSS_ADOPTION_RECEIPT_INVALID')
        _check(set(receipt) == fields and receipt['kind'] == 'PublicFlyway' and receipt['phase'] in ('Preflight','Migrate')
               and receipt['planSha256'] == context['planSha256'] and type(receipt['guardConnectionId']) is int
               and receipt['guardConnectionId'] == context['guardConnectionId'] and receipt['serverUuid'] == context['serverUuid'], 'RECEIPT_INVALID')
        ids = receipt['connectionIds']
        _check(type(ids) is list and len(ids) <= 64 and all(type(value) is int and 0 < value < 2**32
               and value != context['guardConnectionId'] for value in ids) and len(set(ids)) == len(ids), 'RECEIPT_INVALID')
        if receipt['success']:
            count = receipt['migrationsExecuted']
            _check(ids and type(count) is int and 0 <= count <= 36 and (receipt['phase'] != 'Preflight' or count == 0), 'RECEIPT_INVALID')
        else:
            _check(type(receipt['code']) is str and re.fullmatch('PUBLIC_FLYWAY_[A-Z_]{1,80}',receipt['code']), 'RECEIPT_INVALID')
        if receipt['phase'] == 'Migrate':
            writers.update(ids)
    return writers


# 这些表须由绑定计划确认原先不存在，且仅接受同一已核 Flyway 连接的 INSERT。
_MIGRATION_TABLE_TYPES = {
    'platform_identity_notice_event_intent': bytes([8,15,252,15,8,252,252,252,15,8,15,15,15,8,8,18,18]),
    'platform_identity_notice_recipient_receipt': bytes([8,8,8,15,252,252,254,8,15,15,18,18]),
    'system_auxiliary_type_preset_version': bytes([8,245,18]),
    'global_login_identity_coverage': bytes([8,15,8,15,254]),
}
_CROSS_ADOPTION_TABLES = {
    b'cross_tenant_authorization\0': ('relations',22,1 << 17),
    b'cross_tenant_assignment\0': ('assignments',10,0),
}


def _migration_tables(value):
    if value is None:
        return frozenset()
    _check(type(value) is list and len(value) <= len(_MIGRATION_TABLE_TYPES)
           and all(type(name) is str and name in _MIGRATION_TABLE_TYPES for name in value)
           and len(set(value)) == len(value), 'MIGRATION_TABLE_INVALID')
    return frozenset(value)

def scan_chain(spans, server_id, connection_ids, migration_tables=None, *, adoption=None):
    """spans由控制器依已绑定文件身份和起止坐标提供，不自行枚举或扩大读取范围。"""
    if type(spans) is not list or not 1 <= len(spans) <= 128:
        raise BinlogRejected('PUBLIC_BINLOG_CHAIN_INVALID')
    if any(type(span) not in (tuple,list) or len(span) != 4 for span in spans):
        raise BinlogRejected('PUBLIC_BINLOG_CHAIN_INVALID')
    names = []
    for name, _, _, _ in spans:
        match = re.fullmatch(r'([A-Za-z0-9_.-]+)[.]([0-9]{6,10})',name) if type(name) is str else None
        if match is None or '..' in name or len(name) > 255 or not 0 < int(match[2]) < 2**32:
            raise BinlogRejected('PUBLIC_BINLOG_CHAIN_INVALID')
        names.append((match[1],int(match[2])))
    if any(left[0] != right[0] or left[1]+1 != right[1] for left,right in zip(names,names[1:])):
        raise BinlogRejected('PUBLIC_BINLOG_CHAIN_INVALID')
    migration_tables = _migration_tables(list(migration_tables) if migration_tables is not None else None)
    results = []
    for index,(name,stream,start,end) in enumerate(spans):
        if index and start != 4:
            raise BinlogRejected('PUBLIC_BINLOG_CHAIN_INVALID')
        result = scan_span(stream,start,end,server_id,connection_ids,new_file=start == 4,migration_tables=migration_tables,
                           adoption=adoption)
        expected = spans[index+1][0] if index+1 < len(spans) else None
        if result['nextFile'] != expected:
            raise BinlogRejected('PUBLIC_BINLOG_ROTATION_LINK_MISMATCH')
        results.append(result)
    guard_events = sum(row['auditGuardInsertEvents'] for row in results)
    if guard_events > 1:
        raise BinlogRejected('PUBLIC_BINLOG_AUDIT_GUARD_INVALID')
    combined = {'files':len(spans),'rotationLinksVerified':len(spans)-1,
            'events':sum(row['events'] for row in results),
            'queryEvents':sum(row['queryEvents'] for row in results),
            'historyInsertEvents':sum(row['historyInsertEvents'] for row in results),
            'auditGuardInsertEvents':guard_events,
            'migrationInsertEvents':sum(row['migrationInsertEvents'] for row in results),
            'metadataChecksumsVerified':sum(row['metadataChecksumsVerified'] for row in results),
            'payloadChecksumsUnverified':sum(row['payloadChecksumsUnverified'] for row in results),
            'skippedSqlBytes':sum(row['skippedSqlBytes'] for row in results),
            'skippedRowBytes':sum(row['skippedRowBytes'] for row in results),
            'rowValuesRead':any(row['rowValuesRead'] for row in results),'sqlTextRead':False,'standaloneRecoveryPermission':False}
    if adoption:
        combined['crossAdoption'] = {key:sum(row['crossAdoption'][key] for row in results)
                                     for key in ('relations','assignments','transactions')}
    return combined


def scan_span(stream, start, end, server_id, connection_ids, *, new_file=False, migration_tables=None, adoption=None):
    """坐标和连接集合须来自同一活窗口及冻结执行器；不验证未读SQL或行载荷的CRC。"""
    def require(ok, code):
        if not ok:
            raise BinlogRejected('PUBLIC_BINLOG_' + code)

    require(type(start) is int and type(end) is int and 4 <= start <= end < 2**32,
            'EVENT_BOUNDARY_INVALID')
    require(type(server_id) is int and 0 < server_id < 2**32 and type(new_file) is bool,
            'CONTEXT_INVALID')
    require(type(connection_ids) is set and connection_ids
            and all(type(value) is int and 0 < value < 2**32 for value in connection_ids), 'CONTEXT_INVALID')
    require(not new_file or start == 4, 'FORMAT_INVALID')
    migration_tables = _migration_tables(list(migration_tables) if migration_tables is not None else None)
    result = {'events':0, 'queryEvents':0, 'historyInsertEvents':0, 'auditGuardInsertEvents':0, 'migrationInsertEvents':0, 'metadataChecksumsVerified':0,
              'payloadChecksumsUnverified':0, 'skippedSqlBytes':0, 'skippedRowBytes':0, 'nextFile':None,
              'rowValuesRead':False, 'sqlTextRead':False, 'standaloneRecoveryPermission':False}
    group = transaction = format_seen = previous_seen = False
    transaction_writer = None
    if adoption:
        result['crossAdoption'] = {'relations':0,'assignments':0,'transactions':0}
    tables = {}
    position = start
    stream.seek(start)
    while position < end:
        require(end - position >= 23, 'EVENT_BOUNDARY_INVALID')
        header = stream.read(19)
        require(len(header) == 19, 'EVENT_BOUNDARY_INVALID')
        _, kind, source_id, size, next_position, flags = struct.unpack('<IBIIIH', header)
        event_end = position + size
        require(size >= 23 and event_end <= end
                and (next_position == event_end or kind == 4 and next_position == 0), 'EVENT_BOUNDARY_INVALID')
        require(source_id == server_id, 'SERVER_CHANGED')
        masks = {2:0x20c, 4:0, 15:1, 16:0, 19:0, 30:0, 31:0, 32:0, 33:0x80, 34:0x80, 35:0x80}
        require(kind in masks, 'EVENT_UNSUPPORTED')
        require(flags & ~masks[kind] == 0, 'FLAGS_UNSUPPORTED')
        if new_file and not format_seen:
            require(kind == 15 and position == 4, 'FORMAT_MISSING')
        payload_end = event_end - 4
        metadata = bytearray(header)

        def read(count):
            require(type(count) is int and count >= 0 and stream.tell() + count <= payload_end,
                    'EVENT_BOUNDARY_INVALID')
            raw = stream.read(count)
            require(len(raw) == count, 'EVENT_BOUNDARY_INVALID')
            metadata.extend(raw)
            return raw

        def packed():
            first = read(1)[0]
            if first <= 250:
                return first
            require(first in (252,253,254), 'METADATA_INVALID')
            count = {252:2,253:3,254:8}[first]
            value = int.from_bytes(read(count),'little')
            require(value >= {252:251,253:65536,254:16777216}[first], 'METADATA_INVALID')
            return value

        def checksum():
            require(stream.tell() == payload_end, 'METADATA_INVALID')
            stored = stream.read(4)
            require(len(stored) == 4, 'EVENT_BOUNDARY_INVALID')
            if kind == 15:
                # FDE的使用中标志可在关文件时变化，不属于其校验内容。
                metadata[17] &= 0xfe
            require(zlib.crc32(metadata) == int.from_bytes(stored,'little'), 'METADATA_CHECKSUM_INVALID')
            result['metadataChecksumsVerified'] += 1

        if kind in (33,34):
            require(not group and not transaction and 42 <= payload_end-stream.tell() <= 1024,
                    'TRANSACTION_INVALID')
            body = read(payload_end-stream.tell())
            require(body[0] in (0,1) and body[25] == 2, 'METADATA_INVALID')
            checksum(); group = True; tables.clear()
        elif kind == 2:
            require(group, 'TRANSACTION_INVALID')
            thread, _, db_len, error, status_len = struct.unpack('<IIBHH',read(13))
            require(thread in connection_ids, 'WRITER_UNDECLARED')
            require(error == 0 and db_len == 12 and status_len <= payload_end-stream.tell()-13,
                    'QUERY_METADATA_INVALID')
            stream.seek(status_len,1)
            require(read(db_len+1) == b'finance_test\0', 'DATABASE_CHANGED')
            sql_size = payload_end-stream.tell()
            # 仅据固定执行器的连接和长度识别事务边界，不读取或宣称验证SQL字节。
            if sql_size == 5:
                require(not transaction, 'TRANSACTION_INVALID'); transaction = True; transaction_writer = thread
            elif sql_size == 6:
                require(transaction and not adoption, 'TRANSACTION_INVALID'); transaction = group = False; tables.clear()
            else:
                require(sql_size > 6 and not transaction and not adoption, 'QUERY_METADATA_INVALID'); group = False
            result['queryEvents'] += 1; result['skippedSqlBytes'] += sql_size
            result['payloadChecksumsUnverified'] += 1
            stream.seek(event_end)
        elif kind == 19:
            require(transaction, 'TRANSACTION_INVALID')
            post = read(8); table_id = int.from_bytes(post[:6],'little')
            require(table_id > 0 and int.from_bytes(post[6:],'little') in (0,1), 'METADATA_INVALID')
            db_len = read(1)[0]
            require(db_len == 12 and read(db_len+1) == b'finance_test\0', 'DATABASE_CHANGED')
            table_len = read(1)[0]
            table_name = read(table_len+1)
            if adoption:
                require(transaction_writer == adoption['connectionId'] and table_name in _CROSS_ADOPTION_TABLES,
                        'BUSINESS_WRITE')
                kind_name, count, generated = _CROSS_ADOPTION_TABLES[table_name]
                require(packed() == count, 'CROSS_ADOPTION_MAP_INVALID')
                read(count)
                meta_length = packed()
                require(0 < meta_length <= 1024, 'CROSS_ADOPTION_MAP_INVALID')
                read(meta_length)
                read((count+7)//8)
                seen = set()
                while stream.tell() < payload_end:
                    field = read(1)[0]
                    require(field in (1,2,3) and field not in seen, 'OPTIONAL_METADATA_UNSUPPORTED')
                    seen.add(field); length = packed()
                    require(0 < length <= 1024 and stream.tell()+length <= payload_end, 'METADATA_INVALID')
                    read(length)
                checksum(); tables[table_id] = (kind_name,count,generated)
                require(stream.tell() == event_end, 'EVENT_BOUNDARY_INVALID')
                result['events'] += 1; position = event_end
                continue
            if table_name == b'platform_audit_identity_guard\0':
                require(table_len == 29 and packed() == 1 and read(1) == b'\x01'
                        and packed() == 0 and read(1) == b'\x00', 'AUDIT_GUARD_MAP_INVALID')
                if stream.tell() < payload_end:
                    require(read(1) == b'\x01' and packed() == 1 and read(1) == b'\x80', 'AUDIT_GUARD_MAP_INVALID')
                checksum(); tables[table_id] = 'guard'
                require(stream.tell() == event_end, 'EVENT_BOUNDARY_INVALID')
                result['events'] += 1; position = event_end
                continue
            allowed_name = next((name for name in migration_tables if table_name == name.encode('ascii')+b'\0'), None)
            if allowed_name is not None:
                expected = _MIGRATION_TABLE_TYPES[allowed_name]
                require(table_len == len(allowed_name) and packed() == len(expected)
                        and read(len(expected)) == expected, 'MIGRATION_TABLE_MAP_INVALID')
                meta_length = packed()
                require(meta_length <= 1024, 'MIGRATION_TABLE_MAP_INVALID')
                read(meta_length)
                read((len(expected)+7)//8)
                seen = set()
                while stream.tell() < payload_end:
                    field = read(1)[0]
                    require(field in (1,2,3) and field not in seen, 'OPTIONAL_METADATA_UNSUPPORTED')
                    seen.add(field); length = packed()
                    require(0 < length <= 1024 and stream.tell()+length <= payload_end, 'METADATA_INVALID')
                    read(length)
                checksum(); tables[table_id] = ('migration',len(expected))
                require(stream.tell() == event_end, 'EVENT_BOUNDARY_INVALID')
                result['events'] += 1; position = event_end
                continue
            require(table_len == 21 and table_name == b'flyway_schema_history\0', 'BUSINESS_WRITE')
            require(packed() == 10 and read(10) == bytes([3,15,15,15,15,3,15,17,3,1]), 'HISTORY_MAP_INVALID')
            require(packed() == 11, 'HISTORY_MAP_INVALID')
            field_meta = read(11)
            widths = struct.unpack('<HHHHH',field_meta[:10])
            require(any(widths == tuple(length*scale for length in (50,200,20,1000,100)) for scale in (1,2,3,4))
                    and field_meta[10] == 0 and read(2) == b'\x22\0', 'HISTORY_MAP_INVALID')
            seen = set()
            while stream.tell() < payload_end:
                field = read(1)[0]
                require(field in (1,2,3) and field not in seen, 'OPTIONAL_METADATA_UNSUPPORTED'); seen.add(field)
                length = packed()
                require(0 < length <= 64 and stream.tell()+length <= payload_end, 'METADATA_INVALID')
                if field == 1:
                    require(length == 1 and read(1) == b'\0', 'HISTORY_MAP_INVALID')
                else:
                    field_end = stream.tell()+length
                    while stream.tell() < field_end:
                        require(packed() <= 65535 and stream.tell() <= field_end, 'METADATA_INVALID')
                    require(stream.tell() == field_end, 'METADATA_INVALID')
            checksum(); tables[table_id] = 'history'
        elif kind in (30,31,32):
            require(kind == (31 if adoption else 30), 'HISTORY_MUTATION_UNSUPPORTED')
            require(transaction, 'TRANSACTION_INVALID')
            post = read(10); table_id = int.from_bytes(post[:6],'little')
            row_flags, extra_length = struct.unpack('<HH',post[6:])
            require(table_id in tables, 'ROW_MAP_MISSING')
            require(row_flags & ~9 == 0 and extra_length == 2, 'ROW_METADATA_INVALID')
            if adoption:
                kind_name, count, generated = tables[table_id]
                require(packed() == count, 'ROW_METADATA_INVALID')
                required_columns = ((1 << count)-1) & ~generated
                for _ in range(2):
                    bitmap = int.from_bytes(read((count+7)//8),'little')
                    require(bitmap & required_columns == required_columns, 'ROW_METADATA_INVALID')
                row_size = payload_end-stream.tell()
                require(row_size > 0, 'ROW_METADATA_INVALID')
                result['crossAdoption'][kind_name] += 1
                result['skippedRowBytes'] += row_size
                result['payloadChecksumsUnverified'] += 1
                stream.seek(event_end)
                if row_flags & 1:
                    tables.clear()
                result['events'] += 1; position = event_end
                continue
            if tables[table_id] == 'guard':
                require(packed() == 1 and read(1)[0] & 1 == 1
                        and payload_end-stream.tell() == 2 and read(2) == b'\x00\x01', 'AUDIT_GUARD_ROW_INVALID')
                checksum(); result['auditGuardInsertEvents'] += 1; result['rowValuesRead'] = True
                require(result['auditGuardInsertEvents'] == 1, 'AUDIT_GUARD_ROW_INVALID')
                if row_flags & 1:
                    tables.clear()
                require(stream.tell() == event_end, 'EVENT_BOUNDARY_INVALID')
                result['events'] += 1; position = event_end
                continue
            if isinstance(tables[table_id],tuple) and tables[table_id][0] == 'migration':
                count = tables[table_id][1]
                require(packed() == count, 'ROW_METADATA_INVALID')
                columns = int.from_bytes(read((count+7)//8),'little')
                require(columns & ((1 << count)-1) == (1 << count)-1, 'ROW_METADATA_INVALID')
                row_size = payload_end-stream.tell()
                require(row_size > 0, 'ROW_METADATA_INVALID')
                result['migrationInsertEvents'] += 1; result['skippedRowBytes'] += row_size
                result['payloadChecksumsUnverified'] += 1
                stream.seek(event_end)
                if row_flags & 1:
                    tables.clear()
                require(stream.tell() == event_end, 'EVENT_BOUNDARY_INVALID')
                result['events'] += 1; position = event_end
                continue
            require(packed() == 10, 'ROW_METADATA_INVALID')
            columns = int.from_bytes(read(2),'little')
            # Only the ten column bits are significant; MySQL may set padding bits.
            require(columns & 0x3ff == 0x3ff, 'ROW_METADATA_INVALID')
            row_size = payload_end-stream.tell()
            require(row_size >= 2, 'ROW_METADATA_INVALID')
            result['historyInsertEvents'] += 1; result['skippedRowBytes'] += row_size
            result['payloadChecksumsUnverified'] += 1
            stream.seek(event_end)
            if row_flags & 1:
                tables.clear()
        elif kind == 16:
            require(group and transaction and payload_end-stream.tell() == 8, 'TRANSACTION_INVALID')
            if adoption:
                require(transaction_writer == adoption['connectionId'], 'WRITER_UNDECLARED')
                result['crossAdoption']['transactions'] += 1
            read(8); checksum(); group = transaction = False; tables.clear()
        elif kind == 15:
            require(new_file and position == 4 and not format_seen and not group, 'FORMAT_UNEXPECTED')
            require(payload_end-stream.tell() == 97, 'FORMAT_INVALID')
            body = read(payload_end-stream.tell())
            require(len(body) == 97 and int.from_bytes(body[:2],'little') == 4 and body[56] == 19 and body[-1] == 1,
                    'FORMAT_INVALID')
            version = body[2:52].split(b'\0',1)[0]
            require(re.fullmatch(rb'8[.]0[.]12(?:[-+][A-Za-z0-9_.-]+)?',version) is not None, 'FORMAT_INVALID')
            lengths = body[57:-1]
            require(all(lengths[k-1] == n for k,n in ((2,13),(4,8),(19,8),(30,10),(31,10),(32,10))), 'FORMAT_INVALID')
            checksum(); format_seen = True
        elif kind == 35:
            require(new_file and format_seen and not previous_seen and not group
                    and 8 <= payload_end-stream.tell() <= 65536, 'FORMAT_UNEXPECTED')
            read(payload_end-stream.tell()); checksum(); previous_seen = True
        elif kind == 4:
            require(not group and not transaction and event_end == end and 9 <= payload_end-stream.tell() <= 263,
                    'ROTATION_INVALID')
            require(int.from_bytes(read(8),'little') == 4, 'ROTATION_INVALID')
            name = read(payload_end-stream.tell())
            require(re.fullmatch(rb'[A-Za-z0-9_.-]+[.][0-9]{6,10}',name) is not None and b'..' not in name,
                    'ROTATION_INVALID')
            checksum(); result['nextFile'] = name.decode('ascii')
        require(stream.tell() == event_end, 'EVENT_BOUNDARY_INVALID')
        result['events'] += 1; position = event_end
    require(not group and not transaction, 'TRANSACTION_INCOMPLETE')
    require(not new_file or format_seen, 'FORMAT_MISSING')
    return result


if __name__ == '__main__':
    import sys
    sys.stdout.reconfigure(encoding='utf-8')

    def unique(pairs):
        value = {}
        for key,item in pairs:
            _check(key not in value, 'JSON_DUPLICATE_KEY')
            value[key] = item
        return value

    try:
        _check(len(sys.argv) == 2 and sys.argv[1] in ('capture','verify','verify-handoff'), 'CONTEXT_INVALID')
        raw = sys.stdin.buffer.read(262145)
        _check(len(raw) <= 262144, 'INPUT_TOO_LARGE')
        data = json.loads(raw.decode('utf-8-sig'),object_pairs_hook=unique)
        if sys.argv[1] == 'capture':
            result = capture_snapshot(data)
        elif sys.argv[1] == 'verify':
            _check(type(data) is dict and set(data) == {'start','end','receipts','migrationTables'}, 'CONTEXT_INVALID')
            result = verify_snapshots(data['start'],data['end'],data['receipts'],data['migrationTables'])
        else:
            _check(type(data) is dict and set(data) == {'start','end','writerConnections','migrationTables'}, 'CONTEXT_INVALID')
            result = verify_snapshots(data['start'],data['end'],None,data['migrationTables'],data['writerConnections'])
        print(json.dumps(result,ensure_ascii=False,separators=(',',':')))
    except Exception as failure:
        code = str(failure) if isinstance(failure,BinlogRejected) else 'PUBLIC_BINLOG_IO_OR_INPUT_REJECTED'
        print(json.dumps({'kind':'PublicLogRejected','code':code,'standaloneRecoveryPermission':False}))
        raise SystemExit(1)
