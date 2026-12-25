#!/usr/bin/env bash
# The SIP intercom shard's native libraries (#940, step 7's spike): baresip and re (libre) with OpenSSL 3 and Opus,
# built with the Android NDK for the panel's ABIs. Research build: docs/research/sip-intercom-baresip.md.
#
#   ANDROID_NDK_HOME=~/android-sdk/ndk/27.2.12479018 [API=26] shards/intercom/native/build.sh [abi ...]
#
# ABIs default to armeabi-v7a (the S1 Plus) and arm64-v8a; x86_64 builds too, for an emulator. API is the lowest
# Android version the libraries load on, 26 by default. baresip's AAudio module calls API 28 functions
# (AAudioStreamBuilder_setUsage and others) without a runtime check, so they're linked weak: the library loads on 26
# and 27, and there the shard's config must load opensles instead of aaudio, so they're never called.
#
# Needs cmake, ninja, perl and curl (make comes from the NDK). Sources are downloaded once into $CACHE, each checked
# against the sha256 pinned below before it's unpacked; nothing is vendored into the repo. Output goes to
# $OUT/api<API>/<abi>/: the stripped libraries, a baresip CLI for testing, and sizes.txt. Two runs give the same bytes.
#
# Licences (all permissive; nothing GPL or LGPL is built): baresip and re BSD-3-Clause, OpenSSL Apache-2.0,
# Opus BSD-3-Clause. Only the baresip modules in MODULES are compiled in; none of them links a third-party library.
set -euo pipefail

API=${API:-26}
HERE=$(cd "$(dirname "$0")" && pwd)
CACHE=${CACHE:-$HOME/.cache/glassworks-intercom}
OUT=${OUT:-$HERE/build}
NDK=${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}
[ -n "$NDK" ] && [ -d "$NDK" ] || { echo "set ANDROID_NDK_HOME to NDK r27c (27.2.12479018)" >&2; exit 1; }
# The NDK is pinned too: another one builds, but not the same bytes.
NDK_REV=$(sed -n 's/^Pkg.Revision *= *//p' "$NDK/source.properties")
[ "$NDK_REV" = 27.2.12479018 ] || echo "warning: NDK $NDK_REV, not the pinned 27.2.12479018" >&2
ABIS=("$@"); [ ${#ABIS[@]} -gt 0 ] || ABIS=(armeabi-v7a arm64-v8a)
JOBS=${JOBS:-4}
# OpenSSL compiles its build time in unless this is set ("built on: reproducible build, date unspecified").
export SOURCE_DATE_EPOCH=${SOURCE_DATE_EPOCH:-0}

# name|version|url|sha256 (re and baresip: GitHub's tag archive; their tag commits are in the research note)
SOURCES=(
  "re|4.14.0|https://github.com/baresip/re/archive/refs/tags/v4.14.0.tar.gz|72b42ce3c9be7fa4ce785ffefea4e9bb5903094eb6eb786c87ee2d102603ede2"
  "baresip|4.14.0|https://github.com/baresip/baresip/archive/refs/tags/v4.14.0.tar.gz|1aa4d65fdd86eb9e58a710b919884d26a89e5bc6e765a6115f547ab9379451de"
  "openssl|3.5.10|https://github.com/openssl/openssl/releases/download/openssl-3.5.10/openssl-3.5.10.tar.gz|809c73022dfbda5dc7c6c6908cb838d59cbbace61c02f4e6b5cbf0b3c456ca03"
  "opus|1.5.2|https://downloads.xiph.org/releases/opus/opus-1.5.2.tar.gz|65c1d2f78b9f2fb20082c38cbe47c951ad5839345876e46941612ee87f9a7ce1"
)

# baresip's modules, compiled into libbaresip. Signalling and control, the codecs (G.711, Opus), Android audio
# (AAudio, with OpenSL ES as the fallback), media security and NAT, and diagnostics (ausine: a test tone instead of a
# microphone; rtcpsummary and vumeter: RTP and audio-level logs). No avcodec, gst, spandsp (g722) or other module that
# links an outside library.
MODULES="account;contact;menu;cons;stdio;debug_cmd;g711;opus;aaudio;opensles;ausine;aufile;auconv;auresamp;ice;stun;turn;srtp;dtls_srtp;in_band_dtmf;rtcpsummary;vumeter"

TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64
MAKE=$NDK/prebuilt/linux-x86_64/bin/make
STRIP=$TC/bin/llvm-strip

fetch() { # name version url sha -> a fresh unpacked tree under $CACHE/src
  local name=$1 ver=$2 url=$3 sha=$4
  local tgz=$CACHE/dl/$name-$ver.tar.gz src=$CACHE/src/$name-$ver
  mkdir -p "$CACHE/dl" "$CACHE/src"
  if [ ! -f "$tgz" ]; then curl -fsSL -o "$tgz.part" "$url" && mv "$tgz.part" "$tgz"; fi
  echo "$sha  $tgz" | sha256sum -c --quiet - || { echo "sha256 mismatch: $tgz" >&2; exit 1; }
  # Unpacked from the checked archive every run, so a tree that was changed or half unpacked is never built.
  rm -rf "$src" "$src.tmp"
  mkdir -p "$src.tmp"
  tar xzf "$tgz" -C "$src.tmp" --strip-components=1
  mv "$src.tmp" "$src"
  echo "$src"
}

declare -A SRC
for s in "${SOURCES[@]}"; do IFS='|' read -r n v u h <<<"$s"; SRC[$n]=$(fetch "$n" "$v" "$u" "$h"); done

# Our changes to the pinned sources (patches/, each with its upstream and reason in its header), applied to the tree
# fresh from the checked archive. Each is pinned by its own sha256 and applied with no fuzz: one that doesn't apply
# cleanly (a newer baresip) stops the build rather than building without it.
# source|patch|sha256
PATCHES=(
  "baresip|0001-custom-headers-both-ways-on-a-dialog.patch|895da671bdf50e26c09389a7b87d8e9cbd6e5624e54180c5a38a3360d91505ca"
  "baresip|0002-call-sdp-getter.patch|41054ca648adb246775d5b02dc0a2758bafe82a4b365f90fa080b2099dec52c2"
  "baresip|0003-video-sender-stops-without-a-lost-wakeup.patch|9c34e4b7ec0eee494309010901c6d608e41bd848f62ac9746b97d6cf0bce437b"
  "baresip|0004-an-encrypted-stream-waits-for-its-rtp-keys.patch|3f44081c0a87a6f119688c64a215b39fb359c9ca89fd687c001d1e5e43e9c699"
  "baresip|0005-a-stream-that-only-sends-hears-rtcp.patch|62ab7265d0b13643cbc1aabf105d176664cf388711c5f33c0e91935b468e61a6"
  "baresip|0006-the-application-names-the-dtls-peer.patch|7d1780c83e0098462b6d5ae57409f2a38729bea8a3ade7dd27fb93423711eb7d"
)
for p in "${PATCHES[@]}"; do
  IFS='|' read -r n f h <<<"$p"
  echo "$h  $HERE/patches/$f" | sha256sum -c --quiet - || { echo "sha256 mismatch: patches/$f" >&2; exit 1; }
  patch -d "${SRC[$n]}" -p1 -F0 -N -s --no-backup-if-mismatch -r - < "$HERE/patches/$f"     || { echo "patches/$f doesn't apply cleanly to $n: update or drop it" >&2; exit 1; }
done

for ABI in "${ABIS[@]}"; do
  case $ABI in
    armeabi-v7a) SSL_TARGET=android-arm ;;
    arm64-v8a) SSL_TARGET=android-arm64 ;;
    x86_64) SSL_TARGET=android-x86_64 ;;
    *) echo "unknown ABI $ABI" >&2; exit 1 ;;
  esac
  B=$CACHE/build/api$API/$ABI; P=$B/prefix; D=$OUT/api$API/$ABI
  rm -rf "$B" "$D"; mkdir -p "$B" "$P" "$D"
  # Source paths in assert messages are written relative to /glassworks-intercom, so the libraries carry no path of
  # the machine that built them and come out the same from any build directory.
  MAP="-ffile-prefix-map=$CACHE=/glassworks-intercom"
  # Android APIs newer than $API are linked weak instead of failing to compile (the AAudio module's API 28 calls).
  WEAK="-D__ANDROID_UNAVAILABLE_SYMBOLS_ARE_WEAK__"
  # 16 KB pages (#2483): every shared library is linked with its segments 16 KB-aligned, which Google Play asks of an
  # app targeting Android 15 and later, and which still loads on 4 KB devices. The same bytes go in the .gwp and in
  # the Play app, so every build gets it. NDK r27 still defaults to 4 KB.
  PAGES="-Wl,-z,max-page-size=16384"
  CMAKE=(cmake -G Ninja -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI="$ABI"
    -DANDROID_PLATFORM="android-$API" -DCMAKE_BUILD_TYPE=Release -DCMAKE_INSTALL_PREFIX="$P" -DCMAKE_PREFIX_PATH="$P"
    -DCMAKE_FIND_ROOT_PATH="$P" -DCMAKE_C_FLAGS="$MAP $WEAK" -DCMAKE_SHARED_LINKER_FLAGS="$PAGES"
    -DCMAKE_EXE_LINKER_FLAGS="$PAGES")

  # OpenSSL 3: static, linked into libre. Only what TLS and SRTP need. It compiles in its own tree with relative
  # paths, so it needs no prefix map, but it compiles its prefix and flags in as strings: the prefix is a fixed path
  # (nothing is read there on Android), and the headers and archives are copied into the build prefix by hand.
  cp -a "${SRC[openssl]}" "$B/openssl"
  ( cd "$B/openssl"
    export PATH=$TC/bin:$PATH ANDROID_NDK_ROOT=$NDK
    ./Configure "$SSL_TARGET" -D__ANDROID_API__="$API" --prefix=/glassworks-intercom --libdir=lib \
      --openssldir=/glassworks-intercom/ssl no-shared no-tests no-docs no-apps no-module no-engine no-legacy no-ui-console >/dev/null
    "$MAKE" -j"$JOBS" build_libs >/dev/null )
  mkdir -p "$P/include" "$P/lib"
  cp -r "$B/openssl/include/openssl" "$P/include/"
  cp "$B/openssl/libssl.a" "$B/openssl/libcrypto.a" "$P/lib/"

  # Opus: static, linked into libbaresip.
  "${CMAKE[@]}" -S "${SRC[opus]}" -B "$B/opus" -DOPUS_BUILD_SHARED_LIBRARY=OFF -DOPUS_BUILD_TESTING=OFF \
    -DOPUS_BUILD_PROGRAMS=OFF -DCMAKE_POSITION_INDEPENDENT_CODE=ON >/dev/null
  cmake --build "$B/opus" -j"$JOBS" >/dev/null
  cmake --install "$B/opus" >/dev/null

  # re (libre): shared, with OpenSSL.
  "${CMAKE[@]}" -S "${SRC[re]}" -B "$B/re" -DUSE_OPENSSL=ON -DOPENSSL_ROOT_DIR="$P" -DOPENSSL_USE_STATIC_LIBS=ON \
    -DLIBRE_BUILD_STATIC=OFF >/dev/null
  cmake --build "$B/re" -j"$JOBS" >/dev/null
  cmake --install "$B/re" >/dev/null

  # baresip, through CMakeLists.txt here: libbaresip.so with the modules compiled in, and the CLI for testing (which
  # links the static archive). baresip's Find modules search the host's /usr paths, which the NDK toolchain re-roots,
  # so re and Opus are named outright. baresip isn't installed; its install prefix only names the module and share
  # directories compiled in, which a static build with no sound files doesn't read.
  "${CMAKE[@]}" -S "$HERE" -B "$B/baresip" -DBARESIP_SRC="${SRC[baresip]}" -DSTATIC=ON -DMODULES="$MODULES" \
    -DCMAKE_INSTALL_PREFIX=/glassworks-intercom \
    -DOPENSSL_ROOT_DIR="$P" -DOPENSSL_USE_STATIC_LIBS=ON -DRE_INCLUDE_DIR="$P/include/re" \
    -DRE_LIBRARY="$P/lib/libre.so" -DOPUS_INCLUDE_DIR="$P/include" -DOPUS_LIBRARY="$P/lib/libopus.a" >/dev/null
  cmake --build "$B/baresip" -j"$JOBS" --target baresip_shared intercom baresip_exe >/dev/null

  # Collect, strip, measure.
  cp "$P/lib/libre.so" "$B/baresip/libbaresip.so" "$B/baresip/libintercom.so" "$B/baresip/baresip/baresip" "$D/"
  for f in "$D"/*; do "$STRIP" --strip-unneeded "$f"; done
  # Every LOAD segment of every library 16 KB-aligned (0x4000 or more), or the build fails here.
  for f in "$D"/*.so; do
    aligns=$("$TC/bin/llvm-readelf" -lW "$f" | awk '$1 == "LOAD" { print $NF }')
    [ -n "$aligns" ] || { echo "${f##*/}: no LOAD segments" >&2; exit 1; }
    for a in $aligns; do (( a >= 16384 )) || { echo "${f##*/}: a LOAD segment aligned to $a, not 16 KB" >&2; exit 1; }; done
  done
  { echo "ABI $ABI, API $API, NDK $(basename "$NDK"), modules: $MODULES"
    for f in "$D"/libre.so "$D"/libbaresip.so "$D"/libintercom.so "$D"/baresip; do printf "%10d  %s\n" "$(stat -c %s "$f")" "${f##*/}"; done
    printf "%10d  the shard's three libraries\n" "$(cat "$D"/*.so | wc -c)"
  } | tee "$D/sizes.txt"
done
