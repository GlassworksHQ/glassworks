// HA's computeMJPEGStreamUrl draws a camera's MJPEG stream only with an `access_token` in its state (frontend 20261125.1:
// `e.attributes.access_token ? "/api/camera_proxy_stream/…?token=…" : void 0`). The device batches gave a More Info
// camera one (the fictional entity id), the host capture didn't: its refs stayed black at "Connecting" (#2938). One
// helper now gives it on both paths.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { withMjpegToken } from '../lib/batches.mjs';

const camera = 'camera.front_porch';
const fixture = (attributes) => ({ states: { [camera]: { state: 'idle', attributes: { friendly_name: 'Front Porch Camera', ...attributes } } } });

test('a More Info camera without a stream gets a made-up access token, the one its MJPEG stream needs (#2938)', () => {
  const fx = fixture({ supported_features: 0 });
  const out = withMjpegToken(camera, fx);
  // An obviously made-up token, never shaped like a real one (hard rule 2), the same on both paths.
  assert.equal(out.states[camera].attributes.access_token, 'parity-fixture-token');
  // The case's own fixture is left as it was: a copy is changed.
  assert.equal(fx.states[camera].attributes.access_token, undefined);
});

test("a STREAM camera, one with a token already, a card case and a camera the fixture lacks are left alone (#2938)", () => {
  const stream = fixture({ supported_features: 2 });
  assert.equal(withMjpegToken(camera, stream).states[camera].attributes.access_token, undefined);
  const own = fixture({ supported_features: 0, access_token: 'rotated' });
  assert.equal(withMjpegToken(camera, own).states[camera].attributes.access_token, 'rotated');
  const plain = fixture({ supported_features: 0 });
  assert.equal(withMjpegToken(undefined, plain), plain);
  assert.equal(withMjpegToken('light.kitchen', plain), plain);
  assert.equal(withMjpegToken('camera.not_here', plain), plain);
});

test('an unavailable camera gets no token: HA keeps a camera\'s access_token in its state attributes, which an unavailable entity drops (#2938)', () => {
  // HA core (Entity._async_calculate_state) writes only capability and generic attributes (friendly_name,
  // entity_picture, supported_features) for an unavailable entity; Camera.state_attributes, where access_token lives,
  // isn't there. So HA's player has no MJPEG URL for it and stays at "Connecting" (more-info-camera-unavailable).
  const fx = { states: { [camera]: { state: 'unavailable', attributes: { friendly_name: 'Front Porch Camera', supported_features: 0 } } } };
  assert.equal(withMjpegToken(camera, fx), fx);
  const idle = fixture({ supported_features: 0 });
  assert.equal(withMjpegToken(camera, idle).states[camera].attributes.access_token, 'parity-fixture-token');
});

test("the host capture gives the fake the case's fixture through the same helper as the device batches (#2938)", () => {
  const capture = readFileSync(fileURLToPath(new URL('../capture.mjs', import.meta.url)), 'utf8');
  assert.match(capture, /fakePost\('\/vitro-parity\/case', \{ id: c\.id, fixture: withMjpegToken\(c\.more_info, c\.fixture\) \}\)/);
  assert.match(capture, /import \{[^}]*\bwithMjpegToken\b[^}]*\} from '\.\/lib\/batches\.mjs'/);
});
