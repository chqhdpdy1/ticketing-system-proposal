@echo off
setlocal
pushd "%~dp0"
powershell.exe -NoProfile -STA -ExecutionPolicy Bypass -File "%~dp0scripts\Start-Ticketing.ps1"
set "result=%errorlevel%"
popd
if not "%result%"=="0" pause
exit /b %result%
