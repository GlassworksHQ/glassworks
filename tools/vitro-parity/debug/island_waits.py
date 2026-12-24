#!/usr/bin/env python3
"""Every Vitro screen with islands in downloaded device-parity artifacts: its island wait, surface and load (MIT).

Reads each `<artifact>/build/vitro-parity-device/<screen>/` of the folders given (one per `gh run download -n
vitro-parity-N`): the island wait as `vitro.json`'s `islands` says it (drawn, total, outcome, time, and since the
apexcharts screen's fix its passes and screenshot cost), the island surface on screen (each island slot's width x height,
device px), the islands missed at the capture, whether the screen was drawn twice (`batch.json`'s `redrawn`), and the
emulator's load while Vitro drew it (`batch.json`'s `load`, lib/load.mjs). Older artifacts without `islands` in
`vitro.json` fall back to the logcat's island wait lines, in screen order, without the surface. Heaviest surface first.

Touches: nothing but the files it reads. No device, no network. Run it with -I on downloaded data.

    gh run download <run> --repo GlassworksHQ/glassworks -n vitro-parity-8 -D /tmp/run/s8
    python3 -I tools/vitro-parity/debug/island_waits.py /tmp/run/s*
"""
import glob
import json
import os
import re
import sys


def screens(folder):
    dev = os.path.join(folder, "build", "vitro-parity-device")
    for vj in sorted(glob.glob(os.path.join(dev, "*", "vitro.json"))):
        v = json.load(open(vj))
        bp = os.path.join(os.path.dirname(vj), "batch.json")
        b = json.load(open(bp)) if os.path.exists(bp) else {}
        w = v.get("islands")
        if w is None:
            continue
        if not w.get("total"):
            continue
        isl = [s for s in v["dump"].get("slots", []) if s.get("island") and s.get("islandsShown", 1) > 0]
        loads = [l for l in (b.get("load") or []) if l]
        yield {
            "artifact": os.path.basename(os.path.normpath(folder)), "screen": v.get("batch"),
            "islands": w["total"], "drawn": w["drawn"], "outcome": w["outcome"], "s": w["ms"] / 1000,
            "shots": w.get("shotMs"), "passes": w.get("passes"),
            "mpx": sum(s["w"] * s["h"] for s in isl) / 1e6,
            "missed": len(v.get("missedIslands") or []), "redrawn": b.get("redrawn") or "",
            "cpu": loads[-1].get("cpuSome") if loads else None,
            "avail": loads[-1].get("memAvailableMinMb") if loads else None,
        }


def logcat_waits(folder):
    """Island wait lines of an older artifact, in screen order (no surface: its vitro.json has no `islands`)."""
    for f in glob.glob(os.path.join(folder, "build", "vitro-parity-device", "logcat-*.txt")):
        for line in open(f, errors="replace"):
            m = re.search(r"I/VitroDeviceParity\(.*islands: (\d+) of (\d+) drawn, (\d+) of \d+ pages done.*?after (\d+) ms: ([^;]*)", line)
            if m and m.group(2) != "0":
                yield f"{os.path.basename(os.path.normpath(folder))}: {m.group(1)} of {m.group(2)} drawn, {m.group(3)} pages done, {int(m.group(4)) / 1000:.1f} s, {m.group(5)}"


def main(folders):
    rows = [r for f in folders for r in screens(f)]
    rows.sort(key=lambda r: -r["mpx"])
    print("artifact          screen     islands drawn  wait s  outcome            surface Mpx  missed redrawn  shots ms  CPU stall  min avail MB")
    for r in rows:
        cpu = "" if r["cpu"] is None else f"{r['cpu'] * 100:.0f}%"
        print(f"{r['artifact'][:16]:16}  {r['screen']:9} {r['islands']:7} {r['drawn']:5} {r['s']:7.1f}  {r['outcome'][:17]:17} {r['mpx']:11.2f} {r['missed']:7} {r['redrawn']:7} {'' if r['shots'] is None else r['shots']:>9} {cpu:>10} {'' if r['avail'] is None else r['avail']:>13}")
    for f in folders:
        if not any(r["artifact"] == os.path.basename(os.path.normpath(f)) for r in rows):
            for line in logcat_waits(f):
                print(line)


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    main(sys.argv[1:])
