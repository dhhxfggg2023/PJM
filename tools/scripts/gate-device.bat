@echo off
setlocal
set HERE=%~dp0
pushd "%~dp0..\.."
set "ROOT_DIR=%CD%"
popd
set ANDROID_SERIAL=emulator-5554
set PJM_DEVICE_GATE=1
powershell -NoProfile -ExecutionPolicy Bypass -File "%HERE%adb5554.ps1" shell getprop sys.boot_completed
if errorlevel 1 (
  echo Device gate aborted: emulator-5554 not ready.
  exit /b 1
)
pushd "%ROOT_DIR%"
call "%HERE%g.bat" :app:connectedDebugAndroidTest
set RC=%ERRORLEVEL%
popd
exit /b %RC%