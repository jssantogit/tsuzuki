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
./gradlew :app:connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=$tests" -Pandroid.testInstrumentationRunnerArguments.fifthAuditLiveOptIn=true --offline --stacktrace
