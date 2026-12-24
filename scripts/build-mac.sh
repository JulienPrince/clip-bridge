#!/bin/bash
# Compile et signe l'appli Mac dans macos/dist/clip-bridge.app
set -euo pipefail
cd "$(dirname "$0")/../macos"
swift build -c release --product ClipBridge
APP=dist/clip-bridge.app
mkdir -p "$APP/Contents/MacOS"
cp Info.plist "$APP/Contents/Info.plist"
# Nouveau fichier puis remplacement : macOS arrête une appli dont on réécrit le fichier en place.
cp "$(swift build -c release --show-bin-path)/ClipBridge" "$APP/Contents/ClipBridge.new"
mv -f "$APP/Contents/ClipBridge.new" "$APP/Contents/MacOS/ClipBridge"
# Une signature stable évite de redemander les autorisations à chaque compilation.
IDENTITY="${SIGN_IDENTITY:-$(security find-identity -v -p codesigning | awk '/Apple Development/ {print $2; exit}')}"
codesign --force --options runtime --sign "${IDENTITY:--}" "$APP"
codesign --verify --strict "$APP"
echo "OK : macos/$APP"
