# Builds the colleague package: dist\cf-server-packer-<version>.zip
#
# Every run bumps the version in VERSION first (1.0.2 -> 1.0.3), so no two
# packages share a version. Use -Minor (1.0.3 -> 1.1.0) or -Major (-> 2.0.0)
# for bigger changes. Commit the changed VERSION file afterwards.
#
#   powershell -ExecutionPolicy Bypass -File package.ps1
param([switch]$Minor, [switch]$Major)
$ErrorActionPreference = 'Stop'
Set-Location -Path $PSScriptRoot

# ---- bump VERSION ---------------------------------------------------------
$old = (Get-Content -Raw VERSION).Trim()
if ($old -notmatch '^(\d+)\.(\d+)\.(\d+)$') { throw "VERSION must look like 1.2.3, not '$old'" }
$ma = [int]$Matches[1]; $mi = [int]$Matches[2]; $pa = [int]$Matches[3]
if ($Major) { $ma++; $mi = 0; $pa = 0 } elseif ($Minor) { $mi++; $pa = 0 } else { $pa++ }
$version = "$ma.$mi.$pa"
$name = "cf-server-packer-$version"
if (Test-Path "dist\$name.zip") { throw "dist\$name.zip already exists; check VERSION ($old)" }
[IO.File]::WriteAllText((Join-Path $PSScriptRoot 'VERSION'), "$version`n")
Write-Host "Version $old -> $version"

# ---- build the jar with the new version -------------------------------------
try {
    & (Join-Path $PSScriptRoot 'build.ps1')
} catch {
    [IO.File]::WriteAllText((Join-Path $PSScriptRoot 'VERSION'), "$old`n")
    throw "Build failed, VERSION left at $old`: $_"
}

# ---- assemble dist\<name>\ and zip it ---------------------------------------
$dir = Join-Path $PSScriptRoot "dist\$name"
if (Test-Path $dir) { Remove-Item -Recurse -Force $dir }
New-Item -ItemType Directory -Force $dir | Out-Null
Copy-Item build\cf-server-packer.jar, clientonly.txt $dir
$utf8 = New-Object Text.UTF8Encoding $false
foreach ($f in 'pack.bat', 'package\README.txt') {
    # Windows line endings for files colleagues open in Notepad / cmd
    $text = [IO.File]::ReadAllText((Join-Path $PSScriptRoot $f)) -replace "`r?`n", "`r`n"
    [IO.File]::WriteAllText((Join-Path $dir (Split-Path $f -Leaf)), $text, $utf8)
}
# entries written one by one with "/" separators: Windows PowerShell's
# Compress-Archive and ZipFile.CreateFromDirectory store backslashes, which
# some unzip tools don't handle
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
$stream = [IO.File]::Open((Join-Path $PSScriptRoot "dist\$name.zip"), [IO.FileMode]::CreateNew)
$zip = New-Object IO.Compression.ZipArchive($stream, [IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($f in Get-ChildItem -File $dir) {
        [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $f.FullName, "$name/$($f.Name)",
            [IO.Compression.CompressionLevel]::Optimal)
    }
} finally {
    $zip.Dispose()
    $stream.Dispose()
}

Write-Host "Created dist\$name.zip"
Write-Host "Remember to commit the VERSION change (now $version)."
