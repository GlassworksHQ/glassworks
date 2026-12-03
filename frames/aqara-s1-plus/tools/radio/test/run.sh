#!/usr/bin/env bash
# Off-device tests of the root side (the frame loader glassworks_loader.sh, the radio helper v5,
# make-bundle.py, the verifier, the update and netwatch services, the boot writer, and the old radio bundle of 0.4.3
# boot images) in a 32-bit ARM Linux container with mksh as /system/bin/sh (Android's shell) and
# mocks for init, properties, PackageManager, Aqara's cpcd/socat and the radio (plus real socat and a
# pty pair for the EZSP bridge's drain on connect). Nothing here talks to a panel.
#
#   frames/aqara-s1-plus/tools/radio/test/run.sh            # needs Docker, frames/aqara-s1-plus/tools/root/out/s1kiosk_verify
#                                                           # (build-verify.sh) and frame-agent/verify/out/glassworks_verify-pq-armhf
#                                                           # (frame-agent/verify/build.sh --pq --arch armhf)
#   STOCK_GBL=<file> frames/aqara-s1-plus/tools/radio/test/run.sh   # also parse a real stock GBL (never committed)
#
# The boot writer's keys mode (#1430) checks hybrid signatures. The test container's OpenSSL (3.0) can't make SLH-DSA
# ones, so a pinned Alpine 3.22 container (OpenSSL 3.5) signs two throwaway frame bundles with make-bundle.py first,
# into a temporary dir the tests read as /pqv.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../../../../.." && pwd)"
IMAGE=s1kiosk-shell-test:bookworm-armhf-2
IMAGE_OSSL35=alpine:3.22@sha256:49340b346798875b5592e5d420241f2f9cfba5f47e62ebb1446a1b34734e898f
[ -x "$REPO/frames/aqara-s1-plus/tools/root/out/s1kiosk_verify" ] || { echo "build frames/aqara-s1-plus/tools/root/out/s1kiosk_verify first (frames/aqara-s1-plus/tools/root/build-verify.sh)" >&2; exit 1; }
[ -x "$REPO/frame-agent/verify/out/glassworks_verify-pq-armhf" ] || { echo "build frame-agent/verify/out/glassworks_verify-pq-armhf first (frame-agent/verify/build.sh --pq --arch armhf)" >&2; exit 1; }
docker build --platform linux/arm/v7 -q -t "$IMAGE" - <<'EOF' >/dev/null
FROM arm32v7/debian:bookworm-slim
RUN apt-get update && apt-get install -y --no-install-recommends mksh python3 openssl procps xxd file socat \
 && rm -rf /var/lib/apt/lists/*
EOF
PQV=$(mktemp -d); trap 'rm -rf "$PQV"' EXIT
docker run --rm -v "$REPO":/repo:ro -v "$PQV":/v "$IMAGE_OSSL35" sh -euc '
  apk add --no-cache python3 openssl >/dev/null
  cd /v
  pub() { openssl pkey -in "$1" -pubout -outform DER | tail -c 32 | od -An -tx1 -v | tr -d " \n"; }
  openssl genpkey -algorithm ed25519 -out ed.pem 2>/dev/null
  openssl genpkey -algorithm SLH-DSA-SHA2-128s -out pq.pem 2>/dev/null
  openssl genpkey -algorithm SLH-DSA-SHA2-128s -out pq2.pem 2>/dev/null
  echo "$(pub ed.pem) $(pub pq.pem)" > ring
  echo "$(pub ed.pem) $(pub pq2.pem)" > ring.other
  printf "#!/system/bin/sh\necho agent\n" > agent.sh
  for v in 1.0.1 1.0.2; do
    python3 /repo/frame-agent/make-bundle.py --frame aqara-s1-plus --frame-version $v --key ed.pem --pq-key pq.pem \
      --keyring ring --out b$v --created test --file services/agent.sh=agent.sh:0700 >/dev/null
  done
  rm -f ./*.pem; chmod -R a+rX /v'
extra=()
if [ -n "${STOCK_GBL:-}" ]; then extra=(-v "$(cd "$(dirname "$STOCK_GBL")" && pwd)/$(basename "$STOCK_GBL"):/stock.gbl:ro"); fi
docker run --rm --platform linux/arm/v7 -v "$REPO":/repo:ro -v "$PQV":/pqv:ro ${extra[@]+"${extra[@]}"} "$IMAGE" \
  bash /repo/frames/aqara-s1-plus/tools/radio/test/shell-tests.sh
