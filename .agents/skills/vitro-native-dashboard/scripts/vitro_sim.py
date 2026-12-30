#!/usr/bin/env python3
"""Zero-Android-SDK local Lovelace & Vitro dashboard sandbox (MIT).

Serves ANY custom Home Assistant Lovelace YAML/JSON dashboard with an exported `states.json` snapshot on `127.0.0.1`
through Home Assistant's real pinned Lovelace frontend (and WebSocket API) so you can preview at exact wall-panel
dimensions in a browser, test taps/day-night/offline states, and assert service calls without touching real devices,
without `adb`, and without an Android emulator.

Inside a Glassworks checkout, delegates automatically to `tools/vitro/showcase_ha.py`.
Outside a Glassworks checkout (e.g. a scratch thread with only the `vitro-native-dashboard` skill installed), runs a
self-contained pure-Python local HA server that fetches & SHA-256-verifies the pinned `home-assistant-frontend` wheel
into `~/.cache/glassworks-perf` (reusing `hafrontend.py`'s exact cache layout).

Strict loopback isolation: validates `Host` and `Origin` headers on HTTP and WebSocket requests (no wildcard CORS) so
unrelated browser tabs cannot read real-home entity snapshots.
"""
import argparse
import base64
import copy
import datetime
import hashlib
import importlib.util
import json
import mimetypes
import os
import re
import runpy
import shutil
import signal
import struct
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
HA_VERSION = "2026.11.0"  # the release that serves FRONTEND_VERSION
ENTITY_ID_RE = re.compile(r"^[a-z][a-z0-9_]*\.[a-z0-9_]+$")
WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
LOOPBACK_HOSTS = {"127.0.0.1", "localhost", "::1"}
OAUTH_SCHEME = "Bearer"


def _https_opener():
    opener = urllib.request.OpenerDirector()
    for handler in (
        urllib.request.UnknownHandler(),
        urllib.request.HTTPSHandler(),
        urllib.request.HTTPRedirectHandler(),
        urllib.request.HTTPDefaultErrorHandler(),
        urllib.request.HTTPErrorProcessor(),
    ):
        opener.add_handler(handler)
    return opener


_HTTPS_OPENER = _https_opener()


def is_loopback_host(host_header):
    if not host_header:
        return True
    parsed = urllib.parse.urlsplit("http://" + host_header.strip())
    return (parsed.hostname or "").lower() in LOOPBACK_HOSTS


def is_loopback_origin(origin_header):
    if not origin_header:
        return True
    parsed = urllib.parse.urlsplit(origin_header.strip())
    return parsed.scheme in ("http", "https") and (parsed.hostname or "").lower() in LOOPBACK_HOSTS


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


def _refuse(message):
    """Exit code 2, as the auditor's: the file can't be checked or shown."""
    print(f"error: {message}", file=sys.stderr)
    raise SystemExit(2)


def load_structured(path):
    try:
        with open(path, encoding="utf-8") as f:
            text = f.read()
    except (OSError, UnicodeDecodeError) as err:
        _refuse(f"can't read {path}: {err}")
    try:
        return json.loads(text)
    except ValueError as err:
        if str(path).lower().endswith(".json"):
            _refuse(f"{path}: can't read this as JSON: {err}")
    try:
        import yaml  # type: ignore
    except ImportError:
        _refuse(f"PyYAML is required to load YAML files ({path}); install pyyaml or pass JSON")
    try:
        data = yaml.safe_load(text)
    except yaml.YAMLError as err:
        _refuse(f"{path}: can't read this as YAML ({err}). For a dashboard with templates, includes or Home Assistant's own tags, "
                "save the finished one with ha_snapshot.py --dashboard and preview that")
    if not isinstance(data, dict):
        _refuse(f"{path}: expected a YAML/JSON mapping at top level")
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


def render_index(front):
    """Render HA frontend's Jinja index.html cleanly (matching tools/perf/fakeha.py:render_index)."""
    with open(os.path.join(front, "index.html"), encoding="utf-8") as f:
        html = f.read()
    html = html.replace("{{ theme_color }}", "#03a9f4")
    html = re.sub(r"{%-? for extra_module in extra_modules -?%}.*?{%-? endfor -?%}", "", html, flags=re.S)
    html = re.sub(r"{%-? for extra_script in extra_js_es5 -?%}.*?{%-? endfor -?%}", "", html, flags=re.S)
    if "{{" in html or "{%" in html:
        raise SystemExit("index.html contains unexpected template tags; update render_index for this frontend version")
    return html.encode("utf-8")


def ensure_frontend_root():
    """Ensure the SHA-256-verified pinned `home-assistant-frontend` wheel is unpacked in hafrontend.py's cache layout."""
    if os.environ.get("GW_PERF_FRONTEND"):
        return os.environ["GW_PERF_FRONTEND"]
    out = os.path.join(FRONTEND_CACHE, f"hass_frontend-{FRONTEND_VERSION}")
    done = os.path.join(out, ".unpacked")
    if os.path.isfile(done) and os.path.isfile(os.path.join(out, "hass_frontend", "index.html")):
        try:
            with open(done, encoding="utf-8") as f:
                if f.read().strip() == FRONTEND_SHA256:
                    return os.path.join(out, "hass_frontend")
        except OSError:
            pass

    os.makedirs(os.path.join(FRONTEND_CACHE, "dl"), exist_ok=True)
    wheel = f"home_assistant_frontend-{FRONTEND_VERSION}-py3-none-any.whl"
    whl_path = os.path.join(FRONTEND_CACHE, "dl", wheel)
    if not os.path.isfile(whl_path) or _file_sha256(whl_path) != FRONTEND_SHA256:
        url = "https://files.pythonhosted.org/packages/py3/h/home-assistant-frontend/" + wheel
        print(f"Downloading pinned home-assistant-frontend {FRONTEND_VERSION} into {FRONTEND_CACHE}...", file=sys.stderr, flush=True)
        fd, tmp_whl = tempfile.mkstemp(dir=os.path.join(FRONTEND_CACHE, "dl"), prefix=".whl-", suffix=".part")
        h = hashlib.sha256()
        try:
            with os.fdopen(fd, "wb") as tf, _HTTPS_OPENER.open(url, timeout=300) as r:
                for chunk in iter(lambda: r.read(1 << 20), b""):
                    tf.write(chunk)
                    h.update(chunk)
            if h.hexdigest() != FRONTEND_SHA256:
                raise SystemExit("home-assistant-frontend SHA-256 mismatch!")
            os.replace(tmp_whl, whl_path)
        except BaseException:
            if os.path.exists(tmp_whl):
                os.unlink(tmp_whl)
            raise

    tmp_dir = tempfile.mkdtemp(dir=FRONTEND_CACHE, prefix=".unpack-")
    try:
        with zipfile.ZipFile(whl_path) as z:
            for member in z.namelist():
                if not member.startswith("hass_frontend/") or ".." in member.split("/"):
                    continue
                z.extract(member, tmp_dir)
        with open(os.path.join(tmp_dir, ".unpacked"), "w", encoding="utf-8") as f:
            f.write(FRONTEND_SHA256 + "\n")
        if os.path.exists(out):
            shutil.rmtree(out, ignore_errors=True)
        os.replace(tmp_dir, out)
    except BaseException:
        shutil.rmtree(tmp_dir, ignore_errors=True)
        raise
    return os.path.join(out, "hass_frontend")


def _file_sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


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
            "location_name": "Vitro Sandbox", "time_zone": "UTC",
            "components": ["frontend", "lovelace", "light", "switch", "climate", "media_player", "lock", "cover", "button", "sun", "weather"],
            "config_dir": "/config", "allowlist_external_dirs": [], "allowlist_external_urls": [], "version": HA_VERSION,
            "config_source": "storage", "recovery_mode": False, "safe_mode": False, "state": "RUNNING",
            "external_url": None, "internal_url": None, "currency": "EUR", "country": "US", "language": "en", "debug": False,
        }
        c.update({k: v for k, v in self.overrides.items() if v is not None})
        return c

    def _apply(self, eid, state, attrs, now, replace_attrs=False):
        created = eid not in self.states
        if created:
            st0, a0 = _stub_entity(eid)
            merged = dict(a0, **(attrs or {}))
            self.states[eid] = {"entity_id": eid, "state": state, "attributes": merged, "lc": now, "lu": now, "c": self._next_ctx()}
            s = self.states[eid]
            return {"entity_id": eid, "added": {"s": s["state"], "a": s["attributes"], "c": s["c"], "lc": s["lc"], "lu": s["lu"]},
                    "old": None, "new": self.state_obj(s)}
        s = self.states[eid]
        old = self.state_obj(s)
        old_attrs = dict(s["attributes"])
        merged = copy.deepcopy(attrs) if replace_attrs else dict(old_attrs, **(attrs or {}))
        changed = state != s["state"]
        if not changed and merged == old_attrs:
            return None
        s["state"], s["attributes"], s["lu"], s["c"] = state, merged, now, self._next_ctx()
        if changed:
            s["lc"] = now
        diff = {"s": state, "a": merged, "c": s["c"], "lu": now}
        if changed:
            diff["lc"] = now
        entry_diff = {"+": diff}
        removed_attrs = sorted(set(old_attrs) - set(merged))
        if removed_attrs:
            entry_diff["-"] = {"a": removed_attrs}
        return {"entity_id": eid, "diff": entry_diff, "old": old, "new": self.state_obj(s)}

    def _broadcast(self, changes, removed=()):
        if not changes and not removed:
            return
        with self.lock:
            conns = list(self.conns)
        for conn in conns:
            conn.notify(changes, removed)

    def set_states(self, updates):
        """Validate the entire batch before mutating any state (atomic)."""
        if not isinstance(updates, list):
            raise ValueError("updates must be a list")
        validated = []
        for u in updates:
            if not isinstance(u, dict):
                raise ValueError("each update must be an object")
            eid = u.get("entity_id")
            if not isinstance(eid, str) or not ENTITY_ID_RE.match(eid):
                raise ValueError(f"invalid entity_id: {eid!r}")
            attrs = u.get("attributes")
            if attrs is not None and not isinstance(attrs, dict):
                raise ValueError(f"attributes for {eid} must be an object")
            validated.append((eid, u.get("state"), attrs))

        changes = []
        now = time.time()
        with self.lock:
            for eid, st_val, attrs in validated:
                new_st = str(st_val) if st_val is not None else self.states.get(eid, {}).get("state", "unknown")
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
                    if dom == "cover":
                        st = "closed" if cur["state"] == "open" else "open"
                    elif dom == "lock":
                        st = "unlocked" if cur["state"] == "locked" else "locked"
                    else:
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
        removed = []
        now = time.time()
        with self.lock:
            self.calls.clear()
            extra = [eid for eid in list(self.states) if eid not in self._initial]
            for eid in extra:
                del self.states[eid]
                removed.append(eid)
            for eid, orig in self._initial.items():
                ch = self._apply(eid, orig["state"], orig["attributes"], now, replace_attrs=True)
                if ch:
                    changes.append(ch)
        self._broadcast(changes, removed)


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

    def notify(self, changes, removed=()):
        for sub_id in list(self.ent_subs):
            ev = {}
            added = {ch["entity_id"]: ch["added"] for ch in changes if "added" in ch}
            changed = {ch["entity_id"]: ch["diff"] for ch in changes if "diff" in ch}
            if added:
                ev["a"] = added
            if changed:
                ev["c"] = changed
            if removed:
                ev["r"] = list(removed)
            if not ev:
                continue
            try:
                self.send({"id": sub_id, "type": "event", "event": ev})
            except OSError:
                pass


class StandaloneHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def _guard_loopback(self):
        if not is_loopback_host(self.headers.get("Host")):
            self._send(403, b"forbidden host", "text/plain")
            return False
        if not is_loopback_origin(self.headers.get("Origin")):
            self._send(403, b"forbidden origin", "text/plain")
            return False
        return True

    def _send(self, code, body, ctype):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        origin = self.headers.get("Origin")
        if origin and is_loopback_origin(origin):
            self.send_header("Access-Control-Allow-Origin", origin)
            self.send_header("Vary", "Origin")
        self.end_headers()
        if self.command != "HEAD":
            try:
                self.wfile.write(body)
            except (BrokenPipeError, ConnectionResetError):
                self.close_connection = True

    def _json(self, obj, code=200):
        self._send(code, json.dumps(obj).encode("utf-8"), "application/json")

    def do_HEAD(self):
        self.do_GET()

    def do_OPTIONS(self):
        if not self._guard_loopback():
            return
        self.send_response(204)
        origin = self.headers.get("Origin")
        if origin and is_loopback_origin(origin):
            self.send_header("Access-Control-Allow-Origin", origin)
            self.send_header("Vary", "Origin")
        self.send_header("Access-Control-Allow-Headers", "authorization, content-type")
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Content-Length", "0")
        self.end_headers()

    def do_GET(self):
        if not self._guard_loopback():
            return
        url = urllib.parse.urlsplit(self.path)
        path, q = url.path, urllib.parse.parse_qs(url.query)
        hub = self.server.hub
        if path == "/api/websocket":
            return self._websocket()
        if path == "/auth/authorize":
            back = q.get("redirect_uri", [""])[0]
            if not back or any(ord(ch) < 0x20 or ord(ch) == 0x7F for ch in back):
                return self._send(400, b"bad redirect_uri", "text/plain")
            parsed_back = urllib.parse.urlsplit(back)
            if parsed_back.scheme not in ("http", "https") or (parsed_back.hostname or "").lower() not in LOOPBACK_HOSTS:
                return self._send(400, b"non-loopback redirect_uri", "text/plain")
            loc = f"{back}{'&' if '?' in back else '?'}code=vitro&state={urllib.parse.quote(q.get('state', [''])[0])}&storeToken=true"
            self.send_response(302)
            self.send_header("Location", loc)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if path == "/manifest.json":
            return self._json({"name": "Home Assistant", "short_name": "Vitro", "start_url": f"/{hub.slug}/{hub.view_paths()[0]}", "display": "standalone"})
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
        if not self._guard_loopback():
            return
        url = urllib.parse.urlsplit(self.path)
        n = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(n) if n else b""
        hub = self.server.hub
        if url.path == "/auth/token":
            tok = "sim-" + hub._next_ctx()
            return self._json({"access_token": tok, "refresh_token": tok, "token_type": OAUTH_SCHEME, "expires_in": 86400 * 365})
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
        # RFC 6455 §4.2.2 requires SHA-1 for the WebSocket handshake accept key (not cryptographic auth).
        digest = hashlib.sha1((key + WS_GUID).encode(), usedforsecurity=False).digest()  # nosemgrep
        accept = base64.b64encode(digest).decode()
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
                elif t == "get_services":
                    conn.send({"id": mid, "type": "result", "success": True, "result": {}})
                elif t == "get_states":
                    with hub.lock:
                        conn.send({"id": mid, "type": "result", "success": True, "result": [hub.state_obj(s) for s in hub.states.values()]})
                elif t == "subscribe_entities":
                    conn.ent_subs.add(mid)
                    conn.send({"id": mid, "type": "result", "success": True, "result": None})
                    with hub.lock:
                        init = {e: {"s": s["state"], "a": s["attributes"], "c": s["c"], "lc": s["lc"], "lu": s["lu"]} for e, s in hub.states.items()}
                    conn.send({"id": mid, "type": "event", "event": {"a": init}})
                elif t == "subscribe_events":
                    conn.send({"id": mid, "type": "result", "success": True, "result": None})
                elif t == "get_panels":
                    panels = {
                        "home": {"component_name": "home", "icon": "mdi:home", "title": "home", "config": None, "url_path": "home", "require_admin": False},
                        "lovelace": {"component_name": "lovelace", "icon": None, "title": None, "config": {"mode": "storage"}, "url_path": "lovelace", "require_admin": False},
                        hub.slug: {"component_name": "lovelace", "icon": "mdi:view-dashboard", "title": hub.title, "config": {"mode": "storage"}, "url_path": hub.slug, "require_admin": False, "show_in_sidebar": True},
                    }
                    conn.send({"id": mid, "type": "result", "success": True, "result": panels})
                elif t == "lovelace/dashboards/list":
                    conn.send({"id": mid, "type": "result", "success": True, "result": [{"id": hub.slug, "url_path": hub.slug, "title": hub.title, "mode": "storage"}]})
                elif t == "lovelace/info":
                    conn.send({"id": mid, "type": "result", "success": True, "result": {"resource_mode": "storage"}})
                elif t == "lovelace/config":
                    conn.send({"id": mid, "type": "result", "success": True, "result": hub.dashboard})
                elif t == "lovelace/resources":
                    conn.send({"id": mid, "type": "result", "success": True, "result": []})
                elif t == "auth/current_user":
                    conn.send({"id": mid, "type": "result", "success": True, "result": {"id": "vitro-sim", "name": "Vitro Sandbox", "is_owner": True, "is_admin": True}})
                elif t == "auth/sign_path":
                    p = m.get("path", "")
                    conn.send({"id": mid, "type": "result", "success": True, "result": {"path": f"{p}{'&' if '?' in p else '?'}authSig=vitro"}})
                elif t == "frontend/get_themes":
                    conn.send({"id": mid, "type": "result", "success": True, "result": {"default_theme": "default", "darkMode": False, "theme": "default", "themes": hub.themes}})
                elif t in ("frontend/get_translations", "frontend/get_icons"):
                    conn.send({"id": mid, "type": "result", "success": True, "result": {"resources": {}}})
                elif t in ("frontend/get_user_data", "frontend/get_system_data"):
                    conn.send({"id": mid, "type": "result", "success": True, "result": {"value": None}})
                elif t in ("frontend/subscribe_user_data", "frontend/subscribe_system_data"):
                    conn.send({"id": mid, "type": "result", "success": True, "result": None})
                    conn.send({"id": mid, "type": "event", "event": {"value": None}})
                elif t == "config/entity_registry/list_for_display":
                    conn.send({"id": mid, "type": "result", "success": True, "result": {"entity_categories": {"0": "config", "1": "diagnostic"}, "entities": []}})
                elif t in (
                    "config/device_registry/list",
                    "config/area_registry/list",
                    "config/floor_registry/list",
                    "config/label_registry/list",
                    "config/entity_registry/list",
                    "config/category_registry/list",
                ):
                    conn.send({"id": mid, "type": "result", "success": True, "result": []})
                elif t == "brands/access_token":
                    conn.send({"id": mid, "type": "result", "success": True, "result": {"token": hub._next_ctx()}})
                elif t == "repairs/list_issues":
                    conn.send({"id": mid, "type": "result", "success": True, "result": {"issues": []}})
                elif t == "recorder/info":
                    conn.send({"id": mid, "type": "result", "success": True, "result": {"backlog": 0, "db_in_default_location": True, "max_backlog": 40000, "migration_in_progress": False, "migration_is_live": False, "recording": True, "thread_running": True}})
                elif t == "persistent_notification/subscribe":
                    conn.send({"id": mid, "type": "result", "success": True, "result": None})
                    conn.send({"id": mid, "type": "event", "event": {"type": "current", "notifications": {}}})
                elif t == "labs/subscribe":
                    conn.send({"id": mid, "type": "result", "success": True, "result": None})
                    conn.send({"id": mid, "type": "event", "event": {
                        "preview_feature": m.get("preview_feature"), "domain": m.get("domain"), "enabled": False,
                        "is_built_in": True, "feedback_url": None, "learn_more_url": None, "report_issue_url": None,
                    }})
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


class _SimHTTPServer(ThreadingHTTPServer):
    """High-backlog loopback HTTP server so HA's frontend can fetch dozens of ES modules concurrently."""

    request_queue_size = 256
    allow_reuse_address = True
    daemon_threads = True


def serve_standalone(dashboard_config, slug, port=8091, states=None, themes=None, local_dir=None, overrides=None, no_frontend=False):
    front = None if no_frontend else os.path.realpath(ensure_frontend_root())
    index = b"<!doctype html><title>Vitro Sim (no frontend)</title>" if front is None else render_index(front)
    srv = _SimHTTPServer(("127.0.0.1", port), StandaloneHandler)
    srv.front = front
    srv.index = index
    srv.local_dir = local_dir
    srv.hub = StandaloneHub(dashboard_config, slug, states, themes, overrides)
    return srv


def _run_auditor(dashboard_path):
    if not os.environ.get("GLASSWORKS_VITRO_COMPAT_DIR") and not os.path.isfile(os.path.join(HERE, "native-options.json")):
        repo_root = os.path.abspath(os.path.join(HERE, "..", "..", "..", ".."))
        compat_probe = os.path.join(
            repo_root, "engines", "engine-vitro", "src", "main", "resources",
            "dev", "glassworks", "engine", "vitro", "compat", "native-options.json",
        )
        if not os.path.isfile(compat_probe):
            print(
                "vitro_sim: --audit outside a Glassworks checkout requires GLASSWORKS_VITRO_COMPAT_DIR "
                "(run panel_manage.py audit --panel <url> or --commit <sha> to fetch compat manifests first)",
                file=sys.stderr,
            )
            return 3
    old_argv = list(sys.argv)
    try:
        sys.argv = [AUDITOR, dashboard_path]
        try:
            runpy.run_path(AUDITOR, run_name="__main__")
            return 0
        except SystemExit as ex:
            return int(ex.code) if isinstance(ex.code, int) else (0 if ex.code is None else 1)
    finally:
        sys.argv = old_argv


def _delegate_to_showcase(repo_showcase, showcase_argv):
    spec = importlib.util.spec_from_file_location("showcase_ha", repo_showcase)
    mod = importlib.util.module_from_spec(spec)
    old_argv = list(sys.argv)
    try:
        sys.argv = [repo_showcase, *showcase_argv]
        spec.loader.exec_module(mod)
        mod.main()
    finally:
        sys.argv = old_argv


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
    ap.add_argument("--audit", action="store_true", help="Run audit_vitro_dashboard.py first and stop unless Vitro draws every card itself")
    ap.add_argument("--no-frontend", action="store_true", help="API/WebSocket only (skip pinned HA frontend download)")
    ap.add_argument("--standalone", action="store_true", help="Force standalone server even inside a Glassworks checkout")
    args = ap.parse_args(argv)

    # before the audit and the checkout's own server, which read the files again: one message for all of them
    dash = load_structured(args.dashboard)
    themes = load_structured(args.theme) if args.theme else None

    if args.audit:
        rc = _run_auditor(args.dashboard)
        if rc == 2:
            print("Warning: auditor reported strategy/check-on-panel (exit 2); continuing to preview", file=sys.stderr)
        elif rc != 0:
            raise SystemExit(rc)

    repo_showcase = None if args.standalone else find_repo_showcase()
    if repo_showcase:
        showcase_argv = ["--port", str(args.port), "--dashboard", args.dashboard]
        for flag, val in (
            ("--slug", args.slug), ("--states", args.states), ("--theme", args.theme),
            ("--local-dir", args.local_dir), ("--lang", args.lang), ("--tz", args.tz), ("--location", args.location),
        ):
            if val:
                showcase_argv += [flag, val]
        if args.no_frontend:
            showcase_argv.append("--no-frontend")
        _delegate_to_showcase(repo_showcase, showcase_argv)
        return

    slug = args.slug or re.sub(r"[^a-z0-9_-]+", "-", os.path.splitext(os.path.basename(args.dashboard))[0].lower()).strip("-") or "dashboard"
    states = load_states_snapshot(args.states) if args.states else None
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
