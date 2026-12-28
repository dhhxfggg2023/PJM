@echo off
rem Focused verification for a code change. Serial by design (jacoco/test caches).
rem Usage: tools\verify.bat compile | guards | all | test --tests "pkg.Test" | :app:task
setlocal EnableExtensions
set RC=0
set ROOT=%~dp0..
if "%~1"=="" (
  echo Usage: tools\verify.bat compile ^| guards ^| all ^| test --tests "pkg.Test" ^| :app:task
  exit /b 2
)
set G=%ROOT%\tools\scripts\g.bat
if not exist "%G%" set G=%ROOT%\app\build\g.bat
pushd "%ROOT%"
if /I "%~1"=="compile" goto :compile
if /I "%~1"=="guards" goto :guards
if /I "%~1"=="test" goto :test
if /I "%~1"=="all" goto :all
call "%G%" %*
if errorlevel 1 set RC=%ERRORLEVEL%
goto :done

:compile
call "%G%" :app:compileDebugKotlin :app:compileDebugUnitTestKotlin :app:ktlintCheck :core:domain:ktlintCheck
if errorlevel 1 set RC=%ERRORLEVEL%
goto :done

:guards
call "%G%" :app:checkArchitecture :app:checkClassSizes :app:checkUnifiedComponents :app:checkSourceEncoding :app:checkDesignTokens
if errorlevel 1 set RC=%ERRORLEVEL%
goto :done

:test
rem Rebuild args token by token: cmd %* ignores SHIFT and would also pass literal "test" as a Gradle task.
shift
set "TEST_ARGS="
:test_args_loop
if "%~1"=="" goto :test_run
set "TEST_ARGS=%TEST_ARGS% %1"
shift
goto :test_args_loop
:test_run
call "%G%" :app:testDebugUnitTest %TEST_ARGS%
if errorlevel 1 set RC=%ERRORLEVEL%
goto :done

:all
call "%G%" :app:compileDebugKotlin :app:compileDebugUnitTestKotlin :app:ktlintCheck :core:domain:ktlintCheck
if errorlevel 1 set RC=%ERRORLEVEL%
if not "%RC%"=="0" goto :done
call "%G%" :app:checkArchitecture :app:checkClassSizes :app:checkUnifiedComponents :app:checkSourceEncoding :app:checkDesignTokens
if errorlevel 1 set RC=%ERRORLEVEL%
if not "%RC%"=="0" goto :done
call "%G%" :app:testDebugUnitTest
if errorlevel 1 set RC=%ERRORLEVEL%
goto :done

:done
popd
exit /b %RC%
