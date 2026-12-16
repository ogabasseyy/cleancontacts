#!/bin/sh

# Xcode Cloud post-clone script
# Installs Java for KMP Gradle builds and prepares iOS versioning.

set -e

echo "=== Installing Java for Xcode Cloud ==="

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"

sh "$SCRIPT_DIR/install-jdk.sh" "$REPO_ROOT"

echo "=== Syncing iOS versioning for Xcode Cloud ==="
"$REPO_ROOT/scripts/sync-version.sh"

exit 0
