# Packs the modpack below into a tested server zip in .\output.
# Edit $Modpack, then run:  .\run.ps1
# (or right-click > Run with PowerShell)

# ---- settings -----------------------------------------------------------------

# CurseForge modpack link. Add /files/<id> at the end to pin one version.
$Modpack = 'https://www.curseforge.com/minecraft/modpacks/into-the-backrooms-found-footage-horror'

# Java installs to try, in order. The packer accepts only the version the pack's
# Minecraft version needs, so the right one is picked automatically.
$JavaCandidates = @(
    'C:\Program Files\Java\jdk-21'
    'C:\Program Files\Java\jdk-17.0.4'
    'C:\Program Files\Java\jre1.8.0_451'
    'C:\Program Files\Java\jdk-25.0.2'
)

# Any extra options, e.g. '--memory', '8G', '--test-timeout', '30', '--no-cdn'
$ExtraArgs = @()

# ---- end of settings ----------------------------------------------------------

$ErrorActionPreference = 'Stop'
Set-Location -Path $PSScriptRoot

# API key: this session's CURSEFORGE_API_KEY, else the one saved for your Windows user.
if (-not $env:CURSEFORGE_API_KEY) {
    $env:CURSEFORGE_API_KEY = [Environment]::GetEnvironmentVariable('CURSEFORGE_API_KEY', 'User')
}
if (-not $env:CURSEFORGE_API_KEY) {
    Write-Host "No CurseForge API key. Save one once with:"
    Write-Host "  [Environment]::SetEnvironmentVariable('CURSEFORGE_API_KEY', '<your key>', 'User')"
    exit 2
}

if (-not (Test-Path build\cf-server-packer.jar)) { & .\build.ps1 }

$code = 1
foreach ($java in $JavaCandidates) {
    if (-not (Test-Path $java)) { continue }
    Write-Host "== Trying Java at $java" -ForegroundColor Cyan
    & java -jar build\cf-server-packer.jar $Modpack --java $java @ExtraArgs
    $code = $LASTEXITCODE
    # exit code 5 = wrong Java version (or no bash): try the next Java
    if ($code -ne 5) { break }
}

if ($code -eq 0) {
    Write-Host "`nDone. Zip is in $PSScriptRoot\output" -ForegroundColor Green
} else {
    Write-Host "`nFailed with exit code $code (see README.md, 'Exit codes')." -ForegroundColor Red
}
exit $code
