#!/usr/bin/env python3
"""Zero-Android-SDK local Lovelace & Vitro dashboard sandbox (MIT).

Serves ANY custom Home Assistant Lovelace YAML/JSON dashboard with an exported `states.json` snapshot on `127.0.0.1`
through Home Assistant's real pinned Lovelace frontend (and WebSocket API) so you can preview at exact wall-panel
dimensions in a browser, test taps/day-night/offline states, and assert service calls without touching real devices,
without `adb`, and without an Android emulator.

Inside a Glassworks checkout, delegates automatically to `tools/vitro/showcase_ha.py`.
Outside a Glassworks checkout (e.g. a scratch thread with only the `vitro-native-dashboard` skill installed), runs a
self-contained pure-Python local HA server that fetches & SHA-256-verifies the pinned `home-assistant-frontend` wheel
into `~/.cache/glassworks-perf` once.

  python3 vitro_sim.py --dashboard my-dash.yaml --states states.json --audit --port 8091
  # Open http://127.0.0.1:8091/my-dash/<view> in a browser sized to the panel's display width x height
  # Control simulation state:
  #   GET  http://127.0.0.1:8091/sim/status
  #   GET  http://127.0.0.1:8091/sim/calls
  #   POST http://127.0.0.1:8091/sim/state   {"entity_id": "sun.sun", "state": "below_horizon"}
  #   POST http://127.0.0.1:8091/sim/reset
"""
import argparse
import base64
import copy
import datetime
import hashlib
import json
import mimetypes
import os
import re
import signal
import struct
import subprocess
import sys
import tempfile
import threading
import time
import urllib.parse
import urllib.request
import zipfile
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
AUDITOR = os.path.join(HERE, "audit_vitro_dashboard.py")

FRONTEND_VERSION = "20261028.5"
FRONTEND_SHA256 = "df2af7a45296c6701de41b1d7e8582179c48ccf942ca17df0bea99aab4258730"
FRONTEND_CACHE = os.environ.get("GW_PERF_CACHE") or os.path.join(os.path.expanduser("~"), ".cache", "glassworks-perf")
HA_VERSION = "2026.10.0"
ENTITY_ID_RE = re.compile(r"^[a-z][a-z0-9_]*\.[a-z0-9_]+$")
WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def find_repo_showcase():
    """Locate `tools/vitro/showcase_ha.py` if this script sits inside a Glassworks checkout."""
    cur = HERE
    for _ in range(8):
        cand = os.path.join(cur, "tools", "vitro", "showcase_ha.py")
        if os.path.isfile(cand):
            return cand
        parent = os.path.dirname(cur)
        if parent == cur:
            break
        cur = parent
    return None


def load_structured(path):
    with open(path, encoding="utf-8") as f:
        text = f.read()
    if str(path).lower().endswith(".json"):
        return json.loads(text)
    try:
        return json.loads(text)
    except ValueError:
        pass
    try:
        import yaml  # type: ignore
    except ImportError as err:
        raise SystemExit(f"PyYAML is required to load YAML files ({path}); install pyyaml or pass JSON") from err
    data = yaml.safe_load(text)
    if not isinstance(data, dict):
        raise SystemExit(f"{path}: expected a YAML/JSON mapping at top level")
    return data


def load_states_snapshot(path):
    raw = load_structured(path)
    if isinstance(raw, list):
        items = raw
    elif isinstance(raw, dict):
        inner = raw.get("data", raw) if isinstance(raw.get("data"), dict) else raw
        if isinstance(inner.get("states"), list):
            items = inner["states"]
        elif isinstance(inner.get("states"), dict):
            items = [{"entity_id": k, **v} for k, v in inner["states"].items() if isinstance(v, dict)]
        else:
            items = [{"entity_id": k, **v} for k, v in raw.items() if isinstance(v, dict) and ENTITY_ID_RE.match(str(k))]
    else:
        raise SystemExit(f"{path}: unrecognized states snapshot")
    out = {}
    for item in items:
        eid = item.get("entity_id")
        if isinstance(eid, str) and ENTITY_ID_RE.match(eid):
            attrs = item.get("attributes") if isinstance(item.get("attributes"), dict) else {}
            out[eid] = (str(item.get("state", "unknown")), copy.deepcopy(attrs))
    return out


def extract_entities(obj, found=None):
    if found is None:
        found = set()
    if isinstance(obj, dict):
        for k, v in obj.items():
            if k in ("entity", "entity_id", "camera_image") and isinstance(v, str) and ENTITY_ID_RE.match(v):
                found.add(v)
            elif k in ("entity_id", "entities") and isinstance(v, list):
                for item in v:
                    if isinstance(item, str) and ENTITY_ID_RE.match(item):
                        found.add(item)
                    else:
                        extract_entities(item, found)
            else:
                extract_entities(v, found)
    elif isinstance(obj, list):
        for item in obj:
            extract_entities(item, found)
    return found


def _stub_entity(eid):
    dom, obj = eid.split(".", 1)
    name = obj.replace("_", " ").capitalize()
    defaults = {
        "light": ("off", {"supported_color_modes": ["brightness"], "brightness": None}),
        "switch": ("off", {}),
        "input_boolean": ("off", {}),
        "binary_sensor": ("off", {}),
        "lock": ("locked", {}),
        "cover": ("closed", {"current_position": 0}),
        "fan": ("off", {"percentage": 0}),
        "climate": ("heat", {"hvac_modes": ["off", "heat", "cool"], "temperature": 21.0, "current_temperature": 21.0}),
        "media_player": ("idle", {"volume_level": 0.4, "is_volume_muted": False, "supported_features": 21309}),
        "sun": ("above_horizon", {"elevation": 35.0}),
        "weather": ("sunny", {"temperature": 22.0, "humidity": 55}),
        "button": ("unknown", {}),
        "scene": ("unknown", {}),
        "script": ("off", {}),
        "person": ("home", {}),
        "select": ("Default", {"options": ["Default"]}),
        "input_select": ("Default", {"options": ["Default"]}),
    }
    st, attrs = defaults.get(dom, ("unknown", {}))
    merged = dict(attrs)
    merged.setdefault("friendly_name", name)
    return st, merged


def ensure_frontend_root():
    """Ensure the SHA-256-verified pinned `home-assistant-frontend` wheel is unpacked in FRONTEND_CACHE."""
    dest = os.path.join(FRONTEND_CACHE, f"ha-frontend-{FRONTEND_VERSION}")
    ready = os.path.join(dest, "hass_frontend", "index.html")
    if os.path.isfile(ready):
        return os.path.join(dest, "hass_frontend")
    os.makedirs(FRONTEND_CACHE, exist_ok=True)
    meta_url = f"https://pypi.org/pypi/home-assistant-frontend/{FRONTEND_VERSION}/json"
    with urllib.request.urlopen(meta_url, timeout=30) as r:
        meta = json.loads(r.read().decode("utf-8"))
    whl_url = None
    for f in meta.get("urls", []):
        if f.get("packagetype") == "bdist_wheel" and f.get("digests", {}).get("sha256") == FRONTEND_SHA256:
            whl_url = f["url"]
            break
    if not whl_url:
        raise SystemExit(f"Could not find pinned home-assistant-frontend=={FRONTEND_VERSION} wheel matching SHA-256")
    print(f"Downloading pinned home-assistant-frontend {FRONTEND_VERSION} (cached in {FRONTEND_CACHE})...", file=sys.stderr, flush=True)
    with tempfile.NamedTemporaryFile(dir=FRONTEND_CACHE, suffix=".whl.part", delete=False) as tf:
        tmp_whl = tf.name
        h = hashlib.sha256()
        with urllib.request.urlopen(whl_url, timeout=300) as r:
            for chunk in iter(lambda: r.read(1 << 20), b""):
                tf.write(chunk)
                h.update(chunk)
    try:
        if h.hexdigest() != FRONTEND_SHA256:
            raise SystemExit("home-assistant-frontend SHA-256 mismatch!")
        tmp_dir = dest + ".part"
        with zipfile.ZipFile(tmp_whl) as z:
            for member in z.namelist():
                if member.startswith("hass_frontend/"):
                    z.extract(member, tmp_dir)
        os.replace(tmp_dir, dest)
    finally:
        if os.path.exists(tmp_whl):
            os.unlink(tmp_whl)
    return os.path.join(dest, "hass_frontend")


def _iso(ts):
    return datetime.datetime.fromtimestamp(ts, datetime.timezone.utc).isoformat()


class StandaloneHub:
    """Lightweight in-memory HA hub for standalone zero-repo simulation."""

    def __init__(self, dashboard_config, slug, extra_states=None, extra_themes=None, config_overrides=None):
        self.lock = threading.RLock()
        self.dashboard = copy.deepcopy(dashboard_config)
        self.slug = slug
        self.title = (dashboard_config.get("title") if isinstance(dashboard_config, dict) else None) or slug
        self.themes = copy.deepcopy(extra_themes) if extra_themes else {}
        self.overrides = dict(config_overrides or {})
        self.states = {}
        self.calls = []
        self.conns = set()
        now = time.time()
        self._ctx = 0
        for eid, (st, attrs) in (extra_states or {}).items():
            a = copy.deepcopy(attrs)
            a.setdefault("friendly_name", eid.split(".", 1)[1].replace("_", " ").capitalize())
            self.states[eid] = {"entity_id": eid, "state": st, "attributes": a, "lc": now, "lu": now, "c": self._next_ctx()}
        for eid in sorted(extract_entities(self.dashboard)):
            if eid not in self.states:
                st, a = _stub_entity(eid)
                self.states[eid] = {"entity_id": eid, "state": st, "attributes": a, "lc": now, "lu": now, "c": self._next_ctx()}
        self._initial = copy.deepcopy(self.states)

    def _next_ctx(self):
        self._ctx += 1
        return f"01JSIM{self._ctx:018d}"

    def state_obj(self, st):
        return {
            "entity_id": st["entity_id"], "state": st["state"], "attributes": st["attributes"],
            "last_changed": _iso(st["lc"]), "last_updated": _iso(st["lu"]),
            "context": {"id": st["c"], "parent_id": None, "user_id": None},
        }

    def view_paths(self):
        views = self.dashboard.get("views") if isinstance(self.dashboard, dict) else None
        if not isinstance(views, list) or not views:
            return ["0"]
        return [str(v.get("path") if isinstance(v, dict) and v.get("path") is not None else i) for i, v in enumerate(views)]

    def config_payload(self):
        c = {
            "latitude": 0.0, "longitude": 0.0, "elevation": 0, "radius": 100,
            "unit_system": {"length": "km", "accumulated_precipitation": "mm", "area": "m²", "mass": "g", "pressure": "Pa",
                            "temperature": "°C", "volume": "L", "wind_speed": "m/s"},
            "location_name": "Vitro Sandbox", "time_zone": "UTC", "components": ["frontend", "lovelace", "light", "switch", "climate", "media_player", "lock", "cover", "button", "sun", "weather"],
            "config_dir": "/config", "allowlist_external_dirs": [], "allowlist_external_urls": [], "version": HA_VERSION,
            "config_source": "storage", "recovery_mode": False, "safe_mode": False, "state": "RUNNING",
            "external_url": None, "internal_url": None, "currency": "EUR", "country": "US", "language": "en", "debug": False,
        }
        c.update({k: v for k, v in self.overrides.items() if v is not None})
        return c

    def _apply(self, eid, state, attrs, now):
        if eid not in self.states:
            st0, a0 = _stub_entity(eid)
            self.states[eid] = {"entity_id": eid, "state": st0, "attributes": a0, "lc": now, "lu": now, "c": self._next_ctx()}
        s = self.states[eid]
        old = self.state_obj(s)
        merged = dict(s["attributes"], **(attrs or {}))
        changed = state != s["state"]
        if not changed and merged == s["attributes"]:
            return None
        s["state"], s["attributes"], s["lu"], s["c"] = state, merged, now, self._next_ctx()
        if changed:
            s["lc"] = now
        diff = {"s": state, "a": merged, "c": s["c"], "lu": now}
        if changed:
            diff["lc"] = now
        return {"entity_id": eid, "diff": {"+": diff}, "old": old, "new": self.state_obj(s)}

    def _broadcast(self, changes):
        if not changes:
            return
        with self.lock:
            conns = list(self.conns)
        for conn in conns:
            conn.notify(changes)

    def set_states(self, updates):
        changes = []
        now = time.time()
        with self.lock:
            for u in updates:
                eid = u.get("entity_id")
                if not isinstance(eid, str) or not ENTITY_ID_RE.match(eid):
                    raise ValueError(f"invalid entity_id: {eid!r}")
                new_st = str(u["state"]) if u.get("state") is not None else self.states.get(eid, {}).get("state", "unknown")
                attrs = u.get("attributes") if isinstance(u.get("attributes"), dict) else None
                ch = self._apply(eid, new_st, attrs, now)
                if ch:
                    changes.append(ch)
        self._broadcast(changes)
        return len(changes)

    def call_service(self, domain, service, data, entity_ids):
        now = time.time()
        changes = []
        with self.lock:
            self.calls.append({"domain": domain, "service": service, "entity_ids": list(entity_ids), "data": copy.deepcopy(data or {}), "ts": now})
            for eid in entity_ids:
                if eid not in self.states:
                    continue
                cur = self.states[eid]
                dom = eid.split(".", 1)[0]
                st, attrs = cur["state"], {}
                if service == "toggle":
                    st = "off" if cur["state"] == "on" else "on"
                elif service == "turn_on":
                    st = "on"
                    if dom == "light" and "brightness" in (data or {}):
                        attrs["brightness"] = int(data["brightness"])
                    elif dom == "light" and "brightness_pct" in (data or {}):
                        attrs["brightness"] = round(int(data["brightness_pct"]) * 255 / 100)
                elif service == "turn_off":
                    st = "off"
                elif dom == "lock" and service in ("lock", "unlock", "open"):
                    st = "locked" if service == "lock" else ("open" if service == "open" else "unlocked")
                elif dom == "cover":
                    st = "open" if service == "open_cover" else ("closed" if service == "close_cover" else ("closed" if cur["state"] == "open" else "open"))
                elif dom == "button" and service == "press":
                    st = _iso(now)
                elif dom == "climate":
                    if service == "set_temperature" and "temperature" in (data or {}):
                        attrs["temperature"] = float(data["temperature"])
                    elif service == "set_hvac_mode" and "hvac_mode" in (data or {}):
                        st = str(data["hvac_mode"])
                elif dom == "media_player":
                    if service in ("media_play", "media_pause", "media_stop"):
                        st = {"media_play": "playing", "media_pause": "paused", "media_stop": "idle"}[service]
                    elif service == "media_play_pause":
                        st = "paused" if cur["state"] == "playing" else "playing"
                    elif service == "volume_set" and "volume_level" in (data or {}):
                        attrs["volume_level"] = float(data["volume_level"])
                ch = self._apply(eid, st, attrs, now)
                if ch:
                    changes.append(ch)
        self._broadcast(changes)

    def reset(self):
        changes = []
        now = time.time()
        with self.lock:
            self.calls.clear()
            for eid, orig in self._initial.items():
                ch = self._apply(eid, orig["state"], orig["attributes"], now)
                if ch:
                    changes.append(ch)
        self._broadcast(changes)


def _ws_read_frame(rfile):
    hdr = rfile.read(2)
    if len(hdr) < 2:
        return None, None
    op = hdr[0] & 0x0F
    masked = hdr[1] & 0x80
    length = hdr[1] & 0x7F
    if length == 126:
        length = struct.unpack("!H", rfile.read(2))[0]
    elif length == 127:
        length = struct.unpack("!Q", rfile.read(8))[0]
    mask = rfile.read(4) if masked else b""
    payload = rfile.read(length)
    if masked:
        payload = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
    return op, payload


def _ws_send(wfile, obj):
    raw = json.dumps(obj).encode("utf-8")
    n = len(raw)
    if n < 126:
        head = bytes([0x81, n])
    elif n < 65536:
        head = struct.pack("!BBH", 0x81, 126, n)
    else:
        head = struct.pack("!BBQ", 0x81, 127, n)
    wfile.write(head + raw)
    wfile.flush()


class _WsConn:
    def __init__(self, handler, hub):
        self.handler = handler
        self.hub = hub
        self.wlock = threading.Lock()
        self.ent_subs = set()

    def send(self, obj):
        with self.wlock:
            _ws_send(self.handler.wfile, obj)

    def notify(self, changes):
        for sub_id in list(self.ent_subs):
            ev = {"c": {ch["entity_id"]: ch["diff"] for ch in changes}}
            try:
                self.send({"id": sub_id, "type": "event", "event": ev})
            except OSError:
                pass


class StandaloneHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def _send(self, code, body, ctype):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        self.send_header("Access-Control-Allow-Origin", "*")
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def _json(self, obj, code=200):
        self._send(code, json.dumps(obj).encode("utf-8"), "application/json")

    def do_HEAD(self):
        self.do_GET()

    def do_OPTIONS(self):
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Headers", "authorization, content-type")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Content-Length", "0")
        self.end_headers()

    def do_GET(self):
        url = urllib.parse.urlsplit(self.path)
        path, q = url.path, urllib.parse.parse_qs(url.query)
        hub = self.server.hub
        if path == "/api/websocket":
            return self._websocket()
        if path == "/auth/authorize":
            back = q.get("redirect_uri", [""])[0]
            loc = f"{back}{'&' if '?' in back else '?'}code=vitro&state={urllib.parse.quote(q.get('state', [''])[0])}&storeToken=true"
            self.send_response(302)
            self.send_header("Location", loc)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if path in ("/api", "/api/"):
            return self._json({"message": "API running."})
        if path == "/api/config":
            return self._json(hub.config_payload())
        if path == "/api/states":
            with hub.lock:
                return self._json([hub.state_obj(s) for s in hub.states.values()])
        if path == "/sim/status":
            with hub.lock:
                if q.get("full", [""])[0] in ("1", "true"):
                    return self._json({e: hub.state_obj(s) for e, s in hub.states.items()})
                return self._json({e: s["state"] for e, s in hub.states.items()})
        if path == "/sim/calls":
            with hub.lock:
                return self._json({"calls": list(hub.calls)})
        if path.startswith("/local/"):
            base = self.server.local_dir
            if base:
                full = os.path.realpath(os.path.join(base, path[len("/local/"):]))
                if full.startswith(os.path.realpath(base) + os.sep) and os.path.isfile(full):
                    with open(full, "rb") as f:
                        return self._send(200, f.read(), mimetypes.guess_type(full)[0] or "application/octet-stream")
            return self._send(404, b"", "text/plain")
        if path.startswith(("/frontend_latest/", "/frontend_es5/", "/static/")) or path in ("/service_worker.js", "/sw-modern.js", "/sw-legacy.js"):
            front = self.server.front
            if front:
                full = os.path.realpath(os.path.join(front, path.lstrip("/")))
                if full.startswith(front + os.sep) and os.path.isfile(full):
                    with open(full, "rb") as f:
                        ctype = "application/javascript" if full.endswith(".js") else mimetypes.guess_type(full)[0] or "application/octet-stream"
                        return self._send(200, f.read(), ctype)
            return self._send(404, b"", "text/plain")
        if path.startswith(("/api/", "/auth/", "/hacsfiles/")):
            return self._send(404, b"", "text/plain")
        return self._send(200, self.server.index, "text/html; charset=utf-8")

    def do_POST(self):
        url = urllib.parse.urlsplit(self.path)
        n = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(n) if n else b""
        hub = self.server.hub
        if url.path == "/auth/token":
            return self._json({"access_token": "vitro-sim", "refresh_token": "vitro-refresh", "token_type": "Bearer", "expires_in": 86400 * 365})
        if url.path == "/sim/state":
            try:
                body = json.loads(raw or b"{}")
                updates = body["updates"] if isinstance(body, dict) and isinstance(body.get("updates"), list) else [body]
                changed = hub.set_states(updates)
            except (ValueError, KeyError, TypeError) as e:
                return self._json({"message": str(e)}, 400)
            return self._json({"ok": True, "changed": changed})
        if url.path == "/sim/reset":
            hub.reset()
            return self._json({"ok": True})
        m = re.fullmatch(r"/api/services/([a-z_]+)/([a-z_]+)", url.path)
        if m:
            body = json.loads(raw or b"{}")
            ids = body.pop("entity_id", [])
            ids = [ids] if isinstance(ids, str) else list(ids)
            hub.call_service(m.group(1), m.group(2), body, ids)
            return self._json([])
        return self._send(404, b"", "text/plain")

    def _websocket(self):
        key = self.headers.get("Sec-WebSocket-Key", "")
        accept = base64.b64encode(hashlib.sha1((key + WS_GUID).encode()).digest()).decode()
        self.send_response(101, "Switching Protocols")
        self.send_header("Upgrade", "websocket")
        self.send_header("Connection", "Upgrade")
        self.send_header("Sec-WebSocket-Accept", accept)
        self.end_headers()
        hub = self.server.hub
        conn = _WsConn(self, hub)
        with hub.lock:
            hub.conns.add(conn)
        try:
            conn.send({"type": "auth_required", "ha_version": HA_VERSION})
            while True:
                op, payload = _ws_read_frame(self.rfile)
                if op is None or op == 8:
                    break
                if op != 1:
                    continue
                m = json.loads(payload.decode("utf-8"))
                t = m.get("type")
                mid = m.get("id")
                if t == "auth":
                    conn.send({"type": "auth_ok", "ha_version": HA_VERSION})
                elif t == "ping":
                    conn.send({"id": mid, "type": "pong"})
                elif t == "get_config":
                    conn.send({"id": mid, "type": "result", "success": True, "result": hub.config_payload()})
                elif t == "get_states":
                    with hub.lock:
                        conn.send({"id": mid, "type": "result", "success": True, "result": [hub.state_obj(s) for s in hub.states.values()]})
                elif t == "subscribe_entities":
                    conn.ent_subs.add(mid)
                    conn.send({"id": mid, "type": "result", "success": True, "result": None})
                    with hub.lock:
                        init = {e: {"s": s["state"], "a": s["attributes"], "c": s["c"], "lc": s["lc"], "lu": s["lu"]} for e, s in hub.states.items()}
                    conn.send({"id": mid, "type": "event", "event": {"a": init}})
                elif t == "get_panels":
                    panels = {
                        "lovelace": {"component_name": "lovelace", "icon": None, "title": None, "config": {"mode": "storage"}, "url_path": "lovelace", "require_admin": False},
                        hub.slug: {"component_name": "lovelace", "icon": "mdi:view-dashboard", "title": hub.title, "config": {"mode": "storage"}, "url_path": hub.slug, "require_admin": False, "show_in_sidebar": True},
                    }
                    conn.send({"id": mid, "type": "result", "success": True, "result": panels})
                elif t == "lovelace/dashboards/list":
                    conn.send({"id": mid, "type": "result", "success": True, "result": [{"id": hub.slug, "url_path": hub.slug, "title": hub.title, "mode": "storage"}]})
                elif t == "lovelace/config":
                    conn.send({"id": mid, "type": "result", "success": True, "result": hub.dashboard})
                elif t == "lovelace/resources":
                    conn.send({"id": mid, "type": "result", "success": True, "result": []})
                elif t == "auth/current_user":
                    conn.send({"id": mid, "type": "result", "success": True, "result": {"id": "vitro-sim", "name": "Vitro Sandbox", "is_owner": True, "is_admin": True}})
                elif t == "frontend/get_themes":
                    conn.send({"id": mid, "type": "result", "success": True, "result": {"default_theme": "default", "darkMode": False, "theme": "default", "themes": hub.themes}})
                elif t == "call_service":
                    tgt = m.get("target") or {}
                    data = dict(m.get("service_data") or {})
                    ids = tgt.get("entity_id") or data.pop("entity_id", []) or []
                    ids = [ids] if isinstance(ids, str) else list(ids)
                    hub.call_service(m.get("domain", ""), m.get("service", ""), data, ids)
                    conn.send({"id": mid, "type": "result", "success": True, "result": {"context": {"id": hub._next_ctx()}}})
                else:
                    conn.send({"id": mid, "type": "result", "success": True, "result": {} if t.startswith("frontend/") else []})
        except OSError:
            pass
        finally:
            with hub.lock:
                hub.conns.discard(conn)


def serve_standalone(dashboard_config, slug, port=8091, states=None, themes=None, local_dir=None, overrides=None, no_frontend=False):
    front = None if no_frontend else os.path.realpath(ensure_frontend_root())
    index = b"<!doctype html><title>Vitro Sim (no frontend)</title>"
    if front:
        with open(os.path.join(front, "index.html"), "rb") as f:
            index = f.read()
    srv = ThreadingHTTPServer(("127.0.0.1", port), StandaloneHandler)
    srv.daemon_threads = True
    srv.front = front
    srv.index = index
    srv.local_dir = local_dir
    srv.hub = StandaloneHub(dashboard_config, slug, states, themes, overrides)
    return srv


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--dashboard", required=True, help="Path to Lovelace dashboard YAML or JSON")
    ap.add_argument("--slug", help="Dashboard URL slug (default: filename stem)")
    ap.add_argument("--states", help="Path to sanitized HA entity states JSON (from ha_snapshot.py)")
    ap.add_argument("--theme", help="Path to optional HA theme YAML/JSON")
    ap.add_argument("--local-dir", help="Serve this folder at /local/")
    ap.add_argument("--lang", help="HA language (e.g. es, en)")
    ap.add_argument("--tz", help="HA time_zone (e.g. Europe/Madrid)")
    ap.add_argument("--location", help="HA location_name")
    ap.add_argument("--port", type=int, default=8091)
    ap.add_argument("--audit", action="store_true", help="Run audit_vitro_dashboard.py first and fail on Tier 3 triggers")
    ap.add_argument("--no-frontend", action="store_true", help="API/WebSocket only (skip pinned HA frontend download)")
    ap.add_argument("--standalone", action="store_true", help="Force standalone server even inside a Glassworks checkout")
    args = ap.parse_args(argv)

    if args.audit:
        rc = subprocess.run([sys.executable, AUDITOR, args.dashboard]).returncode
        if rc != 0:
            raise SystemExit(rc)

    repo_showcase = None if args.standalone else find_repo_showcase()
    if repo_showcase:
        cmd = [sys.executable, repo_showcase, "--port", str(args.port), "--dashboard", args.dashboard]
        for flag, val in (
            ("--slug", args.slug), ("--states", args.states), ("--theme", args.theme),
            ("--local-dir", args.local_dir), ("--lang", args.lang), ("--tz", args.tz), ("--location", args.location),
        ):
            if val:
                cmd += [flag, val]
        if args.no_frontend:
            cmd.append("--no-frontend")
        raise SystemExit(subprocess.run(cmd).returncode)

    dash = load_structured(args.dashboard)
    slug = args.slug or re.sub(r"[^a-z0-9_-]+", "-", os.path.splitext(os.path.basename(args.dashboard))[0].lower()).strip("-") or "dashboard"
    states = load_states_snapshot(args.states) if args.states else None
    themes = load_structured(args.theme) if args.theme else None
    overrides = {k: v for k, v in (("language", args.lang), ("time_zone", args.tz), ("location_name", args.location)) if v}
    srv = serve_standalone(dash, slug, args.port, states, themes, args.local_dir, overrides, args.no_frontend)
    base = f"http://127.0.0.1:{srv.server_address[1]}"
    print(f"Vitro standalone sandbox on {base}", flush=True)
    for v in srv.hub.view_paths():
        print(f"  {base}/{slug}/{v}", flush=True)

    def _stop(*_):
        threading.Thread(target=srv.shutdown, daemon=True).start()

    signal.signal(signal.SIGINT, _stop)
    signal.signal(signal.SIGTERM, _stop)
    try:
        srv.serve_forever()
    finally:
        srv.server_close()


if __name__ == "__main__":
    main()
