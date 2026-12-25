@echo off
rem Sends the newest APK to your phone: installs it over USB, or shares it over Wi-Fi. Makes a new one first when
rem the code changed since.
setlocal
rem cmd reads this file while it runs, and getting the latest commits may rewrite it. A block is read as a whole.
(
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0_send.ps1" %*
  if not defined CI if not defined REPODECK_NO_PAUSE pause
  exit /b
)
