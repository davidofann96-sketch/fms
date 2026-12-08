. (Join-Path $PSScriptRoot 'test-mysql-readonly.ps1')

# 使用当前宿主原生 JSON 解析器保留字符串和顶层数组；不放宽调用方的结构核验。
function ConvertFrom-PublicInstallJson {
    [CmdletBinding()]
    param([Parameter(Mandatory=$true,ValueFromPipeline=$true)][AllowEmptyString()][string]$InputObject)
    process {
        if ((Get-Command ConvertFrom-Json -CommandType Cmdlet).Parameters.ContainsKey('DateKind')) {
            $value=ConvertFrom-Json -InputObject $InputObject -NoEnumerate -DateKind String -ErrorAction Stop
        } elseif ($PSVersionTable.PSEdition -ceq 'Desktop') {
            # Windows PowerShell 5.1 原生解析已保留顶层数组，直接接收以免再包一层。
            $value=ConvertFrom-Json -InputObject $InputObject -ErrorAction Stop
        } else { throw 'PUBLIC_INSTALL_JSON_PARSER_UNSUPPORTED' }
        return ,$value
    }
}

function Get-TestPublicInstallMetadata {
    param(
        [Parameter(Mandatory = $true)][string[]]$PublicNames,
        [scriptblock]$ReadAdministrativeRows = $null
    )
    $expectedAccount = 'fms_test_app'
    $readRows = { param($Sql) Invoke-TestMysqlRows -Sql $Sql }
    if ($null -ne $ReadAdministrativeRows) {
        $expectedAccount = 'root'
        $readRows = $ReadAdministrativeRows
    }
    $names = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($name in $PublicNames) {
        if ($name -cnotmatch '^[a-z][a-z0-9_]{0,63}$' -or -not $names.Add($name)) {
            throw 'PUBLIC_INSTALL_OBJECT_NAMES_INVALID'
        }
    }
    if ($names.Count -notin @(21,22,26,27,31,39,40,41,43,44,45) -or
        ($names.Contains('system_auxiliary_type_preset_version') -ne ($names.Count -ge 44)) -or
        ($names.Contains('platform_system_print_template_version') -ne ($names.Count -eq 45))) { throw 'PUBLIC_INSTALL_OBJECT_SET_INVALID' }
    $selected = (@($PublicNames | Sort-Object -CaseSensitive | ForEach-Object { "'$_'" }) -join ',')
    $grantee = "CONCAT(QUOTE(SUBSTRING_INDEX(CURRENT_USER(),'@',1)),'@',QUOTE(SUBSTRING_INDEX(CURRENT_USER(),'@',-1)))"
    $selectVisibility = "EXISTS(SELECT 1 FROM information_schema.user_privileges WHERE BINARY GRANTEE=BINARY $grantee AND PRIVILEGE_TYPE='SELECT') OR EXISTS(SELECT 1 FROM information_schema.schema_privileges WHERE BINARY GRANTEE=BINARY $grantee AND TABLE_SCHEMA='finance_test' AND PRIVILEGE_TYPE='SELECT')"
    $triggerVisibility = "EXISTS(SELECT 1 FROM information_schema.user_privileges WHERE BINARY GRANTEE=BINARY $grantee AND PRIVILEGE_TYPE='TRIGGER') OR EXISTS(SELECT 1 FROM information_schema.schema_privileges WHERE BINARY GRANTEE=BINARY $grantee AND TABLE_SCHEMA='finance_test' AND PRIVILEGE_TYPE='TRIGGER')"
    # 1.36 默认值只投影经固定表列核对的常量。MySQL 8.0.12 的 VARBINARY 默认值以 0x 加大写十六进制呈现，按完整字节核对。
    $safeDefault = @"
CASE WHEN column_default IS NULL THEN NULL
     WHEN BINARY column_default='1' AND ((table_name='platform_identity_user' AND column_name='login_lock_revision') OR (table_name='platform_system_print_template' AND column_name='revision')) THEN '1'
     WHEN BINARY table_name='system_auxiliary_type_preset_version' AND BINARY column_name='record_type' AND BINARY column_default='AUX_TYPE_DEFAULT' THEN 'AUX_TYPE_DEFAULT'
     WHEN BINARY table_name='system_auxiliary_type_preset_version' AND BINARY column_name='template_id' AND BINARY column_default='0' THEN '0'
     WHEN BINARY table_name='system_auxiliary_type_preset_version' AND BINARY column_name='template_code' AND BINARY data_type='varbinary' AND BINARY column_default=CONCAT('0x',HEX('AUXILIARY_TYPES')) THEN 'AUXILIARY_TYPES'
     WHEN UPPER(column_default) IN ('CURRENT_TIMESTAMP','CURRENT_TIMESTAMP()','CURRENT_TIMESTAMP(0)','CURRENT_TIMESTAMP(1)','CURRENT_TIMESTAMP(2)','CURRENT_TIMESTAMP(3)','CURRENT_TIMESTAMP(4)','CURRENT_TIMESTAMP(5)','CURRENT_TIMESTAMP(6)') THEN UPPER(column_default)
     ELSE '[UNRECOGNIZED_DEFAULT]' END
"@
    $safeGeneration = "CASE WHEN COALESCE(generation_expression,'')='' THEN '' WHEN REPLACE(REPLACE(REPLACE(REPLACE(UPPER(generation_expression),CHAR(96),''),' ',''),'(',''),')','')='CASEWHENDELETED=0THENLOGIN_USERNAMEELSENULLEND' THEN 'CASE WHEN deleted=0 THEN login_username ELSE NULL END' WHEN REPLACE(REPLACE(REPLACE(REPLACE(UPPER(generation_expression),CHAR(96),''),' ',''),'(',''),')','') IN ('CASTREQUEST_KEYASBINARY','CASTREQUEST_KEYASCHARCHARSETBINARY') THEN 'CAST(request_key AS BINARY)' ELSE '[UNRECOGNIZED_GENERATION_EXPRESSION]' END"
    $safeType = "CASE WHEN LOWER(column_type) REGEXP '^(bigint|int|tinyint)([(][0-9]+[)])?( unsigned)?$|^(varchar|char|binary|varbinary)[(][0-9]+[)]$|^datetime([(][0-6][)])?$|^(json|longtext|longblob|text)$' THEN column_type ELSE '[UNRECOGNIZED_COLUMN_TYPE]' END"
    $sql = @"
SELECT JSON_OBJECT(
 'database',DATABASE(),'principal',SUBSTRING_INDEX(CURRENT_USER(),'@',1),'server_version',SUBSTRING_INDEX(VERSION(),'-',1),'port',@@port,
 'select_visibility',IF(($selectVisibility),1,0),'trigger_visibility',IF(($triggerVisibility),1,0),
 'history_exists',(SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='finance_test' AND table_name='flyway_schema_history' AND table_type='BASE TABLE'),
 'collation_defaults',(SELECT JSON_OBJECTAGG(character_set_name,collation_name) FROM information_schema.collations WHERE is_default='Yes' AND character_set_name IN ('ascii','utf8mb4')),
 'default_row_format',@@innodb_default_row_format,
 'tables',COALESCE((SELECT JSON_ARRAYAGG(JSON_OBJECT('name',table_name,'engine',engine,'table_type',table_type,'collation',table_collation,'row_format',row_format,'auto_increment',auto_increment)) FROM information_schema.tables WHERE table_schema='finance_test' AND table_name IN ($selected)),JSON_ARRAY()),
 'columns',COALESCE((SELECT JSON_ARRAYAGG(JSON_OBJECT('table',table_name,'name',column_name,'ordinal',ordinal_position,'column_type',$safeType,'nullable',is_nullable,'default_is_null',IF(column_default IS NULL,1,0),'default_value',$safeDefault,'extra',extra,'character_set',character_set_name,'collation',collation_name,'generation_expression',$safeGeneration,'datetime_precision',datetime_precision)) FROM information_schema.columns WHERE table_schema='finance_test' AND table_name IN ($selected)),JSON_ARRAY()),
 'indexes',COALESCE((SELECT JSON_ARRAYAGG(JSON_OBJECT('table',table_name,'name',index_name,'non_unique',non_unique,'sequence',seq_in_index,'column',column_name,'prefix',sub_part,'collation',collation,'index_type',index_type,'visible',is_visible)) FROM information_schema.statistics WHERE table_schema='finance_test' AND table_name IN ($selected)),JSON_ARRAY()),
 'foreign_keys',COALESCE((SELECT JSON_ARRAYAGG(JSON_OBJECT('table',table_name,'name',constraint_name,'column',column_name,'sequence',ordinal_position,'referenced_schema',referenced_table_schema,'referenced_table',referenced_table_name,'referenced_column',referenced_column_name)) FROM information_schema.key_column_usage WHERE ((table_schema='finance_test' AND table_name IN ($selected)) OR (referenced_table_schema='finance_test' AND referenced_table_name IN ($selected))) AND referenced_table_name IS NOT NULL),JSON_ARRAY()),
 'triggers',COALESCE((SELECT JSON_ARRAYAGG(JSON_OBJECT('table',event_object_table,'name',trigger_name,'event',event_manipulation,'timing',action_timing)) FROM information_schema.triggers WHERE trigger_schema='finance_test' AND event_object_table IN ($selected)),JSON_ARRAY())
)
"@
    for($metadataAttempt=0;$metadataAttempt -lt 2;$metadataAttempt++) {
        $rows = @(& $readRows $sql)
        if ($rows.Count -ne 1) { throw 'PUBLIC_INSTALL_METADATA_RESULT_INVALID' }
        try { $observed = ConvertFrom-PublicInstallJson -InputObject $rows[0] }
        catch { throw 'PUBLIC_INSTALL_METADATA_RESULT_INVALID' }
        if ($observed.database -cne 'finance_test' -or $observed.principal -cne $expectedAccount -or $observed.server_version -cne '8.0.12' -or
            ($observed.port -isnot [int] -and $observed.port -isnot [long]) -or $observed.port -ne 3306) {
            throw 'PUBLIC_INSTALL_DATABASE_IDENTITY_MISMATCH'
        }
        foreach ($field in @('tables','columns','indexes','foreign_keys','triggers','select_visibility','trigger_visibility','history_exists')) {
            if ($null -eq $observed.PSObject.Properties[$field] -or $null -eq $observed.$field) {
                throw 'PUBLIC_INSTALL_METADATA_FIELD_MISSING'
            }
        }
        if (($observed.history_exists -isnot [int] -and $observed.history_exists -isnot [long]) -or
            $observed.history_exists -notin @(0,1)) { throw 'PUBLIC_INSTALL_HISTORY_TABLE_INVALID' }
        foreach ($field in @('tables','columns','indexes','foreign_keys','triggers')) {
            if ($observed.$field -isnot [Array]) { throw 'PUBLIC_INSTALL_METADATA_FORMAT_INVALID' }
        }
        foreach ($field in @('select_visibility','trigger_visibility')) {
            if (($observed.$field -isnot [int] -and $observed.$field -isnot [long]) -or $observed.$field -notin @(0,1)) {
                throw 'PUBLIC_INSTALL_METADATA_FORMAT_INVALID'
            }
        }
        $uninitialized=[Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        foreach($table in $observed.tables) {
            $hasAuto=@($observed.columns | Where-Object { $_.table -ceq $table.name -and $_.extra -is [string] -and $_.extra -match '(^|\s)auto_increment(\s|$)' }).Count -gt 0
            if (-not $hasAuto -or $null -ne $table.auto_increment) { continue }
            if ($table.name -isnot [string] -or -not $names.Contains($table.name)) { throw 'PUBLIC_INSTALL_METADATA_OBJECT_INVALID' }
            if ($null -eq $table.PSObject.Properties['auto_increment']) { throw 'PUBLIC_INSTALL_METADATA_FIELD_MISSING' }
            if ($table.table_type -cne 'BASE TABLE' -or $table.engine -cne 'InnoDB') { throw 'PUBLIC_INSTALL_METADATA_FORMAT_INVALID' }
            [void]$uninitialized.Add($table.name)
        }
        if ($uninitialized.Count -eq 0) { break }
        if ($observed.select_visibility -ne 1) { throw 'PUBLIC_INSTALL_METADATA_WATERMARK_UNAVAILABLE' }
        if ($metadataAttempt -eq 1) { throw 'PUBLIC_INSTALL_METADATA_WATERMARK_UNAVAILABLE' }
        # 只读打开声明自增但水位未知的表，再取真实水位；不默认成1或读取业务列。
        foreach($tableName in @($uninitialized | Sort-Object -CaseSensitive)) {
            $openSql='SELECT JSON_OBJECT(''public_table_opened'',IF(EXISTS(SELECT 1 FROM `finance_test`.`{0}` LIMIT 1),1,0))' -f $tableName
            $openedRows=@(& $readRows $openSql)
            if ($openedRows.Count -ne 1) { throw 'PUBLIC_INSTALL_METADATA_OPEN_RESULT_INVALID' }
            try { $opened=ConvertFrom-PublicInstallJson -InputObject $openedRows[0] }
            catch { throw 'PUBLIC_INSTALL_METADATA_OPEN_RESULT_INVALID' }
            if ($opened -isnot [pscustomobject] -or @($opened.PSObject.Properties.Name).Count -ne 1 -or
                @($opened.PSObject.Properties.Name)[0] -cne 'public_table_opened' -or
                ($opened.public_table_opened -isnot [int] -and $opened.public_table_opened -isnot [long]) -or
                $opened.public_table_opened -notin @(0,1)) { throw 'PUBLIC_INSTALL_METADATA_OPEN_RESULT_INVALID' }
        }
    }
    $history = @()
    if ($observed.history_exists -eq 1) {
        $rows = @(& $readRows "SELECT JSON_OBJECT('history',COALESCE(JSON_ARRAYAGG(JSON_OBJECT('installed_rank',installed_rank,'version',version,'type',type,'success',success,'checksum',checksum,'script',script)),JSON_ARRAY())) FROM flyway_schema_history")
        if ($rows.Count -ne 1) { throw 'PUBLIC_INSTALL_HISTORY_RESULT_INVALID' }
        try { $historyResult = ConvertFrom-PublicInstallJson -InputObject $rows[0] }
        catch { throw 'PUBLIC_INSTALL_HISTORY_RESULT_INVALID' }
        if ($historyResult -isnot [pscustomobject] -or $historyResult.history -isnot [Array]) {
            throw 'PUBLIC_INSTALL_HISTORY_RESULT_INVALID'
        }
        # 独立复制字段值，避免5.1将数组的PowerShell扩展属性序列化为对象。
        $history = [object[]]::new($historyResult.history.Length)
        $historyResult.history.CopyTo($history, 0)
    }
    $observed | Add-Member -NotePropertyName history -NotePropertyValue $history
    return ConvertTo-Json -InputObject $observed -Depth 30 -Compress
}
