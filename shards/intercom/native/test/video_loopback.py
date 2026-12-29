# SPDX-License-Identifier: MIT
"""Call the shard's real video code both ways, with a locally generated 720p picture."""
import base64
import re
import socket
import struct
import subprocess  # nosec B404 - launch only the fixed local test binary below
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing, contextmanager
from pathlib import Path

HOST = socket.gethostbyname("localhost")
START = b"\x00\x00\x00\x01"
PORT_TAKEN = 75  # as in video_test.c


def picture():
    stream = sys.stdin.buffer.read()
    nals = {p[0] & 31: p for p in re.split(b"\x00\x00\x00?\x01", stream) if p}
    assert 8192 < len(nals[5]) < 65000
    return nals[7], nals[8], nals[5]


def udp():
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.bind((HOST, 0))
    sock.settimeout(3)
    return sock


def negotiate(sip, peer, mode, sets, audio, rtp, rtcp, camera=False, answer=None, directions=None, dialog=None):
    local = f"{HOST}:{sip.getsockname()[1]}"
    target = f"sip:panel@{HOST}:{peer}"
    headers = [
        f"From: <sip:door@{local}>;tag=door", "Call-ID: video-test",
        f"Contact: <sip:door@{local}>", "Max-Forwards: 70",
    ]

    def send(method, to, seq, body=""):
        lines = [f"{method} {target} SIP/2.0",
                 f"Via: SIP/2.0/UDP {local};branch=z9hG4bK-{method}-{seq}",
                 *headers, to, f"CSeq: {seq} {method}", f"Content-Length: {len(body)}"]
        if body:
            lines.append("Content-Type: application/sdp")
        sip.sendto("\r\n".join([*lines, "", body]).encode(), (HOST, peer))

    fmtp = "packetization-mode=1;profile-level-id=42e01f"
    if mode in (0, "switch"):
        fmtp = "profile-level-id=42001f"  # absent packetization-mode defaults to 0
        fmtp += ";sprop-parameter-sets=" + ",".join(base64.b64encode(p).decode() for p in sets)
    if mode == "unsupported":
        fmtp = "packetization-mode=2;profile-level-id=64001f"
    to = f"To: <{target}>"
    directions = directions or ["sendrecv" if camera or not mode or mode == "no-fmtp" else "sendonly"]
    if mode == "reinvite":
        directions = [None, "sendonly", "inactive", "sendonly"]
    for seq, direction in enumerate(directions, 1):
        lines = [
            "v=0", f"o=door 1 {seq} IN IP4 {HOST}", "s=Test", f"c=IN IP4 {HOST}", "t=0 0",
            f"m=audio {audio} RTP/AVP 0", "a=rtpmap:0 PCMU/8000", "a=sendrecv",
        ]
        if mode != "audio" and direction:
            payloads = "101 100" if mode == "switch" else "100"
            lines += [
                f"m=video {rtp if direction != 'off' else 0} RTP/AVP {payloads}", "a=rtpmap:100 H264/90000",
                "a=inactive" if direction == "off" else f"a={direction}",
                f"a=rtcp:{rtcp}", "a=rtcp-fb:* nack pli",
            ]
            if mode != "no-fmtp":
                lines.append(f"a=fmtp:100 {fmtp}")
            if mode == "switch":
                lines += ["a=rtpmap:101 H264/90000", "a=fmtp:101 packetization-mode=1;profile-level-id=42e01f"]
        send("INVITE", to, seq, "\r\n".join(lines + [""]))
        while True:
            response = sip.recv(16384).decode()
            if not response.startswith("SIP/2.0 1"):
                break
        assert response.startswith("SIP/2.0 200"), response.split()[1]
        to = next(line for line in response.splitlines() if line.startswith("To:"))
        send("ACK", to, seq)
        if mode == "reinvite" and direction:
            assert ("a=recvonly" in response.split("m=video ")[1]) == (direction == "sendonly")
    if dialog is not None:
        dialog.append(to.partition(">")[2])  # the panel's tag
    if mode in ("unsupported", "audio"):
        assert "m=video " not in response or "m=video 0 " in response
        return None
    video = response.split("m=video ")[1].split("m=")[0]
    assert f"a={answer or ('sendrecv' if camera else 'recvonly')}" in video
    if mode == "switch":
        assert video.split()[2:4] == ["101", "100"]
    elif mode in (0, 1):
        assert f"packetization-mode={mode}" in video
    elif mode == "no-fmtp":
        assert "packetization-mode=0" in video
    return int(video.split()[0])


def packets(mode, sps, pps, idr):
    if mode in (0, "switch"):
        yield True, idr
        return
    if mode == "no-fmtp":
        # A villa station sends unaggregated parameter sets, then FU-A slices despite omitting fmtp.
        yield False, sps
        yield False, pps
    else:
        yield False, b"\x78" + b"".join(struct.pack("!H", len(p)) + p for p in (sps, pps))
    for i in range(1, len(idr), 1200):
        last = i + 1200 >= len(idr)
        flags = (128 if i == 1 else 0) | (64 if last else 0)
        yield last, bytes([(idr[0] & 224) | 28, flags | 5]) + idr[i:i+1200]


def wait_for_pli(rtcp):
    # A compound RTCP packet starts with a receiver report. Walk its blocks.
    for _ in range(5):
        data = rtcp.recv(1500)
        while len(data) >= 4:
            flags, kind, length = struct.unpack_from("!BBH", data)
            if kind == 206 and flags & 31 == 1:
                return
            data = data[(length + 1) * 4:]
    raise AssertionError("no picture loss indication")


def start(kind, ports):
    """The test program, listening. Its port was free a moment ago: if something else has it by now, on another one."""
    for _ in range(5):
        with closing(udp()) as reserved:
            port = reserved.getsockname()[1]
        # run.sh enters the fresh host-test directory. Only local ports and test case
        # names become arguments. There is no shell or caller-supplied executable.
        panel = subprocess.Popen(  # nosec B603 - fixed executable, only test-generated arguments
            ["./video_test", str(port), kind, *map(str, ports)], stdout=subprocess.PIPE)
        if panel.stdout.readline() == b"ready\n":
            return panel, port
        panel.stdout.close()
        assert panel.wait(timeout=5) == PORT_TAKEN
    raise AssertionError("no free port")


@contextmanager
def receiver(kind, *ports):
    panel, port = start(kind, ports)
    with panel:
        try:
            yield panel, port
        finally:
            if panel.poll() is None:
                panel.kill()


def outgoing():
    with closing(udp()) as sip, receiver("outgoing", sip.getsockname()[1]) as (panel, _):
        message, source = sip.recvfrom(16384)
        offer = message.decode()
        video = offer.split("m=video ")[1].split("m=")[0]
        assert "a=recvonly" in video and video.count("H264/90000") == 4
        for mode in (0, 1):
            for profile in ("42e01f", "42001f"):
                assert f"packetization-mode={mode};profile-level-id={profile}" in video
        headers = [line for line in offer.splitlines()
                   if line.startswith(("Via:", "From:", "To:", "Call-ID:", "CSeq:"))]
        reply = "\r\n".join(["SIP/2.0 486 Busy Here", *headers, "Content-Length: 0", "", ""])
        sip.sendto(reply.encode(), source)
        assert panel.wait(timeout=3) == 0
        print("OK outgoing offer, recvonly, both profiles and modes")


def picture_from(rtp):
    """The next keyframe the panel sends, put together as RFC 6184 says, and how many packets it took."""
    nals, count, previous = [], 0, None
    while True:
        data = rtp.recv(70000)
        if data[1] & 127 != 100:
            continue
        seq = struct.unpack_from("!H", data, 2)[0]
        assert previous is None or seq == (previous + 1) & 0xFFFF
        previous, payload, count = seq, data[12:], count + 1
        if payload[0] & 31 == 28:
            assert len(payload) <= 1280
            if payload[1] & 128:
                nals.append(bytes([(payload[0] & 224) | (payload[1] & 31)]))
            nals[-1] += payload[2:]
        else:
            nals.append(payload)
        if data[1] & 128:
            if nals[-1][0] & 31 == 5:
                return nals, count
            nals, count = [], 0


def camera(mode, *frame):
    with (closing(udp()) as sip, closing(udp()) as audio, closing(udp()) as rtp,
          closing(udp()) as rtcp, receiver("camera") as (panel, port)):
        video = negotiate(sip, port, mode, frame[:2], audio.getsockname()[1],
                          rtp.getsockname()[1], rtcp.getsockname()[1], camera=True)
        nals, count = picture_from(rtp)
        assert tuple(nals) == frame
        assert count == 3 if mode == 0 else count > 3
        # Ask for a fresh one, as a door station does after a loss. The next keyframe comes only for that.
        rtcp.sendto(struct.pack("!BBHII", 129, 206, 2, 1, 0), (HOST, video + 1))
        again, _ = picture_from(rtp)
        assert tuple(again) == frame
        assert panel.wait(timeout=5) == 0
        print(f"OK camera out, mode {mode}, {count} packets, a fresh picture on PLI")


def panels(kind):
    """Two panels, DTLS-SRTP, each showing the other. The caller stops its camera and starts it again."""
    old = kind == "old"
    with receiver(kind) as (answers, port), receiver("caller-old" if old else "caller", port) as (calls, _):
        assert calls.wait(timeout=20) == 0
        counts, _ = answers.communicate(timeout=5)
        assert answers.returncode == 0
        got, fresh, changes = map(int, counts.split())
        assert (got, fresh, changes) == (0, 0, 0) if old else got >= 10 and fresh and changes == 2
        print("OK a panel without video still gets the call, sound only" if old else
              f"OK two panels, encrypted, both cameras, one stopped and started: {got} pictures")


def strangers(stranger, panel):
    """Someone on the network between two panels, who swaps in their own keys: refused, and never let hear the room."""
    listens, dials = ("swapped", "swaps") if panel == "swapped" else ("early", "calls")
    with receiver(listens) as (answers, port), receiver(dials, port) as (calls, _):
        assert answers.wait(timeout=9) == 0 and calls.wait(timeout=5) == 0
        print(f"OK {stranger}")


def second_thoughts(kind):
    """The panel starts its camera on a door station that refuses it, or that was just changing the call itself."""
    with (closing(udp()) as sip, closing(udp()) as audio, closing(udp()) as rtp,
          closing(udp()) as rtcp, receiver(kind) as (panel, port)):
        ports = audio.getsockname()[1], rtp.getsockname()[1], rtcp.getsockname()[1]
        negotiate(sip, port, 1, None, *ports, camera=True, answer="recvonly")
        sdp = "\r\n".join([
            "v=0", f"o=door 1 9 IN IP4 {HOST}", "s=Test", f"c=IN IP4 {HOST}", "t=0 0",
            f"m=audio {ports[0]} RTP/AVP 0", "a=rtpmap:0 PCMU/8000", "a=sendrecv",
            f"m=video {ports[1]} RTP/AVP 100", "a=rtpmap:100 H264/90000", "a=sendrecv",
            "a=fmtp:100 packetization-mode=1;profile-level-id=42e01f", ""])
        for status in ["488 Not Acceptable Here"] if kind == "refused" else ["491 Request Pending", "200 OK"]:
            offer = ""
            while not offer.startswith("INVITE "):
                offer = sip.recv(16384).decode()
            assert "a=sendrecv" in offer.split("m=video ")[1]
            headers = [line for line in offer.splitlines()
                       if line.startswith(("Via:", "From:", "To:", "Call-ID:", "CSeq:"))]
            body = sdp if status == "200 OK" else ""
            sip.sendto("\r\n".join([
                f"SIP/2.0 {status}", *headers, f"Contact: <sip:door@{HOST}:{sip.getsockname()[1]}>",
                *(["Content-Type: application/sdp"] if body else []), f"Content-Length: {len(body)}", "", body,
            ]).encode(), (HOST, port))
        assert panel.wait(timeout=7) == 0
        print("OK a refused camera is given up" if kind == "refused" else "OK a camera started during another change goes out")


def held():
    """A door station drops its video line, the camera is stopped, and the line comes back: the panel only receives."""
    dialog = []
    with (closing(udp()) as sip, closing(udp()) as audio, closing(udp()) as rtp,
          closing(udp()) as rtcp, receiver("held") as (panel, port)):
        ports = audio.getsockname()[1], rtp.getsockname()[1], rtcp.getsockname()[1]
        negotiate(sip, port, 1, None, *ports, camera=True, answer="recvonly", directions=["sendrecv", "off", "sendrecv"], dialog=dialog)
        hang_up(sip, port, dialog)
        assert panel.wait(timeout=5) == 0
        print("OK a camera stopped while the video was away stays off")


def message(method, sip, peer, call, tag, body="", contact=True, to_tag=""):
    local = f"{HOST}:{sip.getsockname()[1]}"
    lines = [f"{method} sip:panel@{HOST}:{peer} SIP/2.0", f"Via: SIP/2.0/UDP {local};branch=z9hG4bK-{call}-{tag}-{method}",
             f"From: <sip:door@{local}>;tag={tag}", f"To: <sip:panel@{HOST}:{peer}>{to_tag}", f"Call-ID: {call}",
             f"CSeq: 7 {method}", "Max-Forwards: 70", *([f"Contact: <sip:door@{local}>"] if contact else []),
             *(["Content-Type: application/sdp"] if body else []), f"Content-Length: {len(body)}", "", body]
    sip.sendto("\r\n".join(lines).encode(), (HOST, peer))


def answer_to(sip, tag):
    """The final response to the request with this From tag."""
    while True:
        response = sip.recv(16384).decode()
        if f";tag={tag}" in response.split("From:")[1].splitlines()[0] and not response.startswith("SIP/2.0 1"):
            return response


def hang_up(sip, port, dialog):
    message("BYE", sip, port, "video-test", "door", to_tag=dialog[0])


def offer(audio, *attributes):
    return "\r\n".join(["v=0", f"o=door 1 1 IN IP4 {HOST}", "s=Test", f"c=IN IP4 {HOST}", "t=0 0", *attributes,
                        f"m=audio {audio} {'UDP/TLS/RTP/SAVPF' if attributes else 'RTP/AVP'} 0",
                        "a=rtpmap:0 PCMU/8000", "a=sendrecv", ""])


def twice():
    """Another call with the Call-ID of the one that's on is refused, and that one never hears of it."""
    dialog = []
    with (closing(udp()) as sip, closing(udp()) as audio, receiver("twice") as (panel, port)):
        ports = audio.getsockname()[1], 9, 9
        negotiate(sip, port, "audio", None, *ports, dialog=dialog)
        message("INVITE", sip, port, "video-test", "stranger", offer(ports[0]))
        assert answer_to(sip, "stranger").startswith("SIP/2.0 482")
        assert panel.poll() is None
        hang_up(sip, port, dialog)
        assert panel.wait(timeout=5) == 0
        print("OK a second call with the first one's Call-ID is refused")


def flooded():
    """INVITEs that are dropped before they ring leave nothing behind, and the next panel call is taken."""
    fingerprint = "a=fingerprint:SHA-256 " + ":".join(["AB"] * 32)
    with closing(udp()) as sip, receiver("flooded") as (panel, port):
        for n in range(6):
            message("INVITE", sip, port, f"broken-{n}", f"broken-{n}", offer(9, fingerprint, "a=setup:actpass"), contact=False)
            assert answer_to(sip, f"broken-{n}").startswith("SIP/2.0 500")
        message("INVITE", sip, port, "whole", "whole", offer(9, fingerprint, "a=setup:actpass"))
        assert panel.wait(timeout=5) == 0
        print("OK calls that never rang leave no fingerprint behind")


def test(mode, sps, pps, idr):
    kind = "video" if mode in (0, 1, "switch", "no-fmtp") else mode
    with (closing(udp()) as sip, closing(udp()) as audio, closing(udp()) as rtp,
          closing(udp()) as rtcp, receiver(kind) as (panel, port)):
        video = negotiate(sip, port, mode, [sps, pps], audio.getsockname()[1],
                          rtp.getsockname()[1], rtcp.getsockname()[1])
        if video is None:
            assert panel.wait(timeout=3) == 0
            print(f"OK {mode}, audio only")
            return
        time.sleep(0.05)
        if mode == "switch":
            # First select mode 1 with a non-picture NAL, then switch to mode 0.
            rtp.sendto(struct.pack("!BBHII", 128, 229, 0, 87000, 1) + b"\x09\xf0", (HOST, video))
        elif mode == 1:
            # Orphan FU-A end, no sequence gap. Only the decoder can detect this loss.
            header = struct.pack("!BBHII", 128, 228, 0, 87000, 1)
            rtp.sendto(header + b"\x7c\x45\x01", (HOST, video))
            wait_for_pli(rtcp)
        for seq, (marker, payload) in enumerate(packets(mode, sps, pps, idr), 1):
            header = struct.pack("!BBHII", 128, 100 | (128 if marker else 0), seq, 90000, 1)
            rtp.sendto(header + payload, (HOST, video))
        data, _ = panel.communicate(timeout=10)
        assert panel.returncode == 0
        expected = START + sps + START + pps
        assert data == expected + (b"" if mode in (0, "switch") else expected) + START + idr
        print(f"OK mode {mode}, recvonly, 720p, {len(idr)}-byte IDR")


if __name__ == "__main__":
    # run.sh enters the freshly built host-test directory. No executable argument.
    if len(sys.argv) != 1 or Path.cwd().name != "host-test" or Path("video_test").is_symlink():
        raise SystemExit("Run native/test/run.sh to build and start the loopback")
    frame = picture()
    Path("picture.h264").write_bytes(b"".join(START + nal for nal in frame))
    # Each case has its own ports and processes, so they run side by side.
    cases = [(outgoing,), *((test, m, *frame) for m in (0, 1, "no-fmtp", "switch", "reinvite", "audio", "unsupported")),
             (camera, 0, *frame), (camera, 1, *frame), (panels, "peer"), (panels, "old"),
             (strangers, "a stranger's keys, from a change that was refused, don't fit", "swapped"),
             (strangers, "an early answer hears nothing, and the real one doesn't vouch for it", "calls"),
             (second_thoughts, "refused"), (second_thoughts, "clash"), (held,), (twice,), (flooded,)]
    with ThreadPoolExecutor(4) as pool:
        for case in [pool.submit(*c) for c in cases]:
            case.result()
