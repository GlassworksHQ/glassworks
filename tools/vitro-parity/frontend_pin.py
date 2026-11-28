"""The Home Assistant frontend the Vitro parity harness draws its references with (MIT; the frontend
itself is Apache-2.0).

Vitro follows the HA release it ships after, so the harness pins that release's frontend here,
apart from Clarity's (tools/perf/hafrontend.py), whose grades must stay comparable. The wheel is
fetched and checked by SHA-256 with Clarity's code, into the same cache (~/.cache/glassworks-perf).
Nothing in it is executed on this computer; its files are only served to headless Chromium.

  python3 tools/vitro-parity/frontend_pin.py   # fetch and check it, print where it is

Moving the pin: set VERSION and SHA256 (PyPI's `home-assistant-frontend`), HA_VERSION in fakehome.py
and hacore.py's wheel to the core release that requires it, then follow the README's refresh.
"""
import os
import sys

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "perf"))
import hafrontend as _clarity  # noqa: E402

# HA 2026.12's frontend (the 2026.12.0b2 beta requires it).
VERSION = "20261125.1"
SHA256 = "56292fc59343a1e15e0eae2502c5443975f66ab085b12e7c0d68e3e72429df89"
LICENSE = "Apache-2.0"


def root():
    """The unpacked `hass_frontend` directory of the harness's build."""
    return _clarity.root(VERSION, SHA256)


if __name__ == "__main__":
    print(root())
    sys.exit(0)
