#!/usr/bin/env python3
"""The parity harness's camera stills as HLS videos (#1275), made once and committed.

A live camera in the parity corpus shows one still on every path (fakehome.py, camera_still). Its HLS stream is a
video of that picture: a loop of LOOP_S one-second fMP4 segments, each an IDR of the picture at one fixed quantizer and
then P-frames that repeat it (skipped blocks only), so every frame decodes to the same pixels. The videos are committed under the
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

Each still also has a VP9 rendition (#2943), for the host capture's browser, which plays no H.264: the same picture,
scale and colour, every frame alone at one quantizer, made with libvpx-vp9 (source.json's `libvpx`, CI's ubuntu-24.04
packages too). The fake HA serves it only to a home that asks for it (fakehome.camera_video); the device keeps H.264.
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
STILLS = {"camera-still": "images/camera.png", "camera-still-vp9": "images/camera.png"}
# Each video's codec when it isn't H.264, and the HLS CODECS each codec's master playlist names: avc1.4d401f is H.264
# main at level 3.1; vp09.00.21.08 is what libvpx writes into the VP9 video's vpcC box (profile 0, level 2.1, 8-bit).
CODECS = {"camera-still-vp9": "vp9"}
HLS_CODECS = {"h264": "avc1.4d401f", "vp9": "vp09.00.21.08"}
# The loop, in seconds (segments of camera.SEGMENT_S).
LOOP_S = 4
# The files a video is, besides source.json.
FILES = ["index.m3u8", "init.mp4"] + [f"seg{n:03d}.m4s" for n in range(LOOP_S // camera.SEGMENT_S)]


def gop():
    """Frames per segment: one IDR, then P-frames."""
    return camera.FPS * camera.SEGMENT_S


def zones():
    """x264's zones that code every P-frame at the top quantizer (51), one zone per segment after its IDR. The P-frames
    repeat a picture the IDR already holds, so at 51 their residual rounds to nothing: every block is skipped, and each
    decodes to the IDR's pixels exactly. At the IDR's quantizer (18) each would refine the last a little and the picture
    would change within the segment (frame_hashes says so)."""
    n = gop()
    return "/".join(f"{s + 1},{s + n - 1},q=51" for s in range(0, LOOP_S * camera.FPS, n))


def args(src, codec="h264"):
    """ffmpeg's arguments for the HLS loop of one picture, as camera.py's streams are made (H.264 main at level 3.1,
    which fakeha's master playlist names as avc1.4d401f; fMP4 segments of camera.SEGMENT_S; no B-frames; bitexact; one
    thread): each segment an IDR at one fixed quantizer, then P-frames that repeat it ([zones]). A bitrate target could
    give each IDR another quantizer.

    Not every frame an IDR: Android's software decoder (OMX.google.h264.decoder, the parity emulator's only H.264
    decoder) took an IDR-only stream's segments and never put out a frame, in a card and in More Info alike (#2880),
    where camera.py's IDR-then-P streams play. GeckoView played both.

    The picture is converted with BT.601's matrix to limited range, and the stream says so (smpte170m, tv), so a
    decoder doesn't have to guess which matrix to undo.

    Its width is the picture's, up to a multiple of 64, and its height keeps the picture's shape (even, as yuv420p
    needs; size() gives both): GeckoView on the API 29 emulator drew a 480 px wide video (camera.png's) about 7% too
    wide, anchored at its left edge (the building at 201-472 px of a 631 px card where the picture puts it at 189-442),
    and the same picture at 512 x 288 where it belongs (local device runs, 2026-12-02, picture-glance-camera-live: SSIM
    -0.25 at 498 px before, 0.96-0.97 at every width after). A panel's own decoder doesn't do that; a still that needs
    no padding to the decoder's 64 px alignment keeps the emulator's out of the comparison."""
    if codec == "vp9":
        # VP9 (#2943): every frame a key frame at one quantizer, one thread and no tiles, frame parallelism, look-ahead
        # or alt-ref frames, so the same picture codes to the same bytes every time (made twice on METIS: the same).
        # Only the host's Chromium plays it, so not H.264's IDR-then-P segments, which Android's decoder needs (#2880).
        coded = ["-c:v", "libvpx-vp9", "-pix_fmt", "yuv420p", "-g", "1", "-keyint_min", "1", "-b:v", "0",
                 "-qmin", "10", "-qmax", "10", "-crf", "10", "-deadline", "good", "-cpu-used", "4", "-row-mt", "0",
                 "-threads", "1", "-tile-columns", "0", "-frame-parallel", "0", "-lag-in-frames", "0", "-auto-alt-ref", "0"]
        threads = []
    else:
        coded = ["-c:v", "libx264", "-profile:v", "main", "-level:v", "3.1", "-pix_fmt", "yuv420p", "-preset", "veryfast",
                 "-bf", "0", "-g", str(gop()), "-keyint_min", str(gop()), "-sc_threshold", "0", "-qp", "18"]
        threads = ["-threads", "1", "-x264-params", f"threads=1:zones={zones()}"]
    return ["ffmpeg", "-hide_banner", "-loglevel", "error", "-loop", "1", "-framerate", str(camera.FPS), "-i", src,
            "-t", str(LOOP_S),
            "-vf", "scale=ceil(iw/64)*64:-2:out_color_matrix=bt601:out_range=tv,format=yuv420p",
            *coded,
            "-colorspace", "smpte170m", "-color_primaries", "smpte170m", "-color_trc", "smpte170m", "-color_range", "tv",
            *threads, "-fflags", "+bitexact", "-flags:v", "+bitexact",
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


def libvpx_version():
    """The libvpx this ffmpeg codes VP9 with (`v1.14.0`), from its encoder's verbose banner; None without one."""
    out = subprocess.run(["ffmpeg", "-hide_banner", "-v", "verbose", "-f", "lavfi", "-i", "color=c=gray:s=64x64:d=0.07",
                          "-c:v", "libvpx-vp9", "-f", "null", "-"], capture_output=True, text=True).stderr
    m = re.search(r"\[libvpx-vp9 @ [^]]+\] (v\d+\.\d+\.\d+)", out)
    return m.group(1) if m else None


def likeness(folder_a, folder_b):
    """(YUV PSNR in dB, SSIM) of the first decoded frame of two videos' loops, as ffmpeg's psnr and ssim filters
    measure them: how close a rendition is to another of the same still (#2943)."""
    with tempfile.TemporaryDirectory(prefix="gw-likeness-") as tmp:
        a, b = os.path.join(tmp, "a.mp4"), os.path.join(tmp, "b.mp4")
        for path, folder in ((a, folder_a), (b, folder_b)):
            with open(path, "wb") as f:
                f.write(joined(folder))
        out = {}
        for name, key in (("psnr", r"average:([0-9.]+|inf)"), ("ssim", r"All:([0-9.]+)")):
            err = subprocess.run(["ffmpeg", "-hide_banner", "-i", a, "-i", b, "-lavfi",
                                  f"[0:v]trim=end_frame=1[x];[1:v]trim=end_frame=1[y];[x][y]{name}", "-f", "null", "-"],
                                 capture_output=True, text=True).stderr
            m = re.search(key, err)
            if not m:
                raise RuntimeError(f"ffmpeg's {name} filter said nothing: {err[-300:]}")
            out[name] = float(m.group(1))
    return out["psnr"], out["ssim"]


def joined(folder, files=FILES[1:3]):
    """A video's init segment and [files] after it, as one fMP4 a decoder reads from a pipe: by default the first
    segment, enough to read the stream's description or decode its first frame."""
    data = b""
    for f in files:
        with open(os.path.join(folder, f), "rb") as fh:
            data += fh.read()
    return data


def x264_version(folder):
    """The x264 build that coded a video, from the version x264 writes into its first frame."""
    with open(os.path.join(folder, "seg000.m4s"), "rb") as f:
        m = re.search(rb"x264 - core \d+( r\d+ [0-9a-f]+)?", f.read())
    return m.group(0).decode() if m else None


def frame_hashes(folder):
    """The SHA-256 of every decoded frame of a video's loop (ffmpeg's framehash), in order. Not framemd5: a 32-digit hex
    string in the parity folder's JSON reads as an HA registry id to ParityHarnessSelfTest."""
    data = joined(folder, FILES[1:])
    out = subprocess.run(["ffmpeg", "-hide_banner", "-loglevel", "error", "-f", "mp4", "-i", "pipe:0", "-f", "framehash",
                          "-hash", "sha256", "-"],
                         input=data, capture_output=True, check=True).stdout.decode()
    return [line.rsplit(",", 1)[1].strip() for line in out.splitlines() if line and not line.startswith("#")]


def size(w, h):
    """The video's (width, height) for a w x h picture, as args()' scale makes it: the width up to a multiple of 64, the
    height in the picture's shape, to the nearest even number (ffmpeg's -2 rounds to nearest)."""
    vw = -(-w // 64) * 64
    return vw, (2 * vw * h + 2 * w) // (4 * w) * 2


def video_size(folder):
    """(width, height) of a video's stream, as ffprobe reads it."""
    data = joined(folder)
    out = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=width,height",
                          "-of", "csv=p=0", "-f", "mp4", "pipe:0"], input=data, capture_output=True, check=True).stdout
    w, h = out.decode().strip().split(",")
    return int(w), int(h)


def stream_info(folder):
    """ffprobe's description of a video's stream (codec, profile, pixel format, colour), from its first segment."""
    data = joined(folder)
    out = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "v", "-show_streams", "-of", "json", "-"],
                         input=data, capture_output=True, check=True).stdout
    return json.loads(out)["streams"][0]


def png_size(path):
    with open(path, "rb") as f:
        head = f.read(24)
    if head[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError(f"{path} isn't a PNG")
    return int.from_bytes(head[16:20], "big"), int.from_bytes(head[20:24], "big")


def make(picture, out, codec="h264"):
    """Make the video of the PNG at `picture` in the empty folder `out`, in `codec` (h264 or vp9), with its source.json;
    returns that record."""
    if codec not in HLS_CODECS:
        raise ValueError(f"no camera still video in {codec!r}: one of {', '.join(sorted(HLS_CODECS))}")
    if codec == "vp9":
        if not have_ffmpeg() or not libvpx_version():
            raise Missing("the camera still's VP9 rendition needs ffmpeg with libvpx-vp9")
    elif not have_ffmpeg(x264=True):
        raise Missing("the camera still's video needs ffmpeg with libx264")
    with open(picture, "rb") as f:
        data = f.read()
    w, h = png_size(picture)
    with open(os.path.join(out, "still.png"), "wb") as f:
        f.write(data)
    # A literal "ffmpeg" first, then args()' options: one argv, the same as args() gives the tests.
    subprocess.run(["ffmpeg", *args("still.png", codec)[1:]], cwd=out, check=True)
    os.unlink(os.path.join(out, "still.png"))
    made = sorted(os.listdir(out))
    if made != sorted(FILES):
        raise RuntimeError(f"ffmpeg made {made}, not {FILES}")
    hashes = frame_hashes(out)
    if len(hashes) != LOOP_S * camera.FPS or len(set(hashes)) != 1:
        raise RuntimeError(f"the loop decodes to {len(set(hashes))} pictures in {len(hashes)} frames, not one in {LOOP_S * camera.FPS}")
    if video_size(out) != size(w, h):
        raise RuntimeError(f"ffmpeg made a {video_size(out)} video of a {w}x{h} picture, not {size(w, h)}")
    source = {"picture": os.path.relpath(picture, FIXTURES).replace(os.sep, "/"),
              "sha256": hashlib.sha256(data).hexdigest(), "size": "%dx%d" % size(w, h),
              "loop_s": LOOP_S, "fps": camera.FPS, "frame_sha256": hashes[0],
              "ffmpeg": ffmpeg_version()}
    if codec == "vp9":
        source.update(codec="vp9", codecs=HLS_CODECS["vp9"], libvpx=libvpx_version())
    else:
        source["x264"] = x264_version(out)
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
        make(os.path.join(FIXTURES, STILLS[name]), tmp, CODECS.get(name, "h264"))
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
        made = make(os.path.join(FIXTURES, STILLS[name]), tmp, CODECS.get(name, "h264"))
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
