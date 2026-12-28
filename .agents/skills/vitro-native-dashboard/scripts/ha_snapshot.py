#!/usr/bin/env python3
"""Read-only Home Assistant entity & usage snapshot for offline Vitro dashboard simulation (MIT).

Supports both:
  1. Home Assistant REST API (`--ha-url http://homeassistant.local:8123 --token-file ...`)
  2. Home Assistant MCP HTTP webhook (`--mcp-url-file ...` or `--mcp-url ...`)

Outputs:
  - `--out states.json`   : sanitized entity state snapshot (`[{"entity_id", "state", "attributes"}]`) ready for `vitro_sim.py --states`
  - `--summary summary.md`: domain inventory, controllable lighting circuits, offline/unavailable devices, and optional recent usage
"""
import argparse
import collections
import datetime
import json
import os
import re
import urllib.error
import urllib.parse
import urllib.request

SECRET_ATTR_RE = re.compile(r"(token|password|secret|api_key|authorization|cookie)", re.IGNORECASE)
QUERY_TOKEN_RE = re.compile(r"([?&](?:token|access_token|authSig|key)=)[^&\s]+", re.IGNORECASE)
CORE_DOMAINS = (
    "light", "switch", "climate", "media_player", "cover", "fan", "lock",
    "button", "weather", "camera", "scene", "script", "person", "sun",
    "binary_sensor", "sensor", "select", "input_boolean", "input_select",
)


def _http_opener():
    opener = urllib.request.OpenerDirector()
    for handler in (
        urllib.request.UnknownHandler(),
        urllib.request.HTTPHandler(),
        urllib.request.HTTPSHandler(),
        urllib.request.HTTPRedirectHandler(),
        urllib.request.HTTPDefaultErrorHandler(),
        urllib.request.HTTPErrorProcessor(),
    ):
        opener.add_handler(handler)
    return opener


_OPENER = _http_opener()


def sanitize_attributes(attrs):
    """Drop secret-bearing attributes and scrub query tokens from URLs before saving states.json."""
    if not isinstance(attrs, dict):
        return {}
    clean = {}
    for k, v in attrs.items():
        if SECRET_ATTR_RE.search(str(k)):
            continue
        if isinstance(v, str):
            clean[k] = QUERY_TOKEN_RE.sub(r"\1REDACTED", v)
        elif isinstance(v, (int, float, bool)) or v is None:
            clean[k] = v
        elif isinstance(v, list):
            clean[k] = [QUERY_TOKEN_RE.sub(r"\1REDACTED", x) if isinstance(x, str) else x for x in v[:100]]
        elif isinstance(v, dict):
            clean[k] = sanitize_attributes(v)
    return clean


def sanitize_states(raw_states):
    out = []
    for item in raw_states:
        if not isinstance(item, dict) or not isinstance(item.get("entity_id"), str):
            continue
        out.append({
            "entity_id": item["entity_id"],
            "state": str(item.get("state", "unknown")),
            "attributes": sanitize_attributes(item.get("attributes")),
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
            except Exception:
                pass
    return states, history_counts


class McpClient:
    """Minimal Streamable-HTTP JSON-RPC client for Home Assistant MCP webhooks."""

    def __init__(self, url):
        self.url = url.strip()
        self.session_id = None
        self._id = 0

    def _post(self, payload, timeout=30):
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
            raw = resp.read().decode("utf-8", "replace")
            ctype = resp.headers.get("Content-Type", "")
            if "text/event-stream" in ctype:
                last = None
                for line in raw.splitlines():
                    if line.startswith("data:"):
                        chunk = line[5:].strip()
                        if chunk:
                            last = json.loads(chunk)
                return last or {}
            return json.loads(raw) if raw.strip() else {}

    def rpc(self, method, params=None):
        self._id += 1
        res = self._post({"jsonrpc": "2.0", "id": self._id, "method": method, "params": params or {}})
        if "error" in res:
            raise RuntimeError(f"MCP {method} failed: {res['error']}")
        return res.get("result", {})

    def initialize(self):
        self.rpc("initialize", {
            "protocolVersion": "2024-11-05",
            "capabilities": {},
            "clientInfo": {"name": "glassworks-ha-snapshot", "version": "1.0"},
        })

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
    """Normalize diverse HA MCP tool responses into a list of {entity_id, state, attributes} dicts."""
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

    # Prefer bulk state readers exposed by HA's MCP server or ha-mcp community integrations.
    for tool_name, args in (
        ("ha_get_states", {}),
        ("ha_get_state", {}),
        ("GetLiveContext", {}),
    ):
        if tool_name in tools:
            try:
                for st in _extract_mcp_states(client.call_tool(tool_name, args)):
                    if isinstance(st, dict) and isinstance(st.get("entity_id"), str):
                        collected[st["entity_id"]] = st
                if collected:
                    break
            except Exception:
                pass

    if not collected and "ha_search_entities" in tools:
        for domain in CORE_DOMAINS:
            try:
                res = client.call_tool("ha_search_entities", {"domain_filter": domain, "limit": 200})
                for st in _extract_mcp_states(res):
                    if isinstance(st, dict) and isinstance(st.get("entity_id"), str):
                        collected[st["entity_id"]] = st
            except Exception:
                continue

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
    ap.add_argument("--out", required=True, help="Output sanitized states JSON path (feed into vitro_sim.py --states)")
    ap.add_argument("--summary", help="Optional Markdown summary output path")
    args = ap.parse_args(argv)

    mcp_url = _read_secret_file(args.mcp_url_file) if args.mcp_url_file else args.mcp_url
    if mcp_url:
        states, hist = fetch_via_mcp(mcp_url)
    elif args.ha_url:
        token = _read_secret_file(args.token_file) if args.token_file else os.environ.get(args.token_env, "").strip()
        if not token:
            raise SystemExit("REST mode requires --token-file or --token-env (HA_TOKEN)")
        states, hist = fetch_via_rest(args.ha_url, token, args.history_hours)
    else:
        raise SystemExit("Pass either --mcp-url-file / --mcp-url OR --ha-url with --token-file / HA_TOKEN")

    out_dir = os.path.dirname(os.path.abspath(args.out))
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(states, f, indent=2)

    summary = build_summary(states, hist)
    if args.summary:
        s_dir = os.path.dirname(os.path.abspath(args.summary))
        if s_dir:
            os.makedirs(s_dir, exist_ok=True)
        with open(args.summary, "w", encoding="utf-8") as f:
            f.write(summary)
    print(f"Wrote {len(states)} sanitized entities to {args.out}")
    if args.summary:
        print(f"Wrote summary to {args.summary}")


if __name__ == "__main__":
    main()
