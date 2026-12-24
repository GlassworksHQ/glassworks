#!/usr/bin/env bash
# Reproduce the EFR32MG24A420F1536IM48 application GBL images pinned in kiln/assets.lock.json.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=${1:?output directory}
mkdir -p "$out"
out=$(cd "$out" && pwd)
tmp=$(mktemp -d)
builder26=ghcr.io/nabucasa/silabs-firmware-builder@sha256:aaeedf3cceb95dc15a9d3333093e76957ef20d06f94d3f7b23d5bd88d337a85d
builder24=ghcr.io/nabucasa/silabs-firmware-builder@sha256:eea5fa7e5ee52675cc7e95dfc9e9ba137f59b98fceabbc81b735b0c9d7edc4d9
cleanup() {
  if ! rm -rf "$tmp" 2>/dev/null; then
    docker run --rm --platform linux/arm64 -v "$tmp:/work" --entrypoint chown "$builder26" -R "$(id -u):$(id -g)" /work || true
    rm -rf "$tmp"
  fi
}
trap cleanup EXIT

# --- 1. OpenThread RCP + Zigbee Router (Simplicity SDK 2026.6.1) -----------------------------------
repo26=$tmp/builder26
git clone -q https://github.com/NabuCasa/silabs-firmware-builder "$repo26"
git -C "$repo26" checkout -q --detach dc4bdba54a8ed1bdcb255e0e19dd7577a12317c7
cp "$here/gen2_rcp.yaml" "$here/gen2_router.yaml" "$repo26/"
mkdir -p "$repo26/config/zcl"
cp "$here/config/zcl/zcl_config.zap" "$repo26/config/zcl/"
sed 's/^$/ /' >"$repo26/src/openthread_rcp/sdk_patches/gen2_no_nvm.patch" <<'PATCH'
diff --git a/platform_core/platform/emdrv/nvm3/src/nvm3_default_common_linker.c b/platform_core/platform/emdrv/nvm3/src/nvm3_default_common_linker.c
--- a/platform_core/platform/emdrv/nvm3/src/nvm3_default_common_linker.c
+++ b/platform_core/platform/emdrv/nvm3/src/nvm3_default_common_linker.c
@@ -91,7 +91,8 @@

 sl_status_t nvm3_initDefault(void)
 {
-  return nvm3_open(nvm3_defaultHandle, nvm3_defaultInit);
+  // NSPanel Pro Gen 2 RCP: leave the coordinator's flash store closed.
+  return SL_STATUS_NOT_SUPPORTED;
 }

 sl_status_t nvm3_deinitDefault(void)
PATCH

docker run --rm --platform linux/arm64 -v "$repo26:/repo" "$builder26" \
  --manifest gen2_rcp.yaml --build-dir work_gen2_rcp --build-timestamp 20261221000000 \
  --output gbl --output-dir artifacts
cp "$repo26/artifacts/gen2_rcp_3.1.1.1_GitHub-fb274efe6_gsdk_2026.6.1.gbl" "$out/rcp.gbl"
pin=$(sed -n 's/^GEN2_RCP_SHA=//p' "$here/../root/glassworks_agent.sh")
[ "$(shasum -a 256 "$out/rcp.gbl" | cut -d' ' -f1)" = "$pin" ] || { echo "Gen 2 RCP digest mismatch" >&2; exit 1; }

docker run --rm --platform linux/arm64 -e SLC_GENERATION_TIMEOUT_OVERRIDE=180000 -v "$repo26:/repo" "$builder26" \
  --manifest gen2_router.yaml --build-dir work_gen2_router --build-timestamp 20261221000000 \
  --output gbl --output-dir artifacts
cp "$repo26/artifacts/gen2_router_2026.6.1.gbl" "$out/router.gbl"
pin=$(sed -n 's/^GEN2_ROUTER_SHA=//p' "$here/../root/glassworks_agent.sh")
[ "$(shasum -a 256 "$out/router.gbl" | cut -d' ' -f1)" = "$pin" ] || { echo "Gen 2 router digest mismatch" >&2; exit 1; }

# --- 2. Zigbee 3.0 Coordinator NCP (EmberZNet 8.0.2.0 / EZSP v14, Simplicity SDK 2024.6.2) ---------
repo24=$tmp/builder24
git clone -q "$repo26" "$repo24"
git -C "$repo24" checkout -q --detach 484867a73ef1b76c841e32ee2bbd4e053773ee5e
cp "$here/gen2_ncp.yaml" "$repo24/"
docker run --rm --platform linux/amd64 \
  -e PATH=/opt/venv/bin:/opt/commander:/opt/slc_cli:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
  -w /repo -v "$repo24:/repo" "$builder24" bash -ec '
  slc signature trust --sdk /simplicity_sdk_2024.6.2
  /opt/venv/bin/python tools/build_project.py \
    --manifest /repo/gen2_ncp.yaml \
    --build-dir /repo/work_gen2_ncp \
    --build-system makefile \
    --sdk /simplicity_sdk_2024.6.2 \
    --toolchain /opt/arm-gnu-toolchain-12.2.rel1-x86_64-arm-none-eabi \
    --output gbl --output-dir /repo/artifacts
'
cp "$repo24/artifacts/gen2_ncp_8.0.2.0.gbl" "$out/ncp.gbl"
pin=$(sed -n 's/^GEN2_NCP_SHA=//p' "$here/../root/glassworks_agent.sh")
[ "$(shasum -a 256 "$out/ncp.gbl" | cut -d' ' -f1)" = "$pin" ] || { echo "Gen 2 NCP digest mismatch" >&2; exit 1; }
