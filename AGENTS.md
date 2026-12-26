# Agent guide: Glassworks

Area notes: [`frames/aqara-s1-plus/android/AGENTS.md`](frames/aqara-s1-plus/android/AGENTS.md), [`frames/aqara-s1-plus/tools/AGENTS.md`](frames/aqara-s1-plus/tools/AGENTS.md), [`kiln/AGENTS.md`](kiln/AGENTS.md), [`site/AGENTS.md`](site/AGENTS.md).

## Principles

HA is the brain, ESPHome is the wire, the dashboard is the UI, and nothing gets installed in HA. Check [`docs/principles.md`](docs/principles.md) and [`pane-api/src/main/java/dev/glassworks/README.md#what-makes-a-pane`](pane-api/src/main/java/dev/glassworks/README.md#what-makes-a-pane) before building a feature; push back if a request conflicts.

## Hard rules

1. **Never brick hardware; always keep a way back.** Read first, back up and hash partitions before writing, verify writes by read-back, and prefer RAM-only paths (`FEL`, `fastboot boot`). Only maintainer-approved exception: stock lululemon Mirror in-place restore (fastboot lacks read-back and restore resets adb trust), verified exhaustively pre-write in `kiln/packages/kiln-core/src/restore.ts`.
2. **No secrets or device-unique values anywhere** (commits, logs, PRs, screenshots, fixtures): HA tokens, API keys, Wi-Fi passwords/SSIDs, Thread datasets/keys, serials, MACs, EUI64s, PAN IDs, vbmeta hashes. Use RFC 5737 (`192.0.2.x`), `homeassistant.local`, and fictional network names.
3. **No GPL payloads shipped by us.** Download Magisk by hash; never vendor it. Only maintainer-approved exception: `desugar_jdk_libs` (GPL-2.0 + Classpath exception) in legacy Android 6–7 APKs and Vitro's unreleased debug test app (`:vitro-test`). Record new dependency licenses in `THIRD-PARTY-NOTICES.md` and `LICENSES/`.
4. **Boot patch, root helper, radio, or `frames/aqara-s1-plus/tools/root` changes require real-panel verification before merge.** Say so in the PR.
5. **Shared dev panel etiquette:** check installed version and radio mode before modifying it, and restore it afterward.

## Process & voice

- **Agent time:** Run related tests together (one Gradle task with repeated `--tests` filters). Check that every requested class ran. For long jobs, keep the command's handle and wait for completion while doing independent work. Use PR notifications when available. Avoid sleep-and-check loops and detached `tail -f | grep` pipelines, which can outlive the agent.
- **PRs:** Attach before/after screenshots (`gh pr ... --attach`) for UI changes (panel screencap, `*Mockups*`, or Kiln `?demo=`). Don't edit `CHANGELOG.md` or `frames/generic-android/CHANGELOG.md`. For a user-visible change, put the entry on a `Changelog:` line in the PR body: the section (`Added`/`Changed`/`Fixed`), the target (`root`, `generic-android`, or both), a **bold one-line summary** and a sentence on what users see. For example: `Changelog: Fixed (root + generic-android): **Vitro keeps card defaults when YAML options are blank.** Cards no longer lose their default color.` Otherwise write `Changelog: none`. A daily bundle PR copies the merged entries under **[Unreleased]**.
- **Hardware research:** Document probes—including dead ends, commands, redacted logs, and confidence (`verified`/`read`/`untested`)—in the same PR using [`docs/research/TEMPLATE.md`](docs/research/TEMPLATE.md).
- **Copy:** Clear, conversational American English; honest about beta/experimental status.
