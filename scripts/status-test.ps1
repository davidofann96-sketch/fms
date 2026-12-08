param(
    [switch]$TemporaryLegacyLocalTestCredential
)

$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $PSScriptRoot
$TestRuntimeDir = Join-Path $Root "docs-dev/runtime/test"
$LogDir = Join-Path $TestRuntimeDir "logs"
$UploadDir = Join-Path $TestRuntimeDir "uploads"
$MysqlClient = "F:\deve_env\phpstudy_pro\Extensions\MySQL8.0.12\bin\mysql.exe"
. (Join-Path $PSScriptRoot "test-db-credential-store.ps1")

function Test-TcpPort {
    param(
        [string]$HostName,
        [int]$Port
    )
    $client = [System.Net.Sockets.TcpClient]::new()
    try {
        $task = $client.ConnectAsync($HostName, $Port)
        if (-not $task.Wait(1200)) {
            return $false
        }
        return $client.Connected
    } catch {
        return $false
    } finally {
        $client.Dispose()
    }
}

function Get-PidFileStatus {
    param([string]$Path)

    if (-not (Test-Path $Path)) {
        return "missing"
    }

    $processIdText = (Get-Content -Path $Path -TotalCount 1).Trim()
    if (-not $processIdText) {
        return "empty"
    }

    $process = Get-Process -Id ([int]$processIdText) -ErrorAction SilentlyContinue
    if ($null -eq $process) {
        return "stale:${processIdText}"
    }

    return "running:${processIdText}:$($process.ProcessName)"
}

function Get-PortOwnerStatus {
    param([int]$Port)

    $owners = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
        Select-Object -ExpandProperty OwningProcess -Unique
    if (-not $owners) {
        return "none"
    }

    $parts = @()
    foreach ($owner in $owners) {
        $process = Get-Process -Id $owner -ErrorAction SilentlyContinue
        if ($null -eq $process) {
            $parts += "${owner}:unknown"
        } else {
            $parts += "${owner}:$($process.ProcessName)"
        }
    }
    return ($parts -join ",")
}

function Invoke-MySqlScalar {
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
    $startInfo.Arguments = "--no-defaults --port=3306 --host=127.0.0.1 --protocol=TCP --user=$Username --batch --skip-column-names"
    $startInfo.UseShellExecute = $false
    $startInfo.CreateNoWindow = $true
    $startInfo.RedirectStandardInput = $true
    $startInfo.RedirectStandardOutput = $true
    $startInfo.RedirectStandardError = $true
    $startInfo.EnvironmentVariables["MYSQL_PWD"] = $Password

    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $startInfo
    try {
        if (-not $process.Start()) { throw "Unable to start MySQL client." }
        $process.StandardInput.Write($Sql)
        $process.StandardInput.Close()
        $output = $process.StandardOutput.ReadToEnd()
        $mysqlError = $process.StandardError.ReadToEnd()
        $process.WaitForExit()
        if ($process.ExitCode -ne 0) {
            if ($mysqlError -match 'ERROR\s+(\d+)') { throw "mysql-error-$($Matches[1])" }
            throw "mysql-client-failed"
        }
        return $output.Trim()
    } finally {
        $process.Dispose()
    }
}

function Test-DatabaseExists {
    param([switch]$TemporaryLegacyLocalTestCredential)

    if (-not (Test-Path $MysqlClient)) {
        return "mysql-client-missing"
    }
    if (-not (Test-TcpPort -HostName "127.0.0.1" -Port 3306)) {
        return "mysql-offline"
    }

    if ($TemporaryLegacyLocalTestCredential) {
        . (Join-Path $PSScriptRoot "temporary-legacy-local-test-db.ps1")
        $databaseCredentials = Get-TemporaryLegacyLocalTestDatabaseCredentials
    } else {
        try {
            $credentialStorePath = Get-TestDatabaseCredentialStorePath
            $databaseCredentials = Get-TestDatabaseCredentialStore -Path $credentialStorePath
        } catch {
            return "credential-store-unavailable"
        }
    }

    try {
        $result = Invoke-MySqlScalar -Username $databaseCredentials.ApplicationUser -Password $databaseCredentials.ApplicationPassword -Sql "USE finance_test; SELECT DATABASE();"
    } catch {
        if ($_.Exception.Message -match '^mysql-(?:error-\d+|client-failed)$') {
            return $_.Exception.Message
        }
        return "unavailable"
    } finally {
        $databaseCredentials = $null
    }

    if ($result -eq "finance_test") {
        return "exists"
    }
    return "missing"
}

Write-Host "TEST_STATUS"
Write-Host "frontend-port-15173: $(if (Test-TcpPort -HostName '127.0.0.1' -Port 15173) { 'listening' } else { 'not-listening' })"
Write-Host "backend-port-18080:  $(if (Test-TcpPort -HostName '127.0.0.1' -Port 18080) { 'listening' } else { 'not-listening' })"
Write-Host "mysql-port-3306:     $(if (Test-TcpPort -HostName '127.0.0.1' -Port 3306) { 'listening' } else { 'not-listening' })"
Write-Host "database-finance_test: $(Test-DatabaseExists -TemporaryLegacyLocalTestCredential:$TemporaryLegacyLocalTestCredential)"
Write-Host "runtime-dir:         $(if (Test-Path $TestRuntimeDir) { $TestRuntimeDir } else { 'missing' })"
Write-Host "log-dir:             $(if (Test-Path $LogDir) { $LogDir } else { 'missing' })"
Write-Host "upload-dir:          $(if (Test-Path $UploadDir) { $UploadDir } else { 'missing' })"
Write-Host "frontend-pid:        $(Get-PidFileStatus -Path (Join-Path $TestRuntimeDir 'frontend.pid'))"
Write-Host "backend-pid:         $(Get-PidFileStatus -Path (Join-Path $TestRuntimeDir 'backend.pid'))"
Write-Host "frontend-port-owner: $(Get-PortOwnerStatus -Port 15173)"
Write-Host "backend-port-owner:  $(Get-PortOwnerStatus -Port 18080)"
