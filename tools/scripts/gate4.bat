@echo off
setlocal EnableExtensions
rem Full gate (O16). Serial only: never pass --parallel.
rem Runs 4 merged Gradle invocations, then prints all 12 X_* markers in canonical order.
set HERE=%~dp0
pushd "%HERE%..\.."
set "ROOT_DIR=%CD%"
popd
set RC=0
set MARKDIR=%ROOT_DIR%\app\build\gate4
if not exist "%MARKDIR%" mkdir "%MARKDIR%" >nul 2>&1
del /q "%MARKDIR%\group_*.markers" >nul 2>&1
call "%HERE%restore.bat"

call :run_group g1g2
call :run_group guards
call :run_group tests
call :run_group tail

for %%M in (X_COMPILE X_KTLINT X_GUARD X_ENCODING X_ARCH X_DESIGN X_CLASS_SIZE X_TEST X_TEST_RELEASE X_COVERAGE X_LINT X_RELEASE_R8) do call :print_marker %%M

echo ALL_DONE
rem Release daemon heap after full gate so it does not linger idle for hours
call "%HERE%g.bat" --stop >nul 2>&1
exit /b %RC%

:run_group
set "NAME=%~1"
powershell -NoProfile -ExecutionPolicy Bypass -File "%HERE%Run-GateGroup.ps1" -SpecFile "%HERE%gate4-groups\%NAME%.json"
exit /b 0

:print_marker
set "M=%~1"
set "VAL="
for /f "tokens=2 delims==" %%V in ('findstr /B /C:"%M%=" "%MARKDIR%\group_*.markers" 2^>nul') do set "VAL=%%V"
if not defined VAL set "VAL=1"
echo %M%=%VAL%
if "%VAL%"=="1" set RC=1
exit /b 0
