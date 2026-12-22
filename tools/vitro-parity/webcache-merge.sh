#!/usr/bin/env bash
# Merges the web render caches the parity shards wrote (one directory each) into one directory, for one Actions cache
# entry. For CI: pr.yml's vitro-parity-web-cache, and vitro-web-cache.yml, which does it again from a finished run.
#
# Usage: webcache-merge.sh <directory of shard directories> <output directory>
# Prints "Merged <screens> cached web screen(s) (<size>)." and, in a workflow, writes `count=<screens>` to GITHUB_OUTPUT.
# Touches: moves the shards' *.png and *.json into the output directory, and nothing else.
set -euo pipefail

if [ $# -ne 2 ]; then
  echo "usage: $0 <directory of shard directories> <output directory>" >&2
  exit 2
fi
parts=$1
out=$2
mkdir -p "$out"
for d in "$parts"/*/; do
  [ -d "$d" ] || continue
  find "$d" -maxdepth 1 -type f \( -name '*.png' -o -name '*.json' \) -exec mv -f -t "$out" {} +
done
count=$(find "$out" -maxdepth 1 -type f -name '*.json' | wc -l | tr -d ' ')
echo "Merged $count cached web screen(s) ($(du -sh "$out" | cut -f1))."
if [ -n "${GITHUB_OUTPUT:-}" ]; then echo "count=$count" >> "$GITHUB_OUTPUT"; fi
