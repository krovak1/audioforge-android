#!/usr/bin/env bash
# Klíč opustí GitHub jen zašifrovaný: pro Google jeho klíčem (co=klic), pro zálohu klíčem z vašeho počítače (co=zaloha).
set -euo pipefail; umask 077; D="$RUNNER_TEMP/k"; mkdir -p ven
if [ "$CO" = klic ]; then
  printf '%s\n' "$HODNOTA" > "$RUNNER_TEMP/google.pem"; openssl pkey -pubin -in "$RUNNER_TEMP/google.pem" -noout
  curl -fsSL -o "$RUNNER_TEMP/pepk.jar" https://www.gstatic.com/play-apps-publisher-rapid/signing-tool/prod/pepk.jar
  java -jar "$RUNNER_TEMP/pepk.jar" --keystore="$D/klic" --alias="$(cat "$D/alias")" --output="ven/klic-pro-google-play.zip" --include-cert \
    --rsa-aes-encryption --encryption-key-path="$RUNNER_TEMP/google.pem" --keystore-pass="$(cat "$D/heslo")" --key-pass="$(cat "$D/heslo")"
else
  printf '%s' "$HODNOTA" | base64 -d > "$RUNNER_TEMP/pro.pem"
  tar -C "$D" -cf - klic heslo alias | openssl cms -encrypt -binary -aes-256-cbc -outform DER -out ven/zaloha.cms "$RUNNER_TEMP/pro.pem"
fi
ls -la ven
