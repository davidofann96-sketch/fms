[CmdletBinding()]
param(
    [ValidateSet('Inspect','Preflight','LogProbe','Apply','Resume','PrepareTest')][string]$Phase='Inspect',
    [string]$PlanPath='',
    [string]$ConfirmedPlanSha256='',
    [switch]$ConfirmedQuietWindow,
    [switch]$ConfirmedInstall,
    [switch]$ConfirmedRecovery,
    [string]$HandoffPath='',
    [string]$CrossAdoptionManifestPath='',
    [string]$CrossAdoptionArchivePath='',
    [string]$ConfirmedCrossAdoptionSha256='',
    [switch]$TestReadOnlyFailureV15,
    [switch]$ConfirmedTestReset,
    [ValidateSet('Empty','1.1','1.3','Current1.3')][string]$TestStart='Empty',
    [switch]$AllowIdleEmptyEventScheduler,
    [string]$GoalId='',
    [psobject]$ControlProcessEvidence=$null
)

$ErrorActionPreference='Stop'
if ($TestReadOnlyFailureV15 -and $Phase -cne 'Apply') { throw 'PUBLIC_INSTALL_TEST_APPLY_REQUIRED' }
if ($Phase -cne 'Resume' -and $HandoffPath) { throw 'PUBLIC_HANDOFF_PHASE_INVALID' }
if ($Phase -cne 'Apply' -and ($CrossAdoptionManifestPath -or $CrossAdoptionArchivePath -or $ConfirmedCrossAdoptionSha256)) {
    throw 'PUBLIC_CROSS_ADOPTION_PHASE_INVALID'
}
if ($Phase -cne 'PrepareTest' -and ($ConfirmedTestReset -or $PSBoundParameters.ContainsKey('TestStart'))) { throw 'PUBLIC_INSTALL_TEST_PREPARE_REQUIRED' }
$root=[IO.Path]::GetFullPath((Split-Path -Parent $PSScriptRoot))
. (Join-Path $PSScriptRoot 'test-db-credential-store.ps1')
. (Join-Path $PSScriptRoot 'public-install-inspection.ps1')

# Windows CreateProcess 命令行按 MS CRT 规则逐项编码；不经 shell 拼接执行。
function ConvertTo-PublicNativeArgument {
    param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$Value)
    if ($Value.IndexOf([char]0) -ge 0) { throw 'PUBLIC_INSTALL_ARGUMENT_INVALID' }
    $result=[Text.StringBuilder]::new();[void]$result.Append('"');$slashes=0
    foreach($char in $Value.ToCharArray()) {
        if ($char -ceq '\') { $slashes++;continue }
        if ($char -ceq '"') {
            [void]$result.Append(('\' * (2*$slashes+1)));[void]$result.Append('"');$slashes=0;continue
        }
        if ($slashes -gt 0) { [void]$result.Append(('\' * $slashes));$slashes=0 }
        [void]$result.Append($char)
    }
    if ($slashes -gt 0) { [void]$result.Append(('\' * (2*$slashes))) }
    [void]$result.Append('"');return $result.ToString()
}

function Write-PublicUtf8Input {
    param([Parameter(Mandatory=$true)][Diagnostics.Process]$Process,[AllowEmptyString()][string]$Value,[switch]$NewLine)
    $bytes=[Text.UTF8Encoding]::new($false,$true).GetBytes($Value)
    $Process.StandardInput.BaseStream.Write($bytes,0,$bytes.Length)
    if ($NewLine) { $Process.StandardInput.BaseStream.WriteByte(10) }
    $Process.StandardInput.Close()
}

function Get-PublicWindowBinlogRows {
    param([Parameter(Mandatory=$true)]$Window,[ValidateSet('Master','Files')][string]$Kind)
    if ($Window.State -cne 'Active' -or $Window.LockName -cne 'fms_public_install_finance_test') { throw 'PUBLIC_WINDOW_NOT_ACTIVE' }
    $command=if ($Kind -eq 'Master') { 'SHOW MASTER STATUS' } else { 'SHOW BINARY LOGS' }
    $rowLimit=if ($Kind -eq 'Master') { 1 } else { 4096 }
    $lineLimit=if ($Kind -eq 'Master') { 65536 } else { 512 }
    $marker='PUBLIC_BINLOG_END_'+[Guid]::NewGuid().ToString('N')
    $rows=[Collections.Generic.List[string]]::new();$timer=[Diagnostics.Stopwatch]::StartNew()
    try {
        if ($Window.Process.HasExited) { throw 'CLIENT_EXITED' }
        $Window.Process.StandardInput.WriteLine($command+";SELECT '$marker';")
        $Window.Process.StandardInput.Flush()
        while ($rows.Count -le $rowLimit) {
            $remaining=5000-[int]$timer.ElapsedMilliseconds
            if ($remaining -le 0) { throw 'CLIENT_TIMEOUT' }
            $read=$Window.Process.StandardOutput.ReadLineAsync()
            if (-not $read.Wait($remaining)) { throw 'CLIENT_TIMEOUT' }
            $line=$read.GetAwaiter().GetResult()
            if ($null -eq $line -or $line.Length -gt $lineLimit -or $Window.Process.HasExited) { throw 'CLIENT_CLOSED' }
            if ($line -ceq $marker) { return $rows.ToArray() }
            if ([string]::IsNullOrEmpty($line)) { throw 'EMPTY_METADATA_ROW' }
            $rows.Add($line)
        }
        throw 'METADATA_LIMIT'
    } catch { $Window.State='Faulted';throw 'PUBLIC_BINLOG_METADATA_TRANSPORT_FAILED' }
}

function Invoke-PublicBinlogTool {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)]$Proof,
          [ValidateSet('capture','verify','verify-handoff')][string]$Mode,[Parameter(Mandatory=$true)]$InputObject)
    Assert-PublicMaintenanceWindow -Window $Window
    $source=Join-Path $PSScriptRoot 'public-install-binlog.py'
    if ($Window.PlanSha256 -cne $InputObject.context.planSha256 -and $Mode -ceq 'capture') { throw 'PUBLIC_BINLOG_WINDOW_CHANGED' }
    if ((Get-FileHash -LiteralPath $source -Algorithm SHA256).Hash -cne $Proof.Record.Payload.InputSha256.'scripts/public-install-binlog.py') { throw 'PUBLIC_BINLOG_TOOL_CHANGED' }
    $start=[Diagnostics.ProcessStartInfo]::new();$start.FileName=$Proof.Record.Payload.PlanToolchain.PythonExecutable
    if ((Get-FileHash -LiteralPath $start.FileName -Algorithm SHA256).Hash -cne $Proof.Record.Payload.PlanToolchain.PythonSha256) { throw 'PUBLIC_BINLOG_TOOL_CHANGED' }
    $start.WorkingDirectory=$root;$start.UseShellExecute=$false;$start.CreateNoWindow=$true
    $start.RedirectStandardInput=$true;$start.RedirectStandardOutput=$true;$start.RedirectStandardError=$true
    $start.StandardOutputEncoding=[Text.UTF8Encoding]::new($false);$start.StandardErrorEncoding=[Text.UTF8Encoding]::new($false)
    foreach($name in @('MYSQL_PWD','PYTHONPATH','PYTHONHOME','PYTHONSTARTUP','PYTHONINSPECT')) { [void]$start.EnvironmentVariables.Remove($name) }
    $start.Arguments=(@('-I','-B',$source,$Mode) | ForEach-Object { ConvertTo-PublicNativeArgument -Value $_ }) -join ' '
    $text=$InputObject | ConvertTo-Json -Depth 30 -Compress
    if ([Text.Encoding]::UTF8.GetByteCount($text) -gt 262144) { throw 'PUBLIC_BINLOG_INPUT_TOO_LARGE' }
    $process=$null;$started=$false
    try {
        $process=Start-PublicMaintenanceClient -Start $start;$started=$true
        $stdout=$process.StandardOutput.ReadToEndAsync();$stderr=$process.StandardError.ReadToEndAsync()
        Write-PublicUtf8Input -Process $process -Value $text -NewLine
        if (-not $process.WaitForExit(120000)) { throw 'PUBLIC_BINLOG_TOOL_TIMEOUT' }
        $output=$stdout.GetAwaiter().GetResult();[void]$stderr.GetAwaiter().GetResult()
        if ($output.Length -gt 262144) { throw 'PUBLIC_BINLOG_TOOL_RESULT_INVALID' }
        try { $reply=$output | ConvertFrom-PublicInstallJson } catch { throw 'PUBLIC_BINLOG_TOOL_RESULT_INVALID' }
        if ($process.ExitCode -ne 0) {
            if ($reply.kind -ceq 'PublicLogRejected' -and $reply.code -cmatch '^PUBLIC_BINLOG_[A-Z_]+$') { throw $reply.code }
            throw 'PUBLIC_BINLOG_TOOL_REJECTED'
        }
        $context=if ($Mode -ceq 'capture') { $reply.payload.context } else { $reply.context }
        $kind=if ($Mode -ceq 'capture') { 'PublicLogSnapshot' } else { 'PublicLogInterval' }
        if ($reply.kind -cne $kind -or $context.windowId -cne $Window.WindowId -or $context.planSha256 -cne $Window.PlanSha256 -or
            $context.guardConnectionId -ne $Window.ConnectionId -or $context.serverUuid -cne $Window.ServerUuid -or
            ($Mode -ceq 'capture' -and $reply.sha256 -cnotmatch '^[A-F0-9]{64}$') -or
            ($Mode -cin @('verify','verify-handoff') -and ($reply.standaloneRecoveryPermission -cne $false -or $reply.startSha256 -cne $InputObject.start.sha256 -or $reply.endSha256 -cne $InputObject.end.sha256))) { throw 'PUBLIC_BINLOG_TOOL_RESULT_INVALID' }
        Assert-PublicMaintenanceWindow -Window $Window
        return $reply
    } finally {
        if ($null -ne $process) {
            try { Close-TestMySqlClientProcess -Process $process -Started $started }
            catch { throw 'PUBLIC_BINLOG_TOOL_CLEANUP_FAILED' }
        }
    }
}

function Get-PublicBinlogSnapshot {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)][string]$PlanPath,
          [Parameter(Mandatory=$true)][string]$ConfirmedPlanSha256,[string]$StartFile='')
    if ($Window.PlanSha256 -cne $ConfirmedPlanSha256) { throw 'PUBLIC_BINLOG_WINDOW_CHANGED' }
    $proof=Read-PublicVerifiedPlan -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256
    Assert-PublicMaintenanceWindow -Window $Window
    $sql="SELECT JSON_OBJECT('server_id',@@server_id,'logging',IF(@@GLOBAL.log_bin=1,1,0),'rowLogging',IF(@@GLOBAL.binlog_format='ROW',1,0),'fullImage',IF(@@GLOBAL.binlog_row_image='FULL',1,0),'crc32',IF(@@GLOBAL.binlog_checksum='CRC32',1,0),'noRowQueries',IF(@@GLOBAL.binlog_rows_query_log_events=0,1,0),'minimalMetadata',IF(@@GLOBAL.binlog_row_metadata='MINIMAL',1,0),'noPartialValues',IF(@@GLOBAL.binlog_row_value_options='',1,0),'log_base',@@GLOBAL.log_bin_basename,'data_directory',@@GLOBAL.datadir)"
    $config=Invoke-PublicWindowQuery -Window $Window -Sql $sql
    $first=@(Get-PublicWindowBinlogRows -Window $Window -Kind Master)
    $files=@(Get-PublicWindowBinlogRows -Window $Window -Kind Files)
    $last=@(Get-PublicWindowBinlogRows -Window $Window -Kind Master)
    Assert-PublicMaintenanceWindow -Window $Window
    if ($first.Count -ne 1 -or $last.Count -ne 1 -or $first[0] -cne $last[0]) { throw 'PUBLIC_BINLOG_COORDINATE_CHANGED' }
    $master=$first[0].Split([char]9,[StringSplitOptions]::None)
    if ($master.Count -ne 5 -or $master[1] -cnotmatch '^[0-9]+$' -or $master[2] -cne '' -or $master[3] -cne '') { throw 'PUBLIC_BINLOG_MASTER_METADATA_INVALID' }
    $baseName=[IO.Path]::GetFileName($config.log_base)
    $pattern='^'+[regex]::Escape($baseName)+'\.([0-9]{6,10})$'
    if ($master[0] -cnotmatch $pattern) { throw 'PUBLIC_BINLOG_MASTER_METADATA_INVALID' }
    $lastIndex=[long]$Matches[1]
    if (-not $StartFile) { $StartFile=$master[0] }
    if ($StartFile -cnotmatch $pattern) { throw 'PUBLIC_BINLOG_CHAIN_INVALID' }
    $firstIndex=[long]$Matches[1];$selected=[Collections.Generic.List[object]]::new()
    foreach($row in $files) {
        $parts=$row.Split([char]9,[StringSplitOptions]::None)
        if ($parts.Count -ne 2 -or $parts[1] -cnotmatch '^[0-9]+$') { throw 'PUBLIC_BINLOG_FILE_METADATA_INVALID' }
        if ($parts[0] -cmatch $pattern) {
            $index=[long]$Matches[1]
            if ($index -gt $lastIndex) { throw 'PUBLIC_BINLOG_COORDINATE_CHANGED' }
            if ($index -ge $firstIndex) { $selected.Add([ordered]@{name=$parts[0];size=[long]$parts[1]}) }
        }
    }
    if ($selected.Count -eq 0 -or $selected[0].name -cne $StartFile) { throw 'PUBLIC_BINLOG_CHAIN_INVALID' }
    $logProfile=[ordered]@{}
    foreach($name in @('logging','rowLogging','fullImage','crc32','noRowQueries','minimalMetadata','noPartialValues')) { $logProfile[$name]=$config.$name }
    $logProfile.unfiltered=1
    $metadata=[ordered]@{context=[ordered]@{windowId=$Window.WindowId;planSha256=$Window.PlanSha256;guardConnectionId=$Window.ConnectionId;serverUuid=$Window.ServerUuid;
        database='finance_test';serverVersion='8.0.12';port=3306;principal='root';serverId=$config.server_id};profile=$logProfile;logBase=$config.log_base;dataDirectory=$config.data_directory;
        coordinate=[ordered]@{file=$master[0];position=[long]$master[1]};files=@($selected.ToArray())}
    return Invoke-PublicBinlogTool -Window $Window -Proof $proof -Mode capture -InputObject $metadata
}

function Start-PublicLogObservation {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)][string]$PlanPath,
          [Parameter(Mandatory=$true)][string]$ConfirmedPlanSha256)
    if (-not $Window.PSObject.Properties['LogState']) {
        $Window | Add-Member LogState 'NotStarted';$Window | Add-Member LogStart $null;$Window | Add-Member LogEnd $null;$Window | Add-Member LogCheck $null
    }
    if ($Window.LogState -cne 'NotStarted' -or $Window.ExecutionUncertain -or
        @($Window.NativeReceipts | Where-Object { $_.phase -ceq 'Migrate' }).Count -gt 0) { throw 'PUBLIC_BINLOG_REBASE_FORBIDDEN' }
    try {
        $Window.LogStart=Get-PublicBinlogSnapshot -Window $Window -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256
        $Window.LogState='Capturing'
    } catch { $Window.LogState='Rejected';throw }
}

function Complete-PublicLogObservation {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)][string]$PlanPath,
          [Parameter(Mandatory=$true)][string]$ConfirmedPlanSha256)
    if ($Window.LogState -cne 'Capturing' -or $Window.ExecutionUncertain) { throw 'PUBLIC_BINLOG_WINDOW_NOT_RECOVERABLE' }
    try {
        $proof=Read-PublicVerifiedPlan -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256
        $Window.LogEnd=Get-PublicBinlogSnapshot -Window $Window -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -StartFile $Window.LogStart.payload.coordinate.file
        $migrationTables=@()
        if ('1.23.0' -cin @($proof.Record.Payload.VersionPlan.pending)) {
            foreach($name in @('platform_identity_notice_event_intent','platform_identity_notice_recipient_receipt')) {
                if ($name -cnotin @($proof.Record.Payload.InitialMissingPublicTables)) { throw 'PUBLIC_BINLOG_MIGRATION_TABLE_INVALID' }
                $migrationTables+=@($name)
            }
        }
        if ('1.26.0' -cin @($proof.Record.Payload.VersionPlan.pending)) {
            if ('global_login_identity_coverage' -cnotin @($proof.Record.Payload.InitialMissingPublicTables)) { throw 'PUBLIC_BINLOG_MIGRATION_TABLE_INVALID' }
            $migrationTables+=@('global_login_identity_coverage')
        }
        if ('1.34.0' -cin @($proof.Record.Payload.VersionPlan.pending)) {
            if ('system_auxiliary_type_preset_version' -cnotin @($proof.Record.Payload.InitialMissingPublicTables)) { throw 'PUBLIC_BINLOG_MIGRATION_TABLE_INVALID' }
            $migrationTables+=@('system_auxiliary_type_preset_version')
        }
        $Window.LogCheck=Invoke-PublicBinlogTool -Window $Window -Proof $proof -Mode verify -InputObject ([ordered]@{start=$Window.LogStart;end=$Window.LogEnd;receipts=@($Window.NativeReceipts.ToArray() | Where-Object { $_.phase -cne 'Facts' });migrationTables=$migrationTables})
        $Window.LogState='Verified'
        return $Window.LogCheck
    } catch { $Window.LogState='Rejected';throw }
}

function Assert-PublicFactsShape {
    param([Parameter(Mandatory=$true)]$Facts)
    $names=@('tenant','fms_tenant_identity_registry','fms_tenant_lifecycle_fence','fms_tenant_code_lock','cross_tenant_assignment','cross_tenant_authorization')
    $empty='E3B0C44298FC1C149AFBF4C8996FB92427AE41E4649B934CA495991B7852B855'
    if (@($Facts.PSObject.Properties.Name).Count -ne 2 -or
        @($Facts.PSObject.Properties.Name | Where-Object { $_ -cnotin @('schemaVersion','tables') }).Count -ne 0 -or
        ($Facts.schemaVersion -isnot [int] -and $Facts.schemaVersion -isnot [long]) -or $Facts.schemaVersion -ne 1 -or
        @($Facts.tables.PSObject.Properties.Name).Count -ne 6 -or
        @($Facts.tables.PSObject.Properties.Name | Where-Object { $_ -cnotin $names }).Count -ne 0) { throw 'PUBLIC_FACTS_INVALID' }
    foreach($name in $names) {
        $fact=$Facts.tables.$name
        if (@($fact.PSObject.Properties.Name).Count -ne 4 -or
            @($fact.PSObject.Properties.Name | Where-Object { $_ -cnotin @('present','rows','sha256','autoIncrement') }).Count -ne 0 -or
            $fact.present -isnot [bool] -or ($fact.rows -isnot [int] -and $fact.rows -isnot [long]) -or $fact.rows -lt 0 -or
            $fact.sha256 -isnot [string] -or $fact.sha256 -cnotmatch '^[A-F0-9]{64}$') { throw 'PUBLIC_FACTS_INVALID' }
        if ($null -ne $fact.autoIncrement -and ($fact.autoIncrement -isnot [string] -or
            $fact.autoIncrement -cnotmatch '^[1-9][0-9]{0,19}$' -or
            [Numerics.BigInteger]::Parse($fact.autoIncrement,[Globalization.CultureInfo]::InvariantCulture) -gt [Numerics.BigInteger]::Parse('18446744073709551615'))) { throw 'PUBLIC_FACTS_INVALID' }
        if (($fact.rows -eq 0 -and $fact.sha256 -cne $empty) -or
            (-not $fact.present -and ($fact.rows -ne 0 -or $null -ne $fact.autoIncrement))) { throw 'PUBLIC_FACTS_INVALID' }
    }
}

function Start-PublicFactsObservation {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)][string]$PlanPath,
          [Parameter(Mandatory=$true)][string]$ConfirmedPlanSha256)
    if ($Window.ExclusiveAccessVerified -cne $true) { throw 'PUBLIC_FLYWAY_EXCLUSION_REQUIRED' }
    if (($Window.PSObject.Properties['FactsState'] -and $Window.FactsState -cne 'NotStarted') -or $Window.ExecutionUncertain -or
        @($Window.NativeReceipts | Where-Object { $_.phase -ceq 'Migrate' }).Count -gt 0) { throw 'PUBLIC_FACTS_REBASE_FORBIDDEN' }
    try {
        if ($Window.PlanSha256 -cne $ConfirmedPlanSha256) { throw 'PUBLIC_FLYWAY_WINDOW_PLAN_MISMATCH' }
        $proof=Read-PublicVerifiedPlan -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256
        $reply=Invoke-PublicFlywayAdapter -Window $Window -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -Mode Facts
        foreach($name in $reply.facts.tables.PSObject.Properties.Name) {
            $fact=$reply.facts.tables.$name
            if ($fact.present -ceq ($name -cin $proof.Record.Payload.InitialMissingPublicTables)) { throw 'PUBLIC_FACTS_INITIAL_MISMATCH' }
            if ($fact.present) {
                $initial=$proof.Record.Payload.InitialPublicWatermarks.PSObject.Properties[$name]
                if ($null -eq $initial -or ($null -eq $initial.Value) -ne ($null -eq $fact.autoIncrement) -or
                    ($null -ne $initial.Value -and [string]$initial.Value -cne $fact.autoIncrement)) { throw 'PUBLIC_FACTS_INITIAL_MISMATCH' }
            }
        }
        if ('1.2.0' -cin $proof.Record.Payload.VersionPlan.pending -and $reply.facts.tables.tenant.rows -ne 0) { throw 'PUBLIC_FACTS_LEGACY_TENANT_NOT_EMPTY' }
        $Window | Add-Member -Force FactsStartJson ($reply.facts | ConvertTo-Json -Depth 8 -Compress)
        $Window | Add-Member -Force FactsContext "$($Window.WindowId)/$ConfirmedPlanSha256/$($Window.ConnectionId)/$($Window.ServerUuid)"
        $Window | Add-Member -Force FactsState 'Capturing'
    } catch { $Window | Add-Member -Force FactsState 'Rejected';throw }
}

function Complete-PublicFactsObservation {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)][string]$PlanPath,
          [Parameter(Mandatory=$true)][string]$ConfirmedPlanSha256)
    if ($Window.FactsState -cne 'Capturing') { throw 'PUBLIC_FACTS_WINDOW_NOT_RECOVERABLE' }
    if ($Window.ExecutionUncertain -or $Window.ExclusiveAccessVerified -cne $true) {
        $Window.FactsState='Rejected';throw 'PUBLIC_FACTS_WINDOW_NOT_RECOVERABLE'
    }
    try {
        if ($Window.PlanSha256 -cne $ConfirmedPlanSha256 -or
            $Window.FactsContext -cne "$($Window.WindowId)/$ConfirmedPlanSha256/$($Window.ConnectionId)/$($Window.ServerUuid)") { throw 'PUBLIC_FACTS_WINDOW_CHANGED' }
        $proof=Read-PublicVerifiedPlan -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256
        $before=$Window.FactsStartJson | ConvertFrom-PublicInstallJson
        Assert-PublicFactsShape -Facts $before
        $reply=Invoke-PublicFlywayAdapter -Window $Window -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -Mode Facts
        foreach($name in $before.tables.PSObject.Properties.Name) {
            $original=$before.tables.$name;$current=$reply.facts.tables.$name
            if (-not $original.present) {
                if ($current.rows -ne 0 -or ($null -ne $current.autoIncrement -and
                    ($name -cnotin @('tenant','fms_tenant_identity_registry','cross_tenant_authorization') -or $current.autoIncrement -cne '1'))) { throw 'PUBLIC_FACTS_CHANGED' }
                continue
            }
            if (-not $current.present -or $original.rows -ne $current.rows -or $original.sha256 -cne $current.sha256) { throw 'PUBLIC_FACTS_CHANGED' }
            # 1.2只允许空旧目录移除自增属性；稳定身份登记水位始终逐字保留。
            $legacyChange=$name -ceq 'tenant' -and '1.2.0' -cin $proof.Record.Payload.VersionPlan.pending -and
                $original.rows -eq 0 -and $null -eq $current.autoIncrement
            if (-not $legacyChange -and $original.autoIncrement -cne $current.autoIncrement) { throw 'PUBLIC_FACTS_CHANGED' }
        }
        $Window | Add-Member -Force FactsEndJson ($reply.facts | ConvertTo-Json -Depth 8 -Compress)
        $Window.FactsState='Verified'
        return [pscustomobject]@{kind='PublicPreservationFacts';preserved=$true;before=$before;after=$reply.facts;standaloneRecoveryPermission=$false}
    } catch { $Window.FactsState='Rejected';throw }
}


function Get-PublicReadOnlyFailureStart {
    param($Payload)
    $applied=@($Payload.VersionPlan.applied)-join ',';$pending=@($Payload.VersionPlan.pending)
    if ($pending.Count -eq 0 -or '1.5.0' -cnotin $pending) { return '' }
    if ($applied -ceq '1.1.0' -and $pending[0] -ceq '1.2.0') { return 'Legacy11' }
    if ($applied -ceq '1.1.0,1.2.0,1.3.0' -and $pending[0] -ceq '1.4.0' -and
        $Payload.VersionPlan.baseline -is [bool] -and $Payload.VersionPlan.baseline -ceq $true -and
        $Payload.InitialMissingPublicTables -is [array] -and $Payload.InitialMissingPublicTables.Count -eq 0) { return 'Current13' }
    return ''
}

function Invoke-PublicFlywayAdapter {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)][string]$PlanPath,
          [Parameter(Mandatory=$true)][string]$ConfirmedPlanSha256,[ValidateSet('Preflight','ResetPreflight','Migrate','Facts','HandoffVerify','Prepare11','Prepare13','Seed13')][string]$Mode='Preflight',
          [switch]$TestReadOnlyFailureV15)
    if ($TestReadOnlyFailureV15 -and $Mode -cne 'Migrate') { throw 'PUBLIC_FLYWAY_TEST_MIGRATE_REQUIRED' }
    if ($root -cne 'F:\finance-system-1.0') { throw 'PUBLIC_INSTALL_WORKSPACE_INVALID' }
    if ($Window.State -cne 'Active' -or $Window.LockName -cne 'fms_public_install_finance_test') { throw 'PUBLIC_WINDOW_NOT_ACTIVE' }
    if ($Window.PlanSha256 -cne $ConfirmedPlanSha256) { throw 'PUBLIC_FLYWAY_WINDOW_PLAN_MISMATCH' }
    $preparation=$Mode -cin @('Prepare11','Prepare13','Seed13')
    $preparationState=if($Mode -ceq 'Seed13'){'Seeding'}else{'Cleared'}
    if ($preparation -and ($Window.ExclusiveAccessVerified -cne $true -or $Window.TestPreparationState -cne $preparationState)) { throw 'PUBLIC_FLYWAY_TEST_PREPARATION_REQUIRED' }
    if ($Mode -ceq 'Migrate' -and $Window.ExclusiveAccessVerified -cne $true) { throw 'PUBLIC_FLYWAY_EXCLUSION_REQUIRED' }
    if ($Mode -ceq 'Migrate' -and ($Window.FactsState -cne 'Capturing' -or $Window.LogState -cne 'Capturing' -or
        $Window.FactsContext -cne "$($Window.WindowId)/$ConfirmedPlanSha256/$($Window.ConnectionId)/$($Window.ServerUuid)" -or
        @($Window.NativeReceipts | Where-Object { $_.phase -ceq 'Migrate' }).Count -gt 0)) { throw 'PUBLIC_FLYWAY_OBSERVATION_REQUIRED' }
    $proof=Read-PublicVerifiedPlan -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256
    $fixtureReset=$proof.Record.Payload.PSObject.Properties['TestFixtureReset']
    if ($fixtureReset -or $Mode -ceq 'ResetPreflight') {
        if (-not $fixtureReset -or $fixtureReset.Value -cne 'FailedReadOnlyV15' -or $Mode -cne 'ResetPreflight' -or
            $Window.TestFixtureResetRequested -isnot [bool] -or $Window.TestFixtureResetRequested -cne $true -or
            $Window.ExclusiveAccessVerified -cne $true) { throw 'PUBLIC_INSTALL_TEST_FIXTURE_RESET_ONLY' }
    }
    if ($Mode -ceq 'Seed13' -and ($proof.Record.Payload.VersionPlan.baseline -isnot [bool] -or $proof.Record.Payload.VersionPlan.baseline -cne $true -or
        (@($proof.Record.Payload.VersionPlan.applied)-join ',') -cne '1.1.0,1.2.0,1.3.0' -or
        $proof.Record.Payload.InitialMissingPublicTables -isnot [array] -or $proof.Record.Payload.InitialMissingPublicTables.Count -ne 0)) { throw 'PUBLIC_FLYWAY_TEST_CURRENT_START_REQUIRED' }
    $failureStart=if($TestReadOnlyFailureV15){Get-PublicReadOnlyFailureStart -Payload $proof.Record.Payload}else{''}
    if ($TestReadOnlyFailureV15 -and -not $failureStart) { throw 'PUBLIC_FLYWAY_TEST_START_REQUIRED' }
    Assert-PublicMaintenanceWindow -Window $Window
    if (-not $Window.PSObject.Properties['NativeReceipts']) { $Window | Add-Member NativeReceipts ([Collections.Generic.List[object]]::new()) }
    if (-not $Window.PSObject.Properties['ExecutionUncertain']) { $Window | Add-Member ExecutionUncertain $false }
    if ($Window.ExecutionUncertain) { throw 'PUBLIC_FLYWAY_PRIOR_EXECUTION_UNCERTAIN' }
    $start=[Diagnostics.ProcessStartInfo]::new()
    $start.FileName=$proof.Record.Payload.PlanToolchain.JavaExecutable
    $start.WorkingDirectory=$root;$start.UseShellExecute=$false;$start.CreateNoWindow=$true
    $start.RedirectStandardInput=$true;$start.RedirectStandardOutput=$true;$start.RedirectStandardError=$true
    foreach($name in @('JAVA_TOOL_OPTIONS','JDK_JAVA_OPTIONS','_JAVA_OPTIONS','CLASSPATH')) { [void]$start.EnvironmentVariables.Remove($name) }
    $classpath=@($proof.Record.Payload.PlanToolchain.JavaClassPath | ForEach-Object { Join-Path $root $_ }) -join [IO.Path]::PathSeparator
    $nativeArguments=@('-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','--class-path',$classpath,'--source','21',
                      (Join-Path $PSScriptRoot 'java/PublicInstallMigration.java'),$Mode,$proof.Path,$proof.FileSha256,$ConfirmedPlanSha256,
                      $Window.ConnectionId.ToString([Globalization.CultureInfo]::InvariantCulture),$Window.ServerUuid)
    if ($Mode -cin @('Migrate','HandoffVerify') -and $Window.PSObject.Properties['RecoveryHandoffPath']) {
        $nativeArguments+=@('Handoff',$Window.RecoveryHandoffPath)
    }
    $crossAdoption=$Mode -ceq 'Migrate' -and $null -ne $Window.PSObject.Properties['CrossAdoption']
    if ($crossAdoption) {
        if ($Window.BackupState -cne 'Verified' -or $TestReadOnlyFailureV15 -or
            $Window.PSObject.Properties['RecoveryHandoffPath']) { throw 'PUBLIC_CROSS_ADOPTION_WINDOW_INVALID' }
        $inputFiles=$Window.CrossAdoption
        $nativeArguments+=@('CrossAdoption',$inputFiles.Manifest,$inputFiles.ConfirmedSha256,$inputFiles.Archive,
                            $Window.BackupReceipt.Path,$Window.BackupReceipt.Sha256,$Window.WindowId)
    }
    if ($TestReadOnlyFailureV15) { $nativeArguments+=@('ReadOnlyFailureV15') }
    $start.Arguments=($nativeArguments | ForEach-Object { ConvertTo-PublicNativeArgument -Value $_ }) -join ' '
    $process=$null;$started=$false;$validReceipt=$false;$reply=$null;$identityVerified=$false;$nativeSqlError=$null
    try {
        $secret=Get-LocalMySqlAdminSecret
        try { $start.EnvironmentVariables['MYSQL_PWD']=$secret;$process=Start-PublicMaintenanceClient -Start $start;$started=$true }
        finally { [void]$start.EnvironmentVariables.Remove('MYSQL_PWD');$secret=$null }
        $stdout=$process.StandardOutput.ReadToEndAsync();$stderr=$process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(900000)) { throw 'PUBLIC_FLYWAY_TIMEOUT' }
        $text=$stdout.GetAwaiter().GetResult();[void]$stderr.GetAwaiter().GetResult()
        if ($text.Length -gt 32768) { throw 'PUBLIC_FLYWAY_RECEIPT_INVALID' }
        try { $reply=$text | ConvertFrom-PublicInstallJson } catch { throw 'PUBLIC_FLYWAY_RECEIPT_INVALID' }
        $expectedFields=@('kind','success','phase','planSha256','guardConnectionId','serverUuid','connectionIds')
        $expectedFields+=if ($reply.success -ceq $true) { 'migrationsExecuted' } else { 'code' }
        if ($Mode -ceq 'Migrate' -and ('1.25.0' -cin $proof.Record.Payload.VersionPlan.pending -or
                '1.30.0' -cin $proof.Record.Payload.VersionPlan.pending)) {
            if ($null -eq $reply.PSObject.Properties['attemptPreserved'] -or $reply.attemptPreserved -cne $true) {
                $Window.ExecutionUncertain=$true;throw 'PUBLIC_ATTEMPT_PRESERVATION_UNPROVEN'
            }
            $expectedFields+='attemptPreserved'
        }
        if ($Mode -ceq 'Migrate' -and '1.25.0' -cin $proof.Record.Payload.VersionPlan.pending) {
            if ($null -eq $reply.PSObject.Properties['sessionPreserved'] -or $reply.sessionPreserved -cne $true) {
                $Window.ExecutionUncertain=$true;throw 'PUBLIC_SESSION_PRESERVATION_UNPROVEN'
            }
            $expectedFields+='sessionPreserved'
        }
        if ($reply.success -ceq $true -and $Mode -ceq 'Facts') { $expectedFields+='facts' }
        if ($reply.success -ceq $true -and $Mode -ceq 'HandoffVerify') {
            $expectedFields+=@('originalWriterConnections','originalGuardConnectionId','originalWindowId','originalSourcesPreserved')
        }
        if ($reply.success -ceq $true -and $Mode -ceq 'Seed13') { $expectedFields+='testFacts' }
        if ($reply.success -ceq $true -and $crossAdoption) { $expectedFields+='crossAdoption' }
        if ($TestReadOnlyFailureV15) { $expectedFields+='testFailure' }
        if ($TestReadOnlyFailureV15 -and $reply.PSObject.Properties['diagnostic']) { $expectedFields+='diagnostic' }
        if (@($reply.PSObject.Properties.Name).Count -ne $expectedFields.Count -or
            @($reply.PSObject.Properties.Name | Where-Object { $_ -cnotin $expectedFields }).Count -ne 0) { throw 'PUBLIC_FLYWAY_RECEIPT_INVALID' }
        foreach($name in @('kind','phase','planSha256','serverUuid')) {
            if ($reply.$name -isnot [string]) { throw 'PUBLIC_FLYWAY_RECEIPT_INVALID' }
        }
        if ($reply.kind -cne 'PublicFlyway' -or $reply.phase -cne $Mode -or $reply.planSha256 -cne $ConfirmedPlanSha256 -or
            $reply.success -isnot [bool] -or ($reply.guardConnectionId -isnot [int] -and $reply.guardConnectionId -isnot [long]) -or
            $reply.guardConnectionId -ne $Window.ConnectionId -or $reply.serverUuid -cne $Window.ServerUuid -or
            $reply.connectionIds -isnot [array] -or $reply.connectionIds.Count -gt 64) { throw 'PUBLIC_FLYWAY_RECEIPT_INVALID' }
        foreach($id in $reply.connectionIds) {
            if (($id -isnot [int] -and $id -isnot [long]) -or $id -le 0 -or $id -eq $Window.ConnectionId) { throw 'PUBLIC_FLYWAY_RECEIPT_INVALID' }
        }
        $expectedCount=if($Mode -ceq 'Prepare11'){1}elseif($Mode -ceq 'Prepare13'){3}else{0}
        if (@($reply.connectionIds | Select-Object -Unique).Count -ne $reply.connectionIds.Count -or
            ($reply.success -and ($process.ExitCode -ne 0 -or $reply.connectionIds.Count -eq 0 -or
            ($reply.migrationsExecuted -isnot [int] -and $reply.migrationsExecuted -isnot [long]) -or
            $reply.migrationsExecuted -lt 0 -or $reply.migrationsExecuted -gt 36 -or
            ($Mode -ceq 'Migrate' -and $reply.migrationsExecuted -ne @($proof.Record.Payload.VersionPlan.pending).Count) -or
            ($Mode -cne 'Migrate' -and $reply.migrationsExecuted -ne $expectedCount))) -or
            (-not $reply.success -and ($process.ExitCode -ne 1 -or $reply.code -isnot [string] -or $reply.code -cnotmatch '^PUBLIC_FLYWAY_[A-Z_]{1,80}$'))) { throw 'PUBLIC_FLYWAY_RECEIPT_INVALID' }
        $identityVerified=$true
        if ($reply.success -and $crossAdoption) {
            $adopted=$reply.crossAdoption
            if ($adopted -isnot [pscustomobject] -or @($adopted.PSObject.Properties.Name).Count -ne 4 -or
                @($adopted.PSObject.Properties.Name | Where-Object { $_ -cnotin @('manifestSha256','connectionId','relations','assignments') }).Count -ne 0 -or
                $adopted.manifestSha256 -isnot [string] -or $adopted.manifestSha256 -cne $inputFiles.ConfirmedSha256 -or
                $reply.connectionIds.Count -ne 1 -or ($adopted.connectionId -isnot [long] -and $adopted.connectionId -isnot [int]) -or
                $adopted.connectionId -ne $reply.connectionIds[0]) { throw 'PUBLIC_CROSS_ADOPTION_RECEIPT_INVALID' }
            foreach($key in @('relations','assignments')) {
                if (($adopted.$key -isnot [int] -and $adopted.$key -isnot [long]) -or $adopted.$key -lt 0) {
                    throw 'PUBLIC_CROSS_ADOPTION_RECEIPT_INVALID'
                }
            }
        }
        if ($TestReadOnlyFailureV15 -and $reply.PSObject.Properties['diagnostic']) {
            $errorMetadata=$reply.diagnostic
            if ($errorMetadata -isnot [pscustomobject] -or @($errorMetadata.PSObject.Properties.Name).Count -ne 4 -or
                @($errorMetadata.PSObject.Properties.Name | Where-Object { $_ -cnotin @('kind','sqlError','errorCode','sqlState') }).Count -ne 0 -or
                $errorMetadata.kind -isnot [string] -or $errorMetadata.kind -cne 'PublicFlywaySqlError' -or $errorMetadata.sqlError -isnot [bool] -or
                ($errorMetadata.errorCode -isnot [int] -and $errorMetadata.errorCode -isnot [long]) -or
                $errorMetadata.errorCode -lt 0 -or $errorMetadata.errorCode -gt 65535 -or
                $errorMetadata.sqlState -isnot [string] -or $errorMetadata.sqlState -cnotmatch '^(|[A-Z0-9]{5})$' -or
                (-not $errorMetadata.sqlError -and ($errorMetadata.errorCode -ne 0 -or $errorMetadata.sqlState -cne ''))) { throw 'PUBLIC_FLYWAY_RECEIPT_INVALID' }
            $nativeSqlError=[pscustomobject]@{kind='PublicFlywaySqlError';sqlError=$errorMetadata.sqlError;errorCode=$errorMetadata.errorCode;sqlState=$errorMetadata.sqlState}
        }
        if ($reply.success -and $Mode -ceq 'Facts') { Assert-PublicFactsShape -Facts $reply.facts }
        if ($reply.success -and $Mode -ceq 'HandoffVerify') {
            if ($reply.originalSourcesPreserved -isnot [bool] -or $reply.originalSourcesPreserved -cne $true -or
                ($reply.originalGuardConnectionId -isnot [int] -and $reply.originalGuardConnectionId -isnot [long]) -or
                $reply.originalGuardConnectionId -le 0 -or $reply.originalGuardConnectionId -eq $Window.ConnectionId -or
                $reply.originalWindowId -isnot [string] -or $reply.originalWindowId -cnotmatch '^[a-f0-9]{32}$' -or
                $reply.originalWriterConnections -isnot [array] -or $reply.originalWriterConnections.Count -eq 0 -or
                $reply.originalWriterConnections.Count -gt 64 -or
                @($reply.originalWriterConnections | Select-Object -Unique).Count -ne $reply.originalWriterConnections.Count) { throw 'PUBLIC_HANDOFF_VERIFY_INVALID' }
            foreach($id in $reply.originalWriterConnections) {
                if (($id -isnot [int] -and $id -isnot [long]) -or $id -le 0 -or $id -eq $Window.ConnectionId) { throw 'PUBLIC_HANDOFF_VERIFY_INVALID' }
            }
        }
        if ($Mode -ceq 'Seed13' -and $reply.success) {
            $seed=$reply.testFacts
            $fields=@('kind','synthetic','generatedId','watermarkBefore','watermarkAfter','registryRowsAdded','codeLockRowsAdded',
                'transactionCommitted','autoCommitRestored','existingBindingsVerified','originalHistoryVerified')
            if (-not $reply.success -or $null -eq $seed -or @($seed.PSObject.Properties.Name).Count -ne $fields.Count -or
                @($seed.PSObject.Properties.Name | Where-Object { $_ -cnotin $fields }).Count -ne 0 -or $seed.kind -isnot [string] -or
                $seed.kind -cne 'PublicInstallTestFacts') { throw 'PUBLIC_FLYWAY_TEST_FACTS_PROOF_INVALID' }
            foreach($name in @('synthetic','transactionCommitted','autoCommitRestored','existingBindingsVerified','originalHistoryVerified')) {
                if ($seed.$name -isnot [bool] -or $seed.$name -cne $true) { throw 'PUBLIC_FLYWAY_TEST_FACTS_PROOF_INVALID' }
            }
            foreach($name in @('registryRowsAdded','codeLockRowsAdded')) {
                if (($seed.$name -isnot [int] -and $seed.$name -isnot [long]) -or $seed.$name -ne 1) { throw 'PUBLIC_FLYWAY_TEST_FACTS_PROOF_INVALID' }
            }
            foreach($name in @('generatedId','watermarkBefore','watermarkAfter')) {
                if ($seed.$name -isnot [string] -or $seed.$name -cnotmatch '^[1-9][0-9]{0,18}$' -or
                    [Numerics.BigInteger]::Parse($seed.$name) -gt [long]::MaxValue) { throw 'PUBLIC_FLYWAY_TEST_FACTS_PROOF_INVALID' }
            }
            $id=[Numerics.BigInteger]::Parse($seed.generatedId);$before=[Numerics.BigInteger]::Parse($seed.watermarkBefore);$after=[Numerics.BigInteger]::Parse($seed.watermarkAfter)
            if ($id -lt [Numerics.BigInteger]::Parse('9007199254741999') -or $id -lt $before -or $after -lt ($id+[Numerics.BigInteger]1001) -or $after -lt $before) { throw 'PUBLIC_FLYWAY_TEST_FACTS_PROOF_INVALID' }
        }
        if ($TestReadOnlyFailureV15) {
            $test=$reply.testFailure
            $fields=@('kind','script','scriptSha256','expectedStatementLine','attempted','armed','cleanupVerified','connectionId',
                'legacyTransitionVerified','readOnlyBefore','readOnlyAfterArm','readOnlyAfterCleanup','statementIndex','statementLine','statementSha256','errorCode','sqlState')
            if ($failureStart -ceq 'Current13') { $fields+='current13StartVerified' }
            if ($null -eq $test -or @($test.PSObject.Properties.Name).Count -ne $fields.Count -or
                @($test.PSObject.Properties.Name | Where-Object { $_ -cnotin $fields }).Count -ne 0) { throw 'PUBLIC_FLYWAY_TEST_PROOF_INVALID' }
            foreach($name in @('attempted','armed','cleanupVerified')) {
                if ($test.$name -isnot [bool] -or $test.$name -cne $true) { throw 'PUBLIC_FLYWAY_TEST_PROOF_INVALID' }
            }
            if ($test.legacyTransitionVerified -isnot [bool] -or $test.legacyTransitionVerified -cne ($failureStart -cne 'Current13') -or
                ($failureStart -ceq 'Current13' -and ($test.current13StartVerified -isnot [bool] -or $test.current13StartVerified -cne $true))) { throw 'PUBLIC_FLYWAY_TEST_PROOF_INVALID' }
            foreach($name in @('expectedStatementLine','connectionId','readOnlyBefore','readOnlyAfterArm','readOnlyAfterCleanup','statementIndex','statementLine','errorCode')) {
                if ($test.$name -isnot [int] -and $test.$name -isnot [long]) { throw 'PUBLIC_FLYWAY_TEST_PROOF_INVALID' }
            }
            foreach($name in @('kind','script','scriptSha256','statementSha256','sqlState')) {
                if ($test.$name -isnot [string]) { throw 'PUBLIC_FLYWAY_TEST_PROOF_INVALID' }
            }
            $scriptPath=[IO.Path]::GetFullPath((Join-Path ($proof.Record.Payload.Package.Location.Substring(11)) 'V1_5_0__system_report_templates.sql'))
            $rootPrefix=$root.TrimEnd('\','/')+[IO.Path]::DirectorySeparatorChar
            if (-not $scriptPath.StartsWith($rootPrefix,[StringComparison]::OrdinalIgnoreCase)) { throw 'PUBLIC_FLYWAY_TEST_PROOF_INVALID' }
            $scriptKey=$scriptPath.Substring($rootPrefix.Length).Replace('\','/')
            $scriptInput=$proof.Record.Payload.InputSha256.PSObject.Properties[$scriptKey]
            if ($reply.success -or $reply.code -cne 'PUBLIC_FLYWAY_EXECUTION_FAILED' -or $test.kind -cne 'ReadOnlyFailureV15' -or
                $test.script -cne 'V1_5_0__system_report_templates.sql' -or $test.scriptSha256 -cnotmatch '^[A-F0-9]{64}$' -or
                $null -eq $scriptInput -or $test.scriptSha256 -cne $scriptInput.Value -or
                $test.statementSha256 -cnotmatch '^[A-F0-9]{64}$' -or $test.connectionId -notin $reply.connectionIds -or
                $test.readOnlyBefore -ne 0 -or $test.readOnlyAfterArm -ne 1 -or $test.readOnlyAfterCleanup -ne 0 -or
                $test.statementIndex -ne 1 -or $test.expectedStatementLine -le 0 -or $test.statementLine -ne $test.expectedStatementLine -or
                $test.errorCode -ne 1792 -or $test.sqlState -cne '25006') { throw 'PUBLIC_FLYWAY_TEST_PROOF_INVALID' }
            $Window | Add-Member TestFailure $test
            $reply.PSObject.Properties.Remove('testFailure')
            $reply.PSObject.Properties.Remove('diagnostic')
        }
        if ($reply.PSObject.Properties['attemptPreserved']) { $reply.PSObject.Properties.Remove('attemptPreserved') }
        if ($reply.PSObject.Properties['sessionPreserved']) { $reply.PSObject.Properties.Remove('sessionPreserved') }
        if (-not $preparation -and $Mode -cne 'HandoffVerify') { $Window.NativeReceipts.Add($reply) }
        $validReceipt=$true
        Assert-PublicMaintenanceWindow -Window $Window
        if (-not $reply.success) { throw $reply.code }
        return $reply
    } catch {
        if ($started -and -not $validReceipt) { $Window.ExecutionUncertain=$true }
        $code=$_.Exception.Message
        if ($TestReadOnlyFailureV15 -and $started -and -not $validReceipt) {
            $diagnostic=[ordered]@{kind='PublicInstallNativeFailureDiagnostic';adapterCode=$(if($code -cmatch '^PUBLIC_[A-Z_]+$'){$code}else{'PUBLIC_FLYWAY_ADAPTER_FAILED'});nativeIdentityVerified=$identityVerified}
            if ($identityVerified) {
                if ($reply.code -is [string] -and $reply.code -cmatch '^PUBLIC_FLYWAY_[A-Z_]{1,80}$') { $diagnostic.nativeCode=$reply.code }
                $diagnostic.faultFieldCount=if($reply.testFailure -is [pscustomobject]){@($reply.testFailure.PSObject.Properties.Name).Count}else{0}
                foreach($name in @('attempted','armed','cleanupVerified','legacyTransitionVerified')) {
                    if ($reply.testFailure.$name -is [bool]) { $diagnostic[$name]=$reply.testFailure.$name }
                }
                foreach($name in @('expectedStatementLine','statementLine')) {
                    $value=$reply.testFailure.$name
                    if (($value -is [int] -or $value -is [long]) -and $value -gt 0 -and $value -le 1000000) { $diagnostic[$name]=$value }
                }
                if ($null -ne $nativeSqlError) { $diagnostic.nativeSqlError=$nativeSqlError }
            }
            $Window | Add-Member -NotePropertyName NativeFailureDiagnostic -NotePropertyValue ([pscustomobject]$diagnostic) -Force
        }
        if ($code -cmatch '^PUBLIC_[A-Z_]+$') { throw $code }
        throw 'PUBLIC_FLYWAY_ADAPTER_FAILED'
    } finally {
        [void]$start.EnvironmentVariables.Remove('MYSQL_PWD')
        if ($null -ne $process) {
            try { Close-TestMySqlClientProcess -Process $process -Started $started }
            catch { $Window.ExecutionUncertain=$true;throw 'PUBLIC_FLYWAY_ADAPTER_CLEANUP_FAILED' }
        }
    }
}

function Assert-PublicInstallEnvironment {
    $null=Get-Content -LiteralPath (Join-Path $root 'docs-dev/runtime/current-environment-checklist.md') -Encoding UTF8 -ErrorAction Stop
    $null=@(& (Join-Path $PSScriptRoot 'status-env.ps1') 6>&1)
    if (@(Get-NetTCPConnection -State Listen -ErrorAction Stop | Where-Object { $_.LocalPort -in @(15173,18080) }).Count -gt 0) { throw 'PUBLIC_INSTALL_TEST_SERVICES_RUNNING' }
}

function Get-PublicControlProcessIds {
    param($Window,[object[]]$Processes)
    if ($null -eq $Window.PSObject.Properties['ControlProcessEvidence']) { return @() }
    $e=$Window.ControlProcessEvidence
    $fields=@('kind','schemaVersion','goalId','planSha256','processes')
    $rowFields=@('processId','createdUtc','executablePath','scriptPath','parentId','parentCreatedUtc','parentExecutablePath','hostId','hostCreatedUtc','hostExecutablePath')
    foreach($name in @('kind','goalId','planSha256')) {
        if ($e.$name -isnot [string]) { throw 'PUBLIC_INSTALL_CONTROL_EVIDENCE_INVALID' }
    }
    if (@($e.PSObject.Properties.Name).Count -ne $fields.Count -or @($e.PSObject.Properties.Name | Where-Object { $_ -cnotin $fields }).Count -or
        $e.kind -cne 'PublicInstallControlProcesses' -or ($e.schemaVersion -isnot [int] -and $e.schemaVersion -isnot [long]) -or $e.schemaVersion -ne 1 -or
        $Window.ControlGoalId -isnot [string] -or $Window.ControlGoalId -cnotmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$' -or $e.goalId -cne $Window.ControlGoalId -or
        $Window.PlanSha256 -isnot [string] -or $e.planSha256 -cnotmatch '^[A-F0-9]{64}$' -or $e.planSha256 -cne $Window.PlanSha256 -or
        $e.processes -isnot [array] -or $e.processes.Count -ne 2) { throw 'PUBLIC_INSTALL_CONTROL_EVIDENCE_INVALID' }
    $ids=[Collections.Generic.HashSet[long]]::new();$byId=@{}
    foreach($p in $Processes) { $byId[[long]$p.ProcessId]=$p }
    foreach($row in $e.processes) {
        if (@($row.PSObject.Properties.Name).Count -ne $rowFields.Count -or @($row.PSObject.Properties.Name | Where-Object { $_ -cnotin $rowFields }).Count) { throw 'PUBLIC_INSTALL_CONTROL_EVIDENCE_INVALID' }
        foreach($name in @('processId','parentId','hostId')) {
            if (($row.$name -isnot [int] -and $row.$name -isnot [long]) -or $row.$name -le 0) { throw 'PUBLIC_INSTALL_CONTROL_EVIDENCE_INVALID' }
        }
        foreach($name in @('createdUtc','executablePath','scriptPath','parentCreatedUtc','parentExecutablePath','hostCreatedUtc','hostExecutablePath')) {
            if ($row.$name -isnot [string] -or [string]::IsNullOrWhiteSpace($row.$name)) { throw 'PUBLIC_INSTALL_CONTROL_EVIDENCE_INVALID' }
        }
        if (-not $ids.Add([long]$row.processId)) { throw 'PUBLIC_INSTALL_CONTROL_EVIDENCE_INVALID' }
    }
    if ((@($e.processes | ForEach-Object { [IO.Path]::GetFileName($_.scriptPath) } | Sort-Object) -join ',') -cne 'kernel.js,trusted-worker.js' -or
        @($e.processes | ForEach-Object { [IO.Path]::GetDirectoryName($_.scriptPath) } | Select-Object -Unique).Count -ne 1 -or
        @($e.processes.parentId | Select-Object -Unique).Count -ne 1 -or @($e.processes.hostId | Select-Object -Unique).Count -ne 1) { throw 'PUBLIC_INSTALL_CONTROL_EVIDENCE_INVALID' }
    try {
        foreach($row in $e.processes) {
            $p=$byId[[long]$row.processId];$parent=$byId[[long]$row.parentId];$hostProcess=$byId[[long]$row.hostId]
            foreach($pair in @(@($p,'createdUtc','executablePath'),@($parent,'parentCreatedUtc','parentExecutablePath'),@($hostProcess,'hostCreatedUtc','hostExecutablePath'))) {
                if ($null -eq $pair[0] -or $pair[0].CreationDate.ToUniversalTime().ToString('o') -cne $row.($pair[1]) -or
                    $pair[0].ExecutablePath -ine $row.($pair[2])) { throw 'PUBLIC_INSTALL_CONTROL_CONTEXT_CHANGED' }
            }
            $scripts=@([regex]::Matches($p.CommandLine,'(?i)[A-Z]:[\\/][^"\r\n]*?[.](?:mjs|cjs|js)(?=["\s]|$)') | ForEach-Object { $_.Value })
            if ($p.Name -ine 'node.exe' -or $parent.Name -ine 'node_repl.exe' -or $hostProcess.Name -ine 'codex.exe' -or
                $p.ParentProcessId -ne $row.parentId -or $parent.ParentProcessId -ne $row.hostId -or
                $scripts.Count -ne 1 -or $scripts[0] -ine $row.scriptPath -or $p.ExecutablePath -imatch ([regex]::Escape($root)) -or
                $p.CommandLine -imatch (([regex]::Escape($root))+'[\\/]|finance_test|start-test[.]ps1|spring[.]profiles[.]active[=: ]+test')) { throw 'PUBLIC_INSTALL_CONTROL_CONTEXT_CHANGED' }
            $ancestor=[long]$PID;$found=$false
            foreach($depth in 1..8) {
                if ($ancestor -eq $row.hostId) { $found=$true;break }
                if (-not $byId.ContainsKey($ancestor)) { break };$ancestor=[long]$byId[$ancestor].ParentProcessId
            }
            if (-not $found) { throw 'PUBLIC_INSTALL_CONTROL_CONTEXT_CHANGED' }
        }
        if (@(Get-NetTCPConnection -ErrorAction Stop | Where-Object { $ids.Contains([long]$_.OwningProcess) -and $_.RemotePort -eq 3306 }).Count) { throw 'PUBLIC_INSTALL_CONTROL_CONTEXT_CHANGED' }
    } catch { throw 'PUBLIC_INSTALL_CONTROL_CONTEXT_CHANGED' }
    return @($ids)
}

function Assert-PublicWriterExclusion {
    param($Window,[switch]$ConfirmedQuietWindow,[switch]$AllowIdleEmptyEventScheduler)
    $Window.ExclusiveAccessVerified=$false
    if (-not $ConfirmedQuietWindow) { throw 'PUBLIC_INSTALL_QUIET_REQUIRED' }
    Assert-PublicMaintenanceWindow -Window $Window
    $own=@($PID,$Window.Process.Id)
    $project=[regex]::Escape($root)
    $matchesProject={param($value) $value -and ($value -imatch $project -or $value -imatch 'finance_test|start-test[.]ps1|spring[.]profiles[.]active[=: ]+test')}
    $processes=@(Get-CimInstance Win32_Process -Property ProcessId,ParentProcessId,Name,CreationDate,CommandLine,ExecutablePath -ErrorAction Stop)
    $controlIds=@(Get-PublicControlProcessIds -Window $Window -Processes $processes)
    foreach($process in $processes) {
        if ($process.ProcessId -in $own -or $process.ProcessId -in $controlIds) { continue }
        if ((& $matchesProject $process.CommandLine) -or (& $matchesProject $process.ExecutablePath)) {
            if ($process.CommandLine -imatch 'spring[.]profiles[.]active[=: ]+dev' -and $process.CommandLine -inotmatch 'finance_test') { continue }
            throw 'PUBLIC_INSTALL_WRITER_PROCESS_RUNNING'
        }
    }
    foreach($task in @(Get-ScheduledTask -ErrorAction Stop)) {
        if ([string]$task.State -ceq 'Disabled') { continue }
        foreach($action in @($task.Actions)) {
            if ((& $matchesProject ([Environment]::ExpandEnvironmentVariables([string]$action.Execute))) -or
                (& $matchesProject ([Environment]::ExpandEnvironmentVariables([string]$action.Arguments)))) { throw 'PUBLIC_INSTALL_WRITER_TASK_ENABLED' }
        }
    }
    foreach($service in @(Get-CimInstance Win32_Service -Property State,PathName -ErrorAction Stop)) {
        if ($service.State -cne 'Stopped' -and (& $matchesProject $service.PathName)) { throw 'PUBLIC_INSTALL_WRITER_SERVICE_RUNNING' }
    }
    $quiet=@(Invoke-PublicBackupPhase -Window $Window -PlanPath '' -ConfirmedPlanSha256 $Window.PlanSha256 -Phase Quiet -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler)
    if ($quiet.Count -ne 1 -or $quiet[0] -cne 'PUBLIC_QUIET_WINDOW_OK') { throw 'PUBLIC_INSTALL_QUIET_UNVERIFIED' }
    Assert-PublicMaintenanceWindow -Window $Window
    # 明确停写声明涵盖人工及其他入口；本机清查和会话采样只是该声明的必要现场核验。
    $Window | Add-Member -Force WriterExclusion ([pscustomobject]@{windowId=$Window.WindowId;planSha256=$Window.PlanSha256;
        guardConnectionId=$Window.ConnectionId;serverUuid=$Window.ServerUuid;quietWindowConfirmed=$true;localChecksPassed=$true;controlProcessIds=$controlIds;checkedUtc=[DateTime]::UtcNow.ToString('o')})
    $Window.ExclusiveAccessVerified=$true
}

function Assert-PublicInstallState {
    param($Window,[Parameter(Mandatory=$true)]$Proof,[ValidateSet('Application','Before','After')][string]$Phase)
    $observed=$null
    if ($Phase -cne 'Application') {
        Assert-PublicMaintenanceWindow -Window $Window
        $observed=(& {
            . (Join-Path $PSScriptRoot 'public-install-inspection.ps1')
            Get-TestPublicInstallMetadata -PublicNames $Proof.Record.Payload.Catalog.PublicNames -ReadAdministrativeRows {
                param($Sql)
                return (Invoke-PublicWindowQuery -Window $Window -Sql $Sql -MaximumLength 1048576 -RawJson)
            }
        }) | ConvertFrom-PublicInstallJson
    }
    $start=[Diagnostics.ProcessStartInfo]::new();$start.FileName=$Proof.Record.Payload.PlanToolchain.PythonExecutable
    $verifier=Join-Path $PSScriptRoot 'public-install-plan-verifier.py'
    if ((Get-FileHash -LiteralPath $verifier -Algorithm SHA256).Hash -cne $Proof.Record.Payload.InputSha256.'scripts/public-install-plan-verifier.py') { throw 'PUBLIC_INSTALL_TOOL_CHANGED' }
    if ((Get-FileHash -LiteralPath $start.FileName -Algorithm SHA256).Hash -cne $Proof.Record.Payload.PlanToolchain.PythonSha256) { throw 'PUBLIC_INSTALL_TOOL_CHANGED' }
    $start.WorkingDirectory=$root;$start.UseShellExecute=$false;$start.CreateNoWindow=$true
    $start.RedirectStandardInput=$true;$start.RedirectStandardOutput=$true;$start.RedirectStandardError=$true
    $start.StandardOutputEncoding=[Text.UTF8Encoding]::new($false);$start.StandardErrorEncoding=[Text.UTF8Encoding]::new($false)
    foreach($name in @('MYSQL_PWD','PYTHONPATH','PYTHONHOME','PYTHONSTARTUP','PYTHONINSPECT')) { [void]$start.EnvironmentVariables.Remove($name) }
    $start.Arguments=(@('-I','-B',$verifier,'--plan',$Proof.Path,'--plan-sha256',$Proof.Record.PlanSha256,'--state',$Phase) | ForEach-Object { ConvertTo-PublicNativeArgument -Value $_ }) -join ' '
    $inputText=if ($null -ne $observed) { $observed | ConvertTo-Json -Depth 30 -Compress } else { '' }
    if ([Text.Encoding]::UTF8.GetByteCount($inputText) -gt 1048576) { throw 'PUBLIC_LIVE_OBSERVATION_TOO_LARGE' }
    $process=$null
    try {
        $process=Start-PublicMaintenanceClient -Start $start
        $stdout=$process.StandardOutput.ReadToEndAsync();$stderr=$process.StandardError.ReadToEndAsync()
        Write-PublicUtf8Input -Process $process -Value $inputText
        if (-not $process.WaitForExit(120000)) { throw 'PUBLIC_INSTALL_STATE_TIMEOUT' }
        $text=$stdout.GetAwaiter().GetResult();[void]$stderr.GetAwaiter().GetResult()
        if ($text.Length -gt 32768) { throw 'PUBLIC_INSTALL_STATE_RESULT_INVALID' }
        if ($process.ExitCode -ne 0) {
            $code=$text.Trim();if ($code -cmatch '^PUBLIC_[A-Z_]+$') { throw $code };throw 'PUBLIC_INSTALL_STATE_REJECTED'
        }
        $reply=$text|ConvertFrom-PublicInstallJson
        if (@($reply.PSObject.Properties.Name).Count -ne 4 -or $reply.kind -cne 'PublicInstallState' -or $reply.phase -cne $Phase -or
            $reply.success -isnot [bool] -or -not $reply.success -or $reply.planSha256 -cne $Proof.Record.PlanSha256 -or
            (Get-FileHash -LiteralPath $verifier -Algorithm SHA256).Hash -cne $Proof.Record.Payload.InputSha256.'scripts/public-install-plan-verifier.py') { throw 'PUBLIC_INSTALL_STATE_RESULT_INVALID' }
        if ($Phase -cne 'Application') { Assert-PublicMaintenanceWindow -Window $Window }
    } finally { if ($null -ne $process) { Close-TestMySqlClientProcess -Process $process -Started $true } }
}

function Get-PublicPreparationKeepFacts {
    param($Window,$Proof)
    & {
        . (Join-Path $PSScriptRoot 'backup-test-database.ps1')
        $clientIsolationDirectory=$Window.PrivateDirectory
        Assert-PrivateBackupDirectory -Directory $clientIsolationDirectory
        $keep=@($Proof.Record.Payload.Objects.Keep)
        $schema=Get-DatabaseSchemaSha256 -TableNames $keep
        if ($schema -cne $Proof.Record.Payload.Objects.KeepSchemaSha256) { throw 'PUBLIC_INSTALL_TEST_KEEP_CHANGED' }
        $digest=Get-DatabaseDigest -TableNames $keep -DigestSchemaVersion 5
        [pscustomobject]@{keepDigest=$digest;keepSchemaSha256=$schema;tables=@(Get-DatabaseTableNames)}
    }
}

function Invoke-PublicTestDrop {
    param($Window,[string]$Table)
    if ($Window.State -cne 'Active' -or $Window.ExclusiveAccessVerified -cne $true -or $Window.TestPreparationState -cne 'Clearing' -or
        $Table -cnotmatch '^[a-z][a-z0-9_]{0,63}$' -or $Table -cnotin $Window.TestPreparationObjects) { throw 'PUBLIC_INSTALL_TEST_RESET_SCOPE_INVALID' }
    try {
        if ($Window.Process.HasExited) { throw 'CLIENT_EXITED' }
        $sql='DROP TABLE IF EXISTS `finance_test`.`'+$Table+'`;SELECT JSON_OBJECT(''removed'','''+$Table+''',''connection_id'',CONNECTION_ID(),''owner'',IS_USED_LOCK(''fms_public_install_finance_test''));'
        $Window.Process.StandardInput.WriteLine($sql);$Window.Process.StandardInput.Flush()
        $read=$Window.Process.StandardOutput.ReadLineAsync()
        if (-not $read.Wait(300000)) { throw 'CLIENT_TIMEOUT' }
        $line=$read.GetAwaiter().GetResult()
        if ([string]::IsNullOrEmpty($line) -or $line.Length -gt 4096 -or $Window.Process.HasExited) { throw 'CLIENT_CLOSED' }
        $reply=$line | ConvertFrom-PublicInstallJson
        if (@($reply.PSObject.Properties.Name).Count -ne 3 -or $reply.removed -isnot [string] -or $reply.removed -cne $Table -or
            ($reply.connection_id -isnot [int] -and $reply.connection_id -isnot [long]) -or ($reply.owner -isnot [int] -and $reply.owner -isnot [long]) -or
            $reply.connection_id -ne $Window.ConnectionId -or $reply.owner -ne $Window.ConnectionId) { throw 'CLIENT_IDENTITY_CHANGED' }
    } catch { $Window.State='Faulted';$Window.ExecutionUncertain=$true;throw 'PUBLIC_INSTALL_TEST_RESET_FAILED' }
}

function Invoke-PublicTestStart {
    param($Window,$Proof,[ValidateSet('Empty','1.1','1.3','Current1.3')][string]$TestStart='Empty',[switch]$ConfirmedTestReset)
    if ($TestStart -ieq 'Current1.3') { $TestStart='Current1.3' }
    elseif ($TestStart -ieq 'Empty') { $TestStart='Empty' }
    if (-not $ConfirmedTestReset) { throw 'PUBLIC_INSTALL_TEST_RESET_REQUIRED' }
    $fixtureReset=$Proof.Record.Payload.PSObject.Properties['TestFixtureReset']
    if ($fixtureReset -and ($fixtureReset.Value -cne 'FailedReadOnlyV15' -or $TestStart -ine 'Empty' -or
        $Window.TestFixtureResetRequested -cne $true)) { throw 'PUBLIC_INSTALL_TEST_FIXTURE_RESET_ONLY' }
    if ($Window.State -cne 'Active' -or $Window.ExclusiveAccessVerified -cne $true -or $Window.ExecutionUncertain) { throw 'PUBLIC_INSTALL_TEST_EXCLUSION_REQUIRED' }
    if ($Window.PSObject.Properties['TestPreparationState']) { throw 'PUBLIC_INSTALL_TEST_RESET_RETRY_FORBIDDEN' }
    $preflightPhase=if($fixtureReset){'ResetPreflight'}else{'Preflight'}
    if (@($Window.NativeReceipts | Where-Object { $_.phase -ceq $preflightPhase -and $_.success -ceq $true -and
        $_.planSha256 -ceq $Window.PlanSha256 -and $_.guardConnectionId -eq $Window.ConnectionId -and $_.serverUuid -ceq $Window.ServerUuid }).Count -ne 1) { throw 'PUBLIC_INSTALL_TEST_PREFLIGHT_REQUIRED' }
    if ($Window.BackupState -isnot [string] -or $Window.BackupState -cne 'Verified' -or $null -eq $Window.BackupReceipt -or
        $Window.BackupReceipt.WindowId -cne $Window.WindowId -or $Window.BackupReceipt.Sha256 -isnot [string] -or
        $Window.BackupReceipt.Sha256 -cnotmatch '^[A-F0-9]{64}$' -or
        (Get-FileHash -LiteralPath $Window.BackupReceipt.Path -Algorithm SHA256).Hash -cne $Window.BackupReceipt.Sha256) { throw 'PUBLIC_INSTALL_TEST_BACKUP_REQUIRED' }
    $catalog=Get-Content -LiteralPath (Join-Path $root 'sql/tenant-table-catalog.json') -Raw -Encoding utf8 | ConvertFrom-PublicInstallJson
    $expected=@($catalog.tables | Where-Object ownership -CEQ 'public' | ForEach-Object name)+'flyway_schema_history'
    $objects=@($Proof.Record.Payload.Objects.Create)
    if ($expected.Count -lt 2 -or $objects.Count -ne $expected.Count -or
        @($expected | Select-Object -Unique).Count -ne $expected.Count -or
        @($objects | Select-Object -Unique).Count -ne $expected.Count -or
        @($objects | Where-Object { $_ -isnot [string] -or $_ -cnotmatch '^[a-z][a-z0-9_]{0,63}$' }).Count -ne 0 -or
        (($objects|Sort-Object)-join ',') -cne (($expected|Sort-Object)-join ',')) { throw 'PUBLIC_INSTALL_TEST_RESET_SCOPE_INVALID' }
    $current=$TestStart -ceq 'Current1.3'
    if ($current -and ($Proof.Record.Payload.VersionPlan.baseline -isnot [bool] -or $Proof.Record.Payload.VersionPlan.baseline -cne $true -or
        (@($Proof.Record.Payload.VersionPlan.applied)-join ',') -cne '1.1.0,1.2.0,1.3.0' -or
        $Proof.Record.Payload.InitialMissingPublicTables -isnot [array] -or $Proof.Record.Payload.InitialMissingPublicTables.Count -ne 0)) { throw 'PUBLIC_INSTALL_TEST_CURRENT_START_REQUIRED' }
    Assert-PublicMaintenanceWindow -Window $Window
    $before=Get-PublicPreparationKeepFacts -Window $Window -Proof $Proof
    if (((@($before.tables)|Sort-Object)-join ',') -cne ((@($Proof.Record.Payload.Objects.ExistingTables)|Sort-Object)-join ',')) { throw 'PUBLIC_INSTALL_TEST_INVENTORY_CHANGED' }
    $Window | Add-Member TestPreparationObjects $objects
    $Window | Add-Member TestPreparationState $(if($current){'Seeding'}else{'Clearing'})
    try {
        $removed=@()
        if (-not $current) { foreach($name in ($objects|Sort-Object)) {
            Assert-PublicMaintenanceWindow -Window $Window
            Invoke-PublicTestDrop -Window $Window -Table $name
        };$removed=$objects;$Window.TestPreparationState='Cleared' }
        $native=$null
        if ($TestStart -cne 'Empty') {
            $mode=if($current){'Seed13'}elseif($TestStart -ceq '1.1'){'Prepare11'}else{'Prepare13'}
            $native=Invoke-PublicFlywayAdapter -Window $Window -PlanPath $Proof.Path -ConfirmedPlanSha256 $Window.PlanSha256 -Mode $mode
        }
        Assert-PublicMaintenanceWindow -Window $Window
        $after=Get-PublicPreparationKeepFacts -Window $Window -Proof $Proof
        $tables=@(if($current){$Proof.Record.Payload.Objects.ExistingTables}else{$Proof.Record.Payload.Objects.Keep})
        if ($TestStart -ceq '1.1') { $tables+=@('tenant','flyway_schema_history') }
        if ($TestStart -ceq '1.3') { $tables+=$objects }
        if ($before.keepDigest -cne $after.keepDigest -or $before.keepSchemaSha256 -cne $after.keepSchemaSha256 -or
            ((@($after.tables)|Sort-Object)-join ',') -cne (($tables|Sort-Object)-join ',')) { throw 'PUBLIC_INSTALL_TEST_KEEP_CHANGED' }
        $Window.TestPreparationState='Prepared'
        return [pscustomobject]@{prepared=$true;testStart=$TestStart;removedObjects=$removed;keepTableCount=@($Proof.Record.Payload.Objects.Keep).Count;nativeReceipt=$native}
    } catch { $Window.TestPreparationState='Failed';$Window.ExecutionUncertain=$true;throw }
}

function Invoke-PublicInstallController {
    param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$PlanPath,[Parameter(Mandatory=$true)][AllowEmptyString()][string]$ConfirmedPlanSha256,
          [switch]$ConfirmedInstall,[switch]$ConfirmedQuietWindow,[switch]$ConfirmedRecovery,[switch]$AllowIdleEmptyEventScheduler,[switch]$TestReadOnlyFailureV15,
          [ValidateSet('','Empty','1.1','1.3','Current1.3')][string]$PrepareTestStart='',[switch]$ConfirmedTestReset,
          [string]$GoalId='',[psobject]$ControlProcessEvidence=$null,[string]$CrossAdoptionManifestPath='',
          [string]$CrossAdoptionArchivePath='',[string]$ConfirmedCrossAdoptionSha256='')
    $window=$null;$recoverable=$false;$phase='Input'
    $result=[ordered]@{kind='PublicInstallExecution';success=$false;planSha256=$ConfirmedPlanSha256;migrationsExecuted=0;
        backupReceipt=$null;recovery=$null;facts=$null;log=$null;writerChecks=[Collections.Generic.List[object]]::new();maintenanceWindowOpened=$false;maintenanceWindowClosed=$false}
    try {
        if ($PrepareTestStart -and -not $ConfirmedTestReset) { throw 'PUBLIC_INSTALL_TEST_RESET_REQUIRED' }
        if ($PrepareTestStart -and ($TestReadOnlyFailureV15 -or $ConfirmedRecovery)) { throw 'PUBLIC_INSTALL_TEST_MODE_CONFLICT' }
        if (-not $ConfirmedInstall) { throw 'PUBLIC_INSTALL_AUTHORIZATION_REQUIRED' }
        if (-not $ConfirmedQuietWindow) { throw 'PUBLIC_INSTALL_QUIET_REQUIRED' }
        if ($TestReadOnlyFailureV15 -and -not $ConfirmedRecovery) { throw 'PUBLIC_INSTALL_TEST_RECOVERY_REQUIRED' }
        if (($null -ne $ControlProcessEvidence) -and $GoalId -cnotmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$') { throw 'PUBLIC_INSTALL_CONTROL_EVIDENCE_INVALID' }
        $proof=Read-PublicVerifiedPlan -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256
        $crossInput=$null
        if ($CrossAdoptionManifestPath -or $CrossAdoptionArchivePath -or $ConfirmedCrossAdoptionSha256) {
            $appliedVersions = @($proof.Record.Payload.VersionPlan.applied)
            if ($PrepareTestStart -or $TestReadOnlyFailureV15 -or -not $CrossAdoptionManifestPath -or -not $CrossAdoptionArchivePath -or
                $ConfirmedCrossAdoptionSha256 -cnotmatch '^[A-F0-9]{64}$' -or @($proof.Record.Payload.VersionPlan.pending).Count -ne 0 -or
                $appliedVersions.Count -notin @(32,33,34,35,36) -or $appliedVersions[-1] -cne ("1.{0}.0" -f $appliedVersions.Count)) {
                throw 'PUBLIC_CROSS_ADOPTION_INPUT_INVALID'
            }
            $manifest=[IO.Path]::GetFullPath($CrossAdoptionManifestPath);$archive=[IO.Path]::GetFullPath($CrossAdoptionArchivePath)
            if ($manifest -ieq $archive) { throw 'PUBLIC_CROSS_ADOPTION_INPUT_INVALID' }
            Assert-PublicProtectedHandoffFile -Path $manifest -ReceiptPath $manifest -CrossSource
            Assert-PublicProtectedHandoffFile -Path $archive -ReceiptPath $manifest -CrossSource
            if ((Get-FileHash -LiteralPath $manifest -Algorithm SHA256).Hash -cne $ConfirmedCrossAdoptionSha256) {
                throw 'PUBLIC_CROSS_ADOPTION_INPUT_CHANGED'
            }
            $crossInput=[pscustomobject]@{Manifest=$manifest;Archive=$archive;ConfirmedSha256=$ConfirmedCrossAdoptionSha256}
        }
        $fixtureReset=$proof.Record.Payload.PSObject.Properties['TestFixtureReset']
        if ($fixtureReset -and ($fixtureReset.Value -cne 'FailedReadOnlyV15' -or $PrepareTestStart -ine 'Empty' -or
            -not $ConfirmedTestReset)) { throw 'PUBLIC_INSTALL_TEST_FIXTURE_RESET_ONLY' }
        $failureStart=if($TestReadOnlyFailureV15){Get-PublicReadOnlyFailureStart -Payload $proof.Record.Payload}else{''}
        if ($TestReadOnlyFailureV15 -and -not $failureStart) { throw 'PUBLIC_INSTALL_TEST_START_REQUIRED' }
        $result.planPath=$proof.Path;$result.planFileSha256=$proof.FileSha256
        Assert-PublicInstallState -Proof $proof -Phase Application
        Assert-PublicInstallEnvironment
        $window=Open-PublicMaintenanceWindow -PlanSha256 $ConfirmedPlanSha256;$result.maintenanceWindowOpened=$true
        if ($null -ne $crossInput) { $window | Add-Member CrossAdoption $crossInput }
        if ($fixtureReset) { $window | Add-Member TestFixtureResetRequested $true }
        if ($null -ne $ControlProcessEvidence) {
            $window | Add-Member ControlGoalId $GoalId
            $window | Add-Member ControlProcessEvidence ($ControlProcessEvidence | ConvertTo-Json -Depth 8 -Compress | ConvertFrom-PublicInstallJson)
        }
        $result.guardConnectionId=$window.ConnectionId;$result.serverUuid=$window.ServerUuid
        $phase='Before'
        Assert-PublicWriterExclusion -Window $window -ConfirmedQuietWindow:$ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
        $result.writerChecks.Add($window.WriterExclusion)
        Assert-PublicInstallState -Window $window -Proof $proof -Phase Before
        $preflightMode=if($fixtureReset){'ResetPreflight'}else{'Preflight'}
        $null=Invoke-PublicFlywayAdapter -Window $window -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256 -Mode $preflightMode
        if ($PrepareTestStart) {
            $phase='TestPreparation';$result.kind='PublicInstallTestStart'
            $result.backupReceipt=New-PublicWindowBackup -Window $window -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256 -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
            Assert-PublicWriterExclusion -Window $window -ConfirmedQuietWindow:$ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
            $result.writerChecks.Add($window.WriterExclusion)
            $result.preparation=Invoke-PublicTestStart -Window $window -Proof $proof -TestStart $PrepareTestStart -ConfirmedTestReset:$ConfirmedTestReset
            Assert-PublicWriterExclusion -Window $window -ConfirmedQuietWindow:$ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
            $result.writerChecks.Add($window.WriterExclusion)
            $null=Read-PublicVerifiedPlan -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256
            $result.success=$true
        } else {
        Start-PublicFactsObservation -Window $window -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256
        Start-PublicLogObservation -Window $window -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256
        $result.backupReceipt=New-PublicWindowBackup -Window $window -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256 -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
        Assert-PublicWriterExclusion -Window $window -ConfirmedQuietWindow:$ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
        $result.writerChecks.Add($window.WriterExclusion)
        if ('1.25.0' -cin $proof.Record.Payload.VersionPlan.pending -or '1.30.0' -cin $proof.Record.Payload.VersionPlan.pending) {
            $result.recoveryHandoff=New-PublicRecoveryHandoff -Window $window -Proof $proof
        }
        $phase='Migrate';$migrationFailure=$null
        try {
            $migrationArguments=@{Window=$window;PlanPath=$proof.Path;ConfirmedPlanSha256=$ConfirmedPlanSha256;Mode='Migrate'}
            if ($TestReadOnlyFailureV15) { $migrationArguments.TestReadOnlyFailureV15=$true }
            $migration=Invoke-PublicFlywayAdapter @migrationArguments
            $result.migrationsExecuted=$migration.migrationsExecuted
            if ($null -ne $crossInput) { $result.crossAdoption=$migration.crossAdoption }
        } catch { $migrationFailure=$_.Exception.Message }
        if ($TestReadOnlyFailureV15) {
            if ($null -eq $migrationFailure -or -not $window.PSObject.Properties['TestFailure']) { $window.ExecutionUncertain=$true }
            else { $result.testFailure=$window.TestFailure }
        }
        if ($window.ExecutionUncertain -or $window.State -cne 'Active') { throw 'PUBLIC_INSTALL_EXECUTION_UNCERTAIN' }
        Assert-PublicWriterExclusion -Window $window -ConfirmedQuietWindow:$ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
        $result.writerChecks.Add($window.WriterExclusion)
        $phase='Preservation'
        $facts=Complete-PublicFactsObservation -Window $window -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256
        $result.facts=$facts
        $log=Complete-PublicLogObservation -Window $window -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256
        if ($facts.preserved -cne $true -or $window.FactsState -cne 'Verified' -or $window.LogState -cne 'Verified') { throw 'PUBLIC_INSTALL_PRESERVATION_FAILED' }
        $recoverable=$true
        if ($null -ne $migrationFailure) { $phase='Migrate';throw $migrationFailure }
        $phase='After'
        Assert-PublicInstallState -Window $window -Proof $proof -Phase After
        $recoverable=$false;$phase='KeepGuard'
        $kept=@(Invoke-PublicBackupPhase -Window $window -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256 -Phase KeepGuard -ReceiptPath $result.backupReceipt.Path -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler)
        if ($kept.Count -ne 2 -or @($kept | Where-Object { $_ -ceq 'TEST_DATABASE_BACKUP_KEEP_GUARD_OK' }).Count -ne 1 -or
            @($kept | Where-Object { $_ -cnotin @('TEST_DATABASE_BACKUP_HASH_OK','TEST_DATABASE_BACKUP_KEEP_GUARD_OK') }).Count -ne 0) { throw 'PUBLIC_INSTALL_KEEP_GUARD_INVALID' }
        $result.success=$true
        }
    } catch {
        $code=$_.Exception.Message;$result.code=if ($code -cmatch '^PUBLIC_[A-Z_]+$') { $code } else { 'PUBLIC_INSTALL_FAILED' }
        $result.failedPhase=$phase
        if ($recoverable -and $ConfirmedRecovery -and $null -ne $window -and -not $window.ExecutionUncertain -and
            $result.code -cmatch '^PUBLIC_(FLYWAY_|LIVE_SCHEMA_)') {
            try { $result.recovery=Invoke-PublicWindowRecovery -Window $window -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256 -ReceiptPath $result.backupReceipt.Path -ConfirmedRecovery }
            catch { $recoveryCode=$_.Exception.Message;$result.recovery=[pscustomobject]@{restored=$false;code=$(if($recoveryCode -cmatch '^PUBLIC_[A-Z_]+$'){$recoveryCode}else{'PUBLIC_RESTORE_FAILED'})} }
        }
    } finally {
        if ($null -ne $window) {
            if ($window.PSObject.Properties['NativeReceipts']) { $result.nativeReceipts=@($window.NativeReceipts | ForEach-Object { $_ }) }
            if ($window.PSObject.Properties['NativeFailureDiagnostic']) { $result.nativeFailureDiagnostic=$window.NativeFailureDiagnostic }
            if ($window.PSObject.Properties['LogStart']) { $result.log=[pscustomobject]@{state=$window.LogState;start=$window.LogStart;end=$window.LogEnd;interval=$window.LogCheck} }
            try { Close-PublicMaintenanceWindow -Window $window }
            catch { $result.success=$false;$result.cleanupCode='PUBLIC_WINDOW_CLEANUP_FAILED' }
            $result.maintenanceWindowClosed=$window.State -ceq 'Closed'
            if (-not $result.maintenanceWindowClosed) { $result.success=$false;$result.cleanupCode='PUBLIC_WINDOW_NOT_CLOSED' }
        }
    }
    return [pscustomobject]$result
}

function Invoke-PublicBackupPhase {
    param($Window,[string]$PlanPath,[string]$ConfirmedPlanSha256,[ValidateSet('Create','Guard','KeepGuard','Quiet')][string]$Phase,
          [string]$ReceiptPath='', [switch]$AllowIdleEmptyEventScheduler)
    Assert-PublicMaintenanceWindow -Window $Window
    if ($Window.PlanSha256 -cne $ConfirmedPlanSha256) { throw 'PUBLIC_FLYWAY_WINDOW_PLAN_MISMATCH' }
    if ($Phase -ceq 'Quiet') {
        & {
            . (Join-Path $PSScriptRoot 'backup-test-database.ps1') -Phase Guard -ConfirmedQuietWindow -PublicGuardConnectionId $Window.ConnectionId `
                -PublicGuardServerUuid $Window.ServerUuid -PublicWindowId $Window.WindowId -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
            $clientIsolationDirectory=$Window.PrivateDirectory
            Assert-BackupQuietWindow
        }
        Assert-PublicMaintenanceWindow -Window $Window
        return 'PUBLIC_QUIET_WINDOW_OK'
    }
    $null=Read-PublicVerifiedPlan -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256
    $arguments=@{Phase=$Phase;PlanPath=$PlanPath;ConfirmedPlanSha256=$ConfirmedPlanSha256;ConfirmedQuietWindow=$true;
        PublicGuardConnectionId=$Window.ConnectionId;PublicGuardServerUuid=$Window.ServerUuid;PublicWindowId=$Window.WindowId;
        AllowIdleEmptyEventScheduler=[bool]$AllowIdleEmptyEventScheduler}
    if ($Phase -cne 'Create') { $arguments.ReceiptPath=$ReceiptPath }
    $output=@(& (Join-Path $PSScriptRoot 'backup-test-database.ps1') @arguments)
    Assert-PublicMaintenanceWindow -Window $Window
    return $output
}

function New-PublicWindowBackup {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)][string]$PlanPath,
          [Parameter(Mandatory=$true)][string]$ConfirmedPlanSha256,[switch]$AllowIdleEmptyEventScheduler)
    if ($Window.ExclusiveAccessVerified -cne $true -or $Window.ExecutionUncertain -or $Window.PlanSha256 -cne $ConfirmedPlanSha256) { throw 'PUBLIC_INSTALL_BACKUP_WINDOW_INVALID' }
    if (($Window.PSObject.Properties['BackupState'] -and $Window.BackupState -cne 'NotStarted') -or
        @($Window.NativeReceipts | Where-Object { $_.phase -ceq 'Migrate' }).Count -gt 0) { throw 'PUBLIC_INSTALL_BACKUP_RETRY_FORBIDDEN' }
    try {
        $created=@(Invoke-PublicBackupPhase -Window $Window -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -Phase Create -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler)
        $paths=@($created | Where-Object { $_ -cmatch '^backup_receipt=.+$' })
        $hashes=@($created | Where-Object { $_ -cmatch '^backup_receipt_sha256=[A-F0-9]{64}$' })
        if ($created.Count -ne 3 -or $paths.Count -ne 1 -or $hashes.Count -ne 1 -or
            @($created | Where-Object { $_ -ceq 'TEST_DATABASE_BACKUP_HASH_OK' }).Count -ne 1 -or
            @($created | Where-Object { $_ -cne 'TEST_DATABASE_BACKUP_HASH_OK' -and $_ -cnotmatch '^backup_receipt(?:_sha256)?=.+$' }).Count -gt 0) { throw 'PUBLIC_INSTALL_BACKUP_RESULT_INVALID' }
        $path=[IO.Path]::GetFullPath($paths[0].Substring('backup_receipt='.Length));$sha=$hashes[0].Substring('backup_receipt_sha256='.Length)
        $guarded=@(Invoke-PublicBackupPhase -Window $Window -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -Phase Guard -ReceiptPath $path -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler)
        if ($guarded.Count -ne 2 -or @($guarded | Where-Object { $_ -ceq 'TEST_DATABASE_BACKUP_GUARD_OK' }).Count -ne 1 -or
            @($guarded | Where-Object { $_ -cnotin @('TEST_DATABASE_BACKUP_HASH_OK','TEST_DATABASE_BACKUP_GUARD_OK') }).Count -ne 0 -or
            (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -cne $sha) { throw 'PUBLIC_INSTALL_BACKUP_CHANGED' }
        $reference=[pscustomobject]@{Path=$path;Sha256=$sha;WindowId=$Window.WindowId;AllowIdleEmptyEventScheduler=[bool]$AllowIdleEmptyEventScheduler}
        $Window | Add-Member -Force BackupReceipt $reference;$Window | Add-Member -Force BackupState 'Verified'
        return $reference
    } catch { $Window | Add-Member -Force BackupState 'Rejected';throw }
}

function Assert-PublicProtectedHandoffFile {
    param([Parameter(Mandatory=$true)][string]$Path,[Parameter(Mandatory=$true)][string]$ReceiptPath,[switch]$CrossSource)
    $file=[IO.Path]::GetFullPath($Path);$receipt=[IO.Path]::GetFullPath($ReceiptPath)
    $directory=[IO.Path]::GetDirectoryName($receipt)
    if (-not [string]::Equals([IO.Path]::GetDirectoryName($file),$directory,[StringComparison]::OrdinalIgnoreCase) -or
        (-not $CrossSource -and ([IO.Path]::GetFileName($file) -cnotmatch '^public-install-handoff-[a-f0-9]{32}[.](json|journal|restoring)$' -or
            [IO.Path]::GetFileName($receipt) -cne 'receipt.json')) -or
        [IO.Path]::GetFileName($directory) -cnotmatch '^finance-system-1[.]0-tenant-backup-[a-f0-9]{32}$' -or
        -not [string]::Equals([IO.Path]::GetDirectoryName($directory),[IO.Path]::GetFullPath([Environment]::GetFolderPath('UserProfile')),[StringComparison]::OrdinalIgnoreCase)) { throw 'PUBLIC_HANDOFF_PATH_INVALID' }
    foreach($path in @($directory,$receipt,$file)) {
        $item=Get-Item -LiteralPath $path -Force -ErrorAction Stop
        if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'PUBLIC_HANDOFF_PATH_INVALID' }
    }
    $sid=[Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    $allowed=@($sid,'S-1-5-18')
    $parentAcl=Get-Acl -LiteralPath $directory
    $parentRules=@($parentAcl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]))
    if (-not $parentAcl.AreAccessRulesProtected -or $parentAcl.GetOwner([Security.Principal.SecurityIdentifier]).Value -cne $sid -or
        $parentRules.Count -ne 2 -or @($parentRules | Where-Object { $_.IdentityReference.Value -notin $allowed -or
            $_.AccessControlType -ne 'Allow' -or $_.FileSystemRights -ne 'FullControl' -or $_.IsInherited }).Count -ne 0 -or
        @($parentRules | Select-Object -ExpandProperty IdentityReference -Unique).Count -ne 2) { throw 'PUBLIC_HANDOFF_ACL_INVALID' }
    $acl=Get-Acl -LiteralPath $file;$rules=@($acl.GetAccessRules($true,$true,[Security.Principal.SecurityIdentifier]))
    $required=[Security.AccessControl.FileSystemRights]::FullControl -band (-bnot [Security.AccessControl.FileSystemRights]::DeleteSubdirectoriesAndFiles)
    if ($acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -cne $sid -or $rules.Count -ne 2 -or
        @($rules | Where-Object { $_.IdentityReference.Value -notin $allowed -or $_.AccessControlType -ne 'Allow' -or
            ($_.FileSystemRights -band $required) -ne $required }).Count -ne 0 -or
        @($rules | Select-Object -ExpandProperty IdentityReference -Unique).Count -ne 2) { throw 'PUBLIC_HANDOFF_ACL_INVALID' }
}

function New-PublicRecoveryHandoff {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)]$Proof)
    if ($Window.ExclusiveAccessVerified -cne $true -or $Window.ExecutionUncertain -or $Window.BackupState -cne 'Verified' -or
        $Window.FactsState -cne 'Capturing' -or $Window.LogState -cne 'Capturing' -or $Window.PlanSha256 -cne $Proof.Record.PlanSha256 -or
        $Window.FactsContext -cne "$($Window.WindowId)/$($Window.PlanSha256)/$($Window.ConnectionId)/$($Window.ServerUuid)") {
        throw 'PUBLIC_HANDOFF_WINDOW_INVALID'
    }
    Assert-PublicMaintenanceWindow -Window $Window
    $receipt=$Window.BackupReceipt
    if ($null -eq $receipt -or (Get-FileHash -LiteralPath $receipt.Path -Algorithm SHA256).Hash -cne $receipt.Sha256) { throw 'PUBLIC_HANDOFF_RECEIPT_CHANGED' }
    $id=[Guid]::NewGuid().ToString('N')
    $path=Join-Path ([IO.Path]::GetDirectoryName($receipt.Path)) ("public-install-handoff-$id.json")
    $journal=("public-install-handoff-$id.journal")
    $facts=$Window.FactsStartJson | ConvertFrom-PublicInstallJson
    Assert-PublicFactsShape -Facts $facts
    $value=[ordered]@{kind='PublicInstallRecoveryHandoff';formatVersion=1;planSha256=$Window.PlanSha256;
        planPath=$Proof.Path;planFileSha256=$Proof.FileSha256;receiptPath=$receipt.Path;receiptSha256=$receipt.Sha256;
        originalWindowId=$Window.WindowId;originalGuardConnectionId=$Window.ConnectionId;serverUuid=$Window.ServerUuid;
        facts=$facts;logStart=$Window.LogStart;journalName=$journal}
    $bytes=[Text.UTF8Encoding]::new($false,$true).GetBytes(($value | ConvertTo-Json -Depth 30 -Compress))
    if($bytes.Length -gt 1048576) { throw 'PUBLIC_HANDOFF_TOO_LARGE' }
    $stream=[IO.File]::Open($path,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::Read)
    try {
        Assert-PublicProtectedHandoffFile -Path $path -ReceiptPath $receipt.Path
        $stream.Write($bytes,0,$bytes.Length);$stream.Flush($true)
    } finally { $stream.Dispose() }
    Assert-PublicProtectedHandoffFile -Path $path -ReceiptPath $receipt.Path
    Assert-PublicMaintenanceWindow -Window $Window
    $Window | Add-Member -Force RecoveryHandoffPath $path
    return $path
}

function Assert-PublicHandoffWindow {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)]$Proof,
          [Parameter(Mandatory=$true)][string]$Path,[Parameter(Mandatory=$true)][string]$ReceiptPath,
          [ValidateSet('Check','BeforeWrite','DuringWrite','AfterWrite')][string]$Stage='Check')
    Assert-PublicMaintenanceWindow -Window $Window
    if ($Window.PlanSha256 -cne $Proof.Record.PlanSha256 -or $Window.ExecutionUncertain -or
        $Window.ExclusiveAccessVerified -cne $true -or $Window.RecoveryHandoffPath -cne $Path) { throw 'PUBLIC_HANDOFF_WINDOW_INVALID' }
    Assert-PublicProtectedHandoffFile -Path $Path -ReceiptPath $ReceiptPath
    if ((Get-Item -LiteralPath $Path).Length -gt 1048576) { throw 'PUBLIC_HANDOFF_TOO_LARGE' }
    $value=[Text.UTF8Encoding]::new($false,$true).GetString([IO.File]::ReadAllBytes($Path)) | ConvertFrom-PublicInstallJson
    $fields=@('kind','formatVersion','planSha256','planPath','planFileSha256','receiptPath','receiptSha256',
        'originalWindowId','originalGuardConnectionId','serverUuid','facts','logStart','journalName')
    if (@($value.PSObject.Properties.Name).Count -ne $fields.Count -or
        @($value.PSObject.Properties.Name | Where-Object { $_ -cnotin $fields }).Count -ne 0 -or
        $value.kind -cne 'PublicInstallRecoveryHandoff' -or $value.formatVersion -ne 1 -or
        $value.planSha256 -cne $Proof.Record.PlanSha256 -or $value.planPath -cne $Proof.Path -or
        $value.planFileSha256 -cne $Proof.FileSha256 -or $value.receiptPath -cne $ReceiptPath -or
        $value.receiptSha256 -cnotmatch '^[A-F0-9]{64}$' -or
        (Get-FileHash -LiteralPath $ReceiptPath -Algorithm SHA256).Hash -cne $value.receiptSha256 -or
        $value.originalWindowId -cnotmatch '^[a-f0-9]{32}$' -or $value.serverUuid -cne $Window.ServerUuid -or
        ($value.originalGuardConnectionId -isnot [int] -and $value.originalGuardConnectionId -isnot [long]) -or
        $value.originalGuardConnectionId -le 0 -or $value.originalGuardConnectionId -eq $Window.ConnectionId) { throw 'PUBLIC_HANDOFF_BINDING_INVALID' }
    $expectedJournal=[IO.Path]::GetFileName($Path).Replace('.json','.journal')
    if ($value.journalName -cne $expectedJournal) { throw 'PUBLIC_HANDOFF_BINDING_INVALID' }
    $journal=Join-Path ([IO.Path]::GetDirectoryName($Path)) $expectedJournal
    Assert-PublicProtectedHandoffFile -Path $journal -ReceiptPath $ReceiptPath
    if ((Get-Item -LiteralPath $journal).Length -gt 1048576) { throw 'PUBLIC_HANDOFF_TOO_LARGE' }
    $marker=[IO.Path]::ChangeExtension($Path,'.restoring')
    if ($Stage -cin @('Check','BeforeWrite') -and (Test-Path -LiteralPath $marker)) { throw 'PUBLIC_HANDOFF_RESTORE_ALREADY_STARTED' }
    $handoffSha=(Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash
    $journalSha=(Get-FileHash -LiteralPath $journal -Algorithm SHA256).Hash
    if ($Window.PSObject.Properties['HandoffStable']) {
        $stable=$Window.HandoffStable
        if ($stable.handoffSha -cne $handoffSha -or $stable.journalSha -cne $journalSha -or
            $stable.receiptSha -cne $value.receiptSha256 -or $stable.planFileSha -cne $Proof.FileSha256 -or
            $stable.windowId -cne $Window.WindowId -or $stable.guardId -ne $Window.ConnectionId) { throw 'PUBLIC_HANDOFF_CHANGED' }
    } elseif ($Stage -cin @('DuringWrite','AfterWrite')) { throw 'PUBLIC_HANDOFF_NOT_VERIFIED' }
    if ($Stage -cin @('DuringWrite','AfterWrite')) {
        Assert-PublicProtectedHandoffFile -Path $marker -ReceiptPath $ReceiptPath
        if ($Window.HandoffRestoreMarker -cne $marker) { throw 'PUBLIC_HANDOFF_NOT_VERIFIED' }
        Assert-PublicMaintenanceWindow -Window $Window
        return
    }
    $pending=@($Proof.Record.Payload.VersionPlan.pending);$applied=@($Proof.Record.Payload.VersionPlan.applied)
    if ($pending.Count -eq 0 -or $pending[0] -cne '1.25.0' -or $applied.Count -eq 0 -or $applied[-1] -cne '1.24.0') {
        throw 'PUBLIC_HANDOFF_VERSION_UNSUPPORTED'
    }
    Assert-PublicFactsShape -Facts $value.facts
    $ctx=$value.logStart.payload.context
    if ($value.logStart.kind -cne 'PublicLogSnapshot' -or $value.logStart.sha256 -cnotmatch '^[A-F0-9]{64}$' -or
        $ctx.windowId -cne $value.originalWindowId -or $ctx.guardConnectionId -ne $value.originalGuardConnectionId -or
        $ctx.planSha256 -cne $value.planSha256 -or $ctx.serverUuid -cne $value.serverUuid) { throw 'PUBLIC_HANDOFF_LOG_INVALID' }
    $verified=Invoke-PublicFlywayAdapter -Window $Window -PlanPath $Proof.Path -ConfirmedPlanSha256 $Window.PlanSha256 -Mode HandoffVerify
    if ($verified.originalGuardConnectionId -ne $value.originalGuardConnectionId -or
        $verified.originalWindowId -cne $value.originalWindowId -or $verified.originalSourcesPreserved -cne $true) { throw 'PUBLIC_HANDOFF_SOURCE_INVALID' }
    $current=Invoke-PublicFlywayAdapter -Window $Window -PlanPath $Proof.Path -ConfirmedPlanSha256 $Window.PlanSha256 -Mode Facts
    foreach($name in $value.facts.tables.PSObject.Properties.Name) {
        $before=$value.facts.tables.$name;$after=$current.facts.tables.$name
        if (-not $before.present -or -not $after.present -or $before.rows -ne $after.rows -or
            $before.sha256 -cne $after.sha256 -or $before.autoIncrement -cne $after.autoIncrement) { throw 'PUBLIC_HANDOFF_FACTS_CHANGED' }
    }
    $end=Get-PublicBinlogSnapshot -Window $Window -PlanPath $Proof.Path -ConfirmedPlanSha256 $Window.PlanSha256 -StartFile $value.logStart.payload.coordinate.file
    $migrationTables=@()
    if ('1.26.0' -cin $pending) {
        if ('global_login_identity_coverage' -cnotin @($Proof.Record.Payload.InitialMissingPublicTables)) { throw 'PUBLIC_HANDOFF_LOG_INVALID' }
        $migrationTables+=@('global_login_identity_coverage')
    }
    if ('1.34.0' -cin $pending) {
        if ('system_auxiliary_type_preset_version' -cnotin @($Proof.Record.Payload.InitialMissingPublicTables)) { throw 'PUBLIC_HANDOFF_LOG_INVALID' }
        $migrationTables+=@('system_auxiliary_type_preset_version')
    }
    $interval=Invoke-PublicBinlogTool -Window $Window -Proof $Proof -Mode verify-handoff -InputObject ([ordered]@{
        start=$value.logStart;end=$end;writerConnections=@($verified.originalWriterConnections);migrationTables=$migrationTables})
    if ($interval.result.queryEvents -le 0 -and $interval.result.historyInsertEvents -le 0) { throw 'PUBLIC_HANDOFF_NO_MIGRATION_WRITE' }
    if ($Window.PSObject.Properties['HandoffStable'] -and $Window.HandoffStable.endSha -cne $end.sha256) { throw 'PUBLIC_HANDOFF_NEW_WRITE_DETECTED' }
    $Window | Add-Member -Force HandoffStable ([pscustomobject]@{handoffSha=$handoffSha;journalSha=$journalSha;
        receiptSha=$value.receiptSha256;planFileSha=$Proof.FileSha256;windowId=$Window.WindowId;guardId=$Window.ConnectionId;endSha=$end.sha256})
    Assert-PublicMaintenanceWindow -Window $Window
    if ($Stage -ceq 'BeforeWrite') {
        # 先持久记录唯一恢复尝试；进程再中断时禁止重新发送恢复SQL。
        $stream=[IO.File]::Open($marker,[IO.FileMode]::CreateNew,[IO.FileAccess]::Write,[IO.FileShare]::Read)
        try {
            Assert-PublicProtectedHandoffFile -Path $marker -ReceiptPath $ReceiptPath
            $bytes=[Text.Encoding]::ASCII.GetBytes($Window.WindowId)
            $stream.Write($bytes,0,$bytes.Length);$stream.Flush($true)
        } finally { $stream.Dispose() }
        $Window | Add-Member HandoffRestoreMarker $marker
        Assert-PublicMaintenanceWindow -Window $Window
    }
}

function Assert-PublicRecoveryWindow {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)][string]$PlanPath,
          [Parameter(Mandatory=$true)][string]$ConfirmedPlanSha256,[Parameter(Mandatory=$true)][string]$ReceiptPath,
          [ValidateSet('Check','BeforeWrite','DuringWrite','AfterWrite')][string]$Stage='Check')
    if ($Window.ExclusiveAccessVerified -isnot [bool] -or -not $Window.ExclusiveAccessVerified -or
        $Window.ExecutionUncertain -isnot [bool] -or $Window.ExecutionUncertain -or
        $Window.FactsState -cne 'Verified' -or $Window.LogState -cne 'Verified' -or
        $Window.WindowId -cnotmatch '^[a-f0-9]{32}$' -or $Window.PlanSha256 -cne $ConfirmedPlanSha256 -or
        $Window.FactsContext -cne "$($Window.WindowId)/$ConfirmedPlanSha256/$($Window.ConnectionId)/$($Window.ServerUuid)") { throw 'PUBLIC_RESTORE_WINDOW_NOT_RECOVERABLE' }
    $reference=$Window.BackupReceipt
    if ($null -eq $reference -or $reference.WindowId -cne $Window.WindowId -or
        $reference.Sha256 -cnotmatch '^[A-F0-9]{64}$' -or $reference.AllowIdleEmptyEventScheduler -isnot [bool] -or
        -not [string]::Equals([IO.Path]::GetFullPath($ReceiptPath),$reference.Path,[StringComparison]::OrdinalIgnoreCase) -or
        (Get-FileHash -LiteralPath $ReceiptPath -Algorithm SHA256).Hash -cne $reference.Sha256) { throw 'PUBLIC_RESTORE_RECEIPT_CHANGED' }
    Assert-PublicMaintenanceWindow -Window $Window
    if ($Stage -ceq 'DuringWrite') {
        if (-not $Window.PSObject.Properties['RecoveryBindings'] -or $Window.RecoveryBindings.Count -eq 0) { throw 'PUBLIC_RESTORE_BINDING_REQUIRED' }
        if (-not [string]::Equals([IO.Path]::GetFullPath($PlanPath),$Window.RecoveryPlanPath,[StringComparison]::OrdinalIgnoreCase)) { throw 'PUBLIC_RESTORE_BINDING_CHANGED' }
        $checked=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
        try {
            foreach($path in $Window.RecoveryBindings.Keys) {
                $walk=$path
                while ($walk -and $checked.Add($walk)) {
                    $item=Get-Item -LiteralPath $walk -Force -ErrorAction Stop
                    if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw 'BINDING_REPARSE' }
                    $walk=Split-Path -Parent $walk
                }
                if ((Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -cne $Window.RecoveryBindings[$path]) { throw 'BINDING_CHANGED' }
            }
        } catch { throw 'PUBLIC_RESTORE_BINDING_CHANGED' }
        return
    }
    $proof=Read-PublicVerifiedPlan -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256
    $bindings=[Collections.Generic.Dictionary[string,string]]::new([StringComparer]::OrdinalIgnoreCase)
    if ($proof.Record.Payload.PSObject.Properties['TestFixtureReset']) { throw 'PUBLIC_INSTALL_TEST_FIXTURE_RESET_ONLY' }
    $bindings.Add($proof.Path,$proof.FileSha256)
    foreach($input in $proof.Record.Payload.InputSha256.PSObject.Properties) { $bindings[[IO.Path]::GetFullPath((Join-Path $root $input.Name))]=$input.Value }
    foreach($name in @('Java','Javac','Python')) {
        $executable=$proof.Record.Payload.PlanToolchain.PSObject.Properties[$name+'Executable']
        if ($null -ne $executable) { $bindings[[IO.Path]::GetFullPath($executable.Value)]=$proof.Record.Payload.PlanToolchain.($name+'Sha256') }
    }
    if ($Window.PSObject.Properties['RecoveryBindings'] -and $Window.RecoveryBindings.ContainsKey($proof.Path) -and
        $Window.RecoveryBindings[$proof.Path] -cne $proof.FileSha256) { throw 'PUBLIC_RESTORE_BINDING_CHANGED' }
    $Window | Add-Member -Force RecoveryBindings $bindings
    $Window | Add-Member -Force RecoveryPlanPath $proof.Path
    if ($Stage -cin @('Check','BeforeWrite')) {
        $snapshot=Get-PublicBinlogSnapshot -Window $Window -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -StartFile $Window.LogStart.payload.coordinate.file
        if ($Window.LogEnd.sha256 -cnotmatch '^[A-F0-9]{64}$' -or $snapshot.sha256 -cne $Window.LogEnd.sha256) { throw 'PUBLIC_RESTORE_NEW_WRITE_DETECTED' }
    }
}

function Invoke-PublicRecoveryKernel {
    param($Window,[string]$PlanPath,[string]$ConfirmedPlanSha256,[string]$ReceiptPath,[scriptblock]$WindowCheck)
    # 备份脚本在子作用域加载，避免其参数及私有客户端上下文覆盖安装控制器。
    & {
        . (Join-Path $PSScriptRoot 'backup-test-database.ps1') -Phase Restore -ReceiptPath $ReceiptPath -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 `
            -ConfirmedQuietWindow -PublicGuardConnectionId $Window.ConnectionId -PublicGuardServerUuid $Window.ServerUuid -PublicWindowId $Window.WindowId `
            -AllowIdleEmptyEventScheduler:$Window.BackupReceipt.AllowIdleEmptyEventScheduler
        Invoke-ScopedRecovery -ReceiptPath $ReceiptPath -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -QuietWindowConfirmed $true `
            -AllowIdleEmptyEventScheduler $Window.BackupReceipt.AllowIdleEmptyEventScheduler -PublicWindowCheck $WindowCheck
    }
}

function Invoke-PublicWindowRecovery {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)][string]$PlanPath,
          [Parameter(Mandatory=$true)][string]$ConfirmedPlanSha256,[Parameter(Mandatory=$true)][string]$ReceiptPath,
          [switch]$ConfirmedRecovery)
    if (-not $ConfirmedRecovery) { throw 'PUBLIC_RESTORE_AUTHORIZATION_REQUIRED' }
    if ($Window.PSObject.Properties['RecoveryState'] -and $Window.RecoveryState -cne 'NotStarted') { throw 'PUBLIC_RESTORE_RETRY_FORBIDDEN' }
    $attempts=@($Window.NativeReceipts | Where-Object { $_.phase -ceq 'Migrate' })
    if ($attempts.Count -ne 1 -or $attempts[0].planSha256 -cne $ConfirmedPlanSha256 -or
        $attempts[0].guardConnectionId -ne $Window.ConnectionId -or $attempts[0].serverUuid -cne $Window.ServerUuid) { throw 'PUBLIC_RESTORE_MIGRATION_RECEIPT_REQUIRED' }
    Assert-PublicRecoveryWindow -Window $Window -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -ReceiptPath $ReceiptPath
    $Window | Add-Member -Force RecoveryState 'Executing'
    try {
        $check={param($Stage) Assert-PublicRecoveryWindow -Window $Window -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -ReceiptPath $ReceiptPath -Stage $Stage}
        $output=@(Invoke-PublicRecoveryKernel -Window $Window -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -ReceiptPath $ReceiptPath -WindowCheck $check)
        if (@($output | Where-Object { $_ -cnotin @('TEST_DATABASE_BACKUP_HASH_OK','TEST_DATABASE_SCOPED_RECOVERY_OK') }).Count -ne 0 -or
            @($output | Where-Object { $_ -ceq 'TEST_DATABASE_SCOPED_RECOVERY_OK' }).Count -ne 1 -or $output[-1] -cne 'TEST_DATABASE_SCOPED_RECOVERY_OK') { throw 'PUBLIC_RESTORE_RESULT_INVALID' }
        Assert-PublicRecoveryWindow -Window $Window -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -ReceiptPath $ReceiptPath -Stage AfterWrite
        $Window.RecoveryState='Verified'
        return [pscustomobject]@{kind='PublicWindowRecovery';restored=$true;planSha256=$ConfirmedPlanSha256;guardConnectionId=$Window.ConnectionId;serverUuid=$Window.ServerUuid;maintenanceWindowClosed=$false}
    } catch {
        $Window.RecoveryState='Rejected';$Window.ExecutionUncertain=$true
        $code=$_.Exception.Message;if ($code -cmatch '^PUBLIC_[A-Z_]+$') { throw $code }
        throw 'PUBLIC_RESTORE_FAILED'
    }
}

function Invoke-PublicHandoffRecovery {
    param([string]$PlanPath,[string]$ConfirmedPlanSha256,[string]$HandoffPath,
          [switch]$ConfirmedQuietWindow,[switch]$ConfirmedRecovery,
          [switch]$AllowIdleEmptyEventScheduler,[string]$GoalId,[psobject]$ControlProcessEvidence=$null)
    $window=$null
    $result=[ordered]@{kind='PublicInstallRecovery';success=$false;restored=$false;planSha256=$ConfirmedPlanSha256;
        maintenanceWindowOpened=$false;maintenanceWindowClosed=$false}
    try {
        if (-not $ConfirmedRecovery -or -not $ConfirmedQuietWindow) { throw 'PUBLIC_RESTORE_AUTHORIZATION_REQUIRED' }
        if (-not $HandoffPath -or ($null -ne $ControlProcessEvidence -and $GoalId -cnotmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$')) { throw 'PUBLIC_HANDOFF_INPUT_INVALID' }
        $path=[IO.Path]::GetFullPath($HandoffPath)
        $receipt=Join-Path ([IO.Path]::GetDirectoryName($path)) 'receipt.json'
        Assert-PublicProtectedHandoffFile -Path $path -ReceiptPath $receipt
        $proof=Read-PublicVerifiedPlan -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256
        Assert-PublicInstallState -Proof $proof -Phase Application
        Assert-PublicInstallEnvironment
        $window=Open-PublicMaintenanceWindow -PlanSha256 $ConfirmedPlanSha256
        $result.maintenanceWindowOpened=$true
        $result.guardConnectionId=$window.ConnectionId;$result.serverUuid=$window.ServerUuid
        $window | Add-Member RecoveryHandoffPath $path
        if ($null -ne $ControlProcessEvidence) {
            $window | Add-Member ControlGoalId $GoalId
            $window | Add-Member ControlProcessEvidence ($ControlProcessEvidence | ConvertTo-Json -Depth 8 -Compress | ConvertFrom-PublicInstallJson)
        }
        Assert-PublicWriterExclusion -Window $window -ConfirmedQuietWindow:$ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
        $output=@(& {
            . (Join-Path $PSScriptRoot 'backup-test-database.ps1') -Phase Restore -ReceiptPath $receipt -PlanPath $proof.Path `
                -ConfirmedPlanSha256 $ConfirmedPlanSha256 -ConfirmedQuietWindow -PublicGuardConnectionId $window.ConnectionId `
                -PublicGuardServerUuid $window.ServerUuid -PublicWindowId $window.WindowId -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
            Invoke-ScopedRecovery -ReceiptPath $receipt -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256 `
                -QuietWindowConfirmed $true -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler -PublicWindowCheck { throw 'PUBLIC_HANDOFF_VALIDATOR_REQUIRED' } `
                -PublicHandoffPath $path -PublicRecoveryWindow $window -PublicRecoveryProof $proof
        })
        if ($output.Count -ne 2 -or $output[0] -cne 'TEST_DATABASE_BACKUP_HASH_OK' -or $output[1] -cne 'TEST_DATABASE_SCOPED_RECOVERY_OK') { throw 'PUBLIC_RESTORE_RESULT_INVALID' }
        Assert-PublicInstallState -Window $window -Proof $proof -Phase Before
        $result.restored=$true;$result.success=$true
    } catch {
        $code=$_.Exception.Message;$result.code=if ($code -cmatch '^PUBLIC_[A-Z_]+$') { $code } else { 'PUBLIC_HANDOFF_RECOVERY_FAILED' }
    } finally {
        if ($null -ne $window) {
            try { Close-PublicMaintenanceWindow -Window $window }
            catch { $result.success=$false;$result.cleanupCode='PUBLIC_WINDOW_CLEANUP_FAILED' }
            $result.maintenanceWindowClosed=$window.State -ceq 'Closed'
            if (-not $result.maintenanceWindowClosed) { $result.success=$false;$result.cleanupCode='PUBLIC_WINDOW_NOT_CLOSED' }
        }
    }
    return [pscustomobject]$result
}

function Read-PublicVerifiedPlan {
    param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$PlanPath,[Parameter(Mandatory=$true)][AllowEmptyString()][string]$ConfirmedPlanSha256)
    if (-not $PlanPath -or $ConfirmedPlanSha256 -cnotmatch '^[A-F0-9]{64}$') { throw 'PUBLIC_INSTALL_PLAN_REQUIRED' }
    $python=@(Get-Command python -CommandType Application -ErrorAction Stop)[0].Source
    $raw=@(& $python -B (Join-Path $PSScriptRoot 'public-install-plan-verifier.py') --plan $PlanPath --plan-sha256 $ConfirmedPlanSha256)
    if ($LASTEXITCODE -ne 0) { throw 'PUBLIC_INSTALL_PLAN_REJECTED' }
    $proof=($raw -join "`n") | ConvertFrom-PublicInstallJson
    if ($proof.kind -cne 'PublicInstall' -or $proof.operationAuthorized -cne $false -or $proof.planSha256 -cne $ConfirmedPlanSha256 -or
        $proof.fileSha256 -cnotmatch '^[A-F0-9]{64}$' -or (Get-Item -LiteralPath $proof.path -ErrorAction Stop).Length -gt 4194304 -or
        (Get-FileHash -LiteralPath $proof.path -Algorithm SHA256).Hash -cne $proof.fileSha256) { throw 'PUBLIC_INSTALL_PLAN_REJECTED' }
    $record=Get-Content -LiteralPath $proof.path -Raw -Encoding UTF8 -ErrorAction Stop | ConvertFrom-PublicInstallJson
    if ((Get-FileHash -LiteralPath $proof.path -Algorithm SHA256).Hash -cne $proof.fileSha256) { throw 'PUBLIC_INSTALL_PLAN_REJECTED' }
    return [pscustomobject]@{Path=$proof.path;FileSha256=$proof.fileSha256;Record=$record;Proof=$proof}
}

function Invoke-PublicReadOnlyPreflight {
    param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$PlanPath,
          [Parameter(Mandatory=$true)][AllowEmptyString()][string]$ConfirmedPlanSha256)
    $proof=Read-PublicVerifiedPlan -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256
    if ($proof.Record.Payload.PSObject.Properties['TestFixtureReset']) { throw 'PUBLIC_INSTALL_TEST_FIXTURE_RESET_ONLY' }
    $window=$null
    try {
        $window=Open-PublicMaintenanceWindow -PlanSha256 $ConfirmedPlanSha256
        $reply=Invoke-PublicFlywayAdapter -Window $window -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256 -Mode Preflight
    } finally { if ($null -ne $window) { Close-PublicMaintenanceWindow -Window $window } }
    if ($window.State -cne 'Closed') { throw 'PUBLIC_WINDOW_NOT_CLOSED' }
    # 仅历史与原生info诊断，不是完整对象、原事实、备份恢复或永久安装许可。
    return [pscustomobject]@{kind='PublicHistoryReadOnly';success=$true;planSha256=$ConfirmedPlanSha256;
        guardConnectionId=$reply.guardConnectionId;serverUuid=$reply.serverUuid;connectionIds=$reply.connectionIds;
        migrationsExecuted=0;maintenanceWindowClosed=$true;permanentInstallReady=$false}
}

function Invoke-PublicReadOnlyLogProbe {
    param([Parameter(Mandatory=$true)][AllowEmptyString()][string]$PlanPath,
          [Parameter(Mandatory=$true)][AllowEmptyString()][string]$ConfirmedPlanSha256)
    $proof=Read-PublicVerifiedPlan -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256
    if ($proof.Record.Payload.PSObject.Properties['TestFixtureReset']) { throw 'PUBLIC_INSTALL_TEST_FIXTURE_RESET_ONLY' }
    $window=$null
    try {
        $window=Open-PublicMaintenanceWindow -PlanSha256 $ConfirmedPlanSha256
        Start-PublicLogObservation -Window $window -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256
        if ($window.NativeReceipts.Count -ne 0) { throw 'PUBLIC_BINLOG_READONLY_CONTEXT_INVALID' }
        # 无迁移回执：区间非空即在打开内容前拒绝，诊断只能采文件元数据。
        $check=Complete-PublicLogObservation -Window $window -PlanPath $proof.Path -ConfirmedPlanSha256 $ConfirmedPlanSha256
        if ($check.result.events -ne 0 -or $check.result.rowValuesRead -cne $false -or $check.result.sqlTextRead -cne $false) { throw 'PUBLIC_BINLOG_READONLY_CONTEXT_INVALID' }
    } finally { if ($null -ne $window) { Close-PublicMaintenanceWindow -Window $window } }
    if ($window.State -cne 'Closed') { throw 'PUBLIC_WINDOW_NOT_CLOSED' }
    return [pscustomobject]@{kind='PublicLogReadOnly';success=$true;planSha256=$ConfirmedPlanSha256;serverUuid=$window.ServerUuid;
        guardConnectionId=$window.ConnectionId;files=$check.result.files;events=0;fileContentsRead=$false;
        maintenanceWindowClosed=$true;standaloneRecoveryPermission=$false;
        snapshots=[pscustomobject]@{start=$window.LogStart;end=$window.LogEnd;interval=$window.LogCheck}}
}

function Open-PublicMaintenanceWindow {
    param([Parameter(Mandatory=$true)][string]$PlanSha256)
    if ($root -cne 'F:\finance-system-1.0') { throw 'PUBLIC_INSTALL_WORKSPACE_INVALID' }
    if ($PlanSha256 -cnotmatch '^[A-F0-9]{64}$') { throw 'PUBLIC_WINDOW_PLAN_INVALID' }
    $start=[Diagnostics.ProcessStartInfo]::new()
    $start.FileName='F:\deve_env\phpstudy_pro\Extensions\MySQL8.0.12\bin\mysql.exe'
    $start.Arguments='--host=127.0.0.1 --protocol=TCP --port=3306 --user=root --database=finance_test --batch --raw --skip-column-names --skip-reconnect --unbuffered --skip-auto-rehash --connect-timeout=5 --init-command="SET SESSION information_schema_stats_expiry=0"'
    $start.UseShellExecute=$false;$start.CreateNoWindow=$true
    $start.RedirectStandardInput=$true;$start.RedirectStandardOutput=$true;$start.RedirectStandardError=$true
    $window=[pscustomobject]@{State='Opening';Process=$null;Started=$false;PrivateDirectory=$null;ErrorTask=$null;
        LockName='fms_public_install_finance_test';WindowId=[Guid]::NewGuid().ToString('N');ConnectionId=0L;ServerUuid='';PlanSha256=$PlanSha256;ExclusiveAccessVerified=$false;
        NativeReceipts=[Collections.Generic.List[object]]::new();ExecutionUncertain=$false;LogState='NotStarted';LogStart=$null;LogEnd=$null;LogCheck=$null}
    try {
        $window.PrivateDirectory=Set-TestMySqlClientIsolation -Start $start
        $secret=Get-LocalMySqlAdminSecret
        try {
            $start.EnvironmentVariables['MYSQL_PWD']=$secret
            $window.Process=Start-PublicMaintenanceClient -Start $start
            $window.Started=$true
        } finally { [void]$start.EnvironmentVariables.Remove('MYSQL_PWD');$secret=$null }
        $window.ErrorTask=$window.Process.StandardError.ReadToEndAsync()
        $sql="SELECT JSON_OBJECT('connection_id',CONNECTION_ID(),'lock_acquired',GET_LOCK('$($window.LockName)',0),'server_uuid',@@server_uuid,'database',DATABASE(),'principal',SUBSTRING_INDEX(CURRENT_USER(),'@',1),'server_version',SUBSTRING_INDEX(VERSION(),'-',1),'port',@@port,'sql_log_bin',@@SESSION.sql_log_bin,'row_logging',IF(@@SESSION.binlog_format='ROW',1,0))"
        $initial=Invoke-PublicWindowQuery -Window $window -Sql $sql
        if (($initial.lock_acquired -isnot [int] -and $initial.lock_acquired -isnot [long]) -or $initial.lock_acquired -ne 1) { throw 'PUBLIC_WINDOW_LOCK_UNAVAILABLE' }
        $window.ConnectionId=$initial.connection_id;$window.ServerUuid=$initial.server_uuid;$window.State='Active'
        $initial | Add-Member -NotePropertyName owner -NotePropertyValue $initial.connection_id
        Assert-PublicWindowReply -Window $window -Reply $initial
        Assert-PublicMaintenanceWindow -Window $window
        return $window
    } catch {
        $code=$_.Exception.Message
        $window.State='Faulted'
        Close-PublicMaintenanceWindow -Window $window
        if ($code -cmatch '^PUBLIC_WINDOW_[A-Z_]+$') { throw $code }
        throw 'PUBLIC_WINDOW_OPEN_FAILED'
    }
}

function Start-PublicMaintenanceClient {
    param([Parameter(Mandatory=$true)][Diagnostics.ProcessStartInfo]$Start)
    $process=[Diagnostics.Process]::new();$process.StartInfo=$Start;$started=$false
    try {
        $started=$process.Start()
        if (-not $started) { throw 'CLIENT_START_FAILED' }
        return $process
    } catch {
        Close-TestMySqlClientProcess -Process $process -Started $started
        throw 'PUBLIC_WINDOW_CLIENT_START_FAILED'
    } finally { [void]$Start.EnvironmentVariables.Remove('MYSQL_PWD') }
}

function Close-PublicMaintenanceWindow {
    param([Parameter(Mandatory=$true)]$Window)
    if ($Window.State -ceq 'Closed') { return }
    try {
        if ($Window.State -ceq 'Active') {
            Assert-PublicMaintenanceWindow -Window $Window
            $Window.State='Closing'
            $reply=Invoke-PublicWindowQuery -Window $Window -Sql "SELECT JSON_OBJECT('released',RELEASE_LOCK('$($Window.LockName)'))"
            if (($reply.released -isnot [int] -and $reply.released -isnot [long]) -or $reply.released -ne 1) { throw 'PUBLIC_WINDOW_RELEASE_FAILED' }
        }
    } catch {
        $Window.State='Faulted'
        throw
    } finally {
        try {
            try {
                if ($null -ne $Window.Process) {
                    Close-TestMySqlClientProcess -Process $Window.Process -Started $Window.Started
                    $Window.Process=$null;$Window.Started=$false
                }
            } finally {
                if ($Window.PrivateDirectory) {
                    Remove-TestPrivateClientDirectory -Directory $Window.PrivateDirectory
                    $Window.PrivateDirectory=$null
                }
            }
        } catch { $Window.State='Faulted';throw 'PUBLIC_WINDOW_CLEANUP_FAILED' }
        finally { $Window.ErrorTask=$null }
        if ($Window.State -cne 'Faulted') { $Window.State='Closed' }
    }
}

function Assert-PublicMaintenanceWindow {
    param([Parameter(Mandatory=$true)]$Window)
    if ($Window.State -cne 'Active' -or $Window.LockName -cne 'fms_public_install_finance_test' -or
        ($Window.ConnectionId -isnot [int] -and $Window.ConnectionId -isnot [long]) -or $Window.ConnectionId -le 0) {
        throw 'PUBLIC_WINDOW_NOT_ACTIVE'
    }
    $sql="SELECT JSON_OBJECT('connection_id',CONNECTION_ID(),'owner',IS_USED_LOCK('$($Window.LockName)'),'server_uuid',@@server_uuid,'database',DATABASE(),'principal',SUBSTRING_INDEX(CURRENT_USER(),'@',1),'server_version',SUBSTRING_INDEX(VERSION(),'-',1),'port',@@port,'sql_log_bin',@@SESSION.sql_log_bin,'row_logging',IF(@@SESSION.binlog_format='ROW',1,0))"
    $reply=Invoke-PublicWindowQuery -Window $Window -Sql $sql
    Assert-PublicWindowReply -Window $Window -Reply $reply
}

function Assert-PublicWindowReply {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)]$Reply)
    if ($Window.ServerUuid -cnotmatch '^[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}$') { $Window.State='Faulted';throw 'PUBLIC_WINDOW_REPLY_INVALID' }
    foreach($field in @('connection_id','owner','port','sql_log_bin','row_logging')) {
        if (($Reply.$field -isnot [int] -and $Reply.$field -isnot [long])) {
            $Window.State='Faulted'; throw 'PUBLIC_WINDOW_REPLY_INVALID'
        }
    }
    if ($Reply.connection_id -ne $Window.ConnectionId -or $Reply.owner -ne $Window.ConnectionId -or
        $Reply.server_uuid -cne $Window.ServerUuid -or $Reply.database -cne 'finance_test' -or $Reply.principal -cne 'root' -or
        $Reply.server_version -cne '8.0.12' -or $Reply.port -ne 3306 -or $Reply.sql_log_bin -ne 1 -or $Reply.row_logging -ne 1) {
        $Window.State='Faulted'; throw 'PUBLIC_WINDOW_LOST'
    }
}

function Invoke-PublicWindowQuery {
    param([Parameter(Mandatory=$true)]$Window,[Parameter(Mandatory=$true)][string]$Sql,[ValidateRange(4096,1048576)][int]$MaximumLength=4096,[switch]$RawJson)
    if ($Window.State -cnotin @('Opening','Active','Closing')) { throw 'PUBLIC_WINDOW_NOT_ACTIVE' }
    if ($Sql -notmatch '\ASELECT\b' -or $Sql -match ';') { throw 'PUBLIC_WINDOW_QUERY_INVALID' }
    try {
        if ($Window.Process.HasExited) { throw 'CLIENT_EXITED' }
        $Window.Process.StandardInput.WriteLine($Sql+';')
        $Window.Process.StandardInput.Flush()
        $read=$Window.Process.StandardOutput.ReadLineAsync()
        if (-not $read.Wait(5000)) { throw 'CLIENT_TIMEOUT' }
        $line=$read.GetAwaiter().GetResult()
        if ([string]::IsNullOrEmpty($line) -or $line.Length -gt $MaximumLength -or $Window.Process.HasExited) { throw 'CLIENT_CLOSED' }
        $parsed=$line | ConvertFrom-PublicInstallJson
        if ($RawJson) { return $line }
        return $parsed
    } catch {
        $Window.State='Faulted'
        throw 'PUBLIC_WINDOW_TRANSPORT_FAILED'
    }
}

if ($MyInvocation.InvocationName -eq '.') { return }
if ($root -cne 'F:\finance-system-1.0') { throw 'PUBLIC_INSTALL_WORKSPACE_INVALID' }
if ($Phase -eq 'PrepareTest') {
    $result=Invoke-PublicInstallController -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -ConfirmedInstall:$ConfirmedTestReset `
        -ConfirmedQuietWindow:$ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler -GoalId $GoalId -ControlProcessEvidence $ControlProcessEvidence `
        -PrepareTestStart $TestStart -ConfirmedTestReset:$ConfirmedTestReset
    $result | ConvertTo-Json -Depth 30 -Compress
    if (-not $result.success) { exit 1 }
    return
}
if ($Phase -eq 'Apply') {
    $result=Invoke-PublicInstallController -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -ConfirmedInstall:$ConfirmedInstall `
        -ConfirmedQuietWindow:$ConfirmedQuietWindow -ConfirmedRecovery:$ConfirmedRecovery -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler `
        -GoalId $GoalId -ControlProcessEvidence $ControlProcessEvidence -TestReadOnlyFailureV15:$TestReadOnlyFailureV15 `
        -CrossAdoptionManifestPath $CrossAdoptionManifestPath -CrossAdoptionArchivePath $CrossAdoptionArchivePath `
        -ConfirmedCrossAdoptionSha256 $ConfirmedCrossAdoptionSha256
    $result | ConvertTo-Json -Depth 30 -Compress
    if (-not $result.success) { exit 1 }
    return
}
if ($Phase -ceq 'Resume') {
    $result=Invoke-PublicHandoffRecovery -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -HandoffPath $HandoffPath `
        -ConfirmedQuietWindow:$ConfirmedQuietWindow -ConfirmedRecovery:$ConfirmedRecovery -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler `
        -GoalId $GoalId -ControlProcessEvidence $ControlProcessEvidence
    $result | ConvertTo-Json -Compress
    if (-not $result.success) { exit 1 }
    return
}
if ($Phase -eq 'Preflight') {
    Invoke-PublicReadOnlyPreflight -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 | ConvertTo-Json -Compress
    return
}
if ($Phase -eq 'LogProbe') {
    Invoke-PublicReadOnlyLogProbe -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 | ConvertTo-Json -Depth 30 -Compress
    return
}
$verified=Read-PublicVerifiedPlan -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256
$verified.Proof | ConvertTo-Json -Compress
