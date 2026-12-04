#!/usr/bin/env bash
# Off-device tests of hybrid bundle signing (#1430): make-bundle.py --pq-key/--keyring and frame-bundle.sh
# sign with throwaway Ed25519 and SLH-DSA-SHA2-128s keys made by OpenSSL 3.5, and the hybrid verifier
# (frame-agent/verify/build.sh --pq) checks the result. Runs in a pinned Alpine 3.22 arm64 container, the
# verifier's own platform; nothing touches a device.
#
#   frame-agent/verify/build.sh --pq --arch aarch64 && frame-agent/test/hybrid-run.sh
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
V="$REPO/frame-agent/verify/out/glassworks_verify-pq-aarch64"
IMAGE=alpine:3.22@sha256:49340b346798875b5592e5d420241f2f9cfba5f47e62ebb1446a1b34734e898f
[ -x "$V" ] || { echo "build $V first (frame-agent/verify/build.sh --pq --arch aarch64)" >&2; exit 1; }
docker run --rm --platform linux/arm64 -v "$REPO":/repo:ro "$IMAGE" sh -euc '
  apk add --no-cache bash python3 openssl xxd >/dev/null
  exec bash /repo/frame-agent/test/hybrid-tests.sh'
