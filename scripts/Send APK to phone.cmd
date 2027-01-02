@echo off
rem Sends the newest APK to your phone: installs it over USB, or shares it over Wi-Fi. Makes a new one first when
rem the code changed since. This is Flickwort (AIO), without internet. Add "online" for the regular one.
setlocal
rem cmd reads this file while it runs, and getting the latest commits may rewrite it. A block is read as a whole.
rem In it, the exit code needs "call" and "!". A bare "exit /b" would say that all went well, also after an error.
(
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0_send.ps1" %*
  call set "CODE=%%errorlevel%%"
  setlocal EnableDelayedExpansion
  if not defined CI if not defined REPODECK_NO_PAUSE pause
  exit /b !CODE!
)
