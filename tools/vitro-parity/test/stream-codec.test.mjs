// The host capture's browser (Playwright's HeadlessChrome) plays no H.264, so it asks the fake for the camera still's
// VP9 rendition; the device run asks for nothing and keeps H.264, its bytes and its HLS path as before (#2943).
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const source = (f) => readFileSync(fileURLToPath(new URL(`../${f}`, import.meta.url)), 'utf8');

test("the host capture asks the fake for the still's VP9 rendition (#2943)", () => {
  assert.match(source('capture.mjs'), /fakePost\('\/vitro-parity\/home', \{ \.\.\.home, fixtures_dir: join\(corpusRoot, 'fixtures'\), dashboard, stream_codec: 'vp9' \}\)/);
});

test('the device run asks for no codec: it keeps H.264 (#2943)', () => {
  const device = source('device.mjs');
  assert.match(device, /f\.post\('\/vitro-parity\/home', \{/);
  assert.doesNotMatch(device, /stream_codec/);
});
