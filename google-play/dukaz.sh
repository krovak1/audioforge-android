#!/usr/bin/env bash
# Malé podepsané APK s textem od Googlu. Slouží jen k prokázání klíče, nikam se nevydává.
set -euo pipefail; [ -n "${HODNOTA:-}" ] || { echo "::error::Chybí text z Play Console."; exit 1; }
BT=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1); JAR=$(ls "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -1)
W=$(mktemp -d); mkdir -p "$W/assets" ven; printf '%s' "$HODNOTA" > "$W/assets/adi-registration.properties"
cat > "$W/AndroidManifest.xml" <<X
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$BALICEK" android:versionCode="1" android:versionName="1.0">
<uses-sdk android:minSdkVersion="24" android:targetSdkVersion="35"/><application android:label="Dukaz klice" android:hasCode="false"/></manifest>
X
"$BT/aapt2" link -o "$W/a.apk" --manifest "$W/AndroidManifest.xml" -I "$JAR" -A "$W/assets"
"$BT/zipalign" -f 4 "$W/a.apk" "$W/b.apk"
"$BT/apksigner" sign --ks "$RUNNER_TEMP/k/klic" --ks-pass "file:$RUNNER_TEMP/k/heslo" --ks-key-alias "$(cat "$RUNNER_TEMP/k/alias")" --out "ven/dukaz-$BALICEK.apk" "$W/b.apk"
rm -f ven/*.idsig; "$BT/apksigner" verify --print-certs "ven/dukaz-$BALICEK.apk" | grep SHA-256
unzip -p "ven/dukaz-$BALICEK.apk" assets/adi-registration.properties | cmp - <(printf '%s' "$HODNOTA") && echo "DUKAZ OK"
