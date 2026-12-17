"""tcp_relay.py: the loopback relay device runs put between a Windows emulator and a fake HA in WSL (#2867).

  python3 -m unittest tools/vitro/test_tcp_relay.py
"""
import argparse
import asyncio
import os
import socket
import subprocess
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import tcp_relay as R  # noqa: E402

LOOP = "127.0.0.1"


def free_port():
    """A loopback port nothing listens on."""
    with socket.socket() as s:
        s.bind((LOOP, 0))
        return s.getsockname()[1]


class RelayTest(unittest.IsolatedAsyncioTestCase):
    async def relay_to(self, port):
        """A relay in front of LOOP:port; returns the relay's own port."""
        stop, bound = asyncio.Event(), asyncio.get_running_loop().create_future()
        task = asyncio.ensure_future(R.serve((LOOP, 0), (LOOP, port), ready=bound.set_result, stop=stop))
        self.addAsyncCleanup(self.finish, task, stop)
        return await asyncio.wait_for(bound, 5)

    @staticmethod
    async def finish(task, stop):
        stop.set()
        await asyncio.wait_for(task, 5)

    async def upstream(self, handler):
        srv = await asyncio.start_server(handler, LOOP, 0)
        self.addAsyncCleanup(self.close_server, srv)
        return srv.sockets[0].getsockname()[1]

    @staticmethod
    async def close_server(srv):
        srv.close()
        await srv.wait_closed()

    async def test_bytes_go_both_ways(self):
        async def echo(r, w):
            w.write(await r.readline())
            await w.drain()
            w.close()
        port = await self.relay_to(await self.upstream(echo))
        r, w = await asyncio.open_connection(LOOP, port)
        w.write(b"GET /manifest.json\n")
        self.assertEqual(await asyncio.wait_for(r.read(), 5), b"GET /manifest.json\n")
        w.close()

    async def test_a_client_that_half_closes_still_gets_the_whole_reply(self):
        # wslrelay drops a connection whose client half-closes it before the reply: stand in for that. A relay that
        # passed the client's end-of-stream upstream would get nothing back.
        async def like_wslrelay(r, w):
            await r.readline()
            await asyncio.sleep(0.2)
            if not r.at_eof():
                w.write(b"HTTP/1.0 200 OK\r\n\r\n" + b"x" * 200_000)
                await w.drain()
            w.close()
        port = await self.relay_to(await self.upstream(like_wslrelay))
        r, w = await asyncio.open_connection(LOOP, port)
        w.write(b"GET / HTTP/1.0\r\n")
        w.write_eof()
        body = await asyncio.wait_for(r.read(), 5)
        self.assertTrue(body.startswith(b"HTTP/1.0 200 OK"))
        self.assertEqual(len(body), len(b"HTTP/1.0 200 OK\r\n\r\n") + 200_000)
        w.close()

    async def test_an_upstream_thats_down_closes_the_client_instead_of_hanging(self):
        port = await self.relay_to(free_port())
        r, w = await asyncio.open_connection(LOOP, port)
        self.assertEqual(await asyncio.wait_for(r.read(), 5), b"")
        w.close()


class AddressTest(unittest.TestCase):
    def test_only_loopback_addresses(self):
        self.assertEqual(R.loopback("127.0.0.1:8093"), ("127.0.0.1", 8093))
        self.assertEqual(R.loopback("[::1]:8093"), ("::1", 8093))
        self.assertEqual(R.loopback("localhost:8091"), ("localhost", 8091))
        for spec in ("0.0.0.0:8093", "192.0.2.10:8093", "homeassistant.local:8123", "8093", "127.0.0.1:x"):
            with self.assertRaises(argparse.ArgumentTypeError, msg=spec):
                R.loopback(spec)


class ExitTest(unittest.TestCase):
    def test_it_stops_when_its_parent_closes_stdin(self):
        p = subprocess.Popen([sys.executable, "-I", R.__file__, "--listen", f"{LOOP}:0", "--to", f"{LOOP}:9",
                              "--exit-on-stdin-eof"], stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
        try:
            self.assertTrue(p.stdout.readline().startswith("tcp_relay: 127.0.0.1:"))
            p.stdin.close()
            self.assertEqual(p.wait(timeout=10), 0)
        finally:
            if p.poll() is None:
                p.kill()
            p.stdout.close()


if __name__ == "__main__":
    unittest.main()
