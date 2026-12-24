#!/usr/bin/env bash
# Stages what the boot writer (glassworks_bootwriter.sh) needs in a bundle's bootwriter/ dir: the writer, the FEL
# install's patch (patch-ramdisk.sh) and the loader image's own files. release.yml, the size job
# (tools/size/radio-bundle.sh), frame-bundle.sh and the shell tests all run this, so they bundle the same files.
#
#   frames/aqara-s1-plus/tools/root/bootwriter-files.sh <out-dir> [hybrid-verifier]   # -> <out-dir>/ (made empty first)
#
# hybrid-verifier: an armhf glassworks_verify built with frame-agent/verify/build.sh --pq (the release: the pinned
# asset of kiln/assets.lock.json). With it, the dir also holds it (as glassworks_verify) and the keyring
# (frame-agent/glassworks_bundle.keys): a 0.4.3 panel's writer then puts the hybrid loader in, and a loader panel's
# frame agent runs the writer's keys mode (#1430). Both or neither: a binary without the --hybrid mode is refused.
#
# Host only: copies files from this checkout, touches no device. otbr-agent and ot-ctl come from the bundle's top
# level, the Ed25519-only verifier from the panel's running boot image, the Magisk binaries from the official APK on
# the panel.
set -euo pipefail
OUT=${1:?usage: bootwriter-files.sh <out-dir> [hybrid-verifier]}
PQV=${2:-}
HERE="$(cd "$(dirname "$0")" && pwd)"
FRAME_AGENT="$HERE/../../../../frame-agent"
if [ -n "$PQV" ]; then
  [ -f "$PQV" ] || { echo "bootwriter-files: $PQV: no such file" >&2; exit 1; }
  grep -qa -- '--hybrid' "$PQV" || { echo "bootwriter-files: $PQV has no --hybrid mode (frame-agent/verify/build.sh --pq)" >&2; exit 1; }
fi
rm -rf "$OUT"; mkdir -p "$OUT"
cp "$HERE/glassworks_bootwriter.sh" "$HERE/patch-ramdisk.sh" "$HERE/glassworks.rc" "$HERE/glassworks_frame.sh" \
  "$FRAME_AGENT/glassworks_loader.sh" "$FRAME_AGENT/glassworks_agent_lib.sh" "$FRAME_AGENT/glassworks_firstboot.sh" \
  "$FRAME_AGENT/glassworks_update.sh" "$HERE/glassworks_bundle.pub" "$HERE/glassworks_netwatch.sh" \
  "$HERE/../radio/glassworks_agent.sh" "$OUT/"
if [ -n "$PQV" ]; then
  cp "$PQV" "$OUT/glassworks_verify"
  cp "$FRAME_AGENT/glassworks_bundle.keys" "$OUT/"
fi
chmod 0644 "$OUT"/*
ls "$OUT"
