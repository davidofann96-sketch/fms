$ErrorActionPreference = "Stop"

$script:ExternalSigningProjectRoot = [IO.Path]::GetFullPath((Split-Path -Parent $PSScriptRoot)).TrimEnd('\')
$script:ExternalSigningEntropy = [Text.Encoding]::UTF8.GetBytes(
    "finance-system-1.0:test:external-signing-master-key:v1"
)
Add-Type -AssemblyName System.Security

function Get-ExternalSigningMasterKeyStorePath {
    $localAppData = [Environment]::GetFolderPath([Environment+SpecialFolder]::LocalApplicationData)
    if ([string]::IsNullOrWhiteSpace($localAppData)) {
        throw "Local application data directory is unavailable."
    }
    return Join-Path $localAppData "FinanceSystem\test-secrets\external-signing-master-key.dpapi"
}

function Resolve-ExternalSigningMasterKeyStorePath {
    param([string]$Path)

    $candidate = if ([string]::IsNullOrWhiteSpace($Path)) {
        Get-ExternalSigningMasterKeyStorePath
    } else {
        $Path
    }
    $resolved = [IO.Path]::GetFullPath($candidate)
    $projectPrefix = $script:ExternalSigningProjectRoot + '\'
    if ($resolved.Equals($script:ExternalSigningProjectRoot, [StringComparison]::OrdinalIgnoreCase) -or
        $resolved.StartsWith($projectPrefix, [StringComparison]::OrdinalIgnoreCase)) {
        throw "External signing master key store must remain outside the project root."
    }
    return $resolved
}

function Set-ExternalSigningMasterKeyStoreAcl {
    param([Parameter(Mandatory = $true)][string]$Path)

    $currentSid = [Security.Principal.WindowsIdentity]::GetCurrent().User.Value
    & icacls.exe $Path "/inheritance:r" "/grant:r" "*$currentSid`:(F)" "*S-1-5-18:(F)" "*S-1-5-32-544:(F)" 1>$null 2>$null
    if ($LASTEXITCODE -ne 0) {
        throw "Unable to restrict the external signing master key store ACL."
    }
}

function Assert-ExternalSigningMasterKeyStoreAcl {
    param([Parameter(Mandatory = $true)][string]$Path)

    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $fileInfo = [IO.FileInfo]::new($Path)
    $aclExtensions = "System.IO.FileSystemAclExtensions" -as [type]
    if ($null -eq $aclExtensions) {
        try {
            Add-Type -AssemblyName System.IO.FileSystem.AccessControl
            $aclExtensions = "System.IO.FileSystemAclExtensions" -as [type]
        } catch {
            $aclExtensions = $null
        }
    }
    if ($null -ne $aclExtensions) {
        $acl = $aclExtensions::GetAccessControl($fileInfo)
    } elseif ($fileInfo.PSObject.Methods.Name -contains "GetAccessControl") {
        $acl = $fileInfo.GetAccessControl()
    } else {
        throw "External signing master key store ACL cannot be inspected."
    }
    $currentUserCanRead = $false
    foreach ($rule in $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
        if ($rule.AccessControlType -ne [Security.AccessControl.AccessControlType]::Allow) {
            continue
        }
        if ($rule.IdentityReference -eq $identity.User -and
            (($rule.FileSystemRights -band [Security.AccessControl.FileSystemRights]::Read) -ne 0)) {
            $currentUserCanRead = $true
        }
        if ($rule.IdentityReference.Value -in @("S-1-1-0", "S-1-5-11", "S-1-5-32-545") -and
            (($rule.FileSystemRights -band [Security.AccessControl.FileSystemRights]::Read) -ne 0)) {
            throw "External signing master key store ACL grants broad read access."
        }
    }
    if (-not $currentUserCanRead) {
        throw "Current Windows user cannot read the external signing master key store."
    }
}

function Initialize-ExternalSigningMasterKeyStore {
    param([string]$Path)

    $resolved = Resolve-ExternalSigningMasterKeyStorePath -Path $Path
    if (Test-Path -LiteralPath $resolved) {
        $null = Get-ExternalSigningMasterKey -Path $resolved
        return
    }

    $directory = Split-Path -Parent $resolved
    if (-not (Test-Path -LiteralPath $directory)) {
        $null = New-Item -ItemType Directory -Path $directory -Force
    }

    $plain = New-Object byte[] 32
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    $random.GetBytes($plain)
    try {
        $protected = [Security.Cryptography.ProtectedData]::Protect(
            $plain,
            $script:ExternalSigningEntropy,
            [Security.Cryptography.DataProtectionScope]::CurrentUser
        )
        [IO.File]::WriteAllBytes($resolved, $protected)
        Set-ExternalSigningMasterKeyStoreAcl -Path $resolved
        Assert-ExternalSigningMasterKeyStoreAcl -Path $resolved
    } finally {
        $random.Dispose()
        [Array]::Clear($plain, 0, $plain.Length)
        if ($null -ne $protected) {
            [Array]::Clear($protected, 0, $protected.Length)
        }
    }
}

function Read-TestProtectedKeyStore {
    param([string]$Path, [byte[]]$Entropy, [string]$DecryptionError = 'Protected test key store cannot be decrypted by the current Windows user.')

    Assert-ExternalSigningMasterKeyStoreAcl -Path $Path
    $protected = [IO.File]::ReadAllBytes($Path)
    try {
        try {
            return ,([Security.Cryptography.ProtectedData]::Unprotect(
                $protected,
                $Entropy,
                [Security.Cryptography.DataProtectionScope]::CurrentUser
            ))
        } catch {
            throw $DecryptionError
        }
    } finally {
        [Array]::Clear($protected, 0, $protected.Length)
    }
}

function Get-ExternalSigningMasterKey {
    param([string]$Path)

    $resolved = Resolve-ExternalSigningMasterKeyStorePath -Path $Path
    if (-not (Test-Path -LiteralPath $resolved -PathType Leaf)) {
        throw "External signing master key store is unavailable."
    }
    $plain = Read-TestProtectedKeyStore -Path $resolved -Entropy $script:ExternalSigningEntropy -DecryptionError 'External signing master key store cannot be decrypted by the current Windows user.'
    try {
        if ($plain.Length -ne 32) {
            throw "External signing master key store contains an invalid key."
        }
        return [Convert]::ToBase64String($plain)
    } finally {
        [Array]::Clear($plain, 0, $plain.Length)
    }
}

# Three optional CurrentUser DPAPI files next to the external signing store, each with its own entropy.
# Receipt and HMAC payloads are 32 raw bytes. The AES ring is two ASCII lines: active version,
# then semicolon-separated version:canonical-base64 pairs (the Java process environment format).
function Add-TestFundKeyEnvironment {
    param([hashtable]$ChildEnvironment, [string]$ExternalSigningKey)

    $directory = Split-Path -Parent (Get-ExternalSigningMasterKeyStorePath)
    $usedKeys = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
    [void]$usedKeys.Add($ExternalSigningKey)
    try {
        foreach ($store in @('fund-master-receipt-key','fund-bank-account-hmac-key','fund-bank-account-keys')) {
            $path = Resolve-ExternalSigningMasterKeyStorePath -Path (Join-Path $directory ($store + '.dpapi'))
            if (-not (Test-Path -LiteralPath $path)) { continue }
            $entropy = [Text.Encoding]::UTF8.GetBytes("finance-system-1.0:test:${store}:v1")
            $plain = Read-TestProtectedKeyStore -Path $path -Entropy $entropy
            try {
                if ($store -eq 'fund-bank-account-keys') {
                    $lines = [Text.Encoding]::ASCII.GetString($plain) -csplit '\r?\n'
                    if ($lines.Count -eq 3 -and $lines[2] -ceq '') { $lines = $lines[0..1] }
                    $versions = [Collections.Generic.HashSet[string]]::new([StringComparer]::Ordinal)
                    if ($lines.Count -ne 2) { throw 'Invalid test bank account key ring.' }
                    foreach ($entry in $lines[1].Split(';')) {
                        $parts = $entry.Split(':')
                        # Canonical padded Base64 for exactly 32 bytes, so equal key bytes compare equal.
                        if ($parts.Count -ne 2 -or $parts[0] -cnotmatch '\A[1-9][0-9]{0,9}\z' -or
                            [long]$parts[0] -gt [int]::MaxValue -or -not $versions.Add($parts[0]) -or
                            $parts[1] -cnotmatch '\A[A-Za-z0-9+/]{42}[AEIMQUYcgkosw048]=\z' -or
                            -not $usedKeys.Add($parts[1])) { throw 'Invalid or reused test bank account encryption key.' }
                    }
                    if (-not $versions.Contains($lines[0])) { throw 'Invalid active test bank account key version.' }
                    $ChildEnvironment['FMS_FUND_BANK_ACCOUNT_ACTIVE_KEY_VERSION'] = $lines[0]
                    $ChildEnvironment['FMS_FUND_BANK_ACCOUNT_KEYS'] = $lines[1]
                } else {
                    if ($plain.Length -ne 32) { throw 'Invalid test fund key length.' }
                    $key = [Convert]::ToBase64String($plain)
                    if (-not $usedKeys.Add($key)) { throw 'Test fund keys must be independent.' }
                    if ($store -eq 'fund-master-receipt-key') { $ChildEnvironment['FMS_FUND_MASTER_RECEIPT_KEY'] = $key }
                    else { $ChildEnvironment['FMS_FUND_BANK_ACCOUNT_HMAC_KEY'] = $key }
                }
            } finally {
                [Array]::Clear($plain, 0, $plain.Length)
            }
        }
        if ($ChildEnvironment.ContainsKey('FMS_FUND_BANK_ACCOUNT_KEYS') -ne $ChildEnvironment.ContainsKey('FMS_FUND_BANK_ACCOUNT_HMAC_KEY')) {
            throw 'Test bank account encryption and HMAC stores must be configured together.'
        }
    } finally {
        $usedKeys.Clear()
    }
}

function Set-ExternalSigningMasterKeyRuntimeEnvironment {
    param([string]$Path)

    $masterKey = Get-ExternalSigningMasterKey -Path $Path
    try {
        [Environment]::SetEnvironmentVariable(
            "FMS_EXTERNAL_SIGNING_MASTER_KEY",
            $masterKey,
            "Process"
        )
    } finally {
        $masterKey = $null
    }
}
