@echo off
setlocal
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0run-debug.ps1" %*
exit /b %ERRORLEVEL%
