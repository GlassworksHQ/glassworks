#!/usr/bin/env bash
# Regenerates the ALAC fixtures AlacDecoderTest decodes. Writes only into this directory; needs python3 and
# ffmpeg (its ALAC encoder writes 4096-frame packets; AirPlay sends 352, which is only a parameter). The source is a made-up signal (a sweep, pseudo-random noise, silence and a full-scale square), so
# the encoder takes every path: predicted frames, verbatim (escape) frames, zero runs and matrixed stereo.
set -euo pipefail
cd "$(dirname "$0")"
python3 - <<'PY'
import math, struct
rate, frames = 44100, 22050  # half a second
seed = 12345
def rnd():
    global seed
    seed = (seed * 1103515245 + 12345) & 0x7fffffff
    return seed
out = bytearray()
for i in range(frames):
    t = i / rate
    seg = i * 4 // frames
    if seg == 0:   # sweep, left and right a little apart
        l = int(12000 * math.sin(2 * math.pi * (200 + 4000 * t) * t)); r = int(0.8 * l)
    elif seg == 1: # noise: the encoder gives up and sends verbatim frames
        l = (rnd() % 65536) - 32768; r = (rnd() % 65536) - 32768
    elif seg == 2: # silence: zero runs
        l = r = 0
    else:          # full-scale square, plus a quiet sine on the right
        l = 32767 if (i // 50) % 2 else -32768; r = int(3000 * math.sin(2 * math.pi * 440 * t))
    out += struct.pack('<hh', l, r)
open('alac-source-stereo.s16le', 'wb').write(out)
PY
ffmpeg -loglevel error -y -f s16le -ar 44100 -ac 2 -i alac-source-stereo.s16le -c:a alac alac-stereo.caf
ffmpeg -loglevel error -y -f s16le -ar 44100 -ac 2 -i alac-source-stereo.s16le -ac 1 -f s16le alac-source-mono.s16le
ffmpeg -loglevel error -y -f s16le -ar 44100 -ac 1 -i alac-source-mono.s16le -c:a alac alac-mono.caf
