param(
    [ValidateSet("dev", "test")]
    [string]$Environment = "dev"
)

$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$redisHome = "F:\deve_env\redis-8.8\Redis-8.8.0-Windows-x64-msys2"
$port = if ($Environment -eq "dev") { 6379 } else { 16379 }
$runtimeDir = if ($Environment -eq "dev") { Join-Path $root "docs-dev\runtime\redis-dev" } else { Join-Path $root "docs-dev\runtime\test\redis" }
$pidFile = Join-Path $runtimeDir "redis.pid"

if (-not (Test-Path -LiteralPath $pidFile)) {
    Write-Host "REDIS_ALREADY_STOPPED Environment=$Environment Port=$port"
    exit 0
}

$redisProcessId = [int](Get-Content -LiteralPath $pidFile -Raw -Encoding ASCII)
$process = Get-CimInstance Win32_Process -Filter "ProcessId = $redisProcessId" -ErrorAction SilentlyContinue
if ($null -ne $process -and $process.CommandLine -like "*$redisHome*") {
    Stop-Process -Id $redisProcessId -Force
}
Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
Write-Host "REDIS_STOP_OK Environment=$Environment Port=$port"
