#!/usr/bin/env bash
set -Eeuo pipefail

APP_ID="app.tsuzuki.dev"
FIRST_TEST="eu.kanade.tachiyomi.data.tsuzuki.catalog.ClearLogoLiveInstrumentedTest#resolvesTheExactMangaIdentityAndVerifiesItsCommonsAsset"
REOPEN_TEST="eu.kanade.tachiyomi.data.tsuzuki.catalog.ClearLogoLiveInstrumentedTest#verifiesPositiveCacheAndAppearancePreferenceAfterProcessRestart"
OUT_DIR="app/build/clearlogo-live"
CURRENT_PHASE="startup"

mkdir -p "$OUT_DIR"
: > "$OUT_DIR/phase-status.txt"

phase_begin() {
    CURRENT_PHASE="$1"
    printf 'CLEARLOGO_PHASE_BEGIN=%s\n' "$CURRENT_PHASE" | tee -a "$OUT_DIR/phase-status.txt"
}

phase_pass() {
    printf 'CLEARLOGO_PHASE_PASS=%s\n' "$CURRENT_PHASE" | tee -a "$OUT_DIR/phase-status.txt"
}

capture_failure() {
    local status=$?
    trap - ERR
    printf 'CLEARLOGO_PHASE_FAILURE=%s exit=%s\n' "$CURRENT_PHASE" "$status" | tee -a "$OUT_DIR/phase-status.txt"
    adb shell pm list packages -3 > "$OUT_DIR/failure-packages.txt" 2>&1 || true
    adb shell pm list instrumentation > "$OUT_DIR/failure-instrumentations.txt" 2>&1 || true
    adb logcat -d -v threadtime > "$OUT_DIR/failure-logcat.txt" 2>&1 || true
    exit "$status"
}

trap capture_failure ERR

phase_begin "build-apks"
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --max-workers=2 --stacktrace 2>&1 | tee "$OUT_DIR/build.log"
phase_pass

phase_begin "discover-apks"
find app/build/outputs/apk/debug -maxdepth 1 -type f -name 'app-x86_64-debug.apk' -print -quit > "$OUT_DIR/target-apk-path.txt"
find app/build/outputs/apk/androidTest/debug -maxdepth 1 -type f -name '*androidTest.apk' -print -quit > "$OUT_DIR/runner-apk-path.txt"
APP_APK="$(cat "$OUT_DIR/target-apk-path.txt")"
TEST_APK="$(cat "$OUT_DIR/runner-apk-path.txt")"
test -n "$APP_APK"
test -f "$APP_APK"
test -n "$TEST_APK"
test -f "$TEST_APK"
printf 'CLEARLOGO_TARGET_APK=%s\nCLEARLOGO_TEST_APK=%s\n' "$APP_APK" "$TEST_APK" | tee "$OUT_DIR/apk-selection.txt"
phase_pass

phase_begin "install-target-and-runner"
adb install -r "$APP_APK" 2>&1 | tee "$OUT_DIR/install-target-app.log"
adb install -r -t "$TEST_APK" 2>&1 | tee "$OUT_DIR/install-test-runner.log"
adb shell pm list packages -3 | tee "$OUT_DIR/packages-after-install.txt"
grep -Fxq "package:$APP_ID" "$OUT_DIR/packages-after-install.txt"
adb shell pm list instrumentation | tr -d '\r' | tee "$OUT_DIR/instrumentation-after-install.txt"
INSTRUMENTATION="$(awk '/target=app[.]tsuzuki[.]dev([)]|$)/ { sub(/^instrumentation:/, ""); sub(/[[:space:]].*$/, ""); print; exit }' "$OUT_DIR/instrumentation-after-install.txt")"
test -n "$INSTRUMENTATION"
printf 'CLEARLOGO_INSTRUMENTATION=%s\n' "$INSTRUMENTATION" | tee "$OUT_DIR/instrumentation-component.txt"
phase_pass

phase_begin "first-live-resolution-and-preference-write"
adb logcat -c
FIRST_EXIT=0
if adb shell am instrument -w -e class "$FIRST_TEST" "$INSTRUMENTATION" > "$OUT_DIR/first-instrumentation.txt" 2>&1; then
    FIRST_EXIT=0
else
    FIRST_EXIT=$?
fi
cat "$OUT_DIR/first-instrumentation.txt"
adb logcat -d -v threadtime > "$OUT_DIR/first-logcat.txt"
test "$FIRST_EXIT" -eq 0
grep -q 'OK (1 test)' "$OUT_DIR/first-instrumentation.txt"
grep -q 'CLEARLOGO_LIVE resolved Q26971382 Naruto logo.svg' "$OUT_DIR/first-logcat.txt"
grep -q 'CLEARLOGO_LIVE resolved Q12685666 Bleach (manga) Logo.png' "$OUT_DIR/first-logcat.txt"
grep -q 'CLEARLOGO_CROP_VALIDATION passed=true title=Bleach' "$OUT_DIR/first-logcat.txt"
grep -q 'CLEARLOGO_VARIANT_VALIDATION passed=true title=One Piece' "$OUT_DIR/first-logcat.txt"
grep -q 'CLEARLOGO_VARIANT_VALIDATION passed=true title=Death Note' "$OUT_DIR/first-logcat.txt"
grep -q 'CLEARLOGO_VARIANT_VALIDATION passed=true title=Jujutsu Kaisen' "$OUT_DIR/first-logcat.txt"
grep -q 'CLEARLOGO_VARIANT_VALIDATION passed=true title=Hunter x Hunter result=no-readable-variant' "$OUT_DIR/first-logcat.txt"
grep -q 'CLEARLOGO_VARIANT_VALIDATION passed=true title=Attack on Titan' "$OUT_DIR/first-logcat.txt"
grep -q 'CLEARLOGO_VARIANT_VALIDATION passed=true title=Chainsaw Man file=Chainsaw Man logo.png' "$OUT_DIR/first-logcat.txt"
grep -q 'CLEARLOGO_LIVE resolved Q96106641 Mashle manga logo.svg' "$OUT_DIR/first-logcat.txt"
if ! grep -q 'CLEARLOGO_VARIANT_VALIDATION passed=true title=Spy x Family result=no-readable-variant' "$OUT_DIR/first-logcat.txt" &&
    ! grep -q 'CLEARLOGO_LIVE resolved Q65231576 ' "$OUT_DIR/first-logcat.txt"; then
    echo "Spy x Family has neither a readable manga logo nor an explicit text-only fallback"
    exit 1
fi
if ! grep -q 'CLEARLOGO_VARIANT_VALIDATION passed=true title=My Hero Academia result=no-readable-variant' "$OUT_DIR/first-logcat.txt" &&
    ! grep -q 'CLEARLOGO_LIVE resolved Q18047903 ' "$OUT_DIR/first-logcat.txt"; then
    echo "My Hero Academia has neither a readable manga logo nor an explicit text-only fallback"
    exit 1
fi
grep -q 'CLEARLOGO_PREFERENCE_WRITE.*value=false' "$OUT_DIR/first-logcat.txt"
FIRST_CACHE_HITS="$(grep -c 'ClearLogo positive cache hit' "$OUT_DIR/first-logcat.txt" || true)"
printf 'CLEARLOGO_FIRST_PHASE_CACHE_HITS=%s\n' "$FIRST_CACHE_HITS" | tee "$OUT_DIR/first-phase-cache-count.txt"
test "$FIRST_CACHE_HITS" -ge 1
adb shell pm list packages -3 | tee "$OUT_DIR/packages-after-first-phase.txt"
grep -Fxq "package:$APP_ID" "$OUT_DIR/packages-after-first-phase.txt"
phase_pass

phase_begin "preference-before-runner-reinstall"
adb shell run-as "$APP_ID" cat "shared_prefs/"$APP_ID"_preferences.xml" 2>&1 | tee "$OUT_DIR/preferences-before-runner-reinstall.xml"
grep -q 'name="tsuzuki_custom_catalog_titles" value="false"' "$OUT_DIR/preferences-before-runner-reinstall.xml"
phase_pass

phase_begin "runner-reinstall"
adb install -r -t "$TEST_APK" 2>&1 | tee "$OUT_DIR/reinstall-test-runner.log"
adb shell pm list instrumentation | tr -d '\r' | tee "$OUT_DIR/instrumentation-after-reinstall.txt"
adb shell pm list packages -3 | tee "$OUT_DIR/packages-after-runner-reinstall.txt"
grep -Fxq "package:$APP_ID" "$OUT_DIR/packages-after-runner-reinstall.txt"
phase_pass

phase_begin "preference-after-runner-reinstall"
adb shell run-as "$APP_ID" cat "shared_prefs/"$APP_ID"_preferences.xml" 2>&1 | tee "$OUT_DIR/preferences-after-runner-reinstall.xml"
grep -q 'name="tsuzuki_custom_catalog_titles" value="false"' "$OUT_DIR/preferences-after-runner-reinstall.xml"
phase_pass

phase_begin "force-stop-target-process"
adb shell am force-stop "$APP_ID" 2>&1 | tee "$OUT_DIR/force-stop-target.log"
adb shell pm list packages -3 | tee "$OUT_DIR/packages-after-force-stop.txt"
grep -Fxq "package:$APP_ID" "$OUT_DIR/packages-after-force-stop.txt"
adb logcat -c
phase_pass

phase_begin "reopen-process-cache-and-preference-restoration"
REOPEN_EXIT=0
if adb shell am instrument -w -e class "$REOPEN_TEST" "$INSTRUMENTATION" > "$OUT_DIR/reopen-instrumentation.txt" 2>&1; then
    REOPEN_EXIT=0
else
    REOPEN_EXIT=$?
fi
cat "$OUT_DIR/reopen-instrumentation.txt"
adb logcat -d -v threadtime > "$OUT_DIR/reopen-logcat.txt"
CACHE_HITS="$(grep -c 'ClearLogo positive cache hit' "$OUT_DIR/reopen-logcat.txt" || true)"
printf 'CLEARLOGO_RESTART_CACHE_HITS=%s\n' "$CACHE_HITS" | tee "$OUT_DIR/reopen-cache-count.txt"

RESTORE_XML_EXIT=0
if adb shell run-as "$APP_ID" cat "shared_prefs/"$APP_ID"_preferences.xml" > "$OUT_DIR/preferences-after-restoration.xml" 2> "$OUT_DIR/preferences-after-restoration.stderr"; then
    cat "$OUT_DIR/preferences-after-restoration.xml"
else
    RESTORE_XML_EXIT=$?
    cat "$OUT_DIR/preferences-after-restoration.stderr"
fi

test "$REOPEN_EXIT" -eq 0
test "$RESTORE_XML_EXIT" -eq 0
grep -q 'OK (1 test)' "$OUT_DIR/reopen-instrumentation.txt"
test "$CACHE_HITS" -ge 2
grep -q 'CLEARLOGO_PREFERENCE_AFTER_RESTART.*value=false' "$OUT_DIR/reopen-logcat.txt"
grep -q 'CLEARLOGO_APP_REOPENED preference=false' "$OUT_DIR/reopen-logcat.txt"
grep -q 'CLEARLOGO_PREFERENCE_RESTORATION_COMMIT value=true durable=true' "$OUT_DIR/reopen-logcat.txt"
grep -q 'CLEARLOGO_PREFERENCE_RESTORED value=true' "$OUT_DIR/reopen-logcat.txt"
grep -q 'name="tsuzuki_custom_catalog_titles" value="true"' "$OUT_DIR/preferences-after-restoration.xml"
phase_pass

printf 'CLEARLOGO_ALL_PHASES_PASSED=true\n' | tee "$OUT_DIR/complete.txt"
