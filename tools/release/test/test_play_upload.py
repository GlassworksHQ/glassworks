"""tools/release/play-upload.py against a stand-in for the Play Developer API and Google's token endpoint.

Touches nothing outside a temporary folder; the key is made here, for the run. Needs the openssl command.
Run from the repo root: python3 -m unittest discover -s tools/release/test -v
"""
import http.server
import importlib.util
import json
import os
import re
import pathlib
import shutil
import subprocess
import sys
import tempfile
import threading
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "tools/release/play-upload.py"
BASE = "/androidpublisher/v3/applications/dev.glassworks.play/edits"

spec = importlib.util.spec_from_file_location("play_upload", SCRIPT)
play_upload = importlib.util.module_from_spec(spec)
spec.loader.exec_module(play_upload)


class FakePlay(http.server.BaseHTTPRequestHandler):
    """Records every call; serves an edit whose bundles are `have` and reads an upload's versionCode from `reads`."""
    calls = []
    have = []
    reads = 10108
    fail_commit = False

    def log_message(self, *a):
        pass

    def reply(self, code=200, body=None, headers=None):
        data = json.dumps(body or {}).encode()
        self.send_response(code)
        for k, v in (headers or {}).items():
            self.send_header(k, v)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return self.rfile.read(n) if n else b""

    def record(self):
        data = self.body()
        FakePlay.calls.append((self.command, self.path, self.headers.get("Authorization"), data))
        return data

    def do_POST(self):
        data = self.record()
        if self.path == "/token":
            assert b"grant_type=urn" in data and b"assertion=" in data
            return self.reply(body={"access_token": "tok"})
        if self.path == BASE:
            return self.reply(body={"id": "e1"})
        if self.path.startswith(f"/upload{BASE}/e1/bundles?uploadType=resumable"):
            port = self.server.server_address[1]
            return self.reply(headers={"Location": f"http://127.0.0.1:{port}/session/1"})
        if self.path == f"{BASE}/e1:commit":
            return self.reply(500, {"error": "no"}) if FakePlay.fail_commit else self.reply(body={"id": "e1"})
        if self.path == f"{BASE}/e1:validate":
            return self.reply(body={"id": "e1"})
        self.reply(404)

    def do_GET(self):
        self.record()
        if self.path == f"{BASE}/e1/bundles":
            return self.reply(body={"bundles": [{"versionCode": c} for c in FakePlay.have]})
        self.reply(404)

    def do_PUT(self):
        data = self.record()
        if self.path == "/session/1":
            return self.reply(body={"versionCode": FakePlay.reads, "sha256": "ab"})
        if self.path == f"{BASE}/e1/tracks/alpha":
            return self.reply(body=json.loads(data))
        self.reply(404)

    def do_DELETE(self):
        self.record()
        self.reply(204 if self.path == f"{BASE}/e1" else 404)


class PlayUpload(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = pathlib.Path(tempfile.mkdtemp(prefix="play-upload-"))
        key = subprocess.run(["openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048"],
                             capture_output=True, text=True, check=True).stdout
        cls.key = json.dumps({"client_email": "uploader@example.iam.gserviceaccount.com", "private_key": key,
                              "token_uri": "https://oauth2.googleapis.com/token"})
        cls.server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), FakePlay)
        threading.Thread(target=cls.server.serve_forever, daemon=True).start()
        cls.root = f"http://127.0.0.1:{cls.server.server_address[1]}"
        cls.aab = cls.tmp / "glassworks-play-1.1.8.aab"
        cls.aab.write_bytes(b"PK\x03\x04 not really a bundle")
        cls.section = cls.tmp / "section.md"
        cls.section.write_text("**Vitro can talk through two-way cameras.**\n\n### Added\n- **Something,** more\n")

    @classmethod
    def tearDownClass(cls):
        cls.server.shutdown()
        shutil.rmtree(cls.tmp)

    def setUp(self):
        FakePlay.calls, FakePlay.have, FakePlay.reads, FakePlay.fail_commit = [], [], 10108, False

    def run_upload(self, *extra, key=None):
        env = dict(os.environ, PLAY_API_ROOT=self.root, PLAY_TOKEN_URI=f"{self.root}/token",
                   PLAY_SERVICE_ACCOUNT_JSON=self.key if key is None else key)
        return subprocess.run([sys.executable, str(SCRIPT), "--bundle", str(self.aab), "--version", "1.1.8",
                               "--version-code", "10108", "--track", "alpha", "--section", str(self.section),
                               "--link", "https://example.com/notes", *extra],
                              env=env, capture_output=True, text=True)

    def paths(self):
        return [(m, p) for m, p, _, _ in FakePlay.calls]

    def test_uploads_sets_the_track_and_commits(self):
        r = self.run_upload()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(self.paths(), [
            ("POST", "/token"), ("POST", BASE), ("GET", f"{BASE}/e1/bundles"),
            ("POST", f"/upload{BASE}/e1/bundles?uploadType=resumable"), ("PUT", "/session/1"),
            ("PUT", f"{BASE}/e1/tracks/alpha"), ("POST", f"{BASE}/e1:commit")])
        self.assertTrue(all(a == "Bearer tok" for m, p, a, _ in FakePlay.calls if p != "/token"))
        self.assertEqual(FakePlay.calls[4][3], self.aab.read_bytes())
        track = json.loads(FakePlay.calls[5][3])
        self.assertEqual(track, {"track": "alpha", "releases": [{
            "name": "10108 (1.1.8)", "versionCodes": ["10108"], "status": "completed",
            "releaseNotes": [{"language": "en-US", "text":
                              "Vitro can talk through two-way cameras.\n\nFull notes: https://example.com/notes"}]}]})

    def test_a_version_play_has_moves_to_the_track_without_an_upload(self):
        FakePlay.have = [10104, 10108]
        r = self.run_upload()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertNotIn(("PUT", "/session/1"), self.paths())
        self.assertIn(("POST", f"{BASE}/e1:commit"), self.paths())

    def test_a_bundle_with_another_version_code_is_refused_and_the_edit_dropped(self):
        FakePlay.reads = 10107
        r = self.run_upload()
        self.assertEqual(r.returncode, 1)
        self.assertIn("versionCode 10107", r.stderr)
        self.assertNotIn(("POST", f"{BASE}/e1:commit"), self.paths())
        self.assertEqual(self.paths()[-1], ("DELETE", f"{BASE}/e1"))

    def test_validate_only_commits_nothing(self):
        r = self.run_upload("--validate-only")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertIn(("POST", f"{BASE}/e1:validate"), self.paths())
        self.assertNotIn(("POST", f"{BASE}/e1:commit"), self.paths())
        self.assertEqual(self.paths()[-1], ("DELETE", f"{BASE}/e1"))

    def test_a_failed_commit_fails_and_drops_the_edit(self):
        FakePlay.fail_commit = True
        r = self.run_upload()
        self.assertEqual(r.returncode, 1)
        self.assertIn("HTTP 500", r.stderr)
        self.assertEqual(self.paths()[-1], ("DELETE", f"{BASE}/e1"))

    def test_no_key_no_calls(self):
        r = self.run_upload(key="")
        self.assertEqual(r.returncode, 1)
        self.assertIn("PLAY_SERVICE_ACCOUNT_JSON is not set", r.stderr)
        self.assertEqual(FakePlay.calls, [])

    def test_the_token_request_is_signed_by_the_key(self):
        self.run_upload("--validate-only")
        _, _, _, body = FakePlay.calls[0]
        assertion = dict(x.split("=", 1) for x in body.decode().split("&"))["assertion"]
        header, claims, sig = assertion.split(".")
        pub = subprocess.run(["openssl", "pkey", "-pubout"], input=json.loads(self.key)["private_key"],
                             capture_output=True, text=True, check=True).stdout
        (self.tmp / "pub.pem").write_text(pub)
        (self.tmp / "sig").write_bytes(play_upload.base64.urlsafe_b64decode(sig + "=" * (-len(sig) % 4)))
        ok = subprocess.run(["openssl", "dgst", "-sha256", "-verify", str(self.tmp / "pub.pem"), "-signature",
                             str(self.tmp / "sig")], input=f"{header}.{claims}".encode(), capture_output=True)
        self.assertEqual(ok.returncode, 0, ok.stdout + ok.stderr)
        got = json.loads(play_upload.base64.urlsafe_b64decode(claims + "=" * (-len(claims) % 4)))
        self.assertEqual(got["scope"], "https://www.googleapis.com/auth/androidpublisher")
        self.assertEqual(got["aud"], "https://oauth2.googleapis.com/token")


class Notes(unittest.TestCase):
    def test_the_summary_line_and_the_link(self):
        self.assertEqual(play_upload.play_notes("**Fixes [the](u) `dashboard`.**\n\n### Fixed\n- x\n", "L"),
                         "Fixes the dashboard.\n\nFull notes: L")

    def test_without_a_summary_the_bullets_bold_leads(self):
        self.assertEqual(play_upload.play_notes("### Fixed\n- **A fix,** more\n- **Another.** too\n", ""),
                         "A fix. Another.")

    def test_cut_to_play_limit(self):
        notes = play_upload.play_notes("**" + "word " * 200 + "**", "https://example.com/n")
        self.assertLessEqual(len(notes), 500)
        self.assertIn("…\n\nFull notes: https://example.com/n", notes)

    def test_every_real_section_fits(self):
        changelog = ROOT / "frames/generic-android/CHANGELOG.md"
        for v in re.findall(r"^## \[(\d+\.\d+\.\d+)\]", changelog.read_text(), flags=re.M):
            section = subprocess.run(["bash", str(ROOT / "tools/release/changelog-section.sh"), v, str(changelog)],
                                     capture_output=True, text=True).stdout
            notes = play_upload.play_notes(section, "https://github.com/GlassworksHQ/glassworks/releases/tag/"
                                                    f"generic-android-v{v}")
            self.assertLessEqual(len(notes), 500, v)
            self.assertTrue(notes.split("\n")[0].strip(), v)


if __name__ == "__main__":
    unittest.main()
