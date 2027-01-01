"""The camera end-to-end test's home for Clarity's fake Home Assistant (MIT): Clarity's home, cameras and all,
with one dashboard view per camera transport, each a single live picture-entity card, so the video is the only
thing on screen that moves.

It is a home module for tools/perf/fakeha.py (`serve(home=home)`, like tools/vitro-parity/fakehome.py); serve.py
starts it. The cameras are Clarity's own (tools/perf/dashboards.py), so the WebRTC peer serves them:

  /clarity-ref/webrtc   camera.clarity_cam_1, offering HLS and WebRTC: HA's frontend plays WebRTC. It sends its sound to
                        whoever asks for it (#3970)
  /clarity-ref/hls      camera.clarity_hls_1, offering HLS only
  /clarity-ref/mjpeg    camera.vitro_e2e_mjpeg, without HA's STREAM feature: the MJPEG proxy stream
  /clarity-ref/doorbell camera.vitro_e2e_doorbell, offering WebRTC only, as a Nest doorbell does: it refuses an offer
                        without audio, video and a data channel in that order, and it sends a sound (#3910)
                        HA says it can't talk, and its device has a doorbell event: it must get the normal player, and
                        clarity_cam_1, a plain camera, the passive one
  /clarity-ref/none     no camera (a view to switch to)

All three are the same 640x360 stream (camera.py's 360p profile: a moving test pattern with a burnt-in counter).

  GET /vitro-camera-e2e/remove?view=<path>   that view's card is gone from the config from now on
  GET /vitro-camera-e2e/restore              every card is back
  GET /vitro-camera-e2e/drop?seconds=<n>     HA restarts: every websocket closes, and with it its WebRTC sessions (as
                                             HA's go2rtc sessions end with their subscription), and new websockets are
                                             refused for n seconds. HTTP (stills, the MJPEG stream) stays up.

Neither remove nor restore tells the frontend: the test then asks fakeha for HA's `lovelace_updated`
(/clarity/lovelace_updated).
Made-up names and loopback only; nothing here reads or reaches a real Home Assistant.
"""
import json
import os
import socket
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "..", "perf"))
import dashboards as _clarity  # noqa: E402

DASHBOARD = _clarity.DASHBOARD
MJPEG_CAMERA = "camera.vitro_e2e_mjpeg"
DOORBELL = "camera.vitro_e2e_doorbell"
# The cameras that are like a Nest, and the data channel HA names for each (webrtc.py check_nest_offer).
WEBRTC_DOORBELLS = {DOORBELL: "dataSendChannel"}
WEBRTC_WITH_SOUND = {"camera.clarity_cam_1"}
# HA's registries. Both cameras answer `two_way_audio: false`, as a doorbell does whose integration doesn't declare it:
# only the doorbell event on its device tells them apart, so only the other one may get the delayed player.
RING = "event.vitro_e2e_doorbell"
ENTITIES = [
    {"ei": "camera.clarity_cam_1", "pl": "generic", "di": "e2e-garden"},
    {"ei": DOORBELL, "pl": "nest", "di": "e2e-doorbell"},
    {"ei": RING, "pl": "nest", "di": "e2e-doorbell", "tk": "chime"},
]
DEVICES = [{"id": "e2e-garden", "name": "Garden"}, {"id": "e2e-doorbell", "name": "Front"}]
HANDLERS = {
    "config/entity_registry/list_for_display": lambda c, m: c.result(
        m["id"], {"entity_categories": {"0": "config", "1": "diagnostic"}, "entities": ENTITIES}),
    "config/device_registry/list": lambda c, m: c.result(m["id"], DEVICES),
}
WEBRTC_CAMERAS = True       # fakeha.serve: this home's cameras are Clarity's, so its WebRTC peer serves them

# Per view: its camera (None: the view has none) and what HA's frontend plays it with.
VIEWS = {
    "webrtc": ("camera.clarity_cam_1", "web_rtc"),
    "hls": ("camera.clarity_hls_1", "hls"),
    "mjpeg": (MJPEG_CAMERA, "mjpeg"),
    "doorbell": (DOORBELL, "web_rtc"),
    "none": (None, None),
}

CAMERA_PROFILES = dict(_clarity.CAMERA_PROFILES, **{MJPEG_CAMERA: "360p", DOORBELL: "360p"})
# camera/capabilities for the stream cameras; the MJPEG one has no STREAM feature, so the frontend never asks.
CAMERA_STREAM_TYPES = dict(_clarity.CAMERA_STREAM_TYPES, **{MJPEG_CAMERA: [], DOORBELL: ["web_rtc"]})

REMOVED = set()

# Until when (time.monotonic()) websockets are refused: /vitro-camera-e2e/drop.
DOWN_UNTIL = 0.0


def __getattr__(name):
    """What this home doesn't set is Clarity's."""
    return getattr(_clarity, name)


def states():
    out = _clarity.states()
    token = "e2e-" + MJPEG_CAMERA.split(".")[1]
    base = out["camera.clarity_hls_1"]
    out[MJPEG_CAMERA] = dict(base, entity_id=MJPEG_CAMERA, state="idle", attributes={
        "friendly_name": "Camera MJPEG", "access_token": token,
        "entity_picture": f"/api/camera_proxy/{MJPEG_CAMERA}?token={token}", "supported_features": 0})
    token = "e2e-" + DOORBELL.split(".")[1]
    out[DOORBELL] = dict(base, entity_id=DOORBELL, state="idle", attributes={
        "friendly_name": "Doorbell", "access_token": token,
        "entity_picture": f"/api/camera_proxy/{DOORBELL}?token={token}", "supported_features": 2})
    out[RING] = dict(base, entity_id=RING, state="unknown", attributes={
        "friendly_name": "Front Doorbell", "device_class": "doorbell", "event_types": ["ring"]})
    return out


def card(view):
    cam = VIEWS[view][0]
    if cam is None:
        return {"type": "markdown", "content": "No camera on this view."}
    return {"type": "picture-entity", "entity": cam, "camera_view": "live", "show_name": False, "show_state": False}


def lovelace(url_path):
    if url_path != DASHBOARD:
        return _clarity.lovelace(url_path)
    return {"views": [{"title": f"Camera {v}", "path": v, "type": "panel",
                       "cards": [] if v in REMOVED else [card(v)]} for v in VIEWS]}


def ws_refused():
    """fakeha asks before it accepts a websocket: refused while HA is down (drop)."""
    return time.monotonic() < DOWN_UNTIL


def drop(seconds):
    """HA goes down for `seconds`: new websockets are refused, and every open one is cut. A connection's end closes its
    WebRTC sessions (fakeha's Conn.run), so the cameras' peers go too."""
    global DOWN_UNTIL
    DOWN_UNTIL = time.monotonic() + seconds
    fake = sys.modules.get("fakeha")
    hub = getattr(getattr(fake, "Handler", None), "hub", None)
    cut = 0
    for conn in list(hub.conns) if hub else []:
        try:
            conn.sock.shutdown(socket.SHUT_RDWR)
            cut += 1
        except OSError:
            pass
    return cut


def http_get(path, query):
    if path == "/vitro-camera-e2e/remove":
        view = (query.get("view") or [""])[0]
        if view not in VIEWS:
            return 400, b"unknown view", "text/plain"
        REMOVED.add(view)
        return 200, json.dumps(sorted(REMOVED)).encode(), "application/json"
    if path == "/vitro-camera-e2e/restore":
        REMOVED.clear()
        return 200, b"[]", "application/json"
    if path == "/vitro-camera-e2e/drop":
        try:
            seconds = float((query.get("seconds") or ["20"])[0])
        except ValueError:
            return 400, b"seconds must be a number", "text/plain"
        if not 0 <= seconds <= 120:
            return 400, b"seconds must be 0 to 120", "text/plain"
        return 200, json.dumps({"cut": drop(seconds), "seconds": seconds}).encode(), "application/json"
    return None
