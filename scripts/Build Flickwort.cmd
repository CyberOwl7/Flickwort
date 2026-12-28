@echo off
rem Builds Flickwort: gets the latest commits, then makes the optimized release build of the APK in the apk folder.
rem Add "debug" for a debug build.
setlocal
rem cmd reads this file while it runs, and getting the latest commits may rewrite it. A block is read as a whole.
rem In it, the exit code needs "call" and "!". A bare "exit /b" would say that all went well, also after an error.
(
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0_build.ps1" build %*
  call set "CODE=%%errorlevel%%"
  setlocal EnableDelayedExpansion
  if not defined CI if not defined REPODECK_NO_PAUSE pause
  exit /b !CODE!
)
