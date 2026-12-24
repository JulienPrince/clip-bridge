#!/bin/bash
# Compile et signe l'appli Mac dans macos/dist/clip-bridge.app
set -euo pipefail
cd "$(dirname "$0")/../macos"
# Une version par puce (Apple et Intel), réunies en un seul fichier.
for arch in arm64 x86_64; do
  swift build -c release --product ClipBridge --triple "$arch-apple-macosx14.0" --scratch-path ".build/$arch"
done
APP=dist/clip-bridge.app
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp Info.plist "$APP/Contents/Info.plist"
cp AppIcon.icns "$APP/Contents/Resources/AppIcon.icns"
# Nouveau fichier puis remplacement : macOS arrête une appli dont on réécrit le fichier en place.
lipo -create .build/{arm64,x86_64}/release/ClipBridge -output "$APP/Contents/ClipBridge.new"
mv -f "$APP/Contents/ClipBridge.new" "$APP/Contents/MacOS/ClipBridge"
# Une signature stable évite de redemander les autorisations à chaque compilation.
IDENTITY="${SIGN_IDENTITY:-$(security find-identity -v -p codesigning | awk '/Apple Development/ {print $2; exit}')}"
codesign --force --options runtime --sign "${IDENTITY:--}" "$APP"
codesign --verify --strict "$APP"
echo "OK : macos/$APP"
