"""The pinned Home Assistant frontend for Clarity (MIT; the frontend itself is Apache-2.0).

Clarity's reference dashboards run HA's real frontend, the same build HA core serves: the
`home-assistant-frontend` wheel from PyPI. It is 117 MB, so it isn't in the repo. Like Magisk, it is
fetched on first use and checked by SHA-256, then unpacked into a cache. Nothing in it is executed
on this computer; its files are only served to the panel.

  python3 tools/perf/hafrontend.py          # fetch and check it, print where it is

The Vitro parity harness pins its own build (tools/vitro-parity/frontend_pin.py) and fetches it with
the same code: `root(version, sha256)`. Clarity's pin is VERSION and SHA256 here, and only Clarity's.
"""
import hashlib
import http.client
import os
import shutil
import sys
import time
import urllib.error
import urllib.request
import zipfile

VERSION = "20261028.5"
SHA256 = "df2af7a45296c6701de41b1d7e8582179c48ccf942ca17df0bea99aab4258730"
LICENSE = "Apache-2.0"

CACHE = os.environ.get("GW_PERF_CACHE") or os.path.join(os.path.expanduser("~"), ".cache", "glassworks-perf")
ATTEMPTS = 3
RETRY_DELAY_S = 2.0


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def _download_to(url, tmp, timeout=300):
    expected_len = None
    written = 0
    with urllib.request.urlopen(url, timeout=timeout) as r, open(tmp, "wb") as f:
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
    if expected_len is not None and written != expected_len:
        raise OSError(f"truncated download: got {written} of {expected_len} bytes")


def wheel_path(version=VERSION, digest=SHA256, *, attempts=ATTEMPTS, retry_delay=RETRY_DELAY_S):
    """The wheel, fetched if it isn't cached; a bad cached copy is deleted and re-downloaded, and a
    download is moved into the cache only after its SHA-256 matches the pinned one."""
    wheel = f"home_assistant_frontend-{version}-py3-none-any.whl"
    dl = os.path.join(CACHE, "dl")
    os.makedirs(dl, exist_ok=True)
    path = os.path.join(dl, wheel)
    if os.path.exists(path):
        got = sha256(path)
        if got == digest:
            return path
        print(f"{wheel}: cached SHA-256 {got}, expected {digest}; deleting and re-downloading", file=sys.stderr)
        os.remove(path)
    url = "https://files.pythonhosted.org/packages/py3/h/home-assistant-frontend/" + wheel
    last_err = None
    tries = max(1, attempts)
    for attempt in range(1, tries + 1):
        tmp = f"{path}.part.{os.getpid()}.{attempt}"
        try:
            _download_to(url, tmp)
            got = sha256(tmp)
            if got != digest:
                raise ValueError(f"SHA-256 {got}, expected {digest}")
            os.replace(tmp, path)
            return path
        except (urllib.error.URLError, http.client.HTTPException, OSError, ValueError) as e:
            last_err = e
            try:
                os.remove(tmp)
            except FileNotFoundError:
                pass
            if attempt < tries:
                print(f"{wheel}: attempt {attempt}/{tries} failed ({e}); retrying", file=sys.stderr)
                if retry_delay > 0:
                    time.sleep(retry_delay * attempt)
    raise SystemExit(f"{wheel}: {last_err}; not used")


def root(version=VERSION, digest=SHA256):
    """The unpacked `hass_frontend` directory of the pinned build (Clarity's unless another pin is
    given). GW_PERF_FRONTEND points at another one instead (the off-device tests use a stub: their
    fake adb never fetches a page)."""
    if os.environ.get("GW_PERF_FRONTEND"):
        return os.environ["GW_PERF_FRONTEND"]
    out = os.path.join(CACHE, f"hass_frontend-{version}")
    done = os.path.join(out, ".unpacked")
    unpacked = False
    if os.path.exists(done) and os.path.isdir(os.path.join(out, "hass_frontend")):
        try:
            with open(done) as f:
                unpacked = f.read().strip() == digest
        except OSError:
            unpacked = False
    if not unpacked:
        shutil.rmtree(out, ignore_errors=True)
        with zipfile.ZipFile(wheel_path(version, digest)) as z:
            for name in z.namelist():
                # Only hass_frontend/, and never a path that climbs out of the cache.
                if not name.startswith("hass_frontend/") or ".." in name.split("/"):
                    continue
                z.extract(name, out)
        with open(done, "w") as f:
            f.write(digest + "\n")
    return os.path.join(out, "hass_frontend")


if __name__ == "__main__":
    print(root())
    sys.exit(0)
