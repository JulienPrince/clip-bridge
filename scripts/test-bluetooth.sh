#!/bin/bash
# Essais réels en Bluetooth, dans les deux sens : téléphone en USB, déverrouillé, testpad installé.
# Coupe le Wi-Fi du téléphone puis le rallume, et remet le texte du presse-papiers du Mac.
set -uo pipefail
cd "$(dirname "$0")/.."
SAVED="$(pbpaste)"; trap 'adb shell svc wifi enable </dev/null; printf %s "$SAVED" | pbcopy' EXIT
now() { python3 -c 'import time;print(time.time())'; }
since() { python3 -c "import time;print(f'{time.time()-$1:.1f} s')"; }
sha() { shasum -a 256 | cut -c1-64; }
wait_log() { for _ in $(seq $(($3 * 5))); do adb logcat -d -s "$1:I" </dev/null | grep -q "$2" && return 0; sleep 0.2; done; return 1; }
pad() { adb shell am force-stop dev.clipbridge.testpad </dev/null; adb shell am start -n dev.clipbridge.testpad/.PadActivity "$@" </dev/null >/dev/null; sleep 1.5; }
R=$RANDOM
pad --es t repere; NORMAL=$(./scripts/phone.sh find NORMAL) || exit 1; sleep 2
adb logcat -c </dev/null; adb shell svc wifi disable </dev/null; T=$(now)
wait_log clip-bridge "Connecté en Bluetooth" 30 && echo "OK   bascule en Bluetooth : $(since $T)" || { echo "RATÉ bascule en Bluetooth"; exit 1; }
pad --es t mac; n=0
for i in $(seq 10); do X="Été n°$i 🎄 $R"; H=$(printf %s "$X" | sha); printf %s "$X" | pbcopy; wait_log testpad "$H" 5 && n=$((n + 1)); done
echo "Mac vers téléphone : $n/10"
BIG=$(python3 -c 'print("abc é 🎁 " * 74000, end="")'); H=$(printf %s "$BIG" | sha); T=$(now); printf %s "$BIG" | pbcopy
wait_log testpad "$H" 90 && echo "OK   1 Mo vers le téléphone : $(since $T)" || echo "RATÉ 1 Mo vers le téléphone"
n=0
for i in $(seq 10); do pad --es t "tel$R-$i"; adb shell input tap $NORMAL </dev/null; for _ in $(seq 40); do [ "$(pbpaste)" = "tel$R-$i" ] && { n=$((n + 1)); break; }; sleep 0.1; done; done
echo "Téléphone vers Mac : $n/10"
pad --es t long --ei n 74000; T=$(now); adb shell input tap $NORMAL </dev/null
ok=non; for _ in $(seq 180); do [ "$(pbpaste | sha)" = "$H" ] && { ok=oui; break; }; sleep 0.5; done
[ $ok = oui ] && echo "OK   1 Mo vers le Mac : $(since $T)" || echo "RATÉ 1 Mo vers le Mac"
adb logcat -d -s clip-bridge:I </dev/null | grep -c "Connexion terminée" | sed 's/^/coupures pendant les essais (1 attendue) : /'
adb logcat -c </dev/null; adb shell svc wifi enable </dev/null; T=$(now)
wait_log clip-bridge "Connecté en Wi-Fi" 40 && echo "OK   retour en Wi-Fi : $(since $T)" || echo "RATÉ retour en Wi-Fi"
