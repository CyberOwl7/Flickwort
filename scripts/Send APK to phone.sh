#!/bin/sh
# Sends the newest APK to your phone: installs it over USB, or shares it over Wi-Fi. Makes a new one first when
# the code changed since. This is Flickwort (AIO), without internet. Add "online" for the regular one.
command -v pwsh >/dev/null || { echo "PowerShell 7 is needed: https://aka.ms/install-powershell" >&2; exit 1; }
exec pwsh -NoProfile -File "$(dirname "$0")/_send.ps1" "$@"
