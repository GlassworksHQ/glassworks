#!/usr/bin/env bash
# Builds the XL's two resource overlays (hotspot-name/, boot-strings/) into <out>/hotspot-name.apk and
# <out>/boot-strings.apk, for both fresh Kiln installs (published as blobs/xl-overlays/v* and pinned by
# SHA-256 in kiln/assets.lock.json; staged into the Magisk module on first boot and active from the next
# restart) and signed OTA frame bundles (rebuilt from source by frame-bundle.sh in release.yml). Off-device
# only: needs the Android SDK's build-tools (aapt2, zipalign, apksigner), a platform android.jar and
# keytool. Signed with a key made for this one build and thrown away: Android checks a preinstalled overlay's
# signature only for being intact, and Kiln's assets.lock.json / the frame bundle's hybrid signature are what
# the panel trusts. Writes only <out>.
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
for name in hotspot-name boot-strings; do
  d="$W/$name"; mkdir -p "$d"
  "$BT/aapt2" compile --dir "$HERE/$name/res" -o "$d/res.zip"
  # Android 11 (API 30) is what the XL runs.
  "$BT/aapt2" link -o "$d/unsigned.apk" -I "$JAR" --manifest "$HERE/$name/AndroidManifest.xml" \
    --min-sdk-version 30 --target-sdk-version 30 --version-code 1 --version-name 1 "$d/res.zip"
  "$BT/zipalign" -p -f 4 "$d/unsigned.apk" "$d/aligned.apk"
  "$BT/apksigner" sign --ks "$W/k.p12" --ks-pass pass:throwaway --ks-key-alias k --min-sdk-version 30 \
    --out "$OUT/$name.apk" "$d/aligned.apk"
  "$BT/apksigner" verify "$OUT/$name.apk"
  echo "$OUT/$name.apk $(wc -c < "$OUT/$name.apk") bytes"
done
