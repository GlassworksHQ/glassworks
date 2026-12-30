"""The official shard catalog agrees with the repo, and a release's .gwp with the catalog (#2483)."""

import contextlib
import copy
import hashlib
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import check_shard_catalog as c

ED = "11" * 32
SLH = "22" * 32
KEY = c.fingerprint(ED, SLH)

GRADLE = '''plugins { id("dev.glassworks.shard") version "0.1.0" }

val shardVersion = "0.2.0"

shard {
    id = "chime"
    name = "Chime"
    version = shardVersion
    publisher = "Glassworks"
    main = "dev.example.Chime"
    uses = listOf("network", "speaker")
}
'''

ENTRY = {
    "id": "chime", "name": "Chime", "description": "Rings.", "version": "0.2.0", "publisher": "Glassworks",
    "apiVersion": 1, "minSdk": 26, "abis": ["arm64-v8a"], "uses": ["network", "speaker"],
    "requires": ["speaker"], "key": KEY, "license": "MIT",
    "source": "https://github.com/GlassworksHQ/glassworks/tree/main/shards/chime", "gwp": None,
}


def gwp(manifest=None, key=f"{ED} {SLH}"):
    m = {k: ENTRY[k] for k in c.MANIFEST_FIELDS} | {"format": 2, "main": "dev.example.Chime"}
    m.update(manifest or {})
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as z:
        z.writestr("manifest.json", json.dumps(m))
        z.writestr("SIGNATURE", f"GLASSWORKS-SHARD-SIGNATURE 1\nkey {key}\n")
    return out.getvalue()


def released(data):
    e = copy.deepcopy(ENTRY)
    e["gwp"] = {"url": c.release_url(e), "sha256": hashlib.sha256(data).hexdigest(), "size": len(data)}
    return e


class Repo:
    """A repo with one shard folder and OfficialShards.kt listing one key."""

    def __enter__(self):
        self.dir = tempfile.TemporaryDirectory()
        root = Path(self.dir.name)
        (root / "shards/chime").mkdir(parents=True)
        (root / "shards/chime/build.gradle.kts").write_text(GRADLE, encoding="utf-8")
        official = root / c.OFFICIAL
        official.parent.mkdir(parents=True)
        official.write_text(f'val KEYS = listOf(\n    key(\n        ed25519 = "{ED}",\n        slhDsa = "{SLH}",\n    ),\n)\n',
                            encoding="utf-8")
        self.root = root
        return self

    def write(self, *entries):
        (self.root / c.CATALOG).write_text(json.dumps({"format": 1, "shards": list(entries)}), encoding="utf-8")

    def __exit__(self, *exc):
        self.dir.cleanup()


class Catalog(unittest.TestCase):
    def check(self, entry):
        with Repo() as repo:
            return c.check_catalog({"format": 1, "shards": [entry]}, repo.root, c.official_keys(repo.root))

    def test_the_repo_catalog_passes(self):
        self.assertEqual(0, c.main([]))

    def test_an_entry_that_matches_its_shard_passes_released_or_not(self):
        self.check(ENTRY)
        self.check(released(gwp()))

    def test_the_fingerprint_is_shard_keys(self):
        # OfficialShards.kt's comment for Glassworks shard key 1.
        self.assertEqual("2b37 faca 3f59 de7d 2f8f f2d7 f2c8 568f", c.fingerprint(
            "3b6d692b6a7921ccc1706b8db5ce55a561b618cc7c9ee015556410c4fc567787",
            "dcee7cc20c18e3bb7bc488b2a3606d7794579206f4c31b2744ca2f933bebffb7"))

    def test_fields_the_format_doesnt_know_or_lacks_fail(self):
        for change, message in (({"extra": 1}, "unknown field"), ({"gwp": "x"}, "gwp must be")):
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, message):
                self.check(ENTRY | change)
        e = dict(ENTRY)
        del e["requires"]
        with self.assertRaisesRegex(ValueError, "no 'requires'"):
            self.check(e)

    def test_panel_text_and_official_count_caps_are_enforced(self):
        with self.assertRaisesRegex(ValueError, "at most 80 UTF-16 code units"):
            self.check(ENTRY | {"name": "A" * 81})
        with self.assertRaisesRegex(ValueError, "at most 80 UTF-16 code units"):
            self.check(ENTRY | {"name": "\U0001f3b5" * 41})  # 41 code points = 82 UTF-16 units
        with self.assertRaisesRegex(ValueError, "at most 300 UTF-16 code units"):
            self.check(ENTRY | {"description": "D" * 301})
        with Repo() as repo:
            too_many = [ENTRY | {"id": f"s{i}"} for i in range(c.MAX_OFFICIAL + 1)]
            with self.assertRaisesRegex(ValueError, f"at most {c.MAX_OFFICIAL} official shards"):
                c.check_catalog({"format": 1, "shards": too_many}, repo.root, c.official_keys(repo.root))

    def test_an_entry_that_disagrees_with_its_gradle_build_fails(self):
        for change in ({"version": "0.3.0"}, {"publisher": "Someone"}, {"uses": ["network"], "requires": []}):
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, "build.gradle.kts"):
                self.check(ENTRY | change)

    def test_a_pinned_release_may_lag_its_shard_while_a_release_is_pending(self):
        old = released(gwp({"version": "0.1.0", "uses": ["network"]}))
        old.update({"version": "0.1.0", "uses": ["network"], "requires": []})
        old["gwp"]["url"] = c.release_url(old)
        self.check(old)  # Gradle is at 0.2.0, with speaker: the pin stays on 0.1.0 until the pin PR moves both.

    def test_a_catalog_ahead_of_its_shard_fails(self):
        e = released(gwp())
        e["version"] = "0.3.0"
        e["gwp"]["url"] = c.release_url(e)
        with self.assertRaisesRegex(ValueError, "newer than"):
            self.check(e)

    def test_a_never_released_entry_is_its_shards_own_version(self):
        with self.assertRaisesRegex(ValueError, "never released"):
            self.check(ENTRY | {"version": "0.1.0"})

    def test_a_source_or_format_of_the_wrong_type_is_a_clear_failure(self):
        for source in (5, None, "", ["https://github.com/GlassworksHQ/glassworks/tree/main/shards/chime"]):
            with self.subTest(source=source), self.assertRaisesRegex(ValueError, "source must be a string"):
                self.check(ENTRY | {"source": source})
        for fmt in (True, 1.0, "1"):
            with self.subTest(format=fmt), Repo() as repo, self.assertRaisesRegex(ValueError, "this check reads format 1"):
                c.check_catalog({"format": fmt, "shards": [ENTRY]}, repo.root, c.official_keys(repo.root))

    def test_a_key_that_isnt_glassworks_fails(self):
        with self.assertRaisesRegex(ValueError, "isn't one of OfficialShards.KEYS"):
            self.check(ENTRY | {"key": c.fingerprint("33" * 32, SLH)})

    def test_bad_values_fail(self):
        for change, message in (
            ({"id": "Chime"}, "id must be"),
            ({"minSdk": True}, "minSdk must be"),
            ({"abis": ["mips"]}, "abis must list"),
            ({"abis": ["x86", "arm64-v8a"]}, "abis must be sorted"),
            ({"requires": ["camera"]}, "requires names hardware it doesn't use"),
            ({"source": "https://example.com/chime"}, "source must be"),
        ):
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, message):
                self.check(ENTRY | change)

    def test_a_released_entry_points_at_its_own_release(self):
        e = released(gwp())
        self.assertEqual("https://github.com/GlassworksHQ/glassworks/releases/download/shards/chime/v0.2.0/chime-0.2.0.gwp",
                         e["gwp"]["url"])
        for change, message in (
            ({"url": e["gwp"]["url"].replace("v0.2.0", "v0.1.0")}, "gwp.url must be"),
            ({"sha256": "AB" * 32}, "64 lowercase hex"),
            ({"size": 0}, "gwp.size"),
            ({"size": c.MAX_ZIP + 1}, "gwp.size"),
        ):
            bad = copy.deepcopy(e)
            bad["gwp"].update(change)
            with self.subTest(change=change), self.assertRaisesRegex(ValueError, message):
                self.check(bad)

    def test_a_numeric_id_reports_the_invalid_field(self):
        with self.assertRaisesRegex(ValueError, "id must be"):
            self.check(ENTRY | {"id": 123})

    def test_an_id_listed_twice_fails(self):
        with Repo() as repo, self.assertRaisesRegex(ValueError, "listed twice"):
            c.check_catalog({"format": 1, "shards": [ENTRY, ENTRY]}, repo.root, c.official_keys(repo.root))

    def test_another_format_fails(self):
        with Repo() as repo, self.assertRaisesRegex(ValueError, "format 2"):
            c.check_catalog({"format": 2, "shards": [ENTRY]}, repo.root, c.official_keys(repo.root))


class Release(unittest.TestCase):
    keys = {KEY: f"{ED} {SLH}"}

    def test_the_released_gwp_passes(self):
        for data in (gwp(), gwp({"format": 1, "minApp": "1.2.0"})):
            c.check_released(released(data), data, self.keys)

    def test_other_bytes_fail(self):
        data = gwp()
        e = released(data)
        with self.assertRaisesRegex(ValueError, "bytes"):
            c.check_released(e, data + b"x", self.keys)
        other = gwp({"name": "Chime!"})
        e["gwp"]["size"] = len(other)
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            c.check_released(e, other, self.keys)

    def test_a_manifest_or_key_that_disagrees_fails(self):
        for data, message in ((gwp({"abis": []}), "manifest's abis"), (gwp({"apiVersion": 2}), "manifest's apiVersion"),
                              (gwp(key=f"{'33' * 32} {SLH}"), "isn't signed with key")):
            with self.subTest(message=message), self.assertRaisesRegex(ValueError, message):
                c.check_released(released(data), data, self.keys)

    def test_a_shard_release_marked_latest_fails(self):
        for tag in ("shards/photos/v1.1.0", "shards-test/photos/v0.0.0-test.1"):
            with self.subTest(tag=tag), self.assertRaisesRegex(ValueError, "latest release is"):
                c.check_latest(lambda url, limit: json.dumps({"tag_name": tag}).encode())
        c.check_latest(lambda url, limit: json.dumps({"tag_name": "v0.4.4"}).encode())

    def test_release_mode_downloads_each_released_gwp(self):
        served = {"gwp": gwp()}
        asked = []

        def get(url, limit):
            asked.append(url)
            return json.dumps({"tag_name": "v0.4.4"}).encode() if "api.github.com" in url else served["gwp"]

        with Repo() as repo:
            repo.write(released(served["gwp"]))
            self.assertEqual(0, c.main(["--release"], root=repo.root, get=get))
            served["gwp"] = gwp({"version": "0.2.1"})
            repo.write(released(served["gwp"]))
            with contextlib.redirect_stderr(io.StringIO()) as err:
                self.assertEqual(1, c.main(["--release"], root=repo.root, get=get))
            self.assertIn("manifest's version", err.getvalue())
        self.assertIn(c.release_url(ENTRY), asked)


if __name__ == "__main__":
    unittest.main()
