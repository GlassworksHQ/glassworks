"""Runs the panel guide's own commands (.agents/skills/glassworks-panel/SKILL.md) against a fake panel on this computer."""
import json
import os
import re
import shutil
import stat
import subprocess
import tempfile
import threading
import unittest
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
GUIDE = ROOT / ".agents/skills/glassworks-panel/SKILL.md"
TOKEN = "gwc_fake-Token_1"
API = "/manage/api"


class FakePanel(BaseHTTPRequestHandler):
    """Answers as ManageApi.kt does, for what the guide uses."""

    def log_message(self, *a):
        pass

    def answer(self, status, body, ctype="application/json"):
        raw = body if isinstance(body, bytes) else json.dumps(body, separators=(",", ":")).encode()
        self.send_response(status)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(raw)))
        self.end_headers()
        self.wfile.write(raw)

    def handle_one(self):
        length = int(self.headers.get("Content-Length") or 0)
        body = json.loads(self.rfile.read(length)) if length else None
        path = self.path.removeprefix(API)
        self.server.seen.append((self.command, path, body, self.headers.get("Idempotency-Key")))
        if path == "/hello":
            return self.answer(200, {"api": 1, "glassworks": True, "model": "Fake Panel (Glassworks)"})
        if path == "/clients/enroll":
            return self.answer(202, {"status": "pending", "request_id": "r1", "poll_token": "poll-secret", "verification_code": "ABC-DEF"})
        if path == "/clients/enroll/poll":
            known = (body.get("request_id"), body.get("poll_token")) == ("r1", "poll-secret")
            return self.answer(*(self.server.polls.pop(0) if known else (401, {"code": "unauthorized"})))
        if self.headers.get("Authorization") != f"Bearer {TOKEN}":
            return self.answer(401, {"code": "unauthorized"})
        if self.command == "DELETE" and self.server.broken:
            return self.answer(500, {"code": "persistence_failed"})
        if path == "/screen":
            return self.answer(200, b"\xff\xd8\xff\xe0JPEG", "image/jpeg")
        return self.answer(200, {"ok": True, "path": path})

    do_GET = do_POST = do_DELETE = handle_one


def blocks():
    return re.findall(r"^```sh\n(.*?)^```$", GUIDE.read_text(encoding="utf-8"), re.M | re.S)


@unittest.skipUnless(shutil.which("curl") and shutil.which("sh"), "needs curl and sh")
class PanelGuideTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.home, self.empty = Path(tmp.name, "home"), Path(tmp.name, "empty")
        self.home.mkdir()
        self.empty.mkdir()
        self.panel = ThreadingHTTPServer(("127.0.0.1", 0), FakePanel)
        self.panel.seen, self.panel.polls, self.panel.broken = [], [], False
        threading.Thread(target=self.panel.serve_forever, kwargs={"poll_interval": 0.02}, daemon=True).start()
        self.addCleanup(self.panel.server_close)
        self.addCleanup(self.panel.shutdown)
        self.auth = self.home / ".config/glassworks/192.0.2.40"
        self.variables, *self.steps = blocks()

    def step(self, having, fails=False):
        """Runs the one block that has [having], in a new shell, from an empty folder."""
        found = [b for b in self.steps if having in b]
        self.assertEqual(1, len(found), having)
        script = (self.variables + found[0]).replace("PANEL=http://192.0.2.40:8099", f"PANEL=http://127.0.0.1:{self.panel.server_address[1]}")
        script = re.sub(r"\bsleep \d+", "sleep 0", script)
        r = subprocess.run(["sh", "-c", script], cwd=self.empty, env={"PATH": os.environ["PATH"], "HOME": str(self.home), "NO_PROXY": "*"},
                           capture_output=True, text=True, timeout=60)
        for secret in (TOKEN, "poll-secret"):
            self.assertNotIn(secret, r.stdout + r.stderr)
        self.assertEqual(fails, bool(r.returncode or r.stderr), r.stderr)
        return r.stdout.strip()

    def last(self):
        return self.panel.seen[-1]

    def test_every_step_from_asking_to_giving_the_access_back(self):
        self.assertIn('"glassworks":true', self.step("/api/hello"))
        self.assertEqual("Code: ABC-DEF", self.step('"verification_code"'))
        self.assertEqual({"name": "AI agent", "scopes": ["diagnostics"], "expires_in": 604800, "service": "manage-api"}, self.last()[2])

        self.panel.polls = [(202, {"status": "pending"})] * 2 + [(200, {"status": "approved", "token": TOKEN, "client": {"id": "c1"}})]
        self.assertEqual("200", self.step("enroll/poll"))
        self.assertEqual(["token"], [f.name for f in self.auth.iterdir()])
        token = self.auth / "token"
        self.assertEqual(f"Authorization: Bearer {TOKEN}", token.read_text().strip())
        self.assertEqual([0o600, 0o700], [stat.S_IMODE(p.stat().st_mode) for p in (token, self.auth)])

        change = {"section": "screen", "key": "Turn off when idle", "value": "60"}
        for having, method, path, body in (
            ("settings?section", "GET", "/settings?section=screen", None),
            ("settings/preview", "POST", "/settings/preview", change),
            ("Idempotency-Key", "POST", "/settings", change),
            ('"action":"update"', "POST", "/action", {"action": "update"}),
            ('"action":"install"', "POST", "/action", {"action": "install"}),
            ('"action":"restart"', "POST", "/action", {"action": "restart"}),
            ("-m 5", "GET", "/health", None),
            ("/api/shards", "POST", "/shards", {"id": "photos", "offer": "<its offer>", "uses": "<its uses>"}),
        ):
            with self.subTest(having):
                self.assertIn('"ok":true', self.step(having))
                self.assertEqual((method, path, body), self.last()[:3])
                self.assertEqual("idle-60-1" if having == "Idempotency-Key" else None, self.last()[3])
        # asking for more ends the old token only once the new one is there
        self.panel.polls = [(403, {"code": "enrollment_denied"}), (200, {"token": TOKEN})]
        for status, ended in ("403", 0), ("200", 1):
            self.step('"verification_code"')
            self.assertEqual(status, self.step("enroll/poll"))
            self.assertEqual(ended, sum(command == "DELETE" for command, *_ in self.panel.seen))
            self.assertTrue(token.exists())

        self.assertEqual(3, self.step("/logs?").count('"ok":true'))
        self.assertEqual("200 image/jpeg", self.step("/api/screen"))
        self.assertTrue((self.empty / "panel.jpg").read_bytes().startswith(b"\xff\xd8"))
        self.panel.broken = True
        self.step("-X DELETE -H @\"$AUTH/token\" \"$PANEL/manage/api/clients/self\" && rm", fails=True)
        self.assertTrue(token.exists())
        self.panel.broken = False
        self.step("-X DELETE -H @\"$AUTH/token\" \"$PANEL/manage/api/clients/self\" && rm")
        self.assertEqual(("DELETE", "/clients/self"), self.last()[:2])
        self.assertFalse(token.exists())
        self.assertEqual(["panel.jpg"], [f.name for f in self.empty.iterdir()])

    def test_a_no_from_the_owner_leaves_no_token(self):
        self.step('"verification_code"')
        self.panel.polls = [(403, {"code": "enrollment_denied"})]
        self.assertEqual("403", self.step("enroll/poll"))
        self.assertFalse((self.auth / "token").exists())


if __name__ == "__main__":
    unittest.main()
