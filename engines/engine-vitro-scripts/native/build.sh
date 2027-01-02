#!/usr/bin/env bash
# libscripts.so: quickjs-ng with a thin layer of ours, for Android or for this computer (the unit tests).
#
#   native/build.sh android OUT armeabi-v7a arm64-v8a ...   OUT/<abi>/libscripts.so, with the NDK in ANDROID_NDK_HOME
#   native/build.sh host OUT                                OUT/libscripts.so, with cc and the JDK in JAVA_HOME
#   native/build.sh check OUT                               OUT/check, native/test/check.c under the address and undefined
#                                                           behavior sanitizers
#   native/build.sh check32 OUT                             OUT/check32, the same as a 32-bit program, as most panels run
#                                                           it, with the NDK: runs on any x86 Linux, without sanitizers
#
# Gradle runs it (../build.gradle.kts). The engine's source is downloaded once into CACHE and checked against the hash
# below before it's unpacked; nothing of it is in the repo. Two Android builds give the same bytes.
# quickjs-ng: MIT (THIRD-PARTY-NOTICES.md). To update it: change VERSION and SHA256, read every advisory since at
# https://github.com/quickjs-ng/quickjs/security/advisories, and run the module's tests.
set -euo pipefail
VERSION=0.19.0
SHA256=99e20b45dc75293abad3a795957de1a5302e16bdbc707c93550aaf20c9891baf
API=26 # Android 6 and 7 keep the web view

HERE=$(cd "$(dirname "$0")" && pwd)
WHAT=${1:?android, host or check}; OUT=${2:?where to}; shift 2
CACHE=${CACHE:-$HOME/.cache/glassworks-scripts}
mkdir -p "$CACHE" "$OUT"
sha() { if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1; }

TGZ=$CACHE/quickjs-$VERSION.tar.gz
if [ ! -f "$TGZ" ] || [ "$(sha "$TGZ")" != "$SHA256" ]; then
  part=$(mktemp "$CACHE/part.XXXXXX")
  curl -fsSL --retry 3 -o "$part" "https://github.com/quickjs-ng/quickjs/archive/refs/tags/v$VERSION.tar.gz"
  [ "$(sha "$part")" = "$SHA256" ] || { rm -f "$part"; echo "quickjs-ng $VERSION isn't the archive we pinned" >&2; exit 1; }
  mv "$part" "$TGZ"
fi
# From the checked archive every time: a tree that was changed is never built.
SRC=$(mktemp -d); trap 'rm -rf "$SRC"' EXIT
tar -xzf "$TGZ" -C "$SRC" --strip-components=1

FILES=("$SRC/quickjs.c" "$SRC/libregexp.c" "$SRC/libunicode.c" "$SRC/dtoa.c" "$HERE/src/engine.c")
FLAGS=(-std=gnu11 -fwrapv -D_GNU_SOURCE -DQUICKJS_NG_BUILD -DNDEBUG -I"$SRC" -I"$HERE/src" -ffile-prefix-map="$SRC=quickjs" -ffile-prefix-map="$HERE=scripts")

case $WHAT in
  android)
    NDK=${ANDROID_NDK_HOME:?the NDK, r27c (27.2.12479018)}
    BIN=$(ls -d "$NDK"/toolchains/llvm/prebuilt/*/bin | head -n 1)
    jobs=()
    for abi in "$@"; do
      case $abi in
        armeabi-v7a) target=armv7a-linux-androideabi clash= ;; # the NDK's compiler has no stack clash protection for 32-bit ARM
        arm64-v8a) target=aarch64-linux-android clash=-fstack-clash-protection ;;
        x86_64) target=x86_64-linux-android clash=-fstack-clash-protection ;;
        *) echo "unknown ABI $abi" >&2; exit 1 ;;
      esac
      mkdir -p "$OUT/$abi"
      # Everything a memory bug would have to get past, as the process's second wall. 16 KB pages: Google Play asks for them.
      # -Oz with link-time optimization: 309 KB in a 32-bit APK, where -Os makes 355, and a little faster.
      "$BIN/clang" --target="$target$API" -Oz -flto -fPIC -shared -fvisibility=hidden -ffunction-sections -fdata-sections \
        -fno-unwind-tables -fno-asynchronous-unwind-tables -fstack-protector-strong $clash -D_FORTIFY_SOURCE=2 \
        -Wl,--gc-sections -Wl,--icf=all -Wl,-z,relro -Wl,-z,now -Wl,-z,max-page-size=16384 \
        -Wl,--build-id=none -s "${FLAGS[@]}" -o "$OUT/$abi/libscripts.so" "${FILES[@]}" "$HERE/src/jni.c" -lm &
      jobs+=($!)
    done
    for j in "${jobs[@]}"; do wait "$j"; done ;;
  host)
    os=$(uname -s | tr '[:upper:]' '[:lower:]')
    "${CC:-cc}" -O1 -fPIC -shared "${FLAGS[@]}" -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/$os" -o "$OUT/libscripts.so" "${FILES[@]}" "$HERE/src/jni.c" -lm ;;
  check)
    "${CC:-cc}" -O1 -g -fsanitize=address,undefined -fno-sanitize-recover=undefined -fno-omit-frame-pointer "${FLAGS[@]}" -UNDEBUG -pthread \
      -o "$OUT/check" "${FILES[@]}" "$HERE/test/check.c" -lm ;;
  check32)
    "$(ls -d "${ANDROID_NDK_HOME:?the NDK}"/toolchains/llvm/prebuilt/*/bin | head -n 1)/clang" --target=i686-linux-android$API -static -O1 -g "${FLAGS[@]}" -UNDEBUG \
      -fsanitize=undefined -fsanitize-trap=undefined -o "$OUT/check32" "${FILES[@]}" "$HERE/test/check.c" -lm ;;
  *) echo "android, host, check or check32" >&2; exit 1 ;;
esac
