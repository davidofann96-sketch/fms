$ErrorActionPreference = "Stop"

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

. (Join-Path $PSScriptRoot 'start-test.ps1')
$runtime=$null
try {
    $runtime = Get-TestActiveRuntime
} catch { }
if ($null -ne $runtime -and $runtime.Mode -ceq 'WecomSimulation') {
    Write-Host 'TEST_WECOM_SIMULATION_STATUS'
    Write-Host 'test-mode: 受控模拟，非真实应用/数据库健康；不读取真实凭据'
    try {
        $owners=Assert-TestRuntimeProcesses $runtime -AllowStopped
        Write-Host ('backend-simulation-pid: '+$owners.BackendId)
        Write-Host ('frontend-simulation-pid: '+$owners.FrontendId)
        if ($null -ne $owners.BackendId) {
            $status=Get-TestWecomSimulationStatus
            Write-Host ('simulation-counts: sessions='+$status.sessions+' audits='+$status.audits+' vendorCalls='+$status.vendorCalls)
        }
    } catch { Write-Host 'simulation-process: unverified' }
} elseif ($null -eq $runtime) {
    Write-Host 'TEST_RUNTIME_UNVERIFIED: 未读取数据库或签名凭据'
} else {
    & (Join-Path $PSScriptRoot "status-dev.ps1")
    Write-Host ""
    & (Join-Path $PSScriptRoot "status-test.ps1")
}
Write-Host ""
if ($null -ne $runtime) {
    Write-Host 'test-runtime-input: bound'
    Write-Host ('test-runtime-logs: '+$runtime.LogDirectory)
} else {
    Write-Host 'test-runtime-input: unverified'
}
Write-Host "MIDDLEWARE_STATUS"
foreach ($port in @(3306, 6379, 16379, 9000, 9001)) {
    $state = if (Test-TcpPort -HostName "127.0.0.1" -Port $port) { "listening" } else { "not-listening" }
    Write-Host "port-${port}: $state"
}

