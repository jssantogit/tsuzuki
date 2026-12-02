#!/usr/bin/env bash
set -euo pipefail
tests='eu.kanade.presentation.tsuzuki.components.DefaultSkinFifthAuditInstrumentedTest,eu.kanade.tachiyomi.data.tsuzuki.instrumentation.DefaultSkinSearchLiveInstrumentedTest'
log="$(mktemp)"
trap 'rm -f "$log"; adb logcat -d -s FifthAuditSearch:I > fifth-audit-search.log || true' EXIT
for attempt in 1 2 3; do
    if ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --offline --stacktrace >"$log" 2>&1; then
        cat "$log"
        break
    fi
    if ! grep -Eiq 'no cached version|offline mode|not available for offline' "$log"; then
        cat "$log"
        exit 1
    fi
    if ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --stacktrace >"$log" 2>&1; then
        cat "$log"
        break
    fi
    if ! grep -Eiq 'Received status code 429|Too Many Requests|Could not find' "$log" || [[ "$attempt" -eq 3 ]]; then
        cat "$log"
        exit 1
    fi
    sleep "$((attempt * 45))"
done
# Use the assembled APKs directly, avoiding a second Gradle UTP dependency resolution.
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
mapfile -t targets < <(find app/build/outputs/apk/debug -name '*.apk' | grep -E '/app-debug\.apk$|universal')
mapfile -t runners < <(find app/build/outputs/apk/androidTest/debug -name '*.apk')
test "${#targets[@]}" = 1
test "${#runners[@]}" = 1
adb install -r "${targets[0]}"
adb install -r "${runners[0]}"
adb shell cmd connectivity airplane-mode disable
test "$(adb shell settings get global airplane_mode_on | tr -d '\r')" = 0
adb shell pm list instrumentation | tee fifth-audit-instrumentation.txt
adb shell am instrument -w -r -e class "$tests" -e fifthAuditLiveOptIn true app.tsuzuki.dev.test/androidx.test.runner.AndroidJUnitRunner | tee fifth-audit-results.txt
grep -Fq 'INSTRUMENTATION_CODE: -1' fifth-audit-results.txt
grep -Fq 'OK (4 tests)' fifth-audit-results.txt
! grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|INSTRUMENTATION_STATUS_CODE: -[12]' fifth-audit-results.txt
