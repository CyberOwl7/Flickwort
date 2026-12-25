#!/bin/sh
# Builds Flickwort: gets the latest commits, then makes the optimized release build of the APK in the apk folder.
# Add "debug" for a debug build.
command -v pwsh >/dev/null || { echo "PowerShell 7 is needed: https://aka.ms/install-powershell" >&2; exit 1; }
exec pwsh -NoProfile -File "$(dirname "$0")/_build.ps1" build "$@"
