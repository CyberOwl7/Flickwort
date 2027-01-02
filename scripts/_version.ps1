# SPDX-License-Identifier: GPL-3.0-only
# The version of a release, used by _build.ps1: suggests the next one, checks what was typed, and records it once the
# APK is made. The version is in version.properties. Every release has a tag, such as v0.2.0, and a page on GitHub with
# the two APKs and the languages for the regular Flickwort, which the GitHub CLI (gh) makes.

$VersionFile = Join-Path $Root "version.properties"
$VersionHelp = "Use a version like 1.2.0, 1.2.0-beta.1 or 1.2.0-rc.1, or one of patch, minor, major, beta, rc and release."

# Asks on the console. Enter gives $default. Without a console it stops, because no answer is not a yes.
function Read-Answer($question, $default) {
  Write-Host "$question " -NoNewline
  $line = [Console]::In.ReadLine()
  if ($null -eq $line) { throw "No answer could be read. Run this in a console window." }
  if ($line.Trim()) { $line.Trim() } else { $default }
}

function Get-CurrentVersion {
  (Select-String -LiteralPath $VersionFile -Pattern '^\s*VERSION_NAME\s*=\s*(\S+)').Matches[0].Groups[1].Value
}

function Read-Version($name) {
  if ($name -notmatch '^(\d{1,3})\.(\d{1,2})\.(\d{1,2})(?:-(beta|rc)\.(\d{1,2}))?$') { throw "'$name' is not a version. $VersionHelp" }
  $version = @{ Major = [int]$Matches[1]; Minor = [int]$Matches[2]; Patch = [int]$Matches[3]; Kind = "$($Matches[4])"; Number = [int]$Matches[5] }
  if ($version.Kind -and ($version.Number -lt 1 -or $version.Number -gt 48)) { throw "The number after beta or rc has to be 1 to 48." }
  $version
}

# The same sum as in app/build.gradle.kts. A beta is lower than a release candidate, and that is lower than the release.
function Get-VersionCode($name) {
  $version = Read-Version $name
  $build = switch ($version.Kind) { "beta" { $version.Number } "rc" { 50 + $version.Number } default { 99 } }
  $version.Major * 1000000 + $version.Minor * 10000 + $version.Patch * 100 + $build
}

# What "patch", "beta" and the like mean after the version $name. Anything else has to be a version.
function Get-NextVersion($name, $step) {
  $version = Read-Version $name
  $major, $minor, $patch, $kind = $version.Major, $version.Minor, $version.Patch, $version.Kind
  $following = $version.Number + 1
  switch ($step) {
    "patch" { if (-not $kind) { $patch++ }; return "$major.$minor.$patch" }
    "minor" { if (-not $kind -or $patch -ne 0) { $minor++ }; return "$major.$minor.0" }
    "major" { if (-not $kind -or $minor -ne 0 -or $patch -ne 0) { $major++ }; return "$major.0.0" }
    "beta" {
      if ($kind -eq "rc") { throw "$name is a release candidate already. Use rc or release." }
      if ($kind) { return "$major.$minor.$patch-beta.$following" }
      return "$major.$($minor + 1).0-beta.1"
    }
    "rc" {
      if ($kind -eq "rc") { return "$major.$minor.$patch-rc.$following" }
      if ($kind) { return "$major.$minor.$patch-rc.1" }
      return "$major.$($minor + 1).0-rc.1"
    }
    "release" { if (-not $kind) { throw "$name is a release already. Use patch, minor or major." }; return "$major.$minor.$patch" }
    default { return $step -replace '^v(?=\d)', '' -replace '-(beta|rc)$', '-$1.1' }
  }
}

function Get-VersionTags($lines) {
  @($lines | ForEach-Object { "$_" -replace '^.*refs/tags/', '' } | Where-Object { $_ -match '^v\d+\.\d+\.\d+(-(beta|rc)\.\d+)?$' })
}

# What a release consists of: Flickwort, Flickwort (AIO), and what the first of them downloads. It asks GitHub for these names:
# Release.kt and LanguagePack.kt have them too.
function Get-ReleaseFiles($name) {
  $downloads = foreach ($kind in @("downloadedLanguages", "language"), @("translatedLanguages", "translation")) {
    $list = Select-String -LiteralPath (Join-Path $Root "app/build.gradle.kts") -Pattern "^val $($kind[0]) = listOf\((.+)\)"
    $list.Matches[0].Groups[1].Value -split "," | ForEach-Object { "$($kind[1])-$($_.Trim().Trim('"')).zip" }
  }
  @(".apk", "-AIO.apk") + @($downloads | ForEach-Object { "-$_" }) | ForEach-Object { Join-Path $Root "apk/Flickwort-$name$_" }
}

function Test-ReleaseFiles($name) { -not (Get-ReleaseFiles $name | Where-Object { -not (Test-Path $_) }) }

# Whether the code here is exactly that of the release $name.
function Test-ReleaseCode($name) {
  if (-not (Has git) -or -not (Test-Path .git)) { return $false }
  @(& git tag --points-at HEAD) -contains "v$name" -and -not (& git status --porcelain --untracked-files=no)
}

# Whether the page of the release $name on GitHub has all its files. "none" means that there is no page either.
function Get-PageState($name) {
  $ErrorActionPreference = "Continue"
  $files = @(& gh release view "v$name" --json assets --jq ".assets[].name" 2>&1 | ForEach-Object { "$_" })
  if ($LASTEXITCODE -eq 0) { 
    # up to 0.1.3, there was only one APK, with the name that the regular Flickwort has now
    $missing = Get-ReleaseFiles $name | Where-Object { $files -notcontains (Split-Path $_ -Leaf) }
    $isOld = (Get-VersionCode $name) -le (Get-VersionCode "0.1.3") -and $files -contains "Flickwort-$name.apk"
    if ($isOld -or -not $missing) { return "complete" } else { return "empty" }
  }
  if ("$files" -match "release not found") { return "none" }
  throw "Couldn't read the releases on GitHub: $files"
}

# Whether $name has a tag on GitHub but not its files, and the right files are here or can be made from the code here.
function Test-Unfinished($name) {
  $RemoteTags -contains "v$name" -and ((Test-ReleaseFiles $name) -or $TagsHere -contains "v$name") -and
    (Get-PageState $name) -ne "complete"
}

# Releases are the newest main and nothing else, so that everybody can get the code of each one.
function Test-ReadyForRelease {
  if (-not (Has git) -or -not (Test-Path .git)) { throw "A release needs git and a clone of the repository, because its version is recorded there." }
  if (-not (Has gh)) { throw "The GitHub CLI is needed to put the release on GitHub. Get it from https://cli.github.com (on Windows: winget install GitHub.cli), run gh auth login, then run this again." }
  $ErrorActionPreference = "Continue" # git writes its progress to stderr
  if (-not $env:GITHUB_ACTIONS) { # the workflow passes a token
    & gh auth status 2>&1 | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "The GitHub CLI isn't signed in. Run gh auth login, then run this again." }
  }
  if ("$(& git symbolic-ref --short -q HEAD)" -ne "main") { throw "Releases are made from main. Switch to main, then run this again." }
  if (& git status --porcelain --untracked-files=no) { throw "There are changes that are not committed. Commit or stash them, then run this again." }
  & git fetch --quiet origin main
  if ($LASTEXITCODE -ne 0) { throw "Couldn't reach GitHub, see above. Check the connection, then run this again." }
  & git merge-base --is-ancestor FETCH_HEAD HEAD
  if ($LASTEXITCODE -ne 0) {
    $message = "main on this computer is not the newest main on GitHub."
    $tag = "v$(Get-CurrentVersion)"
    if (@(& git tag --points-at HEAD) -contains $tag) {
      $message += " It has $tag, which never got to GitHub. To drop that and make the release again: git tag -d $tag, then git reset --keep HEAD~1."
    }
    throw $message
  }
  $remote = & git ls-remote --tags --refs origin
  if ($LASTEXITCODE -ne 0) { throw "Couldn't read the versions on GitHub, see above. Check the connection, then run this again." }
  $script:RemoteTags = @(Get-VersionTags $remote)
  $script:Tags = @(Get-VersionTags (& git tag --list "v*")) + $RemoteTags
  $script:TagsHere = @(Get-VersionTags (& git tag --points-at HEAD))
  $script:Unpushed = @(& git log --format=%s FETCH_HEAD..HEAD)
}

function Resolve-Version($typed, $newest) {
  $name = Get-NextVersion $newest $typed
  $code = Get-VersionCode $name
  if ($TagsHere -contains "v$name") { return $name } # the same release from the same code
  if (Test-Unfinished $name) { return $name }
  if ($Tags -contains "v$name") { throw "There is a release $name already." }
  if ($code -lt (Get-VersionCode $newest)) { throw "$name is lower than $newest, so phones would refuse it as an update." }
  $name
}

# Finds the version for a release, from $typed or by asking.
function Select-Version($typed) {
  Step "Choosing the version"
  Test-ReadyForRelease
  $current = Get-CurrentVersion
  $newest = $current
  foreach ($tag in $Tags) { if ((Get-VersionCode $tag.Substring(1)) -gt (Get-VersionCode $newest)) { $newest = $tag.Substring(1) } }
  # a version without a tag on GitHub was never finished, or is the first one
  $isOpen = $Tags -notcontains "v$newest" -or ($TagsHere -contains "v$newest" -and $RemoteTags -notcontains "v$newest")
  $isUnfinished = -not $isOpen -and (Test-Unfinished $newest)
  $suggested = if ($isOpen -or $isUnfinished) { $newest } else { Get-NextVersion $newest "patch" }
  if (-not $typed -and $env:GITHUB_ACTIONS) { $typed = $suggested } # nobody is there to ask
  if ($typed) { $script:NewVersion = Resolve-Version $typed $newest }
  else {
    Write-Host $(if ($isOpen) { "$newest is not released yet." } elseif ($isUnfinished) { "$newest is on GitHub, but without its files." } else { "The newest release is $newest." })
    Write-Host "Press Enter for $suggested, or type a version, patch, minor, major, beta, rc or release."
    $script:NewVersion = $null
    while (-not $NewVersion) {
      try { $script:NewVersion = Resolve-Version (Read-Answer "Version [$suggested]:" $suggested) $newest }
      catch { if ("$_" -like "No answer*") { throw }; Warn "$_" }
    }
  }
  Write-Host "Version $NewVersion (versionCode $(Get-VersionCode $NewVersion))"
  $tag = "v$NewVersion"
  $script:PageState = if ($RemoteTags -contains $tag) { Get-PageState $NewVersion } else { "none" }
  # an earlier run made these files and then didn't get them to GitHub
  $script:HasFiles = $Tags -contains $tag -and $PageState -ne "complete" -and (Test-ReleaseFiles $NewVersion)
  $env:FLICKWORT_VERSION = $NewVersion # for Gradle: the file only changes once the APK is made
}

function Confirm-Release {
  $tag = "v$NewVersion"
  if ($PageState -eq "complete") { return } # only makes the APK again
  Write-Host "`nFlickwort $NewVersion, step by step:"
  Write-Host $(if ($HasFiles) { "  - takes the APKs that are in the folder apk already" } else { "  - makes the signed APKs, Flickwort and Flickwort (AIO), and stops if that fails" })
  if ($RemoteTags -notcontains $tag) { Write-Host "  - commits the version to main and pushes it to GitHub with the tag $tag" }
  Write-Host "  - publishes them on GitHub, where everybody can download them and Flickwort finds its updates"
  if ($Unpushed -and $RemoteTags -notcontains $tag -and $TagsHere -notcontains $tag) {
    Warn "These commits on this computer are not on GitHub yet, and go there too:"
    $Unpushed | ForEach-Object { Warn "  $_" }
  }
  if ((Read-Answer "Go ahead? [Y/n]" "y") -notmatch "^y") { throw "Stopped. No release was made." }
}

# Commits and tags the version, and pushes both. After a failed push, the next run suggests the same version again.
function Save-Version {
  $tag = "v$NewVersion"
  if ($RemoteTags -contains $tag) { return }
  Step "Recording version $NewVersion"
  $ErrorActionPreference = "Continue"
  if ($TagsHere -notcontains $tag) {
    if ((Get-CurrentVersion) -ne $NewVersion) {
      $text = [IO.File]::ReadAllText($VersionFile) -replace '(?m)^(\s*VERSION_NAME\s*=\s*)\S+', "`${1}$NewVersion"
      [IO.File]::WriteAllText($VersionFile, $text)
      & git commit --quiet -m "Release $NewVersion" -- version.properties
      if ($LASTEXITCODE -ne 0) {
        & git checkout --quiet HEAD -- version.properties
        throw "The APKs are made, but its version couldn't be committed, see above. Fix that, then run this again."
      }
    }
    & git tag -a $tag -m "Flickwort $NewVersion"
    if ($LASTEXITCODE -ne 0) { throw "The APKs are made, but the tag $tag couldn't be made, see above. Fix that, then run this again." }
  }
  & git push --atomic origin main $tag
  if ($LASTEXITCODE -ne 0) {
    throw "The APKs are made, but $tag didn't get to GitHub, see above. Run this again and press Enter for $NewVersion to finish it."
  }
}

# Puts the files on the release's page on GitHub, and makes the page first if there is none.
function Publish-Release {
  if ($PageState -eq "complete") { return }
  Step "Publishing Flickwort $NewVersion on GitHub"
  $tag = "v$NewVersion"
  $files = Get-ReleaseFiles $NewVersion
  $notes = "Download one of these on your phone and open it:

- **Flickwort** (``Flickwort-$NewVersion.apk``) is small, downloads the languages you pick, can translate with a service that you have a key for, and updates itself.
- **Flickwort (AIO)** (``Flickwort-$NewVersion-AIO.apk``) is all in one: it has all languages and no internet permission. To update it, download the next version here. It is also the update for 0.1.3 and older.

They are separate apps, so words and settings stay in the one you have. The language and translation files are what Flickwort downloads by itself."
  if ($PageState -eq "empty") { $options = @("upload", $tag) + $files + "--clobber" }
  else {
    $options = @("create", $tag) + $files + "--verify-tag", "--title", "Flickwort $NewVersion", "--generate-notes",
      "--notes", $notes
    if ($NewVersion -like "*-*") { $options += "--prerelease" }
    # GitHub lists what was merged since the release before, and betas only count for the next beta. It refuses a tag that
    # is only on this computer, such as one that was deleted on GitHub.
    $before = $RemoteTags | Where-Object { ($NewVersion -like "*-*" -or $_ -notlike "*-*") -and (Get-VersionCode $_.Substring(1)) -lt (Get-VersionCode $NewVersion) } |
      Sort-Object { Get-VersionCode $_.Substring(1) } | Select-Object -Last 1
    if ($before) { $options += "--notes-start-tag", $before }
  }
  $ErrorActionPreference = "Continue"
  & gh release @options
  if ($LASTEXITCODE -ne 0) {
    throw "The APKs are made and $tag is on GitHub, but not all files got there, see above. Run this again and press Enter for $NewVersion to finish it."
  }
}

# The last step of .github/workflows/release.yml, which has signed the files in apk/ by then. They were made from the commit
# in BUILT_COMMIT, and the release has to be that code.
function Publish-FromGitHub($name) {
  Step "Checking Flickwort $name"
  Read-Version $name | Out-Null
  Test-ReadyForRelease
  $missing = Get-ReleaseFiles $name | Where-Object { -not (Test-Path $_) }
  if ($missing) { throw "These files are missing: $($missing -join ", ")" }
  $script:NewVersion = $name
  $script:PageState = "none"
  $tag = "v$name"
  if ($RemoteTags -contains $tag) { # an earlier try got this far
    $code = @("$tag^{commit}", "$tag^") | ForEach-Object { & git rev-parse --verify --quiet $_ }
    if ($code -notcontains $env:BUILT_COMMIT) { throw "There is a $tag on GitHub already, and it is not the code that this release was made from." }
    $script:PageState = Get-PageState $name
    if ($PageState -eq "complete") { throw "Flickwort $name is released already." }
  } elseif ("$(& git rev-parse HEAD)" -ne $env:BUILT_COMMIT) {
    throw "main has changed since this release was made. Nothing was published. Start the release again."
  }
  Save-Version
  Publish-Release
}
