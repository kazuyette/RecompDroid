# Build the release APK and drop it in release\RecompDroid-<version>.apk
# Needs Android Studio (or the SDK + NDK 27.2.12479018 + CMake 3.22.1) and ANDROID_HOME or local.properties.
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
$v = (Get-Content VERSION -Raw).Trim()
& .\gradlew.bat assembleRelease
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
New-Item -ItemType Directory -Force release | Out-Null
Copy-Item app\build\outputs\apk\release\app-release.apk "release\RecompDroid-$v.apk" -Force
Write-Host "release\RecompDroid-$v.apk"
