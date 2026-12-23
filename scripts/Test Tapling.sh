#!/bin/sh
# Runs the tests of the word engine and of the app.
command -v pwsh >/dev/null || { echo "PowerShell 7 is needed: https://aka.ms/install-powershell" >&2; exit 1; }
exec pwsh -NoProfile -File "$(dirname "$0")/_build.ps1" test "$@"
