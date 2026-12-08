"""按冻结公共定义核对结构语义；不执行SQL或修补目标结构。"""
from collections import Counter, defaultdict
import hashlib
from pathlib import Path
import re
import runpy

ROOT = Path(__file__).absolute().parents[1]
producer = runpy.run_path(str(ROOT / 'scripts/prepare-public-install-package.py'))
require, TOKEN = producer['require'], producer['TOKEN']


def tokens(text):
    return [match.group() for match in TOKEN.finditer(text) if match.lastgroup not in ('space','comment')]


def identifier(value):
    name = value.strip('`')
    require(re.fullmatch('[a-z][a-z0-9_]{0,63}', name) is not None, 'PUBLIC_IDENTIFIER_INVALID')
    return name


def table_options(sources):
    result = {}
    for payload in sources.values():
        values = tokens(payload.decode('utf-8-sig'))
        index, start = 0, True
        while index < len(values):
            value = values[index].upper()
            if start and value == 'CREATE':
                require(values[index + 1].upper() == 'TABLE', 'PUBLIC_CREATE_UNSUPPORTED')
                index += 2
                if [v.upper() for v in values[index:index + 3]] == ['IF','NOT','EXISTS']:
                    index += 3
                name = identifier(values[index])
                require(name not in result and values[index + 1] == '(', 'PUBLIC_CREATE_UNSUPPORTED')
                index += 2
                depth = 1
                while index < len(values) and depth:
                    depth += (values[index] == '(') - (values[index] == ')')
                    index += 1
                require(depth == 0, 'PUBLIC_CREATE_UNSUPPORTED')
                options = {}
                while index < len(values) and values[index] != ';':
                    key = values[index].upper()
                    index += 1
                    if key == 'DEFAULT':
                        key = values[index].upper()
                        index += 1
                    require(key in ('ENGINE','CHARSET','COLLATE','ROW_FORMAT','COMMENT'), 'PUBLIC_TABLE_OPTION_UNSUPPORTED')
                    if values[index] == '=':
                        index += 1
                    require(key not in options, 'PUBLIC_TABLE_OPTION_DUPLICATE')
                    options[key] = values[index].strip("'").lower()
                    index += 1
                require(options.get('ENGINE') == 'innodb' and options.get('CHARSET') in ('ascii','utf8mb4'), 'PUBLIC_TABLE_OPTION_UNSUPPORTED')
                result[name] = options
            start = index < len(values) and values[index] == ';'
            index += 1
    return result


def column_type(value):
    value = re.sub(r'\s+', ' ', value.lower().strip())
    require(re.fullmatch(r'(?:bigint|int|tinyint)(?:\([0-9]+\))?(?: unsigned)?|(?:varchar|char|binary|varbinary)\([0-9]+\)|datetime(?:\([0-6]\))?|json|longtext|longblob|text', value),
            'PUBLIC_COLUMN_TYPE_UNSUPPORTED')
    if value.startswith(('bigint','int')):
        value = re.sub(r'\([0-9]+\)', '', value)
    if value in ('tinyint','tinyint unsigned'):
        value = 'tinyint(3) unsigned' if value.endswith(' unsigned') else 'tinyint(4)'
    if value == 'datetime':
        value = 'datetime(0)'
    return value


def clock(value):
    match = re.fullmatch(r'current_timestamp(?:\(([0-6]?)\))?', value.lower())
    require(match is not None, 'PUBLIC_DEFAULT_UNSUPPORTED')
    return 'current_timestamp(' + (match[1] or '0') + ')'


def expression(values):
    flattened = ''.join(value.strip('`').lower() for value in values if value not in ('(',')'))
    if not flattened:
        return ''
    if flattened in ('castrequest_keyasbinary','castrequest_keyascharcharsetbinary'):
        return 'castrequest_keyasbinary'
    require(re.fullmatch(r'casewhen[a-z][a-z0-9_]*=[0-9]+then[a-z][a-z0-9_]*elsenullend', flattened),
            'PUBLIC_GENERATION_EXPRESSION_UNSUPPORTED')
    return flattened


def column_default(table, name, value):
    if value is None:
        return None
    if table == 'system_auxiliary_type_preset_version':
        defaults = {'record_type': 'AUX_TYPE_DEFAULT', 'template_id': '0', 'template_code': 'AUXILIARY_TYPES'}
        if name in defaults:
            known = defaults[name]
            require(value in (known, "'" + known + "'"), 'PUBLIC_AUXILIARY_PRESET_UPDATE_INVALID')
            return known
    if value == '1' and (table, name) in {('platform_identity_user','login_lock_revision'),
                                         ('platform_system_print_template','revision')}:
        return value
    return clock(value)


def expected_column(column, options, defaults, ordinal, table=None):
    values = tokens(column['definition'])
    require(identifier(values[0]) == column['name'] and values[1].upper() == column['type'], 'PUBLIC_COLUMN_DEFINITION_INVALID')
    index, data_type = 2, values[1]
    if index < len(values) and values[index] == '(':
        end = values.index(')', index)
        data_type += ''.join(values[index:end + 1])
        index = end + 1
    if index < len(values) and values[index].upper() == 'UNSIGNED':
        data_type += ' unsigned'
        index += 1
    normalized_type = column_type(data_type)
    character = normalized_type.startswith(('varchar(','char(')) or normalized_type in ('text','longtext')
    charset, collation = (options['CHARSET'], options.get('COLLATE')) if character else (None, None)
    nullable, default, auto, update, generated, formula, primary = True, None, False, None, None, '', False
    while index < len(values):
        key = values[index].upper()
        index += 1
        if key == 'NOT':
            require(values[index].upper() == 'NULL', 'PUBLIC_COLUMN_DEFINITION_UNSUPPORTED')
            nullable, index = False, index + 1
        elif key == 'NULL':
            nullable = True
        elif key == 'AUTO_INCREMENT':
            auto = True
        elif key == 'PRIMARY':
            require(values[index].upper() == 'KEY', 'PUBLIC_COLUMN_DEFINITION_UNSUPPORTED')
            primary, nullable, index = True, False, index + 1
        elif key in ('DEFAULT','ON'):
            if key == 'ON':
                require(values[index].upper() == 'UPDATE', 'PUBLIC_COLUMN_DEFINITION_UNSUPPORTED')
                index += 1
            value = values[index]
            index += 1
            if index < len(values) and values[index] == '(':
                end = values.index(')', index)
                value += ''.join(values[index:end + 1])
                index = end + 1
            if key == 'DEFAULT':
                default = column_default(table, column['name'], None if value.upper() == 'NULL' else value)
            else:
                update = clock(value)
        elif key == 'CHARACTER':
            require(character and values[index].upper() == 'SET', 'PUBLIC_COLUMN_DEFINITION_UNSUPPORTED')
            charset, collation, index = values[index + 1].lower(), None, index + 2
        elif key == 'COLLATE':
            require(character, 'PUBLIC_COLUMN_DEFINITION_UNSUPPORTED')
            collation, index = values[index].lower(), index + 1
        elif key == 'GENERATED':
            if values[index].upper() == 'ALWAYS':
                index += 1
            require(values[index].upper() == 'AS' and values[index + 1] == '(', 'PUBLIC_COLUMN_DEFINITION_UNSUPPORTED')
            index += 2
            begin, depth = index, 1
            while index < len(values) and depth:
                depth += (values[index] == '(') - (values[index] == ')')
                index += 1
            require(depth == 0 and values[index].upper() in ('STORED','VIRTUAL'), 'PUBLIC_COLUMN_DEFINITION_UNSUPPORTED')
            formula, generated, index = expression(values[begin:index - 1]), values[index].upper(), index + 1
        elif key == 'COMMENT':
            require(values[index].startswith("'") and index + 1 == len(values), 'PUBLIC_COLUMN_DEFINITION_UNSUPPORTED')
            index += 1
        else:
            raise ValueError('PUBLIC_COLUMN_DEFINITION_UNSUPPORTED')
    if character:
        require(charset in defaults, 'PUBLIC_CHARSET_DEFAULT_MISSING')
        collation = collation or defaults[charset]
    precision = int(re.fullmatch(r'datetime\(([0-6])\)', normalized_type)[1]) if normalized_type.startswith('datetime(') else None
    return {'name': column['name'], 'ordinal': ordinal, 'type': normalized_type, 'nullable': nullable, 'default': default,
            'charset': charset, 'collation': collation, 'auto': auto, 'update': update, 'generated': generated,
            'expression': formula, 'precision': precision}, primary


def expected_key(value):
    values = tokens(value.rstrip(','))
    primary = values[0].upper() == 'PRIMARY'
    unique = primary or values[0].upper() == 'UNIQUE'
    index = 2 if primary else (3 if unique else 2)
    require((primary and values[1].upper() == 'KEY') or (values[1 if unique else 0].upper() in ('KEY','INDEX')), 'PUBLIC_KEY_DEFINITION_UNSUPPORTED')
    require(values[index] == '(', 'PUBLIC_KEY_DEFINITION_UNSUPPORTED')
    index += 1
    columns = []
    while index < len(values):
        name, prefix, direction = identifier(values[index]), None, 'A'
        index += 1
        if values[index] == '(':
            end = values.index(')', index)
            require(''.join(values[index + 1:end]).isdigit(), 'PUBLIC_KEY_DEFINITION_UNSUPPORTED')
            prefix, index = int(''.join(values[index + 1:end])), end + 1
        if values[index].upper() in ('ASC','DESC'):
            direction, index = ('D' if values[index].upper() == 'DESC' else 'A'), index + 1
        columns.append((name, prefix, direction))
        if values[index] == ')':
            index += 1
            break
        require(values[index] == ',', 'PUBLIC_KEY_DEFINITION_UNSUPPORTED')
        index += 1
    require(index == len(values), 'PUBLIC_KEY_DEFINITION_UNSUPPORTED')
    return primary, 0 if unique else 1, tuple(columns), 'BTREE', 'YES'


def actual_column(row):
    require(row['nullable'] in ('YES','NO') and type(row['ordinal']) is int and row['ordinal'] > 0
            and type(row['default_is_null']) is int and row['default_is_null'] in (0,1), 'PUBLIC_COLUMN_METADATA_INVALID')
    require((row['default_value'] is None) == bool(row['default_is_null']), 'PUBLIC_COLUMN_METADATA_INVALID')
    require(row['datetime_precision'] is None or type(row['datetime_precision']) is int and 0 <= row['datetime_precision'] <= 6,
            'PUBLIC_COLUMN_METADATA_INVALID')
    extra = row['extra'].lower().strip()
    auto = 'auto_increment' in extra
    extra = extra.replace('auto_increment','')
    generated = 'STORED' if 'stored generated' in extra else ('VIRTUAL' if 'virtual generated' in extra else None)
    extra = extra.replace('stored generated','').replace('virtual generated','')
    match = re.search(r'on update (current_timestamp(?:\([0-6]?\))?)', extra)
    update = clock(match[1]) if match else None
    if match:
        extra = extra[:match.start()] + extra[match.end():]
    require(not extra.strip(), 'PUBLIC_COLUMN_EXTRA_UNSUPPORTED')
    return {'name': row['name'], 'ordinal': row['ordinal'], 'type': column_type(row['column_type']),
            'nullable': row['nullable'] == 'YES', 'default': column_default(row['table'], row['name'], row['default_value']),
            'charset': row['character_set'], 'collation': row['collation'], 'auto': auto, 'update': update,
            'generated': generated, 'expression': expression(tokens(row['generation_expression'] or '')),
            'precision': row['datetime_precision']}


def tenant_start_definition(definition, sources):
    # 1.2仍执行原ALTER，只能从原1.1定义升级，不能把目标七列冒充其起点。
    values = tokens(sources[definition['definition_file']].decode('utf-8-sig'))
    start = values.index('(') + 1
    parts, current, depth = [], [], 1
    for value in values[start:]:
        if value == '(':
            depth += 1
        elif value == ')':
            depth -= 1
            if depth == 0:
                parts.append(current)
                break
        if value == ',' and depth == 1:
            parts.append(current);current = []
        else:
            current.append(value)
    require(depth == 0 and all(parts), 'PUBLIC_LEGACY_TENANT_DEFINITION_INVALID')
    columns, keys = [], []
    for part in parts:
        if part[0].upper() in ('PRIMARY','UNIQUE','KEY','INDEX'):
            keys.append(' '.join(part))
        else:
            columns.append({'name': identifier(part[0]), 'type': part[1].upper(), 'definition': ' '.join(part)})
    require(len(columns) == 11, 'PUBLIC_LEGACY_TENANT_DEFINITION_INVALID')
    return {**definition, 'columns': columns, 'keys': keys}


def creation_command_definition(definition, sources, pending_versions):
    source = 'sql/migrations/tenant-directory/V1_13_0__tenant_creation_command_snapshot.sql'
    added = ('request_sha256', 'command_snapshot_json')
    if source not in sources and not any(column['name'] in added for column in definition['columns']):
        return definition
    require(source in sources, 'PUBLIC_CREATION_COMMAND_SOURCE_MISSING')
    updates = definition.get('definition_updates')
    require(isinstance(updates, list) and len(updates) == 1 and isinstance(updates[0], dict)
            and set(updates[0]) == {'path', 'sha256'} and updates[0]['path'] == source
            and updates[0]['sha256'] == hashlib.sha256(sources[source]).hexdigest().upper(),
            'PUBLIC_CREATION_COMMAND_SOURCE_MISMATCH')
    pattern = (r"\A(?:\s|--[ \t][^\r\n]*(?:\r?\n|\Z))*ALTER\s+TABLE\s+tenant_creation_reservation\s+ADD\s+COLUMN\s+"
               r"(?P<request>request_sha256\s+CHAR\(64\)\s+NULL\s+COMMENT\s+'[^'\\]*')\s*,\s*ADD\s+COLUMN\s+"
               r"(?P<snapshot>command_snapshot_json\s+JSON\s+NULL\s+COMMENT\s+'[^'\\]*')\s*;\s*\Z")
    match = re.fullmatch(pattern, sources[source].decode('utf-8'), re.ASCII)
    require(match is not None, 'PUBLIC_CREATION_COMMAND_SOURCE_INVALID')
    require([column['name'] for column in definition['columns'][-2:]] == list(added), 'PUBLIC_CREATION_COMMAND_DEFINITION_INVALID')
    for name, group in zip(added, ('request', 'snapshot')):
        columns = [column for column in definition['columns'] if column['name'] == name]
        require(len(columns) == 1 and columns[0]['definition'] == match[group], 'PUBLIC_CREATION_COMMAND_DEFINITION_INVALID')
    # 只有明确待执行1.13时才按加列前结构核起点；应用后必须核完整目标。
    return ({**definition, 'columns': definition['columns'][:-2]}
            if '1.13.0' in pending_versions else definition)


def migration_statements(payload):
    statements, current = [], []
    for value in tokens(payload.decode('utf-8', errors='strict')):
        if value == ';':
            require(current, 'PUBLIC_UPDATE_SOURCE_INVALID')
            statements.append(current)
            current = []
        else:
            current.append(value)
    require(not current, 'PUBLIC_UPDATE_SOURCE_INVALID')
    return statements


def split_sql_parts(values):
    parts, current, depth = [], [], 0
    for value in values:
        if value == ',' and depth == 0:
            require(current, 'PUBLIC_UPDATE_SOURCE_INVALID')
            parts.append(current)
            current = []
        else:
            depth += (value == '(') - (value == ')')
            require(depth >= 0, 'PUBLIC_UPDATE_SOURCE_INVALID')
            current.append(value)
    require(depth == 0 and current, 'PUBLIC_UPDATE_SOURCE_INVALID')
    return parts + [current]


def require_new_table_definition(definition, sources):
    statements = migration_statements(sources[definition['definition_file']])
    if definition['name'] == 'platform_system_print_template_version':
        require(len(statements) == 2 and statements[0][:3] == ['ALTER','TABLE','platform_system_print_template']
                and statements[1][:3] == ['CREATE','TABLE',definition['name']], 'PUBLIC_PRINT_VERSION_SOURCE_INVALID')
    if definition['name'] == 'system_auxiliary_type_preset_version':
        require(definition['definition_file'] == 'sql/migrations/tenant-directory/V1_34_0__system_auxiliary_type_preset_version.sql',
                'PUBLIC_AUXILIARY_PRESET_SOURCE_INVALID')
        producer['require_auxiliary_preset_source'](sources[definition['definition_file']])
    if definition['name'] == 'platform_business_audit_event':
        require(len(statements) == 1, 'PUBLIC_CREATE_SOURCE_INVALID')
    if definition['definition_file'] == 'sql/migrations/tenant-directory/V1_19_0__platform_audit_archive.sql':
        names = {'platform_audit_archive_batch', 'platform_audit_archive_object',
                 'platform_audit_archive_index', 'platform_audit_archive_pin'}
        require(len(statements) == len(names) and {row[2] for row in statements if row[:2] == ['CREATE', 'TABLE']} == names,
                'PUBLIC_CREATE_SOURCE_INVALID')
    if definition['definition_file'] == 'sql/migrations/tenant-directory/V1_23_0__identity_notice_reliable_delivery.sql':
        names = {'platform_identity_notice_event_intent','platform_identity_notice_recipient_receipt',
                 'platform_identity_notice_channel_task','platform_identity_notice_delivery_attempt'}
        creates = [row for row in statements if row[:2] == ['CREATE','TABLE']]
        inserts = [row for row in statements if row[:2] == ['INSERT','INTO']]
        require(len(statements) == 8 and statements[4] == ['START','TRANSACTION'] and statements[7] == ['COMMIT']
                and {identifier(row[2]) for row in creates} == names
                and [identifier(row[2]) for row in inserts] == ['platform_identity_notice_event_intent',
                    'platform_identity_notice_recipient_receipt'], 'PUBLIC_CREATE_SOURCE_INVALID')
    if definition['definition_file'] == 'sql/migrations/tenant-directory/V1_29_0__identity_password_recovery.sql':
        names = {'identity_password_recovery_request','identity_password_recovery_verification'}
        require(len(statements)==2 and {identifier(row[2]) for row in statements if row[:2]==['CREATE','TABLE']}==names,
                'PUBLIC_CREATE_SOURCE_INVALID')
    if definition['name'] == 'global_login_identity_coverage':
        seed = "INSERT INTO global_login_identity_coverage (id,coverage_state,generation,writer_contract,source_batch_digest) VALUES (1,'UNKNOWN',0,NULL,NULL)"
        require(len(statements) == 2 and statements[1] == tokens(seed), 'PUBLIC_CREATE_SOURCE_INVALID')
    creates = [row for row in statements if row[:2] == ['CREATE', 'TABLE'] and identifier(row[2]) == definition['name']]
    require(len(creates) == 1 and creates[0][3:4] == ['('], 'PUBLIC_CREATE_SOURCE_INVALID')
    statement, depth, end = creates[0], 1, 4
    while end < len(statement) and depth:
        depth += (statement[end] == '(') - (statement[end] == ')')
        end += 1
    require(depth == 0, 'PUBLIC_CREATE_SOURCE_INVALID')
    actual = split_sql_parts(statement[4:end - 1])
    expected = [tokens(column['definition']) for column in definition['columns']]
    expected += [tokens(key) for key in definition['keys']]
    require(actual == expected, 'PUBLIC_CREATE_SOURCE_INVALID')


def added_columns_definition(definition, sources, pending_versions):
    if definition['name'] == 'wecom_login_attempt':
        source = 'sql/migrations/tenant-directory/V1_15_0__identity_qualification.sql'
        version = '1.15.0'
        added = ('qualification_format','public_qualification_epoch','public_qualification_seq',
                 'tenant_qualification_epoch','tenant_qualification_seq')
        index = None
        heads = [['CREATE','TABLE','identity_qualification_anchor'],
                 ['CREATE','TABLE','identity_qualification_target'], ['ALTER','TABLE',definition['name']]]
        alter_index = 2
    else:
        source = 'sql/migrations/tenant-directory/V1_17_0__platform_audit_source_identity.sql'
        version = '1.17.0'
        added = ('source_namespace','source_event_key','source_subevent_present','source_subevent_key','source_identity_hash')
        index = 'KEY idx_platform_audit_source_identity (source_identity_hash, event_id)'
        heads = [['CREATE','TABLE','platform_audit_identity_guard'], ['ALTER','TABLE',definition['name']]]
        alter_index = 1
    if source not in sources:
        require(not any(column['name'] in added for column in definition['columns']), 'PUBLIC_UPDATE_SOURCE_MISSING')
        return definition
    updates = definition.get('definition_updates')
    allowed_extra = {'sql/migrations/tenant-directory/V1_25_0__wecom_session_source_snapshot.sql',
                     'sql/migrations/tenant-directory/V1_30_0__wecom_recovery_attempt.sql'} if definition['name'] == 'wecom_login_attempt' else set()
    require(isinstance(updates,list) and len([item for item in updates if item.get('path') == source]) == 1
            and all(item.get('path') == source or item.get('path') in allowed_extra for item in updates)
            and next(item for item in updates if item.get('path') == source) ==
                {'path':source,'sha256':hashlib.sha256(sources[source]).hexdigest().upper()},
            'PUBLIC_UPDATE_SOURCE_MISMATCH')
    statements = migration_statements(sources[source])
    require(len(statements) == 3 and all(statements[i][:3] == head for i, head in enumerate(heads)),
            'PUBLIC_UPDATE_SOURCE_INVALID')
    if index is not None:
        require(statements[2] == ['INSERT','INTO','platform_audit_identity_guard','(','guard_id',')','VALUES','(','1',')'],
                'PUBLIC_UPDATE_SOURCE_INVALID')
    require([column['name'] for column in definition['columns'][-len(added):]] == list(added), 'PUBLIC_UPDATE_DEFINITION_INVALID')
    expected = [['ADD','COLUMN'] + tokens(column['definition']) for column in definition['columns'][-len(added):]]
    if index is not None:
        require(definition['keys'][-1:] == [index], 'PUBLIC_UPDATE_DEFINITION_INVALID')
        expected.append(['ADD'] + tokens(index))
    require(split_sql_parts(statements[alter_index][3:]) == expected, 'PUBLIC_UPDATE_DEFINITION_INVALID')
    if version not in pending_versions:
        return definition
    return {**definition, 'columns': definition['columns'][:-len(added)],
            'keys': definition['keys'][:-1] if index is not None else definition['keys']}


def identity_key_update_definition(definition, sources, pending_versions):
    source = 'sql/migrations/tenant-directory/V1_20_0__global_login_identity.sql'
    added = ('login_username','login_phone_key','login_email_key','login_normalization_version')
    keys = ('uk_global_login_username','uk_global_login_phone','uk_global_login_email')
    require(source in sources, 'PUBLIC_IDENTITY_KEY_SOURCE_MISSING')
    updates = [{'path':source,'sha256':hashlib.sha256(sources[source]).hexdigest().upper()}]
    revision_source = 'sql/migrations/tenant-directory/V1_33_0__platform_login_lock_revision.sql'
    revision_columns = [column for column in definition['columns'] if column['name'] == 'login_lock_revision']
    if revision_source in sources:
        updates.append({'path':revision_source,'sha256':hashlib.sha256(sources[revision_source]).hexdigest().upper()})
        require(len(revision_columns) == 1 and revision_columns[0] == definition['columns'][-1]
                and revision_columns[0]['type'] == 'BIGINT', 'PUBLIC_LOGIN_LOCK_REVISION_DEFINITION_INVALID')
        fields = tokens(revision_columns[0]['definition'])
        require(len(fields) == 8 and fields[:7] == ['login_lock_revision','BIGINT','NOT','NULL','DEFAULT','1','COMMENT']
                and fields[7].startswith("'") and fields[7].endswith("'")
                and migration_statements(sources[revision_source]) ==
                    [['ALTER','TABLE','platform_identity_user','ADD','COLUMN'] + fields],
                'PUBLIC_LOGIN_LOCK_REVISION_DEFINITION_INVALID')
        if '1.33.0' in pending_versions:
            definition = {**definition, 'columns':definition['columns'][:-1]}
    else:
        require(not revision_columns, 'PUBLIC_LOGIN_LOCK_REVISION_SOURCE_MISSING')
    require(definition.get('definition_updates') == updates, 'PUBLIC_IDENTITY_KEY_SOURCE_MISMATCH')
    statements = migration_statements(sources[source])
    require(len(statements)==1 and statements[0][:2]==['ALTER','TABLE']
            and identifier(statements[0][2])=='platform_identity_user', 'PUBLIC_IDENTITY_KEY_SOURCE_INVALID')
    columns = [column for column in definition['columns'] if column['name'] in added]
    require([column['name'] for column in columns] == list(added), 'PUBLIC_IDENTITY_KEY_DEFINITION_INVALID')
    actual_keys = definition['keys'][-3:]
    require([tokens(key)[2] for key in actual_keys] == list(keys), 'PUBLIC_IDENTITY_KEY_DEFINITION_INVALID')
    expected = [['ADD','COLUMN']+tokens(column['definition']) for column in columns]
    expected += [['ADD']+tokens(key) for key in actual_keys]
    require(split_sql_parts(statements[0][3:]) == expected, 'PUBLIC_IDENTITY_KEY_DEFINITION_INVALID')
    if '1.20.0' not in pending_versions:
        return definition
    return {**definition, 'columns':[column for column in definition['columns'] if column['name'] not in added],
            'keys':definition['keys'][:-3]}


def wecom_snapshot_update_definition(definition, sources, pending_versions, force_before=False):
    source = 'sql/migrations/tenant-directory/V1_25_0__wecom_session_source_snapshot.sql'
    fields = {'wecom_login_session': ('source_corp_id','source_agent_id','source_identity_epoch'),
              'wecom_login_attempt': ('source_identity_epoch',)}
    name = definition['name'];added = fields[name]
    anchors = {'wecom_login_session':('application_reference','source_corp_id','source_agent_id'),
               'wecom_login_attempt':('application_reference',)}[name]
    require(source in sources, 'PUBLIC_WECOM_SNAPSHOT_SOURCE_MISSING')
    updates = definition.get('definition_updates')
    require(isinstance(updates,list) and len([item for item in updates if item.get('path') == source]) == 1
            and next(item for item in updates if item.get('path') == source) ==
                {'path':source,'sha256':hashlib.sha256(sources[source]).hexdigest().upper()},
            'PUBLIC_WECOM_SNAPSHOT_SOURCE_MISMATCH')
    statements = migration_statements(sources[source])
    require(len(statements)==2 and all(row[:2]==['ALTER','TABLE'] for row in statements)
            and [identifier(row[2]) for row in statements] == ['wecom_login_session','wecom_login_attempt'],
            'PUBLIC_WECOM_SNAPSHOT_SOURCE_INVALID')
    columns = [column for column in definition['columns'] if column['name'] in added]
    require([column['name'] for column in columns] == list(added), 'PUBLIC_WECOM_SNAPSHOT_DEFINITION_INVALID')
    statement = statements[0 if name=='wecom_login_session' else 1]
    expected = [['ADD','COLUMN']+tokens(column['definition'])+['AFTER','`'+anchor+'`']
                for column,anchor in zip(columns,anchors)]
    def normalize_identifier(values):
        return [identifier(value) if value.startswith('`') else value for value in values]
    require([normalize_identifier(part) for part in split_sql_parts(statement[3:])] ==
            [normalize_identifier(part) for part in expected], 'PUBLIC_WECOM_SNAPSHOT_DEFINITION_INVALID')
    if not force_before and '1.25.0' not in pending_versions:
        return definition
    return {**definition,'columns':[column for column in definition['columns'] if column['name'] not in added]}


def wecom_recovery_update_definition(definition, sources, pending_versions):
    source = 'sql/migrations/tenant-directory/V1_30_0__wecom_recovery_attempt.sql'
    original_source = 'sql/migrations/tenant-directory/V1_14_0__wecom_login_attempt.sql'
    added = ('recovery_request_id','recovery_request_revision','recovery_target_user_id',
             'first_verification_state','first_verification_window_started_at_iso','first_verification_window_revision')
    anchors = ('consumed_at',) + added[:-1]
    updates = definition.get('definition_updates')
    require(source in sources and original_source in sources and isinstance(updates,list)
            and len([item for item in updates if item.get('path') == source]) == 1
            and next(item for item in updates if item.get('path') == source) ==
                {'path':source,'sha256':hashlib.sha256(sources[source]).hexdigest().upper()},
            'PUBLIC_WECOM_RECOVERY_SOURCE_MISMATCH')
    statements = migration_statements(sources[source])
    require(len(statements)==1 and statements[0][:2]==['ALTER','TABLE']
            and identifier(statements[0][2])=='wecom_login_attempt', 'PUBLIC_WECOM_RECOVERY_SOURCE_INVALID')
    columns = [column for column in definition['columns'] if column['name'] in added]
    purpose = [column for column in definition['columns'] if column['name']=='purpose']
    require([column['name'] for column in columns]==list(added) and len(purpose)==1,
            'PUBLIC_WECOM_RECOVERY_DEFINITION_INVALID')
    expected = [['MODIFY','COLUMN']+tokens(purpose[0]['definition'])]
    expected += [['ADD','COLUMN']+tokens(column['definition'])+['AFTER','`'+anchor+'`']
                 for column,anchor in zip(columns,anchors)]
    def normalize(values):
        return [identifier(value) if value.startswith('`') else value for value in values]
    require([normalize(part) for part in split_sql_parts(statements[0][3:])] ==
            [normalize(part) for part in expected], 'PUBLIC_WECOM_RECOVERY_DEFINITION_INVALID')
    old_purpose = "purpose VARBINARY(16) NOT NULL COMMENT '稳定用途代码LOGIN表示扫码登录'"
    original = migration_statements(sources[original_source])
    original_purpose = tokens(old_purpose)
    require(len(original)==1 and original[0][:3]==['CREATE','TABLE','wecom_login_attempt']
            and sum(original[0][index:index+len(original_purpose)] == original_purpose
                    for index in range(len(original[0]))) == 1,
            'PUBLIC_WECOM_RECOVERY_ORIGINAL_INVALID')
    if '1.30.0' not in pending_versions:
        return definition
    return {**definition,'columns':[{**column,'definition':old_purpose} if column['name']=='purpose' else column
             for column in definition['columns'] if column['name'] not in added]}


def wecom_recovery_source_definition(definition, sources, before):
    source = 'sql/migrations/tenant-directory/V1_31_0__wecom_recovery_source_user.sql'
    columns = definition['columns']
    fields = [column for column in columns if column['name'] == 'source_wx_user_id']
    require(len(fields) == 1 and definition['definition_updates'] == [
        {'path': source, 'sha256': hashlib.sha256(sources[source]).hexdigest().upper()}
    ], 'PUBLIC_WECOM_RECOVERY_PROOF_SOURCE_INVALID')
    expected = ['ALTER', 'TABLE', definition['name'], 'ADD', 'COLUMN'] + tokens(fields[0]['definition']) + ['AFTER', 'source_employee_id']
    require(migration_statements(sources[source]) == [expected], 'PUBLIC_WECOM_RECOVERY_PROOF_SOURCE_INVALID')
    if before:
        return {**definition, 'columns': [column for column in columns if column['name'] != 'source_wx_user_id']}
    return definition


def cross_authorization_update_definition(definition, sources, pending_versions):
    source = 'sql/migrations/tenant-directory/V1_27_0__cross_authorization_revision.sql'
    adoption = 'sql/migrations/tenant-directory/V1_32_0__cross_authorization_legacy_source.sql'
    name = definition['name']
    added = {'cross_tenant_authorization':('permission_semantics_version','revision','request_key',
                'request_key_bytes','request_command','request_command_sha256'),
             'cross_tenant_assignment':('state','revision','assigned_permissions','permission_semantics_version')}[name]
    require(source in sources, 'PUBLIC_CROSS_SOURCE_MISMATCH')
    paths = [source, adoption] if adoption in sources else [source]
    require(definition.get('definition_updates') == [
            {'path':path,'sha256':hashlib.sha256(sources[path]).hexdigest().upper()} for path in paths],
            'PUBLIC_CROSS_SOURCE_MISMATCH')
    def normalize(values):
        return [identifier(value) if value.startswith('`') else value for value in values]
    original_definition = definition
    if adoption in sources:
        adoption_columns = ('adopted_permissions','legacy_source') if name == 'cross_tenant_authorization' else ('legacy_source',)
        columns = definition['columns'][-len(adoption_columns):]
        require([column['name'] for column in columns] == list(adoption_columns), 'PUBLIC_CROSS_SOURCE_INVALID')
        ddl = migration_statements(sources[adoption])
        require(len(ddl)==2 and all(row[:2]==['ALTER','TABLE'] for row in ddl)
                and [identifier(row[2]) for row in ddl]==['cross_tenant_authorization','cross_tenant_assignment'],
                'PUBLIC_CROSS_SOURCE_INVALID')
        parts = split_sql_parts(ddl[0 if name == 'cross_tenant_authorization' else 1][3:])
        expected = [['ADD','COLUMN']+tokens(column['definition']) for column in columns]
        require([normalize(part) for part in parts]==[normalize(part) for part in expected], 'PUBLIC_CROSS_DEFINITION_INVALID')
        definition = {**definition,'columns':definition['columns'][:-len(adoption_columns)]}
    statements = migration_statements(sources[source])
    require(len(statements)==3 and [row[:2] for row in statements] ==
            [['ALTER','TABLE'],['ALTER','TABLE'],['CREATE','TABLE']]
            and [identifier(row[2]) for row in statements] ==
                ['cross_tenant_authorization','cross_tenant_assignment','cross_tenant_assignment_revision'],
            'PUBLIC_CROSS_SOURCE_INVALID')
    columns = definition['columns'][-len(added):]
    require([column['name'] for column in columns] == list(added), 'PUBLIC_CROSS_DEFINITION_INVALID')
    expected = [['ADD','COLUMN']+tokens(column['definition']) for column in columns]
    if name == 'cross_tenant_assignment':
        permissions = [column for column in definition['columns'] if column['name'] == 'permissions']
        require(len(permissions) == 1 and tokens(permissions[0]['definition']) == tokens(
                "permissions JSON NULL COMMENT '该接收企业用户的原分配稳定字符串数组，须为有效授权权限的子集'"),
                'PUBLIC_CROSS_DEFINITION_INVALID')
        expected.insert(0, ['MODIFY','COLUMN'] + tokens(permissions[0]['definition']))
    if name == 'cross_tenant_authorization':
        keys = definition['keys']
        require(len(keys)==4 and [tokens(keys[1])[2],tokens(keys[2])[1],tokens(keys[3])[1]] ==
                ['uk_cross_auth_request','idx_source_pair','idx_target_state'], 'PUBLIC_CROSS_DEFINITION_INVALID')
        expected += [['DROP','INDEX','uk_tenant_pair'],['DROP','INDEX','idx_target_status']]
        expected += [['ADD']+tokens(key.rstrip(',')) for key in keys[1:]]
    parts = split_sql_parts(statements[0 if name == 'cross_tenant_authorization' else 1][3:])
    require([normalize(part) for part in parts] == [normalize(part) for part in expected], 'PUBLIC_CROSS_DEFINITION_INVALID')
    if '1.27.0' not in pending_versions:
        return definition if '1.32.0' in pending_versions else original_definition
    old_keys = (['PRIMARY KEY (id),','UNIQUE KEY uk_tenant_pair (source_tenant_id, target_tenant_id),',
                 'KEY idx_target_status (target_tenant_id, status, id)']
                if name == 'cross_tenant_authorization' else definition['keys'])
    old_columns = definition['columns'][:-len(added)]
    if name == 'cross_tenant_assignment':
        old_definition = "permissions JSON NOT NULL COMMENT '该接收企业用户的原分配稳定字符串数组，须为有效授权权限的子集'"
        base = migration_statements(sources[definition['definition_file']])
        creates = [row for row in base if row[:2] == ['CREATE','TABLE'] and identifier(row[2]) == name]
        require(len(creates)==1 and creates[0][3]=='(', 'PUBLIC_CROSS_SOURCE_INVALID')
        depth, end = 1, 4
        while end < len(creates[0]) and depth:
            depth += (creates[0][end] == '(') - (creates[0][end] == ')')
            end += 1
        require(depth == 0 and tokens(old_definition) in split_sql_parts(creates[0][4:end-1]),
                'PUBLIC_CROSS_SOURCE_INVALID')
        old_columns = [{**column,'definition':old_definition} if column['name']=='permissions' else column
                       for column in old_columns]
    return {**definition,'columns':old_columns,'keys':old_keys}

def shared_auxiliary_preset_definition(definition, sources, pending_versions, force_before=False):
    source = 'sql/migrations/tenant-directory/V1_36_0__shared_auxiliary_preset_records.sql'
    if source not in sources:
        return definition
    payload = sources[source]
    statements = migration_statements(payload)
    require(definition.get('definition_updates') == [{'path': source, 'sha256': hashlib.sha256(payload).hexdigest().upper()}]
            and len(statements) == 1
            and statements[0][:3] == ['ALTER', 'TABLE', 'system_auxiliary_type_preset_version'],
            'PUBLIC_AUXILIARY_PRESET_UPDATE_INVALID')
    columns = definition['columns']
    require([column['name'] for column in columns] == ['version_no', 'defaults_json', 'created_at_utc',
            'record_type', 'template_id', 'template_code', 'version_code', 'revision', 'enabled']
            and definition['keys'] == ['PRIMARY KEY (record_type, template_id, version_no)',
                'UNIQUE KEY uk_auxiliary_preset_record_code (record_type, template_code, version_no)'],
            'PUBLIC_AUXILIARY_PRESET_UPDATE_INVALID')
    clauses = ([['ADD', 'COLUMN'] + tokens(column['definition']) for column in columns[3:]]
               + [['MODIFY', 'COLUMN'] + tokens(column['definition']) for column in columns[:3]]
               + [['DROP', 'PRIMARY', 'KEY']] + [['ADD'] + tokens(key) for key in definition['keys']]
               + [tokens("COMMENT='辅助核算平台默认配置及规则模板'")])
    require(split_sql_parts(statements[0][3:]) == clauses, 'PUBLIC_AUXILIARY_PRESET_UPDATE_INVALID')
    if force_before or '1.36.0' in pending_versions:
        # 1.34 的 CREATE 和升级前的库都使用原列定义；1.36 重写了这三列的注释及主键。
        original_columns = [
            {**columns[0], 'definition': "version_no BIGINT NOT NULL COMMENT '新建企业辅助类型默认配置的版本号'"},
            {**columns[1], 'definition': "defaults_json JSON NOT NULL COMMENT '本版本全部十种辅助类型编码及其默认启停布尔值'"},
            {**columns[2], 'definition': "created_at_utc DATETIME(6) NOT NULL COMMENT '本版本创建时间（UTC）'"},
        ]
        return {**definition, 'columns': original_columns, 'keys': ['PRIMARY KEY (version_no)']}
    return definition


def validate_public_schema(definitions, sources, observed, pending_versions):
    require(all(type(observed[field]) is list for field in ('tables','columns','indexes','foreign_keys','triggers')),
            'PUBLIC_METADATA_FORMAT_INVALID')
    require(observed['database'] == 'finance_test' and observed['server_version'] == '8.0.12'
            and type(observed['port']) is int and observed['port'] == 3306, 'PUBLIC_SCHEMA_DATABASE_MISMATCH')
    require(type(observed['select_visibility']) is int and observed['select_visibility'] == 1, 'PUBLIC_SELECT_VISIBILITY_UNPROVEN')
    require(type(observed['trigger_visibility']) is int and observed['trigger_visibility'] == 1, 'PUBLIC_TRIGGER_VISIBILITY_UNPROVEN')
    require(not observed['foreign_keys'], 'PUBLIC_FOREIGN_KEY_UNEXPECTED')
    require(not observed['triggers'], 'PUBLIC_TRIGGER_UNEXPECTED')
    names = {definition['name'] for definition in definitions}
    require(len(names) == len(definitions) and names, 'PUBLIC_DEFINITION_SET_INVALID')
    options = table_options(sources)
    require(set(options) == names, 'PUBLIC_DEFINITION_SOURCE_MISMATCH')
    tables = {row['name']: row for row in observed['tables']}
    require(len(tables) == len(observed['tables']) and tables.keys() <= names, 'PUBLIC_TABLE_METADATA_INVALID')
    wecom_source = 'sql/migrations/tenant-directory/V1_14_0__wecom_login_attempt.sql'
    if wecom_source in sources:
        producer['require_wecom_login_attempt_source'](sources[wecom_source])
        require(not ('1.14.0' in pending_versions and 'wecom_login_attempt' in tables), 'PUBLIC_UNAPPLIED_OBJECT_EXISTS')
    new_tables = {'identity_qualification_anchor': '1.15.0', 'identity_qualification_target': '1.15.0',
                  'wecom_login_session': '1.16.0', 'platform_audit_identity_guard': '1.17.0',
                  'platform_business_audit_event': '1.18.0',
                  'platform_audit_archive_batch': '1.19.0',
                  'platform_audit_archive_object': '1.19.0', 'platform_audit_archive_index': '1.19.0',
                  'platform_audit_archive_pin': '1.19.0',
                  'identity_password_session':'1.21.0','public_login_challenge':'1.22.0',
                  'platform_identity_notice_event_intent':'1.23.0','platform_identity_notice_recipient_receipt':'1.23.0',
                  'platform_identity_notice_channel_task':'1.23.0','platform_identity_notice_delivery_attempt':'1.23.0',
                  'identity_password_history':'1.24.0','global_login_identity_coverage':'1.26.0',
                  'cross_tenant_assignment_revision':'1.27.0','platform_identity_notice_channel_preference':'1.28.0',
                  'identity_password_recovery_request':'1.29.0','identity_password_recovery_verification':'1.29.0',
                  'system_auxiliary_type_preset_version':'1.34.0','platform_system_print_template_version':'1.35.0'}
    for definition in definitions:
        if definition['name'] in new_tables:
            original = (wecom_snapshot_update_definition(definition,sources,pending_versions,True)
                        if definition['name']=='wecom_login_session' and
                            'sql/migrations/tenant-directory/V1_25_0__wecom_session_source_snapshot.sql' in sources
                        else definition)
            if definition['name'] == 'identity_password_recovery_verification' and 'sql/migrations/tenant-directory/V1_31_0__wecom_recovery_source_user.sql' in sources:
                original = wecom_recovery_source_definition(definition, sources, True)
            if definition['name'] == 'system_auxiliary_type_preset_version':
                original = shared_auxiliary_preset_definition(definition, sources, pending_versions, force_before=True)
            require_new_table_definition(original, sources)
            require(not (new_tables[definition['name']] in pending_versions and definition['name'] in tables),
                    'PUBLIC_UNAPPLIED_OBJECT_EXISTS')
    for field in ('columns','indexes'):
        require(all(row['table'] in tables for row in observed[field]), 'PUBLIC_METADATA_ORPHAN')
    missing = []
    auto_increment_tables = []
    for definition in definitions:
        name, option = definition['name'], options[definition['name']]
        if name == 'system_auxiliary_type_preset_version':
            definition = shared_auxiliary_preset_definition(definition, sources, pending_versions)
        if name == 'platform_system_print_template':
            source = 'sql/migrations/tenant-directory/V1_35_0__platform_print_template_versions.sql'
            if source in sources:
                added = definition['columns'][-2:]
                statements = migration_statements(sources[source])
                require([column['name'] for column in added] == ['revision','current_version_id']
                        and definition.get('definition_updates') == [{'path':source,'sha256':hashlib.sha256(sources[source]).hexdigest().upper()}]
                        and len(statements) == 2 and statements[0][:3] == ['ALTER','TABLE',name]
                        and split_sql_parts(statements[0][3:]) == [['ADD','COLUMN'] + tokens(col['definition']) for col in added],
                        'PUBLIC_PRINT_VERSION_SOURCE_INVALID')
                if '1.35.0' in pending_versions:
                    definition = {**definition, 'columns':definition['columns'][:-2]}
        if name == 'tenant_creation_reservation':
            definition = creation_command_definition(definition, sources, pending_versions)
        elif name in ('wecom_login_attempt', 'platform_identity_audit'):
            definition = added_columns_definition(definition, sources, pending_versions)
        if name in ('cross_tenant_authorization','cross_tenant_assignment') and 'sql/migrations/tenant-directory/V1_27_0__cross_authorization_revision.sql' in sources:
            definition = cross_authorization_update_definition(definition,sources,pending_versions)
        if name == 'platform_identity_user' and 'sql/migrations/tenant-directory/V1_20_0__global_login_identity.sql' in sources:
            definition = identity_key_update_definition(definition,sources,pending_versions)
        if name in ('wecom_login_attempt','wecom_login_session') and 'sql/migrations/tenant-directory/V1_25_0__wecom_session_source_snapshot.sql' in sources:
            definition = wecom_snapshot_update_definition(definition,sources,pending_versions)
        if name == 'wecom_login_attempt' and 'sql/migrations/tenant-directory/V1_30_0__wecom_recovery_attempt.sql' in sources:
            definition = wecom_recovery_update_definition(definition,sources,pending_versions)
        if name == 'identity_password_recovery_verification' and 'sql/migrations/tenant-directory/V1_31_0__wecom_recovery_source_user.sql' in sources:
            definition = wecom_recovery_source_definition(definition, sources, '1.31.0' in pending_versions)
        if name not in tables:
            match = re.search(r'/V1_([0-9]+)_0__', definition['definition_file'])
            require(match and f'1.{int(match[1])}.0' in pending_versions, 'PUBLIC_APPLIED_OBJECT_MISSING')
            missing.append(name)
            continue
        actual = tables[name]
        if name == 'tenant' and '1.2.0' in pending_versions:
            definition = tenant_start_definition(definition, sources)
        expected_collation = option.get('COLLATE') or observed['collation_defaults'][option['CHARSET']]
        require(actual['table_type'] == 'BASE TABLE' and actual['engine'].lower() == 'innodb'
                and actual['collation'] == expected_collation
                and actual['row_format'].lower() == option.get('ROW_FORMAT', observed['default_row_format']).lower(),
                'PUBLIC_TABLE_SHAPE_MISMATCH')
        columns, inline = [], []
        for ordinal, column in enumerate(definition['columns'], 1):
            shape, primary = expected_column(column, option, observed['collation_defaults'], ordinal, name)
            columns.append(shape)
            if primary:
                inline.append((column['name'], None, 'A'))
        keys = [expected_key(key) for key in definition['keys']]
        if inline:
            keys.append((True,0,tuple(inline),'BTREE','YES'))
        primary_columns = {column[0] for primary, _, group, _, _ in keys if primary for column in group}
        for column in columns:
            if column['name'] in primary_columns:
                column['nullable'] = False
        actual_columns = sorted((actual_column(row) for row in observed['columns'] if row['table'] == name), key=lambda row: row['ordinal'])
        require(columns == actual_columns, 'PUBLIC_COLUMN_SHAPE_MISMATCH')
        auto_count = sum(column['auto'] for column in actual_columns)
        require(auto_count <= 1, 'PUBLIC_COLUMN_SHAPE_MISMATCH')
        if auto_count:
            auto_increment_tables.append(name)
        groups = defaultdict(list)
        for row in observed['indexes']:
            if row['table'] == name:
                require(type(row['sequence']) is int and row['sequence'] > 0
                        and type(row['non_unique']) is int and row['non_unique'] in (0,1)
                        and (row['prefix'] is None or type(row['prefix']) is int and row['prefix'] > 0),
                        'PUBLIC_INDEX_METADATA_INVALID')
                groups[row['name']].append(row)
        actual_keys = []
        for key_name, rows in groups.items():
            rows.sort(key=lambda row: row['sequence'])
            require([row['sequence'] for row in rows] == list(range(1,len(rows) + 1))
                    and len({(row['non_unique'],row['index_type'],row['visible']) for row in rows}) == 1,
                    'PUBLIC_INDEX_METADATA_INVALID')
            actual_keys.append((key_name == 'PRIMARY',rows[0]['non_unique'],tuple((row['column'],row['prefix'],row['collation']) for row in rows),rows[0]['index_type'],rows[0]['visible']))
        require(Counter(keys) == Counter(actual_keys), 'PUBLIC_INDEX_SHAPE_MISMATCH')
    return {'existing': sorted(tables), 'missing': sorted(missing), 'auto_increment_tables': sorted(auto_increment_tables)}


def public_watermarks(observed, shape, error_code):
    """只消费全量列形状已验证的声明；保留原始表级统计供追溯。"""
    declared = set(shape['auto_increment_tables'])
    watermarks = {}
    for table in observed['tables']:
        value = table['auto_increment']
        require(value is None or type(value) is int and 0 < value < 2**64, error_code)
        require(table['name'] not in declared or value is not None, error_code)
        watermarks[table['name']] = value if table['name'] in declared else None
    return watermarks
