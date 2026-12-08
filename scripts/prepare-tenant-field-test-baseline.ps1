[CmdletBinding()]
param(
    [ValidateSet('Validate','Prepare','ConfirmedRecovery')][string]$Action = 'Validate',
    [Parameter(Mandatory = $true)][string]$ToolManifest,
    [Parameter(Mandatory = $true)][string]$ToolSha256,
    [Parameter(Mandatory = $true)][string]$InstallPackage,
    [Parameter(Mandatory = $true)][string]$PackageSha256,
    [Parameter(Mandatory = $true)][string]$FixturePlan,
    [Parameter(Mandatory = $true)][string]$FixturePlanSha256,
    [string]$PreparationOutput,
    [string]$BackupReceipt,
    [string]$BackupReceiptSha256,
    [switch]$ConfirmedQuietWindow,
    [switch]$AllowIdleEmptyEventScheduler
)
$ErrorActionPreference = 'Stop'
# 复用完整工具、JDK、库、入口与包的只读核验；自身参数避开被点源脚本的参数名。
. (Join-Path $PSScriptRoot 'inspect-tenant-field-install.ps1') -Mode Validate -ToolManifest $ToolManifest -ToolSha256 $ToolSha256 -InstallPackage $InstallPackage -PackageSha256 $PackageSha256 `
    -BackupReceipt $BackupReceipt -BackupReceiptSha256 $BackupReceiptSha256 -ConfirmedQuietWindow:$ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
$baselinePlan = Local-Path $FixturePlan
if ($FixturePlanSha256 -cne '3B78AA94AB9102FC898717156A12DA4402C37F2AE8B869C6864751D87F5F8821') { throw 'BASELINE_PLAN_UNSUPPORTED' }
Match-Hash $baselinePlan $FixturePlanSha256
if ($Action -ceq 'Validate') { Write-Output 'TENANT_FIELD_BASELINE_ENTRY_VALIDATE_OK'; return }
if (-not $PreparationOutput -or -not $BackupReceipt -or $BackupReceiptSha256 -cnotmatch '^[0-9A-F]{64}$' -or -not $ConfirmedQuietWindow) {
    throw 'BASELINE_PREPARATION_GATES_REQUIRED'
}
$baselineOutput = Local-Path $PreparationOutput
$baselineRecovery = $Action -ceq 'ConfirmedRecovery'
if (-not $baselineOutput.StartsWith((Join-Path $root 'tests\tmp') + '\', [StringComparison]::OrdinalIgnoreCase) -or
    ((Test-Path -LiteralPath $baselineOutput) -ne $baselineRecovery) -or
    -not (Test-Path -LiteralPath (Split-Path -Parent $baselineOutput) -PathType Container)) { throw 'BASELINE_OUTPUT_REJECTED' }
$baselineJournal = Local-Path (Join-Path $baselineOutput 'journal')
$baselineRecoveryBefore = @()
if ($baselineRecovery) {
    if (-not (Test-Path -LiteralPath $baselineJournal -PathType Container)) { throw 'BASELINE_RECOVERY_JOURNAL_REQUIRED' }
    $baselineRecoveryBefore = @(Get-ChildItem -LiteralPath $baselineJournal -Directory | ForEach-Object { $_.Name })
    $baselineOutput = Join-Path $baselineOutput ('recovery-operation-' + [Guid]::NewGuid().ToString('N'))
}
Import-Module (Join-Path $PSHOME 'Modules\Microsoft.PowerShell.Security\Microsoft.PowerShell.Security.psd1') -ErrorAction Stop
. (Join-Path $root 'scripts\backup-test-database.ps1') -Phase ReadFieldBaselineKeep -ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
Assert-FieldBaselineReceiptFiles -Path $BackupReceipt
$baselineReceiptRaw = [IO.File]::ReadAllBytes($BackupReceipt)
$baselineHash = [Security.Cryptography.SHA256]::Create()
try { $baselineRawSha = [BitConverter]::ToString($baselineHash.ComputeHash($baselineReceiptRaw)).Replace('-', '') }
finally { $baselineHash.Dispose() }
if ($baselineRawSha -cne $BackupReceiptSha256) { throw 'BASELINE_BACKUP_CHANGED' }
$baselineReceipt = [Text.UTF8Encoding]::new($false, $true).GetString($baselineReceiptRaw) | ConvertFrom-Json
if ($baselineReceipt.source_sha256 -isnot [string] -or $baselineReceipt.source_sha256 -cnotmatch '^[0-9A-Fa-f]{64}$' -or
    $baselineReceipt.quiet_window_confirmed -isnot [bool] -or -not $baselineReceipt.quiet_window_confirmed -or
    $baselineReceipt.allow_idle_empty_event_scheduler -isnot [bool] -or
    $baselineReceipt.allow_idle_empty_event_scheduler -ne $AllowIdleEmptyEventScheduler.IsPresent) { throw 'BASELINE_BACKUP_BOUNDARY' }
$baselineSourceSha256 = $baselineReceipt.source_sha256.ToUpperInvariant()
[void][IO.Directory]::CreateDirectory($baselineOutput)
$baselineVerify = @(& (Join-Path $root 'scripts\backup-test-database.ps1') -Phase Verify -ReceiptPath $BackupReceipt)
[IO.File]::WriteAllLines((Join-Path $baselineOutput 'backup-verify.log'), [string[]]$baselineVerify, [Text.UTF8Encoding]::new($false))
if ($baselineRecovery) {
    $baselineBeforeKeepRaw = @(& (Join-Path $root 'scripts\backup-test-database.ps1') -Phase ReadFieldBaselineKeep -ReceiptPath $BackupReceipt -PlanPath $baselinePlan -ConfirmedPlanSha256 $FixturePlanSha256 -ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler) -join [Environment]::NewLine
    [IO.File]::WriteAllText((Join-Path $baselineOutput 'original-keep-before.json'), $baselineBeforeKeepRaw, [Text.UTF8Encoding]::new($false))
    $baselineBeforeKeep = $baselineBeforeKeepRaw | ConvertFrom-Json
    if ($baselineBeforeKeep.originalObjectsUnchanged -isnot [bool] -or -not $baselineBeforeKeep.originalObjectsUnchanged) { throw 'BASELINE_ORIGINAL_KEEP_CHANGED' }
} else {
    $baselineGuard = @(& (Join-Path $root 'scripts\backup-test-database.ps1') -Phase Guard -ReceiptPath $BackupReceipt -ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler)
    if ($baselineGuard -cnotcontains 'TEST_DATABASE_BACKUP_GUARD_OK') { throw 'BASELINE_BACKUP_GUARD_FAILED' }
    [IO.File]::WriteAllLines((Join-Path $baselineOutput 'backup-guard.log'), [string[]]$baselineGuard, [Text.UTF8Encoding]::new($false))
}
Match-Hash $BackupReceipt $BackupReceiptSha256
Match-Hash $baselinePlan $FixturePlanSha256
$package = $package.TrimEnd('\')
$baselineClasspath = (@((Join-Path $tool 'classes')) + @($binding.libraries | ForEach-Object { Join-Path $tool $_.path })) -join ';'
$baselineArguments = @('-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-cp',$baselineClasspath,
    'com.fms.tenant.TenantFieldTestBaselineCommand',$Action,$baselinePlan,$FixturePlanSha256,$package,$baselineJournal,
    $ToolSha256,$BackupReceiptSha256,$baselineSourceSha256,$AllowIdleEmptyEventScheduler.IsPresent.ToString().ToLowerInvariant())
if (@($baselineArguments | Where-Object { $_ -match '["\r\n]' }).Count) { throw 'BASELINE_ARGUMENTS_REJECTED' }
$baselineStart = [Diagnostics.ProcessStartInfo]::new()
$baselineStart.FileName = $binding.java.path
$baselineStart.Arguments = ($baselineArguments | ForEach-Object { '"' + $_ + '"' }) -join ' '
$baselineStart.UseShellExecute = $false; $baselineStart.CreateNoWindow = $true
$baselineStart.RedirectStandardOutput = $true; $baselineStart.RedirectStandardError = $true
$baselineStart.StandardOutputEncoding = [Text.Encoding]::UTF8; $baselineStart.StandardErrorEncoding = [Text.Encoding]::UTF8
foreach ($name in @('JAVA_TOOL_OPTIONS','_JAVA_OPTIONS','JDK_JAVA_OPTIONS','JDK_JAVAC_OPTIONS','CLASSPATH','MYSQL_PWD')) { [void]$baselineStart.EnvironmentVariables.Remove($name) }
$baselineProcess = [Diagnostics.Process]::new(); $baselineProcess.StartInfo = $baselineStart
$baselinePrivate = $null; $baselineStarted = $false; $baselineExit = $null; $baselineDiagnostic = 'PROCESS_FAILED'
try {
    $baselinePrivate = New-TestPrivateClientDirectory
    $baselineStart.WorkingDirectory = $baselinePrivate
    $baselineStart.EnvironmentVariables['MYSQL_PWD'] = Get-LocalMySqlAdminSecret
    if (-not $baselineProcess.Start()) { throw 'BASELINE_PROCESS_START_FAILED' }
    $baselineStarted = $true
    [void]$baselineStart.EnvironmentVariables.Remove('MYSQL_PWD')
    $baselineStdoutTask = $baselineProcess.StandardOutput.ReadToEndAsync(); $baselineStderrTask = $baselineProcess.StandardError.ReadToEndAsync()
    if (-not $baselineProcess.WaitForExit(180000)) { $baselineDiagnostic = 'PROCESS_TIMED_OUT' }
    else {
        $baselineExit = $baselineProcess.ExitCode
        $baselineStdout = $baselineStdoutTask.GetAwaiter().GetResult(); $baselineStderr = $baselineStderrTask.GetAwaiter().GetResult()
        $baselineExpected = if ($baselineRecovery) { 'TENANT_FIELD_BASELINE_RECOVERY_CORE_OK' } else { 'TENANT_FIELD_BASELINE_CORE_OK' }
        if ($baselineExit -eq 0 -and $baselineStdout.Trim() -ceq $baselineExpected -and -not $baselineStderr) { $baselineDiagnostic = 'CORE_OK' }
        else {
            $baselineDiagnostic = 'CORE_FAILED'
            if ($baselineStderr.Trim() -cmatch '^TENANT_FIELD_BASELINE_FAILED stage=(INPUT|AUTHENTICATION|PREPARATION|RECOVERY) reason=(BASELINE_(PLAN|PACKAGE|SOURCE|OUTPUT|CONNECTION|DATABASE|LOCK|INVENTORY|CREATE_RESULT|NOT_EMPTY|SEED_RESULT|SEED_CONTENT|RELEASE_LOCK|QUIET|PROGRAMMABLE|TRANSACTION|IDENTITY|STRUCTURE|METADATA|RECOVERY_(BINDING|WITNESS|OWNERSHIP_UNKNOWN|JOURNAL|SEED_WITNESS|TABLE_MISSING|TABLE_REAPPEARED|DROP_UNKNOWN|NOT_EMPTY|SEED_CHANGED|DROP_RESULT|INCOMPLETE|ORIGINAL_KEEP_CHANGED))|JDBC_FAILURE|REJECTED|DEPENDENCY_FAILURE)$') {
                $baselineDiagnostic = $baselineStderr.Trim()
            }
        }
    }
} catch {
    $baselineDiagnostic = 'PROCESS_FAILED'
} finally {
    [void]$baselineStart.EnvironmentVariables.Remove('MYSQL_PWD')
    Close-TestMySqlClientProcess -Process $baselineProcess -Started $baselineStarted
    if ($baselinePrivate) { Remove-TestPrivateClientDirectory -Directory $baselinePrivate }
}
. (Join-Path $PSScriptRoot 'inspect-tenant-field-install.ps1') -Mode Validate -ToolManifest $ToolManifest -ToolSha256 $ToolSha256 -InstallPackage $InstallPackage -PackageSha256 $PackageSha256 `
    -BackupReceipt $BackupReceipt -BackupReceiptSha256 $BackupReceiptSha256 -ConfirmedQuietWindow:$ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
Match-Hash $baselinePlan $FixturePlanSha256
Match-Hash $BackupReceipt $BackupReceiptSha256
$baselineKeepRaw = @(& (Join-Path $root 'scripts\backup-test-database.ps1') -Phase ReadFieldBaselineKeep -ReceiptPath $BackupReceipt -PlanPath $baselinePlan -ConfirmedPlanSha256 $FixturePlanSha256 -ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler) -join [Environment]::NewLine
[IO.File]::WriteAllText((Join-Path $baselineOutput 'original-keep.json'), $baselineKeepRaw, [Text.UTF8Encoding]::new($false))
$baselineKeep = $baselineKeepRaw | ConvertFrom-Json
$baselineComplete = Join-Path $baselineJournal 'core-completed.json'
if ($baselineRecovery) {
    $baselineNewRecovery = @(Get-ChildItem -LiteralPath $baselineJournal -Directory | Where-Object { $_.Name -cnotin $baselineRecoveryBefore })
    $baselineComplete = if ($baselineNewRecovery.Count -eq 1) { Join-Path $baselineNewRecovery[0].FullName 'completed.json' } else { '' }
}
$baselineTargetState = if ($baselineRecovery) { $baselineKeep.currentTableCount -eq $baselineKeep.originalTableCount }
    else { $baselineKeep.fixtureTargetSetComplete -is [bool] -and $baselineKeep.fixtureTargetSetComplete }
$baselineSuccess = $baselineDiagnostic -ceq 'CORE_OK' -and $baselineKeep.originalObjectsUnchanged -is [bool] -and $baselineKeep.originalObjectsUnchanged -and
    $baselineTargetState -and $baselineComplete -and (Test-Path -LiteralPath $baselineComplete -PathType Leaf)
$baselineJournalFiles = @()
$baselineRecoveryFiles = @()
if (Test-Path -LiteralPath $baselineJournal -PathType Container) {
    $baselineJournalFiles = @(Get-ChildItem -LiteralPath (Local-Path $baselineJournal) -Force | ForEach-Object {
        if ($_.PSIsContainer) {
            if ($_.Name -cmatch '^recovery-[a-f0-9]{32}$') { return }
            throw 'BASELINE_JOURNAL_OBJECT_REJECTED'
        }
        $path = Local-Path $_.FullName
        [ordered]@{ name = $_.Name; sha256 = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash }
    })
}
if ($baselineRecovery -and $baselineNewRecovery.Count -eq 1) {
    $baselineRecoveryFiles = @(Get-ChildItem -LiteralPath (Local-Path $baselineNewRecovery[0].FullName) -Force | ForEach-Object {
        if ($_.PSIsContainer -or $_.Name -cnotmatch '^(binding[.]json|completed[.]json|[0-9]{3}-(started|dropped)[.]json)$') { throw 'BASELINE_RECOVERY_JOURNAL_OBJECT_REJECTED' }
        $path = Local-Path $_.FullName
        [ordered]@{ name = $_.Name; sha256 = (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash }
    })
}
$baselineOutcome = [ordered]@{ formatVersion = 1; operation = $(if ($baselineRecovery) { 'RecoverFieldTestBaseline' } else { 'PrepareFieldTestBaseline' }); succeeded = $baselineSuccess;
    toolManifestSha256 = $ToolSha256; fixturePlanSha256 = $FixturePlanSha256; backupReceiptSha256 = $BackupReceiptSha256;
    javaExit = $baselineExit; diagnostic = $baselineDiagnostic; processStarted = $baselineStarted; processClosedOrNotStarted = $true; privateDirectoryRemoved = $true;
    originalKeepSha256 = (Get-FileHash -LiteralPath (Join-Path $baselineOutput 'original-keep.json') -Algorithm SHA256).Hash;
    actualArguments = $baselineArguments; journalFiles = $baselineJournalFiles; recoveryJournalFiles = $baselineRecoveryFiles; automaticRetryOrCleanupAllowed = $false;
    interruption = '失败或未知结果仅保留见证和原对象保全结果，不推断目标归属，不自动重跑、补写或删除。' }
[IO.File]::WriteAllText((Join-Path $baselineOutput 'preparation-outcome.json'), ($baselineOutcome | ConvertTo-Json -Depth 8), [Text.UTF8Encoding]::new($false))
if (-not $baselineSuccess) { throw 'BASELINE_PREPARATION_INCOMPLETE_REQUIRES_INVESTIGATION' }
Write-Output $(if ($baselineRecovery) { 'TENANT_FIELD_BASELINE_RECOVERY_ENTRY_OK' } else { 'TENANT_FIELD_BASELINE_ENTRY_OK' })
