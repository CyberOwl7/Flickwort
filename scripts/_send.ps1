# SPDX-License-Identifier: GPL-3.0-only
# Sends the newest APK in apk/ to a phone: installs it over USB when a phone with USB debugging is connected, and
# otherwise shares it over Wi-Fi. Builds the APK first when there is none or the code changed since.
# Takes Flickwort (AIO), the one without internet, unless it is called with "online" for the regular Flickwort.

param([ValidateSet("offline", "online")][string]$Edition = "offline")

$ErrorActionPreference = "Stop"
$Root = Split-Path $PSScriptRoot -Parent
Set-Location -LiteralPath $Root
$OnWindows = $env:OS -eq "Windows_NT"

function Find-Apk {
  Get-ChildItem apk -Filter "Flickwort-*.apk" -ErrorAction SilentlyContinue |
    Where-Object { ($_.Name -match "-AIO[-.]") -eq ($Edition -eq "offline") } | Sort-Object LastWriteTime -Descending | Select-Object -First 1
}

function Test-Outdated($apk) {
  $sources = @(Get-ChildItem app, typing, engine, gradle -Recurse -File |
    Where-Object { $_.FullName.Substring($Root.Length) -notmatch '[\\/](build|target)[\\/]' })
  $sources += Get-ChildItem *.kts, gradle.properties
  [bool]($sources | Where-Object { $_.LastWriteTime -gt $apk.LastWriteTime } | Select-Object -First 1)
}

function Find-Adb {
  $name = if ($OnWindows) { "adb.exe" } else { "adb" }
  $sdks = @($env:ANDROID_HOME)
  if ($OnWindows) { $sdks += Join-Path $env:LOCALAPPDATA "Android\Sdk" }
  else { $sdks += "Android/Sdk", "Library/Android/sdk" | ForEach-Object { Join-Path ([Environment]::GetFolderPath("UserProfile")) $_ } }
  foreach ($sdk in $sdks | Where-Object { $_ }) {
    $adb = Join-Path $sdk "platform-tools/$name"
    if (Test-Path $adb) { return $adb }
  }
  return $null
}

try {
  $apk = Find-Apk
  if (-not $apk -or (Test-Outdated $apk)) {
    Write-Host $(if ($apk) { "The code changed since $($apk.Name) was built, so it is built again." } else { "There is no APK yet, so it is built first." })
    $kind = if ($apk -and $apk.Name -notmatch "-(preview|debug)\.apk$") { "release" } else { "preview" }
    $env:FLICKWORT_PULLED = "1" # send the code that is here
    $options = @("-NoProfile")
    if ($OnWindows) { $options += "-ExecutionPolicy", "Bypass" }
    & (Get-Process -Id $PID).Path @options -File (Join-Path $PSScriptRoot "_build.ps1") build $kind @(if ($kind -eq "release") { "current" })
    if ($LASTEXITCODE -ne 0) { throw "There is nothing to send, because the build failed." }
    $apk = Find-Apk
  }
  Write-Host "`nSending $($apk.Name)" -ForegroundColor Cyan

  $adb = Find-Adb
  if ($adb) {
    $ErrorActionPreference = "Continue" # adb says on stderr that it starts its server
    $phones = @(& $adb devices | Select-String "^(\S+)\tdevice$" | ForEach-Object { $_.Matches[0].Groups[1].Value })
    $ErrorActionPreference = "Stop"
    if ($phones.Count -gt 0) {
      foreach ($phone in $phones) {
        & $adb -s $phone install -r $apk.FullName
        if ($LASTEXITCODE -ne 0) { throw "Installing on $phone failed, see above." }
      }
      Write-Host "`nInstalled. Open Flickwort on the phone to set it up." -ForegroundColor Green
      exit 0
    }
  }

  Write-Host "No phone with USB debugging is connected, so the phone can get it over Wi-Fi."
  if (-not (Get-Command node -ErrorAction SilentlyContinue)) {
    throw "Sharing over Wi-Fi needs Node.js (https://nodejs.org). Or connect the phone with USB debugging on, or copy $($apk.FullName) to it."
  }
  & node (Join-Path $PSScriptRoot "_serve-apk.js") $apk.FullName
  if ($LASTEXITCODE -ne 0) { throw "Sharing the APK failed, see above." }
} catch {
  Write-Host "`n$($_.Exception.Message)" -ForegroundColor Red
  exit 1
}
exit 0
