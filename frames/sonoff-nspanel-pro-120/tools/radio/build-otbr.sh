#!/usr/bin/env bash
# Static arm64 Linux for Android 8.1. Same pinned submodules and BR profile as S1.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=${1:?output directory}
mkdir -p "$out"
# build.sh has the packages already.
packages=${2:-}
if [ -z "$packages" ]; then
  packages=$(mktemp -d)
  trap 'rm -rf "$packages"' EXIT
fi
image=$("$here/toolchain.sh" "$packages")
docker run --rm -i --user root --platform linux/arm64 -v "$(cd "$packages" && pwd):/packages:ro" -v "$(cd "$out" && pwd):/out" "$image" sh -eu <<'BUILD'
# musl, GCC and binutils are the image's own.
apk add --no-cache bash git cmake ninja linux-headers python3 file /packages/*.apk
bash -eu <<'SCRIPT'
# Clang uses this for OpenThread's __DATE__ and __TIME__ in the version string.
# Match the GBL build timestamp (2026-12-15 00:00:00 UTC) even in standalone builds.
export SOURCE_DATE_EPOCH=1797292800
export CC=clang CXX=clang++
W=/tmp
SRC=$W/src
OUT=/out
PROFILE=br
JOBS=6
OTBR_RUNTIME_DIR=/data/glassworks/agent/radio/run
OTBR_SETTINGS_DIR=/data/glassworks/agent/radio/thread
OTBR_TUN_DEVICE=/dev/tun
OTBR_REPO=https://github.com/openthread/ot-br-posix
OTBR_TAG=v2026.11.0
OTBR_COMMIT=76fb21d666a41050b43f8eaabc30e71d9d75d9fd
OT_COMMIT=ecd308b4a00f76d643b352f8f5c4ffc287bb33a2
MBEDTLS_COMMIT=e185d7fd85499c8ce5ca2a54f5cf8fe7dbe3f8df   # mbedtls v3.6.5 (openthread submodule)
CJSON_COMMIT=cf97c6f066d81fdbba4ef722cfd327bbbba2365c     # PROFILE=br only (ot-br-posix submodule)
HTTPLIB_COMMIT=03cf43ebaa55f27a2778bed870ea3549f7e84e2c   # PROFILE=br only (ot-br-posix submodule)
log() { printf '\n=== %s\n' "$*"; }

# clone <dir> <url> <tag> <commit>: shallow clone at tag, verify commit; reuse if already there.
clone() {
  local dir=$1 url=$2 tag=$3 commit=$4
  if [ -d "$dir/.git" ] && [ "$(git -C "$dir" rev-parse HEAD)" = "$commit" ]; then
    echo "reuse $dir @ $commit"
  else
    rm -rf "$dir"
    git clone -q --depth 1 -b "$tag" "$url" "$dir"
  fi
  local got; got=$(git -C "$dir" rev-parse HEAD)
  [ "$got" = "$commit" ] || { echo "PIN MISMATCH $url $tag: got $got want $commit" >&2; exit 1; }
  # discard any previous build-time patches so patching below is idempotent
  git -C "$dir" checkout -q -- . && git -C "$dir" clean -qfdx
}

log "fetch ot-br-posix $OTBR_TAG"
clone "$SRC/ot-br-posix" "$OTBR_REPO" "$OTBR_TAG" "$OTBR_COMMIT"
want_ot=$(git -C "$SRC/ot-br-posix" ls-tree HEAD third_party/openthread/repo | awk '{print $3}')
[ "$want_ot" = "$OT_COMMIT" ] || { echo "openthread submodule pin mismatch: $want_ot" >&2; exit 1; }
OTDIR=$SRC/ot-br-posix/third_party/openthread/repo
if [ "$(git -C "$OTDIR" rev-parse HEAD 2>/dev/null || true)" != "$OT_COMMIT" ]; then
  git -C "$SRC/ot-br-posix" submodule update -q --init --depth 1 third_party/openthread/repo
fi
[ "$(git -C "$OTDIR" rev-parse HEAD)" = "$OT_COMMIT" ] || { echo "openthread checkout mismatch" >&2; exit 1; }
git -C "$OTDIR" checkout -q -- . && git -C "$OTDIR" clean -qfdx -e third_party/mbedtls/repo
want_mb=$(git -C "$OTDIR" ls-tree HEAD third_party/mbedtls/repo | awk '{print $3}')
[ "$want_mb" = "$MBEDTLS_COMMIT" ] || { echo "mbedtls submodule pin mismatch: $want_mb" >&2; exit 1; }
MBDIR=$OTDIR/third_party/mbedtls/repo
if [ "$(git -C "$MBDIR" rev-parse HEAD 2>/dev/null || true)" != "$MBEDTLS_COMMIT" ]; then
  git -C "$OTDIR" submodule update -q --init --depth 1 third_party/mbedtls/repo
fi
# mbedtls 3.6 needs its 'framework' submodule at configure time (pinned by mbedtls' gitlink)
if [ ! -f "$MBDIR/framework/CMakeLists.txt" ] && [ ! -d "$MBDIR/framework/scripts" ]; then
  git -C "$MBDIR" submodule update -q --init --depth 1 framework
fi
MBFW_COMMIT=$(git -C "$MBDIR/framework" rev-parse HEAD)
[ "$(git -C "$MBDIR" rev-parse HEAD)" = "$MBEDTLS_COMMIT" ] || { echo "mbedtls checkout mismatch" >&2; exit 1; }

if [ "$PROFILE" = br ]; then
  # REST server deps, pinned by ot-br-posix's own gitlinks (checked against the expected commits)
  for sm in "third_party/cJSON/repo:$CJSON_COMMIT" "third_party/cpp-httplib/repo:$HTTPLIB_COMMIT"; do
    path=${sm%%:*}; want=${sm##*:}
    got=$(git -C "$SRC/ot-br-posix" ls-tree HEAD "$path" | awk '{print $3}')
    [ "$got" = "$want" ] || { echo "$path gitlink mismatch: $got want $want" >&2; exit 1; }
    if [ "$(git -C "$SRC/ot-br-posix/$path" rev-parse HEAD 2>/dev/null || true)" != "$want" ]; then
      git -C "$SRC/ot-br-posix" submodule update -q --init --depth 1 "$path"
    fi
    [ "$(git -C "$SRC/ot-br-posix/$path" rev-parse HEAD)" = "$want" ] || { echo "$path checkout mismatch" >&2; exit 1; }
  done
fi

# compile-time runtime paths for Android, force-included into every C/C++ TU
cat > "$W/otbr-android-paths.h" <<EOF
#ifndef OTBR_ANDROID_PATHS_H_
#define OTBR_ANDROID_PATHS_H_
/* unix socket used by otbr-agent (daemon) and ot-ctl: <dir>/openthread-<ifname>.sock (+ .lock) */
#define OPENTHREAD_POSIX_CONFIG_DAEMON_SOCKET_BASENAME "$OTBR_RUNTIME_DIR/openthread-%s"
/* Android exposes the TUN clone device as /dev/tun, not /dev/net/tun */
#define OPENTHREAD_POSIX_TUN_DEVICE "$OTBR_TUN_DEVICE"
/* optional OT posix config files (power calibration / region); absence is tolerated */
#define OPENTHREAD_POSIX_CONFIG_FACTORY_CONFIG_FILE "$OTBR_RUNTIME_DIR/openthread-factory.conf"
#define OPENTHREAD_POSIX_CONFIG_PRODUCT_CONFIG_FILE "$OTBR_RUNTIME_DIR/openthread-product.conf"
#endif
EOF
COMMON_FLAGS="-ffile-prefix-map=$W=. -Wno-error=sign-compare -Wno-error=unused-command-line-argument -include $W/otbr-android-paths.h -I$W -ffunction-sections -fdata-sections"
BUILD=$W/build-otbr; [ "$PROFILE" = br ] && BUILD=$W/build-otbr-br
OTBR_CMAKE_ARGS=(
  -G Ninja
  -DCMAKE_BUILD_TYPE=Release
  -DCMAKE_C_FLAGS="$COMMON_FLAGS"
  -DCMAKE_CXX_FLAGS="$COMMON_FLAGS -stdlib=libc++"
  -DCMAKE_CXX_STANDARD_LIBRARIES="-lc++ -lc++abi -lunwind"
  -DCMAKE_EXE_LINKER_FLAGS="-static --rtlib=compiler-rt --unwindlib=libunwind -Wl,--gc-sections,--build-id=sha1"
  -DBUILD_TESTING=OFF
  -DOTBR_VERSION="$OTBR_TAG-ns120"
  # compile-time vendor/model, otherwise otbr-agent refuses to start without --vendor-name/--model-name
  -DOTBR_VENDOR_NAME=SONOFF
  -DOTBR_PRODUCT_NAME=NSPanel-Pro-120
  # --- profile options: see OTBR_PROFILE_ARGS below
  -DOT_POSIX_SETTINGS_PATH="\"$OTBR_SETTINGS_DIR\""
  -DOT_POSIX_RCP_HDLC_BUS=ON
  -DOT_MULTIPAN_RCP=OFF -DOT_POSIX_RCP_VENDOR_BUS=OFF
)
OTBR_PROFILE_ARGS=(
  -DOTBR_MDNS=openthread
  -DOTBR_BORDER_AGENT=ON
  -DOTBR_BORDER_AGENT_MESHCOP_SERVICE=OFF
  -DOTBR_PUBLISH_MESHCOP_BA_ID=ON
  -DOTBR_EPSKC=OFF
  -DOTBR_BORDER_ROUTING=ON
  -DOTBR_BORDER_ROUTING_COUNTERS=ON
  -DOTBR_SRP_SERVER_AUTO_ENABLE=ON
  -DOTBR_REST=ON
  -DOTBR_WEB=OFF
  -DOTBR_DBUS=OFF
  -DOTBR_BACKBONE_ROUTER=OFF
  -DOTBR_NAT64=OFF
  -DOTBR_DNS_UPSTREAM_QUERY=OFF
  -DOTBR_TREL=OFF
  -DOTBR_TREL_DNSSD=OFF
  -DOTBR_DHCP6_PD=OFF
  -DOTBR_MULTI_AIL=OFF
  -DOTBR_FEATURE_FLAGS=OFF
  -DOTBR_TELEMETRY_DATA_API=OFF
  -DOTBR_LINK_METRICS_TELEMETRY=OFF
  -DOTBR_POWER_CALIBRATION=OFF
  -DOTBR_NOTIFY_UPSTART=OFF
  -DOTBR_NFTABLES=OFF
  -DOT_FIREWALL=OFF
  -DOT_READLINE=OFF
)
OTBR_CMAKE_ARGS+=("${OTBR_PROFILE_ARGS[@]}")
# no target pkg-config dir exists, so host .pc files (e.g. libsystemd) can't leak in
export PKG_CONFIG_LIBDIR=/nonexistent PKG_CONFIG_PATH=
cmake -S "$SRC/ot-br-posix" -B "$BUILD" "${OTBR_CMAKE_ARGS[@]}" > "$W/cmake-configure-$PROFILE.log" 2>&1 \
  || { tail -60 "$W/cmake-configure-$PROFILE.log"; exit 1; }
grep -E "OT_PLATFORM_CONFIG|Readline|Version:|WARNING" "$W/cmake-configure-$PROFILE.log" || true

log "build otbr-agent ot-ctl (-j$JOBS)"
ninja -C "$BUILD" -j "$JOBS" otbr-agent ot-ctl

for b in otbr-agent ot-ctl; do
  src=$(find "$BUILD" -type f -name "$b" -perm -u+x | head -1)
  strip -o "$OUT/$b" "$src"
done
file "$OUT"/*
sha256sum "$OUT"/ot*
SCRIPT
BUILD
