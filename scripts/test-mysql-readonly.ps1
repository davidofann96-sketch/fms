. (Join-Path $PSScriptRoot 'test-db-credential-store.ps1')

function Invoke-TestMysqlRows {
    param([Parameter(Mandatory = $true)][string]$Sql)

    if ($Sql -notmatch '\A\s*SELECT\b' -or $Sql -match ';\s*\S') {
        throw 'Only a single read-only SELECT is allowed.'
    }
    $client = 'F:\deve_env\phpstudy_pro\Extensions\MySQL8.0.12\bin\mysql.exe'
    if (-not (Test-Path -LiteralPath $client)) { throw 'Fixed MySQL 8.0.12 client is unavailable.' }
    $credentials = Get-TestDatabaseCredentialStore -Path (Get-TestDatabaseCredentialStorePath)
    $start = [Diagnostics.ProcessStartInfo]::new()
    $start.FileName = $client
    $start.Arguments = '--host=127.0.0.1 --protocol=TCP --port=3306 --user=fms_test_app --database=finance_test --batch --raw --skip-column-names'
    $start.UseShellExecute = $false
    $start.CreateNoWindow = $true
    $start.RedirectStandardInput = $true
    $start.RedirectStandardOutput = $true
    $start.RedirectStandardError = $true
    $start.EnvironmentVariables['MYSQL_PWD'] = $credentials.ApplicationPassword

    $process = [Diagnostics.Process]::new()
    $process.StartInfo = $start
    $clientStarted = $false
    $clientDirectory = $null
    try {
        $clientDirectory = Set-TestMySqlClientIsolation -Start $start
        if (-not $process.Start()) { throw 'Unable to start fixed MySQL client.' }
        $clientStarted = $true
        [void]$start.EnvironmentVariables.Remove('MYSQL_PWD')
        $process.StandardInput.Write($Sql)
        $process.StandardInput.Close()
        $outputTask = $process.StandardOutput.ReadToEndAsync()
        $errorTask = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit(30000)) {
            $process.Kill()
            [void]$process.WaitForExit(5000)
            throw 'Read-only test MySQL query timed out.'
        }
        $output = $outputTask.GetAwaiter().GetResult()
        [void]$errorTask.GetAwaiter().GetResult()
        if ($process.ExitCode -ne 0) { throw 'Read-only test MySQL query failed.' }
        return @($output -split '\r?\n' | Where-Object { $_ -ne '' })
    } finally {
        Close-TestMySqlClientProcess -Process $process -Started $clientStarted
        if ($clientDirectory) { Remove-TestPrivateClientDirectory -Directory $clientDirectory }
        $credentials = $null
    }
}
