#!/usr/bin/env python3
"""The community cards the parity harness's fake Home Assistant serves as Lovelace resources (MIT; each card keeps
its own licence, listed below and in THIRD-PARTY-NOTICES.md).

Each card is pinned by release and by the SHA-256 of every file it loads (cards.json, committed). The files
themselves are never committed: they are downloaded on first use into a cache outside the repo
(GW_PERF_CACHE, default ~/.cache/glassworks-perf/cards/<name>-<version>/) and refused when a hash differs. Nothing in
them runs on this computer; the fake only hands them to the browser, as HACS's `/hacsfiles/` does.

  python3 tools/vitro-parity/cards.py pin       # resolve CARDS' files and hash them into cards.json (network)
  python3 tools/vitro-parity/cards.py fetch     # download and check every pinned file into the cache

Touches: the network (GitHub releases and raw files), the cache folder, and, for `pin`, cards.json.
"""
import contextlib
import hashlib
import http.client
import json
import os
import secrets
import shutil
import subprocess
import sys
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request

try:
    import fcntl
except ImportError:
    fcntl = None

HERE = os.path.dirname(os.path.abspath(__file__))
PINS = os.path.join(HERE, "cards.json")
CACHE = os.path.join(os.environ.get("GW_PERF_CACHE") or os.path.join(os.path.expanduser("~"), ".cache", "glassworks-perf"), "cards")
ATTEMPTS = 3
RETRY_DELAY_S = 2.0
# What a server that is too busy (429 or 5xx) gets to recover, in seconds, each up to a fifth longer so that shards which
# started together don't come back together: "HTTP Error 503: Backend.max_conn reached" outlasted three tries in 6 s.
BUSY_DELAYS_S = (5.0, 15.0, 30.0, 60.0)

_LOCKS_GUARD = threading.Lock()
_PATH_LOCKS = {}


@contextlib.contextmanager
def _path_lock(target):
    """Synchronize card validation, deletion, and download across threads (and processes on POSIX)."""
    key = os.path.abspath(target)
    with _LOCKS_GUARD:
        tlock = _PATH_LOCKS.get(key)
        if tlock is None:
            tlock = threading.Lock()
            _PATH_LOCKS[key] = tlock
    with tlock:
        if fcntl is None:
            yield
            return
        lock_dir = os.path.join(CACHE, ".locks")
        os.makedirs(lock_dir, exist_ok=True)
        lock_path = os.path.join(lock_dir, hashlib.sha256(key.encode("utf-8")).hexdigest()[:16] + ".lock")
        with open(lock_path, "a+") as lf:
            fcntl.flock(lf.fileno(), fcntl.LOCK_EX)
            try:
                yield
            finally:
                fcntl.flock(lf.fileno(), fcntl.LOCK_UN)


def _build_http_opener():
    """HTTP(S)-only opener: omits FileHandler, FTPHandler, and DataHandler so non-HTTP schemes cannot open."""
    opener = urllib.request.OpenerDirector()
    for handler in (
        urllib.request.UnknownHandler(),
        urllib.request.HTTPHandler(),
        urllib.request.HTTPSHandler(),
        urllib.request.HTTPRedirectHandler(),
        urllib.request.HTTPDefaultErrorHandler(),
        urllib.request.HTTPErrorProcessor(),
    ):
        opener.add_handler(handler)
    return opener


_HTTP_OPENER = _build_http_opener()


def _require_http_url(url):
    scheme = urllib.parse.urlsplit(url).scheme.lower()
    if scheme not in ("http", "https"):
        raise ValueError(f"unsupported URL scheme: {url!r}")


def _new_part_file(dest):
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    with tempfile.NamedTemporaryFile(
        dir=os.path.dirname(dest),
        prefix=f".{os.path.basename(dest)}.",
        suffix=".part",
        delete=False,
    ) as tf:
        return tf.name

# name: the folder HACS would install it to (/hacsfiles/<name>/); main: the module the resource points at; files:
# the release's assets to keep (every asset whose name ends with one of `assets`), or `raw` files from the repo at
# the tag, for cards that publish no release asset (HACS takes those from the repo).
CARDS = [
    {"name": "lovelace-card-mod", "repo": "thomasloven/lovelace-card-mod", "tag": "v4.2.1", "license": "MIT",
     "main": "card-mod.js", "raw": ["card-mod.js"]},
    {"name": "lovelace-mushroom", "repo": "piitaya/lovelace-mushroom", "tag": "v5.3.0", "license": "Apache-2.0",
     "main": "mushroom.js", "assets": ["mushroom.js"]},
    {"name": "stack-in-card", "repo": "custom-cards/stack-in-card", "tag": "0.2.0", "license": "MIT",
     "main": "stack-in-card.js", "assets": ["stack-in-card.js"]},
    {"name": "lovelace-layout-card", "repo": "thomasloven/lovelace-layout-card", "tag": "v2.4.7", "license": "MIT",
     "main": "layout-card.js", "raw": ["layout-card.js"]},
    {"name": "lovelace-auto-entities", "repo": "thomasloven/lovelace-auto-entities", "tag": "v1.16.1", "license": "MIT",
     "main": "auto-entities.js", "raw": ["auto-entities.js"]},
    {"name": "slider-entity-row", "repo": "thomasloven/lovelace-slider-entity-row", "tag": "v17.5.0", "license": "MIT",
     "main": "slider-entity-row.js", "raw": ["slider-entity-row.js"]},
    {"name": "multiple-entity-row", "repo": "benct/lovelace-multiple-entity-row", "tag": "v4.13.1", "license": "MIT",
     "main": "multiple-entity-row.js", "assets": ["multiple-entity-row.js"]},
    {"name": "mini-graph-card", "repo": "kalkih/mini-graph-card", "tag": "v0.13.0", "license": "MIT",
     "main": "mini-graph-card-bundle.js", "assets": ["mini-graph-card-bundle.js"]},
    {"name": "mini-media-player", "repo": "kalkih/mini-media-player", "tag": "v1.16.12", "license": "MIT",
     "main": "mini-media-player-bundle.js", "assets": ["mini-media-player-bundle.js"]},
    {"name": "Bubble-Card", "repo": "Clooos/Bubble-Card", "tag": "v3.4.3", "license": "MIT",
     "main": "bubble-card.js", "assets": ["bubble-card.js", "bubble-pop-up-fix.js"]},
    {"name": "vertical-stack-in-card", "repo": "ofekashery/vertical-stack-in-card", "tag": "v1.1.4", "license": "MIT",
     "main": "vertical-stack-in-card.js", "assets": ["vertical-stack-in-card.js"]},
    {"name": "bar-card", "repo": "custom-cards/bar-card", "tag": "3.2.0", "license": "MIT",
     "main": "bar-card.js", "assets": ["bar-card.js"]},
    # Its module imports a chunk and loads its weather icons (Meteocons, MIT) next to itself: every .js and .svg.
    {"name": "clock-weather-card", "repo": "pkissling/clock-weather-card", "tag": "v3.1.0", "license": "MIT",
     "main": "clock-weather-card.js", "assets": [".js", ".svg"]},
    {"name": "modern-circular-gauge", "repo": "selvalt7/modern-circular-gauge", "tag": "v0.15.0", "license": "MIT",
     "main": "modern-circular-gauge.js", "assets": ["modern-circular-gauge.js"]},
    # The census's most used community card (docs/research/vitro-device-parity.md). Its bundle's dependencies are MIT,
    # BSD-3-Clause, ISC and Apache-2.0.
    {"name": "button-card", "repo": "custom-cards/button-card", "tag": "v7.1.1", "license": "MIT",
     "main": "button-card.js", "assets": ["button-card.js"]},
    # The census's next card, at the release HACS users run (maintainer's call, 2026-12-02). The card is MIT, but its
    # bundle includes ApexCharts 5.3.3, which is dual-licensed: a community licence, free for organizations under 2
    # million USD of revenue (the project's case), or a paid one. It only draws test references, in CI and on
    # developers' machines: downloaded into the cache, never committed, shipped in an app or redistributed.
    {"name": "apexcharts-card", "repo": "RomRider/apexcharts-card", "tag": "v2.2.3", "license": "MIT",
     "main": "apexcharts-card.js", "assets": ["apexcharts-card.js"]},
    {"name": "lovelace-horizon-card", "repo": "rejuvenate/lovelace-horizon-card", "tag": "v1.5.3", "license": "MIT",
     "main": "lovelace-horizon-card.js", "assets": ["lovelace-horizon-card.js"]},
    {"name": "simple-thermostat", "repo": "nervetattoo/simple-thermostat", "tag": "v2.5.0", "license": "MIT",
     "main": "simple-thermostat.js", "assets": ["simple-thermostat.js"]},
    # The tablet's blank island (#885). AGPL-3.0: downloaded into the cache for the harness only, never committed or
    # shipped in an app. On demand: served at /hacsfiles/ but not a Lovelace resource of the fake, so the other cases'
    # pages don't load it (it bundles its own Mushroom elements and wraps customElements.define).
    {"name": "better-thermostat-ui-card", "repo": "KartoffelToby/better-thermostat-ui-card", "tag": "3.4.0", "license": "AGPL-3.0",
     "main": "better-thermostat-ui-card.js", "assets": ["better-thermostat-ui-card.js"], "on_demand": True},
    # Popular island cards (docs/research/vitro-island-census.md), for island-check.mjs and island-probe.mjs: which of
    # HA's own elements each draws with. On demand, so no parity case's page loads them.
    {"name": "battery-state-card", "repo": "maxwroc/battery-state-card", "tag": "v4.3.0", "license": "MIT",
     "main": "battery-state-card.js", "assets": ["battery-state-card.js"], "on_demand": True},
    {"name": "scheduler-card", "repo": "nielsfaber/scheduler-card", "tag": "v4.0.20", "license": "Apache-2.0",
     "main": "scheduler-card.js", "assets": ["scheduler-card.js"], "on_demand": True},
    # Its editor chunks load only in HA's card editor, which neither probe opens.
    {"name": "calendar-card-pro", "repo": "alexpfau/calendar-card-pro", "tag": "v6.0.0", "license": "MIT",
     "main": "calendar-card-pro.js", "assets": ["calendar-card-pro.js"], "on_demand": True},
]


def _download_to(url, tmp):
    _require_http_url(url)
    os.makedirs(os.path.dirname(tmp), exist_ok=True)
    req = urllib.request.Request(url, headers={"User-Agent": "glassworks-vitro-parity"})
    expected_len = None
    written = 0
    try:
        with _HTTP_OPENER.open(req, timeout=120) as r, open(tmp, "wb") as f:
            cl = r.headers.get("Content-Length") if r.headers else None
            if cl is not None:
                try:
                    expected_len = int(cl)
                except ValueError:
                    expected_len = None
            while True:
                block = r.read(1 << 20)
                if not block:
                    break
                f.write(block)
                written += len(block)
    except urllib.error.URLError as e:
        # A Python without a CA store (python.org's macOS build before "Install Certificates"): curl has the system's.
        if "CERTIFICATE_VERIFY_FAILED" not in str(e) or not shutil.which("curl"):
            raise
        subprocess.run(["curl", "-fsSL", "--max-time", "300", "-o", tmp, url], check=True)
        return
    if expected_len is not None and written != expected_len:
        raise OSError(f"truncated download: got {written} of {expected_len} bytes")


def _download(url, dest):
    tmp = _new_part_file(dest)
    try:
        _download_to(url, tmp)
        os.replace(tmp, dest)
    except BaseException:
        try:
            os.remove(tmp)
        except FileNotFoundError:
            pass
        raise


def _sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def load():
    with open(PINS) as f:
        return json.load(f)["cards"]


def resources(pins=None):
    """The Lovelace resources an HA with these cards installed through HACS lists: one module per card, but for the
    cards pinned `on_demand` (served at /hacsfiles/ for a page that loads them itself, not a resource)."""
    pins = pins or load()
    return [{"id": c["name"], "type": "module", "url": f"/hacsfiles/{c['name']}/{c['main']}?hacstag={c['version']}"}
            for c in pins if not c.get("on_demand")]


def path(name, file, pins=None, *, attempts=ATTEMPTS, retry_delay=RETRY_DELAY_S):
    """The cached, checked file `file` of card `name` (downloaded on first use), or None if it isn't pinned."""
    pins = pins or load()
    card = next((c for c in pins if c["name"] == name), None)
    pin = card and card["files"].get(file)
    if not pin:
        return None
    dest = os.path.join(CACHE, f"{name}-{card['version']}", file)
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    with _path_lock(dest):
        if os.path.exists(dest):
            got = _sha256(dest)
            if got == pin["sha256"]:
                return dest
            print(f"{name}/{file}: cached SHA-256 {got}, expected {pin['sha256']}; deleting and re-downloading",
                  file=sys.stderr)
            try:
                os.remove(dest)
            except FileNotFoundError:
                pass
        attempt = waits = 0
        while True:
            attempt += 1
            tmp = _new_part_file(dest)
            try:
                _download_to(pin["url"], tmp)
                got = _sha256(tmp)
                if got != pin["sha256"]:
                    raise ValueError(f"SHA-256 {got}, expected {pin['sha256']}")
                os.replace(tmp, dest)
                return dest
            except (urllib.error.URLError, http.client.HTTPException, subprocess.CalledProcessError, OSError, ValueError) as e:
                try:
                    os.remove(tmp)
                except FileNotFoundError:
                    pass
                busy = isinstance(e, urllib.error.HTTPError) and (e.code == 429 or e.code >= 500)
                if busy and attempts > 1 and waits < len(BUSY_DELAYS_S):
                    delay = BUSY_DELAYS_S[waits] * (1 + secrets.randbelow(21) / 100)
                    waits += 1
                elif not busy and attempt - waits < attempts:
                    delay = retry_delay * (attempt - waits)
                else:
                    raise RuntimeError(f"{name}/{file}: {e}; not cached") from e
                print(f"{name}/{file}: attempt {attempt} failed ({e}); trying again in {delay:.0f} s", file=sys.stderr)
                time.sleep(delay)


def _release_assets(repo, tag):
    out = subprocess.run(["gh", "api", f"repos/{repo}/releases/tags/{tag}", "--jq",
                          "[.assets[] | {name, url: .browser_download_url}]"], check=True, capture_output=True, text=True)
    return json.loads(out.stdout)


def pin():
    cards = []
    for c in CARDS:
        files = {}
        if "raw" in c:
            wanted = [{"name": f, "url": f"https://raw.githubusercontent.com/{c['repo']}/{c['tag']}/{f}"} for f in c["raw"]]
        else:
            wanted = [a for a in _release_assets(c["repo"], c["tag"]) if any(a["name"] == p or (p.startswith(".") and a["name"].endswith(p)) for p in c["assets"])]
        for a in sorted(wanted, key=lambda a: a["name"]):
            dest = os.path.join(CACHE, f"{c['name']}-{c['tag']}", a["name"])
            if not os.path.exists(dest):
                _download(a["url"], dest)
            files[a["name"]] = {"url": a["url"], "sha256": _sha256(dest)}
        if c["main"] not in files:
            raise SystemExit(f"{c['name']}: {c['main']} isn't among the pinned files")
        cards.append({"name": c["name"], "repo": c["repo"], "version": c["tag"], "license": c["license"],
                      "main": c["main"], "files": files, **({"on_demand": True} if c.get("on_demand") else {})})
        print(f"{c['name']} {c['tag']} ({c['license']}): {len(files)} file(s)")
    with open(PINS, "w") as f:
        json.dump({"_comment": "Community cards the parity harness's fake HA serves at /hacsfiles/, pinned by release and "
                               "SHA-256 (tools/vitro-parity/cards.py pin). The files are downloaded to a cache, never committed.",
                   "cards": cards}, f, indent=1)
        f.write("\n")


def fetch():
    pins = load()
    for c in pins:
        for file in c["files"]:
            path(c["name"], file, pins)
        print(f"{c['name']} {c['version']}: {len(c['files'])} file(s) checked")


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    if cmd == "pin":
        pin()
    elif cmd == "fetch":
        fetch()
    else:
        raise SystemExit(__doc__)
