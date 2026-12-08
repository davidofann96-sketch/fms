param(
    [ValidateSet("dev", "test")]
    [string]$Environment = "dev"
)

$ErrorActionPreference = "Stop"
$redisHome = "F:\deve_env\redis-8.8\Redis-8.8.0-Windows-x64-msys2"
$cli = Join-Path $redisHome "redis-cli.exe"
$port = if ($Environment -eq "dev") { 6379 } else { 16379 }

if (-not (Test-Path -LiteralPath $cli)) {
    throw "Redis CLI 不存在：$cli"
}

$result = (& $cli -h 127.0.0.1 -p $port ping 2>$null) -join ""
if ($result -ne "PONG") {
    throw "REDIS_CHECK_FAILED Environment=$Environment Port=$port"
}

Write-Host "REDIS_CHECK_OK Environment=$Environment Port=$port"
