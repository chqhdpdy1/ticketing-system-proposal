@echo off
setlocal
pushd "%~dp0app"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0app\scripts\Start-Ticketing.ps1" -SiteOnly
set "result=%errorlevel%"
popd
if not "%result%"=="0" pause
exit /b %result%
