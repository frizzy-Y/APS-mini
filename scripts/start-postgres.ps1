param([int]$DbPort = 55437, [switch]$TestDatabase)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path $PSScriptRoot -Parent
# PostgreSQL initdb interpolates paths into SQL using the Windows system code page.
# Use an ASCII alias for both bin and data while leaving all cluster files in the project.
if ($projectRoot -match '[^\x00-\x7F]') {
    $hasher = [Security.Cryptography.SHA256]::Create()
    try { $digest = $hasher.ComputeHash([Text.Encoding]::UTF8.GetBytes($projectRoot)) }
    finally { $hasher.Dispose() }
    $key = [BitConverter]::ToString($digest).Replace('-', '').Substring(0, 16)
    $aliasPath = Join-Path ([IO.Path]::GetTempPath()) "aps-postgres-$key"
    if ($aliasPath -match '[^\x00-\x7F]') { throw 'PostgreSQL needs an ASCII path. Set TEMP to an ASCII directory or move the project.' }
    if (-not (Test-Path -LiteralPath $aliasPath)) {
        New-Item -ItemType Junction -Path $aliasPath -Target $projectRoot | Out-Null
    }
    $aliasDirectory = Get-Item -LiteralPath $aliasPath
    if ($aliasDirectory.LinkType -ne 'Junction' -or $aliasDirectory.Target -ne $projectRoot) {
        throw "Unexpected target for PostgreSQL path alias: $aliasPath"
    }
    $projectRoot = $aliasPath
}
$pgbin = Join-Path $projectRoot '.tools/postgres/bin'
$pgctl = Join-Path $pgbin 'pg_ctl.exe'
if (-not (Test-Path -LiteralPath $pgctl)) {
    $installed = Get-Command pg_ctl.exe -ErrorAction SilentlyContinue
    if ($installed) {
        $pgctl = $installed.Source
        $pgbin = Split-Path $pgctl -Parent
    } else {
        & (Join-Path $PSScriptRoot 'prepare-tool.ps1') -Name postgres
    }
}
$runtime = Join-Path $projectRoot '.local'
$data = Join-Path $runtime 'pgdata'
$pwFile = Join-Path $runtime 'db.password'
New-Item -Force -ItemType Directory $runtime | Out-Null
if (-not (Test-Path -LiteralPath (Join-Path $data 'PG_VERSION'))) {
    if (-not (Test-Path -LiteralPath $pwFile)) {
        $bytes = New-Object byte[] 32
        $rng = [Security.Cryptography.RandomNumberGenerator]::Create()
        try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
        [IO.File]::WriteAllText($pwFile, [Convert]::ToBase64String($bytes))
    }
    & (Join-Path $pgbin 'initdb.exe') -D $data -U aps_local -A scram-sha-256 "--pwfile=$pwFile" --encoding=UTF8 --locale=C
    if ($LASTEXITCODE -ne 0) { throw "Initialize PostgreSQL failed (exit $LASTEXITCODE)." }
}
if (-not (Test-Path -LiteralPath $pwFile)) { throw "Missing credentials for the existing cluster: $pwFile" }
& $pgctl -D $data status *> $null
if ($LASTEXITCODE -ne 0) {
    & $pgctl -D $data -l (Join-Path $runtime 'postgres.log') -o "-h 127.0.0.1 -p $DbPort" -w start
    if ($LASTEXITCODE -ne 0) { throw "Start PostgreSQL failed (exit $LASTEXITCODE)." }
}
$pidLines = [IO.File]::ReadAllLines((Join-Path $data 'postmaster.pid'))
if ([int]$pidLines[3] -ne $DbPort) { throw "This cluster is already running on port $($pidLines[3])." }
$env:SPRING_DATASOURCE_URL = "jdbc:postgresql://127.0.0.1:$DbPort/postgres"
$env:SPRING_DATASOURCE_USERNAME = 'aps_local'
$env:SPRING_DATASOURCE_PASSWORD = [IO.File]::ReadAllText($pwFile).Trim()
if ($TestDatabase) {
    $env:APS_TEST_DATABASE_URL = $env:SPRING_DATASOURCE_URL
    $env:APS_TEST_DATABASE_USERNAME = $env:SPRING_DATASOURCE_USERNAME
    $env:APS_TEST_DATABASE_PASSWORD = $env:SPRING_DATASOURCE_PASSWORD
}
Write-Host "PostgreSQL ready on 127.0.0.1:$DbPort (database postgres)."
