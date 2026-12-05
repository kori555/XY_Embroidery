# build.ps1 — übersetzt das Stickprogramm und packt build\Stickprogramm.jar (Windows).
#
# Gegenstück zu build.sh. Keine Bibliotheken, kein Maven/Gradle: ein JDK 21 genügt. Die
# Weboberfläche (src\main\resources\web) kommt mit ins JAR.
#
# Aufruf:  .\build.ps1          Programm bauen
#          .\build.ps1 test     zusätzlich alle Tests übersetzen und ausführen

param([string]$Mode = '')

$ErrorActionPreference = 'Stop'

if ($Mode -ne '' -and $Mode -ne 'test') {
    Write-Host "Aufruf: .\build.ps1 [test]" -ForegroundColor Red
    exit 2
}

$root        = $PSScriptRoot
$srcDir      = Join-Path $root 'src\main\java'
$resDir      = Join-Path $root 'src\main\resources'
$testDir     = Join-Path $root 'src\test\java'
$classes     = Join-Path $root 'build\classes'
$testClasses = Join-Path $root 'build\test-classes'
$jarPath     = Join-Path $root 'build\Stickprogramm.jar'

# JDK finden.
#
# Unter Windows liegen java.exe und javac.exe oft nur als Weiterleitung in
# C:\Program Files\Common Files\Oracle\Java\javapath — jar.exe fehlt dort. Deshalb wird das
# echte JDK-Verzeichnis über java.home ermittelt statt über den PATH. Es zählt nur ein JDK,
# dessen javac mindestens Version 21 meldet.
function Test-Jdk([string]$bin) {
    if (-not $bin -or -not (Test-Path (Join-Path $bin 'jar.exe')) -or -not (Test-Path (Join-Path $bin 'javac.exe'))) {
        return $false
    }
    $out = (& (Join-Path $bin 'javac.exe') -version 2>&1 | Out-String)
    if ($out -match 'javac (\d+)') { return [int]$Matches[1] -ge 21 }
    return $false
}

function Get-JdkBin {
    if ($env:JAVA_HOME) {
        $bin = Join-Path $env:JAVA_HOME 'bin'
        if (Test-Jdk $bin) { return $bin }
    }
    if (-not (Get-Command java -ErrorAction SilentlyContinue)) { return $null }
    $line = & java -XshowSettings:properties -version 2>&1 |
            Select-String -Pattern '^\s*java\.home\s*=' | Select-Object -First 1
    if (-not $line) { return $null }
    # Nicht $home nennen: das ist in PowerShell eine schreibgeschützte Variable.
    $javaHomePath = ($line.ToString() -split '=', 2)[1].Trim()
    $bin = Join-Path $javaHomePath 'bin'
    if (Test-Jdk $bin) { return $bin }
    return $null
}

$jdkBin = Get-JdkBin
if (-not $jdkBin) {
    Write-Host "FEHLER: Es wurde kein vollständiges JDK 21 (oder neuer) gefunden." -ForegroundColor Red
    Write-Host "Eine JRE genügt nicht (jar.exe muss vorhanden sein). Setze notfalls JAVA_HOME auf das JDK."
    exit 1
}
$javacExe = Join-Path $jdkBin 'javac.exe'
$jarExe   = Join-Path $jdkBin 'jar.exe'
$javaExe  = Join-Path $jdkBin 'java.exe'
Write-Host "[..]   JDK: $jdkBin"

# Gleiche Warnstufe wie beim Entwickeln: jede Warnung ist ein Hinweis auf einen Fehler.
$javacOpts = @('-encoding', 'UTF-8', '-Xlint:all', '-Xlint:-this-escape', '-Xlint:-serial')

# Quelldateien als Argumentdatei: in Anführungszeichen und mit „/“ (in Argumentdateien ist „\“
# ein Fluchtzeichen).
function Write-Sources([string]$dir, [string]$listFile) {
    $files = Get-ChildItem -Path $dir -Filter *.java -Recurse | ForEach-Object { '"' + ($_.FullName -replace '\\', '/') + '"' }
    $utf8 = New-Object System.Text.UTF8Encoding($false)
    [System.IO.File]::WriteAllLines($listFile, [string[]]$files, $utf8)
    return $files.Count
}

# ------------------------------------------------------------------ Übersetzen
if (Test-Path $classes) { Remove-Item -Recurse -Force $classes }
New-Item -ItemType Directory -Force -Path $classes | Out-Null

$sourceList = Join-Path $root 'build\sources.txt'
$count = Write-Sources $srcDir $sourceList
Write-Host "[..]   Übersetze $count Quelldateien ..."
& $javacExe @javacOpts -d $classes "@$sourceList"
if ($LASTEXITCODE -ne 0) {
    Write-Host "FEHLER: Übersetzung fehlgeschlagen." -ForegroundColor Red
    exit 1
}
if (Test-Path $resDir) {
    Copy-Item -Path (Join-Path $resDir '*') -Destination $classes -Recurse -Force
}

# ----------------------------------------------------------------------- Packen
# Läuft das Programm noch, hält es das JAR offen und Windows verweigert das Überschreiben.
# Das vorher prüfen und verständlich melden statt mit einem Java-Stacktrace.
if (Test-Path $jarPath) {
    try {
        $probe = [System.IO.File]::Open($jarPath, 'Open', 'ReadWrite', 'None')
        $probe.Close()
    } catch {
        Write-Host ""
        Write-Host "FEHLER: build\Stickprogramm.jar ist gerade in Benutzung." -ForegroundColor Red
        Write-Host "Das Programm läuft vermutlich noch. Beende es (Fenster schließen) und baue erneut."
        exit 1
    }
}

& $jarExe --create --file $jarPath --main-class stick.App -C $classes .
if ($LASTEXITCODE -ne 0) {
    Write-Host "FEHLER: JAR konnte nicht gepackt werden." -ForegroundColor Red
    exit 1
}
Write-Host ("[ok]   build\Stickprogramm.jar ({0:N0} KB)" -f ((Get-Item $jarPath).Length / 1KB)) -ForegroundColor Green

# ------------------------------------------------------------------------ Tests
if ($Mode -eq 'test') {
    if (Test-Path $testClasses) { Remove-Item -Recurse -Force $testClasses }
    New-Item -ItemType Directory -Force -Path $testClasses | Out-Null
    $testList = Join-Path $root 'build\test-sources.txt'
    $count = Write-Sources $testDir $testList
    Write-Host "[..]   Übersetze $count Testdateien ..."
    & $javacExe @javacOpts -cp $classes -d $testClasses "@$testList"
    if ($LASTEXITCODE -ne 0) {
        Write-Host "FEHLER: Übersetzung der Tests fehlgeschlagen." -ForegroundColor Red
        exit 1
    }
    Write-Host "[..]   Tests laufen ..."
    # Die Tests lesen samples\ relativ zum Projektordner.
    Push-Location $root
    try {
        & $javaExe -Xmx6g -Djava.awt.headless=true -cp "$classes;$testClasses" stick.testkit.TestRunner $testClasses
        exit $LASTEXITCODE
    } finally {
        Pop-Location
    }
}

Write-Host ""
Write-Host "Starten:"
Write-Host "  .\run.ps1                                        (Oberfläche im Browser)"
Write-Host "  .\run.ps1 --cli bild.png muster.dst --width 80   (Kommandozeile)"
Write-Host "  StickConverter.bat                               (Doppelklick, ohne Konsole)"
