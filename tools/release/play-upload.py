#!/usr/bin/env python3
"""Uploads a signed app bundle to a Google Play track through the Play Developer API (#1499, docs/releasing.md).

  tools/release/play-upload.py --bundle glassworks-play-1.1.8.aab --version 1.1.8 --version-code 10108 \\
      --track alpha --section section.md --link https://github.com/.../generic-android-v1.1.8 [--validate-only]

The service account's JSON key comes from $PLAY_SERVICE_ACCOUNT_JSON, never from an argument. One edit:
  1. the bundle, unless Play already has its versionCode (Play takes each versionCode once, across every track, so a
     second run of one version only moves it to the track). An upload whose versionCode isn't --version-code fails.
  2. the track's release: that versionCode, named "<versionCode> (<version>)" as the Play Console names one, rolled out to everyone on the track (`completed`),
     with en-US notes made from the changelog --section (changelog-section.sh's output): its one-line summary,
     and --link to the full notes, within Play's 500 characters.
  3. commit, or with --validate-only Play's own check of the edit, then the edit is dropped and nothing changes.

Python's standard library and the openssl command only (RS256 for the service account's token), so the job that holds
the key runs no third-party code. $PLAY_API_ROOT and $PLAY_TOKEN_URI point it at a stand-in for the tests.
"""
import argparse
import base64
import json
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.parse
import urllib.request

PACKAGE = "dev.glassworks.play"
SCOPE = "https://www.googleapis.com/auth/androidpublisher"
NOTES_LIMIT = 500
API_ROOT = os.environ.get("PLAY_API_ROOT", "https://androidpublisher.googleapis.com").rstrip("/")


class PlayError(Exception):
    pass


def plain(md: str) -> str:
    """Markdown inline text as plain text: links keep their words, emphasis and code marks go."""
    md = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", md)
    md = re.sub(r"(\*\*|__|\*|`)", "", md)
    return " ".join(md.split())


def play_notes(section: str, link: str) -> str:
    """Play's release notes from a changelog section: the summary line the section starts with (or, without one, the
    bold leads of its bullets), cut to fit, then the link to the full notes."""
    paras = [p.strip() for p in re.split(r"\n\s*\n", section.strip()) if p.strip()]
    lead = next((plain(p) for p in paras[:1] if not p.startswith(("#", "- ", "* "))), "")
    if not lead:
        leads = re.findall(r"^\s*[-*] \*\*(.+?)\*\*", section, flags=re.M)
        lead = " ".join(plain(x).rstrip(",:;") + ("" if plain(x).rstrip(",:;").endswith((".", "!", "?")) else ".")
                        for x in leads)
    tail = f"\n\nFull notes: {link}" if link else ""
    room = NOTES_LIMIT - len(tail)
    if len(lead) > room:
        lead = lead[:room - 1].rsplit(" ", 1)[0].rstrip(",;:") + "…"
    return (lead + tail).strip()


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def access_token(key: dict) -> str:
    """The service account's OAuth token: a JWT it signs, exchanged at its token URI."""
    for field in ("client_email", "private_key", "token_uri"):
        if not key.get(field):
            raise PlayError(f"the service account key has no {field}")
    token_uri = os.environ.get("PLAY_TOKEN_URI", key["token_uri"])
    now = int(time.time())
    header = b64url(json.dumps({"alg": "RS256", "typ": "JWT"}).encode())
    claims = b64url(json.dumps({
        "iss": key["client_email"], "scope": SCOPE, "aud": key["token_uri"], "iat": now, "exp": now + 3600,
    }).encode())
    signing_input = f"{header}.{claims}".encode()
    with tempfile.TemporaryDirectory() as tmp:
        pem = pathlib.Path(tmp, "key.pem")
        fd = os.open(pem, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "w") as f:
            f.write(key["private_key"])
        signed = subprocess.run(["openssl", "dgst", "-sha256", "-sign", str(pem)], input=signing_input,
                                capture_output=True)
    if signed.returncode != 0:
        raise PlayError("openssl couldn't sign the token request with the service account's key")
    assertion = f"{header}.{claims}.{b64url(signed.stdout)}"
    body = urllib.parse.urlencode({
        "grant_type": "urn:ietf:params:oauth:grant-type:jwt-bearer", "assertion": assertion,
    }).encode()
    reply = request("POST", token_uri, body=body, content_type="application/x-www-form-urlencoded")
    if not reply.get("access_token"):
        raise PlayError("the token endpoint returned no access_token")
    return reply["access_token"]


def request(method, url, body=None, token=None, content_type="application/json", headers=None, raw=False,
            timeout=120):
    req = urllib.request.Request(url, data=body, method=method)
    if body is not None:
        req.add_header("Content-Type", content_type)
    if token:
        req.add_header("Authorization", f"Bearer {token}")
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            if raw:
                return resp
            data = resp.read()
            return json.loads(data) if data else {}
    except urllib.error.HTTPError as e:
        detail = e.read().decode(errors="replace")[:2000]
        # The path only: a query could carry an upload id.
        raise PlayError(f"{method} {urllib.parse.urlsplit(url).path}: HTTP {e.code}: {detail}") from None


class Edit:
    def __init__(self, token):
        self.token = token
        self.base = f"{API_ROOT}/androidpublisher/v3/applications/{PACKAGE}/edits"
        self.id = None

    def call(self, method, path="", payload=None):
        body = json.dumps(payload).encode() if payload is not None else None
        return request(method, f"{self.base}{path}", body=body, token=self.token)

    def open(self):
        self.id = self.call("POST", "", {})["id"]

    def bundles(self):
        return self.call("GET", f"/{self.id}/bundles").get("bundles", [])

    def upload(self, aab: pathlib.Path):
        # Resumable: open a session, then send the whole file to it in one request.
        size = aab.stat().st_size
        url = f"{API_ROOT}/upload/androidpublisher/v3/applications/{PACKAGE}/edits/{self.id}/bundles?uploadType=resumable"
        resp = request("POST", url, body=b"", token=self.token, raw=True, headers={
            "X-Upload-Content-Type": "application/octet-stream", "X-Upload-Content-Length": str(size)})
        session = resp.headers.get("Location")
        if not session:
            raise PlayError("Play opened no upload session (no Location header)")
        with aab.open("rb") as f:
            return request("PUT", session, body=f.read(), token=self.token,
                           content_type="application/octet-stream", timeout=1800)

    def set_track(self, track, release):
        return self.call("PUT", f"/{self.id}/tracks/{track}", {"track": track, "releases": [release]})

    def validate(self):
        return self.call("POST", f"/{self.id}:validate")

    def commit(self):
        return self.call("POST", f"/{self.id}:commit")

    def drop(self):
        if self.id:
            try:
                self.call("DELETE", f"/{self.id}")
            except PlayError as e:
                print(f"warning: couldn't drop edit {self.id}: {e}", file=sys.stderr)


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--bundle", required=True, type=pathlib.Path)
    ap.add_argument("--version", required=True, help="the release's name on the track, e.g. 1.1.8")
    ap.add_argument("--version-code", required=True, type=int)
    ap.add_argument("--track", required=True, help="a Play track, e.g. alpha (closed testing)")
    ap.add_argument("--section", type=pathlib.Path, help="the version's changelog section (changelog-section.sh)")
    ap.add_argument("--link", default="", help="where the full notes are, added at the end of Play's notes")
    ap.add_argument("--validate-only", action="store_true", help="Play checks the edit; nothing is committed")
    args = ap.parse_args(argv)

    raw = os.environ.get("PLAY_SERVICE_ACCOUNT_JSON", "")
    if not raw.strip():
        raise PlayError("PLAY_SERVICE_ACCOUNT_JSON is not set (docs/releasing.md, Google Play)")
    try:
        key = json.loads(raw)
    except json.JSONDecodeError:
        raise PlayError("PLAY_SERVICE_ACCOUNT_JSON is not a service account's JSON key") from None
    if not args.bundle.is_file():
        raise PlayError(f"{args.bundle}: no such bundle")
    notes = play_notes(args.section.read_text(), args.link) if args.section else ""
    print(f"Release notes ({len(notes)} characters):\n{notes}\n")

    edit = Edit(access_token(key))
    edit.open()
    committed = False
    try:
        have = {int(b["versionCode"]) for b in edit.bundles()}
        if args.version_code in have:
            print(f"Play already has versionCode {args.version_code}: not uploaded again")
        else:
            got = edit.upload(args.bundle)
            if int(got.get("versionCode", -1)) != args.version_code:
                raise PlayError(f"Play read versionCode {got.get('versionCode')} from the bundle, "
                                f"not {args.version_code}")
            print(f"Uploaded versionCode {args.version_code} (sha256 {got.get('sha256', '?')})")
        release = {"name": f"{args.version_code} ({args.version})", "versionCodes": [str(args.version_code)], "status": "completed"}
        if notes:
            release["releaseNotes"] = [{"language": "en-US", "text": notes}]
        edit.set_track(args.track, release)
        if args.validate_only:
            edit.validate()
            print(f"Validated {args.version} ({args.version_code}) on {args.track}; nothing committed")
        else:
            edit.commit()
            committed = True
            print(f"Committed {args.version} ({args.version_code}) to {args.track}")
    finally:
        if not committed:
            edit.drop()


if __name__ == "__main__":
    try:
        main()
    except PlayError as e:
        print(f"::error::{e}", file=sys.stderr)
        sys.exit(1)
