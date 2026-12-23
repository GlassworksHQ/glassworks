#!/usr/bin/env bash
# Builds and hybrid-signs the SONOFF NSPanel Pro (Gen 2)'s frame bundle (frame-agent/README.md):
#
#   PQ_KEY=<pq.pem> [KEYRING=<keys>] [OVERLAYS_DIR=<dir>] [BRIDGE_BIN=<bin>] \
#     frames/sonoff-nspanel-pro-gen2/tools/root/frame-bundle.sh <frame version> <ed25519.pem> <out dir>
set -euo pipefail
V=${1:?frame version}; KEY=${2:?ed25519 key.pem}; OUT=${3:?out dir}
[ -n "${PQ_KEY:-}" ] || { echo "frame-bundle: PQ_KEY is required (Gen 2 bundles are hybrid Ed25519 + SLH-DSA)" >&2; exit 1; }
HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../../../.." && pwd)"
FRAME_AGENT="$REPO/frame-agent"
NSPANEL_120="$REPO/frames/sonoff-nspanel-pro-120/tools"
KEYRING="${KEYRING:-$FRAME_AGENT/glassworks_bundle.keys}"
[ -s "$KEYRING" ] || { echo "frame-bundle: keyring $KEYRING is missing or empty" >&2; exit 1; }
ANIM="$REPO/branding/sonoff-nspanel-pro-gen2/bootanimation.zip"
[ -f "$ANIM" ] && [ ! -L "$ANIM" ] && [ -s "$ANIM" ] || { echo "frame-bundle: $ANIM is missing" >&2; exit 1; }
mkdir -p "$OUT"
W=$(mktemp -d "$OUT/.frame-bundle.XXXXXX"); trap 'rm -rf "$W"' EXIT
if [ -n "${OVERLAYS_DIR:-}" ]; then
  OV="$OVERLAYS_DIR"
else
  OV="$W/overlays"
  "$REPO/frames/shelly-wall-display-xl/tools/root/overlays/build.sh" "$OV"
fi
for f in hotspot-name.apk boot-strings.apk; do
  { [ -f "$OV/$f" ] && [ ! -L "$OV/$f" ] && [ -s "$OV/$f" ]; } ||
    { echo "frame-bundle: $OV/$f is missing (or not a regular file)" >&2; exit 1; }
done
if [ -n "${BRIDGE_BIN:-}" ]; then
  BRIDGE="$BRIDGE_BIN"
else
  "$NSPANEL_120/serial-bridge/build.sh" --arch aarch64 --out "$W/bridge"
  BRIDGE="$W/bridge/glassworks_serial_bridge-aarch64"
fi
{ [ -f "$BRIDGE" ] && [ ! -L "$BRIDGE" ] && [ -s "$BRIDGE" ]; } ||
  { echo "frame-bundle: $BRIDGE is missing (or not a regular file)" >&2; exit 1; }
if [ -z "${RADIO_DIR:-}" ]; then
  RADIO_DIR="$W/radio"
  python3 "$HERE/../radio/pins.py" --fetch "$RADIO_DIR"
fi
check_image() {
  local image=$1 pin
  pin=$(sed -n "s/^GEN2_${2}_SHA=//p" "$HERE/glassworks_agent.sh")
  [ "${#pin}" = 64 ] && [ "$(shasum -a 256 "$image" | cut -d' ' -f1)" = "$pin" ] ||
    { echo "unapproved Gen 2 radio image: $image" >&2; exit 1; }
}
check_image "$RADIO_DIR/ncp.gbl" NCP
check_image "$RADIO_DIR/rcp.gbl" RCP
check_image "$RADIO_DIR/router.gbl" ROUTER
radio=(--file "services/modes.sh=$NSPANEL_120/root/glassworks_modes.sh:0644" --file "radio/ncp.gbl=$RADIO_DIR/ncp.gbl:0600" --file "radio/rcp.gbl=$RADIO_DIR/rcp.gbl:0600" --file "radio/router.gbl=$RADIO_DIR/router.gbl:0600")
for bin in radio-tool otbr-agent ot-ctl; do radio+=(--file "bin/$bin=$RADIO_DIR/$bin:0700"); done
CREATED=$(python3 -c 'import datetime, os; e = os.environ.get("SOURCE_DATE_EPOCH"); print(datetime.datetime.fromtimestamp(int(e), datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ") if e else "unknown")')
python3 "$FRAME_AGENT/make-bundle.py" --frame sonoff-nspanel-pro-gen2 --frame-version "$V" \
  --key "$KEY" --pq-key "$PQ_KEY" --keyring "$KEYRING" --out "$W" --created "$CREATED" \
  --file "services/frame.sh=$HERE/glassworks_frame.sh:0644" \
  --file "services/agent_lib.sh=$FRAME_AGENT/glassworks_agent_lib.sh:0644" \
  "${radio[@]}" \
  --file "services/radio.sh=$NSPANEL_120/root/glassworks_radio.sh:0644" \
  --file "services/agent.sh=$HERE/glassworks_agent.sh:0700" \
  --file "services/firstboot.sh=$FRAME_AGENT/glassworks_firstboot.sh:0700" \
  --file "services/update.sh=$FRAME_AGENT/glassworks_update.sh:0700" \
  --file "bin/glassworks_serial_bridge=$BRIDGE:0700" \
  --file "hotspot-name.apk=$OV/hotspot-name.apk:0644" \
  --file "boot-strings.apk=$OV/boot-strings.apk:0644" \
  --file "bootanimation.zip=$ANIM"
ZIP=frame-bundle-sonoff-nspanel-pro-gen2-$V.zip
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
