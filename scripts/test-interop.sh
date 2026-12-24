#!/bin/bash
# Fait dialoguer le code Android (JVM) avec le vrai serveur Swift, en local.
set -euo pipefail
cd "$(dirname "$0")/.."
OUT="$(mktemp)"
swift build --package-path macos --product clipbridge-devserver >/dev/null
"$(swift build --package-path macos --show-bin-path)/clipbridge-devserver" > "$OUT" &
SERVER=$!
trap 'kill $SERVER 2>/dev/null' EXIT
for _ in $(seq 50); do [ -s "$OUT" ] && break; sleep 0.1; done
cd android
CLIPBRIDGE_URI="$(head -1 "$OUT")" ./gradlew --console=plain testDebugUnitTest --rerun "$@"
