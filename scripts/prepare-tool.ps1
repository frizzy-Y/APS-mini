param([Parameter(Mandatory)][ValidateSet('java','maven','node','postgres')][string]$Name)
$ErrorActionPreference = 'Stop'
$toolDir = Join-Path (Split-Path $PSScriptRoot -Parent) '.tools'
$definition = @{
  java = @('https://corretto.aws/downloads/resources/17.0.21.1.2/amazon-corretto-17.0.21.1.2-windows-x64-jdk.zip','bin/javac.exe')
  maven = @('https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.9/apache-maven-3.9.9-bin.zip','bin/mvn.cmd')
  node = @('https://nodejs.org/dist/v22.16.0/node-v22.16.0-win-x64.zip','node.exe')
  postgres = @('https://repo.maven.apache.org/maven2/io/zonky/test/postgres/embedded-postgres-binaries-windows-amd64/17.5.0/embedded-postgres-binaries-windows-amd64-17.5.0.jar','bin/pg_ctl.exe')
}
$dest = Join-Path $toolDir $Name
if (Test-Path (Join-Path $dest $definition[$Name][1])) { return }
New-Item -ItemType Directory -Force -Path $dest | Out-Null
$archive = Join-Path $toolDir "$Name.download"
$ProgressPreference = 'SilentlyContinue'
$downloaded = $false
for ($attempt = 1; $attempt -le 3 -and -not $downloaded; $attempt++) {
    try {
        Invoke-WebRequest -Uri $definition[$Name][0] -OutFile $archive -UseBasicParsing -TimeoutSec 900
        $downloaded = $true
    } catch {
        if ($attempt -eq 3) { throw }
        Start-Sleep -Seconds $attempt
    }
}
if ($Name -eq 'postgres') {
    $entry = (& tar.exe -tf $archive) | Where-Object { $_ -match '\.txz$|\.tar\.xz$' } | Select-Object -First 1
    if (-not $entry) { throw 'PostgreSQL binary archive missing.' }
    & tar.exe -xf $archive -C $toolDir $entry
    if ($LASTEXITCODE) { throw 'PostgreSQL archive extraction failed.' }
    & tar.exe -xf (Join-Path $toolDir $entry) -C $dest
} else {
    & tar.exe -xf $archive --strip-components 1 -C $dest
}
if ($LASTEXITCODE -or -not (Test-Path (Join-Path $dest $definition[$Name][1]))) { throw "Extraction failed: $Name" }
