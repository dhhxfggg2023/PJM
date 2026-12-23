@echo off
rem adb wrapper alias -> adb5554.ps1 (pinned to emulator-5554).
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0adb5554.ps1" %*
exit /b %ERRORLEVEL%
