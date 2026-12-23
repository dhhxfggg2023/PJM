@echo off
rem Launch PJM on emulator-5554 with a clean process, then screenshot.
setlocal
set NAME=%~1
if "%NAME%"=="" set NAME=launch.png
set HERE=%~dp0
pushd "%~dp0..\.."
set "ROOT_DIR=%CD%"
popd
set ADB=powershell -NoProfile -ExecutionPolicy Bypass -File "%HERE%adb5554.ps1"
set PKG=com.dhhxfggg.pjm
set APK=%ROOT_DIR%\app\build\outputs\apk\debug\app-debug.apk

set INSTALLED=
for /f "tokens=*" %%P in ('%ADB% shell "pm list packages %PKG%" 2^>nul ^| findstr /c:"package:%PKG%" ') do set INSTALLED=1
if not defined INSTALLED (
  if not exist "%APK%" (echo launch.bat: missing %APK% -- run: app\build\g.bat :app:assembleDebug & exit /b 3)
  %ADB% install -r "%APK%" >nul 2>&1
)
%ADB% shell "am force-stop %PKG%" >nul 2>&1
%ADB% shell "am start -n %PKG%/.MainActivity" >nul 2>&1
set PID=
for /l %%I in (1,1,30) do (
  if not defined PID (
    for /f "tokens=*" %%Q in ('%ADB% shell "pidof %PKG%" 2^>nul ^| findstr /r "^[0-9]" ') do set PID=%%Q
    if not defined PID timeout /t 1 /nobreak >nul
  )
)
if not defined PID (echo launch.bat: %PKG% did not start & exit /b 4)
echo launch.bat: running pid=%PID%
ping -n 6 127.0.0.1 >nul
call "%HERE%shot.bat" "%NAME%"
exit /b %ERRORLEVEL%