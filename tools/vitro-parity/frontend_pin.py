"""The Home Assistant release the Vitro parity harness draws its references with (MIT; HA's frontend and core are
Apache-2.0).

Vitro follows the HA release it ships after, so the harness pins that release's frontend here, apart from Clarity's
(tools/perf/hafrontend.py), whose grades must stay comparable. Older releases stay reproducible: a few corpus cases
(`"ha": "2026.11"`) keep references from an older HA, captured with that release's pin (capture.mjs --ha 2026.11).
GW_VITRO_PARITY_HA selects the release for the fake HA and the tools; DEFAULT is the corpus's own. A wheel is fetched
and checked by SHA-256 with Clarity's code, into the same cache (~/.cache/glassworks-perf). Nothing in it is
executed on this computer; its files are only served to headless Chromium.

  python3 tools/vitro-parity/frontend_pin.py             # fetch and check the selected release's frontend, print where it is
  python3 tools/vitro-parity/frontend_pin.py --version   # the selected release's frontend build
  python3 tools/vitro-parity/frontend_pin.py --default   # the corpus's default release
  python3 tools/vitro-parity/frontend_pin.py --cached 2026.11   # where that release's is, or nothing: it never fetches

Moving the default: add the release below (PyPI's `home-assistant-frontend` and the `homeassistant` release that
requires it), run hacore.py and locale-data.mjs for it, set DEFAULT, then a full refresh.
"""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "perf"))
import hafrontend as _clarity  # noqa: E402

LICENSE = "Apache-2.0"

# release: (frontend build, its wheel's SHA-256, the HA core release the fake reports and takes texts and icons from)
RELEASES = {
    # The 2026.12 line's build HA 2026.12.4 requires (#5245).
    "2026.12": ("20261125.7", "2b39eb9d0d38b666a9b793fc3943f9da1437c30af509e4e266cc5beb0c4760c5", "2026.12.4"),
    # The 2026.11 line's last build, which HA 2026.11.3 requires (#2949).
    "2026.11": ("20261028.8", "6df9f0fd2c39d108ad7ce6cffae42f3ca421a226e3328f3dec1111515f44f06d", "2026.11.3"),
}
DEFAULT = "2026.12"


def release():
    """The selected release: GW_VITRO_PARITY_HA, else DEFAULT."""
    r = os.environ.get("GW_VITRO_PARITY_HA") or DEFAULT
    if r not in RELEASES:
        raise SystemExit(f"GW_VITRO_PARITY_HA={r}: not a pinned release ({', '.join(RELEASES)})")
    return r


VERSION, SHA256, HA_VERSION = RELEASES[release()]


def unpinned():
    """The frontend GW_PERF_FRONTEND points at instead of the pin (a test's stub), or None."""
    return os.environ.get("GW_PERF_FRONTEND") or None


def served_version():
    """What the fake serves: the pinned build, or a label that says it isn't one."""
    return f"unpinned ({unpinned()})" if unpinned() else VERSION


def root():
    """The unpacked `hass_frontend` directory of the selected release (GW_PERF_FRONTEND's stub in the tests)."""
    return _clarity.root(VERSION, SHA256)


def cached(name):
    """Release [name]'s unpacked `hass_frontend` when the cache has it, checked as [root] does, else None. Never fetches."""
    version, digest, _ = RELEASES.get(name, (None, None, None))
    if version is None:
        return None
    out = os.path.join(_clarity.CACHE, f"hass_frontend-{version}")
    try:
        with open(os.path.join(out, ".unpacked"), encoding="ascii") as f:
            found = f.read().strip() == digest
    except OSError:
        return None
    front = os.path.join(out, "hass_frontend")
    return front if found and os.path.isdir(front) else None


if __name__ == "__main__":
    if "--cached" in sys.argv:
        print(cached(sys.argv[sys.argv.index("--cached") + 1]) or "")
    elif "--version" in sys.argv:
        print(VERSION)
    elif "--default" in sys.argv:
        print(DEFAULT)
    else:
        if unpinned():
            raise SystemExit("GW_PERF_FRONTEND is set: the harness serves and labels its pinned frontend only; unset it")
        print(root())
    sys.exit(0)
