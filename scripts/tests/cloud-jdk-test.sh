#!/bin/sh
set -eu
root="$(cd "$(dirname "$0")/../.." && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
cd "$tmp"
mkdir -p fake
printf '#!/bin/sh\necho arm64\n' > fake/uname
printf '#!/bin/sh\ntouch "$marker"\n' > fake/curl
printf '#!/bin/sh\nexit 1\n' > fake/shasum
chmod +x fake/*
export marker="$tmp/downloaded"
export PATH="$tmp/fake:$PATH"
install_jdk() { sh "$root/iosApp/ci_scripts/install-jdk.sh" "$tmp"; }
if install_jdk; then exit 1; fi
test -f downloaded
test ! -e .gradle/cloud-jdk/Contents/Home/bin/java
rm downloaded
mkdir -p .gradle/cloud-jdk/Contents/Home/bin
printf '#!/bin/sh\nexit 0\n' > .gradle/cloud-jdk/Contents/Home/bin/java
chmod +x .gradle/cloud-jdk/Contents/Home/bin/java
install_jdk
test ! -f downloaded
grep -q 'cloud-jdk/Contents/Home' "$root/iosApp/CleanContactsAI.xcodeproj/project.pbxproj"
