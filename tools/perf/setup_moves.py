#!/usr/bin/env python3
# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at https://mozilla.org/MPL/2.0/.
"""Which of setup's moves (#1878) a panel can hold, frame by frame: `setup_moves.py <serial>`, with an adb server that has it.

It plays each move as a preview, so nothing on the panel changes, and reads the window's own frames in between
(`dumpsys gfxinfo <package> framestats`): how far apart they were done. In two parts, each under a minute (`--part`):

- `light`: a home's colors spread over the glass in 1.7 s, at full level and below it, where every frame goes through one
  more layer as large as the glass; and while your plate lies down on the stack, as after the sign-in.
- `moves`: a code stands up from the stack, alone and with new words coming in beside it; the dashboard lies down as the
  last plate, with the band of light and then with all there is at the end; and that plate opens into the dashboard.

`layers`: what each of the light's two layers costs, the room's and the lamp's own: one alone, then both, at the level where
both are drawn weakest.

`settings` is another one: the 0.7 s in which the settings change their light. Setup doesn't use it.

Each move is played with what comes before it in the order they're given back in (`SetupMove`), so the first one that's
over a limit is where a panel stops. The limits: 17 ms in the middle, 34 ms at the 95th of a hundred, at most 3 frames
over 34 ms, none over 100. It exits with 1 when a run is over one of them. Uses the S1's activity; `--package` and
`--activity` for another app.
"""
import argparse
import json
import re
import subprocess  # nosec B404: adb, with arguments of its own
import sys
import time

# What's played, with what the panel is allowed meanwhile, how far the light reaches and how long it spreads.
UP_TO = ('light', 'stands', 'words', 'band', 'glow')
RUNS = {
    'light': (('the light, full level', 'light', 1, 1.0, 1700), ('the light, level .8', 'light', 1, 0.8, 1700),
              ('the light, your plate lies down', 'lands', 2, 0.8, 1700), ('the same with every glow', 'lands', 5, 0.8, 1700)),
    'moves': (('a code stands up', 'stands', 2, 1.0, 0), ('and words come in beside it', 'speaks', 3, 1.0, 0),
              ('the end, with the band of light', 'ends', 4, 1.0, 0), ('the end, with every glow', 'ends', 5, 1.0, 0),
              ('the last plate opens', 'opens', 2, 1.0, 0)),
    'layers': (('the room alone', 'light', 1, 0.8, 1700, 'room'), ('the lamp alone', 'light', 1, 0.8, 1700, 'lamp'), ('both', 'light', 1, 0.8, 1700)),
    'settings': (('0.7 s, full level', 'light', 1, 1.0, 700), ('0.7 s, level .8', 'light', 1, 0.8, 700)),
}
MIDDLE, HIGH, FAR, MOST_FAR, WORST = 17.0, 34.0, 34.0, 3, 100.0


def frames(stats, began, ended):
    """When the frames between two moments were done, in ns, in order. [stats]: gfxinfo's framestats."""
    done = set()
    for block in stats.split('---PROFILEDATA---')[1::2]:
        rows = [r.strip().rstrip(',').split(',') for r in block.strip().splitlines() if r.strip()]
        if not rows or 'FrameCompleted' not in rows[0]:
            continue
        head = rows[0]
        flags, vsync, end = head.index('Flags'), head.index('IntendedVsync'), head.index('FrameCompleted')
        for row in rows[1:]:
            # A frame with flags is a window's first, or was never shown.
            if len(row) > end and row[flags] == '0' and began <= int(row[vsync]) <= ended:
                done.add(int(row[end]))
    return sorted(done)


def judge(done):
    """The numbers of one run, and what's over a limit."""
    apart = sorted((b - a) / 1e6 for a, b in zip(done, done[1:]))
    if len(apart) < 10:
        return {'frames': len(done)}, [f'only {len(done)} frames: nothing to go by']
    at = {'frames': len(done), 'middle': round(apart[len(apart) // 2], 1), 'high': round(apart[min(len(apart) - 1, int(len(apart) * .95))], 1),
          'far': sum(a > FAR for a in apart), 'worst': round(apart[-1], 1)}
    over = []
    if round(at['middle']) > MIDDLE:
        over.append(f"{at['middle']} ms in the middle")
    if round(at['high']) > HIGH:
        over.append(f"{at['high']} ms at the 95th")
    if at['far'] > MOST_FAR:
        over.append(f"{at['far']} frames over {FAR:.0f} ms")
    if at['worst'] > WORST:
        over.append(f"one of {at['worst']} ms")
    return at, over


def late(done, began, ended):
    """The frames between 85 and 95 percent of a spread, where the light draws one more picture: how many, and the longest wait."""
    a, b = began + (ended - began) * .85, began + (ended - began) * .95
    apart = [(y - x) / 1e6 for x, y in zip(done, done[1:]) if a <= y <= b]
    return {'frames': len(apart), 'worst': round(max(apart), 1)} if apart else {'frames': 0, 'worst': 0.0}


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('serial')
    p.add_argument('--package', default='sh.edm.s1kiosk')
    p.add_argument('--activity', default='sh.edm.s1kiosk.MainActivity')
    p.add_argument('--part', default='light,moves', help='light, moves, layers, settings, or several with commas in between')
    p.add_argument('--out', help='also write everything here, as JSON')
    a = p.parse_args()

    def shell(cmd, check=True):
        r = subprocess.run(['adb', '-s', a.serial, 'shell', cmd], capture_output=True, text=True, timeout=60)
        if check and r.returncode:
            sys.exit(f'{cmd}: {r.stderr.strip() or r.stdout.strip()}')
        return r.stdout

    def said():
        return [line for line in shell('logcat -d -v raw -s Glassworks.Moves:V', check=False).splitlines() if ' from ' in line or 'never moved' in line]

    found, bad = {}, False
    try:
        for name, play, upto, level, ms, *layer in (r for part in a.part.split(',') for r in RUNS[part.strip()]):
            before = len(said())
            shell(f'am start -n {a.package}/{a.activity} --ez show_setup true --es setup_step moves --es moves_play {play} '
                  f'--es moves_can {",".join(UP_TO[:upto])} --ef moves_level {level} --ei moves_ms {ms}'
                  + (f' --es moves_layer {layer[0]}' if layer else ''))
            until = time.time() + 25
            while len(said()) == before:
                if time.time() > until:
                    sys.exit(f'{name}: the panel says nothing. Is its screen on, and does the app know `setup_step moves`?')
                time.sleep(.3)
            line = said()[-1]
            stats = shell(f'dumpsys gfxinfo {a.package} framestats', check=False)
            m = re.search(r'from (\d+) to (\d+)$', line)
            if not m:
                sys.exit(f'{name}: {line}')
            done = frames(stats, int(m[1]), int(m[2]))
            at, over = judge(done)
            at['over'] = over
            if ms:
                at['late'] = late(done, int(m[1]), int(m[2]))
            found[name] = at
            bad = bad or bool(over)
            numbers = (f"{at['frames']} frames, {at['middle']} ms in the middle, {at['high']} at the 95th, {at['far']} over {FAR:.0f}, longest {at['worst']}"
                       if 'middle' in at else f"{at['frames']} frames")
            if ms:
                numbers += f"; near its end {at['late']['frames']} frames, longest {at['late']['worst']}"
            print(f"{name:34} {numbers}   {'OVER: ' + ', '.join(over) if over else 'ok'}")
    finally:
        # Also after a timeout or Ctrl-C: the panel never keeps a preview.
        shell(f'am start -n {a.package}/{a.activity} --ez show_setup false', check=False)
    if a.out:
        with open(a.out, 'w') as f:
            json.dump(found, f, indent=1)
    return 1 if bad else 0


if __name__ == '__main__':
    sys.exit(main())
