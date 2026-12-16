@echo off
rem cf-server-packer: double-click, paste a CurseForge modpack link, get a tested server zip
rem plus a <ModpackName>_payload folder. Both go to the "output" folder, logs to "logs",
rem both next to this file.
setlocal
cd /d "%~dp0"
title cf-server-packer

echo ============================================================
echo   cf-server-packer
echo   Turns a CurseForge modpack link into a tested server zip.
echo ============================================================
echo.

rem ---- the packer jar: next to this file (package), else build\ (source checkout) ----
set "JAR=cf-server-packer.jar"
if exist "%JAR%" goto :have_jar
set "JAR=build\cf-server-packer.jar"
if exist "%JAR%" goto :have_jar
if not exist build.ps1 (
    echo cf-server-packer.jar is missing. Put it in the same folder as this file.
    goto :end_fail
)
echo Building the packer (first run only)...
powershell -NoProfile -ExecutionPolicy Bypass -File build.ps1
if errorlevel 1 (
    echo.
    echo Build failed. Building needs a JDK 21 or newer with javac on PATH.
    goto :end_fail
)
:have_jar

rem ---- a Java 21+ that can run the packer -----------------------------------
set "RUNJAVA="
java -cp "%JAR%" cfpacker.Main --help >nul 2>&1 && set "RUNJAVA=java"
for /d %%D in ("%ProgramFiles%\Java\*" "%ProgramFiles%\Eclipse Adoptium\*" "%ProgramFiles%\Microsoft\*" "%ProgramFiles%\Zulu\*" "%ProgramFiles%\Amazon Corretto\*" "%ProgramFiles%\BellSoft\*") do (
    if not defined RUNJAVA if exist "%%~D\bin\java.exe" "%%~D\bin\java.exe" -cp "%JAR%" cfpacker.Main --help >nul 2>&1 && set "RUNJAVA=%%~D\bin\java.exe"
)
if not defined RUNJAVA (
    echo Java 21 or newer is needed to run the packer, and none was found.
    echo Install Eclipse Temurin 21 from https://adoptium.net and run this again.
    goto :end_fail
)

rem ---- CurseForge API key -------------------------------------------------
rem The key is typed here, not in a PowerShell or bash command, so its $ characters
rem are kept exactly as pasted.
if defined CURSEFORGE_API_KEY goto :have_key
echo No CurseForge API key is set up on this PC yet.
call :enter_key
if errorlevel 1 goto :end_fail
:have_key

rem ---- ask for the modpack and run ------------------------------------------
:ask
echo.
set "URL="
set /p "URL=Paste the CurseForge modpack link and press Enter: "
if not defined URL goto :ask
set "URL=%URL:"=%"
set "RESUME="

:run
for /f %%T in ('powershell -NoProfile -Command "Get-Date -Format yyyy-MM-dd_HH-mm-ss"') do set "STAMP=%%T"
set "LOG=logs\pack_%STAMP%.log"
echo.
if defined RESUME (echo Retrying %URL% from the step that failed) else echo Packing %URL%
echo Log: %~dp0%LOG%
echo.

"%RUNJAVA%" -jar "%JAR%" "%URL%" --log "%LOG%" --verbose %RESUME%
set "CODE=%errorlevel%"

echo.
if "%CODE%"=="0" (
    echo DONE. The server zip and the ModpackName_payload folder are in %~dp0output
    start "" "%~dp0output"
) else (
    echo FAILED with exit code %CODE%. The reason is above and in the log:
    echo   %~dp0%LOG%
    if "%CODE%"=="2" echo   Check the link: it must be a CurseForge modpack page, like https://www.curseforge.com/minecraft/modpacks/name
    if "%CODE%"=="3" echo   CurseForge could not be reached. Check your internet connection, then retry.
    if "%CODE%"=="8" echo   CurseForge rejected the API key: the lines above say what looks wrong with it.
    if "%CODE%"=="4" echo   Some mods could not be downloaded: download them from the links above into the blocked-mods folder, then retry.
    if "%CODE%"=="5" echo   A program is missing on this PC: install what the message above names, then retry.
    if "%CODE%"=="6" echo   The server failed to start: usually a client-only mod. Remove it from the server folder named above, or add it to the client-only list, then retry.
    if "%CODE%"=="7" echo   Some file or folder names use characters that are not allowed: rename them in the server folder named above, then retry.
)

rem ---- retry from the failed step, keeping fixes made by hand -------------------
set "CANRETRY="
for %%C in (3 4 5 6 7) do if "%CODE%"=="%%C" set "CANRETRY=1"
if defined CANRETRY (
    echo.
    echo Fix the problem first; this window can stay open. Retrying does not download the pack again,
    echo so changes you made in the server folder are kept.
    choice /c RN /m "Press R to retry from the step that failed, or N to stop"
    if not errorlevel 2 (
        set "RESUME=--resume"
        goto :run
    )
)

if "%CODE%"=="8" (
    echo.
    choice /c YN /m "Enter a new API key now and try this modpack again"
    if not errorlevel 2 (
        call :enter_key
        if not errorlevel 1 goto :run
    )
)

echo.
choice /c YN /m "Pack another modpack"
if errorlevel 2 goto :eof
goto :ask

rem ---- asks for a key, offers to save it; errorlevel 1 if nothing was entered ----
:enter_key
set "NEWKEY="
set /p "NEWKEY=Paste your CurseForge API key and press Enter: "
if not defined NEWKEY exit /b 1
set "CURSEFORGE_API_KEY=%NEWKEY%"
set "NEWKEY="
choice /c YN /m "Save the key on this PC so you are not asked again"
if errorlevel 2 exit /b 0
setx CURSEFORGE_API_KEY "%CURSEFORGE_API_KEY%" >nul && echo Saved.
exit /b 0

:end_fail
echo.
pause
exit /b 1
