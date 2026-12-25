@echo off
rem Full rebuild from scratch, for when builds misbehave: deletes all build outputs and caches, builds the APK and
rem runs the tests.
setlocal
rem cmd reads this file while it runs, and getting the latest commits may rewrite it. A block is read as a whole.
(
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0_build.ps1" rebuild %*
  if not defined CI if not defined REPODECK_NO_PAUSE pause
  exit /b
)
