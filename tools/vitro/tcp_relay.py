#!/usr/bin/env python3
"""A loopback TCP relay for device runs (MIT): what it touches is two loopback sockets per connection, nothing else.

It listens on a loopback address and pipes each connection to another loopback address, both ways. Its one job is
to put a fake Home Assistant served in WSL (behind wslrelay) where an Android emulator started by Windows can reach
it: the emulator's host alias (10.0.2.2) reaches Windows' loopback, but not WSL's, and `adb reverse` from Windows'
adb doesn't reach WSL either. wslrelay drops a connection whose client half-closes it, so the relay never passes a
client's end-of-stream upstream. After that end-of-stream the relay can't tell a half-close from a client that has
gone, so it keeps the upstream side while the upstream still answers, and closes both once it has been quiet for
IDLE_AFTER_EOF seconds. A client whose connection fails (a reset) is gone: both sides close at once.

Runs with any Python 3.8+ (the standard library only), on Windows or Linux:

  py tools\\vitro\\tcp_relay.py --listen 127.0.0.1:8093 --to 127.0.0.1:8091

With --check-path PATH it first asks its upstream for PATH and starts only on a 200 whose body is PATH itself, so a
relay can't stand in front of some other server on that port (a single-page app answers every path with a 200). It prints one line once it listens ("tcp_relay: <listen> -> <to>"). When it stops
it ends every session it still relays, so a stopped relay leaves nothing open. showcase_ha.py --avd-relay starts it
on the Windows side with a check path only that fake answers, waits for that line, and stops it with the fake (#2867).
"""
import argparse
import asyncio
import ipaddress
import socket
import sys
import threading

CHUNK = 65536
IDLE_AFTER_EOF = 30.0
CHECK_SECONDS = 5.0


class UpstreamMismatch(Exception):
    """The upstream isn't the server the relay was started for."""


def loopback(spec):
    """`host:port` → (host, port), for a loopback host only."""
    host, sep, port = spec.rpartition(":")
    if not sep or not port.isdigit():
        raise argparse.ArgumentTypeError(f"{spec!r}: expected host:port")
    host = host.strip("[]")
    try:
        ok = host == "localhost" or ipaddress.ip_address(host).is_loopback
    except ValueError:
        ok = False
    if not ok:
        raise argparse.ArgumentTypeError(f"{spec!r}: only a loopback address (127.0.0.1, ::1, localhost)")
    return host, int(port)


async def _pipe(reader, writer, seen=None):
    """Copies until end-of-stream ("eof") or a failure ("error"). Never closes `writer`: a half-close stays here."""
    loop = asyncio.get_running_loop()
    try:
        while True:
            data = await reader.read(CHUNK)
            if not data:
                return "eof"
            writer.write(data)
            await writer.drain()
            if seen is not None:
                seen[0] = loop.time()
    except (ConnectionError, OSError):
        return "error"


async def _relay(client_reader, client_writer, to, idle_after_eof):
    try:
        up_reader, up_writer = await asyncio.open_connection(*to)
    except OSError:
        client_writer.close()       # the upstream is down: the client sees the connection end, never a hang
        return
    loop = asyncio.get_running_loop()
    seen = [loop.time()]
    down = asyncio.ensure_future(_pipe(up_reader, client_writer, seen))
    up = asyncio.ensure_future(_pipe(client_reader, up_writer))
    try:
        await asyncio.wait({down, up}, return_when=asyncio.FIRST_COMPLETED)
        # The client's end-of-stream: a half-close waiting for its reply, or a client that has gone. Keep the upstream
        # while it answers; once it has been quiet for idle_after_eof since that end-of-stream or its last data, the
        # client is taken as gone. A client quiet before its request doesn't use up the wait for its reply.
        if not down.done() and up.result() == "eof":
            seen[0] = max(seen[0], loop.time())
        while not down.done() and up.result() == "eof":
            await asyncio.wait({down}, timeout=max(0.0, seen[0] + idle_after_eof - loop.time()))
            if loop.time() - seen[0] >= idle_after_eof:
                break
    except asyncio.CancelledError:
        # The relay is stopping: drop both sides now, even with data still queued for a client that isn't reading.
        up_writer.transport.abort()
        client_writer.transport.abort()
        raise
    finally:
        for task in (down, up):
            task.cancel()
        up_writer.close()
        client_writer.close()


async def _ask(to, path, seconds):
    """The upstream's whole answer to GET [path] (HTTP/1.0: it closes after it), or b"" for none."""
    try:
        reader, writer = await asyncio.wait_for(asyncio.open_connection(*to), seconds)
    except (OSError, asyncio.TimeoutError):
        return b""
    try:
        writer.write(f"GET {path} HTTP/1.0\r\nHost: {to[0]}:{to[1]}\r\n\r\n".encode())
        return await asyncio.wait_for(reader.read(), seconds)
    except (OSError, asyncio.TimeoutError):
        return b""
    finally:
        writer.close()


async def check_upstream(to, path, seconds=CHECK_SECONDS):
    """GET [path] from the upstream: a 200 that echoes [path] is the server the relay is for. Else UpstreamMismatch.

    No answer is asked again until [seconds] have passed: wslrelay can take a moment to forward a port WSL just bound.
    A wrong answer fails at once."""
    loop = asyncio.get_running_loop()
    deadline = loop.time() + seconds
    while True:
        reply = await _ask(to, path, max(0.1, deadline - loop.time()))
        if reply or loop.time() >= deadline:
            break
        await asyncio.sleep(0.25)
    head, _, body = reply.partition(b"\r\n\r\n")
    status = head.split(b"\r\n", 1)[0]
    if status.split(b" ")[1:2] != [b"200"] or body.strip() != path.encode():
        raise UpstreamMismatch(f"{to[0]}:{to[1]} isn't the server this relay was started for "
                               f"({status.decode('latin-1').strip() or 'no answer'})")


def listener(host, port):
    """The listening socket. On Windows SO_EXCLUSIVEADDRUSE: no other socket, a wildcard one included, can share it."""
    family = socket.AF_INET6 if ":" in host else socket.AF_INET
    sock = socket.socket(family, socket.SOCK_STREAM)
    try:
        if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
        sock.bind(("127.0.0.1" if host == "localhost" else host, port))
        sock.listen(100)
        sock.setblocking(False)
    except OSError:
        sock.close()
        raise
    return sock


async def serve(listen, to, ready=None, stop=None, idle_after_eof=IDLE_AFTER_EOF, check_path=None):
    """Relays until `stop` (an asyncio.Event) is set; `ready(port)` gets the bound port. Stopping ends every session."""
    if check_path:
        await check_upstream(to, check_path)
    sessions = set()

    async def session(r, w):
        task = asyncio.current_task()
        sessions.add(task)
        try:
            await _relay(r, w, to, idle_after_eof)
        finally:
            sessions.discard(task)
    srv = await asyncio.start_server(session, sock=listener(*listen))
    port = srv.sockets[0].getsockname()[1]
    print(f"tcp_relay: {listen[0]}:{port} -> {to[0]}:{to[1]}", flush=True)
    if ready:
        ready(port)
    stop = stop or asyncio.Event()
    try:
        await stop.wait()
    finally:
        srv.close()
        open_now = list(sessions)
        for task in open_now:
            task.cancel()
        await asyncio.gather(*open_now, return_exceptions=True)
        await srv.wait_closed()


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--listen", type=loopback, required=True, help="loopback host:port to listen on")
    ap.add_argument("--to", type=loopback, required=True, help="loopback host:port to relay to")
    ap.add_argument("--exit-on-stdin-eof", action="store_true",
                    help="stop when stdin ends: the parent closing its pipe, or dying, stops the relay too")
    ap.add_argument("--check-path", help="start only once the upstream answers GET PATH with a 200")
    a = ap.parse_args(argv)

    async def run():
        stop = asyncio.Event()
        loop = asyncio.get_running_loop()

        def wait_for_eof():
            sys.stdin.buffer.read()
            loop.call_soon_threadsafe(stop.set)

        def listening(_port):
            # Only once it listens: a bind that fails leaves no thread blocked on stdin behind it.
            if a.exit_on_stdin_eof:
                threading.Thread(target=wait_for_eof, daemon=True).start()
        await serve(a.listen, a.to, ready=listening, stop=stop, check_path=a.check_path)
    try:
        asyncio.run(run())
    except KeyboardInterrupt:
        pass
    except UpstreamMismatch as e:
        print(f"tcp_relay: {e}", file=sys.stderr, flush=True)
        sys.exit(3)
    except OSError as e:
        print(f"tcp_relay: can't listen on {a.listen[0]}:{a.listen[1]}: {e.strerror or e}", file=sys.stderr, flush=True)
        sys.exit(1)


if __name__ == "__main__":
    main()
