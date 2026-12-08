param(
    [switch]$RequireDevOnline,
    [switch]$TemporaryLegacyLocalTestCredential
)

$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $PSScriptRoot
$TestRuntimeDir = Join-Path $Root "docs-dev/runtime/test"
$LogDir = Join-Path $TestRuntimeDir "logs"
$MysqlClient = "F:\deve_env\phpstudy_pro\Extensions\MySQL8.0.12\bin\mysql.exe"
. (Join-Path $PSScriptRoot "test-db-credential-store.ps1")
. (Join-Path $PSScriptRoot "external-signing-master-key-store.ps1")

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
    $startInfo.Arguments = "--host=127.0.0.1 --protocol=TCP --port=3306 --user=$Username --batch --skip-column-names"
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
        if (-not $process.Start()) { throw "Unable to start MySQL client." }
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
        if ($process.ExitCode -ne 0) { throw "MySQL test database check failed." }
        return $output.Trim()
    } finally {
        Close-TestMySqlClientProcess -Process $process -Started $clientStarted
        Remove-TestPrivateClientDirectory -Directory $clientDirectory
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

if ($TemporaryLegacyLocalTestCredential) { throw 'The legacy credential entry is closed.' }
. (Join-Path $PSScriptRoot 'start-test.ps1')
$runtime = Get-TestActiveRuntime
$LogDir = $runtime.LogDirectory
$null = Assert-TestRuntimeProcesses $runtime

if ($runtime.Mode -ceq 'WecomSimulation') {
    if ($RequireDevOnline) {throw 'Simulation does not establish development or database health.'}
    $status=Get-TestWecomSimulationStatus
    $front=Invoke-WebRequest -UseBasicParsing -Uri 'http://127.0.0.1:15173/login' -TimeoutSec 10
    if ($front.StatusCode -ne 200) {throw 'Simulation frontend is not reachable.'}
    Write-Host 'WECOM_SIMULATION_CHECK_OK'
    Write-Host 'test-mode: 受控模拟，非真实应用/数据库健康'
    Write-Host ('simulation-counts: sessions='+$status.sessions+' audits='+$status.audits+' vendorCalls='+$status.vendorCalls)
    Write-Host 'frontend-test: http://127.0.0.1:15173/login'
    Write-Host ('logs-test: '+$LogDir)
    exit 0
}

$health = Invoke-RestMethod -Uri "http://127.0.0.1:18080/api/v1/health" -TimeoutSec 10
if ($health.data.status -ne "UP") {
    throw "Test backend health is not UP."
}

& (Join-Path $PSScriptRoot "check-redis.ps1") -Environment test

$front = Invoke-WebRequest -UseBasicParsing -Uri "http://127.0.0.1:15173/login" -TimeoutSec 10
if ($front.StatusCode -lt 200 -or $front.StatusCode -ge 400) {
    throw "Test frontend login page is not reachable."
}

$backendListeners = @(Get-NetTCPConnection -LocalPort 18080 -State Listen -ErrorAction Stop)
if ($backendListeners.Count -ne 1) {
    throw "Test backend must have exactly one listener on port 18080."
}
$backendListener = $backendListeners[0]
if ($backendListener.LocalAddress -ne "127.0.0.1") {
    throw "Test backend must listen only on 127.0.0.1."
}
$backendPidPath = Join-Path $TestRuntimeDir "backend.pid"
if (-not (Test-Path -LiteralPath $backendPidPath)) {
    throw "Test backend pid file was not found."
}
$recordedBackendPid = [int](Get-Content -LiteralPath $backendPidPath -Raw).Trim()
if ($recordedBackendPid -ne [int]$backendListener.OwningProcess) {
    throw "Test backend listener owner does not match backend.pid."
}

if (-not (Test-Path $LogDir)) {
    throw "Test log directory not found: $LogDir"
}

if (-not (Test-Path $MysqlClient)) {
    throw "MySQL client not found: $MysqlClient"
}

$externalSigningMasterKey = Get-ExternalSigningMasterKey
try {
    if ([Convert]::FromBase64String($externalSigningMasterKey).Length -ne 32) {
        throw "External signing master key store contains an invalid key."
    }
} finally {
    $externalSigningMasterKey = $null
}

if ($TemporaryLegacyLocalTestCredential) {
    . (Join-Path $PSScriptRoot "temporary-legacy-local-test-db.ps1")
    $databaseCredentials = Get-TemporaryLegacyLocalTestDatabaseCredentials
} else {
    $credentialStorePath = [Environment]::GetEnvironmentVariable("FMS_TEST_DB_CREDENTIAL_STORE", "Process")
    if ([string]::IsNullOrWhiteSpace($credentialStorePath)) {
        $credentialStorePath = Get-TestDatabaseCredentialStorePath
    }
    $resolvedStorePath = [IO.Path]::GetFullPath($credentialStorePath)
    $resolvedRoot = [IO.Path]::GetFullPath($Root).TrimEnd('\') + '\'
    if ($resolvedStorePath.StartsWith($resolvedRoot, [StringComparison]::OrdinalIgnoreCase)) {
        throw "The test database credential store must remain outside the project root."
    }
    $databaseCredentials = Get-TestDatabaseCredentialStore -Path $resolvedStorePath
}
try {
    $databaseName = Invoke-MySqlScalar -Username $databaseCredentials.ApplicationUser -Password $databaseCredentials.ApplicationPassword -Sql "USE finance_test; SELECT DATABASE();"
} finally {
    $databaseCredentials = $null
}
if ($databaseName -ne "finance_test") {
    throw "Test database finance_test was not found."
}

if ($RequireDevOnline) {
    foreach ($port in @(5173, 8080, 3306)) {
        if (-not (Test-TcpPort -HostName "127.0.0.1" -Port $port)) {
            throw "Requested legacy port $port is not reachable after test environment check."
        }
    }
}

Write-Host "TEST_CHECK_OK"
Write-Host "frontend-test: http://127.0.0.1:15173/login"
Write-Host "backend-test:  http://127.0.0.1:18080/api/v1/health"
Write-Host "database-test: finance_test"
Write-Host "logs-test:     $LogDir"
if ($RequireDevOnline) {
    Write-Host "legacy-dev-ports: 5173, 8080, 3306 reachable (-RequireDevOnline)"
} else {
    Write-Host "legacy-dev-ports: retired (single shared non-prod env 15173/18080/finance_test active)"
}
