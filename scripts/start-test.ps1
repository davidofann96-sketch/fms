param(
    [string]$SourceVersion,
    [string]$BuildReceiptPath,
    [string]$BuildReceiptSha256,
    [string]$FrontendReceiptPath,
    [string]$FrontendReceiptSha256,
    [switch]$WecomSimulation,
    [string]$WecomSimulationInputPath,
    [string]$WecomSimulationInputSha256,
    [switch]$PackageBackend,
    [switch]$BootstrapSystemAdmin,
    [switch]$TemporaryLegacyLocalTestCredential,
    [string]$CrossAuthorizationExpirationDate = "",
    [switch]$UseApprovedTestJwtSigningKey,
    [switch]$InitializePlatformAdministrator,
    [Security.SecureString]$PlatformInitialPassword
)

if (Test-Path Env:FMS_JWT_SECRET) {
    throw '调用者已存在 FMS_JWT_SECRET，拒绝读取或复用。'
}

$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $PSScriptRoot
$ServerDir = Join-Path $Root "fms-server"
$WebDir = Join-Path $Root "fms-web"
$RuntimeDir = Join-Path $Root "docs-dev/runtime"
$TestRuntimeDir = Join-Path $RuntimeDir "test"
$TestBuildDir = Join-Path $TestRuntimeDir "build"
$LogDir = Join-Path $TestRuntimeDir "logs"
$UploadDir = Join-Path $TestRuntimeDir "uploads"

$Java = "F:\deve_env\java21\bin\java.exe"
$Node = "F:\deve_env\nodejs\node.exe"
$ToolDirectory = "F:\deve_env"
$Maven = "F:\deve_env\apache-maven-3.9.9\bin\mvn.cmd"
$MysqlServer = "F:\deve_env\phpstudy_pro\Extensions\MySQL8.0.12\bin\mysqld.exe"
$MysqlIni = "F:\deve_env\phpstudy_pro\Extensions\MySQL8.0.12\my.ini"
$MysqlClient = "F:\deve_env\phpstudy_pro\Extensions\MySQL8.0.12\bin\mysql.exe"
$ViteCli = Join-Path $WebDir "node_modules/vite/bin/vite.js"
. (Join-Path $PSScriptRoot "test-db-credential-store.ps1")
. (Join-Path $PSScriptRoot "external-signing-master-key-store.ps1")
. (Join-Path $PSScriptRoot "test-jwt-signing-key-store.ps1")

function Assert-TestRuntimePath {
    param([string]$Path, [string]$Parent)
    $full = [IO.Path]::GetFullPath($Path)
    $prefix = [IO.Path]::GetFullPath($Parent).TrimEnd('\') + '\'
    if (-not $full.StartsWith($prefix, [StringComparison]::OrdinalIgnoreCase) -or $full -match '["%!&^<>|\r\n]') { throw 'Test runtime path is outside its bound input.' }
    $ancestor = $full
    while ($ancestor) {
        if ((Test-Path -LiteralPath $ancestor) -and ((Get-Item -LiteralPath $ancestor -Force).Attributes -band [IO.FileAttributes]::ReparsePoint)) { throw 'Test runtime input crosses a reparse point.' }
        $ancestor = [IO.Path]::GetDirectoryName($ancestor)
    }
    return $full
}

function Resolve-TestFilesPrivateRoot {
    param([string]$Value, [string]$UploadDirectory)
    if ([string]::IsNullOrWhiteSpace($Value)) { return }
    if ($Value -cnotmatch '^[A-Za-z]:[\\/][^:"<>|?*%!&^\x00-\x1f]+\z') { throw 'Test private file root must be an absolute local path.' }

    $path = $Value.Replace('/','\').TrimEnd('\')
    try { $full = [IO.Path]::GetFullPath($path) } catch { throw 'Test private file root is invalid.' }
    $allowedRoot = [IO.Path]::GetFullPath((Join-Path $UploadDirectory 'private-files'))
    if (-not $full.Equals($path,[StringComparison]::Ordinal) -or
        (-not $full.Equals($allowedRoot,[StringComparison]::Ordinal) -and
            -not $full.StartsWith(($allowedRoot+'\'),[StringComparison]::Ordinal))) {
        throw 'Test private file root must be within the fixed private uploads directory.'
    }

    $ancestor = [IO.Path]::GetPathRoot($full)
    $segments = $full.Substring($ancestor.Length).Split('\')
    if (@($segments | Where-Object { $_ -match '[ .]$|^(?:CON(?:IN\$|OUT\$)?|PRN|AUX|NUL|(?:COM|LPT)[1-9\u00b9\u00b2\u00b3]) *(?:\.|$)' }).Count) {
        throw 'Test private file root is invalid.'
    }
    foreach ($segment in $segments) {
        $ancestor = [IO.Path]::Combine($ancestor,$segment)
        try { $attributes = [IO.File]::GetAttributes($ancestor) } catch {
            if ($_.Exception.GetBaseException() -is [IO.FileNotFoundException]) { break }
            throw 'Test private file root could not be verified.'
        }
        if (($attributes -band [IO.FileAttributes]::Directory) -eq 0 -or
            ($attributes -band ([IO.FileAttributes]::ReparsePoint -bor [IO.FileAttributes]::Device)) -ne 0) {
            throw 'Test private file root must use ordinary directories.'
        }
    }
    return $full
}

function Assert-TestRuntimeDigest {
    param([string]$Path, [string]$Sha256)
    $null = Assert-TestRuntimePath $Path ([IO.Path]::GetPathRoot([IO.Path]::GetFullPath($Path)))
    if ($Sha256 -cnotmatch '^[A-Fa-f0-9]{64}$' -or -not (Test-Path -LiteralPath $Path -PathType Leaf) -or (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash -ine $Sha256) { throw 'Explicit test runtime input is missing or changed.' }
}

function Read-TestRuntimeReceipt {
    param([string]$Path, [string]$Sha256, [string]$ProjectRoot)
    $full = Assert-TestRuntimePath $Path (Join-Path $ProjectRoot 'tests/tmp')
    return Read-TestRuntimeBoundJson $full $Sha256
}

function Read-TestRuntimeBoundJson {
    param([string]$Path, [string]$Sha256)
    if ($Sha256 -cnotmatch '^[A-Fa-f0-9]{64}$') { throw 'Explicit JSON input digest is required.' }
    $full = Assert-TestRuntimePath $Path ([IO.Path]::GetPathRoot([IO.Path]::GetFullPath($Path)))
    $stream=[IO.File]::Open($full,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read)
    $sha=[Security.Cryptography.SHA256]::Create()
    try {
        if($stream.Length -gt 16777216) { throw 'Runtime JSON input is too large.' }
        $actual=[BitConverter]::ToString($sha.ComputeHash($stream)).Replace('-','')
        if($actual -ine $Sha256) { throw 'Runtime JSON digest does not match.' }
        $stream.Position=0
        $reader=[IO.StreamReader]::new($stream,[Text.UTF8Encoding]::new($false,$true),$true,4096,$true)
        try { return ($reader.ReadToEnd() | ConvertFrom-Json) } finally { $reader.Dispose() }
    } finally { $sha.Dispose(); $stream.Dispose() }
}

function Get-TestRuntimeSafetyProperties {
    return @{
        'spring.flyway.enabled'='false'; 'spring.sql.init.mode'='never'
        'fms.schema.auto-initialize'='false'; 'fms.scheduling.enabled'='false'
        'fms.demo.enabled'='false'; 'fms.test.bootstrap.enabled'='false'
        'fms.external.attachment.delete-task-enabled'='false'; 'fms.test.cross-authorization-expiration-date'=''
    }
}

function Resolve-TestRuntimeNode {
    param([string]$NodePath,[string]$Sha256)
    $full=[IO.Path]::GetFullPath($NodePath)
    $directory=Get-Item -LiteralPath ([IO.Path]::GetDirectoryName($full)) -Force
    if($directory.Attributes -band [IO.FileAttributes]::ReparsePoint) {
        $approved=[IO.Path]::GetFullPath((Join-Path $ToolDirectory 'nodejs/node.exe'))
        $targets=@($directory.Target)
        if($full -ine $approved -or $targets.Count -ne 1 -or [string]$targets[0] -cnotmatch '^[A-Za-z]:[\\/][^:"<>|?*%!&^\x00\r\n]*$') { throw 'Only the fixed installed Node alias can be resolved.' }
        $full=Join-Path ([IO.Path]::GetFullPath([string]$targets[0])) 'node.exe'
    }
    $full=Assert-TestRuntimePath $full $ToolDirectory
    Assert-TestRuntimeDigest $full $Sha256
    return $full
}

function Assert-TestRuntimeProfile {
    param([string]$JarPath, [string]$ProfileSha256)
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [IO.Compression.ZipFile]::OpenRead($JarPath)
    try {
        if (@($zip.Entries | Where-Object { $_.FullName -ceq 'BOOT-INF/classes/com/fms/FmsServerApplication.class' }).Count -ne 1 -or
            @($zip.Entries | Where-Object { $_.FullName -match '(^|/)application[^/]*\.(yml|yaml)$' }).Count) { throw 'Backend package contains unsupported configuration or no application entry.' }
        $entries = @($zip.Entries | Where-Object { $_.FullName -ceq 'BOOT-INF/classes/application-test.properties' })
        if ($entries.Count -ne 1 -or $entries[0].Length -gt 65536) { throw 'Clean test profile is missing or ambiguous.' }
        $stream = $entries[0].Open(); $memory = [IO.MemoryStream]::new()
        try { $stream.CopyTo($memory); $bytes = $memory.ToArray() } finally { $stream.Dispose(); $memory.Dispose() }
        $sha = [Security.Cryptography.SHA256]::Create()
        try { $digest = [BitConverter]::ToString($sha.ComputeHash($bytes)).Replace('-','') } finally { $sha.Dispose() }
        if ($digest -ine $ProfileSha256) { throw 'Packaged test profile differs from frozen source.' }
        $properties = @{}
        foreach ($line in ([Text.UTF8Encoding]::new($false,$true).GetString($bytes) -split '\r?\n')) {
            if ([string]::IsNullOrWhiteSpace($line) -or $line.TrimStart().StartsWith('#')) { continue }
            if ($line -cnotmatch '^([a-z][a-z0-9.-]*)=(.*)$' -or $properties.ContainsKey($Matches[1])) { throw 'Test properties must be unique and explicit.' }
            $properties[$Matches[1]]=$Matches[2]
        }
        $required = Get-TestRuntimeSafetyProperties
        foreach ($key in @('spring.datasource')) {
            $required[$key+'.url']='${FMS_TEST_DB_URL}'; $required[$key+'.username']='${FMS_TEST_DB_USERNAME}'; $required[$key+'.password']='${FMS_TEST_DB_PASSWORD}'
        }
        foreach ($name in @('url','username','password')) { $required['fms.audit.archive-datasource.'+$name]='${spring.datasource.'+$name+'}' }
        $required['fms.jwt.secret']='${FMS_JWT_SECRET}'
        $required['server.address']='127.0.0.1'; $required['server.port']='18080'
        $required['fms.storage.upload-dir']='${FMS_TEST_UPLOAD_DIR}'
        $required['fms.external.attachment-root']='${FMS_TEST_UPLOAD_DIR}/external'
        $required['logging.file.name']='${FMS_TEST_LOG_FILE}'
        if($properties.Count -ne $required.Count) { throw 'Unapproved test properties cannot extend the fixed runtime profile.' }
        foreach ($key in $required.Keys) { if (-not $properties.ContainsKey($key) -or $properties[$key] -cne $required[$key]) { throw 'Test profile safety field is missing or unsafe.' } }
    } finally { $zip.Dispose() }
}

function Read-TestRuntimePreview {
    param([string]$Path, [string]$Sha256)
    Assert-TestRuntimeDigest $Path $Sha256
    $raw = Get-Content -LiteralPath $Path -Raw -Encoding UTF8
    if ($raw -cnotmatch '(?s)^\s*export\s+default\s+(\{.*\})\s*;?\s*$') { throw 'Preview configuration must be a pure JSON object.' }
    $preview = $Matches[1] | ConvertFrom-Json
    if ($preview.envDir -isnot [bool] -or $preview.envDir -or $preview.publicDir -isnot [bool] -or $preview.publicDir -or
        $preview.preview.host -cne '127.0.0.1' -or $preview.preview.port -ne 15173 -or $preview.preview.strictPort -isnot [bool] -or -not $preview.preview.strictPort -or
        $preview.preview.proxy.'/api'.target -cne 'http://127.0.0.1:18080' -or
        @($preview.PSObject.Properties).Count -ne 4 -or @($preview.PSObject.Properties | Where-Object { $_.Name -cnotin @('root','envDir','publicDir','preview') }).Count -or
        @($preview.preview.PSObject.Properties).Count -ne 4 -or @($preview.preview.PSObject.Properties | Where-Object { $_.Name -cnotin @('host','port','strictPort','proxy') }).Count -or
        @($preview.preview.proxy.PSObject.Properties).Count -ne 1) { throw 'Preview configuration does not preserve the fixed test boundary.' }
    return $preview
}

function Resolve-TestRuntimeInputs {
    param([string]$ProjectRoot, [string]$Version, [string]$BackendReceipt, [string]$BackendSha256, [string]$WebReceipt, [string]$WebSha256)
    if ($Version -cnotmatch '^SRC-[0-9]{8}-[0-9]{3}$' -or -not $BackendReceipt -or -not $WebReceipt) { throw 'Explicit frozen source and backend/frontend receipts are required.' }
    $backend = Read-TestRuntimeReceipt $BackendReceipt $BackendSha256 $ProjectRoot
    $web = Read-TestRuntimeReceipt $WebReceipt $WebSha256 $ProjectRoot
    $versionDir = Join-Path $ProjectRoot ('.local-versions/01-17/versions/' + $Version)
    $manifestPath = Assert-TestRuntimePath (Join-Path $versionDir 'source-manifest.json') (Join-Path $ProjectRoot '.local-versions/01-17/versions')
    $manifest = Read-TestRuntimeBoundJson $manifestPath $backend.source.manifestSha256
    foreach ($receipt in @($backend,$web)) {
        if ($receipt.source.sourceVersion -cne $Version -or $receipt.source.manifestSha256 -ine $backend.source.manifestSha256 -or $receipt.source.archiveSha256 -ine $backend.source.archiveSha256) { throw 'Runtime receipts must bind the same frozen source.' }
    }
    if ($manifest.sourceVersion -cne $Version -or $web.environmentFilesRead -isnot [bool] -or $web.environmentFilesRead -or $web.workspaceProductionFallback -isnot [bool] -or $web.workspaceProductionFallback) { throw 'Frontend source or environment boundary is unverified.' }
    $protected = Get-Content -LiteralPath (Join-Path $ProjectRoot 'docs-dev/test-evidence/01-17-batch01-20261102/DOC-01-current-adoption-candidate.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    $excluded = @($protected.excludedProtected | ForEach-Object { $_.path.Replace('\','/') })
    if ($excluded.Count -ne 35) { throw 'Protected source boundary is incomplete.' }
    foreach ($entry in $manifest.files) {
        if ($entry.path -in $excluded -or $entry.path -match '(^|/)\.env($|\.)|(^|/)maven-settings\.xml$') { throw 'Frozen source contains a protected runtime input.' }
    }
    Assert-TestRuntimeDigest (Join-Path $versionDir 'source.zip') $backend.source.archiveSha256
    $archiveTool = Join-Path $ProjectRoot 'scripts/archive-source-version.py'
    Assert-TestRuntimeDigest $archiveTool $backend.archiveToolSha256
    Assert-TestRuntimeDigest (Join-Path $ProjectRoot 'scripts/package-backend.ps1') $backend.buildScriptSha256
    $null = & python -X utf8 $archiveTool --root $ProjectRoot verify --version $Version
    if ($LASTEXITCODE -ne 0) { throw 'Frozen source verification failed.' }
    $jar = Assert-TestRuntimePath $backend.package (Split-Path -Parent ([IO.Path]::GetFullPath($BackendReceipt)))
    if ([IO.Path]::GetExtension($jar) -cne '.jar') { throw 'Backend receipt must identify one executable JAR.' }
    Assert-TestRuntimeDigest $jar $backend.packageSha256
    $profile = @($manifest.files | Where-Object { $_.path -ceq 'fms-server/src/main/resources/application-test.properties' })
    if ($profile.Count -ne 1) { throw 'Frozen source lacks a clean test profile.' }
    Assert-TestRuntimeProfile $jar $profile[0].sha256
    $webBase = Split-Path -Parent ([IO.Path]::GetFullPath($WebReceipt))
    $dist = Assert-TestRuntimePath $web.packageDirectory $webBase
    $config = Assert-TestRuntimePath $web.previewConfig $webBase
    $preview = Read-TestRuntimePreview $config $web.previewConfigSha256
    $null = Assert-TestRuntimePath $preview.root (Join-Path $ProjectRoot ('.local-versions/01-17/checks/'+$Version))
    if ([IO.Path]::GetFileName($preview.root.TrimEnd('\','/')) -cne 'fms-web') { throw 'Preview source root is not bound to the frozen frontend.' }
    $files = @{}; $artifacts = @($web.artifacts)
    foreach ($entry in $artifacts) {
        if ($entry.path -cnotmatch '^dist/[^\\:"%!&^<>|\r\n]+$' -or @($entry.path.Split('/') | Where-Object { $_ -in @('','.','..') -or $_ -cmatch '^\.env($|\.)' }).Count -or $files.ContainsKey($entry.path)) { throw 'Frontend artifact path is invalid.' }
        $path = Assert-TestRuntimePath (Join-Path $webBase $entry.path) $dist
        Assert-TestRuntimeDigest $path $entry.sha256
        if ((Get-Item -LiteralPath $path).Length -ne $entry.bytes) { throw 'Frontend artifact length mismatch.' }
        $files[$entry.path]=$entry
    }
    if (-not $files.ContainsKey('dist/index.html')) { throw 'Frontend index artifact is missing.' }
    foreach ($productionInput in $web.productionInputs.PSObject.Properties) {
        $matching = @($manifest.files | Where-Object { $_.path -ceq $productionInput.Name })
        if ($matching.Count -ne 1 -or $matching[0].sha256 -ine $productionInput.Value) { throw 'Frontend production input differs from frozen source.' }
    }
    $sourceFiles = @($manifest.files | Where-Object { $_.path -cmatch '^fms-web/src/' -and $_.path -cnotmatch '\.test\.' })
    if ($sourceFiles.Count -eq 0 -or $sourceFiles.Count -ne @($web.productionInputs.PSObject.Properties).Count) { throw 'Frontend production input set is incomplete.' }
    $locks = @($manifest.files | Where-Object { $_.path -ceq 'fms-web/package-lock.json' })
    if ($locks.Count -ne 1 -or $locks[0].sha256 -ine $web.lockFileSha256 -or $web.nodeSha256 -cnotmatch '^[A-Fa-f0-9]{64}$') { throw 'Frontend toolchain is not bound to frozen inputs.' }
    $sourceArchive = Join-Path $versionDir 'source.zip'
    $tenantStructureFiles = Get-TestRuntimeTenantStructureFiles $sourceArchive $backend.source.archiveSha256 $manifest.files
    return [pscustomobject]@{SourceVersion=$Version; JarPath=$jar; JarSha256=$backend.packageSha256; WebBase=$webBase; Artifacts=$artifacts; Preview=$preview;
        PreviewSha256=$web.previewConfigSha256; BackendReceiptSha256=$BackendSha256; FrontendReceiptSha256=$WebSha256; NodeSha256=$web.nodeSha256; LockFileSha256=$web.lockFileSha256;
        SourceArchive=$sourceArchive; SourceArchiveSha256=$backend.source.archiveSha256; SourceFiles=@($manifest.files); TenantStructureFiles=$tenantStructureFiles;
        ManifestSha256=$backend.source.manifestSha256; BackendReceiptPath=[IO.Path]::GetFullPath($BackendReceipt); FrontendReceiptPath=[IO.Path]::GetFullPath($WebReceipt)}
}

function Get-TestRuntimeTenantStructureFiles {
    param([string]$SourceArchive, [string]$ArchiveSha256, $SourceFiles)
    $catalogPath = 'sql/tenant-table-catalog.json'
    $files = @{}
    foreach ($file in $SourceFiles) { $files[$file.path] = $file }
    if (-not $files.ContainsKey($catalogPath)) { throw 'Frozen source lacks the tenant table catalog.' }
    Assert-TestRuntimeDigest $SourceArchive $ArchiveSha256
    $archive = [IO.Compression.ZipFile]::OpenRead($SourceArchive)
    try {
        $catalogEntry = $archive.GetEntry($catalogPath)
        if ($null -eq $catalogEntry -or $catalogEntry.Length -ne $files[$catalogPath].bytes) {
            throw 'The frozen tenant table catalog is missing or incomplete.'
        }
        $catalogStream = $catalogEntry.Open()
        try {
            if ((Get-FileHash -InputStream $catalogStream -Algorithm SHA256).Hash -ine $files[$catalogPath].sha256) {
                throw 'The frozen tenant table catalog differs from its manifest.'
            }
        } finally { $catalogStream.Dispose() }
        $reader = [IO.StreamReader]::new($catalogEntry.Open(), [Text.UTF8Encoding]::new($false,$true))
        try { $catalog = $reader.ReadToEnd() | ConvertFrom-Json } finally { $reader.Dispose() }
        if ($catalog.deployment_native_reference -ne $true) { return }
        foreach ($tool in 'start-test.ps1','test-db-credential-store.ps1') {
            $path = 'scripts/' + $tool
            if (-not $files.ContainsKey($path)) { throw ('Frozen source lacks a startup tool: ' + $path) }
            Assert-TestRuntimeDigest (Join-Path $PSScriptRoot $tool) $files[$path].sha256
        }
        $definitions = @($catalog.definition_inputs | ForEach-Object path) +
            @($SourceFiles | Where-Object { $_.path -cmatch '^sql/templates/' } | ForEach-Object path)
        foreach ($path in $definitions) {
            if ($path -cnotmatch '^sql/(?:templates/[a-z0-9_]+|migrations/(?:tenant-directory|tenant-table-groups)/V[0-9]+(?:_[0-9]+)*__[a-z0-9_]+)[.]sql$') {
                throw ('Invalid frozen table definition path: ' + $path)
            }
        }
        $tools = @('scripts/calibrate-tenant-table-structure.ps1','scripts/rebuild-test-table-groups.ps1',
            'scripts/tenant-table-catalog.ps1','scripts/test-db-credential-store.ps1')
        $paths = @($catalogPath) + $definitions + $tools
        $selected = @{}
        foreach ($path in ($paths | Sort-Object -Unique -CaseSensitive)) {
            $file = $files[$path]
            $entry = $archive.GetEntry($path)
            if ($null -eq $file -or $file.path -cne $path -or $null -eq $entry -or $entry.Length -ne $file.bytes) {
                throw ('Missing frozen table structure input: ' + $path)
            }
            $selected[$path] = $file.sha256
        }
        return $selected
    } finally { $archive.Dispose() }
}

function New-TestRuntimeTenantStructure {
    param($Inputs, [string]$RunDirectory)
    $files = $Inputs.TenantStructureFiles
    if (-not $files) { return }
    $toolDigests = @{}
    Assert-TestRuntimeDigest $Inputs.SourceArchive $Inputs.SourceArchiveSha256
    $archive = [IO.Compression.ZipFile]::OpenRead($Inputs.SourceArchive)
    try {
        foreach ($path in $files.Keys) {
            $entry = $archive.GetEntry($path)
            if ($null -eq $entry) { throw ('Missing frozen table structure input: ' + $path) }
            $target = Assert-TestRuntimePath (Join-Path $RunDirectory $path) $RunDirectory
            $null = [IO.Directory]::CreateDirectory((Split-Path -Parent $target))
            [IO.Compression.ZipFileExtensions]::ExtractToFile($entry,$target,$false)
            Assert-TestRuntimeDigest $target $files[$path]
            if ($path.StartsWith('scripts/', [StringComparison]::Ordinal)) { $toolDigests[$path] = $files[$path] }
        }
    } finally { $archive.Dispose() }
    $catalogSha256 = $files['sql/tenant-table-catalog.json']
    $capture = & {
        . (Join-Path $RunDirectory 'scripts/calibrate-tenant-table-structure.ps1')
        $null = Get-RebuildDatabaseIdentity
        Get-TenantNativeStructureCapture -SourceRoot $RunDirectory -CatalogSha256 $catalogSha256 -RequireSourceAgreement
    }
    $nativePath = Join-Path $RunDirectory 'tenant-native-structure.json'
    [IO.File]::WriteAllText($nativePath, ($capture.Reference | ConvertTo-Json -Depth 6), [Text.UTF8Encoding]::new($false))
    return [pscustomobject]@{
        CatalogSha256=$catalogSha256
        NativeStructureSha256=(Get-FileHash -LiteralPath $nativePath -Algorithm SHA256).Hash
        ToolSha256=$toolDigests
    }
}

function Resolve-TestWecomSimulationInputs {
    param([string]$Path, [string]$Sha256, $BaseInputs)
    $input = Read-TestRuntimeReceipt $Path $Sha256 $Root
    $base = Split-Path -Parent ([IO.Path]::GetFullPath($Path))
    if ($input.purpose -cne 'wecom-browser-simulation-only' -or $input.productionCandidate -isnot [bool] -or $input.productionCandidate -or
        $input.baseSourceVersion -cne $BaseInputs.SourceVersion -or $input.backend.bind -cne '127.0.0.1:18080' -or
        $input.frontend.bind -cne '127.0.0.1:15173' -or $input.backend.healthEndpointProvided -isnot [bool] -or $input.backend.healthEndpointProvided -or
        [IO.Path]::GetFullPath($input.backend.javaPath) -ine $Java -or [IO.Path]::GetFullPath($input.frontend.nodePath) -ine $Node) { throw 'Explicit simulation boundary is invalid.' }
    $unit = Read-TestRuntimeReceipt (Join-Path $base $input.backend.unitTestResult) $input.backend.unitTestResultSha256 $Root
    if ($unit.sourceVersion -cne $BaseInputs.SourceVersion -or $unit.packageSha256 -ine $BaseInputs.JarSha256 -or
        $unit.passed -isnot [bool] -or -not $unit.passed -or $unit.compileExitCode -ne 0 -or $unit.javaExitCode -ne 0 -or $unit.summary.failed -ne 0) { throw 'Simulation compile input is not bound to the original application.' }
    $classpath = @($input.backend.classpath | ForEach-Object { Assert-TestRuntimePath (Join-Path $Root $_) $Root })
    if ($classpath.Count -lt 3 -or @($input.backend.compiledClasses.PSObject.Properties).Count -eq 0 -or
        @($unit.compiledClasses.PSObject.Properties).Count -ne @($input.backend.compiledClasses.PSObject.Properties).Count -or
        @($unit.classpathLibraries.PSObject.Properties).Count -ne @($input.backend.classpathLibraries).Count -or
        @($input.backend.classpathLibraries).Count -ne ($classpath.Count-2) -or @($unit.classpath).Count -ne $classpath.Count) { throw 'Simulation classpath binding is incomplete.' }
    for($i=0;$i -lt $classpath.Count;$i++) {if ([IO.Path]::GetFullPath((Join-Path $Root $unit.classpath[$i])) -ine $classpath[$i]) {throw 'Simulation classpath differs from its compiled input.'}}
    foreach ($directory in $classpath[0..1]) { $null=Assert-TestRuntimePath $directory $base; if (-not (Test-Path -LiteralPath $directory -PathType Container)) { throw 'Simulation class directory is unavailable.' } }
    foreach ($entry in $input.backend.compiledClasses.PSObject.Properties) {
        if ($entry.Name -cnotmatch '^[A-Za-z0-9_$/]+\.class$' -or $entry.Name.Split('/') -contains '..' -or $unit.compiledClasses.($entry.Name) -ine $entry.Value) { throw 'Simulation class name or compile digest is invalid.' }
        Assert-TestRuntimeDigest (Assert-TestRuntimePath (Join-Path $classpath[0] $entry.Name) $classpath[0]) $entry.Value
    }
    if (@(Get-TestRuntimeFiles $classpath[0]).Count -ne @($input.backend.compiledClasses.PSObject.Properties).Count) { throw 'Simulation class directory has unbound files.' }
    $libraryNames=@{}; $libraries=@(); $index=2
    foreach ($entry in $input.backend.classpathLibraries) {
        $file=Assert-TestRuntimePath (Join-Path $Root $entry.path) $Root
        $name=[IO.Path]::GetFileName($file)
        if ($file -ine $classpath[$index++] -or $name -cnotmatch '^[A-Za-z0-9_.+-]+\.jar$' -or $libraryNames.ContainsKey($name) -or
            $unit.classpathLibraries.($entry.path) -ine $entry.sha256) { throw 'Simulation library set is ambiguous or differs from compilation.' }
        Assert-TestRuntimeDigest $file $entry.sha256
        $libraryNames[$name]=$true; $libraries += [pscustomobject]@{Path=$file;Name=$name;Sha256=$entry.sha256}
    }
    $schema=Join-Path $Root 'sql/migrations/tenant-directory/V1_14_0__wecom_login_attempt.sql'
    $manifest=Read-TestRuntimeBoundJson (Join-Path $Root ('.local-versions/01-17/versions/'+$BaseInputs.SourceVersion+'/source-manifest.json')) $BaseInputs.ManifestSha256
    $schemaEntry=@($manifest.files | Where-Object {$_.path -ceq 'sql/migrations/tenant-directory/V1_14_0__wecom_login_attempt.sql'})
    if ($schemaEntry.Count -ne 1) { throw 'Simulation schema reference is not frozen.' }
    Assert-TestRuntimeDigest $schema $schemaEntry[0].sha256
    $expected=@('-Dfile.encoding=UTF-8',('-Dwecom.syntheticRoot='+ (Join-Path $base 'browser-runtime-files')),('-Dwecom.projectRoot='+$Root),('-Dfms.test.wecomStore.schema='+$schema),'-cp',($classpath -join ';'),'com.fms.auth.WecomSimulatedLoginHttpFixture','--synthetic-only')
    if ($input.backend.arguments.Count -ne $expected.Count -or $input.frontend.arguments.Count -ne 4) { throw 'Simulation command contains an unsupported argument.' }
    for($i=0;$i -lt $expected.Count;$i++) { if ($input.backend.arguments[$i] -cne $expected[$i]) { throw 'Simulation command is not the fixed synthetic entry.' } }
    $webPath=Assert-TestRuntimePath (Join-Path $base $input.frontend.receipt) $base
    $web=Read-TestRuntimeReceipt $webPath $input.frontend.receiptSha256 $Root
    $webBase=Split-Path -Parent $webPath
    if ($web.purpose -cne $input.purpose -or $web.productionCandidate -isnot [bool] -or $web.productionCandidate -or
        $web.baseSourceVersion -cne $BaseInputs.SourceVersion -or $web.baseReceiptSha256 -ine $BaseInputs.FrontendReceiptSha256 -or
        [IO.Path]::GetFullPath((Join-Path $Root $web.baseReceipt)) -ine $BaseInputs.FrontendReceiptPath -or
        $web.environmentFilesRead -isnot [bool] -or $web.environmentFilesRead -or $web.workspaceProductionFallback -isnot [bool] -or $web.workspaceProductionFallback -or
        $web.navigationOverride.navigationSubstitutions -ne 1 -or $web.navigationOverride.originalNavigation -cne 'window.location.assign(result.authUrl)' -or
        $web.navigationOverride.productionSourceModified -isnot [bool] -or $web.navigationOverride.productionSourceModified -or $web.driverCheckPassed -isnot [bool] -or -not $web.driverCheckPassed) { throw 'Frontend simulation scope is unverified.' }
    $original=Read-TestRuntimeReceipt $BaseInputs.FrontendReceiptPath $BaseInputs.FrontendReceiptSha256 $Root
    if (@($web.productionInputs.PSObject.Properties).Count -ne @($original.productionInputs.PSObject.Properties).Count) { throw 'Simulation frontend source set changed.' }
    foreach($entry in $original.productionInputs.PSObject.Properties) { if ($web.productionInputs.($entry.Name) -ine $entry.Value) { throw 'Simulation frontend source differs from the frozen input.' } }
    $previewPath=Join-Path $webBase 'preview.config.mjs'
    $preview=Read-TestRuntimePreview $previewPath $web.previewConfigSha256
    if ([IO.Path]::GetFullPath($preview.root) -ine $webBase -or $input.frontend.arguments[0] -ine $ViteCli -or
        $input.frontend.arguments[1] -cne 'preview' -or $input.frontend.arguments[2] -cne '--config' -or $input.frontend.arguments[3] -ine $previewPath) { throw 'Simulation preview command is invalid.' }
    $artifacts=@(); $names=@{}
    foreach($entry in $web.artifacts) {
        $relative=$entry.path.Replace('\','/'); $file=Get-TestRuntimeArtifactPath $webBase $relative
        if ($names.ContainsKey($relative)) { throw 'Duplicate simulation frontend artifact.' }; $names[$relative]=$true
        Assert-TestRuntimeDigest $file $entry.sha256
        if ((Get-Item -LiteralPath $file).Length -ne $entry.bytes) { throw 'Simulation frontend artifact length changed.' }
        $artifacts += [pscustomobject]@{path=$relative;sha256=$entry.sha256;bytes=$entry.bytes}
    }
    if (-not $names.ContainsKey('dist/index.html') -or @(Get-TestRuntimeFiles (Join-Path $webBase 'dist')).Count -ne $artifacts.Count) { throw 'Simulation frontend contains unbound files.' }
    return [pscustomobject]@{InputPath=[IO.Path]::GetFullPath($Path);InputSha256=$Sha256;TestDirectory=$classpath[0];TestClasses=$input.backend.compiledClasses;Libraries=$libraries;
        SchemaPath=$schema;SchemaSha256=$schemaEntry[0].sha256;WebBase=$webBase;Artifacts=$artifacts;Preview=$preview;PreviewSha256=$web.previewConfigSha256;WebReceiptSha256=$input.frontend.receiptSha256}
}

function New-TestWecomSimulationBackend {
    param($Inputs,$BaseInputs,$Runtime)
    $RunDirectory=$Runtime.RunDirectory
    $directory=Join-Path $RunDirectory 'simulation'; [IO.Directory]::CreateDirectory((Join-Path $directory 'libraries')) | Out-Null
    Add-Type -AssemblyName System.IO.Compression.FileSystem; Add-Type -AssemblyName System.IO.Compression
    $source=[IO.Compression.ZipFile]::OpenRead($BaseInputs.JarPath)
    $production=[IO.Compression.ZipFile]::Open((Join-Path $directory 'production.jar'),[IO.Compression.ZipArchiveMode]::Create)
    $tests=[IO.Compression.ZipFile]::Open((Join-Path $directory 'tests.jar'),[IO.Compression.ZipArchiveMode]::Create)
    try {
        foreach($entry in $source.Entries | Where-Object {$_.FullName -cmatch '^BOOT-INF/classes/.+\.class$'}) {
            $name=$entry.FullName.Substring('BOOT-INF/classes/'.Length)
            $read=$entry.Open(); $write=$production.CreateEntry($name).Open()
            try {$read.CopyTo($write)} finally {$read.Dispose();$write.Dispose()}
        }
        foreach($entry in $Inputs.TestClasses.PSObject.Properties) {
            if ($null -ne $source.GetEntry('BOOT-INF/classes/'+$entry.Name)) { throw 'Simulation test class shadows a production class.' }
            $path=Assert-TestRuntimePath (Join-Path $Inputs.TestDirectory $entry.Name) $Inputs.TestDirectory
            $read=[IO.File]::Open($path,[IO.FileMode]::Open,[IO.FileAccess]::Read,[IO.FileShare]::Read); $sha=[Security.Cryptography.SHA256]::Create()
            try {
                if (([BitConverter]::ToString($sha.ComputeHash($read))).Replace('-','') -ine $entry.Value) { throw 'Simulation class changed before copy.' }
                $read.Position=0; $write=$tests.CreateEntry($entry.Name).Open(); try {$read.CopyTo($write)} finally {$write.Dispose()}
            } finally {$read.Dispose();$sha.Dispose()}
        }
        foreach($library in $Inputs.Libraries) {
            $target=Join-Path $directory ('libraries/'+$library.Name)
            [IO.File]::Copy($library.Path,$target,$false); Assert-TestRuntimeDigest $target $library.Sha256
            $packed=$source.GetEntry('BOOT-INF/lib/'+$library.Name)
            if ($null -ne $packed) {
                $read=$packed.Open();$sha=[Security.Cryptography.SHA256]::Create()
                try {if (([BitConverter]::ToString($sha.ComputeHash($read))).Replace('-','') -ine $library.Sha256) {throw 'Simulation production library differs from original package.'}} finally {$read.Dispose();$sha.Dispose()}
            }
        }
    } finally {$tests.Dispose();$production.Dispose();$source.Dispose()}
    Assert-TestRuntimeDigest $BaseInputs.JarPath $BaseInputs.JarSha256
    [IO.File]::Copy($Inputs.SchemaPath,(Join-Path $directory 'schema.sql'),$false); Assert-TestRuntimeDigest (Join-Path $directory 'schema.sql') $Inputs.SchemaSha256
    [IO.File]::Copy($Inputs.InputPath,(Join-Path $directory 'input.json'),$false); Assert-TestRuntimeDigest (Join-Path $directory 'input.json') $Inputs.InputSha256
    [IO.File]::WriteAllText((Join-Path $directory 'logback.xml'),'<configuration><root level="OFF"/></configuration>',[Text.UTF8Encoding]::new($false))
    # 参数文件保留99库的原顺序，避免cmd的命令行长度上限；内容不含认证材料。
    [IO.File]::WriteAllLines((Join-Path $directory 'java.args'),[string[]]@(Get-TestWecomSimulationArgumentLines $Runtime),[Text.UTF8Encoding]::new($false))
    foreach($file in Get-TestRuntimeFiles $directory) {
        [pscustomobject]@{path=$file.Substring($RunDirectory.Length+1).Replace('\','/');sha256=(Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash}
    }
}

function Get-TestWecomSimulationArgumentLines {
    param($Runtime)
    $directory=Assert-TestRuntimePath (Join-Path $Runtime.RunDirectory 'simulation') $TestRuntimeDir
    $names=@{}
    $libraries=@(foreach($name in $Runtime.SimulationLibraries) {
        if ($name -cnotmatch '^[A-Za-z0-9_.+-]+\.jar$' -or $names.ContainsKey($name)) {throw 'Simulation library order is invalid.'}
        $names[$name]=$true; Join-Path $directory ('libraries/'+$name)
    })
    if ($libraries.Count -eq 0) {throw 'Simulation library order is missing.'}
    $classpath=(@((Join-Path $directory 'tests.jar'),(Join-Path $directory 'production.jar'))+$libraries) -join ';'
    $arguments=@('-Dfile.encoding=UTF-8',('-Dwecom.syntheticRoot='+(Join-Path $Runtime.RunDirectory 'synthetic')),('-Dwecom.projectRoot='+$Root),
        ('-Dlogback.configurationFile='+(Join-Path $directory 'logback.xml')),
        ('-Dfms.test.wecomStore.schema='+(Join-Path $directory 'schema.sql')),'-cp',$classpath,'com.fms.auth.WecomSimulatedLoginHttpFixture','--synthetic-only')
    foreach($argument in $arguments) {'"'+$argument.Replace('\','/')+'"'}
}

function Get-TestWecomSimulationBackendArguments {
    param($Runtime)
    $path=Assert-TestRuntimePath (Join-Path $Runtime.RunDirectory 'simulation/java.args') $TestRuntimeDir
    return '@"'+$path+'"'
}

function Get-TestWecomSimulationStatus {
    $status=Invoke-RestMethod -Uri 'http://127.0.0.1:18080/api/v1/__wecom_simulation/status' -TimeoutSec 5
    if ($status.mode -cne '受控模拟，非真实数据库' -or @($status.PSObject.Properties).Count -ne 4) { throw 'Simulation status does not identify the synthetic fixture.' }
    foreach($name in @('sessions','audits','vendorCalls')) { if (($status.$name -isnot [int] -and $status.$name -isnot [long]) -or $status.$name -lt 0) { throw 'Simulation counter shape is invalid.' } }
    return $status
}

function Get-TestRuntimeBackendArguments {
    param([string]$JarPath)
    $arguments = '-jar "' + $JarPath + '" --spring.config.location=classpath:/application-test.properties --spring.profiles.active=test --server.address=127.0.0.1 --server.port=18080'
    $safe = Get-TestRuntimeSafetyProperties
    $safe['spring.data.redis.host']='127.0.0.1'
    $safe['spring.data.redis.port']='16379'
    foreach ($key in @($safe.Keys | Sort-Object)) { $arguments += ' --' + $key + '=' + $safe[$key] }
    return $arguments
}

function New-TestRuntimeWebCopy {
    param($Inputs,[string]$RunDirectory)
    $web=Join-Path $RunDirectory 'web'
    foreach($entry in $Inputs.Artifacts) {
        $source=Get-TestRuntimeArtifactPath $Inputs.WebBase $entry.path
        $target=Get-TestRuntimeArtifactPath $web $entry.path
        [IO.Directory]::CreateDirectory([IO.Path]::GetDirectoryName($target)) | Out-Null
        [IO.File]::Copy($source,$target,$false); Assert-TestRuntimeDigest $target $entry.sha256
    }
    $preview=$Inputs.Preview; $preview.root=$web
    $path=Join-Path $RunDirectory 'preview.config.mjs'
    [IO.File]::WriteAllText($path,('export default '+($preview | ConvertTo-Json -Depth 6)+';'),[Text.UTF8Encoding]::new($false))
    return (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash
}

function Assert-TestWecomRestoreInputs {
    param($Runtime,$Inputs)
    if ($Runtime.SourceVersion -cne $Inputs.SourceVersion -or $Runtime.BackendReceiptSha256 -ine $Inputs.BackendReceiptSha256 -or
        $Runtime.FrontendReceiptSha256 -ine $Inputs.FrontendReceiptSha256 -or $Runtime.JarSha256 -ine $Inputs.JarSha256) { throw 'The captured application input set must be restored exactly.' }
}

function Start-TestWecomSimulation {
    param($Inputs,$SimulationInputs)
    $active=Get-TestActiveRuntime
    if ($active.Mode -ceq 'WecomSimulation') {
        $restore=Get-TestActiveRuntime -Pointer $active.RestorePointer -ApplicationOnly
        $restorePointer=$active.RestorePointer
    } else {
        $restore=$active
        $restorePointer=Get-Content -LiteralPath (Join-Path $TestRuntimeDir 'active-runtime.json') -Raw -Encoding UTF8 | ConvertFrom-Json
    }
    Assert-TestWecomRestoreInputs $restore $Inputs
    $owners=Assert-TestRuntimeProcesses $active -AllowStopped
    if ($null -ne $owners.BackendId -or $null -ne $owners.FrontendId) {
        if ($active.Mode -ceq 'WecomSimulation' -and $active.SimulationInputSha256 -ieq $SimulationInputs.InputSha256 -and
            $null -ne $owners.BackendId -and $null -ne $owners.FrontendId) {
            & (Join-Path $PSScriptRoot 'check-test.ps1'); Write-Host 'WECOM_SIMULATION_ALREADY_RUNNING'; return
        }
        throw 'Stop the bound test processes with stop-test.ps1 before switching modes.'
    }
    $runName=$Inputs.SourceVersion+'-'+[guid]::NewGuid().ToString('N')
    $runDir=Assert-TestRuntimePath (Join-Path $TestRuntimeDir ('runs/'+$runName)) $TestRuntimeDir
    $logs=Join-Path $runDir 'logs'; Assert-TestRuntimeWriteTargets $TestRuntimeDir $logs
    if (Test-Path -LiteralPath $runDir) {throw 'Simulation requires a new runtime directory.'}
    [IO.Directory]::CreateDirectory($logs) | Out-Null; [IO.Directory]::CreateDirectory((Join-Path $runDir 'synthetic')) | Out-Null
    $node=Resolve-TestRuntimeNode $Node $Inputs.NodeSha256
    $record=[pscustomobject][ordered]@{
        Mode='WecomSimulation';SourceVersion=$Inputs.SourceVersion;RunDirectory=$runDir;LogDirectory=$logs
        BackendReceiptSha256=$Inputs.BackendReceiptSha256;FrontendReceiptSha256=$SimulationInputs.WebReceiptSha256
        SimulationInputSha256=$SimulationInputs.InputSha256;SimulationLibraries=@($SimulationInputs.Libraries | ForEach-Object {$_.Name})
        RestorePointer=$restorePointer;RestoreInputs=[pscustomobject]@{SourceVersion=$Inputs.SourceVersion;JarSha256=$Inputs.JarSha256;
            BackendReceiptPath=$Inputs.BackendReceiptPath;BackendReceiptSha256=$Inputs.BackendReceiptSha256;FrontendReceiptPath=$Inputs.FrontendReceiptPath;FrontendReceiptSha256=$Inputs.FrontendReceiptSha256
            PrivateFilesRootSha256=$restore.PrivateFilesRootSha256}
        SimulationFiles=@();PreviewSha256=(New-TestRuntimeWebCopy $SimulationInputs $runDir)
        SourcePreviewSha256=$SimulationInputs.PreviewSha256;VitePath=$ViteCli;ViteSha256=(Get-FileHash -LiteralPath $ViteCli -Algorithm SHA256).Hash
        NodePath=$node;NodeSha256=$Inputs.NodeSha256;FrontendArtifacts=@($SimulationInputs.Artifacts)
    }
    $record.SimulationFiles=@(New-TestWecomSimulationBackend $SimulationInputs $Inputs $record)
    $encoding=[Text.UTF8Encoding]::new($false);$recordPath=Join-Path $runDir 'runtime-input.json'
    [IO.File]::WriteAllText($recordPath,($record | ConvertTo-Json -Depth 8),$encoding)
    [IO.File]::WriteAllText((Join-Path $TestRuntimeDir 'active-runtime.json'),(@{run=$runName;sha256=(Get-FileHash -LiteralPath $recordPath).Hash}|ConvertTo-Json),$encoding)
    $backendCmd=Join-Path $runDir 'run-backend-test.cmd';$frontendCmd=Join-Path $runDir 'run-frontend-test.cmd'
    [IO.File]::WriteAllLines($backendCmd,@('@echo off','chcp 65001 > nul',('cd /d "'+$runDir+'"'),('"'+$Java+'" '+(Get-TestWecomSimulationBackendArguments $record)+' > "'+(Join-Path $logs 'backend.log')+'" 2> "'+(Join-Path $logs 'backend.err.log')+'"')),$encoding)
    [IO.File]::WriteAllLines($frontendCmd,@('@echo off','chcp 65001 > nul',('cd /d "'+(Join-Path $runDir 'web')+'"'),('"'+$node+'" '+(Get-TestRuntimeFrontendArguments $runDir $ViteCli)+' > "'+(Join-Path $logs 'frontend.log')+'" 2> "'+(Join-Path $logs 'frontend.err.log')+'"')),$encoding)
    $null=Get-TestActiveRuntime
    $null=Start-TestWecomSimulationProcess -Executable $Java -Arguments (Get-TestWecomSimulationBackendArguments $record) -BatchPath $backendCmd -PidFile (Join-Path $TestRuntimeDir 'backend.pid')
    Wait-HttpOk -Uri 'http://127.0.0.1:18080/api/v1/__wecom_simulation/status' -TimeoutSeconds 30
    $status=Get-TestWecomSimulationStatus
    if ($status.sessions -ne 0 -or $status.audits -ne 0 -or $status.vendorCalls -ne 0) {throw 'New simulation is not in the initial empty state.'}
    $null=Start-TestWecomSimulationProcess -Executable $node -Arguments (Get-TestRuntimeFrontendArguments $runDir $ViteCli) -BatchPath $frontendCmd -PidFile (Join-Path $TestRuntimeDir 'frontend.pid')
    Wait-HttpOk -Uri 'http://127.0.0.1:15173/login' -TimeoutSeconds 30
    & (Join-Path $PSScriptRoot 'check-test.ps1')
    Write-Host 'WECOM_SIMULATION_START_OK'
}

function Test-TestRuntimeCommandLine {
    param($CommandLine, [string]$Executable, [string]$Arguments)
    if ($CommandLine -isnot [string]) { return $false }
    $prefix = '"' + $Executable + '"'
    # cmd/start会增加分隔空白；仅忽略路径后的ASCII分隔和末尾空白，参数正文仍精确匹配。
    return ($CommandLine.StartsWith($prefix, [StringComparison]::Ordinal) -and
        $CommandLine.Length -gt $prefix.Length -and $CommandLine[$prefix.Length] -cin [char[]]" `t" -and
        $CommandLine.Substring($prefix.Length).Trim([char[]]" `t") -ceq $Arguments)
}

function Test-TestRuntimeReusedPidRecord {
    param($Process,[string]$ExpectedExecutable,[DateTime]$RecordedAtUtc)
    return ($null -ne $Process -and $null -ne $Process.ProcessId -and $Process.ProcessId.GetType().FullName -cin @('System.Int32','System.UInt32','System.Int64','System.UInt64') -and
        $Process.ProcessId -gt 0 -and $Process.ExecutablePath -is [string] -and
        $Process.ExecutablePath -cmatch '^[A-Za-z]:\\' -and $Process.ExecutablePath -ine $ExpectedExecutable -and
        $Process.CreationDate -is [DateTime] -and $Process.CreationDate.ToUniversalTime() -gt $RecordedAtUtc)
}

function Test-TestBackendProcessIdentity {
    param([object]$Process, [string]$JavaPath, [string]$ServerDirectory, [string]$RuntimeDirectory, [string]$BackendJarPath, $WecomSimulationRuntime=$null)
    try {
        if ($null -ne $WecomSimulationRuntime) {
            return ($WecomSimulationRuntime.Mode -ceq 'WecomSimulation' -and $Process.ExecutablePath -is [string] -and $Process.ExecutablePath -ieq $JavaPath -and
                (Test-TestRuntimeCommandLine $Process.CommandLine $JavaPath (Get-TestWecomSimulationBackendArguments $WecomSimulationRuntime)))
        }
        $jar = Assert-TestRuntimePath $BackendJarPath (Join-Path $RuntimeDirectory 'runs')
        if ([IO.Path]::GetFileName($jar) -cne 'backend.jar') { return $false }
        return ($Process.ExecutablePath -is [string] -and $Process.CommandLine -is [string] -and
            $Process.ExecutablePath -ieq $JavaPath -and
            (Test-TestRuntimeCommandLine $Process.CommandLine $JavaPath (Get-TestRuntimeBackendArguments $jar)))
    } catch { return $false }
}

function Get-TestBackendState {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][string]$JavaPath,
        [Parameter(Mandatory)][string]$ServerDirectory,
        [Parameter(Mandatory)][string]$RuntimeDirectory,
        [Parameter(Mandatory)][string]$BackendJarPath,
        $WecomSimulationRuntime=$null,
        [switch]$SkipHealthCheck
    )

    try {
        $unknown = [pscustomobject]@{ State = 'Unknown'; OwnerProcessId = $null; Reason = 'Unverified' }
        foreach ($path in @($JavaPath, $ServerDirectory, $RuntimeDirectory)) {
            if ($path -cnotmatch '^[A-Za-z]:\\[^:"<>|?*%\x00\r\n]*$' -or
                -not [string]::Equals([IO.Path]::GetFullPath($path), $path, [StringComparison]::OrdinalIgnoreCase)) { return $unknown }
        }
        $readOwner = {
            # 先收集全部监听，再筛目标端口；采集失败不能被当成没有监听。
            $listeners = @(Get-NetTCPConnection -State Listen -ErrorAction Stop)
            $owners = [Collections.Generic.HashSet[uint32]]::new()
            foreach ($listener in @($listeners | Where-Object { $_.LocalPort -eq 18080 })) {
                $address = $null
                $owner = $listener.OwningProcess
                if ($listener.State.ToString() -cne 'Listen' -or $listener.LocalAddress -isnot [string] -or
                    -not [Net.IPAddress]::TryParse($listener.LocalAddress, [ref]$address) -or -not [Net.IPAddress]::IsLoopback($address) -or
                    $null -eq $owner -or $owner.GetType().FullName -cnotin @('System.Int32', 'System.UInt32', 'System.Int64', 'System.UInt64') -or
                    $owner -le 0 -or $owner -gt [uint32]::MaxValue) { throw [InvalidOperationException]::new('BackendListenerMetadataInvalid') }
                $null = $owners.Add([uint32]$owner)
            }
            if ($owners.Count -gt 1) { throw [InvalidOperationException]::new('BackendListenerOwnerAmbiguous') }
            if ($owners.Count -eq 0) { return $null }
            return @($owners)[0]
        }
        $readProcess = {
            param([uint32]$TargetId, [bool]$IncludeCommandLine = $false)
            $properties = @('ProcessId', 'ExecutablePath', 'CreationDate')
            if ($IncludeCommandLine) { $properties += 'CommandLine' }
            $rows = @(Get-CimInstance -ClassName Win32_Process -Filter ('ProcessId = ' + $TargetId.ToString([Globalization.CultureInfo]::InvariantCulture)) -Property $properties -ErrorAction Stop)
            if ($rows.Count -eq 0) { return $null }
            if ($rows.Count -ne 1 -or $null -eq $rows[0].ProcessId -or
                $rows[0].ProcessId.GetType().FullName -cnotin @('System.Int32', 'System.UInt32', 'System.Int64', 'System.UInt64') -or
                $rows[0].ProcessId -ne $TargetId) { throw [InvalidOperationException]::new('BackendProcessMetadataInvalid') }
            return $rows[0]
        }
        $owner = & $readOwner
        $pidPath = Join-Path $RuntimeDirectory 'backend.pid'
        $hasRecord = Test-Path -LiteralPath $pidPath -ErrorAction Stop
        [uint32]$recordedId = 0
        $pidBefore = $null
        if ($hasRecord) {
            $item = Get-Item -LiteralPath $pidPath -Force -ErrorAction Stop
            if (($item.Attributes -band ([IO.FileAttributes]::Directory -bor [IO.FileAttributes]::ReparsePoint -bor [IO.FileAttributes]::Device)) -ne 0 -or
                -not [string]::Equals($item.FullName, $pidPath, [StringComparison]::OrdinalIgnoreCase) -or
                $item.Length -le 0 -or $item.Length -gt 64 -or
                $item.CreationTimeUtc -isnot [DateTime] -or $item.LastWriteTimeUtc -isnot [DateTime]) { return $unknown }
            $pidBefore = [pscustomobject]@{ FullName = [string]$item.FullName; Attributes = $item.Attributes; Length = [long]$item.Length
                Created = [DateTime]$item.CreationTimeUtc; Modified = [DateTime]$item.LastWriteTimeUtc }
            $pidBytes = [byte[]]@(Get-Content -LiteralPath $pidPath -Encoding Byte -ReadCount 1 -TotalCount 64 -ErrorAction Stop)
            $after = Get-Item -LiteralPath $pidPath -Force -ErrorAction Stop
            if ($pidBytes.Length -ne $pidBefore.Length -or $pidBytes.Length -gt 64 -or
                -not [string]::Equals($after.FullName, $pidBefore.FullName, [StringComparison]::OrdinalIgnoreCase) -or
                $after.Attributes -ne $pidBefore.Attributes -or $after.Length -ne $pidBefore.Length -or
                $after.CreationTimeUtc -ne $pidBefore.Created -or $after.LastWriteTimeUtc -ne $pidBefore.Modified) { return $unknown }
            $ascii = [Text.Encoding]::GetEncoding('us-ascii', [Text.EncoderFallback]::ExceptionFallback, [Text.DecoderFallback]::ExceptionFallback)
            $pidText = $ascii.GetString($pidBytes)
            $pidMatch = [regex]::Match($pidText, '\A([1-9][0-9]{0,9})(?:\r?\n)?\z')
            if (-not $pidMatch.Success -or
                -not [uint32]::TryParse($pidMatch.Groups[1].Value, [Globalization.NumberStyles]::None,
                    [Globalization.CultureInfo]::InvariantCulture, [ref]$recordedId)) { return $unknown }
        }
        if ($null -eq $owner) {
            $recordOnly=$false
            $recorded=$(if($hasRecord){& $readProcess $recordedId}else{$null})
            if ($null -ne $recorded) {
                if (Test-TestRuntimeReusedPidRecord $recorded $JavaPath $pidBefore.Modified) {
                    return [pscustomobject]@{State='Stopped';OwnerProcessId=$null;Reason='ExpiredRecordPidReused'}
                }
                if ($null -eq $WecomSimulationRuntime -or -not $SkipHealthCheck) { return $unknown }
                $owner=$recordedId; $recordOnly=$true
            } else { return [pscustomobject]@{ State = 'Stopped'; OwnerProcessId = $null; Reason = 'NoLiveBackend' } }
        } else { $recordOnly=$false }
        if ($hasRecord -and $recordedId -ne $owner -and $null -ne (& $readProcess $recordedId)) { return $unknown }
        # 仅匹配 Java 元数据后才请求命令行；不读取其它进程的启动内容。
        $metadata = & $readProcess $owner
        if ($null -eq $metadata -or $metadata.ExecutablePath -isnot [string] -or $metadata.CreationDate -isnot [DateTime] -or
            -not [string]::Equals($metadata.ExecutablePath, $JavaPath, [StringComparison]::OrdinalIgnoreCase)) { return $unknown }
        $created = [DateTime]$metadata.CreationDate
        $process = & $readProcess $owner $true
        if ($null -eq $process -or $process.CreationDate -ne $created -or
            -not [string]::Equals($process.ExecutablePath, $JavaPath, [StringComparison]::OrdinalIgnoreCase)) { return $unknown }
        $identity = @(Test-TestBackendProcessIdentity -Process $process -JavaPath $JavaPath -ServerDirectory $ServerDirectory -RuntimeDirectory $RuntimeDirectory -BackendJarPath $BackendJarPath -WecomSimulationRuntime $WecomSimulationRuntime)
        if ($identity.Count -ne 1 -or $identity[0] -isnot [bool] -or -not $identity[0]) { return $unknown }
        $command = [string]$process.CommandLine
        if (-not $SkipHealthCheck) {
            $healthy = @(Test-TestBackendHealthy -WecomSimulationRuntime $WecomSimulationRuntime)
            if ($healthy.Count -ne 1 -or $healthy[0] -isnot [bool] -or -not $healthy[0]) { return $unknown }
        }
        $ownerAfter = & $readOwner
        if (($recordOnly -and $null -ne $ownerAfter -and $ownerAfter -ne $owner) -or
            (-not $recordOnly -and ($null -eq $ownerAfter -or $ownerAfter -ne $owner))) { return $unknown }
        $metadataAfter = & $readProcess $owner
        if ($null -eq $metadataAfter -or $metadataAfter.CreationDate -ne $created -or
            $metadataAfter.ExecutablePath -isnot [string] -or
            -not [string]::Equals($metadataAfter.ExecutablePath, $JavaPath, [StringComparison]::OrdinalIgnoreCase)) { return $unknown }
        $processAfter = & $readProcess $owner $true
        if ($null -eq $processAfter -or $processAfter.CreationDate -ne $created -or
            -not [string]::Equals($processAfter.ExecutablePath, $JavaPath, [StringComparison]::OrdinalIgnoreCase) -or
            -not [string]::Equals($processAfter.CommandLine, $command, [StringComparison]::Ordinal)) { return $unknown }
        $identityAfter = @(Test-TestBackendProcessIdentity -Process $processAfter -JavaPath $JavaPath -ServerDirectory $ServerDirectory -RuntimeDirectory $RuntimeDirectory -BackendJarPath $BackendJarPath -WecomSimulationRuntime $WecomSimulationRuntime)
        if ($identityAfter.Count -ne 1 -or $identityAfter[0] -isnot [bool] -or -not $identityAfter[0]) { return $unknown }
        if ((Test-Path -LiteralPath $pidPath -ErrorAction Stop) -ne $hasRecord) { return $unknown }
        if ($hasRecord) {
            $recordAfter = Get-Item -LiteralPath $pidPath -Force -ErrorAction Stop
            if (-not [string]::Equals($recordAfter.FullName, $pidBefore.FullName, [StringComparison]::OrdinalIgnoreCase) -or
                $recordAfter.Attributes -ne $pidBefore.Attributes -or $recordAfter.Length -ne $pidBefore.Length -or
                $recordAfter.CreationTimeUtc -ne $pidBefore.Created -or $recordAfter.LastWriteTimeUtc -ne $pidBefore.Modified) { return $unknown }
        }
        return [pscustomobject]@{ State = 'KnownRunning'; OwnerProcessId = [uint32]$owner; Created = $created; Reason = 'IdentityStable' }
    } catch {
        return [pscustomobject]@{ State = 'Unknown'; OwnerProcessId = $null; Reason = 'Unverified' }
    }
}


function Test-TcpPort {
    param(
        [string]$HostName,
        [int]$Port
    )
    $client = [System.Net.Sockets.TcpClient]::new()
    try {
        $task = $client.ConnectAsync($HostName, $Port)
        if (-not $task.Wait(1500)) {
            return $false
        }
        return $client.Connected
    } catch {
        return $false
    } finally {
        $client.Dispose()
    }
}

function Test-HttpReachable {
    param([string]$Uri)
    try {
        $response = Invoke-WebRequest -UseBasicParsing -Uri $Uri -TimeoutSec 3
        return $response.StatusCode -ge 200 -and $response.StatusCode -lt 500
    } catch {
        return $false
    }
}

function Wait-HttpOk {
    param(
        [string]$Uri,
        [int]$TimeoutSeconds = 60
    )

    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        try {
            $response = Invoke-WebRequest -UseBasicParsing -Uri $Uri -TimeoutSec 3
            if ($response.StatusCode -ge 200 -and $response.StatusCode -lt 500) {
                return
            }
        } catch {
            Start-Sleep -Seconds 2
        }
    } while ((Get-Date) -lt $deadline)

    throw "Timed out waiting for $Uri"
}

function Test-TestBackendHealthy {
    param($WecomSimulationRuntime=$null)
    try {
        if ($null -ne $WecomSimulationRuntime) { $null=Get-TestWecomSimulationStatus; return $true }
        $health = Invoke-RestMethod -Uri "http://127.0.0.1:18080/api/v1/health" -TimeoutSec 3
        return $health.data.status -eq "UP"
    } catch {
        return $false
    } finally {
        $health = $null
    }
}





function Invoke-MySqlScript {
    param(
        [string]$Username,
        [string]$Password,
        [string]$Sql
    )

    if ($Username -notmatch '^[A-Za-z0-9_.@-]+$') {
        throw "Test database username contains unsupported characters."
    }

    $startInfo = [Diagnostics.ProcessStartInfo]::new()
    $startInfo.FileName = $MysqlClient
    $startInfo.Arguments = "--host=127.0.0.1 --protocol=TCP --port=3306 --user=$Username --batch --silent"
    $startInfo.UseShellExecute = $false
    $startInfo.CreateNoWindow = $true
    $startInfo.RedirectStandardInput = $true
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true
    $startInfo.EnvironmentVariables["MYSQL_PWD"] = $Password

    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $startInfo
    $clientStarted = $false
    $clientDirectory = $null
    try {
        $clientDirectory = Set-TestMySqlClientIsolation -Start $startInfo
        if (-not $process.Start()) {
            throw "Unable to start MySQL client."
        }
        $clientStarted = $true
        [void]$startInfo.EnvironmentVariables.Remove('MYSQL_PWD')
        $process.StandardInput.Write($Sql)
        $process.StandardInput.Close()
        $outputTask = $process.StandardOutput.ReadToEndAsync()
        $errorTask = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(300000)) {
            $process.Kill()
            [void]$process.WaitForExit(5000)
            throw 'MySQL test client timed out.'
        }
        $output = $outputTask.GetAwaiter().GetResult()
        [void]$errorTask.GetAwaiter().GetResult()
        if ($process.ExitCode -ne 0) {
            throw "MySQL test database credential validation failed."
        }
    } finally {
        Close-TestMySqlClientProcess -Process $process -Started $clientStarted
        Remove-TestPrivateClientDirectory -Directory $clientDirectory
    }
}

function New-TestRuntimeChildStartInfo {
    param([string]$Arguments, [hashtable]$ChildEnvironment = @{})
    $startInfo = New-Object System.Diagnostics.ProcessStartInfo
    $startInfo.FileName = Join-Path ([Environment]::GetFolderPath('System')) 'cmd.exe'
    $startInfo.Arguments = $Arguments
    $startInfo.UseShellExecute = $false
    $startInfo.CreateNoWindow = $true
    # 只继承系统运行字段，前端不继承数据库/JWT或其他项目的认证环境。
    $startInfo.EnvironmentVariables.Clear()
    foreach ($name in @('SystemRoot','WINDIR','SYSTEMDRIVE','ComSpec','TEMP','TMP','PATH','PATHEXT','USERPROFILE','APPDATA','LOCALAPPDATA','ProgramData','OS','NUMBER_OF_PROCESSORS','PROCESSOR_ARCHITECTURE')) {
        $value = [Environment]::GetEnvironmentVariable($name,'Process')
        if ($null -ne $value) { $startInfo.EnvironmentVariables[$name]=$value }
    }
    foreach ($name in $ChildEnvironment.Keys) {
        if ($name -cnotin @('FMS_TEST_DB_URL','FMS_TEST_DB_USERNAME','FMS_TEST_DB_PASSWORD','FMS_TEST_UPLOAD_DIR','FMS_TEST_LOG_FILE','FMS_EXTERNAL_SIGNING_MASTER_KEY',
                'FMS_FUND_MASTER_RECEIPT_KEY','FMS_FUND_BANK_ACCOUNT_KEYS','FMS_FUND_BANK_ACCOUNT_ACTIVE_KEY_VERSION','FMS_FUND_BANK_ACCOUNT_HMAC_KEY',
                'FMS_FILES_PRIVATE_ROOT','FMS_PLATFORM_INITIALIZATION_ENABLED','FMS_TEST_PLATFORM_INITIALIZATION_PIPE',
                'FMS_TENANT_CATALOG_SHA256','FMS_TENANT_NATIVE_STRUCTURE_SHA256')) { throw 'Unexpected backend child environment field.' }
        $startInfo.EnvironmentVariables[$name]=$ChildEnvironment[$name]
    }
    return $startInfo
}

function Start-TestRuntimeChildProcess {
    param([Diagnostics.ProcessStartInfo]$StartInfo)
    if ($StartInfo.UseShellExecute) {throw 'Test runtime children require an isolated environment.'}
    # .NET Framework重定向仍会继承其他管道句柄；本入口启动子进程均禁止句柄继承。
    if (-not ('FmsTestRuntimeLauncher' -as [type])) {
        Add-Type -TypeDefinition @'
using System;
using System.Diagnostics;
using System.ComponentModel;
using System.Runtime.InteropServices;
using System.Text;
public static class FmsTestRuntimeLauncher {
    [StructLayout(LayoutKind.Sequential, CharSet=CharSet.Unicode)]
    struct StartupInfo {
        public int cb; public string reserved, desktop, title;
        public int x,y,xSize,ySize,xCount,yCount,fill,flags;
        public short show,reservedSize; public IntPtr reservedBytes,input,output,error;
    }
    [StructLayout(LayoutKind.Sequential)]
    struct ProcessInfo { public IntPtr process,thread; public int processId,threadId; }
    [DllImport("kernel32.dll",CharSet=CharSet.Unicode,SetLastError=true)]
    static extern bool CreateProcessW(string application,StringBuilder command,IntPtr processAttributes,IntPtr threadAttributes,
        bool inheritHandles,uint flags,IntPtr environment,string directory,ref StartupInfo startup,out ProcessInfo process);
    [DllImport("kernel32.dll")] static extern bool CloseHandle(IntPtr handle);
    [DllImport("kernel32.dll",SetLastError=true)]
    static extern bool GetNamedPipeClientProcessId(SafeHandle pipe,out uint processId);
    public static uint GetPipeClient(SafeHandle pipe) {
        uint processId;
        if(!GetNamedPipeClientProcessId(pipe,out processId) || processId==0) throw new Win32Exception(Marshal.GetLastWin32Error());
        return processId;
    }
    public static Process Start(ProcessStartInfo info) {
        var names=new string[info.EnvironmentVariables.Count]; info.EnvironmentVariables.Keys.CopyTo(names,0);
        Array.Sort(names,StringComparer.OrdinalIgnoreCase);
        var environment=new StringBuilder();
        foreach(var name in names) environment.Append(name).Append('=').Append(info.EnvironmentVariables[name]).Append('\0');
        environment.Append('\0');
        var block=Marshal.StringToHGlobalUni(environment.ToString());
        var startup=new StartupInfo(); startup.cb=Marshal.SizeOf(typeof(StartupInfo));
        var created=new ProcessInfo();
        try {
            if(!CreateProcessW(info.FileName,new StringBuilder("\""+info.FileName+"\" "+info.Arguments),IntPtr.Zero,IntPtr.Zero,
                false,0x08000400,block,null,ref startup,out created)) throw new Win32Exception(Marshal.GetLastWin32Error());
            var process=Process.GetProcessById(created.processId);
            try { var handle=process.Handle; return process; } catch { process.Dispose(); throw; }
        } finally {
            if(created.thread!=IntPtr.Zero) CloseHandle(created.thread);
            if(created.process!=IntPtr.Zero) CloseHandle(created.process);
            Marshal.FreeHGlobal(block);
        }
    }
}
'@
    }
    return [FmsTestRuntimeLauncher]::Start($StartInfo)
}

function Start-BatchDetached {
    param(
        [string]$Title,
        [string]$BatchPath,
        [string]$SigningMaterial,
        [hashtable]$ChildEnvironment = @{},
        [switch]$KeepLauncher
    )
    if ($KeepLauncher -and ($ChildEnvironment.Count -or $PSBoundParameters.ContainsKey('SigningMaterial'))) {throw 'Simulation launcher must not receive real authentication material.'}
    if ($PSBoundParameters.ContainsKey('SigningMaterial') -and [string]::IsNullOrEmpty($SigningMaterial)) {throw 'Backend signing material must not be empty.'}
    $process = $null
    $startInfo = New-TestRuntimeChildStartInfo -Arguments ('/d /c ""'+$BatchPath+'""') -ChildEnvironment $ChildEnvironment
    if (-not $KeepLauncher) {
        # 直接start批处理会隐式使用/k；显式/c让工作结束后的窗口退出。
        $startInfo.Arguments='/d /c start "'+$Title+'" /min "'+$startInfo.FileName+'" '+$startInfo.Arguments
    }
    try {
        if ($PSBoundParameters.ContainsKey('SigningMaterial')) { $startInfo.EnvironmentVariables['FMS_JWT_SECRET']=$SigningMaterial }
        $process = Start-TestRuntimeChildProcess $startInfo
        if ($KeepLauncher) {return $process}
        if (-not $process.WaitForExit(5000) -or $process.ExitCode -ne 0) { throw 'Test process launcher failed.' }
    } finally {
        $startInfo.EnvironmentVariables.Clear()
        if ($null -ne $process -and -not $KeepLauncher) { $process.Dispose() }
        $SigningMaterial = $null
    }
}

function New-TestPlatformPasswordPipe {
    param([string]$Name)
    $security = [IO.Pipes.PipeSecurity]::new()
    $security.SetAccessRuleProtection($true,$false)
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    try { $rule = [IO.Pipes.PipeAccessRule]::new($identity.User,[IO.Pipes.PipeAccessRights]::FullControl,[Security.AccessControl.AccessControlType]::Allow) }
    finally { $identity.Dispose() }
    $security.AddAccessRule($rule)
    return [IO.Pipes.NamedPipeServerStream]::new($Name,[IO.Pipes.PipeDirection]::InOut,1,[IO.Pipes.PipeTransmissionMode]::Byte,
            [IO.Pipes.PipeOptions]::Asynchronous,512,512,$security)
}

function Send-TestPlatformPassword {
    param([IO.Pipes.NamedPipeServerStream]$Pipe, [Security.SecureString]$Password, [string]$JarPath)
    $connection = $Pipe.BeginWaitForConnection($null,$null)
    $connectionWait = $connection.AsyncWaitHandle
    try {
        if (-not $connectionWait.WaitOne(90000)) { throw 'Test platform initialization did not accept input.' }
        $Pipe.EndWaitForConnection($connection)
    } finally { $connectionWait.Dispose() }

    $clientId = [FmsTestRuntimeLauncher]::GetPipeClient($Pipe.SafePipeHandle)
    $client = @(Get-CimInstance -ClassName Win32_Process -Filter ('ProcessId = ' + $clientId) -Property ProcessId,ExecutablePath,CommandLine)
    if ($client.Count -ne 1 -or -not (Test-TestBackendProcessIdentity -Process $client[0] -JavaPath $Java -ServerDirectory $ServerDir -RuntimeDirectory $TestRuntimeDir -BackendJarPath $JarPath)) {
        throw 'Test platform initialization client identity could not be verified.'
    }

    $characters = [char[]]::new($Password.Length)
    $frame = $null
    $memory = [IntPtr]::Zero
    try {
        $memory = [Runtime.InteropServices.Marshal]::SecureStringToGlobalAllocUnicode($Password)
        [Runtime.InteropServices.Marshal]::Copy($memory,$characters,0,$characters.Length)
        $encoding = [Text.UTF8Encoding]::new($false,$true)
        $length = $encoding.GetByteCount($characters)
        if ($length -lt 8 -or $length -gt 72) { throw 'Test platform initial password length is invalid.' }
        $frame = [byte[]]::new(1 + $length)
        $frame[0] = [byte]$length
        [void]$encoding.GetBytes($characters,0,$characters.Length,$frame,1)
        $Pipe.Write($frame,0,$frame.Length)
    } catch { throw 'Test platform initialization input could not be delivered.' }
    finally {
        if ($memory -ne [IntPtr]::Zero) { [Runtime.InteropServices.Marshal]::ZeroFreeGlobalAllocUnicode($memory) }
        [Array]::Clear($characters,0,$characters.Length)
        if ($null -ne $frame) { [Array]::Clear($frame,0,$frame.Length) }
    }

    $confirmation = [byte[]]::new(1)
    $read = $Pipe.ReadAsync($confirmation,0,1)
    if (-not $read.Wait(90000) -or $read.Result -ne 1 -or $confirmation[0] -ne 1) {
        throw 'Test platform initialization commit could not be confirmed.'
    }
}

function Start-TestRuntimeRedis {
    param([string]$LogDirectory)
    $script=Assert-TestRuntimePath (Join-Path $Root 'scripts/start-redis.ps1') $Root
    $logs=Assert-TestRuntimePath $LogDirectory $TestRuntimeDir
    $null=Assert-TestRuntimePath (Join-Path $logs 'redis-start.log') $logs
    $null=Assert-TestRuntimePath (Join-Path $logs 'redis-start.err.log') $logs
    $nativeShell=Join-Path ([Environment]::GetFolderPath('System')) 'WindowsPowerShell/v1.0/powershell.exe'
    $arguments='/d /c ""'+$nativeShell+'" -NoProfile -NonInteractive -File "'+$script+'" -Environment test >"'+(Join-Path $logs 'redis-start.log')+'" 2>"'+(Join-Path $logs 'redis-start.err.log')+'""'
    $startInfo=New-TestRuntimeChildStartInfo -Arguments $arguments
    $process=$null
    try {
        $process=Start-TestRuntimeChildProcess $startInfo
        if (-not $process.WaitForExit(60000)) {throw 'Fixed test Redis startup did not return within 60 seconds.'}
        if ($process.ExitCode -ne 0) {throw 'Fixed test Redis startup failed; inspect its controlled startup log.'}
    } finally {
        $startInfo.EnvironmentVariables.Clear()
        if ($null -ne $process) {$process.Dispose()}
    }
}

function Get-TestWecomSimulationProcess {
    param([long]$Id,[string]$Executable,[string]$Arguments)
    if ($Id -le 0 -or $Id -gt [uint32]::MaxValue) {throw 'Simulation process identifier is invalid.'}
    $filter='ProcessId = '+$Id.ToString([Globalization.CultureInfo]::InvariantCulture)
    $metadata=@(Get-CimInstance Win32_Process -Filter $filter -Property ProcessId,ExecutablePath,CreationDate -ErrorAction Stop)
    if ($metadata.Count -eq 0) {return $null}
    if ($metadata.Count -ne 1 -or $metadata[0].ProcessId -ne $Id -or $metadata[0].CreationDate -isnot [DateTime] -or
        $metadata[0].ExecutablePath -isnot [string] -or $metadata[0].ExecutablePath -ine $Executable) {throw 'Simulation process metadata is unverified.'}
    $process=@(Get-CimInstance Win32_Process -Filter $filter -Property ProcessId,ExecutablePath,CreationDate,CommandLine -ErrorAction Stop)
    if ($process.Count -ne 1 -or $process[0].ProcessId -ne $Id -or $process[0].CreationDate -ne $metadata[0].CreationDate -or
        $process[0].ExecutablePath -ine $Executable -or -not (Test-TestRuntimeCommandLine $process[0].CommandLine $Executable $Arguments)) {throw 'Simulation process command is unverified.'}
    return $process[0]
}

function Start-TestWecomSimulationProcess {
    param([string]$Executable,[string]$Arguments,[string]$BatchPath,[string]$PidFile)
    $launcher=Start-BatchDetached -BatchPath $BatchPath -KeepLauncher
    try {
        $deadline=(Get-Date).AddSeconds(15)
        do {
            $children=@(Get-CimInstance Win32_Process -Filter ('ParentProcessId = '+$launcher.Id) -Property ProcessId,ExecutablePath,CreationDate -ErrorAction Stop | Where-Object {$_.ExecutablePath -is [string] -and $_.ExecutablePath -ieq $Executable})
            if ($children.Count -gt 1) {throw 'Simulation launcher has ambiguous child processes.'}
            if ($children.Count -eq 1) {
                $process=Get-TestWecomSimulationProcess $children[0].ProcessId $Executable $Arguments
                if ($null -eq $process -or $process.CreationDate -ne $children[0].CreationDate -or $launcher.HasExited) {throw 'Simulation launcher identity changed.'}
                # 探活前记录已核子进程，使未监听或探活失败也能通过固定stop恢复。
                [IO.File]::WriteAllText($PidFile,[string]$process.ProcessId,[Text.Encoding]::ASCII)
                return $process.ProcessId
            }
            if ($launcher.HasExited) {throw 'Simulation process launcher exited without a verified child.'}
            Start-Sleep -Milliseconds 100
        } while ((Get-Date) -lt $deadline)
        throw 'Simulation child process was not verified before timeout.'
    } finally {$launcher.Dispose()}
}

function Get-TestRuntimeFrontendArguments {
    param([string]$RunDirectory, [string]$VitePath)
    return '"' + $VitePath + '" preview --config "' + (Join-Path $RunDirectory 'preview.config.mjs') + '" --configLoader native --mode test --host 127.0.0.1 --port 15173 --strictPort'
}

function Get-TestActiveRuntime {
    param($Pointer, [switch]$ApplicationOnly)
    $pointerPath = Join-Path $TestRuntimeDir 'active-runtime.json'
    if (-not $PSBoundParameters.ContainsKey('Pointer')) {
        if (-not (Test-Path -LiteralPath $pointerPath)) { throw 'No bound test runtime is recorded.' }
        $Pointer = Get-Content -LiteralPath (Assert-TestRuntimePath $pointerPath $TestRuntimeDir) -Raw -Encoding UTF8 | ConvertFrom-Json
    }
    if ($pointer.run -cnotmatch '^SRC-[0-9]{8}-[0-9]{3}-[a-f0-9]{32}$') { throw 'Test runtime record path is invalid.' }
    $runDir = Assert-TestRuntimePath (Join-Path $TestRuntimeDir ('runs/' + $pointer.run)) $TestRuntimeDir
    $recordPath = Join-Path $runDir 'runtime-input.json'
    $record = Read-TestRuntimeBoundJson $recordPath $pointer.sha256
    if ($record.RunDirectory -ine $runDir -or $record.SourceVersion -cnotmatch '^SRC-[0-9]{8}-[0-9]{3}$' -or -not $pointer.run.StartsWith(($record.SourceVersion+'-'),[StringComparison]::Ordinal)) { throw 'Test runtime record is inconsistent.' }
    if ($record.Mode -and $record.Mode -cnotin @('Application','WecomSimulation')) { throw 'Unknown test runtime mode.' }
    if ($record.Mode -ceq 'WecomSimulation') {
        if ($ApplicationOnly) { throw 'Simulation cannot be used as an application restore target.' }
        $restore=Get-TestActiveRuntime -Pointer $record.RestorePointer -ApplicationOnly
        if ($record.RestoreInputs.SourceVersion -cne $restore.SourceVersion -or $record.SourceVersion -cne $restore.SourceVersion -or
            $record.RestoreInputs.BackendReceiptSha256 -ine $restore.BackendReceiptSha256 -or $record.RestoreInputs.FrontendReceiptSha256 -ine $restore.FrontendReceiptSha256 -or
            $record.RestoreInputs.JarSha256 -ine $restore.JarSha256 -or
            [string]$record.RestoreInputs.PrivateFilesRootSha256 -cne [string]$restore.PrivateFilesRootSha256) { throw 'Simulation restore target differs from the captured application.' }
        $files=@{}
        foreach($entry in $record.SimulationFiles) {
            if ($entry.path -cnotmatch '^simulation/(production\.jar|tests\.jar|schema\.sql|input\.json|java\.args|logback\.xml|libraries/[A-Za-z0-9_.+-]+\.jar)$' -or $files.ContainsKey($entry.path)) { throw 'Simulation runtime file set is invalid.' }
            $file=Assert-TestRuntimePath (Join-Path $runDir $entry.path) (Join-Path $runDir 'simulation')
            Assert-TestRuntimeDigest $file $entry.sha256; $files[$entry.path]=$entry.sha256
        }
        foreach($required in @('simulation/production.jar','simulation/tests.jar','simulation/schema.sql','simulation/input.json','simulation/java.args','simulation/logback.xml')) { if (-not $files.ContainsKey($required)) { throw 'Simulation runtime file is missing.' } }
        if ($files['simulation/input.json'] -ine $record.SimulationInputSha256 -or @(Get-TestRuntimeFiles (Join-Path $runDir 'simulation')).Count -ne $files.Count) { throw 'Simulation runtime contains unbound files.' }
        $expected=@(Get-TestWecomSimulationArgumentLines $record); $actual=@(Get-Content -LiteralPath (Join-Path $runDir 'simulation/java.args') -Encoding UTF8)
        if ($actual.Count -ne $expected.Count) {throw 'Simulation argument file is invalid.'}
        for($i=0;$i -lt $expected.Count;$i++) {if($actual[$i] -cne $expected[$i]) {throw 'Simulation argument file contains an unsupported override.'}}
        if ([IO.File]::ReadAllText((Join-Path $runDir 'simulation/logback.xml'),[Text.Encoding]::UTF8) -cne '<configuration><root level="OFF"/></configuration>') {throw 'Simulation framework logging must remain disabled.'}
        foreach($name in $record.SimulationLibraries) {if(-not $files.ContainsKey('simulation/libraries/'+$name)) {throw 'Simulation library is not bound.'}}
    } else {
        Assert-TestRuntimeDigest (Join-Path $runDir 'backend.jar') $record.JarSha256
        if ($record.TenantStructure) {
            Assert-TestRuntimeDigest (Join-Path $runDir 'sql/tenant-table-catalog.json') $record.TenantStructure.CatalogSha256
            Assert-TestRuntimeDigest (Join-Path $runDir 'tenant-native-structure.json') $record.TenantStructure.NativeStructureSha256
        }
    }
    Assert-TestRuntimeDigest (Join-Path $runDir 'preview.config.mjs') $record.PreviewSha256
    if ($record.VitePath -ine $ViteCli) { throw 'Test frontend executable path is unverified.' }
    Assert-TestRuntimeDigest $ViteCli $record.ViteSha256
    $nodePath=Assert-TestRuntimePath $record.NodePath $ToolDirectory
    Assert-TestRuntimeDigest $nodePath $record.NodeSha256
    $null = Assert-TestRuntimePath $record.LogDirectory $runDir
    $artifactNames=@{}
    foreach($artifact in @($record.FrontendArtifacts)) {
        $path=Get-TestRuntimeArtifactPath (Join-Path $runDir 'web') $artifact.path
        if($artifactNames.ContainsKey($artifact.path)) { throw 'Runtime frontend artifact set is ambiguous.' }
        Assert-TestRuntimeDigest $path $artifact.sha256
        if((Get-Item -LiteralPath $path).Length -ne $artifact.bytes) { throw 'Runtime frontend artifact size changed.' }
        $artifactNames[$artifact.path]=$true
    }
    if(-not $artifactNames.ContainsKey('dist/index.html')) { throw 'Runtime frontend artifact set is missing.' }
    $runtimeFiles=@(Get-TestRuntimeFiles (Join-Path $runDir 'web/dist'))
    if($runtimeFiles.Count -ne $artifactNames.Count) { throw 'Runtime frontend contains unbound files.' }
    return $record
}

function Get-TestRuntimeArtifactPath {
    param([string]$WebDirectory,[string]$RelativePath)
    if($RelativePath -cnotmatch '^dist/[^\\:"%!&^<>|\r\n]+$' -or @($RelativePath.Split('/') | Where-Object {$_ -in @('','.','..') -or $_ -cmatch '^\.env($|\.)'}).Count) { throw 'Runtime artifact path is invalid.' }
    return Assert-TestRuntimePath (Join-Path $WebDirectory $RelativePath) (Join-Path $WebDirectory 'dist')
}

function Get-TestRuntimeFiles {
    param([string]$Directory)
    $pending=[Collections.Generic.Stack[string]]::new(); $pending.Push($Directory)
    while($pending.Count) {
        foreach($item in @(Get-ChildItem -LiteralPath $pending.Pop() -Force)) {
            $null=Assert-TestRuntimePath $item.FullName $Directory
            if($item.PSIsContainer) { $pending.Push($item.FullName) } else { $item.FullName }
        }
    }
}

function Assert-TestRuntimeWriteTargets {
    param([string]$RuntimeDirectory,[string]$LogDirectory)
    foreach($name in @('active-runtime.json','backend.pid','frontend.pid')) { $null=Assert-TestRuntimePath (Join-Path $RuntimeDirectory $name) $RuntimeDirectory }
    foreach($name in @('backend.log','backend.err.log','frontend.log','frontend.err.log','backend-app.log')) { $null=Assert-TestRuntimePath (Join-Path $LogDirectory $name) $RuntimeDirectory }
}

function Assert-TestRuntimeProcesses {
    param($Runtime, [switch]$AllowStopped)
    $backendJar = Join-Path $Runtime.RunDirectory 'backend.jar'
    $simulation=$(if($Runtime.Mode -ceq 'WecomSimulation'){$Runtime}else{$null})
    $state = Get-TestBackendState -JavaPath $Java -ServerDirectory $ServerDir -RuntimeDirectory $TestRuntimeDir -BackendJarPath $backendJar -SkipHealthCheck:$AllowStopped -WecomSimulationRuntime $simulation
    if ($state.State -cne 'KnownRunning' -and -not ($AllowStopped -and $state.State -ceq 'Stopped')) { throw 'Test backend identity is unverified.' }
    $listeners = @(Get-NetTCPConnection -State Listen -ErrorAction Stop | Where-Object { $_.LocalPort -eq 15173 })
    $frontId = $null
    if ($listeners.Count -eq 0 -and $AllowStopped) {
        $pidPath = Join-Path $TestRuntimeDir 'frontend.pid'
        if (Test-Path -LiteralPath $pidPath) {
            $pidItem=Get-Item -LiteralPath $pidPath -Force -ErrorAction Stop
            if (($pidItem.Attributes -band ([IO.FileAttributes]::Directory -bor [IO.FileAttributes]::ReparsePoint -bor [IO.FileAttributes]::Device)) -ne 0 -or $pidItem.Length -le 0 -or $pidItem.Length -gt 64) {throw 'Stopped frontend record is invalid.'}
            $pidText = (Get-Content -LiteralPath $pidPath -Raw).Trim()
            if ($pidText -cnotmatch '^[1-9][0-9]{0,9}$') { throw 'Stopped frontend record is unverified.' }
            if (Get-Process -Id ([long]$pidText) -ErrorAction SilentlyContinue) {
                $metadata=@(Get-CimInstance Win32_Process -Filter ('ProcessId = '+[long]$pidText) -Property ProcessId,ExecutablePath,CreationDate -ErrorAction Stop)
                $reused=($metadata.Count -eq 1 -and $metadata[0].ProcessId -eq [long]$pidText -and (Test-TestRuntimeReusedPidRecord $metadata[0] $Runtime.NodePath $pidItem.LastWriteTimeUtc))
                if (-not $reused) {
                    if ($null -eq $simulation) {throw 'Stopped frontend record is unverified.'}
                    $front=@(Get-TestWecomSimulationProcess ([long]$pidText) $Runtime.NodePath (Get-TestRuntimeFrontendArguments $Runtime.RunDirectory $ViteCli))
                    if ($front.Count -ne 1) {throw 'Stopped simulation frontend is unverified.'};$frontId=$front[0].ProcessId
                }
            }
            $pidAfter=Get-Item -LiteralPath $pidPath -Force -ErrorAction Stop
            if ($pidAfter.LastWriteTimeUtc -ne $pidItem.LastWriteTimeUtc -or $pidAfter.Length -ne $pidItem.Length -or $pidAfter.Attributes -ne $pidItem.Attributes) {throw 'Stopped frontend record changed during verification.'}
        }
    } else {
        if ($listeners.Count -ne 1 -or $listeners[0].LocalAddress -cne '127.0.0.1') { throw 'Test frontend listener is unverified.' }
        $pidPath=Join-Path $TestRuntimeDir 'frontend.pid'
        if ($null -ne $simulation -and $AllowStopped -and -not (Test-Path -LiteralPath $pidPath)) {$pidText=[string]$listeners[0].OwningProcess}
        else {$pidText = (Get-Content -LiteralPath $pidPath -Raw).Trim()}
        if ($pidText -cnotmatch '^[1-9][0-9]{0,9}$' -or [long]$pidText -ne $listeners[0].OwningProcess) { throw 'Test frontend owner is unverified.' }
        $front = @(Get-CimInstance Win32_Process -Filter ('ProcessId = ' + [long]$pidText) -Property ExecutablePath,CommandLine,CreationDate,ProcessId -ErrorAction Stop)
        if ($front.Count -ne 1 -or $front[0].ProcessId -ne [long]$pidText -or $front[0].CreationDate -isnot [DateTime] -or $front[0].ExecutablePath -ine $Runtime.NodePath -or
            -not (Test-TestRuntimeCommandLine $front[0].CommandLine $Runtime.NodePath (Get-TestRuntimeFrontendArguments $Runtime.RunDirectory $ViteCli))) { throw 'Test frontend process input is unverified.' }
        $frontId = $front[0].ProcessId
    }
    return [pscustomobject]@{BackendId=$state.OwnerProcessId; BackendCreated=$state.Created; FrontendId=$frontId; FrontendCreated=$(if($frontId){$front[0].CreationDate}else{$null})}
}




# dot-source 只复用校验和进程函数，不触发环境或凭据操作。
if ($MyInvocation.InvocationName -eq '.') { return }
if ($args.Count -or $PackageBackend -or $BootstrapSystemAdmin -or $TemporaryLegacyLocalTestCredential -or $CrossAuthorizationExpirationDate) {
    throw 'This entry only accepts frozen startup inputs and the explicit platform initialization mode.'
}
if ($InitializePlatformAdministrator.IsPresent -ne $PSBoundParameters.ContainsKey('PlatformInitialPassword') -or
    ($InitializePlatformAdministrator -and ($WecomSimulation -or $null -eq $PlatformInitialPassword -or
        $PlatformInitialPassword.Length -lt 8 -or $PlatformInitialPassword.Length -gt 72))) {
    throw 'Test platform initialization requires its explicit mode and an in-process SecureString input.'
}
foreach ($name in [Environment]::GetEnvironmentVariables('Process').Keys) {
    if ($name -match '^(JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS|NODE_OPTIONS|NODE_PATH|SPRING_.*|FMS_.*|MYSQL_PWD|MYSQL_TEST_PASS)$' -and
        $name -cne 'FMS_TEST_DB_CREDENTIAL_STORE' -and
        -not [string]::Equals($name,'FMS_FILES_PRIVATE_ROOT',[StringComparison]::Ordinal)) { throw 'Caller runtime override fields are not accepted.' }
}
$privateFilesRoot = Resolve-TestFilesPrivateRoot ([Environment]::GetEnvironmentVariable('FMS_FILES_PRIVATE_ROOT','Process')) $UploadDir
$privateFilesRootSha256 = ''
if ($privateFilesRoot) {
    if ($WecomSimulation) { throw 'Simulation must not use the application private file root.' }
    $sha = [Security.Cryptography.SHA256]::Create()
    try { $privateFilesRootSha256 = [BitConverter]::ToString($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes($privateFilesRoot))).Replace('-','') }
    finally { $sha.Dispose() }
}
$inputs = Resolve-TestRuntimeInputs -ProjectRoot $Root -Version $SourceVersion -BackendReceipt $BuildReceiptPath -BackendSha256 $BuildReceiptSha256 -WebReceipt $FrontendReceiptPath -WebSha256 $FrontendReceiptSha256
if ($WecomSimulation) {
    if ($UseApprovedTestJwtSigningKey) {throw 'Simulation must not select a real signing-key store.'}
    Assert-TestRuntimeDigest (Join-Path $WebDir 'package-lock.json') $inputs.LockFileSha256
    $simulationInputs=Resolve-TestWecomSimulationInputs $WecomSimulationInputPath $WecomSimulationInputSha256 $inputs
    Start-TestWecomSimulation $inputs $simulationInputs
    exit 0
}
if ($WecomSimulationInputPath -or $WecomSimulationInputSha256) {throw 'Simulation inputs require the explicit -WecomSimulation mode.'}
if (-not $UseApprovedTestJwtSigningKey) { throw '启动 test 后端必须显式选择已批准的 JWT 签名存储。' }
foreach ($tool in @($Java,$Node,$MysqlClient,$ViteCli)) { if (-not (Test-Path -LiteralPath $tool -PathType Leaf)) { throw 'A fixed test runtime tool is unavailable.' } }
$Node=Resolve-TestRuntimeNode $Node $inputs.NodeSha256
Assert-TestRuntimeDigest (Join-Path $WebDir 'package-lock.json') $inputs.LockFileSha256
$backendOnline = Test-TcpPort -HostName '127.0.0.1' -Port 18080
$frontendOnline = Test-TcpPort -HostName '127.0.0.1' -Port 15173
if ($backendOnline -or $frontendOnline) {
    if ($InitializePlatformAdministrator) { throw 'Test platform initialization requires a stopped test application.' }
    $active = Get-TestActiveRuntime
    if ($active.Mode -ceq 'WecomSimulation' -or -not ($backendOnline -and $frontendOnline) -or $active.SourceVersion -cne $SourceVersion -or
        $active.BackendReceiptSha256 -ine $BuildReceiptSha256 -or $active.FrontendReceiptSha256 -ine $FrontendReceiptSha256 -or
        [string]$active.PrivateFilesRootSha256 -cne $privateFilesRootSha256) { throw 'Existing test processes do not match the explicit input set.' }
    $null = Assert-TestRuntimeProcesses $active
    & (Join-Path $PSScriptRoot 'check-test.ps1')
    Write-Host 'TEST_ALREADY_RUNNING'
    exit 0
}
if (Test-Path -LiteralPath (Join-Path $TestRuntimeDir 'active-runtime.json')) {
    $previous=Get-TestActiveRuntime
    if ($previous.Mode -ceq 'WecomSimulation') {
        Assert-TestWecomRestoreInputs $previous.RestoreInputs $inputs
        if ([string]$previous.RestoreInputs.PrivateFilesRootSha256 -cne $privateFilesRootSha256) { throw 'The captured application private file root must be restored exactly.' }
    }
}
$runName = $SourceVersion + '-' + [guid]::NewGuid().ToString('N')
$runDir = Assert-TestRuntimePath (Join-Path $TestRuntimeDir ('runs/' + $runName)) $TestRuntimeDir
$LogDir = Join-Path $runDir 'logs'
Assert-TestRuntimeWriteTargets $TestRuntimeDir $LogDir
$backendState = Get-TestBackendState -JavaPath $Java -ServerDirectory $ServerDir -RuntimeDirectory $TestRuntimeDir -BackendJarPath (Join-Path $runDir 'backend.jar')
if ($backendState.State -cne 'Stopped') { throw 'Test backend is not safely stopped.' }
$frontPidPath = Join-Path $TestRuntimeDir 'frontend.pid'
if (Test-Path -LiteralPath $frontPidPath) {
    $frontPid = (Get-Content -LiteralPath $frontPidPath -Raw).Trim()
    if ($frontPid -cnotmatch '^[1-9][0-9]{0,9}$' -or (Get-Process -Id ([long]$frontPid) -ErrorAction SilentlyContinue)) { throw 'Test frontend is not safely stopped.' }
}
if (-not (Test-TcpPort -HostName '127.0.0.1' -Port 3306)) { throw 'The existing project MySQL instance must be available before test startup.' }
if (Test-Path -LiteralPath $runDir) { throw 'Runtime copy must use a new directory.' }
[IO.Directory]::CreateDirectory($LogDir) | Out-Null
if(-not (Test-TcpPort -HostName '127.0.0.1' -Port 16379)) {
    Start-TestRuntimeRedis $LogDir
}
& (Join-Path $PSScriptRoot 'check-redis.ps1') -Environment test
$null = Assert-TestRuntimePath $LogDir $TestRuntimeDir
$null = Assert-TestRuntimePath $UploadDir $TestRuntimeDir
New-Item -ItemType Directory -Path $runDir,$LogDir,$UploadDir -Force | Out-Null
$runJar = Join-Path $runDir 'backend.jar'
[IO.File]::Copy($inputs.JarPath,$runJar,$false)
Assert-TestRuntimeDigest $runJar $inputs.JarSha256
$utf8 = [Text.UTF8Encoding]::new($false)
$runtimeWeb = Join-Path $runDir 'web'
$previewSha256=New-TestRuntimeWebCopy $inputs $runDir
$tenantStructure = New-TestRuntimeTenantStructure $inputs $runDir
$previewPath = Join-Path $runDir 'preview.config.mjs'
$record = [ordered]@{
    SourceVersion=$SourceVersion; RunDirectory=$runDir; LogDirectory=$LogDir; JarSha256=$inputs.JarSha256
    BackendReceiptSha256=$BuildReceiptSha256; FrontendReceiptSha256=$FrontendReceiptSha256
    SourcePreviewSha256=$inputs.PreviewSha256; PreviewSha256=$previewSha256
    VitePath=$ViteCli; ViteSha256=(Get-FileHash -LiteralPath $ViteCli -Algorithm SHA256).Hash
    NodePath=$Node; NodeSha256=$inputs.NodeSha256
    FrontendArtifacts=@($inputs.Artifacts)
}
if ($privateFilesRootSha256) { $record['PrivateFilesRootSha256']=$privateFilesRootSha256 }
if ($tenantStructure) { $record['TenantStructure']=$tenantStructure }
$recordPath = Join-Path $runDir 'runtime-input.json'
[IO.File]::WriteAllText($recordPath,($record | ConvertTo-Json -Depth 6),$utf8)
$pointer = @{run=$runName; sha256=(Get-FileHash -LiteralPath $recordPath -Algorithm SHA256).Hash}
[IO.File]::WriteAllText((Join-Path $TestRuntimeDir 'active-runtime.json'),($pointer | ConvertTo-Json),$utf8)
$backendCmd = Join-Path $runDir 'run-backend-test.cmd'
$frontendCmd = Join-Path $runDir 'run-frontend-test.cmd'
$backendCommand = '"' + $Java + '" ' + (Get-TestRuntimeBackendArguments $runJar) + ' > "' + (Join-Path $LogDir 'backend.log') + '" 2> "' + (Join-Path $LogDir 'backend.err.log') + '"'
$frontendCommand = '"' + $Node + '" ' + (Get-TestRuntimeFrontendArguments $runDir $ViteCli) + ' > "' + (Join-Path $LogDir 'frontend.log') + '" 2> "' + (Join-Path $LogDir 'frontend.err.log') + '"'
[IO.File]::WriteAllLines($backendCmd,@('@echo off','chcp 65001 > nul',('cd /d "' + $runDir + '"'),$backendCommand),$utf8)
[IO.File]::WriteAllLines($frontendCmd,@('@echo off','chcp 65001 > nul',('cd /d "' + $runtimeWeb + '"'),$frontendCommand),$utf8)
$credentials=$null; $signing=$null; $external=$null; $childEnvironment=@{}; $platformPipe=$null
try {
    $storePath = [IO.Path]::GetFullPath((Get-TestDatabaseCredentialStorePath))
    if ($storePath.StartsWith(([IO.Path]::GetFullPath($Root).TrimEnd('\')+'\'),[StringComparison]::OrdinalIgnoreCase)) { throw 'Test credentials must remain outside the project.' }
    $credentials = Get-TestDatabaseCredentialStore -Path $storePath
    $null = Invoke-MySqlScript -Username $credentials.ApplicationUser -Password $credentials.ApplicationPassword -Sql 'USE finance_test; SELECT 1;'
    $signing = Get-TestJwtSigningKeyFromFile -StorePath (Get-TestJwtSigningKeyStorePath)
    $external = Get-ExternalSigningMasterKey
    $childEnvironment = @{
        FMS_TEST_DB_URL='jdbc:mysql://127.0.0.1:3306/finance_test?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai'
        FMS_TEST_DB_USERNAME=$credentials.ApplicationUser; FMS_TEST_DB_PASSWORD=$credentials.ApplicationPassword
        FMS_TEST_UPLOAD_DIR=$UploadDir; FMS_TEST_LOG_FILE=(Join-Path $LogDir 'backend-app.log'); FMS_EXTERNAL_SIGNING_MASTER_KEY=$external
    }
    if ($tenantStructure) {
        $childEnvironment['FMS_TENANT_CATALOG_SHA256']=$tenantStructure.CatalogSha256
        $childEnvironment['FMS_TENANT_NATIVE_STRUCTURE_SHA256']=$tenantStructure.NativeStructureSha256
    }
    Add-TestFundKeyEnvironment -ChildEnvironment $childEnvironment -ExternalSigningKey $external
    if ($InitializePlatformAdministrator) {
        $pipeName = 'fms-test-platform-init-' + [guid]::NewGuid().ToString('N')
        $platformPipe = New-TestPlatformPasswordPipe -Name $pipeName
        $childEnvironment['FMS_PLATFORM_INITIALIZATION_ENABLED']='true'
        $childEnvironment['FMS_TEST_PLATFORM_INITIALIZATION_PIPE']=$pipeName
    }
    if ($privateFilesRoot) {
        $childEnvironment['FMS_FILES_PRIVATE_ROOT'] = Resolve-TestFilesPrivateRoot $privateFilesRoot $UploadDir
    }
    Start-BatchDetached -Title 'fms-backend-test' -BatchPath $backendCmd -SigningMaterial $signing -ChildEnvironment $childEnvironment
    if ($null -ne $platformPipe) { Send-TestPlatformPassword -Pipe $platformPipe -Password $PlatformInitialPassword -JarPath $runJar }
} finally {
    if ($null -ne $platformPipe) { $platformPipe.Dispose() }
    [void]$PSBoundParameters.Remove('PlatformInitialPassword')
    $PlatformInitialPassword=$null
    $credentials=$null; $signing=$null; $external=$null; $childEnvironment.Clear()
}
Wait-HttpOk -Uri 'http://127.0.0.1:18080/api/v1/health' -TimeoutSeconds 90
$owner = @(Get-NetTCPConnection -LocalPort 18080 -State Listen -ErrorAction Stop | Select-Object -ExpandProperty OwningProcess -Unique)
if ($owner.Count -ne 1) { throw 'Backend listener owner is ambiguous.' }
[IO.File]::WriteAllText((Join-Path $TestRuntimeDir 'backend.pid'),[string]$owner[0],[Text.Encoding]::ASCII)
Start-BatchDetached -Title 'fms-frontend-test' -BatchPath $frontendCmd
Wait-HttpOk -Uri 'http://127.0.0.1:15173/login' -TimeoutSeconds 60
$owner = @(Get-NetTCPConnection -LocalPort 15173 -State Listen -ErrorAction Stop | Select-Object -ExpandProperty OwningProcess -Unique)
if ($owner.Count -ne 1) { throw 'Frontend listener owner is ambiguous.' }
[IO.File]::WriteAllText((Join-Path $TestRuntimeDir 'frontend.pid'),[string]$owner[0],[Text.Encoding]::ASCII)
& (Join-Path $PSScriptRoot 'check-test.ps1')
Write-Host 'TEST_START_OK'
