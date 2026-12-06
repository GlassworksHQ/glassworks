#!/usr/bin/env python3
"""A mutation check of the device probe's text masks and painted colors (MIT).

Takes one condition at a time out of tools/vitro-parity/lib/devicepage.mjs, runs the probe's Chromium tests
(test/devicepage.e2e.test.mjs, GW_VITRO_DEVICEPAGE_E2E=1), and prints which tests fail for each mutant, then runs them
on the file as it was. A mutant no test fails is a condition no test pins (or one that can't change a result: taking
opacity out of `stacks` changes nothing, since a faded text is already "unknown: opacity").
(vitro-device-parity.md, "A card's score and its place on the screen".)

Touches: lib/devicepage.mjs, rewritten for each mutant and put back as it was at the end, even when interrupted (keep
the checkout's other changes committed or stashed while it runs). A throwaway headless Chromium per test. No device,
no network.

    (cd tools/vitro-parity && npm ci) && python3 -I tools/vitro-parity/debug/probe_mutants.py
"""
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PROBE = os.path.join(HERE, 'lib', 'devicepage.mjs')

# (name, the text in lib/devicepage.mjs, what the mutant has there instead)
MUTANTS = [
    ('masks on a line an ellipsis cuts', 'cutLines.has(c.line) || ', ''),
    ('a faded text', "      if (parseFloat(es.opacity) < 1) why = why || 'opacity';\n", ''),
    ('a translucent text color', "    if (overlay && c.a < 1) why = why || 'a translucent text color';\n", ''),
    ('several overlays', "        else if (overlay) reason = 'several overlays';\n", ''),
    ('a partial fill', " reason = 'a partial fill';", ' reason = null;'),
    ('a static owner', "        else if (es.position === 'static') reason = 'a static owner';\n", ''),
    ('a pseudo-element not absolute', "        else if (ps.position !== 'absolute') reason = `a ${ps.position} pseudo-element`;\n", ''),
    ('a transform', " reason = 'a transform';", ' reason = null;'),
    ('past a stacking context', '        if (past) reason = `past ${past}`;', '        if (false) reason = `past ${past}`;'),
    ('a container query box', "\n    || (es.containerType && es.containerType !== 'normal');", ';'),
    ('opacity in stacks (no result changes)', 'parseFloat(es.opacity) < 1 || es.transform', 'es.transform'),
]


def run():
    r = subprocess.run(['node', '--test', 'test/devicepage.e2e.test.mjs'], cwd=HERE, capture_output=True, text=True,
                       env={**os.environ, 'GW_VITRO_DEVICEPAGE_E2E': '1'})
    lines = (r.stdout + r.stderr).splitlines()
    fails = sorted({l[2:].split(' (')[0] for l in lines if l.startswith('✖ ') and 'failing tests' not in l})
    counts = ' '.join(l for l in lines if l.startswith('ℹ pass') or l.startswith('ℹ fail'))
    return fails, counts


def main():
    keep = open(PROBE, encoding='utf-8', newline='').read()
    missing = [name for name, a, _ in MUTANTS if keep.count(a) != 1]
    if missing:
        sys.exit(f'lib/devicepage.mjs no longer holds the conditions for: {", ".join(missing)}')
    try:
        for name, a, b in MUTANTS:
            with open(PROBE, 'w', encoding='utf-8', newline='') as f:
                f.write(keep.replace(a, b))
            fails, counts = run()
            print(f'== mutant: {name}: {counts}')
            for t in fails:
                print(f'     ✖ {t}')
    finally:
        with open(PROBE, 'w', encoding='utf-8', newline='') as f:
            f.write(keep)
    fails, counts = run()
    print(f'== as it is: {counts}')
    return 1 if fails else 0


if __name__ == '__main__':
    sys.exit(main())
