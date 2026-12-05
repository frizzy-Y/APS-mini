param([int]$Port = 8766, [int]$DbPort = 55437, [switch]$Rebuild)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$toolDir = Join-Path $root '.tools'
$runtime = Join-Path $root '.local'
New-Item -Force -ItemType Directory $runtime | Out-Null
function Find-Tool($name, $relative, $command) {
    $private = Join-Path (Join-Path $toolDir $name) $relative
    if (Test-Path $private) { return $private }
    $installed = Get-Command $command -ErrorAction SilentlyContinue
    if ($installed) { return $installed.Source }
    & (Join-Path $PSScriptRoot 'prepare-tool.ps1') -Name $name
    return $private
}
function Check-Exit($label) {
    if ($LASTEXITCODE -ne 0) { throw "$label failed (exit $LASTEXITCODE)." }
}
$javac = Find-Tool 'java' 'bin/javac.exe' 'javac.exe'
$env:JAVA_HOME = Split-Path (Split-Path $javac -Parent) -Parent
$java = Join-Path $env:JAVA_HOME 'bin/java.exe'
$maven = Find-Tool 'maven' 'bin/mvn.cmd' 'mvn.cmd'
$npm = Find-Tool 'node' 'npm.cmd' 'npm.cmd'
$env:PATH = "$(Split-Path $npm -Parent);$env:JAVA_HOME\bin;$env:PATH"
$front = Join-Path $root 'frontend'
$backend = Join-Path $root 'backend'
$dist = Join-Path $front 'dist'
if ($Rebuild -or -not (Test-Path (Join-Path $dist 'index.html'))) {
    Push-Location $front
    try {
        if (Test-Path 'package-lock.json') { & $npm ci --no-audit --no-fund }
        else { & $npm install --no-audit --no-fund }
        Check-Exit 'Frontend dependencies'
        & $npm run build
        Check-Exit 'Frontend build'
    } finally { Pop-Location }
}
$jar = Get-ChildItem (Join-Path $backend 'target') -Filter '*.jar' -ErrorAction SilentlyContinue | Select-Object -First 1
if ($Rebuild -or -not $jar) {
    Push-Location $backend
    try {
        & $maven "-Dmaven.repo.local=$toolDir/m2" --batch-mode package
        Check-Exit 'Backend build'
    } finally { Pop-Location }
    $jar = Get-ChildItem (Join-Path $backend 'target') -Filter '*.jar' | Select-Object -First 1
}
if (-not $env:SPRING_DATASOURCE_URL) {
    & (Join-Path $PSScriptRoot 'start-postgres.ps1') -DbPort $DbPort
}
$base = "http://127.0.0.1:$Port"
$pidFile = Join-Path $runtime 'spring.pid'
if (Test-Path $pidFile) {
    $previous = Get-Process -Id ([int]([IO.File]::ReadAllText($pidFile))) -ErrorAction SilentlyContinue
    if ($previous -and $previous.ProcessName -eq 'java') {
        try { $existing = Invoke-RestMethod "$base/api/workspace" -TimeoutSec 3 } catch { $existing = $null }
        if ($null -ne $existing.revision) { Write-Host "APS already running at $base"; return }
    }
}
$listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,$Port)
try { $listener.Start() } finally { $listener.Stop() }
$env:SERVER_ADDRESS = '127.0.0.1'
$env:SERVER_PORT = "$Port"
$env:SPRING_WEB_RESOURCES_STATIC_LOCATIONS = ([Uri]::new($dist + [IO.Path]::DirectorySeparatorChar)).AbsoluteUri + ',classpath:/static/'
$app = Start-Process -FilePath $java -ArgumentList @('-jar', ('"' + $jar.FullName + '"')) -WorkingDirectory $backend -WindowStyle Hidden -RedirectStandardOutput (Join-Path $runtime 'spring.log') -RedirectStandardError (Join-Path $runtime 'spring.err.log') -PassThru
[IO.File]::WriteAllText($pidFile, "$($app.Id)")
for ($attempt = 0; $attempt -lt 90; $attempt++) {
    if ($app.HasExited) { throw "Spring exited. Check $runtime/spring.log and spring.err.log." }
    try {
        $state = Invoke-RestMethod "$base/api/workspace" -TimeoutSec 2
        if ($null -ne $state.revision) { Write-Host "APS ready at $base"; return }
    } catch {}
    Start-Sleep -Seconds 1
}
throw "Spring did not become ready. Check $runtime/spring.log."
