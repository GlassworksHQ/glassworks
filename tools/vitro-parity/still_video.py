#!/usr/bin/env python3
"""The parity harness's camera stills as HLS videos (#1275), made once and committed.

A live camera in the parity corpus shows one still on every path (fakehome.py, camera_still). Its HLS stream is a
video of that picture: a loop of LOOP_S one-second fMP4 segments, every frame an IDR at one fixed quantizer, so each
frame is coded alone from the same picture and decodes to the same pixels. The videos are committed under the
corpus's fixtures/videos/<name>/, next to a source.json that records the picture's SHA-256, its size, the decoded
frame's SHA-256 and the ffmpeg and x264 that made it. The fake HA serves them as they are, so the device job needs no
ffmpeg.

What it touches: it reads the stills under fixtures/images/ and writes only fixtures/videos/<name>/ (made in a
temporary folder next to it first). It needs ffmpeg with libx264. --check makes each video in a temporary folder and
compares it with the committed one, writing nothing.

    python3 tools/vitro-parity/still_video.py            # make the videos again
    python3 tools/vitro-parity/still_video.py --check    # the committed videos are what this ffmpeg makes

The bytes depend on the x264 build (it writes its version and options into the stream), so a rebuild is byte for
byte only with the x264 the videos were made with (source.json's `x264`): CI's ubuntu-24.04 packages. With another
one, make them again and commit the result.
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
sys.path.insert(0, os.path.join(ROOT, "tools", "perf"))
import camera  # noqa: E402  (tools/perf: the stream's frame rate and segment length, as Clarity's streams have)

FIXTURES = os.path.join(ROOT, "engines", "engine-vitro", "src", "test", "parity", "fixtures")
VIDEOS = "videos"
# Each committed video: its folder under fixtures/videos/ and the still under fixtures/ it is a video of.
STILLS = {"camera-still": "images/camera.png"}
# The loop, in seconds (segments of camera.SEGMENT_S).
LOOP_S = 4
# The files a video is, besides source.json.
FILES = ["index.m3u8", "init.mp4"] + [f"seg{n:03d}.m4s" for n in range(LOOP_S // camera.SEGMENT_S)]


def args(src):
    """ffmpeg's arguments for the HLS loop of one picture, as camera.py's streams are made (H.264 main at level 3.1,
    which fakeha's master playlist names as avc1.4d401f; fMP4 segments of camera.SEGMENT_S; no B-frames; bitexact; one
    thread), with every frame an IDR at one fixed quantizer. With P-frames, each would refine the last a little and the
    picture would change within each segment; a bitrate target could give each IDR another quantizer.

    The picture is converted with BT.601's matrix to limited range, and the stream says so (smpte170m, tv), so a
    decoder doesn't have to guess which matrix to undo. Even sides, as yuv420p needs."""
    return ["ffmpeg", "-hide_banner", "-loglevel", "error", "-loop", "1", "-framerate", str(camera.FPS), "-i", src,
            "-t", str(LOOP_S),
            "-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2:out_color_matrix=bt601:out_range=tv,format=yuv420p",
            "-c:v", "libx264", "-profile:v", "main", "-level:v", "3.1", "-pix_fmt", "yuv420p", "-preset", "veryfast",
            "-bf", "0", "-g", "1", "-keyint_min", "1", "-sc_threshold", "0", "-qp", "18",
            "-colorspace", "smpte170m", "-color_primaries", "smpte170m", "-color_trc", "smpte170m", "-color_range", "tv",
            "-threads", "1", "-x264-params", "threads=1", "-fflags", "+bitexact", "-flags:v", "+bitexact",
            "-map_metadata", "-1", "-f", "hls", "-hls_time", str(camera.SEGMENT_S), "-hls_segment_type", "fmp4",
            "-hls_fmp4_init_filename", "init.mp4", "-hls_segment_filename", "seg%03d.m4s",
            "-hls_playlist_type", "vod", "index.m3u8"]


class Missing(RuntimeError):
    """No ffmpeg here, or one without libx264."""


def have_ffmpeg(x264=False):
    """Whether ffmpeg is here, and with libx264 when `x264`."""
    if not shutil.which("ffmpeg"):
        return False
    return not x264 or bool(re.search(r"\blibx264\b", subprocess.run(
        ["ffmpeg", "-hide_banner", "-encoders"], capture_output=True, text=True).stdout))


def ffmpeg_version():
    return subprocess.run(["ffmpeg", "-hide_banner", "-version"], capture_output=True, text=True).stdout.splitlines()[0]


def x264_version(folder):
    """The x264 build that coded a video, from the version x264 writes into its first frame."""
    with open(os.path.join(folder, "seg000.m4s"), "rb") as f:
        m = re.search(rb"x264 - core \d+( r\d+ [0-9a-f]+)?", f.read())
    return m.group(0).decode() if m else None


def frame_hashes(folder):
    """The SHA-256 of every decoded frame of a video's loop (ffmpeg's framehash), in order. Not framemd5: a 32-digit hex
    string in the parity folder's JSON reads as an HA registry id to ParityHarnessSelfTest."""
    data = b""
    for f in FILES[1:]:
        with open(os.path.join(folder, f), "rb") as fh:
            data += fh.read()
    out = subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-f", "mp4", "-i", "pipe:0", "-f", "framehash",
                          "-hash", "sha256", "-"],
                         input=data, capture_output=True, check=True).stdout.decode()
    return [line.rsplit(",", 1)[1].strip() for line in out.splitlines() if line and not line.startswith("#")]


def png_size(path):
    with open(path, "rb") as f:
        head = f.read(24)
    if head[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError(f"{path} isn't a PNG")
    return int.from_bytes(head[16:20], "big"), int.from_bytes(head[20:24], "big")


def make(picture, out):
    """Make the video of the PNG at `picture` in the empty folder `out`, with its source.json; returns that record."""
    if not have_ffmpeg(x264=True):
        raise Missing("the camera still's video needs ffmpeg with libx264")
    with open(picture, "rb") as f:
        data = f.read()
    w, h = png_size(picture)
    with open(os.path.join(out, "still.png"), "wb") as f:
        f.write(data)
    subprocess.run(args("still.png"), cwd=out, check=True)
    os.unlink(os.path.join(out, "still.png"))
    made = sorted(os.listdir(out))
    if made != sorted(FILES):
        raise RuntimeError(f"ffmpeg made {made}, not {FILES}")
    hashes = frame_hashes(out)
    if len(hashes) != LOOP_S * camera.FPS or len(set(hashes)) != 1:
        raise RuntimeError(f"the loop decodes to {len(set(hashes))} pictures in {len(hashes)} frames, not one in {LOOP_S * camera.FPS}")
    source = {"picture": os.path.relpath(picture, FIXTURES).replace(os.sep, "/"),
              "sha256": hashlib.sha256(data).hexdigest(), "size": f"{w // 2 * 2}x{h // 2 * 2}",
              "loop_s": LOOP_S, "fps": camera.FPS, "frame_sha256": hashes[0],
              "ffmpeg": ffmpeg_version(), "x264": x264_version(out)}
    with open(os.path.join(out, "source.json"), "w") as f:
        json.dump(source, f, indent=1)
        f.write("\n")
    return source


def folder(name):
    return os.path.join(FIXTURES, VIDEOS, name)


def write(name):
    """Make video `name` again in place."""
    out = folder(name)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    tmp = tempfile.mkdtemp(dir=os.path.dirname(out), prefix=f".{name}-")
    try:
        make(os.path.join(FIXTURES, STILLS[name]), tmp)
        shutil.rmtree(out, ignore_errors=True)
        os.replace(tmp, out)
    except BaseException:
        shutil.rmtree(tmp, ignore_errors=True)
        raise
    return out


def committed(name):
    """The committed video `name`'s source.json, or None."""
    try:
        with open(os.path.join(folder(name), "source.json")) as f:
            return json.load(f)
    except FileNotFoundError:
        return None


def check(name):
    """(how the committed video `name` differs from what this ffmpeg makes, an empty list if not at all; the source.json
    this ffmpeg made). Every file's bytes are compared, and source.json's record but for the ffmpeg build's name."""
    tmp = tempfile.mkdtemp(prefix=f"gw-{name}-")
    try:
        made = make(os.path.join(FIXTURES, STILLS[name]), tmp)
        diffs = []
        for f in FILES:
            try:
                with open(os.path.join(folder(name), f), "rb") as a, open(os.path.join(tmp, f), "rb") as b:
                    if a.read() != b.read():
                        diffs.append(f"{f} differs")
            except FileNotFoundError:
                diffs.append(f"{f} is missing")
        old = committed(name) or {}
        for k in sorted(set(made) | set(old)):
            if k != "ffmpeg" and made.get(k) != old.get(k):
                diffs.append(f"source.json's {k}: {old.get(k)!r} committed, {made.get(k)!r} made")
        return diffs, made
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


def main():
    p = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    p.add_argument("--check", action="store_true", help="compare with the committed videos, writing nothing")
    a = p.parse_args()
    bad = 0
    for name in STILLS:
        if a.check:
            diffs, _ = check(name)
            print(f"{name}: " + ("; ".join(diffs) if diffs else "the same bytes"))
            bad += bool(diffs)
        else:
            print(f"{name}: {write(name)}")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main())
