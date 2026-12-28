set -euo pipefail
B="$ANDROID_HOME/build-tools/35.0.0"
apk=vystup-play/universal.apk
"$B/apksigner" verify --verbose --print-certs "$apk" > "$RUNNER_TEMP/newcert"
cat "$RUNNER_TEMP/newcert"
cert() { awk '/certificate SHA-256 digest:/ {print $NF}' "$1" | sort -u; }
new=$(cert "$RUNNER_TEMP/newcert")
[[ "$new" =~ ^[a-fA-F0-9]{64}$ ]]
! grep -i 'CN=Android Debug' "$RUNNER_TEMP/newcert" || exit 1
[[ "$new" = "$(cert "$RUNNER_TEMP/cert")" ]] || { echo "::error::Jiný certifikát než u předchozího APK"; exit 1; }
"$B/aapt" dump badging "$apk" > "$RUNNER_TEMP/newinfo"
V=$(jq -er .version google-play/ukol.json)
grep -F "package: name='$BALICEK' versionCode='$(cat "$RUNNER_TEMP/code")' versionName='$V'" "$RUNNER_TEMP/newinfo"
echo "Ověřený certifikát SHA-256 $new" >> "$GITHUB_STEP_SUMMARY"
