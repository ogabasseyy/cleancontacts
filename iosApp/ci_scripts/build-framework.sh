#!/bin/sh
set -eu
task=:composeApp:embedAndSignAppleFrameworkForXcode
if [ "${CI_XCODEBUILD_ACTION:-}" != archive ]; then
    exec ./gradlew "$task"
fi

# Keep failed attempt diagnostics out of Xcode's issue parser if recovery succeeds.
log="$(mktemp)"
trap 'rm -f "$log"' EXIT
attempt=1
while :; do
    echo "Building Apple framework (attempt $attempt)"
    if ./gradlew "$task" --stacktrace >"$log" 2>&1; then
        cat "$log"
        exit 0
    else
        status=$?
    fi
    if [ "$attempt" -ge 3 ] || ! grep -Eiq 'Connection reset|java.net.SocketTimeoutException|Read timed out' "$log"; then
        cat "$log" >&2
        exit "$status"
    fi
    echo "warning: Network interruption in Gradle; retrying framework build" >&2
    sleep "$((attempt * 2))"
    attempt=$((attempt + 1))
done
