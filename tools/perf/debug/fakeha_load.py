#!/usr/bin/env python3
"""How late the fake Home Assistant (fakeha.py) sends its live changes under load (MIT).

Debugging only: no device, no network beyond 127.0.0.1. It starts the fake in a child process on a free
port (its log in a temporary folder it deletes), runs one live stream (/clarity/live) for --seconds,
and loads the fake the way a run can while it streams:

  --slow-clients N   N more websockets subscribed to every entity that read slowly (a small receive
                     buffer, 40 KB/s) and ask for every state (get_states) every 4 s, as a page whose
                     connection is backed up does
  --http-threads N   N threads fetching the app shell, a picture, /clarity/time and /clarity/cameras
  --history-every S  the panel's websocket asks for 50 entities' history every S seconds (a More Info dialog)
  --disk-stall-ms MS the fake's log flush stalls MS once every --disk-stall-every-s (a slow log volume: a
                     virus scan, WSL's /mnt/c), injected in the child only

It prints how late the fake says it sent each change (late_ms in its log, what report.py checks against
200 ms) and how late each change reached the panel's websocket from its fixed time (both on this
computer's monotonic clock), as counts and percentiles. Nothing in the grading path reads it.

  tools/perf/debug/fakeha_load.py [--seconds 60] [--slow-clients 1] [--http-threads 8] [--history-every 2]
                                  [--disk-stall-ms 400 --disk-stall-every-s 5] [--json out.json] [--keep-log fakeha.jsonl]
"""
import argparse
import base64
import json
import os
import re
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request

PERF = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
STUB = os.path.join(PERF, "test", "stub_frontend")


# ---- the child: the fake, with a log volume that stalls

class StallingLog:
    """A log file whose flush stalls `ms` once every `every_s` seconds, as a slow volume's does."""

    def __init__(self, f, ms, every_s):
        self.f, self.ms, self.every, self.last = f, ms, every_s, time.monotonic()

    def write(self, s):
        return self.f.write(s)

    def flush(self):
        self.f.flush()
        if self.ms and time.monotonic() - self.last >= self.every:
            self.last = time.monotonic()
            time.sleep(self.ms / 1000)

    def close(self):
        self.f.close()


def child(a):
    sys.path.insert(0, PERF)
    import fakeha
    srv = fakeha.serve(a.port, a.log, turn_port=0)
    hub = fakeha.Handler.hub
    # The writer may be a thread of the fake's own (it holds the file), or record() may write it itself.
    owner = getattr(hub, "log_writer", None) or hub
    owner.log = StallingLog(owner.log, a.disk_stall_ms, a.disk_stall_every_s)
    print("ready", flush=True)
    srv.serve_forever()


# ---- the parent: the clients

class WS:
    def __init__(self, port, rcvbuf=None):
        self.sock = socket.socket()
        if rcvbuf:
            self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, rcvbuf)
        self.sock.connect(("127.0.0.1", port))
        key = base64.b64encode(os.urandom(16)).decode()
        self.sock.sendall((f"GET /api/websocket HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                           f"Sec-WebSocket-Key: {key}\r\nSec-WebSocket-Version: 13\r\n\r\n").encode())
        head = b""
        while b"\r\n\r\n" not in head:
            head += self.sock.recv(1)
        self.n = 0
        self.lock = threading.Lock()
        self.read()                                             # auth_required
        self.send({"type": "auth", "access_token": "clarity-access"})
        self.read()                                             # auth_ok

    def send(self, obj):
        with self.lock:
            if "type" in obj and obj["type"] != "auth":
                self.n += 1
                obj = dict(obj, id=self.n)
            data = json.dumps(obj).encode()
            mask, n = os.urandom(4), len(data)
            head = bytes([0x81]) + (bytes([0x80 | n]) if n < 126 else bytes([0x80 | 126]) + struct.pack(">H", n))
            self.sock.sendall(head + mask + bytes(b ^ mask[i % 4] for i, b in enumerate(data)))

    def recv_exact(self, n, pace=None):
        buf = b""
        while len(buf) < n:
            chunk = self.sock.recv(min(n - len(buf), pace or 1 << 20))
            if not chunk:
                raise ConnectionError("closed")
            buf += chunk
            if pace:
                time.sleep(pace / 40960)                        # 40 KB/s
        return buf

    def read(self, pace=None):
        h = self.recv_exact(2, pace)
        n = h[1] & 0x7F
        if n == 126:
            n = struct.unpack(">H", self.recv_exact(2, pace))[0]
        elif n == 127:
            n = struct.unpack(">Q", self.recv_exact(8, pace))[0]
        return json.loads(self.recv_exact(n, pace))


def pct(xs, p):
    xs = sorted(xs)
    return xs[min(len(xs) - 1, int(round(p / 100 * (len(xs) - 1))))] if xs else None


def dist(xs):
    return {"n": len(xs), "p50": pct(xs, 50), "p95": pct(xs, 95), "p99": pct(xs, 99), "max": max(xs) if xs else None,
            "over_29": sum(x > 29 for x in xs), "over_100": sum(x > 100 for x in xs), "over_200": sum(x > 200 for x in xs)}


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--seconds", type=float, default=60)
    ap.add_argument("--slow-clients", type=int, default=0)
    ap.add_argument("--http-threads", type=int, default=0)
    ap.add_argument("--history-every", type=float, default=0)
    ap.add_argument("--disk-stall-ms", type=float, default=0)
    ap.add_argument("--disk-stall-every-s", type=float, default=5)
    ap.add_argument("--json", help="write the summary here too")
    ap.add_argument("--keep-log", help="copy the fake's log (fakeha.jsonl) here")
    ap.add_argument("--child", action="store_true", help=argparse.SUPPRESS)
    ap.add_argument("--port", type=int, default=0, help=argparse.SUPPRESS)
    ap.add_argument("--log", help=argparse.SUPPRESS)
    a = ap.parse_args()
    if a.child:
        return child(a)

    tmp = tempfile.mkdtemp(prefix="fakeha-load-")
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    log = os.path.join(tmp, "fakeha.jsonl")
    env = dict(os.environ, GW_PERF_FRONTEND=os.environ.get("GW_PERF_FRONTEND", STUB))
    proc = subprocess.Popen([sys.executable, os.path.abspath(__file__), "--child", "--port", str(port), "--log", log,
                             "--disk-stall-ms", str(a.disk_stall_ms), "--disk-stall-every-s", str(a.disk_stall_every_s)],
                            stdout=subprocess.PIPE, env=env, text=True)
    stop = threading.Event()
    try:
        assert proc.stdout.readline().strip() == "ready"
        base = f"http://127.0.0.1:{port}"

        def get(path):
            with urllib.request.urlopen(base + path, timeout=30) as r:
                return r.read()

        panel = WS(port)
        panel.send({"type": "subscribe_entities"})
        arrivals = []                                           # (kind, gen, k, monotonic arrival)

        def panel_reader():
            while not stop.is_set():
                try:
                    m = panel.read()
                except (OSError, ConnectionError):
                    return
                t = time.monotonic()
                for d in ((m.get("event") or {}).get("c") or {}).values():
                    slot = re.fullmatch(r"01JC1ARITY([SF])(\d{5})(\d{6})(\d{4})", d.get("+", {}).get("c", ""))
                    if slot:                                    # a stream's change, not a reset's
                        arrivals.append((slot[1], int(slot[2]), int(slot[3]), t))
        threading.Thread(target=panel_reader, daemon=True).start()

        def slow_client():
            try:
                ws = WS(port, rcvbuf=4096)
                ws.send({"type": "subscribe_entities"})
                last = 0
                while not stop.is_set():
                    if time.monotonic() - last > 4:
                        ws.send({"type": "get_states"})
                        last = time.monotonic()
                    ws.read(pace=2048)
            except (OSError, ConnectionError):
                pass
        for _ in range(a.slow_clients):
            threading.Thread(target=slow_client, daemon=True).start()

        def http_load(i):
            paths = ["/", "/clarity/picture-1.png", "/clarity/time", "/clarity/cameras", "/lovelace/0"]
            while not stop.is_set():
                try:
                    get(paths[i % len(paths)])
                except OSError:
                    pass
                i += 1
        for i in range(a.http_threads):
            threading.Thread(target=http_load, args=(i,), daemon=True).start()

        def history():
            sys.path.insert(0, PERF)
            import dashboards as D
            ids = sorted(D.states())[:50]
            while not stop.wait(a.history_every):
                panel.send({"type": "history/stream", "entity_ids": ids, "start_time": "2026-12-01T00:00:00Z"})
        if a.history_every:
            threading.Thread(target=history, daemon=True).start()

        time.sleep(1)
        live = json.loads(get("/clarity/live?nonce=load"))
        start = live["start_ms"] / 1000
        time.sleep(a.seconds)
        get("/clarity/still?nonce=load")
        stop.set()
        time.sleep(0.5)
    finally:
        stop.set()
        proc.terminate()
        proc.wait(10)

    sys.path.insert(0, PERF)
    import dashboards as D
    every, flip = 1 / D.TIERS["LIVE"]["updatesPerS"], D.TIERS["LIVE"]["flipEveryMs"] / 1000
    late, kinds = [], {}
    with open(log) as f:
        for line in f:
            e = json.loads(line)
            if "stream" in e and "late_ms" in e:
                late.append(e["late_ms"])
                kinds[e["stream"]] = kinds.get(e["stream"], 0) + 1
    if a.keep_log:
        shutil.copy(log, a.keep_log)
    shutil.rmtree(tmp, ignore_errors=True)
    arrived = [round((t - (start + k * (every if kind == "S" else flip))) * 1000, 1)
               for kind, gen, k, t in arrivals if gen == live["gen"]]
    out = {"load": {k: getattr(a, k) for k in ("seconds", "slow_clients", "http_threads", "history_every",
                                                "disk_stall_ms", "disk_stall_every_s")},
           "sent": kinds, "late_ms": dist(late), "arrival_late_ms": dist(arrived)}
    print(json.dumps(out, indent=1))
    if a.json:
        with open(a.json, "w") as f:
            json.dump(out, f, indent=1)


if __name__ == "__main__":
    main()
