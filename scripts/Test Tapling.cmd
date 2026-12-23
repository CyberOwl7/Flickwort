@echo off
rem Runs the tests of the word engine and of the app.
setlocal
rem cmd reads this file while it runs, and getting the latest commits may rewrite it. A block is read as a whole.
(
  powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0_build.ps1" test %*
  if not defined CI if not defined REPODECK_NO_PAUSE pause
  exit /b
)
