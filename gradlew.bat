@if "%DEBUG%"=="" @echo off
setlocal
set DIRNAME=%~dp0
if "%DIRNAME%"=="" set DIRNAME=.
set APP_HOME=%DIRNAME%
for %%i in ("%APP_HOME%") do set APP_HOME=%%~fi

set GRADLE_BIN=C:\Users\Sanjay\.gradle\wrapper\dists\gradle-9.2.1-bin\2t0n5ozlw9xmuyvbp7dnzaxug\gradle-9.2.1\bin\gradle.bat
if exist "%GRADLE_BIN%" (
    call "%GRADLE_BIN%" %*
) else (
    echo Gradle binary not found.
    exit /b 1
)
endlocal
