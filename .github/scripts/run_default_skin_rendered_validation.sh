#!/usr/bin/env bash
set -uo pipefail

results_dir='.github/results/default-skin-rendered'
renders_dir="$results_dir/renders"
junit_dir="$results_dir/junit"
rm -rf "$renders_dir" "$junit_dir"
mkdir -p "$renders_dir" "$junit_dir"
rm -f "$results_dir/run-info.txt" "$results_dir/verification.txt"
rm -rf app/build/outputs/androidTest-results/connected/debug

# Exercise the fail-closed verifier contract before provisioning or using the emulator.
if ! python3 .github/scripts/test_default_skin_rendered_evidence.py; then
  printf 'RESULT=VALIDATION_FAILURE\\nREASON=RENDERED_EVIDENCE_CONTRACT_TESTS_FAILED\\n' > "$results_dir/run-info.txt"
  echo '::error::Rendered evidence verifier contract tests failed'
  exit 1
fi

# Require exactly one emulator, never fall through to an attached personal device.
mapfile -t online_serials < <(adb devices | awk '$2 == "device" { print $1 }')
if (( ${#online_serials[@]} != 1 )) || [[ ! "${online_serials[0]:-}" =~ ^emulator-[0-9]+$ ]]; then
  printf 'RESULT=INFRASTRUCTURE_FAILURE\nREASON=NON_EMULATOR_OR_AMBIGUOUS_ADB_TARGET\n' > "$results_dir/run-info.txt"
  echo '::error::Rendered validation requires exactly one disposable emulator-* ADB target'
  exit 1
fi
export ANDROID_SERIAL="${online_serials[0]}"
checkpoint_file="$results_dir/emulator-checkpoints.txt"
checkpoint() {
  local label="$1"
  if ! bash .github/scripts/capture_default_skin_emulator_checkpoint.sh \
    "$label" "$ANDROID_SERIAL" "$checkpoint_file"; then
    printf 'CHECKPOINT=%s SNAPSHOT_HELPER=UNAVAILABLE\n' "$label" >> "$checkpoint_file" || true
  fi
}

# Keep the disposable emulator awake and dismiss its non-secure keyguard before
# building/running the host. The test harness still requires actual window
# focus; this preflight does not weaken that layout/semantics gate.
emulator_ready=1
checkpoint A
adb shell svc power stayon true >/dev/null || emulator_ready=0
checkpoint B
adb shell input keyevent KEYCODE_WAKEUP >/dev/null || emulator_ready=0
checkpoint C
adb shell wm dismiss-keyguard >/dev/null || emulator_ready=0
checkpoint D
checkpoint E
checkpoint F
sleep 1
power_state="$(adb shell dumpsys power 2>&1 | tr -d '\r')"
if ! grep -Eq 'mWakefulness=Awake|Wakefulness=Awake' <<< "$power_state"; then
  emulator_ready=0
fi
if (( emulator_ready == 0 )); then
  printf 'RESULT=INFRASTRUCTURE_FAILURE\nREASON=EMULATOR_NOT_AWAKE_OR_UNLOCKED\n' \
    > "$results_dir/run-info.txt"
  printf '%s\n' "$power_state" > "$results_dir/emulator-power-state.txt"
  echo '::error::Could not confirm the disposable emulator is awake and ready for rendering'
  exit 1
fi
printf 'EMULATOR_STAY_ON=ENABLED\nEMULATOR_WAKEFULNESS=AWAKE\n' > "$results_dir/emulator-state.txt"

# Inspect the generated test package pairing before any test installation/launch.
assemble_status=0
checkpoint G
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest || assemble_status=$?
if (( assemble_status != 0 )); then
  printf 'RESULT=BUILD_FAILURE\nREASON=DEBUG_TEST_ASSEMBLY_FAILED\nGRADLE_EXIT=%s\n' "$assemble_status" > "$results_dir/run-info.txt"
  exit 1
fi
sdk_root="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}"
aapt="$(find "$sdk_root/build-tools" -type f -name aapt -print 2>/dev/null | sort -V | tail -n 1)"
package_metadata="$(python3 - app/build/outputs/apk <<'PY'
import json
import pathlib
import sys

root = pathlib.Path(sys.argv[1]).resolve()
matches = {"app": [], "test": []}
for metadata_path in sorted(root.rglob("output-metadata.json")):
    try:
        metadata = json.loads(metadata_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        continue
    artifact_type = metadata.get("artifactType", {}).get("type")
    if artifact_type != "APK":
        continue
    relative_parts = metadata_path.relative_to(root).parts
    package_kind = "test" if "androidTest" in relative_parts else "app"
    variant = metadata.get("variantName")
    if package_kind == "app" and variant != "debug":
        continue
    if package_kind == "test" and variant not in {"debug", "debugAndroidTest"}:
        continue
    # The app enables ABI splits; select only the unique unfiltered universal APK.
    elements = [element for element in metadata.get("elements", []) if not element.get("filters", [])]
    if len(elements) != 1 or not elements[0].get("outputFile"):
        continue
    apk_path = (metadata_path.parent / elements[0]["outputFile"]).resolve()
    if not apk_path.is_relative_to(root) or not apk_path.is_file():
        continue
    matches[package_kind].append(apk_path)

if len(matches["app"]) != 1 or len(matches["test"]) != 1:
    print(
        "Expected exactly one debug app APK and one debug instrumentation APK "
        f"from output metadata; found app={len(matches['app'])}, test={len(matches['test'])}",
        file=sys.stderr,
    )
    sys.exit(1)
print(matches["app"][0])
print(matches["test"][0])
PY
)"
metadata_status=$?
if [[ -z "$sdk_root" || -z "$aapt" || "$metadata_status" != 0 ]]; then
  printf 'RESULT=INFRASTRUCTURE_FAILURE\nREASON=DEBUG_INSTRUMENTATION_PACKAGE_NOT_FOUND\n' > "$results_dir/run-info.txt"
  echo '::error::Could not inspect the generated debug and instrumentation packages'
  exit 1
fi
mapfile -t package_apks <<< "$package_metadata"
if (( ${#package_apks[@]} != 2 )); then
  printf 'RESULT=INFRASTRUCTURE_FAILURE\nREASON=DEBUG_INSTRUMENTATION_PACKAGE_NOT_FOUND\n' > "$results_dir/run-info.txt"
  echo '::error::Generated package metadata did not identify one app and one test APK'
  exit 1
fi
target_apk="${package_apks[0]}"
test_apk="${package_apks[1]}"
target_package="$("$aapt" dump badging "$target_apk" | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -n 1)"
test_package="$("$aapt" dump badging "$test_apk" | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -n 1)"
runner='androidx.test.runner.AndroidJUnitRunner'
if [[ -z "$target_package" || "$test_package" != "$target_package.test" ]]; then
  printf 'RESULT=INFRASTRUCTURE_FAILURE\nREASON=UNEXPECTED_INSTRUMENTATION_PACKAGE\nTARGET=%s\nTEST=%s\n' \
    "$target_package" "$test_package" > "$results_dir/run-info.txt"
  echo '::error::Unexpected app/test applicationId pairing; refusing to run instrumentation'
  exit 1
fi

# Keep image requests local-only; the suite uses deterministic local fixtures.
adb shell cmd connectivity airplane-mode enable
airplane_mode="$(adb shell settings get global airplane_mode_on | tr -d '\r')"
if [[ "$airplane_mode" != '1' ]]; then
  printf 'RESULT=INFRASTRUCTURE_FAILURE\nREASON=COULD_NOT_DISABLE_NETWORK\n' > "$results_dir/run-info.txt"
  echo '::error::Could not confirm the disposable emulator is offline'
  exit 1
fi

# The offline Pixel AVD can leave a launcher ANR dialog above the host activity and steal window focus.
# Dismiss any stale dialog and stop only the disposable emulator's stock launcher before instrumentation.
home_package='com.google.android.apps.nexuslauncher'
if adb shell pm path "$home_package" 2>/dev/null | grep -q '^package:'; then
  adb shell input keyevent KEYCODE_BACK >/dev/null || true
  if ! adb shell am force-stop "$home_package" >/dev/null; then
    printf 'RESULT=INFRASTRUCTURE_FAILURE\nREASON=HOME_LAUNCHER_FORCE_STOP_FAILED\n' > "$results_dir/run-info.txt"
    echo '::error::Could not clear the unresponsive Pixel Launcher from the disposable emulator'
    exit 1
  fi
  printf 'HOME_LAUNCHER_FORCE_STOPPED=%s\n' "$home_package" >> "$results_dir/emulator-state.txt"
fi
# Run only this deterministic, local-fixture instrumentation suite on the disposable emulator.
# Capture status and continue to retrieve any diagnostics/renders emitted before a test failure.
gradle_status=0
checkpoint H
# Keep bounded host-side evidence even if the emulator disappears before adb pull.
# The suite is offline and uses only disposable local fixtures.
diagnostic_dir="$results_dir/live-diagnostics"
mkdir -p "$diagnostic_dir"
(
  ulimit -f 16384
  timeout 300s adb -s "$ANDROID_SERIAL" logcat -b crash -b main -b system -v threadtime \
    AndroidRuntime:E libc:F DEBUG:F HWUI:W OpenGLRenderer:W ActivityManager:W TestRunner:I '*:S'
) > "$diagnostic_dir/logcat.txt" 2>&1 &
logcat_pid=$!
(
  for ((sample = 0; sample < 60; sample++)); do
    date -u +%FT%TZ
    ps -eo pid,comm,rss,vsz | awk 'NR == 1 || /qemu|emulator|adb/'
    grep -E '^(MemAvailable|SwapFree):' /proc/meminfo
    if [[ -r /sys/fs/cgroup/memory.events ]]; then
      cat /sys/fs/cgroup/memory.events
    fi
    timeout 3s adb -s "$ANDROID_SERIAL" get-state 2>&1 || true
    sleep 5
  done
) > "$diagnostic_dir/host-samples.txt" 2>&1 &
monitor_pid=$!
stop_diagnostics() {
  kill "$logcat_pid" "$monitor_pid" 2>/dev/null || true
  wait "$logcat_pid" "$monitor_pid" 2>/dev/null || true
}
trap stop_diagnostics EXIT
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=eu.kanade.presentation.tsuzuki.DefaultSkinRenderedValidationInstrumentedTest \
  -Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true \
  || gradle_status=$?

stop_diagnostics
trap - EXIT
if (( gradle_status != 0 )); then
  adb devices -l > "$diagnostic_dir/adb-final.txt" 2>&1 || true
  dmesg 2>&1 | tail -n 100 > "$diagnostic_dir/kernel-tail.txt" || true
fi

find app/build/outputs/androidTest-results/connected/debug -type f -name '*.xml' -exec cp {} "$junit_dir/" \; 2>/dev/null || true

if [[ -z "$target_package" ]]; then
  printf 'RESULT=INFRASTRUCTURE_FAILURE\nREASON=INSTRUMENTATION_TARGET_NOT_FOUND\nGRADLE_EXIT=%s\n' "$gradle_status" > "$results_dir/run-info.txt"
  echo '::error::Could not determine the installed instrumentation target applicationId'
  exit 1
fi
printf 'TARGET_APPLICATION_ID=%s\nTEST_APPLICATION_ID=%s\nADB_SERIAL=%s\nGRADLE_EXIT=%s\n' \
  "$target_package" "$test_package" "$ANDROID_SERIAL" "$gradle_status" > "$results_dir/run-info.txt"

external_path="/sdcard/Android/data/$target_package/files/default-skin-rendered"
pull_status=0
adb pull "$external_path" "$renders_dir" || pull_status=$?

verify_status=0
python3 .github/scripts/verify_default_skin_rendered_evidence.py \
  --junit-dir "$junit_dir" \
  --render-dir "$renders_dir/default-skin-rendered" \
  --summary "$results_dir/verification.txt" || verify_status=$?

if (( gradle_status != 0 || pull_status != 0 || verify_status != 0 )); then
  verification_result="$(sed -n 's/^RESULT=//p' "$results_dir/verification.txt" | head -n 1)"
  if [[ "$verification_result" == "VALIDATION_FAILURE" ]]; then
    result='VALIDATION_FAILURE'
  else
    result='INFRASTRUCTURE_FAILURE'
  fi
  printf 'RESULT=%s\nGRADLE_EXIT=%s\nADB_PULL_EXIT=%s\nVERIFY_EXIT=%s\nVERIFICATION_RESULT=%s\n' \
    "$result" "$gradle_status" "$pull_status" "$verify_status" "$verification_result" >> "$results_dir/run-info.txt"
  exit 1
fi
printf 'RESULT=PASS\n' >> "$results_dir/run-info.txt"
