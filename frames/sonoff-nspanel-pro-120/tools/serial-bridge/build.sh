#!/usr/bin/env bash
# Builds glassworks_serial_bridge, the NSPanel Pro 120's serial-to-TCP bridge for the Zigbee coordinator mode
# (research/hardware.md, "Zigbee coordinator over TCP"), as a static musl binary, and runs the pty tests
# (test/test_bridge.py) against that same binary inside the build container, as a user other than root.
#
#   frames/sonoff-nspanel-pro-120/tools/serial-bridge/build.sh                  # aarch64 -> out/glassworks_serial_bridge-aarch64
#   frames/sonoff-nspanel-pro-120/tools/serial-bridge/build.sh --arch armhf     # 32-bit ARM
#   frames/sonoff-nspanel-pro-120/tools/serial-bridge/build.sh --out DIR
#   frames/sonoff-nspanel-pro-120/tools/serial-bridge/build.sh --host           # host compiler + tests only, no Docker
#
# Modeled on frame-agent/verify/build.sh. Source: glassworks_serial_bridge.c (MIT, this repository). Nothing
# third-party is fetched; the static binary carries musl libc (MIT) from the pinned Alpine 3.20 image, and its
# notice goes in out/NOTICE.<name>. The images are the ones frame-agent/verify/build.sh pins.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ARCH=aarch64
OUT="$HERE/out"
HOST=0
IMAGE_ARMHF=arm32v7/alpine:3.20@sha256:9c6dfd553de893ca76841b515e379350d234939c92d47f817069cb56221c3feb
IMAGE_AARCH64=arm64v8/alpine:3.20@sha256:45e09956dc667c5eff3583c9d94830261fb1ca0be10a0a7db36266edf5de9e1d
CFLAGS_COMMON="-std=c99 -Wall -Wextra -Werror -Wshadow -Wconversion -Wno-sign-conversion"

while [ $# -gt 0 ]; do
  case "$1" in
    --arch) ARCH=${2:?missing arch}; shift 2 ;;
    --out) OUT=${2:?missing out dir}; shift 2 ;;
    --host) HOST=1; shift ;;
    -h|--help) echo "usage: $0 [--arch aarch64|armhf] [--out DIR] [--host]" >&2; exit 0 ;;
    *) echo "unknown option: $1" >&2; exit 2 ;;
  esac
done
sha() { shasum -a 256 "$1" | awk '{print $1}'; }

if [ "$HOST" = 1 ]; then
  T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
  # shellcheck disable=SC2086
  ${CC:-cc} $CFLAGS_COMMON -O2 -o "$T/glassworks_serial_bridge" "$HERE/glassworks_serial_bridge.c"
  python3 "$HERE/test/test_bridge.py" "$T/glassworks_serial_bridge"
  exit 0
fi

case "$ARCH" in
  aarch64) platform=linux/arm64/v8; image=$IMAGE_AARCH64 ;;
  armhf) platform=linux/arm/v7; image=$IMAGE_ARMHF ;;
  *) echo "unsupported --arch '$ARCH' (want aarch64 or armhf)" >&2; exit 2 ;;
esac
command -v docker >/dev/null || { echo "docker not found" >&2; exit 1; }
name=glassworks_serial_bridge-$ARCH
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
mkdir -p "$W/src/test" "$OUT"
cp "$HERE/glassworks_serial_bridge.c" "$W/src/"
cp "$HERE/test/test_bridge.py" "$W/src/test/"

docker run --rm --platform "$platform" -e CFLAGS_COMMON="$CFLAGS_COMMON" -v "$W":/w -w /w/src "$image" sh -euc '
  apk add --no-cache gcc musl-dev binutils python3 file >/dev/null
  # shellcheck disable=SC2086
  gcc $CFLAGS_COMMON -Os -static -s -ffile-prefix-map=/w/src=. -o /w/bridge glassworks_serial_bridge.c
  gcc --version | head -1 > /w/gcc-version.txt
  file /w/bridge | grep -q "statically linked" || { echo "not static: $(file /w/bridge)"; exit 1; }
  # As a user other than root, so the exclusive-open check runs too.
  adduser -D -H tester 2>/dev/null || true
  chmod 755 /w /w/bridge
  su tester -s /bin/sh -c "python3 /w/src/test/test_bridge.py /w/bridge"'

install -m 0755 "$W/bridge" "$OUT/$name"
{
  echo "$name ($ARCH): built $(date -u +%FT%TZ) by frames/sonoff-nspanel-pro-120/tools/serial-bridge/build.sh"
  echo "source: frames/sonoff-nspanel-pro-120/tools/serial-bridge/glassworks_serial_bridge.c (MIT, this repository)"
  echo "toolchain: $image, $(cat "$W/gcc-version.txt"), static musl"
  echo "sha256 $(sha "$OUT/$name")  $name"
} > "$OUT/BUILD-INFO.$name.txt"
{
  echo "$name is MIT-licensed (this repository) and contains musl libc, used under the MIT licence:"
  echo "Copyright (c) 2005-2020 Rich Felker, et al. https://musl.libc.org/ (Alpine 3.20 package musl)."
} > "$OUT/NOTICE.$name"
cat "$OUT/BUILD-INFO.$name.txt"
