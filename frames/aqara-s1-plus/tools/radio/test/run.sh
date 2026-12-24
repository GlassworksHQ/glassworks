#!/usr/bin/env bash
# Off-device tests of the root side (the frame loader glassworks_loader.sh, the radio helper v5,
# make-bundle.py, the verifier, the update and netwatch services, and the old radio bundle of 0.4.3 boot
# images) in a 32-bit ARM Linux container with mksh as /system/bin/sh (Android's shell) and
# mocks for init, properties, PackageManager, Aqara's cpcd/socat and the radio (plus real socat and a
# pty pair for the EZSP bridge's drain on connect). Nothing here talks to a panel.
#
#   frames/aqara-s1-plus/tools/radio/test/run.sh            # needs Docker and frames/aqara-s1-plus/tools/root/out/s1kiosk_verify (build-verify.sh)
#   STOCK_GBL=<file> frames/aqara-s1-plus/tools/radio/test/run.sh   # also parse a real stock GBL (never committed)
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../../../../.." && pwd)"
IMAGE=s1kiosk-shell-test:bookworm-armhf-2
[ -x "$REPO/frames/aqara-s1-plus/tools/root/out/s1kiosk_verify" ] || { echo "build frames/aqara-s1-plus/tools/root/out/s1kiosk_verify first (frames/aqara-s1-plus/tools/root/build-verify.sh)" >&2; exit 1; }
docker build --platform linux/arm/v7 -q -t "$IMAGE" - <<'EOF' >/dev/null
FROM arm32v7/debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends mksh python3 openssl procps xxd file socat \
 && rm -rf /var/lib/apt/lists/*
EOF
# Hybrid-signed bundles for the loader's keyring cases (#1430): signing with SLH-DSA needs OpenSSL 3.5, which
# Debian bookworm doesn't have, so they're made here in a pinned Alpine 3.22 container with throwaway keys.
PQFIX=$(mktemp -d); trap 'rm -rf "$PQFIX" || true' EXIT
# The container writes as root; on a Linux host the files go back to this user, or the trap can't remove them.
docker run --rm -e OWNER="$(id -u):$(id -g)" -v "$REPO":/repo:ro -v "$PQFIX":/out \
  alpine:3.22@sha256:49340b346798875b5592e5d420241f2f9cfba5f47e62ebb1446a1b34734e898f sh -euc '
  apk add --no-cache python3 openssl >/dev/null
  cd /out
  for k in A B; do
    openssl genpkey -algorithm ed25519 -out ed$k.pem 2>/dev/null
    openssl genpkey -algorithm SLH-DSA-SHA2-128s -out pq$k.pem 2>/dev/null
  done
  pub() { openssl pkey -in "$1" -pubout -outform DER | tail -c 32 | od -An -tx1 -v | tr -d " \n"; }
  echo "$(pub edA.pem) $(pub pqA.pem)" > keys
  printf "#!/bin/sh\nsetprop test.agent \"bundle-script|\${GW_SOURCE}|\${GW_BUNDLE}\"\n" > agent.sh
  mb() { out=$1 v=$2; shift 2; python3 /repo/frame-agent/make-bundle.py --frame aqara-s1-plus --frame-version "$v" --created test \
    --out "$out" --file services/agent.sh=agent.sh:0700 "$@" >/dev/null; }
  mb hybrid 1.0.1 --key edA.pem --pq-key pqA.pem --keyring keys
  mb hybrid2 1.0.2 --key edA.pem --pq-key pqA.pem --keyring keys
  mb edonly 1.0.3 --key edA.pem
  mb mixed 1.0.3 --key edA.pem --pq-key pqB.pem
  rm -f ./*.pem; chmod -R a+rX /out; chown -R "$OWNER" /out'
extra=()
if [ -n "${STOCK_GBL:-}" ]; then extra=(-v "$(cd "$(dirname "$STOCK_GBL")" && pwd)/$(basename "$STOCK_GBL"):/stock.gbl:ro"); fi
docker run --rm --platform linux/arm/v7 -v "$REPO":/repo:ro -v "$PQFIX":/pqfix:ro "${extra[@]}" "$IMAGE" bash /repo/frames/aqara-s1-plus/tools/radio/test/shell-tests.sh
