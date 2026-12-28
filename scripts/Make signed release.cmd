@echo off
rem Makes a release from the latest commits: the APK that others can install, signed with your private key.
rem Suggests the next version, and puts the release on GitHub with the APK.
rem The first time, it offers to make the key.
setlocal
rem cmd reads this file while it runs, and getting the latest commits may rewrite it. A block is read as a whole.
rem In it, the exit code needs "call" and "!". A bare "exit /b" would say that all went well, also after an error.
(
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0_build.ps1" build release %*
  call set "CODE=%%errorlevel%%"
  setlocal EnableDelayedExpansion
  if not defined CI if not defined REPODECK_NO_PAUSE pause
  exit /b !CODE!
)
