#!/bin/sh
set -eu
root="$(cd "$(dirname "$0")/../.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp/iosApp/ci_scripts"
cp "$root/iosApp/ci_scripts/ci_pre_xcodebuild.sh" "$tmp/iosApp/ci_scripts/"
cd "$tmp"
export CI_XCODEBUILD_ACTION=archive
export WHATSAPP_DETECTOR_BASE_URL=https://example.invalid
export WHATSAPP_DETECTOR_API_KEY=test-only
printf 'sdk.dir=keep\nWHATSAPP_DETECTOR_API_KEY=old\n' > local.properties
printf '#!/bin/sh\ntouch network-called\nexit 1\n' > curl
chmod +x curl
export PATH="$tmp:$PATH"
run() { sh iosApp/ci_scripts/ci_pre_xcodebuild.sh; }
run
test ! -f network-called
grep -qx 'sdk.dir=keep' local.properties
grep -qx 'WHATSAPP_DETECTOR_API_KEY=test-only' local.properties
unset WHATSAPP_DETECTOR_API_KEY
run
grep -qx 'WHATSAPP_DETECTOR_API_KEY=' local.properties
test "$(grep -c '^WHATSAPP_DETECTOR_API_KEY=' local.properties)" = 1
if WHATSAPP_DETECTOR_BASE_URL=http://unsafe.invalid run; then exit 1; fi
if WHATSAPP_DETECTOR_API_KEY='bad"key' run; then exit 1; fi
CI_XCODEBUILD_ACTION='test' run
echo 'Archive configuration tests passed'
