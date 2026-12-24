#!/bin/bash
# Échoue si le code des applis contient une adresse Internet ou un client web.
set -uo pipefail
cd "$(dirname "$0")/.."
if grep -rnE 'https?://|URLSession|HttpURLConnection|openConnection\(|WebView|InetAddress\.getByName|getAllByName|NWConnection\(' \
    macos/Sources android/app/src/main --include='*.swift' --include='*.kt' --include='*.xml' | grep -v 'schemas.android.com'; then
  echo "ÉCHEC : accès réseau non prévu"; exit 1
fi
echo "OK : aucune adresse Internet dans le code"
