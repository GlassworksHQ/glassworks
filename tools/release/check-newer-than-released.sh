#!/usr/bin/env bash
# Fails unless <version> is higher than the last GitHub release of one release line (tags <line>-vX.Y.Z; the S1 app's
# line, aqara-s1-plus, also its plain vX.Y.Z tags; a frame, frames/<id>, its frames/<id>/vX.Y.Z tags). An installed app
# only offers a newer version, Android refuses a lower versionCode, and panels refuse a lower frame version for good.
# A beta (1.1.0-beta.1) counts as a version of its line: 1.1.0 is higher than it, 1.0.10 isn't.
# Read-only: lists the repo's releases with gh (GH_TOKEN, any read token). The Release workflow runs it in its plan,
# and again just before it publishes, under one lock, so two runs can't publish one line out of order.
#   tools/release/check-newer-than-released.sh generic-android 1.2.3 [owner/repo]
#   tools/release/check-newer-than-released.sh frames/aqara-s1-plus 1.0.0
set -euo pipefail
line="${1:?release line, e.g. generic-android}" version="${2:?version, e.g. 1.2.3}"
repo="${3:-${GITHUB_REPOSITORY:?owner/repo}}"
# Published releases and pre-releases (betas, #605): devices on the Beta channel take a pre-release, so a stable must
# be higher than the last beta too. A draft hasn't reached any device.
tags="$(gh release list --repo "$repo" --limit 1000 --exclude-drafts --json tagName --jq '.[].tagName')"
# SemVer precedence (1.1.0-beta.2 < 1.1.0), and for an app line a higher versionCode too: tools/release/appversion.py.
printf '%s\n' "$tags" | python3 "$(dirname "$0")/appversion.py" newer "$line" "$version"
