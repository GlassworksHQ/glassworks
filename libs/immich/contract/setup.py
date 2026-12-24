# SPDX-License-Identifier: MIT
"""Readies a fresh Immich for ImmichContractTest (pr.yml's immich-contract job), through its own API.

Waits for the server, signs up its admin, makes an API key with exactly the permissions ImmichClient documents,
uploads two generated JPEGs and a one-second video (video.mp4 beside this file: ffmpeg's test pattern), puts them in an
album, and waits until Immich has made each preview. Prints the
test's environment (IMMICH_API_KEY, IMMICH_ALBUM) as KEY=value lines for $GITHUB_ENV. Only for a throwaway server
in CI: the admin's password is fixed.

Usage: python3 libs/immich/contract/setup.py http://localhost:2283 >> "$GITHUB_ENV"
"""

import io
import json
import pathlib
import sys
import time
import urllib.error
import urllib.request
import uuid

from PIL import Image  # pip install pillow (the job pins it)

PERMISSIONS = ["album.read", "asset.read", "asset.view"]  # ImmichClient.PERMISSIONS
ADMIN = {"email": "admin@example.com", "password": "contract-test-only", "name": "Contract"}


def call(base, method, path, body=None, token=None, key=None, raw=None, content_type=None):
    """One API call: JSON in and out, or raw bytes in (multipart). Returns (status, parsed body or bytes)."""
    data = raw if raw is not None else (json.dumps(body).encode() if body is not None else None)
    req = urllib.request.Request(base + "/api" + path, data=data, method=method)
    if data is not None:
        req.add_header("content-type", content_type or "application/json")
    if token:
        req.add_header("authorization", "Bearer " + token)
    if key:
        req.add_header("x-api-key", key)
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            payload = r.read()
            status = r.status
    except urllib.error.HTTPError as e:
        payload, status = e.read(), e.code
    if payload[:1] in (b"{", b"["):
        return status, json.loads(payload)
    return status, payload


def wait(what, check, seconds):
    deadline = time.time() + seconds
    while time.time() < deadline:
        try:
            if check():
                return
        except (OSError, urllib.error.URLError):
            pass
        time.sleep(3)
    sys.exit(f"Immich: {what} didn't happen in {seconds} s")


def jpeg(color):
    out = io.BytesIO()
    Image.new("RGB", (1600, 1200), color).save(out, "JPEG", quality=85)
    return out.getvalue()


def multipart(fields, file_name, file_bytes, file_type):
    boundary = uuid.uuid4().hex
    parts = []
    for k, v in fields.items():
        parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode())
    parts.append(f'--{boundary}\r\nContent-Disposition: form-data; name="assetData"; filename="{file_name}"\r\n'
                 f"Content-Type: {file_type}\r\n\r\n".encode() + file_bytes + b"\r\n")
    parts.append(f"--{boundary}--\r\n".encode())
    return b"".join(parts), f"multipart/form-data; boundary={boundary}"


def main(base):
    base = base.rstrip("/")
    wait("the server answering", lambda: call(base, "GET", "/server/ping")[1] == {"res": "pong"}, 300)
    _, version = call(base, "GET", "/server/version")
    major = version["major"]

    status, _ = call(base, "POST", "/auth/admin-sign-up", ADMIN)
    assert status in (200, 201), f"sign-up: HTTP {status}"
    status, login = call(base, "POST", "/auth/login", {"email": ADMIN["email"], "password": ADMIN["password"]})
    assert status in (200, 201), f"login: HTTP {status}"
    token = login["accessToken"]

    status, made = call(base, "POST", "/api-keys", {"name": "contract", "permissions": PERMISSIONS}, token=token)
    assert status in (200, 201), f"api key: HTTP {status} {made}"
    key = made["secret"]

    ids = []
    video = pathlib.Path(__file__).with_name("video.mp4").read_bytes()
    files = [("jpg", "image/jpeg", jpeg("#1f6feb")), ("jpg", "image/jpeg", jpeg("#d29922")), ("mp4", "video/mp4", video)]
    for n, (ending, file_type, content) in enumerate(files):
        fields = {"fileCreatedAt": "2026-10-01T08:30:00.000Z", "fileModifiedAt": "2026-10-01T08:30:00.000Z", "metadata": "[]"}
        if major < 3:
            # 2.x requires these; 3.x dropped them and refuses unknown fields. 2.0.0 also fails on an empty metadata list
            # (a SQL syntax error), so it gets the one key it knows.
            fields["deviceAssetId"] = f"contract-{n}"
            fields["deviceId"] = "contract"
            fields["metadata"] = json.dumps([{"key": "mobile-app", "value": {"iCloudId": f"contract-{n}"}}])
        body, ctype = multipart(fields, f"contract-{n}.{ending}", content, file_type)
        status, asset = call(base, "POST", "/assets", token=token, raw=body, content_type=ctype)
        assert status in (200, 201), f"upload: HTTP {status} {asset}"
        ids.append(asset["id"])

    status, album = call(base, "POST", "/albums", {"albumName": "Contract", "assetIds": ids}, token=token)
    assert status in (200, 201), f"album: HTTP {status} {album}"

    # Previews are made by a background job after the upload.
    for asset_id in ids:
        wait(f"the preview of {asset_id}",
             lambda: call(base, "GET", f"/assets/{asset_id}/thumbnail?size=preview", key=key)[0] == 200, 180)

    print(f"IMMICH_API_KEY={key}")
    print(f"IMMICH_ALBUM={album['id']}")


if __name__ == "__main__":
    main(sys.argv[1])
