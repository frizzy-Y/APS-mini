$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$toolDir = Join-Path $root '.tools'
$frontend = Join-Path $root 'frontend'
$webOutput = Join-Path $root '.local/dev-web'

$listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 8767)
try {
    $listener.Start()
} catch {
    throw 'Port 8767 is busy. Stop the previous development run before starting again.'
} finally {
    $listener.Stop()
}

foreach ($name in 'java','maven','node') {
    & (Join-Path $PSScriptRoot 'prepare-tool.ps1') -Name $name
}
$env:JAVA_HOME = Join-Path $toolDir 'java'
$node = Join-Path $toolDir 'node'
$npm = Join-Path $node 'npm.cmd'
$maven = Join-Path $toolDir 'maven/bin/mvn.cmd'
$env:PATH = "$node;$env:JAVA_HOME\bin;$env:PATH"

Push-Location -LiteralPath $frontend
try {
    $installedLock = Get-Item -LiteralPath 'node_modules/.package-lock.json' -ErrorAction SilentlyContinue
    $sourceLock = Get-Item -LiteralPath 'package-lock.json'
    if (-not $installedLock -or $installedLock.LastWriteTimeUtc -lt $sourceLock.LastWriteTimeUtc) {
        & $npm ci --prefer-offline --no-audit --no-fund
        if ($LASTEXITCODE -ne 0) { throw 'Frontend dependency installation failed.' }
    }
    & $npm run build -- --outDir $webOutput
    if ($LASTEXITCODE -ne 0) { throw 'Frontend build failed.' }
} finally {
    Pop-Location
}

& (Join-Path $PSScriptRoot 'start-postgres.ps1') -DbPort 55437
$env:SPRING_DATASOURCE_URL += '?currentSchema=aps_dev'
$env:SPRING_DATASOURCE_HIKARI_CONNECTIONINITSQL = 'CREATE SCHEMA IF NOT EXISTS aps_dev'
$env:SERVER_ADDRESS = '127.0.0.1'
$env:SERVER_PORT = '8767'
$env:SPRING_WEB_RESOURCES_STATICLOCATIONS = ([Uri]::new($webOutput + [IO.Path]::DirectorySeparatorChar)).AbsoluteUri

Write-Host 'Starting APS from source at http://127.0.0.1:8767/ (database schema: aps_dev).'
Write-Host 'Use the IDEA Stop button or press Ctrl+C in this terminal to stop the development server.'
& $maven -B -ntp "-Dmaven.repo.local=$toolDir/m2" '-Dmaven.test.skip=true' -f (Join-Path $root 'backend/pom.xml') spring-boot:run
if ($LASTEXITCODE -ne 0) { throw "Development server exited with code $LASTEXITCODE." }
