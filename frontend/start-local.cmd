@echo off
setlocal
cd /d "%~dp0" || exit /b 1
set "PATH=%~dp0..\.tools\node;%PATH%"
call npm.cmd run dev:local
exit /b %errorlevel%
