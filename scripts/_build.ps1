# SPDX-License-Identifier: GPL-3.0-only
# Shared by the scripts in this folder: sets up the tools, builds the APK and runs the tests, on Windows (Windows
# PowerShell 5.1 or PowerShell 7) and on Linux and macOS (PowerShell 7).
#
#   _build.ps1 build [preview|release|debug]   both APKs into apk/, optimized unless it says debug
#   _build.ps1 build release [version]         the same for a release, and asks for the version unless it is given
#   _build.ps1 test                            tests of the word engine (cargo) and of the app (Gradle)
#   _build.ps1 rebuild                         deletes every build output and cache, builds the APK, runs the tests
#   _build.ps1 key                             makes the key for signed releases, unless there is one
#   _build.ps1 setup                           only checks the tools, and on Windows gets the missing ones
#   _build.ps1 choose release [version]        only for .github/workflows/release.yml: says which version comes next,
#   _build.ps1 publish release <version>       and publishes the signed files that are in apk/
#
# There are two apps: Flickwort downloads languages and updates itself (Gradle calls it online), and Flickwort (AIO) has all
# languages and no network permission (offline). The language-*.zip and translation-*.zip next to them are what Flickwort
# downloads, so a release needs them too.
#
# "build" and "rebuild" first get the latest commits of the checked-out branch. CI=1 skips that, and asks nothing.
#
# A release needs a version: a number such as 0.2.0, or patch, minor, major, beta, rc or release for the next one of that
# kind. "current" keeps the version, and neither asks nor records anything, as with CI=1. _version.ps1 has the details.
#
# Releases are signed with a private key that is only on this computer, in ~/.android/flickwort-release.jks. Its password
# is in flickwort-release.password.txt next to it, or in FLICKWORT_KEYSTORE_PASSWORD.

param(
  [Parameter(Position = 0)][string]$Command = "build",
  [Parameter(Position = 1)][string]$Variant = "preview",
  [Parameter(Position = 2)][string]$Version = ""
)

$ErrorActionPreference = "Stop"
$ProgressPreference = "SilentlyContinue"
$Root = Split-Path $PSScriptRoot -Parent
Set-Location -LiteralPath $Root
$OnWindows = $env:OS -eq "Windows_NT"
$OldBranch = $null
$IsNewKey = $false
$Gradlew = Join-Path $Root $(if ($OnWindows) { "gradlew.bat" } else { "gradlew" })

function Step($message) { Write-Host "`n==> $message" -ForegroundColor Cyan }
function Warn($message) { Write-Host $message -ForegroundColor Yellow }
function Has($program) { [bool](Get-Command $program -ErrorAction SilentlyContinue) }

# Runs a program, and stops with $why when it fails.
function Invoke-Native($why, $program) {
  & $program @args
  if ($LASTEXITCODE -ne 0) { throw $why }
}

. (Join-Path $PSScriptRoot "_version.ps1")

# --- The latest commits -------------------------------------------------------------------------------------------
# Only ever a fast-forward: with local commits or changes in the way, git says so and the local copy is built.
function Update-FromGitHub {
  if ($env:CI -or $env:FLICKWORT_PULLED -or -not (Has git) -or -not (Test-Path .git)) { return }
  $ErrorActionPreference = "Continue" # git writes its progress to stderr
  $branch = & git symbolic-ref --short -q HEAD
  if (-not $branch) { return }
  Step "Getting the latest $branch from GitHub"
  $before = & git rev-parse HEAD
  & git pull --ff-only origin $branch
  if ($LASTEXITCODE -ne 0) {
    Warn "Couldn't get the latest $branch, git's message above says why. Building the copy on this computer."
    return
  }
  if ((& git rev-parse HEAD) -eq $before) { return }
  # start again, because this script may have changed too
  $env:FLICKWORT_PULLED = "1"
  $options = @("-NoProfile")
  if ($OnWindows) { $options += "-ExecutionPolicy", "Bypass" }
  & (Get-Process -Id $PID).Path @options -File $PSCommandPath $Command $Variant @(if ($Version) { $Version })
  exit $LASTEXITCODE
}

# Warns when the checked-out branch is one that main has moved past, because pulling it never brings anything new.
function Test-OldBranch {
  if ($env:CI -or -not (Has git) -or -not (Test-Path .git)) { return }
  $ErrorActionPreference = "Continue"
  $branch = & git symbolic-ref --short -q HEAD
  if (-not $branch -or $branch -eq "main") { return }
  & git fetch --quiet origin main 2>&1 | Out-Null
  if ($LASTEXITCODE -ne 0) { return }
  & git merge-base --is-ancestor HEAD FETCH_HEAD
  if ($LASTEXITCODE -ne 0) { return } # it has commits of its own
  $behind = [int](& git rev-list --count HEAD..FETCH_HEAD)
  if ($behind -eq 0) { return }
  $script:OldBranch = "This is an old Flickwort: main has everything on $branch and $behind newer commits. Switch to main to build the newest one."
  Warn "`n$OldBranch"
}

# --- Java ---------------------------------------------------------------------------------------------------------
# The tests need Java 21: older versions take some emoji apart.
function Test-Jdk($folder) {
  $javac = if ($OnWindows) { "bin\javac.exe" } else { "bin/javac" }
  $about = Join-Path $folder "release"
  if (-not (Test-Path (Join-Path $folder $javac)) -or -not (Test-Path $about)) { return $false }
  "$(Get-Content -Raw -LiteralPath $about)" -match 'JAVA_VERSION="(\d+)' -and [int]$Matches[1] -ge 21
}

function Find-Jdk {
  if ($env:JAVA_HOME -and (Test-Jdk $env:JAVA_HOME)) { return $env:JAVA_HOME }
  if (-not $OnWindows) { return $null }
  $folders = foreach ($vendor in "Eclipse Adoptium", "Microsoft", "Java") {
    Get-ChildItem (Join-Path $env:ProgramFiles $vendor) -Directory -Filter "jdk-*" -ErrorAction SilentlyContinue |
      Sort-Object Name -Descending | ForEach-Object { $_.FullName }
  }
  $studio = Join-Path $env:ProgramFiles "Android\Android Studio\jbr"
  @($folders) + $studio | Where-Object { $_ -and (Test-Jdk $_) } | Select-Object -First 1
}

function Initialize-Java {
  Step "Checking Java"
  $jdk = Find-Jdk
  if (-not $jdk -and $OnWindows -and (Has winget)) {
    Write-Host "Getting Temurin JDK 21 with winget..."
    & winget install --id EclipseAdoptium.Temurin.21.JDK -e --accept-package-agreements --accept-source-agreements | Out-Host
    $jdk = Find-Jdk
  }
  if ($jdk) {
    $env:JAVA_HOME = $jdk
    $env:PATH = (Join-Path $jdk "bin") + [IO.Path]::PathSeparator + $env:PATH
  }
  if (-not (Has javac)) { throw "No Java development kit found. Get JDK 21 from https://adoptium.net, then run this again." }
  $ErrorActionPreference = "Continue"
  $version = "$(& javac -version 2>&1)"
  $ErrorActionPreference = "Stop"
  if ($version -notmatch "javac (\d+)" -or [int]$Matches[1] -lt 21) { throw "JDK 21 or newer is needed (https://adoptium.net), this is '$version'." }
  Write-Host $version
}

# --- Rust ---------------------------------------------------------------------------------------------------------
function Initialize-Rust([bool]$forPhones) {
  Step "Checking Rust"
  # a program started from the desktop may not have cargo on its PATH
  $cargoHome = if ($env:CARGO_HOME) { $env:CARGO_HOME } else { Join-Path ([Environment]::GetFolderPath("UserProfile")) ".cargo" }
  if (-not (Has cargo)) { $env:PATH = (Join-Path $cargoHome "bin") + [IO.Path]::PathSeparator + $env:PATH }
  if (-not (Has cargo)) { throw "Rust was not found. Get it from https://rustup.rs, then run this again." }
  Invoke-Native "cargo doesn't work, see above." cargo --version
  if (-not $forPhones) { return }
  if (-not (Has rustup)) { Warn "No rustup here, so Rust's Android targets can't be checked."; return }
  $targets = "aarch64-linux-android", "armv7-linux-androideabi", "x86_64-linux-android"
  $present = @(& rustup target list --installed)
  $missing = @($targets | Where-Object { $present -notcontains $_ })
  if ($missing.Count -gt 0) { Invoke-Native "Couldn't get Rust's Android targets, see above." rustup target add @missing }
}

# --- Android SDK --------------------------------------------------------------------------------------------------
function Get-NdkVersion {
  (Select-String -LiteralPath (Join-Path $Root "app/build.gradle.kts") -Pattern 'ndkVersion = "(.+)"').Matches[0].Groups[1].Value
}

function Get-SdkFolder {
  if ($env:ANDROID_HOME) { return $env:ANDROID_HOME }
  if ($OnWindows) { return Join-Path $env:LOCALAPPDATA "Android\Sdk" }
  foreach ($folder in "Android/Sdk", "Library/Android/sdk") {
    $sdk = Join-Path ([Environment]::GetFolderPath("UserProfile")) $folder
    if (Test-Path $sdk) { return $sdk }
  }
  throw "No Android SDK found. Get Android Studio, or the command-line tools and set ANDROID_HOME."
}

# Gradle gets the other packages by itself once the license is accepted.
function Test-Sdk($sdk, $ndk) {
  (Test-Path (Join-Path $sdk "licenses/android-sdk-license")) -and
    (Test-Path (Join-Path $sdk "platform-tools")) -and
    (Test-Path (Join-Path $sdk "ndk/$ndk/source.properties"))
}

function Install-SdkPackages($manager, $sdk, $packages) {
  $ErrorActionPreference = "Continue" # it writes notices to stderr, and Test-Sdk checks the result
  $yes = 1..80 | ForEach-Object { "y" }
  if ($OnWindows) {
    # cmd.exe splits names at ";" unless they are quoted, which PowerShell doesn't do
    $file = Join-Path $env:TEMP "flickwort-sdkmanager.cmd"
    $names = ($packages | ForEach-Object { "`"$_`"" }) -join " "
    Set-Content -LiteralPath $file -Encoding ASCII -Value @(
      "@echo off",
      "call `"$manager`" `"--sdk_root=$sdk`" --licenses >nul",
      "call `"$manager`" `"--sdk_root=$sdk`" $names"
    )
    $yes | & $file 2>&1 | Out-Host
    Remove-Item -LiteralPath $file
  } else {
    $yes | & $manager "--sdk_root=$sdk" --licenses 2>&1 | Out-Null
    $yes | & $manager "--sdk_root=$sdk" @packages 2>&1 | Out-Host
  }
}

function Initialize-Sdk {
  $sdk = Get-SdkFolder
  $ndk = Get-NdkVersion
  Step "Checking the Android SDK in $sdk"
  $env:ANDROID_HOME = $sdk
  if (-not (Test-Sdk $sdk $ndk)) {
    Write-Host "Getting NDK $ndk and accepting the Android licenses. The first time this is a big download..."
    $name = if ($OnWindows) { "sdkmanager.bat" } else { "sdkmanager" }
    $managers = @((Join-Path $sdk "cmdline-tools/latest/bin/$name"))
    if ($OnWindows) {
      # Google's newest command-line tools come without sdkmanager, so keep a copy of the ones that have it
      $own = Join-Path $env:LOCALAPPDATA "Flickwort\cmdline-tools"
      $managers += Join-Path $own "cmdline-tools\bin\sdkmanager.bat"
      if (-not ($managers | Where-Object { Test-Path $_ })) {
        $zip = Join-Path $env:TEMP "flickwort-cmdline-tools.zip"
        Invoke-WebRequest -UseBasicParsing "https://dl.google.com/android/repository/commandlinetools-win-11076708_latest.zip" -OutFile $zip
        Expand-Archive -LiteralPath $zip -DestinationPath $own -Force
        Remove-Item -LiteralPath $zip
      }
    }
    foreach ($manager in $managers) {
      if ((Test-Path $manager) -and -not (Test-Sdk $sdk $ndk)) {
        Install-SdkPackages $manager $sdk @("platform-tools", "ndk;$ndk")
      }
    }
    if (-not (Test-Sdk $sdk $ndk)) {
      throw "Couldn't set up the Android SDK. In Android Studio, open Settings > Languages & Frameworks > Android SDK > SDK Tools, check 'Show Package Details' and get NDK $ndk and Android SDK Platform-Tools. Then run this again."
    }
  }
  Write-Host "NDK $ndk"
}

function Initialize-Tools {
  Initialize-Java
  Initialize-Rust $true
  Initialize-Sdk
}

# --- The release key ----------------------------------------------------------------------------------------------
# Phones only install an update that is signed with the same key as the app they have. So a key is never replaced, and
# only made after asking.
function New-ReleaseKey($key, $passwordFile) {
  Warn "There is no release key at $key."
  Write-Host "Every release has to be signed with the same key, or phones refuse the update. If you already have one, say no and"
  Write-Host "copy flickwort-release.jks and flickwort-release.password.txt to $(Split-Path $key -Parent)."
  $answer = if ($env:CI) { "" } else { Read-Answer "Make a new key now? [y/N]" "n" }
  if ($answer -notmatch "^y") { throw "No key was made. Signed releases need one." }

  New-Item -ItemType Directory -Force (Split-Path $key -Parent) | Out-Null
  if (Test-Path $passwordFile) { # its key may still turn up in a backup
    Move-Item -LiteralPath $passwordFile "$passwordFile.old-$(Get-Date -Format "yyyy-MM-dd-HHmmss")"
  }
  $bytes = New-Object byte[] 24
  $random = [Security.Cryptography.RandomNumberGenerator]::Create()
  $random.GetBytes($bytes)
  $random.Dispose()
  $env:FLICKWORT_KEYSTORE_PASSWORD = [BitConverter]::ToString($bytes).Replace("-", "").ToLowerInvariant()
  # stored first, because a key without its password is worthless
  [IO.File]::WriteAllText($passwordFile, $env:FLICKWORT_KEYSTORE_PASSWORD)
  $ErrorActionPreference = "Continue" # keytool writes its progress to stderr
  & keytool -genkeypair -keystore $key -storetype PKCS12 "-storepass:env" FLICKWORT_KEYSTORE_PASSWORD -alias flickwort `
    -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=Flickwort" 2>&1 | ForEach-Object { "$_" } | Out-Host
  $ErrorActionPreference = "Stop"
  if ($LASTEXITCODE -ne 0 -or -not (Test-Path $key)) {
    Remove-Item -LiteralPath $passwordFile
    throw "Couldn't make the release key, see above."
  }
  if (-not $OnWindows) { & chmod 600 $key $passwordFile }
  $script:IsNewKey = $true
}

# Tells Gradle about the key. Makes one first if there is none and the user wants that.
function Initialize-ReleaseKey {
  Step "Checking the release key"
  $folder = Join-Path ([Environment]::GetFolderPath("UserProfile")) ".android"
  $script:Key = Join-Path $folder "flickwort-release.jks"
  $script:PasswordFile = Join-Path $folder "flickwort-release.password.txt"
  if (-not (Test-Path $Key)) { New-ReleaseKey $Key $PasswordFile }
  elseif (-not $env:FLICKWORT_KEYSTORE_PASSWORD) {
    if (-not (Test-Path $PasswordFile)) { throw "The password of the release key is missing. Put it into $PasswordFile." }
    $env:FLICKWORT_KEYSTORE_PASSWORD = [IO.File]::ReadAllText($PasswordFile).Trim()
  }
  $ErrorActionPreference = "Continue"
  & keytool -list -keystore $Key "-storepass:env" FLICKWORT_KEYSTORE_PASSWORD -alias flickwort 2>&1 | Out-Null
  $ErrorActionPreference = "Stop"
  if ($LASTEXITCODE -ne 0) { throw "The password doesn't open the release key $Key, or the key in it is not called 'flickwort'." }
  $env:FLICKWORT_KEYSTORE_FILE = $Key
  Write-Host $Key
}

# Makes sure that a phone will accept the APK, and shows whose key signed it.
function Test-Signature($apk) {
  $signer = Get-ChildItem (Join-Path $env:ANDROID_HOME "build-tools/*/lib/apksigner.jar") | Sort-Object LastWriteTime | Select-Object -Last 1
  if (-not $signer) { throw "The signature can't be checked, because the Android SDK has no apksigner." }
  $ErrorActionPreference = "Continue"
  $about = & java -jar $signer.FullName verify --print-certs $apk 2>&1 | ForEach-Object { "$_" }
  $ErrorActionPreference = "Stop"
  if ($LASTEXITCODE -ne 0) { $about | Out-Host; throw "The APK is not signed properly, see above." }
  $about | Where-Object { $_ -match "certificate SHA-256 digest: (\w+)" } | ForEach-Object { Write-Host "Signed with the key $($Matches[1])" }
}

function Show-KeyWarning {
  if (-not $script:IsNewKey) { return }
  Warn "`nNew release key. Copy these two files to a safe place now, such as a USB stick and a password manager:"
  Warn "  $Key"
  Warn "  $PasswordFile"
  Warn "Without them, nobody can ever update the app again. Whoever else has them can make fake updates, so share them with nobody."
}

# --- Commands -----------------------------------------------------------------------------------------------------
function Build-Apk($variant) {
  Step "Building the $variant APKs"
  $task = ":app:assemble" + $variant.Substring(0, 1).ToUpperInvariant() + $variant.Substring(1)
  Invoke-Native "The build failed, see above." $Gradlew $task
  $outputs = Join-Path $Root "app/build/outputs"
  $metadata = Join-Path $outputs "apk/offline/$variant/output-metadata.json"
  $version = (Get-Content -Raw -LiteralPath $metadata | ConvertFrom-Json).elements[0].versionName -replace "-$variant$", ""
  # never in the place of a release's own APK, which may still have to go to GitHub
  if ($variant -eq "release" -and -not $IsNewRelease -and -not (Test-ReleaseCode $version)) { $version += "-unreleased" }
  $ending = if ($variant -eq "release") { "" } else { "-$variant" }
  New-Item -ItemType Directory -Force (Join-Path $Root "apk") | Out-Null
  $script:Apks = @() # not returned: capturing the output would take the console away from Gradle
  foreach ($edition in "online", "offline") {
    $name = "Flickwort-$version" + $(if ($edition -eq "offline") { "-AIO" }) + "$ending.apk"
    $apk = Join-Path $Root "apk/$name"
    Copy-Item -LiteralPath (Join-Path $outputs "apk/$edition/$variant/app-$edition-$variant.apk") -Destination $apk -Force
    (Get-Item -LiteralPath $apk).LastWriteTime = Get-Date # when it was built, also if Gradle had nothing to do
    if ($variant -eq "release") { Test-Signature $apk }
    $script:Apks += $apk
  }
  if ($variant -eq "release") {
    foreach ($download in Get-ChildItem (Join-Path $outputs "languages/*.zip")) {
      Copy-Item -LiteralPath $download.FullName -Destination (Join-Path $Root "apk/Flickwort-$version-$($download.Name)") -Force
    }
  }
}

# Takes the APKs of an earlier run that made them but didn't get them to GitHub.
function Use-ReleaseFiles {
  $script:Apks = @(Get-ReleaseFiles $NewVersion | Where-Object { $_ -like "*.apk" })
  foreach ($apk in $Apks) {
    Step "Checking $apk"
    Test-Signature $apk
  }
}

function Show-Apks { foreach ($apk in $Apks) { Write-Host "`nBuilt: $apk" -ForegroundColor Green } }

function Invoke-Tests {
  Step "Testing the word engine"
  Push-Location engine
  try { Invoke-Native "The word engine's tests failed, see above." cargo test --locked } finally { Pop-Location }
  Step "Testing the app"
  Invoke-Native "The app's tests failed, see above." $Gradlew :typing:test :app:testOfflineDebugUnitTest :app:testOnlineDebugUnitTest
  Write-Host "`nAll tests passed." -ForegroundColor Green
}

function Remove-BuildOutputs {
  Step "Deleting build outputs and caches"
  if (Has java) {
    $ErrorActionPreference = "Continue"
    & $Gradlew --stop | Out-Null # it keeps files open
    $ErrorActionPreference = "Stop"
  }
  foreach ($folder in "apk", "build", "app/build", "typing/build", "engine/target", ".gradle", ".kotlin") {
    if (-not (Test-Path $folder)) { continue }
    Write-Host "  $folder"
    try { Remove-Item -LiteralPath $folder -Recurse -Force }
    catch { throw "Couldn't delete ${folder}. Close Android Studio and anything else that uses it, then run this again. $($_.Exception.Message)" }
  }
}

try {
  $Variant = $Variant.ToLowerInvariant()
  if ($Variant -notin "preview", "release", "debug") { throw "Unknown kind of build '$Variant'. Use preview, release or debug." }
  if ($Version -and $Variant -ne "release") { throw "Only a release can have a version of its own." }
  $env:FLICKWORT_VERSION = $null
  $IsOnGitHub = $Command -in "choose", "publish"
  if ($IsOnGitHub -and ($Variant -ne "release" -or -not $env:GITHUB_ACTIONS)) { throw "$Command is only for releases that GitHub makes." }
  $IsNewRelease = $Variant -eq "release" -and $Version -ne "current" -and -not $env:CI
  if ($env:CI -and -not $IsOnGitHub -and $Version -and $Version -ne "current") { throw "With CI=1, a release always has the version in version.properties." }
  switch ($Command) {
    "build" {
      Update-FromGitHub
      Test-OldBranch
      if ($IsNewRelease) { Select-Version $Version }
      Initialize-Tools
      if ($Variant -eq "release") { Initialize-ReleaseKey }
      if ($IsNewRelease) { Confirm-Release }
      if ($IsNewRelease -and $HasFiles) { Use-ReleaseFiles } else { Build-Apk $Variant }
      if ($IsNewRelease) { Save-Version; Publish-Release }
      Show-Apks
      if ($OldBranch) { Warn $OldBranch }
      Show-KeyWarning
    }
    "test" {
      Initialize-Java
      Initialize-Rust $false
      Initialize-Sdk
      Invoke-Tests
    }
    "rebuild" {
      Update-FromGitHub
      Test-OldBranch
      if ($IsNewRelease) { Select-Version $Version }
      Initialize-Tools
      if ($Variant -eq "release") { Initialize-ReleaseKey }
      if ($IsNewRelease) { Confirm-Release }
      if ($IsNewRelease -and $HasFiles) { throw "Flickwort $NewVersion has its APKs already. Run Make signed release to finish it." }
      Remove-BuildOutputs
      Build-Apk $Variant
      Invoke-Tests
      if ($IsNewRelease) { Save-Version; Publish-Release }
      Show-Apks
      if ($OldBranch) { Warn $OldBranch }
      Show-KeyWarning
    }
    "key" {
      Initialize-Java # keytool comes with it
      Initialize-ReleaseKey
      if ($IsNewKey) { Show-KeyWarning }
      else {
        Write-Host "`nYou already have a release key, and it works. Nothing was changed. Keep a copy of it and of its password in a safe place:" -ForegroundColor Green
        Write-Host "  $Key"
        if (Test-Path $PasswordFile) { Write-Host "  $PasswordFile" }
      }
    }
    "setup" { Initialize-Tools }
    "choose" {
      Select-Version $Version
      if ($PageState -eq "complete") { throw "Flickwort $NewVersion is released already." }
      Add-Content -LiteralPath $env:GITHUB_OUTPUT "version=$NewVersion"
    }
    "publish" { Publish-FromGitHub $Version }
    default { throw "Unknown command '$Command'. Use build, test, rebuild, key or setup." }
  }
} catch {
  Write-Host "`n$($_.Exception.Message)" -ForegroundColor Red
  if ($env:GITHUB_ACTIONS) { Write-Host "::error::$($_.Exception.Message)" }
  exit 1
}
exit 0
