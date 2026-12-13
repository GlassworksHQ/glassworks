#!/usr/bin/env bash
# Builds the lululemon Studio Mirror 1.1's Android 10 framework-res RRO (hotspot-name/) into
# <out>/hotspot-name.apk, overriding both the boot screen strings and the local-only setup hotspot SSID.
# Off-device only: needs Android SDK build-tools (aapt2, zipalign, apksigner), a platform android.jar, and
# keytool. Signed with a fresh throwaway RSA key per build: Android checks a preinstalled /product overlay's
# signature only for internal integrity, while Kiln's assets.lock.json or the signed frame bundle is the
# trust anchor. Writes only <out>.
# Usage: build.sh <out-dir>
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
OUT=${1:?usage: build.sh <out-dir>}
SDK=${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}
if ! ls -d "$SDK"/build-tools/* >/dev/null 2>&1 && command -v sdkmanager >/dev/null; then
  sdkmanager --install "build-tools;36.0.0" >/dev/null
fi
BT="$(ls -d "$SDK"/build-tools/* | sort -V | tail -n 1)"
JAR="$(ls -d "$SDK"/platforms/android-* | sort -V | tail -n 1)/android.jar"
[ -f "$JAR" ] || { echo "no android.jar under $SDK/platforms" >&2; exit 1; }
W="$(mktemp -d)"; trap 'rm -rf "$W"' EXIT
mkdir -p "$OUT"
keytool -genkeypair -keystore "$W/k.p12" -storetype PKCS12 -storepass throwaway -keypass throwaway -alias k \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Glassworks overlays" >/dev/null 2>&1
d="$W/hotspot-name"; mkdir -p "$d"
"$BT/aapt2" compile --dir "$HERE/hotspot-name/res" -o "$d/res.zip"
# Android 10 (API 29) is what the Mirror 1.1 runs.
"$BT/aapt2" link -o "$d/unsigned.apk" -I "$JAR" --manifest "$HERE/hotspot-name/AndroidManifest.xml" \
  --min-sdk-version 29 --target-sdk-version 29 --version-code 1 --version-name 1 "$d/res.zip"
"$BT/zipalign" -p -f 4 "$d/unsigned.apk" "$d/aligned.apk"
"$BT/apksigner" sign --ks "$W/k.p12" --ks-pass pass:throwaway --ks-key-alias k --min-sdk-version 29 \
  --out "$OUT/hotspot-name.apk" "$d/aligned.apk"
"$BT/apksigner" verify "$OUT/hotspot-name.apk"
echo "$OUT/hotspot-name.apk $(wc -c < "$OUT/hotspot-name.apk") bytes"
