[CmdletBinding()]
param(
    [ValidateSet('Validate', 'Inspect', 'Finalize', 'Apply', 'Resume', 'ConfirmedRecovery')][string]$Mode = 'Validate',
    [Parameter(Mandatory = $true)][string]$ToolManifest,
    [Parameter(Mandatory = $true)][string]$ToolSha256,
    [Parameter(Mandatory = $true)][string]$InstallPackage,
    [Parameter(Mandatory = $true)][string]$PackageSha256,
    [string]$OutputDirectory,
    [string]$InspectPlanPath,
    [string]$InspectPlanSha256,
    [string]$InspectRunBindingPath,
    [string]$InspectRunBindingSha256,
    [string]$FinalizedPlanPath,
    [string]$FinalizedPlanSha256,
    [string]$FinalizedRunBindingPath,
    [string]$FinalizedRunBindingSha256,
    [string]$BackupReceipt,
    [string]$BackupReceiptSha256,
    [switch]$ConfirmedQuietWindow,
    [switch]$AllowIdleEmptyEventScheduler,
    [switch]$FailAfterFieldCreate
)
$ErrorActionPreference = 'Stop'
foreach ($module in @('Microsoft.PowerShell.Management', 'Microsoft.PowerShell.Utility')) {
    Import-Module ([IO.Path]::Combine($PSHOME, 'Modules', $module, ($module + '.psd1'))) -ErrorAction Stop
}
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..')).TrimEnd('\')
if ($root -ine 'F:\finance-system-1.0') { throw '本入口仅适用于既定项目。' }
if ($PSVersionTable.PSVersion.Major -ne 5 -or $PSVersionTable.PSVersion.Minor -ne 1) { throw '本入口使用Windows PowerShell 5.1。' }

function Local-Path([string]$Value) {
    $path = [IO.Path]::GetFullPath($Value)
    if (-not $path.StartsWith($root + '\', [StringComparison]::OrdinalIgnoreCase)) { throw '路径不在本项目内。' }
    $node = $path
    while ($node) {
        $item = $null
        try { $item = Get-Item -LiteralPath $node -Force -ErrorAction Stop }
        catch [System.Management.Automation.ItemNotFoundException] { }
        if ($item -and ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw '路径包含重解析对象。' }
        if ($node -eq $root) { break }
        $node = [IO.Path]::GetDirectoryName($node)
    }
    return $path.TrimEnd('\')
}
function File-Sha([string]$Path) {
    $item = Get-Item -LiteralPath $Path -Force
    if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw '文件类型不符。' }
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash
}
function Match-Hash([string]$Path, [string]$Expected) {
    if ($Expected -cnotmatch '^[0-9A-F]{64}$' -or (File-Sha $Path) -cne $Expected) { throw '文件版本不匹配。' }
}
function Same-Names($Actual, $Expected) {
    if (@($Actual).Count -ne @($Expected).Count -or
        @(Compare-Object -ReferenceObject @($Expected) -DifferenceObject @($Actual) -CaseSensitive).Count) { throw '文件集合不匹配。' }
}
function Assert-RuntimeToolFiles([string]$ToolDirectory, $ToolBinding) {
    $libraryDirectory = Local-Path (Join-Path $ToolDirectory 'libraries')
    Same-Names @(Get-ChildItem -LiteralPath $libraryDirectory -File -Recurse -Force | ForEach-Object {
        $_.FullName.Substring($ToolDirectory.Length + 1).Replace('\', '/')
    }) @($ToolBinding.libraries | ForEach-Object { $_.path })
    foreach ($library in $ToolBinding.libraries) { Match-Hash (Local-Path (Join-Path $ToolDirectory $library.path)) $library.sha256 }
    $directory = Local-Path (Join-Path $ToolDirectory 'classes')
    Same-Names @(Get-ChildItem -LiteralPath $directory -File -Recurse -Force | ForEach-Object {
        $_.FullName.Substring($directory.Length + 1).Replace('\', '/')
    }) @($ToolBinding.classes.PSObject.Properties.Name)
    foreach ($entry in @($ToolBinding.classes.PSObject.Properties)) {
        if ($entry.Name -cnotmatch '^com/fms/tenant/[A-Za-z0-9_$]+\.class$') { throw '类路径不符。' }
        Match-Hash (Local-Path (Join-Path $directory $entry.Name)) $entry.Value
    }
}
function Get-SafeInspectionDiagnostic([string]$Text) {
    $diagnostic = $Text.Trim()
    $safeReasons = @('CONNECTION_BOUNDARY', 'DATABASE_IDENTITY', 'INVENTORY_SHAPE', 'OBJECT_SET', 'DANGLING_IDENTITY',
        'DIRECTORY_RELATION', 'BASELINE_STRUCTURE', 'FIELD_STRUCTURE', 'VERSION_RECORDS', 'FIELD_STATE',
        'SOURCE_CHANGED', 'METADATA_RESULT', 'JDBC_FAILURE', 'COMMAND_FAILURE', 'DEPENDENCY_FAILURE')
    if ($diagnostic -cmatch '^TENANT_FIELD_INSPECT_FAILED stage=(INPUT|AUTHENTICATION|INSPECTION|OUTPUT) reason=([A-Z_]{3,40})( sqlState=[0-9A-Z]{5})?( vendorCode=-?[0-9]{1,10})?$' -and
        $safeReasons -ccontains $Matches[2]) { return $diagnostic }
    return $null
}

$manifest = Local-Path $ToolManifest
if ([IO.Path]::GetFileName($manifest) -cne 'tool-manifest.json') { throw '工具清单名称不符。' }
$tool = [IO.Path]::GetDirectoryName($manifest)
if (-not $tool.StartsWith((Join-Path $root 'tests\tmp') + '\', [StringComparison]::OrdinalIgnoreCase)) { throw '工具目录不符。' }
Match-Hash $manifest $ToolSha256
$binding = [IO.File]::ReadAllText($manifest, [Text.Encoding]::UTF8) | ConvertFrom-Json
if ($binding.formatVersion -isnot [int] -or $binding.formatVersion -ne 1 -or $binding.operation -cne 'TenantFieldInstall' -or
    $binding.mainClass -cne 'com.fms.tenant.TenantFieldInstallCommand' -or $binding.compileExit -ne 0 -or
    $binding.target.server -cne '127.0.0.1' -or $binding.target.port -ne 3306 -or
    $binding.target.database -cne 'finance_test' -or $binding.target.mysqlVersion -cne '8.0.12') { throw '工具用途或目标不符。' }
if ([IO.Path]::GetFullPath($binding.java.path) -ine 'F:\deve_env\java21\bin\java.exe' -or
    [IO.Path]::GetFullPath($binding.javac.path) -ine 'F:\deve_env\java21\bin\javac.exe') { throw '固定JDK路径不符。' }
Match-Hash $binding.java.path $binding.java.sha256
Match-Hash $binding.javac.path $binding.javac.sha256
$names = @('TenantFieldInstallCommand', 'TenantFieldInstallInspector', 'TenantFieldInstallPackage', 'TenantTableStructure',
    'TenantDirectoryIdentity', 'TenantCodeValidator', 'TenantLifecycleFenceException', 'TenantStatus',
    'TenantFieldTestBaseline', 'TenantFieldTestBaselineCommand', 'TenantFieldInstallExecutor')
Same-Names @($binding.sources | ForEach-Object { $_.path }) @($names | ForEach-Object { 'sources/' + $_ + '.java' })
foreach ($source in $binding.sources) { Match-Hash (Local-Path (Join-Path $tool $source.path)) $source.sha256 }
$libraryNames = @('jackson-annotations-2.17.3.jar', 'jackson-core-2.17.3.jar', 'jackson-databind-2.17.3.jar', 'mysql-connector-j-8.3.0.jar')
Same-Names @($binding.libraries | ForEach-Object { $_.path }) @($libraryNames | ForEach-Object { 'libraries/' + $_ })
$classDirectory = Local-Path (Join-Path $tool 'classes')
Assert-RuntimeToolFiles $tool $binding
$entries = @('scripts/prepare-tenant-field-install-tool.py', 'scripts/inspect-tenant-field-install.ps1',
    'scripts/test-db-credential-store.ps1', 'scripts/status-env.ps1', 'scripts/check-test.ps1',
    'docs-dev/runtime/current-environment-checklist.md', 'scripts/prepare-tenant-field-test-baseline.ps1',
    'scripts/backup-test-database.ps1')
Same-Names @($binding.entryInputs.PSObject.Properties.Name) $entries
foreach ($name in $entries) {
    $entry = $binding.entryInputs.PSObject.Properties[$name].Value
    if ($entry.path -cne ('entry-inputs/' + [IO.Path]::GetFileName($name))) { throw '入口快照路径不符。' }
    Match-Hash (Local-Path (Join-Path $root $name)) $entry.sha256
    Match-Hash (Local-Path (Join-Path $tool $entry.path)) $entry.sha256
}
$package = Local-Path $InstallPackage
if (-not ($package.StartsWith((Join-Path $root 'tests\tmp') + '\', [StringComparison]::OrdinalIgnoreCase) -or
    $package.StartsWith((Join-Path $root 'sql\install-packages') + '\', [StringComparison]::OrdinalIgnoreCase))) { throw '安装包目录不符。' }
if ($PackageSha256 -cne 'FAE5716FD8F7628C6CEE7213C65A2F9A8CAB81B6ECF67647811B30AA24C967C5') { throw '安装包版本未支持。' }
Match-Hash (Local-Path (Join-Path $package 'manifest.json')) $PackageSha256
$packageBinding = [IO.File]::ReadAllText((Join-Path $package 'manifest.json'), [Text.Encoding]::UTF8) | ConvertFrom-Json
Same-Names @(Get-ChildItem -LiteralPath $package -Force | ForEach-Object { $_.Name }) @('manifest.json', 'schema.sql', 'baseline-catalog.json', 'target-catalog.json', 'native-reference.json')
foreach ($entry in $packageBinding.files.PSObject.Properties) { Match-Hash (Local-Path (Join-Path $package $entry.Name)) $entry.Value }
if ($FailAfterFieldCreate -and $Mode -cne 'Apply') { throw 'FIELD_CONTROLLED_FAILURE_REQUIRES_APPLY' }
if ($Mode -eq 'Validate') { Write-Output 'TENANT_FIELD_TOOL_VALIDATE_OK'; return }
if (-not $OutputDirectory) { throw '具名维护需要输出目录。' }
$output = Local-Path $OutputDirectory
$requiresExisting = $Mode -cin @('Resume','ConfirmedRecovery')
if (((Test-Path -LiteralPath $output) -ne $requiresExisting) -or -not (Test-Path -LiteralPath ([IO.Path]::GetDirectoryName($output)) -PathType Container) -or
    -not ($output.StartsWith((Join-Path $root 'tests\tmp') + '\', [StringComparison]::OrdinalIgnoreCase) -or
          $output.StartsWith((Join-Path $root 'docs-dev\runtime\test\field-installs') + '\', [StringComparison]::OrdinalIgnoreCase))) { throw '输出目录不符或已存在。' }

if ($Mode -ceq 'Inspect') {
foreach ($script in @('status-env.ps1', 'check-test.ps1')) {
    $windowsPowerShell = Join-Path ([Environment]::GetFolderPath('System')) 'WindowsPowerShell\v1.0\powershell.exe'
    $preflightCode = '$ErrorActionPreference=''Stop''; '
    foreach ($module in @('Microsoft.PowerShell.Management', 'Microsoft.PowerShell.Utility', 'Microsoft.PowerShell.Security')) {
        $path = [IO.Path]::Combine($PSHOME, 'Modules', $module, ($module + '.psd1'))
        $preflightCode += "Import-Module '" + $path.Replace("'", "''") + "' -ErrorAction Stop; "
    }
    $preflightCode += "& '" + (Join-Path $PSScriptRoot $script).Replace("'", "''") + "'"
    $result = & $windowsPowerShell -NoProfile -Command $preflightCode 2>&1
    if ($LASTEXITCODE -ne 0 -or ($script -ceq 'check-test.ps1' -and ($result -join "`n") -notmatch '(?m)^TEST_CHECK_OK(?:\s|$)')) { throw '固定测试环境前置检查未通过。' }
}
}
Import-Module ([IO.Path]::Combine($PSHOME, 'Modules', 'Microsoft.PowerShell.Security', 'Microsoft.PowerShell.Security.psd1')) -ErrorAction Stop
. (Join-Path $PSScriptRoot 'test-db-credential-store.ps1')
if ($Mode -cne 'Inspect') {
    if (-not $ConfirmedQuietWindow -or -not $BackupReceipt -or $BackupReceiptSha256 -cnotmatch '^[A-F0-9]{64}$') { throw 'FIELD_MAINTENANCE_GATES_REQUIRED' }
    if ($Mode -cin @('Apply','Resume','ConfirmedRecovery') -and -not $output.StartsWith((Join-Path $root 'tests\tmp') + '\', [StringComparison]::OrdinalIgnoreCase)) { throw 'FIELD_JOURNAL_PATH_REJECTED' }
    function Read-FieldInput([string]$Path, [string]$Sha256, [string]$Leaf) {
        $resolved = Local-Path $Path
        if ((Split-Path -Leaf $resolved) -cne $Leaf -or -not ($resolved.StartsWith((Join-Path $root 'tests\tmp') + '\', [StringComparison]::OrdinalIgnoreCase) -or
                $resolved.StartsWith((Join-Path $root 'docs-dev\runtime\test\field-installs') + '\', [StringComparison]::OrdinalIgnoreCase))) { throw 'FIELD_INPUT_PATH_REJECTED' }
        Match-Hash $resolved $Sha256
        return ([IO.File]::ReadAllText($resolved, [Text.UTF8Encoding]::new($false,$true)) | ConvertFrom-Json)
    }
    function Test-FieldRunBindingTypes([object]$Value) {
        if ($Value.formatVersion -isnot [int] -or $Value.formatVersion -ne 1 -or
            $Value.processExit -isnot [int] -or $Value.processExit -ne 0 -or
            $Value.connectionClosedBeforeReceipt -isnot [bool] -or -not $Value.connectionClosedBeforeReceipt -or
            $Value.privateDirectoryRemoved -isnot [bool] -or -not $Value.privateDirectoryRemoved -or
            $Value.realCredentialValueWritten -isnot [bool] -or $Value.realCredentialValueWritten) { return $false }
        foreach ($name in @('operation','toolSha256','packageSha256','planSha256','powershell')) {
            if ($Value.PSObject.Properties[$name].Value -isnot [string]) { return $false }
        }
        return $true
    }
    if ($Mode -ceq 'Finalize') {
        $inspectInput = Read-FieldInput $InspectPlanPath $InspectPlanSha256 'inspect-plan.json'
        $inspectBindingInput = Read-FieldInput $InspectRunBindingPath $InspectRunBindingSha256 'inspect-run-binding.json'
        $fieldInspection = $inspectInput.inspection
        if (-not (Test-FieldRunBindingTypes $inspectBindingInput) -or
            $inspectInput.formatVersion -isnot [int] -or $inspectInput.formatVersion -ne 1 -or
            $inspectInput.readOnly -isnot [bool] -or $inspectInput.readOnly -cne $true -or
            $inspectInput.declaredToolBindingSha256 -cne $ToolSha256 -or $inspectInput.packageDirectory -cne $package -or
            $inspectBindingInput.toolSha256 -cne $ToolSha256 -or $inspectBindingInput.planSha256 -cne $InspectPlanSha256 -or
            $inspectBindingInput.operation -cne 'Inspect' -or $inspectBindingInput.packageSha256 -cne $PackageSha256 -or
            $inspectBindingInput.processExit -ne 0 -or $inspectBindingInput.connectionClosedBeforeOutput -isnot [bool] -or $inspectBindingInput.connectionClosedBeforeOutput -cne $true -or
            $inspectBindingInput.privateDirectoryRemoved -cne $true -or $inspectBindingInput.realCredentialValueWritten -cne $false -or
            $inspectBindingInput.powershell -cnotmatch '^5[.]1[.]') { throw 'FIELD_INSPECT_BINDING_REJECTED' }
    } else {
        $finalizedInput = Read-FieldInput $FinalizedPlanPath $FinalizedPlanSha256 'finalized-plan.json'
        $finalizedBindingInput = Read-FieldInput $FinalizedRunBindingPath $FinalizedRunBindingSha256 'finalize-run-binding.json'
        $fieldInspection = $finalizedInput.inspection
        if (-not (Test-FieldRunBindingTypes $finalizedBindingInput) -or
            $finalizedInput.formatVersion -isnot [int] -or $finalizedInput.formatVersion -ne 1 -or
            $finalizedInput.gates.allowIdleEmptyEventScheduler -isnot [bool] -or
            $finalizedInput.packageDirectory -cne $package -or $finalizedInput.gates.toolSha256 -cne $ToolSha256 -or
            $finalizedInput.gates.backupReceiptSha256 -cne $BackupReceiptSha256 -or
            $finalizedInput.backupReceiptPath -cne [IO.Path]::GetFullPath($BackupReceipt) -or
            $finalizedInput.gates.allowIdleEmptyEventScheduler -cne [bool]$AllowIdleEmptyEventScheduler -or
            $finalizedBindingInput.operation -cne 'Finalize' -or $finalizedBindingInput.planSha256 -cne $FinalizedPlanSha256 -or
            $finalizedBindingInput.toolSha256 -cne $ToolSha256 -or $finalizedBindingInput.packageSha256 -cne $PackageSha256 -or
            $finalizedBindingInput.processExit -ne 0 -or $finalizedBindingInput.connectionClosedBeforeReceipt -cne $true -or
            $finalizedBindingInput.privateDirectoryRemoved -cne $true -or
            $finalizedBindingInput.realCredentialValueWritten -cne $false -or $finalizedBindingInput.powershell -cnotmatch '^5[.]1[.]' -or
            $finalizedBindingInput.originalKeepSha256 -cne $finalizedInput.gates.keepSha256 -or
            $finalizedBindingInput.backupReceiptSha256 -cne $BackupReceiptSha256) { throw 'FIELD_FINALIZED_BINDING_REJECTED' }
    }
    if ($fieldInspection.formatVersion -isnot [int] -or $fieldInspection.formatVersion -ne 1 -or
        @($fieldInspection.keepTables | Where-Object { $_ -isnot [string] }).Count -gt 0) { throw 'FIELD_INSPECTION_TYPES_REJECTED' }
    # 复用既有备份函数；点源不运行默认Create，也不将本Plan交给旧迁移恢复器。
    . (Join-Path $PSScriptRoot 'backup-test-database.ps1') -Phase ReadFieldBaselineKeep -ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
    Assert-FieldBaselineReceiptFiles -Path $BackupReceipt
    Match-Hash $BackupReceipt $BackupReceiptSha256
    Test-Receipt -Path $BackupReceipt
    Match-Hash $BackupReceipt $BackupReceiptSha256
    $fieldReceipt = [IO.File]::ReadAllText($BackupReceipt, [Text.UTF8Encoding]::new($false,$true)) | ConvertFrom-Json
    if ($fieldReceipt.source_sha256 -isnot [string] -or $fieldReceipt.source_sha256 -cnotmatch '^[A-Fa-f0-9]{64}$' -or
        $fieldReceipt.quiet_window_confirmed -isnot [bool] -or $fieldReceipt.quiet_window_confirmed -cne $true -or
        $fieldReceipt.allow_idle_empty_event_scheduler -isnot [bool] -or $fieldReceipt.allow_idle_empty_event_scheduler -cne [bool]$AllowIdleEmptyEventScheduler) { throw 'FIELD_BACKUP_BOUNDARY_REJECTED' }
    $fieldSourceSha256 = $fieldReceipt.source_sha256.ToUpperInvariant()
    if ($Mode -cne 'Finalize' -and $fieldSourceSha256 -cne $finalizedInput.gates.backupSourceSha256) { throw 'FIELD_BACKUP_BOUNDARY_REJECTED' }
    if ($Mode -cin @('Finalize','Apply')) {
        $guardResult = @(& (Join-Path $PSScriptRoot 'backup-test-database.ps1') -Phase Guard -ReceiptPath $BackupReceipt -ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler)
        if ($guardResult -cnotcontains 'TEST_DATABASE_BACKUP_GUARD_OK') { throw 'FIELD_BACKUP_GUARD_FAILED' }
    }
    $script:clientIsolationDirectory = Split-Path -Parent ([IO.Path]::GetFullPath($BackupReceipt))
    Assert-BackupQuietWindow
    $fieldDigestVersion = Get-ReceiptDigestVersion -ReceiptData $fieldReceipt
    $fieldKeepNames = @($fieldInspection.keepTables)
    $fieldKeepSha256 = (Get-DatabaseDigest -TableNames $fieldKeepNames -DigestSchemaVersion $fieldDigestVersion).ToUpperInvariant()
    if ($Mode -cne 'Finalize' -and $fieldKeepSha256 -cne $finalizedInput.gates.keepSha256) { throw 'FIELD_ORIGINAL_KEEP_CHANGED' }
    Assert-BackupQuietWindow
    Match-Hash $BackupReceipt $BackupReceiptSha256
}
$classpath = $classDirectory + ';' + (($binding.libraries | ForEach-Object { Join-Path $tool $_.path }) -join ';')
$arguments = @('-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', '-cp', $classpath,
    $binding.mainClass, $Mode, $package, $PackageSha256, $output, $ToolSha256)
if ($Mode -ceq 'Finalize') {
    $arguments += @((Local-Path $InspectPlanPath),$InspectPlanSha256,(Local-Path $InspectRunBindingPath),$InspectRunBindingSha256,
        [IO.Path]::GetFullPath($BackupReceipt),$BackupReceiptSha256,$fieldSourceSha256,$fieldKeepSha256,([bool]$AllowIdleEmptyEventScheduler).ToString().ToLowerInvariant())
} elseif ($Mode -cin @('Apply','Resume','ConfirmedRecovery')) {
    $arguments += @((Local-Path $FinalizedPlanPath),$FinalizedPlanSha256,(Local-Path $FinalizedRunBindingPath),$FinalizedRunBindingSha256)
}
if ($Mode -ceq 'Apply') { $arguments += ([bool]$FailAfterFieldCreate).ToString().ToLowerInvariant() }
foreach ($argument in $arguments) { if ($argument -match '["\r\n\x00]' -or $argument.EndsWith('\')) { throw '命令参数不符。' } }
$start = [Diagnostics.ProcessStartInfo]::new()
$start.FileName = $binding.java.path
$start.Arguments = ($arguments | ForEach-Object { '"' + $_ + '"' }) -join ' '
$start.UseShellExecute = $false
$start.CreateNoWindow = $true
$start.RedirectStandardOutput = $true
$start.RedirectStandardError = $true
$start.StandardOutputEncoding = [Text.Encoding]::UTF8
$start.StandardErrorEncoding = [Text.Encoding]::UTF8
foreach ($name in @('JAVA_TOOL_OPTIONS', '_JAVA_OPTIONS', 'JDK_JAVA_OPTIONS', 'JDK_JAVAC_OPTIONS', 'CLASSPATH', 'MYSQL_PWD')) { [void]$start.EnvironmentVariables.Remove($name) }
$process = [Diagnostics.Process]::new()
$process.StartInfo = $start
$started = $false
$private = $null
$receipt = $null
try {
    $private = New-TestPrivateClientDirectory
    $start.WorkingDirectory = $private
    $start.EnvironmentVariables['MYSQL_PWD'] = Get-LocalMySqlAdminSecret
    if (-not $process.Start()) { throw '具名维护进程未启动。' }
    $started = $true
    [void]$start.EnvironmentVariables.Remove('MYSQL_PWD')
    $stdout = $process.StandardOutput.ReadToEndAsync()
    $stderr = $process.StandardError.ReadToEndAsync()
    if (-not $process.WaitForExit(120000)) { throw '具名维护超时；保留已记录的执行事实，不自动恢复。' }
    $text = $stdout.GetAwaiter().GetResult()
    $errorText = $stderr.GetAwaiter().GetResult()
    $expectedResult = 'TENANT_FIELD_' + $Mode.ToUpperInvariant() + '_OK'
    if ($process.ExitCode -ne 0 -or $text.Trim() -cne $expectedResult -or $errorText.Length -ne 0) {
        $diagnostic = if ($Mode -ceq 'Inspect') { Get-SafeInspectionDiagnostic $errorText } else { $null }
        if ($diagnostic) { throw ('只读核查失败；javaExit=' + $process.ExitCode + '；' + $diagnostic) }
        throw ('具名维护未完成；javaExit=' + $process.ExitCode + '；保留执行事实，不自动重试或恢复。')
    }
    $plan = if ($Mode -ceq 'Inspect') { Local-Path (Join-Path $output 'inspect-plan.json') }
        elseif ($Mode -ceq 'Finalize') { Local-Path (Join-Path $output 'finalized-plan.json') }
        else { Local-Path $FinalizedPlanPath }
    Match-Hash $manifest $ToolSha256
    Assert-RuntimeToolFiles $tool $binding
    Match-Hash $binding.java.path $binding.java.sha256
    foreach ($name in $entries) { Match-Hash (Local-Path (Join-Path $root $name)) $binding.entryInputs.PSObject.Properties[$name].Value.sha256 }
    Match-Hash (Local-Path (Join-Path $package 'manifest.json')) $PackageSha256
    foreach ($entry in $packageBinding.files.PSObject.Properties) { Match-Hash (Local-Path (Join-Path $package $entry.Name)) $entry.Value }
    if ($Mode -cne 'Inspect') {
        Match-Hash $BackupReceipt $BackupReceiptSha256
        Test-Receipt -Path $BackupReceipt
        Assert-BackupQuietWindow
        $afterKeepSha256 = (Get-DatabaseDigest -TableNames $fieldKeepNames -DigestSchemaVersion $fieldDigestVersion).ToUpperInvariant()
        if ($afterKeepSha256 -cne $fieldKeepSha256) { throw 'FIELD_ORIGINAL_KEEP_CHANGED_AFTER_EXECUTION' }
        Assert-BackupQuietWindow
        Match-Hash $BackupReceipt $BackupReceiptSha256
        if ($Mode -ceq 'Finalize') {
            Match-Hash (Local-Path $InspectPlanPath) $InspectPlanSha256
            Match-Hash (Local-Path $InspectRunBindingPath) $InspectRunBindingSha256
        } else {
            Match-Hash (Local-Path $FinalizedPlanPath) $FinalizedPlanSha256
            Match-Hash (Local-Path $FinalizedRunBindingPath) $FinalizedRunBindingSha256
        }
    }
    $receipt = [ordered]@{ formatVersion = 1; operation = $Mode; toolManifest = $manifest; toolSha256 = $ToolSha256;
        packageSha256 = $PackageSha256; planSha256 = (File-Sha $plan); processExit = 0; powershell = $PSVersionTable.PSVersion.ToString();
        javaSha256 = $binding.java.sha256; arguments = $arguments; connectionClosedBeforeOutput = ($Mode -cin @('Inspect','Finalize'));
        connectionClosedBeforeReceipt = $true;
        realCredentialValueWritten = $false; completedUtc = [DateTime]::UtcNow.ToString('o') }
    if ($Mode -cne 'Inspect') {
        $receipt['backupReceiptSha256'] = $BackupReceiptSha256
        $receipt['originalKeepSha256'] = $afterKeepSha256
    }
} finally {
    Close-TestMySqlClientProcess -Process $process -Started $started
    if ($private) { Remove-TestPrivateClientDirectory -Directory $private }
}
if (-not $receipt -or (Test-Path -LiteralPath $private)) { throw '只读执行未取得完整回执或私有目录未清理。' }
$receipt['privateDirectoryRemoved'] = $true
$bytes = [Text.Encoding]::UTF8.GetBytes(($receipt | ConvertTo-Json -Depth 8) + "`n")
$receiptPath = if ($Mode -cin @('Inspect','Finalize')) { Join-Path $output ($Mode.ToLowerInvariant() + '-run-binding.json') }
    else { $output + '.' + $Mode.ToLowerInvariant() + '-run-binding-' + [Guid]::NewGuid().ToString('N') + '.json' }
$stream = [IO.File]::Open($receiptPath, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
try { $stream.Write($bytes, 0, $bytes.Length); $stream.Flush($true) } finally { $stream.Dispose() }
Write-Output ('TENANT_FIELD_' + $Mode.ToUpperInvariant() + '_ENTRY_OK')
