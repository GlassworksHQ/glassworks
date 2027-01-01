"""python3 -m unittest discover -s tools/perf/test

The fake Home Assistant (fakeha.py) against the traffic HA's real frontend sent it
(test/fakeha-traffic.json): every recorded command gets an answer, and the answers the frontend
depends on have the shape it reads. Runs on a stub frontend: no download."""
import base64
import re
import http.client
import json
import os
import socket
import struct
import sys
import threading
import time
import unittest
from unittest import mock
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
os.environ.setdefault("GW_PERF_FRONTEND", os.path.join(HERE, "stub_frontend"))
# Camera segments: a stub folder of numbered files (the fake only serves bytes; no ffmpeg here).
import tempfile  # noqa: E402
STUB_CAMERA = tempfile.mkdtemp(prefix="clarity-camera-")
for _prof in ("720p", "360p"):
    os.makedirs(os.path.join(STUB_CAMERA, _prof))
    with open(os.path.join(STUB_CAMERA, _prof, "init.mp4"), "wb") as _f:
        _f.write(b"init-" + _prof.encode())
    for _n in range(120):
        with open(os.path.join(STUB_CAMERA, _prof, f"seg{_n:03d}.m4s"), "wb") as _f:
            _f.write(f"seg{_n:03d}-{_prof}".encode())
# The MJPEG pictures (camera.mjpeg_frames reads them when they are there): two stub "JPEGs" a profile.
sys.path.insert(0, os.path.dirname(HERE))
import camera  # noqa: E402
os.makedirs(os.path.join(STUB_CAMERA, "mjpeg"))
for _prof in ("720p", "360p"):
    with open(os.path.join(STUB_CAMERA, "mjpeg", camera.mjpeg_name(_prof)), "wb") as _f:
        _f.write(b"\xff\xd8one-" + _prof.encode() + b"\xff\xd9\xff\xd8two-" + _prof.encode() + b"\xff\xd9")
os.environ["GW_PERF_CAMERA"] = STUB_CAMERA
sys.path.insert(0, os.path.dirname(HERE))
import dashboards as D  # noqa: E402
import fakeha  # noqa: E402
import report as R  # noqa: E402


class WS:
    """A minimal websocket client: text frames, masked as a browser sends them."""

    def __init__(self, port, rcvbuf=None):
        self.sock = socket.socket()
        if rcvbuf:                  # a small receive window: a frontend that stops reading backs the fake up sooner
            self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, rcvbuf)
        self.sock.settimeout(10)
        self.sock.connect(("127.0.0.1", port))
        key = base64.b64encode(os.urandom(16)).decode()
        self.sock.sendall((f"GET /api/websocket HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\n"
                           f"Connection: Upgrade\r\nSec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n").encode())
        head = b""
        while b"\r\n\r\n" not in head:
            head += self.sock.recv(1)
        assert b" 101 " in head.split(b"\r\n")[0], head
        assert fakeha.ws_accept(key).encode() in head
        self.next_id = 1
        self.held = []          # messages read while waiting for another one

    def send(self, obj):
        data = json.dumps(obj).encode()
        mask = os.urandom(4)
        n = len(data)
        head = bytes([0x81]) + (bytes([0x80 | n]) if n < 126 else bytes([0x80 | 126]) + struct.pack(">H", n))
        self.sock.sendall(head + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))

    def recv(self, timeout=10):
        if self.held:
            return self.held.pop(0)
        self.sock.settimeout(timeout)
        op, data = fakeha.ws_read(self.sock)
        return json.loads(data)

    def call(self, msg):
        """Send a command; return its result and any events that came with it."""
        mid = self.next_id
        self.next_id += 1
        self.send(dict(msg, id=mid))
        result, events, others = None, [], []
        deadline = time.time() + 5
        try:
            while time.time() < deadline:
                # After the result, a subscription's first event (if it sends one) comes at once.
                m = self.recv(0.5 if result is not None else 5)
                if m.get("id") != mid:
                    others.append(m)
                    continue
                if m["type"] == "pong":
                    return m, events
                if m["type"] == "result":
                    result = m
                    if not m.get("success") or not msg["type"].startswith(
                            ("subscribe", "frontend/subscribe", "persistent_notification/subscribe", "labs/subscribe", "history/stream",
                             "logbook/event_stream")):
                        return result, events
                elif m["type"] == "event":
                    events.append(m)
                    return result, events
        except (socket.timeout, TimeoutError):
            pass
        finally:
            self.held = others + self.held
        return result, events


class FakeHA(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.srv = fakeha.serve(0)
        cls.port = cls.srv.server_address[1]
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()
        with open(os.path.join(HERE, "fakeha-traffic.json")) as f:
            cls.traffic = json.load(f)

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()
        cls.srv.server_close()

    def setUp(self):
        # Each test's view its own nonce, as the runner gives each view one: a stopped view's nonce is stale after.
        self.nonce = os.urandom(4).hex()

    def http(self, method, path, body=None, headers=None):
        """One request on its own connection: (status, Location, body, Cache-Control)."""
        conn = http.client.HTTPConnection("127.0.0.1", self.port)
        try:
            conn.request(method, path, body, headers or {})
            r = conn.getresponse()
            return r.status, r.getheader("Location"), r.read(), r.getheader("Cache-Control")
        finally:
            conn.close()

    def connect(self, rcvbuf=None):
        ws = WS(self.port, rcvbuf)
        self.addCleanup(ws.sock.close)
        self.assertEqual(ws.recv()["type"], "auth_required")
        ws.send({"type": "auth", "access_token": "clarity-access"})
        self.assertEqual(ws.recv(), {"type": "auth_ok", "ha_version": fakeha.HA_VERSION})
        return ws

    def test_every_command_the_frontend_sent_is_answered(self):
        ws = self.connect()
        for msg in self.traffic["messages"]:
            with self.subTest(msg["type"]):
                result, _ = ws.call(msg)
                self.assertIsNotNone(result, msg)
                self.assertNotEqual((result.get("error") or {}).get("code"), "unknown_command", msg)
                if result["type"] == "result":
                    self.assertTrue(result["success"], (msg, result))

    def test_the_answers_the_frontend_reads(self):
        ws = self.connect()
        panels, _ = ws.call({"type": "get_panels"})
        # The router falls back to "home" (this release's default panel) before the panels arrive.
        self.assertIn("home", panels["result"])
        self.assertIn("clarity-ref", panels["result"])
        cfg, _ = ws.call({"type": "lovelace/config", "url_path": "clarity-ref", "force": False})
        # One dashboard: the start view (where a restart lands), then the four reference views and the HLS copies.
        self.assertEqual([(v["path"], len(v["cards"])) for v in cfg["result"]["views"]],
                         [("start", 23), ("light", 20), ("typical-nocam", 50), ("typical", 50), ("heavy", 120), ("typical-hls", 50),
                          ("heavy-hls", 120)])
        res, ev = ws.call({"type": "subscribe_entities"})
        self.assertIn("light.living_room", ev[0]["event"]["a"])
        self.assertEqual(set(ev[0]["event"]["a"]["sensor.clarity_0"]), {"s", "a", "c", "lc", "lu"})

    def test_each_camera_is_a_plain_one_on_a_device_of_its_own(self):
        """As HA lists an ONVIF camera: a maker and a model, no doorbell, and the name it always had. Nothing else is
        in the registries, so no other card, name, icon or request can come from them."""
        ws = self.connect()
        states = {s["entity_id"]: s for s in ws.call({"type": "get_states"})[0]["result"]}
        cameras = {e for e in states if e.startswith("camera.")}
        entities = ws.call({"type": "config/entity_registry/list_for_display"})[0]["result"]["entities"]
        devices = {d["id"]: d for d in ws.call({"type": "config/device_registry/list"})[0]["result"]}
        self.assertEqual({e["ei"] for e in entities}, cameras)
        self.assertEqual(len(entities), len(cameras))
        self.assertEqual(sorted(e["di"] for e in entities), sorted(devices))
        for e in entities:
            self.assertEqual(set(e), {"ei", "pl", "lb", "di", "np", "en"}, "no translation key, icon, area or category")
            self.assertEqual(e["lb"], [])
            d = devices[e["di"]]
            self.assertEqual(f"{d['name']} {e['en']}", states[e["ei"]]["attributes"]["friendly_name"])
            self.assertTrue(d["manufacturer"])
            self.assertIn("camera", d["model"].lower())
            self.assertRegex(d["id"], r"\A[0-9a-f]{32}\Z")
            self.assertEqual((d["entry_type"], d["area_id"], d["parent_device_id"]), (None, None, None))
            cap = ws.call({"type": "camera/capabilities", "entity_id": e["ei"]})[0]["result"]
            self.assertIs(cap["two_way_audio"], False)
        self.assertNotRegex(json.dumps([entities, list(devices.values())]).lower(), "doorbell|intercom|event\\.")
        # The same answer every time, and small beside the states every start reads too.
        self.assertEqual(D.device_registry(), D.device_registry())
        size = len(json.dumps([entities, list(devices.values())]))
        self.assertLess(size, len(json.dumps(list(states.values()))) / 20)

    def test_the_more_info_dialogs_entities_and_their_commands(self):
        """Clarity v3 (#211): the dialogs' entities are in the home (the thermostat on no card), each
        dialog's registry entry is answered as HA answers an entity without one, and the sensor's
        history covers the 24 h its dialog asks for. None is an unknown command or a failure."""
        with open(os.path.join(os.path.dirname(HERE), "page", "tiers.json")) as f:
            dialogs = json.load(f)["DIALOG"]["entities"]
        ws = self.connect()
        _, ev = ws.call({"type": "subscribe_entities"})
        states = ev[0]["event"]["a"]
        for d in dialogs:
            self.assertIn(d["entity"], states)
            res, _ = ws.call({"type": "config/entity_registry/get", "entity_id": d["entity"]})
            self.assertEqual((res["success"], res["error"]["code"]), (False, "not_found"), d)
        self.assertEqual(states["climate.clarity_0"]["s"], "heat")
        self.assertIn("climate", ws.call({"type": "get_config"})[0]["result"]["components"])
        cards = json.dumps(D.lovelace(D.DASHBOARD))
        self.assertNotIn("climate.clarity_0", cards)
        now = time.time()
        start = time.strftime("%Y-%m-%dT%H:%M:%S.000Z", time.gmtime(now - 86400))
        _, ev = ws.call({"type": "history/stream", "entity_ids": ["sensor.clarity_10"], "start_time": start,
                         "minimal_response": True, "no_attributes": True})
        self.assertEqual(len(ev[0]["event"]["states"]["sensor.clarity_10"]), 96)
        self.assertNotIn("config/entity_registry/get", fakeha.Handler.hub.unknown)
        # Vitro's native sheet asks the recorder's way (HaDashboardClient.fetchHistory): the same points, as a result.
        res, _ = ws.call({"type": "history/history_during_period", "entity_ids": ["sensor.clarity_10"], "start_time": start,
                          "minimal_response": True, "no_attributes": True, "significant_changes_only": False})
        pts = res["result"]["sensor.clarity_10"]
        self.assertEqual(len(pts), 96)
        self.assertTrue(all(float(p["s"]) and p["lu"] > 0 for p in pts))
        self.assertNotIn("history/history_during_period", fakeha.Handler.hub.unknown)

    def test_logbook_stream_as_more_info_subscribes(self):
        """The Activity section of a More Info dialog (HA's and Vitro's) subscribes to `logbook/event_stream`: the fixed
        home logs nothing, so its first message is an empty history (HA's "No activity found"), never an unknown command."""
        ws = self.connect()
        start = time.strftime("%Y-%m-%dT%H:%M:%S.000Z", time.gmtime(time.time() - 86400))
        end = time.strftime("%Y-%m-%dT%H:%M:%S.000Z", time.gmtime(time.time() + 365 * 86400))
        res, ev = ws.call({"type": "logbook/event_stream", "start_time": start, "end_time": end,
                           "entity_ids": ["binary_sensor.clarity_door"]})
        self.assertTrue(res["success"])
        self.assertEqual(ev[0]["event"]["events"], [])
        self.assertTrue(ev[0]["event"]["partial"])
        self.assertNotIn("logbook/event_stream", fakeha.Handler.hub.unknown)

    def test_statistics_metadata_as_the_recorder_answers_it(self):
        """A sensor's More Info that asks the recorder (Vitro's, HA's with `recorder` loaded) gets its metadata: one
        entry per reference sensor with a state class, mean for a measurement, sum for a total; none for the rest. Never
        an unknown command (the graded S1 Vitro run 2's only provisional reason)."""
        ws = self.connect()
        res, _ = ws.call({"type": "recorder/get_statistics_metadata",
                          "statistic_ids": ["sensor.clarity_10", "sensor.clarity_1", "light.living_room", "sensor.nope"]})
        self.assertTrue(res["success"])
        by = {m["statistic_id"]: m for m in res["result"]}
        self.assertEqual(sorted(by), ["sensor.clarity_1", "sensor.clarity_10"])
        st = D.states()
        for sid, m in by.items():
            mean = st[sid]["attributes"]["state_class"] == "measurement"
            self.assertEqual((m["has_mean"], m["has_sum"], m["source"]), (mean, not mean, "recorder"), sid)
            self.assertEqual(m["statistics_unit_of_measurement"], st[sid]["attributes"]["unit_of_measurement"])
        self.assertNotIn("recorder/get_statistics_metadata", fakeha.Handler.hub.unknown)
        # HA's own dialog checks the recorder first; the fake doesn't list it, so on the web engine it never asks.
        self.assertNotIn("recorder", ws.call({"type": "get_config"})[0]["result"]["components"])

    def test_get_icons_as_ha_core_answers_it(self):
        """#780: HA's icons.json for each loaded integration (haicons.py), so the frontend draws HA's
        default icons; a category HA doesn't take is refused as HA refuses it."""
        ws = self.connect()
        res, _ = ws.call({"type": "frontend/get_icons", "category": "entity_component"})
        icons = res["result"]["resources"]
        self.assertEqual(icons["light"]["_"]["default"], "mdi:lightbulb")
        self.assertEqual(icons["sensor"]["temperature"]["default"], "mdi:thermometer")
        self.assertEqual(icons, D.icons("entity_component"))
        res, _ = ws.call({"type": "frontend/get_icons", "category": "services", "integration": "light"})
        self.assertEqual(res["result"]["resources"]["light"]["toggle"], {"service": "mdi:lightbulb"})
        res, _ = ws.call({"type": "frontend/get_icons", "category": "entity", "integration": ["light"]})
        self.assertEqual(res["result"], {"resources": {}})
        res, _ = ws.call({"type": "frontend/get_icons", "category": "lights"})
        self.assertEqual((res["success"], res["error"]["code"]), (False, "invalid_format"))
        self.assertNotIn("frontend/get_icons", fakeha.Handler.hub.unknown)

    def test_the_toggle_flips_the_light(self):
        ws = self.connect()
        _, ev = ws.call({"type": "subscribe_entities"})
        before = ev[0]["event"]["a"]["light.living_room"]["s"]
        ws.call({"type": "call_service", "domain": "light", "service": "toggle", "service_data": {"entity_id": "light.living_room"}})
        deadline = time.time() + 3
        while time.time() < deadline:
            m = ws.recv()
            if m.get("type") == "event" and "c" in m["event"] and "light.living_room" in m["event"]["c"]:
                self.assertNotEqual(m["event"]["c"]["light.living_room"]["+"]["s"], before)
                return
        self.fail("no state change after the toggle")

    def test_the_live_stream_reaches_subscribers_with_its_slot_in_each_context(self):
        ws = self.connect()
        ws.call({"type": "subscribe_entities"})
        status, _, body, _ = self.http("GET", f"/clarity/live?nonce={self.nonce}")
        self.assertEqual(status, 200)
        gen = json.loads(body)["gen"]
        got, deadline = [], time.time() + 3
        while time.time() < deadline and len(got) < 4:
            m = ws.recv()
            if m.get("type") == "event" and "c" in m["event"]:
                got.extend((e, d["+"]["c"]) for e, d in m["event"]["c"].items())
        self.http("GET", f"/clarity/still?nonce={self.nonce}")
        self.assertGreaterEqual(len(got), 4)
        self.assertEqual(len({c for _, c in got}), len(got))          # every change its own context
        # The harness's SLOT pattern: kind, this stream's generation, the change's number in order.
        slots = [re.fullmatch(r"01JC1ARITY([SF])(\d{5})(\d{6})(\d{4})", c).groups() for _, c in got]
        self.assertEqual({int(g) for _, g, _, _ in slots}, {gen})
        sensors = [int(k) for kind, _, k, _ in slots if kind == "S"]
        self.assertEqual(sensors, list(range(1, len(sensors) + 1)))
        self.assertTrue(all(int(late) < 1000 for *_, late in slots))      # how late each went out, in ms

    def test_a_frontend_that_stops_reading_holds_back_no_other(self):
        """METIS, 2026-12-05: the live stream wrote to every frontend's socket itself, so one whose socket
        backed up held every later change, for every frontend. Each connection now sends on its own."""
        panel = self.connect()
        panel.call({"type": "subscribe_entities"})
        stalled = self.connect(rcvbuf=4096)
        stalled.call({"type": "subscribe_entities"})
        # About 6 MB of states it never reads, more than any TCP send buffer takes (Linux autotunes up to 4 MB): the
        # fake's send to it blocks. Checked below, so the test can't pass on a platform that absorbs it all.
        for n in range(24):
            stalled.send({"id": 100 + n, "type": "get_states"})
        time.sleep(0.5)
        status, _, body, _ = self.http("GET", f"/clarity/live?nonce={self.nonce}")
        gen, got = json.loads(body)["gen"], []
        deadline = time.time() + 2.5
        try:
            while time.time() < deadline:
                m = panel.recv(max(0.1, deadline - time.time()))
                for d in ((m.get("event") or {}).get("c") or {}).values():
                    slot = re.fullmatch(r"01JC1ARITY([SF])(\d{5})(\d{6})(\d{4})", d["+"].get("c", ""))
                    if slot and int(slot[2]) == gen:
                        got.append((slot[1], int(slot[3]), int(slot[4])))
        except (socket.timeout, TimeoutError):
            pass
        finally:
            backed_up = [c.pending for c in list(fakeha.Handler.hub.conns) if c.pending > 0]
            stalled.sock.close()
            self.http("GET", f"/clarity/still?nonce={self.nonce}")
        self.assertTrue(backed_up, "the stalled frontend's connection never backed up: the test proves nothing")
        sensors = [k for kind, k, _ in got if kind == "S"]
        self.assertGreaterEqual(len(sensors), 8, got)                    # 5 a second: about 12 in 2.5 s
        self.assertEqual(sensors, list(range(1, len(sensors) + 1)))
        self.assertLess(max(late for *_, late in got), R.STREAM_LATE_MS, got)

    def test_websockets_not_signed_in_are_capped_and_timed_out(self):
        """Sourcery on #1569: with --bind on the LAN, anyone there could open websockets and never sign in, each
        holding threads. At most PREAUTH_MAX wait to sign in, each for AUTH_TIMEOUT_S; a writer thread only
        comes with sign-in."""
        def upgrade():
            sock = socket.create_connection(("127.0.0.1", self.port), timeout=5)
            self.addCleanup(sock.close)
            key = base64.b64encode(os.urandom(16)).decode()
            sock.sendall((f"GET /api/websocket HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                          f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n").encode())
            head = b""
            while b"\r\n" not in head:
                head += sock.recv(1)
            return head.split(b" ")[1], sock
        writers = lambda: sum(t.name == "fakeha-ws-out" for t in threading.enumerate())   # noqa: E731
        before = writers()
        with mock.patch.object(fakeha, "_preauth", threading.BoundedSemaphore(2)), \
                mock.patch.object(fakeha, "AUTH_TIMEOUT_S", 1.0):
            self.assertEqual(upgrade()[0], b"101")
            self.assertEqual(upgrade()[0], b"101")
            self.assertEqual(upgrade()[0], b"503")          # a third waits for no one
            self.assertLessEqual(writers(), before)        # no writer thread before sign-in (an earlier one may end)
            time.sleep(1.5)                                 # the first two timed out and gave their places back
            self.assertEqual(upgrade()[0], b"101")

    def test_a_slow_stop_never_clears_the_next_views_command(self):
        """Greptile on #1574: /clarity/still waits for its stream to settle, and the runner may open the next view
        meanwhile; the stop then cleared the new view's command, which never opened. A stop and an open take turns."""
        hub = fakeha.Handler.hub
        c, sock = held_conn(hub)
        c.entity_subs[1] = frozenset()
        hub.conns.add(c)
        try:
            with mock.patch.object(fakeha, "SETTLE_S", 1.5), mock.patch.object(fakeha, "RESET_WAIT_S", 0.5):
                self.assertEqual(self.http("GET", "/clarity/open?view=typical&nonce=aaaa1111&run=1")[0], 204)
                self.http("GET", "/clarity/live?nonce=aaaa1111")
                time.sleep(0.5)                     # changes queue behind the held frontend
                stop = threading.Thread(target=self.http, args=("GET", "/clarity/still?nonce=aaaa1111"))
                stop.start()
                time.sleep(0.3)                     # the stop is settling
                self.assertEqual(self.http("GET", "/clarity/open?view=heavy&nonce=bbbb2222&run=1")[0], 204)
                stop.join(10)
            self.assertEqual((hub.cmd or {}).get("nonce"), "bbbb2222")
        finally:
            sock.gate.set()
            hub.conns.discard(c)
            hub.done_view()

    def test_a_late_start_or_stop_for_another_view_changes_nothing(self):
        """Sourcery on #1574: a start (/clarity/live) that came late, after its view's stop or after the next view
        opened, started a stream for the wrong view; a stop the next view's open beat left the old stream running
        into it. Starts, stops and opens take turns: a late request for another view is stale, and an open stops and
        settles any stream still running before its reset."""
        hub, a, b = fakeha.Handler.hub, os.urandom(4).hex(), os.urandom(4).hex()
        try:
            self.assertEqual(self.http("GET", f"/clarity/open?view=typical&nonce={a}&run=1")[0], 204)
            self.assertIn("gen", json.loads(self.http("GET", f"/clarity/live?nonce={a}")[2]))
            time.sleep(0.3)
            # The next view opens before a's stop arrives: a's stream stops there, and the states go back.
            self.assertEqual(self.http("GET", f"/clarity/open?view=heavy&nonce={b}&run=1")[0], 204)
            self.assertIsNone(hub._stream)
            self.assertEqual({e: v["state"] for e, v in hub.states.items()}, {e: v["state"] for e, v in D.states().items()})
            # a's late stop and a late start of a: stale, and b's command stays.
            self.assertEqual(json.loads(self.http("GET", f"/clarity/still?nonce={a}")[2]), {"stale": True})
            self.assertEqual(json.loads(self.http("GET", f"/clarity/live?nonce={a}")[2]), {"stale": True})
            self.assertIsNone(hub._stream)
            self.assertEqual(hub.cmd["nonce"], b)
            # b's own start and stop; then a start of b after its stop is stale too.
            self.assertIn("gen", json.loads(self.http("GET", f"/clarity/live?nonce={b}")[2]))
            self.assertIn("gen", json.loads(self.http("GET", f"/clarity/still?nonce={b}")[2]))
            self.assertEqual(json.loads(self.http("GET", f"/clarity/live?nonce={b}")[2]), {"stale": True})
            self.assertIsNone(hub._stream)
        finally:
            hub.stream(False)
            hub.done_view()
            hub.reset()

    def test_a_sign_in_too_long_is_refused_before_it_is_read(self):
        """Sourcery on #1574: a sign-in message of any length was read whole. One past AUTH_MAX_BYTES closes the
        connection at once (HA's frontend sends about 60 bytes)."""
        sock = socket.create_connection(("127.0.0.1", self.port), timeout=5)
        self.addCleanup(sock.close)
        key = base64.b64encode(os.urandom(16)).decode()
        sock.sendall((f"GET /api/websocket HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                      f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n").encode())
        head = b""
        while b"\r\n\r\n" not in head:
            head += sock.recv(1)
        t0 = time.monotonic()
        sock.sendall(bytes([0x81, 0x80 | 127]) + struct.pack(">Q", 1 << 30) + b"\0\0\0\0" + b"x" * 1024)
        sock.settimeout(5)
        try:
            while sock.recv(4096):                  # auth_required, then the close
                pass
        except OSError:
            pass
        self.assertLess(time.monotonic() - t0, 1.5)

    def test_flush_stops_the_stream_before_it_counts(self):
        """Sourcery on #1574: /clarity/flush took the line count while a stream could still log after it. It stops
        (and settles) any stream first, so nothing the report reads comes after the count."""
        d = tempfile.mkdtemp()
        srv = own_fake(self, os.path.join(d, "fakeha.jsonl"))
        port = srv.server_address[1]

        def get(path):
            conn = http.client.HTTPConnection("127.0.0.1", port)
            conn.request("GET", path)
            out = conn.getresponse().read()
            conn.close()
            return out
        try:
            get("/clarity/live?nonce=f1")
            time.sleep(0.5)
            out = json.loads(get("/clarity/flush?timeout=5"))
            time.sleep(0.6)                         # a stream still running would log 3 more changes
            srv.RequestHandlerClass.hub.log_writer.flush(5)
            with open(os.path.join(d, "fakeha.jsonl")) as f:
                later = [e for e in map(json.loads, f) if e["seq"] > out["seq"] and "stream" in e]
            self.assertTrue(out["ok"])
            self.assertEqual(later, [])
        finally:
            srv.shutdown()
            srv.server_close()

    def test_a_stop_fits_the_runners_request_timeout(self):
        """Sourcery on #1574: a stop could wait 5 s to settle, 3 s for its reset and 2 s for the log: the runner's
        10 s timeout, with no room left. They leave at least 2 s."""
        self.assertLessEqual(fakeha.SETTLE_S + fakeha.RESET_WAIT_S + fakeha.RESET_FLUSH_S, 8)

    def test_a_sign_in_that_trickles_is_timed_out_as_a_whole(self):
        """Greptile on #1574: the sign-in's timeout was per read, so a client sending a byte now and then held its
        place forever. The whole sign-in has one deadline."""
        with mock.patch.object(fakeha, "AUTH_TIMEOUT_S", 1.0):
            sock = socket.create_connection(("127.0.0.1", self.port), timeout=5)
            self.addCleanup(sock.close)
            key = base64.b64encode(os.urandom(16)).decode()
            sock.sendall((f"GET /api/websocket HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                          f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n").encode())
            head = b""
            while b"\r\n\r\n" not in head:     # the 101 first: bytes sent before it would go to the HTTP reader
                head += sock.recv(1)
            self.assertIn(b" 101 ", head)
            t0 = time.monotonic()
            data = json.dumps({"type": "auth", "access_token": "clarity-access"}).encode()
            frame = bytes([0x81, 0x80 | len(data)]) + b"\0\0\0\0" + data
            closed = None
            sock.settimeout(0.05)
            for b in frame[:20]:                    # a byte every 0.3 s: each read is quick, the whole isn't
                try:
                    sock.sendall(bytes([b]))
                    while sock.recv(4096):          # auth_required, then nothing until the fake closes
                        pass
                    closed = time.monotonic() - t0
                    break
                except socket.timeout:
                    pass
                except OSError:
                    closed = time.monotonic() - t0
                    break
                time.sleep(0.3)
        self.assertIsNotNone(closed, "the trickling sign-in was never ended")
        self.assertGreater(closed, 0.8)             # by the deadline, not by a broken frame
        self.assertLess(closed, 2.5)

    def test_a_late_send_says_how_late(self):
        self.assertEqual(D.stream_context("S", 3, 17, 92.4), "01JC1ARITYS000030000170092")
        self.assertEqual(len(D.stream_context("F", 1, 1, 0)), 26)
        self.assertEqual(D.stream_context("S", 1, 1, 12345)[-4:], "9999")

    def test_the_home_goes_back_after_each_view(self):
        """F7: whatever the stream or a tap changed goes back when the view's stream stops, so every
        view starts from the same states."""
        ws = self.connect()
        _, ev = ws.call({"type": "subscribe_entities"})
        first = {e: v["s"] for e, v in ev[0]["event"]["a"].items()}
        ws.call({"type": "call_service", "domain": "light", "service": "toggle", "service_data": {"entity_id": "light.living_room"}})
        self.http("GET", f"/clarity/live?nonce={self.nonce}")
        time.sleep(0.7)
        self.http("GET", f"/clarity/still?nonce={self.nonce}")
        hub = fakeha.Handler.hub
        self.assertEqual({e: v["state"] for e, v in hub.states.items()}, first)

    def test_a_stopped_stream_sends_nothing_more_and_cancel_ends_a_cut_view(self):
        """CodeRabbit on 0c620b0: a worker past its stop check could write after the reset, and a view
        cut short left its stream running into the next restart."""
        hub = fakeha.Hub()
        inside, release, sent = threading.Event(), threading.Event(), []
        real = hub.set_state

        def held(*a, **k):              # the worker, caught in a send: past its stop check
            inside.set()
            release.wait(3)
            real(*a, **k)
            sent.append(a[0])
        hub.set_state = held
        hub.stream(True)
        self.assertTrue(inside.wait(2))
        stopper = threading.Thread(target=hub.stream, args=(False,))
        stopper.start()
        time.sleep(0.3)
        self.assertTrue(stopper.is_alive())            # stopping waits for the worker's send...
        release.set()
        stopper.join(3)
        self.assertFalse(stopper.is_alive())
        # ...and the worker sends nothing after it returns (its loop checks the stop before every
        # sensor send; a switch change due in the same pass may still go out before the join ends).
        n = len(sent)
        self.assertIn(n, (1, 2))
        hub.set_state = real
        hub.reset()                                     # after the worker's last write
        time.sleep(0.5)
        self.assertEqual(len(sent), n)
        self.assertEqual({e: v["state"] for e, v in hub.states.items()}, {e: v["state"] for e, v in D.states().items()})
        # A view cut short: its stream still runs when the runner cancels before the next restart.
        self.http("GET", f"/clarity/live?nonce={self.nonce}")
        time.sleep(0.5)
        self.assertEqual(self.http("GET", "/clarity/cancel")[0], 204)
        live = fakeha.Handler.hub
        self.assertIsNone(live._stream)
        self.assertEqual({e: v["state"] for e, v in live.states.items()}, {e: v["state"] for e, v in D.states().items()})

    def test_a_missing_local_file_is_a_404_as_ha_answers_it(self):
        """HA serves /local/ from config/www and HACS /hacsfiles/ from its folder: a missing file is a 404, not the
        frontend's app shell. Bubble Card's modules file (`/local/bubble/bubble-modules.yaml`) is the one a client
        checks for (tablet Vitro run 3: every Bubble card went to an island on the fake's 200)."""
        for path in ("/local/bubble/bubble-modules.yaml", "/local/nothing.js", "/hacsfiles/none/none.js"):
            with self.subTest(path):
                status, _, body, _ = self.http("GET", path)
                self.assertEqual((status, body), (404, b""))
        # A frontend route is still the app shell.
        status, _, body, _ = self.http("GET", "/lovelace/0")
        self.assertEqual(status, 200)
        self.assertIn(b"<", body)

    def test_no_ffmpeg_is_a_500_with_why(self):
        """Only the fake running, without ffmpeg (run.sh checks first): a segment request gets a 500
        that says why, and the request thread goes on (it used to end in SystemExit)."""
        from unittest import mock
        ws = self.connect()
        st, _ = ws.call({"type": "camera/stream", "entity_id": "camera.clarity_cam_0"})
        base = st["result"]["url"].rsplit("/", 1)[0]
        fakeha.Handler.hub.cam_streams[base.rsplit("/", 1)[1]]["t0"] -= 4     # segments 0 to 3 made

        def missing():
            raise fakeha.camera.Unavailable("Clarity's camera streams need ffmpeg (with libx264) on this computer")
        with mock.patch.object(fakeha.camera, "root", missing):
            status, _, body, _ = self.http("GET", base + "/segment/1.m4s")
        self.assertEqual(status, 500)
        self.assertIn(b"need ffmpeg", body)
        self.assertEqual(self.http("GET", base + "/segment/1.m4s")[2], b"seg001-720p")   # the server still answers

    def test_a_live_camera_stream_as_ha_serves_it(self):
        """#174: HLS as HA's stream integration serves it, a fresh stream per camera/stream, a live window
        of the last four whole segments, the loop's files, and a discontinuity where the loop wraps.
        #202: a camera with go2rtc offers WebRTC and HLS; the fallback views' cameras HLS only."""
        ws = self.connect()
        cap, _ = ws.call({"type": "camera/capabilities", "entity_id": "camera.clarity_cam_0"})
        self.assertEqual(cap["result"], {"frontend_stream_types": ["hls", "web_rtc"], "two_way_audio": False})
        cap, _ = ws.call({"type": "camera/capabilities", "entity_id": "camera.clarity_hls_0"})
        self.assertEqual(cap["result"], {"frontend_stream_types": ["hls"], "two_way_audio": False})
        bad, _ = ws.call({"type": "camera/capabilities", "entity_id": "camera.nope"})
        self.assertEqual((bad["success"], bad["error"]["code"]), (False, "not_found"))
        cfg, _ = ws.call({"type": "get_config"})
        self.assertTrue({"camera", "stream"} <= set(cfg["result"]["components"]))     # ha-hls-player needs `stream`
        st, _ = ws.call({"type": "camera/stream", "entity_id": "camera.clarity_cam_0"})
        url = st["result"]["url"]
        self.assertRegex(url, r"^/api/hls/clarity\d{6}/master_playlist\.m3u8$")
        base = url.rsplit("/", 1)[0]
        # As HA without preload (its default): the master playlist answers once two 1 s segments are made.
        t0 = time.monotonic()
        master = self.http("GET", url)[2].decode()
        self.assertGreaterEqual(time.monotonic() - t0, 1.8)
        self.assertIn("RESOLUTION=1280x720", master)
        self.assertIn('CODECS="avc1.4d401f"', master)
        live = self.http("GET", base + "/playlist.m3u8")[2].decode()
        self.assertIn("#EXT-X-MEDIA-SEQUENCE:0", live)                        # started on request, as HA (no preload)
        self.assertEqual(re.findall(r"segment/(\d+)\.m4s", live), ["0", "1"])
        prefs, _ = ws.call({"type": "camera/get_prefs", "entity_id": "camera.clarity_cam_0"})
        self.assertIs(prefs["result"]["preload_stream"], False)
        fakeha.Handler.hub.cam_streams[base.rsplit("/", 1)[1]]["t0"] -= 2     # two more seconds made
        self.assertEqual(self.http("GET", base + "/segment/2.m4s")[2], b"seg002-720p")
        self.assertEqual(self.http("GET", base + "/init.mp4")[2], b"init-720p")
        self.assertEqual(self.http("GET", base + "/segment/9.m4s")[0], 404)   # not made yet
        self.assertEqual(self.http("GET", "/api/hls/clarity999999/playlist.m3u8")[0], 404)
        bad, _ = ws.call({"type": "camera/stream", "entity_id": "camera.nope"})
        self.assertFalse(bad["success"])
        # A stream that has run past its 120 s loop: the files wrap, with a discontinuity there.
        token = base.rsplit("/", 1)[1]
        fakeha.Handler.hub.cam_streams[token]["t0"] -= 118
        live = self.http("GET", base + "/playlist.m3u8")[2].decode()
        self.assertIn("#EXT-X-DISCONTINUITY\n", live)
        n = int(re.findall(r"segment/(\d+)\.m4s", live)[-1])
        self.assertGreaterEqual(n, 120)
        self.assertEqual(self.http("GET", f"{base}/segment/{n}.m4s")[2], f"seg{n % 120:03d}-720p".encode())

    def test_a_homes_own_codec_names_the_master_playlist_and_the_fetch_log_says_which_it_served(self):
        """#2943: a home playing a video of its own in another codec (the parity harness's VP9 rendition, for the host
        capture's browser) names it in the master playlist's CODECS, and /clarity/cameras says which codec each
        stream's fetches got, so a run can prove which one its browser played. Without the hook: H.264, as before."""
        ws = self.connect()

        def stream():
            st, _ = ws.call({"type": "camera/stream", "entity_id": "camera.clarity_cam_0"})
            url = st["result"]["url"]
            token = url.split("/")[3]
            fakeha.Handler.hub.cam_streams[token]["t0"] -= 3
            master = self.http("GET", url)[2].decode()
            self.http("GET", url.rsplit("/", 1)[0] + "/playlist.m3u8")
            codec = [h["codec"] for h in self.cameras()["hls"] if h["token"] == token]
            return master, codec

        master, codec = stream()
        self.assertIn('CODECS="avc1.4d401f"', master)
        self.assertEqual(codec, ["avc1.4d401f"])
        with mock.patch.object(fakeha.D, "camera_codecs", lambda cam: "vp09.00.21.08", create=True):
            master, codec = stream()
        self.assertIn('CODECS="vp09.00.21.08"', master)
        self.assertNotIn("avc1", master)
        self.assertEqual(codec, ["vp09.00.21.08"])

    def cameras(self):
        return json.loads(self.http("GET", "/clarity/cameras")[2])

    def test_the_mjpeg_proxy_stream_as_ha_serves_it_and_ends_with_its_client(self):
        """HA's camera_proxy_stream: multipart JPEG pictures at the stream's rate, looped, for as long as the client
        reads; /clarity/cameras shows it open and counting, and it is gone soon after the client goes."""
        self.assertEqual(self.http("GET", "/api/camera_proxy_stream/camera.nope")[0], 404)
        sock = socket.create_connection(("127.0.0.1", self.port), timeout=10)
        sock.sendall(b"GET /api/camera_proxy_stream/camera.clarity_cam_1?token=x HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n")
        self.addCleanup(sock.close)
        data = b""
        while data.count(b"--frame") < 4:
            chunk = sock.recv(4096)
            self.assertTrue(chunk, f"the stream ended early: {data[:200]!r}")
            data += chunk
        head, body = data.split(b"\r\n\r\n", 1)
        self.assertIn(b" 200 ", head.split(b"\r\n")[0])
        self.assertIn(b"Content-Type: multipart/x-mixed-replace;boundary=frame", head)
        parts = re.findall(rb"--frame\r\nContent-Type: image/jpeg\r\nContent-Length: (\d+)\r\n\r\n(\xff\xd8.*?\xff\xd9)\r\n", body, re.S)
        self.assertEqual([p[1] for p in parts[:3]], [b"\xff\xd8one-360p\xff\xd9", b"\xff\xd8two-360p\xff\xd9", b"\xff\xd8one-360p\xff\xd9"])
        self.assertTrue(all(int(n) == len(p) for n, p in parts))
        live = [s for s in self.cameras()["mjpeg"] if s["camera"] == "camera.clarity_cam_1"]
        self.assertEqual(len(live), 1)
        self.assertGreaterEqual(live[0]["frames"], 3)
        sock.shutdown(socket.SHUT_RDWR)
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline and any(s["camera"] == "camera.clarity_cam_1" for s in self.cameras()["mjpeg"]):
            time.sleep(0.1)
        self.assertEqual([s for s in self.cameras()["mjpeg"] if s["camera"] == "camera.clarity_cam_1"], [])
        # The running total keeps what the closed stream sent.
        self.assertGreaterEqual(self.cameras()["mjpeg_sent"]["camera.clarity_cam_1"], live[0]["frames"])

    def test_the_cameras_report_counts_each_hls_streams_fetches(self):
        ws = self.connect()
        st, _ = ws.call({"type": "camera/stream", "entity_id": "camera.clarity_hls_1"})
        base = st["result"]["url"].rsplit("/", 1)[0]
        token = base.rsplit("/", 1)[1]
        self.http("GET", base + "/playlist.m3u8")
        self.http("GET", base + "/init.mp4")
        hls = {s["token"]: s for s in self.cameras()["hls"]}[token]
        self.assertEqual((hls["camera"], hls["playlists"], hls["segments"]), ("camera.clarity_hls_1", 2, 0))
        self.assertGreaterEqual(self.cameras()["hls_fetched"]["camera.clarity_hls_1"], 2)       # a running total
        self.assertLess(hls["idle_s"], 5)

    def test_lovelace_updated_reaches_its_subscribers_only(self):
        """HA's lovelace_updated, on request: what the camera end-to-end test sends after it changes a dashboard."""
        ws, other = self.connect(), self.connect()
        sub, _ = ws.call({"type": "subscribe_events", "event_type": "lovelace_updated"})
        self.assertTrue(sub["success"])
        other.call({"type": "subscribe_events", "event_type": "state_changed"})
        self.assertEqual(self.http("GET", "/clarity/lovelace_updated?url_path=clarity-ref")[0], 204)
        ev = ws.recv()
        self.assertEqual((ev["id"], ev["type"]), (sub["id"], "event"))
        self.assertEqual(ev["event"]["event_type"], "lovelace_updated")
        self.assertEqual(ev["event"]["data"], {"url_path": "clarity-ref", "mode": "storage"})
        with self.assertRaises((socket.timeout, TimeoutError)):
            other.recv(0.5)
        unsub, _ = ws.call({"type": "unsubscribe_events", "subscription": sub["id"]})
        self.assertTrue(unsub["success"])
        self.http("GET", "/clarity/lovelace_updated?url_path=clarity-ref")
        with self.assertRaises((socket.timeout, TimeoutError)):
            ws.recv(0.5)

    def test_webrtc_signalling_as_ha_answers_it(self):
        """#202, HA core's camera/webrtc.py with go2rtc: get_client_config, then the offer as a
        subscription (its result, the session's id, then the peer's answer or an error event), the
        browser's candidates, and errors for a camera without web_rtc. Here without the peer (no
        aiortc in this Python): the offer's last event is the error that says so."""
        ws = self.connect()
        with mock.patch.object(fakeha.Handler.hub, "webrtc", None), mock.patch.object(fakeha.Handler.hub, "turn_port", 8090):
            cfg, _ = ws.call({"type": "camera/webrtc/get_client_config", "entity_id": "camera.clarity_cam_0"})
            self.assertEqual(cfg["result"], {"configuration": {
                "iceServers": [{"urls": "turn:localhost:8090?transport=tcp", "username": "clarity", "credential": "clarity"}],
                "iceTransportPolicy": "relay"}})
            res, _ = ws.call({"type": "camera/webrtc/offer", "entity_id": "camera.clarity_cam_0", "offer": "v=0\r\n"})
            self.assertEqual((res["type"], res["success"], res.get("result")), ("result", True, None))
            ev = ws.recv()
            self.assertEqual((ev["id"], ev["event"]["type"]), (res["id"], "session"))
            sid = ev["event"]["session_id"]
            self.assertRegex(sid, r"^01JC1ARITYW\d{15}$")
            err = ws.recv()
            self.assertEqual((err["id"], err["type"], err["event"]["type"], err["event"]["code"]),
                             (res["id"], "event", "error", "webrtc_offer_failed"))
            self.assertIn("aiortc", err["event"]["message"])
            cand = {"candidate": "candidate:1 1 udp 16785407 127.0.0.1 5000 typ relay raddr 0.0.0.0 rport 0",
                    "sdpMid": "0", "sdpMLineIndex": 0}
            ok, _ = ws.call({"type": "camera/webrtc/candidate", "entity_id": "camera.clarity_cam_0", "session_id": sid,
                             "candidate": cand})
            self.assertTrue(ok["success"])
            un, _ = ws.call({"type": "unsubscribe_events", "subscription": res["id"]})
            self.assertTrue(un["success"])
            for t, code in (("camera/webrtc/get_client_config", "webrtc_get_client_config_failed"),
                            ("camera/webrtc/offer", "webrtc_offer_failed"),
                            ("camera/webrtc/candidate", "webrtc_candidate_failed")):
                bad, ev = ws.call({"type": t, "entity_id": "camera.clarity_hls_0", "offer": "v=0", "session_id": sid,
                                   "candidate": cand})
                self.assertEqual((bad["success"], bad["error"]["code"], ev), (False, code, []), t)
                self.assertIn("does not support WebRTC", bad["error"]["message"])

    def test_the_runner_opens_views_through_it(self):
        self.assertEqual(self.http("GET", "/clarity/open?view=typical&nonce=ab12&run=1&taps=10&vsync=16.667")[0], 204)
        status, _, body, _ = self.http("GET", "/clarity/next")
        self.assertEqual(status, 200)
        self.assertEqual(json.loads(body), {"view": "typical", "nonce": "ab12", "run": "1", "taps": "10", "vsync": "16.667"})
        for bad in ("view=kitchen&nonce=ab12", "view=light&nonce=ZZ", "view=light&nonce=ab12&taps=1;rm"):
            self.assertEqual(self.http("GET", "/clarity/open?" + bad)[0], 400, bad)

    def test_a_late_stop_from_the_last_view_leaves_the_next_one_alone(self):
        """Protocol 8: the harness doesn't wait for its stop on a busy page, so it can come after the
        runner opened the next view. A stop for another view's nonce does nothing."""
        self.assertEqual(self.http("GET", "/clarity/open?view=light&nonce=aa11&run=1&taps=0&vsync=16.667")[0], 204)
        self.assertEqual(self.http("GET", "/clarity/still?nonce=aa11")[0], 200)
        self.assertEqual(self.http("GET", "/clarity/open?view=typical&nonce=bb22&run=1&taps=0&vsync=16.667")[0], 204)
        status, _, body, _ = self.http("GET", "/clarity/still?nonce=aa11")      # light's, late
        self.assertEqual((status, json.loads(body)), (200, {"stale": True}))
        status, _, body, _ = self.http("GET", "/clarity/next?after=aa11")
        self.assertEqual((status, json.loads(body)["nonce"]), (200, "bb22"))     # typical's command stands
        self.http("GET", "/clarity/still?nonce=bb22")
        self.assertEqual(self.http("GET", "/clarity/next?after=aa11")[0], 204)   # its own stop ends it

    def test_a_page_that_died_mid_poll_cant_use_up_a_command(self):
        """A force-stopped frontend leaves its long poll behind. The command stays until its view's
        stream stops, and a page asks for one other than the last it ran."""
        hub = fakeha.Hub()
        got = []
        dead = threading.Thread(target=lambda: got.append(hub.next_cmd("", 2)))
        dead.start()
        hub.open_view({"view": "light", "nonce": "aa11"})
        dead.join()
        self.assertEqual(got[0]["nonce"], "aa11")                       # the dead page "took" it...
        self.assertEqual(hub.next_cmd("", 0.1)["nonce"], "aa11")        # ...and the live one still gets it
        self.assertIsNone(hub.next_cmd("aa11", 0.1))                    # not twice for the same page
        hub.done_view()
        self.assertIsNone(hub.next_cmd("", 0.1))                        # gone once the view is done

    def test_sign_in_goes_straight_back_with_a_code(self):
        back = f"http://127.0.0.1:{self.port}/clarity-light/0?auth_callback=1"
        status, location, _, _ = self.http("GET", "/auth/authorize?" + urllib.parse.urlencode(
            {"response_type": "code", "redirect_uri": back, "client_id": "x", "state": "s"}))
        self.assertEqual(status, 302)
        self.assertTrue(location.startswith(back + "&code=clarity&state=s&storeToken=true"))
        tok = json.loads(self.http("POST", "/auth/token", "grant_type=authorization_code&code=clarity",
                                   {"Content-Type": "application/x-www-form-urlencoded"})[2])
        self.assertEqual(tok["token_type"], "Bearer")
        self.assertIn("refresh_token", tok)

    def test_the_app_shell_puts_the_harness_first(self):
        html = self.http("GET", "/clarity-ref/typical")[2].decode()
        m = re.match(r'<script src="(/clarity/harness-[0-9a-f]{16}\.js)"></script>', html.split("<head>", 1)[1])
        self.assertIsNotNone(m, html[:300])
        self.assertNotIn("{{", html)
        status, _, js, cache = self.http("GET", m.group(1))
        self.assertIn("window.GW_CLARITY = ", js.decode())
        self.assertIn('"PROTOCOL": 1', js.decode())        # Clarity v1 (2026-11-19): the numbers started again
        self.assertIn('"CLARITY": 1', js.decode())
        self.assertIn('"DIALOG": {', js.decode())          # Clarity v3 (#211): the more-info dialogs
        self.assertIn('"HEAD_CARDS": 10', js.decode())

    def test_the_harness_is_never_cached_at_a_fixed_url(self):
        """F2: 8c0027b served it at /clarity/harness.js for a year; a panel that cached that must
        never be handed it again, and the current one is never cached."""
        url = re.search(r'src="(/clarity/harness-[0-9a-f]{16}\.js)"', self.http("GET", "/clarity-ref/start")[2].decode()).group(1)
        self.assertEqual(self.http("GET", url)[3], "no-store")
        self.assertEqual(self.http("GET", "/clarity/harness.js")[0], 404)
        self.assertEqual(self.http("GET", "/clarity/harness-0000000000000000.js")[0], 404)
        self.assertEqual(self.http("GET", "/")[3], "no-store")                     # the app shell
        self.assertIn("max-age", self.http("GET", "/clarity/picture-0.png")[3])     # pictures, as a dashboard's
        # The hash follows the content: another harness, another URL.
        self.assertEqual(url, fakeha.harness_url())

    def test_every_picture_is_drawn_before_the_fake_serves(self):
        # Drawn on its first request, heavy's 11 new pictures held the GIL for seconds while its camera offers
        # waited, and run 1's cameras fell back to HLS (METIS, 2026-12-03).
        names = fakeha.CLARITY.pictures()
        self.assertEqual(len(names), fakeha.CLARITY.view_spec("heavy")["pictures"])   # heavy's; every other view's are among them
        self.assertTrue(set(names) <= set(fakeha.CLARITY._assets))

    def test_paths_never_leave_the_frontend(self):
        for path in ("/static/../../etc/passwd", "/frontend_latest/%2e%2e/%2e%2e/x", "/clarity/page/../fakeha.py"):
            self.assertEqual(self.http("GET", path)[0], 404, path)

    def test_a_sibling_with_the_same_prefix_is_outside_the_frontend(self):
        with tempfile.TemporaryDirectory() as tmp:
            front = os.path.join(tmp, "front")
            os.makedirs(os.path.join(front, "static"))
            with open(os.path.join(tmp, "front-extra.js"), "w") as f:
                f.write("outside")
            with mock.patch.object(fakeha.Handler, "front", front):
                self.assertEqual(self.http("GET", "/static/../../front-extra.js")[0], 404)


class HeldSocket:
    """A frontend's socket whose sends wait for `gate`: a backed-up connection (adb, a busy panel)."""

    def __init__(self):
        self.gate, self.sent = threading.Event(), []

    def sendall(self, data):
        self.gate.wait(10)
        self.sent.append(data)

    def shutdown(self, how):
        pass


def frame_text(data):
    """The text of one unmasked server frame (fakeha.ws_frame)."""
    n, at = data[1] & 0x7F, 2
    if n == 126:
        n, at = struct.unpack(">H", data[2:4])[0], 4
    elif n == 127:
        n, at = struct.unpack(">Q", data[2:10])[0], 10
    return json.loads(data[at:at + n])


def own_fake(test, log_path):
    """A second fake with a log, for one test. serve() sets the Handler's class-wide hub: the class's own fake gets
    its hub back after the test, so this one's states and streams never reach it."""
    saved = {k: getattr(fakeha.Handler, k) for k in ("hub", "front", "index", "harness")}
    test.addCleanup(lambda: [setattr(fakeha.Handler, k, v) for k, v in saved.items()])
    srv = fakeha.serve(0, log_path)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


class ListLog:
    """A log file in memory: its JSON lines as entries."""

    def __init__(self):
        self.text = ""

    def write(self, s):
        self.text += s

    def flush(self):
        pass

    def entries(self):
        return [json.loads(line) for line in self.text.splitlines()]


def held_conn(hub):
    """A signed-in connection whose socket sends wait for its gate."""
    sock = HeldSocket()
    c = fakeha.Conn(hub, sock)
    c.writer.start()
    return c, sock


class EntitySubscriptions(unittest.TestCase):
    def setUp(self):
        self.hub = fakeha.Hub()
        self.c, self.sock = held_conn(self.hub)
        self.hub.conns.add(self.c)
        self.addCleanup(self.c.close)
        self.sock.gate.set()

    def subscribe(self, mid, **fields):
        fakeha.HANDLERS["subscribe_entities"](self.c, dict(id=mid, **fields))

    def events(self):
        self.assertTrue(self.c.barrier().wait(5))
        messages = [frame_text(frame) for frame in self.sock.sent]
        self.sock.sent.clear()
        return [(msg["id"], msg["event"]) for msg in messages if msg["type"] == "event"]

    def test_snapshot_and_live_changes_follow_each_subscriptions_own_ids(self):
        a, b = "sensor.clarity_1", "sensor.clarity_2"
        self.subscribe(1, entity_ids=[a])
        self.subscribe(2, entity_ids=[b])
        self.subscribe(3, entity_ids=["sensor.absent"])
        self.assertEqual([(mid, list(e["a"])) for mid, e in self.events()], [(1, [a]), (2, [b]), (3, [])])
        self.hub.set_state(b, "25")
        self.assertEqual([(mid, list(e["c"])) for mid, e in self.events()], [(2, [b])])
        fakeha.HANDLERS["unsubscribe_events"](self.c, {"id": 4, "subscription": 2})
        ended = []
        slot = D.Slot("S", 3, 1, time.monotonic(), None, ended.append)
        self.hub.set_state(b, "26", context=slot)
        self.hub.set_state(a, "27")
        self.assertEqual([(mid, list(e["c"])) for mid, e in self.events()], [(1, [a])])
        self.assertEqual((ended, slot.id, slot.delivered), ([slot], None, False))

    def test_empty_and_omitted_ids_follow_everything(self):
        self.subscribe(1)
        self.subscribe(2, entity_ids=[])
        self.assertEqual([(mid, list(e["a"])) for mid, e in self.events()], [(1, list(self.hub.states)), (2, list(self.hub.states))])
        self.hub.set_state("sensor.clarity_1", "23")
        self.assertEqual([mid for mid, _ in self.events()], [1, 2])

    def test_only_slots_in_a_filtered_frame_are_held_and_stamped(self):
        a, b, other = "sensor.clarity_1", "sensor.clarity_2", "sensor.clarity_3"
        self.subscribe(1, entity_ids=[a])
        self.subscribe(2, entity_ids=[b])
        self.events()
        slots = [D.Slot("S", 3, n, time.monotonic(), None) for n in (1, 2)]
        changes = {a: {"+": {"c": slots[0]}}, b: {"+": {"s": "2"}}, other: {"+": {"c": slots[1]}}}
        self.assertEqual(self.c.entities_changed(changes), 1)
        for slot in slots:
            slot.let_go()
        events = self.events()
        self.assertEqual(events, [(1, {"c": {a: {"+": {"c": slots[0].id}}}}), (2, {"c": {b: {"+": {"s": "2"}}}})])
        self.assertTrue(slots[0].delivered)
        self.assertEqual((slots[1].id, slots[1].delivered), (None, False))


class LiveStreamOnTime(unittest.TestCase):
    """The live stream sends each change at its time, whatever the log's disk or a frontend's socket does
    (METIS, 2026-12-05: 1-2 changes in about 5,000 went out 219-416 ms late, and the grade was provisional)."""

    def test_a_stalled_log_doesnt_hold_the_live_stream(self):
        class StalledLog:           # each flush stalls 600 ms: a virus scan, a slow volume (WSL's /mnt/c)
            def __init__(self):
                self.lines = []

            def write(self, s):
                self.lines.append(s)

            def flush(self):
                time.sleep(0.6)
        log = StalledLog()
        hub = fakeha.Hub(log)
        c, sock = held_conn(hub)                    # a frontend that reads everything at once
        sock.gate.set()
        c.entity_subs[1] = frozenset()
        hub.conns.add(c)
        hub.stream(True)
        time.sleep(1.7)
        hub.stream(False)
        writer = getattr(hub, "log_writer", None)
        if writer:
            self.assertTrue(writer.flush(10))
        sent = [json.loads(line) for line in "".join(log.lines).splitlines()]
        sent = [e for e in sent if "stream" in e]
        self.assertGreaterEqual(len([e for e in sent if e["stream"] == "S"]), 7, sent)     # 5 a second
        self.assertLess(max(e["late_ms"] for e in sent), R.STREAM_LATE_MS, sent)

    def test_the_log_keeps_every_line_in_order(self):
        class Log:
            def __init__(self):
                self.text = ""

            def write(self, s):
                self.text += s

            def flush(self):
                pass
        log = Log()
        hub = fakeha.Hub(log)
        threads = [threading.Thread(target=lambda n=n: [hub.record({"n": n, "i": i}) for i in range(200)]) for n in range(4)]
        for t in threads:
            t.start()
        for t in threads:
            t.join()
        self.assertTrue(hub.log_writer.flush(5))
        lines = [json.loads(line) for line in log.text.splitlines()]
        self.assertEqual(len(lines), 800)
        for n in range(4):
            self.assertEqual([e["i"] for e in lines if e["n"] == n], list(range(200)))

    def test_a_log_that_cant_be_written_says_so_and_flush_fails(self):
        """Lines the writer loses are counted and said once on stderr, and flush() is False from then on. Any error
        (not only OSError) is a loss, never the end of the writer: later lines are still written."""
        import contextlib
        import io

        class Flaky:                # fails twice (once with an error that isn't OSError), then writes
            def __init__(self):
                self.text, self.fails = "", [OSError(28, "No space left on device"), RuntimeError("odd")]

            def write(self, s):
                if self.fails:
                    raise self.fails.pop(0)
                self.text += s

            def flush(self):
                pass
        log, err = Flaky(), io.StringIO()
        with contextlib.redirect_stderr(err):
            w = fakeha.LogWriter(log)
            w.put('{"n": 1}\n')
            self.assertFalse(w.flush(5))
            w.put('{"n": 2}\n')
            self.assertFalse(w.flush(5))
            w.put('{"n": 3}\n')
            self.assertFalse(w.flush(5))            # still: a line was lost
        self.assertEqual(w.lost, 2)
        self.assertTrue(w.thread.is_alive())
        self.assertEqual(log.text, '{"n": 3}\n')
        self.assertEqual(err.getvalue().count("can't write the log"), 1, err.getvalue())

    def test_a_writer_that_stopped_says_so_at_once(self):
        import contextlib
        import io

        class Stop(BaseException):
            pass

        class Broken:
            def write(self, s):
                raise Stop()

            def flush(self):
                pass
        err = io.StringIO()
        with contextlib.redirect_stderr(err), mock.patch.object(threading, "excepthook", lambda a: None):
            w = fakeha.LogWriter(Broken())
            w.put('{"n": 1}\n')
            w.thread.join(5)
            t0 = time.monotonic()
            self.assertFalse(w.flush(5))
            self.assertLess(time.monotonic() - t0, 1)  # not after the whole timeout
            w.put('{"n": 2}\n')
        self.assertIn("the log writer has stopped", err.getvalue())
        self.assertGreaterEqual(w.lost, 1)

    def test_each_stream_generation_logs_its_start(self):
        class Log:
            def __init__(self):
                self.text = ""

            def write(self, s):
                self.text += s

            def flush(self):
                pass
        log = Log()
        hub = fakeha.Hub(log)
        gen = hub.stream(True)["gen"]
        time.sleep(0.5)
        hub.stream(False)
        self.assertTrue(hub.log_writer.flush(5))
        lines = [json.loads(line) for line in log.text.splitlines()]
        live = [i for i, e in enumerate(lines) if e.get("live") == gen]
        sent = [i for i, e in enumerate(lines) if "stream" in e and e["gen"] == gen]
        self.assertEqual(len(live), 1)
        self.assertTrue(sent and min(sent) > live[0])

    def test_a_change_is_stamped_when_it_goes_out(self):
        """A change held in a backed-up connection is as late as it went out, not as it was queued: the
        stamp is when the fake writes it (so the harness times the panel from then, and the report still
        sees a stream the fake couldn't send on time)."""
        hub = fakeha.Hub()
        c, sock = held_conn(hub)
        c.entity_subs[7] = frozenset()
        c.send({"type": "ahead"})                   # its write waits for the gate
        stamped = []
        slot = D.Slot("S", 3, 1, time.monotonic(), stamped.append)
        self.assertEqual(c.entities_changed({"sensor.clarity_1": {"+": {"s": "1.0", "lc": 0, "c": slot, "lu": 0}}}), 1)
        time.sleep(0.3)
        self.assertEqual(stamped, [])               # queued, not sent: not stamped yet
        sock.gate.set()
        deadline = time.time() + 5
        while len(sock.sent) < 2 and time.time() < deadline:
            time.sleep(0.01)
        self.assertEqual(stamped, [slot])
        self.assertGreaterEqual(slot.late_ms, 250)
        msg = frame_text(sock.sent[1])
        self.assertEqual(msg["id"], 7)
        self.assertEqual(msg["event"]["c"]["sensor.clarity_1"]["+"]["c"], slot.id)
        self.assertEqual(slot.id, D.stream_context("S", 3, 1, slot.late_ms))
        self.assertTrue(slot.delivered)
        # With no frontend to send to, a change is never stamped (nor counted as sent: see the next tests).
        ended = []
        alone = D.Slot("S", 3, 2, time.monotonic(), None, ended.append)
        fakeha.Hub().set_state("sensor.clarity_1", "2.0", context=alone)
        self.assertEqual((alone.id, alone.delivered, ended), (None, False, [alone]))
        c.close()

    def test_a_frontend_far_behind_is_given_up_and_its_changes_dont_count_as_sent(self):
        """Sourcery on #1569: changes queued on a connection the fake gives up (too far behind, as HA's
        MAX_PENDING_MSG) were stamped, so the log counted them as sent on time. They reach no frontend: logged
        as dropped, and the report is provisional for them (report.py)."""
        log = ListLog()
        hub = fakeha.Hub(log)
        stream = D.Stream(None, hub.states, record=hub.record, gen=1)
        c, sock = held_conn(hub)
        slots = [stream.slot("S", k, time.monotonic()) for k in range(1, 7)]
        with mock.patch.object(fakeha, "PENDING_MAX", 3):
            c.send({"type": "ahead"})               # taken by the writer, which waits on the gate
            time.sleep(0.1)
            for s in slots:
                c._queue(b"x", (s,))
                s.let_go()                          # the hand-over (set_state's)
        self.assertTrue(c.closed and c.gave_up)
        sock.gate.set()
        self.assertTrue(stream.settle(5))           # every change ended: none waits on the closed connection
        self.assertTrue(hub.log_writer.flush(5))
        lines = log.entries()
        self.assertEqual(sorted(e["k"] for e in lines if e.get("dropped")), [1, 2, 3, 4, 5, 6])
        self.assertEqual([e for e in lines if "late_ms" in e], [])
        self.assertEqual([e["ws_closed"] for e in lines if "ws_closed" in e], ["backlog"])
        # And by bytes: one large answer too many gives the connection up too.
        c2, sock2 = held_conn(hub)
        with mock.patch.object(fakeha, "PENDING_BYTES_MAX", 1000):
            c2._queue(b"y" * 600)
            time.sleep(0.1)                         # the writer holds the first one
            c2._queue(b"y" * 600)
            self.assertFalse(c2.closed)
            c2._queue(b"y" * 600)
        self.assertTrue(c2.closed and c2.gave_up)
        sock2.gate.set()

    def test_a_change_every_frontend_refused_is_dropped_not_sent(self):
        """Greptile on #1574: through set_state, a change the only subscribed connection refused (too far behind)
        was stamped as sent, since no connection took it. Offered and refused, it is dropped; with no frontend
        subscribed at all, too (Sourcery on #1574)."""
        log = ListLog()
        hub = fakeha.Hub(log)
        stream = D.Stream(None, hub.states, record=hub.record, gen=1)
        c, sock = held_conn(hub)
        c.entity_subs[1] = frozenset()
        hub.conns.add(c)
        with mock.patch.object(fakeha, "PENDING_MAX", 2):
            c.send({"type": "ahead"})               # taken by the writer, which waits on the gate
            time.sleep(0.1)
            c.send({"type": "queued"})              # one waiting: the next is one too many
            hub.set_state("sensor.clarity_1", "1.0", context=stream.slot("S", 1, time.monotonic()))
        self.assertTrue(c.gave_up)
        hub.conns.discard(c)
        hub.set_state("sensor.clarity_2", "2.0", context=stream.slot("S", 2, time.monotonic()))
        sock.gate.set()
        self.assertTrue(stream.settle(5))
        self.assertTrue(hub.log_writer.flush(5))
        sent = {e["k"]: e for e in log.entries() if e.get("stream") == "S"}
        self.assertEqual(sent[1].get("dropped"), True)
        # Sourcery on #1574: with nobody subscribed, no frontend got it either: dropped, not sent.
        self.assertEqual(sent[2].get("dropped"), True)
        self.assertNotIn("late_ms", sent[2])

    def test_changes_discarded_when_a_frontend_closes_are_dropped_not_sent(self):
        """Sourcery on #1574: frames discarded when a frontend closed were stamped, so their changes counted as
        sent. A change counts as sent only once a frame carrying it was written whole."""
        log = ListLog()
        hub = fakeha.Hub(log)
        stream = D.Stream(None, hub.states, record=hub.record, gen=1)
        c, sock = held_conn(hub)
        c.entity_subs[1] = frozenset()
        hub.conns.add(c)
        c.send({"type": "ahead"})                   # the writer waits on the gate with it
        time.sleep(0.1)
        hub.set_state("sensor.clarity_1", "1.0", context=stream.slot("S", 1, time.monotonic()))
        c.close()                                   # the frontend goes with the change still queued
        hub.conns.discard(c)
        sock.gate.set()
        self.assertTrue(stream.settle(5))
        self.assertTrue(hub.log_writer.flush(5))
        self.assertEqual([(e["k"], e.get("dropped")) for e in log.entries() if e.get("stream") == "S"], [(1, True)])

    def test_a_stopped_stream_waits_for_every_frontend_not_the_first(self):
        """Sourcery on #1569: a change's first stamp ended its wait, so a stream stopped while a slower frontend
        still had its changes queued; they reached it in the next view. Each connection's frame now holds the
        change until it is sent or dropped."""
        hub = fakeha.Hub()
        stream = D.Stream(None, hub.states, gen=1)
        fast, fast_sock = held_conn(hub)
        slow, slow_sock = held_conn(hub)
        fast_sock.gate.set()
        for c in (fast, slow):
            c.entity_subs[1] = frozenset()
        slot = stream.slot("S", 1, time.monotonic())
        change = {"sensor.clarity_1": {"+": {"s": "1.0", "lc": 0, "c": slot, "lu": 0}}}
        self.assertEqual(fast.entities_changed(change) + slow.entities_changed(change), 2)
        slot.let_go()
        deadline = time.time() + 5
        while not fast_sock.sent and time.time() < deadline:
            time.sleep(0.01)
        self.assertIsNotNone(slot.id)               # stamped by the first frontend to get it
        self.assertFalse(stream.settle(0.3))        # the slow one still has it
        slow_sock.gate.set()
        self.assertTrue(stream.settle(5))
        self.assertEqual(frame_text(slow_sock.sent[0])["event"]["c"]["sensor.clarity_1"]["+"]["c"], slot.id)

    def test_a_stream_that_cant_settle_is_logged(self):
        log = ListLog()
        hub = fakeha.Hub(log)
        c, sock = held_conn(hub)
        c.entity_subs[1] = frozenset()
        hub.conns.add(c)
        with mock.patch.object(fakeha, "SETTLE_S", 0.5):
            gen = hub.stream(True)["gen"]
            time.sleep(0.5)
            hub.stream(False)
        sock.gate.set()
        hub.conns.discard(c)
        self.assertTrue(hub.log_writer.flush(5))
        self.assertEqual([e["unsettled"] for e in log.entries() if "unsettled" in e], [gen])

    def test_a_reset_reaches_every_frontend_before_the_next_view(self):
        """Sourcery on #1569: the reset's states were only queued, so a backed-up frontend could get them in the
        next view's measurement. The reset waits for every connection's queue (RESET_WAIT_S), and says so in the
        log when one didn't empty in time (the report is then provisional)."""
        log = ListLog()
        hub = fakeha.Hub(log)
        c, sock = held_conn(hub)
        c.entity_subs[1] = frozenset()
        hub.conns.add(c)
        e = next(iter(D.states()))
        hub.states[e]["state"] = "changed"
        t0 = time.monotonic()
        threading.Timer(0.4, sock.gate.set).start()
        self.assertEqual(hub.reset(), 1)
        self.assertGreaterEqual(time.monotonic() - t0, 0.35)    # it waited for the frontend
        self.assertEqual(len(sock.sent), 1)
        hub.states[e]["state"] = "changed again"
        sock.gate.clear()
        with mock.patch.object(fakeha, "RESET_WAIT_S", 0.3):
            hub.reset()
        sock.gate.set()
        hub.conns.discard(c)
        self.assertTrue(hub.log_writer.flush(5))
        self.assertEqual([x.get("reset_unsent") for x in log.entries() if "reset" in x], [None, 1])

    def test_log_lines_are_numbered_and_a_full_queue_loses_counted_lines(self):
        import contextlib
        import io

        class Slow(ListLog):
            def flush(self):
                time.sleep(0.3)
        log = Slow()
        w = fakeha.LogWriter(log)
        err = io.StringIO()
        with contextlib.redirect_stderr(err), mock.patch.object(fakeha, "LOG_PENDING_MAX", 3):
            for i in range(20):
                w.entry({"i": i})
            self.assertFalse(w.flush(10))
        self.assertGreater(w.lost, 0)
        got = log.entries()
        self.assertEqual(len(got) + w.lost, 20)
        self.assertEqual(sorted(e["seq"] for e in got), [e["seq"] for e in got])     # in order, with gaps
        self.assertEqual(max(e["seq"] for e in got) <= 20, True)
        self.assertIn("more than 3 lines waiting", err.getvalue())

    def test_flush_says_whether_the_log_caught_up(self):
        d = tempfile.mkdtemp()
        srv = own_fake(self, os.path.join(d, "fakeha.jsonl"))
        try:
            srv.RequestHandlerClass.hub.record({"x": 1})
            conn = http.client.HTTPConnection("127.0.0.1", srv.server_address[1])
            conn.request("GET", "/clarity/flush?timeout=5")
            out = json.loads(conn.getresponse().read())
            conn.close()
            self.assertEqual((out["ok"], out["lost"]), (True, 0))
            with open(os.path.join(d, "fakeha.jsonl")) as f:
                self.assertEqual(max(json.loads(line)["seq"] for line in f), out["seq"])
        finally:
            srv.shutdown()
            srv.server_close()


if __name__ == "__main__":
    unittest.main()
