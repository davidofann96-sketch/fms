param(
    [ValidateSet("dev", "test")]
    [string]$Environment = "dev"
)

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$redisHome = "F:\deve_env\redis-8.8\Redis-8.8.0-Windows-x64-msys2"
$server = Join-Path $redisHome "redis-server.exe"
$cli = Join-Path $redisHome "redis-cli.exe"

if ($Environment -eq "dev") {
    $port = 6379
    $runtimeDir = Join-Path $root "docs-dev\runtime\redis-dev"
} else {
    $port = 16379
    $runtimeDir = Join-Path $root "docs-dev\runtime\test\redis"
}

function Test-RedisRunning {
    param([int]$TargetPort)
    if (-not (Test-NetConnection -ComputerName "127.0.0.1" -Port $TargetPort -InformationLevel Quiet -WarningAction SilentlyContinue)) {
        return $false
    }
    return ((& $cli -h 127.0.0.1 -p $TargetPort ping 2>$null) -join "") -eq "PONG"
}

if (-not (Test-Path -LiteralPath $server) -or -not (Test-Path -LiteralPath $cli)) {
    throw "Redis 可执行文件不存在：$redisHome"
}

New-Item -ItemType Directory -Force -Path $runtimeDir | Out-Null

if (Test-RedisRunning -TargetPort $port) {
    Write-Host "REDIS_ALREADY_RUNNING Environment=$Environment Port=$port"
    exit 0
}

$logFile = Join-Path $runtimeDir "redis.log"
$errorFile = Join-Path $runtimeDir "redis.err.log"
$pidFile = Join-Path $runtimeDir "redis.pid"
Remove-Item -LiteralPath $logFile, $errorFile -Force -ErrorAction SilentlyContinue
$redisArguments = "--bind 127.0.0.1 --port $port --protected-mode yes --save `"`" --appendonly no"

$process = Start-Process `
    -FilePath $server `
    -ArgumentList $redisArguments `
    -WorkingDirectory $runtimeDir `
    -RedirectStandardOutput $logFile `
    -RedirectStandardError $errorFile `
    -WindowStyle Hidden `
    -PassThru

Set-Content -LiteralPath $pidFile -Value $process.Id -Encoding ASCII

$deadline = (Get-Date).AddSeconds(15)
do {
    if (Test-RedisRunning -TargetPort $port) {
        Write-Host "REDIS_START_OK Environment=$Environment Port=$port"
        exit 0
    }
    Start-Sleep -Milliseconds 500
} while ((Get-Date) -lt $deadline)

throw "Redis 启动失败：Environment=$Environment Port=$port；请查看 $errorFile"
