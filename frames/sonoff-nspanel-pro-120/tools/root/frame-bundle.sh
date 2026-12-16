#!/usr/bin/env bash
# Builds and hybrid-signs the SONOFF NSPanel Pro 120's frame bundle (frame-agent/README.md), the way the frame release
# does it (.github/workflows/release.yml, sign-bundle) and off-device tests too:
#
#   PQ_KEY=<pq.pem> [KEYRING=<keys>] [OVERLAYS_DIR=<dir>] [BRIDGE_BIN=<bin>] \
#     frames/sonoff-nspanel-pro-120/tools/root/frame-bundle.sh <frame version> <ed25519.pem> <out dir>
#
#   PQ_KEY        (required) SLH-DSA-SHA2-128s private key PEM (needs OpenSSL 3.5+); the boot image's loader ships
#                 with glassworks_bundle.keys and refuses Ed25519-only bundles.
#   KEYRING       keyring checked after signing (default: frame-agent/glassworks_bundle.keys)
#   OVERLAYS_DIR  optional dir already holding hotspot-name.apk (for tests without the Android SDK); otherwise
#                 overlays/build.sh builds it from source.
#   BRIDGE_BIN    optional pre-built aarch64 glassworks_serial_bridge binary (for tests without Docker, or CI);
#                 otherwise tools/serial-bridge/build.sh builds the static musl aarch64 binary from source.
#   RADIO_DIR     output of tools/radio/build.sh (release builds before loading signing keys).
#   SOURCE_DATE_EPOCH  (environment) the time written as the manifest's "created"; else "unknown".
#
# As the Wall Display XL's, with only the hotspot-name overlay (Android 8.1's, tools/root/overlays), and with this
# frame's own first boot (tools/root/glassworks_firstboot.sh, the boot image's too), not the shared one.
# Extra positional arguments passed by release.yml's uniform frame-bundle call are ignored.
# Writes <out dir>/frame-bundle/ (the signed dir) and <out dir>/frame-bundle-sonoff-nspanel-pro-120-<version>.zip
# (deterministic for the same inputs). Touches no device.
set -euo pipefail
V=${1:?frame version}; KEY=${2:?ed25519 key.pem}; OUT=${3:?out dir}
[ -n "${PQ_KEY:-}" ] || { echo "frame-bundle: PQ_KEY is required (NSPanel bundles are hybrid Ed25519 + SLH-DSA)" >&2; exit 1; }
HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../../../.." && pwd)"
FRAME_AGENT="$REPO/frame-agent"
KEYRING="${KEYRING:-$FRAME_AGENT/glassworks_bundle.keys}"
[ -s "$KEYRING" ] || { echo "frame-bundle: keyring $KEYRING is missing or empty" >&2; exit 1; }
ANIM="$REPO/branding/sonoff-nspanel-pro-120/bootanimation.zip"
[ -f "$ANIM" ] && [ ! -L "$ANIM" ] && [ -s "$ANIM" ] || { echo "frame-bundle: $ANIM is missing" >&2; exit 1; }
mkdir -p "$OUT"
W=$(mktemp -d "$OUT/.frame-bundle.XXXXXX"); trap 'rm -rf "$W"' EXIT
if [ -n "${OVERLAYS_DIR:-}" ]; then
  OV="$OVERLAYS_DIR"
else
  OV="$W/overlays"
  "$HERE/overlays/build.sh" "$OV"
fi
{ [ -f "$OV/hotspot-name.apk" ] && [ ! -L "$OV/hotspot-name.apk" ] && [ -s "$OV/hotspot-name.apk" ]; } ||
  { echo "frame-bundle: $OV/hotspot-name.apk is missing (or not a regular file)" >&2; exit 1; }
if [ -n "${BRIDGE_BIN:-}" ]; then
  BRIDGE="$BRIDGE_BIN"
else
  "$HERE/../serial-bridge/build.sh" --arch aarch64 --out "$W/bridge"
  BRIDGE="$W/bridge/glassworks_serial_bridge-aarch64"
fi
{ [ -f "$BRIDGE" ] && [ ! -L "$BRIDGE" ] && [ -s "$BRIDGE" ]; } ||
  { echo "frame-bundle: $BRIDGE is missing (or not a regular file)" >&2; exit 1; }
if [ -z "${RADIO_DIR:-}" ]; then
  RADIO_DIR="$W/radio"
  "$HERE/../radio/build.sh" "$RADIO_DIR"
fi
check_image() {
  local image=$1 pin
  pin=$(sed -n "s/^ZR_${2}_SHA=//p" "$HERE/glassworks_modes.sh")
  [ "${#pin}" = 64 ] && [ "$(shasum -a 256 "$image" | cut -d' ' -f1)" = "$pin" ] ||
    { echo "unapproved radio image: $image" >&2; exit 1; }
}
check_image "$RADIO_DIR/rcp.gbl" RCP
radio=(--file "services/modes.sh=$HERE/glassworks_modes.sh:0644" --file "radio/rcp.gbl=$RADIO_DIR/rcp.gbl:0600")
for bin in radio-tool otbr-agent ot-ctl; do radio+=(--file "bin/$bin=$RADIO_DIR/$bin:0700"); done
check_image "$RADIO_DIR/router.gbl" ROUTER
radio+=(--file "radio/router.gbl=$RADIO_DIR/router.gbl:0600")
CREATED=$(python3 -c 'import datetime, os; e = os.environ.get("SOURCE_DATE_EPOCH"); print(datetime.datetime.fromtimestamp(int(e), datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ") if e else "unknown")')
python3 "$FRAME_AGENT/make-bundle.py" --frame sonoff-nspanel-pro-120 --frame-version "$V" \
  --key "$KEY" --pq-key "$PQ_KEY" --keyring "$KEYRING" --out "$W" --created "$CREATED" \
  --file "services/frame.sh=$HERE/glassworks_frame.sh:0644" \
  --file "services/agent_lib.sh=$FRAME_AGENT/glassworks_agent_lib.sh:0644" \
  "${radio[@]}" \
  --file "services/radio.sh=$HERE/glassworks_radio.sh:0644" \
  --file "services/agent.sh=$HERE/glassworks_agent.sh:0700" \
  --file "services/firstboot.sh=$HERE/glassworks_firstboot.sh:0700" \
  --file "services/update.sh=$FRAME_AGENT/glassworks_update.sh:0700" \
  --file "bin/glassworks_serial_bridge=$BRIDGE:0700" \
  --file "hotspot-name.apk=$OV/hotspot-name.apk:0644" \
  --file "bootanimation.zip=$ANIM"
ZIP=frame-bundle-sonoff-nspanel-pro-120-$V.zip
python3 - "$W/frame-bundle" "$W/$ZIP" <<'PY2'
import hashlib, os, sys, zipfile
src, dst = sys.argv[1], sys.argv[2]
def fail(e): raise e
names = sorted(os.path.relpath(os.path.join(r, f), src) for r, _, fs in os.walk(src, onerror=fail) for f in fs)
signed = {}
for l in open(os.path.join(src, "manifest")).read().splitlines():
    if l.startswith("file "):
        _, _, size, digest, path = l.split(" ")
        signed[path] = (int(size), digest)
want = set(signed) | {"manifest", "manifest.sig", "manifest.pqsig"}
if set(names) != want:
    sys.exit(f"frame-bundle: the files on disk are not the signed list: {sorted(set(names) ^ want)}")
with zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
    for n in names:
        info = zipfile.ZipInfo(n, date_time=(1980, 1, 1, 0, 0, 0))
        info.compress_type = zipfile.ZIP_STORED if n.endswith(".zip") else zipfile.ZIP_DEFLATED
        info.external_attr = 0o644 << 16
        with open(os.path.join(src, n), "rb") as f:
            data = f.read()
        if n in signed and (len(data), hashlib.sha256(data).hexdigest()) != signed[n]:
            sys.exit(f"frame-bundle: {n} changed after it was signed")
        z.writestr(info, data)
if sorted(zipfile.ZipFile(dst).namelist()) != names:
    sys.exit("frame-bundle: the zip doesn't hold the signed files")
print(f"{dst}: {len(names)} files, {os.path.getsize(dst)} bytes")
PY2
rm -rf "${OUT:?}/frame-bundle"; mv "$W/frame-bundle" "$OUT/frame-bundle"; mv -f "$W/$ZIP" "$OUT/$ZIP"
echo "$OUT/$ZIP"
