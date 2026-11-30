#!/usr/bin/env bash
set -euo pipefail
mapfile -t app < <(find app/build/outputs/apk/debug -type f \( -name app-debug.apk -o -name '*universal*.apk' \))
mapfile -t test < <(find app/build/outputs/apk/androidTest/debug -name '*.apk')
test "${#app[@]}" = 1
test "${#test[@]}" = 1
adb install -r "${app[0]}"
adb install -r "${test[0]}"
adb shell pm clear app.tsuzuki.dev
adb shell am instrument -w -r -e mangaFireInventoryFixtureOptIn true -e class eu.kanade.tachiyomi.provider.reading.MangaFireInventoryEvidenceIsolationTest app.tsuzuki.dev.test/androidx.test.runner.AndroidJUnitRunner | tee fire-inventory-instrumentation.log
grep -F 'INSTRUMENTATION_CODE: -1' fire-inventory-instrumentation.log
grep -F 'OK (1 test)' fire-inventory-instrumentation.log
