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
# pomalý emulátor kreslí se zpožděním: než se to ohlásí jako chyba, obrazovka se načte znovu
has() { local n; for n in 1 2 3; do text "$1" | grep -qF "$2" && return 0; sleep 3; ui "$1"; done; fail "Na obrazovce $1 chybí: $2" "$(text "$1")"; }
tap() { local xy n; for n in 1 2 3 4; do xy=$(python3 scripts/ci_ui.py find "shots/$2.xml" "$1" "$3"); [ -n "$xy" ] && { adb shell input tap $xy; return 0; }; sleep 3; ui "$2"; done; fail "Nenalezeno: $1" "$2: $(text "$2")"; return 1; }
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
  echo "$s" | grep -qE 'state=(PLAYING|3|PLAYING\(3\))' || { fail "Nehraje: $1" "$s"; echo "ZAZNAM $1"; grep -E "$PKG|AudioForge|MediaSession|ExoPlayer|AudioFocus|ActivityManager| $(adb shell pidof $PKG | tr -d '\r') " shots/zaznam.txt | tail -90 | cut -c1-240; }
}

adb logcat -G 8M; adb logcat > shots/zaznam.txt 2>/dev/null &
adb install -r debug.apk || { fail "Instalace" ""; exit 1; }
adb shell settings put global window_animation_scale 0; adb shell settings put global transition_animation_scale 0
adb logcat -c
adb shell am start -W -n $PKG/.MainActivity; sleep 9; crash "první spuštění"; shot 01-vitejte; has 01-vitejte "Vítejte v AudioForge"

# hudba v telefonu
adb push /tmp/telefon /sdcard/Music/ >/dev/null
adb shell content call --uri content://media --method scan_volume --arg external_primary >/dev/null 2>&1
adb shell "find /sdcard/Music -name '*.mp3'" | tr -d '\r' | while read -r f; do adb shell "am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d 'file://$(echo "$f" | sed 's/ /%20/g')'" >/dev/null 2>&1 </dev/null; done
sleep 4
if [ "$API" -ge 33 ]; then adb shell pm grant $PKG android.permission.READ_MEDIA_AUDIO; adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS; else adb shell pm grant $PKG android.permission.READ_EXTERNAL_STORAGE; fi
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.MainActivity; sleep 9; crash "hudba v telefonu"; shot 02-domu-telefon; has 02-domu-telefon "Nově přidaná alba"; has 02-domu-telefon "Album z telefonu"
tap "Přehrát" 02-domu-telefon; sleep 6; crash "přehrání z telefonu"; plays "telefon"; shot 03-hraje

# cloud: připojit, přidat do knihovny, přečíst značky
go() { adb shell "am start -n $PKG/.MainActivity --ei tab $1 $2" >/dev/null; sleep "${3:-3}"; }
go 3 "--es dav 'http://10.0.2.2:8088/dav|marek|tajne heslo|/Hudba'" 30; crash "cloud"; shot 04-cloud; has 04-cloud "Přehrát složku"
adb shell input keyevent 4; sleep 3; shot 04b; has 04b "V knihovně 52 skladeb"
# pCloud: přihlášení přes prohlížeč proti náhradnímu serveru; odpověď prohlížeče zastoupí curl
go 3 "--es pcloud http://10.0.2.2:8089" 3; ui 04c; tap "pCloud" 04c; sleep 5
st=$(adb logcat -d -s AudioForge | grep -oE 'state=[A-Za-z0-9_-]+' | tail -1); [ -n "$st" ] || fail "pCloud nespustil přihlášení" "$(text 04c)"
adb forward tcp:53682 tcp:53682 >/dev/null
curl -s http://localhost:53682/ | grep -q "location.hash" || fail "pCloud: stránka nepředá přihlášení" ""
curl -s "http://localhost:53682/cb?access_token=zkusebni-token&token_type=bearer&locationid=2&$st" | grep -q "Hotovo" || fail "pCloud: přihlášení neprošlo" ""
go 3 "" 4; shot 04-pcloud; has 04-pcloud "Hudba"; crash "přihlášení k pCloudu"
tap "Přehrát složku" 04-pcloud; sleep 12; plays "pCloud"
curl -s http://127.0.0.1:8089/expire >/dev/null; for n in 1 2 3; do adb shell input keyevent 87; sleep 3; done; sleep 4; plays "pCloud po změně sítě"; crash "pCloud"
adb shell input keyevent 4; sleep 2; shot 04d; has 04d "zkouska@example.com"
go 0 "" 5; shot 05-domu; has 05-domu "Daily Mix"; has 05-domu "Umělec"; has 05-domu "Proud"
adb shell input swipe 160 500 160 150 300; sleep 2; shot 05b-domu; adb shell input swipe 160 150 160 500 300
for v in big small list compact; do go 0 "--es velikost $v" 2; adb shell input swipe 160 500 160 150 300; sleep 2; shot "05-$v"; done; go 0 "--es velikost grid" 1; crash "velikosti"
go 1 "" 4; shot 06-alba; has 06-alba "Album z telefonu"
adb shell input swipe 280 175 60 175 300; sleep 1; ui 06b; tap "Složky" 06b; sleep 3; shot 06-slozky; has 06-slozky "Telefon"
tap "Zkušební cloud" 06-slozky; sleep 2; ui 06c; tap "Hudba" 06c last; sleep 2; shot 06-slozka; has 06-slozka "Bez značek"
tap "Bez značek" 06-slozka; sleep 2; shot 06-slozka2; has 06-slozka2 "nahrávka"
tap "Přehrát" 06-slozka2; sleep 7; plays "složka"; crash "složky"
go 1 "" 2; adb shell input swipe 280 175 60 175 300; sleep 1; ui 06d; tap "Bez ID3 tagů" 06d; sleep 2; shot 06-bezid3; has 06-bezid3 "nahrávka"
tap "Velikost" 06-bezid3; sleep 2; shot 06-nabidka; has 06-nabidka "Jen s ID3 tagy"; tap "Jen s ID3 tagy" 06-nabidka; sleep 2; ui 06e; tap "Složky" 06e; sleep 2; ui 06e; has 06e "Zrušit filtr"; tap "Zrušit filtr" 06e; sleep 1
adb shell "am start -n $PKG/.MainActivity --ei tab 1 --es hledat 'deska 3'" >/dev/null; sleep 4; shot 07-hledani; tap "Umělec 3 · 2013" 07-hledani; sleep 4; shot 08-album; has 08-album "4 skladby"
tap "Přehrát" 08-album; sleep 9; crash "přehrání z cloudu"; plays "cloud"; ui 09; has 09 "Pauza"
adb shell dumpsys media_session | grep -A40 "$PKG" | grep -m1 -i "description=" | tee /tmp/popis; grep -q "Umělec 3" /tmp/popis || fail "Scrobbler nedostane údaje" "$(cat /tmp/popis)"
P=$(python3 - <<'Q'
import re, xml.etree.ElementTree as E
n=[x for x in E.parse('shots/09.xml').getroot().iter('node') if x.get('content-desc')=='Pauza']
m=re.findall(r'\d+', n[-1].get('bounds')) if n else []
print(60, (int(m[1])+int(m[3]))//2) if m else print('')
Q
)
adb shell input tap $P; sleep 3; shot 10-prehravac; has 10-prehravac "Časovač vypnutí"
tap "Text skladby" 10-prehravac; sleep 6; shot 11-text; has 11-text "Druhý řádek"
tap "Fronta" 11-text; sleep 3; shot 12-fronta; adb shell input keyevent 4; sleep 1
ui 12b; tap "Text skladby" 12b; sleep 2
tap "Vizualizace" 10-prehravac; sleep 1; shot 10a-sloupce; has 10a-sloupce "Zobrazit obal"
for v in zrcadlo osciloskop kruh vodopad tunel; do adb shell input tap 160 200; [ $v = vodopad ] && sleep 6 || sleep .3; shot "10-$v"; done; adb shell input tap 160 200; sleep 1; ui 10b
adb shell input tap 240 437; sleep 1; shot 10-displej
tap "Na celou obrazovku" 10b; sleep 3; shot 10-cela; has 10-cela "Zmenšit"; crash "vizualizace"; tap "Zmenšit" 10-cela; sleep 2; ui 10b; tap "Zobrazit obal" 10b; sleep 1
# na pozadí hraje dál a oznámení má obal i ikonu
adb shell input keyevent 3; sleep 12; plays "na pozadí"; crash "na pozadí"
adb shell cmd statusbar expand-notifications; sleep 3; shot 13-oznameni; adb shell cmd statusbar collapse; sleep 1
# prolínání: přechod na pozadí, při kterém chvíli hrají obě skladby; pak pauza uprostřed přechodu
stav() { adb shell dumpsys media_session | grep -A40 "$PKG" | grep -m1 'state='; }
popis() { adb shell dumpsys media_session | grep -A40 "$PKG" | grep -m1 -i 'description='; }
zaz() { grep -c "$1" shots/zaznam.txt; }
adb shell am start -n $PKG/.MainActivity --es hledat '"deska 4"' --ei tab 1 >/dev/null; sleep 4; ui 21; tap "Umělec 4 · 2014" 21; sleep 3; ui 21; tap "Přehrát" 21; sleep 7
adb shell am start -n $PKG/.MainActivity --ei konec 14 >/dev/null; sleep 1; adb shell input keyevent 3; sleep 11
popis | grep -q "Skladba 2" || fail "Prolínání: řízení nepřešlo na další skladbu" "$(popis)"
sleep 6; grep 'Prolínání' shots/zaznam.txt | tail -4
grep 'Prolínání začalo: 2/4' shots/zaznam.txt >/dev/null || fail "Prolínání nezačalo nebo ztratilo frontu" ""
grep 'předchozí hraje true, další hraje true' shots/zaznam.txt >/dev/null || fail "Prolínání: nehrály obě skladby" ""
[ "$(zaz 'Prolínání skončilo')" -ge 1 ] || fail "Prolínání neskončilo" ""
sleep 6; plays "po prolnutí na pozadí"; crash "prolínání"
adb shell dumpsys activity services $PKG | grep -q 'isForeground=true' || fail "Prolínání: služba ztratila popředí" ""
n=$(zaz 'Prolínání začalo'); adb shell am start -n $PKG/.MainActivity --ei konec 9 >/dev/null
for _ in $(seq 20); do [ "$(zaz 'Prolínání začalo')" -gt "$n" ] && break; sleep 1; done; sleep 1
adb shell input keyevent 127; sleep 2; stav | grep -qE 'PAUSED|state=2' || fail "Prolínání: pauza nezabrala" "$(stav)"
adb shell input keyevent 126; sleep 3; plays "po pauze v prolínání"; popis | grep -q "Skladba 3" || fail "Prolínání: po pauze hraje něco jiného" "$(popis)"
adb shell input keyevent 88; sleep 4; plays "předchozí po prolnutí"; crash "pauza v prolínání"
# společná historie: přes WebDAV i pCloud nahrát svou, stáhnout tu z počítače a složit Best of
M=$(python3 -c "import datetime as d; x=d.date.today().replace(day=1)-d.timedelta(days=1); print('Best of', 'leden únor březen duben květen červen červenec srpen září říjen listopad prosinec'.split()[x.month-1], x.year)")
# soubory počítače se starší verzí jsou ještě ve staré složce v kořenu cloudu, aplikace je má přesunout
mkdir -p /tmp/cloud/AudioForge
python3 - <<'P'
import datetime, json
s = lambda n, k: [f"Umělec {n}", f"Skladba {k}", f"Deska {n}", 60, ""]
json.dump({"v": 1, "device": "Pracovna", "type": "pc", "lists": {"z pocitace": {"name": "Z počítače", "ts": 5, "del": False, "songs": [s(3, 1), s(4, 2), ["Nikdo", "Nemám", "", 9, ""]]}}}, open("/tmp/cloud/AudioForge/playlisty-pocitac1.json", "w"))
json.dump({"v": 1, "device": "Pracovna", "type": "pc", "songs": {"umelec 7|skladba 1": [5, True, *s(7, 1), ""]}}, open("/tmp/cloud/AudioForge/srdce-pocitac1.json", "w"))
P
moje() { ls /tmp/cloud/Databáze/audioforge/$1-*.json 2>/dev/null | grep -v pocitac1 | head -1; }
for t in webdav pcloud; do
  rm -f $(ls /tmp/cloud/Databáze/audioforge/*.json | grep -v pocitac1)
  [ $t = pcloud ] && { mkdir -p /tmp/cloud/AudioForge; mv /tmp/cloud/Databáze/audioforge/*-pocitac1* /tmp/cloud/AudioForge/; }
  adb shell am start -n $PKG/.MainActivity --ei tab 2 --es historie $t >/dev/null; sleep 8
  F=$(moje historie); [ -n "$F" ] || { fail "Historie ($t) se nenahrála" "$(ls /tmp/cloud/Databáze/audioforge)"; continue; }
  echo "HISTORIE $t: $(head -c 400 "$F")"; python3 -c "import json,sys; m=json.load(open(sys.argv[1]))['months']; assert sum(len(x) for x in m.values())>0" "$F" || fail "Historie ($t) je prázdná" ""
  shot "23-playlisty-$t"; has "23-playlisty-$t" "$M"; crash "historie $t"
done
[ -e /tmp/cloud/AudioForge ] && fail "Stará složka v cloudu zůstala" "$(ls -la /tmp/cloud/AudioForge)"
for f in historie playlisty srdce; do ls /tmp/cloud/Databáze/audioforge/$f-pocitac1* >/dev/null || fail "Soubor $f z počítače se nepřesunul" ""; done
F=$(moje hrano); python3 -c "import json,sys; s=json.load(open(sys.argv[1]))['songs']; assert s and all('|' in k and v>1e9 for k,v in s.items()), s" "$F" || fail "Co hrálo se nenahrálo" "$(ls /tmp/cloud/Databáze/audioforge)"
tap "$M" 23-playlisty-pcloud; sleep 3; shot 24-prehled; has 24-prehled "Přehled poslechu"; has 24-prehled "Umělec 5"
# playlist z počítače a pokračování tam, kde počítač skončil
has 23-playlisty-pcloud "Z počítače"
F=$(moje playlisty); python3 -c "import json,sys; l=json.load(open(sys.argv[1]))['lists']; assert len(l['z pocitace']['songs'])==3" "$F" || fail "Playlist z počítače se cestou poškodil" "$(head -c 600 "$F")"
[ -n "$(moje mixy)" ] || fail "Daily Mixy se nenahrály" "$(ls /tmp/cloud/Databáze/audioforge)"
adb shell input keyevent 127; sleep 5
python3 - <<'P'
import json, time
json.dump({"v": 1, "device": "Pracovna", "type": "pc", "ts": int(time.time() * 1000) + 3000, "playing": False, "flow": False, "index": 2, "pos": 21000,
  "songs": [["Nikdo", "Nemám", "", 9, ""], ["Umělec 3", "Skladba 1", "Deska 3", 60, ""], ["Umělec 3", "Skladba 3", "Deska 3", 60, ""], ["Umělec 3", "Skladba 4", "Deska 3", 60, ""]]}, open("/tmp/cloud/Databáze/audioforge/fronta-pocitac1.json", "w"))
P
adb shell am start -n $PKG/.MainActivity --ez fronta true --ez player true >/dev/null; sleep 6; shot 25-pokracovani; echo "POKRACOVANI: $(popis) $(stav)"
has 25-pokracovani "Skladba 3"; has 25-pokracovani "0:21"; stav | grep -qE 'PLAYING|state=3' && fail "Převzatá fronta začala hrát sama" "$(stav)"
adb shell input keyevent 126; sleep 6; plays "pokračování z počítače"; popis | grep -q "Umělec 3" || fail "Pokračuje něco jiného" "$(popis)"
adb shell input keyevent 127; sleep 6; F=$(moje fronta); echo "FRONTA: $(head -c 500 "$F")"
python3 -c "import json,sys; o=json.load(open(sys.argv[1])); assert not o['playing'] and o['pos']>21000 and o['songs'][o['index']][1]=='Skladba 3', o" "$F" || fail "Místo přehrávání se nenahrálo" ""
crash "pokračování z počítače"
# tlačítko: vezme i starší místo a skladbu bez značek najde podle složky a názvu souboru
python3 - <<'P'
import json, time
json.dump({"v": 1, "device": "Pracovna", "type": "pc", "ts": int(time.time() * 1000) - 3600000, "playing": False, "flow": False, "index": 1, "pos": 11000,
  "songs": [["Nikdo", "Nemám", "", 9, "", ""], ["", "bez značky", "", 70, "", "Umělec 6/Deska #6 + ž/2 - soubor 2.mp3"]]}, open("/tmp/cloud/Databáze/audioforge/fronta-pocitac1.json", "w"))
P
go 0 "" 3; ui 26; tap "Pokračovat z počítače" 26; sleep 7; shot 26-tlacitko; popis | grep -q "Umělec 6" || fail "Tlačítko Pokračovat pustilo něco jiného" "$(popis)"
plays "tlačítko Pokračovat"; crash "tlačítko Pokračovat"; echo "TLACITKO: $(popis) $(stav)"
# srdíčko a přidání hrající skladby do playlistu
adb shell am start -n $PKG/.MainActivity --ez player true >/dev/null; sleep 3; ui 27; tap "Přidat k oblíbeným" 27; sleep 11; shot 27-srdicko; has 27-srdicko "Odebrat z oblíbených"; crash "srdíčko"
F=$(moje srdce); echo "SRDCE: $(head -c 700 "$F")"
python3 -c "import json,sys; s=json.load(open(sys.argv[1]))['songs']; assert {(x[2],x[3]) for x in s.values() if x[1]}=={('Umělec 6','Skladba 2'),('Umělec 7','Skladba 1')}, s" "$F" || fail "Srdíčka se nesloučila" ""
tap "Přidat do playlistu" 27-srdicko; sleep 3; shot 27-pridat; has 27-pridat "Z počítače"; adb shell input keyevent 4; sleep 1; adb shell input keyevent 4; sleep 1
go 2 "" 3; shot 27-playlisty; has 27-playlisty "Oblíbené"; tap "Oblíbené" 27-playlisty; sleep 3; shot 27-oblibene; has 27-oblibene "Umělec 7"; has 27-oblibene "Umělec 6"; crash "oblíbené"
# společné nastavení: vzhled Domů a oblíbené rádio z počítače se ukáže samo, vlastní změna se pošle zpět
python3 - <<'P'
import json, time
t = int(time.time() * 1000) + 60000
json.dump({"v": 1, "device": "Pracovna", "type": "pc", "ts": t, "backup": {"theme": "light"}, "shared": {"view": [t, "list"], "tags": [t, 0],
  "home": [t, [{"id": i, "on": x} for i, x in (("daily", True), ("saved", True), ("best", False), ("recent", True), ("added", False), ("random", False))]],
  "radio:http://10.0.2.2:1/x": [t, {"name": "Rádio z počítače", "url": "http://10.0.2.2:1/x", "bitrate": 128}]}}, open("/tmp/cloud/Databáze/audioforge/nastaveni-pocitac1.json", "w"))
P
go 0 "--ez sync true" 9; shot 28-domu; has 28-domu "Moje playlisty"; crash "nastavení z počítače"
text 28-domu | grep -q "Nově přidaná alba" && fail "Řada vypnutá v počítači je na Domů pořád" ""
F=$(moje nastaveni); echo "NASTAVENI: $(head -c 1500 "$F")"
python3 -c "import json,sys; o=json.load(open(sys.argv[1])); s=o['shared']; h=[x['id'] for x in s['home'][1]]; assert s['view'][1]=='list' and h[:2]==['daily','saved'] and s['radio:http://10.0.2.2:1/x'][1]['name']=='Rádio z počítače' and o['backup']['roots'] and o['backup'].get('theme')!='light', o; assert not any(x in open(sys.argv[1]).read() for x in ('tajne','token')), 'heslo'" "$F" || fail "Společné nastavení se nesloučilo" "$(head -c 800 "$F")"
# rádio odebrané v počítači zmizí i tady
python3 - <<'P'
import json
f = "/tmp/cloud/Databáze/audioforge/nastaveni-pocitac1.json"; o = json.load(open(f)); x = o["shared"]["radio:http://10.0.2.2:1/x"]; x[0] += 5; x[1] = None; json.dump(o, open(f, "w"))
P
adb shell am start -n $PKG/.MainActivity --es velikost small --ez sync true >/dev/null; sleep 16
python3 -c "import json,sys; s=json.load(open(sys.argv[1]))['shared']; assert s['view'][1]=='small' and s['radio:http://10.0.2.2:1/x'][1] is None, s" "$(moje nastaveni)" || fail "Vlastní změna nastavení se nenahrála" ""
adb shell am start -n $PKG/.MainActivity --es velikost grid >/dev/null; sleep 9
# widget: spuštění bez otevření aplikace, i když vůbec neběží; pak auto
front() { adb shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -q "$PKG" && fail "$1 otevřel aplikaci" ""; true; }
hraj() { adb shell am start-foreground-service -n $PKG/.PlaybackService -a cz.marek.audioforge.HRAJ --es co "$1" >/dev/null; }
adb shell am start -n $PKG/.MainActivity --ez widget true --es auto AA:BB >/dev/null; sleep 6; shot 20-widget; has 20-widget "Daily Mix"; has 20-widget "Proud"; crash "vzhled widgetu"
adb shell input keyevent 4; sleep 1; adb shell input keyevent 3; sleep 1; adb shell am force-stop $PKG; sleep 2
hraj flow; sleep 12; plays "widget Proud"; crash "widget Proud"
hraj mix; sleep 12; plays "widget Daily Mix"; crash "widget Daily Mix"; front "Widget"
# konec fronty: po Daily Mixu další, po albu podobná hudba
adb shell am start -n $PKG/.MainActivity --ez posledni true >/dev/null; sleep 7; grep 'Pokračuje:' shots/zaznam.txt | tail -1
grep 'Pokračuje: Daily Mix 2, skladeb [0-9]*, další true' shots/zaznam.txt >/dev/null || fail "Po Daily Mixu 1 nenavázal Daily Mix 2" ""
A=$(popis); adb shell input keyevent 87; sleep 5; plays "další Daily Mix"; [ "$A" != "$(popis)" ] || fail "Po konci mixu se nic nezměnilo" "$A"
adb shell am start -n $PKG/.MainActivity --es hledat '"deska 9"' --ei tab 1 >/dev/null; sleep 4; ui 28; tap "Umělec 9 · 2019" 28; sleep 3; ui 28; tap "Přehrát" 28; sleep 5
adb shell am start -n $PKG/.MainActivity --ez posledni true >/dev/null; sleep 7; grep 'Pokračuje:' shots/zaznam.txt | tail -1
grep 'Pokračuje: podobná hudba, skladeb [0-9]*, další true' shots/zaznam.txt >/dev/null || fail "Po albu nenavázala podobná hudba" ""; crash "konec fronty"; adb shell input keyevent 3; sleep 1
hraj radio; sleep 12; plays "widget rádio"; crash "widget rádio"
adb shell am force-stop $PKG; sleep 2; adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 7; adb shell input keyevent 3; sleep 2
adb shell am broadcast -n $PKG/.CarReceiver -a cz.marek.audioforge.ZKOUSKA --es adresa CC:DD >/dev/null; sleep 6
adb shell dumpsys media_session | grep -A30 "$PKG" | grep -m1 'state=' | grep -qE 'PLAYING|state=3' && fail "Hodinky spustily hudbu" ""
# skutečné zprávy od Bluetooth mají výjimku pro spuštění na pozadí, tady ji zastoupí dočasné povolení
adb shell cmd deviceidle tempwhitelist -d 30000 $PKG >/dev/null
adb shell am broadcast -n $PKG/.CarReceiver -a cz.marek.audioforge.ZKOUSKA --es adresa AA:BB | tail -1; sleep 12; plays "auto"; crash "auto"; front "Auto"
# stažení a poslech, když server neběží
go 1 "--es hledat 'deska 5'" 4; ui 14; tap "Umělec 5 · 2015" 14; sleep 3; ui 14; tap "Stáhnout do telefonu" 14; sleep 15
# kdy stahování na pozadí začne, rozhoduje systém; v zatíženém emulátoru to bývá i přes půl minuty
for _ in $(seq 20); do ui 14; text 14 | grep -q "Stažené" && break; sleep 5; done; shot 14-stazene; has 14-stazene "Stažené"
pkill -f wsgidav; sleep 1; adb shell am force-stop $PKG; go 1 "--es hledat 'deska 5'" 9; ui 14b; tap "Umělec 5 · 2015" 14b; sleep 3; ui 14b; tap "Přehrát" 14b; sleep 6; plays "offline"; crash "offline"
adb shell dumpsys media_session | grep -A40 "$PKG" | grep -m1 -i "description=" | grep -q "Umělec 5" || fail "Offline hraje něco jiného" ""
# a skladba, která stažená není: srozumitelná chyba, ne pád
go 1 "--es hledat 'deska 7'" 4; ui 14c; tap "Umělec 7 · 2017" 14c; sleep 3; ui 14c; tap "Přehrát" 14c; sleep 5; shot 15-bez-serveru; crash "bez serveru"
# rádia ze skutečného internetu
go 4 "" 9; shot 16-radia; crash "rádia"; has 16-radia "Česko"
X=$(python3 - <<'Q'
import re, xml.etree.ElementTree as E
n=[x for x in E.parse('shots/16-radia.xml').getroot().iter('node') if 'kb/s' in (x.get('text') or '')]
m=re.findall(r'\d+', n[0].get('bounds')) if n else []
print((int(m[0])+int(m[2]))//2, (int(m[1])+int(m[3]))//2) if m else print('')
Q
)
[ -n "$X" ] && adb shell input tap $X || fail "Rádia: žádná stanice" ""; sleep 14; plays "rádio"; adb shell am start -n $PKG/.MainActivity --ez player true >/dev/null; sleep 3; shot 17-radio
go 0 "" 2; ui 18; tap "Nastavení" 18; sleep 3; shot 18-nastaveni; crash "nastavení"; has 18-nastaveni "Hlavně cloud"
adb shell input swipe 160 500 160 330 400; sleep 2; shot 18-prolinani; has 18-prolinani "Prolínání skladeb"
adb shell input swipe 160 500 160 100 400; sleep 1; adb shell input swipe 160 500 160 100 400; sleep 2; shot 18-auto; has 18-auto "Synchronizace s počítačem"; has 18-auto "Pracovna"
# po zavření si pamatuje frontu a knihovnu
adb shell am force-stop $PKG; adb shell am start -W -n $PKG/.MainActivity; sleep 8; crash "nové spuštění"; shot 19-znovu; has 19-znovu "Daily Mix"
# čistá instalace: po připojení stejného cloudu se samo vrátí nastavení, složky knihovny, playlisty i oblíbené
nohup wsgidav --config /tmp/dav.yaml > /tmp/dav2.log 2>&1 &
sleep 3
F=$(moje nastaveni); python3 - "$F" <<'P'
import json, sys
o = json.load(open(sys.argv[1])); o["ts"] += 1; o["backup"].update(theme="light", roots=[["dav:10.0.2.2/dav", "/Hudba"]]); json.dump(o, open(sys.argv[1], "w"))
P
adb shell pm clear $PKG >/dev/null; sleep 2; adb shell am start -W -n $PKG/.MainActivity; sleep 9; ui 29
go 3 "--es dav 'http://10.0.2.2:8088/dav|marek|tajne heslo|'" 45; crash "obnova"; go 0 "" 4; shot 29-obnova; crash "obnova"
has 29-obnova "Moje playlisty"; has 29-obnova "Oblíbené"; has 29-obnova "Z počítače"; text 29-obnova | grep -q "Nově přidaná alba" && fail "Obnova: Domů nemá uložené řady" ""
N=$(ls -t /tmp/cloud/Databáze/audioforge/nastaveni-*.json | head -1); [ "$N" != "$F" ] && python3 -c "import json,sys; b=json.load(open(sys.argv[1]))['backup']; assert b['theme']=='light' and b['roots']==[['dav:10.0.2.2/dav','/Hudba']], b" "$N" || fail "Obnova: záloha se nepřevzala" "$(head -c 800 "$N")"
exit $FAILED
