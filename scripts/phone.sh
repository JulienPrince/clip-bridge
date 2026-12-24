#!/bin/bash
# Aides pour les essais sur le téléphone : tap <libellé>, hold <libellé>, find <libellé>
set -euo pipefail
find_xy() {
  adb shell 'uiautomator dump --windows /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml; rm -f /data/local/tmp/ui.xml' </dev/null |
  python3 -I -c '
import re,sys
want=sys.argv[1].lower()
for n in re.findall(r"<node [^>]*>",sys.stdin.read()):
    g=lambda k:(re.search(" "+k+r"=\"([^\"]*)\"",n) or [0,""])[1].lower()
    if want in (g("text"),g("content-desc")):
        a=list(map(int,re.findall(r"\d+",g("bounds")))); print((a[0]+a[2])//2,(a[1]+a[3])//2); break' "$1"
}
XY=$(find_xy "$2"); [ -n "$XY" ] || { echo "introuvable : $2" >&2; exit 1; }
case $1 in
  find) echo "$XY" ;;
  tap) adb shell input tap $XY </dev/null ;;
  hold) adb shell input swipe $XY $XY 700 </dev/null ;;
esac
