#!/usr/bin/env bash
# The intercom's baresip patches on a real call (#2289): builds re and the patched baresip for this machine (Linux, with
# the system OpenSSL, five modules), then tests the patches and video both ways. Needs FFmpeg on the host
# to generate a 720p picture. The shard never links it.
#
#   shards/intercom/native/test/run.sh
#
# Same pinned sources as native/build.sh (its SOURCES and PATCHES lines are read from there), unpacked fresh from
# the checked archives under $CACHE, built under $CACHE/host-test.
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
NATIVE=$(cd "$HERE/.." && pwd)
CACHE=${CACHE:-$HOME/.cache/glassworks-intercom}
JOBS=${JOBS:-$(nproc)}
B=$CACHE/host-test
rm -rf "$B"; mkdir -p "$B/src" "$CACHE/dl"

pin() { grep -E "^  \"$1\|" "$NATIVE/build.sh" | head -1 | tr -d '" '; }
fetch() { # name -> unpacked tree, from the archive build.sh pins
  local line; line=$(pin "$1"); IFS='|' read -r n v u h <<<"$line"
  local tgz=$CACHE/dl/$n-$v.tar.gz
  [ -f "$tgz" ] || { curl -fsSL -o "$tgz.part" "$u" && mv "$tgz.part" "$tgz"; }
  echo "$h  $tgz" | sha256sum -c --quiet - || { echo "sha256 mismatch: $tgz" >&2; exit 1; }
  mkdir -p "$B/src/$n"; tar xzf "$tgz" -C "$B/src/$n" --strip-components=1
}
fetch re
fetch baresip
grep -E '^  "baresip\|[0-9]{4}-' "$NATIVE/build.sh" | tr -d '" ' | while IFS='|' read -r n f h; do
  echo "$h  $NATIVE/patches/$f" | sha256sum -c --quiet - || { echo "sha256 mismatch: patches/$f" >&2; exit 1; }
  patch -d "$B/src/$n" -p1 -F0 -N -s --no-backup-if-mismatch -r - < "$NATIVE/patches/$f" \
    || { echo "patches/$f doesn't apply cleanly" >&2; exit 1; }
done

# Quiet unless a step fails; then its last lines. CMAKE_ARGS, CFLAGS and LDFLAGS pass through (say, to point at an
# OpenSSL that isn't in the system paths).
quiet() { "$@" >"$B/step.log" 2>&1 || { tail -40 "$B/step.log" >&2; echo "failed: $*" >&2; exit 1; }; }
P=$B/prefix
# shellcheck disable=SC2086
quiet cmake -S "$B/src/re" -B "$B/re" -G Ninja -DCMAKE_BUILD_TYPE=Release -DLIBRE_BUILD_SHARED=OFF \
  -DCMAKE_INSTALL_PREFIX="$P" ${CMAKE_ARGS:-}
quiet cmake --build "$B/re" -j"$JOBS"
quiet cmake --install "$B/re"
# shellcheck disable=SC2086
quiet cmake -S "$B/src/baresip" -B "$B/baresip" -G Ninja -DCMAKE_BUILD_TYPE=Release -DSTATIC=ON \
  -DMODULES="g711;ausine;aufile;srtp;dtls_srtp" -DCMAKE_PREFIX_PATH="$P" -DRE_INCLUDE_DIR="$P/include/re" \
  -DRE_LIBRARY="$P/lib/libre.a" ${CMAKE_ARGS:-}
quiet cmake --build "$B/baresip" -j"$JOBS" --target baresip
# shellcheck disable=SC2086
cc ${CFLAGS:-} -O1 -DHAVE_PTHREAD -I"$B/src/baresip/include" -I"$P/include/re" -o "$B/patches_test" "$HERE/patches_test.c" \
  "$B/baresip/libbaresip.a" "$P/lib/libre.a" ${LDFLAGS:-} -lssl -lcrypto -lpthread -lm -lz
"$B/patches_test"
# shellcheck disable=SC2086
cc ${CFLAGS:-} -O1 -DHAVE_PTHREAD -I"$B/src/baresip/include" -I"$P/include/re" -o "$B/outgoing_test" "$HERE/outgoing_test.c" \
  "$B/baresip/libbaresip.a" "$P/lib/libre.a" ${LDFLAGS:-} -lssl -lcrypto -lpthread -lm -lz
"$B/outgoing_test"

# Run the video code against the same patched library as the panel-call tests.
# shellcheck disable=SC2086
cc ${CFLAGS:-} -O1 -UNDEBUG -DHAVE_PTHREAD -Wall -Wextra -Werror \
  -I"$B/src/baresip/include" -I"$B/src/baresip/src" -I"$P/include/re" -I"$NATIVE/jni" \
  "$HERE/video_test.c" "$NATIVE/jni/avc.c" "$NATIVE/jni/video.c" \
  "$NATIVE/jni/turn.c" "$NATIVE/jni/fingerprint.c" "$NATIVE/jni/calls.c" \
  "$B/baresip/libbaresip.a" "$P/lib/libre.a" ${LDFLAGS:-} -lssl -lcrypto -lpthread -lm -lz -o "$B/video_test"
cd "$B"
ffmpeg -v error -f lavfi -i testsrc2=size=1280x720 -frames:v 1 -c:v libx264 -profile:v baseline \
  -threads 1 -crf 26 -f h264 - | python3 "$HERE/video_loopback.py"
