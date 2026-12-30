# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at https://mozilla.org/MPL/2.0/.

"""Private Mirror 1.1 diagnostic. An EGL swap and a layer present are different observations."""
import math
import os
import subprocess

import perflib as P


def requested():
    arm = os.environ.get("GW_PERF_MIRROR_CAMERA")
    return arm if arm in ("surface", "texture") else None


class LayerReads:
    """Run on the existing SF poller, including while the ordinary window reader is paused."""

    def __init__(self, arm):
        self.arm = arm
        self.ranges = []
        self.layer = None

    def sample(self, dev):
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


def number(value, minimum=0):
    return type(value) in (float, int) and math.isfinite(value) and value >= minimum


def count(value):
    return type(value) is int and value > 0


def row(arm, run, observation=None):
    entry = (run.get("tiers") or {}).get("typical") or {}
    camera = entry.get("camera") or {}
    trial = camera.get("mirror_trial") or {}
    streams = camera.get("streams") or []
    stream = streams[0] if len(streams) == 1 else {}
    taps = entry.get("input") or {}
    sf = run.get("mirror_layer") or {}
    observed = visible(observation, arm, camera.get("window_ms"))
    error = trial.get("fallback")
    if arm not in ("texture", "surface") or trial.get("arm") != arm:
        error = error or "trial not confirmed"
    elif not error and not (
        count(run.get("run")) and not run.get("error") and not entry.get("error")
        and trial.get("ready") is True and trial.get("warm") is (arm == "surface")
        and "fallback" in trial and trial["fallback"] is None and count(trial.get("start_ns"))
        and count(trial.get("window_frames")) and number(trial.get("window_fps")) and trial["window_fps"] > 0
        and number(trial.get("command_ms_s")) and number(trial.get("missed")) and trial["missed"] == 0
        and camera.get("path") == "web_rtc" and camera.get("window_ms") == 30000
        and camera.get("expected") == camera.get("found") == 1 and camera.get("fps") == 15
        and stream.get("path") == "web_rtc" and stream.get("found") is True and stream.get("sessions") == 1
        and stream.get("occluded") is False and stream.get("separate") is False and count(stream.get("frames"))
        and count(taps.get("taps")) and number(taps.get("inp_ms"))
        and sf.get("layer") == ("video" if arm == "surface" else "window")
        and count(sf.get("presents")) and number(sf.get("max_gap_ms"))
    ):
        error = "incomplete measurements"
    if observation is not None and observed is None:
        error = error or "invalid visible sample"
    return dict(arm=arm, run=run.get("run"), error=error, callbacks=stream.get("frames"),
                visible=observed,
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
