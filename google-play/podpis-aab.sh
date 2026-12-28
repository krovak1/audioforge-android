#!/usr/bin/env bash
# Podepíše vystup-play/app.aab vlastním klíčem, zkontroluje požadavky Google Play a připraví APK pro zkoušku v emulátoru.
set -euo pipefail; export LC_ALL=C.UTF-8
A=vystup-play/app.aab; D="$RUNNER_TEMP/k"; test -s "$A"
unzip -Z1 "$A" | grep -E '^META-INF/([^/]+\.(SF|RSA|DSA|EC)|MANIFEST\.MF)$' | xargs -r -d '\n' zip -q -d "$A" || true
jarsigner -keystore "$D/klic" -storepass:file "$D/heslo" -digestalg SHA-256 "$A" "$(cat "$D/alias")" > /dev/null
A1=$(keytool -printcert -jarfile "$A" | grep -m1 'SHA256:' | sed 's/.*SHA256: *//'); A2=$(keytool -list -v -keystore "$D/klic" -storepass:file "$D/heslo" | grep -m1 'SHA256:' | sed 's/.*SHA256: *//')
[ "$A1" = "$A2" ] || { echo "::error::Podpis balíčku nesedí."; exit 1; }; echo "PODPIS OK $A1"
curl -fsSL -o "$RUNNER_TEMP/bt.jar" https://github.com/google/bundletool/releases/download/1.18.1/bundletool-all-1.18.1.jar
bt() { java -jar "$RUNNER_TEMP/bt.jar" "$@"; }
x() { bt dump manifest --bundle="$A" --xpath="$1"; }
B=$(x /manifest/@package); T=$(x /manifest/uses-sdk/@android:targetSdkVersion); echo "BALICEK $B  VERZE $(x /manifest/@android:versionName) ($(x /manifest/@android:versionCode))  TARGET $T  VELIKOST $(du -m "$A" | cut -f1) MB"
[ "$B" = "$BALICEK" ] || { echo "::error::Jiný název balíčku: $B"; exit 1; }
[ "$T" -ge 36 ] || { echo "::error::Google Play chce Android 16 (API 36), balíček má $T"; exit 1; }
echo "POVOLENI $(bt dump manifest --bundle="$A" | grep -oE '<uses-permission[^>]*android:name="[^"]+' | sed 's/.*"//' | sort -u | tr '\n' ' ')"
W=$(mktemp -d); unzip -q "$A" '*.so' -d "$W" 2>/dev/null || true; Z=0
while IFS= read -r s; do
  for a in $(readelf -lW "$s" | awk '$1=="LOAD"{print $NF}'); do [ $((a)) -ge 16384 ] || { echo "::error::Knihovna není připravená na 16KB stránky: ${s#"$W"/} ($a)"; Z=1; break; }; done
done < <(find "$W" -path '*arm64-v8a*' -name '*.so' -o -path '*x86_64*' -name '*.so')
[ $Z = 0 ] && echo "16KB OK ($(find "$W" -name '*.so' | wc -l) knihoven)"
bt build-apks --bundle="$A" --output="$RUNNER_TEMP/u.apks" --mode=universal --ks="$D/klic" --ks-pass="file:$D/heslo" --ks-key-alias="$(cat "$D/alias")"
unzip -q -o "$RUNNER_TEMP/u.apks" universal.apk -d vystup-play; ls -la vystup-play
if [ $Z = 1 ] && [ "$CO" = vydej ]; then exit 1; fi
