#!/usr/bin/env bash
# Reproduce the application firmware and arm64 hosts pinned in kiln/assets.lock.json.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=${1:?output directory}
mkdir -p "$out"
out=$(cd "$out" && pwd)
tmp=$(mktemp -d)
cleanup() {
  # Linux bind mounts retain the container's uid for generated project files.
  if ! rm -rf "$tmp" 2>/dev/null; then
    docker run --rm --platform linux/arm64 -v "$tmp:/work" --entrypoint chown "$builder" -R "$(id -u):$(id -g)" /work
    rm -rf "$tmp"
  fi
}
trap cleanup EXIT
repo=$tmp/builder
git clone -q https://github.com/NabuCasa/silabs-firmware-builder "$repo"
git -C "$repo" checkout -q --detach dc4bdba54a8ed1bdcb255e0e19dd7577a12317c7
cp "$here/ns120_none.yaml" "$here/ns120_router.yaml" "$repo/"
# config_file paths are relative to the manifest and replace the same project path.
mkdir -p "$repo/config/zcl"
cp "$here/config/zcl/zcl_config.zap" "$repo/config/zcl/"
# Disable default NVM3 initialization, including in the watchdog build.
sed 's/^$/ /' >"$repo/src/openthread_rcp/sdk_patches/ns120_no_nvm.patch" <<'PATCH'
diff --git a/platform_core/platform/emdrv/nvm3/src/nvm3_default_common_linker.c b/platform_core/platform/emdrv/nvm3/src/nvm3_default_common_linker.c
--- a/platform_core/platform/emdrv/nvm3/src/nvm3_default_common_linker.c
+++ b/platform_core/platform/emdrv/nvm3/src/nvm3_default_common_linker.c
@@ -91,7 +91,8 @@

 sl_status_t nvm3_initDefault(void)
 {
-  return nvm3_open(nvm3_defaultHandle, nvm3_defaultInit);
+  // NSPanel Pro 120 bench RCP: leave the coordinator's flash store closed.
+  return SL_STATUS_NOT_SUPPORTED;
 }

 sl_status_t nvm3_deinitDefault(void)
PATCH
builder=ghcr.io/nabucasa/silabs-firmware-builder@sha256:aaeedf3cceb95dc15a9d3333093e76957ef20d06f94d3f7b23d5bd88d337a85d
docker run --rm --platform linux/arm64 -v "$repo:/repo" "$builder" \
  --manifest ns120_none.yaml --build-dir work_none --build-timestamp 20261215000000 \
  --output gbl --output-dir artifacts
cp "$repo/artifacts/ns120_none_3.1.1.1_GitHub-fb274efe6_gsdk_2026.6.1.gbl" "$out/rcp.gbl"
pin=$(sed -n 's/^ZR_RCP_SHA=//p' "$here/../root/glassworks_modes.sh")
[ "$(shasum -a 256 "$out/rcp.gbl" | cut -d' ' -f1)" = "$pin" ] || { echo "RCP digest mismatch" >&2; exit 1; }
# SLC 6.0.22 takes milliseconds. Allow three minutes for the router's ZAP generation on busy runners.
docker run --rm --platform linux/arm64 -e SLC_GENERATION_TIMEOUT_OVERRIDE=180000 -v "$repo:/repo" "$builder" \
  --manifest ns120_router.yaml --build-dir work_router --build-timestamp 20261215000000 \
  --output gbl --output out --output-dir artifacts
cp "$repo/artifacts/ns120_router_2026.6.1.gbl" "$out/router.gbl"
pin=$(sed -n 's/^ZR_ROUTER_SHA=//p' "$here/../root/glassworks_modes.sh")
[ "$(shasum -a 256 "$out/router.gbl" | cut -d' ' -f1)" = "$pin" ] || { echo "router digest mismatch" >&2; exit 1; }
packages=$tmp/packages
image=$("$here/toolchain.sh" "$packages")
docker run --rm --user root --platform linux/arm64 -v "$here:/src:ro" -v "$packages:/packages:ro" -v "$out:/out" "$image" sh -ec '
  apk add --no-cache /packages/*.apk
  SOURCE_DATE_EPOCH=1797292800 clang -ffile-prefix-map=/src=. -Wl,--build-id=sha1 --rtlib=compiler-rt -std=c99 -Wall -Wextra -Werror -static -Os -s -o /out/radio-tool /src/radio-tool.c'
"$here/build-otbr.sh" "$out" "$packages"
