#!/usr/bin/env bash
# Builds the NSPanel Pro 120's hotspot-name overlay (hotspot-name/) into <out>/hotspot-name.apk, for fresh Kiln installs
# (staged as ns-rro-hotspot-name; the boot image carries it and the frame agent puts it in its Magisk module, active
# from the next restart) and signed frame bundles (frame-bundle.sh). Off-device only: needs the Android SDK's
# build-tools (aapt2, zipalign, apksigner), a platform android.jar and keytool. Signed with a key made for this one
# build and thrown away: Android checks a preinstalled overlay's signature only for being intact, and Kiln's staged
# hash / the frame bundle's hybrid signature are what the panel trusts. Writes only <out>.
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
"$BT/aapt2" compile --dir "$HERE/hotspot-name/res" -o "$W/res.zip"
# Android 8.1 (API 27) is what the 120 runs.
"$BT/aapt2" link -o "$W/unsigned.apk" -I "$JAR" --manifest "$HERE/hotspot-name/AndroidManifest.xml" \
  --min-sdk-version 27 --target-sdk-version 27 --version-code 1 --version-name 1 "$W/res.zip"
"$BT/zipalign" -p -f 4 "$W/unsigned.apk" "$W/aligned.apk"
"$BT/apksigner" sign --ks "$W/k.p12" --ks-pass pass:throwaway --ks-key-alias k --min-sdk-version 27 \
  --out "$OUT/hotspot-name.apk" "$W/aligned.apk"
"$BT/apksigner" verify "$OUT/hotspot-name.apk"
echo "$OUT/hotspot-name.apk $(wc -c < "$OUT/hotspot-name.apk") bytes"
