"""Unit tests for the zero-ADB vitro-native-dashboard skill scripts (panel_manage, ha_snapshot, vitro_sim)."""
import io
import json
import os
import sys
import tempfile
import threading
import unittest
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
SCRIPTS = ROOT / ".agents/skills/vitro-native-dashboard/scripts"
sys.path.insert(0, str(SCRIPTS))

import ha_snapshot  # noqa: E402
import panel_manage  # noqa: E402
import vitro_sim  # noqa: E402


class _MockServer:
    def __init__(self, handler_cls):
        self.srv = ThreadingHTTPServer(("127.0.0.1", 0), handler_cls)
        self.thread = threading.Thread(target=self.srv.serve_forever, daemon=True)

    def __enter__(self):
        self.thread.start()
        return f"http://127.0.0.1:{self.srv.server_address[1]}", self.srv

    def __exit__(self, *exc):
        self.srv.shutdown()
        self.srv.server_close()


class PanelManageTest(unittest.TestCase):
    def test_info_screen_reload_and_exact_commit_audit(self):
        reloaded = []
        engine_state = {
            "name": "Vitro",
            "vitro_enabled": True,
            "vitro_active": True,
            "sentinel_disabled": False,
            "shown": {"name": "Casa", "mode": "native", "island_count": 0, "islands": []},
            "views": [
                {"name": "Casa", "mode": "native", "island_count": 0, "islands": []},
                {"name": "Luces", "mode": "native", "island_count": 0, "islands": []},
            ],
            "unread_icon_sets": [],
        }

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def _send(self, code, data, ctype="application/json", extra=None):
                self.send_response(code)
                self.send_header("Content-Type", ctype)
                self.send_header("Content-Length", str(len(data)))
                for k, v in (extra or {}).items():
                    self.send_header(k, v)
                self.end_headers()
                self.wfile.write(data)

            def do_GET(self):
                if self.path == "/manage/api/hello":
                    return self._send(200, json.dumps({"glassworks": True, "model": "Dahua VTH"}).encode())
                if self.headers.get("Authorization") != "Bearer gwc_test_token":
                    return self._send(401, json.dumps({"code": "unauthorized"}).encode())
                if self.path == "/manage/api/capabilities":
                    return self._send(200, json.dumps({
                        "panel": {
                            "name": "Kitchen Panel", "frame": "Generic Android", "version": "1.2.0",
                            "git_commit": "0123456789abcdef0123456789abcdef01234567",
                            "display": {"width": 1024, "height": 600, "density": 1.0, "dpi": 160},
                        },
                        "features": {"engine_diagnostics": True, "screen": True},
                    }).encode())
                if self.path.startswith("/manage/api/diagnostics"):
                    return self._send(200, json.dumps({
                        "panel": {"version": "1.2.0", "git_commit": "0123456789abcdef0123456789abcdef01234567"},
                        "engine": engine_state,
                    }).encode())
                if self.path == "/manage/api/health":
                    return self._send(200, json.dumps({
                        "frame": "Generic Android", "version": "1.2.0",
                        "git_commit": "0123456789abcdef0123456789abcdef01234567",
                        "display": {"width": 1024, "height": 600, "density": 1.0, "dpi": 160},
                    }).encode())
                self._send(404, b"{}")

            def do_POST(self):
                if self.headers.get("Authorization") != "Bearer gwc_test_token":
                    return self._send(401, b"{}")
                n = int(self.headers.get("Content-Length") or 0)
                body = json.loads(self.rfile.read(n).decode()) if n else {}
                if self.path == "/manage/api/screen":
                    return self._send(200, b"\xff\xd8\xff\xe0FAKEJPEG", "image/jpeg", {"X-Glassworks-Asleep": "0"})
                if self.path == "/manage/api/action":
                    reloaded.append(body)
                    return self._send(200, json.dumps({"ok": True}).encode())
                self._send(404, b"{}")

        with _MockServer(Handler) as (base, _), tempfile.TemporaryDirectory() as td:
            tok_file = Path(td) / "panel.token"
            tok_file.write_text("gwc_test_token\n", encoding="utf-8")

            out = io.StringIO()
            with mock.patch("sys.stdout", out):
                panel_manage.main(["info", "--panel", base, "--token-file", str(tok_file), "--require-native"])
            self.assertIn("0123456789abcdef0123456789abcdef01234567", out.getvalue())
            self.assertIn("1024x600", out.getvalue())

            # Mixed view triggers exit code 2 under --require-native.
            engine_state["views"][1] = {"name": "Luces", "mode": "mixed", "island_count": 1, "islands": [{"where": "c1", "why": "custom"}]}
            with self.assertRaises(SystemExit) as ctx, mock.patch("sys.stdout", io.StringIO()):
                panel_manage.main(["info", "--panel", base, "--token-file", str(tok_file), "--require-native"])
            self.assertEqual(2, ctx.exception.code)

            # Live screenshot over HTTP (zero adb).
            shot = Path(td) / "shot.jpg"
            with mock.patch("sys.stdout", io.StringIO()):
                panel_manage.main(["screen", "--panel", base, "--token-file", str(tok_file), "--out", str(shot)])
            self.assertEqual(b"\xff\xd8\xff\xe0FAKEJPEG", shot.read_bytes())

            # Reload action over HTTP.
            with mock.patch("sys.stdout", io.StringIO()):
                panel_manage.main(["reload", "--panel", base, "--token-file", str(tok_file)])
            self.assertEqual([{"action": "reload"}], reloaded)

    def test_fetch_auditor_for_commit_validates_and_caches(self):
        fake_script = b"#!/usr/bin/env python3\ndef main():\n    pass\n" + b"# padding\n" * 120

        class RawHandler(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                if self.path.endswith("/audit_vitro_dashboard.py"):
                    self.send_response(200)
                    self.send_header("Content-Length", str(len(fake_script)))
                    self.end_headers()
                    self.wfile.write(fake_script)
                else:
                    self.send_response(404)
                    self.end_headers()

        with _MockServer(RawHandler) as (base, _), tempfile.TemporaryDirectory() as td:
            with self.assertRaises(ValueError):
                panel_manage.fetch_auditor_for_commit("../evil", cache_dir=td, raw_base=base)
            path = panel_manage.fetch_auditor_for_commit("abcdef1234567", cache_dir=td, raw_base=base)
            self.assertTrue(os.path.isfile(path))
            self.assertEqual(fake_script, Path(path).read_bytes())


class HaSnapshotTest(unittest.TestCase):
    def test_rest_and_mcp_snapshot_scrub_secrets_and_summarize(self):
        sample_states = [
            {
                "entity_id": "light.kitchen",
                "state": "on",
                "attributes": {
                    "friendly_name": "Kitchen",
                    "access_token": "super-secret-token",
                    "entity_picture": "/api/camera_proxy/x?token=secret123",
                },
            },
            {
                "entity_id": "light.living",
                "state": "unavailable",
                "attributes": {"friendly_name": "Living Room"},
            },
            {
                "entity_id": "climate.hall",
                "state": "heat",
                "attributes": {"friendly_name": "Hallway", "temperature": 21},
            },
        ]

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def _json(self, obj):
                raw = json.dumps(obj).encode()
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def do_GET(self):
                if self.path == "/api/states":
                    return self._json(sample_states)
                self._json([])

            def do_POST(self):
                n = int(self.headers.get("Content-Length") or 0)
                req = json.loads(self.rfile.read(n).decode())
                m = req["method"]
                if m == "initialize":
                    return self._json({"jsonrpc": "2.0", "id": req["id"], "result": {"protocolVersion": "2024-11-05"}})
                if m == "tools/list":
                    return self._json({"jsonrpc": "2.0", "id": req["id"], "result": {"tools": [{"name": "ha_get_states"}]}})
                if m == "tools/call":
                    return self._json({"jsonrpc": "2.0", "id": req["id"], "result": {"content": [{"type": "text", "text": json.dumps({"states": sample_states})}]}})
                self._json({"jsonrpc": "2.0", "id": req["id"], "result": {}})

        with _MockServer(Handler) as (base, _), tempfile.TemporaryDirectory() as td:
            tok = Path(td) / "ha.token"
            tok.write_text("dummy", encoding="utf-8")
            out_rest = Path(td) / "rest.json"
            summary = Path(td) / "summary.md"
            with mock.patch("sys.stdout", io.StringIO()):
                ha_snapshot.main(["--ha-url", base, "--token-file", str(tok), "--history-hours", "0", "--out", str(out_rest), "--summary", str(summary)])
            saved = json.loads(out_rest.read_text())
            self.assertEqual(3, len(saved))
            kitchen = next(s for s in saved if s["entity_id"] == "light.kitchen")
            self.assertNotIn("access_token", kitchen["attributes"])
            self.assertNotIn("secret123", kitchen["attributes"]["entity_picture"])
            self.assertIn("light.living", summary.read_text())

            # MCP webhook mode produces the exact same sanitized snapshot.
            mcp_file = Path(td) / "mcp.url"
            mcp_file.write_text(base + "/api/webhook/mcp_test", encoding="utf-8")
            out_mcp = Path(td) / "mcp.json"
            with mock.patch("sys.stdout", io.StringIO()):
                ha_snapshot.main(["--mcp-url-file", str(mcp_file), "--out", str(out_mcp)])
            self.assertEqual(saved, json.loads(out_mcp.read_text()))


class VitroSimStandaloneTest(unittest.TestCase):
    def test_standalone_sandbox_serves_dashboard_states_and_sim_controls(self):
        dash = {
            "title": "Beach House",
            "views": [{"path": "home", "title": "Home", "cards": [{"type": "tile", "entity": "light.terrace"}, {"type": "button", "entity": "button.gate"}]}],
        }
        states = {"light.terrace": ("off", {"friendly_name": "Terrace"}), "sun.sun": ("above_horizon", {})}
        srv = vitro_sim.serve_standalone(dash, "beach-house", port=0, states=states, no_frontend=True)
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        try:
            base = f"http://127.0.0.1:{srv.server_address[1]}"
            status = json.loads(urllib.request.urlopen(base + "/sim/status").read())
            self.assertEqual("off", status["light.terrace"])
            self.assertIn("button.gate", status)

            # Mutate state via /sim/state.
            req = urllib.request.Request(
                base + "/sim/state",
                data=json.dumps({"entity_id": "sun.sun", "state": "below_horizon"}).encode(),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            res = json.loads(urllib.request.urlopen(req).read())
            self.assertTrue(res["ok"])
            self.assertEqual("below_horizon", json.loads(urllib.request.urlopen(base + "/sim/status").read())["sun.sun"])

            # Call service via REST and verify /sim/calls records it without touching real devices.
            req2 = urllib.request.Request(
                base + "/api/services/light/toggle",
                data=json.dumps({"entity_id": "light.terrace"}).encode(),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            urllib.request.urlopen(req2).read()
            self.assertEqual("on", json.loads(urllib.request.urlopen(base + "/sim/status").read())["light.terrace"])
            calls = json.loads(urllib.request.urlopen(base + "/sim/calls").read())["calls"]
            self.assertEqual(1, len(calls))
            self.assertEqual(("light", "toggle", ["light.terrace"]), (calls[0]["domain"], calls[0]["service"], calls[0]["entity_ids"]))

            # Reset restores initial state and clears calls.
            urllib.request.urlopen(urllib.request.Request(base + "/sim/reset", data=b"{}", method="POST")).read()
            self.assertEqual("off", json.loads(urllib.request.urlopen(base + "/sim/status").read())["light.terrace"])
            self.assertEqual([], json.loads(urllib.request.urlopen(base + "/sim/calls").read())["calls"])
        finally:
            srv.shutdown()
            srv.server_close()


if __name__ == "__main__":
    unittest.main()
