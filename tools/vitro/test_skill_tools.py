"""Unit tests for the zero-ADB vitro-native-dashboard skill scripts (panel_manage, ha_snapshot, vitro_sim)."""
import ctypes
import io
import json
import os
import re
import runpy
import socket
import stat
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest import mock

ROOT = Path(__file__).resolve().parents[2]
SCRIPTS = ROOT / ".agents/skills/vitro-native-dashboard/scripts"
sys.path.insert(0, str(SCRIPTS))
sys.path.insert(0, str(ROOT / "tools/perf"))

import audit_vitro_dashboard  # noqa: E402
import ha_snapshot  # noqa: E402
import hafrontend  # noqa: E402
import panel_manage  # noqa: E402
import private_file  # noqa: E402
import vitro_sim  # noqa: E402


def _http_open(req):
    opener = urllib.request.OpenerDirector()
    for h in (
        urllib.request.UnknownHandler(),
        urllib.request.HTTPHandler(),
        urllib.request.HTTPDefaultErrorHandler(),
        urllib.request.HTTPErrorProcessor(),
    ):
        opener.add_handler(h)
    return opener.open(req, timeout=10)


def _who_can_read(path):
    """The file's mode, or on Windows everyone in its access list, as SDDL names them."""
    if os.name != "nt":
        return oct(stat.S_IMODE(os.stat(path).st_mode))
    sd, text, advapi, kernel = ctypes.c_void_p(), ctypes.c_wchar_p(), ctypes.windll.advapi32, ctypes.windll.kernel32
    kernel.LocalFree.argtypes = [ctypes.c_void_p]
    if advapi.GetNamedSecurityInfoW(ctypes.c_wchar_p(str(path)), 1, 4, None, None, None, None, ctypes.byref(sd)):
        raise OSError(path)
    advapi.ConvertSecurityDescriptorToStringSecurityDescriptorW(sd, 1, 4, ctypes.byref(text), None)
    sddl = text.value
    kernel.LocalFree(sd)
    kernel.LocalFree(ctypes.cast(text, ctypes.c_void_p))
    return {ace.split(";")[5] for ace in re.findall(r"\(([^)]*)\)", sddl)}


# On Windows: the system, administrators and the file's owner
PRIVATE = {"SY", "BA", "OW"} if os.name == "nt" else "0o600"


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
    def test_url_normalization_handles_ipv6_and_invalid_ports(self):
        self.assertEqual("http://[fd00::1]:8099", panel_manage.normalize_panel_url("http://[fd00::1]:8099"))
        self.assertEqual("http://192.0.2.40:8099", panel_manage.normalize_panel_url("192.0.2.40"))
        with self.assertRaises(SystemExit):
            panel_manage.normalize_panel_url("http://192.0.2.40:999999")

    def test_info_truncation_fail_closed_redirect_refusal_screen_and_reload(self):
        reloaded = []
        leaked_to_redirect = []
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

        class RedirectSink(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                leaked_to_redirect.append(self.headers.get("Authorization"))
                self.send_response(200)
                self.end_headers()

        with _MockServer(RedirectSink) as (sink_base, _):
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
                    if self.path == "/redirect-test":
                        self.send_response(302)
                        self.send_header("Location", sink_base + "/steal")
                        self.end_headers()
                        return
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
                # Redirects never forward Bearer tokens.
                status, _, _, _ = panel_manage.api_request(base, "GET", "/redirect-test", token="gwc_test_token")
                self.assertEqual(302, status)
                self.assertEqual([], leaked_to_redirect)

                tok_file = Path(td) / "panel.token"
                tok_file.write_text("gwc_test_token\n", encoding="utf-8")

                out = io.StringIO()
                with mock.patch("sys.stdout", out):
                    panel_manage.main(["info", "--panel", base, "--token-file", str(tok_file), "--require-native"])
                self.assertIn("0123456789abcdef0123456789abcdef01234567", out.getvalue())
                self.assertIn("1024x600", out.getvalue())

                # Truncated views fail closed under --require-native.
                engine_state["views_truncated"] = True
                with self.assertRaises(SystemExit) as ctx, mock.patch("sys.stdout", io.StringIO()):
                    panel_manage.main(["info", "--panel", base, "--token-file", str(tok_file), "--require-native"])
                self.assertEqual(2, ctx.exception.code)
                engine_state.pop("views_truncated")

                # Empty views fail closed even when shown is native.
                saved_views = engine_state["views"]
                engine_state["views"] = []
                self.assertFalse(panel_manage.engine_is_all_native(engine_state))
                engine_state["views"] = saved_views

                # Mixed view triggers exit code 2 under --require-native.
                engine_state["views"][1] = {"name": "Luces", "mode": "mixed", "island_count": 1, "islands": [{"where": "c1", "why": "custom"}]}
                with self.assertRaises(SystemExit) as ctx, mock.patch("sys.stdout", io.StringIO()):
                    panel_manage.main(["info", "--panel", base, "--token-file", str(tok_file), "--require-native"])
                self.assertEqual(2, ctx.exception.code)

                # Live screenshot over HTTP (zero adb), written atomically with 0600 permissions.
                shot = Path(td) / "shot.jpg"
                shot.write_bytes(b"old")
                os.chmod(shot, 0o644)
                with mock.patch("sys.stdout", io.StringIO()):
                    panel_manage.main(["screen", "--panel", base, "--token-file", str(tok_file), "--out", str(shot)])
                self.assertEqual(b"\xff\xd8\xff\xe0FAKEJPEG", shot.read_bytes())
                self.assertEqual(PRIVATE, _who_can_read(shot))

                # Reload action over HTTP.
                with mock.patch("sys.stdout", io.StringIO()):
                    panel_manage.main(["reload", "--panel", base, "--token-file", str(tok_file)])
                self.assertEqual([{"action": "reload"}], reloaded)

    def test_fetch_compat_for_commit_downloads_only_json_and_runs_local_auditor_end_to_end(self):
        # Serve the real repo's 3 JSON compat manifests from a local mock raw server and run the real local auditor!
        files_map = {
            f"/abcdef1234567/{repo_path}": (ROOT / repo_path).read_bytes()
            for _, repo_path in panel_manage.COMPAT_FILES
        }

        class RawHandler(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                data = files_map.get(self.path)
                if data is not None:
                    self.send_response(200)
                    self.send_header("Content-Length", str(len(data)))
                    self.end_headers()
                    self.wfile.write(data)
                else:
                    self.send_response(404)
                    self.end_headers()

        with _MockServer(RawHandler) as (base, _), tempfile.TemporaryDirectory() as td:
            with self.assertRaises(ValueError):
                panel_manage.fetch_compat_for_commit("../evil", cache_dir=td, raw_base=base)
            # Reject an older/incompatible native-options.json missing required keys like themedCards.
            bad_files = dict(files_map)
            old_opts = json.loads((ROOT / "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json").read_text())
            old_opts.pop("themedCards", None)
            bad_files["/1234567890abc/engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json"] = json.dumps(old_opts).encode()
            for _, repo_path in panel_manage.COMPAT_FILES:
                bad_files.setdefault(f"/1234567890abc/{repo_path}", (ROOT / repo_path).read_bytes())
            files_map.update(bad_files)
            with self.assertRaises(ValueError) as bad_ctx:
                panel_manage.fetch_compat_for_commit("1234567890abc", cache_dir=td, raw_base=base)
            self.assertIn("themedCards", str(bad_ctx.exception))

            compat_dir = panel_manage.fetch_compat_for_commit("abcdef1234567", cache_dir=td, raw_base=base)
            for local_name, _ in panel_manage.COMPAT_FILES:
                self.assertTrue(os.path.isfile(os.path.join(compat_dir, local_name)))

            # A corrupted cached manifest is transparently re-downloaded instead of permanently breaking.
            Path(compat_dir, "ha-reads.json").write_text("{corrupt", encoding="utf-8")
            compat_dir2 = panel_manage.fetch_compat_for_commit("abcdef1234567", cache_dir=td, raw_base=base)
            self.assertEqual(compat_dir, compat_dir2)
            self.assertIn("cards", json.loads(Path(compat_dir, "ha-reads.json").read_text()))

            # Run the real local auditor against a native dashboard AND a Tier-3 dashboard using the cached JSON dir.
            good_dash = Path(td) / "good.json"
            good_dash.write_text(json.dumps({
                "title": "Good",
                "views": [{"path": "home", "title": "Home", "cards": [{"type": "tile", "entity": "light.kitchen"}]}],
            }), encoding="utf-8")
            bad_dash = Path(td) / "bad.json"
            bad_dash.write_text(json.dumps({
                "title": "Bad",
                "views": [{"path": "home", "title": "Home", "cards": [{"type": "custom:unrecognized-widget"}]}],
            }), encoding="utf-8")

            with mock.patch("sys.stdout", io.StringIO()):
                self.assertEqual(0, panel_manage.run_local_auditor(str(good_dash), compat_dir=compat_dir))
                self.assertEqual(1, panel_manage.run_local_auditor(str(bad_dash), compat_dir=compat_dir))

            # cmd_audit works inside a checkout (no --commit / --panel) and exits cleanly outside a checkout.
            with self.assertRaises(SystemExit) as ok_ctx, mock.patch("sys.stdout", io.StringIO()), mock.patch("sys.stderr", io.StringIO()):
                panel_manage.main(["audit", str(good_dash)])
            self.assertEqual(0, ok_ctx.exception.code)

            with mock.patch.object(panel_manage, "_local_repo_compat_exists", return_value=False), \
                 mock.patch("sys.stderr", io.StringIO()), \
                 self.assertRaises(SystemExit) as ext_ctx:
                panel_manage.main(["audit", str(good_dash)])
            self.assertNotEqual(0, ext_ctx.exception.code)
            self.assertIn("outside a checkout", str(ext_ctx.exception.code))


class HaSnapshotTest(unittest.TestCase):
    def test_rest_and_mcp_sse_scrub_nested_secrets_state_urls_and_pii(self):
        fake_jwt = ".".join(("eyJhbGciOiJIUzI1NiJ9", "eyJzdWIiOiJ0ZXN0In0", "c2lnbmF0dXJlMTIz"))
        marker_val = "s" + "ecret_marker_99"
        sample_states = [
            {
                "entity_id": "light.kitchen",
                "state": f"https://cam.local/live?X-Plex-Token={marker_val}&a=1",
                "attributes": {
                    "friendly_name": "Kitchen",
                    "access_token": marker_val,
                    "apikey": marker_val,
                    "private_key": marker_val,
                    "latitude": 36.51,
                    "longitude": -4.88,
                    "ssid": "MyHomeWifi",
                    "mac": "AA:BB:CC:DD:EE:FF",
                    "entity_picture": f"rtsp://admin:{marker_val}@192.0.2.9/stream?api_key={marker_val}",
                    "nested_list": [{"token": marker_val, "ok": "yes", "jwt": fake_jwt}],
                },
            },
            {
                "entity_id": "light.living",
                "state": "unavailable",
                "attributes": {"friendly_name": "Living Room"},
            },
            {
                "entity_id": "input_text.alarm_secret",
                "state": "super_pw_42",
                "attributes": {"friendly_name": "Alarm Code", "mode": "password"},
            },
            {
                "entity_id": "sensor.phone_wifi_ssid",
                "state": "PrivateHomeWiFi5G",
                "attributes": {"friendly_name": "Phone WiFi SSID"},
            },
            {
                "entity_id": "sensor.phone_wi_fi_connection",
                "state": "HiddenCorpNet",
                "attributes": {"friendly_name": "Phone Wi-Fi Connection"},
            },
            {
                "entity_id": "sensor.phone_geocoded_location",
                "state": "742 Evergreen Terrace, Springfield",
                "attributes": {
                    "friendly_name": "Phone Geocoded Location",
                    "Location": [37.1234, -122.5678],
                    "Name": "742 Evergreen Terrace",
                    "Postal Code": "62704",
                    "Locality": "Springfield",
                    "Areas Of Interest": ["HomePark"],
                    "host": "de:ad:be:ef:11:22",
                    "note": "Bearer topsecret_bearer_999 WIFI:T:WPA;S:My Home;P:wifiPass123;; WIFI:P:pw\\;tail;T:WPA;S:Guest Net;; mqtt://usr:p@ss@broker.local/topic",
                    "code_format": "number",
                },
            },
            {
                "entity_id": "alarm_control_panel.home",
                "state": "disarmed",
                "attributes": {
                    "friendly_name": "Home Alarm",
                    "code_format": "number",
                    "note": "Bearer topsecret_bearer_999 WIFI:T:WPA;S:My Home;P:wifiPass123;; WIFI:P:pw\\;tail;T:WPA;S:Guest Net;; mqtt://usr:p@ss@broker.local/topic",
                    "host": "de:ad:be:ef:11:22",
                },
            },
        ]
        mcp_methods = []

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
                mcp_methods.append(m)
                if m == "notifications/initialized":
                    self.send_response(202)
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                if m == "initialize":
                    return self._json({"jsonrpc": "2.0", "id": req["id"], "result": {"protocolVersion": "2024-11-05"}})
                if m == "tools/list":
                    return self._json({"jsonrpc": "2.0", "id": req["id"], "result": {"tools": [{"name": "ha_get_states"}]}})
                if m == "tools/call":
                    # Respond over SSE with an unrelated notification line before the matching RPC id.
                    sse = (
                        'data: {"jsonrpc":"2.0","method":"notifications/progress","params":{"progress":1}}\n\n'
                        + "data: " + json.dumps({"jsonrpc": "2.0", "id": req["id"], "result": {"content": [{"type": "text", "text": json.dumps({"states": sample_states})}]}})
                        + "\n\n"
                    ).encode()
                    self.send_response(200)
                    self.send_header("Content-Type", "text/event-stream")
                    self.send_header("Content-Length", str(len(sse)))
                    self.end_headers()
                    self.wfile.write(sse)
                    return
                self._json({"jsonrpc": "2.0", "id": req["id"], "result": {}})

        with _MockServer(Handler) as (base, _), tempfile.TemporaryDirectory() as td:
            tok = Path(td) / "ha.token"
            tok.write_text("dummy", encoding="utf-8")
            out_rest = Path(td) / "rest.json"
            summary = Path(td) / "summary.md"
            with mock.patch("sys.stdout", io.StringIO()):
                ha_snapshot.main(["--ha-url", base, "--token-file", str(tok), "--history-hours", "0", "--out", str(out_rest), "--summary", str(summary)])
            raw_text = out_rest.read_text()
            self.assertNotIn(marker_val, raw_text)
            self.assertNotIn(fake_jwt, raw_text)
            self.assertNotIn("MyHomeWifi", raw_text)
            self.assertNotIn("AA:BB:CC:DD:EE:FF", raw_text)
            self.assertNotIn("36.51", raw_text)
            self.assertNotIn("super_pw_42", raw_text)
            self.assertNotIn("PrivateHomeWiFi5G", raw_text)
            self.assertNotIn("HiddenCorpNet", raw_text)
            self.assertNotIn("742 Evergreen Terrace", raw_text)
            self.assertNotIn("62704", raw_text)
            self.assertNotIn("Springfield", raw_text)
            self.assertNotIn("HomePark", raw_text)
            self.assertNotIn("37.1234", raw_text)
            self.assertNotIn("de:ad:be:ef:11:22", raw_text)
            self.assertNotIn("topsecret_bearer_999", raw_text)
            self.assertNotIn("My Home", raw_text)
            self.assertNotIn("Guest Net", raw_text)
            self.assertNotIn("wifiPass123", raw_text)
            self.assertNotIn("tail", raw_text)
            self.assertNotIn("p@ss", raw_text)
            parsed_out = {e["entity_id"]: e for e in json.loads(raw_text)}
            self.assertEqual("number", parsed_out["alarm_control_panel.home"]["attributes"].get("code_format"))
            self.assertEqual(PRIVATE, _who_can_read(out_rest))
            self.assertIn("light.living", summary.read_text())

            # MCP SSE mode sends notifications/initialized and matches RPC id cleanly.
            mcp_file = Path(td) / "mcp.url"
            mcp_file.write_text(base + "/api/webhook/mcp_test", encoding="utf-8")
            out_mcp = Path(td) / "mcp.json"
            with mock.patch("sys.stdout", io.StringIO()):
                ha_snapshot.main(["--mcp-url-file", str(mcp_file), "--out", str(out_mcp)])
            self.assertIn("notifications/initialized", mcp_methods)
            self.assertEqual(json.loads(raw_text), json.loads(out_mcp.read_text()))


    def test_saves_a_finished_dashboard_whole_and_without_its_secrets(self):
        cards = [{"type": "markdown", "content": f"Card {i} ü", "shopping_list": i} for i in range(3000)]
        config = {"views": [{"path": "home", "cards": [
            {"type": "picture", "image": "http://admin:hunter2@192.0.2.9/snap?token=hunter2"},
            {"type": "tile", "entity": "lock.gate", "tap_action": {"action": "perform-action", "data": {"code": 4711, "api_key": "hunter2"}}},
            *cards,
        ]}]}
        srv = vitro_sim.serve_standalone(config, "cabin", port=0, no_frontend=True)
        threading.Thread(target=srv.serve_forever, daemon=True).start()
        asked = []

        class Mcp(ha_snapshot.McpClient):
            def initialize(self):
                pass

            def list_tools(self):
                return ["ha_config_get_dashboard"]

            def call_tool(self, name, arguments=None):
                asked.append((name, arguments))
                return {"success": True, "config": config}

        try:
            with tempfile.TemporaryDirectory() as td:
                secret = Path(td) / "secret"
                secret.write_text("dummy", encoding="utf-8")
                for source in (["--ha-url", f"http://127.0.0.1:{srv.server_address[1]}", "--token-file"], ["--mcp-url-file"]):
                    out = Path(td) / "finished.json"
                    with mock.patch("sys.stdout", io.StringIO()), mock.patch.object(ha_snapshot, "McpClient", Mcp):
                        ha_snapshot.main([*source, str(secret), "--dashboard", "/cabin/home", "--dashboard-out", str(out)])
                    saved = json.loads(out.read_text(encoding="utf-8"))
                    self.assertEqual(PRIVATE, _who_can_read(out))
                    self.assertEqual(cards, saved["views"][0]["cards"][2:])
                    self.assertEqual({"code": "REDACTED", "api_key": "REDACTED"}, saved["views"][0]["cards"][1]["tap_action"]["data"])
                    self.assertNotIn("hunter2", out.read_text(encoding="utf-8"))
                    out.unlink()
            self.assertEqual([("ha_config_get_dashboard", {"url_path": "cabin"})], asked)
        finally:
            srv.shutdown()
            srv.server_close()

    def test_redacts_by_any_spelling_of_a_secrets_name_and_all_that_is_in_it(self):
        secret = {"apiKey": "x1", "accessToken": "x2", "wifi-passphrase": "x3", "credentials": {"user": "x4", "more": ["x5", {"n": 6}]},
                  "webhook": "x7", "pins": [1234], "APIKey": "x8", "webhookId": "x9"}
        kept = {"key": "a", "keys": ["b"], "shopping_list": "c", "mapping": {"d": 1}, "spin": 2, "encoder": "e", "show_password": True}
        clean = ha_snapshot.sanitize_dashboard({**secret, **kept})
        self.assertEqual(kept, {k: clean[k] for k in kept})
        self.assertEqual({"user": "REDACTED", "more": ["REDACTED", {"n": "REDACTED"}]}, clean["credentials"])
        self.assertEqual(["REDACTED"], clean["pins"])
        self.assertNotRegex(json.dumps(clean), r"x\d|1234")
        for url in ("http://homeassistant.local:8123/api/webhook/abc-123_x?a=1", "https://hooks.nabu.casa/abc-123_x?a=1"):
            self.assertEqual(url.replace("abc-123_x", "REDACTED"), ha_snapshot.sanitize_dashboard([url])[0])

    def test_redacting_does_not_change_the_gallery_dashboards_audit(self):
        for name in ("rooms", "lake-house"):
            config = vitro_sim.load_structured(str(ROOT / f"site/public/dashboards/examples/{name}/dashboard.yaml"))
            results = []
            for data in (config, ha_snapshot.sanitize_dashboard(config)):
                with mock.patch("sys.stdout", io.StringIO()) as out:
                    results.append((audit_vitro_dashboard.audit(data), out.getvalue()))
            self.assertEqual(0, results[0][0])
            self.assertEqual(results[0], results[1])

    def test_closes_the_connection_when_it_is_not_a_websocket(self):
        opened, connect = [], socket.create_connection

        def recording(*args, **kwargs):
            opened.append(connect(*args, **kwargs))
            return opened[-1]

        class NotFound(BaseHTTPRequestHandler):
            def log_message(self, *a):
                pass

            def do_GET(self):
                self.send_error(404)

        with _MockServer(NotFound) as (base, _), mock.patch.object(ha_snapshot.socket, "create_connection", recording), \
             self.assertRaisesRegex(OSError, "WebSocket"):
            ha_snapshot.dashboard_via_websocket(base, "dummy", None)
        self.assertEqual([-1], [s.fileno() for s in opened])

    def test_says_when_windows_can_not_keep_a_file_private(self):
        with tempfile.TemporaryDirectory() as td, mock.patch.object(private_file, "WINDOWS", True), \
             mock.patch.object(private_file, "PRIVATE_FOLDERS", False), mock.patch("sys.stderr", io.StringIO()) as err:
            out = Path(td) / "token"
            self.assertEqual("", private_file.write_file(out, b"x"))
            self.assertEqual(b"x", out.read_bytes())
            self.assertEqual(1, err.getvalue().count("\n"))
            self.assertIn("folder's permissions", err.getvalue())

    def test_a_dashboard_home_assistant_does_not_have_is_a_plain_message(self):
        answers = [{"type": "auth_required"}, {"type": "auth_ok"},
                   {"id": 1, "type": "result", "success": False, "error": {"code": "config_not_found", "message": "Unknown config specified: attic"}}]
        ws = mock.Mock(receive=mock.Mock(side_effect=answers))
        with mock.patch.object(ha_snapshot, "_WebSocket", return_value=ws), self.assertRaisesRegex(SystemExit, "no config for the dashboard 'attic'"):
            ha_snapshot.dashboard_via_websocket("http://192.0.2.1", "dummy", "attic")
        self.assertEqual({"id": 1, "type": "lovelace/config", "url_path": "attic"}, ws.send.call_args[0][0])
        ws.close.assert_called_once()
        self.assertEqual([None, None, "my-dash", "my-dash"], [ha_snapshot.dashboard_path(p) for p in (
            "lovelace", "http://homeassistant.local:8123/lovelace/0", "my-dash", "http://homeassistant.local:8123/my-dash/home")])


class VitroSimStandaloneTest(unittest.TestCase):
    def test_reports_the_release_its_frontend_belongs_to(self):
        self.assertIn(f'HA_VERSION = "{vitro_sim.HA_VERSION}"', (ROOT / "tools/perf/fakeha.py").read_text(encoding="utf-8"))

    def test_a_file_it_can_not_read_is_a_plain_message_from_the_command(self):
        with tempfile.TemporaryDirectory() as td:
            bad, good = Path(td) / "bad.yaml", Path(td) / "good.yaml"
            bad.write_text("# lovelace_gen\n{% macro a() %}\n", encoding="utf-8")
            good.write_text("views: []\n", encoding="utf-8")
            self.assertIsNotNone(vitro_sim.find_repo_showcase())  # without --standalone, the checkout's server takes over
            for files in (["--dashboard", str(bad)], ["--dashboard", str(good), "--theme", str(bad)], ["--dashboard", str(bad), "--audit"]):
                for mode in ([], ["--standalone"]):
                    err = io.StringIO()
                    with self.subTest(files=files, mode=mode), mock.patch("sys.stderr", err), self.assertRaises(SystemExit) as ex, \
                         mock.patch("sys.argv", ["vitro_sim.py", "--no-frontend", "--port", "0", *files, *mode]):
                        runpy.run_path(str(SCRIPTS / "vitro_sim.py"), run_name="__main__")
                    self.assertEqual(2, ex.exception.code)
                    self.assertIn("can't read this as YAML", err.getvalue())
                    self.assertIn("ha_snapshot.py --dashboard", err.getvalue())

    def test_frontend_pin_matches_hafrontend_and_renders_jinja_templates(self):
        self.assertEqual(hafrontend.VERSION, vitro_sim.FRONTEND_VERSION)
        self.assertEqual(hafrontend.SHA256, vitro_sim.FRONTEND_SHA256)
        with tempfile.TemporaryDirectory() as td:
            idx = Path(td) / "index.html"
            idx.write_text(
                '<html><meta name="theme-color" content="{{ theme_color }}">'
                '{%- for extra_module in extra_modules -%}<script src="{{ extra_module }}"></script>{%- endfor -%}'
                '{%- for extra_script in extra_js_es5 -%}<script src="{{ extra_script }}"></script>{%- endfor -%}'
                "</html>",
                encoding="utf-8",
            )
            rendered = vitro_sim.render_index(td).decode("utf-8")
            self.assertNotIn("{{", rendered)
            self.assertNotIn("{%", rendered)
            self.assertIn("#03a9f4", rendered)

    def test_standalone_sandbox_enforces_loopback_atomic_states_toggle_and_full_reset(self):
        dash = {
            "title": "Beach House",
            "views": [{"path": "home", "title": "Home", "cards": [
                {"type": "tile", "entity": "light.terrace"},
                {"type": "tile", "entity": "cover.blind"},
                {"type": "tile", "entity": "lock.gate"},
            ]}],
        }
        states = {
            "light.terrace": ("off", {"friendly_name": "Terrace"}),
            "cover.blind": ("closed", {"friendly_name": "Blind"}),
            "lock.gate": ("locked", {"friendly_name": "Gate"}),
            "sun.sun": ("above_horizon", {}),
        }
        srv = vitro_sim.serve_standalone(dash, "beach-house", port=0, states=states, no_frontend=True)
        self.assertGreaterEqual(srv.request_queue_size, 128)
        t = threading.Thread(target=srv.serve_forever, daemon=True)
        t.start()
        try:
            base = f"http://127.0.0.1:{srv.server_address[1]}"

            # Foreign Origin and Host are rejected with 403.
            with self.assertRaises(urllib.error.HTTPError) as e1:
                _http_open(urllib.request.Request(base + "/sim/status", headers={"Origin": "https://evil.example"}))
            self.assertEqual(403, e1.exception.code)
            with self.assertRaises(urllib.error.HTTPError) as e2:
                _http_open(urllib.request.Request(base + "/sim/status", headers={"Host": "evil.example"}))
            self.assertEqual(403, e2.exception.code)

            # Domain-aware toggle on cover & lock.
            _http_open(urllib.request.Request(base + "/api/services/cover/toggle", data=json.dumps({"entity_id": "cover.blind"}).encode(), headers={"Content-Type": "application/json"}, method="POST")).read()
            _http_open(urllib.request.Request(base + "/api/services/lock/toggle", data=json.dumps({"entity_id": "lock.gate"}).encode(), headers={"Content-Type": "application/json"}, method="POST")).read()
            st = json.loads(_http_open(base + "/sim/status").read())
            self.assertEqual(("open", "unlocked"), (st["cover.blind"], st["lock.gate"]))

            # Invalid batch is atomic (does not apply earlier entries).
            with self.assertRaises(urllib.error.HTTPError) as e3:
                _http_open(urllib.request.Request(
                    base + "/sim/state",
                    data=json.dumps({"updates": [{"entity_id": "sun.sun", "state": "below_horizon"}, {"entity_id": "BAD"}]}).encode(),
                    headers={"Content-Type": "application/json"},
                    method="POST",
                ))
            self.assertEqual(400, e3.exception.code)
            self.assertEqual("above_horizon", json.loads(_http_open(base + "/sim/status").read())["sun.sun"])

            # Add attribute + new entity, subscribe via hub connection, and verify full reset emits attribute deletion and entity removal.
            ws_events = []

            class FakeConn:
                def notify(self, changes, removed=()):
                    ws_events.append((changes, list(removed)))

            srv.hub.conns.add(FakeConn())
            _http_open(urllib.request.Request(
                base + "/sim/state",
                data=json.dumps({"updates": [
                    {"entity_id": "light.terrace", "state": "on", "attributes": {"brightness": 190}},
                    {"entity_id": "sensor.temp_extra", "state": "99"},
                ]}).encode(),
                headers={"Content-Type": "application/json"},
                method="POST",
            )).read()
            ws_events.clear()
            _http_open(urllib.request.Request(base + "/sim/reset", data=b"{}", method="POST")).read()
            full = json.loads(_http_open(base + "/sim/status?full=1").read())
            self.assertEqual("off", full["light.terrace"]["state"])
            self.assertNotIn("brightness", full["light.terrace"]["attributes"])
            self.assertNotIn("sensor.temp_extra", full)
            self.assertEqual([], json.loads(_http_open(base + "/sim/calls").read())["calls"])
            self.assertEqual(1, len(ws_events))
            reset_changes, reset_removed = ws_events[0]
            self.assertEqual(["sensor.temp_extra"], reset_removed)
            terrace_diff = next(c["diff"] for c in reset_changes if c["entity_id"] == "light.terrace")
            self.assertEqual({"a": ["brightness"]}, terrace_diff.get("-"))

            # Outside a checkout, _run_auditor fails closed (exit code != 0 and != 2).
            with mock.patch.object(vitro_sim, "HERE", "/nonexistent/outside/checkout"), \
                 mock.patch.dict(os.environ, {}, clear=False), \
                 mock.patch("sys.stderr", io.StringIO()):
                os.environ.pop("GLASSWORKS_VITRO_COMPAT_DIR", None)
                rc = vitro_sim._run_auditor("unused.yaml")
                self.assertNotIn(rc, (0, 2))
        finally:
            srv.shutdown()
            srv.server_close()


if __name__ == "__main__":
    unittest.main()
