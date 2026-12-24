#!/bin/bash
# Essais réels des images, dans les deux sens : téléphone en USB, déverrouillé, connecté en Wi-Fi, testpad installé.
# Remet le presse-papiers du Mac et le Wi-Fi du téléphone à la fin.
set -uo pipefail
cd "$(dirname "$0")/.."
TMP=$(mktemp -d); swiftc -O scripts/clip.swift -o "$TMP/clip" || exit 1
"$TMP/clip" save "$TMP"; trap 'adb shell svc wifi enable </dev/null; "$TMP/clip" restore "$TMP"' EXIT
now() { python3 -c 'import time;print(time.time())'; }
since() { python3 -c "import time;print(f'{time.time()-$1:.1f} s')"; }
wait_log() { for _ in $(seq $(($3 * 5))); do adb logcat -d -s "$1:I" </dev/null | grep -q "$2" && return 0; sleep 0.2; done; return 1; }
pad() { adb shell am force-stop dev.clipbridge.testpad </dev/null; adb logcat -c </dev/null; adb shell am start -n dev.clipbridge.testpad/.PadActivity "$@" </dev/null >/dev/null; sleep "${WAIT:-1.5}"; }
ready() { adb logcat -d -s testpad:I </dev/null | sed -n 's/.*PRET \([0-9a-f]*\) .*/\1/p' | tail -1; }
miss() { echo "--- raté : $1"; adb logcat -d -v time -s testpad clip-bridge </dev/null | cut -c7-170 | tail -18; }
on_mac() { for _ in $(seq $(($3 * 4))); do [ "$("$TMP/clip" sha "$2")" = "$1" ] && return 0; sleep 0.25; done; return 1; }
noise() { python3 -I - "$1" "$2" <<'PY'
import sys,os,zlib,struct
side=int(sys.argv[2]); raw=b"".join(b"\0"+os.urandom(side*3) for _ in range(side))
c=lambda t,d: struct.pack(">I",len(d))+t+d+struct.pack(">I",zlib.crc32(t+d))
open(sys.argv[1],"wb").write(b"\x89PNG\r\n\x1a\n"+c(b"IHDR",struct.pack(">IIBBBBB",side,side,8,2,0,0,0))+c(b"IDAT",zlib.compress(raw,1))+c(b"IEND",b""))
PY
}
front() { adb shell dumpsys window </dev/null | grep -m1 mCurrentFocus | grep -q testpad || { echo "ARRÊT : le téléphone est utilisé ou verrouillé, essais non valables"; exit 1; }; }
sha() { shasum -a 256 "$1" | cut -c1-64; }
pad --es t repere; NORMAL=$(./scripts/phone.sh find NORMAL) || exit 1; SENSIBLE=$(./scripts/phone.sh find SENSIBLE); sleep 2

n=0; for i in $(seq 10); do F="$TMP/$i.png"; T=public.png; noise "$F" 200; front
  [ $((i % 2)) = 0 ] && { sips -s format jpeg "$F" --out "$TMP/$i.jpg" >/dev/null; F="$TMP/$i.jpg"; T=public.jpeg; }
  adb logcat -c </dev/null; "$TMP/clip" set "$F" $T; if wait_log testpad "$(sha "$F")" 8; then n=$((n + 1)); else miss "$i $T"; fi; done
echo "Images Mac vers téléphone : $n/10"
noise "$TMP/big.png" 1860; echo "grosse image : $(stat -f %z "$TMP/big.png") octets"
adb logcat -c </dev/null; T=$(now); "$TMP/clip" set "$TMP/big.png" public.png; wait_log testpad "$(sha "$TMP/big.png")" 40 && echo "OK   10 Mo vers le téléphone : $(since $T)" || echo "RATÉ 10 Mo vers le téléphone"
noise "$TMP/huge.png" 2000; adb logcat -c </dev/null; "$TMP/clip" set "$TMP/huge.png" public.png; sleep 5
adb logcat -d -s testpad:I </dev/null | grep -q RECU && echo "RATÉ image trop lourde reçue" || echo "OK   plus de 10 Mo : non envoyée"
sips -s format tiff "$TMP/1.png" --out "$TMP/1.tiff" >/dev/null; adb logcat -c </dev/null; "$TMP/clip" set "$TMP/1.tiff" public.tiff; wait_log testpad "RECU .*image/png" 10 && echo "OK   TIFF converti en PNG" || echo "RATÉ TIFF"

n=0; for i in $(seq 10); do K=png; T=public.png; [ $((i % 2)) = 0 ] && { K=jpg; T=public.jpeg; }
  pad --es t x --es img $K --ei px 400; front; H=$(ready); adb shell input tap $NORMAL </dev/null; if on_mac "$H" $T 8; then n=$((n + 1)); else miss "$i $K, empreinte ${H:-absente}"; fi; done
echo "Images téléphone vers Mac : $n/10"
WAIT=5 pad --es t x --es img png --ei px 1720; H=$(ready); adb logcat -d -s testpad:I </dev/null | sed -n 's/.*PRET [0-9a-f]* /grosse image : /p'; T=$(now); adb shell input tap $NORMAL </dev/null; on_mac "$H" public.png 40 && echo "OK   10 Mo vers le Mac : $(since $T)" || echo "RATÉ 10 Mo vers le Mac"
pad --es t x --es img webp --ei px 400; adb shell input tap $NORMAL </dev/null; wait_log clip-bridge "Image envoyée" 8 && echo "OK   WebP converti" || echo "RATÉ WebP"
WAIT=6 pad --es t x --es img png --ei px 2300; adb shell input tap $NORMAL </dev/null; wait_log clip-bridge "Image non envoyée" 10 && echo "OK   plus de 10 Mo : refusée" || echo "RATÉ image trop lourde"
pad --es t x --es img png --ei px 300; front; H=$(ready); adb shell input tap $SENSIBLE </dev/null; on_mac "$H" public.png 3 && echo "FUITE image sensible" || echo "OK   image sensible bloquée"

adb logcat -c </dev/null; adb shell svc wifi disable </dev/null; wait_log clip-bridge "Connecté en Bluetooth" 30 || echo "RATÉ bascule en Bluetooth"
pad --es t x --es img png --ei px 300; front; H=$(ready); adb shell input tap $NORMAL </dev/null; wait_log clip-bridge "Image en attente du Wi-Fi" 6 && ! on_mac "$H" public.png 3 && echo "OK   téléphone : l'image attend le Wi-Fi" || echo "RATÉ attente côté téléphone"
adb shell svc wifi enable </dev/null; on_mac "$H" public.png 25 && echo "OK   téléphone : l'image part au retour du Wi-Fi" || echo "RATÉ envoi au retour du Wi-Fi"
sleep 3; adb logcat -c </dev/null; adb shell svc wifi disable </dev/null; wait_log clip-bridge "Connecté en Bluetooth" 30 || echo "RATÉ bascule en Bluetooth"
noise "$TMP/w.png" 210; H=$(sha "$TMP/w.png"); "$TMP/clip" set "$TMP/w.png" public.png; wait_log testpad "$H" 5 && echo "RATÉ image envoyée en Bluetooth" || echo "OK   Mac : l'image attend le Wi-Fi"
adb shell svc wifi enable </dev/null; wait_log testpad "$H" 25 && echo "OK   Mac : l'image part au retour du Wi-Fi" || echo "RATÉ envoi au retour du Wi-Fi"
