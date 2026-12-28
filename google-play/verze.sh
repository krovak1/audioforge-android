#!/usr/bin/env bash
set -euo pipefail
V=$(jq -er .version google-play/ukol.json)
[[ "$V" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]
B=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
mkdir -p "$RUNNER_TEMP/old"
gh release download "$OLD_TAG" -p "$OLD_FILE" -D "$RUNNER_TEMP/old"
old="$RUNNER_TEMP/old/$OLD_FILE"
"$B/apksigner" verify --print-certs "$old" > "$RUNNER_TEMP/cert"
grep -E 'Signer #1 certificate SHA-256 digest:' "$RUNNER_TEMP/cert"
"$B/aapt" dump badging "$old" > "$RUNNER_TEMP/oldinfo"
grep -F "package: name='$BALICEK' " "$RUNNER_TEMP/oldinfo"
prev=$(sed -n "s/^package: .*versionCode='\([0-9]*\)'.*/\1/p" "$RUNNER_TEMP/oldinfo")
[[ "$prev" =~ ^[0-9]+$ ]]
code=$((prev+1))
if [[ "$BALICEK" = cz.krovak.mazlicek ]]; then code=$(( ($(date +%s)-1767225600)/60 )); ((code>prev)); fi
echo "$code" > "$RUNNER_TEMP/code"
mkdir -p "${GRADLE_USER_HOME:-$HOME/.gradle}/init.d"
cat > "${GRADLE_USER_HOME:-$HOME/.gradle}/init.d/android-release.gradle" <<EOF
beforeProject { p ->
    p.pluginManager.withPlugin('com.android.application') {
        p.androidComponents.finalizeDsl { dsl ->
            dsl.defaultConfig.versionName = '$V'
            dsl.defaultConfig.versionCode = $code
        }
    }
}
EOF
