@echo off
rem Focused verification for a code change. Serial by design (jacoco/test caches).
rem Usage: tools\verify.bat <task1> [task2 ...]
rem   tools\verify.bat compile
rem   tools\verify.bat test --tests "com.dhhxfggg.pjm.ChatServiceTest"
rem   tools\verify.bat guards
rem   tools\verify.bat all
rem Or pass raw gradle tasks: tools\verify.bat :app:compileDebugKotlin :app:ktlintCheck
setlocal EnableExtensions
set RC=0
set ROOT=%~dp0..
if "%~1"=="" (
  echo Usage: tools\verify.bat compile ^| guards ^| all ^| test --tests "pkg.Test" ^| :app:task
  exit /b 2
)
set G=%ROOT%\app\build\g.bat
if not exist "%G%" (
  if exist "%ROOT%\tools\pjm-build\restore.bat" call "%ROOT%\tools\pjm-build\restore.bat" >nul
)
if /I "%~1"=="compile" (
  call "%G%" :app:compileDebugKotlin :app:compileDebugUnitTestKotlin :app:ktlintCheck
  set RC=%ERRORLEVEL%
  goto :done
)
if /I "%~1"=="guards" (
  call "%G%" :app:checkArchitecture :app:checkClassSizes :app:checkUnifiedComponents :app:checkSourceEncoding :app:checkDesignTokens
  set RC=%ERRORLEVEL%
  goto :done
)
if /I "%~1"=="test" (
  call "%G%" :app:testDebugUnitTest %2 %3 %4 %5 %6 %7 %8 %9
  set RC=%ERRORLEVEL%
  goto :done
)
if /I "%~1"=="all" (
  call "%G%" :app:compileDebugKotlin :app:compileDebugUnitTestKotlin :app:ktlintCheck
  if errorlevel 1 (set RC=1 & goto :done)
  call "%G%" :app:checkArchitecture :app:checkClassSizes :app:checkUnifiedComponents :app:checkSourceEncoding :app:checkDesignTokens
  if errorlevel 1 (set RC=1 & goto :done)
  call "%G%" :app:testDebugUnitTest
  set RC=%ERRORLEVEL%
  goto :done
)
call "%G%" %*
set RC=%ERRORLEVEL%
:done
exit /b %RC%
