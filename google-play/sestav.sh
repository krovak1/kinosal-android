#!/usr/bin/env bash
set -euo pipefail
# balíček pro Play si dělí procesory sám
python3 - <<'P'
import re;f='app/build.gradle.kts';s=open(f).read();n=s.replace('isEnable = true','isEnable = false',1).replace('isUniversalApk = true','isUniversalApk = false',1);assert n!=s
s2=n.replace('    defaultConfig {','    defaultConfig {\n        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }',1);open(f,'w').write(s2)
P
cd .
chmod +x gradlew; ./gradlew --no-daemon bundleRelease
cp app/build/outputs/bundle/release/app-release.aab "$GITHUB_WORKSPACE/vystup-play/app.aab"
