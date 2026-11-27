#!/bin/sh
# Build the release APK and drop it in release/RecompDroid-<version>.apk
set -e
cd "$(dirname "$0")"
V=$(tr -d '[:space:]' < VERSION)
./gradlew assembleRelease
mkdir -p release
cp app/build/outputs/apk/release/app-release.apk "release/RecompDroid-$V.apk"
echo "release/RecompDroid-$V.apk"
