[CmdletBinding()]
param(
    [switch]$ConfirmedMetadataCalibration,
    [switch]$AdoptCandidate,
    [string]$FrozenSourceRoot,
    [string]$ExpectedCatalogSha256,
    [string]$CandidatePath,
    [string]$ExpectedCandidateSha256
)

$ErrorActionPreference = 'Stop'
$script:NativeCalibrationDotSourced = $MyInvocation.InvocationName -eq '.'
$script:NativeCalibrationRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
. (Join-Path $PSScriptRoot 'rebuild-test-table-groups.ps1')

function ConvertFrom-TenantNativeShowRows {
    param([Parameter(Mandatory = $true)][string[]]$Rows, [Parameter(Mandatory = $true)]$References)
    if ($Rows.Count -eq 0 -or $Rows[0] -cnotmatch '^FMS_NATIVE_VERSION\|(8\.[0-9]+\.[0-9]+)$') { throw '原生结构参照缺少明确的MySQL版本。' }
    $version = $Matches[1]
    $position = 1
    $tables = [Collections.Generic.List[object]]::new()
    foreach ($reference in $References) {
        $begin = 'FMS_NATIVE_BEGIN|' + $reference.LogicalName
        $end = 'FMS_NATIVE_END|' + $reference.LogicalName
        if ($position -ge $Rows.Count -or $Rows[$position] -cne $begin) { throw '原生结构参照开始边界不一致。' }
        $position++
        $prefix = [string]$reference.Reference + "`t"
        if ($position -ge $Rows.Count -or -not $Rows[$position].StartsWith($prefix, [StringComparison]::Ordinal)) { throw '原生结构参照缺少唯一SHOW结果。' }
        $show = [Collections.Generic.List[string]]::new()
        $show.Add($Rows[$position].Substring($prefix.Length))
        $position++
        while ($position -lt $Rows.Count -and $Rows[$position] -cne $end) {
            if ($Rows[$position].StartsWith('FMS_NATIVE_', [StringComparison]::Ordinal)) { throw '原生结构参照边界交错。' }
            $show.Add($Rows[$position])
            $position++
        }
        if ($position -ge $Rows.Count) { throw '原生结构参照结束边界缺失。' }
        $position++
        $nativeCreate = $show -join "`n"
        $expectedHeader = 'CREATE TEMPORARY TABLE `' + $reference.Reference + '` ('
        if (-not $nativeCreate.StartsWith($expectedHeader, [StringComparison]::Ordinal)) { throw '原生结构参照的CREATE表头不一致。' }
        $tables.Add([pscustomobject][ordered]@{ name=$reference.LogicalName; reference_name=$reference.Reference; show_create=$nativeCreate })
    }
    if ($position -ne $Rows.Count) { throw '原生结构参照包含额外结果。' }
    return [pscustomobject]@{ MySqlVersion=$version; Tables=@($tables.ToArray()) }
}

function Set-TenantNativeStructureReferenceText {
    param([Parameter(Mandatory = $true)][string]$CatalogText, [Parameter(Mandatory = $true)]$Reference)
    $before = $CatalogText | ConvertFrom-Json
    $closing = $CatalogText.LastIndexOf('}')
    if ($closing -lt 0) { throw '表目录JSON根边界无效。' }
    $eol = if ($CatalogText.Contains("`r`n")) { "`r`n" } else { "`n" }
    if ($null -ne $before.PSObject.Properties['native_structure_reference']) {
        $property = [regex]::Match($CatalogText, '(?m)^  "native_structure_reference"\s*:')
        if (-not $property.Success) { throw '既有派生参照不符合目录生成格式。' }
        $prefix = $CatalogText.Substring(0, $property.Index).TrimEnd()
        if (-not $prefix.EndsWith(',', [StringComparison]::Ordinal)) { throw '派生参照前的目录边界无效。' }
        $prefix = $prefix.Substring(0, $prefix.Length - 1)
    } else {
        $prefix = $CatalogText.Substring(0, $closing).TrimEnd()
    }
    $referenceLines = @((ConvertTo-Json -InputObject $Reference -Depth 100) -split '\r?\n')
    $block = '  "native_structure_reference": ' + $referenceLines[0]
    for ($index = 1; $index -lt $referenceLines.Count; $index++) { $block += $eol + '  ' + $referenceLines[$index] }
    $afterText = $prefix + ',' + $eol + $block + $eol + $CatalogText.Substring($closing)
    $after = $afterText | ConvertFrom-Json
    $beforeNames = @($before.PSObject.Properties.Name | Where-Object { $_ -cne 'native_structure_reference' })
    $afterNames = @($after.PSObject.Properties.Name | Where-Object { $_ -cne 'native_structure_reference' })
    if (@(Compare-Object $beforeNames $afterNames -CaseSensitive).Count -ne 0) { throw '校准改变了派生字段以外的目录属性。' }
    foreach ($name in $beforeNames) {
        if ((ConvertTo-Json -InputObject $before.$name -Depth 100 -Compress) -cne (ConvertTo-Json -InputObject $after.$name -Depth 100 -Compress)) {
            throw '校准改变了既有业务表定义。'
        }
    }
    return $afterText
}

function Get-TenantCalibrationInput {
    param([string]$SourceRoot, [string]$CatalogSha256)
    if ($CatalogSha256 -cnotmatch '^[A-F0-9]{64}$') { throw '原生结构输入必须指定精确目录摘要。' }
    $compiled = Get-TenantTableCatalogDefinitions -ProjectRoot $SourceRoot -ForNativeReference
    if ($compiled.CatalogSha256 -cne $CatalogSha256) { throw '原生结构输入的目录摘要不一致。' }
    return $compiled
}

function Get-TenantCalibrationReferences {
    param($compiled)
    $enterprise = @($compiled.Definitions | Where-Object Ownership -CEQ 'enterprise')
    if ($enterprise.Count -ne $compiled.EnterpriseTableCount) { throw '企业表定义数量不一致。' }
    [string[]]$names = @($enterprise.Name)
    [Array]::Sort($names, [StringComparer]::Ordinal)
    $targets = @($names | ForEach-Object { [pscustomobject]@{ LogicalName=$_; TargetName=$_ } })
    foreach ($definition in $enterprise) {
        if ([regex]::Matches($definition.CreateSql, '\$\{tenant_code\}').Count -ne 1) { throw '企业占位符超出固定CREATE表头，不能直接冻结公共结构正文。' }
    }
    return @(Get-RebuildMetadataReferences -Definitions $compiled.Definitions -Targets $targets)
}

function New-TenantNativeStructureCandidate {
    param([string]$SourceRoot, [string]$CatalogSha256, [string]$OutputPath)
    foreach ($tool in 'calibrate-tenant-table-structure.ps1', 'tenant-table-catalog.ps1', 'rebuild-test-table-groups.ps1') {
        $currentTool = Get-FileHash -LiteralPath (Join-Path $PSScriptRoot $tool) -Algorithm SHA256
        $frozenTool = Get-FileHash -LiteralPath (Join-Path $SourceRoot ('scripts/' + $tool)) -Algorithm SHA256
        if ($currentTool.Hash -cne $frozenTool.Hash) { throw '采集及目录工具与冻结源码版本不一致。' }
    }
    $capture = Get-TenantNativeStructureCapture -SourceRoot $SourceRoot -CatalogSha256 $CatalogSha256
    $referenceData = $capture.Reference
    $rows = $capture.Rows
    $candidate = [pscustomobject][ordered]@{
        catalogSha256=$CatalogSha256
        definitionInputsSha256=$referenceData.definition_inputs_sha256
        rows=$rows
    }
    $bytes = [Text.UTF8Encoding]::new($false).GetBytes((ConvertTo-Json -InputObject $candidate -Depth 5) + [Environment]::NewLine)
    $stream = [IO.File]::Open($OutputPath, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write)
    try { $stream.Write($bytes, 0, $bytes.Length) } finally { $stream.Dispose() }
    return [pscustomobject][ordered]@{
        status='NATIVE_STRUCTURE_CANDIDATE_CAPTURED'
        catalogSha256=$CatalogSha256
        candidateSha256=(Get-FileHash -LiteralPath $OutputPath -Algorithm SHA256).Hash
        referenceCount=$referenceData.tables.Count
        candidatePath=$OutputPath
    }
}

function Get-TenantNativeStructureCapture {
    param([string]$SourceRoot, [string]$CatalogSha256, [switch]$RequireSourceAgreement)
    $compiled = Get-TenantCalibrationInput -SourceRoot $SourceRoot -CatalogSha256 $CatalogSha256
    $references = @(Get-TenantCalibrationReferences -Compiled $compiled)
    if ($RequireSourceAgreement) {
        $createByName = @{}
        foreach ($definition in $compiled.Definitions) { $createByName[$definition.Name] = $definition.CreateSql }
        $token = "'[^']*'|\x60(?<identifier>[a-zA-Z0-9_]+)\x60|[a-zA-Z0-9_]+|\S"
        foreach ($reference in $references) {
            $actual = $createByName[$reference.LogicalName]
            $expected = $reference.CreateSql
            $normalize = { param([string]$ddl)
                foreach ($match in [regex]::Matches($ddl.Substring($ddl.IndexOf('(')), $token)) {
                    if ($match.Groups['identifier'].Success) { $match.Groups['identifier'].Value } else { $match.Value }
                }
            }
            if (((& $normalize $actual) -join "`n") -cne ((& $normalize $expected) -join "`n")) {
                throw ('表目录的列、键或表选项与同版建表SQL不一致：' + $reference.LogicalName)
            }
        }
    }
    $sql = [Collections.Generic.List[string]]::new()
    $sql.Add("SELECT CONCAT('FMS_NATIVE_VERSION|',SUBSTRING_INDEX(VERSION(),'-',1));")
    foreach ($reference in $references) {
        $sql.Add("SELECT 'FMS_NATIVE_BEGIN|" + $reference.LogicalName + "';")
        $sql.Add($reference.CreateSql)
        $sql.Add('SHOW CREATE TABLE `' + $reference.Reference + '`;')
        $sql.Add('DROP TEMPORARY TABLE `' + $reference.Reference + '`;')
        $sql.Add("SELECT 'FMS_NATIVE_END|" + $reference.LogicalName + "';")
    }
    $rows = @(Invoke-RebuildMysql -Kind Verify -Sql ($sql -join "`n"))
    $stillCurrent = Get-TenantCalibrationInput -SourceRoot $SourceRoot -CatalogSha256 $CatalogSha256
    return [pscustomobject]@{
        Rows=$rows
        Reference=(ConvertTo-TenantCalibrationReference -Rows $rows -Compiled $stillCurrent -References $references)
    }
}

function ConvertTo-TenantCalibrationReference {
    param([string[]]$Rows, $Compiled, $References)
    $captured = ConvertFrom-TenantNativeShowRows -Rows $rows -References $references
    $referenceData = [pscustomobject][ordered]@{
        format_version=1
        definition_inputs_sha256=(Get-TenantDefinitionInputsSha256 -DefinitionInputs $compiled.DefinitionInputs)
        mysql_version=$captured.MySqlVersion
        tables=@($captured.Tables)
    }
    $null = Assert-TenantNativeStructureReference -Reference $referenceData -Definitions $compiled.Definitions -DefinitionInputs $compiled.DefinitionInputs
    return $referenceData
}

function Invoke-TenantNativeStructureAdoption {
    param([string]$CatalogSha256, [string]$InputPath, [string]$CandidateSha256)
    $encoding = [Text.UTF8Encoding]::new($false, $true)
    $candidateBytes = [IO.File]::ReadAllBytes($InputPath)
    $digest = [Security.Cryptography.SHA256]::Create()
    try { $candidateHash = [BitConverter]::ToString($digest.ComputeHash($candidateBytes)).Replace('-', '') }
    finally { $digest.Dispose() }
    if ($candidateHash -cne $CandidateSha256) { throw '原生结构候选摘要不一致。' }
    $candidate = $encoding.GetString($candidateBytes) | ConvertFrom-Json
    $compiled = Get-TenantCalibrationInput -SourceRoot $script:NativeCalibrationRoot -CatalogSha256 $CatalogSha256
    if ($candidate.catalogSha256 -cne $CatalogSha256 -or
        $candidate.definitionInputsSha256 -cne (Get-TenantDefinitionInputsSha256 -DefinitionInputs $compiled.DefinitionInputs) -or
        @($candidate.rows | Where-Object { $_ -isnot [string] }).Count -ne 0) {
        throw '原生结构候选与当前固定目录或来源不一致。'
    }
    $references = @(Get-TenantCalibrationReferences -Compiled $compiled)
    $referenceData = ConvertTo-TenantCalibrationReference -Rows $candidate.rows -Compiled $compiled -References $references
    $catalogPath = Join-Path $script:NativeCalibrationRoot 'sql/tenant-table-catalog.json'
    $beforeBytes = [IO.File]::ReadAllBytes($catalogPath)
    $beforeText = $encoding.GetString($beforeBytes)
    $afterText = Set-TenantNativeStructureReferenceText -CatalogText $beforeText -Reference $referenceData
    $operationId = [Guid]::NewGuid().ToString('N')
    $beforeRelativePath = 'docs-dev/tmp/tenant-native-structure-calibration-' + $operationId + '-before.json'
    $receiptRelativePath = 'docs-dev/tmp/tenant-native-structure-calibration-' + $operationId + '-receipt.json'
    $null = Get-TenantCalibrationInput -SourceRoot $script:NativeCalibrationRoot -CatalogSha256 $CatalogSha256
    [IO.File]::WriteAllBytes((Join-Path $script:NativeCalibrationRoot $beforeRelativePath), $beforeBytes)
    $replacementPath = Join-Path (Split-Path -Parent $catalogPath) ('.tenant-table-catalog-' + $operationId + '.tmp')
    [IO.File]::WriteAllText($replacementPath, $afterText, $encoding)
    [IO.File]::Replace($replacementPath, $catalogPath, [System.Management.Automation.Language.NullString]::Value)
    try {
        $verified = Get-TenantTableCatalogDefinitions -ProjectRoot $script:NativeCalibrationRoot -ForNativeReference
        $null = Assert-TenantNativeStructureReference -Reference $verified.NativeStructureReference -Definitions $verified.Definitions -DefinitionInputs $verified.DefinitionInputs
    } catch {
        if ([IO.File]::ReadAllText($catalogPath, $encoding) -ceq $afterText) {
            [IO.File]::WriteAllBytes($replacementPath, $beforeBytes)
            [IO.File]::Replace($replacementPath, $catalogPath, [System.Management.Automation.Language.NullString]::Value)
        }
        throw
    }
    $receipt = [pscustomobject][ordered]@{
        status='NATIVE_STRUCTURE_CALIBRATED'
        catalogPath='sql/tenant-table-catalog.json'
        beforeCatalogSha256=$CatalogSha256
        afterCatalogSha256=$verified.CatalogSha256
        candidateSha256=$candidateHash
        definitionInputsSha256=$referenceData.definition_inputs_sha256
        referenceCount=$referenceData.tables.Count
        mysqlVersion=$referenceData.mysql_version
        businessDefinitionsUnchanged=$true
        permanentTablesCreated=0
        businessRowsWritten=0
        beforeFile=$beforeRelativePath
        receiptPath=$receiptRelativePath
        calibrationScriptSha256=(Get-FileHash -LiteralPath (Join-Path $script:NativeCalibrationRoot 'scripts/calibrate-tenant-table-structure.ps1') -Algorithm SHA256).Hash
        completedUtc=[DateTime]::UtcNow.ToString('o')
    }
    [IO.File]::WriteAllText((Join-Path $script:NativeCalibrationRoot $receiptRelativePath), (ConvertTo-Json -InputObject $receipt -Depth 8) + [Environment]::NewLine, [Text.UTF8Encoding]::new($false))
    return $receipt
}

if (-not $script:NativeCalibrationDotSourced) {
    if ($script:NativeCalibrationRoot -cne 'F:\finance-system-1.0') { throw '原生结构入口只允许在固定项目目录执行。' }
    if ($ConfirmedMetadataCalibration.IsPresent -eq $AdoptCandidate.IsPresent -or [string]::IsNullOrWhiteSpace($CandidatePath)) {
        throw '必须指定候选路径及一种明确操作：采集候选或采用候选。'
    }
    $checks = [IO.Path]::GetFullPath((Join-Path $script:NativeCalibrationRoot '.local-versions/01-17/checks')) + [IO.Path]::DirectorySeparatorChar
    $candidateFile = [IO.Path]::GetFullPath($CandidatePath)
    if (-not $candidateFile.StartsWith($checks, [StringComparison]::OrdinalIgnoreCase) -or [IO.Path]::GetExtension($candidateFile) -cne '.json') {
        throw '候选必须为项目检查目录中的JSON文件。'
    }
    if ($AdoptCandidate.IsPresent) {
        Invoke-TenantNativeStructureAdoption -CatalogSha256 $ExpectedCatalogSha256 -InputPath $candidateFile -CandidateSha256 $ExpectedCandidateSha256 | ConvertTo-Json -Depth 8 -Compress
    } else {
        if ([string]::IsNullOrWhiteSpace($FrozenSourceRoot)) { throw '采集必须指定已展开的冻结源码目录。' }
        $sourceRoot = [IO.Path]::GetFullPath($FrozenSourceRoot).TrimEnd([IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar
        if (-not $sourceRoot.StartsWith($checks, [StringComparison]::OrdinalIgnoreCase) -or $sourceRoot.Length -le $checks.Length) {
            throw '采集仅接受项目检查目录中展开的冻结源码版本。'
        }
        if ($candidateFile.StartsWith($sourceRoot, [StringComparison]::OrdinalIgnoreCase)) { throw '候选输出必须在冻结源码目录之外。' }
        New-TenantNativeStructureCandidate -SourceRoot $sourceRoot -CatalogSha256 $ExpectedCatalogSha256 -OutputPath $candidateFile | ConvertTo-Json -Depth 8 -Compress
    }
}
