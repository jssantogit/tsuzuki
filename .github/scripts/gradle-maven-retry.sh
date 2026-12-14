#!/usr/bin/env bash
# Retry only an actual Maven download rate-limit failure; never retry assertions.
set -euo pipefail
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
for attempt in 1 2; do
    if ./gradlew "$@" 2>&1 | tee "$log"; then
        exit 0
    else
        status=$?
    fi
    if [[ "$attempt" -eq 2 ]] || ! grep -Eq "Could not (GET|HEAD).*Received status code 429 from server" "$log"; then
        exit "$status"
    fi
    if grep -Eq 'There were failing tests|[0-9]+ tests completed, [1-9][0-9]* failed' "$log"; then
        exit "$status"
    fi
    echo "::warning::Maven dependency rate limit; one retry after a 60-second cooldown."
    sleep 60
done
