# SPDX-License-Identifier: MIT
"""Call the real baresip receiver with a locally generated 720p picture."""
import base64
import re
import socket
import struct
import subprocess
import sys
import time
from contextlib import closing

HOST = socket.gethostbyname("localhost")
START = b"\x00\x00\x00\x01"


def picture():
    stream = subprocess.check_output([
        "ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=1280x720",
        "-frames:v", "1", "-c:v", "libx264", "-profile:v", "baseline", "-threads", "1",
        "-crf", "26", "-f", "h264", "-",
    ])
    nals = {p[0] & 31: p for p in re.split(b"\x00\x00\x00?\x01", stream) if p}
    assert 8192 < len(nals[5]) < 65000
    return nals[7], nals[8], nals[5]


def udp():
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.bind((HOST, 0))
    sock.settimeout(3)
    return sock


def negotiate(sip, peer, mode, sets, audio, rtp, rtcp):
    local = f"{HOST}:{sip.getsockname()[1]}"
    target = f"sip:panel@{HOST}:{peer}"
    headers = [
        f"From: <sip:door@{local}>;tag=door", "Call-ID: video-test",
        f"Contact: <sip:door@{local}>", "Max-Forwards: 70",
    ]

    def send(method, to, body=""):
        lines = [f"{method} {target} SIP/2.0",
                 f"Via: SIP/2.0/UDP {local};branch=z9hG4bK-{method}",
                 *headers, to, f"CSeq: 1 {method}", f"Content-Length: {len(body)}"]
        if body:
            lines.append("Content-Type: application/sdp")
        sip.sendto("\r\n".join([*lines, "", body]).encode(), (HOST, peer))

    fmtp = "packetization-mode=1;profile-level-id=42e01f"
    if mode == 0:
        fmtp = "profile-level-id=42001f"  # absent packetization-mode defaults to 0
        fmtp += ";sprop-parameter-sets=" + ",".join(base64.b64encode(p).decode() for p in sets)
    if mode == "unsupported":
        fmtp = "packetization-mode=2;profile-level-id=64001f"
    lines = [
        "v=0", f"o=door 1 1 IN IP4 {HOST}", "s=Test", f"c=IN IP4 {HOST}", "t=0 0",
        f"m=audio {audio} RTP/AVP 0", "a=rtpmap:0 PCMU/8000", "a=sendrecv",
    ]
    if mode != "audio":
        lines += [
            f"m=video {rtp} RTP/AVP 100", "a=rtpmap:100 H264/90000", "a=sendonly" if mode else "a=sendrecv",
            f"a=rtcp:{rtcp}", f"a=fmtp:100 {fmtp}", "a=rtcp-fb:* nack pli",
        ]
    send("INVITE", f"To: <{target}>", "\r\n".join(lines + [""]))
    while True:
        response = sip.recv(16384).decode()
        if not response.startswith("SIP/2.0 1"):
            break
    assert response.startswith("SIP/2.0 200"), response.split()[1]
    send("ACK", next(line for line in response.splitlines() if line.startswith("To:")))
    if mode in ("unsupported", "audio", "panel"):
        assert "m=video " not in response or "m=video 0 " in response
        return None
    video = response.split("m=video ")[1].split("m=")[0]
    assert "a=recvonly" in video and f"packetization-mode={mode}" in video
    return int(video.split()[0])


def packets(mode, sps, pps, idr):
    if not mode:
        yield True, idr
        return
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


def outgoing():
    with closing(udp()) as reserved:
        port = reserved.getsockname()[1]
    with closing(udp()) as sip, subprocess.Popen(
        [sys.argv[1], str(port), "outgoing", str(sip.getsockname()[1])], stdout=subprocess.PIPE
    ) as panel:
        try:
            assert panel.stdout.readline() == b"ready\n"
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
        finally:
            if panel.poll() is None:
                panel.kill()


def test(mode, sps, pps, idr):
    with closing(udp()) as reserved:
        port = reserved.getsockname()[1]
    kind = "video" if mode in (0, 1) else mode
    with closing(udp()) as sip, closing(udp()) as audio, closing(udp()) as rtp, closing(udp()) as rtcp, subprocess.Popen(
        [sys.argv[1], str(port), kind], stdout=subprocess.PIPE
    ) as panel:
        try:
            assert panel.stdout.readline() == b"ready\n"
            video = negotiate(sip, port, mode, [sps, pps], audio.getsockname()[1],
                              rtp.getsockname()[1], rtcp.getsockname()[1])
            if video is None:
                assert panel.wait(timeout=3) == 0
                print(f"OK {mode}, audio only")
                return
            time.sleep(0.05)
            if mode == 1:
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
            assert data == expected + (expected if mode else b"") + START + idr
            print(f"OK mode {mode}, recvonly, 720p, {len(idr)}-byte IDR")
        finally:
            if panel.poll() is None:
                panel.kill()


if __name__ == "__main__":
    outgoing()
    frame = picture()
    for packetization in (0, 1, "audio", "unsupported", "panel"):
        test(packetization, *frame)
