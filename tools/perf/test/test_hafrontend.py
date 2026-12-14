"""python3 -m unittest tools/perf/test/test_hafrontend.py

Pinned frontend wheel fetching and cache self-healing (tools/perf/hafrontend.py):
- a valid cached wheel is reused without touching the network,
- a cached wheel whose SHA-256 doesn't match is deleted and re-downloaded,
- a truncated or corrupt download is never moved into the cache and is retried,
- a persistent SHA-256 mismatch still fails (never weakens verification) and leaves no bad file,
- root() re-unpacks if .unpacked records a different digest.
"""
import hashlib
import http.client
import io
import os
import sys
import tempfile
import threading
import unittest
import urllib.error
import zipfile
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import hafrontend  # noqa: E402


def _make_wheel(files):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w") as z:
        for name, content in files.items():
            z.writestr(name, content)
    data = buf.getvalue()
    return data, hashlib.sha256(data).hexdigest()


class _FakeResponse(io.BytesIO):
    def __init__(self, body, content_length=None):
        super().__init__(body)
        self.headers = {} if content_length is None else {"Content-Length": str(content_length)}

    def __enter__(self):
        return self

    def __exit__(self, *args):
        self.close()


class WheelPathTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.cache = self._tmp.name
        self.wheel_bytes, self.digest = _make_wheel({"hass_frontend/index.html": "ok"})
        self.version = "20990101.0"
        self.wheel_name = f"home_assistant_frontend-{self.version}-py3-none-any.whl"
        self.dl_path = os.path.join(self.cache, "dl", self.wheel_name)

    def tearDown(self):
        self._tmp.cleanup()

    def test_valid_cached_wheel_skips_network(self):
        os.makedirs(os.path.dirname(self.dl_path), exist_ok=True)
        with open(self.dl_path, "wb") as f:
            f.write(self.wheel_bytes)
        with mock.patch.object(hafrontend, "CACHE", self.cache), \
             mock.patch.object(hafrontend._HTTP_OPENER, "open", side_effect=AssertionError("should not fetch")):
            got = hafrontend.wheel_path(self.version, self.digest)
        self.assertEqual(got, self.dl_path)

    def test_corrupt_cached_wheel_is_deleted_and_redownloaded(self):
        os.makedirs(os.path.dirname(self.dl_path), exist_ok=True)
        with open(self.dl_path, "wb") as f:
            f.write(b"poisoned-cache-bytes")
        calls = []

        def fake_open(url, timeout=None):
            calls.append(url)
            return _FakeResponse(self.wheel_bytes, content_length=len(self.wheel_bytes))

        with mock.patch.object(hafrontend, "CACHE", self.cache), \
             mock.patch.object(hafrontend._HTTP_OPENER, "open", side_effect=fake_open), \
             mock.patch("time.sleep"):
            got = hafrontend.wheel_path(self.version, self.digest)
        self.assertEqual(got, self.dl_path)
        self.assertEqual(len(calls), 1)
        self.assertEqual(hafrontend.sha256(got), self.digest)

    def test_truncated_download_is_never_cached_and_recovers_on_retry(self):
        responses = [
            _FakeResponse(self.wheel_bytes[:16], content_length=len(self.wheel_bytes)),
            _FakeResponse(self.wheel_bytes, content_length=len(self.wheel_bytes)),
        ]
        calls = []

        def fake_open(url, timeout=None):
            calls.append(url)
            return responses.pop(0)

        with mock.patch.object(hafrontend, "CACHE", self.cache), \
             mock.patch.object(hafrontend._HTTP_OPENER, "open", side_effect=fake_open), \
             mock.patch("time.sleep"):
            got = hafrontend.wheel_path(self.version, self.digest)
        self.assertEqual(got, self.dl_path)
        self.assertEqual(len(calls), 2)
        self.assertEqual(hafrontend.sha256(got), self.digest)
        self.assertEqual(os.listdir(os.path.dirname(self.dl_path)), [self.wheel_name])

    def test_wrong_body_without_content_length_retries_and_recovers(self):
        responses = [
            _FakeResponse(b"truncated-without-header"),
            _FakeResponse(self.wheel_bytes),
        ]

        with mock.patch.object(hafrontend, "CACHE", self.cache), \
             mock.patch.object(hafrontend._HTTP_OPENER, "open", side_effect=lambda u, timeout=None: responses.pop(0)), \
             mock.patch("time.sleep"):
            got = hafrontend.wheel_path(self.version, self.digest)
        self.assertEqual(hafrontend.sha256(got), self.digest)

    def test_transient_network_error_retries_and_recovers(self):
        attempts = [0]

        def fake_open(url, timeout=None):
            attempts[0] += 1
            if attempts[0] == 1:
                raise http.client.IncompleteRead(b"partial")
            if attempts[0] == 2:
                raise urllib.error.URLError("connection reset")
            return _FakeResponse(self.wheel_bytes, content_length=len(self.wheel_bytes))

        with mock.patch.object(hafrontend, "CACHE", self.cache), \
             mock.patch.object(hafrontend._HTTP_OPENER, "open", side_effect=fake_open), \
             mock.patch("time.sleep"):
            got = hafrontend.wheel_path(self.version, self.digest)
        self.assertEqual(attempts[0], 3)
        self.assertEqual(hafrontend.sha256(got), self.digest)

    def test_persistent_hash_mismatch_still_fails_and_leaves_no_bad_file(self):
        bad = b"wrong-wheel-every-time"
        bad_sha = hashlib.sha256(bad).hexdigest()

        with mock.patch.object(hafrontend, "CACHE", self.cache), \
             mock.patch.object(hafrontend._HTTP_OPENER, "open", side_effect=lambda u, timeout=None: _FakeResponse(bad, len(bad))), \
             mock.patch("time.sleep"):
            with self.assertRaises(SystemExit) as ctx:
                hafrontend.wheel_path(self.version, self.digest)
        self.assertIn(bad_sha, str(ctx.exception))
        self.assertIn(self.digest, str(ctx.exception))
        self.assertFalse(os.path.exists(self.dl_path))
        self.assertEqual(os.listdir(os.path.dirname(self.dl_path)), [])

    def test_root_reunpacks_when_unpacked_marker_has_wrong_digest(self):
        out = os.path.join(self.cache, f"hass_frontend-{self.version}")
        stale_file = os.path.join(out, "hass_frontend", "stale.txt")
        os.makedirs(os.path.dirname(stale_file), exist_ok=True)
        with open(stale_file, "w") as f:
            f.write("stale")
        with open(os.path.join(out, ".unpacked"), "w") as f:
            f.write("0" * 64 + "\n")

        with mock.patch.object(hafrontend, "CACHE", self.cache), \
             mock.patch.dict(os.environ, {"GW_PERF_FRONTEND": ""}, clear=False), \
             mock.patch.object(hafrontend._HTTP_OPENER, "open",
                               side_effect=lambda u, timeout=None: _FakeResponse(self.wheel_bytes, len(self.wheel_bytes))), \
             mock.patch("time.sleep"):
            root_dir = hafrontend.root(self.version, self.digest)
        self.assertFalse(os.path.exists(stale_file))
        self.assertTrue(os.path.exists(os.path.join(root_dir, "index.html")))
        with open(os.path.join(out, ".unpacked")) as f:
            self.assertEqual(f.read().strip(), self.digest)

    def test_root_reunpacks_when_unpacked_marker_is_undecodable(self):
        out = os.path.join(self.cache, f"hass_frontend-{self.version}")
        stale_file = os.path.join(out, "hass_frontend", "stale.txt")
        os.makedirs(os.path.dirname(stale_file), exist_ok=True)
        with open(stale_file, "w") as f:
            f.write("stale")
        with open(os.path.join(out, ".unpacked"), "wb") as f:
            f.write(b"\xff\xfeinvalid\n")

        with mock.patch.object(hafrontend, "CACHE", self.cache), \
             mock.patch.dict(os.environ, {"GW_PERF_FRONTEND": ""}, clear=False), \
             mock.patch.object(hafrontend._HTTP_OPENER, "open",
                               side_effect=lambda u, timeout=None: _FakeResponse(self.wheel_bytes, len(self.wheel_bytes))), \
             mock.patch("time.sleep"):
            root_dir = hafrontend.root(self.version, self.digest)
        self.assertFalse(os.path.exists(stale_file))
        self.assertTrue(os.path.exists(os.path.join(root_dir, "index.html")))
        with open(os.path.join(out, ".unpacked"), "rb") as f:
            self.assertEqual(f.read().strip(), self.digest.encode("ascii"))

    def test_http_opener_refuses_non_http_schemes(self):
        for bad in ("file:///etc/passwd", "ftp://example.invalid/a.whl", "data:text/plain,hi"):
            with self.assertRaises(urllib.error.URLError) as ctx:
                hafrontend._HTTP_OPENER.open(bad)
            self.assertIn("unknown url type", str(ctx.exception))

    def test_download_to_allows_http_and_https_and_rejects_other_schemes(self):
        dest = os.path.join(self.cache, "out.whl")
        for scheme in ("http://example.invalid/a.whl", "https://example.invalid/a.whl"):
            with mock.patch.object(hafrontend._HTTP_OPENER, "open",
                                   return_value=_FakeResponse(b"ok", 2)) as open_mock:
                hafrontend._download_to(scheme, dest)
            open_mock.assert_called_once()
        for bad in ("file:///etc/passwd", "ftp://example.invalid/a.whl", "data:text/plain,hi", ""):
            with mock.patch.object(hafrontend._HTTP_OPENER, "open",
                                   side_effect=AssertionError("must not call urlopen")):
                with self.assertRaises(ValueError):
                    hafrontend._download_to(bad, dest)

    def test_concurrent_corrupt_cache_recovery_synchronizes_and_uses_unique_temp_files(self):
        os.makedirs(os.path.dirname(self.dl_path), exist_ok=True)
        with open(self.dl_path, "wb") as f:
            f.write(b"poisoned-wheel")
        calls = []
        seen_tmps = []
        orig_dl = hafrontend._download_to

        def tracked_dl(url, tmp, timeout=300):
            calls.append(url)
            seen_tmps.append(tmp)
            threading.Event().wait(0.05)
            return orig_dl(url, tmp, timeout=timeout)

        barrier = threading.Barrier(4)
        results = []
        errors = []

        def worker():
            try:
                barrier.wait()
                results.append(hafrontend.wheel_path(self.version, self.digest))
            except BaseException as exc:
                errors.append(exc)

        with mock.patch.object(hafrontend, "CACHE", self.cache), \
             mock.patch.object(hafrontend, "_download_to", side_effect=tracked_dl), \
             mock.patch.object(hafrontend._HTTP_OPENER, "open",
                               side_effect=lambda u, timeout=None: _FakeResponse(self.wheel_bytes, len(self.wheel_bytes))), \
             mock.patch("time.sleep"):
            threads = [threading.Thread(target=worker) for _ in range(4)]
            for t in threads:
                t.start()
            for t in threads:
                t.join()

        self.assertEqual(errors, [])
        self.assertEqual(results, [self.dl_path] * 4)
        # Synchronized recovery downloads once; the remaining callers reuse the freshly verified wheel.
        self.assertEqual(len(calls), 1)
        self.assertEqual(hafrontend.sha256(self.dl_path), self.digest)
        # Temp files come from NamedTemporaryFile (not a deterministic pid/attempt path) and are cleaned up.
        self.assertNotEqual(seen_tmps[0], f"{self.dl_path}.part.{os.getpid()}.1")
        leftover = [f for f in os.listdir(os.path.dirname(self.dl_path)) if f.endswith(".part")]
        self.assertEqual(leftover, [])


if __name__ == "__main__":
    unittest.main()
