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
        """A relay in front of LOOP:port; returns the relay's own port (its task and stop: self.task, self.stop)."""
        self.stop, bound = asyncio.Event(), asyncio.get_running_loop().create_future()
        self.task = asyncio.ensure_future(R.serve((LOOP, 0), (LOOP, port), ready=bound.set_result, stop=self.stop, **kw))
        self.addAsyncCleanup(self.finish, self.task, self.stop)
        return await asyncio.wait_for(bound, 5)

    @staticmethod
    async def finish(task, stop):
        stop.set()
        if not task.done():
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
        # A plain socket: asyncio's shuts the connection down before it closes on Windows, which is a close, not a reset.
        client = socket.create_connection((LOOP, port))
        client.sendall(b"GET / HTTP/1.1\r\n\r\n")
        self.assertTrue(await self.until(lambda: open_now[0] == 1))
        # A reset, not a close: SO_LINGER 0 sends RST. Two shorts on Windows, two ints elsewhere.
        client.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("hh" if sys.platform == "win32" else "ii", 1, 0))
        client.close()
        self.assertTrue(await self.until(lambda: open_now[0] == 0, seconds=3), "not after the 60 s quiet period")

    async def test_a_client_quiet_before_its_request_still_gets_its_reply(self):
        # CodeRabbit on #2902: the quiet period after a client's end-of-stream starts there, not at the connection.
        async def slow(r, w):
            await r.readline()
            await asyncio.sleep(0.2)
            w.write(b"reply")
            await w.drain()
            w.close()
        port = await self.relay_to(await self.upstream(slow), idle_after_eof=0.3)
        r, w = await asyncio.open_connection(LOOP, port)
        await asyncio.sleep(0.6)            # quiet for longer than idle_after_eof before its request
        w.write(b"GET / HTTP/1.0\r\n")
        w.write_eof()
        self.assertEqual(await asyncio.wait_for(r.read(), 5), b"reply")
        w.close()

    async def test_stopping_ends_the_sessions_it_still_relays(self):
        # CodeRabbit on #2902: a stopped relay (its parent gone) mustn't stay up for a session that's still open.
        up, open_now = await self.idle_upstream()
        port = await self.relay_to(up)
        r, w = await asyncio.open_connection(LOOP, port)
        w.write(b"GET / HTTP/1.1\r\n\r\n")
        await w.drain()
        self.assertTrue(await self.until(lambda: open_now[0] == 1))
        self.stop.set()
        await asyncio.wait_for(self.task, 3)
        self.assertTrue(await self.until(lambda: open_now[0] == 0, seconds=3))
        self.assertEqual(await asyncio.wait_for(r.read(), 3), b"", "the client's side is closed too")
        w.close()

    async def test_it_starts_only_in_front_of_the_server_it_was_started_for(self):
        async def http(r, w):
            line = await r.readline()
            # The right one echoes the path; any other answers 200 with a page, as a single-page app does.
            w.write(b"HTTP/1.0 200 OK\r\n\r\n/__check/right" if line.startswith(b"GET /__check/right ")
                    else b"HTTP/1.0 200 OK\r\n\r\n<!doctype html>")
            await w.drain()
            w.close()
        up = await self.upstream(http)
        await R.check_upstream((LOOP, up), "/__check/right")
        for to, path in (((LOOP, up), "/__check/wrong"), ((LOOP, free_port()), "/__check/right")):
            with self.assertRaises(R.UpstreamMismatch, msg=str((to, path))):
                await R.check_upstream(to, path, seconds=0.5)

    async def test_the_check_reads_the_whole_answer_and_waits_for_a_late_upstream(self):
        # The echo can come in a later segment than the status line, and wslrelay can take a moment to forward a port
        # WSL just bound: the check reads to the end, and asks again while nothing answers.
        async def split(r, w):
            await r.readline()
            w.write(b"HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\n\r\n")
            await w.drain()
            await asyncio.sleep(0.1)
            w.write(b"/__check/late")
            await w.drain()
            w.close()
        port = free_port()

        async def start_late():
            await asyncio.sleep(0.6)
            srv = await asyncio.start_server(split, LOOP, port)
            self.addAsyncCleanup(self.close_server, srv)
        late = asyncio.ensure_future(start_late())
        await R.check_upstream((LOOP, port), "/__check/late", seconds=5)
        await late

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


class ListenerTest(unittest.TestCase):
    def test_on_windows_no_other_socket_can_share_its_port(self):
        set_opts = []

        class Sock:
            def __init__(self, *a):
                pass

            def setsockopt(self, *a):
                set_opts.append(a)

            def bind(self, addr):
                self.addr = addr

            def listen(self, n):
                pass

            def setblocking(self, flag):
                pass
        with mock.patch.object(R.socket, "socket", Sock), mock.patch.object(R.socket, "SO_EXCLUSIVEADDRUSE", -5, create=True):
            sock = R.listener("localhost", 8093)
        self.assertEqual(set_opts, [(R.socket.SOL_SOCKET, -5, 1)])
        self.assertEqual(sock.addr, ("127.0.0.1", 8093))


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


    def test_a_wrong_upstream_ends_it_with_a_message(self):
        with socket.socket() as wrong:
            wrong.bind((LOOP, 0))
            wrong.listen()
            port = wrong.getsockname()[1]

            def answer():
                c, _ = wrong.accept()
                with c:
                    c.recv(1024)
                    c.sendall(b"HTTP/1.0 404 Not Found\r\n\r\n")
            threading.Thread(target=answer, daemon=True).start()
            said = io.StringIO()
            with mock.patch.object(sys, "stderr", said), self.assertRaises(SystemExit) as e:
                R.main(["--listen", f"{LOOP}:0", "--to", f"{LOOP}:{port}", "--check-path", "/__check/x"])
        self.assertEqual(e.exception.code, 3)
        self.assertIn("isn't the server this relay was started for (HTTP/1.0 404 Not Found)", said.getvalue())


if __name__ == "__main__":
    unittest.main()
