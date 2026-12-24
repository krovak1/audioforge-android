#!/usr/bin/env bash
# Zkušební hudba: část do telefonu, část na WebDAV server, který běží vedle emulátoru.
set -e
mkdir -p /tmp/telefon /tmp/cloud/Hudba
barvy=(teal orange purple crimson navy olive)
tvorit() { # složka interpret album rok žánr barva počet délka
  mkdir -p "$1"
  ffmpeg -v error -y -f lavfi -i "color=$6:s=500x500,drawbox=x=120:y=120:w=260:h=260:color=white@0.35:t=fill" -frames:v 1 "$1/cover.jpg"
  for n in $(seq "$7"); do
    ffmpeg -v error -y -f lavfi -i "sine=$((180 + n * 40)):duration=$8" -f lavfi -i "sine=$((900 + n * 90)):duration=$8" -i "$1/cover.jpg" -filter_complex "[0][1]amix" -map 2:v \
      -c:v mjpeg -disposition:v attached_pic -b:a 96k -id3v2_version 3 -metadata title="Skladba $n" -metadata artist="$2" -metadata album="$3" -metadata date="$4" -metadata genre="$5" \
      -metadata track="$n" "$1/$n - soubor $n.mp3"
  done
}
for i in 1 2 3; do tvorit "/tmp/telefon/Telefon $i" "Kapela $i" "Album z telefonu $i" "199$i" "Rock" "${barvy[$i]}" 4 100; done
g=(House House House House House Rock Rock Rock Rock Rock Trance Trance)
for i in $(seq 0 11); do tvorit "/tmp/cloud/Hudba/Umělec $i/Deska #$i + ž" "Umělec $i" "Deska $i" "20$((10 + i))" "${g[$i]}" "${barvy[$((i % 6))]}" 4 70; done
ffmpeg -v error -y -f lavfi -i sine=500:duration=65 -metadata title="Bezztrátová" -metadata artist="Umělec 1" -metadata album="Deska 1" "/tmp/cloud/Hudba/Umělec 1/Deska #1 + ž/9 flac.flac"
mkdir -p "/tmp/cloud/Hudba/Bez značek"
for n in 1 2 10; do ffmpeg -v error -y -f lavfi -i "sine=$((300 + n * 20)):duration=65" -map_metadata -1 -id3v2_version 0 -b:a 96k "/tmp/cloud/Hudba/Bez značek/$n nahrávka.mp3"; done
printf '[00:00.00]První řádek\n[00:03.00]Druhý řádek\n[00:06.00]Třetí řádek\n[01:05.00]Konec\n' > "/tmp/cloud/Hudba/Umělec 3/Deska #3 + ž/1 - soubor 1.lrc"
cat > /tmp/dav.yaml <<Y
host: 0.0.0.0
port: 8088
provider_mapping: { "/dav": "/tmp/cloud" }
http_authenticator: { accept_basic: true, accept_digest: false, default_to_digest: false }
simple_dc: { user_mapping: { "*": { "marek": { password: "tajne heslo" } } } }
verbose: 3
Y
nohup wsgidav --config /tmp/dav.yaml > /tmp/dav.log 2>&1 &
sleep 4
curl -s -o /dev/null -w 'WebDAV %{http_code}\n' -u 'marek:tajne heslo' -X PROPFIND -H 'Depth: 1' http://127.0.0.1:8088/dav/Hudba/
nohup python3 scripts/ci_pcloud.py > /tmp/pcloud.log 2>&1 &
# historie poslechu, jako by ji minulý měsíc uložil počítač
mkdir -p /tmp/cloud/AudioForge; python3 - <<'P'
import datetime, json
d = datetime.date.today().replace(day=1) - datetime.timedelta(days=1)
l = [[f"Umělec {a}", f"Skladba {n}", f"Deska {a}", 20 - n - (a - 5) * 5, 900] for a in (5, 6) for n in (1, 2, 3, 4)]
open(f"/tmp/cloud/AudioForge/historie-pocitac1-{d.year}.json", "w").write(json.dumps({"v": 1, "device": "PC", "months": {f"{d:%Y-%m}": l}}))
P
