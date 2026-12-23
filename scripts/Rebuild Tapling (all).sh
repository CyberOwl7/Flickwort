#!/bin/sh
# Full rebuild from scratch, for when builds misbehave: deletes all build outputs and caches, builds the APK and
# runs the tests.
command -v pwsh >/dev/null || { echo "PowerShell 7 is needed: https://aka.ms/install-powershell" >&2; exit 1; }
exec pwsh -NoProfile -File "$(dirname "$0")/_build.ps1" rebuild "$@"
