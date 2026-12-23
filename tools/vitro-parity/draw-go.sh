#!/usr/bin/env bash
# Whether a pull request's big device draw may start: pr.yml's vitro-parity-go, after the `app` check. With `head`, only
# whether this run's head is still the pull request's: a shard that is re-run, which keeps the gate's earlier yes.
# Reads the pull request's labels as they are now, so a label added after the run started counts on a rerun, and its
# head: a rerun isn't cancelled by a newer push (pr.yml's `concurrency`), and must not draw a head that's gone.
# Environment: APP (the app check's result), APP_NEEDED (changes.py's `app`), COUNT (shards; empty when the planner
# failed), HEAD_SHA (the head this run checks), PR, REPO, GH_TOKEN. Changes nothing.
set -eo pipefail
shards="${COUNT:-all} shards"
# A head it can't read counts as the current one. This only saves runner time, no result depends on it, and stopping a
# good pull request's draw for an API that didn't answer would cost more than one draw too many.
head=$(gh api "repos/$REPO/pulls/$PR" -q .head.sha) || head=
if [ -n "$head" ] && [ "$head" != "$HEAD_SHA" ]; then
  echo "::error title=Pictures not drawn::Gate: the pull request has a newer push, so $shards didn't start for this one."
  exit 1
fi
[ "${1:-}" != head ] || exit 0
if [ "$APP" = success ] || { [ "$APP" = skipped ] && [ "$APP_NEEDED" = false ]; }; then
  echo "The app tests are green (or this change needs none): drawing $shards."
  exit 0
fi
labels=$(gh api "repos/$REPO/issues/$PR/labels" -q '.[].name') || labels=
if grep -qx device-draw-anyway <<< "$labels"; then
  echo "::warning title=Device parity::The app check is '$APP', and the device-draw-anyway label is set: drawing $shards anyway."
  exit 0
fi
# "Gate: " marks this as a gate for tools/ci/rerun_flakes.py.
echo "::error title=Pictures not drawn::Gate: the app check is '$APP', so $shards didn't start and no picture was compared. Fix or re-run the failed app tests (Re-run failed jobs starts the draw too). If that red isn't this change's, add the device-draw-anyway label, say so in the pull request, and re-run the failed jobs."
exit 1
