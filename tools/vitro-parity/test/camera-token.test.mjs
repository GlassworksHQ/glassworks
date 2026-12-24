// HA's computeMJPEGStreamUrl draws a camera's MJPEG stream only with an `access_token` in its state (frontend 20261125.1:
// `e.attributes.access_token ? "/api/camera_proxy_stream/…?token=…" : void 0`). The device batches gave a More Info
// camera one (the fictional entity id), the host capture didn't: its refs stayed black at "Connecting" (#2938). One
// helper now gives it on both paths.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { withMjpegToken, withoutMjpegToken } from '../lib/batches.mjs';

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

test("an image entity with a fixture picture gets the token its image URL needs, and a reference doesn't keep it (#3637)", () => {
  const door = (state, attributes) => ({ states: { 'image.door': { state, attributes } } });
  const picture = { entity_picture: '/local/vitro-harness-fixtures/images/album.png' };
  const fx = door('2026-11-12T14:08:00+00:00', picture);
  const served = withMjpegToken(undefined, fx);
  assert.equal(served.states['image.door'].attributes.access_token, 'parity-fixture-token');
  assert.equal(fx.states['image.door'].attributes.access_token, undefined);
  const shown = { 'image.door': { s: '2026-11-12T14:08:00+00:00', a: { ...picture, access_token: 'parity-fixture-token' } } };
  assert.deepEqual(withoutMjpegToken(shown, undefined, fx)['image.door'].a, picture);
  // One that only shows its state, or has nothing to show, stays as the case has it.
  for (const other of [door('2026-11-12T14:08:00+00:00', {}), door('unavailable', picture)]) assert.equal(withMjpegToken(undefined, other), other);
});

test("the host capture gives the fake the case's fixture through the same helper as the device batches (#2938)", () => {
  const capture = readFileSync(fileURLToPath(new URL('../capture.mjs', import.meta.url)), 'utf8');
  assert.match(capture, /fakePost\('\/vitro-parity\/case', \{ id: c\.id, fixture: withMjpegToken\(c\.more_info, c\.fixture\)(?:, \.\.\.\([^)]*\bthemes\b[^)]*\))? \}\)/);
  assert.match(capture, /import \{[^}]*\bwithMjpegToken\b[^}]*\} from '\.\/lib\/batches\.mjs'/);
});

// The reference records the case's own states, as its fixture has them: the token is something the harness adds when
// it serves the case, not case data. Recorded, it was a private attribute in a committed reference
// (ParityHarnessSelfTest) and a state out of step with its fixture (test_fakehome), #2948 review.
const recorded = (attributes) => ({ [camera]: { s: 'idle', a: { friendly_name: 'Front Porch Camera', ...attributes }, lc: 1, lu: 1 }, 'light.kitchen': { s: 'on', a: { friendly_name: 'Kitchen' } } });

test("a reference records the case's camera without the token the harness gave it (#2948 review)", () => {
  const fx = fixture({ supported_features: 0 });
  const shown = recorded({ supported_features: 0, access_token: 'parity-fixture-token' });
  const out = withoutMjpegToken(shown, camera, fx);
  assert.deepEqual(out[camera].a, { friendly_name: 'Front Porch Camera', supported_features: 0 });
  assert.equal(out[camera].s, 'idle');
  assert.deepEqual(out['light.kitchen'], shown['light.kitchen']);
  // A copy: what the page showed is left as it was.
  assert.equal(shown[camera].a.access_token, 'parity-fixture-token');
});

test("a token that is the case's own, a STREAM camera and a card case keep their recorded states (#2948 review)", () => {
  const own = recorded({ supported_features: 0, access_token: 'rotated' });
  assert.equal(withoutMjpegToken(own, camera, fixture({ supported_features: 0, access_token: 'rotated' })), own);
  const stream = recorded({ supported_features: 2, access_token: 'from-ha' });
  assert.equal(withoutMjpegToken(stream, camera, fixture({ supported_features: 2 })), stream);
  const plain = recorded({ supported_features: 0 });
  assert.equal(withoutMjpegToken(plain, undefined, fixture({ supported_features: 0 })), plain);
});

test("the capture writes the case's own states into the reference (#2948 review)", () => {
  const capture = readFileSync(fileURLToPath(new URL('../capture.mjs', import.meta.url)), 'utf8');
  assert.match(capture, /const caseStates = withoutMjpegToken\(scrubStates\(shownStates, creds, \{[^}]*\}\), c\.more_info, c\.fixture\);/);
  assert.match(capture, /import \{[^}]*\bwithoutMjpegToken\b[^}]*\} from '\.\/lib\/batches\.mjs'/);
});

test('a token a transition gives the camera stays in the ref, the harness\'s own is still dropped (#2948 review)', () => {
  // fakehome.transition replaces the camera's attributes: a token it brings is the case's, not the harness's.
  const fx = fixture({ supported_features: 0 });
  const fromTransition = recorded({ supported_features: 0, access_token: 'from-transition' });
  assert.equal(withoutMjpegToken(fromTransition, camera, fx), fromTransition);
  const served = recorded({ supported_features: 0, access_token: 'parity-fixture-token' });
  assert.equal(withoutMjpegToken(served, camera, fx)[camera].a.access_token, undefined);
});

test("a transition case's states before the change go into the reference without the harness's token too (#2948 review)", () => {
  const capture = readFileSync(fileURLToPath(new URL('../capture.mjs', import.meta.url)), 'utf8');
  assert.match(capture, /statesBefore: withoutMjpegToken\(scrubStates\(statesBefore, creds, \{[^}]*\}\), c\.more_info, c\.fixture\)/);
});
