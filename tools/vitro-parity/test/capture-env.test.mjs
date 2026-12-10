// The reference capture's check that its browser draws HA's page as a panel does (lib/browser.mjs, #1869): overlay
// scrollbars and a CJK font. The measurements are METIS's (WSL Ubuntu 24.04, Playwright's Chromium 141, 2026-12-10)
// before and after. Pure: no browser; capture-env.e2e.test.mjs measures a real one.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { CAPTURE_ARGS, captureEnvProblems } from '../lib/browser.mjs';

test('a panel-like browser: overlay scrollbars and a full-width "国"', () => {
  assert.deepEqual(captureEnvProblems({ gutter: 0, cjkAdvance: 12 }), []);
  // Fonts round their advances a little; a CJK glyph is one em wide in every one the panels or hosts have.
  assert.deepEqual(captureEnvProblems({ gutter: 0, cjkAdvance: 12.4 }), []);
  assert.deepEqual(captureEnvProblems({ gutter: 0, cjkAdvance: 11.6 }), []);
});

test('Linux Chromium\'s classic scrollbar gutter fails the capture', () => {
  const problems = captureEnvProblems({ gutter: 10, cjkAdvance: 12 });
  assert.equal(problems.length, 1);
  assert.match(problems[0], /scrollbars take 10 px/);
  assert.match(problems[0], /FluentOverlayScrollbar/);
});

test('no CJK font fails the capture, naming the font to install', () => {
  const problems = captureEnvProblems({ gutter: 0, cjkAdvance: 7.201171875 });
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

test('the capture asks Chromium for overlay scrollbars', () => {
  assert.ok(CAPTURE_ARGS.includes('--enable-features=FluentOverlayScrollbar'));
});
