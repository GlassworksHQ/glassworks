#!/usr/bin/env python3
"""Read-only Home Assistant entity, usage & dashboard snapshot for offline Vitro dashboard simulation (MIT).

Supports both:
  1. Home Assistant REST API (`--ha-url http://homeassistant.local:8123 --token-file ...`)
  2. Home Assistant MCP HTTP webhook (`--mcp-url-file ...` or `--mcp-url ...`)

Outputs:
  - `--out states.json`   : sanitized entity state snapshot (mode 0600, secrets/PII scrubbed recursively) ready for `vitro_sim.py --states`
  - `--dashboard-out dash.json` with `--dashboard my-dash`: that dashboard's config as Home Assistant finished it, with
                           includes and templates (lovelace_gen) filled in, ready for `audit_vitro_dashboard.py`
  - `--summary summary.md`: domain inventory, controllable lighting circuits, offline/unavailable devices, and optional recent usage
"""
import argparse
import base64
import collections
import datetime
import json
import os
import re
import socket
import ssl
import struct
import sys
import urllib.error
import urllib.parse
import urllib.request

from private_file import write_file

SECRET_ATTR_RE = re.compile(
    r"(token|password|passwd|secret|api_?key|private_?key|authorization|cookie|ssid|bssid|mac|latitude|longitude|gps|pin|geocoded|thoroughfare|postal_?code|street|address|\blocation\b|^(?:access_)?code$)",
    re.IGNORECASE,
)
SAFE_ATTR_NAMES = frozenset({"code_format", "code_arm_required", "color_mode", "supported_color_modes"})
GEOCODED_ALLOWLIST = frozenset({"friendly_name", "icon", "device_class", "unit_of_measurement"})
SECRET_STATE_ENTITY_RE = re.compile(
    r"(?:^|[._\s-])(ssid|bssid|mac(?:_?address)?|password|passwd|secret|token|api_?key|private_?key|passcode|pin_?code|webhook|wifi_?name|wi_?fi_?connection|geocoded_?location|(?:public|external|internal|ip)_?address)(?:$|[._\s-])",
    re.IGNORECASE,
)
QUERY_SECRET_RE = re.compile(
    r"([?&](?:token|access_token|authSig|key|api_key|apikey|x-plex-token|password|secret|code)=)[^&\s#]+",
    re.IGNORECASE,
)
URL_USERINFO_RE = re.compile(r"([a-z][a-z0-9+.-]*://)[^\s/]+@", re.IGNORECASE)
JWT_RE = re.compile(r"eyJ[A-Za-z0-9_-]{6,}\.[A-Za-z0-9_-]{6,}\.[A-Za-z0-9_-]{6,}")
BEARER_RE = re.compile(r"\b(Bearer\s+)[A-Za-z0-9._~+/=-]{6,}", re.IGNORECASE)
MAC_ADDR_RE = re.compile(r"\b(?:[0-9a-fA-F]{2}[:-]){5}[0-9a-fA-F]{2}\b")
# Keys whose value is redacted in a saved dashboard. Home Assistant fills in `!secret` values, so they can be in it.
# Not a bare `key`: cards use it.
SECRET_CONFIG_KEY_RE = re.compile(
    r"(?:^|_)(?:token|password|passwd|passphrase|passcode|secret|credential|api_?key|access_?key|private_?key|authorization|cookie|ssid|code|pin|webhook(?:_id|_url)?)s?$")
WEBHOOK_RE = re.compile(r"(/api/webhook/|hooks\.nabu\.casa/)[^\s\"'?#&/<>]+", re.IGNORECASE)
MAX_WS_BYTES = 64 * 1024 * 1024
CORE_DOMAINS = (
    "light", "switch", "climate", "media_player", "cover", "fan", "lock",
    "button", "weather", "camera", "scene", "script", "person", "sun",
    "binary_sensor", "sensor", "select", "input_boolean", "input_select",
)


class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Refuse all 3xx redirects so HA tokens / MCP webhooks are never forwarded cross-origin."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        raise urllib.error.HTTPError(req.full_url, code, f"refused redirect ({code})", headers, fp)


def _http_opener():
    opener = urllib.request.OpenerDirector()
    for handler in (
        urllib.request.UnknownHandler(),
        urllib.request.HTTPHandler(),
        urllib.request.HTTPSHandler(),
        _NoRedirectHandler(),
        urllib.request.HTTPDefaultErrorHandler(),
        urllib.request.HTTPErrorProcessor(),
    ):
        opener.add_handler(handler)
    return opener


_OPENER = _http_opener()


def _scrub_wifi_qrs(text):
    """Linear-time parser that redacts SSID (S:) and password (P:) fields in WIFI: QR payloads."""
    out = []
    i = 0
    low = text.lower()
    n = len(text)
    while i < n:
        pos = low.find("wifi:", i)
        if pos < 0:
            out.append(text[i:])
            break
        out.append(text[i:pos + 5])
        j = pos + 5
        while j < n and text[j] not in "\r\n":
            if text[j] == ";":
                out.append(";")
                j += 1
                break
            start = j
            while j < n and text[j] not in ";\r\n":
                if text[j] == "\\" and j + 1 < n:
                    j += 2
                else:
                    j += 1
            field = text[start:j]
            if len(field) >= 2 and field[1] == ":" and field[0] in "SsPp":
                out.append(field[:2] + "REDACTED")
            else:
                out.append(field)
            if j < n and text[j] == ";":
                out.append(";")
                j += 1
        i = j
    return "".join(out)


def scrub_text(text):
    """Scrub query tokens, webhook addresses, URL userinfo credentials, Bearer tokens, Wi-Fi QR strings, MACs, and JWTs."""
    s = WEBHOOK_RE.sub(r"\1REDACTED", QUERY_SECRET_RE.sub(r"\1REDACTED", text))
    s = URL_USERINFO_RE.sub(r"\1REDACTED@", s)
    s = JWT_RE.sub("REDACTED_JWT", s)
    s = BEARER_RE.sub(r"\1REDACTED", s)
    s = _scrub_wifi_qrs(s)
    s = MAC_ADDR_RE.sub("REDACTED_MAC", s)
    return s


def sanitize_value(v, depth=0):
    """Recursively sanitize dicts, lists, and strings to prevent nested secret or PII leaks."""
    if depth > 8:
        return None
    if isinstance(v, str):
        return scrub_text(v)
    if isinstance(v, (int, float, bool)) or v is None:
        return v
    if isinstance(v, list):
        return [sanitize_value(item, depth + 1) for item in v[:100]]
    if isinstance(v, dict):
        clean = {}
        for k, val in v.items():
            ks = str(k)
            if ks.lower() not in SAFE_ATTR_NAMES and SECRET_ATTR_RE.search(ks):
                continue
            clean[ks] = sanitize_value(val, depth + 1)
        return clean
    return str(v)


def _is_secret_key(key):
    """`apiKey`, `api-key` and `API_KEY` alike."""
    return SECRET_CONFIG_KEY_RE.search(re.sub(r"(?<=[a-z0-9])(?=[A-Z])", "_", key).replace("-", "_").lower()) is not None


def sanitize_dashboard(v, secret=False):
    """The config with secrets redacted and every key, card and list item kept, so that an audit still sees all of it."""
    if isinstance(v, dict):
        return {k: sanitize_dashboard(val, secret or _is_secret_key(str(k))) for k, val in v.items()}
    if isinstance(v, list):
        return [sanitize_dashboard(item, secret) for item in v]
    if secret and isinstance(v, (str, int, float)) and not isinstance(v, bool):
        return "REDACTED"
    return scrub_text(v) if isinstance(v, str) else v


def _is_sensitive_state(entity_id, attrs):
    domain = entity_id.split(".", 1)[0]
    if domain == "input_text" and str(attrs.get("mode", "")).lower() == "password":
        return True
    if domain in ("sensor", "input_text", "device_tracker"):
        fname = str(attrs.get("friendly_name", ""))
        if SECRET_STATE_ENTITY_RE.search(entity_id) or SECRET_STATE_ENTITY_RE.search(fname):
            return True
    return False


def sanitize_states(raw_states):
    out = []
    for item in raw_states:
        if not isinstance(item, dict) or not isinstance(item.get("entity_id"), str):
            continue
        eid = item["entity_id"]
        attrs = item.get("attributes") if isinstance(item.get("attributes"), dict) else {}
        raw_state = str(item.get("state", "unknown"))
        if _is_sensitive_state(eid, attrs) and raw_state not in ("unknown", "unavailable", ""):
            clean_state = "REDACTED"
        else:
            clean_state = scrub_text(raw_state)
        if "geocoded_location" in eid.lower():
            filtered = {k: v for k, v in attrs.items() if str(k).lower() in GEOCODED_ALLOWLIST}
            clean_attrs = sanitize_value(filtered)
        else:
            clean_attrs = sanitize_value(attrs)
        out.append({
            "entity_id": eid,
            "state": clean_state,
            "attributes": clean_attrs,
        })
    out.sort(key=lambda x: x["entity_id"])
    return out


def _rest_get(base, token, path, timeout=20):
    req = urllib.request.Request(
        base.rstrip("/") + path,
        headers={"Authorization": f"Bearer {token}", "Accept": "application/json"},
    )
    with _OPENER.open(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def fetch_via_rest(ha_url, token, history_hours=0):
    states = sanitize_states(_rest_get(ha_url, token, "/api/states"))
    history_counts = {}
    if history_hours > 0:
        lights = [s["entity_id"] for s in states if s["entity_id"].startswith(("light.", "switch."))][:40]
        if lights:
            since = (datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(hours=history_hours)).isoformat()
            q = urllib.parse.urlencode({"filter_entity_id": ",".join(lights), "minimal_response": "1"})
            try:
                hist = _rest_get(ha_url, token, f"/api/history/period/{urllib.parse.quote(since)}?{q}", timeout=30)
                for series in hist if isinstance(hist, list) else []:
                    if not series:
                        continue
                    eid = series[0].get("entity_id")
                    transitions = sum(1 for pt in series if pt.get("state") == "on")
                    if eid:
                        history_counts[eid] = transitions
            except (OSError, ValueError, urllib.error.HTTPError) as err:
                print(f"Warning: could not fetch lighting history: {err}", file=sys.stderr)
    return states, history_counts


class _WebSocket:
    """Just enough of RFC 6455 to ask Home Assistant's WebSocket API one question."""

    def __init__(self, ha_url, timeout=30):
        url = urllib.parse.urlsplit(ha_url.rstrip("/") + "/api/websocket")
        if url.scheme not in ("http", "https") or not url.hostname:
            raise SystemExit(f"invalid --ha-url: {ha_url!r}")
        self.file = None
        self.sock = socket.create_connection((url.hostname, url.port or (443 if url.scheme == "https" else 80)), timeout=timeout)
        try:
            self._open(url)
        except BaseException:
            self.close()
            raise

    def _open(self, url):
        if url.scheme == "https":
            self.sock = ssl.create_default_context().wrap_socket(self.sock, server_hostname=url.hostname)
        self.file = self.sock.makefile("rb")
        key = base64.b64encode(os.urandom(16)).decode()
        self.sock.sendall((f"GET {url.path} HTTP/1.1\r\nHost: {url.netloc.rpartition('@')[2]}\r\nUpgrade: websocket\r\n"
                           f"Connection: Upgrade\r\nSec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n").encode())
        status = self.file.readline(4096).split()
        if len(status) < 2 or status[1] != b"101":
            raise OSError("Home Assistant didn't open its WebSocket API")
        while self.file.readline(65536).strip():
            pass

    def close(self):
        if self.file:
            self.file.close()
        self.sock.close()

    def _send(self, op, data):
        size = len(data)
        head = struct.pack("!BB", 0x80 | op, 0x80 | size) if size < 126 else struct.pack("!BBH", 0x80 | op, 0x80 | 126, size)
        mask = os.urandom(4)
        self.sock.sendall(head + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))

    def send(self, message):
        self._send(1, json.dumps(message).encode())

    def _read(self, size):
        data = self.file.read(size)
        if len(data) != size:
            raise OSError("Home Assistant closed the connection")
        return data

    def receive(self):
        """The next message. Answers pings and joins one that comes in parts."""
        message = b""
        while True:
            first, size = self._read(2)
            op, size = first & 0x0F, size & 0x7F
            if size == 126:
                size = struct.unpack("!H", self._read(2))[0]
            elif size == 127:
                size = struct.unpack("!Q", self._read(8))[0]
            if len(message) + size > MAX_WS_BYTES:
                raise OSError("Home Assistant's answer is too big")
            data = self._read(size)
            if op == 8:
                raise OSError("Home Assistant closed the connection")
            if op == 9:
                self._send(10, data)
            elif op in (0, 1):
                message += data
                if first & 0x80:
                    return json.loads(message)


def dashboard_path(raw):
    """The dashboard's own part of its address: `my-dash` for `my-dash`, `/my-dash/home` or its whole URL. None is the default one."""
    path = urllib.parse.urlsplit(raw.strip()).path.strip("/").split("/")[0]
    return None if path in ("", "lovelace", "default") else path


def dashboard_via_websocket(ha_url, token, path):
    ws = _WebSocket(ha_url)
    try:
        ws.receive()  # auth_required
        ws.send({"type": "auth", "access_token": token})
        if ws.receive().get("type") != "auth_ok":
            raise SystemExit("Home Assistant refused the token")
        # Without a url_path, Home Assistant answers with `lovelace`, else its default dashboard.
        ws.send({"id": 1, "type": "lovelace/config", **({"url_path": path} if path else {})})
        while True:
            msg = ws.receive()
            if msg.get("id") == 1 and msg.get("type") == "result":
                break
    finally:
        ws.close()
    if not msg.get("success"):
        raise SystemExit(f"Home Assistant has no config for the dashboard {path or 'lovelace'!r}: {(msg.get('error') or {}).get('message')}")
    return msg.get("result")


def dashboard_via_mcp(mcp_url, path):
    client = McpClient(mcp_url)
    client.initialize()
    if "ha_config_get_dashboard" not in client.list_tools():
        raise SystemExit("This MCP server can't read dashboards (no ha_config_get_dashboard tool). Use --ha-url with --token-file")
    res = client.call_tool("ha_config_get_dashboard", {"url_path": path or "default"})
    for part in (res, res.get("data") if isinstance(res, dict) else None):
        config = part.get("config") if isinstance(part, dict) else None
        if isinstance(config, dict):
            return config
    raise SystemExit(f"The MCP server has no config for the dashboard {path or 'lovelace'!r}")


class McpClient:
    """Minimal Streamable-HTTP JSON-RPC client for Home Assistant MCP webhooks."""

    def __init__(self, url):
        self.url = url.strip()
        self.session_id = None
        self._id = 0

    def _post(self, payload, expect_id=None, timeout=30):
        headers = {
            "Content-Type": "application/json",
            "Accept": "application/json, text/event-stream",
        }
        if self.session_id:
            headers["Mcp-Session-Id"] = self.session_id
        req = urllib.request.Request(self.url, data=json.dumps(payload).encode("utf-8"), headers=headers, method="POST")
        with _OPENER.open(req, timeout=timeout) as resp:
            sid = resp.headers.get("Mcp-Session-Id") or resp.headers.get("mcp-session-id")
            if sid:
                self.session_id = sid
            if expect_id is None:
                return {}
            ctype = resp.headers.get("Content-Type", "")
            if "text/event-stream" in ctype:
                # Stream line-by-line until the matching JSON-RPC id arrives so persistent SSE streams never hang.
                fallback = None
                for raw_line in resp:
                    line = raw_line.decode("utf-8", "replace").strip()
                    if not line.startswith("data:"):
                        continue
                    chunk = line[5:].strip()
                    if not chunk:
                        continue
                    try:
                        msg = json.loads(chunk)
                    except ValueError:
                        continue
                    fallback = msg
                    if isinstance(msg, dict) and msg.get("id") == expect_id:
                        return msg
                return fallback or {}
            raw = resp.read().decode("utf-8", "replace")
            return json.loads(raw) if raw.strip() else {}

    def rpc(self, method, params=None):
        self._id += 1
        req_id = self._id
        res = self._post({"jsonrpc": "2.0", "id": req_id, "method": method, "params": params or {}}, expect_id=req_id)
        if "error" in res:
            raise RuntimeError(f"MCP {method} failed: {res['error']}")
        return res.get("result", {})

    def notify(self, method, params=None):
        payload = {"jsonrpc": "2.0", "method": method}
        if params is not None:
            payload["params"] = params
        try:
            self._post(payload, expect_id=None)
        except (OSError, urllib.error.HTTPError) as err:
            print(f"Warning: MCP notification {method} returned error: {err}", file=sys.stderr)

    def initialize(self):
        self.rpc("initialize", {
            "protocolVersion": "2024-11-05",
            "capabilities": {},
            "clientInfo": {"name": "glassworks-ha-snapshot", "version": "1.0"},
        })
        self.notify("notifications/initialized")

    def list_tools(self):
        return [t.get("name") for t in self.rpc("tools/list").get("tools", []) if isinstance(t, dict)]

    def call_tool(self, name, arguments=None):
        res = self.rpc("tools/call", {"name": name, "arguments": arguments or {}})
        content = res.get("content") or []
        for part in content:
            if isinstance(part, dict) and part.get("type") == "text":
                text = part.get("text", "")
                try:
                    return json.loads(text)
                except ValueError:
                    return text
        return res


def _extract_mcp_states(payload):
    """Normalize JSON HA MCP tool responses into a list of {entity_id, state, attributes} dicts."""
    if isinstance(payload, list):
        return payload
    if not isinstance(payload, dict):
        return []
    inner = payload.get("data", payload) if isinstance(payload.get("data"), dict) else payload
    for key in ("states", "entities", "results"):
        val = inner.get(key)
        if isinstance(val, list):
            return val
        if isinstance(val, dict):
            return [{"entity_id": k, **v} if isinstance(v, dict) else {"entity_id": k, "state": str(v)} for k, v in val.items()]
    if "entity_id" in inner:
        return [inner]
    return []


def fetch_via_mcp(mcp_url):
    client = McpClient(mcp_url)
    client.initialize()
    tools = set(client.list_tools())
    collected = {}

    for tool_name, args in (("ha_get_states", {}), ("ha_get_state", {})):
        if tool_name in tools:
            try:
                for st in _extract_mcp_states(client.call_tool(tool_name, args)):
                    if isinstance(st, dict) and isinstance(st.get("entity_id"), str):
                        collected[st["entity_id"]] = st
                if collected:
                    break
            except (OSError, ValueError, RuntimeError) as err:
                print(f"Warning: MCP tool {tool_name} failed: {err}", file=sys.stderr)

    if not collected and "ha_search_entities" in tools:
        for domain in CORE_DOMAINS:
            try:
                res = client.call_tool("ha_search_entities", {"domain_filter": domain, "limit": 200})
                for st in _extract_mcp_states(res):
                    if isinstance(st, dict) and isinstance(st.get("entity_id"), str):
                        collected[st["entity_id"]] = st
            except (OSError, ValueError, RuntimeError) as err:
                print(f"Warning: MCP domain {domain} search failed: {err}", file=sys.stderr)

    if not collected:
        raise SystemExit(
            f"Could not read entities from MCP endpoint (available tools: {', '.join(sorted(tools))[:300]})"
        )
    return sanitize_states(list(collected.values())), {}


def build_summary(states, history_counts=None):
    by_domain = collections.defaultdict(list)
    unavailable = []
    for s in states:
        dom = s["entity_id"].split(".", 1)[0]
        by_domain[dom].append(s)
        if s["state"] in ("unavailable", "unknown") and dom in ("light", "switch", "climate", "media_player", "lock", "cover"):
            unavailable.append(s)

    lines = [
        "# Home Assistant Entity Snapshot",
        "",
        f"Total entities captured: **{len(states)}**",
        "",
        "## Counts by domain",
        "",
        "| Domain | Count |",
        "|---|---:|",
    ]
    for dom, items in sorted(by_domain.items(), key=lambda kv: (-len(kv[1]), kv[0])):
        lines.append(f"| `{dom}` | {len(items)} |")

    if unavailable:
        lines += ["", "## Unavailable / unknown controllable entities", ""]
        for s in unavailable:
            fn = s["attributes"].get("friendly_name") or s["entity_id"]
            lines.append(f"- `{s['entity_id']}` ({fn}): `{s['state']}`")

    for dom, heading in (("light", "Lights"), ("climate", "Climate"), ("media_player", "Media players"),
                         ("lock", "Locks"), ("cover", "Covers"), ("button", "Buttons")):
        items = by_domain.get(dom) or []
        if not items:
            continue
        lines += ["", f"## {heading} ({len(items)})", ""]
        for s in items:
            fn = s["attributes"].get("friendly_name") or s["entity_id"]
            extra = ""
            if history_counts and s["entity_id"] in history_counts:
                extra = f" · on-events: {history_counts[s['entity_id']]}"
            lines.append(f"- `{s['entity_id']}` — {fn} (`{s['state']}`){extra}")

    return "\n".join(lines) + "\n"


def _read_secret_file(path):
    with open(path, encoding="utf-8") as f:
        val = f.read().strip()
    if not val:
        raise SystemExit(f"secret file is empty: {path}")
    return val


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--ha-url", help="Home Assistant base URL for REST mode (e.g. http://homeassistant.local:8123)")
    ap.add_argument("--token-file", help="File containing Home Assistant long-lived access token")
    ap.add_argument("--token-env", default="HA_TOKEN", help="Env var containing HA token (default: HA_TOKEN)")
    ap.add_argument("--mcp-url", help="Home Assistant MCP HTTP webhook URL")
    ap.add_argument("--mcp-url-file", help="File containing the Home Assistant MCP HTTP webhook URL")
    ap.add_argument("--history-hours", type=int, default=24, help="REST mode: hours of lighting/switch history to summarize (0 to skip)")
    ap.add_argument("--out", help="Output sanitized states JSON path (feed into vitro_sim.py --states)")
    ap.add_argument("--summary", help="Optional Markdown summary output path")
    ap.add_argument("--dashboard", help="Dashboard to save as Home Assistant finished it: the first part of its path, such as my-dash (lovelace: the default)")
    ap.add_argument("--dashboard-out", help="Output path for that dashboard's config, as JSON (feed into audit_vitro_dashboard.py)")
    args = ap.parse_args(argv)
    if bool(args.dashboard) != bool(args.dashboard_out):
        ap.error("--dashboard and --dashboard-out go together")
    if not args.out and not args.dashboard:
        ap.error("pass --out, or --dashboard with --dashboard-out")
    if args.summary and not args.out:
        ap.error("--summary needs --out")

    mcp_url = _read_secret_file(args.mcp_url_file) if args.mcp_url_file else args.mcp_url
    if mcp_url:
        token = None
    elif args.ha_url:
        token = _read_secret_file(args.token_file) if args.token_file else os.environ.get(args.token_env, "").strip()
        if not token:
            raise SystemExit("REST mode requires --token-file or --token-env (HA_TOKEN)")
    else:
        raise SystemExit("Pass either --mcp-url-file / --mcp-url OR --ha-url with --token-file / HA_TOKEN")

    if args.dashboard:
        path = dashboard_path(args.dashboard)
        try:
            config = dashboard_via_mcp(mcp_url, path) if mcp_url else dashboard_via_websocket(args.ha_url, token, path)
        except (OSError, ValueError, RuntimeError) as err:
            raise SystemExit(f"Could not read the dashboard: {err}") from err
        access = write_file(args.dashboard_out, json.dumps(sanitize_dashboard(config), indent=2, ensure_ascii=False).encode("utf-8"))
        print(f"Wrote the finished dashboard to {args.dashboard_out}{access}. It can still hold private details. Don't share or commit it.")
    if not args.out:
        return

    states, hist = fetch_via_mcp(mcp_url) if mcp_url else fetch_via_rest(args.ha_url, token, args.history_hours)
    access = write_file(args.out, json.dumps(states, indent=2).encode("utf-8"))
    summary = build_summary(states, hist)
    if args.summary:
        write_file(args.summary, summary.encode("utf-8"))
    print(f"Wrote {len(states)} sanitized entities to {args.out}{access}")
    if args.summary:
        print(f"Wrote summary to {args.summary}")


if __name__ == "__main__":
    main()
