@echo off
rem Makes the private key that signed releases need, and keeps it on this computer, outside the repository.
rem If there is a key already, it is only checked and never replaced.
setlocal
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0_build.ps1" key %*
if not defined CI if not defined REPODECK_NO_PAUSE pause
exit /b
