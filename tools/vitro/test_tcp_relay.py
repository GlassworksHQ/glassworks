"""tcp_relay.py: the loopback relay device runs put between a Windows emulator and a fake HA in WSL (#2867).

  python3 -m unittest tools/vitro/test_tcp_relay.py
"""
import argparse
import asyncio
import io
import os
import socket
import struct
import sys
import threading
import unittest
from unittest import mock

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import tcp_relay as R  # noqa: E402

LOOP = "127.0.0.1"


def free_port():
    """A loopback port nothing listens on."""
    with socket.socket() as s:
        s.bind((LOOP, 0))
        return s.getsockname()[1]


class RelayTest(unittest.IsolatedAsyncioTestCase):
    async def relay_to(self, port, **kw):
        """A relay in front of LOOP:port; returns the relay's own port."""
        stop, bound = asyncio.Event(), asyncio.get_running_loop().create_future()
        task = asyncio.ensure_future(R.serve((LOOP, 0), (LOOP, port), ready=bound.set_result, stop=stop, **kw))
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

    async def idle_upstream(self):
        """An upstream that never answers, and counts the relay's connections it still has open."""
        open_now = [0]

        async def idle(r, w):
            open_now[0] += 1
            try:
                await r.read()          # until the relay closes its side
            finally:
                open_now[0] -= 1
                w.close()
        return await self.upstream(idle), open_now

    @staticmethod
    async def until(pred, seconds=5):
        for _ in range(int(seconds / 0.05)):
            if pred():
                return True
            await asyncio.sleep(0.05)
        return pred()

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
        port = await self.relay_to(await self.upstream(like_wslrelay), idle_after_eof=5)
        r, w = await asyncio.open_connection(LOOP, port)
        w.write(b"GET / HTTP/1.0\r\n")
        w.write_eof()
        body = await asyncio.wait_for(r.read(), 5)
        self.assertTrue(body.startswith(b"HTTP/1.0 200 OK"))
        self.assertEqual(len(body), len(b"HTTP/1.0 200 OK\r\n\r\n") + 200_000)
        w.close()

    async def test_clients_that_leave_an_idle_upstream_dont_leave_connections_behind(self):
        # Codacy on #2902: a client that closes while the upstream says nothing. Its end-of-stream still isn't passed on
        # (it could be a half-close); the upstream side closes once it has been quiet for idle_after_eof.
        up, open_now = await self.idle_upstream()
        port = await self.relay_to(up, idle_after_eof=0.3)
        for _ in range(5):
            r, w = await asyncio.open_connection(LOOP, port)
            w.write(b"GET / HTTP/1.1\r\n\r\n")
            await w.drain()
            self.assertTrue(await self.until(lambda: open_now[0] >= 1), "the relay connected upstream")
            w.close()
            await w.wait_closed()
        self.assertTrue(await self.until(lambda: open_now[0] == 0), f"{open_now[0]} upstream connections left")

    async def test_a_client_whose_connection_fails_closes_the_upstream_at_once(self):
        up, open_now = await self.idle_upstream()
        port = await self.relay_to(up, idle_after_eof=60)
        r, w = await asyncio.open_connection(LOOP, port)
        w.write(b"GET / HTTP/1.1\r\n\r\n")
        await w.drain()
        self.assertTrue(await self.until(lambda: open_now[0] == 1))
        # A reset, not a close: SO_LINGER 0 sends RST.
        w.get_extra_info("socket").setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
        w.close()
        self.assertTrue(await self.until(lambda: open_now[0] == 0, seconds=3), "not after the 60 s quiet period")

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
        r, w = os.pipe()
        stdin = io.TextIOWrapper(os.fdopen(r, "rb"))
        printed = io.StringIO()
        done = threading.Event()

        def run():
            R.main(["--listen", f"{LOOP}:0", "--to", f"{LOOP}:9", "--exit-on-stdin-eof"])
            done.set()
        with mock.patch.object(sys, "stdin", stdin), mock.patch.object(sys, "stdout", printed):
            threading.Thread(target=run, daemon=True).start()
            for _ in range(100):
                if printed.getvalue():
                    break
                threading.Event().wait(0.05)
            self.assertTrue(printed.getvalue().startswith("tcp_relay: 127.0.0.1:"), printed.getvalue())
            self.assertFalse(done.is_set())
            os.close(w)
            self.assertTrue(done.wait(10), "the relay stopped once its stdin ended")
        stdin.close()


    def test_a_port_in_use_ends_it_with_a_message_not_a_traceback(self):
        with socket.socket() as taken:
            taken.bind((LOOP, 0))
            taken.listen()
            port = taken.getsockname()[1]
            said = io.StringIO()
            with mock.patch.object(sys, "stderr", said), self.assertRaises(SystemExit) as e:
                R.main(["--listen", f"{LOOP}:{port}", "--to", f"{LOOP}:9", "--exit-on-stdin-eof"])
        self.assertEqual(e.exception.code, 1)
        self.assertIn(f"tcp_relay: can't listen on 127.0.0.1:{port}", said.getvalue())


if __name__ == "__main__":
    unittest.main()
