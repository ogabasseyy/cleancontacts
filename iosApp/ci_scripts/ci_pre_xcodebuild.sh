#!/bin/sh

# Xcode Cloud pre-xcodebuild script.
# Bridges Xcode Cloud environment variables into the Gradle-generated KMP
# Secrets.kt file by writing the ignored local.properties before xcodebuild
# invokes the Kotlin framework build phase.

set -eu

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
LOCAL_PROPERTIES="$REPO_ROOT/local.properties"

if [ "${CI_XCODEBUILD_ACTION:-}" != "archive" ]; then
    echo "Skipping WhatsApp detector archive preflight for CI_XCODEBUILD_ACTION=${CI_XCODEBUILD_ACTION:-unset}."
    exit 0
fi

# An archive must be reproducible during a detector outage. Validate configuration
# locally and let the app handle availability at the point of use.
export WHATSAPP_DETECTOR_API_KEY="${WHATSAPP_DETECTOR_API_KEY:-}"
export WHATSAPP_DETECTOR_BASE_URL="${WHATSAPP_DETECTOR_BASE_URL:-https://api.contactscleaner.tech}"

case "$WHATSAPP_DETECTOR_API_KEY" in
    '') echo "warning: No detector key configured. WhatsApp cloud linking is disabled." ;;
    *[!A-Za-z0-9_.+/=-]*) echo "error: Invalid detector key format." >&2; exit 1 ;;
esac
case "$WHATSAPP_DETECTOR_BASE_URL" in
    *[!A-Za-z0-9.:/_-]*) echo "error: Invalid detector URL." >&2; exit 1 ;;
esac
if ! printf '%s\n' "$WHATSAPP_DETECTOR_BASE_URL" | grep -Eq '^https://[A-Za-z0-9][A-Za-z0-9.-]*(:[0-9]+)?(/[A-Za-z0-9_./-]*)?$'; then
    echo "error: Expected an HTTPS detector URL." >&2
    exit 1
fi

umask 077
tmp="$(mktemp "$REPO_ROOT/.archive-properties.XXXXXX")"
trap 'rm -f "$tmp"' EXIT
if [ -f "$LOCAL_PROPERTIES" ]; then
    awk '!/^[[:space:]]*WHATSAPP_DETECTOR_(API_KEY|BASE_URL)([[:space:]]|:|=|$)/' "$LOCAL_PROPERTIES" > "$tmp"
fi
printf 'WHATSAPP_DETECTOR_API_KEY=%s\nWHATSAPP_DETECTOR_BASE_URL=%s\n' \
    "$WHATSAPP_DETECTOR_API_KEY" "$WHATSAPP_DETECTOR_BASE_URL" >> "$tmp"
mv "$tmp" "$LOCAL_PROPERTIES"
echo "Archive configuration prepared."
