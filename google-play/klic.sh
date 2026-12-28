#!/usr/bin/env bash
# Připraví podpisový klíč z tajných proměnných (K, P) do $RUNNER_TEMP/k: soubor klic, heslo a alias. Klíč ani heslo nevypisuje.
set -euo pipefail; umask 077; export LC_ALL=C.UTF-8
D="$RUNNER_TEMP/k"; rm -rf "$D"; mkdir -p "$D"
k=$(printf %s "${K:-}" | tr -d '[:space:]"'); p=$(printf %s "${P:-}" | tr -d '\r\n"')
if [ -z "$k" ]; then
  [ "${ZKUSEBNI:-}" = ano ] || { echo "::error::Na GitHubu není uložený podpisový klíč. Nahraje ho vse.sh."; exit 1; }
  echo "::warning::Klíč na GitHubu zatím není, sestavení se podepíše jen zkušebním."
  printf %s zkouska > "$D/heslo"
  keytool -genkeypair -keystore "$D/klic" -storetype PKCS12 -storepass zkouska -alias zkouska -keyalg RSA -dname CN=Zkouska 2>/dev/null
  echo zkouska > "$D/alias"; echo "VLASTNI_KLIC=ne" >> "$GITHUB_ENV"; exit 0
fi
if [ -n "$p" ] && [ ${#k} -lt ${#p} ]; then t=$k; k=$p; p=$t; fi
if [ -z "$p" ] && [[ "$k" == *:* ]]; then p=${k%%:*}; k=${k#*:}; fi          # heslo:klíč v jedné hodnotě
printf %s "$k" | base64 -d > "$D/blob"
if tar xzf "$D/blob" -C "$D" 2>/dev/null; then                                 # archiv s klíčem i heslem
  mv "$(ls "$D"/*.jks | head -1)" "$D/klic"; p=$(tr -d '\r\n' < "$D/pass.txt"); rm -f "$D/pass.txt" "$D/blob"
else mv "$D/blob" "$D/klic"; fi
echo "::add-mask::$p"; printf %s "$p" > "$D/heslo"
keytool -list -keystore "$D/klic" -storepass:file "$D/heslo" 2>/dev/null | grep -m1 PrivateKeyEntry | cut -d, -f1 > "$D/alias"
[ -s "$D/alias" ] || { echo "::error::Klíč a heslo k sobě nepatří."; exit 1; }
echo "VLASTNI_KLIC=ano" >> "$GITHUB_ENV"
O=$(keytool -list -v -keystore "$D/klic" -storepass:file "$D/heslo" 2>/dev/null | grep -m1 'SHA256:' | sed 's/.*SHA256: *//')
echo "OTISK $BALICEK $O"
{ echo '### Registrace v Play Console'; echo '```'; echo "$BALICEK"; echo "$O"; echo '```'; } >> "$GITHUB_STEP_SUMMARY"
