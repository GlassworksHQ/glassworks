"""Offline wire tests via socketpair. No UART, firmware files or panel."""
import binascii
import pathlib
import socket
import struct

# The offline test compiles and runs its own socket harness.
import subprocess  # nosec B404
import tempfile

HERE = pathlib.Path(__file__).resolve().parent
MENU = b"\r\nGecko Bootloader v2.05.02\r\n1. upload gbl\r\n2. run\r\n3. ebl info\r\nBL > \0"


def receive(n):
    result = b""
    while len(result) < n:
        chunk = host.recv(n - len(result))
        assert chunk
        result += chunk
    return result


def ash(payload):
    frame = payload + binascii.crc_hqx(payload, 65535).to_bytes(2, "big")
    return b"".join(bytes([125, c ^ 32]) if c in (17, 19, 24, 26, 125, 126) else bytes([c]) for c in frame) + b"~"


def data(seq, payload, response):
    whiten = bytes.fromhex("42 21 a8 54 2a 15 b2 59 94 4a 25 aa 55 92 49 9c 4e")
    return ash(bytes([seq * 17 + response]) + bytes(x ^ y for x, y in zip(payload, whiten)))


def exchange(seq, request, reply):
    packet = data(seq, bytes.fromhex(request), 0)
    assert receive(len(packet)) == packet
    host.sendall(data(seq, bytes.fromhex(reply), 1))
    ack = ash(bytes([129 + seq]))
    assert receive(len(ack)) == ack


def ncp():
    assert receive(5) == bytes.fromhex("1a c0 38 bc 7e")
    host.sendall(ash(bytes.fromhex("c1 02 0b")))
    exchange(0, "00 00 00 0e", "00 80 00 0e 02 20 80")
    exchange(1, "01 00 01 aa 00 11", "01 80 01 aa 00 00 00 00 00 06 8d 01 08 00 02 00")


def enter_ncp(version="02 25"):
    ncp()
    exchange(2, "02 00 01 91 00", "02 80 01 91 00 " + version + " 04 01 01")
    if version == "02 25":
        launch = data(3, bytes.fromhex("03 00 01 8f 00 01"), 0)
        assert receive(len(launch)) == launch


def empty():
    ncp()
    exchange(2, "02 00 01 17 00 00 00", "02 80 01 17 00 17 00 00 00")
    exchange(3, "03 00 01 18 00", "03 80 01 18 00 00")


def hdlc(payload):
    crc = 0xffff
    for c in payload:
        crc ^= c
        for _ in range(8):
            crc = (crc >> 1) ^ (0x8408 if crc & 1 else 0)
    frame = payload + (crc ^ 0xffff).to_bytes(2, "little")
    return b"~" + b"".join(bytes([125, c ^ 32]) if c in (17, 19, 125, 126, 248) else bytes([c]) for c in frame) + b"~"


def enter_rcp():
    request = hdlc(bytes([129, 2, 2]))
    assert receive(len(request)) == request
    host.sendall(hdlc(bytes([129, 6, 2]) + b"SL-OPENTHREAD/3.1.1.1_GitHub-fb274efe6; EFR32\0"))
    reset = hdlc(bytes([128, 1, 3]))
    assert receive(len(reset)) == reset


def router():
    assert receive(2) == b"\r\n"
    host.sendall(b"zigbee_router>")
    assert receive(9) == b"version\r\n"
    host.sendall(b"stack ver. [9.1.1 GA build 0]\r\nzigbee_router>")


def enter_router(version=b"2.05.02"):
    router()
    assert receive(17) == b"bootloader info\r\n"
    host.sendall(b"Gecko Bootloader v" + version + b"\r\nzigbee_router>")
    if version == b"2.05.02":
        assert receive(19) == b"bootloader reboot\r\n"


def state():
    router()
    assert receive(6) == b"info\r\n"
    host.sendall(b"nodeType [0x02]\r\nnetwork state [02] ")


def menu(banner=MENU):
    assert receive(2) == b"\n3"
    host.sendall(banner)


def probe():
    request = hdlc(bytes([129, 2, 2]))
    assert receive(len(request)) == request
    assert receive(5) == bytes.fromhex("1a c0 38 bc 7e")
    assert receive(2) == b"\r\n"
    host.sendall(MENU)
    menu()


def run():
    menu()
    assert receive(1) == b"2"


def upload():
    menu(MENU.replace(b"2.05.02", b"2.07.01"))
    assert receive(1) == b"1"
    host.sendall(b"C")
    for i in range(1, 258):
        block = receive(133)
        assert block[:3] == bytes([1, i % 256, 255 - i % 256])
        assert block[3:131] == (b"x" * 128 if i < 257 else b"x" + b"\xff" * 127)
        assert binascii.crc_hqx(block[3:131], 0) == int.from_bytes(block[131:], "big")
        if i == 1:
            host.sendall(b"\x15")
            assert receive(133) == block
        host.sendall(b"\x06")
    assert receive(1) == b"\x04"
    host.sendall(b"\x06\r\nSerial upload complete\r\n" + MENU)


with tempfile.TemporaryDirectory() as tmp:
    binary = pathlib.Path(tmp) / "test-tool"
    # Fixed compiler arguments and local source, without a shell.
    subprocess.run(["cc", "-Wall", "-Wextra", "-Werror", "-I", HERE, "-x", "c", "-", "-o", binary],  # nosec B603
                   input=b'''#define main unused_main
#include "radio-tool.c"
#undef main
int main(int argc, char **argv) {
    if (argc == 2) return unused_main(argc, argv);
    if (argc != 3) return 2;
    uart = atoi(argv[1]);
    alarm(6);
    return !transaction(argv[2]);
}
''', check=True)
    def tag(kind, payload):
        return struct.pack("<II", kind, len(payload)) + payload

    def gbl(addr=0x4000, extra=b""):
        data = tag(0x03a617eb, struct.pack("<II", 0x03000000, 0))
        data += tag(0xf40a0af4, bytes(28)) + tag(0xfd0303fd, struct.pack("<I", addr) + bytes(32))
        data += extra + struct.pack("<II", 0xfc0404fc, 4)
        return data + struct.pack("<I", binascii.crc32(data))

    def valid(data, op="validate-gbl"):
        # Only execute the harness built in this private directory. Test data goes to stdin.
        # nosemgrep: python.lang.security.audit.dangerous-subprocess-use-audit.dangerous-subprocess-use-audit
        return subprocess.run([binary, op], input=data).returncode == 0  # nosec B603

    assert valid(gbl())
    assert not valid(gbl(0x08006000))
    assert not valid(gbl()[:-1] + bytes([gbl()[-1] ^ 1]))
    assert not valid(gbl()[:-4]) and not valid(gbl() + b"trailing")
    for addr in (0, 0x3ffc, 0x4004, 0xfffffff0):
        assert not valid(gbl(addr))
    for kind in (0xf50909f5, 0x5ea617eb, 0xffffffff):
        assert not valid(gbl(extra=tag(kind, bytes(16))))
    for addr in (0x4000, 0xb5ffc, 0xffffffff):
        assert not valid(gbl(extra=tag(0xfd0303fd, struct.pack("<I", addr) + bytes(8))))

    assert valid(gbl(0x08006000), "validate-gbl-mg24")
    assert not valid(gbl(0x4000), "validate-gbl-mg24")
    for addr in (0x08000000, 0x08005ffc, 0x08006004, 0x08176000):
        assert not valid(gbl(addr), "validate-gbl-mg24")
    for addr in (0x08006000, 0x08175ffc, 0xffffffff):
        assert not valid(gbl(0x08006000, extra=tag(0xfd0303fd, struct.pack("<I", addr) + bytes(8))), "validate-gbl-mg24")
    print("GBL validation OK")

    cases = [(op, (), 0) for op in (empty, enter_ncp, enter_rcp, enter_router, state, probe, menu, run, upload)]
    cases += [
        (enter_ncp, ("00 30",), 3),
        (enter_ncp, ("02",), 3),
        (enter_router, (b"3.00.00",), 3),
        (menu, (MENU.replace(b"2.05.02", b"2.07.01"),), 0),
        (menu, (MENU.replace(b"2.05.02", b"3.00.00"),), 1),
        (menu, (MENU.replace(b"2. run", b"2. other"),), 1),
    ]
    for op, params, expected in cases:
        with tempfile.TemporaryFile() as stream:
            stream.write(b"x" * (256 * 128 + 1))
            stream.seek(0)
            host, device = socket.socketpair()
            with host, device:
                host.settimeout(4)
                # The local harness receives only a socket descriptor and an operation from the fixed tuple above.
                name = op.__name__.replace("_", "-")
                args = [binary, str(device.fileno()), name]
                # nosemgrep: python.lang.security.audit.dangerous-subprocess-use-audit.dangerous-subprocess-use-audit
                proc = subprocess.Popen(args, stdin=stream, stdout=subprocess.PIPE, pass_fds=(device.fileno(),))  # nosec B603
                device.close()
                op(*params)
                output, _ = proc.communicate(timeout=5)
                assert proc.returncode == expected
                if expected:
                    assert host.recv(1) == b""
                if op is probe:
                    assert output == b"gecko\n"
                print(op.__name__, "OK")
