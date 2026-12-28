#!/usr/bin/env bash
# Spustí aplikaci v emulátoru, ověří, že nespadla, a snímky vypíše do logu.
set -u; A=vystup-play/universal.apk
adb shell settings put secure immersive_mode_confirmations confirmed; adb shell settings put global heads_up_notifications_enabled 0
adb shell wm size "${OBRAZ:-1080x1920}"; adb shell wm density 420
adb install -r -g "$A" || exit 1
adb logcat -c; T=$(date +%s)
adb shell monkey -p "$BALICEK" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
snimek() { adb exec-out screencap -p > s.png; python3 -c "
from PIL import Image;import io,base64
i=Image.open('s.png').convert('RGB');b=len(i.resize((60,60)).getcolors(9999) or []);i.thumbnail((1920,1920));o=io.BytesIO();i.save(o,'WEBP',quality=70)
print('BAREV',b);s=base64.b64encode(o.getvalue()).decode()
for n in range(0,len(s),3000):print('SNIMEK $1',n//3000,s[n:n+3000])"; }
sleep "${CEKAT:-25}"; snimek 1; sleep 15; snimek 2
echo "--- BEH APLIKACE"; adb logcat -d | grep -E " (godot|chromium|AndroidRuntime|Godot|zahrada|lomnice|ReactNativeJS|linker) *:| E .*${BALICEK}" | cut -c1-220 | tail -40; echo "---"
PID=$(adb shell pidof "$BALICEK"); P=$(adb logcat -d | grep -E "FATAL EXCEPTION|Fatal signal|ANR in $BALICEK" -A12 | grep -A12 -B2 -F "$BALICEK" | head -40)
if [ -z "$PID" ] || [ -n "$P" ]; then echo "$P"; echo "::error::Aplikace v emulátoru neběží nebo spadla."; exit 1; fi
echo "ZKOUSKA OK, běží jako $PID"
