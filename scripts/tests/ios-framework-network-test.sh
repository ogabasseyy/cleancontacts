#!/bin/sh
set -eu
root="$(cd "$(dirname "$0")/../.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
cd "$tmp"
export CI_XCODEBUILD_ACTION=archive
run() { sh "$root/iosApp/ci_scripts/build-framework.sh"; }
cat > gradlew <<'FAKE'
#!/bin/sh
test "$1" = :composeApp:embedAndSignAppleFrameworkForXcode || exit 9
echo attempt >> calls
if [ "$MODE" = reset ] && [ "$(wc -l < calls)" -gt 1 ]; then exit 0; fi
if [ "$MODE" != compile ]; then echo "java.net.SocketException: Connection reset" >&2; fi
echo "error: $MODE" >&2
exit 7
FAKE
chmod +x gradlew
export MODE=compile
if run; then exit 1; else test "$?" = 7; fi
test "$(wc -l < calls)" -eq 1
: > calls
export MODE=reset
run
test "$(wc -l < calls)" -eq 2
: > calls
export MODE=persistent
if run; then exit 1; else test "$?" = 7; fi
test "$(wc -l < calls)" -eq 3
: > calls
unset CI_XCODEBUILD_ACTION
if run; then exit 1; else test "$?" = 7; fi
test "$(wc -l < calls)" -eq 1
