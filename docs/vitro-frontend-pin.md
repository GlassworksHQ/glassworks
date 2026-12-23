# Moving Vitro’s Home Assistant frontend pin

Use one planned PR for a release. Record the current and candidate frontend builds, the HA core releases that ship them, the source report, affected case IDs, comparison results and links to the surface issues. A newer frontend tag alone is enough for a dry run. It does not select a new release for users.

## 1. Find the card sources that changed

Run from the Glassworks root with Node.js 24 or newer. Use a checkout of [home-assistant/frontend](https://github.com/home-assistant/frontend) with both tags and the history between them. A partial clone can fetch translation blobs on demand. The single-tag clones cached by the branch generator usually lack that history.

```sh
p=tools/vitro-parity
old=$(python3 "$p/frontend_pin.py" --version)
new=20261125.6                 # replace with the candidate build
src=../ha-frontend
git clone --filter=blob:none --no-checkout https://github.com/home-assistant/frontend.git "$src"  # once
git -C "$src" fetch --tags origin
node "$p/frontend-diff.mjs" "$src" "$old" "$new" > frontend-report.md
node "$p/frontend-diff.mjs" "$src" "$old" "$new" --json > frontend-report.json
```

The tool also accepts commit IDs. It requires an ancestor relationship. If a shallow clone is missing history, fetch it before comparing. A patch release cut from a different branch needs its own base. Verify the base against `branches.json` and the candidate against the wheel release before acting.

Read **Card sources** first. The file list is the net diff, including deletions. The commit list includes intervening changes outside Vitro’s scope and changes later reverted. Each file links to commits touching that path. The tool watches shared components, `src/common/`, `src/state-control/` and `src/mixins/`, plus every frontend file in the branch table. A newly extracted helper can appear as unmapped before Vitro names it.

The mapping uses branch source paths, HA element names, file names and source directories in Kotlin, and the card, row, feature, view, panel and More Info configs in the corpus. For a helper without a direct target it looks one Kotlin caller up. The JSON gives all candidate cases and the intersection of HA’s recorded config reads with the native options. The Markdown shows up to six case IDs per file. A target match says nothing about which state or width exercises a changed branch. Check the diff and fixtures. A generated name, new helper or different spelling can hide a port. For **unmapped**, follow the HA imports and search the Kotlin code for the parent component or function. Record either the owning surface or why the change is web-only. Check English changes against the keys Vitro reads, including the dynamic keys in `lib/localekeys.mjs`.

## 2. Prepare the candidate

Check each [reference patch](../tools/vitro-parity/oracle-patches/README.md) against the release each case will use. Cases with an explicit `ha` keep their own pin even during a full refresh. Remove `fixture.oracle_patch` and recapture on stock HA only for cases moving to a release with the fix. Keep the definition and declarations for older affected cases. Delete a definition only after its last user moves off it. If a fix is still needed, review the candidate source and chunk hashes and recapture with the matching definition. Check the patch ID and digest on each release's references.

Use the [parity harness setup](../tools/vitro-parity/README.md) on a host that passes the capture environment check. Keep reports outside the commit. In `frontend_pin.py`, add the candidate to `RELEASES` with the frontend wheel SHA-256 and matching HA core version. Check core’s dependency on that exact frontend build. Add core’s wheel URL directory and SHA-256 to `hacore.py` under `WHEELS`. Use the published PyPI digests and verify the downloads. Keep the old entries. For a patch in the same month give the candidate a distinct release key while comparing. Leave Clarity’s independent pin alone.

```sh
export GW_VITRO_PARITY_HA="$release"   # the candidate RELEASES key
python3 "$p/frontend_pin.py"
python3 "$p/hacore.py"
node "$p/locale-data.mjs"
node "$p/locale-data.mjs" --ranges-firefox    # FIREFOX=<path>, the GeckoView pin's major version
node "$p/locale-data.mjs" --formats-firefox
node "$p/branches.mjs" fetch
node "$p/branches.mjs"
python3 "$p/sweep.py"
./gradlew --max-workers=2 :engine-vitro:testDebugUnitTest --tests '*ParityRoutesDumpTest*' -PvitroParityRoutes=/tmp/routes.json
python3 "$p/sweep.py" --routes /tmp/routes.json
```

Review core’s retained attributes, languages and strings, branch changes, `ha-reads.json`, the site manifest and sweep cases. Account for new fields in the native options and keep the site’s native declaration in sync. Add missing fixture coverage for changed branches.

Check each [copied upstream quirk](research/vitro-upstream-bugs.md) against the candidate tag. A fix merged on HA's development branch may still be absent from that release. For each fix the candidate includes, write a failing regression test for the corrected behavior, remove Vitro's copy of the quirk and add the affected parity case to the recapture list in step 3. Update the table with the release and case ID.

## 3. Capture the affected cases

Set `cases` to reviewed comma-separated IDs. Use a scratch checkout to try the candidate as `DEFAULT` for unmarked cases. The capture script selects each case’s explicit `ha` or the default. The environment variable alone does not retarget unmarked cases. If shared inputs change, first run a full `"$p/run.sh" --refresh` there. This retains recorded capture revisions except that legacy revision 1 advances to 2. Review the shared changes before migrating any individual case.

```sh
"$p/run.sh" --refresh --cases "$cases" --capture-env 3
```

Use env 3 for new references. For existing cases, compare GeckoView first and get maintainer agreement on the affected set before an explicit migration. Keep unrelated revisions intact. Check the recorded frontend, capture revision, image hashes and the diff stat. A case with `"ha": "2026.11"` keeps its original release and fixtures. Refresh it separately only when needed, with `"$p/run.sh" --refresh --ha 2026.11 --cases "$old_cases"`. Never relabel an old reference to make it current.

## 4. Compare the results

```sh
"$p/run.sh" --cases "$cases"
"$p/device.sh" --cases "$cases"
```

Compare HA and Vitro on S1, tablet and Mirror, in both themes where applicable. Inspect all four device widths, including geometry and text positions. Document host-only surfaces. Separate reference errors from native bugs. Keep the thresholds, baselines, known failures and skip lists unchanged.

## 5. Group the work

File one issue per changed native surface, linking the HA PRs, affected cases, measurements and missing branches. Link existing work such as [tile names](https://github.com/GlassworksHQ/glassworks/issues/1914) and [formatDuration](https://github.com/GlassworksHQ/glassworks/issues/1761). Group related shared helpers with their consumer. Record reviewed web-only changes in the report.

## 6. Port and verify

For each delta, reproduce it with a failing test, implement the pinned behavior, then mutate the fix to prove the test catches a regression. Rerun the affected classes and both comparisons. Include the before and after evidence and the exact builds in the PR.

## 7. Move the default

The maintainer decides whether to wait when a release has unresolved native differences, unreliable references or unclear ownership. List the blockers and their consequences. Keep the shipped default in place until that decision.

Once accepted, set `DEFAULT` to the candidate key in the pin PR, unset `GW_VITRO_PARITY_HA`, reproduce the generated files and full refresh, and repeat the approved env 3 captures.

Commit every reference the full refresh rewrote, including those whose only change is the `haVersion` stamp. `checkRefProvenance` (corpus-guard.test.mjs) accepts only the versions `RELEASES` pins, so a reference left at the old stamp fails once the old build is gone. A recapture that comes out identical at the new build is a capture of it. Commit the references in three groups, and give each count in the PR body:

- **Pixel-changed:** the PNG differs. Pixel-diff each one, and file an issue for any visible non-text difference outside the intended changes.
- **JSON-only:** the PNG is byte-identical, but a field other than `haVersion` changed (slots, texts, states, display).
- **Stamp-only:** only `haVersion` changed. Show that each one's JSON without `haVersion` equals the committed one and its PNG is byte-identical, and give that check's summary in the body.

A full refresh holds every capture until the last one succeeds. To refresh in chunks that let other jobs use the host between them, use a scratch worktree and delete its `refs/shared.json` first. The first chunk writes the new one, and later chunks compare against it. Then check `staleAssets` yourself, since only a single full run removes assets no reference uses. Capture cases whose harness behavior is changing on main (a hold or a wait) after merging main, and recapture any case whose reference main changed during the run.

Run `node tools/vitro-parity/locale-data.mjs --check`, `node tools/vitro-parity/branches.mjs --check` and `python3 tools/vitro-parity/sweep.py --check`. Run the scripts tests, full host parity, the device shards and the filtered engine-vitro test shard from `.github/workflows/pr.yml`. Check that explicitly older cases still use their original pins. Attach the report and remaining issue links for review.
