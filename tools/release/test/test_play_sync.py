"""tools/release/play-sync.py against a stand-in for the Play Developer API and Google's token endpoint.

Touches nothing outside a temporary folder; the key is made here, for the run. Needs the openssl command.
Run from the repo root: python3 -m unittest discover -s tools/release/test -v
"""
import http.server
import importlib.util
import json
import os
import pathlib
import re
import subprocess
import sys
import threading
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "tools/release/play-sync.py"
APP = "/androidpublisher/v3/applications/dev.glassworks.play"
BASE = f"{APP}/edits"

spec = importlib.util.spec_from_file_location("play_sync", SCRIPT)
play_sync = importlib.util.module_from_spec(spec)
spec.loader.exec_module(play_sync)


def summary(state, *codes):
    return {"track": "production", "releaseLifecycleState": f"RELEASE_LIFECYCLE_STATE_{state}",
            "activeArtifacts": [{"versionCode": c} for c in codes]}


def release(status, *codes):
    return {"status": status, "versionCodes": [str(c) for c in codes]}


class FakePlay(http.server.BaseHTTPRequestHandler):
    """Serves `summaries` as production's release list and `tracks` as the edit's tracks."""
    calls = []
    summaries = []
    tracks = []
    fail_list = False

    def log_message(self, *a):
        pass

    def reply(self, code=200, body=None):
        data = json.dumps(body or {}).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def record(self):
        n = int(self.headers.get("Content-Length") or 0)
        if n:
            self.rfile.read(n)
        FakePlay.calls.append((self.command, self.path, self.headers.get("Authorization")))

    def do_POST(self):
        self.record()
        if self.path == "/token":
            return self.reply(body={"access_token": "tok"})
        if self.path == BASE:
            return self.reply(body={"id": "e1"})
        self.reply(404)

    def do_GET(self):
        self.record()
        if self.path == f"{APP}/tracks/production/releases":
            return self.reply(500, {"error": "no"}) if FakePlay.fail_list else self.reply(body={"releases": FakePlay.summaries})
        if self.path == f"{BASE}/e1/tracks":
            return self.reply(body={"kind": "androidpublisher#tracksListResponse", "tracks": FakePlay.tracks})
        self.reply(404)

    def do_PUT(self):
        self.record()
        self.reply(404)

    def do_DELETE(self):
        self.record()
        self.reply(204 if self.path == f"{BASE}/e1" else 404)


class PlaySync(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        key = subprocess.run(["openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048"],
                             capture_output=True, text=True, check=True).stdout
        cls.key = json.dumps({"client_email": "sync@example.iam.gserviceaccount.com", "private_key": key,
                              "token_uri": "https://oauth2.googleapis.com/token"})
        cls.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FakePlay)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        cls.root = f"http://127.0.0.1:{cls.server.server_address[1]}"

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()

    def setUp(self):
        FakePlay.calls, FakePlay.summaries, FakePlay.tracks, FakePlay.fail_list = [], [], [], False

    def run_sync(self, key=None):
        env = dict(os.environ, PLAY_API_ROOT=self.root, PLAY_TOKEN_URI=f"{self.root}/token",
                   PLAY_SERVICE_ACCOUNT_JSON=self.key if key is None else key)
        return subprocess.run([sys.executable, str(SCRIPT)], env=env, capture_output=True, text=True)

    def production(self, *releases):
        FakePlay.tracks = [{"track": "alpha", "releases": [release("completed", 10109)]},
                           {"track": "production", "releases": list(releases)}]

    def test_a_published_release_rolled_out_to_everyone_is_served(self):
        FakePlay.summaries = [summary("PUBLISHED", 10108)]
        self.production(release("completed", 10108))
        r = self.run_sync()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(r.stdout, "1.1.8 10108\n")
        self.assertEqual([(m, p) for m, p, _ in FakePlay.calls], [
            ("POST", "/token"), ("GET", f"{APP}/tracks/production/releases"), ("POST", BASE),
            ("GET", f"{BASE}/e1/tracks"), ("DELETE", f"{BASE}/e1")])
        self.assertTrue(all(a == "Bearer tok" for m, p, a in FakePlay.calls if p != "/token"))

    def test_never_changes_anything_on_play(self):
        FakePlay.summaries = [summary("PUBLISHED", 10108)]
        self.production(release("completed", 10108))
        self.run_sync()
        self.assertFalse([p for m, p, _ in FakePlay.calls if m == "PUT" or p.endswith((":commit", ":validate"))])

    def test_a_release_in_review_is_not_served_yet(self):
        # In review, the edit's track already lists the new release as completed: the release list says otherwise.
        FakePlay.summaries = [summary("PUBLISHED", 10108), summary("IN_REVIEW", 10109)]
        self.production(release("completed", 10109))
        r = self.run_sync()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(r.stdout, "")
        self.assertIn("versionCode 10109 is on production but not published yet", r.stderr)

    def test_a_staged_or_halted_rollout_is_not_served_to_everyone(self):
        FakePlay.summaries = [summary("PUBLISHED", 10108), summary("PUBLISHED", 10109), summary("PUBLISHED", 10110)]
        self.production(release("completed", 10108), release("inProgress", 10109), release("halted", 10110))
        r = self.run_sync()
        self.assertEqual(r.stdout, "1.1.8 10108\n")
        self.assertIn("versionCode 10109 is on production but not rolled out to everyone yet", r.stderr)
        self.assertIn("versionCode 10110 is on production but not rolled out to everyone yet", r.stderr)

    def test_held_back_or_rejected_releases_are_not_served(self):
        for state in ("APPROVED_NOT_PUBLISHED", "NOT_APPROVED", "NOT_SENT_FOR_REVIEW", "DRAFT"):
            with self.subTest(state):
                FakePlay.summaries = [summary(state, 10108)]
                self.production(release("completed", 10108))
                self.assertEqual(self.run_sync().stdout, "")

    def test_only_production_counts(self):
        FakePlay.summaries = [summary("PUBLISHED", 10109)]
        self.production()
        self.assertEqual(self.run_sync().stdout, "")   # alpha's completed 10109 is not production's

    def test_an_empty_production_track_serves_nothing_and_opens_no_edit(self):
        # A new edit invalidates the account's open one (an upload's): none unless something is published.
        FakePlay.tracks = [{"track": "production"}]
        FakePlay.summaries = [summary("IN_REVIEW", 10108)]
        r = self.run_sync()
        self.assertEqual((r.returncode, r.stdout), (0, ""), r.stderr)
        self.assertEqual([(m, p) for m, p, _ in FakePlay.calls], [
            ("POST", "/token"), ("GET", f"{APP}/tracks/production/releases")])

    def test_versions_come_out_oldest_first(self):
        FakePlay.summaries = [summary("PUBLISHED", 10200), summary("PUBLISHED", 10108)]
        self.production(release("completed", 10200, 10108))
        self.assertEqual(self.run_sync().stdout, "1.1.8 10108\n1.2.0 10200\n")

    def test_a_failed_read_fails_with_nothing_served(self):
        FakePlay.tracks = [{"track": "production"}]
        FakePlay.summaries = [summary("PUBLISHED", 10108)]
        FakePlay.fail_list = True
        r = self.run_sync()
        self.assertEqual(r.returncode, 1)
        self.assertRegex(r.stderr, r"::error::GET /androidpublisher/v3/applications/dev\.glassworks\.play/tracks/production/releases: HTTP 500")
        self.assertEqual(r.stdout, "")

    def test_no_key_makes_no_calls(self):
        r = self.run_sync(key="")
        self.assertEqual(r.returncode, 1)
        self.assertIn("PLAY_SERVICE_ACCOUNT_JSON is not set", r.stderr)
        self.assertEqual(FakePlay.calls, [])

    def test_version_of(self):
        self.assertEqual(play_sync.version_of(10108), "1.1.8")
        self.assertEqual(play_sync.version_of(20000), "2.0.0")
        self.assertEqual(play_sync.version_of(10299), "1.2.99")
        self.assertIsNone(play_sync.version_of(0))


class Workflow(unittest.TestCase):
    """play-sync.yml: main's key only, read-only on Play, adds and never replaces a marker."""
    yml = (ROOT / ".github/workflows/play-sync.yml").read_text()

    def test_runs_on_the_hour_and_by_hand_only(self):
        on = self.yml.split("\non:\n", 1)[1].split("\npermissions:\n", 1)[0]
        self.assertEqual(re.findall(r"^  ([a-z_]+):", on, re.M), ["schedule", "workflow_dispatch"])

    def test_takes_the_key_from_the_main_only_environment(self):
        self.assertIn("    environment: google-play", self.yml)
        self.assertEqual(self.yml.count("secrets."), 1)

    def test_marker_names_match_the_app(self):
        kt = (ROOT / "core/src/main/java/dev/glassworks/update/Releases.kt").read_text()
        self.assertIn('fun playMarkerName(v: AppVersion) = "google-play-$v.txt"', kt)
        self.assertIn('marker="google-play-$version.txt"', self.yml)
        self.assertIn('tag="generic-android-v$version"', self.yml)

    def test_waits_while_a_bundle_run_could_hold_an_edit(self):
        run = self.yml.split("        run: |\n", 1)[1]
        guard = run.index("gh run list --workflow play-bundle.yml")
        self.assertLess(guard, run.index("python3 tools/release/play-sync.py"))
        self.assertIn('select(.status != "completed")', run)
        self.assertIn("  actions: read", self.yml)

    def test_never_replaces_or_deletes_a_release_asset(self):
        for word in ("--clobber", "delete-asset", "gh release delete", "gh release edit"):
            self.assertNotIn(word, self.yml)


if __name__ == "__main__":
    unittest.main()
