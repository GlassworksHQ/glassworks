#!/usr/bin/env bash
# Off-device tests of the lululemon Studio Mirror 1.1's root side: the frame agent (glassworks_agent.sh),
# frame hooks (glassworks_frame.sh), and update service (glassworks_update.sh), run under a POSIX shell
# with mocks for init properties, PackageManager, settings, cmd overlay, and iptables. Nothing talks to a
# panel; everything writes under a temp dir that is removed afterward.
#
#   frames/lululemon-mirror-1.1/tools/root/test/run.sh
#   SH=/bin/dash frames/lululemon-mirror-1.1/tools/root/test/run.sh
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
if [ -z "${SH:-}" ]; then
  for s in mksh dash sh; do if command -v "$s" >/dev/null; then SH=$(command -v "$s"); break; fi; done
fi
export SH
exec bash "$HERE/shell-tests.sh"
