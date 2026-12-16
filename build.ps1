# Builds build/cf-server-packer.jar. Needs a JDK 21+ (javac and jar on PATH).
$ErrorActionPreference = 'Stop'
Set-Location -Path $PSScriptRoot

if (Test-Path build) { Remove-Item -Recurse -Force build }
New-Item -ItemType Directory -Force -Path build/classes | Out-Null

$sources = Get-ChildItem -Recurse -Filter *.java -Path src | ForEach-Object { $_.FullName }
& javac --release 21 -encoding UTF-8 -Xlint:all -Werror -d build/classes $sources
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

# version shown by the packer (read from VERSION; package.ps1 bumps it)
$version = (Get-Content -Raw VERSION).Trim()
[IO.File]::WriteAllText((Join-Path $PSScriptRoot 'build/classes/cfpacker/version.txt'), $version)

& jar --create --file build/cf-server-packer.jar --main-class cfpacker.Main -C build/classes .
if ($LASTEXITCODE -ne 0) { throw "jar failed" }

Write-Host "Built build/cf-server-packer.jar (version $version)"
