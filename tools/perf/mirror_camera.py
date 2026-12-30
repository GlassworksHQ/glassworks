# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at https://mozilla.org/MPL/2.0/.

"""Private Mirror 1.1 diagnostic. An EGL swap and a layer present are different observations."""
import math
import os
import subprocess
import time

import perflib as P


def requested():
    arm = os.environ.get("GW_PERF_MIRROR_CAMERA")
    return arm if arm in ("surface", "texture") else None


class LayerReads:
    """Run on the existing SF poller, including while the ordinary window reader is paused."""

    def __init__(self, arm):
        self.arm = arm
        self.due = 0
        self.ranges = []
        self.layer = None

    def sample(self, dev):
        now = time.monotonic()
        if now < self.due:
            return
        self.due = now + 0.7
        try:
            layers = P.surfaceview_layers if self.arm == "surface" else P.window_layers
            names = layers(dev.sh("dumpsys SurfaceFlinger --list", timeout=3), dev.package)
            if len(names) == 1 and "'" not in names[0]:
                name = names[0]
                self.add(name, dev.sf_layer(name))
        except (OSError, RuntimeError, subprocess.TimeoutExpired):
            pass  # A missing or disconnected history cannot establish a count.

    def add(self, name, times):
        if not times:
            return
        if self.layer != name or not self.ranges[-1].intersection(times):
            self.ranges.append(set())
        self.layer = name
        self.ranges[-1].update(times)

    def result(self, entry):
        camera = entry.get("camera") or {}
        start = (camera.get("mirror_trial") or {}).get("start_ns")
        if not start or not camera.get("window_ms"):
            return None
        end = start + camera["window_ms"] * 1_000_000
        # Require an unbroken sequence of overlapping histories spanning both boundaries.
        matches = [ts for ts in self.ranges if min(ts) <= start and max(ts) >= end]
        if len(matches) != 1:
            return None
        times = sorted(t for t in matches[0] if start <= t < end)
        gaps = [b - a for a, b in zip([start] + times, times + [end])]
        return {"layer": "video" if self.arm == "surface" else "window",
                "presents": len(times), "max_gap_ms": round(max(gaps) / 1e6, 1)}


def visible(sample, arm, window_ms):
    """Optional independent observation. Offsets of distinct picture changes in a filmed camera crop."""
    offsets = sample.get("changes_ms") if isinstance(sample, dict) else None
    if not isinstance(offsets, list) or not window_ms or sample.get("arm") != arm or sample.get("window_ms") != window_ms:
        return None
    if any(type(t) not in (float, int) or not math.isfinite(t) or not 0 <= t < window_ms for t in offsets):
        return None
    if sorted(set(offsets)) != offsets:
        return None
    gaps = [b - a for a, b in zip([0] + offsets, offsets + [window_ms])]
    return {"changes": len(offsets), "max_gap_ms": round(max(gaps), 1)}


def row(arm, run, observation=None):
    entry = (run.get("tiers") or {}).get("typical") or {}
    camera = entry.get("camera") or {}
    trial = camera.get("mirror_trial") or {}
    streams = camera.get("streams") or []
    stream = streams[0] if len(streams) == 1 else {}
    taps = entry.get("input") or {}
    sf = run.get("mirror_layer")
    error = trial.get("fallback")
    if trial.get("arm") != arm or arm == "surface" and not trial.get("warm"):
        error = error or "trial not confirmed"
    elif not error and (run.get("error") or entry.get("error") or stream.get("occluded") or
                        stream.get("separate") or not stream.get("frames") or not taps.get("taps") or taps.get("inp_ms") is None or
                        not trial.get("window_frames") or trial.get("missed") != 0 or not sf or not sf.get("presents")):
        error = "incomplete measurements"
    return dict(arm=arm, run=run.get("run"), error=error, callbacks=stream.get("frames"),
                visible=visible(observation, arm, camera.get("window_ms")),
                layer=sf, window_fps=trial.get("window_fps"), command_ms_s=trial.get("command_ms_s"),
                inp_ms=taps.get("inp_ms"), missed=trial.get("missed"))


def markdown(rows):
    if not rows:
        return []
    out = ["## Mirror 1.1 camera diagnostic (ungraded)", "",
           "Texture callbacks count updates. Surface callbacks count swap reports. Only video-layer presents "
           "isolate the camera. Window presents include other draws. Visible changes and gaps require a filmed sample.", "",
           "| Arm | Run | Callbacks | Layer | Presents | Layer gap (ms) | Visible changes | Visible gap (ms) | Window fps | Command ms/s | Tap INP (ms) | Status |",
           "|---|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|---|"]
    for r in rows:
        sf = r["layer"] or {}
        observed = r["visible"] or {}
        cells = [r["arm"], r["run"], r["callbacks"], sf.get("layer"), sf.get("presents"), sf.get("max_gap_ms"),
                 observed.get("changes"), observed.get("max_gap_ms"), r["window_fps"], r["command_ms_s"], r["inp_ms"], r["error"] or "complete"]
        out.append("| " + " | ".join("—" if x is None else str(round(x, 2) if isinstance(x, float) else x) for x in cells) + " |")
    return out + [""]
