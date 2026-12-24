#!/usr/bin/env python3
"""A mutation check of the device probe's text masks and painted colors (MIT).

Takes one condition at a time out of tools/vitro-parity/lib/devicepage.mjs, runs the probe's Chromium tests
(test/devicepage.e2e.test.mjs, GW_VITRO_DEVICEPAGE_E2E=1), and prints which tests fail for each mutant, then runs them
on the file as it was. Each run is read twice, with the spec reporter (the failing tests' names) and the TAP reporter
(Node's own totals), named explicitly since Node picks TAP for piped output before 23, and a run whose two counts
disagree, or whose exit code says it failed with no failing test read, stops the check instead of reading as caught or
as passing. A mutant no test fails is a condition no test pins (or one that can't change a result: taking
opacity out of `stacks` changes nothing, since a faded text is already "unknown: opacity").
(vitro-device-parity.md, "A card's score and its place on the screen".)

Touches: lib/devicepage.mjs, rewritten for each mutant and put back as it was at the end, even when interrupted or killed (keep
the checkout's other changes committed or stashed while it runs). A throwaway headless Chromium per test. No device,
no network.

    (cd tools/vitro-parity && npm ci) && python3 -I tools/vitro-parity/debug/probe_mutants.py
"""
import os
import signal
import subprocess
import sys

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PROBE = os.path.join(HERE, 'lib', 'devicepage.mjs')

# (name, the text in lib/devicepage.mjs, what the mutant has there instead)
MUTANTS = [
    ('masks on a line an ellipsis cuts', 'cutLines.has(c.line) || ', ''),
    ('masks past the "…" on a line the clip shows a sliver of', 'if (!clipped[i] || unseen[i] || ', 'if (!clipped[i] || '),
    ('one mask over two slivers', 'const p = peeks.get(c.line);', 'const p = peeks.get(0);'),
    ('a hidden fill', "        if (ps.visibility !== 'visible') continue;\n", ''),
    ('a filter', " reason = 'a filter';", ' reason = null;'),
    ('text past its fill', " reason = 'text past its fill';", ' reason = null;'),
    ('a clip or mask', " reason = 'a clip or mask';", ' reason = null;'),
    ('a rounded corner', " reason = 'a rounded corner';", ' reason = null;'),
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


def node(reporter):
    return subprocess.run(['node', '--test', f'--test-reporter={reporter}', 'test/devicepage.e2e.test.mjs'], cwd=HERE,
                          capture_output=True, text=True, env={**os.environ, 'GW_VITRO_DEVICEPAGE_E2E': '1'})


def total(lines, prefix, name):
    got = [l for l in lines if l.startswith(f'{prefix}{name} ')]
    return int(got[-1].split()[-1]) if got else None


def run():
    """The failing tests' names and the pass and fail counts, read both ways and checked against each other."""
    spec = node('spec')
    lines = (spec.stdout + spec.stderr).splitlines()
    fails = sorted({l[2:].split(' (')[0] for l in lines if l.startswith('✖ ') and 'failing tests' not in l})
    counts = (total(lines, 'ℹ ', 'pass'), total(lines, 'ℹ ', 'fail'))
    tap = node('tap')
    tlines = (tap.stdout + tap.stderr).splitlines()
    tcounts = (total(tlines, '# ', 'pass'), total(tlines, '# ', 'fail'))
    if None in counts or counts != tcounts or (spec.returncode != 0) != (counts[1] > 0) or len(fails) != counts[1]:
        sys.exit(f'the test run could not be read: spec {counts} with {len(fails)} failing named (exit {spec.returncode}), '
                 f'tap {tcounts} (exit {tap.returncode})\n' + '\n'.join(lines[-30:]))
    return fails, f'pass {counts[0]} fail {counts[1]} (tap: pass {tcounts[0]} fail {tcounts[1]})'


def main():
    # Killed (a timeout's SIGTERM) as well as interrupted, the probe is put back: `finally` runs on SystemExit.
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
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
