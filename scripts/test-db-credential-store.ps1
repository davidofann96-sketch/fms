$ErrorActionPreference = "Stop"

function Assert-TestPrivateDirectoryParent {
    param([Parameter(Mandatory = $true)][string]$Directory)

    $currentSid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    $trustedInstallerSid = [Security.Principal.NTAccount]::new('NT SERVICE', 'TrustedInstaller').Translate([Security.Principal.SecurityIdentifier]).Value
    $trusted = @($currentSid, 'S-1-5-18', 'S-1-5-32-544', $trustedInstallerSid)
    $control = [Security.AccessControl.FileSystemRights]::Delete `
        -bor [Security.AccessControl.FileSystemRights]::DeleteSubdirectoriesAndFiles `
        -bor [Security.AccessControl.FileSystemRights]::ChangePermissions `
        -bor [Security.AccessControl.FileSystemRights]::TakeOwnership `
        -bor [Security.AccessControl.FileSystemRights]::WriteAttributes `
        -bor [Security.AccessControl.FileSystemRights]::WriteExtendedAttributes
    $item = Get-Item -LiteralPath $Directory -Force -ErrorAction Stop
    $directParent = $true
    while ($null -ne $item) {
        if (-not ($item.Attributes -band [IO.FileAttributes]::Directory) -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw 'Private directory parent chain is invalid.'
        }
        $acl = Get-Acl -LiteralPath $item.FullName
        $mask = $control
        if ($directParent) {
            $mask = $mask -bor [Security.AccessControl.FileSystemRights]::CreateFiles `
                -bor [Security.AccessControl.FileSystemRights]::CreateDirectories
        }
        $unsafe = @($acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]) | Where-Object {
            $_.AccessControlType -eq 'Allow' `
                -and (-not ($_.PropagationFlags -band [Security.AccessControl.PropagationFlags]::InheritOnly) `
                    -or ($directParent -and ($_.InheritanceFlags -band [Security.AccessControl.InheritanceFlags]::ContainerInherit))) `
                -and ($_.FileSystemRights -band $mask) -and $_.IdentityReference.Value -notin $trusted
        })
        if ($acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -notin $trusted -or $unsafe.Count) {
            throw 'Private directory parent permissions are unsafe.'
        }
        $directParent = $false
        $item = $item.Parent
    }
}

function Assert-TestPrivateClientDirectory {
    param([string]$Directory)
    $item = Get-Item -LiteralPath $Directory -Force -ErrorAction Stop
    if (-not ($item.Attributes -band [IO.FileAttributes]::Directory) -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -or $null -eq $item.Parent) { throw 'Private client directory is invalid.' }
    Assert-TestPrivateDirectoryParent -Directory $item.Parent.FullName
    $acl = Get-Acl -LiteralPath $Directory
    $sid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    $rules = @($acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]))
    if (-not $acl.AreAccessRulesProtected -or $acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -cne $sid -or $rules.Count -ne 2 -or @($rules | Where-Object {
        $_.IdentityReference.Value -notin @($sid, 'S-1-5-18') -or $_.AccessControlType -ne 'Allow' -or $_.FileSystemRights -ne 'FullControl' -or $_.IsInherited
    }).Count -or @($rules | Select-Object -ExpandProperty IdentityReference -Unique).Count -ne 2) { throw 'Private client directory permissions are invalid.' }
}

function New-TestPrivateClientDirectory {
    $parent = [Environment]::GetFolderPath('UserProfile')
    Assert-TestPrivateDirectoryParent -Directory $parent
    $directory = Join-Path $parent ('finance-system-1.0-mysql-client-' + [Guid]::NewGuid().ToString('N'))
    if (Test-Path -LiteralPath $directory) { throw 'Private client directory already exists.' }
    [void][IO.Directory]::CreateDirectory($directory)
    if (@(Get-ChildItem -LiteralPath $directory -Force -ErrorAction Stop).Count) { throw 'Private client directory is not empty.' }
    $acl = [Security.AccessControl.DirectorySecurity]::new()
    $acl.SetAccessRuleProtection($true, $false)
    $currentSid = [Security.Principal.WindowsIdentity]::GetCurrent().User
    $acl.SetOwner($currentSid)
    foreach ($sid in @($currentSid, [Security.Principal.SecurityIdentifier]::new('S-1-5-18'))) {
        $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($sid, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow'))
    }
    Set-Acl -LiteralPath $directory -AclObject $acl
    Assert-TestPrivateClientDirectory -Directory $directory
    return $directory
}

function Set-TestMySqlClientIsolation {
    param([Diagnostics.ProcessStartInfo]$Start)
    $directory = New-TestPrivateClientDirectory
    $loginFile = Join-Path $directory ('unused-login-' + [Guid]::NewGuid().ToString('N') + '.cnf')
    if (Test-Path -LiteralPath $loginFile) { throw 'Isolated login path already exists.' }
    $Start.Arguments = '--no-defaults ' + $Start.Arguments
    $Start.EnvironmentVariables['MYSQL_TEST_LOGIN_FILE'] = $loginFile
    return $directory
}

function Close-TestMySqlClientProcess {
    param([Parameter(Mandatory = $true)]$Process, [bool]$Started)

    try {
        if ($Started -and -not $Process.HasExited) {
            $Process.Kill()
            if (-not $Process.WaitForExit(5000)) { throw 'Unable to stop the test MySQL client.' }
        }
    } finally {
        [void]$Process.StartInfo.EnvironmentVariables.Remove('MYSQL_PWD')
        $Process.Dispose()
    }
}

function Remove-TestPrivateClientDirectory {
    param([string]$Directory)
    if (-not $Directory) { return }
    if ([IO.Path]::GetDirectoryName($Directory) -cne [Environment]::GetFolderPath('UserProfile') -or [IO.Path]::GetFileName($Directory) -cnotmatch '^finance-system-1\.0-mysql-client-[a-f0-9]{32}$') { throw 'Unexpected private client directory.' }
    Assert-TestPrivateClientDirectory -Directory $Directory
    if (@(Get-ChildItem -LiteralPath $Directory -Force -ErrorAction Stop).Count -eq 0) { [IO.Directory]::Delete($Directory, $false) }
}

function Get-TestDatabaseCredentialStorePath {
    $localData = [Environment]::GetFolderPath([Environment+SpecialFolder]::LocalApplicationData)
    if ([string]::IsNullOrWhiteSpace($localData)) {
        throw "Windows LocalApplicationData is unavailable."
    }
    $localData = [IO.Path]::GetFullPath($localData).TrimEnd('\', '/')
    $normal = Join-Path $localData 'FMS\finance-system-1.0'
    $packaged = Join-Path $localData 'Packages\OpenAI.Codex_2p2nqsd0c76g0\LocalCache\Local\FMS\finance-system-1.0'
    $readMetadata = {
        param([string]$Path)
        try { return Get-Item -LiteralPath $Path -Force -ErrorAction Stop }
        catch [System.Management.Automation.ItemNotFoundException] { return $null }
        catch { throw 'Unable to inspect project credential storage.' }
    }
    foreach ($directory in @($normal, $packaged)) {
        $ancestor = $directory
        while ($ancestor) {
            $item = & $readMetadata $ancestor
            if ($item -and (-not $item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint))) {
                throw 'Project credential storage directory is invalid.'
            }
            $ancestor = Split-Path -Parent $ancestor
        }
        $present = $false
        foreach ($name in @('test-db-credentials.dat', 'mysql-admin-credentials.dat')) {
            $item = & $readMetadata (Join-Path $directory $name)
            if ($null -eq $item) { continue }
            if ($item.PSIsContainer -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
                throw 'Project credential storage file is invalid.'
            }
            $present = $true
        }
        # 两份存储属于同一目录；不得因其中一份缺失或后续读取失败混用另一套。
        if ($present) { return Join-Path $directory 'test-db-credentials.dat' }
    }
    return Join-Path $normal 'test-db-credentials.dat'
}

function Save-TestDatabaseCredentialStore {
    param(
        [Parameter(Mandatory = $true)][string]$Path,
        [Parameter(Mandatory = $true)][hashtable]$Credentials
    )

    $required = @(
        "ApplicationUser",
        "ApplicationPassword"
    )
    foreach ($name in $required) {
        if (-not $Credentials.ContainsKey($name) -or [string]::IsNullOrWhiteSpace([string]$Credentials[$name])) {
            throw "Test database credential store field is missing: $name"
        }
    }
    Assert-TestDatabaseCredentialAccountNames -Credentials $Credentials

    Add-Type -AssemblyName System.Security
    $directory = Split-Path -Parent $Path
    if ([string]::IsNullOrWhiteSpace($directory)) {
        throw "Test database credential store requires an absolute parent directory."
    }
    New-Item -ItemType Directory -Force -Path $directory | Out-Null

    $payload = [ordered]@{}
    foreach ($name in $required) {
        $payload[$name] = [string]$Credentials[$name]
    }
    $json = $payload | ConvertTo-Json -Compress
    $plainBytes = [Text.Encoding]::UTF8.GetBytes($json)
    $entropy = [Text.Encoding]::UTF8.GetBytes("FMS finance-system-1.0 test database credentials v1")
    $protectedBytes = [Security.Cryptography.ProtectedData]::Protect(
        $plainBytes,
        $entropy,
        [Security.Cryptography.DataProtectionScope]::CurrentUser
    )
    $temporaryPath = Join-Path $directory ("test-db-credentials-{0}.tmp" -f [Guid]::NewGuid().ToString("N"))
    try {
        [IO.File]::WriteAllText(
            $temporaryPath,
            [Convert]::ToBase64String($protectedBytes),
            [Text.UTF8Encoding]::new($false)
        )
        Move-Item -LiteralPath $temporaryPath -Destination $Path -Force
        Set-TestDatabaseCredentialStoreAcl -Path $Path
    } finally {
        Remove-Item -LiteralPath $temporaryPath -Force -ErrorAction SilentlyContinue
        $json = $null
        $plainBytes = $null
        $protectedBytes = $null
    }
}

function Get-TestDatabaseCredentialStore {
    param([Parameter(Mandatory = $true)][string]$Path)

    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw "Test database credential store is unavailable."
    }
    Add-Type -AssemblyName System.Security
    try {
        $encoded = [IO.File]::ReadAllText($Path, [Text.Encoding]::UTF8)
        $protectedBytes = [Convert]::FromBase64String($encoded)
        $entropy = [Text.Encoding]::UTF8.GetBytes("FMS finance-system-1.0 test database credentials v1")
        $plainBytes = [Security.Cryptography.ProtectedData]::Unprotect(
            $protectedBytes,
            $entropy,
            [Security.Cryptography.DataProtectionScope]::CurrentUser
        )
        $payload = [Text.Encoding]::UTF8.GetString($plainBytes) | ConvertFrom-Json
    } catch {
        throw "Test database credential store cannot be decrypted by the current Windows user."
    } finally {
        $encoded = $null
        $protectedBytes = $null
        $plainBytes = $null
    }

    $required = @(
        "ApplicationUser",
        "ApplicationPassword"
    )
    foreach ($name in $required) {
        if ([string]::IsNullOrWhiteSpace([string]$payload.$name)) {
            throw "Test database credential store is incomplete."
        }
    }
    Assert-TestDatabaseCredentialAccountNames -Credentials @{
        ApplicationUser = [string]$payload.ApplicationUser
    }
    return $payload
}

function Assert-TestDatabaseCredentialAccountNames {
    param([Parameter(Mandatory = $true)]$Credentials)

    $expected = @{ ApplicationUser = "fms_test_app" }
    foreach ($name in $expected.Keys) {
        if ([string]$Credentials[$name] -ne $expected[$name]) {
            throw "The credential store only accepts fixed test-only accounts."
        }
    }
}

function Set-TestDatabaseRuntimeEnvironment {
    param([Parameter(Mandatory = $true)]$Credentials)

    Assert-TestDatabaseCredentialAccountNames -Credentials @{
        ApplicationUser = [string]$Credentials.ApplicationUser
    }
    $requiredSecrets = @([string]$Credentials.ApplicationPassword)
    if (@($requiredSecrets | Where-Object { [string]::IsNullOrWhiteSpace($_) }).Count -gt 0) {
        throw "Test database credential store is incomplete."
    }

    $jdbcUrl = "jdbc:mysql://127.0.0.1:3306/finance_test?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"
    [Environment]::SetEnvironmentVariable("MYSQL_TEST_URL", $jdbcUrl, "Process")
    [Environment]::SetEnvironmentVariable("MYSQL_TEST_USER", [string]$Credentials.ApplicationUser, "Process")
    [Environment]::SetEnvironmentVariable("MYSQL_TEST_PASS", [string]$Credentials.ApplicationPassword, "Process")
    foreach ($name in @(
        "FMS_TEST_AUDIT_URL",
        "FMS_TEST_AUDIT_USER",
        "FMS_TEST_AUDIT_PASS",
        "FMS_TEST_AUDIT_ARCHIVE_URL",
        "FMS_TEST_AUDIT_ARCHIVE_USER",
        "FMS_TEST_AUDIT_ARCHIVE_PASS"
    )) {
        [Environment]::SetEnvironmentVariable($name, $null, "Process")
    }
}

function Set-TestDatabaseCredentialStoreAcl {
    param([Parameter(Mandatory = $true)][string]$Path)

    $currentSid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    & icacls.exe $Path "/inheritance:r" "/grant:r" "*$currentSid`:(F)" "*S-1-5-18:(F)" 1>$null 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw "Unable to restrict the test database credential store ACL."
    }
}

# Only fixed local maintenance/backup scripts use the separately rotated admin store.
function Get-LocalMySqlAdminSecret {
    $storePath = Join-Path (Split-Path -Parent (Get-TestDatabaseCredentialStorePath)) 'mysql-admin-credentials.dat'
    Add-Type -AssemblyName System.Security
    $entropy = [Text.Encoding]::UTF8.GetBytes('FMS local MySQL admin credential v1')
    $bytes = [Security.Cryptography.ProtectedData]::Unprotect(
        [Convert]::FromBase64String([IO.File]::ReadAllText($storePath, [Text.Encoding]::UTF8)),
        $entropy, [Security.Cryptography.DataProtectionScope]::CurrentUser)
    try { return [Text.Encoding]::UTF8.GetString($bytes) }
    finally { [Array]::Clear($bytes, 0, $bytes.Length) }
}
