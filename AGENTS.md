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

## Sharing build capacity

- Start with the affected test class or workspace. For example, run `./gradlew :pane-timers:testDebugUnitTest --tests '*TimerBoardTest'` or `npm test -w site -- src/lib/docs/render.test.ts`. Broaden coverage before handoff. Give one agent the integration run and share its result across agents on the same revision.
- On a shared host, check available memory on the host as well as inside WSL. If another build is using the available RAM, queue the next heavy command and use the wait for review. Keep other sessions' daemons and emulators running.
- On METIS use Ubuntu-24.04 and the [device parity lock](tools/vitro-parity/README.md#device-parity-on-metis-before-you-push) for standalone heavy commands. For example, `flock /tmp/gw-heavy.lock ./gradlew --no-daemon --max-workers=2 :pane-timers:testDebugUnitTest`. For a large npm suite use `flock /tmp/gw-heavy.lock npm test -w site`. Hold the lock only for the command. Pass `GRADLE_LOCK=/tmp/gw-heavy.lock GRADLE_NO_DAEMON=1` to `device.sh` directly. An outer lock would deadlock its Gradle steps.
- A reduced worker count changes test scheduling. Reproduce timing or memory failures with the CI job's settings on an idle runner before drawing conclusions.

## Process & voice

- **PRs:** Attach before/after screenshots (`gh pr ... --attach`) for UI changes (panel screencap, `*Mockups*`, or Kiln `?demo=`). Don't edit `CHANGELOG.md` or `frames/generic-android/CHANGELOG.md`. For a user-visible change, put the entry on a `Changelog:` line in the PR body: the section (`Added`/`Changed`/`Fixed`), the target (`root`, `generic-android`, or both), a **bold one-line summary** and a sentence on what users see. For example: `Changelog: Fixed (root + generic-android): **Vitro keeps card defaults when YAML options are blank.** Cards no longer lose their default color.` Otherwise write `Changelog: none`. A daily bundle PR copies the merged entries under **[Unreleased]**.
- **Hardware research:** Document probes—including dead ends, commands, redacted logs, and confidence (`verified`/`read`/`untested`)—in the same PR using [`docs/research/TEMPLATE.md`](docs/research/TEMPLATE.md).
- **Copy:** Clear, conversational American English; honest about beta/experimental status.
