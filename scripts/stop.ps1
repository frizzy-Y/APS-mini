$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$runtime = Join-Path $root '.local'
$pidFile = Join-Path $runtime 'spring.pid'
if (Test-Path -LiteralPath $pidFile) {
    $appId = [int]([IO.File]::ReadAllText($pidFile))
    $procs = @(Get-CimInstance Win32_Process -Filter "ProcessId = $appId")
    if ($procs.Count -gt 0) {
        $app = $procs[0]
        $jarDir = Join-Path $root 'backend\target\'
        if ($app.Name -ne 'java.exe' -or $app.CommandLine.IndexOf($jarDir, [StringComparison]::OrdinalIgnoreCase) -lt 0) {
            throw 'The PID now belongs to a different process. Nothing was stopped.'
        }
        Stop-Process -Id $appId
    }
    Remove-Item -LiteralPath $pidFile
}
$pidInfo = Join-Path $runtime 'pgdata/postmaster.pid'
if (Test-Path -LiteralPath $pidInfo) {
    $data = [IO.File]::ReadAllLines($pidInfo)[1]
    $pgctl = Join-Path $root '.tools/postgres/bin/pg_ctl.exe'
    if (-not (Test-Path $pgctl)) { $pgctl = (Get-Command pg_ctl.exe).Source }
    & $pgctl -D $data -m fast -w stop
    if ($LASTEXITCODE -ne 0) { throw 'PostgreSQL shutdown failed.' }
}
Write-Host 'APS local services stopped.'
