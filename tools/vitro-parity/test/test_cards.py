"""python3 -m unittest tools/vitro-parity/test/test_cards.py

Pinned community-card cache self-healing (tools/vitro-parity/cards.py):
- a cached card file with a mismatched SHA-256 is deleted and re-downloaded,
- a truncated or corrupt download is never cached and retries before failing,
- a persistent SHA-256 mismatch still raises RuntimeError and leaves no bad file.
"""
import hashlib
import io
import os
import sys
import tempfile
import threading
import unittest
import urllib.error
from unittest import mock

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import cards  # noqa: E402


class _FakeResponse(io.BytesIO):
    def __init__(self, body, content_length=None):
        super().__init__(body)
        self.headers = {} if content_length is None else {"Content-Length": str(content_length)}

    def __enter__(self):
        return self

    def __exit__(self, *args):
        self.close()


class CardsCacheTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.cache = self._tmp.name
        self.body = b"export const card = 'ok';\n"
        self.sha = hashlib.sha256(self.body).hexdigest()
        self.pins = [{
            "name": "demo-card",
            "version": "v1.0.0",
            "main": "demo.js",
            "files": {"demo.js": {"url": "https://example.invalid/demo.js", "sha256": self.sha}},
        }]
        self.dest = os.path.join(self.cache, "demo-card-v1.0.0", "demo.js")

    def tearDown(self):
        self._tmp.cleanup()

    def test_pin_knows_every_pinned_card(self):
        # `pin` writes the file anew from CARDS: a card only cards.json has would be gone after the next one.
        def kept(c, tag):
            return (c["name"], c["repo"], c[tag], c["license"], c["main"], bool(c.get("on_demand")))
        self.assertEqual([kept(c, "version") for c in cards.load()], [kept(c, "tag") for c in cards.CARDS])

    def test_corrupt_cached_card_is_deleted_and_redownloaded(self):
        os.makedirs(os.path.dirname(self.dest), exist_ok=True)
        with open(self.dest, "wb") as f:
            f.write(b"poisoned-card")

        with mock.patch.object(cards, "CACHE", self.cache), \
             mock.patch.object(cards._HTTP_OPENER, "open",
                               side_effect=lambda req, timeout=None: _FakeResponse(self.body, len(self.body))), \
             mock.patch("time.sleep"):
            got = cards.path("demo-card", "demo.js", self.pins)
        self.assertEqual(got, self.dest)
        self.assertEqual(cards._sha256(got), self.sha)

    def test_truncated_download_retries_and_recovers(self):
        responses = [
            _FakeResponse(self.body[:5], content_length=len(self.body)),
            _FakeResponse(self.body, content_length=len(self.body)),
        ]
        calls = [0]

        def fake_open(req, timeout=None):
            calls[0] += 1
            return responses.pop(0)

        with mock.patch.object(cards, "CACHE", self.cache), \
             mock.patch.object(cards._HTTP_OPENER, "open", side_effect=fake_open), \
             mock.patch("time.sleep"):
            got = cards.path("demo-card", "demo.js", self.pins)
        self.assertEqual(calls[0], 2)
        self.assertEqual(cards._sha256(got), self.sha)
        self.assertEqual(os.listdir(os.path.dirname(self.dest)), ["demo.js"])

    def fails_with(self, *codes):
        """path() for a file whose download fails with [codes] and then works: its result, and what it waited."""
        answers = [urllib.error.HTTPError("https://example.invalid/demo.js", code, "Backend.max_conn reached", {}, None) for code in codes]

        def download(url, tmp):
            if answers:
                raise answers.pop(0)
            with open(tmp, "wb") as f:
                f.write(self.body)
        with mock.patch.object(cards, "CACHE", self.cache), mock.patch.object(cards, "_download_to", side_effect=download), mock.patch("time.sleep") as sleep, \
             mock.patch.object(cards.secrets, "randbelow", return_value=20):
            try:
                got = cards.path("demo-card", "demo.js", self.pins)
            except RuntimeError as e:
                got = e
        return got, [round(c.args[0]) for c in sleep.call_args_list]

    def test_a_busy_server_gets_two_minutes_and_anything_else_a_few_seconds(self):
        got, waited = self.fails_with(503, 429, 502, 503)
        self.assertTrue(os.path.exists(got))
        self.assertEqual(waited, [6, 18, 36, 72])
        os.remove(got)
        got, waited = self.fails_with(*[503] * 5)
        self.assertEqual(str(got), "demo-card/demo.js: HTTP Error 503: Backend.max_conn reached; not cached")
        self.assertEqual(waited, [6, 18, 36, 72])
        got, waited = self.fails_with(404, 404, 404)
        self.assertIn("404", str(got))
        self.assertEqual(waited, [2, 4])

    def test_persistent_hash_mismatch_fails_and_leaves_no_file(self):
        bad = b"wrong-card"
        bad_sha = hashlib.sha256(bad).hexdigest()

        with mock.patch.object(cards, "CACHE", self.cache), \
             mock.patch.object(cards._HTTP_OPENER, "open",
                               side_effect=lambda req, timeout=None: _FakeResponse(bad, len(bad))), \
             mock.patch("time.sleep"):
            with self.assertRaises(RuntimeError) as ctx:
                cards.path("demo-card", "demo.js", self.pins)
        self.assertIn(bad_sha, str(ctx.exception))
        self.assertIn(self.sha, str(ctx.exception))
        self.assertFalse(os.path.exists(self.dest))
        self.assertEqual(os.listdir(os.path.dirname(self.dest)), [])

    def test_download_to_allows_http_and_https_and_rejects_other_schemes(self):
        dest = os.path.join(self.cache, "card.js")
        for url in ("http://example.invalid/a.js", "https://example.invalid/a.js"):
            with mock.patch.object(cards._HTTP_OPENER, "open",
                                   return_value=_FakeResponse(b"ok", 2)) as open_mock:
                cards._download_to(url, dest)
            open_mock.assert_called_once()
        for bad in ("file:///etc/passwd", "ftp://example.invalid/a.js", ""):
            with mock.patch.object(cards._HTTP_OPENER, "open",
                                   side_effect=AssertionError("must not call urlopen")):
                with self.assertRaises(ValueError):
                    cards._download_to(bad, dest)

    def test_http_opener_refuses_non_http_schemes(self):
        for bad in ("file:///etc/passwd", "ftp://example.invalid/a.js", "data:text/plain,hi"):
            with self.assertRaises(urllib.error.URLError) as ctx:
                cards._HTTP_OPENER.open(bad)
            self.assertIn("unknown url type", str(ctx.exception))

    def test_concurrent_card_downloads_isolate_temp_files_and_synchronize_recovery(self):
        os.makedirs(os.path.dirname(self.dest), exist_ok=True)
        with open(self.dest, "wb") as f:
            f.write(b"poisoned-card")
        seen_tmps = []
        orig_dl = cards._download_to

        def tracked_dl(url, tmp):
            seen_tmps.append(tmp)
            threading.Event().wait(0.05)
            return orig_dl(url, tmp)

        barrier = threading.Barrier(4)
        results = []
        errors = []

        def worker():
            try:
                barrier.wait()
                results.append(cards.path("demo-card", "demo.js", self.pins))
            except BaseException as exc:
                errors.append(exc)

        with mock.patch.object(cards, "CACHE", self.cache), \
             mock.patch.object(cards, "_download_to", side_effect=tracked_dl), \
             mock.patch.object(cards._HTTP_OPENER, "open",
                               side_effect=lambda req, timeout=None: _FakeResponse(self.body, len(self.body))), \
             mock.patch("time.sleep"):
            threads = [threading.Thread(target=worker) for _ in range(4)]
            for t in threads:
                t.start()
            for t in threads:
                t.join()

        self.assertEqual(errors, [])
        self.assertEqual(results, [self.dest] * 4)
        self.assertEqual(len(seen_tmps), 1)
        self.assertNotEqual(seen_tmps[0], f"{self.dest}.part.{os.getpid()}.1")
        self.assertEqual(cards._sha256(self.dest), self.sha)
        leftover = [f for f in os.listdir(os.path.dirname(self.dest)) if f.endswith(".part")]
        self.assertEqual(leftover, [])

    def test_concurrent_distinct_cards_get_unique_temp_files(self):
        body2 = b"export const card2 = 'ok';\n"
        sha2 = hashlib.sha256(body2).hexdigest()
        pins = [
            self.pins[0],
            {"name": "demo-card-2", "version": "v1.0.0", "main": "demo2.js",
             "files": {"demo2.js": {"url": "https://example.invalid/demo2.js", "sha256": sha2}}},
        ]
        seen_tmps = []
        barrier = threading.Barrier(2)
        orig_dl = cards._download_to

        def tracked_dl(url, tmp):
            seen_tmps.append(tmp)
            barrier.wait()
            return orig_dl(url, tmp)

        def fake_open(req, timeout=None):
            data = self.body if req.full_url.endswith("demo.js") else body2
            return _FakeResponse(data, len(data))

        results = []
        errors = []

        def worker(name, fn):
            try:
                results.append(cards.path(name, fn, pins))
            except BaseException as exc:
                errors.append(exc)

        with mock.patch.object(cards, "CACHE", self.cache), \
             mock.patch.object(cards, "_download_to", side_effect=tracked_dl), \
             mock.patch.object(cards._HTTP_OPENER, "open", side_effect=fake_open), \
             mock.patch("time.sleep"):
            t1 = threading.Thread(target=worker, args=("demo-card", "demo.js"))
            t2 = threading.Thread(target=worker, args=("demo-card-2", "demo2.js"))
            t1.start(); t2.start(); t1.join(); t2.join()

        self.assertEqual(errors, [])
        self.assertEqual(len(results), 2)
        self.assertEqual(len(set(seen_tmps)), 2)


if __name__ == "__main__":
    unittest.main()
