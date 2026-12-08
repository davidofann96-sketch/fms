$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $PSScriptRoot
$TestRuntimeDir = Join-Path $Root "docs-dev/runtime/test"

function Stop-RecordedProcess {
    param([string]$Name, [string]$PidFile, $ExpectedId, $ExpectedCreated)
    if ($null -ne $ExpectedId) {
        $rows = @(Get-CimInstance Win32_Process -Filter ('ProcessId = ' + [long]$ExpectedId) -Property ProcessId,CreationDate -ErrorAction Stop)
        if ($rows.Count -gt 1 -or ($rows.Count -eq 1 -and $rows[0].CreationDate -ne $ExpectedCreated)) { throw 'Test process identity changed before stop.' }
        if ($rows.Count -eq 1) { Stop-Process -Id $ExpectedId -Force -ErrorAction Stop }
    }
    if (Test-Path -LiteralPath $PidFile) { Remove-Item -LiteralPath $PidFile -Force -ErrorAction Stop }
    Write-Host "${Name}: stopped"
}

function Wait-TestPortsReleased {
    param(
        [int[]]$Ports,
        [int]$TimeoutSeconds = 20
    )

    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        $listening = @($Ports | Where-Object {
            $null -ne (Get-NetTCPConnection -LocalPort $_ -State Listen -ErrorAction SilentlyContinue |
                Select-Object -First 1)
        })
        if ($listening.Count -eq 0) {
            return
        }
        Start-Sleep -Milliseconds 200
    } while ((Get-Date) -lt $deadline)

    throw "Timed out waiting for test ports to stop: $($listening -join ',')"
}

function Wait-TestRuntimeFilesReleased {
    param(
        [string[]]$Paths,
        [int]$TimeoutSeconds = 30
    )

    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        $locked = @()
        foreach ($path in $Paths) {
            if (-not (Test-Path -LiteralPath $path)) {
                continue
            }
            $stream = $null
            try {
                $stream = [IO.File]::Open(
                    $path,
                    [IO.FileMode]::Open,
                    [IO.FileAccess]::ReadWrite,
                    [IO.FileShare]::None
                )
            } catch {
                $locked += [IO.Path]::GetFileName($path)
            } finally {
                if ($null -ne $stream) {
                    $stream.Dispose()
                }
            }
        }
        if ($locked.Count -eq 0) {
            return
        }
        Start-Sleep -Milliseconds 200
    } while ((Get-Date) -lt $deadline)

    throw "Timed out waiting for test runtime files to stop: $($locked -join ',')"
}

. (Join-Path $PSScriptRoot 'start-test.ps1')
$runtime = Get-TestActiveRuntime
$owners = Assert-TestRuntimeProcesses -Runtime $runtime -AllowStopped
Stop-RecordedProcess -Name "backend-test" -PidFile (Join-Path $TestRuntimeDir "backend.pid") -ExpectedId $owners.BackendId -ExpectedCreated $owners.BackendCreated
Stop-RecordedProcess -Name "frontend-test" -PidFile (Join-Path $TestRuntimeDir "frontend.pid") -ExpectedId $owners.FrontendId -ExpectedCreated $owners.FrontendCreated

Wait-TestPortsReleased -Ports @(18080, 15173)
$runtimeFiles = @(
    (Join-Path $runtime.LogDirectory "backend.log"),
    (Join-Path $runtime.LogDirectory "backend.err.log"),
    (Join-Path $runtime.LogDirectory "frontend.log"),
    (Join-Path $runtime.LogDirectory "frontend.err.log")
)
Wait-TestRuntimeFilesReleased -Paths $runtimeFiles

if ($runtime.Mode -ceq 'WecomSimulation') {
    Write-Host 'WECOM_SIMULATION_STOPPED'
    Write-Host ('restore-source: '+$runtime.RestoreInputs.SourceVersion)
    Write-Host '使用切换前的两份回执与安全签名选项调用start-test.ps1，恢复原应用；本次模拟不更改数据库或签名存储。'
} else { & (Join-Path $PSScriptRoot "stop-redis.ps1") -Environment test }
