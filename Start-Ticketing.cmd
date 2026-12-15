@echo off
setlocal
pushd "%~dp0"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\Start-Ticketing.ps1" -SiteOnly
set "result=%errorlevel%"
popd
if not "%result%"=="0" pause
exit /b %result%
