param(
    [ValidateSet('Create', 'Verify', 'VerifyAuditBackup', 'Guard', 'KeepGuard', 'Compare', 'Restore', 'ReadPublicMetadata', 'ReadPublicPlanMetadata', 'ReadFieldBaselineKeep')][string]$Phase = 'Create',
    [string]$ReceiptPath = '',
    [string]$PlanPath = '',
    [string]$ConfirmedPlanSha256 = '',
    [switch]$ConfirmedQuietWindow,
    [switch]$AllowIdleEmptyEventScheduler,
    [string]$CatalogSha256 = '',
    [long]$PublicGuardConnectionId = 0,
    [string]$PublicGuardServerUuid = '',
    [string]$PublicWindowId = ''
)

$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Split-Path -Parent $PSScriptRoot))
if ($root -ne 'F:\finance-system-1.0') { throw 'Unexpected test backup workspace.' }
. (Join-Path $PSScriptRoot 'test-db-credential-store.ps1')
. (Join-Path $PSScriptRoot 'public-install-inspection.ps1')
$mysql = 'F:\deve_env\phpstudy_pro\Extensions\MySQL8.0.12\bin\mysql.exe'
$dump = 'F:\deve_env\phpstudy_pro\Extensions\MySQL8.0.12\bin\mysqldump.exe'
$backupRoot = [Environment]::GetFolderPath('UserProfile')

function Assert-PrivateBackupDirectory {
    param([Parameter(Mandatory = $true)][string]$Directory)
    if (-not (Test-Path -LiteralPath $Directory -PathType Container)) { throw 'Private backup directory is unavailable.' }
    $item = Get-Item -LiteralPath $Directory -Force -ErrorAction Stop
    if (-not $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -or $null -eq $item.Parent) {
        throw 'Private backup directory path is invalid.'
    }
    Assert-TestPrivateDirectoryParent -Directory $item.Parent.FullName
    $acl = Get-Acl -LiteralPath $Directory
    $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    $rules = @($acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]))
    if (-not $acl.AreAccessRulesProtected -or $acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -cne $sid `
        -or $rules.Count -ne 2 -or @($rules | Where-Object {
            $_.IdentityReference.Value -notin @($sid, 'S-1-5-18') -or $_.AccessControlType -ne 'Allow' `
                -or $_.FileSystemRights -ne 'FullControl' -or $_.IsInherited
        }).Count -ne 0 -or @($rules | Select-Object -ExpandProperty IdentityReference -Unique).Count -ne 2) {
        throw 'Private backup directory permissions are invalid.'
    }
}

function Set-BackupClientIsolation {
    param([Parameter(Mandatory = $true)][Diagnostics.ProcessStartInfo]$Start)
    Assert-PrivateBackupDirectory -Directory $clientIsolationDirectory
    $loginFile = Join-Path $clientIsolationDirectory ('unused-login-' + [Guid]::NewGuid().ToString('N') + '.cnf')
    if (Test-Path -LiteralPath $loginFile) { throw 'Isolated login path already exists.' }
    $Start.Arguments = '--no-defaults ' + $Start.Arguments
    $Start.EnvironmentVariables['MYSQL_TEST_LOGIN_FILE'] = $loginFile
}

function Assert-InnoDbSource {
    $count = @(Invoke-AdminRead -Sql "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='finance_test' AND table_type='BASE TABLE' AND (engine IS NULL OR engine<>'InnoDB')")
    if ($count.Count -ne 1 -or $count[0] -cne '0') { throw 'Non-InnoDB tables or an incomplete engine inspection prevent backup.' }
}

function Assert-BackupMetadataVisibility {
    $result = @(Invoke-AdminRead -Sql "SELECT CONCAT(IF(BINARY SUBSTRING_INDEX(VERSION(),'-',1)=BINARY '8.0.12',1,0),':',COUNT(DISTINCT PRIVILEGE_TYPE)) FROM information_schema.user_privileges WHERE BINARY GRANTEE=BINARY CONCAT(QUOTE(SUBSTRING_INDEX(CURRENT_USER(),'@',1)),'@',QUOTE(SUBSTRING_INDEX(CURRENT_USER(),'@',-1))) AND BINARY PRIVILEGE_TYPE IN ('PROCESS','EVENT','SELECT','TRIGGER','SHOW VIEW')")
    if ($result.Count -ne 1 -or $result[0] -cne '1:5') { throw 'Server version or complete metadata visibility could not be verified.' }
}

function Assert-PublicBackupGuard {
    if ($PublicGuardConnectionId -le 0 -or $PublicGuardServerUuid -cnotmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$') { throw 'PUBLIC_GUARD_ARGUMENTS_INVALID' }
    $sql="SELECT JSON_OBJECT('owner',IS_USED_LOCK('fms_public_install_finance_test'),'server_uuid',@@server_uuid,'guard_count',(SELECT COUNT(*) FROM information_schema.processlist WHERE ID=$PublicGuardConnectionId AND BINARY USER=BINARY 'root' AND BINARY DB=BINARY 'finance_test' AND BINARY COMMAND=BINARY 'Sleep'))"
    $rows=@(Invoke-AdminRead -Sql $sql)
    if ($rows.Count -ne 1) { throw 'PUBLIC_GUARD_VISIBILITY_UNPROVEN' }
    try { $guard=$rows[0] | ConvertFrom-PublicInstallJson } catch { throw 'PUBLIC_GUARD_VISIBILITY_UNPROVEN' }
    if (($guard.owner -isnot [int] -and $guard.owner -isnot [long]) -or
        ($guard.guard_count -isnot [int] -and $guard.guard_count -isnot [long]) -or
        $guard.owner -ne $PublicGuardConnectionId -or $guard.guard_count -ne 1 -or $guard.server_uuid -cne $PublicGuardServerUuid) { throw 'PUBLIC_GUARD_LOST' }
}

function Get-ReceiptDigestVersion {
    param([Parameter(Mandatory=$true)]$ReceiptData,[int]$ExpectedVersion=0)
    $version=$ReceiptData.digest_schema_version
    if (($version -isnot [int] -and $version -isnot [long]) -or $version -notin @(4,5,6) -or
        ($ExpectedVersion -ne 0 -and $version -ne $ExpectedVersion)) { throw 'PUBLIC_BACKUP_DIGEST_VERSION_INVALID' }
    return [int]$version
}

function Assert-PublicBackupWindowBinding {
    param([Parameter(Mandatory=$true)]$ReceiptData,[Parameter(Mandatory=$true)][string]$PlanSha256)
    [void](Get-ReceiptDigestVersion -ReceiptData $ReceiptData -ExpectedVersion 5)
    $binding=$ReceiptData.public_window
    if ($PublicGuardConnectionId -le 0 -or $PublicWindowId -cnotmatch '^[a-f0-9]{32}$' -or
        $PublicGuardServerUuid -cnotmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$' -or $null -eq $binding -or
        ($binding.connection_id -isnot [int] -and $binding.connection_id -isnot [long]) -or
        $binding.connection_id -ne $PublicGuardConnectionId -or $binding.server_uuid -cne $PublicGuardServerUuid -or
        $binding.window_id -cne $PublicWindowId -or $binding.lock_name -cne 'fms_public_install_finance_test' -or
        $binding.plan_sha256 -cne $PlanSha256) { throw 'PUBLIC_BACKUP_WINDOW_BINDING_MISMATCH' }
}

function Assert-BackupQuietWindow {
    if (-not $ConfirmedQuietWindow) { throw 'This operation requires an explicitly confirmed quiet window.' }
    $listeners = @(Get-NetTCPConnection -State Listen -ErrorAction Stop | Where-Object { $_.LocalPort -in @(15173, 18080) })
    if ($listeners.Count) { throw 'Test services must remain stopped during the backup quiet window.' }
    Assert-BackupMetadataVisibility
    # 采样不是锁；整个窗口仍须无人为客户端、后台读写、DDL或自动重连。
    $sql = "SELECT CONCAT(COUNT(*),':',COALESCE(SUM(BINARY USER=BINARY 'event_scheduler' AND BINARY COMMAND=BINARY 'Daemon' AND BINARY STATE=BINARY 'Waiting on empty queue' AND DB IS NULL),0),':',(SELECT COUNT(*) FROM information_schema.events)) FROM information_schema.processlist WHERE ID<>CONNECTION_ID()"
    if ($PublicGuardConnectionId -gt 0) { $sql += " AND ID<>$PublicGuardConnectionId" }
    $previous = $null
    foreach ($sample in 1..2) {
        if ($PublicGuardConnectionId -gt 0) { Assert-PublicBackupGuard }
        $rows = @(Invoke-AdminRead -Sql $sql)
        if ($rows.Count -ne 1 -or $rows[0] -notmatch '^[0-9]+:[0-9]+:[0-9]+$') { throw 'An incomplete session inspection prevents backup.' }
        if ($rows[0] -cne '0:0:0' -and (-not $AllowIdleEmptyEventScheduler -or $rows[0] -cne '1:1:0')) { throw 'Other sessions or events prevent backup.' }
        if ($null -ne $previous -and $rows[0] -cne $previous) { throw 'Session inspection changed between samples.' }
        $previous = $rows[0]
        if ($PublicGuardConnectionId -gt 0) { Assert-PublicBackupGuard }
    }
}

function Invoke-AdminRead {
    param(
        [Parameter(Mandatory=$true, ParameterSetName='Query')][string]$Sql,
        [Parameter(Mandatory=$true, ParameterSetName='OpenTables')][string[]]$OpenTables
    )
    $openingTables = $PSCmdlet.ParameterSetName -ceq 'OpenTables'
    if ($openingTables) {
        $statements = foreach ($name in $OpenTables) {
            if ($name -cnotmatch '\A[A-Za-z0-9_]{1,64}\z') { throw 'Table name is invalid for metadata inspection.' }
            'SHOW CREATE TABLE `finance_test`.`' + $name + '`;'
        }
        $Sql = $statements -join "`n"
    } elseif ($Sql -notmatch '\A\s*(SELECT|CHECKSUM TABLE)\b' -or $Sql -match ';\s*\S') {
        throw 'Only a single read-only inspection is allowed.'
    }
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $mysql
    $start.Arguments = '--host=127.0.0.1 --protocol=TCP --port=3306 --user=root --database=finance_test --batch --raw --skip-column-names --init-command="SET SESSION information_schema_stats_expiry=0"'
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    Set-BackupClientIsolation -Start $start
    $secret = Get-LocalMySqlAdminSecret
    $start.EnvironmentVariables['MYSQL_PWD'] = $secret
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $start
    $clientStarted = $false
    try {
        if (-not $process.Start()) { throw 'Admin read client failed to start.' }
        $clientStarted = $true
        [void]$process.StartInfo.EnvironmentVariables.Remove('MYSQL_PWD')
        $stdout = if ($openingTables) { $process.StandardOutput.BaseStream.CopyToAsync([IO.Stream]::Null) } else { $process.StandardOutput.ReadToEndAsync() }
        $stderr = $process.StandardError.ReadToEndAsync()
        $write = $process.StandardInput.WriteAsync($Sql)
        if (-not $write.Wait(300000)) { throw 'Admin read input timed out.' }
        $process.StandardInput.Close()
        if (-not $process.WaitForExit(300000)) {
            $process.Kill()
            [void]$process.WaitForExit(5000)
            throw 'Admin read timed out.'
        }
        $rows = $stdout.GetAwaiter().GetResult()
        [void]$stderr.GetAwaiter().GetResult()
        if ($process.ExitCode -ne 0) { throw 'Admin read failed.' }
        if ($openingTables) { return }
        return @($rows -split '\r?\n' | Where-Object { $_ -ne '' })
    } finally {
        Close-TestMySqlClientProcess -Process $process -Started $clientStarted
        $secret = $null
    }
}

function Read-PublicInstallMetadata {
    param([Parameter(Mandatory = $true)][string]$ExpectedCatalogSha256, [switch]$WithPlanInventory)
    if ($ExpectedCatalogSha256 -cnotmatch '^[A-F0-9]{64}$') { throw 'PUBLIC_METADATA_CATALOG_DIGEST_INVALID' }
    $catalogPath = Join-Path $root 'sql/tenant-table-catalog.json'
    foreach ($path in @($root, (Join-Path $root 'sql'), $catalogPath)) {
        $item = Get-Item -LiteralPath $path -Force -ErrorAction Stop
        if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'PUBLIC_METADATA_CATALOG_PATH_INVALID' }
    }
    if ((Get-FileHash -LiteralPath $catalogPath -Algorithm SHA256).Hash -cne $ExpectedCatalogSha256) {
        throw 'PUBLIC_METADATA_CATALOG_DRIFT'
    }
    $catalog = Get-Content -LiteralPath $catalogPath -Raw -Encoding UTF8 | ConvertFrom-PublicInstallJson
    $names = @($catalog.tables | Where-Object ownership -CEQ 'public' | ForEach-Object { $_.name })
    $sources = @($catalog.definition_inputs | ForEach-Object path)
    if ($names.Count -eq 0 -or @($names | Sort-Object -Unique).Count -ne $names.Count -or
        @($names | Where-Object { $_ -cnotmatch '^[a-z][a-z0-9_]{0,63}$' }).Count -ne 0 -or
        (('system_auxiliary_type_preset_version' -cin $names) -ne
            ('sql/migrations/tenant-directory/V1_34_0__system_auxiliary_type_preset_version.sql' -cin $sources)) -or
        (('platform_system_print_template_version' -cin $names) -ne
            ('sql/migrations/tenant-directory/V1_35_0__platform_print_template_versions.sql' -cin $sources))) {
        throw 'PUBLIC_METADATA_CATALOG_OBJECTS_INVALID'
    }
    $script:clientIsolationDirectory = New-TestPrivateClientDirectory
    $directory = $script:clientIsolationDirectory
    $output = $null
    try {
        Assert-PrivateBackupDirectory -Directory $directory
        if ($WithPlanInventory) {
            $existing = @(Get-DatabaseTableNames)
            $keep = @($existing | Where-Object { $_ -cnotin $names -and $_ -cne 'flyway_schema_history' })
            $schemaBefore = Get-DatabaseSchemaSha256
            $keepSchema = Get-DatabaseSchemaSha256 -TableNames $keep
        }
        $output = Get-TestPublicInstallMetadata -PublicNames $names -ReadAdministrativeRows {
            param($Sql)
            Invoke-AdminRead -Sql $Sql
        }
        if ($WithPlanInventory) {
            if (-not (Test-SameTableSet -Left $existing -Right @(Get-DatabaseTableNames)) -or
                (Get-DatabaseSchemaSha256) -cne $schemaBefore) { throw 'PUBLIC_PLAN_SCHEMA_CHANGED_DURING_READ' }
            $observation = $output | ConvertFrom-PublicInstallJson
            $output = [ordered]@{
                observation = $observation
                inventory = [ordered]@{
                    database = $observation.database; server_version = $observation.server_version
                    port = $observation.port; principal = $observation.principal; tables = @($existing)
                    existing_schema_sha256 = $schemaBefore; keep_schema_sha256 = $keepSchema
                }
            } | ConvertTo-Json -Depth 100 -Compress
        }
        if ((Get-FileHash -LiteralPath $catalogPath -Algorithm SHA256).Hash -cne $ExpectedCatalogSha256) {
            throw 'PUBLIC_METADATA_CATALOG_DRIFT'
        }
    } finally {
        try { Remove-TestPrivateClientDirectory -Directory $directory }
        finally { $script:clientIsolationDirectory = $null }
    }
    return $output
}

function Get-TextDigest {
    param([string]$Value)
    $sha = [Security.Cryptography.SHA256]::Create()
    try { return [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($Value))).Replace('-', '').ToLowerInvariant() }
    finally { $sha.Dispose() }
}

function Test-SameTableSet {
    param([string[]]$Left, [string[]]$Right)
    if ($Left.Count -ne $Right.Count) { return $false }
    foreach ($name in $Left) {
        if (@($Right | Where-Object { $_ -ceq $name }).Count -ne 1) { return $false }
    }
    return $true
}

function Assert-RecoveryAllowedObjects {
    param([Parameter(Mandatory = $true)]$Payload)
    if ($null -eq $Payload.Manifest -or $null -eq $Payload.Manifest.PSObject.Properties['Tenants'] -or
        $null -eq $Payload.Catalog -or $null -eq $Payload.Catalog.PSObject.Properties['PublicNames'] -or
        $null -eq $Payload.Catalog.PSObject.Properties['EnterpriseSuffixes']) {
        throw 'Recovery Plan lacks its frozen catalog or tenant list.'
    }
    $publicNames = @($Payload.Catalog.PublicNames)
    $suffixes = @($Payload.Catalog.EnterpriseSuffixes)
    if ($publicNames.Count -eq 0 -or $suffixes.Count -eq 0) { throw 'Recovery Plan target catalog is empty.' }
    $allowed = [Collections.Generic.List[string]]::new()
    $allowedSet = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($name in $publicNames) {
        if ($name -isnot [string] -or $name -cnotmatch '^[a-z][a-z0-9_]{0,63}$' -or -not $allowedSet.Add($name)) {
            throw 'Recovery Plan public table allowlist is invalid.'
        }
        $allowed.Add($name)
    }
    $tenantCodes = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($tenant in @($Payload.Manifest.Tenants)) {
        $code = $tenant.tenantCode
        if ($code -isnot [string] -or $code -cnotmatch '^[A-Za-z0-9]{1,32}$' -or -not $tenantCodes.Add($code)) {
            throw 'Recovery Plan tenant table allowlist is invalid.'
        }
        foreach ($suffix in $suffixes) {
            if ($suffix -isnot [string] -or $suffix -cnotmatch '^[a-z][a-z0-9_]{0,63}$') { throw 'Recovery Plan table suffix is invalid.' }
            $name = $code.ToLowerInvariant() + '_' + $suffix
            if ($name.Length -gt 64 -or -not $allowedSet.Add($name)) { throw 'Recovery Plan target table name is invalid or duplicated.' }
            $allowed.Add($name)
        }
    }
    if (-not (Test-SameTableSet -Left @($Payload.Objects.Create) -Right @($allowed.ToArray()))) {
        throw 'Recovery Plan Create objects do not match the frozen catalog and tenant allowlist.'
    }
}

function Assert-PublicPlanConsumer {
    param([Parameter(Mandatory = $true)][string]$Path, [Parameter(Mandatory = $true)]$Package,
          [Parameter(Mandatory = $true)][string]$ExpectedPlanSha256, [Parameter(Mandatory = $true)][string]$ExpectedFileSha256)
    $payload = $Package.Payload
    if ($payload.SchemaVersion -isnot [long] -and $payload.SchemaVersion -isnot [int]) { throw 'PUBLIC_PLAN_FORMAT_INVALID' }
    if ($payload.SchemaVersion -ne 2 -or $payload.Kind -cne 'PublicInstall' -or
        $payload.OperationAuthorized -isnot [bool] -or $payload.OperationAuthorized) { throw 'PUBLIC_PLAN_FORMAT_INVALID' }
    $python = @(Get-Command python -CommandType Application -ErrorAction Stop)[0].Source
    $toolchain = $payload.PlanToolchain
    if ($null -eq $toolchain -or $python -ine $toolchain.PythonExecutable -or
        $toolchain.PythonSha256 -cnotmatch '^[A-F0-9]{64}$' -or
        (Get-FileHash -LiteralPath $python -Algorithm SHA256).Hash -cne $toolchain.PythonSha256) { throw 'PUBLIC_PLAN_PYTHON_DRIFT' }
    $before = (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash
    if ($before -cne $ExpectedFileSha256) { throw 'PUBLIC_PLAN_CHANGED_DURING_VERIFY' }
    $reply = @(& $python -B (Join-Path $root 'scripts/public-install-plan-verifier.py') --plan $Path --plan-sha256 $ExpectedPlanSha256 2>$null)
    if ($LASTEXITCODE -ne 0 -or $reply.Count -ne 1) { throw 'PUBLIC_PLAN_VERIFICATION_FAILED' }
    try { $verified = $reply[0] | ConvertFrom-Json -ErrorAction Stop } catch { throw 'PUBLIC_PLAN_VERIFICATION_FAILED' }
    if ($verified.kind -cne 'PublicInstall' -or $verified.planSha256 -cne $ExpectedPlanSha256 -or
        $verified.operationAuthorized -isnot [bool] -or $verified.operationAuthorized -or
        $verified.fileSha256 -cne $before -or
        (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash -cne $before -or
        (Get-FileHash -LiteralPath $python -Algorithm SHA256).Hash -cne $toolchain.PythonSha256) { throw 'PUBLIC_PLAN_CHANGED_DURING_VERIFY' }
}

function Read-RecoveryPlan {
    param([Parameter(Mandatory = $true)][string]$Path, [Parameter(Mandatory = $true)][string]$ExpectedPlanSha256)
    $location = Get-Location
    if ($location.Provider.Name -cne 'FileSystem' -or [IO.Path]::GetFullPath($location.Path).TrimEnd('\') -ine $root) {
        throw 'Recovery Plan must be read from the fixed project working directory.'
    }
    if ($ExpectedPlanSha256 -cnotmatch '^[0-9A-F]{64}$') { throw 'Recovery Plan confirmation digest is invalid.' }
    try { $full = [IO.Path]::GetFullPath($Path) } catch { throw 'Recovery Plan path is invalid.' }
    $allowed = [IO.Path]::GetFullPath((Join-Path $root 'docs-dev\tmp'))
    if (-not $full.StartsWith($allowed + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase) -or
        (Split-Path -Leaf $full) -cnotmatch '^(tenant-table-rebuild|public-install)-plan-[a-f0-9]{32}[.]json$') {
        throw 'Recovery Plan path is outside the fixed project Plan directory.'
    }
    if (-not (Test-Path -LiteralPath $full -PathType Leaf)) { throw 'Recovery Plan file is unavailable.' }
    $walk = $full
    while ($walk -and $walk.StartsWith($root, [StringComparison]::OrdinalIgnoreCase)) {
        $item = Get-Item -LiteralPath $walk -Force -ErrorAction Stop
        if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -or ($walk -cne $full -and -not $item.PSIsContainer)) {
            throw 'Recovery Plan path contains an invalid filesystem component.'
        }
        if ([string]::Equals($walk, $root, [StringComparison]::OrdinalIgnoreCase)) { break }
        $parent = Split-Path -Parent $walk
        if (-not $parent -or $parent -ceq $walk) { throw 'Recovery Plan path escaped the project root.' }
        $walk = $parent
    }
    if (-not [string]::Equals($walk, $root, [StringComparison]::OrdinalIgnoreCase)) { throw 'Recovery Plan path escaped the project root.' }
    $isPublic = (Split-Path -Leaf $full) -cmatch '^public-install-plan-'
    try {
        if ($isPublic) {
            # 规范摘要由固定Python核验；PS对象须绑定同一初读字节，避免不同JSON转义规则和文件切换。
            $raw = [IO.File]::ReadAllBytes($full)
            $sha = [Security.Cryptography.SHA256]::Create()
            try { $initialFileSha256 = [BitConverter]::ToString($sha.ComputeHash($raw)).Replace('-', '') }
            finally { $sha.Dispose() }
            $json = [Text.UTF8Encoding]::new($false, $true).GetString($raw)
            if ($json.StartsWith([string][char]0xFEFF, [StringComparison]::Ordinal)) { $json = $json.Substring(1) }
        } else { $json = Get-Content -LiteralPath $full -Raw -Encoding UTF8 -ErrorAction Stop }
        if ((Get-Command ConvertFrom-Json -CommandType Cmdlet).Parameters.ContainsKey('DateKind')) {
            $package = ConvertFrom-Json -InputObject $json -DateKind String -ErrorAction Stop
        } elseif ($PSVersionTable.PSEdition -ceq 'Desktop') {
            $package = ConvertFrom-Json -InputObject $json -ErrorAction Stop
        } else { throw 'This PowerShell JSON parser cannot preserve frozen Plan timestamps.' }
    }
    catch { throw 'Recovery Plan package cannot be parsed.' }
    $payload = $package.Payload
    $objects = $payload.Objects
    if ($package.PlanSha256 -cnotmatch '^[0-9A-F]{64}$' -or $package.PlanSha256 -cne $ExpectedPlanSha256) {
        throw 'Recovery Plan package digest does not match the exact confirmation.'
    }
    if ($isPublic) {
        Assert-PublicPlanConsumer -Path $full -Package $package -ExpectedPlanSha256 $ExpectedPlanSha256 -ExpectedFileSha256 $initialFileSha256
        return [pscustomobject][ordered]@{ Path = $full; PlanSha256 = $ExpectedPlanSha256; FileSha256 = $initialFileSha256; Package = $package }
    }
    if ((Get-TextDigest -Value (ConvertTo-Json -InputObject $payload -Depth 100 -Compress)).ToUpperInvariant() -cne $ExpectedPlanSha256) {
        throw 'Recovery Plan package digest does not match the exact confirmation.'
    }
    $identity = $payload.DatabaseIdentity
    if ($payload.SchemaVersion -ne 1 -or $identity.Host -cne '127.0.0.1' -or $identity.Port -ne 3306 -or
        $identity.Database -cne 'finance_test' -or $identity.Account -cne 'root' -or $identity.ServerVersion -cne '8.0.12') {
        throw 'Recovery Plan target is not the fixed test database identity.'
    }
    foreach ($name in @('ExistingTables', 'Drop', 'Create', 'Keep')) {
        if ($null -eq $objects.PSObject.Properties[$name]) { throw 'Recovery Plan object inventory is incomplete.' }
        $names = @($objects.$name)
        if (@($names | Where-Object { $_ -notmatch '^[A-Za-z0-9_]{1,64}$' }).Count -gt 0 -or
            -not (Test-SameTableSet -Left $names -Right $names)) {
            throw 'Recovery Plan object inventory is invalid.'
        }
    }
    $existing = @($objects.ExistingTables)
    $drop = @($objects.Drop)
    $create = @($objects.Create)
    $keep = @($objects.Keep)
    if (-not (Test-SameTableSet -Left $existing -Right @($drop + $keep)) -or
        @($keep | Where-Object { $_ -cin $drop -or $_ -cin $create }).Count -gt 0 -or
        $objects.ExistingSchemaSha256 -cnotmatch '^[0-9A-F]{64}$' -or
        $objects.KeepSchemaSha256 -cnotmatch '^[0-9A-F]{64}$') {
        throw 'Recovery Plan object boundaries or source schema digests are invalid.'
    }
    Assert-RecoveryAllowedObjects -Payload $payload
    $fileHash = (Get-FileHash -LiteralPath $full -Algorithm SHA256 -ErrorAction Stop).Hash.ToUpperInvariant()
    return [pscustomobject][ordered]@{ Path = $full; PlanSha256 = $ExpectedPlanSha256; FileSha256 = $fileHash; Package = $package }
}

function Assert-RecoveryPlanBinding {
    param([Parameter(Mandatory = $true)]$ReceiptData, [Parameter(Mandatory = $true)]$RecoveryPlan)
    $receiptPlan = $ReceiptData.recovery
    $payload = $RecoveryPlan.Package.Payload
    if ($null -eq $receiptPlan -or $receiptPlan.plan_path -cne $RecoveryPlan.Path -or
        $receiptPlan.plan_sha256 -cne $RecoveryPlan.PlanSha256 -or $receiptPlan.plan_file_sha256 -cne $RecoveryPlan.FileSha256 -or
        $receiptPlan.existing_schema_sha256 -cne $payload.Objects.ExistingSchemaSha256 -or $receiptPlan.keep_schema_sha256 -cne $payload.Objects.KeepSchemaSha256 -or
        -not (Test-SameTableSet -Left @($receiptPlan.existing_tables) -Right @($payload.Objects.ExistingTables)) -or
        -not (Test-SameTableSet -Left @($receiptPlan.drop_tables) -Right @($payload.Objects.Drop)) -or
        -not (Test-SameTableSet -Left @($receiptPlan.create_tables) -Right @($payload.Objects.Create)) -or
        -not (Test-SameTableSet -Left @($receiptPlan.keep_tables) -Right @($payload.Objects.Keep))) {
        throw 'Recovery backup receipt is not bound to the exact frozen Plan.'
    }
    $receiptIdentity = $receiptPlan.database_identity
    $identity = $payload.DatabaseIdentity
    if ($null -eq $receiptIdentity -or $receiptIdentity.Host -cne $identity.Host -or $receiptIdentity.Port -ne $identity.Port -or
        $receiptIdentity.Database -cne $identity.Database -or $receiptIdentity.Account -cne $identity.Account -or
        $receiptIdentity.ServerVersion -cne $identity.ServerVersion) {
        throw 'Recovery backup receipt database identity differs from its Plan.'
    }
    if ($receiptPlan.keep_source_sha256 -cnotmatch '^[0-9a-f]{64}$') { throw 'Recovery Keep fingerprint is invalid.' }
    foreach ($key in @('D', 'T', 'C', 'I', 'K', 'R', 'P')) {
        if ($receiptPlan.keep_source_segments.$key -cnotmatch '^[0-9a-f]{64}$') { throw 'Recovery Keep fingerprint is incomplete.' }
    }
}

function Assert-DatabaseDigestMatches {
    param(
        [Parameter(Mandatory = $true)][string]$ActualSha256,
        [Parameter(Mandatory = $true)][string]$ExpectedSha256,
        [Parameter(Mandatory = $true)]$ActualSegments,
        [Parameter(Mandatory = $true)]$ExpectedSegments
    )
    $matched = $ActualSha256 -ceq $ExpectedSha256
    foreach ($key in @('D', 'T', 'C', 'I', 'K', 'R', 'P')) {
        $actual = if ($ActualSegments -is [Collections.IDictionary]) { $ActualSegments[$key] } else { $ActualSegments.$key }
        $expected = if ($ExpectedSegments -is [Collections.IDictionary]) { $ExpectedSegments[$key] } else { $ExpectedSegments.$key }
        if ($null -eq $actual -or $null -eq $expected -or $actual -cnotmatch '^[0-9a-f]{64}$' -or $actual -cne $expected) { $matched = $false }
    }
    if (-not $matched) { throw 'Database content or schema digest differs from the required recovery baseline.' }
}

function Assert-PublicBackupKeepState {
    param([Parameter(Mandatory = $true)]$RecoveryPlan, [Parameter(Mandatory = $true)]$ReceiptData)
    $payload = $RecoveryPlan.Package.Payload
    $identity = @(Invoke-AdminRead -Sql "SELECT CONCAT(SUBSTRING_INDEX(VERSION(),'-',1),'|',DATABASE(),'|',@@port,'|',SUBSTRING_INDEX(CURRENT_USER(),'@',1))")
    if ($identity.Count -ne 1 -or $identity[0] -cne '8.0.12|finance_test|3306|root') { throw 'Public initialization database identity changed.' }
    $publicTables = @($payload.Catalog.PublicNames)
    $keepTables = @($payload.Objects.Keep)
    $versioned=$payload.SchemaVersion -eq 2 -and $payload.Kind -ceq 'PublicInstall'
    $managed=if ($versioned) { @($payload.Objects.Create) } else { $publicTables }
    if ($publicTables.Count -eq 0 -or (-not $versioned -and $publicTables.Count -ne $payload.Catalog.PublicTableCount) -or
        -not (Test-SameTableSet -Left @(Get-DatabaseTableNames) -Right @($keepTables + $managed))) {
        throw 'Public initialization requires exactly the frozen public and Keep tables.'
    }
    $digestVersion = Get-ReceiptDigestVersion -ReceiptData $ReceiptData -ExpectedVersion $(if ($payload.Kind -ceq 'PublicInstall') {5} else {4})
    $keepDigest = Get-DatabaseDigest -TableNames $keepTables -DigestSchemaVersion $digestVersion
    $keepSegments = $script:sourceSegmentSha256.Clone()
    Assert-DatabaseDigestMatches -ActualSha256 $keepDigest -ExpectedSha256 $ReceiptData.recovery.keep_source_sha256 `
        -ActualSegments $keepSegments -ExpectedSegments $ReceiptData.recovery.keep_source_segments
    if ((Get-DatabaseSchemaSha256 -TableNames $keepTables) -cne $payload.Objects.KeepSchemaSha256) { throw 'Keep table structure changed before public initialization.' }
}

function Get-RecoveryCleanupTables {
    param([Parameter(Mandatory = $true)]$PlanPayload, [Parameter(Mandatory = $true)][AllowEmptyCollection()][string[]]$CurrentTables)
    $objects = $PlanPayload.Objects
    $existing = @($objects.ExistingTables)
    $create = @($objects.Create)
    $keep = @($objects.Keep)
    if (@($CurrentTables | Where-Object { $_ -notmatch '^[A-Za-z0-9_]{1,64}$' }).Count -gt 0 -or
        -not (Test-SameTableSet -Left $CurrentTables -Right $CurrentTables) -or
        @($CurrentTables | Where-Object { $_ -cnotin $existing -and $_ -cnotin $create }).Count -gt 0 -or
        @($keep | Where-Object { $_ -cnotin $CurrentTables }).Count -gt 0) {
        throw 'Current database objects are outside the exact recovery Plan or a Keep object is missing.'
    }
    return @($create | Where-Object { $_ -cin $CurrentTables -and $_ -cnotin $keep })
}

function Assert-RestoreClientResult {
    param([bool]$Started, [bool]$TimedOut, [int]$ExitCode)
    if (-not $Started -or $TimedOut -or $ExitCode -ne 0) { throw 'Scoped test database restore client failed.' }
}

function Get-DatabaseTableNames {
    $rows = @(Invoke-AdminRead -Sql "SELECT CONCAT(table_name,'|',table_type) FROM information_schema.tables WHERE table_schema='finance_test' ORDER BY table_name")
    $tables = [Collections.Generic.List[string]]::new()
    foreach ($row in $rows) {
        if ($row -notmatch '\A(?<name>[A-Za-z0-9_]{1,64})\|(?<kind>BASE TABLE)\z') { throw 'Test database contains a non-table or invalid object.' }
        $tables.Add($Matches.name)
    }
    if (-not (Test-SameTableSet -Left @($tables.ToArray()) -Right @($tables.ToArray()))) { throw 'Test database table inventory contains duplicates.' }
    return @($tables.ToArray())
}

function Get-DatabaseSchemaSha256 {
    param([string[]]$TableNames)
    $tableFilter = ''
    if ($PSBoundParameters.ContainsKey('TableNames')) {
        if ($TableNames.Count -eq 0) { $tableFilter = ' AND 1=0' }
        else {
            $encoded = [Collections.Generic.List[string]]::new()
            foreach ($name in $TableNames) {
                if ($name -notmatch '^[A-Za-z0-9_]{1,64}$') { throw 'Table name is invalid for schema inspection.' }
                $hex = [BitConverter]::ToString([Text.Encoding]::UTF8.GetBytes($name)).Replace('-', '')
                $encoded.Add('CONVERT(0x' + $hex + ' USING utf8mb4)')
            }
            $tableFilter = ' AND table_name IN (' + ($encoded -join ',') + ')'
        }
    }
    $sql = @"
SELECT HEX(CAST(JSON_ARRAY('T',table_name,table_type,engine,table_collation,row_format,create_options,table_comment) AS CHAR CHARACTER SET utf8mb4)) FROM information_schema.tables WHERE table_schema='finance_test'$tableFilter
UNION ALL
SELECT HEX(CAST(JSON_ARRAY('C',table_name,ordinal_position,column_name,column_type,is_nullable,column_default,extra,collation_name,column_comment,generation_expression) AS CHAR CHARACTER SET utf8mb4)) FROM information_schema.columns WHERE table_schema='finance_test'$tableFilter
UNION ALL
SELECT HEX(CAST(JSON_ARRAY('I',table_name,index_name,seq_in_index,column_name,sub_part,collation,index_type,non_unique,is_visible,index_comment) AS CHAR CHARACTER SET utf8mb4)) FROM information_schema.statistics WHERE table_schema='finance_test'$tableFilter
UNION ALL
SELECT HEX(CAST(JSON_ARRAY('K',table_name,constraint_name,ordinal_position,column_name,referenced_table_schema,referenced_table_name,referenced_column_name) AS CHAR CHARACTER SET utf8mb4)) FROM information_schema.key_column_usage WHERE table_schema='finance_test'$tableFilter
UNION ALL
SELECT HEX(CAST(JSON_ARRAY('R',table_name,constraint_name,unique_constraint_name,match_option,update_rule,delete_rule) AS CHAR CHARACTER SET utf8mb4)) FROM information_schema.referential_constraints WHERE constraint_schema='finance_test'$tableFilter
ORDER BY 1
"@
    $rows = @(Invoke-AdminRead -Sql $sql.Trim())
    if (@($rows | Where-Object { $_ -cnotmatch '^[A-F0-9]+$' }).Count -gt 0) { throw 'Test database schema fingerprint result is invalid.' }
    $newline = [string][char]10
    return (Get-TextDigest -Value (($rows -join $newline) + $newline)).ToUpperInvariant()
}

function Assert-RecoveryPlanSource {
    param([Parameter(Mandatory = $true)]$RecoveryPlan)
    $payload = $RecoveryPlan.Package.Payload
    $identityRows = @(Invoke-AdminRead -Sql "SELECT CONCAT(SUBSTRING_INDEX(VERSION(),'-',1),'|',DATABASE(),'|',@@port,'|',SUBSTRING_INDEX(CURRENT_USER(),'@',1))")
    if ($identityRows.Count -ne 1 -or $identityRows[0] -cne '8.0.12|finance_test|3306|root') { throw 'Database identity is not the fixed finance_test test target.' }
    $tables = Get-DatabaseTableNames
    if (-not (Test-SameTableSet -Left $tables -Right @($payload.Objects.ExistingTables)) -or
        (Get-DatabaseSchemaSha256 -TableNames @($payload.Objects.ExistingTables)) -cne $payload.Objects.ExistingSchemaSha256 -or
        (Get-DatabaseSchemaSha256 -TableNames @($payload.Objects.Keep)) -cne $payload.Objects.KeepSchemaSha256) {
        throw 'Database objects or Keep schema no longer match the frozen Plan.'
    }
}

function Invoke-RecoveryClient {
    param([Parameter(Mandatory = $true)][AllowEmptyCollection()][string[]]$DropTables,
          [Parameter(Mandatory = $true)][string]$RestoreDumpPath,
          [string]$ExpectedRestoreSha256='', [scriptblock]$BeforeWrite)
    if (($null -ne $BeforeWrite) -ne (-not [string]::IsNullOrEmpty($ExpectedRestoreSha256)) -or
        ($ExpectedRestoreSha256 -and $ExpectedRestoreSha256 -cnotmatch '^[A-F0-9]{64}$')) { throw 'PUBLIC_RESTORE_CLIENT_ARGUMENTS_INVALID' }
    $directory = Split-Path -Parent ([IO.Path]::GetFullPath($RestoreDumpPath))
    Assert-PrivateBackupDirectory -Directory $directory
    $dropSql = [Text.StringBuilder]::new()
    $quote = [char]96
    [void]$dropSql.Append('SET SESSION FOREIGN_KEY_CHECKS=0;').Append([Environment]::NewLine)
    foreach ($name in $DropTables) {
        if ($name -notmatch '^[A-Za-z0-9_]{1,64}$') { throw 'Recovery cleanup table name is invalid.' }
        [void]$dropSql.Append('DROP TABLE IF EXISTS ').Append($quote).Append('finance_test').Append($quote).Append('.').Append($quote).Append($name).Append($quote).Append(';').Append([Environment]::NewLine)
    }
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $mysql
    $start.Arguments = '--host=127.0.0.1 --protocol=TCP --port=3306 --user=root --database=finance_test --batch --raw --skip-column-names --skip-reconnect --binary-mode'
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    Set-BackupClientIsolation -Start $start
    $secret = $null
    $process = $null
    $started = $false
    $timedOut = $false
    $restoreStream = $null
    try {
        $restoreStream=[IO.File]::Open($RestoreDumpPath,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
        if ($ExpectedRestoreSha256) {
            $algorithm=[Security.Cryptography.SHA256]::Create()
            try { $actualHash=[BitConverter]::ToString($algorithm.ComputeHash($restoreStream)).Replace('-','') }
            finally { $algorithm.Dispose() }
            if ($actualHash -cne $ExpectedRestoreSha256) { throw 'PUBLIC_RESTORE_DUMP_CHANGED' }
            $restoreStream.Position=0
        }
        $secret=Get-LocalMySqlAdminSecret;$start.EnvironmentVariables['MYSQL_PWD']=$secret
        if ($null -ne $BeforeWrite) { $process=Start-PublicMaintenanceClient -Start $start }
        else {
            $process=[Diagnostics.Process]::new();$process.StartInfo=$start
            if (-not $process.Start()) { throw 'Scoped test database restore client failed to start.' }
        }
        $started = $true
        [void]$process.StartInfo.EnvironmentVariables.Remove('MYSQL_PWD')
        $secret=$null
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if ($null -ne $BeforeWrite) { & $BeforeWrite 'BeforeWrite' }
        $process.StandardInput.Write($dropSql.ToString())
        $process.StandardInput.Flush()
        if ($restoreStream.Length -gt 0) {
            $copyTask = $restoreStream.CopyToAsync($process.StandardInput.BaseStream)
            if ($null -ne $BeforeWrite) {
                $timer=[Diagnostics.Stopwatch]::StartNew()
                while (-not $copyTask.Wait(250)) {
                    if ($timer.ElapsedMilliseconds -ge 300000) { $timedOut=$true;break }
                    & $BeforeWrite 'DuringWrite'
                }
            } else { $timedOut=-not $copyTask.Wait(300000) }
            if ($timedOut) {
                $timedOut = $true
                $process.Kill()
                [void]$process.WaitForExit(5000)
            } else {
                [void]$copyTask.GetAwaiter().GetResult()
            }
        }
        if (-not $timedOut -and $null -ne $BeforeWrite) { & $BeforeWrite 'DuringWrite' }
        if (-not $timedOut) { $process.StandardInput.Write([Environment]::NewLine + 'SET SESSION FOREIGN_KEY_CHECKS=1;' + [Environment]::NewLine) }
        $process.StandardInput.Close()
        if (-not $timedOut) {
            if ($null -ne $BeforeWrite) {
                $timer=[Diagnostics.Stopwatch]::StartNew()
                while (-not $process.WaitForExit(250)) {
                    if ($timer.ElapsedMilliseconds -ge 300000) { $timedOut=$true;break }
                    & $BeforeWrite 'DuringWrite'
                }
            } else { $timedOut=-not $process.WaitForExit(300000) }
        }
        if ($timedOut -and -not $process.HasExited) {
            $timedOut = $true
            $process.Kill()
            [void]$process.WaitForExit(5000)
        }
        [void]$stdout.GetAwaiter().GetResult()
        [void]$stderr.GetAwaiter().GetResult()
        $exitCode = if ($started -and $process.HasExited) { $process.ExitCode } else { -1 }
        Assert-RestoreClientResult -Started $started -TimedOut $timedOut -ExitCode $exitCode
    } finally {
        [void]$start.EnvironmentVariables.Remove('MYSQL_PWD')
        try { if ($null -ne $process) { Close-TestMySqlClientProcess -Process $process -Started $started } }
        finally { if ($restoreStream) { $restoreStream.Dispose() };$secret=$null }
    }
}

function Invoke-RestrictedRecoveryDump {
    param([Parameter(Mandatory = $true)][AllowEmptyCollection()][string[]]$TableNames, [Parameter(Mandatory = $true)][string]$Destination)
    foreach ($name in $TableNames) {
        if ($name -notmatch '^[A-Za-z0-9_]{1,64}$') { throw 'Recovery dump table name is invalid.' }
    }
    if (-not (Test-SameTableSet -Left $TableNames -Right $TableNames)) { throw 'Recovery dump table list contains duplicates.' }
    if ($TableNames.Count -eq 0) {
        [IO.File]::WriteAllBytes($Destination, [byte[]]@())
        return
    }
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $dump
    $start.Arguments = '--host=127.0.0.1 --protocol=TCP --port=3306 --user=root --single-transaction --skip-lock-tables --add-drop-table --triggers --no-tablespaces --set-gtid-purged=OFF --column-statistics=0 --default-character-set=utf8mb4 --result-file="' + $Destination + '" finance_test ' + ($TableNames -join ' ')
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    Set-BackupClientIsolation -Start $start
    $secret = Get-LocalMySqlAdminSecret
    $start.EnvironmentVariables['MYSQL_PWD'] = $secret
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $start
    $clientStarted = $false
    try {
        if (-not $process.Start()) { throw 'Restricted test database recovery dump failed to start.' }
        $clientStarted = $true
        [void]$process.StartInfo.EnvironmentVariables.Remove('MYSQL_PWD')
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(300000)) {
            $process.Kill()
            [void]$process.WaitForExit(5000)
            throw 'Restricted test database recovery dump timed out.'
        }
        [void]$stdout.GetAwaiter().GetResult()
        [void]$stderr.GetAwaiter().GetResult()
        if ($process.ExitCode -ne 0) { throw 'Restricted test database recovery dump failed.' }
    } finally {
        Close-TestMySqlClientProcess -Process $process -Started $clientStarted
        $secret = $null
    }
}

function Invoke-ScopedRecovery {
    param(
        [Parameter(Mandatory = $true)][string]$ReceiptPath,
        [Parameter(Mandatory = $true)][string]$PlanPath,
        [Parameter(Mandatory = $true)][string]$ConfirmedPlanSha256,
        [Parameter(Mandatory = $true)][bool]$QuietWindowConfirmed,
        [bool]$AllowIdleEmptyEventScheduler,
        [scriptblock]$PublicWindowCheck,
        [string]$PublicHandoffPath='',
        $PublicRecoveryWindow=$null,
        $PublicRecoveryProof=$null
    )
    if (-not $QuietWindowConfirmed) { throw 'Restore requires an explicitly confirmed quiet window.' }
    Test-Receipt -Path $ReceiptPath
    $receipt = [IO.Path]::GetFullPath($ReceiptPath)
    $clientIsolationDirectory = Split-Path -Parent $receipt
    Assert-PrivateBackupDirectory -Directory $clientIsolationDirectory
    $data = Get-Content -LiteralPath $receipt -Raw -Encoding UTF8 -ErrorAction Stop | ConvertFrom-Json -ErrorAction Stop
    $plan = Read-RecoveryPlan -Path $PlanPath -ExpectedPlanSha256 $ConfirmedPlanSha256
    $public=$plan.Package.Payload.Kind -ceq 'PublicInstall'
    if ($public) {
        if ($null -eq $PublicWindowCheck) { throw 'PUBLIC_RESTORE_REQUIRES_LIVE_MAINTENANCE_WINDOW' }
        if ($PublicHandoffPath) {
            if ($null -eq $PublicRecoveryWindow -or $null -eq $PublicRecoveryProof -or
                $null -eq (Get-Command Assert-PublicHandoffWindow -CommandType Function -ErrorAction SilentlyContinue)) {
                throw 'PUBLIC_HANDOFF_VALIDATOR_REQUIRED'
            }
            # 校验随本次恢复同步调用，保留安装器作用域内的固定校验函数和同一恢复窗口。
            $handoffReceiptPath = $receipt
            $PublicWindowCheck={ param($Stage)
                Assert-PublicHandoffWindow -Window $PublicRecoveryWindow -Proof $PublicRecoveryProof `
                    -Path $PublicHandoffPath -ReceiptPath $handoffReceiptPath -Stage $Stage
            }
        } else { Assert-PublicBackupWindowBinding -ReceiptData $data -PlanSha256 $ConfirmedPlanSha256 }
        try { $age=[DateTime]::UtcNow-([DateTime]$data.created_utc).ToUniversalTime() } catch { throw 'PUBLIC_BACKUP_RECEIPT_INVALID' }
        if ($age.TotalSeconds -lt 0 -or $age.TotalMinutes -gt 30 -or $data.programmable_object_count -ne 0) { throw 'PUBLIC_BACKUP_STALE' }
        & $PublicWindowCheck 'Check'
        if ($PublicHandoffPath) {
            $handoff=[Text.UTF8Encoding]::new($false,$true).GetString([IO.File]::ReadAllBytes($PublicHandoffPath)) | ConvertFrom-PublicInstallJson
            $binding=$data.public_window
            if ($null -eq $binding -or $binding.connection_id -ne $handoff.originalGuardConnectionId -or
                $binding.server_uuid -cne $handoff.serverUuid -or $binding.window_id -cne $handoff.originalWindowId -or
                $binding.lock_name -cne 'fms_public_install_finance_test' -or $binding.plan_sha256 -cne $ConfirmedPlanSha256 -or
                $PublicGuardConnectionId -ne $PublicRecoveryWindow.ConnectionId -or
                $PublicGuardServerUuid -cne $PublicRecoveryWindow.ServerUuid -or $PublicWindowId -cne $PublicRecoveryWindow.WindowId) {
                throw 'PUBLIC_HANDOFF_RECEIPT_BINDING_MISMATCH'
            }
        }
    } elseif ($null -ne $PublicWindowCheck -or $PublicHandoffPath -or $null -ne $PublicRecoveryWindow -or $null -ne $PublicRecoveryProof) { throw 'PUBLIC_RESTORE_REQUIRES_PUBLIC_PLAN' }
    Assert-RecoveryPlanBinding -ReceiptData $data -RecoveryPlan $plan
    $digestVersion = Get-ReceiptDigestVersion -ReceiptData $data -ExpectedVersion $(if ($public) {5} else {4})
    if ($data.quiet_window_confirmed -ne $true -or
        $data.allow_idle_empty_event_scheduler -cne [bool]$AllowIdleEmptyEventScheduler) {
        throw 'Recovery receipt lacks the required safety checks.'
    }
    Assert-BackupQuietWindow
    $identityRows = @(Invoke-AdminRead -Sql "SELECT CONCAT(SUBSTRING_INDEX(VERSION(),'-',1),'|',DATABASE(),'|',@@port,'|',SUBSTRING_INDEX(CURRENT_USER(),'@',1))")
    if ($identityRows.Count -ne 1 -or $identityRows[0] -cne '8.0.12|finance_test|3306|root') {
        throw 'Database identity is not the fixed finance_test test target.'
    }
    $currentTables = @(Get-DatabaseTableNames)
    $cleanupTables = @(Get-RecoveryCleanupTables -PlanPayload $plan.Package.Payload -CurrentTables $currentTables)
    $keepTables = @($plan.Package.Payload.Objects.Keep)
    $keepDigest = Get-DatabaseDigest -TableNames $keepTables -DigestSchemaVersion $digestVersion
    $keepSegments = $script:sourceSegmentSha256.Clone()
    Assert-DatabaseDigestMatches -ActualSha256 $keepDigest -ExpectedSha256 $data.recovery.keep_source_sha256 -ActualSegments $keepSegments -ExpectedSegments $data.recovery.keep_source_segments
    if ((Get-DatabaseSchemaSha256 -TableNames $keepTables) -cne $plan.Package.Payload.Objects.KeepSchemaSha256) {
        throw 'Keep table structure changed after the recovery backup.'
    }
    Assert-BackupQuietWindow
    if ($public) {
        Invoke-RecoveryClient -DropTables $cleanupTables -RestoreDumpPath $data.recovery.restore_path `
            -ExpectedRestoreSha256 $data.recovery.restore_sha256 -BeforeWrite $PublicWindowCheck
        & $PublicWindowCheck 'AfterWrite'
    } else { Invoke-RecoveryClient -DropTables $cleanupTables -RestoreDumpPath $data.recovery.restore_path }
    Assert-BackupQuietWindow
    $restoredTables = Get-DatabaseTableNames
    if (-not (Test-SameTableSet -Left $restoredTables -Right @($plan.Package.Payload.Objects.ExistingTables))) {
        throw 'Recovered table inventory does not exactly match the original Plan objects.'
    }
    $restoredDigest = Get-DatabaseDigest -TableNames @($plan.Package.Payload.Objects.ExistingTables) -DigestSchemaVersion $digestVersion
    $restoredSegments = $script:sourceSegmentSha256.Clone()
    Assert-DatabaseDigestMatches -ActualSha256 $restoredDigest -ExpectedSha256 $data.source_sha256 -ActualSegments $restoredSegments -ExpectedSegments $data.source_segments
    $restoredKeepDigest = Get-DatabaseDigest -TableNames $keepTables -DigestSchemaVersion $digestVersion
    $restoredKeepSegments = $script:sourceSegmentSha256.Clone()
    Assert-DatabaseDigestMatches -ActualSha256 $restoredKeepDigest -ExpectedSha256 $data.recovery.keep_source_sha256 -ActualSegments $restoredKeepSegments -ExpectedSegments $data.recovery.keep_source_segments
    Assert-BackupQuietWindow
    Write-Output 'TEST_DATABASE_SCOPED_RECOVERY_OK'
}

function Get-DatabaseDigest {
    param([string[]]$TableNames,[ValidateSet(4,5,6)][int]$DigestSchemaVersion=4)
    Assert-BackupMetadataVisibility
    Assert-InnoDbSource
    $tableFilter = ''
    if ($PSBoundParameters.ContainsKey('TableNames')) {
        if ($TableNames.Count -eq 0) { $tableFilter = ' AND 1=0' }
        else {
            $encoded = [Collections.Generic.List[string]]::new()
            foreach ($name in $TableNames) {
                if ($name -notmatch '^[A-Za-z0-9_]{1,64}$') { throw 'Table name is invalid for content inspection.' }
                $hex = [BitConverter]::ToString([Text.Encoding]::UTF8.GetBytes($name)).Replace('-', '')
                $encoded.Add('CONVERT(0x' + $hex + ' USING utf8mb4)')
            }
            $tableFilter = ' AND table_name IN (' + ($encoded -join ',') + ')'
        }
    }
    $tables = @(Invoke-AdminRead -Sql "SELECT table_name FROM information_schema.tables WHERE table_schema='finance_test' AND table_type='BASE TABLE'$tableFilter ORDER BY table_name")
    if (($tables.Count -eq 0 -and -not ($PSBoundParameters.ContainsKey('TableNames') -and $TableNames.Count -eq 0)) -or
        @($tables | Where-Object { $_ -notmatch '^[A-Za-z0-9_]{1,64}$' }).Count -gt 0 -or
        -not (Test-SameTableSet -Left $tables -Right $tables) -or
        ($PSBoundParameters.ContainsKey('TableNames') -and -not (Test-SameTableSet -Left $tables -Right $TableNames))) {
        throw 'Test table inventory is empty or invalid.'
    }
    $names = @($tables | ForEach-Object { '`finance_test`.`' + $_ + '`' })
    $rows = @()
    if ($names.Count -gt 0) { $rows = @(Invoke-AdminRead -Sql ('CHECKSUM TABLE ' + ($names -join ', '))) }
    if ($rows.Count -ne $tables.Count) { throw 'Test table checksums are incomplete.' }
    $digestText = [Text.StringBuilder]::new()
    for ($i = 0; $i -lt $tables.Count; $i++) {
        if ($rows[$i] -notmatch '^finance_test\.([a-zA-Z0-9_]{1,64})\t([0-9]+)$' -or $Matches[1] -cne $tables[$i]) {
            throw 'Test table checksum result is invalid.'
        }
        [void]$digestText.Append($tables[$i]).Append(':').Append($Matches[2]).Append("`n")
    }
    $segments = @{ D = Get-TextDigest -Value $digestText.ToString() }
    $tableQuery = "SELECT HEX(CAST(JSON_ARRAY(table_name,engine,table_collation,row_format,create_options,table_comment,auto_increment) AS CHAR)) FROM information_schema.tables WHERE table_schema='finance_test' AND table_type='BASE TABLE'$tableFilter ORDER BY table_name"
    # v5/v6 仅对确有自增列的表保存已核实的水位。
    if ($DigestSchemaVersion -in @(5,6)) { $tableQuery = "SELECT CASE WHEN column_count>0 AND (auto_columns=0 OR (auto_columns=1 AND auto_increment>0)) THEN HEX(CAST(JSON_ARRAY(table_name,engine,table_collation,row_format,create_options,table_comment,CASE WHEN auto_columns=1 THEN auto_increment ELSE NULL END) AS CHAR)) ELSE 'PUBLIC_BACKUP_WATERMARK_UNKNOWN' END FROM (SELECT t.table_name,t.engine,t.table_collation,t.row_format,t.create_options,t.table_comment,t.auto_increment,(SELECT COUNT(*) FROM information_schema.columns c WHERE c.table_schema=t.table_schema AND c.table_name=t.table_name) AS column_count,(SELECT COUNT(*) FROM information_schema.columns c WHERE c.table_schema=t.table_schema AND c.table_name=t.table_name AND LOCATE('auto_increment',LOWER(c.extra))>0) AS auto_columns FROM information_schema.tables t WHERE table_schema='finance_test' AND table_type='BASE TABLE'$tableFilter) AS declared ORDER BY table_name" }
    if ($DigestSchemaVersion -eq 6) {
        $tableQuery = $tableQuery.Replace("ELSE 'PUBLIC_BACKUP_WATERMARK_UNKNOWN' END", "WHEN column_count>0 AND auto_columns=1 THEN CONCAT('UNREAD_AUTO_INCREMENT:',table_name) ELSE 'PUBLIC_BACKUP_WATERMARK_UNKNOWN' END")
    }
    $schemaQueries = @(
        @('T', $tableQuery),
        @('C', "SELECT HEX(CAST(JSON_ARRAY(table_name,ordinal_position,column_name,column_type,is_nullable,column_default,extra,collation_name,column_comment,generation_expression) AS CHAR)) FROM information_schema.columns WHERE table_schema='finance_test'$tableFilter ORDER BY table_name,ordinal_position"),
        @('I', "SELECT HEX(CAST(JSON_ARRAY(table_name,index_name,seq_in_index,column_name,sub_part,collation,index_type,non_unique,is_visible,index_comment) AS CHAR)) FROM information_schema.statistics WHERE table_schema='finance_test'$tableFilter ORDER BY table_name,index_name,seq_in_index"),
        @('K', "SELECT HEX(CAST(JSON_ARRAY(table_name,constraint_name,ordinal_position,column_name,referenced_table_schema,referenced_table_name,referenced_column_name) AS CHAR)) FROM information_schema.key_column_usage WHERE table_schema='finance_test'$tableFilter ORDER BY table_name,constraint_name,ordinal_position"),
        @('R', "SELECT HEX(CAST(JSON_ARRAY(table_name,constraint_name,unique_constraint_name,match_option,update_rule,delete_rule) AS CHAR)) FROM information_schema.referential_constraints WHERE constraint_schema='finance_test'$tableFilter ORDER BY table_name,constraint_name"),
        @('P', "SELECT HEX(CAST(JSON_ARRAY(table_name,partition_name,subpartition_name,partition_ordinal_position,subpartition_ordinal_position,partition_method,subpartition_method,partition_expression,subpartition_expression,partition_description,tablespace_name) AS CHAR)) FROM information_schema.partitions WHERE table_schema='finance_test'$tableFilter ORDER BY table_name,partition_ordinal_position,subpartition_ordinal_position")
    )
    foreach ($query in $schemaQueries) {
        $segmentText = [Text.StringBuilder]::new()
        $metadataRows = @(Invoke-AdminRead -Sql $query[1])
        if ($query[0] -ceq 'T' -and $DigestSchemaVersion -in @(5,6)) {
            if ($metadataRows.Count -ne $tables.Count) { throw 'Test schema fingerprint result is invalid.' }
            if ($DigestSchemaVersion -eq 6) {
                $unread = @(foreach ($row in $metadataRows) {
                    if ($row -cmatch '\AUNREAD_AUTO_INCREMENT:([A-Za-z0-9_]{1,64})\z') {
                        if ($Matches[1] -cnotin $tables) { throw 'Test schema fingerprint result is invalid.' }
                        $Matches[1]
                    } elseif ($row -cnotmatch '\A[A-F0-9]+\z') { throw 'Test schema fingerprint result is invalid.' }
                })
                if ($unread.Count -gt 0) {
                    # 先用原生只读 DDL 查看打开尚未读到水位的表，再取实际值。
                    Invoke-AdminRead -OpenTables $unread
                    $metadataRows = @(Invoke-AdminRead -Sql $query[1])
                    if ($metadataRows.Count -ne $tables.Count) { throw 'Test schema fingerprint result is invalid.' }
                }
            }
        }
        foreach ($row in $metadataRows) {
            if ($row -notmatch '^[A-F0-9]+$') { throw 'Test schema fingerprint result is invalid.' }
            $line = $query[0] + ':' + $row + "`n"
            [void]$segmentText.Append($line)
            [void]$digestText.Append($line)
        }
        $segments[$query[0]] = Get-TextDigest -Value $segmentText.ToString()
    }
    $script:sourceSegmentSha256 = $segments
    return Get-TextDigest -Value $digestText.ToString()
}

function Test-Receipt {
    param([Parameter(Mandatory = $true)][string]$Path)
    $allowed = [IO.Path]::GetFullPath($backupRoot)
    $receipt = [IO.Path]::GetFullPath($Path)
    # 原来源只供只读完整性校验，不能进入当前迁移窗口。
    $legacyReceipt = Join-Path ([Environment]::GetFolderPath('LocalApplicationData')) 'FMS\finance-system-1.0\tenant-period-backup-5983568869ce44d4877090da30279000\receipt.json'
    $isLegacyVerify = $Phase -eq 'Verify' -and [string]::Equals($receipt, [IO.Path]::GetFullPath($legacyReceipt), [StringComparison]::OrdinalIgnoreCase)
    $isCurrentReceipt = $receipt.StartsWith($allowed + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase) `
        -and (Split-Path -Leaf $receipt) -ceq 'receipt.json' `
        -and (Split-Path -Leaf (Split-Path -Parent $receipt)) -match '^finance-system-1\.0-tenant-backup-[a-f0-9]{32}$'
    if (-not ($isCurrentReceipt -or $isLegacyVerify)) {
        throw 'Backup receipt path is outside the fixed test backup directory.'
    }
    $data = Get-Content -LiteralPath $receipt -Raw -Encoding UTF8 | ConvertFrom-Json
    if (-not $isLegacyVerify) { [void](Get-ReceiptDigestVersion -ReceiptData $data) }
    $backup = Join-Path (Split-Path -Parent $receipt) 'finance_test.sql'
    if ($data.database -cne 'finance_test' -or $data.backup_path -cne $backup `
        -or -not (Test-Path -LiteralPath $backup -PathType Leaf) `
        -or (Get-Item -LiteralPath $backup).Length -ne [long]$data.backup_size `
        -or (Get-FileHash -LiteralPath $backup -Algorithm SHA256).Hash -cne $data.backup_sha256) {
        throw 'Test backup receipt or SHA256 validation failed.'
    }
    if ($null -ne $data.recovery) {
        $restore = Join-Path (Split-Path -Parent $receipt) 'finance_test-drop-restore.sql'
        $dropTables = @($data.recovery.drop_tables)
        if ($data.recovery.restore_path -cne $restore -or $data.recovery.restore_size -lt 0 -or
            ($dropTables.Count -gt 0 -and $data.recovery.restore_size -le 0) -or
            ($dropTables.Count -eq 0 -and $data.recovery.restore_size -ne 0) -or
            $data.recovery.restore_sha256 -cnotmatch '^[A-F0-9]{64}$' -or
            @($dropTables | Where-Object { $_ -notmatch '^[A-Za-z0-9_]{1,64}$' }).Count -gt 0 -or
            -not (Test-SameTableSet -Left $dropTables -Right $dropTables) -or
            -not (Test-Path -LiteralPath $restore -PathType Leaf) -or
            (Get-Item -LiteralPath $restore).Length -ne [long]$data.recovery.restore_size -or
            (Get-FileHash -LiteralPath $restore -Algorithm SHA256).Hash -cne $data.recovery.restore_sha256) {
            throw 'Test restricted recovery dump or SHA256 validation failed.'
        }
    }
    Write-Output 'TEST_DATABASE_BACKUP_HASH_OK'
}

function Assert-FieldBaselineReceiptFiles {
    param([string]$Path)
    $full = [IO.Path]::GetFullPath($Path)
    $directory = Split-Path -Parent $full
    if (-not $full.StartsWith(([IO.Path]::GetFullPath($backupRoot) + '\'), [StringComparison]::OrdinalIgnoreCase) -or
        (Split-Path -Leaf $full) -cne 'receipt.json' -or
        (Split-Path -Leaf $directory) -cnotmatch '^finance-system-1\.0-tenant-backup-[a-f0-9]{32}$') { throw 'FIELD_BASELINE_RECEIPT_PATH_REJECTED' }
    Assert-PrivateBackupDirectory -Directory $directory
    foreach ($name in @('receipt.json','finance_test.sql','finance_test-drop-restore.sql')) {
        $item = Get-Item -LiteralPath (Join-Path $directory $name) -Force -ErrorAction SilentlyContinue
        if ($null -eq $item -and $name -ceq 'finance_test-drop-restore.sql') { continue }
        if ($null -eq $item -or $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'FIELD_BASELINE_RECEIPT_FILE_REJECTED'
        }
    }
}

function Read-FieldBaselineKeep {
    param([string]$FixturePlanPath, [string]$FixturePlanSha256, [string]$BackupReceiptPath)
    if ($PSVersionTable.PSVersion.Major -ne 5 -or $PSVersionTable.PSVersion.Minor -ne 1) { throw 'FIELD_BASELINE_KEEP_REQUIRES_POWERSHELL51' }
    $expectedSha = '3B78AA94AB9102FC898717156A12DA4402C37F2AE8B869C6864751D87F5F8821'
    $full = [IO.Path]::GetFullPath($FixturePlanPath)
    $allowed = Join-Path $root 'tests\tmp'
    if ($FixturePlanSha256 -cne $expectedSha -or -not $full.StartsWith($allowed + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'FIELD_BASELINE_PLAN_REJECTED'
    }
    $walk = $full
    while ($walk) {
        $item = Get-Item -LiteralPath $walk -Force -ErrorAction Stop
        if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -ne 0) { throw 'FIELD_BASELINE_REPARSE_REJECTED' }
        $parent = Split-Path -Parent $walk
        if (-not $parent -or $parent -ceq $walk) { break }
        $walk = $parent
    }
    $raw = [IO.File]::ReadAllBytes($full)
    $algorithm = [Security.Cryptography.SHA256]::Create()
    try { $actualSha = [BitConverter]::ToString($algorithm.ComputeHash($raw)).Replace('-', '') }
    finally { $algorithm.Dispose() }
    if ($actualSha -cne $expectedSha) { throw 'FIELD_BASELINE_PLAN_CHANGED' }
    $fixture = [Text.UTF8Encoding]::new($false, $true).GetString($raw) | ConvertFrom-Json
    $BackupReceiptPath = [IO.Path]::GetFullPath($BackupReceiptPath)
    Assert-FieldBaselineReceiptFiles -Path $BackupReceiptPath
    $receiptRaw = [IO.File]::ReadAllBytes($BackupReceiptPath)
    $algorithm = [Security.Cryptography.SHA256]::Create()
    try { $receiptSha = [BitConverter]::ToString($algorithm.ComputeHash($receiptRaw)).Replace('-', '') }
    finally { $algorithm.Dispose() }
    Test-Receipt -Path $BackupReceiptPath | Out-Null
    if ((Get-FileHash -LiteralPath $BackupReceiptPath -Algorithm SHA256).Hash -cne $receiptSha) { throw 'FIELD_BASELINE_INPUT_CHANGED' }
    $receipt = [Text.UTF8Encoding]::new($false, $true).GetString($receiptRaw) | ConvertFrom-Json
    if ($receipt.quiet_window_confirmed -ne $true -or $receipt.programmable_object_count -ne 0 -or
        [bool]$receipt.allow_idle_empty_event_scheduler -ne $AllowIdleEmptyEventScheduler.IsPresent) { throw 'FIELD_BASELINE_BACKUP_BOUNDARY' }
    $script:clientIsolationDirectory = Split-Path -Parent ([IO.Path]::GetFullPath($BackupReceiptPath))
    Assert-BackupQuietWindow
    $identity = @(Invoke-AdminRead -Sql "SELECT CONCAT(DATABASE(),':',@@port,':',@@version,':',@@server_uuid)")
    if ($identity.Count -ne 1 -or $identity[0] -cne ('finance_test:3306:8.0.12:' + $fixture.database.serverUuid)) { throw 'FIELD_BASELINE_DATABASE_CHANGED' }
    $programmableSql = "SELECT (SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema='finance_test')+(SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema='finance_test')+(SELECT COUNT(*) FROM information_schema.events WHERE event_schema='finance_test')+(SELECT COUNT(*) FROM information_schema.views WHERE table_schema='finance_test')"
    $programmable = @(Invoke-AdminRead -Sql $programmableSql)
    if ($programmable.Count -ne 1 -or $programmable[0] -cne '0') { throw 'FIELD_BASELINE_PROGRAMMABLE_CHANGED' }
    $objects = @(Invoke-AdminRead -Sql "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='finance_test' AND table_type<>'BASE TABLE'")
    if ($objects.Count -ne 1 -or $objects[0] -cne '0') { throw 'FIELD_BASELINE_OBJECT_SHAPE' }
    $before = @(Invoke-AdminRead -Sql "SELECT table_name FROM information_schema.tables WHERE table_schema='finance_test' ORDER BY BINARY table_name")
    $missingOriginal = @($fixture.originalInventory | Where-Object { $_ -cnotin $before })
    $foreign = @($before | Where-Object { $_ -cnotin @($fixture.expectedInventoryAfter) })
    if ($missingOriginal.Count -gt 0 -or $foreign.Count -gt 0 -or -not (Test-SameTableSet -Left $before -Right $before)) { throw 'FIELD_BASELINE_INVENTORY_CHANGED' }
    $completeTargets = Test-SameTableSet -Left $before -Right @($fixture.expectedInventoryAfter)
    $digest = Get-DatabaseDigest -TableNames @($fixture.originalInventory) -DigestSchemaVersion (Get-ReceiptDigestVersion -ReceiptData $receipt)
    if ($digest -cne $receipt.source_sha256) { throw 'FIELD_BASELINE_ORIGINAL_DIGEST_CHANGED' }
    $segments = [ordered]@{}
    foreach ($key in @('D','T','C','I','K','R','P')) {
        if ($script:sourceSegmentSha256[$key] -cne $receipt.source_segments.$key) { throw 'FIELD_BASELINE_ORIGINAL_SEGMENT_CHANGED' }
        $segments[$key] = $script:sourceSegmentSha256[$key]
    }
    Assert-BackupQuietWindow
    $programmable = @(Invoke-AdminRead -Sql $programmableSql)
    if ($programmable.Count -ne 1 -or $programmable[0] -cne '0') { throw 'FIELD_BASELINE_PROGRAMMABLE_CHANGED' }
    $after = @(Invoke-AdminRead -Sql "SELECT table_name FROM information_schema.tables WHERE table_schema='finance_test' ORDER BY BINARY table_name")
    if (-not (Test-SameTableSet -Left $before -Right $after) -or
        (Get-FileHash -LiteralPath $BackupReceiptPath -Algorithm SHA256).Hash -cne $receiptSha -or
        (Get-FileHash -LiteralPath $full -Algorithm SHA256).Hash -cne $expectedSha) { throw 'FIELD_BASELINE_INPUT_CHANGED' }
    [ordered]@{ formatVersion = 1; operation = 'ReadFieldBaselineKeep'; readOnly = $true;
        fixturePlanSha256 = $expectedSha; backupReceiptSha256 = $receiptSha;
        originalTableCount = @($fixture.originalInventory).Count; currentTableCount = $after.Count;
        fixtureTargetSetComplete = $completeTargets; targetPresenceDoesNotProveOwnership = $true;
        source_sha256 = $digest; source_segments = $segments;
        digestMeaning = 'CHECKSUM TABLE及原对象结构、水位元数据；不是逐行密码学摘要'; originalObjectsUnchanged = $true } | ConvertTo-Json -Depth 8
}

if ($MyInvocation.InvocationName -eq '.') { return }
if ($Phase -ceq 'VerifyAuditBackup') {
    if (-not $ReceiptPath -or $PlanPath -or $ConfirmedPlanSha256 -or $CatalogSha256 -or
        $PublicGuardConnectionId -ne 0 -or $PublicGuardServerUuid -or $PublicWindowId) { throw 'AUDIT_BACKUP_FLAGS_INVALID' }
    $receiptFull = [IO.Path]::GetFullPath($ReceiptPath)
    $directory = Split-Path -Parent $receiptFull
    Assert-PrivateBackupDirectory -Directory $directory
    foreach ($path in @($receiptFull, (Join-Path $directory 'finance_test.sql'))) {
        $item = Get-Item -LiteralPath $path -Force -ErrorAction Stop
        if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'AUDIT_BACKUP_FILE_REJECTED' }
    }
    Test-Receipt -Path $receiptFull | Out-Null
    Assert-PrivateBackupDirectory -Directory $directory
    Write-Output 'AUDIT_BACKUP_VERIFY_OK'
    return
}
$hasPublicGuard=$PublicGuardConnectionId -ne 0 -or -not [string]::IsNullOrEmpty($PublicGuardServerUuid) -or -not [string]::IsNullOrEmpty($PublicWindowId)
if ($hasPublicGuard -and ($PublicGuardConnectionId -le 0 -or $PublicGuardServerUuid -cnotmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$')) { throw 'PUBLIC_GUARD_ARGUMENTS_INVALID' }
if ($hasPublicGuard -and ($Phase -cnotin @('Create','Guard','KeepGuard') -or (Split-Path -Leaf $PlanPath) -cnotmatch '^public-install-plan-[a-f0-9]{32}[.]json$')) { throw 'PUBLIC_GUARD_REQUIRES_PUBLIC_PLAN' }
if ($hasPublicGuard -and $PublicWindowId -cnotmatch '^[a-f0-9]{32}$') { throw 'PUBLIC_WINDOW_ID_REQUIRED' }
if ($Phase -eq 'ReadFieldBaselineKeep') {
    if (-not $ReceiptPath -or -not $PlanPath -or -not $ConfirmedPlanSha256 -or -not $ConfirmedQuietWindow -or
        $CatalogSha256 -or $hasPublicGuard) { throw 'FIELD_BASELINE_KEEP_FLAGS_INVALID' }
    Read-FieldBaselineKeep -FixturePlanPath $PlanPath -FixturePlanSha256 $ConfirmedPlanSha256 -BackupReceiptPath $ReceiptPath
    return
}
if ($Phase -in @('ReadPublicMetadata','ReadPublicPlanMetadata')) {
    if ($ReceiptPath -or $PlanPath -or $ConfirmedPlanSha256 -or $ConfirmedQuietWindow -or $AllowIdleEmptyEventScheduler) {
        throw 'PUBLIC_METADATA_MODE_FLAGS_INVALID'
    }
    Read-PublicInstallMetadata -ExpectedCatalogSha256 $CatalogSha256 -WithPlanInventory:($Phase -eq 'ReadPublicPlanMetadata')
    return
}
if ($CatalogSha256) { throw 'PUBLIC_METADATA_CATALOG_ARGUMENT_REQUIRES_READ_MODE' }
if ((-not [string]::IsNullOrWhiteSpace($PlanPath)) -ne (-not [string]::IsNullOrWhiteSpace($ConfirmedPlanSha256))) {
    throw 'Plan path and confirmed Plan SHA256 must be supplied together.'
}
$hasConfirmedPlan = -not [string]::IsNullOrWhiteSpace($PlanPath)
if ($Phase -eq 'Restore') {
    if (-not $hasConfirmedPlan -or -not $ReceiptPath) { throw 'Scoped restore requires an exact backup receipt and confirmed frozen Plan.' }
    if ((Split-Path -Leaf $PlanPath) -cmatch '^public-install-plan-') { throw 'PUBLIC_RESTORE_REQUIRES_LIVE_MAINTENANCE_WINDOW' }
    Invoke-ScopedRecovery -ReceiptPath $ReceiptPath -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 `
        -QuietWindowConfirmed:$ConfirmedQuietWindow.IsPresent -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler.IsPresent
    return
}
if ($Phase -in @('Verify', 'Compare') -and $hasConfirmedPlan) { throw 'Plan confirmation is supported only by Create, Guard, KeepGuard, and Restore.' }
if ($Phase -eq 'KeepGuard' -and -not $hasConfirmedPlan) { throw 'KeepGuard requires the exact confirmed frozen Plan.' }

if ($Phase -in @('Verify', 'Guard', 'KeepGuard', 'Compare')) {
    if (-not $ReceiptPath) { throw 'Verification requires the exact backup receipt path.' }
    Test-Receipt -Path $ReceiptPath
    $clientIsolationDirectory = Split-Path -Parent ([IO.Path]::GetFullPath($ReceiptPath))
    if ($Phase -eq 'Compare') {
        $data = Get-Content -LiteralPath $ReceiptPath -Raw -Encoding UTF8 | ConvertFrom-Json
        $currentDigest = Get-DatabaseDigest -DigestSchemaVersion (Get-ReceiptDigestVersion -ReceiptData $data)
        foreach ($key in @('D','T','C','I','K','R','P')) {
            Write-Output "source_segment_${key}_match=$($script:sourceSegmentSha256[$key] -ceq $data.source_segments.$key)"
        }
        Write-Output "source_match=$($currentDigest -ceq $data.source_sha256)"
        Assert-DatabaseDigestMatches -ActualSha256 $currentDigest -ExpectedSha256 $data.source_sha256 `
            -ActualSegments $script:sourceSegmentSha256 -ExpectedSegments $data.source_segments
    }
    if ($Phase -in @('Guard', 'KeepGuard')) {
        Assert-BackupQuietWindow
        $data = Get-Content -LiteralPath $ReceiptPath -Raw -Encoding UTF8 | ConvertFrom-Json
        $digestVersion = Get-ReceiptDigestVersion -ReceiptData $data -ExpectedVersion $(if ($hasPublicGuard) {5} elseif ($hasConfirmedPlan) {4})
        if (-not $hasConfirmedPlan -and $digestVersion -notin @(4,6)) { throw 'PUBLIC_BACKUP_REQUIRES_LIVE_GUARD' }
        if ($data.quiet_window_confirmed -ne $true -or $data.allow_idle_empty_event_scheduler -cne [bool]$AllowIdleEmptyEventScheduler) { throw 'Backup receipt lacks the required safety checks.' }
        if ($hasPublicGuard) { Assert-PublicBackupWindowBinding -ReceiptData $data -PlanSha256 $ConfirmedPlanSha256 }
        if (-not $hasPublicGuard -and $null -ne $data.public_window) { throw 'PUBLIC_BACKUP_REQUIRES_LIVE_GUARD' }
        if ($hasConfirmedPlan) {
            Assert-PrivateBackupDirectory -Directory $clientIsolationDirectory
            $plan = Read-RecoveryPlan -Path $PlanPath -ExpectedPlanSha256 $ConfirmedPlanSha256
            Assert-RecoveryPlanBinding -ReceiptData $data -RecoveryPlan $plan
            if ($Phase -eq 'Guard') { Assert-RecoveryPlanSource -RecoveryPlan $plan }
            else { Assert-PublicBackupKeepState -RecoveryPlan $plan -ReceiptData $data }
        }
        $objectCount = @(Invoke-AdminRead -Sql "SELECT (SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema='finance_test')+(SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema='finance_test')+(SELECT COUNT(*) FROM information_schema.events WHERE event_schema='finance_test')+(SELECT COUNT(*) FROM information_schema.views WHERE table_schema='finance_test')")
        if ($objectCount.Count -ne 1 -or $objectCount[0] -cne '0') {
            throw 'Test database programmable objects changed after backup.'
        }
        $age = [DateTime]::UtcNow - ([DateTime]$data.created_utc).ToUniversalTime()
        if ($Phase -eq 'Guard') {
            $currentDigest = if ($hasConfirmedPlan) { Get-DatabaseDigest -TableNames @($plan.Package.Payload.Objects.ExistingTables) -DigestSchemaVersion $digestVersion } else { Get-DatabaseDigest -DigestSchemaVersion $digestVersion }
            Assert-DatabaseDigestMatches -ActualSha256 $currentDigest -ExpectedSha256 $data.source_sha256 `
                -ActualSegments $script:sourceSegmentSha256 -ExpectedSegments $data.source_segments
        }
        Assert-BackupQuietWindow
        if ($age.TotalSeconds -lt 0 -or $age.TotalMinutes -gt 30) {
            throw 'Test backup is stale or the source database changed.'
        }
        if ($Phase -eq 'KeepGuard') { Write-Output 'TEST_DATABASE_BACKUP_KEEP_GUARD_OK' }
        else { Write-Output 'TEST_DATABASE_BACKUP_GUARD_OK' }
    }
    return
}
if ($ReceiptPath) { throw 'Create does not accept an existing receipt path.' }
if ($hasConfirmedPlan) { $recoveryPlan = Read-RecoveryPlan -Path $PlanPath -ExpectedPlanSha256 $ConfirmedPlanSha256 }
if ($hasConfirmedPlan -and $recoveryPlan.Package.Payload.Kind -ceq 'PublicInstall' -and -not $hasPublicGuard) { throw 'PUBLIC_BACKUP_REQUIRES_LIVE_GUARD' }
$digestVersion = if (-not $hasConfirmedPlan) {6} elseif ($recoveryPlan.Package.Payload.Kind -ceq 'PublicInstall') {5} else {4}
if (-not $ConfirmedQuietWindow) { throw 'Backup creation requires an explicitly confirmed quiet window.' }
foreach ($tool in @($mysql, $dump)) {
    if (-not (Test-Path -LiteralPath $tool -PathType Leaf)) { throw 'Fixed MySQL 8.0.12 backup tool is unavailable.' }
}
foreach ($port in @(15173, 18080)) {
    if (Get-NetTCPConnection -LocalPort $port -State Listen -ErrorAction SilentlyContinue) {
        throw 'Stop test with the fixed script before creating the full database backup.'
    }
}
Assert-TestPrivateDirectoryParent -Directory $backupRoot
$backupDir = Join-Path $backupRoot ('finance-system-1.0-tenant-backup-' + [Guid]::NewGuid().ToString('N'))
if (Test-Path -LiteralPath $backupDir) { throw 'Private backup directory already exists.' }
New-Item -ItemType Directory -Path $backupDir | Out-Null
if (@(Get-ChildItem -LiteralPath $backupDir -Force -ErrorAction Stop | Select-Object -First 1).Count) {
    throw 'New private backup directory is not empty.'
}
$acl = [Security.AccessControl.DirectorySecurity]::new()
$acl.SetAccessRuleProtection($true, $false)
$currentSid = [Security.Principal.WindowsIdentity]::GetCurrent().User
$acl.SetOwner($currentSid)
foreach ($sid in @($currentSid, [Security.Principal.SecurityIdentifier]::new('S-1-5-18'))) {
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($sid, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow'))
}
Set-Acl -LiteralPath $backupDir -AclObject $acl
Assert-PrivateBackupDirectory -Directory $backupDir
$clientIsolationDirectory = $backupDir
Assert-BackupQuietWindow
$objectCount = @(Invoke-AdminRead -Sql "SELECT (SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema='finance_test')+(SELECT COUNT(*) FROM information_schema.routines WHERE routine_schema='finance_test')+(SELECT COUNT(*) FROM information_schema.events WHERE event_schema='finance_test')+(SELECT COUNT(*) FROM information_schema.views WHERE table_schema='finance_test')")
if ($objectCount.Count -ne 1 -or $objectCount[0] -cne '0') { throw 'Unexpected programmable test database objects.' }
if ($hasConfirmedPlan) { Assert-RecoveryPlanSource -RecoveryPlan $recoveryPlan }
$before = if ($hasConfirmedPlan) { Get-DatabaseDigest -TableNames @($recoveryPlan.Package.Payload.Objects.ExistingTables) -DigestSchemaVersion $digestVersion } else { Get-DatabaseDigest -DigestSchemaVersion $digestVersion }
$beforeSegments = $script:sourceSegmentSha256.Clone()
$recoveryKeepSource = $null
$recoveryKeepSegments = $null
if ($hasConfirmedPlan) {
    $recoveryKeepSource = Get-DatabaseDigest -TableNames @($recoveryPlan.Package.Payload.Objects.Keep) -DigestSchemaVersion $digestVersion
    $recoveryKeepSegments = $script:sourceSegmentSha256.Clone()
}
$backup = Join-Path $backupDir 'finance_test.sql'
$start = [Diagnostics.ProcessStartInfo]::new()
$start.FileName = $dump
$start.Arguments = '--host=127.0.0.1 --protocol=TCP --port=3306 --user=root --single-transaction --skip-lock-tables --triggers --routines --events --no-tablespaces --set-gtid-purged=OFF --column-statistics=0 --default-character-set=utf8mb4 --result-file="' + $backup + '" finance_test'
$start.UseShellExecute = $false
$start.CreateNoWindow = $true
$start.RedirectStandardOutput = $true
$start.RedirectStandardError = $true
Set-BackupClientIsolation -Start $start
$secret = Get-LocalMySqlAdminSecret
$start.EnvironmentVariables['MYSQL_PWD'] = $secret
$process = [Diagnostics.Process]::new()
$process.StartInfo = $start
$clientStarted = $false
try {
    if (-not $process.Start()) { throw 'Test database backup process failed to start.' }
    $clientStarted = $true
    [void]$process.StartInfo.EnvironmentVariables.Remove('MYSQL_PWD')
    $stdout = $process.StandardOutput.ReadToEndAsync()
    $stderr = $process.StandardError.ReadToEndAsync()
    if (-not $process.WaitForExit(300000)) {
        $process.Kill()
        [void]$process.WaitForExit(5000)
        throw 'Test database backup timed out.'
    }
    [void]$stdout.GetAwaiter().GetResult()
    [void]$stderr.GetAwaiter().GetResult()
    if ($process.ExitCode -ne 0) { throw 'Test database backup failed.' }
} finally {
    Close-TestMySqlClientProcess -Process $process -Started $clientStarted
    $secret = $null
}
Assert-BackupQuietWindow
$recoveryDump = $null
if ($hasConfirmedPlan) {
    $recoveryDump = Join-Path $backupDir 'finance_test-drop-restore.sql'
    Invoke-RestrictedRecoveryDump -TableNames @($recoveryPlan.Package.Payload.Objects.Drop) -Destination $recoveryDump
    Assert-BackupQuietWindow
}
$after = if ($hasConfirmedPlan) { Get-DatabaseDigest -TableNames @($recoveryPlan.Package.Payload.Objects.ExistingTables) -DigestSchemaVersion $digestVersion } else { Get-DatabaseDigest -DigestSchemaVersion $digestVersion }
$afterSegments = $script:sourceSegmentSha256.Clone()
Assert-BackupQuietWindow
Assert-DatabaseDigestMatches -ActualSha256 $after -ExpectedSha256 $before -ActualSegments $afterSegments -ExpectedSegments $beforeSegments
if ((Get-Item -LiteralPath $backup).Length -le 0) {
    throw 'Test database changed during backup or backup is empty.'
}
if ($hasConfirmedPlan) {
    $afterKeep = Get-DatabaseDigest -TableNames @($recoveryPlan.Package.Payload.Objects.Keep) -DigestSchemaVersion $digestVersion
    $afterKeepSegments = $script:sourceSegmentSha256.Clone()
    Assert-DatabaseDigestMatches -ActualSha256 $afterKeep -ExpectedSha256 $recoveryKeepSource -ActualSegments $afterKeepSegments -ExpectedSegments $recoveryKeepSegments
    if ((Get-DatabaseSchemaSha256 -TableNames @($recoveryPlan.Package.Payload.Objects.Keep)) -cne $recoveryPlan.Package.Payload.Objects.KeepSchemaSha256) {
        throw 'Keep table structure changed while creating recovery backups.'
    }
}
$hash = (Get-FileHash -LiteralPath $backup -Algorithm SHA256).Hash
$receipt = Join-Path $backupDir 'receipt.json'
$data = @{ database='finance_test'; digest_schema_version=$digestVersion; quiet_window_confirmed=$true; allow_idle_empty_event_scheduler=[bool]$AllowIdleEmptyEventScheduler; backup_path=$backup; backup_size=(Get-Item -LiteralPath $backup).Length;
    backup_sha256=$hash; source_sha256=$before; source_segments=$beforeSegments; programmable_object_count=0;
    created_utc=[DateTime]::UtcNow.ToString('o') }
if ($hasPublicGuard) {
    $data.public_window=@{connection_id=$PublicGuardConnectionId;server_uuid=$PublicGuardServerUuid;window_id=$PublicWindowId;lock_name='fms_public_install_finance_test';plan_sha256=$ConfirmedPlanSha256}
}
if ($hasConfirmedPlan) {
    $payload = $recoveryPlan.Package.Payload
    $data.recovery = @{
        plan_path = $recoveryPlan.Path
        plan_sha256 = $recoveryPlan.PlanSha256
        plan_file_sha256 = $recoveryPlan.FileSha256
        database_identity = @{ Host=$payload.DatabaseIdentity.Host; Port=$payload.DatabaseIdentity.Port; Database=$payload.DatabaseIdentity.Database; Account=$payload.DatabaseIdentity.Account; ServerVersion=$payload.DatabaseIdentity.ServerVersion }
        existing_tables = @($payload.Objects.ExistingTables)
        existing_schema_sha256 = $payload.Objects.ExistingSchemaSha256
        drop_tables = @($payload.Objects.Drop)
        create_tables = @($payload.Objects.Create)
        keep_tables = @($payload.Objects.Keep)
        keep_schema_sha256 = $payload.Objects.KeepSchemaSha256
        keep_source_sha256 = $recoveryKeepSource
        keep_source_segments = $recoveryKeepSegments
        restore_path = $recoveryDump
        restore_size = (Get-Item -LiteralPath $recoveryDump).Length
        restore_sha256 = (Get-FileHash -LiteralPath $recoveryDump -Algorithm SHA256).Hash
    }
}
[IO.File]::WriteAllText($receipt, ($data | ConvertTo-Json -Compress), [Text.UTF8Encoding]::new($false))
Test-Receipt -Path $receipt
Write-Output ('backup_receipt_sha256='+(Get-FileHash -LiteralPath $receipt -Algorithm SHA256).Hash)
Write-Output "backup_receipt=$receipt"
