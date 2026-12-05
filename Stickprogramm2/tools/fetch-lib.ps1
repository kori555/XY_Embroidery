# fetch-lib.ps1
# Holt die beiden benoetigten JARs nach lib/.
#
#   lib/PEmbroider.jar  - aus PEmbroider_for_Processing_3.zip (GitHub, ~61 MB Download)
#   lib/core.jar        - Processing-3-Core, direkt aus dem PEmbroider-Repo
#
# Beide stammen aus demselben Repository-Stand und passen damit garantiert
# zusammen. Das Skript ist idempotent: vorhandene Dateien werden uebersprungen.
#
# Aufruf:  .\tools\fetch-lib.ps1        bzw.  .\tools\fetch-lib.ps1 -Force

param([switch]$Force)

$ErrorActionPreference = 'Stop'
$ProgressPreference    = 'SilentlyContinue'   # sonst bremst die Fortschrittsanzeige den Download massiv

$root   = Split-Path -Parent $PSScriptRoot
$libDir = Join-Path $root 'lib'
$tmpDir = Join-Path $root 'build\tmp-fetch'

$RAW  = 'https://raw.githubusercontent.com/CreativeInquiry/PEmbroider/master'
$ZIP_URL  = "$RAW/distribution/PEmbroider/download/PEmbroider_for_Processing_3.zip"
$CORE_URL = "$RAW/lib/core.jar"

New-Item -ItemType Directory -Force -Path $libDir | Out-Null

function Test-Jar([string]$path) {
    # Ein gueltiges JAR ist eine ZIP-Datei und beginnt mit "PK".
    if (-not (Test-Path $path)) { return $false }
    $bytes = Get-Content -Path $path -AsByteStream -TotalCount 2
    return ($bytes.Length -eq 2 -and $bytes[0] -eq 0x50 -and $bytes[1] -eq 0x4B)
}

# ---------------------------------------------------------------- core.jar
$corePath = Join-Path $libDir 'core.jar'
if ((Test-Jar $corePath) -and -not $Force) {
    Write-Host "[ok]   lib/core.jar ist bereits vorhanden."
} else {
    Write-Host "[..]   Lade Processing core.jar ..."
    Invoke-WebRequest -Uri $CORE_URL -OutFile $corePath
    if (-not (Test-Jar $corePath)) { throw "core.jar ist keine gueltige JAR-Datei." }
    Write-Host ("[ok]   lib/core.jar ({0:N1} MB)" -f ((Get-Item $corePath).Length / 1MB))
}

# ---------------------------------------------------------- PEmbroider.jar
$pembPath = Join-Path $libDir 'PEmbroider.jar'
if ((Test-Jar $pembPath) -and -not $Force) {
    Write-Host "[ok]   lib/PEmbroider.jar ist bereits vorhanden."
} else {
    New-Item -ItemType Directory -Force -Path $tmpDir | Out-Null
    $zipPath = Join-Path $tmpDir 'PEmbroider_for_Processing_3.zip'

    Write-Host "[..]   Lade PEmbroider_for_Processing_3.zip (~61 MB, das dauert einen Moment) ..."
    Invoke-WebRequest -Uri $ZIP_URL -OutFile $zipPath

    Write-Host "[..]   Entpacke PEmbroider.jar ..."
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::OpenRead($zipPath)
    try {
        # Im Zip liegt das JAR unter PEmbroider/library/PEmbroider.jar
        $entry = $zip.Entries | Where-Object { $_.FullName -like '*/library/PEmbroider.jar' } | Select-Object -First 1
        if (-not $entry) {
            $entry = $zip.Entries | Where-Object { $_.Name -eq 'PEmbroider.jar' } | Select-Object -First 1
        }
        if (-not $entry) { throw "PEmbroider.jar wurde im Archiv nicht gefunden." }
        [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $pembPath, $true)
    } finally {
        $zip.Dispose()
    }

    Remove-Item -Recurse -Force $tmpDir
    if (-not (Test-Jar $pembPath)) { throw "PEmbroider.jar ist keine gueltige JAR-Datei." }
    Write-Host ("[ok]   lib/PEmbroider.jar ({0:N0} KB)" -f ((Get-Item $pembPath).Length / 1KB))
}

Write-Host ""
Write-Host "Fertig. Naechster Schritt:  .\build.ps1"
