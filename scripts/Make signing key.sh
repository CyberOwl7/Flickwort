#!/bin/sh
# Makes the private key that signed releases need, and keeps it on this computer, outside the repository.
# If there is a key already, it is only checked and never replaced.
command -v pwsh >/dev/null || { echo "PowerShell 7 is needed: https://aka.ms/install-powershell" >&2; exit 1; }
exec pwsh -NoProfile -File "$(dirname "$0")/_build.ps1" key "$@"
