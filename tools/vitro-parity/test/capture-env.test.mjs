// The reference capture's check that its browser draws HA's page as a panel does (lib/browser.mjs, #1869): overlay
// scrollbars, a CJK font, a weight-matched "⸱" (U+2E31, #2907) and Android's Hebrew and Thai faces (#3086, #3144). The measurements are METIS's (WSL Ubuntu 24.04,
// Playwright's Chromium 141, 2026-12-10 and 17) before and after, and a Mac's. Pure: no browser;
// capture-env.e2e.test.mjs measures a real one.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { captureArgs, captureEnvProblems, fontArgs, newCaptureContext } from '../lib/browser.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));

// "⸱" in the "Noto" U+2E31 fallback (u2e31_fallback.py): AOSP Roboto's 390, 471 and 545 units of 2048 at 12 px,
// against Ubuntu's DejaVu Sans missing-glyph box (METIS, Playwright's Chromium, 2026-12-17). Without the fallback,
// "Noto" is no font at all and "⸱" is that box at every weight.
const BOX = 7.201171875;
const joiner = (a400, a500, a700, missing = BOX) => ({
  400: { advance: a400, missing }, 500: { advance: a500, missing }, 700: { advance: a700, missing },
});
const JOINER = joiner(2.28515625, 2.759765625, 3.193359375);
const NO_JOINER = joiner(BOX, BOX, BOX);
// "ל" at 100 px in "Noto Sans Hebrew": Android 10's faces (1085 and 1171 units of 2048), and without the font the
// canvas's fallback, Ubuntu's DejaVu Sans (METIS, Playwright's Chromium, 2026-12-19).
const HEBREW = { 400: 52.978515625, 700: 57.177734375 };
const DEJAVU = { 400: 56.84375, 700: 60.5 };
const THAI = { 400: 61.71875, 700: 65.185546875 };
const panel = (env) => ({ joiner: JOINER, hebrew: HEBREW, thai: THAI, ...env });

test('capture keeps GeckoView’s light preference even for a dark dashboard (#3289)', () => {
  const browser = { newContext: (options) => options };
  for (const colorScheme of ['dark', 'light']) {
    const options = newCaptureContext(browser, { colorScheme, hasTouch: true });
    assert.equal(options.colorScheme, 'light');
    assert.equal(options.hasTouch, true);
  }
});

test('a panel-like browser: overlay scrollbars and a full-width "国"', () => {
  assert.deepEqual(captureEnvProblems(panel({ gutter: 0, cjkAdvance: 12 })), []);
  // A Mac's "国" (PingFang) is 12.25 px at 12 px; a CJK glyph is about one em wide in every font a panel or host has.
  assert.deepEqual(captureEnvProblems(panel({ gutter: 0, cjkAdvance: 12.25 }), 'darwin'), []);
  assert.deepEqual(captureEnvProblems(panel({ gutter: 0, cjkAdvance: 12.4 })), []);
  assert.deepEqual(captureEnvProblems(panel({ gutter: 0, cjkAdvance: 11.6 })), []);
});

test('Linux Chromium\'s classic scrollbar gutter fails the capture, naming the feature', () => {
  const problems = captureEnvProblems(panel({ gutter: 10, cjkAdvance: 12 }), 'linux');
  assert.equal(problems.length, 1);
  assert.match(problems[0], /scrollbars take 10 px/);
  assert.match(problems[0], /FluentOverlayScrollbar/);
});

test('on a Mac the gutter means the system shows scroll bars always; the Linux feature is no help there', () => {
  const problems = captureEnvProblems(panel({ gutter: 15, cjkAdvance: 12.25 }), 'darwin');
  assert.equal(problems.length, 1);
  assert.match(problems[0], /scrollbars take 15 px/);
  assert.match(problems[0], /Show scroll bars/);
  assert.doesNotMatch(problems[0], /FluentOverlayScrollbar/);
});

test('no CJK font fails the capture, naming the font to install', () => {
  const problems = captureEnvProblems(panel({ gutter: 0, cjkAdvance: 7.201171875 }), 'linux');
  assert.equal(problems.length, 1);
  assert.match(problems[0], /"国" is 7\.20 px wide/);
  assert.match(problems[0], /fonts-noto-cjk/);
  assert.equal(captureEnvProblems(panel({ gutter: 0, cjkAdvance: 13 })).length, 1);
});

test('both at once, as METIS was', () => {
  assert.equal(captureEnvProblems(panel({ gutter: 10, cjkAdvance: 7.2 })).length, 2);
});

test('a measurement that is missing fails rather than passes', () => {
  assert.equal(captureEnvProblems({}).length, 5);
  assert.equal(captureEnvProblems({ gutter: Number.NaN, cjkAdvance: Number.NaN }).length, 5);
  const nan = { advance: Number.NaN, missing: Number.NaN };
  assert.equal(captureEnvProblems(panel({ gutter: 0, cjkAdvance: 12, joiner: { 400: nan, 500: nan, 700: nan } })).length, 1);
});

test('no U+2E31 fallback fails the capture, naming the builder and FONTCONFIG_FILE (#2907)', () => {
  const problems = captureEnvProblems({ gutter: 0, cjkAdvance: 12, hebrew: HEBREW, thai: THAI, joiner: NO_JOINER }, 'linux');
  assert.equal(problems.length, 1);
  assert.match(problems[0], /"⸱" \(U\+2E31\) at 12 px in "Noto" is 7\.20 px at 400, 7\.20 at 500 and 7\.20 at 700/);
  assert.match(problems[0], /not 2\.29, 2\.76 and 3\.19 \(AOSP Roboto's 390, 471 and 545 units of 2048/);
  assert.match(problems[0], /a missing glyph is 7\.20/);
  assert.match(problems[0], /u2e31_fallback\.py/);
  assert.match(problems[0], /FONTCONFIG_FILE/);
});

test('a U+2E31 fallback that one weight lacks, or that ignores weight, fails too', () => {
  const half = { ...JOINER, 700: NO_JOINER[700] };
  assert.equal(captureEnvProblems({ gutter: 0, cjkAdvance: 12, hebrew: HEBREW, thai: THAI, joiner: half }).length, 1);
  // A real glyph at both weights but the same advance: the Regular dot in bold text, 0.85 px short on a bold chip.
  const flat = { ...JOINER, 700: { ...JOINER[400] } };
  assert.equal(captureEnvProblems({ gutter: 0, cjkAdvance: 12, hebrew: HEBREW, thai: THAI, joiner: flat }).length, 1);
});

test('a "Noto" with plausible but wrong U+2E31 advances fails: only AOSP Roboto\'s pass, within 0.02 px', () => {
  assert.equal(captureEnvProblems({ gutter: 0, cjkAdvance: 12, hebrew: HEBREW, thai: THAI, joiner: joiner(2.0, 2.5, 3.0) }).length, 1);
  assert.equal(captureEnvProblems({ gutter: 0, cjkAdvance: 12, hebrew: HEBREW, thai: THAI, joiner: joiner(2.3, 2.77, 3.2) }).length, 0);
  assert.equal(captureEnvProblems({ gutter: 0, cjkAdvance: 12, hebrew: HEBREW, thai: THAI, joiner: joiner(2.31, 2.76, 3.19) }).length, 1);
});

test('no Noto Sans Hebrew fails the capture, naming the installer and FONTCONFIG_FILE (#3086)', () => {
  const problems = captureEnvProblems(panel({ gutter: 0, cjkAdvance: 12, hebrew: DEJAVU }), 'linux');
  assert.equal(problems.length, 1);
  assert.match(problems[0], /"ל" at 100 px in "Noto Sans Hebrew" is 56\.84 px at 400 and 60\.50 at 700, not 52\.98 and 57\.18/);
  assert.match(problems[0], /u2e31_fallback\.py/);
  assert.match(problems[0], /FONTCONFIG_FILE/);
  assert.equal(captureEnvProblems(panel({ gutter: 0, cjkAdvance: 12, hebrew: undefined })).length, 1);
  assert.equal(captureEnvProblems(panel({ gutter: 0, cjkAdvance: 12, hebrew: { 400: Number.NaN, 700: Number.NaN } })).length, 1);
});

test('a Noto Sans Hebrew without its Bold face, or another version, fails too; half a pixel passes', () => {
  // Bold Hebrew drawn from the Regular face: GeckoView draws Android's Bold.
  assert.equal(captureEnvProblems(panel({ gutter: 0, cjkAdvance: 12, hebrew: { 400: HEBREW[400], 700: HEBREW[400] } })).length, 1);
  assert.equal(captureEnvProblems(panel({ gutter: 0, cjkAdvance: 12, hebrew: { 400: 54, 700: HEBREW[700] } })).length, 1);
  // Linux Chromium's whole-pixel advances before revision 4: 53 and 57.
  assert.equal(captureEnvProblems(panel({ gutter: 0, cjkAdvance: 12, hebrew: { 400: 53, 700: 57 } })).length, 0);
});

test('a fallback without a Medium face fails: Mushroom draws some text at 500', () => {
  // No Medium face: 500 resolves to the Regular glyph (or the Bold one), which the capture would draw silently.
  assert.equal(captureEnvProblems({ gutter: 0, cjkAdvance: 12, hebrew: HEBREW, thai: THAI, joiner: joiner(2.28515625, 2.28515625, 3.193359375) }).length, 1);
  assert.equal(captureEnvProblems({ gutter: 0, cjkAdvance: 12, hebrew: HEBREW, thai: THAI, joiner: joiner(2.28515625, 3.193359375, 3.193359375) }).length, 1);
});

/** The features playwright-core's own launch enables (`--enable-features=…` in its chromiumSwitches.js). */
function playwrightEnabledFeatures() {
  const require = createRequire(import.meta.url);
  const root = dirname(require.resolve('playwright-core/package.json'));
  const src = readFileSync(join(root, 'lib', 'server', 'chromium', 'chromiumSwitches.js'), 'utf8');
  const found = [...src.matchAll(/"--enable-features=([^"]+)"/g)].flatMap((m) => m[1].split(','));
  assert.ok(found.length, 'playwright-core enables no features any more: check captureArgs against its switches');
  return found;
}

test('the capture asks for overlay scrollbars in one --enable-features that keeps Playwright\'s own', () => {
  // Chromium keeps only the last --enable-features: a second one drops what Playwright enabled (#1870's review).
  const args = captureArgs({});
  const enables = args.filter((a) => a.startsWith('--enable-features='));
  assert.equal(enables.length, 1, JSON.stringify(args));
  const features = enables[0].slice('--enable-features='.length).split(',');
  assert.ok(features.includes('FluentOverlayScrollbar'));
  for (const f of playwrightEnabledFeatures()) assert.ok(features.includes(f), `${f} (Playwright's) is kept`);
});

test('with PLAYWRIGHT_LEGACY_SCREENSHOT, as Playwright, it leaves the new screenshot surface out', () => {
  assert.deepEqual(captureArgs({ PLAYWRIGHT_LEGACY_SCREENSHOT: '1' }), ['--enable-features=FluentOverlayScrollbar']);
});

test('revision 4 checks the joiner and CJK fonts while revision 5 also requires Hebrew and Thai', () => {
  const env = panel({ gutter: 0, cjkAdvance: 12, hebrew: {}, thai: {} });
  assert.deepEqual(captureEnvProblems(env, 'linux', 4), []);
  const problems = captureEnvProblems(env, 'linux', 5);
  assert.equal(problems.length, 2);
  assert.ok(problems.some((p) => p.includes('Noto Sans Hebrew')));
  assert.ok(problems.some((p) => p.includes('Noto Sans Thai')));
  assert.equal(captureEnvProblems({ ...env, joiner: NO_JOINER }, 'linux', 4).length, 1);
  assert.equal(captureEnvProblems({ ...env, cjkAdvance: 7 }, 'linux', 4).length, 1);
});

test('the fractional advance flag is confined to revision 4', () => {
  for (const revision of [undefined, 1, 2, 3]) assert.deepEqual(fontArgs(revision), []);
  assert.deepEqual(fontArgs(4), ['--font-render-hinting=none']);
});

test('capture.mjs launches its browser with launchForCapture and checks it before drawing a page', () => {
  const src = readFileSync(join(HERE, '..', 'capture.mjs'), 'utf8');
  assert.match(src, /import \{[^}]*\bcheckCaptureEnv\b[^}]*\blaunchForCapture\b[^}]*\} from '\.\/lib\/browser\.mjs'/);
  assert.doesNotMatch(src, /\blaunch\(/, 'capture.mjs launches no browser without the capture\'s args');
  const launchAt = src.indexOf('const browser = await launchForCapture(captureEnv)');
  const checkAt = src.indexOf('await checkCaptureEnv(browser, captureEnv)');
  const firstPage = src.indexOf('await newPage(browser');
  assert.ok(launchAt > 0, 'capture() launches with launchForCapture');
  assert.ok(checkAt > launchAt && checkAt < firstPage, 'the check runs after the launch and before the first page');
});

test('one U+2E31 fallback for every host: the script\'s pins and CI\'s build agree (#2907)', () => {
  const script = readFileSync(join(HERE, '..', 'u2e31_fallback.py'), 'utf8');
  const fonttools = script.match(/^FONTTOOLS = '([\d.]+)'$/m)?.[1];
  assert.ok(fonttools, 'u2e31_fallback.py pins fontTools');
  assert.match(script, /^ROBOTO_SHA256 = '[0-9a-f]{64}'$/m, 'the Roboto download is checked by sha256');
  assert.match(script, /^FAMILY = 'Noto'$/m, 'named Noto, so HA\'s font stack reaches it by weight');
  const requirements = readFileSync(join(HERE, '..', 'u2e31-requirements.txt'), 'utf8');
  const lockPin = requirements.match(/^fonttools==([\d.]+) \\$/m)?.[1];
  assert.equal(lockPin, fonttools, 'the lock installs the fontTools the script pins');
  const workflow = readFileSync(join(HERE, '..', '..', '..', '.github', 'workflows', 'pr.yml'), 'utf8');
  const build = workflow.indexOf('tools/vitro-parity/u2e31_fallback.py "$RUNNER_TEMP/u2e31"');
  const check = workflow.indexOf('run: node --test tools/vitro-parity/test/capture-env.e2e.test.mjs');
  assert.ok(build > 0 && build < check, 'CI builds the fallback before the capture browser check');
  const buildStep = workflow.slice(workflow.lastIndexOf('- name:', build), build);
  const locked = /--require-hashes --only-binary :all: \\\n\s+-r tools\/vitro-parity\/u2e31-requirements\.txt/;
  assert.match(buildStep, locked, 'with the locked fontTools');
  const step = workflow.slice(workflow.lastIndexOf('- name:', check), check);
  const conf = /FONTCONFIG_FILE: \$\{\{ runner\.temp \}\}\/u2e31\/fonts\.conf/;
  assert.match(step, conf, 'the check step, and only it, uses the fallback');
  assert.equal(workflow.split('FONTCONFIG_FILE:').length - 1, 1);
});

test('missing Thai glyphs and a Regular face used for Bold stop capture (#3144)', () => {
  const check = (thai) => captureEnvProblems(panel({ gutter: 0, cjkAdvance: 12, thai }));
  const boxes = check({ 400: 44.3359375, 700: 44.3359375 });
  assert.equal(boxes.length, 1);
  assert.match(boxes[0], /Noto Sans Thai.*u2e31_fallback.py.*FONTCONFIG_FILE/);
  assert.equal(check(undefined).length, 1);
  assert.equal(check({ 400: THAI[400], 700: THAI[400] }).length, 1);
  assert.deepEqual(check({ 400: 62, 700: 65 }), []);
});
