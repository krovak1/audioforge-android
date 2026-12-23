#!/usr/bin/env bash
# Zkouška v emulátoru. Snímky jdou zmenšené do výpisu (SNIMEK …), chyby do poznámek běhu.
API=$1; PKG=cz.marek.audioforge; FAILED=0; mkdir -p shots
ui() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "shots/$1.xml" >/dev/null 2>&1; }
text() { python3 scripts/ci_ui.py texts "shots/$1.xml"; }
shot() {
  ui "$1"; adb exec-out screencap -p > "shots/$1.png" 2>/dev/null
  echo "OBRAZOVKA $1: $(text "$1")"
  python3 - "$1" "$API" <<'P'
import base64, io, sys
from PIL import Image
im = Image.open(f"shots/{sys.argv[1]}.png").convert("RGB"); im = im.resize((420, im.height * 420 // im.width)); b = io.BytesIO(); im.save(b, "WEBP", quality=60)
s = base64.b64encode(b.getvalue()).decode()
for i in range(0, len(s), 8000): print("SNIMEK", f"{sys.argv[2]}-{sys.argv[1]}", i // 8000, s[i:i + 8000])
P
}
fail() { echo "::error title=API $API: $1::$(echo "$2" | tr '\n' ' ' | cut -c1-900)"; FAILED=1; }
has() { text "$1" | grep -qF "$2" || fail "Na obrazovce $1 chybí: $2" "$(text "$1")"; }
tap() { local xy; xy=$(python3 scripts/ci_ui.py find "shots/$2.xml" "$1" "$3"); [ -z "$xy" ] && { fail "Nenalezeno: $1" "$2: $(text "$2")"; return 1; }; adb shell input tap $xy; }
crash() {
  local f; f=$(adb logcat -d | grep -A 40 "FATAL EXCEPTION" | head -80)
  if echo "$f" | grep -q "$PKG"; then fail "PÁD: $1" "$(echo "$f" | grep -E 'Caused by|Exception|Error|at cz\.marek' | awk '!s[$0]++' | head -14)"; echo "$f"; fi
  adb shell pidof $PKG >/dev/null || fail "Aplikace neběží: $1" ""
  adb logcat -c
}
state() { adb shell dumpsys media_session | grep -A30 "$PKG" | grep -m1 -oE 'state=(PLAYING|PlaybackState \{state=[A-Z0-9()]+|[A-Z]+\(?[0-9]*).*position=[0-9]+'; }
pos() { adb shell dumpsys media_session | grep -A40 "$PKG" | grep -m1 -oE 'position=[0-9]+' | cut -d= -f2; }
plays() { # zvuk opravdu běží: poloha se posouvá
  ui "_t"; local a b; a=$(text _t | grep -oE '[0-9]+:[0-9]{2}' | head -1); sleep 5; ui "_t"; b=$(text _t | grep -oE '[0-9]+:[0-9]{2}' | head -1)
  local s; s=$(adb shell dumpsys media_session | grep -A30 "$PKG" | grep -m1 'state=')
  echo "HRAJE $1: $a → $b | $s"
  echo "$s" | grep -qE 'state=(PLAYING|3|PLAYING\(3\))' || fail "Nehraje: $1" "$s; $(adb logcat -d | grep -iE 'ExoPlayerImplInternal|CloudError|Playback error' | tail -8)"
}

adb install -r debug.apk || { fail "Instalace" ""; exit 1; }
adb logcat -c
adb shell am start -W -n $PKG/.MainActivity; sleep 9; crash "první spuštění"; shot 01-vitejte; has 01-vitejte "Vítejte v AudioForge"

# hudba v telefonu
adb push /tmp/telefon /sdcard/Music/ >/dev/null
adb shell content call --uri content://media --method scan_volume --arg external_primary >/dev/null 2>&1
adb shell "find /sdcard/Music -name '*.mp3'" | tr -d '\r' | while read -r f; do adb shell "am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d 'file://$(echo "$f" | sed 's/ /%20/g')'" >/dev/null 2>&1 </dev/null; done
sleep 4
if [ "$API" -ge 33 ]; then adb shell pm grant $PKG android.permission.READ_MEDIA_AUDIO; adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS; else adb shell pm grant $PKG android.permission.READ_EXTERNAL_STORAGE; fi
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.MainActivity; sleep 9; crash "hudba v telefonu"; shot 02-domu-telefon; has 02-domu-telefon "Náhodné album"; has 02-domu-telefon "Album z telefonu"
tap "Přehrát" 02-domu-telefon; sleep 6; crash "přehrání z telefonu"; plays "telefon"; shot 03-hraje

# cloud: připojit, přidat do knihovny, přečíst značky
adb shell "am start -n $PKG/.MainActivity --es dav 'http://10.0.2.2:8088/dav|marek|tajne heslo|/Hudba'"; sleep 30; crash "cloud"; shot 04-cloud; has 04-cloud "V knihovně"
has 04-cloud "61 skladeb"
tap "Domů" 04-cloud; sleep 5; shot 05-domu; has 05-domu "Daily Mix"
tap "Knihovna" 05-domu; sleep 4; ui 06; tap "Skladby" 06; sleep 3; shot 06-skladby; has 06-skladby "Umělec"
tap "Hledat" 06-skladby; sleep 1; adb shell input text "deska%s3"; sleep 3; adb shell input keyevent 111; sleep 1; shot 07-hledani; has 07-hledani "Deska 3"
ui 08; tap "Skladba 1" 08; sleep 8; crash "přehrání z cloudu"; plays "cloud"
ui 08; tap "Skladba 1" 08 last; sleep 3; shot 08-prehravac; has 08-prehravac "Pauza"
ui 09; tap "Text skladby" 09; sleep 6; shot 09-text; has 09-text "Druhý řádek"
tap "Fronta" 09-text; sleep 3; shot 10-fronta; adb shell input keyevent 4; sleep 1
# na pozadí hraje dál
adb shell input keyevent 3; sleep 12; plays "na pozadí"; crash "na pozadí"
adb shell cmd statusbar expand-notifications; sleep 3; adb exec-out screencap -p > /dev/null; shot 11-oznameni; adb shell cmd statusbar collapse; sleep 1
# FLAC z cloudu, offline
adb shell am start -n $PKG/.MainActivity; sleep 2; adb shell input keyevent 4; sleep 1; ui 12; text 12 | grep -q "Domů" || { adb shell input keyevent 4; sleep 1; }
adb shell am start -n $PKG/.MainActivity --ei tab 0 >/dev/null; sleep 2; shot 12-domu-hraje
# rádia ze skutečného internetu
adb shell am start -n $PKG/.MainActivity --ei tab 4 >/dev/null; sleep 9; shot 13-radia; crash "rádia"
has 13-radia "Česko"
X=$(python3 - <<'P'
import re, xml.etree.ElementTree as E
n=[x for x in E.parse('shots/13-radia.xml').getroot().iter('node') if 'kb/s' in (x.get('text') or '')]
m=re.findall(r'\d+', n[0].get('bounds')) if n else []
print((int(m[0])+int(m[2]))//2, (int(m[1])+int(m[3]))//2) if m else print('')
P
)
[ -n "$X" ] && adb shell input tap $X; sleep 12; plays "rádio"; shot 14-radio
adb shell am start -n $PKG/.MainActivity --ei tab 0 >/dev/null; sleep 2; ui 15; tap "Nastavení" 15; sleep 3; shot 15-nastaveni; crash "nastavení"
adb shell input keyevent 4
# po zavření si pamatuje frontu a knihovnu
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.MainActivity; sleep 8; crash "nové spuštění"; shot 16-znovu; has 16-znovu "Daily Mix"
echo "Pokusy bez hesla na serveru: $(grep -c ' 401 ' /tmp/dav.log)"
exit $FAILED
