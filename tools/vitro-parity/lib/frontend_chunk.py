"""Find and print a single JS chunk from the pinned HA frontend matching all given marker substrings.

Shared by tools/vitro-parity/fullcalendar-locales.mjs and tools/vitro-parity/fullcalendar-pack-oracle.mjs so both read
the pinned frontend through frontend_pin.py without duplicating directory scans.

  python3 tools/vitro-parity/lib/frontend_chunk.py <marker1> [<marker2> ...]
"""
from pathlib import Path
import sys

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import frontend_pin  # noqa: E402


def main():
    if frontend_pin.unpinned():
        raise SystemExit("GW_PERF_FRONTEND is set: frontend_chunk.py reads the pinned frontend only; unset it")
    markers = sys.argv[1:]
    if not markers:
        raise SystemExit("usage: frontend_chunk.py <marker1> [<marker2> ...]")
    latest = Path(frontend_pin.root()) / "frontend_latest"
    matches = []
    for path in sorted(latest.glob("*.js")):
        text = path.read_text(encoding="utf-8")
        if all(marker in text for marker in markers):
            matches.append(text)
    if len(matches) != 1:
        raise SystemExit(f"expected one chunk matching {markers!r} in {latest}, found {len(matches)}")
    sys.stdout.write(matches[0])


if __name__ == "__main__":
    main()
