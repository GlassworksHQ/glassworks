#!/usr/bin/env bash
# The intercom's baresip patches on a real call (#2289): builds re and the patched baresip for this machine (Linux,
# no TLS, three modules), then runs patches_test.c. Fails if a patch doesn't apply, doesn't link, or doesn't work.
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

P=$B/prefix
cmake -S "$B/src/re" -B "$B/re" -G Ninja -DCMAKE_BUILD_TYPE=Release -DUSE_OPENSSL=OFF -DLIBRE_BUILD_SHARED=OFF \
  -DCMAKE_INSTALL_PREFIX="$P" >/dev/null
cmake --build "$B/re" -j"$JOBS" >/dev/null
cmake --install "$B/re" >/dev/null
cmake -S "$B/src/baresip" -B "$B/baresip" -G Ninja -DCMAKE_BUILD_TYPE=Release -DSTATIC=ON -DMODULES="g711;ausine;aufile" \
  -DCMAKE_PREFIX_PATH="$P" -DRE_INCLUDE_DIR="$P/include/re" -DRE_LIBRARY="$P/lib/libre.a" -DUSE_OPENSSL=OFF >/dev/null
cmake --build "$B/baresip" -j"$JOBS" --target baresip >/dev/null
cc -O1 -DHAVE_PTHREAD -I"$B/src/baresip/include" -I"$P/include/re" -o "$B/patches_test" "$HERE/patches_test.c" \
  "$B/baresip/libbaresip.a" "$P/lib/libre.a" -lpthread -lm -lz
"$B/patches_test"
