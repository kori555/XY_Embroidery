@echo off
REM Startet das Stickprogramm per Doppelklick: der Server laeuft ohne Konsolenfenster,
REM die Oberflaeche oeffnet sich im Browser (Chrome/Edge als App-Fenster).
REM javaw statt java: sonst bliebe ein leeres Konsolenfenster offen stehen.

setlocal
cd /d "%~dp0"

if not exist "build\Stickprogramm.jar" (
    echo Das Projekt wurde noch nicht gebaut.
    echo Fuehre zuerst build.ps1 aus:
    echo     powershell -ExecutionPolicy Bypass -File build.ps1
    pause
    exit /b 1
)

set "JAVAW=javaw"
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\javaw.exe" set "JAVAW=%JAVA_HOME%\bin\javaw.exe"

start "" "%JAVAW%" -Dfile.encoding=UTF-8 -Djava.awt.headless=true -XX:+UseG1GC -XX:G1PeriodicGCInterval=15000 -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=30 -jar "build\Stickprogramm.jar"
endlocal
