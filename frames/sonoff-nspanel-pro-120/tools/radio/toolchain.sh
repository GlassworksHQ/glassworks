#!/usr/bin/env bash
# Gets what the arm64 radio files are built with: the packages of packages.lock into DIR, each checked by hash, and Alpine's
# own compiler image, whose name it prints. README.md says why these, and what to do when one is gone.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
dir=${1:?directory}
digest=sha256:6c0c3a1f46552d1dfee2e01998125992dd9aebdc66845747546ab4de68982a2b
gone() {
  echo "The radio build's toolchain can't be had: $1" >&2
  echo "The arm64 radio files weren't built or compared. See frames/sonoff-nspanel-pro-120/tools/radio/README.md." >&2
  if [ -n "${GITHUB_ACTIONS:-}" ]; then echo "::error title=Radio toolchain can't be had::$1" >&2; fi
  exit 1
}

mkdir -p "$dir"
sha() { shasum -a 256 "$1" | cut -d' ' -f1; }
while read -r want name || [ -n "${want:-}" ]; do
  case $want in '' | '#'*) continue ;; esac
  if [ -f "$dir/$name" ] && [ "$(sha "$dir/$name")" = "$want" ]; then continue; fi
  code=$(curl -sSL --retry 3 -o "$dir/$name.part" -w '%{http_code}' "https://dl-cdn.alpinelinux.org/alpine/v3.22/main/aarch64/$name") || code="no answer"
  case $code in
    200) ;;
    404) gone "Alpine no longer has $name." ;;
    *) gone "$name couldn't be downloaded ($code)." ;;
  esac
  got=$(sha "$dir/$name.part")
  [ "$got" = "$want" ] || gone "Alpine's $name is another file now: its SHA-256 is $got, not $want."
  mv "$dir/$name.part" "$dir/$name"
done <"$here/packages.lock"
# The build installs all that's in DIR.
listed=$(grep -cE '^[0-9a-f]{64} ' "$here/packages.lock") || true
got=$(find "$dir" -name '*.apk' | wc -l)
[ "$got" -eq "$listed" ] && [ "$listed" -gt 0 ] || gone "there are $((got)) packages in $dir, and packages.lock names $listed."

if [ -n "${RADIO_IMAGE:-}" ]; then
  echo "Building with RADIO_IMAGE=$RADIO_IMAGE instead of the pinned image." >&2
  echo "$RADIO_IMAGE"
  exit
fi
for image in "mirror.gcr.io/alpinelinux/build-base@$digest" "docker.io/alpinelinux/build-base@$digest"; do
  if docker image inspect "$image" >/dev/null 2>&1 || docker pull -q --platform linux/arm64 "$image" >&2; then echo "$image"; exit; fi
done
gone "neither Google's mirror nor Docker Hub gave the image alpinelinux/build-base@$digest."
