#!/usr/bin/env python3
"""A loopback TCP relay for device runs (MIT): what it touches is two loopback sockets per connection, nothing else.

It listens on a loopback address and pipes each connection to another loopback address, both ways. Its one job is
to put a fake Home Assistant served in WSL (behind wslrelay) where an Android emulator started by Windows can reach
it: the emulator's host alias (10.0.2.2) reaches Windows' loopback, but not WSL's, and `adb reverse` from Windows'
adb doesn't reach WSL either. wslrelay drops a connection whose client half-closes it, so the relay never passes a
client's end-of-stream upstream: the upstream side closes only when the upstream ends, or when the client is gone.

Runs with any Python 3.8+ (the standard library only), on Windows or Linux:

  py tools\\vitro\\tcp_relay.py --listen 127.0.0.1:8093 --to 127.0.0.1:8091

showcase_ha.py --avd-relay starts it on the Windows side for you, and stops it when the fake stops (#2867).
"""
import argparse
import asyncio
import ipaddress
import sys
import threading

CHUNK = 65536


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


async def _pipe(reader, writer, close_after):
    """Copy until end-of-stream. Only the upstream's end closes the other side: a client's half-close stays here."""
    try:
        while True:
            data = await reader.read(CHUNK)
            if not data:
                break
            writer.write(data)
            await writer.drain()
    except (ConnectionError, OSError):
        pass
    finally:
        if close_after:
            writer.close()


async def _relay(client_reader, client_writer, to):
    try:
        up_reader, up_writer = await asyncio.open_connection(*to)
    except OSError:
        client_writer.close()       # the upstream is down: the client sees the connection end, never a hang
        return
    down = asyncio.ensure_future(_pipe(up_reader, client_writer, close_after=True))
    up = asyncio.ensure_future(_pipe(client_reader, up_writer, close_after=False))
    await down                      # the upstream ended, or the client is gone (a write to it failed)
    up.cancel()
    up_writer.close()


async def serve(listen, to, ready=None, stop=None):
    """Relays until `stop` (an asyncio.Event) is set; `ready(port)` gets the bound port."""
    srv = await asyncio.start_server(lambda r, w: _relay(r, w, to), *listen)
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
        if a.exit_on_stdin_eof:
            loop = asyncio.get_running_loop()

            def wait_for_eof():
                sys.stdin.buffer.read()
                loop.call_soon_threadsafe(stop.set)
            threading.Thread(target=wait_for_eof, daemon=True).start()
        await serve(a.listen, a.to, stop=stop)
    try:
        asyncio.run(run())
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
