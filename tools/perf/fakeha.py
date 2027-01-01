#!/usr/bin/env python3
"""A fake Home Assistant for Clarity (MIT): serves HA's real frontend (hafrontend.py, the pinned
build) with HA's HTTP endpoints and websocket API, from fixed states and Lovelace configs
(dashboards.py), so a panel runs the real frontend without anyone's real HA.

It is deterministic: the same build, the same states and the same update stream every run. It
answers the commands the pinned frontend sends (recorded in test/fakeha-traffic.json), and logs any
other one so a newer frontend can't pass unnoticed.

Its cameras play over WebRTC (webrtc.py: an aiortc peer behind a TURN relay on --port + 1) when
aiortc is here (run.sh runs it from webrtcenv.py's venv), over HLS, and over MJPEG (HA's
camera_proxy_stream, which every camera has). /clarity/cameras reports what each transport is
serving right now, for the camera end-to-end test (tools/vitro-camera-e2e).

Only for the perf test: it listens on 127.0.0.1 (the panel reaches both ports through `adb reverse`),
and its sign-in accepts anyone, because there is nothing behind it. With --bind (run.sh --ha-transport lan, for a
device whose `adb reverse` doesn't work) it listens on that one address instead, this computer's LAN address, for
the run only: never on every address.

  tools/perf/fakeha.py --port 8089 [--log traffic.jsonl] [--turn-port 8090] [--bind 127.0.0.1]
"""
import argparse
import base64
import hashlib
import json
import mimetypes
import os
import queue
import re
import signal
import socket
import struct
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import camera  # noqa: E402
import dashboards as D  # noqa: E402
CLARITY = D
import haicons  # noqa: E402
import hafrontend  # noqa: E402
import webrtc  # noqa: E402

HA_VERSION = "2026.11.0"
WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
HERE = os.path.dirname(os.path.abspath(__file__))


# ---- websocket (RFC 6455): text frames, server side, no extensions

def ws_accept(key):
    return base64.b64encode(hashlib.sha1((key + WS_GUID).encode()).digest()).decode()


def ws_read(sock, deadline=None, limit=None):
    """One message from the client: (opcode, payload bytes). Joins fragments, unmasks. With `deadline` (monotonic),
    the whole message must come by then (TimeoutError), however slowly its bytes trickle in; with `limit`, a message
    longer than that many bytes is refused (ValueError) before it is read."""
    data, op0 = b"", None
    while True:
        h = _recv(sock, 2, deadline)
        fin, op, masked, n = h[0] & 0x80, h[0] & 0x0F, h[1] & 0x80, h[1] & 0x7F
        if n == 126:
            n = struct.unpack(">H", _recv(sock, 2, deadline))[0]
        elif n == 127:
            n = struct.unpack(">Q", _recv(sock, 8, deadline))[0]
        if limit is not None and len(data) + n > limit:
            raise ValueError("message too long")
        mask = _recv(sock, 4, deadline) if masked else b"\0\0\0\0"
        payload = bytes(b ^ mask[i % 4] for i, b in enumerate(_recv(sock, n, deadline)))
        if op in (8, 9, 10):              # control frames come whole, between fragments
            return op, payload
        op0 = op0 if op == 0 else op
        data += payload
        if fin:
            return op0, data


def _recv(sock, n, deadline=None):
    buf = b""
    while len(buf) < n:
        if deadline is not None:
            left = deadline - time.monotonic()
            if left <= 0:
                raise TimeoutError("too slow")
            sock.settimeout(left)
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise ConnectionError("closed")
        buf += chunk
    return buf


def ws_frame(payload, op=1):
    n = len(payload)
    head = bytes([0x80 | op])
    if n < 126:
        head += bytes([n])
    elif n < 1 << 16:
        head += bytes([126]) + struct.pack(">H", n)
    else:
        head += bytes([127]) + struct.pack(">Q", n)
    return head + payload


# ---- the log

# Lines waiting for the log writer, at most (LogWriter): about 100 s of a busy run's logging.
LOG_PENDING_MAX = 100_000


class LogWriter:
    """Writes the fake's log (--log, JSON lines) on a thread of its own. Whoever logs (the live stream, a
    websocket, the WebRTC peer) only queues the line, and never waits on the disk. Before, each caller wrote and
    flushed it under the hub's lock, which every state change takes: on METIS (2026-12-05) the host's disk stalled
    100-600 ms, the live stream waited behind it, and 1-2 changes in about 5,000 went out 219-416 ms late. The
    lines keep the order they were logged in, and each is written within milliseconds.

    A line it can't write is lost, never silently: `lost` counts them, the first loss is said once on stderr
    (run.sh keeps it in server.log), and flush() is False from then on. The report reads this log, so a short one
    must not pass for a whole one. A writer that stopped (an error it can't go on from) says so on stderr too.

    Each entry gets the next `seq` (1, 2, ...), so a line lost anywhere shows as a gap, and report.py checks the
    sequence. At most LOG_PENDING_MAX lines wait: past that (a disk stalled for minutes) a line is lost and counted,
    never a wait for the caller."""

    def __init__(self, f):
        self.log, self.q = f, queue.SimpleQueue()
        self.lost, self.stopped, self.said, self.seq, self.queued = 0, None, set(), 0, 0
        self.said_lock = threading.Lock()
        self.thread = threading.Thread(target=self._run, daemon=True, name="fakeha-log")
        self.thread.start()

    def entry(self, e):
        """Queues one entry (a dict) as a line, numbered: the numbers are in the order the lines are queued."""
        body = json.dumps(e)
        self.put(lambda seq: body[:-1] + (", " if len(body) > 2 else "") + f'"seq": {seq}}}\n')

    def put(self, line):
        """Queues a line (or a function of its number that makes it)."""
        with self.said_lock:
            if callable(line):
                self.seq += 1
                line = line(self.seq)
            why = (repr(self.stopped) if self.stopped is not None else
                   f"more than {LOG_PENDING_MAX} lines waiting" if self.queued >= LOG_PENDING_MAX else None)
            if why is None:
                self.queued += 1
                self.q.put(line)
        if why is not None:
            self._lose(1, why)

    def flush(self, timeout=5):
        """Waits until every line queued before this call is written. False if that took longer than `timeout`, if
        the writer has stopped, or if any line was lost."""
        if self.stopped is not None or not self.thread.is_alive():
            self._say("stopped", f"fakeha: the log writer has stopped ({self.stopped!r}); nothing more is logged")
            return False
        done = threading.Event()
        self.q.put(done)
        return done.wait(timeout) and self.lost == 0

    def _say(self, key, text):
        """Prints `text` on stderr once for `key`."""
        with self.said_lock:
            if key in self.said:
                return
            self.said.add(key)
        print(text, file=sys.stderr, flush=True)

    def _lose(self, n, why):
        with self.said_lock:
            self.lost += n
        self._say("lost", f"fakeha: can't write the log ({why!r}): its lines are lost from here on, and the report "
                          f"will miss them (LogWriter.lost counts them)")

    def _run(self):
        try:
            while True:
                items = [self.q.get()]
                try:
                    while len(items) < 1000:
                        items.append(self.q.get_nowait())
                except queue.Empty:
                    pass
                lines = [i for i in items if isinstance(i, str)]
                with self.said_lock:
                    self.queued -= len(lines)
                if lines:
                    try:
                        self.log.write("".join(lines))
                        self.log.flush()
                    except Exception as e:  # a log that can't be written loses lines; the fake still serves
                        self._lose(len(lines), e)
                for i in items:
                    if isinstance(i, threading.Event):
                        i.set()
        except BaseException as e:          # never expected: say so, and let every later flush() know at once
            self.stopped = e
            self._say("stopped", f"fakeha: the log writer has stopped ({e!r}); nothing more is logged")
            raise


# ---- Home Assistant's websocket API

# How long a reset waits for its states to reach every frontend before the next view (Hub.reset), and a stopped
# stream for its last changes to (Hub.stream), and a reset for the log to catch up. Together well under the runner's
# 10 s for a request: an open may wait for a stop still settling, resetting and flushing.
RESET_WAIT_S = 2
SETTLE_S = 4
RESET_FLUSH_S = 1
# The sign-in message, at most: HA's frontend sends about 60 bytes.
AUTH_MAX_BYTES = 16 << 10


class Hub:
    """The fixed home: states, dashboards, the update stream, and every open connection."""

    def __init__(self, log=None):
        self.restart = ""
        self.states = D.states()
        self.lock = threading.Lock()
        self.conns = set()
        self.log = log
        self.log_writer = LogWriter(log) if log else None
        self.unknown = set()
        self._stream = None
        self.gen = 0
        # One start or stop at a time (a cancel can meet a page's still): the join below runs outside
        # self.lock, which the worker's set_state needs, but inside this one.
        self.stream_lock = threading.Lock()
        # A view's stop (/clarity/still, /clarity/cancel) and the next view's open take turns (Handler.do_GET).
        self.view_lock = threading.Lock()
        # The views whose stream was stopped (their nonces): a late start or stop for one of them is stale.
        self.stopped = set()
        # The runner's current command for the harness (open a view). It stays until that view's
        # stream stops (/clarity/still): a page asks for one other than the last it ran, so a request
        # left behind by a page that died (a force-stopped frontend's long poll) can't use it up.
        self.cmd, self.cmd_cv = None, threading.Condition()
        # The WebRTC peer and its TURN relay (webrtc.py), when aiortc is here (serve() starts it).
        self.webrtc, self.turn_port, self.webrtc_n = None, None, 0
        # The frontend websockets' traffic each second (#202, smoke 5): bytes and messages each way,
        # and the longest a send to the panel blocked (its TCP path through adb backing up).
        self.ws_lock, self.ws_io = threading.Lock(), None
        # What the cameras serve right now (/clarity/cameras): open MJPEG streams and each HLS
        # stream's fetches, so a test sees a stream pause (no more frames or fetches) or close.
        self.cam_lock, self.mjpeg_live, self.mjpeg_n, self.hls_fetches = threading.Lock(), {}, 0, {}
        # Every MJPEG frame sent and HLS fetch served per camera, ended or expired streams' too: running totals, so a
        # stream that ends (or whose record expires) between two reads still counts.
        self.mjpeg_sent, self.hls_fetched = {}, {}

    def mjpeg_open(self, cam):
        with self.cam_lock:
            self.mjpeg_n += 1
            self.mjpeg_live[self.mjpeg_n] = {"camera": cam, "frames": 0, "last": time.monotonic()}
            n = self.mjpeg_n
        self.record({"t": time.time(), "mjpeg_open": cam, "stream": n})
        return n

    def mjpeg_frame(self, n):
        with self.cam_lock:
            s = self.mjpeg_live.get(n)
            if s:
                s["frames"] += 1
                s["last"] = time.monotonic()
                self.mjpeg_sent[s["camera"]] = self.mjpeg_sent.get(s["camera"], 0) + 1

    def mjpeg_close(self, n):
        with self.cam_lock:
            s = self.mjpeg_live.pop(n, None)
        if s:
            self.record({"t": time.time(), "mjpeg_closed": s["camera"], "stream": n, "frames": s["frames"]})

    def hls_fetch(self, token, cam, name, codec=None):
        with self.cam_lock:
            # A stream nobody fetched for 5 minutes is long over (HA's stream ends after 5 minutes idle, too).
            now = time.monotonic()
            for t in [t for t, f in self.hls_fetches.items() if now - f["last"] > 300]:
                del self.hls_fetches[t]
            f = self.hls_fetches.setdefault(token, {"camera": cam, "playlists": 0, "segments": 0, "last": 0.0})
            # The codec its master playlist named (a home's own video may be another: #2943), as the client was told.
            if codec:
                f["codec"] = codec
            f["segments" if name.startswith("segment/") else "playlists"] += 1
            f["last"] = time.monotonic()
            self.hls_fetched[cam] = self.hls_fetched.get(cam, 0) + 1

    def cameras(self):
        """What each transport serves now. `idle_s`: since the stream's last frame (MJPEG) or fetch (HLS)."""
        now = time.monotonic()
        with self.cam_lock:
            mjpeg = [{"stream": n, "camera": s["camera"], "frames": s["frames"], "idle_s": round(now - s["last"], 2)}
                     for n, s in self.mjpeg_live.items()]
            hls = [{"token": t, "camera": f["camera"], "playlists": f["playlists"], "segments": f["segments"],
                    "codec": f.get("codec"), "idle_s": round(now - f["last"], 2)} for t, f in self.hls_fetches.items()]
            sent, fetched = dict(self.mjpeg_sent), dict(self.hls_fetched)
        w = self.webrtc
        rtc = [{"session": sid, "camera": s.get("entity_id"), "sent": s.get("sent", 0), "sound": s.get("sound", 0)}
               for sid, s in list(w.sessions.items())] if w else []
        return {"mjpeg": mjpeg, "mjpeg_sent": sent, "hls": hls, "hls_fetched": fetched, "webrtc": rtc,
                "webrtc_sound": dict(w.sound_sent) if w else {}, "webrtc_available": w is not None}

    def fire(self, event_type, data):
        """An HA bus event to every frontend subscribed to its type (subscribe_events)."""
        with self.lock:
            conns = list(self.conns)
        for c in conns:
            for mid, kind in list(c.event_subs.items()):
                if kind in (event_type, None):     # queued: a frontend that went drops it (Conn._queue)
                    c.event(mid, {"event_type": event_type, "data": data, "origin": "LOCAL", "time_fired": _iso_now(),
                                  "context": {"id": D.context(), "parent_id": None, "user_id": None}})

    def ws_note(self, down=0, up=0, send_ms=0.0, wait_ms=0.0):
        with self.ws_lock:
            io = self.ws_io = self.ws_io or {"down_kb": 0.0, "down_msgs": 0, "up_kb": 0.0, "up_msgs": 0, "send_ms_max": 0.0,
                                             "wait_ms_max": 0.0}
            if down:
                io["down_kb"] += down / 1024
                io["down_msgs"] += 1
                io["send_ms_max"] = max(io["send_ms_max"], send_ms)
                io["wait_ms_max"] = max(io["wait_ms_max"], wait_ms)
            if up:
                io["up_kb"] += up / 1024
                io["up_msgs"] += 1

    def ws_seconds(self):
        """Logs the websockets' traffic once a second, while there is any."""
        while True:
            time.sleep(1)
            with self.ws_lock:
                io, self.ws_io = self.ws_io, None
            if io:
                self.record(dict({"t": time.time(), "ws_second": True},
                                 **{k: round(v, 1) if isinstance(v, float) else v for k, v in io.items()}))

    def new_webrtc_session(self):
        """A WebRTC session id, as HA's ULIDs look, but counted."""
        with self.lock:
            self.webrtc_n += 1
            return f"01JC1ARITYW{self.webrtc_n:015d}"

    def new_stream(self, cam):
        """A new HLS stream for a camera: its token, and when its segment 0 began (monotonic)."""
        with self.lock:
            self.stream_n = getattr(self, "stream_n", 0) + 1
            token = f"clarity{self.stream_n:06d}"
            self.cam_streams = getattr(self, "cam_streams", {})
            self.cam_streams[token] = {"camera": cam, "profile": D.CAMERA_PROFILES[cam],
                                       "t0": time.monotonic() - D.TIERS["CAMERA"]["preRollS"]}
        self.record({"t": time.time(), "camera_stream": cam, "token": token})
        return token

    def reset(self):
        """Put the home back as it starts (dashboards.states): every entity the stream or a tap
        changed goes back, told to the frontend as HA tells any change. Called when a view's stream
        stops and before the next view opens, while nothing is measured, so every view starts from
        the same states and its stream sends the same values. Returns how many changed back."""
        first = D.states()
        with self.lock:
            back = [e for e, st in first.items() if self.states[e]["state"] != st["state"]]
        for e in back:
            self.set_state(e, first[e]["state"])
        # The states going back reach every frontend before the next view opens, as when the fake wrote them itself:
        # one behind a backed-up connection would land in the next view's measurement.
        unsent = 0
        if back:
            with self.lock:
                conns = list(self.conns)
            barriers = [b for b in (c.barrier() for c in conns) if b]
            end = time.monotonic() + RESET_WAIT_S
            unsent = sum(not b.wait(max(0.0, end - time.monotonic())) for b in barriers)
        self.record(dict({"t": time.time(), "reset": len(back)}, **({"reset_unsent": unsent} if unsent else {})))
        # Between views, the view's log is on disk before the runner moves on, as when every line was written at
        # once: a fake the runner ends with a kill (on Windows, TerminateProcess: no handler runs) loses nothing.
        # One that can't be is said (LogWriter); /clarity/flush, before the report, says whether it caught up.
        w = getattr(self, "log_writer", None)
        if w:
            w.flush(RESET_FLUSH_S)
        return len(back)

    def open_view(self, cmd):
        with self.cmd_cv:
            self.cmd = cmd
            self.cmd_cv.notify_all()
        self.record({"t": time.time(), "open": cmd})

    def done_view(self):
        with self.cmd_cv:
            self.cmd = None

    def next_cmd(self, after, timeout):
        """The current command, if it isn't `after` (the nonce the asking page ran last); waits up to
        `timeout` s for one. None if there is none."""
        end = time.monotonic() + timeout
        with self.cmd_cv:
            while self.cmd is None or self.cmd.get("nonce") == after:
                left = end - time.monotonic()
                if left <= 0:
                    return None
                self.cmd_cv.wait(left)
            return dict(self.cmd)

    def stream(self, on):
        """Start (a new generation of) the live stream, or stop it. Returns the generation and, for a
        start, the schedule's zero on the fake's monotonic clock (ms). A stopped stream's worker is
        waited for (outside the lock its set_state needs), so it sends nothing after this returns."""
        with self.stream_lock:
            return self._stream_locked(on)

    def _stream_locked(self, on):
        with self.lock:
            old, self._stream = self._stream, None
            if old:
                old.stop.set()
        if old and old.thread:
            end = time.monotonic() + SETTLE_S
            old.thread.join(timeout=SETTLE_S)
            # And its last changes have gone out to every frontend (and are logged), as when the worker sent them itself.
            # A frontend that took longer still gets them during the next view: said in the log, which makes the
            # report provisional (report.py), and its changes still go to their own view (their generation's).
            if not getattr(old, "settle", lambda t: True)(max(0.0, end - time.monotonic())):
                self.record({"t": time.time(), "unsettled": old.gen, "unsent": old.unsent})
        with self.lock:
            if on:
                self.gen += 1
                gen = self.gen
                self._stream = D.Stream(self.set_state, self.states, gen=gen,
                                        record=lambda e: self.record(dict(e, t=time.time(), gen=gen)))
                # The generation's start, after the view's `open` line: report.py gives each change to the view its
                # generation started in (a change sent long after, behind a backed-up frontend, is still that view's).
                self.record({"t": time.time(), "live": gen})
                self._stream.thread = threading.Thread(target=self._stream.run, daemon=True)
                self._stream.thread.start()
                return {"gen": gen, "start_ms": round(self._stream.start * 1000, 3)}
            return {"gen": self.gen}

    def record(self, entry):
        """One line in the log (--log): queued for its writer (LogWriter), never written by the caller."""
        w = getattr(self, "log_writer", None)
        if w:
            w.entry(entry)

    def set_state(self, entity_id, state, attributes=None, context=None):
        """Change one entity, as HA does, and tell every subscriber (subscribe_entities' diff). Each
        connection gets the change in the order the states changed, and sends it on its own thread (Conn).
        A live change's context (dashboards.Slot) is stamped when the first connection writes it; one no
        frontend receives (none subscribed, or every frame discarded) is logged as dropped, never as sent."""
        now = time.time()
        with self.lock:
            s = self.states[entity_id]
            s["state"] = state
            if attributes:
                s["attributes"].update(attributes)
            s["last_changed"] = s["last_updated"] = now
            diff = {"+": {"s": state, "lc": now, "c": context or D.context(), "lu": now}}
            if attributes:
                diff["+"]["a"] = attributes
            conns = list(self.conns)
            hook = getattr(D, "states_changed", None)
            after = {e: dict(v) for e, v in self.states.items()} if hook else None
            # Queued under the lock, so two changes to one entity reach every frontend in the order they were made.
            for c in conns:
                c.entities_changed({entity_id: diff})
        if hasattr(context, "let_go"):    # a live change: handed over to every connection that takes it
            # Its frames hold it until each is sent or discarded; when the last lets go, the stream logs it as sent
            # (a frame was delivered) or dropped (none was: no frontend subscribed, or each was discarded).
            context.let_go()
        if hook:        # a home that answers more of HA on a change (the parity harness's subscribe_condition)
            hook(conns, after)


def selected_entities(states, wanted):
    """Keep the home's order. A missing or empty entity_ids filter follows every entity."""
    return {eid: value for eid, value in states.items() if eid in wanted} if wanted else states


def compressed(state):
    """An entity as subscribe_entities sends it (home-assistant-js-websocket's compressed form)."""
    return {"s": state["state"], "a": state["attributes"], "c": state.get("context_id", D.context()),
            "lc": state["last_changed"], "lu": state["last_updated"]}


# Messages queued for one frontend when the fake gives the connection up, as HA's websocket API does
# (homeassistant/components/websocket_api/const.py MAX_PENDING_MSG, 4096 at 2026.11.0): a frontend that stopped reading.
PENDING_MAX = 4096
# And bytes: a frontend that stops reading while it asks for every state again and again would otherwise hold
# thousands of large answers. HA has no such limit; no frontend Clarity runs comes near it.
PENDING_BYTES_MAX = 64 << 20
# A live change's frame is made when it is written; it is counted at this size until then.
LAZY_FRAME_BYTES = 512
# Websockets that haven't signed in yet, at most, and how long one may take to: the fake has no real sign-in, and with
# --bind (run.sh --ha-transport lan) anyone on the LAN reaches it for the run. A connection holds one thread until
# it signs in, and gets its writer thread only once it has.
PREAUTH_MAX = 16
AUTH_TIMEOUT_S = 10
_preauth = threading.BoundedSemaphore(PREAUTH_MAX)


class Conn:
    """One frontend connection. What it sends goes through a queue that a writer thread of its own empties,
    as HA queues each connection's messages: whoever sends (the live stream, the WebRTC peer, another
    request's thread) never waits on this frontend's socket. Before, the live stream wrote to every socket
    itself, and a backed-up one held every later change.

    A live change (dashboards.Slot) is held by each frame that carries it until the frame is sent or dropped, so a
    stopped stream knows when every frontend has its changes. A frame dropped because the fake gave the connection
    up (`gave_up`: too far behind) doesn't count as sent; one the frontend closed on counts as sent then, as before
    the queues, when a send to a closed socket failed at once."""

    def __init__(self, hub, sock):
        self.hub, self.sock = hub, sock
        self.entity_subs = {}       # subscribe_entities id -> requested ids (empty: all)
        self.event_subs = {}        # subscribe_events id -> its event type (None: every event)
        self.webrtc = {}            # camera/webrtc/offer subscription id -> its session
        # Each item: (a frame's bytes, a function that makes the message when it's written, or a barrier Event;
        # the live changes' Slots in it; when it was queued; its counted size). None ends the writer.
        self.out, self.out_lock, self.closed, self.gave_up = queue.SimpleQueue(), threading.Lock(), False, False
        self.pending = self.pending_bytes = 0
        self.preauth = False        # holds a place among the connections not signed in yet (Handler.websocket)
        self.writer = threading.Thread(target=self._write, daemon=True, name="fakeha-ws-out")

    def _queue(self, data, slots=()):
        """Queues a frame (bytes) or a message maker; False if the connection is closed or too far behind."""
        size = len(data) if isinstance(data, (bytes, bytearray)) else LAZY_FRAME_BYTES
        with self.out_lock:
            if not self.closed and self.pending + 1 < PENDING_MAX and self.pending_bytes + size <= PENDING_BYTES_MAX:
                self.pending += 1
                self.pending_bytes += size
                for s in slots:
                    s.hold()
                self.out.put((data, slots, time.monotonic(), size))
                return True
            behind = not self.closed
        if behind:
            self.hub.record({"t": time.time(), "ws_closed": "backlog", "pending": self.pending + 1,
                             "pending_kb": round((self.pending_bytes + size) / 1024)})
            self.close(gave_up=True)
        return False                    # not held: unless another frontend gets it, the change ends as dropped

    def barrier(self):
        """An Event the writer sets once everything queued before it is sent (or dropped); None if closed."""
        done = threading.Event()
        with self.out_lock:
            if self.closed:
                return None
            self.pending += 1
            self.out.put((done, (), time.monotonic(), 0))
        return done

    def close(self, gave_up=False):
        """Ends the writer (what it hasn't sent is dropped) and the socket, which ends the reader too."""
        with self.out_lock:
            if self.closed:
                return
            self.gave_up, self.closed = gave_up, True
            self.out.put(None)
        if not self.writer.is_alive():      # never signed in: nothing queued, no writer to end
            self._drop_left()
        try:
            self.sock.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass

    def _drop(self, data, slots):
        """A queued item that won't be sent: a live change's frame lets go of it undelivered."""
        if isinstance(data, threading.Event):
            data.set()
        for s in slots:
            s.let_go()

    def _drop_left(self):
        while True:
            try:
                item = self.out.get_nowait()
            except queue.Empty:
                return
            if item:
                self._drop(item[0], item[1])

    def _write(self):
        while True:
            item = self.out.get()
            if item is None:
                break
            data, slots, queued, size = item
            with self.out_lock:
                self.pending -= 1
                self.pending_bytes -= size
            if self.closed:
                self._drop(data, slots)
                continue
            if isinstance(data, threading.Event):
                data.set()
                continue
            if callable(data):              # a live change: its context is stamped now, as it goes out
                try:
                    data = ws_frame(json.dumps(data(), separators=(",", ":")).encode())
                except Exception as e:      # never end the writer: the connection would hang
                    self.hub.record({"t": time.time(), "failed": "ws_send", "error": repr(e)})
                    self._drop(None, slots)
                    continue
            try:
                t0 = time.monotonic()
                self.sock.sendall(data)
                self.hub.ws_note(down=len(data), send_ms=(time.monotonic() - t0) * 1000, wait_ms=(t0 - queued) * 1000)
                for s in slots:
                    s.deliver()             # written whole: this frontend has it
            except OSError:
                self.close()
            for s in slots:
                s.let_go()
        self._drop_left()                   # what was left: so a stopped stream's settle and log see every change

    def send(self, msg):
        self._queue(ws_frame(json.dumps(msg, separators=(",", ":")).encode()))

    def result(self, mid, result=None, success=True, error=None):
        msg = {"id": mid, "type": "result", "success": success}
        msg["result" if success else "error"] = result if success else error
        self.send(msg)

    def event(self, mid, ev):
        self.send({"id": mid, "type": "event", "event": ev})

    def entities_changed(self, changes):
        """Queues a subscribe_entities diff for each subscription. A live change's context (a Slot) is
        stamped when the frame is made, right before it's written. Returns how many frames carry a Slot."""
        def made(mid, selected):
            return lambda: {"id": mid, "type": "event", "event": {"c": {
                e: {**d, "+": {**d["+"], "c": d["+"]["c"].stamp()}} if hasattr(d.get("+", {}).get("c"), "stamp") else d
                for e, d in selected.items()}}}

        frames = 0
        for mid, wanted in self.entity_subs.items():
            selected = selected_entities(changes, wanted)
            if not selected:
                continue
            slots = tuple(d["+"]["c"] for d in selected.values() if hasattr(d.get("+", {}).get("c"), "stamp"))
            if slots:
                frames += self._queue(made(mid, selected), slots)
            else:
                self.event(mid, {"c": selected})
        return frames

    def release_preauth(self):
        """Gives back this connection's place among the ones not signed in yet (Handler.websocket took it)."""
        with self.out_lock:
            held, self.preauth = self.preauth, False
        if held:
            _preauth.release()

    def _send_now(self, msg):
        """Before sign-in, nothing else sends to this frontend: written here, with no writer thread yet."""
        data = ws_frame(json.dumps(msg, separators=(",", ":")).encode())
        self.sock.sendall(data)
        self.hub.ws_note(down=len(data))

    def run(self):
        # A home module that pins its own frontend says which HA serves it (the parity harness's).
        version = getattr(D, "HA_VERSION", HA_VERSION)
        try:
            # One deadline for the whole sign-in: a client that trickles its bytes can't hold its place longer.
            deadline = time.monotonic() + AUTH_TIMEOUT_S
            self.sock.settimeout(AUTH_TIMEOUT_S)
            self._send_now({"type": "auth_required", "ha_version": version})
            op, data = ws_read(self.sock, deadline, AUTH_MAX_BYTES)
            msg = json.loads(data)
            if msg.get("type") != "auth":
                return
            self._send_now({"type": "auth_ok", "ha_version": version})
            self.sock.settimeout(None)
        finally:
            self.release_preauth()
        self.writer.start()
        self.hub.conns.add(self)
        try:
            while True:
                op, data = ws_read(self.sock)
                self.hub.ws_note(up=len(data))
                if op == 8:
                    return
                if op == 9:
                    self._queue(ws_frame(data, 10))
                    continue
                if op != 1:
                    continue
                msgs = json.loads(data)
                for m in msgs if isinstance(msgs, list) else [msgs]:
                    self.handle(m)
        finally:
            self.hub.conns.discard(self)
            self.close()
            for sid in self.webrtc.values():
                self.hub.webrtc and self.hub.webrtc.close(sid)

    def handle(self, m):
        mid, t = m.get("id"), m.get("type")
        self.hub.record({"t": time.time(), "type": t, "keys": sorted(m), "msg": m})
        h = getattr(D, "HANDLERS", {}).get(t) or HANDLERS.get(t)     # a home may add its own commands
        if h is None:
            self.hub.unknown.add(t)
            self.hub.record({"t": time.time(), "unknown": t, "msg": m})
            self.result(mid, None, success=False, error={"code": "unknown_command", "message": "Unknown command."})
            return
        try:
            h(self, m)
        except Exception as e:   # answer, never drop the connection: the frontend would reconnect forever
            self.hub.record({"t": time.time(), "failed": t, "error": repr(e)})
            self.result(mid, None, success=False, error={"code": "home_assistant_error", "message": repr(e)})


def _iso_now():
    import datetime
    return datetime.datetime.now(datetime.timezone.utc).isoformat()


def _sub_events(c, m):
    # The fixed home fires nothing on its own; /clarity/lovelace_updated fires that one (Hub.fire).
    c.event_subs[m["id"]] = m.get("event_type")
    c.result(m["id"])


def _sub_entities(c, m):
    wanted = frozenset(m.get("entity_ids") or ())
    c.result(m["id"])
    # Queue the snapshot and start following changes together, in set_state's order.
    with c.hub.lock:
        states = selected_entities(c.hub.states, wanted)
        c.event(m["id"], {"a": {e: compressed(s) for e, s in states.items()}})
        c.entity_subs[m["id"]] = wanted


def _unsub(c, m):
    sub = m.get("subscription")
    with c.hub.lock:
        c.entity_subs.pop(sub, None)
    c.event_subs.pop(sub, None)
    sid = c.webrtc.pop(sub, None)
    if sid and c.hub.webrtc:
        c.hub.webrtc.close(sid)             # HA closes the camera's WebRTC session with its subscription
    c.result(m["id"])


def _call_service(c, m):
    """The tile's toggle: flip a light or switch as HA would, then answer."""
    target = (m.get("service_data") or {}).get("entity_id") or (m.get("target") or {}).get("entity_id")
    for e in ([target] if isinstance(target, str) else target or []):
        s = c.hub.states.get(e)
        if s and m.get("service") in ("toggle", "turn_on", "turn_off"):
            on = {"toggle": s["state"] != "on", "turn_on": True, "turn_off": False}[m["service"]]
            c.hub.set_state(e, "on" if on else "off")
    c.result(m["id"], {"context": {"id": D.context(), "parent_id": None, "user_id": D.USER["id"]}})


def _history_stream(c, m):
    c.result(m["id"])
    ids = m.get("entity_ids") or []
    c.event(m["id"], {"states": D.history(ids, m.get("start_time"), m.get("end_time")),
                      "start_time": m.get("start_time"), "end_time": m.get("end_time")})


def _logbook_stream(c, m):
    """logbook/event_stream (homeassistant/components/logbook/websocket_api.py), as HA's More Info Activity section and
    logbook card subscribe: the window's history first (`partial`: more may follow), then an empty message that ends the
    history, after which only live rows would come. The home's own rows (`D.logbook(entity_ids, start, end)`) if it has
    any; the fixed home has none, so HA's "No activity found"."""
    c.result(m["id"])
    rows = getattr(D, "logbook", None)
    events = rows(m.get("entity_ids") or [], m.get("start_time"), m.get("end_time")) if rows else []
    c.event(m["id"], {"events": events, "start_time": m.get("start_time"), "end_time": m.get("end_time"), "partial": True})
    c.event(m["id"], {"events": [], "start_time": m.get("start_time"), "end_time": m.get("end_time")})


def _history_during_period(c, m):
    """history/history_during_period (HA's recorder API, compressed as with minimal_response: {entity: [{s, lu}]}): the
    same seeded points as history/stream. Vitro's native more-info graph asks this way (VitroClarity, docs/perf.md
    "Vitro"); HA's frontend streams."""
    c.result(m["id"], D.history(m.get("entity_ids") or [], m.get("start_time"), m.get("end_time")))


def _camera_stream(c, m):
    """camera/stream: a fresh HLS stream for the camera (homeassistant/components/camera, the stream
    integration's URL shape). Each request is its own stream, started then, as HA starts a stream that
    isn't preloaded (its default); the master playlist waits for two segments (tiers.json CAMERA)."""
    cam = m.get("entity_id")
    if cam not in D.CAMERA_PROFILES:
        return c.result(m["id"], None, success=False, error={"code": "not_found", "message": "Camera not found"})
    token = c.hub.new_stream(cam)
    c.result(m["id"], {"url": f"/api/hls/{token}/master_playlist.m3u8"})


def _stream_types(cam):
    """What camera/capabilities offers: Clarity's per camera (dashboards.py CAMERA_STREAM_TYPES); a
    home without that list (the showcase) offers HLS, as before #202."""
    types = getattr(D, "CAMERA_STREAM_TYPES", None)
    return ["hls"] if types is None else types.get(cam)


def _no_two_way_audio(cam):
    """A home without the hook (Clarity's): no camera has two-way audio."""
    return False


def _camera_capabilities(c, m):
    cam = m.get("entity_id")
    types = _stream_types(cam)
    if types is None:
        return c.result(m["id"], None, success=False, error={"code": "not_found", "message": "Camera not found"})
    # A home may give a camera two-way audio (fakehome: a case's `camera_capabilities`, #2880); else none, as before.
    two_way = getattr(D, "camera_two_way_audio", _no_two_way_audio)
    c.result(m["id"], {"frontend_stream_types": types, "two_way_audio": bool(two_way(cam))})


def _webrtc(error_code):
    """HA's require_webrtc_support (homeassistant/components/camera/webrtc.py): a camera that doesn't
    offer web_rtc gets error_code."""
    def wrap(f):
        def handler(c, m):
            types = _stream_types(m.get("entity_id"))
            if types is None:
                return c.result(m["id"], None, success=False, error={"code": "not_found", "message": "Camera not found"})
            if "web_rtc" not in types:
                return c.result(m["id"], None, success=False, error={
                    "code": error_code, "message": f"Camera does not support WebRTC, frontend_stream_types={set(types)}"})
            f(c, m)
        return handler
    return wrap


@_webrtc("webrtc_get_client_config_failed")
def _webrtc_client_config(c, m):
    w = c.hub.webrtc
    c.result(m["id"], webrtc.client_config(c.hub.turn_port, w.transport if w else "adb", w.addr if w else None,
                                           channel=getattr(D, "WEBRTC_DOORBELLS", {}).get(m["entity_id"])))


@_webrtc("webrtc_offer_failed")
def _webrtc_offer(c, m):
    """camera/webrtc/offer, as HA answers it with go2rtc: a subscription whose result comes first,
    then the session's id, then the answer (or an error) from the peer."""
    mid, cam = m["id"], m["entity_id"]
    c.result(mid)
    sid = c.hub.new_webrtc_session()
    c.webrtc[mid] = sid
    c.event(mid, {"type": "session", "session_id": sid})
    # How many candidates the browser put in its offer (it trickles the rest: camera/webrtc/candidate).
    c.hub.record({"t": time.time(), "webrtc_offer": cam, "session": sid,
                  "offer_candidates": sum(line.startswith("a=candidate:") for line in m["offer"].splitlines())})

    def send(ev):
        if c.webrtc.get(mid) == sid:        # not after the frontend has unsubscribed
            try:
                c.event(mid, ev)
            except OSError:
                pass
    if c.hub.webrtc is None:
        c.hub.record({"t": time.time(), "webrtc_error": cam, "session": sid, "error": "no aiortc"})
        return send({"type": "error", "code": "webrtc_offer_failed",
                     "message": "the fake's WebRTC peer needs aiortc (tools/perf/webrtc-requirements.txt)"})
    c.hub.webrtc.offer(sid, cam, D.CAMERA_PROFILES[cam], m["offer"], send)


@_webrtc("webrtc_candidate_failed")
def _webrtc_candidate(c, m):
    if c.hub.webrtc and m.get("session_id") in c.webrtc.values():
        c.hub.webrtc.candidate(m["session_id"], m.get("candidate"))
    c.result(m["id"])


def _get_icons(c, m):
    """frontend/get_icons (frontend/__init__.py websocket_get_icons at the pinned release): HA
    refuses a category it doesn't know as an invalid format, and answers the rest from the home."""
    if m.get("category") not in haicons.CATEGORIES:
        return c.result(m["id"], None, success=False, error={
            "code": "invalid_format", "message": f"Message format incorrect: value must be one of "
                                                 f"{sorted(haicons.CATEGORIES)} for dictionary value @ data['category']"})
    c.result(m["id"], {"resources": D.icons(m["category"], m.get("integration"))})


def _const(value):
    return lambda c, m: c.result(m["id"], value() if callable(value) else value)


def _home(name):
    """The home's own answer (dashboards.py, or serve()'s home), looked up when asked."""
    return lambda c, m: _const(getattr(D, name))(c, m)


HANDLERS = {
    "supported_features": _const(None),
    "subscribe_events": _sub_events,
    "subscribe_entities": _sub_entities,
    "unsubscribe_events": _unsub,
    "get_config": _home("config"),
    "get_services": _home("services"),
    "get_panels": _home("panels"),
    "get_states": lambda c, m: c.result(m["id"], list(D.state_objects(c.hub.states))),
    "auth/current_user": _home("USER"),
    "frontend/get_themes": _const({"themes": {}, "default_theme": "default", "default_dark_theme": None}),
    "frontend/subscribe_user_data": lambda c, m: (c.result(m["id"]), c.event(m["id"], {"value": None})),
    "frontend/subscribe_system_data": lambda c, m: (c.result(m["id"]), c.event(m["id"], {"value": None})),
    "frontend/get_user_data": _const({"value": None}),
    "frontend/get_translations": lambda c, m: c.result(m["id"], {"resources": D.translations(m.get("category"))}),
    "lovelace/config": lambda c, m: c.result(m["id"], D.lovelace(m.get("url_path"))),
    "lovelace/resources": _const([]),
    "lovelace/dashboards/list": _home("dashboards_list"),
    "config/entity_registry/list_for_display": _const(lambda: {"entity_categories": {"0": "config", "1": "diagnostic"},
                                                                "entities": []}),
    # The more-info dialog (#211) asks for its entity's registry entry; the fixed home has no registry,
    # and HA answers an entity without one so (config/entity_registry.py websocket_get_entity).
    "config/entity_registry/get": lambda c, m: c.result(m["id"], None, success=False, error={
        "code": "not_found", "message": "Entity not found"}),
    "config/device_registry/list": _const([]),
    "config/area_registry/list": _const([]),
    "config/floor_registry/list": _const([]),
    "config/label_registry/list": _const([]),
    "call_service": _call_service,
    "history/stream": _history_stream,
    "history/history_during_period": _history_during_period,
    "logbook/event_stream": _logbook_stream,
    "recorder/get_statistics_metadata": lambda c, m: c.result(m["id"], D.statistics_metadata(m.get("statistic_ids"))),
    "recorder/statistics_during_period": lambda c, m: c.result(m["id"], D.statistics(
        m.get("statistic_ids"), m.get("start_time"), m.get("end_time"), m.get("period"))),
    "ping": lambda c, m: c.send({"id": m["id"], "type": "pong"}),
    # Cameras (src/data/camera.ts at the pinned tag): WebRTC and HLS for go2rtc's, HLS for the rest.
    "camera/capabilities": _camera_capabilities,
    "camera/webrtc/get_client_config": _webrtc_client_config,
    "camera/webrtc/offer": _webrtc_offer,
    "camera/webrtc/candidate": _webrtc_candidate,
    "camera/stream": _camera_stream,
    # HA's default (camera/prefs.py): no preload, so a stream starts when the frontend asks for it.
    "camera/get_prefs": _const({"preload_stream": False, "orientation": 1}),
    "auth/sign_path": lambda c, m: c.result(m["id"], {"path": f"{m.get('path', '')}{'&' if '?' in m.get('path', '') else '?'}authSig=clarity"}),
    # Read from the frontend's source at the pinned tag (src/data/*.ts): what each one answers.
    "repairs/list_issues": _const({"issues": []}),
    "recorder/info": _const({"backlog": 0, "db_in_default_location": True, "max_backlog": 40000,
                             "migration_in_progress": False, "migration_is_live": False, "recording": True,
                             "thread_running": True}),
    "brands/access_token": _const({"token": "clarity"}),
    "lovelace/info": _const({"resource_mode": "storage"}),
    "frontend/get_icons": _get_icons,
    "persistent_notification/subscribe": lambda c, m: (c.result(m["id"]),
                                                       c.event(m["id"], {"type": "current", "notifications": {}})),
    "labs/subscribe": lambda c, m: (c.result(m["id"]), c.event(m["id"], {
        "preview_feature": m.get("preview_feature"), "domain": m.get("domain"), "enabled": False, "is_built_in": True,
        "feedback_url": None, "learn_more_url": None, "report_issue_url": None})),
}


# ---- HTTP

class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    hub = None
    front = None
    index = None

    def log_message(self, *a):
        pass

    def send_bytes(self, code, body, ctype, cache="no-store", extra=None):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", cache)
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def do_HEAD(self):
        self.do_GET()

    def do_GET(self):
        url = urllib.parse.urlsplit(self.path)
        path = url.path
        if path == "/api/websocket":
            return self.websocket()
        # A home may serve routes of its own (the parity harness's fixtures and cards: tools/vitro-parity/fakehome.py).
        own = getattr(D, "http_get", None)
        hit = own and own(path, urllib.parse.parse_qs(url.query, keep_blank_values=True))
        if hit:
            return self.send_bytes(*hit)
        if path == "/auth/authorize":
            # HA's sign-in, without its login page: straight back to the frontend with a code, and
            # storeToken=true as a ticked "keep me signed in" sends.
            q = urllib.parse.parse_qs(url.query)
            back = q["redirect_uri"][0]
            Handler.hub.record({"t": time.time(), "http": "/auth/authorize", "query": url.query})
            sep = "&" if "?" in back else "?"
            loc = f"{back}{sep}code=clarity&state={urllib.parse.quote(q.get('state', [''])[0])}&storeToken=true"
            self.send_response(302)
            self.send_header("Location", loc)
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        if path == "/manifest.json":
            return self.send_bytes(200, json.dumps(D.MANIFEST).encode(), "application/manifest+json")
        if path in ("/clarity/live", "/clarity/still"):
            # The harness asks for the live updates while it measures them, and stops them when done.
            # A view's stop that comes after the next view opened (a busy page holds it: protocol 8
            # doesn't wait for it; the runner sends one too) mustn't stop or cancel that one.
            nonce = urllib.parse.parse_qs(url.query).get("nonce", [""])[0]
            # A stop waits for its stream's last changes and its reset (seconds, behind a backed-up frontend), and the
            # runner may open the next view meanwhile: starts, stops and opens take turns (view_lock), so a request
            # always applies to its own view. One for a view that isn't the current command's, or whose stream was
            # already stopped (a late request from a page that moved on), changes nothing: `stale` (a stale start
            # gets no generation, so that page measures nothing).
            with Handler.hub.view_lock:
                cur = Handler.hub.cmd
                if nonce and ((cur is not None and cur.get("nonce") != nonce) or nonce in Handler.hub.stopped):
                    return self.send_bytes(200, json.dumps({"stale": True}).encode(), "application/json")
                if path.endswith("live"):
                    out = Handler.hub.stream(True)
                else:
                    out = Handler.hub.stream(False)
                    Handler.hub.done_view()
                    Handler.hub.reset()
                    if nonce:
                        Handler.hub.stopped.add(nonce)
            return self.send_bytes(200, json.dumps(out).encode(), "application/json")
        if path == "/clarity/flush":
            # The runner, before the report: every line logged so far is on disk (`ok`), or why not. `seq` is the last
            # line's number the log must reach, `lost` the lines it can't have (report.py checks all three).
            w = Handler.hub.log_writer
            if w is None:
                return self.send_bytes(200, json.dumps({"ok": False, "error": "no log (--log)"}).encode(), "application/json")
            try:
                timeout = min(120.0, float(urllib.parse.parse_qs(url.query).get("timeout", ["30"])[0]))
            except ValueError:
                timeout = 30.0
            # The run is over: no stream may log after the count is taken (one still running is stopped and settled
            # first), and one flush at a time (view_lock).
            with Handler.hub.view_lock:
                Handler.hub.stream(False)
                seq = w.seq
                ok = w.flush(timeout)
            return self.send_bytes(200, json.dumps({"ok": ok, "seq": seq, "lost": w.lost}).encode(), "application/json")
        if path == "/clarity/time":
            # The fake's monotonic clock, for the harness to tie its own clock to (round trips).
            return self.send_bytes(200, json.dumps({"ms": round(time.monotonic() * 1000, 3)}).encode(), "application/json")
        if path == "/clarity/open":
            # The runner (perfrun.py) opens the next reference view: the harness, already running in
            # the loaded frontend, picks it up from /clarity/next and navigates there.
            q = {k: v[0] for k, v in urllib.parse.parse_qs(url.query).items()}
            ok = (q.get("view") in D.VIEWS and re.fullmatch(r"[0-9a-f]{4,32}", q.get("nonce", ""))
                  and all(re.fullmatch(r"[0-9.]{1,12}", q.get(k, "0")) for k in ("run", "taps", "swipes", "dialogs", "vsync", "warmup")))
            if not ok:
                return self.send_bytes(400, b"bad command", "text/plain")
            with Handler.hub.view_lock:     # after a stop still running (its settle and reset), never during it
                # A view whose stop hasn't come (or will come late) doesn't stream into this one: its stream stops and
                # settles here, before the reset, and its own late stop or start is stale.
                prev = Handler.hub.cmd
                if Handler.hub._stream is not None:
                    Handler.hub.stream(False)
                if prev and prev.get("nonce"):
                    Handler.hub.stopped.add(prev["nonce"])
                Handler.hub.reset()          # a no-op unless something changed after the last view
                Handler.hub.open_view(q)
            return self.send_bytes(204, b"", "text/plain")
        if path.startswith("/api/hls/"):
            return self.hls(path)
        if path.startswith("/api/camera_proxy_stream/"):
            return self.mjpeg(urllib.parse.unquote(path[len("/api/camera_proxy_stream/"):]))
        if path == "/clarity/cameras":
            return self.send_bytes(200, json.dumps(Handler.hub.cameras()).encode(), "application/json")
        if path == "/clarity/lovelace_updated":
            # A dashboard's config changed (HA's lovelace_updated): the frontend fetches it again.
            q = urllib.parse.parse_qs(url.query)
            Handler.hub.fire("lovelace_updated", {"url_path": q.get("url_path", [None])[0], "mode": "storage"})
            return self.send_bytes(204, b"", "text/plain")
        if path.startswith("/api/camera_proxy/"):
            # The camera's still (the card's poster): the home's own if it has one, else a generated picture.
            still = D.asset(f"still-{path[len('/api/camera_proxy/'):]}.png") or D.asset("picture-0.png")
            return self.send_bytes(200, still[1], still[0])
        if path == "/clarity/cancel":
            # The runner, before each restart: a view that was cut short leaves no command, no stream
            # and no changed state behind, as /clarity/still would have.
            with Handler.hub.view_lock:
                restart = urllib.parse.parse_qs(url.query).get("restart", [""])[0]
                Handler.hub.restart = restart if re.fullmatch("[0-9a-f]{16}", restart) else ""
                prev = Handler.hub.cmd
                Handler.hub.done_view()
                Handler.hub.stream(False)
                Handler.hub.reset()
                if prev and prev.get("nonce"):
                    Handler.hub.stopped.add(prev["nonce"])
            return self.send_bytes(204, b"", "text/plain")
        if path == "/clarity/next":
            after = urllib.parse.parse_qs(url.query).get("after", [""])[0]
            cmd = Handler.hub.next_cmd(after, 20)
            try:
                if cmd is None:
                    return self.send_bytes(204, b"", "text/plain")
                return self.send_bytes(200, json.dumps(cmd).encode(), "application/json")
            except (BrokenPipeError, ConnectionResetError):
                return None                  # that page is gone; the command stays for the live one
        if path.startswith("/clarity/page/"):
            # The animation test page (detail), from tools/perf/page.
            base = os.path.realpath(os.path.join(HERE, "page"))
            full = os.path.realpath(os.path.join(base, path[len("/clarity/page/"):]))
            if not full.startswith(base + os.sep) or not os.path.isfile(full):
                return self.send_bytes(404, b"", "text/plain")
            with open(full, "rb") as f:
                body = f.read()
            ctype = mimetypes.guess_type(full)[0] or "application/octet-stream"
            return self.send_bytes(200, body, "application/javascript" if full.endswith(".js") else ctype)
        if path.startswith("/clarity/"):
            name = path[len("/clarity/"):]
            if name.startswith("harness"):
                # Only the current harness, at its hashed URL; the old fixed URL is gone.
                name = "harness.js" if path == Handler.harness else ""
            body = D.asset(name)
            if body is None:
                return self.send_bytes(404, b"", "text/plain")
            # The pictures are cached as a dashboard's images are; the harness never is, so a changed
            # test never meets an old copy on the panel.
            cache = "public, max-age=31536000" if path.endswith(".png") else "no-store"
            return self.send_bytes(200, body[1], body[0], cache=cache)
        if path.startswith(("/frontend_latest/", "/frontend_es5/", "/static/")) or path in ("/service_worker.js", "/sw-modern.js", "/sw-legacy.js"):
            return self.static(path)
        if path.startswith(("/local/", "/hacsfiles/")):
            # HA serves /local/ from its config's www folder and HACS /hacsfiles/ from its own: a file the home
            # doesn't serve (its http_get above) is a 404 there, never the app shell. A 200 page for a missing file
            # made Vitro take Bubble Card's absent modules file as present (tablet Vitro run 3, 2026-11-26).
            return self.send_bytes(404, b"", "text/plain")
        # Every other path is a frontend route (a dashboard, a view): the app shell, as HA serves it.
        index = Handler.index
        restart = Handler.hub.restart
        if restart and path.startswith("/clarity-ref/"):
            # Bind the challenge to this document. A previous page could still fetch a new script.
            index = index.replace(b"<head><script ", f'<head><script data-restart="{restart}" '.encode(), 1)
        return self.send_bytes(200, index, "text/html; charset=utf-8")

    def hls(self, path):
        """The stream integration's HLS, live: a master playlist, then a sliding window of the last
        windowSegments whole segments of a loop made by camera.py (EXT-X-DISCONTINUITY where it wraps)."""
        m = re.fullmatch(r"/api/hls/(clarity\d{6})/(master_playlist\.m3u8|playlist\.m3u8|init\.mp4|segment/(\d{1,7})\.m4s)", path)
        st = m and getattr(Handler.hub, "cam_streams", {}).get(m.group(1))
        if not st:
            return self.send_bytes(404, b"", "text/plain")
        cfg, prof = D.TIERS["CAMERA"], camera.PROFILES[st["profile"]]
        # A home may play a video of its own for a camera (the parity harness's still: fakehome.camera_video), as
        # (segments in its loop, its folder(), its size "WxH" or None for the profile's); else camera.py's loop. The
        # folder is asked only for a segment.
        own = getattr(D, "camera_video", None)
        loop, folder, size = (own(st["camera"], st["profile"]) if own else
                              (camera.segments(st["profile"]), lambda: os.path.join(camera.root(), st["profile"]), None))
        name = m.group(2)
        # The stream's codec: a home's own video may name another (the parity harness's VP9 rendition, #2943).
        codecs = getattr(D, "camera_codecs", None)
        codec = (codecs(st["camera"]) if codecs else None) or "avc1.4d401f"
        Handler.hub.hls_fetch(m.group(1), st["camera"], name, codec)
        if name == "master_playlist.m3u8":
            # As HA's HlsMasterPlaylistView: only once the stream has made two segments (it waits).
            due = st["t0"] + cfg.get("masterAfterSegments", 0) * cfg["segmentS"]
            time.sleep(max(0.0, min(10.0, due - time.monotonic())))
            w, h = (size or prof["size"]).split("x")
            body = (f"#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH={int(prof['bitrate'][:-1]) * 1000},CODECS=\"{codec}\","
                    f"RESOLUTION={w}x{h},FRAME-RATE={cfg['fps']}\nplaylist.m3u8\n")
            return self.send_bytes(200, body.encode(), "application/vnd.apple.mpegurl")
        if name == "playlist.m3u8":
            done = int((time.monotonic() - st["t0"]) // cfg["segmentS"])          # whole segments so far
            first = max(0, done - cfg["windowSegments"])
            lines = ["#EXTM3U", "#EXT-X-VERSION:7", f"#EXT-X-TARGETDURATION:{cfg['segmentS']}",
                     f"#EXT-X-MEDIA-SEQUENCE:{first}", f"#EXT-X-DISCONTINUITY-SEQUENCE:{first // loop}",
                     '#EXT-X-MAP:URI="init.mp4"']
            for n in range(first, done):
                if n % loop == 0 and n > first:
                    lines += ["#EXT-X-DISCONTINUITY", '#EXT-X-MAP:URI="init.mp4"']
                lines += [f"#EXTINF:{cfg['segmentS']:.6f},", f"segment/{n}.m4s"]
            return self.send_bytes(200, ("\n".join(lines) + "\n").encode(), "application/vnd.apple.mpegurl")
        try:
            d = folder()
        except camera.Unavailable as e:
            # No ffmpeg (only the fake runs; run.sh checks first): say why, don't end the request thread.
            Handler.hub.record({"t": time.time(), "camera_error": str(e)})
            return self.send_bytes(500, str(e).encode(), "text/plain")
        f = "init.mp4" if name == "init.mp4" else f"seg{int(m.group(3)) % loop:03d}.m4s"
        if name != "init.mp4" and int(m.group(3)) >= int((time.monotonic() - st["t0"]) // cfg["segmentS"]):
            return self.send_bytes(404, b"", "text/plain")                        # not made yet
        with open(os.path.join(d, f), "rb") as fh:
            return self.send_bytes(200, fh.read(), "video/mp4" if f.endswith(".mp4") else "video/iso.segment")

    def mjpeg(self, cam):
        """HA's camera_proxy_stream: the camera as multipart JPEG pictures at its frame rate, for as long
        as the client reads (camera.mjpeg_frames, decoded from the same segments). The fake checks no
        token, as its sign-in accepts anyone. A home may send pictures of its own for a camera (the parity
        harness's still: fakehome.camera_mjpeg), as (their type, the pictures, pictures a second), and how many it
        opens with at once, if more than one."""
        own = getattr(D, "camera_mjpeg", None)
        mine = own and own(cam)
        opening = 1
        if mine:
            ctype, frames, fps = mine[:3]
            opening = mine[3] if len(mine) > 3 else 1
        else:
            prof = getattr(D, "CAMERA_PROFILES", {}).get(cam)
            if not prof:
                return self.send_bytes(404, b"", "text/plain")
            try:
                frames = camera.mjpeg_frames(prof)
            except camera.Unavailable as e:
                Handler.hub.record({"t": time.time(), "camera_error": str(e)})
                return self.send_bytes(500, str(e).encode(), "text/plain")
            ctype, fps = "image/jpeg", camera.FPS
        self.send_response(200)
        self.send_header("Content-Type", "multipart/x-mixed-replace;boundary=frame")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Connection", "close")
        self.end_headers()
        self.close_connection = True
        if self.command == "HEAD":
            return
        n = Handler.hub.mjpeg_open(cam)
        try:
            t0, k = time.monotonic(), 0
            while True:
                part = frames[k % len(frames)]
                self.wfile.write(b"--frame\r\nContent-Type: %s\r\nContent-Length: %d\r\n\r\n" % (ctype.encode(), len(part)) + part + b"\r\n")
                self.wfile.flush()
                k += 1
                Handler.hub.mjpeg_frame(n)
                if k < opening:
                    continue
                time.sleep(max(0.0, t0 + (k - opening + 1) / fps - time.monotonic()))
        except OSError:
            pass                        # the client went (BrokenPipe, reset): the stream ends with it
        finally:
            Handler.hub.mjpeg_close(n)

    def static(self, path):
        full = os.path.realpath(os.path.join(Handler.front, path.lstrip("/")))
        if Path(Handler.front) not in Path(full).parents or not os.path.isfile(full):
            return self.send_bytes(404, b"", "text/plain")
        with open(full, "rb") as f:
            body = f.read()
        ctype = mimetypes.guess_type(full)[0] or "application/octet-stream"
        if ctype == "text/javascript" or full.endswith(".js"):
            ctype = "application/javascript"
        # HA caches its hashed build files for a year (homeassistant/components/frontend), so a
        # panel loads them from its cache after the first time, as in real use.
        cache = "public, max-age=31536000" if path.startswith(("/frontend_", "/static/")) else "no-cache"
        return self.send_bytes(200, body, ctype, cache=cache)

    def do_POST(self):
        url = urllib.parse.urlsplit(self.path)
        n = int(self.headers.get("Content-Length") or 0)
        raw = self.rfile.read(n) if n else b""
        own = getattr(D, "http_post", None)
        hit = own and own(url.path, raw)
        if hit:
            return self.send_bytes(*hit)
        body = urllib.parse.parse_qs(raw.decode()) if raw else {}
        if url.path == "/auth/token":
            tok = {"access_token": "clarity-access", "token_type": "Bearer", "expires_in": 86400 * 365}
            if (body.get("grant_type") or [""])[0] == "authorization_code":
                tok["refresh_token"] = "clarity-refresh"
            return self.send_bytes(200, json.dumps(tok).encode(), "application/json")
        if url.path == "/auth/revoke":
            return self.send_bytes(200, b"", "text/plain")
        return self.send_bytes(404, b"", "text/plain")

    def websocket(self):
        key = self.headers.get("Sec-WebSocket-Key")
        if not key:
            return self.send_bytes(400, b"", "text/plain")
        # A home may hold websockets off for a while: HA restarting (tools/vitro-camera-e2e/home.py's drop).
        refused = getattr(D, "ws_refused", None)
        if refused and refused():
            return self.send_bytes(503, b"", "text/plain")
        # Websockets not signed in yet, at most PREAUTH_MAX (Conn): one more is refused as HA refuses when it's busy.
        if not _preauth.acquire(blocking=False):
            Handler.hub.record({"t": time.time(), "ws_refused": "preauth", "max": PREAUTH_MAX})
            self.close_connection = True
            return self.send_bytes(503, b"", "text/plain", extra={"Connection": "close"})
        conn = Conn(Handler.hub, self.connection)
        conn.preauth = True
        try:
            self.upgrade(key, conn)
        finally:
            conn.release_preauth()
        self.close_connection = True

    def upgrade(self, key, conn):
        self.send_response(101)
        self.send_header("Upgrade", "websocket")
        self.send_header("Connection", "Upgrade")
        self.send_header("Sec-WebSocket-Accept", ws_accept(key))
        self.end_headers()
        self.wfile.flush()
        self.connection.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        try:
            conn.run()
        except (ConnectionError, OSError, ValueError):
            pass
        finally:
            conn.close()


def render_index(front, harness_url):
    """HA core's index.html, rendered as HA renders it (homeassistant/components/frontend), with one
    addition: Clarity's harness as the first script, so it sees the websocket from the start."""
    with open(os.path.join(front, "index.html")) as f:
        html = f.read()
    html = html.replace("{{ theme_color }}", "#03a9f4")
    html = re.sub(r"{%-? for extra_module in extra_modules -?%}.*?{%-? endfor -?%}", "", html, flags=re.S)
    html = re.sub(r"{%-? for extra_script in extra_js_es5 -?%}.*?{%-? endfor -?%}", "", html, flags=re.S)
    if harness_url:
        html = html.replace("<head>", f'<head><script src="{harness_url}"></script>', 1)
    if "{{" in html or "{%" in html:
        raise SystemExit("index.html has template tags fakeha.py doesn't know; the frontend changed")
    return html.encode()


def harness_url():
    """The harness's URL names a hash of its content. A panel that cached an older harness (before
    2026-11-13 it was served at a fixed URL with a year's max-age) never asks for that URL again, so
    it can't run an old harness with a new runner."""
    return f"/clarity/harness-{hashlib.sha256(D.asset('harness.js')[1]).hexdigest()[:16]}.js"


def serve(port, log_path=None, harness=True, turn_port=None, transport="adb", home=None, bind="127.0.0.1"):
    """turn_port: where the WebRTC relay listens (0: any free port; None: port + 1). The panel reaches
    it through adb reverse, as it reaches `port`. `home`: a module like dashboards.py to serve instead
    of Clarity's (tools/showcase/home.py); the WebRTC peer serves Clarity's cameras only. `bind`: the one
    address the HTTP server listens on, loopback unless the panel reaches it over the LAN (run.sh --ha-transport).
    A home with a `frontend_root()` serves that frontend build instead of Clarity's pin (the parity harness's)."""
    global D
    D = home or CLARITY
    front = getattr(D, "frontend_root", hafrontend.root)()
    Handler.front = os.path.realpath(front)
    Handler.harness = harness_url()
    Handler.index = render_index(front, Handler.harness if harness else None)
    Handler.hub = hub = Hub(open(log_path, "a") if log_path else None)
    threading.Thread(target=hub.ws_seconds, daemon=True).start()
    # Before the WebRTC peer's warm-up, which would share the GIL with them (dashboards.draw_pictures).
    if D is CLARITY:
        D.draw_pictures()
    # A home with Clarity's cameras (its CAMERA_PROFILES; WEBRTC_CAMERAS = True) gets the peer too.
    if webrtc.available() and (D is CLARITY or getattr(D, "WEBRTC_CAMERAS", False)):
        hub.webrtc = webrtc.WebRTC((port + 1 if port else 0) if turn_port is None else turn_port, camera.annexb,
                                   camera.FPS, record=hub.record, transport=transport,
                                   preload=sorted(set(D.CAMERA_PROFILES.values())))
        hub.turn_port = hub.webrtc.turn_port
        hub.webrtc.doorbells = set(getattr(D, "WEBRTC_DOORBELLS", {}))
        hub.webrtc.with_sound = set(getattr(D, "WEBRTC_WITH_SOUND", ()))
        hub.record({"t": time.time(), "webrtc_transport": transport, "media": hub.webrtc.addr})
    # The frontend fetches dozens of modules at once; the default backlog (5) resets connections.
    ThreadingHTTPServer.request_queue_size = 256
    srv = ThreadingHTTPServer((bind, port), Handler)
    srv.daemon_threads = True
    return srv


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--port", type=int, default=8089)
    ap.add_argument("--log", help="append every websocket command to this file (JSON lines)")
    ap.add_argument("--no-harness", action="store_true", help="serve HA's index.html without Clarity's harness")
    ap.add_argument("--head", choices=("standard", "compact"), default="standard", help="reference dashboard first screen")
    ap.add_argument("--turn-port", type=int, help="the WebRTC relay's port (default: --port + 1)")
    ap.add_argument("--webrtc-transport", default="adb", choices=webrtc.TRANSPORTS,
                    help="adb (the test's); lan-turn and lan-udp are diagnostics for a panel on this network")
    ap.add_argument("--bind", default="127.0.0.1",
                    help="the one address to listen on: 127.0.0.1 (adb reverse), or this computer's LAN address "
                         "(run.sh --ha-transport lan); never every address")
    a = ap.parse_args()
    if a.bind in ("", "0.0.0.0", "::"):
        ap.error("--bind takes one address, never every address")
    D.COMPACT = a.head == "compact"
    srv = serve(a.port, a.log, not a.no_harness, a.turn_port, a.webrtc_transport, bind=a.bind)
    w = Handler.hub.webrtc
    # The run's directory keeps this log: a LAN address isn't written in it (run.sh --ha-transport lan).
    where = f"http://{a.bind}:{a.port}" if a.bind.startswith("127.") else f"this computer's LAN address, port {a.port}"
    turn = (f"WebRTC over {w.transport}, relay on {w.addr if w.transport == 'lan-turn' else '127.0.0.1'}:{Handler.hub.turn_port}, "
            f"media on {w.addr}" if w
            else "no WebRTC (aiortc isn't here: tools/perf/webrtc-requirements.txt)")
    # What it serves: Clarity's pin, or the stub GW_PERF_FRONTEND points at instead (never labelled as the pin).
    frontend = f"unpinned ({os.environ['GW_PERF_FRONTEND']})" if os.environ.get("GW_PERF_FRONTEND") else hafrontend.VERSION
    print(f"fake Home Assistant {HA_VERSION}, frontend {frontend}, on {where}; {turn}", flush=True)
    # run.sh ends the fake with a kill (SIGTERM): the log's queued lines are written before it exits.
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    try:
        srv.serve_forever()
    finally:
        if Handler.hub.log_writer and not Handler.hub.log_writer.flush(2):
            print("fakeha: the log hadn't caught up when the fake stopped (LogWriter)", file=sys.stderr, flush=True)


if __name__ == "__main__":
    main()
