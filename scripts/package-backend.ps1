param(
    [string]$SourceVersion,
    [string]$CrossTenantPermissionSemanticsVersion,
    [string]$CrossTenantReleaseId,
    [string]$CrossTenantDirectoryRevision
)
$ErrorActionPreference = "Stop"

if ($args.Count -or $SourceVersion -cnotmatch '^SRC-[0-9]{8}-[0-9]{3}$') { throw "A frozen SourceVersion is required" }
$CrossTenantMetadata = @($CrossTenantPermissionSemanticsVersion, $CrossTenantReleaseId, $CrossTenantDirectoryRevision)
$HasCrossTenantMetadata = @($CrossTenantMetadata | Where-Object { -not [string]::IsNullOrWhiteSpace($_) }).Count -gt 0
if ($HasCrossTenantMetadata -and (
    $CrossTenantPermissionSemanticsVersion -cne 'V11-1' -or
    $CrossTenantReleaseId -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._:-]{0,255}$' -or
    $CrossTenantDirectoryRevision -cnotmatch '^[A-Za-z0-9][A-Za-z0-9._:-]{0,255}$')) {
    throw "Cross-tenant publication requires all three valid release metadata values"
}

$Root = [IO.Path]::GetFullPath((Split-Path -Parent $PSScriptRoot))
$Maven = "F:\deve_env\apache-maven-3.9.9\bin\mvn.cmd"
$Repository = Join-Path $Root ".m2/repository"
$BuildRoot = Join-Path $Root "tests/tmp"
$VersionRoot = Join-Path $Root ".local-versions/01-17"
$VersionDirectory = Join-Path $VersionRoot "versions/$SourceVersion"
$ArchiveTool = Join-Path $PSScriptRoot "archive-source-version.py"

function Assert-RegularPath([string]$Path) {
    $Ancestor = [IO.Path]::GetFullPath($Path)
    while ($Ancestor) {
        if (Test-Path -LiteralPath $Ancestor) {
            $Item = Get-Item -LiteralPath $Ancestor -Force
            if ($Item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Input or output crosses a reparse point" }
        }
        $Ancestor = [IO.Path]::GetDirectoryName($Ancestor)
    }
}

if (-not (Test-Path $Maven)) {
    throw "Maven not found: $Maven"
}
foreach ($Name in @("MAVEN_ARGS", "MAVEN_OPTS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")) {
    if (-not [string]::IsNullOrEmpty([Environment]::GetEnvironmentVariable($Name, "Process"))) {
        throw "Unsupported build environment field: $Name"
    }
}

$ManifestHandle = $null
$ArchiveHandle = $null
$LocationPushed = $false
$PreviousSkipRc = [Environment]::GetEnvironmentVariable("MAVEN_SKIP_RC", "Process")
$PreviousBaseDir = [Environment]::GetEnvironmentVariable("MAVEN_BASEDIR", "Process")
try {
Assert-RegularPath $VersionDirectory
$ManifestPath = Join-Path $VersionDirectory "source-manifest.json"
$ArchivePath = Join-Path $VersionDirectory "source.zip"
Assert-RegularPath $ManifestPath
Assert-RegularPath $ArchivePath
$ManifestHandle = [IO.File]::Open($ManifestPath, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::Read)
$ArchiveHandle = [IO.File]::Open($ArchivePath, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::Read)
$Reader = [IO.StreamReader]::new($ManifestHandle, [Text.Encoding]::UTF8, $true, 4096, $true)
try { $Manifest = $Reader.ReadToEnd() | ConvertFrom-Json } finally { $Reader.Dispose() }
$Protected = Get-Content -LiteralPath (Join-Path $Root "docs-dev/test-evidence/01-17-batch01-20261102/DOC-01-current-adoption-candidate.json") -Raw -Encoding UTF8 | ConvertFrom-Json
$ProtectedPaths = @($Protected.excludedProtected | ForEach-Object { $_.path.Replace('\', '/') })
if ($ProtectedPaths.Count -ne 35) { throw "Protected input boundary is incomplete" }
$Names = @($Manifest.files | ForEach-Object { $_.path.Replace('\', '/') })
foreach ($Name in $Names) {
    if ($ProtectedPaths -contains $Name -or $Name -match '(^|/)\.mvn(/|$)') { throw "Frozen source contains an unsupported input" }
}
$SupportedBuild = @{
    "fms-server/pom.xml" = "7D405F259C7CA0D5AAB520BE49CE58BC3C9546D190B4993479B2E3A1E8E802B7"
    "scripts/maven-public-settings.xml" = "8FD3BD730E2D8A7F0CFA27D71B0A1B609E12876EA2800DF47F3ABCD3A0A9453E"
}
foreach ($Required in $SupportedBuild.Keys) {
    $Entry = @($Manifest.files | Where-Object { $_.path -ceq $Required })
    if ($Entry.Count -ne 1 -or $Entry[0].sha256 -ne $SupportedBuild[$Required]) { throw "Frozen build input is missing or unsupported: $Required" }
}
& python -X utf8 $ArchiveTool --root $Root verify --version $SourceVersion
if ($LASTEXITCODE -ne 0) { throw "Frozen source verification failed" }
$CheckId = "backend-package-" + [guid]::NewGuid().ToString("N")
& python -X utf8 $ArchiveTool --root $Root extract --version $SourceVersion --check-id $CheckId
if ($LASTEXITCODE -ne 0) { throw "Frozen source extraction failed" }
$SourceDirectory = Join-Path $VersionRoot "checks/$SourceVersion/$CheckId"
$ServerDir = Join-Path $SourceDirectory "fms-server"
$Settings = Join-Path $SourceDirectory "scripts/maven-public-settings.xml"

# The fixed build supports this reviewed single-module POM and public settings; changing either requires updating build support.
$PomSha256 = (Get-FileHash -LiteralPath (Join-Path $ServerDir "pom.xml") -Algorithm SHA256).Hash
$SettingsSha256 = (Get-FileHash -LiteralPath $Settings -Algorithm SHA256).Hash
if ($PomSha256 -cne $SupportedBuild["fms-server/pom.xml"] -or
    $SettingsSha256 -cne $SupportedBuild["scripts/maven-public-settings.xml"]) {
    throw "Frozen POM or public settings are not supported by this fixed build"
}
$SourceBinding = @{ sourceVersion = $SourceVersion; manifestSha256 = (Get-FileHash -LiteralPath $ManifestPath -Algorithm SHA256).Hash;
    archiveSha256 = (Get-FileHash -LiteralPath $ArchivePath -Algorithm SHA256).Hash; checkId = $CheckId }

$Ancestor = $BuildRoot
while ($Ancestor) {
    if (Test-Path -LiteralPath $Ancestor) {
        $Item = Get-Item -LiteralPath $Ancestor -Force
        if (-not $Item.PSIsContainer -or ($Item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw "Build output ancestor is not a regular directory: $Ancestor"
        }
    }
    $Ancestor = [IO.Path]::GetDirectoryName($Ancestor)
}
foreach ($Path in @((Join-Path $Root "tests"), $BuildRoot)) {
    if (-not (Test-Path -LiteralPath $Path)) {
        New-Item -ItemType Directory -Path $Path -ErrorAction Stop | Out-Null
    }
}
$BuildDirectory = [IO.Path]::GetFullPath((Join-Path $BuildRoot ("backend-package-" + [guid]::NewGuid().ToString("N"))))
if (-not $BuildDirectory.StartsWith(($BuildRoot + [IO.Path]::DirectorySeparatorChar), [StringComparison]::OrdinalIgnoreCase) -or
    (Test-Path -LiteralPath $BuildDirectory)) { throw "Build directory must be new and inside tests/tmp" }
New-Item -ItemType Directory -Path $BuildDirectory -ErrorAction Stop | Out-Null
$NewDirectory = Get-Item -LiteralPath $BuildDirectory -Force
if (($NewDirectory.Attributes -band [IO.FileAttributes]::ReparsePoint) -or
    @(Get-ChildItem -LiteralPath $BuildDirectory -Force).Count -ne 0) { throw "Build directory must be regular and empty" }
Write-Output "BACKEND_BUILD_DIRECTORY=$BuildDirectory"

Push-Location $ServerDir
$LocationPushed = $true
    [Environment]::SetEnvironmentVariable("MAVEN_SKIP_RC", "1", "Process")
    [Environment]::SetEnvironmentVariable("MAVEN_BASEDIR", $ServerDir, "Process")
    $MavenArguments = @("-s", $Settings, "-gs", $Settings, "--offline", "--show-version", "-Dmaven.repo.local=$Repository", "-Dfinance.build.directory=$BuildDirectory", "-Dmaven.test.skip=true", "package")
    if ($HasCrossTenantMetadata) {
        $MavenArguments += @(
            "-Dfinance.crossTenantPermissionSemanticsVersion=$CrossTenantPermissionSemanticsVersion",
            "-Dfinance.crossTenantReleaseId=$CrossTenantReleaseId",
            "-Dfinance.crossTenantDirectoryRevision=$CrossTenantDirectoryRevision"
        )
    }
    & $Maven @MavenArguments
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    $Packages = @(Get-ChildItem -LiteralPath $BuildDirectory -Filter "*.jar" -File)
    if ($Packages.Count -ne 1) { throw "Expected exactly one backend package in the new build directory" }
    $Receipt = @{ source = $SourceBinding; buildScriptSha256 = (Get-FileHash -LiteralPath $PSCommandPath -Algorithm SHA256).Hash;
        archiveToolSha256 = (Get-FileHash -LiteralPath $ArchiveTool -Algorithm SHA256).Hash; mavenPath = $Maven;
        mavenSha256 = (Get-FileHash -LiteralPath $Maven -Algorithm SHA256).Hash; pomSha256 = $PomSha256; settingsSha256 = $SettingsSha256;
        commandArguments = $MavenArguments; workingDirectory = $ServerDir;
        package = $Packages[0].FullName; packageSha256 = (Get-FileHash -LiteralPath $Packages[0].FullName -Algorithm SHA256).Hash;
        applicationStarted = $false; runtimeReady = $false }
    [IO.File]::WriteAllText((Join-Path $BuildDirectory "build-receipt.json"), ($Receipt | ConvertTo-Json -Depth 5), [Text.UTF8Encoding]::new($false))
    Write-Output "BACKEND_PACKAGE=$($Packages[0].FullName)"
} finally {
    try {
        [Environment]::SetEnvironmentVariable("MAVEN_SKIP_RC", $PreviousSkipRc, "Process")
    } finally {
        try {
            [Environment]::SetEnvironmentVariable("MAVEN_BASEDIR", $PreviousBaseDir, "Process")
        } finally {
            if ($LocationPushed) { Pop-Location }
            if ($ArchiveHandle) { $ArchiveHandle.Dispose() }
            if ($ManifestHandle) { $ManifestHandle.Dispose() }
        }
    }
}
