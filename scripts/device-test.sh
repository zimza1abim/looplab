#!/bin/sh
# Runs the on-device conversion tests and leaves the converted files on the device so they can
# be pulled and looked at. Needs one device connected over adb.
set -eu
cd "$(dirname "$0")/.."
adb=${ANDROID_HOME:-$HOME/Library/Android/sdk}/platform-tools/adb
./gradlew -q :app:installDebug :app:installDebugAndroidTest
"$adb" logcat -c
"$adb" shell am instrument -w app.looplab.test/androidx.test.runner.AndroidJUnitRunner
"$adb" logcat -d -s System.out:I | sed -n 's/.*ConvertTest /  /p'
