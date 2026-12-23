@echo off
rem Screenshot on emulator-5554 via adb5554.ps1 (single quoted remote command).
setlocal
set NAME=%~1
if "%NAME%"=="" (
  echo usage: shot.bat ^<local-name.png^>
  exit /b 2
)
set HERE=%~dp0
set OUT=%HERE%shots\
if not exist "%OUT%" mkdir "%OUT%"
set REMOTE=/data/local/tmp/pjm-shot.png

powershell -NoProfile -ExecutionPolicy Bypass -File "%HERE%adb5554.ps1" shell "rm -f %REMOTE%" >nul 2>&1
powershell -NoProfile -ExecutionPolicy Bypass -File "%HERE%adb5554.ps1" shell "screencap -p %REMOTE%" >nul 2>&1

set SIZE=
for /f "tokens=*" %%S in ('powershell -NoProfile -ExecutionPolicy Bypass -File "%HERE%adb5554.ps1" shell "stat -c %%s %REMOTE%" 2^>nul ^| findstr /r "^[0-9]" ') do set SIZE=%%S
if not defined SIZE (echo shot.bat: device wrote no file at %REMOTE% & exit /b 3)
if "%SIZE%"=="0" (echo shot.bat: device wrote an EMPTY file at %REMOTE% & exit /b 3)

powershell -NoProfile -ExecutionPolicy Bypass -File "%HERE%adb5554.ps1" pull "%REMOTE%" "%OUT%%NAME%" >nul 2>&1
if not exist "%OUT%%NAME%" (echo shot.bat: pull failed & exit /b 4)
for %%A in ("%OUT%%NAME%") do set LOCAL=%%~zA
if not "%LOCAL%"=="%SIZE%" (echo shot.bat: size mismatch remote=%SIZE% local=%LOCAL% & exit /b 5)
echo shot.bat: %OUT%%NAME% (%LOCAL% bytes)
exit /b 0
