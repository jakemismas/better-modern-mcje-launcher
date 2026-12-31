@echo off
REM MCJE Launcher Windows Installer Build
REM Run this script to build the Windows installer

echo.
echo MCJE Launcher Windows Installer Build
echo ======================================
echo.

REM Check if PowerShell is available
where powershell >nul 2>&1
if %ERRORLEVEL% NEQ 0 (
    echo ERROR: PowerShell is required but not found.
    echo Please install PowerShell or run the build script manually.
    timeout /t 60
    exit /b 1
)

REM Run the PowerShell build script
powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "%~dp0build-installer.ps1" %*
set "RESULT=%ERRORLEVEL%"

REM Time to read the result after a double-click, but never wait for a key for ever
timeout /t 60
exit /b %RESULT%
