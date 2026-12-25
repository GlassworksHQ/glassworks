#!/usr/bin/env python3
# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at https://mozilla.org/MPL/2.0/.
"""What the welcome (#1878) costs on a panel: `welcome.py <serial>`, with an adb server that has it.

Two parts, both previews, so nothing on the panel changes:

1. Every level at nine moments of the scene, drawn out of sight until the chip is done (WelcomeGlass.measure). It says
   what the panel could do, whatever it picks by itself.
2. The scene played on screen, once as the panel picks it and once at each level: how far apart its frames came
   (the app's own clock), and the window's own drawing over it (gfxinfo).

The goal: 60 a second, never under 30. A frame has 16.6 ms; the app takes a level whose dearest moment is under 10.5.
Uses the package's own activity; `--package` and `--activity` for another app than the S1's.
"""
import argparse
import json
import re
import subprocess
import sys
import time

LEVELS = ('FULL', 'GOOD', 'LEAN', 'BARE')


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument('serial')
    p.add_argument('--package', default='sh.edm.s1kiosk')
    p.add_argument('--activity', default='sh.edm.s1kiosk.MainActivity')
    p.add_argument('--levels', default=','.join(LEVELS))
    p.add_argument('--out', help='also write everything here, as JSON')
    a = p.parse_args()

    def shell(cmd, check=True):
        r = subprocess.run(['adb', '-s', a.serial, 'shell', cmd], capture_output=True, text=True, timeout=60)
        if check and r.returncode:
            sys.exit(f'{cmd}: {r.stderr.strip() or r.stdout.strip()}')
        return r.stdout

    def start(extras):
        shell(f'am start -n {a.package}/{a.activity} {extras}')

    def said(since):
        out = shell("logcat -d -v raw -s Glassworks.Welcome:V", check=False).splitlines()
        return [line for line in out if line.strip()][since:]

    def until(since, done, seconds):
        end = time.time() + seconds
        while time.time() < end:
            lines = said(since)
            if any(done(line) for line in lines):
                return lines
            time.sleep(1)
        sys.exit(f'nothing after {seconds} s; the panel said: {said(since)[-3:]}')

    found = {'costs': {}, 'played': {}}
    n = len(said(0))
    start('--ez show_setup true --es setup_step welcome --ez welcome_measure true')
    lines = until(n, lambda line: 'measure: done' in line or 'no OpenGL' in line, 120)
    print(next((line for line in lines if ', ' in line and 'measure' in line), ''))
    for line in lines:
        m = re.match(r'measure: (\w+) at ([\d.]+): ([\d.E-]+) ms, ([\d.E-]+)', line)
        if m:
            found['costs'].setdefault(m[1], {})[m[2]] = [float(m[3]), float(m[4])]
    if found['costs']:
        times = list(next(iter(found['costs'].values())))
        print('ms a frame at'.ljust(16) + ''.join(t.rjust(8) for t in times))
        for level, c in found['costs'].items():
            print(level.ljust(16) + ''.join(f'{c[t][0]:8.1f}' for t in times))
        print('to work it out'.ljust(16) + ''.join(f"{found['costs'][next(iter(found['costs']))][t][1]:8.1f}" for t in times))

    for level in ['', *[x for x in a.levels.split(',') if x]]:
        n = len(said(0))
        shell(f'dumpsys gfxinfo {a.package} reset', check=False)
        start('--ez show_setup true --es setup_step welcome' + (f' --es welcome_level {level}' if level else ''))
        until(n, lambda line: 'dearest' in line or "can't" in line, 30)
        time.sleep(7)
        window = shell(f'dumpsys gfxinfo {a.package}', check=False)
        start('--ez show_setup false')
        time.sleep(1.5)
        lines = said(n)
        ui = {k: v for k, v in re.findall(r'(Total frames rendered|Janky frames|50th percentile|95th percentile): ([^\n]+)', window)}
        found['played'][level or 'as it picks'] = {'glass': lines, 'window': ui}
        print(f"\n{level or 'as it picks'}")
        for line in lines:
            print('  ' + line)
        print('  the window over it: ' + ', '.join(f'{k.lower()} {v}' for k, v in ui.items()))
    if a.out:
        with open(a.out, 'w') as f:
            json.dump(found, f, indent=1)


if __name__ == '__main__':
    main()
