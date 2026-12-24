#!/usr/bin/env python3
"""Host tests for glassworks_serial_bridge against a pseudo-terminal (no radio, no panel).

    python3 test_bridge.py /path/to/glassworks_serial_bridge

The pty's master side plays the radio. Runs on macOS and Linux (and inside build.sh's aarch64 container).
"""
import errno
import os
import pty
import re
import select
import signal
import socket
import subprocess
import sys
import termios
import threading
import time

BIN = os.path.abspath(sys.argv[1]) if len(sys.argv) > 1 else None
FAILS = []


# The kernel sets PENDIN by itself when a port goes back to canonical mode (macOS): not a setting.
PENDIN = getattr(termios, "PENDIN", 0)


def settings(fd):
    a = termios.tcgetattr(fd)[:6]
    a[3] &= ~PENDIN
    return a


def check(name, cond):
    print(("ok   " if cond else "FAIL ") + name)
    if not cond:
        FAILS.append(name)


class Bridge:
    """A bridge on a fresh pty, on 127.0.0.1 and a port the kernel picks."""

    def __init__(self, *extra, flow="none", baud="115200"):
        self.master, self.slave = pty.openpty()
        self.path = os.ttyname(self.slave)
        self.before = settings(self.slave)
        self.p = subprocess.Popen(
            [BIN, "--device", self.path, "--baud", baud, "--flow", flow, "--port", "0", "--bind", "127.0.0.1", *extra],
            stderr=subprocess.PIPE, text=True)
        self.log = []
        self.port = None
        deadline = time.time() + 5
        while time.time() < deadline and self.port is None:
            line = self.p.stderr.readline()
            if not line:
                break
            self.log.append(line)
            m = re.search(r"listening on \S+ port (\d+)", line)
            if m:
                self.port = int(m.group(1))
        self.reader = threading.Thread(target=self._drain_log, daemon=True)
        self.reader.start()

    def _drain_log(self):
        for line in self.p.stderr:
            self.log.append(line)

    def connect(self):
        s = socket.create_connection(("127.0.0.1", self.port), timeout=5)
        s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        return s

    def wait_log(self, text, timeout=3, count=1):
        deadline = time.time() + timeout
        while time.time() < deadline:
            if sum(text in l for l in self.log) >= count:
                return True
            time.sleep(0.02)
        return False

    def radio_read(self, n, timeout=3):
        out = b""
        deadline = time.time() + timeout
        while len(out) < n and time.time() < deadline:
            r, _, _ = select.select([self.master], [], [], 0.1)
            if r:
                try:
                    out += os.read(self.master, n - len(out))
                except OSError:
                    break
        return out

    def radio_quiet(self, wait=0.3):
        r, _, _ = select.select([self.master], [], [], wait)
        return not r

    def stop(self, sig=signal.SIGTERM):
        if self.p.poll() is None:
            self.p.send_signal(sig)
        try:
            return self.p.wait(timeout=5)
        except subprocess.TimeoutExpired:
            self.p.kill()
            return None

    def close(self):
        self.stop(signal.SIGKILL)
        for fd in (self.master, self.slave):
            try:
                os.close(fd)
            except OSError:
                pass


def recv_exact(s, n, timeout=3):
    s.settimeout(timeout)
    out = b""
    try:
        while len(out) < n:
            chunk = s.recv(n - len(out))
            if not chunk:
                break
            out += chunk
    except socket.timeout:
        pass
    return out


def closed_by_peer(s, timeout=2):
    s.settimeout(timeout)
    try:
        return s.recv(1) == b""
    except (ConnectionResetError, BrokenPipeError):
        return True
    except socket.timeout:
        return False


def run(args):
    return subprocess.run([BIN, *args], stderr=subprocess.PIPE, text=True, timeout=5)


def usage_tests():
    check("no arguments: usage, exit 2", run([]).returncode == 2)
    base = ["--device", "/dev/null", "--port", "0"]
    check("unsupported baud: exit 2", run(base + ["--baud", "12345", "--flow", "none"]).returncode == 2)
    check("baud with junk: exit 2", run(base + ["--baud", "115200x", "--flow", "none"]).returncode == 2)
    check("unknown flow control: exit 2", run(base + ["--baud", "115200", "--flow", "dtrdsr"]).returncode == 2)
    check("port out of range: exit 2",
          run(["--device", "/dev/null", "--baud", "115200", "--flow", "none", "--port", "70000"]).returncode == 2)
    check("bad keepalive: exit 2", run(base + ["--baud", "115200", "--flow", "none", "--keepalive", "30,10"]).returncode == 2)
    check("unknown option: exit 2", run(base + ["--baud", "115200", "--flow", "none", "--exec", "sh"]).returncode == 2)
    r = run(["--device", "/nonexistent/ttyS5", "--baud", "115200", "--flow", "none", "--port", "0"])
    check("missing device: exit 1 with the reason", r.returncode == 1 and "cannot open" in r.stderr)
    r = run(["--device", "/dev/null", "--baud", "115200", "--flow", "none", "--port", "0"])
    check("not a serial port: exit 1", r.returncode == 1 and "not a serial port" in r.stderr)


def termios_tests():
    b = Bridge(flow="rtscts", baud="230400")
    try:
        check("listens", b.port is not None)
        a = termios.tcgetattr(b.slave)
        iflag, oflag, cflag, lflag, ispeed, ospeed = a[:6]
        check("raw: no canonical mode, echo or signals", not (lflag & (termios.ICANON | termios.ECHO | termios.ISIG)))
        check("raw: no output processing", not (oflag & termios.OPOST))
        check("raw: no CR/NL translation or stripping", not (iflag & (termios.ICRNL | termios.INLCR | termios.ISTRIP)))
        check("8N1", (cflag & termios.CSIZE) == termios.CS8 and not (cflag & (termios.PARENB | termios.CSTOPB)))
        check("230400 baud", ispeed == termios.B230400 and ospeed == termios.B230400)
        check("rtscts sets CRTSCTS", bool(cflag & termios.CRTSCTS))
        check("rtscts: no software flow control", not (iflag & (termios.IXON | termios.IXOFF)))
        if sys.platform.startswith("linux") and os.geteuid() != 0:  # root may open an exclusive tty anyway,
            try:                                                    # and macOS ptys ignore TIOCEXCL
                fd = os.open(b.path, os.O_RDWR | os.O_NOCTTY | os.O_NONBLOCK)
                os.close(fd)
                exclusive = False
            except OSError as e:
                exclusive = e.errno == errno.EBUSY
            check("the port is taken exclusively (TIOCEXCL)", exclusive)
        else:
            print("skip the port is taken exclusively (needs Linux and a user other than root)")
        rc = b.stop()
        check("SIGTERM: exit 0", rc == 0)
        check("SIGTERM: the port's original settings are back", settings(b.slave) == b.before)
    finally:
        b.close()
    b = Bridge(flow="xonxoff")
    try:
        iflag, cflag = termios.tcgetattr(b.slave)[0], termios.tcgetattr(b.slave)[2]
        check("xonxoff sets IXON and IXOFF, not CRTSCTS",
              (iflag & termios.IXON) and (iflag & termios.IXOFF) and not (cflag & termios.CRTSCTS))
        check("SIGINT: exit 0", b.stop(signal.SIGINT) == 0)
    finally:
        b.close()


def data_tests():
    b = Bridge()
    try:
        c = b.connect()
        check("client connected", b.wait_log("client connected"))
        every = bytes(range(256))
        os.write(b.master, every)
        check("radio -> client: all 256 byte values, unchanged", recv_exact(c, 256) == every)
        c.sendall(every)
        check("client -> radio: all 256 byte values, unchanged", b.radio_read(256) == every)

        second = b.connect()
        check("a second client is closed at once", closed_by_peer(second))
        check("...and said so", b.wait_log("refused a second client"))
        os.write(b.master, b"\x1a\xc0\x38\xbc\x7e")
        check("...the first client keeps working", recv_exact(c, 5) == b"\x1a\xc0\x38\xbc\x7e")
        second.close()

        c.close()
        check("client gone", b.wait_log("client gone"))
        time.sleep(0.1)
        os.write(b.master, b"stale bytes from the radio")
        time.sleep(0.3)
        c2 = b.connect()
        check("next client connects", b.wait_log("client connected", count=2))
        os.write(b.master, b"fresh")
        check("next client sees only what the radio sent after it connected", recv_exact(c2, 5) == b"fresh"
              and closed_by_peer(c2, 0.3) is False)

        # Both ways at once, more than any buffer holds: backpressure, no loss, no reordering.
        size = 256 * 1024
        up = os.urandom(size)
        down = os.urandom(size)
        got_up = bytearray()

        def radio():
            while len(got_up) < size:
                r, w, _ = select.select([b.master], [], [], 5)
                if not r:
                    return
                got_up.extend(os.read(b.master, 65536))

        def radio_send():
            view = memoryview(down)
            while view:
                _, w, _ = select.select([], [b.master], [], 5)
                if not w:
                    return
                n = os.write(b.master, view[:1024])
                view = view[n:]

        t1 = threading.Thread(target=radio)
        t2 = threading.Thread(target=radio_send)
        t1.start()
        t2.start()
        sender = threading.Thread(target=lambda: c2.sendall(up))
        sender.start()
        got_down = recv_exact(c2, size, timeout=20)
        sender.join(20)
        t1.join(20)
        t2.join(20)
        check("256 KiB each way at once, intact", bytes(got_up) == up and got_down == down)
        check("the bridge never logs the client's address", not any("127.0.0.1" in l and "listening" not in l for l in b.log))
        c2.close()
    finally:
        b.close()


def takeover_tests():
    b = Bridge("--takeover")
    try:
        c1 = b.connect()
        b.wait_log("client connected")
        c2 = b.connect()
        check("--takeover: the old client is closed", closed_by_peer(c1))
        check("--takeover: said so", b.wait_log("a new client replaces the old one"))
        # The replacement notice precedes the tty flush, which would discard an early write.
        check("--takeover: the new client is ready", b.wait_log("client connected", count=2))
        os.write(b.master, b"to the new one")
        check("--takeover: the new client gets the radio", recv_exact(c2, 14) == b"to the new one")
        c2.close()
        c1.close()
    finally:
        b.close()


def serial_failure_tests():
    b = Bridge()
    try:
        c = b.connect()
        b.wait_log("client connected")
        os.close(b.master)
        os.close(b.slave)
        try:
            rc = b.p.wait(timeout=5)
        except subprocess.TimeoutExpired:
            rc = None
        check("the radio side going away: exit 1", rc == 1)
        check("...the client is closed", closed_by_peer(c))
        c.close()
    finally:
        b.close()


def port_busy_tests():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    s.listen(1)
    port = s.getsockname()[1]
    master, slave = pty.openpty()
    before = settings(slave)
    r = subprocess.run([BIN, "--device", os.ttyname(slave), "--baud", "115200", "--flow", "none", "--port", str(port),
                        "--bind", "127.0.0.1"], stderr=subprocess.PIPE, text=True, timeout=5)
    check("TCP port in use: exit 1", r.returncode == 1 and "cannot listen" in r.stderr)
    check("...and the port's settings are left as they were", settings(slave) == before)
    s.close()
    os.close(master)
    os.close(slave)


def main():
    if not BIN or not os.access(BIN, os.X_OK):
        print("usage: test_bridge.py /path/to/glassworks_serial_bridge")
        return 2
    usage_tests()
    termios_tests()
    data_tests()
    takeover_tests()
    serial_failure_tests()
    port_busy_tests()
    if FAILS:
        print("%d failed" % len(FAILS))
        return 1
    print("serial bridge tests passed")
    return 0


if __name__ == "__main__":
    sys.exit(main())
