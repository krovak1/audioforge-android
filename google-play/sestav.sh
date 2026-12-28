#!/usr/bin/env bash
set -euo pipefail
cd .
chmod +x gradlew; ./gradlew --no-daemon bundleRelease
cp app/build/outputs/bundle/release/app-release.aab "$GITHUB_WORKSPACE/vystup-play/app.aab"
