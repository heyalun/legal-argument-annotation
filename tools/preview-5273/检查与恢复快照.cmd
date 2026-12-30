@echo off
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0Recover-Snapshot.ps1" -Interactive
pause
