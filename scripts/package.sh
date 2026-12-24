#!/bin/bash
# Prépare les fichiers d'une release publique dans dist/, sans certificat ni information personnelle.
# Lancer avant : build-mac.sh et gradlew assembleRelease.
set -euo pipefail
cd "$(dirname "$0")/.."
VERSION=$(plutil -extract CFBundleShortVersionString raw macos/Info.plist)
TMP=$(mktemp -d); mkdir -p dist
MAC="dist/clip-bridge-$VERSION-mac.zip"; APK="dist/clip-bridge-$VERSION-android.apk"
# Signature locale anonyme : un certificat Apple Development contient l'adresse de son propriétaire.
ditto macos/dist/clip-bridge.app "$TMP/clip-bridge.app"
xattr -cr "$TMP/clip-bridge.app"
strip -S "$TMP/clip-bridge.app/Contents/MacOS/ClipBridge" 2>/dev/null # Retire les chemins de compilation.
codesign --force --options runtime --sign - "$TMP/clip-bridge.app"
ditto -c -k --norsrc --noextattr --keepParent "$TMP/clip-bridge.app" "$MAC"
cp android/app/build/outputs/apk/release/app-release.apk "$APK"
mkdir "$TMP/mac" "$TMP/apk"; unzip -q "$MAC" -d "$TMP/mac"; unzip -q "$APK" -d "$TMP/apk"
codesign --verify --strict "$TMP/mac/clip-bridge.app"
# Adresses e-mail, dossiers de cette machine, certificats Apple.
if LC_ALL=C grep -raoE "Apple Development|Developer ID Application:|/Users/|/Volumes/|[A-Za-z0-9._%+-]+@(icloud|gmail|me|mac|outlook|hotmail|yahoo)\." "$TMP/mac" "$TMP/apk"; then
  echo "ÉCHEC : information personnelle trouvée, ne pas publier"; exit 1
fi
echo "OK : $MAC et $APK"
