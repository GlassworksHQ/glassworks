// The reference capture's check that its browser draws HA's page as a panel does (lib/browser.mjs, #1869): overlay
// scrollbars and a CJK font. The measurements are METIS's (WSL Ubuntu 24.04, Playwright's Chromium 141, 2026-12-10)
// before and after, and a Mac's. Pure: no browser; capture-env.e2e.test.mjs measures a real one.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { captureArgs, captureEnvProblems, fontArgs } from '../lib/browser.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));

test('a panel-like browser: overlay scrollbars and a full-width "国"', () => {
  assert.deepEqual(captureEnvProblems({ gutter: 0, cjkAdvance: 12 }), []);
  // A Mac's "国" (PingFang) is 12.25 px at 12 px; a CJK glyph is about one em wide in every font a panel or host has.
  assert.deepEqual(captureEnvProblems({ gutter: 0, cjkAdvance: 12.25 }, 'darwin'), []);
  assert.deepEqual(captureEnvProblems({ gutter: 0, cjkAdvance: 12.4 }), []);
  assert.deepEqual(captureEnvProblems({ gutter: 0, cjkAdvance: 11.6 }), []);
});

test('Linux Chromium\'s classic scrollbar gutter fails the capture, naming the feature', () => {
  const problems = captureEnvProblems({ gutter: 10, cjkAdvance: 12 }, 'linux');
  assert.equal(problems.length, 1);
  assert.match(problems[0], /scrollbars take 10 px/);
  assert.match(problems[0], /FluentOverlayScrollbar/);
});

test('on a Mac the gutter means the system shows scroll bars always; the Linux feature is no help there', () => {
  const problems = captureEnvProblems({ gutter: 15, cjkAdvance: 12.25 }, 'darwin');
  assert.equal(problems.length, 1);
  assert.match(problems[0], /scrollbars take 15 px/);
  assert.match(problems[0], /Show scroll bars/);
  assert.doesNotMatch(problems[0], /FluentOverlayScrollbar/);
});

test('no CJK font fails the capture, naming the font to install', () => {
  const problems = captureEnvProblems({ gutter: 0, cjkAdvance: 7.201171875 }, 'linux');
  assert.equal(problems.length, 1);
  assert.match(problems[0], /"国" is 7\.20 px wide/);
  assert.match(problems[0], /fonts-noto-cjk/);
  assert.equal(captureEnvProblems({ gutter: 0, cjkAdvance: 13 }).length, 1);
});

test('both at once, as METIS was', () => {
  assert.equal(captureEnvProblems({ gutter: 10, cjkAdvance: 7.2 }).length, 2);
});

test('a measurement that is missing fails rather than passes', () => {
  assert.equal(captureEnvProblems({}).length, 2);
  assert.equal(captureEnvProblems({ gutter: Number.NaN, cjkAdvance: Number.NaN }).length, 2);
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

test('the fractional advance flag is confined to revision 4', () => {
  for (const revision of [undefined, 1, 2, 3]) assert.deepEqual(fontArgs(revision), []);
  assert.deepEqual(fontArgs(4), ['--font-render-hinting=none']);
});

test('capture.mjs launches its browser with launchForCapture and checks it before drawing a page', () => {
  const src = readFileSync(join(HERE, '..', 'capture.mjs'), 'utf8');
  assert.match(src, /import \{[^}]*\bcheckCaptureEnv\b[^}]*\blaunchForCapture\b[^}]*\} from '\.\/lib\/browser\.mjs'/);
  assert.doesNotMatch(src, /\blaunch\(/, 'capture.mjs launches no browser without the capture\'s args');
  const launchAt = src.indexOf('const browser = await launchForCapture(captureEnv)');
  const checkAt = src.indexOf('await checkCaptureEnv(browser)');
  const firstPage = src.indexOf('await newPage(browser');
  assert.ok(launchAt > 0, 'capture() launches with launchForCapture');
  assert.ok(checkAt > launchAt && checkAt < firstPage, 'the check runs after the launch and before the first page');
});
