# Download dashboard

`downloads.py` draws a one-page dashboard of APK downloads from the GitHub releases: totals, downloads by
version and release line, every app release, and a launch curve that compares versions at the same age.

```sh
tools/downloads/downloads.py --open
```

It needs the GitHub CLI (`gh`), signed in, and makes one paginated API call.

**What the numbers are.** GitHub's download count for `.apk` assets only (`.sha256` counts are inflated by Kiln's
builds). They include silent updates from existing panels, so they measure interest and reach, not unique
users. There's no telemetry behind them, on purpose.

**Snapshots.** GitHub only keeps running totals, so each run appends one line (per-release APK totals) to
`$XDG_STATE_HOME/glassworks/downloads.jsonl` (default `~/.local/state/glassworks/downloads.jsonl`), shared by
every worktree. The launch curve and the "same age" tile come from those snapshots, so run it on release and
launch days, or from cron:

```sh
0 */6 * * * /path/to/glassworks/tools/downloads/downloads.py --snapshot-only
```

Flags: `--out PATH` (default: a temp file), `--history PATH`, `--no-snapshot`, `--snapshot-only`.
