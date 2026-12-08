[CmdletBinding()]
param(
    [string]$Mode = '',
    [string]$PlanPath = '',
    [string]$OutputPath = '',
    [string]$ConfirmedPlanSha256 = '',
    [string]$BackupReceiptPath = '',
    [string]$ApplyReceiptPath = '',
    [string]$InitializationReceiptPath = '',
    [string]$ReportProbeClasspath = '',
    [switch]$ConfirmedQuietWindow,
    [switch]$AllowIdleEmptyEventScheduler
)

$ErrorActionPreference = 'Stop'
$script:RebuildDotSourced = $MyInvocation.InvocationName -eq '.'
$script:RebuildRoot = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$script:RebuildReportProbeClasspath = $ReportProbeClasspath
. (Join-Path $PSScriptRoot 'tenant-table-catalog.ps1')
. (Join-Path $PSScriptRoot 'test-db-credential-store.ps1')

$script:RebuildManifestDefault = 'docs-dev/tmp/tenant-table-rebuild-test-inputs-20261020.json'
$script:RebuildInitializationContractDefault = 'docs-dev/tmp/tenant-table-rebuild-initialization-contract-20261023.json'
# 本Goal外流程仍使用旧公共审计，重建不能删除其存储。
$script:RebuildProtectedTables = @('fms_repository_state', 'fms_audit_event', 'fms_audit_event_archive')
$script:RebuildLegacyTables = @(
    'fms_tenant_lifecycle_fence', 'fms_voucher_state', 'fms_voucher_id_watermark',
    'fms_voucher_template_state', 'fms_voucher_summary_state', 'fms_voucher_type_state',
    'fms_report_template_state', 'fms_report_template_version', 'fms_report_generation_rule',
    'fms_financial_report_snapshot', 'fms_cash_flow_manual_item', 'fms_audit_event',
    'fms_audit_event_archive'
)
$script:RebuildTenantFields = @(
    'tenantCode', 'tenantName', 'shortName', 'accountingStandard', 'carryForwardMethod',
    'initializationMode', 'subjectPresetVersionCode', 'maxUserCount', 'remark'
)

function Get-RebuildPropertyValue {
    param([Parameter(Mandatory = $true)]$Object, [Parameter(Mandatory = $true)][string[]]$Names)
    foreach ($name in $Names) {
        $property = Get-RebuildObjectProperty -Object $Object -Name $name
        if ($null -ne $property) { return $property.Value }
    }
    return $null
}

function Get-RebuildObjectProperties {
    param([Parameter(Mandatory = $false)]$Object)
    $properties = [Collections.Generic.List[object]]::new()
    if ($null -eq $Object) { return }
    if ($Object -is [Collections.IDictionary]) {
        foreach ($name in $Object.Keys) { $properties.Add([pscustomobject]@{ Name=[string]$name; Value=$Object[$name] }) }
        return $properties.ToArray()
    }
    foreach ($property in $Object.PSObject.Properties) {
        if ($property.MemberType -in @('NoteProperty', 'Property', 'AliasProperty', 'ScriptProperty')) {
            $properties.Add([pscustomobject]@{ Name=$property.Name; Value=$property.Value })
        }
    }
    return $properties.ToArray()
}

function Get-RebuildObjectProperty {
    param([Parameter(Mandatory = $false)]$Object, [Parameter(Mandatory = $true)][string]$Name)
    if ($null -eq $Object) { return $null }
    if ($Object -is [Collections.IDictionary]) {
        if (-not $Object.Contains($Name)) { return $null }
        return [pscustomobject]@{ Name=$Name; Value=$Object[$Name] }
    }
    $property = $Object.PSObject.Properties[$Name]
    if ($null -eq $property) { return $null }
    return [pscustomobject]@{ Name=$property.Name; Value=$property.Value }
}

function Assert-RebuildFieldSet {
    param([Parameter(Mandatory = $true)]$Object, [Parameter(Mandatory = $true)][string[]]$Expected, [string]$Label = '对象')
    if ($null -eq $Object -or $Object -is [string] -or $Object -is [ValueType] -or $Object -is [Array]) {
        throw ($Label + '格式无效。')
    }
    $actual = @(Get-RebuildObjectProperties -Object $Object | ForEach-Object { $_.Name })
    if ($actual.Count -ne $Expected.Count) { throw ($Label + '字段必须与固定清单完全一致。') }
    $actualSet = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($field in $actual) { [void]$actualSet.Add($field) }
    foreach ($field in $Expected) {
        if (-not $actualSet.Contains($field)) { throw ($Label + '字段必须与固定清单完全一致。') }
    }
}

function Assert-RebuildTenantManifest {
    param([Parameter(Mandatory = $true)]$Manifest)

    Assert-RebuildFieldSet -Object $Manifest -Expected @('purpose', 'basis', 'tenants') -Label '企业输入清单'
    if ($Manifest.purpose -isnot [string] -or $Manifest.purpose -notlike '独立表组整批验证的显式合成企业输入*' -or
        $Manifest.basis -isnot [string] -or $Manifest.basis -notlike '模块01现行创建字段与TenantCreateRequest枚举；*') {
        throw '企业输入清单用途或依据不符合当前合成测试范围。'
    }
    $tenants = @($Manifest.tenants)
    if ($tenants.Count -ne 2) { throw '当前重建只接受两家明确标注的合成测试企业。' }
    $codes = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    $safeTenants = [Collections.Generic.List[object]]::new()
    $expectedRemark = '合成测试企业，仅供本Goal整批验证；不含实际业务数据'
    foreach ($tenant in $tenants) {
        Assert-RebuildFieldSet -Object $tenant -Expected $script:RebuildTenantFields -Label '企业创建输入'
        if ($tenant.tenantCode -isnot [string] -or $tenant.tenantCode -cnotmatch '^[A-Z][A-Z0-9]{0,31}$' -or
            -not $codes.Add($tenant.tenantCode)) { throw '企业编码必须是唯一的大写ASCII标识。' }
        if ($tenant.tenantName -isnot [string] -or $tenant.tenantName -cnotmatch '^独立表组验证测试[甲乙]$' -or
            $tenant.shortName -isnot [string] -or $tenant.shortName -cnotmatch '^表组测试[甲乙]$' -or
            $tenant.remark -isnot [string] -or $tenant.remark -cne $expectedRemark) {
            throw '企业名称、简称或备注不符合已批准的合成测试输入。'
        }
        if ($tenant.accountingStandard -cnotin @('small', 'enterprise') -or
            $tenant.carryForwardMethod -cnotin @('balance_sheet', 'income_statement') -or
            $tenant.initializationMode -cnotin @('auto', 'skip') -or $null -ne $tenant.subjectPresetVersionCode -or
            (($tenant.maxUserCount -isnot [int]) -and ($tenant.maxUserCount -isnot [long])) -or [long]$tenant.maxUserCount -ne 100) {
            throw '企业创建参数不符合固定枚举或显式合成输入。'
        }
        $safeTenants.Add([pscustomobject][ordered]@{
            tenantCode = $tenant.tenantCode
            tenantName = $tenant.tenantName
            shortName = $tenant.shortName
            accountingStandard = $tenant.accountingStandard
            carryForwardMethod = $tenant.carryForwardMethod
            initializationMode = $tenant.initializationMode
            subjectPresetVersionCode = $null
            maxUserCount = [int]$tenant.maxUserCount
            remark = $tenant.remark
        })
    }
    if (@($safeTenants | Where-Object { $_.tenantName -ceq '独立表组验证测试甲' }).Count -ne 1 -or
        @($safeTenants | Where-Object { $_.tenantName -ceq '独立表组验证测试甲' -and $_.accountingStandard -ceq 'small' -and $_.carryForwardMethod -ceq 'balance_sheet' }).Count -ne 1 -or
        @($safeTenants | Where-Object { $_.tenantName -ceq '独立表组验证测试乙' -and $_.accountingStandard -ceq 'enterprise' -and $_.carryForwardMethod -ceq 'income_statement' }).Count -ne 1) {
        throw '两家合成企业的固定会计输入不完整。'
    }
    return @($safeTenants.ToArray())
}

function Get-RebuildObjectPlan {
    param(
        [Parameter(Mandatory = $true)]$Catalog,
        [Parameter(Mandatory = $true)][string[]]$TenantCodes,
        [Parameter(Mandatory = $true)][string[]]$ExistingObjects,
        [Parameter(Mandatory = $true)][string[]]$LegacyTables
    )

    $publicNames = @(Get-RebuildPropertyValue -Object $Catalog -Names @('public_names', 'PublicNames'))
    $suffixes = @(Get-RebuildPropertyValue -Object $Catalog -Names @('enterprise_suffixes', 'EnterpriseSuffixes'))
    if ($publicNames.Count -eq 0 -or $suffixes.Count -eq 0) { throw '目录缺少固定公共表或企业表后缀。' }
    $targetNames = [Collections.Generic.List[string]]::new()
    $targetSet = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($name in $publicNames) {
        if ($name -isnot [string] -or $name -cnotmatch '^[a-z][a-z0-9_]{0,63}$' -or -not $targetSet.Add($name)) {
            throw '固定公共表名无效或重复。'
        }
        $targetNames.Add($name)
    }
    $tenantSet = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($code in $TenantCodes) {
        if ($code -isnot [string] -or $code -cnotmatch '^[A-Za-z0-9]{1,32}$' -or -not $tenantSet.Add($code)) {
            throw '企业编码无效或重复。'
        }
        $physicalPrefix = $code.ToLowerInvariant()
        foreach ($suffix in $suffixes) {
            if ($suffix -isnot [string] -or $suffix -cnotmatch '^[a-z][a-z0-9_]{0,63}$') { throw '企业逻辑表名无效。' }
            $name = $physicalPrefix + '_' + $suffix
            if ($name.Length -gt 64) { throw ('企业物理表名超过64字符：' + $name) }
            if (-not $targetSet.Add($name)) { throw ('公共表名或企业物理表名冲突：' + $name) }
            $targetNames.Add($name)
        }
    }

    $legacySet = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($name in $LegacyTables) {
        if ($name -isnot [string] -or $name -cnotmatch '^[a-z][a-z0-9_]{0,63}$') { throw '旧表保护清单包含无效名称。' }
        [void]$legacySet.Add($name)
    }
    $protectedSet = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($name in $script:RebuildProtectedTables) { [void]$protectedSet.Add($name) }

    $existingSet = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    $drop = [Collections.Generic.List[string]]::new()
    $keep = [Collections.Generic.List[string]]::new()
    foreach ($name in $ExistingObjects) {
        if ($name -isnot [string] -or [string]::IsNullOrWhiteSpace($name)) { throw '现存对象清单含有无效名称。' }
        if (-not $existingSet.Add($name)) { throw '现存对象名称大小写冲突。' }
        if ($protectedSet.Contains($name)) { $keep.Add($name); continue }
        if ($targetSet.Contains($name) -or $legacySet.Contains($name)) { $drop.Add($name) }
        else { $keep.Add($name) }
    }
    return [pscustomobject][ordered]@{
        Create = @($targetNames.ToArray())
        Drop = @($drop.ToArray())
        Keep = @($keep.ToArray())
    }
}

function Get-RebuildPayloadDigest {
    param([Parameter(Mandatory = $true)]$Payload)
    $json = ConvertTo-Json -InputObject $Payload -Depth 100 -Compress
    return Get-RebuildTextSha256 -Text $json
}

function Assert-RebuildApplyEnvelope {
    param(
        [Parameter(Mandatory = $true)]$Payload,
        [Parameter(Mandatory = $true)][string]$ExpectedDigest,
        [Parameter(Mandatory = $true)][string]$ConfirmedDigest,
        [Parameter(Mandatory = $true)][bool]$WritePathsStopped,
        [Parameter(Mandatory = $true)][bool]$BackupReceiptVerified
    )
    $actualDigest = Get-RebuildPayloadDigest -Payload $Payload
    if ($ExpectedDigest -cnotmatch '^[0-9A-F]{64}$' -or $ConfirmedDigest -cne $ExpectedDigest -or $actualDigest -cne $ExpectedDigest) {
        throw '冻结执行包摘要与确认值不一致。'
    }
    if (-not $WritePathsStopped) { throw '所有test写入路径尚未由固定备份门禁确认停止。' }
    if (-not $BackupReceiptVerified) { throw '缺少可验证的私有test备份收据。' }
    return $true
}

function Assert-RebuildProjectRoot {
    param([Parameter(Mandatory = $true)][string]$ProjectRoot)
    $actual = [IO.Path]::GetFullPath($ProjectRoot).TrimEnd([IO.Path]::DirectorySeparatorChar)
    if ($actual -cne 'F:\finance-system-1.0') { throw '脚本只允许在固定 finance-system-1.0 项目目录运行。' }
}

function Assert-RebuildTempPath {
    param([Parameter(Mandatory = $true)][string]$Path, [Parameter(Mandatory = $true)][string]$ProjectRoot, [string]$ExpectedLeafPattern = '')
    $full = [IO.Path]::GetFullPath($Path)
    $temp = [IO.Path]::GetFullPath((Join-Path $ProjectRoot 'docs-dev\tmp')).TrimEnd([IO.Path]::DirectorySeparatorChar)
    if (-not $full.StartsWith($temp + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase)) {
        throw '计划、收据和输入必须位于固定docs-dev/tmp目录内。'
    }
    $item = if (Test-Path -LiteralPath $full) { Get-Item -LiteralPath $full -Force -ErrorAction Stop } else { $null }
    if ($null -ne $item -and ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw '计划或收据路径不能是重解析点。' }
    if ($ExpectedLeafPattern -and [IO.Path]::GetFileName($full) -cnotmatch $ExpectedLeafPattern) { throw '计划或收据文件名不符合固定格式。' }
    return $full
}

function Assert-RebuildGeneratedProbeTempDirectoryChain {
    param([Parameter(Mandatory = $true)][string]$ProjectRoot)
    $root = [IO.Path]::GetFullPath($ProjectRoot).TrimEnd([IO.Path]::DirectorySeparatorChar)
    $docsDirectory = [IO.Path]::GetFullPath((Join-Path $root 'docs-dev')).TrimEnd([IO.Path]::DirectorySeparatorChar)
    $tempDirectory = [IO.Path]::GetFullPath((Join-Path $docsDirectory 'tmp')).TrimEnd([IO.Path]::DirectorySeparatorChar)
    $separator = [IO.Path]::DirectorySeparatorChar
    if (-not $docsDirectory.StartsWith($root + $separator, [StringComparison]::OrdinalIgnoreCase) -or
        -not $tempDirectory.StartsWith($docsDirectory + $separator, [StringComparison]::OrdinalIgnoreCase)) {
        throw '报表动态时间Probe临时目录不在固定项目目录内。'
    }
    $driveRoot = [IO.Path]::GetPathRoot($root)
    if ([string]::IsNullOrWhiteSpace($driveRoot)) { throw '报表动态时间Probe固定项目目录不是规范绝对路径。' }
    $pathChain = [Collections.Generic.List[string]]::new()
    $current = $tempDirectory
    while ($true) {
        $current = [IO.Path]::GetFullPath($current)
        $pathChain.Add($current)
        if ([string]::Equals($current, $driveRoot, [StringComparison]::OrdinalIgnoreCase)) { break }
        $parent = [IO.Directory]::GetParent($current)
        if ($null -eq $parent) { throw '报表动态时间Probe临时目录父路径未到达盘符根。' }
        $current = $parent.FullName
    }
    foreach ($directory in $pathChain) {
        if (-not (Test-Path -LiteralPath $directory -PathType Container)) { throw '报表动态时间Probe固定临时目录链缺失。' }
        $item = Get-Item -LiteralPath $directory -Force -ErrorAction Stop
        if (-not $item.PSIsContainer) { throw '报表动态时间Probe固定临时目录链含非目录项。' }
        if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw '报表动态时间Probe固定临时目录链不能包含重解析点。' }
    }
    return $tempDirectory
}

function Assert-RebuildBackupReceiptPath {
    param([Parameter(Mandatory = $true)][string]$Path)
    $profile = [IO.Path]::GetFullPath([Environment]::GetFolderPath('UserProfile')).TrimEnd([IO.Path]::DirectorySeparatorChar)
    $full = [IO.Path]::GetFullPath($Path)
    $directory = Split-Path -Parent $full
    if (-not $full.StartsWith($profile + [IO.Path]::DirectorySeparatorChar, [StringComparison]::OrdinalIgnoreCase) -or
        (Split-Path -Leaf $full) -cne 'receipt.json' -or
        (Split-Path -Parent $directory) -cne $profile -or
        (Split-Path -Leaf $directory) -cnotmatch '^finance-system-1[.]0-tenant-backup-[a-f0-9]{32}$') {
        throw '备份收据必须位于固定用户私有test备份目录。'
    }
    foreach ($candidate in @($directory, $full)) {
        if (Test-Path -LiteralPath $candidate) {
            $item = Get-Item -LiteralPath $candidate -Force -ErrorAction Stop
            if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw '备份收据路径不能是重解析点。' }
        }
    }
    return $full
}

function Get-RebuildTextSha256 {
    param([Parameter(Mandatory = $true)][string]$Text)
    $sha = [Security.Cryptography.SHA256]::Create()
    try { return [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($Text))).Replace('-', '') }
    finally { $sha.Dispose() }
}

function Get-RebuildExactJsonNumberSignature {
    param([Parameter(Mandatory = $true)][string]$Text)
    $match = [regex]::Match($Text, '^(?<negative>-)?(?<integer>0|[1-9][0-9]*)(?:\.(?<fraction>[0-9]+))?(?:[eE](?<exponent>[+-]?[0-9]+))?$')
    if (-not $match.Success) { throw 'JSON数字格式无效。' }
    $explicitExponent = 0L
    if ($match.Groups['exponent'].Success -and
        (-not [long]::TryParse($match.Groups['exponent'].Value, [Globalization.NumberStyles]::AllowLeadingSign, [Globalization.CultureInfo]::InvariantCulture, [ref]$explicitExponent) -or $explicitExponent -gt 1000 -or $explicitExponent -lt -1000)) {
        throw 'JSON数字指数超出精确范围。'
    }
    $fraction = $match.Groups['fraction'].Value
    $digits = $match.Groups['integer'].Value + $fraction
    $digits = [regex]::Replace($digits, '^0+', '')
    if ($digits.Length -eq 0) { return '0' }
    $exponent = $explicitExponent - [long]$fraction.Length
    while ($digits.Length -gt 1 -and $digits.EndsWith('0', [StringComparison]::Ordinal)) {
        $digits = $digits.Substring(0, $digits.Length - 1)
        $exponent++
    }
    $sign = if ($match.Groups['negative'].Success) { '-' } else { '+' }
    return ($sign + $digits + 'e' + $exponent.ToString([Globalization.CultureInfo]::InvariantCulture))
}

function ConvertFrom-RebuildJsonNumber {
    param([Parameter(Mandatory = $true)][string]$Text)
    $integerText = $Text -notmatch '[.eE]'
    if ($integerText) {
        $longValue = 0L
        if ([long]::TryParse($Text, [Globalization.NumberStyles]::AllowLeadingSign, [Globalization.CultureInfo]::InvariantCulture, [ref]$longValue)) {
            if ($longValue -ge [int]::MinValue -and $longValue -le [int]::MaxValue) { return [int]$longValue }
            return $longValue
        }
    }
    $decimalValue = [decimal]0
    if (-not [decimal]::TryParse($Text, [Globalization.NumberStyles]::Float, [Globalization.CultureInfo]::InvariantCulture, [ref]$decimalValue)) {
        throw 'JSON数字超出精确十进制范围。'
    }
    $sourceSignature = Get-RebuildExactJsonNumberSignature -Text $Text
    $roundTrip = $decimalValue.ToString('G29', [Globalization.CultureInfo]::InvariantCulture)
    if ($sourceSignature -cne (Get-RebuildExactJsonNumberSignature -Text $roundTrip)) { throw 'JSON数字无法以精确十进制往返。' }
    return $decimalValue
}

function ConvertFrom-RebuildJsonXmlNode {
    param([Parameter(Mandatory = $true)][Xml.XmlElement]$Node)
    $type = $Node.GetAttribute('type')
    switch ($type) {
        'null' { return $null }
        'string' { return [string]$Node.InnerText }
        'boolean' {
            if ($Node.InnerText -ceq 'true') { return $true }
            if ($Node.InnerText -ceq 'false') { return $false }
            throw 'JSON布尔标量格式无效。'
        }
        'number' { return ConvertFrom-RebuildJsonNumber -Text ([string]$Node.InnerText) }
        'array' {
            $items = [Collections.Generic.List[object]]::new()
            foreach ($child in $Node.ChildNodes) {
                if ($child -is [Xml.XmlElement]) { $items.Add((ConvertFrom-RebuildJsonXmlNode -Node $child)) }
            }
            return ,$items.ToArray()
        }
        'object' {
            $values = [Collections.Specialized.OrderedDictionary]::new([StringComparer]::Ordinal)
            $names = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
            foreach ($child in $Node.ChildNodes) {
                if ($child -isnot [Xml.XmlElement]) { continue }
                $name = if ($child.HasAttribute('item')) { $child.GetAttribute('item') } else { $child.LocalName }
                if (-not $names.Add($name)) { throw 'JSON对象含重复属性名。' }
                $values.Add($name, (ConvertFrom-RebuildJsonXmlNode -Node $child))
            }
            return ,$values
        }
        default { throw 'JSON结构类型无效。' }
    }
}

function ConvertFrom-RebuildJsonPreservingTimestamps {
    param([Parameter(Mandatory = $true)][string]$Text)
    Add-Type -AssemblyName System.Runtime.Serialization -ErrorAction Stop
    $encoding = [Text.UTF8Encoding]::new($false, $true)
    $bytes = $encoding.GetBytes($Text)
    $reader = [Runtime.Serialization.Json.JsonReaderWriterFactory]::CreateJsonReader($bytes, [Xml.XmlDictionaryReaderQuotas]::Max)
    try {
        $document = [Xml.XmlDocument]::new()
        $document.PreserveWhitespace = $true
        $document.XmlResolver = $null
        $document.Load($reader)
        if ($null -eq $document.DocumentElement) { throw 'JSON根节点缺失。' }
        return ,(ConvertFrom-RebuildJsonXmlNode -Node $document.DocumentElement)
    }
    finally { $reader.Close() }
}

function Get-RebuildSourceSummary {
    param([Parameter(Mandatory = $true)][string]$ProjectRoot, [Parameter(Mandatory = $true)]$CompiledCatalog)
    $entries = [Collections.Generic.List[object]]::new()
    $paths = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($input in $CompiledCatalog.DefinitionInputs) {
        $path = [string]$input.Path
        if (-not $paths.Add($path)) { throw '目录定义来源路径重复。' }
        $entries.Add([pscustomobject][ordered]@{ Path = $path; Sha256 = [string]$input.Sha256 })
    }
    $catalogPath = Join-Path $ProjectRoot 'sql/tenant-table-catalog.json'
    $entries.Add([pscustomobject][ordered]@{ Path = 'sql/tenant-table-catalog.json'; Sha256 = (Get-FileHash -LiteralPath $catalogPath -Algorithm SHA256 -ErrorAction Stop).Hash })

    $javaRoot = Join-Path $ProjectRoot 'fms-server/src/main/java'
    foreach ($file in @(Get-ChildItem -LiteralPath $javaRoot -File -Recurse -ErrorAction Stop | Where-Object Extension -CEQ '.java' | Sort-Object FullName)) {
        $relative = $file.FullName.Substring($ProjectRoot.Length + 1).Replace('\', '/')
        if (-not $paths.Add($relative)) { throw '应用源码路径重复。' }
        $entries.Add([pscustomobject][ordered]@{ Path = $relative; Sha256 = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256 -ErrorAction Stop).Hash })
    }
    $resourceRoot = Join-Path $ProjectRoot 'fms-server/src/main/resources'
    foreach ($file in @(Get-ChildItem -LiteralPath $resourceRoot -File -ErrorAction Stop | Where-Object { $_.Name -match '^application.*\.(yml|yaml|properties)$' } | Sort-Object FullName)) {
        $relative = $file.FullName.Substring($ProjectRoot.Length + 1).Replace('\', '/')
        if (-not $paths.Add($relative)) { throw '兼容配置路径重复。' }
        $entries.Add([pscustomobject][ordered]@{ Path = $relative; Sha256 = (Get-FileHash -LiteralPath $file.FullName -Algorithm SHA256 -ErrorAction Stop).Hash })
    }
    foreach ($relative in @('fms-server/pom.xml', 'scripts/start-test.ps1', 'scripts/test-db-credential-store.ps1', 'scripts/tenant-table-catalog.ps1', 'scripts/calibrate-tenant-table-structure.ps1', 'scripts/rebuild-test-table-groups.ps1', 'scripts/backup-test-database.ps1', 'docs-dev/runtime/current-environment-checklist.md')) {
        $full = Join-Path $ProjectRoot $relative
        if (-not (Test-Path -LiteralPath $full -PathType Leaf)) { throw ('冻结源码或兼容配置缺失：' + $relative) }
        if (-not $paths.Add($relative)) { throw '应用源码路径重复。' }
        $entries.Add([pscustomobject][ordered]@{ Path = $relative; Sha256 = (Get-FileHash -LiteralPath $full -Algorithm SHA256 -ErrorAction Stop).Hash })
    }
    $ordered = @($entries | Sort-Object Path)
    $digestText = ($ordered | ForEach-Object { $_.Path + ':' + $_.Sha256 }) -join "`n"
    return [pscustomobject][ordered]@{
        Sha256 = Get-RebuildTextSha256 -Text $digestText
        InputCount = $ordered.Count
        Inputs = $ordered
    }
}

function Get-RebuildManifestSnapshot {
    param([Parameter(Mandatory = $true)][string]$ProjectRoot)
    $Path = Join-Path $ProjectRoot $script:RebuildManifestDefault
    $full = Assert-RebuildTempPath -Path $Path -ProjectRoot $ProjectRoot -ExpectedLeafPattern '^tenant-table-rebuild-test-inputs-[0-9]{8}[.]json$'
    if (-not (Test-Path -LiteralPath $full -PathType Leaf)) { throw '固定合成企业输入清单不存在。' }
    $manifestHash = (Get-FileHash -LiteralPath $full -Algorithm SHA256 -ErrorAction Stop).Hash
    try { $manifest = Get-Content -LiteralPath $full -Raw -Encoding UTF8 -ErrorAction Stop | ConvertFrom-Json -ErrorAction Stop }
    catch { throw '固定合成企业输入清单无法解析。' }
    $tenants = @(Assert-RebuildTenantManifest -Manifest $manifest)
    return [pscustomobject][ordered]@{
        Path = $full.Substring($ProjectRoot.Length + 1).Replace('\', '/')
        Sha256 = $manifestHash
        Tenants = $tenants
    }
}

function Assert-RebuildInitializationContractEnvelope {
    param([Parameter(Mandatory = $true)]$Contract, [Parameter(Mandatory = $true)]$Manifest)
    Assert-RebuildFieldSet -Object $Contract -Expected @('schemaVersion', 'sourceFiles', 'businessYearMonth', 'tenantModes', 'platformIdentity', 'publicPresets', 'tenants') -Label '初始化事实合同'
    if ($Contract.schemaVersion -ne 1 -or $Contract.businessYearMonth -isnot [string] -or $Contract.businessYearMonth -cnotmatch '^\d{4}-(0[1-9]|1[0-2])$') { throw '初始化事实合同版本或冻结年月无效。' }
    $sourceFiles = @($Contract.sourceFiles)
    if ($sourceFiles.Count -eq 0) { throw '初始化事实合同缺少定义来源。' }
    $sourcePaths = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($source in $sourceFiles) {
        Assert-RebuildFieldSet -Object $source -Expected @('path', 'sha256') -Label '初始化事实合同来源'
        if ($source.path -isnot [string] -or [IO.Path]::IsPathRooted($source.path) -or $source.path.Contains([char]92) -or $source.path -match '[<>:"|?*]' -or
            @($source.path.Split('/') | Where-Object { $_ -in @('', '.', '..') }).Count -gt 0 -or
            $source.sha256 -isnot [string] -or $source.sha256 -cnotmatch '^[0-9A-Fa-f]{64}$' -or -not $sourcePaths.Add($source.path)) {
            throw '初始化事实合同来源路径或摘要无效。'
        }
    }
    if (-not $sourcePaths.Contains('fms-server/src/main/java/com/fms/tenant/TenantService.java')) { throw '初始化事实合同缺少企业创建业务时区的正式源码来源。' }
    Assert-RebuildInitializationGeneratedAtMarkers -Contract $Contract
    $manifestCodes = @($Manifest.Tenants | ForEach-Object { $_.tenantCode })
    $modeCodes = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    if (@($Contract.tenantModes).Count -ne $manifestCodes.Count -or @($Contract.tenants).Count -ne $manifestCodes.Count) { throw '初始化事实合同的企业与模式未完整覆盖冻结输入。' }
    foreach ($mode in @($Contract.tenantModes)) {
        Assert-RebuildFieldSet -Object $mode -Expected @('tenantCode', 'initializationMode') -Label '企业初始化模式'
        if ($mode.tenantCode -isnot [string] -or $mode.initializationMode -cnotin @('auto', 'skip') -or -not $modeCodes.Add($mode.tenantCode)) { throw '企业初始化模式无效或重复。' }
    }
    foreach ($code in $manifestCodes) { if (-not $modeCodes.Contains($code)) { throw '初始化事实合同没有覆盖冻结输入中的企业模式。' } }
    $tenantCodes = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($tenant in @($Contract.tenants)) {
        if ($tenant.tenantCode -isnot [string] -or -not $tenantCodes.Add($tenant.tenantCode)) { throw '初始化事实合同企业重复或编码无效。' }
        $mode = @($Contract.tenantModes | Where-Object { $_.tenantCode -ceq $tenant.tenantCode })
        if ($mode.Count -ne 1 -or $tenant.initializationMode -cne $mode[0].initializationMode) { throw '初始化事实合同企业模式与覆盖清单不一致。' }
        Assert-RebuildFieldSet -Object $tenant -Expected @('tenantCode', 'initializationMode', 'directory', 'identityRegistry', 'lifecycleFence', 'creationReservation', 'members', 'users', 'roles', 'settlementMethods', 'tenantConfig', 'auto') -Label '企业初始化事实'
        Assert-RebuildFieldSet -Object $tenant.directory -Expected @('tenantId', 'tenantCode', 'tenantName', 'shortName', 'status') -Label '企业目录事实'
        Assert-RebuildFieldSet -Object $tenant.identityRegistry -Expected @('tenantId', 'tenantCode', 'retiredAt') -Label '企业身份登记事实'
        Assert-RebuildFieldSet -Object $tenant.lifecycleFence -Expected @('fenceKey', 'tenantId', 'tenantCode', 'status') -Label '企业生命周期事实'
        Assert-RebuildFieldSet -Object $tenant.creationReservation -Expected @('id', 'tenantCode', 'createdByUserId', 'operationId', 'state') -Label '企业创建预留事实'
        Assert-RebuildFieldSet -Object $tenant.tenantConfig -Expected @('id', 'accountingStandard', 'carryForwardMethod', 'configJson', 'initializationJson', 'schemaVersion') -Label '企业初始化配置事实'
        Assert-RebuildFieldSet -Object $tenant.auto -Expected @('subjectVersions', 'subjectYearVersions', 'subjectYearEvents', 'subjects', 'subjectChanges', 'auxiliaryTypes', 'periods', 'periodEnabled', 'carryForwardRules', 'assetCategories', 'reportTemplates', 'reportLines', 'reportVersions', 'reportGenerationRules') -Label '企业自动初始化事实'
        $manifestTenant = @($Manifest.Tenants | Where-Object { $_.tenantCode -ceq $tenant.tenantCode })
        $configMaxUsers = $tenant.tenantConfig.configJson.maxUserCount
        if ($manifestTenant.Count -ne 1 -or $tenant.directory.tenantName -isnot [string] -or $tenant.directory.shortName -isnot [string] -or
            $tenant.tenantConfig.accountingStandard -isnot [string] -or $tenant.tenantConfig.carryForwardMethod -isnot [string] -or
            ($configMaxUsers -isnot [int] -and $configMaxUsers -isnot [long]) -or $tenant.tenantConfig.configJson.remark -isnot [string] -or
            $tenant.directory.tenantName -cne $manifestTenant[0].tenantName -or
            $tenant.directory.shortName -cne $manifestTenant[0].shortName -or
            $tenant.tenantConfig.accountingStandard -cne $manifestTenant[0].accountingStandard -or
            $tenant.tenantConfig.carryForwardMethod -cne $manifestTenant[0].carryForwardMethod -or
            $tenant.initializationMode -cne $manifestTenant[0].initializationMode -or
            [string]$configMaxUsers -cne [string]$manifestTenant[0].maxUserCount -or
            $tenant.tenantConfig.configJson.remark -cne $manifestTenant[0].remark) {
            throw '初始化事实合同的企业字段未绑定冻结清单。'
        }
        if ($tenant.initializationMode -ceq 'auto') {
            if ($null -ne $manifestTenant[0].subjectPresetVersionCode -and $manifestTenant[0].subjectPresetVersionCode -isnot [string]) {
                throw '冻结清单科目预置版本必须是文字或SQL NULL。'
            }
            $selectedPreset = [string]$manifestTenant[0].subjectPresetVersionCode
            if ([string]::IsNullOrEmpty($selectedPreset)) {
                $prefix = if ($manifestTenant[0].accountingStandard -ceq 'small') { 'SYS-SMALL-' } else { 'SYS-GENERAL-' }
                $selectedPreset = $prefix + $Contract.businessYearMonth.Substring(0, 4) + '-v1'
            }
            $result = Get-RebuildPropertyValue -Object $tenant.tenantConfig.initializationJson -Names @('result')
            $resultItems = Get-RebuildPropertyValue -Object $result -Names @('items')
            $recordedPreset = Get-RebuildPropertyValue -Object $resultItems -Names @('subjectPresetVersion')
            $tenantSubjects = @($tenant.auto.subjects)
            if ($recordedPreset -isnot [string] -or $recordedPreset -cne $selectedPreset -or $tenantSubjects.Count -eq 0 -or
                @($tenantSubjects | Where-Object { $_.sourceTemplateVersion -isnot [string] -or $_.sourceTemplateVersion -cne $selectedPreset }).Count -gt 0) {
                throw '初始化事实合同的科目预置版本未绑定冻结输入或创建默认值。'
            }
        }
        $moduleTime = Get-RebuildPropertyValue -Object $tenant.tenantConfig.configJson -Names @('moduleEnabledAt')
        Assert-RebuildFieldSet -Object $moduleTime -Expected @('receiptOperationCreatedAtIso', 'tenantCode') -Label '模块启用时刻收据引用'
        $reservationOperation = $tenant.creationReservation.operationId
        if ($moduleTime.tenantCode -cne $tenant.tenantCode -or $reservationOperation.tenantCode -cne $tenant.tenantCode -or
            $moduleTime.receiptOperationCreatedAtIso -isnot [string] -or
            $moduleTime.receiptOperationCreatedAtIso -cne $reservationOperation.receiptOperationId) {
            throw '模块启用时刻未绑定同一企业创建操作收据。'
        }
        if ($tenant.initializationMode -ceq 'skip') {
            foreach ($name in @('subjectVersions', 'subjectYearVersions', 'subjectYearEvents', 'subjects', 'subjectChanges', 'auxiliaryTypes', 'periods', 'periodEnabled', 'carryForwardRules', 'assetCategories', 'reportTemplates', 'reportLines', 'reportVersions', 'reportGenerationRules')) {
                if (@($tenant.auto.$name).Count -ne 0) { throw 'skip模式的自动初始化期望必须明确为空。' }
            }
        }
    }
    Assert-RebuildFieldSet -Object $Contract.platformIdentity -Expected @('users', 'profiles') -Label '平台身份事实'
    Assert-RebuildFieldSet -Object $Contract.publicPresets -Expected @('subjectVersions', 'subjects', 'subjectChanges', 'reportTemplates', 'reportLines', 'reportVersions', 'printTemplates') -Label '公共预置事实'
    if (@($Contract.publicPresets.reportTemplates).Count -ne 6) { throw '公共报表预置必须完整覆盖六套原始定义。' }
    foreach ($tenant in @($Contract.tenants)) {
        if (@($tenant.roles).Count -ne 5 -or @($tenant.settlementMethods).Count -ne 6) { throw '企业角色及结算预置未完整覆盖五种角色和六种结算方式。' }
        if ($tenant.initializationMode -ceq 'auto' -and
            (@($tenant.auto.auxiliaryTypes).Count -ne 10 -or @($tenant.auto.carryForwardRules).Count -ne 3 -or
                @($tenant.auto.reportTemplates).Count -ne 3 -or @($tenant.auto.reportGenerationRules).Count -ne 3)) {
            throw 'auto模式未完整覆盖十种辅助类型、三条结转规则、三套报表副本及生成规则。'
        }
    }
    return $true
}

function Get-RebuildInitializationContractSnapshot {
    param([Parameter(Mandatory = $true)][string]$ProjectRoot, [Parameter(Mandatory = $true)]$Manifest)
    $path = Assert-RebuildTempPath -Path (Join-Path $ProjectRoot $script:RebuildInitializationContractDefault) -ProjectRoot $ProjectRoot -ExpectedLeafPattern '^tenant-table-rebuild-initialization-contract-[0-9]{8}[.]json$'
    if (-not (Test-Path -LiteralPath $path -PathType Leaf)) {
        return [pscustomobject][ordered]@{ Present = $false; Path = $path.Substring($ProjectRoot.Length + 1).Replace([char]92, '/'); Sha256 = $null; SourceSha256 = $null; SourceInputs = @(); ModeCoverage = @(); Contract = $null }
    }
    try { $contract = ConvertFrom-RebuildJsonPreservingTimestamps -Text (Get-Content -LiteralPath $path -Raw -Encoding UTF8 -ErrorAction Stop) }
    catch { throw '固定初始化事实合同无法解析。' }
    Assert-RebuildInitializationContractEnvelope -Contract $contract -Manifest $Manifest | Out-Null
    $sourceEntries = [Collections.Generic.List[object]]::new()
    foreach ($source in $contract.sourceFiles) {
        $full = [IO.Path]::GetFullPath((Join-Path $ProjectRoot ($source.path.Replace('/', [IO.Path]::DirectorySeparatorChar))))
        $prefix = [IO.Path]::GetFullPath($ProjectRoot).TrimEnd([IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar
        if (-not $full.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase) -or -not (Test-Path -LiteralPath $full -PathType Leaf)) { throw '初始化事实合同的定义来源缺失或越出项目目录。' }
        $walk = $ProjectRoot
        foreach ($segment in $source.path.Split('/')) {
            $walk = Join-Path $walk $segment
            $part = Get-Item -LiteralPath $walk -Force -ErrorAction Stop
            if ($part.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw '初始化事实合同的定义来源包含重解析点。' }
        }
        $actualHash = (Get-FileHash -LiteralPath $full -Algorithm SHA256 -ErrorAction Stop).Hash
        if ($actualHash -cne $source.sha256.ToUpperInvariant()) { throw '初始化事实合同的定义来源摘要已漂移。' }
        $sourceEntries.Add([pscustomobject][ordered]@{ Path = $source.path; Sha256 = $actualHash })
    }
    $orderedSources = @($sourceEntries | Sort-Object Path)
    $sourceDigest = Get-RebuildTextSha256 -Text (($orderedSources | ForEach-Object { $_.Path + ':' + $_.Sha256 }) -join "`n")
    $modes = @($contract.tenantModes | Sort-Object tenantCode | ForEach-Object { $_.tenantCode + ':' + $_.initializationMode })
    return [pscustomobject][ordered]@{
        Present = $true
        Path = $path.Substring($ProjectRoot.Length + 1).Replace([char]92, '/')
        Sha256 = (Get-FileHash -LiteralPath $path -Algorithm SHA256 -ErrorAction Stop).Hash
        SourceSha256 = $sourceDigest
        SourceInputs = $orderedSources
        ModeCoverage = $modes
        Contract = $contract
    }
}

function Get-RebuildInitializationTablePlans {
    return @(
        [pscustomobject]@{ Table='platform_identity_user'; Scope='contract'; Path='platformIdentity.users'; KeyFields=@('userId'); FilterField='userId'; FilterColumn='user_id'; FilterKind='id'; Fields=@('userId|user_id|id','forceChangePassword|force_change_password|bool','passwordChangedAtIso|password_changed_at_iso|text','loginFailCount|login_fail_count|int','lockedUntilIso|locked_until_iso|text','defaultTenantCode|default_tenant_code|text') },
        [pscustomobject]@{ Table='platform_identity_profile'; Scope='contract'; Path='platformIdentity.profiles'; KeyFields=@('userId'); FilterField='userId'; FilterColumn='user_id'; FilterKind='id'; Fields=@('userId|user_id|id','username|username|text','realName|real_name|text','roleCodes|role_codes|json','permissions|permissions|json','dataScope|data_scope|text','enabled|enabled|bool','deleted|deleted|bool','createdBy|created_by|idOrZero') },
        [pscustomobject]@{ Table='platform_system_subject_version'; Scope='contract'; Path='publicPresets.subjectVersions'; KeyFields=@('versionCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('year|year|int','versionCode|version_code|text','status|status|text','effectiveYears|effective_years|text','autoReuse|auto_reuse|bool','originalCreatedAtIso|original_created_at_iso|text') },
        [pscustomobject]@{ Table='system_accounting_subject_template'; Scope='contract'; Path='publicPresets.subjects'; KeyFields=@('versionCode','subjectCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('year|year|int','versionCode|version_code|text','subjectCode|subject_code|text','parentCode|parent_code|text','subjectName|subject_name|text','category|category|text','direction|direction|text','level|level|int','enabled|enabled|bool','source|source|text','leaf|leaf|bool','remark|remark|text','usedByJson|used_by_json|json') },
        [pscustomobject]@{ Table='platform_system_subject_change'; Scope='contract'; Path='publicPresets.subjectChanges'; KeyFields=@('changeId'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('changeId|change_id|id','year|year|int','versionCode|version_code|text','subjectCode|subject_code|text','subjectName|subject_name|text','category|category|text','level|level|int','parentCode|parent_code|text','leaf|leaf|bool','enabled|enabled|bool','direction|direction|text','auxiliaryRule|auxiliary_rule|text','changeType|change_type|text','changeSummary|change_summary|text','operatorIdentifier|operator_identifier|text','changeReason|change_reason|text','effectiveAtIso|effective_at_iso|text') },
        [pscustomobject]@{ Table='platform_system_report_template'; Scope='contract'; Path='publicPresets.reportTemplates'; KeyFields=@('templateCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('templateCode|template_code|text','templateName|template_name|text','accountingStandard|accounting_standard|text','reportType|report_type|text','source|source|text','sourceTemplateCode|source_template_code|text','enabled|enabled|bool','lineCount|line_count|int','publishStatus|publish_status|text','subjectVersionCode|subject_version_code|text','currentVersion|current_version|text','visibleColumnsJson|visible_columns_json|json','originalUpdatedAtIso|original_updated_at_iso|text') },
        [pscustomobject]@{ Table='platform_system_report_template_line'; Scope='contract'; Path='publicPresets.reportLines'; KeyFields=@('templateCode','lineCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('templateCode|template_code|text','lineCode|item_key|text','lineNo|line_no|int','itemCode|item_code|text','itemName|item_name|text','itemType|item_type|text','displayType|display_type|text','displayFormat|display_format|text','indentLevel|indent_level|int','bold|bold|bool','visible|visible|bool','remark|remark|text','sourceSubjectsJson|source_subjects_json|json','sourceSubjectMappingsJson|source_subject_mappings_json|json','formula|formula|text') },
        [pscustomobject]@{ Table='platform_system_report_template_version'; Scope='contract'; Path='publicPresets.reportVersions'; KeyFields=@('templateCode','versionCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('templateCode|template_code|text','versionCode|version_code|text','configurationState|configuration_state|text','versionOrigin|version_origin|text','missingFieldsJson|missing_fields_json|json','originalPayloadJson|original_payload_json|text','originalPayloadSha256|original_payload_sha256|text','templateMetadataJson|template_metadata_json|json','linesJson|lines_json|json','visibleColumnsJson|visible_columns_json|json','subjectVersionCode|subject_version_code|text','originalPublishedAtIso|original_published_at_iso|text','reason|reason|text','operatorName|operator_name|text','changeSummary|change_summary|text','contentSha256|content_sha256|text') },
        [pscustomobject]@{ Table='platform_system_print_template'; Scope='contract'; Path='publicPresets.printTemplates'; KeyFields=@('templateCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('id|id|id','templateCode|template_code|text','templateName|template_name|text','voucherType|voucher_type|text','source|source|text','isDefault|is_default|bool','enabled|enabled|bool','sourceTemplateCode|source_template_code|text','componentsJson|components_json|json','layoutJson|layout_json|json') },
        [pscustomobject]@{ Table='tenant'; Scope='tenantPublic'; Path='directory'; KeyFields=@('tenantCode'); FilterField='tenantCode'; FilterColumn='tenant_code'; FilterKind='text'; Fields=@('tenantId|id|id','tenantCode|tenant_code|text','tenantName|tenant_name|text','shortName|short_name|text','status|status|text') },
        [pscustomobject]@{ Table='fms_tenant_identity_registry'; Scope='tenantPublic'; Path='identityRegistry'; KeyFields=@('tenantCode'); FilterField='tenantCode'; FilterColumn='tenant_code'; FilterKind='text'; Fields=@('tenantId|tenant_id|id','tenantCode|tenant_code|text','retiredAt|retired_at|text') },
        [pscustomobject]@{ Table='fms_tenant_lifecycle_fence'; Scope='tenantPublic'; Path='lifecycleFence'; KeyFields=@('tenantCode'); FilterField='tenantCode'; FilterColumn='tenant_code'; FilterKind='text'; Fields=@('fenceKey|fence_key|text','tenantId|tenant_id|id','tenantCode|tenant_code|text','status|status|text') },
        [pscustomobject]@{ Table='tenant_creation_reservation'; Scope='tenantPublic'; Path='creationReservation'; KeyFields=@('tenantCode'); FilterField='tenantCode'; FilterColumn='tenant_code'; FilterKind='text'; Fields=@('id|id|id','tenantCode|tenant_code|text','createdByUserId|created_by_user_id|id','operationId|operation_id|text','state|state|text') },
        [pscustomobject]@{ Table='identity_tenant_member'; Scope='tenantPublic'; Path='members'; KeyFields=@('tenantId','userId'); FilterField='tenantId'; FilterColumn='tenant_id'; FilterKind='id'; Fields=@('tenantId|tenant_id|id','userId|user_id|id','loginUsername|login_username|text','enabled|enabled|bool','deleted|deleted|bool','activeUsername|active_username|text') },
        [pscustomobject]@{ Table='user'; Scope='tenant'; Path='users'; KeyFields=@('userId'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('userId|user_id|id','username|username|text','roleCodes|role_codes|json','permissionsSnapshot|permissions_snapshot|json','dataScopeSnapshot|data_scope_snapshot|text','enabled|enabled|bool','deleted|deleted|bool','createdBy|created_by|id','activeUsername|active_username|text') },
        [pscustomobject]@{ Table='tenant_config'; Scope='tenant'; Path='tenantConfig'; KeyFields=@('id'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('id|id|id','accountingStandard|accounting_standard|text','carryForwardMethod|carry_forward_method|text','configJson|config_json|json','initializationJson|initialization_json|json','schemaVersion|schema_version|text') },
        [pscustomobject]@{ Table='role'; Scope='tenant'; Path='roles'; KeyFields=@('roleCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('id|id|id','roleCode|role_code|text','roleName|role_name|text','dataScope|data_scope|text','permissions|permissions|json','preset|preset|bool','enabled|enabled|bool') },
        [pscustomobject]@{ Table='settlement_method'; Scope='tenant'; Path='settlementMethods'; KeyFields=@('methodCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('id|id|id','methodCode|method_code|text','methodName|method_name|text','systemPreset|system_preset|bool','enabled|enabled|bool','createdAt|created_at|text','updatedAt|updated_at|text') },
        [pscustomobject]@{ Table='accounting_subject'; Scope='tenantAuto'; Path='auto.subjects'; KeyFields=@('versionCode','subjectCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('year|year|int','versionCode|version_code|text','subjectCode|subject_code|text','parentCode|parent_code|text','subjectName|subject_name|text','category|category|text','direction|direction|text','level|level|int','enabled|enabled|bool','source|source|text','leaf|leaf|bool','remark|remark|text','usedByJson|used_by_json|json','sourceTemplateCode|source_template_code|text','sourceTemplateVersion|source_template_version|text','generatedByUserId|generated_by_user_id|id') },
        [pscustomobject]@{ Table='accounting_subject_version'; Scope='tenantAuto'; Path='auto.subjectVersions'; KeyFields=@('versionCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('versionCode|version_code|text','originYear|origin_year|int','autoReuse|auto_reuse|bool','originalCreatedAtIso|original_created_at_iso|text') },
        [pscustomobject]@{ Table='accounting_subject_year_version'; Scope='tenantAuto'; Path='auto.subjectYearVersions'; KeyFields=@('year','versionCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('year|year|int','versionCode|version_code|text','status|status|text','effectiveYears|effective_years|text','originalYearCreatedAtIso|original_year_created_at_iso|text','activeYear|active_year|intOrNull') },
        [pscustomobject]@{ Table='accounting_subject_year_event'; Scope='tenantAuto'; Path='auto.subjectYearEvents'; KeyFields=@('eventId'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('eventId|event_id|id','year|year|int','versionCode|version_code|text','actionCode|action_code|text','effectiveAtIso|effective_at_iso|text','sourceSnapshotJson|source_snapshot_json|json','operatorIdentifier|operator_identifier|text','changeReason|change_reason|text') },
        [pscustomobject]@{ Table='accounting_subject_change'; Scope='tenantAuto'; Path='auto.subjectChanges'; KeyFields=@('changeId'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('changeId|change_id|id','year|year|int','versionCode|version_code|text','subjectCode|subject_code|text','subjectName|subject_name|text','category|category|text','level|level|int','parentCode|parent_code|text','leaf|leaf|bool','enabled|enabled|bool','direction|direction|text','auxiliaryRule|auxiliary_rule|text','changeType|change_type|text','changeSummary|change_summary|text','operatorIdentifier|operator_identifier|text','changeReason|change_reason|text','effectiveAtIso|effective_at_iso|text') },
        [pscustomobject]@{ Table='auxiliary_type'; Scope='tenantAuto'; Path='auto.auxiliaryTypes'; KeyFields=@('typeCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('typeCode|dim_code|text','typeName|dim_name|text','displayName|display_name|text','category|category|text','preset|preset|bool','enabled|enabled|bool','groupEnabled|group_enabled|bool','groupSupported|group_supported|bool','sortOrder|sort_order|int','originalUpdatedAtIso|original_updated_at_iso|text') },
        [pscustomobject]@{ Table='accounting_period'; Scope='tenantAuto'; Path='auto.periods'; KeyFields=@('year','month'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('id|id|text','year|year|int','month|month|int','periodName|period_name|text','startDate|start_date|date','endDate|end_date|date','status|status|text','carriedRuleCount|carried_rule_count|int','enabledRuleCount|enabled_rule_count|int','draftVoucherCount|draft_voucher_count|int') },
        [pscustomobject]@{ Table='accounting_period_enabled'; Scope='tenantAuto'; Path='auto.periodEnabled'; KeyFields=@('year'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('year|year|int','periodId|period_id|text') },
        [pscustomobject]@{ Table='accounting_period_rule'; Scope='tenantAuto'; Path='auto.carryForwardRules'; KeyFields=@('ruleCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('ruleCode|rule_code|text','ruleName|rule_name|text','sourceScope|source_scope|text','targetSubjectCode|target_subject_code|text','direction|direction|text','frequency|frequency|text','carryForwardVoucherMode|carry_forward_voucher_mode|text','enabled|enabled|bool','systemPreset|system_preset|bool') },
        [pscustomobject]@{ Table='asset_category'; Scope='tenantAuto'; Path='auto.assetCategories'; KeyFields=@('categoryCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('id|id|id','categoryCode|category_code|text','parentCategoryCode|parent_category_code|text','categoryName|category_name|text','level|level|int','sourceType|source_type|text','originalCategoryCode|original_category_code|text','assetSubjectCode|asset_subject_code|text','accumulatedDepreciationSubjectCode|accumulated_depreciation_subject_code|text','impairmentSubjectCode|impairment_subject_code|text','defaultMethod|default_method|text','defaultUsefulYears|default_useful_years|int','residualRate|residual_rate|decimal','status|status|int') },
        [pscustomobject]@{ Table='report_template'; Scope='tenantAuto'; Path='auto.reportTemplates'; KeyFields=@('templateCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('templateCode|template_code|text','templateName|template_name|text','accountingStandard|accounting_standard|text','reportType|report_type|text','source|source|text','sourceTemplateCode|source_template_code|text','enabled|enabled|bool','lineCount|line_count|int','publishStatus|publish_status|text','subjectVersionCode|subject_version_code|text','currentVersion|current_version|text','visibleColumnsJson|visible_columns_json|json','originalUpdatedAtIso|original_updated_at_iso|text') },
        [pscustomobject]@{ Table='report_template_line'; Scope='tenantAuto'; Path='auto.reportLines'; KeyFields=@('templateCode','lineCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('templateCode|template_code|text','lineCode|item_key|text','lineNo|line_no|int','itemCode|item_code|text','itemName|item_name|text','itemType|item_type|text','displayType|display_type|text','displayFormat|display_format|text','indentLevel|indent_level|int','bold|bold|bool','visible|visible|bool','remark|remark|text','sourceSubjectsJson|source_subjects_json|json','sourceSubjectMappingsJson|source_subject_mappings_json|json','formula|formula|text') },
        [pscustomobject]@{ Table='report_template_version'; Scope='tenantAuto'; Path='auto.reportVersions'; KeyFields=@('templateCode','versionCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('templateCode|template_code|text','versionCode|version_code|text','configurationState|configuration_state|text','versionOrigin|version_origin|text','missingFieldsJson|missing_fields_json|json','originalPayloadJson|original_payload_json|text','originalPayloadSha256|original_payload_sha256|text','templateMetadataJson|template_metadata_json|json','linesJson|lines_json|json','visibleColumnsJson|visible_columns_json|json','subjectVersionCode|subject_version_code|text','originalPublishedAtIso|original_published_at_iso|text','reason|reason|text','operatorName|operator_name|text','changeSummary|change_summary|text','contentSha256|content_sha256|text') },
        [pscustomobject]@{ Table='report_generation_rule'; Scope='tenantAuto'; Path='auto.reportGenerationRules'; KeyFields=@('templateCode'); FilterField=''; FilterColumn=''; FilterKind=''; Fields=@('templateCode|template_code|text','ruleName|rule_name|text','templateName|template_name|text','reportType|report_type|text','periodTypesJson|period_types_json|json','periodLabel|period_label|text','trialBasis|trial_basis|text','generationMode|generation_mode|text','enabled|enabled|bool','migrationConflictsJson|migration_conflicts_json|json') }
    )
}

function Get-RebuildPlatformBootstrapGeneratedAtMarkerUser {
    param([Parameter(Mandatory = $true)]$Contract)
    $users = @($Contract.platformIdentity.users)
    $markerUsers = @($users | Where-Object {
        $value = Get-RebuildObjectProperty -Object $_ -Name 'passwordChangedAtIso'
        $null -ne $value -and @(Get-RebuildObjectProperties -Object $value.Value | Where-Object { $_.Name -ieq 'receiptGeneratedAt' }).Count -gt 0
    })
    if ($markerUsers.Count -eq 0) { return $null }
    if ($markerUsers.Count -ne 1) { throw '平台引导生成时间标记必须唯一绑定公共创建者。' }
    $user = $markerUsers[0]
    $userId = Get-RebuildObjectProperty -Object $user -Name 'userId'
    $userIdProperties = @(Get-RebuildObjectProperties -Object $userId.Value)
    $stableReference = Get-RebuildObjectProperty -Object $userId.Value -Name 'receiptStableId'
    $markerProperty = Get-RebuildObjectProperty -Object $user -Name 'passwordChangedAtIso'
    try { Assert-RebuildFieldSet -Object $markerProperty.Value -Expected @('receiptGeneratedAt', 'tenantCode') -Label '平台引导生成时间标记' }
    catch { throw '平台引导生成时间标记必须恰含两个固定字段。' }
    $reference = (Get-RebuildObjectProperty -Object $markerProperty.Value -Name 'receiptGeneratedAt').Value
    $tenantCode = (Get-RebuildObjectProperty -Object $markerProperty.Value -Name 'tenantCode').Value
    $creatorUsers = @($users | Where-Object {
        $candidateId = Get-RebuildObjectProperty -Object $_ -Name 'userId'
        $candidateProperties = @(Get-RebuildObjectProperties -Object $candidateId.Value)
        $candidateStableReference = Get-RebuildObjectProperty -Object $candidateId.Value -Name 'receiptStableId'
        $candidateProperties.Count -eq 1 -and $candidateProperties[0].Name -ceq 'receiptStableId' -and
            $null -ne $candidateStableReference -and $candidateStableReference.Value -is [string] -and $candidateStableReference.Value -ceq 'platform-creator'
    })
    if ($reference -cne 'platform-bootstrap:system_admin' -or $null -ne $tenantCode -or
        $userIdProperties.Count -ne 1 -or $userIdProperties[0].Name -cne 'receiptStableId' -or
        $null -eq $stableReference -or $stableReference.Value -isnot [string] -or $stableReference.Value -cne 'platform-creator' -or
        $creatorUsers.Count -ne 1 -or
        $user.defaultTenantCode -cne 'system') { throw '平台引导生成时间标记未绑定唯一全局创建者。' }
    $profiles = @($Contract.platformIdentity.profiles | Where-Object {
        $profileId = Get-RebuildObjectProperty -Object $_ -Name 'userId'
        $profileIdProperties = @(Get-RebuildObjectProperties -Object $profileId.Value)
        $profileStableReference = Get-RebuildObjectProperty -Object $profileId.Value -Name 'receiptStableId'
        $profileIdProperties.Count -eq 1 -and $profileIdProperties[0].Name -ceq 'receiptStableId' -and
            $null -ne $profileStableReference -and $profileStableReference.Value -is [string] -and $profileStableReference.Value -ceq 'platform-creator'
    })
    $systemAdminProfiles = @($Contract.platformIdentity.profiles | Where-Object { $_.username -ceq 'system_admin' })
    if ($profiles.Count -ne 1 -or $systemAdminProfiles.Count -ne 1 -or
        $profiles[0].username -cne 'system_admin' -or $profiles[0].dataScope -cne 'ALL' -or
        $profiles[0].roleCodes -isnot [Array] -or @($profiles[0].roleCodes).Count -ne 1 -or $profiles[0].roleCodes[0] -cne 'system_admin' -or
        $profiles[0].enabled -ne 1 -or $profiles[0].deleted -ne 0 -or
        ($profiles[0].createdBy -isnot [int] -and $profiles[0].createdBy -isnot [long]) -or $profiles[0].createdBy -ne 0) {
        throw '平台引导生成时间标记未绑定原system_admin平台资料。'
    }
    return $user
}

function Register-RebuildPlatformBootstrapGeneratedAtOperation {
    param([Parameter(Mandatory = $true)]$Contract, [Parameter(Mandatory = $true)]$Receipt)
    $user = Get-RebuildPlatformBootstrapGeneratedAtMarkerUser -Contract $Contract
    if ($null -eq $user) { return $false }
    $reference = (Get-RebuildObjectProperty -Object $user.passwordChangedAtIso -Name 'receiptGeneratedAt').Value
    $stableMatches = @($Receipt.stableIds | Where-Object { $_.ref -ceq 'platform-creator' })
    $operations = @($Receipt.operationIds | Where-Object { $_.ref -ceq $reference })
    if ($stableMatches.Count -ne 1 -or $null -ne $stableMatches[0].tenantCode -or
        $stableMatches[0].id -isnot [string] -or $stableMatches[0].id -cnotmatch '^[1-9][0-9]{0,18}$' -or
        $operations.Count -ne 1 -or $null -ne $operations[0].tenantCode -or
        $operations[0].operationId -isnot [string] -or $operations[0].operationId -cnotmatch '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$') {
        throw '平台引导生成时间标记未唯一命中全局稳定ID和合法操作收据。'
    }
    if ($null -eq $script:RebuildUsedOperationRefs) { throw '平台引导生成时间标记缺少操作引用覆盖集合。' }
    [void]$script:RebuildUsedOperationRefs.Add('|' + $reference)
    return $true
}

function Resolve-RebuildPlatformBootstrapGeneratedAtRows {
    param(
        [Parameter(Mandatory = $true)][AllowEmptyCollection()][object[]]$ExpectedRows,
        [Parameter(Mandatory = $true)][AllowEmptyCollection()][object[]]$ActualRows,
        [Parameter(Mandatory = $true)]$Receipt
    )
    $markerRows = @($ExpectedRows | Where-Object {
        $value = Get-RebuildObjectProperty -Object $_ -Name 'passwordChangedAtIso'
        $null -ne $value -and $null -ne $value.Value -and $value.Value -isnot [string] -and $value.Value -isnot [ValueType] -and $value.Value -isnot [Array]
    })
    if ($markerRows.Count -eq 0) { return ,$ExpectedRows }
    if ($markerRows.Count -ne 1) { throw '平台引导生成时间期望行必须唯一。' }
    $marker = (Get-RebuildObjectProperty -Object $markerRows[0].passwordChangedAtIso -Name 'receiptGeneratedAt').Value
    $tenantProperty = Get-RebuildObjectProperty -Object $markerRows[0].passwordChangedAtIso -Name 'tenantCode'
    if ($marker -cne 'platform-bootstrap:system_admin' -or
        -not $script:RebuildUsedOperationRefs.Contains('|' + $marker) -or
        $null -eq $tenantProperty -or $null -ne $tenantProperty.Value) {
        throw '平台引导生成时间期望值未绑定已消费的全局操作收据。'
    }
    $expectedId = Get-RebuildInitializationComparableValue -Value $markerRows[0].userId -Kind 'id'
    $actualMatches = @($ActualRows | Where-Object {
        $actualId = Get-RebuildObjectProperty -Object $_ -Name 'userId'
        $null -ne $actualId -and (Get-RebuildInitializationComparableValue -Value $actualId.Value -Kind 'id') -ceq $expectedId
    })
    if ($actualMatches.Count -ne 1) { throw '平台引导生成时间未命中唯一公共用户查询结果。' }
    $actualValue = (Get-RebuildObjectProperty -Object $actualMatches[0] -Name 'passwordChangedAtIso').Value
    if ($actualValue -isnot [string]) { throw '平台引导生成时间实际值必须是UTC ISO文本。' }
    try {
        $actualNanoseconds = Get-RebuildUtcTimestampNanoseconds -Value $actualValue
        $startedNanoseconds = Get-RebuildUtcTimestampNanoseconds -Value $Receipt.startedUtc
        $completedNanoseconds = Get-RebuildUtcTimestampNanoseconds -Value $Receipt.completedUtc
    } catch { throw '平台引导生成时间或收据窗口无效。' }
    if ($completedNanoseconds -lt $startedNanoseconds -or $actualNanoseconds -lt $startedNanoseconds -or $actualNanoseconds -gt $completedNanoseconds) {
        throw '平台引导生成时间不属于全局初始化收据窗口。'
    }
    $resolvedRows = [Collections.Generic.List[object]]::new()
    foreach ($row in $ExpectedRows) {
        $rowTime = Get-RebuildObjectProperty -Object $row -Name 'passwordChangedAtIso'
        if ($null -ne $rowTime -and $null -ne $rowTime.Value -and $rowTime.Value -isnot [string] -and $rowTime.Value -isnot [ValueType] -and $rowTime.Value -isnot [Array]) {
            $copy = Copy-RebuildInitializationRow -Row $row
            $copy['passwordChangedAtIso'] = $actualValue
            $resolvedRows.Add($copy)
        } else { $resolvedRows.Add($row) }
    }
    return ,$resolvedRows.ToArray()
}

function Assert-RebuildInitializationGeneratedAtMarkers {
    param([Parameter(Mandatory = $true)]$Contract)
    $specifications = @(
        [pscustomobject]@{ Scope='tenantAuto'; Path='auto.subjectVersions'; Table='accounting_subject_version'; Field='originalCreatedAtIso' },
        [pscustomobject]@{ Scope='tenantAuto'; Path='auto.subjectYearVersions'; Table='accounting_subject_year_version'; Field='originalYearCreatedAtIso' },
        [pscustomobject]@{ Scope='tenantAuto'; Path='auto.subjectYearEvents'; Table='accounting_subject_year_event'; Field='effectiveAtIso' },
        [pscustomobject]@{ Scope='tenantAuto'; Path='auto.subjectChanges'; Table='accounting_subject_change'; Field='effectiveAtIso' },
        [pscustomobject]@{ Scope='tenantAuto'; Path='auto.auxiliaryTypes'; Table='auxiliary_type'; Field='originalUpdatedAtIso' },
        [pscustomobject]@{ Scope='tenantAuto'; Path='auto.reportTemplates'; Table='report_template'; Field='originalUpdatedAtIso' },
        [pscustomobject]@{ Scope='tenantAuto'; Path='auto.reportVersions'; Table='report_template_version'; Field='originalPublishedAtIso' },
        [pscustomobject]@{ Scope='tenant'; Path='settlementMethods'; Table='settlement_method'; Field='createdAt' },
        [pscustomobject]@{ Scope='tenant'; Path='settlementMethods'; Table='settlement_method'; Field='updatedAt' },
        [pscustomobject]@{ Scope='contract'; Path='platformIdentity.users'; Table='platform_identity_user'; Field='passwordChangedAtIso' }
    )
    $plans = @(Get-RebuildInitializationTablePlans)
    $allowedPaths = [Collections.Generic.Dictionary[string, object]]::new([StringComparer]::Ordinal)
    foreach ($specification in $specifications) {
        $matches = @($plans | Where-Object { $_.Scope -ceq $specification.Scope -and $_.Path -ceq $specification.Path -and $_.Table -ceq $specification.Table })
        $fieldNames = if ($matches.Count -eq 1) { @($matches[0].Fields | ForEach-Object { $_.Split('|')[0] }) } else { @() }
        if ($matches.Count -ne 1 -or $specification.Field -cnotin $fieldNames) { throw '初始化生成时间标记白名单与固定表组映射不一致。' }
        $path = if ($specification.Scope -ceq 'contract') { 'Contract.' + $specification.Path + '[].' + $specification.Field } else { 'Contract.tenants[].' + $specification.Path + '[].' + $specification.Field }
        $allowedPaths.Add($path, $specification)
    }
    $pending = [Collections.Generic.Stack[object]]::new()
    $pending.Push([pscustomobject]@{ Path='Contract'; Value=$Contract })
    while ($pending.Count -gt 0) {
        $node = $pending.Pop()
        $value = $node.Value
        if ($node.Path -ceq 'Contract.tenants[].auto.reportVersions[].templateMetadataJson' -and $value -is [string]) {
            try { $value = ConvertFrom-RebuildJsonPreservingTimestamps -Text $value }
            catch { throw '企业初始报表元数据蓝图JSON无效。' }
        }
        if ($null -eq $value -or $value -is [string] -or $value -is [ValueType]) { continue }
        if ($value -is [Array]) {
            foreach ($item in $value) { $pending.Push([pscustomobject]@{ Path=($node.Path + '[]'); Value=$item }) }
            continue
        }
        $properties = @(Get-RebuildObjectProperties -Object $value)
        $markerProperties = @($properties | Where-Object { $_.Name -ieq 'receiptGeneratedAt' })
        $allowedPath = $allowedPaths.ContainsKey([string]$node.Path)
        if ($markerProperties.Count -gt 0 -or $allowedPath) {
            if (-not $allowedPath -or $markerProperties.Count -ne 1) { throw '初始化生成时间标记只能用于固定白名单字段。' }
            try { Assert-RebuildFieldSet -Object $value -Expected @('receiptGeneratedAt', 'tenantCode') -Label '初始化生成时间标记' }
            catch { throw '初始化生成时间标记必须恰含两个固定字段。' }
            if ($node.Path -ceq 'Contract.platformIdentity.users[].passwordChangedAtIso') {
                $null = Get-RebuildPlatformBootstrapGeneratedAtMarkerUser -Contract $Contract
            } else {
                $reference = (Get-RebuildObjectProperty -Object $value -Name 'receiptGeneratedAt').Value
                $tenantCode = (Get-RebuildObjectProperty -Object $value -Name 'tenantCode').Value
                $sourceTenant = @($Contract.tenants | Where-Object { $_.tenantCode -ceq $tenantCode })
                if ($reference -isnot [string] -or [string]::IsNullOrEmpty($reference) -or
                    $tenantCode -isnot [string] -or $tenantCode -cnotmatch '^[A-Z][A-Z0-9]{0,31}$' -or
                    $sourceTenant.Count -ne 1 -or $sourceTenant[0].creationReservation.operationId.receiptOperationId -isnot [string] -or
                    [string]::IsNullOrEmpty($sourceTenant[0].creationReservation.operationId.receiptOperationId) -or
                    $reference -cne $sourceTenant[0].creationReservation.operationId.receiptOperationId) {
                    throw '初始化生成时间标记未绑定同一企业创建操作。'
                }
            }
        }
        foreach ($property in $properties) { $pending.Push([pscustomobject]@{ Path=($node.Path + '.' + $property.Name); Value=$property.Value }) }
    }
    foreach ($tenant in @($Contract.tenants | Where-Object { $_.initializationMode -ceq 'auto' })) {
        $currentRows = @($tenant.auto.reportTemplates)
        $versions = @($tenant.auto.reportVersions)
        $currentMarkers = @($currentRows | Where-Object {
            $value = $_.originalUpdatedAtIso
            $null -ne $value -and $value -isnot [string] -and $value -isnot [ValueType] -and $value -isnot [Array]
        })
        $versionMarkers = @($versions | Where-Object {
            $value = $_.originalPublishedAtIso
            $null -ne $value -and $value -isnot [string] -and $value -isnot [ValueType] -and $value -isnot [Array]
        })
        if ($currentMarkers.Count -eq 0 -and $versionMarkers.Count -eq 0) { continue }
        if ($currentRows.Count -ne 3 -or $versions.Count -ne 3 -or $currentMarkers.Count -ne 3 -or $versionMarkers.Count -ne 3) {
            throw '报表派生时间标记必须完整覆盖三套当前模板与初始版本。'
        }
        $currentByCode = [Collections.Generic.Dictionary[string, object]]::new([StringComparer]::Ordinal)
        foreach ($current in $currentRows) {
            $code = [string]$current.templateCode
            if ([string]::IsNullOrEmpty($code) -or $currentByCode.ContainsKey($code)) { throw '报表动态时间当前模板编码重复或无效。' }
            $currentByCode.Add($code, $current)
        }
        $versionCodes = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        foreach ($version in $versions) {
            $code = [string]$version.templateCode
            $reference = [string]$version.originalPublishedAtIso.receiptGeneratedAt
            if ([string]::IsNullOrEmpty($code) -or -not $versionCodes.Add($code) -or -not $currentByCode.ContainsKey($code) -or
                $reference -notmatch '^tenant-create:' -or
                $reference -cne $currentByCode[$code].originalUpdatedAtIso.receiptGeneratedAt) {
                throw '报表当前与版本时间标记未成对绑定。'
            }
            $metadataValue = Get-RebuildObjectProperty -Object $version -Name 'templateMetadataJson'
            $metadata = if ($metadataValue.Value -is [string]) {
                try { ConvertFrom-RebuildJsonPreservingTimestamps -Text $metadataValue.Value }
                catch { throw '企业初始报表静态元数据蓝图JSON无效。' }
            } else { $metadataValue.Value }
            Assert-RebuildFieldSet -Object $metadata -Expected @('templateCode', 'templateName', 'accountingStandard', 'reportType', 'source', 'sourceTemplateCode', 'enabled', 'systemPreset', 'lineCount', 'publishStatus', 'subjectVersionCode', 'currentVersion') -Label '企业初始报表静态元数据蓝图'
            $missingValue = $version.missingFieldsJson
            if ($missingValue -is [string]) {
                try { $missingValue = ConvertFrom-RebuildJsonPreservingTimestamps -Text $missingValue }
                catch { throw 'auto报表初始版本缺失字段清单无效。' }
            }
            if ($version.versionCode -cne 'v1' -or $version.configurationState -cne 'COMPLETE' -or
                $version.versionOrigin -cne 'BUSINESS_SAVE' -or $null -ne $version.contentSha256 -or
                $missingValue -isnot [Array] -or $missingValue.Count -ne 0 -or
                $null -eq $metadata -or $metadata.templateCode -cne $version.templateCode -or
                $metadata.currentVersion -cne 'v1' -or $metadata.subjectVersionCode -cne $version.subjectVersionCode) {
                throw '报表派生槽只适用于完整初始v1静态蓝图。'
            }
        }
        if ($versionCodes.Count -ne $currentByCode.Count) { throw '报表当前与版本模板编码覆盖范围不一致。' }
    }
}

function Get-RebuildInitializationPathValue {
    param([Parameter(Mandatory = $true)]$Object, [Parameter(Mandatory = $true)][string]$Path)
    $value = $Object
    foreach ($name in $Path.Split('.')) {
        $property = Get-RebuildObjectProperty -Object $value -Name $name
        if ($null -eq $property) { throw ('初始化事实合同缺少字段：' + $Path) }
        $value = $property.Value
    }
    return ,$value
}

function Resolve-RebuildInitializationReceiptValues {
    param([Parameter(Mandatory = $false)]$Value, [Parameter(Mandatory = $true)]$Receipt)
    if ($null -eq $Value -or $Value -is [string] -or $Value -is [ValueType]) { return $Value }
    if ($Value -is [Array]) {
        $items = [Collections.Generic.List[object]]::new()
        foreach ($item in $Value) { $items.Add((Resolve-RebuildInitializationReceiptValues -Value $item -Receipt $Receipt)) }
        return ,$items.ToArray()
    }
    $properties = @(Get-RebuildObjectProperties -Object $Value)
    $stableReference = Get-RebuildObjectProperty -Object $Value -Name 'receiptStableId'
    if ($null -ne $stableReference -and $properties.Count -in @(1, 2)) {
        $reference = $stableReference.Value
        if ($reference -isnot [string]) { throw '初始化事实合同稳定ID引用无效。' }
        $tenantProperty = Get-RebuildObjectProperty -Object $Value -Name 'tenantCode'
        $hasTenantCode = $null -ne $tenantProperty
        if (($properties.Count -eq 2) -ne $hasTenantCode) { throw '初始化事实合同稳定ID范围无效。' }
        $tenantCode = if ($hasTenantCode) { $tenantProperty.Value } else { $null }
        if ($hasTenantCode -and ($tenantCode -isnot [string] -or $tenantCode -cnotmatch '^[A-Z][A-Z0-9]{0,31}$')) { throw '初始化事实合同稳定ID范围无效。' }
        $matches = @($Receipt.stableIds | Where-Object { $_.ref -ceq $reference -and (($null -eq $tenantCode -and $null -eq $_.tenantCode) -or [string]$_.tenantCode -ceq [string]$tenantCode) })
        if ($matches.Count -ne 1) { throw '初始化执行收据缺少合同要求的稳定ID。' }
        [void]$script:RebuildUsedStableIdRefs.Add([string]$tenantCode + '|' + $reference)
        return [string]$matches[0].id
    }
    $operationReference = Get-RebuildObjectProperty -Object $Value -Name 'receiptOperationId'
    $operationTenant = Get-RebuildObjectProperty -Object $Value -Name 'tenantCode'
    if ($properties.Count -eq 2 -and $null -ne $operationReference -and $null -ne $operationTenant) {
        $reference = $operationReference.Value
        $tenantCode = $operationTenant.Value
        if ($reference -isnot [string] -or $tenantCode -isnot [string]) { throw '初始化事实合同操作ID引用无效。' }
        $matches = @($Receipt.operationIds | Where-Object { $_.ref -ceq $reference -and $_.tenantCode -ceq $tenantCode })
        if ($matches.Count -ne 1) { throw '初始化执行收据缺少合同要求的操作ID。' }
        [void]$script:RebuildUsedOperationRefs.Add($tenantCode + '|' + $reference)
        return [string]$matches[0].operationId
    }
    $resolved = [Collections.Specialized.OrderedDictionary]::new([StringComparer]::Ordinal)
    foreach ($property in $properties) { $resolved.Add([string]$property.Name, (Resolve-RebuildInitializationReceiptValues -Value $property.Value -Receipt $Receipt)) }
    return ,$resolved
}

function Get-RebuildUtcTimestampNanoseconds {
    param([Parameter(Mandatory = $true)]$Value)
    if ($Value -is [DateTime]) {
        if ($Value.Kind -ne [DateTimeKind]::Utc) { throw '初始化执行收据时间必须是UTC。' }
        return ([decimal]$Value.Ticks * 100)
    }
    if ($Value -isnot [string]) { throw '初始化执行收据UTC时间格式无效。' }
    $match = [regex]::Match($Value, '\A(?<base>\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2})(?:\.(?<fraction>[0-9]{1,9}))?Z\z')
    if (-not $match.Success) { throw '初始化执行收据UTC时间格式无效。' }
    $utc = [DateTime]::MinValue
    if (-not [DateTime]::TryParseExact($match.Groups['base'].Value, "yyyy-MM-dd'T'HH:mm:ss", [Globalization.CultureInfo]::InvariantCulture, [Globalization.DateTimeStyles]::None, [ref]$utc)) {
        throw '初始化执行收据UTC时间格式无效。'
    }
    $fraction = $match.Groups['fraction'].Value.PadRight(9, '0')
    $nanoseconds = 0
    if ($fraction.Length -gt 0) { $nanoseconds = [int]$fraction }
    return ([decimal]$utc.Ticks * 100 + [decimal]$nanoseconds)
}

function Get-RebuildBusinessLocalTimestampNanoseconds {
    param([Parameter(Mandatory = $true)][string]$Value)
    $match = [regex]::Match($Value, '\A(?<base>\d{4}-\d{2}-\d{2}T\d{2}:\d{2})(?::(?<second>[0-5][0-9]))?(?:\.(?<fraction>[0-9]{1,9}))?\z')
    if (-not $match.Success) { throw '企业创建时间必须是无时区的ISO本地时间。' }
    $local = [DateTime]::MinValue
    $format = if ($match.Groups['second'].Success) { "yyyy-MM-dd'T'HH:mm:ss" } else { "yyyy-MM-dd'T'HH:mm" }
    if (-not $match.Groups['second'].Success -and $match.Groups['fraction'].Success) { throw '企业创建时间的小数秒缺少秒字段。' }
    $localText = $match.Groups['base'].Value
    if ($match.Groups['second'].Success) { $localText += ':' + $match.Groups['second'].Value }
    if (-not [DateTime]::TryParseExact($localText, $format, [Globalization.CultureInfo]::InvariantCulture, [Globalization.DateTimeStyles]::None, [ref]$local)) {
        throw '企业创建时间日历值无效。'
    }
    $local = [DateTime]::SpecifyKind($local, [DateTimeKind]::Unspecified)
    $zone = [TimeZoneInfo]::FindSystemTimeZoneById('China Standard Time')
    if ($zone.IsInvalidTime($local) -or $zone.IsAmbiguousTime($local)) { throw '企业创建时间在业务时区存在无效或歧义。' }
    $offset = $zone.GetUtcOffset($local)
    $utcTicks = $local.Ticks - $offset.Ticks
    if ($utcTicks -lt [DateTime]::MinValue.Ticks -or $utcTicks -gt [DateTime]::MaxValue.Ticks) { throw '企业创建时间超出UTC范围。' }
    $fraction = $match.Groups['fraction'].Value.PadRight(9, '0')
    $nanoseconds = 0
    if ($fraction.Length -gt 0) { $nanoseconds = [int]$fraction }
    return ([decimal]$utcTicks * 100 + [decimal]$nanoseconds)
}

function Resolve-RebuildTenantConfigFacts {
    param([Parameter(Mandatory = $true)]$ResolvedRow, [Parameter(Mandatory = $true)]$SourceTenant, [Parameter(Mandatory = $true)]$Receipt)
    $config = $ResolvedRow.configJson
    $moduleFlags = $config.modules
    $expectedModuleFlags = [ordered]@{
        generalLedger=$true; financialReport=$true; fixedAsset=$true; funds=$true; auxiliary=$true
        printTemplate=$true; notification=$true; auditLog=$true; crossTenantAuth=$true; wecom=$false; externalIntegration=$false
    }
    Assert-RebuildFieldSet -Object $moduleFlags -Expected ([string[]]@($expectedModuleFlags.Keys)) -Label '企业模块启用事实'
    foreach ($name in $expectedModuleFlags.Keys) {
        if ($moduleFlags[$name] -isnot [bool] -or $moduleFlags[$name] -ne $expectedModuleFlags[$name]) { throw '企业默认模块事实与创建服务固定值不一致。' }
    }
    $sourceTenantConfig = Get-RebuildObjectProperty -Object $SourceTenant -Name 'tenantConfig'
    $sourceInitialization = if ($null -ne $sourceTenantConfig) { Get-RebuildObjectProperty -Object $sourceTenantConfig.Value -Name 'initializationJson' } else { $null }
    $sourceTrustedCreation = if ($null -ne $sourceInitialization) { Get-RebuildObjectProperty -Object $sourceInitialization.Value -Name 'trustedCreation' } else { $null }
    if ($null -eq $sourceTrustedCreation) { throw '企业初始化可信创建事实缺少初始管理员稳定引用。' }
    $sourceAdminReference = Get-RebuildObjectProperty -Object $sourceTrustedCreation.Value -Name 'initialAdminUserId'
    if ($null -eq $sourceAdminReference) { throw '企业初始化可信创建事实缺少初始管理员稳定引用。' }
    Assert-RebuildFieldSet -Object $sourceAdminReference.Value -Expected @('receiptStableId', 'tenantCode') -Label '企业初始管理员稳定ID引用'
    $adminReference = Get-RebuildObjectProperty -Object $sourceAdminReference.Value -Name 'receiptStableId'
    $adminTenantCode = Get-RebuildObjectProperty -Object $sourceAdminReference.Value -Name 'tenantCode'
    if ($null -eq $adminReference -or $adminReference.Value -isnot [string] -or
        $null -eq $adminTenantCode -or $adminTenantCode.Value -isnot [string] -or
        $adminTenantCode.Value -cne [string]$SourceTenant.tenantCode) { throw '企业初始管理员稳定ID引用未绑定同一企业。' }
    $adminReceiptRows = @($Receipt.stableIds | Where-Object { $_.ref -ceq $adminReference.Value -and $_.tenantCode -ceq $adminTenantCode.Value })
    if ($adminReceiptRows.Count -ne 1 -or $adminReceiptRows[0].id -isnot [string]) { throw '企业初始管理员稳定ID收据缺少唯一正整数ID。' }
    $adminIdText = [string]$adminReceiptRows[0].id
    $adminId = 0L
    if ($adminIdText -cnotmatch '^[1-9][0-9]{0,18}$' -or
        -not [long]::TryParse($adminIdText, [Globalization.NumberStyles]::None, [Globalization.CultureInfo]::InvariantCulture, [ref]$adminId)) { throw '企业初始管理员稳定ID必须是正十进制Int64。' }
    $resolvedInitialization = Get-RebuildObjectProperty -Object $ResolvedRow -Name 'initializationJson'
    $resolvedTrustedCreation = if ($null -ne $resolvedInitialization) { Get-RebuildObjectProperty -Object $resolvedInitialization.Value -Name 'trustedCreation' } else { $null }
    if ($null -eq $resolvedTrustedCreation) { throw '企业初始化事实缺少已解析初始管理员ID。' }
    $resolvedAdminId = Get-RebuildObjectProperty -Object $resolvedTrustedCreation.Value -Name 'initialAdminUserId'
    if ($null -eq $resolvedAdminId -or $resolvedAdminId.Value -isnot [string] -or $resolvedAdminId.Value -cne $adminIdText) { throw '企业初始化初始管理员ID与同企业可信稳定引用不一致。' }
    $resolvedTrustedCreation.Value['initialAdminUserId'] = $adminId
    $moduleMarker = $SourceTenant.tenantConfig.configJson.moduleEnabledAt
    Assert-RebuildFieldSet -Object $moduleMarker -Expected @('receiptOperationCreatedAtIso', 'tenantCode') -Label '模块启用时刻收据引用'
    $operationReference = $moduleMarker.receiptOperationCreatedAtIso
    $reservationReference = $SourceTenant.creationReservation.operationId.receiptOperationId
    if ($moduleMarker.tenantCode -cne $SourceTenant.tenantCode -or $operationReference -isnot [string] -or
        $operationReference -cne $reservationReference) { throw '模块启用时刻未绑定同一企业创建操作收据。' }
    $operation = @($Receipt.operationIds | Where-Object { $_.ref -ceq $operationReference -and $_.tenantCode -ceq $SourceTenant.tenantCode })
    if ($operation.Count -ne 1 -or $operation[0].createdAtIso -isnot [string]) { throw '企业创建收据缺少可信本地创建时刻。' }
    [void]$script:RebuildUsedOperationRefs.Add([string]$SourceTenant.tenantCode + '|' + $operationReference)
    $enabledAt = [Collections.Specialized.OrderedDictionary]::new([StringComparer]::Ordinal)
    foreach ($name in $expectedModuleFlags.Keys) {
        if ($expectedModuleFlags[$name]) { $enabledAt.Add([string]$name, [string]$operation[0].createdAtIso) }
    }
    $config['moduleEnabledAt'] = $enabledAt
    return $ResolvedRow
}

function Get-RebuildInitializationSqlValue {
    param([Parameter(Mandatory = $true)][string]$Value, [Parameter(Mandatory = $true)][string]$Kind)
    $column = '`' + $Value + '`'
    switch ($Kind) {
        { $_ -cin @('id', 'idOrZero') } { return ('CAST(' + $column + ' AS CHAR CHARACTER SET utf8mb4)') }
        'text' { return ('CONVERT(' + $column + ' USING utf8mb4)') }
        'decimal' { return ('CAST(' + $column + ' AS CHAR CHARACTER SET utf8mb4)') }
        'json' { return ('CAST(' + $column + ' AS CHAR CHARACTER SET utf8mb4)') }
        'date' { return ("DATE_FORMAT($column,'%Y-%m-%d')") }
        default { return $column }
    }
}

function New-RebuildInitializationSelect {
    param([Parameter(Mandatory = $true)]$Plan, [Parameter(Mandatory = $true)][string]$PhysicalTable, [Parameter(Mandatory = $true)][AllowEmptyCollection()][object[]]$ExpectedRows)
    $fields = [Collections.Generic.List[object]]::new()
    $pairs = [Collections.Generic.List[string]]::new()
    foreach ($spec in $Plan.Fields) {
        $parts = $spec.Split('|')
        $fields.Add([pscustomobject]@{ Name=$parts[0]; Column=$parts[1]; Kind=$parts[2] })
        $pairs.Add("'" + $parts[0] + "'," + (Get-RebuildInitializationSqlValue -Value $parts[1] -Kind $parts[2]))
    }
    $sql = 'SELECT CAST(JSON_OBJECT(' + ($pairs -join ',') + ') AS CHAR CHARACTER SET utf8mb4) FROM `' + $PhysicalTable + '`'
    if ($Plan.FilterField) {
        $values = [Collections.Generic.List[string]]::new()
        foreach ($row in $ExpectedRows) {
            $filterProperty = Get-RebuildObjectProperty -Object $row -Name $Plan.FilterField
            if ($null -eq $filterProperty) { throw '初始化事实合同筛选键缺失。' }
            $value = $filterProperty.Value
            if ($Plan.FilterKind -ceq 'id') {
                $id = 0L
                if ($value -isnot [string] -or $value -cnotmatch '^[1-9][0-9]{0,18}$' -or -not [long]::TryParse($value, [Globalization.NumberStyles]::None, [Globalization.CultureInfo]::InvariantCulture, [ref]$id)) { throw '初始化事实合同筛选ID无效。' }
                $values.Add('CAST(' + $id.ToString([Globalization.CultureInfo]::InvariantCulture) + ' AS UNSIGNED)')
            } else {
                if ($value -isnot [string]) { throw '初始化事实合同筛选键必须是文字。' }
                $values.Add("'" + $value.Replace("'", "''") + "'")
            }
        }
        $operator = if ($Plan.FilterKind -ceq 'text') { 'BINARY `' + $Plan.FilterColumn + '`' } else { '`' + $Plan.FilterColumn + '`' }
        if ($values.Count -eq 0) { $sql += ' WHERE 1=0' }
        else { $sql += ' WHERE ' + $operator + ' IN (' + ($values -join ',') + ')' }
    }
    $orderColumns = [Collections.Generic.List[string]]::new()
    foreach ($key in $Plan.KeyFields) {
        $field = @($fields | Where-Object Name -CEQ $key)
        if ($field.Count -ne 1) { throw '固定初始化核验键未映射到投影字段。' }
        $orderColumns.Add('`' + $field[0].Column + '`')
    }
    if ($orderColumns.Count -gt 0) { $sql += ' ORDER BY ' + ($orderColumns -join ',') }
    return $sql
}

function Get-RebuildInitializationCanonicalValue {
    param([Parameter(Mandatory = $false)]$Value)
    if ($null -eq $Value) { return 'null' }
    if ($Value -is [bool]) { return ('b:' + $Value.ToString().ToLowerInvariant()) }
    if ($Value -is [double] -or $Value -is [single]) { throw 'JSON数字精度不受支持；拒绝浮点比较。' }
    if ($Value -is [decimal]) { return ('n:' + $Value.ToString('G29', [Globalization.CultureInfo]::InvariantCulture)) }
    if ($Value -is [int] -or $Value -is [long] -or $Value -is [int16] -or $Value -is [byte]) {
        return ('n:' + [Convert]::ToString($Value, [Globalization.CultureInfo]::InvariantCulture))
    }
    if ($Value -is [string]) { return ('s:' + (ConvertTo-Json -InputObject $Value -Compress)) }
    if ($Value -is [Array]) {
        $parts = [Collections.Generic.List[string]]::new()
        foreach ($item in $Value) { $parts.Add((Get-RebuildInitializationCanonicalValue -Value $item)) }
        return ('[' + ($parts -join ',') + ']')
    }
    $properties = @(Get-RebuildObjectProperties -Object $Value)
    $names = [string[]]@($properties | ForEach-Object { $_.Name })
    [Array]::Sort($names, [StringComparer]::Ordinal)
    $parts = [Collections.Generic.List[string]]::new()
    foreach ($name in $names) {
        $property = Get-RebuildObjectProperty -Object $Value -Name $name
        $parts.Add((ConvertTo-Json -InputObject $name -Compress) + ':' + (Get-RebuildInitializationCanonicalValue -Value $property.Value))
    }
    return ('{' + ($parts -join ',') + '}')
}

function Get-RebuildInitializationComparableValue {
    param([Parameter(Mandatory = $false)]$Value, [Parameter(Mandatory = $true)][string]$Kind)
    if ($Kind -ceq 'idOrZero') {
        if (($Value -is [string] -and $Value -ceq '0') -or (($Value -is [int] -or $Value -is [long]) -and $Value -eq 0)) { return 'id:0' }
        $Kind = 'id'
    }
    if ($Kind -ceq 'json') {
        if ($null -eq $Value) { return 'sql-null' }
        if ($Value -is [string]) {
            try { $Value = ConvertFrom-RebuildJsonPreservingTimestamps -Text $Value }
            catch { throw '固定JSON事实无法解析。' }
        }
        return ('json:' + (Get-RebuildInitializationCanonicalValue -Value $Value))
    }
    if ($Kind -ceq 'id') {
        $id = 0L
        if ($Value -isnot [string] -or $Value -cnotmatch '^[1-9][0-9]{0,18}$' -or
            -not [long]::TryParse($Value, [Globalization.NumberStyles]::None, [Globalization.CultureInfo]::InvariantCulture, [ref]$id)) {
            throw '固定ID必须是正十进制Int64。'
        }
        return ('id:' + $id.ToString([Globalization.CultureInfo]::InvariantCulture))
    }
    if ($Kind -ceq 'bool' -and (($Value -isnot [int] -and $Value -isnot [long] -and $Value -isnot [byte]) -or $Value -notin @(0, 1))) { throw '固定布尔事实必须是整数0或1。' }
    if ($Kind -ceq 'intOrNull' -and $null -eq $Value) { return Get-RebuildInitializationCanonicalValue -Value $Value }
    if ($Kind -in @('int', 'intOrNull') -and ($Value -isnot [int] -and $Value -isnot [long] -and $Value -isnot [int16] -and $Value -isnot [byte])) { throw '固定整数事实类型无效。' }
    if ($Kind -ceq 'decimal' -and ($Value -isnot [string] -or $Value -cnotmatch '^-?(?:0|[1-9][0-9]*)(?:[.][0-9]+)?$')) { throw '固定精确数值必须以十进制字符串提供。' }
    if ($Kind -in @('text', 'id', 'date', 'decimal') -and $null -ne $Value -and $Value -isnot [string]) { throw '固定文本事实类型无效。' }
    return Get-RebuildInitializationCanonicalValue -Value $Value
}

function Get-RebuildInitializationResolvedRows {
    param([Parameter(Mandatory = $true)]$Plan, [Parameter(Mandatory = $true)]$Contract, [Parameter(Mandatory = $true)]$Tenant, [Parameter(Mandatory = $true)]$Receipt)
    $root = if ($Plan.Scope -eq 'contract') { $Contract } else { $Tenant }
    $rowsValue = Get-RebuildInitializationPathValue -Object $root -Path $Plan.Path
    if ($Plan.Scope -eq 'tenantPublic' -or $Plan.Scope -eq 'tenant') { $rows = if ($rowsValue -is [Array]) { @($rowsValue) } elseif ($null -eq $rowsValue) { @() } else { @($rowsValue) } }
    else { $rows = @($rowsValue) }
    $fieldNames = @($Plan.Fields | ForEach-Object { $_.Split('|')[0] })
    $resolved = [Collections.Generic.List[object]]::new()
    foreach ($row in $rows) {
        Assert-RebuildFieldSet -Object $row -Expected $fieldNames -Label ('初始化事实行 ' + $Plan.Table)
        $resolvedRow = Resolve-RebuildInitializationReceiptValues -Value $row -Receipt $Receipt
        if ($Plan.Table -ceq 'tenant_config') { $resolvedRow = Resolve-RebuildTenantConfigFacts -ResolvedRow $resolvedRow -SourceTenant $Tenant -Receipt $Receipt }
        $resolved.Add($resolvedRow)
    }
    return ,$resolved.ToArray()
}

function ConvertTo-RebuildReportProbeJson {
    param([Parameter(Mandatory = $true)][AllowEmptyCollection()]$Value)
    if ($Value -is [string]) {
        $null = ConvertFrom-RebuildJsonPreservingTimestamps -Text $Value
        return $Value
    }
    return ConvertTo-Json -InputObject $Value -Depth 100 -Compress
}

function Copy-RebuildInitializationRow {
    param([Parameter(Mandatory = $true)]$Row)
    $copy = [Collections.Specialized.OrderedDictionary]::new([StringComparer]::Ordinal)
    foreach ($property in (Get-RebuildObjectProperties -Object $Row)) { $copy.Add([string]$property.Name, $property.Value) }
    return ,$copy
}

function ConvertTo-RebuildWindowsProcessArgument {
    param([Parameter(Mandatory = $true)][string]$Value)
    $builder = [Text.StringBuilder]::new()
    [void]$builder.Append([char]34)
    $slashes = 0
    foreach ($character in $Value.ToCharArray()) {
        if ($character -eq [char]92) { $slashes++; continue }
        if ($character -eq [char]34) {
            [void]$builder.Append([char]92, (2 * $slashes + 1))
            [void]$builder.Append([char]34)
        } else {
            [void]$builder.Append([char]92, $slashes)
            [void]$builder.Append($character)
        }
        $slashes = 0
    }
    [void]$builder.Append([char]92, (2 * $slashes))
    [void]$builder.Append([char]34)
    return $builder.ToString()
}

function Invoke-RebuildReportGeneratedProbe {
    param(
        [Parameter(Mandatory = $true)][string]$ProjectRoot,
        [Parameter(Mandatory = $true)]$SourceTenant,
        [Parameter(Mandatory = $true)]$Receipt,
        [Parameter(Mandatory = $true)][AllowEmptyCollection()][object[]]$ExpectedCurrentRows,
        [Parameter(Mandatory = $true)][AllowEmptyCollection()][object[]]$ActualCurrentRows,
        [Parameter(Mandatory = $true)][AllowEmptyCollection()][object[]]$ExpectedVersionRows,
        [Parameter(Mandatory = $true)][AllowEmptyCollection()][object[]]$ActualVersionRows
    )
    Assert-RebuildProjectRoot -ProjectRoot $ProjectRoot
    if ([string]::IsNullOrWhiteSpace($script:RebuildReportProbeClasspath)) { throw '报表动态时间核验缺少隔离编译后的Probe classpath。' }
    if ($SourceTenant.initializationMode -cne 'auto' -or $ExpectedCurrentRows.Count -ne 3 -or
        $ExpectedVersionRows.Count -ne 3 -or $ActualCurrentRows.Count -ne 3 -or $ActualVersionRows.Count -ne 3) {
        throw '报表动态时间核验必须对应同一企业的三套auto初始模板。'
    }
    $currentPlan = @(Get-RebuildInitializationTablePlans | Where-Object Table -CEQ 'report_template')[0]
    $versionPlan = @(Get-RebuildInitializationTablePlans | Where-Object Table -CEQ 'report_template_version')[0]
    $currentFields = @($currentPlan.Fields | ForEach-Object { $_.Split('|')[0] })
    $versionFields = @($versionPlan.Fields | ForEach-Object { $_.Split('|')[0] })
    $expectedCurrentByCode = [Collections.Generic.Dictionary[string, object]]::new([StringComparer]::Ordinal)
    $actualCurrentByCode = [Collections.Generic.Dictionary[string, object]]::new([StringComparer]::Ordinal)
    $expectedVersionByCode = [Collections.Generic.Dictionary[string, object]]::new([StringComparer]::Ordinal)
    $actualVersionByCode = [Collections.Generic.Dictionary[string, object]]::new([StringComparer]::Ordinal)
    foreach ($row in $ExpectedCurrentRows) {
        $code = [string]$row.templateCode
        if ([string]::IsNullOrEmpty($code) -or $expectedCurrentByCode.ContainsKey($code)) { throw '报表当前合同含无效或重复模板编码。' }
        $expectedCurrentByCode.Add($code, $row)
    }
    foreach ($row in $ActualCurrentRows) {
        Assert-RebuildFieldSet -Object $row -Expected $currentFields -Label '报表当前固定SELECT结果'
        $code = [string]$row.templateCode
        if ([string]::IsNullOrEmpty($code) -or $actualCurrentByCode.ContainsKey($code)) { throw '报表当前实际结果含无效或重复模板编码。' }
        $actualCurrentByCode.Add($code, $row)
    }
    foreach ($row in $ExpectedVersionRows) {
        $code = [string]$row.templateCode
        if ([string]::IsNullOrEmpty($code) -or $expectedVersionByCode.ContainsKey($code)) { throw '报表版本合同含无效或重复模板编码。' }
        $expectedVersionByCode.Add($code, $row)
    }
    foreach ($row in $ActualVersionRows) {
        Assert-RebuildFieldSet -Object $row -Expected $versionFields -Label '报表版本固定SELECT结果'
        $code = [string]$row.templateCode
        if ([string]::IsNullOrEmpty($code) -or $actualVersionByCode.ContainsKey($code)) { throw '报表版本实际结果含无效或重复模板编码。' }
        $actualVersionByCode.Add($code, $row)
    }

    $frozenTemplates = [Collections.Generic.List[object]]::new()
    foreach ($code in $expectedCurrentByCode.Keys) {
        if (-not $expectedVersionByCode.ContainsKey($code) -or -not $actualCurrentByCode.ContainsKey($code) -or -not $actualVersionByCode.ContainsKey($code)) {
            throw '报表当前、版本与观察结果没有一一对应。'
        }
        $currentExpected = $expectedCurrentByCode[$code]
        $versionExpected = $expectedVersionByCode[$code]
        Assert-RebuildFieldSet -Object $currentExpected.originalUpdatedAtIso -Expected @('receiptGeneratedAt', 'tenantCode') -Label '报表当前生成时间标记'
        Assert-RebuildFieldSet -Object $versionExpected.originalPublishedAtIso -Expected @('receiptGeneratedAt', 'tenantCode') -Label '报表版本生成时间标记'
        $currentMarker = $currentExpected.originalUpdatedAtIso
        $versionMarker = $versionExpected.originalPublishedAtIso
        $reference = [string]$currentMarker.receiptGeneratedAt
        $tenantCode = [string]$SourceTenant.tenantCode
        $operationReference = [string]$SourceTenant.creationReservation.operationId.receiptOperationId
        $operations = @($Receipt.operationIds | Where-Object { $_.ref -ceq $reference -and $_.tenantCode -ceq $tenantCode })
        if ($reference -notmatch '^tenant-create:' -or $currentMarker.tenantCode -cne $tenantCode -or
            $versionMarker.tenantCode -cne $tenantCode -or $versionMarker.receiptGeneratedAt -cne $reference -or
            $reference -cne $operationReference -or $operations.Count -ne 1 -or
            $operations[0].operationId -isnot [string] -or [string]::IsNullOrEmpty($operations[0].operationId)) {
            throw '报表动态时间未唯一绑定同一企业创建操作收据。'
        }
        if ($versionExpected.versionCode -cne 'v1' -or $versionExpected.configurationState -cne 'COMPLETE' -or
            $versionExpected.versionOrigin -cne 'BUSINESS_SAVE' -or $null -ne $versionExpected.contentSha256) {
            throw '报表派生槽只适用于完整初始v1业务保存版本。'
        }
        $missing = $versionExpected.missingFieldsJson
        if ($missing -is [string]) { $missing = ConvertFrom-RebuildJsonPreservingTimestamps -Text $missing }
        if ($missing -isnot [Array] -or $missing.Count -ne 0) { throw '报表初始版本不得包含缺失字段。' }
        $metadata = $versionExpected.templateMetadataJson
        if ($metadata -is [string]) { $metadata = ConvertFrom-RebuildJsonPreservingTimestamps -Text $metadata }
        Assert-RebuildFieldSet -Object $metadata -Expected @('templateCode', 'templateName', 'accountingStandard', 'reportType', 'source', 'sourceTemplateCode', 'enabled', 'systemPreset', 'lineCount', 'publishStatus', 'subjectVersionCode', 'currentVersion') -Label '报表静态元数据蓝图'
        if ($metadata.templateCode -cne $code -or $metadata.currentVersion -cne 'v1' -or
            $metadata.subjectVersionCode -cne $versionExpected.subjectVersionCode) { throw '报表静态元数据蓝图与版本行不一致。' }
        $frozenTemplates.Add([pscustomobject][ordered]@{
            templateCode = $code
            versionCode = [string]$versionExpected.versionCode
            metadataWithoutUpdatedAt = $metadata
            linesJson = ConvertTo-RebuildReportProbeJson -Value $versionExpected.linesJson
            visibleColumnsJson = ConvertTo-RebuildReportProbeJson -Value $versionExpected.visibleColumnsJson
            subjectVersionCode = [string]$versionExpected.subjectVersionCode
        })
    }
    if ($expectedVersionByCode.Count -ne $expectedCurrentByCode.Count) { throw '报表当前与版本合同覆盖范围不一致。' }

    $observedTemplates = [Collections.Generic.List[object]]::new()
    foreach ($code in $actualCurrentByCode.Keys) {
        if (-not $actualVersionByCode.ContainsKey($code)) { throw '报表观察结果没有一一对应。' }
        $observedTemplates.Add([pscustomobject][ordered]@{
            templateCode = $code
            currentOriginalUpdatedAtIso = $actualCurrentByCode[$code].originalUpdatedAtIso
            version = $actualVersionByCode[$code]
        })
    }
    $frozen = [pscustomobject][ordered]@{
        tenantCode = [string]$SourceTenant.tenantCode
        templates = $frozenTemplates.ToArray()
    }
    $observed = [pscustomobject][ordered]@{
        startedUtc = $Receipt.startedUtc
        completedUtc = $Receipt.completedUtc
        templates = $observedTemplates.ToArray()
    }
    $temporaryFiles = [Collections.Generic.List[string]]::new()
    $probeTempDirectory = Assert-RebuildGeneratedProbeTempDirectoryChain -ProjectRoot $ProjectRoot
    $token = [Guid]::NewGuid().ToString('N')
    $frozenPath = Assert-RebuildTempPath -Path (Join-Path $probeTempDirectory ('tenant-report-generated-contract-frozen-' + $token + '.json')) -ProjectRoot $ProjectRoot -ExpectedLeafPattern '^tenant-report-generated-contract-frozen-[a-f0-9]{32}[.]json$'
    $observedPath = Assert-RebuildTempPath -Path (Join-Path $probeTempDirectory ('tenant-report-generated-contract-observed-' + $token + '.json')) -ProjectRoot $ProjectRoot -ExpectedLeafPattern '^tenant-report-generated-contract-observed-[a-f0-9]{32}[.]json$'
    $process = $null
    try {
        foreach ($item in @(@{ Path=$frozenPath; Value=$frozen }, @{ Path=$observedPath; Value=$observed })) {
            $bytes = [Text.UTF8Encoding]::new($false, $true).GetBytes((ConvertTo-Json -InputObject $item.Value -Depth 100 -Compress))
            $stream = [IO.File]::Open($item.Path, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write, [IO.FileShare]::None)
            try {
                $temporaryFiles.Add($item.Path)
                $stream.Write($bytes, 0, $bytes.Length)
            } finally { $stream.Dispose() }
        }
        $java = (Get-Command java.exe -ErrorAction Stop).Source
        $startInfo = [Diagnostics.ProcessStartInfo]::new()
        $startInfo.FileName = $java
        $startInfo.UseShellExecute = $false
        $startInfo.CreateNoWindow = $true
        $startInfo.RedirectStandardOutput = $true
        $startInfo.RedirectStandardError = $true
        $arguments = @('-cp', $script:RebuildReportProbeClasspath, 'com.fms.report.SystemReportTemplatePresetSourceProbe', '--verify-enterprise-initialization', $ProjectRoot, $frozenPath, $observedPath)
        $startInfo.Arguments = [string]::Join(' ', @($arguments | ForEach-Object { ConvertTo-RebuildWindowsProcessArgument -Value ([string]$_) }))
        $process = [Diagnostics.Process]::new()
        $process.StartInfo = $startInfo
        if (-not $process.Start()) { throw '报表动态时间Probe无法启动。' }
        $stdoutTask = $process.StandardOutput.ReadToEndAsync()
        $stderrTask = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(30000)) {
            $process.Kill()
            $process.WaitForExit()
            throw '报表动态时间Probe超时。'
        }
        $process.WaitForExit()
        $stdout = $stdoutTask.GetAwaiter().GetResult()
        $null = $stderrTask.GetAwaiter().GetResult()
        if ($process.ExitCode -ne 0) { throw '报表动态时间Probe拒绝当前合同或观察结果。' }
    } finally {
        if ($null -ne $process) { $process.Dispose() }
        foreach ($path in $temporaryFiles) { Remove-Item -LiteralPath $path -Force -ErrorAction SilentlyContinue }
    }
    $generated = ConvertFrom-RebuildJsonPreservingTimestamps -Text $stdout.TrimEnd([char[]]@("`r", "`n"))
    Assert-RebuildFieldSet -Object $generated -Expected @('tenantCode', 'templates') -Label '报表动态时间Probe结果'
    if ($generated.tenantCode -cne $SourceTenant.tenantCode -or @($generated.templates).Count -ne 3) { throw '报表动态时间Probe结果范围无效。' }
    $generatedByCode = [Collections.Generic.Dictionary[string, object]]::new([StringComparer]::Ordinal)
    foreach ($item in @($generated.templates)) {
        Assert-RebuildFieldSet -Object $item -Expected @('templateCode', 'currentOriginalUpdatedAtIso', 'originalPublishedAtIso', 'templateMetadataJson', 'contentSha256') -Label '报表动态时间Probe派生行'
        if ($item.currentOriginalUpdatedAtIso -isnot [string] -or $item.originalPublishedAtIso -isnot [string] -or
            $item.templateMetadataJson -isnot [string] -or $item.contentSha256 -isnot [string] -or
            $item.contentSha256 -cnotmatch '^[0-9a-f]{64}$' -or $generatedByCode.ContainsKey([string]$item.templateCode)) {
            throw '报表动态时间Probe派生字段无效或重复。'
        }
        $generatedByCode.Add([string]$item.templateCode, $item)
    }
    if ($generatedByCode.Count -ne 3) { throw '报表动态时间Probe派生模板未完整覆盖。' }
    $resolvedCurrentRows = [Collections.Generic.List[object]]::new()
    foreach ($row in $ExpectedCurrentRows) {
        $derived = $generatedByCode[[string]$row.templateCode]
        $copy = Copy-RebuildInitializationRow -Row $row
        $copy['originalUpdatedAtIso'] = $derived.currentOriginalUpdatedAtIso
        $resolvedCurrentRows.Add($copy)
    }
    $resolvedVersionRows = [Collections.Generic.List[object]]::new()
    foreach ($row in $ExpectedVersionRows) {
        $derived = $generatedByCode[[string]$row.templateCode]
        $copy = Copy-RebuildInitializationRow -Row $row
        $copy['originalPublishedAtIso'] = $derived.originalPublishedAtIso
        $copy['templateMetadataJson'] = $derived.templateMetadataJson
        $copy['contentSha256'] = $derived.contentSha256
        $resolvedVersionRows.Add($copy)
    }
    return [pscustomobject]@{ CurrentRows=$resolvedCurrentRows.ToArray(); VersionRows=$resolvedVersionRows.ToArray() }
}

function Get-RebuildInitializationPhysicalTable {
    param([Parameter(Mandatory = $true)]$Plan, [Parameter(Mandatory = $false)]$Tenant)
    if ($Plan.Scope -in @('tenant', 'tenantAuto')) {
        $code = [string]$Tenant.tenantCode
        if ($code -cnotmatch '^[A-Z][A-Z0-9]{0,31}$') { throw '固定初始化核验企业编码无效。' }
        return $code.ToLowerInvariant() + '_' + $Plan.Table
    }
    return $Plan.Table
}

function Test-RebuildInitializationGeneratedTimeMarker {
    param(
        [Parameter(Mandatory = $true)]$Plan,
        [Parameter(Mandatory = $true)][string]$FieldName,
        [Parameter(Mandatory = $false)]$ExpectedValue,
        [Parameter(Mandatory = $false)]$ActualValue,
        [Parameter(Mandatory = $false)]$Receipt,
        [Parameter(Mandatory = $false)]$SourceTenant
    )
    $allowed = @(
        'tenantAuto|auto.subjectVersions|accounting_subject_version|originalCreatedAtIso',
        'tenantAuto|auto.subjectYearVersions|accounting_subject_year_version|originalYearCreatedAtIso',
        'tenantAuto|auto.subjectYearEvents|accounting_subject_year_event|effectiveAtIso',
        'tenantAuto|auto.subjectChanges|accounting_subject_change|effectiveAtIso',
        'tenantAuto|auto.auxiliaryTypes|auxiliary_type|originalUpdatedAtIso',
        'tenantAuto|auto.reportTemplates|report_template|originalUpdatedAtIso',
        'tenantAuto|auto.reportVersions|report_template_version|originalPublishedAtIso',
        'tenant|settlementMethods|settlement_method|createdAt',
        'tenant|settlementMethods|settlement_method|updatedAt'
    )
    $planKey = [string]::Join('|', @($Plan.Scope, $Plan.Path, $Plan.Table, $FieldName))
    $isAllowed = $planKey -cin $allowed
    $markerProperties = @(Get-RebuildObjectProperties -Object $ExpectedValue | Where-Object { $_.Name -ieq 'receiptGeneratedAt' })
    $isObjectValue = $null -ne $ExpectedValue -and $ExpectedValue -isnot [string] -and $ExpectedValue -isnot [ValueType] -and $ExpectedValue -isnot [Array]
    if ($markerProperties.Count -eq 0 -and -not ($isAllowed -and $isObjectValue)) { return $null }
    if (-not $isAllowed -or $markerProperties.Count -ne 1) { throw '初始化生成时间标记超出固定白名单。' }
    try { Assert-RebuildFieldSet -Object $ExpectedValue -Expected @('receiptGeneratedAt', 'tenantCode') -Label '初始化生成时间标记' }
    catch { throw '初始化生成时间标记必须恰含两个固定字段。' }
    if ($null -eq $Receipt -or $null -eq $SourceTenant) { throw '初始化生成时间标记缺少已验证收据或源企业。' }
    $reference = (Get-RebuildObjectProperty -Object $ExpectedValue -Name 'receiptGeneratedAt').Value
    $tenantCode = (Get-RebuildObjectProperty -Object $ExpectedValue -Name 'tenantCode').Value
    $reservation = Get-RebuildObjectProperty -Object $SourceTenant.creationReservation.operationId -Name 'receiptOperationId'
    if ($reference -isnot [string] -or [string]::IsNullOrEmpty($reference) -or $tenantCode -isnot [string] -or
        $tenantCode -cne $SourceTenant.tenantCode -or $null -eq $reservation -or $reservation.Value -isnot [string] -or
        $reference -cne $reservation.Value) { throw '初始化生成时间标记未绑定同一企业创建操作。' }
    $operations = @($Receipt.operationIds | Where-Object { $_.ref -ceq $reference -and $_.tenantCode -ceq $tenantCode })
    if ($operations.Count -ne 1 -or $operations[0].operationId -isnot [string] -or [string]::IsNullOrEmpty($operations[0].operationId)) {
        throw '初始化生成时间标记未唯一命中同一企业创建收据。'
    }
    if ($ActualValue -isnot [string]) { return $false }
    if ($Plan.Scope -ceq 'tenantAuto') {
        if ($ActualValue -cnotmatch '\A\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d{1,9})?Z\z') { return $false }
    } elseif ($ActualValue -cnotmatch '\A\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(?::[0-5]\d(?:\.\d{1,9})?)?\z') {
        return $false
    }
    try {
        $actualNanoseconds = if ($Plan.Scope -ceq 'tenantAuto') { Get-RebuildUtcTimestampNanoseconds -Value $ActualValue } else { Get-RebuildBusinessLocalTimestampNanoseconds -Value $ActualValue }
        $startedNanoseconds = Get-RebuildUtcTimestampNanoseconds -Value $Receipt.startedUtc
        $completedNanoseconds = Get-RebuildUtcTimestampNanoseconds -Value $Receipt.completedUtc
    } catch { return $false }
    if ($completedNanoseconds -lt $startedNanoseconds) { throw '初始化执行收据时间窗逆序。' }
    return ($actualNanoseconds -ge $startedNanoseconds -and $actualNanoseconds -le $completedNanoseconds)
}

function Compare-RebuildInitializationRows {
    param([Parameter(Mandatory = $true)]$Plan, [Parameter(Mandatory = $true)][AllowEmptyCollection()][object[]]$ExpectedRows, [Parameter(Mandatory = $true)][AllowEmptyCollection()][object[]]$ActualRows, [Parameter(Mandatory = $false)]$Receipt, [Parameter(Mandatory = $false)]$SourceTenant)
    $fields = @($Plan.Fields | ForEach-Object { $parts = $_.Split('|'); [pscustomobject]@{ Name=$parts[0]; Column=$parts[1]; Kind=$parts[2] } })
    foreach ($idField in @($fields | Where-Object { $_.Kind -ceq 'id' -and $_.Column -ceq 'id' })) {
        foreach ($rowSet in @(@{ Label='期望'; Rows=$ExpectedRows }, @{ Label='实际'; Rows=$ActualRows })) {
            $entityIds = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
            foreach ($row in $rowSet.Rows) {
                $idProperty = Get-RebuildObjectProperty -Object $row -Name $idField.Name
                if ($null -eq $idProperty) { throw ('初始化' + $rowSet.Label + '实体ID字段缺失：' + $Plan.Table) }
                $entityId = Get-RebuildInitializationComparableValue -Value $idProperty.Value -Kind 'id'
                if (-not $entityIds.Add($entityId)) { throw ('初始化' + $rowSet.Label + '实体ID重复：' + $Plan.Table) }
            }
        }
    }
    $expectedByKey = @{}
    $actualByKey = @{}
    $differences = [Collections.Generic.List[string]]::new()
    $settlementGeneratedTimeUsed = $false
    $settlementActualTimestampCount = 0
    $settlementActualTimestampInvalid = $false
    $settlementActualTimestampValues = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($row in $ExpectedRows) {
        $key = [Collections.Generic.List[string]]::new()
        foreach ($name in $Plan.KeyFields) {
            $property = Get-RebuildObjectProperty -Object $row -Name $name
            if ($null -eq $property) { throw ('ExpectedKeyFieldMissing:' + $name) }
            $keyField = @($fields | Where-Object Name -CEQ $name)[0]
            try { $canonical = Get-RebuildInitializationComparableValue -Value $property.Value -Kind $keyField.Kind }
            catch {
                $source = [regex]::Match($_.ScriptStackTrace, 'rebuild-test-table-groups[.]ps1: line ([0-9]+)')
                $sourceLine = if ($source.Success) { $source.Groups[1].Value } else { '0' }
                $valueType = if ($null -eq $property.Value) { 'null' } else { $property.Value.GetType().Name }
                throw ('ExpectedKeyValueInvalid:' + $name + ':' + $_.Exception.GetType().Name + ':' + $sourceLine + ':' + $valueType)
            }
            $key.Add($canonical)
        }
        $keyText = $key -join '|'
        if ($expectedByKey.ContainsKey($keyText)) { throw ('初始化事实合同含重复自然键：' + $Plan.Table) }
        $expectedByKey[$keyText] = $row
    }
    foreach ($row in $ActualRows) {
        Assert-RebuildFieldSet -Object $row -Expected @($fields | ForEach-Object { $_.Name }) -Label ('固定SELECT结果 ' + $Plan.Table)
        $key = [Collections.Generic.List[string]]::new()
        foreach ($name in $Plan.KeyFields) {
            $property = Get-RebuildObjectProperty -Object $row -Name $name
            if ($null -eq $property) { throw ('ActualKeyFieldMissing:' + $name) }
            $keyField = @($fields | Where-Object Name -CEQ $name)[0]
            try { $canonical = Get-RebuildInitializationComparableValue -Value $property.Value -Kind $keyField.Kind }
            catch {
                $source = [regex]::Match($_.ScriptStackTrace, 'rebuild-test-table-groups[.]ps1: line ([0-9]+)')
                $sourceLine = if ($source.Success) { $source.Groups[1].Value } else { '0' }
                $valueType = if ($null -eq $property.Value) { 'null' } else { $property.Value.GetType().Name }
                throw ('ActualKeyValueInvalid:' + $name + ':' + $_.Exception.GetType().Name + ':' + $sourceLine + ':' + $valueType)
            }
            $key.Add($canonical)
        }
        $keyText = $key -join '|'
        if ($actualByKey.ContainsKey($keyText)) { $differences.Add('重复实际键') }
        else { $actualByKey[$keyText] = $row }
    }
    foreach ($keyText in $expectedByKey.Keys) {
        if (-not $actualByKey.ContainsKey($keyText)) { $differences.Add('缺少预期行'); continue }
        foreach ($field in $fields) {
            $expectedProperty = Get-RebuildObjectProperty -Object $expectedByKey[$keyText] -Name $field.Name
            $actualProperty = Get-RebuildObjectProperty -Object $actualByKey[$keyText] -Name $field.Name
            $generatedTimeMatch = Test-RebuildInitializationGeneratedTimeMarker -Plan $Plan -FieldName $field.Name -ExpectedValue $expectedProperty.Value -ActualValue $actualProperty.Value -Receipt $Receipt -SourceTenant $SourceTenant
            if ($Plan.Table -ceq 'settlement_method' -and $field.Name -cin @('createdAt', 'updatedAt')) {
                if ($null -ne $generatedTimeMatch) { $settlementGeneratedTimeUsed = $true }
                $settlementActualTimestampCount++
                if ($actualProperty.Value -isnot [string]) { $settlementActualTimestampInvalid = $true }
                else { [void]$settlementActualTimestampValues.Add([string]$actualProperty.Value) }
            }
            if ($null -ne $generatedTimeMatch) {
                if (-not $generatedTimeMatch) { $differences.Add($field.Name) }
                continue
            }
            try { $expectedValue = Get-RebuildInitializationComparableValue -Value $expectedProperty.Value -Kind $field.Kind }
            catch {
                $source = [regex]::Match($_.ScriptStackTrace, 'rebuild-test-table-groups[.]ps1: line ([0-9]+)')
                $sourceLine = if ($source.Success) { $source.Groups[1].Value } else { '0' }
                $valueType = if ($null -eq $expectedProperty.Value) { 'null' } else { $expectedProperty.Value.GetType().Name }
                throw ('ExpectedFieldValueInvalid:' + $field.Name + ':' + $_.Exception.GetType().Name + ':' + $sourceLine + ':' + $valueType)
            }
            try { $actualValue = Get-RebuildInitializationComparableValue -Value $actualProperty.Value -Kind $field.Kind }
            catch {
                $source = [regex]::Match($_.ScriptStackTrace, 'rebuild-test-table-groups[.]ps1: line ([0-9]+)')
                $sourceLine = if ($source.Success) { $source.Groups[1].Value } else { '0' }
                $valueType = if ($null -eq $actualProperty.Value) { 'null' } else { $actualProperty.Value.GetType().Name }
                throw ('ActualFieldValueInvalid:' + $field.Name + ':' + $_.Exception.GetType().Name + ':' + $sourceLine + ':' + $valueType)
            }
            if ($expectedValue -cne $actualValue) { $differences.Add($field.Name) }
        }
    }
    foreach ($keyText in $actualByKey.Keys) { if (-not $expectedByKey.ContainsKey($keyText)) { $differences.Add('多出实际行') } }
    if ($settlementGeneratedTimeUsed -and ($ExpectedRows.Count -ne 6 -or $ActualRows.Count -ne 6 -or $settlementActualTimestampCount -ne 12 -or $settlementActualTimestampInvalid -or $settlementActualTimestampValues.Count -ne 1)) { $differences.Add('结算方式生成时间不一致') }
    return @($differences.ToArray() | Select-Object -Unique)
}

function Test-RebuildInitializationContractRelationships {
    param([Parameter(Mandatory = $true)]$Contract)
    $issues = [Collections.Generic.List[string]]::new()
    $versions = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $subjects = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $templates = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $reportVersions = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $reportLineCounts = [Collections.Generic.Dictionary[string, int]]::new([StringComparer]::Ordinal)
    $platformUsers = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($row in @($Contract.publicPresets.subjectVersions)) { [void]$versions.Add([string]$row.versionCode) }
    foreach ($row in @($Contract.publicPresets.subjects)) { [void]$subjects.Add([string]$row.versionCode + '|' + [string]$row.subjectCode) }
    foreach ($row in @($Contract.publicPresets.reportTemplates)) { [void]$templates.Add([string]$row.templateCode) }
    foreach ($row in @($Contract.publicPresets.reportVersions)) { [void]$reportVersions.Add([string]$row.templateCode + '|' + [string]$row.versionCode) }
    foreach ($row in @($Contract.platformIdentity.users)) { [void]$platformUsers.Add([string]$row.userId) }
    foreach ($row in @($Contract.platformIdentity.profiles)) {
        if (-not $platformUsers.Contains([string]$row.userId) -or ([string]$row.createdBy -cne '0' -and -not $platformUsers.Contains([string]$row.createdBy))) { $issues.Add('平台身份资料或创建者缺少公共用户引用') }
    }
    $manifestTenantCodes = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($tenant in @($Contract.tenants)) { [void]$manifestTenantCodes.Add([string]$tenant.tenantCode) }
    foreach ($row in @($Contract.platformIdentity.users)) {
        $profiles = @($Contract.platformIdentity.profiles | Where-Object { [string]$_.userId -ceq [string]$row.userId })
        $platformRoles = @()
        if ($profiles.Count -eq 1) {
            $platformRoles = $profiles[0].roleCodes
            if ($platformRoles -is [string]) { try { $platformRoles = ConvertFrom-RebuildJsonPreservingTimestamps -Text $platformRoles } catch { $platformRoles = @() } }
        }
        $isPlatformIdentity = $profiles.Count -eq 1 -and $profiles[0].username -ceq 'system_admin' -and $profiles[0].dataScope -ceq 'ALL' -and $profiles[0].enabled -eq 1 -and $profiles[0].deleted -eq 0 -and ($platformRoles -is [array]) -and ($platformRoles -ccontains 'system_admin')
        if ($null -ne $row.defaultTenantCode -and -not $manifestTenantCodes.Contains([string]$row.defaultTenantCode) -and -not ($row.defaultTenantCode -ceq 'system' -and $isPlatformIdentity)) { $issues.Add('平台身份默认企业未包含在冻结清单') }
    }
    foreach ($row in @($Contract.publicPresets.subjects)) {
        if (-not $versions.Contains([string]$row.versionCode) -or ($null -ne $row.parentCode -and [string]$row.parentCode -cne '' -and -not $subjects.Contains([string]$row.versionCode + '|' + [string]$row.parentCode))) { $issues.Add('公共科目版本或父科目引用无效') }
    }
    foreach ($row in @($Contract.publicPresets.subjectChanges)) {
        if (-not $versions.Contains([string]$row.versionCode) -or -not $subjects.Contains([string]$row.versionCode + '|' + [string]$row.subjectCode)) { $issues.Add('公共科目变更引用无效') }
    }
    foreach ($row in @($Contract.publicPresets.reportLines)) {
        if (-not $templates.Contains([string]$row.templateCode)) { $issues.Add('公共报表行模板引用无效') }
        if (-not $reportLineCounts.ContainsKey([string]$row.templateCode)) { $reportLineCounts.Add([string]$row.templateCode, 0) }
        $reportLineCounts[[string]$row.templateCode]++
    }
    foreach ($row in @($Contract.publicPresets.reportVersions)) { if (-not $templates.Contains([string]$row.templateCode)) { $issues.Add('公共报表版本模板引用无效') } }
    foreach ($row in @($Contract.publicPresets.reportVersions)) { if ($null -ne $row.subjectVersionCode -and -not $versions.Contains([string]$row.subjectVersionCode)) { $issues.Add('公共报表版本科目版本引用无效') } }
    foreach ($row in @($Contract.publicPresets.reportTemplates)) {
        if ($null -ne $row.subjectVersionCode -and -not $versions.Contains([string]$row.subjectVersionCode)) { $issues.Add('公共报表科目版本引用无效') }
        if ($null -ne $row.currentVersion -and -not $reportVersions.Contains([string]$row.templateCode + '|' + [string]$row.currentVersion)) { $issues.Add('公共报表当前版本缺少不可变版本快照') }
        $actualLineCount = if ($reportLineCounts.ContainsKey([string]$row.templateCode)) { $reportLineCounts[[string]$row.templateCode] } else { 0 }
        if ([int]$row.lineCount -ne $actualLineCount) { $issues.Add('公共报表行数与完整行表不一致') }
    }
    foreach ($tenant in @($Contract.tenants)) {
        $directory = $tenant.directory
        if ([string]$directory.tenantCode -cne [string]$tenant.tenantCode -or
            [string]$tenant.identityRegistry.tenantCode -cne [string]$tenant.tenantCode -or
            [string]$tenant.lifecycleFence.tenantCode -cne [string]$tenant.tenantCode -or
            [string]$tenant.identityRegistry.tenantId -cne [string]$directory.tenantId -or
            [string]$tenant.lifecycleFence.tenantId -cne [string]$directory.tenantId) { $issues.Add('企业目录、身份登记与生命周期ID不一致') }
        if ([string]$tenant.creationReservation.tenantCode -cne [string]$tenant.tenantCode -or
            [string]$tenant.creationReservation.state -cne 'COMPLETED' -or
            -not $platformUsers.Contains([string]$tenant.creationReservation.createdByUserId)) { $issues.Add('企业创建预留未与已授权平台身份及完成状态绑定') }
        $yearText, $monthText = $Contract.businessYearMonth.Split('-')
        $roleCodes = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        $userIds = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        $tenantSubjectCodes = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        $tenantSubjectKeys = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        $tenantVersionCodes = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        $tenantYearVersionKeys = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        foreach ($row in @($tenant.auto.subjectVersions)) { [void]$tenantVersionCodes.Add([string]$row.versionCode) }
        foreach ($row in @($tenant.auto.subjectYearVersions)) {
            [void]$tenantYearVersionKeys.Add([string]$row.year + '|' + [string]$row.versionCode)
            if (-not $tenantVersionCodes.Contains([string]$row.versionCode) -or
                ($row.status -ceq '启用' -and $null -eq $row.activeYear) -or
                ($row.status -ceq '停用' -and $null -ne $row.activeYear) -or
                $row.status -cnotin @('启用', '停用')) { $issues.Add('企业年度科目版本状态或逻辑版本引用无效') }
            if ($row.status -ceq '启用' -and [int]$row.activeYear -ne [int]$row.year) { $issues.Add('企业启用年度关系的派生年度无效') }
        }
        if ($tenant.initializationMode -ceq 'auto' -and -not @($tenant.auto.subjectYearVersions | Where-Object { [int]$_.year -eq [int]$yearText }).Count) { $issues.Add('冻结年度缺少企业科目年度关系') }
        foreach ($row in @($tenant.auto.subjectYearEvents)) {
            if (-not $tenantVersionCodes.Contains([string]$row.versionCode) -or -not $tenantYearVersionKeys.Contains([string]$row.year + '|' + [string]$row.versionCode) -or
                $row.actionCode -cnotin @('迁移基线', '启用', '停用')) { $issues.Add('企业年度科目启停事件缺少对应年度版本或动作') }
        }
        foreach ($row in @($tenant.roles)) { [void]$roleCodes.Add([string]$row.roleCode) }
        foreach ($row in @($tenant.users)) { [void]$userIds.Add([string]$row.userId) }
        foreach ($row in @($tenant.auto.subjects)) {
            [void]$tenantSubjectCodes.Add([string]$row.subjectCode)
            [void]$tenantSubjectKeys.Add([string]$row.versionCode + '|' + [string]$row.subjectCode)
        }
        $initialAdminId = Get-RebuildPropertyValue -Object $tenant.tenantConfig.initializationJson.trustedCreation -Names @('initialAdminUserId')
        if (@($tenant.users | Where-Object { [string]$_.userId -ceq [string]$initialAdminId }).Count -ne 1 -or
            -not $platformUsers.Contains([string]$initialAdminId)) { $issues.Add('企业初始管理员缺少唯一企业用户或公共身份记录') }
        foreach ($row in @($tenant.members)) {
            $memberUser = @($tenant.users | Where-Object { [string]$_.userId -ceq [string]$row.userId })
            if ([string]$row.tenantId -cne [string]$directory.tenantId -or $memberUser.Count -ne 1) { $issues.Add('企业成员登录名或身份引用无效') }
            elseif ([string]$row.loginUsername -cne [string]$memberUser[0].username -or [string]$row.activeUsername -cne [string]$memberUser[0].activeUsername) { $issues.Add('企业成员登录名或身份引用无效') }
        }
        foreach ($row in @($tenant.users)) {
            $publicIdentityMatches = @($Contract.platformIdentity.users | Where-Object { [string]$_.userId -ceq [string]$row.userId })
            $memberMatches = @($tenant.members | Where-Object { [string]$_.userId -ceq [string]$row.userId })
            if ($publicIdentityMatches.Count -ne 1) { $issues.Add('企业用户缺少唯一公共身份记录') }
            if ($memberMatches.Count -ne 1) { $issues.Add('企业用户与公共成员关系不是双向唯一') }
            foreach ($roleCode in @($row.roleCodes)) { if (-not $roleCodes.Contains([string]$roleCode)) { $issues.Add('企业用户角色引用无效') } }
        }
        foreach ($row in @($tenant.auto.subjects)) {
            if (-not $tenantVersionCodes.Contains([string]$row.versionCode) -or ($null -ne $row.parentCode -and [string]$row.parentCode -cne '' -and -not $tenantSubjectKeys.Contains([string]$row.versionCode + '|' + [string]$row.parentCode))) { $issues.Add('企业科目版本或父科目引用无效') }
            if ($null -ne $row.sourceTemplateCode -and -not $subjects.Contains([string]$row.sourceTemplateVersion + '|' + [string]$row.sourceTemplateCode)) { $issues.Add('企业科目原始模板身份引用无效') }
        }
        foreach ($row in @($tenant.auto.subjectChanges)) { if (-not $tenantVersionCodes.Contains([string]$row.versionCode)) { $issues.Add('企业科目变更版本引用无效') } }
        foreach ($row in @($tenant.auto.carryForwardRules)) { if ($null -ne $row.targetSubjectCode -and -not $tenantSubjectCodes.Contains([string]$row.targetSubjectCode)) { $issues.Add('结转规则目标科目引用无效') } }
        foreach ($row in @($tenant.auto.assetCategories)) {
            foreach ($field in @('assetSubjectCode', 'accumulatedDepreciationSubjectCode', 'impairmentSubjectCode')) {
                $subjectReference = $row.$field
                if ($field -ceq 'impairmentSubjectCode' -and $subjectReference -is [string] -and $subjectReference -ceq '') { continue }
                if ($null -ne $subjectReference -and -not @($tenant.auto.subjects | Where-Object { [string]$_.subjectCode -ceq [string]$subjectReference }).Count) { $issues.Add('资产类别科目引用无效') }
            }
        }
        $tenantReportTemplates = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        foreach ($row in @($tenant.auto.reportTemplates)) { [void]$tenantReportTemplates.Add([string]$row.templateCode) }
        $tenantReportLineCounts = [Collections.Generic.Dictionary[string, int]]::new([StringComparer]::Ordinal)
        foreach ($row in @($tenant.auto.reportLines)) {
            if (-not $tenantReportTemplates.Contains([string]$row.templateCode)) { $issues.Add('企业报表行无效模板引用') }
            if (-not $tenantReportLineCounts.ContainsKey([string]$row.templateCode)) { $tenantReportLineCounts.Add([string]$row.templateCode, 0) }
            $tenantReportLineCounts[[string]$row.templateCode]++
        }
        foreach ($row in @($tenant.auto.reportVersions)) { if (-not @($tenant.auto.reportTemplates | Where-Object { [string]$_.templateCode -ceq [string]$row.templateCode }).Count) { $issues.Add('企业报表版本无效模板引用') } }
        foreach ($row in @($tenant.auto.reportTemplates)) {
            if (-not $templates.Contains([string]$row.sourceTemplateCode) -or -not $reportVersions.Contains([string]$row.sourceTemplateCode + '|' + [string]$row.currentVersion)) { $issues.Add('企业报表来源或版本引用无效') }
            if ($null -ne $row.subjectVersionCode -and -not $tenantVersionCodes.Contains([string]$row.subjectVersionCode)) { $issues.Add('企业报表科目版本引用无效') }
            if (-not @($tenant.auto.reportVersions | Where-Object { [string]$_.templateCode -ceq [string]$row.templateCode -and [string]$_.versionCode -ceq [string]$row.currentVersion }).Count) { $issues.Add('企业报表当前版本缺少不可变版本快照') }
            $actualLineCount = if ($tenantReportLineCounts.ContainsKey([string]$row.templateCode)) { $tenantReportLineCounts[[string]$row.templateCode] } else { 0 }
            if ([int]$row.lineCount -ne $actualLineCount) { $issues.Add('企业报表行数与完整行表不一致') }
        }
        $generationRulesByTemplate = [Collections.Generic.Dictionary[string, int]]::new([StringComparer]::Ordinal)
        foreach ($row in @($tenant.auto.reportGenerationRules)) {
            if (-not $tenantReportTemplates.Contains([string]$row.templateCode)) { $issues.Add('企业报表生成规则引用无效模板') }
            if (-not $generationRulesByTemplate.ContainsKey([string]$row.templateCode)) { $generationRulesByTemplate.Add([string]$row.templateCode, 0) }
            $generationRulesByTemplate[[string]$row.templateCode]++
        }
        foreach ($row in @($tenant.auto.reportTemplates)) {
            if (-not $generationRulesByTemplate.ContainsKey([string]$row.templateCode) -or $generationRulesByTemplate[[string]$row.templateCode] -ne 1) {
                $issues.Add('企业报表模板没有唯一生成规则')
            }
        }
        foreach ($row in @($tenant.auto.periods)) { if ([int]$row.year -ne [int]$yearText -or [int]$row.month -lt 1 -or [int]$row.month -gt [int]$monthText) { $issues.Add('会计期间超出冻结业务年月') } }
        if ($tenant.initializationMode -ceq 'auto') {
            $actualMonths = @($tenant.auto.periods | ForEach-Object { [int]$_.month } | Sort-Object)
            $expectedMonths = @(1..[int]$monthText)
            if (($actualMonths -join ',') -cne ($expectedMonths -join ',')) { $issues.Add('会计期间未从冻结年度一月连续覆盖至业务月') }
        }
        $periodIds = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        foreach ($row in @($tenant.auto.periods)) { [void]$periodIds.Add([string]$row.id) }
        foreach ($row in @($tenant.auto.periodEnabled)) {
            if ([int]$row.year -ne [int]$yearText -or -not $periodIds.Contains([string]$row.periodId)) { $issues.Add('年度启用关系未指向本企业实际期间') }
        }
        if ($tenant.initializationMode -ceq 'auto' -and @($tenant.auto.periodEnabled).Count -ne 1) { $issues.Add('年度启用关系未唯一指向冻结年度') }
    }
    return @($issues.ToArray() | Select-Object -Unique)
}

function Get-RebuildCatalogSnapshot {
    param([Parameter(Mandatory = $true)][string]$ProjectRoot, [switch]$ForLegacyRebuild)
    # 目录读取核对当前定义和原生参照。旧重建执行才编译它支持的公共 ALTER。
    $compiled = Get-TenantTableCatalogDefinitions -ProjectRoot $ProjectRoot -ForNativeReference:(-not $ForLegacyRebuild)
    $null = Assert-TenantNativeStructureReference -Reference $compiled.NativeStructureReference -Definitions $compiled.Definitions -DefinitionInputs $compiled.DefinitionInputs
    return [pscustomobject][ordered]@{
        CatalogSha256 = $compiled.CatalogSha256
        PublicTableCount = [int]$compiled.PublicTableCount
        EnterpriseTableCount = [int]$compiled.EnterpriseTableCount
        ColumnCount = [int]$compiled.ColumnCount
        PublicNames = @($compiled.PublicNames)
        EnterpriseSuffixes = @($compiled.EnterpriseSuffixes)
        Definitions = @($compiled.Definitions)
        DefinitionInputs = @($compiled.DefinitionInputs)
    }
}

function Assert-RebuildSqlPolicy {
    param(
        [Parameter(Mandatory = $true)][string]$Sql,
        [Parameter(Mandatory = $true)][ValidateSet('Read', 'Apply', 'Verify')][string]$Kind
    )
    $guardSql = [regex]::Replace($Sql, '(?i)\bON\s+UPDATE\s+CURRENT_TIMESTAMP(?:\s*\(\s*[0-6]\s*\))?(?=\s|,|\)|;|$)', 'ON CURRENT_TIMESTAMP')
    if ($Kind -ceq 'Read' -and ($Sql -notmatch '\A\s*SELECT\b' -or $Sql -match ';\s*\S')) { throw 'Plan只允许单条固定只读查询。' }
    if ($Kind -ceq 'Apply' -and $guardSql -match '(?i)\b(?:DROP\s+DATABASE|TRUNCATE|DELETE|UPDATE|INSERT|REPLACE|USE)\b') { throw 'DDL执行包包含未允许的数据库或行级操作。' }
    if ($Kind -ceq 'Verify' -and $guardSql -match '(?i)\b(?:DROP\s+DATABASE|TRUNCATE|DELETE|UPDATE|INSERT|REPLACE|ALTER\s+TABLE|USE)\b') { throw 'Verify只允许临时结构比较及只读查询。' }
    return $true
}

function Invoke-RebuildMysql {
    param(
        [Parameter(Mandatory = $true)][string]$Sql,
        [Parameter(Mandatory = $true)][ValidateSet('Read', 'Apply', 'Verify')][string]$Kind
    )
    Assert-RebuildSqlPolicy -Sql $Sql -Kind $Kind | Out-Null

    $client = 'F:\deve_env\phpstudy_pro\Extensions\MySQL8.0.12\bin\mysql.exe'
    if (-not (Test-Path -LiteralPath $client -PathType Leaf)) { throw '固定MySQL 8.0.12客户端不可用。' }
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $client
    $start.Arguments = '--host=127.0.0.1 --protocol=TCP --port=3306 --user=root --database=finance_test --default-character-set=utf8mb4 --batch --raw --skip-column-names'
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $utf8 = [Text.UTF8Encoding]::new($false, $true)
    $start.StandardOutputEncoding = $utf8
    $start.StandardErrorEncoding = $utf8
    $clientDirectory = $null
    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $start
    $started = $false
    $secret = $null
    try {
        $clientDirectory = Set-TestMySqlClientIsolation -Start $start
        $secret = Get-LocalMySqlAdminSecret
        $start.EnvironmentVariables['MYSQL_PWD'] = $secret
        if (-not $process.Start()) { throw '固定MySQL客户端无法启动。' }
        $started = $true
        [void]$start.EnvironmentVariables.Remove('MYSQL_PWD')
        $stdout = $process.StandardOutput.ReadToEndAsync()
        $stderr = $process.StandardError.ReadToEndAsync()
        $writer = [IO.StreamWriter]::new($process.StandardInput.BaseStream, [Text.UTF8Encoding]::new($false))
        $writer.Write($Sql)
        if (-not $Sql.EndsWith("`n")) { $writer.Write("`n") }
        $writer.Flush()
        $writer.Dispose()
        if (-not $process.WaitForExit(300000)) {
            $process.Kill()
            [void]$process.WaitForExit(5000)
            throw '固定MySQL操作超时；应用必须保持停止并按已验证备份恢复。'
        }
        $output = $stdout.GetAwaiter().GetResult()
        [void]$stderr.GetAwaiter().GetResult()
        if ($process.ExitCode -ne 0) {
            if ($Kind -ceq 'Apply') { throw '公共DDL部分执行失败；应用必须保持停止，使用已验证备份恢复或重新冻结计划。' }
            throw '固定MySQL核验失败；未通过Verify。'
        }
        return @($output -split '\r?\n' | Where-Object { $_ -ne '' })
    } finally {
        $secret = $null
        Close-TestMySqlClientProcess -Process $process -Started $started
        if ($clientDirectory) { Remove-TestPrivateClientDirectory -Directory $clientDirectory }
    }
}

function Get-RebuildDatabaseIdentity {
    $rows = @(Invoke-RebuildMysql -Kind Read -Sql "SELECT CONCAT(SUBSTRING_INDEX(VERSION(),'-',1),'|',DATABASE(),'|',@@port,'|',SUBSTRING_INDEX(CURRENT_USER(),'@',1))")
    if ($rows.Count -ne 1 -or $rows[0] -cne '8.0.12|finance_test|3306|root') { throw '数据库身份不是固定finance_test测试库。' }
    return [pscustomobject][ordered]@{ Host = '127.0.0.1'; Port = 3306; Database = 'finance_test'; Account = 'root'; ServerVersion = '8.0.12' }
}

function Get-RebuildDatabaseObjects {
    $rows = @(Invoke-RebuildMysql -Kind Read -Sql "SELECT CONCAT(table_name,'|',table_type) FROM information_schema.tables WHERE table_schema=DATABASE() ORDER BY table_name")
    $tables = [Collections.Generic.List[string]]::new()
    $nonTable = [Collections.Generic.List[string]]::new()
    foreach ($row in $rows) {
        if ($row -notmatch '\A(?<name>[^|]+)\|(?<kind>BASE TABLE|VIEW)\z') { throw '数据库对象清单格式无效。' }
        if ($Matches.kind -ceq 'BASE TABLE') { $tables.Add($Matches.name) }
        else { $nonTable.Add($Matches.name) }
    }
    if ($nonTable.Count -gt 0) { throw '数据库含视图等非表对象；按固定备份门禁不能继续重建。' }
    return @($tables.ToArray())
}

function Get-RebuildDatabaseSchemaSha256 {
    param([string[]]$TableNames)
    $tableFilter = ''
    if ($PSBoundParameters.ContainsKey('TableNames') -and $TableNames.Count -eq 0) {
        $tableFilter = ' AND 1=0'
    } elseif ($PSBoundParameters.ContainsKey('TableNames')) {
        $encoded = [Collections.Generic.List[string]]::new()
        foreach ($name in $TableNames) {
            $hex = [BitConverter]::ToString([Text.Encoding]::UTF8.GetBytes($name)).Replace('-', '')
            $encoded.Add('CONVERT(0x' + $hex + ' USING utf8mb4)')
        }
        $tableFilter = ' AND table_name IN (' + ($encoded -join ',') + ')'
    }
    $sql = @"
SELECT HEX(CAST(JSON_ARRAY('T',table_name,table_type,engine,table_collation,row_format,create_options,table_comment) AS CHAR CHARACTER SET utf8mb4)) FROM information_schema.tables WHERE table_schema=DATABASE()$tableFilter
UNION ALL
SELECT HEX(CAST(JSON_ARRAY('C',table_name,ordinal_position,column_name,column_type,is_nullable,column_default,extra,collation_name,column_comment,generation_expression) AS CHAR CHARACTER SET utf8mb4)) FROM information_schema.columns WHERE table_schema=DATABASE()$tableFilter
UNION ALL
SELECT HEX(CAST(JSON_ARRAY('I',table_name,index_name,seq_in_index,column_name,sub_part,collation,index_type,non_unique,is_visible,index_comment) AS CHAR CHARACTER SET utf8mb4)) FROM information_schema.statistics WHERE table_schema=DATABASE()$tableFilter
UNION ALL
SELECT HEX(CAST(JSON_ARRAY('K',table_name,constraint_name,ordinal_position,column_name,referenced_table_schema,referenced_table_name,referenced_column_name) AS CHAR CHARACTER SET utf8mb4)) FROM information_schema.key_column_usage WHERE table_schema=DATABASE()$tableFilter
UNION ALL
SELECT HEX(CAST(JSON_ARRAY('R',table_name,constraint_name,unique_constraint_name,match_option,update_rule,delete_rule) AS CHAR CHARACTER SET utf8mb4)) FROM information_schema.referential_constraints WHERE constraint_schema=DATABASE()$tableFilter
ORDER BY 1
"@
    $rows = @(Invoke-RebuildMysql -Kind Read -Sql $sql.Trim())
    if (@($rows | Where-Object { $_ -cnotmatch '^[A-F0-9]+$' }).Count -gt 0) { throw '数据库结构摘要格式无效。' }
    return Get-RebuildTextSha256 -Text (($rows -join "`n") + "`n")
}

function Get-RebuildCurrentSnapshot {
    param([Parameter(Mandatory = $true)][string]$ProjectRoot)
    $catalog = Get-RebuildCatalogSnapshot -ProjectRoot $ProjectRoot -ForLegacyRebuild
    $manifest = Get-RebuildManifestSnapshot -ProjectRoot $ProjectRoot
    $source = Get-RebuildSourceSummary -ProjectRoot $ProjectRoot -CompiledCatalog $catalog
    $initialization = Get-RebuildInitializationContractSnapshot -ProjectRoot $ProjectRoot -Manifest $manifest
    return [pscustomobject][ordered]@{
        Catalog = $catalog
        Manifest = $manifest
        SourceSummary = $source
        InitializationContract = $initialization.Contract
        InitializationContractSnapshot = [pscustomobject][ordered]@{
            Present = $initialization.Present
            Path = $initialization.Path
            Sha256 = $initialization.Sha256
            SourceSha256 = $initialization.SourceSha256
            SourceInputs = @($initialization.SourceInputs)
            ModeCoverage = @($initialization.ModeCoverage)
        }
    }
}

function Assert-RebuildCurrentInputsMatch {
    param([Parameter(Mandatory = $true)]$Payload, [Parameter(Mandatory = $true)][string]$ProjectRoot)
    $current = Get-RebuildCurrentSnapshot -ProjectRoot $ProjectRoot
    if ($current.Catalog.CatalogSha256 -cne $Payload.Catalog.CatalogSha256 -or
        $current.SourceSummary.Sha256 -cne $Payload.SourceSummary.Sha256 -or
        $current.Manifest.Sha256 -cne $Payload.Manifest.Sha256) {
        throw 'SQL、目录、应用源码、兼容配置或初始化清单摘要已漂移；拒绝沿用旧计划。'
    }
    if ($null -ne (Get-RebuildObjectProperty -Object $Payload -Name 'InitializationContractSnapshot')) {
        $frozen = $Payload.InitializationContractSnapshot
        $now = $current.InitializationContractSnapshot
        if (-not $now.Present -or $now.Path -cne $frozen.Path -or $now.Sha256 -cne $frozen.Sha256 -or
            $now.SourceSha256 -cne $frozen.SourceSha256 -or (@($now.ModeCoverage) -join "`n") -cne (@($frozen.ModeCoverage) -join "`n")) {
            throw '初始化事实合同、定义来源或企业模式覆盖已漂移；拒绝沿用旧计划。'
        }
    }
    return $current
}

function Read-RebuildPlanPackage {
    param([Parameter(Mandatory = $true)][string]$Path, [Parameter(Mandatory = $true)][string]$ProjectRoot)
    $full = Assert-RebuildTempPath -Path $Path -ProjectRoot $ProjectRoot -ExpectedLeafPattern '^tenant-table-rebuild-plan-[a-f0-9]{32}[.]json$'
    if (-not (Test-Path -LiteralPath $full -PathType Leaf)) { throw '冻结重建计划不存在。' }
    try { $package = ConvertFrom-RebuildJsonPreservingTimestamps -Text (Get-Content -LiteralPath $full -Raw -Encoding UTF8 -ErrorAction Stop) }
    catch { throw '冻结重建计划无法解析。' }
    Assert-RebuildFieldSet -Object $package -Expected @('Payload', 'PlanSha256') -Label '冻结执行包'
    if ($package.PlanSha256 -cnotmatch '^[0-9A-F]{64}$' -or (Get-RebuildPayloadDigest -Payload $package.Payload) -cne $package.PlanSha256) {
        throw '冻结执行包摘要校验失败。'
    }
    if ($package.Payload.SchemaVersion -ne 1 -or $package.Payload.DatabaseIdentity.Database -cne 'finance_test') {
        throw '冻结执行包版本或数据库身份无效。'
    }
    return $package
}

function Write-RebuildJsonPackage {
    param([Parameter(Mandatory = $true)]$Package, [Parameter(Mandatory = $true)][string]$Path)
    if (Test-Path -LiteralPath $Path) { throw '拒绝覆盖已有执行包或收据。' }
    $json = ConvertTo-Json -InputObject $Package -Depth 100
    [IO.File]::WriteAllText($Path, $json + "`n", [Text.UTF8Encoding]::new($false))
}

function Get-RebuildFrozenTargetPlan {
    param([Parameter(Mandatory = $true)]$Payload)
    $simpleCatalog = [pscustomobject]@{
        public_names = @($Payload.Catalog.PublicNames)
        enterprise_suffixes = @($Payload.Catalog.EnterpriseSuffixes)
    }
    $codes = @($Payload.Manifest.Tenants | ForEach-Object { $_.tenantCode })
    return Get-RebuildObjectPlan -Catalog $simpleCatalog -TenantCodes $codes -ExistingObjects @($Payload.Objects.ExistingTables) -LegacyTables @($script:RebuildLegacyTables)
}

function Assert-RebuildFrozenObjectPlan {
    param([Parameter(Mandatory = $true)]$Payload)
    $expected = Get-RebuildFrozenTargetPlan -Payload $Payload
    foreach ($property in @('Create', 'Drop', 'Keep')) {
        $actual = @($Payload.Objects.$property)
        $want = @($expected.$property)
        if ($actual.Count -ne $want.Count) { throw '冻结对象清单与固定目录规划不一致。' }
        for ($i = 0; $i -lt $want.Count; $i++) {
            if ($actual[$i] -cne $want[$i]) { throw '冻结对象清单与固定目录规划不一致。' }
        }
    }
}

function Get-RebuildDependencyOrderedPublicDefinitions {
    param([Parameter(Mandatory = $true)]$Catalog)
    $public = @($Catalog.Definitions | Where-Object Ownership -CEQ 'public')
    if ($public.Count -ne $Catalog.PublicTableCount) { throw '公共目录定义数量不一致。' }
    $byName = @{}
    foreach ($definition in $public) {
        if ($definition.Name -cnotmatch '^[a-z][a-z0-9_]{0,63}$' -or $byName.ContainsKey($definition.Name)) { throw '公共定义名重复或无效。' }
        $byName[$definition.Name] = $definition
    }
    $ordered = [Collections.Generic.List[object]]::new()
    $remaining = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($name in $byName.Keys) { [void]$remaining.Add($name) }
    while ($remaining.Count -gt 0) {
        $progress = $false
        foreach ($name in @($remaining | Sort-Object -CaseSensitive)) {
            $definition = $byName[$name]
            $dependencies = [Collections.Generic.List[string]]::new()
            foreach ($match in [regex]::Matches($definition.CreateSql, '(?i)\bREFERENCES\s+`(?<name>[a-z][a-z0-9_]*)`')) {
                if ($byName.ContainsKey($match.Groups['name'].Value)) { $dependencies.Add($match.Groups['name'].Value) }
            }
            if (@($dependencies | Where-Object { $remaining.Contains($_) }).Count -eq 0) {
                $ordered.Add($definition)
                [void]$remaining.Remove($name)
                $progress = $true
            }
        }
        if (-not $progress) { throw '公共定义存在循环或未解析的建表依赖。' }
    }
    return @($ordered.ToArray())
}

function New-RebuildPublicDdlBatch {
    param([Parameter(Mandatory = $true)]$Payload)
    $lines = [Collections.Generic.List[string]]::new()
    $lines.Add("SET SESSION sql_mode='STRICT_ALL_TABLES,NO_ENGINE_SUBSTITUTION';")
    $lines.Add('SET SESSION FOREIGN_KEY_CHECKS=0;')
    foreach ($name in @($Payload.Objects.Drop)) {
        if ($name -cnotmatch '^[a-z][a-z0-9_]{0,63}$' -or $script:RebuildProtectedTables -contains $name) { throw '冻结删除对象包含未允许表名或受保护对象。' }
        $lines.Add('DROP TABLE IF EXISTS `' + $name + '`;')
    }
    $lines.Add('SET SESSION FOREIGN_KEY_CHECKS=1;')
    foreach ($definition in (Get-RebuildDependencyOrderedPublicDefinitions -Catalog $Payload.Catalog)) {
        if ($definition.CreateSql -notmatch '(?i)\ACREATE\s+TABLE\s+(?:IF\s+NOT\s+EXISTS\s+)?') { throw '公共定义不是固定CREATE TABLE。' }
        $lines.Add($definition.CreateSql.Trim().TrimEnd(';') + ';')
        foreach ($upgrade in @($definition.UpdateSql)) {
            if ($definition.Name -cne 'tenant' -or $upgrade -notmatch '(?is)\AALTER\s+TABLE\s+`?tenant`?\s+') { throw '公共结构含有未登记升级操作。' }
            $lines.Add($upgrade.Trim().TrimEnd(';') + ';')
        }
    }
    return ($lines -join "`n")
}

function Invoke-RebuildPlan {
    param([string]$ProjectRoot, [string]$PackagePath)
    Assert-RebuildProjectRoot -ProjectRoot $ProjectRoot
    $packagePathFull = Assert-RebuildTempPath -Path $PackagePath -ProjectRoot $ProjectRoot -ExpectedLeafPattern '^tenant-table-rebuild-plan-[a-f0-9]{32}[.]json$'
    if (Test-Path -LiteralPath $packagePathFull) { throw '拒绝覆盖已有冻结计划。' }
    $current = Get-RebuildCurrentSnapshot -ProjectRoot $ProjectRoot
    if (-not $current.InitializationContractSnapshot.Present -or $null -eq $current.InitializationContract) { throw '缺少冻结的初始化事实合同；不能生成可验证计划。' }
    $identity = Get-RebuildDatabaseIdentity
    $objects = @(Get-RebuildDatabaseObjects)
    $schemaSha = Get-RebuildDatabaseSchemaSha256
    $catalogForPlan = [pscustomobject]@{ public_names = @($current.Catalog.PublicNames); enterprise_suffixes = @($current.Catalog.EnterpriseSuffixes) }
    $objectPlan = Get-RebuildObjectPlan -Catalog $catalogForPlan -TenantCodes @($current.Manifest.Tenants | ForEach-Object { $_.tenantCode }) -ExistingObjects $objects -LegacyTables $script:RebuildLegacyTables
    $payload = [pscustomobject][ordered]@{
        SchemaVersion = 1
        CreatedUtc = [DateTime]::UtcNow.ToString('o', [Globalization.CultureInfo]::InvariantCulture)
        DatabaseIdentity = $identity
        Manifest = $current.Manifest
        Catalog = $current.Catalog
        SourceSummary = $current.SourceSummary
        InitializationContract = $current.InitializationContract
        InitializationContractSnapshot = $current.InitializationContractSnapshot
        Objects = [pscustomobject][ordered]@{
            ExistingTables = $objects
            ExistingSchemaSha256 = $schemaSha
            Drop = @($objectPlan.Drop)
            Create = @($objectPlan.Create)
            Keep = @($objectPlan.Keep)
            KeepSchemaSha256 = Get-RebuildDatabaseSchemaSha256 -TableNames @($objectPlan.Keep)
        }
        InitializationStatus = 'PendingMainBootstrapAndApi'
    }
    $digest = Get-RebuildPayloadDigest -Payload $payload
    $package = [pscustomobject][ordered]@{ Payload = $payload; PlanSha256 = $digest }
    Write-RebuildJsonPackage -Package $package -Path $packagePathFull
    [pscustomobject][ordered]@{
        Status = 'PLAN_READY'
        PlanPath = $packagePathFull
        PlanSha256 = $digest
        Database = $identity.Database
        Catalog = [pscustomobject]@{ PublicTableCount = $current.Catalog.PublicTableCount; EnterpriseTableCount = $current.Catalog.EnterpriseTableCount; ColumnCount = $current.Catalog.ColumnCount; DefinitionInputCount = @($current.Catalog.DefinitionInputs).Count; CatalogSha256 = $current.Catalog.CatalogSha256 }
        ManifestPath = $current.Manifest.Path
        ManifestSha256 = $current.Manifest.Sha256
        TenantCodes = @($current.Manifest.Tenants | ForEach-Object { $_.tenantCode })
        SourceSummarySha256 = $current.SourceSummary.Sha256
        SourceInputCount = $current.SourceSummary.InputCount
        Drop = @($objectPlan.Drop)
        Create = @($objectPlan.Create)
        Keep = @($objectPlan.Keep)
        InitializationStatus = 'PendingMainBootstrapAndApi'
    }
}

function Invoke-RebuildBackupGuard {
    param([Parameter(Mandatory = $true)][string]$ProjectRoot, [Parameter(Mandatory = $true)][string]$ReceiptPath,
        [Parameter(Mandatory = $true)][string]$PlanPath, [Parameter(Mandatory = $true)][string]$ConfirmedPlanSha256,
        [ValidateSet('Guard', 'KeepGuard')][string]$Phase = 'Guard', [switch]$AllowIdleEmptyEventScheduler)
    $backupScript = Join-Path $ProjectRoot 'scripts/backup-test-database.ps1'
    if (-not (Test-Path -LiteralPath $backupScript -PathType Leaf)) { throw '固定test备份门禁脚本不存在。' }
    try {
        $result = @(& $backupScript -Phase $Phase -ReceiptPath $ReceiptPath -PlanPath $PlanPath -ConfirmedPlanSha256 $ConfirmedPlanSha256 -ConfirmedQuietWindow -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler.IsPresent 2>$null)
    } catch {
        throw 'test备份收据、停写门禁或数据库快照校验失败。'
    }
    $marker = if ($Phase -ceq 'KeepGuard') { 'TEST_DATABASE_BACKUP_KEEP_GUARD_OK' } else { 'TEST_DATABASE_BACKUP_GUARD_OK' }
    if (@($result | Where-Object { $_ -ceq $marker }).Count -ne 1) {
        throw 'test备份收据、停写门禁或数据库快照校验失败。'
    }
    return $true
}

function Invoke-RebuildApply {
    param([string]$ProjectRoot, [string]$InputPlanPath, [string]$ReceiptOutputPath, [string]$ConfirmedDigest, [string]$BackupReceipt, [bool]$QuietWindowConfirmed, [bool]$AllowIdleEmptyEventScheduler)
    Assert-RebuildProjectRoot -ProjectRoot $ProjectRoot
    if (-not $QuietWindowConfirmed) { throw 'Apply必须显式确认固定test停写窗口。' }
    if (-not $BackupReceipt) { throw 'Apply必须提供固定脚本生成的私有备份收据。' }
    $receiptPathFull = Assert-RebuildTempPath -Path $ReceiptOutputPath -ProjectRoot $ProjectRoot -ExpectedLeafPattern '^tenant-table-rebuild-apply-receipt-[a-f0-9]{32}[.]json$'
    if (Test-Path -LiteralPath $receiptPathFull) { throw '拒绝覆盖已有公共DDL收据。' }
    $package = Read-RebuildPlanPackage -Path $InputPlanPath -ProjectRoot $ProjectRoot
    $payload = $package.Payload
    if ($ConfirmedDigest -cne $package.PlanSha256 -or (Get-RebuildPayloadDigest -Payload $payload) -cne $package.PlanSha256) {
        throw '冻结执行包摘要与精确确认值不一致。'
    }
    Assert-RebuildFrozenObjectPlan -Payload $payload
    $current = Assert-RebuildCurrentInputsMatch -Payload $payload -ProjectRoot $ProjectRoot
    $identity = Get-RebuildDatabaseIdentity
    if ($identity.Database -cne $payload.DatabaseIdentity.Database -or $identity.ServerVersion -cne $payload.DatabaseIdentity.ServerVersion) { throw '固定test数据库身份发生变化。' }
    $objects = @(Get-RebuildDatabaseObjects)
    $currentObjectPlan = Get-RebuildObjectPlan -Catalog ([pscustomobject]@{ public_names=@($current.Catalog.PublicNames); enterprise_suffixes=@($current.Catalog.EnterpriseSuffixes) }) -TenantCodes @($current.Manifest.Tenants | ForEach-Object { $_.tenantCode }) -ExistingObjects $objects -LegacyTables $script:RebuildLegacyTables
    $currentSchemaSha = Get-RebuildDatabaseSchemaSha256
    if ($currentSchemaSha -cne $payload.Objects.ExistingSchemaSha256) { throw '数据库对象结构已漂移；拒绝沿用冻结计划。' }
    foreach ($field in @('Drop', 'Create', 'Keep')) {
        $want = @($payload.Objects.$field); $actual = @($currentObjectPlan.$field)
        if ($want.Count -ne $actual.Count) { throw '数据库对象清单已漂移；拒绝沿用冻结计划。' }
        for ($i = 0; $i -lt $want.Count; $i++) { if ($want[$i] -cne $actual[$i]) { throw '数据库对象清单已漂移；拒绝沿用冻结计划。' } }
    }
    $backupFull = Assert-RebuildBackupReceiptPath -Path $BackupReceipt
    $backupHashBeforeGuard = (Get-FileHash -LiteralPath $backupFull -Algorithm SHA256 -ErrorAction Stop).Hash
    $backupVerified = Invoke-RebuildBackupGuard -ProjectRoot $ProjectRoot -ReceiptPath $backupFull -PlanPath $InputPlanPath -ConfirmedPlanSha256 $package.PlanSha256 -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler
    if ((Get-FileHash -LiteralPath $backupFull -Algorithm SHA256 -ErrorAction Stop).Hash -cne $backupHashBeforeGuard) { throw '备份收据在停写门禁期间发生变化。' }
    Assert-RebuildApplyEnvelope -Payload $payload -ExpectedDigest $package.PlanSha256 -ConfirmedDigest $ConfirmedDigest -WritePathsStopped:$true -BackupReceiptVerified:$backupVerified | Out-Null

    $null = Assert-RebuildCurrentInputsMatch -Payload $payload -ProjectRoot $ProjectRoot
    $afterGuardIdentity = Get-RebuildDatabaseIdentity
    $afterGuardObjects = @(Get-RebuildDatabaseObjects)
    $afterGuardSchema = Get-RebuildDatabaseSchemaSha256
    if ($afterGuardIdentity.Database -cne $payload.DatabaseIdentity.Database -or $afterGuardSchema -cne $payload.Objects.ExistingSchemaSha256) {
        throw '停写门禁期间数据库身份或对象结构发生变化；未执行DDL。'
    }
    $beforeNames = @($payload.Objects.ExistingTables)
    $afterNames = @($afterGuardObjects)
    if ($beforeNames.Count -ne $afterNames.Count) { throw '停写门禁期间数据库对象清单发生变化；未执行DDL。' }
    for ($i = 0; $i -lt $beforeNames.Count; $i++) { if ($beforeNames[$i] -cne $afterNames[$i]) { throw '停写门禁期间数据库对象清单发生变化；未执行DDL。' } }

    $sql = New-RebuildPublicDdlBatch -Payload $payload
    [void](Invoke-RebuildMysql -Kind Apply -Sql $sql)
    $receiptPayload = [pscustomobject][ordered]@{
        SchemaVersion = 1
        PlanSha256 = $package.PlanSha256
        PublicDdlStatus = 'Complete'
        PublicTableCount = [int]$payload.Catalog.PublicTableCount
        InitializationStatus = 'PendingMainBootstrapAndApi'
        CreatedUtc = [DateTime]::UtcNow.ToString('o', [Globalization.CultureInfo]::InvariantCulture)
        BackupReceiptSha256 = $backupHashBeforeGuard
    }
    $receiptDigest = Get-RebuildPayloadDigest -Payload $receiptPayload
    $receiptPackage = [pscustomobject][ordered]@{ Payload = $receiptPayload; ReceiptSha256 = $receiptDigest }
    Write-RebuildJsonPackage -Package $receiptPackage -Path $receiptPathFull
    return [pscustomobject][ordered]@{
        Status = 'PUBLIC_DDL_COMPLETE'
        PlanSha256 = $package.PlanSha256
        ApplyReceiptPath = $receiptPathFull
        PublicTableCount = $receiptPayload.PublicTableCount
        InitializationStatus = 'PendingMainBootstrapAndApi'
    }
}

function Assert-RebuildApplyReceiptPayload {
    param([Parameter(Mandatory = $true)]$Payload)
    Assert-RebuildFieldSet -Object $Payload -Expected @(
        'SchemaVersion', 'PlanSha256', 'PublicDdlStatus', 'PublicTableCount',
        'InitializationStatus', 'CreatedUtc', 'BackupReceiptSha256'
    ) -Label '公共DDL收据载荷'
    if ($Payload.SchemaVersion -ne 1 -or
        $Payload.PlanSha256 -cnotmatch '^[0-9A-F]{64}$' -or
        $Payload.PublicDdlStatus -cne 'Complete' -or
        $Payload.PublicTableCount -isnot [int] -or $Payload.PublicTableCount -le 0 -or
        $Payload.InitializationStatus -cne 'PendingMainBootstrapAndApi' -or
        $Payload.BackupReceiptSha256 -cnotmatch '^[0-9A-F]{64}$') {
        throw '公共DDL收据载荷状态或摘要格式无效。'
    }
    $created = $null
    if ($Payload.CreatedUtc -is [DateTime]) { $created = $Payload.CreatedUtc }
    elseif ($Payload.CreatedUtc -is [string]) {
        $parsed = [DateTime]::MinValue
        if ([DateTime]::TryParse($Payload.CreatedUtc, [Globalization.CultureInfo]::InvariantCulture, [Globalization.DateTimeStyles]::RoundtripKind, [ref]$parsed)) { $created = $parsed }
    }
    if ($null -eq $created -or $created.Kind -ne [DateTimeKind]::Utc) { throw '公共DDL收据时间字段无效。' }
    return $true
}

function Read-RebuildApplyReceipt {
    param([Parameter(Mandatory = $true)][string]$Path, [Parameter(Mandatory = $true)][string]$ProjectRoot)
    $full = Assert-RebuildTempPath -Path $Path -ProjectRoot $ProjectRoot -ExpectedLeafPattern '^tenant-table-rebuild-apply-receipt-[a-f0-9]{32}[.]json$'
    if (-not (Test-Path -LiteralPath $full -PathType Leaf)) { throw '公共DDL收据不存在。' }
    try { $package = ConvertFrom-RebuildJsonPreservingTimestamps -Text (Get-Content -LiteralPath $full -Raw -Encoding UTF8 -ErrorAction Stop) }
    catch { throw '公共DDL收据无法解析。' }
    Assert-RebuildFieldSet -Object $package -Expected @('Payload', 'ReceiptSha256') -Label '公共DDL收据'
    Assert-RebuildApplyReceiptPayload -Payload $package.Payload | Out-Null
    if ($package.ReceiptSha256 -cnotmatch '^[0-9A-F]{64}$' -or (Get-RebuildPayloadDigest -Payload $package.Payload) -cne $package.ReceiptSha256) { throw '公共DDL收据摘要校验失败。' }
    return $package.Payload
}

function Read-RebuildInitializationReceipt {
    param([Parameter(Mandatory = $true)][string]$Path, [Parameter(Mandatory = $true)][string]$ProjectRoot, [Parameter(Mandatory = $true)][string[]]$TenantCodes)
    $full = Assert-RebuildTempPath -Path $Path -ProjectRoot $ProjectRoot -ExpectedLeafPattern '^tenant-table-rebuild-init-receipt-[a-f0-9]{32}[.]json$'
    if (-not (Test-Path -LiteralPath $full -PathType Leaf)) { throw '初始化执行收据不存在。' }
    try { $package = ConvertFrom-RebuildJsonPreservingTimestamps -Text (Get-Content -LiteralPath $full -Raw -Encoding UTF8 -ErrorAction Stop) }
    catch { throw '初始化执行收据无法解析。' }
    Assert-RebuildFieldSet -Object $package -Expected @('Payload', 'ReceiptSha256') -Label '初始化执行收据'
    $payload = $package.Payload
    Assert-RebuildFieldSet -Object $payload -Expected @('schemaVersion', 'planSha256', 'contractSha256', 'runId', 'startedUtc', 'completedUtc', 'stableIds', 'operationIds') -Label '初始化执行收据载荷'
    if ($payload.schemaVersion -ne 1 -or $payload.planSha256 -cnotmatch '^[0-9A-F]{64}$' -or $payload.contractSha256 -cnotmatch '^[0-9A-F]{64}$' -or
        $payload.runId -isnot [string] -or $payload.runId -cnotmatch '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$') {
        throw '初始化执行收据绑定字段无效。'
    }
    $parsedStamps = [Collections.Generic.List[decimal]]::new()
    foreach ($stamp in @($payload.startedUtc, $payload.completedUtc)) {
        try { $parsedStamps.Add((Get-RebuildUtcTimestampNanoseconds -Value $stamp)) }
        catch { throw '初始化执行收据时间窗无效。' }
    }
    if ($parsedStamps[1] -lt $parsedStamps[0]) { throw '初始化执行收据时间窗逆序。' }
    $tenantSet = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($code in $TenantCodes) { [void]$tenantSet.Add($code) }
    $stableIds = @($payload.stableIds)
    if ($stableIds.Count -eq 0) { throw '初始化执行收据缺少稳定ID。' }
    $stableRefs = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $publicPrintStableReferences = @('public.print.SYS-JZ-STD', 'public.print.SYS-SK-STD', 'public.print.SYS-FK-STD', 'public.print.SYS-ZZ-STD')
    foreach ($item in $stableIds) {
        Assert-RebuildFieldSet -Object $item -Expected @('ref', 'tenantCode', 'id') -Label '初始化执行收据稳定ID'
        if ($item.ref -isnot [string] -or ($item.ref -cnotmatch '^[a-z][a-z0-9._:-]{0,127}$' -and $item.ref -cnotin $publicPrintStableReferences) -or
            ($null -ne $item.tenantCode -and ($item.tenantCode -isnot [string] -or $item.tenantCode -cnotmatch '^[A-Z][A-Z0-9]{0,31}$' -or -not $tenantSet.Contains($item.tenantCode))) -or
            -not $stableRefs.Add([string]$item.tenantCode + '|' + $item.ref)) { throw '初始化执行收据稳定ID重复或格式无效。' }
        $stableId = 0L
        if ($item.id -isnot [string] -or $item.id -cnotmatch '^[1-9][0-9]{0,18}$' -or -not [long]::TryParse($item.id, [Globalization.NumberStyles]::None, [Globalization.CultureInfo]::InvariantCulture, [ref]$stableId)) { throw '初始化执行收据稳定ID必须是正十进制整数。' }
    }
    $operationIds = @($payload.operationIds)
    if ($operationIds.Count -eq 0) { throw '初始化执行收据缺少操作ID。' }
    $operationRefs = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($item in $operationIds) {
        $creationOperation = $item.ref -is [string] -and $item.ref.StartsWith('tenant-create:', [StringComparison]::Ordinal)
        $expectedFields = if ($creationOperation) { @('ref', 'tenantCode', 'operationId', 'createdAtIso') } else { @('ref', 'tenantCode', 'operationId') }
        Assert-RebuildFieldSet -Object $item -Expected $expectedFields -Label '初始化执行收据操作ID'
        if ($item.ref -isnot [string] -or $item.ref -cnotmatch '^[a-z][a-z0-9._:-]{0,127}$' -or
            ($null -ne $item.tenantCode -and ($item.tenantCode -isnot [string] -or $item.tenantCode -cnotmatch '^[A-Z][A-Z0-9]{0,31}$' -or -not $tenantSet.Contains($item.tenantCode))) -or
            -not $operationRefs.Add([string]$item.tenantCode + '|' + $item.ref)) { throw '初始化执行收据操作ID重复或格式无效。' }
        if ($creationOperation -and ($item.tenantCode -isnot [string] -or $item.operationId -isnot [string] -or
            $item.operationId -cnotmatch '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$')) { throw '企业创建收据操作ID格式无效。' }
        if (-not $creationOperation -and ($item.operationId -isnot [string] -or $item.operationId -cnotmatch '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$')) { throw '初始化执行收据操作ID格式无效。' }
        if ($creationOperation) {
            try { $createdAtNs = Get-RebuildBusinessLocalTimestampNanoseconds -Value $item.createdAtIso }
            catch { throw '企业创建收据的本地创建时刻无效。' }
            if ($createdAtNs -lt $parsedStamps[0] -or $createdAtNs -gt $parsedStamps[1]) { throw '企业创建时刻不属于本次企业创建执行时间窗。' }
        }
    }
    if ($package.ReceiptSha256 -cnotmatch '^[0-9A-F]{64}$' -or (Get-RebuildInitializationReceiptDigest -Payload $payload) -cne $package.ReceiptSha256) { throw '初始化执行收据摘要校验失败。' }
    return $payload
}

function Get-RebuildInitializationReceiptDigest {
    param([Parameter(Mandatory = $true)]$Payload)
    $normalized = [ordered]@{}
    foreach ($property in (Get-RebuildObjectProperties -Object $Payload)) {
        if ($property.Name -in @('startedUtc', 'completedUtc')) {
            $null = Get-RebuildUtcTimestampNanoseconds -Value $property.Value
            if ($property.Value -is [DateTime]) { $normalized[$property.Name] = $property.Value.ToString('o', [Globalization.CultureInfo]::InvariantCulture) }
            else { $normalized[$property.Name] = $property.Value }
        } else { $normalized[$property.Name] = $property.Value }
    }
    return Get-RebuildPayloadDigest -Payload ([pscustomobject]$normalized)
}

function Get-RebuildMetadataReferences {
    param([Parameter(Mandatory = $true)]$Definitions, [Parameter(Mandatory = $true)]$Targets)
    $references = [Collections.Generic.List[object]]::new()
    $seen = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    $keyIdentifier = '(?:`[a-z][a-z0-9_]*`|[a-z][a-z0-9_]*)'
    $keyColumn = $keyIdentifier + '(?:\([1-9][0-9]*\))?'
    $keyPattern = '^(?:PRIMARY KEY|(?:UNIQUE )?KEY ' + $keyIdentifier + ')\s*\([ ]*' +
        $keyColumn + '(?:[ ]*,[ ]*' + $keyColumn + ')*[ ]*\)(?: COMMENT ''[^'';\\\r\n]*'')?\z'
    $sequence = 0
    foreach ($target in $Targets) {
        if ($target.LogicalName -cnotmatch '^[a-z][a-z0-9_]*$' -or $target.TargetName -cnotmatch '^[a-z][a-z0-9_]{0,63}$') { throw '元数据核验对象名无效。' }
        $definition = @($Definitions | Where-Object Name -CEQ $target.LogicalName)
        if ($definition.Count -ne 1) { throw '元数据核验目标缺少唯一固定定义。' }
        $definition = $definition[0]
        $create = [string]$definition.CreateSql
        $optionsMatch = [regex]::Match($create, "(?is)\)\s+(?<options>ENGINE=InnoDB(?: ROW_FORMAT=DYNAMIC)? DEFAULT CHARSET=(?:utf8mb4|ascii)(?: COLLATE=[a-z0-9_]+)?(?: ROW_FORMAT=DYNAMIC)?(?: COMMENT='[^';\\\r\n]*')?);\s*\z")
        if (-not $optionsMatch.Success -or [regex]::Matches($optionsMatch.Groups['options'].Value, 'ROW_FORMAT=').Count -gt 1) { throw '元数据表选项不是固定目录支持格式。' }
        $body = [Collections.Generic.List[string]]::new()
        $columnNames = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
        foreach ($column in $definition.Columns) {
            $head = [regex]::Match($column.definition, '^`?(?<name>[a-z][a-z0-9_]*)`? (?<type>BIGINT|INT|SMALLINT|TINYINT|DECIMAL|DATE|DATETIME|JSON|BLOB|LONGBLOB|LONGTEXT|TEXT|BINARY|VARBINARY|VARCHAR|CHAR)\b')
            if (-not $head.Success -or $head.Groups['name'].Value -cne $column.name -or $head.Groups['type'].Value -cne $column.type -or
                -not $columnNames.Add($column.name) -or $column.definition -match '[;\\\r\n]|--|/\*|\*/|\b(?:FOREIGN|REFERENCES|CHECK)\b') {
                throw '元数据列定义无效或含有未登记语法。'
            }
            $body.Add($column.definition)
        }
        if ($columnNames.Count -eq 0) { throw '目录缺少列定义。' }
        foreach ($key in $definition.Keys) {
            $keyDefinition = ([string]$key).Trim().TrimEnd(',')
            if ($keyDefinition -cnotmatch $keyPattern) { throw '元数据键定义无效。' }
            $body.Add($keyDefinition)
        }
        $sequence++
        $referenceName = 'tmp_expected_' + $sequence.ToString('D4')
        if ($referenceName.Length -gt 64 -or -not $seen.Add($referenceName)) { throw '临时元数据参照表名冲突。' }
        $references.Add([pscustomobject][ordered]@{
            LogicalName = $target.LogicalName
            Target = $target.TargetName
            Reference = $referenceName
            TableCharset = [regex]::Match($optionsMatch.Groups['options'].Value, 'DEFAULT CHARSET=([a-z0-9]+)').Groups[1].Value
            TableCollation = [regex]::Match($optionsMatch.Groups['options'].Value, '\bCOLLATE=([a-z0-9_]+)').Groups[1].Value
            CreateSql = 'CREATE TEMPORARY TABLE `' + $referenceName + '` (' + ($body -join ',') + ') ' + $optionsMatch.Groups['options'].Value + ';'
        })
    }
    return @($references.ToArray())
}

function Assert-RebuildCatalogMetadata {
    param([Parameter(Mandatory = $true)][string]$Output, [Parameter(Mandatory = $true)]$References)
    $frames = @([regex]::Matches($Output, '(?ms)^CATALOG_METADATA_(?<kind>SOURCE|EXPECTED)_(?<name>[a-z][a-z0-9_]*)\r?\n(?<payload>.*?)^CATALOG_METADATA_END\r?$'))
    if ($frames.Count -ne 2 * $References.Count) { throw '结构元数据帧缺失或多余。' }
    $actual = @{}
    foreach ($frame in $frames) {
        $logical = $frame.Groups['name'].Value
        $reference = @($References | Where-Object LogicalName -CEQ $logical)
        if ($reference.Count -ne 1) { throw '结构元数据帧目标无效。' }
        $kind = $frame.Groups['kind'].Value
        $key = $kind + '_' + $logical
        if ($actual.ContainsKey($key)) { throw '结构元数据帧重复。' }
        $physical = if ($kind -ceq 'SOURCE') { $reference[0].Target } else { $reference[0].Reference }
        $createKind = if ($kind -ceq 'SOURCE') { 'CREATE TABLE' } else { 'CREATE TEMPORARY TABLE' }
        $header = $physical + "`t" + $createKind + ' `' + $physical + '`'
        $payload = $frame.Groups['payload'].Value
        if (-not $payload.StartsWith($header, [StringComparison]::Ordinal)) { throw '结构元数据帧表名或类型不一致。' }
        $ddl = $payload.Substring($header.Length).TrimEnd([char[]]"`r`n")
        $tableOptions = '\) ENGINE=InnoDB .*DEFAULT CHARSET=' + [regex]::Escape($reference[0].TableCharset)
        if ($reference[0].TableCollation) { $tableOptions += ' COLLATE=' + [regex]::Escape($reference[0].TableCollation) }
        if ($ddl -notmatch $tableOptions) { throw '表的引擎、字符集或排序规则与目录不一致。' }
        $actual[$key] = $ddl
    }
    foreach ($reference in $References) {
        $source = [regex]::Replace($actual['SOURCE_' + $reference.LogicalName], '(?im)(^\)[ \t]+ENGINE=InnoDB)[ \t]+AUTO_INCREMENT=\d+(?=[ \t]+DEFAULT CHARSET=)', '$1')
        $expected = [regex]::Replace($actual['EXPECTED_' + $reference.LogicalName], '(?im)(^\)[ \t]+ENGINE=InnoDB)[ \t]+AUTO_INCREMENT=\d+(?=[ \t]+DEFAULT CHARSET=)', '$1')
        if (-not [string]::Equals($source, $expected, [StringComparison]::Ordinal)) {
            throw ('表结构与目录定义不一致：' + $reference.LogicalName)
        }
    }
    return $References.Count
}

function Invoke-RebuildMetadataCheck {
    param([Parameter(Mandatory = $true)]$Definitions, [Parameter(Mandatory = $true)]$Targets)
    $references = @(Get-RebuildMetadataReferences -Definitions $Definitions -Targets $Targets)
    $batch = [Collections.Generic.List[string]]::new()
    $batch.Add("SET SESSION sql_mode='STRICT_ALL_TABLES,NO_ENGINE_SUBSTITUTION';")
    $batch.Add('SET SESSION sql_quote_show_create=1;')
    foreach ($reference in $references) {
        $batch.Add("SELECT 'CATALOG_METADATA_SOURCE_$($reference.LogicalName)';")
        $batch.Add('SHOW CREATE TABLE `' + $reference.Target + '`;')
        $batch.Add("SELECT 'CATALOG_METADATA_END';")
        $batch.Add($reference.CreateSql)
        $batch.Add("SELECT 'CATALOG_METADATA_EXPECTED_$($reference.LogicalName)';")
        $batch.Add('SHOW CREATE TABLE `' + $reference.Reference + '`;')
        $batch.Add("SELECT 'CATALOG_METADATA_END';")
        $batch.Add('DROP TEMPORARY TABLE `' + $reference.Reference + '`;')
    }
    $batch.Add('SELECT 1;')
    $output = @(Invoke-RebuildMysql -Kind Verify -Sql ($batch -join "`n")) -join "`n"
    return Assert-RebuildCatalogMetadata -Output $output -References $references
}

function Test-RebuildTenantDirectoryRows {
    param([Parameter(Mandatory = $true)][string[]]$Rows, [Parameter(Mandatory = $true)][string[]]$TenantCodes)
    if ($Rows.Count -ne $TenantCodes.Count) { return $false }
    foreach ($code in $TenantCodes) {
        if (@($Rows | Where-Object { $_ -ceq ($code + '|enabled') }).Count -ne 1) { return $false }
    }
    return $true
}

function Get-RebuildInitializationDirectCheck {
    param([Parameter(Mandatory = $true)]$Payload, [Parameter(Mandatory = $false)]$InitializationReceipt, [Parameter(Mandatory = $true)][string]$PlanSha256)
    $checks = [Collections.Generic.List[object]]::new()
    $missing = [Collections.Generic.List[string]]::new()
    $contractProperty = Get-RebuildObjectProperty -Object $Payload -Name 'InitializationContract'
    $snapshotProperty = Get-RebuildObjectProperty -Object $Payload -Name 'InitializationContractSnapshot'
    if ($null -eq $contractProperty -or $null -eq $snapshotProperty -or -not $snapshotProperty.Value.Present -or $null -eq $contractProperty.Value) {
        return [pscustomobject][ordered]@{
            TenantDirectoryVerified = $false
            Checks = @([pscustomobject]@{ Name='初始化事实合同'; Status='MissingContract'; Fields=@('InitializationContract') })
            MissingFacts = @('初始化事实合同 [MissingContract]')
            OverallPassed = $false
        }
    }
    if ($null -eq $InitializationReceipt) {
        return [pscustomobject][ordered]@{
            TenantDirectoryVerified = $false
            Checks = @([pscustomobject]@{ Name='初始化执行收据'; Status='MissingContract'; Fields=@('InitializationReceipt') })
            MissingFacts = @('初始化执行收据 [MissingContract]')
            OverallPassed = $false
        }
    }
    $contract = $contractProperty.Value
    $snapshot = $snapshotProperty.Value
    try {
        Assert-RebuildInitializationContractEnvelope -Contract $contract -Manifest $Payload.Manifest | Out-Null
        if ($snapshot.Path -cne $script:RebuildInitializationContractDefault -or $snapshot.Sha256 -cnotmatch '^[0-9A-F]{64}$' -or $snapshot.SourceSha256 -cnotmatch '^[0-9A-F]{64}$') { throw 'snapshot' }
        $expectedModes = @($contract.tenantModes | Sort-Object tenantCode | ForEach-Object { $_.tenantCode + ':' + $_.initializationMode })
        if (($expectedModes -join "`n") -cne (@($snapshot.ModeCoverage) -join "`n")) { throw 'modes' }
    } catch {
        return [pscustomobject][ordered]@{
            TenantDirectoryVerified = $false
            Checks = @([pscustomobject]@{ Name='初始化事实合同'; Status='MissingContract'; Fields=@('SchemaOrCoverage') })
            MissingFacts = @('初始化事实合同 [MissingContract]')
            OverallPassed = $false
        }
    }
    if ($InitializationReceipt.planSha256 -cne $PlanSha256 -or $InitializationReceipt.contractSha256 -cne $snapshot.Sha256) {
        return [pscustomobject][ordered]@{
            TenantDirectoryVerified = $false
            Checks = @([pscustomobject]@{ Name='初始化执行收据'; Status='Mismatch'; Fields=@('PlanOrContractSha256') })
            MissingFacts = @('初始化执行收据 [Mismatch]')
            OverallPassed = $false
        }
    }
    $script:RebuildUsedStableIdRefs = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    $script:RebuildUsedOperationRefs = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    try { $resolvedContract = Resolve-RebuildInitializationReceiptValues -Value $contract -Receipt $InitializationReceipt }
    catch {
        return [pscustomobject][ordered]@{
            TenantDirectoryVerified = $false
            Checks = @([pscustomobject]@{ Name='初始化稳定ID'; Status='MissingContract'; Fields=@('StableIdReference') })
            MissingFacts = @('初始化稳定ID [MissingContract]')
            OverallPassed = $false
        }
    }
    try { $null = Register-RebuildPlatformBootstrapGeneratedAtOperation -Contract $contract -Receipt $InitializationReceipt }
    catch {
        return [pscustomobject][ordered]@{
            TenantDirectoryVerified = $false
            Checks = @([pscustomobject]@{ Name='初始化操作ID'; Status='MissingContract'; Fields=@('PlatformBootstrapOperationReference') })
            MissingFacts = @('初始化操作ID [MissingContract]')
            OverallPassed = $false
        }
    }
    $receiptRefs = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($item in $InitializationReceipt.stableIds) { [void]$receiptRefs.Add([string]$item.tenantCode + '|' + [string]$item.ref) }
    if ($receiptRefs.Count -ne $script:RebuildUsedStableIdRefs.Count -or @($receiptRefs | Where-Object { -not $script:RebuildUsedStableIdRefs.Contains($_) }).Count -gt 0) {
        return [pscustomobject][ordered]@{
            TenantDirectoryVerified = $false
            Checks = @([pscustomobject]@{ Name='初始化稳定ID'; Status='Mismatch'; Fields=@('UnusedOrUnboundStableId') })
            MissingFacts = @('初始化稳定ID [Mismatch]')
            OverallPassed = $false
        }
    }
    $receiptOperationRefs = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    foreach ($item in $InitializationReceipt.operationIds) { [void]$receiptOperationRefs.Add([string]$item.tenantCode + '|' + [string]$item.ref) }
    if ($receiptOperationRefs.Count -ne $script:RebuildUsedOperationRefs.Count -or @($receiptOperationRefs | Where-Object { -not $script:RebuildUsedOperationRefs.Contains($_) }).Count -gt 0) {
        return [pscustomobject][ordered]@{
            TenantDirectoryVerified = $false
            Checks = @([pscustomobject]@{ Name='初始化操作ID'; Status='Mismatch'; Fields=@('UnusedOrUnboundOperationId') })
            MissingFacts = @('初始化操作ID [Mismatch]')
            OverallPassed = $false
        }
    }
    $reportCurrentSnapshots = [Collections.Generic.Dictionary[string, object]]::new([StringComparer]::Ordinal)
    foreach ($plan in Get-RebuildInitializationTablePlans) {
        try {
            if ($plan.Scope -eq 'contract') {
                $work = @([pscustomobject]@{ Tenant=$null; SourceTenant=$null; Rows=(Get-RebuildInitializationResolvedRows -Plan $plan -Contract $contract -Tenant $contract -Receipt $InitializationReceipt) })
            } else {
                $work = @($resolvedContract.tenants | ForEach-Object {
                    $resolvedTenant = $_
                    $sourceTenant = @($contract.tenants | Where-Object { $_.tenantCode -ceq $resolvedTenant.tenantCode })
                    if ($sourceTenant.Count -ne 1) { throw '冻结初始化合同企业缺少唯一源事实。' }
                    [pscustomobject]@{ Tenant=$resolvedTenant; SourceTenant=$sourceTenant[0]; Rows=(Get-RebuildInitializationResolvedRows -Plan $plan -Contract $contract -Tenant $sourceTenant[0] -Receipt $InitializationReceipt) }
                })
            }
        } catch {
            $checks.Add([pscustomobject]@{ Name=$plan.Table; Status='MissingContract'; Fields=@('ExpectedRows') })
            $missing.Add($plan.Table + ' [MissingContract]')
            continue
        }
        foreach ($item in $work) {
            $tenant = $item.Tenant
            $label = if ($null -eq $tenant) { $plan.Table } else { $plan.Table + ':' + $tenant.tenantCode }
            try {
                $table = Get-RebuildInitializationPhysicalTable -Plan $plan -Tenant $tenant
                $sql = New-RebuildInitializationSelect -Plan $plan -PhysicalTable $table -ExpectedRows @($item.Rows)
            } catch {
                $checks.Add([pscustomobject]@{ Name=$label; Status='MissingContract'; Fields=@('ExpectedKeys') })
                $missing.Add($label + ' [MissingContract]')
                continue
            }
            try {
                $actualRows = [Collections.Generic.List[object]]::new()
                foreach ($raw in @(Invoke-RebuildMysql -Kind Read -Sql $sql)) {
                    $actualRows.Add((ConvertFrom-RebuildJsonPreservingTimestamps -Text ([string]$raw)))
                }
            } catch {
                $checks.Add([pscustomobject]@{ Name=$label; Status='QueryFailed'; Fields=@('FixedRead') })
                $missing.Add($label + ' [QueryFailed]')
                continue
            }
            if ($plan.Table -ceq 'report_template') {
                $expectedCurrentRows = @($item.Rows)
                $currentMarkerRows = @($expectedCurrentRows | Where-Object {
                    $value = $_.originalUpdatedAtIso
                    $null -ne $value -and $value -isnot [string] -and $value -isnot [ValueType] -and $value -isnot [Array]
                })
                if ($currentMarkerRows.Count -gt 0) {
                    $reportCurrentSnapshots[[string]$tenant.tenantCode] = [pscustomobject]@{
                        Plan=$plan; SourceTenant=$item.SourceTenant; ExpectedRows=$expectedCurrentRows; ActualRows=$actualRows.ToArray()
                    }
                    continue
                }
            }
            if ($plan.Table -ceq 'report_template_version') {
                $expectedVersionRows = @($item.Rows)
                $versionMarkerRows = @($expectedVersionRows | Where-Object {
                    $value = $_.originalPublishedAtIso
                    $null -ne $value -and $value -isnot [string] -and $value -isnot [ValueType] -and $value -isnot [Array]
                })
                if ($versionMarkerRows.Count -gt 0) {
                    $currentLabel = 'report_template:' + [string]$tenant.tenantCode
                    try {
                        $tenantCode = [string]$tenant.tenantCode
                        if (-not $reportCurrentSnapshots.ContainsKey($tenantCode)) { throw '报表当前模板固定查询结果缺失。' }
                        $currentSnapshot = $reportCurrentSnapshots[$tenantCode]
                        $expectedCurrentRows = @($currentSnapshot.ExpectedRows)
                        $actualCurrentRows = @($currentSnapshot.ActualRows)
                        $actualVersionRows = $actualRows.ToArray()
                        $resolvedReportRows = Invoke-RebuildReportGeneratedProbe -ProjectRoot $script:RebuildRoot -SourceTenant $item.SourceTenant -Receipt $InitializationReceipt `
                            -ExpectedCurrentRows $expectedCurrentRows -ActualCurrentRows $actualCurrentRows `
                            -ExpectedVersionRows $expectedVersionRows -ActualVersionRows $actualVersionRows
                        $currentDifferences = @(Compare-RebuildInitializationRows -Plan $currentSnapshot.Plan `
                            -ExpectedRows @($resolvedReportRows.CurrentRows) -ActualRows $actualCurrentRows `
                            -Receipt $InitializationReceipt -SourceTenant $currentSnapshot.SourceTenant)
                        $currentStatus = if ($currentDifferences.Count -eq 0) { 'Passed' } else { 'Mismatch' }
                        $checks.Add([pscustomobject]@{ Name=$currentLabel; Status=$currentStatus; Fields=$currentDifferences })
                        if ($currentStatus -cne 'Passed') { $missing.Add($currentLabel + ' [' + $currentStatus + ']') }

                        $versionDifferences = @(Compare-RebuildInitializationRows -Plan $plan `
                            -ExpectedRows @($resolvedReportRows.VersionRows) -ActualRows $actualVersionRows `
                            -Receipt $InitializationReceipt -SourceTenant $item.SourceTenant)
                        $versionStatus = if ($versionDifferences.Count -eq 0) { 'Passed' } else { 'Mismatch' }
                        $checks.Add([pscustomobject]@{ Name=$label; Status=$versionStatus; Fields=$versionDifferences })
                        if ($versionStatus -cne 'Passed') { $missing.Add($label + ' [' + $versionStatus + ']') }
                    } catch {
                        if (@($checks | Where-Object { $_.Name -ceq $currentLabel }).Count -eq 0) {
                            $checks.Add([pscustomobject]@{ Name=$currentLabel; Status='MissingContract'; Fields=@('GeneratedFields') })
                            $missing.Add($currentLabel + ' [MissingContract]')
                        }
                        $checks.Add([pscustomobject]@{ Name=$label; Status='MissingContract'; Fields=@('GeneratedFields') })
                        $missing.Add($label + ' [MissingContract]')
                    }
                    continue
                }
            }
            try {
                $expectedRows = @($item.Rows)
                if ($plan.Table -ceq 'platform_identity_user') {
                    $expectedRows = Resolve-RebuildPlatformBootstrapGeneratedAtRows -ExpectedRows $expectedRows -ActualRows $actualRows.ToArray() -Receipt $InitializationReceipt
                }
                $differences = @(Compare-RebuildInitializationRows -Plan $plan -ExpectedRows $expectedRows -ActualRows $actualRows.ToArray() -Receipt $InitializationReceipt -SourceTenant $item.SourceTenant)
            }
            catch {
                $diagnostic = [regex]::Match($_.Exception.Message, '^(ExpectedKeyFieldMissing|ExpectedKeyValueInvalid|ActualKeyFieldMissing|ActualKeyValueInvalid|ExpectedFieldValueInvalid|ActualFieldValueInvalid):([A-Za-z0-9_]+)(?::([A-Za-z0-9_]+):([0-9]+):([A-Za-z0-9_.\[\]]+))?$')
                $checks.Add([pscustomobject]@{ Name=$label; Status='MissingContract'; Fields=@('FieldShapeOrType'); DiagnosticExceptionType=$_.Exception.GetType().FullName; DiagnosticLine=$_.InvocationInfo.ScriptLineNumber; DiagnosticPhase=$(if ($diagnostic.Success) { $diagnostic.Groups[1].Value }); DiagnosticField=$(if ($diagnostic.Success) { $diagnostic.Groups[2].Value }); DiagnosticCauseType=$(if ($diagnostic.Success -and $diagnostic.Groups[3].Success) { $diagnostic.Groups[3].Value }); DiagnosticSourceLine=$(if ($diagnostic.Success -and $diagnostic.Groups[4].Success) { [int]$diagnostic.Groups[4].Value }); DiagnosticValueType=$(if ($diagnostic.Success -and $diagnostic.Groups[5].Success) { $diagnostic.Groups[5].Value }) })
                $missing.Add($label + ' [MissingContract]')
                continue
            }
            $status = if ($differences.Count -eq 0) { 'Passed' } else { 'Mismatch' }
            $checks.Add([pscustomobject]@{ Name=$label; Status=$status; Fields=$differences })
            if ($status -cne 'Passed') { $missing.Add($label + ' [' + $status + ']') }
        }
    }
    $relationshipIssues = @(Test-RebuildInitializationContractRelationships -Contract $resolvedContract)
    $relationshipStatus = if ($relationshipIssues.Count -eq 0) { 'Passed' } else { 'Mismatch' }
    $checks.Add([pscustomobject]@{ Name='InitializationRelationships'; Status=$relationshipStatus; Fields=$relationshipIssues })
    if ($relationshipStatus -cne 'Passed') { $missing.Add('初始化固定关系 [Mismatch]') }
    $directoryCheck = @($checks | Where-Object { $_.Name -like 'tenant:*' })
    $directoryVerified = $directoryCheck.Count -eq @($Payload.Manifest.Tenants).Count -and
        @($directoryCheck | Where-Object { $_.Status -cne 'Passed' }).Count -eq 0
    return [pscustomobject][ordered]@{
        TenantDirectoryVerified = $directoryVerified
        Checks = @($checks.ToArray())
        MissingFacts = @($missing.ToArray())
        OverallPassed = (@($checks | Where-Object { $_.Status -cne 'Passed' }).Count -eq 0)
    }
}

function Invoke-RebuildVerify {
    param([string]$ProjectRoot, [string]$InputPlanPath, [string]$InputReceiptPath, [string]$InputInitializationReceiptPath = '')
    Assert-RebuildProjectRoot -ProjectRoot $ProjectRoot
    $package = Read-RebuildPlanPackage -Path $InputPlanPath -ProjectRoot $ProjectRoot
    $payload = $package.Payload
    Assert-RebuildFrozenObjectPlan -Payload $payload
    $receipt = Read-RebuildApplyReceipt -Path $InputReceiptPath -ProjectRoot $ProjectRoot
    if ($receipt.PlanSha256 -cne $package.PlanSha256) { throw '公共DDL收据与冻结执行包不匹配。' }
    $initializationReceipt = $null
    if ($InputInitializationReceiptPath) {
        $tenantCodes = @($payload.Manifest.Tenants | ForEach-Object { $_.tenantCode })
        $initializationReceipt = Read-RebuildInitializationReceipt -Path $InputInitializationReceiptPath -ProjectRoot $ProjectRoot -TenantCodes $tenantCodes
    }
    $current = Assert-RebuildCurrentInputsMatch -Payload $payload -ProjectRoot $ProjectRoot
    $identity = Get-RebuildDatabaseIdentity
    if ($identity.Database -cne $payload.DatabaseIdentity.Database -or $identity.ServerVersion -cne $payload.DatabaseIdentity.ServerVersion) { throw 'Verify目标不是冻结的finance_test身份。' }
    $actualObjects = @(Get-RebuildDatabaseObjects)
    $expectedSet = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($name in @($payload.Objects.Keep) + @($payload.Objects.Create)) { [void]$expectedSet.Add($name) }
    $actualSet = [Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach ($name in $actualObjects) { [void]$actualSet.Add($name) }
    $missingObjects = @($expectedSet | Where-Object { -not $actualSet.Contains($_) })
    $unexpectedObjects = @($actualSet | Where-Object { -not $expectedSet.Contains($_) })
    if ($missingObjects.Count -or $unexpectedObjects.Count) {
        throw ('Verify对象清单不一致；缺少=' + ($missingObjects -join ',') + '；多出=' + ($unexpectedObjects -join ','))
    }
    $keepSchemaSha = Get-RebuildDatabaseSchemaSha256 -TableNames @($payload.Objects.Keep)
    if ($keepSchemaSha -cne $payload.Objects.KeepSchemaSha256) { throw '明确保留对象的结构发生变化。' }
    $publicTargets = @($current.Catalog.Definitions | Where-Object Ownership -CEQ 'public' | ForEach-Object { [pscustomobject]@{ LogicalName=$_.Name; TargetName=$_.Name } })
    $publicChecked = Invoke-RebuildMetadataCheck -Definitions $current.Catalog.Definitions -Targets $publicTargets
    $enterpriseDefinitions = @($current.Catalog.Definitions | Where-Object Ownership -CEQ 'enterprise')
    $enterpriseChecked = 0
    foreach ($tenant in $current.Manifest.Tenants) {
        $prefix = $tenant.tenantCode.ToLowerInvariant()
        $targets = @($enterpriseDefinitions | ForEach-Object { [pscustomobject]@{ LogicalName=$_.Name; TargetName=($prefix + '_' + $_.Name) } })
        $enterpriseChecked += Invoke-RebuildMetadataCheck -Definitions $current.Catalog.Definitions -Targets $targets
    }
    $direct = Get-RebuildInitializationDirectCheck -Payload $payload -InitializationReceipt $initializationReceipt -PlanSha256 $package.PlanSha256
    $missingFacts = @($direct.MissingFacts)
    if (-not $direct.TenantDirectoryVerified) { $missingFacts = @('企业目录未包含冻结输入中的全部已启用企业') + $missingFacts }
    if ($missingFacts.Count -gt 0) {
        return [pscustomobject][ordered]@{
            Status = 'VERIFY_INCOMPLETE'
            PlanSha256 = $package.PlanSha256
            ObjectCount = $actualObjects.Count
            PublicTableSchemasVerified = $publicChecked
            EnterpriseTableSchemasVerified = $enterpriseChecked
            VerificationScope = 'SchemaAndInitialization'
            InitializationChecks = @($direct.Checks)
            MissingFacts = $missingFacts
            OverallPassed = $false
        }
    }
    return [pscustomobject][ordered]@{
        Status = 'VERIFY_PASSED'
        PlanSha256 = $package.PlanSha256
        ObjectCount = $actualObjects.Count
        PublicTableSchemasVerified = $publicChecked
        EnterpriseTableSchemasVerified = $enterpriseChecked
        VerificationScope = 'SchemaAndInitialization'
        InitializationChecks = @($direct.Checks)
        MissingFacts = @()
        OverallPassed = $true
    }
}

function Invoke-RebuildEntry {
    if ($Mode -cnotin @('Plan', 'Apply', 'Verify')) { throw '必须显式指定Mode Plan、Apply或Verify。' }
    Assert-RebuildProjectRoot -ProjectRoot $script:RebuildRoot
    if ($Mode -ceq 'Plan') {
        if (-not $OutputPath) { $OutputPath = Join-Path $script:RebuildRoot ('docs-dev/tmp/tenant-table-rebuild-plan-' + [Guid]::NewGuid().ToString('N') + '.json') }
        $result = Invoke-RebuildPlan -ProjectRoot $script:RebuildRoot -PackagePath $OutputPath
    } elseif ($Mode -ceq 'Apply') {
        if (-not $PlanPath -or -not $ConfirmedPlanSha256 -or -not $BackupReceiptPath) { throw 'Apply需要PlanPath、精确ConfirmedPlanSha256及私有BackupReceiptPath。' }
        if (-not $OutputPath) { $OutputPath = Join-Path $script:RebuildRoot ('docs-dev/tmp/tenant-table-rebuild-apply-receipt-' + [Guid]::NewGuid().ToString('N') + '.json') }
        $result = Invoke-RebuildApply -ProjectRoot $script:RebuildRoot -InputPlanPath $PlanPath -ReceiptOutputPath $OutputPath -ConfirmedDigest $ConfirmedPlanSha256 -BackupReceipt $BackupReceiptPath -QuietWindowConfirmed:$ConfirmedQuietWindow.IsPresent -AllowIdleEmptyEventScheduler:$AllowIdleEmptyEventScheduler.IsPresent
    } else {
        if (-not $PlanPath -or -not $ApplyReceiptPath) { throw 'Verify需要PlanPath和ApplyReceiptPath。' }
        $result = Invoke-RebuildVerify -ProjectRoot $script:RebuildRoot -InputPlanPath $PlanPath -InputReceiptPath $ApplyReceiptPath -InputInitializationReceiptPath $InitializationReceiptPath
    }
    $json = ConvertTo-Json -InputObject $result -Depth 12 -Compress
    Write-Output $json
    if ($Mode -ceq 'Verify' -and -not $result.OverallPassed) { throw '结构核验完成，但初始化事实合同不完整；Verify未通过。' }
}

if (-not $script:RebuildDotSourced) { Invoke-RebuildEntry }
