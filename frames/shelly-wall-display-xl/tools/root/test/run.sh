#!/usr/bin/env bash
# Off-device tests of the Shelly Wall Display XL's root side: the frame agent (glassworks_agent.sh) and the update
# service (glassworks_update.sh), run under a POSIX shell with mocks for init's properties, PackageManager,
# `settings`, `cmd overlay`, iptables and the rest. Nothing here talks to a panel; everything it writes is under a temp
# dir it removes.
#
#   frames/shelly-wall-display-xl/tools/root/test/run.sh            # mksh when installed (Android's shell), else dash
#   SH=/bin/dash frames/shelly-wall-display-xl/tools/root/test/run.sh
#
# The scripts run as /system/bin/sh (mksh) on the panel: they use nothing mksh lacks, and these tests run them under a
# plain POSIX shell to keep bash-only syntax out. The init side (.rc) can't be tested off-device (Hard rule 5).
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
if [ -z "${SH:-}" ]; then
  for s in mksh dash sh; do if command -v "$s" >/dev/null; then SH=$(command -v "$s"); break; fi; done
fi
export SH
exec bash "$HERE/shell-tests.sh"
