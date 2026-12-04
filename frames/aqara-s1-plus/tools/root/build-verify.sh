#!/usr/bin/env bash
# Builds frames/aqara-s1-plus/tools/root/out/s1kiosk_verify (static 32-bit ARM / armeabi-v7a), the hybrid
# Ed25519 + SLH-DSA verifier (frame-agent/verify/build.sh --pq, #1430) the S1's boot image carries. Byte for byte
# the release asset kiln/assets.lock.json pins ("verify": blobs/verify/v2.0.0, sha256 3f94b6aa…3ce1).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../../../.." && pwd)"
exec "$REPO/frame-agent/verify/build.sh" --pq --arch armhf --out "$HERE/out" --name s1kiosk_verify "$@"
