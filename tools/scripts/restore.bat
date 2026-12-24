@echo off
rem Deploy app/build forwarders from tracked tools/scripts (called on every g.bat run).
rem Only restores missing forwarders so we never thrash app/build contents.
setlocal EnableDelayedExpansion
set SRC=%~dp0
pushd "%~dp0..\.."
set "ROOT_DIR=%CD%"
popd
set DST=%ROOT_DIR%\app\build
if not exist "%DST%" mkdir "%DST%"
for %%F in (g.bat gate.bat gate4.bat gate-device.bat adb.bat shot.bat launch.bat start_p6.bat generate-baseline-profile.bat) do (
  if not exist "%DST%\%%F" call :make_forwarder "%%F"
)
for %%F in (adb5554.ps1 prune-artifacts.ps1 build-test-index.ps1) do (
  if not exist "%DST%\%%F" copy /Y "%SRC%%%F" "%DST%\%%F" >nul
)
exit /b 0

:make_forwarder
set F=%~1
echo @echo off > "%DST%\!F!"
echo call "%%~dp0..\..\tools\scripts\!F!" %%* >> "%DST%\!F!"
echo exit /b %%ERRORLEVEL%% >> "%DST%\!F!"
exit /b 0