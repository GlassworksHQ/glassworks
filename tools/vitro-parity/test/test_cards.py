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
import unittest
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

    def test_corrupt_cached_card_is_deleted_and_redownloaded(self):
        os.makedirs(os.path.dirname(self.dest), exist_ok=True)
        with open(self.dest, "wb") as f:
            f.write(b"poisoned-card")

        with mock.patch.object(cards, "CACHE", self.cache), \
             mock.patch.object(cards.urllib.request, "urlopen",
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
             mock.patch.object(cards.urllib.request, "urlopen", side_effect=fake_open), \
             mock.patch("time.sleep"):
            got = cards.path("demo-card", "demo.js", self.pins)
        self.assertEqual(calls[0], 2)
        self.assertEqual(cards._sha256(got), self.sha)
        self.assertEqual(os.listdir(os.path.dirname(self.dest)), ["demo.js"])

    def test_persistent_hash_mismatch_fails_and_leaves_no_file(self):
        bad = b"wrong-card"
        bad_sha = hashlib.sha256(bad).hexdigest()

        with mock.patch.object(cards, "CACHE", self.cache), \
             mock.patch.object(cards.urllib.request, "urlopen",
                               side_effect=lambda req, timeout=None: _FakeResponse(bad, len(bad))), \
             mock.patch("time.sleep"):
            with self.assertRaises(RuntimeError) as ctx:
                cards.path("demo-card", "demo.js", self.pins)
        self.assertIn(bad_sha, str(ctx.exception))
        self.assertIn(self.sha, str(ctx.exception))
        self.assertFalse(os.path.exists(self.dest))
        self.assertEqual(os.listdir(os.path.dirname(self.dest)), [])


if __name__ == "__main__":
    unittest.main()
