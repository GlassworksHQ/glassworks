#!/usr/bin/env python3
"""Zero-ADB Glassworks panel client over the local Manage HTTP API (MIT).

Replaces `adb` for Vitro dashboard design and verification:
  - `info`   : read panel model, version, exact `git_commit`, `display` pixels/density, and live Vitro `engine` report
  - `audit`  : audit a dashboard YAML/JSON against the panel's exact `git_commit` (fetches ONLY static JSON compat data
               files and executes the local trusted `audit_vitro_dashboard.py` — never runs downloaded code)
  - `screen` : capture a live JPEG screenshot from the panel over LAN HTTP (`POST /manage/api/screen`)
  - `reload` : reload the panel's dashboard immediately (`POST /manage/api/action`)
  - `enroll` : request owner-approved per-panel `gwc_...` client credentials (`/manage/api/clients/enroll`)

Read-only unless `reload` or `enroll` is invoked. Refuses HTTP redirects so Bearer tokens can never leak cross-origin.
"""
import argparse
import json
import os
import re
import runpy
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
COMMIT_RE = re.compile(r"^[0-9a-f]{7,40}$")
COMPAT_CACHE = os.path.join(os.path.expanduser("~"), ".cache", "glassworks-vitro-compat")
BUNDLED_AUDITOR = os.path.join(HERE, "audit_vitro_dashboard.py")
RAW_BASE = "https://raw.githubusercontent.com/GlassworksHQ/glassworks"

# The three static JSON data manifests that `audit_vitro_dashboard.py` loads. Never download executable code.
COMPAT_FILES = (
    ("native-options.json", "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/native-options.json"),
    ("ha-reads.json", "engines/engine-vitro/src/main/resources/dev/glassworks/engine/vitro/compat/ha-reads.json"),
    ("vitro-compat.json", "site/public/vitro-compat.json"),
)


class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Refuse all 3xx redirects so Authorization headers are never forwarded to another origin or downgraded."""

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


def normalize_panel_url(raw):
    u = raw.strip().rstrip("/")
    if not u.startswith(("http://", "https://")):
        u = "http://" + u
    p = urllib.parse.urlsplit(u)
    try:
        port = p.port or (8099 if p.scheme == "http" else 443)
    except ValueError as err:
        raise SystemExit(f"invalid port in --panel URL: {raw!r} ({err})") from err
    if p.scheme not in ("http", "https") or not p.hostname:
        raise SystemExit(f"invalid --panel URL: {raw!r}")
    host = f"[{p.hostname}]" if ":" in p.hostname else p.hostname
    return f"{p.scheme}://{host}:{port}"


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
    """Fail-closed check against PR #4892's `engine` report: active Vitro, complete views list, zero islands/fallbacks."""
    if not isinstance(engine, dict):
        return False
    if not engine.get("vitro_active") or engine.get("sentinel_disabled"):
        return False
    if engine.get("views_truncated"):
        return False
    views = engine.get("views")
    if not isinstance(views, list) or not views:
        return False
    shown = engine.get("shown")
    if isinstance(shown, dict):
        if shown.get("mode") != "native" or shown.get("island_count", 0) > 0 or shown.get("islands_truncated"):
            return False
    for v in views:
        if not isinstance(v, dict) or v.get("mode") != "native" or v.get("island_count", 0) > 0 or v.get("islands_truncated"):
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
            if eng.get("views_truncated"):
                print("  (views list was truncated)")
            if eng.get("unread_icon_sets"):
                print(f"Unread icon sets: {', '.join(eng['unread_icon_sets'])}")
        else:
            print("Engine:  (structured engine diagnostics not reported by this panel build)")
    if args.require_native and not engine_is_all_native(snap.get("engine")):
        raise SystemExit(2)


def _atomic_write_bytes(dest, data, mode=0o644):
    parent = os.path.dirname(os.path.abspath(dest))
    os.makedirs(parent, exist_ok=True)
    fd, tmp = tempfile.mkstemp(dir=parent, prefix=".tmp-", suffix=".part")
    try:
        os.fchmod(fd, mode)
        with os.fdopen(fd, "wb") as f:
            f.write(data)
        os.replace(tmp, dest)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise


COMPAT_REQUIRED_KEYS = {
    "native-options.json": (
        "autoGridWidthCards", "bubbleMenus", "cards", "common", "defs",
        "filterSingleCards", "ignored", "rowConfirmation", "themedCards", "view", "viewLayout",
    ),
    "ha-reads.json": ("cards", "view"),
    "vitro-compat.json": ("cardProperties", "cardSideBorderProperties", "fontSizeTypes", "cardFontProperties"),
}


def _validate_compat_json(local_name, raw):
    parsed = json.loads(raw.decode("utf-8"))
    if not isinstance(parsed, dict) or not parsed:
        raise ValueError(f"{local_name} is not a non-empty JSON object")
    required = COMPAT_REQUIRED_KEYS.get(local_name, ())
    missing = [k for k in required if k not in parsed]
    if missing:
        raise ValueError(f"{local_name} schema is incompatible with this auditor (missing keys: {', '.join(missing)})")
    return parsed


def _local_repo_compat_exists():
    repo_root = os.path.abspath(os.path.join(HERE, "..", "..", "..", ".."))
    return all(os.path.isfile(os.path.join(repo_root, repo_path)) for _, repo_path in COMPAT_FILES)


def fetch_compat_for_commit(commit, cache_dir=COMPAT_CACHE, raw_base=RAW_BASE):
    """Download & cache ONLY the 3 static JSON compat manifests for an exact commit (never executable code)."""
    commit = commit.strip().lower()
    if not COMMIT_RE.match(commit):
        raise ValueError(f"invalid git commit SHA: {commit!r}")
    if not raw_base.startswith(("https://", "http://127.0.0.1", "http://localhost")):
        raise ValueError(f"unsupported raw_base URL: {raw_base!r}")

    target_dir = os.path.join(cache_dir, commit)
    if all(os.path.isfile(os.path.join(target_dir, local_name)) for local_name, _ in COMPAT_FILES):
        try:
            for local_name, _ in COMPAT_FILES:
                with open(os.path.join(target_dir, local_name), "rb") as f:
                    _validate_compat_json(local_name, f.read())
            return target_dir
        except (ValueError, OSError):
            # Re-fetch if a cached manifest was corrupted or written by an older schema.
            pass

    fetched = {}
    for local_name, repo_path in COMPAT_FILES:
        url = f"{raw_base.rstrip('/')}/{commit}/{repo_path}"
        req = urllib.request.Request(url, headers={"User-Agent": "glassworks-panel-manage"})
        with _OPENER.open(req, timeout=20) as resp:
            raw = resp.read(8 * 1024 * 1024)
        _validate_compat_json(local_name, raw)
        fetched[local_name] = raw

    os.makedirs(target_dir, exist_ok=True)
    for local_name, raw in fetched.items():
        _atomic_write_bytes(os.path.join(target_dir, local_name), raw, mode=0o644)
    return target_dir


def run_local_auditor(dashboard_path, compat_dir=None):
    """Run the local trusted `audit_vitro_dashboard.py` in-process (zero remote code execution, zero subprocess)."""
    old_argv = list(sys.argv)
    old_env = os.environ.get("GLASSWORKS_VITRO_COMPAT_DIR")
    try:
        sys.argv = [BUNDLED_AUDITOR, dashboard_path]
        if compat_dir is not None:
            os.environ["GLASSWORKS_VITRO_COMPAT_DIR"] = compat_dir
        elif "GLASSWORKS_VITRO_COMPAT_DIR" in os.environ:
            del os.environ["GLASSWORKS_VITRO_COMPAT_DIR"]
        try:
            runpy.run_path(BUNDLED_AUDITOR, run_name="__main__")
            return 0
        except SystemExit as ex:
            return int(ex.code) if isinstance(ex.code, int) else (0 if ex.code is None else 1)
    finally:
        sys.argv = old_argv
        if old_env is None:
            os.environ.pop("GLASSWORKS_VITRO_COMPAT_DIR", None)
        else:
            os.environ["GLASSWORKS_VITRO_COMPAT_DIR"] = old_env


def cmd_audit(args):
    commit = args.commit
    if not commit and args.panel:
        base = normalize_panel_url(args.panel)
        token = read_token(args)
        snap = fetch_panel_snapshot(base, token)
        commit = (snap["panel"].get("git_commit") or "").strip().lower() or None

    compat_dir = None
    if commit:
        try:
            compat_dir = fetch_compat_for_commit(commit)
            print(f"Auditing with Vitro compat JSON manifests from commit {commit[:12]} ({compat_dir})", file=sys.stderr)
        except Exception as err:
            print(
                f"Warning: could not fetch compat JSON for commit {commit[:12]} ({err}); falling back to local repo manifests",
                file=sys.stderr,
            )
    else:
        print("Auditing with local Vitro compat manifests (no panel git_commit provided)", file=sys.stderr)

    if compat_dir is None and not _local_repo_compat_exists():
        raise SystemExit(
            "Vitro compat JSON manifests were not found in a local checkout and could not be fetched for a commit. "
            "Pass --panel <url> or --commit <sha> (with network access to raw.githubusercontent.com) to audit outside a checkout."
        )

    rc = run_local_auditor(args.dashboard, compat_dir=compat_dir)
    raise SystemExit(rc)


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
    _atomic_write_bytes(args.out, raw, mode=0o600)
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
            _atomic_write_bytes(out, (payload["token"] + "\n").encode("utf-8"), mode=0o600)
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
