@echo off
rem Forward to Invoke-Gate.ps1 (machine-independent JDK/Gradle resolution + device gate).
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0Invoke-Gate.ps1" %*
exit /b %ERRORLEVEL%
