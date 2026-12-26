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
strip_quotes_and_trim() {
    printf '%s' "${1:-}" | sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//' -e 's/^"\(.*\)"$/\1/' -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//'
}

WHATSAPP_DETECTOR_API_KEY="$(strip_quotes_and_trim "${WHATSAPP_DETECTOR_API_KEY:-}")"
WHATSAPP_DETECTOR_BASE_URL="$(strip_quotes_and_trim "${WHATSAPP_DETECTOR_BASE_URL:-}")"
if [ -z "$WHATSAPP_DETECTOR_BASE_URL" ]; then
    WHATSAPP_DETECTOR_BASE_URL="https://api.contactscleaner.tech"
fi
REVENUECAT_IOS_API_KEY="$(strip_quotes_and_trim "${REVENUECAT_IOS_API_KEY:-}")"
REVENUECAT_API_KEY="$(strip_quotes_and_trim "${REVENUECAT_API_KEY:-}")"

export WHATSAPP_DETECTOR_API_KEY
export WHATSAPP_DETECTOR_BASE_URL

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
case "$REVENUECAT_IOS_API_KEY" in
    ''|goog_*) ;;
    *[!A-Za-z0-9_.-]*) echo "error: Invalid REVENUECAT_IOS_API_KEY format." >&2; exit 1 ;;
esac
case "$REVENUECAT_API_KEY" in
    ''|goog_*) ;;
    *[!A-Za-z0-9_.-]*) echo "error: Invalid REVENUECAT_API_KEY format." >&2; exit 1 ;;
esac

umask 077
tmp="$(mktemp "$REPO_ROOT/.archive-properties.XXXXXX")"
trap 'rm -f "$tmp"' EXIT
if [ -f "$LOCAL_PROPERTIES" ]; then
    awk '!/^[[:space:]]*(WHATSAPP_DETECTOR_(API_KEY|BASE_URL)|REVENUECAT_(IOS_)?API_KEY)([[:space:]]|:|=|$)/' "$LOCAL_PROPERTIES" > "$tmp"
fi
printf 'WHATSAPP_DETECTOR_API_KEY=%s\nWHATSAPP_DETECTOR_BASE_URL=%s\n' \
    "$WHATSAPP_DETECTOR_API_KEY" "$WHATSAPP_DETECTOR_BASE_URL" >> "$tmp"
if [ -n "$REVENUECAT_IOS_API_KEY" ] && [ "${REVENUECAT_IOS_API_KEY#goog_}" = "$REVENUECAT_IOS_API_KEY" ]; then
    printf 'REVENUECAT_IOS_API_KEY=%s\n' "$REVENUECAT_IOS_API_KEY" >> "$tmp"
fi
if [ -n "$REVENUECAT_API_KEY" ] && [ "${REVENUECAT_API_KEY#goog_}" = "$REVENUECAT_API_KEY" ]; then
    printf 'REVENUECAT_API_KEY=%s\n' "$REVENUECAT_API_KEY" >> "$tmp"
fi
mv "$tmp" "$LOCAL_PROPERTIES"
echo "Archive configuration prepared."
