# 兼容只读状态脚本：原 dev 环境（5173/8080/fms）已退役并并入唯一非生产共用环境（15173/18080/finance_test）
$ErrorActionPreference = "Stop"

function Test-TcpPort {
    param(
        [string]$HostName,
        [int]$Port
    )
    $client = [System.Net.Sockets.TcpClient]::new()
    try {
        $task = $client.ConnectAsync($HostName, $Port)
        if (-not $task.Wait(1200)) { return $false }
        return $client.Connected
    } catch {
        return $false
    } finally {
        $client.Dispose()
    }
}

Write-Host "DEV_STATUS: RETIRED (unified into single non-prod env: 15173/18080/finance_test)"
Write-Host "retired-frontend-port-5173: $(if (Test-TcpPort -HostName '127.0.0.1' -Port 5173) { 'listening-unexpected' } else { 'not-listening' })"
Write-Host "retired-backend-port-8080:  $(if (Test-TcpPort -HostName '127.0.0.1' -Port 8080) { 'listening-unexpected' } else { 'not-listening' })"
