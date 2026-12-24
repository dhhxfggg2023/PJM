@echo off
rem Generate the Baseline Profile on emulator-5554 ONLY (O10).
rem
rem Why this wrapper exists:
rem   :app:generateReleaseBaselineProfile runs an instrumentation test through
rem   connectedNonMinifiedReleaseAndroidTest, which targets EVERY attached device.
rem   With a second device online it picks one at random -- it actually dispatched to
rem   the forbidden MuMu instance and died on INSTALL_FAILED_UPDATE_INCOMPATIBLE.
rem   Pinning ANDROID_SERIAL is the only way to make the choice deterministic.
rem
rem Hard rules mirrored from gate-device.bat:
rem   - only emulator-5554 is allowed;
rem   - MuMu (127.0.0.1:16416) is never read or written (adb.bat enforces it).
rem   - refuse to run when the emulator is offline instead of falling back.
setlocal EnableExtensions
set SERIAL=emulator-5554
set ADB=%~dp0adb.bat
if not exist "%ADB%" (echo X_DEVICE=1 & echo adb not found: %ADB% & exit /b 1)

call "%ADB%" get-state >nul 2>&1
if errorlevel 1 (
  echo X_DEVICE=1
  echo %SERIAL% is not connected. Start it first, e.g.:
  echo   app\build\start_p6.bat Pixel_6
  exit /b 1
)

rem Wait for full boot: package installs fail during boot animation.
set /a TRIES=0
:waitboot
for /f "usebackq delims=" %%b in (`call "%ADB%" shell "getprop sys.boot_completed" 2^>nul`) do set BOOT=%%b
if "%BOOT%"=="1" goto ready
set /a TRIES+=1
if %TRIES% GEQ 120 (echo X_DEVICE=1 & echo %SERIAL% did not finish booting & exit /b 1)
timeout /t 2 /nobreak >nul
goto waitboot

:ready
echo serial=%SERIAL% boot=ok
rem ANDROID_SERIAL makes ddmlib target only this device.
set ANDROID_SERIAL=%SERIAL%
call app\build\g.bat :app:generateReleaseBaselineProfile
if errorlevel 1 (echo X_BASELINE_PROFILE=1 & exit /b 1)
echo X_BASELINE_PROFILE=0
exit /b 0
