# @glassworks/gather

Local command-line runner for [Glassworks Gather](../../gather/README.md) hardware bring-up scripts and direct bench workflows.

Use it without a Gather login, room, or browser session — either to run a reviewed `/check` script offline or to drive a complete local bench bring-up on a panel plugged into your own computer (recon, read-twice verified backups, RAM-only trials, read-back-verified flashes, APK installs, verified Undo, and redacted research drafts).

## Quick start

Requires Node.js 22.15 or newer, plus whichever native device tools your panel uses (`adb`, `fastboot`, `rkdeveloptool`, `sunxi-fel`).

```sh
npx @glassworks/gather profiles
npx @glassworks/gather steps
npx @glassworks/gather plan quick --device "Example Panel"
npx @glassworks/gather run quick --device "Example Panel" --via adb --wait 10 --json --out quick.json
```

### Direct local bench workflow

```sh
npx @glassworks/gather bench init --session ./dumps/panel-bench --device "Example Panel"
npx @glassworks/gather bench step rockusb-gpt --session ./dumps/panel-bench
# Use BOOT_START and BOOT_SECTORS from the partition table above (never overwrite GPT/idbloader or U-Boot Copy B):
npx @glassworks/gather bench backup --session ./dumps/panel-bench --transport rockusb --target "BOOT_START BOOT_SECTORS" --name boot
npx @glassworks/gather bench flash --session ./dumps/panel-bench --transport rockusb --target "BOOT_START BOOT_SECTORS" --image ./boot-patched.img --confirm
npx @glassworks/gather bench restore --session ./dumps/panel-bench --backup boot-01 --confirm
npx @glassworks/gather research ./dumps/panel-bench/session.json --out draft.md
```

See the [Gather runner guide](../../gather/README.md#local-bring-up-runner) and the [bring-up playbook](../../docs/research/bringup.md) for the full command reference and safety rules.
