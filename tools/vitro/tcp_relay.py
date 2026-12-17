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

It prints one line once it listens ("tcp_relay: <listen> -> <to>"); showcase_ha.py --avd-relay starts it on the
Windows side, waits for that line, and stops it when the fake stops (#2867).
"""
import argparse
import asyncio
import ipaddress
import sys
import threading

CHUNK = 65536
IDLE_AFTER_EOF = 30.0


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
        # while it answers; once it has been quiet for idle_after_eof, the client is taken as gone.
        while not down.done() and up.result() == "eof":
            await asyncio.wait({down}, timeout=max(0.0, seen[0] + idle_after_eof - loop.time()))
            if loop.time() - seen[0] >= idle_after_eof:
                break
    finally:
        for task in (down, up):
            task.cancel()
        up_writer.close()
        client_writer.close()


async def serve(listen, to, ready=None, stop=None, idle_after_eof=IDLE_AFTER_EOF):
    """Relays until `stop` (an asyncio.Event) is set; `ready(port)` gets the bound port."""
    srv = await asyncio.start_server(lambda r, w: _relay(r, w, to, idle_after_eof), *listen)
    port = srv.sockets[0].getsockname()[1]
    print(f"tcp_relay: {listen[0]}:{port} -> {to[0]}:{to[1]}", flush=True)
    if ready:
        ready(port)
    stop = stop or asyncio.Event()
    async with srv:
        await stop.wait()


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--listen", type=loopback, required=True, help="loopback host:port to listen on")
    ap.add_argument("--to", type=loopback, required=True, help="loopback host:port to relay to")
    ap.add_argument("--exit-on-stdin-eof", action="store_true",
                    help="stop when stdin ends: the parent closing its pipe, or dying, stops the relay too")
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
        await serve(a.listen, a.to, ready=listening, stop=stop)
    try:
        asyncio.run(run())
    except KeyboardInterrupt:
        pass
    except OSError as e:
        print(f"tcp_relay: can't listen on {a.listen[0]}:{a.listen[1]}: {e.strerror or e}", file=sys.stderr, flush=True)
        sys.exit(1)


if __name__ == "__main__":
    main()
