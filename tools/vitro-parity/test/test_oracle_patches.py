"""Exercise the fake's case switch with two small frontend builds. No wheel or browser needed."""
import hashlib
import json
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

HERE = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(HERE))
os.environ.setdefault("GW_PERF_FRONTEND", str(HERE.parent / "perf/test/stub_frontend"))
import fakehome as home  # noqa: E402
import fakeha  # noqa: E402

LATEST = "/frontend_latest/sample.js"
LEGACY = "/frontend_es5/sample.js"
STOCK = b"const value = 1;"


class OracleTest(unittest.TestCase):
    def setUp(self):
        root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.chunks = {}
        for path in (LATEST, LEGACY):
            file = root / path[1:]
            file.parent.mkdir()
            file.write_bytes(STOCK)
            self.chunks[path] = dict(sha256=hashlib.sha256(STOCK).hexdigest(), before="= 1", after="= 2")
        self.root = root
        catalog = {"#123": dict(version="test", introduced_by="frontend#456", chunks=self.chunks)}
        self.enterContext(patch.object(home, "ORACLES", catalog))
        self.enterContext(patch.object(home, "FRONTEND_VERSION", "test"))
        self.enterContext(patch.object(home, "frontend_root", return_value=root))
        # Hub reads D.states() immediately, before the first POST selects a case.
        self.enterContext(patch.object(home, "CASE", {"id": None, "fixture": {}, "resources": []}))
        self.enterContext(patch.object(home, "HELD", {"now": None}))
        self.enterContext(patch.object(fakeha, "D", home))
        self.enterContext(patch.object(fakeha.Handler, "hub", fakeha.Hub()))

    def test_patch_files_must_name_the_issue_and_origin_and_only_target_frontend_chunks(self):
        import oracle_patches
        file = self.root / "fix.json"
        spec = dict(issue="#123", **home.ORACLES["#123"])
        file.write_text(json.dumps(spec))
        self.assertEqual(oracle_patches.load(self.root), home.ORACLES)
        edit = self.chunks[LATEST]
        for bad in (dict(issue=None), dict(introduced_by=""), dict(version=""), dict(chunks={}),
                    dict(chunks={"../file.js": edit}), dict(chunks={LATEST: dict(edit, after=edit["before"])})):
            file.write_text(json.dumps({**spec, **bad}))
            with self.assertRaisesRegex(ValueError, "fix.json"):
                oracle_patches.load(self.root)
        file.write_text(json.dumps(spec))
        (self.root / "duplicate.json").write_text(json.dumps(spec))
        with self.assertRaisesRegex(ValueError, "unique"):
            oracle_patches.load(self.root)

    def select(self, case, **fixture):
        return home.http_post("/vitro-parity/case", json.dumps(dict(id=case, fixture=fixture)))

    def test_only_the_declared_case_sees_the_patch_and_neither_build_can_be_cached(self):
        for case, fixture in (("before", {}), ("patched", {"oracle_patch": "#123"}), ("after", {})):
            self.assertEqual(self.select(case, **fixture)[0], 200)
            for path in (LATEST, LEGACY):
                expected = b"const value = 2;" if case == "patched" else STOCK
                self.assertEqual(home.http_get(path, {}), (200, expected, "application/javascript", "no-store"), case)
                self.assertEqual((self.root / path[1:]).read_bytes(), STOCK)
            self.assertIsNone(home.http_get("/frontend_latest/other.js", {}))

    def test_rejects_unknown_ids_and_a_different_pin_before_switching(self):
        self.select("stock")
        for key in ("../sample", None, ["#123"], "#123"):
            with patch.object(home, "FRONTEND_VERSION", "next"):
                status, body, _ = self.select("invalid", oracle_patch=key)
            self.assertEqual(status, 400)
            self.assertIn(b"requires frontend test" if key == "#123" else b"unknown oracle patch", body)
            self.assertEqual(home.CASE["id"], "stock")

    def test_the_stamp_tracks_the_definition_and_the_cases_own_release(self):
        import oracle_patches
        fx = {"oracle_patch": "#123"}
        patches = home.ORACLES
        ref = json.loads(self.select("patched", **fx)[1])
        canonical = json.dumps(dict(issue="#123", **patches["#123"]), sort_keys=True, separators=(",", ":"))
        self.assertEqual(ref.get("oraclePatch"), "#123")
        self.assertEqual(ref.get("oraclePatchSha256"), hashlib.sha256(canonical.encode()).hexdigest())
        self.assertNotIn("oraclePatchSha256", json.loads(self.select("stock")[1]))
        patches["#123"] = dict(reversed(list(patches["#123"].items())))
        self.assertTrue(oracle_patches.fresh(patches, fx, "test", ref))
        self.assertFalse(oracle_patches.fresh(patches, fx, "new", ref))
        self.assertFalse(oracle_patches.fresh(patches, {}, "test", ref))
        self.assertFalse(oracle_patches.fresh({}, fx, "test", ref))
        self.assertFalse(oracle_patches.fresh(patches, fx, "test", {"oraclePatch": "#123"}))
        self.chunks[LATEST]["after"] = "= 3"
        self.assertFalse(oracle_patches.fresh(patches, fx, "test", ref))

    def test_validates_even_the_unused_build_and_requires_one_exact_site(self):
        self.select("stock")
        file = self.root / LEGACY[1:]
        for source, error in ((STOCK + b" ", b"SHA-256"), (b"other", b"exactly once"), (STOCK * 2, b"exactly once")):
            file.write_bytes(source)
            if error != b"SHA-256":
                self.chunks[LEGACY]["sha256"] = hashlib.sha256(source).hexdigest()
            status, body, _ = self.select("invalid", oracle_patch="#123")
            self.assertEqual(status, 400)
            self.assertIn(error, body)
            self.assertIn(LEGACY.encode(), body)
            self.assertEqual(home.CASE["id"], "stock")
