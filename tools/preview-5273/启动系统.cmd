@echo off
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Start.ps1"
if errorlevel 1 (
 pause
 exit /b 1
)
start "" "http://127.0.0.1:5273/#/platform"
