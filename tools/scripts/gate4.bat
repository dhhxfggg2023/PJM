@echo off
rem Full gate. Serial only -- parallel runs corrupt jacoco .exec snapshots.
rem Read the X_* markers to decide pass/fail.
setlocal
set HERE=%~dp0
pushd "%~dp0..\.."
set "ROOT_DIR=%CD%"
popd
pushd "%ROOT_DIR%"
set G=%HERE%g.bat
set RC=0

echo ===== G1 COMPILE =====
call "%G%" :app:compileDebugKotlin :app:compileDebugUnitTestKotlin :app:compileDebugAndroidTestKotlin
if errorlevel 1 (echo X_COMPILE=1 & set RC=1 & goto :done)
echo X_COMPILE=0

echo ===== G2 KTLINT =====
call "%G%" :app:ktlintCheck
if errorlevel 1 (echo X_KTLINT=1 & set RC=1 & goto :done)
echo X_KTLINT=0

echo ===== G2b UNIFIED-COMPONENT GUARD =====
call "%G%" :app:checkUnifiedComponents
if errorlevel 1 (echo X_GUARD=1 & set RC=1 & goto :done)
echo X_GUARD=0

echo ===== G2c SOURCE-ENCODING GUARD =====
call "%G%" :app:checkSourceEncoding
if errorlevel 1 (echo X_ENCODING=1 & set RC=1 & goto :done)
echo X_ENCODING=0

echo ===== G2e ARCHITECTURE GUARD =====
call "%G%" :app:checkArchitecture
if errorlevel 1 (echo X_ARCH=1 & set RC=1 & goto :done)
echo X_ARCH=0

echo ===== G2d DESIGN TOKENS =====
call "%G%" :app:checkDesignTokens
if errorlevel 1 (echo X_DESIGN=1 & set RC=1 & goto :done)
echo X_DESIGN=0

echo ===== G2f CLASS SIZE GUARD =====
call "%G%" :app:checkClassSizes
if errorlevel 1 (echo X_CLASS_SIZE=1 & set RC=1 & goto :done)
echo X_CLASS_SIZE=0

echo ===== G3 TEST =====
call "%G%" :app:testDebugUnitTest
if errorlevel 1 (echo X_TEST=1 & set RC=1 & goto :done)
echo X_TEST=0

echo ===== G3b RELEASE TEST =====
call "%G%" :app:testReleaseUnitTest
if errorlevel 1 (echo X_TEST_RELEASE=1 & set RC=1 & goto :done)
echo X_TEST_RELEASE=0

echo ===== G4 LINT =====
call "%G%" :app:lintDebug
if errorlevel 1 (echo X_LINT=1 & set RC=1 & goto :done)
echo X_LINT=0

echo ===== G5 COVERAGE REPORT =====
call "%G%" :app:jacocoTestReport
if errorlevel 1 (echo X_COVERAGE=1 & set RC=1 & goto :done)
if not exist "app\build\reports\jacoco\jacocoTestReport\jacocoTestReport.xml" (echo X_COVERAGE=1 & set RC=1 & goto :done)
echo X_COVERAGE=0

echo ===== G6 RELEASE R8 PACKAGE =====
call "%G%" :app:assembleRelease
if errorlevel 1 (echo X_RELEASE_R8=1 & set RC=1 & goto :done)
echo X_RELEASE_R8=0

:done
popd
echo ALL_DONE
exit /b %RC%