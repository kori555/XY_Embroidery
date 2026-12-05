# run.ps1 — startet das Stickprogramm (Windows).
#
#   .\run.ps1                                        öffnet die Oberfläche im Browser
#   .\run.ps1 --no-browser --stay                    nur der Server (Adresse wird angezeigt)
#   .\run.ps1 --cli bild.png muster.dst --width 60   rechnet ohne Oberfläche
#   .\run.ps1 --help                                 zeigt alle Optionen

$ErrorActionPreference = 'Stop'

$jar = Join-Path $PSScriptRoot 'build\Stickprogramm.jar'
if (-not (Test-Path $jar)) {
    Write-Host "Stickprogramm.jar fehlt — das Projekt wurde noch nicht gebaut." -ForegroundColor Yellow
    Write-Host "Baue es mit:  .\build.ps1"
    exit 1
}

# Java finden: JAVA_HOME zuerst, sonst der PATH. Mindestens Version 21.
$java = $null
if ($env:JAVA_HOME -and (Test-Path (Join-Path $env:JAVA_HOME 'bin\java.exe'))) {
    $java = Join-Path $env:JAVA_HOME 'bin\java.exe'
} elseif (Get-Command java -ErrorAction SilentlyContinue) {
    $java = (Get-Command java).Source
}
$version = if ($java) { (& $java -version 2>&1 | Out-String) } else { '' }
if (-not ($version -match 'version "(\d+)') -or [int]$Matches[1] -lt 21) {
    Write-Host "FEHLER: Es wurde keine Java-Laufzeit 21 (oder neuer) gefunden." -ForegroundColor Red
    exit 1
}

# UTF-8 in der Konsole, sonst werden Umlaute und das Mal-Zeichen zu Fragezeichen.
# headless: der Server braucht keine Grafik, die Oberfläche läuft im Browser.
$prev = [Console]::OutputEncoding
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
try {
    & $java -Dfile.encoding=UTF-8 -Djava.awt.headless=true -XX:+UseG1GC -XX:G1PeriodicGCInterval=15000 -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=30 -jar $jar @args
    exit $LASTEXITCODE
} finally {
    [Console]::OutputEncoding = $prev
}
