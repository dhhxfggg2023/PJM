@echo off
setlocal
set AVD_NAME=%~1
if "%AVD_NAME%"=="" set AVD_NAME=Pixel_6
set EMU=
if defined ANDROID_HOME if exist "%ANDROID_HOME%\emulator\emulator.exe" set EMU=%ANDROID_HOME%\emulator\emulator.exe
if not defined EMU (
  for /f "usebackq tokens=1,* delims==" %%A in (`findstr /B /C:"sdk.dir=" "%~dp0..\..\local.properties" 2^>nul`) do set SDK_RAW=%%B
  call set SDK_RAW=%%SDK_RAW:\\=\%%
  call set SDK_RAW=%%SDK_RAW:\:=:%%
  if defined SDK_RAW if exist "%SDK_RAW%\emulator\emulator.exe" set EMU=%SDK_RAW%\emulator\emulator.exe
)
if not defined EMU (echo start_p6: emulator.exe not found (set ANDROID_HOME) & exit /b 1)
start "" "%EMU%" -avd %AVD_NAME% -no-snapshot-load
exit /b 0
