#!/usr/bin/env bash
# Builds frames/aqara-s1-plus/tools/root/out/s1kiosk_verify (static 32-bit ARM / armeabi-v7a) using
# the shared frame-agent verifier builder (frame-agent/verify/build.sh). Keeps the pinned release
# asset name and byte-for-byte reproducible SHA-256 for Aqara S1 Plus.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../../../.." && pwd)"
exec "$REPO/frame-agent/verify/build.sh" --arch armhf --out "$HERE/out" --name s1kiosk_verify "$@"
