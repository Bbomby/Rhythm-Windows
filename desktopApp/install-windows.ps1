# Installs the built app for this Windows user (no admin, no WiX):
#   ./gradlew :desktopApp:createDistributable   then   powershell -File desktopApp\install-windows.ps1
# Copies build\compose\binaries\main\app\Rhythm to %LOCALAPPDATA%\Programs\Rhythm (an older copy is
# kept as Rhythm.bak.<timestamp>, only the latest one) and adds Start menu and desktop shortcuts.
$ErrorActionPreference = 'Stop'
$src = Join-Path $PSScriptRoot 'build\compose\binaries\main\app\Rhythm'
if (-not (Test-Path "$src\Rhythm.exe")) { throw "Build it first: gradlew :desktopApp:createDistributable" }
$dest = Join-Path $env:LOCALAPPDATA 'Programs\Rhythm'
Get-Process Rhythm -ErrorAction SilentlyContinue | Where-Object { $_.Path -like "$dest*" } | ForEach-Object { throw "Rhythm is running; close it first." }
# keep one previous install as a backup (Rhythm.bak.<timestamp>); older backups of this script are removed
if (Test-Path $dest) {
    Get-ChildItem (Split-Path $dest) -Directory -Filter 'Rhythm.bak.*' | Remove-Item -Recurse -Force
    Move-Item $dest "$dest.bak.$(Get-Date -Format yyyyMMdd-HHmmss)"
}
New-Item -ItemType Directory -Force (Split-Path $dest) | Out-Null
Copy-Item $src $dest -Recurse
$ws = New-Object -ComObject WScript.Shell
foreach ($lnk in @((Join-Path ([Environment]::GetFolderPath('Programs')) 'Rhythm.lnk'),
                   (Join-Path ([Environment]::GetFolderPath('Desktop')) 'Rhythm.lnk'))) {
    $s = $ws.CreateShortcut($lnk); $s.TargetPath = "$dest\Rhythm.exe"; $s.WorkingDirectory = $dest
    $s.IconLocation = "$dest\Rhythm.exe,0"; $s.Description = 'Rhythm music player'; $s.Save()
    "shortcut: $lnk"
}
"installed: $dest"
