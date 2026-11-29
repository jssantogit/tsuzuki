#!/usr/bin/env bash
# Only retry dependency availability. Never retry a test or formatting failure.
set -euo pipefail
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
if ./gradlew "$@" --offline >"$log" 2>&1; then
  cat "$log"
  exit 0
fi
if ! grep -Eiq 'no cached version|offline mode|not available for offline' "$log"; then
  cat "$log"
  exit 1
fi
for attempt in 1 2 3; do
  if ./gradlew "$@" >"$log" 2>&1; then
    cat "$log"
    exit 0
  fi
  cat "$log"
  if ! grep -Eq 'Received status code 429|Too Many Requests' "$log" || [[ "$attempt" -eq 3 ]]; then
    exit 1
  fi
  sleep "$((attempt * 45))"
done
