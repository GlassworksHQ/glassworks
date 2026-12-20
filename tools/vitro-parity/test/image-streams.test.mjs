// HA's MJPEG camera stream (`/api/camera_proxy_stream/…`) answers 200 `multipart/x-mixed-replace`: the browser shows
// each part as the <img>'s picture and the response never ends. The capture took any 2xx image that isn't `image/*`
// for a picture HA didn't get, so the refs that show the playing stream listed it in imagesHaMissing, and Vitro
// failing to load it would have been excused (#2948 review). A stream is HA's picture once a part has decoded.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { imageOutcomes, imageResponse, haMissing } from '../lib/images.mjs';

const STREAM = '/api/camera_proxy_stream/camera.front_porch';
const onHa = (url) => { try { const u = new URL(url); return u.origin === 'http://ha.test' ? u.pathname : null; } catch { return null; } };
const on = (p) => `http://ha.test${p}?token=parity-fixture-token`;

test('an MJPEG stream answers as a stream, a picture as loaded, an error or a page as failed (#2948 review)', () => {
  assert.equal(imageResponse(200, 'multipart/x-mixed-replace;boundary=frame'), 'stream');
  assert.equal(imageResponse(200, 'Multipart/X-Mixed-Replace; boundary=frame'), 'stream');
  assert.equal(imageResponse(200, 'image/jpeg'), 'loaded');
  assert.equal(imageResponse(200, 'text/html; charset=utf-8'), 'failed');
  assert.equal(imageResponse(404, 'image/png'), 'failed');
  assert.equal(imageResponse(302, ''), null);
});

test('a stream clears an earlier failure, and its request ending when the page moves on adds none (#2948 review)', () => {
  const t = imageOutcomes();
  t.failure([STREAM]);
  t.stream([STREAM]);
  assert.equal(t.failed.has(STREAM), false);
  assert.equal(t.streams.has(STREAM), true);
  // The never-ending response is aborted when the dialog closes or the page navigates.
  t.failure([STREAM], true);
  assert.equal(t.failed.has(STREAM), false);
  // A picture's own request aborted is still HA's missing picture, and a stream that errors is too.
  t.failure(['/local/a.png'], true);
  assert.equal(t.failed.has('/local/a.png'), true);
  t.failure([STREAM]);
  assert.equal(t.failed.has(STREAM), true);
});

test('a drawn stream is HA-missing only while it has shown no picture (#2948 review)', () => {
  const t = imageOutcomes();
  t.stream([STREAM]);
  assert.deepEqual(haMissing({ drawn: [on(STREAM)], broken: [], blank: [] }, t, onHa), []);
  assert.deepEqual(haMissing({ drawn: [on(STREAM)], broken: [], blank: [on(STREAM)] }, t, onHa), [STREAM]);
  // A picture still loading at the shot is as before: not HA-missing. A failed or undecodable one is.
  assert.deepEqual(haMissing({ drawn: [on('/local/slow.png')], broken: [], blank: [on('/local/slow.png')] }, t, onHa), []);
  t.failure(['/local/gone.png']);
  assert.deepEqual(haMissing({ drawn: [on('/local/gone.png')], broken: [on('/local/bad.png')], blank: [] }, t, onHa), ['/local/bad.png', '/local/gone.png']);
});

test('the capture classifies image responses and lists HA-missing pictures through these helpers (#2948 review)', () => {
  const capture = readFileSync(fileURLToPath(new URL('../capture.mjs', import.meta.url)), 'utf8');
  assert.match(capture, /import \{[^}]*\bimageResponse\b[^}]*\bhaMissing\b[^}]*\} from '\.\/lib\/images\.mjs'|import \{[^}]*\bhaMissing\b[^}]*\bimageResponse\b[^}]*\} from '\.\/lib\/images\.mjs'/);
  assert.match(capture, /imageResponse\(res\.status\(\), res\.headers\(\)\['content-type'\]\)/);
  assert.match(capture, /images\.failure\(onOrigin\(urls\), \/ERR_ABORTED\/\.test\(/);
  assert.match(capture, /const failedDrawn = haMissing\(drawn, images, onHa\)/);
  // The page reports a drawn <img> with no picture yet.
  assert.match(capture, /blank\.add\(e\.currentSrc\)/);
});
