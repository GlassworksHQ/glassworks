#!/usr/bin/env bash
# Whether the draw at another density may start (vitro-parity-density.yml): not beside a nightly, a manual run of pr.yml
# or a big draw (10 shards or more), which need the same machines. It's red then, and says which run it is. It can't hold
# back one that starts later. Environment: REPO, GH_TOKEN. Changes nothing, and is red when GitHub doesn't answer.
set -eo pipefail
runs=
for status in in_progress queued waiting pending requested; do
  runs+=$(gh api "repos/$REPO/actions/workflows/pr.yml/runs?status=$status&per_page=100" -q '.workflow_runs[] | "\(.id) \(.event) \(.head_sha)"')$'\n'
done
# Pull requests about to start a full draw: their shards aren't listed before the app tests are green.
full=$(gh pr list --repo "$REPO" --label device-full --limit 100 --json headRefOid -q '.[].headRefOid')
busy=
while read -r id event sha; do
  [ -n "$id" ] || continue
  why=
  case $event in
    schedule) why='the nightly' ;;
    workflow_dispatch) why='a manual run' ;;
    *)
      if grep -qx "$sha" <<< "$full"; then
        why='a full draw (device-full)'
      else
        # Pages of 30: GitHub answers 502 to 100 jobs of a full draw at once.
        left=$(gh api --paginate "repos/$REPO/actions/runs/$id/jobs?per_page=30" -q '.jobs[] | select(.status != "completed") | .name')
        if grep -qE '^vitro-parity \([0-9]+ of [0-9]{2,}\)$' <<< "$left"; then why='a big draw'; fi
      fi ;;
  esac
  [ -z "$why" ] || busy+="$why (run $id), "
done < <(sort -u <<< "$runs")
if [ -n "$busy" ]; then
  echo "::error title=Not started::Still running: ${busy%, }. Start this again once that's done."
  exit 1
fi
echo "No nightly, manual run or big draw is running."
