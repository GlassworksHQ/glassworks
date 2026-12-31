#!/usr/bin/env bash
# Builds, tests and checks shards as their authors would: each named folder of shards/, and a new shard from every template
# of the CLI (packages/shard-cli). The shard libraries must be in Maven local (./gradlew publishToMavenLocal). Run from the
# repo's root, by pr.yml (libs-publish):
#   tools/shards/build-all.sh scanner guestwifi …
# Two at a time. Each is a Gradle build of its own, and its output is printed whole when it's done.
set -euo pipefail
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

builds=()
for name in "$@"; do builds+=("shards/$name"); done
for template in $(node -p "require('fs').readdirSync('packages/shard-cli/template').filter((t) => t !== 'base').join(' ')"); do
  node packages/shard-cli/src/cli.ts new "$work/$template" --name "My $template" --id "my$template" --publisher Ada \
    --package "com.example.my$template" --template "$template" --local > /dev/null
  builds+=("$work/$template")
done

build() {
  local out="$1/build-all.log" code=0
  # Signed with a key made for this run.
  ./gradlew -p "$1" --no-daemon -Pglassworks.mavenLocal "-Pglassworks.shard.key=$KEY" testDebugUnitTest checkShard > "$out" 2>&1 || code=$?
  printf '::group::%s\n%s\n::endgroup::\n' "$1" "$(cat "$out")"
  rm -f "$out"
  [ "$code" = 0 ] || { echo "::error::$1 failed"; return 1; }
}
export -f build
export KEY="$work/shard.key"
# The first makes the key, alone: two would each make their own.
build "${builds[0]}"
printf '%s\n' "${builds[@]:1}" | xargs -P 2 -I{} bash -c 'build "$1"' _ {}
echo "${#builds[@]} shards built"

# Shard Studio as an author starts it, on the card template: its page is there, and pressing the button in "Home
# Assistant" puts a card on the screen, which takes the page's files, the panel's typeface and the shard's own code.
port=4747
./gradlew -p "$work/card" --no-daemon -Pglassworks.mavenLocal "-Pglassworks.studio.port=$port" shardStudio > "$work/studio.log" 2>&1 &
studio=$!
trap 'pkill -f "[s]hard.studio.config=$work" || true; wait "$studio" 2> /dev/null || true; rm -rf "$work"' EXIT
at="http://127.0.0.1:$port"
for _ in $(seq 1 150); do
  curl -sf "$at/state" 2> /dev/null | grep -q '"running":true' && break
  kill -0 "$studio" 2> /dev/null || break
  sleep 1
done
# No `grep -q`: it stops at the match, and under pipefail a curl that still writes then fails the check.
shows_the_card() {
  curl -sf "$at/" | grep '<title>Shard Studio</title>' > /dev/null &&
    curl -sf -H 'X-Shard-Studio: 1' -d '{"id":"shard_mycard_show"}' "$at/entity" | grep '"overlay":true' > /dev/null
}
if ! shows_the_card; then
  cat "$work/studio.log"
  curl -s "$at/log" || true
  echo "::error::Shard Studio didn't show the card template's card"
  exit 1
fi
echo "Shard Studio runs the card template"
