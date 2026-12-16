#!/bin/sh
# Xcode Cloud runs post-clone and the Gradle build phase in separate shells.
set -eu
dest="$1/.gradle/cloud-jdk"
if [ -x "$dest/Contents/Home/bin/java" ]; then
    exec "$dest/Contents/Home/bin/java" -version
fi
case "$(uname -m)" in
    arm64) arch=aarch64; sha=48067f2b7c958ed104a9d8a5749be7d25220b0a356b4d2d1bcfaab3e16ad0b14 ;;
    x86_64) arch=x64; sha=1b5eff1741bb83d32e2e19aade71452bb42e40f047c01d3e178d438304c9a26d ;;
    *) echo "error: Unsupported Xcode Cloud architecture" >&2; exit 1 ;;
esac
mkdir -p "$1/.gradle"
tmp="$(mktemp -d "$1/.gradle/jdk.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT
cd "$tmp"
url="https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jdk_${arch}_mac_hotspot_21.0.13.1_2.tar.gz"
curl --proto '=https' --fail --location --retry 3 --connect-timeout 20 --max-time 300 --silent --show-error "$url" -o jdk.tar.gz
printf '%s  jdk.tar.gz\n' "$sha" | shasum -a 256 -c -
mkdir bundle
tar -xzf jdk.tar.gz --strip-components=1 -C bundle
bundle/Contents/Home/bin/java -version
mv bundle "$dest"
