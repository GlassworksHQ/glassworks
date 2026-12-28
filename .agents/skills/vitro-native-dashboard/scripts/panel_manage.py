#!/usr/bin/env python3
"""Zero-ADB Glassworks panel client over the local Manage HTTP API (MIT).

Replaces `adb` for Vitro dashboard design and verification:
  - `info`   : read panel model, version, exact `git_commit`, `display` pixels/density, and live Vitro `engine` report
  - `audit`  : audit a dashboard YAML/JSON against the panel's exact `git_commit` (fetching & caching that commit's auditor)
  - `screen` : capture a live JPEG screenshot from the panel over LAN HTTP (`POST /manage/api/screen`)
  - `reload` : reload the panel's dashboard immediately (`POST /manage/api/action`)
  - `enroll` : request owner-approved per-panel `gwc_...` client credentials (`/manage/api/clients/enroll`)

Read-only unless `reload` or `enroll` is invoked. Never prints tokens or writes secrets to stdout.
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

COMMIT_RE = re.compile(r"^[0-9a-f]{7,40}$")
AUDITOR_CACHE = os.path.join(os.path.expanduser("~"), ".cache", "glassworks-vitro-auditors")
BUNDLED_AUDITOR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "audit_vitro_dashboard.py")
RAW_BASE = "https://raw.githubusercontent.com/GlassworksHQ/glassworks"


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


def normalize_panel_url(raw):
    u = raw.strip().rstrip("/")
    if not u.startswith(("http://", "https://")):
        u = "http://" + u
    p = urllib.parse.urlsplit(u)
    if p.scheme not in ("http", "https") or not p.hostname:
        raise SystemExit(f"invalid --panel URL: {raw!r}")
    port = p.port or (8099 if p.scheme == "http" else 443)
    return f"{p.scheme}://{p.hostname}:{port}"


def read_token(args):
    if getattr(args, "token_file", None):
        with open(args.token_file, encoding="utf-8") as f:
            tok = f.read().strip()
        if not tok:
            raise SystemExit(f"--token-file is empty: {args.token_file}")
        return tok
    if getattr(args, "token_env", None):
        tok = os.environ.get(args.token_env, "").strip()
        if not tok:
            raise SystemExit(f"environment variable {args.token_env} is unset or empty")
        return tok
    tok = os.environ.get("GLASSWORKS_MANAGE_TOKEN", "").strip()
    return tok or None


def api_request(base, method, path, token=None, body=None, timeout=15):
    url = base + path
    headers = {"Accept": "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    data = None
    if body is not None:
        data = json.dumps(body).encode("utf-8")
        headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, headers=headers, method=method)
    try:
        with _OPENER.open(req, timeout=timeout) as resp:
            raw = resp.read()
            ctype = resp.headers.get("Content-Type", "")
            return resp.status, ctype, raw, dict(resp.headers)
    except urllib.error.HTTPError as e:
        raw = e.read()
        return e.code, e.headers.get("Content-Type", ""), raw, dict(e.headers)


def api_json(base, method, path, token=None, body=None, timeout=15, allow_404=False):
    status, _, raw, _ = api_request(base, method, path, token=token, body=body, timeout=timeout)
    if status == 404 and allow_404:
        return None
    try:
        payload = json.loads(raw.decode("utf-8")) if raw else {}
    except ValueError:
        payload = {"raw": raw.decode("utf-8", "replace")[:300]}
    if status >= 400:
        msg = payload.get("problem") or payload.get("code") or f"HTTP {status}"
        raise SystemExit(f"{method} {path} failed ({status}): {msg}")
    return payload


def fetch_panel_snapshot(base, token):
    hello = api_json(base, "GET", "/manage/api/hello", token=None, allow_404=True) or {}
    caps = api_json(base, "GET", "/manage/api/capabilities", token=token, allow_404=True)
    diag = api_json(base, "GET", "/manage/api/diagnostics?log_limit=0", token=token, allow_404=True)
    health = api_json(base, "GET", "/manage/api/health", token=token, allow_404=True)
    if caps is None and diag is None and health is None:
        raise SystemExit("Panel did not answer /manage/api/capabilities, /diagnostics, or /health")

    panel = dict((caps or {}).get("panel") or (diag or {}).get("panel") or {})
    if health:
        panel.setdefault("frame", health.get("frame"))
        panel.setdefault("version", health.get("version"))
        if health.get("git_commit") and not panel.get("git_commit"):
            panel["git_commit"] = health["git_commit"]
        if health.get("display") and not panel.get("display"):
            panel["display"] = health["display"]
    if hello.get("model") and not panel.get("model"):
        panel["model"] = hello["model"]

    engine = (diag or {}).get("engine")
    return {
        "panel": panel,
        "engine": engine,
        "features": (caps or {}).get("features"),
        "health": health,
    }


def engine_is_all_native(engine):
    """True when PR #4892's `engine` report confirms Vitro is active with zero islands and zero frontend fallbacks."""
    if not isinstance(engine, dict):
        return False
    if not engine.get("vitro_active") or engine.get("sentinel_disabled"):
        return False
    shown = engine.get("shown")
    views = engine.get("views") or []
    if not shown and not views:
        return False
    if shown and (shown.get("mode") != "native" or shown.get("island_count", 0) > 0):
        return False
    for v in views:
        if v.get("mode") != "native" or v.get("island_count", 0) > 0:
            return False
    return True


def cmd_info(args):
    base = normalize_panel_url(args.panel)
    token = read_token(args)
    snap = fetch_panel_snapshot(base, token)
    if args.json:
        print(json.dumps(snap, indent=2))
    else:
        p = snap["panel"]
        print(f"Panel:   {p.get('name') or 'Glassworks'} ({p.get('frame') or p.get('model') or 'unknown'})")
        print(f"Version: {p.get('version') or 'unknown'}")
        commit = p.get("git_commit")
        print(f"Commit:  {commit or '(not reported by this build)'}")
        disp = p.get("display")
        if disp:
            print(f"Display: {disp.get('width')}x{disp.get('height')} (density {disp.get('density')}, {disp.get('dpi')} dpi)")
        else:
            aspect = (snap.get("health") or {}).get("aspect")
            print(f"Display: (aspect {aspect})" if aspect else "Display: (not reported)")
        eng = snap.get("engine")
        if eng:
            print(
                f"Engine:  {eng.get('name')} (vitro_enabled={eng.get('vitro_enabled')}, "
                f"vitro_active={eng.get('vitro_active')}, sentinel_disabled={eng.get('sentinel_disabled')})"
            )
            shown = eng.get("shown")
            if shown:
                print(f"Shown:   {shown.get('name')} -> {shown.get('mode')} (islands={shown.get('island_count', 0)})")
            for v in eng.get("views") or []:
                extra = ""
                if v.get("fallback_reason"):
                    extra = f" — fallback: {v['fallback_reason']}"
                elif v.get("islands"):
                    extra = " — " + "; ".join(f"{c.get('where')}: {c.get('why')}" for c in v["islands"][:3])
                print(f"  view {v.get('name')}: {v.get('mode')} (islands={v.get('island_count', 0)}){extra}")
            if eng.get("unread_icon_sets"):
                print(f"Unread icon sets: {', '.join(eng['unread_icon_sets'])}")
        else:
            print("Engine:  (structured engine diagnostics not reported by this panel build)")
    if args.require_native and not engine_is_all_native(snap.get("engine")):
        raise SystemExit(2)


def fetch_auditor_for_commit(commit, cache_dir=AUDITOR_CACHE, raw_base=RAW_BASE):
    """Download & cache `.agents/skills/vitro-native-dashboard/scripts/audit_vitro_dashboard.py` for an exact commit."""
    commit = commit.strip().lower()
    if not COMMIT_RE.match(commit):
        raise ValueError(f"invalid git commit SHA: {commit!r}")
    dest = os.path.join(cache_dir, commit, "audit_vitro_dashboard.py")
    if os.path.isfile(dest):
        return dest
    url = f"{raw_base}/{commit}/.agents/skills/vitro-native-dashboard/scripts/audit_vitro_dashboard.py"
    req = urllib.request.Request(url, headers={"User-Agent": "glassworks-panel-manage"})
    with _OPENER.open(req, timeout=20) as resp:
        data = resp.read()
    if b"def " not in data or len(data) < 1000:
        raise ValueError("downloaded auditor script looks incomplete")
    os.makedirs(os.path.dirname(dest), exist_ok=True)
    tmp = dest + ".part"
    with open(tmp, "wb") as f:
        f.write(data)
    os.replace(tmp, dest)
    return dest


def cmd_audit(args):
    commit = args.commit
    if not commit and args.panel:
        base = normalize_panel_url(args.panel)
        token = read_token(args)
        snap = fetch_panel_snapshot(base, token)
        commit = (snap["panel"].get("git_commit") or "").strip().lower() or None

    auditor = BUNDLED_AUDITOR
    if commit:
        try:
            auditor = fetch_auditor_for_commit(commit)
            print(f"Using Vitro auditor for panel commit {commit[:12]} ({auditor})", file=sys.stderr)
        except Exception as err:
            print(
                f"Warning: could not fetch auditor for commit {commit[:12]} ({err}); falling back to bundled auditor",
                file=sys.stderr,
            )
    else:
        print("Using bundled Vitro auditor (no panel git_commit provided)", file=sys.stderr)

    proc = subprocess.run([sys.executable, auditor, args.dashboard])
    raise SystemExit(proc.returncode)


def cmd_screen(args):
    base = normalize_panel_url(args.panel)
    token = read_token(args)
    status, ctype, raw, headers = api_request(
        base, "POST", "/manage/api/screen", token=token, body={"size": args.size}, timeout=20,
    )
    if status != 200 or "image/" not in ctype.lower():
        try:
            detail = json.loads(raw.decode("utf-8"))
        except ValueError:
            detail = raw.decode("utf-8", "replace")[:200]
        raise SystemExit(f"POST /manage/api/screen failed ({status}): {detail}")
    out_dir = os.path.dirname(os.path.abspath(args.out))
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)
    with open(args.out, "wb") as f:
        f.write(raw)
    asleep = headers.get("X-Glassworks-Asleep") or headers.get("x-glassworks-asleep") or "0"
    print(f"Saved {len(raw)} bytes to {args.out} (asleep={asleep})")


def cmd_reload(args):
    base = normalize_panel_url(args.panel)
    token = read_token(args)
    res = api_json(base, "POST", "/manage/api/action", token=token, body={"action": "reload"})
    print(json.dumps(res))


def cmd_enroll(args):
    base = normalize_panel_url(args.panel)
    scopes = [s.strip() for s in args.scopes.split(",") if s.strip()]
    start = api_json(
        base, "POST", "/manage/api/clients/enroll",
        body={"name": args.name, "scopes": scopes, "expires_in": args.expires_in, "service": "manage-api"},
    )
    req_id = start["request_id"]
    poll_token = start["poll_token"]
    code = start.get("verification_code")
    approval_url = base + (start.get("approval_url") or "/security")
    print(f"Approve enrollment in Manage -> Security ({approval_url})")
    print(f"Verification code: {code}  (scopes: {', '.join(scopes)})", flush=True)
    deadline = time.time() + args.timeout
    while time.time() < deadline:
        status, _, raw, _ = api_request(
            base, "POST", "/manage/api/clients/enroll/poll",
            body={"request_id": req_id, "poll_token": poll_token},
        )
        payload = json.loads(raw.decode("utf-8")) if raw else {}
        if status == 200 and payload.get("token"):
            out = os.path.abspath(args.token_out)
            os.makedirs(os.path.dirname(out), exist_ok=True)
            fd = os.open(out, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as f:
                f.write(payload["token"] + "\n")
            print(f"Enrolled! Saved scoped token (mode 0600) to {out}")
            return
        if status == 202:
            time.sleep(2.0)
            continue
        raise SystemExit(f"Enrollment failed ({status}): {payload.get('problem') or payload.get('code')}")
    raise SystemExit("Timed out waiting for owner approval in Manage -> Security")


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)

    def add_auth(p, panel_required=True):
        p.add_argument("--panel", required=panel_required, help="Panel Manage address (e.g. http://192.0.2.40:8099)")
        p.add_argument("--token-file", help="Path to file containing gwc_... or HA admin Bearer token")
        p.add_argument("--token-env", help="Environment variable holding the Bearer token (default: GLASSWORKS_MANAGE_TOKEN)")

    p_info = sub.add_parser("info", help="Read panel version, git_commit, display pixels, and Vitro engine verdicts")
    add_auth(p_info)
    p_info.add_argument("--json", action="store_true", help="Print raw JSON snapshot")
    p_info.add_argument("--require-native", action="store_true", help="Exit 2 unless every Vitro view is native with 0 islands")
    p_info.set_defaults(func=cmd_info)

    p_audit = sub.add_parser("audit", help="Audit a dashboard against the panel's exact git_commit")
    add_auth(p_audit, panel_required=False)
    p_audit.add_argument("--commit", help="Explicit Git commit SHA (skips querying --panel)")
    p_audit.add_argument("dashboard", help="Path to dashboard YAML or JSON file")
    p_audit.set_defaults(func=cmd_audit)

    p_screen = sub.add_parser("screen", help="Capture live JPEG screenshot from the panel over LAN HTTP")
    add_auth(p_screen)
    p_screen.add_argument("--out", required=True, help="Output JPEG file path")
    p_screen.add_argument("--size", choices=("small", "full"), default="full")
    p_screen.set_defaults(func=cmd_screen)

    p_reload = sub.add_parser("reload", help="Reload the dashboard on the panel")
    add_auth(p_reload)
    p_reload.set_defaults(func=cmd_reload)

    p_enroll = sub.add_parser("enroll", help="Enroll a scoped per-panel gwc_... client via Manage -> Security")
    p_enroll.add_argument("--panel", required=True, help="Panel Manage address (e.g. http://192.0.2.40:8099)")
    p_enroll.add_argument("--name", default="Vitro Dashboard Tool")
    p_enroll.add_argument("--scopes", default="diagnostics,screen,actions")
    p_enroll.add_argument("--expires-in", type=int, default=604800)
    p_enroll.add_argument("--timeout", type=int, default=300)
    p_enroll.add_argument("--token-out", required=True, help="Where to write the approved token (mode 0600)")
    p_enroll.set_defaults(func=cmd_enroll)

    args = ap.parse_args(argv)
    args.func(args)


if __name__ == "__main__":
    main()
