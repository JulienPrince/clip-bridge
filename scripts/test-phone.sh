#!/bin/bash
# Essais réels Pixel vers Mac avec l'appli testpad. Remet le texte du presse-papiers du Mac à la fin.
set -uo pipefail
cd "$(dirname "$0")/.."
SAVED="$(pbpaste)"; trap 'printf %s "$SAVED" | pbcopy' EXIT
pad() { adb shell am force-stop dev.clipbridge.testpad </dev/null; adb shell am start -n dev.clipbridge.testpad/.PadActivity --es t "$1" </dev/null >/dev/null; sleep 2; }
got() { for _ in $(seq 30); do [ "$(pbpaste)" = "$1" ] && return 0; sleep 0.1; done; return 1; }
want() { if got "$1"; then echo "OK   $2"; else echo "RATÉ $2"; fi; }
never() { if got "$1"; then echo "FUITE $2"; else echo "OK   $2"; fi; }
tap() { adb shell input tap $1 </dev/null; }
R=$RANDOM
# uiautomator coupe et relance les services d'accessibilité : positions relevées une seule fois, avant les essais.
pad "repere"; NORMAL=$(./scripts/phone.sh find NORMAL) || exit 1; SENSIBLE=$(./scripts/phone.sh find SENSIBLE); CHAMP=$(./scripts/phone.sh find repere)
adb shell input swipe $CHAMP $CHAMP 700 </dev/null; sleep 1; MENU=$(./scripts/phone.sh find Copier) || true; sleep 2
case "${1:-tout}" in
exclu) pad "exclu$R"; tap "$NORMAL"; never "exclu$R" "appli exclue : rien n'est envoyé" ;;
serie)
  n=0; for i in $(seq 10); do pad "serie$R-$i"; tap "$NORMAL"; got "serie$R-$i" && n=$((n + 1)); done; echo "$n/10 copies reçues" ;;
*)
  pad "bouton$R"; tap "$NORMAL"; want "bouton$R" "copie par un bouton"
  if [ -n "$MENU" ]; then
    pad "menu$R"; adb shell input swipe $CHAMP $CHAMP 700 </dev/null; sleep 1; tap "$MENU"; want "menu$R" "copie par le menu Copier"
  fi
  adb logcat -c </dev/null; pad "sensible$R"; tap "$SENSIBLE"; never "sensible$R" "copie sensible non reçue"
  adb logcat -d -s clip-bridge </dev/null | grep -q "Copie sensible ignorée" && echo "OK   le filtre a bien joué" || echo "RATÉ le filtre n'a pas été sollicité"
  pad "clavier$R"; tap "$CHAMP"; sleep 1
  adb shell input keycombination 113 29 </dev/null; sleep 0.3; adb shell input keycombination 113 31 </dev/null
  want "clavier$R" "copie depuis un champ de texte"
  adb shell dumpsys input_method </dev/null | grep -q "mInputShown=true" && echo "OK   le clavier reste ouvert" || echo "NOTE le clavier n'est pas affiché" ;;
esac
