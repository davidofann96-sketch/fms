function Start-TestJwtChildProcess {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][System.Diagnostics.ProcessStartInfo]$StartInfo,
        [Parameter(Mandatory = $true)][string]$SigningMaterial
    )

    if ($StartInfo.UseShellExecute) {
        throw 'JWT 子进程必须使用独立环境副本。'
    }

    $process = New-Object System.Diagnostics.Process
    $process.StartInfo = $StartInfo
    try {
        $StartInfo.EnvironmentVariables['FMS_JWT_SECRET'] = $SigningMaterial
        if (-not $process.Start()) { throw 'JWT 子进程未能启动。' }
        return $process
    } catch {
        $process.Dispose()
        throw
    } finally {
        $StartInfo.EnvironmentVariables.Remove('FMS_JWT_SECRET')
        $SigningMaterial = $null
    }
}

function Assert-TestJwtPrivateObject {
    param([string]$Path, [bool]$Directory)

    # 原生模块显式加载在本次调用内，不依赖宿主的模块自动发现路径。
    Import-Module -Name (Join-Path $PSHOME 'Modules\Microsoft.PowerShell.Security\Microsoft.PowerShell.Security.psd1') -ErrorAction Stop
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    try { $currentSid = $identity.User.Value } finally { $identity.Dispose() }
    $item = Get-Item -LiteralPath $Path -Force -ErrorAction Stop
    if (($item.Attributes -band [IO.FileAttributes]::ReparsePoint) -or $item.PSIsContainer -ne $Directory) {
        throw [InvalidOperationException]::new('JWT 签名存储对象类型或路径不安全。')
    }
    $acl = Get-Acl -LiteralPath $Path -ErrorAction Stop
    $rules = @($acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier]))
    $trusted = @($currentSid, 'S-1-5-18', 'S-1-5-32-544')
    if (-not $acl.AreAccessRulesProtected -or $acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -ne $currentSid -or $rules.Count -ne 3) {
        throw [InvalidOperationException]::new('JWT 签名存储所有者或私有权限不符合要求。')
    }
    $inheritance = [Security.AccessControl.InheritanceFlags]::None
    if ($Directory) { $inheritance = [Security.AccessControl.InheritanceFlags]'ContainerInherit, ObjectInherit' }
    foreach ($rule in $rules) {
        if ($rule.IsInherited -or $rule.IdentityReference.Value -notin $trusted -or $rule.AccessControlType -ne 'Allow' -or $rule.FileSystemRights -ne [Security.AccessControl.FileSystemRights]::FullControl -or $rule.InheritanceFlags -ne $inheritance -or $rule.PropagationFlags -ne [Security.AccessControl.PropagationFlags]::None) {
            throw [InvalidOperationException]::new('JWT 签名存储私有权限不符合要求。')
        }
    }
    if (@($rules.IdentityReference.Value | Select-Object -Unique).Count -ne 3) {
        throw [InvalidOperationException]::new('JWT 签名存储私有权限对象不完整。')
    }
}

function Assert-TestJwtTrustedDirectoryParent {
    param([string]$Directory)

    Import-Module -Name (Join-Path $PSHOME 'Modules\Microsoft.PowerShell.Security\Microsoft.PowerShell.Security.psd1') -ErrorAction Stop
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    try { $currentSid = $identity.User.Value } finally { $identity.Dispose() }
    $servicingSid = [Security.Principal.NTAccount]::new('NT SERVICE', 'TrustedInstaller').Translate([Security.Principal.SecurityIdentifier]).Value
    $trusted = @($currentSid, 'S-1-5-18', 'S-1-5-32-544', $servicingSid)
    $control = [Security.AccessControl.FileSystemRights]::Delete -bor [Security.AccessControl.FileSystemRights]::DeleteSubdirectoriesAndFiles -bor [Security.AccessControl.FileSystemRights]::ChangePermissions -bor [Security.AccessControl.FileSystemRights]::TakeOwnership -bor [Security.AccessControl.FileSystemRights]::WriteAttributes -bor [Security.AccessControl.FileSystemRights]::WriteExtendedAttributes
    $item = Get-Item -LiteralPath $Directory -Force -ErrorAction Stop
    $directParent = $true
    while ($null -ne $item) {
        if (-not ($item.Attributes -band [IO.FileAttributes]::Directory) -or ($item.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            throw [InvalidOperationException]::new('JWT 签名存储父链不安全。')
        }
        $acl = Get-Acl -LiteralPath $item.FullName -ErrorAction Stop
        if ($acl.GetOwner([Security.Principal.SecurityIdentifier]).Value -notin $trusted) {
            throw [InvalidOperationException]::new('JWT 签名存储父链所有者不可信。')
        }
        $mask = $control
        if ($directParent) { $mask = $mask -bor [Security.AccessControl.FileSystemRights]::CreateFiles -bor [Security.AccessControl.FileSystemRights]::CreateDirectories }
        foreach ($rule in $acl.GetAccessRules($true, $true, [Security.Principal.SecurityIdentifier])) {
            # InheritOnly 不授予当前祖先对象权限；不将继承模板误判为本对象的控制权。
            if ($rule.AccessControlType -eq 'Allow' -and -not ($rule.PropagationFlags -band [Security.AccessControl.PropagationFlags]::InheritOnly) -and ($rule.FileSystemRights -band $mask) -and $rule.IdentityReference.Value -notin $trusted) {
                throw [InvalidOperationException]::new('JWT 签名存储父链允许不可信对象控制。')
            }
        }
        $directParent = $false
        $item = $item.Parent
    }
}

function Assert-TestJwtSigningKeyFilePath {
    param([string]$StorePath)

    $fullPath = [IO.Path]::GetFullPath($StorePath)
    if ($StorePath -notmatch '^[A-Za-z]:\\' -or $fullPath -ne $StorePath -or $fullPath.Substring(2).Contains(':') -or [IO.Path]::GetFileName($fullPath) -cne 'key.dpapi') {
        throw [InvalidOperationException]::new('JWT 签名存储文件路径不符合要求。')
    }
    $parentPath = [IO.Path]::GetDirectoryName($fullPath)
    Assert-TestJwtPrivateObject -Path $parentPath -Directory $true
    Assert-TestJwtTrustedDirectoryParent -Directory $parentPath
    return $fullPath
}

function New-TestJwtSigningKeyFile {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory = $true)][string]$StorePath,
        [switch]$Confirmed
    )

    if (-not $Confirmed) { throw [InvalidOperationException]::new('JWT 签名存储初始化需要显式确认。') }
    $material = $null
    $payload = $null
    $cipher = $null
    $random = $null
    $stream = $null
    $expectedKey = $null
    $verifiedKey = $null
    try {
        $fullPath = Assert-TestJwtSigningKeyFilePath -StorePath $StorePath
        if (Test-Path -LiteralPath $fullPath) { throw [InvalidOperationException]::new('JWT 签名存储已存在，禁止覆盖。') }
        Add-Type -AssemblyName System.Security -ErrorAction Stop
        $header = [Text.Encoding]::UTF8.GetBytes('FMS-KEY|v1|finance-system-1.0|test|jwt-signing|')
        $material = New-Object byte[] 64
        $random = [Security.Cryptography.RandomNumberGenerator]::Create()
        $random.GetBytes($material)
        $payload = New-Object byte[] ($header.Length + $material.Length)
        [Buffer]::BlockCopy($header, 0, $payload, 0, $header.Length)
        [Buffer]::BlockCopy($material, 0, $payload, $header.Length, $material.Length)
        $cipher = [Security.Cryptography.ProtectedData]::Protect($payload, $header, [Security.Cryptography.DataProtectionScope]::CurrentUser)
        $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
        try {
            $fileAcl = [Security.AccessControl.FileSecurity]::new()
            $fileAcl.SetOwner($identity.User)
            $fileAcl.SetAccessRuleProtection($true, $false)
            foreach ($sid in @($identity.User.Value, 'S-1-5-18', 'S-1-5-32-544')) {
                $fileAcl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new([Security.Principal.SecurityIdentifier]::new($sid), [Security.AccessControl.FileSystemRights]::FullControl, [Security.AccessControl.AccessControlType]::Allow))
            }
        } finally { $identity.Dispose() }
        # CreateNew 和创建时的安全描述符共同保证不覆盖，也不先生成可被旁人读取的文件。
        $stream = [IO.FileStream]::new($fullPath, [IO.FileMode]::CreateNew, [Security.AccessControl.FileSystemRights]::Write, [IO.FileShare]::None, 4096, [IO.FileOptions]::None, $fileAcl)
        $stream.Write($cipher, 0, $cipher.Length)
        $stream.Flush($true)
        $stream.Dispose()
        $stream = $null
        $expectedKey = [Convert]::ToBase64String($material)
        $verifiedKey = Get-TestJwtSigningKeyFromFile -StorePath $fullPath
        if ($verifiedKey -cne $expectedKey) { throw [InvalidOperationException]::new('JWT 签名存储写入自校验失败。') }
    } catch {
        throw [InvalidOperationException]::new('JWT 签名存储初始化失败或已存在，已停止。')
    } finally {
        if ($null -ne $stream) { $stream.Dispose() }
        if ($null -ne $random) { $random.Dispose() }
        if ($null -ne $material) { [Array]::Clear($material, 0, $material.Length) }
        if ($null -ne $payload) { [Array]::Clear($payload, 0, $payload.Length) }
        if ($null -ne $cipher) { [Array]::Clear($cipher, 0, $cipher.Length) }
        $expectedKey = $null
        $verifiedKey = $null
    }
}

function Get-TestJwtSigningKeyFromFile {
    [CmdletBinding()]
    param([Parameter(Mandatory = $true)][string]$StorePath)

    $cipher = $null
    $payload = $null
    $material = $null
    try {
        $fullPath = Assert-TestJwtSigningKeyFilePath -StorePath $StorePath
        Assert-TestJwtPrivateObject -Path $fullPath -Directory $false
        Add-Type -AssemblyName System.Security -ErrorAction Stop
        $header = [Text.Encoding]::UTF8.GetBytes('FMS-KEY|v1|finance-system-1.0|test|jwt-signing|')
        $cipher = [IO.File]::ReadAllBytes($fullPath)
        $payload = [Security.Cryptography.ProtectedData]::Unprotect($cipher, $header, [Security.Cryptography.DataProtectionScope]::CurrentUser)
        if ($payload.Length -ne ($header.Length + 64)) { throw [InvalidOperationException]::new('JWT 签名存储长度不符合要求。') }
        for ($i = 0; $i -lt $header.Length; $i++) {
            if ($payload[$i] -ne $header[$i]) { throw [InvalidOperationException]::new('JWT 签名存储用途不符合要求。') }
        }
        $material = New-Object byte[] 64
        [Buffer]::BlockCopy($payload, $header.Length, $material, 0, $material.Length)
        return [Convert]::ToBase64String($material)
    } catch {
        throw [InvalidOperationException]::new('JWT 签名存储读取失败，已停止。')
    } finally {
        if ($null -ne $cipher) { [Array]::Clear($cipher, 0, $cipher.Length) }
        if ($null -ne $payload) { [Array]::Clear($payload, 0, $payload.Length) }
        if ($null -ne $material) { [Array]::Clear($material, 0, $material.Length) }
    }
}

function Get-TestJwtSigningKeyStorePath {
    [CmdletBinding()]
    param()

    $profileRoot = [Environment]::GetFolderPath('UserProfile')
    if ([string]::IsNullOrWhiteSpace($profileRoot)) { throw [InvalidOperationException]::new('当前用户目录不可用，已停止。') }
    return [IO.Path]::Combine($profileRoot, '.fms-secrets\finance-system-1.0\test-jwt-signing\key.dpapi')
}

function Initialize-TestJwtSigningKeyStore {
    [CmdletBinding()]
    param([switch]$Confirmed)

    if (-not $Confirmed) { throw [InvalidOperationException]::new('JWT 签名存储初始化需要显式确认。') }
    $createdDirectories = [Collections.Generic.List[object]]::new()
    try {
        $storePath = Get-TestJwtSigningKeyStorePath
        $signingDirectory = [IO.Path]::GetDirectoryName($storePath)
        $projectDirectory = [IO.Path]::GetDirectoryName($signingDirectory)
        $secretsDirectory = [IO.Path]::GetDirectoryName($projectDirectory)
        $profileRoot = [IO.Path]::GetDirectoryName($secretsDirectory)
        if ($storePath -notmatch '^[A-Za-z]:\\' -or [IO.Path]::GetFullPath($storePath) -ne $storePath -or [IO.Path]::GetFileName($storePath) -cne 'key.dpapi' -or [IO.Path]::GetFileName($signingDirectory) -cne 'test-jwt-signing' -or [IO.Path]::GetFileName($projectDirectory) -cne 'finance-system-1.0' -or [IO.Path]::GetFileName($secretsDirectory) -cne '.fms-secrets') {
            throw [InvalidOperationException]::new('JWT 固定签名存储路径不符合要求。')
        }
        $directories = @($secretsDirectory, $projectDirectory, $signingDirectory)
        Assert-TestJwtTrustedDirectoryParent -Directory $profileRoot
        foreach ($target in @($directories) + @($storePath)) {
            if (Test-TestJwtPathObjectExists -Path $target) { throw [InvalidOperationException]::new('JWT 固定签名存储目标已存在，禁止接管或覆盖。') }
        }
        foreach ($directory in $directories) {
            $receipt = New-TestJwtPrivateDirectory -Directory $directory
            $createdDirectories.Add($receipt)
            Assert-TestJwtTrustedDirectoryParent -Directory $directory
            Assert-TestJwtPrivateObject -Path $directory -Directory $true
        }
        foreach ($directory in $directories) { Assert-TestJwtPrivateObject -Path $directory -Directory $true }
        New-TestJwtSigningKeyFile -StorePath $storePath -Confirmed
        foreach ($directory in $directories) {
            Assert-TestJwtTrustedDirectoryParent -Directory $directory
            Assert-TestJwtPrivateObject -Path $directory -Directory $true
        }
        Assert-TestJwtPrivateObject -Path $storePath -Directory $false
    } catch {
        # 只逆序删除本次原子新建、身份与私有属性仍符且为空的目录；不删除任何 key 文件。
        for ($i = $createdDirectories.Count - 1; $i -ge 0; $i--) {
            $receipt = $createdDirectories[$i]
            try {
                $item = Get-Item -LiteralPath $receipt.Path -Force -ErrorAction Stop
                if ($item.CreationTimeUtc -ne $receipt.CreatedUtc) { continue }
                Assert-TestJwtPrivateObject -Path $receipt.Path -Directory $true
                Assert-TestJwtTrustedDirectoryParent -Directory $receipt.Path
                if (@(Get-ChildItem -LiteralPath $receipt.Path -Force -ErrorAction Stop).Count -ne 0) { continue }
                [IO.Directory]::Delete($receipt.Path, $false)
            } catch {
                # 无法证明身份或私有属性时保留现场，交调用者处理恢复。
            }
        }
        throw [InvalidOperationException]::new('JWT 固定签名存储初始化失败，已停止。')
    }
}

function Test-TestJwtPathObjectExists {
    param([string]$Path)

    try {
        $null = [IO.File]::GetAttributes($Path)
        return $true
    } catch {
        $cause = $_.Exception.GetBaseException()
        if ($cause -is [IO.FileNotFoundException] -or $cause -is [IO.DirectoryNotFoundException]) { return $false }
        throw [InvalidOperationException]::new('JWT 签名存储目标存在性无法确认，已停止。')
    }
}

function New-TestJwtPrivateDirectory {
    param([string]$Directory)

    Assert-TestJwtTrustedDirectoryParent -Directory ([IO.Path]::GetDirectoryName($Directory))
    if (Test-TestJwtPathObjectExists -Path $Directory) { throw [InvalidOperationException]::new('JWT 私有目录已存在，禁止覆盖。') }
    # 类型仅在显式初始化且预检成功后加载；导入 helper 本身不编译或调用 native API。
    if (-not ('Fms.TestJwtNativeDirectory' -as [type])) {
        Add-Type -TypeDefinition @'
using System;
using System.Runtime.InteropServices;
namespace Fms {
    [StructLayout(LayoutKind.Sequential)]
    public struct TestJwtDirectorySecurityAttributes {
        public int nLength;
        public IntPtr lpSecurityDescriptor;
        [MarshalAs(UnmanagedType.Bool)] public bool bInheritHandle;
    }
    public static class TestJwtNativeDirectory {
        [DllImport("kernel32.dll", EntryPoint = "CreateDirectoryW", CharSet = CharSet.Unicode, ExactSpelling = true, SetLastError = true)]
        [return: MarshalAs(UnmanagedType.Bool)]
        public static extern bool CreateDirectory(string path, ref TestJwtDirectorySecurityAttributes attributes);
    }
}
'@ -ErrorAction Stop
    }
    $identity = $null
    $descriptor = $null
    $descriptorPointer = [IntPtr]::Zero
    try {
        $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
        $acl = [Security.AccessControl.DirectorySecurity]::new()
        $acl.SetOwner($identity.User)
        $acl.SetAccessRuleProtection($true, $false)
        foreach ($sid in @($identity.User.Value, 'S-1-5-18', 'S-1-5-32-544')) {
            $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new([Security.Principal.SecurityIdentifier]::new($sid), [Security.AccessControl.FileSystemRights]::FullControl, [Security.AccessControl.InheritanceFlags]'ContainerInherit, ObjectInherit', [Security.AccessControl.PropagationFlags]::None, [Security.AccessControl.AccessControlType]::Allow))
        }
        $descriptor = $acl.GetSecurityDescriptorBinaryForm()
        $descriptorPointer = [Runtime.InteropServices.Marshal]::AllocHGlobal($descriptor.Length)
        [Runtime.InteropServices.Marshal]::Copy($descriptor, 0, $descriptorPointer, $descriptor.Length)
        $attributes = [Fms.TestJwtDirectorySecurityAttributes]::new()
        $attributes.nLength = [Runtime.InteropServices.Marshal]::SizeOf([type]'Fms.TestJwtDirectorySecurityAttributes')
        $attributes.lpSecurityDescriptor = $descriptorPointer
        $attributes.bInheritHandle = $false
        $created = [Fms.TestJwtNativeDirectory]::CreateDirectory($Directory, [ref]$attributes)
        $nativeError = [Runtime.InteropServices.Marshal]::GetLastWin32Error()
        if (-not $created) {
            if ($nativeError -eq 183) { throw [InvalidOperationException]::new('JWT 私有目录已存在，禁止覆盖。') }
            throw [InvalidOperationException]::new('JWT 私有目录原子创建失败，已停止。')
        }
    } finally {
        if ($descriptorPointer -ne [IntPtr]::Zero) { [Runtime.InteropServices.Marshal]::FreeHGlobal($descriptorPointer) }
        if ($null -ne $descriptor) { [Array]::Clear($descriptor, 0, $descriptor.Length) }
        if ($null -ne $identity) { $identity.Dispose() }
    }
    $item = Get-Item -LiteralPath $Directory -Force -ErrorAction Stop
    return [pscustomobject]@{ Path = $item.FullName; CreatedUtc = $item.CreationTimeUtc }
}
