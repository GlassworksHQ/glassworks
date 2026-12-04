#!/usr/bin/env bash
# Off-device tests of the shared frame-agent core (glassworks_loader.sh, glassworks_update.sh,
# glassworks_firstboot.sh, glassworks_agent_lib.sh) under a POSIX shell (mksh when installed, else
# dash/sh) with mocks for Android properties, PackageManager, settings, iptables, cmd overlay, etc.
# Nothing here touches a device; all scratch files live in a temporary directory cleaned up per case.
#
#   frame-agent/test/run.sh
#   SH=/bin/dash frame-agent/test/run.sh
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
if [ -z "${SH:-}" ]; then
  for s in mksh dash sh; do if command -v "$s" >/dev/null; then SH=$(command -v "$s"); break; fi; done
fi
export SH
exec bash "$HERE/shell-tests.sh"
