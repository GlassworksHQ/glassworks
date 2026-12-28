#!/usr/bin/env bash
set -eo pipefail
# Passes the selection on. A pull request that proves an older set of stored pictures still fits its key
# (lib/keptset.mjs) also draws the day's sample of screens.
with_sample() {
  if [ "${PROVE:-}" != true ] || [ "${fresh:-0}" = 1 ]; then cat; return; fi
  local cases="$RUNNER_TEMP/kept-sample.txt" with="$RUNNER_TEMP/with-sample.json"
  node tools/vitro-parity/lib/keptset.mjs sample "$cases" > "$with" || return 1
  sed -i '/^mode=/d; /^cases=/d' "$1" || return 1
  jq -r '"mode=\(.mode)\ncases=\(if .mode == "full" then "" else (.cases | join(",")) end)"' "$with" >> "$1" || return 1
  echo "kept_sample=$(cat "$cases")" >> "$1"
  echo "**The day's sample of $(tr ',' '\n' < "$cases" | wc -l) case(s)** is drawn too, to check the stored pictures of Home Assistant's page." >> "$2"
  cat "$with"
}

plan() {
  # Publish the selection only with a complete matrix. A failed selection retries from scratch.
  local out="$RUNNER_TEMP/select.out" summary="$RUNNER_TEMP/select.md" matrix="$RUNNER_TEMP/matrix.json"
  local -a matrix_args=(--matrix)
  if [ "${WARM_CACHE:-0}" = 1 ]; then
    matrix_args+=(--max-shards "${WARM_PR_MAX_SHARDS:-16}")
  fi
  : > "$out" && : > "$summary" || return 1
  python3 tools/vitro-parity/affected.py "$@" --json --github-output "$out" --summary "$summary" | with_sample "$out" "$summary" |
    timeout 60s node tools/vitro-parity/plan-screens.mjs "${matrix_args[@]}" > "$matrix" || return 1
  jq -esr --arg mode "$(sed -n 's/^mode=//p' "$out")" '
    select(length == 1) | .[0] |
    select((.sizes | type) == "array" and (.seconds | type) == "array") |
    (.sizes | length) as $n |
    select((.seconds | length) == $n and (($n == 0) == ($mode == "skip"))) |
    select(all(.sizes[], .seconds[]; type == "number" and . > 0 and floor == .)) |
    "shards=\([range($n)])\ncount=\($n)\nbig=\($n >= 10)"' "$matrix" >> "$out" || return 1
  jq -r 'select(.sizes | length > 0) |
    "**\(.sizes | add) planned screen(s) in \(.sizes | length) shard(s)**",
    "- Screens per shard: \(.sizes | join(", "))",
    "- Estimated draw seconds: \(.seconds | join(", "))"' "$matrix" >> "$summary" || return 1
  cat "$summary" >> "$GITHUB_STEP_SUMMARY" && cat "$out" >> "$GITHUB_OUTPUT"
}

full() {
  if ! plan --full "$1"; then
    # Leave the outputs empty so the workflow's emergency matrix draws everything.
    echo "::warning title=Device parity::Full screen planning failed. Using the emergency full-corpus matrix."
  fi
}

base=HEAD^1
set --
if [ "$EVENT" = pull_request ]; then
  # The labels as they are now. The event's own list may still have one that was just taken off, so it counts only when
  # GitHub doesn't answer: no labels is an answer.
  labels=$(gh api "repos/$REPO/issues/$PR/labels" -q '.[].name' 2>/dev/null | paste -sd, -) || labels=$LABELS
  case ",$labels," in
    *,device-full,*) set -- --full-label; full_wanted=1 ;;
    *) set -- --pr-no-full ;;
  esac
  # `device-fresh`: Home Assistant's page is drawn afresh on every screen (lib/reusecheck.mjs asks for it when the
  # stored pictures are out of date), with the shards of a cold run.
  case ",$labels," in
    *,device-fresh,*) echo "web_fresh=true" >> "$GITHUB_OUTPUT"; fresh=1 ;;
  esac
  # Cap warm PR runs (e.g. device-full or large affected sets) to cut startup/boot overhead when there are stored pictures
  # to read (WEB_SET, lib/keptset.mjs); stay uncapped when cold, or when the run draws them all to check the set, so shards
  # do not hit the 50-minute timeout.
  if [ -n "${WEB_SET:-}" ] && [ "${fresh:-0}" = 0 ] && [ "${PROVE:-}" != true ]; then WARM_CACHE=1; fi
elif [ "$EVENT" = push ]; then
  # On pushes to main/exp/vitro, draw only the cases changed since the last non-cancelled push run
  # (or BEFORE) instead of the whole corpus on every merge; the nightly schedule draws the full corpus.
  prev=$(gh api "repos/$REPO/actions/workflows/pr.yml/runs?branch=$BRANCH&event=push&status=completed&per_page=30" \
    -q '[.workflow_runs[] | select(.conclusion == "success" or .conclusion == "failure")][0].head_sha // ""' 2>/dev/null || true)
  if [ -n "$prev" ] && git fetch -q --depth=1 origin "$prev" 2>/dev/null; then
    base=$(git rev-parse FETCH_HEAD)
  elif [ -n "$BEFORE" ] && git fetch -q --depth=1 origin "$BEFORE" 2>/dev/null; then
    base=$(git rev-parse FETCH_HEAD)
  else
    full "no base commit for push"
    exit 0
  fi
elif [ "$EVENT" = workflow_dispatch ] && [ -n "$DISPATCH_BASE" ] && git fetch -q --depth=1 origin "$DISPATCH_BASE" 2>/dev/null; then
  base=$(git rev-parse FETCH_HEAD)
else
  full "a $EVENT run"
  exit 0
fi
if ! plan --base "$base" --head HEAD "$@"; then
  if [ "$EVENT" = pull_request ] && [ "${full_wanted:-0}" != 1 ]; then
    echo "::error title=Device parity::the case selection failed on this pull request; re-run failed jobs instead of drawing the whole corpus"
    exit 1
  fi
  echo "::warning title=Device parity::the case selection failed: the whole corpus runs"
  full "case selection failed"
fi
