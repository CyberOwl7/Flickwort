#!/bin/sh
# Makes a release from the latest commits: the APK that others can install, signed with your private key.
# Suggests the next version, and puts the release on GitHub with the APK.
# The first time, it offers to make the key.
command -v pwsh >/dev/null || { echo "PowerShell 7 is needed: https://aka.ms/install-powershell" >&2; exit 1; }
exec pwsh -NoProfile -File "$(dirname "$0")/_build.ps1" build release "$@"
